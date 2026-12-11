package com.tigerbeats.systemdolby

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
 * Single public entry point for controlling whole-device MGarmac-o 3D audio enhancement
 * from anywhere inside Tiger Beats without modifying existing player or navigation logic.
 *
 * Quick 2-line usage:
 *   SystemDolbyEngine.start(context)
 *   SystemDolbyEngine.setPreset(DolbyPreset.CINEMA_3D)
 *
 * Stop anytime:
 *   SystemDolbyEngine.stop(context)
 */
object SystemDolbyEngine {

    private const val TAG = "SystemDolbyEngine"
    private const val PREFS_NAME = "tigerbeats_system_dolby_prefs"
    private const val KEY_CONFIG_VERSION = "dolby_config_version"
    private const val CURRENT_CONFIG_VERSION = 2
    private const val KEY_ENABLED = "dolby_enabled"
    private const val KEY_PRESET = "dolby_preset"
    private const val KEY_VIRTUALIZER = "dolby_virtualizer_strength"
    private const val KEY_BASS_BOOST = "dolby_bass_boost_strength"
    private const val KEY_VOLUME_LEVELER = "dolby_volume_leveler_strength"
    private const val KEY_COMPAT_SESSION0 = "dolby_compat_session0"
    private const val KEY_AUTO_DEVICE_TUNING = "dolby_auto_device_tuning"
    private const val KEY_DIALOGUE_CLARITY = "dolby_dialogue_clarity_strength"
    private const val KEY_CUSTOM_EQ_CSV = "dolby_custom_eq_offsets_csv"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeServiceBridge: ServiceBridge? = null

    /**
     * Lightweight in-memory registry of active third-party audio sessions observed even while
     * MGarmac-o was turned off, so flipping ON immediately captures already-playing sessions.
     */
    private val rememberedSessions = ConcurrentHashMap<Int, String>()

    private val _state = MutableStateFlow(SystemDolbyState())

    /** Live reactive telemetry for UI controls or badges. */
    val state: StateFlow<SystemDolbyState> = _state.asStateFlow()

    internal interface ServiceBridge {
        fun onConfigChanged(config: SystemDolbyConfig)
        fun onEnabledChanged(enabled: Boolean)
        fun onCompareBypassChanged(bypass: Boolean)
        fun onExternalSessionBroadcast(action: String, sessionId: Int, packageName: String?)
        fun refreshDumpDiscovery()
    }

    /**
     * Loads persisted settings into [state] without starting the background service.
     * Automatically migrates V1 preferences so Global Mix (Session 0) and Dolby Volume Rise
     * engage immediately out of the box.
     */
    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedVersion = prefs.getInt(KEY_CONFIG_VERSION, 1)
        val preset = DolbyPreset.fromNameOrDefault(prefs.getString(KEY_PRESET, DolbyPreset.CINEMA_3D.name))

        val config = if (savedVersion < CURRENT_CONFIG_VERSION) {
            // One-time upgrade from V1: enable Global Mix (Session 0) by default and calibrate
            // sliders to the new Dolby Rise + 3D Spatial Post-EQ acoustic profile.
            val migrated = SystemDolbyConfig(
                preset = preset,
                virtualizerStrength = preset.defaultVirtualizerStrength,
                bassBoostStrength = preset.defaultBassBoostStrength,
                volumeLevelerStrength = preset.defaultVolumeLevelerStrength,
                compatibilityModeSession0 = true,
                autoDeviceTuning = prefs.getBoolean(KEY_AUTO_DEVICE_TUNING, true)
            )
            persistConfig(ctx, migrated)
            migrated
        } else {
            SystemDolbyConfig(
                preset = preset,
                virtualizerStrength = prefs.getInt(KEY_VIRTUALIZER, preset.defaultVirtualizerStrength).coerceIn(0, 1000),
                bassBoostStrength = prefs.getInt(KEY_BASS_BOOST, preset.defaultBassBoostStrength).coerceIn(0, 1000),
                volumeLevelerStrength = prefs.getInt(KEY_VOLUME_LEVELER, preset.defaultVolumeLevelerStrength).coerceIn(0, 1000),
                compatibilityModeSession0 = prefs.getBoolean(KEY_COMPAT_SESSION0, true),
                autoDeviceTuning = prefs.getBoolean(KEY_AUTO_DEVICE_TUNING, true),
                dialogueClarityStrength = prefs.getInt(KEY_DIALOGUE_CLARITY, 450).coerceIn(0, 1000),
                customEqOffsetsDb = parseCustomEqCsv(prefs.getString(KEY_CUSTOM_EQ_CSV, null))
            )
        }

