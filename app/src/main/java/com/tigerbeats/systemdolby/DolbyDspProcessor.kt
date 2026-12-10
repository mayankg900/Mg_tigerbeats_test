package com.tigerbeats.systemdolby

import android.media.AudioFormat
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlin.math.abs

/**
 * High-impact hardware DSP processor for an Android audio session (per-session or Session 0 global mix).
 *
 * On Android 9+ (API 28+), builds a full 4-stage [DynamicsProcessing] mastering & spatial chain:
 *   1. 10-Band Pre-EQ (45 Hz..20 kHz true octave cutoffs)
 *   2. 3-Band Multi-Band Compressor (MBC) with Dolby-style upward-richness makeup gain
 *   3. 10-Band Per-Channel Stereo Post-EQ (complementary L/R Bark-band 3D spatial widening + Air Sheen)
 *   4. -0.3 dB Brickwall Limiter with zero-clip loudness rise (`threshold = -0.3 - rise`, `postGain = +rise`)
 *
 * Paired with parallel hardware [LoudnessEnhancer], [Virtualizer], [BassBoost], and subtle
 * early-reflection [EnvironmentalReverb] (on per-session inserts) so turning MGarmac-o ON
 * produces an immediate, unmistakable Dolby-style volume rise and wide 3D surround soundstage.
 *
 * Every hardware AudioEffect call is wrapped in defensive try/catch blocks and verified via
 * [AudioEffect.SUCCESS] so OEM quirks never crash the host app or leave a silent "showpiece" state.
 */
