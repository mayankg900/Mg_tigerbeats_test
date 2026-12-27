package com.example

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.rounded.NoEncryption
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

private val GhostColorScheme = darkColorScheme(
    primary = Color(0xFFC084FC),
    onPrimary = Color(0xFF1A0630),
    primaryContainer = Color(0xFF3B1A63),
    onPrimaryContainer = Color(0xFFF3E8FF),
    secondary = Color(0xFF38BDF8),
    tertiary = Color(0xFF34D399),
    error = Color(0xFFFB7185),
    background = Color(0xFF07050E),
    surface = Color(0xFF110D1E),
    surfaceVariant = Color(0xFF1C1630),
    onBackground = Color(0xFFF5F3FF),
    onSurface = Color(0xFFF5F3FF),
    onSurfaceVariant = Color(0xFFA79BC2),
    outline = Color(0xFF332752)
)

/**
 * Ephemeral in-memory tab model. Never written to SharedPreferences, Room, or disk.
 */
private class GhostTab(
    val id: String = UUID.randomUUID().toString(),
    initialUrl: String = ""
) {
    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf("New Private Tab")
    var progress by mutableIntStateOf(0)
    var isLoading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var certificate by mutableStateOf<SslCertificate?>(null)
    var webView: WebView? = null
}

/**
 * Isolated zero-footprint Private Browser ("Ghost Vault") running in its own `:private_browser`
 * OS process with a dedicated WebView data directory (`tb_ghost_vault`).
 *
 * Guarantees:
 * - Zero cookies, history, localStorage, IndexedDB, or cache shared with normal Browser/YouTube.
 * - `FLAG_SECURE` screenshot & recents-thumbnail blocking enabled by default.
 * - `excludeFromRecents="true"` and forensic disk shredding on Burn, Panic Exit, and onDestroy.
 * - Built-in Complete ad/tracker shield (in-memory only), HTTPS-Only, tracking-param stripping,
 *   WebRTC leak guard, per-session anti-fingerprinting, No-JS mode, Reader View, SSL Inspector,
 *   Find in Page, UA profiles, multi-tab RAM vault, and Auto-Burn timer.
 */
class PrivateBrowserActivity : ComponentActivity() {

    private val activeTabs = mutableStateListOf<GhostTab>()
    private var currentConfig = mutableStateOf(PrivateVaultConfig())
    private var lastActivityMs by mutableLongStateOf(System.currentTimeMillis())
    private var isVaultLocked by mutableStateOf(false)
    private var appliedProxyUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        // CRITICAL: Must run before ANY WebView or CookieManager access inside `:private_browser`.
        PrivateVaultManager.configureIsolatedDataDirectory()
        // Always start from a forensically clean vault directory.
        PrivateVaultManager.purgeVaultDiskDirectories(applicationContext)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        // Screenshot & Recents preview protection ON by default
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        // Strict RAM-only initial tab (strips tracking params even on incoming URL)
        val rawIncoming = intent?.getStringExtra(EXTRA_INITIAL_URL)?.trim().orEmpty()
        val startUrl = if (rawIncoming.startsWith("https://", ignoreCase = true) ||
            rawIncoming.startsWith("http://", ignoreCase = true)
        ) {
            val (httpsUrl, _) = PrivateVaultManager.upgradeToHttpsIfNeeded(rawIncoming, httpsOnly = true)
            PrivateVaultManager.stripTrackingParams(httpsUrl).first
        } else {
            ""
        }

        if (activeTabs.isEmpty()) {
            activeTabs.add(GhostTab(initialUrl = startUrl))
        }

