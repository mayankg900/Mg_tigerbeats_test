package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SealReVancedPoTokenTest {

    @Test
    fun `PoTokenManager extracts pot from googlevideo URLs, persists with TTL, and builds yt-dlp extractor-args`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        PoTokenManager.clear(ctx)
        assertFalse(PoTokenManager.getCached(ctx).hasPoToken)

        val samplePot = "MnQ1234567890abcdefghijklmnopqrstuvwxyzABCDEF=="
        val streamUrl = "https://rr2.googlevideo.com/videoplayback?itag=140&pot=$samplePot&clen=4096000"
        assertEquals(samplePot, PoTokenManager.extractPotFromUrl(streamUrl))

        PoTokenManager.harvestFromStreamUrl(ctx, streamUrl)
        PoTokenManager.harvestFromWebPage(ctx, null, "CgtCUSTOMVISITOR12345")

        val cached = PoTokenManager.getCached(ctx)
        assertTrue(cached.hasPoToken)
        assertTrue(cached.hasVisitorData)
        assertTrue(cached.isFresh())
        assertEquals(samplePot, cached.poToken)
        assertEquals("CgtCUSTOMVISITOR12345", cached.visitorData)

        val extractorArgs = PoTokenManager.buildYtDlpExtractorArgs(cached)
        assertTrue(extractorArgs.startsWith("youtube:"))
        assertTrue(extractorArgs.contains("po_token=web+$samplePot,mweb+$samplePot"))
        assertTrue(extractorArgs.contains("visitor_data=CgtCUSTOMVISITOR12345"))

        // Expired token falls back to client cascade without stale po_token
        val expiredTime = cached.updatedAtMs + (7L * 60L * 60L * 1000L)
        val fallbackArgs = PoTokenManager.buildYtDlpExtractorArgs(cached, nowMs = expiredTime)
        assertFalse(fallbackArgs.contains("po_token="))
        assertTrue(fallbackArgs.contains("android_vr"))
    }

    @Test
    fun `SealYtDlpEngine builds valid MP3, MP4, PO Token, and proxy yt-dlp command specs`() {
        val bundle = PoTokenManager.TokenBundle(
            poToken = "MnQ_VALID_PO_TOKEN_STRING_99999999999999",
            visitorData = "CgtVISITOR98765",
            source = "test",
            updatedAtMs = System.currentTimeMillis(),
            isManual = false
        )

        val mp3Spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = bundle,
            proxyUrl = "http://127.0.0.1:8080",
            ffmpegAvailable = true
        )
        assertNotNull(mp3Spec.extractorArgs)
        assertTrue(mp3Spec.extractorArgs!!.contains("po_token=web+MnQ_VALID_PO_TOKEN_STRING_99999999999999"))
        assertTrue(mp3Spec.options.any { it.first == "--audio-format" && it.second == "mp3" })
        assertTrue(mp3Spec.options.any { it.first == "--audio-quality" && it.second == "320K" })
        assertTrue(mp3Spec.options.any { it.first == "--proxy" && it.second == "http://127.0.0.1:8080" })

        val mp4Spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 1080,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = bundle,
            ffmpegAvailable = true
        )
        assertTrue(mp4Spec.formatSelector.contains("height<=1080"))
        assertTrue(mp4Spec.options.any { it.first == "--merge-output-format" && it.second == "mp4" })

        // Non-YouTube sites (SoundCloud / TikTok) omit YouTube-only extractor args
        val scSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://soundcloud.com/artist/track",
            wantVideo = false,
            quality = 192,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = bundle,
            ffmpegAvailable = true
        )
        assertNull(scSpec.extractorArgs)
    }

    @Test
    fun `ReVancedEngine parses SponsorBlock segments, finds skips, formats Return Dislikes, and persists toggles`() {
        val sbJson = """
            [
              { "category": "sponsor", "segment": [12.5, 44.0] },
              { "category": "music_offtopic", "segment": [0.0, 9.2] }
            ]
        """.trimIndent()
        val segments = ReVancedEngine.parseSponsorBlockJson(sbJson)
        assertEquals(2, segments.size)
        assertEquals("music_offtopic", segments[0].category)
        assertEquals("sponsor", segments[1].category)

        val skippedIntro = ReVancedEngine.findSegmentToSkip(segments, 3.0, audioOnly = true)
        assertNotNull(skippedIntro)
        assertEquals(9.2, skippedIntro!!.endSec, 0.01)

        val skippedSponsor = ReVancedEngine.findSegmentToSkip(segments, 20.0, audioOnly = false)
        assertNotNull(skippedSponsor)
        assertEquals("Sponsor", skippedSponsor!!.displayLabel())

        assertNull(ReVancedEngine.findSegmentToSkip(segments, 60.0, audioOnly = false))

        val ryd = ReVancedEngine.parseReturnDislikeJson("""{"likes":120000,"dislikes":14520}""")
        assertNotNull(ryd)
        assertEquals("14.5K", ryd!!.formattedDislikes)
        assertEquals("1.3M", ReVancedEngine.formatCompactCount(1_300_000L))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val updated = ReVancedEngine.updateSettings(ctx) {
            it.copy(hideShortsEnabled = true, skipSilenceEnabled = true, preferYtDlpEngine = true, loudnessBoostDb = 6)
        }
        assertTrue(updated.hideShortsEnabled)
        assertTrue(updated.skipSilenceEnabled)
        assertTrue(updated.preferYtDlpEngine)
        assertEquals(6, updated.loudnessBoostDb)
        assertEquals(updated, ReVancedEngine.getSettings(ctx))
    }

    @Test
    fun `ListeningEffects LoudnessEnhancer respects EarGuard safety ceiling`() {
        assertEquals(0, ListeningEffects.computeLoudnessGainMb(0, earGuardEnabled = false))
        assertEquals(900, ListeningEffects.computeLoudnessGainMb(9, earGuardEnabled = false))
        assertEquals(900, ListeningEffects.computeLoudnessGainMb(15, earGuardEnabled = false))
        // EarGuard safely caps hardware loudness boost to +4 dB (400 mB)
        assertEquals(400, ListeningEffects.computeLoudnessGainMb(9, earGuardEnabled = true))
        assertEquals(300, ListeningEffects.computeLoudnessGainMb(3, earGuardEnabled = true))
    }

    @Test
    fun `ArmacoPlaybackService with Media3 ExoPlayer initializes cleanly`() {
        val controller = Robolectric.buildService(ArmacoPlaybackService::class.java).create()
        val service = controller.get()
        assertNotNull(service)
        controller.destroy()
    }
}
