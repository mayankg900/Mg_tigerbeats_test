package com.tigerbeats.armaco

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

data class VoiceBoosterState(
    val boostPercent: Int = 0,
    val bypassedByDjMode: Boolean = false,
    val isolationStrength: Float = 0.72f
) {
    val isActive: Boolean get() = !bypassedByDjMode && boostPercent > 0
}

/**
 * MGarmac-o Voice Booster (NON-DJ Modes Only).
 *
 * Isolates centered vocals/dialogue using real-time zero-allocation DSP BEFORE boosting:
 * 1. Mid/Side decomposition separates center voice (`M = 0.5*(L+R)`) from wide ambient bed.
 * 2. Band-limited vocal path (165 Hz HPF + 4.2 kHz LPF + 1.8 kHz presence peak) removes
 *    rumble, boom, hiss, and harsh sibilance before applying gain.
 * 3. Adaptive soft noise-gate suppresses quiet background hiss/echo between phrases.
 * 4. Soft-knee ceiling prevents scattering or clipping even at 100% boost.
 *
 * Note on hardware realism: Uses on-device mid-side & biquad vocal isolation (zero-bloat,
 * real-time <1ms latency) rather than bundling a 100MB+ offline Demucs/BS-Roformer ML model.
 * Automatically switches OFF whenever DJ Mode is active so DJ output stays raw & uncolored.
 */
object VoiceBooster {
    private const val PREFS_NAME = "mgarmac_voice_booster_prefs"
    private const val KEY_BOOST_PERCENT = "voice_boost_percent"

    private val _state = MutableStateFlow(VoiceBoosterState())
    val state: StateFlow<VoiceBoosterState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): VoiceBoosterState {
        if (!loaded) {
            val pct = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_BOOST_PERCENT, 0)
                .coerceIn(0, 100)
            _state.value = _state.value.copy(boostPercent = pct)
            loaded = true
        }
        return _state.value
    }

    fun setBoostPercent(percent: Int, context: Context? = null) {
        val clamped = percent.coerceIn(0, 100)
        _state.value = _state.value.copy(boostPercent = clamped)
        context?.applicationContext
            ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putInt(KEY_BOOST_PERCENT, clamped)
            ?.apply()
    }

    fun forceBypassForDjMode(djActive: Boolean) {
        _state.value = _state.value.copy(bypassedByDjMode = djActive)
    }
}

/**
 * Allocation-free stereo float DSP instance for VoiceBooster.
 * Safe to invoke inside real-time AudioTrack / PCM render threads.
 */
class VoiceBoosterDsp(private var sampleRateHz: Float = 48_000f) {

    private var hpB0 = 1f; private var hpB1 = 0f; private var hpB2 = 0f; private var hpA1 = 0f; private var hpA2 = 0f
    private var lpB0 = 1f; private var lpB1 = 0f; private var lpB2 = 0f; private var lpA1 = 0f; private var lpA2 = 0f
    private var pkB0 = 1f; private var pkB1 = 0f; private var pkB2 = 0f; private var pkA1 = 0f; private var pkA2 = 0f

    private var hpX1 = 0f; private var hpX2 = 0f; private var hpY1 = 0f; private var hpY2 = 0f
    private var lpX1 = 0f; private var lpX2 = 0f; private var lpY1 = 0f; private var lpY2 = 0f
    private var pkX1 = 0f; private var pkX2 = 0f; private var pkY1 = 0f; private var pkY2 = 0f

    private var noiseEnv = 0f
    private var configuredRate = 0f
    private var configuredPct = -1

    fun reset() {
        hpX1 = 0f; hpX2 = 0f; hpY1 = 0f; hpY2 = 0f
        lpX1 = 0f; lpX2 = 0f; lpY1 = 0f; lpY2 = 0f
        pkX1 = 0f; pkX2 = 0f; pkY1 = 0f; pkY2 = 0f
        noiseEnv = 0f
    }

