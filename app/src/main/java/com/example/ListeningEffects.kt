package com.example

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import androidx.annotation.OptIn
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Studio-Grade Android Hardware DSP Chain (Dolby Atmos 3D + boAt Signature Bass + Viral Slowed+Reverb)
 * attached directly to Media3 ExoPlayer's audio session:
 * - 5-band Hardware Equalizer (7 studio profiles + custom Dolby Bass/Treble tuning)
 * - Hardware BassBoost (0..1000 punchy sub-bass drive)
 * - Hardware Virtualizer (0..1000 3D Dolby spatial soundstage widening)
 * - PresetReverb spatial hall/plate send via Media3 AuxEffectInfo
 * - EarGuard™ high-frequency fatigue limiter (>= 3.5 kHz / 8 kHz attenuation)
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
        val millibels: IntArray,
        val bassBoostStrength: Short,
        val virtualizerStrength: Short
    ) {
        ORIGINAL(
            id = "original",
            rate = 1f,
            tapePitch = false,
            headroom = 1f,
            room = PresetReverb.PRESET_NONE,
            send = 0f,
            millibels = intArrayOf(0, 0, 0, 0, 0),
            bassBoostStrength = 0,
            virtualizerStrength = 0
        ),
        CINEMA(
            id = "dolby_cinema",
            rate = 1f,
            tapePitch = false,
            headroom = 0.78f,
            room = PresetReverb.PRESET_MEDIUMHALL,
            send = 0.18f,
            millibels = intArrayOf(280, -80, 50, 190, 220),
            bassBoostStrength = 640,
            virtualizerStrength = 920
        ),
        SLOWED(
            id = "slowed_reverb",
            rate = 0.84f,
            tapePitch = true,
            headroom = 0.78f,
            room = PresetReverb.PRESET_LARGEHALL,
            send = 0.30f,
            millibels = intArrayOf(260, -90, 80, 110, -80),
            bassBoostStrength = 760,
            virtualizerStrength = 820
        ),
        LOFI(
            id = "lofi_chill",
            rate = 0.91f,
            tapePitch = true,
            headroom = 0.84f,
            room = PresetReverb.PRESET_PLATE,
            send = 0.19f,
            millibels = intArrayOf(140, 190, 45, -240, -520),
            bassBoostStrength = 480,
            virtualizerStrength = 420
        ),
        BASS(
            id = "bass_boost",
            rate = 1f,
            tapePitch = false,
            headroom = 0.68f,
            room = PresetReverb.PRESET_SMALLROOM,
            send = 0.06f,
            millibels = intArrayOf(460, 140, -30, 95, 160),
            bassBoostStrength = 980,
            virtualizerStrength = 620
        ),
        VOCAL_STUDIO(
            id = "vocal_studio",
            rate = 1f,
            tapePitch = false,
            headroom = 0.86f,
            room = PresetReverb.PRESET_PLATE,
            send = 0.10f,
            millibels = intArrayOf(-80, 90, 140, 240, 120),
            bassBoostStrength = 180,
            virtualizerStrength = 420
        ),
        NIGHTCORE(
            id = "nightcore",
            rate = 1.18f,
            tapePitch = true,
            headroom = 0.82f,
            room = PresetReverb.PRESET_SMALLROOM,
            send = 0.10f,
            millibels = intArrayOf(120, -60, 40, 140, 40),
            bassBoostStrength = 420,
            virtualizerStrength = 460
        ),
        SPATIAL_8D(
            id = "spatial_8d",
            rate = 1f,
            tapePitch = false,
            headroom = 0.78f,
            room = PresetReverb.PRESET_LARGEHALL,
            send = 0.24f,
            millibels = intArrayOf(220, -70, 90, 210, 180),
            bassBoostStrength = 680,
            virtualizerStrength = 1000
        );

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

        fun effectiveBassBoostStrength(tuning: CustomTuning = CustomTuning()): Short {
            val extra = if (tuning.bassMb > 0) ((tuning.bassMb / 450f) * 350f).roundToInt() else 0
            return (bassBoostStrength.toInt() + extra).coerceIn(0, 1000).toShort()
        }

        fun effectiveVirtualizerStrength(tuning: CustomTuning = CustomTuning()): Short {
            val extra = if (tuning.spatialSendBoost > 0f) ((tuning.spatialSendBoost / 0.14f) * 320f).roundToInt() else 0
            return (virtualizerStrength.toInt() + extra).coerceIn(0, 1000).toShort()
        }

        companion object {
            private val CENTERS = floatArrayOf(65f, 240f, 1000f, 3200f, 9000f)
            fun fromId(id: String?): Profile? = when (id) {
                "eight_d" -> SPATIAL_8D
                "vocal", "studio_vocal" -> VOCAL_STUDIO
                else -> entries.firstOrNull { it.id == id }
            }
        }
    }

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    @Suppress("DEPRECATION")
    private var virtualizer: Virtualizer? = null
    private var reverb: PresetReverb? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var boundSessionId: Int = 0
    private var lastAppliedKey: String? = null

    var hasEq: Boolean = false
        private set
    var hasBassBoost: Boolean = false
        private set
    var hasVirtualizer: Boolean = false
        private set
    var hasRoom: Boolean = false
        private set
    var hasLoudnessBoost: Boolean = false
        private set

    @OptIn(UnstableApi::class)
    @Suppress("DEPRECATION")
    fun apply(
        player: ExoPlayer,
        profile: Profile,
        earGuardEnabled: Boolean,
        tuning: CustomTuning = CustomTuning(),
        loudnessBoostDb: Int = 0
    ) {
        val sessionId = player.audioSessionId
        if (sessionId <= 0) return
        val key = "$sessionId|${profile.id}|$earGuardEnabled|${tuning.bassMb}|${tuning.trebleMb}|${tuning.spatialSendBoost}|$loudnessBoostDb"
        if (key == lastAppliedKey && boundSessionId == sessionId) return
        if (boundSessionId != 0 && boundSessionId != sessionId) {
            clearEq()
            clearBassBoost()
            clearVirtualizer()
            clearLoudness()
        }
        boundSessionId = sessionId
        lastAppliedKey = key

        // 1) Hardware 5-band Equalizer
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

        // 2) Hardware BassBoost (boAt Signature Sub-Bass Punch)
        val bassStrength = profile.effectiveBassBoostStrength(tuning)
        if (bassStrength <= 0) {
            clearBassBoost()
        } else {
            try {
                val bb = bassBoost ?: BassBoost(0, sessionId).also { bassBoost = it }
                if (bb.strengthSupported) {
                    bb.setStrength(bassStrength)
                }
                hasBassBoost = bb.setEnabled(true) == AudioEffect.SUCCESS
                if (!hasBassBoost) clearBassBoost()
            } catch (_: RuntimeException) {
                clearBassBoost()
            }
        }

        // 3) Hardware Virtualizer (Dolby Atmos 3D Soundstage Widening)
        val virtStrength = profile.effectiveVirtualizerStrength(tuning)
        if (virtStrength <= 0) {
            clearVirtualizer()
        } else {
            try {
                val virt = virtualizer ?: Virtualizer(0, sessionId).also { virtualizer = it }
                if (virt.strengthSupported) {
                    virt.setStrength(virtStrength)
                }
                hasVirtualizer = virt.setEnabled(true) == AudioEffect.SUCCESS
                if (!hasVirtualizer) clearVirtualizer()
            } catch (_: RuntimeException) {
                clearVirtualizer()
            }
        }

        // 4) Hardware LoudnessEnhancer (+0..+9 dB, capped to +4 dB when EarGuard is ON)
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

        // 5) Spatial PresetReverb via Media3 AuxEffectInfo (Lush Slowed+Reverb & Cinema Halls)
        val totalSend = (profile.send + tuning.spatialSendBoost).coerceIn(0f, 0.42f)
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

    private fun clearBassBoost() {
        hasBassBoost = false
        try { bassBoost?.release() } catch (_: RuntimeException) {}
        bassBoost = null
    }

    private fun clearVirtualizer() {
        hasVirtualizer = false
        try { virtualizer?.release() } catch (_: RuntimeException) {}
        virtualizer = null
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
        clearBassBoost()
        clearVirtualizer()
        clearLoudness()
        boundSessionId = 0
        lastAppliedKey = null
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
