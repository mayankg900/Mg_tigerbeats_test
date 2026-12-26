package com.tigerbeats.armaco

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class DeckId { A, B }

data class DjDeckUiState(
    val id: DeckId,
    val title: String = "No Track Loaded",
    val isLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val positionSec: Float = 0f,
    val durationSec: Float = 0f,
    val progress: Float = 0f,
    val bpm: Float = 128f,
    val effectiveBpm: Float = 128f,
    val tempoRatio: Float = 1f,
    val phaseOffset: Float = 0f,
    val channelFader: Float = 1f,
    val eq: DjDeckEqState = DjDeckEqState(),
    val loopBeats: Int = 0, // 0 = off, else 1, 2, 4, 8
    val hotCuesSec: List<Float?> = listOf(null, null, null, null),
    val waveformPeaks: FloatArray = FloatArray(0)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DjDeckUiState) return false
        return id == other.id && title == other.title && isLoaded == other.isLoaded &&
            isLoading == other.isLoading && isPlaying == other.isPlaying &&
            positionSec == other.positionSec && durationSec == other.durationSec &&
            progress == other.progress && bpm == other.bpm && effectiveBpm == other.effectiveBpm &&
            tempoRatio == other.tempoRatio && phaseOffset == other.phaseOffset &&
            channelFader == other.channelFader && eq == other.eq &&
            loopBeats == other.loopBeats && hotCuesSec == other.hotCuesSec &&
            waveformPeaks.contentEquals(other.waveformPeaks)
    }

    override fun hashCode(): Int {
        var r = id.hashCode()
        r = 31 * r + title.hashCode()
        r = 31 * r + positionSec.hashCode()
        r = 31 * r + eq.hashCode()
        r = 31 * r + waveformPeaks.contentHashCode()
        return r
    }
}

data class DjMixerUiState(
    val deckA: DjDeckUiState = DjDeckUiState(DeckId.A),
    val deckB: DjDeckUiState = DjDeckUiState(DeckId.B),
    val crossfader: Float = 0.5f, // 0 = full A, 1 = full B
    val masterVolume: Float = 0.85f,
    val monoOutput: Boolean = false,
    val adaptiveLoudness: Boolean = false,
    val compareOriginalBypass: Boolean = false,
    val sampleRateHz: Int = 48_000,
    val estimatedLatencyMs: Float = 18f,
    val peakLevel: Float = 0f,
    val limiterReductionDb: Float = 0f,
    val autoProtectTrimDb: Float = 0f,
    val earGuardWarningActive: Boolean = false,
    val isEngineRunning: Boolean = false
)

/**
 * Real-time low-latency Dual-Deck DJ Audio Engine (MIT/Apache architecture inspired by
 * BeatWeave analysis, Kithara preallocated graph, and PikaMusic dual-deck Kotlin console).
 *
 * Uses zero GPL code: decodes local audio via Android MediaExtractor + MediaCodec and renders
 * stereo 32-bit float PCM straight through AudioTrack PERFORMANCE_MODE_LOW_LATENCY.
 */
object DJMixer2Deck {

    private const val WAVEFORM_BUCKETS = 96
    private const val MAX_DECODE_SECONDS = 360 // caps RAM cleanly for long mixes on mobile devices
    private const val BLOCK_FRAMES = 256

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _uiState = MutableStateFlow(DjMixerUiState())
    val uiState: StateFlow<DjMixerUiState> = _uiState.asStateFlow()

    private class DeckRuntime(val id: DeckId) {
        @Volatile var pcmInterleaved: FloatArray = FloatArray(0)
        @Volatile var totalFrames: Int = 0
        @Volatile var sampleRate: Int = 48_000
        @Volatile var playheadFrame: Double = 0.0
        @Volatile var isPlaying: Boolean = false
        @Volatile var tempoRatio: Double = 1.0
        @Volatile var bpm: Float = 128f
        @Volatile var firstBeatSec: Float = 0f
        @Volatile var cueFrame: Double = 0.0
        @Volatile var loopStartFrame: Double = 0.0
        @Volatile var loopEndFrame: Double = 0.0
        @Volatile var loopBeats: Int = 0
        @Volatile var channelFader: Float = 1f
        @Volatile var eqState: DjDeckEqState = DjDeckEqState()
        val hotCuesFrame = arrayOfNulls<Double>(4)
        val eq = DJEqualiser(48_000.0)
        val buffer = FloatArray(BLOCK_FRAMES * 2)
    }

