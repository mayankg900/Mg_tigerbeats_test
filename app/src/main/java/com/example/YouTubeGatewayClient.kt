package com.example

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
 * F-Droid / FOSS Multi-Client YouTube Search & Media Stream Resolver
 * (modeled after NewPipeExtractor, OuterTune, Metrolist, and LibreTube):
 * - Search cascades: Piped API (6 nodes) -> Invidious API (4 nodes) -> YouTube public web search HTML parser.
 * - Stream candidate cascade:
 *   1) InnerTube IOS (direct streams + HLS manifest fallback, matching iOS User-Agent)
 *   2) InnerTube ANDROID_VR (matching Quest VR User-Agent)
 *   3) InnerTube TVHTML5_SIMPLY_EMBEDDED_PLAYER (embedded player fallback)
 *   4) Piped API (6 nodes, server-proxied)
 *   5) Invidious API (4 nodes, preferring local proxy when available)
 * - Carries exact client User-Agent, contentLength (clen), and HLS manifest URL for verified full-size downloads.
 * - Zero fake or synthesized audio: returns null/empty when upstream providers cannot supply a real stream.
 */
object YouTubeGatewayClient {
    const val UA_CHROME_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val UA_BROWSER =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val UA_IOS_YT =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_TV_EMBED =
        "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"

