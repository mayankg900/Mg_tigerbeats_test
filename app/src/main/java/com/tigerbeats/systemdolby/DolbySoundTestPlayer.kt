package com.tigerbeats.systemdolby

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Self-contained zero-dependency stereo 3D acoustic soundcheck generator.
 * Plays a rich 3.6-second studio chord + tight sub-bass thump + left-to-right 3D orbital pan
 * through [AudioAttributes.USAGE_MEDIA] so the whole-device MGarmac-o hardware DSP processes it live.
 * Users can tap "Compare Original" during playback to hear the instant A/B spatial & volume rise difference.
 */
internal class DolbySoundTestPlayer {

    private val running = AtomicBoolean(false)

    @Volatile
    private var activeTrack: AudioTrack? = null

    fun isPlaying(): Boolean = running.get()

    fun start(onFinished: () -> Unit) {
        stop()
        if (!running.compareAndSet(false, true)) return

        Thread({
            var track: AudioTrack? = null
            try {
                val sampleRate = 48_000
                val durationSec = 3.6
                val totalFrames = (sampleRate * durationSec).toInt()
                val pcm = buildStereoSpatialDemoPcm(sampleRate, totalFrames)

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(8192)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                activeTrack = track
                track.play()

                val chunkShorts = 4096
                var offset = 0
                while (running.get() && offset < pcm.size) {
                    val count = minOf(chunkShorts, pcm.size - offset)
                    val written = track.write(pcm, offset, count)
                    if (written <= 0) break
                    offset += written
                }
            } catch (_: Throwable) {
                // Gracefully exit on emulator/audio-focus restrictions
            } finally {
                running.set(false)
                try {
                    track?.pause()
                    track?.flush()
                    track?.stop()
                } catch (_: Throwable) {}
                try {
                    track?.release()
                } catch (_: Throwable) {}
                if (activeTrack === track) {
                    activeTrack = null
                }
                onFinished()
            }
        }, "MGarmacSoundTest").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        val t = activeTrack
        activeTrack = null
        try {
            t?.pause()
            t?.flush()
            t?.stop()
        } catch (_: Throwable) {}
    }

    companion object {
        /**
         * Synthesizes a musical studio soundcheck containing:
         * - Tight 58 Hz / 116 Hz sub-bass kick pulses (tests Sub-Bass Punch & speaker virtual bass)
         * - Warm D-minor9 stereo pad chord (tests Volume Rise & MBC fullness)
         * - 3D orbital panning upper chime sweeping Left -> Center -> Right -> Wide (tests 3D Surround)
         */
        internal fun buildStereoSpatialDemoPcm(sampleRate: Int, totalFrames: Int): ShortArray {
            val out = ShortArray(totalFrames * 2)
            val twoPi = 2.0 * PI
            val sr = sampleRate.toDouble()

            // D minor 9 chord frequencies (Hz): D3, A3, C4, E4, F4, A4
            val chordFreqs = doubleArrayOf(146.83, 220.00, 261.63, 329.63, 349.23, 440.00)

            for (i in 0 until totalFrames) {
                val t = i / sr
                val progress = t / (totalFrames / sr)

                // Smooth global fade-in (0.12s) and fade-out (0.35s)
                val fadeIn = (t / 0.12).coerceIn(0.0, 1.0)
                val fadeOut = ((1.0 - progress) / 0.10).coerceIn(0.0, 1.0)
                val masterEnv = fadeIn * fadeOut

                // 1) Center-locked sub-bass thump repeating every 0.90s
                val beatT = t % 0.90
                val kickEnv = exp(-beatT * 7.5)
                val kickFreq = 54.0 + 48.0 * exp(-beatT * 28.0)
                val subKick = (sin(twoPi * kickFreq * beatT) * 0.30 +
                    sin(twoPi * (kickFreq * 2.0) * beatT) * 0.08) * kickEnv

                // 2) Wide lush stereo pad chord (slightly detuned L vs R for true stereo width)
                var padL = 0.0
                var padR = 0.0
                for (k in chordFreqs.indices) {
                    val f = chordFreqs[k]
                    val w = if (k < 2) 0.065 else 0.045
                    padL += sin(twoPi * (f * 0.9992) * t + k * 0.7) * w
                    padR += sin(twoPi * (f * 1.0008) * t + k * 1.3) * w
                }
                val padBreath = 0.75 + 0.25 * sin(twoPi * 0.55 * t)
                padL *= padBreath
                padR *= padBreath

                // 3) 3D orbital spatial sparkle sweep (1.3 kHz + 2.6 kHz + 5.2 kHz harmonics panning L <-> R)
                val panAngle = (0.5 + 0.5 * sin(twoPi * 0.55 * t - PI / 2.0)) * (PI / 2.0)
                val panL = cos(panAngle)
                val panR = sin(panAngle)
                val chimePulse = 0.55 + 0.45 * sin(twoPi * 2.2 * t)
                val chime = (sin(twoPi * 1174.66 * t) * 0.10 +
                    sin(twoPi * 2349.32 * t) * 0.055 +
                    sin(twoPi * 4698.64 * t) * 0.025) * chimePulse

                val sampleL = ((subKick + padL + chime * panL) * masterEnv * 0.78).coerceIn(-0.98, 0.98)
                val sampleR = ((subKick + padR + chime * panR) * masterEnv * 0.78).coerceIn(-0.98, 0.98)

                out[i * 2] = (sampleL * 32767.0).toInt().toShort()
                out[i * 2 + 1] = (sampleR * 32767.0).toInt().toShort()
            }
            return out
        }
    }
}
