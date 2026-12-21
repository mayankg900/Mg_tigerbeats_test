package com.example

import android.content.Context
import okhttp3.Dispatcher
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
import java.util.concurrent.ExecutorCompletionService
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
    val hlsManifestUrl: String? = null,
    val pairedAudioUrl: String? = null,
    val pairedAudioContentLength: Long = -1L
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
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
    private const val UA_BROWSER =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val UA_IOS_YT =
        "com.google.ios.youtube/21.02.3 (iPhone17,1; U; CPU iOS 18_7 like Mac OS X;)"
    private const val UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 14; eureka-user Build/UP1A.231005.007) gzip"
    private const val UA_ANDROID_MUSIC =
        "com.google.android.apps.youtube.music/8.42.54 (Linux; U; Android 15) gzip"
    private const val UA_TV_EMBED =
        "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"

    private val pipedGateways = listOf(
        "https://api.piped.private.coffee",
        "https://api.piped.yt",
        "https://pipedapi.adminforge.de",
        "https://pipedapi.leptons.xyz"
    )

    private val invidiousGateways = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yt.chocolatemoo53.com"
    )

    private val cobaltGateways = listOf(
        "https://cobalt-backend.canine.tools",
        "https://cobalt.canine.tools"
    )

    private val mirrorRegistryLock = Any()
    @Volatile private var dynamicInvidiousGateways: List<String> = emptyList()
    @Volatile private var dynamicPipedGateways: List<String> = emptyList()
    @Volatile private var dynamicCobaltGateways: List<String> = emptyList()
    @Volatile private var lastMirrorRegistryFetchMs: Long = 0L
    @Volatile private var lastPipedRegistryFetchMs: Long = 0L
    @Volatile private var lastCobaltRegistryFetchMs: Long = 0L
    private const val MIRROR_REGISTRY_TTL_MS = 30L * 60L * 1000L

    private fun getActiveInvidiousGateways(client: OkHttpClient): List<String> {
        val now = System.currentTimeMillis()
        if (dynamicInvidiousGateways.isEmpty() || now - lastMirrorRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
            synchronized(mirrorRegistryLock) {
                if (dynamicInvidiousGateways.isEmpty() || now - lastMirrorRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
                    lastMirrorRegistryFetchMs = now
                    val discovered = fetchHealthyInvidiousInstances(client)
                    if (discovered.isNotEmpty()) {
                        dynamicInvidiousGateways = discovered
                    }
                }
            }
        }
        val merged = LinkedHashSet<String>()
        merged.addAll(dynamicInvidiousGateways)
        merged.addAll(invidiousGateways)
        return merged.toList()
    }

    private fun getActivePipedGateways(client: OkHttpClient): List<String> {
        val now = System.currentTimeMillis()
        if (dynamicPipedGateways.isEmpty() || now - lastPipedRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
            synchronized(mirrorRegistryLock) {
                if (dynamicPipedGateways.isEmpty() || now - lastPipedRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
                    lastPipedRegistryFetchMs = now
                    val discovered = fetchHealthyPipedInstances(client)
                    if (discovered.isNotEmpty()) {
                        dynamicPipedGateways = discovered
                    }
                }
            }
        }
        val merged = LinkedHashSet<String>()
        merged.addAll(dynamicPipedGateways)
        merged.addAll(pipedGateways)
        return merged.toList()
    }

    private fun getActiveCobaltGateways(client: OkHttpClient): List<String> {
        val now = System.currentTimeMillis()
        if (dynamicCobaltGateways.isEmpty() || now - lastCobaltRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
            synchronized(mirrorRegistryLock) {
                if (dynamicCobaltGateways.isEmpty() || now - lastCobaltRegistryFetchMs > MIRROR_REGISTRY_TTL_MS) {
                    lastCobaltRegistryFetchMs = now
                    val discovered = fetchHealthyCobaltInstances(client)
                    if (discovered.isNotEmpty()) {
                        dynamicCobaltGateways = discovered
                    }
                }
            }
        }
        val merged = LinkedHashSet<String>()
        merged.addAll(dynamicCobaltGateways)
        merged.addAll(cobaltGateways)
        return merged.toList()
    }

    private fun fetchHealthyPipedInstances(client: OkHttpClient): List<String> {
        return try {
            val req = Request.Builder()
                .url("https://piped-instances.kavin.rocks/")
                .header("User-Agent", UA_CHROME_MOBILE)
                .build()
            val fastClient = client.newBuilder()
                .connectTimeout(2000, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string() ?: return emptyList())
                val out = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val apiUrl = obj.optString("api_url").trim().removeSuffix("/")
                    if (apiUrl.startsWith("https://") && !apiUrl.contains(".onion")) {
                        out.add(apiUrl)
                        if (out.size >= 6) break
                    }
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchHealthyCobaltInstances(client: OkHttpClient): List<String> {
        val trackerUrls = listOf(
            "https://cobalt.directory/api/instances.json",
            "https://instances.cobalt.best/api/instances.json"
        )
        val fastClient = client.newBuilder()
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val ecs = ExecutorCompletionService<List<String>>(racePool)
        val futures = trackerUrls.map { trackerUrl ->
            ecs.submit(Callable {
                try {
                    val req = Request.Builder()
                        .url(trackerUrl)
                        .header("User-Agent", UA_CHROME_MOBILE)
                        .header("Accept", "application/json")
                        .build()
                    fastClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@Callable emptyList()
                        val body = resp.body?.string() ?: return@Callable emptyList()
                        parseCobaltInstancesJson(body)
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            })
        }
        val deadline = System.currentTimeMillis() + 2_800L
        var best: List<String> = emptyList()
        for (i in futures.indices) {
            val rem = (deadline - System.currentTimeMillis()).coerceAtLeast(100L)
            val completed = try {
                ecs.poll(rem, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val parsed = try { completed.get() } catch (_: Exception) { emptyList() }
            if (parsed.isNotEmpty()) {
                best = parsed
                break
            }
        }
        futures.forEach { it.cancel(true) }
        return best
    }

    /** Pure parser for community Cobalt instances.json tracker (selects online, no-auth, YouTube-capable HTTPS APIs sorted by score). */
    fun parseCobaltInstancesJson(jsonText: String): List<String> {
        return try {
            val trimmed = jsonText.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("instances") ?: return emptyList()
                else -> return emptyList()
            }
            val scored = ArrayList<Pair<Double, String>>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val online = obj.optBoolean("online", true)
                if (!online) continue
                val info = obj.optJSONObject("info")
                val requiresAuth = obj.optBoolean("auth", false) ||
                    (info?.optBoolean("auth", false) == true) ||
                    obj.optBoolean("turnstile", false)
                if (requiresAuth) continue

                val servicesObj = obj.optJSONObject("services")
                val servicesArr = obj.optJSONArray("services")
                val ytOk = when {
                    servicesObj != null -> servicesObj.optBoolean("youtube", false) ||
                        servicesObj.optString("youtube").equals("true", ignoreCase = true) ||
                        servicesObj.optString("youtube").equals("ok", ignoreCase = true)
                    servicesArr != null -> (0 until servicesArr.length()).any {
                        servicesArr.optString(it).equals("youtube", ignoreCase = true)
                    }
                    obj.has("youtube") -> obj.optBoolean("youtube", false)
                    else -> true
                }
                if (!ytOk) continue

                val rawApi = obj.optString("api").ifBlank { obj.optString("url") }.trim().removeSuffix("/")
                if (rawApi.isBlank()) continue
                val protocol = obj.optString("protocol").ifBlank { "https" }.lowercase()
                if (protocol != "https" && !rawApi.startsWith("https://")) continue
                val fullUrl = if (rawApi.startsWith("https://")) rawApi else "https://$rawApi"
                if (fullUrl.contains(".onion") || fullUrl.contains("localhost") || fullUrl.contains("127.0.0.1")) continue
                val score = obj.optDouble("score", 0.0)
                scored.add(score to fullUrl)
            }
            scored.sortedByDescending { it.first }
                .map { it.second }
                .distinct()
                .take(10)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchHealthyInvidiousInstances(client: OkHttpClient): List<String> {
        return try {
            val req = Request.Builder()
                .url("https://api.invidious.io/instances.json?sort_by=type,health")
                .header("User-Agent", UA_CHROME_MOBILE)
                .build()
            val fastClient = client.newBuilder()
                .connectTimeout(2000, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONArray(resp.body?.string() ?: return emptyList())
                val out = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    val info = pair.optJSONObject(1) ?: continue
                    if (info.optString("type") != "https") continue
                    if (!info.optBoolean("api", false)) continue
                    val uri = info.optString("uri").trim().removeSuffix("/")
                    if (uri.startsWith("https://") && !uri.contains(".onion") && !uri.contains(".i2p")) {
                        out.add(uri)
                        if (out.size >= 8) break
                    }
                }
                out
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private val ytIdRegex = Regex("(?:v=|youtu\\.be/|shorts/)([A-Za-z0-9_-]{11})")
    private val racePool = Executors.newCachedThreadPool()

    private data class CachedEntry<T>(val value: T, val expiresAtMs: Long)
    private val searchCacheLock = Any()
    private val searchCache = LinkedHashMap<String, CachedEntry<String>>(32, 0.75f, true)
    private val streamCacheLock = Any()
    private val streamPairCache = LinkedHashMap<String, CachedEntry<List<ResolvedStream>>>(24, 0.75f, true)
    private const val SEARCH_CACHE_TTL_MS = 5 * 60_000L
    private const val STREAM_CACHE_TTL_MS = 8 * 60_000L

    @Volatile
    private var lastYouTubeWarmupMs: Long = 0L

    fun invalidateStreamCache(videoId: String?) {
        if (videoId.isNullOrBlank()) return
        synchronized(streamCacheLock) {
            streamPairCache.remove(videoId)
        }
    }

    /**
     * Pre-resolves DNS and primes TLS connection pools for YouTube hosts on a background thread
     * so initial video navigation and API fetches start without cold-DNS stalls.
     */
    fun warmupYouTubeConnections() {
        val now = System.currentTimeMillis()
        if (now - lastYouTubeWarmupMs < 120_000L) return
        lastYouTubeWarmupMs = now
        val hosts = listOf(
            "m.youtube.com",
            "www.youtube.com",
            "youtubei.googleapis.com",
            "i.ytimg.com"
        )
        for (host in hosts) {
            try {
                java.net.InetAddress.getAllByName(host)
            } catch (_: Throwable) {}
        }
        val warmupUrls = listOf(
            "https://m.youtube.com/generate_204",
            "https://i.ytimg.com/generate_204"
        )
        for (url in warmupUrls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .head()
                    .header("User-Agent", UA_CHROME_MOBILE)
                    .build()
                fastProbeClient.newCall(req).execute().close()
            } catch (_: Throwable) {}
        }
    }

    val defaultClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 8
            }
        )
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

    /** Download client with generous 30s read timeout so proxied Cobalt/Invidious media tunnels never time out mid-stream. */
    fun buildDownloadClient(proxyUrl: String? = null): OkHttpClient {
        return buildClient(proxyUrl).newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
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

        val cacheKey = cleaned.lowercase()
        val now = System.currentTimeMillis()
        synchronized(searchCacheLock) {
            val cached = searchCache[cacheKey]
            if (cached != null && cached.expiresAtMs > now) {
                return cached.value
            }
        }

        fun cacheAndReturn(json: String): String {
            synchronized(searchCacheLock) {
                searchCache[cacheKey] = CachedEntry(json, System.currentTimeMillis() + SEARCH_CACHE_TTL_MS)
                while (searchCache.size > 24) {
                    val oldest = searchCache.keys.firstOrNull() ?: break
                    searchCache.remove(oldest)
                }
            }
            return json
        }

        // 1. Direct InnerTube WEB Search (fastest, full titles + uploader + duration + views)
        val innerTubeItems = searchViaInnerTube(cleaned)
        if (innerTubeItems.length() > 0) {
            return cacheAndReturn(JSONObject().put("items", innerTubeItems).put("gateway", "YouTube Direct").toString())
        }

        // 2. Direct YouTube Web ytInitialData HTML fallback
        val encoded = URLEncoder.encode(cleaned, "UTF-8")
        val htmlItems = searchViaYouTubeHtml(encoded)
        if (htmlItems.length() > 0) {
            return cacheAndReturn(JSONObject().put("items", htmlItems).put("gateway", "YouTube Web").toString())
        }

        // 3. Fast parallel race across top Piped & Invidious nodes (max 5s total)
        val mirrorResult = raceSearchMirrors(encoded)
        if (mirrorResult != null) {
            return cacheAndReturn(mirrorResult.toString())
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
                        val viewsText = extractRunsText(vr.optJSONObject("shortViewCountText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("viewCountText")) }
                        val publishedText = extractRunsText(vr.optJSONObject("publishedTimeText"))
                        val isLive = durSec == 0L && (vr.optJSONArray("badges")?.toString()?.contains("LIVE", ignoreCase = true) == true)
                        if (!isLive) {
                            out.put(
                                JSONObject()
                                    .put("url", "/watch?v=$vid")
                                    .put("videoId", vid)
                                    .put("title", title)
                                    .put("uploaderName", author)
                                    .put("duration", durSec)
                                    .put("viewsText", viewsText)
                                    .put("publishedText", publishedText)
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
                streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(item.streamUrl),
                pairedAudioUrl = item.pairedAudioUrl?.let { CorsRangeWebViewInterceptor.normalizeStreamUrl(it) }
            )
            val dedupeKey = "${clean.streamUrl}|${clean.pairedAudioUrl.orEmpty()}"
            if (seenUrls.add(dedupeKey)) {
                out.add(clean)
            }
        }

        // Fast direct InnerTube clients first, automatically prioritizing the last-working client on this device
        val defaultProfiles = if (wantVideo) {
            listOf(
                InnerTubeClientProfile.ANDROID_VR,
                InnerTubeClientProfile.IOS,
                InnerTubeClientProfile.WEB_EMBEDDED,
                InnerTubeClientProfile.MWEB,
                InnerTubeClientProfile.TV_SIMPLY,
                InnerTubeClientProfile.TV_EMBEDDED
            )
        } else {
            listOf(
                InnerTubeClientProfile.ANDROID_VR,
                InnerTubeClientProfile.IOS,
                InnerTubeClientProfile.WEB_EMBEDDED,
                InnerTubeClientProfile.MWEB,
                InnerTubeClientProfile.TV_SIMPLY,
                InnerTubeClientProfile.ANDROID_MUSIC,
                InnerTubeClientProfile.TV_EMBEDDED
            )
        }
        val innerTubeBucket = if (wantVideo) {
            ConversionPriorityMemory.BUCKET_INNERTUBE_VIDEO
        } else {
            ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO
        }
        val profiles = ConversionPriorityMemory.prioritize(appContext, innerTubeBucket, defaultProfiles) { it.name }

        // Pre-warm VisitorData once asynchronously only if missing (non-blocking for ANDROID_VR/IOS).
        appContext?.let { ctx ->
            val currentBundle = PoTokenManager.getCached(ctx)
            if (!currentBundle.hasVisitorData) {
                racePool.execute {
                    try {
                        PoTokenManager.fetchFreshVisitorData(client)?.takeIf { it.isNotBlank() }?.let { freshVis ->
                            PoTokenManager.save(ctx, poToken = null, visitorData = freshVis, source = "innertube_visitor")
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        fun appendFoundStream(found: ResolvedStream?) {
            if (found == null) return
            val hlsCandidate = if (wantVideo && !found.hlsManifestUrl.isNullOrBlank() &&
                found.streamUrl != found.hlsManifestUrl
            ) {
                found.copy(
                    streamUrl = found.hlsManifestUrl,
                    mimeType = "application/vnd.apple.mpegurl",
                    gatewayName = "${found.gatewayName} HLS",
                    pairedAudioUrl = null,
                    pairedAudioContentLength = -1L
                )
            } else {
                null
            }
            // For Auto/Best (<=0) or HD (>=720), prefer adaptive HD or HLS before 360p muxed
            if (wantVideo && (maxHeight <= 0 || maxHeight >= 720) && found.pairedAudioUrl == null && hlsCandidate != null) {
                addUnique(hlsCandidate)
                addUnique(found)
            } else {
                addUnique(found)
                addUnique(hlsCandidate)
            }
        }

        // Wave 1: First-responder parallel race across top 3 InnerTube clients (~0.4-1.5s).
        // Returns immediately as soon as a valid stream resolves instead of stalling on slower nodes.
        val wave1 = profiles.take(3)
        val wave1Ecs = ExecutorCompletionService<ResolvedStream?>(racePool)
        val wave1Futures = wave1.map { profile ->
            wave1Ecs.submit(Callable {
                resolveViaInnerTubeClient(client, videoId, profile, wantVideo, maxHeight)
            })
        }
        val wave1Deadline = System.currentTimeMillis() + 3_500L
        for (i in wave1Futures.indices) {
            val waitMs = if (out.isNotEmpty()) {
                // Once we have a stream, give any already-finished sibling at most 180ms as backup.
                minOf(180L, (wave1Deadline - System.currentTimeMillis()).coerceAtLeast(1L))
            } else {
                (wave1Deadline - System.currentTimeMillis()).coerceAtLeast(150L)
            }
            val completed = try {
                wave1Ecs.poll(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val found = try { completed.get() } catch (_: Exception) { null }
            appendFoundStream(found)
            if (out.size >= 2) break
        }
        wave1Futures.forEach { if (!it.isDone) it.cancel(true) }

        // Wave 2 (Zero-Login Failover): ONLY runs if Wave 1 returned zero streams.
        // Tightly capped (~4.5s total) across remaining InnerTube clients + Cobalt + live mirrors.
        if (out.isEmpty()) {
            val wave2Ecs = ExecutorCompletionService<List<ResolvedStream>>(racePool)
            val wave2Tasks = ArrayList<java.util.concurrent.Future<List<ResolvedStream>>>()
            for (profile in profiles.drop(3)) {
                wave2Tasks.add(wave2Ecs.submit(Callable {
                    listOfNotNull(resolveViaInnerTubeClient(client, videoId, profile, wantVideo, maxHeight))
                }))
            }
            wave2Tasks.add(wave2Ecs.submit(Callable {
                resolveAllFromCobalt(client, videoId, wantVideo, maxHeight)
            }))
            wave2Tasks.add(wave2Ecs.submit(Callable {
                resolveAllFromMirrors(client, videoId, wantVideo, maxHeight)
            }))
            val wave2Deadline = System.currentTimeMillis() + 4_500L
            for (i in wave2Tasks.indices) {
                val rem = (wave2Deadline - System.currentTimeMillis()).coerceAtLeast(150L)
                val completed = try {
                    wave2Ecs.poll(rem, TimeUnit.MILLISECONDS)
                } catch (_: Exception) {
                    null
                } ?: break
                val batch = try { completed.get() } catch (_: Exception) { emptyList() }
                for (item in batch) {
                    appendFoundStream(item)
                }
                if (out.size >= 2) break
            }
            wave2Tasks.forEach { if (!it.isDone) it.cancel(true) }
        }

        return out
    }

    /**
     * Pipeline B (Ad-Free Live Streaming):
     * Fast cached & parallel 6-tier smart unblock resolution that returns a verified playable audio stream.
     */
    fun resolveAudioStream(
        videoId: String,
        proxyUrl: String? = null,
        bypassCache: Boolean = false,
        fallbackTitle: String? = null,
        fallbackAuthor: String? = null
    ): ResolvedStream? {
        return resolveAudioStreamPair(videoId, proxyUrl, bypassCache, fallbackTitle, fallbackAuthor).firstOrNull()
    }

    /**
     * Appends `&pot=<gvsPoToken>` to `googlevideo.com/videoplayback` URLs when missing so Web/MWEB/TV
     * InnerTube streams pass GVS 403 checks cleanly.
     */
    fun appendPoTokenToGoogleVideoUrl(url: String, gvsPoToken: String?): String {
        val tok = gvsPoToken?.trim()?.takeIf { it.length >= 20 } ?: return url
        if (!url.contains("googlevideo.com/videoplayback", ignoreCase = true)) return url
        if (url.contains("&pot=", ignoreCase = true) || url.contains("?pot=", ignoreCase = true)) return url
        val sep = if (url.contains("?")) "&" else "?"
        val encoded = try {
            URLEncoder.encode(tok, "UTF-8")
        } catch (_: Exception) {
            tok
        }
        return "${url}${sep}pot=$encoded"
    }

    /**
     * Resolves up to 2 verified ad-free audio streams using a 6-tier smart unblock strategy:
     *  - Tier 0: Instant WebView Live Cache
     *  - Tier 1: Fast Parallel InnerTube Wave 1 (with automatic HLS manifest failover on 403)
     *  - Tier 2: Parallel Wave 2 (remaining InnerTube + Cobalt Zero-Login + Invidious IP-Proxy + Piped)
     *  - Tier 3: Live On-Demand BotGuard WAA PO Token minting + `&pot=` signed InnerTube retry
     *  - Tier 4: Real Chromium WebView Harvester (m.youtube.com/watch + youtube-nocookie embed failover)
     *  - Tier 5: Upgraded ARMAC-O Fast Engine (yt-dlp + WebView cookies + matched User-Agent)
     *  - Tier 6: Smart IP-Block Bypass Mirror (unblocked oEmbed + high-confidence Saavn/Audius CDN)
     */
    fun resolveAudioStreamPair(
        videoId: String,
        proxyUrl: String? = null,
        bypassCache: Boolean = false,
        fallbackTitle: String? = null,
        fallbackAuthor: String? = null
    ): List<ResolvedStream> {
        val now = System.currentTimeMillis()
        if (!bypassCache && proxyUrl.isNullOrBlank()) {
            synchronized(streamCacheLock) {
                val cached = streamPairCache[videoId]
                if (cached != null && cached.expiresAtMs > now && cached.value.isNotEmpty()) {
                    return cached.value
                }
            }
        }

        // Tier 0: Instant 0ms return if user already watched/opened this video in YouTubeActivity
        PoTokenManager.getCachedLiveStream(videoId, wantVideo = false)?.let { live ->
            if (probeStreamReachable(live, fastProbeClient)) {
                return listOf(live)
            }
        }

        val client = if (proxyUrl.isNullOrBlank()) fastProbeClient else buildClient(proxyUrl)
        val results = ArrayList<ResolvedStream>(2)
        val seen = HashSet<String>()
        var unverifiedFallback: ResolvedStream? = null

        fun probeWithHlsFallback(candidate: ResolvedStream): ResolvedStream? {
            if (probeStreamReachable(candidate, client)) return candidate
            val hls = candidate.hlsManifestUrl?.takeIf {
                it.startsWith("https://") && it != candidate.streamUrl
            }
            if (hls != null) {
                val hlsStream = candidate.copy(
                    streamUrl = hls,
                    mimeType = "application/vnd.apple.mpegurl",
                    gatewayName = "${candidate.gatewayName} HLS",
                    contentLength = -1L
                )
                if (probeStreamReachable(hlsStream, client)) return hlsStream
            }
            return null
        }

        val orderedAudioProfiles = ConversionPriorityMemory.prioritize(
            appContext,
            ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO,
            listOf(
                InnerTubeClientProfile.ANDROID_VR,
                InnerTubeClientProfile.IOS,
                InnerTubeClientProfile.WEB_EMBEDDED,
                InnerTubeClientProfile.TV_SIMPLY,
                InnerTubeClientProfile.ANDROID_MUSIC,
                InnerTubeClientProfile.MWEB,
                InnerTubeClientProfile.TV_EMBEDDED
            )
        ) { it.name }

        // Tier 1: Instant first-responder race across top 3 InnerTube clients (~0.5-1.5s)
        val wave1Ecs = ExecutorCompletionService<Triple<InnerTubeClientProfile, ResolvedStream, Boolean>?>(racePool)
        val wave1Futures = orderedAudioProfiles.take(3).map { profile ->
            wave1Ecs.submit(Callable {
                val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo = false, maxHeight = 0)
                    ?: return@Callable null
                val normalized = found.copy(streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(found.streamUrl))
                val verifiedStream = probeWithHlsFallback(normalized)
                if (verifiedStream != null) {
                    Triple(profile, verifiedStream, true)
                } else {
                    Triple(profile, normalized, false)
                }
            })
        }
        val wave1Deadline = System.currentTimeMillis() + 3_800L
        for (i in wave1Futures.indices) {
            val waitMs = if (results.isNotEmpty()) {
                minOf(150L, (wave1Deadline - System.currentTimeMillis()).coerceAtLeast(1L))
            } else {
                (wave1Deadline - System.currentTimeMillis()).coerceAtLeast(150L)
            }
            val completed = try {
                wave1Ecs.poll(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val triple = try { completed.get() } catch (_: Exception) { null } ?: continue
            val (profile, stream, verified) = triple
            if (unverifiedFallback == null) unverifiedFallback = stream
            if (verified && seen.add(stream.streamUrl)) {
                ConversionPriorityMemory.recordSuccess(
                    appContext,
                    ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO,
                    profile.name
                )
                results.add(stream)
                if (results.size >= 2) break
            }
        }
        wave1Futures.forEach { if (!it.isDone) it.cancel(true) }

        // Tier 2: Parallel Wave 2 — remaining InnerTube + Cobalt Zero-Login + Invidious IP-Proxy + Piped (~4.2s cap)
        if (results.isEmpty()) {
            val wave2Ecs = ExecutorCompletionService<Pair<String?, List<ResolvedStream>>>(racePool)
            val wave2Futures = ArrayList<java.util.concurrent.Future<Pair<String?, List<ResolvedStream>>>>()
            for (profile in orderedAudioProfiles.drop(3)) {
                wave2Futures.add(wave2Ecs.submit(Callable {
                    val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo = false, maxHeight = 0)
                        ?: return@Callable (profile.name to emptyList())
                    val normalized = found.copy(streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(found.streamUrl))
                    profile.name to listOf(normalized)
                }))
            }
            wave2Futures.add(wave2Ecs.submit(Callable {
                null to resolveAllFromCobalt(client, videoId, wantVideo = false, maxHeight = 0)
            }))
            wave2Futures.add(wave2Ecs.submit(Callable {
                null to resolveAllFromMirrors(client, videoId, wantVideo = false, maxHeight = 0)
            }))

            val wave2Deadline = System.currentTimeMillis() + 4_200L
            for (i in wave2Futures.indices) {
                val rem = (wave2Deadline - System.currentTimeMillis()).coerceAtLeast(150L)
                val completed = try {
                    wave2Ecs.poll(rem, TimeUnit.MILLISECONDS)
                } catch (_: Exception) {
                    null
                } ?: break
                val (profileName, streams) = try { completed.get() } catch (_: Exception) { (null to emptyList()) }
                for (st in streams) {
                    if (seen.add(st.streamUrl)) {
                        val verifiedStream = probeWithHlsFallback(st)
                        if (verifiedStream != null) {
                            if (profileName != null) {
                                ConversionPriorityMemory.recordSuccess(
                                    appContext,
                                    ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO,
                                    profileName
                                )
                            }
                            results.add(verifiedStream)
                            break
                        } else if (unverifiedFallback == null) {
                            unverifiedFallback = st
                        }
                    }
                }
                if (results.isNotEmpty()) break
            }
            wave2Futures.forEach { if (!it.isDone) it.cancel(true) }
        }

        // Tier 3: Live On-Demand BotGuard WAA PO Token Mint + PO-Token-Signed InnerTube Retry
        val ctx = appContext
        if (results.isEmpty() && ctx != null) {
            val minted = try {
                PoTokenManager.mintForVideoBlocking(ctx, client, videoId, timeoutMs = 7_500L)
            } catch (_: Throwable) {
                null
            }
            if (minted != null && minted.isFresh()) {
                val potProfiles = listOf(
                    InnerTubeClientProfile.MWEB,
                    InnerTubeClientProfile.WEB_EMBEDDED,
                    InnerTubeClientProfile.TV_SIMPLY
                )
                val potEcs = ExecutorCompletionService<Pair<InnerTubeClientProfile, ResolvedStream>?>(racePool)
                val potFutures = potProfiles.map { profile ->
                    potEcs.submit(Callable {
                        val found = resolveViaInnerTubeClient(client, videoId, profile, wantVideo = false, maxHeight = 0)
                            ?: return@Callable null
                        val normalized = found.copy(streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(found.streamUrl))
                        val verifiedStream = probeWithHlsFallback(normalized) ?: return@Callable null
                        profile to verifiedStream
                    })
                }
                val potDeadline = System.currentTimeMillis() + 3_500L
                for (i in potFutures.indices) {
                    val rem = (potDeadline - System.currentTimeMillis()).coerceAtLeast(150L)
                    val completed = try { potEcs.poll(rem, TimeUnit.MILLISECONDS) } catch (_: Exception) { null } ?: break
                    val pair = try { completed.get() } catch (_: Exception) { null } ?: continue
                    if (seen.add(pair.second.streamUrl)) {
                        ConversionPriorityMemory.recordSuccess(
                            appContext,
                            ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO,
                            pair.first.name
                        )
                        results.add(pair.second)
                        break
                    }
                }
                potFutures.forEach { if (!it.isDone) it.cancel(true) }
            }
        }

        // Tier 4 & Tier 6 Smart Race: When direct YouTube clients are blocked on this IP,
        // race real Chromium WebView Harvester (Tier 4) in parallel with Smart Ad-Free Mirror (Tier 6)
        // so playback unblocks fast instead of hanging serially for 25s!
        if (results.isEmpty() && ctx != null) {
            val recoveryEcs = ExecutorCompletionService<Pair<Int, ResolvedStream?>>(racePool)
            val recoveryFutures = listOf(
                recoveryEcs.submit(Callable {
                    val wv = PoTokenManager.resolveStreamViaWebViewBlocking(
                        context = ctx,
                        videoId = videoId,
                        wantVideo = false,
                        timeoutMs = 9_500L
                    )
                    val ok = if (wv != null) probeWithHlsFallback(wv) else null
                    4 to ok
                }),
                recoveryEcs.submit(Callable {
                    val mirror = SmartAdFreeMirrorResolver.resolveExactAudioMirror(
                        videoId = videoId,
                        rawTitle = fallbackTitle,
                        rawArtist = fallbackAuthor,
                        client = client
                    )
                    6 to mirror
                })
            )
            var mirrorBackup: ResolvedStream? = null
            val recDeadline = System.currentTimeMillis() + 9_800L
            for (i in recoveryFutures.indices) {
                val rem = if (mirrorBackup != null) {
                    // If Smart Mirror already resolved, give WebView at most 2.2s to return native YouTube audio first
                    minOf(2_200L, (recDeadline - System.currentTimeMillis()).coerceAtLeast(100L))
                } else {
                    (recDeadline - System.currentTimeMillis()).coerceAtLeast(150L)
                }
                val completed = try { recoveryEcs.poll(rem, TimeUnit.MILLISECONDS) } catch (_: Exception) { null } ?: break
                val (tier, stream) = try { completed.get() } catch (_: Exception) { (0 to null) }
                if (stream != null) {
                    if (tier == 4) {
                        results.add(stream)
                        if (mirrorBackup != null) results.add(mirrorBackup)
                        break
                    } else if (tier == 6) {
                        mirrorBackup = stream
                    }
                }
            }
            recoveryFutures.forEach { if (!it.isDone) it.cancel(true) }
            if (results.isEmpty() && mirrorBackup != null) {
                results.add(mirrorBackup)
            }
        }

        // Tier 5: Upgraded ARMAC-O Fast Engine (yt-dlp + WebView Cookies + PO Token + matched UA)
        if (results.isEmpty() && ctx != null) {
            SealYtDlpEngine.resolveAudioStreamFallback(ctx, videoId, proxyUrl)?.let { results.add(it) }
        }

        // Tier 6 fallback when appContext wasn't bound (e.g., pure JVM tests)
        if (results.isEmpty() && ctx == null) {
            SmartAdFreeMirrorResolver.resolveExactAudioMirror(
                videoId = videoId,
                rawTitle = fallbackTitle,
                rawArtist = fallbackAuthor,
                client = client
            )?.let { results.add(it) }
        }

        if (results.isEmpty() && unverifiedFallback != null) {
            results.add(unverifiedFallback)
        }

        if (results.isNotEmpty() && proxyUrl.isNullOrBlank()) {
            synchronized(streamCacheLock) {
                streamPairCache[videoId] = CachedEntry(results.toList(), System.currentTimeMillis() + STREAM_CACHE_TTL_MS)
                while (streamPairCache.size > 20) {
                    val oldest = streamPairCache.keys.firstOrNull() ?: break
                    streamPairCache.remove(oldest)
                }
            }
        }
        return results
    }

    /**
     * Queries live zero-auth community Cobalt API v10 instances in parallel with a tight cap.
     */
    private fun resolveAllFromCobalt(
        client: OkHttpClient,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): List<ResolvedStream> {
        val nodes = getActiveCobaltGateways(client).take(4)
        if (nodes.isEmpty()) return emptyList()
        val ecs = ExecutorCompletionService<ResolvedStream?>(racePool)
        val futures = nodes.map { gw ->
            ecs.submit(Callable {
                resolveViaCobalt(client, gw, videoId, wantVideo, maxHeight)
            })
        }
        val out = ArrayList<ResolvedStream>()
        val deadline = System.currentTimeMillis() + 4_200L
        for (i in futures.indices) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(150L)
            val completed = try {
                ecs.poll(remaining, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val stream = try { completed.get() } catch (_: Exception) { null }
            if (stream != null) {
                out.add(stream)
                if (out.size >= 2) break
            }
        }
        futures.forEach { if (!it.isDone) it.cancel(true) }
        return out
    }

    /**
     * Builds an official Cobalt v10/v11 API `POST /` JSON request payload supporting
     * 360p–2160p/max video quality, automatic H.264 (<=1080p) / VP9 (>1080p) codec selection,
     * `youtubeBetterAudio`, and `localProcessing: "preferred"` so HD streams can be muxed on-device.
     */
    fun buildCobaltRequestPayload(
        url: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): JSONObject {
        val payload = JSONObject()
            .put("url", url)
            .put("downloadMode", if (wantVideo) "auto" else "audio")
            .put("filenameStyle", "pretty")
            .put("localProcessing", "preferred")
        if (!wantVideo) {
            payload.put("audioFormat", "best")
            payload.put("audioBitrate", "320")
            payload.put("youtubeBetterAudio", true)
        } else {
            val q = when {
                maxHeight <= 0 -> "max"
                maxHeight <= 360 -> "360"
                maxHeight <= 480 -> "480"
                maxHeight <= 720 -> "720"
                maxHeight <= 1080 -> "1080"
                maxHeight <= 1440 -> "1440"
                else -> "2160"
            }
            payload.put("videoQuality", q)
            payload.put("youtubeVideoCodec", if (maxHeight > 1080) "vp9" else "h264")
            payload.put("youtubeVideoContainer", "mp4")
        }
        return payload
    }

    /**
     * Pure JSON parser for Cobalt v10/v11 API stream responses:
     * - `tunnel` / `redirect`: direct media stream URL
     * - `local-processing` (`merge` / `remux` / `audio` / `proxy` / `mute`): single or paired
     *   video+audio tunnel URLs ready for on-device FFmpeg stream-copy muxing
     * - `picker`: selects audio stream or first playable video item
     */
    fun parseCobaltStreamResponse(
        body: String,
        fallbackTitle: String,
        wantVideo: Boolean
    ): ResolvedStream? {
        return try {
            val json = JSONObject(body)
            val status = json.optString("status").trim().lowercase()
            when (status) {
                "tunnel", "redirect" -> {
                    val url = json.optString("url").trim()
                    if (!url.startsWith("https://")) return null
                    val rawFilename = json.optString("filename").trim()
                    val cleanTitle = rawFilename
                        .substringBeforeLast('.')
                        .replace('_', ' ')
                        .trim()
                        .ifBlank { fallbackTitle }
                    val ext = rawFilename.substringAfterLast('.', "").lowercase()
                    val mime = when {
                        wantVideo -> "video/mp4"
                        ext == "mp3" -> "audio/mpeg"
                        ext == "opus" || ext == "ogg" -> "audio/ogg"
                        ext == "webm" -> "audio/webm"
                        ext == "wav" -> "audio/wav"
                        else -> "audio/mp4"
                    }
                    ResolvedStream(
                        streamUrl = url,
                        title = cleanTitle,
                        author = "YouTube",
                        mimeType = mime,
                        gatewayName = "Cobalt Zero-Login Tunnel",
                        userAgent = UA_CHROME_MOBILE,
                        contentLength = -1L
                    )
                }
                "local-processing" -> {
                    val tunnelsArr = json.optJSONArray("tunnel") ?: return null
                    val tunnels = ArrayList<String>()
                    for (i in 0 until tunnelsArr.length()) {
                        val u = tunnelsArr.optString(i).trim()
                        if (u.startsWith("https://")) tunnels.add(u)
                    }
                    if (tunnels.isEmpty()) return null
                    val lpType = json.optString("type").trim().lowercase()
                    val outputObj = json.optJSONObject("output")
                    val metaObj = outputObj?.optJSONObject("metadata")
                    val rawFilename = outputObj?.optString("filename").orEmpty().trim()
                    val metaTitle = metaObj?.optString("title").orEmpty().trim()
                    val metaAuthor = metaObj?.optString("artist").orEmpty()
                        .ifBlank { metaObj?.optString("author").orEmpty() }
                        .trim()
                        .ifBlank { "YouTube" }
                    val cleanTitle = metaTitle.ifBlank {
                        rawFilename.substringBeforeLast('.').replace('_', ' ').trim()
                    }.ifBlank { fallbackTitle }
                    val outputMime = outputObj?.optString("type").orEmpty().trim().lowercase()

                    if (wantVideo && lpType == "merge" && tunnels.size >= 2) {
                        ResolvedStream(
                            streamUrl = tunnels[0],
                            title = cleanTitle,
                            author = metaAuthor,
                            mimeType = outputMime.ifBlank { "video/mp4" },
                            gatewayName = "Cobalt Local-Merge Tunnel",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = -1L,
                            pairedAudioUrl = tunnels[1]
                        )
                    } else {
                        val chosenUrl = if (!wantVideo && lpType == "merge" && tunnels.size >= 2) {
                            tunnels[1]
                        } else {
                            tunnels[0]
                        }
                        val ext = rawFilename.substringAfterLast('.', "").lowercase()
                        val mime = when {
                            outputMime.isNotBlank() && (wantVideo == outputMime.startsWith("video/")) -> outputMime
                            wantVideo -> "video/mp4"
                            ext == "mp3" -> "audio/mpeg"
                            ext == "opus" || ext == "ogg" -> "audio/ogg"
                            ext == "webm" -> "audio/webm"
                            ext == "wav" -> "audio/wav"
                            else -> "audio/mp4"
                        }
                        ResolvedStream(
                            streamUrl = chosenUrl,
                            title = cleanTitle,
                            author = metaAuthor,
                            mimeType = mime,
                            gatewayName = "Cobalt Local-Processing Tunnel",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = -1L
                        )
                    }
                }
                "picker" -> {
                    if (!wantVideo) {
                        val pickerAudio = json.optString("audio").trim()
                        if (pickerAudio.startsWith("https://")) {
                            val rawName = json.optString("audioFilename").trim()
                            val cleanTitle = rawName.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { fallbackTitle }
                            return ResolvedStream(
                                streamUrl = pickerAudio,
                                title = cleanTitle,
                                author = "YouTube",
                                mimeType = "audio/mp4",
                                gatewayName = "Cobalt Zero-Login Picker",
                                userAgent = UA_CHROME_MOBILE,
                                contentLength = -1L
                            )
                        }
                    }
                    val items = json.optJSONArray("picker") ?: return null
                    var pickedUrl: String? = null
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val u = item.optString("url").trim()
                        if (!u.startsWith("https://")) continue
                        val itemType = item.optString("type").lowercase()
                        if (wantVideo && itemType == "video") {
                            pickedUrl = u
                            break
                        }
                        if (pickedUrl == null) pickedUrl = u
                    }
                    pickedUrl?.let { u ->
                        ResolvedStream(
                            streamUrl = u,
                            title = fallbackTitle,
                            author = "YouTube",
                            mimeType = if (wantVideo) "video/mp4" else "audio/mp4",
                            gatewayName = "Cobalt Zero-Login Picker",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = -1L
                        )
                    }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveViaCobalt(
        client: OkHttpClient,
        gateway: String,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): ResolvedStream? {
        return try {
            val payload = buildCobaltRequestPayload(
                url = "https://www.youtube.com/watch?v=$videoId",
                wantVideo = wantVideo,
                maxHeight = maxHeight
            )
            val req = Request.Builder()
                .url("${gateway.removeSuffix("/")}/")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", UA_CHROME_MOBILE)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val probeClient = client.newBuilder()
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(4500, TimeUnit.MILLISECONDS)
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bodyStr = resp.body?.string() ?: return null
                parseCobaltStreamResponse(bodyStr, fallbackTitle = "YouTube Track", wantVideo = wantVideo)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Queries live healthy Invidious and Piped API instances in parallel with a tight first-responder cap.
     */
    private fun resolveAllFromMirrors(
        client: OkHttpClient,
        videoId: String,
        wantVideo: Boolean,
        maxHeight: Int
    ): List<ResolvedStream> {
        val activeInvidious = getActiveInvidiousGateways(client).take(4)
        val activePiped = getActivePipedGateways(client).take(3)
        val ecs = ExecutorCompletionService<ResolvedStream?>(racePool)
        val futures = ArrayList<java.util.concurrent.Future<ResolvedStream?>>()
        for (gw in activeInvidious) {
            futures.add(ecs.submit(Callable {
                resolveViaInvidious(client, gw, videoId, wantVideo, maxHeight)
            }))
        }
        for (gw in activePiped) {
            futures.add(ecs.submit(Callable {
                resolveViaPiped(client, gw, videoId, wantVideo, maxHeight)
            }))
        }
        val out = ArrayList<ResolvedStream>()
        val deadline = System.currentTimeMillis() + 4_000L
        for (i in futures.indices) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(150L)
            val completed = try {
                ecs.poll(remaining, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } ?: break
            val stream = try { completed.get() } catch (_: Exception) { null }
            if (stream != null) {
                out.add(stream)
                if (out.size >= 2) break
            }
        }
        futures.forEach { if (!it.isDone) it.cancel(true) }
        return out
    }

    /** Quick bounded range probe to verify a candidate actually delivers real audio/video bytes (not 403/HTML). */
    fun probeStreamReachable(stream: ResolvedStream, client: OkHttpClient = fastProbeClient): Boolean {
        return try {
            val isGoogleVideo = stream.streamUrl.contains("googlevideo.com", ignoreCase = true)
            val probeUrl = appendRangeQueryIfGoogleVideo(stream.streamUrl, 0L, 4095L)
            val reqBuilder = Request.Builder()
                .url(probeUrl)
                .header("User-Agent", stream.userAgent)
                .header("Accept", "*/*")
            if (isGoogleVideo && stream.userAgent.contains("Mozilla/5.0", ignoreCase = true)) {
                reqBuilder.header("Origin", "https://www.youtube.com")
                reqBuilder.header("Referer", "https://www.youtube.com/")
                PoTokenManager.getYouTubeCookieHeader()?.let { cookie ->
                    reqBuilder.header("Cookie", cookie)
                }
            }
            if (!isGoogleVideo) {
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
     * Returns Piped-compatible `/streams/{videoId}` JSON for JS `window.ArmacoYouTube.resolveBestAudioStream`.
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
        val userAgent: String,
        val acceptsWebPoToken: Boolean
    ) {
        ANDROID_VR(
            label = "InnerTube VR",
            clientName = "ANDROID_VR",
            clientIdHeader = "28",
            clientVersion = "1.71.26",
            userAgent = UA_ANDROID_VR,
            acceptsWebPoToken = false
        ),
        WEB_EMBEDDED(
            label = "InnerTube Embed",
            clientName = "WEB_EMBEDDED_PLAYER",
            clientIdHeader = "56",
            clientVersion = "1.20260401.01.00",
            userAgent = UA_CHROME_MOBILE,
            acceptsWebPoToken = true
        ),
        TV_SIMPLY(
            label = "InnerTube TV",
            clientName = "TVHTML5",
            clientIdHeader = "7",
            clientVersion = "7.20260401.12.00",
            userAgent = UA_TV_EMBED,
            acceptsWebPoToken = true
        ),
        IOS(
            label = "InnerTube iOS",
            clientName = "IOS",
            clientIdHeader = "5",
            clientVersion = "21.02.3",
            userAgent = UA_IOS_YT,
            acceptsWebPoToken = false
        ),
        ANDROID_MUSIC(
            label = "InnerTube Music",
            clientName = "ANDROID_MUSIC",
            clientIdHeader = "21",
            clientVersion = "8.42.54",
            userAgent = UA_ANDROID_MUSIC,
            acceptsWebPoToken = false
        ),
        TV_EMBEDDED(
            label = "InnerTube TV Embed",
            clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientIdHeader = "85",
            clientVersion = "2.0",
            userAgent = UA_TV_EMBED,
            acceptsWebPoToken = true
        ),
        MWEB(
            label = "InnerTube Mobile Web",
            clientName = "MWEB",
            clientIdHeader = "2",
            clientVersion = "2.20260401.01.00",
            userAgent = UA_CHROME_MOBILE,
            acceptsWebPoToken = true
        ),
        WEB_CREATOR(
            label = "InnerTube Creator",
            clientName = "WEB_CREATOR",
            clientIdHeader = "62",
            clientVersion = "1.20260401.00.00",
            userAgent = UA_BROWSER,
            acceptsWebPoToken = true
        )
    }

    /** Maps a ResolvedStream gateway label back to its canonical InnerTubeClientProfile name for priority memory. */
    internal fun profileIdFromGatewayName(gatewayName: String): String? {
        val clean = gatewayName.trim()
        if (clean.isEmpty()) return null
        // Match longest label first so "InnerTube TV Embed" doesn't collide with "InnerTube TV".
        return InnerTubeClientProfile.values()
            .sortedByDescending { it.label.length }
            .firstOrNull { clean.startsWith(it.label, ignoreCase = true) }
            ?.name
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
                        .put("deviceModel", "iPhone17,1")
                        .put("osName", "iPhone")
                        .put("osVersion", "18.7.0.22H12")
                }
                InnerTubeClientProfile.ANDROID_VR -> {
                    clientObj.put("deviceMake", "Oculus")
                        .put("deviceModel", "Quest 3")
                        .put("osName", "Android")
                        .put("osVersion", "14")
                        .put("androidSdkVersion", 34)
                }
                InnerTubeClientProfile.ANDROID_MUSIC -> {
                    clientObj.put("osName", "Android")
                        .put("osVersion", "15")
                        .put("androidSdkVersion", 35)
                }
                InnerTubeClientProfile.WEB_EMBEDDED,
                InnerTubeClientProfile.TV_EMBEDDED -> {
                    clientObj.put("clientScreen", "EMBED")
                }
                InnerTubeClientProfile.TV_SIMPLY,
                InnerTubeClientProfile.MWEB,
                InnerTubeClientProfile.WEB_CREATOR -> {
                    clientObj.put("clientScreen", "WATCH")
                }
            }

            var tokenBundle = appContext?.let { PoTokenManager.getCached(it) }
            if (profile.acceptsWebPoToken && (tokenBundle == null || !tokenBundle.hasVisitorData)) {
                val freshVis = PoTokenManager.fetchFreshVisitorData(defaultClient)
                if (!freshVis.isNullOrBlank()) {
                    appContext?.let { ctx ->
                        PoTokenManager.save(ctx, poToken = null, visitorData = freshVis, source = "innertube_visitor")
                        tokenBundle = PoTokenManager.getCached(ctx)
                    }
                }
            }
            // Only attach Web visitorData to Web-family InnerTube clients; mismatched Web visitorData triggers 403/LOGIN_REQUIRED on native VR/iOS clients.
            val visitorId = if (profile.acceptsWebPoToken) tokenBundle?.visitorData?.takeIf { it.isNotBlank() } else null
            if (visitorId != null) {
                clientObj.put("visitorData", visitorId)
            }

            val contextObj = JSONObject().put("client", clientObj)
            if (profile == InnerTubeClientProfile.TV_EMBEDDED || profile == InnerTubeClientProfile.WEB_EMBEDDED) {
                contextObj.put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
            }

            val payload = JSONObject()
                .put("videoId", videoId)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .put("context", contextObj)

            // Only attach Web BotGuard PO Token to Web-family InnerTube clients; native Android/iOS clients reject Web PO tokens with 403.
            val activePot = tokenBundle?.playerPoToken?.takeIf { it.isNotBlank() } ?: tokenBundle?.poToken
            if (profile.acceptsWebPoToken && tokenBundle != null && tokenBundle.isFresh() && !activePot.isNullOrBlank()) {
                payload.put(
                    "serviceIntegrityDimensions",
                    JSONObject().put("poToken", activePot)
                )
            }

            val endpoint = when (profile) {
                InnerTubeClientProfile.ANDROID_MUSIC -> "https://music.youtube.com/youtubei/v1/player?prettyPrint=false"
                InnerTubeClientProfile.ANDROID_VR,
                InnerTubeClientProfile.IOS -> "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"
                else -> "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
            }

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientIdHeader)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (profile.acceptsWebPoToken) {
                reqBuilder.header("Origin", "https://www.youtube.com")
            } else if (profile == InnerTubeClientProfile.ANDROID_MUSIC) {
                reqBuilder.header("Origin", "https://music.youtube.com")
            }
            if (visitorId != null) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorId)
            }
            if (profile.acceptsWebPoToken) {
                PoTokenManager.getYouTubeCookieHeader()?.let { cookie ->
                    reqBuilder.header("Cookie", cookie)
                }
            }
            val req = reqBuilder.build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val parsed = parseInnerTubePlayerResponse(body, profile.label, profile.userAgent, wantVideo, maxHeight)
                    ?: return null
                // Inject `&pot=<gvsPoToken>` onto Web-family googlevideo URLs so GVS never returns 403
                val gvsPot = if (profile.acceptsWebPoToken && tokenBundle != null && tokenBundle.isFresh()) {
                    tokenBundle.poToken?.takeIf { it.length >= 20 } ?: activePot
                } else {
                    null
                }
                if (gvsPot != null) {
                    parsed.copy(
                        streamUrl = appendPoTokenToGoogleVideoUrl(parsed.streamUrl, gvsPot),
                        pairedAudioUrl = parsed.pairedAudioUrl?.let { appendPoTokenToGoogleVideoUrl(it, gvsPot) }
                    )
                } else {
                    parsed
                }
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
                val cap = if (maxHeight > 0) maxHeight else Int.MAX_VALUE
                val formats = streamingData.optJSONArray("formats")
                var bestMuxUrl: String? = null
                var bestMuxHeight = 0
                var bestMuxLen = -1L
                var bestMuxScore = Long.MIN_VALUE
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val fmt = formats.optJSONObject(i) ?: continue
                        val url = fmt.optString("url")
                        if (!url.startsWith("https://")) continue
                        val height = fmt.optInt("height", 360).coerceAtLeast(144)
                        val mime = fmt.optString("mimeType").lowercase()
                        val mp4Bonus = if (mime.contains("mp4")) 20_000L else 0L
                        val score = if (height <= cap) {
                            1_000_000L + height * 100L + mp4Bonus
                        } else {
                            500_000L - (height - cap) * 100L + mp4Bonus
                        }
                        if (score > bestMuxScore) {
                            bestMuxScore = score
                            bestMuxUrl = url
                            bestMuxHeight = height
                            bestMuxLen = fmt.optString("contentLength").toLongOrNull()
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                }

                // Also inspect adaptiveFormats (video-only + audio-only) so HD MP4 works even when YouTube omits muxed formats
                val adaptive = streamingData.optJSONArray("adaptiveFormats")
                var bestAdaptiveVidUrl: String? = null
                var bestAdaptiveVidHeight = 0
                var bestAdaptiveVidLen = -1L
                var bestAdaptiveVidScore = Long.MIN_VALUE
                var bestAdaptiveAudUrl: String? = null
                var bestAdaptiveAudLen = -1L
                var bestAdaptiveAudScore = -1
                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val fmt = adaptive.optJSONObject(i) ?: continue
                        val url = fmt.optString("url")
                        if (!url.startsWith("https://")) continue
                        val mime = fmt.optString("mimeType").lowercase()
                        if (mime.startsWith("video/")) {
                            val height = fmt.optInt("height", 0)
                            if (height <= 0) continue
                            val mp4Bonus = if (mime.contains("mp4")) 25_000L else 0L
                            val avcBonus = if (mime.contains("avc1")) 15_000L else 0L
                            val score = if (height <= cap) {
                                1_000_000L + height * 100L + mp4Bonus + avcBonus
                            } else {
                                500_000L - (height - cap) * 100L + mp4Bonus + avcBonus
                            }
                            if (score > bestAdaptiveVidScore) {
                                bestAdaptiveVidScore = score
                                bestAdaptiveVidUrl = url
                                bestAdaptiveVidHeight = height
                                bestAdaptiveVidLen = fmt.optString("contentLength").toLongOrNull()
                                    ?: CorsRangeWebViewInterceptor.extractClen(url)
                            }
                        } else if (mime.startsWith("audio/")) {
                            val bitrate = fmt.optInt("bitrate", 0)
                            val bonus = if (mime.contains("mp4") || mime.contains("m4a")) 500_000 else 0
                            val score = bitrate + bonus
                            if (score > bestAdaptiveAudScore) {
                                bestAdaptiveAudScore = score
                                bestAdaptiveAudUrl = url
                                bestAdaptiveAudLen = fmt.optString("contentLength").toLongOrNull()
                                    ?: CorsRangeWebViewInterceptor.extractClen(url)
                            }
                        }
                    }
                }

                val hasAdaptivePair = bestAdaptiveVidUrl != null && bestAdaptiveAudUrl != null
                val preferAdaptive = hasAdaptivePair && (
                    bestMuxUrl == null ||
                        ((maxHeight <= 0 || maxHeight >= 720) && bestAdaptiveVidHeight > bestMuxHeight)
                    )

                when {
                    preferAdaptive -> ResolvedStream(
                        streamUrl = bestAdaptiveVidUrl,
                        title = title,
                        author = author,
                        mimeType = "video/mp4",
                        gatewayName = "$gatewayLabel Adaptive HD",
                        userAgent = userAgent,
                        contentLength = bestAdaptiveVidLen,
                        hlsManifestUrl = hlsUrl,
                        pairedAudioUrl = bestAdaptiveAudUrl,
                        pairedAudioContentLength = bestAdaptiveAudLen
                    )
                    bestMuxUrl != null -> ResolvedStream(
                        streamUrl = bestMuxUrl,
                        title = title,
                        author = author,
                        mimeType = "video/mp4",
                        gatewayName = gatewayLabel,
                        userAgent = userAgent,
                        contentLength = bestMuxLen,
                        hlsManifestUrl = hlsUrl
                    )
                    hlsUrl != null -> ResolvedStream(
                        streamUrl = hlsUrl,
                        title = title,
                        author = author,
                        mimeType = "application/vnd.apple.mpegurl",
                        gatewayName = "$gatewayLabel HLS",
                        userAgent = userAgent,
                        contentLength = -1L,
                        hlsManifestUrl = hlsUrl
                    )
                    else -> null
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
                val audioStreams = json.optJSONArray("audioStreams")
                var bestAudioUrl: String? = null
                var bestAudioMime = "audio/mp4"
                var bestAudioLen = -1L
                var bestAudioScore = -1
                if (audioStreams != null) {
                    for (i in 0 until audioStreams.length()) {
                        val s = audioStreams.optJSONObject(i) ?: continue
                        val url = s.optString("url")
                        if (!url.startsWith("https://")) continue
                        val mime = s.optString("mimeType").lowercase()
                        val bitrate = s.optInt("bitrate", 0)
                        val bonus = if (mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac")) 500_000 else 0
                        val score = bitrate + bonus
                        if (score > bestAudioScore) {
                            bestAudioScore = score
                            bestAudioUrl = url
                            bestAudioMime = mime.substringBefore(';').ifBlank { "audio/mp4" }
                            bestAudioLen = s.optLong("contentLength", -1L).takeIf { it > 0 }
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                }
                if (!wantVideo) {
                    val finalUrl = bestAudioUrl ?: hlsUrl ?: return null
                    ResolvedStream(
                        streamUrl = finalUrl,
                        title = title,
                        author = author,
                        mimeType = if (bestAudioUrl != null) bestAudioMime else "application/vnd.apple.mpegurl",
                        gatewayName = "Piped Ad-Free",
                        userAgent = UA_CHROME_MOBILE,
                        contentLength = bestAudioLen,
                        hlsManifestUrl = hlsUrl
                    )
                } else {
                    val streams = json.optJSONArray("videoStreams")
                    val cap = if (maxHeight > 0) maxHeight else Int.MAX_VALUE
                    var bestMuxUrl: String? = null
                    var bestMuxHeight = 0
                    var bestMuxLen = -1L
                    var bestMuxScore = Long.MIN_VALUE
                    var bestVidOnlyUrl: String? = null
                    var bestVidOnlyHeight = 0
                    var bestVidOnlyLen = -1L
                    var bestVidOnlyScore = Long.MIN_VALUE
                    if (streams != null) {
                        for (i in 0 until streams.length()) {
                            val s = streams.optJSONObject(i) ?: continue
                            val url = s.optString("url")
                            if (!url.startsWith("https://")) continue
                            val height = s.optInt("height", 360).coerceAtLeast(144)
                            val mime = s.optString("mimeType").lowercase()
                            val mp4Bonus = if (mime.contains("mp4")) 20_000L else 0L
                            val score = if (height <= cap) {
                                1_000_000L + height * 100L + mp4Bonus
                            } else {
                                500_000L - (height - cap) * 100L + mp4Bonus
                            }
                            val len = s.optLong("contentLength", -1L).takeIf { it > 0 }
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                            if (s.optBoolean("videoOnly", true)) {
                                if (score > bestVidOnlyScore) {
                                    bestVidOnlyScore = score
                                    bestVidOnlyUrl = url
                                    bestVidOnlyHeight = height
                                    bestVidOnlyLen = len
                                }
                            } else {
                                if (score > bestMuxScore) {
                                    bestMuxScore = score
                                    bestMuxUrl = url
                                    bestMuxHeight = height
                                    bestMuxLen = len
                                }
                            }
                        }
                    }
                    val hasAdaptive = bestVidOnlyUrl != null && bestAudioUrl != null
                    val preferAdaptive = hasAdaptive && (
                        bestMuxUrl == null ||
                            ((maxHeight <= 0 || maxHeight >= 720) && bestVidOnlyHeight > bestMuxHeight)
                        )
                    when {
                        preferAdaptive -> ResolvedStream(
                            streamUrl = bestVidOnlyUrl,
                            title = title,
                            author = author,
                            mimeType = "video/mp4",
                            gatewayName = "Piped Adaptive HD",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = bestVidOnlyLen,
                            hlsManifestUrl = hlsUrl,
                            pairedAudioUrl = bestAudioUrl,
                            pairedAudioContentLength = bestAudioLen
                        )
                        bestMuxUrl != null -> ResolvedStream(
                            streamUrl = bestMuxUrl,
                            title = title,
                            author = author,
                            mimeType = "video/mp4",
                            gatewayName = "Piped Ad-Free",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = bestMuxLen,
                            hlsManifestUrl = hlsUrl
                        )
                        hlsUrl != null -> ResolvedStream(
                            streamUrl = hlsUrl,
                            title = title,
                            author = author,
                            mimeType = "application/vnd.apple.mpegurl",
                            gatewayName = "Piped HLS",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = -1L,
                            hlsManifestUrl = hlsUrl
                        )
                        else -> null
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
                val bodyStr = resp.body?.string() ?: return null
                if (!bodyStr.trimStart().startsWith("{")) return null
                val json = JSONObject(bodyStr)
                if (json.has("error")) return null
                val title = json.optString("title").ifBlank { "YouTube Track" }
                val author = json.optString("author").ifBlank { "YouTube" }
                val hlsUrl = json.optString("hlsUrl").takeIf { it.startsWith("https://") }
                val adaptive = json.optJSONArray("adaptiveFormats")
                var bestAudioUrl: String? = null
                var bestAudioMime = "audio/mp4"
                var bestAudioLen = -1L
                var bestAudioScore = -1
                if (adaptive != null) {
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
                        if (score > bestAudioScore) {
                            bestAudioScore = score
                            bestAudioUrl = url
                            bestAudioMime = type.substringBefore(';').ifBlank { "audio/mp4" }
                            bestAudioLen = fmt.optString("clen").toLongOrNull()
                                ?: CorsRangeWebViewInterceptor.extractClen(url)
                        }
                    }
                }
                if (!wantVideo) {
                    val finalUrl = bestAudioUrl ?: hlsUrl ?: return null
                    ResolvedStream(
                        streamUrl = finalUrl,
                        title = title,
                        author = author,
                        mimeType = if (bestAudioUrl != null) bestAudioMime else "application/vnd.apple.mpegurl",
                        gatewayName = "Invidious Ad-Free",
                        userAgent = UA_CHROME_MOBILE,
                        contentLength = bestAudioLen,
                        hlsManifestUrl = hlsUrl
                    )
                } else {
                    val cap = if (maxHeight > 0) maxHeight else Int.MAX_VALUE
                    val formats = json.optJSONArray("formatStreams")
                    var bestMuxUrl: String? = null
                    var bestMuxHeight = 0
                    var bestMuxLen = -1L
                    var bestMuxScore = Long.MIN_VALUE
                    if (formats != null) {
                        for (i in 0 until formats.length()) {
                            val fmt = formats.optJSONObject(i) ?: continue
                            val rawUrl = fmt.optString("url")
                            val url = if (rawUrl.startsWith("/")) "$gateway$rawUrl" else rawUrl
                            if (!url.startsWith("https://")) continue
                            val res = fmt.optString("resolution").replace("p", "").toIntOrNull() ?: 360
                            val type = fmt.optString("type").lowercase()
                            val mp4Bonus = if (type.contains("mp4")) 20_000L else 0L
                            val score = if (res <= cap) {
                                1_000_000L + res * 100L + mp4Bonus
                            } else {
                                500_000L - (res - cap) * 100L + mp4Bonus
                            }
                            if (score > bestMuxScore) {
                                bestMuxScore = score
                                bestMuxUrl = url
                                bestMuxHeight = res
                                bestMuxLen = CorsRangeWebViewInterceptor.extractClen(url)
                            }
                        }
                    }
                    var bestAdaptiveVidUrl: String? = null
                    var bestAdaptiveVidHeight = 0
                    var bestAdaptiveVidLen = -1L
                    var bestAdaptiveVidScore = Long.MIN_VALUE
                    if (adaptive != null) {
                        for (i in 0 until adaptive.length()) {
                            val fmt = adaptive.optJSONObject(i) ?: continue
                            val type = fmt.optString("type").lowercase()
                            if (!type.startsWith("video/")) continue
                            val rawUrl = fmt.optString("url")
                            val url = if (rawUrl.startsWith("/")) "$gateway$rawUrl" else rawUrl
                            if (!url.startsWith("https://")) continue
                            val res = fmt.optString("resolution").replace("p", "").toIntOrNull() ?: 0
                            if (res <= 0) continue
                            val mp4Bonus = if (type.contains("mp4")) 25_000L else 0L
                            val score = if (res <= cap) {
                                1_000_000L + res * 100L + mp4Bonus
                            } else {
                                500_000L - (res - cap) * 100L + mp4Bonus
                            }
                            if (score > bestAdaptiveVidScore) {
                                bestAdaptiveVidScore = score
                                bestAdaptiveVidUrl = url
                                bestAdaptiveVidHeight = res
                                bestAdaptiveVidLen = fmt.optString("clen").toLongOrNull()
                                    ?: CorsRangeWebViewInterceptor.extractClen(url)
                            }
                        }
                    }
                    val hasAdaptive = bestAdaptiveVidUrl != null && bestAudioUrl != null
                    val preferAdaptive = hasAdaptive && (
                        bestMuxUrl == null ||
                            ((maxHeight <= 0 || maxHeight >= 720) && bestAdaptiveVidHeight > bestMuxHeight)
                        )
                    when {
                        preferAdaptive -> ResolvedStream(
                            streamUrl = bestAdaptiveVidUrl,
                            title = title,
                            author = author,
                            mimeType = "video/mp4",
                            gatewayName = "Invidious Adaptive HD",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = bestAdaptiveVidLen,
                            hlsManifestUrl = hlsUrl,
                            pairedAudioUrl = bestAudioUrl,
                            pairedAudioContentLength = bestAudioLen
                        )
                        bestMuxUrl != null -> ResolvedStream(
                            streamUrl = bestMuxUrl,
                            title = title,
                            author = author,
                            mimeType = "video/mp4",
                            gatewayName = "Invidious Ad-Free",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = bestMuxLen,
                            hlsManifestUrl = hlsUrl
                        )
                        hlsUrl != null -> ResolvedStream(
                            streamUrl = hlsUrl,
                            title = title,
                            author = author,
                            mimeType = "application/vnd.apple.mpegurl",
                            gatewayName = "Invidious HLS",
                            userAgent = UA_CHROME_MOBILE,
                            contentLength = -1L,
                            hlsManifestUrl = hlsUrl
                        )
                        else -> null
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
