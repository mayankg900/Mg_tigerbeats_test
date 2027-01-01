package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.example.queue.PersistentDownloadQueue
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Main Studio Activity hosting the authentic Liquid 3D DAW frontend via hardened WebViewAssetLoader
 * with generated SHA-256 CSP, complete native AndroidDawBridge (zero stubbed buttons),
 * fast multi-client YouTube search & Pipeline B ad-free streaming, Pipeline A conversion service,
 * SAF custom download folder support, PiP, smooth native splash overlay, and edge-to-edge WindowInsets.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var sink: ExportSink
    private lateinit var studioPolicy: String
    private lateinit var assetLoader: WebViewAssetLoader
    private var rootContainer: FrameLayout? = null
    private var splashOverlay: KhammaGhaniLaunchOverlay? = null
    private var splashDismissed: Boolean = false
    private var studioFirstPaintSeen: Boolean = false
    private var lastSafeBars: androidx.core.graphics.Insets = androidx.core.graphics.Insets.NONE
    private var webView: WebView? = null
    private var rendererCrashCount: Int = 0
    @Volatile private var rendererRecoveredLowMem: Boolean = false
    private var pendingMic: PermissionRequest? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var selectedConversionUri: String? = null
    @Volatile private var lastConversionStartError: String = ""
    @Volatile private var webAudioActive: Boolean = false
    private var playbackPageReady = false
    private val bgExecutor = Executors.newFixedThreadPool(3) { r ->
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            r.run()
        }, "tb-studio-bg").apply { isDaemon = true }
    }
    private val warmupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            r.run()
        }, "tb-studio-warmup").apply { isDaemon = true }
    }
    @Volatile private var cachedCacheBytes: Long = 0L
    @Volatile private var lastCacheScanMs: Long = 0L
    @Volatile private var cacheScanInFlight: Boolean = false

    private enum class PendingGoogleAction { NONE, SIGN_IN, DRIVE_BACKUP, DRIVE_RESTORE }
    @Volatile private var pendingGoogleAction: PendingGoogleAction = PendingGoogleAction.NONE
    @Volatile private var pendingDriveBackupPayload: String? = null

    @Volatile private var cachedCloudRepo: FirebaseCloudRepository? = null
    private fun getCloudRepoOrNull(): FirebaseCloudRepository? {
        cachedCloudRepo?.let { return it }
        if (!FirebaseAuthManager.isFirebaseReady(applicationContext)) return null
        return runCatching { FirebaseCloudRepository(applicationContext) }
            .onSuccess { cachedCloudRepo = it }
            .getOrNull()
    }
    private var cloudBackupObserverJob: Job? = null
    private var firebaseAuthStateListener: FirebaseAuth.AuthStateListener? = null
    private var googleLoginGateView: ComposeView? = null
    private var roundDiscYouTube: RoundDiscYouTubeController? = null
    @Volatile private var lastFirebaseCloudSyncMs: Long = 0L
    @Volatile private var hasFirebaseCloudBackup: Boolean = false
    @Volatile private var autoSignInAttempted: Boolean = false
    @Volatile private var lastObservedMainFrameUrl: String? = null

    private fun isTrustedBridgeCall(): Boolean {
        val mainUrl = lastObservedMainFrameUrl
        val ok = isTrustedBridgeUrl(mainUrl)
        if (!ok) {
            Log.w("MainActivity", "Blocked untrusted AndroidDawBridge invocation")
        }
        return ok
    }
    private val splashFailsafeRunnable = Runnable {
        if (!isFinishing && !isDestroyed) dismissSplashOverlay(force = true)
    }
    private val splashPostLoadSettleRunnable = Runnable {
        if (!isFinishing && !isDestroyed && !splashDismissed) {
            splashOverlay?.updateLoadProgress(100, "Studio ready")
            dismissSplashOverlay(force = true)
        }
    }
    private val deferredWarmupRunnable = Runnable {
        scheduleDeferredWarmup()
    }

    private fun submitBgSafe(block: () -> Unit) {
        if (isFinishing || isDestroyed || bgExecutor.isShutdown) return
        runCatching { bgExecutor.submit(block) }
    }

    private val googleAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val action = pendingGoogleAction
        val payload = pendingDriveBackupPayload
        pendingGoogleAction = PendingGoogleAction.NONE
        pendingDriveBackupPayload = null
        val needsDrive = action == PendingGoogleAction.DRIVE_BACKUP || action == PendingGoogleAction.DRIVE_RESTORE
        val parsed = GoogleDriveBackupManager.parseAuthorizationResult(
            context = this,
            data = result.data,
            includeDriveScope = needsDrive,
            resultCode = result.resultCode
        )
        parsed.onSuccess { accessToken ->
            executeAuthorizedGoogleAction(accessToken, action, payload)
        }.onFailure { err ->
            val msg = err.message ?: "Google sign-in was cancelled."
            notifyGoogleError(msg, action)
        }
    }

    private val playbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            syncPlaybackPage()
        }
    }

    private val ytDiscControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val cmd = intent.getStringExtra("command").orEmpty()
            runOnUiThread {
                when (cmd) {
                    "toggle" -> roundDiscYouTube?.togglePlayPause()
                    "pause" -> roundDiscYouTube?.setPlaying(false)
                    "play" -> roundDiscYouTube?.setPlaying(true)
                    "stop" -> roundDiscYouTube?.close()
                }
                BackgroundPlayCardController.updateYtDiscState(
                    active = roundDiscYouTube?.isActive() == true,
                    playing = roundDiscYouTube?.isPlaying() == true,
                    title = roundDiscYouTube?.currentTitle(),
                    author = roundDiscYouTube?.currentAuthor(),
                    posSec = roundDiscYouTube?.currentTimeSec() ?: 0.0,
                    durSec = roundDiscYouTube?.durationSec() ?: 0.0
                )
            }
        }
    }

    private val conversionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val wv = webView ?: return
            val msg = intent.getStringExtra("message").orEmpty()
            val state = intent.getStringExtra("state") ?: "running"
            val progress = intent.getIntExtra("progress", 0)
            val uri = intent.getStringExtra("uri").orEmpty()
            val name = intent.getStringExtra("name").orEmpty()
            val js = "if(window.onNativeConversionUpdate){window.onNativeConversionUpdate(" +
                "${JSONObject.quote(msg)},${JSONObject.quote(state)},$progress," +
                "${JSONObject.quote(uri)},${JSONObject.quote(name)});}"
            wv.post { wv.evaluateJavascript(js, null) }
        }
    }

    private fun installLightweightCrashTrace() {
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val appCacheDir = applicationContext.cacheDir
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val traceFile = java.io.File(appCacheDir, "last_crash.txt")
                val topFrames = throwable.stackTrace.take(6).joinToString("\n") { "  at $it" }
                val payload = buildString {
                    appendLine("timeMs=${System.currentTimeMillis()}")
                    appendLine("thread=${thread.name}")
                    appendLine("exception=${throwable.javaClass.name}")
                    appendLine("message=${throwable.message.orEmpty().take(300)}")
                    append(topFrames)
                    appendLine()
                }
                traceFile.writeText(payload, StandardCharsets.UTF_8)
            } catch (_: Throwable) {
                // Never mask original crash while persisting diagnostics.
            } finally {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun readLastCrashReportText(): String {
        val sections = mutableListOf<String>()
        try {
            val traceFile = java.io.File(cacheDir, "last_crash.txt")
            if (traceFile.isFile) {
                val content = runCatching { traceFile.readText(StandardCharsets.UTF_8).trim() }.getOrDefault("")
                if (content.isNotEmpty()) {
                    sections.add(content.take(2000))
                }
            }
        } catch (_: Throwable) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val latest = am?.getHistoricalProcessExitReasons(packageName, 0, 1)?.firstOrNull()
                if (latest != null) {
                    val prefs = getSharedPreferences(THEME_PREFS, MODE_PRIVATE)
                    val lastClearedTs = prefs.getLong("last_cleared_exit_ts", 0L)
                    val reasonName = when (latest.reason) {
                        android.app.ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH"
                        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE"
                        android.app.ApplicationExitInfo.REASON_ANR -> "REASON_ANR"
                        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY"
                        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "REASON_EXCESSIVE_RESOURCE_USAGE"
                        else -> null
                    }
                    if (reasonName != null && latest.timestamp > lastClearedTs) {
                        val pssMb = String.format(Locale.US, "%.1f", latest.pss / 1024.0)
                        val rssMb = String.format(Locale.US, "%.1f", latest.rss / 1024.0)
                        val desc = latest.description?.trim().orEmpty().ifEmpty { "(none)" }
                        sections.add(
                            buildString {
                                appendLine("OS Exit Reason: $reasonName")
                                appendLine("Description: $desc")
                                appendLine("Memory: PSS=${pssMb} MB, RSS=${rssMb} MB")
                                append("Importance: ${latest.importance}")
                            }
                        )
                    }
                }
            } catch (_: Throwable) {}
        }

        return sections.joinToString("\n\n---\n\n")
    }

    private fun clearLastCrashReportData(): Boolean {
        return try {
            val traceFile = java.io.File(cacheDir, "last_crash.txt")
            if (traceFile.isFile) {
                runCatching { traceFile.delete() }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val latestTs = runCatching {
                    am?.getHistoricalProcessExitReasons(packageName, 0, 1)?.firstOrNull()?.timestamp ?: 0L
                }.getOrDefault(0L)
                val markTs = maxOf(latestTs, System.currentTimeMillis())
                getSharedPreferences(THEME_PREFS, MODE_PRIVATE)
                    .edit()
                    .putLong("last_cleared_exit_ts", markTs)
                    .apply()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val savedTheme = getSharedPreferences(THEME_PREFS, MODE_PRIVATE).getString("studio_theme", "obsidian-fury-armaco") ?: "obsidian-fury-armaco"
        val themeSpec = LiquidThemePalette.forTheme(savedTheme)
        val barStyle = if (themeSpec.isLightSystemBars) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        super.onCreate(savedInstanceState)
        installLightweightCrashTrace()
        configureAppCheck(this, intent)
        // Deep-route optional launcher aliases (.BrowserLauncherAlias / .YouTubeLauncherAlias)
        // before creating the Studio WebView or splash overlay for instant, zero-flicker opening.
        if (routeToAlternateLauncherIfNeeded(LaunchDestination.fromIntent(intent), isColdStart = true)) {
            return
        }
        YouTubeGatewayClient.bindContext(this)
        sink = ExportSink(this)

        studioPolicy = try {
            BufferedReader(InputStreamReader(assets.open("studio-policy.txt"), StandardCharsets.UTF_8)).use {
                it.readLine() ?: throw java.io.IOException("Empty CSP")
            }
        } catch (_: java.io.IOException) {
            finish()
            return
        }

        val container = FrameLayout(this).apply {
            setBackgroundColor(themeSpec.windowBgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootContainer = container

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/res/", WebViewAssetLoader.ResourcesPathHandler(this))
            .build()

        bgExecutor.submit {
            try { UBlockLiteEngine.ensureLoaded(applicationContext) } catch (_: Throwable) {}
        }
        WebViewRenderGuard.pruneInvalidVariationSeeds(applicationContext)
        val wv = createAndAttachStudioWebView(container, themeSpec.windowBgColor)
        roundDiscYouTube = RoundDiscYouTubeController(
            activity = this,
            rootContainer = container,
            anchorStudioWebViewProvider = { webView }
        ) { stateJson ->
            webView?.post {
                webView?.evaluateJavascript(
                    "if(typeof window.__onRoundDiscYtState==='function'){window.__onRoundDiscYtState($stateJson);}",
                    null
                )
            }
        }
        val splash = buildLaunchSplashOverlay(themeSpec)
        container.addView(splash)
        setContentView(container)
        splashOverlay = splash

        // Real loading overlay: stays until WebView genuinely paints (or SKIP/Reload).
        // Recovery buttons auto-appear at 4.5s if stalled; hard failsafe caps at 6.5s so startup never stalls.
        splash.updateLoadProgress(12, "Loading TigerBeats Studio…")
        container.postDelayed(splashFailsafeRunnable, 6_500L)

        // Backup deferred warmup trigger in case JS onStudioFirstPaint callback is delayed
        container.postDelayed(deferredWarmupRunnable, 4_500L)

        // Single source of truth for insets across API 24–36+:
        // - rootContainer & splashOverlay stay full-bleed edge-to-edge behind bars
        // - splashOverlay receives insets to pad ONLY its inner controls
        // - webView gets exact systemBars + displayCutout + IME margins so HTML fixed layers NEVER overlap bars
        // - returning CONSUMED prevents Chromium on Android 15/16 from double-applying env(safe-area-inset-*)
        ViewCompat.setOnApplyWindowInsetsListener(container) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            lastSafeBars = safe
            applySafeMarginsToWebView(webView)
            splashOverlay?.let { ov ->
                ViewCompat.dispatchApplyWindowInsets(ov, insets)
            }
            googleLoginGateView?.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(container)

        WebView.setWebContentsDebuggingEnabled(
            BuildConfig.DEBUG && ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (googleLoginGateView != null) {
                    dismissOptionalGoogleLoginOverlay()
                    return
                }
                val activeWeb = webView
                if (activeWeb != null && playbackPageReady) {
                    val handled = AtomicBoolean(false)
                    // Watchdog: if WebView JS thread is busy/frozen (e.g. decoding audio), never trap the user inside the app
                    val watchdog = Runnable {
                        if (handled.compareAndSet(false, true)) {
                            exitAppCleanlyOnBack(fromWatchdog = true)
                        }
                    }
                    activeWeb.postDelayed(watchdog, 350L)
                    try {
                        activeWeb.evaluateJavascript(
                            "(function(){try{return typeof window.__handleAndroidBack==='function'?!!window.__handleAndroidBack():false;}catch(_){return false;}})()"
                        ) { result ->
                            activeWeb.removeCallbacks(watchdog)
                            if (handled.compareAndSet(false, true) && result != "true") {
                                exitAppCleanlyOnBack(fromWatchdog = false)
                            }
                        }
                    } catch (_: Throwable) {
                        activeWeb.removeCallbacks(watchdog)
                        if (handled.compareAndSet(false, true)) {
                            exitAppCleanlyOnBack(fromWatchdog = true)
                        }
                    }
                } else {
                    exitAppCleanlyOnBack(fromWatchdog = false)
                }
            }
        })

        ContextCompat.registerReceiver(
            this,
            conversionReceiver,
            IntentFilter(ConversionService.ACTION_BROADCAST_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            playbackReceiver,
            IntentFilter(ArmacoPlaybackService.ACTION_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            ytDiscControlReceiver,
            IntentFilter(BackgroundPlayCardService.ACTION_YT_DISC_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        applySystemBarContrast(savedTheme)
        lastObservedMainFrameUrl = STUDIO_PAGE
        wv.loadUrl(STUDIO_PAGE)
    }

    @Volatile
    private var deferredWarmupScheduled = false

    private fun scheduleDeferredWarmup() {
        if (deferredWarmupScheduled || isFinishing || isDestroyed) return
        deferredWarmupScheduled = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                runCatching { TigerBeatsStudioWidgetProvider.ensureWidgetReceiversEnabled(applicationContext) }
                runCatching { NewPipeExtractorEngine.ensureInitialized() }
                runCatching {
                    ConversionPriorityMemory.preferredId(
                        applicationContext,
                        ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_AUDIO
                    )
                }
                runCatching { SealYtDlpEngine.ensureInitialized(applicationContext) }
                runCatching {
                    PersistentDownloadQueue.mirrorAsync {
                        PersistentDownloadQueue.recoverAfterProcessDeath(applicationContext)
                    }
                }
                runCatching {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        registerFirebaseAuthListener()
                        if (!autoSignInAttempted) {
                            autoSignInAttempted = true
                            FirebaseAuthManager.attemptAutoSignIn(
                                context = this@MainActivity,
                                scope = lifecycleScope,
                                onAuthSuccess = { pushGoogleUserToWebView(showToast = false) },
                                onUnauthenticated = { pushGoogleUserToWebView(showToast = false) }
                            )
                        } else {
                            pushGoogleUserToWebView(showToast = false)
                        }
                    }
                }
                runCatching { SealYtDlpEngine.updateYtDlpOnColdStart(applicationContext) }
                runCatching { SealYtDlpEngine.autoUpdateYtDlpIfStale(applicationContext) }
                val status = runCatching { SealYtDlpEngine.statusJson(applicationContext) }.getOrNull()
                if (!status.isNullOrBlank()) {
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onSealEngineStatusUpdated){window.onSealEngineStatusUpdated($status);}",
                            null
                        )
                    }
                }
                val curPot = PoTokenManager.getCached(applicationContext)
                if (!curPot.hasVisitorData) {
                    PoTokenManager.fetchFreshVisitorData(YouTubeGatewayClient.defaultClient)?.let { vis ->
                        PoTokenManager.save(applicationContext, null, vis, "startup_visitor")
                    }
                }
                if (!curPot.isFresh()) {
                    PoTokenManager.mintPoTokenAsync(applicationContext) {
                        val potStatus = PoTokenManager.statusJson(applicationContext)
                        webView?.post {
                            webView?.evaluateJavascript(
                                "if(window.onPoTokenUpdated){window.onPoTokenUpdated($potStatus);}",
                                null
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createAndAttachStudioWebView(container: FrameLayout, bgColor: Int = Color.parseColor("#07090E")): WebView {
        val wv = WebView(this).apply {
            setBackgroundColor(bgColor)
            overScrollMode = View.OVER_SCROLL_NEVER
            WebViewRenderGuard.configureSafeLayer(this)
            val savedGpuMode = getSharedPreferences("tigerbeats_prefs", Context.MODE_PRIVATE)
                .getString("turbo_gpu_mode", "auto") ?: "auto"
            WebViewRenderGuard.applyTurboGpuProfile(this, savedGpuMode)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (request.isForMainFrame && isTrustedStudioOrigin(url) && trustedPage(url)) return false
                if (request.isForMainFrame && request.hasGesture() && request.url.scheme?.lowercase(Locale.ROOT) == "https") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    } catch (_: ActivityNotFoundException) {}
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                playbackPageReady = false
                lastObservedMainFrameUrl = if (url != null && trustedPage(url)) url else null
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val urlStr = request.url.toString()
                if (request.isForMainFrame && !(isTrustedStudioOrigin(urlStr) && trustedPage(urlStr))) {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                handleFastDeviceAudioRequest(request)?.let { return it }
                CorsRangeWebViewInterceptor.handleProxyRequest(request)?.let { return it }
                val assetResp = assetLoader.shouldInterceptRequest(request.url)
                if (assetResp != null) {
                    if (trustedPage(urlStr)) {
                        assetResp.responseHeaders = mapOf("Content-Security-Policy" to studioPolicy)
                    } else {
                        assetResp.responseHeaders = mapOf("Cache-Control" to "public, max-age=86400")
                    }
                    return assetResp
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && isTrustedStudioOrigin(url) && trustedPage(url)) {
                    lastObservedMainFrameUrl = url
                    playbackPageReady = true
                    rendererCrashCount = 0
                    splashOverlay?.updateLoadProgress(92, "Finishing Studio UI…")
                    // Backup reveal if JS onStudioFirstPaint callback was delayed/blocked
                    rootContainer?.removeCallbacks(splashPostLoadSettleRunnable)
                    rootContainer?.postDelayed(splashPostLoadSettleRunnable, 350L)
                    syncPlaybackPage()
                    handleIncomingAudioIntent(intent)
                    pushGoogleUserToWebView(showToast = false)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    val desc = error.description?.toString().orEmpty().ifBlank { "Unable to load Studio page" }
                    splashOverlay?.showLoadError("Load error: $desc")
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request.isForMainFrame && errorResponse.statusCode >= 400) {
                    splashOverlay?.showLoadError("HTTP ${errorResponse.statusCode} while loading Studio")
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view != webView) return true
                runCatching {
                    val infoLine = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        "WebView renderer gone: didCrash=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()}"
                    } else {
                        "WebView renderer gone"
                    }
                    java.io.File(cacheDir, "last_crash.txt").writeText(
                        "timeMs=${System.currentTimeMillis()}\n$infoLine\n",
                        StandardCharsets.UTF_8
                    )
                }
                playbackPageReady = false
                studioFirstPaintSeen = false
                lastObservedMainFrameUrl = null
                rendererRecoveredLowMem = true
                val parent = rootContainer ?: return true
                val activeSpec = LiquidThemePalette.forContext(this@MainActivity)
                try {
                    parent.removeView(view)
                    view.destroy()
                } catch (_: Exception) {}
                webView = null
                if (!isFinishing && !isDestroyed) {
                    if (splashOverlay == null) {
                        val recoveryOverlay = buildLaunchSplashOverlay(activeSpec)
                        splashOverlay = recoveryOverlay
                        splashDismissed = false
                        parent.addView(recoveryOverlay)
                        ViewCompat.requestApplyInsets(parent)
                    }
                    if (rendererCrashCount < 3) {
                        rendererCrashCount++
                        splashOverlay?.showLoadError("Renderer restarted — reloading Studio…")
                        parent.postDelayed({
                            if (!isFinishing && !isDestroyed && webView == null) {
                                val recovered = createAndAttachStudioWebView(parent, activeSpec.windowBgColor)
                                lastObservedMainFrameUrl = STUDIO_PAGE
                                recovered.loadUrl(STUDIO_PAGE)
                            }
                        }, 350L)
                    } else {
                        splashOverlay?.showLoadError("Renderer stopped repeatedly — tap Retry to reload Studio.")
                    }
                }
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (!splashDismissed) {
                    val mapped = (14 + (newProgress * 0.72f).toInt()).coerceIn(14, 86)
                    val label = when {
                        newProgress < 35 -> "Loading Studio core…"
                        newProgress < 70 -> "Initializing audio & visual modules…"
                        else -> "Preparing workspace…"
                    }
                    splashOverlay?.updateLoadProgress(mapped, label)
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val origin = request.origin?.toString()?.removeSuffix("/")
                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!trustedPage(wv.url) || origin != "https://appassets.androidplatform.net" ||
                    !wantsAudio || pendingMic != null
                ) {
                    request.deny()
                    return
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                } else {
                    pendingMic = request
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC_PERM)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (request == pendingMic) pendingMic = null
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (isFinishing || result == null || !trustedPage(url)) {
                    result?.cancel()
                    return true
                }
                showStyledDialog(
                    title = "TigerBeats Studio",
                    message = message.orEmpty(),
                    positiveLabel = "Continue",
                    negativeLabel = "Cancel",
                    onPositive = { result.confirm() },
                    onNegative = { result.cancel() }
                )
                return true
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (isFinishing || result == null || !trustedPage(url)) {
                    result?.confirm()
                    return true
                }
                showStyledDialog(
                    title = "TigerBeats Studio",
                    message = message.orEmpty(),
                    positiveLabel = "OK",
                    negativeLabel = null,
                    onPositive = { result.confirm() },
                    onNegative = { result.confirm() }
                )
                return true
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                if (!trustedPage(webView.url)) {
                    callback.onReceiveValue(null)
                    return false
                }
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(fileChooserParams.createIntent(), REQUEST_FILE_CHOOSER)
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }

        wv.addJavascriptInterface(AndroidDawBridge(), "AndroidBridge")
        container.addView(wv, 0)
        webView = wv
        applySafeMarginsToWebView(wv)
        return wv
    }

    private fun applySafeMarginsToWebView(wv: WebView?) {
        val view = wv ?: return
        val lp = (view.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        if (lp.leftMargin != lastSafeBars.left ||
            lp.topMargin != lastSafeBars.top ||
            lp.rightMargin != lastSafeBars.right ||
            lp.bottomMargin != lastSafeBars.bottom
        ) {
            lp.setMargins(lastSafeBars.left, lastSafeBars.top, lastSafeBars.right, lastSafeBars.bottom)
            view.layoutParams = lp
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
            cornerRadius = radiusPx.toFloat()
        }

    private fun buildLaunchSplashOverlay(spec: LiquidThemePalette.Spec): KhammaGhaniLaunchOverlay {
        return KhammaGhaniLaunchOverlay(
            context = this,
            themeSpec = spec,
            onSkipRequested = { dismissSplashOverlay(force = true) },
            onRetryRequested = {
                rendererCrashCount = 0
                val wv = webView
                if (wv != null) {
                    playbackPageReady = false
                    studioFirstPaintSeen = false
                    wv.stopLoading()
                    lastObservedMainFrameUrl = STUDIO_PAGE
                    wv.loadUrl(STUDIO_PAGE)
                } else {
                    rootContainer?.let { parent ->
                        val recovered = createAndAttachStudioWebView(parent, spec.windowBgColor)
                        lastObservedMainFrameUrl = STUDIO_PAGE
                        recovered.loadUrl(STUDIO_PAGE)
                    }
                }
            }
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
    }

    private fun dismissSplashOverlay(force: Boolean = false) {
        if (splashDismissed) return
        val overlay = splashOverlay ?: return
        splashDismissed = true
        rootContainer?.removeCallbacks(splashPostLoadSettleRunnable)
        rootContainer?.removeCallbacks(splashFailsafeRunnable)
        overlay.isClickable = false
        overlay.isFocusable = false
        overlay.animate().cancel()
        val cleanupOverlay = {
            if (splashOverlay === overlay) {
                overlay.cancelAndCleanup()
                overlay.visibility = View.GONE
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                splashOverlay = null
            }
        }
        if (force && !areAnimatorsEnabledCompat(this)) {
            cleanupOverlay()
            return
        }
        // Guaranteed cleanup timer so a cancelled fade animation can never leave the overlay stuck on screen
        rootContainer?.postDelayed({ cleanupOverlay() }, 320L)
        overlay.animate()
            .alpha(0f)
            .scaleX(1.02f)
            .scaleY(1.02f)
            .setDuration(180L)
            .withEndAction { cleanupOverlay() }
            .start()
    }

    private fun showStyledDialog(
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String?,
        onPositive: () -> Unit,
        onNegative: () -> Unit
    ) {
        if (isFinishing || isDestroyed) return
        val spec = LiquidThemePalette.forContext(this)
        val strokeCol = LiquidThemePalette.withAlpha(spec.accentColor, 115)
        val secFill = if (spec.isLightSystemBars) Color.parseColor("#FCE7F3") else Color.parseColor("#20232B")
        val secStroke = LiquidThemePalette.withAlpha(spec.accentColor, 76)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(spec.surfaceStartColor)
                setStroke(dp(1), strokeCol)
            }
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(spec.titleColor)
            textSize = 16f
        })
        card.addView(TextView(this).apply {
            text = message
            setTextColor(spec.subtitleColor)
            textSize = 13.5f
            setPadding(0, dp(10), 0, dp(16))
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val dialog = AlertDialog.Builder(this)
            .setView(card)
            .setOnCancelListener { onNegative() }
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        if (negativeLabel != null) {
            btnRow.addView(Button(this).apply {
                text = negativeLabel
                isAllCaps = false
                setTextColor(spec.titleColor)
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(secFill)
                    setStroke(dp(1), secStroke)
                }
                minHeight = dp(48)
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(44)
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    dialog.dismiss()
                    onNegative()
                }
            })
        }
        btnRow.addView(Button(this).apply {
            text = positiveLabel
            isAllCaps = false
            setTextColor(spec.playIconTintColor)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(spec.accentColor)
                setStroke(dp(1), spec.secondaryAccentColor)
            }
            minHeight = dp(48)
            setPadding(dp(18), 0, dp(18), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(44)
            )
            setOnClickListener {
                dialog.dismiss()
                onPositive()
            }
        })
        card.addView(btnRow)
        dialog.show()
    }

    private fun applySystemBarContrast(themeMode: String) {
        val spec = LiquidThemePalette.forContext(this)
        val liquidBackdrop = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(spec.surfaceStartColor, spec.windowBgColor, spec.surfaceEndColor)
        )
        rootContainer?.background = liquidBackdrop
        webView?.setBackgroundColor(spec.windowBgColor)

        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.Q..Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = spec.isLightSystemBars
            isAppearanceLightNavigationBars = spec.isLightSystemBars
        }

        // Sync active Liquid 3D theme immediately to Home-Screen Widgets, Floating Card & Media Notification
        CustomThemeStore.refreshAllSurfaces(this)
    }

    private fun pushCustomThemeToWebView() {
        val customJson = CustomThemeStore.loadActiveJsonString(this)
        val js = if (customJson.isNotEmpty()) {
            "if(window.applyCustomStudioTheme){window.applyCustomStudioTheme(${JSONObject.quote(customJson)});}"
        } else {
            val baseTheme = LiquidThemePalette.currentThemeId(this)
            "if(window.applyCustomStudioTheme){window.applyCustomStudioTheme(null);}if(window.applyStudioTheme){window.applyStudioTheme(${JSONObject.quote(baseTheme)},false);}"
        }
        webView?.post { webView?.evaluateJavascript(js, null) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_MIC_PERM -> {
                if (pendingMic != null) {
                    val req = pendingMic
                    pendingMic = null
                    if (trustedPage(webView?.url) && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                        req?.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    } else {
                        req?.deny()
                    }
                }
            }
            REQUEST_AUDIO_PERM -> {
                val readPerm = requiredAudioReadPermission()
                val audioGranted = permissions.indices.any { i ->
                    permissions[i] == readPerm &&
                        grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED
                }
                if (audioGranted && playbackPageReady) {
                    webView?.evaluateJavascript(
                        "if(typeof scanDeviceStorageSongs==='function'){scanDeviceStorageSongs(true);}",
                        null
                    )
                } else if (permissions.isNotEmpty() && !audioGranted && !shouldShowRequestPermissionRationale(readPerm)) {
                    showStoragePermissionSettingsDialog()
                }
            }
            REQUEST_EXPORT_PERM -> {
                val writeGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
                    permissions.indices.any { i ->
                        permissions[i] == Manifest.permission.WRITE_EXTERNAL_STORAGE &&
                            grantResults.getOrNull(i) == PackageManager.PERMISSION_GRANTED
                    }
                if (writeGranted) {
                    Toast.makeText(this, "Storage permission granted. Retry export.", Toast.LENGTH_SHORT).show()
                } else if (permissions.isNotEmpty() && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                    showStoragePermissionSettingsDialog()
                }
            }
        }
    }

    private fun requiredAudioReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasAudioReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, requiredAudioReadPermission()) == PackageManager.PERMISSION_GRANTED

    private fun hasLegacyWritePermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun requestStoragePermissionsForScan() {
        val readPerm = requiredAudioReadPermission()
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(readPerm, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(readPerm)
        }
        requestStoragePermissionsInternal(perms, REQUEST_AUDIO_PERM, PREF_ASKED_READ_PERM)
    }

    private fun requestLegacyWritePermissionForExport() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        requestStoragePermissionsInternal(
            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
            REQUEST_EXPORT_PERM,
            PREF_ASKED_WRITE_PERM
        )
    }

    private fun requestStoragePermissionsInternal(
        permissions: Array<String>,
        requestCode: Int,
        askedPrefKey: String
    ) {
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return
        val prefs = getSharedPreferences(THEME_PREFS, MODE_PRIVATE)
        val askedBefore = prefs.getBoolean(askedPrefKey, false)
        val permanentlyDenied = askedBefore && missing.any { perm ->
            val isNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                perm == Manifest.permission.POST_NOTIFICATIONS
            !isNotifPerm && !shouldShowRequestPermissionRationale(perm)
        }
        if (permanentlyDenied) {
            showStoragePermissionSettingsDialog()
            return
        }
        prefs.edit().putBoolean(askedPrefKey, true).apply()
        requestPermissions(missing.toTypedArray(), requestCode)
    }

    private fun showStoragePermissionSettingsDialog() {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Storage permission required")
            .setMessage("Allow audio/storage access in App Settings to scan songs or export to Downloads.")
            .setPositiveButton("Open Settings") { _, _ ->
                try {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", packageName, null))
                    )
                } catch (_: Exception) {}
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Auto-show the theme-synced floating Background Playback Management Card when leaving
        // while a song, WebAudio Studio Mix, or YouTube Round Disc is playing.
        val ytActive = roundDiscYouTube?.isPlaying() == true
        BackgroundPlayCardController.onAppBackgrounded(
            context = this,
            webAudioActive = webAudioActive,
            ytDiscPlaying = ytActive,
            ytDiscTitle = roundDiscYouTube?.currentTitle(),
            ytDiscAuthor = roundDiscYouTube?.currentAuthor(),
            ytDiscPosSec = roundDiscYouTube?.currentTimeSec() ?: 0.0,
            ytDiscDurSec = roundDiscYouTube?.durationSec() ?: 0.0
        )
    }

    private fun enterFloatingMiniPlayerPip(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            webView?.evaluateJavascript(
                "if(window.__setBackgroundMiniPlayerActive){window.__setBackgroundMiniPlayerActive(true);}",
                null
            )
            val paramsBuilder = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 10))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                paramsBuilder.setAutoEnterEnabled(true)
                paramsBuilder.setSeamlessResizeEnabled(true)
                rootContainer?.let { root ->
                    val rect = android.graphics.Rect()
                    if (root.getGlobalVisibleRect(rect) && !rect.isEmpty) {
                        paramsBuilder.setSourceRectHint(rect)
                    }
                }
            }
            enterPictureInPictureMode(paramsBuilder.build())
        } catch (_: Exception) {
            false
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        }
        webView?.evaluateJavascript(
            "if(window.__setPipMode){window.__setPipMode($isInPictureInPictureMode);}" +
                "if(window.__setBackgroundMiniPlayerActive){window.__setBackgroundMiniPlayerActive($isInPictureInPictureMode);}",
            null
        )
    }

    override fun onStart() {
        super.onStart()
        ArmacoPlaybackService.setUiListening(this, true)
        syncPlaybackPage()
    }

    override fun onResume() {
        super.onResume()
        try {
            webView?.onResume()
            webView?.resumeTimers()
            roundDiscYouTube?.onHostResume()
        } catch (_: Throwable) {}
        FirebaseAuthManager.recoverPendingAuthResult(this, lifecycleScope) { _ ->
            dismissOptionalGoogleLoginOverlay()
            pushGoogleUserToWebView(showToast = true)
        }
        BackgroundPlayCardController.onAppForegrounded(this)
        if (playbackPageReady) {
            pushGoogleUserToWebView(showToast = false)
            pushCustomThemeToWebView()
            webView?.evaluateJavascript("if(window.refreshBgPlayControls){window.refreshBgPlayControls();}", null)
        }
        applySystemBarContrast(LiquidThemePalette.currentThemeId(this))
        val resumedInstall = AppUpdateManager.resumePendingInstallIfPermitted(this)
        if (resumedInstall != null) {
            val (state, msg) = when (resumedInstall) {
                AppUpdateManager.InstallResult.LAUNCHED -> "installing" to "Installer opened."
                AppUpdateManager.InstallResult.NEEDS_INSTALL_PERMISSION ->
                    "needs_permission" to "Allow 'Install unknown apps' to continue."
                AppUpdateManager.InstallResult.MISSING_FILE ->
                    "error" to "Downloaded APK missing. Tap Check for Update again."
                AppUpdateManager.InstallResult.FAILED ->
                    "error" to "Could not open the Android installer."
            }
            val payload = AppUpdateManager.stateJson(state = state, message = msg)
            webView?.post {
                webView?.evaluateJavascript(
                    "if(window.__onAppUpdateState){window.__onAppUpdateState(JSON.parse(${JSONObject.quote(payload)}));}",
                    null
                )
            }
        }
        val bgAllowed = BackgroundPlayCardController.isBackgroundPlayEnabled(this)
        updateWebViewRendererPriority(
            keepAliveInBackground = bgAllowed && (webAudioActive || (roundDiscYouTube?.isPlaying() == true))
        )
    }

    private fun updateWebViewRendererPriority(keepAliveInBackground: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val wv = webView ?: return
        runOnUiThread {
            try {
                // Keep Chromium's audio/renderer process protected from OOM eviction while
                // a Studio Mix is playing in the background, and release when idle.
                wv.setRendererPriorityPolicy(
                    WebView.RENDERER_PRIORITY_IMPORTANT,
                    !keepAliveInBackground
                )
            } catch (_: Throwable) {}
        }
    }

    override fun onPause() {
        val inPip = isInPictureInPictureMode
        val bgAllowed = BackgroundPlayCardController.isBackgroundPlayEnabled(this)
        val roundYtPlaying = roundDiscYouTube?.isPlaying() == true
        val authInFlight = FirebaseAuthManager.isInteractiveSignInInProgress()
        // Never pause WebView while WebAudio/Studio Mix, native playback, Google Sign-In, OR round YouTube disc is active
        // (when Background Play is enabled), otherwise Chromium throttles the audio thread / callbacks.
        val keepWebAlive = inPip || authInFlight || (bgAllowed && (webAudioActive || roundYtPlaying || ArmacoPlaybackService.isAnyPlaybackActive()))
        if (!keepWebAlive) {
            try { webView?.onPause() } catch (_: Throwable) {}
        }
        roundDiscYouTube?.onHostPause(allowBackgroundAudio = inPip || (bgAllowed && roundYtPlaying))
        super.onPause()
    }

    override fun onStop() {
        ArmacoPlaybackService.setUiListening(this, false)
        if (!isChangingConfigurations) {
            BackgroundPlayCardController.onAppBackgrounded(
                context = this,
                webAudioActive = webAudioActive,
                ytDiscPlaying = roundDiscYouTube?.isPlaying() == true,
                ytDiscTitle = roundDiscYouTube?.currentTitle(),
                ytDiscAuthor = roundDiscYouTube?.currentAuthor(),
                ytDiscPosSec = roundDiscYouTube?.currentTimeSec() ?: 0.0,
                ytDiscDurSec = roundDiscYouTube?.durationSec() ?: 0.0
            )
        }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            notifyWebViewMemoryPressure(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        notifyWebViewMemoryPressure(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    }

    private fun notifyWebViewMemoryPressure(level: Int) {
        val wv = webView ?: return
        if (!playbackPageReady) return
        wv.post {
            try {
                wv.evaluateJavascript(
                    "if(window.__armacoOnLowMemoryPressure){window.__armacoOnLowMemoryPressure($level);}",
                    null
                )
            } catch (_: Throwable) {}
        }
    }

    private fun syncPlaybackPage() {
        val state = ArmacoPlaybackService.playbackSnapshot()
        val wv = webView
        if (!playbackPageReady || wv == null || state == null) return
        wv.evaluateJavascript(
            "if(window.onNativeDevicePlaybackUpdate){window.onNativeDevicePlaybackUpdate($state,${SystemClock.elapsedRealtime()});}",
            null
        )
    }

    @Deprecated("Handled for WebView file chooser and SAF picker compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_FILE_CHOOSER -> {
                val cb = filePathCallback ?: return
                var picked = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                if (picked != null && picked.any { it == null || !contentUri(it.toString()) }) {
                    picked = null
                }
                cb.onReceiveValue(picked)
                filePathCallback = null
            }
            REQUEST_PICK_CONVERSION_MEDIA -> {
                val uri = if (resultCode == RESULT_OK) data?.data else null
                if (uri != null && contentUri(uri.toString())) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {}
                    selectedConversionUri = uri.toString()
                } else {
                    selectedConversionUri = null
                }
                val chosenUri = selectedConversionUri.orEmpty()
                val label = if (chosenUri.isNotEmpty() && uri != null) displayName(uri) else ""
                val mime = if (chosenUri.isNotEmpty() && uri != null) contentResolver.getType(uri).orEmpty().ifBlank { "media" } else ""
                webView?.post {
                    webView?.evaluateJavascript(
                        "window.onNativeMediaPicked?.(${JSONObject.quote(chosenUri)},${JSONObject.quote(label)},${JSONObject.quote(mime)})",
                        null
                    )
                }
                if (chosenUri.isNotEmpty() && uri != null) {
                    bgExecutor.submit {
                        val probed = SealYtDlpEngine.probeLocalMediaMetadata(applicationContext, uri)
                        val jsonStr = probed.toString()
                        webView?.post {
                            webView?.evaluateJavascript(
                                "window.onNativeMediaProbed?.(${JSONObject.quote(jsonStr)})",
                                null
                            )
                        }
                    }
                }
            }
            REQUEST_PLAYBACK_FILE -> {
                if (resultCode != RESULT_OK || !playbackPageReady) return
                val uri = data?.data ?: return
                if (!ArmacoPlaybackService.isLocalAudioUri(uri)) return
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {}
                sendAudioUriToPage(uri, "onNativePlaybackFilePicked", displayName(uri))
            }
            REQUEST_RESTORE_BACKUP -> {
                if (resultCode != RESULT_OK || !playbackPageReady) return
                val uri = data?.data ?: return
                bgExecutor.submit {
                    try {
                        val text = contentResolver.openInputStream(uri)?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                        if (!text.isNullOrBlank() && text.length <= 2_000_000) {
                            val js = "if(window.onV7LibraryBackupPicked){window.onV7LibraryBackupPicked(${JSONObject.quote(text)});}"
                            webView?.post { webView?.evaluateJavascript(js, null) }
                        }
                    } catch (_: Exception) {}
                }
            }
            REQUEST_CHOOSE_FOLDER -> {
                if (resultCode != RESULT_OK) return
                val treeUri = data?.data ?: return
                try {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.takePersistableUriPermission(treeUri, flags)
                } catch (_: SecurityException) {}
                val label = DownloadFolderStore.saveTreeUri(this, treeUri)
                webView?.evaluateJavascript(
                    "if(window.onDownloadFolderSelected){window.onDownloadFolderSelected(${JSONObject.quote(label)});}",
                    null
                )
                Toast.makeText(this, "Saved download folder: $label", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        } catch (_: RuntimeException) {}
        return uri.lastPathSegment ?: "Local audio"
    }

    private fun sendAudioUriToPage(uri: Uri, callback: String, title: String) {
        webView?.evaluateJavascript(
            "if(window.$callback){window.$callback(${JSONObject.quote(uri.toString())},${JSONObject.quote(title)});}",
            null
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra("FIREBASE_APPCHECK_DEBUG_TOKEN")) {
            configureAppCheck(this, intent)
        }
        if (routeToAlternateLauncherIfNeeded(LaunchDestination.fromIntent(intent), isColdStart = false)) {
            return
        }
        handleIncomingAudioIntent(intent)
    }

    /**
     * Routes alias-initiated launches straight to the dedicated Browser or YouTube mode screen.
     * Uses distinct task flags so opening one entry point never traps the user on another backstack.
     */
    private fun routeToAlternateLauncherIfNeeded(
        destination: LaunchDestination,
        isColdStart: Boolean
    ): Boolean {
        if (destination == LaunchDestination.DEFAULT) return false
        val targetIntent = Intent(this, YouTubeActivity::class.java).apply {
            destination.initialUrl?.let { putExtra(YouTubeActivity.EXTRA_INITIAL_URL, it) }
            putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, destination == LaunchDestination.BROWSER)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (isColdStart) {
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        }
        startActivity(targetIntent)
        if (isColdStart) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            }
            finish()
        }
        return true
    }

    private fun handleIncomingAudioIntent(intent: Intent?) {
        if (!playbackPageReady || intent == null) return
        if (intent.getBooleanExtra("open_converter_tab", false)) {
            val url = MediaLink.canonicalOrQuery(intent.getStringExtra("shared_youtube_url"))
            intent.removeExtra("open_converter_tab")
            intent.removeExtra("shared_youtube_url")
            val js = if (url == null) {
                "if(typeof switchV7Screen==='function')switchV7Screen('youtube');"
            } else {
                "if(typeof openYouTubeHubWithUrl==='function')openYouTubeHubWithUrl(${JSONObject.quote(url)},'yt-mp3');"
            }
            webView?.evaluateJavascript(js, null)
        }
        if (intent.getBooleanExtra("open_player_tab", false)) {
            val streamTitle = intent.getStringExtra("stream_title")
            val streamArtist = intent.getStringExtra("stream_artist")
            val streamYtId = intent.getStringExtra("stream_yt_id")
            intent.removeExtra("open_player_tab")
            intent.removeExtra("stream_title")
            intent.removeExtra("stream_artist")
            intent.removeExtra("stream_yt_id")
            val js = buildString {
                append("if(typeof window.dismissSplash==='function'){try{window.dismissSplash();}catch(_){}}")
                if (!streamTitle.isNullOrBlank()) {
                    append("if(typeof window.__tbRevealPlayingScreenDeckBox==='function'){")
                    append("window.__tbRevealPlayingScreenDeckBox(${JSONObject.quote(streamTitle)},${JSONObject.quote(streamArtist.orEmpty())},${JSONObject.quote(streamYtId.orEmpty())});")
                    append("}else{")
                    append("if(typeof switchV7Screen==='function')switchV7Screen('player');")
                    append("if(typeof window.__tbSetPlayerStage==='function')window.__tbSetPlayerStage('deck');")
                    append("}")
                } else {
                    append("if(typeof switchV7Screen==='function')switchV7Screen('player');")
                    append("if(typeof window.__tbSetPlayerStage==='function')window.__tbSetPlayerStage('deck');")
                }
            }
            webView?.evaluateJavascript(js, null)
        }
        if (intent.getBooleanExtra("open_in_studio_daw", false)) {
            val uri = intent.data
            intent.removeExtra("open_in_studio_daw")
            if (uri != null &&
                ArmacoPlaybackService.isLocalAudioUri(uri) &&
                !ArmacoPlaybackService.isPrivateAppFileUri(this, uri)
            ) {
                sendAudioUriToPage(uri, "openExternalAudioInStudio", displayName(uri))
            } else {
                webView?.evaluateJavascript(
                        "if(typeof switchV7Screen==='function')switchV7Screen('studio');",
                    null
                )
            }
        }
    }

    private fun sendPlaybackCommand(intent: Intent): Boolean {
        return try {
            startService(intent.setClass(this, ArmacoPlaybackService::class.java))
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun onDestroy() {
        playbackPageReady = false
        rootContainer?.removeCallbacks(splashPostLoadSettleRunnable)
        rootContainer?.removeCallbacks(splashFailsafeRunnable)
        rootContainer?.removeCallbacks(deferredWarmupRunnable)
        splashOverlay?.animate()?.cancel()
        splashOverlay?.cancelAndCleanup()
        splashOverlay = null
        stopFirebaseBackupObserver()
        firebaseAuthStateListener?.let { listener ->
            try { Firebase.auth.removeAuthStateListener(listener) } catch (_: Exception) {}
        }
        firebaseAuthStateListener = null
        try { unregisterReceiver(conversionReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(playbackReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(ytDiscControlReceiver) } catch (_: Exception) {}
        pendingMic?.deny()
        pendingMic = null
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        sink.discard()
        runCatching { bgExecutor.shutdownNow() }
        runCatching { warmupExecutor.shutdownNow() }
        if (webAudioActive) {
            webAudioActive = false
            // WebAudio runs inside this Activity's WebView; stop the WebAudio keep-alive
            // notification & wake lock cleanly on Activity teardown without disturbing native ExoPlayer.
            try {
                ArmacoPlaybackService.setWebAudioKeepAlive(applicationContext, false, null, null)
            } catch (_: Throwable) {}
        }
        roundDiscYouTube?.destroy()
        roundDiscYouTube = null
        webView?.let { wv ->
            wv.removeJavascriptInterface("AndroidBridge")
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun dirSizeBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        dir.listFiles()?.forEach { child ->
            total += if (child.isDirectory) dirSizeBytes(child) else child.length()
        }
        return total
    }

    private fun clearDirSafely(dir: File?) {
        dir?.listFiles()?.forEach { child ->
            if (child.name == "conversion-jobs" && ConversionService.isConversionRunning()) return@forEach
            if (child.isDirectory) {
                clearDirSafely(child)
                child.delete()
            } else {
                child.delete()
            }
        }
    }

    private fun startUnifiedGoogleAction(action: PendingGoogleAction, payloadJson: String?) {
        pendingGoogleAction = action
        pendingDriveBackupPayload = payloadJson
        val needsDrive = action == PendingGoogleAction.DRIVE_BACKUP || action == PendingGoogleAction.DRIVE_RESTORE
        GoogleDriveBackupManager.requestAuthorization(
            activity = this,
            includeDriveScope = needsDrive,
            onAuthorized = { accessToken ->
                pendingGoogleAction = PendingGoogleAction.NONE
                pendingDriveBackupPayload = null
                executeAuthorizedGoogleAction(accessToken, action, payloadJson)
            },
            onNeedsResolution = { pendingIntent ->
                try {
                    googleAuthLauncher.launch(
                        IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                    )
                } catch (e: Exception) {
                    pendingGoogleAction = PendingGoogleAction.NONE
                    pendingDriveBackupPayload = null
                    notifyGoogleError("Could not open Google account prompt: ${e.message.orEmpty()}", action)
                }
            },
            onError = { errMsg ->
                pendingGoogleAction = PendingGoogleAction.NONE
                pendingDriveBackupPayload = null
                notifyGoogleError(errMsg, action)
            }
        )
    }

    private fun evalJsSafely(js: String) {
        if (isFinishing || isDestroyed) return
        val wv = webView ?: return
        wv.post {
            if (!isFinishing && !isDestroyed && webView === wv) {
                try {
                    wv.evaluateJavascript(js, null)
                } catch (_: Throwable) {}
            }
        }
    }

    private fun executeAuthorizedGoogleAction(
        accessToken: String,
        action: PendingGoogleAction,
        payloadJson: String?
    ) {
        bgExecutor.submit {
            try {
                val cached = GoogleDriveBackupManager.getCachedAccount(this)
                if (!cached.signedIn || cached.email.isBlank()) {
                    GoogleDriveBackupManager.fetchUserInfoAndSyncStatus(this, accessToken)
                }
                // Always push merged Firebase + Drive user status so Drive never overwrites Firebase sign-in state
                pushGoogleUserToWebView(showToast = false)

                when (action) {
                    PendingGoogleAction.DRIVE_BACKUP -> {
                        val res = GoogleDriveBackupManager.uploadSingleBackup(
                            this,
                            accessToken,
                            payloadJson.orEmpty()
                        )
                        pushGoogleUserToWebView(showToast = false)
                        evalJsSafely(
                            "if(window.onGoogleDriveBackupResult){window.onGoogleDriveBackupResult(${res.ok},${JSONObject.quote(res.message)},${JSONObject.quote(res.modifiedTime)},${res.sizeBytes});}"
                        )
                    }
                    PendingGoogleAction.DRIVE_RESTORE -> {
                        val res = GoogleDriveBackupManager.restoreSingleBackup(this, accessToken)
                        evalJsSafely(
                            "if(window.onGoogleDriveRestoreResult){window.onGoogleDriveRestoreResult(${res.ok},${JSONObject.quote(res.payloadJson)},${JSONObject.quote(res.message)},${JSONObject.quote(res.modifiedTime)});}"
                        )
                    }
                    else -> Unit
                }
            } catch (e: Exception) {
                notifyGoogleError(e.message ?: "Google Drive sync failed.", action)
            }
        }
    }

    private fun dismissOptionalGoogleLoginOverlay() {
        val parent = rootContainer ?: return
        googleLoginGateView?.let { gate ->
            try {
                parent.removeView(gate)
            } catch (_: Throwable) {}
            googleLoginGateView = null
        }
    }

    private fun showOptionalGoogleLoginOverlay() {
        if (isFinishing || isDestroyed) return
        if (FirebaseAuthManager.currentUser() != null) return
        val parent = rootContainer ?: return
        if (googleLoginGateView != null) return
        if (!FirebaseAuthManager.isFirebaseReady(applicationContext)) return

        val gate = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setContent {
                GoogleSignInGateScreen(
                    onAuthenticated = { signedInUser ->
                        GoogleDriveBackupManager.syncFromFirebaseUser(applicationContext, signedInUser)
                        dismissOptionalGoogleLoginOverlay()
                        pushGoogleUserToWebView(showToast = true)
                    },
                    onSkip = {
                        dismissOptionalGoogleLoginOverlay()
                    }
                )
            }
        }
        parent.addView(gate)
        googleLoginGateView = gate
    }

    private fun registerFirebaseAuthListener() {
        if (firebaseAuthStateListener != null) return
        if (!FirebaseAuthManager.isFirebaseReady(applicationContext)) return
        try {
            val listener = FirebaseAuth.AuthStateListener { auth ->
                val user = auth.currentUser
                GoogleDriveBackupManager.syncFromFirebaseUser(applicationContext, user)
                if (user != null) {
                    runOnUiThread { dismissOptionalGoogleLoginOverlay() }
                    startFirebaseBackupObserver(user)
                } else {
                    stopFirebaseBackupObserver()
                }
                pushGoogleUserToWebView(showToast = false)
            }
            Firebase.auth.addAuthStateListener(listener)
            firebaseAuthStateListener = listener
        } catch (_: Exception) {}
    }

    private fun currentListeningProfile(): String {
        val raw = ArmacoPlaybackService.playbackSnapshot() ?: return "armaco_reference"
        return try {
            raw.optString("profile", "").trim().ifBlank { "armaco_reference" }
        } catch (_: Exception) {
            "armaco_reference"
        }
    }

    private fun startFirebaseBackupObserver(user: FirebaseUser) {
        cloudBackupObserverJob?.cancel()
        val repo = getCloudRepoOrNull() ?: return
        val uid = user.uid
        cloudBackupObserverJob = lifecycleScope.launch {
            val savedTheme = getSharedPreferences(THEME_PREFS, MODE_PRIVATE)
                .getString("studio_theme", "obsidian-fury-armaco") ?: "obsidian-fury-armaco"
            val savedProfile = currentListeningProfile()
            repo.upsertUserProfile(
                displayName = user.displayName ?: "Studio Producer",
                email = user.email,
                photoUrl = user.photoUrl?.toString(),
                activeTheme = savedTheme,
                listeningProfile = savedProfile
            )
            repo.observePrimaryBackup(uid)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                }
                .collect { backup ->
                    hasFirebaseCloudBackup = backup != null
                    lastFirebaseCloudSyncMs = (backup?.updatedAt ?: backup?.createdAt)?.toDate()?.time ?: 0L
                    pushGoogleUserToWebView(showToast = false)
                }
        }
    }

    private fun stopFirebaseBackupObserver() {
        cloudBackupObserverJob?.cancel()
        cloudBackupObserverJob = null
        hasFirebaseCloudBackup = false
        lastFirebaseCloudSyncMs = 0L
    }

    private fun buildMergedGoogleUserJson(firebaseUser: FirebaseUser?): String {
        val signedIn = firebaseUser != null
        val driveCached = if (signedIn) GoogleDriveBackupManager.getCachedAccount(this) else GoogleDriveBackupManager.AccountSnapshot(signedIn = false)
        val name = if (firebaseUser != null) {
            firebaseUser.displayName?.takeIf { it.isNotBlank() }
                ?: driveCached.name.ifBlank { "Studio Producer" }
        } else {
            ""
        }
        val email = if (firebaseUser != null) {
            firebaseUser.email?.takeIf { it.isNotBlank() } ?: driveCached.email
        } else {
            ""
        }
        val photoUrl = if (firebaseUser != null) {
            firebaseUser.photoUrl?.toString().orEmpty().ifBlank { driveCached.photoUrl }
        } else {
            ""
        }
        val hasDriveBackup = signedIn && (driveCached.lastDriveFileId.isNotBlank() || driveCached.lastDriveBackupMs > 0L)
        return JSONObject()
            .put("signedIn", signedIn)
            .put("firebaseSignedIn", signedIn)
            .put("oneLoginUnified", true)
            .put("uid", firebaseUser?.uid.orEmpty())
            .put("name", name)
            .put("email", email)
            .put("photoUrl", photoUrl)
            .put("hasDriveBackup", hasDriveBackup)
            .put("lastDriveBackupMs", driveCached.lastDriveBackupMs)
            .put("lastDriveSizeBytes", driveCached.lastDriveSizeBytes)
            .put("hasFirebaseCloudBackup", signedIn && hasFirebaseCloudBackup)
            .put("lastFirebaseCloudSyncMs", if (signedIn) lastFirebaseCloudSyncMs else 0L)
            .toString()
    }

    private fun pushGoogleUserToWebView(showToast: Boolean) {
        val userJson = buildMergedGoogleUserJson(FirebaseAuthManager.currentUser())
        evalJsSafely("if(window.onFirebaseGoogleUser){window.onFirebaseGoogleUser($userJson,$showToast);}")
    }

    private fun notifyGoogleError(message: String, action: PendingGoogleAction) {
        webView?.post {
            val js = when (action) {
                PendingGoogleAction.DRIVE_BACKUP ->
                    "if(window.onGoogleDriveBackupResult){window.onGoogleDriveBackupResult(false,${JSONObject.quote(message)},'',0);}"
                PendingGoogleAction.DRIVE_RESTORE ->
                    "if(window.onGoogleDriveRestoreResult){window.onGoogleDriveRestoreResult(false,'',${JSONObject.quote(message)},'');}"
                else ->
                    "if(window.onFirebaseGoogleError){window.onFirebaseGoogleError(${JSONObject.quote(message)});}"
            }
            webView?.evaluateJavascript(js, null)
        }
    }

    private fun openCustomTabUrl(url: String) {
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
            val preferred = listOf("com.android.chrome", "com.brave.browser", "org.mozilla.firefox")
            val pkg = CustomTabsClient.getPackageName(this, preferred, true)
            if (pkg != null) {
                customTabs.intent.setPackage(pkg)
            }
            customTabs.launchUrl(this, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "No compatible browser found for in-app sign-in.", Toast.LENGTH_LONG).show()
            }
        }
    }

    inner class AndroidDawBridge {
        @JavascriptInterface
        fun isAndroidApp(): Boolean = true

        @JavascriptInterface
        fun onStudioFirstPaint() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                studioFirstPaintSeen = true
                rootContainer?.removeCallbacks(splashPostLoadSettleRunnable)
                splashOverlay?.updateLoadProgress(100, "Studio ready")
                rootContainer?.postDelayed({ dismissSplashOverlay(force = false) }, 80L)
                rootContainer?.removeCallbacks(deferredWarmupRunnable)
                rootContainer?.postDelayed(deferredWarmupRunnable, 250L)
            }
        }

        @JavascriptInterface
        fun replayNativeOpening() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (splashOverlay != null || isFinishing || isDestroyed) return@runOnUiThread
                val parent = rootContainer ?: return@runOnUiThread
                val spec = LiquidThemePalette.forContext(this@MainActivity)
                val overlay = buildLaunchSplashOverlay(spec)
                splashDismissed = false
                splashOverlay = overlay
                parent.removeCallbacks(splashPostLoadSettleRunnable)
                parent.removeCallbacks(splashFailsafeRunnable)
                parent.addView(overlay)
                ViewCompat.requestApplyInsets(parent)
                overlay.updateLoadProgress(100, "Studio ready")
                val autoDismissDelayMs = if (areAnimatorsEnabledCompat(this@MainActivity)) 2200L else 1000L
                parent.postDelayed({
                    if (splashOverlay === overlay && !splashDismissed) {
                        dismissSplashOverlay(force = false)
                    }
                }, autoDismissDelayMs)
            }
        }

        @JavascriptInterface
        fun getSavedStudioTheme(): String =
            if (isTrustedBridgeCall()) {
                getSharedPreferences(THEME_PREFS, MODE_PRIVATE).getString("studio_theme", "obsidian-fury-armaco") ?: "obsidian-fury-armaco"
            } else {
                "obsidian-fury-armaco"
            }

        @JavascriptInterface
        fun setSavedStudioTheme(theme: String?) {
            if (!isTrustedBridgeCall()) return
            val clean = LiquidThemePalette.normalizeThemeId(theme)
            CustomThemeStore.clearActive(this@MainActivity, switchToPresetId = clean)
            runOnUiThread { applySystemBarContrast(clean) }
        }

        @JavascriptInterface
        fun onStudioThemeChanged(theme: String?) {
            if (!isTrustedBridgeCall()) return
            val clean = LiquidThemePalette.normalizeThemeId(theme)
            getSharedPreferences(THEME_PREFS, MODE_PRIVATE).edit().putString("studio_theme", clean).apply()
            runOnUiThread { applySystemBarContrast(clean) }
        }

        @JavascriptInterface
        fun openThemeStudio() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    ThemeStudioActivity.launch(this@MainActivity)
                }
            }
        }

        @JavascriptInterface
        fun getCustomThemeConfigJson(): String =
            if (isTrustedBridgeCall()) CustomThemeStore.loadActiveJsonString(this@MainActivity) else "{}"

        @JavascriptInterface
        fun saveCustomThemeConfigJson(json: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            val parsed = CustomThemeStore.parseJson(json) ?: return false
            CustomThemeStore.saveAndApply(this@MainActivity, parsed, enable = true)
            runOnUiThread {
                applySystemBarContrast(parsed.basePresetId)
                pushCustomThemeToWebView()
            }
            return true
        }

        @JavascriptInterface
        fun clearCustomThemeConfig() {
            if (!isTrustedBridgeCall()) return
            CustomThemeStore.clearActive(this@MainActivity)
            runOnUiThread {
                applySystemBarContrast(LiquidThemePalette.currentThemeId(this@MainActivity))
            }
        }

        @JavascriptInterface
        fun setEarGuardEnabled(enabled: Boolean) {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_EARGUARD).putExtra("enabled", enabled))
        }

        @JavascriptInterface
        fun openYouTubeBrowser() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    startActivity(Intent(this@MainActivity, YouTubeActivity::class.java))
                }
            }
        }

        @JavascriptInterface
        fun openLiquidBrowser(initialUrl: String? = null) {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    val safeUrl = initialUrl?.trim()
                        ?.takeIf { it.startsWith("https://", ignoreCase = true) && it.length <= 512 }
                        ?: "https://www.google.com/"
                    val browserIntent = Intent(this@MainActivity, YouTubeActivity::class.java)
                        .putExtra(YouTubeActivity.EXTRA_INITIAL_URL, safeUrl)
                    startActivity(browserIntent)
                }
            }
        }

        @JavascriptInterface
        fun openPrivateBrowser(initialUrl: String? = null) {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    val safeUrl = initialUrl?.trim()
                        ?.takeIf { it.startsWith("https://", ignoreCase = true) && it.length <= 512 }
                    PrivateBrowserActivity.launch(this@MainActivity, safeUrl)
                }
            }
        }

        @JavascriptInterface
        fun openStudioHub(initialTab: String? = null) {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    val safeTab = initialTab?.trim()?.lowercase()?.takeIf {
                        it in setOf(
                            StudioHubActivity.TAB_QUEUE,
                            StudioHubActivity.TAB_LIBRARY,
                            StudioHubActivity.TAB_LYRICS,
                            StudioHubActivity.TAB_AUDIO,
                            StudioHubActivity.TAB_HEALTH,
                            StudioHubActivity.TAB_FAQ
                        )
                    } ?: StudioHubActivity.TAB_QUEUE
                    StudioHubActivity.launch(this@MainActivity, safeTab)
                }
            }
        }

        @JavascriptInterface
        fun openCinemaPlayer(uri: String? = null, title: String? = null) {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    com.example.cinema.CinemaPlayerActivity.launch(
                        context = this@MainActivity,
                        videoUri = uri?.trim()?.takeIf { it.isNotEmpty() },
                        title = title?.trim()?.takeIf { it.isNotEmpty() },
                        sourceTag = "Studio"
                    )
                }
            }
        }

        @JavascriptInterface
        fun openSystemArmacoPanel() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    startActivity(Intent(this@MainActivity, com.tigerbeats.armaco.SystemArmacoActivity::class.java))
                }
            }
        }

        @JavascriptInterface
        fun openLauncherSettings() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    startActivity(Intent(this@MainActivity, LauncherSettingsActivity::class.java))
                }
            }
        }

        @JavascriptInterface
        fun isAdBlockEnabled(): Boolean =
            if (isTrustedBridgeCall()) UBlockLiteEngine.ensureLoaded(this@MainActivity).enabled else false

        @JavascriptInterface
        fun setAdBlockEnabled(enabled: Boolean): Boolean {
            if (!isTrustedBridgeCall()) return false
            return UBlockLiteEngine.updateConfig(this@MainActivity) {
                it.copy(enabled = enabled)
            }.enabled
        }

        @JavascriptInterface
        fun startSystemArmaco() {
            if (!isTrustedBridgeCall()) return
            com.tigerbeats.armaco.SystemArmacoEngine.start(applicationContext)
        }

        @JavascriptInterface
        fun stopSystemArmaco() {
            if (!isTrustedBridgeCall()) return
            com.tigerbeats.armaco.SystemArmacoEngine.stop(applicationContext)
        }

        @JavascriptInterface
        fun setSystemArmacoPreset(presetName: String?) {
            if (!isTrustedBridgeCall()) return
            val preset = com.tigerbeats.armaco.ArmacoPreset.fromNameOrDefault(presetName)
            com.tigerbeats.armaco.SystemArmacoEngine.setPreset(applicationContext, preset)
        }

        @JavascriptInterface
        fun activateSongLoverSystemMode() {
            if (!isTrustedBridgeCall()) return
            com.tigerbeats.armaco.SystemArmacoEngine.activateSongLoverMode(applicationContext)
        }

        @JavascriptInterface
        fun getSystemArmacoStatusJson(): String {
            if (!isTrustedBridgeCall()) return "{}"
            com.tigerbeats.armaco.SystemArmacoEngine.initialize(applicationContext)
            val st = com.tigerbeats.armaco.SystemArmacoEngine.state.value
            val cfg = st.config
            return JSONObject()
                .put("enabled", st.isEnabled && st.isServiceRunning)
                .put("running", st.isServiceRunning)
                .put("pausedForCall", st.isPausedForCall)
                .put("preset", cfg.preset.displayName)
                .put("songLover", cfg.preset == com.tigerbeats.armaco.ArmacoPreset.SONG_LOVER)
                .put("cleanBoostDb", cfg.cleanQualityBoostDb.toDouble())
                .put("totalLiftDb", cfg.computeTotalCleanLiftDb(st.activeOutputDevice).toDouble())
                .put("surroundEnabled", cfg.surroundVirtualizerEnabled)
                .put("levelerEnabled", cfg.volumeLevelerEnabled)
                .put("dialogueEnabled", cfg.dialogueEnhancerEnabled)
                .put("hiResClarity", cfg.hiResClarityEnhancerEnabled)
                .put("device", st.activeOutputDeviceName)
                .put("sessions", st.activeSessionCount)
                .toString()
        }

        @SuppressLint("SetJavaScriptEnabled")
        @JavascriptInterface
        fun previewVideo(id: String?) {
            if (!isTrustedBridgeCall()) return
            if (id == null || !id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
            runOnUiThread {
                if (isFinishing || !trustedPage(webView?.url)) return@runOnUiThread
                val watchUrl = "https://www.youtube.com/watch?v=$id"
                val spec = LiquidThemePalette.forContext(this@MainActivity)
                val secFill = if (spec.isLightSystemBars) Color.parseColor("#FCE7F3") else Color.parseColor("#20232B")
                val accentStroke = LiquidThemePalette.withAlpha(spec.accentColor, 115)
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(spec.surfaceStartColor)
                        setStroke(dp(1), accentStroke)
                    }
                }
                val titleRow = TextView(this@MainActivity).apply {
                    text = "Ad-Free Video Preview"
                    setTextColor(spec.titleColor)
                    textSize = 14.5f
                    setPadding(dp(4), 0, dp(4), dp(10))
                }
                var previewDialog: AlertDialog? = null
                val preview = WebView(this@MainActivity).apply {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    setBackgroundColor(Color.BLACK)
                    WebViewRenderGuard.configureSafeLayer(this)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.offscreenPreRaster = false
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        private val blankPoster: Bitmap by lazy {
                            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                        }
                        override fun getDefaultVideoPoster(): Bitmap = blankPoster
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(220)
                    )
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse? {
                            if (CorsRangeWebViewInterceptor.isBlockedAdUrl(req.url?.toString())) {
                                return CorsRangeWebViewInterceptor.emptyBlockedResponse()
                            }
                            return super.shouldInterceptRequest(v, req)
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            try {
                                (view.parent as? ViewGroup)?.removeView(view)
                                view.destroy()
                            } catch (_: Exception) {}
                            previewDialog?.dismiss()
                            return true
                        }
                    }
                }

                val dialog = AlertDialog.Builder(this@MainActivity)
                    .setView(card)
                    .create()
                previewDialog = dialog
                dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
                dialog.setOnDismissListener {
                    preview.stopLoading()
                    preview.destroy()
                }

                val actionRow = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(12), 0, 0)
                }
                fun pill(label: String, textColor: Int, fillColor: Int, strokeColor: Int, onClick: () -> Unit): Button =
                    Button(this@MainActivity).apply {
                        text = label
                        isAllCaps = false
                        textSize = 11.5f
                        setTextColor(textColor)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(12).toFloat()
                            setColor(fillColor)
                            setStroke(dp(1), strokeColor)
                        }
                        setPadding(dp(10), 0, dp(10), 0)
                        layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) }
                        setOnClickListener { onClick() }
                    }

                actionRow.addView(pill("▶ Audio", spec.playIconTintColor, spec.accentColor, spec.secondaryAccentColor) {
                    dialog.dismiss()
                    streamYouTubeAudioAsync(id, "YouTube Stream", "YouTube", "")
                    Toast.makeText(this@MainActivity, "Starting ad-free background audio…", Toast.LENGTH_SHORT).show()
                })
                actionRow.addView(pill("⬇ MP3", spec.titleColor, secFill, accentStroke) {
                    dialog.dismiss()
                    if (startNativeConversion(watchUrl, "yt-mp3", 320, 720, "")) {
                        Toast.makeText(this@MainActivity, "Downloading audio to ${DownloadFolderStore.getLabel(this@MainActivity)}", Toast.LENGTH_SHORT).show()
                    }
                })
                actionRow.addView(pill("Tab ↗", spec.titleColor, secFill, accentStroke) {
                    dialog.dismiss()
                    openCustomTabUrl(watchUrl)
                })
                actionRow.addView(Button(this@MainActivity).apply {
                    text = "✕"
                    contentDescription = "Close preview"
                    isAllCaps = false
                    textSize = 13f
                    setTextColor(spec.subtitleColor)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(secFill)
                        setStroke(dp(1), LiquidThemePalette.withAlpha(spec.subtitleColor, 64))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(42))
                    setOnClickListener { dialog.dismiss() }
                })

                card.addView(titleRow)
                card.addView(preview)
                card.addView(actionRow)
                dialog.show()

                val html = "<meta name='viewport' content='width=device-width,initial-scale=1'>" +
                    "<style>*{margin:0;padding:0;border:0;background:#000}html,body,iframe{width:100%;height:100%;display:block}</style>" +
                    "<iframe referrerpolicy='strict-origin-when-cross-origin' allow='autoplay; encrypted-media; fullscreen' " +
                    "allowfullscreen src='https://www.youtube-nocookie.com/embed/$id?autoplay=1&rel=0'></iframe>"
                preview.loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null)
            }
        }

        @JavascriptInterface
        fun getLastConversionStartError(): String =
            if (isTrustedBridgeCall()) lastConversionStartError else ""

        @JavascriptInterface
        fun startNativeConversion(input: String?, mode: String?, bitrate: Int, quality: Int, outName: String?): Boolean =
            isTrustedBridgeCall() && startNativeConversionAdvanced(input, mode, bitrate, quality, outName, "", false, 0, "", 0.0, 0.0)

        @JavascriptInterface
        fun startNativeConversionWithProxy(
            input: String?,
            mode: String?,
            bitrate: Int,
            quality: Int,
            outName: String?,
            proxyUrl: String?
        ): Boolean = isTrustedBridgeCall() && startNativeConversionAdvanced(input, mode, bitrate, quality, outName, proxyUrl, false, 0, "", 0.0, 0.0)

        @JavascriptInterface
        fun startNativeConversionAdvanced(
            input: String?,
            mode: String?,
            bitrate: Int,
            quality: Int,
            outName: String?,
            proxyUrl: String?,
            normalizeLoudness: Boolean,
            sampleRateHz: Int,
            artist: String?,
            trimStartSec: Double,
            trimEndSec: Double
        ): Boolean {
            if (!isTrustedBridgeCall()) return false
            lastConversionStartError = ""
            val trimmedInput = input?.trim().orEmpty()
            if (trimmedInput.isEmpty()) {
                lastConversionStartError = "Enter a YouTube link or choose a local media file first."
                return false
            }
            if (!hasLegacyWritePermission()) {
                lastConversionStartError = "Storage permission is required on Android 7–9. Allow permission and retry."
                runOnUiThread { requestLegacyWritePermissionForExport() }
                return false
            }
            if (ConversionService.isConversionRunning()) {
                lastConversionStartError = "Another conversion is currently running. Wait for it to finish or tap Cancel."
                return false
            }
            if (outName != null && outName.length > 200) {
                lastConversionStartError = "Output filename is too long (max 200 characters)."
                return false
            }
            val svc = Intent(this@MainActivity, ConversionService::class.java)
                .setAction(ConversionService.ACTION_START)
            var resolvedMode = mode?.trim()?.lowercase(Locale.ROOT) ?: "yt-mp3"
            val localModes = setOf("audio-mp3", "audio-m4a", "audio-opus", "audio-wav", "audio-flac", "video-mp4")
            val remoteModes = setOf("yt-mp3", "yt-m4a", "yt-opus", "yt-wav", "yt-flac", "yt-mp4")
            if (resolvedMode in localModes) {
                val parsedLocalUri = try { Uri.parse(trimmedInput) } catch (_: Exception) { null }
                val mimeType = if (parsedLocalUri != null && contentUri(trimmedInput)) {
                    try { contentResolver.getType(parsedLocalUri)?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
                } else ""
                val validLocal = trimmedInput == selectedConversionUri ||
                    (parsedLocalUri != null && contentUri(trimmedInput) && (
                        ArmacoPlaybackService.isLocalAudioUri(parsedLocalUri) ||
                            mimeType.startsWith("audio/") ||
                            mimeType.startsWith("video/") ||
                            mimeType == "application/ogg"
                        ))
                if (!validLocal) {
                    lastConversionStartError = "Please pick a local audio or video file using the Choose Local Media button."
                    return false
                }
                svc.putExtra("source", trimmedInput)
                svc.data = Uri.parse(trimmedInput)
                svc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                resolvedMode = resolvedMode.substringAfter("-")
            } else {
                val link = MediaLink.canonicalOrDirectMedia(trimmedInput)
                if (link == null) {
                    lastConversionStartError = "Unsupported URL. Paste a valid YouTube link or direct HTTPS media URL."
                    return false
                }
                if (resolvedMode !in remoteModes) {
                    lastConversionStartError = "Choose MP3, M4A, OPUS, WAV, FLAC, or MP4 conversion mode."
                    return false
                }
                svc.putExtra("input", link)
            }
            svc.putExtra("mode", resolvedMode)
            svc.putExtra("bitrate", bitrate)
            svc.putExtra("quality", quality)
            svc.putExtra("outName", outName.orEmpty())
            svc.putExtra("proxyUrl", proxyUrl.orEmpty())
            svc.putExtra("normalizeLoudness", normalizeLoudness)
            svc.putExtra("sampleRateHz", sampleRateHz)
            svc.putExtra("artist", artist.orEmpty().trim().take(120))
            if (trimStartSec.isFinite() && trimStartSec > 0.05) {
                svc.putExtra("trimStartSec", trimStartSec)
            }
            if (trimEndSec.isFinite() && trimEndSec > 0.25) {
                svc.putExtra("trimEndSec", trimEndSec)
            }
            return try {
                ContextCompat.startForegroundService(this@MainActivity, svc)
                true
            } catch (e: Exception) {
                try {
                    startService(svc)
                    true
                } catch (fallbackErr: Exception) {
                    lastConversionStartError = "Android blocked background converter launch (${fallbackErr.javaClass.simpleName}). Retry while app is active."
                    false
                }
            }
        }

        @JavascriptInterface
        fun setYouTubePoToken(gvsPoToken: String?, playerPoToken: String?, visitorData: String?) {
            if (!isTrustedBridgeCall()) return
            PoTokenManager.save(
                context = this@MainActivity,
                poToken = gvsPoToken,
                visitorData = visitorData,
                source = "manual_override",
                isManual = true,
                playerPoToken = playerPoToken
            )
        }

        @JavascriptInterface
        fun getYouTubePoTokenConfig(): String {
            if (!isTrustedBridgeCall()) return "{}"
            val cached = PoTokenManager.getCached(this@MainActivity)
            return JSONObject()
                .put("gvs_po_token", cached.poToken.orEmpty())
                .put("player_po_token", cached.playerPoToken.orEmpty())
                .put("visitor_data", cached.visitorData.orEmpty())
                .toString()
        }

        @JavascriptInterface
        fun startNativeConversionFull(
            input: String?,
            mode: String?,
            bitrate: Int,
            quality: Int,
            outName: String?,
            proxyUrl: String?,
            gvsPoToken: String?,
            playerPoToken: String?,
            visitorData: String?,
            eqLow: Float,
            eqMid: Float,
            eqHigh: Float,
            normalizeLoudness: Boolean,
            sampleRateHz: Int,
            artist: String?,
            trimStartSec: Double,
            trimEndSec: Double
        ): Boolean {
            if (!isTrustedBridgeCall()) return false
            lastConversionStartError = ""
            val trimmedInput = input?.trim().orEmpty()
            if (trimmedInput.isEmpty()) {
                lastConversionStartError = "Enter a YouTube link or choose a local media file first."
                return false
            }
            if (!hasLegacyWritePermission()) {
                lastConversionStartError = "Storage permission is required on Android 7–9. Allow permission and retry."
                runOnUiThread { requestLegacyWritePermissionForExport() }
                return false
            }
            if (ConversionService.isConversionRunning()) {
                lastConversionStartError = "Another conversion is currently running. Wait for it to finish or tap Cancel."
                return false
            }
            if (outName != null && outName.length > 200) {
                lastConversionStartError = "Output filename is too long (max 200 characters)."
                return false
            }
            val svc = Intent(this@MainActivity, ConversionService::class.java)
                .setAction(ConversionService.ACTION_START)
            var resolvedMode = mode?.trim()?.lowercase(Locale.ROOT) ?: "yt-mp3"
            val localModes = setOf("audio-mp3", "audio-m4a", "audio-opus", "audio-wav", "audio-flac", "video-mp4")
            val remoteModes = setOf("yt-mp3", "yt-m4a", "yt-opus", "yt-wav", "yt-flac", "yt-mp4")
            if (resolvedMode in localModes) {
                val parsedLocalUri = try { Uri.parse(trimmedInput) } catch (_: Exception) { null }
                val mimeType = if (parsedLocalUri != null && contentUri(trimmedInput)) {
                    try { contentResolver.getType(parsedLocalUri)?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
                } else ""
                val validLocal = trimmedInput == selectedConversionUri ||
                    (parsedLocalUri != null && contentUri(trimmedInput) && (
                        ArmacoPlaybackService.isLocalAudioUri(parsedLocalUri) ||
                            mimeType.startsWith("audio/") ||
                            mimeType.startsWith("video/") ||
                            mimeType == "application/ogg"
                        ))
                if (!validLocal) {
                    lastConversionStartError = "Please pick a local audio or video file using the Choose Local Media button."
                    return false
                }
                svc.putExtra("source", trimmedInput)
                svc.data = Uri.parse(trimmedInput)
                svc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                resolvedMode = resolvedMode.substringAfter("-")
            } else {
                val link = MediaLink.canonicalOrQuery(trimmedInput)
                if (link == null) {
                    lastConversionStartError = "Unsupported input. Paste a YouTube, Spotify, Apple Music, SoundCloud, Instagram, TikTok, direct HTTPS link, or song name."
                    return false
                }
                if (resolvedMode !in remoteModes) {
                    lastConversionStartError = "Choose MP3, M4A, OPUS, WAV, FLAC, or MP4 conversion mode."
                    return false
                }
                svc.putExtra("input", link)
            }
            svc.putExtra("mode", resolvedMode)
            svc.putExtra("bitrate", bitrate)
            svc.putExtra("quality", quality)
            svc.putExtra("outName", outName.orEmpty().take(200))
            svc.putExtra("proxyUrl", proxyUrl.orEmpty())
            svc.putExtra("poToken", gvsPoToken.orEmpty().trim())
            svc.putExtra("playerPoToken", playerPoToken.orEmpty().trim())
            svc.putExtra("visitorData", visitorData.orEmpty().trim())
            svc.putExtra("eqLow", eqLow)
            svc.putExtra("eqMid", eqMid)
            svc.putExtra("eqHigh", eqHigh)
            svc.putExtra("normalizeLoudness", normalizeLoudness)
            svc.putExtra("sampleRateHz", sampleRateHz)
            svc.putExtra("artist", artist.orEmpty().trim().take(120))
            if (trimStartSec.isFinite() && trimStartSec > 0.05) {
                svc.putExtra("trimStartSec", trimStartSec)
            }
            if (trimEndSec.isFinite() && trimEndSec > 0.25) {
                svc.putExtra("trimEndSec", trimEndSec)
            }
            return try {
                ContextCompat.startForegroundService(this@MainActivity, svc)
                true
            } catch (_: Exception) {
                try {
                    startService(svc)
                    true
                } catch (fallbackErr: Exception) {
                    lastConversionStartError = "Android blocked converter launch (${fallbackErr.javaClass.simpleName})."
                    false
                }
            }
        }

        @JavascriptInterface
        fun startNativeConversionWithPoToken(
            input: String?,
            mode: String?,
            bitrate: Int,
            quality: Int,
            outName: String?,
            gvsPoToken: String?,
            playerPoToken: String?,
            visitorData: String?,
            eqLow: Float,
            eqMid: Float,
            eqHigh: Float
        ): Boolean = isTrustedBridgeCall() && startNativeConversionFull(
            input, mode, bitrate, quality, outName, "",
            gvsPoToken, playerPoToken, visitorData,
            eqLow, eqMid, eqHigh,
            false, 0, "", 0.0, 0.0
        )

        @JavascriptInterface
        fun updateYtDlpEngineAsync() {
            if (!isTrustedBridgeCall()) return
            bgExecutor.submit {
                try {
                    val upd = SealYtDlpEngine.updateYtDlp(applicationContext, preferNightly = true)
                    val statusJson = SealYtDlpEngine.statusJson(applicationContext)
                    val msg = upd.message
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onSealEngineStatus){window.onSealEngineStatus($statusJson);}" +
                                "if(window.onNativeConversionUpdate){window.onNativeConversionUpdate(${JSONObject.quote(msg)},'info',100,'','');}",
                            null
                        )
                    }
                } catch (e: Exception) {
                    val errMsg = "yt-dlp update error: ${e.message ?: e.javaClass.simpleName}"
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onNativeConversionUpdate){window.onNativeConversionUpdate(${JSONObject.quote(errMsg)},'error',0,'','');}",
                            null
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun probeLocalMediaAsync(uriStr: String?) {
            if (!isTrustedBridgeCall()) return
            val trimmed = uriStr?.trim().orEmpty()
            if (trimmed.isEmpty() || !contentUri(trimmed)) return
            bgExecutor.submit {
                val probed = SealYtDlpEngine.probeLocalMediaMetadata(applicationContext, Uri.parse(trimmed))
                val jsonStr = probed.toString()
                webView?.post {
                    webView?.evaluateJavascript("window.onNativeMediaProbed?.(${JSONObject.quote(jsonStr)})", null)
                }
            }
        }

        @JavascriptInterface
        fun cancelNativeConversion() {
            if (!isTrustedBridgeCall()) return
            try {
                startService(Intent(this@MainActivity, ConversionService::class.java).setAction(ConversionService.ACTION_CANCEL))
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun getNativeConversionState(): String {
            if (!isTrustedBridgeCall()) return "{}"
            val prefs = getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE)
            val state = prefs.getString("state", "").orEmpty()
            val interrupted = state == "running" && !ConversionService.isConversionRunning()
            return JSONObject()
                .put("state", if (interrupted) "error" else state)
                .put(
                    "message",
                    if (interrupted) "The previous job stopped. Retry the conversion."
                    else prefs.getString("message", "").orEmpty()
                )
                .put("progress", prefs.getInt("progress", 0))
                .put("uri", prefs.getString("uri", "").orEmpty())
                .put("name", prefs.getString("name", "").orEmpty())
                .toString()
        }

        @JavascriptInterface
        fun getNativeConversionHistory(): String =
            if (isTrustedBridgeCall()) {
                getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).getString("conversion_history", "[]") ?: "[]"
            } else {
                "[]"
            }

        @JavascriptInterface
        fun pickNativeMedia(mediaKind: String?) {
            if (!isTrustedBridgeCall()) return
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                if ("video".equals(mediaKind, ignoreCase = true)) {
                    type = "video/*"
                } else {
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
                }
            }
            runOnUiThread {
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, REQUEST_PICK_CONVERSION_MEDIA)
                } catch (_: ActivityNotFoundException) {
                    webView?.evaluateJavascript("window.onNativeMediaPicked?.('','','')", null)
                }
            }
        }

        @JavascriptInterface
        fun readDeviceSongBase64(uriStr: String?): String {
            if (!isTrustedBridgeCall()) return ""
            if (!isSafeLocalAudioUri(uriStr)) return ""
            return try {
                openLocalAudioStream(Uri.parse(uriStr))?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BASE64_FALLBACK_BYTES) return ""
                    }
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun getLastCrashReport(): String {
            if (!isTrustedBridgeCall()) return ""
            return readLastCrashReportText()
        }

        @JavascriptInterface
        fun clearLastCrashReport(): Boolean {
            if (!isTrustedBridgeCall()) return false
            return clearLastCrashReportData()
        }

        @JavascriptInterface
        fun listDeviceSongsJson(): String =
            if (isTrustedBridgeCall()) queryAllDeviceAudioSongsJson() else "[]"

        @JavascriptInterface
        fun scanAllDeviceSongsAsync(callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId?.trim().orEmpty()
            if (cb.isEmpty()) return
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    triggerQuickMediaRescan()
                } catch (_: Exception) {}
                val json = queryAllDeviceAudioSongsJson()
                val b64 = Base64.encodeToString(json.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onNativeDeviceScanDone){window.__onNativeDeviceScanDone(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        @JavascriptInterface
        fun playDeviceSong(uriStr: String?, title: String?, artist: String?, queueJson: String?, speed: Float): Int {
            if (!isTrustedBridgeCall()) return 0
            val validatedSpeed = normalizePlaybackSpeed(speed) ?: return 0
            if (!isSafeLocalAudioUri(uriStr) ||
                (title != null && title.length > 1024) ||
                (artist != null && artist.length > 1024) ||
                (queueJson != null && queueJson.length > 512000)
            ) return 0
            val uri = Uri.parse(uriStr)
            if (!ArmacoPlaybackService.isLocalAudioUri(uri)) return 0
            roundDiscYouTube?.close()
            return try {
                ArmacoPlaybackService.openTrack(this@MainActivity, uri, title, artist, queueJson, validatedSpeed)
            } catch (_: RuntimeException) {
                0
            }
        }

        @JavascriptInterface
        fun toggleDeviceSongPlayback(): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_TOGGLE_PLAY))

        @JavascriptInterface
        fun pauseDeviceSongPlayback() {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_PAUSE))
        }

        @JavascriptInterface
        fun setWebAudioPlaybackActive(active: Boolean, title: String?, artist: String?) {
            if (!isTrustedBridgeCall()) return
            webAudioActive = active
            val safeTitle = title?.take(180)
            val safeArtist = artist?.take(120)
            runOnUiThread {
                try {
                    BackgroundPlayCardController.updateWebAudioState(
                        active = active,
                        title = safeTitle,
                        artist = safeArtist
                    )
                    updateWebViewRendererPriority(
                        keepAliveInBackground = active && BackgroundPlayCardController.isBackgroundPlayEnabled(this@MainActivity)
                    )
                    ArmacoPlaybackService.setWebAudioKeepAlive(
                        this@MainActivity,
                        active,
                        safeTitle,
                        safeArtist
                    )
                } catch (t: Throwable) {
                    Log.e("MainActivity", "setWebAudioPlaybackActive failed", t)
                }
            }
        }

        @JavascriptInterface
        fun skipDeviceSong(direction: Int) {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(
                Intent(if (direction < 0) ArmacoPlaybackService.ACTION_PREV else ArmacoPlaybackService.ACTION_NEXT)
            )
        }

        @JavascriptInterface
        fun seekDeviceSong(positionMs: Int) {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_SEEK).putExtra("position_ms", positionMs))
        }

        @JavascriptInterface
        fun setDeviceSongPlaybackRate(speed: Float) {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_RATE).putExtra("speed", speed))
        }

        @JavascriptInterface
        fun setListeningProfile(profile: String?, requestId: Int): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_PROFILE)
                    .putExtra("profile", profile)
                    .putExtra("request_id", requestId)
            )

        @JavascriptInterface
        fun isLowRamAudioDevice(): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (rendererRecoveredLowMem) return true
            val manager = getSystemService(ActivityManager::class.java) ?: return false
            if (manager.isLowRamDevice) return true
            return try {
                val mi = ActivityManager.MemoryInfo()
                manager.getMemoryInfo(mi)
                mi.lowMemory || mi.availMem < 320L * 1024L * 1024L
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun isSoftwareRenderMode(): Boolean =
            isTrustedBridgeCall() && (rendererRecoveredLowMem || WebViewRenderGuard.shouldUseLightweightCompositing(this@MainActivity))

        @JavascriptInterface
        fun openPlaybackFilePicker() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, REQUEST_PLAYBACK_FILE)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "No audio file picker is available.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareNativeFile(uriStr: String?, mime: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            return try {
                if (!contentUri(uriStr)) return false
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = mime ?: "audio/mpeg"
                    putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Share Converted Media"))
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun beginExport(name: String?, mime: String?, bytes: Long): String {
            if (!isTrustedBridgeCall()) return ""
            if (!hasLegacyWritePermission()) {
                runOnUiThread { requestLegacyWritePermissionForExport() }
                return ""
            }
            return sink.begin(name, mime, bytes)
        }

        @JavascriptInterface
        fun appendExport(id: String?, data: String?): Boolean =
            isTrustedBridgeCall() && sink.append(id, data)

        @JavascriptInterface
        fun finishExport(id: String?, commit: Boolean): Boolean =
            isTrustedBridgeCall() && sink.finish(id, commit)

        @JavascriptInterface
        fun setAsDeviceRingtoneBase64(b64: String?, title: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (b64 == null || b64.length > 16777216 || title == null || title.length > 160) return false
            if (!Settings.System.canWrite(this@MainActivity)) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Allow 'Modify system settings' to set ringtones.",
                        Toast.LENGTH_LONG
                    ).show()
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                                .setData(Uri.parse("package:$packageName"))
                        )
                    } catch (_: Exception) {}
                }
                return false
            }
            return try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val safeTitle = title.replace(Regex("[^A-Za-z0-9_ .-]+"), "_").trim().ifEmpty { "TigerBeats_Ringtone" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$safeTitle.mp3")
                    put(MediaStore.MediaColumns.TITLE, safeTitle)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
                    put(MediaStore.Audio.Media.IS_RINGTONE, true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_RINGTONES)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }
                val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }
                RingtoneManager.setActualDefaultRingtoneUri(this@MainActivity, RingtoneManager.TYPE_RINGTONE, uri)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun searchYouTubeNativeJson(query: String?): String =
            if (isTrustedBridgeCall()) YouTubeGatewayClient.searchYouTubeJson(query.orEmpty()) else "{}"

        @JavascriptInterface
        fun resolveYouTubeAudioStreamJson(videoId: String?): String =
            if (isTrustedBridgeCall()) YouTubeGatewayClient.resolveYouTubeAudioStreamJson(videoId.orEmpty()) else "{}"

        @JavascriptInterface
        fun searchYouTubeAsync(query: String?, callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            bgExecutor.submit {
                val json = YouTubeGatewayClient.searchYouTubeJson(query.orEmpty())
                val b64 = Base64.encodeToString(json.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onNativeYtSearchDone){window.__onNativeYtSearchDone(" +
                    "${JSONObject.quote(callbackId.orEmpty())},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Pipeline B: Resolves fast verified ad-free audio stream + Seal yt-dlp PO Token fallback + artwork and starts ArmacoPlaybackService. */
        @JavascriptInterface
        fun streamYouTubeAudioAsync(videoId: String?, title: String?, author: String?, callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            bgExecutor.submit {
                val cleanId = MediaLink.extractVideoId(videoId)
                val result = JSONObject()
                if (cleanId == null) {
                    result.put("ok", false).put("error", "Invalid YouTube video ID.")
                } else {
                    val pair = YouTubeGatewayClient.resolveAudioStreamPair(
                        videoId = cleanId,
                        fallbackTitle = title,
                        fallbackAuthor = author
                    )
                    val resolved = pair.firstOrNull()
                    val backup = pair.getOrNull(1)
                    if (resolved == null) {
                        result.put("ok", false)
                            .put("canOpenShieldBrowser", true)
                            .put("videoId", cleanId)
                            .put(
                                "error",
                                "YouTube blocked direct stream on this IP — launching Inbuilt MGarmac-o Ad Shield player."
                            )
                    } else {
                        roundDiscYouTube?.close()
                        val finalTitle = title?.takeIf { it.isNotBlank() && !it.startsWith("YouTube Video (") } ?: resolved.title
                        val finalAuthor = author?.takeIf { it.isNotBlank() && it != "Direct YouTube Link" } ?: resolved.author
                        val requestId = ArmacoPlaybackService.openTrack(
                            context = this@MainActivity,
                            uri = Uri.parse(resolved.streamUrl),
                            title = finalTitle,
                            artist = finalAuthor,
                            queue = null,
                            speed = Float.NaN,
                            userAgent = resolved.userAgent,
                            artworkUrl = "https://i.ytimg.com/vi/$cleanId/hqdefault.jpg",
                            fallbackUrl = backup?.streamUrl,
                            fallbackUserAgent = backup?.userAgent,
                            videoId = cleanId
                        )
                        result.put("ok", requestId > 0)
                            .put("requestId", requestId)
                            .put("title", finalTitle)
                            .put("author", finalAuthor)
                            .put("gateway", resolved.gatewayName)
                    }
                }
                if (!callbackId.isNullOrBlank()) {
                    val b64 = Base64.encodeToString(result.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                    val js = "if(window.__onNativeYtStreamDone){window.__onNativeYtStreamDone(" +
                        "${JSONObject.quote(callbackId)},${JSONObject.quote(b64)});}"
                    webView?.post { webView?.evaluateJavascript(js, null) }
                } else if (result.optBoolean("ok", false)) {
                    val rTitle = result.optString("title")
                    val rAuthor = result.optString("author")
                    val rGateway = result.optString("gateway", "Ad-Free")
                    val js = "if(typeof window.__tbRevealPlayingScreenDeckBox==='function'){" +
                        "window.__tbRevealPlayingScreenDeckBox(${JSONObject.quote(rTitle)},${JSONObject.quote("$rAuthor · $rGateway")},${JSONObject.quote(cleanId.orEmpty())});}" +
                        "else if(typeof switchV7Screen==='function'){switchV7Screen('player');if(typeof window.__tbSetPlayerStage==='function')window.__tbSetPlayerStage('deck');}"
                    webView?.post { webView?.evaluateJavascript(js, null) }
                }
            }
        }

        @JavascriptInterface
        fun hasDeviceAudioPermission(): Boolean =
            isTrustedBridgeCall() && hasAudioReadPermission()

        @JavascriptInterface
        fun requestDeviceAudioPermission() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread { requestStoragePermissionsForScan() }
        }

        @JavascriptInterface
        fun getDownloadFolderLabel(): String =
            if (isTrustedBridgeCall()) DownloadFolderStore.getLabel(this@MainActivity) else ""

        @JavascriptInterface
        fun chooseDownloadFolder() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                val pickTree = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    )
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(pickTree, REQUEST_CHOOSE_FOLDER)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, "Folder picker is unavailable on this device.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun resetDownloadFolder(): Boolean {
            if (!isTrustedBridgeCall()) return false
            val ok = DownloadFolderStore.reset(this@MainActivity)
            val label = DownloadFolderStore.DEFAULT_LABEL
            webView?.post {
                webView?.evaluateJavascript(
                    "if(window.onDownloadFolderSelected){window.onDownloadFolderSelected(${JSONObject.quote(label)});}",
                    null
                )
            }
            return ok
        }

        @JavascriptInterface
        fun getCacheBytes(): Long {
            if (!isTrustedBridgeCall()) return 0L
            val now = SystemClock.elapsedRealtime()
            if (!cacheScanInFlight && (lastCacheScanMs == 0L || now - lastCacheScanMs > 10_000L)) {
                cacheScanInFlight = true
                bgExecutor.submit {
                    try {
                        cachedCacheBytes = dirSizeBytes(cacheDir)
                        lastCacheScanMs = SystemClock.elapsedRealtime()
                    } catch (_: Throwable) {
                    } finally {
                        cacheScanInFlight = false
                    }
                }
            }
            return cachedCacheBytes
        }

        @JavascriptInterface
        fun clearAppCache(): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (ConversionService.isConversionRunning()) return false
            cachedCacheBytes = 0L
            lastCacheScanMs = SystemClock.elapsedRealtime()
            bgExecutor.submit {
                try { clearDirSafely(cacheDir) } catch (_: Throwable) {}
            }
            return true
        }

        @JavascriptInterface
        fun createV7LibraryBackup(json: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (json.isNullOrBlank() || json.length > 2_000_000) return false
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            val name = "TigerBeats_Library_Backup_${System.currentTimeMillis()}.json"
            val token = sink.begin(name, "application/json", bytes.size.toLong())
            if (token.isEmpty()) return false
            val chunkSize = 65536
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + chunkSize, bytes.size)
                val b64 = Base64.encodeToString(bytes.copyOfRange(offset, end), Base64.NO_WRAP)
                if (!sink.append(token, b64)) return false
                offset = end
            }
            return sink.finish(token, true)
        }

        @JavascriptInterface
        fun pickV7LibraryBackup() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, REQUEST_RESTORE_BACKUP)
                } catch (_: ActivityNotFoundException) {}
            }
        }

        @JavascriptInterface
        fun hasSeenFirstRunTour(): Boolean =
            isTrustedBridgeCall() && getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).getBoolean("seen_tour", false)

        @JavascriptInterface
        fun markFirstRunTourSeen() {
            if (!isTrustedBridgeCall()) return
            getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).edit().putBoolean("seen_tour", true).apply()
        }

        @JavascriptInterface
        fun getFirebaseGoogleUser(): String =
            if (isTrustedBridgeCall()) buildMergedGoogleUserJson(FirebaseAuthManager.currentUser()) else "{}"

        @JavascriptInterface
        fun openGoogleSignInScreen() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                if (!FirebaseAuthManager.isFirebaseReady(applicationContext)) {
                    notifyGoogleError(
                        "Firebase is not configured in this build (google-services.json missing).",
                        PendingGoogleAction.SIGN_IN
                    )
                } else {
                    showOptionalGoogleLoginOverlay()
                }
            }
        }

        @JavascriptInterface
        fun signInWithGoogle() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                FirebaseAuthManager.onGoogleSignInClicked(
                    context = this@MainActivity,
                    scope = lifecycleScope,
                    onAuthSuccess = { _ ->
                        dismissOptionalGoogleLoginOverlay()
                        pushGoogleUserToWebView(showToast = true)
                    },
                    onAuthError = { message ->
                        notifyGoogleError(message, PendingGoogleAction.SIGN_IN)
                    },
                    onAuthCancelled = {
                        notifyGoogleError("Google Sign-In was cancelled.", PendingGoogleAction.SIGN_IN)
                    }
                )
            }
        }

        @JavascriptInterface
        fun signInWithGoogleBrowser() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                FirebaseAuthManager.onGoogleBrowserSignInClicked(
                    context = this@MainActivity,
                    scope = lifecycleScope,
                    onAuthSuccess = { _ ->
                        dismissOptionalGoogleLoginOverlay()
                        pushGoogleUserToWebView(showToast = true)
                    },
                    onAuthError = { message ->
                        notifyGoogleError(message, PendingGoogleAction.SIGN_IN)
                    },
                    onAuthCancelled = {
                        notifyGoogleError("Google Browser Sign-In was cancelled.", PendingGoogleAction.SIGN_IN)
                    }
                )
            }
        }

        @JavascriptInterface
        fun copyTextToClipboard(label: String?, text: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            val value = text?.trim().orEmpty()
            if (value.isEmpty()) return false
            return try {
                val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return false
                cm.setPrimaryClip(android.content.ClipData.newPlainText(label?.ifBlank { "TigerBeats" } ?: "TigerBeats", value))
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun signOutGoogle() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                FirebaseAuthManager.signOut(
                    context = this@MainActivity,
                    scope = lifecycleScope,
                    onBeforeSignOut = {
                        stopFirebaseBackupObserver()
                    },
                    onSignOutComplete = {
                        pushGoogleUserToWebView(showToast = true)
                    }
                )
            }
        }

        @JavascriptInterface
        fun syncToFirebaseCloud(payloadJson: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (payloadJson.isNullOrBlank()) return false
            lifecycleScope.launch {
                if (FirebaseAuthManager.currentUser() == null) {
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onFirebaseCloudSyncResult){window.onFirebaseCloudSyncResult(false,${JSONObject.quote("Sign in with Google first to sync to Firebase Cloud.")},0);}",
                            null
                        )
                    }
                    return@launch
                }
                var activeTheme = getSharedPreferences(THEME_PREFS, MODE_PRIVATE)
                    .getString("studio_theme", "obsidian-fury-armaco") ?: "obsidian-fury-armaco"
                var listeningProfile = currentListeningProfile()
                var favoriteCount = 0
                var playlistCount = 0
                try {
                    val obj = JSONObject(payloadJson)
                    val parsedTheme = obj.optString("theme", "").trim()
                    if (parsedTheme.isNotEmpty()) activeTheme = parsedTheme
                    val lib = obj.optJSONObject("library")
                    if (lib != null) {
                        favoriteCount = lib.optJSONArray("favorites")?.length() ?: 0
                        playlistCount = lib.optJSONArray("playlists")?.length() ?: 0
                    }
                    val profileObj = obj.optJSONObject("profile")?.optJSONObject("userProfile")
                    val parsedProf = profileObj?.optString("listeningProfile", "")?.trim().orEmpty()
                    if (parsedProf.isNotEmpty()) listeningProfile = parsedProf
                } catch (_: Exception) {}

                val repo = getCloudRepoOrNull()
                if (repo == null) {
                    evalJsSafely(
                        "if(window.onFirebaseCloudSyncResult){window.onFirebaseCloudSyncResult(false,${JSONObject.quote("Firebase Cloud is not configured in this build.")},0);}"
                    )
                    return@launch
                }
                val compactedPayload = FirebaseCloudRepository.compactBackupPayload(payloadJson)
                val result = repo.saveCloudBackup(
                    payloadJson = compactedPayload,
                    activeTheme = activeTheme,
                    listeningProfile = listeningProfile,
                    favoriteCount = favoriteCount,
                    playlistCount = playlistCount
                )
                result.onSuccess { saved ->
                    val ts = (saved.updatedAt ?: saved.createdAt)?.toDate()?.time
                        ?: System.currentTimeMillis()
                    hasFirebaseCloudBackup = true
                    lastFirebaseCloudSyncMs = ts
                    pushGoogleUserToWebView(showToast = false)
                    evalJsSafely(
                        "if(window.onFirebaseCloudSyncResult){window.onFirebaseCloudSyncResult(true,${JSONObject.quote("Synced to Firebase Cloud!")},$ts);}"
                    )
                }.onFailure { err ->
                    val msg = err.message ?: "Firebase Cloud sync failed."
                    evalJsSafely(
                        "if(window.onFirebaseCloudSyncResult){window.onFirebaseCloudSyncResult(false,${JSONObject.quote(msg)},0);}"
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun restoreFromFirebaseCloud(): Boolean {
            if (!isTrustedBridgeCall()) return false
            lifecycleScope.launch {
                if (FirebaseAuthManager.currentUser() == null) {
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onFirebaseCloudRestoreResult){window.onFirebaseCloudRestoreResult(false,'',${JSONObject.quote("Sign in with Google first to restore from Firebase Cloud.")},0);}",
                            null
                        )
                    }
                    return@launch
                }
                val repo = getCloudRepoOrNull()
                if (repo == null) {
                    evalJsSafely(
                        "if(window.onFirebaseCloudRestoreResult){window.onFirebaseCloudRestoreResult(false,'',${JSONObject.quote("Firebase Cloud is not configured in this build.")},0);}"
                    )
                    return@launch
                }
                val result = repo.loadCloudBackup()
                result.onSuccess { backup ->
                    if (backup == null || backup.payload.isBlank()) {
                        webView?.post {
                            webView?.evaluateJavascript(
                                "if(window.onFirebaseCloudRestoreResult){window.onFirebaseCloudRestoreResult(false,'',${JSONObject.quote("No Firebase Cloud backup found for this account yet.")},0);}",
                                null
                            )
                        }
                    } else {
                        val ts = (backup.updatedAt ?: backup.createdAt)?.toDate()?.time ?: 0L
                        hasFirebaseCloudBackup = true
                        lastFirebaseCloudSyncMs = ts
                        webView?.post {
                            webView?.evaluateJavascript(
                                "if(window.onFirebaseCloudRestoreResult){window.onFirebaseCloudRestoreResult(true,${JSONObject.quote(backup.payload)},${JSONObject.quote("Restored from Firebase Cloud!")},$ts);}",
                                null
                            )
                        }
                    }
                }.onFailure { err ->
                    val msg = err.message ?: "Firebase Cloud restore failed."
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onFirebaseCloudRestoreResult){window.onFirebaseCloudRestoreResult(false,'',${JSONObject.quote(msg)},0);}",
                            null
                        )
                    }
                }
            }
            return true
        }

        @JavascriptInterface
        fun savePresetToFirebase(
            presetId: String?,
            name: String?,
            profileId: String?,
            bass: Int,
            treble: Int,
            spatial: Int
        ): Boolean {
            if (!isTrustedBridgeCall()) return false
            val safeId = presetId?.trim().orEmpty().ifBlank { "preset_${System.currentTimeMillis()}" }
            lifecycleScope.launch {
                val repo = getCloudRepoOrNull()
                if (repo == null) {
                    evalJsSafely(
                        "if(window.onFirebasePresetResult){window.onFirebasePresetResult(false,${JSONObject.quote("Firebase Cloud is not configured in this build.")});}"
                    )
                    return@launch
                }
                val res = repo.savePreset(
                    presetId = safeId,
                    name = name ?: "Custom Preset",
                    profileId = profileId ?: "armaco_cinema",
                    bass = bass,
                    treble = treble,
                    spatial = spatial
                )
                val ok = res.isSuccess
                val msg = if (ok) "Preset saved to Firebase Cloud." else (res.exceptionOrNull()?.message ?: "Could not save preset.")
                webView?.post {
                    webView?.evaluateJavascript(
                        "if(window.onFirebasePresetResult){window.onFirebasePresetResult($ok,${JSONObject.quote(msg)});}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun listPresetsFromFirebase(): Boolean {
            if (!isTrustedBridgeCall()) return false
            lifecycleScope.launch {
                val repo = getCloudRepoOrNull()
                if (repo == null) {
                    evalJsSafely(
                        "if(window.onFirebasePresetsLoaded){window.onFirebasePresetsLoaded(false,[],${JSONObject.quote("Firebase Cloud is not configured in this build.")});}"
                    )
                    return@launch
                }
                val res = repo.listPresets()
                res.onSuccess { list ->
                    val json = FirebaseCloudRepository.presetsToJson(list)
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onFirebasePresetsLoaded){window.onFirebasePresetsLoaded(true,$json,'');}",
                            null
                        )
                    }
                }.onFailure { err ->
                    val msg = err.message ?: "Could not load Firebase presets."
                    webView?.post {
                        webView?.evaluateJavascript(
                            "if(window.onFirebasePresetsLoaded){window.onFirebasePresetsLoaded(false,[],${JSONObject.quote(msg)});}",
                            null
                        )
                    }
                }
            }
            return true
        }

        @JavascriptInterface
        fun deletePresetFromFirebase(presetId: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (presetId.isNullOrBlank()) return false
            lifecycleScope.launch {
                val repo = getCloudRepoOrNull()
                if (repo == null) {
                    evalJsSafely(
                        "if(window.onFirebasePresetResult){window.onFirebasePresetResult(false,${JSONObject.quote("Firebase Cloud is not configured in this build.")});}"
                    )
                    return@launch
                }
                val res = repo.deletePreset(presetId)
                val ok = res.isSuccess
                val msg = if (ok) "Preset deleted from Firebase Cloud." else (res.exceptionOrNull()?.message ?: "Could not delete preset.")
                webView?.post {
                    webView?.evaluateJavascript(
                        "if(window.onFirebasePresetResult){window.onFirebasePresetResult($ok,${JSONObject.quote(msg)});}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun backupToGoogleDrive(payloadJson: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (payloadJson.isNullOrBlank()) return false
            runOnUiThread {
                if (FirebaseAuthManager.currentUser() == null) {
                    notifyGoogleError("Sign in with Google first to back up to Google Drive.", PendingGoogleAction.DRIVE_BACKUP)
                    return@runOnUiThread
                }
                startUnifiedGoogleAction(PendingGoogleAction.DRIVE_BACKUP, payloadJson)
            }
            return true
        }

        @JavascriptInterface
        fun restoreFromGoogleDrive(): Boolean {
            if (!isTrustedBridgeCall()) return false
            runOnUiThread {
                if (FirebaseAuthManager.currentUser() == null) {
                    notifyGoogleError("Sign in with Google first to restore from Google Drive.", PendingGoogleAction.DRIVE_RESTORE)
                    return@runOnUiThread
                }
                startUnifiedGoogleAction(PendingGoogleAction.DRIVE_RESTORE, null)
            }
            return true
        }

        @JavascriptInterface
        fun requestMakeItHitAdvice(payloadJson: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            bgExecutor.submit {
                val advice = MasteringAdvisor.analyzeMetricsJson(payloadJson)
                val js = "if(window.onMakeItHitAdvice){window.onMakeItHitAdvice(${JSONObject.quote(advice)},true,'');}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
            return true
        }

        @SuppressLint("SwitchIntDef")
        @JavascriptInterface
        fun getConnectedHeadphoneType(): String {
            if (!isTrustedBridgeCall()) return "speaker"
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    for (dev in devices) {
                        when (dev.type) {
                            AudioDeviceInfo.TYPE_USB_HEADSET,
                            AudioDeviceInfo.TYPE_USB_DEVICE -> return "usb_dac"
                            else -> Unit
                        }
                    }
                    for (dev in devices) {
                        when (dev.type) {
                            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                            AudioDeviceInfo.TYPE_WIRED_HEADSET -> return "wired"
                            else -> Unit
                        }
                    }
                    for (dev in devices) {
                        when (dev.type) {
                            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> return "bluetooth"
                            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                            ) return "bluetooth"
                        }
                    }
                }
            } catch (_: Exception) {}
            return "speaker"
        }

        @SuppressLint("SwitchIntDef")
        @JavascriptInterface
        fun isBluetoothAudioOutput(): Boolean {
            if (!isTrustedBridgeCall()) return false
            return try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
                val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                var hasWiredOrUsb = false
                var hasBt = false
                for (dev in devices) {
                    when (dev.type) {
                        AudioDeviceInfo.TYPE_USB_HEADSET,
                        AudioDeviceInfo.TYPE_USB_DEVICE,
                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                        AudioDeviceInfo.TYPE_WIRED_HEADSET -> hasWiredOrUsb = true
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> hasBt = true
                        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                        ) hasBt = true
                    }
                }
                if (hasBt && !hasWiredOrUsb) return true
                @Suppress("DEPRECATION")
                am.isBluetoothA2dpOn
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun performHaptic(kind: String?) {
            if (!isTrustedBridgeCall()) return
            val k = kind?.trim()?.lowercase(Locale.ROOT).orEmpty()
            runOnUiThread {
                val target = rootContainer ?: return@runOnUiThread
                val constant = when (k) {
                    "confirm", "success" ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
                        else HapticFeedbackConstants.VIRTUAL_KEY
                    "reject", "error" ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
                        else HapticFeedbackConstants.LONG_PRESS
                    "tick", "slider", "toggle" -> HapticFeedbackConstants.CLOCK_TICK
                    "heavy", "long" -> HapticFeedbackConstants.LONG_PRESS
                    else -> HapticFeedbackConstants.KEYBOARD_TAP
                }
                try {
                    target.performHapticFeedback(constant)
                } catch (_: Throwable) {}
            }
        }

        @JavascriptInterface
        fun setNoiseCancelMode(mode: String?, humFilterHz: Int): Boolean {
            if (!isTrustedBridgeCall()) return false
            val normalizedMode = ArmacoFloatDspProcessor.NoiseCancelMode.fromId(mode).id
            val normalizedHum = when (humFilterHz) {
                50, 60 -> humFilterHz
                else -> 0
            }
            return sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_NOISE_CANCEL)
                    .putExtra("mode", normalizedMode)
                    .putExtra("hum_hz", normalizedHum)
            )
        }

        @JavascriptInterface
        fun getNoiseCancelState(): String {
            if (!isTrustedBridgeCall()) return "{}"
            val snap = ArmacoPlaybackService.playbackSnapshot()
            if (snap != null) {
                return JSONObject()
                    .put("noiseCancelMode", snap.optString("noiseCancelMode", "adaptive"))
                    .put("humFilterHz", snap.optInt("humFilterHz", 0))
                    .put("denoiseDb", snap.optDouble("denoiseDb", 0.0))
                    .put("audioRoute", snap.optString("audioRoute", getConnectedHeadphoneType()))
                    .put("audioRouteLabel", snap.optString("audioRouteLabel", "Studio Output"))
                    .put("nativeSpatialActive", snap.optBoolean("nativeSpatialActive", false))
                    .put("floatDspActive", snap.optBoolean("floatDspActive", true))
                    .put("dynamicsProcessing", snap.optBoolean("dynamicsProcessing", false))
                    .toString()
            }
            val prefs = getSharedPreferences("armaco_listening", MODE_PRIVATE)
            val route = getConnectedHeadphoneType()
            return JSONObject()
                .put("noiseCancelMode", prefs.getString("noise_cancel_mode", "adaptive") ?: "adaptive")
                .put("humFilterHz", prefs.getInt("hum_filter_hz", 0))
                .put("denoiseDb", 0.0)
                .put("audioRoute", route)
                .put("audioRouteLabel", when (route) {
                    "usb_dac" -> "USB-C Hi-Res DAC"
                    "wired" -> "Wired Hi-Fi DAC"
                    "bluetooth" -> "Bluetooth Wireless"
                    else -> "Device Speakers"
                })
                .put("nativeSpatialActive", false)
                .put("floatDspActive", true)
                .put("dynamicsProcessing", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                .toString()
        }

        @JavascriptInterface
        fun setHardwareArmacoProfile(enabled: Boolean) {
            if (!isTrustedBridgeCall()) return
            setListeningProfile(if (enabled) "armaco_reference" else "original", 0)
        }

        @JavascriptInterface
        fun setHardwareArmacoProfile(bass: Int, treble: Int, spatial: Int, enabled: Boolean) {
            if (!isTrustedBridgeCall()) return
            sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_ARMACO_TUNING)
                    .putExtra("bass", bass)
                    .putExtra("treble", treble)
                    .putExtra("spatial", spatial)
                    .putExtra("enabled", enabled)
            )
        }

        @JavascriptInterface
        fun stopDeviceSongPlayback(expectedUri: String?, expectedRequestId: Int): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_STOP_CLEAR)
                    .putExtra("expected_uri", expectedUri)
                    .putExtra("expected_request_id", expectedRequestId)
            )

        @JavascriptInterface
        fun requestPinHomeWidget() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                TigerBeatsStudioWidgetProvider.refreshAllWidgets(this@MainActivity)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val awm = getSystemService(AppWidgetManager::class.java)
                    val provider = ComponentName(this@MainActivity, TigerBeatsStudioWidgetProvider::class.java)
                    if (awm != null && awm.isRequestPinAppWidgetSupported) {
                        val pinnedIntent = Intent(this@MainActivity, TigerBeatsStudioWidgetProvider::class.java)
                            .setAction(TigerBeatsStudioWidgetProvider.ACTION_WIDGET_REFRESH)
                        val successCallback = PendingIntent.getBroadcast(
                            this@MainActivity, 210, pinnedIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        val requested = awm.requestPinAppWidget(provider, null, successCallback)
                        if (requested) {
                            Toast.makeText(
                                this@MainActivity,
                                "Confirm to pin the TigerBeats Liquid 3D widget to your home screen.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@runOnUiThread
                        }
                    }
                }
                Toast.makeText(
                    this@MainActivity,
                    "Long-press your home screen -> Widgets -> TigerBeats Studio to add the widget.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        @JavascriptInterface
        fun getPoTokenStatus(): String =
            if (isTrustedBridgeCall()) PoTokenManager.statusJson(this@MainActivity) else "{}"

        @JavascriptInterface
        fun mintPoTokenAsync(): Boolean {
            if (!isTrustedBridgeCall()) return false
            PoTokenManager.mintPoTokenAsync(this@MainActivity) {
                val status = PoTokenManager.statusJson(this@MainActivity)
                webView?.post {
                    webView?.evaluateJavascript(
                        "if(window.onPoTokenUpdated){window.onPoTokenUpdated($status);}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun setManualPoToken(poToken: String?, visitorData: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            PoTokenManager.save(this@MainActivity, poToken, visitorData, "manual_override", isManual = true)
            return PoTokenManager.getCached(this@MainActivity).hasPoToken
        }

        @JavascriptInterface
        fun setManualPoTokens(gvsPoToken: String?, playerPoToken: String?, visitorData: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            PoTokenManager.save(
                context = this@MainActivity,
                poToken = gvsPoToken,
                visitorData = visitorData,
                source = "manual_override",
                isManual = true,
                playerPoToken = playerPoToken
            )
            return PoTokenManager.getCached(this@MainActivity).hasPoToken
        }

        @JavascriptInterface
        fun clearPoToken(): Boolean {
            if (!isTrustedBridgeCall()) return false
            PoTokenManager.clear(this@MainActivity)
            return true
        }

        @JavascriptInterface
        fun getSealEngineStatus(): String =
            if (isTrustedBridgeCall()) SealYtDlpEngine.statusJson(this@MainActivity) else "{}"

        @JavascriptInterface
        fun warmUpSealEngineAsync(): Boolean {
            if (!isTrustedBridgeCall()) return false
            rootContainer?.removeCallbacks(deferredWarmupRunnable)
            rootContainer?.postDelayed(deferredWarmupRunnable, 2600L)
            return true
        }

        @JavascriptInterface
        fun updateAndTestSealEngineAsync(): Boolean {
            if (!isTrustedBridgeCall()) return false
            submitBgSafe {
                val status = SealYtDlpEngine.runEngineUpdateAndSelfTest(this@MainActivity)
                webView?.post {
                    webView?.evaluateJavascript(
                        "if(window.onSealEngineStatusUpdated){window.onSealEngineStatusUpdated($status);}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun updateYoutubeDLAsync(channel: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            val resolvedChannel = when (channel?.trim()?.lowercase()) {
                "nightly" -> YoutubeDL.UpdateChannel._NIGHTLY
                "master" -> YoutubeDL.UpdateChannel._MASTER
                else -> YoutubeDL.UpdateChannel._STABLE
            }
            submitBgSafe {
                val res = SealYtDlpEngine.updateYoutubeDL(this@MainActivity, resolvedChannel)
                val statusObj = runCatching {
                    JSONObject(SealYtDlpEngine.statusJson(this@MainActivity))
                }.getOrElse { JSONObject() }
                statusObj.put("updated", res.updated)
                statusObj.put("upToDate", res.upToDate)
                statusObj.put("updateMessage", res.message)
                if (res.version.isNotBlank()) {
                    statusObj.put("ytDlpVersion", res.version)
                }
                val payload = statusObj.toString()
                webView?.post {
                    webView?.evaluateJavascript(
                        "if(window.onSealEngineStatusUpdated){window.onSealEngineStatusUpdated($payload);}" +
                            "if(window.onYoutubeDLUpdated){window.onYoutubeDLUpdated($payload);}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun getReVancedSettingsJson(): String =
            if (isTrustedBridgeCall()) ReVancedEngine.getSettings(this@MainActivity).toJson().toString() else "{}"

        @JavascriptInterface
        fun setReVancedOption(key: String?, value: String?): Boolean {
            if (!isTrustedBridgeCall()) return false
            val k = key?.trim().orEmpty()
            val boolVal = value.equals("true", ignoreCase = true) || value == "1"
            val intVal = value?.toIntOrNull() ?: 0
            ReVancedEngine.updateSettings(this@MainActivity) { cur ->
                when (k) {
                    "sponsorBlockEnabled" -> cur.copy(sponsorBlockEnabled = boolVal)
                    "skipNonMusicAudio" -> cur.copy(skipNonMusicAudio = boolVal)
                    "returnDislikeEnabled" -> cur.copy(returnDislikeEnabled = boolVal)
                    "hideShortsEnabled" -> cur.copy(hideShortsEnabled = boolVal)
                    "gesturesEnabled" -> cur.copy(gesturesEnabled = boolVal)
                    "backgroundPlayEnabled" -> cur.copy(backgroundPlayEnabled = boolVal)
                    "skipSilenceEnabled" -> {
                        sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_SKIP_SILENCE).putExtra("enabled", boolVal))
                        cur.copy(skipSilenceEnabled = boolVal)
                    }
                    "preferYtDlpEngine" -> cur.copy(
                        preferYtDlpEngine = boolVal,
                        downloadEngineMode = if (boolVal) ReVancedEngine.ENGINE_SEAL_PERMANENT else ReVancedEngine.ENGINE_AUTO_HYBRID
                    )
                    "downloadEngineMode" -> {
                        val mode = ReVancedEngine.normalizeEngineMode(value)
                        cur.copy(
                            downloadEngineMode = mode,
                            preferYtDlpEngine = (mode == ReVancedEngine.ENGINE_SEAL_PERMANENT)
                        )
                    }
                    "loudnessBoostDb" -> {
                        val db = intVal.coerceIn(0, 9)
                        sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_LOUDNESS_BOOST).putExtra("db", db))
                        cur.copy(loudnessBoostDb = db)
                    }
                    else -> cur
                }
            }
            return true
        }

        @JavascriptInterface
        fun setSleepTimerMinutes(minutes: Int): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_SLEEP_TIMER)
                    .putExtra("minutes", minutes.coerceIn(0, 180))
            )

        @JavascriptInterface
        fun setSkipSilence(enabled: Boolean): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_SKIP_SILENCE)
                    .putExtra("enabled", enabled)
            )

        @JavascriptInterface
        fun setLoudnessBoostDb(db: Int): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_LOUDNESS_BOOST)
                    .putExtra("db", db.coerceIn(0, 9))
            )

        @JavascriptInterface
        fun seekDeviceSongBy(deltaMs: Int): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_SEEK_BY)
                    .putExtra("delta_ms", deltaMs.coerceIn(-60_000, 60_000))
            )

        @JavascriptInterface
        fun setDeviceRepeatMode(mode: String?): Boolean =
            isTrustedBridgeCall() && sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_REPEAT_MODE)
                    .putExtra("mode", mode?.trim()?.lowercase().orEmpty())
            )

        @JavascriptInterface
        fun openYouTubeVideoInApp(videoId: String?) {
            if (!isTrustedBridgeCall()) return
            val cleanId = MediaLink.extractVideoId(videoId)
            runOnUiThread {
                val intent = Intent(this@MainActivity, YouTubeActivity::class.java)
                if (cleanId != null) {
                    intent.putExtra(YouTubeActivity.EXTRA_INITIAL_URL, "https://m.youtube.com/watch?v=$cleanId")
                }
                startActivity(intent)
            }
        }

        @JavascriptInterface
        fun getUBlockLiteStatusJson(): String =
            if (isTrustedBridgeCall()) UBlockLiteEngine.statusJson(this@MainActivity, "youtube.com") else "{}"

        @JavascriptInterface
        fun setUBlockLiteOption(key: String?, value: String?): String {
            if (!isTrustedBridgeCall()) return "{}"
            val k = key?.trim().orEmpty()
            val boolVal = value.equals("true", ignoreCase = true) || value == "1"
            UBlockLiteEngine.updateConfig(this@MainActivity) { cur ->
                when (k) {
                    "enabled" -> cur.copy(enabled = boolVal)
                    "mode" -> cur.copy(mode = UBlockLiteEngine.FilterMode.fromId(value), enabled = true)
                    "ublockYouTube" -> cur.copy(ublockYouTube = boolVal)
                    "easyList" -> cur.copy(easyList = boolVal)
                    "easyPrivacy" -> cur.copy(easyPrivacy = boolVal)
                    "annoyances" -> cur.copy(annoyances = boolVal)
                    else -> cur
                }
            }
            return UBlockLiteEngine.statusJson(this@MainActivity, "youtube.com")
        }

        /** Returns persisted Background Play & Floating Card status as JSON. */
        @JavascriptInterface
        fun getBackgroundPlayStatusJson(): String =
            if (isTrustedBridgeCall()) BackgroundPlayCardController.statusJson(this@MainActivity).toString() else "{}"

        @JavascriptInterface
        fun setBackgroundPlayEnabled(enabled: Boolean): String {
            if (!isTrustedBridgeCall()) return "{}"
            BackgroundPlayCardController.setBackgroundPlayEnabled(this@MainActivity, enabled)
            updateWebViewRendererPriority(
                keepAliveInBackground = enabled && (webAudioActive || (roundDiscYouTube?.isPlaying() == true))
            )
            return BackgroundPlayCardController.statusJson(this@MainActivity).toString()
        }

        @JavascriptInterface
        fun setAutoBgCardEnabled(enabled: Boolean): String {
            if (!isTrustedBridgeCall()) return "{}"
            BackgroundPlayCardController.setAutoCardOnLeave(this@MainActivity, enabled)
            return BackgroundPlayCardController.statusJson(this@MainActivity).toString()
        }

        @JavascriptInterface
        fun requestOverlayPermissionForBgCard() {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                BackgroundPlayCardController.requestOverlayPermission(this@MainActivity)
            }
        }

        @JavascriptInterface
        fun showBackgroundPlayCardNow(): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (!BackgroundPlayCardController.hasOverlayPermission(this@MainActivity)) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Allow 'Display over other apps' to float the playback card",
                        Toast.LENGTH_LONG
                    ).show()
                    BackgroundPlayCardController.requestOverlayPermission(this@MainActivity)
                }
                return false
            }
            BackgroundPlayCardController.setBackgroundPlayEnabled(this@MainActivity, true)
            val ytActive = roundDiscYouTube?.isPlaying() == true
            if (ytActive) {
                BackgroundPlayCardController.updateYtDiscState(
                    active = true,
                    playing = true,
                    title = roundDiscYouTube?.currentTitle(),
                    author = roundDiscYouTube?.currentAuthor(),
                    posSec = roundDiscYouTube?.currentTimeSec() ?: 0.0,
                    durSec = roundDiscYouTube?.durationSec() ?: 0.0
                )
            }
            val shown = BackgroundPlayCardController.showCard(this@MainActivity, forceExpand = true)
            if (shown) {
                runOnUiThread { moveTaskToBack(true) }
            }
            return shown
        }

        @JavascriptInterface
        fun hideBackgroundPlayCard() {
            if (!isTrustedBridgeCall()) return
            BackgroundPlayCardController.hideCard(this@MainActivity, userDismissed = false)
        }

        /** Activates Background Play floating card (preferred) or falls back to PiP mini-player on user tap. */
        @JavascriptInterface
        fun triggerBackgroundMiniPlayer(): Boolean {
            if (!isTrustedBridgeCall()) return false
            if (BackgroundPlayCardController.hasOverlayPermission(this@MainActivity)) {
                return showBackgroundPlayCardNow()
            }
            runOnUiThread {
                val enteredPip = enterFloatingMiniPlayerPip()
                if (!enteredPip) {
                    webView?.evaluateJavascript(
                        "if(window.__setBackgroundMiniPlayerActive){window.__setBackgroundMiniPlayerActive(true);}",
                        null
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun getGeminiTrialStatusJson(): String =
            if (isTrustedBridgeCall()) GeminiMusicEngine.getTrialStatus(this@MainActivity).toJson().toString() else "{}"

        @JavascriptInterface
        fun resetGeminiMusicTrial(): String =
            if (isTrustedBridgeCall()) GeminiMusicEngine.resetTrialQuota(this@MainActivity).toJson().toString() else "{}"

        @JavascriptInterface
        fun generateGeminiMusicTrialAsync(prompt: String?, style: String?, callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = when (val res = GeminiMusicEngine.generateTrackTrial(this@MainActivity, prompt.orEmpty(), style.orEmpty())) {
                    is GeminiMusicEngine.GenerationResult.Success -> JSONObject()
                        .put("ok", true)
                        .put("model", res.modelUsed)
                        .put("composition", res.compositionJson)
                        .put("trial", res.trialStatus.toJson())
                    is GeminiMusicEngine.GenerationResult.Error -> JSONObject()
                        .put("ok", false)
                        .put("error", res.message)
                        .put("trial", res.trialStatus.toJson())
                }
                val b64 = Base64.encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onGeminiMusicDone){window.__onGeminiMusicDone(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        @JavascriptInterface
        fun requestGeminiSongUpgradeAsync(trackContextJson: String?, goal: String?, callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = when (
                    val res = GeminiMusicEngine.adviseSongUpgrade(
                        this@MainActivity,
                        trackContextJson.orEmpty(),
                        goal.orEmpty()
                    )
                ) {
                    is GeminiMusicEngine.UpgradeResult.Success -> JSONObject()
                        .put("ok", true)
                        .put("model", res.modelUsed)
                        .put("advice", res.adviceJson)
                        .put("trial", res.trialStatus.toJson())
                    is GeminiMusicEngine.UpgradeResult.Error -> JSONObject()
                        .put("ok", false)
                        .put("error", res.message)
                        .put("trial", res.trialStatus.toJson())
                }
                val b64 = Base64.encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onGeminiSongUpgradeDone){window.__onGeminiSongUpgradeDone(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /**
         * Harsh-condition multi-tier native lyrics extraction (offline cache, local ID3/MP4/.lrc tags,
         * parallel LRCLIB + YouTube TimedText + Lyrist + Lyrics.ovh + Genius HTML extractor).
         */
        @JavascriptInterface
        fun fetchHarshLyricsAsync(
            title: String?,
            artist: String?,
            durationSec: Int,
            videoId: String?,
            trackUri: String?,
            forceRefresh: Boolean,
            callbackId: String?
        ) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val result = LyricsHarshEngine.extractLyrics(
                    context = this@MainActivity,
                    rawTitle = title,
                    rawArtist = artist,
                    durationSec = durationSec,
                    videoId = videoId,
                    trackUri = trackUri,
                    forceRefresh = forceRefresh
                )
                val b64 = Base64.encodeToString(
                    result.toJson().toString().toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                )
                val js = "if(window.__onArmacoLyricsResult){window.__onArmacoLyricsResult(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Saves user-edited or imported lyrics into the persistent native offline cache. */
        @JavascriptInterface
        fun saveCustomLyricsToNativeCache(
            title: String?,
            artist: String?,
            lyricsText: String?,
            source: String?
        ): Boolean {
            if (!isTrustedBridgeCall()) return false
            val text = lyricsText?.trim().orEmpty()
            if (text.isBlank()) return false
            val res = LyricsHarshEngine.saveManualOrBrowserLyrics(
                context = this@MainActivity,
                rawTitle = title,
                rawArtist = artist,
                lyricsText = text,
                sourceLabel = source?.takeIf { it.isNotBlank() } ?: "Custom"
            )
            return res.hasLyrics()
        }

        /** Opens the Inbuilt Lyrics Browser modal with 1-tap lyrics extraction and Gemini AI transcription. */
        @JavascriptInterface
        fun openInbuiltLyricsBrowser(query: String?, rawTitle: String?, rawArtist: String?) {
            if (!isTrustedBridgeCall()) return
            openInbuiltLyricsBrowserWithUri(query, rawTitle, rawArtist, null)
        }

        @JavascriptInterface
        fun openInbuiltLyricsBrowserWithUri(query: String?, rawTitle: String?, rawArtist: String?, trackUri: String?) {
            if (!isTrustedBridgeCall()) return
            runOnUiThread {
                InbuiltLyricsBrowserSheet.show(
                    activity = this@MainActivity,
                    queryHint = query.orEmpty(),
                    rawTitle = rawTitle.orEmpty(),
                    rawArtist = rawArtist.orEmpty(),
                    trackUri = trackUri
                ) { captured ->
                    val b64 = Base64.encodeToString(
                        captured.toJson().toString().toByteArray(StandardCharsets.UTF_8),
                        Base64.NO_WRAP
                    )
                    val js = "if(window.__onArmacoBrowserLyricsCaptured){window.__onArmacoBrowserLyricsCaptured(" +
                        "${JSONObject.quote(b64)});}"
                    webView?.post { webView?.evaluateJavascript(js, null) }
                }
            }
        }

        /** Transcribes lyrics via Gemini AI (Firebase AI Logic) using multimodal local audio bytes when available. */
        @JavascriptInterface
        fun transcribeLyricsWithGeminiAsync(
            title: String?,
            artist: String?,
            trackUri: String?,
            copyrightHint: String?,
            callbackId: String?
        ) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = when (
                    val res = GeminiLyricsEngine.transcribeLyrics(
                        context = this@MainActivity,
                        rawTitle = title,
                        rawArtist = artist,
                        trackUri = trackUri,
                        copyrightHint = copyrightHint
                    )
                ) {
                    is GeminiLyricsEngine.TranscriptionResult.Success -> res.payload.toJson()
                    is GeminiLyricsEngine.TranscriptionResult.Error -> JSONObject()
                        .put("ok", false)
                        .put("error", res.message)
                }
                val b64 = Base64.encodeToString(
                    payload.toString().toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                )
                val js = "if(window.__onGeminiLyricsResult){window.__onGeminiLyricsResult(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Lists all available human and auto-generated YouTube subtitle tracks for a link or ID. */
        @JavascriptInterface
        fun listYouTubeSubtitlesAsync(urlOrId: String?, callbackId: String?) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val res = try {
                    LyricsHarshEngine.listYouTubeSubtitles(urlOrId)
                } catch (t: Throwable) {
                    JSONObject().put("ok", false).put("error", t.message ?: "Failed to fetch subtitle list.")
                }
                val b64 = Base64.encodeToString(
                    res.toString().toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                )
                val js = "if(window.__onArmacoSubtitleList){window.__onArmacoSubtitleList(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Downloads YouTube subtitles (.srt/.vtt/.lrc/.txt) to Downloads/TigerBeatsStudio/Subtitles/. */
        @JavascriptInterface
        fun downloadYouTubeSubtitleAsync(
            urlOrId: String?,
            langCode: String?,
            format: String?,
            customTitle: String?,
            callbackId: String?
        ) {
            if (!isTrustedBridgeCall()) return
            val cb = callbackId.orEmpty()
            lifecycleScope.launch(Dispatchers.IO) {
                val res = try {
                    LyricsHarshEngine.downloadYouTubeSubtitle(
                        context = this@MainActivity,
                        urlOrId = urlOrId,
                        preferredLang = langCode,
                        format = format,
                        customTitle = customTitle
                    )
                } catch (t: Throwable) {
                    JSONObject().put("ok", false).put("error", t.message ?: "Failed to download subtitles.")
                }
                val b64 = Base64.encodeToString(
                    res.toString().toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                )
                val js = "if(window.__onArmacoSubtitleDownloaded){window.__onArmacoSubtitleDownloaded(" +
                    "${JSONObject.quote(cb)},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Applies & persists native WebView GPU/compositor budget ("auto" / "turbo" / "ultra"). */
        @JavascriptInterface
        fun setTurboGpuMode(mode: String?): String {
            if (!isTrustedBridgeCall()) return "auto"
            val normalized = when (mode?.trim()?.lowercase()) {
                "turbo", "on", "1", "true" -> "turbo"
                "ultra", "off", "cinema", "0", "false" -> "ultra"
                else -> "auto"
            }
            getSharedPreferences("tigerbeats_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("turbo_gpu_mode", normalized)
                .apply()
            runOnUiThread {
                webView?.let { WebViewRenderGuard.applyTurboGpuProfile(it, normalized) }
            }
            return normalized
        }

        /** Returns the saved native Turbo GPU mode ("auto" / "turbo" / "ultra"). */
        @JavascriptInterface
        fun getTurboGpuMode(): String {
            if (!isTrustedBridgeCall()) return "auto"
            return getSharedPreferences("tigerbeats_prefs", Context.MODE_PRIVATE)
                .getString("turbo_gpu_mode", "auto") ?: "auto"
        }

        /** Opens or updates the small round inbuilt YouTube browser on the flip side of the Player MG logo disc. */
        @JavascriptInterface
        fun openRoundDiscYouTube(
            videoId: String?,
            title: String?,
            author: String?,
            leftCss: Float,
            topCss: Float,
            sizeCss: Float,
            visible: Boolean
        ) {
            if (!isTrustedBridgeCall()) return
            val cleanId = MediaLink.extractVideoId(videoId) ?: return
            // Pause native ExoPlayer track cleanly so two audio sources never overlap
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_PAUSE))
            roundDiscYouTube?.open(
                videoId = cleanId,
                title = title.orEmpty(),
                author = author.orEmpty(),
                leftCss = leftCss,
                topCss = topCss,
                sizeCss = sizeCss,
                visible = visible
            )
        }

        @JavascriptInterface
        fun updateRoundDiscYouTubeBounds(leftCss: Float, topCss: Float, sizeCss: Float, visible: Boolean) {
            if (!isTrustedBridgeCall()) return
            roundDiscYouTube?.updateBounds(leftCss, topCss, sizeCss, visible)
        }

        @JavascriptInterface
        fun toggleRoundDiscYouTubePlayPause() {
            if (!isTrustedBridgeCall()) return
            roundDiscYouTube?.togglePlayPause()
        }

        @JavascriptInterface
        fun setRoundDiscYouTubePlaying(playing: Boolean) {
            if (!isTrustedBridgeCall()) return
            roundDiscYouTube?.setPlaying(playing)
        }

        @JavascriptInterface
        fun seekRoundDiscYouTube(seconds: Double) {
            if (!isTrustedBridgeCall()) return
            roundDiscYouTube?.seekTo(seconds)
        }

        @JavascriptInterface
        fun closeRoundDiscYouTube() {
            if (!isTrustedBridgeCall()) return
            roundDiscYouTube?.close()
        }

        private fun emitAppUpdateState(payloadJson: String) {
            if (isFinishing || isDestroyed) return
            val js = "if(window.__onAppUpdateState){window.__onAppUpdateState(JSON.parse(${JSONObject.quote(payloadJson)}));}"
            webView?.post { webView?.evaluateJavascript(js, null) }
        }

        @JavascriptInterface
        fun getAppVersionInfoJson(): String =
            if (isTrustedBridgeCall()) AppUpdateManager.versionInfoJson() else "{}"

        @JavascriptInterface
        fun checkForAppUpdateAsync(): Boolean {
            if (!isTrustedBridgeCall()) return false
            emitAppUpdateState(AppUpdateManager.stateJson("checking", "Checking GitHub Releases…"))
            lifecycleScope.launch(Dispatchers.IO) {
                when (val result = AppUpdateManager.checkForUpdate()) {
                    is AppUpdateManager.CheckResult.Success -> {
                        val info = result.info
                        val curLabel = AppUpdateManager.formatDisplayVersion(info.currentVersion)
                        val alreadyDownloaded =
                            info.hasUpdate && AppUpdateManager.hasDownloadedUpdateFor(info.tagName)
                        val (state, msg) = when {
                            alreadyDownloaded ->
                                "ready_to_install" to "Update ${info.tagName} downloaded · Ready to install"
                            info.hasUpdate ->
                                "update_available" to "New update available: ${info.tagName} (installed $curLabel)"
                            else ->
                                "up_to_date" to "You're up to date ($curLabel)"
                        }
                        emitAppUpdateState(AppUpdateManager.stateJson(state, msg, info = info))
                    }
                    is AppUpdateManager.CheckResult.Error -> {
                        emitAppUpdateState(
                            AppUpdateManager.stateJson(
                                state = "error",
                                message = result.message,
                                info = null
                            )
                        )
                    }
                }
            }
            return true
        }

        @JavascriptInterface
        fun downloadAndInstallAppUpdateAsync(): Boolean {
            if (!isTrustedBridgeCall()) return false
            val cached = AppUpdateManager.getCachedUpdate()
            if (cached == null || !cached.hasUpdate) {
                emitAppUpdateState(AppUpdateManager.stateJson("error", "Check for updates first."))
                return false
            }
            emitAppUpdateState(
                AppUpdateManager.stateJson("downloading", "Downloading ${cached.tagName}… 0%", 0, cached)
            )
            lifecycleScope.launch(Dispatchers.IO) {
                val res = AppUpdateManager.downloadLatestApk(this@MainActivity) { pct, _, _ ->
                    emitAppUpdateState(
                        AppUpdateManager.stateJson(
                            state = "downloading",
                            message = "Downloading ${cached.tagName}… $pct%",
                            progress = pct,
                            info = cached
                        )
                    )
                }
                res.fold(
                    onSuccess = { apkFile ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            when (AppUpdateManager.launchApkInstaller(this@MainActivity, apkFile)) {
                                AppUpdateManager.InstallResult.LAUNCHED -> emitAppUpdateState(
                                    AppUpdateManager.stateJson(
                                        state = "ready_to_install",
                                        message = "Installer opened for ${cached.tagName}.",
                                        progress = 100,
                                        info = cached
                                    )
                                )
                                AppUpdateManager.InstallResult.NEEDS_INSTALL_PERMISSION -> emitAppUpdateState(
                                    AppUpdateManager.stateJson(
                                        state = "needs_permission",
                                        message = "Allow 'Install unknown apps' to install ${cached.tagName}.",
                                        progress = 100,
                                        info = cached
                                    )
                                )
                                AppUpdateManager.InstallResult.MISSING_FILE -> emitAppUpdateState(
                                    AppUpdateManager.stateJson("error", "Downloaded APK file is missing.", info = cached)
                                )
                                AppUpdateManager.InstallResult.FAILED -> emitAppUpdateState(
                                    AppUpdateManager.stateJson("error", "Could not open Android installer.", info = cached)
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        emitAppUpdateState(
                            AppUpdateManager.stateJson(
                                state = "error",
                                message = err.message ?: "Failed to download APK update.",
                                info = cached
                            )
                        )
                    }
                )
            }
            return true
        }

        @JavascriptInterface
        fun installDownloadedAppUpdate(): Boolean {
            if (!isTrustedBridgeCall()) return false
            val cached = AppUpdateManager.getCachedUpdate()
            val apk = AppUpdateManager.getDownloadedApkFile() ?: run {
                emitAppUpdateState(AppUpdateManager.stateJson("error", "No downloaded update APK found.", info = cached))
                return false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (AppUpdateManager.launchApkInstaller(this@MainActivity, apk)) {
                    AppUpdateManager.InstallResult.LAUNCHED -> emitAppUpdateState(
                        AppUpdateManager.stateJson("ready_to_install", "Installer opened.", 100, cached)
                    )
                    AppUpdateManager.InstallResult.NEEDS_INSTALL_PERMISSION -> emitAppUpdateState(
                        AppUpdateManager.stateJson(
                            "needs_permission",
                            "Allow 'Install unknown apps' to install update.",
                            100,
                            cached
                        )
                    )
                    AppUpdateManager.InstallResult.MISSING_FILE -> emitAppUpdateState(
                        AppUpdateManager.stateJson("error", "Downloaded APK file is missing.", info = cached)
                    )
                    AppUpdateManager.InstallResult.FAILED -> emitAppUpdateState(
                        AppUpdateManager.stateJson("error", "Could not open Android installer.", info = cached)
                    )
                }
            }
            return true
        }

        @JavascriptInterface
        fun openLatestReleasePage(): Boolean {
            if (!isTrustedBridgeCall()) return false
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    AppUpdateManager.openReleasesPage(this@MainActivity)
                }
            }
            return true
        }
    }

    private fun exitAppCleanlyOnBack(fromWatchdog: Boolean) {
        if (isFinishing || isDestroyed) return
        val bgAllowed = BackgroundPlayCardController.isBackgroundPlayEnabled(this)
        val audioActive = !fromWatchdog && bgAllowed && (
            webAudioActive ||
                (roundDiscYouTube?.isPlaying() == true) ||
                ArmacoPlaybackService.isAnyPlaybackActive()
            )
        if (audioActive) {
            BackgroundPlayCardController.onAppBackgrounded(
                context = this,
                webAudioActive = webAudioActive,
                ytDiscPlaying = roundDiscYouTube?.isPlaying() == true,
                ytDiscTitle = roundDiscYouTube?.currentTitle(),
                ytDiscAuthor = roundDiscYouTube?.currentAuthor(),
                ytDiscPosSec = roundDiscYouTube?.currentTimeSec() ?: 0.0,
                ytDiscDurSec = roundDiscYouTube?.durationSec() ?: 0.0
            )
            if (!moveTaskToBack(true)) {
                finish()
            }
        } else {
            finish()
        }
    }

    private fun isSafeLocalAudioUri(value: String?): Boolean {
        if (value.isNullOrBlank() || value.length > 4096) return false
        val uri = try { Uri.parse(value) } catch (_: Exception) { return false }
        if (uri.scheme == "content") return true
        if (uri.scheme == "file") {
            val rawPath = uri.path ?: return false
            return try {
                val target = File(rawPath).canonicalPath
                val allowedRoots = listOfNotNull(
                    filesDir,
                    cacheDir,
                    getExternalFilesDir(null)
                ).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
                allowedRoots.any { root -> target == root || target.startsWith("$root/") }
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    private fun openLocalAudioStream(uri: Uri): java.io.InputStream? {
        return when (uri.scheme) {
            "content" -> try {
                contentResolver.openFileDescriptor(uri, "r")?.let { pfd ->
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)
                } ?: contentResolver.openInputStream(uri)
            } catch (_: Exception) {
                contentResolver.openInputStream(uri)
            }
            "file" -> uri.path?.let { File(it) }?.takeIf { it.isFile && it.canRead() }?.let { FileInputStream(it) }
            else -> null
        }
    }

    private fun queryLocalAudioLength(uri: Uri): Long {
        return try {
            when (uri.scheme) {
                "file" -> uri.path?.let { File(it).length() } ?: -1L
                "content" -> contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                else -> -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun handleFastDeviceAudioRequest(request: WebResourceRequest): WebResourceResponse? {
        val reqUri = request.url ?: return null
        if (reqUri.host != "appassets.androidplatform.net" || reqUri.path != "/__device_audio__") return null
        val rawTarget = reqUri.getQueryParameter("uri")?.trim().orEmpty()
        if (!isSafeLocalAudioUri(rawTarget)) {
            return WebResourceResponse("text/plain", "UTF-8", 400, "Bad Request", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        val targetUri = Uri.parse(rawTarget)
        if (!ArmacoPlaybackService.isLocalAudioUri(targetUri)) {
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        var openedStream: java.io.InputStream? = null
        return try {
            val byteLen = queryLocalAudioLength(targetUri)
            if (byteLen > MAX_STUDIO_DECODE_BYTES) {
                return WebResourceResponse("text/plain", "UTF-8", 413, "Payload Too Large", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            val rawStream = openLocalAudioStream(targetUri)
                ?: return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            openedStream = rawStream
            val mime = (if (targetUri.scheme == "content") contentResolver.getType(targetUri) else null)
                ?.takeIf { it.isNotBlank() } ?: run {
                    val pathLower = targetUri.lastPathSegment.orEmpty().lowercase(Locale.US)
                    when {
                        pathLower.endsWith(".m4a") || pathLower.endsWith(".mp4") -> "audio/mp4"
                        pathLower.endsWith(".wav") -> "audio/wav"
                        pathLower.endsWith(".flac") -> "audio/flac"
                        pathLower.endsWith(".ogg") || pathLower.endsWith(".opus") -> "audio/ogg"
                        else -> "audio/mpeg"
                    }
                }
            val headers = LinkedHashMap<String, String>(6)
            headers["Access-Control-Allow-Origin"] = "https://appassets.androidplatform.net"
            headers["Cache-Control"] = "no-store"
            headers["Accept-Ranges"] = "bytes"

            val rangeHeader = request.requestHeaders?.entries
                ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                ?.value?.trim()
            if (byteLen > 0L && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val parts = rangeSpec.split('-', limit = 2)
                val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toLongOrNull() ?: (byteLen - 1L)
                val safeStart = start.coerceIn(0L, (byteLen - 1L).coerceAtLeast(0L))
                val safeEnd = end.coerceIn(safeStart, (byteLen - 1L).coerceAtLeast(safeStart))
                val rangeLen = (safeEnd - safeStart + 1L).coerceAtLeast(0L)
                if (safeStart > 0L) {
                    var remaining = safeStart
                    while (remaining > 0L) {
                        val skipped = rawStream.skip(remaining)
                        if (skipped <= 0L) {
                            if (rawStream.read() == -1) break
                            remaining -= 1L
                        } else {
                            remaining -= skipped
                        }
                    }
                }
                val bounded = object : java.io.FilterInputStream(java.io.BufferedInputStream(rawStream, 262_144)) {
                    private var left = rangeLen
                    override fun read(): Int {
                        if (left <= 0L) return -1
                        val b = super.read()
                        if (b >= 0) left--
                        return b
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (left <= 0L) return -1
                        val toRead = minOf(len.toLong(), left).toInt()
                        val n = super.read(b, off, toRead)
                        if (n > 0) left -= n
                        return n
                    }
                }
                headers["Content-Range"] = "bytes $safeStart-$safeEnd/$byteLen"
                headers["Content-Length"] = rangeLen.toString()
                WebResourceResponse(mime, null, 206, "Partial Content", headers, bounded)
            } else {
                if (byteLen > 0L) headers["Content-Length"] = byteLen.toString()
                val buffered = java.io.BufferedInputStream(rawStream, 262_144)
                WebResourceResponse(mime, null, 200, "OK", headers, buffered)
            }
        } catch (_: Exception) {
            try { openedStream?.close() } catch (_: Exception) {}
            WebResourceResponse("text/plain", "UTF-8", 500, "Read Error", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
    }

    private fun triggerQuickMediaRescan() {
        val dirs = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TigerBeatsStudio")
        ).filter { it.exists() && it.isDirectory }.map { it.absolutePath }.toTypedArray()
        if (dirs.isNotEmpty()) {
            try {
                MediaScannerConnection.scanFile(applicationContext, dirs, null, null)
            } catch (_: Exception) {}
        }
    }

    private fun isAudioFilename(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac") ||
            lower.endsWith(".wav") || lower.endsWith(".flac") || lower.endsWith(".ogg") ||
            lower.endsWith(".opus") || lower.endsWith(".wma") || lower.endsWith(".amr") ||
            lower.endsWith(".3ga") || lower.endsWith(".mka") || lower.endsWith(".aiff") ||
            lower.endsWith(".aif") || lower.endsWith(".alac")
    }

    private fun cleanAudioTitle(rawTitle: String?, displayName: String?): String {
        val t = rawTitle?.trim().orEmpty()
        if (t.isNotEmpty() && !t.equals("<unknown>", ignoreCase = true)) return t
        val dn = displayName?.trim().orEmpty()
        if (dn.isNotEmpty()) {
            val dot = dn.lastIndexOf('.')
            return if (dot > 0) dn.substring(0, dot) else dn
        }
        return "Audio Track"
    }

    private fun cleanMetaField(raw: String?, fallback: String): String {
        val v = raw?.trim().orEmpty()
        return if (v.isEmpty() || v.equals("<unknown>", ignoreCase = true)) fallback else v
    }

    private fun queryAllDeviceAudioSongsJson(): String {
        val arr = JSONArray()
        val seenUris = HashSet<String>(512)
        val seenDedupKeys = HashSet<String>(512)
        val maxTracks = 10000

        // 1. Primary MediaStore.Audio.Media scan — captures ALL audio tracks across all folders without dropping uncategorized songs
        try {
            val audioUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.RELATIVE_PATH
            } else {
                @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
            }
            val proj = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                pathCol,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.SIZE
            )
            val selection = "${MediaStore.Audio.Media.SIZE} IS NULL OR ${MediaStore.Audio.Media.SIZE} > 4096"
            contentResolver.query(
                audioUri,
                proj,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && arr.length() < maxTracks) {
                    val id = cursor.getLong(0)
                    val displayName = cursor.getString(2).orEmpty()
                    val mime = cursor.getString(7).orEmpty()
                    val sizeBytes = cursor.getLong(8)
                    val rawPath = cursor.getString(6).orEmpty()
                    // Skip tiny OS UI sounds in /system/ or Notifications/Alarms under 25KB unless it's explicitly a music file
                    val lowerPath = rawPath.lowercase(Locale.US)
                    if (sizeBytes in 1..24576 && (lowerPath.contains("notifications") || lowerPath.contains("alarms") || lowerPath.contains("ui/"))) {
                        continue
                    }
                    val contentUriStr = ContentUris.withAppendedId(audioUri, id).toString()
                    if (!seenUris.add(contentUriStr)) continue
                    val title = cleanAudioTitle(cursor.getString(1), displayName)
                    val folderName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawPath.trimEnd('/').substringAfterLast('/').ifBlank { "Music" }
                    } else {
                        File(rawPath).parentFile?.name?.ifBlank { "Music" } ?: "Music"
                    }
                    seenDedupKeys.add("${displayName.lowercase(Locale.US)}:$sizeBytes")
                    arr.put(
                        JSONObject()
                            .put("id", id.toString())
                            .put("title", title)
                            .put("artist", cleanMetaField(cursor.getString(3), "Unknown Artist"))
                            .put("album", cleanMetaField(cursor.getString(4), "Local Album"))
                            .put("folder", folderName)
                            .put("duration", (cursor.getLong(5).coerceAtLeast(0L)) / 1000.0)
                            .put("mimeType", mime.ifBlank { "audio/*" })
                            .put("size", sizeBytes)
                            .put("uri", contentUriStr)
                    )
                }
            }
        } catch (_: Exception) {}

        // 2. Secondary MediaStore.Files sweep — picks up Downloads, WhatsApp, Telegram, Opus/FLAC/M4A files missed by MediaStore.Audio
        try {
            val filesUri = MediaStore.Files.getContentUri("external")
            val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.MediaColumns.RELATIVE_PATH
            } else {
                @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA
            }
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.TITLE,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                pathCol
            )
            val selection = "${MediaStore.MediaColumns.MIME_TYPE} LIKE 'audio/%' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.mp3' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.m4a' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.wav' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.flac' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.ogg' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.opus' OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.aac'"
            contentResolver.query(
                filesUri,
                proj,
                selection,
                null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && arr.length() < maxTracks) {
                    val id = cursor.getLong(0)
                    val displayName = cursor.getString(2).orEmpty()
                    val mime = cursor.getString(3).orEmpty()
                    val sizeBytes = cursor.getLong(4)
                    if (sizeBytes in 1..4096) continue
                    if (!mime.startsWith("audio/", ignoreCase = true) && !isAudioFilename(displayName)) continue
                    val dedupKey = "${displayName.lowercase(Locale.US)}:$sizeBytes"
                    if (displayName.isNotEmpty() && !seenDedupKeys.add(dedupKey)) continue
                    val contentUriStr = ContentUris.withAppendedId(filesUri, id).toString()
                    if (!seenUris.add(contentUriStr)) continue
                    val rawPath = cursor.getString(5).orEmpty()
                    val folderName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawPath.trimEnd('/').substringAfterLast('/').ifBlank { "Downloads" }
                    } else {
                        File(rawPath).parentFile?.name?.ifBlank { "Downloads" } ?: "Downloads"
                    }
                    arr.put(
                        JSONObject()
                            .put("id", "file_$id")
                            .put("title", cleanAudioTitle(cursor.getString(1), displayName))
                            .put("artist", "Device Audio")
                            .put("album", folderName)
                            .put("folder", folderName)
                            .put("duration", 0.0)
                            .put("mimeType", mime.ifBlank { "audio/*" })
                            .put("size", sizeBytes)
                            .put("uri", contentUriStr)
                    )
                }
            }
        } catch (_: Exception) {}

        // 3. App-local TigerBeats exports & downloads folders (instant visibility even before MediaStore indexes them)
        val appDirs = listOfNotNull(
            getExternalFilesDir(Environment.DIRECTORY_MUSIC),
            getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            File(filesDir, "exports")
        )
        for (dir in appDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            try {
                dir.walkTopDown().maxDepth(3).forEach { file ->
                    if (arr.length() >= maxTracks) return@forEach
                    if (!file.isFile || file.length() <= 4096L || !isAudioFilename(file.name)) return@forEach
                    val dedupKey = "${file.name.lowercase(Locale.US)}:${file.length()}"
                    if (!seenDedupKeys.add(dedupKey)) return@forEach
                    val uriStr = try {
                        FileProvider.getUriForFile(this, "${packageName}.fileprovider", file).toString()
                    } catch (_: Exception) {
                        Uri.fromFile(file).toString()
                    }
                    if (!seenUris.add(uriStr)) return@forEach
                    arr.put(
                        JSONObject()
                            .put("id", "app_${file.name.hashCode()}_${file.length()}")
                            .put("title", cleanAudioTitle(null, file.name))
                            .put("artist", "TigerBeats Studio")
                            .put("album", dir.name)
                            .put("folder", dir.name)
                            .put("duration", 0.0)
                            .put("mimeType", "audio/*")
                            .put("size", file.length())
                            .put("uri", uriStr)
                    )
                }
            } catch (_: Exception) {}
        }

        return arr.toString()
    }

    companion object {
        private const val REQUEST_MIC_PERM = 101
        private const val REQUEST_FILE_CHOOSER = 102
        private const val REQUEST_PLAYBACK_FILE = 103
        private const val REQUEST_RESTORE_BACKUP = 104
        private const val REQUEST_CHOOSE_FOLDER = 105
        private const val REQUEST_PICK_CONVERSION_MEDIA = 4101
        private const val REQUEST_AUDIO_PERM = 4102
        private const val REQUEST_EXPORT_PERM = 4103
        private const val PREF_ASKED_READ_PERM = "asked_storage_read_perm"
        private const val PREF_ASKED_WRITE_PERM = "asked_storage_write_perm"
        private const val THEME_PREFS = "tigerbeats_theme_prefs"
        internal const val STUDIO_ORIGIN = "https://appassets.androidplatform.net"
        private const val STUDIO_HOST = "appassets.androidplatform.net"
        private const val STUDIO_PAGE = "$STUDIO_ORIGIN/assets/index.html"
        internal const val MAX_STUDIO_DECODE_BYTES = 24L * 1024L * 1024L
        internal const val MAX_BASE64_FALLBACK_BYTES = 12 * 1024 * 1024
        private val crashHandlerInstalled = java.util.concurrent.atomic.AtomicBoolean(false)

        internal fun isTrustedStudioOrigin(value: String?): Boolean {
            if (value.isNullOrBlank()) return false
            val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            val port = uri.port
            return scheme == "https" &&
                host == STUDIO_HOST &&
                (port == -1 || port == 443) &&
                uri.userInfo == null
        }

        internal fun trustedPage(value: String?): Boolean {
            if (!isTrustedStudioOrigin(value)) return false
            val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
            return uri.path == "/assets/index.html"
        }

        /** Centralized origin + path guard used by AndroidDawBridge before sensitive actions. */
        internal fun isTrustedBridgeUrl(value: String?): Boolean =
            isTrustedStudioOrigin(value) && trustedPage(value)

        internal fun contentUri(value: String?): Boolean =
            value != null && value.length <= 4096 && Uri.parse(value).scheme == "content"

        /**
         * Validates playback speed passed from JS:
         * - 0f means "use active listening profile's default rate" (mapped to Float.NaN).
         * - Finite values in (0f, 4f] are accepted directly.
         * - Negative, NaN, infinite, or > 4f values are rejected (returns null).
         */
        internal fun normalizePlaybackSpeed(speed: Float): Float? {
            if (!speed.isFinite() || speed < 0f || speed > 4f) return null
            return if (speed == 0f) Float.NaN else speed
        }
    }
}
