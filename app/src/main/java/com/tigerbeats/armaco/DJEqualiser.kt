package com.tigerbeats.armaco

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 4-Band Pioneer DJM-style EQ bands (32-bit Float RBJ Biquad DSP, up to 192 kHz).
 */
enum class DjEqBand(
    val shortLabel: String,
    val rangeLabel: String,
    val centerFreqHz: Double,
    val q: Double
) {
    LOW("LOW", "20Hz–250Hz", 140.0, 0.707),
    MID_LOW("MID-LO", "250Hz–2kHz", 720.0, 1.0),
    MID_HIGH("MID-HI", "2kHz–8kHz", 4000.0, 1.0),
    HIGH("HIGH", "8kHz–20kHz", 10_000.0, 0.707);

    companion object {
        const val MIN_DB = -26f
        const val MAX_DB = 12f
        const val KILL_GAIN_DB = -96f
    }
}

data class DjBandState(
    val gainDb: Float = 0f,
    val killed: Boolean = false
) {
    val effectiveDb: Float get() = if (killed) DjEqBand.KILL_GAIN_DB else gainDb
}

data class DjDeckEqState(
    val low: DjBandState = DjBandState(),
    val midLow: DjBandState = DjBandState(),
    val midHigh: DjBandState = DjBandState(),
    val high: DjBandState = DjBandState(),
    /** -1.0 = full Low-Pass (20Hz), 0.0 = flat bypass, +1.0 = full High-Pass (20kHz). */
    val colorFilter: Float = 0f,
    val gainDb: Float = 0f,
    val bassBoostPro: Boolean = false
) {
    fun band(band: DjEqBand): DjBandState = when (band) {
        DjEqBand.LOW -> low
        DjEqBand.MID_LOW -> midLow
        DjEqBand.MID_HIGH -> midHigh
        DjEqBand.HIGH -> high
    }

    fun withBand(band: DjEqBand, value: DjBandState): DjDeckEqState = when (band) {
        DjEqBand.LOW -> copy(low = value)
        DjEqBand.MID_LOW -> copy(midLow = value)
        DjEqBand.MID_HIGH -> copy(midHigh = value)
        DjEqBand.HIGH -> copy(high = value)
    }
}

/**
 * Real-time zero-allocation Stereo 32-bit Float Biquad Filter (RBJ Audio EQ Cookbook).
 */
class StereoBiquad {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    private var lx1 = 0.0; private var lx2 = 0.0; private var ly1 = 0.0; private var ly2 = 0.0
    private var rx1 = 0.0; private var rx2 = 0.0; private var ry1 = 0.0; private var ry2 = 0.0

    private var bypass = true

    fun reset() {
        lx1 = 0.0; lx2 = 0.0; ly1 = 0.0; ly2 = 0.0
        rx1 = 0.0; rx2 = 0.0; ry1 = 0.0; ry2 = 0.0
    }

    fun setBypass() {
        bypass = true
        b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
    }

