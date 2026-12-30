package com.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils

/**
 * Flagship Theme Studio Activity — lets users customize every visual layer of TigerBeats Studio
 * while preserving all 5 original bespoke editions untouched.
 */
class ThemeStudioActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            val initialDraft = remember { CustomThemeStore.loadDraftOrActive(this) }
            val initialVault = remember { CustomThemeStore.loadVault(this) }
            ThemeStudioScreen(
                initialConfig = initialDraft,
                initialVault = initialVault,
                onBack = { finish() },
                onApplyCustom = { cfg ->
                    CustomThemeStore.saveAndApply(this, cfg, enable = true)
                    Toast.makeText(this, "Theme \"${cfg.name}\" applied everywhere", Toast.LENGTH_SHORT).show()
                    setResult(Activity.RESULT_OK)
                },
                onApplyOriginalPreset = { presetId ->
                    CustomThemeStore.clearActive(this, switchToPresetId = presetId)
                    val label = LiquidThemePalette.forTheme(presetId).displayLabel
                    Toast.makeText(this, "$label original edition restored", Toast.LENGTH_SHORT).show()
                    setResult(Activity.RESULT_OK)
                }
            )
        }
    }

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, ThemeStudioActivity::class.java)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}

private enum class ColorSlot(val label: String) {
    PRIMARY("Primary"),
    SECONDARY("Secondary"),
    TERTIARY("Accent 3"),
    BG_TOP("BG Top"),
    BG_BOT("BG End"),
    SURFACE("Glass")
}

