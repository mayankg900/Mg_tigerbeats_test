package com.example

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LyricsHarshEngineTest {

    @Test
    fun parseTrackQueryCleansMessyBollywoodAndYouTubeTitles() {
        val q1 = LyricsHarshEngine.parseTrackQuery(
            "03_Guzaarish (Full Song) [Official 4K Video] | Ghajini | Javed Ali & Sonu Nigam | T-Series 320kbps.mp3",
            "Local Audio"
        )
        assertEquals("Guzaarish", q1.cleanTitle)
        assertEquals("Ghajini", q1.cleanArtist)
        assertTrue(q1.searchQueries.any { it.contains("Guzaarish", ignoreCase = true) })
        assertFalse(q1.cleanTitle.contains("320kbps", ignoreCase = true))
        assertFalse(q1.cleanTitle.contains("T-Series", ignoreCase = true))

        val q2 = LyricsHarshEngine.parseTrackQuery(
            "Arijit Singh - Tum Hi Ho (Slowed + Reverb) [PagalWorld.com] 8D Audio.m4a",
            "TigerBeats Studio"
        )
        assertEquals("Tum Hi Ho", q2.cleanTitle)
        assertEquals("Arijit Singh", q2.cleanArtist)
        assertTrue(q2.searchQueries.any { it.contains("Tum Hi Ho", ignoreCase = true) })
    }

    @Test
    fun offlineCachePersistsAndRecallsBrowserCapturedLyrics() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sampleLrc = "[00:05.00] Tu meri adhoori pyaas pyaas\n[00:10.50] Tu aa gayi mann ko raas raas"
        val saved = LyricsHarshEngine.saveManualOrBrowserLyrics(
            context = ctx,
            rawTitle = "Guzaarish (Slowed + Reverb)",
            rawArtist = "Javed Ali",
            lyricsText = sampleLrc,
            sourceLabel = "Inbuilt Browser (Genius)"
        )
        assertTrue(saved.ok)
        assertTrue(saved.isSynced)
        assertTrue(saved.syncedLyrics.contains("adhoori pyaas"))

        val cached = LyricsHarshEngine.extractLyrics(
            context = ctx,
            rawTitle = "01 - Guzaarish [Official Audio].mp3",
            rawArtist = "Javed Ali",
            durationSec = 327,
            videoId = null,
            trackUri = null,
            forceRefresh = false
        )
        assertTrue(cached.ok)
        assertTrue(cached.fromCache)
        assertTrue(cached.syncedLyrics.contains("adhoori pyaas"))
    }

    @Test
    fun uBlockShieldUsesArmacoBrandingLabels() {
        val cfg = UBlockLiteEngine.Config(enabled = true, mode = UBlockLiteEngine.FilterMode.COMPLETE)
        val decision = UBlockLiteEngine.evaluateRequest(
            "https://www.youtube.com/youtubei/v1/player/ad_break",
            "https://m.youtube.com/",
            cfg
        )
        assertTrue(decision.blocked)
        assertEquals("ARMAC-O Ad Shield", decision.listName)
    }
}
