package com.example

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun composeFontFamilyFor(styleId: String): FontFamily {
    val fs = CustomThemeStore.resolveFont(styleId)
    return FontFamily(Font(fs.fontRes))
}

internal fun parseComposeColor(hex: String, fallback: Color = Color.Cyan): Color {
    return Color(CustomThemeStore.parseColorSafe(hex, android.graphics.Color.CYAN)).let {
        if (CustomThemeStore.sanitizeHex(hex, "").isEmpty()) fallback else it
    }
}

/**
 * Live interactive miniature TigerBeats player stage showing exact real-time output
 * of the user's custom colors, glass opacity, rim glow, gradient angle, corner geometry,
 * aurora shimmer, bundled typography, and WCAG contrast score.
 */
@Composable
fun ThemeLivePreviewHero(
    config: CustomThemeStore.CustomThemeConfig,
    modifier: Modifier = Modifier
) {
    val primary = parseComposeColor(config.primaryAccent, Color(0xFF00F2FE))
    val secondary = parseComposeColor(config.secondaryAccent, Color(0xFFA855F7))
    val bgStart = parseComposeColor(config.bgStart, Color(0xFF0A1429))
    val bgEnd = parseComposeColor(config.bgEnd, Color(0xFF03060E))
    val surface = parseComposeColor(config.surfaceTint, Color(0xFF101E3A))
    val titleColor = if (config.isLight) Color(0xFF18181B) else Color(0xFFF8FAFC)
    val subColor = if (config.isLight) Color(0xFF475569) else Color(0xFFCBD5E1)
    val playIconColor = if (ColorUtils.calculateLuminance(CustomThemeStore.parseColorSafe(config.primaryAccent, 0)) > 0.45) {
        Color(0xFF0B0F19)
    } else Color.White
    val fontFamily = remember(config.fontStyle) { composeFontFamilyFor(config.fontStyle) }
    val corner = config.cornerRadiusPx.dp
    val contrastRatio = remember(config.bgStart, config.isLight) {
        val fg = if (config.isLight) "#18181B" else "#F8FAFC"
        CustomThemeStore.contrastRatio(fg, config.surfaceTint)
    }
    val contrastBadge = remember(contrastRatio) { CustomThemeStore.contrastBadgeLabel(contrastRatio) }
    val contrastOk = contrastRatio >= 4.5

    val infinite = rememberInfiniteTransition(label = "preview_anim")
    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
        label = "disc_spin"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Reverse),
        label = "aurora_pulse"
    )
    val angleRad = config.gradientAngle * PI.toFloat() / 180f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(212.dp)
            .clip(RoundedCornerShape((config.cornerRadiusPx + 6).coerceAtMost(32).dp))
            .background(Color(0xFF05070D))
            .border(
                width = 1.dp,
                color = if (config.borderGlow) primary.copy(alpha = (0.35f + config.glowIntensity * 0.28f).coerceIn(0f, 0.9f))
                else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape((config.cornerRadiusPx + 6).coerceAtMost(32).dp)
            )
    ) {
        // Dynamic angled backdrop + optional ambient aurora orbs
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val dx = cos(angleRad) * size.width * 0.55f
            val dy = sin(angleRad) * size.height * 0.65f
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(bgStart, bgEnd),
                    start = Offset(cx - dx, cy - dy),
                    end = Offset(cx + dx, cy + dy)
                )
            )
            if (config.glowIntensity > 0.05f) {
                val shift = if (config.auroraAnimation) pulse * 0.12f else 0f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primary.copy(alpha = (0.28f * config.glowIntensity).coerceIn(0f, 0.62f)),
                            Color.Transparent
                        ),
                        center = Offset(size.width * (0.18f + shift), size.height * 0.22f),
                        radius = size.maxDimension * 0.58f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            secondary.copy(alpha = (0.26f * config.glowIntensity).coerceIn(0f, 0.58f)),
                            Color.Transparent
                        ),
                        center = Offset(size.width * (0.85f - shift), size.height * 0.80f),
                        radius = size.maxDimension * 0.56f
                    )
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar: Theme Name + Base Architecture chip + WCAG contrast pill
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
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(primary, secondary)))
                    )
                    Text(
                        text = config.name.ifBlank { "My Signature" },
                        color = titleColor,
                        fontFamily = fontFamily,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (contrastOk) Color(0xFF10B981).copy(alpha = 0.20f) else Color(0xFFF59E0B).copy(alpha = 0.24f),
                    border = BorderStroke(
                        1.dp,
                        if (contrastOk) Color(0xFF34D399).copy(alpha = 0.65f) else Color(0xFFFBBF24).copy(alpha = 0.70f)
                    )
                ) {
                    Text(
                        text = contrastBadge,
                        color = if (contrastOk) (if (config.isLight) Color(0xFF065F46) else Color(0xFF6EE7B7)) else Color(0xFFFDE68A),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Frosted miniature now-playing card
            Surface(
                shape = RoundedCornerShape(corner),
                color = surface.copy(alpha = config.glassOpacity),
                border = BorderStroke(
                    width = if (config.borderGlow) 1.2.dp else 0.75.dp,
                    brush = if (config.borderGlow) {
                        Brush.linearGradient(listOf(primary.copy(alpha = 0.85f), secondary.copy(alpha = 0.55f)))
                    } else {
                        Brush.linearGradient(listOf(titleColor.copy(alpha = 0.14f), titleColor.copy(alpha = 0.08f)))
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(
                        elevation = (config.glowIntensity * 12f).dp,
                        shape = RoundedCornerShape(corner),
                        ambientColor = primary,
                        spotColor = secondary
                    )
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Spinning miniature vinyl disc
                        Canvas(modifier = Modifier.size(46.dp)) {
                            val r = size.minDimension / 2f
                            rotate(if (config.auroraAnimation) spin else 0f) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(Color(0xFF1F2937), Color(0xFF090D16)),
                                        center = center,
                                        radius = r
                                    )
                                )
                                drawCircle(
                                    brush = Brush.sweepGradient(listOf(primary, secondary, primary)),
                                    radius = r - 1.5f,
                                    style = Stroke(width = 2.5f)
                                )
                                drawCircle(color = Color.White.copy(alpha = 0.18f), radius = r * 0.72f, style = Stroke(1f))
                                drawCircle(color = primary, radius = r * 0.30f)
                                drawCircle(color = Color(0xFF0B0F19), radius = r * 0.10f)
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Midnight Aurora",
                                color = titleColor,
                                fontFamily = fontFamily,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Base: ${LiquidThemePalette.forTheme(config.basePresetId).displayLabel} · ${if (config.isLight) "Light" else "Dark"}",
                                color = subColor,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        // Controls
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = null,
                                tint = titleColor.copy(alpha = 0.78f),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(primary, secondary)))
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = playIconColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = null,
                                tint = titleColor.copy(alpha = 0.78f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    // Live waveform progress strip
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                    ) {
                        val bars = 32
                        val gap = 3.dp.toPx()
                        val barW = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(2f)
                        val mid = size.height / 2f
                        val activeIdx = (bars * 0.62f).toInt()
                        for (i in 0 until bars) {
                            val wave = 0.25f + 0.72f * kotlin.math.abs(sin(i * 0.48f + (if (config.auroraAnimation) pulse * 1.8f else 0f)))
                            val bh = size.height * wave
                            val x = i * (barW + gap)
                            drawRoundRect(
                                brush = if (i <= activeIdx) Brush.verticalGradient(listOf(primary, secondary))
                                else Brush.verticalGradient(listOf(subColor.copy(alpha = 0.28f), subColor.copy(alpha = 0.22f))),
                                topLeft = Offset(x, mid - bh / 2f),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                            )
                        }
                    }
                }
            }

            // Bottom live telemetry strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Glass ${(config.glassOpacity * 100).toInt()}% · Blur ${config.blurIntensity}px · R${config.cornerRadiusPx}",
                    color = subColor.copy(alpha = 0.9f),
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = CustomThemeStore.resolveFont(config.fontStyle).label,
                    color = primary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