    private val deckA = DeckRuntime(DeckId.A)
    private val deckB = DeckRuntime(DeckId.B)
    private val masterProcessor = DjMasterBusProcessor(48_000.0)

    @Volatile private var renderThread: Thread? = null
    @Volatile private var keepRunning = false
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var outputSampleRate = 48_000

    private fun deck(id: DeckId) = if (id == DeckId.A) deckA else deckB

    private fun updateDeckUi(id: DeckId, transform: (DjDeckUiState) -> DjDeckUiState) {
        _uiState.update { st ->
            if (id == DeckId.A) st.copy(deckA = transform(st.deckA))
            else st.copy(deckB = transform(st.deckB))
        }
    }

    /**
     * Loads a real local audio file (MP3, WAV, M4A, FLAC, OGG) into Deck A or B via MediaCodec.
     */
    fun loadLocalTrack(context: Context, id: DeckId, uri: Uri) {
        val app = context.applicationContext
        val displayTitle = queryDisplayName(app, uri)
        updateDeckUi(id) { it.copy(title = "Decoding $displayTitle…", isLoading = true, isPlaying = false) }
        deck(id).isPlaying = false

        scope.launch {
            val decoded = decodeUriToStereoFloat(app, uri)
            if (decoded != null && decoded.frames > 0) {
                val bpmRes = detectBpmAndBeatStart(decoded.pcm, decoded.frames, decoded.sampleRate)
                val peaks = computeWaveformPeaks(decoded.pcm, decoded.frames, WAVEFORM_BUCKETS)
                val rt = deck(id)
                rt.pcmInterleaved = decoded.pcm
                rt.totalFrames = decoded.frames
                rt.sampleRate = decoded.sampleRate
                rt.playheadFrame = 0.0
                rt.cueFrame = 0.0
                rt.tempoRatio = 1.0
                rt.bpm = bpmRes.first
                rt.firstBeatSec = bpmRes.second
                rt.loopBeats = 0
                rt.hotCuesFrame.fill(null)
                rt.eq.reset()
                updateDeckUi(id) {
                    it.copy(
                        title = displayTitle,
                        isLoaded = true,
                        isLoading = false,
                        isPlaying = false,
                        positionSec = 0f,
                        durationSec = decoded.frames.toFloat() / decoded.sampleRate,
                        progress = 0f,
                        bpm = bpmRes.first,
                        effectiveBpm = bpmRes.first,
                        tempoRatio = 1f,
                        loopBeats = 0,
                        hotCuesSec = listOf(null, null, null, null),
                        waveformPeaks = peaks
                    )
                }
                ensureEngineRunning(app)
            } else {
                updateDeckUi(id) { it.copy(title = "Decode failed — try WAV/MP3/M4A", isLoading = false, isLoaded = false) }
            }
        }
    }

