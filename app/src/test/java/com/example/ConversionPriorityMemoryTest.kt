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
}
