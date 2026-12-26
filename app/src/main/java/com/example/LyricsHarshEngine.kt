package com.example

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/**
 * ARMAC-O SOP Harsh-Condition Multi-Tier Lyrics Engine (v2).
 *
 * Extracts synced LRC or clean plain lyrics across global, Bollywood/Hindi, Punjabi, regional,
 * remix/slowed, YouTube, and local audio tracks with smart early-exit racing:
 *
 *   Tier 0 (Offline Instant):
 *     - Persistent on-device LRU cache (220 tracks, dual exact + title-only lookup)
 *     - Adjacent .lrc sidecar file
 *     - Local embedded audio tags: ID3v2 SYLT (synced!), ID3v2 USLT, MP4/M4A ©lyr (head + tail moov),
 *       and FLAC/Ogg Vorbis Comments (LYRICS= / UNSYNCEDLYRICS=)
 *
 *   Tier 1 (Early-Exit Parallel Multi-Provider Harsh Racing):
 *     - LRCLIB Exact + Swapped (Artist<->Title) + Multi-Query Fuzzy Search (synced LRC + plain)
 *     - NetEase Cloud Music Public Search + Synced LRC (/api/search/get/web + /api/song/lyric)
 *     - YouTube Captions Extractor (Watch page captionTracks + Innertube ANDROID player fallback -> synced LRC)
 *     - JioSaavn Public Search + Lyrics API (top coverage for Bollywood, Hindi, Punjabi, Tamil, Telugu)
 *     - Genius Public Search + Balanced-DIV HTML Extractor (strips contributor/header noise)
 *     - Lyrist Public Lyrics Aggregator
 *     - Lyrics.ovh Direct API
 *
 *   Tier 2 (Inbuilt Browser Fallback):
 *     - User can open the Inbuilt Lyrics Browser (ARMAC-O Ad Shield) for 1-tap DOM extraction + offline cache.
 */
object LyricsHarshEngine {

    private const val TAG = "ArmacoLyricsEngine"
    private const val PREFS_NAME = "armaco_harsh_lyrics_cache_v2"
    private const val KEY_CACHE_MAP = "cache_entries_json"
    private const val MAX_CACHE_ENTRIES = 220
    private const val UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"

    private val STANDALONE_VERSION_MODIFIER_RE = Regex(
        "\\b(?:super\\s+slowed|ultra\\s+slowed|extra\\s+slowed|slowed\\s*\\+?\\s*reverb|slowed\\s+and\\s+reverb|slowed\\s+reverb|" +
            "sped\\s+up|speed\\s+up|nightcore|daycore|bass\\s+boosted|bass\\s+boost|8d\\s+audio|16d\\s+audio|3d\\s+audio|" +
            "8d|16d|slowed|reverb|lofi\\s+remix|lo-fi\\s+mix|dj\\s+remix|lyrics\\s+video|lyric\\s+video|lyrical\\s+video|" +
            "official\\s+music\\s+video|official\\s+video|official\\s+audio|full\\s+video\\s+song|full\\s+song|full\\s+audio|" +
            "video\\s+song|audio\\s+song|pagalworld\\S*|djpunjab\\S*|mr-jatt\\S*|320\\s*kbps|128\\s*kbps|full\\s+hd|" +
            "lyrics|lyrical|visualizer|extended\\s+mix|tiktok\\s+version|whatsapp\\s+status|ringtone|1\\s*hour|30\\s*min|" +
            "4k|1080p|hq|hd)\\b",
        RegexOption.IGNORE_CASE
    )

    private val INSTRUMENTAL_HINT_RE = Regex(
        "\\b(?:phonk|drift\\s*phonk|brazilian\\s*phonk|montagem|funk|instrumental|type\\s*beat|beats?|bgm|ost|theme|" +
            "synthwave|cyberpunk|techno|trance|dubstep|dnb|drum\\s+and\\s+bass|edm|house\\s+music|ambient|" +
            "piano\\s+cover|flute|violin|guitar\\s+cover|slowed|reverb|aura|sigma|gigachad)\\b",
        RegexOption.IGNORE_CASE
    )

    private val executor = Executors.newCachedThreadPool()

