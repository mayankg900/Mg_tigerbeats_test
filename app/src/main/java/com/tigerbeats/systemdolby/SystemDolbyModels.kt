package com.tigerbeats.systemdolby

/**
 * 10-band graphic EQ frequencies (Hz) spanning 31Hz sub-bass to 16kHz air,
 * plus exact DynamicsProcessing upper-edge band cutoffs (extending cleanly to 20 kHz)
 * and complementary Bark-band L/R spatial decorrelation weights for 3D stereo widening.
 */
object DolbyFrequencyBands {
    /** Display / center reference frequencies for the 10-band EQ curve and legacy fallback. */
    val FREQUENCIES_HZ: FloatArray = floatArrayOf(
        31f,
        62f,
        125f,
        250f,
        500f,
        1000f,
        2000f,
        4000f,
        8000f,
        16000f
    )

    /**
     * Exact upper-edge band cutoffs for Android [android.media.audiofx.DynamicsProcessing.EqBand].
     * Because DynamicsProcessing defines each band from prevCutoff..cutoff, setting band 0 to 45 Hz
     * and band 9 to 20 kHz ensures every octave band covers its true audible energy cleanly.
     */
    val DP_BAND_CUTOFFS_HZ: FloatArray = floatArrayOf(
        45f,     // Band 0: 0 – 45 Hz (Sub-bass rumble)
        90f,     // Band 1: 45 – 90 Hz (Kick / 808 punch)
        180f,    // Band 2: 90 – 180 Hz (Warm bass body & phone-speaker harmonic punch)
        360f,    // Band 3: 180 – 360 Hz (Low-mid fullness)
        720f,    // Band 4: 360 – 720 Hz (Midrange clarity / mud control)
        1450f,   // Band 5: 720 – 1450 Hz (Vocal core)
        2900f,   // Band 6: 1450 – 2900 Hz (Dialogue presence & intelligibility)
        5800f,   // Band 7: 2900 – 5800 Hz (Crisp detail, attack & footsteps)
        11500f,  // Band 8: 5800 – 11500 Hz (Dolby brilliance & shimmer)
        20000f   // Band 9: 11500 – 20000 Hz (Open holographic air up to Nyquist)
    )

    val LABELS: List<String> = listOf(
        "31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
    )

    /**
     * Complementary Bark-band stereo spatialization weights for Post-EQ Left (+) vs Right (-).
     * Sub-bass (0–180 Hz) stays 0.0 (100% mono-locked punch), while 250 Hz–20 kHz creates
     * natural psychoacoustic Interaural Level Differences (ILD) for an expansive 3D soundstage
     * on both stereo speakers and headphones—even on OEMs where legacy Virtualizer is subtle.
     */
    val SPATIAL_LR_WEIGHTS: FloatArray = floatArrayOf(
        0.0f,    // 31 Hz  — locked center
        0.0f,    // 62 Hz  — locked center
        0.0f,    // 125 Hz — locked center
        0.55f,   // 250 Hz — warm spatial bloom
        -0.65f,  // 500 Hz — complementary room cue
        0.75f,   // 1K     — mid-stage separation
        -0.85f,  // 2K     — wide vocal/instrument halo
        1.00f,   // 4K     — primary pinna surround cue
        -0.82f,  // 8K     — airy lateral brilliance
        0.92f    // 16K    — open overhead atmosphere
    )

    /** 3-Band Multi-Band Compressor (MBC) upper crossover boundaries in Hz. */
    val MBC_CUTOFFS_HZ: FloatArray = floatArrayOf(
        220f,    // Band 0: Sub-bass & bass authority
        3800f,   // Band 1: Vocals, dialogue & instruments
        20000f   // Band 2: Presence, sparkle & 3D spatial air
    )
}

/**
 * Per-band multi-band compressor tuning parameters calibrated for upward-richness
 * Dolby-style dynamic leveling (lifts quiet details & ambience while taming harsh peaks).
 */
data class MbcBandTuning(
    val cutoffHz: Float,
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDb: Float,
    val kneeWidthDb: Float,
    val preGainDb: Float,
    val postGainDb: Float
)

