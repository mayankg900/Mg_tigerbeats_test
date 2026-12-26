package com.tigerbeats.armaco

import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MGarmacUnifiedStatus(
    val activeDevice: ConnectedAudioDeviceState = ConnectedAudioDeviceState(),
    val voiceBooster: VoiceBoosterState = VoiceBoosterState(),
    val earGuardWarning: Boolean = false,
    val earGuardVolumePercent: Int = 0
)

/**
 * Upgraded Unified Sound System Coordinator for MGarmac-o.
 *
 * Connects existing SystemArmacoEngine (10-band DynamicsProcessing + EarGuard + Presets)
 * with the new Smart AudioDeviceManager, VoiceBooster (non-DJ only), and Pro DJMixer2Deck.
 * Does NOT break existing playback, Video Enhance, or EarGuard safety rules.
 */
object MGarmacSoundEngine {

    private val _status = MutableStateFlow(MGarmacUnifiedStatus())
    val status: StateFlow<MGarmacUnifiedStatus> = _status.asStateFlow()

    fun initializeAll(context: Context) {
        val app = context.applicationContext
        SystemArmacoEngine.initialize(app)
        AudioDeviceManager.startMonitoring(app)
        VoiceBooster.ensureLoaded(app)
        refreshUnifiedStatus(app)
    }

    fun refreshUnifiedStatus(context: Context) {
        val app = context.applicationContext
        val dev = AudioDeviceManager.refreshActiveDevice(app, showToast = false)
        val vb = VoiceBooster.state.value
        val volPct = readMediaVolumePercent(app)
        val djVolPct = (DJMixer2Deck.uiState.value.masterVolume * 100f).toInt()
        val effectiveVol = maxOf(volPct, if (dev.isDjModeActive) djVolPct else 0)
        _status.value = MGarmacUnifiedStatus(
            activeDevice = dev,
            voiceBooster = vb,
            earGuardWarning = effectiveVol > 85,
            earGuardVolumePercent = effectiveVol
        )
    }

    fun readMediaVolumePercent(context: Context): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((cur * 100f) / max).toInt().coerceIn(0, 100)
    }
}
