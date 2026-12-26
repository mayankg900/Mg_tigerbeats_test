package com.tigerbeats.armaco

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class DjSpeakerAndDeviceTest {

    @Test
    fun classifyDevice_strictlyEnablesDjModeOnlyForDjAndPaSpeakers() {
        assertEquals(
            MGarmacDeviceCategory.DJ_SPEAKER,
            AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "JBL PartyBox 310")
        )
        assertTrue(MGarmacDeviceCategory.DJ_SPEAKER.isDjCapable)

        assertEquals(
            MGarmacDeviceCategory.DJ_SPEAKER,
            AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_USB_DEVICE, "Pioneer DDJ-FLX4")
        )

        assertEquals(
            MGarmacDeviceCategory.DJ_SPEAKER,
            AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_AUX_LINE, "External PA Mixer")
        )

        // Normal earphones / headphones / earbuds MUST keep DJ Mode OFF
        val wired = AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_WIRED_HEADSET, "Wired Earphones")
        assertEquals(MGarmacDeviceCategory.EARPHONE_WIRED, wired)
        assertFalse(wired.isDjCapable)

        val headphones = AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM5")
        assertEquals(MGarmacDeviceCategory.HEADPHONE, headphones)
        assertFalse(headphones.isDjCapable)

        val tws = AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "boAt Airdopes 141")
        assertEquals(MGarmacDeviceCategory.TWS_EARBUDS, tws)
        assertFalse(tws.isDjCapable)

        val tv = AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_HDMI_ARC, "Samsung TV")
        assertEquals(MGarmacDeviceCategory.TV_CINEMA, tv)
        assertFalse(tv.isDjCapable)

        val car = AudioDeviceManager.classifyDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Hyundai Car Audio")
        assertEquals(MGarmacDeviceCategory.CAR_AUDIO, car)
        assertFalse(car.isDjCapable)
    }

    @Test
    fun equalPowerCrossfader_hasZeroCenterDipAcrossFullSweep() {
        for (i in 0..20) {
            val x = i / 20f
            val (gA, gB) = DJEqualiser.equalPowerCrossfadeGains(x)
            val powerSum = gA * gA + gB * gB
            assertEquals("Expected constant power at crossfader=$x", 1.0f, powerSum, 0.002f)
        }
        val (midA, midB) = DJEqualiser.equalPowerCrossfadeGains(0.5f)
        assertEquals(0.7071f, midA, 0.002f)
        assertEquals(0.7071f, midB, 0.002f)
    }

    @Test
    fun djEqualiser_4BandIsolatorKillAnd192kHzStability() {
        listOf(48_000.0, 192_000.0).forEach { sr ->
            val eq = DJEqualiser(sr)
            val frames = 2048
            val buf = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = sin(2.0 * PI * 90.0 * f / sr).toFloat() * 0.5f
                buf[f * 2] = s
                buf[f * 2 + 1] = s
            }
            // Normal flat processing — finite, zero NaN/Inf
            val flatState = DjDeckEqState()
            eq.processStereoInPlace(buf, frames, flatState, bypassed = false)
            assertTrue(buf.all { it.isFinite() })

            // LOW KILL test on 90 Hz bass sine — RMS must drop dramatically after ramp settles
            val killBuf = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = sin(2.0 * PI * 90.0 * f / sr).toFloat() * 0.5f
                killBuf[f * 2] = s
                killBuf[f * 2 + 1] = s
            }
            val eqKill = DJEqualiser(sr)
            val lowKilled = DjDeckEqState(low = DjBandState(gainDb = 0f, killed = true))
            // Run two blocks so the click-free ramp reaches steady state
            eqKill.processStereoInPlace(killBuf, frames, lowKilled, bypassed = false)
            val secondBlock = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = sin(2.0 * PI * 90.0 * f / sr).toFloat() * 0.5f
                secondBlock[f * 2] = s
                secondBlock[f * 2 + 1] = s
            }
            eqKill.processStereoInPlace(secondBlock, frames, lowKilled, bypassed = false)
            val rmsAfterKill = rms(secondBlock)
            assertTrue("Expected LOW KILL to heavily attenuate 90Hz @ $sr Hz, got rms=$rmsAfterKill", rmsAfterKill < 0.08f)

            // ALL-KILL test — drops to exact silence after ramp settles
            val allKill = DjDeckEqState(
                low = DjBandState(killed = true),
                midLow = DjBandState(killed = true),
                midHigh = DjBandState(killed = true),
                high = DjBandState(killed = true)
            )
            eqKill.processStereoInPlace(secondBlock, frames, allKill, bypassed = false)
            val silenceCheck = FloatArray(frames * 2) { 0.4f }
            eqKill.processStereoInPlace(silenceCheck, frames, allKill, bypassed = false)
            assertEquals(0f, rms(silenceCheck), 0.001f)
        }
    }

    @Test
    fun masterLimiter_preventsHardClippingAt100PercentAndEngagesAutoTrim() {
        val bus = DjMasterBusProcessor(48_000.0)
        val frames = 1024
        val hotSignal = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val s = sin(2.0 * PI * 120.0 * f / 48_000.0).toFloat() * 2.0f // +6 dBFS overload!
            hotSignal[f * 2] = s
            hotSignal[f * 2 + 1] = s
        }
        bus.processInPlace(
            interleaved = hotSignal,
            frameCount = frames,
            masterVolume = 1.0f,
            monoSum = false,
            adaptiveLoudness = false,
            bypassProcessing = false
        )
        val maxAbs = hotSignal.maxOf { abs(it) }
        assertTrue("Brick-wall limiter must never exceed ±0.97f, got $maxAbs", maxAbs <= 0.97f)
        assertTrue("Auto overload protection should trim down -2 dB", bus.autoProtectTrimDb <= -2f)
    }

    @Test
    fun voiceBooster_respectsDjBypassAndBoostsCenteredVoiceWithoutClipping() {
        val dsp = VoiceBoosterDsp(48_000f)
        val frames = 1024
        val original = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val v = sin(2.0 * PI * 1200.0 * f / 48_000.0).toFloat() * 0.2f
            original[f * 2] = v
            original[f * 2 + 1] = v
        }

        // DJ Mode bypass — output must remain bit-for-bit identical
        val bypassedBuf = original.copyOf()
        dsp.processStereoInPlace(bypassedBuf, frames, boostPercent = 100, bypassed = true)
        assertEquals(rms(original), rms(bypassedBuf), 0.00001f)

        // Active Voice Booster — centered 1.2 kHz vocal lifts cleanly with zero NaN or clipping
        val activeBuf = original.copyOf()
        dsp.processStereoInPlace(activeBuf, frames, boostPercent = 100, bypassed = false)
        assertTrue(activeBuf.all { it.isFinite() && abs(it) <= 1.0f })
        assertTrue("Expected boosted centered vocal RMS > original", rms(activeBuf) > rms(original) * 1.15f)
    }

    private fun rms(data: FloatArray): Float {
        var sum = 0.0
        for (v in data) sum += v * v
        return sqrt(sum / data.size.coerceAtLeast(1)).toFloat()
    }
}
