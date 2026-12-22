package com.example.cinema

import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class CinemaAspectMode(val label: String, val shortLabel: String) {
    FIT("Best Fit", "FIT"),
    FILL("Fill / Crop", "FILL"),
    STRETCH("Stretch", "STRETCH"),
    RATIO_16_9("16:9 Cinema", "16:9"),
    RATIO_4_3("4:3 Classic", "4:3");

    fun next(): CinemaAspectMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

enum class CinemaSheet {
    NONE,
    TRACKS_AND_SUBS,
    SPEED_AND_LOOP,
    AUDIO_AND_TIMER,
    URL_STREAM
}

data class CinemaVideoItem(
    val uri: String,
    val title: String,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val resolutionLabel: String = "",
    val sourceTag: String = "Local",
    val lastPlayedMs: Long = 0L
) {
    val progressFraction: Float
        get() = if (durationMs > 1_000L && positionMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class CinemaTrackOption(
    val id: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val detail: String,
    val selected: Boolean,
    val isDisableOption: Boolean = false
)

data class CinemaCodecStats(
    val videoCodec: String = "—",
    val audioCodec: String = "—",
    val resolution: String = "—",
    val frameRate: Float = 0f,
    val videoBitrateKbps: Int = 0,
    val audioBitrateKbps: Int = 0,
    val audioSampleRateHz: Int = 0,
    val audioChannels: Int = 0,
    val decoderName: String = "Hardware",
    val droppedFrames: Int = 0,
    val bufferAheadMs: Long = 0L
)

data class TimedSubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

sealed class CinemaGestureOverlay {
    data object None : CinemaGestureOverlay()
    data class Brightness(val fraction: Float) : CinemaGestureOverlay()
    data class Volume(val percent: Int) : CinemaGestureOverlay()
    data class Seek(val targetMs: Long, val deltaMs: Long, val durationMs: Long) : CinemaGestureOverlay()
    data class DoubleTapSeek(val forward: Boolean, val totalDeltaSec: Int) : CinemaGestureOverlay()
    data class FastForward(val speed: Float = 2.0f) : CinemaGestureOverlay()
    data class Zoom(val scale: Float) : CinemaGestureOverlay()
}

data class CinemaUiState(
    val currentVideo: CinemaVideoItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val aspectMode: CinemaAspectMode = CinemaAspectMode.FIT,
    val zoomScale: Float = 1.0f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val isLocked: Boolean = false,
    val isInPip: Boolean = false,
    val isBackgroundAudio: Boolean = false,
    val volumeBoostPercent: Int = 100,
    val abLoopStartMs: Long? = null,
    val abLoopEndMs: Long? = null,
    val sleepTimerRemainingMs: Long = 0L,
    val sleepEndOfVideo: Boolean = false,
    val showCodecStats: Boolean = false,
    val codecStats: CinemaCodecStats = CinemaCodecStats(),
    val audioTracks: List<CinemaTrackOption> = emptyList(),
    val subtitleTracks: List<CinemaTrackOption> = emptyList(),
    val activeSubtitleText: String = "",
    val externalSubtitleName: String? = null,
    val subtitleScale: Float = 1.0f,
    val subtitleDelayMs: Long = 0L,
    val subtitleBgOpacity: Float = 0.62f,
    val activeSheet: CinemaSheet = CinemaSheet.NONE,
    val gestureOverlay: CinemaGestureOverlay = CinemaGestureOverlay.None,
    val recentVideos: List<CinemaVideoItem> = emptyList(),
    val downloadedVideos: List<CinemaVideoItem> = emptyList(),
    val isResolvingStream: Boolean = false,
    val webTheaterUrl: String? = null,
    val webTheaterAutoExtract: Boolean = false,
    val isWebTheaterMode: Boolean = false,
    val lastFailedStreamUrl: String? = null,
    val errorMessage: String? = null,
    val toastMessage: String? = null
)

/**
 * Pure, unit-testable math & parsing helpers for Liquid Cinema Player.
 */
object CinemaMath {

    fun formatTimecode(ms: Long): String {
        val safeSec = (ms.coerceAtLeast(0L) / 1000L)
        val hrs = safeSec / 3600L
        val mins = (safeSec % 3600L) / 60L
        val secs = safeSec % 60L
        return if (hrs > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatSignedDelta(deltaMs: Long): String {
        val sec = (deltaMs / 1000.0).roundToInt()
        val sign = if (sec >= 0) "+" else "-"
        val absSec = kotlin.math.abs(sec)
        return if (absSec >= 60) {
            String.format(Locale.US, "%s%d:%02d", sign, absSec / 60, absSec % 60)
        } else {
            "$sign${absSec}s"
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
        }
    }

    /** Maps a vertical swipe delta (positive = swipe up) to clamped brightness [0.01f..1.0f]. */
    fun applyBrightnessDelta(current: Float, swipeUpFraction: Float): Float {
        return (current + swipeUpFraction).coerceIn(0.01f, 1.0f)
    }

    /** Maps a vertical swipe delta (positive = swipe up) to unified volume + boost percent [0..200]. */
    fun applyUnifiedVolumeDelta(currentPercent: Int, swipeUpFraction: Float): Int {
        val deltaPct = (swipeUpFraction * 160f).roundToInt()
        return (currentPercent + deltaPct).coerceIn(0, 200)
    }

    /** Converts unified volume percent (0..200) into system stream volume (0..maxVol) and LoudnessEnhancer gain in mB (0..1000). */
    fun splitUnifiedVolume(percent: Int, maxSystemVolume: Int): Pair<Int, Int> {
        val clamped = percent.coerceIn(0, 200)
        val safeMax = maxSystemVolume.coerceAtLeast(1)
        return if (clamped <= 100) {
            val sysVol = ((clamped / 100f) * safeMax).roundToInt().coerceIn(0, safeMax)
            sysVol to 0
        } else {
            val boostMb = ((clamped - 100) * 10).coerceIn(0, 1000)
            safeMax to boostMb
        }
    }

    /** Computes frame step interval in milliseconds from detected FPS (defaults to 33ms for ~30fps). */
    fun frameStepMs(frameRate: Float): Long {
        val fps = if (frameRate.isFinite() && frameRate in 10f..240f) frameRate else 30f
        return (1000.0 / fps.toDouble()).roundToLong().coerceIn(8L, 100L)
    }

    /** Checks whether playback should loop back to point A given current position and A-B pins. */
    fun shouldLoopBackToA(positionMs: Long, startMs: Long?, endMs: Long?): Boolean {
        if (startMs == null || endMs == null) return false
        if (endMs <= startMs + 300L) return false
        return positionMs >= endMs
    }

    /** Computes target width & height for video surface container under each aspect mode. */
    fun computeSurfaceBox(
        containerW: Float,
        containerH: Float,
        videoW: Int,
        videoH: Int,
        mode: CinemaAspectMode
    ): Pair<Float, Float> {
        if (containerW <= 0f || containerH <= 0f) return 0f to 0f
        if (mode == CinemaAspectMode.STRETCH) return containerW to containerH

        val targetRatio = when (mode) {
            CinemaAspectMode.RATIO_16_9 -> 16f / 9f
            CinemaAspectMode.RATIO_4_3 -> 4f / 3f
            else -> {
                if (videoW > 0 && videoH > 0) videoW.toFloat() / videoH.toFloat()
                else 16f / 9f
            }
        }
        val containerRatio = containerW / containerH
        return if (mode == CinemaAspectMode.FILL) {
            if (targetRatio > containerRatio) {
                (containerH * targetRatio) to containerH
            } else {
                containerW to (containerW / targetRatio)
            }
        } else {
            if (targetRatio > containerRatio) {
                containerW to (containerW / targetRatio)
            } else {
                (containerH * targetRatio) to containerH
            }
        }
    }

    /** Maps a subtitle filename/extension to Media3 subtitle MIME type. */
    fun detectSubtitleMimeType(filenameOrUri: String): String {
        val lower = filenameOrUri.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".vtt") -> "text/vtt"
            lower.endsWith(".ass") || lower.endsWith(".ssa") -> "text/x-ssa"
            lower.endsWith(".ttml") || lower.endsWith(".xml") -> "application/ttml+xml"
            else -> "application/x-subrip"
        }
    }

    private val SRT_VTT_TIME_REGEX = Regex(
        "(\\d{1,2}:)?(\\d{2}):(\\d{2})[,.](\\d{3})\\s*-->\\s*(\\d{1,2}:)?(\\d{2}):(\\d{2})[,.](\\d{3})"
    )
    private val HTML_TAG_REGEX = Regex("<[^>]+>|\\{\\\\[^}]+\\}")

    /** Lightweight SRT / WebVTT cue parser enabling millisecond-accurate subtitle delay offsets. */
    fun parseSrtOrVtt(rawText: String): List<TimedSubtitleCue> {
        val normalized = rawText.replace("\r\n", "\n").replace("\r", "\n")
        val blocks = normalized.split("\n\n")
        val cues = ArrayList<TimedSubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            var timeIdx = -1
            var match: MatchResult? = null
            for (i in lines.indices) {
                val m = SRT_VTT_TIME_REGEX.find(lines[i])
                if (m != null) {
                    timeIdx = i
                    match = m
                    break
                }
            }
            if (match == null || timeIdx < 0) continue
            val startMs = parseTimestampParts(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            val endMs = parseTimestampParts(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
            val body = lines.drop(timeIdx + 1)
                .joinToString("\n")
                .replace(HTML_TAG_REGEX, "")
                .trim()
            if (body.isNotEmpty() && endMs > startMs) {
                cues.add(TimedSubtitleCue(startMs, endMs, body))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestampParts(hOpt: String, mStr: String, sStr: String, msStr: String): Long {
        val h = hOpt.removeSuffix(":").toLongOrNull() ?: 0L
        val m = mStr.toLongOrNull() ?: 0L
        val s = sStr.toLongOrNull() ?: 0L
        val ms = msStr.toLongOrNull() ?: 0L
        return ((h * 3600L + m * 60L + s) * 1000L) + ms
    }

    /** Finds active subtitle text at [positionMs] shifted by [delayMs]. */
    fun findActiveCueText(cues: List<TimedSubtitleCue>, positionMs: Long, delayMs: Long): String {
        if (cues.isEmpty()) return ""
        val shifted = positionMs - delayMs
        val matched = cues.filter { shifted in it.startMs..it.endMs }
        return matched.joinToString("\n") { it.text }
    }
}
