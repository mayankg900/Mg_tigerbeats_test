package com.example

import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import androidx.annotation.OptIn
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Bounded Android Hardware DSP Chain attached to Media3 ExoPlayer audio session:
 * - 5-band Equalizer (6 studio profiles + custom Dolby Bass/Treble tuning)
 * - EarGuard™ high-frequency fatigue limiter (>= 3.5 kHz / 8 kHz attenuation)
 * - PresetReverb spatial room send via Media3 AuxEffectInfo
 * - LoudnessEnhancer hardware volume boost (0..+9 dB, safely bounded under EarGuard)
 */
class ListeningEffects {
    data class CustomTuning(
        val bassMb: Int = 0,
        val trebleMb: Int = 0,
        val spatialSendBoost: Float = 0f
    ) {
        val isActive: Boolean get() = bassMb != 0 || trebleMb != 0 || spatialSendBoost > 0f
    }

    enum class Profile(
        val id: String,
        val rate: Float,
        val tapePitch: Boolean,
        val headroom: Float,
        val room: Short,
        val send: Float,
        val millibels: IntArray
    ) {
        ORIGINAL("original", 1f, false, 1f, PresetReverb.PRESET_NONE, 0f, intArrayOf(0, 0, 0, 0, 0)),
        CINEMA("dolby_cinema", 1f, false, 0.73f, PresetReverb.PRESET_MEDIUMROOM, 0.12f, intArrayOf(260, -130, 30, 150, 170)),
        SLOWED("slowed_reverb", 0.84f, true, 0.77f, PresetReverb.PRESET_MEDIUMHALL, 0.18f, intArrayOf(100, -135, 70, 75, -110)),
        LOFI("lofi_chill", 0.92f, true, 0.82f, PresetReverb.PRESET_SMALLROOM, 0.11f, intArrayOf(80, 165, 35, -250, -570)),
        BASS("bass_boost", 1f, false, 0.65f, PresetReverb.PRESET_NONE, 0f, intArrayOf(360, -100, 0, 40, 70)),
        NIGHTCORE("nightcore", 1.18f, true, 0.81f, PresetReverb.PRESET_SMALLROOM, 0.07f, intArrayOf(80, -80, 30, 105, -30));

        fun gainAt(hz: Float, earGuardEnabled: Boolean, tuning: CustomTuning = CustomTuning()): Int {
            var base = when {
                hz <= CENTERS[0] -> millibels[0]
                hz >= CENTERS.last() -> millibels.last()
                else -> {
                    var computed = millibels.last()
                    for (i in 1 until CENTERS.size) {
                        if (hz <= CENTERS[i]) {
                            val mix = ln((hz / CENTERS[i - 1]).toDouble()) / ln((CENTERS[i] / CENTERS[i - 1]).toDouble())
                            computed = (millibels[i - 1] * (1.0 - mix) + millibels[i] * mix).roundToInt()
                            break
                        }
                    }
                    computed
                }
            }
            if (hz <= 260f && tuning.bassMb != 0) {
                base += tuning.bassMb.coerceIn(-450, 450)
            } else if (hz >= 3000f && tuning.trebleMb != 0) {
                base += tuning.trebleMb.coerceIn(-450, 450)
            }
            if (earGuardEnabled && hz >= 3500f) {
                base = base.coerceAtMost(0) - if (hz >= 8000f) 150 else 100
            }
            return base
        }

        companion object {
            private val CENTERS = floatArrayOf(65f, 240f, 1000f, 3200f, 9000f)
            fun fromId(id: String?): Profile? = entries.firstOrNull { it.id == id }
        }
    }

    private var equalizer: Equalizer? = null
    private var reverb: PresetReverb? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var boundSessionId: Int = 0

    var hasEq: Boolean = false
        private set
    var hasRoom: Boolean = false
        private set
    var hasLoudnessBoost: Boolean = false
        private set

