package com.example

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import com.example.cinema.CinemaNetworkBooster
import com.example.cinema.CinemaPlayerController
import com.example.cinema.NetworkBoostMode
import com.example.cinema.NetworkBoostSnapshot
import com.example.cinema.VideoEnhanceMode
import com.example.cinema.VideoEnhanceState
import com.example.cinema.VideoEnhancerEngine
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI state reflecting live OS launcher aliases, active Ad Shield config, and chosen language.
 */
data class LauncherIconsUiState(
    val isBrowserIconEnabled: Boolean = false,
    val isYouTubeIconEnabled: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isRedirectBlockEnabled: Boolean = true,
    val redirectsBlockedCount: Long = 0L,
    val isAutoScanDownloadsEnabled: Boolean = true,
    val detectedDownloaderLabel: String = "System DownloadManager",
    val adBlockModeLabel: String = "Optimal",
    val selectedLanguage: AppLanguage = AppLanguage.ENGLISH,
    val lastFeedbackMessage: String? = null
)

class LauncherSettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val iconManager = LauncherIconManager(application)

    private val _uiState = MutableStateFlow(readInitialState(application))
    val uiState: StateFlow<LauncherIconsUiState> = _uiState.asStateFlow()

    private fun readInitialState(app: Application): LauncherIconsUiState {
        val snap = iconManager.getSnapshot()
        val ubol = UBlockLiteEngine.ensureLoaded(app)
        val lang = AppLanguageManager.ensureLoaded(app)
        val extDl = ExternalDownloaderBridge.detectInstalled(app)
        return LauncherIconsUiState(
            isBrowserIconEnabled = snap.isBrowserEnabled,
            isYouTubeIconEnabled = snap.isYouTubeEnabled,
            isAdBlockEnabled = ubol.enabled,
            isRedirectBlockEnabled = UBlockLiteEngine.isBlockRedirectsEnabled(app),
            redirectsBlockedCount = UBlockLiteEngine.getRedirectsBlockedCount(app),
            isAutoScanDownloadsEnabled = DownloadSafetyScanner.isAutoScanEnabled(app),
            detectedDownloaderLabel = extDl?.let { "${it.displayName} detected" } ?: "System DownloadManager",
            adBlockModeLabel = ubol.mode.label,
            selectedLanguage = lang
        )
    }

    fun refreshFromSystem() {
        val app = getApplication<Application>()
        val snapshot = iconManager.getSnapshot()
        val ubol = UBlockLiteEngine.ensureLoaded(app)
        val lang = AppLanguageManager.ensureLoaded(app)
        val extDl = ExternalDownloaderBridge.detectInstalled(app)
        _uiState.value = _uiState.value.copy(
            isBrowserIconEnabled = snapshot.isBrowserEnabled,
            isYouTubeIconEnabled = snapshot.isYouTubeEnabled,
            isAdBlockEnabled = ubol.enabled,
            isRedirectBlockEnabled = UBlockLiteEngine.isBlockRedirectsEnabled(app),
            redirectsBlockedCount = UBlockLiteEngine.getRedirectsBlockedCount(app),
            isAutoScanDownloadsEnabled = DownloadSafetyScanner.isAutoScanEnabled(app),
            detectedDownloaderLabel = extDl?.let { "${it.displayName} detected" } ?: "System DownloadManager",
            adBlockModeLabel = ubol.mode.label,
            selectedLanguage = lang
        )
    }

    fun setBrowserIconEnabled(enabled: Boolean) {
        updateAlias(LaunchDestination.BROWSER, enabled, "Browser")
    }

    fun setYouTubeIconEnabled(enabled: Boolean) {
        updateAlias(LaunchDestination.YOUTUBE, enabled, "YouTube")
    }

    fun setBothIconsEnabled(enabled: Boolean) {
        val (browserOk, youtubeOk) = iconManager.setBothEnabled(enabled)
        val snapshot = iconManager.getSnapshot()
        val msg = when {
            browserOk && youtubeOk && enabled -> "Both Browser and YouTube icons are now enabled."
            browserOk && youtubeOk && !enabled -> "Both extra launcher icons are now hidden."
            else -> "Updated available icons. Check launcher in 1–2 seconds."
        }
        _uiState.value = _uiState.value.copy(
            isBrowserIconEnabled = snapshot.isBrowserEnabled,
            isYouTubeIconEnabled = snapshot.isYouTubeEnabled,
            lastFeedbackMessage = msg
        )
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        val updated = UBlockLiteEngine.updateConfig(getApplication()) { it.copy(enabled = enabled) }
        _uiState.value = _uiState.value.copy(
            isAdBlockEnabled = updated.enabled,
            adBlockModeLabel = updated.mode.label,
            lastFeedbackMessage = if (enabled) {
                "Ad Shield (${updated.mode.label}) enabled across YouTube & Browser."
            } else {
                "Ad Shield disabled."
            }
        )
    }

    fun setRedirectBlockEnabled(enabled: Boolean) {
        UBlockLiteEngine.setBlockRedirectsEnabled(getApplication(), enabled)
        _uiState.value = _uiState.value.copy(
            isRedirectBlockEnabled = enabled,
            lastFeedbackMessage = if (enabled) "Auto-redirect & popup blocking enabled." else "Redirect blocking paused."
        )
    }

    fun setAutoScanDownloadsEnabled(enabled: Boolean) {
        DownloadSafetyScanner.setAutoScanEnabled(getApplication(), enabled)
        _uiState.value = _uiState.value.copy(
            isAutoScanDownloadsEnabled = enabled,
            lastFeedbackMessage = if (enabled) "Pre-download safety screening enabled." else "Pre-download safety screening off."
        )
    }

    fun selectLanguage(language: AppLanguage) {
        AppLanguageManager.applyLanguage(getApplication(), language)
        _uiState.value = _uiState.value.copy(
            selectedLanguage = language,
            lastFeedbackMessage = "Language set to ${language.nativeName}"
        )
    }

    fun consumeFeedback() {
        _uiState.value = _uiState.value.copy(lastFeedbackMessage = null)
    }

    private fun updateAlias(destination: LaunchDestination, enabled: Boolean, label: String) {
        val ok = iconManager.setEnabled(destination, enabled)
        val snapshot = iconManager.getSnapshot()
        val msg = if (ok) {
            if (enabled) "$label icon enabled (may take 1–2s to appear)."
            else "$label icon hidden (may take 1–2s to update)."
        } else {
            "Could not update $label launcher icon on this device."
        }
        _uiState.value = _uiState.value.copy(
            isBrowserIconEnabled = snapshot.isBrowserEnabled,
            isYouTubeIconEnabled = snapshot.isYouTubeEnabled,
            lastFeedbackMessage = msg
        )
    }
}

