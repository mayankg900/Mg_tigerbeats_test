package com.example

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tigerbeats.armaco.SystemArmacoActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val HubColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    secondary = Color(0xFFFBBF24),
    tertiary = Color(0xFF34D399),
    error = Color(0xFFFB7185),
    background = Color(0xFF050914),
    surface = Color(0xFF0D172B),
    surfaceVariant = Color(0xFF152441),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF9FB0CA),
    outline = Color(0xFF263859)
)

private val GlassSurfaceTop = Color(0xE813223D)
private val GlassSurfaceBottom = Color(0xF00B1426)
private val GlassBorderSoft = Color(0x5538BDF8)
private val GlassBorderSubtle = Color(0x4064748B)

private enum class HubTab(val key: String, val label: String, val icon: ImageVector) {
    QUEUE(StudioHubActivity.TAB_QUEUE, "Queue", Icons.AutoMirrored.Rounded.QueueMusic),
    LIBRARY(StudioHubActivity.TAB_LIBRARY, "Library", Icons.Rounded.LibraryMusic),
    LYRICS(StudioHubActivity.TAB_LYRICS, "Lyrics", Icons.Rounded.Lyrics),
    AUDIO(StudioHubActivity.TAB_AUDIO, "Audio", Icons.Rounded.GraphicEq),
    HEALTH(StudioHubActivity.TAB_HEALTH, "Health", Icons.Rounded.HealthAndSafety),
    FAQ(StudioHubActivity.TAB_FAQ, "FAQ", Icons.AutoMirrored.Rounded.HelpOutline);

    companion object {
        fun fromKey(key: String?): HubTab = entries.firstOrNull { it.key == key } ?: QUEUE
    }
}

/**
 * Adaptive Material 3 Studio Hub uniting Download Queue, MediaStore Library & Album Covers,
 * Offline Lyrics Studio, Audio Output Routing, Engine Health & Diagnostics, and Support & FAQ
 * in a spacious, flagship liquid-glass layout.
 */
class StudioHubActivity : ComponentActivity() {

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_QUEUE = "queue"
        const val TAB_LIBRARY = "library"
        const val TAB_LYRICS = "lyrics"
        const val TAB_AUDIO = "audio"
        const val TAB_HEALTH = "health"
        const val TAB_FAQ = "faq"

        fun launch(context: Context, initialTab: String = TAB_QUEUE) {
            val intent = Intent(context, StudioHubActivity::class.java)
                .putExtra(EXTRA_INITIAL_TAB, initialTab)
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        DownloadQueueManager.ensureLoaded(applicationContext)
        AppLanguageManager.ensureLoaded(applicationContext)
        com.tigerbeats.armaco.SystemArmacoEngine.initialize(applicationContext)
        val initialTab = HubTab.fromKey(intent?.getStringExtra(EXTRA_INITIAL_TAB))

        setContent {
            MaterialTheme(colorScheme = HubColors) {
                StudioHubScreen(
                    initialTab = initialTab,
                    onBack = { finish() },
                    onOpenYouTubeSignIn = {
                        val ytIntent = Intent(this, YouTubeActivity::class.java).putExtra(
                            YouTubeActivity.EXTRA_INITIAL_URL,
                            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F"
                        )
                        startActivity(ytIntent)
                    },
                    onOpenArmaco = {
                        startActivity(Intent(this, SystemArmacoActivity::class.java))
                    },
                    onOpenLauncherIcons = {
                        startActivity(Intent(this, LauncherSettingsActivity::class.java))
                    },
                    onOpenPrivateBrowser = {
                        PrivateBrowserActivity.launch(this, null)
                    }
                )
            }
        }
    }
}

