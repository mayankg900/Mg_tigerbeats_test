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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-Device YouTube Proof-of-Origin (PO Token) & VisitorData Manager (OuterTune / Seal pattern).
 *
 * Harvests fresh BotGuard PO Tokens (`pot=` / `serviceIntegrityDimensions.poToken`) and `visitorData`:
 * 1) Passively whenever the user browses YouTube in YouTubeActivity (zero extra network calls).
 * 2) Actively on-demand via an off-screen headless WebView loading YouTube's official embed player
 *    plus InnerTube `/youtubei/v1/visitor_id`.
 * 3) Optionally via user-supplied custom PO Token + VisitorData in Studio settings.
 *
 * Feeds directly into both YouTubeGatewayClient (InnerTube) and SealYtDlpEngine (`--extractor-args`).
 */
object PoTokenManager {
    private const val PREFS = "tigerbeats_po_token_store"
    private const val KEY_PO_TOKEN = "po_token"
    private const val KEY_VISITOR_DATA = "visitor_data"
    private const val KEY_SOURCE = "source"
    private const val KEY_UPDATED_AT = "updated_at_ms"
    private const val KEY_MANUAL = "is_manual"

    private const val TOKEN_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private val mintInFlight = AtomicBoolean(false)

    data class TokenBundle(
        val poToken: String?,
        val visitorData: String?,
        val source: String,
        val updatedAtMs: Long,
        val isManual: Boolean
    ) {
        val hasPoToken: Boolean get() = !poToken.isNullOrBlank() && poToken.length >= 20
        val hasVisitorData: Boolean get() = !visitorData.isNullOrBlank() && visitorData.length >= 8
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean {
            if (!hasPoToken) return false
            if (isManual) return true
            return updatedAtMs > 0L && (nowMs - updatedAtMs) in 0L..TOKEN_TTL_MS
        }
    }

    fun getCached(context: Context): TokenBundle {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return TokenBundle(
            poToken = p.getString(KEY_PO_TOKEN, null)?.takeIf { it.isNotBlank() },
            visitorData = p.getString(KEY_VISITOR_DATA, null)?.takeIf { it.isNotBlank() },
            source = p.getString(KEY_SOURCE, "none") ?: "none",
            updatedAtMs = p.getLong(KEY_UPDATED_AT, 0L),
            isManual = p.getBoolean(KEY_MANUAL, false)
        )
    }

    fun save(
        context: Context,
        poToken: String?,
        visitorData: String?,
        source: String,
        isManual: Boolean = false
    ) {
        val cleanPot = poToken?.trim()?.takeIf { it.length >= 20 }
        val cleanVis = visitorData?.trim()?.takeIf { it.length >= 8 }
        if (cleanPot == null && cleanVis == null) return

        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (cleanPot != null) {
            editor.putString(KEY_PO_TOKEN, cleanPot)
            editor.putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            editor.putString(KEY_SOURCE, source)
            editor.putBoolean(KEY_MANUAL, isManual)
        }
        if (cleanVis != null) {
            editor.putString(KEY_VISITOR_DATA, cleanVis)
        }
        editor.apply()
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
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

    /** Passive zero-cost harvest whenever YouTubeActivity intercepts a videoplayback stream. */
    fun harvestFromStreamUrl(context: Context, rawUrl: String?) {
        val pot = extractPotFromUrl(rawUrl) ?: return
        val existing = getCached(context)
        if (existing.isManual) return
        save(context, poToken = pot, visitorData = existing.visitorData, source = "browser_stream")
    }

    /** Passive zero-cost harvest from YouTubeActivity JS bridge (`ytcfg.VISITOR_DATA` + BotGuard `poToken`). */
    fun harvestFromWebPage(context: Context, poToken: String?, visitorData: String?) {
        val existing = getCached(context)
        if (existing.isManual && !poToken.isNullOrBlank()) return
        save(
            context = context,
            poToken = if (existing.isManual) null else poToken,
            visitorData = visitorData,
            source = "browser_botguard"
        )
    }

    /**
     * Builds the exact yt-dlp `--extractor-args` value used by Seal / YTDLnis.
     * Injects fresh PO Token + VisitorData when available so YouTube 403/BotGuard checks pass cleanly.
     */
    fun buildYtDlpExtractorArgs(bundle: TokenBundle?, nowMs: Long = System.currentTimeMillis()): String {
        val parts = ArrayList<String>()
        val hasFreshPot = bundle != null && bundle.isFresh(nowMs) && !bundle.poToken.isNullOrBlank()
        val hasVis = bundle != null && !bundle.visitorData.isNullOrBlank()

        if (hasFreshPot) {
            val pot = bundle!!.poToken!!
            // Prioritize clients that do not require an external JS challenge solver on Android,
            // while still supplying the harvested PO Token for web/mweb fallback clients.
            parts.add("player_client=android_vr,tv_embedded,web_safari,mweb,web")
            parts.add("po_token=web+$pot,mweb+$pot")
        } else {
            parts.add("player_client=android_vr,tv_embedded,web_safari,ios,mweb")
        }
        if (hasVis) {
            parts.add("visitor_data=${bundle!!.visitorData!!}")
        }
        return "youtube:${parts.joinToString(";")}"
    }

    /** Secondary client-only extractor-args used when a primary PO Token or client yields no formats. */
    fun buildFallbackYtDlpExtractorArgs(stage: Int): String? = when (stage) {
        1 -> "youtube:player_client=android_vr,tv_embedded,web_safari,ios"
        2 -> "youtube:player_client=tv_embedded,android_vr,mweb"
        else -> null
    }

    /** Synchronous InnerTube `/youtubei/v1/visitor_id` fetch for fresh VisitorData without WebView. */
    fun fetchFreshVisitorData(client: OkHttpClient): String? {
        return try {
            val payload = JSONObject().put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "MWEB")
                        .put("clientVersion", "2.20250304.01.00")
                        .put("hl", "en")
                        .put("gl", "US")
                )
            )
            val req = Request.Builder()
                .url("https://youtubei.googleapis.com/youtubei/v1/visitor_id?prettyPrint=false")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                .header("Origin", "https://m.youtube.com")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optJSONObject("responseContext")
                    ?.optString("visitorData")
                    ?.takeIf { it.length >= 8 }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Ensures we have the best available TokenBundle (uses fresh cache immediately,
     * else fetches fresh visitorData and attempts headless WebView BotGuard PO Token minting
     * with a bounded timeout so downloads/playback never hang).
     */
    fun ensureTokenBundleBlocking(context: Context, client: OkHttpClient, timeoutMs: Long = 8000L): TokenBundle {
        val cached = getCached(context)
        if (cached.isFresh() && cached.hasVisitorData) return cached

        if (!cached.hasVisitorData) {
            fetchFreshVisitorData(client)?.let { vis ->
                save(context, poToken = null, visitorData = vis, source = cached.source.ifBlank { "innertube_visitor" })
            }
        }
        val afterVis = getCached(context)
        if (afterVis.isFresh()) return afterVis

        // Trigger headless BotGuard WebView minting on main thread (bounded wait)
        val latch = CountDownLatch(1)
        mintPoTokenAsync(context) { latch.countDown() }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}

