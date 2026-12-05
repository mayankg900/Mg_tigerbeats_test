package com.example

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * SuperX-Grade Ad-Free YouTube & Multi-Site Media Browser (ARMaco Liquid 3D):
 * - Pill address bar with Back, YT Home, inline clear (X), live Ad-Block counter pill, and Overflow menu.
 * - Quick-access site chips (YouTube, YT Music, SoundCloud, Internet Archive) + Desktop/Mobile UA toggle.
 * - True fullscreen HTML5 video playback support (onShowCustomView/onHideCustomView).
 * - Live in-browser ConversionService progress banner with Cancel & Open-in-Studio actions.
 * - Dual-layer stream sniffer (normalized + deduplicated full-file streams with real MB sizes).
 * - Styled dark ARMaco Quality Card sheet with 1-tap Ad-Free Background Stream, MP3/MP4 Download, and Studio Handoff.
 */
class YouTubeActivity : AppCompatActivity() {

    private lateinit var rootFrame: FrameLayout
    private lateinit var browserColumn: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var quickStripBar: HorizontalScrollView
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var btnAdBlock: Button
    private lateinit var fabDownload: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var authNoticeBar: LinearLayout
    private lateinit var downloadBanner: LinearLayout
    private lateinit var downloadBannerText: TextView
    private lateinit var downloadBannerProgress: ProgressBar
    private lateinit var downloadBannerAction: Button
    private lateinit var gestureHudPill: TextView

    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var desktopMode = false
    private var lastReVancedVideoId: String? = null
    private val blockedAdsCount = AtomicInteger(0)
    private val bgExecutor = Executors.newCachedThreadPool()

    @Volatile
    private var adBlockEnabled = true
    private val detected = LinkedHashMap<String, Pair<String, String>>()