@Composable
private fun FlagshipHeroCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentStart: Color = HubColors.primary,
    accentEnd: Color = HubColors.secondary,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Color.Transparent,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(
                    accentStart.copy(alpha = 0.55f),
                    Color.White.copy(alpha = 0.14f),
                    accentEnd.copy(alpha = 0.36f)
                )
            )
        ),
        shadowElevation = 10.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xF0132544),
                            Color(0xF00C162B),
                            Color(0xF0091223)
                        )
                    )
                )
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accentStart.copy(alpha = 0.18f), Color.Transparent),
                            center = Offset(size.width * 0.1f, size.height * 0.05f),
                            radius = size.maxDimension * 0.65f
                        )
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accentEnd.copy(alpha = 0.12f), Color.Transparent),
                            center = Offset(size.width * 0.92f, size.height * 0.9f),
                            radius = size.maxDimension * 0.55f
                        )
                    )
                }
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(accentStart.copy(alpha = 0.28f), accentEnd.copy(alpha = 0.22f))
                                )
                            )
                            .padding(1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(15.dp),
                            color = Color(0xCC0A1324),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = accentStart,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = title,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 19.sp,
                            letterSpacing = (-0.2).sp,
                            color = HubColors.onBackground
                        )
                        Text(
                            text = subtitle,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = HubColors.onSurfaceVariant
                        )
                    }
                    if (trailing != null) {
                        trailing()
                    }
                }
                content()
            }
        }
    }
}

