package com.example

import android.content.Context
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Zero-API-key multi-platform track metadata resolver & smart official-audio YouTube matcher.
 *
 * Supports Spotify (oEmbed + short-link SSRF-safe redirect resolution + og:* tags),
 * Apple Music (iTunes lookup API + og:* fallback), Deezer, Tidal, JioSaavn, Shazam,
 * Amazon Music, SoundCloud/Bandcamp metadata fallback, and plain song-name queries.
 */
object MultiPlatformMusicResolver {

    private const val TAG = "MultiPlatformResolver"
    private const val MAX_REDIRECT_HOPS = 6
    private const val MAX_HTML_BYTES = 1_200_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    private val metaTagRegex = Regex(
        """<meta\b[^>]*?(?:property|name)=["']([^"']+)["'][^>]*?content=["']([^"']*)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val metaTagReversedRegex = Regex(
        """<meta\b[^>]*?content=["']([^"']*)["'][^>]*?(?:property|name)=["']([^"']+)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val jsonLdRegex = Regex(
        """<script\b[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val isoDurationRegex = Regex("""^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$""", RegexOption.IGNORE_CASE)
    private val appleTrackQueryIdRegex = Regex("""[?&]i=(\d{5,})""")
    private val appleTrackPathIdRegex = Regex("""/(\d{6,})(?:[/?#]|$)""")
    private val nonWordRegex = Regex("""[^a-z0-9]+""")

    private val penalizedTerms = listOf(
        "live",
        "cover",
        "slowed",
        "reverb",
        "1 hour",
        "remix",
        "nightcore",
        "sped up",
        "karaoke",
        "instrumental",
        "reaction",
        "8d"
    )

    data class ResolvedTrackMeta(
        val platform: MediaLink.Platform,
        val title: String,
        val artist: String = "",
        val durationSec: Int = 0,
        val coverArtUrl: String? = null,
        val searchQuery: String
    )

    data class SearchCandidate(
        val videoId: String,
        val title: String,
        val uploader: String = "",
        val durationSec: Int = 0
    )

    fun resolveTrackMetadata(rawInput: String, proxyUrl: String? = null): ResolvedTrackMeta? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val platform = MediaLink.detectPlatform(trimmed)
        if (platform == MediaLink.Platform.SEARCH_QUERY) {
            return ResolvedTrackMeta(
                platform = platform,
                title = trimmed.take(140),
                artist = "",
                durationSec = 0,
                coverArtUrl = null,
                searchQuery = trimmed.take(140)
            )
        }
        val safeUrl = MediaLink.canonicalOrDirectMedia(trimmed) ?: return null
        val client = buildHttpClient(proxyUrl)
        return try {
            when (platform) {
                MediaLink.Platform.SPOTIFY -> resolveSpotify(safeUrl, client)
                MediaLink.Platform.APPLE_MUSIC -> resolveAppleMusic(safeUrl, client)
                MediaLink.Platform.DEEZER,
                MediaLink.Platform.TIDAL,
                MediaLink.Platform.JIOSAAVN,
                MediaLink.Platform.SHAZAM,
                MediaLink.Platform.SOUNDCLOUD,
                MediaLink.Platform.BANDCAMP -> resolveViaOpenGraphAndJsonLd(platform, safeUrl, client)
                else -> {
                    if (MediaLink.isAmazonMusicUrl(safeUrl)) {
                        resolveViaOpenGraphAndJsonLd(MediaLink.Platform.DIRECT_MEDIA, safeUrl, client)
                    } else {
                        null
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Metadata resolution failed for $platform ($safeUrl): ${e.message}")
            null
        }
    }

    private fun buildHttpClient(proxyUrl: String?): OkHttpClient {
        return YouTubeGatewayClient.buildClient(proxyUrl).newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** Follows HTTP redirects safely with SSRF validation on every hop. */
    private fun resolveSafeRedirects(startUrl: String, client: OkHttpClient): String {
        var current = MediaLink.canonicalOrDirectMedia(startUrl) ?: return startUrl
        for (hop in 0 until MAX_REDIRECT_HOPS) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")?.trim() ?: return current
                        val resolved = runCatching { URI(current).resolve(loc).toASCIIString() }.getOrNull() ?: return current
                        val safeNext = MediaLink.canonicalOrDirectMedia(resolved) ?: return current
                        current = safeNext
                    } else {
                        return current
                    }
                }
            } catch (_: Exception) {
                return current
            }
        }
        return current
    }

    private fun fetchTextSafe(url: String, client: OkHttpClient): Pair<String, String>? {
        var current = MediaLink.canonicalOrDirectMedia(url) ?: return null
        for (hop in 0 until MAX_REDIRECT_HOPS) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location")?.trim() ?: return null
                    val nextRaw = runCatching { URI(current).resolve(loc).toASCIIString() }.getOrNull() ?: return null
                    current = MediaLink.canonicalOrDirectMedia(nextRaw) ?: return null
                } else if (resp.isSuccessful) {
                    val body = resp.body ?: return null
                    val text = body.source().use { source ->
                        val ok = source.request(MAX_HTML_BYTES.toLong())
                        val len = if (ok) MAX_HTML_BYTES.toLong() else source.buffer.size.coerceAtMost(MAX_HTML_BYTES.toLong())
                        source.buffer.readUtf8(len)
                    }
                    return current to text
                } else {
                    return null
                }
            }
        }
        return null
    }

