package com.example.cinema

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Universal Liquid Cinema Web Theater & Live Stream Auto-Sniffer.
 * - Supports YouTube transparent video-only isolation mode.
 * - Supports any public HTTPS streaming page (e.g., streambeta, anime/movie sites, JWPlayer, Video.js),
 *   blocking ad/tracker requests and live-sniffing standard non-DRM .m3u8/.mpd/.mp4 URLs to hand off
 *   directly into Liquid Cinema's hardware-accelerated ExoPlayer with Referer/Origin headers preserved.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CinemaWebTheater(
    initialUrl: String,
    autoExtract: Boolean = false,
    onBack: () -> Unit,
    onTryNativeStream: (String) -> Unit,
    onOpenExtractedStream: (ExtractedStream) -> Unit = { onTryNativeStream(it.streamUrl) },
    modifier: Modifier = Modifier
) {
    val colors = LocalCinemaColors.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember(initialUrl) { mutableStateOf(normalizeTheaterUrl(initialUrl)) }
    var pageTitle by remember { mutableStateOf<String?>(null) }
    var videoOnlyMode by remember { mutableStateOf(true) }
    var isLoading by remember { mutableStateOf(true) }
    var sniffedStream by remember { mutableStateOf<ExtractedStream?>(null) }
    val autoHandedOff = remember(initialUrl) { AtomicBoolean(false) }
    var customFullscreenView by remember { mutableStateOf<View?>(null) }
    var customFullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    val isYouTubePage = remember(currentUrl) { isYouTubeHost(runCatching { Uri.parse(currentUrl).host.orEmpty() }.getOrDefault("")) }

    LaunchedEffect(videoOnlyMode, webViewRef, isYouTubePage) {
        webViewRef?.let { wv ->
            if (isYouTubePage) injectVideoOnlyTheaterScript(wv, videoOnlyMode)
            else injectUniversalVideoSnifferJs(wv)
        }
    }

    BackHandler(enabled = customFullscreenView != null) {
        customFullscreenView = null
        try { customFullscreenCallback?.onCustomViewHidden() } catch (_: Exception) {}
        customFullscreenCallback = null
    }

    DisposableEffect(Unit) {
        onDispose {
            try { customFullscreenCallback?.onCustomViewHidden() } catch (_: Exception) {}
            customFullscreenView = null
            customFullscreenCallback = null
            try {
                webViewRef?.apply {
                    stopLoading()
                    loadUrl("about:blank")
                    clearHistory()
                    removeAllViews()
                    destroy()
                }
            } catch (_: Exception) {}
            webViewRef = null
        }
    }

    fun reportSniffedUrl(url: String, referer: String?) {
        if (!CinemaStreamExtractor.isDirectMediaUrl(url) || CinemaStreamExtractor.isLikelyAdOrTracker(url)) return
        val sourcePage = referer?.takeIf { it.startsWith("http", true) } ?: currentUrl
        val extracted = ExtractedStream(
            streamUrl = url,
            title = pageTitle?.takeIf { it.isNotBlank() },
            refererUrl = sourcePage,
            originUrl = CinemaStreamExtractor.extractOrigin(sourcePage),
            userAgent = CinemaStreamExtractor.MOBILE_CHROME_UA,
            mimeHint = CinemaStreamExtractor.guessMimeType(url),
            sourceHost = runCatching { Uri.parse(sourcePage).host.orEmpty() }.getOrDefault("")
        )
        mainHandler.post {
            val prev = sniffedStream
            // Prefer HLS master playlist over smaller MP4 previews
            if (prev == null || (!prev.streamUrl.contains(".m3u8", true) && url.contains(".m3u8", true))) {
                sniffedStream = extracted
            }
            if (autoExtract && autoHandedOff.compareAndSet(false, true)) {
                onOpenExtractedStream(extracted)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(AndroidColor.BLACK)
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = false
                        displayZoomControls = false
                        userAgentString = CinemaStreamExtractor.MOBILE_CHROME_UA
                    }

                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    webChromeClient = object : WebChromeClient() {
                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank() && !title.startsWith("http", true)) {
                                pageTitle = title.trim().take(80)
                            }
                        }

                        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                            if (view == null) return
                            if (customFullscreenView != null) {
                                callback?.onCustomViewHidden()
                                return
                            }
                            customFullscreenView = view
                            customFullscreenCallback = callback
                        }

                        override fun onHideCustomView() {
                            customFullscreenView = null
                            customFullscreenCallback?.onCustomViewHidden()
                            customFullscreenCallback = null
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString() ?: return null
                            if (CinemaStreamExtractor.isLikelyAdOrTracker(reqUrl)) {
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                            }
                            val reqHost = request.url?.host.orEmpty()
                            if (!isYouTubeHost(reqHost) && CinemaStreamExtractor.isDirectMediaUrl(reqUrl)) {
                                val ref = request.requestHeaders["Referer"]
                                    ?: request.requestHeaders["referer"]
                                    ?: currentUrl
                                reportSniffedUrl(reqUrl, ref)
                            }
                            return null
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val reqUri = request?.url ?: return false
                            val scheme = reqUri.scheme?.lowercase().orEmpty()
                            if (scheme != "https" && scheme != "http") return true
                            val full = reqUri.toString()
                            if (CinemaStreamExtractor.isLikelyAdOrTracker(full)) return true
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            isLoading = true
                            if (!url.isNullOrBlank()) currentUrl = url
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            isLoading = false
                            if (!url.isNullOrBlank()) currentUrl = url
                            view?.let { wv ->
                                val host = runCatching { Uri.parse(url.orEmpty()).host.orEmpty() }.getOrDefault("")
                                if (isYouTubeHost(host)) {
                                    injectVideoOnlyTheaterScript(wv, videoOnlyMode)
                                } else {
                                    injectUniversalVideoSnifferJs(wv) { found ->
                                        reportSniffedUrl(found, url)
                                    }
                                }
                            }
                        }
                    }

                    loadUrl(normalizeTheaterUrl(initialUrl))
                    webViewRef = this
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("cinema_web_theater_webview")
        )

        customFullscreenView?.let { fsView ->
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        setBackgroundColor(AndroidColor.BLACK)
                        (fsView.parent as? ViewGroup)?.removeView(fsView)
                        addView(
                            fsView,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Floating liquid-glass HUD bar
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xA6070D1B),
            border = BorderStroke(1.dp, colors.glassBorder),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("cinema_web_theater_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to Cinema Hub",
                        tint = Color.White
                    )
                }

                Icon(
                    imageVector = Icons.Rounded.SmartDisplay,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = when {
                        isYouTubePage && videoOnlyMode -> "Video-Only Theater"
                        autoExtract && sniffedStream == null -> "Scanning site for video…"
                        sniffedStream != null -> "Stream Detected!"
                        else -> pageTitle?.take(28) ?: "Web Theater & Sniffer"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (isYouTubePage) {
                    Surface(
                        shape = CircleShape,
                        color = if (videoOnlyMode) colors.accent.copy(alpha = 0.25f) else Color.Transparent,
                        border = if (videoOnlyMode) BorderStroke(1.dp, colors.accent.copy(alpha = 0.7f)) else null
                    ) {
                        IconButton(
                            onClick = {
                                videoOnlyMode = !videoOnlyMode
                                webViewRef?.let { injectVideoOnlyTheaterScript(it, videoOnlyMode) }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("cinema_web_theater_toggle_isolation")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Toggle transparent video-only isolation",
                                tint = if (videoOnlyMode) colors.accent else Color(0xFFBBD3EF)
                            )
                        }
                    }
                }

                if (currentUrl.contains("/watch") || currentUrl.contains("youtu.be")) {
                    IconButton(
                        onClick = { onTryNativeStream(currentUrl) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("cinema_web_theater_try_native")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SmartDisplay,
                            contentDescription = "Switch to native ExoPlayer stream",
                            tint = Color(0xFF34D399)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        webViewRef?.reload()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("cinema_web_theater_reload")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Reload theater page",
                        tint = Color(0xFFE2EEFF)
                    )
                }
            }
        }

        // Floating 1-tap handoff pill whenever a playable HLS/DASH/MP4 stream is detected
        AnimatedVisibility(
            visible = sniffedStream != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 22.dp)
        ) {
            val found = sniffedStream
            if (found != null) {
                Button(
                    onClick = { onOpenExtractedStream(found) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    ),
                    modifier = Modifier
                        .height(50.dp)
                        .testTag("cinema_web_theater_play_extracted")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (found.streamUrl.contains(".m3u8", true)) {
                            "Auto-Play HLS in Cinema"
                        } else {
                            "Auto-Play Video in Cinema"
                        },
                        fontWeight = FontWeight.Black
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isLoading,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            CircularProgressIndicator(
                color = colors.accent,
                modifier = Modifier.size(36.dp)
            )
        }
    }
}