    private val conversionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getStringExtra("state").orEmpty()
            val message = intent.getStringExtra("message").orEmpty()
            val progress = intent.getIntExtra("progress", 0)
            val savedUri = intent.getStringExtra("uri").orEmpty()
            updateDownloadBanner(state, message, progress, savedUri)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        val themeSpec = LiquidThemePalette.forContext(this)
        val barStyle = if (themeSpec.isLightSystemBars) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)
        YouTubeGatewayClient.bindContext(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = themeSpec.isLightSystemBars
            isAppearanceLightNavigationBars = themeSpec.isLightSystemBars
        }

        val liquidBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(themeSpec.surfaceStartColor, themeSpec.windowBgColor, themeSpec.surfaceEndColor)
        )
        rootFrame = FrameLayout(this).apply {
            background = liquidBg
        }

        browserColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = liquidBg
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(browserColumn) { view, insets ->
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
            setPadding(dp(8), dp(8), dp(8), dp(6))
            setBackgroundColor(Color.parseColor("#0D131F"))
        }
        topBar = top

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
        val homeLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)).apply {
            marginStart = dp(4)
        }

        val addrPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = makeRoundedBg("#090D15", "#4D66E5DF", dp(21))
            setPadding(dp(12), dp(2), dp(4), dp(2))
        }
        val pillLp = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            setMargins(dp(6), 0, dp(6), 0)
        }

        addressBar = EditText(this).apply {
            isSingleLine = true
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#EFFCF5"))
            setHintTextColor(Color.parseColor("#8DA4A7"))
            hint = "Search YouTube or paste URL…"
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
        addrPill.addView(btnClear, LinearLayout.LayoutParams(dp(36), LinearLayout.LayoutParams.MATCH_PARENT))

        btnAdBlock = makePillBtn("AdBlk", "#66E5DF", "#142438").apply {
            contentDescription = "Toggle Ad Blocker"
            setOnClickListener {
                adBlockEnabled = !adBlockEnabled
                refreshAdBlockPill()
                Toast.makeText(
                    this@YouTubeActivity,
                    if (adBlockEnabled) "Ad Blocker ON" else "Ad Blocker OFF",
                    Toast.LENGTH_SHORT
                ).show()
                webView.reload()
            }
        }

        val btnReVanced = makePillBtn("⚡", "#FDE68A", "#221D10").apply {
            contentDescription = "ReVanced and Seal Engine settings"
            setOnClickListener { showReVancedAndSealSheet() }
        }
        val rvLp = LinearLayout.LayoutParams(dp(40), dp(42)).apply {
            marginStart = dp(4)
        }

        val btnMenu = makePillBtn("⋮", "#EFFCF5", "#142438").apply {
            contentDescription = "Browser options"
            setOnClickListener { showOverflowMenu(this) }
        }
        val menuLp = LinearLayout.LayoutParams(dp(40), dp(42)).apply {
            marginStart = dp(4)
        }

        top.addView(btnBack, LinearLayout.LayoutParams(dp(40), dp(42)))
        top.addView(btnHome, homeLp)
        top.addView(addrPill, pillLp)
        top.addView(btnAdBlock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)))
        top.addView(btnReVanced, rvLp)
        top.addView(btnMenu, menuLp)

        // Quick-access site chips strip + 1-tap Background Play / Floating Mini-Player (PiP)
        val quickStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.parseColor("#0B101A"))
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        quickStripBar = quickStrip
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnBgPipChip = Button(this).apply {
            text = "🎧 BG / Mini"
            contentDescription = "Enter Background Play floating mini-player"
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(14))
            setPadding(dp(12), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
            ).apply { marginEnd = dp(6) }
            setOnClickListener { triggerBackgroundOrPipMiniPlayer() }
        }
        chipRow.addView(btnBgPipChip)

        val quickSites = listOf(
            "YouTube" to "https://m.youtube.com/",
            "YT Music" to "https://music.youtube.com/",
            "SoundCloud" to "https://m.soundcloud.com/",
            "Archive Audio" to "https://archive.org/details/audio"
        )
        for ((label, siteUrl) in quickSites) {
            val chip = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 11.5f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.parseColor("#CBD5E1"))
                background = makeRoundedBg("#121C2D", "#2E66E5DF", dp(14))
                setPadding(dp(12), dp(4), dp(12), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(32)
                ).apply { marginEnd = dp(6) }
                setOnClickListener { loadInput(siteUrl) }
            }
            chipRow.addView(chip)
        }
        quickStrip.addView(chipRow)

        // Unobtrusive helper strip shown only on Google Sign-In pages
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
            setOnClickListener { openInAppCustomTab(webView.url ?: HOME_URL) }
        }
        authNoticeBar.addView(noticeText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        authNoticeBar.addView(noticeAction, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)))

        // Live in-browser ConversionService progress banner
        downloadBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F1B2C"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val dlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        downloadBannerText = TextView(this).apply {
            setTextColor(Color.parseColor("#D4FFFA"))
            textSize = 11.5f
            maxLines = 2
        }
        downloadBannerAction = Button(this).apply {
            text = "Cancel"
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(12))
            setPadding(dp(12), 0, dp(12), 0)
        }
        dlRow.addView(downloadBannerText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        dlRow.addView(downloadBannerAction, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        downloadBannerProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        downloadBanner.addView(dlRow)
        downloadBanner.addView(
            downloadBannerProgress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(6) }
        )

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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = true
            }
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        webView.addJavascriptInterface(ReadOnlySnifferBridge(), "TbStreamSniffer")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (fullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                browserColumn.visibility = View.GONE
                rootFrame.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }

            override fun onHideCustomView() {
                exitFullscreenVideo()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url?.toString().orEmpty()
                if (adBlockEnabled && CorsRangeWebViewInterceptor.isBlockedAdUrl(url)) {
                    blockedAdsCount.incrementAndGet()
                    runOnUiThread { refreshAdBlockPill() }
                    return CorsRangeWebViewInterceptor.emptyBlockedResponse()
                }
                registerIfMedia(url)
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val targetUrl = request.url?.toString().orEmpty()
                if (isSafeHttpsUrl(targetUrl)) return false
                Toast.makeText(this@YouTubeActivity, "Blocked non-HTTPS or private link.", Toast.LENGTH_SHORT).show()
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (!url.isNullOrBlank() && !addressBar.hasFocus()) {
                    addressBar.setText(url)
                }
                authNoticeBar.visibility = if (isGoogleAuthUrl(url)) View.VISIBLE else View.GONE
                injectReVancedEnhancements(view, url)
                refreshFab()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && !addressBar.hasFocus()) {
                    addressBar.setText(url)
                }
                authNoticeBar.visibility = if (isGoogleAuthUrl(url)) View.VISIBLE else View.GONE
                injectReVancedEnhancements(view, url)
                refreshFab()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    Toast.makeText(this@YouTubeActivity, R.string.yt_load_error, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val lastUrl = view.url?.takeIf { isSafeHttpsUrl(it) } ?: HOME_URL
                val savedChrome = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) view.webChromeClient else null
                try {
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                } catch (_: Exception) {}
                if (!isFinishing && !isDestroyed) {
                    val replacement = WebView(this@YouTubeActivity).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                        setBackgroundColor(Color.parseColor("#07090E"))
                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        settings.databaseEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        addJavascriptInterface(ReadOnlySnifferBridge(), "TbStreamSniffer")
                        if (savedChrome != null) webChromeClient = savedChrome
                    }
                    replacement.webViewClient = this
                    webView = replacement
                    contentFrame.addView(replacement, 0)
                    replacement.loadUrl(lastUrl)
                }
                return true
            }
        }

        // Glowing ARMaco Cyan FAB with live media counter
        fabDownload = Button(this).apply {
            text = "⬇"
            contentDescription = "Detected media streams and download options"
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(28))
            minWidth = dp(56)
            minHeight = dp(56)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            elevation = 16f
            setOnClickListener { showFoundMediaSheet() }
        }
        val fabLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, dp(16), dp(20))
        }

        gestureHudPill = TextView(this).apply {
            setTextColor(Color.parseColor("#D4FFFA"))
            textSize = 13.5f
            background = makeRoundedBg("#E60B0F17", "#8866E5DF", dp(18))
            setPadding(dp(16), dp(9), dp(16), dp(9))
            visibility = View.GONE
            elevation = 24f
        }
        val hudLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(28) }

        attachVancedSwipeGestures(webView)

        contentFrame.addView(webView)
        contentFrame.addView(fabDownload, fabLp)
        contentFrame.addView(gestureHudPill, hudLp)

        browserColumn.addView(top)
        browserColumn.addView(quickStrip)
        browserColumn.addView(authNoticeBar)
        browserColumn.addView(downloadBanner)
        browserColumn.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)))
        browserColumn.addView(contentFrame)

        rootFrame.addView(browserColumn)
        setContentView(rootFrame)

        ContextCompat.registerReceiver(
            this,
            conversionReceiver,
            IntentFilter(ConversionService.ACTION_BROADCAST_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenView != null) {
                    exitFullscreenVideo()
                } else if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            loadInput(HOME_URL)
        }
    }

    private fun exitFullscreenVideo() {
        val view = fullscreenView ?: return
        rootFrame.removeView(view)
        fullscreenView = null
        browserColumn.visibility = View.VISIBLE
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        try { fullscreenCallback?.onCustomViewHidden() } catch (_: Exception) {}
        fullscreenCallback = null
    }

    private fun refreshAdBlockPill() {
        val blocked = blockedAdsCount.get()
        btnAdBlock.text = if (adBlockEnabled) {
            if (blocked > 0) "AdBlk $blocked" else "AdBlk"
        } else {
            "Ads ON"
        }
        btnAdBlock.setTextColor(Color.parseColor(if (adBlockEnabled) "#66E5DF" else "#8DA4A7"))
        btnAdBlock.background = makeRoundedBg(
            if (adBlockEnabled) "#142438" else "#1E293B",
            if (adBlockEnabled) "#5566E5DF" else "#338DA4A7",
            dp(14)
        )
    }

    private fun updateDownloadBanner(state: String, message: String, progress: Int, savedUri: String) {
        when (state) {
            "running" -> {
                downloadBanner.visibility = View.VISIBLE
                downloadBannerText.text = message.ifBlank { "Downloading media…" }
                downloadBannerProgress.visibility = View.VISIBLE
                downloadBannerProgress.progress = progress.coerceIn(0, 100)
                downloadBannerAction.text = "Cancel"
                downloadBannerAction.setOnClickListener {
                    startService(Intent(this, ConversionService::class.java).setAction(ConversionService.ACTION_CANCEL))
                }
            }
            "complete" -> {
                downloadBanner.visibility = View.VISIBLE
                downloadBannerText.text = "✓ ${message.ifBlank { "Download saved." }}"
                downloadBannerProgress.visibility = View.GONE
                downloadBannerAction.text = "Open Studio"
                downloadBannerAction.setOnClickListener {
                    val i = Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    if (savedUri.startsWith("content://")) {
                        i.data = Uri.parse(savedUri)
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        i.putExtra("open_in_studio_daw", true)
                    } else {
                        i.putExtra("open_converter_tab", true)
                    }
                    startActivity(i)
                    finish()
                }
            }
            "error", "cancelled" -> {
                downloadBanner.visibility = View.VISIBLE
                downloadBannerText.text = message.ifBlank { "Download stopped." }
                downloadBannerProgress.visibility = View.GONE
                downloadBannerAction.text = "Dismiss"
                downloadBannerAction.setOnClickListener { downloadBanner.visibility = View.GONE }
            }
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
        menu.menu.add(if (desktopMode) "Switch to Mobile Site" else "Desktop Site Mode").setOnMenuItemClickListener {
            desktopMode = !desktopMode
            webView.settings.userAgentString = if (desktopMode) {
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            } else {
                null
            }
            webView.settings.useWideViewPort = desktopMode
            webView.settings.loadWithOverviewMode = desktopMode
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
        menu.menu.add("⚡ ReVanced, PO Token & Seal Engine").setOnMenuItemClickListener {
            showReVancedAndSealSheet()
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

    private fun showHudMessage(msg: String) {
        runOnUiThread {
            gestureHudPill.text = msg
            gestureHudPill.visibility = View.VISIBLE
            gestureHudPill.alpha = 1f
            gestureHudPill.removeCallbacks(hideHudRunnable)
            gestureHudPill.postDelayed(hideHudRunnable, 1500L)
        }
    }

    private val hideHudRunnable = Runnable {
        gestureHudPill.animate().alpha(0f).setDuration(220L).withEndAction {
            gestureHudPill.visibility = View.GONE
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachVancedSwipeGestures(targetView: View) {
        var downX = 0f
        var downY = 0f
        var activeMode = 0 // 0=none, 1=brightness (left edge), 2=volume (right edge)
        var startBrightness = 0.5f
        var startVol = 0
        var maxVol = 15
        val touchSlop = dp(18).toFloat()

        targetView.setOnTouchListener { v, event ->
            val settings = ReVancedEngine.getSettings(this)
            if (!settings.gesturesEnabled) return@setOnTouchListener false
            val isVideoPage = MediaLink.extractVideoId(webView.url) != null || fullscreenView != null
            if (!isVideoPage) return@setOnTouchListener false

            val width = v.width.coerceAtLeast(1)
            val height = v.height.coerceAtLeast(1)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    activeMode = 0
                    val edgeZone = width * 0.24f
                    val inTopPlayerZone = fullscreenView != null || downY <= height * 0.42f
                    if (inTopPlayerZone) {
                        if (downX <= edgeZone) {
                            val cur = window.attributes.screenBrightness
                            startBrightness = if (cur in 0.02f..1f) cur else 0.5f
                        } else if (downX >= width - edgeZone) {
                            val am = getSystemService(AUDIO_SERVICE) as? AudioManager
                            if (am != null) {
                                maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                startVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                            }
                        }
                    }
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = downY - event.y // upward swipe = positive
                    val edgeZone = width * 0.24f
                    val inTopPlayerZone = fullscreenView != null || downY <= height * 0.42f
                    if (activeMode == 0 && inTopPlayerZone && abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.4f) {
                        activeMode = when {
                            downX <= edgeZone -> 1
                            downX >= width - edgeZone -> 2
                            else -> 0
                        }
                    }
                    if (activeMode == 1) {
                        val delta = dy / (height * 0.45f)
                        val next = (startBrightness + delta).coerceIn(0.05f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = next }
                        showHudMessage("☀ Brightness ${(next * 100).toInt()}%")
                        true
                    } else if (activeMode == 2) {
                        val am = getSystemService(AUDIO_SERVICE) as? AudioManager
                        if (am != null) {
                            val deltaSteps = ((dy / (height * 0.45f)) * maxVol).toInt()
                            val nextVol = (startVol + deltaSteps).coerceIn(0, maxVol)
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                            val pct = (nextVol * 100 / maxVol).coerceIn(0, 100)
                            showHudMessage("🔊 Volume $pct%")
                        }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val consumed = activeMode != 0
                    activeMode = 0
                    consumed
                }
                else -> false
            }
        }
    }

    private fun injectReVancedEnhancements(view: WebView, url: String?) {
        val rv = ReVancedEngine.getSettings(this)
        val baseJs = if (adBlockEnabled) AD_CLEAN_AND_SNIFF_JS else SNIFF_ONLY_JS
        val hideShortsJs = if (rv.hideShortsEnabled) HIDE_SHORTS_JS else ""
        val bgPlayJs = if (rv.backgroundPlayEnabled) BG_PLAY_JS else ""
        view.evaluateJavascript(baseJs + FAST_RENDER_OLED_JS + PO_TOKEN_HARVEST_JS + hideShortsJs + bgPlayJs, null)

        val videoId = MediaLink.extractVideoId(url)
        if (videoId != null && videoId != lastReVancedVideoId) {
            lastReVancedVideoId = videoId
            if (rv.sponsorBlockEnabled) {
                bgExecutor.execute {
                    val segs = ReVancedEngine.fetchSponsorSegments(videoId)
                    if (segs.isNotEmpty()) {
                        val jsonArr = ReVancedEngine.segmentsToJsonArray(segs).toString()
                        runOnUiThread {
                            view.evaluateJavascript(
                                "window.__tbSponsorSegments=$jsonArr;$SPONSORBLOCK_RUNNER_JS",
                                null
                            )
                        }
                    }
                }
            }
            if (rv.returnDislikeEnabled) {
                bgExecutor.execute {
                    val votes = ReVancedEngine.fetchDislikeVotes(videoId) ?: return@execute
                    val label = JSONObject.quote(votes.formattedDislikes)
                    runOnUiThread {
                        view.evaluateJavascript(
                            "(function(){try{var btn=document.querySelector('dislike-button-view-model button, button[aria-label*=\"Dislike\"], button[aria-label*=\"dislike\"]');if(btn&&!btn.querySelector('.tb-ryd-cnt')){var sp=document.createElement('span');sp.className='tb-ryd-cnt';sp.style.cssText='margin-left:5px;font-size:12px;font-weight:700;color:#66E5DF;';sp.textContent=$label;btn.appendChild(sp);}}catch(e){}})();",
                            null
                        )
                    }
                }
            }
        }
    }

    private fun showReVancedAndSealSheet() {
        val rv = ReVancedEngine.getSettings(this)
        val pot = PoTokenManager.getCached(this)
        val sealReady = SealYtDlpEngine.isYtDlpReady
        val ffmpegReady = SealYtDlpEngine.isFfmpegReady || SealYtDlpEngine.findBundledFfmpegBinary(this) != null

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = makeRoundedBg("#0B0F17", "#6666E5DF", dp(20))
        }

        sheet.addView(TextView(this).apply {
            text = "⚡ ReVanced + Seal yt-dlp & PO Token"
            setTextColor(Color.parseColor("#EFFCF5"))
            textSize = 15.5f
            setPadding(0, 0, 0, dp(4))
        })

        val statusBox = TextView(this).apply {
            val potState = when {
                pot.isFresh() -> "ACTIVE (${pot.source})"
                pot.hasVisitorData -> "VisitorData Ready (Auto-Mint on fallback)"
                else -> "Standby (Auto-Mints on demand)"
            }
            text = "Seal yt-dlp: ${if (sealReady) "READY" else "Lazy-Init"} · FFmpeg: ${if (ffmpegReady) "READY" else "Bundled"}\nPO Token: $potState"
            setTextColor(Color.parseColor("#66E5DF"))
            textSize = 11.5f
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(12))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        sheet.addView(statusBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun addToggle(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
            val cb = CheckBox(this).apply {
                text = label
                isChecked = checked
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 13f
                setPadding(dp(6), dp(8), dp(6), dp(8))
                setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
            }
            list.addView(cb)
        }

        addToggle("SponsorBlock Auto-Skip (Video & Audio)", rv.sponsorBlockEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(sponsorBlockEnabled = v) }
        }
        addToggle("Return YouTube Dislike Counts", rv.returnDislikeEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(returnDislikeEnabled = v) }
        }
        addToggle("Hide YouTube Shorts Shelves", rv.hideShortsEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(hideShortsEnabled = v) }
        }
        addToggle("Vanced Brightness & Volume Swipe Gestures", rv.gesturesEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(gesturesEnabled = v) }
        }
        addToggle("Background Audio Playback (Screen Off)", rv.backgroundPlayEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(backgroundPlayEnabled = v) }
        }
        addToggle("Skip Silence in Media3 ExoPlayer", rv.skipSilenceEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(skipSilenceEnabled = v) }
            startService(Intent(this, ArmacoPlaybackService::class.java).setAction(ArmacoPlaybackService.ACTION_SKIP_SILENCE).putExtra("enabled", v))
        }
        addToggle("Seal yt-dlp + FFmpeg Permanent Engine (Default)", rv.preferYtDlpEngine) { v ->
            ReVancedEngine.updateSettings(this) {
                it.copy(
                    preferYtDlpEngine = v,
                    downloadEngineMode = if (v) ReVancedEngine.ENGINE_SEAL_PERMANENT else ReVancedEngine.ENGINE_AUTO_HYBRID
                )
            }
        }

        scroll.addView(list)
        sheet.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240)))

        val dialog = AlertDialog.Builder(this).setView(sheet).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val potRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        potRow.addView(Button(this).apply {
            text = "🔑 Mint PO Token"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                Toast.makeText(this@YouTubeActivity, "Minting fresh BotGuard PO Token…", Toast.LENGTH_SHORT).show()
                PoTokenManager.mintPoTokenAsync(this@YouTubeActivity) { bundle ->
                    runOnUiThread {
                        val msg = if (bundle.isFresh()) "✓ Fresh PO Token minted!" else "VisitorData refreshed (browse any video to harvest PO Token)."
                        Toast.makeText(this@YouTubeActivity, msg, Toast.LENGTH_SHORT).show()
                        statusBox.text = "PO Token: ${if (bundle.isFresh()) "ACTIVE (${bundle.source})" else "VisitorData Ready"}"
                    }
                }
            }
        })
        potRow.addView(Button(this).apply {
            text = "✎ Custom Token"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#EFFCF5"))
            background = makeRoundedBg("#142438", "#4D66E5DF", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            setOnClickListener {
                dialog.dismiss()
                showManualPoTokenDialog()
            }
        })
        sheet.addView(potRow)

        sheet.addView(Button(this).apply {
            text = "Apply & Reload"
            isAllCaps = false
            textSize = 12.5f
            setTextColor(Color.parseColor("#EFFCF5"))
            background = makeRoundedBg("#1A2332", "#4D66E5DF", dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44))
            setOnClickListener {
                dialog.dismiss()
                lastReVancedVideoId = null
                webView.reload()
            }
        })

        dialog.show()
    }

    private fun showManualPoTokenDialog() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = makeRoundedBg("#0B0F17", "#6666E5DF", dp(18))
        }
        card.addView(TextView(this).apply {
            text = "Manual PO Token & VisitorData (Optional)"
            setTextColor(Color.parseColor("#EFFCF5"))
            textSize = 14.5f
            setPadding(0, 0, 0, dp(10))
        })
        val cached = PoTokenManager.getCached(this)
        val potInput = EditText(this).apply {
            hint = "Paste PO Token (BotGuard pot=...)"
            setText(cached.poToken.orEmpty())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val visInput = EditText(this).apply {
            hint = "Paste VisitorData (optional)"
            setText(cached.visitorData.orEmpty())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        card.addView(potInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        card.addView(visInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        val dialog = AlertDialog.Builder(this).setView(card).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Save"
            isAllCaps = false
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                PoTokenManager.save(this@YouTubeActivity, potInput.text?.toString(), visInput.text?.toString(), "manual_override", isManual = true)
                Toast.makeText(this@YouTubeActivity, "PO Token saved for yt-dlp & InnerTube.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        })
        row.addView(Button(this).apply {
            text = "Reset Auto"
            isAllCaps = false
            setTextColor(Color.parseColor("#EFFCF5"))
            background = makeRoundedBg("#1A2332", "#3394A3B8", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            setOnClickListener {
                PoTokenManager.clear(this@YouTubeActivity)
                Toast.makeText(this@YouTubeActivity, "Switched back to automatic PO Token harvesting.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        })
        card.addView(row)
        dialog.show()
    }

    private inner class ReadOnlySnifferBridge {
        @JavascriptInterface
        fun onMediaUrl(url: String?) {
            registerIfMedia(url)
        }

        @JavascriptInterface
        fun onPoTokenHarvested(poToken: String?, visitorData: String?) {
            PoTokenManager.harvestFromWebPage(this@YouTubeActivity, poToken, visitorData)
        }

        @JavascriptInterface
        fun onSponsorSkipped(label: String?) {
            showHudMessage("⚡ Skipped ${label.orEmpty().ifBlank { "Sponsor" }}")
        }
    }

    private fun registerIfMedia(url: String?) {
        if (url.isNullOrBlank() || !isSafeHttpsUrl(url)) return
        PoTokenManager.harvestFromStreamUrl(this, url)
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
            val tag = if (canonicalYt != null) "YouTube Page" else "Current Page"
            labels.add("$tag · $pageTitle")
            urls.add(directPage)
        }

        synchronized(detected) {
            for ((_, entry) in detected) {
                val (streamUrl, type) = entry
                val shortUrl = if (streamUrl.length > 42) streamUrl.take(42) + "…" else streamUrl
                labels.add("$type · $shortUrl")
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

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            background = makeRoundedBg("#0B0F17", "#4D66E5DF", dp(20))
        }
        card.addView(TextView(this).apply {
            text = "Found Media (${urls.size})"
            setTextColor(Color.parseColor("#D4FFFA"))
            textSize = 16.5f
            setPadding(0, 0, 0, dp(10))
        })

        val dialog = AlertDialog.Builder(this).setView(card).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val scroll = ScrollView(this)
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (i in urls.indices) {
            listCol.addView(Button(this).apply {
                text = labels[i]
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textSize = 12.5f
                setTextColor(Color.parseColor("#EFFCF5"))
                background = makeRoundedBg("#121D2E", "#3366E5DF", dp(12))
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    dialog.dismiss()
                    showQualityCardsDialog(urls[i], webView.title)
                }
            })
        }
        scroll.addView(listCol)
        card.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(280)))
        card.addView(Button(this).apply {
            text = "Close"
            isAllCaps = false
            setTextColor(Color.parseColor("#94A3B8"))
            background = makeRoundedBg("#162133", "#2E94A3B8", dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) }
            setOnClickListener { dialog.dismiss() }
        })
        dialog.show()
    }

    private fun showQualityCardsDialog(targetUrl: String, pageTitle: String?) {
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = makeRoundedBg("#0B0F17", "#4D66E5DF", dp(20))
        }

        val cleanTitle = pageTitle?.replace(" - YouTube", "")?.trim().orEmpty()
        sheet.addView(TextView(this).apply {
            text = "Found Media · Choose Format"
            setTextColor(Color.parseColor("#D4FFFA"))
            textSize = 16.5f
        })

        val clen = CorsRangeWebViewInterceptor.extractClen(targetUrl)
        val subtitleText = buildString {
            if (clen > 0L) append("Detected Size: ${CorsRangeWebViewInterceptor.formatBytes(clen)} · ")
            append(if (targetUrl.length > 52) targetUrl.take(52) + "…" else targetUrl)
        }
        sheet.addView(TextView(this).apply {
            text = subtitleText
            setTextColor(Color.parseColor("#8DA4A7"))
            textSize = 11.5f
            setPadding(0, dp(4), 0, 0)
        })

        val renameInput = EditText(this).apply {
            setText(cleanTitle)
            hint = "Output filename (optional)"
            setTextColor(Color.parseColor("#EFFCF5"))
            setHintTextColor(Color.parseColor("#8DA4A7"))
            background = makeRoundedBg("#101622", "#4466E5DF", dp(12))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(12), 0, dp(14)) }
        }
        sheet.addView(renameInput)

        val modeNames = arrayOf("MP3 320K", "MP3 192K", "MP4 1080P", "MP4 720P", "MP4 480P")
        val modes = arrayOf("yt-mp3", "yt-mp3", "yt-mp4", "yt-mp4", "yt-mp4")
        val bitrates = intArrayOf(320, 192, 192, 192, 192)
        val heights = intArrayOf(0, 0, 1080, 720, 480)
        var selectedIdx = 0

        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val cardsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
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
                    dp(46)
                ).apply { marginEnd = dp(8) }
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

        val dialog = AlertDialog.Builder(this).setView(sheet).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        // Primary CTA: Download Now
        val btnDownloadNow = Button(this).apply {
            text = "⬇ Download Now to ${DownloadFolderStore.getLabel(this@YouTubeActivity)}"
            isAllCaps = false
            textSize = 13.5f
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply { topMargin = dp(16) }
            setOnClickListener {
                if (ConversionService.isConversionRunning()) {
                    Toast.makeText(this@YouTubeActivity, "A download is already in progress.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val svc = Intent(this@YouTubeActivity, ConversionService::class.java).apply {
                    action = ConversionService.ACTION_START
                    putExtra("input", targetUrl)
                    putExtra("mode", modes[selectedIdx])
                    putExtra("bitrate", bitrates[selectedIdx])
                    putExtra("quality", heights[selectedIdx])
                    putExtra("outName", renameInput.text.toString().trim())
                }
                ContextCompat.startForegroundService(this@YouTubeActivity, svc)
                Toast.makeText(this@YouTubeActivity, "Starting ${modeNames[selectedIdx]} download…", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        sheet.addView(btnDownloadNow)

        // Secondary Row: Background Ad-Free Stream + Open in Studio + Cancel
        val secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        val ytId = MediaLink.extractVideoId(targetUrl)
        if (ytId != null) {
            secondaryRow.addView(Button(this).apply {
                text = "▶ Play Audio"
                isAllCaps = false
                textSize = 12f
                setTextColor(Color.parseColor("#66E5DF"))
                background = makeRoundedBg("#142438", "#4D66E5DF", dp(12))
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) }
                setOnClickListener {
                    dialog.dismiss()
                    streamVideoInBackground(ytId, cleanTitle.ifBlank { "YouTube Audio" })
                }
            })
        }

        secondaryRow.addView(Button(this).apply {
            text = "🎛 Studio"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#EFFCF5"))
            background = makeRoundedBg("#142438", "#4D66E5DF", dp(12))
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                dialog.dismiss()
                sendToStudio(targetUrl)
            }
        })

        secondaryRow.addView(Button(this).apply {
            text = "Close"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            background = makeRoundedBg("#1A2332", "#3394A3B8", dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(46))
            setOnClickListener { dialog.dismiss() }
        })

        sheet.addView(secondaryRow)
        dialog.show()
    }

    private fun streamVideoInBackground(videoId: String, fallbackTitle: String) {
        Toast.makeText(this, "Starting ad-free background audio…", Toast.LENGTH_SHORT).show()
        bgExecutor.execute {
            val pair = YouTubeGatewayClient.resolveAudioStreamPair(videoId)
            var primary = pair.firstOrNull()
            val backup = pair.getOrNull(1)
            if (primary == null) {
                primary = SealYtDlpEngine.resolveAudioStreamFallback(this, videoId)
            }
            runOnUiThread {
                if (primary == null) {
                    Toast.makeText(this, "Could not resolve audio stream right now. Try Download MP3.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                ArmacoPlaybackService.openTrack(
                    context = this,
                    uri = Uri.parse(primary.streamUrl),
                    title = primary.title.ifBlank { fallbackTitle },
                    artist = primary.author,
                    queue = null,
                    speed = Float.NaN,
                    userAgent = primary.userAgent,
                    artworkUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    fallbackUrl = backup?.streamUrl,
                    fallbackUserAgent = backup?.userAgent,
                    videoId = videoId
                )
                Toast.makeText(this, "▶ Playing ad-free via ${primary.gatewayName}", Toast.LENGTH_SHORT).show()
            }
        }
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
            if (preferredPkg != null) customTabs.intent.setPackage(preferredPkg)
            customTabs.launchUrl(this, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Install Yandex Browser or Chrome for in-app Custom Tab.", Toast.LENGTH_LONG).show()
        }
    }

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

    private fun triggerBackgroundOrPipMiniPlayer() {
        val enteredPip = enterYouTubePipIfPossible()
        if (!enteredPip) {
            val ytId = MediaLink.extractVideoId(webView.url)
            if (ytId != null) {
                streamVideoInBackground(ytId, webView.title?.replace(" - YouTube", "")?.trim().orEmpty().ifBlank { "YouTube Audio" })
            } else {
                Toast.makeText(this, "Open any YouTube video to launch floating PiP mini-player.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enterYouTubePipIfPossible(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } catch (_: Exception) {
            false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val rv = ReVancedEngine.getSettings(this)
        val isVideoPage = MediaLink.extractVideoId(webView.url) != null || fullscreenView != null
        if (rv.backgroundPlayEnabled && isVideoPage) {
            enterYouTubePipIfPossible()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        }
        val chromeVis = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        topBar.visibility = chromeVis
        quickStripBar.visibility = chromeVis
        fabDownload.visibility = chromeVis
        if (isInPictureInPictureMode) {
            authNoticeBar.visibility = View.GONE
            downloadBanner.visibility = View.GONE
            webView.evaluateJavascript(
                "(function(){try{var v=document.querySelector('video');if(v){v.scrollIntoView({block:'start'});}}catch(e){}})();",
                null
            )
        }
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!inPip && !ReVancedEngine.getSettings(this).backgroundPlayEnabled) {
            webView.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        try { unregisterReceiver(conversionReceiver) } catch (_: Exception) {}
        bgExecutor.shutdownNow()
        exitFullscreenVideo()
        webView.stopLoading()
        webView.removeJavascriptInterface("TbStreamSniffer")
        (webView.parent as? ViewGroup)?.removeView(webView)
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
                "s.innerHTML='ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,ad-slot-renderer,.ad-showing .video-ads,.ytp-ad-overlay-container{display:none!important;}';" +
                "document.head&&document.head.appendChild(s);" +
                "setInterval(function(){" +
                "var skip=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button,.ytp-ad-skip-button-modern');" +
                "if(skip)skip.click();" +
                "var ad=document.querySelector('.ad-showing video');" +
                "if(ad&&isFinite(ad.duration)&&ad.duration>0){ad.currentTime=ad.duration;}" +
                "},500);" +
                "}catch(e){}})();"

        private const val PO_TOKEN_HARVEST_JS =
            "(function(){try{" +
                "var vd=(window.ytcfg&&window.ytcfg.get)?(window.ytcfg.get('VISITOR_DATA')||''):'';" +
                "if(vd&&window.TbStreamSniffer){window.TbStreamSniffer.onPoTokenHarvested('',vd);}" +
                "if(window.__tbPotIntercept)return;window.__tbPotIntercept=true;" +
                "var of=window.fetch;if(of){window.fetch=function(input,init){try{" +
                "var u=typeof input==='string'?input:(input&&input.url?input.url:'');" +
                "if(u.indexOf('youtubei/v1/player')!==-1&&init&&typeof init.body==='string'){" +
                "var b=JSON.parse(init.body);" +
                "var p=b&&b.serviceIntegrityDimensions&&b.serviceIntegrityDimensions.poToken;" +
                "var v=b&&b.context&&b.context.client&&b.context.client.visitorData;" +
                "if((p||v)&&window.TbStreamSniffer){window.TbStreamSniffer.onPoTokenHarvested(p||'',v||vd);}" +
                "}}catch(e){}return of.apply(this,arguments);};}" +
                "}catch(e){}})();"

        private const val HIDE_SHORTS_JS =
            "(function(){try{if(document.getElementById('tb-hide-shorts'))return;" +
                "var st=document.createElement('style');st.id='tb-hide-shorts';" +
                "st.innerHTML='ytm-reel-shelf-renderer,ytm-pivot-bar-item-renderer:has(.pivot-shorts),a[href*=\"/shorts/\"]{display:none!important;}';" +
                "document.head&&document.head.appendChild(st);}catch(e){}})();"

        private const val FAST_RENDER_OLED_JS =
            "(function(){try{if(document.getElementById('tb-fast-render-oled'))return;" +
                "var st=document.createElement('style');st.id='tb-fast-render-oled';" +
                "st.innerHTML='html,body{background:#07090E!important;-webkit-overflow-scrolling:touch;}" +
                "video{transform:translateZ(0);will-change:transform;}" +
                "ytm-mealbar-promo-renderer,ytm-app-banner-renderer,ytm-promoted-video-renderer,.open-app-button,.yt-upsell-dialog-renderer,ytm-statement-banner-renderer{display:none!important;}';" +
                "document.head&&document.head.appendChild(st);}catch(e){}})();"

        private const val BG_PLAY_JS =
            "(function(){try{if(window.__tbBgPlay)return;window.__tbBgPlay=true;" +
                "Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});" +
                "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});" +
                "document.addEventListener('visibilitychange',function(e){e.stopImmediatePropagation();},true);" +
                "}catch(e){}})();"

        private const val SPONSORBLOCK_RUNNER_JS =
            "(function(){try{if(window.__tbSbTimer)return;window.__tbSbLastEnd=-1;" +
                "window.__tbSbTimer=setInterval(function(){" +
                "var v=document.querySelector('video');var segs=window.__tbSponsorSegments;" +
                "if(!v||v.paused||!Array.isArray(segs))return;" +
                "var t=v.currentTime;" +
                "for(var i=0;i<segs.length;i++){var s=segs[i];" +
                "if(t>=s.start&&t<s.end-0.4&&window.__tbSbLastEnd!==s.end){" +
                "window.__tbSbLastEnd=s.end;v.currentTime=s.end;" +
                "if(window.TbStreamSniffer){window.TbStreamSniffer.onSponsorSkipped(s.label||s.category);}" +
                "break;}}},400);}catch(e){}})();"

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
