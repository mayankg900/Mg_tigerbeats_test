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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
    background = Color(0xFF060B16),
    surface = Color(0xFF0E1728),
    surfaceVariant = Color(0xFF162238),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF283A5C)
)

private enum class HubTab(val key: String, val label: String, val icon: ImageVector) {
    QUEUE(StudioHubActivity.TAB_QUEUE, "Queue", Icons.AutoMirrored.Rounded.QueueMusic),
    LIBRARY(StudioHubActivity.TAB_LIBRARY, "Library", Icons.Rounded.LibraryMusic),
    LYRICS(StudioHubActivity.TAB_LYRICS, "Lyrics", Icons.Rounded.Lyrics),
    AUDIO(StudioHubActivity.TAB_AUDIO, "Audio", Icons.Rounded.GraphicEq),
    HEALTH(StudioHubActivity.TAB_HEALTH, "Health", Icons.Rounded.HealthAndSafety),
    FAQ(StudioHubActivity.TAB_FAQ, "FAQ", Icons.Rounded.HelpOutline);

    companion object {
        fun fromKey(key: String?): HubTab = entries.firstOrNull { it.key == key } ?: QUEUE
    }
}

/**
 * Adaptive Material 3 Studio Hub uniting Download Queue (#1/#2), Engine Health (#3),
 * MediaStore Library & Album Covers (#7), Offline Lyrics Studio (#8),
 * Audio Output Routing (#9), and Searchable Support & FAQ.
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
                    listOf(Color(0xFF0A1426), HubColors.background, Color(0xFF050810))
                )
            )
    ) {
        val isWideScreen = maxWidth >= 720.dp

        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color(0xE60B1322),
                        titleContentColor = HubColors.onBackground
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("hub_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                "TigerBeats Studio Hub",
                                fontWeight = FontWeight.Black,
                                fontSize = 17.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                activeTab.label + " · Luxury Control Center",
                                color = HubColors.secondary,
                                fontSize = 11.sp
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showLanguagePicker = true },
                            modifier = Modifier.testTag("hub_language_button")
                        ) {
                            Icon(
                                Icons.Rounded.Language,
                                contentDescription = "Language (${activeLanguage.nativeName})",
                                tint = HubColors.secondary
                            )
                        }
                        IconButton(
                            onClick = onOpenPrivateBrowser,
                            modifier = Modifier.testTag("hub_private_browser_button")
                        ) {
                            Icon(
                                Icons.Rounded.Security,
                                contentDescription = "Open Private Browser",
                                tint = HubColors.primary
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!isWideScreen) {
                    NavigationBar(
                        containerColor = Color(0xF00B1322),
                        tonalElevation = 8.dp
                    ) {
                        HubTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(tab.icon, contentDescription = tab.label, modifier = Modifier.size(20.dp))
                                },
                                label = {
                                    Text(tab.label, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Clip)
                                },
                                modifier = Modifier.testTag("hub_tab_${tab.key}")
                            )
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
                    NavigationRail(
                        containerColor = Color(0xE60A1120),
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(Modifier.height(12.dp))
                        HubTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label, fontSize = 11.sp) },
                                modifier = Modifier.testTag("hub_rail_${tab.key}")
                            )
                        }
                    }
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
                            .widthIn(max = 840.dp)
                    ) {
                        when (activeTab) {
                            HubTab.QUEUE -> DownloadQueueTab(onOpenYouTubeSignIn = onOpenYouTubeSignIn)
                            HubTab.LIBRARY -> LibraryIndexTab()
                            HubTab.LYRICS -> OfflineLyricsTab()
                            HubTab.AUDIO -> AudioRoutingTab(onOpenArmaco = onOpenArmaco)
                            HubTab.HEALTH -> EngineHealthTab(
                                onOpenYouTubeSignIn = onOpenYouTubeSignIn,
                                onOpenArmaco = onOpenArmaco
                            )
                            HubTab.FAQ -> SupportFaqTab(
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
private fun DownloadQueueTab(onOpenYouTubeSignIn: () -> Unit) {
    val ctx = LocalContext.current
    val items by DownloadQueueManager.items.collectAsState()
    var batchText by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf("yt-mp3") }
    var selectedQuality by remember { mutableIntStateOf(320) }
    val botFailedCount = items.count { it.status == QueueItemStatus.FAILED && it.isBotCheckError }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Batch Download Queue", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                    Text(
                        "Paste one or more YouTube / media URLs (one per line). Exact original audio only — no mirror swaps.",
                        fontSize = 12.sp,
                        color = HubColors.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = batchText,
                        onValueChange = { batchText = it },
                        placeholder = { Text("https://youtu.be/...\nhttps://www.youtube.com/watch?v=...", fontSize = 12.sp) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("queue_url_input")
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val modes = listOf(
                            Triple("yt-mp3", "MP3 320", 320),
                            Triple("yt-flac", "FLAC", 0),
                            Triple("yt-m4a", "M4A", 256),
                            Triple("yt-mp4", "MP4 720p", 720)
                        )
                        items(modes) { (m, label, q) ->
                            FilterChip(
                                selected = selectedMode == m,
                                onClick = { selectedMode = m; selectedQuality = q },
                                label = { Text(label, fontSize = 12.sp) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                val added = DownloadQueueManager.enqueueBatch(ctx, batchText, selectedMode, selectedQuality)
                                if (added > 0) {
                                    batchText = ""
                                    Toast.makeText(ctx, "Queued $added exact media job(s).", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(ctx, "Paste at least one valid http(s) URL.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("queue_add_button")
                        ) {
                            Text("Add to Queue", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { DownloadQueueManager.clearCompleted(ctx) },
                            modifier = Modifier.height(48.dp).testTag("queue_clear_done_button")
                        ) {
                            Icon(Icons.Rounded.ClearAll, contentDescription = "Clear completed", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        if (botFailedCount > 0) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF2D1622),
                    border = BorderStroke(1.dp, HubColors.error.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "$botFailedCount download(s) hit YouTube Bot Check",
                            fontWeight = FontWeight.Bold,
                            color = HubColors.error
                        )
                        Text(
                            "Sign in once inside YouTube so yt-dlp uses your real cookies, then tap Retry Failed.",
                            fontSize = 12.sp,
                            color = HubColors.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onOpenYouTubeSignIn,
                                colors = ButtonDefaults.buttonColors(containerColor = HubColors.secondary, contentColor = Color.Black),
                                modifier = Modifier.height(48.dp).testTag("queue_bot_signin_button")
                            ) {
                                Text("Sign In to YouTube", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { DownloadQueueManager.retryAllBotCheckItems(ctx) },
                                modifier = Modifier.height(48.dp).testTag("queue_bot_retry_button")
                            ) {
                                Text("Retry Failed")
                            }
                        }
                    }
                }
            }
        }

        if (items.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = HubColors.surface.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, HubColors.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = HubColors.primary, modifier = Modifier.size(32.dp))
                        Text("Queue is empty", fontWeight = FontWeight.Bold, color = HubColors.onSurface)
                        Text("Paste URLs above or download from the YouTube tab.", fontSize = 12.sp, color = HubColors.onSurfaceVariant)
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
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HubColors.surface,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Text(
                    item.title,
                    fontWeight = FontWeight.Bold,
                    color = HubColors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    item.status.name,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    color = badgeColor
                )
            }
            Text(
                "${item.mode.uppercase()} · ${item.message}",
                fontSize = 11.5.sp,
                color = HubColors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (item.status == QueueItemStatus.RUNNING || item.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { (item.progress.coerceIn(0, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                    color = badgeColor,
                    trackColor = HubColors.surfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    OutlinedButton(onClick = onSignIn, modifier = Modifier.height(48.dp)) {
                        Text("Sign In & Retry", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onRemove) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove item", tint = HubColors.error)
                }
            }
        }
    }
}

@Composable
private fun EngineHealthTab(
    onOpenYouTubeSignIn: () -> Unit,
    onOpenArmaco: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<List<EngineCheckItem>>(emptyList()) }
    var isRefreshing by remember { mutableStateOf(true) }
    var updateNote by remember { mutableStateOf<String?>(null) }

    fun reloadChecks() {
        isRefreshing = true
        scope.launch {
            checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) { reloadChecks() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Engine Health & Diagnostics", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                    Text(
                        "Live verification of yt-dlp, FFmpeg, libavdevice.so.61, QuickJS, PO Token, YouTube cookies, Ad Shield, and network.",
                        fontSize = 12.sp,
                        color = HubColors.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { reloadChecks() },
                            enabled = !isRefreshing,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("health_recheck_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Re-Check")
                        }
                        OutlinedButton(
                            onClick = {
                                isRefreshing = true
                                updateNote = "Updating yt-dlp…"
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        SealYtDlpEngine.updateYtDlp(ctx, preferNightly = false, escalateToNightlyIfUpToDate = true)
                                    }
                                    updateNote = res.message
                                    checks = withContext(Dispatchers.IO) { EngineDiagnosticsHelper.runChecks(ctx) }
                                    isRefreshing = false
                                }
                            },
                            enabled = !isRefreshing,
                            modifier = Modifier.weight(1f).height(48.dp).testTag("health_update_ytdlp_button")
                        ) {
                            Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Update yt-dlp", maxLines = 1)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = onOpenYouTubeSignIn, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("YouTube Sign-In", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = onOpenArmaco, modifier = Modifier.weight(1f).height(48.dp)) {
                            Text("MG ARMAC-O", fontSize = 12.sp)
                        }
                    }
                    if (updateNote != null) {
                        Text(updateNote!!, fontSize = 11.5.sp, color = HubColors.secondary)
                    }
                }
            }
        }

        if (isRefreshing && checks.isEmpty()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = HubColors.primary)
                }
            }
        }

        items(checks, key = { it.id }) { check ->
            val (color, icon) = when (check.status) {
                DiagStatus.OK -> HubColors.tertiary to Icons.Rounded.CheckCircle
                DiagStatus.WARN -> HubColors.secondary to Icons.Rounded.WarningAmber
                DiagStatus.ERROR -> HubColors.error to Icons.Rounded.ErrorOutline
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(icon, contentDescription = check.status.name, tint = color, modifier = Modifier.size(26.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(check.title, fontWeight = FontWeight.Bold, color = HubColors.onSurface, fontSize = 14.sp)
                        Text(check.detail, color = HubColors.onSurfaceVariant, fontSize = 12.sp)
                    }
                    Text(check.status.name, fontSize = 10.sp, fontWeight = FontWeight.Black, color = color)
                }
            }
        }
    }
}

@Composable
private fun SupportFaqTab(
    onOpenYouTubeSignIn: () -> Unit,
    onOpenHealth: () -> Unit,
    onOpenArmaco: () -> Unit,
    onOpenLauncherIcons: () -> Unit,
    onOpenPrivateBrowser: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(FaqCategory.ALL) }
    var expandedId by remember { mutableStateOf<String?>(TigerBeatsFaqData.items.firstOrNull()?.id) }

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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Got a problem? Support & FAQ", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                    Text(
                        "Instant answers and 1-tap fixes for YouTube downloads, audio routing, Ad Shield, privacy vault, lyrics, and launcher icons.",
                        fontSize = 12.sp,
                        color = HubColors.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search FAQ (e.g. bot check, ffmpeg, icon, ads)…", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("faq_search_input")
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(FaqCategory.entries) { cat ->
                            FilterChip(
                                selected = category == cat,
                                onClick = { category = cat },
                                label = { Text(cat.label, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
        }

        items(filtered, key = { it.id }) { item ->
            val expanded = expandedId == item.id
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, if (expanded) HubColors.primary.copy(alpha = 0.65f) else HubColors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expandedId = if (expanded) null else item.id }
                    .testTag("faq_item_${item.id}")
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.category.label.uppercase(),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                color = HubColors.secondary
                            )
                            Text(
                                item.question,
                                fontWeight = FontWeight.Bold,
                                color = HubColors.onSurface,
                                fontSize = 14.sp
                            )
                        }
                        Icon(
                            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = HubColors.primary
                        )
                    }
                    AnimatedVisibility(visible = expanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(item.answer, fontSize = 12.5.sp, color = HubColors.onSurfaceVariant, lineHeight = 18.sp)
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
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text(label, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