    fun configureLowShelf(sampleRate: Double, freqHz: Double, gainDb: Double, q: Double = 0.7071) {
        val sr = sampleRate.coerceIn(8_000.0, 192_000.0)
        val fc = freqHz.coerceIn(18.0, sr * 0.44)
        if (abs(gainDb) < 0.05) {
            setBypass(); return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW = cos(w0)
        val sinW = sin(w0)
        val alpha = sinW / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha
        b0 = (a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha)) / a0
        b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)) / a0
        b2 = (a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha)) / a0
        a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW)) / a0
        a2 = ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha) / a0
        bypass = false
    }

    fun configureHighShelf(sampleRate: Double, freqHz: Double, gainDb: Double, q: Double = 0.7071) {
        val sr = sampleRate.coerceIn(8_000.0, 192_000.0)
        val fc = freqHz.coerceIn(100.0, sr * 0.44)
        if (abs(gainDb) < 0.05) {
            setBypass(); return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW = cos(w0)
        val sinW = sin(w0)
        val alpha = sinW / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
        b0 = (a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)) / a0
        b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)) / a0
        b2 = (a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)) / a0
        a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW)) / a0
        a2 = ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0
        bypass = false
    }

    fun configurePeaking(sampleRate: Double, freqHz: Double, gainDb: Double, q: Double = 1.0) {
        val sr = sampleRate.coerceIn(8_000.0, 192_000.0)
        val fc = freqHz.coerceIn(30.0, sr * 0.44)
        if (abs(gainDb) < 0.05) {
            setBypass(); return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sr
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        b0 = (1.0 + alpha * a) / a0
        b1 = (-2.0 * cosW) / a0
        b2 = (1.0 - alpha * a) / a0
        a1 = (-2.0 * cosW) / a0
        a2 = (1.0 - alpha / a) / a0
        bypass = false
    }

    fun configureLowPass(sampleRate: Double, freqHz: Double, q: Double = 1.15) {
        val sr = sampleRate.coerceIn(8_000.0, 192_000.0)
        val fc = freqHz.coerceIn(24.0, sr * 0.45)
        val w0 = 2.0 * PI * fc / sr
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 - cosW) * 0.5) / a0
        b1 = (1.0 - cosW) / a0
        b2 = b0
        a1 = (-2.0 * cosW) / a0
        a2 = (1.0 - alpha) / a0
        bypass = false
    }

    fun configureHighPass(sampleRate: Double, freqHz: Double, q: Double = 1.15) {
        val sr = sampleRate.coerceIn(8_000.0, 192_000.0)
        val fc = freqHz.coerceIn(20.0, sr * 0.44)
        val w0 = 2.0 * PI * fc / sr
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + cosW) * 0.5) / a0
        b1 = -(1.0 + cosW) / a0
        b2 = b0
        a1 = (-2.0 * cosW) / a0
        a2 = (1.0 - alpha) / a0
        bypass = false
    }

    fun processLeft(x: Float): Float {
        if (bypass) return x
        val xd = x.toDouble()
        val y = b0 * xd + b1 * lx1 + b2 * lx2 - a1 * ly1 - a2 * ly2
        val safe = if (y.isFinite()) y else 0.0
        lx2 = lx1; lx1 = xd; ly2 = ly1; ly1 = safe
        return safe.toFloat()
    }

    fun processRight(x: Float): Float {
        if (bypass) return x
        val xd = x.toDouble()
        val y = b0 * xd + b1 * rx1 + b2 * rx2 - a1 * ry1 - a2 * ry2
        val safe = if (y.isFinite()) y else 0.0
        rx2 = rx1; rx1 = xd; ry2 = ry1; ry1 = safe
        return safe.toFloat()
    }
}

/**
 * Per-deck 32-bit Float DJ Isolator Equaliser & Filter Chain
 * (LOW 20–250Hz / MID-LOW 250Hz–2kHz / MID-HIGH 2kHz–8kHz / HIGH 8kHz–20kHz + KILL + LPF/HPF).
 *
 * Uses a flat-summing Linkwitz-Riley 2nd-order crossover tree (Q = 0.5, inverted HP sum)
 * with double-precision internal biquads so KILL truly mutes each isolated band cleanly up to 192 kHz.
 * Allocation-free on the audio render thread.
 */
class DJEqualiser(private var sampleRateHz: Double = 48_000.0) {

    // Crossover 1: 250 Hz (LOW vs REST)
    private val x1Lp = StereoBiquad()
    private val x1Hp = StereoBiquad()
    // Crossover 2: 2000 Hz (MID-LOW vs UPPER)
    private val x2Lp = StereoBiquad()
    private val x2Hp = StereoBiquad()
    // Crossover 3: 8000 Hz (MID-HIGH vs HIGH)
    private val x3Lp = StereoBiquad()
    private val x3Hp = StereoBiquad()