/**
 * Self-contained Material 3 App Settings host Activity synchronized with the active Liquid 3D theme.
 */
class LauncherSettingsActivity : ComponentActivity() {

    private val settingsViewModel: LauncherSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val themeSpec = LiquidThemePalette.forContext(this)
        val barStyle = if (themeSpec.isLightSystemBars) {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)

        setContent {
            val isLight = themeSpec.isLightSystemBars
            val accent = Color(themeSpec.accentColor)
            val secondary = Color(themeSpec.secondaryAccentColor)
            val bg = Color(themeSpec.windowBgColor)
            val surface = if (isLight) Color(0xFFFFFFFF) else Color(themeSpec.surfaceStartColor)
            val surfaceVar = if (isLight) Color(0xFFFCEEF4) else Color(themeSpec.surfaceEndColor).copy(alpha = 0.85f)
            val onBg = Color(themeSpec.titleColor)
            val onVar = Color(themeSpec.subtitleColor)
            val colorScheme = if (isLight) {
                lightColorScheme(
                    primary = accent,
                    secondary = secondary,
                    background = bg,
                    surface = surface,
                    surfaceVariant = surfaceVar,
                    onPrimary = Color.White,
                    onBackground = onBg,
                    onSurface = onBg,
                    onSurfaceVariant = onVar,
                    outline = accent.copy(alpha = 0.24f)
                )
            } else {
                darkColorScheme(
                    primary = accent,
                    secondary = secondary,
                    background = bg,
                    surface = surface,
                    surfaceVariant = surfaceVar,
                    onPrimary = Color(themeSpec.playIconTintColor),
                    onBackground = onBg,
                    onSurface = onBg,
                    onSurfaceVariant = onVar,
                    outline = accent.copy(alpha = 0.26f)
                )
            }
            MaterialTheme(colorScheme = colorScheme) {
                LauncherSettingsScreen(
                    viewModel = settingsViewModel,
                    themeLabel = themeSpec.displayLabel,
                    surfaceGradientStart = Color(themeSpec.surfaceStartColor),
                    surfaceGradientEnd = Color(themeSpec.surfaceEndColor),
                    onBack = { finish() },
                    onOpenBrowser = {
                        val intent = Intent(this, YouTubeActivity::class.java).apply {
                            putExtra(YouTubeActivity.EXTRA_INITIAL_URL, LaunchDestination.BROWSER.initialUrl)
                            putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, true)
                        }
                        startActivity(intent)
                    },
                    onOpenYouTube = {
                        val intent = Intent(this, YouTubeActivity::class.java).apply {
                            putExtra(YouTubeActivity.EXTRA_INITIAL_URL, LaunchDestination.YOUTUBE.initialUrl)
                            putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, false)
                        }
                        startActivity(intent)
                    },
                    onOpenFaq = {
                        StudioHubActivity.launch(this, StudioHubActivity.TAB_FAQ)
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        settingsViewModel.refreshFromSystem()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LauncherSettingsScreen(
    viewModel: LauncherSettingsViewModel,
    themeLabel: String = "Liquid 3D",
    surfaceGradientStart: Color = MaterialTheme.colorScheme.surface,
    surfaceGradientEnd: Color = MaterialTheme.colorScheme.background,
    onBack: () -> Unit,
    onOpenBrowser: () -> Unit = {},
    onOpenYouTube: () -> Unit = {},
    onOpenFaq: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val netSnap by CinemaNetworkBooster.snapshot.collectAsStateWithLifecycle()
    val enhanceState by VideoEnhancerEngine.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val labels = remember(state.selectedLanguage) { AppLanguageManager.labelsFor(state.selectedLanguage) }
    var showLanguagePicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshFromSystem()
        CinemaNetworkBooster.ensureLoaded(ctx)
        VideoEnhancerEngine.ensureLoaded(ctx)
    }

    LaunchedEffect(state.lastFeedbackMessage) {
        val msg = state.lastFeedbackMessage ?: return@LaunchedEffect
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Short)
        }
        viewModel.consumeFeedback()
    }

