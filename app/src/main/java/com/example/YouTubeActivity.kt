package com.example

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.net.URI

/**
 * SuperX-Grade Ad-Free YouTube & Multi-Site Media Extraction Browser (ARMaco Liquid 3D themed):
 * - Pill address bar with inline clear (X), Back, Home (YT), Ad-Blocker toggle, and Yandex Custom Tab menu.
 * - Dual-layer media stream detection: WebViewClient.shouldInterceptRequest + strictly isolated read-only
 *   JS fetch/XHR sniffer (zero access to Studio AndroidBridge or filesystem).
 * - Persistent CookieManager + unobtrusive Yandex/Custom Tab helper bar on Google sign-in pages.
 * - Floating Action Button (FAB) with live detected-stream count badge.
 * - Dark ARMaco "Found Video" Quality Card sheet (MP3 320K/192K, MP4 1080P/720P/480P, Rename,
 *   1-tap ConversionService download, or handoff to TigerBeats Studio).
 */
class YouTubeActivity : AppCompatActivity() {

    private lateinit var root: LinearLayout
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var btnAdBlock: Button
    private lateinit var fabDownload: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var authNoticeBar: LinearLayout

    @Volatile
    private var adBlockEnabled = true
    private val detected = LinkedHashMap<String, Pair<String, String>>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#07090E"))
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Top ARMaco Liquid Bar with Pill Address Bar + Clear X + AdBlock toggle + Menu
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.parseColor("#101622"))
        }

        val btnBack = makePillBtn("←", "#EFFCF5", "#142438").apply {
            contentDescription = "Back"
            setOnClickListener {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        }

        val btnHome = makePillBtn("YT", "#66E5DF", "#142438").apply {
            contentDescription = "YouTube Home"
            setOnClickListener { loadInput(HOME_URL) }
        }
        val homeLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply {
            marginStart = dp(4)
        }

        val addrPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = makeRoundedBg("#0B0F17", "#4A66E5DF", dp(20))
            setPadding(dp(10), dp(2), dp(4), dp(2))
        }
        val pillLp = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            setMargins(dp(6), 0, dp(6), 0)
        }

        addressBar = EditText(this).apply {
            isSingleLine = true
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#EFFCF5"))
            setHintTextColor(Color.parseColor("#8DA4A7"))
            hint = "Search YouTube or site URL..."
            textSize = 13f
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard(v)
                    loadInput(text.toString().trim())
                    true
                } else {
                    false
                }
            }
        }

        val btnClear = Button(this).apply {
            text = "✕"
            contentDescription = "Clear address bar"
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.parseColor("#8DA4A7"))
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener {
                addressBar.setText("")
                addressBar.requestFocus()
            }
        }

        addrPill.addView(addressBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addrPill.addView(btnClear, LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.MATCH_PARENT))

        btnAdBlock = makePillBtn("AdBlk", "#66E5DF", "#142438").apply {
            contentDescription = "Toggle Ad Blocker"
            setOnClickListener {
                adBlockEnabled = !adBlockEnabled
                setTextColor(Color.parseColor(if (adBlockEnabled) "#66E5DF" else "#8DA4A7"))
                background = makeRoundedBg(
                    if (adBlockEnabled) "#142438" else "#1E293B",
                    if (adBlockEnabled) "#5566E5DF" else "#338DA4A7",
                    dp(14)
                )
                Toast.makeText(
                    this@YouTubeActivity,
                    if (adBlockEnabled) "Ad Blocker ON" else "Ad Blocker OFF",
                    Toast.LENGTH_SHORT
                ).show()
                webView.reload()
            }
        }

        val btnMenu = makePillBtn("⋮", "#EFFCF5", "#142438").apply {
            contentDescription = "Browser options"
            setOnClickListener { showOverflowMenu(this) }
        }
        val menuLp = LinearLayout.LayoutParams(dp(38), dp(40)).apply {
            marginStart = dp(4)
        }

        top.addView(btnBack, LinearLayout.LayoutParams(dp(38), dp(40)))
        top.addView(btnHome, homeLp)
        top.addView(addrPill, pillLp)
        top.addView(btnAdBlock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        top.addView(btnMenu, menuLp)

        // Unobtrusive helper strip shown only on Google Sign-In pages in case Google enforces RFC 8252 WebView sign-in rules
        authNoticeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        val noticeText = TextView(this).apply {
            text = "Google may block WebView sign-in. Open in-app Yandex/Custom Tab if needed:"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
        }
        val noticeAction = Button(this).apply {
            text = "Yandex Tab"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(14))
            textSize = 11f
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                openInAppCustomTab(webView.url ?: HOME_URL)
            }
        }
        authNoticeBar.addView(noticeText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        authNoticeBar.addView(noticeAction, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        // Content Frame: WebView + Floating Action Button (FAB)
        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#07090E"))
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        // Strictly isolated read-only stream sniffer bridge (zero access to Studio AndroidBridge or filesystem)
        webView.addJavascriptInterface(ReadOnlySnifferBridge(), "TbStreamSniffer")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url?.toString().orEmpty()
                if (adBlockEnabled && CorsRangeWebViewInterceptor.isBlockedAdUrl(url)) {
                    return CorsRangeWebViewInterceptor.emptyBlockedResponse()
                }
                registerIfMedia(url)
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val targetUrl = request.url?.toString().orEmpty()
                if (isSafeHttpsUrl(targetUrl)) {
                    return false
                }
                Toast.makeText(this@YouTubeActivity, "Blocked non-HTTPS or private link.", Toast.LENGTH_SHORT).show()
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (!url.isNullOrBlank()) {
                    if (!addressBar.hasFocus()) addressBar.setText(url)
                }
                authNoticeBar.visibility = if (isGoogleAuthUrl(url)) View.VISIBLE else View.GONE
                val js = if (adBlockEnabled) AD_CLEAN_AND_SNIFF_JS else SNIFF_ONLY_JS
                view.evaluateJavascript(js, null)
                refreshFab()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && !addressBar.hasFocus()) {
                    addressBar.setText(url)
                }
                authNoticeBar.visibility = if (isGoogleAuthUrl(url)) View.VISIBLE else View.GONE
                refreshFab()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    Toast.makeText(this@YouTubeActivity, R.string.yt_load_error, Toast.LENGTH_SHORT).show()
                }
            }
        }

        // SuperX-style Floating Action Button (FAB) in glowing ARMaco Cyan
        fabDownload = Button(this).apply {
            text = "⬇"
            contentDescription = "Detected media streams and download options"
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(26))
            minWidth = dp(52)
            minHeight = dp(52)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            elevation = 14f
            setOnClickListener { showFoundMediaSheet() }
        }
        val fabLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, dp(16), dp(20))
        }

        contentFrame.addView(webView)
        contentFrame.addView(fabDownload, fabLp)

        root.addView(top)
        root.addView(authNoticeBar)
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)))
        root.addView(contentFrame)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            loadInput(HOME_URL)
        }
    }

    private fun showOverflowMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add("Forward →").setEnabled(webView.canGoForward()).setOnMenuItemClickListener {
            if (webView.canGoForward()) webView.goForward()
            true
        }
        menu.menu.add(R.string.yt_reload).setOnMenuItemClickListener {
            webView.reload()
            true
        }
        menu.menu.add("Open in Yandex (In-App Tab)").setOnMenuItemClickListener {
            openInYandex(webView.url?.takeIf { isSafeHttpsUrl(it) } ?: HOME_URL)
            true
        }
        menu.menu.add("In-App Custom Tab").setOnMenuItemClickListener {
            openInAppCustomTab(webView.url?.takeIf { isSafeHttpsUrl(it) } ?: HOME_URL)
            true
        }
        menu.menu.add(R.string.yt_ubol_listing).setOnMenuItemClickListener {
            openInYandex("https://chromewebstore.google.com/detail/ublock-origin-lite/ddkjiahejlhfcafbddmgiahcphecmpfh")
            true
        }
        menu.menu.add("Clear Detected Streams").setOnMenuItemClickListener {
            synchronized(detected) { detected.clear() }
            refreshFab()
            Toast.makeText(this, "Cleared detected streams.", Toast.LENGTH_SHORT).show()
            true
        }
        menu.show()
    }

    private inner class ReadOnlySnifferBridge {
        @JavascriptInterface
        fun onMediaUrl(url: String?) {
            registerIfMedia(url)
        }
    }

    private fun registerIfMedia(url: String?) {
        if (url.isNullOrBlank() || !isSafeHttpsUrl(url)) return
        val type = CorsRangeWebViewInterceptor.detectStreamType(url) ?: return
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(url)
        val dedupeKey = CorsRangeWebViewInterceptor.streamDedupeKey(cleanUrl)
        synchronized(detected) {
            if (!detected.containsKey(dedupeKey) && detected.size < 25) {
                detected[dedupeKey] = cleanUrl to type
                runOnUiThread { refreshFab() }
            }
        }
    }

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
            cornerRadius = radiusPx.toFloat()
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makePillBtn(label: String, textHex: String, bgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.parseColor(textHex))
            background = makeRoundedBg(bgHex, "#3366E5DF", dp(14))
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    private fun loadInput(raw: String) {
        if (raw.isEmpty()) return
        val url = when {
            raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("http://", ignoreCase = true) -> "https://" + raw.substring(7)
            raw.contains(".") && !raw.contains(" ") -> "https://$raw"
            else -> "https://m.youtube.com/results?search_query=${Uri.encode(raw)}"
        }
        if (!isSafeHttpsUrl(url)) {
            Toast.makeText(this, "Enter a valid public HTTPS URL or search query.", Toast.LENGTH_SHORT).show()
            return
        }
        synchronized(detected) { detected.clear() }
        refreshFab()
        webView.loadUrl(url)
    }

    private fun refreshFab() {
        val count = synchronized(detected) { detected.size }
        val hasCurrentYt = MediaLink.canonical(webView.url) != null
        val total = count + if (hasCurrentYt) 1 else 0
        fabDownload.text = if (total > 0) "⬇ $total" else "⬇"
    }

    private fun showFoundMediaSheet() {
        val labels = ArrayList<String>()
        val urls = ArrayList<String>()

        val currentUrl = webView.url
        val canonicalYt = MediaLink.canonical(currentUrl)
        val directPage = canonicalYt ?: MediaLink.canonicalOrDirectMedia(currentUrl)
        if (directPage != null) {
            val pageTitle = webView.title?.replace(" - YouTube", "")?.trim().orEmpty().ifBlank { directPage }
            val tag = if (canonicalYt != null) "[YouTube Page] " else "[Current Page] "
            labels.add("$tag$pageTitle")
            urls.add(directPage)
        }

        synchronized(detected) {
            for ((_, entry) in detected) {
                val (streamUrl, type) = entry
                val shortUrl = if (streamUrl.length > 44) streamUrl.take(44) + "…" else streamUrl
                labels.add("[$type] $shortUrl")
                urls.add(streamUrl)
            }
        }

        if (urls.isEmpty()) {
            Toast.makeText(this, "Open a video or audio page first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (urls.size == 1) {
            showQualityCardsDialog(urls[0], webView.title)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Found Media (${urls.size})")
            .setItems(labels.toTypedArray()) { _, which ->
                showQualityCardsDialog(urls[which], webView.title)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showQualityCardsDialog(targetUrl: String, pageTitle: String?) {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val heading = TextView(this).apply {
            text = "Found Video · Choose Format"
            setTextColor(Color.parseColor("#D4FFFA"))
            textSize = 16f
        }
        sheet.addView(heading)

        val subtitle = TextView(this).apply {
            text = if (targetUrl.length > 64) targetUrl.take(64) + "…" else targetUrl
            setTextColor(Color.parseColor("#8DA4A7"))
            textSize = 11f
            setPadding(0, dp(4), 0, 0)
        }
        sheet.addView(subtitle)

        val renameInput = EditText(this).apply {
            setText(pageTitle?.replace(" - YouTube", "")?.trim().orEmpty())
            hint = "Output filename (optional)"
            setTextColor(Color.parseColor("#EFFCF5"))
            setHintTextColor(Color.parseColor("#8DA4A7"))
            background = makeRoundedBg("#101622", "#4466E5DF", dp(12))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(12), 0, dp(14))
            }
        }
        sheet.addView(renameInput)

        val modeNames = arrayOf("MP3 320K", "MP3 192K", "MP4 1080P", "MP4 720P", "MP4 480P")
        val modes = arrayOf("yt-mp3", "yt-mp3", "yt-mp4", "yt-mp4", "yt-mp4")
        val bitrates = intArrayOf(320, 192, 192, 192, 192)
        val heights = intArrayOf(0, 0, 1080, 720, 480)
        var selectedIdx = 0

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val cardsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val cardBtns = arrayOfNulls<Button>(modeNames.size)

        fun refreshCards() {
            for (j in cardBtns.indices) {
                val active = j == selectedIdx
                cardBtns[j]?.apply {
                    text = (if (active) "✓ " else "") + modeNames[j]
                    setTextColor(Color.parseColor(if (active) "#07090E" else "#EFFCF5"))
                    background = makeRoundedBg(if (active) "#66E5DF" else "#142438", "#66E5DF", dp(14))
                }
            }
        }

        for (i in modeNames.indices) {
            val card = Button(this).apply {
                isAllCaps = false
                textSize = 12.5f
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(10)
                }
                setOnClickListener {
                    selectedIdx = i
                    refreshCards()
                }
            }
            cardBtns[i] = card
            cardsRow.addView(card)
        }
        refreshCards()
        scroll.addView(cardsRow)
        sheet.addView(scroll)

        AlertDialog.Builder(this)
            .setView(sheet)
            .setPositiveButton("Download Now") { _, _ ->
                if (ConversionService.isConversionRunning()) {
                    Toast.makeText(this, "A download is already in progress.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val svc = Intent(this, ConversionService::class.java).apply {
                    action = ConversionService.ACTION_START
                    putExtra("input", targetUrl)
                    putExtra("mode", modes[selectedIdx])
                    putExtra("bitrate", bitrates[selectedIdx])
                    putExtra("quality", heights[selectedIdx])
                    putExtra("outName", renameInput.text.toString().trim())
                }
                ContextCompat.startForegroundService(this, svc)
                Toast.makeText(
                    this,
                    "Downloading ${modeNames[selectedIdx]} to Downloads/TigerBeatsStudio",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNeutralButton("Open in Studio") { _, _ ->
                sendToStudio(targetUrl)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun sendToStudio(targetUrl: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_converter_tab", true)
                .putExtra("shared_youtube_url", targetUrl)
        )
        finish()
    }

    /** Opens an in-app Custom Tab overlay, preferring Yandex Browser first if installed. */
    private fun openInAppCustomTab(url: String) {
        try {
            val colors = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(Color.parseColor("#0B0F17"))
                .setNavigationBarColor(Color.parseColor("#0B0F17"))
                .build()
            val customTabs = CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colors)
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                .build()
            val preferredPkg = CustomTabsClient.getPackageName(this, PREFERRED_CUSTOM_TAB_PACKAGES, true)
            if (preferredPkg != null) {
                customTabs.intent.setPackage(preferredPkg)
            }
            customTabs.launchUrl(this, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Install Yandex Browser or Chrome for in-app Custom Tab.", Toast.LENGTH_LONG).show()
        }
    }

    /** Launches Yandex Browser in-app via Yandex Custom Tab if supported, else opens Yandex directly. */
    private fun openInYandex(url: String) {
        val yandexCustomTab = CustomTabsClient.getPackageName(this, listOf(YANDEX_PACKAGE), true)
        if (yandexCustomTab != null) {
            try {
                val colors = CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(Color.parseColor("#0B0F17"))
                    .setNavigationBarColor(Color.parseColor("#0B0F17"))
                    .build()
                val customTabs = CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(colors)
                    .setShowTitle(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                    .build()
                customTabs.intent.setPackage(yandexCustomTab)
                customTabs.launchUrl(this, Uri.parse(url))
                return
            } catch (_: ActivityNotFoundException) {}
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(YANDEX_PACKAGE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.yt_yandex_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.removeJavascriptInterface("TbStreamSniffer")
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val HOME_URL = "https://m.youtube.com/"
        private const val YANDEX_PACKAGE = "com.yandex.browser"
        private val PREFERRED_CUSTOM_TAB_PACKAGES = listOf(
            YANDEX_PACKAGE,
            "com.android.chrome",
            "com.chrome.beta",
            "com.brave.browser",
            "org.mozilla.firefox"
        )
        private val GOOGLE_AUTH_HOST_REGEX = Regex(
            "(?i)(accounts|myaccount|gds)\\.google\\.com|accounts\\.youtube\\.com"
        )

        private const val SNIFF_ONLY_JS =
            "(function(){try{" +
                "if(window.__tbSnifferHooked)return;window.__tbSnifferHooked=true;" +
                "var notify=function(u){try{if(typeof u==='string'&&window.TbStreamSniffer){window.TbStreamSniffer.onMediaUrl(u);}}catch(e){}};" +
                "var origFetch=window.fetch;" +
                "if(origFetch){window.fetch=function(input){try{notify(typeof input==='string'?input:(input&&input.url));}catch(e){}return origFetch.apply(this,arguments);};}" +
                "var origOpen=XMLHttpRequest.prototype.open;" +
                "if(origOpen){XMLHttpRequest.prototype.open=function(m,u){try{notify(u);}catch(e){}return origOpen.apply(this,arguments);};}" +
                "}catch(e){}})();"

        private const val AD_CLEAN_AND_SNIFF_JS =
            SNIFF_ONLY_JS +
                "(function(){try{" +
                "if(window.__tbAdCleanInstalled)return;window.__tbAdCleanInstalled=true;" +
                "var s=document.createElement('style');" +
                "s.innerHTML='ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,.ad-showing .video-ads,.ytp-ad-overlay-container{display:none!important;}';" +
                "document.head&&document.head.appendChild(s);" +
                "setInterval(function(){" +
                "var skip=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button');" +
                "if(skip)skip.click();" +
                "var ad=document.querySelector('.ad-showing video');" +
                "if(ad&&isFinite(ad.duration)&&ad.duration>0){ad.currentTime=ad.duration;}" +
                "},600);" +
                "}catch(e){}})();"

        fun isSafeHttpsUrl(address: String?): Boolean = MediaLink.canonicalOrDirectMedia(address) != null

        fun isGoogleAuthUrl(address: String?): Boolean {
            if (address == null) return false
            return try {
                val uri = URI.create(address)
                "https".equals(uri.scheme, ignoreCase = true) &&
                    uri.host != null &&
                    GOOGLE_AUTH_HOST_REGEX.matches(uri.host)
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
