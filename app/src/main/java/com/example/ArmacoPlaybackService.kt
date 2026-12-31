package com.example

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.DecoratedMediaCustomViewStyle
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pro Foreground Audio Playback Service (ARMaco MG Edition — Powered by Jetpack Media3 ExoPlayer):
 * - Native Opus, WebM, M4A, FLAC, WAV, MP3, HLS (.m3u8), and DASH playback via OkHttpDataSource.
 * - Hardware 5-band Equalizer + PresetReverb + EarGuard™ + ARMAC-O tuning + LoudnessEnhancer.
 * - OuterTune/ReVanced superpowers: Skip Silence, Sleep Timer with 5s fade-out, SponsorBlock
 *   automatic non-music/sponsor segment skipping, real ID3/YouTube artwork, automatic failover
 *   to backup stream URL, live progress sync, and Home-Screen Widget sync.
 */
@OptIn(UnstableApi::class)
class ArmacoPlaybackService : Service() {
    private val queueUris = ArrayList<Uri>()
    private val queueTitles = ArrayList<String>()
    private val queueArtists = ArrayList<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "ArmacoPlaybackBg").apply { isDaemon = true }
    }

    private var player: ExoPlayer? = null
    private var playerUserAgent: String? = null
    private var activePlaybackUri: Uri? = null
    private var activeArtworkUrl: String? = null
    private var mediaSession: MediaSessionCompat? = null
    private var currentIndex = -1
    private var currentRequestId = 0
    private var currentTitle = "TigerBeats Studio"
    private var currentArtist = "MGarmac-o Edition"
    private var currentVideoId: String? = null
    private var currentArtwork: Bitmap? = null
    private var activeSponsorSegments: List<ReVancedEngine.SponsorSegment> = emptyList()
    private var lastSkippedSegmentEndSec = -1.0

    private var playWhenReadyFlag = false
    private var ready = false
    private var buffering = false
    private var completed = false
    private var foreground = false
    private var lastPostedNotification: Notification? = null
    private var latestStartId: Int = 0
    private val handoffCleanupRunnable = Runnable {
        if (player == null && !webAudioKeepAliveActive) {
            mediaSession?.isActive = false
            if (foreground) {
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                foreground = false
            }
            lastPostedNotification = null
            stopSelfResult(latestStartId)
        }
    }
    private var pendingSeekMs: Long? = null
    private var speed = 1f
    private var currentUserAgent: String? = null
    private var fallbackStreamUrl: String? = null
    private var fallbackUserAgent: String? = null
    private var localSinkRetryUsed = false
    @Volatile
    private var forcePcm16Fallback = false
    @Volatile
    private var bypassFloatDspFallback = false
    private var lastBuiltForBluetooth: Boolean? = null

    private var earGuardEnabled = false
    private var skipSilenceEnabled = false
    private var loudnessBoostDb = 0
    private var noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF
    private var humFilterHz = 0
    private var currentAudioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER
    private var nativeSpatialActive = false
    private var repeatMode = "off" // "off" | "all" | "one"
    private var crossfadeEnabled = true
    private var currentContentIsSpeech = false
    private var loadedQueueSnapshot: List<Uri> = emptyList()
    private var sleepTimerEndRealtimeMs = 0L
    private var sleepFadeMultiplier = 1f
    private var audioFocusDuckMultiplier = 1f
    private var crossfadeGainMultiplier = 1f
    private var hasAudioFocus = false
    private var pausedByTransientFocus = false
    private var audioFocusRequest: Any? = null
    private var volumeFadeRunnable: Runnable? = null
    private var duckFadeRunnable: Runnable? = null
    private var crossfadeRunnable: Runnable? = null
    private var customTuning = ListeningEffects.CustomTuning()
    private val floatDspProcessor = ArmacoFloatDspProcessor()
    private val effects = ListeningEffects()
    private var profile = ListeningEffects.Profile.CINEMA
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var webAudioKeepAliveActive = false
    private var webAudioTitle = "TigerBeats Studio"
    private var webAudioArtist = "Studio Audio Engine"
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var spatializerListener: Any? = null

    private val progressTicker = object : Runnable {
        override fun run() {
            val exo = player ?: return
            if (isPlaying()) {
                try {
                    val posMs = exo.currentPosition.coerceAtLeast(0L)
                    val durMs = exo.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L

                    // 1) SponsorBlock Auto-Skip for YouTube audio tracks
                    val rv = ReVancedEngine.getSettings(this@ArmacoPlaybackService)
                    val needSponsorTick = rv.sponsorBlockEnabled && rv.skipNonMusicAudio && activeSponsorSegments.isNotEmpty()
                    if (needSponsorTick) {
                        val posSec = posMs / 1000.0
                        val seg = ReVancedEngine.findSegmentToSkip(activeSponsorSegments, posSec, audioOnly = true)
                        if (seg != null && seg.endSec != lastSkippedSegmentEndSec) {
                            lastSkippedSegmentEndSec = seg.endSec
                            val targetMs = (seg.endSec * 1000.0).toLong().coerceAtMost(durMs.coerceAtLeast(posMs))
                            exo.seekTo(targetMs)
                            Log.d("TigerBeatsPlayback", "SponsorBlock skipped ${seg.displayLabel()} -> ${seg.endSec}s")
                        }
                    }

                    // 2) Sleep Timer countdown + smooth 5-second fade-out
                    val needSleepTick = sleepTimerEndRealtimeMs > 0L
                    if (needSleepTick) {
                        val remainingMs = sleepTimerEndRealtimeMs - SystemClock.elapsedRealtime()
                        if (remainingMs <= 0L) {
                            sleepTimerEndRealtimeMs = 0L
                            sleepFadeMultiplier = 1f
                            pausePlayback()
                            applyVolume()
                            return
                        } else if (remainingMs <= 5000L) {
                            sleepFadeMultiplier = (remainingMs / 5000f).coerceIn(0.05f, 1f)
                            applyVolume()
                        } else if (sleepFadeMultiplier != 1f) {
                            sleepFadeMultiplier = 1f
                            applyVolume()
                        }
                    }

                    if (uiListening) {
                        publishSnapshot("playing", exo.currentPosition.coerceAtLeast(0L), durMs, null)
                        mainHandler.postDelayed(this, 500L)
                    } else if (needSponsorTick || needSleepTick) {
                        // In background without UI attached, avoid 2x/sec IPC wakeups while keeping timers accurate
                        mainHandler.postDelayed(this, 1200L)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun acquirePlaybackLocks(needsWifi: Boolean) {
        try {
            if (cpuWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                cpuWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TigerBeats:AudioWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (cpuWakeLock?.isHeld == false) {
                cpuWakeLock?.acquire(4 * 60 * 60 * 1000L) // 4h safety cap, released immediately on pause/stop
            }
        } catch (_: Exception) {}

        if (needsWifi) {
            try {
                if (wifiLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    @Suppress("DEPRECATION")
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm?.createWifiLock(mode, "TigerBeats:StreamWifiLock")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld == false) {
                    wifiLock?.acquire()
                }
            } catch (_: Exception) {}
        } else {
            releaseWifiLock()
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
    }

    private fun releasePlaybackLocks() {
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Exception) {}
        releaseWifiLock()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "TigerBeats Playback", NotificationManager.IMPORTANCE_LOW).apply {
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    }
                )
            } catch (_: Throwable) {}
        }
    }

    private fun promoteForeground(notification: Notification) {
        ensureNotificationChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            foreground = true
            lastPostedNotification = notification
        } catch (t: Throwable) {
            Log.w("TigerBeatsPlayback", "ServiceCompat.startForeground failed, retrying legacy: ${t.message}")
            try {
                startForeground(NOTIF_ID, notification)
                foreground = true
                lastPostedNotification = notification
            } catch (fallbackErr: Throwable) {
                Log.e("TigerBeatsPlayback", "Legacy startForeground failed: ${fallbackErr.message}", fallbackErr)
            }
        }
    }

    private fun requiresForegroundContract(intent: Intent?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (intent == null) return true
        if (intent.getBooleanExtra(EXTRA_FOREGROUND_START, false)) return true
        return when (intent.action) {
            ACTION_PLAY_URI -> true
            ACTION_WEBAUDIO_KEEPALIVE -> intent.getBooleanExtra("active", false)
            ACTION_TOGGLE_PLAY, ACTION_PREV, ACTION_NEXT, ACTION_PAUSE -> true
            else -> false
        }
    }

    /**
     * Synchronously satisfies Android's 5-second startForegroundService() contract on line 1 of
     * onStartCommand() before any early return, URI validation, queue parsing, or bitmap rendering.
     */
    private fun promoteForegroundImmediatelyIfRequired(intent: Intent?) {
        if (!requiresForegroundContract(intent)) return
        val quickNotif = if (foreground && lastPostedNotification != null) {
            lastPostedNotification!!
        } else {
            val title = intent?.getStringExtra("title")?.takeIf { it.isNotBlank() }
                ?: if (webAudioKeepAliveActive) webAudioTitle else currentTitle
            val subtitle = intent?.getStringExtra("artist")?.takeIf { it.isNotBlank() }
                ?: if (webAudioKeepAliveActive) webAudioArtist else currentArtist
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_tigerbeats)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()
        }
        promoteForeground(quickNotif)
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.action) {
                if (player != null) {
                    pausePlayback()
                } else if (webAudioKeepAliveActive) {
                    dispatchWebAudioControl("pause")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        YouTubeGatewayClient.bindContext(this)
        val prefs = getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE)
        ListeningEffects.Profile.fromId(prefs.getString("profile", null))?.let { profile = it }
        earGuardEnabled = prefs.getBoolean("earguard_enabled", false)
        crossfadeEnabled = prefs.getBoolean("crossfade_enabled", true)
        noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.fromId(prefs.getString("noise_cancel_mode", "off"))
        humFilterHz = prefs.getInt("hum_filter_hz", 0).let { if (it == 50 || it == 60) it else 0 }
        val rv = ReVancedEngine.getSettings(this)
        skipSilenceEnabled = rv.skipSilenceEnabled
        loudnessBoostDb = rv.loudnessBoostDb

        refreshAudioRouteAndSpatializer(publishIfChanged = false)
        syncFloatDspConfig()
        registerAudioRouteMonitors()

        ensureNotificationChannel()
        initMediaSession()
        bgExecutor.submit {
            try {
                val appCtx = applicationContext
                LiquidThemePalette.createFallbackArtwork(appCtx, LiquidThemePalette.forContext(appCtx))
            } catch (_: Throwable) {}
        }
        try {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Exception) {}
    }

    private fun registerAudioRouteMonitors() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshAudioRouteAndSpatializer(publishIfChanged = true)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshAudioRouteAndSpatializer(publishIfChanged = true)
                }
            }
            audioDeviceCallback = cb
            am.registerAudioDeviceCallback(cb, mainHandler)
        } catch (_: Throwable) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val sp = am.spatializer
                val listener = object : Spatializer.OnSpatializerStateChangedListener {
                    override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                        mainHandler.post { refreshAudioRouteAndSpatializer(publishIfChanged = true) }
                    }

                    override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                        mainHandler.post { refreshAudioRouteAndSpatializer(publishIfChanged = true) }
                    }
                }
                spatializerListener = listener
                sp.addOnSpatializerStateChangedListener({ r -> mainHandler.post(r) }, listener)
            } catch (_: Throwable) {}
        }
    }

    private fun unregisterAudioRouteMonitors() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioDeviceCallback?.let { cb ->
            try { am.unregisterAudioDeviceCallback(cb) } catch (_: Throwable) {}
        }
        audioDeviceCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (spatializerListener as? Spatializer.OnSpatializerStateChangedListener)?.let { listener ->
                try { am.spatializer.removeOnSpatializerStateChangedListener(listener) } catch (_: Throwable) {}
            }
        }
        spatializerListener = null
    }

    private fun refreshAudioRouteAndSpatializer(publishIfChanged: Boolean) {
        val prevRoute = currentAudioRoute
        val prevSpatial = nativeSpatialActive
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var detectedRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER
        if (am != null) {
            try {
                val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                var hasBt = false
                var hasWired = false
                var hasUsb = false
                for (dev in outputs) {
                    when (dev.type) {
                        AudioDeviceInfo.TYPE_USB_HEADSET,
                        AudioDeviceInfo.TYPE_USB_DEVICE -> hasUsb = true
                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                        AudioDeviceInfo.TYPE_WIRED_HEADSET -> hasWired = true
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> hasBt = true
                        else -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                            ) {
                                hasBt = true
                            }
                        }
                    }
                }
                detectedRoute = when {
                    hasUsb -> ArmacoFloatDspProcessor.AudioRoute.USB_AUDIO
                    hasWired -> ArmacoFloatDspProcessor.AudioRoute.WIRED_DAC
                    hasBt -> ArmacoFloatDspProcessor.AudioRoute.BLUETOOTH
                    else -> ArmacoFloatDspProcessor.AudioRoute.SPEAKER
                }
            } catch (_: Throwable) {}
        }
        var detectedSpatial = false
        if (am != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && detectedRoute.isHeadphone) {
            try {
                val sp = am.spatializer
                detectedSpatial = sp.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE &&
                    sp.isAvailable && sp.isEnabled
            } catch (_: Throwable) {}
        }
        currentAudioRoute = detectedRoute
        nativeSpatialActive = detectedSpatial
        if (prevRoute != currentAudioRoute || prevSpatial != nativeSpatialActive) {
            syncFloatDspConfig()
            player?.let { exo ->
                if (ready) {
                    applyAllEffects(exo)
                    applyVolume()
                }
            }
            if (publishIfChanged && player != null) {
                updateMediaSessionAndNotification()
            }
        }
    }

    private fun syncFloatDspConfig() {
        floatDspProcessor.updateConfig {
            ArmacoFloatDspProcessor.DspConfig(
                profile = profile,
                tuning = customTuning,
                earGuardEnabled = earGuardEnabled,
                loudnessBoostDb = loudnessBoostDb,
                noiseCancelMode = noiseCancelMode,
                humFilterHz = humFilterHz,
                audioRoute = currentAudioRoute,
                nativeSpatialActive = nativeSpatialActive
            )
        }
    }

    private fun applyAllEffects(exo: ExoPlayer) {
        syncFloatDspConfig()
        effects.apply(
            player = exo,
            profile = profile,
            earGuardEnabled = earGuardEnabled,
            tuning = customTuning,
            loudnessBoostDb = loudnessBoostDb,
            floatDspActive = floatDspProcessor.isFloatPipelineActive,
            nativeSpatialActive = nativeSpatialActive
        )
    }

    private fun dispatchWebAudioControl(command: String) {
        val snap = JSONObject()
            .put("state", "webaudio_control")
            .put("webAudioCommand", command)
            .put("elapsedRealtime", SystemClock.elapsedRealtime())
        snapshot = snap
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "TigerBeatsMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (player != null) resumePlayback() else if (webAudioKeepAliveActive) dispatchWebAudioControl("play")
                }
                override fun onPause() {
                    if (player != null) pausePlayback() else if (webAudioKeepAliveActive) dispatchWebAudioControl("pause")
                }
                override fun onSkipToNext() {
                    if (player != null) skipToNextTrack() else if (webAudioKeepAliveActive) dispatchWebAudioControl("next")
                }
                override fun onSkipToPrevious() {
                    if (player != null) skipToPreviousTrack() else if (webAudioKeepAliveActive) dispatchWebAudioControl("prev")
                }
                override fun onFastForward() = seekPlaybackBy(10_000)
                override fun onRewind() = seekPlaybackBy(-10_000)
                override fun onSeekTo(pos: Long) = seekPlaybackTo(pos.toInt())
                override fun onStop() {
                    if (webAudioKeepAliveActive && player == null) {
                        dispatchWebAudioControl("stop")
                        stopWebAudioKeepAliveNow()
                    } else {
                        clearNotificationAndStop()
                    }
                }
            })
            isActive = true
        }
    }

    private fun stopServiceForStartId(startId: Int, defer: Boolean) {
        val runStop = {
            if (player == null && !webAudioKeepAliveActive) {
                mediaSession?.isActive = false
                if (foreground) {
                    try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                    foreground = false
                }
                lastPostedNotification = null
                stopSelfResult(startId)
            }
        }
        if (defer) {
            mainHandler.post(runStop)
        } else {
            runStop()
        }
    }

    private fun stopWebAudioKeepAliveNow(deferStop: Boolean = false, targetStartId: Int = latestStartId) {
        mainHandler.removeCallbacks(handoffCleanupRunnable)
        webAudioKeepAliveActive = false
        webAudioKeepAliveRunning = false
        releasePlaybackLocks()
        mediaSession?.isActive = false
        val appCtx = applicationContext
        if (!bgExecutor.isShutdown) {
            runCatching {
                bgExecutor.execute {
                    try {
                        TigerBeatsStudioWidgetProvider.updateAllWidgets(appCtx, "TigerBeats Studio", "Ready", "Stopped", false, null)
                    } catch (_: Exception) {}
                }
            }
        }
        stopServiceForStartId(targetStartId, deferStop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val needsFgsContract = requiresForegroundContract(intent)
        // CRITICAL: Satisfy Android's startForegroundService() 5-second contract synchronously
        // BEFORE any URI validation, early return, queue parsing, or artwork work.
        promoteForegroundImmediatelyIfRequired(intent)

        when (intent?.action) {
            ACTION_PLAY_URI -> {
                val uri = intent.data
                if (uri == null || !isPlayableAudioUri(uri)) {
                    clearNotificationAndStop(deferStop = needsFgsContract, targetStartId = startId)
                    return START_NOT_STICKY
                }
                mainHandler.removeCallbacks(handoffCleanupRunnable)
                currentRequestId = intent.getIntExtra("request_id", 0)
                currentUserAgent = intent.getStringExtra("user_agent")
                fallbackStreamUrl = intent.getStringExtra("fallback_url")?.takeIf { it.startsWith("https://") }
                fallbackUserAgent = intent.getStringExtra("fallback_user_agent")
                val artworkUrl = intent.getStringExtra("artwork_url")
                currentVideoId = intent.getStringExtra("video_id")?.takeIf { it.length == 11 }
                    ?: extractVideoIdFromArtworkUrl(artworkUrl)
                loadQueue(intent.getStringExtra("queue"))
                val requestedSpeed = intent.getFloatExtra("speed", Float.NaN)
                speed = if (requestedSpeed.isFinite() && requestedSpeed in 0.5f..2.0f) {
                    requestedSpeed
                } else {
                    profile.rate
                }
                val isSpeechExtra = if (intent.hasExtra("is_speech")) intent.getBooleanExtra("is_speech", false) else null
                playUri(uri, intent.getStringExtra("title"), intent.getStringExtra("artist"), artworkUrl, isSpeechOverride = isSpeechExtra)
            }
            ACTION_STOP_CLEAR -> {
                val expectedUri = intent.getStringExtra("expected_uri")
                val expectedRequestId = intent.getIntExtra("expected_request_id", 0)
                val isTargetedNativeHandoff = expectedUri != null || expectedRequestId != 0
                if (player == null && webAudioKeepAliveActive) {
                    // Only stop active WebAudio Studio Mix when user explicitly taps Stop (untargeted),
                    // NEVER when a targeted native-to-Studio handoff arrives after WebAudio already took over.
                    if (!isTargetedNativeHandoff) {
                        dispatchWebAudioControl("stop")
                        stopWebAudioKeepAliveNow(deferStop = needsFgsContract, targetStartId = startId)
                    }
                    return if (webAudioKeepAliveActive) START_STICKY else START_NOT_STICKY
                }
                if ((expectedUri == null || expectedUri == currentUri()) &&
                    (expectedRequestId == 0 || expectedRequestId == currentRequestId)
                ) {
                    if (isTargetedNativeHandoff) {
                        releasePlayer()
                        publishSnapshot("stopped", 0, 0, null)
                        if (webAudioKeepAliveActive) {
                            showWebAudioKeepAliveNotification()
                        } else {
                            // Keep service alive briefly during Native -> Studio Mix handoff so
                            // start/promote requests never race a teardown.
                            mainHandler.removeCallbacks(handoffCleanupRunnable)
                            mainHandler.postDelayed(handoffCleanupRunnable, 4_000L)
                        }
                    } else {
                        clearNotificationAndStop(deferStop = needsFgsContract, targetStartId = startId)
                    }
                }
            }
            ACTION_EARGUARD -> {
                earGuardEnabled = intent.getBooleanExtra("enabled", true)
                getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE)
                    .edit().putBoolean("earguard_enabled", earGuardEnabled).apply()
                syncFloatDspConfig()
                player?.let { exo ->
                    if (ready) {
                        applyAllEffects(exo)
                        applyVolume()
                    }
                }
                if (player != null) updateMediaSessionAndNotification()
            }
            ACTION_NOISE_CANCEL -> {
                val modeStr = intent.getStringExtra("mode")
                if (modeStr != null) {
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.fromId(modeStr)
                }
                if (intent.hasExtra("hum_hz")) {
                    val h = intent.getIntExtra("hum_hz", 0)
                    humFilterHz = if (h == 50 || h == 60) h else 0
                }
                getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE).edit()
                    .putString("noise_cancel_mode", noiseCancelMode.id)
                    .putInt("hum_filter_hz", humFilterHz)
                    .apply()
                syncFloatDspConfig()
                if (player != null) {
                    updateMediaSessionAndNotification()
                } else {
                    publishSnapshot("idle", 0L, 0L, null)
                }
            }
            ACTION_SKIP_SILENCE -> {
                skipSilenceEnabled = intent.getBooleanExtra("enabled", false)
                ReVancedEngine.updateSettings(this) { it.copy(skipSilenceEnabled = skipSilenceEnabled) }
                try { player?.skipSilenceEnabled = skipSilenceEnabled } catch (_: Exception) {}
                if (player != null) updateMediaSessionAndNotification()
            }
            ACTION_LOUDNESS_BOOST -> {
                loudnessBoostDb = intent.getIntExtra("db", 0).coerceIn(0, 9)
                ReVancedEngine.updateSettings(this) { it.copy(loudnessBoostDb = loudnessBoostDb) }
                syncFloatDspConfig()
                player?.let { exo ->
                    if (ready) {
                        applyAllEffects(exo)
                        applyVolume()
                    }
                }
                if (player != null) updateMediaSessionAndNotification()
            }
            ACTION_SLEEP_TIMER -> {
                val minutes = intent.getIntExtra("minutes", 0).coerceIn(0, 180)
                sleepFadeMultiplier = 1f
                sleepTimerEndRealtimeMs = if (minutes > 0) {
                    SystemClock.elapsedRealtime() + minutes * 60_000L
                } else {
                    0L
                }
                applyVolume()
                if (player != null) updateMediaSessionAndNotification()
            }
            ACTION_ARMACO_TUNING -> {
                val enabled = intent.getBooleanExtra("enabled", true)
                val bass = intent.getIntExtra("bass", 0).coerceIn(-12, 12)
                val treble = intent.getIntExtra("treble", 0).coerceIn(-12, 12)
                val spatial = intent.getIntExtra("spatial", 0).coerceIn(0, 100)
                customTuning = if (enabled) {
                    ListeningEffects.CustomTuning(
                        bassMb = bass * 35,
                        trebleMb = treble * 35,
                        spatialSendBoost = (spatial / 100f) * 0.14f
                    )
                } else {
                    ListeningEffects.CustomTuning()
                }
                profile = if (enabled) ListeningEffects.Profile.CINEMA else ListeningEffects.Profile.ARMACO_REFERENCE
                syncFloatDspConfig()
                player?.let { exo ->
                    if (ready) {
                        applyAllEffects(exo)
                        applyVolume()
                    }
                }
                if (player != null) updateMediaSessionAndNotification()
            }
            ACTION_REFRESH_THEME -> {
                BackgroundPlayCardController.refreshIfShowing(this)
                if (player != null) {
                    updateMediaSessionAndNotification()
                } else if (webAudioKeepAliveActive) {
                    showWebAudioKeepAliveNotification()
                } else {
                    TigerBeatsStudioWidgetProvider.refreshAllWidgets(this)
                    stopServiceForStartId(startId, needsFgsContract)
                }
            }
            ACTION_UI_LISTENING -> {
                val listening = intent.getBooleanExtra("listening", false)
                uiListening = listening
                if (listening && isPlaying()) {
                    mainHandler.removeCallbacks(progressTicker)
                    mainHandler.post(progressTicker)
                }
            }
            ACTION_WEBAUDIO_KEEPALIVE -> {
                val active = intent.getBooleanExtra("active", false)
                val title = intent.getStringExtra("title")?.takeIf { it.isNotBlank() }
                val artist = intent.getStringExtra("artist")?.takeIf { it.isNotBlank() }
                if (title != null) {
                    webAudioTitle = title
                    webAudioTitleSnapshot = title
                }
                if (artist != null) {
                    webAudioArtist = artist
                    webAudioArtistSnapshot = artist
                }
                BackgroundPlayCardController.updateWebAudioState(active, title, artist)
                if (active) {
                    mainHandler.removeCallbacks(handoffCleanupRunnable)
                    // WebAudio Studio Mix is actively playing — cleanly release any lingering native ExoPlayer
                    // so Studio Mix takes over the Foreground Service, MediaSession, and PARTIAL_WAKE_LOCK
                    // without double-playback or notification conflicts.
                    if (player != null) {
                        releasePlayer()
                    }
                    webAudioKeepAliveActive = true
                    webAudioKeepAliveRunning = true
                    // Do NOT call AudioManager.requestAudioFocus here because Chromium's WebAudio
                    // engine already owns OS audio focus in this process — requesting a second
                    // focus in the same process causes self-eviction & audio cuts on backgrounding!
                    abandonPlaybackAudioFocus()
                    acquirePlaybackLocks(needsWifi = false)
                    showWebAudioKeepAliveNotification()
                } else {
                    webAudioKeepAliveActive = false
                    webAudioKeepAliveRunning = false
                    if (player != null) return START_STICKY
                    releasePlaybackLocks()
                    mediaSession?.isActive = false
                    TigerBeatsStudioWidgetProvider.updateAllWidgets(this, webAudioTitle, webAudioArtist, "Paused", false, null)
                    stopServiceForStartId(startId, needsFgsContract)
                }
            }
            else -> {
                if (player == null) {
                    if (webAudioKeepAliveActive) {
                        when (intent?.action) {
                            ACTION_TOGGLE_PLAY -> {
                                dispatchWebAudioControl("toggle")
                                return START_STICKY
                            }
                            ACTION_PAUSE -> {
                                dispatchWebAudioControl("pause")
                                return START_STICKY
                            }
                            ACTION_PREV -> {
                                dispatchWebAudioControl("prev")
                                return START_STICKY
                            }
                            ACTION_NEXT -> {
                                dispatchWebAudioControl("next")
                                return START_STICKY
                            }
                        }
                    }
                    // Safely satisfy foreground contract if invoked via widget PendingIntent.getForegroundService while idle
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foreground) {
                        try {
                            val spec = LiquidThemePalette.forContext(this)
                            val idleNotif = NotificationCompat.Builder(this, CHANNEL_ID)
                                .setSmallIcon(R.drawable.ic_stat_tigerbeats)
                                .setContentTitle("TigerBeats Studio")
                                .setContentText("Opening MGarmac-o Studio…")
                                .setColor(spec.accentColor)
                                .setSilent(true)
                                .build()
                            promoteForeground(idleNotif)
                        } catch (_: Exception) {}
                    }
                    if (intent?.action == ACTION_TOGGLE_PLAY) {
                        try {
                            val launch = Intent(this, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            startActivity(launch)
                        } catch (_: Exception) {}
                    }
                    clearNotificationAndStop(deferStop = needsFgsContract, targetStartId = startId)
                } else when (intent?.action) {
                    ACTION_TOGGLE_PLAY -> if (isPlaying() || (!ready && playWhenReadyFlag)) pausePlayback() else resumePlayback()
                    ACTION_PAUSE -> pausePlayback()
                    ACTION_PREV -> skipToPreviousTrack()
                    ACTION_NEXT -> skipToNextTrack()
                    ACTION_SEEK -> seekPlaybackTo(intent.getIntExtra("position_ms", 0))
                    ACTION_SEEK_BY -> seekPlaybackBy(intent.getIntExtra("delta_ms", 0))
                    ACTION_REPEAT_MODE -> {
                        val m = intent.getStringExtra("mode")?.lowercase()
                        repeatMode = when (m) {
                            "one", "all", "off" -> m
                            else -> "off"
                        }
                        player?.repeatMode = toExoRepeatMode(repeatMode)
                        updateMediaSessionAndNotification()
                    }
                    ACTION_CROSSFADE -> {
                        crossfadeEnabled = intent.getBooleanExtra("enabled", true)
                        getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE)
                            .edit().putBoolean("crossfade_enabled", crossfadeEnabled).apply()
                        updateMediaSessionAndNotification()
                    }
                    ACTION_RATE -> setPlaybackRate(intent.getFloatExtra("speed", 1f))
                    ACTION_PROFILE -> {
                        val reqId = intent.getIntExtra("request_id", 0)
                        if (reqId == 0 || reqId == currentRequestId) {
                            setProfile(intent.getStringExtra("profile"))
                        }
                    }
                }
            }
        }
        return if (player != null || webAudioKeepAliveActive) START_STICKY else START_NOT_STICKY
    }

    private fun extractVideoIdFromArtworkUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return Regex("/vi/([A-Za-z0-9_-]{11})/").find(url)?.groupValues?.get(1)
    }

    private fun currentUri(): String =
        if (currentIndex in queueUris.indices) queueUris[currentIndex].toString() else ""

    private fun loadQueue(json: String?) {
        queueUris.clear()
        queueTitles.clear()
        queueArtists.clear()
        currentIndex = -1
        if (json.isNullOrBlank()) return
        try {
            val items = JSONArray(json)
            val seen = HashSet<Uri>(items.length().coerceAtMost(500))
            for (i in 0 until items.length().coerceAtMost(500)) {
                val item = items.optJSONObject(i) ?: continue
                val uri = Uri.parse(item.optString("uri", ""))
                if (!isPlayableAudioUri(uri) || !seen.add(uri)) continue
                queueUris.add(uri)
                queueTitles.add(item.optString("title", "Audio Track"))
                queueArtists.add(item.optString("artist", "TigerBeats Studio"))
            }
        } catch (e: Exception) {
            Log.w("TigerBeatsPlayback", "Ignoring invalid playback queue", e)
        }
    }

    private fun loadArtworkAndSponsorBlockAsync(uri: Uri, artworkUrl: String?, videoId: String?, reqId: Int) {
        currentArtwork = null
        activeSponsorSegments = emptyList()
        lastSkippedSegmentEndSec = -1.0

        bgExecutor.execute {
            val bmp = try {
                if (isLocalAudioUri(uri)) {
                    extractEmbeddedArtwork(uri)
                } else if (!artworkUrl.isNullOrBlank() && artworkUrl.startsWith("https://")) {
                    fetchRemoteArtwork(artworkUrl)
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                mainHandler.post {
                    if (currentRequestId == reqId && player != null) {
                        currentArtwork = bmp
                        sharedArtwork = bmp
                        updateMediaSessionAndNotification()
                    }
                }
            }
        }

        if (!videoId.isNullOrBlank() && ReVancedEngine.getSettings(this).sponsorBlockEnabled) {
            bgExecutor.execute {
                val segs = ReVancedEngine.fetchSponsorSegments(videoId)
                if (segs.isNotEmpty()) {
                    mainHandler.post {
                        if (currentRequestId == reqId && player != null) {
                            activeSponsorSegments = segs
                        }
                    }
                }
            }
        }
    }

    private fun extractEmbeddedArtwork(uri: Uri): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                mmr.setDataSource(pfd.fileDescriptor)
                val bytes = mmr.embeddedPicture ?: return null
                decodeScaledBitmap(bytes, 256)
            }
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun fetchRemoteArtwork(url: String): Bitmap? {
        return try {
            val req = Request.Builder().url(url).build()
            YouTubeGatewayClient.defaultClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.size > 2_000_000) return null
                decodeScaledBitmap(bytes, 256)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun buildExoPlayer(userAgent: String?): ExoPlayer {
        val ua = userAgent?.takeIf { it.isNotBlank() } ?: YouTubeGatewayClient.UA_CHROME_MOBILE
        val isWebUa = ua.contains("Mozilla/5.0", ignoreCase = true)
        val exoHttpClient = YouTubeGatewayClient.defaultClient.newBuilder()
            .addInterceptor { chain ->
                val orig = chain.request()
                val host = orig.url.host.lowercase()
                if (isWebUa && host.endsWith("googlevideo.com")) {
                    val b = orig.newBuilder()
                        .header("Origin", "https://www.youtube.com")
                        .header("Referer", "https://www.youtube.com/")
                    PoTokenManager.getYouTubeCookieHeader()?.let { cookie ->
                        b.header("Cookie", cookie)
                    }
                    chain.proceed(b.build())
                } else {
                    chain.proceed(orig)
                }
            }
            .build()
        val httpFactory = OkHttpDataSource.Factory(exoHttpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(mapOf("Accept" to "*/*"))
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val btActive = isBluetoothOutputActive()
                val useFloatOut = !forcePcm16Fallback && !btActive
                floatDspProcessor.outputPcm16 = !useFloatOut
                lastBuiltForBluetooth = btActive
                // Bluetooth-safe 250ms-600ms / 2x buffer reduces A2DP jitter & stalls; wired/speaker keeps deep 500ms-1.2s / 4x buffer.
                val bufferSizeProvider = if (btActive) {
                    DefaultAudioTrackBufferSizeProvider.Builder()
                        .setMinPcmBufferDurationUs(250_000)
                        .setMaxPcmBufferDurationUs(600_000)
                        .setPcmBufferMultiplicationFactor(2)
                        .build()
                } else {
                    DefaultAudioTrackBufferSizeProvider.Builder()
                        .setMinPcmBufferDurationUs(500_000)
                        .setMaxPcmBufferDurationUs(1_200_000)
                        .setPcmBufferMultiplicationFactor(4)
                        .build()
                }
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(useFloatOut)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioTrackBufferSizeProvider(bufferSizeProvider)
                    .setAudioProcessors(if (bypassFloatDspFallback) emptyArray() else arrayOf(floatDspProcessor))
                    .build()
            }
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_AUTO)
            .build()

        val constrainedRam = isConstrainedMemory()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (constrainedRam) 22_000 else 30_000, // Deep anti-stutter buffer under harsh CPU/RAM load
                if (constrainedRam) 48_000 else 90_000, // Capped max buffer on low-RAM devices to prevent OOM
                850,                                     // Ultra-snappy instant track start & seek without initial glitch
                2_000                                    // Fast clean rebuffer recovery with anti-stutter hysteresis
            )
            .setTargetBufferBytes(if (constrainedRam) 4 * 1024 * 1024 else 12 * 1024 * 1024)
            .setBackBuffer(if (constrainedRam) 4_000 else 10_000, !constrainedRam)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            // Unified AudioFocus handler below owns focus + smooth -24 dB duck / 2.0 s ramp-back
            // so notifications/calls never trigger hard step-ducks or fight Cinema/SystemArmaco.
            .setAudioAttributes(audioAttrs, false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                skipSilenceEnabled = this@ArmacoPlaybackService.skipSilenceEnabled
                setPauseAtEndOfMediaItems(false)
                repeatMode = toExoRepeatMode(this@ArmacoPlaybackService.repeatMode)
                // Explicitly disable OEM hardware audio offload so ARMAC-O 32-bit Float DSP & gapless
                // transitions are never silently bypassed by Qualcomm/MediaTek audio HAL offload paths.
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setAudioOffloadPreferences(
                        TrackSelectionParameters.AudioOffloadPreferences.Builder()
                            .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                            .build()
                    )
                    .build()
                runCatching {
                    preloadConfiguration = ExoPlayer.PreloadConfiguration(5_000_000L)
                }
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioSinkError(
                        eventTime: AnalyticsListener.EventTime,
                        audioSinkError: Exception
                    ) {
                        Log.w("TigerBeatsPlayback", "AudioSink warning: ${audioSinkError.message}")
                    }
                })
            }
        playerUserAgent = ua
        attachPlayerListener(exo)
        return exo
    }

    private fun attachPlayerListener(exo: ExoPlayer) {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player != exo) return
                val activeUri = activePlaybackUri
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        buffering = true
                        acquirePlaybackLocks(needsWifi = isRemoteStreamUri(activeUri))
                        updateMediaSessionAndNotification()
                    }
                    Player.STATE_READY -> {
                        val firstReady = !ready
                        ready = true
                        buffering = false
                        completed = false
                        if (firstReady) {
                            applyAllEffects(exo)
                            broadcastAudioEffectSession(true, exo.audioSessionId)
                            applyRate(speed)
                            pendingSeekMs?.let { seekMs ->
                                if (seekMs > 0L) exo.seekTo(seekMs)
                                pendingSeekMs = null
                            }
                            fadeVolumeTo(exo, targetVolumeGain(), fromGain = 0.0f, durationMs = RESUME_FADE_MS)
                        }
                        if (exo.isPlaying) {
                            acquirePlaybackLocks(needsWifi = isRemoteStreamUri(activeUri))
                            mainHandler.removeCallbacks(progressTicker)
                            mainHandler.postDelayed(progressTicker, if (uiListening) 500L else 1200L)
                        }
                        updateMediaSessionAndNotification()
                    }
                    Player.STATE_ENDED -> {
                        mainHandler.removeCallbacks(progressTicker)
                        when {
                            repeatMode == "one" && playWhenReadyFlag -> {
                                completed = false
                                exo.seekTo(0L)
                                exo.play()
                                updateMediaSessionAndNotification()
                            }
                            exo.mediaItemCount <= 1 && queueUris.size > 1 && playWhenReadyFlag &&
                                (currentIndex < queueUris.lastIndex || repeatMode == "all") -> {
                                skipToNextTrack()
                            }
                            repeatMode == "all" && playWhenReadyFlag -> {
                                completed = false
                                exo.seekTo(0L)
                                exo.play()
                                updateMediaSessionAndNotification()
                            }
                            else -> {
                                completed = true
                                playWhenReadyFlag = false
                                releasePlaybackLocks()
                                updateMediaSessionAndNotification()
                            }
                        }
                    }
                    Player.STATE_IDLE -> {
                        buffering = false
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player != exo) return
                val idx = exo.currentMediaItemIndex
                if (idx !in queueUris.indices) return
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                ) {
                    currentIndex = idx
                    val uri = queueUris[idx]
                    activePlaybackUri = uri
                    currentTitle = queueTitles[idx]
                    currentArtist = queueArtists[idx]
                    currentContentIsSpeech = isLikelySpeechTrack(currentTitle, currentArtist)
                    activeArtworkUrl = null
                    currentVideoId = null
                    fallbackStreamUrl = null
                    fallbackUserAgent = null
                    completed = false
                    currentRequestId = nextRequestId.incrementAndGet()
                    loadArtworkAndSponsorBlockAsync(uri, null, null, currentRequestId)
                    acquirePlaybackLocks(needsWifi = isRemoteStreamUri(uri))
                    updateMediaSessionAndNotification()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player != exo) return
                val activeUri = activePlaybackUri
                if (isPlaying) {
                    acquirePlaybackLocks(needsWifi = isRemoteStreamUri(activeUri))
                    mainHandler.removeCallbacks(progressTicker)
                    mainHandler.postDelayed(progressTicker, if (uiListening) 500L else 1200L)
                } else {
                    mainHandler.removeCallbacks(progressTicker)
                    // Keep WakeLock held while playWhenReadyFlag or buffering is true so brief
                    // transitions / seeks / rebuffers never drop CPU wake protection in background.
                    if (!buffering && !playWhenReadyFlag && !webAudioKeepAliveActive) {
                        releasePlaybackLocks()
                    }
                }
                updateMediaSessionAndNotification()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (player == exo && audioSessionId > 0) {
                    applyAllEffects(exo)
                    broadcastAudioEffectSession(true, audioSessionId)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player != exo) return
                val activeUri = activePlaybackUri
                val artworkUrl = activeArtworkUrl
                Log.w("TigerBeatsPlayback", "ExoPlayer error (${error.errorCodeName}): ${error.message}")
                val resumePosMs = try {
                    exo.currentPosition.takeIf { it > 1500L } ?: 0L
                } catch (_: Exception) {
                    0L
                }
                val backup = fallbackStreamUrl
                if (isRemoteStreamUri(activeUri) && !backup.isNullOrBlank()) {
                    fallbackStreamUrl = null
                    currentUserAgent = fallbackUserAgent ?: YouTubeGatewayClient.UA_CHROME_MOBILE
                    playUri(Uri.parse(backup), currentTitle, currentArtist, artworkUrl, initialSeekMs = resumePosMs, isRetry = true)
                    return
                }
                val vid = currentVideoId
                if (isRemoteStreamUri(activeUri) && !vid.isNullOrBlank()) {
                    currentVideoId = null // Only try live stream re-resolution once per track
                    YouTubeGatewayClient.invalidateStreamCache(vid)
                    val reqId = currentRequestId
                    buffering = true
                    updateMediaSessionAndNotification()
                    bgExecutor.execute {
                        val recovered = YouTubeGatewayClient.resolveAudioStream(
                            videoId = vid,
                            bypassCache = true,
                            fallbackTitle = currentTitle,
                            fallbackAuthor = currentArtist
                        ) ?: SealYtDlpEngine.resolveAudioStreamFallback(this@ArmacoPlaybackService, vid)
                        mainHandler.post {
                            if (currentRequestId != reqId) return@post
                            if (recovered != null) {
                                currentUserAgent = recovered.userAgent
                                playUri(
                                    Uri.parse(recovered.streamUrl),
                                    currentTitle.ifBlank { recovered.title },
                                    currentArtist.ifBlank { recovered.author },
                                    artworkUrl,
                                    initialSeekMs = resumePosMs,
                                    isRetry = true
                                )
                            } else {
                                failPlayback("Could not buffer this ad-free audio stream. Try Preview or MP3 Convert.")
                            }
                        }
                    }
                    return
                }
                // Harsh-condition 1-shot sink recovery for local/mixed tracks (e.g. transient AudioTrack/decoder or float HAL pressure)
                if (!isRemoteStreamUri(activeUri) && activeUri != null && !localSinkRetryUsed) {
                    localSinkRetryUsed = true
                    forcePcm16Fallback = true
                    bypassFloatDspFallback = true
                    val reqId = currentRequestId
                    val retryTitle = currentTitle
                    val retryArtist = currentArtist
                    Log.w("TigerBeatsPlayback", "Attempting 1-shot harsh-condition audio sink recovery at ${resumePosMs}ms (pcm16Fallback=$forcePcm16Fallback, bypassDsp=$bypassFloatDspFallback)")
                    releasePlayer()
                    mainHandler.postDelayed({
                        if (currentRequestId == reqId) {
                            playUri(
                                activeUri,
                                retryTitle,
                                retryArtist,
                                artworkUrl,
                                initialSeekMs = resumePosMs,
                                isRetry = true
                            )
                        }
                    }, 420L)
                    return
                }
                val msg = if (isRemoteStreamUri(activeUri)) {
                    "Could not buffer this ad-free audio stream. Try Preview or MP3 Convert."
                } else {
                    "Could not play this local track."
                }
                failPlayback(msg)
            }
        })
    }

    private fun isBluetoothOutputActive(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var hasWiredOrUsb = false
            var hasBt = false
            for (dev in outputs) {
                when (dev.type) {
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET -> hasWiredOrUsb = true
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> hasBt = true
                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                    ) {
                        hasBt = true
                    }
                }
            }
            if (hasBt && !hasWiredOrUsb) return true
            @Suppress("DEPRECATION")
            am.isBluetoothA2dpOn
        } catch (_: Throwable) {
            false
        }
    }

    private fun isConstrainedMemory(): Boolean {
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            if (am.isLowRamDevice) return true
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.lowMemory || mi.availMem < 384L * 1024L * 1024L
        } catch (_: Throwable) {
            false
        }
    }

    private fun toExoRepeatMode(mode: String): Int = when (mode) {
        "one" -> Player.REPEAT_MODE_ONE
        "all" -> Player.REPEAT_MODE_ALL
        else -> Player.REPEAT_MODE_OFF
    }

    private val unifiedAudioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            if (webAudioKeepAliveActive) return@post
            val exo = player ?: return@post
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true
                    val shouldResume = pausedByTransientFocus
                    pausedByTransientFocus = false
                    if (shouldResume && !isPlaying()) {
                        playWhenReadyFlag = true
                        if (completed) {
                            exo.seekTo(0L)
                            completed = false
                        }
                        applyRate(speed)
                        audioFocusDuckMultiplier = 0f
                        try { exo.volume = 0f } catch (_: Exception) {}
                        exo.play()
                        rampAudioFocusDuck(exo, targetMultiplier = 1f, durationMs = AUDIOFOCUS_RECOVERY_MS)
                        updateMediaSessionAndNotification()
                    } else if (audioFocusDuckMultiplier < 0.999f) {
                        rampAudioFocusDuck(exo, targetMultiplier = 1f, durationMs = AUDIOFOCUS_RECOVERY_MS)
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    hasAudioFocus = false
                    rampAudioFocusDuck(exo, targetMultiplier = DUCK_GAIN_MINUS_24DB, durationMs = AUDIOFOCUS_DUCK_MS)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasAudioFocus = false
                    val wasActive = isPlaying() || playWhenReadyFlag
                    pausedByTransientFocus = wasActive
                    if (wasActive) {
                        playWhenReadyFlag = false
                        mainHandler.removeCallbacks(progressTicker)
                        rampAudioFocusDuck(exo, targetMultiplier = DUCK_GAIN_MINUS_24DB, durationMs = AUDIOFOCUS_DUCK_MS) {
                            if (pausedByTransientFocus && player == exo) {
                                try { exo.pause() } catch (_: Exception) {}
                                updateMediaSessionAndNotification()
                            }
                        }
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    pausedByTransientFocus = false
                    abandonPlaybackAudioFocus()
                    pausePlayback()
                }
            }
        }
    }

    private fun requestPlaybackAudioFocus(): Boolean {
        if (webAudioKeepAliveActive) return false
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = audioFocusRequest ?: AudioFocusApi26.buildRequest(
                    unifiedAudioFocusListener,
                    mainHandler
                ).also { audioFocusRequest = it }
                AudioFocusApi26.request(am, req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    unifiedAudioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }
            val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            hasAudioFocus = granted
            if (granted) {
                pausedByTransientFocus = false
            }
            granted
        } catch (_: Throwable) {
            false
        }
    }

    private fun abandonPlaybackAudioFocus() {
        cancelDuckFade()
        audioFocusDuckMultiplier = 1f
        hasAudioFocus = false
        pausedByTransientFocus = false
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { AudioFocusApi26.abandon(am, it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(unifiedAudioFocusListener)
            }
        } catch (_: Throwable) {}
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object AudioFocusApi26 {
        fun buildRequest(
            listener: AudioManager.OnAudioFocusChangeListener,
            handler: Handler
        ): android.media.AudioFocusRequest =
            android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(listener, handler)
                .build()

        fun request(am: AudioManager, req: Any): Int =
            am.requestAudioFocus(req as android.media.AudioFocusRequest)

        fun abandon(am: AudioManager, req: Any) {
            am.abandonAudioFocusRequest(req as android.media.AudioFocusRequest)
        }
    }

    private fun cancelDuckFade() {
        duckFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        duckFadeRunnable = null
    }

    private fun cancelCrossfade() {
        crossfadeRunnable?.let { mainHandler.removeCallbacks(it) }
        crossfadeRunnable = null
    }

    private fun rampAudioFocusDuck(
        exo: ExoPlayer,
        targetMultiplier: Float,
        durationMs: Long,
        onComplete: (() -> Unit)? = null
    ) {
        cancelDuckFade()
        val start = audioFocusDuckMultiplier.coerceIn(0f, 1f)
        val target = targetMultiplier.coerceIn(0f, 1f)
        if (durationMs <= 0L || kotlin.math.abs(target - start) < 0.001f) {
            audioFocusDuckMultiplier = target
            try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
            onComplete?.invoke()
            return
        }
        val stepMs = if (durationMs <= 40L) 7L else 40L
        val steps = (durationMs / stepMs).toInt().coerceIn(3, 50)
        var step = 0
        val runnable = object : Runnable {
            override fun run() {
                if (player != exo) {
                    duckFadeRunnable = null
                    return
                }
                step++
                val t = (step.toFloat() / steps.toFloat()).coerceIn(0f, 1f)
                val eased = if (target < start) {
                    equalPowerFadeOutGain(t)
                } else {
                    equalPowerFadeInGain(t)
                }
                audioFocusDuckMultiplier = if (target < start) {
                    (target + (start - target) * eased).coerceIn(0f, 1f)
                } else {
                    (start + (target - start) * eased).coerceIn(0f, 1f)
                }
                try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
                if (step < steps) {
                    mainHandler.postDelayed(this, stepMs)
                } else {
                    audioFocusDuckMultiplier = target
                    try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
                    duckFadeRunnable = null
                    onComplete?.invoke()
                }
            }
        }
        duckFadeRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun runEqualPowerCrossfade(
        exo: ExoPlayer,
        durationMs: Long,
        switchAction: () -> Unit
    ) {
        cancelCrossfade()
        cancelVolumeFade()
        if (durationMs <= 0L) {
            crossfadeGainMultiplier = 1f
            switchAction()
            try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
            return
        }
        val halfMs = (durationMs / 2L).coerceAtLeast(15L)
        val stepMs = 15L
        val halfSteps = (halfMs / stepMs).toInt().coerceAtLeast(4)
        var step = 0
        var switched = false
        val runnable = object : Runnable {
            override fun run() {
                if (player != exo) {
                    crossfadeRunnable = null
                    return
                }
                step++
                if (!switched) {
                    val t = (step.toFloat() / halfSteps.toFloat()).coerceIn(0f, 1f)
                    crossfadeGainMultiplier = equalPowerFadeOutGain(t)
                    try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
                    if (step >= halfSteps) {
                        switched = true
                        step = 0
                        crossfadeGainMultiplier = 0f
                        try { exo.volume = 0f } catch (_: Exception) {}
                        switchAction()
                    }
                    mainHandler.postDelayed(this, stepMs)
                } else {
                    val t = (step.toFloat() / halfSteps.toFloat()).coerceIn(0f, 1f)
                    crossfadeGainMultiplier = equalPowerFadeInGain(t)
                    try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
                    if (step < halfSteps) {
                        mainHandler.postDelayed(this, stepMs)
                    } else {
                        crossfadeGainMultiplier = 1f
                        try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
                        crossfadeRunnable = null
                    }
                }
            }
        }
        crossfadeRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun buildPlaylistMediaItems(): List<MediaItem> =
        queueUris.map { u ->
            MediaItem.Builder()
                .setMediaId(u.toString())
                .setUri(u)
                .build()
        }

    private fun switchToQueueIndexWithCrossfade(exo: ExoPlayer, targetIdx: Int, seekMs: Long = 0L) {
        if (targetIdx !in queueUris.indices) return
        val uri = queueUris[targetIdx]
        val title = queueTitles[targetIdx]
        val artist = queueArtists[targetIdx]
        currentIndex = targetIdx
        currentTitle = title
        currentArtist = artist
        currentContentIsSpeech = isLikelySpeechTrack(title, artist)
        activePlaybackUri = uri
        activeArtworkUrl = null
        fallbackStreamUrl = null
        fallbackUserAgent = null
        currentVideoId = null
        completed = false
        currentRequestId = nextRequestId.incrementAndGet()
        loadArtworkAndSponsorBlockAsync(uri, null, null, currentRequestId)
        acquirePlaybackLocks(needsWifi = isRemoteStreamUri(uri))
        requestPlaybackAudioFocus()

        val fadeMs = if (exo.isPlaying) {
            resolveCrossfadeDurationMs(crossfadeEnabled, currentContentIsSpeech)
        } else {
            0L
        }
        runEqualPowerCrossfade(exo, fadeMs) {
            if (player != exo) return@runEqualPowerCrossfade
            exo.setPauseAtEndOfMediaItems(false)
            exo.seekTo(targetIdx, seekMs.coerceAtLeast(0L))
            playWhenReadyFlag = true
            exo.playWhenReady = true
            if (fadeMs == 0L && !exo.isPlaying) {
                try { exo.volume = 0f } catch (_: Exception) {}
                exo.play()
                fadeVolumeTo(exo, targetVolumeGain(), fromGain = 0f, durationMs = RESUME_FADE_MS)
            }
            updateMediaSessionAndNotification()
        }
    }

    private fun playUri(
        uri: Uri,
        title: String?,
        artist: String?,
        artworkUrl: String? = null,
        initialSeekMs: Long = 0L,
        isSpeechOverride: Boolean? = null,
        isRetry: Boolean = false
    ) {
        val idx = queueUris.indexOf(uri)
        if (idx >= 0) {
            currentIndex = idx
        } else {
            queueUris.add(uri)
            queueTitles.add(title?.takeIf { it.isNotBlank() } ?: "Audio Track")
            queueArtists.add(artist?.takeIf { it.isNotBlank() } ?: "TigerBeats Studio")
            currentIndex = queueUris.lastIndex
        }
        currentTitle = title?.takeIf { it.isNotBlank() } ?: queueTitles[currentIndex]
        currentArtist = artist?.takeIf { it.isNotBlank() } ?: queueArtists[currentIndex]
        currentContentIsSpeech = isSpeechOverride ?: isLikelySpeechTrack(currentTitle, currentArtist)
        activePlaybackUri = uri
        activeArtworkUrl = artworkUrl
        if (!isRetry) {
            localSinkRetryUsed = false
            bypassFloatDspFallback = false
        }

        val effectiveUa = currentUserAgent?.takeIf { it.isNotBlank() } ?: YouTubeGatewayClient.UA_CHROME_MOBILE
        val btActiveNow = isBluetoothOutputActive()
        val canReuse = player != null &&
            playerUserAgent == effectiveUa &&
            lastBuiltForBluetooth == btActiveNow
        val reusablePlayer = if (canReuse) player else null
        val sameGaplessQueue = reusablePlayer != null &&
            loadedQueueSnapshot == queueUris &&
            currentIndex in 0 until reusablePlayer.mediaItemCount

        if (canReuse && !sameGaplessQueue) {
            cancelVolumeFade()
            cancelCrossfade()
            crossfadeGainMultiplier = 1f
            mainHandler.removeCallbacks(progressTicker)
            ready = false
            completed = false
            pendingSeekMs = null
        } else if (!canReuse) {
            releasePlayer()
        }

        if (initialSeekMs > 0L && !sameGaplessQueue) pendingSeekMs = initialSeekMs
        playWhenReadyFlag = true
        buffering = !sameGaplessQueue
        if (webAudioKeepAliveActive) {
            webAudioKeepAliveActive = false
            webAudioKeepAliveRunning = false
        }
        refreshAudioRouteAndSpatializer(publishIfChanged = false)
        syncFloatDspConfig()
        requestPlaybackAudioFocus()
        acquirePlaybackLocks(needsWifi = isRemoteStreamUri(uri))
        loadArtworkAndSponsorBlockAsync(uri, artworkUrl, currentVideoId, currentRequestId)

        try {
            updateMediaSessionAndNotification()
            if (sameGaplessQueue && reusablePlayer != null) {
                val fadeMs = if (reusablePlayer.isPlaying && reusablePlayer.currentMediaItemIndex != currentIndex) {
                    resolveCrossfadeDurationMs(crossfadeEnabled, currentContentIsSpeech)
                } else {
                    0L
                }
                runEqualPowerCrossfade(reusablePlayer, fadeMs) {
                    if (player != reusablePlayer) return@runEqualPowerCrossfade
                    reusablePlayer.setPauseAtEndOfMediaItems(false)
                    reusablePlayer.repeatMode = toExoRepeatMode(repeatMode)
                    reusablePlayer.seekTo(currentIndex, initialSeekMs.coerceAtLeast(0L))
                    reusablePlayer.playWhenReady = true
                    completed = false
                    if (fadeMs == 0L) {
                        fadeVolumeTo(reusablePlayer, targetVolumeGain(), fromGain = 0f, durationMs = RESUME_FADE_MS)
                    }
                    updateMediaSessionAndNotification()
                }
                return
            }

            val exo = reusablePlayer ?: buildExoPlayer(effectiveUa).also { player = it }
            val mediaItems = buildPlaylistMediaItems()
            val targetIdx = currentIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
            val startSeek = initialSeekMs.coerceAtLeast(0L)
            val applyQueue = {
                if (player == exo) {
                    exo.setPauseAtEndOfMediaItems(false)
                    exo.repeatMode = toExoRepeatMode(repeatMode)
                    // Media3 gapless playlist flow: replace timeline directly without stop()/clearMediaItems()
                    exo.setMediaItems(mediaItems, targetIdx, startSeek)
                    loadedQueueSnapshot = queueUris.toList()
                    exo.playWhenReady = true
                    exo.prepare()
                }
            }
            if (reusablePlayer != null && reusablePlayer.isPlaying) {
                val fadeMs = resolveCrossfadeDurationMs(crossfadeEnabled, currentContentIsSpeech)
                runEqualPowerCrossfade(reusablePlayer, fadeMs) {
                    applyQueue()
                }
            } else {
                crossfadeGainMultiplier = 1f
                try { exo.volume = 0f } catch (_: Exception) {}
                applyQueue()
            }
        } catch (e: Exception) {
            Log.w("TigerBeatsPlayback", "Could not open media URI", e)
            failPlayback("Could not open this audio track.")
        }
    }

    private fun isPlaying(): Boolean = try {
        player?.isPlaying == true
    } catch (_: Exception) {
        false
    }

    private fun resumePlayback() {
        val exo = player ?: return
        cancelVolumeFade()
        cancelCrossfade()
        crossfadeGainMultiplier = 1f
        playWhenReadyFlag = true
        if (completed) {
            exo.seekTo(0L)
            completed = false
        }
        requestPlaybackAudioFocus()
        applyRate(speed)
        // Start fade-in strictly from 0.0f over 18ms (15-20ms) to eliminate click/step on resume
        try { exo.volume = 0.0f } catch (_: Exception) {}
        exo.play()
        fadeVolumeTo(exo, targetVolumeGain(), fromGain = 0.0f, durationMs = RESUME_FADE_MS)
        updateMediaSessionAndNotification()
    }

    private fun pausePlayback() {
        val exo = player
        cancelVolumeFade()
        cancelCrossfade()
        playWhenReadyFlag = false
        mainHandler.removeCallbacks(progressTicker)
        if (exo == null) return
        val startGain = try { exo.volume.coerceIn(0f, 1f) } catch (_: Exception) { 0f }
        if (exo.isPlaying && startGain > 0.005f) {
            fadeVolumeTo(exo, 0.0f, fromGain = startGain, durationMs = 20L) {
                if (!playWhenReadyFlag && player == exo) {
                    try { exo.pause() } catch (_: Exception) {}
                    // Leave gain at 0.0f while paused so trailing HAL frames never pop/click
                    try { exo.volume = 0.0f } catch (_: Exception) {}
                    updateMediaSessionAndNotification()
                }
            }
        } else {
            try { exo.pause() } catch (_: Exception) {}
            try { exo.volume = 0.0f } catch (_: Exception) {}
            updateMediaSessionAndNotification()
        }
    }

    private fun seekPlaybackTo(positionMs: Int) {
        val exo = player ?: return
        if (!ready) {
            pendingSeekMs = positionMs.toLong().coerceAtLeast(0L)
            return
        }
        completed = false
        try {
            val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
            exo.seekTo(positionMs.toLong().coerceIn(0L, dur))
            updateMediaSessionAndNotification()
        } catch (_: Exception) {}
    }

    private fun seekPlaybackBy(deltaMs: Int) {
        val exo = player ?: return
        if (!ready || deltaMs == 0) return
        val cur = try { exo.currentPosition.coerceAtLeast(0L) } catch (_: Exception) { 0L }
        seekPlaybackTo((cur + deltaMs).coerceAtLeast(0L).toInt())
    }

    private fun targetVolumeGain(): Float {
        // When 32-bit float DSP is active, -1.0 dBTP limiting + EarGuard HF & headroom are applied cleanly in float!
        val headroom = if (floatDspProcessor.isFloatPipelineActive) {
            1f
        } else if (effects.hasEq || effects.hasRoom || effects.hasBassBoost || effects.hasVirtualizer) {
            profile.headroom
        } else {
            1f
        }
        val earGuardCeiling = if (earGuardEnabled) {
            if (floatDspProcessor.isFloatPipelineActive) 0.94f else 0.78f
        } else {
            1f
        }
        return (headroom * earGuardCeiling * sleepFadeMultiplier * audioFocusDuckMultiplier * crossfadeGainMultiplier)
            .coerceIn(0f, 1f)
    }

    private fun cancelVolumeFade() {
        volumeFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        volumeFadeRunnable = null
    }

    private fun fadeVolumeTo(
        exo: ExoPlayer,
        targetGain: Float,
        fromGain: Float,
        durationMs: Long,
        onComplete: (() -> Unit)? = null
    ) {
        cancelVolumeFade()
        val steps = if (durationMs <= 25L) 4 else 6
        val stepMs = (durationMs / steps).coerceAtLeast(4L)
        var step = 0
        val runnable = object : Runnable {
            override fun run() {
                if (player != exo) {
                    volumeFadeRunnable = null
                    return
                }
                step++
                val t = (step.toFloat() / steps.toFloat()).coerceIn(0f, 1f)
                val eased = if (targetGain >= fromGain) {
                    equalPowerFadeInGain(t)
                } else {
                    1f - equalPowerFadeOutGain(t)
                }
                val g = (fromGain + (targetGain - fromGain) * eased).coerceIn(0f, 1f)
                try { exo.volume = g } catch (_: Exception) {}
                if (step < steps) {
                    mainHandler.postDelayed(this, stepMs)
                } else {
                    volumeFadeRunnable = null
                    onComplete?.invoke()
                }
            }
        }
        volumeFadeRunnable = runnable
        mainHandler.post(runnable)
    }

    private fun applyVolume() {
        val exo = player ?: return
        cancelVolumeFade()
        try { exo.volume = targetVolumeGain() } catch (_: Exception) {}
    }

    private fun applyRate(rate: Float): Boolean {
        val exo = player ?: return false
        return try {
            exo.playbackParameters = PlaybackParameters(rate, if (profile.tapePitch) rate else 1f)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setPlaybackRate(rate: Float) {
        if (!rate.isFinite() || rate < 0.5f || rate > 2.0f) return
        if (applyRate(rate)) speed = rate
        updateMediaSessionAndNotification()
    }

    private fun setProfile(id: String?) {
        val target = ListeningEffects.Profile.fromId(id) ?: return
        profile = target
        syncFloatDspConfig()
        if (ready) {
            player?.let { applyAllEffects(it) }
            applyVolume()
        }
        setPlaybackRate(profile.rate)
        getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE).edit().putString("profile", target.id).apply()
    }

    private fun skipToNextTrack() {
        if (queueUris.size < 2) return
        val nextIdx = (currentIndex + 1) % queueUris.size
        val exo = player
        if (exo != null && loadedQueueSnapshot == queueUris && exo.mediaItemCount == queueUris.size) {
            switchToQueueIndexWithCrossfade(exo, nextIdx)
            return
        }
        currentIndex = nextIdx
        fallbackStreamUrl = null
        fallbackUserAgent = null
        currentVideoId = null
        currentRequestId = nextRequestId.incrementAndGet()
        playUri(queueUris[currentIndex], queueTitles[currentIndex], queueArtists[currentIndex])
    }

    private fun skipToPreviousTrack() {
        if (queueUris.isEmpty()) return
        try {
            val exo = player
            if (exo != null && ready && (queueUris.size == 1 || exo.currentPosition > 3500L)) {
                seekPlaybackTo(0)
                return
            }
        } catch (_: Exception) {}
        val prevIdx = (currentIndex - 1 + queueUris.size) % queueUris.size
        val exo = player
        if (exo != null && loadedQueueSnapshot == queueUris && exo.mediaItemCount == queueUris.size) {
            switchToQueueIndexWithCrossfade(exo, prevIdx)
            return
        }
        currentIndex = prevIdx
        fallbackStreamUrl = null
        fallbackUserAgent = null
        currentVideoId = null
        currentRequestId = nextRequestId.incrementAndGet()
        playUri(queueUris[currentIndex], queueTitles[currentIndex], queueArtists[currentIndex])
    }

    private fun updateMediaSessionAndNotification() {
        val playing = isPlaying()
        var pos = 0L
        var duration = 0L
        try {
            val exo = player
            if (exo != null && ready) {
                pos = exo.currentPosition.coerceAtLeast(0L)
                duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            }
        } catch (_: Exception) {}

        val state = when {
            buffering -> "loading"
            playing -> "playing"
            completed -> "completed"
            ready -> "paused"
            else -> "loading"
        }
        publishSnapshot(state, pos, duration, null)

        val themeSpec = LiquidThemePalette.forContext(this)
        val effectiveArt = currentArtwork ?: LiquidThemePalette.createFallbackArtwork(this, themeSpec)
        val eqTag = when (profile) {
            ListeningEffects.Profile.ORIGINAL -> themeSpec.displayLabel
            ListeningEffects.Profile.ARMACO_REFERENCE -> "MGarmac-o SOP Reference"
            ListeningEffects.Profile.CINEMA -> "MGarmac-o SOP 3D"
            ListeningEffects.Profile.SLOWED -> "Slowed + Reverb"
            ListeningEffects.Profile.LOFI -> "Midnight Lo-Fi"
            ListeningEffects.Profile.BASS -> "TIGERBEATS Bass Boost"
            ListeningEffects.Profile.VOCAL_STUDIO -> "Vocal Studio"
            ListeningEffects.Profile.NIGHTCORE -> "Nightcore"
            ListeningEffects.Profile.SPATIAL_8D -> "MGarmac-o SOP 8D Spatial"
        }

        mediaSession?.let { session ->
            session.isActive = true
            val actions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_FAST_FORWARD or
                PlaybackStateCompat.ACTION_REWIND or
                PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP
            val pbState = when {
                buffering -> PlaybackStateCompat.STATE_BUFFERING
                playing -> PlaybackStateCompat.STATE_PLAYING
                ready -> PlaybackStateCompat.STATE_PAUSED
                else -> PlaybackStateCompat.STATE_BUFFERING
            }
            session.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setActions(actions)
                    .setState(pbState, pos, if (playing) speed else 0f)
                    .build()
            )
            val metaBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "MGarmac-o · $eqTag")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, effectiveArt)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, effectiveArt)
            session.setMetadata(metaBuilder.build())
        }

        val engineModeLabel = if (floatDspProcessor.isFloatPipelineActive) {
            "32-Bit Float · ${currentAudioRoute.label}"
        } else {
            "MGarmac-o Engine · ${currentAudioRoute.label}"
        }
        val notification = buildStyledMediaNotification(
            title = currentTitle,
            artist = currentArtist,
            badgeTag = eqTag,
            engineDetail = engineModeLabel,
            playing = playing,
            effectiveArt = effectiveArt,
            themeSpec = themeSpec,
            isWebAudioMix = false
        )

        if (!foreground) {
            promoteForeground(notification)
        } else {
            lastPostedNotification = notification
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification)
        }
        val appCtx = applicationContext
        val wTitle = currentTitle
        val wArtist = currentArtist
        val wStatus = if (playing) "Playing" else if (ready) "Paused" else "Buffering"
        val wPlaying = playing
        val wArt = currentArtwork
        if (!bgExecutor.isShutdown) {
            runCatching {
                bgExecutor.execute {
                    try {
                        TigerBeatsStudioWidgetProvider.updateAllWidgets(
                            appCtx,
                            wTitle,
                            wArtist,
                            wStatus,
                            wPlaying,
                            wArt
                        )
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun buildStyledMediaNotification(
        title: String,
        artist: String,
        badgeTag: String,
        engineDetail: String,
        playing: Boolean,
        effectiveArt: Bitmap,
        themeSpec: LiquidThemePalette.Spec,
        isWebAudioMix: Boolean
    ): Notification {
        val open = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val prevPi = servicePendingIntent(ACTION_PREV, 11)
        val togglePi = servicePendingIntent(ACTION_TOGGLE_PLAY, 12)
        val nextPi = servicePendingIntent(ACTION_NEXT, 13)
        val stopPi = servicePendingIntent(ACTION_STOP_CLEAR, 14)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tigerbeats)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText("MGarmac-o · $badgeTag")
            .setColor(themeSpec.accentColor)
            .setColorized(true)
            .setLargeIcon(effectiveArt)
            .setContentIntent(open)
            .setDeleteIntent(stopPi)
            .setOngoing(playing || isWebAudioMix)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12–16: SystemUI Squiggly Media Player styled automatically from MediaSession + 512px Liquid artwork
            builder
                .addAction(R.drawable.ic_notif_prev, "Previous", prevPi)
                .addAction(
                    if (playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play,
                    if (playing) "Pause" else "Play",
                    togglePi
                )
                .addAction(R.drawable.ic_notif_next, "Next", nextPi)
                .addAction(R.drawable.ic_notif_close, "Stop", stopPi)
                .setStyle(
                    MediaStyle()
                        .setMediaSession(mediaSession?.sessionToken)
                        .setShowActionsInCompactView(0, 1, 2)
                )
        } else {
            // Android 7.1 – Android 11: Custom Liquid 3D Media Notification bar with rounded artwork,
            // theme-synced accents, MG ARMAC-O DSP badge, and API 25-safe pre-tinted PNG transport controls.
            val roundedSmall = try {
                LiquidThemePalette.createRoundedBitmap(effectiveArt, 128, 24f)
            } catch (_: Throwable) {
                effectiveArt
            }
            val playRes = if (playing) R.drawable.ic_widget_pause_png else R.drawable.ic_widget_play_png
            val playBmp = TigerBeatsStudioWidgetProvider.renderTintedPngIcon(this, playRes, themeSpec.playIconTintColor)
            val prevBmp = TigerBeatsStudioWidgetProvider.renderTintedPngIcon(this, R.drawable.ic_widget_prev_png, themeSpec.iconTintColor)
            val nextBmp = TigerBeatsStudioWidgetProvider.renderTintedPngIcon(this, R.drawable.ic_widget_next_png, themeSpec.iconTintColor)

            val compact = RemoteViews(packageName, R.layout.notification_tigerbeats_compact).apply {
                setImageViewBitmap(R.id.notif_art, roundedSmall)
                setTextViewText(R.id.notif_badge, "TIGERBEATS · ${badgeTag.uppercase()}")
                setTextColor(R.id.notif_badge, themeSpec.accentColor)
                setTextViewText(R.id.notif_title, title)
                setTextColor(R.id.notif_title, themeSpec.titleColor)
                setTextViewText(R.id.notif_artist, artist)
                setTextColor(R.id.notif_artist, themeSpec.subtitleColor)
                setInt(R.id.notif_prev, "setBackgroundResource", themeSpec.widgetSecondaryBtnRes)
                setInt(R.id.notif_play_pause, "setBackgroundResource", themeSpec.widgetPlayBtnRes)
                setInt(R.id.notif_next, "setBackgroundResource", themeSpec.widgetSecondaryBtnRes)
                if (playBmp != null) setImageViewBitmap(R.id.notif_play_pause, playBmp) else setImageViewResource(R.id.notif_play_pause, playRes)
                if (prevBmp != null) setImageViewBitmap(R.id.notif_prev, prevBmp) else setImageViewResource(R.id.notif_prev, R.drawable.ic_widget_prev_png)
                if (nextBmp != null) setImageViewBitmap(R.id.notif_next, nextBmp) else setImageViewResource(R.id.notif_next, R.drawable.ic_widget_next_png)
                setViewVisibility(R.id.notif_prev, if (isWebAudioMix) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.notif_next, if (isWebAudioMix) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(R.id.notif_prev, prevPi)
                setOnClickPendingIntent(R.id.notif_play_pause, togglePi)
                setOnClickPendingIntent(R.id.notif_next, nextPi)
            }

            val expanded = RemoteViews(packageName, R.layout.notification_tigerbeats_expanded).apply {
                setImageViewBitmap(R.id.notif_exp_art, roundedSmall)
                setTextViewText(R.id.notif_exp_brand, "TIGERBEATS · ${themeSpec.displayLabel.uppercase()}")
                setTextColor(R.id.notif_exp_brand, themeSpec.accentColor)
                setInt(R.id.notif_exp_engine_pill, "setBackgroundResource", themeSpec.widgetBadgeBgRes)
                setTextViewText(R.id.notif_exp_engine_pill, badgeTag.uppercase())
                setTextColor(R.id.notif_exp_engine_pill, themeSpec.badgeTextColor)
                setTextViewText(R.id.notif_exp_title, title)
                setTextColor(R.id.notif_exp_title, themeSpec.titleColor)
                setTextViewText(R.id.notif_exp_artist, artist)
                setTextColor(R.id.notif_exp_artist, themeSpec.subtitleColor)
                setTextViewText(R.id.notif_exp_mode_label, engineDetail)
                setTextColor(R.id.notif_exp_mode_label, themeSpec.subtitleColor)
                setInt(R.id.notif_exp_prev, "setBackgroundResource", themeSpec.widgetSecondaryBtnRes)
                setInt(R.id.notif_exp_play_pause, "setBackgroundResource", themeSpec.widgetPlayBtnRes)
                setInt(R.id.notif_exp_next, "setBackgroundResource", themeSpec.widgetSecondaryBtnRes)
                setInt(R.id.notif_exp_close, "setBackgroundResource", themeSpec.widgetSecondaryBtnRes)
                setTextColor(R.id.notif_exp_close, themeSpec.iconTintColor)
                if (playBmp != null) setImageViewBitmap(R.id.notif_exp_play_pause, playBmp) else setImageViewResource(R.id.notif_exp_play_pause, playRes)
                if (prevBmp != null) setImageViewBitmap(R.id.notif_exp_prev, prevBmp) else setImageViewResource(R.id.notif_exp_prev, R.drawable.ic_widget_prev_png)
                if (nextBmp != null) setImageViewBitmap(R.id.notif_exp_next, nextBmp) else setImageViewResource(R.id.notif_exp_next, R.drawable.ic_widget_next_png)
                setViewVisibility(R.id.notif_exp_prev, if (isWebAudioMix) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.notif_exp_next, if (isWebAudioMix) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(R.id.notif_exp_prev, prevPi)
                setOnClickPendingIntent(R.id.notif_exp_play_pause, togglePi)
                setOnClickPendingIntent(R.id.notif_exp_next, nextPi)
                setOnClickPendingIntent(R.id.notif_exp_close, stopPi)
            }

            builder
                .setCustomContentView(compact)
                .setCustomBigContentView(expanded)
                .setStyle(
                    DecoratedMediaCustomViewStyle()
                        .setMediaSession(mediaSession?.sessionToken)
                )
        }
        return builder.build()
    }

    private fun showWebAudioKeepAliveNotification() {
        val themeSpec = LiquidThemePalette.forContext(this)
        val effectiveArt = LiquidThemePalette.createFallbackArtwork(this, themeSpec)
        mediaSession?.let { session ->
            session.isActive = true
            val actions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_STOP
            session.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setActions(actions)
                    .setState(PlaybackStateCompat.STATE_PLAYING, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build()
            )
            session.setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, webAudioTitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, webAudioArtist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "MGarmac-o · Studio Mix")
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, effectiveArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, effectiveArt)
                    .build()
            )
        }
        val notification = buildStyledMediaNotification(
            title = webAudioTitle,
            artist = webAudioArtist,
            badgeTag = "Studio Mix",
            engineDetail = "MGarmac-o DAW Live Mix",
            playing = true,
            effectiveArt = effectiveArt,
            themeSpec = themeSpec,
            isWebAudioMix = true
        )
        if (!foreground) {
            promoteForeground(notification)
        } else {
            lastPostedNotification = notification
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification)
        }
        val appCtx = applicationContext
        val wTitle = webAudioTitle
        val wArtist = webAudioArtist
        if (!bgExecutor.isShutdown) {
            runCatching {
                bgExecutor.execute {
                    try {
                        TigerBeatsStudioWidgetProvider.updateAllWidgets(
                            appCtx,
                            wTitle,
                            wArtist,
                            "Studio Mix",
                            true,
                            null
                        )
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun publishSnapshot(state: String, position: Long, duration: Long, error: String?) {
        val sleepRemSec = if (sleepTimerEndRealtimeMs > 0L) {
            ((sleepTimerEndRealtimeMs - SystemClock.elapsedRealtime()) / 1000L).coerceAtLeast(0L)
        } else 0L

        val next = JSONObject()
            .put("state", state)
            .put("engine", if (floatDspProcessor.isFloatPipelineActive) "Media3 32-Bit Float DSP" else "Media3 ExoPlayer")
            .put("requestId", currentRequestId)
            .put("uri", currentUri())
            .put("title", currentTitle)
            .put("artist", currentArtist)
            .put("positionMs", position)
            .put("durationMs", duration)
            .put("speed", speed)
            .put("profile", profile.id)
            .put("equalized", effects.hasEq || floatDspProcessor.isFloatPipelineActive)
            .put("bassBoost", effects.hasBassBoost || floatDspProcessor.isFloatPipelineActive)
            .put("virtualizer", effects.hasVirtualizer || (floatDspProcessor.isFloatPipelineActive && currentAudioRoute.isHeadphone))
            .put("room", effects.hasRoom)
            .put("dynamicsProcessing", effects.hasDynamicsProcessing)
            .put("floatDspActive", floatDspProcessor.isFloatPipelineActive)
            .put("sampleRateHz", floatDspProcessor.activeSampleRateHz)
            .put("noiseCancelMode", noiseCancelMode.id)
            .put("humFilterHz", humFilterHz)
            .put("denoiseDb", (floatDspProcessor.currentNoiseReductionDb * 10f).roundToInt() / 10.0)
            .put("audioRoute", currentAudioRoute.id)
            .put("audioRouteLabel", currentAudioRoute.label)
            .put("nativeSpatialActive", nativeSpatialActive)
            .put("loudnessBoostDb", loudnessBoostDb)
            .put("skipSilence", skipSilenceEnabled)
            .put("repeatMode", repeatMode)
            .put("sleepTimerRemainingSec", sleepRemSec)
            .put("earGuard", earGuardEnabled)
            .put("elapsedRealtime", SystemClock.elapsedRealtime())
            .put("error", error)
        snapshot = next
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName))
    }

    private fun servicePendingIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(this, ArmacoPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun releasePlayer() {
        cancelVolumeFade()
        cancelCrossfade()
        cancelDuckFade()
        crossfadeGainMultiplier = 1f
        mainHandler.removeCallbacks(progressTicker)
        val old = player
        player = null
        playerUserAgent = null
        loadedQueueSnapshot = emptyList()
        ready = false
        buffering = false
        if (old != null) {
            try { broadcastAudioEffectSession(false, old.audioSessionId) } catch (_: Exception) {}
            effects.release(old)
            try { old.release() } catch (_: Exception) {}
        }
        playWhenReadyFlag = false
        completed = false
        pendingSeekMs = null
        abandonPlaybackAudioFocus()
        releasePlaybackLocks()
    }

    private fun broadcastAudioEffectSession(open: Boolean, sessionId: Int) {
        if (sessionId <= 0) return
        val intent = Intent(
            if (open) AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION
            else AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION
        ).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }
        sendBroadcast(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Under harsh memory pressure, shed non-essential artwork bitmaps while keeping audio playback & DSP alive
        @Suppress("DEPRECATION")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            currentArtwork = null
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        currentArtwork = null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        bgExecutor.shutdownNow()
        unregisterAudioRouteMonitors()
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) {}
        webAudioKeepAliveActive = false
        webAudioKeepAliveRunning = false
        releasePlayer()
        releasePlaybackLocks()
        if (foreground) publishSnapshot("stopped", 0, 0, null)
        mediaSession?.let {
            try {
                it.isActive = false
                it.release()
            } catch (_: Exception) {}
        }
        mediaSession = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun failPlayback(message: String) = endPlayback("error", message)

    private fun clearNotificationAndStop(deferStop: Boolean = false, targetStartId: Int = latestStartId) =
        endPlayback("stopped", null, deferStop = deferStop, targetStartId = targetStartId)

    private fun endPlayback(
        state: String,
        error: String?,
        deferStop: Boolean = false,
        targetStartId: Int = latestStartId
    ) {
        mainHandler.removeCallbacks(handoffCleanupRunnable)
        currentArtwork = null
        sharedArtwork = null
        activeSponsorSegments = emptyList()
        sleepTimerEndRealtimeMs = 0L
        sleepFadeMultiplier = 1f
        webAudioKeepAliveActive = false
        webAudioKeepAliveRunning = false
        releasePlayer()
        publishSnapshot(state, 0, 0, error)
        mediaSession?.isActive = false
        val appCtx = applicationContext
        if (!bgExecutor.isShutdown) {
            runCatching {
                bgExecutor.execute {
                    try {
                        TigerBeatsStudioWidgetProvider.updateAllWidgets(appCtx, "TigerBeats Studio", "Ready", "Stopped", false, null)
                    } catch (_: Exception) {}
                }
            }
        }
        stopServiceForStartId(targetStartId, deferStop)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "armaco_mg_playback_channel"
        const val NOTIF_ID = 9401
        const val ACTION_PLAY_URI = "com.example.ACTION_PLAY_URI"
        const val ACTION_TOGGLE_PLAY = "com.example.ACTION_TOGGLE_PLAY"
        const val ACTION_PREV = "com.example.ACTION_PREV"
        const val ACTION_NEXT = "com.example.ACTION_NEXT"
        const val ACTION_SEEK = "com.example.ACTION_SEEK"
        const val ACTION_SEEK_BY = "com.example.ACTION_SEEK_BY"
        const val ACTION_REPEAT_MODE = "com.example.ACTION_REPEAT_MODE"
        const val ACTION_CROSSFADE = "com.example.ACTION_CROSSFADE"
        const val ACTION_STOP_CLEAR = "com.example.ACTION_STOP_CLEAR"
        const val ACTION_PAUSE = "com.example.ACTION_PAUSE"
        const val ACTION_PROFILE = "com.example.ACTION_PROFILE"
        const val ACTION_RATE = "com.example.ACTION_RATE"
        const val ACTION_EARGUARD = "com.example.ACTION_EARGUARD"
        const val ACTION_NOISE_CANCEL = "com.example.ACTION_NOISE_CANCEL"
        const val ACTION_ARMACO_TUNING = "com.example.ACTION_ARMACO_TUNING"
        const val ACTION_SKIP_SILENCE = "com.example.ACTION_SKIP_SILENCE"
        const val ACTION_LOUDNESS_BOOST = "com.example.ACTION_LOUDNESS_BOOST"
        const val ACTION_SLEEP_TIMER = "com.example.ACTION_SLEEP_TIMER"
        const val ACTION_REFRESH_THEME = "com.example.ACTION_REFRESH_THEME"
        const val ACTION_WEBAUDIO_KEEPALIVE = "com.example.ACTION_WEBAUDIO_KEEPALIVE"
        const val ACTION_UI_LISTENING = "com.example.ACTION_UI_LISTENING"
        const val ACTION_STATE = "com.example.PLAYBACK_STATE"
        const val EXTRA_FOREGROUND_START = "com.example.EXTRA_FOREGROUND_START"
        private const val LISTENING_PREFS = "armaco_listening"

        internal const val CROSSFADE_MUSIC_MS = 300L
        internal const val CROSSFADE_SPEECH_MS = 0L
        internal const val RESUME_FADE_MS = 18L
        internal const val AUDIOFOCUS_DUCK_MS = 28L
        internal const val AUDIOFOCUS_RECOVERY_MS = 2_000L
        internal const val DUCK_GAIN_MINUS_24DB = 0.06309573f // 10^(-24/20)
        private val SPEECH_HINT_REGEX = Regex("\\b(podcast|speech|audiobook|lecture|interview|news|talk\\s*show|sermon|narration|voice\\s*note)\\b")

        internal fun equalPowerFadeOutGain(progress: Float): Float {
            val t = progress.coerceIn(0f, 1f)
            return cos(t * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
        }

        internal fun equalPowerFadeInGain(progress: Float): Float {
            val t = progress.coerceIn(0f, 1f)
            return sin(t * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
        }

        internal fun resolveCrossfadeDurationMs(crossfadeEnabled: Boolean, isSpeech: Boolean): Long =
            if (crossfadeEnabled && !isSpeech) CROSSFADE_MUSIC_MS else CROSSFADE_SPEECH_MS

        internal fun isLikelySpeechTrack(title: String?, artist: String?): Boolean {
            val combined = "${title.orEmpty()} ${artist.orEmpty()}".lowercase()
            return SPEECH_HINT_REGEX.containsMatchIn(combined)
        }

        private val nextRequestId = AtomicInteger()
        @Volatile
        private var snapshot: JSONObject? = null
        @Volatile
        var uiListening: Boolean = false
        @Volatile
        var webAudioKeepAliveRunning: Boolean = false
        @Volatile
        var sharedArtwork: Bitmap? = null
        @Volatile
        var webAudioTitleSnapshot: String = "TigerBeats Studio"
        @Volatile
        var webAudioArtistSnapshot: String = "Studio Mix"

        fun isAnyPlaybackActive(): Boolean {
            if (webAudioKeepAliveRunning) return true
            val st = snapshot?.optString("state").orEmpty()
            return st == "playing" || st == "loading"
        }

        fun playbackSnapshot(): JSONObject? = snapshot

        fun setUiListening(context: Context, listening: Boolean) {
            uiListening = listening
            if (listening && snapshot?.optString("state") == "playing") {
                try {
                    context.startService(
                        Intent(context, ArmacoPlaybackService::class.java)
                            .setAction(ACTION_UI_LISTENING)
                            .putExtra("listening", true)
                    )
                } catch (_: Exception) {}
            }
        }

        /**
         * Foreground-first service launch: tries startService() WITHOUT EXTRA_FOREGROUND_START
         * so foreground calls never arm Android's 5-second startForegroundService() timeout.
         * Falls back to startForegroundService() only on IllegalStateException (backgrounded API 26+).
         */
        fun startServiceForegroundFirst(context: Context, intent: Intent): Boolean {
            return try {
                intent.removeExtra(EXTRA_FOREGROUND_START)
                context.startService(intent)
                true
            } catch (_: IllegalStateException) {
                try {
                    intent.putExtra(EXTRA_FOREGROUND_START, true)
                    ContextCompat.startForegroundService(context, intent)
                    true
                } catch (_: Exception) {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        fun setWebAudioKeepAlive(context: Context, active: Boolean, title: String?, artist: String?) {
            val intent = Intent(context, ArmacoPlaybackService::class.java)
                .setAction(ACTION_WEBAUDIO_KEEPALIVE)
                .putExtra("active", active)
                .putExtra("title", title)
                .putExtra("artist", artist)
            if (active) {
                startServiceForegroundFirst(context, intent)
            } else {
                try {
                    context.startService(intent)
                } catch (_: Exception) {}
            }
        }

        fun isLocalAudioUri(uri: Uri?): Boolean =
            uri != null && (uri.scheme == "content" || uri.scheme == "file")

        fun isPrivateAppFileUri(context: Context, uri: Uri?): Boolean {
            if (uri == null || !uri.scheme.equals("file", ignoreCase = true)) return false
            val rawPath = uri.path ?: return true
            if (rawPath.isBlank()) return true
            return try {
                val canonical = java.io.File(rawPath).canonicalPath
                val lower = canonical.lowercase(java.util.Locale.ROOT)
                if (lower.startsWith("/data/data/") || lower.startsWith("/data/user/")) {
                    return true
                }
                val privateRoots = listOfNotNull(
                    context.filesDir,
                    context.cacheDir,
                    context.codeCacheDir,
                    context.noBackupFilesDir,
                    context.applicationInfo?.dataDir?.let { java.io.File(it) }
                ).mapNotNull { runCatching { it.canonicalPath.trimEnd('/') }.getOrNull() }
                privateRoots.any { root -> canonical == root || canonical.startsWith("$root/") }
            } catch (_: Throwable) {
                true
            }
        }

        fun isRemoteStreamUri(uri: Uri?): Boolean =
            uri != null && uri.scheme.equals("https", ignoreCase = true)

        fun isPlayableAudioUri(uri: Uri?): Boolean =
            isLocalAudioUri(uri) || isRemoteStreamUri(uri)

        fun openTrack(
            context: Context,
            uri: Uri,
            title: String?,
            artist: String?,
            queue: String?,
            speed: Float,
            userAgent: String? = null,
            artworkUrl: String? = null,
            fallbackUrl: String? = null,
            fallbackUserAgent: String? = null,
            videoId: String? = null
        ): Int {
            val requestId = nextRequestId.incrementAndGet()
            val intent = Intent(context, ArmacoPlaybackService::class.java)
                .setAction(ACTION_PLAY_URI)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("title", title)
                .putExtra("artist", artist)
                .putExtra("queue", queue)
                .putExtra("speed", speed)
                .putExtra("request_id", requestId)
                .putExtra("user_agent", userAgent)
                .putExtra("artwork_url", artworkUrl)
                .putExtra("fallback_url", fallbackUrl)
                .putExtra("fallback_user_agent", fallbackUserAgent)
                .putExtra("video_id", videoId)
            startServiceForegroundFirst(context, intent)
            return requestId
        }
    }
}
