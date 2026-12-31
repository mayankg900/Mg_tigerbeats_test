package com.tigerbeats.armaco

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

class DJMixer2DeckTest {

    @Test
    fun renderDeckBlockFromSnapshot_isBoundsSafeUnderConcurrentShortAndLongSwaps() {
        val longPcm = ShortArray(4096 * 2) { idx -> if (idx % 2 == 0) 12_000 else -12_000 }
        val longSnap = DeckBufferSnapshot(pcm = longPcm, totalFrames = 4096, sampleRate = 48_000)
        val shortSnap = DeckBufferSnapshot(pcm = ShortArray(4) { 4_000 }, totalFrames = 2, sampleRate = 48_000)
        val emptySnap = DeckBufferSnapshot(pcm = ShortArray(0), totalFrames = 0, sampleRate = 48_000)
        // Intentionally inconsistent snapshot: totalFrames larger than pcm.size / 2
        val mismatchedSnap = DeckBufferSnapshot(pcm = ShortArray(10) { 8_000 }, totalFrames = 2000, sampleRate = 48_000)

        val bufferRef = AtomicReference<DeckBufferSnapshot?>(longSnap)
        val done = AtomicBoolean(false)
        val failureRef = AtomicReference<Throwable?>(null)
        val started = CountDownLatch(1)

        val writer = Thread {
            val candidates = arrayOf(longSnap, shortSnap, emptySnap, mismatchedSnap, null)
            started.countDown()
            var n = 0
            while (!done.get() && n < 20_000) {
                bufferRef.set(candidates[n % candidates.size])
                n++
            }
        }
        writer.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))

        val out = FloatArray(256 * 2)
        try {
            var pos = 0.0
            for (iter in 0 until 2000) {
                val snap = bufferRef.get()
                pos = DJMixer2Deck.renderDeckBlockFromSnapshot(
                    snap = snap,
                    isPlaying = true,
                    out = out,
                    frames = 256,
                    outSr = 48_000,
                    tempoRatio = 1.0,
                    initialPlayheadFrame = pos,
                    loopBeats = 0,
                    loopStartFrame = 0.0,
                    loopEndFrame = 0.0
                )
                assertTrue("Output contained non-finite sample at iter=$iter", out.all { it.isFinite() })
                assertTrue("Output exceeded unit range at iter=$iter", out.all { abs(it) <= 1.001f })
            }
        } catch (t: Throwable) {
            failureRef.set(t)
        } finally {
            done.set(true)
            writer.join(2000L)
        }

        assertNull("Expected zero exceptions during concurrent snapshot swaps, got ${failureRef.get()}", failureRef.get())

        // Also directly test mismatched snapshot with large initial playhead
        val mismatchOut = FloatArray(128 * 2)
        DJMixer2Deck.renderDeckBlockFromSnapshot(
            snap = mismatchedSnap,
            isPlaying = true,
            out = mismatchOut,
            frames = 128,
            outSr = 48_000,
            tempoRatio = 1.0,
            initialPlayheadFrame = 1500.0,
            loopBeats = 0,
            loopStartFrame = 0.0,
            loopEndFrame = 0.0
        )
        assertTrue(mismatchOut.all { it.isFinite() && abs(it) <= 1.001f })
    }

    @Test
    fun boundedMemoryCapAndTargetSampleRate_enforce48kHzAnd46MiBLimits() {
        assertEquals(44_100, DJMixer2Deck.computeTargetSampleRate(44_100))
        assertEquals(48_000, DJMixer2Deck.computeTargetSampleRate(48_000))
        assertEquals(48_000, DJMixer2Deck.computeTargetSampleRate(96_000))
        assertEquals(48_000, DJMixer2Deck.computeTargetSampleRate(192_000))
        assertEquals(8_000, DJMixer2Deck.computeTargetSampleRate(4_000))

        for (sr in listOf(22_050, 44_100, 48_000, 96_000, 192_000)) {
            val targetSr = DJMixer2Deck.computeTargetSampleRate(sr)
            val maxFrames = DJMixer2Deck.computeMaxDecodeFrames(sr)
            val maxBytes = maxFrames.toLong() * 4L // 2 channels * 2 bytes per Short
            assertTrue("Expected <= 240s for sr=$sr", maxFrames <= targetSr * DJMixer2Deck.MAX_DECODE_SECONDS)
            assertTrue("Expected <= 46 MiB for sr=$sr, got $maxBytes", maxBytes <= DJMixer2Deck.MAX_DECK_PCM_BYTES)
        }

        // Verify ShortChunkCollector never exceeds maxShorts and flattens cleanly across chunks
        val collector = ShortChunkCollector(maxShorts = 20, chunkSize = 6)
        var accepted = 0
        for (i in 1..25) {
            if (collector.writeStereoFrame(i.toShort(), (-i).toShort())) accepted++
        }
        assertEquals(10, accepted)
        val flat = collector.flatten()
        assertEquals(20, flat.size)
        assertEquals(1.toShort(), flat[0])
        assertEquals((-1).toShort(), flat[1])
        assertEquals(10.toShort(), flat[18])
        assertEquals((-10).toShort(), flat[19])
    }

    @Test
    fun stereoDownsampler_reduces96kHzTo48kHzCleanly() {
        val collector = ShortChunkCollector(maxShorts = 400, chunkSize = 32)
        val ds = StereoDownsampler(srcRate = 96_000, dstRate = 48_000)
        for (i in 0 until 200) {
            val sample = (i * 100).coerceIn(-32768, 32767).toShort()
            assertTrue(ds.pushFrame(sample, sample, collector))
        }
        val flat = collector.flatten()
        val outFrames = flat.size / 2
        assertTrue("Expected ~100 frames downsampled from 200 frames @ 96k->48k, got $outFrames", outFrames in 99..101)
    }

    @Test
    fun engineTokenController_isolatesStopAndRestartTokens() {
        val controller = EngineTokenController<String>()

        val token1 = controller.register("session-1")
        assertTrue(token1.get())
        assertEquals("session-1", controller.current()?.second)

        // Starting session-2 automatically cancels session-1 without affecting session-2
        val token2 = controller.register("session-2")
        assertFalse("Old token must be flipped false on restart", token1.get())
        assertTrue("New token must remain active", token2.get())

        // Stale session-1 cleanup must NOT clear active session-2
        assertFalse(controller.clearIfCurrent(token1))
        assertNotNull(controller.current())
        assertEquals("session-2", controller.current()?.second)

        // Stopping cancels only active session-2
        val stopped = controller.takeAndStop()
        assertEquals("session-2", stopped?.second)
        assertFalse(token2.get())
        assertNull(controller.current())
    }

    @Test
    fun synthesizeDemoBeatSnapshot_producesBoundedNonSilentPcm16AndValidPeaks() {
        val demoA = DJMixer2Deck.synthesizeDemoBeatSnapshot(DeckId.A)
        val bytes = demoA.snapshot.pcm.size.toLong() * 2L
        assertEquals(48_000, demoA.snapshot.sampleRate)
        assertTrue(demoA.snapshot.totalFrames > 0)
        assertEquals(demoA.snapshot.totalFrames * 2, demoA.snapshot.pcm.size)
        assertTrue("Demo PCM must stay well under 46 MiB cap", bytes <= DJMixer2Deck.MAX_DECK_PCM_BYTES)
        assertEquals(DJMixer2Deck.WAVEFORM_BUCKETS, demoA.peaks.size)
        assertTrue("Demo waveform peaks must be non-silent", demoA.peaks.any { it > 0.2f })
    }
}