    private val colorFilter = StereoBiquad()
    private val bassBoostFilter = StereoBiquad()

    private var lastState: DjDeckEqState? = null
    private var lastSampleRate = 0.0
    private var gainLinear = 1f

    // Smooth per-band isolator multipliers prevent zipper clicks on instant knob moves / KILL taps
    private var curLowGain = 1f
    private var curMidLowGain = 1f
    private var curMidHighGain = 1f
    private var curHighGain = 1f

    private var targetLowGain = 1f
    private var targetMidLowGain = 1f
    private var targetMidHighGain = 1f
    private var targetHighGain = 1f

    fun setSampleRate(sr: Double) {
        val safe = sr.coerceIn(8_000.0, 192_000.0)
        if (safe != sampleRateHz) {
            sampleRateHz = safe
            lastSampleRate = 0.0
            reset()
        }
    }

    fun reset() {
        x1Lp.reset(); x1Hp.reset()
        x2Lp.reset(); x2Hp.reset()
        x3Lp.reset(); x3Hp.reset()
        colorFilter.reset()
        bassBoostFilter.reset()
    }

    fun processStereoInPlace(interleaved: FloatArray, frameCount: Int, state: DjDeckEqState, bypassed: Boolean) {
        if (bypassed) return
        if (state != lastState || sampleRateHz != lastSampleRate) {
            updateCoefficients(state)
            lastState = state
            lastSampleRate = sampleRateHz
        }

        val allKilled = state.low.killed && state.midLow.killed && state.midHigh.killed && state.high.killed
        val smoothCoeff = (48_000.0 / sampleRateHz * 0.05).coerceIn(0.012, 0.08).toFloat()

        var idx = 0
        val total = frameCount * 2
        while (idx < total) {
            val rawL = interleaved[idx] * gainLinear
            val rawR = interleaved[idx + 1] * gainLinear

            curLowGain += (targetLowGain - curLowGain) * smoothCoeff
            curMidLowGain += (targetMidLowGain - curMidLowGain) * smoothCoeff
            curMidHighGain += (targetMidHighGain - curMidHighGain) * smoothCoeff
            curHighGain += (targetHighGain - curHighGain) * smoothCoeff

            if (allKilled && curLowGain < 0.001f && curMidLowGain < 0.001f &&
                curMidHighGain < 0.001f && curHighGain < 0.001f
            ) {
                interleaved[idx] = 0f
                interleaved[idx + 1] = 0f
                idx += 2
                continue
            }

            // Phase-coherent LR2 4-band split (negated HP branch yields flat 0 dB sum at unity gains)
            val lowL = x1Lp.processLeft(rawL)
            val lowR = x1Lp.processRight(rawR)
            val rest1L = -x1Hp.processLeft(rawL)
            val rest1R = -x1Hp.processRight(rawR)

            val midLowL = x2Lp.processLeft(rest1L)
            val midLowR = x2Lp.processRight(rest1R)
            val rest2L = -x2Hp.processLeft(rest1L)
            val rest2R = -x2Hp.processRight(rest1R)

            val midHighL = x3Lp.processLeft(rest2L)
            val midHighR = x3Lp.processRight(rest2R)
            val highL = -x3Hp.processLeft(rest2L)
            val highR = -x3Hp.processRight(rest2R)

            var l = lowL * curLowGain + midLowL * curMidLowGain + midHighL * curMidHighGain + highL * curHighGain
            var r = lowR * curLowGain + midLowR * curMidLowGain + midHighR * curMidHighGain + highR * curHighGain

            // Bass Boost Pro (tight sub-bass chest punch, guarded when LOW is killed)
            if (state.bassBoostPro && !state.low.killed) {
                l = bassBoostFilter.processLeft(l)
                r = bassBoostFilter.processRight(r)
            }

            // DJ Color Filter sweep (LPF <-> Bypass <-> HPF)
            if (abs(state.colorFilter) > 0.03f) {
                l = colorFilter.processLeft(l)
                r = colorFilter.processRight(r)
            }

            interleaved[idx] = if (l.isFinite()) l else 0f
            interleaved[idx + 1] = if (r.isFinite()) r else 0f
            idx += 2
        }
    }

