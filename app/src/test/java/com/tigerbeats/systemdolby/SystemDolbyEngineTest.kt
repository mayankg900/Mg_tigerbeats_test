package com.tigerbeats.systemdolby

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemDolbyEngineTest {

    @Test
    fun allFivePresetsHaveTenEqBandsAndThreeMbcBands() {
        assertEquals(5, DolbyPreset.entries.size)
        for (preset in DolbyPreset.entries) {
            assertEquals("10 EQ bands required for ${preset.name}", 10, preset.eqGainsDb.size)
            assertEquals("3 MBC bands required for ${preset.name}", 3, preset.mbcBands.size)
            assertTrue(preset.defaultVirtualizerStrength in 0..1000)
            assertTrue(preset.defaultBassBoostStrength in 0..1000)
        }
    }

    @Test
    fun effectiveEqRespectsDeviceCompensationAndSafeBounds() {
        val cfg = SystemDolbyConfig(
            preset = DolbyPreset.BASS_BEAST,
            virtualizerStrength = 900,
            bassBoostStrength = 1000,
            autoDeviceTuning = true
        )
        val speakerCurve = cfg.computeEffectiveEqDb(AudioOutputDevice.PHONE_SPEAKER)
        val headphoneCurve = cfg.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)

        assertEquals(10, speakerCurve.size)
        assertEquals(10, headphoneCurve.size)
        // Phone speakers protect sub-bass driver vs wired headphones
        assertTrue(speakerCurve[0] < headphoneCurve[0])
        for (gain in speakerCurve) {
            assertTrue("Speaker gain out of safe bounds: $gain", gain in -12f..12f)
        }
        for (gain in headphoneCurve) {
            assertTrue("Headphone gain out of safe bounds: $gain", gain in -12f..12f)
        }
    }

    @Test
    fun enginePersistsPresetsSlidersAndCompatibilityMode() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SystemDolbyEngine.initialize(context)
        SystemDolbyEngine.setPreset(context, DolbyPreset.GAMING_3D)
        SystemDolbyEngine.setVirtualizerStrength(777, context)
        SystemDolbyEngine.setBassBoostStrength(666, context)
        SystemDolbyEngine.setCompatibilityMode(context, true)
        SystemDolbyEngine.setAutoDeviceTuning(context, false)

        // Reload from SharedPreferences to verify persistence
        SystemDolbyEngine.initialize(context)
        val loaded = SystemDolbyEngine.state.value.config
        assertEquals(DolbyPreset.GAMING_3D, loaded.preset)
        assertEquals(777, loaded.virtualizerStrength)
        assertEquals(666, loaded.bassBoostStrength)
        assertTrue(loaded.compatibilityModeSession0)
        assertFalse(loaded.autoDeviceTuning)

        val adbCmd = SystemDolbyEngine.getAdbDumpCommand(context)
        assertTrue(adbCmd.startsWith("adb shell pm grant "))
        assertTrue(adbCmd.endsWith(" android.permission.DUMP"))
    }
}
