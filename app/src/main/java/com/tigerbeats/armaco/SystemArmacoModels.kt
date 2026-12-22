package com.tigerbeats.armaco

import kotlin.math.abs

/**
 * 10-band graphic EQ frequencies (Hz) spanning 31Hz sub-bass to 16kHz air,
 * plus exact DynamicsProcessing upper-edge band cutoffs (extending cleanly to 20 kHz)
 * and gentle psychoacoustic Bark-band L/R stereo width weights.
 */
object ArmacoFrequencyBands {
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
        11500f,  // Band 8: 5800 – 11500 Hz (ARMAC-O brilliance & shimmer)
        20000f   // Band 9: 11500 – 20000 Hz (Open holographic air up to Nyquist)
    )

    val LABELS: List<String> = listOf(
        "31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
    )

    /**
     * Subtle, fatigue-free Bark-band stereo widening weights for Post-EQ Left (+) vs Right (-).
     * Sub-bass (0–180 Hz) stays 0.0 (100% mono-locked punch). High-mid swings are kept gentle
     * so instruments stay anchored naturally instead of comb-filter panning across ears.
     */
    val SPATIAL_LR_WEIGHTS: FloatArray = floatArrayOf(
        0.0f,    // 31 Hz  — locked center
        0.0f,    // 62 Hz  — locked center
        0.0f,    // 125 Hz — locked center
        0.22f,   // 250 Hz — subtle warm bloom
        -0.25f,  // 500 Hz — gentle lateral separation
        0.30f,   // 1K     — natural stage width
        -0.36f,  // 2K     — smooth halo without vocal shift
        0.48f,   // 4K     — refined pinna cue
        -0.55f,  // 8K     — airy shimmer
        0.65f    // 16K    — open overhead atmosphere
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
 * ARMAC-O dynamic leveling (lifts quiet details & ambience while taming harsh peaks).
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
 * Whole-device session attachment strategy for handling OEM Audio HAL quirks.
 */
enum class SessionRoutingMode(val displayName: String, val subtitle: String) {
    AUTO(
        displayName = "Auto Safe",
        subtitle = "Uses Session 0 Global Mix; automatically activates per-app fallback if OEM blocks it"
    ),
    SESSION_0_ONLY(
        displayName = "Global Only",
        subtitle = "Lightweight Session 0 master mix only (lowest battery & CPU usage)"
    ),
    HYBRID_SAFE(
        displayName = "Hybrid Force",
        subtitle = "Runs Session 0 + active per-app sessions (fixes stubborn OEMs that mute Session 0 on BT/apps)"
    );

    companion object {
        fun fromNameOrDefault(raw: String?): SessionRoutingMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * Curated Signature Sound Profiles inspired by flagship acoustic engineering curves
 * (Dolby Atmos, boAt Signature Bass, JBL Party Punch, Sony Hi-Res, Harman Target,
 * Bose Warm Comfort, Sennheiser Open Air, Apple Spatial Neutral).
 *
 * Layered cleanly through the 10-band DynamicsProcessing Pre/Post-EQ + auto-preamp
 * compensation + -0.4 dBFS brickwall limiter so every signature sounds unmistakably
 * rich and clean without clipping or brand misrepresentation.
 */
enum class ArmacoSignatureProfile(
    val displayName: String,
    val shortBadge: String,
    val subtitle: String,
    val eqCurveDb: FloatArray,
    val virtualizerHint: Int,
    val bassHint: Int,
    val levelerHint: Int,
    val dialogueHint: Int,
    val cleanBoostHintDb: Float
) {
    NONE(
        displayName = "Preset Default",
        shortBadge = "STD",
        subtitle = "Pure MG ARMAC-O preset tuning without signature target overlay",
        eqCurveDb = FloatArray(10) { 0f },
        virtualizerHint = -1,
        bassHint = -1,
        levelerHint = -1,
        dialogueHint = -1,
        cleanBoostHintDb = -1f
    ),
    DOLBY_ATMOS_STYLE(
        displayName = "Dolby Atmos-Style",
        shortBadge = "ATMOS",
        subtitle = "Wide cinematic surround headroom, anchored vocal core, controlled sub & airy height sheen",
        eqCurveDb = floatArrayOf(4.2f, 3.8f, 1.9f, -1.0f, -0.4f, 1.9f, 3.2f, 3.8f, 4.0f, 4.6f),
        virtualizerHint = 920,
        bassHint = 560,
        levelerHint = 760,
        dialogueHint = 740,
        cleanBoostHintDb = 2.6f
    ),
    BOAT_BASS_STYLE(
        displayName = "boAt Bass-Style",
        shortBadge = "BOAT",
        subtitle = "Signature deep V-shape punch: heavy 62–125 Hz kick thump, scooped mud & sparkling treble",
        eqCurveDb = floatArrayOf(5.8f, 6.2f, 4.2f, -0.8f, -1.8f, 0.4f, 2.2f, 3.4f, 4.2f, 3.8f),
        virtualizerHint = 760,
        bassHint = 760,
        levelerHint = 800,
        dialogueHint = 520,
        cleanBoostHintDb = 2.8f
    ),
    JBL_PUNCH_STYLE(
        displayName = "JBL Punch-Style",
        shortBadge = "JBL",
        subtitle = "Energetic club-ready slam, tight upper-bass bounce, lively midrange & crisp outdoor projection",
        eqCurveDb = floatArrayOf(4.8f, 5.4f, 3.8f, 0.2f, -0.6f, 1.2f, 2.8f, 3.6f, 4.4f, 3.9f),
        virtualizerHint = 840,
        bassHint = 700,
        levelerHint = 820,
        dialogueHint = 580,
        cleanBoostHintDb = 3.0f
    ),
    SONY_HIRES_STYLE(
        displayName = "Sony Hi-Res Style",
        shortBadge = "HI-RES",
        subtitle = "LDAC-style silky detail, fast articulate bass, liquid vocals & extended 16 kHz air",
        eqCurveDb = floatArrayOf(2.8f, 2.4f, 1.0f, -0.6f, -0.2f, 1.4f, 2.4f, 3.2f, 4.4f, 5.2f),
        virtualizerHint = 720,
        bassHint = 480,
        levelerHint = 660,
        dialogueHint = 660,
        cleanBoostHintDb = 1.8f
    ),
    HARMAN_TARGET(
        displayName = "Harman Reference",
        shortBadge = "HARMAN",
        subtitle = "Gold-standard Harman listener curve: tasteful sub-bass shelf, flat neutral mids & natural pinna rise",
        eqCurveDb = floatArrayOf(3.6f, 3.0f, 1.2f, 0.0f, 0.0f, 0.4f, 1.6f, 2.6f, 2.2f, 1.8f),
        virtualizerHint = 580,
        bassHint = 450,
        levelerHint = 600,
        dialogueHint = 580,
        cleanBoostHintDb = 1.2f
    ),
    BOSE_WARM_STYLE(
        displayName = "Bose Warm-Style",
        shortBadge = "BOSE",
        subtitle = "Velvety fatigue-free warmth: rich low-end comfort, full vocals & silky non-harsh highs",
        eqCurveDb = floatArrayOf(4.6f, 4.4f, 2.8f, 1.2f, 0.4f, 0.8f, 1.4f, 1.2f, 0.6f, 0.2f),
        virtualizerHint = 680,
        bassHint = 580,
        levelerHint = 700,
        dialogueHint = 640,
        cleanBoostHintDb = 1.6f
    ),
    SENNHEISER_AIR_STYLE(
        displayName = "Sennheiser Air-Style",
        shortBadge = "OPEN",
        subtitle = "Open-back audiophile staging: refined acoustic bass, lush natural mids & airy instrument separation",
        eqCurveDb = floatArrayOf(1.8f, 1.6f, 0.6f, -0.4f, 0.4f, 1.8f, 2.6f, 2.8f, 3.8f, 4.4f),
        virtualizerHint = 860,
        bassHint = 400,
        levelerHint = 620,
        dialogueHint = 680,
        cleanBoostHintDb = 1.4f
    ),
    APPLE_SPATIAL_STYLE(
        displayName = "Apple Spatial-Style",
        shortBadge = "SPATIAL",
        subtitle = "Clean studio neutrality with intimate vocal lock, smooth punch & delicate top-end sparkle",
        eqCurveDb = floatArrayOf(2.4f, 2.0f, 0.8f, -0.2f, 0.2f, 1.2f, 2.0f, 2.4f, 3.0f, 3.6f),
        virtualizerHint = 780,
        bassHint = 420,
        levelerHint = 640,
        dialogueHint = 690,
        cleanBoostHintDb = 1.5f
    );

    companion object {
        fun fromNameOrDefault(raw: String?): ArmacoSignatureProfile =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * Curated whole-device MG ARMAC-O high-tier audiophile presets.
 */
enum class ArmacoPreset(
    val displayName: String,
    val subtitle: String,
    val eqGainsDb: FloatArray,
    val postAirSheenDb: FloatArray,
    val mbcBands: List<MbcBandTuning>,
    val defaultVirtualizerStrength: Int,
    val defaultBassBoostStrength: Int,
    val defaultVolumeLevelerStrength: Int,
    val defaultDialogueClarityStrength: Int,
    val inputGainDb: Float,
    val maxLimiterRiseDb: Float
) {
    SONG_LOVER(
        displayName = "Song Lover",
        subtitle = "Near-ear crystal mastering: tight velvet sub-bass, intimate vocals, silky air & zero-clip clarity",
        eqGainsDb = floatArrayOf(3.8f, 3.4f, 1.6f, -1.1f, -0.9f, 1.9f, 3.1f, 3.7f, 4.3f, 4.8f),
        postAirSheenDb = floatArrayOf(0.4f, 0.5f, 0.2f, -0.3f, -0.2f, 0.6f, 1.1f, 1.5f, 2.0f, 2.4f),
        mbcBands = listOf(
            MbcBandTuning(220f, 10f, 96f, 2.0f, -22f, 10f, 1.8f, 4.2f),
            MbcBandTuning(3800f, 6.5f, 72f, 1.85f, -24f, 10f, 1.8f, 4.6f),
            MbcBandTuning(20000f, 4.5f, 56f, 1.8f, -25f, 10f, 2.0f, 4.9f)
        ),
        defaultVirtualizerStrength = 760,
        defaultBassBoostStrength = 480,
        defaultVolumeLevelerStrength = 720,
        defaultDialogueClarityStrength = 660,
        inputGainDb = 1.6f,
        maxLimiterRiseDb = 4.6f
    ),
    CINEMA_3D(
        displayName = "Cinema 3D",
        subtitle = "ARMAC-O dynamic rise, wide 3D surround, deep controlled sub-bass & crisp dialogue",
        eqGainsDb = floatArrayOf(4.8f, 4.4f, 2.8f, 0.4f, -0.9f, 2.0f, 3.6f, 4.2f, 4.0f, 3.8f),
        postAirSheenDb = floatArrayOf(0.5f, 0.6f, 0.3f, 0.0f, -0.2f, 0.4f, 0.9f, 1.3f, 1.6f, 1.8f),
        mbcBands = listOf(
            MbcBandTuning(220f, 11f, 112f, 2.4f, -23f, 8f, 2.0f, 4.6f),
            MbcBandTuning(3800f, 6.5f, 74f, 2.2f, -25f, 8f, 2.0f, 4.9f),
            MbcBandTuning(20000f, 4.8f, 58f, 2.0f, -26f, 7f, 2.1f, 4.8f)
        ),
        defaultVirtualizerStrength = 900,
        defaultBassBoostStrength = 560,
        defaultVolumeLevelerStrength = 760,
        defaultDialogueClarityStrength = 680,
        inputGainDb = 1.8f,
        maxLimiterRiseDb = 4.8f
    ),
    MUSIC_STUDIO(
        displayName = "Music Studio",
        subtitle = "Balanced mastering lift, tight punchy bass & silky open highs",
        eqGainsDb = floatArrayOf(3.4f, 3.1f, 1.8f, 0.2f, -0.4f, 1.2f, 2.3f, 3.1f, 3.6f, 4.0f),
        postAirSheenDb = floatArrayOf(0.4f, 0.4f, 0.2f, 0.0f, 0.0f, 0.3f, 0.7f, 1.0f, 1.4f, 1.6f),
        mbcBands = listOf(
            MbcBandTuning(220f, 11f, 98f, 2.1f, -21f, 8f, 1.6f, 3.9f),
            MbcBandTuning(3800f, 8.5f, 78f, 1.9f, -23f, 8f, 1.5f, 4.2f),
            MbcBandTuning(20000f, 5.5f, 58f, 1.8f, -24f, 7f, 1.7f, 4.4f)
        ),
        defaultVirtualizerStrength = 680,
        defaultBassBoostStrength = 420,
        defaultVolumeLevelerStrength = 680,
        defaultDialogueClarityStrength = 520,
        inputGainDb = 1.4f,
        maxLimiterRiseDb = 4.3f
    ),
    BASS_BEAST(
        displayName = "Bass Beast",
        subtitle = "Deep punchy sub-bass slam with clean low-mid separation & brickwall zero-clip protection",
        // Rebalanced: eliminated Pre-EQ + MBC + BassBoost triple-stacking distortion
        eqGainsDb = floatArrayOf(6.4f, 6.0f, 3.8f, 0.6f, -1.6f, 0.6f, 2.2f, 3.2f, 3.6f, 3.1f),
        postAirSheenDb = floatArrayOf(0.6f, 0.6f, 0.3f, -0.2f, -0.3f, 0.3f, 0.7f, 1.1f, 1.4f, 1.2f),
        mbcBands = listOf(
            MbcBandTuning(220f, 9f, 108f, 2.6f, -23f, 9f, 2.2f, 4.6f),
            MbcBandTuning(3800f, 7.5f, 78f, 2.1f, -23f, 8f, 1.5f, 3.9f),
            MbcBandTuning(20000f, 4.8f, 58f, 2.0f, -25f, 7f, 1.7f, 4.2f)
        ),
        defaultVirtualizerStrength = 740,
        defaultBassBoostStrength = 680,
        defaultVolumeLevelerStrength = 780,
        defaultDialogueClarityStrength = 490,
        inputGainDb = 1.2f,
        maxLimiterRiseDb = 4.8f
    ),
    GAMING_3D(
        displayName = "Gaming 3D",
        subtitle = "Low-latency spatial soundstage, sharp footsteps & tight explosive impact",
        eqGainsDb = floatArrayOf(3.8f, 3.4f, 1.4f, -1.0f, 0.6f, 2.4f, 4.4f, 5.2f, 4.8f, 4.0f),
        postAirSheenDb = floatArrayOf(0.3f, 0.4f, 0.1f, -0.2f, 0.2f, 0.6f, 1.2f, 1.6f, 1.6f, 1.5f),
        mbcBands = listOf(
            MbcBandTuning(220f, 6.5f, 80f, 2.45f, -22f, 8f, 1.8f, 4.2f),
            MbcBandTuning(3800f, 4.2f, 50f, 2.4f, -26f, 8f, 2.2f, 5.0f),
            MbcBandTuning(20000f, 3.4f, 44f, 2.2f, -26f, 7f, 2.1f, 4.8f)
        ),
        defaultVirtualizerStrength = 940,
        defaultBassBoostStrength = 460,
        defaultVolumeLevelerStrength = 760,
        defaultDialogueClarityStrength = 650,
        inputGainDb = 1.7f,
        maxLimiterRiseDb = 4.6f
    ),
    VOCAL_CLEAR(
        displayName = "Vocal Clear",
        subtitle = "Forward studio dialogue, podcast leveling & effortless voice clarity",
        eqGainsDb = floatArrayOf(-1.2f, -0.6f, 0.4f, 1.4f, 2.8f, 4.4f, 5.0f, 4.2f, 2.8f, 1.8f),
        postAirSheenDb = floatArrayOf(-0.3f, -0.1f, 0.0f, 0.3f, 0.6f, 1.1f, 1.5f, 1.3f, 0.9f, 0.7f),
        mbcBands = listOf(
            MbcBandTuning(220f, 13f, 118f, 2.2f, -22f, 8f, 0.4f, 1.8f),
            MbcBandTuning(3800f, 5.5f, 62f, 2.5f, -26f, 8f, 2.4f, 5.2f),
            MbcBandTuning(20000f, 4.8f, 58f, 2.0f, -25f, 7f, 1.5f, 3.8f)
        ),
        defaultVirtualizerStrength = 520,
        defaultBassBoostStrength = 260,
        defaultVolumeLevelerStrength = 740,
        defaultDialogueClarityStrength = 880,
        inputGainDb = 1.6f,
        maxLimiterRiseDb = 4.4f
    );

    companion object {
        fun fromNameOrDefault(raw: String?): ArmacoPreset {
            if (raw.isNullOrBlank()) return SONG_LOVER
            val clean = raw.trim()
            return entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
                ?: when (clean.lowercase()) {
                    "song_lover", "songlover", "audiophile", "music_lover" -> SONG_LOVER
                    else -> CINEMA_3D
                }
        }
    }
}

/**
 * Detected physical audio output route with automatic acoustic compensation curves.
 */
enum class AudioOutputDevice(
    val displayName: String,
    val routePrefKey: String,
    val eqOffsetDb: FloatArray,
    val virtualizerScale: Float,
    val bassScale: Float,
    val loudnessScale: Float
) {
    PHONE_SPEAKER(
        displayName = "Phone Speakers",
        routePrefKey = "route_SPEAKER",
        // Trim ultra-sub 31Hz excursion while boosting 125-250Hz virtual bass & crisp 2-8kHz presence
        eqOffsetDb = floatArrayOf(-1.8f, -0.5f, 1.6f, 1.1f, 0.5f, 0.9f, 1.4f, 1.6f, 1.2f, 0.9f),
        virtualizerScale = 0.85f,
        bassScale = 0.72f,
        loudnessScale = 0.88f
    ),
    WIRED_HEADPHONES(
        displayName = "Wired Headphones",
        routePrefKey = "route_WIRED",
        eqOffsetDb = floatArrayOf(1.0f, 0.8f, 0.3f, 0.0f, 0.0f, 0.2f, 0.4f, 0.6f, 0.9f, 1.1f),
        virtualizerScale = 1.0f,
        bassScale = 1.0f,
        loudnessScale = 1.0f
    ),
    BLUETOOTH(
        displayName = "Bluetooth Audio",
        routePrefKey = "route_BLUETOOTH",
        // Restore SBC/AAC upper-treble air & keep wireless bass tight and punchy
        eqOffsetDb = floatArrayOf(0.8f, 0.6f, 0.0f, 0.0f, 0.2f, 0.4f, 0.8f, 1.2f, 1.7f, 1.9f),
        virtualizerScale = 1.0f,
        bassScale = 0.94f,
        loudnessScale = 1.0f
    ),
    USB_OR_EXTERNAL(
        displayName = "USB / External Audio",
        routePrefKey = "route_USB_DAC",
        eqOffsetDb = floatArrayOf(0.3f, 0.2f, 0.0f, 0.0f, 0.0f, 0.1f, 0.3f, 0.4f, 0.5f, 0.7f),
        virtualizerScale = 0.86f,
        bassScale = 0.92f,
        loudnessScale = 0.94f
    )
}

/**
 * Soundcheck modes available in [ArmacoSoundTestPlayer].
 */
enum class SoundTestMode(val displayName: String, val subtitle: String) {
    SONG_LOVER_HIFI("Song Lover Hi-Fi", "Rich acoustic master + sub-bass + air shimmer"),
    SURROUND_3D("3D Surround Sweep", "360° orbital L/R soundstage & spatial depth"),
    DIALOGUE_VOCAL("Dialogue Focus", "Warm vocal formant clarity & center presence")
}

/**
 * Live acoustic energy snapshot emitted while soundcheck or analyzer is active.
 */
data class SurroundVisualizerTelemetry(
    val bassEnergy: Float = 0f,
    val vocalCenterEnergy: Float = 0f,
    val leftStageEnergy: Float = 0f,
    val rightStageEnergy: Float = 0f,
    val airShimmerEnergy: Float = 0f,
    val panPosition: Float = 0f,
    val isLiveAudioSignal: Boolean = false
)

/**
 * User-configurable settings persisted by [SystemArmacoEngine].
 */
data class SystemArmacoConfig(
    val preset: ArmacoPreset = ArmacoPreset.SONG_LOVER,
    val signatureProfile: ArmacoSignatureProfile = ArmacoSignatureProfile.NONE,
    val surroundVirtualizerEnabled: Boolean = true,
    val virtualizerStrength: Int = ArmacoPreset.SONG_LOVER.defaultVirtualizerStrength,
    val bassBoostStrength: Int = ArmacoPreset.SONG_LOVER.defaultBassBoostStrength,
    val volumeLevelerEnabled: Boolean = true,
    val volumeLevelerStrength: Int = ArmacoPreset.SONG_LOVER.defaultVolumeLevelerStrength,
    val dialogueEnhancerEnabled: Boolean = true,
    val dialogueClarityStrength: Int = ArmacoPreset.SONG_LOVER.defaultDialogueClarityStrength,
    val cleanQualityBoostDb: Float = PERFECT_SOUND_BOOST_DB,
    val hiResClarityEnhancerEnabled: Boolean = true,
    val compatibilityModeSession0: Boolean = true,
    val sessionRoutingMode: SessionRoutingMode = SessionRoutingMode.AUTO,
    val autoDeviceTuning: Boolean = true,
    val autoPreampHeadroom: Boolean = true,
    val customEqOffsetsDb: List<Float> = List(ArmacoFrequencyBands.FREQUENCIES_HZ.size) { 0f }
) {
    /** True if the user has applied any non-zero trim on the 10-band custom graphic EQ. */
    val hasCustomEqTrim: Boolean
        get() = customEqOffsetsDb.any { abs(it) >= 0.05f }

    /** Normalized Clean Quality Boost factor in `0f..1f`. */
    val cleanBoostNorm: Float
        get() = (cleanQualityBoostDb.coerceIn(0f, MAX_CLEAN_BOOST_DB) / MAX_CLEAN_BOOST_DB)

    /** Effective Volume Leveler strength honoring [volumeLevelerEnabled]. */
    val effectiveVolumeLevelerStrength: Int
        get() = if (volumeLevelerEnabled) volumeLevelerStrength.coerceIn(0, 1000) else 0

    /** Effective Dialogue Clarity strength honoring [dialogueEnhancerEnabled] (450 = neutral). */
    val effectiveDialogueStrength: Int
        get() = if (dialogueEnhancerEnabled) dialogueClarityStrength.coerceIn(0, 1000) else 450

    /**
     * Computes the effective 10-band Pre-EQ curve (dB) combining preset (or selected flagship
     * [ArmacoSignatureProfile]), output device profile, bass trim, Dialogue Enhancer,
     * Hi-Res Clarity polish, and user custom EQ offsets, bounded to [-12 dB, +12 dB].
     */
    fun computeEffectiveEqDb(outputDevice: AudioOutputDevice): FloatArray {
        val base = if (signatureProfile != ArmacoSignatureProfile.NONE) {
            signatureProfile.eqCurveDb
        } else {
            preset.eqGainsDb
        }
        val deviceOffset = if (autoDeviceTuning) outputDevice.eqOffsetDb else FloatArray(10)
        val defaultBass = if (signatureProfile != ArmacoSignatureProfile.NONE && signatureProfile.bassHint >= 0) {
            signatureProfile.bassHint
        } else {
            preset.defaultBassBoostStrength
        }
        val bassDeltaNorm = ((bassBoostStrength - defaultBass) / 1000f).coerceIn(-0.85f, 0.85f)
        val bassScale = if (autoDeviceTuning) outputDevice.bassScale else 1.0f
        val dialogueDelta = if (dialogueEnhancerEnabled) {
            ((dialogueClarityStrength - 450) / 550f).coerceIn(-0.85f, 1.0f)
        } else {
            0f
        }
        val clarityFactor = if (hiResClarityEnhancerEnabled) {
            0.35f + 0.65f * cleanBoostNorm
        } else {
            0f
        }

        return FloatArray(ArmacoFrequencyBands.FREQUENCIES_HZ.size) { index ->
            val sliderBassTrim = when (index) {
                0 -> bassDeltaNorm * 4.5f * bassScale
                1 -> bassDeltaNorm * 3.8f * bassScale
                2 -> bassDeltaNorm * 2.0f * bassScale
                else -> 0f
            }
            val dialogueTrim = when (index) {
                3 -> if (dialogueDelta > 0f) -dialogueDelta * 0.45f else 0f
                4 -> dialogueDelta * 0.9f
                5 -> dialogueDelta * 2.2f
                6 -> dialogueDelta * 3.2f
                7 -> dialogueDelta * 2.2f
                else -> 0f
            }
            val clarityPolish = when (index) {
                3 -> -0.55f * clarityFactor
                4 -> -0.35f * clarityFactor
                7 -> 0.55f * clarityFactor
                8 -> 0.95f * clarityFactor
                9 -> 1.25f * clarityFactor
                else -> 0f
            }
            val userTrim = customEqOffsetsDb.getOrElse(index) { 0f }.coerceIn(-6f, 6f)
            (base[index] + deviceOffset[index] + sliderBassTrim + dialogueTrim + clarityPolish + userTrim)
                .coerceIn(-12f, 12f)
        }
    }

    /**
     * Wavelet-style automatic input preamp compensation (negative dB) based on peak positive EQ
     * boost so the Pre-EQ / MBC stages never clip internally before reaching the brickwall limiter.
     */
    fun computeAutoPreampTrimDb(outputDevice: AudioOutputDevice): Float {
        if (!autoPreampHeadroom) return 0f
        val eq = computeEffectiveEqDb(outputDevice)
        var maxPositive = 0f
        for (gain in eq) {
            if (gain > maxPositive) maxPositive = gain
        }
        // Compensate ~65% of the peak EQ boost (gentle headroom protection while keeping punch)
        return (-maxPositive * 0.65f).coerceIn(-8.5f, 0f)
    }

    /**
     * Computes per-channel 10-band Post-EQ (dB) delivering refined air sheen plus gentle,
     * fatigue-free L/R stereo width (automatically disabled if Android 12L+ native Spatializer is ON).
     */
    fun computePostEqDbForChannel(
        channelIndex: Int,
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean = false
    ): FloatArray {
        val virtNorm = if (nativeSpatializerActive) {
            0f
        } else {
            (computeEffectiveVirtualizer(outputDevice) / 1000f).coerceIn(0f, 1f)
        }
        val levelNorm = (effectiveVolumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        // Refined +/-0.85 dB max complementary width (1.7 dB delta vs old harsh 6.3 dB comb filter)
        val spatialSpreadDb = virtNorm * 0.85f
        val channelSign = if (channelIndex % 2 == 0) 1f else -1f
        val sheenScale = 0.45f + 0.40f * levelNorm + (if (hiResClarityEnhancerEnabled) 0.25f * cleanBoostNorm else 0f)

        return FloatArray(ArmacoFrequencyBands.FREQUENCIES_HZ.size) { i ->
            val sheen = preset.postAirSheenDb[i] * sheenScale
            val spatial = ArmacoFrequencyBands.SPATIAL_LR_WEIGHTS[i] * spatialSpreadDb * channelSign
            (sheen + spatial).coerceIn(-4.5f, 4.5f)
        }
    }

    /**
     * Computes clean brickwall-protected loudness rise (dB) applied STRICTLY INSIDE
     * the DynamicsProcessing Limiter (`threshold = -0.4 - riseDb`, `postGain = +riseDb`),
     * guaranteeing the final peak ceiling stays at -0.4 dBFS with zero clipping!
     */
    fun computeEffectiveLimiterRiseDb(outputDevice: AudioOutputDevice): Float {
        val levelNorm = (effectiveVolumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        val deviceScale = if (autoDeviceTuning) outputDevice.loudnessScale else 1.0f
        val levelerRise = levelNorm * preset.maxLimiterRiseDb * deviceScale
        val boostLimiterPart = cleanQualityBoostDb.coerceIn(0f, MAX_CLEAN_BOOST_DB) * 0.82f * deviceScale
        return (levelerRise + boostLimiterPart).coerceIn(0f, MAX_LIMITER_RISE_DB)
    }

    /**
     * Parallel hardware [android.media.audiofx.LoudnessEnhancer] target gain in millibels.
     *
     * CRITICAL ZERO-CLIP FIX: When [DynamicsProcessing] is active, this returns **0** so NO
     * un-limited gain runs after/outside the -0.4 dBFS brickwall limiter. Only engaged on
     * legacy API < 28 devices or OEMs where DynamicsProcessing is unavailable.
     */
    fun computeLoudnessEnhancerGainMb(outputDevice: AudioOutputDevice, withDynamicsProcessing: Boolean): Int {
        if (withDynamicsProcessing) return 0
        val levelNorm = (effectiveVolumeLevelerStrength / 1000f).coerceIn(0f, 1f)
        val boostDb = cleanQualityBoostDb.coerceIn(0f, MAX_CLEAN_BOOST_DB)
        if (levelNorm <= 0.02f && boostDb <= 0.05f) return 0
        val deviceScale = if (autoDeviceTuning) outputDevice.loudnessScale else 1.0f
        val baseMb = levelNorm * 520f
        val boostMb = boostDb * 72f
        return ((baseMb + boostMb) * deviceScale).toInt().coerceIn(0, 880)
    }

    /** Total combined zero-clip loudness & headroom lift in dB (strictly limiter-protected on DP). */
    fun computeTotalCleanLiftDb(outputDevice: AudioOutputDevice, withDynamicsProcessing: Boolean = true): Float {
        return computeEffectiveLimiterRiseDb(outputDevice) +
            (computeLoudnessEnhancerGainMb(outputDevice, withDynamicsProcessing) / 100f)
    }

    fun computeEffectiveVirtualizer(outputDevice: AudioOutputDevice): Short {
        if (!surroundVirtualizerEnabled) return 0
        val scale = if (autoDeviceTuning) outputDevice.virtualizerScale else 1.0f
        return (virtualizerStrength * scale).toInt().coerceIn(0, 1000).toShort()
    }

    fun computeEffectiveBassBoost(outputDevice: AudioOutputDevice): Short {
        val scale = if (autoDeviceTuning) outputDevice.bassScale else 1.0f
        // Cap parallel BassBoost strength gently so it complements Pre-EQ without mud/clipping
        val headroomTrim = 0.68f - (cleanBoostNorm * 0.12f)
        return (bassBoostStrength * scale * headroomTrim).toInt().coerceIn(0, 720).toShort()
    }

    companion object {
        const val MAX_CLEAN_BOOST_DB = 7.5f
        const val PERFECT_SOUND_BOOST_DB = 2.2f
        const val MAX_LIMITER_RISE_DB = 8.8f
    }
}

/**
 * Observable runtime telemetry published by [SystemArmacoEngine.state].
 */
data class SystemArmacoState(
    val isServiceRunning: Boolean = false,
    val isEnabled: Boolean = false,
    val isPausedForCall: Boolean = false,
    val isCompareBypassActive: Boolean = false,
    val config: SystemArmacoConfig = SystemArmacoConfig(),
    val activeOutputDevice: AudioOutputDevice = AudioOutputDevice.PHONE_SPEAKER,
    val activeOutputDeviceName: String = AudioOutputDevice.PHONE_SPEAKER.displayName,
    val activeSessionCount: Int = 0,
    val activePackages: List<String> = emptyList(),
    val session0Attached: Boolean = false,
    val hasDumpPermission: Boolean = false,
    val usingDynamicsProcessing: Boolean = false,
    val isAudioEffectVerifiedActive: Boolean = false,
    val hasControlLoss: Boolean = false,
    val nativeSpatializerActive: Boolean = false,
    val activeEngineSummary: String = "Standby",
    val activePipelineLabel: String = "Standby",
    val autoRoutePresetApplied: String? = null,
    val lastError: String? = null
)
