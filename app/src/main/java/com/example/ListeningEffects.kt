package com.example

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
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
        ARMACO_REFERENCE(
            id = "armaco_reference",
            rate = 1f,
            tapePitch = false,
            headroom = 0.96f,
            room = PresetReverb.PRESET_NONE,
            send = 0f,
            millibels = intArrayOf(180, -60, 75, 165, 195),
            bassBoostStrength = 340,
            virtualizerStrength = 480
        ),
        CINEMA(
            id = "dolby_cinema",
            rate = 1f,
            tapePitch = false,
            headroom = 0.92f,
            room = PresetReverb.PRESET_PLATE,
            send = 0.14f,
            millibels = intArrayOf(310, -105, 195, 355, 320),
            bassBoostStrength = 640,
            virtualizerStrength = 960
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
            headroom = 0.88f,
            room = PresetReverb.PRESET_PLATE,
            send = 0.08f,
            millibels = intArrayOf(-60, -90, 195, 320, 190),
            bassBoostStrength = 140,
            virtualizerStrength = 460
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
            headroom = 0.90f,
            room = PresetReverb.PRESET_PLATE,
            send = 0.18f,
            millibels = intArrayOf(290, -110, 185, 340, 310),
            bassBoostStrength = 620,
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
                "reference", "studio_reference", "armaco_studio" -> ARMACO_REFERENCE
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
    private var dynamicsProcessing: DynamicsProcessing? = null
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
    var hasDynamicsProcessing: Boolean = false
        private set

    @OptIn(UnstableApi::class)
    @Suppress("DEPRECATION")
    fun apply(
        player: ExoPlayer,
        profile: Profile,
        earGuardEnabled: Boolean,
        tuning: CustomTuning = CustomTuning(),
        loudnessBoostDb: Int = 0,
        floatDspActive: Boolean = false,
        nativeSpatialActive: Boolean = false
    ) {
        val sessionId = player.audioSessionId
        if (sessionId <= 0) return
        val key = "$sessionId|${profile.id}|$earGuardEnabled|${tuning.bassMb}|${tuning.trebleMb}|${tuning.spatialSendBoost}|$loudnessBoostDb|$floatDspActive|$nativeSpatialActive"
        if (key == lastAppliedKey && boundSessionId == sessionId) return
        if (boundSessionId != 0 && boundSessionId != sessionId) {
            clearEq()
            clearBassBoost()
            clearVirtualizer()
            clearLoudness()
            clearDynamicsProcessing()
        }
        boundSessionId = sessionId
        lastAppliedKey = key

        // When the 32-bit float Media3 AudioProcessor handles 10-band EQ, Noise Cancellation,
        // M/S Spatializer, Loudness, and -1.0 dBTP limiting, avoid double-EQ/double-virtualization
        // and pair it cleanly with API 28+ hardware DynamicsProcessing multiband glue + limiter.
        if (floatDspActive) {
            clearEq()
            clearBassBoost()
            clearVirtualizer()
            clearLoudness()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                applyHardwareDynamicsProcessing(sessionId, profile, earGuardEnabled)
            }
            applyRoomReverb(player, profile, tuning)
            return
        }

        clearDynamicsProcessing()

        // 1) Hardware 5-band Equalizer (Legacy fallback path when float DSP is bypassed)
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

        // 3) Hardware Virtualizer (skip when OS Android 13+ Spatializer is active to prevent double processing)
        val virtStrength = if (nativeSpatialActive) 0.toShort() else profile.effectiveVirtualizerStrength(tuning)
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
        applyRoomReverb(player, profile, tuning)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyHardwareDynamicsProcessing(
        sessionId: Int,
        profile: Profile,
        earGuardEnabled: Boolean
    ) {
        if (profile == Profile.ORIGINAL && !earGuardEnabled) {
            clearDynamicsProcessing()
            return
        }
        try {
            val dp = dynamicsProcessing ?: run {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
                    false, 0, // Pre-EQ handled in 32-bit float processor
                    true, 3,  // 3-band mastering MBC glue
                    false, 0, // Post-EQ handled in 32-bit float processor
                    true      // Hardware -1.0 dBTP safety limiter
                ).build()
                DynamicsProcessing(0, sessionId, cfg).also { dynamicsProcessing = it }
            }

            // Dolby-style 3-band upward mastering glue (Low < 220 Hz, Mid 220–3500 Hz, High > 3500 Hz)
            // Adds smooth presence & volume lift while brickwall limiter keeps peaks strictly distortion-free.
            val mbc = DynamicsProcessing.Mbc(true, true, 3)
            val cutoffs = floatArrayOf(220f, 3500f, 20000f)
            val thresholds = when (profile) {
                Profile.BASS -> floatArrayOf(-20f, -21f, -20f)
                Profile.CINEMA, Profile.SPATIAL_8D -> floatArrayOf(-21f, -23f, -22f)
                Profile.VOCAL_STUDIO -> floatArrayOf(-19f, -24f, -21f)
                else -> floatArrayOf(-20f, -21f, -20f)
            }
            val ratios = floatArrayOf(1.9f, 1.75f, 1.85f)
            val postGains = when (profile) {
                Profile.ORIGINAL -> floatArrayOf(0f, 0f, 0f)
                Profile.CINEMA, Profile.SPATIAL_8D -> floatArrayOf(2.0f, 2.2f, 2.1f)
                Profile.BASS -> floatArrayOf(2.6f, 1.6f, 1.8f)
                Profile.VOCAL_STUDIO -> floatArrayOf(0.8f, 2.5f, 1.6f)
                Profile.ARMACO_REFERENCE -> floatArrayOf(1.3f, 1.4f, 1.5f)
                else -> floatArrayOf(1.5f, 1.5f, 1.4f)
            }
            val highTrim = if (earGuardEnabled) -1.2f else 0f
            for (b in 0 until 3) {
                val pg = if (b == 2) (postGains[b] + highTrim).coerceAtLeast(0f) else postGains[b]
                val band = DynamicsProcessing.MbcBand(
                    true,
                    cutoffs[b],
                    9f,     // crisp musical attack ms
                    85f,    // smooth musical release ms
                    ratios[b],
                    thresholds[b],
                    7f,     // soft knee dB
                    -90f,   // noise gate off (handled in 32-bit float denoiser)
                    1.0f,   // expander ratio 1:1
                    if (profile == Profile.ORIGINAL) 0f else 1.2f, // gentle input warmth
                    pg      // clean upward mastering rise
                )
                mbc.setBand(b, band)
            }
            dp.setMbcAllChannelsTo(mbc)

            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                1.0f,   // 1 ms attack
                55.0f,  // 55 ms release
                16.0f,  // brickwall ratio
                -0.6f,  // -0.6 dB ceiling
                0.0f
            )
            dp.setLimiterAllChannelsTo(limiter)
            hasDynamicsProcessing = dp.setEnabled(true) == AudioEffect.SUCCESS
            if (!hasDynamicsProcessing) clearDynamicsProcessing()
        } catch (_: Throwable) {
            clearDynamicsProcessing()
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyRoomReverb(player: ExoPlayer, profile: Profile, tuning: CustomTuning) {
        val totalSend = (profile.send + tuning.spatialSendBoost).coerceIn(0f, 0.38f)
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

    private fun clearDynamicsProcessing() {
        hasDynamicsProcessing = false
        try { dynamicsProcessing?.release() } catch (_: Throwable) {}
        dynamicsProcessing = null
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
        clearDynamicsProcessing()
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
