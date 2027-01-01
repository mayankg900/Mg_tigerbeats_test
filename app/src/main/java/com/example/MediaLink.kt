package com.example

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Canonical public video ID for YouTube, multi-platform detection, Share-text URL extraction,
 * plain-text song-search support, and SSRF-safe HTTPS validation for direct media fetches.
 */
object MediaLink {
    enum class Platform(val displayName: String, val bucketKey: String) {
        YOUTUBE("YouTube", "youtube"),
        SPOTIFY("Spotify", "spotify"),
        APPLE_MUSIC("Apple Music", "apple_music"),
        SOUNDCLOUD("SoundCloud", "soundcloud"),
        BANDCAMP("Bandcamp", "bandcamp"),
        DEEZER("Deezer", "deezer"),
        TIDAL("Tidal", "tidal"),
        JIOSAAVN("JioSaavn", "jiosaavn"),
        SHAZAM("Shazam", "shazam"),
        SOCIAL_VIDEO("Social Video", "social_video"),
        DIRECT_MEDIA("Direct Media", "direct_media"),
        SEARCH_QUERY("Song Search", "search_query")
    }

    private val videoIdRegex = Regex("[A-Za-z0-9_-]{11}")
    private val ytHostRegex = Regex("(www\\.|m\\.|music\\.|gaming\\.)?youtube(-nocookie)?\\.com")
    private val ytPathRegex = Regex("/(shorts|embed|live|v)/([A-Za-z0-9_-]{11})(?:/.*)?$")
    private val private172Regex = Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")
    private val embeddedHttpUrlRegex = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val ipv4Regex = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")
    private val dangerousSchemeRegex = Regex("^(javascript|file|content|data|about|blob|ftp):", RegexOption.IGNORE_CASE)

    private val publicUpgradeHostSuffixes = listOf(
        "youtube.com",
        "youtu.be",
        "youtube-nocookie.com",
        "open.spotify.com",
        "spotify.link",
        "spotify.app.link",
        "music.apple.com",
        "itunes.apple.com",
        "soundcloud.com",
        "on.soundcloud.com",
        "snd.sc",
        "bandcamp.com",
        "deezer.com",
        "deezer.page.link",
        "tidal.com",
        "jiosaavn.com",
        "saavn.com",
        "shazam.com",
        "music.amazon.",
        "instagram.com",
        "tiktok.com",
        "x.com",
        "twitter.com",
        "fxtwitter.com",
        "vxtwitter.com",
        "facebook.com",
        "fb.watch",
        "fb.com",
        "vimeo.com",
        "dailymotion.com",
        "dai.ly",
        "reddit.com",
        "redd.it",
        "twitch.tv",
        "bilibili.com",
        "b23.tv"
    )

    private val socialHostSuffixes = listOf(
        "instagram.com",
        "tiktok.com",
        "x.com",
        "twitter.com",
        "fxtwitter.com",
        "vxtwitter.com",
        "facebook.com",
        "fb.watch",
        "fb.com",
        "vimeo.com",
        "dailymotion.com",
        "dai.ly",
        "reddit.com",
        "redd.it",
        "twitch.tv",
        "bilibili.com",
        "b23.tv"
    )