        return getCached(context)
    }

    /**
     * Spins up a short-lived off-screen WebView on the main looper to let YouTube's official
     * embed player execute BotGuard and harvest a genuine `po_token` + `visitorData`.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun mintPoTokenAsync(context: Context, onComplete: ((TokenBundle) -> Unit)? = null) {
        val appCtx = context.applicationContext
        if (!mintInFlight.compareAndSet(false, true)) {
            onComplete?.invoke(getCached(appCtx))
            return
        }

        val handler = Handler(Looper.getMainLooper())
        handler.post {
            var webView: WebView? = null
            val finished = AtomicBoolean(false)

            fun finishMint() {
                if (!finished.compareAndSet(false, true)) return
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

            try {
                val wv = WebView(appCtx)
                webView = wv
                WebViewRenderGuard.configureSafeLayer(wv)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    allowFileAccess = false
                    allowContentAccess = false
                }
                try {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                } catch (_: Exception) {}

                wv.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onTokenHarvested(pot: String?, visitorData: String?) {
                        harvestFromWebPage(appCtx, pot, visitorData)
                        if (!pot.isNullOrBlank() && pot.length >= 20) {
                            finishMint()
                        }
                    }
                }, "TbPotMint")

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val url = request?.url?.toString()
                        val pot = extractPotFromUrl(url)
                        if (pot != null) {
                            save(appCtx, poToken = pot, visitorData = getCached(appCtx).visitorData, source = "webview_botguard")
                            finishMint()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(
                            """
                            (function(){
                              try {
                                var vd = (window.ytcfg && window.ytcfg.get) ? (window.ytcfg.get('VISITOR_DATA') || '') : '';
                                if (vd && window.TbPotMint) window.TbPotMint.onTokenHarvested('', vd);
                                var origFetch = window.fetch;
                                if (origFetch && !window.__tbPotHook) {
                                  window.__tbPotHook = true;
                                  window.fetch = function(input, init) {
                                    try {
                                      var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                                      if (u.indexOf('youtubei/v1/player') !== -1 && init && typeof init.body === 'string') {
                                        var b = JSON.parse(init.body);
                                        var p = b && b.serviceIntegrityDimensions && b.serviceIntegrityDimensions.poToken;
                                        var v = b && b.context && b.context.client && b.context.client.visitorData;
                                        if ((p || v) && window.TbPotMint) window.TbPotMint.onTokenHarvested(p || '', v || vd);
                                      }
                                    } catch(_) {}
                                    return origFetch.apply(this, arguments);
                                  };
                                }
                                var btn = document.querySelector('.ytp-large-play-button, button[aria-label*="Play"]');
                                if (btn) btn.click();
                              } catch(_) {}
                            })();
                            """.trimIndent(),
                            null
                        )
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        finishMint()
                        return true
                    }
                }

                // Lightweight official YouTube embed triggers BotGuard cleanly
                wv.loadUrl("https://www.youtube.com/embed/K4DyBUG242c?autoplay=1&mute=1&playsinline=1")
                handler.postDelayed({ finishMint() }, 7000L)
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
            .put("hasVisitorData", b.hasVisitorData)
            .put("fresh", b.isFresh(now))
            .put("source", b.source)
            .put("isManual", b.isManual)
            .put("ageMinutes", ageMin)
            .put("poTokenPreview", b.poToken?.take(12)?.plus("…").orEmpty())
            .toString()
    }
}
