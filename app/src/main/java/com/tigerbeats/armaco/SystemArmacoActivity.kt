package com.tigerbeats.armaco

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Self-contained host Activity for the MGarmac-o whole-device audio engine,
 * Smart Device Detection + Voice Booster, and Pro 2-Deck DJ Speaker Equaliser Console.
 */
class SystemArmacoActivity : ComponentActivity() {

    private val activeThemeState = mutableStateOf<com.example.LiquidThemePalette.Spec?>(null)

    override fun onResume() {
        super.onResume()
        activeThemeState.value = com.example.LiquidThemePalette.forContext(this)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        MGarmacSoundEngine.initializeAll(this)
        MGarmacSystemOptimizer.initialize(this)

        activeThemeState.value = com.example.LiquidThemePalette.forContext(this)
        setContent {
            val themeSpec = activeThemeState.value ?: com.example.LiquidThemePalette.forContext(this)
            val context = LocalContext.current
            val deviceState by AudioDeviceManager.state.collectAsStateWithLifecycle()
            val telemetry by MGarmacSystemOptimizer.telemetry.collectAsStateWithLifecycle()
            var selectedTab by remember { mutableIntStateOf(if (deviceState.isDjModeAutoActive) 3 else 0) }

            // Auto-switch into PRO DJ Mixer when a PartyBox / DJ Speaker / PA connects live
            LaunchedEffect(deviceState.isDjModeAutoActive) {
                if (deviceState.isDjModeAutoActive) {
                    selectedTab = 3
                }
            }

            val pickDeckALauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    DJMixer2Deck.loadLocalTrack(context, DeckId.A, uri)
                }
            }
            val pickDeckBLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    DJMixer2Deck.loadLocalTrack(context, DeckId.B, uri)
                }
            }

            val isDjTab = selectedTab == 3
            val isSysTab = selectedTab == 1
            val accent = when {
                isDjTab -> Color(0xFFFF2E4C)
                isSysTab -> Color(0xFF38BDF8)
                else -> Color(themeSpec.accentColor)
            }
            val bg = when {
                isDjTab -> Color(0xFF09060B)
                isSysTab -> Color(0xFF040811)
                themeSpec.isLightSystemBars -> Color(0xFF0C1220)
                else -> Color(themeSpec.windowBgColor)
            }
            val surface = when {
                isDjTab -> Color(0xFF130D16)
                isSysTab -> Color(0xFF091426)
                themeSpec.isLightSystemBars -> Color(0xFF141B2D)
                else -> Color(themeSpec.surfaceStartColor)
            }
            val darkScheme = darkColorScheme(
                primary = accent,
                background = bg,
                surface = surface,
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9)
            )
            MaterialTheme(colorScheme = darkScheme) {
                Scaffold(
                    containerColor = bg,
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    text = when (selectedTab) {
                                        1 -> "MGarmac-o System"
                                        2 -> "Devices & Voice"
                                        3 -> "MGarmac-o PRO DJ"
                                        else -> "MGarmac-o Audio"
                                    },
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            actions = {
                                if (isSysTab) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = Color.White.copy(alpha = 0.08f),
                                        border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.4f)),
                                        modifier = Modifier.padding(end = 12.dp)
                                    ) {
                                        Text(
                                            text = "${telemetry.refreshRateHz.toInt()}Hz · ${telemetry.ramUsedPercent}%",
                                            color = Color(0xFF38BDF8),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                } else if (!isDjTab) {
                                    Text(
                                        text = "${telemetry.refreshRateHz.toInt()}Hz · ${telemetry.ramUsedPercent}%",
                                        color = Color(0xFF38BDF8),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(end = 6.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { com.example.ThemeStudioActivity.launch(context) },
                                    modifier = Modifier.testTag("mgarmaco_theme_studio_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Palette,
                                        contentDescription = "Customize Theme Studio",
                                        tint = accent
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = { finish() },
                                    modifier = Modifier.testTag("mgarmaco_back_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Back"
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = when {
                                    isDjTab -> Color(0xFF120710)
                                    isSysTab -> Color(0xFF040811)
                                    else -> Color(0xFF09111E)
                                },
                                titleContentColor = Color(0xFFF1F5F9),
                                navigationIconContentColor = if (isDjTab) Color(0xFFFF8A00) else Color(0xFF38BDF8)
                            )
                        )
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(bg)
                    ) {
                        val tabs = listOf("Sound", "System", "Devices", "PRO DJ")
                        PrimaryTabRow(
                            selectedTabIndex = selectedTab,
                            containerColor = when {
                                isDjTab -> Color(0xFF120710)
                                isSysTab -> Color(0xFF040811)
                                else -> Color(0xFF09111E)
                            },
                            contentColor = accent,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            tabs.forEachIndexed { idx, title ->
                                Tab(
                                    selected = selectedTab == idx,
                                    onClick = { selectedTab = idx },
                                    text = {
                                        Text(
                                            text = title,
                                            fontSize = 12.sp,
                                            fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag("mgarmaco_tab_$idx")
                                )
                            }
                        }

                        when (selectedTab) {
                            0 -> SystemArmacoControlContent(
                                modifier = Modifier.fillMaxSize()
                            )
                            1 -> MGarmacSystemLabScreen(
                                onOpenSoundEngine = { selectedTab = 0 },
                                onOpenLauncherSettings = {
                                    context.startActivity(
                                        android.content.Intent(context, com.example.LauncherSettingsActivity::class.java)
                                    )
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            2 -> MGarmacDeviceAndVoicePanel(
                                onOpenDjConsole = { selectedTab = 3 },
                                modifier = Modifier.fillMaxSize()
                            )
                            3 -> DjMixerScreen(
                                onPickDeckAFile = { pickDeckALauncher.launch(arrayOf("audio/*")) },
                                onPickDeckBFile = { pickDeckBLauncher.launch(arrayOf("audio/*")) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}
