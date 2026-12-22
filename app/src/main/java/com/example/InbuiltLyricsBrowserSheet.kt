package com.example

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Inbuilt ARMAC-O Lyrics Browser modal that runs directly inside the app while music keeps playing.
 * Protects browsing with ARMAC-O Ad Shield (UBlockLiteEngine) and lets the user extract lyrics from
 * ANY webpage (Google lyrics box, Genius, LyricsMint, AZLyrics, Musixmatch, regional Bollywood sites,
 * or highlighted selection) in one tap straight into the Player's Lyrics Stage and offline cache.
 */
object InbuiltLyricsBrowserSheet {

    private var activeDialog: Dialog? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        activity: Activity,
        queryHint: String,
        rawTitle: String,
        rawArtist: String,
        trackUri: String? = null,
        onLyricsCaptured: (LyricsHarshEngine.LyricsResult) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        try { activeDialog?.dismiss() } catch (_: Throwable) {}

        val mainName = LyricsHarshEngine.extractMainSongName(
            queryHint.trim().ifBlank { rawTitle },
            rawArtist
        ).ifBlank { "song" }
        val lyricsSearch = if (mainName.contains("lyrics", ignoreCase = true)) mainName else "$mainName lyrics full"
        val encoded = try { URLEncoder.encode(lyricsSearch, "UTF-8") } catch (_: Exception) { lyricsSearch }

        val theme = LiquidThemePalette.forContext(activity)
        val bgColor = if (theme.isLightSystemBars) Color.parseColor("#0E1730") else Color.parseColor("#070B16")
        val barColor = if (theme.isLightSystemBars) Color.parseColor("#162346") else Color.parseColor("#0E1526")
        val accent = theme.accentColor

        fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density + 0.5f).toInt()
        fun pillBg(fill: Int, stroke: Int, radiusDp: Int = 12): GradientDrawable =
            GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(radiusDp).toFloat()
                setStroke(dp(1), stroke)
            }

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        activeDialog = dialog

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar: Back · Title · Close
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(10), dp(12), dp(10), dp(10))
        }

        val btnBack = Button(activity).apply {
            text = "←"
            textSize = 15f
            setTextColor(Color.WHITE)
            background = pillBg(Color.parseColor("#1B263F"), Color.parseColor("#44FFFFFF"), 10)
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(44)
            minimumHeight = dp(44)
            contentDescription = "Browser Back"
        }

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        val titleTv = TextView(activity).apply {
            text = "Inbuilt Lyrics Browser"
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
        }
        val subtitleTv = TextView(activity).apply {
            text = "Direct mode · $lyricsSearch"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            maxLines = 1
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)

        val btnClose = Button(activity).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.WHITE)
            background = pillBg(Color.parseColor("#3B1525"), Color.parseColor("#66FB7185"), 10)
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(44)
            minimumHeight = dp(44)
            contentDescription = "Close Lyrics Browser"
            setOnClickListener { dialog.dismiss() }
        }

        topBar.addView(btnBack, LinearLayout.LayoutParams(dp(48), dp(44)))
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(btnClose, LinearLayout.LayoutParams(dp(48), dp(44)))
        root.addView(topBar)

        // Quick Search Provider Switcher Row
        val engineRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(10), 0, dp(10), dp(8))
        }

        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 15
        }

        val webView = WebView(activity).apply {
            setBackgroundColor(bgColor)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            // Standard mobile Chrome UA without "; wv" marker prevents unnecessary bot challenges
            val defaultUa = settings.userAgentString.orEmpty()
            if (defaultUa.isNotBlank()) {
                settings.userAgentString = defaultUa
                    .replace(Regex(";\\s*wv\\b"), "")
                    .replace(Regex("\\s+Version/\\d+\\.\\d+"), "")
                    .trim()
            }
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)
            } catch (_: Throwable) {}
        }

        val providers = listOf(
            "Google" to "https://www.google.com/search?q=$encoded",
            "DuckDuckGo" to "https://duckduckgo.com/?q=$encoded",
            "Genius" to "https://genius.com/search?q=${try { URLEncoder.encode(mainName, "UTF-8") } catch (_: Exception) { mainName }}",
            "Bollywood" to "https://www.google.com/search?q=${try { URLEncoder.encode("$mainName lyrics full site:lyricsmint.com OR site:genius.com OR site:jiosaavn.com", "UTF-8") } catch (_: Exception) { encoded }}"
        )

        providers.forEach { (label, url) ->
            val chip = Button(activity).apply {
                text = label
                isAllCaps = false
                textSize = 11.5f
                setTextColor(Color.parseColor("#E2E8F0"))
                background = pillBg(Color.parseColor("#162038"), LiquidThemePalette.withAlpha(accent, 110), 10)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                minWidth = 0
                minimumWidth = 0
                setOnClickListener { webView.loadUrl(url) }
            }
            engineRow.addView(chip, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        root.addView(engineRow)
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)))

        btnBack.setOnClickListener {
            if (webView.canGoBack()) webView.goBack() else dialog.dismiss()
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress >= 100) android.view.View.GONE else android.view.View.VISIBLE
            }
        }

        val sheetScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var autoSwitchedFromBlock = false
        val fallbackSearchUrl = providers[1].second // DuckDuckGo lyrics search (rarely blocks mobile WebView)

        var btnExtractRef: Button? = null
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return true
                val scheme = u.scheme?.lowercase() ?: return true
                return scheme != "https" && scheme != "http"
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val isMain = request?.isForMainFrame == true
                val status = errorResponse?.statusCode ?: 0
                val host = request?.url?.host?.lowercase().orEmpty()
                if (isMain && (status == 403 || status == 429 || status == 503) && !autoSwitchedFromBlock) {
                    autoSwitchedFromBlock = true
                    val label = if (host.contains("genius")) "Genius" else "Site"
                    Toast.makeText(
                        activity,
                        "$label blocked this network ($status) — opening direct search.",
                        Toast.LENGTH_SHORT
                    ).show()
                    view?.post { view.loadUrl(fallbackSearchUrl) }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !autoSwitchedFromBlock) {
                    autoSwitchedFromBlock = true
                    Toast.makeText(
                        activity,
                        "Page could not load — switching to direct lyrics search.",
                        Toast.LENGTH_SHORT
                    ).show()
                    view?.post { view.loadUrl(fallbackSearchUrl) }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val isGenius = url?.contains("genius.com", ignoreCase = true) == true
                if (isGenius && !autoSwitchedFromBlock) {
                    view?.evaluateJavascript(BLOCK_PAGE_DETECTOR_JS) { blockedRaw ->
                        val isBlocked = blockedRaw?.contains("true", ignoreCase = true) == true
                        if (isBlocked && !autoSwitchedFromBlock) {
                            autoSwitchedFromBlock = true
                            Toast.makeText(
                                activity,
                                "Genius bot check detected — switching to direct search or use AI Lyrics.",
                                Toast.LENGTH_SHORT
                            ).show()
                            view.loadUrl(fallbackSearchUrl)
                        }
                    }
                }
                view?.evaluateJavascript(DOM_LYRICS_EXTRACTOR_JS) { rawJson ->
                    val found = parseEvaluatedJsString(rawJson)
                    if (found.length >= 90) {
                        btnExtractRef?.text = "⚡ Import Lyrics"
                    } else {
                        btnExtractRef?.text = "⚡ Extract"
                    }
                }
            }
        }

        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Bottom Extraction Bar: 1-Tap Extract & Save Lyrics directly to Player
        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        val btnExtract = Button(activity).apply {
            text = "⚡ Extract"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.parseColor("#04131E"))
            background = pillBg(accent, Color.parseColor("#99FFFFFF"), 14)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setOnClickListener {
                webView.evaluateJavascript(DOM_LYRICS_EXTRACTOR_JS) { rawJson ->
                    val extracted = parseEvaluatedJsString(rawJson)
                    if (extracted.length < 25) {
                        Toast.makeText(
                            activity,
                            "Open a song lyrics page (or highlight lyrics text) first, then tap Extract.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@evaluateJavascript
                    }
                    val hostLabel = try {
                        Uri.parse(webView.url ?: "").host?.removePrefix("www.") ?: "Inbuilt Browser"
                    } catch (_: Throwable) {
                        "Inbuilt Browser"
                    }
                    val saved = LyricsHarshEngine.saveManualOrBrowserLyrics(
                        context = activity,
                        rawTitle = rawTitle,
                        rawArtist = rawArtist,
                        lyricsText = extracted,
                        sourceLabel = "Browser · $hostLabel"
                    )
                    if (saved.hasLyrics()) {
                        Toast.makeText(activity, "Lyrics extracted & cached for offline playback!", Toast.LENGTH_SHORT).show()
                        onLyricsCaptured(saved)
                        dialog.dismiss()
                    } else {
                        Toast.makeText(activity, "Could not read lyrics text on this page.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        btnExtractRef = btnExtract

        val btnAiLyrics = Button(activity).apply {
            text = "✨ AI Lyrics"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            background = pillBg(Color.parseColor("#2A1B4E"), LiquidThemePalette.withAlpha(accent, 170), 14)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setOnClickListener {
                isEnabled = false
                text = "Transcribing…"
                sheetScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        GeminiLyricsEngine.transcribeLyrics(
                            context = activity,
                            rawTitle = rawTitle,
                            rawArtist = rawArtist,
                            trackUri = trackUri
                        )
                    }
                    isEnabled = true
                    text = "✨ AI Lyrics"
                    when (result) {
                        is GeminiLyricsEngine.TranscriptionResult.Success -> {
                            val p = result.payload
                            if (p.error.isNullOrBlank() && p.lyrics.isNotBlank()) {
                                val textWithNotice = if (p.lyrics.contains("©")) p.lyrics else "${p.lyrics}\n\n${p.copyright}"
                                val saved = LyricsHarshEngine.LyricsResult(
                                    ok = true,
                                    plainLyrics = textWithNotice,
                                    title = p.title,
                                    artist = p.artist,
                                    source = "Gemini AI · ${p.confidence.replaceFirstChar { it.uppercase() }}",
                                    isSynced = false
                                )
                                Toast.makeText(activity, "Lyrics transcribed with Gemini AI!", Toast.LENGTH_SHORT).show()
                                onLyricsCaptured(saved)
                                dialog.dismiss()
                            } else {
                                Toast.makeText(
                                    activity,
                                    p.error ?: "No lyrics could be transcribed from this track.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                        is GeminiLyricsEngine.TranscriptionResult.Error -> {
                            Toast.makeText(activity, result.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        bottomBar.addView(btnExtract, LinearLayout.LayoutParams(0, dp(48), 1.15f).apply {
            setMargins(0, 0, dp(6), 0)
        })
        bottomBar.addView(btnAiLyrics, LinearLayout.LayoutParams(0, dp(48), 0.95f).apply {
            setMargins(dp(6), 0, 0, 0)
        })
        root.addView(bottomBar)

        dialog.setContentView(root)
        dialog.setOnDismissListener {
            sheetScope.cancel()
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Throwable) {}
            if (activeDialog === dialog) activeDialog = null
        }

        dialog.show()
        webView.loadUrl(providers.first().second)
    }

    private fun parseEvaluatedJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            JSONObject("{\"v\":$raw}").optString("v", "").trim()
        } catch (_: Throwable) {
            raw.trim().removeSurrounding("\"")
        }
    }

    /**
     * Smart multi-site DOM extractor:
     * 1) Respects user text selection if they highlighted lyrics manually.
     * 2) Targets Genius, Google Lyrics Card, Musixmatch, AZLyrics, LyricsMint, JioSaavn & generic lyric containers.
     * 3) Falls back to clean paragraph extraction if a regional site uses custom classes.
     */
    private val DOM_LYRICS_EXTRACTOR_JS = """
        (function() {
          try {
            var sel = (window.getSelection && window.getSelection().toString() || '').trim();
            if (sel.length >= 25) return sel;

            function readCleanNode(node) {
              var clone = node.cloneNode(true);
              var junk = clone.querySelectorAll(
                '[data-exclude-from-selection="true"], script, style, button, svg, nav, header, footer, [class*="LyricsHeader"], [class*="Sidebar"], [class*="Ad"]'
              );
              for (var z = 0; z < junk.length; z++) {
                if (junk[z] && junk[z].parentNode) junk[z].parentNode.removeChild(junk[z]);
              }
              return (clone.innerText || clone.textContent || '').replace(/\r\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
            }

            var selectors = [
              '[data-lyrics-container="true"]',
              '[data-lyricid]',
              '[data-attrid*="lyrics"] span',
              '.Lyrics__Container',
              '.mxm-lyrics__content',
              '.lyricbox',
              '.lyrics-body',
              '.lyrics_text',
              '.lyrics-content',
              '.song-lyrics',
              '.entry-content',
              '#lyrics-body-text',
              '[class*="lyrics"]',
              '[id*="lyrics"]',
              'article'
            ];
            for (var i = 0; i < selectors.length; i++) {
              var nodes = document.querySelectorAll(selectors[i]);
              if (!nodes || !nodes.length) continue;
              var chunks = [];
              for (var j = 0; j < nodes.length; j++) {
                var txt = readCleanNode(nodes[j]);
                if (txt.length >= 30) chunks.push(txt);
              }
              var joined = chunks.join('\n\n').trim();
              if (joined.length >= 60 && joined.split('\n').length >= 3) {
                return joined.slice(0, 18000);
              }
            }

            var best = '';
            var blocks = document.querySelectorAll('div, p, pre');
            for (var k = 0; k < blocks.length; k++) {
              var el = blocks[k];
              if (el.children && el.children.length > 35) continue;
              var t = (el.innerText || '').trim();
              if (t.length > best.length && t.length <= 12000 && t.split('\n').length >= 6) {
                best = t;
              }
            }
            return best;
          } catch (e) {
            return '';
          }
        })();
    """.trimIndent()
    private val BLOCK_PAGE_DETECTOR_JS = """
        (function() {
          try {
            var t = ((document.title || '') + ' ' + ((document.body && document.body.innerText) || '').slice(0, 800)).toLowerCase();
            return (
              t.indexOf('just a moment') !== -1 ||
              t.indexOf('checking your browser') !== -1 ||
              t.indexOf('sorry, you have been blocked') !== -1 ||
              t.indexOf('attention required') !== -1 ||
              t.indexOf('enable javascript and cookies to continue') !== -1 ||
              t.indexOf('access denied') !== -1
            );
          } catch (e) { return false; }
        })();
    """.trimIndent()
}