private val QUICK_SWATCHES = listOf(
    "#00F2FE", "#38BDF8", "#2563EB", "#6366F1", "#A855F7",
    "#EC4899", "#FF2E78", "#FF1E42", "#FF6B35", "#F59E0B",
    "#E5B84B", "#10B981", "#22C55E", "#F8FAFC", "#0F172A", "#05070D"
)

/**
 * Tactile HSV Saturation/Value pad + Hue slider + Hex input + Quick Curated Swatches.
 */
@Composable
fun InteractiveColorPicker(
    hexColor: String,
    onColorChanged: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val initialColor = remember(hexColor) { CustomThemeStore.parseColorSafe(hexColor, android.graphics.Color.CYAN) }
    val initialHsv = remember(initialColor) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initialColor, it) }
    }
    var hue by remember(hexColor) { mutableFloatStateOf(initialHsv[0]) }
    var sat by remember(hexColor) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(hexColor) { mutableFloatStateOf(initialHsv[2]) }
    var hexDraft by remember(hexColor) { mutableStateOf(CustomThemeStore.sanitizeHex(hexColor, "#00F2FE")) }

    LaunchedEffect(hexColor) {
        val clean = CustomThemeStore.sanitizeHex(hexColor, hexDraft)
        if (clean != hexDraft) hexDraft = clean
    }

    fun emit(h: Float, s: Float, v: Float) {
        hue = h.coerceIn(0f, 360f)
        sat = s.coerceIn(0f, 1f)
        value = v.coerceIn(0f, 1f)
        val newHex = CustomThemeStore.toHex(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))
        hexDraft = newHex
        onColorChanged(newHex)
    }

    val pureHueColor = remember(hue) { Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Saturation × Value Spectrum Pad
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        emit(hue, offset.x / size.width.toFloat(), 1f - offset.y / size.height.toFloat())
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        emit(hue, change.position.x / size.width.toFloat(), 1f - change.position.y / size.height.toFloat())
                    }
                }
                .testTag("theme_sv_picker")
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(brush = Brush.horizontalGradient(listOf(Color.White, pureHueColor)))
                drawRect(brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                val knob = Offset(sat * size.width, (1f - value) * size.height)
                drawCircle(Color.Black.copy(alpha = 0.55f), radius = 12.dp.toPx(), center = knob, style = Stroke(3.dp.toPx()))
                drawCircle(Color.White, radius = 10.dp.toPx(), center = knob, style = Stroke(2.5.dp.toPx()))
            }
        }

        // Full-spectrum Hue Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(50))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        emit((offset.x / size.width.toFloat()) * 360f, sat, value)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        emit((change.position.x / size.width.toFloat()) * 360f, sat, value)
                    }
                }
                .testTag("theme_hue_slider")
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val spectrum = listOf(
                    Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00),
                    Color(0xFF00FFFF), Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000)
                )
                drawRect(brush = Brush.horizontalGradient(spectrum))
                val kx = (hue / 360f).coerceIn(0f, 1f) * size.width
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset((kx - 5.dp.toPx()).coerceIn(0f, size.width - 10.dp.toPx()), 2.dp.toPx()),
                    size = Size(10.dp.toPx(), size.height - 4.dp.toPx()),
                    cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // Hex input + live swatch preview
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(parseComposeColor(hexDraft))
                    .border(1.5.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
            )
            OutlinedTextField(
                value = hexDraft,
                onValueChange = { raw ->
                    val filtered = raw.uppercase().filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(7)
                    hexDraft = filtered
                    val normalized = if (filtered.startsWith("#")) filtered else "#$filtered"
                    if (normalized.length == 7) {
                        onColorChanged(normalized)
                    }
                },
                label = { Text("Hex Color", fontSize = 12.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = parseComposeColor(hexDraft),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.20f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedLabelColor = parseComposeColor(hexDraft),
                    unfocusedLabelColor = Color(0xFF94A3B8)
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("theme_hex_input")
            )
        }

        // Quick curated swatches
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QUICK_SWATCHES.forEach { swatch ->
                val active = swatch.equals(CustomThemeStore.sanitizeHex(hexColor, ""), ignoreCase = true)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(parseComposeColor(swatch))
                        .border(
                            width = if (active) 2.5.dp else 1.dp,
                            color = if (active) Color.White else Color.White.copy(alpha = 0.22f),
                            shape = CircleShape
                        )
                        .clickable { onColorChanged(swatch) }
                ) {}
            }
        }
    }
}
