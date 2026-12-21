package com.tigerbeats.armaco

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Manifest-registered receiver for global Android media session open/close broadcasts
 * (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION`).
 *
 * Passively forwards third-party app sessions (YouTube, Spotify, Netflix, games, etc.)
 * to [SystemArmacoService] when whole-device ARMAC-O enhancement is enabled.
 */
class SystemArmacoSessionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        if (action != AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION &&
            action != AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION
        ) {
            return
        }

        val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
        if (sessionId <= 0 || sessionId == AudioManager.ERROR) return
        val packageName = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)

        // Fast path: record & deliver directly to the live running service without an extra Intent hop
        if (SystemArmacoEngine.dispatchSessionBroadcast(action, sessionId, packageName)) {
            return
        }

        // Only wake the foreground service on session OPEN if the user previously enabled System ARMAC-O
        if (action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION &&
            SystemArmacoEngine.isPersistedEnabled(ctx)
        ) {
            val forward = Intent(ctx, SystemArmacoService::class.java).apply {
                this.action = SystemArmacoService.ACTION_SESSION_EVENT
                putExtra(SystemArmacoService.EXTRA_ORIGINAL_ACTION, action)
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            }
            try {
                ContextCompat.startForegroundService(ctx, forward)
            } catch (t: Throwable) {
                // Safe catch for Android 12+ background foreground-service start restrictions
                Log.d(TAG, "Skipped background service wake on session $sessionId: ${t.message}")
            }
        }
    }

    companion object {
        private const val TAG = "SystemArmacoReceiver"
    }
}
