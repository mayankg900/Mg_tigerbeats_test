package com.tigerbeats.armaco

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.EnergySavingsLeaf
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

// Scoped exclusively to MGarmac-o System Lab — never alters the main TigerBeats Studio theme.
private object LiquidGlassSysPalette {
    val DeepNight = Color(0xFF040811)
    val OceanGlass = Color(0xFF091426)
    val CyanRefract = Color(0xFF38BDF8)
    val TealGlow = Color(0xFF2DD4BF)
    val MintGlow = Color(0xFF22E58B)
    val AmberGlow = Color(0xFFFFB020)
    val CoralAlert = Color(0xFFFB7185)
    val IndigoPool = Color(0xFF6366F1)
    val TextPrimary = Color(0xFFF4F8FF)
    val TextSecondary = Color(0xFF9FB4CC)
    val TextDim = Color(0xFF6E84A0)
}

/**
 * Frosted Liquid Glass System Lab & Optimization Settings for MGarmac-o.
 *
 * Strictly scoped visual upgrade matching calm liquid-glass dark design:
 * layered translucent glass panes, diagonal specular rim strokes, ambient aurora light pools,
 * inner top-edge light reflections, glowing telemetry ring gauges, and non-root safe controls.
 */
@Composable
fun MGarmacSystemLabScreen(
    onOpenSoundEngine: () -> Unit,
    onOpenLauncherSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val telemetry by MGarmacSystemOptimizer.telemetry.collectAsStateWithLifecycle()
    val perfMode by MGarmacSystemOptimizer.performanceMode.collectAsStateWithLifecycle()
    val glassTheme by MGarmacSystemOptimizer.glassTheme.collectAsStateWithLifecycle()
    val lastCleaned by MGarmacSystemOptimizer.lastCleanedLabel.collectAsStateWithLifecycle()
    val boostBarState by FloatingBoostBarController.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        MGarmacSystemOptimizer.initialize(context)
        FloatingBoostBarController.syncFromSystem(context)
    }

    // Re-check overlay permission automatically when returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                FloatingBoostBarController.syncFromSystem(context)
                MGarmacSystemOptimizer.refreshTelemetry(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isCrisp = glassTheme == GlassSurfaceTheme.HIGH_CONTRAST

    // Calm breathing ambient light drift behind the frosted glass panes
    val infiniteTransition = rememberInfiniteTransition(label = "liquid_glass_ambient")
    val drift by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "aurora_drift"
    )

    // Honest live system health indicator derived purely from real hardware readings
    val healthStatus = when {
        telemetry.isLowMemory || telemetry.ramUsedPercent >= 88 || telemetry.batteryTempCelsius >= 43f ->
            Triple("Heavy Load", LiquidGlassSysPalette.CoralAlert, "Trim memory or cool device")
        telemetry.ramUsedPercent >= 74 || telemetry.batteryTempCelsius >= 39f || telemetry.storageUsedPercent >= 90 ->
            Triple("Warm / Busy", LiquidGlassSysPalette.AmberGlow, "Clean cache for extra headroom")
        else ->
            Triple("Optimal", LiquidGlassSysPalette.MintGlow, "All vitals look smooth & cool")
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = if (isCrisp) {
                        listOf(Color(0xFF03060C), Color(0xFF07111F), Color(0xFF040811))
                    } else {
                        listOf(LiquidGlassSysPalette.DeepNight, LiquidGlassSysPalette.OceanGlass, Color(0xFF050B16))
                    }
                )
            )
            .drawBehind {
                val orbAlpha = if (isCrisp) 0.14f else 0.24f
                // Top-left cyan refraction pool
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(LiquidGlassSysPalette.CyanRefract.copy(alpha = orbAlpha), Color.Transparent),
                        center = Offset(size.width * (0.14f + drift * 0.08f), size.height * (0.08f + drift * 0.03f)),
                        radius = size.width * 0.72f
                    ),
                    radius = size.width * 0.72f,
                    center = Offset(size.width * (0.14f + drift * 0.08f), size.height * (0.08f + drift * 0.03f))
                )
                // Mid-right teal/mint glass pool
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(LiquidGlassSysPalette.TealGlow.copy(alpha = orbAlpha * 0.8f), Color.Transparent),
                        center = Offset(size.width * (0.92f - drift * 0.07f), size.height * (0.42f - drift * 0.04f)),
                        radius = size.width * 0.68f
                    ),
                    radius = size.width * 0.68f,
                    center = Offset(size.width * (0.92f - drift * 0.07f), size.height * (0.42f - drift * 0.04f))
                )
                // Bottom-left soft indigo depth pool
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(LiquidGlassSysPalette.IndigoPool.copy(alpha = orbAlpha * 0.7f), Color.Transparent),
                        center = Offset(size.width * 0.22f, size.height * (0.86f - drift * 0.05f)),
                        radius = size.width * 0.66f
                    ),
                    radius = size.width * 0.66f,
                    center = Offset(size.width * 0.22f, size.height * (0.86f - drift * 0.05f))
                )
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Hero Frosted Glass Header + Live Health Capsule + Glass Finish Toggle
            LiquidGlassPane(
                isCrisp = isCrisp,
                accentTint = healthStatus.second
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassIconOrb(
                        icon = Icons.Rounded.AutoAwesome,
                        tint = LiquidGlassSysPalette.CyanRefract,
                        sizeDp = 46
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "MGarmac-o Lab",
                                color = LiquidGlassSysPalette.TextPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 18.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            GlassStatusCapsule(
                                label = healthStatus.first,
                                tint = healthStatus.second
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = healthStatus.third,
                            color = LiquidGlassSysPalette.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.07f),
                        border = BorderStroke(
                            width = 1.dp,
                            brush = Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.35f),
                                    LiquidGlassSysPalette.CyanRefract.copy(alpha = 0.35f),
                                    Color.White.copy(alpha = 0.06f)
                                )
                            )
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable {
                                MGarmacSystemOptimizer.refreshTelemetry(context)
                                Toast.makeText(context, "Vitals refreshed", Toast.LENGTH_SHORT).show()
                            }
                            .testTag("sys_lab_refresh_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh live system vitals",
                                tint = LiquidGlassSysPalette.CyanRefract,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Frosted pill tray: Calm Glass vs Crisp Dark
                GlassPillTray(isCrisp = isCrisp) {
                    GlassSurfaceTheme.entries.forEach { style ->
                        val selected = glassTheme == style
                        val pillBg by animateColorAsState(
                            targetValue = if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent,
                            label = "glass_style_bg"
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = pillBg,
                            border = if (selected) {
                                BorderStroke(
                                    1.dp,
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.48f),
                                            LiquidGlassSysPalette.CyanRefract.copy(alpha = 0.6f)
                                        )
                                    )
                                )
                            } else null,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable { MGarmacSystemOptimizer.setGlassTheme(context, style) }
                                .testTag("sys_lab_theme_${style.id}")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = style.label,
                                    color = if (selected) LiquidGlassSysPalette.TextPrimary else LiquidGlassSysPalette.TextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            // 2B. Floating Edge Boost Toggle Bar Control Card (MohaLab Boost-style overlay)
            LiquidGlassPane(
                isCrisp = isCrisp,
                accentTint = if (boostBarState.isRunning) LiquidGlassSysPalette.MintGlow else LiquidGlassSysPalette.CyanRefract
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassIconOrb(
                        icon = Icons.Rounded.Layers,
                        tint = if (boostBarState.isRunning) LiquidGlassSysPalette.MintGlow else LiquidGlassSysPalette.CyanRefract,
                        sizeDp = 40
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Edge Toggle Bar",
                                color = LiquidGlassSysPalette.TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            GlassStatusCapsule(
                                label = when {
                                    boostBarState.isRunning -> "ACTIVE"
                                    !boostBarState.hasOverlayPermission -> "PERMISSION"
                                    else -> "OFF"
                                },
                                tint = when {
                                    boostBarState.isRunning -> LiquidGlassSysPalette.MintGlow
                                    !boostBarState.hasOverlayPermission -> LiquidGlassSysPalette.AmberGlow
                                    else -> LiquidGlassSysPalette.TextSecondary
                                }
                            )
                        }
                        Text(
                            text = if (boostBarState.hasOverlayPermission) {
                                "Floating frosted handle for live vitals, modes & quick toggles"
                            } else {
                                "Grant 'Display over other apps' to float over other apps"
                            },
                            color = LiquidGlassSysPalette.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    }
                    Switch(
                        checked = boostBarState.isRunning,
                        onCheckedChange = { enable ->
                            if (enable) {
                                FloatingBoostBarController.start(context)
                            } else {
                                FloatingBoostBarController.stop(context)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF04131E),
                            checkedTrackColor = LiquidGlassSysPalette.MintGlow,
                            uncheckedTrackColor = Color.White.copy(alpha = 0.14f)
                        ),
                        modifier = Modifier.testTag("edge_boost_bar_switch")
                    )
                }

                if (!boostBarState.hasOverlayPermission) {
                    Spacer(modifier = Modifier.height(10.dp))
                    GlassActionButton(
                        label = "Grant Overlay Access",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        accent = LiquidGlassSysPalette.AmberGlow,
                        filled = true,
                        onClick = { FloatingBoostBarController.requestOverlayPermission(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edge_boost_grant_overlay_button")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Edge Side Switcher (Left / Right)
                GlassPillTray(isCrisp = isCrisp) {
                    BoostBarEdge.entries.forEach { side ->
                        val selected = boostBarState.edge == side
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) LiquidGlassSysPalette.CyanRefract.copy(alpha = 0.22f) else Color.Transparent,
                            border = if (selected) BorderStroke(
                                1.dp,
                                Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.45f), LiquidGlassSysPalette.CyanRefract))
                            ) else null,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { FloatingBoostBarController.setEdge(context, side) }
                                .testTag("edge_boost_side_${side.id}")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = side.label,
                                    color = if (selected) LiquidGlassSysPalette.TextPrimary else LiquidGlassSysPalette.TextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Handle Metric Selector (Hz | RAM % | Temp °C)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BoostBarHandleMetric.entries.forEach { metric ->
                        val selected = boostBarState.metric == metric
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (selected) LiquidGlassSysPalette.TealGlow.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.05f),
                            border = BorderStroke(
                                1.dp,
                                if (selected) LiquidGlassSysPalette.TealGlow else Color.White.copy(alpha = 0.12f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable { FloatingBoostBarController.setMetric(context, metric) }
                                .testTag("edge_boost_metric_${metric.id}")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = metric.label,
                                    color = if (selected) LiquidGlassSysPalette.TealGlow else LiquidGlassSysPalette.TextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Slim Compact Handle",
                        color = LiquidGlassSysPalette.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Switch(
                        checked = boostBarState.compactHandle,
                        onCheckedChange = { FloatingBoostBarController.setCompact(context, it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF04131E),
                            checkedTrackColor = LiquidGlassSysPalette.CyanRefract,
                            uncheckedTrackColor = Color.White.copy(alpha = 0.14f)
                        ),
                        modifier = Modifier.testTag("edge_boost_compact_switch")
                    )
                }
            }

            // 2. Luminous Liquid-Glass Telemetry Ring Gauges
            LiquidGlassPane(isCrisp = isCrisp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "LIVE VITALS",
                        color = LiquidGlassSysPalette.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    GlassStatusCapsule(
                        label = "${telemetry.refreshRateHz.roundToInt()} Hz Live",
                        tint = LiquidGlassSysPalette.CyanRefract
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val ramColor = when {
                        telemetry.ramUsedPercent >= 85 -> LiquidGlassSysPalette.CoralAlert
                        telemetry.ramUsedPercent >= 70 -> LiquidGlassSysPalette.AmberGlow
                        else -> LiquidGlassSysPalette.CyanRefract
                    }
                    LiquidTelemetryGauge(
                        label = "RAM",
                        valueText = "${telemetry.ramUsedPercent}%",
                        subText = "${telemetry.ramAvailableMb} MB",
                        progress = telemetry.ramUsedPercent / 100f,
                        accent = ramColor,
                        modifier = Modifier.weight(1f)
                    )
                    LiquidTelemetryGauge(
                        label = "STORAGE",
                        valueText = "${telemetry.storageUsedPercent}%",
                        subText = String.format(Locale.US, "%.1f GB", telemetry.storageFreeGb),
                        progress = telemetry.storageUsedPercent / 100f,
                        accent = if (telemetry.storageUsedPercent >= 88) LiquidGlassSysPalette.CoralAlert else LiquidGlassSysPalette.MintGlow,
                        modifier = Modifier.weight(1f)
                    )
                    val tempLabel = if (telemetry.batteryTempCelsius > 0f) {
                        String.format(Locale.US, "%.1f°C", telemetry.batteryTempCelsius)
                    } else "${telemetry.batteryPercent}%"
                    val battColor = when {
                        telemetry.batteryTempCelsius >= 42f -> LiquidGlassSysPalette.CoralAlert
                        telemetry.batteryTempCelsius >= 38f -> LiquidGlassSysPalette.AmberGlow
                        else -> LiquidGlassSysPalette.TealGlow
                    }
                    LiquidTelemetryGauge(
                        label = "BATTERY",
                        valueText = "${telemetry.batteryPercent}%",
                        subText = if (telemetry.isCharging) "⚡ $tempLabel" else tempLabel,
                        progress = telemetry.batteryPercent / 100f,
                        accent = battColor,
                        modifier = Modifier.weight(1f)
                    )
                    val hzFraction = (telemetry.refreshRateHz / telemetry.maxSupportedRefreshRateHz.coerceAtLeast(60f))
                        .coerceIn(0.25f, 1f)
                    LiquidTelemetryGauge(
                        label = "DISPLAY",
                        valueText = "${telemetry.refreshRateHz.roundToInt()}Hz",
                        subText = "Max ${telemetry.maxSupportedRefreshRateHz.roundToInt()}Hz",
                        progress = hzFraction,
                        accent = LiquidGlassSysPalette.CyanRefract,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 3. Liquid-Glass Segmented Performance Profile Switcher
            LiquidGlassPane(
                isCrisp = isCrisp,
                accentTint = when (perfMode) {
                    MGarmacPerformanceMode.POWER_SAVE -> LiquidGlassSysPalette.MintGlow
                    MGarmacPerformanceMode.BALANCED -> LiquidGlassSysPalette.CyanRefract
                    MGarmacPerformanceMode.PERFORMANCE -> LiquidGlassSysPalette.AmberGlow
                }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassIconOrb(
                        icon = Icons.Rounded.Speed,
                        tint = LiquidGlassSysPalette.CyanRefract,
                        sizeDp = 34
                    )
                    Column {
                        Text(
                            text = "Performance Profile",
                            color = LiquidGlassSysPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Tunes MGarmac-o routing & GPU video enhance live",
                            color = LiquidGlassSysPalette.TextDim,
                            fontSize = 11.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                GlassPillTray(isCrisp = isCrisp) {
                    MGarmacPerformanceMode.entries.forEach { mode ->
                        val active = perfMode == mode
                        val modeAccent = when (mode) {
                            MGarmacPerformanceMode.POWER_SAVE -> LiquidGlassSysPalette.MintGlow
                            MGarmacPerformanceMode.BALANCED -> LiquidGlassSysPalette.CyanRefract
                            MGarmacPerformanceMode.PERFORMANCE -> LiquidGlassSysPalette.AmberGlow
                        }
                        val bgColor by animateColorAsState(
                            targetValue = if (active) modeAccent.copy(alpha = 0.2f) else Color.Transparent,
                            label = "perf_mode_glass_bg"
                        )
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = bgColor,
                            border = if (active) {
                                BorderStroke(
                                    1.2.dp,
                                    Brush.linearGradient(
                                        listOf(Color.White.copy(alpha = 0.45f), modeAccent.copy(alpha = 0.85f))
                                    )
                                )
                            } else null,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 58.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { MGarmacSystemOptimizer.applyPerformanceMode(context, mode) }
                                .testTag("sys_lab_mode_${mode.id}")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = when (mode) {
                                        MGarmacPerformanceMode.POWER_SAVE -> Icons.Rounded.EnergySavingsLeaf
                                        MGarmacPerformanceMode.BALANCED -> Icons.Rounded.Tune
                                        MGarmacPerformanceMode.PERFORMANCE -> Icons.Rounded.Bolt
                                    },
                                    contentDescription = mode.label,
                                    tint = if (active) modeAccent else LiquidGlassSysPalette.TextDim,
                                    modifier = Modifier.size(19.dp)
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = mode.label,
                                    color = if (active) LiquidGlassSysPalette.TextPrimary else LiquidGlassSysPalette.TextSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = perfMode.summary,
                    color = LiquidGlassSysPalette.TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }

            // 4. Frosted Cleaner & Memory Lab
            LiquidGlassPane(
                isCrisp = isCrisp,
                accentTint = LiquidGlassSysPalette.MintGlow
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassIconOrb(
                        icon = Icons.Rounded.CleaningServices,
                        tint = LiquidGlassSysPalette.MintGlow,
                        sizeDp = 40
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cleaner & Memory Lab",
                            color = LiquidGlassSysPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = lastCleaned ?: "Verified in-app cache only — zero fake boosts",
                            color = LiquidGlassSysPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    GlassStatusCapsule(
                        label = MGarmacSystemOptimizer.formatBytes(telemetry.appCacheBytes),
                        tint = LiquidGlassSysPalette.MintGlow
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassActionButton(
                        label = "Clean Cache",
                        icon = Icons.Rounded.Storage,
                        accent = LiquidGlassSysPalette.MintGlow,
                        filled = true,
                        onClick = {
                            val res = MGarmacSystemOptimizer.cleanAppCache(context)
                            val msg = if (res.bytesFreed > 0L) {
                                "Verified freed ${MGarmacSystemOptimizer.formatBytes(res.bytesFreed)}"
                            } else {
                                "App cache is already clean"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sys_lab_clean_cache_button")
                    )
                    GlassActionButton(
                        label = "Trim Memory",
                        icon = Icons.Rounded.Memory,
                        accent = LiquidGlassSysPalette.CyanRefract,
                        filled = false,
                        onClick = {
                            val mem = MGarmacSystemOptimizer.trimMemoryAndMeasure(context)
                            val msg = if (mem.deltaMb > 0L) {
                                "Memory trimmed (+${mem.deltaMb} MB free)"
                            } else {
                                "Memory trimmed (${mem.availableAfterMb} MB free)"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sys_lab_trim_memory_button")
                    )
                }
            }

            // 5. System Tweaks & Focus Shortcuts (Liquid Glass List Pane)
            LiquidGlassPane(isCrisp = isCrisp) {
                Text(
                    text = "SYSTEM TWEAKS & FOCUS",
                    color = LiquidGlassSysPalette.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
                Spacer(modifier = Modifier.height(8.dp))

                LiquidTweakRow(
                    icon = Icons.Rounded.Speed,
                    iconTint = LiquidGlassSysPalette.CyanRefract,
                    title = "Display Refresh Rate",
                    subtitle = "Lock max smoothness (${telemetry.maxSupportedRefreshRateHz.roundToInt()} Hz supported)",
                    badge = "${telemetry.refreshRateHz.roundToInt()} Hz",
                    onClick = { MGarmacSystemOptimizer.openDisplaySettings(context) },
                    testTag = "sys_tweak_refresh_rate"
                )
                GlassHairlineDivider()
                LiquidTweakRow(
                    icon = Icons.Rounded.DoNotDisturbOn,
                    iconTint = if (telemetry.isDndActive) LiquidGlassSysPalette.MintGlow else LiquidGlassSysPalette.AmberGlow,
                    title = "Focus Mode / Do Not Disturb",
                    subtitle = "Silence calls & popups during DJ sets or movies",
                    badge = if (telemetry.isDndActive) "ON" else "OFF",
                    onClick = { MGarmacSystemOptimizer.openDndSettings(context) },
                    testTag = "sys_tweak_dnd"
                )
                GlassHairlineDivider()
                LiquidTweakRow(
                    icon = Icons.Rounded.Dns,
                    iconTint = LiquidGlassSysPalette.TealGlow,
                    title = "Private DNS (Ad-Free Network)",
                    subtitle = "Copy DNS host & jump straight to Network settings",
                    badge = telemetry.privateDnsLabel.take(12),
                    onClick = {
                        MGarmacSystemOptimizer.copyDnsHostAndOpenSettings(context, "dns.adguard-dns.com")
                    },
                    testTag = "sys_tweak_private_dns"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 48.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassDnsChip(
                        label = "AdGuard DNS",
                        accent = LiquidGlassSysPalette.MintGlow,
                        onClick = {
                            MGarmacSystemOptimizer.copyDnsHostAndOpenSettings(context, "dns.adguard-dns.com")
                        },
                        testTag = "sys_dns_copy_adguard"
                    )
                    GlassDnsChip(
                        label = "Cloudflare 1.1.1.1",
                        accent = LiquidGlassSysPalette.CyanRefract,
                        onClick = {
                            MGarmacSystemOptimizer.copyDnsHostAndOpenSettings(context, "one.one.one.one")
                        },
                        testTag = "sys_dns_copy_cloudflare"
                    )
                }
                GlassHairlineDivider()
                LiquidTweakRow(
                    icon = Icons.Rounded.TouchApp,
                    iconTint = LiquidGlassSysPalette.AmberGlow,
                    title = "Animations & Touch Speed",
                    subtitle = "Set Window/Animator scale to 0.5× in Developer Options",
                    badge = String.format(Locale.US, "%.1f×", telemetry.animatorScale),
                    onClick = { MGarmacSystemOptimizer.openDeveloperSettings(context) },
                    testTag = "sys_tweak_animations"
                )
                GlassHairlineDivider()
                LiquidTweakRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    iconTint = LiquidGlassSysPalette.MintGlow,
                    title = "Unrestricted Audio Background",
                    subtitle = "Keep MGarmac-o active when screen locks",
                    badge = "Battery",
                    onClick = { MGarmacSystemOptimizer.openBatteryOptimizationSettings(context) },
                    testTag = "sys_tweak_battery"
                )
                GlassHairlineDivider()
                LiquidTweakRow(
                    icon = Icons.Rounded.Settings,
                    iconTint = LiquidGlassSysPalette.TextSecondary,
                    title = "App Storage & Permissions",
                    subtitle = "System-level permissions, storage & default handlers",
                    badge = "System",
                    onClick = { MGarmacSystemOptimizer.openAppDetailsSettings(context) },
                    testTag = "sys_tweak_app_info"
                )
            }

            // 6. Floating Glass Quick-Jump Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassActionButton(
                    label = "Sound Engine",
                    icon = Icons.Rounded.Tune,
                    accent = LiquidGlassSysPalette.CyanRefract,
                    filled = false,
                    onClick = onOpenSoundEngine,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sys_lab_open_sound_engine")
                )
                GlassActionButton(
                    label = "App Settings",
                    icon = Icons.Rounded.Settings,
                    accent = LiquidGlassSysPalette.TealGlow,
                    filled = false,
                    onClick = onOpenLauncherSettings,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sys_lab_open_app_settings")
                )
            }

            Text(
                text = "MGarmac-o Liquid Glass • Non-root safe • Real Android telemetry",
                color = LiquidGlassSysPalette.TextDim,
                fontSize = 10.sp,
                letterSpacing = 0.4.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 10.dp)
            )
        }
    }
}

/**
 * Multi-layer frosted liquid-glass pane with diagonal specular rim border
 * and subtle top-edge light reflection shimmer.
 */
@Composable
private fun LiquidGlassPane(
    isCrisp: Boolean,
    accentTint: Color? = null,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    val fillBrush = Brush.linearGradient(
        colors = if (isCrisp) {
            listOf(
                Color(0xFF16243A).copy(alpha = 0.86f),
                Color(0xFF0C1524).copy(alpha = 0.88f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.11f),
                Color.White.copy(alpha = 0.035f),
                Color(0xFF38BDF8).copy(alpha = 0.055f)
            )
        }
    )
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (isCrisp) 0.42f else 0.34f),
            (accentTint ?: LiquidGlassSysPalette.CyanRefract).copy(alpha = if (isCrisp) 0.45f else 0.22f),
            Color.White.copy(alpha = 0.05f),
            Color.White.copy(alpha = if (isCrisp) 0.2f else 0.12f)
        )
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fillBrush)
            .border(BorderStroke(1.dp, borderBrush), shape)
    ) {
        // Specular top-edge reflection highlight strip (signature liquid-glass detail)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 24.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = if (isCrisp) 0.65f else 0.5f),
                            (accentTint ?: Color.White).copy(alpha = 0.32f),
                            Color.Transparent
                        )
                    )
                )
        )
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun GlassPillTray(
    isCrisp: Boolean,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = if (isCrisp) 0.42f else 0.26f))
            .border(
                1.dp,
                Color.White.copy(alpha = if (isCrisp) 0.16f else 0.1f),
                RoundedCornerShape(18.dp)
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun GlassIconOrb(
    icon: ImageVector,
    tint: Color,
    sizeDp: Int
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        tint.copy(alpha = 0.26f),
                        Color.White.copy(alpha = 0.05f)
                    )
                )
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.42f),
                        tint.copy(alpha = 0.45f),
                        Color.Transparent
                    )
                ),
                CircleShape
            )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size((sizeDp * 0.5f).dp)
        )
    }
}

