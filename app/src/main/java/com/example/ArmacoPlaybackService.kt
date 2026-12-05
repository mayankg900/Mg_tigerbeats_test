package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground Audio Playback Service (Git ArmacoPlaybackService + V10 Ad-Free HTTPS Stream & EarGuard support).
 * Owns MediaPlayer, MediaSessionCompat, AudioFocus, ListeningEffects, and Widget state independently of WebView lifecycle.
 */
class ArmacoPlaybackService : Service(), AudioManager.OnAudioFocusChangeListener {
    private val queueUris = ArrayList<Uri>()
    private val queueTitles = ArrayList<String>()
    private val queueArtists = ArrayList<String>()
    private var player: MediaPlayer? = null
    private var mediaSession: MediaSessionCompat? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var currentIndex = -1
    private var currentRequestId = 0
    private var currentTitle = "TigerBeats Studio"
    private var currentArtist = "Armaco MG Edition"
    private var playWhenReady = false
    private var focusGranted = false
    private var prepared = false
    private var buffering = false
    private var completed = false
    private var foreground = false
    private var pendingSeek: Int? = null
    private var speed = 1f
    private var ducked = false
    private var currentUserAgent: String? = null
    private var earGuardEnabled = true
    private val effects = ListeningEffects()
    private var profile = ListeningEffects.Profile.ORIGINAL

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.action) {
                pausePlayback()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE)
        ListeningEffects.Profile.fromId(prefs.getString("profile", null))?.let { profile = it }
        earGuardEnabled = prefs.getBoolean("earguard_enabled", true)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "TigerBeats Playback", NotificationManager.IMPORTANCE_LOW)
            )
        }
        initMediaSession()
        try {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Exception) {}
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "TigerBeatsMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = skipToNextTrack()
                override fun onSkipToPrevious() = skipToPreviousTrack()
                override fun onSeekTo(pos: Long) = seekPlaybackTo(pos.toInt())
                override fun onStop() = clearNotificationAndStop()
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_URI -> {
                val uri = intent.data
                if (!isPlayableAudioUri(uri)) {
                    clearNotificationAndStop()
                    return START_NOT_STICKY
                }
                currentRequestId = intent.getIntExtra("request_id", 0)
                currentUserAgent = intent.getStringExtra("user_agent")
                loadQueue(intent.getStringExtra("queue"))
                val requestedSpeed = intent.getFloatExtra("speed", Float.NaN)
                speed = if (requestedSpeed.isFinite() && requestedSpeed in 0.5f..1.5f) {
                    requestedSpeed
                } else {
                    profile.rate
                }
                playUri(uri!!, intent.getStringExtra("title"), intent.getStringExtra("artist"))
            }
            ACTION_STOP_CLEAR -> {
                val expectedUri = intent.getStringExtra("expected_uri")
                val expectedRequestId = intent.getIntExtra("expected_request_id", 0)
                if ((expectedUri == null || expectedUri == currentUri()) &&
                    (expectedRequestId == 0 || expectedRequestId == currentRequestId)
                ) {
                    clearNotificationAndStop()
                }
            }
            ACTION_EARGUARD -> {
                earGuardEnabled = intent.getBooleanExtra("enabled", true)
                getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE)
                    .edit().putBoolean("earguard_enabled", earGuardEnabled).apply()
                player?.let { mp ->
                    if (prepared) {
                        effects.apply(mp, profile, earGuardEnabled)
                        applyVolume()
                    }
                }
                if (player != null) updateMediaSessionAndNotification()
            }
            else -> {
                if (player == null) {
                    stopSelf()
                } else when (intent?.action) {
                    ACTION_TOGGLE_PLAY -> if (isPlaying() || (!prepared && playWhenReady)) pausePlayback() else resumePlayback()
                    ACTION_PAUSE -> pausePlayback()
                    ACTION_PREV -> skipToPreviousTrack()
                    ACTION_NEXT -> skipToNextTrack()
                    ACTION_SEEK -> seekPlaybackTo(intent.getIntExtra("position_ms", 0))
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
        return START_NOT_STICKY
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
            for (i in 0 until items.length().coerceAtMost(500)) {
                val item = items.optJSONObject(i) ?: continue
                val uri = Uri.parse(item.optString("uri", ""))
                if (!isPlayableAudioUri(uri) || queueUris.contains(uri)) continue
                queueUris.add(uri)
                queueTitles.add(item.optString("title", "Audio Track"))
                queueArtists.add(item.optString("artist", "TigerBeats Studio"))
            }
        } catch (e: Exception) {
            Log.w("TigerBeatsPlayback", "Ignoring invalid playback queue", e)
        }
    }

    private fun musicAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: run { focusGranted = true; return true }
        if (focusGranted) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(musicAttributes())
                .setOnAudioFocusChangeListener(this)
                .build().also { focusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        focusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return focusGranted
    }

    private fun abandonAudioFocus() {
        focusGranted = false
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(this)
        }
    }

    override fun onAudioFocusChange(change: Int) {
        if (player == null) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusGranted = false
                pausePlayer()
                updateMediaSessionAndNotification()
            }
            AudioManager.AUDIOFOCUS_LOSS -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                applyVolume()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (playWhenReady) {
                focusGranted = true
                ducked = false
                applyVolume()
                startIfReady()
                if (player != null) updateMediaSessionAndNotification()
            }
        }
    }

    private fun playUri(uri: Uri, title: String?, artist: String?) {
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
        releasePlayer()
        playWhenReady = true
        try {
            updateMediaSessionAndNotification()
            if (!requestAudioFocus()) {
                failPlayback("Audio focus is unavailable.")
                return
            }
            val next = MediaPlayer()
            player = next
            next.setAudioAttributes(musicAttributes())
            next.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            next.setOnPreparedListener { mp ->
                if (player != mp) return@setOnPreparedListener
                prepared = true
                effects.apply(mp, profile, earGuardEnabled)
                broadcastAudioEffectSession(true, mp.audioSessionId)
                applyVolume()
                pendingSeek?.let { seekMs ->
                    mp.seekTo(seekMs)
                    pendingSeek = null
                }
                startIfReady()
                if (player == mp) updateMediaSessionAndNotification()
            }
            next.setOnSeekCompleteListener { mp ->
                if (player == mp) updateMediaSessionAndNotification()
            }
            next.setOnCompletionListener { mp ->
                if (player != mp) return@setOnCompletionListener
                if (queueUris.size > 1 && playWhenReady) {
                    skipToNextTrack()
                } else {
                    completed = true
                    playWhenReady = false
                    abandonAudioFocus()
                    updateMediaSessionAndNotification()
                }
            }
            next.setOnInfoListener { mp, what, _ ->
                if (player != mp) return@setOnInfoListener false
                when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                        buffering = true
                        updateMediaSessionAndNotification()
                    }
                    MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                        buffering = false
                        updateMediaSessionAndNotification()
                    }
                }
                false
            }
            next.setOnErrorListener { mp, _, _ ->
                if (player == mp) {
                    val msg = if (isRemoteStreamUri(uri)) {
                        "Could not buffer this ad-free audio stream. Try Preview or MP3 Convert."
                    } else {
                        "Could not play this local track."
                    }
                    failPlayback(msg)
                }
                true
            }
            if (isRemoteStreamUri(uri)) {
                val ua = currentUserAgent?.takeIf { it.isNotBlank() } ?: YouTubeGatewayClient.UA_CHROME_MOBILE
                val headers = mapOf("User-Agent" to ua, "Accept" to "*/*")
                next.setDataSource(this, uri, headers)
            } else {
                next.setDataSource(this, uri)
            }
            next.prepareAsync()
        } catch (e: Exception) {
            Log.w("TigerBeatsPlayback", "Could not open media URI", e)
            failPlayback("Could not open this audio track.")
        }
    }

    private fun isPlaying(): Boolean = try {
        player != null && prepared && player?.isPlaying == true
    } catch (_: Exception) {
        false
    }

    private fun startIfReady() {
        val mp = player ?: return
        if (!prepared || !playWhenReady || !focusGranted || isPlaying()) return
        try {
            if (completed) mp.seekTo(0)
            completed = false
            if (!applyRate(speed)) {
                speed = 1f
                applyRate(speed)
            }
            mp.start()
        } catch (_: Exception) {
            failPlayback("Could not start playback.")
        }
    }

    private fun resumePlayback() {
        if (player == null) return
        if (!requestAudioFocus()) {
            failPlayback("Audio focus is unavailable.")
            return
        }
        playWhenReady = true
        ducked = false
        applyVolume()
        startIfReady()
        if (player != null) updateMediaSessionAndNotification()
    }

    private fun pausePlayer() {
        if (isPlaying()) {
            try { player?.pause() } catch (_: Exception) {}
        }
    }

    private fun pausePlayback() {
        playWhenReady = false
        pausePlayer()
        abandonAudioFocus()
        if (player != null) updateMediaSessionAndNotification()
    }

    private fun seekPlaybackTo(positionMs: Int) {
        val mp = player ?: return
        if (!prepared) {
            pendingSeek = positionMs.coerceAtLeast(0)
            return
        }
        completed = false
        try {
            mp.seekTo(positionMs.coerceIn(0, mp.duration.coerceAtLeast(0)))
        } catch (_: Exception) {}
    }

    private fun applyVolume() {
        val mp = player ?: return
        val headroom = if (effects.hasEq || effects.hasRoom) profile.headroom else 1f
        val earGuardCeiling = if (earGuardEnabled) 0.595f else 1f // -4.5 dB safe output ceiling
        val duckMult = if (ducked) 0.063f else 1f // -24 dB incoming call/notification duck
        val gain = (headroom * earGuardCeiling * duckMult).coerceIn(0f, 1f)
        try { mp.setVolume(gain, gain) } catch (_: Exception) {}
    }

    private fun applyRate(rate: Float): Boolean {
        val mp = player ?: return false
        return try {
            mp.playbackParams = PlaybackParams()
                .setSpeed(rate)
                .setPitch(if (profile.tapePitch) rate else 1f)
                .allowDefaults()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setPlaybackRate(rate: Float) {
        if (!rate.isFinite() || rate < 0.5f || rate > 1.5f) return
        if (!isPlaying() || applyRate(rate)) speed = rate
        updateMediaSessionAndNotification()
    }

    private fun setProfile(id: String?) {
        val target = ListeningEffects.Profile.fromId(id) ?: return
        if (prepared) {
            val earGuardCeiling = if (earGuardEnabled) 0.595f else 1f
            val trim = minOf(profile.headroom, target.headroom) * earGuardCeiling * (if (ducked) 0.063f else 1f)
            try { player?.setVolume(trim, trim) } catch (_: Exception) {}
        }
        profile = target
        if (prepared) {
            player?.let { effects.apply(it, profile, earGuardEnabled) }
            applyVolume()
        }
        setPlaybackRate(profile.rate)
        getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE).edit().putString("profile", target.id).apply()
    }

    private fun skipToNextTrack() {
        if (queueUris.size < 2) return
        currentIndex = (currentIndex + 1) % queueUris.size
        playUri(queueUris[currentIndex], queueTitles[currentIndex], queueArtists[currentIndex])
    }

    private fun skipToPreviousTrack() {
        if (queueUris.isEmpty()) return
        try {
            val mp = player
            if (mp != null && prepared && (queueUris.size == 1 || mp.currentPosition > 3500)) {
                seekPlaybackTo(0)
                return
            }
        } catch (_: Exception) {}
        currentIndex = (currentIndex - 1 + queueUris.size) % queueUris.size
        playUri(queueUris[currentIndex], queueTitles[currentIndex], queueArtists[currentIndex])
    }

    private fun updateMediaSessionAndNotification() {
        val playing = isPlaying()
        var pos = 0L
        var duration = 0L
        try {
            val mp = player
            if (mp != null && prepared) {
                pos = mp.currentPosition.toLong()
                duration = mp.duration.coerceAtLeast(0).toLong()
            }
        } catch (_: Exception) {}

        val state = when {
            buffering -> "loading"
            playing -> "playing"
            completed -> "completed"
            prepared -> "paused"
            else -> "loading"
        }
        publishSnapshot(state, pos, duration, null)

        mediaSession?.let { session ->
            session.isActive = true
            val actions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP
            val pbState = when {
                buffering -> PlaybackStateCompat.STATE_BUFFERING
                playing -> PlaybackStateCompat.STATE_PLAYING
                prepared -> PlaybackStateCompat.STATE_PAUSED
                else -> PlaybackStateCompat.STATE_BUFFERING
            }
            session.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setActions(actions)
                    .setState(pbState, pos, if (playing) speed else 0f)
                    .build()
            )
            session.setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                    .build()
            )
        }

        val open = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setContentIntent(open)
            .setDeleteIntent(servicePendingIntent(ACTION_STOP_CLEAR, 14))
            .setOngoing(playing)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Previous", servicePendingIntent(ACTION_PREV, 11))
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                servicePendingIntent(ACTION_TOGGLE_PLAY, 12)
            )
            .addAction(android.R.drawable.ic_media_next, "Next", servicePendingIntent(ACTION_NEXT, 13))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()

        if (!foreground) {
            startForeground(NOTIF_ID, notification)
            foreground = true
        } else {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification)
        }
        TigerBeatsStudioWidgetProvider.updateAllWidgets(
            this,
            currentTitle,
            currentArtist,
            if (playing) "Playing" else if (prepared) "Paused" else "Buffering",
            playing
        )
    }

    private fun publishSnapshot(state: String, position: Long, duration: Long, error: String?) {
        val next = JSONObject()
            .put("state", state)
            .put("requestId", currentRequestId)
            .put("uri", currentUri())
            .put("title", currentTitle)
            .put("artist", currentArtist)
            .put("positionMs", position)
            .put("durationMs", duration)
            .put("speed", speed)
            .put("profile", profile.id)
            .put("equalized", effects.hasEq)
            .put("room", effects.hasRoom)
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
        val old = player
        player = null
        prepared = false
        buffering = false
        if (old != null) {
            try { broadcastAudioEffectSession(false, old.audioSessionId) } catch (_: Exception) {}
            effects.release(old)
            try {
                old.setOnPreparedListener(null)
                old.setOnCompletionListener(null)
                old.setOnErrorListener(null)
                old.reset()
            } catch (_: Exception) {}
            try { old.release() } catch (_: Exception) {}
        }
        playWhenReady = false
        completed = false
        pendingSeek = null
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep audio alive when the launcher task is swiped away; stop is an explicit user action.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) {}
        releasePlayer()
        abandonAudioFocus()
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

    private fun clearNotificationAndStop() = endPlayback("stopped", null)

    private fun endPlayback(state: String, error: String?) {
        releasePlayer()
        abandonAudioFocus()
        publishSnapshot(state, 0, 0, error)
        mediaSession?.isActive = false
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        TigerBeatsStudioWidgetProvider.updateAllWidgets(this, "TigerBeats Studio", "Ready", "Stopped", false)
        stopSelf()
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
        const val ACTION_STOP_CLEAR = "com.example.ACTION_STOP_CLEAR"
        const val ACTION_PAUSE = "com.example.ACTION_PAUSE"
        const val ACTION_PROFILE = "com.example.ACTION_PROFILE"
        const val ACTION_RATE = "com.example.ACTION_RATE"
        const val ACTION_EARGUARD = "com.example.ACTION_EARGUARD"
        const val ACTION_STATE = "com.example.PLAYBACK_STATE"
        private const val LISTENING_PREFS = "armaco_listening"

        private val nextRequestId = AtomicInteger()
        @Volatile
        private var snapshot: JSONObject? = null

        fun playbackSnapshot(): JSONObject? = snapshot

        fun isLocalAudioUri(uri: Uri?): Boolean =
            uri != null && (uri.scheme == "content" || uri.scheme == "file")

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
            userAgent: String? = null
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
            ContextCompat.startForegroundService(context, intent)
            return requestId
        }
    }
}
