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
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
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
import androidx.lifecycle.lifecycleScope
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * SuperX-Grade Ad-Free YouTube & Multi-Site Media Browser (ARMaco Liquid 3D):
 * - Pill address bar with Sidebar Drawer toggle (☰), Back, YT Home, inline clear (X), and live Ad-Block pill.
 * - Animated Slide-Out Liquid Sidebar Drawer housing Google One-Login, Playback Speed (0.75×–2.0×),
 *   Background/PiP Mini-Player, Desktop Mode, MG ARMAC-O System Audio, Ad Shield, Stream Suite, and Quick Sites.
 * - True fullscreen HTML5 video playback support (onShowCustomView/onHideCustomView).
 * - Live in-browser ConversionService progress banner with Cancel & Open-in-Studio actions.
 * - Dual-layer stream sniffer (normalized + deduplicated full-file streams with real MB sizes).
 * - Styled dark ARMaco Quality Card sheet with 1-tap Ad-Free Background Stream, MP3/MP4 Download, and Studio Handoff.
 */
class YouTubeActivity : AppCompatActivity() {

    private lateinit var themeSpec: LiquidThemePalette.Spec
    private lateinit var rootFrame: FrameLayout
    private lateinit var browserColumn: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomNavBar: LinearLayout
    private lateinit var webView: WebView
    private lateinit var addressBar: EditText
    private lateinit var addrPillContainer: LinearLayout
    private lateinit var addrLeadingIcon: android.widget.ImageView
    private lateinit var homeBrandWrap: FrameLayout
    private lateinit var homeBrandView: android.widget.ImageView
    private lateinit var btnAdBlock: LinearLayout
    private lateinit var adBlockIconView: android.widget.ImageView
    private lateinit var adBlockLabelView: TextView
    private lateinit var fabDownload: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var authNoticeBar: LinearLayout
    private lateinit var downloadBanner: LinearLayout
    private lateinit var downloadBannerText: TextView
    private lateinit var downloadBannerProgress: ProgressBar
    private lateinit var downloadBannerAction: Button
    private lateinit var gestureHudPill: TextView

    // Slide-out Liquid Navigation Sidebar Drawer
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerAccountBox: LinearLayout
    private lateinit var drawerBtnForward: View
    private lateinit var drawerDesktopTitle: TextView
    private lateinit var drawerDesktopSub: TextView
    private lateinit var drawerDesktopIcon: android.widget.ImageView
    private lateinit var drawerAdShieldSub: TextView
    private lateinit var drawerClearSub: TextView
    private val drawerSpeedButtons = LinkedHashMap<Float, Button>()
    private var isDrawerOpen = false
    private var sidebarBuilt = false
    private var drawerWidthPx = 0

