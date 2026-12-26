package com.tigerbeats.armaco

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.audiofx.AudioEffect
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Single public entry point for controlling whole-device MG ARMAC-O audio enhancement
 * from anywhere inside TigerBeats Studio.
 */
object SystemArmacoEngine {

    private const val TAG = "SystemArmacoEngine"
    private const val PREFS_NAME = "tigerbeats_system_armaco_prefs"
    private const val ROUTE_PREFS_NAME = "tigerbeats_audio_route_presets"
    private const val KEY_CONFIG_VERSION = "armaco_config_version"
    private const val CURRENT_CONFIG_VERSION = 4
    private const val KEY_ENABLED = "armaco_enabled"
    private const val KEY_PRESET = "armaco_preset"
    private const val KEY_SIGNATURE_PROFILE = "armaco_signature_profile"
    private const val KEY_SURROUND_ENABLED = "armaco_surround_enabled"
    private const val KEY_VIRTUALIZER = "armaco_virtualizer_strength"
    private const val KEY_BASS_BOOST = "armaco_bass_boost_strength"
    private const val KEY_VOLUME_LEVELER_ENABLED = "armaco_volume_leveler_enabled"
    private const val KEY_VOLUME_LEVELER = "armaco_volume_leveler_strength"
    private const val KEY_DIALOGUE_ENABLED = "armaco_dialogue_enabled"
    private const val KEY_DIALOGUE_CLARITY = "armaco_dialogue_clarity_strength"
    private const val KEY_CLEAN_QUALITY_BOOST_DB = "armaco_clean_quality_boost_db"
    private const val KEY_HIRES_CLARITY_ENABLED = "armaco_hires_clarity_enabled"
    private const val KEY_COMPAT_SESSION0 = "armaco_compat_session0"
    private const val KEY_SESSION_ROUTING_MODE = "armaco_session_routing_mode"
    private const val KEY_AUTO_DEVICE_TUNING = "armaco_auto_device_tuning"
    private const val KEY_AUTO_PREAMP_HEADROOM = "armaco_auto_preamp_headroom"
    private const val KEY_CUSTOM_EQ_CSV = "armaco_custom_eq_offsets_csv"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeServiceBridge: ServiceBridge? = null

    private val initLock = Any()
    private val rememberedSessions = ConcurrentHashMap<Int, String>()
    private val _state = MutableStateFlow(SystemArmacoState())

    /** Live reactive telemetry for UI controls, QS tiles, and badges. */
    val state: StateFlow<SystemArmacoState> = _state.asStateFlow()

    internal interface ServiceBridge {
        fun onConfigChanged(config: SystemArmacoConfig)
        fun onEnabledChanged(enabled: Boolean)
        fun onCompareBypassChanged(bypass: Boolean)
        fun onExternalSessionBroadcast(action: String, sessionId: Int, packageName: String?)
        fun refreshDumpDiscovery()
        fun wakeAudioHalNow()
    }

