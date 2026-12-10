package com.tigerbeats.systemdolby

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import kotlin.math.roundToInt

private val DolbyStudioColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04131E),
    primaryContainer = Color(0xFF0B3552),
    onPrimaryContainer = Color(0xFFD6F1FF),
    secondary = Color(0xFFA78BFA),
    onSecondary = Color(0xFF140C29),
    tertiary = Color(0xFF34D399),
    background = Color(0xFF070B14),
    surface = Color(0xFF0C1220),
    surfaceVariant = Color(0xFF141D30),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF263550)
)

/**
 * Drop-in Material 3 Modal Bottom Sheet for controlling whole-device Dolby audio enhancement.
 *
 * Usage inside any Compose screen:
 * ```kotlin
 * if (showDolbySheet) {
 *     SystemDolbyControlSheet(onDismissRequest = { showDolbySheet = false })
 * }
 * ```
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SystemDolbyControlSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    MaterialTheme(colorScheme = DolbyStudioColorScheme) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
            modifier = modifier.testTag("dolby_control_sheet")
        ) {
            SystemDolbyControlContent(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            )
        }
    }
}

/**
 * Self-contained 1-screen Dolby Control Panel that can be embedded directly inside a screen,
 * dialog, or bottom sheet.
 */
@Composable
fun SystemDolbyControlContent(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by SystemDolbyEngine.state.collectAsStateWithLifecycle()

    LaunchedEffect(context) {
        SystemDolbyEngine.initialize(context)
    }

    val effectiveEqDb = remember(state.config, state.activeOutputDevice) {
        state.config.computeEffectiveEqDb(state.activeOutputDevice)
    }

    MaterialTheme(colorScheme = DolbyStudioColorScheme) {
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
                DolbyHeaderSection(
                    state = state,
                    onMasterToggle = { enabled ->
                        if (enabled) {
                            SystemDolbyEngine.start(context)
                        } else {
                            SystemDolbyEngine.stop(context)
                        }
                    }
                )

                DolbyEqCurveCard(
                    preset = state.config.preset,
                    eqGainsDb = effectiveEqDb,
                    isActive = state.isEnabled && !state.isPausedForCall
                )

                DolbyPresetSelector(
                    selected = state.config.preset,
                    onSelect = { preset ->
                        SystemDolbyEngine.setPreset(context, preset)
                    }
                )

                DolbySlidersCard(
                    virtualizerStrength = state.config.virtualizerStrength,
                    bassBoostStrength = state.config.bassBoostStrength,
                    onVirtualizerChange = { value ->
                        SystemDolbyEngine.setVirtualizerStrength(value, context)
                    },
                    onBassChange = { value ->
                        SystemDolbyEngine.setBassBoostStrength(value, context)
                    }
                )

                DolbyRoutingAndCompatibilityCard(
                    state = state,
                    onAutoDeviceToggle = { enabled ->
                        SystemDolbyEngine.setAutoDeviceTuning(context, enabled)
                    },
                    onCompatSession0Toggle = { enabled ->
                        SystemDolbyEngine.setCompatibilityMode(context, enabled)
                    },
                    onCopyAdbCommand = {
                        copyAdbCommand(context)
                    },
                    onRefreshDump = {
                        val granted = SystemDolbyEngine.refreshDumpPermissionStatus(context)
                        val msg = if (granted) "ADB DUMP permission active" else "ADB DUMP permission not granted yet"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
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

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DolbyHeaderSection(
    state: SystemDolbyState,
    onMasterToggle: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val statusColor = when {
        state.isPausedForCall -> Color(0xFFF59E0B)
        state.isEnabled && state.isServiceRunning -> colors.tertiary
        else -> colors.onSurfaceVariant
    }
    val statusLabel = when {
        state.isPausedForCall -> "PAUSED FOR CALL"
        state.isEnabled && state.isServiceRunning -> "SYSTEM-WIDE ACTIVE"
        else -> "STANDBY"
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.dp,
            color = if (state.isEnabled) colors.primary.copy(alpha = 0.45f) else colors.outline
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                        shape = RoundedCornerShape(14.dp),
                        color = colors.primaryContainer,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.SurroundSound,
                                contentDescription = "MGarmac-o System Engine",
                                tint = colors.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Tiger Beats MGarmac-o",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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
                    checked = state.isEnabled && state.isServiceRunning,
                    onCheckedChange = onMasterToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onPrimary,
                        checkedTrackColor = colors.primary
                    ),
                    modifier = Modifier.testTag("dolby_master_switch")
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
                        state.session0Attached -> "Global Mix"
                        state.activeSessionCount > 0 -> "${state.activeSessionCount} Apps"
                        else -> "-0.5 dB Limiter"
                    },
                    tint = if (state.isPausedForCall) Color(0xFFF59E0B) else colors.tertiary
                )
            }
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
private fun DolbyEqCurveCard(
    preset: DolbyPreset,
    eqGainsDb: FloatArray,
    isActive: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val lineColor = if (isActive) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f)
    val fillTop = lineColor.copy(alpha = if (isActive) 0.28f else 0.10f)
    val gridColor = colors.outline.copy(alpha = 0.55f)

    Card(
        shape = RoundedCornerShape(20.dp),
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
                Text(
                    text = "10-Band EQ + 3-Band MBC",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = preset.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Text(
                text = preset.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(86.dp)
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
                    drawCircle(color = lineColor, radius = 4.5f, center = pt)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                DolbyFrequencyBands.LABELS.forEach { freqLabel ->
                    Text(
                        text = freqLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DolbyPresetSelector(
    selected: DolbyPreset,
    onSelect: (DolbyPreset) -> Unit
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
            items(DolbyPreset.entries) { preset ->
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
                        .testTag("dolby_preset_${preset.name.lowercase()}")
                )
            }
        }
    }
}

@Composable
private fun DolbySlidersCard(
    virtualizerStrength: Int,
    bassBoostStrength: Int,
    onVirtualizerChange: (Int) -> Unit,
    onBassChange: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SliderControlRow(
                icon = Icons.Rounded.SurroundSound,
                title = "3D Spatial Surround",
                valuePercent = (virtualizerStrength / 10f).roundToInt(),
                sliderValue = virtualizerStrength / 1000f,
                onValueChange = { onVirtualizerChange((it * 1000f).roundToInt()) },
                accentColor = colors.primary,
                testTag = "dolby_virtualizer_slider"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            SliderControlRow(
                icon = Icons.Rounded.Equalizer,
                title = "Sub-Bass Punch",
                valuePercent = (bassBoostStrength / 10f).roundToInt(),
                sliderValue = bassBoostStrength / 1000f,
                onValueChange = { onBassChange((it * 1000f).roundToInt()) },
                accentColor = colors.secondary,
                testTag = "dolby_bass_slider"
            )
        }
    }
}

@Composable
private fun SliderControlRow(
    icon: ImageVector,
    title: String,
    valuePercent: Int,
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
                text = "$valuePercent%",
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
private fun DolbyRoutingAndCompatibilityCard(
    state: SystemDolbyState,
    onAutoDeviceToggle: (Boolean) -> Unit,
    onCompatSession0Toggle: (Boolean) -> Unit,
    onCopyAdbCommand: () -> Unit,
    onRefreshDump: () -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val adbCommand = remember(context.packageName) {
        SystemDolbyEngine.getAdbDumpCommand(context)
    }

    Card(
        shape = RoundedCornerShape(20.dp),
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
                title = "Auto Output-Device Tuning",
                subtitle = "Optimizes EQ & Surround for Speakers, Headphones & Bluetooth",
                checked = state.config.autoDeviceTuning,
                onCheckedChange = onAutoDeviceToggle,
                testTag = "dolby_auto_device_switch"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            SettingToggleRow(
                title = "Compatibility Mode (Session 0)",
                subtitle = "Global output-mix fallback for stubborn players & games",
                checked = state.config.compatibilityModeSession0,
                onCheckedChange = onCompatSession0Toggle,
                testTag = "dolby_compat_session0_switch"
            )

            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Optional ADB DUMP Discovery",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (state.hasDumpPermission) {
                                "Granted — deep session discovery active"
                            } else {
                                "Optional power-user grant to detect hidden audio sessions"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.hasDumpPermission) colors.tertiary else colors.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onRefreshDump,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("dolby_refresh_dump_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh DUMP permission status",
                            tint = colors.primary
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outline)
                ) {
                    Text(
                        text = adbCommand,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }

                OutlinedButton(
                    onClick = onCopyAdbCommand,
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("dolby_copy_adb_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy ADB command",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Copy ADB Command")
                }
            }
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

private fun presetIconFor(preset: DolbyPreset): ImageVector = when (preset) {
    DolbyPreset.CINEMA_3D -> Icons.Rounded.Movie
    DolbyPreset.MUSIC_STUDIO -> Icons.Rounded.MusicNote
    DolbyPreset.BASS_BEAST -> Icons.Rounded.Equalizer
    DolbyPreset.GAMING_3D -> Icons.Rounded.SportsEsports
    DolbyPreset.VOCAL_CLEAR -> Icons.Rounded.Mic
}

private fun deviceIconFor(device: AudioOutputDevice): ImageVector = when (device) {
    AudioOutputDevice.PHONE_SPEAKER -> Icons.Rounded.Speaker
    AudioOutputDevice.WIRED_HEADPHONES -> Icons.Rounded.Headphones
    AudioOutputDevice.BLUETOOTH -> Icons.Rounded.BluetoothAudio
    AudioOutputDevice.USB_OR_EXTERNAL -> Icons.Rounded.Usb
}

private fun copyAdbCommand(context: Context) {
    try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val cmd = SystemDolbyEngine.getAdbDumpCommand(context)
        clipboard.setPrimaryClip(ClipData.newPlainText("ADB DUMP Command", cmd))
        Toast.makeText(context, "ADB command copied to clipboard", Toast.LENGTH_SHORT).show()
    } catch (_: Throwable) {
        Toast.makeText(context, "Unable to copy command", Toast.LENGTH_SHORT).show()
    }
}