internal fun isYouTubeHost(host: String): Boolean {
    val h = host.trim().lowercase()
    return h == "youtube.com" || h.endsWith(".youtube.com") ||
        h == "youtu.be" || h.endsWith(".youtu.be") ||
        h == "youtube-nocookie.com" || h.endsWith(".youtube-nocookie.com") ||
        h == "googlevideo.com" || h.endsWith(".googlevideo.com") ||
        h == "accounts.google.com"
}

/** Kept for compatibility with existing callers; universal mode now permits any valid HTTPS public host. */
internal fun isAllowedTheaterHost(host: String): Boolean {
    val h = host.trim().lowercase()
    if (h.isEmpty()) return false
    return !CinemaStreamExtractor.isLikelyAdOrTracker("https://$h/")
}

private fun normalizeTheaterUrl(raw: String): String {
    val clean = raw.trim()
    if (clean.isBlank()) return "https://m.youtube.com/"
    if (clean.startsWith("https://", true) || clean.startsWith("http://", true)) return clean
    val vid = com.example.MediaLink.extractVideoId(clean)
    return if (!vid.isNullOrBlank()) "https://m.youtube.com/watch?v=$vid" else "https://$clean"
}

private fun injectUniversalVideoSnifferJs(webView: WebView, onFound: ((String) -> Unit)? = null) {
    val js = """
        (function(){
            var found = '';
            var vids = document.querySelectorAll('video, source');
            for (var i = 0; i < vids.length; i++) {
                var s = vids[i].currentSrc || vids[i].src || vids[i].getAttribute('src') || '';
                if (s && s.indexOf('http') === 0 && (s.indexOf('.m3u8') > -1 || s.indexOf('.mp4') > -1 || s.indexOf('.mpd') > -1 || s.indexOf('.webm') > -1)) {
                    found = s;
                    break;
                }
            }
            if (!found) {
                var html = document.documentElement ? document.documentElement.innerHTML : '';
                var m = html.match(/https?:\/\/[^"'\\s<>]+\.(?:m3u8|mp4|mpd)(?:\?[^"'\\s<>]*)?/i);
                if (m && m[0]) found = m[0];
            }
            return found;
        })();
    """.trimIndent()
    try {
        webView.evaluateJavascript(js) { raw ->
            val cleaned = raw?.trim()?.trim('"')?.replace("\\/", "/")?.replace("\\u002F", "/")
            if (!cleaned.isNullOrBlank() && cleaned.startsWith("http", true)) {
                onFound?.invoke(cleaned)
            }
        }
    } catch (_: Exception) {}
}

