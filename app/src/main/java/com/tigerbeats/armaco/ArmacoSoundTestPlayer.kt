package com.tigerbeats.armaco

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Self-contained zero-dependency stereo 3D acoustic soundcheck generator with real-time
 * Surround Visualizer telemetry.
 *
 * Supports three specialized auditioning modes routed through [AudioAttributes.USAGE_MEDIA] so the
 * whole-device MG ARMAC-O hardware DSP processes them live:
 *  - [SoundTestMode.SONG_LOVER_HIFI]: Velvet sub-bass + Dmaj9/Bm9 studio mastering chords + vocal lead + air sheen
 *  - [SoundTestMode.SURROUND_3D]: 360° orbital L/R soundstage sweep + tight kick + wide spatial harmonics
 *  - [SoundTestMode.DIALOGUE_VOCAL]: Warm human vocal-formant phrases centered over a gentle stereo bed
 */
internal class ArmacoSoundTestPlayer {

    private val running = AtomicBoolean(false)
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var activeTrack: AudioTrack? = null

    private val _telemetry = MutableStateFlow(SurroundVisualizerTelemetry())
    val telemetry: StateFlow<SurroundVisualizerTelemetry> = _telemetry.asStateFlow()

    fun isPlaying(): Boolean = running.get()

    fun start(
        mode: SoundTestMode = SoundTestMode.SONG_LOVER_HIFI,
        onFinished: () -> Unit
    ) {
        stop()
        val myGen = generation.incrementAndGet()
        running.set(true)

        Thread({
            var track: AudioTrack? = null
            try {
                val sampleRate = 48_000
                val durationSec = 5.4
                val totalFrames = (sampleRate * durationSec).toInt()
                val pcm = buildModeDemoPcm(mode, sampleRate, totalFrames)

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

                if (generation.get() != myGen) return@Thread
                activeTrack = track
                track.play()

                // 2048 stereo frames = 4096 shorts (~42.6 ms per telemetry update -> ~24 fps smooth radar)
                val chunkShorts = 4096
                var offset = 0
                while (running.get() && generation.get() == myGen && offset < pcm.size) {
                    val count = minOf(chunkShorts, pcm.size - offset)
                    val frameIndex = offset / 2
                    val tSec = frameIndex.toDouble() / sampleRate.toDouble()
                    _telemetry.value = analyzeChunkTelemetry(pcm, offset, count, tSec, mode)
                    val written = track.write(pcm, offset, count)
                    if (written <= 0) break
                    offset += written
                }
            } catch (_: Throwable) {
                // Gracefully exit on emulator/audio-focus restrictions
            } finally {
                val isLatest = generation.get() == myGen
                if (isLatest) {
                    running.set(false)
                    _telemetry.value = SurroundVisualizerTelemetry(isLiveAudioSignal = false)
                }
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
                if (isLatest) {
                    onFinished()
                }
            }
        }, "MGarmacSoundTest-$myGen").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        generation.incrementAndGet()
        running.set(false)
        _telemetry.value = SurroundVisualizerTelemetry(isLiveAudioSignal = false)
        val t = activeTrack
        activeTrack = null
        try {
            t?.pause()
            t?.flush()
            t?.stop()
        } catch (_: Throwable) {}
    }