    private fun resolveSpotify(startUrl: String, client: OkHttpClient): ResolvedTrackMeta? {
        val canonicalUrl = if (startUrl.contains("spotify.link", true) || startUrl.contains("spotify.app.link", true)) {
            resolveSafeRedirects(startUrl, client)
        } else {
            startUrl
        }

        var oembedTitle = ""
        var oembedCover: String? = null
        try {
            val oembedUrl = "https://open.spotify.com/oembed?url=" + URLEncoder.encode(canonicalUrl, "UTF-8")
            fetchTextSafe(oembedUrl, client)?.let { (_, jsonStr) ->
                val obj = JSONObject(jsonStr)
                oembedTitle = obj.optString("title").trim()
                oembedCover = MediaLink.canonicalOrDirectMedia(obj.optString("thumbnail_url"))
            }
        } catch (_: Exception) {}

        val pageMeta = runCatching {
            fetchTextSafe(canonicalUrl, client)?.let { (_, html) ->
                parseHtmlMetadata(MediaLink.Platform.SPOTIFY, html)
            }
        }.getOrNull()

        val title = pageMeta?.title?.takeIf { it.isNotBlank() } ?: oembedTitle
        if (title.isBlank()) return null
        val artist = pageMeta?.artist.orEmpty()
        val durationSec = pageMeta?.durationSec ?: 0
        val cover = pageMeta?.coverArtUrl ?: oembedCover
        return ResolvedTrackMeta(
            platform = MediaLink.Platform.SPOTIFY,
            title = title,
            artist = artist,
            durationSec = durationSec,
            coverArtUrl = cover,
            searchQuery = buildSearchQuery(title, artist)
        )
    }

    internal fun extractAppleMusicTrackId(url: String): String? {
        appleTrackQueryIdRegex.find(url)?.groupValues?.get(1)?.let { return it }
        return appleTrackPathIdRegex.find(url)?.groupValues?.get(1)
    }

