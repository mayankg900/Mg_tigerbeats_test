package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamDownloadIntegrityTest {

    @Test
    fun `strips MSE range chunk params from googlevideo URLs so full file downloads`() {
        val chunkedUrl =
            "https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1790000000&ei=xyz123&id=o-ABC&itag=140&mime=audio%2Fmp4&clen=4096000&range=0-715&rn=2&rbuf=0&ump=1&srfvp=1"
        val clean = CorsRangeWebViewInterceptor.normalizeStreamUrl(chunkedUrl)

        assertFalse(clean.contains("range="))
        assertFalse(clean.contains("rn="))
        assertFalse(clean.contains("rbuf="))
        assertFalse(clean.contains("ump="))
        assertTrue(clean.contains("itag=140"))
        assertTrue(clean.contains("clen=4096000"))
        assertEquals(4096000L, CorsRangeWebViewInterceptor.extractClen(clean))
        assertEquals("YouTube Audio · 3.9 MB", CorsRangeWebViewInterceptor.detectStreamType(chunkedUrl))
    }

    @Test
    fun `deduplicates repeated MSE chunks of the same itag into one entry`() {
        val chunk1 = "https://rr1.googlevideo.com/videoplayback?id=o-TRACK1&itag=140&clen=5242880&range=0-715&rn=1"
        val chunk2 = "https://rr1.googlevideo.com/videoplayback?id=o-TRACK1&itag=140&clen=5242880&range=716-524287&rn=2"
        assertEquals(
            CorsRangeWebViewInterceptor.streamDedupeKey(chunk1),
            CorsRangeWebViewInterceptor.streamDedupeKey(chunk2)
        )
    }

    @Test
    fun `appends single bounded range query for googlevideo chunk downloader`() {
        val base = "https://rr1.googlevideo.com/videoplayback?id=o-TRACK1&itag=140&clen=2000000&range=0-99"
        val ranged = YouTubeGatewayClient.appendRangeQueryIfGoogleVideo(base, 0L, 524287L)
        assertTrue(ranged.endsWith("&range=0-524287"))
        assertEquals(1, Regex("range=").findAll(ranged).count())
    }

    @Test
    fun `rejects HTML and JSON error responses disguised as audio streams`() {
        assertTrue(YouTubeGatewayClient.looksLikeHtmlOrJson("<!DOCTYPE html><html>403</html>".toByteArray()))
        assertTrue(YouTubeGatewayClient.looksLikeHtmlOrJson("{\"error\":\"forbidden\"}".toByteArray()))
        // MP4/M4A ftyp header should be accepted
        val mp4Header = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertFalse(YouTubeGatewayClient.looksLikeHtmlOrJson(mp4Header))
    }

    @Test
    fun `validates public HTTPS media links and blocks private loopback hosts`() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            MediaLink.canonicalOrDirectMedia("https://youtu.be/dQw4w9WgXcQ?si=tracking")
        )
        assertNotNull(MediaLink.canonicalOrDirectMedia("https://cdn.example.com/audio/stream.m3u8"))
        assertNull(MediaLink.canonicalOrDirectMedia("https://127.0.0.1/secret.mp3"))
        assertNull(MediaLink.canonicalOrDirectMedia("https://192.168.1.10/audio.m4a"))
        assertNull(MediaLink.canonicalOrDirectMedia("http://example.com/insecure.mp3"))
    }

    @Test
    fun `splits remaining media bytes into contiguous non-overlapping parallel ranges`() {
        val ranges = ConversionService.computeRemainingRanges(
            startOffset = 2_097_152L,
            totalLength = 5_500_000L,
            chunkSize = 2_097_152L
        )
        assertEquals(2, ranges.size)
        assertEquals(2_097_152L..4_194_303L, ranges[0])
        assertEquals(4_194_304L..5_499_999L, ranges[1])
        assertTrue(ConversionService.computeRemainingRanges(5_500_000L, 5_500_000L).isEmpty())
    }
}