    /**
     * Generates a clearly labeled 8-bar synthesized club test beat in memory so users can test
     * EQ knobs, KILL buttons, Filter sweep, Crossfader, Beat Sync, Loops & Limiter immediately.
     */
    fun loadSynthDemoBeat(context: Context, id: DeckId) {
        val sr = 48_000
        val bpm = if (id == DeckId.A) 128f else 132f
        val barSec = 4f * (60f / bpm)
        val totalSec = barSec * 8f
        val totalFrames = (totalSec * sr).toInt()
        val pcm = FloatArray(totalFrames * 2)
        val beatSec = 60.0 / bpm

        for (f in 0 until totalFrames) {
            val t = f.toDouble() / sr
            val beatPos = (t % beatSec)
            val beatIdx = (t / beatSec).toInt()

            // Punchy club kick (chest feel @ 52Hz pitch-dropping from 140Hz)
            val kickEnv = exp(-beatPos * 9.5)
            val kickPhase = 2.0 * PI * (52.0 * beatPos + (88.0 / 28.0) * (1.0 - exp(-beatPos * 28.0)))
            val kick = (sin(kickPhase) * kickEnv * 0.68).toFloat()

            // Off-beat hi-hat air (8–16 kHz crisp shimmer)
            val halfPos = ((t + beatSec * 0.5) % beatSec)
            val hatNoise = ((((f * 1103515245 + 12345) and 0x7fffffff).toFloat() / 0x7fffffff) * 2f - 1f)
            val hat = hatNoise * exp(-halfPos * 42.0).toFloat() * 0.14f

            // Bassline groove (distinct key for Deck A vs Deck B)
            val rootHz = if (id == DeckId.A) {
                if ((beatIdx / 4) % 2 == 0) 55.0 else 65.41
            } else {
                if ((beatIdx / 4) % 2 == 0) 73.42 else 61.74
            }
            val subBass = (sin(2.0 * PI * rootHz * t) * 0.24 * exp(-((t % (beatSec * 0.5)) * 4.0))).toFloat()

            // Warm synth chord body (MID-LOW / MID-HIGH test material)
            val chordGate = if (beatIdx % 2 == 0) 0.16 else 0.08
            val chord = (sin(2.0 * PI * rootHz * 4.0 * t) + 0.6 * sin(2.0 * PI * rootHz * 5.0 * t) + 0.4 * sin(2.0 * PI * rootHz * 6.0 * t)) * chordGate * exp(-beatPos * 2.2)

            val pan = sin(2.0 * PI * 0.25 * t).toFloat() * 0.15f
            val l = (kick + subBass + chord.toFloat() * (1f + pan) + hat * 0.95f).coerceIn(-0.98f, 0.98f)
            val r = (kick + subBass + chord.toFloat() * (1f - pan) + hat * 1.05f).coerceIn(-0.98f, 0.98f)
            pcm[f * 2] = l
            pcm[f * 2 + 1] = r
        }

        val rt = deck(id)
        rt.pcmInterleaved = pcm
        rt.totalFrames = totalFrames
        rt.sampleRate = sr
        rt.playheadFrame = 0.0
        rt.cueFrame = 0.0
        rt.tempoRatio = 1.0
        rt.bpm = bpm
        rt.firstBeatSec = 0f
        rt.loopBeats = 0
        rt.hotCuesFrame.fill(null)
        rt.eq.reset()

        val peaks = computeWaveformPeaks(pcm, totalFrames, WAVEFORM_BUCKETS)
        updateDeckUi(id) {
            it.copy(
                title = if (id == DeckId.A) "Synth Club Beat 128 (Demo)" else "Synth Bassline 132 (Demo)",
                isLoaded = true,
                isLoading = false,
                isPlaying = false,
                positionSec = 0f,
                durationSec = totalSec,
                progress = 0f,
                bpm = bpm,
                effectiveBpm = bpm,
                tempoRatio = 1f,
                loopBeats = 0,
                hotCuesSec = listOf(null, null, null, null),
                waveformPeaks = peaks
            )
        }
        ensureEngineRunning(context.applicationContext)
    }

    fun togglePlay(context: Context, id: DeckId) {
        val rt = deck(id)
        if (rt.totalFrames <= 0) {
            loadSynthDemoBeat(context, id)
        }
        ensureEngineRunning(context.applicationContext)
        rt.isPlaying = !rt.isPlaying
        updateDeckUi(id) { it.copy(isPlaying = rt.isPlaying) }
    }

    fun tapCue(id: DeckId) {
        val rt = deck(id)
        if (rt.totalFrames <= 0) return
        if (rt.isPlaying) {
            rt.isPlaying = false
            rt.playheadFrame = rt.cueFrame.coerceIn(0.0, rt.totalFrames.toDouble() - 1.0)
        } else {
            rt.cueFrame = rt.playheadFrame
        }
        updateDeckUi(id) {
            it.copy(
                isPlaying = rt.isPlaying,
                positionSec = (rt.playheadFrame / rt.sampleRate).toFloat(),
                progress = (rt.playheadFrame / rt.totalFrames.coerceAtLeast(1)).toFloat()
            )
        }
    }

    fun seekToFraction(id: DeckId, fraction: Float) {
        val rt = deck(id)
        if (rt.totalFrames <= 0) return
        val clamped = fraction.coerceIn(0f, 1f)
        rt.playheadFrame = (clamped * rt.totalFrames).toDouble().coerceIn(0.0, rt.totalFrames - 1.0)
        updateDeckUi(id) {
            it.copy(
                positionSec = (rt.playheadFrame / rt.sampleRate).toFloat(),
                progress = clamped
            )
        }
    }