    private fun updateCoefficients(state: DjDeckEqState) {
        val sr = sampleRateHz
        gainLinear = dbToLinear(state.gainDb.coerceIn(-18f, 12f))

        if (lastSampleRate != sr) {
            x1Lp.configureLowPass(sr, 250.0, 0.5)
            x1Hp.configureHighPass(sr, 250.0, 0.5)
            x2Lp.configureLowPass(sr, 2000.0, 0.5)
            x2Hp.configureHighPass(sr, 2000.0, 0.5)
            x3Lp.configureLowPass(sr, 8000.0, 0.5)
            x3Hp.configureHighPass(sr, 8000.0, 0.5)
            // Bass Boost Pro: tight +5.5 dB shelf @ 82 Hz (chest punch without muddy boom)
            bassBoostFilter.configureLowShelf(sr, 82.0, 5.5, 0.82)
        }

        targetLowGain = if (state.low.killed) 0f else dbToLinear(state.low.gainDb.coerceIn(-26f, 12f))
        targetMidLowGain = if (state.midLow.killed) 0f else dbToLinear(state.midLow.gainDb.coerceIn(-26f, 12f))
        targetMidHighGain = if (state.midHigh.killed) 0f else dbToLinear(state.midHigh.gainDb.coerceIn(-26f, 12f))
        targetHighGain = if (state.high.killed) 0f else dbToLinear(state.high.gainDb.coerceIn(-26f, 12f))

        val cf = state.colorFilter.coerceIn(-1f, 1f)
        when {
            cf < -0.03f -> {
                // Exponential sweep: 0 -> 20kHz, -1 -> 70Hz (musical DJ low-pass filter)
                val t = 1.0 + cf.toDouble()
                val freq = 70.0 * (20_000.0 / 70.0).pow(t.coerceIn(0.0, 1.0))
                colorFilter.configureLowPass(sr, freq, q = 1.35)
            }
            cf > 0.03f -> {
                // Exponential sweep: 0 -> 20Hz, +1 -> 6500Hz (musical DJ high-pass filter)
                val t = cf.toDouble()
                val freq = 20.0 * (6_500.0 / 20.0).pow(t.coerceIn(0.0, 1.0))
                colorFilter.configureHighPass(sr, freq, q = 1.35)
            }
            else -> colorFilter.setBypass()
        }
    }

    companion object {
        fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

        /**
         * Equal-Power Crossfader curve: guarantees constant acoustic power across A→B transitions
         * with zero center volume dip (`gainA^2 + gainB^2 == 1.0`).
         */
        fun equalPowerCrossfadeGains(crossfader: Float): Pair<Float, Float> {
            val x = crossfader.coerceIn(0f, 1f).toDouble()
            val angle = x * (PI / 2.0)
            return cos(angle).toFloat() to sin(angle).toFloat()
        }
    }
}

/**
 * Master Brick-Wall Limiter + Auto -2 dB Overload Protection + Adaptive Loudness + Mono/Stereo Sum.
 * Prevents PA/DJ speaker distortion, cracking, or scattering even at 100% master volume.
 */
class DjMasterBusProcessor(private var sampleRateHz: Double = 48_000.0) {

    private val adaptiveBass = StereoBiquad()
    private val adaptiveVoice = StereoBiquad()
    private var limiterGain = 1f
    private var autoTrimDb = 0f
    private var configuredRate = 0.0
    private var configuredLoudnessVolume = -1f

    @Volatile var peakLevel: Float = 0f
        private set
    @Volatile var gainReductionDb: Float = 0f
        private set
    @Volatile var autoProtectTrimDb: Float = 0f
        private set

