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
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Passive, whole-device MGarmac-o 3D background Foreground Service.
 *
 * Key engineering guarantees:
 *  - NEVER calls [AudioManager.requestAudioFocus]; passively enhances all device audio.
 *  - Engages Global Output Mix (Session 0) by default so YouTube, Spotify, Netflix, Reels, Chrome,
 *    games, and already-playing apps get an immediate ARMAC-O-style volume rise and 3D surround soundstage.
 *  - Also tracks every global media session opened via [AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION]
 *    inside a thread-safe [ConcurrentHashMap] and seamlessly falls back to per-session DSP if an OEM blocks Session 0.
 *  - Registers [AudioManager.AudioPlaybackCallback] (API 26+) to wake up sleeping OEM audio HALs the instant
 *    any media/game playback stream starts.
 *  - Automatically detects Phone Speakers, Wired Headphones, Bluetooth, and USB devices via
 *    [AudioManager.registerAudioDeviceCallback] and reapplies tuned EQ/Surround/Loudness profiles live.
 *  - Automatically pauses (bypasses) DSP during phone/WhatsApp/VoIP calls and resumes cleanly afterward.
 */
class SystemArmacoService : Service() {

    private data class TrackedSession(
        val sessionId: Int,
        val packageName: String,
        val processor: ArmacoDspProcessor,
        val openedAtMs: Long = System.currentTimeMillis()
    )

    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TigerBeatsSystemArmacoBg").apply { isDaemon = true }
    }

    /** Thread-safe registry of all active third-party app audio sessions. */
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
    private var sessionReceiverRegistered: Boolean = false

    @Volatile
    private var deviceCallbackRegistered: Boolean = false

    private val isDestroyed = AtomicBoolean(false)

    private var api31ModeListener: Any? = null
    private var api26PlaybackCallback: Any? = null
    private var cachedNotifBadgeAccent: Int = 0
    private var cachedNotifBadgeArt: android.graphics.Bitmap? = null

    @Volatile
    private var lastNotificationPostMs: Long = 0L

    @Volatile
    private var lastDumpTriggerMs: Long = 0L

    private val pendingNotificationRunnable = Runnable {
        if (isDestroyed.get()) return@Runnable
        postForegroundNotificationNow()
    }

    private val halWakeRunnable = Runnable {
        if (isDestroyed.get() || shouldBypassGlobal()) return@Runnable
        val cfg = currentConfig
        val dev = currentOutputDevice
        val s0 = session0Processor
        if (s0 != null && s0.isHealthy()) {
            s0.wakeAudioHal(cfg, dev)
        } else if (cfg.compatibilityModeSession0) {
            syncCompatibilitySession0()
        }
        if (!shouldBypassPerSession()) {
            val unhealthyIds = ArrayList<Pair<Int, String>>()
            for (entry in activeSessions.values) {
                if (entry.processor.isHealthy()) {
                    entry.processor.wakeAudioHal(cfg, dev)
                } else {
                    unhealthyIds.add(entry.sessionId to entry.packageName)
                }
            }
            for ((sid, pkg) in unhealthyIds) {
                attachToAudioSession(sid, pkg)
            }
        }
        publishTelemetryAndNotification()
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
            handleSessionEvent(action, sessionId, pkg)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshOutputDeviceAndRetune()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshOutputDeviceAndRetune()
        }
    }

    private val serviceBridge = object : SystemArmacoEngine.ServiceBridge {
        override fun onConfigChanged(config: SystemArmacoConfig) {
            currentConfig = config
            syncCompatibilitySession0()
            reapplyAllProcessors()
            publishTelemetryAndNotification()
        }

        override fun onEnabledChanged(enabled: Boolean) {
            isProcessingEnabled = enabled
            if (!enabled) {
                isCompareBypassActive = false
            }
            syncCompatibilitySession0()
            applyBypassToAllProcessors()
            publishTelemetryAndNotification()
        }

        override fun onCompareBypassChanged(bypass: Boolean) {
            isCompareBypassActive = bypass
            applyBypassToAllProcessors()
            publishTelemetryAndNotification()
        }

        override fun onExternalSessionBroadcast(action: String, sessionId: Int, packageName: String?) {
            handleSessionEvent(action, sessionId, packageName)
        }

        override fun refreshDumpDiscovery() {
            if (SystemArmacoEngine.hasDumpPermission(this@SystemArmacoService)) {
                runAdbDumpSessionDiscoveryAsync()
            }
        }

        override fun wakeAudioHalNow() {
            mainHandler.post {
                if (isDestroyed.get()) return@post
                detectOutputDevice()
                adoptRememberedSessions()
                syncCompatibilitySession0()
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
        isPausedForCall = isCallAudioMode(audioManager.mode)

        registerGlobalSessionReceiver()
        registerOutputDeviceCallback()
        registerCallModeMonitor()
        registerPlaybackMonitor()

        SystemArmacoEngine.attachServiceBridge(serviceBridge)
        adoptRememberedSessions()
        syncCompatibilitySession0()

        if (SystemArmacoEngine.hasDumpPermission(this)) {
            mainHandler.postDelayed(dumpDiscoveryRunnable, 1500L)
        }

        promoteToForeground()
        publishTelemetryAndNotification(forceNotification = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Ensure foreground promotion immediately to satisfy Android 8+ 5-second rule
        promoteToForeground()

        when (intent?.action) {
            ACTION_START -> {
                isProcessingEnabled = true
                isCompareBypassActive = false
                currentConfig = SystemArmacoEngine.currentConfig(this)
                adoptRememberedSessions()
                syncCompatibilitySession0()
                reapplyAllProcessors()
                if (SystemArmacoEngine.hasDumpPermission(this)) {
                    runAdbDumpSessionDiscoveryAsync()
                }
                publishTelemetryAndNotification(forceNotification = true)
            }
            ACTION_TOGGLE_ENABLED -> {
                val next = !isProcessingEnabled
                isProcessingEnabled = next
                isCompareBypassActive = false
                SystemArmacoEngine.setEnabled(this, next)
                syncCompatibilitySession0()
                applyBypassToAllProcessors()
                publishTelemetryAndNotification(forceNotification = true)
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
                    handleSessionEvent(origAction, sessionId, pkg)
                }
            }
            else -> {
                // System restart (START_STICKY) with null intent
                currentConfig = SystemArmacoEngine.currentConfig(this)
                isProcessingEnabled = SystemArmacoEngine.isPersistedEnabled(this)
                adoptRememberedSessions()
                syncCompatibilitySession0()
                reapplyAllProcessors()
                publishTelemetryAndNotification(forceNotification = true)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isDestroyed.set(true)
        mainHandler.removeCallbacksAndMessages(null)
        SystemArmacoEngine.detachServiceBridge(serviceBridge)

        unregisterGlobalSessionReceiver()
        unregisterOutputDeviceCallback()
        unregisterCallModeMonitor()
        unregisterPlaybackMonitor()
        releaseAllProcessors()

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
                activeEngineSummary = "Standby"
            )
        }
        super.onDestroy()
    }

    private fun adoptRememberedSessions() {
        val remembered = SystemArmacoEngine.snapshotRememberedSessions()
        for ((sid, pkg) in remembered) {
            if (sid > 0 && !activeSessions.containsKey(sid)) {
                attachToAudioSession(sid, pkg)
            }
        }
    }

    private fun handleSessionEvent(action: String, sessionId: Int, packageName: String?) {
        if (sessionId <= 0 || sessionId == AudioManager.ERROR) return
        val safePkg = packageName?.takeIf { it.isNotBlank() } ?: "media.session.$sessionId"

        when (action) {
            AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                attachToAudioSession(sessionId, safePkg)
            }
            AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                detachAudioSession(sessionId)
            }
        }
    }

    private fun attachToAudioSession(sessionId: Int, packageName: String) {
        if (isDestroyed.get() || sessionId <= 0) return

        // Avoid replacing an already-healthy processor on duplicate open broadcasts
        val existing = activeSessions[sessionId]
        if (existing != null && existing.processor.isHealthy()) {
            existing.processor.update(currentConfig, currentOutputDevice)
            existing.processor.setBypassed(shouldBypassPerSession())
            if (existing.processor.isHealthy()) {
                publishTelemetryAndNotification()
                return
            }
        }

        // Release any stale or unhealthy entry for the same session ID
        existing?.processor?.release()
        if (existing != null) {
            activeSessions.remove(sessionId)
        }

        val processor = ArmacoDspProcessor(audioSessionId = sessionId)
        val attached = processor.attach(
            config = currentConfig,
            outputDevice = currentOutputDevice,
            startBypassed = shouldBypassPerSession()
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

    private fun detachAudioSession(sessionId: Int) {
        val removed = activeSessions.remove(sessionId) ?: return
        removed.processor.release()
        Log.d(TAG, "Detached ArmacoDspProcessor from session=$sessionId (${removed.packageName})")
        publishTelemetryAndNotification()
    }

    /**
     * Manages Global Output Mix (Session 0).
     * When Session 0 attaches and verifies audibly active, per-session processors are bypassed
     * to prevent double-EQ stacking while retaining their registrations for seamless fallback.
     */
    private fun syncCompatibilitySession0() {
        val wantSession0 = currentConfig.compatibilityModeSession0 && isProcessingEnabled
        if (wantSession0) {
            val existing = session0Processor
            if (existing != null && existing.isHealthy()) {
                existing.setBypassed(shouldBypassGlobal())
            } else {
                existing?.release()
                session0Processor = null
                val proc = ArmacoDspProcessor(audioSessionId = 0)
                val ok = proc.attach(
                    config = currentConfig,
                    outputDevice = currentOutputDevice,
                    startBypassed = shouldBypassGlobal()
                )
                if (ok) {
                    session0Processor = proc
                    Log.d(TAG, "Global Mix (Session 0) attached [${proc.activeStageSummary}]")
                } else {
                    proc.release()
                    session0Processor = null
                    Log.w(TAG, "Device blocked Session 0 global output mix; using per-session tracking.")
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

    /**
     * Bypass per-session effects if globally disabled/in-call/comparing, OR if Session 0 Global Mix
     * is genuinely attached and audibly enabled (prevents double-EQ while guaranteeing fallback if
     * an OEM blocks Session 0).
     */
    private fun shouldBypassPerSession(): Boolean {
        val s0VerifiedActive = session0Processor?.isAudiblyActive == true && currentConfig.compatibilityModeSession0
        return shouldBypassGlobal() || s0VerifiedActive
    }

    private fun reapplyAllProcessors() {
        val cfg = currentConfig
        val dev = currentOutputDevice
        val s0 = session0Processor
        if (s0 != null) {
            if (s0.isHealthy()) {
                s0.update(cfg, dev)
                s0.setBypassed(shouldBypassGlobal())
            }
            if (!s0.isHealthy() && cfg.compatibilityModeSession0 && isProcessingEnabled) {
                syncCompatibilitySession0()
            }
        } else if (cfg.compatibilityModeSession0 && isProcessingEnabled) {
            syncCompatibilitySession0()
        }

        val bypassPerSession = shouldBypassPerSession()
        val unhealthyEntries = ArrayList<Pair<Int, String>>()
        for (entry in activeSessions.values) {
            if (entry.processor.isHealthy()) {
                entry.processor.update(cfg, dev)
                entry.processor.setBypassed(bypassPerSession)
                if (!entry.processor.isHealthy()) {
                    unhealthyEntries.add(entry.sessionId to entry.packageName)
                }
            } else {
                unhealthyEntries.add(entry.sessionId to entry.packageName)
            }
        }
        for ((sid, pkg) in unhealthyEntries) {
            attachToAudioSession(sid, pkg)
        }
    }

    private fun applyBypassToAllProcessors() {
        val globalBypass = shouldBypassGlobal()
        session0Processor?.setBypassed(globalBypass)
        // Compute per-session bypass AFTER session0 bypass state has been updated
        val perSessionBypass = shouldBypassPerSession()
        for (entry in activeSessions.values) {
            entry.processor.setBypassed(perSessionBypass)
        }
    }

    private fun releaseAllProcessors() {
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
            ContextCompat.registerReceiver(
                this,
                sessionBroadcastReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            sessionReceiverRegistered = true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed registering global audio session receiver: ${t.message}")
        }
    }

    private fun unregisterGlobalSessionReceiver() {
        if (!sessionReceiverRegistered) return
        try {
            unregisterReceiver(sessionBroadcastReceiver)
        } catch (_: Throwable) {
        } finally {
            sessionReceiverRegistered = false
        }
    }

    private fun registerOutputDeviceCallback() {
        if (deviceCallbackRegistered) return
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            deviceCallbackRegistered = true
        } catch (t: Throwable) {
            Log.w(TAG, "AudioDeviceCallback registration failed: ${t.message}")
        }
    }

    private fun unregisterOutputDeviceCallback() {
        if (!deviceCallbackRegistered) return
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Throwable) {
        } finally {
            deviceCallbackRegistered = false
        }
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
        try {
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
                        mainHandler.postDelayed(halWakeRunnable, 180L)
                        if (session0Processor?.isAudiblyActive != true &&
                            SystemArmacoEngine.hasDumpPermission(this@SystemArmacoService)
                        ) {
                            val now = System.currentTimeMillis()
                            if (now - lastDumpTriggerMs >= 2500L) {
                                lastDumpTriggerMs = now
                                runAdbDumpSessionDiscoveryAsync()
                            }
                        }
                    }
                }
            }
            audioManager.registerAudioPlaybackCallback(cb, mainHandler)
            api26PlaybackCallback = cb
        } catch (t: Throwable) {
            Log.w(TAG, "AudioPlaybackCallback unavailable: ${t.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun unregisterApi26PlaybackCallback() {
        val cb = api26PlaybackCallback as? AudioManager.AudioPlaybackCallback ?: return
        try {
            audioManager.unregisterAudioPlaybackCallback(cb)
        } catch (_: Throwable) {
        } finally {
            api26PlaybackCallback = null
        }
    }

    private fun refreshOutputDeviceAndRetune() {
        val prevDevice = currentOutputDevice
        val prevName = currentOutputDeviceName
        detectOutputDevice()
        if (prevDevice != currentOutputDevice || prevName != currentOutputDeviceName) {
            Log.d(TAG, "Audio output route changed -> $currentOutputDevice ($currentOutputDeviceName)")
            reapplyAllProcessors()
            publishTelemetryAndNotification()
        }
    }

    private fun detectOutputDevice() {
        try {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            // Priority order: Bluetooth > Wired Headphones > USB/External > Phone Speakers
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
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && d.type == AudioDeviceInfo.TYPE_USB_HEADSET)
            }
            if (wiredDevice != null) {
                currentOutputDevice = AudioOutputDevice.WIRED_HEADPHONES
                currentOutputDeviceName = wiredDevice.productName?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: AudioOutputDevice.WIRED_HEADPHONES.displayName
                return
            }

            val externalDevice = outputs.firstOrNull { d ->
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
            val listener = AudioManager.OnModeChangedListener { mode ->
                evaluateCallMode(mode)
            }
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
        try {
            audioManager.removeOnModeChangedListener(listener)
        } catch (_: Throwable) {
        } finally {
            api31ModeListener = null
        }
    }

    private fun evaluateCallMode(mode: Int) {
        val inCall = isCallAudioMode(mode)
        if (inCall != isPausedForCall) {
            isPausedForCall = inCall
            Log.d(TAG, if (inCall) "Voice/VoIP call detected — pausing MGarmac-o DSP" else "Call ended — resuming MGarmac-o DSP")
            applyBypassToAllProcessors()
            publishTelemetryAndNotification()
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
     * Optional ADB `DUMP` permission discovery: inspects `dumpsys audio` on a background thread
     * to find stubborn third-party media sessions that do not emit control-session broadcasts.
     */
    private fun runAdbDumpSessionDiscoveryAsync() {
        if (isDestroyed.get() || bgExecutor.isShutdown) return
        runCatching {
            bgExecutor.execute {
                try {
                    val process = Runtime.getRuntime().exec(arrayOf("dumpsys", "audio"))
                    val discovered = LinkedHashSet<Int>()
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        var line: String? = reader.readLine()
                        while (line != null && !isDestroyed.get()) {
                            val trimmed = line.trim()
                            if (trimmed.contains("AudioPlaybackConfiguration", ignoreCase = true) ||
                                trimmed.contains("state:started", ignoreCase = true) ||
                                trimmed.contains("USAGE_MEDIA", ignoreCase = true) ||
                                trimmed.contains("USAGE_GAME", ignoreCase = true)
                            ) {
                                SESSION_ID_REGEX.findAll(trimmed).forEach { match ->
                                    val sid = match.groupValues[1].toIntOrNull()
                                    if (sid != null && sid > 0) {
                                        discovered.add(sid)
                                    }
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                    runCatching { process.destroy() }

                    if (discovered.isNotEmpty() && !isDestroyed.get()) {
                        mainHandler.post {
                            if (isDestroyed.get()) return@post
                            for (sid in discovered) {
                                if (!activeSessions.containsKey(sid)) {
                                    attachToAudioSession(sid, "discovered.session.$sid")
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Log.d(TAG, "Optional DUMP session discovery skipped: ${t.message}")
                }
            }
        }
    }

    private fun publishTelemetryAndNotification(forceNotification: Boolean = false) {
        val s0 = session0Processor
        val s0Attached = s0?.isAttached == true
        val usingDp = (s0?.isUsingDynamicsProcessing == true) ||
            activeSessions.values.any { it.processor.isUsingDynamicsProcessing }
        val verifiedActive = (s0?.isAudiblyActive == true) ||
            activeSessions.values.any { it.processor.isAudiblyActive }
        val primarySummary = when {
            isCompareBypassActive -> "Original Audio (A/B Compare)"
            isPausedForCall -> "Paused for Call"
            !isProcessingEnabled -> "Standby"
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
                activeEngineSummary = primarySummary
            )
        }

        if (!isDestroyed.get()) {
            scheduleForegroundNotificationUpdate(force = forceNotification)
        }
    }

    private fun scheduleForegroundNotificationUpdate(force: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = now - lastNotificationPostMs
        mainHandler.removeCallbacks(pendingNotificationRunnable)
        if (force || elapsed >= NOTIFICATION_THROTTLE_MS) {
            postForegroundNotificationNow()
        } else {
            mainHandler.postDelayed(
                pendingNotificationRunnable,
                (NOTIFICATION_THROTTLE_MS - elapsed).coerceAtLeast(40L)
            )
        }
    }

    private fun postForegroundNotificationNow() {
        if (isDestroyed.get()) return
        lastNotificationPostMs = android.os.SystemClock.elapsedRealtime()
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
            "TigerBeats ARMAC-O SOP Audio",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Whole-device ARMAC-O SOP 3D surround, dynamic volume rise, 10-band EQ, and loudness protection."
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
            this,
            REQ_LAUNCH,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, SystemArmacoService::class.java).apply {
            action = ACTION_TOGGLE_ENABLED
        }
        val togglePendingIntent = PendingIntent.getService(
            this,
            REQ_TOGGLE,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, SystemArmacoService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusTitle = when {
            isPausedForCall -> "MG ARMAC-O · Paused for Call"
            !isProcessingEnabled -> "MG ARMAC-O · Off"
            else -> "MG ARMAC-O · ${currentConfig.preset.displayName}"
        }

        val boostSuffix = if (currentConfig.cleanQualityBoostDb >= 0.1f) {
            String.format(java.util.Locale.US, " · Punch +%.1f dB", currentConfig.cleanQualityBoostDb)
        } else {
            ""
        }
        val sessionDetail = when {
            isPausedForCall -> "Voice call active — audio untouched"
            !isProcessingEnabled -> "Tap Turn On to resume whole-device MG ARMAC-O 3D audio"
            session0Processor?.isAudiblyActive == true -> "$currentOutputDeviceName · Global ARMAC-O Active$boostSuffix"
            activeSessions.isNotEmpty() -> "$currentOutputDeviceName · ${activeSessions.size} active session(s)$boostSuffix"
            else -> "$currentOutputDeviceName · Ready for YouTube, Spotify & games"
        }

        val toggleLabel = if (isProcessingEnabled) "Turn Off" else "Turn On"
        val themeSpec = com.example.LiquidThemePalette.forContext(this)
        val badgeArt = if (cachedNotifBadgeArt != null && cachedNotifBadgeAccent == themeSpec.accentColor) {
            cachedNotifBadgeArt
        } else {
            try {
                com.example.LiquidThemePalette.createRoundedBitmap(
                    com.example.LiquidThemePalette.createFallbackArtwork(this, themeSpec),
                    128,
                    26f
                ).also {
                    cachedNotifBadgeArt = it
                    cachedNotifBadgeAccent = themeSpec.accentColor
                }
            } catch (_: Throwable) {
                null
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_stat_tigerbeats)
            .setContentTitle(statusTitle)
            .setContentText(sessionDetail)
            .setSubText("ARMAC-O SOP Whole-Device DSP")
            .setColor(themeSpec.accentColor)
            .setColorized(true)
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
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                stopPendingIntent
            )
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
        private const val DUMP_DISCOVERY_INTERVAL_MS = 8000L
        private const val NOTIFICATION_THROTTLE_MS = 450L

        const val ACTION_START = "com.tigerbeats.armaco.ACTION_START"
        const val ACTION_STOP = "com.tigerbeats.armaco.ACTION_STOP"
        const val ACTION_TOGGLE_ENABLED = "com.tigerbeats.armaco.ACTION_TOGGLE_ENABLED"
        const val ACTION_SESSION_EVENT = "com.tigerbeats.armaco.ACTION_SESSION_EVENT"
        const val EXTRA_ORIGINAL_ACTION = "com.tigerbeats.armaco.EXTRA_ORIGINAL_ACTION"

        private val SESSION_ID_REGEX = Regex("(?:sessionId|session)\\s*[:=]\\s*(\\d+)")
    }
}
