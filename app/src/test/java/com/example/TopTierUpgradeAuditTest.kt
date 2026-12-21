package com.example

import com.example.cinema.CinemaUiState
import com.example.cinema.isAllowedTheaterHost
import com.tigerbeats.armaco.ArmacoPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TopTierUpgradeAuditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `hasZlibInDirectory detects libz and python zlib dynload and rejects corrupt stubs`() {
        val emptyDir = tempFolder.newFolder("py_empty")
        assertFalse(SealYtDlpEngine.hasZlibInDirectory(emptyDir))

        val tinyStubDir = tempFolder.newFolder("py_tiny")
        File(tinyStubDir, "libz.so").writeBytes(ByteArray(128))
        assertFalse(SealYtDlpEngine.hasZlibInDirectory(tinyStubDir))

        val validLibzDir = tempFolder.newFolder("py_libz")
        File(validLibzDir, "libz.so.1").writeBytes(ByteArray(8192))
        assertTrue(SealYtDlpEngine.hasZlibInDirectory(validLibzDir))

        val nestedDynload = File(tempFolder.newFolder("py_nested"), "python3.11/lib-dynload")
        assertTrue(nestedDynload.mkdirs())
        File(nestedDynload, "zlib.cpython-311.so").writeBytes(ByteArray(8192))
        assertTrue(SealYtDlpEngine.hasZlibInDirectory(nestedDynload.parentFile!!.parentFile!!))
    }

    @Test
    fun `isPythonZlibError matches real zlib failures without broad false positives`() {
        assertTrue(SealYtDlpEngine.isPythonZlibError("Error: zlib not found on device"))
        assertTrue(SealYtDlpEngine.isPythonZlibError("ModuleNotFoundError: No module named 'zlib'"))
        assertTrue(SealYtDlpEngine.isPythonZlibError("zipimport.ZipImportError: can't decompress data; zlib not available"))
        assertTrue(SealYtDlpEngine.isPythonZlibError("dlopen failed: library \"libz.so\" not found"))
        assertFalse(SealYtDlpEngine.isPythonZlibError("HTTP Error 403: Forbidden"))
        assertFalse(SealYtDlpEngine.isPythonZlibError("zipimport unrelated syntax issue"))
        assertFalse(SealYtDlpEngine.isPythonZlibError(null))
    }

    @Test
    fun `song lover preset maintains near-ear crystal tuning invariants`() {
        val preset = ArmacoPreset.SONG_LOVER
        assertEquals(10, preset.eqGainsDb.size)
        assertEquals(10, preset.postAirSheenDb.size)
        assertEquals(3, preset.mbcBands.size)

        // Sub-bass warm lift, low-mid mud carved slightly negative, crisp upper-mid/air lift
        assertTrue("Expected warm sub-bass lift", preset.eqGainsDb[0] > 3.0f)
        assertTrue("Expected low-mid mud dip at 250Hz", preset.eqGainsDb[3] < 0.0f)
        assertTrue("Expected vocal/air clarity lift at 4k-16k", preset.eqGainsDb[7] > 3.5f && preset.eqGainsDb[9] > 4.5f)
        assertTrue("Expected safe limiter headroom cap", preset.maxLimiterRiseDb in 3.0f..5.5f)
        assertTrue("Expected smooth MBC ratios", preset.mbcBands.all { it.ratio in 1.5f..2.5f })
    }

    @Test
    fun `cinema web theater defaults and host allowlist block spoofed domains`() {
        val defaultState = CinemaUiState()
        assertFalse(defaultState.isWebTheaterMode)
        assertNull(defaultState.webTheaterUrl)
        assertNull(defaultState.lastFailedStreamUrl)

        assertTrue(isAllowedTheaterHost("m.youtube.com"))
        assertTrue(isAllowedTheaterHost("www.youtube.com"))
        assertTrue(isAllowedTheaterHost("youtube.com"))
        assertTrue(isAllowedTheaterHost("youtu.be"))
        assertTrue(isAllowedTheaterHost("www.youtube-nocookie.com"))
        assertTrue(isAllowedTheaterHost("rr2---sn-4g5ednsl.googlevideo.com"))
        assertTrue(isAllowedTheaterHost("accounts.google.com"))

        assertFalse(isAllowedTheaterHost(""))
        assertFalse(isAllowedTheaterHost("evil-youtube.com"))
        assertFalse(isAllowedTheaterHost("youtube.com.evil.org"))
        assertFalse(isAllowedTheaterHost("notgooglevideo.com"))
    }
}
