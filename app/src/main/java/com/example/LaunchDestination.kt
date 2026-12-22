package com.example

import android.content.Intent

/**
 * Type-safe representation of TigerBeats Studio's multi-launcher entry points.
 *
 * Note on namespace vs applicationId:
 * This project uses `namespace = "com.example"` and `applicationId = "com.aistudio.tigerbeats.armaco"`.
 * AGP expands leading-dot manifest component names against `namespace`, so aliases resolve to:
 * - `com.example.BrowserLauncherAlias`
 * - `com.example.YouTubeLauncherAlias`
 */
enum class LaunchDestination(
    val componentClassName: String,
    val initialUrl: String?,
    val isToggleable: Boolean
) {
    /** Primary default entry point (`MainActivity`) — always active and never disabled. */
    DEFAULT(
        componentClassName = "com.example.MainActivity",
        initialUrl = null,
        isToggleable = false
    ),

    /** Dedicated built-in web browser entry point (`.BrowserLauncherAlias`). */
    BROWSER(
        componentClassName = "com.example.BrowserLauncherAlias",
        initialUrl = "https://www.google.com/",
        isToggleable = true
    ),

    /** Dedicated ad-free YouTube mode entry point (`.YouTubeLauncherAlias`). */
    YOUTUBE(
        componentClassName = "com.example.YouTubeLauncherAlias",
        initialUrl = "https://m.youtube.com/",
        isToggleable = true
    );

    companion object {
        const val BROWSER_ALIAS_CLASS_NAME = "com.example.BrowserLauncherAlias"
        const val YOUTUBE_ALIAS_CLASS_NAME = "com.example.YouTubeLauncherAlias"

        /**
         * Resolves which home-screen icon launched [intent].
         * Falls back to [DEFAULT] when the component is null or unrecognized.
         */
        fun fromIntent(intent: Intent?): LaunchDestination {
            val className = intent?.component?.className ?: return DEFAULT
            return when {
                className == BROWSER_ALIAS_CLASS_NAME ||
                    className.endsWith(".BrowserLauncherAlias") -> BROWSER
                className == YOUTUBE_ALIAS_CLASS_NAME ||
                    className.endsWith(".YouTubeLauncherAlias") -> YOUTUBE
                else -> DEFAULT
            }
        }
    }
}