    fun setLoopBeats(id: DeckId, beats: Int) {
        val rt = deck(id)
        if (rt.totalFrames <= 0 || rt.bpm <= 0f) return
        if (beats <= 0 || rt.loopBeats == beats) {
            rt.loopBeats = 0
            updateDeckUi(id) { it.copy(loopBeats = 0) }
            return
        }
        val beatFrames = (60.0 / rt.bpm) * rt.sampleRate
        rt.loopStartFrame = rt.playheadFrame
        rt.loopEndFrame = (rt.playheadFrame + beatFrames * beats).coerceAtMost(rt.totalFrames.toDouble())
        rt.loopBeats = beats
        updateDeckUi(id) { it.copy(loopBeats = beats) }
    }

    fun triggerHotCue(id: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val rt = deck(id)
        if (rt.totalFrames <= 0) return
        val existing = rt.hotCuesFrame[slot]
        if (existing == null) {
            rt.hotCuesFrame[slot] = rt.playheadFrame
        } else {
            rt.playheadFrame = existing.coerceIn(0.0, rt.totalFrames - 1.0)
        }
        val listSec = rt.hotCuesFrame.map { f -> f?.let { (it / rt.sampleRate).toFloat() } }
        updateDeckUi(id) {
            it.copy(
                hotCuesSec = listSec,
                positionSec = (rt.playheadFrame / rt.sampleRate).toFloat(),
                progress = (rt.playheadFrame / rt.totalFrames.coerceAtLeast(1)).toFloat()
            )
        }
    }

    fun clearHotCue(id: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val rt = deck(id)
        rt.hotCuesFrame[slot] = null
        val listSec = rt.hotCuesFrame.map { f -> f?.let { (it / rt.sampleRate).toFloat() } }
        updateDeckUi(id) { it.copy(hotCuesSec = listSec) }
    }

    /**
     * SYNC: Matches target deck BPM + beat phase accurately to the opposite reference deck.
     */
    fun syncDeckToOther(targetId: DeckId) {
        val refId = if (targetId == DeckId.A) DeckId.B else DeckId.A
        val ref = deck(refId)
        val target = deck(targetId)
        if (ref.bpm <= 1f || target.bpm <= 1f) return

        val refEffectiveBpm = ref.bpm * ref.tempoRatio.toFloat()
        val ratio = (refEffectiveBpm / target.bpm).coerceIn(0.65f, 1.50f)
        target.tempoRatio = ratio.toDouble()

        // Align beat phase offset cleanly if target track is loaded
        if (target.totalFrames > 0 && ref.totalFrames > 0) {
            val refBeatSec = 60.0 / ref.bpm
            val refPosSec = ref.playheadFrame / ref.sampleRate
            val refPhase = (((refPosSec - ref.firstBeatSec) % refBeatSec) + refBeatSec) % refBeatSec / refBeatSec

            val targetBeatSec = 60.0 / target.bpm
            val targetPosSec = target.playheadFrame / target.sampleRate
            val curBeatIndex = kotlin.math.floor((targetPosSec - target.firstBeatSec) / targetBeatSec)
            val alignedSec = (target.firstBeatSec + (curBeatIndex + refPhase) * targetBeatSec)
                .coerceIn(0.0, (target.totalFrames.toDouble() / target.sampleRate) - 0.01)
            target.playheadFrame = alignedSec * target.sampleRate
        }

        updateDeckUi(targetId) {
            it.copy(
                tempoRatio = ratio,
                effectiveBpm = target.bpm * ratio,
                phaseOffset = 0f
            )
        }
    }

    fun setEqBandGain(id: DeckId, band: DjEqBand, gainDb: Float) {
        val clamped = gainDb.coerceIn(DjEqBand.MIN_DB, DjEqBand.MAX_DB)
        val rt = deck(id)
        val cur = rt.eqState.band(band)
        rt.eqState = rt.eqState.withBand(band, cur.copy(gainDb = clamped))
        updateDeckUi(id) { it.copy(eq = rt.eqState) }
    }

    fun toggleEqKill(id: DeckId, band: DjEqBand) {
        val rt = deck(id)
        val cur = rt.eqState.band(band)
        rt.eqState = rt.eqState.withBand(band, cur.copy(killed = !cur.killed))
        updateDeckUi(id) { it.copy(eq = rt.eqState) }
    }