        setContent {
            MaterialTheme(colorScheme = GhostColorScheme) {
                Box(modifier = Modifier.fillMaxSize()) {
                    GhostBrowserScreen(
                        tabs = activeTabs,
                        config = currentConfig.value,
                        onConfigChange = { next ->
                            val proxyChanged = next.customProxyUrl.trim() != appliedProxyUrl
                            currentConfig.value = next
                            if (next.screenshotGuard) {
                                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            } else {
                                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            }
                            if (proxyChanged) {
                                applyProxyOverride(next.customProxyUrl.trim())
                            }
                            applyConfigToAllWebViews(next)
                        },
                        onTouchActivity = { lastActivityMs = System.currentTimeMillis() },
                        onBurnSession = { closeAfterBurn, clearClipboard ->
                            isVaultLocked = false
                            burnAllAndShred(clearClipboard = clearClipboard)
                            if (closeAfterBurn) {
                                finishAndRemoveTask()
                            } else {
                                activeTabs.add(GhostTab(initialUrl = ""))
                            }
                        },
                        onPanicExit = {
                            isVaultLocked = false
                            burnAllAndShred(clearClipboard = true)
                            finishAndRemoveTask()
                        }
                    )
                    if (isVaultLocked && currentConfig.value.isPinLockEnabled) {
                        VaultPinLockOverlay(
                            expectedPin = currentConfig.value.vaultPin,
                            onUnlocked = { isVaultLocked = false },
                            onBurnAndExit = {
                                isVaultLocked = false
                                burnAllAndShred(clearClipboard = true)
                                finishAndRemoveTask()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val policy = currentConfig.value.autoBurnPolicy
        if (policy == AutoBurnPolicy.ON_BACKGROUND && !isChangingConfigurations) {
            burnAllAndShred(clearClipboard = false)
            finishAndRemoveTask()
            return
        }
        if (currentConfig.value.isPinLockEnabled && !isChangingConfigurations) {
            isVaultLocked = true
        }
    }

    override fun onResume() {
        super.onResume()
        val policy = currentConfig.value.autoBurnPolicy
        if (policy.timeoutMs > 0L && (System.currentTimeMillis() - lastActivityMs) > policy.timeoutMs) {
            burnAllAndShred(clearClipboard = false)
            activeTabs.add(GhostTab(initialUrl = ""))
            Toast.makeText(this, "Session auto-burned after inactivity.", Toast.LENGTH_SHORT).show()
        }
        lastActivityMs = System.currentTimeMillis()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            burnAllAndShred(clearClipboard = false)
        }
        super.onDestroy()
    }

    private fun applyConfigToAllWebViews(cfg: PrivateVaultConfig) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        cm?.setAcceptCookie(!cfg.blockAllCookies)
        for (tab in activeTabs) {
            tab.webView?.let { wv ->
                cm?.setAcceptThirdPartyCookies(wv, !cfg.blockAllCookies && !cfg.blockThirdPartyCookies)
                configureWebSettings(wv, cfg)
            }
        }
    }

    private fun applyProxyOverride(rawProxy: String) {
        val clean = rawProxy.trim()
        val supported = runCatching {
            androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)
        }.getOrDefault(false)
        if (!supported) {
            if (clean.isNotEmpty()) {
                Toast.makeText(this, "Proxy override is not supported by this device's WebView.", Toast.LENGTH_LONG).show()
            }
            return
        }
        val executor = java.util.concurrent.Executor { r -> runOnUiThread(r) }
        runCatching {
            val controller = androidx.webkit.ProxyController.getInstance()
            if (clean.isEmpty()) {
                appliedProxyUrl = ""
                controller.clearProxyOverride(executor) {
                    Toast.makeText(this, "Custom proxy cleared.", Toast.LENGTH_SHORT).show()
                }
            } else {
                val cfg = androidx.webkit.ProxyConfig.Builder()
                    .addProxyRule(clean)
                    .build()
                appliedProxyUrl = clean
                controller.setProxyOverride(cfg, executor) {
                    Toast.makeText(this, "Private proxy applied: $clean", Toast.LENGTH_SHORT).show()
                }
            }
        }.onFailure { err ->
            Toast.makeText(this, "Invalid proxy URL: ${err.message ?: "check format"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun burnAllAndShred(clearClipboard: Boolean) {
        val views = activeTabs.mapNotNull { it.webView }
        activeTabs.clear()
        if (appliedProxyUrl.isNotEmpty()) {
            applyProxyOverride("")
        }
        PrivateVaultManager.shredAllTraces(applicationContext, views, clearClipboard = clearClipboard)
        for (wv in views) {
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_URL = "extra_private_initial_url"

        fun launch(context: Context, initialUrl: String? = null) {
            val intent = Intent(context, PrivateBrowserActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (!initialUrl.isNullOrBlank() && initialUrl.length <= 1024) {
                    putExtra(EXTRA_INITIAL_URL, initialUrl.trim())
                }
            }
            context.startActivity(intent)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun configureWebSettings(webView: WebView, config: PrivateVaultConfig) {
    webView.settings.apply {
        javaScriptEnabled = !config.blockJavaScript
        domStorageEnabled = false // Strict zero-footprint: no persistent DOM localStorage
        @Suppress("DEPRECATION")
        databaseEnabled = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        loadsImagesAutomatically = !config.blockImages
        useWideViewPort = true
        loadWithOverviewMode = true
        offscreenPreRaster = false
        mediaPlaybackRequiresUserGesture = true
        allowFileAccess = false
        allowContentAccess = false
        setGeolocationEnabled(false)
        @Suppress("DEPRECATION")
        saveFormData = false
        @Suppress("DEPRECATION")
        savePassword = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        mixedContentMode = if (config.httpsOnly) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            safeBrowsingEnabled = true
        }
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        val profileUa = config.uaProfile.userAgent
        userAgentString = profileUa ?: userAgentString
            .orEmpty()
            .replace("; wv)", ")")
            .replace("Version/4.0 ", "")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GhostBrowserScreen(
    tabs: MutableList<GhostTab>,
    config: PrivateVaultConfig,
    onConfigChange: (PrivateVaultConfig) -> Unit,
    onTouchActivity: () -> Unit,
    onBurnSession: (closeAfter: Boolean, clearClipboard: Boolean) -> Unit,
    onPanicExit: () -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var activeIndex by remember { mutableIntStateOf(0) }
    val safeIndex = activeIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    val activeTab = tabs.getOrNull(safeIndex)

    var stats by remember { mutableStateOf(PrivateSessionStats()) }
    var addressInput by remember(activeTab?.id, activeTab?.url) {
        mutableStateOf(activeTab?.url.orEmpty())
    }
    var isAddressFocused by remember { mutableStateOf(false) }

    var showShieldSheet by remember { mutableStateOf(false) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showCertDialog by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var showReaderDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showBurnFlash by remember { mutableStateOf(false) }
    var pendingHttpWarningUrl by remember { mutableStateOf<String?>(null) }
    var allowHttpOnceHost by remember { mutableStateOf<String?>(null) }
    var showBurnConfirmDialog by remember { mutableStateOf(false) }

    // Keep activeIndex in bounds whenever tabs are burned/closed
    LaunchedEffect(tabs.size) {
        if (activeIndex >= tabs.size) activeIndex = (tabs.size - 1).coerceAtLeast(0)
    }

    fun navigate(tab: GhostTab, rawInput: String) {
        onTouchActivity()
        val resolved = PrivateVaultManager.resolveUserInput(rawInput, config.searchEngine)
        val (httpsUrl, upgraded) = if (allowHttpOnceHost != null &&
            Uri.parse(resolved).host.equals(allowHttpOnceHost, ignoreCase = true)
        ) {
            allowHttpOnceHost = null
            resolved to false
        } else {
            PrivateVaultManager.upgradeToHttpsIfNeeded(resolved, config.httpsOnly)
        }
        val (cleanUrl, stripped) = if (config.stripTrackingParams) {
            PrivateVaultManager.stripTrackingParams(httpsUrl)
        } else {
            httpsUrl to 0
        }
        if (config.blockPrivateLanIps && PrivateVaultManager.isPrivateOrLocalHost(cleanUrl)) {
            stats = stats.copy(blockedRedirects = stats.blockedRedirects + 1)
            Toast.makeText(context, "Blocked private/LAN address for security.", Toast.LENGTH_SHORT).show()
            return
        }
        if (upgraded || stripped > 0) {
            stats = stats.copy(
                upgradedHttps = stats.upgradedHttps + if (upgraded) 1 else 0,
                strippedParams = stats.strippedParams + stripped
            )
        }
        tab.url = cleanUrl
        tab.webView?.loadUrl(cleanUrl, PrivateVaultManager.privacyHeaders())
        focusManager.clearFocus()
    }

    fun triggerBurn(closeAfter: Boolean, clearClipboard: Boolean) {
        scope.launch {
            showBurnFlash = true
            stats = PrivateSessionStats()
            delay(380L)
            onBurnSession(closeAfter, clearClipboard)
            activeIndex = 0
            delay(260L)
            showBurnFlash = false
            if (!closeAfter) {
                Toast.makeText(context, "Vault burned · Zero footprint remaining", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Hardware back navigation
    BackHandler(enabled = true) {
        when {
            showShieldSheet -> showShieldSheet = false
            showTabsSheet -> showTabsSheet = false
            showFindBar -> {
                showFindBar = false
                findQuery = ""
                activeTab?.webView?.clearMatches()
            }
            activeTab?.canGoBack == true -> activeTab.webView?.goBack()
            activeTab != null && activeTab.url.isNotEmpty() -> {
                activeTab.url = ""
                activeTab.title = "New Private Tab"
                activeTab.certificate = null
                activeTab.webView?.loadUrl("about:blank")
            }
            else -> onPanicExit()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GhostColorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // === TOP ZERO-FOOTPRINT ADDRESS BAR ===
            Surface(
                color = GhostColorScheme.surface,
                tonalElevation = 4.dp,
                shadowElevation = 6.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Ghost Badge / Shield Menu
                        IconButton(
                            onClick = { showShieldSheet = true },
                            modifier = Modifier.testTag("private_shield_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(GhostColorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VisibilityOff,
                                    contentDescription = "Private Vault Shield Controls",
                                    tint = GhostColorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        // Address & Search Pill
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = GhostColorScheme.surfaceVariant,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isAddressFocused) GhostColorScheme.primary else GhostColorScheme.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                // SSL / Lock inspector icon
                                val isHttps = activeTab?.url?.startsWith("https://", ignoreCase = true) == true
                                Icon(
                                    imageVector = if (isHttps || activeTab?.url.isNullOrEmpty()) {
                                        Icons.Rounded.Lock
                                    } else {
                                        Icons.Rounded.LockOpen
                                    },
                                    contentDescription = "Inspect TLS Certificate",
                                    tint = when {
                                        activeTab?.url.isNullOrEmpty() -> GhostColorScheme.primary
                                        isHttps -> GhostColorScheme.tertiary
                                        else -> GhostColorScheme.error
                                    },
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable(enabled = !activeTab?.url.isNullOrEmpty()) {
                                            showCertDialog = true
                                        }
                                )

                                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (addressInput.isEmpty() && !isAddressFocused) {
                                        Text(
                                            text = "Search ${config.searchEngine.label} or enter URL",
                                            color = GhostColorScheme.onSurfaceVariant,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = if (isAddressFocused) addressInput else {
                                            val tabUrl = activeTab?.url.orEmpty()
                                            if (tabUrl.isEmpty()) "" else PrivateVaultManager.displayHost(tabUrl)
                                        },
                                        onValueChange = { addressInput = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = GhostColorScheme.onSurface,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        cursorBrush = SolidColor(GhostColorScheme.primary),
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Uri,
                                            imeAction = ImeAction.Go
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onGo = { activeTab?.let { navigate(it, addressInput) } }
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onFocusChanged { focus ->
                                                isAddressFocused = focus.isFocused
                                                if (focus.isFocused) {
                                                    addressInput = activeTab?.url.orEmpty()
                                                }
                                            }
                                            .testTag("private_address_input")
                                    )
                                }

                                if (isAddressFocused && addressInput.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Clear address",
                                        tint = GhostColorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clickable { addressInput = "" }
                                    )
                                } else if (!activeTab?.url.isNullOrEmpty()) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Reload page",
                                        tint = GhostColorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clickable { activeTab.webView?.reload() }
                                    )
                                }
                            }
                        }

                        // One-Tap Burn / Shred Button
                        IconButton(
                            onClick = { showBurnConfirmDialog = true },
                            modifier = Modifier.testTag("private_burn_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LocalFireDepartment,
                                contentDescription = "Burn session and erase all data",
                                tint = GhostColorScheme.error,
                                modifier = Modifier.size(23.dp)
                            )
                        }
                    }

                    // Live Threat Counter Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(GhostColorScheme.background.copy(alpha = 0.6f))
                            .padding(horizontal = 12.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "ZERO FOOTPRINT · NO HISTORY · ISOLATED VAULT",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = GhostColorScheme.primary
                        )
                        val totalMitigated = stats.blockedRequests + stats.strippedParams + stats.upgradedHttps
                        Text(
                            text = if (totalMitigated > 0) "🛡 $totalMitigated blocked" else "🛡 Armed",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            ),
                            color = GhostColorScheme.tertiary
                        )
                    }

                    if (activeTab?.isLoading == true) {
                        LinearProgressIndicator(
                            progress = { (activeTab.progress.coerceIn(5, 100)) / 100f },
                            color = GhostColorScheme.primary,
                            trackColor = GhostColorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp)
                        )
                    }
                }
            }

            // Optional Find-in-Page bar
            AnimatedVisibility(visible = showFindBar) {
                Surface(color = GhostColorScheme.surfaceVariant, tonalElevation = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.FindInPage, contentDescription = null, tint = GhostColorScheme.primary)
                        BasicTextField(
                            value = findQuery,
                            onValueChange = { q ->
                                findQuery = q
                                activeTab?.webView?.findAllAsync(q)
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = GhostColorScheme.onSurface, fontSize = 14.sp),
                            cursorBrush = SolidColor(GhostColorScheme.primary),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { activeTab?.webView?.findNext(false) }) { Text("Prev") }
                        TextButton(onClick = { activeTab?.webView?.findNext(true) }) { Text("Next") }
                        IconButton(onClick = {
                            showFindBar = false
                            findQuery = ""
                            activeTab?.webView?.clearMatches()
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close find")
                        }
                    }
                }
            }

            // === MAIN CONTENT AREA (START VAULT OR ISOLATED WEBVIEW) ===
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (activeTab != null) {
                    if (activeTab.url.isEmpty()) {
                        GhostStartVaultPage(
                            config = config,
                            stats = stats,
                            onSelectSite = { url -> navigate(activeTab, url) },
                            onOpenShield = { showShieldSheet = true },
                            onChangeEngine = { engine -> onConfigChange(config.copy(searchEngine = engine)) }
                        )
                    } else {
                        IsolatedGhostWebView(
                            tab = activeTab,
                            config = config,
                            sessionNoiseSeed = stats.sessionNoiseSeed,
                            onBlockedRequest = { stats = stats.copy(blockedRequests = stats.blockedRequests + 1) },
                            onStrippedParams = { n -> stats = stats.copy(strippedParams = stats.strippedParams + n) },
                            onUpgradedHttps = { stats = stats.copy(upgradedHttps = stats.upgradedHttps + 1) },
                            onBlockedRedirect = { stats = stats.copy(blockedRedirects = stats.blockedRedirects + 1) },
                            onHttpBlockedWarning = { url -> pendingHttpWarningUrl = url },
                            onTouchActivity = onTouchActivity
                        )
                    }
                }
            }

            // === BOTTOM PRIVACY TOOLBAR ===
            Surface(
                color = GhostColorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    IconButton(
                        enabled = activeTab?.canGoBack == true,
                        onClick = { activeTab?.webView?.goBack() },
                        modifier = Modifier.testTag("private_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = if (activeTab?.canGoBack == true) GhostColorScheme.onSurface else GhostColorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                    IconButton(
                        enabled = activeTab?.canGoForward == true,
                        onClick = { activeTab?.webView?.goForward() },
                        modifier = Modifier.testTag("private_forward_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Forward",
                            tint = if (activeTab?.canGoForward == true) GhostColorScheme.onSurface else GhostColorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                    IconButton(
                        onClick = {
                            activeTab?.let {
                                it.url = ""
                                it.title = "New Private Tab"
                                it.certificate = null
                                it.webView?.loadUrl("about:blank")
                            }
                        },
                        modifier = Modifier.testTag("private_home_button")
                    ) {
                        Icon(Icons.Rounded.Home, contentDescription = "Private Vault Home", tint = GhostColorScheme.primary)
                    }
                    IconButton(
                        enabled = !activeTab?.url.isNullOrEmpty(),
                        onClick = {
                            activeTab?.webView?.evaluateJavascript(PrivateVaultManager.READER_EXTRACT_JS) { raw ->
                                runCatching {
                                    val decoded = JSONObject("{\"v\":$raw}").optString("v")
                                    val obj = JSONObject(decoded)
                                    showReaderDialog = obj.optString("title", "Reader View") to obj.optString("text", "")
                                }.onFailure {
                                    Toast.makeText(context, "Reader View unavailable on this page.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.testTag("private_reader_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Article,
                            contentDescription = "Reader Mode",
                            tint = if (!activeTab?.url.isNullOrEmpty()) GhostColorScheme.secondary else GhostColorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                    IconButton(
                        onClick = { showTabsSheet = true },
                        modifier = Modifier.testTag("private_tabs_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(GhostColorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabs.size.toString(),
                                color = GhostColorScheme.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                    IconButton(
                        onClick = { showShieldSheet = true },
                        modifier = Modifier.testTag("private_controls_button")
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Privacy Settings", tint = GhostColorScheme.onSurface)
                    }
                }
            }
        }

        // Animated "VAULT BURNED" flash overlay
        AnimatedVisibility(
            visible = showBurnFlash,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(GhostColorScheme.background.copy(alpha = 0.96f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.LocalFireDepartment,
                        contentDescription = null,
                        tint = GhostColorScheme.error,
                        modifier = Modifier.size(64.dp)
                    )
                    Text(
                        text = "SHREDDING VAULT…",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                        color = GhostColorScheme.onSurface
                    )
                    Text(
                        text = "Erasing cookies, storage, cache & RAM tabs",
                        style = MaterialTheme.typography.bodyMedium,
                        color = GhostColorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    // === SHIELD CONTROLS BOTTOM SHEET ===
    if (showShieldSheet) {
        GhostShieldSheet(
            config = config,
            stats = stats,
            hasActivePage = !activeTab?.url.isNullOrEmpty(),
            onDismiss = { showShieldSheet = false },
            onConfigChange = onConfigChange,
            onOpenFind = {
                showShieldSheet = false
                showFindBar = true
            },
            onCopyCleanUrl = {
                val clean = activeTab?.url?.let { PrivateVaultManager.stripTrackingParams(it).first }.orEmpty()
                if (clean.isNotEmpty()) {
                    val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clip?.setPrimaryClip(ClipData.newPlainText("Clean URL", clean))
                    Toast.makeText(context, "Tracking-free URL copied.", Toast.LENGTH_SHORT).show()
                }
                showShieldSheet = false
            },
            onBurnNow = {
                showShieldSheet = false
                triggerBurn(closeAfter = false, clearClipboard = true)
            },
            onPanicExit = {
                showShieldSheet = false
                onPanicExit()
            }
        )
    }

    // === IN-MEMORY TABS SHEET ===
    if (showTabsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTabsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = GhostColorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = GhostColorScheme.outline) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Private Tabs (RAM Only · ${tabs.size})",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = GhostColorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                showTabsSheet = false
                                triggerBurn(closeAfter = false, clearClipboard = false)
                            }
                        ) { Text("Burn All", color = GhostColorScheme.error) }
                        Button(
                            onClick = {
                                tabs.add(GhostTab(initialUrl = ""))
                                activeIndex = tabs.lastIndex
                                showTabsSheet = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = GhostColorScheme.primary)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New")
                        }
                    }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(tabs, key = { it.id }) { tab ->
                        val isSelected = tabs.getOrNull(safeIndex)?.id == tab.id
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) GhostColorScheme.primaryContainer else GhostColorScheme.surfaceVariant
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) GhostColorScheme.primary else GhostColorScheme.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    activeIndex = tabs.indexOfFirst { it.id == tab.id }.coerceAtLeast(0)
                                    showTabsSheet = false
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.Tab, contentDescription = null, tint = GhostColorScheme.primary)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tab.title.ifBlank { "New Private Tab" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GhostColorScheme.onSurface,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.5.sp
                                    )
                                    Text(
                                        text = if (tab.url.isEmpty()) "Vault Start Page" else PrivateVaultManager.displayHost(tab.url),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GhostColorScheme.onSurfaceVariant,
                                        fontSize = 11.5.sp
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val idx = tabs.indexOfFirst { it.id == tab.id }
                                        if (idx >= 0) {
                                            tab.webView?.let { wv ->
                                                runCatching {
                                                    wv.stopLoading()
                                                    wv.clearHistory()
                                                    wv.clearCache(true)
                                                    (wv.parent as? ViewGroup)?.removeView(wv)
                                                    wv.destroy()
                                                }
                                            }
                                            tabs.removeAt(idx)
                                            if (tabs.isEmpty()) {
                                                tabs.add(GhostTab(initialUrl = ""))
                                                activeIndex = 0
                                            } else {
                                                activeIndex = activeIndex.coerceIn(0, tabs.lastIndex)
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Close tab", tint = GhostColorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // === BURN CONFIRMATION DIALOG ===
    if (showBurnConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showBurnConfirmDialog = false },
            containerColor = GhostColorScheme.surface,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.DeleteForever, contentDescription = null, tint = GhostColorScheme.error)
                    Text("Burn Private Vault?", color = GhostColorScheme.onSurface, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Text(
                    "Instantly deletes all open private tabs, cookies, site storage, cache, SSL data, and clipboard from memory and disk.",
                    color = GhostColorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBurnConfirmDialog = false
                        triggerBurn(closeAfter = false, clearClipboard = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GhostColorScheme.error)
                ) { Text("Burn & Stay", color = Color.White, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showBurnConfirmDialog = false }) { Text("Cancel") }
                    TextButton(onClick = {
                        showBurnConfirmDialog = false
                        triggerBurn(closeAfter = true, clearClipboard = true)
                    }) { Text("Burn & Exit", color = GhostColorScheme.error) }
                }
            }
        )
    }

    // === HTTPS-ONLY WARNING DIALOG ===
    pendingHttpWarningUrl?.let { blockedHttpUrl ->
        AlertDialog(
            onDismissRequest = { pendingHttpWarningUrl = null },
            containerColor = GhostColorScheme.surface,
            title = {
                Text("Insecure HTTP Blocked", color = GhostColorScheme.error, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "HTTPS-Only mode blocked an unencrypted connection to:\n$blockedHttpUrl\n\nContinue only if you trust this site.",
                    color = GhostColorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingHttpWarningUrl = null
                    allowHttpOnceHost = Uri.parse(blockedHttpUrl).host
                    activeTab?.let { navigate(it, blockedHttpUrl) }
                }) { Text("Load Once", color = GhostColorScheme.error) }
            },
            dismissButton = {
                Button(onClick = { pendingHttpWarningUrl = null }) { Text("Stay Safe") }
            }
        )
    }

    // === SSL CERTIFICATE INSPECTOR DIALOG ===
    if (showCertDialog) {
        val cert = activeTab?.certificate
        val df = remember { SimpleDateFormat("dd MMM yyyy", Locale.US) }
        AlertDialog(
            onDismissRequest = { showCertDialog = false },
            containerColor = GhostColorScheme.surface,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (cert != null) Icons.Rounded.Security else Icons.Rounded.NoEncryption,
                        contentDescription = null,
                        tint = if (cert != null) GhostColorScheme.tertiary else GhostColorScheme.error
                    )
                    Text("Connection Security", color = GhostColorScheme.onSurface, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = PrivateVaultManager.displayHost(activeTab?.url.orEmpty()),
                        color = GhostColorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    if (cert != null) {
                        Text("Issued To: ${cert.issuedTo?.cName.orEmpty().ifBlank { "Verified Host" }}", color = GhostColorScheme.onSurface, fontSize = 12.5.sp)
                        Text("Issued By: ${cert.issuedBy?.cName.orEmpty().ifBlank { cert.issuedBy?.oName.orEmpty() }}", color = GhostColorScheme.onSurfaceVariant, fontSize = 12.5.sp)
                        Text("Valid: ${cert.validNotBeforeDate?.let { df.format(it) } ?: "?"} → ${cert.validNotAfterDate?.let { df.format(it) } ?: "?"}", color = GhostColorScheme.onSurfaceVariant, fontSize = 12.sp)
                    } else {
                        Text("No verified TLS certificate is active for this page.", color = GhostColorScheme.error, fontSize = 12.5.sp)
                    }
                    HorizontalDivider(color = GhostColorScheme.outline, modifier = Modifier.padding(vertical = 4.dp))
                    Text("• Storage: Isolated (:private_browser process)", color = GhostColorScheme.tertiary, fontSize = 11.5.sp)
                    Text("• History & Cache: Disabled (RAM Only)", color = GhostColorScheme.tertiary, fontSize = 11.5.sp)
                    Text("• Screenshots: ${if (config.screenshotGuard) "Blocked (FLAG_SECURE)" else "Allowed"}", color = GhostColorScheme.onSurfaceVariant, fontSize = 11.5.sp)
                }
            },
            confirmButton = {
                Button(onClick = { showCertDialog = false }) { Text("Done") }
            }
        )
    }

    // === READER MODE DIALOG ===
    showReaderDialog?.let { (title, body) ->
        AlertDialog(
            onDismissRequest = { showReaderDialog = null },
            containerColor = GhostColorScheme.surface,
            title = {
                Text(title.ifBlank { "Reader View" }, maxLines = 2, overflow = TextOverflow.Ellipsis, color = GhostColorScheme.onSurface)
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(body, color = GhostColorScheme.onSurface.copy(alpha = 0.9f), fontSize = 14.sp, lineHeight = 21.sp)
                }
            },
            confirmButton = {
                Button(onClick = { showReaderDialog = null }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun GhostStartVaultPage(
    config: PrivateVaultConfig,
    stats: PrivateSessionStats,
    onSelectSite: (String) -> Unit,
    onOpenShield: () -> Unit,
    onChangeEngine: (PrivateSearchEngine) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF150B2E), GhostColorScheme.background)
                )
            )
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(GhostColorScheme.primary.copy(alpha = 0.35f), GhostColorScheme.primaryContainer)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.VisibilityOff,
                contentDescription = "Private Vault",
                tint = GhostColorScheme.primary,
                modifier = Modifier.size(38.dp)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Ghost Private Vault",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black),
                color = GhostColorScheme.onSurface
            )
            Text(
                text = "Zero history · Zero saved cookies · Isolated OS process · Auto-shredded on close",
                style = MaterialTheme.typography.bodySmall,
                color = GhostColorScheme.onSurfaceVariant
            )
        }

        // Security Pill Row
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val pills = listOf(
                "HTTPS-Only" to config.httpsOnly,
                "WebRTC Guard" to config.blockWebRtc,
                "No-Screenshot" to config.screenshotGuard,
                "Anti-Fingerprint" to config.antiFingerprint,
                "Ad Shield" to config.adAndTrackerShield
            )
            items(pills) { (label, active) ->
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = if (active) GhostColorScheme.tertiary.copy(alpha = 0.16f) else GhostColorScheme.surfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (active) GhostColorScheme.tertiary.copy(alpha = 0.55f) else GhostColorScheme.outline
                    ),
                    modifier = Modifier.clickable { onOpenShield() }
                ) {
                    Text(
                        text = if (active) "● $label" else "○ $label",
                        color = if (active) GhostColorScheme.tertiary else GhostColorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // Private Search Engine Switcher
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PrivateSearchEngine.entries) { engine ->
                val selected = config.searchEngine == engine
                FilterChip(
                    selected = selected,
                    onClick = { onChangeEngine(engine) },
                    label = { Text(engine.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = GhostColorScheme.primaryContainer,
                        selectedLabelColor = GhostColorScheme.primary
                    ),
                    modifier = Modifier.height(40.dp)
                )
            }
        }

        // Quick Privacy-Safe Shortcuts
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            items(PrivateVaultManager.quickSites) { site ->
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = GhostColorScheme.surface),
                    border = BorderStroke(1.dp, GhostColorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectSite(site.url) }
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = site.label,
                            color = GhostColorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            maxLines = 1
                        )
                        Text(
                            text = site.subtitle,
                            color = GhostColorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (stats.blockedRequests + stats.strippedParams + stats.upgradedHttps > 0) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = GhostColorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Session Shield: ${stats.blockedRequests} ads/trackers blocked · ${stats.strippedParams} params stripped · ${stats.upgradedHttps} HTTPS upgrades",
                    color = GhostColorScheme.tertiary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun IsolatedGhostWebView(
    tab: GhostTab,
    config: PrivateVaultConfig,
    sessionNoiseSeed: Int,
    onBlockedRequest: () -> Unit,
    onStrippedParams: (Int) -> Unit,
    onUpgradedHttps: () -> Unit,
    onBlockedRedirect: () -> Unit,
    onHttpBlockedWarning: (String) -> Unit,
    onTouchActivity: () -> Unit
) {
    val context = LocalContext.current
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                val cm = runCatching { CookieManager.getInstance() }.getOrNull()
                cm?.setAcceptCookie(!config.blockAllCookies)
                cm?.setAcceptThirdPartyCookies(this, !config.blockAllCookies && !config.blockThirdPartyCookies)
                configureWebSettings(this, config)
                isHapticFeedbackEnabled = false

                setOnTouchListener { _, _ ->
                    onTouchActivity()
                    false
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        tab.progress = newProgress
                        tab.isLoading = newProgress in 1..99
                    }

                    override fun onReceivedTitle(view: WebView?, title: String?) {
                        if (!title.isNullOrBlank() && title != "about:blank") {
                            tab.title = title
                        }
                    }

                    // Strict Privacy: deny all geolocation, camera, mic, and DRM prompts automatically.
                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String?,
                        callback: GeolocationPermissions.Callback?
                    ) {
                        callback?.invoke(origin, false, false)
                    }

                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request?.deny()
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null
                        if (PrivateVaultManager.shouldBlockRequest(reqUrl, tab.url, config)) {
                            onBlockedRequest()
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                204,
                                "Blocked",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                        return null
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val raw = request?.url?.toString() ?: return true
                        val scheme = request.url?.scheme?.lowercase(Locale.ROOT).orEmpty()

                        if (scheme == "file" || scheme == "content" || scheme == "javascript" || scheme == "data") {
                            onBlockedRedirect()
                            return true
                        }
                        if (scheme != "http" && scheme != "https") {
                            // Stop websites from probing/launching installed apps (fingerprinting protection)
                            onBlockedRedirect()
                            return true
                        }
                        if (config.blockPrivateLanIps && PrivateVaultManager.isPrivateOrLocalHost(raw)) {
                            onBlockedRedirect()
                            return true
                        }
                        if (scheme == "http" && config.httpsOnly) {
                            onHttpBlockedWarning(raw)
                            return true
                        }
                        val (clean, stripped) = if (config.stripTrackingParams) {
                            PrivateVaultManager.stripTrackingParams(raw)
                        } else {
                            raw to 0
                        }
                        if (stripped > 0) {
                            onStrippedParams(stripped)
                            view?.loadUrl(clean, PrivateVaultManager.privacyHeaders())
                            return true
                        }
                        return false
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        val current = url.orEmpty()
                        if (current != "about:blank") {
                            tab.url = current
                            tab.isLoading = true
                            tab.certificate = view?.certificate
                            tab.canGoBack = view?.canGoBack() == true
                            tab.canGoForward = view?.canGoForward() == true
                        }
                        if (!config.blockJavaScript && view != null) {
                            view.evaluateJavascript(
                                PrivateVaultManager.buildHardeningJs(config, sessionNoiseSeed),
                                null
                            )
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        tab.isLoading = false
                        tab.progress = 100
                        tab.certificate = view?.certificate
                        tab.canGoBack = view?.canGoBack() == true
                        tab.canGoForward = view?.canGoForward() == true
                        if (!config.blockJavaScript && view != null) {
                            view.evaluateJavascript(
                                PrivateVaultManager.buildHardeningJs(config, sessionNoiseSeed),
                                null
                            )
                        }
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?
                    ) {
                        // Strict zero-compromise TLS: never bypass broken certificates.
                        handler?.cancel()
                    }

                    override fun onReceivedHttpAuthRequest(
                        view: WebView?,
                        handler: HttpAuthHandler?,
                        host: String?,
                        realm: String?
                    ) {
                        handler?.cancel()
                    }

                    override fun onSafeBrowsingHit(
                        view: WebView?,
                        request: WebResourceRequest?,
                        threatType: Int,
                        callback: SafeBrowsingResponse?
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            callback?.backToSafety(true)
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        return true
                    }
                }

                tab.webView = this
                if (tab.url.isNotEmpty()) {
                    val (u, up) = PrivateVaultManager.upgradeToHttpsIfNeeded(tab.url, config.httpsOnly)
                    if (up) onUpgradedHttps()
                    loadUrl(u, PrivateVaultManager.privacyHeaders())
                }
            }
        },
        update = { wv ->
            tab.webView = wv
        }
    )

    DisposableEffect(tab.id) {
        onDispose {
            // Keep view alive while switching tabs; only destroyed on tab close or burn.
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GhostShieldSheet(
    config: PrivateVaultConfig,
    stats: PrivateSessionStats,
    hasActivePage: Boolean,
    onDismiss: () -> Unit,
    onConfigChange: (PrivateVaultConfig) -> Unit,
    onOpenFind: () -> Unit,
    onCopyCleanUrl: () -> Unit,
    onBurnNow: () -> Unit,
    onPanicExit: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = GhostColorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = GhostColorScheme.outline) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.Shield, contentDescription = null, tint = GhostColorScheme.primary, modifier = Modifier.size(26.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Private Vault Shield", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black), color = GhostColorScheme.onSurface)
                    Text("Settings live in RAM only — never saved to disk", style = MaterialTheme.typography.labelSmall, color = GhostColorScheme.onSurfaceVariant)
                }
            }

            // Telemetry Summary
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = GhostColorScheme.surfaceVariant,
                border = BorderStroke(1.dp, GhostColorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StatCell("Blocked", stats.blockedRequests.toString(), GhostColorScheme.tertiary)
                    StatCell("Stripped", stats.strippedParams.toString(), GhostColorScheme.primary)
                    StatCell("HTTPS+", stats.upgradedHttps.toString(), GhostColorScheme.secondary)
                    StatCell("Redirects", stats.blockedRedirects.toString(), GhostColorScheme.error)
                }
            }

            // Quick Actions Row
            if (hasActivePage) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenFind, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Find", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onCopyCleanUrl, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Clean", fontSize = 12.sp)
                    }
                }
            }

            // Protection Toggles
            VaultToggleRow("Ad & Tracker Shield (Complete)", "Blocks ads, telemetry & popups in memory", config.adAndTrackerShield) {
                onConfigChange(config.copy(adAndTrackerShield = it))
            }
            VaultToggleRow("HTTPS-Only Enforcement", "Blocks unencrypted HTTP connections", config.httpsOnly) {
                onConfigChange(config.copy(httpsOnly = it))
            }
            VaultToggleRow("Anti-Fingerprinting & Canvas Noise", "Spoofs hardware specs & perturbs canvas hash", config.antiFingerprint) {
                onConfigChange(config.copy(antiFingerprint = it))
            }
            VaultToggleRow("WebRTC IP Leak Guard", "Prevents sites from reading local/public IPs", config.blockWebRtc) {
                onConfigChange(config.copy(blockWebRtc = it))
            }
            VaultToggleRow("Strip Tracking URL Params", "Removes utm_*, fbclid, gclid, si, pp", config.stripTrackingParams) {
                onConfigChange(config.copy(stripTrackingParams = it))
            }
            VaultToggleRow("Screenshot & Recents Guard", "Blocks screen capture & hides Recents preview", config.screenshotGuard) {
                onConfigChange(config.copy(screenshotGuard = it))
            }
            VaultToggleRow("Block Third-Party Cookies", "Isolates trackers between sites", config.blockThirdPartyCookies) {
                onConfigChange(config.copy(blockThirdPartyCookies = it))
            }
            VaultToggleRow("Block ALL Cookies (Ultra-Strict)", "Zero cookies accepted even first-party", config.blockAllCookies) {
                onConfigChange(config.copy(blockAllCookies = it))
            }
            VaultToggleRow("Block Local / LAN Probing", "Blocks localhost & RFC1918 private IPs", config.blockPrivateLanIps) {
                onConfigChange(config.copy(blockPrivateLanIps = it))
            }
            VaultToggleRow("No-JavaScript Mode (Max Security)", "Disables JS execution on untrusted pages", config.blockJavaScript) {
                onConfigChange(config.copy(blockJavaScript = it))
            }
            VaultToggleRow("Block Images (Stealth / Data Saver)", "Prevents image-pixel tracking beacons", config.blockImages) {
                onConfigChange(config.copy(blockImages = it))
            }

            // User-Agent Identity Spoofer
            Text("Identity / User-Agent Spoof", color = GhostColorScheme.primary, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PrivateUserAgentProfile.entries) { profile ->
                    FilterChip(
                        selected = config.uaProfile == profile,
                        onClick = { onConfigChange(config.copy(uaProfile = profile)) },
                        label = { Text(profile.label, fontSize = 11.5.sp) }
                    )
                }
            }

            // Auto-Burn Policy
            Text("Auto-Burn Timer", color = GhostColorScheme.primary, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(AutoBurnPolicy.entries) { policy ->
                    FilterChip(
                        selected = config.autoBurnPolicy == policy,
                        onClick = { onConfigChange(config.copy(autoBurnPolicy = policy)) },
                        label = { Text(policy.label, fontSize = 11.5.sp) }
                    )
                }
            }

            // Network Hardening: DNS-over-HTTPS preference
            Text("DNS-over-HTTPS (DoH) Preference", color = GhostColorScheme.primary, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PrivateDohProvider.entries) { provider ->
                    FilterChip(
                        selected = config.dohProvider == provider,
                        onClick = { onConfigChange(config.copy(dohProvider = provider)) },
                        label = { Text(provider.label, fontSize = 11.5.sp) }
                    )
                }
            }
            if (config.dohProvider != PrivateDohProvider.SYSTEM) {
                Text(
                    "Set Android Settings → Network → Private DNS to: ${config.dohProvider.hostname}",
                    color = GhostColorScheme.onSurfaceVariant,
                    fontSize = 10.5.sp
                )
            }

            // Custom Proxy Override (WebView ProxyController)
            var proxyDraft by remember(config.customProxyUrl) { mutableStateOf(config.customProxyUrl) }
            val proxySupported = remember {
                runCatching {
                    androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)
                }.getOrDefault(false)
            }
            Text(
                if (proxySupported) "Custom Proxy Override (RAM-only)" else "Custom Proxy (WebView unsupported)",
                color = GhostColorScheme.primary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = proxyDraft,
                    onValueChange = { proxyDraft = it },
                    placeholder = { Text("http://127.0.0.1:8080", fontSize = 11.sp) },
                    singleLine = true,
                    enabled = proxySupported,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { onConfigChange(config.copy(customProxyUrl = proxyDraft.trim())) },
                    enabled = proxySupported,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(if (proxyDraft.isBlank()) "Clear" else "Apply", fontSize = 11.5.sp)
                }
            }

            // Optional 4-Digit Session Vault PIN Lock
            var pinDraft by remember(config.vaultPin) { mutableStateOf(config.vaultPin) }
            Text(
                "Vault Background Lock PIN (4 digits, RAM-only)",
                color = GhostColorScheme.primary,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = pinDraft,
                    onValueChange = { raw -> pinDraft = raw.filter { it.isDigit() }.take(4) },
                    placeholder = { Text(if (config.isPinLockEnabled) "PIN active" else "Optional 4-digit PIN", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        val nextPin = if (pinDraft.length == 4) pinDraft else ""
                        onConfigChange(config.copy(vaultPin = nextPin))
                    },
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(if (pinDraft.length == 4) "Save PIN" else "Clear", fontSize = 11.5.sp)
                }
            }

            // Burn / Panic Exit Actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onBurnNow,
                    colors = ButtonDefaults.buttonColors(containerColor = GhostColorScheme.error),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Rounded.LocalFireDepartment, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Burn Vault", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onPanicExit,
                    border = BorderStroke(1.dp, GhostColorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Shred & Exit", color = GhostColorScheme.error, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontWeight = FontWeight.Black, fontSize = 17.sp)
        Text(label, color = GhostColorScheme.onSurfaceVariant, fontSize = 10.5.sp)
    }
}