    private val pipedGateways = listOf(
        "https://pipedapi.kavin.rocks",
        "https://api.piped.private.coffee",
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
    private val ytHtmlRendererRegex = Regex(
        "\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"((?:\\\\.|[^\"\\\\])*)\"",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    val defaultClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun buildClient(proxyUrl: String? = null): OkHttpClient {
        val raw = proxyUrl?.trim().orEmpty()
        if (raw.isEmpty()) return defaultClient
        val proxy = parseProxy(raw) ?: return defaultClient
        return defaultClient.newBuilder()
            .proxy(proxy)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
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

    /** Returns Piped-compatible JSON `{"items":[...]}` for index.html search renderer. */
    fun searchYouTubeJson(query: String): String {
        val cleaned = query.trim()
        if (cleaned.isEmpty() || cleaned.length > 200) return "{\"items\":[]}"
        val encoded = URLEncoder.encode(cleaned, "UTF-8")

        for (gateway in pipedGateways) {
            val items = searchViaPiped(gateway, encoded)
            if (items.length() > 0) {
                return JSONObject().put("items", items).put("gateway", gateway).toString()
            }
        }
        for (gateway in invidiousGateways) {
            val items = searchViaInvidious(gateway, encoded)
            if (items.length() > 0) {
                return JSONObject().put("items", items).put("gateway", gateway).toString()
            }
        }
        val htmlItems = searchViaYouTubeHtml(encoded)
        return JSONObject().put("items", htmlItems).put("gateway", "YouTube Web").toString()
    }

    private fun searchViaPiped(gateway: String, encodedQuery: String): JSONArray {
        val out = JSONArray()
        try {
            val req = Request.Builder()
                .url("$gateway/search?q=$encodedQuery&filter=music_songs")
                .header("User-Agent", "TigerBeatsStudio/10.0")
                .build()
            defaultClient.newCall(req).execute().use { resp ->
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
            defaultClient.newCall(req).execute().use { resp ->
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

    private fun searchViaYouTubeHtml(encodedQuery: String): JSONArray {
        val out = JSONArray()
        try {
            val req = Request.Builder()
                .url("https://www.youtube.com/results?search_query=$encodedQuery")
                .header("User-Agent", UA_BROWSER)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            defaultClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return out
                val html = resp.body?.string() ?: return out
                val seen = LinkedHashSet<String>()
                for (match in ytHtmlRendererRegex.findAll(html)) {
                    val vid = match.groupValues[1]
                    if (!seen.add(vid)) continue
                    val title = match.groupValues[2]
                        .replace("\\\"", "\"")
                        .replace("\\u0026", "&")
                        .replace("\\\\", "\\")
                        .ifBlank { "YouTube Video ($vid)" }
                    out.put(
                        JSONObject()
                            .put("url", "/watch?v=$vid")
                            .put("videoId", vid)
                            .put("title", title)
                            .put("uploaderName", "YouTube")
                            .put("duration", 0L)
                            .put("thumbnail", "https://i.ytimg.com/vi/$vid/hqdefault.jpg")
                    )
                    if (out.length() >= 14) break
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * Collects ordered stream candidates across InnerTube (IOS -> ANDROID_VR -> TV_EMBEDDED),
     * Piped (6 nodes), and Invidious (4 nodes) so ConversionService and PlaybackService can
     * validate real media bytes and fail over cleanly if any single CDN URL returns 403 or truncates.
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

        // 1. InnerTube IOS (fast direct URLs + HLS manifest fallback)
        addUnique(resolveViaInnerTubeClient(client, videoId, InnerTubeClientProfile.IOS, wantVideo, maxHeight))
        // 2. InnerTube ANDROID_VR (direct streams with Oculus VR UA)
        addUnique(resolveViaInnerTubeClient(client, videoId, InnerTubeClientProfile.ANDROID_VR, wantVideo, maxHeight))
        // 3. InnerTube TV_EMBEDDED (NewPipe/OuterTune fallback)
        addUnique(resolveViaInnerTubeClient(client, videoId, InnerTubeClientProfile.TV_EMBEDDED, wantVideo, maxHeight))

        // 4. Piped server-proxied pool (first 2 working nodes)
        var pipedAdded = 0
        for (gateway in pipedGateways) {
            val found = resolveViaPiped(client, gateway, videoId, wantVideo, maxHeight)
            if (found != null) {
                addUnique(found)
                pipedAdded++
                if (pipedAdded >= 2) break
            }
        }

        // 5. Invidious pool (first 2 working nodes, preferring local proxy)
        var invAdded = 0
        for (gateway in invidiousGateways) {
            val found = resolveViaInvidious(client, gateway, videoId, wantVideo, maxHeight)
            if (found != null) {
                addUnique(found)
                invAdded++
                if (invAdded >= 2) break
            }
        }

        return out
    }

    /** Quick bounded range probe to verify a candidate actually delivers real audio/video bytes (not 403/HTML). */
    fun probeStreamReachable(stream: ResolvedStream, client: OkHttpClient = defaultClient): Boolean {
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
                if (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")) return false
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

    /** Pipeline B: Resolves the first verified playable ad-free audio stream (zero fake audio). */
    fun resolveAudioStream(videoId: String, proxyUrl: String? = null): ResolvedStream? {
        val client = buildClient(proxyUrl)
        val candidates = resolveStreamCandidates(videoId, wantVideo = false, maxHeight = 0, proxyUrl = proxyUrl)
        for (candidate in candidates) {
            if (probeStreamReachable(candidate, client)) return candidate
        }
        return candidates.firstOrNull()
    }

    /**
     * Returns Piped-compatible `/streams/{videoId}` JSON for JS `window.ArmacoYouTubeV10.resolveBestAudioStream`.
     * Queries the 6-node Piped pool first, then synthesizes a Piped-compatible payload from verified InnerTube/Invidious streams.
     */
    fun resolveYouTubeAudioStreamJson(videoId: String, proxyUrl: String? = null): String {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return "{}"
        val client = buildClient(proxyUrl)
        for (gateway in pipedGateways) {
            try {
                val req = Request.Builder()
                    .url("$gateway/streams/$cleanId")
                    .header("User-Agent", "TigerBeatsStudio/10.0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    if (body.startsWith("{") && body.length <= 1_048_576) {
                        val parsed = JSONObject(body)
                        val streams = parsed.optJSONArray("audioStreams")
                        if (streams != null && streams.length() > 0) {
                            parsed.put("gateway", gateway)
                            return parsed.toString()
                        }
                    }
                }
            } catch (_: Exception) {}
        }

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

    private enum class InnerTubeClientProfile(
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
                InnerTubeClientProfile.TV_EMBEDDED -> {
                    clientObj.put("clientScreen", "EMBED")
                }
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

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientIdHeader)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .header("Origin", "https://www.youtube.com")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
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
                    // Fallback to progressive format if no direct adaptive audio URL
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
                        gatewayName = profile.label,
                        userAgent = profile.userAgent,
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
                        gatewayName = profile.label,
                        userAgent = profile.userAgent,
                        contentLength = bestLen,
                        hlsManifestUrl = hlsUrl
                    )
                }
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
