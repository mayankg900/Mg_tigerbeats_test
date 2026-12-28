package com.tigerbeats.armaco

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whole-device MG ARMAC-O foreground audio enhancement service.
 *
 * Brick 2–5 upgrades:
 *  - Dedicated throttled [HandlerThread] (`MgArmacoDspWorker`) executes ALL native `AudioEffect`
 *    binder IPC calls off the Main Thread (zero UI jank/ANR on slider drags).
 *  - Timeout-bounded `dumpsys audio` parsing inspects ONLY `AudioPlaybackConfiguration` blocks with
 *    `state:started` + `USAGE_MEDIA`/`USAGE_GAME` + `sessionId > 0`, with an LRU cap of 8 sessions.
 *  - Android 12L+ [Spatializer] listener backs off software virtualization when native Spatial Audio is active.
 *  - Debounced output-route switching (400 ms) + `ACTION_AUDIO_BECOMING_NOISY` + live binding to
 *    Studio Hub's `"tigerbeats_audio_route_presets"` per-device presets.
 *  - Supports [SessionRoutingMode] (`AUTO`, `SESSION_0_ONLY`, `HYBRID_SAFE`) & honest control-loss telemetry.
 */
class SystemArmacoService : Service() {

    private data class TrackedSession(
        val sessionId: Int,
        val packageName: String,
        val processor: ArmacoDspProcessor,
        @Volatile var lastActiveAtMs: Long = System.currentTimeMillis()
    )

    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dspThread = HandlerThread("MgArmacoDspWorker").apply { start() }
    private val dspHandler = Handler(dspThread.looper)