    fun setSampleRate(sr: Double) {
        val safe = sr.coerceIn(8_000.0, 192_000.0)
        if (safe != sampleRateHz) {
            sampleRateHz = safe
            configuredRate = 0.0
            adaptiveBass.reset()
            adaptiveVoice.reset()
        }
    }

    fun processInPlace(
        interleaved: FloatArray,
        frameCount: Int,
        masterVolume: Float,
        monoSum: Boolean,
        adaptiveLoudness: Boolean,
        bypassProcessing: Boolean
    ) {
        val vol = masterVolume.coerceIn(0f, 1f)
        if (!bypassProcessing && adaptiveLoudness &&
            (configuredRate != sampleRateHz || abs(configuredLoudnessVolume - vol) > 0.04f)
        ) {
            configureAdaptiveLoudness(sampleRateHz, vol)
            configuredRate = sampleRateHz
            configuredLoudnessVolume = vol
        }

        val ceiling = 0.94f // ~ -0.54 dBFS brick-wall ceiling
        val autoTrimLin = DJEqualiser.dbToLinear(autoTrimDb)
        var maxSample = 0f
        var minLimiterGain = 1f
        var overloadFrames = 0

        var i = 0
        val total = frameCount * 2
        while (i < total) {
            var l = interleaved[i] * vol * autoTrimLin
            var r = interleaved[i + 1] * vol * autoTrimLin

            if (!bypassProcessing && adaptiveLoudness && vol < 0.48f) {
                l = adaptiveBass.processLeft(l)
                l = adaptiveVoice.processLeft(l)
                r = adaptiveBass.processRight(r)
                r = adaptiveVoice.processRight(r)
            }

            if (monoSum) {
                val m = 0.5f * (l + r)
                l = m; r = m
            }

            // Peak detection + Brick-wall limiter envelope
            val absMax = max(abs(l), abs(r))
            if (absMax > 0.99f) overloadFrames++

            val targetGain = if (absMax > ceiling) ceiling / absMax else 1f
            val coeff = if (targetGain < limiterGain) 0.35f else 0.0025f
            limiterGain += (targetGain - limiterGain) * coeff
            if (limiterGain < minLimiterGain) minLimiterGain = limiterGain

            l *= limiterGain
            r *= limiterGain

            // Final soft-knee safety guard guarantees output NEVER exceeds ±0.97f (zero hard clipping!)
            l = if (abs(l) > 0.85f) (tanh(l.toDouble() * 1.04) * 0.95).toFloat() else l
            r = if (abs(r) > 0.85f) (tanh(r.toDouble() * 1.04) * 0.95).toFloat() else r

            val p = max(abs(l), abs(r))
            if (p > maxSample) maxSample = p

            interleaved[i] = l
            interleaved[i + 1] = r
            i += 2
        }

        // Auto Gain Protection: if sustained overload is detected, drop auto-trim by -2 dB immediately
        if (overloadFrames > frameCount / 16) {
            autoTrimDb = (autoTrimDb - 2f).coerceAtLeast(-8f)
        } else if (maxSample < 0.72f && autoTrimDb < 0f) {
            autoTrimDb = (autoTrimDb + 0.04f).coerceAtMost(0f)
        }

        peakLevel = maxSample.coerceIn(0f, 1f)
        gainReductionDb = if (minLimiterGain < 0.999f) {
            (-20.0 * log10(minLimiterGain.toDouble())).toFloat().coerceIn(0f, 24f)
        } else 0f
        autoProtectTrimDb = autoTrimDb
    }

    private fun configureAdaptiveLoudness(sr: Double, vol: Float) {
        val factor = ((0.48f - vol) / 0.48f).coerceIn(0f, 1f)
        adaptiveBass.configureLowShelf(sr, 95.0, (factor * 4.5).toDouble(), 0.75)
        adaptiveVoice.configurePeaking(sr, 2200.0, (factor * 2.2).toDouble(), 1.0)
    }
}
