package com.tigerbeats.armaco

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class DeckId { A, B }

/**
 * Immutable snapshot of a deck's decoded 16-bit interleaved stereo PCM buffer.
 * Held inside a single AtomicReference so the audio thread never observes torn
 * buffer/frameCount/sampleRate state while tracks are replaced.
 */
data class DeckBufferSnapshot(
    val pcm: ShortArray,
    val totalFrames: Int,
    val sampleRate: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeckBufferSnapshot) return false
        return totalFrames == other.totalFrames &&
            sampleRate == other.sampleRate &&
            pcm.contentEquals(other.pcm)
    }

    override fun hashCode(): Int {
        var result = pcm.contentHashCode()
        result = 31 * result + totalFrames
        result = 31 * result + sampleRate
        return result
    }
}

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
    val isEngineRunning: Boolean = false,
    val usingPcm16: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Pure-JVM cancellation token controller ensuring overlapping render sessions can never
 * clobber each other's run state.
 */
internal class EngineTokenController<T> {
    private val lock = Any()
    private var active: Pair<AtomicBoolean, T>? = null

    fun current(): Pair<AtomicBoolean, T>? = synchronized(lock) { active }

    fun register(resource: T): AtomicBoolean {
        val token = AtomicBoolean(true)
        val prev = synchronized(lock) {
            val old = active
            active = token to resource
            old
        }
        prev?.first?.set(false)
        return token
    }

    fun takeAndStop(): Pair<AtomicBoolean, T>? {
        val prev = synchronized(lock) {
            val old = active
            active = null
            old
        }
        prev?.first?.set(false)
        return prev
    }

    fun clearIfCurrent(token: AtomicBoolean): Boolean = synchronized(lock) {
        if (active?.first === token) {
            active = null
            true
        } else {
            false
        }
    }
}

/**
 * Fixed-chunk collector for 16-bit interleaved stereo PCM shorts.
 * Avoids repeated copyOf() doubling spikes during MediaCodec decoding.
 */
internal class ShortChunkCollector(
    private val maxShorts: Int,
    private val chunkSize: Int = 65_536
) {
    private val chunks = ArrayDeque<ShortArray>()
    private var activeChunk = ShortArray(chunkSize.coerceAtMost(maxShorts.coerceAtLeast(2)))
    private var activeOffset = 0
    var totalShorts: Int = 0
        private set

    fun canWriteStereoFrame(): Boolean = totalShorts + 2 <= maxShorts

    fun writeStereoFrame(l: Short, r: Short): Boolean {
        if (totalShorts + 2 > maxShorts) return false
        if (activeOffset + 2 > activeChunk.size) {
            chunks.addLast(activeChunk)
            val remaining = maxShorts - totalShorts
            val nextSize = chunkSize.coerceAtMost(remaining.coerceAtLeast(2))
            activeChunk = ShortArray(nextSize)
            activeOffset = 0
        }
        activeChunk[activeOffset] = l
        activeChunk[activeOffset + 1] = r
        activeOffset += 2
        totalShorts += 2
        return true
    }

    fun flatten(): ShortArray {
        val result = ShortArray(totalShorts)
        var dest = 0
        while (chunks.isNotEmpty()) {
            val chunk = chunks.removeFirst()
            val copyLen = chunk.size.coerceAtMost(totalShorts - dest)
            if (copyLen > 0) {
                System.arraycopy(chunk, 0, result, dest, copyLen)
                dest += copyLen
            }
        }
        val tailLen = activeOffset.coerceAtMost(totalShorts - dest)
        if (tailLen > 0) {
            System.arraycopy(activeChunk, 0, result, dest, tailLen)
        }
        activeChunk = ShortArray(0)
        activeOffset = 0
        return result
    }
}

/**
 * Streaming linear downsampler used when input sample rate exceeds 48 kHz.
 * Maintains continuity across MediaCodec output buffer boundaries.
 */
internal class StereoDownsampler(srcRate: Int, dstRate: Int) {
    private var step = (srcRate.toDouble() / dstRate.toDouble()).coerceAtLeast(1.0)
    private var inIndex = 0L
    private var nextOutPos = 0.0
    private var hasPrev = false
    private var prevL = 0f
    private var prevR = 0f

    fun updateRates(srcRate: Int, dstRate: Int) {
        step = (srcRate.toDouble() / dstRate.toDouble()).coerceAtLeast(1.0)
    }

    fun pushFrame(l: Short, r: Short, collector: ShortChunkCollector): Boolean {
        val curL = l.toFloat()
        val curR = r.toFloat()
        if (step <= 1.0001) {
            val ok = collector.writeStereoFrame(l, r)
            hasPrev = true
            prevL = curL
            prevR = curR
            inIndex++
            nextOutPos = inIndex.toDouble()
            return ok
        }
        if (!hasPrev) {
            val ok = collector.writeStereoFrame(l, r)
            hasPrev = true
            prevL = curL
            prevR = curR
            nextOutPos = step
            inIndex = 1L
            return ok
        }
        val curIdxD = inIndex.toDouble()
        while (nextOutPos <= curIdxD) {
            val t = (nextOutPos - (curIdxD - 1.0)).coerceIn(0.0, 1.0).toFloat()
            val outL = (prevL + (curL - prevL) * t).roundToInt().coerceIn(-32768, 32767).toShort()
            val outR = (prevR + (curR - prevR) * t).roundToInt().coerceIn(-32768, 32767).toShort()
            if (!collector.writeStereoFrame(outL, outR)) {
                return false
            }
            nextOutPos += step
        }
        prevL = curL
        prevR = curR
        inIndex++
        return true
    }
}

