package com.example

import java.net.SocketTimeoutException
import java.util.Locale

/** Classify native diagnostics locally; only fixed messages reach the UI or preferences. */
enum class ConversionFailure(val message: String) {
    UNSUPPORTED_URL("Paste a valid HTTPS YouTube or direct media link."),
    UNSUPPORTED_OUTPUT("Choose MP3, M4A, OPUS, WAV, FLAC, or MP4 output."),
    RATE_LIMITED("YouTube is rate limiting requests. Wait before trying again."),
    CHALLENGE_REQUIRED("YouTube requires verification. Open YouTube or import your original file."),
    ACCESS_DENIED("YouTube refused access (403). Open YouTube or import your original file."),
    RESTRICTED("This video is unavailable or restricted. Open it on YouTube to check access."),
    FORMAT_UNAVAILABLE("The requested format is unavailable. Choose another quality."),
    STORAGE("Cannot write the output. Check free storage and permissions."),
    LOCAL_INPUT("Choose a readable local audio or video file."),
    FFMPEG("Could not convert or merge the media. Check the input format."),
    NETWORK("The network connection failed. Check connectivity and try again."),
    UNKNOWN("Conversion failed. Check the input and available storage.");

    // At most two retries, with jitter of 0-499 ms added to one and two seconds.
    fun retryDelay(retries: Int, jitter: Int): Int {
        if (this != NETWORK || retries < 0 || retries >= 2) return -1
        return (1000 shl retries) + jitter.coerceIn(0, 499)
    }

    fun diagnostic(): String = "$message [$name]"

    companion object {
        fun classify(error: Throwable): ConversionFailure {
            val m = error.message.orEmpty().lowercase(Locale.ROOT)
            return when {
                containsAny(
                    m,
                    "cannot link", "libavdevice", "libavcodec", "libavformat", "libavfilter",
                    "libc++_shared", "ffmpeg transcode", "ffmpeg probe", "ffmpeg", "postprocessing",
                    "exit=134", "could not convert"
                ) -> FFMPEG
                containsAny(m, "http error 429", "429 too many requests", "retry-after", "too many requests") -> RATE_LIMITED
                containsAny(m, "po token", "po_token", "proof of origin", "challenge", "not a bot", "ejs challenge") -> CHALLENGE_REQUIRED
                containsAny(m, "http error 403", "403 forbidden") -> ACCESS_DENIED
                containsAny(
                    m,
                    "private video", "sign in", "login required", "members-only",
                    "age-restricted", "age restricted", "not available in your country",
                    "geo restricted", "video unavailable", "video is unavailable"
                ) -> RESTRICTED
                containsAny(m, "unsupported youtube link", "unsupported media link", "unsupported url") -> UNSUPPORTED_URL
                containsAny(m, "choose mp3 or mp4", "choose a supported video resolution") -> UNSUPPORTED_OUTPUT
                containsAny(
                    m,
                    "no space", "enospc", "storage", "permission denied",
                    "output already exists", "save the file", "downloads file"
                ) -> STORAGE
                containsAny(m, "choose a local file", "read the selected file") -> LOCAL_INPUT
                containsAny(m, "requested format", "did not provide a compatible", "no video formats") -> FORMAT_UNAVAILABLE
                error is SocketTimeoutException || containsAny(
                    m,
                    "connection reset", "connection timed out", "read timed out",
                    "temporary failure in name resolution", "network is unreachable", "unable to resolve host"
                ) -> NETWORK
                else -> UNKNOWN
            }
        }

        private fun containsAny(text: String, vararg candidates: String): Boolean =
            candidates.any { text.contains(it) }

        /**
         * Formats the standard classified diagnostic plus a concise sanitized native detail when available
         * (e.g. exact yt-dlp or FFmpeg error reason) without leaking internal file system paths.
         */
        fun formatDetailedError(error: Throwable): String {
            val category = classify(error)
            val base = category.diagnostic()
            val raw = error.message
                .orEmpty()
                .replace(Regex("/data/[^\\s\"']+"), "<app>")
                .replace(Regex("/storage/[^\\s\"']+"), "<storage>")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (raw.isEmpty() || base.contains(raw, ignoreCase = true)) return base
            val maxLen = if (category == FFMPEG) 800 else 280
            val snippet = raw.take(maxLen)
            return "$base · $snippet"
        }
    }
}