/**
 * Curated whole-device MGarmac-o Dolby-grade acoustic presets.
 */
enum class DolbyPreset(
    val displayName: String,
    val subtitle: String,
    val eqGainsDb: FloatArray,
    val postAirSheenDb: FloatArray,
    val mbcBands: List<MbcBandTuning>,
    val defaultVirtualizerStrength: Int,
    val defaultBassBoostStrength: Int,
    val defaultVolumeLevelerStrength: Int,
    val inputGainDb: Float,
    val maxLimiterRiseDb: Float
) {
    CINEMA_3D(
        displayName = "Cinema 3D",
        subtitle = "Dolby-style dynamic rise, wide 3D surround, rich sub-bass & clear dialogue",
        eqGainsDb = floatArrayOf(4.8f, 4.6f, 3.0f, 0.8f, -0.8f, 1.8f, 3.5f, 4.2f, 3.8f, 3.4f),
        postAirSheenDb = floatArrayOf(0.4f, 0.5f, 0.3f, 0.0f, -0.2f, 0.4f, 0.8f, 1.2f, 1.4f, 1.6f),
        mbcBands = listOf(
            MbcBandTuning(220f, 12f, 115f, 2.4f, -22f, 8f, 2.5f, 4.8f),
            MbcBandTuning(3800f, 7f, 75f, 2.2f, -24f, 8f, 2.4f, 5.2f),
            MbcBandTuning(20000f, 5f, 60f, 2.0f, -25f, 7f, 2.4f, 5.0f)
        ),
        defaultVirtualizerStrength = 900,
        defaultBassBoostStrength = 640,
        defaultVolumeLevelerStrength = 740,
        inputGainDb = 2.6f,
        maxLimiterRiseDb = 4.2f
    ),
    MUSIC_STUDIO(
        displayName = "Music Studio",
        subtitle = "Full-bodied mastering lift, tight punchy bass & silky holographic highs",
        eqGainsDb = floatArrayOf(3.6f, 3.2f, 2.0f, 0.5f, -0.4f, 1.0f, 2.2f, 3.0f, 3.5f, 3.8f),
        postAirSheenDb = floatArrayOf(0.3f, 0.4f, 0.2f, 0.0f, 0.0f, 0.3f, 0.6f, 1.0f, 1.3f, 1.5f),
        mbcBands = listOf(
            MbcBandTuning(220f, 12f, 100f, 2.1f, -20f, 8f, 2.0f, 4.0f),
            MbcBandTuning(3800f, 9f, 80f, 1.9f, -22f, 8f, 1.8f, 4.2f),
            MbcBandTuning(20000f, 6f, 60f, 1.8f, -23f, 7f, 2.0f, 4.4f)
        ),
        defaultVirtualizerStrength = 740,
        defaultBassBoostStrength = 520,
        defaultVolumeLevelerStrength = 680,
        inputGainDb = 2.2f,
        maxLimiterRiseDb = 3.8f
    ),
    BASS_BEAST(
        displayName = "Bass Beast",
        subtitle = "Deep sub-bass slam & powerful loudness lift with zero-clip safety",
        eqGainsDb = floatArrayOf(7.8f, 7.2f, 5.0f, 1.6f, -1.2f, 0.6f, 2.2f, 3.0f, 3.4f, 2.8f),
        postAirSheenDb = floatArrayOf(0.8f, 0.8f, 0.4f, 0.0f, -0.3f, 0.2f, 0.6f, 1.0f, 1.2f, 1.0f),
        mbcBands = listOf(
            MbcBandTuning(220f, 10f, 110f, 2.8f, -23f, 8f, 3.2f, 5.8f),
            MbcBandTuning(3800f, 8f, 80f, 2.1f, -22f, 7f, 1.8f, 4.2f),
            MbcBandTuning(20000f, 5f, 60f, 2.0f, -24f, 6f, 2.0f, 4.4f)
        ),
        defaultVirtualizerStrength = 760,
        defaultBassBoostStrength = 900,
        defaultVolumeLevelerStrength = 780,
        inputGainDb = 2.4f,
        maxLimiterRiseDb = 4.4f
    ),
    GAMING_3D(
        displayName = "Gaming 3D",
        subtitle = "Ultra-wide 360° spatial soundstage, sharp footsteps & explosive impact",
        eqGainsDb = floatArrayOf(3.4f, 3.0f, 1.4f, -0.8f, 0.6f, 2.2f, 4.4f, 5.2f, 4.6f, 3.6f),
        postAirSheenDb = floatArrayOf(0.2f, 0.3f, 0.0f, -0.2f, 0.2f, 0.6f, 1.1f, 1.6f, 1.5f, 1.4f),
        mbcBands = listOf(
            MbcBandTuning(220f, 8f, 90f, 2.5f, -21f, 7f, 2.2f, 4.4f),
            MbcBandTuning(3800f, 5f, 55f, 2.5f, -26f, 7f, 2.8f, 5.6f),
            MbcBandTuning(20000f, 4f, 50f, 2.3f, -26f, 6f, 2.6f, 5.4f)
        ),
        defaultVirtualizerStrength = 980,
        defaultBassBoostStrength = 560,
        defaultVolumeLevelerStrength = 760,
        inputGainDb = 2.8f,
        maxLimiterRiseDb = 4.2f
    ),
    VOCAL_CLEAR(
        displayName = "Vocal Clear",
        subtitle = "Forward studio dialogue, podcast leveling & effortless voice clarity",
        eqGainsDb = floatArrayOf(-1.4f, -0.8f, 0.2f, 1.4f, 2.8f, 4.4f, 5.0f, 4.0f, 2.4f, 1.4f),
        postAirSheenDb = floatArrayOf(-0.4f, -0.2f, 0.0f, 0.3f, 0.6f, 1.0f, 1.4f, 1.2f, 0.8f, 0.6f),
        mbcBands = listOf(
            MbcBandTuning(220f, 14f, 120f, 2.2f, -22f, 7f, 0.4f, 1.6f),
            MbcBandTuning(3800f, 6f, 65f, 2.6f, -26f, 8f, 3.0f, 5.8f),
            MbcBandTuning(20000f, 5f, 60f, 2.0f, -24f, 6f, 1.6f, 3.8f)
        ),
        defaultVirtualizerStrength = 520,
        defaultBassBoostStrength = 260,
        defaultVolumeLevelerStrength = 720,
        inputGainDb = 2.4f,
        maxLimiterRiseDb = 4.0f
    );

    companion object {
        fun fromNameOrDefault(raw: String?): DolbyPreset {
            if (raw.isNullOrBlank()) return CINEMA_3D
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: CINEMA_3D
        }
    }
}

