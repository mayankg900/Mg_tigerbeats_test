package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeoutException

/**
 * Verification tests for TBS-INFRA-YTDLP-001:
 * - V9: statusJson exposes ffmpegPath, ffprobePath, ffmpegVersion, ytDlpVersion
 * - V10: buildCommandSpec never duplicates wrapper-injected --js-runtimes
 * - V11: evaluateRuntimeReadiness enforces all 4 prerequisites strictly
 * - V12: waitForProcessWithTimeout enforces hard timeouts and throws TimeoutException
 * - V6: verifyAndRepairRequiredSymlinks repairs missing/stub links cleanly
 */
@RunWith(RobolectricTestRunner::class)
class SealRuntimeAuditFixTest {

    private fun writeFakeElf(file: File, size: Int = 16384): File {
        val bytes = ByteArray(size)
        bytes[0] = 0x7F.toByte()
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        file.writeBytes(bytes)
        return file
    }

    private fun createHealthyFixture(root: File): Pair<File, File> {
        val packagesRoot = File(root, "packages")
        val pyLib = File(packagesRoot, "python/usr/lib").apply { mkdirs() }
        val ffLib = File(packagesRoot, "ffmpeg/usr/lib").apply { mkdirs() }
        val ytDir = File(root, "yt-dlp").apply { mkdirs() }

        val pyZReal = writeFakeElf(File(pyLib, "libz.so.1.3.1"), 8192)
        val ffZReal = writeFakeElf(File(ffLib, "libz.so.1.3.1"), 8192)
        val avCodecReal = writeFakeElf(File(ffLib, "libavcodec.so.61.19.101"), 32768)
        writeFakeElf(File(ffLib, "libavdevice.so.61.3.100"), 16384)
        writeFakeElf(File(ffLib, "libavfilter.so.10.4.100"), 16384)
        writeFakeElf(File(ffLib, "libavformat.so.61.7.100"), 16384)
        writeFakeElf(File(ffLib, "libavutil.so.59.39.100"), 16384)
        writeFakeElf(File(ffLib, "libswresample.so.5.3.100"), 16384)
        writeFakeElf(File(ffLib, "libswscale.so.8.3.100"), 16384)
        writeFakeElf(File(ffLib, "libpostproc.so.58.3.100"), 16384)
        writeFakeElf(File(ffLib, "libmp3lame.so.0.0.0"), 16384)

        Files.createSymbolicLink(File(pyLib, "libz.so.1").toPath(), File(pyZReal.name).toPath())
        Files.createSymbolicLink(File(pyLib, "libz.so").toPath(), File(pyZReal.name).toPath())
        Files.createSymbolicLink(File(ffLib, "libz.so.1").toPath(), File(ffZReal.name).toPath())
        Files.createSymbolicLink(File(ffLib, "libz.so").toPath(), File(ffZReal.name).toPath())
        Files.createSymbolicLink(File(ffLib, "libavcodec.so.61").toPath(), File(avCodecReal.name).toPath())
        Files.createSymbolicLink(File(ffLib, "libavdevice.so.61").toPath(), File("libavdevice.so.61.3.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libavfilter.so.10").toPath(), File("libavfilter.so.10.4.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libavformat.so.61").toPath(), File("libavformat.so.61.7.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libavutil.so.59").toPath(), File("libavutil.so.59.39.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libswresample.so.5").toPath(), File("libswresample.so.5.3.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libswscale.so.8").toPath(), File("libswscale.so.8.3.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libpostproc.so.58").toPath(), File("libpostproc.so.58.3.100").toPath())
        Files.createSymbolicLink(File(ffLib, "libmp3lame.so.0").toPath(), File("libmp3lame.so.0.0.0").toPath())

        val ytScript = File(ytDir, "yt-dlp").apply { writeBytes(ByteArray(1024) { '#'.code.toByte() }) }
        return packagesRoot to ytScript
    }

