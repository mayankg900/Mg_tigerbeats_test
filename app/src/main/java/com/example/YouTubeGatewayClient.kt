package com.example

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class ResolvedStream(
    val streamUrl: String,
    val title: String,
    val author: String,
    val mimeType: String,
    val gatewayName: String,
    val userAgent: String = YouTubeGatewayClient.UA_CHROME_MOBILE,
    val contentLength: Long = -1L,
    val hlsManifestUrl: String? = null
)

/**
 * Fast, Resilient Multi-Client YouTube Search & Media Stream Engine:
 * - Search: Direct InnerTube WEB /youtubei/v1/search (fast, full metadata + durations) ->
 *   YouTube ytInitialData HTML parser -> fast parallel Piped / Invidious pool.
 * - Live Streaming (Pipeline B): Lazy fail-fast cascade across InnerTube IOS, ANDROID_VR,
 *   ANDROID_MUSIC, TV_EMBEDDED (enriched with BotGuard PO Token + VisitorData), parallel
 *   Piped/Invidious, and Seal yt-dlp + PO Token backup.
 * - Downloads (Pipeline A): Ordered multi-client candidates with HLS 720p/1080p support,
 *   exact client User-Agent, contentLength (clen), and strict non-HTML byte validation.
 */
object YouTubeGatewayClient {
    @Volatile
    private var appContext: Context? = null

    fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    const val UA_CHROME_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val UA_BROWSER =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val UA_IOS_YT =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_ANDROID_MUSIC =
        "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip"
    private const val UA_TV_EMBED =
        "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"

    private val pipedGateways = listOf(
        "https://api.piped.private.coffee",
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.adminforge.de",
        "https://pipedapi.drgns.space",
        "https://pipedapi.leptons.xyz",
        "https://pipedapi.r4fo.com"
    )