@Composable
private fun FlagshipGlassCard(
    modifier: Modifier = Modifier,
    accentColor: Color = HubColors.outline,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderBrush = Brush.linearGradient(
        listOf(
            accentColor.copy(alpha = if (highlighted) 0.65f else 0.42f),
            Color.White.copy(alpha = if (highlighted) 0.16f else 0.08f),
            accentColor.copy(alpha = 0.22f)
        )
    )
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderBrush),
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) Modifier.clip(RoundedCornerShape(22.dp)).clickable(onClick = onClick)
                else Modifier
            )
    ) {
        Column(
            modifier = Modifier
                .background(Brush.verticalGradient(listOf(GlassSurfaceTop, GlassSurfaceBottom)))
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun StatusCapsule(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.42f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = text,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.6.sp,
                color = color,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioHubScreen(
    initialTab: HubTab,
    onBack: () -> Unit,
    onOpenYouTubeSignIn: () -> Unit,
    onOpenArmaco: () -> Unit,
    onOpenLauncherIcons: () -> Unit,
    onOpenPrivateBrowser: () -> Unit
) {
    var activeTab by remember { mutableStateOf(initialTab) }
    var showLanguagePicker by remember { mutableStateOf(false) }
    val activeLanguage by AppLanguageManager.currentLanguage.collectAsState()
    val hubContext = LocalContext.current

    if (showLanguagePicker) {
        LanguagePickerDialog(
            selected = activeLanguage,
            onSelect = { lang ->
                AppLanguageManager.applyLanguage(hubContext, lang)
                showLanguagePicker = false
            },
            onDismiss = { showLanguagePicker = false }
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0A1429), HubColors.background, Color(0xFF040710))
                )
            )
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x2E38BDF8), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.08f),
                        radius = size.maxDimension * 0.45f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x1FFBBF24), Color.Transparent),
                        center = Offset(size.width * 0.12f, size.height * 0.92f),
                        radius = size.maxDimension * 0.42f
                    )
                )
            }
    ) {
        val isWideScreen = maxWidth >= 720.dp

        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xD80A1224))
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x1FFFFFFF),
                            border = BorderStroke(1.dp, Color(0x2E94A3B8))
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("hub_back_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Back",
                                    tint = HubColors.onBackground,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                "TigerBeats Studio Hub",
                                fontWeight = FontWeight.Black,
                                fontSize = 19.sp,
                                letterSpacing = (-0.3).sp,
                                color = HubColors.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(HubColors.secondary)
                                )
                                Text(
                                    "${activeTab.label} · Flagship Control Center",
                                    color = HubColors.secondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.2.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = HubColors.secondary.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, HubColors.secondary.copy(alpha = 0.35f))
                        ) {
                            IconButton(
                                onClick = { showLanguagePicker = true },
                                modifier = Modifier.testTag("hub_language_button")
                            ) {
                                Icon(
                                    Icons.Rounded.Language,
                                    contentDescription = "Language (${activeLanguage.nativeName})",
                                    tint = HubColors.secondary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = HubColors.primary.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.35f))
                        ) {
                            IconButton(
                                onClick = onOpenPrivateBrowser,
                                modifier = Modifier.testTag("hub_private_browser_button")
                            ) {
                                Icon(
                                    Icons.Rounded.Security,
                                    contentDescription = "Open Private Browser",
                                    tint = HubColors.primary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = Color(0x2838BDF8)
                    )
                }
            },
            bottomBar = {
                if (!isWideScreen) {
                    Column {
                        HorizontalDivider(thickness = 1.dp, color = Color(0x2438BDF8))
                        NavigationBar(
                            containerColor = Color(0xF0091224),
                            tonalElevation = 8.dp
                        ) {
                            HubTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = activeTab == tab,
                                    onClick = { activeTab = tab },
                                    icon = {
                                        Icon(tab.icon, contentDescription = tab.label, modifier = Modifier.size(22.dp))
                                    },
                                    label = {
                                        Text(
                                            tab.label,
                                            fontSize = 11.sp,
                                            fontWeight = if (activeTab == tab) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Clip
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = HubColors.primary,
                                        selectedTextColor = HubColors.primary,
                                        indicatorColor = HubColors.primary.copy(alpha = 0.16f),
                                        unselectedIconColor = HubColors.onSurfaceVariant,
                                        unselectedTextColor = HubColors.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag("hub_tab_${tab.key}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isWideScreen) {
                    FlagshipSideRail(
                        activeTab = activeTab,
                        onSelectTab = { activeTab = it }
                    )
                    VerticalDivider(
                        thickness = 1.dp,
                        color = Color(0x2238BDF8)
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 920.dp)
                    ) {
                        when (activeTab) {
                            HubTab.QUEUE -> DownloadQueueTab(
                                isWide = isWideScreen,
                                onOpenYouTubeSignIn = onOpenYouTubeSignIn
                            )
                            HubTab.LIBRARY -> LibraryIndexTab()
                            HubTab.LYRICS -> OfflineLyricsTab()
                            HubTab.AUDIO -> AudioRoutingTab(onOpenArmaco = onOpenArmaco)
                            HubTab.HEALTH -> EngineHealthTab(
                                isWide = isWideScreen,
                                onOpenYouTubeSignIn = onOpenYouTubeSignIn,
                                onOpenArmaco = onOpenArmaco
                            )
                            HubTab.FAQ -> SupportFaqTab(
                                isWide = isWideScreen,
                                onOpenYouTubeSignIn = onOpenYouTubeSignIn,
                                onOpenHealth = { activeTab = HubTab.HEALTH },
                                onOpenArmaco = onOpenArmaco,
                                onOpenLauncherIcons = onOpenLauncherIcons,
                                onOpenPrivateBrowser = onOpenPrivateBrowser
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FlagshipSideRail(
    activeTab: HubTab,
    onSelectTab: (HubTab) -> Unit
) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .fillMaxHeight()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xE80A1326), Color(0xEE070E1D))
                )
            )
            .padding(vertical = 18.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Brand monogram crest
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color.Transparent,
            border = BorderStroke(1.dp, Brush.linearGradient(listOf(HubColors.primary, HubColors.secondary))),
            modifier = Modifier.size(48.dp)
        ) {
            Box(
                modifier = Modifier.background(
                    Brush.linearGradient(
                        listOf(HubColors.primary.copy(alpha = 0.28f), HubColors.secondary.copy(alpha = 0.22f))
                    )
                ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "TB",
                    fontWeight = FontWeight.Black,
                    fontSize = 16.sp,
                    color = HubColors.onBackground,
                    letterSpacing = 0.8.sp
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        HubTab.entries.forEach { tab ->
            val selected = activeTab == tab
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (selected) HubColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                border = if (selected) BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.45f)) else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable { onSelectTab(tab) }
                    .testTag("hub_rail_${tab.key}")
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (selected) HubColors.primary else HubColors.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = tab.label,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) HubColors.onBackground else HubColors.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadQueueTab(
    isWide: Boolean,
    onOpenYouTubeSignIn: () -> Unit
) {
    val ctx = LocalContext.current
    val items by DownloadQueueManager.items.collectAsState()
    var batchText by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf("yt-mp3") }
    var selectedQuality by remember { mutableIntStateOf(320) }
    val botFailedCount = items.count { it.status == QueueItemStatus.FAILED && it.isBotCheckError }
    val hPad = if (isWide) 24.dp else 18.dp

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = hPad, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            FlagshipHeroCard(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = "Batch Download Queue",
                subtitle = "Paste one or more YouTube links, video IDs, or direct HTTPS URLs (one per line). Exact original audio only."
            ) {
                OutlinedTextField(
                    value = batchText,
                    onValueChange = { batchText = it },
                    placeholder = {
                        Text(
                            "https://youtu.be/...\nhttps://www.youtube.com/watch?v=...",
                            fontSize = 13.sp,
                            color = HubColors.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HubColors.primary,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedContainerColor = Color(0x88060D1C),
                        unfocusedContainerColor = Color(0x66060D1C)
                    ),
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("queue_url_input")
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val modes = listOf(
                        Triple("yt-mp3", "MP3 · 320k", 320),
                        Triple("yt-flac", "FLAC · Lossless", 0),
                        Triple("yt-m4a", "M4A · 256k", 256),
                        Triple("yt-mp4", "MP4 · 720p", 720)
                    )
                    items(modes) { (m, label, q) ->
                        FilterChip(
                            selected = selectedMode == m,
                            onClick = { selectedMode = m; selectedQuality = q },
                            label = { Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) },
                            shape = RoundedCornerShape(14.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = HubColors.primary.copy(alpha = 0.22f),
                                selectedLabelColor = HubColors.primary
                            )
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val added = DownloadQueueManager.enqueueBatch(ctx, batchText, selectedMode, selectedQuality)
                            if (added > 0) {
                                batchText = ""
                                Toast.makeText(ctx, "Queued $added exact media job(s).", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(ctx, "Paste at least one valid YouTube link or ID.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HubColors.primary,
                            contentColor = Color(0xFF04101F)
                        ),
                        modifier = Modifier.weight(1f).height(52.dp).testTag("queue_add_button")
                    ) {
                        Text("Add to Queue", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    OutlinedButton(
                        onClick = { DownloadQueueManager.clearCompleted(ctx) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, GlassBorderSubtle),
                        modifier = Modifier.height(52.dp).testTag("queue_clear_done_button")
                    ) {
                        Icon(Icons.Rounded.ClearAll, contentDescription = "Clear completed", modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Done", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }

        if (botFailedCount > 0) {
            item {
                FlagshipGlassCard(
                    accentColor = HubColors.error,
                    highlighted = true
                ) {
                    Text(
                        "$botFailedCount download(s) need YouTube verification",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = HubColors.error
                    )
                    Text(
                        "Sign in once inside YouTube so yt-dlp uses your real session cookies, then tap Retry Failed.",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = HubColors.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = onOpenYouTubeSignIn,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = HubColors.secondary, contentColor = Color.Black),
                            modifier = Modifier.height(48.dp).testTag("queue_bot_signin_button")
                        ) {
                            Text("Sign In to YouTube", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { DownloadQueueManager.retryAllBotCheckItems(ctx) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.height(48.dp).testTag("queue_bot_retry_button")
                        ) {
                            Text("Retry Failed")
                        }
                    }
                }
            }
        }

        if (items.isEmpty()) {
            item {
                FlagshipGlassCard(accentColor = HubColors.primary) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(HubColors.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = null,
                                tint = HubColors.primary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Text("Your queue is clear", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = HubColors.onSurface)
                        Text(
                            "Paste links above or send songs straight from the YouTube tab.",
                            fontSize = 13.sp,
                            color = HubColors.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(items, key = { it.id }) { item ->
            QueueItemCard(
                item = item,
                onPause = { DownloadQueueManager.pauseItem(ctx, item.id) },
                onResume = { DownloadQueueManager.resumeOrRetry(ctx, item.id) },
                onRemove = { DownloadQueueManager.removeItem(ctx, item.id) },
                onSignIn = onOpenYouTubeSignIn
            )
        }
    }
}

@Composable
private fun QueueItemCard(
    item: DownloadQueueItem,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onSignIn: () -> Unit
) {
    val badgeColor = when (item.status) {
        QueueItemStatus.COMPLETED -> HubColors.tertiary
        QueueItemStatus.RUNNING -> HubColors.primary
        QueueItemStatus.PAUSED -> HubColors.secondary
        QueueItemStatus.FAILED -> HubColors.error
        QueueItemStatus.QUEUED -> HubColors.onSurfaceVariant
    }
    FlagshipGlassCard(accentColor = badgeColor) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = HubColors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${item.mode.uppercase()} · ${item.message}",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = HubColors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusCapsule(text = item.status.name, color = badgeColor)
        }
        if (item.status == QueueItemStatus.RUNNING || item.progress in 1..99) {
            LinearProgressIndicator(
                progress = { (item.progress.coerceIn(0, 100)) / 100f },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                color = badgeColor,
                trackColor = Color(0x3364748B)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.status == QueueItemStatus.RUNNING) {
                IconButton(onClick = onPause) {
                    Icon(Icons.Rounded.Pause, contentDescription = "Pause download", tint = HubColors.secondary)
                }
            } else if (item.status != QueueItemStatus.COMPLETED) {
                IconButton(onClick = onResume) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume or retry", tint = HubColors.tertiary)
                }
            }
            if (item.isBotCheckError && item.status == QueueItemStatus.FAILED) {
                OutlinedButton(
                    onClick = onSignIn,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Sign In & Retry", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRemove) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove item", tint = HubColors.error)
            }
        }
    }
}

@Composable
private fun EngineHealthTab(
    isWide: Boolean,
    onOpenYouTubeSignIn: () -> Unit,
    onOpenArmaco: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<List<EngineCheckItem>>(emptyList()) }
    var isRefreshing by remember { mutableStateOf(true) }
    var activeAction by remember { mutableStateOf<String?>(null) }
    var updateNote by remember { mutableStateOf<String?>(null) }

    fun reloadChecks() {
        isRefreshing = true
        activeAction = "Checking engine health…"
        scope.launch {
            checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
            activeAction = null
            isRefreshing = false
        }
    }

    fun runEngineRepair() {
        isRefreshing = true
        activeAction = "Repairing Python, FFmpeg & codecs…"
        updateNote = "Extracting & verifying ELF libraries and links…"
        scope.launch {
            val summary = withContext(Dispatchers.IO) {
                SealYtDlpEngine.ensureInitialized(ctx)
                val pyOk = SealYtDlpEngine.repairPythonIfNeeded(ctx)
                val ffOk = SealYtDlpEngine.repairFfmpegIfNeeded(ctx, forceFullReextract = false)
                val verified = if (ffOk) SealYtDlpEngine.verifyFfmpegExecutable(ctx, force = true) else false
                when {
                    pyOk && ffOk && verified -> "All engines repaired & verified live."
                    ffOk -> "FFmpeg libraries restored cleanly."
                    else -> SealYtDlpEngine.getLastFfmpegError().ifBlank { "Repair completed — check status cards below." }
                }
            }
            updateNote = summary
            checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
            activeAction = null
            isRefreshing = false
        }
    }

    fun runYtDlpUpdate() {
        isRefreshing = true
        activeAction = "Updating yt-dlp…"
        updateNote = "Checking latest yt-dlp release…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                SealYtDlpEngine.updateYtDlp(ctx, preferNightly = true, escalateToNightlyIfUpToDate = false)
            }
            updateNote = res.message
            checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
            activeAction = null
            isRefreshing = false
        }
    }

    fun runAppCheckTokenTest() {
        isRefreshing = true
        val forceRefresh = tryAcquireManualAppCheckRefresh()
        val waitSec = ((remainingAppCheckRefreshCooldownMs() + 999L) / 1000L).coerceAtLeast(1L)
        activeAction = "Verifying Firebase App Check token…"
        updateNote = if (forceRefresh) {
            "Requesting fresh attestation token (5s timeout)…"
        } else {
            "Reusing cached attestation token (${waitSec}s refresh cooldown)…"
        }
        scope.launch {
            val diag = withContext(Dispatchers.IO) {
                diagnoseAppCheckToken(ctx, forceRefresh = forceRefresh)
            }
            updateNote = if (forceRefresh) {
                diag.detail
            } else {
                val leftSec = ((remainingAppCheckRefreshCooldownMs() + 999L) / 1000L).coerceAtLeast(1L)
                "${diag.detail} (cached · next forced refresh in ${leftSec}s)"
            }
            checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
            activeAction = null
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) { reloadChecks() }

    val okCount = checks.count { it.status == DiagStatus.OK }
    val warnCount = checks.count { it.status == DiagStatus.WARN }
    val errCount = checks.count { it.status == DiagStatus.ERROR }
    val hPad = if (isWide) 24.dp else 18.dp
    val scoreColor = when {
        errCount > 0 -> HubColors.error
        warnCount > 0 -> HubColors.secondary
        else -> HubColors.tertiary
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = hPad, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            FlagshipHeroCard(
                icon = Icons.Rounded.HealthAndSafety,
                title = "Engine Health & Diagnostics",
                subtitle = "Live verification of yt-dlp, FFmpeg codecs, Python runtime, QuickJS solver, BotGuard PO Token, Gemini App Check, cookies, Ad Shield, and connectivity.",
                accentStart = scoreColor,
                accentEnd = HubColors.primary,
                trailing = if (checks.isNotEmpty()) {
                    {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = scoreColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, scoreColor.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "$okCount/${checks.size}",
                                    fontWeight = FontWeight.Black,
                                    fontSize = 18.sp,
                                    color = scoreColor
                                )
                                Text(
                                    "HEALTHY",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.7.sp,
                                    color = scoreColor.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                } else null
            ) {
                if (checks.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HealthSummaryChip("Healthy", "$okCount", HubColors.tertiary, Modifier.weight(1f))
                        HealthSummaryChip("Attention", "$warnCount", HubColors.secondary, Modifier.weight(1f))
                        HealthSummaryChip("Issues", "$errCount", HubColors.error, Modifier.weight(1f))
                    }
                    LinearProgressIndicator(
                        progress = { okCount.toFloat() / checks.size.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                        color = scoreColor,
                        trackColor = Color(0x3364748B)
                    )
                }

                // Primary flagship actions
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = { reloadChecks() },
                        enabled = !isRefreshing,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HubColors.primary,
                            contentColor = Color(0xFF04101F)
                        ),
                        modifier = Modifier.weight(1f).height(52.dp).testTag("health_recheck_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Re-Check", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp, maxLines = 1)
                    }
                    Button(
                        onClick = { runEngineRepair() },
                        enabled = !isRefreshing,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HubColors.secondary.copy(alpha = 0.2f),
                            contentColor = HubColors.secondary
                        ),
                        border = BorderStroke(1.dp, HubColors.secondary.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f).height(52.dp).testTag("health_repair_button")
                    ) {
                        Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Repair", fontWeight = FontWeight.Bold, fontSize = 13.5.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { runYtDlpUpdate() },
                        enabled = !isRefreshing,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, GlassBorderSoft),
                        modifier = Modifier.weight(1.1f).height(52.dp).testTag("health_update_ytdlp_button")
                    ) {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("Update yt-dlp", fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                    }
                }

                // Secondary shortcut links
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onOpenYouTubeSignIn,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, GlassBorderSubtle),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Rounded.PersonOutline, contentDescription = null, modifier = Modifier.size(18.dp), tint = HubColors.onSurface)
                        Spacer(Modifier.width(8.dp))
                        Text("YouTube Sign-In", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = HubColors.onSurface)
                    }
                    OutlinedButton(
                        onClick = onOpenArmaco,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, GlassBorderSubtle),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp), tint = HubColors.secondary)
                        Spacer(Modifier.width(8.dp))
                        Text("MGarmac-o Suite", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = HubColors.onSurface)
                    }
                }

                if (activeAction != null || updateNote != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0x55122645),
                        border = BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.25f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (activeAction != null) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = HubColors.primary
                                )
                            }
                            Text(
                                text = activeAction ?: updateNote.orEmpty(),
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = if (activeAction != null) HubColors.primary else HubColors.secondary
                            )
                        }
                    }
                }
            }
        }

        if (isRefreshing && checks.isEmpty()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = HubColors.primary, strokeWidth = 3.dp)
                }
            }
        }

        items(checks, key = { it.id }) { check ->
            val (color, icon, badgeLabel) = when (check.status) {
                DiagStatus.OK -> Triple(HubColors.tertiary, Icons.Rounded.CheckCircle, "OK")
                DiagStatus.WARN -> Triple(HubColors.secondary, Icons.Rounded.WarningAmber, "WARN")
                DiagStatus.ERROR -> Triple(HubColors.error, Icons.Rounded.ErrorOutline, "ERROR")
            }
            val canQuickRepair = check.status != DiagStatus.OK && (check.id == "ffmpeg" || check.id == "python")
            FlagshipGlassCard(
                accentColor = color,
                highlighted = check.status != DiagStatus.OK
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(color.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = check.status.name,
                            tint = color,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = check.title,
                            fontWeight = FontWeight.Bold,
                            color = HubColors.onBackground,
                            fontSize = 15.5.sp,
                            letterSpacing = (-0.1).sp
                        )
                        Text(
                            text = check.detail,
                            color = HubColors.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    }
                    StatusCapsule(text = badgeLabel, color = color)
                }
                val canTestToken = check.id == "firebase_ai"
                if (canQuickRepair || canTestToken) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = { if (canTestToken) runAppCheckTokenTest() else runEngineRepair() },
                            enabled = !isRefreshing,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = color.copy(alpha = 0.2f),
                                contentColor = color
                            ),
                            border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag(if (canTestToken) "health_test_appcheck_button" else "health_card_repair_button")
                        ) {
                            Icon(
                                imageVector = if (canTestToken) Icons.Rounded.Refresh else Icons.Rounded.Build,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (canTestToken) "Test Token" else "Repair Now",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthSummaryChip(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = color.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.28f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                fontWeight = FontWeight.Black,
                fontSize = 18.sp,
                color = color
            )
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = HubColors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SupportFaqTab(
    isWide: Boolean,
    onOpenYouTubeSignIn: () -> Unit,
    onOpenHealth: () -> Unit,
    onOpenArmaco: () -> Unit,
    onOpenLauncherIcons: () -> Unit,
    onOpenPrivateBrowser: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(FaqCategory.ALL) }
    var expandedId by remember { mutableStateOf<String?>(TigerBeatsFaqData.items.firstOrNull()?.id) }
    val hPad = if (isWide) 24.dp else 18.dp

    val filtered = remember(query, category) {
        val q = query.trim().lowercase()
        TigerBeatsFaqData.items.filter { item ->
            val catOk = category == FaqCategory.ALL || item.category == category
            val qOk = q.isEmpty() ||
                item.question.lowercase().contains(q) ||
                item.answer.lowercase().contains(q)
            catOk && qOk
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = hPad, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            FlagshipHeroCard(
                icon = Icons.AutoMirrored.Rounded.HelpOutline,
                title = "Support & Quick Fixes",
                subtitle = "Instant answers and 1-tap fixes for YouTube downloads, audio routing, Ad Shield, privacy vault, lyrics, and launcher icons.",
                accentStart = HubColors.primary,
                accentEnd = HubColors.tertiary
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = HubColors.primary) },
                    placeholder = { Text("Search FAQ (e.g. bot check, ffmpeg, icon, ads)…", fontSize = 13.sp) },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HubColors.primary,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedContainerColor = Color(0x88060D1C),
                        unfocusedContainerColor = Color(0x66060D1C)
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("faq_search_input")
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(FaqCategory.entries) { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) },
                            shape = RoundedCornerShape(14.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = HubColors.primary.copy(alpha = 0.22f),
                                selectedLabelColor = HubColors.primary
                            )
                        )
                    }
                }
            }
        }

        items(filtered, key = { it.id }) { item ->
            val expanded = expandedId == item.id
            FlagshipGlassCard(
                accentColor = if (expanded) HubColors.primary else HubColors.outline,
                highlighted = expanded,
                onClick = { expandedId = if (expanded) null else item.id },
                modifier = Modifier.testTag("faq_item_${item.id}")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            item.category.label.uppercase(),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.7.sp,
                            color = HubColors.secondary
                        )
                        Text(
                            item.question,
                            fontWeight = FontWeight.Bold,
                            color = HubColors.onBackground,
                            fontSize = 15.5.sp,
                            lineHeight = 21.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (expanded) HubColors.primary.copy(alpha = 0.16f) else Color(0x18FFFFFF)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = if (expanded) HubColors.primary else HubColors.onSurfaceVariant
                        )
                    }
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(spring()) + expandVertically(spring()),
                    exit = fadeOut(spring()) + shrinkVertically(spring())
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        HorizontalDivider(thickness = 1.dp, color = Color(0x1FFFFFFF))
                        Text(
                            item.answer,
                            fontSize = 13.5.sp,
                            color = HubColors.onSurfaceVariant,
                            lineHeight = 21.sp
                        )
                        val label = item.actionLabel
                        if (label != null && item.actionType != FaqActionType.NONE) {
                            Button(
                                onClick = {
                                    when (item.actionType) {
                                        FaqActionType.OPEN_YOUTUBE_SIGN_IN -> onOpenYouTubeSignIn()
                                        FaqActionType.OPEN_ENGINE_HEALTH -> onOpenHealth()
                                        FaqActionType.OPEN_ARMACO -> onOpenArmaco()
                                        FaqActionType.OPEN_LAUNCHER_ICONS -> onOpenLauncherIcons()
                                        FaqActionType.OPEN_PRIVATE_BROWSER -> onOpenPrivateBrowser()
                                        FaqActionType.NONE -> Unit
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = HubColors.primary,
                                    contentColor = Color(0xFF04101F)
                                ),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text(label, fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