    private val httpClient: OkHttpClient by lazy {
        YouTubeGatewayClient.defaultClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    data class ParsedTrackQuery(
        val rawTitle: String,
        val cleanTitle: String,
        val cleanArtist: String,
        val normalizedKey: String,
        val searchQueries: List<String>,
        val swappedTitle: String = "",
        val swappedArtist: String = ""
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
     * Normalizes noisy filenames / YouTube titles into clean `(title, artist)` pairs,
     * preserves swapped `(Song - Artist)` candidates, and builds prioritized search queries.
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
            artist.equals("YouTube", ignoreCase = true) ||
            artist.equals("YouTube Ad-Free", ignoreCase = true) ||
            artist.equals("TigerBeats Downloads", ignoreCase = true) ||
            artist.equals("MGarmac-o Edition", ignoreCase = true) ||
            artist.startsWith("MGarmac-o", ignoreCase = true) ||
            artist.contains("Connecting Smart Stream", ignoreCase = true) ||
            artist.contains("YouTube Mini", ignoreCase = true)
        ) {
            artist = ""
        }
        // Strip gateway suffix ("Arijit Singh · Ad-Free") if present
        if (artist.contains("·")) {
            artist = artist.substringBefore("·").trim()
        }
        artist = cleanArtistString(artist)

        // Strip site tags, watermarks, quality tags, and noise brackets
        var cleaned = raw
            .replace(Regex("(?:Armaco MG|MGarmac-o) Audio\\s*[—-]\\s*No Track Loaded", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[[^\\]]*?(official|video|audio|lyric|4k|1080p|hd|full|hq|320|128|kbps|slowed|reverb|lofi|lo-fi|8d|3d|bass|boost|remix|mashup|unplugged|acoustic|cover|pagal|jatt|songspk|mr-jatt|djpunjab|mp3|download|vevo|status|ringtone|from\\s+[^\\]]+)[^\\]]*?]", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\([^)]*?(official|video|audio|lyric|4k|1080p|hd|full song|hq|320|128|kbps|slowed|reverb|lofi|lo-fi|8d|3d|bass|boost|remix|mashup|unplugged|acoustic|cover|pagal|jatt|songspk|mp3|download|vevo|status|ringtone|from\\s+[^)]+|prod\\.?\\s*by[^)]+)[^)]*?\\)", RegexOption.IGNORE_CASE), " ")
            .replace(STANDALONE_VERSION_MODIFIER_RE, " ")
            .replace(Regex("\\b(T-Series|Zee\\s*Music\\s*Company|Sony\\s*Music\\s*India|YRF|Tips\\s*Official|Saregama\\s*Music|Speed\\s*Records|White\\s*Hill\\s*Music|Desi\\s*Melodies|Aditya\\s*Music|Think\\s*Music|Lahari\\s*Music|Coke\\s*Studio|VEVO)\\b", RegexOption.IGNORE_CASE), " ")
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

        // Split "Artist - Title" or "Title - Artist"
        var swappedCandidate: Pair<String, String>? = null
        val dashMatch = Regex("^(.{2,48})\\s+[-–—:]\\s+(.{2,85})$").find(cleaned)
        if (dashMatch != null) {
            val left = dashMatch.groupValues[1].trim()
            val right = dashMatch.groupValues[2].trim()
            if (artist.isBlank()) {
                artist = cleanArtistString(left)
                cleaned = right
                swappedCandidate = Pair(left, cleanArtistString(right))
            } else {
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
            .replace(Regex("[\\[\\](){}\"'`~•★☆🎵🎶🔥✨🎧🎤]+"), " ")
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
            searchQueries = queries.toList(),
            swappedTitle = swappedCandidate?.first.orEmpty(),
            swappedArtist = swappedCandidate?.second.orEmpty()
        )
    }

    /** Returns just the clean main song name (e.g. "aura phonk slowed" -> "aura phonk"). */
    fun extractMainSongName(rawTitleInput: String?, rawArtistInput: String? = null): String {
        val parsed = parseTrackQuery(rawTitleInput, rawArtistInput)
        return parsed.cleanTitle.ifBlank { parsed.rawTitle.trim() }
    }

    private fun isLikelyInstrumentalOrPhonk(rawTitle: String?, cleanTitle: String, artist: String): Boolean {
        val combined = "$rawTitle $cleanTitle $artist"
        return INSTRUMENTAL_HINT_RE.containsMatchIn(combined)
    }

    /** Generates synced rhythmic cues for phonk, electronic, and instrumental tracks with no sung lyrics. */
    fun buildInstrumentalBeatLrc(title: String, durationSec: Int): String {
        val safeSec = durationSec.coerceIn(48, 360)
        val cues = listOf(
            "♪ Tune...",
            "Tunee...",
            "Beat...",
            "Bass...",
            "Tune... Tunee...",
            "Drop...",
            "Flow... ♪",
            "Beat... Beat...",
            "Vibe...",
            "Tunee... ~",
            "Sub... Bass...",
            "♪ Tune..."
        )
        val stepSec = if (safeSec <= 90) 4 else 5
        val sb = StringBuilder()
        var t = 0
        var idx = 0
        while (t < safeSec) {
            sb.append(formatLrcTimestamp(t * 1000L))
                .append(' ')
                .append(cues[idx % cues.size])
                .append('\n')
            t += stepSec
            idx++
        }
        return sb.toString().trim()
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
     * Main harsh-condition lyrics extraction pipeline with smart early-exit racing.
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
        val mainName = parsed.cleanTitle.ifBlank { parsed.rawTitle }
        val searchHint = if (mainName.isNotBlank()) {
            if (mainName.contains("lyrics", ignoreCase = true)) mainName else "$mainName lyrics full"
        } else {
            ""
        }

        if (parsed.cleanTitle.isBlank() && videoId.isNullOrBlank()) {
            return LyricsResult(ok = false, searchHint = searchHint)
        }

        val titleOnlyKey = buildCacheKey(parsed.cleanTitle, "")

        // TIER 0A: Persistent on-device cache (instant offline hit — exact key or title-only key)
        if (!forceRefresh) {
            val cached = readCache(context, parsed.normalizedKey)
                ?: if (titleOnlyKey != parsed.normalizedKey) readCache(context, titleOnlyKey) else null
            if (cached != null) {
                return cached.copy(fromCache = true, searchHint = searchHint)
            }
        }

        // TIER 0B: Local embedded tags (ID3 SYLT/USLT, MP4 ©lyr head+tail, FLAC/Ogg Vorbis LYRICS) & sidecar .lrc
        if (!trackUri.isNullOrBlank()) {
            val localLyrics = extractLocalEmbeddedOrSidecarLyrics(context, trackUri, parsed)
            if (localLyrics != null && localLyrics.hasLyrics()) {
                saveCacheForParsed(context, parsed, localLyrics)
                return localLyrics.copy(searchHint = searchHint)
            }
        }

        // TIER 1: Smart Early-Exit Parallel Harsh Race across 7 independent public sources
        val tasks = mutableListOf<Callable<LyricsResult?>>()

        // Source 1: LRCLIB Exact + Swapped Exact + Multi-Query Fuzzy Search (synced LRC + plain)
        tasks.add(Callable { fetchFromLrcLib(parsed, durationSec) })

        // Source 2: NetEase Cloud Music Public Search + Synced LRC
        tasks.add(Callable { fetchFromNetEase(parsed, durationSec) })

        // Source 3: YouTube Official TimedText / Captions (Watch HTML + Innertube ANDROID fallback -> synced LRC)
        val cleanVid = MediaLink.extractVideoId(videoId)
        if (!cleanVid.isNullOrBlank()) {
            tasks.add(Callable { fetchFromYouTubeCaptions(cleanVid, parsed) })
        }

        // Source 4: JioSaavn Public Search + Lyrics API (Bollywood, Hindi, Punjabi, Regional & Indian Pop)
        tasks.add(Callable { fetchFromJioSaavn(parsed) })

        // Source 5: Genius Public Search + Balanced-DIV HTML Extractor
        tasks.add(Callable { fetchFromGeniusPublic(parsed) })

        // Source 6: Lyrist Public API
        tasks.add(Callable { fetchFromLyrist(parsed) })

        // Source 7: Lyrics.ovh Direct API
        if (parsed.cleanArtist.isNotBlank() || parsed.swappedArtist.isNotBlank()) {
            tasks.add(Callable { fetchFromLyricsOvh(parsed) })
        }

        val collected = mutableListOf<LyricsResult>()
        val completionService = ExecutorCompletionService<LyricsResult?>(executor)
        val futures = ArrayList<Future<LyricsResult?>>(tasks.size)
        for (task in tasks) {
            futures.add(completionService.submit(task))
        }

        val startMs = System.currentTimeMillis()
        val hardDeadlineMs = startMs + 7_800L
        var graceDeadlineMs = hardDeadlineMs
        var receivedCount = 0

        try {
            while (receivedCount < futures.size) {
                val now = System.currentTimeMillis()
                val remaining = (minOf(hardDeadlineMs, graceDeadlineMs) - now).coerceAtLeast(0L)
                if (remaining <= 0L) break
                val finished = completionService.poll(remaining, TimeUnit.MILLISECONDS) ?: break
                receivedCount++
                val res = try { finished.get() } catch (_: Throwable) { null }
                if (res != null && res.hasLyrics()) {
                    collected.add(res)
                    val score = scoreResult(res)
                    val nowAfter = System.currentTimeMillis()
                    if (res.isSynced && score >= 145) {
                        // Top-tier synced LRC arrived: give 350ms grace for an even higher-ranked synced source, then return fast!
                        graceDeadlineMs = minOf(graceDeadlineMs, nowAfter + 350L)
                    } else if (res.isSynced) {
                        graceDeadlineMs = minOf(graceDeadlineMs, nowAfter + 900L)
                    } else {
                        // Plain lyrics arrived: allow up to 2.2s extra for a synced LRC source to finish
                        graceDeadlineMs = minOf(graceDeadlineMs, nowAfter + 2_200L)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Parallel lyrics race interrupted: ${t.message}")
        } finally {
            for (f in futures) {
                if (!f.isDone) f.cancel(true)
            }
        }

        val winner = pickBestResult(collected)
        if (winner != null && winner.hasLyrics()) {
            val finalRes = winner.copy(
                title = winner.title.ifBlank { parsed.cleanTitle },
                artist = winner.artist.ifBlank { parsed.cleanArtist },
                searchHint = searchHint
            )
            saveCacheForParsed(context, parsed, finalRes)
            return finalRes
        }

        // TIER 1.5 (Harsh Broad Fallback): short 2-3 word query on LRCLIB + JioSaavn + Genius if all exact/fuzzy missed
        val fallbackWords = parsed.cleanTitle.split(" ").filter { it.length >= 3 }.take(3).joinToString(" ")
        if (fallbackWords.isNotBlank() && fallbackWords != parsed.cleanTitle) {
            val broadParsed = parsed.copy(
                cleanTitle = fallbackWords,
                cleanArtist = "",
                searchQueries = listOf(fallbackWords)
            )
            val broadWinner = fetchFromLrcLib(broadParsed, durationSec)
                ?: fetchFromJioSaavn(broadParsed)
                ?: fetchFromGeniusPublic(broadParsed)
            if (broadWinner != null && broadWinner.hasLyrics()) {
                val finalRes = broadWinner.copy(searchHint = searchHint)
                saveCacheForParsed(context, parsed, finalRes)
                return finalRes
            }
        }

        // Phonk / electronic / instrumental tracks get synced rhythmic cues instead of empty errors
        val beatLrc = buildInstrumentalBeatLrc(mainName, durationSec)
        val isInstrumental = isLikelyInstrumentalOrPhonk(rawTitle, parsed.cleanTitle, parsed.cleanArtist)
        return LyricsResult(
            ok = true,
            syncedLyrics = beatLrc,
            plainLyrics = "",
            title = parsed.cleanTitle.ifBlank { mainName },
            artist = parsed.cleanArtist,
            source = if (isInstrumental) "Beat Sync · Instrumental" else "Beat Sync",
            isSynced = true,
            fromCache = false,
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
        if (res.hasLyrics()) {
            saveCacheForParsed(context, parsed, res)
        }
        return res
    }

    private fun scoreResult(r: LyricsResult): Int {
        var score = 0
        if (r.isSynced && r.syncedLyrics.isNotBlank()) score += 100
        score += when {
            r.source.startsWith("LRCLIB") -> 48
            r.source.startsWith("NetEase") -> 42
            r.source.startsWith("YouTube") -> 35
            r.source.startsWith("JioSaavn") -> 34
            r.source.startsWith("Genius") -> 30
            r.source.startsWith("Lyrist") -> 24
            r.source.startsWith("Lyrics.ovh") -> 20
            else -> 12
        }
        val textLen = max(r.syncedLyrics.length, r.plainLyrics.length)
        if (textLen >= 180) score += 15
        if (textLen >= 450) score += 8
        return score
    }

    private fun pickBestResult(results: List<LyricsResult>): LyricsResult? {
        if (results.isEmpty()) return null
        return results.maxByOrNull { scoreResult(it) }
    }

    // =========================================================================
    // SOURCE 1: LRCLIB Exact + Swapped Exact + Multi-Query Fuzzy Search
    // =========================================================================
    private fun queryLrcLibExact(trackName: String, artistName: String, durationSec: Int): LyricsResult? {
        if (trackName.isBlank() || artistName.isBlank()) return null
        val url = buildString {
            append("https://lrclib.net/api/get?track_name=")
            append(urlEncode(trackName))
            append("&artist_name=")
            append(urlEncode(artistName))
            if (durationSec in 20..1200) {
                append("&duration=").append(durationSec)
            }
        }
        val body = httpGetText(url, mapOf("User-Agent" to "TigerBeatsStudio/2.0 (MGarmac-o SOP)")) ?: return null
        return try {
            val obj = JSONObject(body)
            val synced = sanitizeLyricsBlock(obj.optString("syncedLyrics", ""))
            val plain = sanitizeLyricsBlock(obj.optString("plainLyrics", ""))
            if (synced.isBlank() && plain.isBlank()) return null
            LyricsResult(
                ok = true,
                syncedLyrics = synced,
                plainLyrics = plain,
                title = obj.optString("trackName", trackName),
                artist = obj.optString("artistName", artistName),
                source = if (synced.isNotBlank()) "LRCLIB Synced" else "LRCLIB",
                isSynced = synced.isNotBlank()
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchFromLrcLib(parsed: ParsedTrackQuery, durationSec: Int): LyricsResult? {
        // 1a. Exact endpoint for (cleanTitle, cleanArtist) and swapped (Song - Singer) format
        queryLrcLibExact(parsed.cleanTitle, parsed.cleanArtist, durationSec)?.let { return it }
        if (parsed.swappedTitle.isNotBlank() && parsed.swappedArtist.isNotBlank()) {
            queryLrcLibExact(parsed.swappedTitle, parsed.swappedArtist, durationSec)?.let { return it }
        }

        // 1b. Fuzzy search across up to 4 cleaned query variants
        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestObj: JSONObject? = null
        var bestScore = -1.0

        for (q in parsed.searchQueries.take(4)) {
            if (q.isBlank()) continue
            val url = "https://lrclib.net/api/search?q=${urlEncode(q)}"
            val body = httpGetText(url, mapOf("User-Agent" to "TigerBeatsStudio/2.0 (MGarmac-o SOP)"))
            if (body.isNullOrBlank()) continue
            try {
                val arr = JSONArray(body)
                for (i in 0 until arr.length().coerceAtMost(18)) {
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
    // SOURCE 2: NetEase Cloud Music Public Search + Synced LRC
    // =========================================================================
    private fun fetchFromNetEase(parsed: ParsedTrackQuery, durationSec: Int): LyricsResult? {
        val q = parsed.searchQueries.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val headers = mapOf(
            "User-Agent" to UA_BROWSER,
            "Referer" to "https://music.163.com/"
        )
        val searchUrl = "https://music.163.com/api/search/get/web?s=${urlEncode(q)}&type=1&offset=0&limit=6"
        val searchBody = httpGetText(searchUrl, headers) ?: return null

        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestId = -1L
        var bestTitle = parsed.cleanTitle
        var bestArtist = parsed.cleanArtist
        var bestScore = -1.0

        try {
            val songs = JSONObject(searchBody)
                .optJSONObject("result")
                ?.optJSONArray("songs") ?: return null
            for (i in 0 until songs.length().coerceAtMost(6)) {
                val song = songs.optJSONObject(i) ?: continue
                val id = song.optLong("id", -1L)
                if (id <= 0L) continue
                val name = song.optString("name", "")
                val artistsArr = song.optJSONArray("artists")
                val artistName = if (artistsArr != null && artistsArr.length() > 0) {
                    artistsArr.optJSONObject(0)?.optString("name", "").orEmpty()
                } else {
                    ""
                }
                var score = tokenOverlapScore(targetTokens, tokenize("$name $artistName")) * 100.0
                val candDurSec = (song.optLong("duration", 0L) / 1000L).toInt()
                if (durationSec in 20..1200 && candDurSec > 0) {
                    val diff = abs(candDurSec - durationSec)
                    if (diff <= 6) score += 16.0
                    else if (diff <= 15) score += 8.0
                    else if (diff > 40) score -= 12.0
                }
                if (score > bestScore) {
                    bestScore = score
                    bestId = id
                    bestTitle = name.ifBlank { parsed.cleanTitle }
                    bestArtist = artistName.ifBlank { parsed.cleanArtist }
                }
            }
        } catch (_: Throwable) {
            return null
        }

        if (bestId <= 0L || bestScore < 28.0) return null

        val lrcUrl = "https://music.163.com/api/song/lyric?id=$bestId&lv=1&tv=-1"
        val lrcBody = httpGetText(lrcUrl, headers) ?: return null
        return try {
            val rawLrc = JSONObject(lrcBody).optJSONObject("lrc")?.optString("lyric", "").orEmpty()
            val cleaned = sanitizeLyricsBlock(rawLrc)
            if (cleaned.length < 40) return null
            val hasTimestamps = cleaned.contains(Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?]"))
            LyricsResult(
                ok = true,
                syncedLyrics = if (hasTimestamps) cleaned else "",
                plainLyrics = if (hasTimestamps) "" else cleaned,
                title = bestTitle,
                artist = bestArtist,
                source = if (hasTimestamps) "NetEase Synced" else "NetEase",
                isSynced = hasTimestamps
            )
        } catch (_: Throwable) {
            null
        }
    }

    // =========================================================================
    // SOURCE 3: YouTube Official TimedText / Subtitles Engine (SRT/VTT/LRC/TXT)
    // (Watch HTML + Innertube ANDROID / IOS / WEB + json3 & XML srv3 fallback)
    // =========================================================================
    data class CaptionTrackInfo(
        val languageCode: String,
        val languageName: String,
        val baseUrl: String,
        val isAutoGenerated: Boolean
    )

    data class SubtitleCue(
        val startMs: Long,
        val endMs: Long,
        val text: String
    )

    fun extractYouTubeVideoId(input: String?): String? {
        val raw = input?.trim().orEmpty()
        if (raw.isBlank()) return null
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(raw)) return raw
        val patterns = listOf(
            Regex("[?&]v=([A-Za-z0-9_-]{11})"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("/shorts/([A-Za-z0-9_-]{11})"),
            Regex("/embed/([A-Za-z0-9_-]{11})"),
            Regex("/live/([A-Za-z0-9_-]{11})")
        )
        for (p in patterns) {
            val m = p.find(raw)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    private fun fetchYouTubeCaptionTracksAndTitle(videoId: String): Pair<List<CaptionTrackInfo>, String> {
        var tracksJson: JSONArray? = null
        var videoTitle = ""

        // 3a. Watch HTML captionTracks + title
        val watchUrl = "https://www.youtube.com/watch?v=$videoId&hl=en"
        val html = httpGetText(
            watchUrl,
            mapOf("User-Agent" to UA_BROWSER, "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8")
        )
        if (!html.isNullOrBlank()) {
            val titleMatch = Regex("<meta\\s+property=\"og:title\"\\s+content=\"([^\"]+)\"").find(html)
                ?: Regex("<title>([^<]+)</title>").find(html)
            if (titleMatch != null) {
                videoTitle = unescapeHtmlEntities(titleMatch.groupValues[1])
                    .replace(Regex("\\s*-\\s*YouTube\\s*$", RegexOption.IGNORE_CASE), "")
                    .trim()
            }
            val capMatch = Regex("\"captionTracks\"\\s*:\\s*(\\[.*?])", RegexOption.DOT_MATCHES_ALL).find(html)
            if (capMatch != null) {
                tracksJson = try { JSONArray(capMatch.groupValues[1]) } catch (_: Throwable) { null }
            }
        }

        // 3b. Innertube multi-client fallback (ANDROID -> IOS -> WEB)
        if (tracksJson == null || tracksJson.length() == 0) {
            val (innertubeTracks, innertubeTitle) = fetchYouTubeCaptionTracksViaInnertube(videoId)
            tracksJson = innertubeTracks
            if (videoTitle.isBlank()) videoTitle = innertubeTitle
        }
        if (tracksJson == null || tracksJson.length() == 0) return emptyList<CaptionTrackInfo>() to videoTitle

        val parsedTracks = mutableListOf<CaptionTrackInfo>()
        val seenKeys = mutableSetOf<String>()
        for (i in 0 until tracksJson.length()) {
            val t = tracksJson.optJSONObject(i) ?: continue
            val baseUrl = t.optString("baseUrl", "").replace("\\u0026", "&").replace("&amp;", "&")
            if (!baseUrl.startsWith("https://")) continue
            val lang = t.optString("languageCode", "und").trim().ifBlank { "und" }
            val kind = t.optString("kind", "").lowercase(Locale.US)
            val isAsr = kind == "asr"
            val nameObj = t.optJSONObject("name")
            val name = nameObj?.optString("simpleText", "").orEmpty().ifBlank {
                val runs = nameObj?.optJSONArray("runs")
                buildString {
                    if (runs != null) {
                        for (r in 0 until runs.length()) {
                            append(runs.optJSONObject(r)?.optString("text", "").orEmpty())
                        }
                    }
                }
            }.ifBlank { lang.uppercase(Locale.US) }
            val key = "${lang.lowercase(Locale.US)}|${if (isAsr) "asr" else "manual"}"
            if (seenKeys.add(key)) {
                parsedTracks.add(
                    CaptionTrackInfo(
                        languageCode = lang,
                        languageName = name.trim(),
                        baseUrl = baseUrl,
                        isAutoGenerated = isAsr
                    )
                )
            }
        }

        val sorted = parsedTracks.sortedByDescending { captionTrackPriority(it, "") }
        return sorted to videoTitle
    }

    private fun captionTrackPriority(track: CaptionTrackInfo, preferredLang: String): Int {
        val lang = track.languageCode.lowercase(Locale.US)
        val pref = preferredLang.trim().lowercase(Locale.US)
        var score = if (track.isAutoGenerated) 10 else 60
        if (pref.isNotBlank() && pref != "auto") {
            if (lang == pref) score += 200
            else if (lang.startsWith("$pref-") || lang.startsWith(pref.substringBefore('-'))) score += 120
        } else {
            if (lang == "en" || lang.startsWith("en-")) score += 35
            else if (lang.startsWith("hi") || lang.startsWith("pa") || lang.startsWith("ta") || lang.startsWith("te") || lang.startsWith("ur")) score += 28
            else if (lang.startsWith("es") || lang.startsWith("fr") || lang.startsWith("ja") || lang.startsWith("ko")) score += 15
        }
        return score
    }

    private fun fetchSubtitleCues(baseUrl: String): List<SubtitleCue> {
        val stripped = baseUrl.replace(Regex("([?&])fmt=[^&]*"), "$1").replace("?&", "?").trimEnd('?', '&')
        val sep = if (stripped.contains('?')) "&" else "?"

        // 1) Try json3 (highest precision timing)
        val jsonText = httpGetText("${stripped}${sep}fmt=json3", mapOf("User-Agent" to UA_BROWSER))
        if (!jsonText.isNullOrBlank() && jsonText.trimStart().startsWith("{")) {
            val cues = parseJson3Cues(jsonText)
            if (cues.isNotEmpty()) return deduplicateRollingCues(cues)
        }

        // 2) Fallback: XML timedtext / srv3
        val xmlText = httpGetText(stripped, mapOf("User-Agent" to UA_BROWSER))
            ?: httpGetText("${stripped}${sep}fmt=srv3", mapOf("User-Agent" to UA_BROWSER))
        if (!xmlText.isNullOrBlank() && xmlText.contains("<")) {
            val cues = parseXmlSubtitleCues(xmlText)
            if (cues.isNotEmpty()) return deduplicateRollingCues(cues)
        }

        return emptyList()
    }

    private fun parseJson3Cues(jsonText: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        try {
            val root = JSONObject(jsonText)
            val events = root.optJSONArray("events") ?: return emptyList()
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val startMs = ev.optLong("tStartMs", -1L)
                if (startMs < 0L) continue
                val durMs = ev.optLong("dDurationMs", 0L).coerceAtLeast(0L)
                val segs = ev.optJSONArray("segs") ?: continue
                val sb = StringBuilder()
                for (s in 0 until segs.length()) {
                    sb.append(segs.optJSONObject(s)?.optString("utf8", "").orEmpty())
                }
                val clean = sb.toString()
                    .replace('\n', ' ')
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (clean.isBlank() || clean == "[Music]" || clean == "♪") continue
                val endMs = if (durMs > 0L) startMs + durMs else startMs + 2800L
                cues.add(SubtitleCue(startMs, endMs, clean))
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return cues
    }

    private fun parseXmlSubtitleCues(xmlText: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        // srv3 format: <p t="1234" d="5678">...</p>
        val pRegex = Regex("<p\\b([^>]*)>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in pRegex.findAll(xmlText)) {
            val attrs = m.groupValues[1]
            val tMs = Regex("\\bt=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val dMs = Regex("\\bd=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 2600L
            val text = unescapeHtmlEntities(m.groupValues[2].replace(Regex("<[^>]+>"), " "))
                .replace('\n', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (text.isBlank() || text == "[Music]" || text == "♪") continue
            cues.add(SubtitleCue(tMs, tMs + dMs.coerceAtLeast(600L), text))
        }
        if (cues.isNotEmpty()) return cues

        // Classic timedtext format: <text start="1.23" dur="4.56">...</text>
        val textRegex = Regex("<text\\b([^>]*)>(.*?)</text>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in textRegex.findAll(xmlText)) {
            val attrs = m.groupValues[1]
            val startSec = Regex("\\bstart=\"([0-9.]+)\"").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val durSec = Regex("\\bdur=\"([0-9.]+)\"").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: 2.6
            val text = unescapeHtmlEntities(m.groupValues[2].replace(Regex("<[^>]+>"), " "))
                .replace('\n', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (text.isBlank() || text == "[Music]" || text == "♪") continue
            val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = startMs + (durSec * 1000.0).toLong().coerceAtLeast(600L)
            cues.add(SubtitleCue(startMs, endMs, text))
        }
        return cues
    }

    private fun deduplicateRollingCues(rawCues: List<SubtitleCue>): List<SubtitleCue> {
        if (rawCues.size <= 1) return rawCues
        val sorted = rawCues.sortedBy { it.startMs }
        val result = ArrayList<SubtitleCue>(sorted.size)
        for (cue in sorted) {
            if (result.isEmpty()) {
                result.add(cue)
                continue
            }
            val prev = result.last()
            val prevNorm = prev.text.lowercase(Locale.US)
            val curNorm = cue.text.lowercase(Locale.US)
            if (curNorm == prevNorm && cue.startMs - prev.startMs < 3500L) {
                result[result.lastIndex] = prev.copy(endMs = max(prev.endMs, cue.endMs))
            } else if (curNorm.startsWith(prevNorm) && cue.startMs - prev.startMs < 1400L && prev.text.length < cue.text.length) {
                // Rolling YouTube ASR cue extending previous partial line
                result[result.lastIndex] = SubtitleCue(prev.startMs, max(prev.endMs, cue.endMs), cue.text)
            } else {
                val fixedPrevEnd = if (prev.endMs > cue.startMs && cue.startMs > prev.startMs + 250L) cue.startMs - 40L else prev.endMs
                result[result.lastIndex] = prev.copy(endMs = fixedPrevEnd)
                result.add(cue)
            }
        }
        return result
    }

    private fun formatSubtitleTimestamp(ms: Long, vtt: Boolean): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1000L
        val millis = clamped % 1000L
        val sep = if (vtt) "." else ","
        return String.format(Locale.US, "%02d:%02d:%02d%s%03d", hours, mins, secs, sep, millis)
    }

    fun formatSubtitles(cues: List<SubtitleCue>, format: String): String {
        val fmt = format.trim().lowercase(Locale.US)
        return when (fmt) {
            "vtt" -> buildString {
                append("WEBVTT\n\n")
                cues.forEach { c ->
                    append(formatSubtitleTimestamp(c.startMs, true))
                    append(" --> ")
                    append(formatSubtitleTimestamp(c.endMs, true))
                    append('\n')
                    append(c.text)
                    append("\n\n")
                }
            }.trimEnd() + "\n"
            "lrc" -> cues.joinToString("\n") { "${formatLrcTimestamp(it.startMs)} ${it.text}" }
            "txt" -> cues.joinToString("\n") { it.text }
            else -> buildString {
                cues.forEachIndexed { idx, c ->
                    append(idx + 1).append('\n')
                    append(formatSubtitleTimestamp(c.startMs, false))
                    append(" --> ")
                    append(formatSubtitleTimestamp(c.endMs, false))
                    append('\n')
                    append(c.text)
                    append("\n\n")
                }
            }.trimEnd() + "\n"
        }
    }

    /** Lists all available human & auto-generated YouTube subtitle tracks for a link or video ID. */
    fun listYouTubeSubtitles(urlOrId: String?): JSONObject {
        val videoId = extractYouTubeVideoId(urlOrId)
            ?: return JSONObject().put("ok", false).put("error", "Enter a valid YouTube link or video ID.")
        val (tracks, title) = fetchYouTubeCaptionTracksAndTitle(videoId)
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(
                JSONObject()
                    .put("lang", t.languageCode)
                    .put("name", t.languageName)
                    .put("auto", t.isAutoGenerated)
            )
        }
        return JSONObject()
            .put("ok", tracks.isNotEmpty())
            .put("videoId", videoId)
            .put("title", title)
            .put("tracks", arr)
            .put("error", if (tracks.isEmpty()) "No subtitles/captions found for this video." else "")
    }

    /** Downloads YouTube subtitles as .srt, .vtt, .lrc, or .txt into Downloads/TigerBeatsStudio/Subtitles/. */
    fun downloadYouTubeSubtitle(
        context: Context,
        urlOrId: String?,
        preferredLang: String?,
        format: String?,
        customTitle: String? = null
    ): JSONObject {
        val videoId = extractYouTubeVideoId(urlOrId)
            ?: return JSONObject().put("ok", false).put("error", "Enter a valid YouTube link or video ID.")
        val fmt = format?.trim()?.lowercase(Locale.US)
            ?.takeIf { it in setOf("srt", "vtt", "lrc", "txt") } ?: "srt"
        val (tracks, discoveredTitle) = fetchYouTubeCaptionTracksAndTitle(videoId)
        if (tracks.isEmpty()) {
            return JSONObject()
                .put("ok", false)
                .put("videoId", videoId)
                .put("error", "No subtitles or auto-captions are available for this YouTube video.")
        }

        val pref = preferredLang?.trim().orEmpty()
        val chosen = tracks.maxByOrNull { captionTrackPriority(it, pref) } ?: tracks.first()
        val cues = fetchSubtitleCues(chosen.baseUrl)
        if (cues.isEmpty()) {
            return JSONObject()
                .put("ok", false)
                .put("videoId", videoId)
                .put("error", "Subtitle track was found but could not be parsed.")
        }

        val rendered = formatSubtitles(cues, fmt)
        val rawTitle = customTitle?.trim()?.takeIf { it.isNotBlank() }
            ?: discoveredTitle.takeIf { it.isNotBlank() }
            ?: "YouTube_$videoId"
        val safeTitle = rawTitle
            .replace(Regex("[^A-Za-z0-9._\\- ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(64)
            .ifBlank { "YouTube_$videoId" }
        val langTag = chosen.languageCode.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { "sub" }
        val fileName = "${safeTitle}_${langTag}.$fmt"
        val mime = when (fmt) {
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            else -> "text/plain"
        }

        val (savedUri, savedPath) = saveSubtitleToDownloads(context, fileName, mime, rendered)
        val availArr = JSONArray()
        for (t in tracks) {
            availArr.put(
                JSONObject()
                    .put("lang", t.languageCode)
                    .put("name", t.languageName)
                    .put("auto", t.isAutoGenerated)
            )
        }
        return JSONObject()
            .put("ok", savedUri != null || rendered.isNotBlank())
            .put("videoId", videoId)
            .put("title", rawTitle)
            .put("fileName", fileName)
            .put("uri", savedUri.orEmpty())
            .put("mime", mime)
            .put("savedPath", savedPath)
            .put("format", fmt)
            .put("language", chosen.languageCode)
            .put("languageName", chosen.languageName)
            .put("isAutoGenerated", chosen.isAutoGenerated)
            .put("cueCount", cues.size)
            .put("content", if (rendered.length <= 160_000) rendered else rendered.substring(0, 160_000))
            .put("lrcPreview", if (fmt == "lrc") rendered else formatSubtitles(cues, "lrc"))
            .put("tracks", availArr)
    }

    private fun saveSubtitleToDownloads(
        context: Context,
        fileName: String,
        mime: String,
        content: String
    ): Pair<String?, String> {
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/TigerBeatsStudio/Subtitles"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null to "Downloads/TigerBeatsStudio/Subtitles"
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                uri.toString() to "Downloads/TigerBeatsStudio/Subtitles/$fileName"
            } catch (t: Throwable) {
                Log.w(TAG, "MediaStore subtitle save failed: ${t.message}")
                null to "Downloads/TigerBeatsStudio/Subtitles/$fileName"
            }
        } else {
            try {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                    "TigerBeatsStudio/Subtitles"
                )
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, fileName)
                outFile.writeBytes(bytes)
                Uri.fromFile(outFile).toString() to outFile.absolutePath
            } catch (t: Throwable) {
                Log.w(TAG, "Legacy subtitle save failed: ${t.message}")
                null to "Subtitles/$fileName"
            }
        }
    }

    private fun fetchFromYouTubeCaptions(videoId: String, parsed: ParsedTrackQuery): LyricsResult? {
        val (tracks, _) = fetchYouTubeCaptionTracksAndTitle(videoId)
        if (tracks.isEmpty()) return null
        val chosen = tracks.first()
        val cues = fetchSubtitleCues(chosen.baseUrl)
        if (cues.size < 4) return null
        val synced = formatSubtitles(cues, "lrc")
        return LyricsResult(
            ok = true,
            syncedLyrics = synced,
            title = parsed.cleanTitle,
            artist = parsed.cleanArtist,
            source = if (chosen.isAutoGenerated) "YouTube Auto Captions (${chosen.languageCode})" else "YouTube Synced Captions (${chosen.languageCode})",
            isSynced = true
        )
    }

    private fun fetchYouTubeCaptionTracksViaInnertube(videoId: String): Pair<JSONArray?, String> {
        val clients = listOf(
            Triple("ANDROID", "19.29.37", "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip"),
            Triple("IOS", "19.45.4", "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X)"),
            Triple("WEB", "2.20241120.01.00", UA_BROWSER)
        )
        var discoveredTitle = ""
        for ((clientName, clientVersion, ua) in clients) {
            try {
                val clientObj = JSONObject()
                    .put("clientName", clientName)
                    .put("clientVersion", clientVersion)
                    .put("hl", "en")
                if (clientName == "ANDROID") clientObj.put("androidSdkVersion", 34)
                val payload = JSONObject()
                    .put("videoId", videoId)
                    .put("context", JSONObject().put("client", clientObj))
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", ua)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    val root = JSONObject(body)
                    if (discoveredTitle.isBlank()) {
                        discoveredTitle = root.optJSONObject("videoDetails")?.optString("title", "").orEmpty()
                    }
                    val arr = root.optJSONObject("captions")
                        ?.optJSONObject("playerCaptionsTracklistRenderer")
                        ?.optJSONArray("captionTracks")
                    if (arr != null && arr.length() > 0) return arr to discoveredTitle
                }
            } catch (_: Throwable) {}
        }
        return null to discoveredTitle
    }

    // =========================================================================
    // SOURCE 4: JioSaavn Public Search + Lyrics API (Bollywood / Indian / Pop)
    // =========================================================================
    private fun fetchFromJioSaavn(parsed: ParsedTrackQuery): LyricsResult? {
        val q = parsed.searchQueries.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val headers = mapOf(
            "User-Agent" to UA_BROWSER,
            "Referer" to "https://www.jiosaavn.com/"
        )
        val searchUrl = "https://www.jiosaavn.com/api.php?__call=autocomplete.get&_format=json&_marker=0&cc=in&includeMetaTags=1&query=${urlEncode(q)}"
        val searchBody = httpGetText(searchUrl, headers) ?: return null

        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestSongId: String? = null
        var bestTitle = parsed.cleanTitle
        var bestArtist = parsed.cleanArtist
        var bestScore = -1.0

        try {
            val songs = JSONObject(searchBody)
                .optJSONObject("songs")
                ?.optJSONArray("data") ?: return null
            for (i in 0 until songs.length().coerceAtMost(8)) {
                val item = songs.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (id.isBlank()) continue
                val t = unescapeHtmlEntities(item.optString("title", ""))
                val more = item.optJSONObject("more_info")
                val singers = unescapeHtmlEntities(more?.optString("singers", "").orEmpty())
                val primaryArtists = unescapeHtmlEntities(more?.optString("primary_artists", "").orEmpty())
                val artistStr = singers.ifBlank { primaryArtists }
                val score = tokenOverlapScore(targetTokens, tokenize("$t $artistStr"))
                if (score > bestScore) {
                    bestScore = score
                    bestSongId = id
                    bestTitle = t.ifBlank { parsed.cleanTitle }
                    bestArtist = artistStr.split(",").firstOrNull()?.trim().orEmpty().ifBlank { parsed.cleanArtist }
                }
            }
        } catch (_: Throwable) {
            return null
        }

        val songId = bestSongId ?: return null
        if (bestScore < 0.25) return null

        val lrcUrl = "https://www.jiosaavn.com/api.php?__call=lyrics.getLyrics&ctx=web6dot0&api_version=4&_format=json&_marker=0&lyrics_id=${urlEncode(songId)}"
        val lrcBody = httpGetText(lrcUrl, headers) ?: return null
        return try {
            val rawHtml = JSONObject(lrcBody).optString("lyrics", "")
            val plain = sanitizeLyricsBlock(htmlToPlainLyrics(rawHtml))
            if (plain.length < 40) return null
            LyricsResult(
                ok = true,
                plainLyrics = plain,
                title = bestTitle,
                artist = bestArtist,
                source = "JioSaavn",
                isSynced = false
            )
        } catch (_: Throwable) {
            null
        }
    }

    // =========================================================================
    // SOURCE 5: Genius Public Search + Balanced-DIV HTML Lyrics Extractor
    // =========================================================================
    private fun isBlockedHtmlResponse(html: String): Boolean {
        val sample = html.take(4096).lowercase(Locale.US)
        return "just a moment..." in sample ||
            "cf-browser-verification" in sample ||
            "checking your browser before accessing" in sample ||
            "sorry, you have been blocked" in sample ||
            "attention required! | cloudflare" in sample ||
            "enable javascript and cookies to continue" in sample ||
            "access denied | genius" in sample
    }

    private fun fetchFromGeniusPublic(parsed: ParsedTrackQuery): LyricsResult? {
        val apiHeaders = mapOf(
            "User-Agent" to UA_BROWSER,
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8",
            "Referer" to "https://genius.com/",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin"
        )
        val pageHeaders = mapOf(
            "User-Agent" to UA_BROWSER,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8",
            "Referer" to "https://genius.com/",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "same-origin",
            "Upgrade-Insecure-Requests" to "1"
        )

        var bestUrl: String? = null
        var bestTitle = parsed.cleanTitle
        var bestArtist = parsed.cleanArtist
        val targetTokens = tokenize("${parsed.cleanTitle} ${parsed.cleanArtist}")
        var bestScore = -1.0

        for (q in parsed.searchQueries.take(3)) {
            if (q.isBlank()) continue
            val searchUrls = listOf(
                "https://genius.com/api/search/multi?per_page=5&q=${urlEncode(q)}",
                "https://genius.com/api/search/song?per_page=5&q=${urlEncode(q)}"
            )
            for (searchUrl in searchUrls) {
                val searchBody = httpGetText(searchUrl, apiHeaders) ?: continue
                if (isBlockedHtmlResponse(searchBody)) continue
                try {
                    val root = JSONObject(searchBody).optJSONObject("response") ?: continue
                    val sections = root.optJSONArray("sections")
                    if (sections != null) {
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
                    }
                    if (bestUrl != null && bestScore >= 0.45) break
                } catch (_: Throwable) {}
            }
            if (bestUrl != null && bestScore >= 0.45) break
        }

        val songUrl = bestUrl ?: return null
        if (bestScore < 0.20) return null

        val pageHtml = httpGetText(songUrl, pageHeaders) ?: return null
        if (isBlockedHtmlResponse(pageHtml)) return null
        val combined = extractGeniusLyricsFromHtml(pageHtml)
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

    /**
     * Properly extracts nested `<div data-lyrics-container="true">...</div>` blocks using
     * balanced tag-depth scanning and strips `data-exclude-from-selection="true"` header noise.
     */
    internal fun extractGeniusLyricsFromHtml(pageHtml: String): String {
        val openContainerRegex = Regex(
            "<div\\b[^>]*data-lyrics-container=[\"']true[\"'][^>]*>",
            RegexOption.IGNORE_CASE
        )
        val tagRegex = Regex("<(/?)div\\b[^>]*>", RegexOption.IGNORE_CASE)
        val excludedHeaderRegex = Regex(
            "<div\\b[^>]*data-exclude-from-selection=[\"']true[\"'][^>]*>",
            RegexOption.IGNORE_CASE
        )

        val parts = mutableListOf<String>()
        var searchPos = 0
        while (searchPos < pageHtml.length) {
            val startMatch = openContainerRegex.find(pageHtml, searchPos) ?: break
            val contentStart = startMatch.range.last + 1
            var depth = 1
            var scan = contentStart
            var endIndex = -1

            while (scan < pageHtml.length && depth > 0) {
                val nextTag = tagRegex.find(pageHtml, scan) ?: break
                val isClosing = nextTag.groupValues[1] == "/"
                if (isClosing) {
                    depth--
                    if (depth == 0) {
                        endIndex = nextTag.range.first
                    }
                } else {
                    depth++
                }
                scan = nextTag.range.last + 1
            }

            if (endIndex > contentStart) {
                var innerHtml = pageHtml.substring(contentStart, endIndex)
                innerHtml = stripBalancedDivsMatching(innerHtml, excludedHeaderRegex, tagRegex)
                val plain = htmlToPlainLyrics(innerHtml).trim()
                if (plain.isNotBlank()) parts.add(plain)
                searchPos = scan
            } else {
                searchPos = contentStart
            }
        }
        return sanitizeLyricsBlock(parts.joinToString("\n\n"))
    }

    private fun stripBalancedDivsMatching(html: String, openRegex: Regex, divTagRegex: Regex): String {
        var current = html
        var guard = 0
        while (guard++ < 16) {
            val match = openRegex.find(current) ?: break
            var depth = 1
            var scan = match.range.last + 1
            var closeEnd = -1
            while (scan < current.length && depth > 0) {
                val tag = divTagRegex.find(current, scan) ?: break
                if (tag.groupValues[1] == "/") {
                    depth--
                    if (depth == 0) closeEnd = tag.range.last + 1
                } else {
                    depth++
                }
                scan = tag.range.last + 1
            }
            current = if (closeEnd > match.range.first) {
                current.removeRange(match.range.first, closeEnd)
            } else {
                current.removeRange(match.range.first, match.range.last + 1)
            }
        }
        return current
    }

    // =========================================================================
    // SOURCE 6: Lyrist Public API (Global + Indian Songs)
    // =========================================================================
    private fun fetchFromLyrist(parsed: ParsedTrackQuery): LyricsResult? {
        if (parsed.cleanTitle.isBlank()) return null
        val candidates = buildList {
            if (parsed.cleanArtist.isNotBlank()) {
                add("https://lyrist.vercel.app/api/${urlEncode(parsed.cleanTitle)}/${urlEncode(parsed.cleanArtist)}")
            }
            add("https://lyrist.vercel.app/api/${urlEncode(parsed.cleanTitle)}")
        }
        for (url in candidates) {
            val body = httpGetText(url, mapOf("User-Agent" to UA_BROWSER)) ?: continue
            val hit = try {
                val obj = JSONObject(body)
                val lyrics = sanitizeLyricsBlock(obj.optString("lyrics", ""))
                if (lyrics.length < 40) null else LyricsResult(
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
            if (hit != null) return hit
        }
        return null
    }

    // =========================================================================
    // SOURCE 7: Lyrics.ovh Direct API
    // =========================================================================
    private fun fetchFromLyricsOvh(parsed: ParsedTrackQuery): LyricsResult? {
        val pairs = buildList {
            if (parsed.cleanTitle.isNotBlank() && parsed.cleanArtist.isNotBlank()) {
                add(parsed.cleanArtist to parsed.cleanTitle)
            }
            if (parsed.swappedArtist.isNotBlank() && parsed.swappedTitle.isNotBlank()) {
                add(parsed.swappedArtist to parsed.swappedTitle)
            }
        }
        for ((artist, title) in pairs) {
            val url = "https://api.lyrics.ovh/v1/${urlEncode(artist)}/${urlEncode(title)}"
            val body = httpGetText(url, mapOf("User-Agent" to UA_BROWSER)) ?: continue
            val hit = try {
                val obj = JSONObject(body)
                val lyrics = sanitizeLyricsBlock(obj.optString("lyrics", ""))
                if (lyrics.length < 40) null else LyricsResult(
                    ok = true,
                    plainLyrics = lyrics,
                    title = title,
                    artist = artist,
                    source = "Lyrics.ovh",
                    isSynced = false
                )
            } catch (_: Throwable) {
                null
            }
            if (hit != null) return hit
        }
        return null
    }

    // =========================================================================
    // TIER 0B: Local Audio Embedded Lyrics (ID3 SYLT/USLT, MP4 ©lyr head+tail,
    // FLAC/Ogg Vorbis LYRICS) & Adjacent .lrc Sidecar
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

            // 2) Embedded tags from head (256 KB) + optional tail (256 KB for tail-moov M4A/MP4)
            val headBytes = context.contentResolver.openInputStream(uri)?.use { ins ->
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

            val embeddedFromHead = parseId3v2Sylt(headBytes)
                ?: parseId3v2Uslt(headBytes)
                ?: parseVorbisCommentsLyrics(headBytes)
                ?: parseMp4LyricsAtom(headBytes)

            val embedded = embeddedFromHead ?: run {
                val tailBytes = readTailBytesIfLarge(context, uri, 262_144)
                if (tailBytes != null) parseMp4LyricsAtom(tailBytes) else null
            } ?: return null

            val clean = sanitizeLyricsBlock(embedded)
            if (clean.length < 24) return null
            val synced = clean.contains(Regex("\\[\\d{1,2}:\\d{2}"))
            LyricsResult(
                ok = true,
                syncedLyrics = if (synced) clean else "",
                plainLyrics = if (synced) "" else clean,
                title = parsed.cleanTitle,
                artist = parsed.cleanArtist,
                source = if (synced) "Embedded Synced Tag" else "Embedded Audio Tag",
                isSynced = synced
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun readTailBytesIfLarge(context: Context, uri: Uri, tailCap: Int): ByteArray? {
        return try {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.length() <= tailCap) return null
                RandomAccessFile(f, "r").use { raf ->
                    raf.seek((f.length() - tailCap).coerceAtLeast(0L))
                    val buf = ByteArray(tailCap)
                    val n = raf.read(buf)
                    if (n > 0) buf.copyOf(n) else null
                }
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    val len = afd.length
                    if (len <= tailCap) return null
                    afd.createInputStream().use { ins ->
                        var remainingSkip = len - tailCap
                        while (remainingSkip > 0L) {
                            val skipped = ins.skip(remainingSkip)
                            if (skipped <= 0L) break
                            remainingSkip -= skipped
                        }
                        val buf = ByteArray(tailCap)
                        var total = 0
                        while (total < tailCap) {
                            val n = ins.read(buf, total, tailCap - total)
                            if (n <= 0) break
                            total += n
                        }
                        if (total > 0) buf.copyOf(total) else null
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Parses standard ID3v2.3 / ID3v2.4 SYLT (Synchronized Lyrics) frames into [mm:ss.xx] LRC. */
    internal fun parseId3v2Sylt(bytes: ByteArray): String? {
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
            val frameSize = readId3FrameSize(bytes, pos + 4, majorVer)
            if (frameSize <= 0 || pos + 10 + frameSize > limit) break
            if (frameId == "SYLT" && frameSize > 10) {
                val dataStart = pos + 10
                val frameEnd = dataStart + frameSize
                val encoding = bytes[dataStart].toInt() and 0xFF
                // +1 encoding, +3 language, +1 timestamp format (2 = ms), +1 content type
                val tsFormat = bytes[dataStart + 4].toInt() and 0xFF
                if (tsFormat == 2) {
                    var cursor = dataStart + 6
                    val utf16 = encoding == 1 || encoding == 2
                    val charset: Charset = when (encoding) {
                        1 -> StandardCharsets.UTF_16
                        2 -> StandardCharsets.UTF_16BE
                        3 -> StandardCharsets.UTF_8
                        else -> StandardCharsets.ISO_8859_1
                    }
                    // Skip null-terminated content descriptor
                    cursor = skipNullTerminated(bytes, cursor, frameEnd, utf16)
                    val lrcLines = mutableListOf<String>()
                    while (cursor < frameEnd - 4) {
                        val textEnd = findNullTerminator(bytes, cursor, frameEnd, utf16)
                        val nextAfterNull = if (utf16) textEnd + 2 else textEnd + 1
                        if (nextAfterNull + 4 > frameEnd) break
                        val lineText = String(bytes, cursor, (textEnd - cursor).coerceAtLeast(0), charset)
                            .replace("\r", "")
                            .replace("\n", " ")
                            .trim('\u0000', ' ')
                        val tsMs = (((bytes[nextAfterNull].toInt() and 0xFF).toLong() shl 24) or
                            ((bytes[nextAfterNull + 1].toInt() and 0xFF).toLong() shl 16) or
                            ((bytes[nextAfterNull + 2].toInt() and 0xFF).toLong() shl 8) or
                            (bytes[nextAfterNull + 3].toInt() and 0xFF).toLong())
                        if (lineText.isNotBlank()) {
                            lrcLines.add("${formatLrcTimestamp(tsMs)} $lineText")
                        }
                        cursor = nextAfterNull + 4
                    }
                    if (lrcLines.size >= 2) return lrcLines.joinToString("\n")
                }
            }
            pos += 10 + frameSize
        }
        return null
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
            val frameSize = readId3FrameSize(bytes, pos + 4, majorVer)
            if (frameSize <= 0 || pos + 10 + frameSize > limit) break
            if (frameId == "USLT" && frameSize > 6) {
                val dataStart = pos + 10
                val encoding = bytes[dataStart].toInt() and 0xFF
                val frameEnd = dataStart + frameSize
                val utf16 = encoding == 1 || encoding == 2
                val textStart = skipNullTerminated(bytes, dataStart + 4, frameEnd, utf16)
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

    /** Parses FLAC / Ogg Vorbis Comment blocks for LYRICS= / UNSYNCEDLYRICS= / SYNCEDLYRICS=. */
    internal fun parseVorbisCommentsLyrics(bytes: ByteArray): String? {
        if (bytes.size < 32) return null
        val keys = listOf("SYNCEDLYRICS=", "LYRICS=", "UNSYNCEDLYRICS=")
        for (key in keys) {
            val keyBytes = key.toByteArray(StandardCharsets.US_ASCII)
            val maxI = bytes.size - keyBytes.size - 4
            var i = 4
            while (i < maxI) {
                var matched = true
                for (k in keyBytes.indices) {
                    val b = bytes[i + k]
                    val upper = if (b in 'a'.code.toByte()..'z'.code.toByte()) (b - 32).toByte() else b
                    if (upper != keyBytes[k]) {
                        matched = false
                        break
                    }
                }
                if (matched) {
                    // Vorbis comment strings are preceded by a 4-byte little-endian length
                    val commentLen = (bytes[i - 4].toInt() and 0xFF) or
                        ((bytes[i - 3].toInt() and 0xFF) shl 8) or
                        ((bytes[i - 2].toInt() and 0xFF) shl 16) or
                        ((bytes[i - 1].toInt() and 0xFF) shl 24)
                    val valueStart = i + keyBytes.size
                    val valueLen = commentLen - keyBytes.size
                    if (valueLen in 20..65_536 && valueStart + valueLen <= bytes.size) {
                        return String(bytes, valueStart, valueLen, StandardCharsets.UTF_8)
                    }
                }
                i++
            }
        }
        return null
    }

    private fun readId3FrameSize(bytes: ByteArray, offset: Int, majorVer: Int): Int {
        return if (majorVer == 4) {
            ((bytes[offset].toInt() and 0x7F) shl 21) or
                ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
                ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
                (bytes[offset + 3].toInt() and 0x7F)
        } else {
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
        }
    }

    private fun findNullTerminator(bytes: ByteArray, start: Int, end: Int, utf16: Boolean): Int {
        var pos = start
        if (utf16) {
            while (pos + 1 < end && !(bytes[pos] == 0.toByte() && bytes[pos + 1] == 0.toByte())) {
                pos += 2
            }
        } else {
            while (pos < end && bytes[pos] != 0.toByte()) {
                pos++
            }
        }
        return pos
    }

    private fun skipNullTerminated(bytes: ByteArray, start: Int, end: Int, utf16: Boolean): Int {
        val term = findNullTerminator(bytes, start, end, utf16)
        return (term + if (utf16) 2 else 1).coerceAtMost(end)
    }

    /** Scans MP4/M4A metadata for a ©lyr (`\u00A9lyr`) atom containing UTF-8 lyrics. */
    internal fun parseMp4LyricsAtom(bytes: ByteArray): String? {
        val marker = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        for (i in 0 until (bytes.size - 24)) {
            if (bytes[i] == marker[0] && bytes[i + 1] == marker[1] &&
                bytes[i + 2] == marker[2] && bytes[i + 3] == marker[3]
            ) {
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

    private fun saveCacheForParsed(context: Context, parsed: ParsedTrackQuery, result: LyricsResult) {
        if (!result.hasLyrics()) return
        if (parsed.normalizedKey.isNotBlank()) {
            saveCache(context, parsed.normalizedKey, result)
        }
        val titleOnlyKey = buildCacheKey(parsed.cleanTitle, "")
        if (titleOnlyKey.length >= 4 && titleOnlyKey != parsed.normalizedKey) {
            val existing = readCache(context, titleOnlyKey)
            if (existing == null || result.isSynced || !existing.isSynced) {
                saveCache(context, titleOnlyKey, result)
            }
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
                .header("Accept", "application/json,text/html,application/xhtml+xml,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9,hi;q=0.8")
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
