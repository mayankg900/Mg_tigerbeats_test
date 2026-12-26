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

    private fun createHealthyFixture(root: File): Pair<File, File> {
        val packagesRoot = File(root, "packages")
        val pyLib = File(packagesRoot, "python/usr/lib").apply { mkdirs() }
        val ffLib = File(packagesRoot, "ffmpeg/usr/lib").apply { mkdirs() }
        val ytDir = File(root, "yt-dlp").apply { mkdirs() }

        val pyZReal = File(pyLib, "libz.so.1.3.1").apply { writeBytes(ByteArray(8192) { 0x7F }) }
        val ffZReal = File(ffLib, "libz.so.1.3.1").apply { writeBytes(ByteArray(8192) { 0x7F }) }
        val avCodecReal = File(ffLib, "libavcodec.so.61.19.101").apply { writeBytes(ByteArray(32768) { 0x7F }) }
        File(ffLib, "libavdevice.so.61").apply { writeBytes(ByteArray(16384) { 0x7F }) }
        File(ffLib, "libavformat.so.61").apply { writeBytes(ByteArray(16384) { 0x7F }) }
        File(ffLib, "libavfilter.so.10").apply { writeBytes(ByteArray(16384) { 0x7F }) }

        Files.createSymbolicLink(File(pyLib, "libz.so.1").toPath(), pyZReal.name.let { File(it).toPath() })
        Files.createSymbolicLink(File(pyLib, "libz.so").toPath(), pyZReal.name.let { File(it).toPath() })
        Files.createSymbolicLink(File(ffLib, "libz.so.1").toPath(), ffZReal.name.let { File(it).toPath() })
        Files.createSymbolicLink(File(ffLib, "libz.so").toPath(), ffZReal.name.let { File(it).toPath() })
        Files.createSymbolicLink(File(ffLib, "libavcodec.so.61").toPath(), avCodecReal.name.let { File(it).toPath() })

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
        assertTrue(json.has("ffprobePath"))
        assertTrue(json.has("ffmpegVersion"))
        assertTrue(json.has("ytDlpVersion"))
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
}