    if (showLanguagePicker) {
        LanguagePickerDialog(
            selected = state.selectedLanguage,
            onSelect = {
                viewModel.selectLanguage(it)
                showLanguagePicker = false
            },
            onDismiss = { showLanguagePicker = false }
        )
    }

    val bothEnabled = state.isBrowserIconEnabled && state.isYouTubeIconEnabled

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = labels.settingsTitle,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "TigerBeats Studio · $themeLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("launcher_settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = scheme.onBackground,
                    navigationIconContentColor = scheme.primary
                )
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(surfaceGradientStart, scheme.background, surfaceGradientEnd)
                )
            )
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Hero Summary Banner matching active Liquid theme
                SettingsHeroBanner(
                    subtitle = labels.settingsSubtitle,
                    themeLabel = themeLabel,
                    languageCode = state.selectedLanguage.shortCode,
                    activeShortcuts = 1 + (if (state.isBrowserIconEnabled) 1 else 0) + (if (state.isYouTubeIconEnabled) 1 else 0),
                    adShieldOn = state.isAdBlockEnabled
                )

                // SECTION 1: Language (23 Languages)
                SettingsSectionHeader(labels.languageSection)
                LanguageSettingCard(
                    title = labels.languageTitle,
                    language = state.selectedLanguage,
                    actionLabel = labels.languageChange,
                    onClick = { showLanguagePicker = true }
                )

                // SECTION 2: Home Screen Shortcuts (Independent Browser & YouTube icons)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SettingsSectionHeader(labels.shortcutsSection)
                    FilledTonalButton(
                        onClick = { viewModel.setBothIconsEnabled(!bothEnabled) },
                        shape = RoundedCornerShape(99.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = scheme.primary.copy(alpha = 0.14f),
                            contentColor = scheme.primary
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("toggle_both_launcher_icons_button")
                    ) {
                        Text(
                            text = if (bothEnabled) labels.hideBoth else labels.enableBoth,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }

                PrimaryLauncherIconCard(alwaysActiveLabel = labels.alwaysActiveLabel)

                ToggleableLauncherIconCard(
                    title = stringResource(R.string.launcher_browser_toggle_title),
                    appLabel = stringResource(R.string.launcher_browser_label),
                    description = stringResource(R.string.launcher_browser_toggle_desc),
                    iconRes = R.drawable.ic_launcher_browser_fg,
                    checked = state.isBrowserIconEnabled,
                    activeLabel = labels.activeLabel,
                    hiddenLabel = labels.hiddenLabel,
                    openLabel = labels.openTest,
                    accentColor = Color(0xFF0EA5E9),
                    switchTestTag = "toggle_browser_launcher_icon",
                    cardTestTag = "card_browser_launcher_icon",
                    openTestTag = "test_open_browser_button",
                    onCheckedChange = viewModel::setBrowserIconEnabled,
                    onOpenTest = onOpenBrowser
                )

                ToggleableLauncherIconCard(
                    title = stringResource(R.string.launcher_youtube_toggle_title),
                    appLabel = stringResource(R.string.launcher_youtube_label),
                    description = stringResource(R.string.launcher_youtube_toggle_desc),
                    iconRes = R.drawable.ic_launcher_youtube_fg,
                    checked = state.isYouTubeIconEnabled,
                    activeLabel = labels.activeLabel,
                    hiddenLabel = labels.hiddenLabel,
                    openLabel = labels.openTest,
                    accentColor = Color(0xFFF43F5E),
                    switchTestTag = "toggle_youtube_launcher_icon",
                    cardTestTag = "card_youtube_launcher_icon",
                    openTestTag = "test_open_youtube_button",
                    onCheckedChange = viewModel::setYouTubeIconEnabled,
                    onOpenTest = onOpenYouTube
                )

                // SECTION 3: Privacy, Ad & Redirect Shield
                SettingsSectionHeader(labels.privacySection)
                AdBlockerToggleCard(
                    enabled = state.isAdBlockEnabled,
                    modeLabel = state.adBlockModeLabel,
                    redirectBlockEnabled = state.isRedirectBlockEnabled,
                    redirectsBlockedCount = state.redirectsBlockedCount,
                    onCheckedChange = viewModel::setAdBlockEnabled,
                    onRedirectCheckedChange = viewModel::setRedirectBlockEnabled
                )

                // SECTION 3A: MGarmac-o GPU Video Enhance
                SettingsSectionHeader("MGarmac-o VIDEO ENHANCE (GPU)")
                VideoEnhanceSettingsCard(
                    enhanceState = enhanceState,
                    onToggleEnabled = { enabled ->
                        val msg = VideoEnhancerEngine.setEnabled(ctx, enabled)
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
                        }
                    },
                    onSelectMode = { mode ->
                        val msg = VideoEnhancerEngine.setMode(ctx, mode)
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
                        }
                    }
                )

                // SECTION 3AB: Downloads (1DM/IDM/ADM) & Safety Scan
                SettingsSectionHeader("DOWNLOADS & SAFETY")
                DownloadsSafetyCard(
                    downloaderLabel = state.detectedDownloaderLabel,
                    autoScanEnabled = state.isAutoScanDownloadsEnabled,
                    onAutoScanChanged = viewModel::setAutoScanDownloadsEnabled
                )

                // SECTION 3B: Streaming Network & Anti-Buffer Turbo
                SettingsSectionHeader("NETWORK & STREAMING TURBO")
                NetworkTurboSettingsCard(
                    snapshot = netSnap,
                    onSelectMode = { mode -> CinemaPlayerController.applyNetworkBoostMode(ctx, mode) },
                    onTestLatency = {
                        scope.launch {
                            CinemaNetworkBooster.clearDnsCache()
                            val rtt = CinemaNetworkBooster.measureLatencyMs(ctx)
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(
                                message = if (rtt != null) {
                                    "Live ping: ${rtt} ms (${CinemaNetworkBooster.snapshot.value.linkLabel})"
                                } else {
                                    "Could not reach test host — check mobile data or Wi-Fi."
                                },
                                duration = SnackbarDuration.Short
                            )
                        }
                    }
                )

                // SECTION 4: Storage & Help
                SettingsSectionHeader(labels.infoSection)
                StorageInfoCard(
                    title = labels.storageTitle,
                    subtitle = labels.storageSubtitle
                )
                SupportFaqCard(
                    title = labels.faqTitle,
                    subtitle = labels.faqSubtitle,
                    onClick = onOpenFaq
                )

                // Subtle launcher refresh hint
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, scheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.launcher_delay_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.8.sp
        ),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
    )
}