    private fun resolveAppleMusic(url: String, client: OkHttpClient): ResolvedTrackMeta? {
        val trackId = extractAppleMusicTrackId(url)
        if (trackId != null) {
            try {
                val lookupUrl = "https://itunes.apple.com/lookup?id=$trackId"
                fetchTextSafe(lookupUrl, client)?.let { (_, jsonStr) ->
                    val arr = JSONObject(jsonStr).optJSONArray("results")
                    if (arr != null && arr.length() > 0) {
                        val item = arr.getJSONObject(0)
                        val title = item.optString("trackName").ifBlank { item.optString("collectionName") }.trim()
                        val artist = item.optString("artistName").trim()
                        val durationSec = (item.optLong("trackTimeMillis", 0L) / 1000L).toInt().coerceAtLeast(0)
                        val rawArt = item.optString("artworkUrl100").trim()
                        val cover = if (rawArt.isNotEmpty()) {
                            MediaLink.canonicalOrDirectMedia(rawArt.replace("100x100bb", "600x600bb"))
                        } else null
                        if (title.isNotBlank()) {
                            return ResolvedTrackMeta(
                                platform = MediaLink.Platform.APPLE_MUSIC,
                                title = title,
                                artist = artist,
                                durationSec = durationSec,
                                coverArtUrl = cover,
                                searchQuery = buildSearchQuery(title, artist)
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return resolveViaOpenGraphAndJsonLd(MediaLink.Platform.APPLE_MUSIC, url, client)
    }

    private fun resolveViaOpenGraphAndJsonLd(
        platform: MediaLink.Platform,
        url: String,
        client: OkHttpClient
    ): ResolvedTrackMeta? {
        val (_, html) = fetchTextSafe(url, client) ?: return null
        return parseHtmlMetadata(platform, html)
    }

    internal fun parseHtmlMetadata(platform: MediaLink.Platform, html: String): ResolvedTrackMeta? {
        val metaMap = HashMap<String, String>()
        metaTagRegex.findAll(html).forEach { m ->
            val key = m.groupValues[1].lowercase(Locale.ROOT).trim()
            val value = decodeHtmlEntities(m.groupValues[2].trim())
            if (key.isNotEmpty() && value.isNotEmpty() && !metaMap.containsKey(key)) {
                metaMap[key] = value
            }
        }
        metaTagReversedRegex.findAll(html).forEach { m ->
            val value = decodeHtmlEntities(m.groupValues[1].trim())
            val key = m.groupValues[2].lowercase(Locale.ROOT).trim()
            if (key.isNotEmpty() && value.isNotEmpty() && !metaMap.containsKey(key)) {
                metaMap[key] = value
            }
        }

        var ldTitle = ""
        var ldArtist = ""
        var ldDurationSec = 0
        var ldImage: String? = null

        jsonLdRegex.findAll(html).forEach { m ->
            val rawJson = m.groupValues[1].trim()
            if (rawJson.isEmpty()) return@forEach
            runCatching {
                val parsed = parseJsonLdMusicRecording(rawJson)
                if (parsed != null) {
                    if (ldTitle.isBlank()) ldTitle = parsed.title
                    if (ldArtist.isBlank()) ldArtist = parsed.artist
                    if (ldDurationSec <= 0) ldDurationSec = parsed.durationSec
                    if (ldImage == null) ldImage = parsed.coverArtUrl
                }
            }
        }

        val rawOgTitle = metaMap["og:title"] ?: metaMap["twitter:title"].orEmpty()
        val ogDesc = metaMap["og:description"] ?: metaMap["description"].orEmpty()
        val ogImage = MediaLink.canonicalOrDirectMedia(metaMap["og:image"] ?: metaMap["twitter:image"])
        val ogDurationSec = metaMap["music:duration"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0

        val cleanedOgTitle = cleanPlatformSuffix(rawOgTitle)
        var title = ldTitle.ifBlank { cleanedOgTitle }
        var artist = ldArtist

        if (artist.isBlank() && ogDesc.isNotBlank()) {
            artist = extractArtistFromDescription(platform, ogDesc)
        }
        if (artist.isBlank() && cleanedOgTitle.contains(" - ")) {
            val parts = cleanedOgTitle.split(" - ", limit = 2)
            if (platform == MediaLink.Platform.SOUNDCLOUD || platform == MediaLink.Platform.SHAZAM) {
                artist = parts[0].trim()
                if (ldTitle.isBlank()) title = parts[1].trim()
            } else {
                if (ldTitle.isBlank()) title = parts[0].trim()
                artist = parts[1].trim()
            }
        }
        if (artist.isBlank() && cleanedOgTitle.contains(" by ", ignoreCase = true)) {
            val idx = cleanedOgTitle.lastIndexOf(" by ", ignoreCase = true)
            if (idx > 0) {
                if (ldTitle.isBlank()) title = cleanedOgTitle.substring(0, idx).trim()
                artist = cleanedOgTitle.substring(idx + 4).trim()
            }
        }

        title = title.trim()
        artist = artist.trim()
        if (title.isBlank()) return null
        val durationSec = if (ldDurationSec > 0) ldDurationSec else ogDurationSec
        val cover = ldImage ?: ogImage
        return ResolvedTrackMeta(
            platform = platform,
            title = title,
            artist = artist,
            durationSec = durationSec,
            coverArtUrl = cover,
            searchQuery = buildSearchQuery(title, artist)
        )
    }

    private data class JsonLdFields(
        val title: String,
        val artist: String,
        val durationSec: Int,
        val coverArtUrl: String?
    )

    private fun parseJsonLdMusicRecording(rawJson: String): JsonLdFields? {
        if (rawJson.startsWith("[")) {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                extractMusicRecording(obj)?.let { return it }
            }
            return null
        }
        val root = JSONObject(rawJson)
        extractMusicRecording(root)?.let { return it }
        val graph = root.optJSONArray("@graph")
        if (graph != null) {
            for (i in 0 until graph.length()) {
                val obj = graph.optJSONObject(i) ?: continue
                extractMusicRecording(obj)?.let { return it }
            }
        }
        return null
    }

    private fun extractMusicRecording(obj: JSONObject): JsonLdFields? {
        val type = obj.optString("@type")
        if (!type.contains("MusicRecording", ignoreCase = true)) return null
        val title = obj.optString("name").trim()
        if (title.isBlank()) return null
        val artist = when (val by = obj.opt("byArtist")) {
            is JSONObject -> by.optString("name").trim()
            is JSONArray -> by.optJSONObject(0)?.optString("name")?.trim().orEmpty()
            is String -> by.trim()
            else -> ""
        }
        val durSec = parseIsoDurationSec(obj.optString("duration"))
        val rawImg = when (val img = obj.opt("image")) {
            is String -> img
            is JSONArray -> img.optString(0)
            is JSONObject -> img.optString("url")
            else -> ""
        }
        val cover = MediaLink.canonicalOrDirectMedia(rawImg)
        return JsonLdFields(title, artist, durSec, cover)
    }

    internal fun parseIsoDurationSec(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val match = isoDurationRegex.matchEntire(raw.trim()) ?: return 0
        val h = match.groupValues[1].toIntOrNull() ?: 0
        val m = match.groupValues[2].toIntOrNull() ?: 0
        val s = match.groupValues[3].toIntOrNull() ?: 0
        return (h * 3600 + m * 60 + s).coerceAtLeast(0)
    }

    private fun cleanPlatformSuffix(raw: String): String {
        return raw
            .replace(Regex("\\s*[|•·]\\s*(Spotify|Apple Music|Deezer|TIDAL|JioSaavn|Shazam|SoundCloud|Bandcamp|Amazon Music).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*-\\s*song and lyrics by\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*-\\s*Song by\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^Listen to\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun extractArtistFromDescription(platform: MediaLink.Platform, desc: String): String {
        // Spotify: "Artist · Song · 2020" or "Artist · Album · Song · 2020"
        if (platform == MediaLink.Platform.SPOTIFY && desc.contains("·")) {
            return desc.substringBefore("·").trim()
        }
        // Apple Music / generic: "Song · 2020 · 3:20" or "Listen to X by Y on ..."
        Regex("""\bby\s+([^·|]+?)(?:\s+on\s+|\s*[·|]|$)""", RegexOption.IGNORE_CASE)
            .find(desc)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.length in 2..80 }
            ?.let { return it }
        // Deezer/JioSaavn: "Artist - Song"
        if (desc.contains(" - ")) {
            val part = desc.substringBefore(" - ").trim()
            if (part.length in 2..60 && !part.startsWith("Listen", ignoreCase = true)) {
                return part
            }
        }
        return ""
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#x27;", "'")
            .replace("&#x2F;", "/")
    }

    private fun buildSearchQuery(title: String, artist: String): String {
        return listOf(artist, title)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .ifBlank { title }
    }

    private fun tokenize(text: String): Set<String> {
        return text.lowercase(Locale.ROOT)
            .replace(nonWordRegex, " ")
            .split(' ')
            .filter { it.length >= 2 }
            .toSet()
    }

    /**
     * Scores a YouTube search candidate against [meta] to select the cleanest official studio audio.
     */
    fun scoreCandidate(candidate: SearchCandidate, meta: ResolvedTrackMeta): Int {
        if (MediaLink.extractVideoId(candidate.videoId) == null) return Int.MIN_VALUE
        val cTitle = candidate.title.lowercase(Locale.ROOT)
        val cUploader = candidate.uploader.lowercase(Locale.ROOT)
        val mTitle = meta.title.lowercase(Locale.ROOT)
        var score = 0

        if (cUploader.contains("topic")) score += 40
        if (cTitle.contains("official audio")) score += 35
        if (cUploader.contains("vevo") || cTitle.contains("vevo")) score += 25
        if (cTitle.contains("official music video") || cTitle.contains("official video")) score += 12
        if (cTitle.contains("lyric")) score += 6

        val titleTokens = tokenize(meta.title)
        val candidateTokens = tokenize("${candidate.title} ${candidate.uploader}")
        if (titleTokens.isNotEmpty()) {
            val hits = titleTokens.count { it in candidateTokens }
            score += (hits * 12).coerceAtMost(60)
            if (hits == titleTokens.size) score += 15
        }
        val artistTokens = tokenize(meta.artist)
        if (artistTokens.isNotEmpty()) {
            val hits = artistTokens.count { it in candidateTokens }
            score += (hits * 10).coerceAtMost(40)
            if (hits == artistTokens.size) score += 12
        }

        if (meta.durationSec > 0 && candidate.durationSec > 0) {
            val diff = abs(candidate.durationSec - meta.durationSec)
            when {
                diff <= 8 -> score += 28
                diff <= 15 -> score += 10
                diff > 60 -> score -= 25
            }
        }

        for (term in penalizedTerms) {
            if (cTitle.contains(term) && !mTitle.contains(term)) {
                score -= 35
            }
        }
        return score
    }

    /**
     * Resolves [meta] to the best official YouTube `videoId` using:
     * 1) NewPipeExtractor (`ServiceList.YouTube.getSearchExtractor`),
     * 2) `YouTubeGatewayClient.searchYouTubeJson`,
     * 3) `SealYtDlpEngine.searchYouTubeCandidates` (`ytsearch3:`).
     */
    fun matchToYouTubeVideoId(
        meta: ResolvedTrackMeta,
        proxyUrl: String? = null,
        context: Context? = null
    ): String? {
        val searchTerm = if (meta.artist.isNotBlank()) {
            "${meta.artist} ${meta.title} official audio"
        } else {
            meta.searchQuery
        }

        val candidates = ArrayList<SearchCandidate>()

        // 1. NewPipeExtractor pure-Kotlin search (fastest, zero Python)
        try {
            candidates.addAll(NewPipeExtractorEngine.searchYouTube(searchTerm, proxyUrl, maxResults = 8))
        } catch (e: Exception) {
            Log.w(TAG, "NewPipe search failed for '$searchTerm': ${e.message}")
        }

        // 2. YouTubeGatewayClient fallback (InnerTube / HTML / Piped / Invidious)
        if (candidates.isEmpty()) {
            try {
                val json = JSONObject(YouTubeGatewayClient.searchYouTubeJson(searchTerm))
                val items = json.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until minOf(items.length(), 8)) {
                        val item = items.optJSONObject(i) ?: continue
                        val vid = item.optString("id").ifBlank { item.optString("videoId") }.trim()
                        if (MediaLink.extractVideoId(vid) == null) continue
                        val title = item.optString("title").trim()
                        val uploader = item.optString("author").ifBlank { item.optString("uploader") }.trim()
                        val dur = item.optInt("duration", item.optInt("lengthSeconds", 0)).coerceAtLeast(0)
                        candidates.add(SearchCandidate(vid, title, uploader, dur))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gateway search failed for '$searchTerm': ${e.message}")
            }
        }

        // 3. Seal yt-dlp ytsearch3: fallback
        if (candidates.isEmpty() && context != null) {
            try {
                candidates.addAll(SealYtDlpEngine.searchYouTubeCandidates(context, searchTerm, proxyUrl))
            } catch (e: Exception) {
                Log.w(TAG, "yt-dlp search failed for '$searchTerm': ${e.message}")
            }
        }

        if (candidates.isEmpty()) return null
        val best = candidates.maxByOrNull { scoreCandidate(it, meta) }
        return best?.videoId?.takeIf { MediaLink.extractVideoId(it) != null }
    }
}
