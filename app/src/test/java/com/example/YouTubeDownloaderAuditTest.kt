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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class YouTubeDownloaderAuditTest {

    private fun writeFakeElf(file: File, size: Int = 16384): File {
        val bytes = ByteArray(size)
        bytes[0] = 0x7F.toByte()
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun `MediaLink parses trailing slashes, nocookie embeds, gaming host, legacy v path, and punctuation`() {
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ/"))
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ?rel=0"))
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("https://gaming.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("https://www.youtube.com/v/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("Check this https://youtu.be/dQw4w9WgXcQ!"))
        assertEquals("dQw4w9WgXcQ", MediaLink.extractVideoId("<https://youtu.be/dQw4w9WgXcQ>;"))
        assertEquals("https://cdn.example.com/media/song.m3u8", MediaLink.canonicalOrDirectMedia("https://cdn.example.com/media/song.m3u8!"))
        assertNull(MediaLink.extractVideoId("https://www.youtube.com/playlist?list=PL123456"))
    }

    @Test
    fun `MediaLink strips playlist and index parameters from watch URLs while rejecting pure playlists`() {
        val expected = "https://www.youtube.com/watch?v=17mREHkkHTI"
        assertEquals(expected, MediaLink.canonical("https://www.youtube.com/watch?v=17mREHkkHTI&list=RDMM17mREHkkHTI&index=1"))
        assertEquals(expected, MediaLink.canonicalOrDirectMedia("https://www.youtube.com/watch?v=17mREHkkHTI&list=RDMM17mREHkkHTI&index=1"))
        assertEquals(expected, MediaLink.canonical("https://www.youtube.com/watch?v=17mREHkkHTI&list=RDMM17mREHkkHTI&index=1."))
        assertEquals(expected, MediaLink.canonical("https://www.youtube.com/watch?list=RDMM17mREHkkHTI&v=17mREHkkHTI&index=1"))
        assertEquals(expected, MediaLink.canonical("https://www.youtube.com/watch/?v=17mREHkkHTI&list=RDMM17mREHkkHTI"))
        assertNull(MediaLink.canonical("https://www.youtube.com/playlist?list=PL123456"))
    }

    @Test
    fun `parseInnerTubePlayerResponse skips ciphered formats zero and selects highest bitrate playable entry`() {
        val json = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Fallback Audio Test", "author": "Artist" },
              "streamingData": {
                "adaptiveFormats": [],
                "formats": [
                  { "itag": 18, "bitrate": 500000, "signatureCipher": "s=abc&url=https://rr1.googlevideo.com/ciphered" },
                  { "itag": 18, "bitrate": 400000, "mimeType": "video/mp4; codecs=\"avc1,mp4a\"", "url": "https://rr1.googlevideo.com/videoplayback?itag=18&id=low" },
                  { "itag": 22, "bitrate": 1200000, "mimeType": "video/mp4; codecs=\"avc1,mp4a\"", "url": "https://rr1.googlevideo.com/videoplayback?itag=22&id=high" }
                ]
              }
            }
        """.trimIndent()
        val res = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = json,
            wantVideo = false,
            maxHeight = 0,
            gatewayLabel = "TestClient",
            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE
        )
        assertNotNull(res)
        assertEquals("https://rr1.googlevideo.com/videoplayback?itag=22&id=high", res!!.streamUrl)
        assertEquals("Fallback Audio Test", res.title)
    }

    @Test
    fun `isRangeResponsePartial handles HTTP 200 full body without triggering bogus Stage 2B`() {
        // Server ignored &range=0-2097151 and returned full 3.5 MB body with HTTP 200
        assertFalse(
            ConversionService.isRangeResponsePartial(
                responseCode = 200,
                upstreamTotal = -1L,
                isGoogleVideo = true,
                useChunked = true,
                bodyLen = 3_500_000L,
                requestedRangeLen = 2_097_152L
            )
        )
        // Server returned exact bounded chunk on googlevideo.com with HTTP 200
        assertTrue(
            ConversionService.isRangeResponsePartial(
                responseCode = 200,
                upstreamTotal = -1L,
                isGoogleVideo = true,
                useChunked = true,
                bodyLen = 2_097_152L,
                requestedRangeLen = 2_097_152L
            )
        )
        // Standard 206 Partial Content or Content-Range total
        assertTrue(
            ConversionService.isRangeResponsePartial(
                responseCode = 206,
                upstreamTotal = -1L,
                isGoogleVideo = false,
                useChunked = true,
                bodyLen = 2_097_152L,
                requestedRangeLen = 2_097_152L
            )
        )
        assertTrue(
            ConversionService.isRangeResponsePartial(
                responseCode = 200,
                upstreamTotal = 5_000_000L,
                isGoogleVideo = true,
                useChunked = true,
                bodyLen = 2_097_152L,
                requestedRangeLen = 2_097_152L
            )
        )
    }

    @Test
    fun `detectHlsContainerExt distinguishes MPEG-TS, ADTS AAC, and fragmented MP4`() {
        val tsHeader = ByteArray(256).apply {
            this[0] = 0x47.toByte()
            this[188] = 0x47.toByte()
        }
        assertEquals("ts", ConversionService.detectHlsContainerExt(tsHeader))

        val adtsHeader = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50.toByte(), 0x80.toByte())
        assertEquals("aac", ConversionService.detectHlsContainerExt(adtsHeader))

        val mp4Header = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals("mp4", ConversionService.detectHlsContainerExt(mp4Header))
    }

    @Test
    fun `findBestTargetForSoname resolves unversioned libmp3lame_so layout from ffmpeg 0_19_0`() {
        val tmp = Files.createTempDirectory("tbs_mp3lame_real").toFile()
        try {
            val ffLib = File(tmp, "ffmpeg/usr/lib").apply { mkdirs() }
            writeFakeElf(File(ffLib, "libmp3lame.so"), 244848)
            assertEquals("libmp3lame.so", SealYtDlpEngine.findBestTargetForSoname(ffLib, "libmp3lame.so.0"))

            // Also test repairAllSonameLinksInDir + verifyAndRepairRequiredSymlinks for reverse symlink stub
            val stub = File(ffLib, "libmp3lame.so.0")
            stub.writeText("libmp3lame.so")
            SealYtDlpEngine.verifyAndRepairRequiredSymlinks(tmp, checkPython = false, checkFfmpeg = true)
            assertTrue(SealYtDlpEngine.isValidElfLibrary(stub))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `DownloadQueueManager canonicalizes bare video IDs and shared text and blocks private URLs`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val bare = DownloadQueueManager.enqueue(ctx, "dQw4w9WgXcQ", autoStart = false)
        assertNotNull(bare)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", bare!!.url)
        DownloadQueueManager.removeItem(ctx, bare.id)

        val shared = DownloadQueueManager.enqueue(ctx, "Watch this https://youtu.be/K4DyBUG242c!", autoStart = false)
        assertNotNull(shared)
        assertEquals("https://www.youtube.com/watch?v=K4DyBUG242c", shared!!.url)
        DownloadQueueManager.removeItem(ctx, shared.id)

        assertNull(DownloadQueueManager.enqueue(ctx, "https://127.0.0.1/private.mp3", autoStart = false))
    }
}