    private val bgExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TigerBeatsArmacoDumpBg").apply { isDaemon = true }
    }

    private val activeSessions = ConcurrentHashMap<Int, TrackedSession>()

    @Volatile
    private var session0Processor: ArmacoDspProcessor? = null

    @Volatile
    private var currentConfig: SystemArmacoConfig = SystemArmacoConfig()

    @Volatile
    private var currentOutputDevice: AudioOutputDevice = AudioOutputDevice.PHONE_SPEAKER

    @Volatile
    private var currentOutputDeviceName: String = AudioOutputDevice.PHONE_SPEAKER.displayName

    @Volatile
    private var isProcessingEnabled: Boolean = true

    @Volatile
    private var isPausedForCall: Boolean = false

    @Volatile
    private var isCompareBypassActive: Boolean = false

    @Volatile
    private var nativeSpatializerActive: Boolean = false

    @Volatile
    private var lastAutoRoutePresetLabel: String? = null

    @Volatile
    private var sessionReceiverRegistered: Boolean = false

    @Volatile
    private var becomingNoisyRegistered: Boolean = false

    @Volatile
    private var deviceCallbackRegistered: Boolean = false

    private val isDestroyed = AtomicBoolean(false)

    private var api31ModeListener: Any? = null
    private var api26PlaybackCallback: Any? = null
    private var api32SpatializerListener: Any? = null
    private var cachedNotifBadgeAccent: Int = 0
    private var cachedNotifBadgeArt: android.graphics.Bitmap? = null

    @Volatile
    private var lastNotificationPostMs: Long = 0L

    @Volatile
    private var lastDumpTriggerMs: Long = 0L

    private val pendingNotificationRunnable = Runnable {
        if (!isDestroyed.get()) postForegroundNotificationNow()
    }

    private val pendingCoalescedConfigRunnable = Runnable {
        if (isDestroyed.get()) return@Runnable
        syncCompatibilitySession0Internal()
        reapplyAllProcessorsInternal()
        publishTelemetryAndNotification()
    }

    private val pendingRouteChangeRunnable = Runnable {
        if (isDestroyed.get()) return@Runnable
        val prevDevice = currentOutputDevice
        val prevName = currentOutputDeviceName
        detectOutputDevice()
        if (prevDevice != currentOutputDevice || prevName != currentOutputDeviceName) {
            Log.d(TAG, "Audio output route changed -> $currentOutputDevice ($currentOutputDeviceName)")
            var routePresetTriggered = false
            if (currentConfig.autoDeviceTuning && prevDevice != currentOutputDevice) {
                val boundPreset = SystemArmacoEngine.getSavedRoutePreset(this, currentOutputDevice)
                if (boundPreset != null && (boundPreset != currentConfig.preset || currentConfig.signatureProfile != ArmacoSignatureProfile.NONE)) {
                    lastAutoRoutePresetLabel = "${currentOutputDevice.displayName} → ${boundPreset.displayName}"
                    SystemArmacoEngine.setPreset(this, boundPreset)
                    routePresetTriggered = true
                }
            }
            if (!routePresetTriggered) {
                dspHandler.post {
                    if (isDestroyed.get()) return@post
                    reapplyAllProcessorsInternal()
                    publishTelemetryAndNotification()
                }
            }
        }
    }

    private val halWakeRunnable = Runnable {
        dspHandler.post {
            if (isDestroyed.get() || shouldBypassGlobal()) return@post
            val cfg = currentConfig
            val dev = currentOutputDevice
            val spatial = nativeSpatializerActive
            val s0 = session0Processor
            if (s0 != null && s0.isHealthy()) {
                s0.wakeAudioHal(cfg, dev, spatial)
            } else if (shouldUseSession0(cfg)) {
                syncCompatibilitySession0Internal()
            }
            if (!shouldBypassPerSession()) {
                val unhealthyIds = ArrayList<Pair<Int, String>>()
                for (entry in activeSessions.values) {
                    if (entry.processor.isHealthy()) {
                        entry.processor.wakeAudioHal(cfg, dev, spatial)
                    } else {
                        unhealthyIds.add(entry.sessionId to entry.packageName)
                    }
                }
                for ((sid, pkg) in unhealthyIds) {
                    attachToAudioSessionInternal(sid, pkg)
                }
            }
            publishTelemetryAndNotification()
        }
    }

    private val callModePollRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed.get()) return
            evaluateCallMode(audioManager.mode)
            mainHandler.postDelayed(this, CALL_MODE_POLL_INTERVAL_MS)
        }
    }

    private val dumpDiscoveryRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed.get()) return
            if (isProcessingEnabled && !isPausedForCall && SystemArmacoEngine.hasDumpPermission(this@SystemArmacoService)) {
                runAdbDumpSessionDiscoveryAsync()
            }
            mainHandler.postDelayed(this, DUMP_DISCOVERY_INTERVAL_MS)
        }
    }

    private val sessionBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || isDestroyed.get()) return
            val action = intent.action ?: return
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
            SystemArmacoEngine.recordSessionBroadcast(action, sessionId, pkg)
            dspHandler.post { handleSessionEventInternal(action, sessionId, pkg) }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && !isDestroyed.get()) {
                scheduleRouteRefresh(delayMs = 150L)
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            scheduleRouteRefresh(delayMs = ROUTE_DEBOUNCE_MS)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            scheduleRouteRefresh(delayMs = ROUTE_DEBOUNCE_MS)
        }
    }

    private val serviceBridge = object : SystemArmacoEngine.ServiceBridge {
        override fun onConfigChanged(config: SystemArmacoConfig) {
            currentConfig = config
            dspHandler.removeCallbacks(pendingCoalescedConfigRunnable)
            dspHandler.postDelayed(pendingCoalescedConfigRunnable, DSP_UPDATE_COALESCE_MS)
        }

        override fun onEnabledChanged(enabled: Boolean) {
            isProcessingEnabled = enabled
            if (!enabled) isCompareBypassActive = false
            dspHandler.post {
                if (isDestroyed.get()) return@post
                syncCompatibilitySession0Internal()
                applyBypassToAllProcessorsInternal()
                publishTelemetryAndNotification(forceNotification = true)
            }
        }

        override fun onCompareBypassChanged(bypass: Boolean) {
            isCompareBypassActive = bypass
            dspHandler.post {
                if (isDestroyed.get()) return@post
                applyBypassToAllProcessorsInternal()
                publishTelemetryAndNotification()
            }
        }

        override fun onExternalSessionBroadcast(action: String, sessionId: Int, packageName: String?) {
            dspHandler.post { handleSessionEventInternal(action, sessionId, packageName) }
        }

        override fun refreshDumpDiscovery() {
            if (SystemArmacoEngine.hasDumpPermission(this@SystemArmacoService)) {
                runAdbDumpSessionDiscoveryAsync()
            }
        }

        override fun wakeAudioHalNow() {
            dspHandler.post {
                if (isDestroyed.get()) return@post
                detectOutputDevice()
                refreshNativeSpatializerState()
                adoptRememberedSessionsInternal()
                syncCompatibilitySession0Internal()
                halWakeRunnable.run()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        SystemArmacoEngine.initialize(this)
        currentConfig = SystemArmacoEngine.currentConfig(this)
        isProcessingEnabled = SystemArmacoEngine.isPersistedEnabled(this)

        createNotificationChannel()
        detectOutputDevice()
        refreshNativeSpatializerState()
        isPausedForCall = isCallAudioMode(audioManager.mode)

        registerGlobalSessionReceiver()
        registerBecomingNoisyReceiver()
        registerOutputDeviceCallback()
        registerCallModeMonitor()
        registerPlaybackMonitor()
        registerSpatializerMonitor()

        SystemArmacoEngine.attachServiceBridge(serviceBridge)
        dspHandler.post {
            if (isDestroyed.get()) return@post
            adoptRememberedSessionsInternal()
            syncCompatibilitySession0Internal()
            publishTelemetryAndNotification(forceNotification = true)
        }

        if (SystemArmacoEngine.hasDumpPermission(this)) {
            mainHandler.postDelayed(dumpDiscoveryRunnable, 1500L)
        }

        promoteToForeground()
        publishTelemetryAndNotification(forceNotification = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()

        when (intent?.action) {
            ACTION_START -> {
                isProcessingEnabled = true
                isCompareBypassActive = false
                currentConfig = SystemArmacoEngine.currentConfig(this)
                dspHandler.post {
                    if (isDestroyed.get()) return@post
                    adoptRememberedSessionsInternal()
                    syncCompatibilitySession0Internal()
                    reapplyAllProcessorsInternal()
                    publishTelemetryAndNotification(forceNotification = true)
                }
                if (SystemArmacoEngine.hasDumpPermission(this)) {
                    runAdbDumpSessionDiscoveryAsync()
                }
            }
            ACTION_TOGGLE_ENABLED -> {
                val next = !isProcessingEnabled
                isProcessingEnabled = next
                isCompareBypassActive = false
                SystemArmacoEngine.setEnabled(this, next)
                dspHandler.post {
                    if (isDestroyed.get()) return@post
                    syncCompatibilitySession0Internal()
                    applyBypassToAllProcessorsInternal()
                    publishTelemetryAndNotification(forceNotification = true)
                }
            }
            ACTION_STOP -> {
                SystemArmacoEngine.stop(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SESSION_EVENT -> {
                val origAction = intent.getStringExtra(EXTRA_ORIGINAL_ACTION)
                val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
                val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
                if (!origAction.isNullOrBlank()) {
                    dspHandler.post { handleSessionEventInternal(origAction, sessionId, pkg) }
                }
            }
            else -> {
                currentConfig = SystemArmacoEngine.currentConfig(this)
                isProcessingEnabled = SystemArmacoEngine.isPersistedEnabled(this)
                dspHandler.post {
                    if (isDestroyed.get()) return@post
                    adoptRememberedSessionsInternal()
                    syncCompatibilitySession0Internal()
                    reapplyAllProcessorsInternal()
                    publishTelemetryAndNotification(forceNotification = true)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isDestroyed.set(true)
        mainHandler.removeCallbacksAndMessages(null)
        dspHandler.removeCallbacksAndMessages(null)
        SystemArmacoEngine.detachServiceBridge(serviceBridge)

        unregisterGlobalSessionReceiver()
        unregisterBecomingNoisyReceiver()
        unregisterOutputDeviceCallback()
        unregisterCallModeMonitor()
        unregisterPlaybackMonitor()
        unregisterSpatializerMonitor()

        dspHandler.post {
            releaseAllProcessorsInternal()
            runCatching { dspThread.quitSafely() }
        }
        runCatching { bgExecutor.shutdownNow() }

        SystemArmacoEngine.updateServiceTelemetry { current ->
            current.copy(
                isServiceRunning = false,
                isPausedForCall = false,
                isCompareBypassActive = false,
                activeSessionCount = 0,
                activePackages = emptyList(),
                session0Attached = false,
                usingDynamicsProcessing = false,
                isAudioEffectVerifiedActive = false,
                hasControlLoss = false,
                activeEngineSummary = "Standby",
                activePipelineLabel = "Standby"
            )
        }
        super.onDestroy()
    }

    private fun scheduleRouteRefresh(delayMs: Long) {
        mainHandler.removeCallbacks(pendingRouteChangeRunnable)
        mainHandler.postDelayed(pendingRouteChangeRunnable, delayMs)
    }

    private fun shouldUseSession0(config: SystemArmacoConfig): Boolean {
        return config.compatibilityModeSession0 || config.sessionRoutingMode == SessionRoutingMode.SESSION_0_ONLY
    }

    private fun adoptRememberedSessionsInternal() {
        val remembered = SystemArmacoEngine.snapshotRememberedSessions()
        for ((sid, pkg) in remembered) {
            if (sid > 0 && !activeSessions.containsKey(sid)) {
                attachToAudioSessionInternal(sid, pkg)
            }
        }
    }

    private fun handleSessionEventInternal(action: String, sessionId: Int, packageName: String?) {
        if (isDestroyed.get() || sessionId <= 0 || sessionId == AudioManager.ERROR) return
        if (currentConfig.sessionRoutingMode == SessionRoutingMode.SESSION_0_ONLY) return
        val safePkg = packageName?.takeIf { it.isNotBlank() } ?: "media.session.$sessionId"

        when (action) {
            AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                attachToAudioSessionInternal(sessionId, safePkg)
            }
            AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                detachAudioSessionInternal(sessionId)
            }
        }
    }

    private fun enforceSessionCapInternal() {
        if (activeSessions.size < MAX_TRACKED_SESSIONS) return
        val oldest = activeSessions.values.minByOrNull { it.lastActiveAtMs } ?: return
        activeSessions.remove(oldest.sessionId)
        oldest.processor.release()
        Log.d(TAG, "Pruned oldest tracked session=${oldest.sessionId} to stay within $MAX_TRACKED_SESSIONS DSP slot cap")
    }

    private fun attachToAudioSessionInternal(sessionId: Int, packageName: String) {
        if (isDestroyed.get() || sessionId <= 0) return

        val existing = activeSessions[sessionId]
        if (existing != null && existing.processor.isHealthy()) {
            existing.lastActiveAtMs = System.currentTimeMillis()
            existing.processor.update(currentConfig, currentOutputDevice, nativeSpatializerActive)
            existing.processor.setBypassed(shouldBypassPerSession())
            if (existing.processor.isHealthy()) {
                publishTelemetryAndNotification()
                return
            }
        }

        existing?.processor?.release()
        if (existing != null) activeSessions.remove(sessionId)
        enforceSessionCapInternal()

        val processor = ArmacoDspProcessor(
            audioSessionId = sessionId,
            onStatusChanged = { dspHandler.post { publishTelemetryAndNotification() } }
        )
        val attached = processor.attach(
            config = currentConfig,
            outputDevice = currentOutputDevice,
            startBypassed = shouldBypassPerSession(),
            nativeSpatializerActive = nativeSpatializerActive
        )
        if (attached) {
            activeSessions[sessionId] = TrackedSession(
                sessionId = sessionId,
                packageName = packageName,
                processor = processor
            )
            Log.d(TAG, "Attached ArmacoDspProcessor to session=$sessionId ($packageName) [${processor.activeStageSummary}]")
        } else {
            processor.release()
            Log.w(TAG, "OEM rejected AudioEffect attachment on session=$sessionId ($packageName)")
        }
        publishTelemetryAndNotification()
    }

    private fun detachAudioSessionInternal(sessionId: Int) {
        val removed = activeSessions.remove(sessionId) ?: return
        removed.processor.release()
        Log.d(TAG, "Detached ArmacoDspProcessor from session=$sessionId (${removed.packageName})")
        publishTelemetryAndNotification()
    }

    private fun syncCompatibilitySession0Internal() {
        val wantSession0 = shouldUseSession0(currentConfig) && isProcessingEnabled
        if (wantSession0) {
            val existing = session0Processor
            if (existing != null && existing.isHealthy()) {
                existing.setBypassed(shouldBypassGlobal())
            } else {
                existing?.release()
                session0Processor = null
                val proc = ArmacoDspProcessor(
                    audioSessionId = 0,
                    onStatusChanged = { dspHandler.post { publishTelemetryAndNotification() } }
                )
                val ok = proc.attach(
                    config = currentConfig,
                    outputDevice = currentOutputDevice,
                    startBypassed = shouldBypassGlobal(),
                    nativeSpatializerActive = nativeSpatializerActive
                )
                if (ok) {
                    session0Processor = proc
                    Log.d(TAG, "Global Mix (Session 0) attached [${proc.activeStageSummary}]")
                } else {
                    proc.release()
                    session0Processor = null
                    Log.w(TAG, "Device blocked Session 0 global output mix; relying on per-session tracking.")
                }
            }
        } else {
            session0Processor?.release()
            session0Processor = null
        }

        val perSessionBypass = shouldBypassPerSession()
        for (entry in activeSessions.values) {
            entry.processor.setBypassed(perSessionBypass)
        }
    }

    private fun shouldBypassGlobal(): Boolean = !isProcessingEnabled || isPausedForCall || isCompareBypassActive

    private fun shouldBypassPerSession(): Boolean {
        if (shouldBypassGlobal()) return true
        return when (currentConfig.sessionRoutingMode) {
            SessionRoutingMode.SESSION_0_ONLY -> true
            SessionRoutingMode.HYBRID_SAFE -> false
            SessionRoutingMode.AUTO -> {
                val s0 = session0Processor
                s0 != null && s0.isAudiblyActive && !s0.hasControlLoss && currentConfig.compatibilityModeSession0
            }
        }
    }

    private fun reapplyAllProcessorsInternal() {
        val cfg = currentConfig
        val dev = currentOutputDevice
        val spatial = nativeSpatializerActive
        val s0 = session0Processor
        if (s0 != null) {
            if (s0.isHealthy()) {
                s0.update(cfg, dev, spatial)
                s0.setBypassed(shouldBypassGlobal())
            }
            if (!s0.isHealthy() && shouldUseSession0(cfg) && isProcessingEnabled) {
                syncCompatibilitySession0Internal()
            }
        } else if (shouldUseSession0(cfg) && isProcessingEnabled) {
            syncCompatibilitySession0Internal()
        }

        val bypassPerSession = shouldBypassPerSession()
        val unhealthyEntries = ArrayList<Pair<Int, String>>()
        for (entry in activeSessions.values) {
            if (entry.processor.isHealthy()) {
                entry.processor.update(cfg, dev, spatial)
                entry.processor.setBypassed(bypassPerSession)
                if (!entry.processor.isHealthy()) {
                    unhealthyEntries.add(entry.sessionId to entry.packageName)
                }
            } else {
                unhealthyEntries.add(entry.sessionId to entry.packageName)
            }
        }
        for ((sid, pkg) in unhealthyEntries) {
            attachToAudioSessionInternal(sid, pkg)
        }
    }

    private fun applyBypassToAllProcessorsInternal() {
        session0Processor?.setBypassed(shouldBypassGlobal())
        val perSessionBypass = shouldBypassPerSession()
        for (entry in activeSessions.values) {
            entry.processor.setBypassed(perSessionBypass)
        }
    }

    private fun releaseAllProcessorsInternal() {
        session0Processor?.release()
        session0Processor = null
        for (entry in activeSessions.values) {
            entry.processor.release()
        }
        activeSessions.clear()
    }

    private fun registerGlobalSessionReceiver() {
        if (sessionReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            }
            ContextCompat.registerReceiver(this, sessionBroadcastReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            sessionReceiverRegistered = true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed registering global audio session receiver: ${t.message}")
        }
    }

    private fun unregisterGlobalSessionReceiver() {
        if (!sessionReceiverRegistered) return
        runCatching { unregisterReceiver(sessionBroadcastReceiver) }
        sessionReceiverRegistered = false
    }

    private fun registerBecomingNoisyReceiver() {
        if (becomingNoisyRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            becomingNoisyRegistered = true
        }
    }

    private fun unregisterBecomingNoisyReceiver() {
        if (!becomingNoisyRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        becomingNoisyRegistered = false
    }

    private fun registerOutputDeviceCallback() {
        if (deviceCallbackRegistered) return
        runCatching {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            deviceCallbackRegistered = true
        }
    }

    private fun unregisterOutputDeviceCallback() {
        if (!deviceCallbackRegistered) return
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        deviceCallbackRegistered = false
    }

    private fun registerSpatializerMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            registerApi32SpatializerListener()
        }
    }

    private fun unregisterSpatializerMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            unregisterApi32SpatializerListener()
        }
    }

    private fun refreshNativeSpatializerState() {
        nativeSpatializerActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            runCatching {
                val sp = audioManager.spatializer
                sp.isAvailable && sp.isEnabled && sp.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE
            }.getOrDefault(false)
        } else {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun registerApi32SpatializerListener() {
        runCatching {
            val sp = audioManager.spatializer
            val listener = object : Spatializer.OnSpatializerStateChangedListener {
                override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                    refreshNativeSpatializerState()
                    dspHandler.post { reapplyAllProcessorsInternal(); publishTelemetryAndNotification() }
                }

                override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                    refreshNativeSpatializerState()
                    dspHandler.post { reapplyAllProcessorsInternal(); publishTelemetryAndNotification() }
                }
            }
            sp.addOnSpatializerStateChangedListener(mainExecutor, listener)
            api32SpatializerListener = listener
        }
    }

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun unregisterApi32SpatializerListener() {
        val listener = api32SpatializerListener as? Spatializer.OnSpatializerStateChangedListener ?: return
        runCatching { audioManager.spatializer.removeOnSpatializerStateChangedListener(listener) }
        api32SpatializerListener = null
    }

    private fun registerPlaybackMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            registerApi26PlaybackCallback()
        }
    }

    private fun unregisterPlaybackMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            unregisterApi26PlaybackCallback()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun registerApi26PlaybackCallback() {
        runCatching {
            val cb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    if (isDestroyed.get() || configs.isNullOrEmpty()) return
                    val hasMediaOrGame = configs.any { cfg ->
                        val usage = cfg.audioAttributes.usage
                        usage == AudioAttributes.USAGE_MEDIA ||
                            usage == AudioAttributes.USAGE_GAME ||
                            usage == AudioAttributes.USAGE_UNKNOWN
                    }
                    if (hasMediaOrGame && !shouldBypassGlobal()) {
                        mainHandler.removeCallbacks(halWakeRunnable)
                        mainHandler.postDelayed(halWakeRunnable, 200L)
                        val needDump = (session0Processor?.isAudiblyActive != true ||
                            currentConfig.sessionRoutingMode == SessionRoutingMode.HYBRID_SAFE) &&
                            SystemArmacoEngine.hasDumpPermission(this@SystemArmacoService)
                        if (needDump) {
                            val now = System.currentTimeMillis()
                            if (now - lastDumpTriggerMs >= 3000L) {
                                lastDumpTriggerMs = now
                                runAdbDumpSessionDiscoveryAsync()
                            }
                        }
                    }
                }
            }
            audioManager.registerAudioPlaybackCallback(cb, mainHandler)
            api26PlaybackCallback = cb
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun unregisterApi26PlaybackCallback() {
        val cb = api26PlaybackCallback as? AudioManager.AudioPlaybackCallback ?: return
        runCatching { audioManager.unregisterAudioPlaybackCallback(cb) }
        api26PlaybackCallback = null
    }

    private fun detectOutputDevice() {
        try {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val btDevice = outputs.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_SPEAKER) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && d.type == AudioDeviceInfo.TYPE_HEARING_AID)
            }
            if (btDevice != null) {
                currentOutputDevice = AudioOutputDevice.BLUETOOTH
                currentOutputDeviceName = btDevice.productName?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: AudioOutputDevice.BLUETOOTH.displayName
                return
            }

            val wiredDevice = outputs.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            }
            if (wiredDevice != null) {
                currentOutputDevice = AudioOutputDevice.WIRED_HEADPHONES
                currentOutputDeviceName = wiredDevice.productName?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: AudioOutputDevice.WIRED_HEADPHONES.displayName
                return
            }

            val externalDevice = outputs.firstOrNull { d ->
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && d.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
                    d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    d.type == AudioDeviceInfo.TYPE_LINE_ANALOG ||
                    d.type == AudioDeviceInfo.TYPE_LINE_DIGITAL ||
                    d.type == AudioDeviceInfo.TYPE_HDMI ||
                    d.type == AudioDeviceInfo.TYPE_AUX_LINE
            }
            if (externalDevice != null) {
                currentOutputDevice = AudioOutputDevice.USB_OR_EXTERNAL
                currentOutputDeviceName = externalDevice.productName?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: AudioOutputDevice.USB_OR_EXTERNAL.displayName
                return
            }

            currentOutputDevice = AudioOutputDevice.PHONE_SPEAKER
            currentOutputDeviceName = AudioOutputDevice.PHONE_SPEAKER.displayName
        } catch (t: Throwable) {
            Log.w(TAG, "Output device detection fallback to speaker: ${t.message}")
            currentOutputDevice = AudioOutputDevice.PHONE_SPEAKER
            currentOutputDeviceName = AudioOutputDevice.PHONE_SPEAKER.displayName
        }
    }

    private fun registerCallModeMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            registerApi31ModeChangedListener()
        } else {
            mainHandler.postDelayed(callModePollRunnable, CALL_MODE_POLL_INTERVAL_MS)
        }
    }

    private fun unregisterCallModeMonitor() {
        mainHandler.removeCallbacks(callModePollRunnable)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unregisterApi31ModeChangedListener()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerApi31ModeChangedListener() {
        try {
            val listener = AudioManager.OnModeChangedListener { mode -> evaluateCallMode(mode) }
            audioManager.addOnModeChangedListener(mainExecutor, listener)
            api31ModeListener = listener
        } catch (t: Throwable) {
            Log.w(TAG, "OnModeChangedListener fallback to polling: ${t.message}")
            mainHandler.postDelayed(callModePollRunnable, CALL_MODE_POLL_INTERVAL_MS)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterApi31ModeChangedListener() {
        val listener = api31ModeListener as? AudioManager.OnModeChangedListener ?: return
        runCatching { audioManager.removeOnModeChangedListener(listener) }
        api31ModeListener = null
    }

    private fun evaluateCallMode(mode: Int) {
        val inCall = isCallAudioMode(mode)
        if (inCall != isPausedForCall) {
            isPausedForCall = inCall
            dspHandler.post {
                if (isDestroyed.get()) return@post
                applyBypassToAllProcessorsInternal()
                publishTelemetryAndNotification()
            }
        }
    }

    private fun isCallAudioMode(mode: Int): Boolean {
        if (mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (mode == AudioManager.MODE_CALL_REDIRECT || mode == AudioManager.MODE_COMMUNICATION_REDIRECT)
        ) {
            return true
        }
        return false
    }

    /**
     * Bounded, strict `dumpsys audio` discovery (only active when ADB `DUMP` permission is granted).
     * Matches ONLY `AudioPlaybackConfiguration` entries with `state:started` AND media/game usage.
     */
    private fun runAdbDumpSessionDiscoveryAsync() {
        if (isDestroyed.get() || bgExecutor.isShutdown) return
        if (currentConfig.sessionRoutingMode == SessionRoutingMode.SESSION_0_ONLY) return
        runCatching {
            bgExecutor.execute {
                var process: Process? = null
                try {
                    process = Runtime.getRuntime().exec(arrayOf("dumpsys", "audio"))
                    val discovered = LinkedHashSet<Int>()
                    var blockIsStarted = false
                    var blockHasMediaUsage = false
                    var blockSessionId = -1

                    fun flushBlock() {
                        if (blockIsStarted && blockHasMediaUsage && blockSessionId > 0) {
                            discovered.add(blockSessionId)
                        }
                        blockIsStarted = false
                        blockHasMediaUsage = false
                        blockSessionId = -1
                    }

                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        var line: String? = reader.readLine()
                        while (line != null && !isDestroyed.get()) {
                            val trimmed = line.trim()
                            if (trimmed.startsWith("AudioPlaybackConfiguration")) {
                                flushBlock()
                                blockIsStarted = trimmed.contains("state:started", ignoreCase = true)
                                blockHasMediaUsage = trimmed.contains("USAGE_MEDIA", ignoreCase = true) ||
                                    trimmed.contains("USAGE_GAME", ignoreCase = true)
                                SESSION_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                                    if (it > 0) blockSessionId = it
                                }
                            } else if (trimmed.isEmpty()) {
                                flushBlock()
                            } else {
                                if (trimmed.contains("state:started", ignoreCase = true)) blockIsStarted = true
                                if (trimmed.contains("USAGE_MEDIA", ignoreCase = true) ||
                                    trimmed.contains("USAGE_GAME", ignoreCase = true)
                                ) {
                                    blockHasMediaUsage = true
                                }
                                SESSION_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                                    if (it > 0) blockSessionId = it
                                }
                            }
                            line = reader.readLine()
                        }
                        flushBlock()
                    }
                    runCatching {
                        if (!awaitProcessWithTimeout(process, 2_000L)) {
                            destroyProcessCompat(process)
                        }
                    }

                    if (discovered.isNotEmpty() && !isDestroyed.get()) {
                        dspHandler.post {
                            if (isDestroyed.get()) return@post
                            for (sid in discovered.take(MAX_TRACKED_SESSIONS)) {
                                if (!activeSessions.containsKey(sid)) {
                                    attachToAudioSessionInternal(sid, "media.discovered.$sid")
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    runCatching { destroyProcessCompat(process) }
                    Log.d(TAG, "Optional DUMP session discovery skipped: ${t.message}")
                }
            }
        }
    }

    private fun awaitProcessWithTimeout(process: Process, timeoutMs: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
        val finished = AtomicBoolean(false)
        val waiter = Thread({
            try {
                process.waitFor()
                finished.set(true)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }, "ArmacoDumpsysWaiter").apply { isDaemon = true }
        waiter.start()
        waiter.join(timeoutMs)
        return finished.get()
    }

    private fun destroyProcessCompat(process: Process?) {
        if (process == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.destroyForcibly()
        } else {
            process.destroy()
        }
    }

    private fun publishTelemetryAndNotification(forceNotification: Boolean = false) {
        val s0 = session0Processor
        val s0Attached = s0?.isAttached == true
        val usingDp = (s0?.isUsingDynamicsProcessing == true) ||
            activeSessions.values.any { it.processor.isUsingDynamicsProcessing }
        val verifiedActive = (s0?.isAudiblyActive == true) ||
            activeSessions.values.any { it.processor.isAudiblyActive }
        val controlLoss = (s0?.hasControlLoss == true) ||
            activeSessions.values.any { it.processor.hasControlLoss }
        val pipelineLabel = when {
            controlLoss -> "Control Taken by OEM App"
            s0?.isAudiblyActive == true -> s0.pipelineBadge
            else -> activeSessions.values.firstOrNull { it.processor.isAudiblyActive }?.processor?.pipelineBadge
                ?: if (s0Attached) s0.pipelineBadge else "Standby"
        }
        val primarySummary = when {
            isCompareBypassActive -> "Original Audio (A/B Compare)"
            isPausedForCall -> "Paused for Call"
            !isProcessingEnabled -> "Standby"
            controlLoss -> "OEM Effect Conflict — Tap Refresh"
            s0?.isAudiblyActive == true -> s0.activeStageSummary
            else -> activeSessions.values.firstOrNull { it.processor.isAudiblyActive }?.processor?.activeStageSummary
                ?: if (s0Attached) s0.activeStageSummary else "Waiting for Audio"
        }
        val pkgs = activeSessions.values.map { it.packageName }.distinct().sorted()

        SystemArmacoEngine.updateServiceTelemetry { current ->
            current.copy(
                isServiceRunning = !isDestroyed.get(),
                isEnabled = isProcessingEnabled,
                isPausedForCall = isPausedForCall,
                isCompareBypassActive = isCompareBypassActive,
                config = currentConfig,
                activeOutputDevice = currentOutputDevice,
                activeOutputDeviceName = currentOutputDeviceName,
                activeSessionCount = activeSessions.size,
                activePackages = pkgs,
                session0Attached = s0Attached,
                hasDumpPermission = SystemArmacoEngine.hasDumpPermission(this),
                usingDynamicsProcessing = usingDp,
                isAudioEffectVerifiedActive = verifiedActive,
                hasControlLoss = controlLoss,
                nativeSpatializerActive = nativeSpatializerActive,
                activeEngineSummary = primarySummary,
                activePipelineLabel = pipelineLabel,
                autoRoutePresetApplied = lastAutoRoutePresetLabel
            )
        }

        if (!isDestroyed.get()) {
            scheduleForegroundNotificationUpdate(force = forceNotification)
        }
    }

    private fun scheduleForegroundNotificationUpdate(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastNotificationPostMs
        mainHandler.removeCallbacks(pendingNotificationRunnable)
        if (force || elapsed >= NOTIFICATION_THROTTLE_MS) {
            mainHandler.post(pendingNotificationRunnable)
        } else {
            mainHandler.postDelayed(
                pendingNotificationRunnable,
                (NOTIFICATION_THROTTLE_MS - elapsed).coerceAtLeast(40L)
            )
        }
    }

    private fun postForegroundNotificationNow() {
        if (isDestroyed.get()) return
        lastNotificationPostMs = SystemClock.elapsedRealtime()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed: ${t.message}", t)
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "MGarmac-o Audio Engine",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Whole-device MGarmac-o EQ, signature sound profiles, and brickwall loudness protection."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, SystemArmacoActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, REQ_LAUNCH, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val togglePendingIntent = PendingIntent.getService(
            this,
            REQ_TOGGLE,
            Intent(this, SystemArmacoService::class.java).apply { action = ACTION_TOGGLE_ENABLED },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, SystemArmacoService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val profileTitle = if (currentConfig.signatureProfile != ArmacoSignatureProfile.NONE) {
            currentConfig.signatureProfile.displayName
        } else {
            currentConfig.preset.displayName
        }
        val statusTitle = when {
            isPausedForCall -> "MGarmac-o · Paused for Call"
            !isProcessingEnabled -> "MGarmac-o · Off"
            else -> "MGarmac-o · $profileTitle"
        }
        val boostSuffix = if (currentConfig.cleanQualityBoostDb >= 0.1f) {
            String.format(Locale.US, " · Clean +%.1f dB", currentConfig.cleanQualityBoostDb)
        } else {
            ""
        }
        val controlWarning = (session0Processor?.hasControlLoss == true) ||
            activeSessions.values.any { it.processor.hasControlLoss }
        val sessionDetail = when {
            isPausedForCall -> "Voice call active — audio untouched"
            !isProcessingEnabled -> "Tap Turn On to resume whole-device audio DSP"
            controlWarning -> "Another audio app took control — open to refresh"
            session0Processor?.isAudiblyActive == true -> "$currentOutputDeviceName · Global Mix Active$boostSuffix"
            activeSessions.isNotEmpty() -> "$currentOutputDeviceName · ${activeSessions.size} app session(s)$boostSuffix"
            else -> "$currentOutputDeviceName · Ready for media & games"
        }

        val toggleLabel = if (isProcessingEnabled) "Turn Off" else "Turn On"
        val themeSpec = com.example.LiquidThemePalette.forContext(this)
        val badgeArt = if (cachedNotifBadgeArt != null && cachedNotifBadgeAccent == themeSpec.accentColor) {
            cachedNotifBadgeArt
        } else {
            runCatching {
                com.example.LiquidThemePalette.createRoundedBitmap(
                    com.example.LiquidThemePalette.createFallbackArtwork(this, themeSpec),
                    128,
                    26f
                ).also {
                    cachedNotifBadgeArt = it
                    cachedNotifBadgeAccent = themeSpec.accentColor
                }
            }.getOrNull()
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_stat_tigerbeats)
            .setContentTitle(statusTitle)
            .setContentText(sessionDetail)
            .setSubText("MGarmac-o DSP")
            .setColor(themeSpec.accentColor)
            .apply { if (badgeArt != null) setLargeIcon(badgeArt) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .addAction(
                if (isProcessingEnabled) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                toggleLabel,
                togglePendingIntent
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "SystemArmacoService"
        private const val CHANNEL_ID = "tigerbeats_system_armaco_channel"
        private const val NOTIFICATION_ID = 94102
        private const val REQ_LAUNCH = 9411
        private const val REQ_TOGGLE = 9412
        private const val REQ_STOP = 9413
        private const val CALL_MODE_POLL_INTERVAL_MS = 1200L
        private const val DUMP_DISCOVERY_INTERVAL_MS = 10_000L
        private const val NOTIFICATION_THROTTLE_MS = 450L
        private const val DSP_UPDATE_COALESCE_MS = 32L
        private const val ROUTE_DEBOUNCE_MS = 400L
        private const val MAX_TRACKED_SESSIONS = 8

        const val ACTION_START = "com.tigerbeats.armaco.ACTION_START"
        const val ACTION_STOP = "com.tigerbeats.armaco.ACTION_STOP"
        const val ACTION_TOGGLE_ENABLED = "com.tigerbeats.armaco.ACTION_TOGGLE_ENABLED"
        const val ACTION_SESSION_EVENT = "com.tigerbeats.armaco.ACTION_SESSION_EVENT"
        const val EXTRA_ORIGINAL_ACTION = "com.tigerbeats.armaco.EXTRA_ORIGINAL_ACTION"

        private val SESSION_ID_REGEX = Regex("sessionId\\s*[:=]\\s*(\\d+)")
    }
}
