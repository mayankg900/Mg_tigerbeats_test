package com.tigerbeats.armaco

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
 * High-tier audiophile hardware DSP processor for an Android audio session (per-session or Session 0 global mix).
 *
 * On Android 9+ (API 28+), builds a full 4-stage [DynamicsProcessing] mastering & spatial chain:
 *   1. 10-Band Pre-EQ (45 Hz..20 kHz true octave cutoffs) with Song Lover Clarity Polish & Dialogue Sculpting
 *   2. 3-Band Multi-Band Compressor (MBC) with Upward Volume Leveler + Dialogue Mid-Band Lift + Anti-Clip Soft Knee
 *   3. 10-Band Per-Channel Stereo Post-EQ (complementary L/R Bark-band 3D Surround Virtualizer + Hi-Res Air Sheen)
 *   4. -0.4 dBFS Brickwall True-Peak Limiter with Clean Headroom Rise (`threshold = -0.4 - rise`, `postGain = +rise`)
 *
 * Paired with parallel hardware [LoudnessEnhancer], [Virtualizer], [BassBoost], and subtle
 * early-reflection [EnvironmentalReverb] (on per-session inserts) so MG ARMAC-O delivers
 * studio-grade loudness, wide 3D surround, crystal dialogue, and zero clipping at any volume.
 */