@Composable
private fun SettingsHeroBanner(
    subtitle: String,
    themeLabel: String,
    languageCode: String,
    activeShortcuts: Int,
    adShieldOn: Boolean
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = scheme.surface,
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            scheme.primary.copy(alpha = 0.16f),
                            Color.Transparent,
                            scheme.secondary.copy(alpha = 0.10f)
                        )
                    )
                )
                .padding(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    LauncherIconPreviewBadge(
                        iconRes = R.drawable.ic_metallic_mg_crest,
                        contentDescription = stringResource(R.string.app_name),
                        glowColor = scheme.primary
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black),
                            color = scheme.onSurface
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HeroMiniPill(themeLabel, scheme.primary)
                    HeroMiniPill("$languageCode · 23 Lang", scheme.secondary)
                    HeroMiniPill("$activeShortcuts/3 Icons", if (adShieldOn) Color(0xFF10B981) else scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun HeroMiniPill(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = tint,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun LanguageSettingCard(
    title: String,
    language: AppLanguage,
    actionLabel: String,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("settings_language_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(scheme.primary.copy(alpha = 0.15f))
                    .border(1.dp, scheme.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = title,
                    tint = scheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                Text(
                    text = language.nativeName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = "${language.englishName} · 23 languages ready",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(99.dp),
                color = scheme.primary.copy(alpha = 0.14f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.primary
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PrimaryLauncherIconCard(alwaysActiveLabel: String) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, scheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("card_primary_launcher_icon")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            LauncherIconPreviewBadge(
                iconRes = R.drawable.ic_metallic_mg_crest,
                contentDescription = stringResource(R.string.app_name),
                glowColor = scheme.primary
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = stringResource(R.string.launcher_primary_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = scheme.primary.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = alwaysActiveLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleableLauncherIconCard(
    title: String,
    appLabel: String,
    description: String,
    iconRes: Int,
    checked: Boolean,
    activeLabel: String,
    hiddenLabel: String,
    openLabel: String,
    accentColor: Color,
    switchTestTag: String,
    cardTestTag: String,
    openTestTag: String,
    onCheckedChange: (Boolean) -> Unit,
    onOpenTest: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.6f) else scheme.outline,
        label = "launcher_card_border"
    )
    val badgeBg by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.16f) else scheme.surfaceVariant,
        label = "launcher_status_bg"
    )
    val badgeTextColor by animateColorAsState(
        targetValue = if (checked) accentColor else scheme.onSurfaceVariant,
        label = "launcher_status_fg"
    )

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(cardTestTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                LauncherIconPreviewBadge(
                    iconRes = iconRes,
                    contentDescription = appLabel,
                    glowColor = accentColor
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.testTag(switchTestTag),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = accentColor,
                        uncheckedThumbColor = scheme.onSurfaceVariant,
                        uncheckedTrackColor = scheme.surfaceVariant
                    )
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(shape = RoundedCornerShape(99.dp), color = badgeBg) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(badgeTextColor)
                        )
                        Text(
                            text = "${if (checked) activeLabel else hiddenLabel} · $appLabel",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = badgeTextColor
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenTest,
                    shape = RoundedCornerShape(99.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag(openTestTag)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = openLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = accentColor
                    )
                }
            }
        }
    }
}

@Composable
private fun AdBlockerToggleCard(
    enabled: Boolean,
    modeLabel: String,
    redirectBlockEnabled: Boolean,
    redirectsBlockedCount: Long,
    onCheckedChange: (Boolean) -> Unit,
    onRedirectCheckedChange: (Boolean) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(0xFF10B981)
    val statusColor = if (enabled) accent else scheme.onSurfaceVariant
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, if (enabled) accent.copy(alpha = 0.55f) else scheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("card_ad_blocker_toggle")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = "uBlock Lite Ad Shield",
                        tint = statusColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Ad Blocker (uBlock Lite)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = if (enabled) {
                            "Active ($modeLabel) on YouTube & Browser."
                        } else {
                            "Disabled. Ads may load normally."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.testTag("toggle_ad_blocker_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = accent,
                        uncheckedThumbColor = scheme.onSurfaceVariant,
                        uncheckedTrackColor = scheme.surfaceVariant
                    )
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Block Unwanted Redirects & Popups",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = if (redirectsBlockedCount > 0) {
                            "$redirectsBlockedCount hijack/popup redirects blocked"
                        } else {
                            "Stops cross-site redirects fired without a tap"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = redirectBlockEnabled && enabled,
                    enabled = enabled,
                    onCheckedChange = onRedirectCheckedChange,
                    modifier = Modifier.testTag("toggle_redirect_blocker_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = accent,
                        uncheckedThumbColor = scheme.onSurfaceVariant,
                        uncheckedTrackColor = scheme.surfaceVariant
                    )
                )
            }
        }
    }
}