/**
 * Real-time low-latency Dual-Deck DJ Audio Engine (MIT/Apache architecture inspired by
 * BeatWeave analysis, Kithara preallocated graph, and PikaMusic dual-deck Kotlin console).
 *
 * Uses zero GPL code: decodes local audio via Android MediaExtractor + MediaCodec into bounded
 * 16-bit interleaved stereo PCM snapshots, converts to Float on the fly during rendering, and
 * outputs through AudioTrack (32-bit float on wired/speaker when supported, 16-bit PCM fallback
 * for Bluetooth or float init failure).
 */
object DJMixer2Deck {

    private const val TAG = "DJMixer2Deck"
    internal const val WAVEFORM_BUCKETS = 96
    internal const val MAX_DECODE_SECONDS = 240
    internal const val MAX_DECODE_SAMPLE_RATE = 48_000
    internal const val MAX_DECK_PCM_BYTES = 46 * 1024 * 1024 // 46 MiB cap per deck
    private const val BYTES_PER_STEREO_FRAME = 4 // 2 channels * 2 bytes (Short)
    private const val BLOCK_FRAMES = 256
    private const val CHUNK_SHORTS = 32_768 * 2 // 128 KiB fixed decode chunks
    private const val INV_32768 = 1f / 32768f
    private const val MAX_CODEC_IDLE_POLLS = 240

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decodeMutex = Mutex()
    private val deckLoadGenA = AtomicInteger(0)
    private val deckLoadGenB = AtomicInteger(0)
    private var demoJobA: Job? = null
    private var demoJobB: Job? = null

    private val _uiState = MutableStateFlow(DjMixerUiState())
    val uiState: StateFlow<DjMixerUiState> = _uiState.asStateFlow()

    private class DeckRuntime(val id: DeckId) {
        val bufferRef = AtomicReference<DeckBufferSnapshot?>(null)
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

    private class EngineSession(
        val running: AtomicBoolean = AtomicBoolean(true),
        val trackRef: AtomicReference<AudioTrack?> = AtomicReference(null),
        @Volatile var thread: Thread? = null
    )

    private val deckA = DeckRuntime(DeckId.A)
    private val deckB = DeckRuntime(DeckId.B)
    private val masterProcessor = DjMasterBusProcessor(48_000.0)

    private val engineStartStopLock = Any()
    private val activeSessionRef = AtomicReference<EngineSession?>(null)
    @Volatile private var outputSampleRate = 48_000

    private fun deck(id: DeckId) = if (id == DeckId.A) deckA else deckB
    private fun deckGen(id: DeckId) = if (id == DeckId.A) deckLoadGenA else deckLoadGenB

    internal fun computeTargetSampleRate(inputSampleRate: Int): Int =
        inputSampleRate.coerceIn(8_000, MAX_DECODE_SAMPLE_RATE)

    internal fun computeMaxDecodeFrames(targetSampleRate: Int): Int {
        val safeSr = computeTargetSampleRate(targetSampleRate)
        val byTime = safeSr * MAX_DECODE_SECONDS
        val byMemory = MAX_DECK_PCM_BYTES / BYTES_PER_STEREO_FRAME
        return minOf(byTime, byMemory)
    }

