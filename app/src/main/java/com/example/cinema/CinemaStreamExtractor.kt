package com.example.cinema

import android.net.Uri
import com.example.UBlockLiteEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale

data class ExtractedStream(
    val streamUrl: String,
    val title: String? = null,
    val refererUrl: String? = null,
    val originUrl: String? = null,
    val userAgent: String = CinemaStreamExtractor.MOBILE_CHROME_UA,
    val mimeHint: String? = null,
    val sourceHost: String = ""
)

/**
 * Lightweight universal web video extractor for Liquid Cinema.
 *
 * Strictly extracts standard non-DRM playable media streams (HLS .m3u8, DASH .mpd, MP4, WebM,
 * `<video>`/`<source>`, and nested standard player iframes) with matching Referer/Origin headers.
 * Never bypasses DRM, paywalls, or Widevine encryption.
 */
object CinemaStreamExtractor {

    const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val DIRECT_EXT_REGEX = Regex(
        """\.(m3u8|mpd|mp4|webm|m4v|mov|mkv)(\?|#|$)""",
        RegexOption.IGNORE_CASE
    )
    private val QUOTED_MEDIA_REGEX = Regex(
        """["'](https?:\\?/\\?/[^"'\s<>\\]+?\.(?:m3u8|mpd|mp4|webm)(?:[^"'\s<>\\]*))["']""",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_MEDIA_REGEX = Regex(
        """(?:src|file|url|source)\s*[:=]\s*["']((?:/|\./)[^"'\s<>]+?\.(?:m3u8|mpd|mp4|webm)(?:[^"'\s<>]*))["']""",
        RegexOption.IGNORE_CASE
    )
    private val IFRAME_SRC_REGEX = Regex(
        """<iframe[^>]+src\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val TITLE_REGEX = Regex(
        """<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val AD_NOISE_REGEX = Regex(
        """(doubleclick|googlesyndication|adservice|popads|popcash|exoclick|juicyads|trafficjunky|propellerads|/ads/|vast\.xml|vpaid|pixel\.|analytics|tracker|preview_ad|trailer_ad)""",
        RegexOption.IGNORE_CASE
    )

    fun isDirectMediaUrl(url: String?, contentType: String? = null): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase(Locale.ROOT)
        if (AD_NOISE_REGEX.containsMatchIn(lower)) return false
        if (DIRECT_EXT_REGEX.containsMatchIn(lower)) return true
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        return ct.contains("application/vnd.apple.mpegurl") ||
            ct.contains("application/x-mpegurl") ||
            ct.contains("application/dash+xml") ||
            ct.startsWith("video/")
    }

    fun isLikelyAdOrTracker(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (AD_NOISE_REGEX.containsMatchIn(lower)) return true
        return UBlockLiteEngine.evaluateRiskySite(url).blocked
    }

    fun guessMimeType(url: String): String? {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains(".m3u8") -> "application/x-mpegURL"
            lower.contains(".mpd") -> "application/dash+xml"
            lower.contains(".webm") -> "video/webm"
            lower.contains(".mp4") || lower.contains(".m4v") -> "video/mp4"
            else -> null
        }
    }

    fun extractOrigin(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val scheme = uri.scheme ?: return null
        val host = uri.host ?: return null
        return if (uri.port > 0) "$scheme://$host:${uri.port}" else "$scheme://$host"
    }

    /**
     * Fetches the page HTML and scans up to 2 iframe hops for playable HLS/DASH/MP4 URLs.
     * Falls back to returning null so CinemaWebTheater's live JS/network sniffer can take over.
     */
    suspend fun extractFromPage(pageUrl: String, maxDepth: Int = 2): ExtractedStream? =
        withContext(Dispatchers.IO) {
            val clean = pageUrl.trim()
            if (!clean.startsWith("https://", true) && !clean.startsWith("http://", true)) {
                return@withContext null
            }
            if (isDirectMediaUrl(clean)) {
                return@withContext ExtractedStream(
                    streamUrl = clean,
                    refererUrl = extractOrigin(clean)?.let { "$it/" },
                    originUrl = extractOrigin(clean),
                    mimeHint = guessMimeType(clean),
                    sourceHost = runCatching { Uri.parse(clean).host.orEmpty() }.getOrDefault("")
                )
            }
            val visited = HashSet<String>()
            scanPageRecursive(clean, referer = extractOrigin(clean)?.let { "$it/" }, depth = maxDepth, visited = visited)
        }

