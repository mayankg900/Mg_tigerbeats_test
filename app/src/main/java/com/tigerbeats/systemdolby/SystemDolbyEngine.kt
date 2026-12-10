package com.tigerbeats.systemdolby

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Single public entry point for controlling whole-device Dolby-style audio enhancement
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
    private const val KEY_ENABLED = "dolby_enabled"
    private const val KEY_PRESET = "dolby_preset"
    private const val KEY_VIRTUALIZER = "dolby_virtualizer_strength"
    private const val KEY_BASS_BOOST = "dolby_bass_boost_strength"
    private const val KEY_COMPAT_SESSION0 = "dolby_compat_session0"
    private const val KEY_AUTO_DEVICE_TUNING = "dolby_auto_device_tuning"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeServiceBridge: ServiceBridge? = null

    private val _state = MutableStateFlow(SystemDolbyState())

    /** Live reactive telemetry for UI controls or badges. */
    val state: StateFlow<SystemDolbyState> = _state.asStateFlow()

    internal interface ServiceBridge {
        fun onConfigChanged(config: SystemDolbyConfig)
        fun onEnabledChanged(enabled: Boolean)
        fun onExternalSessionBroadcast(action: String, sessionId: Int, packageName: String?)
        fun refreshDumpDiscovery()
    }

    /**
     * Loads persisted settings into [state] without starting the background service.
     * Safe to call multiple times.
     */
    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val preset = DolbyPreset.fromNameOrDefault(prefs.getString(KEY_PRESET, DolbyPreset.CINEMA_3D.name))
        val config = SystemDolbyConfig(
            preset = preset,
            virtualizerStrength = prefs.getInt(KEY_VIRTUALIZER, preset.defaultVirtualizerStrength).coerceIn(0, 1000),
            bassBoostStrength = prefs.getInt(KEY_BASS_BOOST, preset.defaultBassBoostStrength).coerceIn(0, 1000),
            compatibilityModeSession0 = prefs.getBoolean(KEY_COMPAT_SESSION0, false),
            autoDeviceTuning = prefs.getBoolean(KEY_AUTO_DEVICE_TUNING, true)
        )
        val dumpGranted = hasDumpPermission(ctx)
        _state.update { current ->
            current.copy(
                config = config,
                hasDumpPermission = dumpGranted
            )
        }
    }

    /**
     * Starts the whole-device Dolby enhancement foreground service and enables live processing.
     */
    fun start(context: Context) {
        val ctx = context.applicationContext
        initialize(ctx)
        persistEnabled(ctx, true)
        _state.update { it.copy(isEnabled = true, lastError = null) }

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
                activeSessionCount = 0,
                activePackages = emptyList(),
                session0Attached = false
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
        _state.update { it.copy(isEnabled = enabled) }
        val bridge = activeServiceBridge
        if (bridge != null) {
            bridge.onEnabledChanged(enabled)
        } else if (enabled) {
            start(ctx)
        }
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
                bassBoostStrength = preset.defaultBassBoostStrength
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
     * Adjusts 3D Spatial Virtualizer intensity (`0..1000`).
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
     * Enables or disables Compatibility Mode (Global Output Mix Session 0 fallback) for apps
     * that do not broadcast `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`.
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
     * Returns true if the user's persisted preference has System Dolby turned on.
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

    internal fun dispatchSessionBroadcast(action: String, sessionId: Int, packageName: String?): Boolean {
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
                .putString(KEY_PRESET, config.preset.name)
                .putInt(KEY_VIRTUALIZER, config.virtualizerStrength)
                .putInt(KEY_BASS_BOOST, config.bassBoostStrength)
                .putBoolean(KEY_COMPAT_SESSION0, config.compatibilityModeSession0)
                .putBoolean(KEY_AUTO_DEVICE_TUNING, config.autoDeviceTuning)
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed persisting SystemDolbyConfig: ${t.message}")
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