private fun injectVideoOnlyTheaterScript(webView: WebView, enabled: Boolean) {
    val flag = if (enabled) "true" else "false"
    val js = """
        (function() {
            window.__tbCinemaIsoOn = $flag;
            var STYLE_ID = 'tb-cinema-video-only-style';
            function isWatchPage() {
                var p = location.pathname || '';
                return p.indexOf('/watch') === 0 || p.indexOf('/shorts') === 0 || p.indexOf('/embed') === 0;
            }
            function applyStyles() {
                var existing = document.getElementById(STYLE_ID);
                if (!window.__tbCinemaIsoOn) {
                    if (existing) existing.remove();
                    document.documentElement.style.background = '';
                    if (document.body) document.body.style.background = '';
                    return;
                }
                var style = existing;
                if (!style) {
                    style = document.createElement('style');
                    style.id = STYLE_ID;
                    (document.head || document.documentElement).appendChild(style);
                }
                if (!isWatchPage()) {
                    style.textContent = 'html, body, ytm-app { background: #040814 !important; } ytm-mealbar-promo-renderer, .ytm-banner-promo-renderer, ytm-promoted-video-renderer { display: none !important; }';
                    return;
                }
                style.textContent = [
                    'html, body, ytm-app, #app, ytm-watch, ytd-app, #page-manager, .page-container, ytm-single-column-watch-next-results-renderer {',
                    '  background: transparent !important; background-color: transparent !important; overflow: hidden !important;',
                    '}',
                    'ytm-mobile-topbar-renderer, header, ytm-pivot-bar-renderer, ytm-slim-video-metadata-section-renderer,',
                    'ytm-item-section-renderer, ytm-comments-entry-point-header-renderer, ytm-engagement-panel-section-list-renderer,',
                    'ytm-single-column-watch-next-results-renderer > *, ytm-mealbar-promo-renderer, ytm-companion-ad-renderer,',
                    'ytm-reel-shelf-renderer, .related-chips-slot-wrapper, .video-ads, .ytp-ad-module, .ytp-pause-overlay,',
                    '.ytp-endscreen-content, .ytp-ce-element, .ytp-watermark, .ytp-title, .player-controls-background,',
                    '.scrim, ytm-banner-promo-renderer, ytm-bottom-sheet-renderer {',
                    '  opacity: 0 !important; pointer-events: none !important; visibility: hidden !important;',
                    '  height: 0 !important; max-height: 0 !important; overflow: hidden !important;',
                    '}',
                    '#player-container-id, .player-container, #player, #movie_player, .html5-video-player {',
                    '  position: fixed !important; top: 0 !important; left: 0 !important; right: 0 !important; bottom: 0 !important;',
                    '  width: 100vw !important; height: 100vh !important; background: transparent !important;',
                    '  z-index: 9999 !important; visibility: visible !important; opacity: 1 !important; pointer-events: auto !important;',
                    '}',
                    'video, .html5-main-video {',
                    '  position: fixed !important; top: 50% !important; left: 50% !important; transform: translate(-50%, -50%) !important;',
                    '  width: 100vw !important; height: 100vh !important; object-fit: contain !important;',
                    '  background: transparent !important; z-index: 10000 !important; visibility: visible !important; opacity: 1 !important;',
                    '}',
                    '.player-controls-content, .ytp-chrome-bottom, .ytm-custom-control {',
                    '  z-index: 10005 !important; visibility: visible !important; opacity: 1 !important;',
                    '}'
                ].join('\n');
                document.documentElement.style.background = 'transparent';
                if (document.body) document.body.style.background = 'transparent';
            }
            applyStyles();
            if (!window.__tbCinemaTheaterObserver) {
                window.__tbCinemaTheaterObserver = true;
                var obs = new MutationObserver(function() { applyStyles(); });
                obs.observe(document.documentElement, { childList: true, subtree: true });
                window.addEventListener('popstate', applyStyles);
            }
        })();
    """.trimIndent()
    try { webView.evaluateJavascript(js, null) } catch (_: Exception) {}
}
