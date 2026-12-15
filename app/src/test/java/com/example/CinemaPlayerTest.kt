package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.cinema.CinemaAspectMode
import com.example.cinema.CinemaLibraryStore
import com.example.cinema.CinemaMath
import com.example.cinema.CinemaPlayerActivity
import com.example.cinema.CinemaVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CinemaPlayerTest {

    @Test
    fun `cinema math formats timecodes deltas and file sizes accurately`() {
        assertEquals("00:00", CinemaMath.formatTimecode(0L))
        assertEquals("01:05", CinemaMath.formatTimecode(65_000L))
        assertEquals("1:02:03", CinemaMath.formatTimecode(3_723_000L))
        assertEquals("+10s", CinemaMath.formatSignedDelta(10_000L))
        assertEquals("-1:30", CinemaMath.formatSignedDelta(-90_000L))
        assertEquals("1.5 MB", CinemaMath.formatFileSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.00 GB", CinemaMath.formatFileSize(2L * 1024L * 1024L * 1024L))
    }

    @Test
    fun `gesture brightness and unified volume boost math stay within safe bounds`() {
        assertEquals(1.0f, CinemaMath.applyBrightnessDelta(0.8f, 0.5f), 0.001f)
        assertEquals(0.01f, CinemaMath.applyBrightnessDelta(0.1f, -0.5f), 0.001f)

        val boosted = CinemaMath.applyUnifiedVolumeDelta(100, 0.5f)
        assertTrue(boosted in 150..200)
        assertEquals(0, CinemaMath.applyUnifiedVolumeDelta(20, -1.0f))

        val (sysNormal, gainNormal) = CinemaMath.splitUnifiedVolume(50, 16)
        assertEquals(8, sysNormal)
        assertEquals(0, gainNormal)

        val (sysBoost, gainBoost) = CinemaMath.splitUnifiedVolume(160, 16)
        assertEquals(16, sysBoost)
        assertEquals(600, gainBoost)
    }

    @Test
    fun `frame step ab loop and aspect ratio box calculations work for all modes`() {
        assertEquals(17L, CinemaMath.frameStepMs(60f))
        assertEquals(42L, CinemaMath.frameStepMs(24f))
        assertEquals(33L, CinemaMath.frameStepMs(0f))

        assertFalse(CinemaMath.shouldLoopBackToA(5_000L, 1_000L, 6_000L))
        assertTrue(CinemaMath.shouldLoopBackToA(6_000L, 1_000L, 6_000L))
        assertFalse(CinemaMath.shouldLoopBackToA(5_000L, null, 6_000L))

        val (fitW, fitH) = CinemaMath.computeSurfaceBox(1080f, 1920f, 1920, 1080, CinemaAspectMode.FIT)
        assertEquals(1080f, fitW, 1f)
        assertEquals(607.5f, fitH, 1f)

        val (fillW, fillH) = CinemaMath.computeSurfaceBox(1080f, 1920f, 1920, 1080, CinemaAspectMode.FILL)
        assertEquals(1920f, fillH, 1f)
        assertTrue(fillW > 3000f)

        val (stretchW, stretchH) = CinemaMath.computeSurfaceBox(1080f, 1920f, 1920, 1080, CinemaAspectMode.STRETCH)
        assertEquals(1080f, stretchW, 0.1f)
        assertEquals(1920f, stretchH, 0.1f)
    }

    @Test
    fun `external srt and vtt subtitle parsing supports html stripping and sync delay`() {
        assertEquals("application/x-subrip", CinemaMath.detectSubtitleMimeType("movie.srt"))
        assertEquals("text/vtt", CinemaMath.detectSubtitleMimeType("movie.vtt"))
        assertEquals("text/x-ssa", CinemaMath.detectSubtitleMimeType("anime.ass"))

        val sampleSrt = """
            1
            00:00:01,000 --> 00:00:03,500
            <i>Welcome to</i> <b>Liquid Cinema</b>

            2
            00:00:05,000 --> 00:00:07,000
            Second line
        """.trimIndent()

        val cues = CinemaMath.parseSrtOrVtt(sampleSrt)
        assertEquals(2, cues.size)
        assertEquals("Welcome to Liquid Cinema", CinemaMath.findActiveCueText(cues, 2_000L, 0L))
        // With +1000ms subtitle delay, cue 1 (1s..3.5s) appears at 2s..4.5s
        assertEquals("", CinemaMath.findActiveCueText(cues, 1_500L, 1_000L))
        assertEquals("Welcome to Liquid Cinema", CinemaMath.findActiveCueText(cues, 4_000L, 1_000L))
    }

    @Test
    fun `cinema library store persists watch history resets completed videos and saves prefs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri1 = "content://media/video/101"
        val uri2 = "content://media/video/102"

        CinemaLibraryStore.saveWatchProgress(
            context,
            CinemaVideoItem(uri = uri1, title = "Clip One", durationMs = 100_000L, positionMs = 42_000L, resolutionLabel = "1080p")
        )
        assertEquals(42_000L, CinemaLibraryStore.getSavedPosition(context, uri1))

        // Completed (>95%) video resets saved resume point cleanly to 0
        CinemaLibraryStore.saveWatchProgress(
            context,
            CinemaVideoItem(uri = uri2, title = "Clip Done", durationMs = 100_000L, positionMs = 97_000L)
        )
        assertEquals(0L, CinemaLibraryStore.getSavedPosition(context, uri2))

        val afterRemove = CinemaLibraryStore.removeFromHistory(context, uri1)
        assertTrue(afterRemove.none { it.uri == uri1 })

        CinemaLibraryStore.savePreferredAspect(context, CinemaAspectMode.FILL)
        assertEquals(CinemaAspectMode.FILL, CinemaLibraryStore.loadPreferredAspect(context))

        CinemaLibraryStore.savePreferredSpeed(context, 1.5f)
        assertEquals(1.5f, CinemaLibraryStore.loadPreferredSpeed(context), 0.001f)

        CinemaLibraryStore.saveSubtitleScale(context, 1.25f)
        assertEquals(1.25f, CinemaLibraryStore.loadSubtitleScale(context), 0.001f)
    }

    @Test
    fun `cinema player activity label and video view intent resolve in manifest`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Liquid Cinema", context.getString(R.string.cinema_player_label))

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://example/demo.mp4"), "video/mp4")
            setPackage(context.packageName)
        }
        val resolved = context.packageManager.resolveActivity(viewIntent, 0)
        assertNotNull("Expected CinemaPlayerActivity to resolve video/mp4 VIEW intents", resolved)
        assertEquals(CinemaPlayerActivity::class.java.name, resolved?.activityInfo?.name)
    }

    @Test
    fun `inbuilt browser allows safe websites while blocking risky phishing and driveby sites`() {
        assertTrue(YouTubeActivity.isSafeHttpsUrl("https://en.wikipedia.org/wiki/Music"))
        assertTrue(YouTubeActivity.isSafeHttpsUrl("https://github.com/trending"))
        assertFalse(UBlockLiteEngine.evaluateRiskySite("https://en.wikipedia.org/wiki/Music").blocked)
        assertFalse(UBlockLiteEngine.evaluateRiskySite("https://github.com/trending").blocked)

        assertTrue(UBlockLiteEngine.evaluateRiskySite("https://popads.net/promo").blocked)
        assertTrue(UBlockLiteEngine.evaluateRiskySite("https://coinhive.com/miner.js").blocked)
        assertTrue(UBlockLiteEngine.evaluateRiskySite("https://xn--pple-43d.com/login").blocked)
        assertTrue(UBlockLiteEngine.evaluateRiskySite("https://198.51.100.12/login").blocked)
        assertTrue(UBlockLiteEngine.evaluateRiskySite("https://files.example.org/payload.apk").blocked)
        assertFalse(YouTubeActivity.isSafeHttpsUrl("javascript:alert(1)"))
        assertFalse(YouTubeActivity.isSafeHttpsUrl("http://127.0.0.1/admin"))
    }

    @Test
    fun `address bar resolves domains web searches and regional google auth urls cleanly`() {
        assertEquals("https://wikipedia.org", YouTubeActivity.resolveAddressBarInput("wikipedia.org"))
        assertEquals("https://github.com/android", YouTubeActivity.resolveAddressBarInput("github.com/android"))
        assertEquals("https://example.com/news", YouTubeActivity.resolveAddressBarInput("http://example.com/news"))
        assertEquals(
            "https://m.youtube.com/results?search_query=lofi%20beats",
            YouTubeActivity.resolveAddressBarInput("lofi beats", preferYouTubeSearch = true)
        )
        assertEquals(
            "https://www.google.com/search?q=android%20news",
            YouTubeActivity.resolveAddressBarInput("android news", preferYouTubeSearch = false)
        )
        assertEquals(
            "https://www.google.com/search?q=weather%20today",
            YouTubeActivity.resolveAddressBarInput("g weather today", preferYouTubeSearch = true)
        )

        // Regional & YouTube auth domains used on real phones must bypass blockers and preserve OAuth params
        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://accounts.google.co.in/ServiceLogin?hl=en"))
        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://accounts.google.co.uk/v3/signin"))
        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://consent.google.com/m?continue=https://m.youtube.com"))
        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://m.youtube.com/signin?action_handle_signin=true"))
        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://accounts.youtube.com/accounts/SetSID?si=abc123"))
        assertTrue(YouTubeActivity.isYouTubeOrGoogleDomain("https://m.youtube.com/watch?v=abc"))
        assertTrue(YouTubeActivity.isYouTubeOrGoogleDomain("https://accounts.google.co.in/CheckCookie"))

        val authUrl = "https://accounts.google.co.in/ServiceLogin?si=token123&hl=en"
        assertEquals(authUrl, UBlockLiteEngine.stripTrackingParams(authUrl))

        val normalUrl = "https://example.org/article?id=42&utm_source=twitter&fbclid=xyz"
        assertEquals("https://example.org/article?id=42", UBlockLiteEngine.stripTrackingParams(normalUrl))

        // Real-device Credential Manager signature/config aborts (or instant <1.2s rejections)
        // trigger browser OAuth fallback, while genuine user dismissals stay cancelled.
        assertTrue(FirebaseAuthManager.shouldFallbackAfterCancellation("[28436] Caller has been temporarily blocked"))
        assertTrue(FirebaseAuthManager.shouldFallbackAfterCancellation("16: Cannot find a matching credential"))
        assertTrue(FirebaseAuthManager.shouldFallbackAfterCancellation("DEVELOPER_ERROR [10]"))
        assertTrue(FirebaseAuthManager.shouldFallbackAfterCancellation("activity is cancelled by the user.", elapsedMs = 250L))
        assertTrue(FirebaseAuthManager.shouldFallbackAfterCancellation(null, elapsedMs = 100L))
        assertFalse(FirebaseAuthManager.shouldFallbackAfterCancellation("activity is cancelled by the user.", elapsedMs = 2500L))
        assertFalse(FirebaseAuthManager.shouldFallbackAfterCancellation("activity is cancelled by the user."))
        assertFalse(FirebaseAuthManager.shouldFallbackAfterCancellation(null))
    }
}
