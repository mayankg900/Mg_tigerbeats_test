package com.example

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.N_MR1])
class Android71CompatTest {

    @Test
    fun `areAnimatorsEnabledCompat uses Settings Global fallback on Android 7_1`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(Build.VERSION_CODES.N_MR1, Build.VERSION.SDK_INT)

        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f
        )
        assertTrue(areAnimatorsEnabledCompat(context))

        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            0.0f
        )
        assertFalse(areAnimatorsEnabledCompat(context))
    }

    @Test
    fun `KhammaGhaniLaunchOverlay initializes and updates progress on Android 7_1 without NoSuchMethodError`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val spec = LiquidThemePalette.forContext(context)
        val overlay = KhammaGhaniLaunchOverlay(
            context = context,
            themeSpec = spec,
            onSkipRequested = {},
            onRetryRequested = {}
        )
        try {
            overlay.updateLoadProgress(12, "Loading TigerBeats Studio…")
            overlay.updateLoadProgress(68, "Starting Audio Engine…")
            overlay.updateLoadProgress(100, "Ready")
            assertNotNull(overlay)
        } finally {
            overlay.cancelAndCleanup()
        }
    }

    @Test
    fun `ArmacoPlaybackService and BackgroundPlayCardService create and destroy cleanly on Android 7_1`() {
        val playbackController = Robolectric.buildService(ArmacoPlaybackService::class.java)
        val playbackService = playbackController.create().get()
        assertNotNull(playbackService)
        playbackController.destroy()

        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        val cardController = Robolectric.buildService(BackgroundPlayCardService::class.java)
        val cardService = cardController.create().get()
        assertNotNull(cardService)
        cardController.destroy()
    }
}
