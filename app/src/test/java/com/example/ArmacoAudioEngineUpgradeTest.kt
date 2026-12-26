package com.example

import android.media.audiofx.PresetReverb
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Comprehensive JVM verification suite for the Ultra-Hi-Fi 32-Bit Float DSP chain,
 * Adaptive Noise Canceler, 50/60 Hz Mains Hum Notch, Route-Aware Spatializer,
 * -1.0 dBTP True-Peak Brickwall Limiter, Armaco Studio Reference profile, and
 * Firestore payload compaction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArmacoAudioEngineUpgradeTest {

    private fun rms(samples: FloatArray, startFrame: Int = 0): Double {
        var sum = 0.0
        var count = 0
        for (i in (startFrame * 2) until samples.size) {
            val s = samples[i].toDouble()
            sum += s * s
            count++
        }
        return if (count > 0) sqrt(sum / count) else 0.0
    }

    private fun peakAbs(samples: FloatArray): Float {
        var max = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > max) max = a
        }
        return max
    }

    @Test
    fun adaptiveAndStudioCleanDenoiserReducesBroadbandHissWhilePreservingSignal() {
        val sr = 48_000
        val frames = sr // 1.0 second
        val rng = Random(42)

        // Pure low-level broadband hiss (~ -36 dBFS)
        val rawHiss = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val n = (rng.nextFloat() * 2f - 1f) * 0.015f
            rawHiss[i * 2] = n
            rawHiss[i * 2 + 1] = n
        }
        val rawRms = rms(rawHiss, startFrame = frames / 2)

        val procAdaptive = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ORIGINAL,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.ADAPTIVE,
                    humFilterHz = 0
                )
            }
        }
        val adaptiveOut = rawHiss.copyOf()
        procAdaptive.processFloatStereoInPlace(adaptiveOut, sr)
        val adaptiveRms = rms(adaptiveOut, startFrame = frames / 2)

        val procStudio = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ORIGINAL,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.STUDIO_CLEAN,
                    humFilterHz = 0
                )
            }
        }
        val studioOut = rawHiss.copyOf()
        procStudio.processFloatStereoInPlace(studioOut, sr)
        val studioRms = rms(studioOut, startFrame = frames / 2)

        assertTrue("Adaptive mode must reduce hiss floor ($adaptiveRms vs $rawRms)", adaptiveRms < rawRms * 0.72)
        assertTrue("Studio Clean must reduce hiss deeper than Adaptive ($studioRms vs $adaptiveRms)", studioRms < adaptiveRms * 0.75)
        assertTrue("Live denoiseDb readout should report positive dB reduction", procStudio.currentNoiseReductionDb > 2.5f)

        // Loud 1 kHz music tone (~ -10 dBFS) should stay intact with minimal attenuation
        val tone = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val v = (0.32 * sin(2.0 * PI * 1000.0 * i / sr)).toFloat()
            tone[i * 2] = v
            tone[i * 2 + 1] = v
        }
        val toneInRms = rms(tone, startFrame = frames / 2)
        val toneProc = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ORIGINAL,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.STUDIO_CLEAN
                )
            }
        }
        val toneOut = tone.copyOf()
        toneProc.processFloatStereoInPlace(toneOut, sr)
        val toneOutRms = rms(toneOut, startFrame = frames / 2)
        assertTrue("Strong 1 kHz tone must remain transparent ($toneOutRms vs $toneInRms)", toneOutRms > toneInRms * 0.88)
    }

    @Test
    fun mainsHumNotchEliminates60HzHumWhilePreserving1kHzMusic() {
        val sr = 48_000
        val frames = sr / 2
        val hum60 = FloatArray(frames * 2)
        val music1k = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val h = (0.35 * sin(2.0 * PI * 60.0 * i / sr)).toFloat()
            hum60[i * 2] = h
            hum60[i * 2 + 1] = h

            val m = (0.35 * sin(2.0 * PI * 1000.0 * i / sr)).toFloat()
            music1k[i * 2] = m
            music1k[i * 2 + 1] = m
        }

        val proc = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ORIGINAL,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF,
                    humFilterHz = 60
                )
            }
        }
        val humOut = hum60.copyOf()
        proc.processFloatStereoInPlace(humOut, sr)
        val humInRms = rms(hum60, startFrame = frames / 2)
        val humOutRms = rms(humOut, startFrame = frames / 2)
        assertTrue("60 Hz notch must attenuate mains hum by > 14 dB ($humOutRms vs $humInRms)", humOutRms < humInRms * 0.20)

        val procMusic = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ORIGINAL,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF,
                    humFilterHz = 60
                )
            }
        }
        val musicOut = music1k.copyOf()
        procMusic.processFloatStereoInPlace(musicOut, sr)
        val musicInRms = rms(music1k, startFrame = frames / 2)
        val musicOutRms = rms(musicOut, startFrame = frames / 2)
        assertTrue("60 Hz notch must preserve 1 kHz signal ($musicOutRms vs $musicInRms)", musicOutRms > musicInRms * 0.94)
    }

    @Test
    fun brickwallLimiterEnforcesMinus1DbTpCeilingOnHotInput() {
        val sr = 48_000
        val frames = sr / 4
        val hot = FloatArray(frames * 2)
        for (i in 0 until frames) {
            // +6 dBFS stereo overload
            val v = (2.0 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
            hot[i * 2] = v
            hot[i * 2 + 1] = -v * 0.9f
        }

        val proc = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.BASS,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.WIRED_DAC,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.ADAPTIVE
                )
            }
        }
        proc.processFloatStereoInPlace(hot, sr)

        val peak = peakAbs(hot)
        assertTrue("Peak must stay strictly <= 0.892 (-1.0 dBTP), got $peak", peak <= 0.892f)
        for (s in hot) {
            assertTrue("Output sample must be finite", s.isFinite())
        }
    }

    @Test
    fun routeAwareSpatializerPreventsDoubleSpatializationAndSpeakerPhaseCollapse() {
        val sr = 48_000
        val frames = sr / 4
        val stereo = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val mid = 0.25 * sin(2.0 * PI * 800.0 * i / sr)
            val side = 0.12 * cos(2.0 * PI * 1400.0 * i / sr)
            stereo[i * 2] = (mid + side).toFloat()
            stereo[i * 2 + 1] = (mid - side).toFloat()
        }

        fun sideEnergy(buf: FloatArray): Double {
            var sum = 0.0
            for (i in (frames / 2) until frames) {
                val diff = (buf[i * 2] - buf[i * 2 + 1]) * 0.5
                sum += diff * diff
            }
            return sqrt(sum / (frames / 2))
        }

        val wiredOut = stereo.copyOf()
        ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.CINEMA,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.WIRED_DAC,
                    nativeSpatialActive = false,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF
                )
            }
        }.processFloatStereoInPlace(wiredOut, sr)

        val nativeSpatialOut = stereo.copyOf()
        ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.CINEMA,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.BLUETOOTH,
                    nativeSpatialActive = true,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF
                )
            }
        }.processFloatStereoInPlace(nativeSpatialOut, sr)

        val speakerOut = stereo.copyOf()
        ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.CINEMA,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.SPEAKER,
                    nativeSpatialActive = false,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.OFF
                )
            }
        }.processFloatStereoInPlace(speakerOut, sr)

        val wiredSide = sideEnergy(wiredOut)
        val osSpatialSide = sideEnergy(nativeSpatialOut)
        val speakerSide = sideEnergy(speakerOut)

        assertTrue("Wired DAC MGarmac-o profile should widen stereo stage ($wiredSide vs $speakerSide)", wiredSide > speakerSide * 1.10)
        assertTrue("OS Native Spatializer should suppress extra widening ($osSpatialSide vs $wiredSide)", osSpatialSide < wiredSide * 0.92)
    }

    @Test
    fun armacoReferenceProfileResolvesAndHasBalancedStudioTuning() {
        assertEquals(ListeningEffects.Profile.ARMACO_REFERENCE, ListeningEffects.Profile.fromId("armaco_reference"))
        assertEquals(ListeningEffects.Profile.ARMACO_REFERENCE, ListeningEffects.Profile.fromId("reference"))
        assertEquals(ListeningEffects.Profile.ARMACO_REFERENCE, ListeningEffects.Profile.fromId("studio_reference"))
        assertEquals(1.0f, ListeningEffects.Profile.ARMACO_REFERENCE.rate, 0.0001f)
        assertEquals(PresetReverb.PRESET_NONE, ListeningEffects.Profile.ARMACO_REFERENCE.room)
        assertEquals(5, ListeningEffects.Profile.ARMACO_REFERENCE.millibels.size)
    }

    @Test
    fun compactBackupPayloadBoundsOversizedLibraryUnder400KbWhilePreservingCoreData() {
        val recent = JSONArray()
        for (i in 0 until 800) {
            recent.put(
                JSONObject()
                    .put("id", "track_$i")
                    .put("title", "Long Song Title Number $i With Extra Metadata")
                    .put("artwork", "data:image/jpeg;base64," + "A".repeat(700))
            )
        }
        val favs = JSONArray().put(JSONObject().put("id", "fav_1").put("title", "Favorite Track"))
        val playlists = JSONArray().put(
            JSONObject().put("name", "Studio Mix").put("tracks", JSONArray().put("fav_1"))
        )
        val raw = JSONObject()
            .put("version", 2)
            .put("theme", "obsidian-fury-armaco")
            .put("profile", JSONObject().put("name", "MGarmac-o Producer"))
            .put(
                "library",
                JSONObject()
                    .put("favorites", favs)
                    .put("playlists", playlists)
                    .put("recent", recent)
            )
            .toString()

        assertTrue("Test payload should start larger than 400KB", raw.length > FirebaseCloudRepository.MAX_BACKUP_CHARS)

        val compacted = FirebaseCloudRepository.compactBackupPayload(raw)
        assertTrue(
            "Compacted payload must fit strictly under 400,000 chars (got ${compacted.length})",
            compacted.length <= FirebaseCloudRepository.MAX_BACKUP_CHARS
        )
        val parsed = JSONObject(compacted)
        assertEquals("obsidian-fury-armaco", parsed.getString("theme"))
        assertEquals("MGarmac-o Producer", parsed.getJSONObject("profile").getString("name"))
        assertEquals(1, parsed.getJSONObject("library").getJSONArray("favorites").length())
        assertEquals(1, parsed.getJSONObject("library").getJSONArray("playlists").length())
    }

    @Test
    fun dspSelfHealsFromNonFiniteAndDenormalInputsDuringLiveMixing() {
        val sr = 48_000
        val frames = sr / 4
        val buf = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val v = when {
                i in 10..15 -> Float.NaN
                i in 20..25 -> Float.POSITIVE_INFINITY
                i in 30..35 -> Float.NEGATIVE_INFINITY
                i in 100..500 -> 1e-30f // subnormal/denormal quiet tail
                else -> (0.28 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
            }
            buf[i * 2] = v
            buf[i * 2 + 1] = -v
        }

        val proc = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.CINEMA,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.BLUETOOTH,
                    noiseCancelMode = ArmacoFloatDspProcessor.NoiseCancelMode.STUDIO_CLEAN,
                    humFilterHz = 60,
                    loudnessBoostDb = 4
                )
            }
        }
        proc.processFloatStereoInPlace(buf, sr)

        for (s in buf) {
            assertTrue("DSP output must remain strictly finite after NaN/Inf bursts", s.isFinite())
            assertTrue("DSP output must respect -1.0 dBTP ceiling", abs(s) <= 0.892f)
        }
        val tailRms = rms(buf, startFrame = frames / 2)
        assertTrue("DSP must recover cleanly and pass subsequent music audio ($tailRms)", tailRms > 0.08)
    }

    @Test
    fun armacoProcessorHealthTrackingAndExtremeSampleRateDspStayStable() {
        val processor = com.tigerbeats.armaco.ArmacoDspProcessor(audioSessionId = 0)
        assertFalse(processor.isAttached)
        assertFalse(processor.isHealthy())
        processor.release()
        assertFalse(processor.isHealthy())

        val proc = ArmacoFloatDspProcessor().apply {
            updateConfig {
                it.copy(
                    profile = ListeningEffects.Profile.ARMACO_REFERENCE,
                    tuning = ListeningEffects.CustomTuning(
                        bassMb = 600,
                        trebleMb = 600,
                        spatialSendBoost = 0.4f
                    ),
                    earGuardEnabled = true,
                    loudnessBoostDb = 6,
                    audioRoute = ArmacoFloatDspProcessor.AudioRoute.WIRED_DAC
                )
            }
        }
        for (sr in intArrayOf(8_000, 44_100, 96_000)) {
            val frames = 2048
            val buf = FloatArray(frames * 2) { idx ->
                (0.35 * sin(2.0 * PI * 220.0 * (idx / 2) / sr)).toFloat()
            }
            proc.processFloatStereoInPlace(buf, sr)
            for (s in buf) {
                assertTrue("Output must stay finite at ${sr}Hz", s.isFinite())
                assertTrue("Output must respect limiter ceiling at ${sr}Hz", abs(s) <= 0.892f)
            }
        }
    }

    @Test
    fun systemArmacoBoostedPresetsStayStrictlyBoundedAndMonoLockedInSubBass() {
        val presets = com.tigerbeats.armaco.ArmacoPreset.entries
        val devices = com.tigerbeats.armaco.AudioOutputDevice.entries
        val maxBoost = com.tigerbeats.armaco.SystemArmacoConfig.MAX_CLEAN_BOOST_DB

        for (preset in presets) {
            val cfg = com.tigerbeats.armaco.SystemArmacoConfig(
                preset = preset,
                virtualizerStrength = preset.defaultVirtualizerStrength,
                bassBoostStrength = preset.defaultBassBoostStrength,
                volumeLevelerStrength = preset.defaultVolumeLevelerStrength,
                dialogueClarityStrength = preset.defaultDialogueClarityStrength,
                cleanQualityBoostDb = maxBoost
            )
            for (device in devices) {
                val preEq = cfg.computeEffectiveEqDb(device)
                assertEquals(10, preEq.size)
                for (db in preEq) {
                    assertTrue("Pre-EQ finite for $preset/$device", db.isFinite())
                    assertTrue("Pre-EQ bounded [-12,12] for $preset/$device: $db", db in -12f..12f)
                }

                val postL = cfg.computePostEqDbForChannel(0, device)
                val postR = cfg.computePostEqDbForChannel(1, device)
                for (i in 0 until 3) {
                    assertEquals("Sub-bass band $i must stay mono-locked", postL[i], postR[i], 0.0001f)
                }
                for (i in postL.indices) {
                    assertTrue("Post-EQ L bounded for $preset/$device", postL[i] in -6f..6f)
                    assertTrue("Post-EQ R bounded for $preset/$device", postR[i] in -6f..6f)
                }

                val rise = cfg.computeEffectiveLimiterRiseDb(device)
                assertTrue("Limiter rise safely capped for $preset/$device: $rise", rise in 0f..8.8f)

                val dpMb = cfg.computeLoudnessEnhancerGainMb(device, withDynamicsProcessing = true)
                val legacyMb = cfg.computeLoudnessEnhancerGainMb(device, withDynamicsProcessing = false)
                assertTrue("DP loudness cap <= 420mB ($dpMb)", dpMb in 0..420)
                assertTrue("Legacy loudness cap <= 950mB ($legacyMb)", legacyMb in 0..950)
            }
        }
    }
}
