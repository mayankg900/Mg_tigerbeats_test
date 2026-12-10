package com.tigerbeats.systemdolby

/**
 * 10-band graphic EQ center/cutoff frequencies (Hz) spanning 31Hz sub-bass to 16kHz air.
 */
object DolbyFrequencyBands {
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

    val LABELS: List<String> = listOf(
        "31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
    )

    /** 3-Band Multi-Band Compressor (MBC) upper crossover boundaries in Hz. */
    val MBC_CUTOFFS_HZ: FloatArray = floatArrayOf(
        220f,    // Band 0: Sub-bass & bass punch
        3600f,   // Band 1: Vocals, dialogue & instruments
        20000f   // Band 2: Presence, sparkle & spatial air
    )
}

/**
 * Per-band multi-band compressor tuning parameters.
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
 * Curated whole-device Dolby-style acoustic presets.
 */
enum class DolbyPreset(
    val displayName: String,
    val subtitle: String,
    val eqGainsDb: FloatArray,
    val mbcBands: List<MbcBandTuning>,
    val defaultVirtualizerStrength: Int,
    val defaultBassBoostStrength: Int,
    val inputGainDb: Float
) {
    CINEMA_3D(
        displayName = "Cinema 3D",
        subtitle = "Theatrical surround, deep sub-bass & clear dialogue",
        eqGainsDb = floatArrayOf(4.2f, 3.6f, 2.2f, 0.5f, -0.4f, 1.4f, 2.8f, 3.1f, 2.4f, 2.0f),
        mbcBands = listOf(
            MbcBandTuning(220f, 14f, 120f, 2.6f, -18f, 6f, 1.5f, 1.8f),
            MbcBandTuning(3600f, 8f, 80f, 2.2f, -20f, 5f, 1.0f, 1.4f),
            MbcBandTuning(20000f, 5f, 65f, 2.0f, -22f, 4f, 0.5f, 1.2f)
        ),
        defaultVirtualizerStrength = 820,
        defaultBassBoostStrength = 580,
        inputGainDb = 1.2f
    ),
    MUSIC_STUDIO(
        displayName = "Music Studio",
        subtitle = "Balanced mastering clarity, tight bass & airy highs",
        eqGainsDb = floatArrayOf(2.4f, 2.0f, 1.2f, 0.2f, 0.0f, 0.4f, 1.2f, 1.8f, 2.2f, 2.6f),
        mbcBands = listOf(
            MbcBandTuning(220f, 12f, 100f, 2.0f, -16f, 6f, 0.8f, 1.0f),
            MbcBandTuning(3600f, 10f, 85f, 1.8f, -18f, 6f, 0.4f, 0.8f),
            MbcBandTuning(20000f, 6f, 60f, 1.7f, -20f, 5f, 0.4f, 0.9f)
        ),
        defaultVirtualizerStrength = 560,
        defaultBassBoostStrength = 420,
        inputGainDb = 0.8f
    ),
    BASS_BEAST(
        displayName = "Bass Beast",
        subtitle = "Heavy sub-bass authority with zero-clip brickwall safety",
        eqGainsDb = floatArrayOf(6.8f, 6.0f, 4.0f, 1.2f, -0.8f, 0.2f, 1.4f, 2.0f, 2.6f, 2.2f),
        mbcBands = listOf(
            MbcBandTuning(220f, 10f, 115f, 3.2f, -19f, 7f, 2.4f, 2.2f),
            MbcBandTuning(3600f, 9f, 85f, 2.1f, -18f, 5f, 0.3f, 0.7f),
            MbcBandTuning(20000f, 5f, 60f, 2.0f, -20f, 4f, 0.6f, 1.0f)
        ),
        defaultVirtualizerStrength = 640,
        defaultBassBoostStrength = 860,
        inputGainDb = 1.0f
    ),
    GAMING_3D(
        displayName = "Gaming 3D",
        subtitle = "Pinpoint footsteps, crisp spatial cues & taut impact",
        eqGainsDb = floatArrayOf(2.8f, 2.4f, 1.0f, -0.6f, 0.4f, 1.6f, 3.4f, 4.2f, 3.6f, 2.4f),
        mbcBands = listOf(
            MbcBandTuning(220f, 8f, 90f, 2.8f, -17f, 5f, 1.0f, 1.2f),
            MbcBandTuning(3600f, 5f, 60f, 2.6f, -22f, 5f, 1.5f, 1.8f),
            MbcBandTuning(20000f, 4f, 50f, 2.4f, -23f, 4f, 1.2f, 1.5f)
        ),
        defaultVirtualizerStrength = 920,
        defaultBassBoostStrength = 480,
        inputGainDb = 1.4f
    ),
    VOCAL_CLEAR(
        displayName = "Vocal Clear",
        subtitle = "Crystal-clear speech, podcasts & intimate vocal focus",
        eqGainsDb = floatArrayOf(-2.2f, -1.4f, -0.5f, 0.8f, 2.2f, 3.6f, 4.2f, 3.4f, 1.6f, 0.6f),
        mbcBands = listOf(
            MbcBandTuning(220f, 15f, 120f, 2.4f, -20f, 6f, -1.0f, -0.5f),
            MbcBandTuning(3600f, 6f, 70f, 2.8f, -24f, 6f, 2.0f, 2.2f),
            MbcBandTuning(20000f, 5f, 60f, 2.0f, -22f, 4f, 0.4f, 0.8f)
        ),
        defaultVirtualizerStrength = 340,
        defaultBassBoostStrength = 180,
        inputGainDb = 1.2f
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
 */
enum class AudioOutputDevice(
    val displayName: String,
    val eqOffsetDb: FloatArray,
    val virtualizerScale: Float,
    val bassScale: Float
) {
    PHONE_SPEAKER(
        displayName = "Phone Speakers",
        // Protect micro-drivers from 31-62Hz excursion distortion while enhancing vocal/mid presence
        eqOffsetDb = floatArrayOf(-3.2f, -1.8f, 0.4f, 1.0f, 0.8f, 1.2f, 1.6f, 1.4f, 0.6f, 0.2f),
        virtualizerScale = 0.72f,
        bassScale = 0.58f
    ),
    WIRED_HEADPHONES(
        displayName = "Wired Headphones",
        // Full sub-bass extension & natural open spatial soundstage
        eqOffsetDb = floatArrayOf(0.8f, 0.6f, 0.2f, 0.0f, 0.0f, 0.0f, 0.2f, 0.4f, 0.6f, 0.8f),
        virtualizerScale = 1.0f,
        bassScale = 1.0f
    ),
    BLUETOOTH(
        displayName = "Bluetooth Audio",
        // Compensate for SBC/AAC high-frequency roll-off and tighten Bluetooth bass boom
        eqOffsetDb = floatArrayOf(0.5f, 0.4f, -0.2f, 0.0f, 0.2f, 0.4f, 0.6f, 1.0f, 1.5f, 1.8f),
        virtualizerScale = 0.96f,
        bassScale = 0.92f
    ),
    USB_OR_EXTERNAL(
        displayName = "USB / External Audio",
        // Minimal coloration for external DACs, car head units, and HDMI receivers
        eqOffsetDb = floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.2f, 0.3f),
        virtualizerScale = 0.85f,
        bassScale = 0.90f
    )
}

/**
 * User-configurable settings persisted by [SystemDolbyEngine].
 */
data class SystemDolbyConfig(
    val preset: DolbyPreset = DolbyPreset.CINEMA_3D,
    val virtualizerStrength: Int = DolbyPreset.CINEMA_3D.defaultVirtualizerStrength,
    val bassBoostStrength: Int = DolbyPreset.CINEMA_3D.defaultBassBoostStrength,
    val compatibilityModeSession0: Boolean = false,
    val autoDeviceTuning: Boolean = true
) {
    /**
     * Computes the effective 10-band EQ curve (dB) combining preset, output device profile,
     * and the user's sub-bass slider adjustment, safely bounded to [-12 dB, +12 dB].
     */
    fun computeEffectiveEqDb(outputDevice: AudioOutputDevice): FloatArray {
        val base = preset.eqGainsDb
        val deviceOffset = if (autoDeviceTuning) outputDevice.eqOffsetDb else FloatArray(10)
        val bassDeltaNorm = ((bassBoostStrength - preset.defaultBassBoostStrength) / 1000f)
            .coerceIn(-0.8f, 0.8f)
        val bassScale = if (autoDeviceTuning) outputDevice.bassScale else 1.0f

        return FloatArray(DolbyFrequencyBands.FREQUENCIES_HZ.size) { index ->
            val sliderBassTrim = when (index) {
                0 -> bassDeltaNorm * 4.5f * bassScale
                1 -> bassDeltaNorm * 3.6f * bassScale
                2 -> bassDeltaNorm * 1.8f * bassScale
                else -> 0f
            }
            (base[index] + deviceOffset[index] + sliderBassTrim).coerceIn(-12f, 12f)
        }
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
    val config: SystemDolbyConfig = SystemDolbyConfig(),
    val activeOutputDevice: AudioOutputDevice = AudioOutputDevice.PHONE_SPEAKER,
    val activeOutputDeviceName: String = AudioOutputDevice.PHONE_SPEAKER.displayName,
    val activeSessionCount: Int = 0,
    val activePackages: List<String> = emptyList(),
    val session0Attached: Boolean = false,
    val hasDumpPermission: Boolean = false,
    val usingDynamicsProcessing: Boolean = false,
    val lastError: String? = null
)
