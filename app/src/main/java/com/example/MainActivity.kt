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
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Rational
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Main Studio Activity hosting the authentic Git Liquid 3D DAW frontend via hardened WebViewAssetLoader
 * with generated SHA-256 CSP, full native AndroidDawBridge, resilient multi-gateway YouTube search &
 * Pipeline B ad-free streaming, Pipeline A conversion service, PiP, and edge-to-edge WindowInsets.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var sink: ExportSink
    private lateinit var studioPolicy: String
    private lateinit var assetLoader: WebViewAssetLoader
    private var rootContainer: FrameLayout? = null
    private var webView: WebView? = null
    private var pendingMic: PermissionRequest? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var selectedConversionUri: String? = null
    private var playbackPageReady = false
    private val bgExecutor = Executors.newCachedThreadPool()

    private val playbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            syncPlaybackPage()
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

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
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
            setBackgroundColor(Color.parseColor("#07090E"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val wv = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        container.addView(wv)
        setContentView(container)
        rootContainer = container
        webView = wv

        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false
        }
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (request.isForMainFrame && trustedPage(url)) return false
                if (request.isForMainFrame && request.hasGesture() && request.url.scheme == "https") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    } catch (_: ActivityNotFoundException) {}
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                playbackPageReady = false
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val urlStr = request.url.toString()
                if (request.isForMainFrame && !trustedPage(urlStr)) {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                CorsRangeWebViewInterceptor.handleProxyRequest(request)?.let { return it }
                val assetResp = assetLoader.shouldInterceptRequest(request.url)
                if (assetResp != null) {
                    if (trustedPage(urlStr)) {
                        assetResp.responseHeaders = mapOf("Content-Security-Policy" to studioPolicy)
                    }
                    return assetResp
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && trustedPage(url)) {
                    playbackPageReady = true
                    syncPlaybackPage()
                    handleIncomingAudioIntent(intent)
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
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

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val activeWeb = webView
                if (activeWeb != null && playbackPageReady) {
                    activeWeb.evaluateJavascript(
                        "(function(){return typeof window.__handleAndroidBack==='function'?!!window.__handleAndroidBack():false;})()"
                    ) { result ->
                        if (result != "true") {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                            isEnabled = true
                        }
                    }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        ContextCompat.registerReceiver(
            this,
            conversionReceiver,
            IntentFilter(ConversionService.ACTION_BROADCAST_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        applySystemBarContrast(
            getSharedPreferences(THEME_PREFS, MODE_PRIVATE).getString("studio_theme", "dark") ?: "dark"
        )
        wv.loadUrl(STUDIO_PAGE)
    }

    private fun applySystemBarContrast(themeMode: String) {
        val isLight = themeMode == "light"
        val bgColor = when (themeMode) {
            "light" -> Color.parseColor("#FAF0EE")
            "gold" -> Color.parseColor("#0D0804")
            "violet" -> Color.parseColor("#070412")
            "obsidian-fury-armaco" -> Color.parseColor("#050508")
            else -> Color.parseColor("#07090E")
        }
        rootContainer?.setBackgroundColor(bgColor)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC_PERM && pendingMic != null) {
            val req = pendingMic
            pendingMic = null
            if (trustedPage(webView?.url) && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                req?.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            } else {
                req?.deny()
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val state = ArmacoPlaybackService.playbackSnapshot()?.optString("state")
                if (state == "playing") {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                    enterPictureInPictureMode(params)
                }
            } catch (_: Exception) {}
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        }
        webView?.evaluateJavascript(
            "if(window.__setPipMode){window.__setPipMode($isInPictureInPictureMode);}",
            null
        )
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            playbackReceiver,
            IntentFilter(ArmacoPlaybackService.ACTION_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        syncPlaybackPage()
    }

    override fun onStop() {
        try { unregisterReceiver(playbackReceiver) } catch (_: Exception) {}
        super.onStop()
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
                if (!playbackPageReady) return
                val uri = if (resultCode == RESULT_OK) data?.data else null
                selectedConversionUri = uri?.toString()?.takeIf { contentUri(it) }
                val label = if (selectedConversionUri != null && uri != null) displayName(uri) else ""
                webView?.evaluateJavascript(
                    "window.onNativeMediaPicked?.(${JSONObject.quote(selectedConversionUri.orEmpty())},${JSONObject.quote(label)},'media')",
                    null
                )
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
                try {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                    if (!text.isNullOrBlank() && text.length <= 2_000_000) {
                        webView?.evaluateJavascript(
                            "if(window.onV7LibraryBackupPicked){window.onV7LibraryBackupPicked(${JSONObject.quote(text)});}",
                            null
                        )
                    }
                } catch (_: Exception) {}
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
        handleIncomingAudioIntent(intent)
    }

    private fun handleIncomingAudioIntent(intent: Intent?) {
        if (!playbackPageReady || intent == null) return
        if (intent.getBooleanExtra("open_converter_tab", false)) {
            val url = MediaLink.canonicalOrDirectMedia(intent.getStringExtra("shared_youtube_url"))
            intent.removeExtra("open_converter_tab")
            intent.removeExtra("shared_youtube_url")
            val js = if (url == null) {
                "if(typeof switchV7Screen==='function')switchV7Screen('youtube');"
            } else {
                "if(typeof openYouTubeHubWithUrl==='function')openYouTubeHubWithUrl(${JSONObject.quote(url)},'yt-mp3');"
            }
            webView?.evaluateJavascript(js, null)
        }
        if (intent.getBooleanExtra("open_in_studio_daw", false)) {
            val uri = intent.data
            if (ArmacoPlaybackService.isLocalAudioUri(uri) && uri != null) {
                intent.removeExtra("open_in_studio_daw")
                sendAudioUriToPage(uri, "openExternalAudioInStudio", displayName(uri))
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
        try { unregisterReceiver(conversionReceiver) } catch (_: Exception) {}
        pendingMic?.deny()
        pendingMic = null
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        sink.discard()
        bgExecutor.shutdownNow()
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
            val preferred = listOf("com.yandex.browser", "com.android.chrome", "com.brave.browser")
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
        fun getSavedStudioTheme(): String =
            getSharedPreferences(THEME_PREFS, MODE_PRIVATE).getString("studio_theme", "dark") ?: "dark"

        @JavascriptInterface
        fun setSavedStudioTheme(theme: String?) {
            val allowed = setOf("dark", "light", "gold", "violet", "obsidian-fury-armaco")
            val clean = if (theme in allowed) theme!! else "dark"
            getSharedPreferences(THEME_PREFS, MODE_PRIVATE).edit().putString("studio_theme", clean).apply()
            runOnUiThread { applySystemBarContrast(clean) }
        }

        @JavascriptInterface
        fun onStudioThemeChanged(theme: String?) {
            val clean = theme?.takeIf { it.isNotBlank() } ?: "dark"
            runOnUiThread { applySystemBarContrast(clean) }
        }

        @JavascriptInterface
        fun setEarGuardEnabled(enabled: Boolean) {
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_EARGUARD).putExtra("enabled", enabled))
        }

        @JavascriptInterface
        fun openYouTubeBrowser() {
            runOnUiThread {
                if (!isFinishing && trustedPage(webView?.url)) {
                    startActivity(Intent(this@MainActivity, YouTubeActivity::class.java))
                }
            }
        }

        @JavascriptInterface
        fun previewVideo(id: String?) {
            if (id == null || !id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
            runOnUiThread {
                if (isFinishing || !trustedPage(webView?.url)) return@runOnUiThread
                val preview = WebView(this@MainActivity).apply {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse? {
                            if (CorsRangeWebViewInterceptor.isBlockedAdUrl(req.url?.toString())) {
                                return CorsRangeWebViewInterceptor.emptyBlockedResponse()
                            }
                            return super.shouldInterceptRequest(v, req)
                        }
                    }
                }
                val watchUrl = "https://www.youtube.com/watch?v=$id"
                val dialog = AlertDialog.Builder(this@MainActivity)
                    .setView(preview)
                    .setNeutralButton("Open in Yandex / Tab") { _, _ ->
                        openCustomTabUrl(watchUrl)
                    }
                    .setNegativeButton("Close", null)
                    .create()
                dialog.setOnDismissListener {
                    preview.stopLoading()
                    preview.destroy()
                }
                dialog.show()
                val html = "<meta name='viewport' content='width=device-width'>" +
                    "<style>*{margin:0;border:0;background:#000}iframe{width:100vw;height:56.25vw;min-height:240px}</style>" +
                    "<iframe referrerpolicy='strict-origin-when-cross-origin' allow='autoplay; encrypted-media; fullscreen' " +
                    "allowfullscreen src='https://www.youtube-nocookie.com/embed/$id?autoplay=1&rel=0'></iframe>"
                preview.loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null)
            }
        }

        @JavascriptInterface
        fun startNativeConversion(input: String?, mode: String?, bitrate: Int, quality: Int, outName: String?): Boolean =
            startNativeConversionWithProxy(input, mode, bitrate, quality, outName, "")

        @JavascriptInterface
        fun startNativeConversionWithProxy(
            input: String?,
            mode: String?,
            bitrate: Int,
            quality: Int,
            outName: String?,
            proxyUrl: String?
        ): Boolean {
            if (input.isNullOrBlank()) return false
            if (ConversionService.isConversionRunning() || (outName != null && outName.length > 200)) return false
            val svc = Intent(this@MainActivity, ConversionService::class.java)
                .setAction(ConversionService.ACTION_START)
            var resolvedMode = mode ?: "yt-mp3"
            if (resolvedMode == "audio-mp3" || resolvedMode == "video-mp4") {
                if (input != selectedConversionUri) return false
                svc.putExtra("source", input)
                resolvedMode = if (resolvedMode.endsWith("mp3")) "mp3" else "mp4"
            } else {
                val link = MediaLink.canonicalOrDirectMedia(input) ?: return false
                if (resolvedMode != "yt-mp3" && resolvedMode != "yt-mp4") return false
                svc.putExtra("input", link)
            }
            svc.putExtra("mode", resolvedMode)
            svc.putExtra("bitrate", bitrate)
            svc.putExtra("quality", quality)
            svc.putExtra("outName", outName.orEmpty())
            svc.putExtra("proxyUrl", proxyUrl.orEmpty())
            ContextCompat.startForegroundService(this@MainActivity, svc)
            return true
        }

        @JavascriptInterface
        fun cancelNativeConversion() {
            startService(Intent(this@MainActivity, ConversionService::class.java).setAction(ConversionService.ACTION_CANCEL))
        }

        @JavascriptInterface
        fun getNativeConversionState(): String {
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
            getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).getString("conversion_history", "[]") ?: "[]"

        @JavascriptInterface
        fun pickNativeMedia(mediaKind: String?) {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if ("video".equals(mediaKind, ignoreCase = true)) "video/*" else "audio/*"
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
            if (!contentUri(uriStr)) return ""
            return try {
                contentResolver.openInputStream(Uri.parse(uriStr))?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        if (out.size() > 32 * 1024 * 1024) return ""
                    }
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun listDeviceSongsJson(): String {
            val arr = JSONArray()
            try {
                val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val proj = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.Audio.Media.RELATIVE_PATH
                    else @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
                )
                contentResolver.query(
                    uri,
                    proj,
                    "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                    null,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    var count = 0
                    while (cursor.moveToNext() && count < 200) {
                        val id = cursor.getLong(0)
                        val rawPath = cursor.getString(5).orEmpty()
                        val folderName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            rawPath.trimEnd('/').substringAfterLast('/').ifBlank { "Music" }
                        } else {
                            File(rawPath).parentFile?.name?.ifBlank { "Music" } ?: "Music"
                        }
                        arr.put(
                            JSONObject()
                                .put("id", id.toString())
                                .put("title", cursor.getString(1) ?: "Audio Track")
                                .put("artist", cursor.getString(2) ?: "Unknown Artist")
                                .put("album", cursor.getString(3) ?: "Local Album")
                                .put("folder", folderName)
                                .put("duration", cursor.getLong(4) / 1000.0)
                                .put("uri", ContentUris.withAppendedId(uri, id).toString())
                        )
                        count++
                    }
                }
            } catch (_: Exception) {}
            return arr.toString()
        }

        @JavascriptInterface
        fun playDeviceSong(uriStr: String?, title: String?, artist: String?, queueJson: String?, speed: Float): Int {
            if (!contentUri(uriStr) ||
                (title != null && title.length > 1024) ||
                (artist != null && artist.length > 1024) ||
                (queueJson != null && queueJson.length > 512000) ||
                !speed.isFinite() || speed <= 0f || speed > 4f
            ) return 0
            val uri = Uri.parse(uriStr)
            if (!ArmacoPlaybackService.isLocalAudioUri(uri)) return 0
            return try {
                ArmacoPlaybackService.openTrack(this@MainActivity, uri, title, artist, queueJson, speed)
            } catch (_: RuntimeException) {
                0
            }
        }

        @JavascriptInterface
        fun toggleDeviceSongPlayback(): Boolean =
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_TOGGLE_PLAY))

        @JavascriptInterface
        fun pauseDeviceSongPlayback() {
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_PAUSE))
        }

        @JavascriptInterface
        fun skipDeviceSong(direction: Int) {
            sendPlaybackCommand(
                Intent(if (direction < 0) ArmacoPlaybackService.ACTION_PREV else ArmacoPlaybackService.ACTION_NEXT)
            )
        }

        @JavascriptInterface
        fun seekDeviceSong(positionMs: Int) {
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_SEEK).putExtra("position_ms", positionMs))
        }

        @JavascriptInterface
        fun setDeviceSongPlaybackRate(speed: Float) {
            sendPlaybackCommand(Intent(ArmacoPlaybackService.ACTION_RATE).putExtra("speed", speed))
        }

        @JavascriptInterface
        fun setListeningProfile(profile: String?, requestId: Int): Boolean =
            sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_PROFILE)
                    .putExtra("profile", profile)
                    .putExtra("request_id", requestId)
            )

        @JavascriptInterface
        fun isLowRamAudioDevice(): Boolean {
            val manager = getSystemService(ActivityManager::class.java)
            return manager != null && manager.isLowRamDevice
        }

        @JavascriptInterface
        fun openPlaybackFilePicker() {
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
        fun beginExport(name: String?, mime: String?, bytes: Long): String = sink.begin(name, mime, bytes)

        @JavascriptInterface
        fun appendExport(id: String?, data: String?): Boolean = sink.append(id, data)

        @JavascriptInterface
        fun finishExport(id: String?, commit: Boolean): Boolean = sink.finish(id, commit)

        @JavascriptInterface
        fun setAsDeviceRingtoneBase64(b64: String?, title: String?): Boolean {
            return try {
                if (b64 == null || b64.length > 16777216 || title == null || title.length > 160) return false
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val out = File(getExternalFilesDir(Environment.DIRECTORY_RINGTONES), "${File(title).name}.mp3")
                FileOutputStream(out).use { it.write(bytes) }
                RingtoneManager.setActualDefaultRingtoneUri(
                    this@MainActivity,
                    RingtoneManager.TYPE_RINGTONE,
                    Uri.fromFile(out)
                )
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun searchYouTubeNativeJson(query: String?): String =
            YouTubeGatewayClient.searchYouTubeJson(query.orEmpty())

        @JavascriptInterface
        fun resolveYouTubeAudioStreamJson(videoId: String?): String =
            YouTubeGatewayClient.resolveYouTubeAudioStreamJson(videoId.orEmpty())

        @JavascriptInterface
        fun searchYouTubeAsync(query: String?, callbackId: String?) {
            bgExecutor.submit {
                val json = YouTubeGatewayClient.searchYouTubeJson(query.orEmpty())
                val b64 = Base64.encodeToString(json.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onNativeYtSearchDone){window.__onNativeYtSearchDone(" +
                    "${JSONObject.quote(callbackId.orEmpty())},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        /** Pipeline B: Resolves ad-free audio stream via Piped/Invidious/InnerTube and starts ArmacoPlaybackService. */
        @JavascriptInterface
        fun streamYouTubeAudioAsync(videoId: String?, title: String?, author: String?, callbackId: String?) {
            bgExecutor.submit {
                val cleanId = MediaLink.extractVideoId(videoId)
                val result = JSONObject()
                if (cleanId == null) {
                    result.put("ok", false).put("error", "Invalid YouTube video ID.")
                } else {
                    val resolved = YouTubeGatewayClient.resolveAudioStream(cleanId)
                    if (resolved == null) {
                        result.put("ok", false).put(
                            "error",
                            "Ad-free audio gateways could not fetch this track right now. Tap 👁 Preview or ⤓ MP3 instead."
                        )
                    } else {
                        val finalTitle = title?.takeIf { it.isNotBlank() && !it.startsWith("YouTube Video (") } ?: resolved.title
                        val finalAuthor = author?.takeIf { it.isNotBlank() && it != "Direct YouTube Link" } ?: resolved.author
                        val requestId = ArmacoPlaybackService.openTrack(
                            this@MainActivity,
                            Uri.parse(resolved.streamUrl),
                            finalTitle,
                            finalAuthor,
                            null,
                            1f,
                            resolved.userAgent
                        )
                        result.put("ok", requestId > 0)
                            .put("requestId", requestId)
                            .put("title", finalTitle)
                            .put("author", finalAuthor)
                            .put("gateway", resolved.gatewayName)
                    }
                }
                val b64 = Base64.encodeToString(result.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                val js = "if(window.__onNativeYtStreamDone){window.__onNativeYtStreamDone(" +
                    "${JSONObject.quote(callbackId.orEmpty())},${JSONObject.quote(b64)});}"
                webView?.post { webView?.evaluateJavascript(js, null) }
            }
        }

        @JavascriptInterface
        fun hasDeviceAudioPermission(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        @JavascriptInterface
        fun requestDeviceAudioPermission() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestPermissions(
                        arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS),
                        REQUEST_AUDIO_PERM
                    )
                }
            }
        }

        @JavascriptInterface
        fun getDownloadFolderLabel(): String = "Downloads/TigerBeatsStudio"

        @JavascriptInterface
        fun chooseDownloadFolder() {}

        @JavascriptInterface
        fun resetDownloadFolder() {}

        @JavascriptInterface
        fun getCacheBytes(): Long = dirSizeBytes(cacheDir)

        @JavascriptInterface
        fun clearAppCache(): Boolean {
            clearDirSafely(cacheDir)
            return true
        }

        @JavascriptInterface
        fun createV7LibraryBackup(json: String?): Boolean {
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
            getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).getBoolean("seen_tour", false)

        @JavascriptInterface
        fun markFirstRunTourSeen() {
            getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).edit().putBoolean("seen_tour", true).apply()
        }

        @JavascriptInterface
        fun getFirebaseGoogleUser(): String = "{\"signedIn\":false}"

        @JavascriptInterface
        fun signInWithGoogle() {
            runOnUiThread {
                openCustomTabUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F")
            }
        }

        @JavascriptInterface
        fun signOutGoogle() {}

        @JavascriptInterface
        fun requestMakeItHitAdvice(payloadJson: String?) {}

        @JavascriptInterface
        fun getConnectedHeadphoneType(): String {
            try {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null) {
                    for (dev in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                        when (dev.type) {
                            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> return "bluetooth"
                            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                            AudioDeviceInfo.TYPE_WIRED_HEADSET,
                            AudioDeviceInfo.TYPE_USB_HEADSET -> return "wired"
                        }
                    }
                }
            } catch (_: Exception) {}
            return "speaker"
        }

        @JavascriptInterface
        fun setHardwareDolbyProfile(enabled: Boolean) {
            setListeningProfile(if (enabled) "dolby_cinema" else "original", 0)
        }

        @JavascriptInterface
        fun setHardwareDolbyProfile(bass: Int, treble: Int, spatial: Int, enabled: Boolean) {
            setListeningProfile(if (enabled) "dolby_cinema" else "original", 0)
        }

        @JavascriptInterface
        fun stopDeviceSongPlayback(expectedUri: String?, expectedRequestId: Int): Boolean =
            sendPlaybackCommand(
                Intent(ArmacoPlaybackService.ACTION_STOP_CLEAR)
                    .putExtra("expected_uri", expectedUri)
                    .putExtra("expected_request_id", expectedRequestId)
            )

        @JavascriptInterface
        fun requestPinHomeWidget() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val awm = getSystemService(AppWidgetManager::class.java)
                val provider = ComponentName(this@MainActivity, TigerBeatsStudioWidgetProvider::class.java)
                if (awm != null && awm.isRequestPinAppWidgetSupported) {
                    val pinnedIntent = Intent(this@MainActivity, MainActivity::class.java)
                    val successCallback = PendingIntent.getActivity(
                        this@MainActivity, 0, pinnedIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    awm.requestPinAppWidget(provider, null, successCallback)
                }
            }
        }
    }

    companion object {
        private const val REQUEST_MIC_PERM = 101
        private const val REQUEST_FILE_CHOOSER = 102
        private const val REQUEST_PLAYBACK_FILE = 103
        private const val REQUEST_RESTORE_BACKUP = 104
        private const val REQUEST_PICK_CONVERSION_MEDIA = 4101
        private const val REQUEST_AUDIO_PERM = 4102
        private const val THEME_PREFS = "tigerbeats_theme_prefs"
        private const val STUDIO_PAGE = "https://appassets.androidplatform.net/assets/index.html"

        private fun trustedPage(value: String?): Boolean =
            value != null && STUDIO_PAGE == value.split(Regex("[?#]"), limit = 2)[0]

        private fun contentUri(value: String?): Boolean =
            value != null && value.length <= 4096 && Uri.parse(value).scheme == "content"
    }
}
