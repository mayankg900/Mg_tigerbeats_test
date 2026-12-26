package com.example

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ARMAC-O SOP Tier-6 Smart IP-Block Bypass Resolver.
 *
 * When YouTube blocks direct `googlevideo.com` extraction on a datacenter, VPN, emulator,
 * or carrier-NAT IP (HTTP 403 / LOGIN_REQUIRED across all clients), this resolver:
 *   1. Resolves canonical track metadata via YouTube's unblocked `/oembed` endpoint if needed.
 *   2. Cleans noisy YouTube titles (Official Video, 4K, 320kbps, T-Series, Slowed+Reverb, etc.).
 *   3. Races unblocked, zero-login, ad-free public music CDNs in parallel:
 *        - Saavn / JioSaavn public API pools (high-bitrate 320kbps/160kbps M4A/MP4 for Bollywood,
 *          Punjabi, South Indian & global hits)
 *        - Audius decentralized discovery network (direct ad-free MP3 audio streams for EDM,
 *          remixes, lofi & global tracks)
 *   4. Applies strict normalized title/artist similarity scoring (>= 0.62) so an unrelated song
 *      is NEVER substituted for a podcast, vlog, or YouTube-only clip.
 *   5. Verifies real audio bytes via [YouTubeGatewayClient.probeStreamReachable] before returning.
 */
object SmartAdFreeMirrorResolver {
    private const val TAG = "ArmacoSmartMirror"
    private val racePool = Executors.newCachedThreadPool()

    private val saavnEndpoints = listOf(
        "https://saavn.dev/api/search/songs?limit=6&query=",
        "https://jiosaavn-api-privatecvc2.vercel.app/search/songs?limit=6&query=",
        "https://saavn.sumit.co/api/search/songs?limit=6&query="
    )

    private val audiusFallbackHosts = listOf(
        "https://discoveryprovider.audius.co",
        "https://discoveryprovider2.audius.co",
        "https://audius-discovery-1.cultur3stake.com"
    )

    @Volatile
    private var cachedAudiusHost: String? = null
    @Volatile
    private var cachedAudiusHostAtMs: Long = 0L

    data class OEmbedMeta(val title: String, val author: String)

