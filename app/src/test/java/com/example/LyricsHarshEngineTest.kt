package com.example

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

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
        assertEquals("Arijit Singh", q2.swappedTitle)
        assertEquals("Tum Hi Ho", q2.swappedArtist)
        assertTrue(q2.searchQueries.any { it.contains("Tum Hi Ho", ignoreCase = true) })

        val q3 = LyricsHarshEngine.parseTrackQuery(
            "Kesariya (From Brahmastra) [Lyrical Video]",
            "YouTube Mini · MGarmac-o Shield"
        )
        assertEquals("Kesariya", q3.cleanTitle)
        assertEquals("", q3.cleanArtist)
    }

    @Test
    fun extractGeniusLyricsFromHtmlHandlesNestedDivsAndStripsExcludedNoise() {
        val html = """
            <html><body>
              <div data-lyrics-container="true" class="Lyrics__Container">
                <div data-exclude-from-selection="true">
                  <div class="LyricsHeader">84 Contributors Translations Kesariya Lyrics</div>
                </div>
                [Verse 1]<br/>
                Mujhko itna bataye koi<br/>
                <div class="nested-wrap">Kaise tujhse dil na lagaye koi</div>
              </div>
              <div data-lyrics-container="true" class="Lyrics__Container">
                [Chorus]<br/>
                Kesariya tera ishq hai piya<br/>
                Rang jaaun jo main haath lagaun
              </div>
            </body></html>
        """.trimIndent()

        val extracted = LyricsHarshEngine.extractGeniusLyricsFromHtml(html)
        assertTrue(extracted.contains("Mujhko itna bataye koi"))
        assertTrue(extracted.contains("Kaise tujhse dil na lagaye koi"))
        assertTrue(extracted.contains("Kesariya tera ishq hai piya"))
        assertFalse(extracted.contains("84 Contributors"))
    }

    @Test
    fun parseId3v2SyltExtractsSyncedLrcTimestamps() {
        val payload = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("eng".toByteArray(StandardCharsets.US_ASCII))
            write(2) // millisecond timestamps
            write(1) // lyrics content type
            write(0) // empty descriptor null terminator

            write("Tu meri adhoori pyaas".toByteArray(StandardCharsets.UTF_8))
            write(0)
            val ts1 = 5500
            write((ts1 ushr 24) and 0xFF)
            write((ts1 ushr 16) and 0xFF)
            write((ts1 ushr 8) and 0xFF)
            write(ts1 and 0xFF)

            write("Tu aa gayi mann ko raas".toByteArray(StandardCharsets.UTF_8))
            write(0)
            val ts2 = 12250
            write((ts2 ushr 24) and 0xFF)
            write((ts2 ushr 16) and 0xFF)
            write((ts2 ushr 8) and 0xFF)
            write(ts2 and 0xFF)
        }.toByteArray()

        val frameSize = payload.size
        val tagSize = 10 + frameSize
        val mp3Bytes = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(3) // v2.3
            write(0)
            write(0) // flags
            write((tagSize ushr 21) and 0x7F)
            write((tagSize ushr 14) and 0x7F)
            write((tagSize ushr 7) and 0x7F)
            write(tagSize and 0x7F)
            write("SYLT".toByteArray(StandardCharsets.US_ASCII))
            write((frameSize ushr 24) and 0xFF)
            write((frameSize ushr 16) and 0xFF)
            write((frameSize ushr 8) and 0xFF)
            write(frameSize and 0xFF)
            write(0)
            write(0)
            write(payload)
        }.toByteArray()

        val lrc = LyricsHarshEngine.parseId3v2Sylt(mp3Bytes)
        assertNotNull(lrc)
        assertTrue(lrc!!.contains("[00:05.50] Tu meri adhoori pyaas"))
        assertTrue(lrc.contains("[00:12.25] Tu aa gayi mann ko raas"))
    }

    @Test
    fun parseVorbisCommentsLyricsExtractsFlacSyncedTag() {
        val comment = "SYNCEDLYRICS=[00:04.00] Line one from FLAC\n[00:09.00] Line two from FLAC"
        val commentBytes = comment.toByteArray(StandardCharsets.UTF_8)
        val len = commentBytes.size
        val flacChunk = ByteArrayOutputStream().apply {
            write("fLaC\u0000\u0000\u0000\u0000".toByteArray(StandardCharsets.ISO_8859_1))
            write(len and 0xFF)
            write((len ushr 8) and 0xFF)
            write((len ushr 16) and 0xFF)
            write((len ushr 24) and 0xFF)
            write(commentBytes)
            write(ByteArray(16))
        }.toByteArray()

        val parsed = LyricsHarshEngine.parseVorbisCommentsLyrics(flacChunk)
        assertNotNull(parsed)
        assertTrue(parsed!!.contains("[00:04.00] Line one from FLAC"))
        assertTrue(parsed.contains("[00:09.00] Line two from FLAC"))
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

        // Title-only fallback cache recall when artist metadata is missing (e.g., YouTube Mini fallback)
        val cachedTitleFallback = LyricsHarshEngine.extractLyrics(
            context = ctx,
            rawTitle = "Guzaarish (Full Song)",
            rawArtist = "YouTube Mini",
            durationSec = 327,
            videoId = null,
            trackUri = null,
            forceRefresh = false
        )
        assertTrue(cachedTitleFallback.ok)
        assertTrue(cachedTitleFallback.fromCache)
        assertTrue(cachedTitleFallback.syncedLyrics.contains("adhoori pyaas"))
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
        assertEquals("MGarmac-o Ad Shield", decision.listName)
    }
}