@Composable
private fun GlassStatusCapsule(
    label: String,
    tint: Color
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(
            0.9.dp,
            Brush.horizontalGradient(
                listOf(Color.White.copy(alpha = 0.3f), tint.copy(alpha = 0.55f))
            )
        )
    ) {
        Text(
            text = label,
            color = tint,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun GlassActionButton(
    label: String,
    icon: ImageVector,
    accent: Color,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape,
        color = if (filled) accent.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.06f),
        border = BorderStroke(
            1.dp,
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.38f),
                    accent.copy(alpha = if (filled) 0.72f else 0.42f),
                    Color.White.copy(alpha = 0.08f)
                )
            )
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color = if (filled) accent else LiquidGlassSysPalette.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GlassHairlineDivider() {
    HorizontalDivider(
        color = Color.White.copy(alpha = 0.08f),
        modifier = Modifier.padding(vertical = 2.dp)
    )
}

@Composable
private fun LiquidTelemetryGauge(
    label: String,
    valueText: String,
    subText: String,
    progress: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val animatedSweep by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f) * 296f,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "liquid_gauge_$label"
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.padding(horizontal = 2.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 6.dp.toPx()
                val inset = stroke / 2f + 2.dp.toPx()
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                val topLeft = Offset(inset, inset)

                // Soft frosted inner glass disk
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.14f), Color.White.copy(alpha = 0.03f)),
                        center = center,
                        radius = size.minDimension * 0.42f
                    ),
                    radius = size.minDimension * 0.42f,
                    center = center
                )

                // Translucent track arc
                drawArc(
                    color = Color.White.copy(alpha = 0.1f),
                    startAngle = 122f,
                    sweepAngle = 296f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )

                // Soft glow halo underneath active progress arc
                drawArc(
                    color = accent.copy(alpha = 0.28f),
                    startAngle = 122f,
                    sweepAngle = animatedSweep.coerceAtLeast(4f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke + 5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Crisp bright progress arc
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(accent, Color.White.copy(alpha = 0.9f), accent)
                    ),
                    startAngle = 122f,
                    sweepAngle = animatedSweep.coerceAtLeast(4f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
            Text(
                text = valueText,
                color = LiquidGlassSysPalette.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp,
                maxLines = 1
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = label,
            color = LiquidGlassSysPalette.TextSecondary,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            letterSpacing = 0.8.sp
        )
        Text(
            text = subText,
            color = accent,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LiquidTweakRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    badge: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassIconOrb(icon = icon, tint = iconTint, sizeDp = 36)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = LiquidGlassSysPalette.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = LiquidGlassSysPalette.TextSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                lineHeight = 14.sp
            )
        }
        GlassStatusCapsule(label = badge, tint = iconTint)
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = "Open $title",
            tint = LiquidGlassSysPalette.TextDim,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun GlassDnsChip(
    label: String,
    accent: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(
            0.9.dp,
            Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.34f), accent.copy(alpha = 0.55f)))
        ),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = "Copy $label",
                tint = accent,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                color = accent,
                fontWeight = FontWeight.SemiBold,
                fontSize = 10.sp
            )
        }
    }
}
