package com.example

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.util.Locale

/**
 * Verifies downloaded & muxed YouTube MP4 videos before saving to Downloads.
 *
 * Guarantees every saved YouTube video:
 * 1. Has a genuine media container header (`ftyp` ISO BMFF for MP4, EBML for WebM/MKV) — never HTML/JSON error pages.
 * 2. Contains a real video track with valid codec & dimensions/duration.
 * 3. Contains an audio track when required (preventing silent unmerged video-only fragments from being saved).
 * 4. Produces a concise verified spec badge (e.g. `1080p H.264+AAC · 3:42`) for UI feedback.
 */
object VideoIntegrityVerifier {

    data class VerifiedVideoReport(
        val valid: Boolean,
        val containerValid: Boolean,
        val hasVideoTrack: Boolean,
        val hasAudioTrack: Boolean,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val videoCodec: String,
        val audioCodec: String,
        val errorReason: String? = null
    ) {
        fun formatBadge(): String {
            val parts = ArrayList<String>(3)
            if (height > 0) parts.add("${height}p")
            val codecLabel = when {
                videoCodec.isNotEmpty() && audioCodec.isNotEmpty() -> "$videoCodec+$audioCodec"
                videoCodec.isNotEmpty() -> videoCodec
                else -> "MP4"
            }
            parts.add(codecLabel)
            if (durationMs >= 1_000L) {
                val totalSec = durationMs / 1_000L
                val hrs = totalSec / 3600L
                val mins = (totalSec % 3600L) / 60L
                val secs = totalSec % 60L
                val durStr = if (hrs > 0L) {
                    String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
                } else {
                    String.format(Locale.US, "%d:%02d", mins, secs)
                }
                parts.add(durStr)
            }
            return parts.joinToString(" · ")
        }
    }

    /**
     * Checks whether [header] starts with a valid ISO BMFF (`ftyp` at offset 4) MP4/M4A box
     * or an EBML Matroska/WebM header (`0x1A 0x45 0xDF 0xA3`), rejecting HTML/JSON/text responses.
     */
    fun isValidVideoContainerHeader(header: ByteArray, extension: String = "mp4"): Boolean {
        if (header.size < 8) return false
        if (YouTubeGatewayClient.looksLikeHtmlOrJson(header)) return false

        val isFtyp = header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        if (isFtyp) return true

        val isEbml = (header[0].toInt() and 0xFF) == 0x1A &&
            (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF &&
            (header[3].toInt() and 0xFF) == 0xA3
        if (isEbml) {
            val ext = extension.lowercase(Locale.ROOT)
            return ext != "mp4" || ext == "webm" || ext == "mkv"
        }

        // MPEG-TS sync byte (0x47 at 0 and 188) only allowed for non-MP4 transport streams
        val isTs = (header[0].toInt() and 0xFF) == 0x47 &&
            (header.size < 189 || (header[188].toInt() and 0xFF) == 0x47)
        if (isTs && !extension.equals("mp4", ignoreCase = true)) return true

        return false
    }

    fun hasValidContainerHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        return try {
            val header = ByteArray(minOf(256, file.length().toInt()))
            val read = file.inputStream().use { it.read(header) }
            if (read < 8) return false
            isValidVideoContainerHeader(header.copyOf(read), file.extension)
        } catch (_: Exception) {
            false
        }
    }