    /**
     * Fetches unblocked YouTube oEmbed metadata (never triggers BotGuard/LOGIN_REQUIRED).
     */
    fun fetchOEmbedMeta(videoId: String, client: OkHttpClient = YouTubeGatewayClient.defaultClient): OEmbedMeta? {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return null
        return try {
            val fast = client.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            val url = "https://www.youtube.com/oembed?url=" +
                URLEncoder.encode("https://www.youtube.com/watch?v=$cleanId", "UTF-8") +
                "&format=json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                .build()
            fast.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
                val t = json.optString("title").trim()
                val a = json.optString("author_name").trim()
                if (t.isBlank()) null else OEmbedMeta(t, a)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Attempts to resolve a high-confidence, verified ad-free audio mirror when YouTube direct
     * streams are blocked on the current network IP.
     */
    fun resolveExactAudioMirror(
        videoId: String,
        rawTitle: String? = null,
        rawArtist: String? = null,
        client: OkHttpClient = YouTubeGatewayClient.defaultClient
    ): ResolvedStream? {
        var title = rawTitle?.trim().orEmpty()
        var artist = rawArtist?.trim().orEmpty()
        if (title.isBlank() || title.startsWith("YouTube Video", ignoreCase = true) ||
            title.equals("YouTube Track", ignoreCase = true) || title.equals("YouTube Stream", ignoreCase = true)
        ) {
            val oembed = fetchOEmbedMeta(videoId, client)
            if (oembed != null) {
                title = oembed.title
                if (artist.isBlank() || artist.equals("YouTube", ignoreCase = true) ||
                    artist.equals("YouTube Ad-Free", ignoreCase = true) ||
                    artist.equals("Direct YouTube Link", ignoreCase = true)
                ) {
                    artist = oembed.author
                }
            }
        }
        if (title.isBlank()) return null

        val parsed = LyricsHarshEngine.parseTrackQuery(title, artist)
        val cleanTitle = parsed.cleanTitle.ifBlank { title }
        val cleanArtist = parsed.cleanArtist
        if (cleanTitle.length < 2) return null

        // Never try to mirror non-music content like lectures/podcasts/news unless it looks musical
        val lowerRaw = title.lowercase(Locale.US)
        if (lowerRaw.contains("podcast") || lowerRaw.contains("interview") ||
            lowerRaw.contains("tutorial") || lowerRaw.contains("lecture") ||
            lowerRaw.contains("documentary") || lowerRaw.contains("gameplay")
        ) {
            return null
        }

        val query = listOf(cleanTitle, cleanArtist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()

        val fastClient = client.newBuilder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        val ecs = ExecutorCompletionService<ResolvedStream?>(racePool)
        val futures = ArrayList<java.util.concurrent.Future<ResolvedStream?>>()

        // Race Saavn public endpoints (Bollywood/Hindi/Punjabi/Global 320kbps M4A)
        for (ep in saavnEndpoints) {
            futures.add(ecs.submit(Callable {
                searchSaavnMirror(fastClient, ep, query, cleanTitle, cleanArtist)
            }))
        }
        // Race Audius decentralized network (EDM/Global/Remixes direct MP3)
        futures.add(ecs.submit(Callable {
            searchAudiusMirror(fastClient, query, cleanTitle, cleanArtist)
        }))

        var winner: ResolvedStream? = null
        val deadline = System.currentTimeMillis() + 5_000L
        for (i in futures.indices) {
            val rem = (deadline - System.currentTimeMillis()).coerceAtLeast(150L)
            val done = try {
                ecs.poll(rem, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val candidate = try { done.get() } catch (_: Exception) { null }
            if (candidate != null && YouTubeGatewayClient.probeStreamReachable(candidate, fastClient)) {
                winner = candidate
                break
            }
        }
        futures.forEach { if (!it.isDone) it.cancel(true) }
        return winner
    }

    /**
     * Pure parser & matcher for Saavn API JSON responses (unit-testable).
     */
    fun parseSaavnSearchBestMatch(
        body: String,
        targetTitle: String,
        targetArtist: String
    ): ResolvedStream? {
        return try {
            val root = JSONObject(body)
            val dataObj = root.optJSONObject("data")
            val results: JSONArray = dataObj?.optJSONArray("results")
                ?: root.optJSONArray("results")
                ?: return null

            var bestStream: ResolvedStream? = null
            var bestScore = 0.0

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val name = decodeHtmlEntities(item.optString("name").ifBlank { item.optString("title") }).trim()
                if (name.isBlank()) continue

                val artistsStr = extractSaavnArtists(item)
                val score = computeTrackMatchScore(targetTitle, targetArtist, name, artistsStr)
                if (score < 0.62 || score <= bestScore) continue

                val dlUrl = pickBestSaavnDownloadUrl(item) ?: continue
                bestScore = score
                bestStream = ResolvedStream(
                    streamUrl = dlUrl,
                    title = name,
                    author = artistsStr.ifBlank { targetArtist.ifBlank { "MGarmac-o Smart Mirror" } },
                    mimeType = if (dlUrl.endsWith(".mp3", ignoreCase = true)) "audio/mpeg" else "audio/mp4",
                    gatewayName = "MGarmac-o Smart Mirror (320k)",
                    userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                    contentLength = -1L
                )
            }
            bestStream
        } catch (e: Exception) {
            Log.d(TAG, "Saavn parse skip: ${e.message}")
            null
        }
    }

    private fun extractSaavnArtists(item: JSONObject): String {
        val primary = item.optString("primaryArtists").trim()
        if (primary.isNotBlank()) return decodeHtmlEntities(primary)
        val artistsObj = item.optJSONObject("artists")
        val primaryArr = artistsObj?.optJSONArray("primary") ?: artistsObj?.optJSONArray("all")
        if (primaryArr != null) {
            val names = ArrayList<String>()
            for (i in 0 until primaryArr.length()) {
                val n = primaryArr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                if (n.isNotBlank()) names.add(decodeHtmlEntities(n))
            }
            if (names.isNotEmpty()) return names.joinToString(", ")
        }
        val albumName = item.optJSONObject("album")?.optString("name")?.trim().orEmpty()
        return decodeHtmlEntities(albumName)
    }

    private fun pickBestSaavnDownloadUrl(item: JSONObject): String? {
        val dlArr = item.optJSONArray("downloadUrl") ?: return null
        var bestUrl: String? = null
        var bestKbps = -1
        for (i in 0 until dlArr.length()) {
            val entry = dlArr.optJSONObject(i) ?: continue
            val url = entry.optString("url").ifBlank { entry.optString("link") }.trim()
            if (!url.startsWith("https://")) continue
            val qStr = entry.optString("quality").replace(Regex("[^0-9]"), "")
            val kbps = qStr.toIntOrNull() ?: 128
            if (kbps > bestKbps) {
                bestKbps = kbps
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun searchSaavnMirror(
        client: OkHttpClient,
        endpointPrefix: String,
        query: String,
        targetTitle: String,
        targetArtist: String
    ): ResolvedStream? {
        return try {
            val url = endpointPrefix + URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                parseSaavnSearchBestMatch(body, targetTitle, targetArtist)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveAudiusHost(client: OkHttpClient): String {
        val now = System.currentTimeMillis()
        val cached = cachedAudiusHost
        if (cached != null && now - cachedAudiusHostAtMs < 30L * 60L * 1000L) {
            return cached
        }
        return try {
            val req = Request.Builder()
                .url("https://api.audius.co")
                .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return audiusFallbackHosts.first()
                val arr = JSONObject(resp.body?.string() ?: return audiusFallbackHosts.first()).optJSONArray("data")
                val picked = (0 until (arr?.length() ?: 0))
                    .mapNotNull { arr?.optString(it)?.trim()?.removeSuffix("/") }
                    .firstOrNull { it.startsWith("https://") }
                    ?: audiusFallbackHosts.first()
                cachedAudiusHost = picked
                cachedAudiusHostAtMs = now
                picked
            }
        } catch (_: Exception) {
            audiusFallbackHosts.first()
        }
    }

    private fun searchAudiusMirror(
        client: OkHttpClient,
        query: String,
        targetTitle: String,
        targetArtist: String
    ): ResolvedStream? {
        return try {
            val host = resolveAudiusHost(client)
            val searchUrl = "$host/v1/tracks/search?query=" +
                URLEncoder.encode(query, "UTF-8") +
                "&app_name=TigerBeatsArmaco"
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                parseAudiusSearchBestMatch(body, host, targetTitle, targetArtist)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Pure parser & matcher for Audius discovery search responses (unit-testable). */
    fun parseAudiusSearchBestMatch(
        body: String,
        discoveryHost: String,
        targetTitle: String,
        targetArtist: String
    ): ResolvedStream? {
        return try {
            val data = JSONObject(body).optJSONArray("data") ?: return null
            var bestStream: ResolvedStream? = null
            var bestScore = 0.0
            val hostClean = discoveryHost.removeSuffix("/")
            for (i in 0 until minOf(data.length(), 8)) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                val title = item.optString("title").trim()
                if (id.isBlank() || title.isBlank()) continue
                val isStreamable = item.optBoolean("is_streamable", true)
                if (!isStreamable) continue
                val artist = item.optJSONObject("user")?.optString("name")?.trim().orEmpty()
                val score = computeTrackMatchScore(targetTitle, targetArtist, title, artist)
                if (score < 0.65 || score <= bestScore) continue
                bestScore = score
                bestStream = ResolvedStream(
                    streamUrl = "$hostClean/v1/tracks/$id/stream?app_name=TigerBeatsArmaco",
                    title = title,
                    author = artist.ifBlank { targetArtist.ifBlank { "Audius Mirror" } },
                    mimeType = "audio/mpeg",
                    gatewayName = "MGarmac-o Smart Mirror",
                    userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                    contentLength = -1L
                )
            }
            bestStream
        } catch (_: Exception) {
            null
        }
    }

    private val VERSION_MODIFIERS = setOf(
        "remix", "slowed", "reverb", "sped", "lofi", "phonk", "cover", "acoustic",
        "live", "instrumental", "karaoke", "mashup", "8d", "nightcore", "bass",
        "boosted", "unplugged", "reprise", "edit", "flip", "bootleg", "spedup"
    )

    /**
     * Computes strict normalized token similarity (0.0..1.0) between requested track and a mirror candidate.
     * Rejects mismatched version modifiers (e.g., slowed vs normal, remix vs original) and low recall/precision
     * so unrelated songs are NEVER substituted for the user's requested track.
     */
    fun computeTrackMatchScore(
        targetTitle: String,
        targetArtist: String,
        candTitle: String,
        candArtist: String
    ): Double {
        val targetMods = extractVersionModifiers(targetTitle)
        val candMods = extractVersionModifiers(candTitle)
        if (targetMods != candMods) return 0.0

        val tTokens = tokenize(targetTitle)
        val cTokens = tokenize(candTitle)
        if (tTokens.isEmpty() || cTokens.isEmpty()) return 0.0

        val exactTitleOverlap = tTokens.count { it in cTokens }.toDouble()
        val titleRecall = exactTitleOverlap / tTokens.size.toDouble()
        val titlePrecision = exactTitleOverlap / cTokens.size.toDouble()
        if (titleRecall < 0.85 || titlePrecision < 0.70) return 0.0

        val titleF1 = (2.0 * titleRecall * titlePrecision) / (titleRecall + titlePrecision)
        val normT = tTokens.joinToString(" ")
        val normC = cTokens.joinToString(" ")
        val containsBonus = if (normC == normT) 0.16 else if (normC.contains(normT)) 0.06 else 0.0

        val aTokens = tokenize(targetArtist)
        val caTokens = tokenize("$candArtist $candTitle")
        val artistBoost = if (aTokens.isNotEmpty() && caTokens.isNotEmpty()) {
            val aHit = aTokens.count { it in caTokens }.toDouble() / aTokens.size.toDouble()
            if (aHit < 0.5) return 0.0
            aHit * 0.22
        } else {
            0.04
        }

        val score = (titleF1 * 0.78 + containsBonus + artistBoost).coerceIn(0.0, 1.0)
        return if (score >= 0.84) score else 0.0
    }

    private fun extractVersionModifiers(input: String): Set<String> {
        val norm = input.lowercase(Locale.US)
            .replace("sped up", "spedup")
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
        return norm.filter { it in VERSION_MODIFIERS }.toSet()
    }

    private fun tokenize(input: String): Set<String> {
        val stopWords = setOf(
            "the", "official", "video", "audio", "song", "full", "lyrics", "lyrical",
            "hd", "4k", "from", "feat", "ft", "music"
        )
        return input.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in stopWords }
            .toSet()
    }

    private fun decodeHtmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }
}
