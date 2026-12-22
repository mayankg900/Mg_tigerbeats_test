package com.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Dedicated zero-flicker trampoline Activity for `.BrowserLauncherAlias`.
 *
 * Why separate from MainActivity:
 * - On Android launchers (Pixel, Samsung One UI, MIUI/HyperOS), two `<activity-alias>`
 *   entries targeting the same `MainActivity` with different taskAffinities can conflict,
 *   preventing both Browser and YouTube icons from appearing simultaneously or causing
 *   Browser icon taps to jump into the Studio/YouTube task.
 * - Giving each optional launcher icon its own dedicated target Activity guarantees both
 *   icons can be enabled at the same time and open their exact destination directly.
 */
class BrowserLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val browserIntent = Intent(this, YouTubeActivity::class.java).apply {
            putExtra(YouTubeActivity.EXTRA_INITIAL_URL, LaunchDestination.BROWSER.initialUrl)
            putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        startActivity(browserIntent)
        finish()
    }
}

/**
 * Dedicated zero-flicker trampoline Activity for `.YouTubeLauncherAlias`.
 */
class YouTubeLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val youtubeIntent = Intent(this, YouTubeActivity::class.java).apply {
            putExtra(YouTubeActivity.EXTRA_INITIAL_URL, LaunchDestination.YOUTUBE.initialUrl)
            putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, false)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        startActivity(youtubeIntent)
        finish()
    }
}
