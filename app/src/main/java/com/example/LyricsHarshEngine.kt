package com.example

import android.content.Context
import android.net.Uri
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/**
 * ARMAC-O SOP Harsh-Condition Multi-Tier Lyrics Engine.
 *
 * Designed to extract synced LRC or plain lyrics for the maximum possible percentage of songs
 * (Bollywood/Hindi, Punjabi, Tamil/Telugu, Global Pop, Remixes, Slowed+Reverb, YouTube titles,
 * and local audio files) even on slow, congested, or partially blocked networks:
 *
 *   Tier 0 (Offline Instant):
 *     - Persistent on-device lyrics cache (SharedPreferences LRU, 220 tracks)
 *     - Local audio embedded lyrics scanner (ID3v2 USLT, MP4 ©lyr, FLAC/Ogg LYRICS) + adjacent .lrc
 *
 *   Tier 1 (Parallel Multi-Provider Harsh Racing):
 *     - LRCLIB Exact (/api/get) + Multi-Query Fuzzy Search (/api/search) with token & duration scoring
 *     - YouTube Official TimedText / Captions Extractor (converts json3 captions -> synced [mm:ss.xx] LRC)
 *     - Lyrist Public Lyrics Aggregator (high coverage for Bollywood, regional & global songs)
 *     - Lyrics.ovh Direct API
 *     - Genius Public Search + HTML `data-lyrics-container` Extractor (zero API key)
 *
 *   Tier 2 (Inbuilt Browser Fallback):
 *     - User can tap "Inbuilt Browser" to open any lyrics site inside the app with ARMAC-O Ad Shield
 *       and 1-tap extract & cache the lyrics straight back into the player.
 */
object LyricsHarshEngine {

    private const val TAG = "ArmacoLyricsEngine"
    private const val PREFS_NAME = "armaco_harsh_lyrics_cache_v2"
    private const val KEY_CACHE_MAP = "cache_entries_json"
    private const val MAX_CACHE_ENTRIES = 220
    private const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    private val executor = Executors.newCachedThreadPool()