        val dumpGranted = hasDumpPermission(ctx)
        _state.update { current ->
            current.copy(
                config = config,
                hasDumpPermission = dumpGranted
            )
        }
    }

    /**
     * Starts the whole-device MGarmac-o enhancement foreground service and enables live processing.
     */
    fun start(context: Context) {
        val ctx = context.applicationContext
        initialize(ctx)
        persistEnabled(ctx, true)
        _state.update { it.copy(isEnabled = true, isCompareBypassActive = false, lastError = null) }

        val intent = Intent(ctx, SystemDolbyService::class.java).apply {
            action = SystemDolbyService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(ctx, intent)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start SystemDolbyService: ${t.message}", t)
            _state.update {
                it.copy(
                    isEnabled = false,
                    isServiceRunning = false,
                    isAudioEffectVerifiedActive = false,
                    lastError = "Unable to start background MGarmac-o service: ${t.localizedMessage ?: "OEM restriction"}"
                )
            }
        }
    }

    /**
     * Stops whole-device audio enhancement, cleanly releases all AudioEffect handles,
     * and dismisses the foreground service notification.
     */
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
                activeEngineSummary = "Standby"
            )
        }
        try {
            ctx.stopService(Intent(ctx, SystemDolbyService::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Error stopping SystemDolbyService: ${t.message}")
        }
    }

    /**
     * Convenience toggle: starts the engine if off, or stops it if currently active.
     */
    fun toggle(context: Context) {
        val current = _state.value
        if (current.isServiceRunning && current.isEnabled) {
            stop(context)
        } else {
            start(context)
        }
    }

    /**
     * Temporarily enables or bypasses DSP processing while keeping the foreground service alive.
     */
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
    }

    /**
     * Instant zero-latency A/B Compare bypass so users can hold/toggle to hear
     * Original flat audio vs. MGarmac-o 3D live without tearing down effects.
     */
    fun setCompareBypass(bypass: Boolean) {
        _state.update { it.copy(isCompareBypassActive = bypass) }
        activeServiceBridge?.onCompareBypassChanged(bypass)
    }

    /**
     * Switches the active acoustic preset (e.g., [DolbyPreset.CINEMA_3D], [DolbyPreset.MUSIC_STUDIO],
     * [DolbyPreset.BASS_BEAST], [DolbyPreset.GAMING_3D], [DolbyPreset.VOCAL_CLEAR]) and updates
     * all attached audio sessions in real time.
     */
    fun setPreset(preset: DolbyPreset) {
        applyConfigUpdate(appContext) { current ->
            current.copy(
                preset = preset,
                virtualizerStrength = preset.defaultVirtualizerStrength,
                bassBoostStrength = preset.defaultBassBoostStrength,
                volumeLevelerStrength = preset.defaultVolumeLevelerStrength
            )
        }
    }

    /**
     * Overload accepting an explicit [Context] when calling before [start].
     */
    fun setPreset(context: Context, preset: DolbyPreset) {
        appContext = context.applicationContext
        setPreset(preset)
    }

    /**
     * Adjusts 3D Spatial Surround intensity (`0..1000`), driving both hardware Virtualizer
     * and per-channel L/R complementary Post-EQ spatial decorrelation.
     */
    fun setVirtualizerStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(virtualizerStrength = clamped)
        }
    }

    /**
     * Adjusts Sub-Bass Punch intensity (`0..1000`).
     */
    fun setBassBoostStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(bassBoostStrength = clamped)
        }
    }

    /**
     * Adjusts Dolby Volume Rise / Dynamic Leveler intensity (`0..1000`), controlling MBC makeup lift,
     * zero-clip brickwall limiter rise, and parallel hardware LoudnessEnhancer gain.
     */
    fun setVolumeLevelerStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(volumeLevelerStrength = clamped)
        }
    }

    /**
     * Adjusts Dialogue & Vocal Clarity intensity (`0..1000`), sculpting 1 kHz–4 kHz presence.
     */
    fun setDialogueClarityStrength(strength: Int, context: Context? = null) {
        val clamped = strength.coerceIn(0, 1000)
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(dialogueClarityStrength = clamped)
        }
    }

    /**
     * Adjusts a single band (0..9, 31 Hz..16 kHz) of the user's custom 10-band EQ trim (`-6..+6 dB`).
     */
    fun setCustomEqBand(bandIndex: Int, gainDb: Float, context: Context? = null) {
        val bandCount = DolbyFrequencyBands.FREQUENCIES_HZ.size
        if (bandIndex !in 0 until bandCount) return
        val clamped = gainDb.coerceIn(-6f, 6f)
        applyConfigUpdate(context ?: appContext) { current ->
            val next = MutableList(bandCount) { i -> current.customEqOffsetsDb.getOrElse(i) { 0f } }
            next[bandIndex] = clamped
            current.copy(customEqOffsetsDb = next)
        }
    }

    /**
     * Resets all 10 custom graphic EQ trim bands back to 0 dB flat.
     */
    fun resetCustomEq(context: Context? = null) {
        val bandCount = DolbyFrequencyBands.FREQUENCIES_HZ.size
        applyConfigUpdate(context ?: appContext) { current ->
            current.copy(customEqOffsetsDb = List(bandCount) { 0f })
        }
    }

    /**
     * Enables or disables Global Output Mix (Session 0) mode for whole-device enhancement
     * across YouTube, Spotify, Netflix, Reels, Chrome, and games.
     */
    fun setCompatibilityMode(context: Context, enabled: Boolean) {
        applyConfigUpdate(context.applicationContext) { current ->
            current.copy(compatibilityModeSession0 = enabled)
        }
    }

    /**
     * Enables or disables automatic output-device EQ/Surround compensation for Phone Speakers,
     * Wired Headphones, Bluetooth, and USB DACs.
     */
    fun setAutoDeviceTuning(context: Context, enabled: Boolean) {
        applyConfigUpdate(context.applicationContext) { current ->
            current.copy(autoDeviceTuning = enabled)
        }
    }

    /**
     * Returns true if the optional ADB `android.permission.DUMP` permission has been granted,
     * unlocking deep active-session discovery for stubborn third-party players.
     */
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

    /**
     * Re-checks whether ADB `DUMP` permission was granted and triggers discovery if active.
     */
    fun refreshDumpPermissionStatus(context: Context): Boolean {
        val granted = hasDumpPermission(context)
        _state.update { it.copy(hasDumpPermission = granted) }
        if (granted) {
            activeServiceBridge?.refreshDumpDiscovery()
        }
        return granted
    }

    /**
     * Exact one-line ADB command power users can run on a computer to grant optional DUMP discovery.
     */
    fun getAdbDumpCommand(context: Context): String {
        return "adb shell pm grant ${context.packageName} android.permission.DUMP"
    }

    /**
     * Returns true if the user's persisted preference has MGarmac-o System Audio turned on.
     */
    fun isPersistedEnabled(context: Context): Boolean {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
        } catch (_: Throwable) {
            false
        }
    }

    internal fun currentConfig(context: Context): SystemDolbyConfig {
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

    internal fun updateServiceTelemetry(transform: (SystemDolbyState) -> SystemDolbyState) {
        _state.update(transform)
    }

    private fun applyConfigUpdate(
        context: Context?,
        transform: (SystemDolbyConfig) -> SystemDolbyConfig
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

    private fun persistConfig(context: Context, config: SystemDolbyConfig) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_CONFIG_VERSION, CURRENT_CONFIG_VERSION)
                .putString(KEY_PRESET, config.preset.name)
                .putInt(KEY_VIRTUALIZER, config.virtualizerStrength)
                .putInt(KEY_BASS_BOOST, config.bassBoostStrength)
                .putInt(KEY_VOLUME_LEVELER, config.volumeLevelerStrength)
                .putBoolean(KEY_COMPAT_SESSION0, config.compatibilityModeSession0)
                .putBoolean(KEY_AUTO_DEVICE_TUNING, config.autoDeviceTuning)
                .putInt(KEY_DIALOGUE_CLARITY, config.dialogueClarityStrength)
                .putString(
                    KEY_CUSTOM_EQ_CSV,
                    config.customEqOffsetsDb.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }
                )
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed persisting SystemDolbyConfig: ${t.message}")
        }
    }

    private fun parseCustomEqCsv(raw: String?): List<Float> {
        val count = DolbyFrequencyBands.FREQUENCIES_HZ.size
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
