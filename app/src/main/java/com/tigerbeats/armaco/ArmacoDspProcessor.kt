package com.tigerbeats.armaco

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Audiophile hardware DSP processor for an Android audio session (per-session or Session 0 global mix).
 *
 * On Android 9+ (API 28+), builds a strictly limiter-protected 4-stage [DynamicsProcessing] chain:
 *   0. Wavelet-style auto-preamp headroom trim (prevents internal Pre-EQ/MBC clipping)
 *   1. 10-Band Pre-EQ (45 Hz..20 kHz true octave cutoffs) with Signature Profiles, Dialogue & Clarity
 *   2. 3-Band Multi-Band Compressor (MBC) with upward leveling & soft-knee anti-clip glue
 *   3. 10-Band Per-Channel Post-EQ (air sheen + subtle stereo width, auto-yields to native Spatializer)
 *   4. -0.4 dBFS Brickwall True-Peak Limiter carrying ALL clean loudness makeup inside the ceiling
 *
 * Key audio safety guarantees:
 *  - Parallel [LoudnessEnhancer] is NEVER enabled when [DynamicsProcessing] is active (zero un-limited clipping).
 *  - Auxiliary [android.media.audiofx.EnvironmentalReverb] is NOT attached as an insert effect.
 *  - Low-latency `VARIANT_FAVOR_TIME_RESOLUTION` (5 ms frames) is used automatically for [ArmacoPreset.GAMING_3D].
 *  - [AudioEffect.OnControlStatusChangeListener] & [AudioEffect.OnEnableStatusChangeListener] detect
 *    when OEM apps (OEM surround, SoundAlive, Spotify) steal priority or disable effects silently.
 */
