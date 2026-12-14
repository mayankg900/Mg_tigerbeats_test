package com.example.cinema

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.R
import java.util.Locale

/**
 * Foreground Media Playback service enabling Background Audio-Only Mode for Liquid Cinema
 * with transport notification controls and instant return to fullscreen video.
 */
class CinemaBackgroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                CinemaPlayerController.playPauseToggle()
                postNotification()
            }
            ACTION_REWIND -> {
                CinemaPlayerController.seekBy(-10_000L)
                postNotification()
            }
            ACTION_FORWARD -> {
                CinemaPlayerController.seekBy(10_000L)
                postNotification()
            }
            ACTION_STOP -> {
                CinemaPlayerController.pause()
                CinemaPlayerController.exitBackgroundAudioMode(applicationContext)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                if (CinemaPlayerController.uiState.value.isBackgroundAudio) {
                    postNotification()
                }
            }
            else -> {
                startForegroundCompat(buildNotification())
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            try {
                postNotification()
            } catch (_: Exception) {}
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun postNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        val state = CinemaPlayerController.uiState.value
        val title = state.currentVideo?.title?.ifBlank { "Liquid Cinema" } ?: "Liquid Cinema"
        val statusText = buildString {
            append(if (state.isPlaying) "Playing audio in background" else "Paused")
            if (state.volumeBoostPercent > 100) append(" · Boost ${state.volumeBoostPercent}%")
            if (state.playbackSpeed != 1.0f) append(" · ${String.format(Locale.US, "%.2gx", state.playbackSpeed)}")
        }

        val openIntent = Intent(this, CinemaPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentPending = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val rewPending = servicePendingIntent(ACTION_REWIND, 102)
        val togglePending = servicePendingIntent(ACTION_TOGGLE, 103)
        val fwdPending = servicePendingIntent(ACTION_FORWARD, 104)
        val stopPending = servicePendingIntent(ACTION_STOP, 105)

        val toggleIcon = if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = if (state.isPlaying) "Pause" else "Play"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(statusText)
            .setSubText("TigerBeats Liquid Cinema")
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentPending)
            .addAction(android.R.drawable.ic_media_rew, "-10s", rewPending)
            .addAction(toggleIcon, toggleLabel, togglePending)
            .addAction(android.R.drawable.ic_media_ff, "+10s", fwdPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, CinemaBackgroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Liquid Cinema Background Audio",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Controls for background video-audio playback in Liquid Cinema"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "tigerbeats_cinema_bg"
        private const val NOTIFICATION_ID = 4429
        private const val ACTION_START = "com.example.cinema.ACTION_BG_START"
        private const val ACTION_TOGGLE = "com.example.cinema.ACTION_BG_TOGGLE"
        private const val ACTION_REWIND = "com.example.cinema.ACTION_BG_REWIND"
        private const val ACTION_FORWARD = "com.example.cinema.ACTION_BG_FORWARD"
        private const val ACTION_STOP = "com.example.cinema.ACTION_BG_STOP"
        private const val ACTION_REFRESH = "com.example.cinema.ACTION_BG_REFRESH"

        fun start(context: Context) {
            val intent = Intent(context, CinemaBackgroundService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                try { context.startService(intent) } catch (_: Exception) {}
            }
        }

        fun refreshNotification(context: Context) {
            val intent = Intent(context, CinemaBackgroundService::class.java).setAction(ACTION_REFRESH)
            try {
                context.startService(intent)
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, CinemaBackgroundService::class.java))
            } catch (_: Exception) {}
        }
    }
}