private val ORIGINAL_PRESET_IDS = listOf(
    "obsidian-fury-armaco",
    "dark",
    "violet",
    "gold",
    "light",
    "winter"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeStudioScreen(
    initialConfig: CustomThemeStore.CustomThemeConfig,
    initialVault: List<CustomThemeStore.CustomThemeConfig>,
    onBack: () -> Unit,
    onApplyCustom: (CustomThemeStore.CustomThemeConfig) -> Unit,
    onApplyOriginalPreset: (String) -> Unit
) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(initialConfig) }
    var vault by remember { mutableStateOf(initialVault) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedSlot by remember { mutableStateOf(ColorSlot.PRIMARY) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var saveNameDraft by remember { mutableStateOf(draft.name) }
    var importJsonDraft by remember { mutableStateOf("") }

    val primary = parseComposeColor(draft.primaryAccent, Color(0xFF00F2FE))
    val secondary = parseComposeColor(draft.secondaryAccent, Color(0xFFA855F7))
    val tertiary = parseComposeColor(draft.tertiaryAccent, Color(0xFFFDE68A))
    val bgDeep = Color(0xFF060A13)
    val cardBg = Color(0xFF0E1526)

    val colorScheme = darkColorScheme(
        primary = primary,
        secondary = secondary,
        tertiary = tertiary,
        background = bgDeep,
        surface = cardBg,
        onBackground = Color(0xFFF1F5F9),
        onSurface = Color(0xFFF1F5F9)
    )

    fun slotValue(slot: ColorSlot): String = when (slot) {
        ColorSlot.PRIMARY -> draft.primaryAccent
        ColorSlot.SECONDARY -> draft.secondaryAccent
        ColorSlot.TERTIARY -> draft.tertiaryAccent
        ColorSlot.BG_TOP -> draft.bgStart
        ColorSlot.BG_BOT -> draft.bgEnd
        ColorSlot.SURFACE -> draft.surfaceTint
    }

    fun updateSlot(slot: ColorSlot, hex: String) {
        draft = when (slot) {
            ColorSlot.PRIMARY -> draft.copy(primaryAccent = hex, enabled = true)
            ColorSlot.SECONDARY -> draft.copy(secondaryAccent = hex, enabled = true)
            ColorSlot.TERTIARY -> draft.copy(tertiaryAccent = hex, enabled = true)
            ColorSlot.BG_TOP -> draft.copy(bgStart = hex, enabled = true)
            ColorSlot.BG_BOT -> draft.copy(bgEnd = hex, enabled = true)
            ColorSlot.SURFACE -> draft.copy(surfaceTint = hex, enabled = true)
        }
    }

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            containerColor = bgDeep,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Theme Studio",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Wide scope live · 6 originals preserved",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("theme_studio_back")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back"
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                saveNameDraft = draft.name
                                showSaveDialog = true
                            },
                            modifier = Modifier.testTag("theme_studio_save_icon")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BookmarkAdd,
                                contentDescription = "Save theme to vault",
                                tint = primary
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color(0xFF070C18),
                        titleContentColor = Color.White,
                        navigationIconContentColor = primary
                    )
                )
            },
            bottomBar = {
                Surface(
                    color = Color(0xFF080E1B),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                onApplyOriginalPreset(draft.basePresetId)
                                draft = CustomThemeStore.fromPreset(draft.basePresetId).copy(enabled = false)
                            },
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("theme_studio_reset")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color(0xFFE2E8F0))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reset", color = Color(0xFFE2E8F0), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = { onApplyCustom(draft) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = primary,
                                contentColor = if (ColorUtils.calculateLuminance(CustomThemeStore.parseColorSafe(draft.primaryAccent, 0)) > 0.45) Color(0xFF070B12) else Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("theme_studio_apply")
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Apply Live Everywhere", fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .widthIn(max = 680.dp)
            ) {
                // Live Hero Preview Card (pinned above tabs so every tweak is visible at 60fps!)
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    ThemeLivePreviewHero(config = draft)
                }

                // 4 Clean Tabs
                val tabs = listOf("Presets", "Colors", "Style", "Vault")
                PrimaryTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color(0xFF070C18),
                    contentColor = primary
                ) {
                    tabs.forEachIndexed { idx, title ->
                        Tab(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            text = {
                                Text(
                                    text = title,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.testTag("theme_tab_$idx")
                        )
                    }
                }

                // Scrollable tab panel
                AnimatedContent(
                    targetState = selectedTab,
                    label = "theme_tab_content",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) { tabIdx ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        when (tabIdx) {
                            0 -> PresetsTabContent(
                                draft = draft,
                                onSelectOriginal = { presetId ->
                                    onApplyOriginalPreset(presetId)
                                    draft = CustomThemeStore.fromPreset(presetId).copy(enabled = false)
                                },
                                onForkOriginal = { presetId ->
                                    draft = CustomThemeStore.fromPreset(presetId).copy(enabled = true)
                                    selectedTab = 1
                                },
                                onSelectStarter = { starter ->
                                    draft = starter.copy(id = "starter_remix_${System.currentTimeMillis()}", enabled = true)
                                }
                            )
                            1 -> ColorsTabContent(
                                draft = draft,
                                selectedSlot = selectedSlot,
                                onSelectSlot = { selectedSlot = it },
                                slotValue = slotValue(selectedSlot),
                                onColorChanged = { hex -> updateSlot(selectedSlot, hex) },
                                onSwapAccents = {
                                    draft = draft.copy(
                                        primaryAccent = draft.secondaryAccent,
                                        secondaryAccent = draft.primaryAccent,
                                        enabled = true
                                    )
                                },
                                onHarmonize = { harmony ->
                                    val newSec = CustomThemeStore.generateHarmonizedSecondary(draft.primaryAccent, harmony)
                                    val newTert = CustomThemeStore.generateHarmonizedSecondary(newSec, CustomThemeStore.ColorHarmony.ANALOGOUS)
                                    draft = draft.copy(secondaryAccent = newSec, tertiaryAccent = newTert, enabled = true)
                                },
                                onToggleLightMode = { light ->
                                    draft = if (light) {
                                        draft.copy(
                                            isLight = true,
                                            bgStart = "#FAF4F7",
                                            bgEnd = "#ECE2EB",
                                            surfaceTint = "#FFFFFF",
                                            glassOpacity = 0.80f,
                                            glowIntensity = 0.55f,
                                            enabled = true
                                        )
                                    } else {
                                        draft.copy(
                                            isLight = false,
                                            bgStart = "#0A1429",
                                            bgEnd = "#03060E",
                                            surfaceTint = "#101E3A",
                                            glassOpacity = 0.62f,
                                            glowIntensity = 0.95f,
                                            enabled = true
                                        )
                                    }
                                }
                            )
                            2 -> StyleTabContent(
                                draft = draft,
                                onUpdate = { draft = it.copy(enabled = true) }
                            )
                            3 -> VaultTabContent(
                                draft = draft,
                                vault = vault,
                                onSaveNew = {
                                    saveNameDraft = draft.name
                                    showSaveDialog = true
                                },
                                onLoadSaved = { item ->
                                    draft = item.copy(enabled = true)
                                    onApplyCustom(draft)
                                },
                                onDeleteSaved = { id ->
                                    vault = CustomThemeStore.deleteFromVault(context, id)
                                },
                                onExport = {
                                    val json = draft.exportCompactJson()
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("TigerBeats Theme Code", json))
                                    Toast.makeText(context, "Theme code copied to clipboard!", Toast.LENGTH_SHORT).show()
                                },
                                onOpenImport = {
                                    importJsonDraft = ""
                                    showImportDialog = true
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = cardBg,
            titleContentColor = Color.White,
            title = { Text("Save Custom Theme", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = saveNameDraft,
                    onValueChange = { saveNameDraft = it.take(28) },
                    label = { Text("Theme Name") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primary,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.24f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("theme_save_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val named = draft.copy(name = saveNameDraft.trim().ifEmpty { "My Signature" }, enabled = true)
                        draft = named
                        vault = CustomThemeStore.saveToVault(context, named)
                        onApplyCustom(named)
                        showSaveDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = primary),
                    modifier = Modifier.testTag("theme_save_confirm")
                ) { Text("Save & Apply", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Cancel", color = Color(0xFF94A3B8)) }
            }
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = cardBg,
            titleContentColor = Color.White,
            title = { Text("Import Theme Code", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = importJsonDraft,
                    onValueChange = { importJsonDraft = it.take(4096) },
                    label = { Text("Paste exported JSON code") },
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primary,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.24f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("theme_import_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parsed = CustomThemeStore.parseJson(importJsonDraft)
                        if (parsed != null) {
                            draft = parsed.copy(enabled = true)
                            onApplyCustom(draft)
                            showImportDialog = false
                        } else {
                            Toast.makeText(context, "Invalid theme code JSON", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = primary),
                    modifier = Modifier.testTag("theme_import_confirm")
                ) { Text("Import & Apply", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("Cancel", color = Color(0xFF94A3B8)) }
            }
        )
    }
}

@Composable
private fun PresetsTabContent(
    draft: CustomThemeStore.CustomThemeConfig,
    onSelectOriginal: (String) -> Unit,
    onForkOriginal: (String) -> Unit,
    onSelectStarter: (CustomThemeStore.CustomThemeConfig) -> Unit
) {
    SectionHeader(
        title = "Original Flagship Editions",
        subtitle = "All 6 signature themes preserved. Tap to apply pure, or Remix to customize."
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ORIGINAL_PRESET_IDS.forEach { presetId ->
            val spec = LiquidThemePalette.forTheme(presetId)
            val isPureActive = !draft.enabled && draft.basePresetId == spec.id
            val isBaseOfCustom = draft.enabled && draft.basePresetId == spec.id
            val accent = Color(spec.accentColor)
            val sec = Color(spec.secondaryAccentColor)

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF0E1629),
                border = BorderStroke(
                    width = if (isPureActive || isBaseOfCustom) 1.6.dp else 1.dp,
                    color = if (isPureActive || isBaseOfCustom) accent else Color.White.copy(alpha = 0.10f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectOriginal(presetId) }
                    .testTag("preset_original_$presetId")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(accent, sec)))
                            .border(1.5.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(spec.displayLabel, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                        Text(
                            text = when {
                                isPureActive -> "Active pure original"
                                isBaseOfCustom -> "Base architecture for remix"
                                else -> if (spec.isLightSystemBars) "Daylight porcelain" else "Dark liquid architecture"
                            },
                            color = if (isPureActive) accent else Color(0xFF94A3B8),
                            fontSize = 11.5.sp
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .clickable { onForkOriginal(presetId) }
                            .testTag("preset_remix_$presetId")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Remix", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    SectionHeader(
        title = "Designer Starter Palettes",
        subtitle = "Extra curated color-and-material combos ready to tweak in 1 tap."
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CustomThemeStore.starterPalettes.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { starter ->
                    val p = parseComposeColor(starter.primaryAccent)
                    val s = parseComposeColor(starter.secondaryAccent)
                    val selected = draft.enabled && draft.name == starter.name
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = parseComposeColor(starter.bgStart),
                        border = BorderStroke(if (selected) 1.6.dp else 1.dp, if (selected) p else Color.White.copy(alpha = 0.14f)),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onSelectStarter(starter) }
                            .testTag("starter_${starter.id}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Brush.linearGradient(listOf(p, s)))
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = starter.name,
                                color = if (starter.isLight) Color(0xFF0F172A) else Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (starter.isLight) "Light · ${starter.cornerRadiusPx}dp" else "Dark · ${starter.cornerRadiusPx}dp",
                                color = if (starter.isLight) Color(0xFF475569) else Color(0xFF94A3B8),
                                fontSize = 10.5.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorsTabContent(
    draft: CustomThemeStore.CustomThemeConfig,
    selectedSlot: ColorSlot,
    onSelectSlot: (ColorSlot) -> Unit,
    slotValue: String,
    onColorChanged: (String) -> Unit,
    onSwapAccents: () -> Unit,
    onHarmonize: (CustomThemeStore.ColorHarmony) -> Unit,
    onToggleLightMode: (Boolean) -> Unit
) {
    // 6-slot target selector
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ColorSlot.entries.forEach { slot ->
            val hex = when (slot) {
                ColorSlot.PRIMARY -> draft.primaryAccent
                ColorSlot.SECONDARY -> draft.secondaryAccent
                ColorSlot.TERTIARY -> draft.tertiaryAccent
                ColorSlot.BG_TOP -> draft.bgStart
                ColorSlot.BG_BOT -> draft.bgEnd
                ColorSlot.SURFACE -> draft.surfaceTint
            }
            val selected = slot == selectedSlot
            FilterChip(
                selected = selected,
                onClick = { onSelectSlot(slot) },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(parseComposeColor(hex))
                            .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                    )
                },
                label = { Text(slot.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = parseComposeColor(draft.primaryAccent).copy(alpha = 0.22f),
                    selectedLabelColor = Color.White,
                    containerColor = Color(0xFF10192D),
                    labelColor = Color(0xFFCBD5E1)
                ),
                modifier = Modifier.height(48.dp).testTag("color_slot_${slot.name.lowercase()}")
            )
        }
    }

    // Interactive HSV Picker
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF0E1629),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Editing: ${selectedSlot.label}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                TextButton(onClick = onSwapAccents, modifier = Modifier.testTag("color_swap_accents")) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Swap Accents", fontSize = 12.sp)
                }
            }
            InteractiveColorPicker(hexColor = slotValue, onColorChanged = onColorChanged)
        }
    }

    // Auto-Harmony Palette Generator
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF0E1629),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = parseComposeColor(draft.primaryAccent), modifier = Modifier.size(16.dp))
                Text("Auto-Harmony Generator", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CustomThemeStore.ColorHarmony.entries.forEach { h ->
                    OutlinedButton(
                        onClick = { onHarmonize(h) },
                        border = BorderStroke(1.dp, parseComposeColor(draft.primaryAccent).copy(alpha = 0.45f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text(h.label, color = Color(0xFFE2E8F0), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    // Light / Dark Mode Switch
    ToggleSettingCard(
        title = "Daylight Porcelain Mode",
        subtitle = "Switch backdrop & typography contrast between Dark and Light",
        checked = draft.isLight,
        accent = parseComposeColor(draft.primaryAccent),
        onCheckedChange = onToggleLightMode
    )
}

@Composable
private fun StyleTabContent(
    draft: CustomThemeStore.CustomThemeConfig,
    onUpdate: (CustomThemeStore.CustomThemeConfig) -> Unit
) {
    val accent = parseComposeColor(draft.primaryAccent)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF0E1629),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Glass & Material Physics", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            SliderControlRow(
                label = "Glass Opacity",
                valueLabel = "${(draft.glassOpacity * 100).toInt()}%",
                value = draft.glassOpacity,
                range = 0.18f..0.95f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(glassOpacity = it)) }
            )
            SliderControlRow(
                label = "Liquid Blur",
                valueLabel = "${draft.blurIntensity} px",
                value = draft.blurIntensity.toFloat(),
                range = 0f..32f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(blurIntensity = it.toInt())) }
            )
            SliderControlRow(
                label = "Neon Glow Strength",
                valueLabel = "${(draft.glowIntensity * 100).toInt()}%",
                value = draft.glowIntensity,
                range = 0f..1.5f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(glowIntensity = it)) }
            )
            SliderControlRow(
                label = "Corner Roundness",
                valueLabel = when {
                    draft.cornerRadiusPx <= 12 -> "Tactical ${draft.cornerRadiusPx}dp"
                    draft.cornerRadiusPx <= 22 -> "Balanced ${draft.cornerRadiusPx}dp"
                    else -> "Liquid ${draft.cornerRadiusPx}dp"
                },
                value = draft.cornerRadiusPx.toFloat(),
                range = 8f..32f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(cornerRadiusPx = it.toInt())) }
            )
            SliderControlRow(
                label = "Gradient Angle",
                valueLabel = "${draft.gradientAngle}°",
                value = draft.gradientAngle.toFloat(),
                range = 0f..360f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(gradientAngle = it.toInt())) }
            )
            SliderControlRow(
                label = "Rim Border Width",
                valueLabel = "${kotlin.math.round(draft.borderWidthPx * 10f) / 10f} px",
                value = draft.borderWidthPx,
                range = 0.5f..2.5f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(borderWidthPx = it)) }
            )
            SliderControlRow(
                label = "Typography Scale",
                valueLabel = "${(draft.textScale * 100).toInt()}%",
                value = draft.textScale,
                range = 0.90f..1.12f,
                accent = accent,
                onValueChange = { onUpdate(draft.copy(textScale = it)) }
            )
        }
    }

    ToggleSettingCard(
        title = "Illuminated Rim Borders",
        subtitle = "Crisp accent gradient edges around cards, docks, and modals",
        checked = draft.borderGlow,
        accent = accent,
        onCheckedChange = { onUpdate(draft.copy(borderGlow = it)) }
    )
    ToggleSettingCard(
        title = "Ambient Aurora Shimmer",
        subtitle = "Gentle living glow & vinyl animation across Studio surfaces",
        checked = draft.auroraAnimation,
        accent = accent,
        onCheckedChange = { onUpdate(draft.copy(auroraAnimation = it)) }
    )

    SectionHeader(
        title = "Theme Scope — Apply To",
        subtitle = "Choose exactly which surfaces inherit your custom palette, glass depth, borders, and font."
    )
    val allScopesOn = draft.applyToDeck && draft.applyToControls && draft.applyToNav &&
        draft.applyToModals && draft.applyToLibrary && draft.applyToLyrics && draft.applyToTypography
    OutlinedButton(
        onClick = {
            onUpdate(
                draft.copy(
                    applyToDeck = true,
                    applyToControls = true,
                    applyToNav = true,
                    applyToModals = true,
                    applyToLibrary = true,
                    applyToLyrics = true,
                    applyToTypography = true
                )
            )
        },
        enabled = !allScopesOn,
        border = BorderStroke(1.dp, if (allScopesOn) accent.copy(alpha = 0.25f) else accent.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .testTag("scope_enable_all")
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = if (allScopesOn) Color(0xFF94A3B8) else accent, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = if (allScopesOn) "Full-App Scope Enabled" else "Enable Full-App Scope",
            color = if (allScopesOn) Color(0xFF94A3B8) else Color.White,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleSettingCard(
            title = "Vinyl Deck & Player",
            subtitle = "Player stage, turntable chassis, glass card, and waveform backdrop",
            checked = draft.applyToDeck,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToDeck = it)) }
        )
        ToggleSettingCard(
            title = "Buttons & Progress Bars",
            subtitle = "Play orb, seek bars, utility pills, DAW action buttons, and active chips",
            checked = draft.applyToControls,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToControls = it)) }
        )
        ToggleSettingCard(
            title = "Nav Bar & Mini Player",
            subtitle = "Bottom navigation dock, active tab highlight, theme dock, and mini bar",
            checked = draft.applyToNav,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToNav = it)) }
        )
        ToggleSettingCard(
            title = "Modals, Settings & Toasts",
            subtitle = "Settings shell, account sheets, quick actions, and notification banners",
            checked = draft.applyToModals,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToModals = it)) }
        )
        ToggleSettingCard(
            title = "Library & YouTube Hub",
            subtitle = "Song rows, playlists, cinema hub cards, and online action tiles",
            checked = draft.applyToLibrary,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToLibrary = it)) }
        )
        ToggleSettingCard(
            title = "Lyrics & Audio Leveler",
            subtitle = "Synced lyrics stage, font chips, leveler fills, and EQ controls",
            checked = draft.applyToLyrics,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToLyrics = it)) }
        )
        ToggleSettingCard(
            title = "App-Wide Font Override",
            subtitle = "Apply selected typography & scale across titles, tabs, and studio cards",
            checked = draft.applyToTypography,
            accent = accent,
            onCheckedChange = { onUpdate(draft.copy(applyToTypography = it)) }
        )
    }

    SectionHeader(
        title = "Studio Typography",
        subtitle = "Bundled offline fonts applied across headers, titles, and cards."
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CustomThemeStore.FontStyle.entries.forEach { fontStyle ->
            val selected = draft.fontStyle == fontStyle.id
            val family = remember(fontStyle.id) { composeFontFamilyFor(fontStyle.id) }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (selected) accent.copy(alpha = 0.14f) else Color(0xFF0E1629),
                border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else Color.White.copy(alpha = 0.10f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onUpdate(draft.copy(fontStyle = fontStyle.id)) }
                    .testTag("font_style_${fontStyle.id}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(fontStyle.label, color = Color.White, fontFamily = family, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(fontStyle.subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp)
                    }
                    if (selected) {
                        Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultTabContent(
    draft: CustomThemeStore.CustomThemeConfig,
    vault: List<CustomThemeStore.CustomThemeConfig>,
    onSaveNew: () -> Unit,
    onLoadSaved: (CustomThemeStore.CustomThemeConfig) -> Unit,
    onDeleteSaved: (String) -> Unit,
    onExport: () -> Unit,
    onOpenImport: () -> Unit
) {
    val accent = parseComposeColor(draft.primaryAccent)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onSaveNew,
            colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.22f), contentColor = Color.White),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("vault_save_current")
        ) {
            Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Save Current", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onExport,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.height(48.dp).testTag("vault_export")
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy theme JSON", tint = Color(0xFFE2E8F0), modifier = Modifier.size(17.dp))
        }
        OutlinedButton(
            onClick = onOpenImport,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.height(48.dp).testTag("vault_import")
        ) {
            Icon(Icons.Rounded.Download, contentDescription = "Import theme JSON", tint = Color(0xFFE2E8F0), modifier = Modifier.size(17.dp))
        }
    }

    SectionHeader(
        title = "Your Saved Vault (${vault.size}/${CustomThemeStore.MAX_SAVED_THEMES})",
        subtitle = "Save multiple signature looks, swap anytime, or share JSON codes."
    )
    if (vault.isEmpty()) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF0E1629),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Palette, contentDescription = null, tint = accent.copy(alpha = 0.7f), modifier = Modifier.size(34.dp))
                Text("No saved custom themes yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("Craft a palette and tap Save Current to keep it in your vault.", color = Color(0xFF94A3B8), fontSize = 12.sp)
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            vault.forEach { item ->
                val p = parseComposeColor(item.primaryAccent)
                val s = parseComposeColor(item.secondaryAccent)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF0E1629),
                    border = BorderStroke(1.dp, if (draft.id == item.id) p else Color.White.copy(alpha = 0.10f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onLoadSaved(item) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(item.cornerRadiusPx.coerceIn(8, 19).dp))
                                .background(Brush.linearGradient(listOf(p, s)))
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${item.primaryAccent} · ${if (item.isLight) "Light" else "Dark"} · ${CustomThemeStore.resolveFont(item.fontStyle).label}",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { onDeleteSaved(item.id) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete ${item.name}", tint = Color(0xFFF87171))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
        Text(subtitle, color = Color(0xFF94A3B8), fontSize = 11.5.sp)
    }
}

@Composable
private fun SliderControlRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Color(0xFFE2E8F0), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Text(valueLabel, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }
}

@Composable
private fun ToggleSettingCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF0E1629),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Text(subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = accent,
                    uncheckedThumbColor = Color(0xFF94A3B8),
                    uncheckedTrackColor = Color(0xFF1E293B)
                )
            )
        }
    }
}
