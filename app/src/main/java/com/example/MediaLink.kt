package com.example

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Canonical public video ID for YouTube + safe HTTPS media link validation for multi-site extraction. */
object MediaLink {
    private val videoIdRegex = Regex("[A-Za-z0-9_-]{11}")
    private val ytHostRegex = Regex("(www\\.|m\\.|music\\.|gaming\\.)?youtube(-nocookie)?\\.com")
    private val ytPathRegex = Regex("/(shorts|embed|live|v)/([A-Za-z0-9_-]{11})(?:/.*)?$")
    private val private172Regex = Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")

    fun canonical(input: String?): String? {
        val id = extractVideoId(input) ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /**
     * Accepts canonical YouTube links OR safe public HTTPS multi-site / HLS (.m3u8) / DASH (.mpd)
     * / direct audio & video URLs (strictly rejecting private, loopback, and link-local hosts).
     */
    private val embeddedHttpsUrlRegex = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    fun canonicalOrDirectMedia(input: String?): String? {
        canonical(input)?.let { return it }
        if (input == null || input.length > 2048) return null
        val candidate = embeddedHttpsUrlRegex.find(input.trim())?.value
            ?.trimEnd('.', ',', ')', ']', '"', '\'', '!', '?', '>', ';')
            ?: input.trim()
        return try {
            val uri = URI(candidate)
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null) {
                return null
            }
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
            if (host.isEmpty() ||
                host == "localhost" ||
                host == "::1" ||
                host == "[::1]" ||
                host.startsWith("127.") ||
                host.startsWith("10.") ||
                host.startsWith("192.168.") ||
                host.startsWith("169.254.") ||
                host.startsWith("0.") ||
                private172Regex.matches(host) ||
                host.endsWith(".local") ||
                host.endsWith(".internal")
            ) {
                return null
            }
            uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }

    fun extractVideoId(input: String?): String? {
        if (input == null || input.length > 2048) return null
        val trimmed = input.trim()
        if (videoIdRegex.matches(trimmed)) return trimmed
        val extractedUrl = embeddedHttpsUrlRegex.find(trimmed)?.value
            ?.trimEnd('.', ',', ')', ']', '"', '\'', '!', '?', '>', ';')
            ?: trimmed
        val normalizedUrl = if (extractedUrl.startsWith("http://", ignoreCase = true) &&
            (extractedUrl.contains("youtube.com", ignoreCase = true) || extractedUrl.contains("youtu.be", ignoreCase = true))
        ) {
            "https://" + extractedUrl.substring(7)
        } else {
            extractedUrl
        }
        return try {
            val uri = URI(normalizedUrl)
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null || uri.port != -1) {
                return null
            }
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            val path = uri.rawPath ?: ""
            val query = uri.rawQuery
            // Reject pure playlist URLs that do not target a single video
            if (path.startsWith("/playlist")) return null
            val id = when {
                host == "youtu.be" -> path.removePrefix("/").substringBefore('/')
                ytHostRegex.matches(host) -> {
                    if ((path == "/watch" || path == "/watch/") && query != null) {
                        query.split("&")
                            .firstOrNull { it.startsWith("v=") }
                            ?.substring(2)
                            ?.let { URLDecoder.decode(it, "UTF-8") }
                    } else {
                        ytPathRegex.matchEntire(path)?.groupValues?.get(2)
                    }
                }
                else -> null
            }
            if (id != null && videoIdRegex.matches(id)) id else null
        } catch (_: Exception) {
            null
        }
    }
}
