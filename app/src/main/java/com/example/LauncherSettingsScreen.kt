package com.example

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.dp
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI state reflecting the live OS-registered state of TigerBeats Studio's launcher aliases.
 */
data class LauncherIconsUiState(
    val isBrowserIconEnabled: Boolean = false,
    val isYouTubeIconEnabled: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val adBlockModeLabel: String = "Optimal",
    val lastFeedbackMessage: String? = null
)

/**
 * MVVM ViewModel backed directly by [LauncherIconManager] as the single source of truth.
 */
class LauncherSettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val iconManager = LauncherIconManager(application)

    private val _uiState = MutableStateFlow(
        iconManager.getSnapshot().let {
            val ubol = UBlockLiteEngine.ensureLoaded(application)
            LauncherIconsUiState(
                isBrowserIconEnabled = it.isBrowserEnabled,
                isYouTubeIconEnabled = it.isYouTubeEnabled,
                isAdBlockEnabled = ubol.enabled,
                adBlockModeLabel = ubol.mode.label
            )
        }
    )
    val uiState: StateFlow<LauncherIconsUiState> = _uiState.asStateFlow()

    /** Re-queries PackageManager & UBlockLiteEngine directly so returning from other screens stays in sync. */
    fun refreshFromSystem() {
        val snapshot = iconManager.getSnapshot()
        val ubol = UBlockLiteEngine.ensureLoaded(getApplication())
        _uiState.value = _uiState.value.copy(
            isBrowserIconEnabled = snapshot.isBrowserEnabled,
            isYouTubeIconEnabled = snapshot.isYouTubeEnabled,
            isAdBlockEnabled = ubol.enabled,
            adBlockModeLabel = ubol.mode.label
        )
    }

    fun setBrowserIconEnabled(enabled: Boolean) {
        updateAlias(LaunchDestination.BROWSER, enabled, "Browser")
    }

    fun setYouTubeIconEnabled(enabled: Boolean) {
        updateAlias(LaunchDestination.YOUTUBE, enabled, "YouTube")
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        val updated = UBlockLiteEngine.updateConfig(getApplication()) { it.copy(enabled = enabled) }
        _uiState.value = _uiState.value.copy(
            isAdBlockEnabled = updated.enabled,
            adBlockModeLabel = updated.mode.label,
            lastFeedbackMessage = if (enabled) {
                "Ad Blocker (uBlock Lite · ${updated.mode.label}) enabled."
            } else {
                "Ad Blocker disabled. YouTube & Browser ads will load normally."
            }
        )
    }

    fun consumeFeedback() {
        _uiState.value = _uiState.value.copy(lastFeedbackMessage = null)
    }

    private fun updateAlias(destination: LaunchDestination, enabled: Boolean, label: String) {
        val ok = iconManager.setEnabled(destination, enabled)
        val snapshot = iconManager.getSnapshot()
        val message = if (ok) {
            if (enabled) {
                "$label icon enabled. Some launchers may take 1–2 seconds to display it."
            } else {
                "$label icon hidden. Some launchers may take 1–2 seconds to remove it."
            }
        } else {
            "Could not update $label launcher icon on this device."
        }
        _uiState.value = _uiState.value.copy(
            isBrowserIconEnabled = snapshot.isBrowserEnabled,
            isYouTubeIconEnabled = snapshot.isYouTubeEnabled,
            lastFeedbackMessage = message
        )
    }
}

/**
 * Self-contained Material 3 host Activity for [LauncherSettingsScreen].
 * Launched from inside the app's native Settings sheet or WebView bridge.
 */
class LauncherSettingsActivity : ComponentActivity() {

    private val settingsViewModel: LauncherSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        val themeSpec = LiquidThemePalette.forContext(this)
        setContent {
            val accent = Color(themeSpec.accentColor)
            val secondary = Color(themeSpec.secondaryAccentColor)
            val bg = if (themeSpec.isLightSystemBars) Color(0xFF0A0E17) else Color(themeSpec.windowBgColor)
            val surface = if (themeSpec.isLightSystemBars) Color(0xFF131A29) else Color(themeSpec.surfaceStartColor)
            val colorScheme = darkColorScheme(
                primary = accent,
                secondary = secondary,
                background = bg,
                surface = surface,
                surfaceVariant = Color(0xFF1A2234),
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9),
                onSurfaceVariant = Color(0xFF94A3B8)
            )
            MaterialTheme(colorScheme = colorScheme) {
                LauncherSettingsScreen(
                    viewModel = settingsViewModel,
                    onBack = { finish() }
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
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {
        viewModel.refreshFromSystem()
    }

    LaunchedEffect(state.lastFeedbackMessage) {
        val msg = state.lastFeedbackMessage ?: return@LaunchedEffect
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = msg,
                duration = SnackbarDuration.Short
            )
        }
        viewModel.consumeFeedback()
    }

