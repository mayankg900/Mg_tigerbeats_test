package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Circular inbuilt YouTube mini-browser mounted natively on the flip-side of the Player MG Logo disc.
 *
 * - Lazily created ONLY when activated (0 RAM/CPU overhead when inactive or playing local/stream audio).
 * - Clipped into a crisp circle via ViewOutlineProvider with ARMAC-O Ad Shield (UBlockLiteEngine).
 * - Connects live Play/Pause/On-Off/Seek directly to the main Player & Mini-Player buttons.
 * - When hidden while still ON (e.g., user flips back to MG Logo or opens Synced Lyrics), keeps audio
 *   playing silently off-screen without blocking any touches; when turned OFF, unloads cleanly.
 */
class RoundDiscYouTubeController(
    private val activity: Activity,
    private val rootContainer: FrameLayout,
    private val anchorStudioWebViewProvider: () -> WebView?,
    private val onStateJson: (String) -> Unit
) {
    private var discHost: FrameLayout? = null
    private var discWebView: WebView? = null
    private var ringOverlay: View? = null

    private val active = AtomicBoolean(false)
    private val playing = AtomicBoolean(false)
    @Volatile private var currentVideoId: String = ""
    @Volatile private var currentTitle: String = ""
    @Volatile private var currentAuthor: String = ""
    @Volatile private var currentTimeSec: Double = 0.0
    @Volatile private var durationSec: Double = 0.0
    @Volatile private var lastVisible: Boolean = false
    @Volatile private var lastLeftCss: Float = 0f
    @Volatile private var lastTopCss: Float = 0f
    @Volatile private var lastSizeCss: Float = 0f

    fun isActive(): Boolean = active.get()
    fun isPlaying(): Boolean = active.get() && playing.get()
    fun currentVideoId(): String = if (active.get()) currentVideoId else ""
    fun currentTitle(): String = currentTitle
    fun currentAuthor(): String = currentAuthor
    fun currentTimeSec(): Double = currentTimeSec
    fun durationSec(): Double = durationSec

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun ensureViewsCreated() {
        if (discHost != null && discWebView != null) return

        val density = activity.resources.displayMetrics.density
        val theme = LiquidThemePalette.forContext(activity)
        val ringColor = theme.accentColor

        val host = object : FrameLayout(activity) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (alpha < 0.05f || visibility != View.VISIBLE) return false
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val r = minOf(width, height) * 0.5f
                    if (r <= 0f) return false
                    val dx = ev.x - width * 0.5f
                    val dy = ev.y - height * 0.5f
                    if (dx * dx + dy * dy > r * r) return false
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            setBackgroundColor(Color.parseColor("#040812"))
            clipToOutline = true
            clipChildren = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
            }
            visibility = View.GONE
            elevation = 14f * density
        }

        val wv = WebView(activity).apply {
            setBackgroundColor(Color.parseColor("#040812"))
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString = MOBILE_CHROME_UA
        }

        wv.addJavascriptInterface(RoundYtBridge(), "TbRoundYtBridge")

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress >= 75 && active.get()) {
                    injectPortalController(view)
                }
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return true
                val scheme = u.scheme?.lowercase() ?: return true
                if (scheme != "https" && scheme != "http") return true
                val hostName = u.host?.lowercase().orEmpty()
                val allowed = hostName.endsWith("youtube.com") ||
                    hostName.endsWith("youtu.be") ||
                    hostName.endsWith("googlevideo.com") ||
                    hostName.endsWith("ytimg.com") ||
                    hostName.endsWith("google.com") ||
                    hostName.endsWith("gstatic.com")
                return !allowed
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                val decision = UBlockLiteEngine.evaluateRequest(reqUrl, "https://m.youtube.com/")
                if (decision.blocked) {
                    UBlockLiteEngine.recordBlocked(activity, 1)
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (active.get()) {
                    injectPortalController(view)
                }
            }
        }

        val ring = View(activity).apply {
            isClickable = false
            isFocusable = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke((2.5f * density).toInt().coerceAtLeast(2), ringColor)
            }
        }

        host.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        host.addView(
            ring,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootContainer.addView(
            host,
            FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START)
        )

        discHost = host
        discWebView = wv
        ringOverlay = ring
    }

    fun open(
        videoId: String,
        title: String,
        author: String,
        leftCss: Float,
        topCss: Float,
        sizeCss: Float,
        visible: Boolean
    ) {
        val cleanId = MediaLink.extractVideoId(videoId) ?: return
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            try {
                ensureViewsCreated()
                val sameVideo = active.get() && currentVideoId == cleanId
                active.set(true)
                currentVideoId = cleanId
                currentTitle = title.ifBlank { "YouTube Mini Disc" }
                currentAuthor = author.ifBlank { "YouTube · MGarmac-o Shield" }
                if (!sameVideo) {
                    playing.set(false)
                    currentTimeSec = 0.0
                    durationSec = 0.0
                }

                updateBoundsInternal(leftCss, topCss, sizeCss, visible)
                discWebView?.onResume()
                discWebView?.resumeTimers()

                if (!sameVideo) {
                    val watchUrl = "https://m.youtube.com/watch?v=$cleanId&playsinline=1&autoplay=1"
                    discWebView?.loadUrl(watchUrl)
                } else {
                    evalControlJs("play", 0.0)
                }
                emitState(ready = sameVideo)
            } catch (_: Throwable) {}
        }
    }

    fun updateBounds(leftCss: Float, topCss: Float, sizeCss: Float, visible: Boolean) {
        activity.runOnUiThread {
            if (!active.get()) return@runOnUiThread
            try {
                updateBoundsInternal(leftCss, topCss, sizeCss, visible)
            } catch (_: Throwable) {}
        }
    }

    private fun updateBoundsInternal(leftCss: Float, topCss: Float, sizeCss: Float, visible: Boolean) {
        val host = discHost ?: return
        lastLeftCss = leftCss
        lastTopCss = topCss
        lastSizeCss = sizeCss
        lastVisible = visible

        val density = activity.resources.displayMetrics.density
        val studioWv = anchorStudioWebViewProvider()
        val offsetX = studioWv?.left ?: 0
        val offsetY = studioWv?.top ?: 0

        if (visible && sizeCss >= 48f) {
            val sizePx = (sizeCss * density).toInt().coerceAtLeast(64)
            val leftPx = offsetX + (leftCss * density).toInt()
            val topPx = offsetY + (topCss * density).toInt()

            val lp = (host.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(sizePx, sizePx, Gravity.TOP or Gravity.START)
            if (lp.width != sizePx || lp.height != sizePx || lp.leftMargin != leftPx || lp.topMargin != topPx) {
                lp.width = sizePx
                lp.height = sizePx
                lp.leftMargin = leftPx
                lp.topMargin = topPx
                lp.gravity = Gravity.TOP or Gravity.START
                host.layoutParams = lp
            }
            host.translationX = 0f
            host.translationY = 0f
            host.alpha = 1f
            host.visibility = View.VISIBLE
            host.invalidateOutline()
            host.bringToFront()
        } else {
            // Keep WebView alive offscreen when still ON so audio continues seamlessly while viewing
            // the MG Logo front, Synced Lyrics, or Library without intercepting any touches.
            val lp = (host.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(2, 2, Gravity.TOP or Gravity.START)
            if (lp.width != 2 || lp.height != 2 || lp.leftMargin != 0 || lp.topMargin != 0) {
                lp.width = 2
                lp.height = 2
                lp.leftMargin = 0
                lp.topMargin = 0
                host.layoutParams = lp
            }
            host.translationX = -10000f
            host.alpha = 0f
            host.visibility = View.VISIBLE
        }
    }

    fun togglePlayPause() {
        activity.runOnUiThread {
            if (!active.get()) return@runOnUiThread
            evalControlJs("toggle", 0.0)
        }
    }

    fun setPlaying(wantPlay: Boolean) {
        activity.runOnUiThread {
            if (!active.get()) return@runOnUiThread
            evalControlJs(if (wantPlay) "play" else "pause", 0.0)
        }
    }

    fun seekTo(seconds: Double) {
        activity.runOnUiThread {
            if (!active.get() || !seconds.isFinite()) return@runOnUiThread
            evalControlJs("seek", seconds.coerceAtLeast(0.0))
        }
    }

    fun close() {
        activity.runOnUiThread {
            val wasActive = active.getAndSet(false)
            playing.set(false)
            currentVideoId = ""
            currentTimeSec = 0.0
            durationSec = 0.0
            lastVisible = false
            try {
                discWebView?.evaluateJavascript(
                    "(function(){try{document.querySelectorAll('video,audio').forEach(function(m){m.pause();});}catch(_){}})();",
                    null
                )
                discWebView?.stopLoading()
                discWebView?.loadUrl("about:blank")
                discWebView?.onPause()
            } catch (_: Throwable) {}
            try {
                discHost?.visibility = View.GONE
            } catch (_: Throwable) {}
            if (wasActive) {
                emitState(ready = false)
            }
        }
    }

    fun onHostResume() {
        if (!active.get()) return
        try {
            discWebView?.onResume()
            discWebView?.resumeTimers()
        } catch (_: Throwable) {}
    }

    fun onHostPause(allowBackgroundAudio: Boolean) {
        if (!active.get()) return
        if (!allowBackgroundAudio && !playing.get()) {
            try { discWebView?.onPause() } catch (_: Throwable) {}
        }
    }

    fun destroy() {
        active.set(false)
        playing.set(false)
        try {
            discWebView?.let { wv ->
                wv.removeJavascriptInterface("TbRoundYtBridge")
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
        } catch (_: Throwable) {}
        try {
            discHost?.let { host -> rootContainer.removeView(host) }
        } catch (_: Throwable) {}
        discWebView = null
        discHost = null
        ringOverlay = null
    }

    private fun evalControlJs(cmd: String, arg: Double) {
        val wv = discWebView ?: return
        val js = "if(typeof window.__tbRoundCmd==='function'){window.__tbRoundCmd(${JSONObject.quote(cmd)},$arg);}"
        try { wv.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }

    private fun injectPortalController(view: WebView?) {
        val wv = view ?: return
        try { wv.evaluateJavascript(PORTAL_CONTROLLER_JS, null) } catch (_: Throwable) {}
    }

    private fun emitState(ready: Boolean) {
        val obj = JSONObject()
            .put("active", active.get())
            .put("playing", playing.get())
            .put("ready", ready)
            .put("videoId", currentVideoId)
            .put("title", currentTitle)
            .put("author", currentAuthor)
            .put("currentTime", currentTimeSec)
            .put("duration", durationSec)
            .put("visible", lastVisible)
        onStateJson(obj.toString())
    }

    private inner class RoundYtBridge {
        @JavascriptInterface
        fun onVideoTelemetry(isPlaying: Boolean, curSec: Double, durSec: Double, pageTitle: String?) {
            if (!active.get()) return
            playing.set(isPlaying)
            if (curSec.isFinite() && curSec >= 0.0) currentTimeSec = curSec
            if (durSec.isFinite() && durSec > 0.0) durationSec = durSec
            val cleanedTitle = pageTitle.orEmpty()
                .replace(Regex("\\s*-\\s*YouTube\\s*$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (cleanedTitle.isNotBlank() && currentTitle.startsWith("YouTube")) {
                currentTitle = cleanedTitle
            }
            emitState(ready = true)
        }
    }

    companion object {
        private const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        /**
         * Lightweight in-page YouTube mini-disc controller:
         * - Skips ads & hides intrusive mobile YouTube banners so video fills the round disc cleanly.
         * - Exposes window.__tbRoundCmd('toggle'|'play'|'pause'|'seek', arg) for app Play/Pause button sync.
         * - Reports live playback state & time back to TbRoundYtBridge.onVideoTelemetry(...).
         */
        private val PORTAL_CONTROLLER_JS = """
            (function() {
              try {
                if (!document.getElementById('tb-round-yt-style')) {
                  var st = document.createElement('style');
                  st.id = 'tb-round-yt-style';
                  st.textContent =
                    'html,body{background:#040812!important;margin:0!important;padding:0!important;overflow-x:hidden!important;}' +
                    'ytm-mobile-topbar-renderer,ytm-pivot-bar-renderer,.mobile-topbar-header,ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,ytm-mealbar-promo-renderer,.ytp-ad-overlay-container,.ad-showing .ytp-ad-player-overlay{display:none!important;}' +
                    '#player-container-id,.player-container,.html5-video-player{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;z-index:9999!important;background:#040812!important;}' +
                    'video.html5-main-video{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;object-fit:cover!important;left:0!important;top:0!important;}';
                  (document.head || document.documentElement).appendChild(st);
                }

                function getVideo() {
                  return document.querySelector('video.html5-main-video') || document.querySelector('video');
                }

                function pushState() {
                  try {
                    var v = getVideo();
                    if (!v || !window.TbRoundYtBridge) return;
                    var isPlaying = !v.paused && !v.ended && v.readyState >= 2;
                    var cur = Number.isFinite(v.currentTime) ? v.currentTime : 0;
                    var dur = Number.isFinite(v.duration) ? v.duration : 0;
                    window.TbRoundYtBridge.onVideoTelemetry(isPlaying, cur, dur, document.title || '');
                  } catch (_) {}
                }

                function skipAdsIfAny() {
                  try {
                    var skipBtn = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button');
                    if (skipBtn) skipBtn.click();
                    var player = document.querySelector('.html5-video-player');
                    var v = getVideo();
                    if (player && player.classList.contains('ad-showing') && v && Number.isFinite(v.duration) && v.duration > 0) {
                      v.muted = true;
                      v.currentTime = v.duration;
                    }
                  } catch (_) {}
                }

                window.__tbRoundCmd = function(cmd, arg) {
                  try {
                    var v = getVideo();
                    if (!v) return;
                    if (cmd === 'play') {
                      v.muted = false;
                      var p1 = v.play();
                      if (p1 && p1.catch) p1.catch(function(){});
                    } else if (cmd === 'pause') {
                      v.pause();
                    } else if (cmd === 'toggle') {
                      if (v.paused || v.ended) {
                        v.muted = false;
                        var p2 = v.play();
                        if (p2 && p2.catch) p2.catch(function(){});
                      } else {
                        v.pause();
                      }
                    } else if (cmd === 'seek' && Number.isFinite(arg)) {
                      v.currentTime = Math.max(0, arg);
                    }
                    setTimeout(pushState, 80);
                  } catch (_) {}
                };

                if (!window.__tbRoundYtHooksInstalled) {
                  window.__tbRoundYtHooksInstalled = true;
                  var autoStarted = false;
                  setInterval(function() {
                    skipAdsIfAny();
                    var v = getVideo();
                    if (v && !v.__tbBound) {
                      v.__tbBound = true;
                      ['play','pause','ended','loadedmetadata','timeupdate'].forEach(function(ev) {
                        v.addEventListener(ev, pushState, { passive: true });
                      });
                    }
                    if (v && !autoStarted && v.paused && v.readyState >= 1) {
                      autoStarted = true;
                      v.muted = false;
                      var p = v.play();
                      if (p && p.catch) p.catch(function(){});
                    }
                    pushState();
                  }, 500);
                }
                pushState();
              } catch (_) {}
            })();
        """.trimIndent()
    }
}