    fun canonical(input: String?): String? {
        val id = extractVideoId(input) ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /**
     * Extracts an embedded http/https URL from raw input or Android Share text
     * (e.g., `"Blinding Lights - The Weeknd https://open.spotify.com/track/..."`),
     * upgrading `http://` to `https://` for known public media hosts.
     */
    fun extractEmbeddedUrl(input: String?): String? {
        if (input == null || input.length > 2048) return null
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val rawCandidate = embeddedHttpUrlRegex.find(trimmed)?.value
            ?.trimEnd('.', ',', ')', ']', '"', '\'', '!', '?', '>', ';')
            ?: return null
        return upgradeKnownHttpToHttps(rawCandidate)
    }

    private fun upgradeKnownHttpToHttps(url: String): String {
        if (!url.startsWith("http://", ignoreCase = true)) return url
        return try {
            val uri = URI(url)
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return url
            if (isKnownPublicMediaHost(host)) {
                "https://" + url.substring(7)
            } else {
                url
            }
        } catch (_: Exception) {
            url
        }
    }

    private fun isKnownPublicMediaHost(host: String): Boolean {
        return publicUpgradeHostSuffixes.any { pattern ->
            if (pattern.endsWith(".")) {
                host.contains(pattern)
            } else {
                host == pattern || host.endsWith(".$pattern")
            }
        }
    }

    private fun hostMatchesSuffix(host: String, suffix: String): Boolean =
        host == suffix || host.endsWith(".$suffix")

    fun isAmazonMusicUrl(input: String?): Boolean {
        val url = canonicalOrDirectMedia(input) ?: return false
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT)?.trimEnd('.') }.getOrNull() ?: return false
        return host.startsWith("music.amazon.")
    }

    fun isPrivateOrBlockedHost(rawHost: String?): Boolean {
        val host = rawHost?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.') ?: return true
        val unbracketed = host.removePrefix("[").removeSuffix("]")
        return host.isEmpty() ||
            host == "localhost" ||
            unbracketed == "::1" ||
            unbracketed == "::" ||
            unbracketed.startsWith("fe80:") ||
            unbracketed.startsWith("fc") && unbracketed.contains(":") ||
            unbracketed.startsWith("fd") && unbracketed.contains(":") ||
            unbracketed.startsWith("::ffff:127.") ||
            unbracketed.startsWith("::ffff:10.") ||
            unbracketed.startsWith("::ffff:192.168.") ||
            unbracketed.startsWith("::ffff:169.254.") ||
            unbracketed.startsWith("127.") ||
            unbracketed.startsWith("10.") ||
            unbracketed.startsWith("192.168.") ||
            unbracketed.startsWith("169.254.") ||
            unbracketed.startsWith("0.") ||
            private172Regex.matches(unbracketed) ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
    }

    /**
     * Accepts canonical YouTube links OR safe public HTTPS multi-site / HLS (.m3u8) / DASH (.mpd)
     * / direct audio & video URLs (strictly rejecting private, loopback, and link-local hosts).
     */
    fun canonicalOrDirectMedia(input: String?): String? {
        canonical(input)?.let { return it }
        if (input == null || input.length > 2048) return null
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val candidate = extractEmbeddedUrl(trimmed) ?: trimmed
        return try {
            val uri = URI(candidate)
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null) {
                return null
            }
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
            if (isPrivateOrBlockedHost(host)) {
                return null
            }
            uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns true when [input] is a safe plain-text song name / artist query rather than a URL.
     */
    fun isPlainSearchQuery(input: String?): Boolean {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.length < 2 || trimmed.length > 200) return false
        if (embeddedHttpUrlRegex.containsMatchIn(trimmed)) return false
        if (trimmed.contains("://") || dangerousSchemeRegex.containsMatchIn(trimmed)) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "localhost" || ipv4Regex.matches(lower) || lower.startsWith("[::")) return false
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) return false
        // Must contain at least one letter or digit
        return trimmed.any { it.isLetterOrDigit() }
    }

    /**
     * Converter-facing normalizer: returns a canonical/SSRF-safe HTTPS URL if one is present
     * (including URLs embedded inside Android Share text), otherwise returns a clean plain-text
     * song query when [input] is a valid song-name search.
     */
    fun canonicalOrQuery(input: String?): String? {
        if (input == null || input.length > 2048) return null
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (videoIdRegex.matches(trimmed)) {
            // Single 11-char tokens without spaces could be a bare YouTube video ID
            return canonical(trimmed)
        }
        canonicalOrDirectMedia(trimmed)?.let { return it }
        // Reject explicit URLs that failed SSRF/scheme validation instead of turning them into search queries
        if (embeddedHttpUrlRegex.containsMatchIn(trimmed) ||
            trimmed.contains("://") ||
            dangerousSchemeRegex.containsMatchIn(trimmed)
        ) {
            return null
        }
        return if (isPlainSearchQuery(trimmed)) trimmed.replace(Regex("\\s+"), " ") else null
    }

    /**
     * Classifies a pasted link, Android Share text, direct media URL, or plain song-name query.
     */
    fun detectPlatform(input: String?): Platform {
        if (input.isNullOrBlank()) return Platform.DIRECT_MEDIA
        if (extractVideoId(input) != null) return Platform.YOUTUBE
        val safeUrl = canonicalOrDirectMedia(input)
        if (safeUrl == null) {
            return if (isPlainSearchQuery(input)) Platform.SEARCH_QUERY else Platform.DIRECT_MEDIA
        }
        val host = runCatching { URI(safeUrl).host?.lowercase(Locale.ROOT)?.trimEnd('.') }.getOrNull()
            ?: return Platform.DIRECT_MEDIA
        return when {
            host == "open.spotify.com" || host == "spotify.link" || host == "spotify.app.link" -> Platform.SPOTIFY
            hostMatchesSuffix(host, "music.apple.com") || hostMatchesSuffix(host, "itunes.apple.com") -> Platform.APPLE_MUSIC
            hostMatchesSuffix(host, "soundcloud.com") || hostMatchesSuffix(host, "snd.sc") -> Platform.SOUNDCLOUD
            hostMatchesSuffix(host, "bandcamp.com") -> Platform.BANDCAMP
            hostMatchesSuffix(host, "deezer.com") || hostMatchesSuffix(host, "deezer.page.link") -> Platform.DEEZER
            hostMatchesSuffix(host, "tidal.com") -> Platform.TIDAL
            hostMatchesSuffix(host, "jiosaavn.com") || hostMatchesSuffix(host, "saavn.com") -> Platform.JIOSAAVN
            hostMatchesSuffix(host, "shazam.com") -> Platform.SHAZAM
            socialHostSuffixes.any { hostMatchesSuffix(host, it) } -> Platform.SOCIAL_VIDEO
            else -> Platform.DIRECT_MEDIA
        }
    }

    fun isMetadataOnlyMusicPlatform(platform: Platform, input: String? = null): Boolean {
        return when (platform) {
            Platform.SPOTIFY,
            Platform.APPLE_MUSIC,
            Platform.DEEZER,
            Platform.TIDAL,
            Platform.JIOSAAVN,
            Platform.SHAZAM,
            Platform.SEARCH_QUERY -> true
            else -> isAmazonMusicUrl(input)
        }
    }

    fun extractVideoId(input: String?): String? {
        if (input == null || input.length > 2048) return null
        val trimmed = input.trim()
        if (videoIdRegex.matches(trimmed)) return trimmed
        val extractedUrl = extractEmbeddedUrl(trimmed) ?: trimmed
        val normalizedUrl = upgradeKnownHttpToHttps(extractedUrl)
        return try {
            val uri = URI(normalizedUrl)
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.rawUserInfo != null || uri.port != -1) {
                return null
            }
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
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
