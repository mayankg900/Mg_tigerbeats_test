package com.example.cinema

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.LiquidThemePalette
import com.example.R

val SpaceGroteskFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val PlusJakartaFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold)
)

data class LiquidCinemaColors(
    val accent: Color,
    val secondaryAccent: Color,
    val hubBgStart: Color,
    val hubBgMid: Color,
    val hubBgEnd: Color,
    val glassSurface: Color,
    val glassElevated: Color,
    val glassBorder: Color,
    val glassTopHighlight: Color,
    val glassBottomEdge: Color,
    val ambientGlow: Color,
    val title: Color,
    val subtitle: Color,
    val onAccent: Color,
    val boostWarning: Color = Color(0xFFFFB020),
    val boostOverdrive: Color = Color(0xFFFF3B5C),
    val oledCanvas: Color = Color(0xFF000000)
)

val LocalCinemaColors = staticCompositionLocalOf {
    LiquidCinemaColors(
        accent = Color(0xFF00F2FE),
        secondaryAccent = Color(0xFF38BDF8),
        hubBgStart = Color(0xFF071122),
        hubBgMid = Color(0xFF040710),
        hubBgEnd = Color(0xFF020409),
        glassSurface = Color(0x9E0B1120),
        glassElevated = Color(0xE0101829),
        glassBorder = Color(0x28FFFFFF),
        glassTopHighlight = Color(0x4DFFFFFF),
        glassBottomEdge = Color(0x14FFFFFF),
        ambientGlow = Color(0x3800F2FE),
        title = Color(0xFFF6FAFF),
        subtitle = Color(0xFFA2B3C8),
        onAccent = Color(0xFF041118)
    )
}

private val CinemaTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 35.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.4).sp
    ),
    titleMedium = TextStyle(
        fontFamily = SpaceGroteskFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = PlusJakartaFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.6.sp
    )
)

@Composable
fun LiquidCinemaTheme(
    paletteSpec: LiquidThemePalette.Spec,
    content: @Composable () -> Unit
) {
    val accent = Color(paletteSpec.accentColor)
    val secondary = Color(paletteSpec.secondaryAccentColor)
    val isLightPalette = paletteSpec.isLightSystemBars
    val bgStart = if (isLightPalette) Color(0xFF080D1C) else Color(0xFF050A17)
    val bgMid = Color(0xFF060F24)
    val bgEnd = Color(0xFF0A1938)
    val onAccent = Color(paletteSpec.playIconTintColor)

    // True Liquid 3D Glass uses cool pearlescent specular rims instead of harsh neon wireframe outlines
    val cinemaColors = LiquidCinemaColors(
        accent = accent,
        secondaryAccent = secondary,
        hubBgStart = bgStart,
        hubBgMid = bgMid,
        hubBgEnd = bgEnd,
        glassSurface = Color(0xA60C162C),
        glassElevated = Color(0xE6101C36),
        glassBorder = Color(0x2E93C5FD),
        glassTopHighlight = Color(0x59DBEAFE),
        glassBottomEdge = Color(0x1660A5FA),
        ambientGlow = accent.copy(alpha = 0.24f),
        title = Color(0xFFF7FAFF),
        subtitle = Color(0xFFA7BCD6),
        onAccent = onAccent
    )

    val colorScheme = darkColorScheme(
        primary = accent,
        onPrimary = onAccent,
        secondary = secondary,
        onSecondary = Color(0xFF050A12),
        background = bgMid,
        onBackground = cinemaColors.title,
        surface = cinemaColors.glassElevated,
        onSurface = cinemaColors.title,
        surfaceVariant = Color(0xFF141D30),
        onSurfaceVariant = cinemaColors.subtitle,
        outline = cinemaColors.glassBorder
    )

    CompositionLocalProvider(LocalCinemaColors provides cinemaColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CinemaTypography,
            content = content
        )
    }
}