    private fun updateDeckUi(id: DeckId, transform: (DjDeckUiState) -> DjDeckUiState) {
        _uiState.update { st ->
            if (id == DeckId.A) st.copy(deckA = transform(st.deckA))
            else st.copy(deckB = transform(st.deckB))
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /**
     * Loads a real local audio file (MP3, WAV, M4A, FLAC, OGG) into Deck A or B via MediaCodec.
     * Decodes are serialized with decodeMutex and stored as bounded 16-bit PCM snapshots.
     */
    fun loadLocalTrack(context: Context, id: DeckId, uri: Uri) {
        val app = context.applicationContext
        val myGen = deckGen(id).incrementAndGet()
        if (id == DeckId.A) demoJobA?.cancel() else demoJobB?.cancel()
        val displayTitle = queryDisplayName(app, uri)
        deck(id).isPlaying = false
        updateDeckUi(id) {
            it.copy(title = "Decoding $displayTitle…", isLoading = true, isPlaying = false)
        }
        clearError()

        scope.launch {
            val result = try {
                decodeMutex.withLock {
                    if (deckGen(id).get() != myGen) return@withLock null
                    decodeUriToStereoPcm16(app, uri)
                }
            } catch (_: CancellationException) {
                return@launch
            } catch (_: OutOfMemoryError) {
                DecodeResult.Failure("Not enough memory to decode $displayTitle")
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected decode failure for $uri", t)
                DecodeResult.Failure("Decode failed: ${t.message?.take(80) ?: t.javaClass.simpleName}")
            } ?: return@launch

            if (deckGen(id).get() != myGen) return@launch

            when (result) {
                is DecodeResult.Success -> {
                    val snap = result.snapshot
                    try {
                        val bpmRes = detectBpmAndBeatStart(snap.pcm, snap.totalFrames, snap.sampleRate)
                        val peaks = computeWaveformPeaks(snap.pcm, snap.totalFrames, WAVEFORM_BUCKETS)
                        if (deckGen(id).get() != myGen) return@launch
                        commitDeckSnapshot(id, snap, displayTitle, bpmRes.first, bpmRes.second, peaks)
                        ensureEngineRunning(app)
                    } catch (_: OutOfMemoryError) {
                        handleDeckLoadFailure(id, "Not enough memory for waveform analysis")
                    } catch (t: Throwable) {
                        Log.e(TAG, "Failed to finalize deck $id snapshot", t)
                        handleDeckLoadFailure(id, "Could not load track: ${t.message?.take(80) ?: t.javaClass.simpleName}")
                    }
                }
                is DecodeResult.Failure -> {
                    handleDeckLoadFailure(id, result.reason)
                }
            }
        }
    }

    private fun handleDeckLoadFailure(id: DeckId, reason: String) {
        val rt = deck(id)
        rt.isPlaying = false
        _uiState.update { st ->
            val updatedDeck = (if (id == DeckId.A) st.deckA else st.deckB).copy(
                title = "Load failed — tap to retry",
                isLoading = false,
                isLoaded = rt.bufferRef.get() != null,
                isPlaying = false
            )
            if (id == DeckId.A) st.copy(deckA = updatedDeck, errorMessage = reason)
            else st.copy(deckB = updatedDeck, errorMessage = reason)
        }
    }

    private fun commitDeckSnapshot(
        id: DeckId,
        snap: DeckBufferSnapshot,
        title: String,
        bpm: Float,
        firstBeatSec: Float,
        peaks: FloatArray
    ) {
        val rt = deck(id)
        rt.isPlaying = false
        rt.playheadFrame = 0.0
        rt.cueFrame = 0.0
        rt.tempoRatio = 1.0
        rt.bpm = bpm
        rt.firstBeatSec = firstBeatSec
        rt.loopBeats = 0
        rt.loopStartFrame = 0.0
        rt.loopEndFrame = 0.0
        rt.hotCuesFrame.fill(null)
        rt.eq.reset()
        rt.bufferRef.set(snap)

        updateDeckUi(id) {
            it.copy(
                title = title,
                isLoaded = true,
                isLoading = false,
                isPlaying = false,
                positionSec = 0f,
                durationSec = if (snap.sampleRate > 0) snap.totalFrames.toFloat() / snap.sampleRate else 0f,
                progress = 0f,
                bpm = bpm,
                effectiveBpm = bpm,
                tempoRatio = 1f,
                loopBeats = 0,
                hotCuesSec = listOf(null, null, null, null),
                waveformPeaks = peaks
            )
        }
    }

    internal data class DemoBeatResult(
        val snapshot: DeckBufferSnapshot,
        val bpm: Float,
        val title: String,
        val peaks: FloatArray
    )

    internal fun synthesizeDemoBeatSnapshot(id: DeckId): DemoBeatResult {
        val sr = MAX_DECODE_SAMPLE_RATE
        val bpm = if (id == DeckId.A) 128f else 132f
        val barSec = 4f * (60f / bpm)
        val totalSec = barSec * 8f
        val totalFrames = (totalSec * sr).toInt().coerceAtMost(computeMaxDecodeFrames(sr))
        val pcm = ShortArray(totalFrames * 2)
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
            pcm[f * 2] = (l * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            pcm[f * 2 + 1] = (r * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        val peaks = computeWaveformPeaks(pcm, totalFrames, WAVEFORM_BUCKETS)
        val title = if (id == DeckId.A) "Synth Club Beat 128 (Demo)" else "Synth Bassline 132 (Demo)"
        return DemoBeatResult(
            snapshot = DeckBufferSnapshot(pcm = pcm, totalFrames = totalFrames, sampleRate = sr),
            bpm = bpm,
            title = title,
            peaks = peaks
        )
    }

    /**
     * Generates a clearly labeled 8-bar synthesized club test beat off the main thread
     * and atomically publishes the completed DeckBufferSnapshot.
     */
    suspend fun loadSynthDemoBeatAsync(context: Context, id: DeckId, autoPlay: Boolean = false) {
        val app = context.applicationContext
        val myGen = deckGen(id).incrementAndGet()
        deck(id).isPlaying = false
        updateDeckUi(id) { it.copy(title = "Generating demo beat…", isLoading = true, isPlaying = false) }
        clearError()

        try {
            val demo = withContext(Dispatchers.Default) {
                synthesizeDemoBeatSnapshot(id)
            }
            if (deckGen(id).get() != myGen) return
            commitDeckSnapshot(id, demo.snapshot, demo.title, demo.bpm, 0f, demo.peaks)
            ensureEngineRunning(app)
            if (autoPlay && activeSessionRef.get()?.running?.get() == true && deckGen(id).get() == myGen) {
                deck(id).isPlaying = true
                updateDeckUi(id) { it.copy(isPlaying = true) }
            }
        } catch (ce: CancellationException) {
            if (deckGen(id).get() == myGen) {
                val hasLoaded = deck(id).bufferRef.get() != null
                updateDeckUi(id) { it.copy(isLoading = false, isLoaded = hasLoaded) }
            }
            throw ce
        } catch (_: OutOfMemoryError) {
            handleDeckLoadFailure(id, "Not enough memory to generate demo beat")
        } catch (t: Throwable) {
            Log.e(TAG, "Demo beat synthesis failed for deck $id", t)
            handleDeckLoadFailure(id, "Demo beat failed: ${t.message?.take(80) ?: t.javaClass.simpleName}")
        }
    }

    fun loadSynthDemoBeat(context: Context, id: DeckId, autoPlay: Boolean = false) {
        val app = context.applicationContext
        val prev = if (id == DeckId.A) demoJobA else demoJobB
        prev?.cancel()
        val job = scope.launch(Dispatchers.Default) {
            loadSynthDemoBeatAsync(app, id, autoPlay)
        }
        if (id == DeckId.A) demoJobA = job else demoJobB = job
    }

    fun togglePlay(context: Context, id: DeckId) {
        val rt = deck(id)
        if (rt.bufferRef.get() == null) {
            loadSynthDemoBeat(context, id, autoPlay = true)
            return
        }
        clearError()
        ensureEngineRunning(context.applicationContext)
        if (activeSessionRef.get()?.running?.get() != true) {
            rt.isPlaying = false
            updateDeckUi(id) { it.copy(isPlaying = false) }
            return
        }
        val nextPlaying = !rt.isPlaying
        rt.isPlaying = nextPlaying
        updateDeckUi(id) { it.copy(isPlaying = nextPlaying) }
    }

    fun tapCue(id: DeckId) {
        val rt = deck(id)
        val snap = rt.bufferRef.get() ?: return
        if (snap.totalFrames <= 0 || snap.sampleRate <= 0) return
        if (rt.isPlaying) {
            rt.isPlaying = false
            rt.playheadFrame = rt.cueFrame.coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        } else {
            rt.cueFrame = rt.playheadFrame.coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        }
        updateDeckUi(id) {
            it.copy(
                isPlaying = rt.isPlaying,
                positionSec = (rt.playheadFrame / snap.sampleRate).toFloat(),
                progress = (rt.playheadFrame / snap.totalFrames.coerceAtLeast(1)).toFloat()
            )
        }
    }

    fun seekToFraction(id: DeckId, fraction: Float) {
        val rt = deck(id)
        val snap = rt.bufferRef.get() ?: return
        if (snap.totalFrames <= 0 || snap.sampleRate <= 0) return
        val clamped = fraction.coerceIn(0f, 1f)
        rt.playheadFrame = (clamped * snap.totalFrames).toDouble().coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        updateDeckUi(id) {
            it.copy(
                positionSec = (rt.playheadFrame / snap.sampleRate).toFloat(),
                progress = clamped
            )
        }
    }

    fun setLoopBeats(id: DeckId, beats: Int) {
        val rt = deck(id)
        val snap = rt.bufferRef.get() ?: return
        if (snap.totalFrames <= 0 || snap.sampleRate <= 0 || rt.bpm <= 0f) return
        if (beats <= 0 || rt.loopBeats == beats) {
            rt.loopBeats = 0
            updateDeckUi(id) { it.copy(loopBeats = 0) }
            return
        }
        val beatFrames = (60.0 / rt.bpm) * snap.sampleRate
        rt.loopStartFrame = rt.playheadFrame.coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        rt.loopEndFrame = (rt.loopStartFrame + beatFrames * beats).coerceAtMost(snap.totalFrames.toDouble())
        rt.loopBeats = beats
        updateDeckUi(id) { it.copy(loopBeats = beats) }
    }

    fun triggerHotCue(id: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val rt = deck(id)
        val snap = rt.bufferRef.get() ?: return
        if (snap.totalFrames <= 0 || snap.sampleRate <= 0) return
        val existing = rt.hotCuesFrame[slot]
        if (existing == null) {
            rt.hotCuesFrame[slot] = rt.playheadFrame.coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        } else {
            rt.playheadFrame = existing.coerceIn(0.0, (snap.totalFrames - 1).toDouble())
        }
        val listSec = rt.hotCuesFrame.map { f -> f?.let { (it / snap.sampleRate).toFloat() } }
        updateDeckUi(id) {
            it.copy(
                hotCuesSec = listSec,
                positionSec = (rt.playheadFrame / snap.sampleRate).toFloat(),
                progress = (rt.playheadFrame / snap.totalFrames.coerceAtLeast(1)).toFloat()
            )
        }
    }

    fun clearHotCue(id: DeckId, slot: Int) {
        if (slot !in 0..3) return
        val rt = deck(id)
        val sr = rt.bufferRef.get()?.sampleRate ?: MAX_DECODE_SAMPLE_RATE
        rt.hotCuesFrame[slot] = null
        val listSec = rt.hotCuesFrame.map { f -> f?.let { (it / sr.coerceAtLeast(1)).toFloat() } }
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

        val refSnap = ref.bufferRef.get()
        val targetSnap = target.bufferRef.get()
        if (targetSnap != null && refSnap != null &&
            targetSnap.totalFrames > 0 && refSnap.totalFrames > 0 &&
            targetSnap.sampleRate > 0 && refSnap.sampleRate > 0
        ) {
            val refBeatSec = 60.0 / ref.bpm
            val refPosSec = ref.playheadFrame / refSnap.sampleRate
            val refPhase = (((refPosSec - ref.firstBeatSec) % refBeatSec) + refBeatSec) % refBeatSec / refBeatSec

            val targetBeatSec = 60.0 / target.bpm
            val targetPosSec = target.playheadFrame / targetSnap.sampleRate
            val curBeatIndex = kotlin.math.floor((targetPosSec - target.firstBeatSec) / targetBeatSec)
            val maxSec = (targetSnap.totalFrames.toDouble() / targetSnap.sampleRate) - 0.01
            val alignedSec = (target.firstBeatSec + (curBeatIndex + refPhase) * targetBeatSec)
                .coerceIn(0.0, maxSec.coerceAtLeast(0.0))
            target.playheadFrame = alignedSec * targetSnap.sampleRate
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

    private fun isBluetoothOutputActive(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { info ->
                when (info.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
                    else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
                        info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        )
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private data class BuiltAudioTrack(
        val track: AudioTrack,
        val usePcm16: Boolean,
        val bufferBytes: Int
    )

    private fun buildAudioTrack(sampleRate: Int, preferFloat: Boolean): BuiltAudioTrack? {
        if (preferFloat) {
            val floatTrack = tryBuildTrack(sampleRate, AudioFormat.ENCODING_PCM_FLOAT, lowLatency = true)
            if (floatTrack != null) return floatTrack
        }
        return tryBuildTrack(sampleRate, AudioFormat.ENCODING_PCM_16BIT, lowLatency = preferFloat)
    }

    private fun tryBuildTrack(sampleRate: Int, encoding: Int, lowLatency: Boolean): BuiltAudioTrack? {
        val bytesPerFrame = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 8 else 4
        val rawMin = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, encoding)
        if (rawMin <= 0) return null
        val bufBytes = if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
            (rawMin * 2).coerceAtLeast(BLOCK_FRAMES * bytesPerFrame * 4)
        } else {
            rawMin.coerceAtLeast(BLOCK_FRAMES * bytesPerFrame * 2)
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && lowLatency) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val track = runCatching { builder.build() }.getOrNull() ?: return null
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return null
        }
        return BuiltAudioTrack(
            track = track,
            usePcm16 = (encoding == AudioFormat.ENCODING_PCM_16BIT),
            bufferBytes = bufBytes
        )
    }

    private fun releaseTrackOnce(session: EngineSession) {
        val tr = session.trackRef.getAndSet(null) ?: return
        runCatching { tr.pause() }
        runCatching { tr.flush() }
        runCatching { tr.stop() }
        runCatching { tr.release() }
    }

    private fun stopSessionAndJoin(session: EngineSession) {
        session.running.set(false)
        releaseTrackOnce(session)
        val th = session.thread
        if (th != null && th !== Thread.currentThread()) {
            runCatching { th.join(400L) }
        }
    }

    fun ensureEngineRunning(context: Context) {
        val app = context.applicationContext
        synchronized(engineStartStopLock) {
            val existing = activeSessionRef.get()
            if (existing != null && existing.running.get() && existing.thread?.isAlive == true) {
                return
            }
            if (existing != null) {
                activeSessionRef.compareAndSet(existing, null)
                stopSessionAndJoin(existing)
            }

            val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val nativeRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000
            val sr = nativeRate.coerceIn(44_100, 192_000)
            outputSampleRate = sr

            deckA.eq.setSampleRate(sr.toDouble())
            deckB.eq.setSampleRate(sr.toDouble())
            masterProcessor.setSampleRate(sr.toDouble())

            val btActive = isBluetoothOutputActive(app)
            val built = buildAudioTrack(sampleRate = sr, preferFloat = !btActive)
            if (built == null) {
                deckA.isPlaying = false
                deckB.isPlaying = false
                _uiState.update {
                    it.copy(
                        isEngineRunning = false,
                        deckA = it.deckA.copy(isPlaying = false),
                        deckB = it.deckB.copy(isPlaying = false),
                        errorMessage = "Audio output could not be initialized on this device"
                    )
                }
                return
            }

            val playOk = runCatching { built.track.play() }.isSuccess
            if (!playOk) {
                runCatching { built.track.release() }
                deckA.isPlaying = false
                deckB.isPlaying = false
                _uiState.update {
                    it.copy(
                        isEngineRunning = false,
                        deckA = it.deckA.copy(isPlaying = false),
                        deckB = it.deckB.copy(isPlaying = false),
                        errorMessage = "Could not start audio output track"
                    )
                }
                return
            }

            val session = EngineSession()
            session.trackRef.set(built.track)
            activeSessionRef.set(session)

            val bytesPerFrame = if (built.usePcm16) 4f else 8f
            val estLatencyMs = ((built.bufferBytes / bytesPerFrame) / sr) * 1000f
            _uiState.update {
                it.copy(
                    sampleRateHz = sr,
                    estimatedLatencyMs = estLatencyMs.coerceIn(4f, 120f),
                    isEngineRunning = true,
                    usingPcm16 = built.usePcm16,
                    errorMessage = null
                )
            }

            val thread = Thread({
                runCatching {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                }
                val mixBuf = FloatArray(BLOCK_FRAMES * 2)
                val mixPcm16 = if (built.usePcm16) ShortArray(BLOCK_FRAMES * 2) else null
                var frameCounter = 0
                var fatalError: String? = null

                try {
                    while (session.running.get()) {
                        val tr = session.trackRef.get() ?: break
                        val st = _uiState.value
                        val bypass = st.compareOriginalBypass

                        renderDeckBlock(deckA, sr, BLOCK_FRAMES)
                        renderDeckBlock(deckB, sr, BLOCK_FRAMES)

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

                        val written = if (mixPcm16 != null) {
                            var s = 0
                            while (s < total) {
                                mixPcm16[s] = (mixBuf[s].coerceIn(-1f, 1f) * 32767f)
                                    .roundToInt()
                                    .coerceIn(-32768, 32767)
                                    .toShort()
                                s++
                            }
                            tr.write(mixPcm16, 0, mixPcm16.size, AudioTrack.WRITE_BLOCKING)
                        } else {
                            tr.write(mixBuf, 0, mixBuf.size, AudioTrack.WRITE_BLOCKING)
                        }

                        if (written < 0) {
                            if (session.running.get()) {
                                Log.e(TAG, "AudioTrack write error code=$written")
                                fatalError = "Audio output error (code $written) — tap Play to retry"
                            }
                            break
                        }

                        frameCounter++
                        if (frameCounter % 6 == 0) {
                            pushTelemetrySnapshot()
                        }
                    }
                } catch (t: Throwable) {
                    if (session.running.get()) {
                        Log.e(TAG, "DJ render loop error", t)
                        fatalError = "DJ engine stopped: ${t.message?.take(80) ?: t.javaClass.simpleName}"
                    }
                } finally {
                    session.running.set(false)
                    releaseTrackOnce(session)
                    val wasCurrent = activeSessionRef.compareAndSet(session, null)
                    if (wasCurrent) {
                        deckA.isPlaying = false
                        deckB.isPlaying = false
                        _uiState.update {
                            it.copy(
                                isEngineRunning = false,
                                deckA = it.deckA.copy(isPlaying = false),
                                deckB = it.deckB.copy(isPlaying = false),
                                errorMessage = fatalError ?: it.errorMessage
                            )
                        }
                    } else if (fatalError != null) {
                        _uiState.update { it.copy(errorMessage = fatalError) }
                    }
                }
            }, "MGarmacDjRenderThread")
            session.thread = thread
            thread.start()
        }
    }

    fun stopEngine() {
        val prev: EngineSession?
        synchronized(engineStartStopLock) {
            prev = activeSessionRef.getAndSet(null)
            deckA.isPlaying = false
            deckB.isPlaying = false
            if (prev != null) {
                stopSessionAndJoin(prev)
            }
        }
        _uiState.update {
            it.copy(
                isEngineRunning = false,
                deckA = it.deckA.copy(isPlaying = false),
                deckB = it.deckB.copy(isPlaying = false)
            )
        }
    }

    private fun renderDeckBlock(rt: DeckRuntime, outSr: Int, frames: Int) {
        val snap = rt.bufferRef.get()
        val nextPos = renderDeckBlockFromSnapshot(
            snap = snap,
            isPlaying = rt.isPlaying,
            out = rt.buffer,
            frames = frames,
            outSr = outSr,
            tempoRatio = rt.tempoRatio,
            initialPlayheadFrame = rt.playheadFrame,
            loopBeats = rt.loopBeats,
            loopStartFrame = rt.loopStartFrame,
            loopEndFrame = rt.loopEndFrame
        )
        if (snap != null && rt.bufferRef.get() === snap) {
            rt.playheadFrame = nextPos
        }
    }

    internal fun renderDeckBlockFromSnapshot(
        snap: DeckBufferSnapshot?,
        isPlaying: Boolean,
        out: FloatArray,
        frames: Int,
        outSr: Int,
        tempoRatio: Double,
        initialPlayheadFrame: Double,
        loopBeats: Int,
        loopStartFrame: Double,
        loopEndFrame: Double
    ): Double {
        if (!isPlaying || snap == null || snap.totalFrames <= 1 || snap.pcm.size < 4 || snap.sampleRate <= 0 || outSr <= 0) {
            out.fill(0f)
            return initialPlayheadFrame
        }

        val pcm = snap.pcm
        val maxSafeFrames = minOf(snap.totalFrames, pcm.size / 2)
        if (maxSafeFrames <= 1) {
            out.fill(0f)
            return initialPlayheadFrame
        }

        val safeFrames = minOf(frames, out.size / 2)
        val step = (snap.sampleRate.toDouble() / outSr.toDouble()) * tempoRatio
        var pos = initialPlayheadFrame
        if (!pos.isFinite() || pos < 0.0 || pos >= maxSafeFrames - 1) {
            pos = 0.0
        }

        var i = 0
        while (i < safeFrames) {
            if (loopBeats > 0 && loopEndFrame > loopStartFrame + 64.0 && pos >= loopEndFrame) {
                pos = loopStartFrame.coerceIn(0.0, (maxSafeFrames - 2).toDouble())
            }
            if (pos >= maxSafeFrames - 1) {
                pos = 0.0 // seamless club wrap around
            }
            val i0 = pos.toInt().coerceIn(0, maxSafeFrames - 2)
            val i1 = i0 + 1
            val idx0 = i0 * 2
            val idx1 = i1 * 2
            if (idx0 >= 0 && (idx0 + 1) < pcm.size && (idx1 + 1) < pcm.size) {
                val frac = (pos - i0).toFloat()
                val l0 = pcm[idx0] * INV_32768
                val r0 = pcm[idx0 + 1] * INV_32768
                val l1 = pcm[idx1] * INV_32768
                val r1 = pcm[idx1 + 1] * INV_32768
                out[i * 2] = l0 + (l1 - l0) * frac
                out[i * 2 + 1] = r0 + (r1 - r0) * frac
            } else {
                out[i * 2] = 0f
                out[i * 2 + 1] = 0f
            }
            pos += step
            i++
        }
        var tail = safeFrames * 2
        while (tail < out.size) {
            out[tail] = 0f
            tail++
        }
        return pos
    }

    private fun pushTelemetrySnapshot() {
        val snapA = deckA.bufferRef.get()
        val snapB = deckB.bufferRef.get()
        val aPos = if (snapA != null && snapA.totalFrames > 0 && snapA.sampleRate > 0) {
            (deckA.playheadFrame / snapA.sampleRate).toFloat().coerceAtLeast(0f)
        } else 0f
        val aProg = if (snapA != null && snapA.totalFrames > 0) {
            (deckA.playheadFrame / snapA.totalFrames).toFloat().coerceIn(0f, 1f)
        } else 0f
        val bPos = if (snapB != null && snapB.totalFrames > 0 && snapB.sampleRate > 0) {
            (deckB.playheadFrame / snapB.sampleRate).toFloat().coerceAtLeast(0f)
        } else 0f
        val bProg = if (snapB != null && snapB.totalFrames > 0) {
            (deckB.playheadFrame / snapB.totalFrames).toFloat().coerceIn(0f, 1f)
        } else 0f

        val phaseDiff = computePhaseOffset(deckA, snapA, deckB, snapB)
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

    private fun computePhaseOffset(
        ref: DeckRuntime,
        refSnap: DeckBufferSnapshot?,
        target: DeckRuntime,
        targetSnap: DeckBufferSnapshot?
    ): Float {
        if (refSnap == null || targetSnap == null ||
            refSnap.totalFrames <= 0 || targetSnap.totalFrames <= 0 ||
            refSnap.sampleRate <= 0 || targetSnap.sampleRate <= 0 ||
            ref.bpm <= 1f || target.bpm <= 1f
        ) return 0f

        val rBeat = 60.0 / (ref.bpm * ref.tempoRatio)
        val rPos = ref.playheadFrame / refSnap.sampleRate
        val rPhase = (((rPos - ref.firstBeatSec) % rBeat) + rBeat) % rBeat / rBeat

        val tBeat = 60.0 / (target.bpm * target.tempoRatio)
        val tPos = target.playheadFrame / targetSnap.sampleRate
        val tPhase = (((tPos - target.firstBeatSec) % tBeat) + tBeat) % tBeat / tBeat

        var diff = tPhase - rPhase
        if (diff > 0.5) diff -= 1.0
        if (diff < -0.5) diff += 1.0
        return diff.toFloat()
    }

    private sealed class DecodeResult {
        data class Success(val snapshot: DeckBufferSnapshot) : DecodeResult()
        data class Failure(val reason: String) : DecodeResult()
    }

    private fun decodeUriToStereoPcm16(context: Context, uri: Uri): DecodeResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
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
            if (trackIndex < 0 || format == null) {
                return DecodeResult.Failure("No playable audio track found in file")
            }
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: return DecodeResult.Failure("Missing audio codec MIME type")

            var srcSr = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
            } else MAX_DECODE_SAMPLE_RATE
            var targetSr = computeTargetSampleRate(srcSr)
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2
            var pcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else AudioFormat.ENCODING_PCM_16BIT

            val maxFrames = computeMaxDecodeFrames(targetSr)
            val maxShorts = maxFrames * 2
            val collector = ShortChunkCollector(maxShorts = maxShorts, chunkSize = CHUNK_SHORTS)
            val downsampler = StereoDownsampler(srcRate = srcSr, dstRate = targetSr)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            codecStarted = true

            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var idlePolls = 0

            while (!outputEos && collector.canWriteStereoFrame()) {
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
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        idlePolls = 0
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSr = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
                            targetSr = computeTargetSampleRate(srcSr)
                            downsampler.updateRates(srcSr, targetSr)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idlePolls++
                        if (idlePolls > MAX_CODEC_IDLE_POLLS && inputEos) {
                            break
                        }
                    }
                    outIdx >= 0 -> {
                        idlePolls = 0
                        try {
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputEos = true
                            }
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val start = info.offset.coerceIn(0, outBuf.capacity())
                                val end = (info.offset + info.size).coerceIn(start, outBuf.capacity())
                                outBuf.position(start)
                                outBuf.limit(end)
                                val leBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val floatBuf = leBuf.asFloatBuffer()
                                    val chunkFrames = floatBuf.remaining() / channels
                                    var f = 0
                                    while (f < chunkFrames) {
                                        val lf = floatBuf.get(f * channels).coerceIn(-1f, 1f)
                                        val rf = if (channels >= 2) floatBuf.get(f * channels + 1).coerceIn(-1f, 1f) else lf
                                        val ls = (lf * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                                        val rs = (rf * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                                        if (!downsampler.pushFrame(ls, rs, collector)) break
                                        f++
                                    }
                                } else {
                                    val shortBuf = leBuf.asShortBuffer()
                                    val chunkFrames = shortBuf.remaining() / channels
                                    var f = 0
                                    while (f < chunkFrames) {
                                        val ls = shortBuf.get(f * channels)
                                        val rs = if (channels >= 2) shortBuf.get(f * channels + 1) else ls
                                        if (!downsampler.pushFrame(ls, rs, collector)) break
                                        f++
                                    }
                                }
                            }
                        } finally {
                            runCatching { codec.releaseOutputBuffer(outIdx, false) }
                        }
                    }
                }
            }

            val writtenFrames = collector.totalShorts / 2
            if (writtenFrames <= 0) {
                return DecodeResult.Failure("Decoded audio was empty — try WAV/MP3/M4A")
            }
            val flatPcm = collector.flatten()
            DecodeResult.Success(DeckBufferSnapshot(pcm = flatPcm, totalFrames = writtenFrames, sampleRate = targetSr))
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Out of memory decoding URI: $uri", oom)
            DecodeResult.Failure("Track too large — memory limit reached")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode URI: $uri", e)
            DecodeResult.Failure("Decode failed: ${e.message?.take(80) ?: e.javaClass.simpleName}")
        } finally {
            if (codecStarted) {
                runCatching { codec?.stop() }
            }
            runCatching { codec?.release() }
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
    fun detectBpmAndBeatStart(pcmInterleaved: ShortArray, frames: Int, sampleRate: Int): Pair<Float, Float> {
        val safeFrames = minOf(frames, pcmInterleaved.size / 2)
        if (sampleRate <= 0 || safeFrames < sampleRate * 4) return 128f to 0f
        val hop = (sampleRate / 100).coerceAtLeast(128) // ~10ms energy frames
        val envLen = (safeFrames / hop).coerceAtMost(3500)
        if (envLen <= 20) return 128f to 0f
        val env = FloatArray(envLen)
        var prevEnergy = 0f
        for (e in 0 until envLen) {
            var sum = 0f
            val base = e * hop * 2
            var s = 0
            while (s < hop && (base + s * 2 + 1) < pcmInterleaved.size) {
                val l = pcmInterleaved[base + s * 2] * INV_32768
                val r = pcmInterleaved[base + s * 2 + 1] * INV_32768
                val m = 0.5f * (l + r)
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

        val maxEnv = env.maxOrNull() ?: 1f
        val firstBeatIdx = env.indexOfFirst { it > maxEnv * 0.45f }.coerceAtLeast(0)
        return rounded to (firstBeatIdx / 100f)
    }

    fun computeWaveformPeaks(pcmInterleaved: ShortArray, frames: Int, buckets: Int): FloatArray {
        val out = FloatArray(buckets.coerceAtLeast(0))
        val safeFrames = minOf(frames, pcmInterleaved.size / 2)
        if (safeFrames <= 0 || buckets <= 0) return out
        val step = (safeFrames / buckets).coerceAtLeast(1)
        for (b in 0 until buckets) {
            val start = b * step
            val end = ((b + 1) * step).coerceAtMost(safeFrames)
            var peak = 0f
            var i = start
            while (i < end) {
                val idx = i * 2
                if (idx + 1 < pcmInterleaved.size) {
                    val v = maxOf(abs(pcmInterleaved[idx] * INV_32768), abs(pcmInterleaved[idx + 1] * INV_32768))
                    if (v > peak) peak = v
                }
                i += 4
            }
            out[b] = peak.coerceIn(0f, 1f)
        }
        return out
    }
}