/**
 * Detected physical audio output route with automatic acoustic compensation curves.
 * Phone speakers use psychoacoustic upper-bass harmonics (125–250 Hz) + presence sparkle
 * so speakers sound noticeably fuller, wider, and louder without sub-45 Hz distortion.
 */
enum class AudioOutputDevice(
    val displayName: String,
    val eqOffsetDb: FloatArray,
    val virtualizerScale: Float,
    val bassScale: Float,
    val loudnessScale: Float
) {
    PHONE_SPEAKER(
        displayName = "Phone Speakers",
        // Trim only ultra-sub 31Hz excursion while boosting 125-250Hz virtual bass & crisp 2-8kHz presence
        eqOffsetDb = floatArrayOf(-1.4f, -0.3f, 1.8f, 1.2f, 0.6f, 1.0f, 1.5f, 1.7f, 1.3f, 1.0f),
        virtualizerScale = 0.92f,
        bassScale = 0.80f,
        loudnessScale = 0.90f
    ),
    WIRED_HEADPHONES(
        displayName = "Wired Headphones",
        // Full sub-bass extension & expansive open spatial soundstage
        eqOffsetDb = floatArrayOf(1.0f, 0.8f, 0.3f, 0.0f, 0.0f, 0.2f, 0.4f, 0.6f, 0.9f, 1.1f),
        virtualizerScale = 1.0f,
        bassScale = 1.0f,
        loudnessScale = 1.0f
    ),
    BLUETOOTH(
        displayName = "Bluetooth Audio",
        // Restore SBC/AAC upper-treble air & keep wireless bass tight and punchy
        eqOffsetDb = floatArrayOf(0.8f, 0.6f, 0.0f, 0.0f, 0.2f, 0.4f, 0.8f, 1.2f, 1.8f, 2.0f),
        virtualizerScale = 1.0f,
        bassScale = 0.96f,
        loudnessScale = 1.0f
    ),
    USB_OR_EXTERNAL(
        displayName = "USB / External Audio",
        // Clean transparent lift for external DACs, car audio, and HDMI receivers
        eqOffsetDb = floatArrayOf(0.4f, 0.3f, 0.0f, 0.0f, 0.0f, 0.2f, 0.4f, 0.5f, 0.6f, 0.8f),
        virtualizerScale = 0.90f,
        bassScale = 0.94f,
        loudnessScale = 0.95f
    )
}