    fun setColorFilter(id: DeckId, value: Float) {
        val rt = deck(id)
        rt.eqState = rt.eqState.copy(colorFilter = value.coerceIn(-1f, 1f))
        updateDeckUi(id) { it.copy(eq = rt.eqState) }
    }

    fun setDeckGainDb(id: DeckId, gainDb: Float) {
        val rt = deck(id)
        rt.eqState = rt.eqState.copy(gainDb = gainDb.coerceIn(-18f, 12f))
        updateDeckUi(id) { it.copy(eq = rt.eqState) }
    }

    fun toggleBassBoostPro(id: DeckId) {
        val rt = deck(id)
        rt.eqState = rt.eqState.copy(bassBoostPro = !rt.eqState.bassBoostPro)
        updateDeckUi(id) { it.copy(eq = rt.eqState) }
    }

    fun setChannelFader(id: DeckId, fader: Float) {
        val clamped = fader.coerceIn(0f, 1f)
        deck(id).channelFader = clamped
        updateDeckUi(id) { it.copy(channelFader = clamped) }
    }

    fun setCrossfader(value: Float) {
        _uiState.update { it.copy(crossfader = value.coerceIn(0f, 1f)) }
    }

    fun setMasterVolume(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _uiState.update { it.copy(masterVolume = clamped, earGuardWarningActive = clamped > 0.85f) }
    }

    fun setMonoOutput(mono: Boolean) {
        _uiState.update { it.copy(monoOutput = mono) }
    }

    fun setAdaptiveLoudness(enabled: Boolean) {
        _uiState.update { it.copy(adaptiveLoudness = enabled) }
    }

    fun setCompareBypass(bypass: Boolean) {
        _uiState.update { it.copy(compareOriginalBypass = bypass) }
    }

    fun ensureEngineRunning(context: Context) {
        if (keepRunning && renderThread?.isAlive == true) return
        val app = context.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nativeRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000
        outputSampleRate = nativeRate.coerceIn(44_100, 192_000)

        deckA.eq.setSampleRate(outputSampleRate.toDouble())
        deckB.eq.setSampleRate(outputSampleRate.toDouble())
        masterProcessor.setSampleRate(outputSampleRate.toDouble())

        val minBufBytes = AudioTrack.getMinBufferSize(
            outputSampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(BLOCK_FRAMES * 8)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(outputSampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        val trackBuilder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val track = runCatching { trackBuilder.build() }.getOrNull() ?: return
        audioTrack = track
        runCatching { track.play() }

        val estLatencyMs = ((minBufBytes / 8f) / outputSampleRate) * 1000f
        _uiState.update {
            it.copy(
                sampleRateHz = outputSampleRate,
                estimatedLatencyMs = estLatencyMs.coerceIn(4f, 60f),
                isEngineRunning = true
            )
        }

        keepRunning = true
        val thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val mixBuf = FloatArray(BLOCK_FRAMES * 2)
            var frameCounter = 0

            while (keepRunning) {
                val st = _uiState.value
                val bypass = st.compareOriginalBypass

                renderDeckBlock(deckA, outputSampleRate, BLOCK_FRAMES)
                renderDeckBlock(deckB, outputSampleRate, BLOCK_FRAMES)

                deckA.eq.processStereoInPlace(deckA.buffer, BLOCK_FRAMES, deckA.eqState, bypass)
                deckB.eq.processStereoInPlace(deckB.buffer, BLOCK_FRAMES, deckB.eqState, bypass)

                val (xfA, xfB) = DJEqualiser.equalPowerCrossfadeGains(st.crossfader)
                val gainA = xfA * deckA.channelFader
                val gainB = xfB * deckB.channelFader

                var i = 0
                val total = BLOCK_FRAMES * 2
                while (i < total) {
                    mixBuf[i] = deckA.buffer[i] * gainA + deckB.buffer[i] * gainB
                    mixBuf[i + 1] = deckA.buffer[i + 1] * gainA + deckB.buffer[i + 1] * gainB
                    i += 2
                }

                masterProcessor.processInPlace(
                    interleaved = mixBuf,
                    frameCount = BLOCK_FRAMES,
                    masterVolume = st.masterVolume,
                    monoSum = st.monoOutput,
                    adaptiveLoudness = st.adaptiveLoudness,
                    bypassProcessing = bypass
                )

                try {
                    track.write(mixBuf, 0, mixBuf.size, AudioTrack.WRITE_BLOCKING)
                } catch (_: Throwable) {
                    break
                }

                frameCounter++
                if (frameCounter % 6 == 0) {
                    pushTelemetrySnapshot()
                }
            }
            runCatching {
                track.pause()
                track.flush()
                track.release()
            }
            audioTrack = null
            _uiState.update { it.copy(isEngineRunning = false) }
        }, "MGarmacDjRenderThread")
        renderThread = thread
        thread.start()
    }