    private fun scanPageRecursive(
        url: String,
        referer: String?,
        depth: Int,
        visited: MutableSet<String>
    ): ExtractedStream? {
        if (depth < 0 || !visited.add(url) || visited.size > 6) return null
        if (isLikelyAdOrTracker(url)) return null

        val response = try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9,hi;q=0.8")
                .apply {
                    if (!referer.isNullOrBlank()) header("Referer", referer)
                }
                .build()
            CinemaNetworkBooster.streamingClient.newCall(req).execute()
        } catch (_: Exception) {
            return null
        }

        response.use { resp ->
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type").orEmpty()
            if (isDirectMediaUrl(finalUrl, contentType)) {
                return ExtractedStream(
                    streamUrl = finalUrl,
                    refererUrl = referer,
                    originUrl = referer?.let { extractOrigin(it) },
                    mimeHint = guessMimeType(finalUrl),
                    sourceHost = runCatching { Uri.parse(finalUrl).host.orEmpty() }.getOrDefault("")
                )
            }
            if (!resp.isSuccessful) return null
            val bodyBytes = resp.body?.source()?.let { src ->
                src.request(650_000L)
                src.buffer.readUtf8(minOf(src.buffer.size, 650_000L))
            } ?: return null

            val title = TITLE_REGEX.find(bodyBytes)?.groupValues?.getOrNull(1)
                ?.replace(Regex("\\s+"), " ")
                ?.replace("&amp;", "&")
                ?.trim()
                ?.take(80)
                ?.takeIf { it.isNotBlank() }

            // 1. Check for direct absolute media URLs inside HTML / JS config objects
            val mediaCandidates = ArrayList<String>()
            QUOTED_MEDIA_REGEX.findAll(bodyBytes).forEach { match ->
                val raw = match.groupValues[1]
                    .replace("\\/", "/")
                    .replace("\\u002F", "/")
                    .replace("\\u002f", "/")
                    .replace("&amp;", "&")
                if (raw.startsWith("http", true) && !isLikelyAdOrTracker(raw)) {
                    mediaCandidates.add(raw)
                }
            }
            // 2. Check relative media URLs resolved against finalUrl
            RELATIVE_MEDIA_REGEX.findAll(bodyBytes).forEach { match ->
                val resolved = resolveRelative(finalUrl, match.groupValues[1].replace("&amp;", "&"))
                if (resolved != null && !isLikelyAdOrTracker(resolved)) {
                    mediaCandidates.add(resolved)
                }
            }

            // Rank HLS (.m3u8) first for adaptive zero-lag playback, then MP4, then DASH/WebM
            val best = mediaCandidates
                .distinct()
                .minByOrNull { scoreCandidate(it) }
            if (best != null) {
                return ExtractedStream(
                    streamUrl = best,
                    title = title,
                    refererUrl = finalUrl,
                    originUrl = extractOrigin(finalUrl),
                    mimeHint = guessMimeType(best),
                    sourceHost = runCatching { Uri.parse(finalUrl).host.orEmpty() }.getOrDefault("")
                )
            }

            // 3. Follow nested player iframes (e.g., streambeta wrapper -> embedded video host)
            if (depth > 0) {
                val iframes = IFRAME_SRC_REGEX.findAll(bodyBytes)
                    .mapNotNull { resolveRelative(finalUrl, it.groupValues[1].replace("&amp;", "&")) }
                    .filter { it.startsWith("https://", true) || it.startsWith("http://", true) }
                    .filterNot { isLikelyAdOrTracker(it) }
                    .distinct()
                    .take(3)
                    .toList()
                for (iframeUrl in iframes) {
                    val found = scanPageRecursive(iframeUrl, referer = finalUrl, depth = depth - 1, visited = visited)
                    if (found != null) {
                        return if (found.title.isNullOrBlank()) found.copy(title = title) else found
                    }
                }
            }
        }
        return null
    }

    private fun scoreCandidate(url: String): Int {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains(".m3u8") && lower.contains("master") -> 0
            lower.contains(".m3u8") -> 1
            lower.contains(".mp4") -> 2
            lower.contains(".mpd") -> 3
            else -> 4
        }
    }

    private fun resolveRelative(baseUrl: String, ref: String): String? {
        val clean = ref.trim()
        if (clean.isEmpty() || clean.startsWith("javascript:", true) || clean.startsWith("data:", true)) return null
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        if (clean.startsWith("//")) return "https:$clean"
        return try {
            java.net.URI(baseUrl).resolve(clean).toString()
        } catch (_: Exception) {
            null
        }
    }
}
