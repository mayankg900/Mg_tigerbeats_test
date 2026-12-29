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
        assertTrue(extractorArgs.contains("mweb.gvs+$samplePot"))
        assertTrue(extractorArgs.contains("web.gvs+$samplePot"))
        assertTrue(extractorArgs.contains("web_safari.gvs+$samplePot"))
        assertTrue(extractorArgs.contains("web_embedded.gvs+$samplePot"))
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
        val mp3Args = requireNotNull(mp3Spec.extractorArgs)
        assertTrue(mp3Args.contains("mweb.gvs+MnQ_VALID_PO_TOKEN_STRING_99999999999999"))
        assertTrue(mp3Args.contains("web.gvs+MnQ_VALID_PO_TOKEN_STRING_99999999999999"))
        assertTrue(mp3Args.contains("web_safari.gvs+MnQ_VALID_PO_TOKEN_STRING_99999999999999"))
        assertTrue(mp3Spec.options.any { it.first == "--audio-format" && it.second == "mp3" })
        assertTrue(mp3Spec.options.any { it.first == "--audio-quality" && it.second == "320K" })
        assertTrue(mp3Spec.options.any { it.first == "--http-chunk-size" && it.second == "4M" })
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

    @Test
    fun `ArmacoPlaybackService Phase 1 equal-power crossfade, fade-in, and AudioFocus duck math`() {
        // Equal-power cos/sin invariant: out^2 + in^2 == 1.0 across entire ramp (never linear)
        for (step in 0..10) {
            val t = step / 10f
            val gOut = ArmacoPlaybackService.equalPowerFadeOutGain(t)
            val gIn = ArmacoPlaybackService.equalPowerFadeInGain(t)
            val powerSum = gOut * gOut + gIn * gIn
            assertEquals(1.0f, powerSum, 0.001f)
        }
        assertEquals(1.0f, ArmacoPlaybackService.equalPowerFadeOutGain(0f), 0.001f)
        assertEquals(0.0f, ArmacoPlaybackService.equalPowerFadeOutGain(1f), 0.001f)
        assertEquals(0.0f, ArmacoPlaybackService.equalPowerFadeInGain(0f), 0.001f)
        assertEquals(1.0f, ArmacoPlaybackService.equalPowerFadeInGain(1f), 0.001f)

        // Crossfade duration: 300ms music, 0ms speech, 0ms disabled
        assertEquals(300L, ArmacoPlaybackService.resolveCrossfadeDurationMs(crossfadeEnabled = true, isSpeech = false))
        assertEquals(0L, ArmacoPlaybackService.resolveCrossfadeDurationMs(crossfadeEnabled = true, isSpeech = true))
        assertEquals(0L, ArmacoPlaybackService.resolveCrossfadeDurationMs(crossfadeEnabled = false, isSpeech = false))
        assertTrue(ArmacoPlaybackService.isLikelySpeechTrack("Daily Tech Podcast Ep 4", "Host"))
        assertFalse(ArmacoPlaybackService.isLikelySpeechTrack("Midnight Drive Remix", "TigerBeats"))

        // Resume fade-in in [15, 20] ms, duck in [25, 30] ms to -24 dB, recovery 2.0 s
        assertTrue(ArmacoPlaybackService.RESUME_FADE_MS in 15L..20L)
        assertTrue(ArmacoPlaybackService.AUDIOFOCUS_DUCK_MS in 25L..30L)
        assertEquals(2_000L, ArmacoPlaybackService.AUDIOFOCUS_RECOVERY_MS)
        assertEquals(0.06309573f, ArmacoPlaybackService.DUCK_GAIN_MINUS_24DB, 0.0005f)
    }

    @Test
    fun `SealYtDlpEngine Auto Best quality=0 never emits height_le_0 and cascades cleanly`() {
        val autoSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 0,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true
        )
        assertFalse(autoSpec.formatSelector.contains("height<=0"))
        assertTrue(autoSpec.formatSelector.contains("bv*+ba"))
        assertTrue(autoSpec.formatSelector.endsWith("/best"))
        assertTrue(autoSpec.options.any { it.first == "--no-check-formats" })

        val cappedSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 720,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true
        )
        assertTrue(cappedSpec.formatSelector.contains("height<=720"))
        assertTrue(cappedSpec.formatSelector.contains("/bv*+ba/b/best"))

        val bareSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 720,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            omitFormatSelector = true,
            omitExtractorArgs = true
        )
        assertEquals("auto", bareSpec.formatSelector)
        assertNull(bareSpec.extractorArgs)
        assertFalse(bareSpec.options.any { it.first == "-f" })

        assertTrue(SealYtDlpEngine.isRetryableFormatOrClientError(IllegalStateException("ERROR: Requested format is not available")))
        assertTrue(SealYtDlpEngine.isRetryableFormatOrClientError(IllegalStateException("HTTP Error 403: Forbidden")))
        assertTrue(SealYtDlpEngine.isRetryableFormatOrClientError(IllegalStateException("ERROR: Postprocessing: ffprobe and ffmpeg not found")))
        assertTrue(SealYtDlpEngine.isRetryableFormatOrClientError(IllegalStateException("Sign in to confirm you're not a bot")))
        assertFalse(SealYtDlpEngine.isRetryableFormatOrClientError(InterruptedException("cancelled")))
        assertFalse(SealYtDlpEngine.isRetryableFormatOrClientError(IllegalStateException("No space left on device (ENOSPC)")))

        // 2-stage raw audio extraction omits -x so yt-dlp downloads raw audio cleanly before dedicated FFmpeg MP3 stage
        val rawAudioSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/%(title)s.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            rawExtractOnly = true
        )
        assertFalse(rawAudioSpec.options.any { it.first == "-x" })
        assertTrue(rawAudioSpec.formatSelector.contains("format_note*=original"))
        assertTrue(rawAudioSpec.formatSelector.endsWith("bestaudio[ext=m4a]/bestaudio/best"))
        assertTrue(rawAudioSpec.options.any { it.first == "--newline" })

        // 3-band FFmpeg EQ filter builder
        assertNull(SealYtDlpEngine.buildThreeBandEqFilter(0f, 0f, 0f))
        val eqFilter = SealYtDlpEngine.buildThreeBandEqFilter(4.5f, -1.5f, 3.0f)
        assertNotNull(eqFilter)
        assertTrue(eqFilter!!.contains("equalizer=f=100"))
        assertTrue(eqFilter.contains("equalizer=f=1000"))
        assertTrue(eqFilter.contains("equalizer=f=8000"))
    }

    @Test
    fun `PoTokenManager binds dual GVS and Player PO Tokens with default mweb android_vr client chain`() {
        val bundle = PoTokenManager.TokenBundle(
            poToken = "MnQ_TEST_GVS_TOKEN_1234567890",
            visitorData = "CgtTESTVISITOR",
            source = "test",
            updatedAtMs = System.currentTimeMillis(),
            isManual = false,
            playerPoToken = "MnQ_TEST_PLAYER_TOKEN_0987654321"
        )
        val args = PoTokenManager.buildYtDlpExtractorArgs(bundle)
        assertTrue(args.contains("player_client=mweb,web_embedded,web_safari,android_vr"))
        assertTrue(args.contains("mweb.gvs+MnQ_TEST_GVS_TOKEN_1234567890"))
        assertTrue(args.contains("mweb.player+MnQ_TEST_PLAYER_TOKEN_0987654321"))
        assertTrue(args.contains("visitor_data=CgtTESTVISITOR"))

        val noPotArgs = PoTokenManager.buildYtDlpExtractorArgs(null)
        assertTrue(noPotArgs.contains("player_client=android_vr,tv,default"))
        assertFalse(noPotArgs.contains("web_safari"))
    }

    @Test
    fun `YouTubeGatewayClient handles adaptive-only HD videos and closest-height fallback without returning null`() {
        val adaptiveOnlyJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Adaptive 1080p Track", "author": "Artist" },
              "streamingData": {
                "formats": [],
                "adaptiveFormats": [
                  { "mimeType": "video/mp4; codecs=\"avc1.640028\"", "height": 1080, "url": "https://rr1.googlevideo.com/videoplayback?itag=137&clen=20000000" },
                  { "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 130000, "url": "https://rr1.googlevideo.com/videoplayback?itag=140&clen=3500000" }
                ]
              }
            }
        """.trimIndent()
        val adaptiveResolved = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = adaptiveOnlyJson,
            wantVideo = true,
            maxHeight = 0,
            gatewayLabel = "InnerTube VR",
            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE
        )
        assertNotNull(adaptiveResolved)
        assertTrue(adaptiveResolved!!.streamUrl.contains("itag=137"))
        assertNotNull(adaptiveResolved.pairedAudioUrl)
        assertTrue(adaptiveResolved.pairedAudioUrl!!.contains("itag=140"))

        val higherOnlyMuxedJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "720p Only Video", "author": "Artist" },
              "streamingData": {
                "formats": [
                  { "mimeType": "video/mp4", "height": 720, "url": "https://rr2.googlevideo.com/videoplayback?itag=22&clen=9000000" }
                ]
              }
            }
        """.trimIndent()
        val closestResolved = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = higherOnlyMuxedJson,
            wantVideo = true,
            maxHeight = 360,
            gatewayLabel = "InnerTube iOS",
            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE
        )
        assertNotNull(closestResolved)
        assertTrue(closestResolved!!.streamUrl.contains("itag=22"))

        val hlsLines = listOf(
            "#EXTM3U",
            "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720",
            "https://example.com/720.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=5500000,RESOLUTION=2560x1440",
            "https://example.com/1440.m3u8"
        )
        assertEquals("https://example.com/1440.m3u8", ConversionService.selectBestHlsVariant(hlsLines, 0))
    }

    @Test
    fun `SealYtDlpEngine parses live FFmpeg stderr timestamps and validates ELF executables`() {
        val dur = SealYtDlpEngine.parseFfmpegTimestampSeconds(
            "  Duration: 00:03:45.50, start: 0.000000, bitrate: 320 kb/s",
            isDuration = true
        )
        assertNotNull(dur)
        assertEquals(225.5, dur!!, 0.01)

        val cur = SealYtDlpEngine.parseFfmpegTimestampSeconds(
            "size=    2048kB time=00:01:12.25 bitrate= 320.0kbits/s speed=14.2x",
            isDuration = false
        )
        assertNotNull(cur)
        assertEquals(72.25, cur!!, 0.01)

        assertNull(SealYtDlpEngine.parseFfmpegTimestampSeconds("frame=0 fps=0.0 q=0.0", isDuration = false))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val elfFile = java.io.File(ctx.cacheDir, "test_ffmpeg_elf.bin")
        val zipFile = java.io.File(ctx.cacheDir, "test_ffmpeg_zip.bin")
        try {
            elfFile.writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0))
            zipFile.writeBytes(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0, 0, 0))
            assertTrue(SealYtDlpEngine.isRunnableBinaryFile(elfFile))
            assertFalse(SealYtDlpEngine.isRunnableBinaryFile(zipFile))
        } finally {
            elfFile.delete()
            zipFile.delete()
        }
    }

    @Test
    fun `SealYtDlpEngine emits remote EJS solver, ASCII-safe title capture, and verifies extracted FFmpeg libs`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val titleFile = java.io.File(ctx.cacheDir, "tb_title.txt")
        val spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            rawExtractOnly = true,
            enableRemoteEjs = true,
            titleOutputFile = titleFile
        )
        assertTrue(spec.options.any { it.first == "--remote-components" && it.second == "ejs:github" })
        assertTrue(spec.options.any { it.first == "--no-simulate" })
        assertTrue(spec.options.any { it.first == "--print-to-file" && it.second == "before_dl:title" })
        assertTrue(spec.options.any { it.first == titleFile.absolutePath })

        // Extracted FFmpeg shared library verifier returns false when libs are absent and true when libavcodec + libavformat exist
        val ffLibDir = java.io.File(ctx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val pyLibDir = java.io.File(ctx.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib")
        ffLibDir.deleteRecursively()
        pyLibDir.deleteRecursively()
        assertFalse(SealYtDlpEngine.hasExtractedFfmpegLibs(ctx))
        assertFalse(SealYtDlpEngine.hasCppSharedLib(ctx))
        ffLibDir.mkdirs()
        pyLibDir.mkdirs()
        try {
            // Tiny non-ELF stub files must be rejected by strict verifier
            java.io.File(ffLibDir, "libavcodec.so.61").writeBytes(byteArrayOf(1, 2, 3, 4))
            java.io.File(ffLibDir, "libavformat.so.61").writeBytes(byteArrayOf(1, 2, 3, 4))
            assertFalse(SealYtDlpEngine.hasExtractedFfmpegLibs(ctx))

            // Valid ELF-headered (>4 KB) entries for every required FFmpeg SONAME pass verification
            val elfBytes = ByteArray(8_192).also {
                it[0] = 0x7F.toByte()
                it[1] = 'E'.code.toByte()
                it[2] = 'L'.code.toByte()
                it[3] = 'F'.code.toByte()
            }
            for (soname in listOf(
                "libavcodec.so.61",
                "libavdevice.so.61",
                "libavfilter.so.10",
                "libavformat.so.61",
                "libavutil.so.59",
                "libswresample.so.5",
                "libswscale.so.8",
                "libpostproc.so.58",
                "libmp3lame.so.0",
                "libz.so.1"
            )) {
                java.io.File(ffLibDir, soname).writeBytes(elfBytes)
            }
            assertTrue(SealYtDlpEngine.hasExtractedFfmpegLibs(ctx))
            assertFalse(SealYtDlpEngine.hasCppSharedLib(ctx))

            // Mirror libc++_shared.so from python/usr/lib into ffmpeg/usr/lib (GitHub Issue #369 fix)
            val pyCpp = java.io.File(pyLibDir, "libc++_shared.so")
            pyCpp.writeBytes(ByteArray(32_768) { 0x7f })
            assertTrue(SealYtDlpEngine.ensureCppSharedLib(ctx))
            assertTrue(SealYtDlpEngine.hasCppSharedLib(ctx))
            assertTrue(java.io.File(ffLibDir, "libc++_shared.so").length() == 32_768L)
        } finally {
            ffLibDir.deleteRecursively()
            pyLibDir.deleteRecursively()
        }

        val detailed = ConversionFailure.formatDetailedError(
            IllegalStateException("CANNOT LINK /data/app/libffmpeg.so: missing libc++_shared.so")
        )
        assertTrue(detailed.contains("[FFMPEG]"))
        assertTrue(detailed.contains("libc++_shared.so"))
        assertFalse(detailed.contains("/data/app"))
    }

    @Test
    fun `Zero-login Cobalt tunnel discovery, response parsing, live stream cache, and web_safari PO token bindings work cleanly`() {
        val instancesJson = """
            [
              { "api": "auth-only.cobalt.test", "protocol": "https", "online": true, "score": 100, "info": { "auth": true }, "services": { "youtube": true } },
              { "api": "offline.cobalt.test", "protocol": "https", "online": false, "score": 99, "info": { "auth": false }, "services": { "youtube": true } },
              { "api": "low.cobalt.test", "protocol": "https", "online": true, "score": 70, "info": { "auth": false }, "services": { "youtube": true } },
              { "api": "best.cobalt.test", "protocol": "https", "online": true, "score": 95, "info": { "auth": false }, "services": { "youtube": true } },
              { "api": "noyt.cobalt.test", "protocol": "https", "online": true, "score": 98, "info": { "auth": false }, "services": { "youtube": false } }
            ]
        """.trimIndent()
        val parsed = YouTubeGatewayClient.parseCobaltInstancesJson(instancesJson)
        assertEquals(listOf("https://best.cobalt.test", "https://low.cobalt.test"), parsed)

        val tunnelJson = """{"status":"tunnel","url":"https://best.cobalt.test/tunnel?id=abc123","filename":"Arima Arima.mp3"}"""
        val tunnelStream = YouTubeGatewayClient.parseCobaltStreamResponse(tunnelJson, "https://best.cobalt.test", wantVideo = false)
        assertNotNull(tunnelStream)
        assertEquals("https://best.cobalt.test/tunnel?id=abc123", tunnelStream!!.streamUrl)
        assertEquals("Arima Arima", tunnelStream.title)

        val errJson = """{"status":"error","error":{"code":"error.api.youtube.login"}}"""
        assertNull(YouTubeGatewayClient.parseCobaltStreamResponse(errJson, "https://best.cobalt.test", wantVideo = false))

        // Live sniffed stream cache stores audio & video separately without login
        val audioUrl = "https://rr3.googlevideo.com/videoplayback?itag=251&mime=audio%2Fwebm&clen=4500000"
        val videoUrl = "https://rr3.googlevideo.com/videoplayback?itag=18&mime=video%2Fmp4&clen=12000000"
        PoTokenManager.rememberSniffedStream("EC5x3aMPj-c", audioUrl, "audio/webm", "Arima Arima")
        PoTokenManager.rememberSniffedStream("EC5x3aMPj-c", videoUrl, "video/mp4", "Arima Arima")

        val cachedAudio = PoTokenManager.getCachedLiveStream("EC5x3aMPj-c", wantVideo = false)
        assertNotNull(cachedAudio)
        assertEquals(audioUrl, cachedAudio!!.streamUrl)
        assertEquals("Arima Arima", cachedAudio.title)

        val cachedVideo = PoTokenManager.getCachedLiveStream("EC5x3aMPj-c", wantVideo = true)
        assertNotNull(cachedVideo)
        assertEquals(videoUrl, cachedVideo!!.streamUrl)

        // PO Token extractor args include web_safari.gvs and web_embedded.gvs for 2026 yt-dlp
        val bundle = PoTokenManager.TokenBundle(
            poToken = "MnQ_SAFARI_TEST_TOKEN_9876543210",
            visitorData = "CgtSAFARI123",
            source = "webview_botguard_live",
            updatedAtMs = System.currentTimeMillis(),
            isManual = false
        )
        val args = PoTokenManager.buildYtDlpExtractorArgs(bundle)
        assertTrue(args.contains("web_safari.gvs+MnQ_SAFARI_TEST_TOKEN_9876543210"))
        assertTrue(args.contains("web_embedded.gvs+MnQ_SAFARI_TEST_TOKEN_9876543210"))
    }

    @Test
    fun `BotGuardPoTokenEngine parses sw_js_data VisitorData, descrambles WAA Create challenges, and parses GenerateIT responses`() {
        // 1. /sw.js_data VisitorData extraction
        val swPayload = ")]}'\n[[[\"foo\",null,[\"CgtRQk12WG83dE1aYyi9u93ABjIKCgJVUxIEGgAgRA%3D%3D\"]]]]"
        val vis = BotGuardPoTokenEngine.extractVisitorDataFromSwJsData(swPayload)
        assertNotNull(vis)
        assertTrue(vis!!.startsWith("CgtRQk12WG83dE1aY"))

        // 2. WAA/Create scrambled payload (`(byte - 97)` before Base64, reversed by `descramble` adding `+ 97`)
        val plainChallengeJson = """["msg_1",[null,null,null,null,["//www.google.com/js/th/botguard_vm.js"]],null,"hash_abc123","${"A".repeat(96)}","bgVmGlobal",null,"exp_blob"]"""
        val rawBytes = plainChallengeJson.toByteArray(Charsets.UTF_8)
        val scrambledBytes = ByteArray(rawBytes.size) { i -> (((rawBytes[i].toInt() and 0xFF) - 97) and 0xFF).toByte() }
        val scrambledB64 = android.util.Base64.encodeToString(scrambledBytes, android.util.Base64.NO_WRAP)

        val descrambled = BotGuardPoTokenEngine.descramble(scrambledB64)
        assertEquals(plainChallengeJson, descrambled)

        val waaCreateResponse = """[null,"$scrambledB64"]"""
        val parsed = BotGuardPoTokenEngine.parseBotGuardChallenge(waaCreateResponse)
        assertNotNull(parsed)
        assertEquals("https://www.google.com/js/th/botguard_vm.js", parsed!!.interpreterUrl)
        assertEquals("bgVmGlobal", parsed.globalName)
        assertEquals("A".repeat(96), parsed.program)
        assertEquals("hash_abc123", parsed.interpreterHash)

        // 3. WAA/GenerateIT response parsing
        val itJson = """["CAESIGludGVncml0eV90b2tlbl92YWx1ZV8xMjM0NTY=",43200,36000,"fallback_token_9876543210"]"""
        val itResp = BotGuardPoTokenEngine.parseIntegrityTokenResponse(itJson)
        assertNotNull(itResp)
        assertEquals("CAESIGludGVncml0eV90b2tlbl92YWx1ZV8xMjM0NTY=", itResp!!.integrityToken)
        assertEquals(43_200L, itResp.estimatedTtlSecs)
        assertEquals("fallback_token_9876543210", itResp.websafeFallbackToken)

        // 4. Dual GVS + Per-Video Player PO Token extractor args include web.player & web_embedded.player
        val dualBundle = PoTokenManager.TokenBundle(
            poToken = "MnQ_GVS_TOKEN_12345678901234567890",
            visitorData = vis,
            source = "botguard_waa",
            updatedAtMs = System.currentTimeMillis(),
            isManual = false,
            playerPoToken = "MnQ_VID_PLAYER_TOKEN_0987654321098"
        )
        val dualArgs = PoTokenManager.buildYtDlpExtractorArgs(dualBundle)
        assertTrue(dualArgs.contains("mweb.player+MnQ_VID_PLAYER_TOKEN_0987654321098"))
        assertTrue(dualArgs.contains("web.player+MnQ_VID_PLAYER_TOKEN_0987654321098"))
        assertTrue(dualArgs.contains("web_embedded.player+MnQ_VID_PLAYER_TOKEN_0987654321098"))
    }

    @Test
    fun `SealYtDlpEngine builds super-fast multi-threaded stream-copy and -c_v copy FFmpeg passes`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val art = java.io.File(ctx.cacheDir, "test_cover.jpg")
        val inM4a = java.io.File(ctx.cacheDir, "in_audio.m4a")
        val inWebm = java.io.File(ctx.cacheDir, "in_audio.webm")
        val inMp4 = java.io.File(ctx.cacheDir, "in_video.mp4")
        val outMp3 = java.io.File(ctx.cacheDir, "out.mp3")
        val outM4a = java.io.File(ctx.cacheDir, "out.m4a")
        val outOpus = java.io.File(ctx.cacheDir, "out.opus")
        val outFlac = java.io.File(ctx.cacheDir, "out.flac")
        val outMp4 = java.io.File(ctx.cacheDir, "out.mp4")
        try {
            art.writeBytes(ByteArray(2048) { 0x42 })
            inM4a.writeBytes(ByteArray(128) { 0x11 })
            inWebm.writeBytes(ByteArray(128) { 0x22 })
            inMp4.writeBytes(ByteArray(128) { 0x33 })

            // 1. MP3 + Art uses -threads 0, -c:v copy (never slow mjpeg), and fast LAME -compression_level 7
            val (_, mp3Passes) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inM4a,
                outputFile = outMp3,
                targetFormat = "mp3",
                bitrateKbps = 320,
                artworkFile = art
            )
            assertEquals("mp3_cover_art", mp3Passes.first().id)
            val mp3Args = mp3Passes.first().args
            assertTrue(mp3Args.contains("-threads") && mp3Args[mp3Args.indexOf("-threads") + 1] == "0")
            assertTrue(mp3Args.contains("-c:v") && mp3Args[mp3Args.indexOf("-c:v") + 1] == "copy")
            assertFalse(mp3Args.contains("mjpeg"))
            assertTrue(mp3Args.contains("-compression_level") && mp3Args[mp3Args.indexOf("-compression_level") + 1] == "7")

            // 2. M4A + Art with M4A input uses zero-reencode m4a_copy_art (-c:a copy + -c:v copy)
            val (_, m4aPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inM4a,
                outputFile = outM4a,
                targetFormat = "m4a",
                bitrateKbps = 320,
                artworkFile = art
            )
            assertEquals("m4a_copy_art", m4aPasses.first().id)
            val m4aArgs = m4aPasses.first().args
            assertTrue(m4aArgs.contains("-c:a") && m4aArgs[m4aArgs.indexOf("-c:a") + 1] == "copy")
            assertTrue(m4aArgs.contains("-c:v") && m4aArgs[m4aArgs.indexOf("-c:v") + 1] == "copy")

            // 3. OPUS with WebM input uses instant opus_copy (-c:a copy)
            val (_, opusPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inWebm,
                outputFile = outOpus,
                targetFormat = "opus",
                bitrateKbps = 192
            )
            assertEquals("opus_copy", opusPasses.first().id)
            assertTrue(opusPasses.first().args.contains("copy"))

            // 4. FLAC uses fast -compression_level 2
            val (_, flacPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inM4a,
                outputFile = outFlac,
                targetFormat = "flac"
            )
            val flacArgs = flacPasses.first().args
            assertTrue(flacArgs.contains("-compression_level") && flacArgs[flacArgs.indexOf("-compression_level") + 1] == "2")

            // 5. MP4 at 720p when input is already 720p uses instant mp4_copy_all (-c copy) instead of libx264
            val (_, mp4NoScalePasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inMp4,
                outputFile = outMp4,
                targetFormat = "mp4",
                maxHeight = 720,
                inputVideoHeight = 720
            )
            assertEquals("mp4_copy_all", mp4NoScalePasses.first().id)
            val mp4CopyArgs = mp4NoScalePasses.first().args
            assertTrue(mp4CopyArgs.contains("-c:v") && mp4CopyArgs[mp4CopyArgs.indexOf("-c:v") + 1] == "copy")
            assertTrue(mp4CopyArgs.contains("-c:a") && mp4CopyArgs[mp4CopyArgs.indexOf("-c:a") + 1] == "copy")
            assertTrue(mp4CopyArgs.contains("-movflags") && mp4CopyArgs[mp4CopyArgs.indexOf("-movflags") + 1] == "+faststart")
            assertTrue(mp4NoScalePasses.any { it.id == "mp4_libx264" && it.args.contains("ultrafast") })
        } finally {
            art.delete(); inM4a.delete(); inWebm.delete(); inMp4.delete()
            outMp3.delete(); outM4a.delete(); outOpus.delete(); outFlac.delete(); outMp4.delete()
        }
    }

    @Test
    fun `SealYtDlpEngine uses mobile-safe timeouts, IPv6-safe default, and detects yt-dlp update triggers`() {
        val spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            rawExtractOnly = true
        )
        assertTrue(spec.options.contains("--socket-timeout" to "15"))
        assertTrue(spec.options.contains("--retries" to "3"))
        assertFalse(spec.options.any { it.first == "--force-ipv4" })
        assertFalse(spec.options.any { it.first == "--downloader" })

        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("ERROR: Signature extraction failed"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("This page needs to be reloaded"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("Precondition check failed"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("Unable to extract video data"))
        assertFalse(SealYtDlpEngine.needsYtDlpBinaryUpdate("Private video"))
    }

    @Test
    fun `Fast YouTube MP4 downloader avoids Safari HLS, uses 10M chunks, H264 faststart, and recovers unmerged fragments`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val videoSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 1080,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            clearCache = true
        )
        assertTrue(videoSpec.options.contains("--http-chunk-size" to "10M"))
        assertTrue(videoSpec.options.contains("--concurrent-fragments" to "6"))
        assertTrue(videoSpec.options.contains("--rm-cache-dir" to null))
        assertTrue(videoSpec.options.contains("--merge-output-format" to "mp4"))
        assertTrue(videoSpec.options.contains("--postprocessor-args" to "Merger+ffmpeg_o:-movflags +faststart"))
        assertTrue(videoSpec.options.contains("--format-sort" to "res:1080,proto:https,vcodec:h264,acodec:mp4a,ext:mp4:m4a"))
        assertTrue(videoSpec.formatSelector.contains("vcodec^=avc1"))
        assertTrue(videoSpec.formatSelector.contains("protocol!=m3u8_native"))
        assertFalse(videoSpec.extractorArgs.orEmpty().contains("web_safari"))

        // Unmerged yt-dlp fragment pair detection (tb_media.f137.mp4 + tb_media.f140.m4a)
        val tmpDir = java.io.File(ctx.cacheDir, "test_unmerged_frags").apply { mkdirs() }
        val vidFrag = java.io.File(tmpDir, "tb_media.f137.mp4")
        val audFrag = java.io.File(tmpDir, "tb_media.f140.m4a")
        val mergedMp4 = java.io.File(tmpDir, "tb_media.mp4")
        try {
            vidFrag.writeBytes(ByteArray(64_000) { 0x11 })
            audFrag.writeBytes(ByteArray(24_000) { 0x22 })
            assertTrue(SealYtDlpEngine.isUnmergedYtDlpFragment(vidFrag))
            assertTrue(SealYtDlpEngine.isUnmergedYtDlpFragment(audFrag))
            val pair = SealYtDlpEngine.findUnmergedVideoAudioPair(listOf(vidFrag, audFrag), probeTracks = false)
            assertNotNull(pair)
            assertEquals(vidFrag, pair!!.first)
            assertEquals(audFrag, pair.second)

            // When final merged tb_media.mp4 exists, no fragment recovery is triggered
            mergedMp4.writeBytes(ByteArray(80_000) { 0x33 })
            assertNull(SealYtDlpEngine.findUnmergedVideoAudioPair(listOf(vidFrag, audFrag, mergedMp4), probeTracks = false))
        } finally {
            tmpDir.deleteRecursively()
        }

        // VideoIntegrityVerifier validates ISO BMFF ftyp header, rejects HTML/corrupt data, and formats specs
        val validMp4Header = byteArrayOf(
            0x00, 0x00, 0x00, 0x20,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )
        assertTrue(VideoIntegrityVerifier.isValidVideoContainerHeader(validMp4Header, "mp4"))
        assertFalse(VideoIntegrityVerifier.isValidVideoContainerHeader("<html>403 Forbidden</html>".toByteArray(), "mp4"))
        assertFalse(VideoIntegrityVerifier.isValidVideoContainerHeader(ByteArray(16) { 0x00 }, "mp4"))
        assertEquals("H.264", VideoIntegrityVerifier.friendlyCodecLabel("video/avc"))
        assertEquals("AAC", VideoIntegrityVerifier.friendlyCodecLabel("audio/mp4a-latm"))

        val sampleReport = VideoIntegrityVerifier.VerifiedVideoReport(
            valid = true,
            containerValid = true,
            hasVideoTrack = true,
            hasAudioTrack = true,
            width = 1920,
            height = 1080,
            durationMs = 222_000L,
            videoCodec = "H.264",
            audioCodec = "AAC"
        )
        assertEquals("1080p · H.264+AAC · 3:42", sampleReport.formatBadge())

        // Adaptive InnerTube selection prefers H.264 (avc1) over AV1 (av01) at equal 1080p height for fast stream-copy mux
        val dualCodecJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Dual Codec 1080p", "author": "Artist" },
              "streamingData": {
                "formats": [],
                "adaptiveFormats": [
                  { "mimeType": "video/mp4; codecs=\"av01.0.08M.08\"", "height": 1080, "url": "https://rr1.googlevideo.com/videoplayback?itag=399&clen=18000000" },
                  { "mimeType": "video/mp4; codecs=\"avc1.640028\"", "height": 1080, "url": "https://rr1.googlevideo.com/videoplayback?itag=137&clen=22000000" },
                  { "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 130000, "url": "https://rr1.googlevideo.com/videoplayback?itag=140&clen=3500000" }
                ]
              }
            }
        """.trimIndent()
        val picked = YouTubeGatewayClient.parseInnerTubePlayerResponse(
            body = dualCodecJson,
            gatewayLabel = "InnerTube VR",
            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
            wantVideo = true,
            maxHeight = 1080
        )
        assertNotNull(picked)
        assertTrue(picked!!.streamUrl.contains("itag=137"))
    }

    @Test
    fun `yt-dlp 2K 4K format spec, JS runtime arg, --fixup, and 2026 challenge update triggers work cleanly`() {
        assertEquals(1440, ConversionFormats.validateHeight(1440))
        assertEquals(2160, ConversionFormats.validateHeight(2160))

        val spec4k = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 2160,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            enableRemoteEjs = true,
            jsRuntimeArg = "quickjs:/data/app/libqjs.so"
        )
        assertTrue(spec4k.formatSelector.contains("height<=2160"))
        // 4K/2K must NOT force H.264/avc1 (YouTube serves 1440p/2160p in VP9/AV1)
        assertFalse(spec4k.formatSelector.contains("vcodec^=avc1"))
        assertTrue(spec4k.options.contains("--fixup" to "detect_or_warn"))
        assertTrue(spec4k.options.contains("--remote-components" to "ejs:github"))
        // Wrapper (YoutubeDL.executeImpl) injects --js-runtimes unconditionally; app must not duplicate it
        assertFalse(spec4k.options.any { it.first == "--js-runtimes" })
        assertTrue(spec4k.options.contains("--format-sort" to "res:2160,proto:https,acodec:mp4a,ext:mp4:m4a"))

        // Modern 2025/2026 yt-dlp YouTube breakage triggers
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("ERROR: [youtube] n challenge solving failed"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("WARNING: Only images are available for download"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("YouTube is forcing SABR streaming for this client"))
        assertTrue(SealYtDlpEngine.needsYtDlpBinaryUpdate("Failed to extract any player response"))
    }

    @Test
    fun `FFmpeg Probe-Edit-Verify skips bad stream copies, builds 2-pass linear EBU R128 loudnorm, and adds HD mux resilience`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val inMp4 = java.io.File(ctx.cacheDir, "probe_test.mp4")
        val inAac = java.io.File(ctx.cacheDir, "probe_test.aac")
        val inWebm = java.io.File(ctx.cacheDir, "probe_test.webm")
        val outM4a = java.io.File(ctx.cacheDir, "probe_out.m4a")
        val outMp4 = java.io.File(ctx.cacheDir, "probe_out.mp4")
        val outOpus = java.io.File(ctx.cacheDir, "probe_out.opus")
        try {
            inMp4.writeBytes(ByteArray(128) { 0x11 })
            inAac.writeBytes(ByteArray(128) { 0x22 })
            inWebm.writeBytes(ByteArray(128) { 0x33 })

            // 1. Probed MP4 containing Opus audio MUST NOT blindly run mp4_copy_all or m4a_copy
            val opusInMp4Probe = VideoIntegrityVerifier.MediaProbeResult(
                hasVideo = true, hasAudio = true,
                videoCodec = "H.264", audioCodec = "OPUS",
                videoMime = "video/avc", audioMime = "audio/opus",
                width = 1920, height = 1080, sampleRate = 48000, channels = 2, durationMs = 120_000L
            )
            val (_, mp4Passes) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inMp4,
                outputFile = outMp4,
                targetFormat = "mp4",
                probe = opusInMp4Probe
            )
            assertFalse(mp4Passes.any { it.id == "mp4_copy_all" })
            assertEquals("mp4_copy_aac", mp4Passes.first().id)

            val (_, m4aFromOpusPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inMp4,
                outputFile = outM4a,
                targetFormat = "m4a",
                probe = opusInMp4Probe
            )
            assertFalse(m4aFromOpusPasses.any { it.id == "m4a_copy" })

            // 2. Raw ADTS .aac copied into .m4a automatically injects -bsf:a aac_adtstoasc
            val aacProbe = VideoIntegrityVerifier.MediaProbeResult(
                hasVideo = false, hasAudio = true,
                videoCodec = "", audioCodec = "AAC",
                videoMime = "", audioMime = "audio/mp4a-latm",
                width = 0, height = 0, sampleRate = 44100, channels = 2, durationMs = 90_000L
            )
            val (_, m4aFromAacPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inAac,
                outputFile = outM4a,
                targetFormat = "m4a",
                probe = aacProbe
            )
            assertEquals("m4a_copy", m4aFromAacPasses.first().id)
            assertTrue(m4aFromAacPasses.first().args.contains("-bsf:a"))
            assertTrue(m4aFromAacPasses.first().args.contains("aac_adtstoasc"))

            // 3. Probed Vorbis WebM MUST NOT blindly stream-copy to .opus
            val vorbisProbe = VideoIntegrityVerifier.MediaProbeResult(
                hasVideo = false, hasAudio = true,
                videoCodec = "", audioCodec = "Vorbis",
                videoMime = "", audioMime = "audio/vorbis",
                width = 0, height = 0, sampleRate = 44100, channels = 2, durationMs = 90_000L
            )
            val (_, opusFromVorbis) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inWebm,
                outputFile = outOpus,
                targetFormat = "opus",
                probe = vorbisProbe
            )
            assertFalse(opusFromVorbis.any { it.id == "opus_copy" })

            // 4. 2-pass EBU R128 loudnorm JSON parser + linear filter + trim -avoid_negative_ts make_zero
            val sampleLoudnormStderr = """
                [Parsed_loudnorm_0 @ 0x1234]
                {
                    "input_i" : "-18.42",
                    "input_tp" : "-2.15",
                    "input_lra" : "7.30",
                    "input_thresh" : "-28.91",
                    "output_i" : "-14.01",
                    "target_offset" : "0.38"
                }
            """.trimIndent()
            val stats = SealYtDlpEngine.parseLoudnormStats(sampleLoudnormStderr)
            assertNotNull(stats)
            val linearFilter = SealYtDlpEngine.buildTwoPassLoudnormFilter(stats!!)
            assertTrue(linearFilter.contains("linear=true"))
            assertTrue(linearFilter.contains("measured_I=-18.42"))
            assertTrue(linearFilter.contains("offset=0.38"))

            val (_, trimmedNormPasses) = SealYtDlpEngine.buildTranscodePasses(
                ffmpegPath = "/bin/ffmpeg",
                inputFile = inMp4,
                outputFile = outM4a,
                targetFormat = "m4a",
                normalizeLoudness = true,
                trimStartSec = 10.0,
                trimEndSec = 45.0,
                measuredLoudnormFilter = linearFilter
            )
            val firstArgs = trimmedNormPasses.first().args
            assertTrue(firstArgs.contains(linearFilter))
            assertTrue(firstArgs.contains("-avoid_negative_ts"))
            assertTrue(firstArgs.contains("make_zero"))

            // 5. Resilient HD mux args include +genpts, max_muxing_queue_size 1024, make_zero, and ADTS fixup
            val muxArgs = SealYtDlpEngine.buildMuxCommandArgs(
                ffmpegPath = "/bin/ffmpeg",
                strategyId = ConversionPriorityMemory.MUX_FFMPEG_COPY,
                videoFile = inMp4,
                audioFile = inAac,
                outputFile = outMp4,
                title = "4K Track"
            )
            assertTrue(muxArgs.contains("-fflags") && muxArgs.contains("+genpts"))
            assertTrue(muxArgs.contains("-max_muxing_queue_size") && muxArgs.contains("1024"))
            assertTrue(muxArgs.contains("-avoid_negative_ts") && muxArgs.contains("make_zero"))
            assertTrue(muxArgs.contains("-bsf:a") && muxArgs.contains("aac_adtstoasc"))

            // 6. Post-edit audio container magic-byte verification
            assertTrue(VideoIntegrityVerifier.isValidAudioContainerHeader("ID3\u0003\u0000\u0000\u0000\u0000".toByteArray(), "mp3"))
            assertTrue(VideoIntegrityVerifier.isValidAudioContainerHeader(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00), "mp3"))
            assertTrue(VideoIntegrityVerifier.isValidAudioContainerHeader("RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray(), "wav"))
            assertTrue(VideoIntegrityVerifier.isValidAudioContainerHeader("fLaC\u0000\u0000\u0000\u0022".toByteArray(), "flac"))
            assertTrue(VideoIntegrityVerifier.isValidAudioContainerHeader("OggS\u0000\u0002\u0000\u0000".toByteArray(), "opus"))
            assertFalse(VideoIntegrityVerifier.isValidAudioContainerHeader("<html>error</html>".toByteArray(), "mp3"))
            assertFalse(VideoIntegrityVerifier.isValidAudioContainerHeader(ByteArray(16) { 0x00 }, "wav"))
        } finally {
            inMp4.delete(); inAac.delete(); inWebm.delete()
            outM4a.delete(); outMp4.delete(); outOpus.delete()
        }
    }

    @Test
    fun `Cobalt v11 request builder and local-processing merge + picker response parser work cleanly`() {
        val req4k = YouTubeGatewayClient.buildCobaltRequestPayload(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            maxHeight = 2160
        )
        assertEquals("2160", req4k.getString("videoQuality"))
        assertEquals("vp9", req4k.getString("youtubeVideoCodec"))
        assertEquals("preferred", req4k.getString("localProcessing"))

        val reqAuto = YouTubeGatewayClient.buildCobaltRequestPayload(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            maxHeight = 0
        )
        assertEquals("max", reqAuto.getString("videoQuality"))
        assertEquals("h264", reqAuto.getString("youtubeVideoCodec"))

        // Cobalt v11 local-processing merge response -> paired video + audio tunnels for on-device FFmpeg muxing
        val localMergeJson = """
            {
              "status": "local-processing",
              "type": "merge",
              "service": "youtube",
              "tunnel": [
                "https://cobalt.example/tunnel?id=vid1080",
                "https://cobalt.example/tunnel?id=aud140"
              ],
              "output": {
                "type": "video/mp4",
                "filename": "NCS_Track.mp4",
                "metadata": { "title": "On & On", "artist": "Cartoon" }
              }
            }
        """.trimIndent()
        val merged = YouTubeGatewayClient.parseCobaltStreamResponse(localMergeJson, "Fallback", wantVideo = true)
        assertNotNull(merged)
        assertEquals("https://cobalt.example/tunnel?id=vid1080", merged!!.streamUrl)
        assertEquals("https://cobalt.example/tunnel?id=aud140", merged.pairedAudioUrl)
        assertEquals("On & On", merged.title)
        assertEquals("Cartoon", merged.author)

        // Cobalt v11 picker response selects audio track when wantVideo = false
        val pickerJson = """
            {
              "status": "picker",
              "audio": "https://cobalt.example/tunnel?id=audio_pick",
              "audioFilename": "Picked_Audio.m4a",
              "picker": [{ "type": "video", "url": "https://cobalt.example/tunnel?id=vid_pick" }]
            }
        """.trimIndent()
        val pickedAudio = YouTubeGatewayClient.parseCobaltStreamResponse(pickerJson, "Fallback", wantVideo = false)
        assertNotNull(pickedAudio)
        assertEquals("https://cobalt.example/tunnel?id=audio_pick", pickedAudio!!.streamUrl)
        assertEquals("Picked Audio", pickedAudio.title)
    }
}