    @OptIn(UnstableApi::class)
    fun apply(
        player: ExoPlayer,
        profile: Profile,
        earGuardEnabled: Boolean,
        tuning: CustomTuning = CustomTuning(),
        loudnessBoostDb: Int = 0
    ) {
        val sessionId = player.audioSessionId
        if (sessionId <= 0) return
        if (boundSessionId != 0 && boundSessionId != sessionId) {
            clearEq()
            clearLoudness()
        }
        boundSessionId = sessionId

        // 1) Hardware Equalizer
        if (profile == Profile.ORIGINAL && !earGuardEnabled && !tuning.isActive) {
            clearEq()
        } else {
            try {
                val eq = equalizer ?: Equalizer(0, sessionId).also { equalizer = it }
                val range = eq.bandLevelRange
                for (band in 0 until eq.numberOfBands) {
                    val bandShort = band.toShort()
                    val centerHz = eq.getCenterFreq(bandShort) / 1000f
                    val gain = profile.gainAt(centerHz, earGuardEnabled, tuning)
                    val clamped = gain.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                    eq.setBandLevel(bandShort, clamped)
                }
                hasEq = eq.setEnabled(true) == AudioEffect.SUCCESS
                if (!hasEq) clearEq()
            } catch (_: RuntimeException) {
                clearEq()
            }
        }

        // 2) Hardware LoudnessEnhancer (+0..+9 dB, capped to +4 dB when EarGuard is ON)
        val effectiveGainMb = computeLoudnessGainMb(loudnessBoostDb, earGuardEnabled)
        if (effectiveGainMb <= 0) {
            clearLoudness()
        } else {
            try {
                val le = loudnessEnhancer ?: LoudnessEnhancer(sessionId).also { loudnessEnhancer = it }
                le.setTargetGain(effectiveGainMb)
                hasLoudnessBoost = le.setEnabled(true) == AudioEffect.SUCCESS
                if (!hasLoudnessBoost) clearLoudness()
            } catch (_: RuntimeException) {
                clearLoudness()
            }
        }

        // 3) Spatial PresetReverb via Media3 AuxEffectInfo
        val totalSend = (profile.send + tuning.spatialSendBoost).coerceIn(0f, 0.35f)
        if (totalSend <= 0f) {
            clearRoom(player)
            return
        }

        try {
            val rev = reverb ?: PresetReverb(0, 0).also { reverb = it }
            rev.preset = if (profile.room != PresetReverb.PRESET_NONE) profile.room else PresetReverb.PRESET_SMALLROOM
            if (rev.setEnabled(true) != AudioEffect.SUCCESS) {
                clearRoom(player)
                return
            }
            player.setAuxEffectInfo(AuxEffectInfo(rev.id, totalSend))
            hasRoom = true
        } catch (_: RuntimeException) {
            clearRoom(player)
        }
    }

    private fun clearEq() {
        hasEq = false
        try { equalizer?.release() } catch (_: RuntimeException) {}
        equalizer = null
    }

    private fun clearLoudness() {
        hasLoudnessBoost = false
        try { loudnessEnhancer?.release() } catch (_: RuntimeException) {}
        loudnessEnhancer = null
    }

    @OptIn(UnstableApi::class)
    private fun clearRoom(player: ExoPlayer?) {
        hasRoom = false
        reverb?.let { rev ->
            try {
                player?.setAuxEffectInfo(AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f))
            } catch (_: RuntimeException) {}
            try { rev.release() } catch (_: RuntimeException) {}
        }
        reverb = null
    }

    @OptIn(UnstableApi::class)
    fun release(player: ExoPlayer?) {
        clearRoom(player)
        clearEq()
        clearLoudness()
        boundSessionId = 0
    }

    companion object {
        fun computeLoudnessGainMb(boostDb: Int, earGuardEnabled: Boolean): Int {
            val safeDb = boostDb.coerceIn(0, 9)
            if (safeDb == 0) return 0
            val cappedDb = if (earGuardEnabled) safeDb.coerceAtMost(4) else safeDb
            return cappedDb * 100
        }
    }
}