    /**
     * Loads persisted settings into [state] without starting the background service.
     */
    fun initialize(context: Context) {
        val ctx = context.applicationContext
        synchronized(initLock) {
            appContext = ctx
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedVersion = prefs.getInt(KEY_CONFIG_VERSION, 1)
            val preset = ArmacoPreset.fromNameOrDefault(prefs.getString(KEY_PRESET, null))
            val signature = ArmacoSignatureProfile.fromNameOrDefault(prefs.getString(KEY_SIGNATURE_PROFILE, null))
            val compatSession0 = prefs.getBoolean(KEY_COMPAT_SESSION0, true)
            val routingMode = if (prefs.contains(KEY_SESSION_ROUTING_MODE)) {
                SessionRoutingMode.fromNameOrDefault(prefs.getString(KEY_SESSION_ROUTING_MODE, null))
            } else {
                SessionRoutingMode.AUTO
            }

            val preserveV2Sliders = savedVersion >= 2 && prefs.contains(KEY_VIRTUALIZER)
            val config = SystemArmacoConfig(
                preset = preset,
                signatureProfile = signature,
                surroundVirtualizerEnabled = prefs.getBoolean(KEY_SURROUND_ENABLED, true),
                virtualizerStrength = if (preserveV2Sliders) {
                    prefs.getInt(KEY_VIRTUALIZER, preset.defaultVirtualizerStrength).coerceIn(0, 1000)
                } else {
                    preset.defaultVirtualizerStrength
                },
                bassBoostStrength = if (preserveV2Sliders) {
                    prefs.getInt(KEY_BASS_BOOST, preset.defaultBassBoostStrength).coerceIn(0, 1000)
                } else {
                    preset.defaultBassBoostStrength
                },
                volumeLevelerEnabled = prefs.getBoolean(KEY_VOLUME_LEVELER_ENABLED, true),
                volumeLevelerStrength = if (preserveV2Sliders) {
                    prefs.getInt(KEY_VOLUME_LEVELER, preset.defaultVolumeLevelerStrength).coerceIn(0, 1000)
                } else {
                    preset.defaultVolumeLevelerStrength
                },
                dialogueEnhancerEnabled = prefs.getBoolean(KEY_DIALOGUE_ENABLED, true),
                dialogueClarityStrength = if (preserveV2Sliders) {
                    prefs.getInt(KEY_DIALOGUE_CLARITY, preset.defaultDialogueClarityStrength).coerceIn(0, 1000)
                } else {
                    preset.defaultDialogueClarityStrength
                },
                cleanQualityBoostDb = prefs.getFloat(KEY_CLEAN_QUALITY_BOOST_DB, SystemArmacoConfig.PERFECT_SOUND_BOOST_DB)
                    .coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB),
                hiResClarityEnhancerEnabled = prefs.getBoolean(KEY_HIRES_CLARITY_ENABLED, true),
                compatibilityModeSession0 = compatSession0,
                sessionRoutingMode = routingMode,
                autoDeviceTuning = prefs.getBoolean(KEY_AUTO_DEVICE_TUNING, true),
                autoPreampHeadroom = prefs.getBoolean(KEY_AUTO_PREAMP_HEADROOM, true),
                customEqOffsetsDb = parseCustomEqCsv(prefs.getString(KEY_CUSTOM_EQ_CSV, null))
            )

            if (savedVersion < CURRENT_CONFIG_VERSION) {
                persistConfig(ctx, config)
            }

            val dumpGranted = hasDumpPermission(ctx)
            _state.update { current ->
                current.copy(
                    config = config,
                    hasDumpPermission = dumpGranted
                )
            }
        }
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        initialize(ctx)
        persistEnabled(ctx, true)
        _state.update { it.copy(isEnabled = true, isCompareBypassActive = false, lastError = null) }