@Composable
private fun VideoEnhanceSettingsCard(
    enhanceState: VideoEnhanceState,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectMode: (VideoEnhanceMode) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val accent = scheme.primary
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, if (enhanceState.enabled) accent.copy(alpha = 0.55f) else scheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_video_enhance_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = "MGarmac-o Video Enhance",
                        tint = accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "MGarmac-o Video Enhance",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = if (enhanceState.enabled) {
                            "${enhanceState.mode.label} · ${enhanceState.mode.summary}"
                        } else {
                            "Real-time OpenGL ES shader (denoise, CAS sharpen, ACES HDR)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enhanceState.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("settings_video_enhance_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = accent
                    )
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VideoEnhanceMode.entries.forEach { mode ->
                    FilterChip(
                        selected = enhanceState.mode == mode,
                        onClick = { onSelectMode(mode) },
                        label = {
                            Text(
                                text = mode.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.2f),
                            selectedLabelColor = accent
                        ),
                        modifier = Modifier.testTag("settings_enhance_mode_${mode.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadsSafetyCard(
    downloaderLabel: String,
    autoScanEnabled: Boolean,
    onAutoScanChanged: (Boolean) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(0xFF0EA5E9)
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_downloads_safety_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Download Engine",
                        tint = accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Browser Downloader (1DM / IDM / ADM)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = "$downloaderLabel · Passes Referer, UA & cookies automatically",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = "Safety Scan",
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Auto Safety & Disguise Scan",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = "Checks risky domains, double extensions, magic bytes & offers VirusTotal SHA-256 lookup",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoScanEnabled,
                    onCheckedChange = onAutoScanChanged,
                    modifier = Modifier.testTag("toggle_auto_safety_scan_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color(0xFF10B981)
                    )
                )
            }
        }
    }
}