    fun stopEngine() {
        keepRunning = false
        deckA.isPlaying = false
        deckB.isPlaying = false
        renderThread = null
        _uiState.update {
            it.copy(
                isEngineRunning = false,
                deckA = it.deckA.copy(isPlaying = false),
                deckB = it.deckB.copy(isPlaying = false)
            )
        }
    }

    private fun renderDeckBlock(rt: DeckRuntime, outSr: Int, frames: Int) {
        val out = rt.buffer
        val pcm = rt.pcmInterleaved
        val srcFrames = rt.totalFrames
        if (!rt.isPlaying || srcFrames <= 1 || pcm.isEmpty()) {
            out.fill(0f)
            return
        }

        val step = (rt.sampleRate.toDouble() / outSr.toDouble()) * rt.tempoRatio
        var pos = rt.playheadFrame
        var i = 0
        while (i < frames) {
            if (rt.loopBeats > 0 && rt.loopEndFrame > rt.loopStartFrame + 64 && pos >= rt.loopEndFrame) {
                pos = rt.loopStartFrame
            }
            if (pos >= srcFrames - 1) {
                pos = 0.0 // seamless club wrap around
            }
            val i0 = pos.toInt().coerceIn(0, srcFrames - 2)
            val frac = (pos - i0).toFloat()
            val idx0 = i0 * 2
            val idx1 = idx0 + 2
            out[i * 2] = pcm[idx0] + (pcm[idx1] - pcm[idx0]) * frac
            out[i * 2 + 1] = pcm[idx0 + 1] + (pcm[idx1 + 1] - pcm[idx0 + 1]) * frac
            pos += step
            i++
        }
        rt.playheadFrame = pos
    }

    private fun pushTelemetrySnapshot() {
        val aPos = if (deckA.totalFrames > 0) (deckA.playheadFrame / deckA.sampleRate).toFloat() else 0f
        val aProg = if (deckA.totalFrames > 0) (deckA.playheadFrame / deckA.totalFrames).toFloat().coerceIn(0f, 1f) else 0f
        val bPos = if (deckB.totalFrames > 0) (deckB.playheadFrame / deckB.sampleRate).toFloat() else 0f
        val bProg = if (deckB.totalFrames > 0) (deckB.playheadFrame / deckB.totalFrames).toFloat().coerceIn(0f, 1f) else 0f

        val phaseDiff = computePhaseOffset(deckA, deckB)
        _uiState.update { st ->
            st.copy(
                deckA = st.deckA.copy(positionSec = aPos, progress = aProg, phaseOffset = 0f),
                deckB = st.deckB.copy(positionSec = bPos, progress = bProg, phaseOffset = phaseDiff),
                peakLevel = masterProcessor.peakLevel,
                limiterReductionDb = masterProcessor.gainReductionDb,
                autoProtectTrimDb = masterProcessor.autoProtectTrimDb
            )
        }
    }

    private fun computePhaseOffset(ref: DeckRuntime, target: DeckRuntime): Float {
        if (ref.totalFrames <= 0 || target.totalFrames <= 0 || ref.bpm <= 1f || target.bpm <= 1f) return 0f
        val rBeat = 60.0 / (ref.bpm * ref.tempoRatio)
        val rPos = ref.playheadFrame / ref.sampleRate
        val rPhase = (((rPos - ref.firstBeatSec) % rBeat) + rBeat) % rBeat / rBeat

        val tBeat = 60.0 / (target.bpm * target.tempoRatio)
        val tPos = target.playheadFrame / target.sampleRate
        val tPhase = (((tPos - target.firstBeatSec) % tBeat) + tBeat) % tBeat / tBeat

        var diff = tPhase - rPhase
        if (diff > 0.5) diff -= 1.0
        if (diff < -0.5) diff += 1.0
        return diff.toFloat()
    }

