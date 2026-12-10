package com.tigerbeats.systemdolby

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.math.abs

/**
 * Self-contained hardware DSP processor for an Android audio session.
 *
 * On Android 9+ (API 28+), builds a full [DynamicsProcessing] chain:
 *   - 10-Band Pre-EQ (31 Hz .. 16 kHz)
 *   - 3-Band Multi-Band Compressor (MBC) for punchy bass and crisp dialogue
 *   - -0.5 dB Brickwall Limiter to guarantee zero speaker distortion or clipping
 *
 * Alongside [Virtualizer] (3D spatial surround) and [BassBoost] (sub-bass reinforcement).
 * On Android 7-8 (API 24-27), degrades cleanly to [Equalizer] + [LoudnessEnhancer] + [Virtualizer] + [BassBoost].
 *
 * Every hardware AudioEffect call is wrapped in defensive try/catch blocks so OEM quirks
 * never crash the host app or mute the device.
 */
class DolbyDspProcessor(
    val audioSessionId: Int,
    private val priority: Int = 0
) {
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var legacyLoudness: LoudnessEnhancer? = null
    @Suppress("DEPRECATION")
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var bypassed: Boolean = false

    @Volatile
    private var attachedSuccessfully: Boolean = false

    val isUsingDynamicsProcessing: Boolean
        get() = dynamicsProcessing != null

    val isAttached: Boolean
        get() = attachedSuccessfully && !released

    /**
     * Initializes the hardware DSP effects for [audioSessionId] and applies [config] for [outputDevice].
     * Returns true if at least one hardware effect attached cleanly.
     */
    @Synchronized
    fun attach(config: SystemDolbyConfig, outputDevice: AudioOutputDevice, startBypassed: Boolean = false): Boolean {
        if (released) return false
        bypassed = startBypassed

        var anyAttached = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            anyAttached = initDynamicsProcessingApi28(config, outputDevice) || anyAttached
        }

        // Fall back to Equalizer + LoudnessEnhancer if API < 28 or OEM rejected DynamicsProcessing
        if (dynamicsProcessing == null) {
            anyAttached = initLegacyEqChain(config, outputDevice) || anyAttached
        }

        anyAttached = initVirtualizer(config, outputDevice) || anyAttached
        anyAttached = initBassBoost(config, outputDevice) || anyAttached

        attachedSuccessfully = anyAttached
        applyBypassState()
        return anyAttached
    }

    /**
     * Live-updates all EQ bands, MBC compression bands, brickwall limiter, 3D virtualizer,
     * and sub-bass strength without tearing down the audio session.
     */
    @Synchronized
    fun update(config: SystemDolbyConfig, outputDevice: AudioOutputDevice) {
        if (released || !attachedSuccessfully) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dynamicsProcessing != null) {
            applyDynamicsParametersApi28(config, outputDevice)
        } else {
            applyLegacyEqParameters(config, outputDevice)
        }
        applyVirtualizerParameters(config, outputDevice)
        applyBassBoostParameters(config, outputDevice)
        applyBypassState()
    }

    /**
     * Smoothly bypasses or re-engages all hardware DSP stages (used for instant call-safe pausing
     * and quick notification toggle without losing session attachment).
     */
    @Synchronized
    fun setBypassed(shouldBypass: Boolean) {
        if (released) return
        bypassed = shouldBypass
        applyBypassState()
    }

    /**
     * Releases all hardware AudioEffect handles safely.
     */
    @Synchronized
    fun release() {
        if (released) return
        released = true
        attachedSuccessfully = false

        safeRelease {
            dynamicsProcessing?.let { dp ->
                runCatching { dp.enabled = false }
                dp.release()
            }
            dynamicsProcessing = null
        }
        safeRelease {
            legacyEqualizer?.let { eq ->
                runCatching { eq.enabled = false }
                eq.release()
            }
            legacyEqualizer = null
        }
        safeRelease {
            legacyLoudness?.let { le ->
                runCatching { le.enabled = false }
                le.release()
            }
            legacyLoudness = null
        }
        safeRelease {
            virtualizer?.let { virt ->
                runCatching { virt.enabled = false }
                virt.release()
            }
            virtualizer = null
        }
        safeRelease {
            bassBoost?.let { bb ->
                runCatching { bb.enabled = false }
                bb.release()
            }
            bassBoost = null
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun initDynamicsProcessingApi28(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val dpConfig = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                CHANNEL_COUNT,
                true,   // preEqInUse (10-Band EQ)
                DolbyFrequencyBands.FREQUENCIES_HZ.size,
                true,   // mbcInUse (3-Band MBC)
                DolbyFrequencyBands.MBC_CUTOFFS_HZ.size,
                false,  // postEqInUse
                0,
                true    // limiterInUse (-0.5 dB Brickwall Limiter)
            )
                .setPreferredFrameDuration(10.0f)
                .build()

            val dp = DynamicsProcessing(priority, audioSessionId, dpConfig)
            dynamicsProcessing = dp
            applyDynamicsParametersApi28(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "DynamicsProcessing unavailable on session $audioSessionId: ${t.message}")
            runCatching { dynamicsProcessing?.release() }
            dynamicsProcessing = null
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyDynamicsParametersApi28(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val dp = dynamicsProcessing ?: return
        try {
            val preset = config.preset
            val effectiveEqDb = config.computeEffectiveEqDb(outputDevice)

            // Input headroom gain
            val safeInputGain = preset.inputGainDb.coerceIn(-6f, 4f)
            dp.setInputGainAllChannelsTo(safeInputGain)

            // 1) 10-Band Pre-EQ (31 Hz .. 16 kHz)
            val preEq = DynamicsProcessing.Eq(true, true, effectiveEqDb.size)
            for (i in effectiveEqDb.indices) {
                val band = DynamicsProcessing.EqBand(
                    true,
                    DolbyFrequencyBands.FREQUENCIES_HZ[i],
                    effectiveEqDb[i]
                )
                preEq.setBand(i, band)
            }
            dp.setPreEqAllChannelsTo(preEq)

            // 2) 3-Band Multi-Band Compressor (MBC)
            val mbc = DynamicsProcessing.Mbc(true, true, preset.mbcBands.size)
            val bassDeviceScale = if (config.autoDeviceTuning) outputDevice.bassScale else 1.0f
            for (i in preset.mbcBands.indices) {
                val tuning = preset.mbcBands[i]
                val adjustedPostGain = if (i == 0) {
                    (tuning.postGainDb * bassDeviceScale).coerceIn(-4f, 5f)
                } else {
                    tuning.postGainDb.coerceIn(-4f, 5f)
                }
                val band = DynamicsProcessing.MbcBand(
                    true,
                    tuning.cutoffHz,
                    tuning.attackMs,
                    tuning.releaseMs,
                    tuning.ratio,
                    tuning.thresholdDb,
                    tuning.kneeWidthDb,
                    NOISE_GATE_THRESHOLD_DB,
                    EXPANDER_RATIO,
                    tuning.preGainDb.coerceIn(-4f, 4f),
                    adjustedPostGain
                )
                mbc.setBand(i, band)
            }
            dp.setMbcAllChannelsTo(mbc)

            // 3) -0.5 dB Brickwall Limiter (prevents speaker clipping/crackling)
            val limiter = DynamicsProcessing.Limiter(
                true,                     // inUse
                true,                     // enabled
                0,                        // linkGroup (stereo linked to preserve imaging)
                LIMITER_ATTACK_MS,        // 1.0 ms fast transient catch
                LIMITER_RELEASE_MS,       // 45.0 ms smooth recovery
                LIMITER_RATIO,            // 20:1 brickwall ceiling
                LIMITER_THRESHOLD_DB,     // -0.5 dB ceiling
                0.0f                      // postGain
            )
            dp.setLimiterAllChannelsTo(limiter)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed updating DynamicsProcessing on session $audioSessionId: ${t.message}")
        }
    }

    private fun initLegacyEqChain(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        var attached = false
        try {
            val eq = Equalizer(priority, audioSessionId)
            legacyEqualizer = eq
            attached = true
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy Equalizer unavailable on session $audioSessionId: ${t.message}")
            legacyEqualizer = null
        }

        try {
            val loudness = LoudnessEnhancer(audioSessionId)
            legacyLoudness = loudness
            attached = true
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer unavailable on session $audioSessionId: ${t.message}")
            legacyLoudness = null
        }

        if (attached) {
            applyLegacyEqParameters(config, outputDevice)
        }
        return attached
    }

    private fun applyLegacyEqParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val effectiveEqDb = config.computeEffectiveEqDb(outputDevice)
        legacyEqualizer?.let { eq ->
            try {
                val bandCount = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minMb = range[0].toInt()
                val maxMb = range[1].toInt()

                for (b in 0 until bandCount) {
                    val centerHz = eq.getCenterFreq(b.toShort()) / 1000f
                    val nearestIndex = nearestTenBandIndex(centerHz)
                    val targetMb = (effectiveEqDb[nearestIndex] * 100f).toInt().coerceIn(minMb, maxMb)
                    eq.setBandLevel(b.toShort(), targetMb.toShort())
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Legacy Equalizer update skipped on session $audioSessionId: ${t.message}")
            }
        }

        legacyLoudness?.let { le ->
            try {
                val gainMb = (config.preset.inputGainDb * 100f).toInt().coerceIn(0, 350)
                le.setTargetGain(gainMb)
            } catch (t: Throwable) {
                Log.w(TAG, "LoudnessEnhancer update skipped on session $audioSessionId: ${t.message}")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun initVirtualizer(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val virt = Virtualizer(priority, audioSessionId)
            virtualizer = virt
            applyVirtualizerParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Virtualizer unavailable on session $audioSessionId: ${t.message}")
            virtualizer = null
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun applyVirtualizerParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val virt = virtualizer ?: return
        try {
            if (virt.strengthSupported) {
                val strength = config.computeEffectiveVirtualizer(outputDevice)
                virt.setStrength(strength)
            }
            val desiredMode = when (outputDevice) {
                AudioOutputDevice.WIRED_HEADPHONES,
                AudioOutputDevice.BLUETOOTH -> Virtualizer.VIRTUALIZATION_MODE_BINAURAL
                AudioOutputDevice.PHONE_SPEAKER,
                AudioOutputDevice.USB_OR_EXTERNAL -> Virtualizer.VIRTUALIZATION_MODE_TRANSAURAL
            }
            runCatching {
                virt.forceVirtualizationMode(desiredMode)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Virtualizer update skipped on session $audioSessionId: ${t.message}")
        }
    }

    private fun initBassBoost(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val bb = BassBoost(priority, audioSessionId)
            bassBoost = bb
            applyBassBoostParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "BassBoost unavailable on session $audioSessionId: ${t.message}")
            bassBoost = null
            false
        }
    }

    private fun applyBassBoostParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val bb = bassBoost ?: return
        try {
            if (bb.strengthSupported) {
                val strength = config.computeEffectiveBassBoost(outputDevice)
                bb.setStrength(strength)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "BassBoost update skipped on session $audioSessionId: ${t.message}")
        }
    }

    private fun applyBypassState() {
        val active = !bypassed && !released
        runCatching { dynamicsProcessing?.enabled = active }
        runCatching { legacyEqualizer?.enabled = active }
        runCatching { legacyLoudness?.enabled = active }
        runCatching { virtualizer?.enabled = active }
        runCatching { bassBoost?.enabled = active }
    }

    private fun nearestTenBandIndex(centerHz: Float): Int {
        var bestIdx = 0
        var bestDiff = Float.MAX_VALUE
        for (i in DolbyFrequencyBands.FREQUENCIES_HZ.indices) {
            val diff = abs(DolbyFrequencyBands.FREQUENCIES_HZ[i] - centerHz)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return bestIdx
    }

    private inline fun safeRelease(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "Safe release ignored OEM error: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "SystemDolbyDSP"
        private const val CHANNEL_COUNT = 2
        private const val NOISE_GATE_THRESHOLD_DB = -90.0f
        private const val EXPANDER_RATIO = 1.0f
        private const val LIMITER_THRESHOLD_DB = -0.5f
        private const val LIMITER_ATTACK_MS = 1.0f
        private const val LIMITER_RELEASE_MS = 45.0f
        private const val LIMITER_RATIO = 20.0f
    }
}