    private val navTabViews = LinkedHashMap<String, LinearLayout>()
    private var activeNavKey: String = "home"
    @Volatile
    private var lastLoadedUrl: String = HOME_URL
    private var isBrowserLaunchMode: Boolean = false
    private var cleanMobileUserAgent: String? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var activeChromeClient: WebChromeClient? = null
    private var desktopMode = false
    private var playbackSpeed: Float = 1.0f
    private var lastReVancedVideoId: String? = null
    private var lastFullBootUrl: String? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val pendingAdPillRefresh = Runnable {
        if (!isFinishing && !isDestroyed) refreshAdBlockPill()
    }
    private val pendingFabRefresh = Runnable {
        if (!isFinishing && !isDestroyed) refreshFab()
    }
    private val pendingCookieFlush = Runnable {
        runBgSafe { try { CookieManager.getInstance().flush() } catch (_: Exception) {} }
    }
    private val blockedAdsCount = AtomicInteger(0)
    private val lastAdPillUpdateMs = AtomicLong(0L)
    private val bgExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread({
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            r.run()
        }, "tb-yt-bg").apply { isDaemon = true }
    }
    private var rendererCrashCount: Int = 0
    private var lastRendererCrashMs: Long = 0L
    private var lightweightCompositing: Boolean = false
    private val transparentVideoPoster: Bitmap by lazy {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    @Volatile
    private var adBlockEnabled = true
    private var mediaSession: MediaSession? = null
    @Volatile
    private var isWebVideoPlaying = false
    @Volatile
    private var activeVideoTitle: String = "TigerBeats YouTube"
    private val detected = LinkedHashMap<String, Pair<String, String>>()

    private val conversionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getStringExtra("state").orEmpty()
            val message = intent.getStringExtra("message").orEmpty()
            val progress = intent.getIntExtra("progress", 0)
            val savedUri = intent.getStringExtra("uri").orEmpty()
            DownloadQueueManager.onServiceBroadcast(applicationContext, state, message, progress, savedUri)
            updateDownloadBanner(state, message, progress, savedUri)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        themeSpec = LiquidThemePalette.forContext(this)
        val barStyle = if (themeSpec.isLightSystemBars) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)
        WebViewRenderGuard.pruneInvalidVariationSeeds(applicationContext)
        YouTubeGatewayClient.bindContext(this)
        adBlockEnabled = UBlockLiteEngine.getConfig(this).enabled
        playbackSpeed = normalizePlaybackSpeed(
            getSharedPreferences(YT_PREFS_NAME, MODE_PRIVATE).getFloat(KEY_PLAYBACK_SPEED, 1.0f)
        )
        runBgSafe {
            try { UBlockLiteEngine.ensureLoaded(applicationContext) } catch (_: Throwable) {}
            try { YouTubeGatewayClient.warmupYouTubeConnections() } catch (_: Throwable) {}
        }

        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.Q..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = themeSpec.isLightSystemBars
            isAppearanceLightNavigationBars = themeSpec.isLightSystemBars
        }

        val accent = themeSpec.accentColor
        val surfaceBar = if (themeSpec.isLightSystemBars) themeSpec.surfaceStartColor else themeSpec.surfaceStartColor
        val pillFill = if (themeSpec.isLightSystemBars) Color.parseColor("#FFFFFF") else themeSpec.windowBgColor
        val btnFill = if (themeSpec.isLightSystemBars) Color.parseColor("#FCE7F3") else LiquidThemePalette.withAlpha(accent, 28)
        val strokeSoft = LiquidThemePalette.withAlpha(accent, if (themeSpec.isLightSystemBars) 90 else 80)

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

        // Sculpted 3D Liquid-Glass Top Link Entry Header (matched to app's 3D crystal icons)
        val isLight = themeSpec.isLightSystemBars
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = makeLiquidGlassBarDrawable(isLight, accent, dp(22))
            setPadding(dp(6), dp(4), dp(6), dp(5))
            elevation = 16f
        }
        topBar = top

        lateinit var btnGo: LinearLayout

        // 3D Sculpted Sidebar Menu Button
        val btnSidebar = FrameLayout(this).apply {
            contentDescription = "Open options sidebar"
            isClickable = true
            isFocusable = true
            background = make3dIconSocketDrawable(isLight, Color.parseColor("#818CF8"), dp(15))
            setOnClickListener { toggleSidebar() }
            attachBouncePress(this)
            addView(
                android.widget.ImageView(this@YouTubeActivity).apply {
                    setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.NAV_MENU, 28f))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
            )
        }

        // 3D Sculpted Back Button
        val btnBack = FrameLayout(this).apply {
            contentDescription = "Back"
            isClickable = true
            isFocusable = true
            background = make3dIconSocketDrawable(isLight, Color.parseColor("#94A3B8"), dp(14))
            setOnClickListener {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
            attachBouncePress(this)
            addView(
                android.widget.ImageView(this@YouTubeActivity).apply {
                    setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.NAV_BACK, 24f))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            )
        }

        // Signature 3D Titanium-Ruby YouTube Crystal (switches to 3D Liquid Sapphire Orb in Browser Mode)
        homeBrandView = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_youtube_fg)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "YouTube Home"
        }
        val btnHome = FrameLayout(this).apply {
            contentDescription = "YouTube Home"
            isClickable = true
            isFocusable = true
            background = make3dIconSocketDrawable(isLight, Color.parseColor("#EF4444"), dp(15))
            setOnClickListener {
                val target = if (isBrowserLaunchMode) "https://www.google.com/" else HOME_URL
                navigateOrScrollTop("home", target)
            }
            attachBouncePress(this)
            addView(homeBrandView, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        }
        homeBrandWrap = btnHome

        // Recessed 3D Glass-Well Address & Search Entry Pill
        val addrPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = makeAddressWellDrawable(isLight, accent, focused = false)
            setPadding(dp(7), dp(2), dp(4), dp(2))
        }
        addrPillContainer = addrPill
        val pillLp = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            setMargins(dp(5), 0, dp(5), 0)
        }

        addrLeadingIcon = android.widget.ImageView(this).apply {
            setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.SEARCH_GLASS, 22f))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun submitAddressBarInput() {
            // Capture typed text BEFORE hiding keyboard / clearing focus so OnFocusChangeListener cannot wipe it!
            val rawInput = addressBar.text?.toString()?.trim().orEmpty()
            hideKeyboard(addressBar)
            if (rawInput.isNotEmpty()) {
                loadInput(rawInput)
            }
        }

        addressBar = EditText(this).apply {
            isSingleLine = true
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(if (isLight) Color.parseColor("#1E1B2E") else Color.parseColor("#F8FAFC"))
            setHintTextColor(if (isLight) Color.parseColor("#64748B") else Color.parseColor("#94A3B8"))
            hint = "Search or enter URL…"
            textSize = 13.5f
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(6), 0, dp(4), 0)
            setOnFocusChangeListener { _, hasFocus ->
                val chromeVis = if (hasFocus) View.GONE else View.VISIBLE
                btnSidebar.visibility = chromeVis
                btnHome.visibility = chromeVis
                btnAdBlock.visibility = chromeVis
                btnGo.visibility = if (hasFocus) View.VISIBLE else View.GONE
                addrPillContainer.background = makeAddressWellDrawable(isLight, accent, focused = hasFocus)
                if (hasFocus) {
                    val current = lastLoadedUrl
                    val query = extractYouTubeSearchQuery(current)
                    if (!query.isNullOrBlank()) {
                        setText(query)
                        setSelection(text.length)
                    } else if (current != HOME_URL && !current.startsWith("https://m.youtube.com/feed/")) {
                        setText(current)
                        selectAll()
                    }
                    addrLeadingIcon.setImageDrawable(
                        Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.SEARCH_GLASS, 22f)
                    )
                } else {
                    syncAddressBarDisplay(lastLoadedUrl)
                }
            }
            setOnEditorActionListener { _, actionId, event ->
                val isSubmitAction = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_NEXT ||
                    (actionId == EditorInfo.IME_NULL && (event == null || event.action == KeyEvent.ACTION_DOWN))
                if (isSubmitAction) {
                    submitAddressBarInput()
                    true
                } else {
                    false
                }
            }
            setOnKeyListener { _, keyCode, event ->
                if ((keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                    event?.action == KeyEvent.ACTION_DOWN
                ) {
                    submitAddressBarInput()
                    true
                } else {
                    false
                }
            }
        }

        // Sculpted 3D Clear Button
        val btnClear = FrameLayout(this).apply {
            contentDescription = "Clear address bar"
            isClickable = true
            isFocusable = true
            attachBouncePress(this)
            setOnClickListener {
                addressBar.setText("")
                addressBar.requestFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(addressBar, InputMethodManager.SHOW_IMPLICIT)
            }
            addView(
                android.widget.ImageView(this@YouTubeActivity).apply {
                    setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.CLEAR_X, 20f))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            )
        }

        // Glossy 3D Ruby Go Pill (shown when address bar is focused)
        btnGo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = "Go to address or search"
            isClickable = true
            isFocusable = true
            background = makeGlossyActionPillDrawable(
                Color.parseColor("#FF4D6D"),
                Color.parseColor("#BE123C"),
                Color.parseColor("#FFFFCCD5"),
                dp(15)
            )
            setPadding(dp(8), dp(2), dp(10), dp(2))
            elevation = 8f
            visibility = View.GONE
            attachBouncePress(this)
            setOnClickListener { submitAddressBarInput() }
            addView(
                android.widget.ImageView(this@YouTubeActivity).apply {
                    setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.GO_ARROW, 18f))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(3) }
            )
            addView(
                TextView(this@YouTubeActivity).apply {
                    text = "Go"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
            )
        }

        addrPill.addView(addrLeadingIcon, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(2) })
        addrPill.addView(addressBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addrPill.addView(btnClear, LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.MATCH_PARENT))
        addrPill.addView(btnGo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginStart = dp(2)
        })

        // Sculpted 3D Ad Shield Chip with real 3D Shield badge + live blocked count
        adBlockIconView = android.widget.ImageView(this).apply {
            setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.AD_SHIELD, 22f))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        adBlockLabelView = TextView(this).apply {
            text = "ON"
            textSize = 10.5f
            maxLines = 1
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(4), 0, dp(2), 0)
        }
        btnAdBlock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = "MGarmac-o Ad Shield settings"
            isClickable = true
            isFocusable = true
            setPadding(dp(6), dp(4), dp(8), dp(4))
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            elevation = 6f
            attachBouncePress(this)
            setOnClickListener { showUBlockLiteSheet() }
            addView(adBlockIconView, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(adBlockLabelView)
        }
        refreshAdBlockPill()

        top.addView(btnSidebar, LinearLayout.LayoutParams(dp(42), dp(48)).apply { marginEnd = dp(3) })
        top.addView(btnBack, LinearLayout.LayoutParams(dp(36), dp(48)).apply { marginEnd = dp(3) })
        top.addView(btnHome, LinearLayout.LayoutParams(dp(42), dp(48)))
        top.addView(addrPill, pillLp)
        top.addView(btnAdBlock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))

        // Native YouTube-App Bottom Navigation Bar (Home · Shorts · Subs · Music · Library · DAW)
        bottomNavBar = buildYouTubeBottomNavBar()

        // Unobtrusive helper strip shown only on Google Sign-In pages
        authNoticeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        val noticeText = TextView(this).apply {
            val fbUser = runCatching { FirebaseAuthManager.currentUser() }.getOrNull()
            val unifiedEmail = fbUser?.email?.takeIf { it.isNotBlank() }
                ?: runCatching { GoogleDriveBackupManager.getCachedAccount(this@YouTubeActivity).email }.getOrDefault("")
            text = if (unifiedEmail.isNotBlank()) {
                "One Login active ($unifiedEmail). If Google prompts, open Browser Tab:"
            } else {
                "Sign in smoothly — open in-app Browser Tab if Google blocks embedded login:"
            }
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
        }
        val noticeAction = Button(this).apply {
            text = "Browser Tab"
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

        val createdWebView = try {
            WebView(this)
        } catch (err: Throwable) {
            Toast.makeText(this, "WebView unavailable: ${err.message ?: "please retry"}", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        webView = createdWebView.apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(themeSpec.windowBgColor)
            overScrollMode = View.OVER_SCROLL_NEVER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
        }

        UBlockLiteEngine.ensureLoaded(this)
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull()
        cookieManager?.setAcceptCookie(true)
        // YouTube & Google Sign-In require 3rd-party session cookies on real devices; onPageStarted tightens for non-Google sites
        cookieManager?.setAcceptThirdPartyCookies(webView, true)

        lightweightCompositing = WebViewRenderGuard.configureSafeLayer(webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            offscreenPreRaster = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            @Suppress("DEPRECATION")
            saveFormData = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            val defaultUa = userAgentString.orEmpty()
            if (defaultUa.isNotBlank()) {
                val cleanedUa = defaultUa
                    .replace("; wv)", ")")
                    .replace("Version/4.0 ", "")
                cleanMobileUserAgent = cleanedUa
                userAgentString = cleanedUa
            }
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
        }

        webView.addJavascriptInterface(ReadOnlySnifferBridge(), "TbStreamSniffer")

        val chromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap = transparentVideoPoster

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tempWebView = WebView(this@YouTubeActivity)
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(popupView: WebView, request: WebResourceRequest): Boolean {
                        val popupUrl = request.url?.toString().orEmpty().trim()
                        if (popupUrl.isNotEmpty()) {
                            val redir = UBlockLiteEngine.evaluateRedirect(popupUrl, lastLoadedUrl, isUserGesture)
                            if (redir.blocked) {
                                UBlockLiteEngine.recordRedirectBlocked(this@YouTubeActivity)
                                blockedAdsCount.set(UBlockLiteEngine.getSessionBlockedCount())
                                scheduleAdPillRefresh()
                                showHudMessage("🛡 Blocked unwanted popup (${redir.listName})")
                            } else if (isSafeHttpsUrl(popupUrl)) {
                                if (isGoogleAuthUrl(popupUrl)) {
                                    webView.loadUrl(popupUrl)
                                } else {
                                    webView.loadUrl(UBlockLiteEngine.stripTrackingParams(popupUrl), PRIVACY_HEADERS)
                                }
                            }
                        }
                        try { popupView.destroy() } catch (_: Throwable) {}
                        return true
                    }
                }
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }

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
                if (isDrawerOpen) closeSidebar(immediate = true)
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
        activeChromeClient = chromeClient
        webView.webChromeClient = chromeClient

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url?.toString().orEmpty()
                if (!isGoogleAuthUrl(url) && !isGoogleAuthUrl(lastLoadedUrl)) {
                    val decision = UBlockLiteEngine.evaluateRequest(url, lastLoadedUrl)
                    if (decision.blocked) {
                        val count = UBlockLiteEngine.recordBlocked(this@YouTubeActivity, 1)
                        blockedAdsCount.set(count)
                        val nowMs = System.currentTimeMillis()
                        val prev = lastAdPillUpdateMs.get()
                        if (nowMs - prev >= 350L && lastAdPillUpdateMs.compareAndSet(prev, nowMs)) {
                            scheduleAdPillRefresh()
                        }
                        if (url.contains("/youtubei/v1/player/ad_break", ignoreCase = true)) {
                            return CorsRangeWebViewInterceptor.emptyJsonBlockedResponse()
                        }
                        return CorsRangeWebViewInterceptor.emptyBlockedResponse()
                    }
                }
                registerIfMedia(url)
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view == null || isFinishing || isDestroyed) return
                if (!url.isNullOrBlank()) {
                    lastLoadedUrl = url
                }
                val isAuth = isGoogleAuthUrl(url)
                val isGoogleOrYt = isYouTubeOrGoogleDomain(url)
                val cfg = UBlockLiteEngine.ensureLoaded(this@YouTubeActivity)
                // Allow 3rd-party cookies on Google Auth & YouTube session handshake (needed on real devices);
                // block 3rd-party cookies on all other sites when privacy toggle is active.
                try {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(
                        view,
                        isAuth || isGoogleOrYt || !cfg.blockThirdPartyCookies
                    )
                } catch (_: Throwable) {}
                if (isAuth) return
                // Inject JSON/property ad-stripper & privacy hardening BEFORE YouTube runs player bootstrap
                injectReVancedEnhancements(view, url, forceFull = true)
                lastFullBootUrl = url
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val targetUrl = request.url?.toString().orEmpty().trim()
                if (targetUrl.isEmpty() || targetUrl == "about:blank" || targetUrl == "about:srcdoc") {
                    return false
                }
                val redir = UBlockLiteEngine.evaluateRedirect(targetUrl, lastLoadedUrl, request.hasGesture())
                if (redir.blocked) {
                    UBlockLiteEngine.recordRedirectBlocked(this@YouTubeActivity)
                    blockedAdsCount.set(UBlockLiteEngine.getSessionBlockedCount())
                    refreshAdBlockPill()
                    showHudMessage("🛡 Blocked redirect (${redir.listName})")
                    return true
                }
                if (isSafeHttpsUrl(targetUrl)) {
                    if (!isGoogleAuthUrl(targetUrl)) {
                        val cleaned = UBlockLiteEngine.stripTrackingParams(targetUrl)
                        if (cleaned != targetUrl) {
                            UBlockLiteEngine.recordBlocked(this@YouTubeActivity, 1)
                            view.loadUrl(cleaned, PRIVACY_HEADERS)
                            return true
                        }
                    }
                    return false
                }

                // Auto-upgrade public HTTP links (e.g. legacy redirects) to HTTPS
                if (targetUrl.startsWith("http://", ignoreCase = true)) {
                    val upgraded = UBlockLiteEngine.stripTrackingParams("https://" + targetUrl.substring(7))
                    if (isSafeHttpsUrl(upgraded) && !UBlockLiteEngine.evaluateRiskySite(upgraded).blocked) {
                        view.loadUrl(upgraded, PRIVACY_HEADERS)
                        return true
                    }
                }

                // Gracefully unwrap intent:// links via their safe HTTPS fallback URL (common on YouTube & Google sign-in)
                if (targetUrl.startsWith("intent://", ignoreCase = true)) {
                    try {
                        val parsedIntent = Intent.parseUri(targetUrl, Intent.URI_INTENT_SCHEME)
                        val fallback = parsedIntent.getStringExtra("browser_fallback_url")
                        if (!fallback.isNullOrBlank() && isSafeHttpsUrl(fallback) && !UBlockLiteEngine.evaluateRiskySite(fallback).blocked) {
                            if (isGoogleAuthUrl(fallback)) {
                                view.loadUrl(fallback)
                            } else {
                                view.loadUrl(UBlockLiteEngine.stripTrackingParams(fallback), PRIVACY_HEADERS)
                            }
                            return true
                        }
                        val dataUrl = parsedIntent.dataString
                        if (!dataUrl.isNullOrBlank() && isSafeHttpsUrl(dataUrl) && !UBlockLiteEngine.evaluateRiskySite(dataUrl).blocked) {
                            if (isGoogleAuthUrl(dataUrl)) {
                                view.loadUrl(dataUrl)
                            } else {
                                view.loadUrl(UBlockLiteEngine.stripTrackingParams(dataUrl), PRIVACY_HEADERS)
                            }
                            return true
                        }
                    } catch (_: Exception) {}
                    return true
                }

                Toast.makeText(this@YouTubeActivity, "Blocked non-HTTPS or private link.", Toast.LENGTH_SHORT).show()
                return true
            }

            override fun onSafeBrowsingHit(
                view: WebView,
                request: WebResourceRequest,
                threatType: Int,
                callback: SafeBrowsingResponse
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    callback.backToSafety(true)
                }
                val count = UBlockLiteEngine.recordBlocked(this@YouTubeActivity, 1)
                blockedAdsCount.set(count)
                refreshAdBlockPill()
                showHudMessage("🛡 Safe Browsing blocked a dangerous site")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (isFinishing || isDestroyed) return
                scheduleCookieFlush()
                if (!url.isNullOrBlank()) {
                    lastLoadedUrl = url
                    syncAddressBarDisplay(url)
                    syncBottomNavSelection(url)
                }
                val isAuth = isGoogleAuthUrl(url)
                authNoticeBar.visibility = if (isAuth) View.VISIBLE else View.GONE
                if (!isAuth) {
                    val needFull = lastFullBootUrl != url
                    injectReVancedEnhancements(view, url, forceFull = needFull)
                    lastFullBootUrl = url
                }
                refreshAdBlockPill()
                refreshFab()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (isFinishing || isDestroyed) return
                if (!url.isNullOrBlank()) {
                    lastLoadedUrl = url
                    syncAddressBarDisplay(url)
                    syncBottomNavSelection(url)
                }
                val isAuth = isGoogleAuthUrl(url)
                authNoticeBar.visibility = if (isAuth) View.VISIBLE else View.GONE
                if (!isAuth) {
                    injectReVancedEnhancements(view, url, forceFull = isReload)
                }
                scheduleFabRefresh()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && !isFinishing && !isDestroyed) {
                    Toast.makeText(this@YouTubeActivity, R.string.yt_load_error, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val now = System.currentTimeMillis()
                if (now - lastRendererCrashMs > 15_000L) rendererCrashCount = 0
                lastRendererCrashMs = now
                rendererCrashCount += 1
                val lastUrl = view.url?.takeIf { isSafeHttpsUrl(it) } ?: lastLoadedUrl.takeIf { isSafeHttpsUrl(it) } ?: HOME_URL
                val savedChrome = activeChromeClient
                lastFullBootUrl = null
                try {
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                } catch (_: Exception) {}
                if (rendererCrashCount > 2) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@YouTubeActivity, "Web renderer restarted too many times. Returning to Studio.", Toast.LENGTH_SHORT).show()
                    }
                    finish()
                    return true
                }
                if (!isFinishing && !isDestroyed) {
                    val cfg = UBlockLiteEngine.ensureLoaded(this@YouTubeActivity)
                    val isAuth = isGoogleAuthUrl(lastUrl)
                    val isGoogleOrYt = isYouTubeOrGoogleDomain(lastUrl)
                    val replacement = WebView(this@YouTubeActivity).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                        setBackgroundColor(themeSpec.windowBgColor)
                        overScrollMode = View.OVER_SCROLL_NEVER
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                        }
                        lightweightCompositing = WebViewRenderGuard.configureSafeLayer(this)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        settings.databaseEnabled = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.loadsImagesAutomatically = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.offscreenPreRaster = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.setGeolocationEnabled(false)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            settings.safeBrowsingEnabled = true
                        }
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(true)
                        settings.userAgentString = if (desktopMode) {
                            DESKTOP_CHROME_UA
                        } else {
                            cleanMobileUserAgent ?: settings.userAgentString
                        }
                        try {
                            CookieManager.getInstance().setAcceptThirdPartyCookies(
                                this,
                                isAuth || isGoogleOrYt || !cfg.blockThirdPartyCookies
                            )
                        } catch (_: Throwable) {}
                        addJavascriptInterface(ReadOnlySnifferBridge(), "TbStreamSniffer")
                        if (savedChrome != null) webChromeClient = savedChrome
                    }
                    replacement.webViewClient = this
                    replacement.setDownloadListener { dlUrl, ua, disposition, mime, _ ->
                        val guessedName = runCatching {
                            android.webkit.URLUtil.guessFileName(dlUrl, disposition, mime)
                        }.getOrNull()
                        ExternalDownloaderBridge.dispatchDownload(
                            context = this@YouTubeActivity,
                            url = dlUrl,
                            refererUrl = lastLoadedUrl,
                            userAgent = ua,
                            suggestedFilename = guessedName,
                            mimeType = mime
                        )
                    }
                    webView = replacement
                    attachVancedSwipeGestures(replacement)
                    contentFrame.addView(replacement, 0)
                    if (isAuth) {
                        replacement.loadUrl(lastUrl)
                    } else {
                        replacement.loadUrl(lastUrl, PRIVACY_HEADERS)
                    }
                }
                return true
            }
        }

        webView.setDownloadListener { dlUrl, ua, disposition, mime, _ ->
            val guessedName = runCatching {
                android.webkit.URLUtil.guessFileName(dlUrl, disposition, mime)
            }.getOrNull()
            ExternalDownloaderBridge.dispatchDownload(
                context = this@YouTubeActivity,
                url = dlUrl,
                refererUrl = lastLoadedUrl,
                userAgent = ua,
                suggestedFilename = guessedName,
                mimeType = mime
            )
        }

        // Glowing Theme-Matched Floating Download Pill with Live Media Counter
        fabDownload = Button(this).apply {
            text = "⬇"
            contentDescription = "Detected media streams and download options"
            textSize = 15f
            isAllCaps = false
            setTextColor(themeSpec.playIconTintColor)
            background = makeThemedBg(
                themeSpec.accentColor,
                LiquidThemePalette.withAlpha(Color.WHITE, 180),
                dp(26)
            )
            minWidth = dp(52)
            minHeight = dp(52)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            elevation = 16f
            setOnClickListener { showFoundMediaSheet() }
        }
        val fabLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            setMargins(0, 0, dp(14), dp(14))
        }

        gestureHudPill = TextView(this).apply {
            setTextColor(themeSpec.titleColor)
            textSize = 13.5f
            background = makeThemedBg(
                LiquidThemePalette.withAlpha(themeSpec.surfaceStartColor, 232),
                LiquidThemePalette.withAlpha(themeSpec.accentColor, 170),
                dp(18)
            )
            setPadding(dp(16), dp(9), dp(16), dp(9))
            visibility = View.GONE
            elevation = 24f
        }
        val hudLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(24) }

        attachVancedSwipeGestures(webView)

        contentFrame.addView(webView)
        contentFrame.addView(fabDownload, fabLp)
        contentFrame.addView(gestureHudPill, hudLp)

        browserColumn.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(8), dp(5), dp(8), dp(4))
        })
        browserColumn.addView(authNoticeBar)
        browserColumn.addView(downloadBanner)
        browserColumn.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3)))
        browserColumn.addView(contentFrame)
        browserColumn.addView(bottomNavBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(68)).apply {
            setMargins(dp(8), dp(2), dp(8), dp(8))
        })

        rootFrame.addView(browserColumn)
        setContentView(rootFrame)

        // Build the heavy 3D sidebar drawer after first frame so opening YouTube directly is instant
        rootFrame.post {
            if (!isFinishing && !isDestroyed) ensureSidebarBuilt()
        }

        ContextCompat.registerReceiver(
            this,
            conversionReceiver,
            IntentFilter(ConversionService.ACTION_BROADCAST_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isDrawerOpen) {
                    closeSidebar()
                } else if (fullscreenView != null) {
                    exitFullscreenVideo()
                } else if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        isBrowserLaunchMode = intent?.getBooleanExtra(EXTRA_BROWSER_MODE, false) == true
        syncBrandChromeMode()
        val defaultStartUrl = if (isBrowserLaunchMode) "https://www.google.com/" else HOME_URL
        val startUrl = intent?.getStringExtra(EXTRA_INITIAL_URL)?.takeIf { isSafeHttpsUrl(it) } ?: defaultStartUrl
        lastLoadedUrl = startUrl
        if (isBrowserLaunchMode && ::addressBar.isInitialized) {
            addressBar.hint = "Search the web or enter URL…"
        }
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.post {
                if (!isFinishing && !isDestroyed) loadInput(startUrl)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra(EXTRA_BROWSER_MODE)) {
            isBrowserLaunchMode = intent.getBooleanExtra(EXTRA_BROWSER_MODE, false)
            syncBrandChromeMode()
            if (::addressBar.isInitialized) {
                addressBar.hint = if (isBrowserLaunchMode) "Search the web or enter URL…" else "Search or enter URL…"
            }
        }
        val nextUrl = intent.getStringExtra(EXTRA_INITIAL_URL)?.takeIf { isSafeHttpsUrl(it) } ?: return
        if (::webView.isInitialized && (nextUrl != lastLoadedUrl || intent.hasExtra(EXTRA_BROWSER_MODE))) {
            lastLoadedUrl = nextUrl
            loadInput(nextUrl)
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

    private fun buildYouTubeBottomNavBar(): LinearLayout {
        val isLight = themeSpec.isLightSystemBars
        val accent = themeSpec.accentColor
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            // Sculpted 3D liquid-glass floating taskbar dock matching the top link entry capsule
            background = makeLiquidGlassBarDrawable(isLight, accent, dp(24))
            setPadding(dp(6), dp(5), dp(6), dp(6))
            elevation = 18f
        }
        val rv = ReVancedEngine.getSettings(this)
        val tabs = listOf(
            Triple("home", Liquid3dIconKind.TAB_HOME, "Home") to "https://m.youtube.com/",
            Triple("shorts", Liquid3dIconKind.TAB_SHORTS, "Shorts") to "https://m.youtube.com/shorts",
            Triple("subs", Liquid3dIconKind.TAB_SUBS, "Subs") to "https://m.youtube.com/feed/subscriptions",
            Triple("music", Liquid3dIconKind.YT_MUSIC, "Music") to "https://music.youtube.com/",
            Triple("library", Liquid3dIconKind.TAB_LIBRARY, "Library") to "https://m.youtube.com/feed/library"
        )
        navTabViews.clear()
        for ((meta, url) in tabs) {
            val (key, iconKind, label) = meta
            val tabView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = label
                isClickable = true
                isFocusable = true
                visibility = if (key == "shorts" && rv.hideShortsEnabled) View.GONE else View.VISIBLE
                setPadding(dp(2), dp(4), dp(2), dp(3))
                setOnClickListener { navigateOrScrollTop(key, url) }
                attachBouncePress(this)
            }
            val iconView = android.widget.ImageView(this).apply {
                setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, iconKind, 28f))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }
            val labelTv = TextView(this).apply {
                text = label
                textSize = 9.5f
                gravity = Gravity.CENTER
                maxLines = 1
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                letterSpacing = 0.01f
            }
            val activeDot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                visibility = View.INVISIBLE
            }
            tabView.addView(iconView, LinearLayout.LayoutParams(dp(28), dp(28)).apply { bottomMargin = dp(1) })
            tabView.addView(labelTv)
            tabView.addView(activeDot, LinearLayout.LayoutParams(dp(12), dp(2.5f.toInt().coerceAtLeast(3))).apply {
                topMargin = dp(1)
            })
            navTabViews[key] = tabView
            bar.addView(tabView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }

        // Subtle metallic specular hairline separating feed tabs from Studio DAW crystal
        val divider = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.TRANSPARENT,
                    if (isLight) Color.parseColor("#5594A3B8") else Color.parseColor("#66CBD5E1"),
                    Color.TRANSPARENT
                )
            )
        }
        bar.addView(divider, LinearLayout.LayoutParams(dp(1), dp(32)).apply {
            setMargins(dp(3), 0, dp(4), 0)
        })

        // Sculpted 3D Amethyst Crystal 1-tap return pill to Studio DAW
        val dawTab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            contentDescription = "Back to Studio DAW"
            isClickable = true
            isFocusable = true
            background = makeGlossyActionPillDrawable(
                Color.parseColor("#5B349A"),
                Color.parseColor("#211245"),
                Color.parseColor("#DDD6FE"),
                dp(18)
            )
            elevation = 8f
            setPadding(dp(2), dp(4), dp(2), dp(3))
            attachBouncePress(this)
            setOnClickListener { openStudioDawDirectly() }
        }
        dawTab.addView(android.widget.ImageView(this).apply {
            setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.STUDIO_DAW, 28f))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { bottomMargin = dp(1) })
        dawTab.addView(TextView(this).apply {
            text = "DAW"
            textSize = 9.5f
            setTextColor(Color.parseColor("#F5F3FF"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            letterSpacing = 0.04f
        })
        bar.addView(dawTab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        updateBottomNavStyles()
        return bar
    }

    private fun openStudioDawDirectly() {
        val dawIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_in_studio_daw", true)
        }
        startActivity(dawIntent)
        finish()
    }

    private fun navigateOrScrollTop(tabKey: String, targetUrl: String) {
        if (activeNavKey == tabKey && (lastLoadedUrl.startsWith(targetUrl) || (tabKey == "home" && lastLoadedUrl.trimEnd('/') == HOME_URL.trimEnd('/')))) {
            webView.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'});", null)
            return
        }
        activeNavKey = tabKey
        updateBottomNavStyles()
        loadInput(targetUrl)
    }

    private fun syncBottomNavSelection(url: String) {
        val lower = url.lowercase()
        activeNavKey = when {
            lower.contains("music.youtube.com") -> "music"
            lower.contains("/shorts") -> "shorts"
            lower.contains("/feed/subscriptions") -> "subs"
            lower.contains("/feed/library") || lower.contains("/feed/you") || lower.contains("/feed/history") -> "library"
            else -> "home"
        }
        updateBottomNavStyles()
    }

    private fun updateBottomNavStyles() {
        val isLight = themeSpec.isLightSystemBars
        for ((key, tab) in navTabViews) {
            val isActive = key == activeNavKey
            val tabColor = when (key) {
                "shorts" -> Color.parseColor("#FF4D6D")
                "subs" -> Color.parseColor("#34D399")
                "music" -> Color.parseColor("#F43F5E")
                "library" -> Color.parseColor("#FBBF24")
                else -> themeSpec.accentColor
            }
            tab.background = if (isActive) {
                make3dActiveTabDrawable(isLight, tabColor, dp(17))
            } else {
                null
            }
            val iconIv = tab.getChildAt(0) as? android.widget.ImageView
            iconIv?.animate()
                ?.scaleX(if (isActive) 1.12f else 0.94f)
                ?.scaleY(if (isActive) 1.12f else 0.94f)
                ?.translationY(if (isActive) -dp(1).toFloat() else 0f)
                ?.setDuration(150L)
                ?.start()
            val labelTv = tab.getChildAt(1) as? TextView
            labelTv?.setTextColor(
                if (isActive) (if (isLight) Color.parseColor("#1E1B2E") else Color.WHITE)
                else (if (isLight) Color.parseColor("#64748B") else Color.parseColor("#CBD5E1"))
            )
            val dotView = tab.getChildAt(2)
            dotView?.visibility = if (isActive) View.VISIBLE else View.INVISIBLE
            dotView?.background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(tabColor)
            }
            tab.alpha = if (isActive) 1f else 0.80f
        }
    }

    private fun syncBrandChromeMode() {
        if (!::homeBrandView.isInitialized || !::homeBrandWrap.isInitialized) return
        val isLight = themeSpec.isLightSystemBars
        if (isBrowserLaunchMode) {
            homeBrandView.setImageResource(R.drawable.ic_launcher_browser_fg)
            homeBrandView.contentDescription = "Browser Home"
            homeBrandWrap.contentDescription = "Browser Home"
            homeBrandWrap.background = make3dIconSocketDrawable(isLight, Color.parseColor("#0EA5E9"), dp(15))
        } else {
            homeBrandView.setImageResource(R.drawable.ic_launcher_youtube_fg)
            homeBrandView.contentDescription = "YouTube Home"
            homeBrandWrap.contentDescription = "YouTube Home"
            homeBrandWrap.background = make3dIconSocketDrawable(isLight, Color.parseColor("#EF4444"), dp(15))
        }
    }

    private fun extractYouTubeSearchQuery(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            Uri.parse(url).getQueryParameter("search_query")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun syncAddressBarDisplay(url: String) {
        if (addressBar.hasFocus()) return
        val query = extractYouTubeSearchQuery(url)
        val isYt = url.contains("youtube.com", ignoreCase = true) || url.contains("youtu.be", ignoreCase = true)
        val vid = if (isYt) MediaLink.extractVideoId(url) else null
        when {
            !query.isNullOrBlank() -> addressBar.setText(query)
            isYt -> {
                addressBar.setText("")
                addressBar.hint = if (vid != null) "Playing · Search or enter URL…" else "Search or enter URL…"
            }
            else -> {
                val display = url.removePrefix("https://").removePrefix("www.").trimEnd('/')
                addressBar.setText(display)
            }
        }
        if (::addrLeadingIcon.isInitialized) {
            val leadKind = when {
                vid != null -> Liquid3dIconKind.YOUTUBE
                !query.isNullOrBlank() || isYt -> Liquid3dIconKind.SEARCH_GLASS
                url.startsWith("https://", ignoreCase = true) -> Liquid3dIconKind.LOCK_PRIVATE
                else -> Liquid3dIconKind.BROWSER_TAB
            }
            addrLeadingIcon.setImageDrawable(Liquid3dIconBadgeDrawable(this, leadKind, 22f))
        }
    }

    private fun refreshAdBlockPill() {
        if (!::btnAdBlock.isInitialized || !::adBlockIconView.isInitialized || !::adBlockLabelView.isInitialized) return
        val cfg = UBlockLiteEngine.getConfig(this)
        val sitePaused = UBlockLiteEngine.isSitePaused(this, lastLoadedUrl)
        val active = cfg.enabled && !sitePaused
        adBlockEnabled = active
        val blocked = UBlockLiteEngine.getSessionBlockedCount()
        blockedAdsCount.set(blocked)
        adBlockIconView.setImageDrawable(
            Liquid3dIconBadgeDrawable(
                this,
                if (active) Liquid3dIconKind.AD_SHIELD else Liquid3dIconKind.SHIELD_OFF,
                22f
            )
        )
        adBlockLabelView.text = when {
            !cfg.enabled -> "OFF"
            sitePaused -> "PAUSE"
            blocked > 0 -> blocked.toString()
            else -> "ON"
        }
        val isLight = themeSpec.isLightSystemBars
        val activeTint = if (isLight) Color.parseColor("#047857") else Color.parseColor("#A7F3D0")
        val offTint = if (isLight) Color.parseColor("#475569") else Color.parseColor("#94A3B8")
        adBlockLabelView.setTextColor(if (active) activeTint else offTint)
        btnAdBlock.background = if (active) {
            makeGlossyActionPillDrawable(
                if (isLight) Color.parseColor("#ECFDF5") else Color.parseColor("#113E36"),
                if (isLight) Color.parseColor("#D1FAE5") else Color.parseColor("#06211D"),
                if (isLight) Color.parseColor("#6EE7B7") else Color.parseColor("#6634D399"),
                dp(16)
            )
        } else {
            make3dIconSocketDrawable(isLight, Color.parseColor("#64748B"), dp(16))
        }
    }

    private fun makeLiquidGlassBarDrawable(isLight: Boolean, accent: Int, radiusPx: Int): android.graphics.drawable.LayerDrawable {
        val r = radiusPx.toFloat()
        val lipLayer = GradientDrawable().apply {
            cornerRadius = r
            setColor(if (isLight) Color.parseColor("#3394A3B8") else Color.parseColor("#99020617"))
        }
        val bodyLayer = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (isLight) {
                intArrayOf(
                    Color.parseColor("#F5FFFFFF"),
                    Color.parseColor("#ECF7EBF5"),
                    Color.parseColor("#E8EDE3F8")
                )
            } else {
                intArrayOf(
                    Color.parseColor("#EE162038"),
                    Color.parseColor("#F20B1020"),
                    Color.parseColor("#EE181430")
                )
            }
        ).apply {
            cornerRadius = r
            setStroke(
                dp(1),
                if (isLight) Color.parseColor("#CCFFFFFF") else LiquidThemePalette.withAlpha(accent, 130)
            )
        }
        val sheenLayer = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                if (isLight) Color.argb(150, 255, 255, 255) else Color.argb(52, 255, 255, 255),
                Color.TRANSPARENT
            )
        ).apply {
            cornerRadii = floatArrayOf(r, r, r, r, r * 0.4f, r * 0.4f, r * 0.4f, r * 0.4f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(lipLayer, bodyLayer, sheenLayer)).apply {
            setLayerInset(1, 0, 0, 0, dp(2))
            setLayerInset(2, dp(2), dp(1), dp(2), dp(18))
        }
    }

    private fun make3dIconSocketDrawable(isLight: Boolean, glowColor: Int, radiusPx: Int): android.graphics.drawable.LayerDrawable {
        val r = radiusPx.toFloat()
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (isLight) {
                intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#EEF2F7"))
            } else {
                intArrayOf(
                    LiquidThemePalette.withAlpha(glowColor, 56),
                    Color.parseColor("#CC0F172A")
                )
            }
        ).apply {
            cornerRadius = r
            setStroke(dp(1), LiquidThemePalette.withAlpha(glowColor, if (isLight) 115 else 135))
        }
        val glint = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(if (isLight) 120 else 58, 255, 255, 255), Color.TRANSPARENT)
        ).apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(body, glint)).apply {
            setLayerInset(1, dp(2), dp(1), dp(2), dp(22))
        }
    }

    private fun makeAddressWellDrawable(isLight: Boolean, accent: Int, focused: Boolean): android.graphics.drawable.LayerDrawable {
        val r = dp(18).toFloat()
        val well = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (isLight) {
                intArrayOf(Color.parseColor("#F1E9F4"), Color.parseColor("#FFFFFF"))
            } else {
                intArrayOf(Color.parseColor("#E6060A14"), Color.parseColor("#D911192D"))
            }
        ).apply {
            cornerRadius = r
            setStroke(
                if (focused) dp(2) else dp(1),
                if (focused) accent else LiquidThemePalette.withAlpha(accent, if (isLight) 95 else 110)
            )
        }
        val topRim = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(if (isLight) 70 else 28, 255, 255, 255), Color.TRANSPARENT)
        ).apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(well, topRim)).apply {
            setLayerInset(1, dp(3), dp(1), dp(3), dp(24))
        }
    }

    private fun makeGlossyActionPillDrawable(topColor: Int, bottomColor: Int, rimColor: Int, radiusPx: Int): android.graphics.drawable.LayerDrawable {
        val r = radiusPx.toFloat()
        val lip = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.argb(120, 0, 0, 0))
        }
        val body = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(topColor, bottomColor)
        ).apply {
            cornerRadius = r
            setStroke(dp(1), rimColor)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(92, 255, 255, 255), Color.TRANSPARENT)
        ).apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(lip, body, sheen)).apply {
            setLayerInset(1, 0, 0, 0, dp(2))
            setLayerInset(2, dp(2), dp(1), dp(2), dp(16))
        }
    }

    private fun make3dActiveTabDrawable(isLight: Boolean, tabColor: Int, radiusPx: Int): android.graphics.drawable.LayerDrawable {
        val r = radiusPx.toFloat()
        val lip = GradientDrawable().apply {
            cornerRadius = r
            setColor(LiquidThemePalette.withAlpha(tabColor, if (isLight) 42 else 68))
        }
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                LiquidThemePalette.withAlpha(tabColor, if (isLight) 66 else 96),
                LiquidThemePalette.withAlpha(tabColor, if (isLight) 26 else 38)
            )
        ).apply {
            cornerRadius = r
            setStroke(dp(1), LiquidThemePalette.withAlpha(tabColor, 195))
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(if (isLight) 110 else 64, 255, 255, 255), Color.TRANSPARENT)
        ).apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(lip, body, sheen)).apply {
            setLayerInset(1, 0, 0, 0, dp(2))
            setLayerInset(2, dp(2), dp(1), dp(2), dp(24))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBouncePress(target: View) {
        target.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
            }
            false
        }
    }

    private fun showUBlockLiteSheet() {
        val cfg = UBlockLiteEngine.ensureLoaded(this)
        val currentHost = UBlockLiteEngine.normalizeHost(lastLoadedUrl).ifBlank { "youtube.com" }
        val isLight = themeSpec.isLightSystemBars
        val sheetBg = if (isLight) Color.parseColor("#FFF8FB") else Color.parseColor("#0B0F17")
        val cardBg = if (isLight) Color.parseColor("#FCE7F3") else Color.parseColor("#101A28")
        val titleColor = if (isLight) Color.parseColor("#1E1B2E") else Color.parseColor("#EFFCF5")
        val subColor = if (isLight) Color.parseColor("#475569") else Color.parseColor("#94A3B8")
        val accent = themeSpec.accentColor

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = makeThemedBg(sheetBg, LiquidThemePalette.withAlpha(accent, 130), dp(20))
        }

        sheet.addView(TextView(this).apply {
            text = "🛡 MGarmac-o Ad Shield (Inbuilt)"
            setTextColor(titleColor)
            textSize = 16f
            setPadding(0, 0, 0, dp(3))
        })

        sheet.addView(TextView(this).apply {
            text = "Built directly into TigerBeats Browser · No Yandex or external browser required"
            setTextColor(subColor)
            textSize = 11.5f
            setPadding(0, 0, 0, dp(10))
        })

        val statsBox = TextView(this).apply {
            val pausedText = if (UBlockLiteEngine.isSitePaused(this@YouTubeActivity, currentHost)) "PAUSED on $currentHost" else "PROTECTING $currentHost"
            text = "Status: ${if (cfg.enabled) pausedText else "DISABLED"} · Mode: ${cfg.mode.label}\n" +
                "Blocked: ${UBlockLiteEngine.getSessionBlockedCount()} this session · ${UBlockLiteEngine.getLifetimeBlockedCount()} total · ${cfg.activeRuleCount()} active rules"
            setTextColor(accent)
            textSize = 11.5f
            background = makeThemedBg(cardBg, LiquidThemePalette.withAlpha(accent, 70), dp(12))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        sheet.addView(statsBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        // Filtering Mode selector (Basic / Optimal / Complete)
        sheet.addView(TextView(this).apply {
            text = "Filtering Mode"
            setTextColor(titleColor)
            textSize = 12.5f
            setPadding(0, dp(2), 0, dp(6))
        })

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        var selectedMode = cfg.mode
        val modeButtons = LinkedHashMap<UBlockLiteEngine.FilterMode, Button>()

        fun refreshModeButtons() {
            for ((mode, btn) in modeButtons) {
                val active = mode == selectedMode
                btn.setTextColor(if (active) themeSpec.playIconTintColor else titleColor)
                btn.background = makeThemedBg(
                    if (active) accent else cardBg,
                    LiquidThemePalette.withAlpha(accent, if (active) 220 else 75),
                    dp(12)
                )
            }
        }

        for (mode in UBlockLiteEngine.FilterMode.entries) {
            val btn = Button(this).apply {
                text = mode.label
                isAllCaps = false
                textSize = 12f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    selectedMode = mode
                    UBlockLiteEngine.updateConfig(this@YouTubeActivity) { it.copy(mode = mode, enabled = true) }
                    refreshModeButtons()
                    refreshAdBlockPill()
                    showHudMessage("🛡 MGarmac-o Ad Shield: ${mode.label}")
                }
            }
            modeButtons[mode] = btn
            modeRow.addView(btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        refreshModeButtons()
        sheet.addView(modeRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun addToggle(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
            val cb = CheckBox(this).apply {
                text = label
                isChecked = checked
                setTextColor(titleColor)
                textSize = 12.5f
                setPadding(dp(4), dp(7), dp(4), dp(7))
                setOnCheckedChangeListener { _, isChecked ->
                    onChanged(isChecked)
                    refreshAdBlockPill()
                }
            }
            list.addView(cb)
        }

        addToggle("MGarmac-o Ad Shield Enabled", cfg.enabled) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(enabled = on) }
        }
        addToggle("Pause filtering on $currentHost", UBlockLiteEngine.isSitePaused(this, currentHost)) { paused ->
            UBlockLiteEngine.updateConfig(this) { cur ->
                val next = cur.pausedHosts.toMutableSet()
                if (paused) next.add(currentHost) else next.remove(currentHost)
                cur.copy(pausedHosts = next)
            }
        }
        addToggle("MGarmac-o Stream Filters — Ads & Anti-Adblock Defuser", cfg.ublockYouTube) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(ublockYouTube = on) }
        }
        addToggle("Web Ad Networks & Popup Filter", cfg.easyList) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(easyList = on) }
        }
        addToggle("Tracker & Telemetry Privacy Filter", cfg.easyPrivacy) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(easyPrivacy = on) }
        }
        addToggle("MGarmac-o Annoyances — Cookie Banners & Upsells", cfg.annoyances) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(annoyances = on) }
        }
        addToggle("Privacy: Block Third-Party Cookies (Auto-Allows Google Sign-In)", cfg.blockThirdPartyCookies) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(blockThirdPartyCookies = on) }
            try {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, isGoogleAuthUrl(lastLoadedUrl) || !on)
            } catch (_: Throwable) {}
        }
        addToggle("Privacy: Strip URL Tracking Params (utm, fbclid, gclid, si)", cfg.stripTrackingParams) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(stripTrackingParams = on) }
        }
        addToggle("Privacy: Anti-Fingerprinting, DNT/GPC & Beacon Shield", cfg.fingerprintHardening) { on ->
            UBlockLiteEngine.updateConfig(this) { it.copy(fingerprintHardening = on) }
        }

        scroll.addView(list)
        sheet.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(265)))

        val dialog = AlertDialog.Builder(this).setView(sheet).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val btnClearPrivacy = Button(this).apply {
            text = "🧹 Clear Cookies, Cache & Site Storage"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#FFE4E6"))
            background = makeThemedBg(Color.parseColor("#521327"), Color.parseColor("#F43F5E"), dp(12))
            setOnClickListener {
                try {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    android.webkit.WebStorage.getInstance().deleteAllData()
                    webView.clearCache(true)
                    webView.clearHistory()
                    webView.clearFormData()
                } catch (_: Throwable) {}
                dialog.dismiss()
                showHudMessage("🧹 Browsing Data, Cookies & Cache Cleared")
                webView.loadUrl(HOME_URL, PRIVACY_HEADERS)
            }
        }
        sheet.addView(btnClearPrivacy, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)).apply {
            topMargin = dp(8)
        })

        val btnOpenPrivate = Button(this).apply {
            text = "🕵️ Open Private Browser (Zero Footprint)"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#F3E8FF"))
            background = makeThemedBg(Color.parseColor("#2E1065"), Color.parseColor("#C084FC"), dp(12))
            setOnClickListener {
                dialog.dismiss()
                PrivateBrowserActivity.launch(this@YouTubeActivity)
            }
        }
        sheet.addView(btnOpenPrivate, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(8)
        })

        val btnApply = Button(this).apply {
            text = "Apply & Reload Page"
            isAllCaps = false
            textSize = 13f
            setTextColor(themeSpec.playIconTintColor)
            background = makeThemedBg(accent, LiquidThemePalette.withAlpha(Color.WHITE, 160), dp(14))
            setOnClickListener {
                dialog.dismiss()
                refreshAdBlockPill()
                webView.reload()
                showHudMessage("🛡 MGarmac-o Ad & Privacy Shield Applied")
            }
        }
        sheet.addView(btnApply, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(10)
        })
        showDialogSafe(dialog)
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
                val isVideoDownload = message.contains("mp4", true) ||
                    message.contains("video", true) ||
                    message.contains("mkv", true) ||
                    message.contains("webm", true) ||
                    message.contains("2160p", true) ||
                    message.contains("1440p", true) ||
                    message.contains("1080p", true) ||
                    message.contains("720p", true)
                if (isVideoDownload && savedUri.isNotBlank()) {
                    downloadBannerAction.text = "▶ Liquid Cinema"
                    downloadBannerAction.setOnClickListener {
                        com.example.cinema.CinemaPlayerActivity.launch(
                            context = this,
                            videoUri = savedUri,
                            title = message.removePrefix("Saved ").substringBefore(" (").trim().ifBlank { null },
                            sourceTag = "YouTube"
                        )
                    }
                } else {
                    downloadBannerAction.text = "Open Studio DAW"
                    downloadBannerAction.setOnClickListener {
                        val i = Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        i.putExtra("open_in_studio_daw", true)
                        if (savedUri.startsWith("content://")) {
                            i.data = Uri.parse(savedUri)
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(i)
                        finish()
                    }
                }
            }
            "error", "cancelled" -> {
                downloadBanner.visibility = View.VISIBLE
                val isBotCheck = state == "error" && DownloadQueueManager.isBotCheckMessage(message)
                downloadBannerText.text = if (isBotCheck) {
                    "YouTube bot check hit. Sign in once, then retry exact audio download."
                } else {
                    message.ifBlank { "Download stopped." }
                }
                downloadBannerProgress.visibility = View.GONE
                if (isBotCheck) {
                    downloadBannerAction.text = "Sign In & Retry"
                    downloadBannerAction.setOnClickListener {
                        downloadBanner.visibility = View.GONE
                        loadInput("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F")
                        Toast.makeText(
                            this,
                            "Sign in to YouTube, then open Studio Hub → Queue or tap Download again.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    downloadBannerAction.text = "Dismiss"
                    downloadBannerAction.setOnClickListener { downloadBanner.visibility = View.GONE }
                }
            }
        }
    }

    private fun setupNavigationSidebar() {
        val isLight = themeSpec.isLightSystemBars
        val accent = themeSpec.accentColor
        val panelBg = if (isLight) Color.parseColor("#FFF8FB") else Color.parseColor("#0B111C")
        val cardBg = if (isLight) Color.parseColor("#FCE7F3") else Color.parseColor("#131D2D")
        val titleCol = themeSpec.titleColor
        val subCol = themeSpec.subtitleColor
        val strokeCol = LiquidThemePalette.withAlpha(accent, if (isLight) 115 else 95)

        drawerWidthPx = minOf(dp(308), (resources.displayMetrics.widthPixels * 0.84f).toInt().coerceAtLeast(dp(248)))

        drawerScrim = View(this).apply {
            setBackgroundColor(Color.parseColor("#A6050810"))
            alpha = 0f
            visibility = View.GONE
            isClickable = true
            contentDescription = "Close options sidebar"
            setOnClickListener { closeSidebar() }
        }

        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Precious Royal Obsidian-Sapphire Jewel Glass panel with luminous bevel rim
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (isLight) {
                    intArrayOf(Color.parseColor("#FFFDFE"), Color.parseColor("#F8ECF5"), Color.parseColor("#EFE4F7"))
                } else {
                    intArrayOf(Color.parseColor("#060A16"), Color.parseColor("#0B132B"), Color.parseColor("#11102B"))
                }
            ).apply {
                setStroke(
                    dp(1),
                    if (isLight) Color.parseColor("#D8A8C8") else Color.parseColor("#4C5F92")
                )
                cornerRadii = floatArrayOf(0f, 0f, dp(26).toFloat(), dp(26).toFloat(), dp(26).toFloat(), dp(26).toFloat(), 0f, 0f)
            }
            elevation = 32f
            translationX = -drawerWidthPx.toFloat()
            visibility = View.GONE
            isClickable = true
        }

        ViewCompat.setOnApplyWindowInsetsListener(drawerPanel) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, 0, bars.bottom)
            insets
        }

        // Precious Glass Header Pedestal with 3D Metallic MG Crest
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(10), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                if (isLight) {
                    intArrayOf(Color.parseColor("#FCECF6"), Color.parseColor("#FFFDFE"))
                } else {
                    intArrayOf(Color.parseColor("#162142"), Color.parseColor("#0B1226"))
                }
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), if (isLight) Color.parseColor("#E3B4D2") else Color.parseColor("#3B4E80"))
            }
        }
        val crestBadge = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.app_name)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(LiquidThemePalette.withAlpha(accent, 90), Color.parseColor("#070B18"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.parseColor("#FDE68A"))
            }
            setPadding(dp(5), dp(5), dp(5), dp(5))
            elevation = 10f
        }
        // Decode 325KB metallic crest PNG downsampled off the main thread
        runBgSafe {
            val bmp = runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeResource(resources, R.drawable.ic_metallic_mg_crest, bounds)
                var sample = 1
                val target = dp(44) * 2
                while (bounds.outWidth / sample > target && bounds.outHeight / sample > target) {
                    sample *= 2
                }
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeResource(resources, R.drawable.ic_metallic_mg_crest, opts)
            }.getOrNull()
            if (bmp != null) {
                runOnUiSafe { crestBadge.setImageBitmap(bmp) }
            }
        }
        headerRow.addView(crestBadge, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginEnd = dp(11)
        })
        val titleColLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleColLayout.addView(TextView(this).apply {
            text = "TigerBeats Browser"
            setTextColor(titleCol)
            textSize = 15.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        titleColLayout.addView(TextView(this).apply {
            text = "MGarmac-o · Luxury Liquid 3D"
            setTextColor(if (isLight) accent else Color.parseColor("#FDE68A"))
            textSize = 10.5f
            letterSpacing = 0.04f
        })
        val btnCloseDrawer = makeThemedPillBtn("✕", titleCol, cardBg, strokeCol).apply {
            contentDescription = "Close sidebar"
            textSize = 14f
            minWidth = dp(48)
            minHeight = dp(48)
            setOnClickListener { closeSidebar() }
        }
        headerRow.addView(titleColLayout, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(btnCloseDrawer, LinearLayout.LayoutParams(dp(48), dp(48)))
        drawerPanel.addView(headerRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(12), dp(10), dp(12), dp(8))
        })

        val drawerScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(22))
        }

        // Google One-Login Account Card — brushed obsidian-gold glass frame
        drawerAccountBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (isLight) {
                    intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#FBE8F3"))
                } else {
                    intArrayOf(Color.parseColor("#182240"), Color.parseColor("#0D1428"))
                }
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), if (isLight) Color.parseColor("#DCA8CB") else Color.parseColor("#475E94"))
            }
            elevation = 6f
            setPadding(dp(13), dp(12), dp(13), dp(12))
        }
        list.addView(drawerAccountBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        fun addSectionTitle(label: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(7))
            }
            row.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isLight) accent else Color.parseColor("#FDE68A"))
                }
            }, LinearLayout.LayoutParams(dp(5), dp(5)).apply { marginEnd = dp(7) })
            row.addView(TextView(this).apply {
                text = label.uppercase(Locale.ROOT)
                setTextColor(if (isLight) subCol else Color.parseColor("#CBD5E1"))
                textSize = 10.5f
                letterSpacing = 0.09f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            row.addView(View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        if (isLight) Color.parseColor("#66C084FC") else Color.parseColor("#66FDE68A"),
                        Color.TRANSPARENT
                    )
                )
            }, LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(10) })
            list.addView(row)
        }

        fun make3dSidebarRow(
            iconKind: Liquid3dIconKind,
            title: String,
            subtitle: String? = null,
            accentTint: Int = accent,
            featured: Boolean = false,
            closeOnClick: Boolean = true,
            onClick: () -> Unit
        ): Triple<LinearLayout, TextView, Pair<TextView, android.widget.ImageView>> {
            val rowBg = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (featured) {
                    intArrayOf(
                        LiquidThemePalette.withAlpha(accentTint, if (isLight) 44 else 72),
                        if (isLight) Color.parseColor("#FFFFFF") else Color.parseColor("#11192A")
                    )
                } else {
                    intArrayOf(
                        if (isLight) Color.parseColor("#FFFFFF") else Color.parseColor("#162133"),
                        if (isLight) Color.parseColor("#FCEFF6") else Color.parseColor("#0F1726")
                    )
                }
            ).apply {
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), LiquidThemePalette.withAlpha(accentTint, if (featured) 150 else 58))
            }

            val iconView = android.widget.ImageView(this).apply {
                setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, iconKind, 38f))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                contentDescription = title
            }

            val titleTv = TextView(this).apply {
                text = title
                setTextColor(titleCol)
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val subTv = TextView(this).apply {
                text = subtitle.orEmpty()
                setTextColor(if (featured) accentTint else subCol)
                textSize = 10.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                visibility = if (subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleTv)
                addView(subTv)
            }
            val chevron = TextView(this).apply {
                text = "›"
                setTextColor(LiquidThemePalette.withAlpha(accentTint, 190))
                textSize = 20f
                gravity = Gravity.CENTER
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                elevation = if (featured) 8f else 3f
                minimumHeight = dp(54)
                setPadding(dp(10), dp(8), dp(12), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = title
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(11) })
                addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(chevron, LinearLayout.LayoutParams(dp(18), LinearLayout.LayoutParams.WRAP_CONTENT))
                setOnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    }
                    false
                }
                setOnClickListener {
                    if (closeOnClick) closeSidebar()
                    onClick()
                }
            }
            return Triple(row, titleTv, subTv to iconView)
        }

        fun make3dNavTile(
            iconKind: Liquid3dIconKind,
            label: String,
            desc: String,
            onClick: () -> Unit
        ): LinearLayout {
            val tileBg = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    if (isLight) Color.parseColor("#FFFFFF") else Color.parseColor("#182438"),
                    if (isLight) Color.parseColor("#FCE7F3") else Color.parseColor("#0F1726")
                )
            ).apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), LiquidThemePalette.withAlpha(accent, 65))
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = tileBg
                elevation = 4f
                minimumHeight = dp(62)
                setPadding(dp(4), dp(7), dp(4), dp(6))
                isClickable = true
                isFocusable = true
                contentDescription = desc
                addView(android.widget.ImageView(this@YouTubeActivity).apply {
                    setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, iconKind, 30f))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { bottomMargin = dp(3) })
                addView(TextView(this@YouTubeActivity).apply {
                    text = label
                    setTextColor(titleCol)
                    textSize = 11f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                setOnClickListener {
                    closeSidebar()
                    onClick()
                }
            }
        }

        // Playback Speed Selector
        addSectionTitle("Playback Speed")
        val speedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        drawerSpeedButtons.clear()
        for (spd in PLAYBACK_SPEEDS) {
            val label = formatSpeedLabel(spd)
            val spdBtn = Button(this).apply {
                text = label
                contentDescription = "Set playback speed to $label"
                isAllCaps = false
                textSize = 11.5f
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(48)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { setVideoPlaybackSpeed(spd) }
            }
            drawerSpeedButtons[spd] = spdBtn
            speedRow.addView(spdBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
        list.addView(speedRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Quick 3D Navigation Row
        addSectionTitle("Navigation")
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnDrawerBack = make3dNavTile(Liquid3dIconKind.NAV_BACK, "Back", "Navigate back") {
            if (webView.canGoBack()) webView.goBack() else finish()
        }
        drawerBtnForward = make3dNavTile(Liquid3dIconKind.NAV_FORWARD, "Forward", "Navigate forward") {
            if (webView.canGoForward()) webView.goForward()
        }
        val btnDrawerReload = make3dNavTile(Liquid3dIconKind.NAV_RELOAD, "Reload", getString(R.string.yt_reload)) {
            webView.reload()
        }
        navRow.addView(btnDrawerBack, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        navRow.addView(drawerBtnForward, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        navRow.addView(btnDrawerReload, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        list.addView(navRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        // Media, Audio & Studio Controls
        addSectionTitle("Media & Studio")
        list.addView(make3dSidebarRow(
            Liquid3dIconKind.PIP_AUDIO,
            "Background Play / PiP",
            "Floating mini-player & screen-off audio"
        ) { triggerBackgroundOrPipMiniPlayer() }.first)

        val desktopRow = make3dSidebarRow(
            Liquid3dIconKind.DESKTOP,
            "Desktop Site Mode",
            "Switch full PC layout"
        ) {
            desktopMode = !desktopMode
            webView.settings.userAgentString = if (desktopMode) {
                DESKTOP_CHROME_UA
            } else {
                cleanMobileUserAgent ?: webView.settings.userAgentString
            }
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            webView.reload()
            showHudMessage(if (desktopMode) "Desktop Site Mode" else "Mobile Site Mode")
        }
        drawerDesktopTitle = desktopRow.second
        drawerDesktopSub = desktopRow.third.first
        drawerDesktopIcon = desktopRow.third.second
        list.addView(desktopRow.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.STUDIO_DAW,
            "Back to Studio DAW",
            "Main player, mixer & lyrics studio",
            accentTint = Color.parseColor("#A78BFA"),
            featured = true
        ) { openStudioDawDirectly() }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.CINEMA,
            "Liquid Cinema Player",
            "Fullscreen HDR & spatial video",
            accentTint = Color.parseColor("#F472B6")
        ) { com.example.cinema.CinemaPlayerActivity.launch(this, sourceTag = "YouTube") }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.SYSTEM_AUDIO,
            "MGarmac-o System Audio",
            "Whole-device 3D EQ & clean boost",
            accentTint = Color.parseColor("#34D399")
        ) { startActivity(Intent(this, com.tigerbeats.armaco.SystemArmacoActivity::class.java)) }.first)

        // Privacy, Shield & Fast Engine
        addSectionTitle("Privacy, Shield & Engine")
        list.addView(make3dSidebarRow(
            Liquid3dIconKind.PRIVATE_VAULT,
            "Private Browser Vault",
            "Zero footprint · Isolated OS process",
            accentTint = Color.parseColor("#C084FC"),
            featured = true
        ) { PrivateBrowserActivity.launch(this@YouTubeActivity) }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.LOCK_PRIVATE,
            "Open Page Privately",
            "Strips trackers & opens in vault",
            accentTint = Color.parseColor("#818CF8")
        ) {
            val current = webView.url?.takeIf { isSafeHttpsUrl(it) }
            PrivateBrowserActivity.launch(this@YouTubeActivity, current)
        }.first)

        val adShieldRow = make3dSidebarRow(
            Liquid3dIconKind.AD_SHIELD,
            "MGarmac-o Ad Shield",
            "uBlock Lite inbuilt protection",
            accentTint = Color.parseColor("#34D399")
        ) { showUBlockLiteSheet() }
        drawerAdShieldSub = adShieldRow.third.first
        list.addView(adShieldRow.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.FAST_ENGINE,
            "Stream Suite & Fast Engine",
            "yt-dlp, FFmpeg & PO Token controls",
            accentTint = Color.parseColor("#FBBF24")
        ) { showReVancedAndSealSheet() }.first)

        val clearStreamsRow = make3dSidebarRow(
            Liquid3dIconKind.CLEAR_SWEEP,
            "Clear Detected Streams",
            "Reset sniffed audio & video list",
            accentTint = Color.parseColor("#FB923C")
        ) {
            synchronized(detected) { detected.clear() }
            refreshFab()
            Toast.makeText(this, "Cleared detected streams.", Toast.LENGTH_SHORT).show()
        }
        drawerClearSub = clearStreamsRow.third.first
        list.addView(clearStreamsRow.first)

        // Quick Destinations
        addSectionTitle("Quick Destinations")
        list.addView(make3dSidebarRow(
            Liquid3dIconKind.YOUTUBE,
            "YouTube Mobile",
            "Ad-free video feed",
            accentTint = Color.parseColor("#EF4444")
        ) { loadInput(HOME_URL) }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.YT_MUSIC,
            "YouTube Music",
            "Songs, mixes & albums",
            accentTint = Color.parseColor("#F43F5E")
        ) { loadInput("https://music.youtube.com/") }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.SOUNDCLOUD,
            "SoundCloud Mobile",
            "Indie tracks & DJ sets",
            accentTint = Color.parseColor("#F97316")
        ) { loadInput("https://m.soundcloud.com/") }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.ARCHIVE,
            "Internet Archive Audio",
            "Public domain concerts & audio",
            accentTint = Color.parseColor("#94A3B8")
        ) { loadInput("https://archive.org/details/audio") }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.BROWSER_TAB,
            "Open in Browser Tab",
            "Launch page in Custom Tab",
            accentTint = Color.parseColor("#38BDF8")
        ) { openInAppCustomTab(webView.url?.takeIf { isSafeHttpsUrl(it) } ?: HOME_URL) }.first)

        // Studio Hub & Support FAQ
        addSectionTitle("Hub & Support")
        list.addView(make3dSidebarRow(
            Liquid3dIconKind.TAB_LIBRARY,
            "Studio Hub",
            "Queue · Library · Covers · Lyrics · Health",
            accentTint = Color.parseColor("#FBBF24")
        ) { StudioHubActivity.launch(this, StudioHubActivity.TAB_QUEUE) }.first)

        list.addView(make3dSidebarRow(
            Liquid3dIconKind.AD_SHIELD,
            "Support & FAQ",
            "Got a problem? Instant fixes & guides",
            accentTint = Color.parseColor("#34D399")
        ) { StudioHubActivity.launch(this, StudioHubActivity.TAB_FAQ) }.first)

        drawerScroll.addView(list)
        drawerPanel.addView(drawerScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        rootFrame.addView(drawerScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(drawerPanel, FrameLayout.LayoutParams(
            drawerWidthPx,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.START
        ))
        refreshSidebarContent()
    }

    private fun ensureSidebarBuilt() {
        if (sidebarBuilt || isFinishing || isDestroyed) return
        sidebarBuilt = true
        setupNavigationSidebar()
    }

    private fun toggleSidebar() {
        if (isDrawerOpen) closeSidebar() else openSidebar()
    }

    private fun openSidebar() {
        if (isFinishing || isDestroyed) return
        ensureSidebarBuilt()
        if (!::drawerPanel.isInitialized) return
        if (addressBar.hasFocus()) hideKeyboard(addressBar)
        refreshSidebarContent()
        isDrawerOpen = true
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        drawerScrim.visibility = View.VISIBLE
        drawerPanel.visibility = View.VISIBLE
        drawerScrim.animate().alpha(1f).setDuration(200L).start()
        drawerPanel.animate().translationX(0f).setDuration(220L).start()
    }

    private fun closeSidebar(immediate: Boolean = false) {
        if (!::drawerPanel.isInitialized) return
        if (!isDrawerOpen && drawerPanel.visibility == View.GONE) return
        isDrawerOpen = false
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        if (immediate) {
            drawerScrim.alpha = 0f
            drawerScrim.visibility = View.GONE
            drawerPanel.translationX = -drawerWidthPx.toFloat()
            drawerPanel.visibility = View.GONE
            return
        }
        drawerScrim.animate().alpha(0f).setDuration(180L).withEndAction {
            if (!isDrawerOpen) drawerScrim.visibility = View.GONE
        }.start()
        drawerPanel.animate().translationX(-drawerWidthPx.toFloat()).setDuration(200L).withEndAction {
            if (!isDrawerOpen) drawerPanel.visibility = View.GONE
        }.start()
    }

    private fun refreshSidebarContent() {
        if (!sidebarBuilt || !::drawerAccountBox.isInitialized) return
        val isLight = themeSpec.isLightSystemBars
        val accent = themeSpec.accentColor
        val cardBg = if (isLight) Color.parseColor("#FFFFFF") else Color.parseColor("#182436")
        val titleCol = themeSpec.titleColor
        val subCol = themeSpec.subtitleColor

        // Refresh Google One-Login account card with 3D icon badge
        drawerAccountBox.removeAllViews()
        val fbUser = runCatching { FirebaseAuthManager.currentUser() }.getOrNull()
        val acctHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        acctHeader.addView(android.widget.ImageView(this).apply {
            setImageDrawable(Liquid3dIconBadgeDrawable(this@YouTubeActivity, Liquid3dIconKind.ACCOUNT, 34f))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) })
        val acctTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (fbUser != null) {
            val label = fbUser.email?.takeIf { it.isNotBlank() }
                ?: fbUser.displayName?.takeIf { it.isNotBlank() }
                ?: "Google Account"
            acctTextCol.addView(TextView(this).apply {
                text = "One Login Active"
                setTextColor(accent)
                textSize = 11f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            acctTextCol.addView(TextView(this).apply {
                text = label
                setTextColor(titleCol)
                textSize = 12.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            acctHeader.addView(acctTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            drawerAccountBox.addView(acctHeader)
            drawerAccountBox.addView(Button(this).apply {
                text = "Sign Out Google (Whole App)"
                isAllCaps = false
                textSize = 12f
                minHeight = dp(48)
                setTextColor(Color.parseColor("#FFE4E6"))
                background = makeThemedBg(Color.parseColor("#521327"), Color.parseColor("#F43F5E"), dp(10))
                setOnClickListener {
                    closeSidebar()
                    FirebaseAuthManager.signOut(
                        context = this@YouTubeActivity,
                        scope = lifecycleScope,
                        onSignOutComplete = {
                            runOnUiSafe {
                                Toast.makeText(this@YouTubeActivity, "Signed out of Google.", Toast.LENGTH_SHORT).show()
                                openStudioDawDirectly()
                            }
                        }
                    )
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        } else {
            acctTextCol.addView(TextView(this).apply {
                text = "Unified Google Account"
                setTextColor(titleCol)
                textSize = 12.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            acctTextCol.addView(TextView(this).apply {
                text = "Syncs Cloud, Drive & YouTube cookies"
                setTextColor(subCol)
                textSize = 10.5f
            })
            acctHeader.addView(acctTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            drawerAccountBox.addView(acctHeader)
            drawerAccountBox.addView(Button(this).apply {
                text = "Sign in with Google (One Login)"
                isAllCaps = false
                textSize = 12.5f
                minHeight = dp(48)
                setTextColor(themeSpec.playIconTintColor)
                background = makeThemedBg(accent, LiquidThemePalette.withAlpha(Color.WHITE, 140), dp(10))
                setOnClickListener {
                    closeSidebar()
                    FirebaseAuthManager.onGoogleSignInClicked(
                        context = this@YouTubeActivity,
                        scope = lifecycleScope,
                        onAuthSuccess = { user ->
                            runOnUiSafe {
                                Toast.makeText(
                                    this@YouTubeActivity,
                                    "Signed in as ${user.email ?: user.displayName ?: "Google user"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onAuthError = { msg ->
                            runOnUiSafe {
                                Toast.makeText(this@YouTubeActivity, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        }

        refreshSpeedButtons()

        val canFwd = ::webView.isInitialized && webView.canGoForward()
        drawerBtnForward.isEnabled = canFwd
        drawerBtnForward.alpha = if (canFwd) 1f else 0.45f

        drawerDesktopTitle.text = if (desktopMode) "Mobile Site Mode" else "Desktop Site Mode"
        drawerDesktopSub.text = if (desktopMode) "Active: PC view · Tap for mobile" else "Switch full PC layout"
        drawerDesktopIcon.setImageDrawable(
            Liquid3dIconBadgeDrawable(
                this,
                if (desktopMode) Liquid3dIconKind.MOBILE else Liquid3dIconKind.DESKTOP,
                38f
            )
        )

        val cfg = UBlockLiteEngine.getConfig(this)
        val blocked = UBlockLiteEngine.getSessionBlockedCount()
        drawerAdShieldSub.text = when {
            !cfg.enabled -> "Currently OFF · Tap to configure"
            blocked > 0 -> "${cfg.mode.label} · $blocked blocked this session"
            else -> "${cfg.mode.label} · Inbuilt protection active"
        }

        val streamCount = synchronized(detected) { detected.size }
        drawerClearSub.text = if (streamCount > 0) {
            "$streamCount stream(s) detected · Tap to clear"
        } else {
            "Reset sniffed audio & video list"
        }
    }

    private fun refreshSpeedButtons() {
        val isLight = themeSpec.isLightSystemBars
        val accent = themeSpec.accentColor
        val cardBg = if (isLight) Color.parseColor("#FFFFFF") else Color.parseColor("#182436")
        val titleCol = themeSpec.titleColor
        for ((spd, btn) in drawerSpeedButtons) {
            val active = abs(spd - playbackSpeed) < 0.01f
            btn.setTextColor(if (active) themeSpec.playIconTintColor else titleCol)
            btn.background = makeThemedBg(
                if (active) accent else cardBg,
                LiquidThemePalette.withAlpha(accent, if (active) 220 else 70),
                dp(10)
            )
        }
    }

    private fun setVideoPlaybackSpeed(rawSpeed: Float) {
        val normalized = normalizePlaybackSpeed(rawSpeed)
        playbackSpeed = normalized
        getSharedPreferences(YT_PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putFloat(KEY_PLAYBACK_SPEED, normalized)
            .apply()
        refreshSpeedButtons()
        if (::webView.isInitialized && !isFinishing && !isDestroyed) {
            webView.evaluateJavascript(
                "window.__tbPlaybackSpeed=$normalized;if(window.__tbSetPlaybackSpeed){window.__tbSetPlaybackSpeed($normalized);}",
                null
            )
        }
        showHudMessage("⚡ Speed ${formatSpeedLabel(normalized)}")
    }

    private fun formatSpeedLabel(speed: Float): String = when {
        abs(speed - 1.0f) < 0.01f -> "1×"
        abs(speed - 2.0f) < 0.01f -> "2×"
        else -> "${speed}×"
    }

    private fun scheduleAdPillRefresh() {
        mainHandler.removeCallbacks(pendingAdPillRefresh)
        mainHandler.postDelayed(pendingAdPillRefresh, 160L)
    }

    private fun scheduleFabRefresh() {
        mainHandler.removeCallbacks(pendingFabRefresh)
        mainHandler.postDelayed(pendingFabRefresh, 140L)
    }

    private fun scheduleCookieFlush() {
        mainHandler.removeCallbacks(pendingCookieFlush)
        mainHandler.postDelayed(pendingCookieFlush, 900L)
    }

    private fun runBgSafe(block: () -> Unit) {
        if (isFinishing || isDestroyed || bgExecutor.isShutdown) return
        runCatching { bgExecutor.execute(block) }
    }

    private fun runOnUiSafe(block: () -> Unit) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    private fun showDialogSafe(dialog: AlertDialog): Boolean {
        if (isFinishing || isDestroyed) return false
        return runCatching {
            dialog.show()
            true
        }.getOrDefault(false)
    }

    private fun showHudMessage(msg: String) {
        runOnUiSafe {
            gestureHudPill.animate().cancel()
            gestureHudPill.text = msg
            gestureHudPill.visibility = View.VISIBLE
            gestureHudPill.alpha = 1f
            gestureHudPill.removeCallbacks(hideHudRunnable)
            gestureHudPill.postDelayed(hideHudRunnable, 1500L)
        }
    }

    private val hideHudRunnable = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        gestureHudPill.animate().alpha(0f).setDuration(220L).withEndAction {
            if (!isFinishing && !isDestroyed) {
                gestureHudPill.visibility = View.GONE
            }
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

    private fun injectReVancedEnhancements(view: WebView, url: String?, forceFull: Boolean = true) {
        if (isFinishing || isDestroyed) return
        val rv = ReVancedEngine.getSettings(this)
        val ubolCfg = UBlockLiteEngine.ensureLoaded(this)
        val ubolActiveForSite = ubolCfg.enabled && !UBlockLiteEngine.isSitePaused(this, url)
        val runYtAdClean = ubolActiveForSite && ubolCfg.ublockYouTube && ubolCfg.mode != UBlockLiteEngine.FilterMode.BASIC
        val spd = playbackSpeed

        if (forceFull) {
            val baseJs = if (runYtAdClean) AD_CLEAN_AND_SNIFF_JS else SNIFF_ONLY_JS
            val ubolCosmeticJs = UBlockLiteEngine.buildCosmeticAndScriptletJs(this, url)
            val privacyJs = UBlockLiteEngine.buildPrivacyHardeningJs(this, url)
            val hideShortsJs = if (rv.hideShortsEnabled) HIDE_SHORTS_JS else ""
            val bgPlayJs = if (rv.backgroundPlayEnabled) BG_PLAY_JS else ""
            val bgHex = String.format("#%06X", 0xFFFFFF and themeSpec.windowBgColor)
            val accentHex = String.format("#%06X", 0xFFFFFF and themeSpec.accentColor)
            val smoothAppJs = buildSmoothYouTubeAppJs(bgHex, accentHex, themeSpec.isLightSystemBars, lightweightCompositing)
            val speedAndPreconnectJs = buildSpeedAndPreconnectJs(spd)
            view.evaluateJavascript(
                "window.__tbBootstrapped=true;" + speedAndPreconnectJs + baseJs + privacyJs + ubolCosmeticJs + smoothAppJs + PO_TOKEN_HARVEST_JS + hideShortsJs + bgPlayJs,
                null
            )
        } else {
            // Fast SPA / history-delta sync avoids re-parsing ~12KB of scripts on every video tap
            view.evaluateJavascript(
                "window.__tbPlaybackSpeed=$spd;if(window.__tbSetPlaybackSpeed){window.__tbSetPlaybackSpeed($spd);}",
                null
            )
        }

        val videoId = MediaLink.extractVideoId(url)
        if (videoId != null && videoId != lastReVancedVideoId) {
            lastReVancedVideoId = videoId
            if (rv.sponsorBlockEnabled) {
                runBgSafe {
                    val segs = ReVancedEngine.fetchSponsorSegments(videoId)
                    if (segs.isNotEmpty()) {
                        val jsonArr = ReVancedEngine.segmentsToJsonArray(segs).toString()
                        runOnUiSafe {
                            if (::webView.isInitialized) {
                                webView.evaluateJavascript(
                                    "window.__tbSponsorSegments=$jsonArr;$SPONSORBLOCK_RUNNER_JS",
                                    null
                                )
                            }
                        }
                    }
                }
            }
            if (rv.returnDislikeEnabled) {
                runBgSafe {
                    val votes = ReVancedEngine.fetchDislikeVotes(videoId) ?: return@runBgSafe
                    val label = JSONObject.quote(votes.formattedDislikes)
                    runOnUiSafe {
                        if (::webView.isInitialized) {
                            webView.evaluateJavascript(
                                "(function(){try{var btn=document.querySelector('dislike-button-view-model button, button[aria-label*=\"Dislike\"], button[aria-label*=\"dislike\"]');if(btn&&!btn.querySelector('.tb-ryd-cnt')){var sp=document.createElement('span');sp.className='tb-ryd-cnt';sp.style.cssText='margin-left:5px;font-size:12px;font-weight:700;color:#66E5DF;';sp.textContent=$label;btn.appendChild(sp);}}catch(e){}})();",
                                null
                            )
                        }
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
            text = "⚡ MGarmac-o Stream Suite · Fast Engine & PO Token"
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
            text = "MGarmac-o Fast Engine: ${if (sealReady) "READY" else "Lazy-Init"} · FFmpeg: ${if (ffmpegReady) "READY" else "Bundled"}\nPO Token: $potState"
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

        addToggle("Smart Segment Auto-Skip (Video & Audio)", rv.sponsorBlockEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(sponsorBlockEnabled = v) }
        }
        addToggle("Return Dislike Counts", rv.returnDislikeEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(returnDislikeEnabled = v) }
        }
        addToggle("Hide Shorts Shelves", rv.hideShortsEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(hideShortsEnabled = v) }
            navTabViews["shorts"]?.visibility = if (v) View.GONE else View.VISIBLE
        }
        addToggle("MGarmac-o Brightness & Volume Swipe Gestures", rv.gesturesEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(gesturesEnabled = v) }
        }
        addToggle("Background Audio Playback (Screen Off)", rv.backgroundPlayEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(backgroundPlayEnabled = v) }
        }
        addToggle("Skip Silence in Media3 ExoPlayer", rv.skipSilenceEnabled) { v ->
            ReVancedEngine.updateSettings(this) { it.copy(skipSilenceEnabled = v) }
            startService(Intent(this, ArmacoPlaybackService::class.java).setAction(ArmacoPlaybackService.ACTION_SKIP_SILENCE).putExtra("enabled", v))
        }
        addToggle("On-Device Fast Media Engine Permanent Mode (Default)", rv.preferYtDlpEngine) { v ->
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
                    runOnUiSafe {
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

        showDialogSafe(dialog)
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
            hint = "GVS PO Token (mweb.gvs+ / pot=...)"
            setText(cached.poToken.orEmpty())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val playerPotInput = EditText(this).apply {
            hint = "Player PO Token (mweb.player+, optional)"
            setText(cached.playerPoToken.orEmpty())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val visInput = EditText(this).apply {
            hint = "VisitorData (optional)"
            setText(cached.visitorData.orEmpty())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            background = makeRoundedBg("#101A28", "#3366E5DF", dp(10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        card.addView(potInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        card.addView(playerPotInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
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
                PoTokenManager.save(
                    context = this@YouTubeActivity,
                    poToken = potInput.text?.toString(),
                    visitorData = visInput.text?.toString(),
                    source = "manual_override",
                    isManual = true,
                    playerPoToken = playerPotInput.text?.toString()
                )
                Toast.makeText(this@YouTubeActivity, "PO Tokens saved for yt-dlp & InnerTube.", Toast.LENGTH_SHORT).show()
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
        showDialogSafe(dialog)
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

        @JavascriptInterface
        fun onAdBlocked(count: Int) {
            val cfg = UBlockLiteEngine.getConfig(this@YouTubeActivity)
            if (!cfg.enabled || UBlockLiteEngine.isSitePaused(this@YouTubeActivity, lastLoadedUrl)) return
            val inc = count.coerceIn(1, 20)
            val totalSess = UBlockLiteEngine.recordBlocked(this@YouTubeActivity, inc)
            blockedAdsCount.set(totalSess)
            scheduleAdPillRefresh()
        }

        @JavascriptInterface
        fun onPlaybackStateChanged(playing: Boolean, title: String?) {
            val cleanedTitle = title?.replace(" - YouTube", "")?.trim().orEmpty()
            runOnUiSafe {
                updateMediaSessionPlaybackState(
                    playing = playing,
                    title = cleanedTitle.ifBlank { null }
                )
            }
        }
    }

    private fun registerIfMedia(url: String?) {
        if (url.isNullOrBlank() || !isSafeHttpsUrl(url)) return
        PoTokenManager.harvestFromStreamUrl(this, url)
        val type = CorsRangeWebViewInterceptor.detectStreamType(url) ?: return
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(url)
        val activeVideoId = MediaLink.extractVideoId(lastLoadedUrl)
        if (activeVideoId != null) {
            PoTokenManager.rememberSniffedStream(activeVideoId, cleanUrl, type, title = null)
        }
        val dedupeKey = CorsRangeWebViewInterceptor.streamDedupeKey(cleanUrl)
        synchronized(detected) {
            if (!detected.containsKey(dedupeKey) && detected.size < 25) {
                detected[dedupeKey] = cleanUrl to type
                scheduleFabRefresh()
            }
        }
    }

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusPx: Int): GradientDrawable =
        makeThemedBg(Color.parseColor(fillHex), Color.parseColor(strokeHex), radiusPx)

    private fun makeThemedBg(fillColor: Int, strokeColor: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fillColor)
            setStroke(2, strokeColor)
            cornerRadius = radiusPx.toFloat()
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeThemedPillBtn(label: String, textColor: Int, bgColor: Int, strokeColor: Int): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(textColor)
            background = makeThemedBg(bgColor, strokeColor, dp(14))
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }

    private fun makePillBtn(label: String, textHex: String, bgHex: String): Button =
        makeThemedPillBtn(label, Color.parseColor(textHex), Color.parseColor(bgHex), Color.parseColor("#3366E5DF"))

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }

    private fun loadInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val onYouTube = lastLoadedUrl.contains("youtube.com", ignoreCase = true) ||
            lastLoadedUrl.contains("youtu.be", ignoreCase = true)
        val url = resolveAddressBarInput(trimmed, preferYouTubeSearch = onYouTube)
        if (!isSafeHttpsUrl(url)) {
            Toast.makeText(this, "Enter a valid public HTTPS URL or search query.", Toast.LENGTH_SHORT).show()
            return
        }
        val risky = UBlockLiteEngine.evaluateRiskySite(url)
        if (risky.blocked) {
            val count = UBlockLiteEngine.recordBlocked(this, 1)
            blockedAdsCount.set(count)
            refreshAdBlockPill()
            showHudMessage("🛡 Blocked risky site (${risky.listName})")
            return
        }
        synchronized(detected) { detected.clear() }
        refreshFab()
        val isAuth = isGoogleAuthUrl(url)
        val cleanUrl = if (isAuth) url else UBlockLiteEngine.stripTrackingParams(url)
        lastLoadedUrl = cleanUrl
        syncAddressBarDisplay(cleanUrl)
        if (isAuth) {
            webView.loadUrl(cleanUrl)
        } else {
            webView.loadUrl(cleanUrl, PRIVACY_HEADERS)
        }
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
        showDialogSafe(dialog)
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

        val modeNames = arrayOf("MP3 320K", "MP3 192K", "MP4 Auto Best", "MP4 4K 2160P", "MP4 2K 1440P", "MP4 1080P", "MP4 720P", "MP4 480P")
        val modes = arrayOf("yt-mp3", "yt-mp3", "yt-mp4", "yt-mp4", "yt-mp4", "yt-mp4", "yt-mp4", "yt-mp4")
        val bitrates = intArrayOf(320, 192, 192, 192, 192, 192, 192, 192)
        val heights = intArrayOf(0, 0, 0, 2160, 1440, 1080, 720, 480)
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
                text = "▶ Stream"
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
        showDialogSafe(dialog)
    }

    private fun streamVideoInBackground(videoId: String, fallbackTitle: String) {
        Toast.makeText(this, "Starting ad-free background audio…", Toast.LENGTH_SHORT).show()
        runBgSafe {
            val pair = YouTubeGatewayClient.resolveAudioStreamPair(videoId, fallbackTitle = fallbackTitle)
            var primary = pair.firstOrNull()
            val backup = pair.getOrNull(1)
            if (primary == null) {
                primary = SealYtDlpEngine.resolveAudioStreamFallback(this, videoId)
            }
            runOnUiSafe {
                if (primary == null) {
                    Toast.makeText(this, "Could not resolve audio stream right now. Try Download MP3.", Toast.LENGTH_LONG).show()
                    return@runOnUiSafe
                }
                val streamTitle = primary.title.ifBlank { fallbackTitle }
                ArmacoPlaybackService.openTrack(
                    context = this,
                    uri = Uri.parse(primary.streamUrl),
                    title = streamTitle,
                    artist = primary.author,
                    queue = null,
                    speed = Float.NaN,
                    userAgent = primary.userAgent,
                    artworkUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    fallbackUrl = backup?.streamUrl,
                    fallbackUserAgent = backup?.userAgent,
                    videoId = videoId
                )
                Toast.makeText(this, "▶ Streaming ad-free via ${primary.gatewayName}", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("open_player_tab", true)
                        .putExtra("stream_title", streamTitle)
                        .putExtra("stream_artist", "${primary.author} · ${primary.gatewayName}")
                        .putExtra("stream_yt_id", videoId)
                )
                finish()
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
            Toast.makeText(this, "No compatible browser found for Custom Tab.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) {
            webView.saveState(outState)
        }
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
        bottomNavBar.visibility = chromeVis
        fabDownload.visibility = chromeVis
        if (isInPictureInPictureMode) {
            if (isDrawerOpen) closeSidebar(immediate = true)
            authNoticeBar.visibility = View.GONE
            downloadBanner.visibility = View.GONE
            webView.evaluateJavascript(
                "(function(){try{var v=document.querySelector('video');if(v){v.scrollIntoView({block:'start'});}}catch(e){}})();",
                null
            )
        }
    }

    private fun ensureMediaSession(): MediaSession? {
        if (mediaSession != null) return mediaSession
        return runCatching {
            MediaSession(this, "TigerBeatsYouTube").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() {
                        runOnUiSafe {
                            if (::webView.isInitialized) {
                                webView.evaluateJavascript(
                                    "(function(){var v=document.querySelector('video');if(v&&v.paused){v.play().catch(function(){});}})();",
                                    null
                                )
                            }
                            updateMediaSessionPlaybackState(playing = true)
                        }
                    }

                    override fun onPause() {
                        runOnUiSafe {
                            if (::webView.isInitialized) {
                                webView.evaluateJavascript(
                                    "(function(){var v=document.querySelector('video');if(v&&!v.paused){v.pause();}})();",
                                    null
                                )
                            }
                            updateMediaSessionPlaybackState(playing = false)
                        }
                    }
                })
                isActive = false
            }.also { mediaSession = it }
        }.getOrNull()
    }

    private fun updateMediaSessionPlaybackState(playing: Boolean, title: String? = null) {
        isWebVideoPlaying = playing
        if (!title.isNullOrBlank()) {
            activeVideoTitle = title.take(160)
        } else if (::webView.isInitialized) {
            val wvTitle = webView.title?.replace(" - YouTube", "")?.trim().orEmpty()
            if (wvTitle.isNotBlank() && !wvTitle.equals("YouTube", ignoreCase = true)) {
                activeVideoTitle = wvTitle.take(160)
            }
        }
        val bgEnabled = ReVancedEngine.getSettings(this).backgroundPlayEnabled
        if (!bgEnabled && !playing) {
            mediaSession?.isActive = false
            return
        }
        val session = ensureMediaSession() ?: return
        val pbState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE
            )
            .setState(
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (playing) playbackSpeed else 0f
            )
            .build()
        session.setPlaybackState(pbState)
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, activeVideoTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "TigerBeats YouTube")
                .build()
        )
        session.isActive = playing || isInPictureInPictureMode
    }

    private fun releaseMediaSession() {
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
    }

    override fun onPause() {
        scheduleCookieFlush()
        val inPip = isInPictureInPictureMode
        val bgEnabled = ReVancedEngine.getSettings(this).backgroundPlayEnabled
        if (bgEnabled && (inPip || isWebVideoPlaying)) {
            if (::webView.isInitialized) {
                runCatching { webView.resumeTimers() }
            }
            updateMediaSessionPlaybackState(playing = isWebVideoPlaying)
        } else if (!inPip && !bgEnabled && ::webView.isInitialized) {
            webView.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
        }
        if (isWebVideoPlaying) {
            updateMediaSessionPlaybackState(playing = true)
        }
        if (::btnAdBlock.isInitialized) {
            refreshAdBlockPill()
        }
    }

    override fun onDestroy() {
        releaseMediaSession()
        mainHandler.removeCallbacksAndMessages(null)
        if (::gestureHudPill.isInitialized) {
            gestureHudPill.removeCallbacks(hideHudRunnable)
            gestureHudPill.animate().cancel()
        }
        if (::drawerPanel.isInitialized) {
            drawerPanel.animate().cancel()
            drawerScrim.animate().cancel()
        }
        try { unregisterReceiver(conversionReceiver) } catch (_: Exception) {}
        runCatching { bgExecutor.shutdownNow() }
        exitFullscreenVideo()
        if (::webView.isInitialized) {
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface("TbStreamSniffer")
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_INITIAL_URL = "extra_initial_url"
        const val EXTRA_BROWSER_MODE = "extra_browser_mode"
        private const val HOME_URL = "https://m.youtube.com/"
        private const val YT_PREFS_NAME = "tigerbeats_yt_prefs"
        private const val KEY_PLAYBACK_SPEED = "yt_playback_speed"
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        val PLAYBACK_SPEEDS = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

        fun normalizePlaybackSpeed(raw: Float): Float {
            if (!raw.isFinite()) return 1.0f
            var best = 1.0f
            var bestDiff = Float.MAX_VALUE
            for (candidate in PLAYBACK_SPEEDS) {
                val diff = abs(candidate - raw)
                if (diff < bestDiff) {
                    bestDiff = diff
                    best = candidate
                }
            }
            return best
        }

        private val PREFERRED_CUSTOM_TAB_PACKAGES = listOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.brave.browser",
            "org.mozilla.firefox"
        )
        private val GOOGLE_AUTH_HOST_REGEX = Regex(
            "(?i)^(?:(?:accounts|myaccount|gds|consent|ogs|signin)\\.google(?:\\.co)?\\.[a-z]{2,3}|" +
                "(?:accounts|myaccount|gds|consent|ogs|signin)\\.google\\.com(?:\\.[a-z]{2})?|" +
                "apis\\.google\\.com|accounts\\.youtube\\.com|consent\\.youtube\\.com|" +
                "(?:www\\.)?recaptcha\\.net)$"
        )
        private val YOUTUBE_OR_GOOGLE_HOST_REGEX = Regex(
            "(?i)^(?:[a-z0-9-]+\\.)*(?:youtube\\.com|youtu\\.be|google\\.com|google\\.co\\.[a-z]{2}|google\\.com\\.[a-z]{2}|gstatic\\.com|googleusercontent\\.com)$"
        )
        private val DOMAIN_CANDIDATE_REGEX = Regex(
            "^[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)+(?:[:/?#].*)?$"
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

        private val PRIVACY_HEADERS: Map<String, String> = mapOf(
            "DNT" to "1",
            "Sec-GPC" to "1"
        )

        private const val AD_CLEAN_AND_SNIFF_JS =
            SNIFF_ONLY_JS +
                "(function(){try{" +
                "if(window.__tbAdCleanInstalled)return;window.__tbAdCleanInstalled=true;" +
                "var reportAd=function(n){try{if(n>0&&window.TbStreamSniffer&&window.TbStreamSniffer.onAdBlocked){window.TbStreamSniffer.onAdBlocked(n);}}catch(e){}};" +
                "var AD_KEYS=['adSlotRenderer','ytmAdSlotRenderer','adBreakServiceRenderer','promotedSparklesWebRenderer','promotedSparklesTextSearchRenderer','promotedVideoRenderer','promotedVideoInlineRenderer','inFeedAdLayoutRenderer','displayAdRenderer','compactPromotedVideoRenderer','bannerPromoRenderer','statementBannerRenderer','mealbarPromoRenderer','searchPyvRenderer','adPlacementRenderer','playerLegacyDesktopWatchAdsRenderer','instreamVideoAdRenderer','instreamAdPlayerOverlayRenderer','actionCompanionAdRenderer','brandInteractionRenderer','reelAdRenderer','enforcementMessageViewModel','bkaEnforcementMessageViewModel','aboutThisAdRenderer','merchandiseShelfRenderer'];" +
                "var stripAds=function(obj){" +
                "if(!obj||typeof obj!=='object')return 0;var removed=0;" +
                "if(Array.isArray(obj.adPlacements)&&obj.adPlacements.length){removed+=obj.adPlacements.length;obj.adPlacements=[];}" +
                "if(Array.isArray(obj.playerAds)&&obj.playerAds.length){removed+=obj.playerAds.length;obj.playerAds=[];}" +
                "if(Array.isArray(obj.adSlots)&&obj.adSlots.length){removed+=obj.adSlots.length;obj.adSlots=[];}" +
                "if(obj.adBreakHeartbeatParams){delete obj.adBreakHeartbeatParams;removed++;}" +
                "if(obj.adBreakParams){delete obj.adBreakParams;removed++;}" +
                "if(obj.adParams){delete obj.adParams;removed++;}" +
                "if(obj.adClientParams){delete obj.adClientParams;removed++;}" +
                "if(obj.adThrottling){delete obj.adThrottling;removed++;}" +
                "if(obj.auxiliaryUi&&obj.auxiliaryUi.messageRenderers&&obj.auxiliaryUi.messageRenderers.bkaEnforcementMessageViewModel){delete obj.auxiliaryUi.messageRenderers.bkaEnforcementMessageViewModel;removed++;}" +
                "if(Array.isArray(obj)){" +
                "for(var i=obj.length-1;i>=0;i--){" +
                "var item=obj[i];" +
                "if(item&&typeof item==='object'){" +
                "var isAd=false;for(var k=0;k<AD_KEYS.length;k++){if(item[AD_KEYS[k]]){isAd=true;break;}}" +
                "if(!isAd&&item.reelWatchEndpoint&&item.reelWatchEndpoint.adClientParams){isAd=true;}" +
                "if(isAd){obj.splice(i,1);removed++;}else{removed+=stripAds(item);}" +
                "}" +
                "}" +
                "}else{" +
                "var keys=Object.keys(obj);" +
                "for(var j=0;j<keys.length;j++){" +
                "var key=keys[j];" +
                "if(key==='contents'||key==='items'||key==='tabs'||key==='tabRenderer'||key==='content'||key==='sectionListRenderer'||key==='richGridRenderer'||key==='itemSectionRenderer'||key==='twoColumnWatchNextResults'||key==='results'||key==='secondaryResults'||key==='singleColumnBrowseResultsRenderer'||key==='singleColumnWatchNextResults'||key==='onResponseReceivedEndpoints'||key==='onResponseReceivedActions'||key==='playerResponse'||key==='auxiliaryUi'||key==='entries'||key==='engagementPanels'){" +
                "removed+=stripAds(obj[key]);" +
                "}" +
                "}" +
                "}" +
                "return removed;};" +
                "var hasAdHint=function(txt){return typeof txt==='string'&&txt.length>40&&(txt.indexOf('adPlacements')!==-1||txt.indexOf('playerAds')!==-1||txt.indexOf('adSlots')!==-1||txt.indexOf('adSlotRenderer')!==-1||txt.indexOf('promotedSparkles')!==-1||txt.indexOf('inFeedAdLayoutRenderer')!==-1||txt.indexOf('bkaEnforcement')!==-1||txt.indexOf('adClientParams')!==-1||txt.indexOf('adBreakServiceRenderer')!==-1);};" +
                // 1) Trap window.ytInitialPlayerResponse & ytInitialData BEFORE YouTube player bootstrap reads them
                "var hookGlobal=function(name){try{" +
                "var val=window[name];if(val&&typeof val==='object'){var c0=stripAds(val);if(c0>0)reportAd(c0);}" +
                "Object.defineProperty(window,name,{configurable:true,enumerable:true," +
                "get:function(){return val;}," +
                "set:function(v){if(v&&typeof v==='object'){var c=stripAds(v);if(c>0)reportAd(c);}val=v;}});" +
                "}catch(e){}};" +
                "hookGlobal('ytInitialPlayerResponse');hookGlobal('ytInitialData');" +
                // 2) Fast-path JSON.parse sanitizer (catches fetch, XHR, Response.json & inline player JSON immediately)
                "var origParse=JSON.parse;" +
                "if(origParse){JSON.parse=function(txt,rev){var parsed=origParse.call(JSON,txt,rev);" +
                "try{if(hasAdHint(txt)){var rm=stripAds(parsed);if(rm>0)reportAd(rm);}}catch(e){}" +
                "return parsed;};}" +
                // 3) Intercept fetch() & XMLHttpRequest player/get_watch/browse/next/search/reel responses
                "var isYtApiUrl=function(u){return !!(u&&(u.indexOf('youtubei/v1/player')!==-1||u.indexOf('youtubei/v1/get_watch')!==-1||u.indexOf('youtubei/v1/next')!==-1||u.indexOf('youtubei/v1/browse')!==-1||u.indexOf('youtubei/v1/search')!==-1||u.indexOf('youtubei/v1/reel')!==-1));};" +
                "var origRespJson=window.Response&&Response.prototype&&Response.prototype.json;" +
                "if(origRespJson){Response.prototype.json=function(){var u=this.url||'';var p=origRespJson.apply(this,arguments);" +
                "if(isYtApiUrl(u)){return p.then(function(data){try{var c=stripAds(data);if(c>0)reportAd(c);}catch(e){}return data;});}return p;};}" +
                "var origFetchAd=window.fetch;" +
                "if(origFetchAd){window.fetch=function(input,init){" +
                "var u=typeof input==='string'?input:(input&&input.url?input.url:'');" +
                "var p=origFetchAd.apply(this,arguments);" +
                "if(isYtApiUrl(u)){" +
                "return p.then(function(res){try{" +
                "var clone=res.clone();" +
                "return clone.text().then(function(txt){try{" +
                "if(!hasAdHint(txt))return res;" +
                "var data=origParse.call(JSON,txt);var c=stripAds(data);" +
                "if(c>0){reportAd(c);return new Response(JSON.stringify(data),{status:res.status,statusText:res.statusText,headers:res.headers});}" +
                "return res;}catch(e){return res;}});" +
                "}catch(e){return res;}});}" +
                "return p;};}" +
                "try{var origXhrOpen=XMLHttpRequest.prototype.open;var xhrDesc=Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype,'responseText');" +
                "if(origXhrOpen&&xhrDesc&&xhrDesc.get){" +
                "XMLHttpRequest.prototype.open=function(m,u){this.__tbUrl=String(u||'');return origXhrOpen.apply(this,arguments);};" +
                "Object.defineProperty(XMLHttpRequest.prototype,'responseText',{configurable:true,get:function(){" +
                "var raw=xhrDesc.get.call(this);try{if(isYtApiUrl(this.__tbUrl)&&hasAdHint(raw)){var d=origParse.call(JSON,raw);var c=stripAds(d);if(c>0){reportAd(c);return JSON.stringify(d);}}}catch(e){}return raw;}});}" +
                "}catch(e){}" +
                // 4) Transparent Ad-Layer CSS — eliminates grey ad overlay box & hides every ad/anti-adblock UI element
                "var s=document.getElementById('tb-ad-clean-css')||document.createElement('style');s.id='tb-ad-clean-css';" +
                "s.textContent='ytm-ad-slot-renderer,ad-slot-renderer,ytd-ad-slot-renderer,ytm-promoted-sparkles-web-renderer,ytm-promoted-sparkles-text-search-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,ytm-in-feed-ad-layout-renderer,ytd-in-feed-ad-layout-renderer,ytm-display-ad-renderer,ytm-banner-promo-renderer,ytm-statement-banner-renderer,ytm-mealbar-promo-renderer,ytm-app-banner-renderer,ytm-open-app-button,.open-app-button,.yt-upsell-dialog-renderer,ytm-merch-shelf-renderer,ytm-reel-ad-renderer,ytd-enforcement-message-view-model,ad-badge-view-model,ad-avatar-lockup-view-model," +
                ".ad-showing .video-ads,.ad-interrupting .video-ads,.ytp-ad-module,.ytp-ad-overlay-container,.ytp-ad-overlay-slot,.ytp-ad-message-container,.ytp-ad-player-overlay,.ytp-ad-player-overlay-layout,.ytp-ad-preview-container,.ytp-ad-preview-slot,.ytp-ad-image-overlay,.ytp-ad-text-overlay,.ytp-ad-progress-list,.ytp-ad-persistent-progress-bar-container,.ytp-ad-action-interstitial,.ytp-ad-skip-ad-slot{display:none!important;opacity:0!important;background:transparent!important;pointer-events:none!important;}" +
                ".html5-video-player.ad-showing,.html5-video-player.ad-interrupting{background:#000!important;}" +
                ".html5-video-player.ad-showing video,.html5-video-player.ad-interrupting video,.html5-video-player.ad-showing .html5-video-container,.html5-video-player.ad-interrupting .html5-video-container{opacity:0!important;background:transparent!important;}';" +
                "(document.head||document.documentElement).appendChild(s);" +
                // 5) Zero-grey-screen instant fallback ad-skipper + Shorts ad bypass + immediate real-video resume
                "var wasAd=false;var savedMuted=false;var savedRate=1;var adStallTicks=0;" +
                "var sweepAds=function(){try{" +
                "var adSlots=document.querySelectorAll('ytm-ad-slot-renderer,ad-slot-renderer,ytd-ad-slot-renderer,ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-in-feed-ad-layout-renderer,ytm-mealbar-promo-renderer,ytm-statement-banner-renderer,ytd-enforcement-message-view-model,ytm-reel-ad-renderer');" +
                "if(adSlots.length){var rm=0;for(var i=0;i<adSlots.length;i++){var n=adSlots[i];if(n.style.display!=='none'){n.style.display='none';rm++;}}if(rm>0)reportAd(rm);}" +
                "var skip=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button,.ytp-ad-skip-button-modern,.ytp-ad-skip-button-container button,button.ytp-ad-skip-button-modern,.ytp-skip-ad-button__text,button[class*=\"skip-ad\"]');" +
                "if(skip){try{skip.click();}catch(e){}reportAd(1);}" +
                "var player=document.querySelector('#movie_player,.html5-video-player');" +
                "var adActive=!!(player&&(player.classList.contains('ad-showing')||player.classList.contains('ad-interrupting')||document.querySelector('.ytp-ad-player-overlay-layout,.ytp-ad-preview-container')));" +
                "var v=document.querySelector('video');" +
                "if(adActive&&v){" +
                "if(!wasAd){wasAd=true;adStallTicks=0;savedMuted=v.muted;savedRate=window.__tbPlaybackSpeed||v.playbackRate||1;reportAd(1);}" +
                "adStallTicks++;" +
                "v.muted=true;v.style.opacity='0';" +
                "try{v.playbackRate=16;}catch(e){}" +
                "if(isFinite(v.duration)&&v.duration>0){if(v.currentTime<v.duration-0.05){v.currentTime=v.duration;}}" +
                "else if(adStallTicks>=2){try{v.dispatchEvent(new Event('ended'));}catch(e){}}" +
                "if(adStallTicks>=3){try{player.classList.remove('ad-showing','ad-interrupting');v.style.opacity='';if(v.paused)v.play().catch(function(){});}catch(e){}}" +
                "}else if(v){" +
                "if(v.style.opacity==='0')v.style.opacity='';" +
                "if(wasAd){" +
                "wasAd=false;adStallTicks=0;v.muted=savedMuted;" +
                "var targetRate=window.__tbPlaybackSpeed||savedRate||1;" +
                "try{v.playbackRate=targetRate;}catch(e){}" +
                "try{if(v.paused)v.play().catch(function(){});}catch(e){}" +
                "}" +
                "}" +
                "}catch(e){}};" +
                "var sweepPending=false;var scheduleSweep=function(){if(sweepPending)return;sweepPending=true;setTimeout(function(){sweepPending=false;sweepAds();},140);};" +
                "var attachObserver=function(){if(!document.body)return false;if(window.__tbAdMoAttached)return true;window.__tbAdMoAttached=true;" +
                "var mo=new MutationObserver(scheduleSweep);" +
                "mo.observe(document.body,{childList:true,subtree:true,attributes:true,attributeFilter:['class']});return true;};" +
                "if(!attachObserver()){document.addEventListener('DOMContentLoaded',attachObserver,{once:true});}" +
                "sweepAds();" +
                "setInterval(function(){if(wasAd||document.querySelector('.ad-showing,.ad-interrupting')){sweepAds();}},200);" +
                "setInterval(function(){var p=location.pathname||'';if(wasAd||p.indexOf('/watch')===0||p.indexOf('/shorts')===0){sweepAds();}},1200);" +
                "}catch(e){}})();"

        private const val PO_TOKEN_HARVEST_JS =
            "(function(){try{" +
                "var vd=(window.ytcfg&&window.ytcfg.get)?(window.ytcfg.get('VISITOR_DATA')||''):'';" +
                "if(vd&&window.TbStreamSniffer){window.TbStreamSniffer.onPoTokenHarvested('',vd);}" +
                "var harvestPlayer=function(pr){try{" +
                "if(!pr||!pr.streamingData||!window.TbStreamSniffer)return;" +
                "var sd=pr.streamingData;" +
                "var list=[].concat(sd.formats||[],sd.adaptiveFormats||[]);" +
                "for(var i=0;i<list.length;i++){var f=list[i];if(f&&typeof f.url==='string'&&f.url.indexOf('https://')===0){" +
                "var mime=(f.mimeType||'').split(';')[0]||'video/mp4';" +
                "window.TbStreamSniffer.onStreamDetected(f.url,mime);" +
                "}}" +
                "if(typeof sd.hlsManifestUrl==='string'&&sd.hlsManifestUrl.indexOf('https://')===0){" +
                "window.TbStreamSniffer.onStreamDetected(sd.hlsManifestUrl,'application/vnd.apple.mpegurl');" +
                "}" +
                "}catch(e){}};" +
                "if(window.ytInitialPlayerResponse){harvestPlayer(window.ytInitialPlayerResponse);}" +
                "if(window.__tbPotIntercept)return;window.__tbPotIntercept=true;" +
                "var of=window.fetch;if(of){window.fetch=function(input,init){" +
                "var u=typeof input==='string'?input:(input&&input.url?input.url:'');" +
                "try{if(u.indexOf('youtubei/v1/player')!==-1&&init&&typeof init.body==='string'){" +
                "var b=JSON.parse(init.body);" +
                "var p=b&&b.serviceIntegrityDimensions&&b.serviceIntegrityDimensions.poToken;" +
                "var v=b&&b.context&&b.context.client&&b.context.client.visitorData;" +
                "if((p||v)&&window.TbStreamSniffer){window.TbStreamSniffer.onPoTokenHarvested(p||'',v||vd);}" +
                "}}catch(e){}" +
                "var resP=of.apply(this,arguments);" +
                "if(u.indexOf('youtubei/v1/player')!==-1){" +
                "resP.then(function(r){try{r.clone().json().then(harvestPlayer).catch(function(){});}catch(e){}}).catch(function(){});" +
                "}" +
                "return resP;};}" +
                "}catch(e){}})();"

        private const val HIDE_SHORTS_JS =
            "(function(){try{if(document.getElementById('tb-hide-shorts'))return;" +
                "var st=document.createElement('style');st.id='tb-hide-shorts';" +
                "st.innerHTML='ytm-reel-shelf-renderer,ytm-pivot-bar-item-renderer:has(.pivot-shorts),a[href*=\"/shorts/\"]{display:none!important;}';" +
                "document.head&&document.head.appendChild(st);}catch(e){}})();"

        private fun buildSpeedAndPreconnectJs(speed: Float): String {
            return "(function(){try{" +
                "window.__tbPlaybackSpeed=$speed;" +
                "window.__tbSetPlaybackSpeed=function(r){try{" +
                "window.__tbPlaybackSpeed=r;" +
                "var vids=document.querySelectorAll('video');" +
                "for(var i=0;i<vids.length;i++){" +
                "var pl=document.querySelector('#movie_player,.html5-video-player');" +
                "var inAd=!!(pl&&(pl.classList.contains('ad-showing')||pl.classList.contains('ad-interrupting')));" +
                "if(!inAd&&Math.abs(vids[i].playbackRate-r)>0.02){vids[i].playbackRate=r;}" +
                "}" +
                "}catch(e){}};" +
                "if(!window.__tbPreconnected){window.__tbPreconnected=true;" +
                "var h=document.head||document.documentElement;" +
                "if(h){var origins=['https://i.ytimg.com','https://youtubei.googleapis.com','https://rr1---sn.googlevideo.com'];" +
                "for(var j=0;j<origins.length;j++){try{var l=document.createElement('link');l.rel='preconnect';l.href=origins[j];l.crossOrigin='anonymous';h.appendChild(l);}catch(e){}}}" +
                "['play','loadedmetadata','durationchange'].forEach(function(ev){document.addEventListener(ev,function(){window.__tbSetPlaybackSpeed(window.__tbPlaybackSpeed||1);},true);});" +
                "}" +
                "window.__tbSetPlaybackSpeed($speed);" +
                "}catch(e){}})();"
        }

        private fun buildSmoothYouTubeAppJs(
            bgHex: String,
            accentHex: String,
            isLight: Boolean,
            lightweightCompositing: Boolean
        ): String {
            val bgRule = if (isLight) "" else "html,body,ytm-app{background:$bgHex!important;}"
            val videoLayerRule = if (lightweightCompositing) {
                "video{background:#000!important;}"
            } else {
                "video{background:#000!important;transform:translateZ(0);will-change:transform;}"
            }
            return "(function(){try{" +
                "if(!document.getElementById('tb-smooth-yt-app')){" +
                "var st=document.createElement('style');st.id='tb-smooth-yt-app';" +
                "st.textContent='$bgRule*{-webkit-tap-highlight-color:transparent!important;}" +
                "html,body{overscroll-behavior-y:contain;-webkit-overflow-scrolling:touch;}" +
                videoLayerRule +
                "ytm-pivot-bar-renderer,ytm-mobile-topbar-renderer .open-app-button,ytm-mealbar-promo-renderer,ytm-app-banner-renderer,.open-app-button,.yt-upsell-dialog-renderer,ytm-statement-banner-renderer{display:none!important;}" +
                ".page-container,ytm-browse{padding-bottom:14px!important;}" +
                "#tbSeekHud{position:fixed;z-index:99999;pointer-events:none;padding:10px 18px;border-radius:999px;font:700 13px/1 system-ui,sans-serif;color:#fff;background:rgba(10,14,24,0.82);border:1px solid $accentHex;box-shadow:0 8px 24px rgba(0,0,0,0.45);opacity:0;transform:scale(0.92);transition:opacity 160ms ease,transform 160ms ease;}';" +
                "(document.head||document.documentElement).appendChild(st);}" +
                "if(!window.__tbDoubleTapSeek){window.__tbDoubleTapSeek=true;" +
                "var hud=document.createElement('div');hud.id='tbSeekHud';(document.body||document.documentElement).appendChild(hud);" +
                "var lastTapTime=0,lastSide='',accSec=0,hudTimer=0;" +
                "document.addEventListener('touchend',function(ev){try{" +
                "if(!ev.changedTouches||ev.changedTouches.length!==1)return;" +
                "var v=document.querySelector('video');if(!v||!isFinite(v.duration)||v.duration<=0)return;" +
                "var rect=v.getBoundingClientRect();var t=ev.changedTouches[0];" +
                "if(t.clientY<rect.top||t.clientY>rect.bottom||t.clientX<rect.left||t.clientX>rect.right)return;" +
                "var relX=(t.clientX-rect.left)/Math.max(1,rect.width);" +
                "var side=relX<0.36?'L':(relX>0.64?'R':'');" +
                "if(!side)return;" +
                "var now=Date.now();" +
                "if(now-lastTapTime<340&&side===lastSide){" +
                "accSec=(now-lastTapTime<700&&accSec>0)?accSec+10:10;" +
                "var delta=side==='R'?10:-10;" +
                "v.currentTime=Math.max(0,Math.min(v.duration,v.currentTime+delta));" +
                "hud.textContent=side==='R'?(accSec+'s »'):('« '+accSec+'s');" +
                "hud.style.top=Math.max(54,Math.round(rect.top+rect.height*0.42))+'px';" +
                "hud.style.left=side==='R'?'62%':'16%';" +
                "hud.style.opacity='1';hud.style.transform='scale(1)';" +
                "clearTimeout(hudTimer);hudTimer=setTimeout(function(){hud.style.opacity='0';hud.style.transform='scale(0.92)';accSec=0;},650);" +
                "lastTapTime=now;" +
                "}else{lastTapTime=now;lastSide=side;accSec=0;}" +
                "}catch(e){}},{passive:true});" +
                "}" +
                "}catch(e){}})();"
        }

        internal const val BG_PLAY_JS =
            "(function(){try{if(window.__tbBgPlay)return;window.__tbBgPlay=true;" +
                "Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});" +
                "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});" +
                "try{Object.defineProperty(document,'webkitHidden',{get:function(){return false;},configurable:true});}catch(_){}" +
                "try{Object.defineProperty(document,'webkitVisibilityState',{get:function(){return 'visible';},configurable:true});}catch(_){}" +
                "var stopVis=function(e){e.stopImmediatePropagation();};" +
                "document.addEventListener('visibilitychange',stopVis,true);" +
                "document.addEventListener('webkitvisibilitychange',stopVis,true);" +
                "function reportState(playing){try{if(window.TbStreamSniffer&&window.TbStreamSniffer.onPlaybackStateChanged){window.TbStreamSniffer.onPlaybackStateChanged(!!playing,document.title||'');}}catch(_){}}" +
                "function bindVideo(){var v=document.querySelector('video');if(!v||v.__tbBgBound)return;v.__tbBgBound=true;" +
                "v.addEventListener('play',function(){reportState(true);},true);" +
                "v.addEventListener('pause',function(){reportState(false);},true);" +
                "v.addEventListener('ended',function(){reportState(false);},true);" +
                "if(!v.paused){reportState(true);}}" +
                "function dismissContinueWatching(){try{" +
                "var dialogs=document.querySelectorAll('yt-confirm-dialog-renderer,ytm-confirm-dialog-renderer,tp-yt-paper-dialog,[role=\"dialog\"]');" +
                "for(var i=0;i<dialogs.length;i++){var d=dialogs[i];var txt=(d.innerText||d.textContent||'').toLowerCase();" +
                "if(txt.indexOf('continue watching')!==-1||txt.indexOf('video paused')!==-1){" +
                "var btns=d.querySelectorAll('button,yt-button-renderer,a,[role=\"button\"]');" +
                "for(var j=0;j<btns.length;j++){var b=btns[j];var bt=(b.innerText||b.textContent||b.getAttribute('aria-label')||'').trim().toLowerCase();" +
                "if(bt==='yes'||bt.indexOf('continue')!==-1||bt==='ok'){b.click();var v=document.querySelector('video');if(v&&v.paused){v.play().catch(function(){});}break;}}}}" +
                "}catch(_){}}" +
                "bindVideo();" +
                "window.__tbBgWatchTimer=setInterval(function(){bindVideo();dismissContinueWatching();},1500);" +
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

        private val PRIVATE_172_REGEX = Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")

        /**
         * Validates public HTTPS URLs for WebView navigation, supporting long Google/YouTube
         * sign-in & OAuth redirects (up to 8192 chars) while strictly rejecting non-HTTPS
         * schemes, embedded credentials, and loopback/private/link-local hosts.
         */
        fun isSafeHttpsUrl(address: String?): Boolean {
            if (address.isNullOrBlank()) return false
            val trimmed = address.trim()
            if (trimmed.length > 8192) return false
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            if (MediaLink.canonicalOrDirectMedia(trimmed) != null) return true
            val authority = trimmed.substring(8)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            if (authority.isEmpty() || authority.contains('@')) return false
            val host = if (authority.startsWith("[")) {
                authority.substringBefore(']') + "]"
            } else {
                authority.substringBefore(':')
            }.lowercase(Locale.ROOT).trimEnd('.')
            if (host.isEmpty() || host.any { it.isWhitespace() }) return false
            if (host == "localhost" ||
                host == "::1" ||
                host == "[::1]" ||
                host.startsWith("127.") ||
                host.startsWith("10.") ||
                host.startsWith("192.168.") ||
                host.startsWith("169.254.") ||
                host.startsWith("0.") ||
                host.startsWith("[fc") ||
                host.startsWith("[fd") ||
                host.startsWith("[fe80") ||
                PRIVATE_172_REGEX.matches(host) ||
                host.endsWith(".local") ||
                host.endsWith(".internal")
            ) {
                return false
            }
            return host.contains('.')
        }

        fun resolveAddressBarInput(raw: String, preferYouTubeSearch: Boolean = true): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return HOME_URL
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("g ") && trimmed.length > 2) {
                return "https://www.google.com/search?q=${Uri.encode(trimmed.substring(2).trim())}"
            }
            if (lower.startsWith("google ") && trimmed.length > 7) {
                return "https://www.google.com/search?q=${Uri.encode(trimmed.substring(7).trim())}"
            }
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
                !trimmed.contains(' ') && DOMAIN_CANDIDATE_REGEX.matches(trimmed) -> "https://$trimmed"
                preferYouTubeSearch -> "https://m.youtube.com/results?search_query=${Uri.encode(trimmed)}"
                else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
            }
        }

        fun isYouTubeOrGoogleDomain(address: String?): Boolean {
            if (address.isNullOrBlank()) return false
            val trimmed = address.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val authority = trimmed.substring(8)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            if (authority.isEmpty() || authority.contains('@')) return false
            val host = authority.substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
            return YOUTUBE_OR_GOOGLE_HOST_REGEX.matches(host)
        }

        fun isGoogleAuthUrl(address: String?): Boolean {
            if (address.isNullOrBlank()) return false
            val trimmed = address.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val afterScheme = trimmed.substring(8)
            val authority = afterScheme
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            if (authority.isEmpty() || authority.contains('@')) return false
            val host = authority.substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
            if (GOOGLE_AUTH_HOST_REGEX.matches(host)) return true
            val path = afterScheme.substringAfter('/', "").substringBefore('?').lowercase(Locale.ROOT)
            val isYtOrGoogle = host.endsWith(".youtube.com") || host == "youtube.com" ||
                host.endsWith(".google.com") || host == "google.com" || host.contains(".google.co.")
            if (isYtOrGoogle && (
                    path.startsWith("signin") ||
                        path.startsWith("accounts/") ||
                        path.startsWith("servicelogin") ||
                        path.startsWith("checkcookie") ||
                        path.startsWith("passivelogin") ||
                        path.startsWith("o/oauth2") ||
                        path.startsWith("recaptcha")
                    )
            ) {
                return true
            }
            return false
        }
    }
}