    private fun analyzeChunkTelemetry(
        pcm: ShortArray,
        offset: Int,
        count: Int,
        tSec: Double,
        mode: SoundTestMode
    ): SurroundVisualizerTelemetry {
        val frames = count / 2
        if (frames <= 0) return SurroundVisualizerTelemetry(isLiveAudioSignal = true)

        var sumL2 = 0.0
        var sumR2 = 0.0
        var sumMid2 = 0.0
        var sumSide2 = 0.0
        var highDiffSum = 0.0
        var prevMid = 0.0
        var lpState = 0.0
        var sumBass2 = 0.0

        var idx = offset
        val end = offset + frames * 2
        while (idx < end) {
            val l = pcm[idx].toDouble() / 32768.0
            val r = pcm[idx + 1].toDouble() / 32768.0
            val mid = (l + r) * 0.5
            val side = (l - r) * 0.5
            sumL2 += l * l
            sumR2 += r * r
            sumMid2 += mid * mid
            sumSide2 += side * side
            // Simple 1-pole low-pass ~180 Hz for sub-bass energy
            lpState += 0.024 * (mid - lpState)
            sumBass2 += lpState * lpState
            // First difference approximates high-frequency air/shimmer energy
            val diff = mid - prevMid
            highDiffSum += abs(diff)
            prevMid = mid
            idx += 2
        }

        val invF = 1.0 / frames.toDouble()
        val rmsL = (sqrt(sumL2 * invF) * 2.4).coerceIn(0.0, 1.0).toFloat()
        val rmsR = (sqrt(sumR2 * invF) * 2.4).coerceIn(0.0, 1.0).toFloat()
        val rmsBass = (sqrt(sumBass2 * invF) * 3.1).coerceIn(0.0, 1.0).toFloat()
        val rmsMid = (sqrt(sumMid2 * invF) * 2.5).coerceIn(0.0, 1.0).toFloat()
        val rmsSide = (sqrt(sumSide2 * invF) * 3.8).coerceIn(0.0, 1.0).toFloat()
        val air = ((highDiffSum * invF) * 9.5 + rmsSide * 0.35).coerceIn(0.0, 1.0).toFloat()

        val pan = when (mode) {
            SoundTestMode.SURROUND_3D -> sin(2.0 * PI * 0.45 * tSec).toFloat().coerceIn(-1f, 1f)
            SoundTestMode.DIALOGUE_VOCAL -> ((rmsR - rmsL) * 0.9f).coerceIn(-0.45f, 0.45f)
            SoundTestMode.SONG_LOVER_HIFI -> ((rmsR - rmsL) * 1.4f + 0.35f * sin(2.0 * PI * 0.32 * tSec).toFloat())
                .coerceIn(-1f, 1f)
        }

        return SurroundVisualizerTelemetry(
            bassEnergy = rmsBass,
            vocalCenterEnergy = rmsMid,
            leftStageEnergy = rmsL,
            rightStageEnergy = rmsR,
            airShimmerEnergy = air,
            panPosition = pan,
            isLiveAudioSignal = true
        )
    }

