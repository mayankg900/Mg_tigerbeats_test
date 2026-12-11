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

    @Test
    fun dialogueClarityCustomTenBandEqAndSoundTestWorkProperly() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SystemDolbyEngine.initialize(context)
        SystemDolbyEngine.setPreset(context, DolbyPreset.CINEMA_3D)
        SystemDolbyEngine.resetCustomEq(context)
        SystemDolbyEngine.setDialogueClarityStrength(450, context)
        val baseCurve = SystemDolbyEngine.state.value.config.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)

        SystemDolbyEngine.setDialogueClarityStrength(950, context)
        SystemDolbyEngine.setCustomEqBand(0, 3.5f, context)
        SystemDolbyEngine.setCustomEqBand(9, 2.5f, context)

        // Reload to confirm persistence of Dialogue Clarity & custom 10-band EQ offsets
        SystemDolbyEngine.initialize(context)
        val loaded = SystemDolbyEngine.state.value.config
        assertEquals(950, loaded.dialogueClarityStrength)
        assertTrue(loaded.hasCustomEqTrim)
        assertEquals(3.5f, loaded.customEqOffsetsDb[0], 0.05f)
        assertEquals(2.5f, loaded.customEqOffsetsDb[9], 0.05f)

        val boostedCurve = loaded.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)
        assertTrue("Dialogue clarity must lift 2 kHz vocal presence", boostedCurve[6] > baseCurve[6] + 1.5f)
        assertTrue("Custom 31 Hz band must lift sub-bass", boostedCurve[0] > baseCurve[0] + 2.5f)

        SystemDolbyEngine.resetCustomEq(context)
        assertFalse(SystemDolbyEngine.state.value.config.hasCustomEqTrim)

        // Verify built-in 3D Sound Test produces non-silent stereo audio with true L/R difference
        val pcm = DolbySoundTestPlayer.buildStereoSpatialDemoPcm(48_000, 48_000)
        assertEquals(96_000, pcm.size)
        var maxSample = 0
        var stereoDiffCount = 0
        for (i in 0 until 48_000) {
            val l = pcm[i * 2].toInt()
            val r = pcm[i * 2 + 1].toInt()
            maxSample = maxOf(maxSample, kotlin.math.abs(l), kotlin.math.abs(r))
            if (kotlin.math.abs(l - r) > 50) stereoDiffCount++
        }
        assertTrue("3D Sound Test must produce strong audible signal ($maxSample)", maxSample > 5_000)
        assertTrue("3D Sound Test must have true stereo L/R spatial movement ($stereoDiffCount)", stereoDiffCount > 5_000)
    }
}
