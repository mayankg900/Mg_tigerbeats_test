package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConversionPriorityMemoryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConversionPriorityMemory.clear(context)
    }

    @Test
    fun `first run preserves natural default FFmpeg pass order`() {
        val defaults = listOf("mp4_copy_aac", "mp4_libx264", "mp4_mpeg4")
        val ordered = ConversionPriorityMemory.prioritize(
            context,
            ConversionPriorityMemory.BUCKET_FFMPEG_MP4_FULL,
            defaults
        ) { it }
        assertEquals(defaults, ordered)
        assertNull(ConversionPriorityMemory.preferredId(context, ConversionPriorityMemory.BUCKET_FFMPEG_MP4_FULL))
    }

    @Test
    fun `last working FFmpeg set becomes #1 priority and persists across app restarts`() {
        val bucket = ConversionPriorityMemory.BUCKET_FFMPEG_MP3
        val defaults = listOf("mp3_direct", "mp3_norm_44k", "mp3_resilient")

        // Suppose pass 1 failed on this device and pass 2 succeeded.
        ConversionPriorityMemory.recordFailure(context, bucket, "mp3_direct")
        ConversionPriorityMemory.recordSuccess(context, bucket, "mp3_norm_44k")

        // Simulate app restart by dropping the in-memory cache so SharedPreferences must rehydrate.
        ConversionPriorityMemory.resetInMemoryCacheForTests()

        val nextRun = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(listOf("mp3_norm_44k", "mp3_resilient", "mp3_direct"), nextRun)
        assertEquals("mp3_norm_44k", ConversionPriorityMemory.preferredId(context, bucket))
    }

    @Test
    fun `if preferred FFmpeg set later fails it automatically demotes behind next compatible set`() {
        val bucket = ConversionPriorityMemory.BUCKET_HD_MUX
        val defaults = listOf(
            ConversionPriorityMemory.MUX_FFMPEG_COPY,
            ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC,
            ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER
        )

        // Initially vcopy_aac worked best.
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC)
        assertEquals(
            ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC,
            ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }.first()
        )

        // Later vcopy_aac fails and native MediaMuxer succeeds.
        ConversionPriorityMemory.recordFailure(context, bucket, ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC)
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER)

        val reordered = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER, reordered[0])
        assertEquals(ConversionPriorityMemory.MUX_FFMPEG_COPY, reordered[1])
        assertEquals(ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC, reordered[2])
    }

    @Test
    fun `online engine priority promotes fallback engine automatically when primary fails`() {
        val bucket = ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_AUDIO
        val defaults = listOf(
            ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
            ConversionPriorityMemory.ENGINE_FAST_GATEWAY
        )

        ConversionPriorityMemory.recordFailure(context, bucket, ConversionPriorityMemory.ENGINE_SEAL_YTDLP)
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_FAST_GATEWAY)

        ConversionPriorityMemory.resetInMemoryCacheForTests()
        val nextRun = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(
            listOf(ConversionPriorityMemory.ENGINE_FAST_GATEWAY, ConversionPriorityMemory.ENGINE_SEAL_YTDLP),
            nextRun
        )
    }

    @Test
    fun `gateway label maps cleanly back to canonical InnerTubeClientProfile IDs`() {
        assertEquals("ANDROID_VR", YouTubeGatewayClient.profileIdFromGatewayName("InnerTube VR"))
        assertEquals("TV_EMBEDDED", YouTubeGatewayClient.profileIdFromGatewayName("InnerTube TV Embed HLS"))
        assertEquals("TV_SIMPLY", YouTubeGatewayClient.profileIdFromGatewayName("InnerTube TV"))
        assertEquals("WEB_EMBEDDED", YouTubeGatewayClient.profileIdFromGatewayName("InnerTube Embed"))
        assertNull(YouTubeGatewayClient.profileIdFromGatewayName("Piped"))
    }

    @Test
    fun `proven high-win-rate engine beats a 1-off recent fluke and persists full stats`() {
        val bucket = ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_AUDIO
        val defaults = listOf(
            ConversionPriorityMemory.ENGINE_NEWPIPE,
            ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
            ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
            ConversionPriorityMemory.ENGINE_FAST_GATEWAY
        )

        repeat(8) {
            ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO, latencyMs = 1400L)
        }
        // Recent 1-off fluke should not beat an 8/8 proven winner.
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_FAST_GATEWAY, latencyMs = 1500L)

        ConversionPriorityMemory.resetInMemoryCacheForTests()

        val ranked = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO, ranked[0])
        assertEquals(ConversionPriorityMemory.ENGINE_FAST_GATEWAY, ranked[1])

        val stats = ConversionPriorityMemory.getStats(context, bucket, ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO)
        assertEquals(8, stats.successCount)
        assertEquals(0, stats.failCount)
        assertEquals(0, stats.failStreak)
        assertEquals(true, stats.lastSuccessMs > 0L)
        assertEquals(true, stats.avgLatencyMs > 0L)
    }

    @Test
    fun `single failure lowers proven winner slightly while 2 consecutive failures hard-demote behind healthy engines`() {
        val bucket = ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_VIDEO
        val defaults = listOf(
            ConversionPriorityMemory.ENGINE_NEWPIPE,
            ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
            ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
            ConversionPriorityMemory.ENGINE_FAST_GATEWAY
        )

        repeat(10) {
            ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_NEWPIPE, latencyMs = 500L)
        }
        // 1 transient failure penalizes slightly without erasing a proven winner behind unseen engines.
        ConversionPriorityMemory.recordFailure(context, bucket, ConversionPriorityMemory.ENGINE_NEWPIPE)
        val afterOneFail = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(ConversionPriorityMemory.ENGINE_NEWPIPE, afterOneFail[0])

        // 2nd consecutive failure hard-demotes behind ALL healthy engines.
        ConversionPriorityMemory.recordFailure(context, bucket, ConversionPriorityMemory.ENGINE_NEWPIPE)
        ConversionPriorityMemory.resetInMemoryCacheForTests()
        val afterTwoFails = ConversionPriorityMemory.prioritize(context, bucket, defaults) { it }
        assertEquals(
            listOf(
                ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                ConversionPriorityMemory.ENGINE_FAST_GATEWAY,
                ConversionPriorityMemory.ENGINE_NEWPIPE
            ),
            afterTwoFails
        )
    }

    @Test
    fun `faster average latency breaks ties between equal win-rate Quadra engines`() {
        val bucket = ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_AUDIO
        val defaults = listOf(
            ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
            ConversionPriorityMemory.ENGINE_NEWPIPE
        )
        // Record slow first, fast second, then equal wins without letting MRU alone decide the test logic.
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_NEWPIPE, latencyMs = 400L)
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_SEAL_YTDLP, latencyMs = 8000L)
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_NEWPIPE, latencyMs = 350L)
        ConversionPriorityMemory.recordSuccess(context, bucket, ConversionPriorityMemory.ENGINE_SEAL_YTDLP, latencyMs = 8000L)

        // Compare direct weighted score with identical stats except avgLatencyMs.
        val fastScore = ConversionPriorityMemory.computeWeightedScore(
            ConversionPriorityMemory.StrategyStats(successCount = 5, failCount = 0, avgLatencyMs = 400L),
            isMostRecentWinner = false
        )
        val slowScore = ConversionPriorityMemory.computeWeightedScore(
            ConversionPriorityMemory.StrategyStats(successCount = 5, failCount = 0, avgLatencyMs = 8000L),
            isMostRecentWinner = false
        )
        assertEquals(true, fastScore > slowScore)

        val quadra = ConversionService.resolveQuadraEngineOrder(
            context = context,
            engineBucket = bucket,
            downloadEngineMode = ReVancedEngine.ENGINE_AUTO_HYBRID,
            preferYtDlpEngine = false,
            isYouTube = true
        )
        assertEquals(4, quadra.size)
        assertEquals(
            setOf(
                ConversionPriorityMemory.ENGINE_NEWPIPE,
                ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                ConversionPriorityMemory.ENGINE_FAST_GATEWAY
            ),
            quadra.toSet()
        )
    }

    @Test
    fun `YTDLnis Turbo command spec sets 8 fragments, 10 retries, metadata, and chapter flags safely`() {
        val mp4Spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = true,
            quality = 1080,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            turboMode = true,
            targetContainerExt = "mp4"
        )
        assertEquals(true, mp4Spec.options.contains("--concurrent-fragments" to "8"))
        assertEquals(true, mp4Spec.options.contains("--retries" to "10"))
        assertEquals(true, mp4Spec.options.contains("--fragment-retries" to "10"))
        assertEquals(true, mp4Spec.options.contains("--socket-timeout" to "15"))
        assertEquals(true, mp4Spec.options.contains("--buffer-size" to "16K"))
        assertEquals(true, mp4Spec.options.contains("--no-mtime" to null))
        assertEquals(true, mp4Spec.options.contains("--embed-metadata" to null))
        assertEquals(true, mp4Spec.options.contains("--add-chapters" to null))

        val wavSpec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            ffmpegAvailable = true,
            turboMode = true,
            targetContainerExt = "wav"
        )
        assertEquals(true, wavSpec.options.contains("--concurrent-fragments" to "8"))
        assertEquals(false, wavSpec.options.contains("--add-chapters" to null))
    }

    @Test
    fun `YouTubeActivity background playback script covers visibility, prompts, and MediaSession sync`() {
        val js = YouTubeActivity.BG_PLAY_JS
        assertEquals(true, js.contains("document,'hidden'"))
        assertEquals(true, js.contains("document,'visibilityState'"))
        assertEquals(true, js.contains("webkitvisibilitychange"))
        assertEquals(true, js.contains("continue watching"))
        assertEquals(true, js.contains("onPlaybackStateChanged"))
    }
}