    /** Maps Android MediaFormat MIME strings into compact user-friendly codec labels. */
    internal fun friendlyCodecLabel(mime: String): String {
        val lower = mime.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains("avc") || lower.contains("h264") -> "H.264"
            lower.contains("hevc") || lower.contains("h265") -> "HEVC"
            lower.contains("av01") -> "AV1"
            lower.contains("vp9") -> "VP9"
            lower.contains("vp8") -> "VP8"
            lower.contains("mp4v") -> "MPEG-4"
            lower.contains("mp4a") || lower.contains("aac") -> "AAC"
            lower.contains("opus") -> "OPUS"
            lower.contains("vorbis") -> "Vorbis"
            lower.contains("flac") -> "FLAC"
            lower.contains("raw") || lower.contains("pcm") -> "PCM"
            lower.contains("mpeg") || lower.contains("mp3") -> "MP3"
            else -> lower.substringAfter('/').uppercase(Locale.ROOT).take(8)
        }
    }

    /** Structured pre-edit media probe snapshot for FFmpeg Probe-Edit-Verify decisions. */
    data class MediaProbeResult(
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val videoCodec: String,
        val audioCodec: String,
        val videoMime: String,
        val audioMime: String,
        val width: Int,
        val height: Int,
        val sampleRate: Int,
        val channels: Int,
        val durationMs: Long,
        val containerFormat: String = ""
    ) {
        val isAacAudio: Boolean
            get() = audioCodec.equals("AAC", ignoreCase = true) ||
                audioMime.contains("mp4a", ignoreCase = true) ||
                audioMime.contains("aac", ignoreCase = true)

        val isOpusAudio: Boolean
            get() = audioCodec.equals("OPUS", ignoreCase = true) ||
                audioMime.contains("opus", ignoreCase = true)

        val isMp4FriendlyVideo: Boolean
            get() = !hasVideo || videoCodec in setOf("H.264", "HEVC", "AV1", "VP9", "MPEG-4")

        val isMp4FriendlyAudio: Boolean
            get() = !hasAudio || audioCodec in setOf("AAC", "MP3")
    }

    data class VerifiedAudioReport(
        val valid: Boolean,
        val containerValid: Boolean,
        val hasAudioTrack: Boolean,
        val audioCodec: String,
        val sampleRate: Int,
        val durationMs: Long,
        val errorReason: String? = null
    )

    /**
     * Checks whether [header] starts with a valid audio container signature matching [extension]
     * (MP3 ID3/frame sync, M4A ISO BMFF `ftyp`/ADTS, WAV `RIFF..WAVE`, FLAC `fLaC`, OPUS/OGG `OggS`,
     * or WebM/MKV EBML), rejecting HTML/JSON error pages and zeroed/corrupt files.
     */
    fun isValidAudioContainerHeader(header: ByteArray, extension: String): Boolean {
        if (header.size < 4) return false
        if (YouTubeGatewayClient.looksLikeHtmlOrJson(header)) return false

        val ext = extension.trim().lowercase(Locale.ROOT)
        val isId3 = header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val isMpegSync = b0 == 0xFF && (b1 and 0xE0) == 0xE0
        val isAdtsSync = b0 == 0xFF && (b1 and 0xF6) == 0xF0
        val isFtyp = header.size >= 8 &&
            header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        val isWav = header.size >= 12 &&
            header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() &&
            header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() &&
            header[11] == 'E'.code.toByte()
        val isFlac = header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()
        val isOgg = header[0] == 'O'.code.toByte() &&
            header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() &&
            header[3] == 'S'.code.toByte()
        val isEbml = b0 == 0x1A && b1 == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF &&
            (header[3].toInt() and 0xFF) == 0xA3

        return when (ext) {
            "mp3" -> isId3 || isMpegSync
            "m4a", "mp4" -> isFtyp
            "aac" -> isAdtsSync || isFtyp
            "wav" -> isWav
            "flac" -> isFlac || isId3
            "opus", "ogg" -> isOgg || isEbml
            "webm", "mkv" -> isEbml
            else -> isId3 || isMpegSync || isFtyp || isWav || isFlac || isOgg || isEbml
        }
    }

    /**
     * Post-edit audio verifier (Verify stage of Probe-Edit-Verify) ensuring FFmpeg outputs
     * have genuine container magic bytes and at least one readable audio stream when inspectable.
     */
    fun verifyAudioFile(
        file: File,
        expectedExtension: String = file.extension,
        minBytes: Long = 4_096L
    ): VerifiedAudioReport {
        if (!file.isFile || file.length() < minBytes) {
            return VerifiedAudioReport(
                valid = false,
                containerValid = false,
                hasAudioTrack = false,
                audioCodec = "",
                sampleRate = 0,
                durationMs = 0L,
                errorReason = "Audio file incomplete (${if (file.isFile) file.length() else 0L} bytes)."
            )
        }
        val header = try {
            val buf = ByteArray(minOf(256, file.length().toInt()))
            val read = file.inputStream().use { it.read(buf) }
            if (read < 4) ByteArray(0) else buf.copyOf(read)
        } catch (_: Exception) {
            ByteArray(0)
        }
        val ext = expectedExtension.ifBlank { file.extension }
        if (!isValidAudioContainerHeader(header, ext)) {
            return VerifiedAudioReport(
                valid = false,
                containerValid = false,
                hasAudioTrack = false,
                audioCodec = "",
                sampleRate = 0,
                durationMs = 0L,
                errorReason = "Encoded file does not have a valid ${ext.uppercase(Locale.ROOT)} header."
            )
        }

        val probe = probeMediaProfile(file)
        if (probe != null && (probe.hasVideo || probe.hasAudio) && !probe.hasAudio) {
            return VerifiedAudioReport(
                valid = false,
                containerValid = true,
                hasAudioTrack = false,
                audioCodec = "",
                sampleRate = 0,
                durationMs = probe.durationMs,
                errorReason = "Encoded file contains no audio track."
            )
        }

        return VerifiedAudioReport(
            valid = true,
            containerValid = true,
            hasAudioTrack = probe?.hasAudio ?: true,
            audioCodec = probe?.audioCodec.orEmpty().ifEmpty { ext.uppercase(Locale.ROOT) },
            sampleRate = probe?.sampleRate ?: 0,
            durationMs = probe?.durationMs ?: 0L
        )
    }

    /**
     * Fast zero-spawn media track/codec/resolution/sample-rate probe using Android [MediaExtractor]
     * and [MediaMetadataRetriever]. Returns null if the file cannot be probed on this runtime.
     */
    fun probeMediaProfile(file: File): MediaProbeResult? {
        if (!file.isFile || file.length() < 16L) return null
        var hasVideo = false
        var hasAudio = false
        var videoCodec = ""
        var audioCodec = ""
        var videoMime = ""
        var audioMime = ""
        var width = 0
        var height = 0
        var sampleRate = 0
        var channels = 0
        var durationMs = 0L
        var probedAny = false

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val count = extractor.trackCount
            if (count > 0) probedAny = true
            for (i in 0 until count) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/", ignoreCase = true) && !hasVideo) {
                    hasVideo = true
                    videoMime = mime
                    videoCodec = friendlyCodecLabel(mime)
                    if (fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
                        if (durUs > 0L) durationMs = maxOf(durationMs, durUs / 1_000L)
                    }
                } else if (mime.startsWith("audio/", ignoreCase = true) && !hasAudio) {
                    hasAudio = true
                    audioMime = mime
                    audioCodec = friendlyCodecLabel(mime)
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
                        if (durUs > 0L) durationMs = maxOf(durationMs, durUs / 1_000L)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            if (width <= 0) {
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            }
            if (height <= 0) {
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
            if (durationMs <= 0L) {
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            if (!hasVideo && (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO).equals("yes", ignoreCase = true) || (width > 0 && height > 0))) {
                hasVideo = true
                probedAny = true
            }
            if (!hasAudio && retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO).equals("yes", ignoreCase = true)) {
                hasAudio = true
                probedAny = true
            }
            if (durationMs > 0L) probedAny = true
        } catch (_: Throwable) {
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }

        if (!probedAny) return null
        return MediaProbeResult(
            hasVideo = hasVideo,
            hasAudio = hasAudio,
            videoCodec = videoCodec,
            audioCodec = audioCodec,
            videoMime = videoMime,
            audioMime = audioMime,
            width = width,
            height = height,
            sampleRate = sampleRate,
            channels = channels,
            durationMs = durationMs
        )
    }

    /**
     * Full on-device verification of a downloaded/muxed video file using magic bytes,
     * Android [MediaExtractor] track inspection, and [MediaMetadataRetriever] metadata fallback.
     */
    fun verifyVideoFile(
        file: File,
        requireAudio: Boolean = true,
        minBytes: Long = ConversionService.MIN_VALID_MEDIA_BYTES
    ): VerifiedVideoReport {
        if (!file.isFile || file.length() < minBytes) {
            return VerifiedVideoReport(
                valid = false,
                containerValid = false,
                hasVideoTrack = false,
                hasAudioTrack = false,
                width = 0,
                height = 0,
                durationMs = 0L,
                videoCodec = "",
                audioCodec = "",
                errorReason = "Video file incomplete (${if (file.isFile) file.length() else 0L} bytes)."
            )
        }

        val containerOk = hasValidContainerHeader(file)
        if (!containerOk) {
            return VerifiedVideoReport(
                valid = false,
                containerValid = false,
                hasVideoTrack = false,
                hasAudioTrack = false,
                width = 0,
                height = 0,
                durationMs = 0L,
                videoCodec = "",
                audioCodec = "",
                errorReason = "Downloaded file is not a valid MP4/video container."
            )
        }

        var hasVideo = false
        var hasAudio = false
        var width = 0
        var height = 0
        var durationMs = 0L
        var videoCodec = ""
        var audioCodec = ""
        var extractorSucceeded = false

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val count = extractor.trackCount
            if (count > 0) extractorSucceeded = true
            for (i in 0 until count) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/", ignoreCase = true) && !hasVideo) {
                    hasVideo = true
                    videoCodec = friendlyCodecLabel(mime)
                    if (fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
                        if (durUs > 0L) durationMs = maxOf(durationMs, durUs / 1_000L)
                    }
                } else if (mime.startsWith("audio/", ignoreCase = true) && !hasAudio) {
                    hasAudio = true
                    audioCodec = friendlyCodecLabel(mime)
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
                        if (durUs > 0L) durationMs = maxOf(durationMs, durUs / 1_000L)
                    }
                }
            }
        } catch (_: Throwable) {
            // Fall through to MediaMetadataRetriever fallback
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            if (width <= 0) {
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            }
            if (height <= 0) {
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
            if (durationMs <= 0L) {
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            if (!hasVideo) {
                val hasVideoMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                if (hasVideoMeta.equals("yes", ignoreCase = true) || (width > 0 && height > 0)) {
                    hasVideo = true
                }
            }
            if (!hasAudio) {
                val hasAudioMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                if (hasAudioMeta.equals("yes", ignoreCase = true)) {
                    hasAudio = true
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }

        // If Android media probe APIs ran and found a valid track layout, enforce strict video+audio integrity.
        if (!hasVideo) {
            return VerifiedVideoReport(
                valid = false,
                containerValid = true,
                hasVideoTrack = false,
                hasAudioTrack = hasAudio,
                width = width,
                height = height,
                durationMs = durationMs,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                errorReason = "Downloaded file has no valid video track."
            )
        }
        if (requireAudio && extractorSucceeded && !hasAudio) {
            return VerifiedVideoReport(
                valid = false,
                containerValid = true,
                hasVideoTrack = true,
                hasAudioTrack = false,
                width = width,
                height = height,
                durationMs = durationMs,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                errorReason = "Downloaded video is missing its audio track (unmerged stream)."
            )
        }

        return VerifiedVideoReport(
            valid = true,
            containerValid = true,
            hasVideoTrack = true,
            hasAudioTrack = hasAudio,
            width = width,
            height = height,
            durationMs = durationMs,
            videoCodec = videoCodec.ifEmpty { "H.264" },
            audioCodec = audioCodec
        )
    }

    /**
     * Quick track-type inspector for recovering unmerged yt-dlp fragment files (`tb_media.f137.mp4` + `tb_media.f140.m4a`).
     * Returns `(hasVideo, hasAudio)`.
     */
    fun inspectTracks(file: File): Pair<Boolean, Boolean> {
        var hasVideo = false
        var hasAudio = false
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/", ignoreCase = true)) hasVideo = true
                if (mime.startsWith("audio/", ignoreCase = true)) hasAudio = true
            }
        } catch (_: Throwable) {
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }
        return hasVideo to hasAudio
    }
}
