package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TigerBeatsFullFeatureTest {

    // ── 1. Playback Speed & Local Library Bridge Fixes ─────────────────────────────

    @Test
    fun `normalizePlaybackSpeed maps zero to profile default NaN and blocks invalid speeds`() {
        // index.html passes speed = 0 for the first local track -> must map to NaN (profile default), NOT reject!
        val zeroResult = MainActivity.normalizePlaybackSpeed(0f)
        assertNotNull(zeroResult)
        assertTrue(zeroResult!!.isNaN())

        assertEquals(1.0f, MainActivity.normalizePlaybackSpeed(1.0f))
        assertEquals(0.84f, MainActivity.normalizePlaybackSpeed(0.84f))
        assertEquals(2.5f, MainActivity.normalizePlaybackSpeed(2.5f))

        assertNull(MainActivity.normalizePlaybackSpeed(-0.5f))
        assertNull(MainActivity.normalizePlaybackSpeed(Float.NaN))
        assertNull(MainActivity.normalizePlaybackSpeed(Float.POSITIVE_INFINITY))
        assertNull(MainActivity.normalizePlaybackSpeed(4.5f))
    }

    // ── 2. YouTube InnerTube Search & Player Parsers ───────────────────────────────

    @Test
    fun `parseInnerTubeSearchResults extracts tracks with duration and skips live streams`() {
        val sampleJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "videoRenderer": {
                                  "videoId": "K4DyBUG242c",
                                  "title": { "runs": [{ "text": "Cartoon - On & On" }] },
                                  "ownerText": { "runs": [{ "text": "NoCopyrightSounds" }] },
                                  "lengthText": { "simpleText": "3:28" }
                                }
                              },
                              {
                                "videoRenderer": {
                                  "videoId": "jfKfPfyJRdk",
                                  "title": { "runs": [{ "text": "Lofi Hip Hop Radio LIVE" }] },
                                  "ownerText": { "runs": [{ "text": "Lofi Girl" }] },
                                  "badges": [{ "metadataBadgeRenderer": { "style": "BADGE_STYLE_TYPE_LIVE_NOW" } }]
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val results = YouTubeGatewayClient.parseInnerTubeSearchResults(sampleJson)
        assertEquals(1, results.length())
        val first = results.getJSONObject(0)
        assertEquals("K4DyBUG242c", first.getString("videoId"))
        assertEquals("Cartoon - On & On", first.getString("title"))
        assertEquals("NoCopyrightSounds", first.getString("uploaderName"))
        assertEquals(208L, first.getLong("duration"))
        assertEquals("https://i.ytimg.com/vi/K4DyBUG242c/hqdefault.jpg", first.getString("thumbnail"))
    }

    @Test
    fun `parseDurationText handles mm ss and hh mm ss`() {
        assertEquals(208L, YouTubeGatewayClient.parseDurationText("3:28"))
        assertEquals(3725L, YouTubeGatewayClient.parseDurationText("1:02:05"))
        assertEquals(0L, YouTubeGatewayClient.parseDurationText("LIVE"))
        assertEquals(0L, YouTubeGatewayClient.parseDurationText(null))
    }

    @Test
    fun `parseInnerTubePlayerResponse selects best M4A audio and respects video height cap`() {
        val playerJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Studio Beat", "author": "Armaco" },
              "streamingData": {
                "hlsManifestUrl": "https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8",
                "formats": [
                  { "url": "https://rr1.googlevideo.com/videoplayback?itag=18", "mimeType": "video/mp4; codecs=\"avc1\"", "height": 360, "contentLength": "9000000" },
                  { "url": "https://rr1.googlevideo.com/videoplayback?itag=22", "mimeType": "video/mp4; codecs=\"avc1\"", "height": 720, "contentLength": "24000000" }
                ],
                "adaptiveFormats": [
                  { "url": "https://rr1.googlevideo.com/videoplayback?itag=251", "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "contentLength": "4200000" },
                  { "url": "https://rr1.googlevideo.com/videoplayback?itag=140", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "contentLength": "3800000" }
                ]
              }
            }
        """.trimIndent()

        val audio = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = playerJson,
            gatewayLabel = "IOS",
            userAgent = "TestUA",
            wantVideo = false,
            maxHeight = 720
        )
        assertNotNull(audio)
        // M4A (itag 140) is prioritized for native MediaPlayer compatibility
        assertTrue(audio!!.streamUrl.contains("itag=140"))
        assertEquals("audio/mp4", audio.mimeType)
        assertEquals(3800000L, audio.contentLength)

        val video360 = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = playerJson,
            gatewayLabel = "IOS",
            userAgent = "TestUA",
            wantVideo = true,
            maxHeight = 480
        )
        assertNotNull(video360)
        assertTrue(video360!!.streamUrl.contains("itag=18"))

        val video720 = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = playerJson,
            gatewayLabel = "IOS",
            userAgent = "TestUA",
            wantVideo = true,
            maxHeight = 720
        )
        assertNotNull(video720)
        assertTrue(video720!!.streamUrl.contains("itag=22"))

        val blockedJson = """{ "playabilityStatus": { "status": "LOGIN_REQUIRED" } }"""
        assertNull(
            YouTubeGatewayClient.parseInnerTubePlayerResponse(blockedJson, "IOS", "UA", false, 720)
        )
    }

    // ── 3. Real HTTP 206 Chunked Download Integrity & HLS Variant Selection ────────

    @Test
    fun `downloadChunkedOrDirect assembles full binary payload via HTTP 206 and rejects tiny HTML`() {
        val totalSize = 620_000
        val payload = ByteArray(totalSize) { i -> ((i * 31) and 0xFF).toByte() }
        // Put valid MP4 'ftyp' magic bytes at offset 4 so header check passes
        payload[0] = 0; payload[1] = 0; payload[2] = 0; payload[3] = 24
        payload[4] = 'f'.code.toByte(); payload[5] = 't'.code.toByte(); payload[6] = 'y'.code.toByte(); payload[7] = 'p'.code.toByte()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/media.m4a") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = minOf(parts.getOrNull(1)?.toIntOrNull() ?: (totalSize - 1), totalSize - 1)
                    val len = end - start + 1
                    ex.responseHeaders.add("Content-Type", "audio/mp4")
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/$totalSize")
                    ex.sendResponseHeaders(206, len.toLong())
                    ex.responseBody.use { it.write(payload, start, len) }
                } else {
                    ex.responseHeaders.add("Content-Type", "audio/mp4")
                    ex.sendResponseHeaders(200, totalSize.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
            server.createContext("/fake.m4a") { ex ->
                val html = "<!DOCTYPE html><html><body>403 Forbidden</body></html>".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, html.size.toLong())
                ex.responseBody.use { it.write(html) }
            }
            server.start()

            val port = server.address.port
            val service = Robolectric.buildService(ConversionService::class.java).create().get()
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()

            // Test 1: Full binary chunked download succeeds with exact byte length & integrity
            val goodFile = File.createTempFile("tb_good_", ".m4a")
            try {
                val written = service.downloadChunkedOrDirect(
                    client = client,
                    rawUrl = "http://127.0.0.1:$port/media.m4a",
                    userAgent = "TigerBeatsTest/1.0",
                    knownLength = totalSize.toLong(),
                    dest = goodFile,
                    label = "UnitTest"
                )
                assertEquals(totalSize.toLong(), written)
                assertEquals(totalSize.toLong(), goodFile.length())
                assertTrue(goodFile.readBytes().contentEquals(payload))
            } finally {
                goodFile.delete()
            }

            // Test 2: Tiny HTML error disguised as audio is strictly rejected
            val badFile = File.createTempFile("tb_bad_", ".m4a")
            var rejected = false
            try {
                service.downloadChunkedOrDirect(
                    client = client,
                    rawUrl = "http://127.0.0.1:$port/fake.m4a",
                    userAgent = "TigerBeatsTest/1.0",
                    knownLength = -1L,
                    dest = badFile,
                    label = "UnitTest"
                )
            } catch (_: Exception) {
                rejected = true
            } finally {
                badFile.delete()
            }
            assertTrue("HTML error payload must be rejected", rejected)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `selectBestHlsVariant picks closest resolution up to target height and parseContentRangeTotal works`() {
        val manifestLines = listOf(
            "#EXTM3U",
            "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360",
            "https://cdn.example.com/360p.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720",
            "https://cdn.example.com/720p.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080",
            "https://cdn.example.com/1080p.m3u8"
        )
        assertEquals("https://cdn.example.com/720p.m3u8", ConversionService.selectBestHlsVariant(manifestLines, 720))
        assertEquals("https://cdn.example.com/1080p.m3u8", ConversionService.selectBestHlsVariant(manifestLines, 1080))
        assertEquals("https://cdn.example.com/360p.m3u8", ConversionService.selectBestHlsVariant(manifestLines, 480))

        assertEquals(4194304L, ConversionService.parseContentRangeTotal("bytes 0-524287/4194304"))
        assertEquals(-1L, ConversionService.parseContentRangeTotal("bytes 0-524287/*"))
        assertEquals(-1L, ConversionService.parseContentRangeTotal(null))
    }

    @Test
    fun `ConversionFormats and ConversionFailure enforce bounds and classify failures`() {
        assertEquals(720, ConversionFormats.validateHeight(720))
        assertEquals(1080, ConversionFormats.validateHeight(1080))
        assertEquals(360, ConversionFormats.validateHeight(360))

        assertEquals(ConversionFailure.RATE_LIMITED, ConversionFailure.classify(RuntimeException("HTTP error 429 Too Many Requests")))
        assertEquals(ConversionFailure.ACCESS_DENIED, ConversionFailure.classify(RuntimeException("HTTP error 403 Forbidden")))
        assertEquals(ConversionFailure.NETWORK, ConversionFailure.classify(SocketTimeoutException("timed out")))
        assertEquals(1250, ConversionFailure.NETWORK.retryDelay(0, 250))
        assertEquals(2250, ConversionFailure.NETWORK.retryDelay(1, 250))
        assertEquals(-1, ConversionFailure.NETWORK.retryDelay(2, 250))
        assertEquals(-1, ConversionFailure.ACCESS_DENIED.retryDelay(0, 100))
    }

    // ── 4. Ad-Blocker & CORS Proxy Security ────────────────────────────────────────

    @Test
    fun `CorsRangeWebViewInterceptor blocks ad trackers, retires legacy proxy, and guards CORS allowlist`() {
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://googleads.g.doubleclick.net/pagead/ads"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://www.youtube.com/pagead/interaction/"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://www.youtube.com/api/stats/atr?ns=yt"))
        assertFalse(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://www.youtube.com/watch?v=K4DyBUG242c"))

        val retiredReq = fakeWebRequest("https://appassets.androidplatform.net/proxy/https://example.com")
        val retiredResp = CorsRangeWebViewInterceptor.handleProxyRequest(retiredReq)
        assertNotNull(retiredResp)
        assertEquals(410, retiredResp!!.statusCode)

        val evilReq = fakeWebRequest("https://appassets.androidplatform.net/__cors_proxy__?url=https://127.0.0.1/secret")
        val evilResp = CorsRangeWebViewInterceptor.handleProxyRequest(evilReq)
        assertNotNull(evilResp)
        assertEquals(403, evilResp!!.statusCode)

        val optionsReq = fakeWebRequest("https://appassets.androidplatform.net/__cors_proxy__?url=https://lrclib.net/api/get", method = "OPTIONS")
        val optionsResp = CorsRangeWebViewInterceptor.handleProxyRequest(optionsReq)
        assertNotNull(optionsResp)
        assertEquals(200, optionsResp!!.statusCode)
    }

    // ── 5. Hardware DSP Profiles, EarGuard, and Custom ARMAC-O Tuning ────────────────

    @Test
    fun `ListeningEffects profiles, EarGuard, and CustomTuning compute bounded gains`() {
        assertEquals(ListeningEffects.Profile.CINEMA, ListeningEffects.Profile.fromId("armaco_cinema"))
        assertEquals(ListeningEffects.Profile.SLOWED, ListeningEffects.Profile.fromId("slowed_reverb"))
        assertNull(ListeningEffects.Profile.fromId("nonexistent"))

        // EarGuard cuts harsh highs >= 3500 Hz and deeper >= 8000 Hz
        val cinemaHighNoGuard = ListeningEffects.Profile.CINEMA.gainAt(9000f, earGuardEnabled = false)
        val cinemaHighGuard = ListeningEffects.Profile.CINEMA.gainAt(9000f, earGuardEnabled = true)
        assertTrue(cinemaHighNoGuard > 0)
        assertEquals(-150, cinemaHighGuard)

        // Custom ARMAC-O tuning boosts low/high bands and clamps extreme input values
        val custom = ListeningEffects.CustomTuning(bassMb = 900, trebleMb = 200, spatialSendBoost = 0.12f)
        assertTrue(custom.isActive)
        // Bass boost clamped to +450 mB on ORIGINAL (0 mB base)
        assertEquals(450, ListeningEffects.Profile.ORIGINAL.gainAt(80f, earGuardEnabled = false, tuning = custom))
        assertEquals(200, ListeningEffects.Profile.ORIGINAL.gainAt(6000f, earGuardEnabled = false, tuning = custom))
        // EarGuard still overrides excessive treble boost safely
        assertTrue(ListeningEffects.Profile.ORIGINAL.gainAt(9000f, earGuardEnabled = true, tuning = custom) <= -150)
    }

    // ── 6. On-Device Acoustic Mastering Advisor ────────────────────────────────────

    @Test
    fun `MasteringAdvisor produces actionable acoustic advice and selects best take`() {
        val hotPayload = """
            {
              "integratedLufs": -7.2,
              "truePeakDbtp": -0.1,
              "crestFactorDb": 5.2,
              "takes": [
                { "take": "A", "preset": "Loud Club", "rmsDbfs": -7.5, "samplePeakDbfs": -0.05 },
                { "take": "B", "preset": "Streaming Balance", "rmsDbfs": -13.8, "samplePeakDbfs": -1.1 }
              ]
            }
        """.trimIndent()

        val advice = MasteringAdvisor.analyzeMetricsJson(hotPayload)
        assertTrue(advice.contains("Very hot master"))
        assertTrue(advice.contains("True-peak warning"))
        assertTrue(advice.contains("tightly compressed"))
        assertTrue(advice.contains("Take B (Streaming Balance)"))

        val sweetPayload = """{ "integratedLufs": -14.0, "truePeakDbtp": -1.5, "crestFactorDb": 10.0 }"""
        val sweetAdvice = MasteringAdvisor.analyzeMetricsJson(sweetPayload)
        assertTrue(sweetAdvice.contains("Sweet-spot streaming loudness"))
        assertTrue(sweetAdvice.contains("Clean headroom"))
        assertTrue(sweetAdvice.contains("Balanced dynamic range"))
    }

    // ── 7. DownloadFolderStore & ExportSink Validation ─────────────────────────────

    @Test
    fun `DownloadFolderStore derives readable labels and resets cleanly`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        DownloadFolderStore.reset(ctx)
        assertEquals(DownloadFolderStore.DEFAULT_LABEL, DownloadFolderStore.getLabel(ctx))

        val treeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic%2FTigerBeats")
        assertEquals("Music/TigerBeats", DownloadFolderStore.deriveLabel(treeUri))
        val savedLabel = DownloadFolderStore.saveTreeUri(ctx, treeUri)
        assertEquals("Music/TigerBeats", savedLabel)
        assertTrue(DownloadFolderStore.reset(ctx))
    }

    @Test
    fun `ExportSink rejects unsafe filenames and invalid byte counts`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sink = ExportSink(ctx)
        assertEquals("", sink.begin("../escape.mp3", "audio/mpeg", 1024L))
        assertEquals("", sink.begin(".hidden.mp3", "audio/mpeg", 1024L))
        assertEquals("", sink.begin("valid.mp3", "audio/mpeg", 0L))
        assertEquals("", sink.begin("valid.mp3", "audio/mpeg", -10L))
        assertFalse(sink.append("bad-token", "AAAA"))
        assertFalse(sink.finish("bad-token", true))
    }

    // ── 8. Activities, Widget, & Bundled Studio Web Assets Smoke Tests ─────────────

    @Test
    fun `ConverterActivity forwards shared YouTube link to MainActivity cleanly`() {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Check this out https://youtu.be/K4DyBUG242c?si=abc")
        }
        val controller = Robolectric.buildActivity(ConverterActivity::class.java, shareIntent).create()
        val activity = controller.get()
        val nextIntent = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(nextIntent)
        assertEquals(MainActivity::class.java.name, nextIntent.component?.className)
        assertEquals("https://www.youtube.com/watch?v=K4DyBUG242c", nextIntent.getStringExtra("shared_youtube_url"))
        assertTrue(nextIntent.getBooleanExtra("open_converter_tab", false))
    }

    @Test
    fun `YouTubeActivity validates HTTPS and Google Auth URLs accurately`() {
        assertTrue(YouTubeActivity.isSafeHttpsUrl("https://www.youtube.com/watch?v=K4DyBUG242c"))
        assertFalse(YouTubeActivity.isSafeHttpsUrl("javascript:alert(1)"))
        assertFalse(YouTubeActivity.isSafeHttpsUrl("http://127.0.0.1/test"))

        assertTrue(YouTubeActivity.isGoogleAuthUrl("https://accounts.google.com/v3/signin"))
        assertFalse(YouTubeActivity.isGoogleAuthUrl("https://evil-accounts.google.com.attacker.io/login"))
        assertFalse(YouTubeActivity.isGoogleAuthUrl("http://accounts.google.com/insecure"))
    }

    @Test
    fun `TigerBeatsStudioWidgetProvider persists playback metadata`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        TigerBeatsStudioWidgetProvider.updateAllWidgets(
            context = ctx,
            title = "Midnight Synth",
            artist = "MGarmac-o",
            status = "Playing · MGarmac-o Cinema",
            isPlaying = true
        )
        val prefs = ctx.getSharedPreferences("tigerbeats_widget_state", Context.MODE_PRIVATE)
        assertEquals("Midnight Synth", prefs.getString("title", null))
        assertEquals("MGarmac-o", prefs.getString("artist", null))
        assertEquals("Playing · MGarmac-o Cinema", prefs.getString("status", null))
        assertTrue(prefs.getBoolean("is_playing", false))
    }

    @Test
    fun `AudioPreviewDialogActivity handles missing URI safely without crashing`() {
        val controller = Robolectric.buildActivity(AudioPreviewDialogActivity::class.java, Intent()).create()
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun `bundled index html contains valid NCS tracks, m4a player support, and all 5 themes`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val html = ctx.assets.open("index.html").bufferedReader().use { it.readText() }
        // Dead 24/7 livestreams replaced with finite NCS tracks
        assertTrue(html.contains("K4DyBUG242c"))
        assertFalse(html.contains("5qap5aO4i9A"))
        // Load-in-Player supports .m4a, .webm, .ogg, .opus, .mp3
        assertTrue(html.contains("mp3|m4a|aac|ogg|opus|webm|wav|flac"))
        // Built-in themes and v0.1 polish assets preserved
        assertTrue(html.contains("light-theme"))
        assertTrue(html.contains("diwali-theme"))
        assertTrue(html.contains("studio-liquid-polish.css"))
        assertTrue(html.contains("armaco-enhancements.js"))
    }

    private fun fakeWebRequest(url: String, method: String = "GET"): WebResourceRequest =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame(): Boolean = false
            override fun isRedirect(): Boolean = false
            override fun hasGesture(): Boolean = false
            override fun getMethod(): String = method
            override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
        }
}
