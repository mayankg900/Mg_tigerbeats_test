package com.example

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Canonical public video ID for YouTube + safe HTTPS media link validation for multi-site extraction. */
object MediaLink {
    private val videoIdRegex = Regex("[A-Za-z0-9_-]{11}")
    private val ytHostRegex = Regex("(www\\.|m\\.|music\\.)?youtube\\.com")
    private val ytPathRegex = Regex("/(shorts|embed|live)/[A-Za-z0-9_-]{11}")
    private val private172Regex = Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")

    fun canonical(input: String?): String? {
        val id = extractVideoId(input) ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /**
     * Accepts canonical YouTube links OR safe public HTTPS multi-site / HLS (.m3u8) / DASH (.mpd)
     * / direct audio & video URLs (strictly rejecting private, loopback, and link-local hosts).
     */
    fun canonicalOrDirectMedia(input: String?): String? {
        canonical(input)?.let { return it }
        if (input == null || input.length > 2048) return null
        return try {
            val uri = URI(input.trim())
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
        return try {
            val uri = URI(trimmed)
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null || uri.port != -1) {
                return null
            }
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            val path = uri.rawPath ?: ""
            val query = uri.rawQuery
            if (query != null) {
                for (parameter in query.split("&")) {
                    val key = parameter.split("=", limit = 2)[0]
                    if ("list".equals(URLDecoder.decode(key, "UTF-8"), ignoreCase = true)) {
                        return null
                    }
                }
            }
            val id = when {
                host == "youtu.be" -> path.removePrefix("/")
                ytHostRegex.matches(host) -> {
                    if (path == "/watch" && query != null) {
                        query.split("&").firstOrNull { it.startsWith("v=") }?.substring(2)
                    } else if (ytPathRegex.matches(path)) {
                        path.substring(path.lastIndexOf('/') + 1)
                    } else {
                        null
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