class ArmacoDspProcessor(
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

    @Volatile
    private var lastCleanBoostDb: Float = 0f

    @Volatile
    private var lastDialogueActive: Boolean = false

    @Volatile
    private var healthFailed: Boolean = false

    val isUsingDynamicsProcessing: Boolean
        get() = dynamicsProcessing != null

    val isAttached: Boolean
        get() = attachedSuccessfully && !released

    /** True when the processor is attached, not released, and its underlying native handles remain healthy. */
    fun isHealthy(): Boolean = !released && attachedSuccessfully && !healthFailed

    /** True only when at least one hardware AudioEffect actually returned SUCCESS on setEnabled(true). */
    val isAudiblyActive: Boolean
        get() = isAttached && !bypassed && verifiedEnabledCount > 0

    val activeStageSummary: String
        get() {
            if (!isAttached) return "Not Attached"
            if (bypassed) return "Bypassed"
            val parts = ArrayList<String>(6)
            if (dynamicsProcessing != null) parts.add("DP 10B+MBC")
            if (legacyEqualizer != null) parts.add("EQ")
            if (lastVirtualizerStrength > 0) parts.add("3D Surround")
            if (lastDialogueActive) parts.add("Dialogue+")
            if (lastCleanBoostDb > 0.05f) parts.add(String.format(java.util.Locale.US, "Clean +%.1fdB", lastCleanBoostDb))
            if (loudnessEnhancer != null && lastLoudnessTargetMb > 0) parts.add("Leveler")
            if (bassBoost != null) parts.add("Bass")
            return if (parts.isEmpty()) "Standby" else parts.joinToString(" · ")
        }

    /**
     * Initializes the hardware DSP effects for [audioSessionId] and applies [config] for [outputDevice].
     * Returns true if at least one hardware effect attached and enabled cleanly.
     */
    @Synchronized
    fun attach(config: SystemArmacoConfig, outputDevice: AudioOutputDevice, startBypassed: Boolean = false): Boolean {
        if (released) return false
        bypassed = startBypassed
        healthFailed = false

        var anyAttached = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            anyAttached = initDynamicsProcessingApi28(config, outputDevice) || anyAttached
        }

        // Fall back to hardware Equalizer if API < 28 or OEM rejected DynamicsProcessing on this session
        if (dynamicsProcessing == null) {
            anyAttached = initLegacyEqualizer(config, outputDevice) || anyAttached
        }

        // Parallel LoudnessEnhancer runs on BOTH API 28+ and legacy devices for clean perceived volume rise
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
                anyAttached = true
                attachedSuccessfully = true
                applyLoudnessParameters(config, outputDevice)
                applyBypassState()
            }
        }

        if (!bypassed && verifiedEnabledCount == 0 && anyAttached) {
            // Re-verify if all effects failed to enable; mark unhealthy if hardware refused everything
            healthFailed = (dynamicsProcessing == null && legacyEqualizer == null &&
                loudnessEnhancer == null && virtualizer == null && bassBoost == null)
        }

        return attachedSuccessfully
    }

    /**
     * Live-updates all EQ bands, MBC compression bands, per-channel 3D Post-EQ, brickwall limiter rise,
     * loudness enhancer, 3D virtualizer, and sub-bass strength without tearing down the audio session.
     */
    @Synchronized
    fun update(config: SystemArmacoConfig, outputDevice: AudioOutputDevice) {
        if (released || !attachedSuccessfully) return
        lastCleanBoostDb = config.cleanQualityBoostDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB)
        lastDialogueActive = config.dialogueEnhancerEnabled && config.dialogueClarityStrength > 480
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
    fun wakeAudioHal(config: SystemArmacoConfig, outputDevice: AudioOutputDevice) {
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
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ): Boolean {
        return try {
            val dpConfig = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                CHANNEL_COUNT,
                true,   // preEqInUse (10-Band Tonal Pre-EQ + Dialogue & Clarity Polish)
                ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true,   // mbcInUse (3-Band Volume Leveler + Dialogue Mid-Band Mastering MBC)
                ArmacoFrequencyBands.MBC_CUTOFFS_HZ.size,
                true,   // postEqInUse (10-Band Per-Channel L/R 3D Surround Virtualizer + Hi-Res Air Sheen)
                ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true    // limiterInUse (-0.4 dBFS Brickwall True-Peak Limiter with Zero-Clip Headroom Rise)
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
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        val dp = dynamicsProcessing ?: return
        try {
            val preset = config.preset
            val effectiveEqDb = config.computeEffectiveEqDb(outputDevice)
            val levelerNorm = (config.effectiveVolumeLevelerStrength / 1000f).coerceIn(0f, 1f)
            val boostNorm = config.cleanBoostNorm
            val deviceLoudnessScale = if (config.autoDeviceTuning) outputDevice.loudnessScale else 1.0f
            val dialogueMidBoost = if (config.dialogueEnhancerEnabled) {
                ((config.dialogueClarityStrength - 450) / 550f).coerceIn(0f, 1f)
            } else {
                0f
            }

            // 0) Clean input drive: gently trims raw drive slightly when EQ/boost are high so Pre-EQ never clips
            val safeInputGain = (preset.inputGainDb * (0.48f + 0.45f * levelerNorm) - boostNorm * 0.45f)
                .coerceIn(-4f, 4.6f)
            dp.setInputGainAllChannelsTo(safeInputGain)

            // 1) 10-Band Pre-EQ using true upper-edge octave cutoffs (45 Hz .. 20 kHz)
            val preEq = DynamicsProcessing.Eq(true, true, effectiveEqDb.size)
            for (i in effectiveEqDb.indices) {
                val band = DynamicsProcessing.EqBand(
                    true,
                    ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ[i],
                    effectiveEqDb[i]
                )
                preEq.setBand(i, band)
            }
            dp.setPreEqAllChannelsTo(preEq)

            // 2) 3-Band Multi-Band Compressor (Upward-Richness Volume Leveler + Dialogue Focus + Anti-Clip Glue)
            val mbcActive = config.volumeLevelerEnabled || boostNorm > 0.05f || dialogueMidBoost > 0.05f
            val mbc = DynamicsProcessing.Mbc(true, mbcActive, preset.mbcBands.size)
            val bassDeviceScale = if (config.autoDeviceTuning) outputDevice.bassScale else 1.0f
            val makeupScale = (0.35f + 0.65f * levelerNorm + 0.22f * boostNorm) * deviceLoudnessScale

            for (i in preset.mbcBands.indices) {
                val tuning = preset.mbcBands[i]
                // Smoothly tighten ratio & widen soft knee as Clean Quality Boost rises -> zero distortion
                val dynamicRatio = (tuning.ratio + boostNorm * 0.45f + (if (i == 1) dialogueMidBoost * 0.35f else 0f))
                    .coerceIn(1.2f, 4.2f)
                val dynamicThreshold = (tuning.thresholdDb - boostNorm * 2.2f - (if (i == 1) dialogueMidBoost * 2.0f else 0f))
                    .coerceIn(-34f, -12f)
                val dynamicKnee = (tuning.kneeWidthDb + boostNorm * 2.5f).coerceIn(4f, 14f)
                val preGain = (tuning.preGainDb * (0.50f + 0.45f * levelerNorm)).coerceIn(-4f, 4.8f)

                val dialoguePostBonus = if (i == 1) dialogueMidBoost * 1.6f else 0f
                val airClarityBonus = if (i == 2 && config.hiResClarityEnhancerEnabled) boostNorm * 0.9f else 0f
                val rawPostGain = if (config.volumeLevelerEnabled) {
                    (tuning.postGainDb * makeupScale * (if (i == 0) bassDeviceScale else 1.0f)) +
                        dialoguePostBonus + airClarityBonus
                } else {
                    (boostNorm * 1.6f) + dialoguePostBonus + airClarityBonus
                }
                val adjustedPostGain = rawPostGain.coerceIn(-2f, 8.6f)

                val band = DynamicsProcessing.MbcBand(
                    true,
                    tuning.cutoffHz,
                    tuning.attackMs,
                    tuning.releaseMs,
                    dynamicRatio,
                    dynamicThreshold,
                    dynamicKnee,
                    NOISE_GATE_THRESHOLD_DB,
                    EXPANDER_RATIO,
                    preGain,
                    adjustedPostGain
                )
                mbc.setBand(i, band)
            }
            dp.setMbcAllChannelsTo(mbc)

            // 3) 10-Band Per-Channel Stereo Post-EQ (Complementary L/R 3D Surround Virtualizer + Hi-Res Air Sheen)
            for (ch in 0 until CHANNEL_COUNT) {
                val postGains = config.computePostEqDbForChannel(ch, outputDevice)
                val postEq = DynamicsProcessing.Eq(true, true, postGains.size)
                for (i in postGains.indices) {
                    postEq.setBand(
                        i,
                        DynamicsProcessing.EqBand(
                            true,
                            ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ[i],
                            postGains[i]
                        )
                    )
                }
                dp.setPostEqByChannelIndex(ch, postEq)
            }

            // 4) -0.4 dBFS Brickwall True-Peak Limiter with Zero-Clip Clean Loudness Rise
            // threshold = -0.4 - riseDb, postGain = +riseDb -> ceiling stays strictly -0.4 dBFS at ALL boost levels!
            val riseDb = config.computeEffectiveLimiterRiseDb(outputDevice)
            val limiterThreshold = (LIMITER_CEILING_DB - riseDb).coerceIn(-9.4f, LIMITER_CEILING_DB)
            val limiter = DynamicsProcessing.Limiter(
                true,                 // inUse
                true,                 // enabled (ALWAYS active as audiophile zero-clip shield)
                0,                    // linkGroup (stereo-linked to preserve exact 3D imaging)
                LIMITER_ATTACK_MS,    // 0.8 ms ultra-fast transient catch
                LIMITER_RELEASE_MS,   // 52.0 ms silky musical recovery
                LIMITER_RATIO,        // 24:1 true brickwall ceiling
                limiterThreshold,     // dynamically lowered to match riseDb
                riseDb                // clean post-limiter headroom lift
            )
            dp.setLimiterAllChannelsTo(limiter)
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "DynamicsProcessing handle dead/reclaimed on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "DynamicsProcessing runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed updating DynamicsProcessing on session $audioSessionId: ${t.message}")
        }
    }

    private fun initLegacyEqualizer(
        config: SystemArmacoConfig,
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
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        val eq = legacyEqualizer ?: return
        val effectiveEqDb = config.computeEffectiveEqDb(outputDevice)
        if (effectiveEqDb.isEmpty()) return
        try {
            val bandCount = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            if (bandCount <= 0 || range == null || range.size < 2) return
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt().coerceAtLeast(minMb)

            for (b in 0 until bandCount) {
                val centerHz = eq.getCenterFreq(b.toShort()) / 1000f
                val nearestIndex = nearestTenBandIndex(centerHz)
                val targetMb = (effectiveEqDb[nearestIndex] * 100f).toInt().coerceIn(minMb, maxMb)
                eq.setBandLevel(b.toShort(), targetMb.toShort())
            }
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "Legacy Equalizer handle dead on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "Legacy Equalizer runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy Equalizer update skipped on session $audioSessionId: ${t.message}")
        }
    }

    private fun initLoudnessEnhancer(
        config: SystemArmacoConfig,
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
        config: SystemArmacoConfig,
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
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "LoudnessEnhancer handle dead on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "LoudnessEnhancer runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer update skipped on session $audioSessionId: ${t.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun initVirtualizer(
        config: SystemArmacoConfig,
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
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        val virt = virtualizer ?: return
        try {
            val strength = config.computeEffectiveVirtualizer(outputDevice)
            lastVirtualizerStrength = strength
            if (virt.strengthSupported) {
                virt.setStrength(strength)
            }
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
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "Virtualizer handle dead on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "Virtualizer runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "Virtualizer update skipped on session $audioSessionId: ${t.message}")
        }
    }

    private fun initBassBoost(
        config: SystemArmacoConfig,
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
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        val bb = bassBoost ?: return
        try {
            if (bb.strengthSupported) {
                val strength = config.computeEffectiveBassBoost(outputDevice)
                bb.setStrength(strength)
            }
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "BassBoost handle dead on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "BassBoost runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "BassBoost update skipped on session $audioSessionId: ${t.message}")
        }
    }

    /**
     * Optional ultra-subtle early-reflection room insert for per-session streams (never used on session 0).
     * Creates airy 3D spatial depth (340 ms decay, dry reflections) without any muddy bathroom echo.
     */
    private fun initSpatialRoomInsert(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        try {
            val rev = createWithPriorityFallback { prio ->
                EnvironmentalReverb(prio, audioSessionId)
            }
            spatialRoomReverb = rev
            applySpatialRoomParameters(config, outputDevice)
        } catch (_: Throwable) {
            spatialRoomReverb = null
        }
    }

    private fun applySpatialRoomParameters(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice
    ) {
        val rev = spatialRoomReverb ?: return
        try {
            val virtNorm = (config.computeEffectiveVirtualizer(outputDevice) / 1000f).coerceIn(0f, 1f)
            if (virtNorm < 0.25f) {
                rev.roomLevel = -9000
                return
            }
            val roomMb = (-2200 + (virtNorm * 950f)).toInt().coerceIn(-2400, -1250).toShort()
            rev.roomLevel = roomMb
            rev.roomHFLevel = -350
            rev.decayTime = 320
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
        if (active && okCount == 0 && (dynamicsProcessing != null || legacyEqualizer != null ||
                loudnessEnhancer != null || virtualizer != null || bassBoost != null)
        ) {
            healthFailed = true
        }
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
        for (i in ArmacoFrequencyBands.FREQUENCIES_HZ.indices) {
            val diff = abs(ArmacoFrequencyBands.FREQUENCIES_HZ[i] - centerHz)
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
        private const val TAG = "SystemArmacoDSP"
        private const val DEFAULT_HIGH_PRIORITY = 100
        private const val CHANNEL_COUNT = 2
        private const val NOISE_GATE_THRESHOLD_DB = -90.0f
        private const val EXPANDER_RATIO = 1.0f
        const val LIMITER_CEILING_DB = -0.4f
        private const val LIMITER_ATTACK_MS = 0.8f
        private const val LIMITER_RELEASE_MS = 52.0f
        private const val LIMITER_RATIO = 24.0f
    }
}