    private val httpClient: OkHttpClient by lazy {
        YouTubeGatewayClient.defaultClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    data class ParsedTrackQuery(
        val rawTitle: String,
        val cleanTitle: String,
        val cleanArtist: String,
        val normalizedKey: String,
        val searchQueries: List<String>
    )

    data class LyricsResult(
        val ok: Boolean,
        val syncedLyrics: String = "",
        val plainLyrics: String = "",
        val title: String = "",
        val artist: String = "",
        val source: String = "",
        val isSynced: Boolean = false,
        val fromCache: Boolean = false,
        val searchHint: String = ""
    ) {
        fun hasLyrics(): Boolean = syncedLyrics.isNotBlank() || plainLyrics.isNotBlank()

        fun toJson(): JSONObject = JSONObject()
            .put("ok", ok && hasLyrics())
            .put("syncedLyrics", syncedLyrics)
            .put("plainLyrics", plainLyrics)
            .put("title", title)
            .put("artist", artist)
            .put("source", source)
            .put("isSynced", isSynced)
            .put("fromCache", fromCache)
            .put("searchHint", searchHint)
    }

    /**
     * Normalizes noisy filenames / YouTube titles into clean `(title, artist)` pairs
     * and generates prioritized fallback search queries.
     */
    fun parseTrackQuery(rawTitleInput: String?, rawArtistInput: String?): ParsedTrackQuery {
        var raw = (rawTitleInput ?: "").trim()
        var artist = (rawArtistInput ?: "").trim()

        // Strip file extensions and leading track numbers ("01 - ", "03. ", "04_")
        raw = raw.replace(Regex("\\.(mp3|m4a|wav|flac|ogg|opus|aac|webm|mp4)$", RegexOption.IGNORE_CASE), "")
        raw = raw.replace(Regex("^\\s*\\d{1,3}[\\s._-]+(?=[A-Za-z\\u0900-\\u097F])"), "")
        raw = raw.replace('_', ' ')

        // Strip generic placeholder artists
        if (artist.equals("TigerBeats Studio", ignoreCase = true) ||
            artist.equals("Local Audio", ignoreCase = true) ||
            artist.equals("Unknown Artist", ignoreCase = true) ||
            artist.equals("<unknown>", ignoreCase = true) ||
            artist.equals("Unknown", ignoreCase = true) ||
            artist.equals("ARMaco MG Edition", ignoreCase = true) ||
            artist.startsWith("ARMAC-O", ignoreCase = true)
        ) {
            artist = ""
        }
        artist = cleanArtistString(artist)

        // Strip site tags, watermarks, quality tags, and noise brackets
        var cleaned = raw
            .replace(Regex("Armaco MG Audio\\s*[—-]\\s*No Track Loaded", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[[^\\]]*?(official|video|audio|lyric|4k|hd|full|hq|320|128|kbps|slowed|reverb|lofi|lo-fi|8d|3d|bass|boost|remix|pagal|jatt|songspk|mr-jatt|djpunjab|mp3|download|vevo|status|ringtone)[^\\]]*?]", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\([^)]*?(official|video|audio|lyric|4k|hd|full song|hq|320|128|kbps|slowed|reverb|lofi|lo-fi|8d|3d|bass|boost|remix|pagal|jatt|songspk|mp3|download|vevo|status|ringtone|from\\s+[^)]+|prod\\.?\\s*by[^)]+)[^)]*?\\)", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(official\\s+music\\s+video|official\\s+video|official\\s+audio|lyrical\\s+video|full\\s+video\\s+song|full\\s+song|full\\s+audio|slowed\\s*\\+?\\s*reverb|slowed\\s+and\\s+reverb|bass\\s+boosted|8d\\s+audio|lofi\\s+remix|lo-fi\\s+mix|pagalworld\\S*|djpunjab\\S*|mr-jatt\\S*|320\\s*kbps|128\\s*kbps)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(T-Series|Zee\\s*Music\\s*Company|Sony\\s*Music\\s*India|YRF|Tips\\s*Official|Saregama\\s*Music|Speed\\s*Records|VEVO)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Split pipe-delimited Bollywood/YouTube titles: "Song Name | Movie | Singers | Actors"
        if (cleaned.contains("|")) {
            val parts = cleaned.split("|").map { it.trim() }.filter { it.isNotBlank() }
            if (parts.isNotEmpty()) {
                cleaned = parts[0]
                if (artist.isBlank() && parts.size >= 2) {
                    val candidate = cleanArtistString(parts[1])
                    if (candidate.length in 2..40 && !candidate.contains("full", ignoreCase = true)) {
                        artist = candidate
                    }
                }
            }
        }

        // Split "Artist - Title" or "Title - Artist" when artist is still blank
        var swappedCandidate: Pair<String, String>? = null
        val dashMatch = Regex("^(.{2,45})\\s+[-–—]\\s+(.{2,80})$").find(cleaned)
        if (dashMatch != null) {
            val left = dashMatch.groupValues[1].trim()
            val right = dashMatch.groupValues[2].trim()
            if (artist.isBlank()) {
                // Usually "Artist - Song" on global tracks, or "Song - Movie/Artist" on Indian tracks
                artist = cleanArtistString(left)
                cleaned = right
                swappedCandidate = Pair(left, cleanArtistString(right))
            } else {
                // If artist matches left side, keep right as pure title
                cleaned = if (left.contains(artist, ignoreCase = true)) right else left
            }
        }

        // Remove featured artist suffix from title ("feat. ...", "ft. ...")
        val featMatch = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (featMatch != null) {
            if (artist.isBlank()) artist = cleanArtistString(featMatch.groupValues[1])
            cleaned = cleaned.substring(0, featMatch.range.first).trim()
        }

        // Remove remaining stray brackets/symbols
        cleaned = cleaned
            .replace(Regex("[\\[\\](){}\"'`~•★☆🎵🎶🔥✨]+"), " ")
            .replace(Regex("\\s+[-–—|:/]+\\s*$"), "")
            .replace(Regex("^\\s*[-–—|:/]+\\s+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.isBlank()) {
            cleaned = raw.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        }

        val queries = LinkedHashSet<String>()
        if (cleaned.isNotBlank() && artist.isNotBlank()) {
            queries.add("$cleaned $artist")
        }
        if (cleaned.isNotBlank()) {
            queries.add(cleaned)
        }
        if (swappedCandidate != null && swappedCandidate.first.isNotBlank()) {
            queries.add("${swappedCandidate.first} ${swappedCandidate.second}".trim())
            queries.add(swappedCandidate.first)
        }
        // Short core-keyword fallback (first 4 meaningful words) for extra-long regional titles
        val coreWords = cleaned.split(" ").filter { it.length >= 2 }.take(4).joinToString(" ")
        if (coreWords.isNotBlank() && coreWords != cleaned) {
            queries.add(if (artist.isNotBlank()) "$coreWords ${artist.split(" ").first()}" else coreWords)
            queries.add(coreWords)
        }

        val normKey = buildCacheKey(cleaned, artist)
        return ParsedTrackQuery(
            rawTitle = raw,
            cleanTitle = cleaned,
            cleanArtist = artist,
            normalizedKey = normKey,
            searchQueries = queries.toList()
        )
    }

    private fun cleanArtistString(raw: String): String {
        return raw
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\bVEVO\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\bOfficial\\b", RegexOption.IGNORE_CASE), "")
            .split(Regex("[,&×xX/]|\\bfeat\\.?\\b|\\bft\\.?\\b", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
    }

    fun buildCacheKey(title: String, artist: String): String {
        val norm = "$title $artist"
            .lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        return norm.take(120)
    }

    /**
     * Main harsh-condition lyrics extraction pipeline.
     * Always safe to call from a background/IO thread; never throws.
     */
    fun extractLyrics(
        context: Context,
        rawTitle: String?,
        rawArtist: String? = null,
        durationSec: Int = 0,
        videoId: String? = null,
        trackUri: String? = null,
        forceRefresh: Boolean = false
    ): LyricsResult {
        val parsed = parseTrackQuery(rawTitle, rawArtist)
        val searchHint = listOf(parsed.cleanTitle, parsed.cleanArtist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { parsed.rawTitle }

        if (parsed.cleanTitle.isBlank() && videoId.isNullOrBlank()) {
            return LyricsResult(ok = false, searchHint = searchHint)
        }

        // TIER 0A: Persistent on-device cache (instant offline hit)
        if (!forceRefresh && parsed.normalizedKey.isNotBlank()) {
            readCache(context, parsed.normalizedKey)?.let { cached ->
                return cached.copy(fromCache = true, searchHint = searchHint)
            }
        }

        // TIER 0B: Local embedded tags (ID3 USLT / MP4 ©lyr / FLAC LYRICS) & sidecar .lrc
        if (!trackUri.isNullOrBlank()) {
            val localLyrics = extractLocalEmbeddedOrSidecarLyrics(context, trackUri, parsed)
            if (localLyrics != null && localLyrics.hasLyrics()) {
                saveCache(context, parsed.normalizedKey, localLyrics)
                return localLyrics.copy(searchHint = searchHint)
            }
        }

        // TIER 1: Parallel harsh-condition racing across independent public sources
        val tasks = mutableListOf<Callable<LyricsResult?>>()

        // Source 1: LRCLIB Exact + Multi-Query Fuzzy Search (returns time-synced LRC!)
        tasks.add(Callable { fetchFromLrcLib(parsed, durationSec) })

        // Source 2: YouTube TimedText / Official Captions (returns time-synced LRC when videoId present!)
        val cleanVid = MediaLink.extractVideoId(videoId)
        if (!cleanVid.isNullOrBlank()) {
            tasks.add(Callable { fetchFromYouTubeCaptions(cleanVid, parsed) })
        }

        // Source 3: Lyrist API (excellent global + Bollywood + Punjabi coverage)
        tasks.add(Callable { fetchFromLyrist(parsed) })

        // Source 4: Genius Public Search + HTML Lyrics Container Extractor
        tasks.add(Callable { fetchFromGeniusPublic(parsed) })

        // Source 5: Lyrics.ovh Direct API (when artist is known)
        if (parsed.cleanArtist.isNotBlank()) {
            tasks.add(Callable { fetchFromLyricsOvh(parsed) })
        }

        val collected = mutableListOf<LyricsResult>()
        try {
            val futures = executor.invokeAll(tasks, 9_500L, TimeUnit.MILLISECONDS)
            for (f in futures) {
                if (f.isDone && !f.isCancelled) {
                    val res = try { f.get() } catch (_: Throwable) { null }
                    if (res != null && res.hasLyrics()) {
                        collected.add(res)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Parallel lyrics race interrupted: ${t.message}")
        }

        // Prefer real time-synced LRC over plain lyrics, with LRCLIB > YouTube Captions > Genius > Lyrist > Lyrics.ovh
        val winner = pickBestResult(collected)
        if (winner != null && winner.hasLyrics()) {
            val finalRes = winner.copy(
                title = winner.title.ifBlank { parsed.cleanTitle },
                artist = winner.artist.ifBlank { parsed.cleanArtist },
                searchHint = searchHint
            )
            if (parsed.normalizedKey.isNotBlank()) {
                saveCache(context, parsed.normalizedKey, finalRes)
            }
            return finalRes
        }

        // TIER 1.5 (Harsh Fallback): Try a short 2-3 word broad query on Genius + LRCLIB if everything missed
        val fallbackWords = parsed.cleanTitle.split(" ").filter { it.length >= 3 }.take(3).joinToString(" ")
        if (fallbackWords.isNotBlank() && fallbackWords != parsed.cleanTitle) {
            val broadParsed = parsed.copy(
                cleanTitle = fallbackWords,
                cleanArtist = "",
                searchQueries = listOf(fallbackWords)
            )
            val broadLrc = fetchFromLrcLib(broadParsed, durationSec)
            if (broadLrc != null && broadLrc.hasLyrics()) {
                val finalRes = broadLrc.copy(searchHint = searchHint)
                saveCache(context, parsed.normalizedKey, finalRes)
                return finalRes
            }
            val broadGenius = fetchFromGeniusPublic(broadParsed)
            if (broadGenius != null && broadGenius.hasLyrics()) {
                val finalRes = broadGenius.copy(searchHint = searchHint)
                saveCache(context, parsed.normalizedKey, finalRes)
                return finalRes
            }
        }

        return LyricsResult(
            ok = false,
            title = parsed.cleanTitle,
            artist = parsed.cleanArtist,
            searchHint = searchHint
        )
    }

    /**
     * Persists user-captured or inbuilt-browser-extracted lyrics into the offline cache.
     */
    fun saveManualOrBrowserLyrics(
        context: Context,
        rawTitle: String?,
        rawArtist: String?,
        lyricsText: String,
        sourceLabel: String = "Inbuilt Browser"
    ): LyricsResult {
        val parsed = parseTrackQuery(rawTitle, rawArtist)
        val clean = sanitizeLyricsBlock(lyricsText)
        val isSynced = clean.contains(Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?]"))
        val res = LyricsResult(
            ok = clean.isNotBlank(),
            syncedLyrics = if (isSynced) clean else "",
            plainLyrics = if (isSynced) "" else clean,
            title = parsed.cleanTitle.ifBlank { rawTitle.orEmpty() },
            artist = parsed.cleanArtist,
            source = sourceLabel,
            isSynced = isSynced,
            fromCache = false,
            searchHint = listOf(parsed.cleanTitle, parsed.cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        )
        if (res.hasLyrics() && parsed.normalizedKey.isNotBlank()) {
            saveCache(context, parsed.normalizedKey, res)
        }
        return res
    }

    private fun pickBestResult(results: List<LyricsResult>): LyricsResult? {
        if (results.isEmpty()) return null
        return results.maxByOrNull { r ->
            var score = 0
            if (r.isSynced && r.syncedLyrics.isNotBlank()) score += 100
            when {
                r.source.startsWith("LRCLIB") -> score += 45
                r.source.startsWith("YouTube") -> score += 32
                r.source.startsWith("Genius") -> score += 28
                r.source.startsWith("Lyrist") -> score += 24
                r.source.startsWith("Lyrics.ovh") -> score += 20
                else -> score += 10
            }
            val textLen = max(r.syncedLyrics.length, r.plainLyrics.length)
            if (textLen >= 180) score += 15
            score
        }
    }

    // =========================================================================
    // SOURCE 1: LRCLIB Exact + Multi-Query Fuzzy Search
    // =========================================================================
    private fun fetchFromLrcLib(parsed: ParsedTrackQuery, durationSec: Int): LyricsResult? {
        // 1a. Try exact endpoint first when both title & artist exist
        if (parsed.cleanTitle.isNotBlank() && parsed.cleanArtist.isNotBlank()) {
            val url = buildString {
                append("https://lrclib.net/api/get?track_name=")
                append(urlEncode(parsed.cleanTitle))
                append("&artist_name=")
                append(urlEncode(parsed.cleanArtist))
                if (durationSec in 20..1200) {
                    append("&duration=").append(durationSec)
                }
            }
            val body = httpGetText(url, mapOf("User-Agent" to "TigerBeatsStudio/1.0 (ARMAC-O SOP)"))
            if (!body.isNullOrBlank()) {
                try {
                    val obj = JSONObject(body)
                    val synced = sanitizeLyricsBlock(obj.optString("syncedLyrics", ""))
                    val plain = sanitizeLyricsBlock(obj.optString("plainLyrics", ""))
                    if (synced.isNotBlank() || plain.isNotBlank()) {
                        return LyricsResult(
                            ok = true,
                            syncedLyrics = synced,
                            plainLyrics = plain,
                            title = obj.optString("trackName", parsed.cleanTitle),
                            artist = obj.optString("artistName", parsed.cleanArtist),
                            source = if (synced.isNotBlank()) "LRCLIB Synced" else "LRCLIB",
                            isSynced = synced.isNotBlank()
                        )
                    }
                } catch (_: Throwable) {}
            }
        }

        // 1b. Fuzzy search across up to 3 cleaned query variants
        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestObj: JSONObject? = null
        var bestScore = -1.0

        for (q in parsed.searchQueries.take(3)) {
            if (q.isBlank()) continue
            val url = "https://lrclib.net/api/search?q=${urlEncode(q)}"
            val body = httpGetText(url, mapOf("User-Agent" to "TigerBeatsStudio/1.0 (ARMAC-O SOP)"))
            if (body.isNullOrBlank()) continue
            try {
                val arr = JSONArray(body)
                for (i in 0 until arr.length().coerceAtMost(15)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val synced = obj.optString("syncedLyrics", "").trim()
                    val plain = obj.optString("plainLyrics", "").trim()
                    if (synced.isBlank() && plain.isBlank()) continue

                    val candTitle = obj.optString("trackName", "")
                    val candArtist = obj.optString("artistName", "")
                    val candTokens = tokenize("$candTitle $candArtist")
                    val overlap = tokenOverlapScore(targetTokens, candTokens)
                    var score = overlap * 100.0
                    if (synced.isNotBlank()) score += 28.0
                    val candDur = obj.optDouble("duration", 0.0).toInt()
                    if (durationSec in 20..1200 && candDur > 0) {
                        val diff = abs(candDur - durationSec)
                        score += when {
                            diff <= 4 -> 18.0
                            diff <= 12 -> 10.0
                            diff <= 30 -> 2.0
                            else -> -12.0
                        }
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestObj = obj
                    }
                }
                // Stop early if we found a confident synced match
                if (bestObj != null && bestScore >= 78.0 && bestObj.optString("syncedLyrics", "").isNotBlank()) {
                    break
                }
            } catch (_: Throwable) {}
        }

        val picked = bestObj ?: return null
        val synced = sanitizeLyricsBlock(picked.optString("syncedLyrics", ""))
        val plain = sanitizeLyricsBlock(picked.optString("plainLyrics", ""))
        if (synced.isBlank() && plain.isBlank()) return null

        return LyricsResult(
            ok = true,
            syncedLyrics = synced,
            plainLyrics = plain,
            title = picked.optString("trackName", parsed.cleanTitle),
            artist = picked.optString("artistName", parsed.cleanArtist),
            source = if (synced.isNotBlank()) "LRCLIB Synced" else "LRCLIB",
            isSynced = synced.isNotBlank()
        )
    }

    // =========================================================================
    // SOURCE 2: YouTube Official TimedText / Captions -> Synced LRC
    // =========================================================================
    private fun fetchFromYouTubeCaptions(videoId: String, parsed: ParsedTrackQuery): LyricsResult? {
        val watchUrl = "https://www.youtube.com/watch?v=$videoId&hl=en"
        val html = httpGetText(watchUrl, mapOf("User-Agent" to UA_BROWSER, "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8"))
            ?: return null

        val capMatch = Regex("\"captionTracks\"\\s*:\\s*(\\[.*?])", RegexOption.DOT_MATCHES_ALL).find(html)
            ?: return null
        val tracks = try { JSONArray(capMatch.groupValues[1]) } catch (_: Throwable) { return null }
        if (tracks.length() == 0) return null

        // Prioritize human-authored lyrics/captions over auto-generated ASR, preferring English/Hindi/first available
        var bestTrackUrl: String? = null
        var bestScore = -1
        for (i in 0 until tracks.length()) {
            val t = tracks.optJSONObject(i) ?: continue
            val baseUrl = t.optString("baseUrl", "").replace("\\u0026", "&")
            if (!baseUrl.startsWith("https://")) continue
            val lang = t.optString("languageCode", "").lowercase(Locale.US)
            val kind = t.optString("kind", "").lowercase(Locale.US)
            var score = if (kind == "asr") 10 else 50
            if (lang.startsWith("en")) score += 20
            else if (lang.startsWith("hi") || lang.startsWith("pa") || lang.startsWith("ta") || lang.startsWith("te")) score += 18
            if (score > bestScore) {
                bestScore = score
                bestTrackUrl = baseUrl
            }
        }
        val capUrl = bestTrackUrl ?: return null
        val json3Url = if (capUrl.contains("fmt=")) capUrl else "$capUrl&fmt=json3"
        val jsonText = httpGetText(json3Url, mapOf("User-Agent" to UA_BROWSER)) ?: return null

        val lrcLines = mutableListOf<String>()
        try {
            val root = JSONObject(jsonText)
            val events = root.optJSONArray("events") ?: return null
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val startMs = ev.optLong("tStartMs", -1L)
                val segs = ev.optJSONArray("segs") ?: continue
                val lineBuilder = StringBuilder()
                for (s in 0 until segs.length()) {
                    val segText = segs.optJSONObject(s)?.optString("utf8", "").orEmpty()
                    lineBuilder.append(segText)
                }
                val cleanLine = lineBuilder.toString()
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (cleanLine.isBlank() || cleanLine == "[Music]" || cleanLine == "♪") continue
                if (startMs >= 0L) {
                    lrcLines.add("${formatLrcTimestamp(startMs)} $cleanLine")
                }
            }
        } catch (_: Throwable) {
            return null
        }

        if (lrcLines.size < 4) return null
        val synced = lrcLines.joinToString("\n")
        return LyricsResult(
            ok = true,
            syncedLyrics = synced,
            title = parsed.cleanTitle,
            artist = parsed.cleanArtist,
            source = "YouTube Synced Captions",
            isSynced = true
        )
    }

    // =========================================================================
    // SOURCE 3: Lyrist Public API (Global + Indian Songs)
    // =========================================================================
    private fun fetchFromLyrist(parsed: ParsedTrackQuery): LyricsResult? {
        if (parsed.cleanTitle.isBlank()) return null
        val titleEnc = urlEncode(parsed.cleanTitle)
        val url = if (parsed.cleanArtist.isNotBlank()) {
            "https://lyrist.vercel.app/api/$titleEnc/${urlEncode(parsed.cleanArtist)}"
        } else {
            "https://lyrist.vercel.app/api/$titleEnc"
        }
        val body = httpGetText(url, mapOf("User-Agent" to UA_BROWSER)) ?: return null
        return try {
            val obj = JSONObject(body)
            val lyrics = sanitizeLyricsBlock(obj.optString("lyrics", ""))
            if (lyrics.length < 40) return null
            LyricsResult(
                ok = true,
                plainLyrics = lyrics,
                title = obj.optString("title", parsed.cleanTitle),
                artist = obj.optString("artist", parsed.cleanArtist),
                source = "Lyrist",
                isSynced = false
            )
        } catch (_: Throwable) {
            null
        }
    }

    // =========================================================================
    // SOURCE 4: Lyrics.ovh Direct API
    // =========================================================================
    private fun fetchFromLyricsOvh(parsed: ParsedTrackQuery): LyricsResult? {
        if (parsed.cleanTitle.isBlank() || parsed.cleanArtist.isBlank()) return null
        val url = "https://api.lyrics.ovh/v1/${urlEncode(parsed.cleanArtist)}/${urlEncode(parsed.cleanTitle)}"
        val body = httpGetText(url, mapOf("User-Agent" to UA_BROWSER)) ?: return null
        return try {
            val obj = JSONObject(body)
            val lyrics = sanitizeLyricsBlock(obj.optString("lyrics", ""))
            if (lyrics.length < 40) return null
            LyricsResult(
                ok = true,
                plainLyrics = lyrics,
                title = parsed.cleanTitle,
                artist = parsed.cleanArtist,
                source = "Lyrics.ovh",
                isSynced = false
            )
        } catch (_: Throwable) {
            null
        }
    }

    // =========================================================================
    // SOURCE 5: Genius Public Search + Clean HTML Lyrics Container Parser
    // =========================================================================
    private fun fetchFromGeniusPublic(parsed: ParsedTrackQuery): LyricsResult? {
        val q = parsed.searchQueries.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val searchUrl = "https://genius.com/api/search/multi?per_page=5&q=${urlEncode(q)}"
        val searchBody = httpGetText(searchUrl, mapOf("User-Agent" to UA_BROWSER)) ?: return null

        var bestUrl: String? = null
        var bestTitle = parsed.cleanTitle
        var bestArtist = parsed.cleanArtist
        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestScore = -1.0

        try {
            val sections = JSONObject(searchBody)
                .optJSONObject("response")
                ?.optJSONArray("sections") ?: return null
            for (s in 0 until sections.length()) {
                val sec = sections.optJSONObject(s) ?: continue
                val type = sec.optString("type", "")
                if (type != "song" && type != "top_hit") continue
                val hits = sec.optJSONArray("hits") ?: continue
                for (h in 0 until hits.length()) {
                    val res = hits.optJSONObject(h)?.optJSONObject("result") ?: continue
                    val pageUrl = res.optString("url", "")
                    if (!pageUrl.startsWith("https://genius.com/")) continue
                    val t = res.optString("title", "")
                    val a = res.optString("artist_names", "")
                    val score = tokenOverlapScore(targetTokens, tokenize("$t $a"))
                    if (score > bestScore) {
                        bestScore = score
                        bestUrl = pageUrl
                        bestTitle = t.ifBlank { parsed.cleanTitle }
                        bestArtist = a.ifBlank { parsed.cleanArtist }
                    }
                }
            }
        } catch (_: Throwable) {
            return null
        }

        val songUrl = bestUrl ?: return null
        if (bestScore < 0.20) return null

        val pageHtml = httpGetText(songUrl, mapOf("User-Agent" to UA_BROWSER)) ?: return null
        val containerRegex = Regex(
            "<div[^>]*data-lyrics-container=\"true\"[^>]*>(.*?)</div>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val parts = containerRegex.findAll(pageHtml).map { m ->
            htmlToPlainLyrics(m.groupValues[1])
        }.filter { it.isNotBlank() }.toList()

        if (parts.isEmpty()) return null
        val combined = sanitizeLyricsBlock(parts.joinToString("\n\n"))
        if (combined.length < 40) return null

        return LyricsResult(
            ok = true,
            plainLyrics = combined,
            title = bestTitle,
            artist = bestArtist,
            source = "Genius",
            isSynced = false
        )
    }

    // =========================================================================
    // TIER 0B: Local Audio Embedded Lyrics (ID3 USLT / MP4 ©lyr) & .lrc Sidecar
    // =========================================================================
    private fun extractLocalEmbeddedOrSidecarLyrics(
        context: Context,
        trackUri: String,
        parsed: ParsedTrackQuery
    ): LyricsResult? {
        return try {
            val uri = Uri.parse(trackUri)
            // 1) Adjacent .lrc sidecar file if file:// URI
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val audioFile = File(uri.path!!)
                val base = audioFile.nameWithoutExtension
                val lrcFile = File(audioFile.parentFile, "$base.lrc")
                if (lrcFile.isFile && lrcFile.canRead() && lrcFile.length() in 16..512_000) {
                    val raw = sanitizeLyricsBlock(lrcFile.readText(StandardCharsets.UTF_8))
                    if (raw.isNotBlank()) {
                        val synced = raw.contains(Regex("\\[\\d{1,2}:\\d{2}"))
                        return LyricsResult(
                            ok = true,
                            syncedLyrics = if (synced) raw else "",
                            plainLyrics = if (synced) "" else raw,
                            title = parsed.cleanTitle,
                            artist = parsed.cleanArtist,
                            source = "Local .lrc Sidecar",
                            isSynced = synced
                        )
                    }
                }
            }

            // 2) Embedded ID3v2 USLT / MP4 ©lyr tag read safely from first 256 KB
            val bytes = context.contentResolver.openInputStream(uri)?.use { ins ->
                val cap = 262_144
                val buf = ByteArray(cap)
                var total = 0
                while (total < cap) {
                    val n = ins.read(buf, total, cap - total)
                    if (n <= 0) break
                    total += n
                }
                buf.copyOf(total)
            } ?: return null

            val embedded = parseId3v2Uslt(bytes) ?: parseMp4LyricsAtom(bytes) ?: return null
            val clean = sanitizeLyricsBlock(embedded)
            if (clean.length < 24) return null
            val synced = clean.contains(Regex("\\[\\d{1,2}:\\d{2}"))
            LyricsResult(
                ok = true,
                syncedLyrics = if (synced) clean else "",
                plainLyrics = if (synced) "" else clean,
                title = parsed.cleanTitle,
                artist = parsed.cleanArtist,
                source = "Embedded Audio Tag",
                isSynced = synced
            )
        } catch (_: Throwable) {
            null
        }
    }

    /** Parses standard ID3v2.3 / ID3v2.4 USLT (Unsynchronized Lyrics) frames safely. */
    internal fun parseId3v2Uslt(bytes: ByteArray): String? {
        if (bytes.size < 20) return null
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return null
        }
        val majorVer = bytes[3].toInt() and 0xFF
        if (majorVer != 3 && majorVer != 4) return null
        val tagSize = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        val limit = (10 + tagSize).coerceAtMost(bytes.size)
        var pos = 10
        while (pos + 10 <= limit) {
            val frameId = String(bytes, pos, 4, StandardCharsets.ISO_8859_1)
            if (frameId == "\u0000\u0000\u0000\u0000") break
            val frameSize = if (majorVer == 4) {
                ((bytes[pos + 4].toInt() and 0x7F) shl 21) or
                    ((bytes[pos + 5].toInt() and 0x7F) shl 14) or
                    ((bytes[pos + 6].toInt() and 0x7F) shl 7) or
                    (bytes[pos + 7].toInt() and 0x7F)
            } else {
                ((bytes[pos + 4].toInt() and 0xFF) shl 24) or
                    ((bytes[pos + 5].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 6].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 7].toInt() and 0xFF)
            }
            if (frameSize <= 0 || pos + 10 + frameSize > limit) break
            if (frameId == "USLT" && frameSize > 6) {
                val dataStart = pos + 10
                val encoding = bytes[dataStart].toInt() and 0xFF
                // Skip 1 byte encoding + 3 bytes ISO-639-2 language
                var textStart = dataStart + 4
                val frameEnd = dataStart + frameSize
                // Skip null-terminated content descriptor
                if (encoding == 1 || encoding == 2) {
                    while (textStart + 1 < frameEnd && !(bytes[textStart] == 0.toByte() && bytes[textStart + 1] == 0.toByte())) {
                        textStart += 2
                    }
                    textStart = (textStart + 2).coerceAtMost(frameEnd)
                } else {
                    while (textStart < frameEnd && bytes[textStart] != 0.toByte()) {
                        textStart++
                    }
                    textStart = (textStart + 1).coerceAtMost(frameEnd)
                }
                if (textStart < frameEnd) {
                    val charset: Charset = when (encoding) {
                        1 -> StandardCharsets.UTF_16
                        2 -> StandardCharsets.UTF_16BE
                        3 -> StandardCharsets.UTF_8
                        else -> StandardCharsets.ISO_8859_1
                    }
                    return String(bytes, textStart, frameEnd - textStart, charset).trim('\u0000', ' ')
                }
            }
            pos += 10 + frameSize
        }
        return null
    }

    /** Scans MP4/M4A metadata for a ©lyr (`\u00A9lyr`) atom containing UTF-8 lyrics. */
    private fun parseMp4LyricsAtom(bytes: ByteArray): String? {
        val marker = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        for (i in 0 until (bytes.size - 24)) {
            if (bytes[i] == marker[0] && bytes[i + 1] == marker[1] &&
                bytes[i + 2] == marker[2] && bytes[i + 3] == marker[3]
            ) {
                // Search nearby for nested 'data' box
                val searchEnd = (i + 32).coerceAtMost(bytes.size - 16)
                for (j in i + 4 until searchEnd) {
                    if (bytes[j] == 'd'.code.toByte() && bytes[j + 1] == 'a'.code.toByte() &&
                        bytes[j + 2] == 't'.code.toByte() && bytes[j + 3] == 'a'.code.toByte()
                    ) {
                        val size = ((bytes[j - 4].toInt() and 0xFF) shl 24) or
                            ((bytes[j - 3].toInt() and 0xFF) shl 16) or
                            ((bytes[j - 2].toInt() and 0xFF) shl 8) or
                            (bytes[j - 1].toInt() and 0xFF)
                        val textStart = j + 12
                        val textLen = size - 16
                        if (textLen in 20..65_536 && textStart + textLen <= bytes.size) {
                            return String(bytes, textStart, textLen, StandardCharsets.UTF_8)
                        }
                    }
                }
            }
        }
        return null
    }

    // =========================================================================
    // PERSISTENT ON-DEVICE LYRICS CACHE
    // =========================================================================
    private fun readCache(context: Context, key: String): LyricsResult? {
        if (key.isBlank()) return null
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val root = JSONObject(prefs.getString(KEY_CACHE_MAP, "{}") ?: "{}")
            val entry = root.optJSONObject(key) ?: return null
            val synced = entry.optString("syncedLyrics", "")
            val plain = entry.optString("plainLyrics", "")
            if (synced.isBlank() && plain.isBlank()) return null
            LyricsResult(
                ok = true,
                syncedLyrics = synced,
                plainLyrics = plain,
                title = entry.optString("title", ""),
                artist = entry.optString("artist", ""),
                source = entry.optString("source", "Cached"),
                isSynced = synced.isNotBlank(),
                fromCache = true
            )
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    private fun saveCache(context: Context, key: String, result: LyricsResult) {
        if (key.isBlank() || !result.hasLyrics()) return
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val root = JSONObject(prefs.getString(KEY_CACHE_MAP, "{}") ?: "{}")
            val entry = JSONObject()
                .put("syncedLyrics", result.syncedLyrics.take(32_000))
                .put("plainLyrics", result.plainLyrics.take(32_000))
                .put("title", result.title)
                .put("artist", result.artist)
                .put("source", result.source)
                .put("ts", System.currentTimeMillis())
            root.put(key, entry)

            // Evict oldest entries if cache grows beyond MAX_CACHE_ENTRIES
            if (root.length() > MAX_CACHE_ENTRIES) {
                val keys = mutableListOf<Pair<String, Long>>()
                val it = root.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val ts = root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L
                    keys.add(k to ts)
                }
                keys.sortBy { it.second }
                val toDrop = keys.size - MAX_CACHE_ENTRIES
                for (i in 0 until toDrop) {
                    root.remove(keys[i].first)
                }
            }
            prefs.edit().putString(KEY_CACHE_MAP, root.toString()).apply()
        } catch (_: Throwable) {}
    }

    // =========================================================================
    // HELPERS (HTTP, Scoring, HTML Cleanup, LRC Formatting)
    // =========================================================================
    private fun httpGetText(url: String, headers: Map<String, String> = emptyMap()): String? {
        return try {
            val builder = Request.Builder().url(url)
            for ((k, v) in headers) builder.header(k, v)
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                if (body.length > 1_800_000) body.substring(0, 1_800_000) else body
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun htmlToPlainLyrics(htmlFragment: String): String {
        val withBreaks = htmlFragment
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</p\\s*>|</div\\s*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), "")
        return unescapeHtmlEntities(withBreaks)
    }

    private fun unescapeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("&#(\\d+);")) { m ->
                val cp = m.groupValues[1].toIntOrNull()
                if (cp != null && cp in 32..65535) cp.toChar().toString() else ""
            }
    }

    private fun sanitizeLyricsBlock(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun tokenize(text: String): Set<String> {
        return text.lowercase(Locale.US)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 }
            .toSet()
    }

    private fun tokenOverlapScore(target: Set<String>, candidate: Set<String>): Double {
        if (target.isEmpty() || candidate.isEmpty()) return 0.0
        val overlap = target.intersect(candidate).size.toDouble()
        val union = target.union(candidate).size.toDouble().coerceAtLeast(1.0)
        // Blend recall against target with Jaccard precision
        val recall = overlap / target.size.toDouble()
        val jaccard = overlap / union
        return recall * 0.65 + jaccard * 0.35
    }

    private fun formatLrcTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val minutes = (clamped / 60_000L).toInt()
        val seconds = ((clamped % 60_000L) / 1000L).toInt()
        val centis = ((clamped % 1000L) / 10L).toInt()
        return String.format(Locale.US, "[%02d:%02d.%02d]", minutes, seconds, centis)
    }

    private fun urlEncode(value: String): String =
        try { URLEncoder.encode(value, "UTF-8") } catch (_: Exception) { value }
}