    Scaffold(
        containerColor = scheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.launcher_settings_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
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
                    containerColor = scheme.background,
                    titleContentColor = scheme.onBackground,
                    navigationIconContentColor = scheme.primary
                )
            )
        }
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
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.launcher_settings_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant
                )

                // Primary default app icon — always enabled, cannot be hidden
                PrimaryLauncherIconCard()

                // Extra optional launcher icons
                Text(
                    text = "OPTIONAL HOME SCREEN ICONS",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.primary,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )

                ToggleableLauncherIconCard(
                    title = stringResource(R.string.launcher_browser_toggle_title),
                    appLabel = stringResource(R.string.launcher_browser_label),
                    description = stringResource(R.string.launcher_browser_toggle_desc),
                    iconRes = R.drawable.ic_launcher_browser_fg,
                    checked = state.isBrowserIconEnabled,
                    accentColor = Color(0xFF38BDF8),
                    switchTestTag = "toggle_browser_launcher_icon",
                    cardTestTag = "card_browser_launcher_icon",
                    onCheckedChange = viewModel::setBrowserIconEnabled
                )

                ToggleableLauncherIconCard(
                    title = stringResource(R.string.launcher_youtube_toggle_title),
                    appLabel = stringResource(R.string.launcher_youtube_label),
                    description = stringResource(R.string.launcher_youtube_toggle_desc),
                    iconRes = R.drawable.ic_launcher_youtube_fg,
                    checked = state.isYouTubeIconEnabled,
                    accentColor = Color(0xFFF43F5E),
                    switchTestTag = "toggle_youtube_launcher_icon",
                    cardTestTag = "card_youtube_launcher_icon",
                    onCheckedChange = viewModel::setYouTubeIconEnabled
                )

                Text(
                    text = "AD SHIELD & PRIVACY",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.primary,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )

                AdBlockerToggleCard(
                    enabled = state.isAdBlockEnabled,
                    modeLabel = state.adBlockModeLabel,
                    onCheckedChange = viewModel::setAdBlockEnabled
                )

                // Subtle OEM launcher refresh hint card
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.launcher_delay_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun PrimaryLauncherIconCard() {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.38f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("card_primary_launcher_icon")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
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
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = stringResource(R.string.launcher_primary_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = scheme.primary.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = stringResource(R.string.launcher_primary_badge),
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
    accentColor: Color,
    switchTestTag: String,
    cardTestTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.55f) else scheme.onSurface.copy(alpha = 0.10f),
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            LauncherIconPreviewBadge(
                iconRes = iconRes,
                contentDescription = appLabel,
                glowColor = accentColor
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface
                    )
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = badgeBg
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(badgeTextColor)
                            )
                            Text(
                                text = if (checked) {
                                    stringResource(R.string.launcher_status_active)
                                } else {
                                    stringResource(R.string.launcher_status_hidden)
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = badgeTextColor
                            )
                        }
                    }
                    Text(
                        text = appLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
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
    }
}

@Composable
private fun AdBlockerToggleCard(
    enabled: Boolean,
    modeLabel: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val accent = Color(0xFF34D399)
    val statusColor = if (enabled) accent else scheme.onSurfaceVariant
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) accent.copy(alpha = 0.55f) else scheme.onSurface.copy(alpha = 0.10f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("card_ad_blocker_toggle")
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
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(statusColor.copy(alpha = 0.16f))
                    .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = "uBlock Lite Ad Shield",
                    tint = statusColor,
                    modifier = Modifier.size(28.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Ad Blocker (uBlock Lite)",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = scheme.onSurface
                )
                Text(
                    text = if (enabled) {
                        "Active ($modeLabel mode) across YouTube & Browser. Turn off if a site triggers bot checks."
                    } else {
                        "Disabled. Ads and trackers are allowed to load."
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
            .size(58.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        glowColor.copy(alpha = 0.24f),
                        Color(0xFF07090E)
                    )
                )
            )
            .border(1.dp, glowColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(46.dp)
        )
    }
}
