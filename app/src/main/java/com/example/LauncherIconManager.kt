package com.example

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Snapshot of current OS-reported launcher alias visibility states.
 */
data class LauncherIconState(
    val isBrowserEnabled: Boolean,
    val isYouTubeEnabled: Boolean
)

/**
 * Clean, single-source-of-truth manager for enabling/disabling optional launcher icon aliases.
 *
 * Critical Android behaviors:
 * - Always passes [PackageManager.DONT_KILL_APP] to prevent the OS from killing this process
 *   while the user toggles switches inside Settings.
 * - Always reads directly from [PackageManager.getComponentEnabledSetting] rather than caching
 *   flags in SharedPreferences, guaranteeing the UI matches real OS state after backups/updates.
 * - OEM launchers (Pixel Launcher, Samsung One UI, MIUI/HyperOS) refresh their icon cache
 *   asynchronously via LauncherApps callbacks; expect a 1–2 second delay before icons appear/vanish.
 */
class LauncherIconManager(context: Context) {

    private val appContext: Context = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager

    /** Returns the [ComponentName] matching the merged manifest component for [destination]. */
    fun componentNameFor(destination: LaunchDestination): ComponentName {
        return ComponentName(appContext.packageName, destination.componentClassName)
    }

    /**
     * Reads the live enabled state straight from [PackageManager].
     * When [PackageManager.COMPONENT_ENABLED_STATE_DEFAULT] is returned, falls back to the
     * manifest default (`true` for [LaunchDestination.DEFAULT], `false` for optional aliases).
     */
    fun isEnabled(destination: LaunchDestination): Boolean {
        if (!destination.isToggleable) return true
        return when (packageManager.getComponentEnabledSetting(componentNameFor(destination))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> false // Manifest declares android:enabled="false" on both aliases
        }
    }

    /** Returns an immutable snapshot of both toggleable launcher icon states. */
    fun getSnapshot(): LauncherIconState {
        return LauncherIconState(
            isBrowserEnabled = isEnabled(LaunchDestination.BROWSER),
            isYouTubeEnabled = isEnabled(LaunchDestination.YOUTUBE)
        )
    }

    /**
     * Updates the enabled state of a toggleable launcher icon alias without killing the app.
     *
     * Refuses to modify [LaunchDestination.DEFAULT] so users can never hide their primary
     * app entry point and get locked out.
     *
     * @return `true` if the OS state update succeeded, `false` if rejected or unsupported.
     */
    fun setEnabled(destination: LaunchDestination, enabled: Boolean): Boolean {
        if (!destination.isToggleable) return false
        val targetState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        return try {
            // DONT_KILL_APP prevents immediate process termination on toggle; the home screen
            // launcher observes the component change asynchronously (typically 1–2s on OEM skins).
            packageManager.setComponentEnabledSetting(
                componentNameFor(destination),
                targetState,
                PackageManager.DONT_KILL_APP
            )
            true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** Enables or hides both Browser and YouTube launcher icons independently in one step. */
    fun setBothEnabled(enabled: Boolean): Pair<Boolean, Boolean> {
        val browserOk = setEnabled(LaunchDestination.BROWSER, enabled)
        val youtubeOk = setEnabled(LaunchDestination.YOUTUBE, enabled)
        return browserOk to youtubeOk
    }
}
