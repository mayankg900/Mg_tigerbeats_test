package com.tigerbeats.armaco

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
class SystemArmacoEngineTest {

    @Test
    fun allSixPresetsHaveTenEqBandsAndThreeMbcBands() {
        assertEquals(6, ArmacoPreset.entries.size)
        assertTrue(ArmacoPreset.entries.contains(ArmacoPreset.SONG_LOVER))
        for (preset in ArmacoPreset.entries) {
            assertEquals("10 EQ bands required for ${preset.name}", 10, preset.eqGainsDb.size)
            assertEquals("3 MBC bands required for ${preset.name}", 3, preset.mbcBands.size)
            assertTrue(preset.defaultVirtualizerStrength in 0..1000)
            assertTrue(preset.defaultBassBoostStrength in 0..1000)
            assertTrue(preset.defaultVolumeLevelerStrength in 0..1000)
            assertTrue(preset.defaultDialogueClarityStrength in 0..1000)
        }
    }

    @Test
    fun effectiveEqRespectsDeviceCompensationAndSafeBounds() {
        val cfg = SystemArmacoConfig(
            preset = ArmacoPreset.BASS_BEAST,
            virtualizerStrength = 900,
            bassBoostStrength = 1000,
            cleanQualityBoostDb = 6.0f,
            hiResClarityEnhancerEnabled = true,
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
    fun songLoverCleanBoostAndIndependentModuleTogglesWorkAndPersist() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SystemArmacoEngine.initialize(context)
        SystemArmacoEngine.activateSongLoverMode(context, cleanBoostDb = 4.5f)

        val baseRef = SystemArmacoConfig(
            preset = ArmacoPreset.SONG_LOVER,
            cleanQualityBoostDb = 0f,
            hiResClarityEnhancerEnabled = false
        )
        val boosted = SystemArmacoEngine.state.value.config
        assertEquals(ArmacoPreset.SONG_LOVER, boosted.preset)
        assertEquals(4.5f, boosted.cleanQualityBoostDb, 0.05f)
        assertTrue(boosted.surroundVirtualizerEnabled)
        assertTrue(boosted.volumeLevelerEnabled)
        assertTrue(boosted.dialogueEnhancerEnabled)
        assertTrue(boosted.hiResClarityEnhancerEnabled)

        // Clean Quality Boost raises total clean lift while keeping limiter ceiling safely bounded
        val baseLift = baseRef.computeTotalCleanLiftDb(AudioOutputDevice.WIRED_HEADPHONES)
        val boostedLift = boosted.computeTotalCleanLiftDb(AudioOutputDevice.WIRED_HEADPHONES)
        assertTrue("Clean Quality Boost must increase zero-clip lift ($boostedLift vs $baseLift)", boostedLift > baseLift + 2.0f)

        // Hi-Res Clarity carves low-mid mud (band 3) and enhances silky 16K air (band 9)
        val refEq = baseRef.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)
        val boostedEq = boosted.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)
        assertTrue("Hi-Res clarity should de-mud 250 Hz band", boostedEq[3] < refEq[3])
        assertTrue("Hi-Res clarity should enhance 16 kHz air", boostedEq[9] > refEq[9] + 0.5f)

        // Toggle Surround, Leveler, Dialogue OFF independently and confirm persistence + zeroed effective output
        SystemArmacoEngine.setSurroundVirtualizerEnabled(false, context)
        SystemArmacoEngine.setVolumeLevelerEnabled(false, context)
        SystemArmacoEngine.setDialogueEnhancerEnabled(false, context)
        SystemArmacoEngine.setCleanQualityBoostDb(1.5f, context)
        SystemArmacoEngine.setHiResClarityEnhancerEnabled(false, context)

        SystemArmacoEngine.initialize(context)
        val reloaded = SystemArmacoEngine.state.value.config
        assertFalse(reloaded.surroundVirtualizerEnabled)
        assertFalse(reloaded.volumeLevelerEnabled)
        assertFalse(reloaded.dialogueEnhancerEnabled)
        assertFalse(reloaded.hiResClarityEnhancerEnabled)
        assertEquals(1.5f, reloaded.cleanQualityBoostDb, 0.05f)
        assertEquals(0.toShort(), reloaded.computeEffectiveVirtualizer(AudioOutputDevice.WIRED_HEADPHONES))
        assertEquals(0, reloaded.effectiveVolumeLevelerStrength)
        assertEquals(450, reloaded.effectiveDialogueStrength)