    private data class DecodedAudio(val pcm: FloatArray, val frames: Int, val sampleRate: Int)

    private fun decodeUriToStereoFloat(context: Context, uri: Uri): DecodedAudio? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2

            val maxFrames = sr * MAX_DECODE_SECONDS
            val out = FloatArray(maxFrames.coerceAtMost(sr * 120) * 2)
            var writtenFrames = 0
            var growable = out

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false

            while (!outputEos && writtenFrames < maxFrames) {
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sz = extractor.readSampleData(inBuf, 0)
                            if (sz < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx >= 0) {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputEos = true
                    }
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shortBuf = outBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val sampleCount = shortBuf.remaining()
                        val chunkFrames = sampleCount / channels
                        if (writtenFrames + chunkFrames > growable.size / 2 && growable.size / 2 < maxFrames) {
                            val nextSize = ((growable.size * 2).coerceAtMost(maxFrames * 2))
                            growable = growable.copyOf(nextSize)
                        }
                        var f = 0
                        while (f < chunkFrames && writtenFrames < growable.size / 2) {
                            val l = shortBuf.get(f * channels) / 32768f
                            val r = if (channels >= 2) shortBuf.get(f * channels + 1) / 32768f else l
                            growable[writtenFrames * 2] = l
                            growable[writtenFrames * 2 + 1] = r
                            writtenFrames++
                            f++
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
            codec.stop()
            codec.release()
            DecodedAudio(growable.copyOf(writtenFrames * 2), writtenFrames, sr)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "Local Track"
    }

    /**
     * BeatWeave-inspired pure-Kotlin onset-energy autocorrelation BPM & beat-grid estimator.
     */
    fun detectBpmAndBeatStart(pcmInterleaved: FloatArray, frames: Int, sampleRate: Int): Pair<Float, Float> {
        if (frames < sampleRate * 4) return 128f to 0f
        val hop = (sampleRate / 100).coerceAtLeast(128) // ~10ms energy frames
        val envLen = (frames / hop).coerceAtMost(3500)
        val env = FloatArray(envLen)
        var prevEnergy = 0f
        for (e in 0 until envLen) {
            var sum = 0f
            val base = e * hop * 2
            var s = 0
            while (s < hop && (base + s * 2 + 1) < pcmInterleaved.size) {
                val m = 0.5f * (pcmInterleaved[base + s * 2] + pcmInterleaved[base + s * 2 + 1])
                sum += m * m
                s += 2
            }
            val energy = sqrt(sum)
            env[e] = (energy - prevEnergy).coerceAtLeast(0f)
            prevEnergy = energy
        }

        val minLag = (60f / 170f * 100f).roundToInt().coerceAtLeast(20)
        val maxLag = (60f / 75f * 100f).roundToInt().coerceAtMost(envLen / 2)
        var bestLag = 47 // ~128 BPM
        var bestScore = -1f
        for (lag in minLag..maxLag) {
            var score = 0f
            var i = 0
            while (i + lag < envLen) {
                score += env[i] * env[i + lag]
                i++
            }
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        val bpm = (6000f / bestLag).coerceIn(75f, 175f)
        val rounded = (bpm * 2f).roundToInt() / 2f

        // Find first strong onset for beat grid anchor
        val maxEnv = env.maxOrNull() ?: 1f
        val firstBeatIdx = env.indexOfFirst { it > maxEnv * 0.45f }.coerceAtLeast(0)
        return rounded to (firstBeatIdx / 100f)
    }

    fun computeWaveformPeaks(pcmInterleaved: FloatArray, frames: Int, buckets: Int): FloatArray {
        val out = FloatArray(buckets)
        if (frames <= 0 || buckets <= 0) return out
        val step = (frames / buckets).coerceAtLeast(1)
        for (b in 0 until buckets) {
            val start = b * step
            val end = ((b + 1) * step).coerceAtMost(frames)
            var peak = 0f
            var i = start
            while (i < end) {
                val idx = i * 2
                if (idx + 1 < pcmInterleaved.size) {
                    val v = maxOf(abs(pcmInterleaved[idx]), abs(pcmInterleaved[idx + 1]))
                    if (v > peak) peak = v
                }
                i += 4
            }
            out[b] = peak.coerceIn(0f, 1f)
        }
        return out
    }
}
