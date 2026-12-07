package com.example

import android.content.Context
import android.media.audiofx.PresetReverb
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiAndDspUpgradeTest {

    @Test
    fun `GeminiMusicEngine sanitizes out-of-range composition fields and normalizes 16-step arrays`() {
        val raw = """
            {
              "title": "Midnight Drift",
              "genre": "Slowed Reverb Phonk",
              "mood": "Ethereal",
              "bpm": 240,
              "musicalKey": "F minor",
              "reverbAmount": 1.9,
              "slowedRate": 0.4,
              "bassPunch": 2.5,
              "chordProgression": [[53, 56, 60], [10, 99]],
              "melodyMidi": [65, 68, 72],
              "bassMidi": [41, 0, 41, 44],
              "kickSteps": [1, 0, 0, 0, 1, 9],
              "snareSteps": [0, 0, 0, 0, 1],
              "hihatSteps": [1, 2, 5]
            }
        """.trimIndent()

        val clean = GeminiMusicEngine.sanitizeCompositionJson(raw)
        assertEquals("Midnight Drift", clean.getString("title"))
        assertEquals(160, clean.getInt("bpm"))
        assertEquals(0.80, clean.getDouble("reverbAmount"), 0.001)
        assertEquals(0.78, clean.getDouble("slowedRate"), 0.001)
        assertEquals(1.0, clean.getDouble("bassPunch"), 0.001)

        assertEquals(16, clean.getJSONArray("melodyMidi").length())
        assertEquals(16, clean.getJSONArray("bassMidi").length())
        assertEquals(16, clean.getJSONArray("kickSteps").length())
        assertEquals(1, clean.getJSONArray("kickSteps").getInt(5))
        assertEquals(2, clean.getJSONArray("hihatSteps").getInt(2))
        assertEquals(36, clean.getJSONArray("chordProgression").getJSONArray(1).getInt(0))
        assertEquals(84, clean.getJSONArray("chordProgression").getJSONArray(1).getInt(1))
    }

    @Test
    fun `GeminiMusicEngine trial status starts at full quota and resets cleanly`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val reset = GeminiMusicEngine.resetTrialQuota(ctx)
        assertEquals(0, reset.used)
        assertEquals(GeminiMusicEngine.MAX_FREE_TRIALS, reset.remaining)
        assertEquals(GeminiMusicEngine.MAX_FREE_TRIALS, reset.maxTrials)

        val status = GeminiMusicEngine.getTrialStatus(ctx)
        assertEquals(GeminiMusicEngine.MAX_FREE_TRIALS, status.remaining)
        assertEquals(GeminiMusicEngine.MAX_FREE_TRIALS, status.toJson().getInt("remaining"))
    }

    @Test
    fun `ListeningEffects profiles deliver Dolby Atmos, boAt Bass, Viral Slowed+Reverb, and 8D Spatial hardware DSP`() {
        val slowed = ListeningEffects.Profile.SLOWED
        assertEquals(0.84f, slowed.rate, 0.001f)
        assertTrue(slowed.tapePitch)
        assertEquals(PresetReverb.PRESET_LARGEHALL, slowed.room)
        assertTrue(slowed.bassBoostStrength >= 700)
        assertTrue(slowed.virtualizerStrength >= 700)

        val bass = ListeningEffects.Profile.BASS
        assertTrue(bass.bassBoostStrength >= 900)
        assertTrue(bass.gainAt(65f, earGuardEnabled = false) >= 400)

        val cinema = ListeningEffects.Profile.CINEMA
        assertTrue(cinema.virtualizerStrength >= 900)

        val spatialFromAlias = ListeningEffects.Profile.fromId("eight_d")
        assertNotNull(spatialFromAlias)
        assertEquals(ListeningEffects.Profile.SPATIAL_8D, spatialFromAlias)
        assertEquals(1000.toShort(), spatialFromAlias!!.virtualizerStrength)

        // Custom tuning amplifies bass boost cleanly within 0..1000 bounds
        val boosted = ListeningEffects.Profile.ORIGINAL.effectiveBassBoostStrength(
            ListeningEffects.CustomTuning(bassMb = 450)
        )
        assertTrue(boosted in 300..1000)
    }

    @Test
    fun `ReVancedEngine defaults permanently to Seal engine and supports switching engine options`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("tigerbeats_revanced_prefs", Context.MODE_PRIVATE).edit().clear().apply()

        val defaults = ReVancedEngine.getSettings(ctx)
        assertTrue(defaults.preferYtDlpEngine)
        assertEquals(ReVancedEngine.ENGINE_SEAL_PERMANENT, defaults.downloadEngineMode)

        val switched = ReVancedEngine.updateSettings(ctx) {
            it.copy(downloadEngineMode = ReVancedEngine.ENGINE_GATEWAY_FAST)
        }
        assertEquals(ReVancedEngine.ENGINE_GATEWAY_FAST, switched.downloadEngineMode)
        assertFalse(switched.preferYtDlpEngine)

        val restored = ReVancedEngine.updateSettings(ctx) {
            it.copy(downloadEngineMode = ReVancedEngine.ENGINE_SEAL_PERMANENT)
        }
        assertEquals(ReVancedEngine.ENGINE_SEAL_PERMANENT, restored.downloadEngineMode)
        assertTrue(restored.preferYtDlpEngine)
    }

    @Test
    fun `CorsRangeWebViewInterceptor blocks YouTube telemetry for faster rendering while preserving player and media`() {
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://m.youtube.com/api/stats/qoe?event=streamingstats"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://play.google.com/log?format=json"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://m.youtube.com/api/stats/ads?v=123"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://m.youtube.com/youtubei/v1/player/ad_break?prettyPrint=false"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://m.youtube.com/pcs/activeview?xai=abc"))
        assertTrue(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://rr1---sn-4g5e6nsr.googlevideo.com/videoplayback?itag=140&oad=1&ctier=L"))

        assertFalse(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://m.youtube.com/youtubei/v1/player?prettyPrint=false"))
        assertFalse(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://rr1---sn-4g5e6nsr.googlevideo.com/videoplayback?itag=140"))
        assertFalse(CorsRangeWebViewInterceptor.isBlockedAdUrl("https://jnn-pa.googleapis.com/\$rpc/google.internal.waa.v1.Waa/Create"))
    }
}