        val intent = Intent(ctx, SystemArmacoService::class.java).apply {
            action = SystemArmacoService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(ctx, intent)
        } catch (t: Throwable) {
            val isBgBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                t is android.app.ForegroundServiceStartNotAllowedException
            Log.e(TAG, "Failed to start SystemArmacoService: ${t.message}", t)
            persistEnabled(ctx, false)
            _state.update {
                it.copy(
                    isEnabled = false,
                    isServiceRunning = false,
                    isAudioEffectVerifiedActive = false,
                    activePipelineLabel = "Standby",
                    lastError = if (isBgBlocked) {
                        "Open TigerBeats on screen to start MGarmac-o background audio."
                    } else {
                        "Unable to start MGarmac-o service: ${t.localizedMessage ?: "OEM restriction"}"
                    }
                )
            }
        }
        syncQuickSettingsTiles(ctx)
    }

    fun stop(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        persistEnabled(ctx, false)
        _state.update {
            it.copy(
                isEnabled = false,
                isServiceRunning = false,
                isPausedForCall = false,
                isCompareBypassActive = false,
                activeSessionCount = 0,
                activePackages = emptyList(),
                session0Attached = false,
                isAudioEffectVerifiedActive = false,
                hasControlLoss = false,
                activeEngineSummary = "Standby",
                activePipelineLabel = "Standby"
            )
        }
        try {
            ctx.stopService(Intent(ctx, SystemArmacoService::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Error stopping SystemArmacoService: ${t.message}")
        }
        syncQuickSettingsTiles(ctx)
    }

    fun toggle(context: Context) {
        val current = _state.value
        if (current.isServiceRunning && current.isEnabled) {
            stop(context)
        } else {
            start(context)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext
        appContext = ctx
        persistEnabled(ctx, enabled)
        _state.update { it.copy(isEnabled = enabled, isCompareBypassActive = false) }
        val bridge = activeServiceBridge
        if (bridge != null) {
            bridge.onEnabledChanged(enabled)
        } else if (enabled) {
            start(ctx)
        }
        syncQuickSettingsTiles(ctx)
    }

    fun setCompareBypass(bypass: Boolean) {
        _state.update { it.copy(isCompareBypassActive = bypass) }
        activeServiceBridge?.onCompareBypassChanged(bypass)
    }

    fun setPreset(preset: ArmacoPreset) {
        applyConfigUpdate(appContext) { current ->
            current.copy(
                preset = preset,
                signatureProfile = ArmacoSignatureProfile.NONE,
                virtualizerStrength = preset.defaultVirtualizerStrength,
                bassBoostStrength = preset.defaultBassBoostStrength,
                volumeLevelerStrength = preset.defaultVolumeLevelerStrength,
                dialogueClarityStrength = preset.defaultDialogueClarityStrength
            )
        }
        appContext?.let { syncQuickSettingsTiles(it) }
    }

    fun setPreset(context: Context, preset: ArmacoPreset) {
        appContext = context.applicationContext
        setPreset(preset)
    }

    /**
     * Applies a flagship Signature Sound Profile (Cinema 3D Surround, boAt Bass-Style,
     * JBL Punch-Style, Sony Hi-Res, Harman Reference, Bose Warm, Sennheiser Air, Spatial Neutral)
     * with calibrated curve & enhancer hints.
     */
    fun setSignatureProfile(profile: ArmacoSignatureProfile, context: Context? = null) {
        val ctx = context?.applicationContext ?: appContext
        if (ctx != null) appContext = ctx
        applyConfigUpdate(ctx) { current ->
            if (profile == ArmacoSignatureProfile.NONE) {
                current.copy(signatureProfile = ArmacoSignatureProfile.NONE)
            } else {
                current.copy(
                    signatureProfile = profile,
                    virtualizerStrength = if (profile.virtualizerHint >= 0) profile.virtualizerHint else current.virtualizerStrength,
                    bassBoostStrength = if (profile.bassHint >= 0) profile.bassHint else current.bassBoostStrength,
                    volumeLevelerStrength = if (profile.levelerHint >= 0) profile.levelerHint else current.volumeLevelerStrength,
                    dialogueClarityStrength = if (profile.dialogueHint >= 0) profile.dialogueHint else current.dialogueClarityStrength,
                    cleanQualityBoostDb = if (profile.cleanBoostHintDb >= 0f) {
                        profile.cleanBoostHintDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB)
                    } else {
                        current.cleanQualityBoostDb
                    },
                    surroundVirtualizerEnabled = true,
                    volumeLevelerEnabled = true,
                    dialogueEnhancerEnabled = true,
                    hiResClarityEnhancerEnabled = true
                )
            }
        }
        if (ctx != null && profile != ArmacoSignatureProfile.NONE && (!_state.value.isServiceRunning || !_state.value.isEnabled)) {
            start(ctx)
        } else if (ctx != null) {
            syncQuickSettingsTiles(ctx)
        }
    }

    fun activateSongLoverMode(
        context: Context,
        cleanBoostDb: Float = SystemArmacoConfig.PERFECT_SOUND_BOOST_DB
    ) {
        val ctx = context.applicationContext
        appContext = ctx
        val safeBoost = cleanBoostDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB)
        applyConfigUpdate(ctx) { current ->
            current.copy(
                preset = ArmacoPreset.SONG_LOVER,
                signatureProfile = ArmacoSignatureProfile.NONE,
                surroundVirtualizerEnabled = true,
                virtualizerStrength = ArmacoPreset.SONG_LOVER.defaultVirtualizerStrength,
                bassBoostStrength = ArmacoPreset.SONG_LOVER.defaultBassBoostStrength,
                volumeLevelerEnabled = true,
                volumeLevelerStrength = ArmacoPreset.SONG_LOVER.defaultVolumeLevelerStrength,
                dialogueEnhancerEnabled = true,
                dialogueClarityStrength = ArmacoPreset.SONG_LOVER.defaultDialogueClarityStrength,
                cleanQualityBoostDb = safeBoost,
                hiResClarityEnhancerEnabled = true
            )
        }
        if (!_state.value.isServiceRunning || !_state.value.isEnabled) {
            start(ctx)
        } else {
            syncQuickSettingsTiles(ctx)
        }
    }

    fun setSurroundVirtualizerEnabled(enabled: Boolean, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { it.copy(surroundVirtualizerEnabled = enabled) }
    }

    fun setVirtualizerStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { it.copy(virtualizerStrength = clamped) }
    }

    fun setBassBoostStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { it.copy(bassBoostStrength = clamped) }
    }

    fun setVolumeLevelerEnabled(enabled: Boolean, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { it.copy(volumeLevelerEnabled = enabled) }
    }

    fun setVolumeLevelerStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { it.copy(volumeLevelerStrength = clamped) }
    }

    fun setDialogueEnhancerEnabled(enabled: Boolean, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { it.copy(dialogueEnhancerEnabled = enabled) }
    }

    fun setDialogueClarityStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { it.copy(dialogueClarityStrength = clamped) }
    }

    fun setCleanQualityBoostDb(boostDb: Float, context: Context? = null) {
        val clamped = boostDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB)
        applyConfigUpdate(context ?: appContext) { it.copy(cleanQualityBoostDb = clamped) }
    }

    fun setHiResClarityEnhancerEnabled(enabled: Boolean, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { it.copy(hiResClarityEnhancerEnabled = enabled) }
    }

    fun setAutoPreampHeadroom(enabled: Boolean, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { it.copy(autoPreampHeadroom = enabled) }
    }

    fun setSessionRoutingMode(mode: SessionRoutingMode, context: Context? = null) {
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(
                sessionRoutingMode = mode,
                compatibilityModeSession0 = true
            )
        }
    }

    fun wakeAudioHalNow() {
        activeServiceBridge?.wakeAudioHalNow()
    }

    fun setCustomEqBand(bandIndex: Int, gainDb: Float, context: Context? = null) {
        val bandCount = ArmacoFrequencyBands.FREQUENCIES_HZ.size
        if (bandIndex !in 0 until bandCount) return
        val clamped = gainDb.coerceIn(-6f, 6f)
        applyConfigUpdate(context ?: appContext) { current ->
            val next = MutableList(bandCount) { i -> current.customEqOffsetsDb.getOrElse(i) { 0f } }
            next[bandIndex] = clamped
            current.copy(customEqOffsetsDb = next)
        }
    }

    fun resetCustomEq(context: Context? = null) {
        val bandCount = ArmacoFrequencyBands.FREQUENCIES_HZ.size
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(customEqOffsetsDb = List(bandCount) { 0f })
        }
    }

    fun setCompatibilityMode(context: Context, enabled: Boolean) {
        applyConfigUpdate(context.applicationContext) { current ->
            current.copy(compatibilityModeSession0 = enabled)
        }
    }

    fun setAutoDeviceTuning(context: Context, enabled: Boolean) {
        applyConfigUpdate(context.applicationContext) { current ->
            current.copy(autoDeviceTuning = enabled)
        }
    }

    /**
     * Reads the user-configured preset bound to [device] from Studio Hub's Audio Output Routing tab.
     */
    internal fun getSavedRoutePreset(context: Context, device: AudioOutputDevice): ArmacoPreset? {
        return try {
            val prefs = context.applicationContext.getSharedPreferences(ROUTE_PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.contains(device.routePrefKey)) return null
            val raw = prefs.getString(device.routePrefKey, null) ?: return null
            ArmacoPreset.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        } catch (_: Throwable) {
            null
        }
    }

    fun hasDumpPermission(context: Context): Boolean {
        return try {
            ContextCompat.checkSelfPermission(
                context.applicationContext,
                Manifest.permission.DUMP
            ) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshDumpPermissionStatus(context: Context): Boolean {
        val granted = hasDumpPermission(context)
        _state.update { it.copy(hasDumpPermission = granted) }
        if (granted) {
            activeServiceBridge?.refreshDumpDiscovery()
        }
        return granted
    }

    fun getAdbDumpCommand(context: Context): String {
        return "adb shell pm grant ${context.packageName} android.permission.DUMP"
    }

    fun isPersistedEnabled(context: Context): Boolean {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
        } catch (_: Throwable) {
            false
        }
    }

    internal fun currentConfig(context: Context): SystemArmacoConfig {
        if (appContext == null) {
            initialize(context)
        }
        return _state.value.config
    }

    internal fun attachServiceBridge(bridge: ServiceBridge) {
        activeServiceBridge = bridge
    }

    internal fun detachServiceBridge(bridge: ServiceBridge) {
        if (activeServiceBridge === bridge) {
            activeServiceBridge = null
        }
    }

    internal fun recordSessionBroadcast(action: String, sessionId: Int, packageName: String?) {
        if (sessionId <= 0) return
        when (action) {
            AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                rememberedSessions[sessionId] = packageName?.takeIf { it.isNotBlank() } ?: "media.session.$sessionId"
            }
            AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                rememberedSessions.remove(sessionId)
            }
        }
    }

    internal fun snapshotRememberedSessions(): Map<Int, String> = HashMap(rememberedSessions)

    internal fun dispatchSessionBroadcast(action: String, sessionId: Int, packageName: String?): Boolean {
        recordSessionBroadcast(action, sessionId, packageName)
        val bridge = activeServiceBridge ?: return false
        bridge.onExternalSessionBroadcast(action, sessionId, packageName)
        return true
    }

    internal fun updateServiceTelemetry(transform: (SystemArmacoState) -> SystemArmacoState) {
        _state.update(transform)
    }

    private fun syncQuickSettingsTiles(context: Context) {
        runCatching { MgArmacoTileService.requestSync(context) }
        runCatching { MgArmacoPresetTileService.requestSync(context) }
    }

    private fun applyConfigUpdate(
        context: Context?,
        transform: (SystemArmacoConfig) -> SystemArmacoConfig
    ) {
        val ctx = context?.applicationContext ?: appContext
        if (ctx != null && appContext == null) {
            appContext = ctx
        }
        val updated = transform(_state.value.config)
        _state.update { it.copy(config = updated) }
        if (ctx != null) {
            persistConfig(ctx, updated)
        }
        activeServiceBridge?.onConfigChanged(updated)
    }

    private fun persistConfig(context: Context, config: SystemArmacoConfig) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_CONFIG_VERSION, CURRENT_CONFIG_VERSION)
                .putString(KEY_PRESET, config.preset.name)
                .putString(KEY_SIGNATURE_PROFILE, config.signatureProfile.name)
                .putBoolean(KEY_SURROUND_ENABLED, config.surroundVirtualizerEnabled)
                .putInt(KEY_VIRTUALIZER, config.virtualizerStrength)
                .putInt(KEY_BASS_BOOST, config.bassBoostStrength)
                .putBoolean(KEY_VOLUME_LEVELER_ENABLED, config.volumeLevelerEnabled)
                .putInt(KEY_VOLUME_LEVELER, config.volumeLevelerStrength)
                .putBoolean(KEY_DIALOGUE_ENABLED, config.dialogueEnhancerEnabled)
                .putInt(KEY_DIALOGUE_CLARITY, config.dialogueClarityStrength)
                .putFloat(KEY_CLEAN_QUALITY_BOOST_DB, config.cleanQualityBoostDb)
                .putBoolean(KEY_HIRES_CLARITY_ENABLED, config.hiResClarityEnhancerEnabled)
                .putBoolean(KEY_COMPAT_SESSION0, config.compatibilityModeSession0)
                .putString(KEY_SESSION_ROUTING_MODE, config.sessionRoutingMode.name)
                .putBoolean(KEY_AUTO_DEVICE_TUNING, config.autoDeviceTuning)
                .putBoolean(KEY_AUTO_PREAMP_HEADROOM, config.autoPreampHeadroom)
                .putString(
                    KEY_CUSTOM_EQ_CSV,
                    config.customEqOffsetsDb.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }
                )
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed persisting SystemArmacoConfig: ${t.message}")
        }
    }

    private fun parseCustomEqCsv(raw: String?): List<Float> {
        val count = ArmacoFrequencyBands.FREQUENCIES_HZ.size
        if (raw.isNullOrBlank()) return List(count) { 0f }
        val parts = raw.split(",")
        return List(count) { i ->
            parts.getOrNull(i)?.trim()?.toFloatOrNull()?.coerceIn(-6f, 6f) ?: 0f
        }
    }

    private fun persistEnabled(context: Context, enabled: Boolean) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed persisting enabled flag: ${t.message}")
        }
    }

    internal fun supportsDynamicsProcessing(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
}