    @Test
    fun `V11 readiness returns true only when all 4 prerequisites exist and are valid`() {
        val tmp = Files.createTempDirectory("tbs_readiness_ok").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            assertTrue(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V11 readiness returns false when python libz_so_1 is missing or stubbed`() {
        val tmp = Files.createTempDirectory("tbs_readiness_pyz1").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            val libZ1 = File(packagesRoot, "python/usr/lib/libz.so.1")
            libZ1.delete()
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))

            // Plain-text ZipInputStream stub must also fail
            libZ1.writeText("libz.so.1.3.1")
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V11 readiness returns false when python libz_so is missing`() {
        val tmp = Files.createTempDirectory("tbs_readiness_pyz").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            File(packagesRoot, "python/usr/lib/libz.so").delete()
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V11 readiness returns false when yt-dlp script is missing or empty`() {
        val tmp = Files.createTempDirectory("tbs_readiness_yt").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            ytScript.writeBytes(ByteArray(0))
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))

            ytScript.delete()
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V11 readiness returns false when ffmpeg libavcodec_so_61 is missing`() {
        val tmp = Files.createTempDirectory("tbs_readiness_av").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            File(packagesRoot, "ffmpeg/usr/lib/libavcodec.so.61").delete()
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V6 symlink repair restores deleted and stub-corrupted critical links`() {
        val tmp = Files.createTempDirectory("tbs_symlink_repair").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            val pyZ1 = File(packagesRoot, "python/usr/lib/libz.so.1")
            val ffCodec = File(packagesRoot, "ffmpeg/usr/lib/libavcodec.so.61")
            pyZ1.delete()
            pyZ1.writeText("libz.so.1.3.1") // simulate ZipInputStream corruption
            ffCodec.delete()

            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
            val repaired = SealYtDlpEngine.verifyAndRepairRequiredSymlinks(packagesRoot)
            assertTrue(repaired)
            assertTrue(SealYtDlpEngine.isValidLibEntry(pyZ1))
            assertTrue(SealYtDlpEngine.isValidLibEntry(ffCodec))
            assertTrue(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V10 buildCommandSpec never duplicates wrapper-injected js-runtimes`() {
        val spec = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            enableRemoteEjs = true,
            jsRuntimeArg = "quickjs:/data/app/libqjs.so"
        )
        assertEquals(0, spec.options.count { it.first == "--js-runtimes" })
    }

    @Test
    fun `V9 statusJson includes diagnostic keys`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val json = JSONObject(SealYtDlpEngine.statusJson(ctx))
        assertTrue(json.has("ffmpegPath"))
        assertTrue(json.has("ffmpegLocationDir"))
        assertTrue(json.has("ffprobePath"))
        assertTrue(json.has("ffmpegVersion"))
        assertTrue(json.has("ytDlpVersion"))
    }

    @Test
    fun `Phase 2 findFfmpegLocationDir ignores nonexistent usr bin ffmpeg path`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fakeUsrBin = File(ctx.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin").apply { mkdirs() }
        val fakeFfmpeg = File(fakeUsrBin, "ffmpeg")
        try {
            writeFakeElf(fakeFfmpeg, 4096)
            fakeFfmpeg.setExecutable(true)
            val resolved = SealYtDlpEngine.findFfmpegLocationDir(ctx)
            assertFalse(
                "findFfmpegLocationDir must not return legacy usr/bin/ffmpeg directory",
                resolved?.absolutePath?.contains("usr/bin") == true
            )
            val resolvedBin = SealYtDlpEngine.findBundledFfmpegBinary(ctx)
            assertFalse(
                "findBundledFfmpegBinary must not return legacy usr/bin/ffmpeg binary",
                resolvedBin?.absolutePath?.contains("usr/bin/ffmpeg") == true
            )
        } finally {
            fakeUsrBin.parentFile?.parentFile?.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `Phase 2 parseFfprobeJson and canStreamCopyToFormat drive Stream-Copy Fast accurately`() {
        val ffprobeSample = """
            {
              "streams": [
                { "index": 0, "codec_type": "video", "codec_name": "mjpeg", "width": 500, "height": 500, "disposition": { "attached_pic": 1 } },
                { "index": 1, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080, "duration": "124.5" },
                { "index": 2, "codec_type": "audio", "codec_name": "aac", "sample_rate": "48000", "channels": 2, "duration": "124.5" }
              ],
              "format": {
                "format_name": "mov,mp4,m4a,3gp,3g2,mj2",
                "duration": "124.5"
              }
            }
        """.trimIndent()
        val parsed = SealYtDlpEngine.parseFfprobeJson(ffprobeSample)
        assertTrue(parsed != null)
        assertEquals("H.264", parsed!!.videoCodec)
        assertEquals("AAC", parsed.audioCodec)
        assertEquals(1920, parsed.width)
        assertEquals(1080, parsed.height)
        assertEquals(48000, parsed.sampleRate)
        assertEquals(2, parsed.channels)
        assertEquals("mov,mp4,m4a,3gp,3g2,mj2", parsed.containerFormat)
        assertTrue(SealYtDlpEngine.canStreamCopyToFormat("mp4", parsed, "mp4"))
        assertTrue(SealYtDlpEngine.canStreamCopyToFormat("m4a", parsed, "mp4"))
        assertFalse(SealYtDlpEngine.canStreamCopyToFormat("mp4", parsed, "mp4", hasDsp = true))
        assertFalse(SealYtDlpEngine.canStreamCopyToFormat("mp4", parsed, "mp4", needsDownscale = true))
        assertFalse(SealYtDlpEngine.canStreamCopyToFormat("opus", parsed, "mp4"))

        val mkvVp9Opus = parsed.copy(videoCodec = "VP9", audioCodec = "OPUS", containerFormat = "matroska,webm")
        assertFalse(SealYtDlpEngine.canStreamCopyToFormat("mp4", mkvVp9Opus, "mkv"))
        assertTrue(SealYtDlpEngine.canStreamCopyToFormat("opus", mkvVp9Opus, "mkv"))
    }

    @Test
    fun `V12 waitForProcessWithTimeout throws TimeoutException for hung process and succeeds for fast process`() {
        val fastProc = ProcessBuilder("true").start()
        SealYtDlpEngine.waitForProcessWithTimeout(fastProc, 2_000L, "fast_true")
        assertEquals(0, fastProc.exitValue())

        val hungProc = ProcessBuilder("sleep", "10").start()
        try {
            SealYtDlpEngine.waitForProcessWithTimeout(hungProc, 250L, "hung_sleep")
            fail("Expected TimeoutException for hung process")
        } catch (expected: TimeoutException) {
            assertTrue(expected.message.orEmpty().contains("timed out"))
        } finally {
            hungProc.destroyForcibly()
        }
    }

    @Test
    fun `V13 repairAllSonameLinksInDir heals all 8 plain-text FFmpeg SONAME stubs without ZIP metadata`() {
        val tmp = Files.createTempDirectory("tbs_soname_stubs").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            val ffLib = File(packagesRoot, "ffmpeg/usr/lib")
            val brokenEight = listOf(
                "libavdevice.so.61" to "libavdevice.so.61.3.100",
                "libavfilter.so.10" to "libavfilter.so.10.4.100",
                "libavformat.so.61" to "libavformat.so.61.7.100",
                "libavutil.so.59" to "libavutil.so.59.39.100",
                "libswresample.so.5" to "libswresample.so.5.3.100",
                "libswscale.so.8" to "libswscale.so.8.3.100",
                "libpostproc.so.58" to "libpostproc.so.58.3.100",
                "libmp3lame.so.0" to "libmp3lame.so.0.0.0"
            )
            // Reproduce exact screenshot failure: 8 SONAMEs replaced with plain-text stubs
            for ((soname, target) in brokenEight) {
                val f = File(ffLib, soname)
                f.delete()
                f.writeText(target)
            }
            assertFalse(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))

            val repairedAll = SealYtDlpEngine.verifyAndRepairRequiredSymlinks(packagesRoot)
            assertTrue("Expected all 10 FFmpeg SONAMEs to repair cleanly", repairedAll)
            for ((soname, _) in brokenEight) {
                assertTrue("Expected valid ELF after repair: $soname", SealYtDlpEngine.isValidElfLibrary(File(ffLib, soname)))
            }
            assertTrue(SealYtDlpEngine.evaluateRuntimeReadiness(packagesRoot, ytScript))

            // Also verify recovery when the 8 SONAME links are completely deleted
            for ((soname, _) in brokenEight) {
                File(ffLib, soname).delete()
            }
            assertTrue(SealYtDlpEngine.repairAllSonameLinksInDir(ffLib) >= 8)
            for ((soname, _) in brokenEight) {
                assertTrue("Expected valid ELF after dynamic pairing: $soname", SealYtDlpEngine.isValidElfLibrary(File(ffLib, soname)))
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V14 diagnoseMissingPrerequisites reports exact missing FFmpeg SONAME instead of static message`() {
        val tmp = Files.createTempDirectory("tbs_missing_diag").toFile()
        try {
            val (packagesRoot, ytScript) = createHealthyFixture(tmp)
            File(packagesRoot, "ffmpeg/usr/lib/libavdevice.so.61").delete()
            File(packagesRoot, "ffmpeg/usr/lib/libavformat.so.61").delete()
            val missing = SealYtDlpEngine.diagnoseMissingPrerequisites(packagesRoot, ytScript)
            assertTrue(missing.contains("ffmpeg/libavdevice.so.61"))
            assertTrue(missing.contains("ffmpeg/libavformat.so.61"))
            assertFalse(missing.contains("ffmpeg/libavcodec.so.61"))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `V15 formatDetailedError preserves both Fast Engine and Gateway reasons without truncating at pipe`() {
        val err = IllegalStateException(
            "Fast Engine: yt-dlp engine unavailable (Missing: ffmpeg/libavdevice.so.61) | Gateway: HTTP error 403 on all clients"
        )
        val formatted = ConversionFailure.formatDetailedError(err)
        assertTrue(formatted.contains("Fast Engine:"))
        assertTrue(formatted.contains("Gateway: HTTP error 403"))
    }
}
