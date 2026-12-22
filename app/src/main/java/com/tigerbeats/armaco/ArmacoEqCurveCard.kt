package com.tigerbeats.armaco

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Modular 10-band Pre/Post EQ visualizer & custom trim card.
 * Displays the active Signature Sound Profile (or preset) and real-time Wavelet-style
 * auto-preamp headroom trim protecting the internal DSP stages from clipping.
 */
@Composable
internal fun ArmacoEqCurveCard(
    preset: ArmacoPreset,
    signatureProfile: ArmacoSignatureProfile,
    eqGainsDb: FloatArray,
    preampTrimDb: Float,
    customOffsetsDb: List<Float>,
    hasCustomTrim: Boolean,
    isActive: Boolean,
    onCustomBandChange: (Int, Float) -> Unit,
    onResetCustomEq: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val lineColor = if (isActive) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f)
    val fillTop = lineColor.copy(alpha = if (isActive) 0.30f else 0.10f)
    val gridColor = colors.outline.copy(alpha = 0.55f)
    var showCustomEq by remember { mutableStateOf(false) }

    val activeTitle = if (signatureProfile != ArmacoSignatureProfile.NONE) {
        signatureProfile.displayName
    } else {
        preset.displayName
    }
    val activeSubtitle = if (signatureProfile != ArmacoSignatureProfile.NONE) {
        signatureProfile.subtitle
    } else {
        preset.subtitle
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier.fillMaxWidth()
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
                        text = "10-Band Pre/Post EQ + 3-Band MBC",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (hasCustomTrim) "$activeTitle · Custom Tuned" else activeTitle,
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = String.format(Locale.US, "Preamp %.1f dB", preampTrimDb),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (preampTrimDb < -0.1f) colors.tertiary else colors.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = "Limiter -0.4 dBFS",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                text = activeSubtitle,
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
                                color = if (abs(offset) >= 0.05f) bandAccent else colors.onSurfaceVariant,
                                modifier = Modifier.width(40.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