@Composable
private fun NetworkTurboSettingsCard(
    snapshot: NetworkBoostSnapshot,
    onSelectMode: (NetworkBoostMode) -> Unit,
    onTestLatency: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(0xFF10B981)
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_network_turbo_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.16f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = "Network Boost",
                        tint = accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Liquid Cinema Stream Turbo",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                    Text(
                        text = buildString {
                            append(snapshot.linkLabel)
                            snapshot.lastLatencyMs?.let { append(" · ${it} ms ping") }
                            if (snapshot.cachedDnsHosts > 0) append(" · ${snapshot.cachedDnsHosts} DNS cached")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onTestLatency,
                    enabled = !snapshot.isTestingLatency,
                    shape = RoundedCornerShape(99.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("settings_test_ping_button")
                ) {
                    Text(
                        text = if (snapshot.isTestingLatency) "…" else "Ping",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = accent
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                NetworkBoostMode.entries.forEach { mode ->
                    val selected = snapshot.mode == mode
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectMode(mode) },
                        label = {
                            Text(
                                text = mode.shortBadge,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.22f),
                            selectedLabelColor = accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_net_mode_${mode.id}")
                    )
                }
            }

            Text(
                text = snapshot.mode.description + ". Optimizes HTTP/2 pooling, DNS caching & buffering (carrier cell tower signal is hardware-controlled).",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StorageInfoCard(title: String, subtitle: String) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, scheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(scheme.secondary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = title,
                    tint = scheme.secondary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SupportFaqCard(title: String, subtitle: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, scheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("settings_support_faq_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(scheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                    contentDescription = title,
                    tint = scheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Open FAQ",
                tint = scheme.primary
            )
        }
    }
}

@Composable
private fun LauncherIconPreviewBadge(
    iconRes: Int,
    contentDescription: String,
    glowColor: Color
) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(glowColor.copy(alpha = 0.25f), Color(0xFF07090E))
                )
            )
            .border(1.dp, glowColor.copy(alpha = 0.4f), RoundedCornerShape(15.dp)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(42.dp)
        )
    }
}