/**
 * User-configurable settings persisted by [SystemDolbyEngine].
 */
data class SystemDolbyConfig(
    val preset: DolbyPreset = DolbyPreset.CINEMA_3D,
    val virtualizerStrength: Int = DolbyPreset.CINEMA_3D.defaultVirtualizerStrength,
    val bassBoostStrength: Int = DolbyPreset.CINEMA_3D.defaultBassBoostStrength,
    val volumeLevelerStrength: Int = DolbyPreset.CINEMA_3D.defaultVolumeLevelerStrength,
    val compatibilityModeSession0: Boolean = true,
    val autoDeviceTuning: Boolean = true,
    val dialogueClarityStrength: Int = 450,
    val customEqOffsetsDb: List<Float> = List(DolbyFrequencyBands.FREQUENCIES_HZ.size) { 0f }
) {
    /** True if the user has applied any non-zero trim on the 10-band custom graphic EQ. */
    val hasCustomEqTrim: Boolean
        get() = customEqOffsetsDb.any { kotlin.math.abs(it) >= 0.05f }

    /**
     * Computes the effective 10-band Pre-EQ curve (dB) combining preset, output device profile,
     * sub-bass slider adjustment, dialogue clarity boost, and user 10-band custom EQ offsets,
     * safely bounded to [-12 dB, +12 dB].
     */
    fun computeEffectiveEqDb(outputDevice: AudioOutputDevice): FloatArray {
        val base = preset.eqGainsDb
        val deviceOffset = if (autoDeviceTuning) outputDevice.eqOffsetDb else FloatArray(10)
        val bassDeltaNorm = ((bassBoostStrength - preset.defaultBassBoostStrength) / 1000f)
            .coerceIn(-0.85f, 0.85f)
        val bassScale = if (autoDeviceTuning) outputDevice.bassScale else 1.0f
        // Dialogue clarity centers around 450 (neutral); raising to 1000 adds up to +3.0 dB vocal presence
        val dialogueDelta = ((dialogueClarityStrength - 450) / 550f).coerceIn(-0.85f, 1.0f)

        return FloatArray(DolbyFrequencyBands.FREQUENCIES_HZ.size) { index ->
            val sliderBassTrim = when (index) {
                0 -> bassDeltaNorm * 5.2f * bassScale
                1 -> bassDeltaNorm * 4.4f * bassScale
                2 -> bassDeltaNorm * 2.4f * bassScale
                else -> 0f
            }
            val dialogueTrim = when (index) {
                4 -> dialogueDelta * 0.9f   // 500 Hz warmth
                5 -> dialogueDelta * 2.1f   // 1 kHz vocal core
                6 -> dialogueDelta * 3.0f   // 2 kHz dialogue intelligibility
                7 -> dialogueDelta * 2.2f   // 4 kHz consonant crispness
                else -> 0f
            }
            val userTrim = customEqOffsetsDb.getOrElse(index) { 0f }.coerceIn(-6f, 6f)
            (base[index] + deviceOffset[index] + sliderBassTrim + dialogueTrim + userTrim).coerceIn(-12f, 12f)
        }
    }

    /**
     * Computes per-channel 10-band Post-EQ (dB) delivering Dolby air sheen plus
     * complementary Bark-band L/R spatial decorrelation scaled by [virtualizerStrength].
     */
    fun computePostEqDbForChannel(channelIndex: Int, outputDevice: AudioOutputDevice): FloatArray {
        val virtNorm = (computeEffectiveVirtualizer(outputDevice) / 1000f).coerceIn(0f, 1f)
        val levelNorm = (volumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        // Up to +/-2.35 dB complementary ILD spatial spread on 250 Hz..16 kHz (0 dB on bass)
        val spatialSpreadDb = virtNorm * 2.35f
        val channelSign = if (channelIndex % 2 == 0) 1f else -1f
        val sheenScale = 0.55f + 0.55f * levelNorm

        return FloatArray(DolbyFrequencyBands.FREQUENCIES_HZ.size) { i ->
            val sheen = preset.postAirSheenDb[i] * sheenScale
            val spatial = DolbyFrequencyBands.SPATIAL_LR_WEIGHTS[i] * spatialSpreadDb * channelSign
            (sheen + spatial).coerceIn(-6f, 6f)
        }
    }

    /**
     * Computes clean brickwall-protected loudness rise (dB) applied through DynamicsProcessing
     * Limiter makeup (`threshold = -0.3 - riseDb`, `postGain = +riseDb`, keeping peak ceiling -0.3 dB).
     */
    fun computeEffectiveLimiterRiseDb(outputDevice: AudioOutputDevice): Float {
        val norm = (volumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        val deviceScale = if (autoDeviceTuning) outputDevice.loudnessScale else 1.0f
        return (norm * preset.maxLimiterRiseDb * deviceScale).coerceIn(0f, 4.5f)
    }

    /**
     * Computes parallel hardware [android.media.audiofx.LoudnessEnhancer] target gain in millibels.
     * Moderate when DynamicsProcessing is active (prevents over-driving), stronger on legacy fallback.
     */
    fun computeLoudnessEnhancerGainMb(outputDevice: AudioOutputDevice, withDynamicsProcessing: Boolean): Int {
        val norm = (volumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        if (norm <= 0.02f) return 0
        val deviceScale = if (autoDeviceTuning) outputDevice.loudnessScale else 1.0f
        val maxMb = if (withDynamicsProcessing) 280f else 560f
        return (norm * maxMb * deviceScale).toInt().coerceIn(0, 600)
    }

    fun computeEffectiveVirtualizer(outputDevice: AudioOutputDevice): Short {
        val scale = if (autoDeviceTuning) outputDevice.virtualizerScale else 1.0f
        return (virtualizerStrength * scale).toInt().coerceIn(0, 1000).toShort()
    }

    fun computeEffectiveBassBoost(outputDevice: AudioOutputDevice): Short {
        val scale = if (autoDeviceTuning) outputDevice.bassScale else 1.0f
        return (bassBoostStrength * scale).toInt().coerceIn(0, 1000).toShort()
    }
}

/**
 * Observable runtime telemetry published by [SystemDolbyEngine.state].
 */
data class SystemDolbyState(
    val isServiceRunning: Boolean = false,
    val isEnabled: Boolean = false,
    val isPausedForCall: Boolean = false,
    val isCompareBypassActive: Boolean = false,
    val config: SystemDolbyConfig = SystemDolbyConfig(),
    val activeOutputDevice: AudioOutputDevice = AudioOutputDevice.PHONE_SPEAKER,
    val activeOutputDeviceName: String = AudioOutputDevice.PHONE_SPEAKER.displayName,
    val activeSessionCount: Int = 0,
    val activePackages: List<String> = emptyList(),
    val session0Attached: Boolean = false,
    val hasDumpPermission: Boolean = false,
    val usingDynamicsProcessing: Boolean = false,
    val isAudioEffectVerifiedActive: Boolean = false,
    val activeEngineSummary: String = "Standby",
    val lastError: String? = null
)
