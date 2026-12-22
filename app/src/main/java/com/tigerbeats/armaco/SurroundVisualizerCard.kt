package com.tigerbeats.armaco

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Interactive 360° Surround Soundstage Visualizer + Multi-Mode Studio Soundcheck Card.
 *
 * Displays live acoustic stage width, front vocal focus, sub-bass halo, L/R spatial lobes,
 * and zero-clip brickwall headroom telemetry (`-0.4 dBFS · 0% Clip`) responding smoothly to
 * both active DSP settings and real-time [SurroundVisualizerTelemetry].
 */
@Composable
internal fun SurroundVisualizerCard(
    state: SystemArmacoState,
    telemetry: SurroundVisualizerTelemetry,
    selectedTestMode: SoundTestMode,
    isSoundTesting: Boolean,
    totalCleanLiftDb: Float,
    onSelectTestMode: (SoundTestMode) -> Unit,
    onToggleSoundTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val config = state.config
    val isLive = state.isEnabled && state.isServiceRunning && !state.isPausedForCall && !state.isCompareBypassActive
    val visualActive = isLive || isSoundTesting

    val stageWidthPct = if (config.surroundVirtualizerEnabled) {
        (config.computeEffectiveVirtualizer(state.activeOutputDevice) / 10f).roundToInt()
    } else {
        0
    }
    val vocalFocusPct = if (config.dialogueEnhancerEnabled) {
        (config.dialogueClarityStrength / 10f).roundToInt()
    } else {
        0
    }
    val bassPct = (config.computeEffectiveBassBoost(state.activeOutputDevice) / 10f).roundToInt()

    val orbitAngle: Float
    val breathePulse: Float
    if (visualActive) {
        val infiniteTransition = rememberInfiniteTransition(label = "surround_radar_anim")
        val animOrbit by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 5200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radar_orbit"
        )
        val animBreathe by infiniteTransition.animateFloat(
            initialValue = 0.88f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "radar_breathe"
        )
        orbitAngle = animOrbit
        breathePulse = animBreathe
    } else {
        orbitAngle = 0f
        breathePulse = 1f
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(
            width = 1.1.dp,
            color = if (visualActive) colors.primary.copy(alpha = 0.55f) else colors.outline
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SurroundSound,
                        contentDescription = "3D Surround Visualizer",
                        tint = if (visualActive) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "360° Surround Soundstage Visualizer",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                state.isCompareBypassActive -> "Bypassed — Flat Stereo Reference"
                                isSoundTesting -> "Live Audition: ${selectedTestMode.displayName}"
                                state.hasControlLoss -> "Conflict — Another Audio App Took Control"
                                isLive && state.nativeSpatializerActive ->
                                    "Native Spatial Audio Active · ${state.activeOutputDevice.displayName}"
                                isLive && config.surroundVirtualizerEnabled ->
                                    "Subtle Stereo Stage · ${state.activeOutputDevice.displayName}"
                                isLive -> "Stereo Direct · Surround Virtualizer Off"
                                else -> "Standby — Enable Engine or Run Soundcheck"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                state.hasControlLoss -> colors.error
                                visualActive -> colors.primary
                                else -> colors.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val badgeText = when {
                    isSoundTesting -> "LIVE PCM"
                    state.hasControlLoss -> "OEM TAKEN"
                    state.usingDynamicsProcessing -> "-0.4 dBFS"
                    isLive -> "LEGACY EQ"
                    else -> "STANDBY"
                }
                val badgeTint = when {
                    state.hasControlLoss -> colors.error
                    visualActive -> colors.tertiary
                    else -> colors.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (visualActive || state.hasControlLoss) badgeTint.copy(alpha = 0.16f) else colors.surface,
                    border = BorderStroke(
                        1.dp,
                        if (visualActive || state.hasControlLoss) badgeTint.copy(alpha = 0.5f) else colors.outline
                    )
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = badgeTint,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // 360° Holographic Soundstage Radar Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                if (visualActive) colors.primary.copy(alpha = 0.14f) else colors.surface,
                                colors.background
                            )
                        )
                    )
                    .testTag("surround_visualizer_canvas"),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(172.dp)
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val maxRadius = minOf(size.width, size.height) * 0.43f

                    val stageNorm = (stageWidthPct / 100f).coerceIn(0f, 1f)
                    val vocalNorm = (vocalFocusPct / 100f).coerceIn(0f, 1f)
                    val bassNorm = (bassPct / 100f).coerceIn(0f, 1f)
                    val boostNorm = config.cleanBoostNorm
                    val liveMod = if (telemetry.isLiveAudioSignal) 1f else 0f

                    val dynBass = if (telemetry.isLiveAudioSignal) {
                        (0.35f + telemetry.bassEnergy * 0.65f) * (0.5f + 0.5f * bassNorm)
                    } else if (visualActive) {
                        (0.32f + 0.42f * bassNorm) * breathePulse
                    } else {
                        0.18f
                    }

                    val dynLeft = if (telemetry.isLiveAudioSignal) {
                        (0.35f + telemetry.leftStageEnergy * 0.65f) * (0.45f + 0.55f * stageNorm)
                    } else if (visualActive) {
                        (0.30f + 0.58f * stageNorm) * (0.94f + 0.06f * sin(orbitAngle))
                    } else {
                        0.22f
                    }

                    val dynRight = if (telemetry.isLiveAudioSignal) {
                        (0.35f + telemetry.rightStageEnergy * 0.65f) * (0.45f + 0.55f * stageNorm)
                    } else if (visualActive) {
                        (0.30f + 0.58f * stageNorm) * (0.94f + 0.06f * cos(orbitAngle))
                    } else {
                        0.22f
                    }

                    val dynVocal = if (telemetry.isLiveAudioSignal) {
                        (0.30f + telemetry.vocalCenterEnergy * 0.70f) * (0.45f + 0.55f * vocalNorm)
                    } else if (visualActive) {
                        (0.26f + 0.54f * vocalNorm) * breathePulse
                    } else {
                        0.18f
                    }

                    val dynAir = if (telemetry.isLiveAudioSignal) {
                        (0.28f + telemetry.airShimmerEnergy * 0.72f)
                    } else if (visualActive && config.hiResClarityEnhancerEnabled) {
                        0.32f + 0.48f * boostNorm
                    } else {
                        0.16f
                    }

                    // 1) Concentric acoustic range rings + axis crosshairs
                    val ringColor = colors.outline.copy(alpha = 0.65f)
                    for (step in 1..3) {
                        drawCircle(
                            color = ringColor,
                            radius = maxRadius * (step / 3f),
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.4f)
                        )
                    }
                    drawLine(
                        color = ringColor.copy(alpha = 0.45f),
                        start = Offset(cx - maxRadius * 1.32f, cy),
                        end = Offset(cx + maxRadius * 1.32f, cy),
                        strokeWidth = 1.2f
                    )
                    drawLine(
                        color = ringColor.copy(alpha = 0.45f),
                        start = Offset(cx, cy - maxRadius * 1.05f),
                        end = Offset(cx, cy + maxRadius * 1.05f),
                        strokeWidth = 1.2f
                    )

                    // 2) Sub-Bass warm aura (bottom-rear + center anchor)
                    if (visualActive) {
                        val bassRadius = maxRadius * (0.34f + 0.52f * dynBass)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    colors.secondary.copy(alpha = 0.30f * dynBass.coerceIn(0.2f, 1f)),
                                    Color.Transparent
                                ),
                                center = Offset(cx, cy),
                                radius = bassRadius.coerceAtLeast(10f)
                            ),
                            radius = bassRadius,
                            center = Offset(cx, cy)
                        )
                    }

                    // 3) 360° Polar Acoustic Soundfield Polygon (18 radial lobes)
                    val lobeCount = 24
                    val fieldPath = Path()
                    val xStretch = 1.0f + 0.34f * stageNorm
                    for (i in 0 until lobeCount) {
                        val theta = (i.toFloat() / lobeCount.toFloat()) * (2.0 * PI).toFloat() - (PI / 2.0).toFloat()
                        val cosT = cos(theta)
                        val sinT = sin(theta)

                        // Map directional acoustic zones:
                        // Top (-Y) = Front Dialogue/Vocal, Left (-X) = Left Stage, Right (+X) = Right Stage, Bottom (+Y) = Rear Surround + Sub
                        val frontWeight = (-sinT).coerceAtLeast(0f)
                        val rearWeight = sinT.coerceAtLeast(0f)
                        val leftWeight = (-cosT).coerceAtLeast(0f)
                        val rightWeight = cosT.coerceAtLeast(0f)

                        val harmonicRipple = if (visualActive) {
                            0.055f * sin(theta * 3f + orbitAngle * 2f) +
                                0.035f * cos(theta * 5f - orbitAngle * 1.5f) * (0.5f + 0.5f * liveMod)
                        } else {
                            0f
                        }

                        val radialGain = (
                            0.26f +
                                frontWeight * (0.44f * dynVocal + 0.16f * dynAir) +
                                leftWeight * (0.58f * dynLeft) +
                                rightWeight * (0.58f * dynRight) +
                                rearWeight * (0.34f * dynBass + 0.24f * stageNorm) +
                                harmonicRipple
                            ).coerceIn(0.20f, 1.02f)

                        val px = cx + cosT * maxRadius * radialGain * xStretch
                        val py = cy + sinT * maxRadius * radialGain
                        if (i == 0) {
                            fieldPath.moveTo(px, py)
                        } else {
                            fieldPath.lineTo(px, py)
                        }
                    }
                    fieldPath.close()

                    val primaryStroke = if (visualActive) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f)
                    drawPath(
                        path = fieldPath,
                        brush = Brush.radialGradient(
                            colors = listOf(
                                primaryStroke.copy(alpha = if (visualActive) 0.34f else 0.10f),
                                colors.tertiary.copy(alpha = if (visualActive) 0.14f else 0.04f),
                                Color.Transparent
                            ),
                            center = Offset(cx, cy),
                            radius = (maxRadius * 1.25f).coerceAtLeast(10f)
                        )
                    )
                    drawPath(
                        path = fieldPath,
                        color = primaryStroke,
                        style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )

                    // 4) Vocal Center Presence Beam (top) when Dialogue Enhancer is ON
                    if (visualActive && config.dialogueEnhancerEnabled) {
                        val vocalTipY = cy - maxRadius * (0.40f + 0.56f * dynVocal)
                        drawLine(
                            color = colors.onPrimaryContainer.copy(alpha = 0.88f),
                            start = Offset(cx, cy - 12f),
                            end = Offset(cx, vocalTipY),
                            strokeWidth = 4.2f,
                            cap = StrokeCap.Round
                        )
                        drawCircle(
                            color = colors.onPrimaryContainer,
                            radius = 6.5f,
                            center = Offset(cx, vocalTipY)
                        )
                    }

                    // 5) Orbital 3D Spatial Sound Source Marker
                    if (visualActive && config.surroundVirtualizerEnabled) {
                        val markerAngle = if (telemetry.isLiveAudioSignal) {
                            // Map panPosition (-1..+1) onto front hemisphere (-PI..0)
                            (-PI / 2.0 + telemetry.panPosition * (PI * 0.44)).toFloat()
                        } else {
                            orbitAngle
                        }
                        val mx = cx + cos(markerAngle) * maxRadius * (0.68f + 0.24f * stageNorm) * xStretch
                        val my = cy + sin(markerAngle) * maxRadius * 0.78f
                        drawCircle(
                            color = colors.tertiary.copy(alpha = 0.32f),
                            radius = 14f,
                            center = Offset(mx, my)
                        )
                        drawCircle(
                            color = colors.tertiary,
                            radius = 6.5f,
                            center = Offset(mx, my)
                        )
                    }

                    // 6) Listener Sweet-Spot Core
                    drawCircle(
                        color = colors.surface,
                        radius = 14f,
                        center = Offset(cx, cy)
                    )
                    drawCircle(
                        color = if (visualActive) colors.primary else colors.outline,
                        radius = 14f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 2.6f)
                    )
                    drawCircle(
                        color = if (visualActive) colors.tertiary else colors.onSurfaceVariant,
                        radius = 5f,
                        center = Offset(cx, cy)
                    )
                }

                // Directional corner labels overlay
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(172.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "VOCAL / CENTER",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimaryContainer.copy(alpha = if (config.dialogueEnhancerEnabled) 0.92f else 0.4f),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    Text(
                        text = "L 3D",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.CenterStart)
                    )
                    Text(
                        text = "R 3D",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                    Text(
                        text = "SUB & SURROUND",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondary.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }

            // Live 3-metric Acoustic Telemetry Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VisualizerMetricBadge(
                    label = "Stage Width",
                    value = if (config.surroundVirtualizerEnabled) "$stageWidthPct%" else "OFF",
                    accent = colors.primary,
                    modifier = Modifier.weight(1f)
                )
                VisualizerMetricBadge(
                    label = "Clean Lift",
                    value = String.format(Locale.US, "+%.1f dB", totalCleanLiftDb),
                    accent = colors.tertiary,
                    modifier = Modifier.weight(1f)
                )
                VisualizerMetricBadge(
                    label = "Vocal Focus",
                    value = if (config.dialogueEnhancerEnabled) "$vocalFocusPct%" else "OFF",
                    accent = colors.onPrimaryContainer,
                    modifier = Modifier.weight(1f)
                )
            }

            // Multi-mode Soundcheck Selector + Play/Stop button
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp)
            ) {
                items(SoundTestMode.entries) { mode ->
                    val selected = mode == selectedTestMode
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectTestMode(mode) },
                        label = {
                            Text(
                                text = mode.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = mode.displayName,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else {
                            null
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.primaryContainer,
                            selectedLabelColor = colors.onPrimaryContainer,
                            selectedLeadingIconColor = colors.primary
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("soundcheck_mode_${mode.name.lowercase()}")
                    )
                }
            }

            FilledTonalButton(
                onClick = onToggleSoundTest,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (isSoundTesting) colors.secondary.copy(alpha = 0.24f) else colors.primaryContainer,
                    contentColor = if (isSoundTesting) colors.secondary else colors.onPrimaryContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("visualizer_soundcheck_play_button")
            ) {
                Icon(
                    imageVector = if (isSoundTesting) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isSoundTesting) "Stop live soundcheck" else "Play live soundcheck",
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isSoundTesting) {
                        "Stop ${selectedTestMode.displayName}"
                    } else {
                        "Audition ${selectedTestMode.displayName}"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun VisualizerMetricBadge(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                color = accent,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}