    fun processStereoInPlace(interleaved: FloatArray, frameCount: Int, boostPercent: Int, bypassed: Boolean) {
        if (bypassed || boostPercent <= 0) return
        val sr = sampleRateHz.coerceIn(8_000f, 192_000f)
        if (configuredRate != sr || configuredPct != boostPercent) {
            configureFilters(sr, boostPercent)
            configuredRate = sr
            configuredPct = boostPercent
        }

        val norm = boostPercent / 100f
        // Smooth linear boost solely for isolated center vocal stem (up to +9 dB equivalent)
        val vocalGain = norm * 1.85f
        // Gentle background bed ducking when boost is pushed high so voice steps forward cleanly
        val bedScale = 1f - (norm * 0.22f)
        val gateThreshold = 0.008f + (norm * 0.006f)

        var i = 0
        val total = frameCount * 2
        while (i < total) {
            val l = interleaved[i]
            val r = interleaved[i + 1]

            // 1. Mid/Side split: isolate centered voice candidate
            val mid = 0.5f * (l + r)
            val side = 0.5f * (l - r)

            // 2. Band-limit Mid stem (165 Hz HPF -> 4.2 kHz LPF -> 1.8 kHz presence peak)
            val hp = hpB0 * mid + hpB1 * hpX1 + hpB2 * hpX2 - hpA1 * hpY1 - hpA2 * hpY2
            hpX2 = hpX1; hpX1 = mid; hpY2 = hpY1; hpY1 = hp

            val lp = lpB0 * hp + lpB1 * lpX1 + lpB2 * lpX2 - lpA1 * lpY1 - lpA2 * lpY2
            lpX2 = lpX1; lpX1 = hp; lpY2 = lpY1; lpY1 = lp

            val voice = pkB0 * lp + pkB1 * pkX1 + pkB2 * pkX2 - pkA1 * pkY1 - pkA2 * pkY2
            pkX2 = pkX1; pkX1 = lp; pkY2 = pkY1; pkY1 = voice

            // 3. Envelope follower + soft noise-gate so hiss/echo between words is never amplified
            val absV = abs(voice)
            val coeff = if (absV > noiseEnv) 0.08f else 0.004f
            noiseEnv += coeff * (absV - noiseEnv)
            val gateOpen = ((noiseEnv - gateThreshold) / (gateThreshold * 2.5f)).coerceIn(0f, 1f)

            val isolatedLift = voice * vocalGain * gateOpen

            // 4. Recombine cleanly & soft-limit to avoid scattering/crackling
            val outL = tanh((l * bedScale + isolatedLift + side * 0.05f).toDouble()).toFloat()
            val outR = tanh((r * bedScale + isolatedLift - side * 0.05f).toDouble()).toFloat()
            interleaved[i] = outL
            interleaved[i + 1] = outR
            i += 2
        }
    }

    fun setSampleRate(sr: Float) {
        if (sr != sampleRateHz) {
            sampleRateHz = sr.coerceIn(8_000f, 192_000f)
            configuredRate = 0f
            reset()
        }
    }

    private fun configureFilters(sr: Float, boostPercent: Int) {
        // High-pass 165 Hz (Q=0.707) — removes bass rumble from vocal isolation branch
        val wHp = 2.0 * PI * 165.0 / sr
        val cosHp = cos(wHp)
        val alphaHp = sin(wHp) / (2.0 * 0.7071)
        val a0Hp = 1.0 + alphaHp
        hpB0 = (((1.0 + cosHp) * 0.5) / a0Hp).toFloat()
        hpB1 = (-(1.0 + cosHp) / a0Hp).toFloat()
        hpB2 = hpB0
        hpA1 = ((-2.0 * cosHp) / a0Hp).toFloat()
        hpA2 = ((1.0 - alphaHp) / a0Hp).toFloat()

        // Low-pass 4200 Hz (Q=0.707) — removes air hiss & cymbal bleed from vocal branch
        val wLp = 2.0 * PI * 4200.0 / sr
        val cosLp = cos(wLp)
        val alphaLp = sin(wLp) / (2.0 * 0.7071)
        val a0Lp = 1.0 + alphaLp
        lpB0 = (((1.0 - cosLp) * 0.5) / a0Lp).toFloat()
        lpB1 = ((1.0 - cosLp) / a0Lp).toFloat()
        lpB2 = lpB0
        lpA1 = ((-2.0 * cosLp) / a0Lp).toFloat()
        lpA2 = ((1.0 - alphaLp) / a0Lp).toFloat()

        // Peaking presence filter 1850 Hz (Q=1.2) — clarity & studio-mic proximity
        val gainDb = (boostPercent / 100f) * 5.0
        val a = 10.0.pow(gainDb / 40.0)
        val wPk = 2.0 * PI * 1850.0 / sr
        val cosPk = cos(wPk)
        val alphaPk = sin(wPk) / (2.0 * 1.2)
        val a0Pk = 1.0 + alphaPk / a
        pkB0 = ((1.0 + alphaPk * a) / a0Pk).toFloat()
        pkB1 = ((-2.0 * cosPk) / a0Pk).toFloat()
        pkB2 = ((1.0 - alphaPk * a) / a0Pk).toFloat()
        pkA1 = ((-2.0 * cosPk) / a0Pk).toFloat()
        pkA2 = ((1.0 - alphaPk / a) / a0Pk).toFloat()
    }
}
