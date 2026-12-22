package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * On-Device YouTube Proof-of-Origin (PO Token: GVS + Player) & VisitorData Manager.
 *
 * Harvests & stores BOTH:
 *  - `gvsPoToken` (`mweb.gvs+` / `web.gvs+`) from `googlevideo.com/videoplayback?pot=...`
 *  - `playerPoToken` (`mweb.player+`) from `/youtubei/v1/player` `serviceIntegrityDimensions.poToken`
 *  - matching `visitorData` from the exact same WebView session (never cross-session mismatched!)
 *
 * Also supports manual/Intent overrides (`gvs_po_token`, `player_po_token`, `visitor_data`)
 * and exports live YouTube cookies (or user `filesDir/youtube_cookies.txt`) for yt-dlp.
 */
object PoTokenManager {
    private const val PREFS = "tigerbeats_po_token_store"
    private const val KEY_PO_TOKEN = "po_token"
    private const val KEY_PLAYER_PO_TOKEN = "player_po_token"
    private const val KEY_VISITOR_DATA = "visitor_data"
    private const val KEY_SOURCE = "source"
    private const val KEY_UPDATED_AT = "updated_at_ms"
    private const val KEY_MANUAL = "is_manual"

    private const val TOKEN_TTL_MS = 45L * 60L * 1000L // 45 min (fresh BotGuard WebPO session window)
    private const val LIVE_STREAM_TTL_MS = 25L * 60L * 1000L // 25 minutes
    private val mintInFlight = AtomicBoolean(false)
    private val harvesterInFlight = AtomicBoolean(false)
    private val cookieFlushExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tb-cookie-flush").apply { isDaemon = true }
    }

    private data class SniffedVideoStreams(
        var audioUrl: String? = null,
        var audioMime: String = "audio/mp4",
        var videoUrl: String? = null,
        var title: String = "YouTube Track",
        var userAgent: String = YouTubeGatewayClient.UA_CHROME_MOBILE,
        var updatedAtMs: Long = System.currentTimeMillis()
    )

    private val sniffCacheLock = Any()
    private val sniffedStreamsByVideoId = LinkedHashMap<String, SniffedVideoStreams>(20, 0.75f, true)

    /**
     * Caches Chromium-intercepted, BotGuard-approved googlevideo stream URLs by videoId
     * so converting a video played in YouTubeActivity succeeds instantly with zero bot-checks.
     */
    fun rememberSniffedStream(
        videoId: String?,
        rawUrl: String?,
        streamType: String?,
        title: String? = null,
        userAgent: String = YouTubeGatewayClient.UA_CHROME_MOBILE
    ) {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return
        if (rawUrl.isNullOrBlank() || !rawUrl.startsWith("https://")) return
        val normalized = CorsRangeWebViewInterceptor.normalizeStreamUrl(rawUrl)
        val lower = normalized.lowercase()
        val typeLower = streamType.orEmpty().lowercase()
        val isAudio = typeLower.contains("audio") ||
            lower.contains("mime=audio") ||
            lower.contains("itag=140") || lower.contains("itag=251") ||
            lower.contains("itag=139") || lower.contains("itag=250") || lower.contains("itag=249")
        val isVideo = !isAudio && (
            typeLower.contains("video") || typeLower.contains("mp4") ||
                lower.contains("mime=video") ||
                lower.contains("itag=18") || lower.contains("itag=22") ||
                lower.contains("itag=137") || lower.contains("itag=136") || lower.contains("itag=135")
            )
        if (!isAudio && !isVideo) return

        val cleanTitle = title?.trim()
            ?.removeSuffix(" - YouTube")
            ?.takeIf { it.isNotBlank() && !it.equals("YouTube", ignoreCase = true) }

        synchronized(sniffCacheLock) {
            val entry = sniffedStreamsByVideoId.getOrPut(cleanId) { SniffedVideoStreams() }
            entry.updatedAtMs = System.currentTimeMillis()
            entry.userAgent = userAgent
            if (cleanTitle != null) entry.title = cleanTitle
            if (isAudio) {
                // Prefer MP4/AAC (itag=140) over WebM when both are sniffed
                if (entry.audioUrl == null || lower.contains("mime=audio%2fmp4") || lower.contains("mime=audio/mp4") || lower.contains("itag=140")) {
                    entry.audioUrl = normalized
                    entry.audioMime = if (lower.contains("webm")) "audio/webm" else "audio/mp4"
                }
            } else if (isVideo) {
                if (entry.videoUrl == null || lower.contains("mime=video%2fmp4") || lower.contains("mime=video/mp4")) {
                    entry.videoUrl = normalized
                }
            }
            while (sniffedStreamsByVideoId.size > 20) {
                val oldest = sniffedStreamsByVideoId.keys.firstOrNull() ?: break
                sniffedStreamsByVideoId.remove(oldest)
            }
        }
    }

    /** Returns a fresh cached Chromium-sniffed ResolvedStream for [videoId] if available. */
    fun getCachedLiveStream(videoId: String?, wantVideo: Boolean): ResolvedStream? {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return null
        val now = System.currentTimeMillis()
        synchronized(sniffCacheLock) {
            val entry = sniffedStreamsByVideoId[cleanId] ?: return null
            if (now - entry.updatedAtMs > LIVE_STREAM_TTL_MS) {
                sniffedStreamsByVideoId.remove(cleanId)
                return null
            }
            val aud = entry.audioUrl
            val vid = entry.videoUrl
            return if (!wantVideo) {
                val url = aud ?: vid ?: return null
                ResolvedStream(
                    streamUrl = url,
                    title = entry.title,
                    author = "YouTube",
                    mimeType = if (aud != null) entry.audioMime else "video/mp4",
                    gatewayName = "WebView Live Cache",
                    userAgent = entry.userAgent,
                    contentLength = CorsRangeWebViewInterceptor.extractClen(url)
                )
            } else {
                when {
                    vid != null && aud != null -> ResolvedStream(
                        streamUrl = vid,
                        title = entry.title,
                        author = "YouTube",
                        mimeType = "video/mp4",
                        gatewayName = "WebView Live Cache HD",
                        userAgent = entry.userAgent,
                        contentLength = CorsRangeWebViewInterceptor.extractClen(vid),
                        pairedAudioUrl = aud,
                        pairedAudioContentLength = CorsRangeWebViewInterceptor.extractClen(aud)
                    )
                    vid != null -> ResolvedStream(
                        streamUrl = vid,
                        title = entry.title,
                        author = "YouTube",
                        mimeType = "video/mp4",
                        gatewayName = "WebView Live Cache",
                        userAgent = entry.userAgent,
                        contentLength = CorsRangeWebViewInterceptor.extractClen(vid)
                    )
                    else -> null
                }
            }
        }
    }

    data class TokenBundle(
        val poToken: String?,
        val visitorData: String?,
        val source: String,
        val updatedAtMs: Long,
        val isManual: Boolean,
        val playerPoToken: String? = null
    ) {
        val hasGvsToken: Boolean get() = !poToken.isNullOrBlank() && poToken.length >= 20
        val hasPlayerToken: Boolean get() = !playerPoToken.isNullOrBlank() && playerPoToken.length >= 20
        val hasPoToken: Boolean get() = hasGvsToken || hasPlayerToken
        val hasVisitorData: Boolean get() = !visitorData.isNullOrBlank() && visitorData.length >= 8
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean {
            if (!hasPoToken) return false
            if (isManual) return true
            return updatedAtMs > 0L && (nowMs - updatedAtMs) in 0L..TOKEN_TTL_MS
        }
    }

    fun getCached(context: Context): TokenBundle {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val legacyPrefs = context.applicationContext.getSharedPreferences(ConversionService.PREFS_NAME, Context.MODE_PRIVATE)
        val gvs = p.getString(KEY_PO_TOKEN, null)?.takeIf { it.isNotBlank() }
            ?: legacyPrefs.getString("gvs_po_token", null)?.takeIf { it.isNotBlank() }
        val player = p.getString(KEY_PLAYER_PO_TOKEN, null)?.takeIf { it.isNotBlank() }
            ?: legacyPrefs.getString("player_po_token", null)?.takeIf { it.isNotBlank() }
        val vis = p.getString(KEY_VISITOR_DATA, null)?.takeIf { it.isNotBlank() }
            ?: legacyPrefs.getString("visitor_data", null)?.takeIf { it.isNotBlank() }
        return TokenBundle(
            poToken = gvs,
            visitorData = vis,
            source = p.getString(KEY_SOURCE, "none") ?: "none",
            updatedAtMs = p.getLong(KEY_UPDATED_AT, 0L),
            isManual = p.getBoolean(KEY_MANUAL, false),
            playerPoToken = player
        )
    }

    fun save(
        context: Context,
        poToken: String?,
        visitorData: String?,
        source: String,
        isManual: Boolean = false,
        playerPoToken: String? = null
    ) {
        val cleanGvs = poToken?.trim()?.takeIf { it.length >= 20 }
        val cleanPlayer = playerPoToken?.trim()?.takeIf { it.length >= 20 }
        val cleanVis = visitorData?.trim()?.takeIf { it.length >= 8 }
        if (cleanGvs == null && cleanPlayer == null && cleanVis == null) return

        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (cleanGvs != null) {
            editor.putString(KEY_PO_TOKEN, cleanGvs)
        }
        if (cleanPlayer != null) {
            editor.putString(KEY_PLAYER_PO_TOKEN, cleanPlayer)
        }
        if (cleanGvs != null || cleanPlayer != null) {
            editor.putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            editor.putString(KEY_SOURCE, source)
            editor.putBoolean(KEY_MANUAL, isManual)
        }
        if (cleanVis != null) {
            editor.putString(KEY_VISITOR_DATA, cleanVis)
        }
        editor.apply()

        // Mirror into ConversionService prefs for full cross-compatibility
        val convEditor = context.applicationContext
            .getSharedPreferences(ConversionService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        if (cleanGvs != null) convEditor.putString("gvs_po_token", cleanGvs)
        if (cleanPlayer != null) convEditor.putString("player_po_token", cleanPlayer)
        if (cleanVis != null) convEditor.putString("visitor_data", cleanVis)
        convEditor.apply()
    }

    /** Merges optional per-request Intent PO Token overrides on top of cached tokens. */
    fun mergeOverrides(
        base: TokenBundle?,
        reqGvsToken: String?,
        reqPlayerToken: String?,
        reqVisitorData: String?
    ): TokenBundle? {
        val gvs = reqGvsToken?.trim()?.takeIf { it.length >= 20 } ?: base?.poToken
        val player = reqPlayerToken?.trim()?.takeIf { it.length >= 20 } ?: base?.playerPoToken
        val vis = reqVisitorData?.trim()?.takeIf { it.length >= 8 } ?: base?.visitorData
        val hasOverride = !reqGvsToken.isNullOrBlank() || !reqPlayerToken.isNullOrBlank() || !reqVisitorData.isNullOrBlank()
        if (!hasOverride) return base
        return TokenBundle(
            poToken = gvs,
            visitorData = vis,
            source = "request_override",
            updatedAtMs = System.currentTimeMillis(),
            isManual = true,
            playerPoToken = player
        )
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        context.applicationContext.getSharedPreferences(ConversionService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("gvs_po_token")
            .remove("player_po_token")
            .remove("visitor_data")
            .apply()
    }

    /** Clears a stale/poisoned auto-minted PO Token after HTTP 403 while preserving manual user tokens and VisitorData. */
    fun invalidateAutoToken(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_MANUAL, false)) return
        prefs.edit()
            .remove(KEY_PO_TOKEN)
            .remove(KEY_PLAYER_PO_TOKEN)
            .putLong(KEY_UPDATED_AT, 0L)
            .apply()
        context.applicationContext.getSharedPreferences(ConversionService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("gvs_po_token")
            .remove("player_po_token")
            .apply()
    }

    /** Extracts `pot=` from any googlevideo.com/videoplayback URL sniffed in WebView. */
    fun extractPotFromUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank() || !rawUrl.contains("pot=", ignoreCase = true)) return null
        return try {
            Uri.parse(rawUrl).getQueryParameter("pot")
                ?.trim()
                ?.takeIf { it.length >= 20 && !it.contains(" ") }
        } catch (_: Exception) {
            null
        }
    }

    /** Passive zero-cost harvest whenever YouTubeActivity intercepts a videoplayback stream (GVS PO Token). */
    fun harvestFromStreamUrl(context: Context, rawUrl: String?) {
        val pot = extractPotFromUrl(rawUrl) ?: return
        val existing = getCached(context)
        if (existing.isManual) return
        save(context, poToken = pot, visitorData = existing.visitorData, source = "browser_stream")
    }

    /** Passive zero-cost harvest from YouTubeActivity JS bridge (`ytcfg.VISITOR_DATA` + BotGuard player `poToken`). */
    fun harvestFromWebPage(context: Context, poToken: String?, visitorData: String?) {
        val existing = getCached(context)
        if (existing.isManual && !poToken.isNullOrBlank()) return
        save(
            context = context,
            poToken = if (existing.isManual) null else poToken,
            visitorData = visitorData,
            source = "browser_botguard",
            playerPoToken = if (existing.isManual) null else poToken
        )
    }

    /**
     * Builds the yt-dlp `--extractor-args` value matching Seal / ConversionService reference architecture:
     * - With a fresh GVS or Player PO Token:
     *   `youtube:player_client=default,mweb,android_vr;po_token=mweb.gvs+<gvs>,mweb.player+<player>,web+<gvs>,mweb+<gvs>;visitor_data=<vis>`
     * - Without a fresh PO Token:
     *   `youtube:player_client=android_vr,web_safari,default;visitor_data=<vis>`
     */
    fun buildYtDlpExtractorArgs(bundle: TokenBundle?, nowMs: Long = System.currentTimeMillis()): String {
        val parts = ArrayList<String>()
        val isFresh = bundle != null && bundle.isFresh(nowMs)
        val gvs = if (isFresh) bundle.poToken?.takeIf { it.length >= 20 } else null
        val player = if (isFresh) bundle.playerPoToken?.takeIf { it.length >= 20 } else null
        val vis = bundle?.visitorData?.takeIf { it.isNotBlank() }

        if (gvs != null || player != null) {
            parts.add("player_client=mweb,web_embedded,web_safari,android_vr")
            val potList = ArrayList<String>()
            if (gvs != null) {
                potList.add("mweb.gvs+$gvs")
                potList.add("web.gvs+$gvs")
                potList.add("web_safari.gvs+$gvs")
                potList.add("web_embedded.gvs+$gvs")
            }
            if (player != null) {
                potList.add("mweb.player+$player")
                potList.add("web.player+$player")
                potList.add("web_embedded.player+$player")
            }
            parts.add("po_token=${potList.joinToString(",")}")
        } else {
            parts.add("player_client=android_vr,tv,default")
        }
        if (vis != null) {
            parts.add("visitor_data=$vis")
        }
        return "youtube:${parts.joinToString(";")}"
    }

    /** Secondary client-only extractor-args cascade used when a primary PO Token or client yields 403/no formats. */
    fun buildFallbackYtDlpExtractorArgs(stage: Int): String? = when (stage) {
        1 -> "youtube:player_client=android_vr,ios,android_sdkless"
        2 -> "youtube:player_client=tv,tv_simply,web_embedded"
        3 -> "youtube:player_client=web_safari,mweb,web"
        else -> null
    }

    /** Returns true when WebView CookieManager holds an authenticated YouTube session cookie. */
    fun hasAuthenticatedYouTubeCookies(): Boolean {
        return try {
            val cm = CookieManager.getInstance() ?: return false
            val raw = listOf(
                cm.getCookie("https://www.youtube.com"),
                cm.getCookie("https://m.youtube.com"),
                cm.getCookie("https://youtube.com")
            ).filterNotNull().joinToString("; ")
            raw.contains("LOGIN_INFO=") ||
                raw.contains("SAPISID=") ||
                raw.contains("__Secure-3PSID=") ||
                raw.contains("SID=")
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Locates user-provided `filesDir/youtube_cookies.txt` first, or exports live YouTube WebView
     * cookies into a temporary Netscape-format `yt_cookies.txt` inside [workDir].
     */
    fun exportYouTubeCookiesFile(workDir: File, filesDir: File? = null): File? {
        if (filesDir != null) {
            val userCookies = File(filesDir, "youtube_cookies.txt")
            if (userCookies.isFile && userCookies.length() > 0L) {
                return userCookies
            }
        }
        return try {
            val cm = CookieManager.getInstance() ?: return null
            try { cm.flush() } catch (_: Throwable) {}
            val merged = LinkedHashMap<String, String>()
            for (origin in listOf(
                "https://www.youtube.com",
                "https://m.youtube.com",
                "https://youtube.com",
                "https://music.youtube.com"
            )) {
                val raw = cm.getCookie(origin) ?: continue
                raw.split(";").forEach { entry ->
                    val idx = entry.indexOf('=')
                    if (idx > 0) {
                        val name = entry.substring(0, idx).trim()
                        val value = entry.substring(idx + 1).trim()
                        if (name.isNotEmpty() && !name.any { it.isISOControl() || it.isWhitespace() } &&
                            !value.any { it.isISOControl() || it == '\t' }
                        ) {
                            merged[name] = value
                        }
                    }
                }
            }
            if (merged.isEmpty()) return null
            val out = File(workDir, "yt_cookies.txt")
            val sb = StringBuilder("# Netscape HTTP Cookie File\n")
            val expiry = (System.currentTimeMillis() / 1000L) + 86_400L * 30L
            for ((name, value) in merged) {
                sb.append(".youtube.com\tTRUE\t/\tTRUE\t").append(expiry).append('\t')
                    .append(name).append('\t').append(value).append('\n')
            }
            out.writeText(sb.toString(), Charsets.UTF_8)
            out
        } catch (_: Throwable) {
            null
        }
    }

    /** Returns the raw WebView Cookie header for YouTube Web InnerTube requests (if available). */
    fun getYouTubeCookieHeader(): String? {
        return try {
            val cm = CookieManager.getInstance() ?: return null
            try { cm.flush() } catch (_: Throwable) {}
            cm.getCookie("https://www.youtube.com")?.takeIf { it.isNotBlank() }
                ?: cm.getCookie("https://m.youtube.com")?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Live Chromium WebView fallback stream harvester for bot-challenged IPs.
     * Loads YouTube's mobile watch/embed page inside Android's real WebView (with real BotGuard VM +
     * active session cookies), intercepts decrypted `googlevideo.com/videoplayback` audio/video URLs
     * (harvesting fresh `pot=` + `visitorData` along the way), and returns a ready [ResolvedStream].
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun resolveStreamViaWebViewBlocking(
        context: Context,
        videoId: String,
        wantVideo: Boolean,
        timeoutMs: Long = 13_500L
    ): ResolvedStream? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val cleanId = MediaLink.extractVideoId(videoId) ?: return null
        // Instant 0ms return if user already watched/opened this video in YouTubeActivity
        getCachedLiveStream(cleanId, wantVideo)?.let { return it }
        if (!harvesterInFlight.compareAndSet(false, true)) return null
        val appCtx = context.applicationContext
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<ResolvedStream?>(null)
        val capturedAudioUrl = AtomicReference<String?>(null)
        val capturedAudioMime = AtomicReference("audio/mp4")
        val capturedVideoUrl = AtomicReference<String?>(null)
        val capturedHlsUrl = AtomicReference<String?>(null)
        val capturedTitle = AtomicReference("YouTube Track")
        val handler = Handler(Looper.getMainLooper())

        handler.post {
            var webView: WebView? = null
            val finished = AtomicBoolean(false)

            fun buildResolved(): ResolvedStream? {
                val aud = capturedAudioUrl.get()
                val vid = capturedVideoUrl.get()
                val hls = capturedHlsUrl.get()
                val title = capturedTitle.get().ifBlank { "YouTube Track" }
                if (aud != null) rememberSniffedStream(cleanId, aud, capturedAudioMime.get(), title)
                if (vid != null) rememberSniffedStream(cleanId, vid, "video/mp4", title)
                return if (!wantVideo) {
                    val url = aud ?: vid ?: hls ?: return null
                    ResolvedStream(
                        streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(url),
                        title = title,
                        author = "YouTube",
                        mimeType = when {
                            aud != null -> capturedAudioMime.get()
                            vid != null -> "video/mp4"
                            else -> "application/vnd.apple.mpegurl"
                        },
                        gatewayName = "WebView Live Player",
                        userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                        contentLength = CorsRangeWebViewInterceptor.extractClen(url),
                        hlsManifestUrl = hls
                    )
                } else {
                    when {
                        vid != null && aud != null -> ResolvedStream(
                            streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(vid),
                            title = title,
                            author = "YouTube",
                            mimeType = "video/mp4",
                            gatewayName = "WebView Live HD",
                            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                            contentLength = CorsRangeWebViewInterceptor.extractClen(vid),
                            hlsManifestUrl = hls,
                            pairedAudioUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(aud),
                            pairedAudioContentLength = CorsRangeWebViewInterceptor.extractClen(aud)
                        )
                        vid != null -> ResolvedStream(
                            streamUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(vid),
                            title = title,
                            author = "YouTube",
                            mimeType = "video/mp4",
                            gatewayName = "WebView Live Video",
                            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                            contentLength = CorsRangeWebViewInterceptor.extractClen(vid),
                            hlsManifestUrl = hls
                        )
                        hls != null -> ResolvedStream(
                            streamUrl = hls,
                            title = title,
                            author = "YouTube",
                            mimeType = "application/vnd.apple.mpegurl",
                            gatewayName = "WebView Live HLS",
                            userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                            contentLength = -1L,
                            hlsManifestUrl = hls
                        )
                        else -> null
                    }
                }
            }

            fun finishHarvester() {
                if (!finished.compareAndSet(false, true)) return
                if (resultRef.get() == null) {
                    resultRef.set(buildResolved())
                }
                cookieFlushExecutor.execute {
                    try { CookieManager.getInstance()?.flush() } catch (_: Throwable) {}
                }
                handler.post {
                    try {
                        webView?.stopLoading()
                        webView?.destroy()
                    } catch (_: Throwable) {}
                    webView = null
                    latch.countDown()
                }
            }

            try {
                val wv = WebView(appCtx)
                webView = wv
                WebViewRenderGuard.configureSafeLayer(wv)
                // Give detached WebView a real viewport so Chromium initializes HTML5 video & BotGuard cleanly
                wv.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(320, android.view.View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, 480, 320)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    offscreenPreRaster = false
                    mediaPlaybackRequiresUserGesture = false
                    allowFileAccess = false
                    allowContentAccess = false
                    userAgentString = YouTubeGatewayClient.UA_CHROME_MOBILE
                }
                try {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                } catch (_: Throwable) {}

                val triedEmbedPivot = AtomicBoolean(false)

                wv.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onMeta(title: String?, visitorData: String?) {
                        val cleanTitle = title?.trim()
                            ?.removeSuffix(" - YouTube")
                            ?.takeIf { it.isNotBlank() && !it.equals("YouTube", ignoreCase = true) }
                        if (cleanTitle != null) capturedTitle.set(cleanTitle)
                        val cleanVis = visitorData?.trim()?.takeIf { it.length >= 8 }
                        if (cleanVis != null) harvestFromWebPage(appCtx, null, cleanVis)
                    }

                    @JavascriptInterface
                    fun onDirectStream(url: String?, mime: String?, isVideo: Boolean) {
                        if (url.isNullOrBlank() || !url.startsWith("https://")) return
                        if (UBlockLiteEngine.evaluateRequest(url).blocked) return
                        val cleanMime = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                        if (cleanMime.contains("mpegurl") || url.contains(".m3u8", ignoreCase = true)) {
                            if (capturedHlsUrl.get() == null) capturedHlsUrl.set(url)
                            return
                        }
                        harvestFromStreamUrl(appCtx, url)
                        if (!isVideo && capturedAudioUrl.get() == null) {
                            capturedAudioUrl.set(url)
                            capturedAudioMime.set(if (cleanMime.contains("webm")) "audio/webm" else "audio/mp4")
                            if (!wantVideo) handler.postDelayed({ finishHarvester() }, 300L)
                        } else if (isVideo && capturedVideoUrl.get() == null) {
                            capturedVideoUrl.set(url)
                            if (wantVideo && capturedAudioUrl.get() != null) {
                                handler.postDelayed({ finishHarvester() }, 300L)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onLoginWallDetected() {
                        // Pivot once to youtube-nocookie embed (often bypasses watch-page bot walls)
                        if (triedEmbedPivot.compareAndSet(false, true)) {
                            handler.post {
                                if (!finished.get() && capturedAudioUrl.get() == null && capturedVideoUrl.get() == null) {
                                    try {
                                        webView?.loadUrl(
                                            "https://www.youtube-nocookie.com/embed/$cleanId?autoplay=1&playsinline=1&rel=0",
                                            mapOf("Referer" to "https://www.youtube-nocookie.com/")
                                        )
                                    } catch (_: Throwable) {}
                                }
                            }
                        } else {
                            handler.postDelayed({
                                if (capturedAudioUrl.get() == null && capturedVideoUrl.get() == null && capturedHlsUrl.get() == null) {
                                    finishHarvester()
                                }
                            }, 1600L)
                        }
                    }
                }, "TbStreamHarv")

                val harvestJs = """
                    (function(){
                      try {
                        if (!window.__tbHarvFetchHooked && window.fetch) {
                          window.__tbHarvFetchHooked = true;
                          var origFetch = window.fetch;
                          window.fetch = function(input, init) {
                            var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                            var p = origFetch.apply(this, arguments);
                            if (reqUrl && reqUrl.indexOf('/youtubei/v1/player') !== -1) {
                              p.then(function(r) {
                                try {
                                  r.clone().json().then(function(j) {
                                    if (j && j.streamingData && window.TbStreamHarv) {
                                      if (j.videoDetails && j.videoDetails.title) {
                                        window.TbStreamHarv.onMeta(j.videoDetails.title, '');
                                      }
                                      if (j.streamingData.hlsManifestUrl) {
                                        window.TbStreamHarv.onDirectStream(j.streamingData.hlsManifestUrl, 'application/vnd.apple.mpegurl', false);
                                      }
                                      var list = (j.streamingData.adaptiveFormats || []).concat(j.streamingData.formats || []);
                                      for (var k = 0; k < list.length; k++) {
                                        var f = list[k];
                                        if (f && f.url && f.url.indexOf('https://') === 0) {
                                          var mm = (f.mimeType || '').toLowerCase();
                                          if (mm.indexOf('audio/') === 0) window.TbStreamHarv.onDirectStream(f.url, mm, false);
                                          else if (mm.indexOf('video/') === 0) window.TbStreamHarv.onDirectStream(f.url, mm, true);
                                        }
                                      }
                                    }
                                  }).catch(function(){});
                                } catch(_) {}
                              }).catch(function(){});
                            }
                            return p;
                          };
                        }
                        var vd = (window.ytcfg && window.ytcfg.get) ? (window.ytcfg.get('VISITOR_DATA') || '') : '';
                        var pr = window.ytInitialPlayerResponse;
                        var t = (pr && pr.videoDetails && pr.videoDetails.title) || document.title || '';
                        if (window.TbStreamHarv) window.TbStreamHarv.onMeta(t, vd);
                        if (pr && pr.playabilityStatus && pr.playabilityStatus.status === 'LOGIN_REQUIRED') {
                          if (window.TbStreamHarv) window.TbStreamHarv.onLoginWallDetected();
                        }
                        if (pr && pr.streamingData && window.TbStreamHarv) {
                          if (pr.streamingData.hlsManifestUrl) {
                            window.TbStreamHarv.onDirectStream(pr.streamingData.hlsManifestUrl, 'application/vnd.apple.mpegurl', false);
                          }
                          var allF = (pr.streamingData.adaptiveFormats || []).concat(pr.streamingData.formats || []);
                          for (var i = 0; i < allF.length; i++) {
                            var f = allF[i];
                            if (f && f.url && f.url.indexOf('https://') === 0) {
                              var m = (f.mimeType || '').toLowerCase();
                              if (m.indexOf('audio/') === 0) window.TbStreamHarv.onDirectStream(f.url, m, false);
                              else if (m.indexOf('video/') === 0) window.TbStreamHarv.onDirectStream(f.url, m, true);
                            }
                          }
                        }
                        var consentBtns = document.querySelectorAll('button, [role="button"]');
                        for (var c = 0; c < consentBtns.length; c++) {
                          var txt = (consentBtns[c].innerText || '').trim().toLowerCase();
                          if (txt === 'accept all' || txt === 'reject all' || txt === 'i agree') {
                            consentBtns[c].click();
                            break;
                          }
                        }
                        var v = document.querySelector('video');
                        if (v) { v.muted = true; if (v.paused) v.play().catch(function(){}); }
                        var playBtn = document.querySelector('.ytp-large-play-button, button[aria-label*="Play"], .player-control-play-pause-icon');
                        if (playBtn) playBtn.click();
                      } catch(_) {}
                    })();
                """.trimIndent()

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val url = request?.url?.toString()
                        if (!url.isNullOrBlank()) {
                            // Never harvest or load YouTube ad streams inside the headless stream harvester
                            if (UBlockLiteEngine.evaluateRequest(url).blocked) {
                                return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                            }
                            if (url.contains("googlevideo.com/videoplayback", ignoreCase = true)) {
                                harvestFromStreamUrl(appCtx, url)
                                val lower = url.lowercase()
                                val isAudio = lower.contains("mime=audio") ||
                                    lower.contains("itag=140") || lower.contains("itag=251") ||
                                    lower.contains("itag=139") || lower.contains("itag=250") || lower.contains("itag=249")
                                val isVideo = lower.contains("mime=video") ||
                                    lower.contains("itag=18") || lower.contains("itag=22") ||
                                    lower.contains("itag=137") || lower.contains("itag=136") || lower.contains("itag=135")
                                if (isAudio && capturedAudioUrl.get() == null) {
                                    capturedAudioUrl.set(url)
                                    capturedAudioMime.set(if (lower.contains("webm")) "audio/webm" else "audio/mp4")
                                    if (!wantVideo) {
                                        handler.postDelayed({ finishHarvester() }, 350L)
                                    } else if (capturedVideoUrl.get() != null) {
                                        handler.postDelayed({ finishHarvester() }, 350L)
                                    }
                                } else if (isVideo && capturedVideoUrl.get() == null) {
                                    capturedVideoUrl.set(url)
                                    if (wantVideo && (capturedAudioUrl.get() != null || lower.contains("itag=18") || lower.contains("itag=22"))) {
                                        handler.postDelayed({ finishHarvester() }, 350L)
                                    }
                                }
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(harvestJs, null)
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        finishHarvester()
                        return true
                    }
                }

                // Load m.youtube.com/watch directly; automatically pivots to youtube-nocookie embed if login-walled
                wv.loadUrl(
                    "https://m.youtube.com/watch?v=$cleanId",
                    mapOf("Referer" to "https://m.youtube.com/")
                )

                // Poll DOM & player response every 850ms so late-hydrated m.youtube.com players start cleanly
                val pollTask = object : Runnable {
                    var ticks = 0
                    override fun run() {
                        if (finished.get() || ticks >= 10) return
                        ticks++
                        try { webView?.evaluateJavascript(harvestJs, null) } catch (_: Throwable) {}
                        handler.postDelayed(this, 850L)
                    }
                }
                handler.postDelayed(pollTask, 1200L)
                handler.postDelayed({ finishHarvester() }, (timeoutMs - 300L).coerceAtLeast(5000L))
            } catch (_: Throwable) {
                finishHarvester()
            }
        }

        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        } finally {
            harvesterInFlight.set(false)
        }
        return resultRef.get()
    }

    /** Synchronous authentic VisitorData (`Cgt...`) fetch via `/sw.js_data` + InnerTube fallback. */
    fun fetchFreshVisitorData(client: OkHttpClient): String? {
        return BotGuardPoTokenEngine.fetchVisitorData(client)
    }

    /**
     * Mints a fresh cryptographic BotGuard WAA PO Token pair (`gvsPoToken` bound to `visitorData` +
     * `playerPoToken` bound to [videoId]) locally on-device with zero YouTube login.
     */
    fun mintForVideoBlocking(
        context: Context,
        client: OkHttpClient,
        videoId: String?,
        timeoutMs: Long = 9_500L
    ): TokenBundle {
        val cached = getCached(context)
        if (cached.isManual && cached.isFresh()) return cached
        if (Looper.myLooper() == Looper.getMainLooper()) return cached
        if (cached.isFresh() && cached.hasGvsToken && cached.hasVisitorData && videoId.isNullOrBlank()) {
            return cached
        }
        val cleanVid = MediaLink.extractVideoId(videoId)
        val res = BotGuardPoTokenEngine.mintPoTokensBlocking(
            context = context,
            client = client,
            existingVisitorData = cached.visitorData,
            videoId = cleanVid,
            timeoutMs = timeoutMs
        )
        if (res.isSuccess || !res.visitorData.isNullOrBlank()) {
            save(
                context = context,
                poToken = res.gvsPoToken ?: res.playerPoToken,
                visitorData = res.visitorData,
                source = if (res.isSuccess) res.source else cached.source.ifBlank { "sw_js_visitor" },
                isManual = false,
                playerPoToken = res.playerPoToken
            )
            if (res.isSuccess) return getCached(context)
        }
        return ensureTokenBundleBlocking(context, client, timeoutMs = 4_500L)
    }

    /**
     * Ensures we have the best available TokenBundle:
     * 1) Returns fresh cache immediately with zero delay.
     * 2) Runs genuine BotGuard WAA (`Waa/Create` -> WebView VM -> `Waa/GenerateIT` -> `mint`) FIRST
     *    so `gvsPoToken` + `visitorData` are minted cryptographically without hitting watch-page bot walls.
     * 3) Falls back to legacy WebView watch harvester only if WAA could not be reached.
     */
    fun ensureTokenBundleBlocking(context: Context, client: OkHttpClient, timeoutMs: Long = 8_500L): TokenBundle {
        val cached = getCached(context)
        if (cached.isFresh() && cached.hasVisitorData) return cached
        if (Looper.myLooper() == Looper.getMainLooper()) return cached

        // 1. Real BotGuard WAA cryptographic minting (fast ~2-3s, works without login)
        val waaRes = BotGuardPoTokenEngine.mintPoTokensBlocking(
            context = context,
            client = client,
            existingVisitorData = cached.visitorData,
            videoId = null,
            timeoutMs = timeoutMs.coerceAtMost(9_000L)
        )
        if (waaRes.isSuccess || !waaRes.visitorData.isNullOrBlank()) {
            save(
                context = context,
                poToken = waaRes.gvsPoToken ?: waaRes.playerPoToken,
                visitorData = waaRes.visitorData,
                source = if (waaRes.isSuccess) waaRes.source else cached.source.ifBlank { "sw_js_visitor" },
                isManual = false,
                playerPoToken = waaRes.playerPoToken
            )
        }
        val afterWaa = getCached(context)
        if (afterWaa.isFresh()) return afterWaa

        // 2. Fallback: passive WebView harvest + VisitorData ensure
        val latch = CountDownLatch(1)
        mintPoTokenAsync(context) { latch.countDown() }
        try {
            latch.await(timeoutMs.coerceAtMost(5_000L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}

        val minted = getCached(context)
        if (minted.isFresh() || minted.hasVisitorData) return minted

        fetchFreshVisitorData(client)?.let { vis ->
            save(context, poToken = null, visitorData = vis, source = minted.source.ifBlank { "sw_js_visitor" })
        }
        return getCached(context)
    }

    /**
     * Mints a fresh cryptographic BotGuard PO Token + authentic VisitorData asynchronously.
     * Uses Google's real WAA (`Waa/Create` -> WebView BotGuard VM -> `Waa/GenerateIT` -> `mint`)
     * engine first, falling back to mobile YouTube WebView harvesting only if WAA fails.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun mintPoTokenAsync(context: Context, onComplete: ((TokenBundle) -> Unit)? = null) {
        val appCtx = context.applicationContext
        if (!mintInFlight.compareAndSet(false, true)) {
            onComplete?.invoke(getCached(appCtx))
            return
        }

        Thread({
            try {
                val existing = getCached(appCtx)
                val waaRes = BotGuardPoTokenEngine.mintPoTokensBlocking(
                    context = appCtx,
                    client = YouTubeGatewayClient.defaultClient,
                    existingVisitorData = existing.visitorData,
                    videoId = null,
                    timeoutMs = 9_500L
                )
                if (waaRes.isSuccess || !waaRes.visitorData.isNullOrBlank()) {
                    if (!existing.isManual) {
                        save(
                            context = appCtx,
                            poToken = waaRes.gvsPoToken ?: waaRes.playerPoToken,
                            visitorData = waaRes.visitorData,
                            source = if (waaRes.isSuccess) waaRes.source else existing.source.ifBlank { "sw_js_visitor" },
                            isManual = false,
                            playerPoToken = waaRes.playerPoToken
                        )
                    }
                }
                if (waaRes.isSuccess) {
                    mintInFlight.set(false)
                    Handler(Looper.getMainLooper()).post {
                        onComplete?.invoke(getCached(appCtx))
                    }
                    return@Thread
                }
            } catch (_: Throwable) {}

            // Fallback: legacy mobile YouTube watch WebView harvester
            mintViaLegacyWatchWebView(appCtx, onComplete)
        }, "tb-botguard-mint").apply { isDaemon = true }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun mintViaLegacyWatchWebView(appCtx: Context, onComplete: ((TokenBundle) -> Unit)?) {
        val handler = Handler(Looper.getMainLooper())
        handler.post {
            var webView: WebView? = null
            val finished = AtomicBoolean(false)
            val sessionGvsPot = AtomicReference<String?>(null)
            val sessionPlayerPot = AtomicReference<String?>(null)
            val sessionVis = AtomicReference<String?>(null)

            fun finishMint() {
                if (!finished.compareAndSet(false, true)) return
                val gvsPot = sessionGvsPot.get()
                val playerPot = sessionPlayerPot.get()
                val vis = sessionVis.get()
                if (!gvsPot.isNullOrBlank() || !playerPot.isNullOrBlank() || !vis.isNullOrBlank()) {
                    val existing = getCached(appCtx)
                    if (!existing.isManual) {
                        save(
                            context = appCtx,
                            poToken = gvsPot ?: playerPot,
                            visitorData = vis,
                            source = if (!gvsPot.isNullOrBlank() || !playerPot.isNullOrBlank()) "webview_botguard" else "webview_visitor",
                            playerPoToken = playerPot
                        )
                    }
                }
                handler.post {
                    try {
                        webView?.stopLoading()
                        webView?.destroy()
                    } catch (_: Exception) {}
                    webView = null
                    mintInFlight.set(false)
                    onComplete?.invoke(getCached(appCtx))
                }
            }

            fun checkReadyToFinish() {
                if ((!sessionGvsPot.get().isNullOrBlank() || !sessionPlayerPot.get().isNullOrBlank()) &&
                    !sessionVis.get().isNullOrBlank()
                ) {
                    finishMint()
                }
            }

            try {
                val wv = WebView(appCtx)
                webView = wv
                WebViewRenderGuard.configureSafeLayer(wv)
                wv.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(320, android.view.View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, 480, 320)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    offscreenPreRaster = false
                    mediaPlaybackRequiresUserGesture = false
                    allowFileAccess = false
                    allowContentAccess = false
                    userAgentString = YouTubeGatewayClient.UA_CHROME_MOBILE
                }
                try {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                } catch (_: Exception) {}

                wv.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onTokenHarvested(playerPot: String?, visitorData: String?) {
                        val cleanPot = playerPot?.trim()?.takeIf { it.length >= 20 }
                        val cleanVis = visitorData?.trim()?.takeIf { it.length >= 8 }
                        if (cleanVis != null) sessionVis.set(cleanVis)
                        if (cleanPot != null) {
                            sessionPlayerPot.set(cleanPot)
                            if (sessionGvsPot.get() != null && sessionVis.get() != null) {
                                finishMint()
                            } else {
                                // Give googlevideo.com GVS stream ~1200ms to fire too
                                handler.postDelayed({ finishMint() }, 1200L)
                            }
                        } else {
                            checkReadyToFinish()
                        }
                    }

                    @JavascriptInterface
                    fun onGvsPotHarvested(gvsPot: String?, visitorData: String?) {
                        val cleanGvs = gvsPot?.trim()?.takeIf { it.length >= 20 }
                        val cleanVis = visitorData?.trim()?.takeIf { it.length >= 8 }
                        if (cleanVis != null) sessionVis.set(cleanVis)
                        if (cleanGvs != null) {
                            sessionGvsPot.set(cleanGvs)
                            if (sessionVis.get() != null) {
                                finishMint()
                            } else {
                                handler.postDelayed({ finishMint() }, 700L)
                            }
                        }
                    }
                }, "TbPotMint")

                val mintJs = """
                    (function(){
                      try {
                        function report(p, v) {
                          if ((p || v) && window.TbPotMint) window.TbPotMint.onTokenHarvested(p || '', v || '');
                        }
                        var vd = (window.ytcfg && window.ytcfg.get) ? (window.ytcfg.get('VISITOR_DATA') || '') : '';
                        if (vd) report('', vd);
                        function extractPotFromStr(u) {
                          if (typeof u !== 'string' || u.indexOf('pot=') === -1) return '';
                          var m = u.match(/[?&]pot=([^&]+)/i);
                          return m && m[1] ? decodeURIComponent(m[1]) : '';
                        }
                        try {
                          var res = performance && performance.getEntriesByType ? performance.getEntriesByType('resource') : [];
                          for (var i = 0; i < res.length; i++) {
                            var nm = res[i] && res[i].name ? res[i].name : '';
                            if (nm.indexOf('googlevideo.com/videoplayback') !== -1) {
                              var gp = extractPotFromStr(nm);
                              if (gp && window.TbPotMint) window.TbPotMint.onGvsPotHarvested(gp, vd);
                            }
                          }
                        } catch(_) {}
                        function inspectBody(bodyStr) {
                          try {
                            if (typeof bodyStr !== 'string' || bodyStr.indexOf('{') === -1) return;
                            var b = JSON.parse(bodyStr);
                            var p = b && b.serviceIntegrityDimensions && b.serviceIntegrityDimensions.poToken;
                            var v = (b && b.context && b.context.client && b.context.client.visitorData) || vd;
                            if (p || v) report(p || '', v || '');
                          } catch(_) {}
                        }
                        var origFetch = window.fetch;
                        if (origFetch && !window.__tbPotHook) {
                          window.__tbPotHook = true;
                          window.fetch = function(input, init) {
                            try {
                              var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                              if (u.indexOf('googlevideo.com/videoplayback') !== -1) {
                                var gp = extractPotFromStr(u);
                                if (gp && window.TbPotMint) window.TbPotMint.onGvsPotHarvested(gp, vd);
                              }
                              if (u.indexOf('youtubei/v1/player') !== -1 && init && typeof init.body === 'string') {
                                inspectBody(init.body);
                              }
                            } catch(_) {}
                            return origFetch.apply(this, arguments);
                          };
                          var origOpen = XMLHttpRequest.prototype.open;
                          var origSend = XMLHttpRequest.prototype.send;
                          XMLHttpRequest.prototype.open = function(m, u) {
                            this.__tbUrl = typeof u === 'string' ? u : '';
                            if (this.__tbUrl.indexOf('googlevideo.com/videoplayback') !== -1) {
                              var gp = extractPotFromStr(this.__tbUrl);
                              if (gp && window.TbPotMint) window.TbPotMint.onGvsPotHarvested(gp, vd);
                            }
                            return origOpen.apply(this, arguments);
                          };
                          XMLHttpRequest.prototype.send = function(body) {
                            try {
                              if (this.__tbUrl && this.__tbUrl.indexOf('youtubei/v1/player') !== -1) {
                                inspectBody(body);
                              }
                            } catch(_) {}
                            return origSend.apply(this, arguments);
                          };
                        }
                        var cbs = document.querySelectorAll('button, [role="button"]');
                        for (var c = 0; c < cbs.length; c++) {
                          var txt = (cbs[c].innerText || '').trim().toLowerCase();
                          if (txt === 'accept all' || txt === 'reject all' || txt === 'i agree') {
                            cbs[c].click();
                            break;
                          }
                        }
                        var v = document.querySelector('video');
                        if (v) { v.muted = true; if (v.paused) v.play().catch(function(){}); }
                        var btn = document.querySelector('.ytp-large-play-button, button[aria-label*="Play"], .player-control-play-pause-icon');
                        if (btn) btn.click();
                      } catch(_) {}
                    })();
                """.trimIndent()

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val url = request?.url?.toString()
                        val gvsPot = extractPotFromUrl(url)
                        if (gvsPot != null) {
                            sessionGvsPot.set(gvsPot)
                            if (sessionVis.get() != null) {
                                finishMint()
                            } else {
                                handler.post {
                                    view?.evaluateJavascript(
                                        "(function(){try{var v=(window.ytcfg&&window.ytcfg.get)?(window.ytcfg.get('VISITOR_DATA')||''):'';if(v&&window.TbPotMint)window.TbPotMint.onTokenHarvested('',v);}catch(_){}})();",
                                        null
                                    )
                                }
                                handler.postDelayed({ finishMint() }, 650L)
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(mintJs, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(mintJs, null)
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        finishMint()
                        return true
                    }
                }

                // Load public non-embed-blocked mobile YouTube watch page so real BotGuard mints mweb.gvs + mweb.player + VISITOR_DATA
                wv.loadUrl(
                    "https://m.youtube.com/watch?v=jNQXAC9IVRw",
                    mapOf("Referer" to "https://m.youtube.com/")
                )
                val pollMint = object : Runnable {
                    var ticks = 0
                    override fun run() {
                        if (finished.get() || ticks >= 8) return
                        ticks++
                        try { webView?.evaluateJavascript(mintJs, null) } catch (_: Throwable) {}
                        handler.postDelayed(this, 900L)
                    }
                }
                handler.postDelayed(pollMint, 1100L)
                handler.postDelayed({ finishMint() }, 9500L)
            } catch (_: Exception) {
                finishMint()
            }
        }
    }

    fun statusJson(context: Context): String {
        val b = getCached(context)
        val now = System.currentTimeMillis()
        val ageMin = if (b.updatedAtMs > 0L) ((now - b.updatedAtMs) / 60_000L).coerceAtLeast(0L) else -1L
        return JSONObject()
            .put("hasPoToken", b.hasPoToken)
            .put("hasGvsToken", b.hasGvsToken)
            .put("hasPlayerToken", b.hasPlayerToken)
            .put("hasVisitorData", b.hasVisitorData)
            .put("fresh", b.isFresh(now))
            .put("source", b.source)
            .put("isManual", b.isManual)
            .put("ageMinutes", ageMin)
            .put("poTokenPreview", (b.poToken ?: b.playerPoToken)?.take(12)?.plus("…").orEmpty())
            .put("visitorPreview", b.visitorData?.take(14)?.plus("…").orEmpty())
            .toString()
    }
}