    companion object {
        /**
         * Preserved default stereo 3D soundcheck generator for backward compatibility and unit tests.
         */
        internal fun buildStereoSpatialDemoPcm(sampleRate: Int, totalFrames: Int): ShortArray {
            return buildModeDemoPcm(SoundTestMode.SURROUND_3D, sampleRate, totalFrames)
        }

        /**
         * Synthesizes high-clarity studio audio tailored to each [SoundTestMode] so the user can
         * audition Song Lover Hi-Fi balance, 360° Surround Virtualizer width, or Dialogue Enhancer focus.
         */
        internal fun buildModeDemoPcm(
            mode: SoundTestMode,
            sampleRate: Int,
            totalFrames: Int
        ): ShortArray = when (mode) {
            SoundTestMode.SONG_LOVER_HIFI -> buildSongLoverHiFiPcm(sampleRate, totalFrames)
            SoundTestMode.SURROUND_3D -> buildSurroundSweepPcm(sampleRate, totalFrames)
            SoundTestMode.DIALOGUE_VOCAL -> buildDialogueVocalPcm(sampleRate, totalFrames)
        }

        private fun buildSongLoverHiFiPcm(sampleRate: Int, totalFrames: Int): ShortArray {
            val out = ShortArray(totalFrames * 2)
            val twoPi = 2.0 * PI
            val sr = sampleRate.toDouble()
            val totalSec = totalFrames / sr

            // Warm audiophile chord progression: Dmaj9 (first half) -> Bm9 (second half)
            val chordA = doubleArrayOf(146.83, 220.00, 277.18, 329.63, 369.99, 440.00)
            val chordB = doubleArrayOf(123.47, 185.00, 220.00, 277.18, 293.66, 369.99)
            val melodyNotes = doubleArrayOf(587.33, 659.25, 739.99, 880.00, 739.99, 659.25)

            for (i in 0 until totalFrames) {
                val t = i / sr
                val progress = t / totalSec
                val fadeIn = (t / 0.14).coerceIn(0.0, 1.0)
                val fadeOut = ((1.0 - progress) / 0.10).coerceIn(0.0, 1.0)
                val masterEnv = fadeIn * fadeOut

                // 1) Velvet warm sub-bass groove (58 Hz / 116 Hz) every 0.90s
                val beatT = t % 0.90
                val kickEnv = exp(-beatT * 6.8)
                val kickFreq = 52.0 + 42.0 * exp(-beatT * 24.0)
                val sub = (sin(twoPi * kickFreq * beatT) * 0.28 +
                    sin(twoPi * (kickFreq * 2.0) * beatT) * 0.08) * kickEnv

                // 2) Wide acoustic studio chord bed with subtle L/R harmonic micro-detuning
                val blend = ((progress - 0.45) / 0.10).coerceIn(0.0, 1.0)
                var padL = 0.0
                var padR = 0.0
                for (k in chordA.indices) {
                    val f = chordA[k] * (1.0 - blend) + chordB[k] * blend
                    val w = if (k < 2) 0.062 else 0.040
                    padL += sin(twoPi * (f * 0.9991) * t + k * 0.65) * w
                    padR += sin(twoPi * (f * 1.0009) * t + k * 1.25) * w
                }

                // 3) Center-focused silky melodic motif (tests vocal/lead clarity & Clean Boost)
                val noteIdx = ((t / 0.90).toInt()).coerceIn(0, melodyNotes.lastIndex)
                val noteT = t % 0.90
                val noteEnv = (noteT / 0.04).coerceIn(0.0, 1.0) * exp(-noteT * 2.2)
                val mf = melodyNotes[noteIdx]
                val lead = (sin(twoPi * mf * t) * 0.14 +
                    sin(twoPi * mf * 2.0 * t) * 0.055 +
                    sin(twoPi * mf * 3.0 * t) * 0.022) * noteEnv

                // 4) Delicate stereo air shimmer (3.5 kHz & 7.0 kHz) floating gently L <-> R
                val pan = 0.5 + 0.38 * sin(twoPi * 0.35 * t)
                val shimmer = (sin(twoPi * 3520.0 * t) * 0.028 + sin(twoPi * 7040.0 * t) * 0.016) *
                    (0.6 + 0.4 * sin(twoPi * 1.8 * t))

                val sampleL = ((sub + padL + lead + shimmer * (1.0 - pan)) * masterEnv * 0.80).coerceIn(-0.98, 0.98)
                val sampleR = ((sub + padR + lead + shimmer * pan) * masterEnv * 0.80).coerceIn(-0.98, 0.98)

                out[i * 2] = (sampleL * 32767.0).toInt().toShort()
                out[i * 2 + 1] = (sampleR * 32767.0).toInt().toShort()
            }
            return out
        }

        private fun buildSurroundSweepPcm(sampleRate: Int, totalFrames: Int): ShortArray {
            val out = ShortArray(totalFrames * 2)
            val twoPi = 2.0 * PI
            val sr = sampleRate.toDouble()
            val chordFreqs = doubleArrayOf(146.83, 220.00, 261.63, 329.63, 349.23, 440.00)

            for (i in 0 until totalFrames) {
                val t = i / sr
                val progress = t / (totalFrames / sr)
                val fadeIn = (t / 0.12).coerceIn(0.0, 1.0)
                val fadeOut = ((1.0 - progress) / 0.10).coerceIn(0.0, 1.0)
                val masterEnv = fadeIn * fadeOut

                val beatT = t % 0.90
                val kickEnv = exp(-beatT * 7.5)
                val kickFreq = 54.0 + 48.0 * exp(-beatT * 28.0)
                val subKick = (sin(twoPi * kickFreq * beatT) * 0.30 +
                    sin(twoPi * (kickFreq * 2.0) * beatT) * 0.08) * kickEnv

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

                // Wide 360° orbital chime panning L <-> R
                val panAngle = (0.5 + 0.5 * sin(twoPi * 0.45 * t - PI / 2.0)) * (PI / 2.0)
                val panL = cos(panAngle)
                val panR = sin(panAngle)
                val chimePulse = 0.55 + 0.45 * sin(twoPi * 2.2 * t)
                val chime = (sin(twoPi * 1174.66 * t) * 0.11 +
                    sin(twoPi * 2349.32 * t) * 0.060 +
                    sin(twoPi * 4698.64 * t) * 0.028) * chimePulse

                val sampleL = ((subKick + padL + chime * panL) * masterEnv * 0.78).coerceIn(-0.98, 0.98)
                val sampleR = ((subKick + padR + chime * panR) * masterEnv * 0.78).coerceIn(-0.98, 0.98)

                out[i * 2] = (sampleL * 32767.0).toInt().toShort()
                out[i * 2 + 1] = (sampleR * 32767.0).toInt().toShort()
            }
            return out
        }

        private fun buildDialogueVocalPcm(sampleRate: Int, totalFrames: Int): ShortArray {
            val out = ShortArray(totalFrames * 2)
            val twoPi = 2.0 * PI
            val sr = sampleRate.toDouble()

            for (i in 0 until totalFrames) {
                val t = i / sr
                val progress = t / (totalFrames / sr)
                val fadeIn = (t / 0.12).coerceIn(0.0, 1.0)
                val fadeOut = ((1.0 - progress) / 0.10).coerceIn(0.0, 1.0)
                val masterEnv = fadeIn * fadeOut

                // Soft wide cinematic room ambience so centered dialogue clarity stands out unmistakably
                val bedL = (sin(twoPi * 130.81 * t) * 0.07 + sin(twoPi * 196.0 * t + 0.4) * 0.05)
                val bedR = (sin(twoPi * 131.20 * t + 0.8) * 0.07 + sin(twoPi * 196.4 * t + 1.1) * 0.05)

                // Speech/vocal-formant harmonic cadence centered at 1 kHz - 3.2 kHz
                val phraseT = t % 0.65
                val syllableEnv = (phraseT / 0.05).coerceIn(0.0, 1.0) * exp(-phraseT * 3.8)
                val pitchMod = 185.0 + 28.0 * sin(twoPi * 1.15 * t)
                val voice = (
                    sin(twoPi * pitchMod * t) * 0.12 +
                        sin(twoPi * (pitchMod * 4.0) * t) * 0.11 +   // ~740 Hz F1 formant
                        sin(twoPi * (pitchMod * 8.0) * t) * 0.13 +   // ~1.5 kHz F2 vocal core
                        sin(twoPi * (pitchMod * 13.0) * t) * 0.09 +  // ~2.4 kHz presence
                        sin(twoPi * (pitchMod * 18.0) * t) * 0.045   // ~3.3 kHz articulation
                    ) * (0.35 + 0.65 * syllableEnv)

                val sampleL = ((bedL + voice) * masterEnv * 0.82).coerceIn(-0.98, 0.98)
                val sampleR = ((bedR + voice) * masterEnv * 0.82).coerceIn(-0.98, 0.98)

                out[i * 2] = (sampleL * 32767.0).toInt().toShort()
                out[i * 2 + 1] = (sampleR * 32767.0).toInt().toShort()
            }
            return out
        }
    }
}
