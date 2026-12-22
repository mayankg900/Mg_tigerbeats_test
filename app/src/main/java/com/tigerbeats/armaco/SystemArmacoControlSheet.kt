package com.tigerbeats.armaco

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import com.example.UBlockLiteEngine
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.Handler
import android.os.Looper
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val ArmacoStudioColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04131E),
    primaryContainer = Color(0xFF0B3552),
    onPrimaryContainer = Color(0xFFD6F1FF),
    secondary = Color(0xFFFB7185),
    onSecondary = Color(0xFF2B0611),
    tertiary = Color(0xFF34D399),
    background = Color(0xFF060913),
    surface = Color(0xFF0B1120),
    surfaceVariant = Color(0xFF121C30),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF24344F)
)

/**
 * Drop-in Material 3 Modal Bottom Sheet for controlling whole-device MGarmac-o audio enhancement.
 *
 * Usage inside any Compose screen:
 * ```kotlin
 * if (showArmacoSheet) {
 *     SystemArmacoControlSheet(onDismissRequest = { showArmacoSheet = false })
 * }
 * ```
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SystemArmacoControlSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    MaterialTheme(colorScheme = ArmacoStudioColorScheme) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
            modifier = modifier.testTag("armaco_control_sheet")
        ) {
            SystemArmacoControlContent(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            )
        }
    }
}

/**
 * Self-contained 1-screen MGarmac-o 3D Control Panel that can be embedded directly inside a screen,
 * dialog, or bottom sheet.
 */