    private val invidiousGateways = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yt.artemislena.eu",
        "https://invidious.protokolla.fi"
    )

    private val ytIdRegex = Regex("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})")
    private val racePool = Executors.newCachedThreadPool()

    val defaultClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fastProbeClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun buildClient(proxyUrl: String? = null): OkHttpClient {
        val raw = proxyUrl?.trim().orEmpty()
        if (raw.isEmpty()) return defaultClient
        val proxy = parseProxy(raw) ?: return defaultClient
        return defaultClient.newBuilder()
            .proxy(proxy)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun parseProxy(raw: String): Proxy? {
        return try {
            val normalized = if (raw.contains("://")) raw else "http://$raw"
            val uri = URI(normalized)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 8080
            val type = if (uri.scheme?.startsWith("socks", ignoreCase = true) == true) {
                Proxy.Type.SOCKS
            } else {
                Proxy.Type.HTTP
            }
            Proxy(type, InetSocketAddress(host, port))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fast YouTube Search returning Piped-compatible JSON `{"items":[...],"gateway":"..."}`.
     * Uses direct InnerTube /youtubei/v1/search first (~0.5s), then YouTube HTML ytInitialData,
     * then parallel Piped/Invidious fallback so search NEVER stalls on dead third-party mirrors.
     */
    fun searchYouTubeJson(query: String): String {
        val cleaned = query.trim()
        if (cleaned.isEmpty() || cleaned.length > 200) return "{\"items\":[]}"

        // 1. Direct InnerTube WEB Search (fastest, full titles + uploader + duration)
        val innerTubeItems = searchViaInnerTube(cleaned)
        if (innerTubeItems.length() > 0) {
            return JSONObject().put("items", innerTubeItems).put("gateway", "YouTube Direct").toString()
        }

        // 2. Direct YouTube Web ytInitialData HTML fallback
        val encoded = URLEncoder.encode(cleaned, "UTF-8")
        val htmlItems = searchViaYouTubeHtml(encoded)
        if (htmlItems.length() > 0) {
            return JSONObject().put("items", htmlItems).put("gateway", "YouTube Web").toString()
        }

        // 3. Fast parallel race across top Piped & Invidious nodes (max 5s total)
        val mirrorResult = raceSearchMirrors(encoded)
        if (mirrorResult != null) {
            return mirrorResult.toString()
        }

        return JSONObject().put("items", JSONArray()).put("gateway", "none").toString()
    }

    private fun searchViaInnerTube(query: String): JSONArray {
        return try {
            val payload = JSONObject()
                .put("query", query)
                .put("params", "EgIQAQ%3D%3D") // Videos only (skip channels/playlists)
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", "WEB")
                            .put("clientVersion", "2.20250220.00.00")
                            .put("hl", "en")
                            .put("gl", "US")
                    )
                )
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
                .header("User-Agent", UA_BROWSER)
                .header("Origin", "https://www.youtube.com")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            fastProbeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return JSONArray()
                val body = resp.body?.string() ?: return JSONArray()
                parseInnerTubeSearchResults(body)
            }
        } catch (_: Exception) {
            JSONArray()
        }
    }

    /** Parses InnerTube /youtubei/v1/search or ytInitialData JSON recursively for videoRenderer items. */
    fun parseInnerTubeSearchResults(jsonText: String): JSONArray {
        val out = JSONArray()
        val seen = LinkedHashSet<String>()
        try {
            val root = JSONObject(jsonText)
            collectVideoRenderers(root, out, seen, limit = 14)
        } catch (_: Exception) {}
        return out
    }

    private fun collectVideoRenderers(node: Any?, out: JSONArray, seen: MutableSet<String>, limit: Int) {
        if (node == null || out.length() >= limit) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val vid = vr.optString("videoId")
                    if (vid.length == 11 && seen.add(vid)) {
                        val title = extractRunsText(vr.optJSONObject("title")).ifBlank { "YouTube Track" }
                        val author = extractRunsText(vr.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("longBylineText")) }
                            .ifBlank { "YouTube" }
                        val durText = vr.optJSONObject("lengthText")?.optString("simpleText").orEmpty()
                            .ifBlank { extractRunsText(vr.optJSONObject("lengthText")) }
                        val durSec = parseDurationText(durText)
                        val isLive = durSec == 0L && (vr.optJSONArray("badges")?.toString()?.contains("LIVE", ignoreCase = true) == true)
                        if (!isLive) {
                            out.put(
                                JSONObject()
                                    .put("url", "/watch?v=$vid")
                                    .put("videoId", vid)
                                    .put("title", title)
                                    .put("uploaderName", author)
                                    .put("duration", durSec)
                                    .put("thumbnail", "https://i.ytimg.com/vi/$vid/hqdefault.jpg")
                            )
                        }
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.length() < limit) {
                    val k = keys.next()
                    collectVideoRenderers(node.opt(k), out, seen, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.length() >= limit) break
                    collectVideoRenderers(node.opt(i), out, seen, limit)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotBlank()) return simple.trim()
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
        return sb.toString().trim()
    }

    fun parseDurationText(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().split(":").mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            else -> 0L
        }
    }

    private fun searchViaYouTubeHtml(encodedQuery: String): JSONArray {
        try {
            val req = Request.Builder()
                .url("https://www.youtube.com/results?search_query=$encodedQuery")
                .header("User-Agent", UA_BROWSER)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            fastProbeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return JSONArray()
                val html = resp.body?.string() ?: return JSONArray()
                val marker = "var ytInitialData = "
                val start = html.indexOf(marker)
                if (start >= 0) {
                    val jsonStart = start + marker.length
                    val end = html.indexOf(";</script>", jsonStart)
                    if (end > jsonStart) {
                        val parsed = parseInnerTubeSearchResults(html.substring(jsonStart, end))
                        if (parsed.length() > 0) return parsed
                    }
                }
            }
        } catch (_: Exception) {}
        return JSONArray()
    }

    private fun raceSearchMirrors(encodedQuery: String): JSONObject? {
        val tasks = ArrayList<Callable<JSONObject>>()
        for (gw in pipedGateways.take(3)) {
            tasks.add(Callable {
                val items = searchViaPiped(gw, encodedQuery)
                if (items.length() > 0) JSONObject().put("items", items).put("gateway", gw)
                else throw IllegalStateException("Empty Piped result")
            })
        }
        for (gw in invidiousGateways.take(2)) {
            tasks.add(Callable {
                val items = searchViaInvidious(gw, encodedQuery)
                if (items.length() > 0) JSONObject().put("items", items).put("gateway", gw)
                else throw IllegalStateException("Empty Invidious result")
            })
        }
        return try {
            racePool.invokeAny(tasks, 5, TimeUnit.SECONDS)
        } catch (_: Exception) {
            null
        }
    }

    private fun searchViaPiped(gateway: String, encodedQuery: String): JSONArray {
        val out = JSONArray()
        try {
            val req = Request.Builder()
                .url("$gateway/search?q=$encodedQuery&filter=music_songs")
                .header("User-Agent", "TigerBeatsStudio/10.0")
                .build()
            fastProbeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return out
                val body = resp.body?.string() ?: return out
                val items = JSONObject(body).optJSONArray("items") ?: return out
                for (i in 0 until items.length().coerceAtMost(14)) {
                    val item = items.optJSONObject(i) ?: continue
                    val path = item.optString("url")
                    val vid = ytIdRegex.find(path)?.groupValues?.get(1) ?: continue
                    out.put(
                        JSONObject()
                            .put("url", "/watch?v=$vid")
                            .put("videoId", vid)
                            .put("title", item.optString("title").ifBlank { "YouTube Track" })
                            .put("uploaderName", item.optString("uploaderName").ifBlank { "YouTube Music" })
                            .put("duration", item.optLong("duration", 0L))
                            .put("thumbnail", item.optString("thumbnail").ifBlank { "https://i.ytimg.com/vi/$vid/hqdefault.jpg" })
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun searchViaInvidious(gateway: String, encodedQuery: String): JSONArray {
        val out = JSONArray()
        try {
            val req = Request.Builder()
                .url("$gateway/api/v1/search?q=$encodedQuery&type=video")
                .header("User-Agent", "TigerBeatsStudio/10.0")
                .build()
            fastProbeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return out
                val body = resp.body?.string() ?: return out
                val arr = JSONArray(body)
                for (i in 0 until arr.length().coerceAtMost(14)) {
                    val item = arr.optJSONObject(i) ?: continue
                    val vid = item.optString("videoId")
                    if (vid.length != 11) continue
                    out.put(
                        JSONObject()
                            .put("url", "/watch?v=$vid")
                            .put("videoId", vid)
                            .put("title", item.optString("title").ifBlank { "YouTube Track" })
                            .put("uploaderName", item.optString("author").ifBlank { "YouTube Music" })
                            .put("duration", item.optLong("lengthSeconds", 0L))
                            .put("thumbnail", "https://i.ytimg.com/vi/$vid/hqdefault.jpg")
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * Collects ordered stream candidates for ConversionService (Pipeline A) using parallel mirror fallback
     * so we gather rich failover candidates rapidly without hanging on dead instances.
     */
    fun resolveStreamCandidates(
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int = 720,
        proxyUrl: String? = null
    ): List<ResolvedStream> {
        val client = buildClient(proxyUrl)
        val out = ArrayList<ResolvedStream>()
        val seenUrls = HashSet<String>()

        fun addUnique(item: ResolvedStream?) {
            if (item == null) return
            val clean = item.copy(
                streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(item.streamUrl)
            )
            if (seenUrls.add(clean.streamUrl)) {
                out.add(clean)
            }
        }

        // Fast direct InnerTube clients first (IOS, ANDROID_VR, ANDROID_MUSIC, TV_EMBEDDED)
        val profiles = if (wantVideo) {
            listOf(InnerTubeClientProfile.IOS, InnerTubeClientProfile.ANDROID_VR, InnerTubeClientProfile.TV_EMBEDDED)
        } else {
            listOf(
                InnerTubeClientProfile.IOS,
                InnerTubeClientProfile.ANDROID_VR,
                InnerTubeClientProfile.ANDROID_MUSIC,
                InnerTubeClientProfile.TV_EMBEDDED
            )
        }
        for (profile in profiles) {
            val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo, maxHeight)
            if (found != null) {
                // When user asks for 720p/1080p MP4 and iOS returned an HLS manifest alongside a 360p format,
                // add HLS manifest too so ConversionService can deliver true HD!
                if (wantVideo && maxHeight >= 720 && !found.hlsManifestUrl.isNullOrBlank() &&
                    found.streamUrl != found.hlsManifestUrl
                ) {
                    addUnique(
                        found.copy(
                            streamUrl = found.hlsManifestUrl,
                            mimeType = "application/vnd.apple.mpegurl",
                            gatewayName = "${found.gatewayName} HD HLS"
                        )
                    )
                }
                addUnique(found)
            }
        }

        // Only hit third-party mirrors if InnerTube yielded fewer than 2 candidates
        if (out.size < 2) {
            raceResolveFromMirrors(client, videoId, wantVideo, maxHeight)?.let { addUnique(it) }
        }

        return out
    }

    /**
     * Pipeline B (Ad-Free Live Streaming):
     * Lazy fail-fast resolution that returns the FIRST verified playable audio stream immediately (~1-2s),
     * instead of waiting 30+ seconds collecting all 13 gateways.
     */
    fun resolveAudioStream(videoId: String, proxyUrl: String? = null): ResolvedStream? {
        val client = if (proxyUrl.isNullOrBlank()) fastProbeClient else buildClient(proxyUrl)
        val profiles = listOf(
            InnerTubeClientProfile.IOS,
            InnerTubeClientProfile.ANDROID_VR,
            InnerTubeClientProfile.ANDROID_MUSIC,
            InnerTubeClientProfile.TV_EMBEDDED
        )
        var unverifiedFallback: ResolvedStream? = null
        for (profile in profiles) {
            val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo = false, maxHeight = 0)
            if (found != null) {
                if (unverifiedFallback == null) unverifiedFallback = found
                if (probeStreamReachable(found, client)) return found
            }
        }
        val mirrorStream = raceResolveFromMirrors(client, videoId, wantVideo = false, maxHeight = 0)
        if (mirrorStream != null) {
            if (probeStreamReachable(mirrorStream, client)) return mirrorStream
            if (unverifiedFallback == null) unverifiedFallback = mirrorStream
        }
        val ctx = appContext
        if (ctx != null) {
            SealYtDlpEngine.resolveAudioStreamFallback(ctx, videoId, proxyUrl)?.let { return it }
        }
        return unverifiedFallback
    }

    /** Resolves up to 2 audio streams quickly so playback service has a live failover URL ready. */
    fun resolveAudioStreamPair(videoId: String, proxyUrl: String? = null): List<ResolvedStream> {
        val client = if (proxyUrl.isNullOrBlank()) fastProbeClient else buildClient(proxyUrl)
        val results = ArrayList<ResolvedStream>(2)
        val seen = HashSet<String>()
        val profiles = listOf(
            InnerTubeClientProfile.IOS,
            InnerTubeClientProfile.ANDROID_VR,
            InnerTubeClientProfile.ANDROID_MUSIC,
            InnerTubeClientProfile.TV_EMBEDDED
        )
        for (profile in profiles) {
            val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo = false, maxHeight = 0) ?: continue
            val normalized = found.copy(streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(found.streamUrl))
            if (!seen.add(normalized.streamUrl)) continue
            if (probeStreamReachable(normalized, client)) {
                results.add(normalized)
                if (results.size >= 2) return results
            }
        }
        if (results.isEmpty()) {
            raceResolveFromMirrors(client, videoId, wantVideo = false, maxHeight = 0)?.let { results.add(it) }
        }
        if (results.isEmpty()) {
            val ctx = appContext
            if (ctx != null) {
                SealYtDlpEngine.resolveAudioStreamFallback(ctx, videoId, proxyUrl)?.let { results.add(it) }
            }
        }
        return results
    }

    private fun raceResolveFromMirrors(
        client: OkHttpClient,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        val tasks = ArrayList<Callable<ResolvedStream>>()
        for (gw in pipedGateways.take(3)) {
            tasks.add(Callable {
                resolveViaPiped(client, gw, videoId, wantVideo, maxHeight)
                    ?: throw IllegalStateException("No Piped stream")
            })
        }
        for (gw in invidiousGateways.take(2)) {
            tasks.add(Callable {
                resolveViaInvidious(client, gw, videoId, wantVideo, maxHeight)
                    ?: throw IllegalStateException("No Invidious stream")
            })
        }
        return try {
            racePool.invokeAny(tasks, 6, TimeUnit.SECONDS)
        } catch (_: Exception) {
            null
        }
    }

    /** Quick bounded range probe to verify a candidate actually delivers real audio/video bytes (not 403/HTML). */
    fun probeStreamReachable(stream: ResolvedStream, client: OkHttpClient = fastProbeClient): Boolean {
        return try {
            val probeUrl = appendRangeQueryIfGoogleVideo(stream.streamUrl, 0L, 4095L)
            val reqBuilder = Request.Builder()
                .url(probeUrl)
                .header("User-Agent", stream.userAgent)
            if (!stream.streamUrl.contains("googlevideo.com", ignoreCase = true)) {
                reqBuilder.header("Range", "bytes=0-4095")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val mime = resp.header("Content-Type")?.lowercase().orEmpty()
                if (mime.startsWith("text/html") || mime.contains("json") || mime.contains("xml")) return false
                if (mime.contains("mpegurl") || stream.streamUrl.contains(".m3u8", ignoreCase = true)) {
                    val bodyStr = resp.body?.string().orEmpty()
                    return bodyStr.contains("#EXTM3U")
                }
                val bytes = resp.body?.bytes() ?: return false
                bytes.size >= 256 && !looksLikeHtmlOrJson(bytes)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun appendRangeQueryIfGoogleVideo(url: String, start: Long, end: Long): String {
        val clean = CorsRangeWebViewInterceptor.normalizeStreamUrl(url)
        if (!clean.contains("googlevideo.com/videoplayback", ignoreCase = true)) return clean
        val sep = if (clean.contains("?")) "&" else "?"
        return "${clean}${sep}range=$start-$end"
    }

    fun looksLikeHtmlOrJson(prefix: ByteArray): Boolean {
        if (prefix.isEmpty()) return true
        val head = String(prefix, 0, minOf(prefix.size, 64), Charsets.UTF_8).trimStart().lowercase()
        return head.startsWith("<!doctype") ||
            head.startsWith("<html") ||
            head.startsWith("<xml") ||
            head.startsWith("{\"error") ||
            head.startsWith("error:")
    }

    /**
     * Returns Piped-compatible `/streams/{videoId}` JSON for JS `window.ArmacoYouTubeV10.resolveBestAudioStream`.
     * Uses fast InnerTube resolution first so it responds in ~1s instead of blocking on dead Piped mirrors.
     */
    fun resolveYouTubeAudioStreamJson(videoId: String, proxyUrl: String? = null): String {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return "{}"
        val resolved = resolveAudioStream(cleanId, proxyUrl) ?: return "{}"
        val streamObj = JSONObject()
            .put("url", resolved.streamUrl)
            .put("mimeType", resolved.mimeType)
            .put("bitrate", 160_000)
        return JSONObject()
            .put("title", resolved.title)
            .put("uploader", resolved.author)
            .put("thumbnailUrl", "https://i.ytimg.com/vi/$cleanId/hqdefault.jpg")
            .put("gateway", resolved.gatewayName)
            .put("audioStreams", JSONArray().put(streamObj))
            .toString()
    }

    /** Pipeline A: Resolves the best available video stream. */
    fun resolveVideoStream(videoId: String, maxHeight: Int, proxyUrl: String? = null): ResolvedStream? {
        val client = buildClient(proxyUrl)
        val candidates = resolveStreamCandidates(videoId, wantVideo = true, maxHeight = maxHeight, proxyUrl = proxyUrl)
        for (candidate in candidates) {
            if (probeStreamReachable(candidate, client)) return candidate
        }
        return candidates.firstOrNull()
    }

    internal enum class InnerTubeClientProfile(
        val label: String,
        val clientName: String,
        val clientIdHeader: String,
        val clientVersion: String,
        val userAgent: String
    ) {
        IOS(
            label = "InnerTube iOS",
            clientName = "IOS",
            clientIdHeader = "5",
            clientVersion = "20.10.4",
            userAgent = UA_IOS_YT
        ),
        ANDROID_VR(
            label = "InnerTube VR",
            clientName = "ANDROID_VR",
            clientIdHeader = "28",
            clientVersion = "1.61.48",
            userAgent = UA_ANDROID_VR
        ),
        ANDROID_MUSIC(
            label = "InnerTube Music",
            clientName = "ANDROID_MUSIC",
            clientIdHeader = "21",
            clientVersion = "7.29.52",
            userAgent = UA_ANDROID_MUSIC
        ),
        TV_EMBEDDED(
            label = "InnerTube TV",
            clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientIdHeader = "85",
            clientVersion = "2.0",
            userAgent = UA_TV_EMBED
        )
    }

    private fun resolveViaInnerTubeClient(
        client: OkHttpClient,
        videoId: String,
        profile: InnerTubeClientProfile,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        return try {
            val clientObj = JSONObject()
                .put("clientName", profile.clientName)
                .put("clientVersion", profile.clientVersion)
                .put("hl", "en")
                .put("gl", "US")

            when (profile) {
                InnerTubeClientProfile.IOS -> {
                    clientObj.put("deviceMake", "Apple")
                        .put("deviceModel", "iPhone16,2")
                        .put("osName", "iPhone")
                        .put("osVersion", "18.3.2.22D82")
                }
                InnerTubeClientProfile.ANDROID_VR -> {
                    clientObj.put("deviceMake", "Oculus")
                        .put("deviceModel", "Quest 3")
                        .put("osName", "Android")
                        .put("osVersion", "12L")
                        .put("androidSdkVersion", 32)
                }
                InnerTubeClientProfile.ANDROID_MUSIC -> {
                    clientObj.put("osName", "Android")
                        .put("osVersion", "14")
                        .put("androidSdkVersion", 34)
                }
                InnerTubeClientProfile.TV_EMBEDDED -> {
                    clientObj.put("clientScreen", "EMBED")
                }
            }

            val tokenBundle = appContext?.let { PoTokenManager.getCached(it) }
            if (tokenBundle != null && tokenBundle.hasVisitorData) {
                clientObj.put("visitorData", tokenBundle.visitorData)
            }

            val contextObj = JSONObject().put("client", clientObj)
            if (profile == InnerTubeClientProfile.TV_EMBEDDED) {
                contextObj.put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
            }

            val payload = JSONObject()
                .put("videoId", videoId)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .put("context", contextObj)

            if (tokenBundle != null && tokenBundle.isFresh() && !tokenBundle.poToken.isNullOrBlank()) {
                payload.put(
                    "serviceIntegrityDimensions",
                    JSONObject().put("poToken", tokenBundle.poToken)
                )
            }

            val endpoint = if (profile == InnerTubeClientProfile.ANDROID_MUSIC) {
                "https://music.youtube.com/youtubei/v1/player?prettyPrint=false"
            } else {
                "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
            }

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientIdHeader)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .header("Origin", if (profile == InnerTubeClientProfile.ANDROID_MUSIC) "https://music.youtube.com" else "https://www.youtube.com")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (tokenBundle != null && tokenBundle.hasVisitorData) {
                reqBuilder.header("X-Goog-Visitor-Id", tokenBundle.visitorData!!)
            }
            val req = reqBuilder.build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                parseInnerTubePlayerResponse(body, profile.label, profile.userAgent, wantVideo, maxHeight)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Pure JSON parser for InnerTube /youtubei/v1/player responses (unit-tested directly). */
    fun parseInnerTubePlayerResponse(
        body: String,
        gatewayLabel: String,
        userAgent: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        return try {
            val json = JSONObject(body)
            val status = json.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
            if (status != "OK" && status.isNotEmpty()) return null
            val details = json.optJSONObject("videoDetails")
            val title = details?.optString("title")?.ifBlank { "YouTube Track" } ?: "YouTube Track"
            val author = details?.optString("author")?.ifBlank { "YouTube" } ?: "YouTube"
            val streamingData = json.optJSONObject("streamingData") ?: return null
            val hlsUrl = streamingData.optString("hlsManifestUrl").takeIf { it.startsWith("https://") }

            if (!wantVideo) {
                val adaptive = streamingData.optJSONArray("adaptiveFormats")
                var bestUrl: String? = null
                var bestMime = "audio/mp4"
                var bestLen = -1L
                var bestScore = -1
                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val fmt = adaptive.optJSONObject(i) ?: continue
                        val mime = fmt.optString("mimeType").lowercase()
                        if (!mime.startsWith("audio/")) continue
                        val url = fmt.optString("url")
                        if (!url.startsWith("https://")) continue
                        val bitrate = fmt.optInt("bitrate", 0)
                        val clen = fmt.optString("contentLength").toLongOrNull()
                            ?: CorsRangeWebViewInterceptor.extractClen(url)
                        val bonus = if (mime.contains("mp4") || mime.contains("m4a")) 500_000 else 0
                        val score = bitrate + bonus
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestMime = mime.substringBefore(';').ifBlank { "audio/mp4" }
                            bestLen = clen
                        }
                    }
                }
                if (bestUrl == null) {
                    val formats = streamingData.optJSONArray("formats")
                    if (formats != null && formats.length() > 0) {
                        val fmt = formats.optJSONObject(0)
                        val url = fmt?.optString("url").orEmpty()
                        if (url.startsWith("https://")) {
                            bestUrl = url
                            bestMime = "audio/mp4"
                            bestLen = fmt?.optString("contentLength")?.toLongOrNull()
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                }
                val finalUrl = bestUrl ?: hlsUrl ?: return null
                ResolvedStream(
                    streamUrl = finalUrl,
                    title = title,
                    author = author,
                    mimeType = if (bestUrl != null) bestMime else "application/vnd.apple.mpegurl",
                    gatewayName = gatewayLabel,
                    userAgent = userAgent,
                    contentLength = bestLen,
                    hlsManifestUrl = hlsUrl
                )
            } else {
                val formats = streamingData.optJSONArray("formats")
                var bestUrl: String? = null
                var bestLen = -1L
                var bestScore = -1
                val cap = if (maxHeight > 0) maxHeight else 1080
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val fmt = formats.optJSONObject(i) ?: continue
                        val url = fmt.optString("url")
                        if (!url.startsWith("https://")) continue
                        val height = fmt.optInt("height", 360)
                        if (height > cap) continue
                        val mime = fmt.optString("mimeType").lowercase()
                        val score = height * 10 + if (mime.contains("mp4")) 10_000 else 0
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestLen = fmt.optString("contentLength").toLongOrNull()
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                }
                val finalUrl = bestUrl ?: hlsUrl ?: return null
                ResolvedStream(
                    streamUrl = finalUrl,
                    title = title,
                    author = author,
                    mimeType = if (bestUrl != null) "video/mp4" else "application/vnd.apple.mpegurl",
                    gatewayName = gatewayLabel,
                    userAgent = userAgent,
                    contentLength = bestLen,
                    hlsManifestUrl = hlsUrl
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveViaPiped(
        client: OkHttpClient,
        gateway: String,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        return try {
            val req = Request.Builder()
                .url("$gateway/streams/$videoId")
                .header("User-Agent", "TigerBeatsStudio/10.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
                val title = json.optString("title").ifBlank { "YouTube Track" }
                val author = json.optString("uploader").ifBlank { "YouTube" }
                val hlsUrl = json.optString("hls").takeIf { it.startsWith("https://") }
                if (!wantVideo) {
                    val streams = json.optJSONArray("audioStreams") ?: return null
                    var bestUrl: String? = null
                    var bestMime = "audio/mp4"
                    var bestLen = -1L
                    var bestScore = -1
                    for (i in 0 until streams.length()) {
                        val s = streams.optJSONObject(i) ?: continue
                        val url = s.optString("url")
                        if (!url.startsWith("https://")) continue
                        val mime = s.optString("mimeType").lowercase()
                        val bitrate = s.optInt("bitrate", 0)
                        val bonus = if (mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac")) 500_000 else 0
                        val score = bitrate + bonus
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestMime = mime.substringBefore(';').ifBlank { "audio/mp4" }
                            bestLen = s.optLong("contentLength", -1L).takeIf { it > 0 }
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                    bestUrl?.let {
                        ResolvedStream(it, title, author, bestMime, "Piped Ad-Free", UA_CHROME_MOBILE, bestLen, hlsUrl)
                    }
                } else {
                    val streams = json.optJSONArray("videoStreams") ?: return null
                    var bestUrl: String? = null
                    var bestLen = -1L
                    var bestScore = -1
                    val cap = if (maxHeight > 0) maxHeight else 1080
                    for (i in 0 until streams.length()) {
                        val s = streams.optJSONObject(i) ?: continue
                        if (s.optBoolean("videoOnly", true)) continue
                        val url = s.optString("url")
                        if (!url.startsWith("https://")) continue
                        val height = s.optInt("height", 360)
                        if (height > cap) continue
                        val mime = s.optString("mimeType").lowercase()
                        val mp4Bonus = if (mime.contains("mp4")) 10_000 else 0
                        val score = height * 10 + mp4Bonus
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestLen = s.optLong("contentLength", -1L).takeIf { it > 0 }
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                    bestUrl?.let {
                        ResolvedStream(it, title, author, "video/mp4", "Piped Ad-Free", UA_CHROME_MOBILE, bestLen, hlsUrl)
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveViaInvidious(
        client: OkHttpClient,
        gateway: String,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        return try {
            val req = Request.Builder()
                .url("$gateway/api/v1/videos/$videoId?local=true")
                .header("User-Agent", "TigerBeatsStudio/10.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
                val title = json.optString("title").ifBlank { "YouTube Track" }
                val author = json.optString("author").ifBlank { "YouTube" }
                val hlsUrl = json.optString("hlsUrl").takeIf { it.startsWith("https://") }
                if (!wantVideo) {
                    val adaptive = json.optJSONArray("adaptiveFormats") ?: return null
                    var bestUrl: String? = null
                    var bestMime = "audio/mp4"
                    var bestLen = -1L
                    var bestScore = -1
                    for (i in 0 until adaptive.length()) {
                        val fmt = adaptive.optJSONObject(i) ?: continue
                        val type = fmt.optString("type").lowercase()
                        if (!type.startsWith("audio/")) continue
                        val rawUrl = fmt.optString("url")
                        val url = if (rawUrl.startsWith("/")) "$gateway$rawUrl" else rawUrl
                        if (!url.startsWith("https://")) continue
                        val bitrate = fmt.optString("bitrate").toIntOrNull() ?: 0
                        val bonus = if (type.contains("mp4") || type.contains("m4a")) 500_000 else 0
                        val score = bitrate + bonus
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestMime = type.substringBefore(';').ifBlank { "audio/mp4" }
                            bestLen = fmt.optString("clen").toLongOrNull()
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                    bestUrl?.let {
                        ResolvedStream(it, title, author, bestMime, "Invidious Ad-Free", UA_CHROME_MOBILE, bestLen, hlsUrl)
                    }
                } else {
                    val formats = json.optJSONArray("formatStreams") ?: return null
                    var bestUrl: String? = null
                    var bestLen = -1L
                    var bestScore = -1
                    val cap = if (maxHeight > 0) maxHeight else 1080
                    for (i in 0 until formats.length()) {
                        val fmt = formats.optJSONObject(i) ?: continue
                        val rawUrl = fmt.optString("url")
                        val url = if (rawUrl.startsWith("/")) "$gateway$rawUrl" else rawUrl
                        if (!url.startsWith("https://")) continue
                        val res = fmt.optString("resolution").replace("p", "").toIntOrNull() ?: 360
                        if (res > cap) continue
                        val type = fmt.optString("type").lowercase()
                        val score = res * 10 + if (type.contains("mp4")) 10_000 else 0
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = url
                            bestLen = CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                    bestUrl?.let {
                        ResolvedStream(it, title, author, "video/mp4", "Invidious Ad-Free", UA_CHROME_MOBILE, bestLen, hlsUrl)
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