@Composable
private fun VaultToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = GhostColorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(subtitle, color = GhostColorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = GhostColorScheme.primary
            )
        )
    }
}

@Composable
private fun VaultPinLockOverlay(
    expectedPin: String,
    onUnlocked: () -> Unit,
    onBurnAndExit: () -> Unit
) {
    var inputPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GhostColorScheme.background.copy(alpha = 0.98f))
            .clickable(enabled = true) {},
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = GhostColorScheme.surface,
            border = BorderStroke(1.dp, GhostColorScheme.primary.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .padding(horizontal = 24.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Vault Locked",
                    tint = GhostColorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    "Private Vault Locked",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                    color = GhostColorScheme.onSurface
                )
                Text(
                    "Enter your 4-digit session PIN to resume browsing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GhostColorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                OutlinedTextField(
                    value = inputPin,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(4)
                        inputPin = digits
                        errorMsg = null
                        if (digits.length == 4) {
                            if (digits == expectedPin) {
                                onUnlocked()
                            } else {
                                errorMsg = "Incorrect PIN"
                                inputPin = ""
                            }
                        }
                    },
                    placeholder = { Text("••••") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, color = GhostColorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onBurnAndExit,
                        border = BorderStroke(1.dp, GhostColorScheme.error.copy(alpha = 0.7f)),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Burn & Exit", color = GhostColorScheme.error, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            if (inputPin == expectedPin) onUnlocked() else errorMsg = "Enter 4-digit PIN"
                        },
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Unlock", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