@Composable
fun SystemArmacoControlContent(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by SystemArmacoEngine.state.collectAsStateWithLifecycle()
    val soundTestPlayer = remember { ArmacoSoundTestPlayer() }
    val visualizerTelemetry by soundTestPlayer.telemetry.collectAsStateWithLifecycle()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var isSoundTesting by remember { mutableStateOf(false) }
    var selectedTestMode by remember { mutableStateOf(SoundTestMode.SONG_LOVER_HIFI) }

    LaunchedEffect(context) {
        SystemArmacoEngine.initialize(context)
    }

    // Always restore active DSP and stop sound test if the user leaves the screen
    DisposableEffect(Unit) {
        onDispose {
            soundTestPlayer.stop()
            if (SystemArmacoEngine.state.value.isCompareBypassActive) {
                SystemArmacoEngine.setCompareBypass(false)
            }
        }
    }

    val effectiveEqDb = remember(state.config, state.activeOutputDevice) {
        state.config.computeEffectiveEqDb(state.activeOutputDevice)
    }

    val effectiveRiseDb = remember(state.config, state.activeOutputDevice) {
        state.config.computeTotalCleanLiftDb(state.activeOutputDevice)
    }

    fun toggleSoundcheck(mode: SoundTestMode = selectedTestMode) {
        if (isSoundTesting) {
            soundTestPlayer.stop()
            isSoundTesting = false
        } else {
            isSoundTesting = true
            soundTestPlayer.start(mode) {
                mainHandler.post { isSoundTesting = false }
            }
        }
    }

    MaterialTheme(colorScheme = ArmacoStudioColorScheme) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ArmacoHeaderSection(
                    state = state,
                    effectiveRiseDb = effectiveRiseDb,
                    isSoundTesting = isSoundTesting,
                    onMasterToggle = { enabled ->
                        if (enabled) {
                            SystemArmacoEngine.start(context)
                        } else {
                            SystemArmacoEngine.stop(context)
                        }
                        MgArmacoTileService.requestSync(context)
                        MgArmacoPresetTileService.requestSync(context)
                    },
                    onCompareToggle = { bypass ->
                        SystemArmacoEngine.setCompareBypass(bypass)
                    },
                    onSoundTestToggle = { toggleSoundcheck(selectedTestMode) }
                )

                SongLoverModeCard(
                    state = state,
                    totalCleanLiftDb = effectiveRiseDb,
                    onActivateSongLover = {
                        SystemArmacoEngine.activateSongLoverMode(
                            context = context,
                            cleanBoostDb = if (state.config.preset == ArmacoPreset.SONG_LOVER) {
                                state.config.cleanQualityBoostDb
                            } else {
                                SystemArmacoConfig.PERFECT_SOUND_BOOST_DB
                            }
                        )
                    },
                    onCleanBoostChange = { db ->
                        SystemArmacoEngine.setCleanQualityBoostDb(db, context)
                    },
                    onHiResClarityToggle = { enabled ->
                        SystemArmacoEngine.setHiResClarityEnhancerEnabled(enabled, context)
                    }
                )

                SurroundVisualizerCard(
                    state = state,
                    telemetry = visualizerTelemetry,
                    selectedTestMode = selectedTestMode,
                    isSoundTesting = isSoundTesting,
                    totalCleanLiftDb = effectiveRiseDb,
                    onSelectTestMode = { mode ->
                        selectedTestMode = mode
                        if (isSoundTesting) {
                            soundTestPlayer.stop()
                            isSoundTesting = true
                            soundTestPlayer.start(mode) {
                                mainHandler.post { isSoundTesting = false }
                            }
                        }
                    },
                    onToggleSoundTest = { toggleSoundcheck(selectedTestMode) }
                )

                ArmacoPresetSelector(
                    selected = state.config.preset,
                    onSelect = { preset ->
                        SystemArmacoEngine.setPreset(context, preset)
                        MgArmacoTileService.requestSync(context)
                        MgArmacoPresetTileService.requestSync(context)
                    }
                )

                QuickSettingsAccessCard(
                    onAddPowerTile = { requestAddQuickTile(context, MgArmacoTileService::class.java, "MG ARMAC-O") },
                    onAddPresetTile = { requestAddQuickTile(context, MgArmacoPresetTileService::class.java, "ARMAC-O Preset") }
                )

                UBlockLiteShieldCard(context = context)

                LauncherShortcutsEntryCard(
                    onOpenLauncherSettings = {
                        context.startActivity(
                            android.content.Intent(context, com.example.LauncherSettingsActivity::class.java)
                        )
                    }
                )

                ArmacoSlidersCard(
                    surroundEnabled = state.config.surroundVirtualizerEnabled,
                    virtualizerStrength = state.config.virtualizerStrength,
                    volumeLevelerEnabled = state.config.volumeLevelerEnabled,
                    volumeLevelerStrength = state.config.volumeLevelerStrength,
                    effectiveRiseDb = effectiveRiseDb,
                    dialogueEnabled = state.config.dialogueEnhancerEnabled,
                    dialogueClarityStrength = state.config.dialogueClarityStrength,
                    bassBoostStrength = state.config.bassBoostStrength,
                    onSurroundToggle = { enabled ->
                        SystemArmacoEngine.setSurroundVirtualizerEnabled(enabled, context)
                    },
                    onVirtualizerChange = { value ->
                        SystemArmacoEngine.setVirtualizerStrength(value, context)
                    },
                    onVolumeLevelerToggle = { enabled ->
                        SystemArmacoEngine.setVolumeLevelerEnabled(enabled, context)
                    },
                    onVolumeLevelerChange = { value ->
                        SystemArmacoEngine.setVolumeLevelerStrength(value, context)
                    },
                    onDialogueToggle = { enabled ->
                        SystemArmacoEngine.setDialogueEnhancerEnabled(enabled, context)
                    },
                    onDialogueClarityChange = { value ->
                        SystemArmacoEngine.setDialogueClarityStrength(value, context)
                    },
                    onBassChange = { value ->
                        SystemArmacoEngine.setBassBoostStrength(value, context)
                    }
                )

                ArmacoEqCurveCard(
                    preset = state.config.preset,
                    eqGainsDb = effectiveEqDb,
                    customOffsetsDb = state.config.customEqOffsetsDb,
                    hasCustomTrim = state.config.hasCustomEqTrim,
                    isActive = state.isEnabled && !state.isPausedForCall && !state.isCompareBypassActive,
                    onCustomBandChange = { idx, gainDb ->
                        SystemArmacoEngine.setCustomEqBand(idx, gainDb, context)
                    },
                    onResetCustomEq = {
                        SystemArmacoEngine.resetCustomEq(context)
                    }
                )

                SystemAudioManagementCard(
                    state = state,
                    onWakeAudioEngine = {
                        if (!state.isServiceRunning || !state.isEnabled) {
                            SystemArmacoEngine.start(context)
                        } else {
                            SystemArmacoEngine.wakeAudioHalNow()
                        }
                    }
                )

                ArmacoRoutingAndCompatibilityCard(
                    state = state,
                    onAutoDeviceToggle = { enabled ->
                        SystemArmacoEngine.setAutoDeviceTuning(context, enabled)
                    },
                    onCompatSession0Toggle = { enabled ->
                        SystemArmacoEngine.setCompatibilityMode(context, enabled)
                    }
                )

                if (!state.lastError.isNullOrBlank()) {
                    Text(
                        text = state.lastError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("armaco_sop_copyright_footer")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "© ARMAC-O SOP · TigerBeats Studio",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Proprietary 32-Bit Float & Whole-Device Spatial Audio Engine · All Rights Reserved",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun ArmacoHeaderSection(
    state: SystemArmacoState,
    effectiveRiseDb: Float,
    isSoundTesting: Boolean,
    onMasterToggle: (Boolean) -> Unit,
    onCompareToggle: (Boolean) -> Unit,
    onSoundTestToggle: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val isLive = state.isEnabled && state.isServiceRunning
    val isActivelyProcessing = isLive && !state.isPausedForCall && !state.isCompareBypassActive
    val statusColor = when {
        state.isCompareBypassActive -> Color(0xFFF59E0B)
        state.isPausedForCall -> Color(0xFFF59E0B)
        isLive && state.isAudioEffectVerifiedActive -> colors.tertiary
        isLive -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val statusLabel = when {
        state.isCompareBypassActive -> "A/B COMPARE · ORIGINAL FLAT"
        state.isPausedForCall -> "PAUSED FOR CALL"
        isLive && state.isAudioEffectVerifiedActive -> "3D HARDWARE DSP LIVE"
        isLive -> "ARMED · READY FOR AUDIO"
        else -> "STANDBY"
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.2.dp,
            color = when {
                state.isCompareBypassActive -> Color(0xFFF59E0B).copy(alpha = 0.72f)
                isLive -> colors.primary.copy(alpha = 0.65f)
                else -> colors.outline
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            if (isActivelyProcessing) colors.primary.copy(alpha = 0.14f) else Color.Transparent,
                            Color.Transparent
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = if (isActivelyProcessing) colors.primaryContainer else colors.surface,
                        border = BorderStroke(
                            1.dp,
                            if (isActivelyProcessing) colors.primary.copy(alpha = 0.55f) else colors.outline
                        ),
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.SurroundSound,
                                contentDescription = "MG ARMAC-O System Engine",
                                tint = if (isActivelyProcessing) colors.primary else colors.onSurfaceVariant,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "TigerBeats MG ARMAC-O",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            LiveAcousticPulseBars(active = isActivelyProcessing || isSoundTesting)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Switch(
                    checked = isLive,
                    onCheckedChange = onMasterToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onPrimary,
                        checkedTrackColor = colors.primary
                    ),
                    modifier = Modifier.testTag("armaco_master_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InfoPill(
                    icon = deviceIconFor(state.activeOutputDevice),
                    text = state.activeOutputDeviceName,
                    tint = colors.primary,
                    modifier = Modifier.weight(1f)
                )
                InfoPill(
                    icon = if (state.isPausedForCall) Icons.Rounded.PhoneInTalk else Icons.Rounded.GraphicEq,
                    text = when {
                        state.isPausedForCall -> "Call Safe"
                        state.session0Attached && state.isAudioEffectVerifiedActive ->
                            String.format(Locale.US, "Global +%.1f dB", effectiveRiseDb)
                        state.activeSessionCount > 0 -> "${state.activeSessionCount} Apps Live"
                        else -> "-0.4 dBFS Safe"
                    },
                    tint = if (state.isPausedForCall) Color(0xFFF59E0B) else colors.tertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onSoundTestToggle,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isSoundTesting) colors.secondary.copy(alpha = 0.24f) else colors.surface,
                        contentColor = if (isSoundTesting) colors.secondary else colors.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("armaco_sound_test_button")
                ) {
                    Icon(
                        imageVector = if (isSoundTesting) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = if (isSoundTesting) "Stop 3D soundcheck" else "Play 3D soundcheck",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isSoundTesting) "Stop Test" else "3D Sound Test",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isLive) {
                    FilledTonalButton(
                        onClick = { onCompareToggle(!state.isCompareBypassActive) },
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (state.isCompareBypassActive) {
                                Color(0xFFF59E0B).copy(alpha = 0.24f)
                            } else {
                                colors.primaryContainer
                            },
                            contentColor = if (state.isCompareBypassActive) {
                                Color(0xFFFBBF24)
                            } else {
                                colors.onPrimaryContainer
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("armaco_ab_compare_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.CompareArrows,
                            contentDescription = "A/B Compare Original vs MG ARMAC-O",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isCompareBypassActive) "Back to 3D" else "Compare Flat",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (isLive && state.activeEngineSummary.isNotBlank()) {
                Text(
                    text = "Active Chain: ${state.activeEngineSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiveAcousticPulseBars(active: Boolean) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "mgarmac_pulse")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "mgarmac_phase"
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(14.dp)
    ) {
        for (i in 0 until 4) {
            val hFraction = if (active) {
                (0.32f + 0.68f * ((sin(phase + i * 1.15f) + 1f) * 0.5f)).coerceIn(0.25f, 1f)
            } else {
                0.22f
            }
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((14f * hFraction).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (active) colors.primary else colors.outline)
            )
        }
    }
}

@Composable
private fun InfoPill(
    icon: ImageVector,
    text: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ArmacoEqCurveCard(
    preset: ArmacoPreset,
    eqGainsDb: FloatArray,
    customOffsetsDb: List<Float>,
    hasCustomTrim: Boolean,
    isActive: Boolean,
    onCustomBandChange: (Int, Float) -> Unit,
    onResetCustomEq: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val lineColor = if (isActive) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f)
    val fillTop = lineColor.copy(alpha = if (isActive) 0.30f else 0.10f)
    val gridColor = colors.outline.copy(alpha = 0.55f)
    var showCustomEq by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "10-Band Pre/Post EQ + 3D MBC",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (hasCustomTrim) "${preset.displayName} · Custom Tuned" else preset.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                FilledTonalButton(
                    onClick = { showCustomEq = !showCustomEq },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (showCustomEq || hasCustomTrim) colors.primaryContainer else colors.surface,
                        contentColor = if (showCustomEq || hasCustomTrim) colors.onPrimaryContainer else colors.onSurfaceVariant
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("armaco_toggle_custom_eq_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Toggle custom 10-band equalizer",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showCustomEq) "Hide EQ" else "Tune 10-Band",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Text(
                text = preset.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(90.dp)
                    .padding(top = 4.dp)
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f

                // Zero-dB center line and +/-6 dB guides
                drawLine(gridColor, Offset(0f, midY), Offset(w, midY), strokeWidth = 1.5f)
                drawLine(gridColor.copy(alpha = 0.35f), Offset(0f, h * 0.25f), Offset(w, h * 0.25f), strokeWidth = 1f)
                drawLine(gridColor.copy(alpha = 0.35f), Offset(0f, h * 0.75f), Offset(w, h * 0.75f), strokeWidth = 1f)

                if (eqGainsDb.size < 2) return@Canvas
                val stepX = w / (eqGainsDb.size - 1)
                val points = eqGainsDb.mapIndexed { idx, db ->
                    val norm = ((db + 12f) / 24f).coerceIn(0.05f, 0.95f)
                    Offset(idx * stepX, h * (1f - norm))
                }

                val curvePath = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (i in 0 until points.lastIndex) {
                        val p0 = points[i]
                        val p1 = points[i + 1]
                        val ctrlX = (p0.x + p1.x) / 2f
                        cubicTo(ctrlX, p0.y, ctrlX, p1.y, p1.x, p1.y)
                    }
                }

                val fillPath = Path().apply {
                    addPath(curvePath)
                    lineTo(points.last().x, h)
                    lineTo(points.first().x, h)
                    close()
                }

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(listOf(fillTop, Color.Transparent))
                )
                drawPath(
                    path = curvePath,
                    color = lineColor,
                    style = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                for (pt in points) {
                    drawCircle(color = colors.surface, radius = 6.5f, center = pt)
                    drawCircle(color = lineColor, radius = 4.5f, center = pt)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ArmacoFrequencyBands.LABELS.forEach { freqLabel ->
                    Text(
                        text = freqLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = showCustomEq) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    HorizontalDivider(color = colors.outline.copy(alpha = 0.65f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Custom 10-Band Trim (-6 to +6 dB)",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = onResetCustomEq,
                            enabled = hasCustomTrim,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("armaco_reset_custom_eq_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Reset custom EQ flat",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset Flat", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    ArmacoFrequencyBands.LABELS.forEachIndexed { idx, label ->
                        val offset = customOffsetsDb.getOrElse(idx) { 0f }
                        val bandAccent = when {
                            idx <= 2 -> colors.secondary
                            idx in 3..6 -> colors.primary
                            else -> colors.tertiary
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.width(34.dp)
                            )
                            Slider(
                                value = offset,
                                onValueChange = { raw ->
                                    val snapped = (raw * 2f).roundToInt() / 2f
                                    onCustomBandChange(idx, snapped)
                                },
                                valueRange = -6f..6f,
                                colors = SliderDefaults.colors(
                                    thumbColor = bandAccent,
                                    activeTrackColor = bandAccent,
                                    inactiveTrackColor = colors.outline
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("armaco_custom_eq_band_$idx")
                            )
                            Text(
                                text = String.format(Locale.US, "%+.1f", offset),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = if (kotlin.math.abs(offset) >= 0.05f) bandAccent else colors.onSurfaceVariant,
                                modifier = Modifier.width(40.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArmacoPresetSelector(
    selected: ArmacoPreset,
    onSelect: (ArmacoPreset) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Acoustic Presets",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            items(ArmacoPreset.entries) { preset ->
                val isSelected = preset == selected
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelect(preset) },
                    label = {
                        Text(
                            text = preset.displayName,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = presetIconFor(preset),
                            contentDescription = preset.displayName,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("armaco_preset_${preset.name.lowercase()}")
                )
            }
        }
    }
}

@Composable
private fun SongLoverModeCard(
    state: SystemArmacoState,
    totalCleanLiftDb: Float,
    onActivateSongLover: () -> Unit,
    onCleanBoostChange: (Float) -> Unit,
    onHiResClarityToggle: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val config = state.config
    val isSongLoverActive = config.preset == ArmacoPreset.SONG_LOVER && state.isEnabled && state.isServiceRunning
    val boostDb = config.cleanQualityBoostDb
    val levelTierLabel = when {
        boostDb <= 0.25f -> "Reference Flat"
        boostDb <= 2.0f -> "Perfect Sound Level"
        boostDb <= 4.0f -> "Dynamic Rich Headroom"
        else -> "Max Clean Boost"
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.4.dp,
            brush = Brush.linearGradient(
                listOf(
                    if (isSongLoverActive) colors.secondary.copy(alpha = 0.85f) else colors.outline.copy(alpha = 0.9f),
                    if (isSongLoverActive) colors.primary.copy(alpha = 0.65f) else colors.outline.copy(alpha = 0.4f),
                    if (isSongLoverActive) colors.secondary.copy(alpha = 0.45f) else colors.outline.copy(alpha = 0.6f)
                )
            )
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            colors.secondary.copy(alpha = if (isSongLoverActive) 0.20f else 0.08f),
                            colors.primary.copy(alpha = if (isSongLoverActive) 0.08f else 0.02f),
                            Color.Transparent
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSongLoverActive) colors.secondary.copy(alpha = 0.22f) else colors.surface,
                        border = BorderStroke(
                            1.dp,
                            if (isSongLoverActive) colors.secondary.copy(alpha = 0.65f) else colors.outline
                        ),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Favorite,
                                contentDescription = "Song Lover Mode",
                                tint = if (isSongLoverActive) colors.secondary else colors.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Song Lover · Near-Ear HD",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Crystal vocals, velvet sub-bass & intimate zero-clip staging",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onActivateSongLover,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isSongLoverActive) colors.secondary.copy(alpha = 0.24f) else colors.primaryContainer,
                        contentColor = if (isSongLoverActive) colors.secondary else colors.onPrimaryContainer
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("song_lover_activate_button")
                ) {
                    Text(
                        text = if (isSongLoverActive) "Active" else "Enable",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Clean Quality Boost Slider (0.0 .. +6.0 dB) with brickwall zero-distortion headroom
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.HighQuality,
                            contentDescription = "Clean Quality Boost",
                            tint = colors.tertiary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = levelTierLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = String.format(Locale.US, "+%.1f dB (Total +%.1f dB)", boostDb, totalCleanLiftDb),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = colors.tertiary,
                        fontWeight = FontWeight.Bold
                    )
                }

                Slider(
                    value = boostDb.coerceIn(0f, SystemArmacoConfig.MAX_CLEAN_BOOST_DB),
                    onValueChange = { raw ->
                        val snapped = (raw * 2f).roundToInt() / 2f
                        onCleanBoostChange(snapped)
                    },
                    valueRange = 0f..SystemArmacoConfig.MAX_CLEAN_BOOST_DB,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.tertiary,
                        activeTrackColor = colors.tertiary,
                        inactiveTrackColor = colors.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("song_lover_clean_boost_slider")
                )

                // Quick-select clean headroom tiers (Perfect Level + More Without Distortion)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val tiers = listOf(
                        "Ref 0dB" to 0f,
                        "Perfect" to SystemArmacoConfig.PERFECT_SOUND_BOOST_DB,
                        "Rich +3.5" to 3.5f,
                        "Max +6dB" to 6.0f
                    )
                    tiers.forEach { (label, targetDb) ->
                        val isSelected = kotlin.math.abs(boostDb - targetDb) < 0.26f
                        FilledTonalButton(
                            onClick = { onCleanBoostChange(targetDb) },
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (isSelected) colors.tertiary.copy(alpha = 0.24f) else colors.surface,
                                contentColor = if (isSelected) colors.tertiary else colors.onSurfaceVariant
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("song_lover_tier_${targetDb.roundToInt()}")
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            SettingToggleRow(
                title = "Hi-Res Clarity Enhancer (-0.4 dBFS Anti-Clip)",
                subtitle = "Carves low-mid mud & lifts silky 8K–16K harmonics as boost increases so higher sound stays crystal-clear",
                checked = config.hiResClarityEnhancerEnabled,
                onCheckedChange = onHiResClarityToggle,
                testTag = "song_lover_hires_clarity_switch"
            )
        }
    }
}

@Composable
private fun ArmacoSlidersCard(
    surroundEnabled: Boolean,
    virtualizerStrength: Int,
    volumeLevelerEnabled: Boolean,
    volumeLevelerStrength: Int,
    effectiveRiseDb: Float,
    dialogueEnabled: Boolean,
    dialogueClarityStrength: Int,
    bassBoostStrength: Int,
    onSurroundToggle: (Boolean) -> Unit,
    onVirtualizerChange: (Int) -> Unit,
    onVolumeLevelerToggle: (Boolean) -> Unit,
    onVolumeLevelerChange: (Int) -> Unit,
    onDialogueToggle: (Boolean) -> Unit,
    onDialogueClarityChange: (Int) -> Unit,
    onBassChange: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Precision Audio Enhancers",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            ToggleableSliderControlRow(
                icon = Icons.Rounded.SurroundSound,
                title = "Surround Virtualizer",
                subtitle = "360° L/R Bark-band spatial stage + hardware virtualizer",
                enabled = surroundEnabled,
                onEnabledChange = onSurroundToggle,
                valueLabel = if (surroundEnabled) "${(virtualizerStrength / 10f).roundToInt()}%" else "OFF",
                sliderValue = virtualizerStrength / 1000f,
                onValueChange = { onVirtualizerChange((it * 1000f).roundToInt()) },
                accentColor = colors.primary,
                switchTestTag = "armaco_surround_switch",
                sliderTestTag = "armaco_virtualizer_slider"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            ToggleableSliderControlRow(
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                title = "Volume Leveler",
                subtitle = "3-band upward MBC leveling with -0.4 dBFS zero-clip safety",
                enabled = volumeLevelerEnabled,
                onEnabledChange = onVolumeLevelerToggle,
                valueLabel = if (volumeLevelerEnabled) {
                    String.format(Locale.US, "%d%% (+%.1f dB)", (volumeLevelerStrength / 10f).roundToInt(), effectiveRiseDb)
                } else {
                    "OFF"
                },
                sliderValue = volumeLevelerStrength / 1000f,
                onValueChange = { onVolumeLevelerChange((it * 1000f).roundToInt()) },
                accentColor = colors.tertiary,
                switchTestTag = "armaco_volume_leveler_switch",
                sliderTestTag = "armaco_volume_rise_slider"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            ToggleableSliderControlRow(
                icon = Icons.Rounded.RecordVoiceOver,
                title = "Dialogue Enhancer",
                subtitle = "Sculpts 1 kHz–4 kHz vocal core & de-masks muddy room rumble",
                enabled = dialogueEnabled,
                onEnabledChange = onDialogueToggle,
                valueLabel = if (dialogueEnabled) "${(dialogueClarityStrength / 10f).roundToInt()}%" else "OFF",
                sliderValue = dialogueClarityStrength / 1000f,
                onValueChange = { onDialogueClarityChange((it * 1000f).roundToInt()) },
                accentColor = Color(0xFFA78BFA),
                switchTestTag = "armaco_dialogue_switch",
                sliderTestTag = "armaco_dialogue_slider"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            SliderControlRow(
                icon = Icons.Rounded.Equalizer,
                title = "Sub-Bass Punch",
                valueLabel = "${(bassBoostStrength / 10f).roundToInt()}%",
                sliderValue = bassBoostStrength / 1000f,
                onValueChange = { onBassChange((it * 1000f).roundToInt()) },
                accentColor = colors.secondary,
                testTag = "armaco_bass_slider"
            )
        }
    }
}

@Composable
private fun ToggleableSliderControlRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    valueLabel: String,
    sliderValue: Float,
    onValueChange: (Float) -> Unit,
    accentColor: Color,
    switchTestTag: String,
    sliderTestTag: String
) {
    val activeTint = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = activeTint,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.padding(end = 8.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = activeTint,
                    fontWeight = FontWeight.Bold
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onEnabledChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = accentColor
                    ),
                    modifier = Modifier.testTag(switchTestTag)
                )
            }
        }

        Slider(
            value = sliderValue.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sliderTestTag)
        )
    }
}

@Composable
private fun SliderControlRow(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    sliderValue: Float,
    onValueChange: (Float) -> Unit,
    accentColor: Color,
    testTag: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge,
                color = accentColor,
                fontWeight = FontWeight.Bold
            )
        }

        Slider(
            value = sliderValue.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )
    }
}

@Composable
private fun ArmacoRoutingAndCompatibilityCard(
    state: SystemArmacoState,
    onAutoDeviceToggle: (Boolean) -> Unit,
    onCompatSession0Toggle: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingToggleRow(
                title = "Global Mix (Session 0 — Recommended)",
                subtitle = "Enhances YouTube, Spotify, Netflix, Reels & games immediately without restarting apps",
                checked = state.config.compatibilityModeSession0,
                onCheckedChange = onCompatSession0Toggle,
                testTag = "armaco_compat_session0_switch"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            SettingToggleRow(
                title = "Auto Output-Device Tuning",
                subtitle = "Optimizes EQ, Virtual Bass & Surround for Speakers, Headphones & Bluetooth",
                checked = state.config.autoDeviceTuning,
                onCheckedChange = onAutoDeviceToggle,
                testTag = "armaco_auto_device_switch"
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

private fun presetIconFor(preset: ArmacoPreset): ImageVector = when (preset) {
    ArmacoPreset.SONG_LOVER -> Icons.Rounded.Favorite
    ArmacoPreset.CINEMA_3D -> Icons.Rounded.Movie
    ArmacoPreset.MUSIC_STUDIO -> Icons.Rounded.MusicNote
    ArmacoPreset.BASS_BEAST -> Icons.Rounded.Equalizer
    ArmacoPreset.GAMING_3D -> Icons.Rounded.SportsEsports
    ArmacoPreset.VOCAL_CLEAR -> Icons.Rounded.Mic
}

private fun deviceIconFor(device: AudioOutputDevice): ImageVector = when (device) {
    AudioOutputDevice.PHONE_SPEAKER -> Icons.Rounded.Speaker
    AudioOutputDevice.WIRED_HEADPHONES -> Icons.Rounded.Headphones
    AudioOutputDevice.BLUETOOTH -> Icons.Rounded.BluetoothAudio
    AudioOutputDevice.USB_OR_EXTERNAL -> Icons.Rounded.Usb
}

@Composable
private fun QuickSettingsAccessCard(
    onAddPowerTile: () -> Unit,
    onAddPresetTile: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.15.dp,
            brush = Brush.linearGradient(
                listOf(
                    colors.primary.copy(alpha = 0.58f),
                    colors.outline.copy(alpha = 0.55f),
                    colors.tertiary.copy(alpha = 0.45f)
                )
            )
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(colors.primary.copy(alpha = 0.10f), Color.Transparent)
                    )
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Quick Settings Shade Access",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Toggle MG ARMAC-O ON/OFF or switch presets anytime from Android Quick Settings. Long-press a tile to open options.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onAddPowerTile,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("qs_add_power_tile_button")
                ) {
                    Text(
                        text = "+ Power Tile",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = onAddPresetTile,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("qs_add_preset_tile_button")
                ) {
                    Text(
                        text = "+ Preset Tile",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun LauncherShortcutsEntryCard(
    onOpenLauncherSettings: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.example.R.string.launcher_card_cta_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(com.example.R.string.launcher_card_cta_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = onOpenLauncherSettings,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("open_launcher_settings_button")
            ) {
                Text(
                    text = "Manage Launcher Icons",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun UBlockLiteShieldCard(context: Context) {
    val colors = MaterialTheme.colorScheme
    var config by remember { mutableStateOf(UBlockLiteEngine.ensureLoaded(context)) }
    var sessionBlocked by remember { mutableStateOf(UBlockLiteEngine.getSessionBlockedCount()) }
    var lifetimeBlocked by remember { mutableStateOf(UBlockLiteEngine.getLifetimeBlockedCount()) }

    LaunchedEffect(context) {
        config = UBlockLiteEngine.ensureLoaded(context)
        sessionBlocked = UBlockLiteEngine.getSessionBlockedCount()
        lifetimeBlocked = UBlockLiteEngine.getLifetimeBlockedCount()
    }

    val accent = if (config.enabled) colors.tertiary else colors.onSurfaceVariant
    val ruleCount = remember(config) { config.activeRuleCount() }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.dp,
            color = if (config.enabled) colors.tertiary.copy(alpha = 0.45f) else colors.outline.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("armaco_ublock_lite_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = "uBlock Lite Ad Shield",
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "uBlock Lite Ad Shield",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface
                        )
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = accent.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = if (config.enabled) config.mode.label.uppercase(Locale.ROOT) else "OFF",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "$sessionBlocked blocked now · $lifetimeBlocked lifetime · $ruleCount active rules",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { enabled ->
                        config = UBlockLiteEngine.updateConfig(context) { it.copy(enabled = enabled) }
                        sessionBlocked = UBlockLiteEngine.getSessionBlockedCount()
                        lifetimeBlocked = UBlockLiteEngine.getLifetimeBlockedCount()
                        Toast.makeText(
                            context,
                            if (enabled) "uBlock Lite Ad Shield ON (${config.mode.label})" else "uBlock Lite Ad Shield OFF",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.testTag("armaco_ublock_lite_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onPrimary,
                        checkedTrackColor = colors.tertiary,
                        uncheckedThumbColor = colors.onSurfaceVariant,
                        uncheckedTrackColor = colors.surface
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                UBlockLiteEngine.FilterMode.entries.forEach { mode ->
                    val selected = config.enabled && config.mode == mode
                    FilterChip(
                        selected = selected,
                        onClick = {
                            config = UBlockLiteEngine.updateConfig(context) {
                                it.copy(enabled = true, mode = mode)
                            }
                            sessionBlocked = UBlockLiteEngine.getSessionBlockedCount()
                            lifetimeBlocked = UBlockLiteEngine.getLifetimeBlockedCount()
                        },
                        label = {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.tertiary.copy(alpha = 0.22f),
                            selectedLabelColor = colors.tertiary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colors.outline,
                            selectedBorderColor = colors.tertiary.copy(alpha = 0.65f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("armaco_ublock_mode_${mode.id}")
                    )
                }
            }

            Text(
                text = "Turn Ad Shield OFF if a website or video stream triggers bot verification or stops loading.",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

private fun requestAddQuickTile(context: Context, serviceClass: Class<*>, label: String) {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        try {
            val sbm = context.getSystemService(android.app.StatusBarManager::class.java)
            if (sbm != null) {
                val component = android.content.ComponentName(context.applicationContext, serviceClass)
                val icon = android.graphics.drawable.Icon.createWithResource(context, com.example.R.drawable.ic_stat_tigerbeats)
                sbm.requestAddTileService(
                    component,
                    label,
                    icon,
                    context.mainExecutor
                ) { result ->
                    val msg = when (result) {
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "$label added to Quick Settings"
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "$label is already in Quick Settings"
                        else -> "Swipe down Quick Settings → Edit to add $label"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                return
            }
        } catch (_: Exception) {}
    }
    Toast.makeText(
        context,
        "Swipe down Quick Settings → Edit (pencil icon) → drag \"$label\" into active tiles",
        Toast.LENGTH_LONG
    ).show()
}