        // Restore ON state for subsequent tests
        SystemArmacoEngine.setSurroundVirtualizerEnabled(true, context)
        SystemArmacoEngine.setVolumeLevelerEnabled(true, context)
        SystemArmacoEngine.setDialogueEnhancerEnabled(true, context)
        SystemArmacoEngine.setHiResClarityEnhancerEnabled(true, context)
    }

    @Test
    fun enginePersistsPresetsSlidersAndCompatibilityMode() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SystemArmacoEngine.initialize(context)
        SystemArmacoEngine.setPreset(context, ArmacoPreset.GAMING_3D)
        SystemArmacoEngine.setVirtualizerStrength(777, context)
        SystemArmacoEngine.setBassBoostStrength(666, context)
        SystemArmacoEngine.setCompatibilityMode(context, true)
        SystemArmacoEngine.setAutoDeviceTuning(context, false)

        // Reload from SharedPreferences to verify persistence
        SystemArmacoEngine.initialize(context)
        val loaded = SystemArmacoEngine.state.value.config
        assertEquals(ArmacoPreset.GAMING_3D, loaded.preset)
        assertEquals(777, loaded.virtualizerStrength)
        assertEquals(666, loaded.bassBoostStrength)
        assertTrue(loaded.compatibilityModeSession0)
        assertFalse(loaded.autoDeviceTuning)

        val adbCmd = SystemArmacoEngine.getAdbDumpCommand(context)
        assertTrue(adbCmd.startsWith("adb shell pm grant "))
        assertTrue(adbCmd.endsWith(" android.permission.DUMP"))
    }

    @Test
    fun dialogueClarityCustomTenBandEqAndAllSoundTestModesWorkProperly() {
        val context: Context = ApplicationProvider.getApplicationContext()
        SystemArmacoEngine.initialize(context)
        SystemArmacoEngine.setPreset(context, ArmacoPreset.CINEMA_3D)
        SystemArmacoEngine.setDialogueEnhancerEnabled(true, context)
        SystemArmacoEngine.resetCustomEq(context)
        SystemArmacoEngine.setDialogueClarityStrength(450, context)
        val baseCurve = SystemArmacoEngine.state.value.config.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)

        SystemArmacoEngine.setDialogueClarityStrength(950, context)
        SystemArmacoEngine.setCustomEqBand(0, 3.5f, context)
        SystemArmacoEngine.setCustomEqBand(9, 2.5f, context)

        // Reload to confirm persistence of Dialogue Clarity & custom 10-band EQ offsets
        SystemArmacoEngine.initialize(context)
        val loaded = SystemArmacoEngine.state.value.config
        assertEquals(950, loaded.dialogueClarityStrength)
        assertTrue(loaded.hasCustomEqTrim)
        assertEquals(3.5f, loaded.customEqOffsetsDb[0], 0.05f)
        assertEquals(2.5f, loaded.customEqOffsetsDb[9], 0.05f)

        val boostedCurve = loaded.computeEffectiveEqDb(AudioOutputDevice.WIRED_HEADPHONES)
        assertTrue("Dialogue clarity must lift 2 kHz vocal presence", boostedCurve[6] > baseCurve[6] + 1.5f)
        assertTrue("Custom 31 Hz band must lift sub-bass", boostedCurve[0] > baseCurve[0] + 2.5f)

        SystemArmacoEngine.resetCustomEq(context)
        assertFalse(SystemArmacoEngine.state.value.config.hasCustomEqTrim)

        // Verify all 3 SoundTestModes synthesize strong, non-silent stereo audio
        for (mode in SoundTestMode.entries) {
            val pcm = ArmacoSoundTestPlayer.buildModeDemoPcm(mode, 48_000, 48_000)
            assertEquals(96_000, pcm.size)
            var maxSample = 0
            var stereoDiffCount = 0
            for (i in 0 until 48_000) {
                val l = pcm[i * 2].toInt()
                val r = pcm[i * 2 + 1].toInt()
                maxSample = maxOf(maxSample, kotlin.math.abs(l), kotlin.math.abs(r))
                if (kotlin.math.abs(l - r) > 50) stereoDiffCount++
            }
            assertTrue("${mode.name} must produce strong audible signal ($maxSample)", maxSample > 5_000)
            assertTrue("${mode.name} must have true stereo L/R spatial content ($stereoDiffCount)", stereoDiffCount > 2_000)
        }
    }

    @Test
    fun zeroClipGainStagingAndSpatializerYieldWorkProperly() {
        val bassCfg = SystemArmacoConfig(
            preset = ArmacoPreset.BASS_BEAST,
            signatureProfile = ArmacoSignatureProfile.BOAT_BASS_STYLE,
            cleanQualityBoostDb = 6.0f,
            volumeLevelerStrength = 900,
            autoPreampHeadroom = true
        )

        // CRITICAL: LoudnessEnhancer must return 0 when DynamicsProcessing is active (no gain outside limiter)
        assertEquals(0, bassCfg.computeLoudnessEnhancerGainMb(AudioOutputDevice.WIRED_HEADPHONES, withDynamicsProcessing = true))
        assertTrue(bassCfg.computeLoudnessEnhancerGainMb(AudioOutputDevice.WIRED_HEADPHONES, withDynamicsProcessing = false) > 0)

        // Auto-preamp headroom trims negative dB to avoid internal Pre-EQ clipping
        val preampTrim = bassCfg.computeAutoPreampTrimDb(AudioOutputDevice.WIRED_HEADPHONES)
        assertTrue("Expected negative preamp headroom trim, got $preampTrim", preampTrim < -1.5f)
        assertEquals(0f, bassCfg.copy(autoPreampHeadroom = false).computeAutoPreampTrimDb(AudioOutputDevice.WIRED_HEADPHONES), 0.001f)

        // Gentle Post-EQ stereo width when native Spatializer is OFF, 0 L/R difference when Spatializer is ON
        val leftNoSp = bassCfg.computePostEqDbForChannel(0, AudioOutputDevice.WIRED_HEADPHONES, nativeSpatializerActive = false)
        val rightNoSp = bassCfg.computePostEqDbForChannel(1, AudioOutputDevice.WIRED_HEADPHONES, nativeSpatializerActive = false)
        val leftWithSp = bassCfg.computePostEqDbForChannel(0, AudioOutputDevice.WIRED_HEADPHONES, nativeSpatializerActive = true)
        val rightWithSp = bassCfg.computePostEqDbForChannel(1, AudioOutputDevice.WIRED_HEADPHONES, nativeSpatializerActive = true)

        for (i in leftNoSp.indices) {
            assertTrue("Post-EQ L/R swing must stay fatigue-free (<2 dB)", kotlin.math.abs(leftNoSp[i] - rightNoSp[i]) < 2.0f)
            assertEquals("Post-EQ must lock L==R when native Spatializer is ON", leftWithSp[i], rightWithSp[i], 0.001f)
        }
    }

    @Test
    fun signatureProfilesAndRoutingModePersist() {
        val context: Context = ApplicationProvider.getApplicationContext()
        for (sig in ArmacoSignatureProfile.entries) {
            assertEquals("Signature ${sig.name} must have 10 EQ bands", 10, sig.eqCurveDb.size)
        }
        SystemArmacoEngine.initialize(context)
        SystemArmacoEngine.setSignatureProfile(ArmacoSignatureProfile.DOLBY_ATMOS_STYLE, context)
        SystemArmacoEngine.setSessionRoutingMode(SessionRoutingMode.HYBRID_SAFE, context)
        SystemArmacoEngine.setAutoPreampHeadroom(false, context)

        SystemArmacoEngine.initialize(context)
        val loaded = SystemArmacoEngine.state.value.config
        assertEquals(ArmacoSignatureProfile.DOLBY_ATMOS_STYLE, loaded.signatureProfile)
        assertEquals(SessionRoutingMode.HYBRID_SAFE, loaded.sessionRoutingMode)
        assertFalse(loaded.autoPreampHeadroom)

        // Restore safe defaults
        SystemArmacoEngine.setAutoPreampHeadroom(true, context)
        SystemArmacoEngine.setSessionRoutingMode(SessionRoutingMode.AUTO, context)
        SystemArmacoEngine.setSignatureProfile(ArmacoSignatureProfile.NONE, context)
    }
}