class DolbyDspProcessor(
    val audioSessionId: Int,
    private val preferredPriority: Int = DEFAULT_HIGH_PRIORITY
) {
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    @Suppress("DEPRECATION")
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var spatialRoomReverb: EnvironmentalReverb? = null

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var bypassed: Boolean = false

    @Volatile
    private var attachedSuccessfully: Boolean = false

    @Volatile
    private var verifiedEnabledCount: Int = 0

    @Volatile
    private var lastLoudnessTargetMb: Int = 0

    @Volatile
    private var lastVirtualizerStrength: Short = 0

    val isUsingDynamicsProcessing: Boolean
        get() = dynamicsProcessing != null

    val isAttached: Boolean
        get() = attachedSuccessfully && !released

    /** True only when at least one hardware AudioEffect actually returned SUCCESS on setEnabled(true). */
    val isAudiblyActive: Boolean
        get() = isAttached && !bypassed && verifiedEnabledCount > 0

    val activeStageSummary: String
        get() {
            if (!isAttached) return "Not Attached"
            if (bypassed) return "Bypassed"
            val parts = ArrayList<String>(4)
            if (dynamicsProcessing != null) parts.add("DP 10B+MBC+3D")
            if (legacyEqualizer != null) parts.add("EQ")
            if (loudnessEnhancer != null && lastLoudnessTargetMb > 0) parts.add("Rise")
            if (virtualizer != null && lastVirtualizerStrength > 0) parts.add("3D Virt")
            if (bassBoost != null) parts.add("Sub-Bass")
            return if (parts.isEmpty()) "Standby" else parts.joinToString(" · ")
        }

    /**
     * Initializes the hardware DSP effects for [audioSessionId] and applies [config] for [outputDevice].
     * Returns true if at least one hardware effect attached and enabled cleanly.
     */
    @Synchronized
    fun attach(config: SystemDolbyConfig, outputDevice: AudioOutputDevice, startBypassed: Boolean = false): Boolean {
        if (released) return false
        bypassed = startBypassed

        var anyAttached = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            anyAttached = initDynamicsProcessingApi28(config, outputDevice) || anyAttached
        }

        // Fall back to hardware Equalizer if API < 28 or OEM rejected DynamicsProcessing on this session
        if (dynamicsProcessing == null) {
            anyAttached = initLegacyEqualizer(config, outputDevice) || anyAttached
        }

        // Parallel LoudnessEnhancer runs on BOTH API 28+ and legacy devices for unmistakable Dolby volume rise
        anyAttached = initLoudnessEnhancer(config, outputDevice) || anyAttached
        anyAttached = initVirtualizer(config, outputDevice) || anyAttached
        anyAttached = initBassBoost(config, outputDevice) || anyAttached

        // Subtle early-reflection spatial room ONLY on dedicated per-session inserts (never on aux bus 0)
        if (audioSessionId > 0) {
            initSpatialRoomInsert(config, outputDevice)
        }

        attachedSuccessfully = anyAttached
        applyBypassState()

        // If DynamicsProcessing was created on Session 0 but OEM refused setEnabled(true), drop to legacy EQ immediately
        if (!bypassed && dynamicsProcessing != null && runCatching { dynamicsProcessing?.enabled != true }.getOrDefault(false)) {
            Log.w(TAG, "DynamicsProcessing refused enable on session=$audioSessionId; falling back to hardware Equalizer")
            safeRelease {
                dynamicsProcessing?.release()
                dynamicsProcessing = null
            }
            if (initLegacyEqualizer(config, outputDevice)) {
                applyLoudnessParameters(config, outputDevice)
                applyBypassState()
            }
        }

        return attachedSuccessfully
    }

    /**
     * Live-updates all EQ bands, MBC compression bands, per-channel 3D Post-EQ, brickwall limiter rise,
     * loudness enhancer, 3D virtualizer, and sub-bass strength without tearing down the audio session.
     */
    @Synchronized
    fun update(config: SystemDolbyConfig, outputDevice: AudioOutputDevice) {
        if (released || !attachedSuccessfully) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dynamicsProcessing != null) {
            applyDynamicsParametersApi28(config, outputDevice)
        } else {
            applyLegacyEqualizerParameters(config, outputDevice)
        }
        applyLoudnessParameters(config, outputDevice)
        applyVirtualizerParameters(config, outputDevice)
        applyBassBoostParameters(config, outputDevice)
        applySpatialRoomParameters(config, outputDevice)
        applyBypassState()
    }

    /**
     * Re-asserts effect enablement and parameters when the Android Audio HAL starts a new media stream
     * (prevents Xiaomi/Samsung/Realme HALs from sleeping Session 0 effects across idle gaps).
     */
    @Synchronized
    fun wakeAudioHal(config: SystemDolbyConfig, outputDevice: AudioOutputDevice) {
        if (released || !attachedSuccessfully || bypassed) return
        update(config, outputDevice)
    }

    /**
     * Smoothly bypasses or re-engages all hardware DSP stages (used for instant A/B compare,
     * call-safe pausing, and quick notification toggle without losing session attachment).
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
        verifiedEnabledCount = 0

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
            loudnessEnhancer?.let { le ->
                runCatching { le.enabled = false }
                le.release()
            }
            loudnessEnhancer = null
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
        safeRelease {
            spatialRoomReverb?.let { rev ->
                runCatching { rev.enabled = false }
                rev.release()
            }
            spatialRoomReverb = null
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
                true,   // preEqInUse (10-Band Tonal Pre-EQ)
                DolbyFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true,   // mbcInUse (3-Band Dolby Dynamic Leveler MBC)
                DolbyFrequencyBands.MBC_CUTOFFS_HZ.size,
                true,   // postEqInUse (10-Band Per-Channel L/R 3D Spatial Decorrelation + Air Sheen)
                DolbyFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true    // limiterInUse (-0.3 dB Brickwall Limiter with Clean Loudness Rise)
            )
                .setPreferredFrameDuration(10.0f)
                .build()

            val dp = createWithPriorityFallback { prio ->
                DynamicsProcessing(prio, audioSessionId, dpConfig)
            }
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
            val levelerNorm = (config.volumeLevelerStrength / 1000f).coerceIn(0f, 1f)
            val deviceLoudnessScale = if (config.autoDeviceTuning) outputDevice.loudnessScale else 1.0f

            // 0) Clean input drive scaled smoothly with Volume Leveler
            val safeInputGain = (preset.inputGainDb * (0.55f + 0.45f * levelerNorm)).coerceIn(-4f, 4.5f)
            dp.setInputGainAllChannelsTo(safeInputGain)

            // 1) 10-Band Pre-EQ using true upper-edge octave cutoffs (45 Hz .. 20 kHz)
            val preEq = DynamicsProcessing.Eq(true, true, effectiveEqDb.size)
            for (i in effectiveEqDb.indices) {
                val band = DynamicsProcessing.EqBand(
                    true,
                    DolbyFrequencyBands.DP_BAND_CUTOFFS_HZ[i],
                    effectiveEqDb[i]
                )
                preEq.setBand(i, band)
            }
            dp.setPreEqAllChannelsTo(preEq)

            // 2) 3-Band Multi-Band Compressor (Upward-Richness Dolby Volume Leveler)
            // Uses positive makeup post-gain scaled by volumeLevelerStrength so quiet details &
            // room ambience RISE dramatically while loud transients stay tight and crystal-clean.
            val mbc = DynamicsProcessing.Mbc(true, true, preset.mbcBands.size)
            val bassDeviceScale = if (config.autoDeviceTuning) outputDevice.bassScale else 1.0f
            val makeupScale = (0.45f + 0.65f * levelerNorm) * deviceLoudnessScale

            for (i in preset.mbcBands.indices) {
                val tuning = preset.mbcBands[i]
                val preGain = (tuning.preGainDb * (0.6f + 0.4f * levelerNorm)).coerceIn(-4f, 5f)
                val rawPostGain = tuning.postGainDb * makeupScale * if (i == 0) bassDeviceScale else 1.0f
                val adjustedPostGain = rawPostGain.coerceIn(-2f, 7.5f)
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
                    preGain,
                    adjustedPostGain
                )
                mbc.setBand(i, band)
            }
            dp.setMbcAllChannelsTo(mbc)

            // 3) 10-Band Per-Channel Stereo Post-EQ (Complementary L/R 3D Spatial Widening + Dolby Air Sheen)
            // Left (ch 0) & Right (ch 1) receive mirror-image Bark-band spatial cues on 250 Hz..20 kHz
            // while keeping 0..180 Hz bass 100% locked center -> huge 3D surround width on any phone!
            for (ch in 0 until CHANNEL_COUNT) {
                val postGains = config.computePostEqDbForChannel(ch, outputDevice)
                val postEq = DynamicsProcessing.Eq(true, true, postGains.size)
                for (i in postGains.indices) {
                    postEq.setBand(
                        i,
                        DynamicsProcessing.EqBand(
                            true,
                            DolbyFrequencyBands.DP_BAND_CUTOFFS_HZ[i],
                            postGains[i]
                        )
                    )
                }
                dp.setPostEqByChannelIndex(ch, postEq)
            }

            // 4) -0.3 dB Brickwall Limiter with Zero-Clip Clean Loudness Rise
            // threshold = -0.3 - riseDb, postGain = +riseDb -> ceiling stays strictly -0.3 dBFS!
            val riseDb = config.computeEffectiveLimiterRiseDb(outputDevice)
            val limiterThreshold = (LIMITER_CEILING_DB - riseDb).coerceIn(-5.0f, LIMITER_CEILING_DB)
            val limiter = DynamicsProcessing.Limiter(
                true,                 // inUse
                true,                 // enabled
                0,                    // linkGroup (stereo-linked to preserve 3D imaging)
                LIMITER_ATTACK_MS,    // 1.0 ms fast transient catch
                LIMITER_RELEASE_MS,   // 45.0 ms smooth musical recovery
                LIMITER_RATIO,        // 20:1 brickwall ceiling
                limiterThreshold,     // dynamically lowered to match riseDb
                riseDb                // clean post-limiter loudness lift
            )
            dp.setLimiterAllChannelsTo(limiter)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed updating DynamicsProcessing on session $audioSessionId: ${t.message}")
        }
    }

    private fun initLegacyEqualizer(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val eq = createWithPriorityFallback { prio ->
                Equalizer(prio, audioSessionId)
            }
            legacyEqualizer = eq
            applyLegacyEqualizerParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy Equalizer unavailable on session $audioSessionId: ${t.message}")
            legacyEqualizer = null
            false
        }
    }

    private fun applyLegacyEqualizerParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val eq = legacyEqualizer ?: return
        val effectiveEqDb = config.computeEffectiveEqDb(outputDevice)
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

    private fun initLoudnessEnhancer(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val le = LoudnessEnhancer(audioSessionId)
            loudnessEnhancer = le
            applyLoudnessParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer unavailable on session $audioSessionId: ${t.message}")
            loudnessEnhancer = null
            false
        }
    }

    private fun applyLoudnessParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val le = loudnessEnhancer ?: return
        try {
            val gainMb = config.computeLoudnessEnhancerGainMb(
                outputDevice = outputDevice,
                withDynamicsProcessing = dynamicsProcessing != null
            )
            lastLoudnessTargetMb = gainMb
            le.setTargetGain(gainMb)
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer update skipped on session $audioSessionId: ${t.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun initVirtualizer(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val virt = createWithPriorityFallback { prio ->
                Virtualizer(prio, audioSessionId)
            }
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
            val strength = config.computeEffectiveVirtualizer(outputDevice)
            lastVirtualizerStrength = strength
            if (virt.strengthSupported) {
                virt.setStrength(strength)
            }
            // Only force virtualization mode when the device reports it can actually virtualize stereo
            // on that output type; otherwise leave VIRTUALIZATION_MODE_AUTO so OEMs never mute/disable it.
            val deviceType = when (outputDevice) {
                AudioOutputDevice.WIRED_HEADPHONES -> android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                AudioOutputDevice.BLUETOOTH -> android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                AudioOutputDevice.PHONE_SPEAKER -> android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                AudioOutputDevice.USB_OR_EXTERNAL -> android.media.AudioDeviceInfo.TYPE_USB_DEVICE
            }
            val desiredMode = when (outputDevice) {
                AudioOutputDevice.WIRED_HEADPHONES,
                AudioOutputDevice.BLUETOOTH -> Virtualizer.VIRTUALIZATION_MODE_BINAURAL
                AudioOutputDevice.PHONE_SPEAKER,
                AudioOutputDevice.USB_OR_EXTERNAL -> Virtualizer.VIRTUALIZATION_MODE_AUTO
            }
            runCatching {
                if (desiredMode == Virtualizer.VIRTUALIZATION_MODE_AUTO ||
                    virt.canVirtualize(AudioFormat.CHANNEL_OUT_STEREO, deviceType)
                ) {
                    virt.forceVirtualizationMode(desiredMode)
                }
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
            val bb = createWithPriorityFallback { prio ->
                BassBoost(prio, audioSessionId)
            }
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

    /**
     * Optional ultra-subtle early-reflection room insert for per-session streams (never used on session 0).
     * Creates airy 3D spatial depth (360 ms decay, dry reflections) without any muddy bathroom echo.
     */
    private fun initSpatialRoomInsert(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        try {
            val rev = createWithPriorityFallback { prio ->
                EnvironmentalReverb(prio, audioSessionId)
            }
            spatialRoomReverb = rev
            applySpatialRoomParameters(config, outputDevice)
        } catch (_: Throwable) {
            // Many OEMs only expose EnvironmentalReverb as an aux effect; safe to skip silently
            spatialRoomReverb = null
        }
    }

    private fun applySpatialRoomParameters(
        config: SystemDolbyConfig,
        outputDevice: AudioOutputDevice
    ) {
        val rev = spatialRoomReverb ?: return
        try {
            val virtNorm = (config.computeEffectiveVirtualizer(outputDevice) / 1000f).coerceIn(0f, 1f)
            if (virtNorm < 0.25f) {
                rev.roomLevel = -9000
                return
            }
            // Subtle, crisp studio early-reflections only (zero wash/echo)
            val roomMb = (-2400 + (virtNorm * 850f)).toInt().coerceIn(-2600, -1400).toShort()
            rev.roomLevel = roomMb
            rev.roomHFLevel = -400
            rev.decayTime = 360
            rev.decayHFRatio = 650
            rev.reflectionsLevel = -500
            rev.reflectionsDelay = 12
            rev.reverbLevel = -1800
            rev.reverbDelay = 18
            rev.diffusion = 900
            rev.density = 850
        } catch (_: Throwable) {
        }
    }

    private fun applyBypassState() {
        val active = !bypassed && !released
        var okCount = 0

        dynamicsProcessing?.let { dp ->
            val res = runCatching { dp.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            if (active && res == AudioEffect.SUCCESS && runCatching { dp.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        legacyEqualizer?.let { eq ->
            val res = runCatching { eq.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            if (active && res == AudioEffect.SUCCESS && runCatching { eq.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        loudnessEnhancer?.let { le ->
            val wantLoudness = active && lastLoudnessTargetMb > 0
            val res = runCatching { le.setEnabled(wantLoudness) }.getOrDefault(AudioEffect.ERROR)
            if (wantLoudness && res == AudioEffect.SUCCESS && runCatching { le.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        virtualizer?.let { virt ->
            val wantVirt = active && lastVirtualizerStrength > 0
            val res = runCatching { virt.setEnabled(wantVirt) }.getOrDefault(AudioEffect.ERROR)
            if (wantVirt && res == AudioEffect.SUCCESS && runCatching { virt.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        bassBoost?.let { bb ->
            val res = runCatching { bb.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            if (active && res == AudioEffect.SUCCESS && runCatching { bb.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        spatialRoomReverb?.let { rev ->
            val wantRoom = active && lastVirtualizerStrength >= 250
            runCatching { rev.setEnabled(wantRoom) }
        }

        verifiedEnabledCount = if (active) okCount else 0
    }

    private inline fun <T> createWithPriorityFallback(factory: (Int) -> T): T {
        return try {
            factory(preferredPriority)
        } catch (t: Throwable) {
            if (preferredPriority != 0) {
                factory(0)
            } else {
                throw t
            }
        }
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
        private const val DEFAULT_HIGH_PRIORITY = 100
        private const val CHANNEL_COUNT = 2
        private const val NOISE_GATE_THRESHOLD_DB = -90.0f
        private const val EXPANDER_RATIO = 1.0f
        private const val LIMITER_CEILING_DB = -0.3f
        private const val LIMITER_ATTACK_MS = 1.0f
        private const val LIMITER_RELEASE_MS = 45.0f
        private const val LIMITER_RATIO = 20.0f
    }
}