class ArmacoDspProcessor(
    val audioSessionId: Int,
    private val preferredPriority: Int = DEFAULT_HIGH_PRIORITY,
    private val onStatusChanged: (() -> Unit)? = null
) {
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    @Suppress("DEPRECATION")
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null

    @Volatile
    private var dpUsingTimeResolution: Boolean = false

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
    private var lastNativeSpatializerActive: Boolean = false

    @Volatile
    private var healthFailed: Boolean = false

    private val controlLost = AtomicBoolean(false)
    private val externalDisableDetected = AtomicBoolean(false)

    val isUsingDynamicsProcessing: Boolean
        get() = dynamicsProcessing != null

    val isAttached: Boolean
        get() = attachedSuccessfully && !released

    val hasControlLoss: Boolean
        get() = controlLost.get()

    val wasExternallyDisabled: Boolean
        get() = externalDisableDetected.get()

    fun isHealthy(): Boolean = !released && attachedSuccessfully && !healthFailed

    val isAudiblyActive: Boolean
        get() = isAttached && !bypassed && verifiedEnabledCount > 0 && !controlLost.get()

    val pipelineBadge: String
        get() = when {
            !isAttached -> "Standby"
            controlLost.get() -> "Control Taken by OEM"
            dynamicsProcessing != null && dpUsingTimeResolution -> "DP 10B Low-Lat · -0.4 dBFS"
            dynamicsProcessing != null -> "DP 10B+MBC · -0.4 dBFS"
            legacyEqualizer != null -> "Legacy Hardware EQ"
            else -> "Basic Effects"
        }

    val activeStageSummary: String
        get() {
            if (!isAttached) return "Not Attached"
            if (controlLost.get()) return "Control Taken"
            if (bypassed) return "Bypassed"
            val parts = ArrayList<String>(6)
            if (dynamicsProcessing != null) {
                parts.add(if (dpUsingTimeResolution) "DP Low-Lat" else "DP 10B+MBC")
            } else if (legacyEqualizer != null) {
                parts.add("Legacy EQ")
            }
            if (lastNativeSpatializerActive) {
                parts.add("Native Spatial")
            } else if (lastVirtualizerStrength > 0) {
                parts.add("Stereo Wide")
            }
            if (lastDialogueActive) parts.add("Dialogue+")
            if (lastCleanBoostDb > 0.05f) {
                parts.add(String.format(Locale.US, "Clean +%.1fdB", lastCleanBoostDb))
            }
            if (loudnessEnhancer != null && lastLoudnessTargetMb > 0) parts.add("Leveler")
            if (bassBoost != null) parts.add("Bass")
            return if (parts.isEmpty()) "Standby" else parts.joinToString(" · ")
        }

    @Synchronized
    fun attach(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice,
        startBypassed: Boolean = false,
        nativeSpatializerActive: Boolean = false
    ): Boolean {
        if (released) return false
        bypassed = startBypassed
        healthFailed = false
        controlLost.set(false)
        externalDisableDetected.set(false)
        lastNativeSpatializerActive = nativeSpatializerActive

        var anyAttached = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val wantLowLatency = config.preset == ArmacoPreset.GAMING_3D
            anyAttached = initDynamicsProcessingApi28(config, outputDevice, wantLowLatency, nativeSpatializerActive) || anyAttached
        }

        // Only attach legacy Equalizer + LoudnessEnhancer if DynamicsProcessing is unavailable
        if (dynamicsProcessing == null) {
            anyAttached = initLegacyEqualizer(config, outputDevice) || anyAttached
            anyAttached = initLoudnessEnhancer(config, outputDevice) || anyAttached
        }

        anyAttached = initVirtualizer(config, outputDevice, nativeSpatializerActive) || anyAttached
        anyAttached = initBassBoost(config, outputDevice) || anyAttached

        attachedSuccessfully = anyAttached
        applyBypassState()

        // Fallback immediately if DynamicsProcessing creation succeeded but OEM rejected enable()
        if (!bypassed && dynamicsProcessing != null && runCatching { dynamicsProcessing?.enabled != true }.getOrDefault(false)) {
            Log.w(TAG, "DynamicsProcessing refused enable on session=$audioSessionId; falling back to legacy EQ")
            safeRelease {
                dynamicsProcessing?.release()
                dynamicsProcessing = null
            }
            val eqOk = initLegacyEqualizer(config, outputDevice)
            val leOk = initLoudnessEnhancer(config, outputDevice)
            if (eqOk || leOk) {
                anyAttached = true
                attachedSuccessfully = true
                applyBypassState()
            }
        }

        if (!bypassed && verifiedEnabledCount == 0 && anyAttached) {
            healthFailed = (dynamicsProcessing == null && legacyEqualizer == null &&
                loudnessEnhancer == null && virtualizer == null && bassBoost == null)
        }

        return attachedSuccessfully
    }

    @Synchronized
    fun update(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean = lastNativeSpatializerActive
    ) {
        if (released || !attachedSuccessfully) return
        lastCleanBoostDb = config.cleanQualityBoostDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB)
        lastDialogueActive = config.dialogueEnhancerEnabled && config.dialogueClarityStrength > 480
        lastNativeSpatializerActive = nativeSpatializerActive

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dynamicsProcessing != null) {
            val wantLowLatency = config.preset == ArmacoPreset.GAMING_3D
            if (wantLowLatency != dpUsingTimeResolution) {
                // Rebuild DP smoothly when switching between Music (freq-res) and Gaming (time-res)
                safeRelease {
                    dynamicsProcessing?.let { dp ->
                        runCatching { dp.enabled = false }
                        dp.release()
                    }
                    dynamicsProcessing = null
                }
                if (!initDynamicsProcessingApi28(config, outputDevice, wantLowLatency, nativeSpatializerActive)) {
                    // Safety net if OEM blocks rebuild
                    if (legacyEqualizer == null) initLegacyEqualizer(config, outputDevice)
                    if (loudnessEnhancer == null) initLoudnessEnhancer(config, outputDevice)
                }
            } else {
                applyDynamicsParametersApi28(config, outputDevice, nativeSpatializerActive)
            }
        } else {
            applyLegacyEqualizerParameters(config, outputDevice)
            applyLoudnessParameters(config, outputDevice)
        }

        applyVirtualizerParameters(config, outputDevice, nativeSpatializerActive)
        applyBassBoostParameters(config, outputDevice)
        applyBypassState()
    }

    @Synchronized
    fun wakeAudioHal(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean = lastNativeSpatializerActive
    ) {
        if (released || !attachedSuccessfully || bypassed) return
        update(config, outputDevice, nativeSpatializerActive)
    }

    @Synchronized
    fun setBypassed(shouldBypass: Boolean) {
        if (released) return
        bypassed = shouldBypass
        applyBypassState()
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        attachedSuccessfully = false
        verifiedEnabledCount = 0

        safeRelease {
            dynamicsProcessing?.let { dp ->
                runCatching { dp.setControlStatusListener(null) }
                runCatching { dp.setEnableStatusListener(null) }
                runCatching { dp.enabled = false }
                dp.release()
            }
            dynamicsProcessing = null
        }
        safeRelease {
            legacyEqualizer?.let { eq ->
                runCatching { eq.setControlStatusListener(null) }
                runCatching { eq.setEnableStatusListener(null) }
                runCatching { eq.enabled = false }
                eq.release()
            }
            legacyEqualizer = null
        }
        safeRelease {
            loudnessEnhancer?.let { le ->
                runCatching { le.setControlStatusListener(null) }
                runCatching { le.setEnableStatusListener(null) }
                runCatching { le.enabled = false }
                le.release()
            }
            loudnessEnhancer = null
        }
        safeRelease {
            virtualizer?.let { virt ->
                runCatching { virt.setControlStatusListener(null) }
                runCatching { virt.setEnableStatusListener(null) }
                runCatching { virt.enabled = false }
                virt.release()
            }
            virtualizer = null
        }
        safeRelease {
            bassBoost?.let { bb ->
                runCatching { bb.setControlStatusListener(null) }
                runCatching { bb.setEnableStatusListener(null) }
                runCatching { bb.enabled = false }
                bb.release()
            }
            bassBoost = null
        }
    }

    private fun attachStatusListeners(effect: AudioEffect, isPrimary: Boolean) {
        runCatching {
            effect.setControlStatusListener { _, controlGranted ->
                if (released) return@setControlStatusListener
                if (isPrimary) {
                    val lost = !controlGranted
                    if (controlLost.getAndSet(lost) != lost) {
                        Log.w(TAG, "AudioEffect control status changed on session=$audioSessionId granted=$controlGranted")
                        onStatusChanged?.invoke()
                    }
                }
            }
        }
        runCatching {
            effect.setEnableStatusListener { _, enabled ->
                if (released) return@setEnableStatusListener
                if (isPrimary && !bypassed && !enabled) {
                    if (!externalDisableDetected.getAndSet(true)) {
                        Log.w(TAG, "Primary AudioEffect externally disabled on session=$audioSessionId")
                        onStatusChanged?.invoke()
                    }
                } else if (isPrimary && enabled) {
                    externalDisableDetected.set(false)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun initDynamicsProcessingApi28(
        config: SystemArmacoConfig,
        outputDevice: AudioOutputDevice,
        lowLatencyTimeResolution: Boolean,
        nativeSpatializerActive: Boolean
    ): Boolean {
        return try {
            val variant = if (lowLatencyTimeResolution) {
                DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION
            } else {
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION
            }
            val frameDurationMs = if (lowLatencyTimeResolution) 5.0f else 10.0f

            val dpConfig = DynamicsProcessing.Config.Builder(
                variant,
                CHANNEL_COUNT,
                true,   // preEqInUse (10-Band Pre-EQ)
                ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true,   // mbcInUse (3-Band Volume Leveler & Soft-Knee Glue)
                ArmacoFrequencyBands.MBC_CUTOFFS_HZ.size,
                true,   // postEqInUse (10-Band Per-Channel Air Sheen & Subtle Width)
                ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ.size,
                true    // limiterInUse (-0.4 dBFS Brickwall True-Peak Limiter)
            )
                .setPreferredFrameDuration(frameDurationMs)
                .build()

            val dp = createWithPriorityFallback { prio ->
                DynamicsProcessing(prio, audioSessionId, dpConfig)
            }
            dpUsingTimeResolution = lowLatencyTimeResolution
            attachStatusListeners(dp, isPrimary = true)
            dynamicsProcessing = dp
            applyDynamicsParametersApi28(config, outputDevice, nativeSpatializerActive)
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
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean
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

            // 0) Wavelet-style auto-preamp trim prevents Pre-EQ/MBC clipping BEFORE the brickwall limiter
            val preampTrimDb = config.computeAutoPreampTrimDb(outputDevice)
            val safeInputGain = (
                preset.inputGainDb * (0.45f + 0.40f * levelerNorm) + preampTrimDb
                ).coerceIn(-8.5f, 3.0f)
            dp.setInputGainAllChannelsTo(safeInputGain)

            // 1) 10-Band Pre-EQ
            val preEq = DynamicsProcessing.Eq(true, true, effectiveEqDb.size)
            for (i in effectiveEqDb.indices) {
                preEq.setBand(
                    i,
                    DynamicsProcessing.EqBand(true, ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ[i], effectiveEqDb[i])
                )
            }
            dp.setPreEqAllChannelsTo(preEq)

            // 2) 3-Band Multi-Band Compressor
            val mbcActive = config.volumeLevelerEnabled || boostNorm > 0.05f || dialogueMidBoost > 0.05f
            val mbc = DynamicsProcessing.Mbc(true, mbcActive, preset.mbcBands.size)
            val bassDeviceScale = if (config.autoDeviceTuning) outputDevice.bassScale else 1.0f
            val makeupScale = (0.35f + 0.65f * levelerNorm + 0.18f * boostNorm) * deviceLoudnessScale

            for (i in preset.mbcBands.indices) {
                val tuning = preset.mbcBands[i]
                val dynamicRatio = (tuning.ratio + boostNorm * 0.40f + (if (i == 1) dialogueMidBoost * 0.30f else 0f))
                    .coerceIn(1.2f, 4.0f)
                val dynamicThreshold = (tuning.thresholdDb - boostNorm * 2.0f - (if (i == 1) dialogueMidBoost * 1.8f else 0f))
                    .coerceIn(-34f, -12f)
                val dynamicKnee = (tuning.kneeWidthDb + boostNorm * 2.5f).coerceIn(4f, 14f)
                val preGain = (tuning.preGainDb * (0.45f + 0.45f * levelerNorm)).coerceIn(-4f, 3.6f)

                val dialoguePostBonus = if (i == 1) dialogueMidBoost * 1.4f else 0f
                val airClarityBonus = if (i == 2 && config.hiResClarityEnhancerEnabled) boostNorm * 0.8f else 0f
                val rawPostGain = if (config.volumeLevelerEnabled) {
                    (tuning.postGainDb * makeupScale * (if (i == 0) bassDeviceScale else 1.0f)) +
                        dialoguePostBonus + airClarityBonus
                } else {
                    (boostNorm * 1.4f) + dialoguePostBonus + airClarityBonus
                }
                val adjustedPostGain = rawPostGain.coerceIn(-2f, 6.8f)

                mbc.setBand(
                    i,
                    DynamicsProcessing.MbcBand(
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
                )
            }
            dp.setMbcAllChannelsTo(mbc)

            // 3) 10-Band Per-Channel Post-EQ (auto-yields L/R width when native Spatializer is ON)
            for (ch in 0 until CHANNEL_COUNT) {
                val postGains = config.computePostEqDbForChannel(ch, outputDevice, nativeSpatializerActive)
                val postEq = DynamicsProcessing.Eq(true, true, postGains.size)
                for (i in postGains.indices) {
                    postEq.setBand(
                        i,
                        DynamicsProcessing.EqBand(true, ArmacoFrequencyBands.DP_BAND_CUTOFFS_HZ[i], postGains[i])
                    )
                }
                dp.setPostEqByChannelIndex(ch, postEq)
            }

            // 4) -0.4 dBFS Brickwall True-Peak Limiter (ALL clean lift stays inside this ceiling!)
            val riseDb = config.computeEffectiveLimiterRiseDb(outputDevice)
            val limiterThreshold = (LIMITER_CEILING_DB - riseDb).coerceIn(-10.2f, LIMITER_CEILING_DB)
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                LIMITER_ATTACK_MS,
                LIMITER_RELEASE_MS,
                LIMITER_RATIO,
                limiterThreshold,
                riseDb
            )
            dp.setLimiterAllChannelsTo(limiter)
            lastLoudnessTargetMb = 0
        } catch (t: IllegalStateException) {
            healthFailed = true
            Log.w(TAG, "DynamicsProcessing handle dead on session $audioSessionId: ${t.message}")
        } catch (t: RuntimeException) {
            healthFailed = true
            Log.w(TAG, "DynamicsProcessing runtime error on session $audioSessionId: ${t.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed updating DynamicsProcessing on session $audioSessionId: ${t.message}")
        }
    }

    private fun initLegacyEqualizer(config: SystemArmacoConfig, outputDevice: AudioOutputDevice): Boolean {
        return try {
            val eq = createWithPriorityFallback { prio -> Equalizer(prio, audioSessionId) }
            attachStatusListeners(eq, isPrimary = (dynamicsProcessing == null))
            legacyEqualizer = eq
            applyLegacyEqualizerParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy Equalizer unavailable on session $audioSessionId: ${t.message}")
            legacyEqualizer = null
            false
        }
    }

    private fun applyLegacyEqualizerParameters(config: SystemArmacoConfig, outputDevice: AudioOutputDevice) {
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

    private fun initLoudnessEnhancer(config: SystemArmacoConfig, outputDevice: AudioOutputDevice): Boolean {
        return try {
            val le = LoudnessEnhancer(audioSessionId)
            attachStatusListeners(le, isPrimary = false)
            loudnessEnhancer = le
            applyLoudnessParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer unavailable on session $audioSessionId: ${t.message}")
            loudnessEnhancer = null
            false
        }
    }

    private fun applyLoudnessParameters(config: SystemArmacoConfig, outputDevice: AudioOutputDevice) {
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
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean
    ): Boolean {
        return try {
            val virt = createWithPriorityFallback { prio -> Virtualizer(prio, audioSessionId) }
            attachStatusListeners(virt, isPrimary = false)
            virtualizer = virt
            applyVirtualizerParameters(config, outputDevice, nativeSpatializerActive)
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
        outputDevice: AudioOutputDevice,
        nativeSpatializerActive: Boolean
    ) {
        val virt = virtualizer ?: return
        try {
            val strength: Short = if (nativeSpatializerActive) 0 else config.computeEffectiveVirtualizer(outputDevice)
            lastVirtualizerStrength = strength
            if (virt.strengthSupported) {
                virt.setStrength(strength)
            }
            if (strength > 0) {
                val deviceType = when (outputDevice) {
                    AudioOutputDevice.WIRED_HEADPHONES -> AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    AudioOutputDevice.BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    AudioOutputDevice.PHONE_SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    AudioOutputDevice.USB_OR_EXTERNAL -> AudioDeviceInfo.TYPE_USB_DEVICE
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

    private fun initBassBoost(config: SystemArmacoConfig, outputDevice: AudioOutputDevice): Boolean {
        return try {
            val bb = createWithPriorityFallback { prio -> BassBoost(prio, audioSessionId) }
            attachStatusListeners(bb, isPrimary = false)
            bassBoost = bb
            applyBassBoostParameters(config, outputDevice)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "BassBoost unavailable on session $audioSessionId: ${t.message}")
            bassBoost = null
            false
        }
    }

    private fun applyBassBoostParameters(config: SystemArmacoConfig, outputDevice: AudioOutputDevice) {
        val bb = bassBoost ?: return
        try {
            if (bb.strengthSupported) {
                bb.setStrength(config.computeEffectiveBassBoost(outputDevice))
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

    private fun applyBypassState() {
        val active = !bypassed && !released
        var okCount = 0

        dynamicsProcessing?.let { dp ->
            val current = runCatching { dp.enabled }.getOrDefault(false)
            val res = if (current != active) {
                runCatching { dp.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            } else {
                AudioEffect.SUCCESS
            }
            if (active && res == AudioEffect.SUCCESS && runCatching { dp.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        legacyEqualizer?.let { eq ->
            val current = runCatching { eq.enabled }.getOrDefault(false)
            val res = if (current != active) {
                runCatching { eq.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            } else {
                AudioEffect.SUCCESS
            }
            if (active && res == AudioEffect.SUCCESS && runCatching { eq.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        loudnessEnhancer?.let { le ->
            val wantLoudness = active && dynamicsProcessing == null && lastLoudnessTargetMb > 0
            val current = runCatching { le.enabled }.getOrDefault(false)
            val res = if (current != wantLoudness) {
                runCatching { le.setEnabled(wantLoudness) }.getOrDefault(AudioEffect.ERROR)
            } else {
                AudioEffect.SUCCESS
            }
            if (wantLoudness && res == AudioEffect.SUCCESS && runCatching { le.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        virtualizer?.let { virt ->
            val wantVirt = active && !lastNativeSpatializerActive && lastVirtualizerStrength > 0
            val current = runCatching { virt.enabled }.getOrDefault(false)
            val res = if (current != wantVirt) {
                runCatching { virt.setEnabled(wantVirt) }.getOrDefault(AudioEffect.ERROR)
            } else {
                AudioEffect.SUCCESS
            }
            if (wantVirt && res == AudioEffect.SUCCESS && runCatching { virt.enabled }.getOrDefault(false)) {
                okCount++
            }
        }
        bassBoost?.let { bb ->
            val current = runCatching { bb.enabled }.getOrDefault(false)
            val res = if (current != active) {
                runCatching { bb.setEnabled(active) }.getOrDefault(AudioEffect.ERROR)
            } else {
                AudioEffect.SUCCESS
            }
            if (active && res == AudioEffect.SUCCESS && runCatching { bb.enabled }.getOrDefault(false)) {
                okCount++
            }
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
            if (preferredPriority != 0) factory(0) else throw t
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
