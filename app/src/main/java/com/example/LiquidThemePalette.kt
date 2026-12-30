package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Centralized ARMaco Liquid 3D palette bridge shared across Activities, System Bars,
 * Media/Download Notifications, and Home-Screen Widgets so every native surface stays
 * visually synchronized with the active Studio Liquid theme.
 */
object LiquidThemePalette {

    const val THEME_PREFS = "tigerbeats_theme_prefs"
    const val KEY_STUDIO_THEME = "studio_theme"

    data class Spec(
        val id: String,
        val displayLabel: String,
        val windowBgColor: Int,
        val surfaceStartColor: Int,
        val surfaceEndColor: Int,
        val accentColor: Int,
        val secondaryAccentColor: Int,
        val titleColor: Int,
        val subtitleColor: Int,
        val badgeTextColor: Int,
        val iconTintColor: Int,
        val playIconTintColor: Int,
        val isLightSystemBars: Boolean,
        val widgetBgRes: Int,
        val widgetPlayBtnRes: Int,
        val widgetSecondaryBtnRes: Int,
        val widgetBadgeBgRes: Int
    )

    private val fallbackArtworkCache = ConcurrentHashMap<String, Bitmap>()

    fun currentThemeId(context: Context): String {
        val raw = context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STUDIO_THEME, "obsidian-fury-armaco")
        return normalizeThemeId(raw)
    }

    fun normalizeThemeId(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "dark", "obsidian-3d" -> "dark"
        "light", "rose", "rose-edition", "creamy-rose" -> "light"
        "gold", "diwali", "royal-gold" -> "gold"
        "violet", "aurora", "aurora-sakura" -> "violet"
        "winter", "frost", "frost-2027", "frost-aurora", "frost-aurora-2027", "new-year-2027" -> "winter"
        "obsidian-fury-armaco", "fury", "red-lambo", "azure", "azure-chrome" -> "obsidian-fury-armaco"
        else -> "obsidian-fury-armaco"
    }

    fun invalidateArtworkCache() {
        fallbackArtworkCache.clear()
    }

    fun forContext(context: Context): Spec {
        val base = forTheme(currentThemeId(context))
        val custom = CustomThemeStore.loadActive(context) ?: return base
        return CustomThemeStore.applyConfigToSpec(base, custom)
    }

    fun forTheme(themeId: String?): Spec = when (normalizeThemeId(themeId)) {
        "light" -> Spec(
            id = "light",
            displayLabel = "Creamy Rose",
            windowBgColor = Color.parseColor("#FAF0EE"),
            surfaceStartColor = Color.parseColor("#FFF6F8"),
            surfaceEndColor = Color.parseColor("#F7DFE9"),
            accentColor = Color.parseColor("#E11D74"),
            secondaryAccentColor = Color.parseColor("#FB7185"),
            titleColor = Color.parseColor("#3B0A22"),
            subtitleColor = Color.parseColor("#831843"),
            badgeTextColor = Color.parseColor("#9D174D"),
            iconTintColor = Color.parseColor("#500724"),
            playIconTintColor = Color.parseColor("#FFFFFF"),
            isLightSystemBars = true,
            widgetBgRes = R.drawable.widget_bg_light,
            widgetPlayBtnRes = R.drawable.widget_btn_primary_light,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary_light,
            widgetBadgeBgRes = R.drawable.widget_badge_light
        )
        "gold" -> Spec(
            id = "gold",
            displayLabel = "Royal Gold",
            windowBgColor = Color.parseColor("#090806"),
            surfaceStartColor = Color.parseColor("#1B160D"),
            surfaceEndColor = Color.parseColor("#090806"),
            accentColor = Color.parseColor("#E5B84B"),
            secondaryAccentColor = Color.parseColor("#FFF0BE"),
            titleColor = Color.parseColor("#F7F3EA"),
            subtitleColor = Color.parseColor("#B3A58E"),
            badgeTextColor = Color.parseColor("#FFF0BE"),
            iconTintColor = Color.parseColor("#F7F3EA"),
            playIconTintColor = Color.parseColor("#140E03"),
            isLightSystemBars = false,
            widgetBgRes = R.drawable.widget_bg_gold,
            widgetPlayBtnRes = R.drawable.widget_btn_primary_gold,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary_dark,
            widgetBadgeBgRes = R.drawable.widget_badge_gold
        )
        "violet" -> Spec(
            id = "violet",
            displayLabel = "Aurora Sakura",
            windowBgColor = Color.parseColor("#070511"),
            surfaceStartColor = Color.parseColor("#180F2E"),
            surfaceEndColor = Color.parseColor("#070511"),
            accentColor = Color.parseColor("#A855F7"),
            secondaryAccentColor = Color.parseColor("#FF5C9A"),
            titleColor = Color.parseColor("#FAF5FF"),
            subtitleColor = Color.parseColor("#B8A9D4"),
            badgeTextColor = Color.parseColor("#FFB8DA"),
            iconTintColor = Color.parseColor("#FAF5FF"),
            playIconTintColor = Color.parseColor("#FFFFFF"),
            isLightSystemBars = false,
            widgetBgRes = R.drawable.widget_bg_violet,
            widgetPlayBtnRes = R.drawable.widget_btn_primary_violet,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary_dark,
            widgetBadgeBgRes = R.drawable.widget_badge_violet
        )
        "winter" -> Spec(
            id = "winter",
            displayLabel = "Frost Aurora 2027",
            windowBgColor = Color.parseColor("#071024"),
            surfaceStartColor = Color.parseColor("#0E2242"),
            surfaceEndColor = Color.parseColor("#071024"),
            accentColor = Color.parseColor("#7DD3FC"),
            secondaryAccentColor = Color.parseColor("#5EEAD4"),
            titleColor = Color.parseColor("#F0F9FF"),
            subtitleColor = Color.parseColor("#BAE6FD"),
            badgeTextColor = Color.parseColor("#FDE68A"),
            iconTintColor = Color.parseColor("#F0F9FF"),
            playIconTintColor = Color.parseColor("#061426"),
            isLightSystemBars = false,
            widgetBgRes = R.drawable.widget_bg_winter,
            widgetPlayBtnRes = R.drawable.widget_btn_primary_winter,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary_dark,
            widgetBadgeBgRes = R.drawable.widget_badge_winter
        )
        "obsidian-fury-armaco" -> Spec(
            id = "obsidian-fury-armaco",
            displayLabel = "Lambo Aurora",
            windowBgColor = Color.parseColor("#020307"),
            surfaceStartColor = Color.parseColor("#0E0B18"),
            surfaceEndColor = Color.parseColor("#020307"),
            accentColor = Color.parseColor("#FF0A33"),
            secondaryAccentColor = Color.parseColor("#1E96FF"),
            titleColor = Color.parseColor("#F8FAFF"),
            subtitleColor = Color.parseColor("#A9B5CC"),
            badgeTextColor = Color.parseColor("#FF2E78"),
            iconTintColor = Color.parseColor("#F8FAFF"),
            playIconTintColor = Color.parseColor("#FFFFFF"),
            isLightSystemBars = false,
            widgetBgRes = R.drawable.widget_bg_fury,
            widgetPlayBtnRes = R.drawable.widget_btn_primary_fury,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary_dark,
            widgetBadgeBgRes = R.drawable.widget_badge_fury
        )
        else -> Spec(
            id = "dark",
            displayLabel = "Obsidian 3D",
            windowBgColor = Color.parseColor("#040812"),
            surfaceStartColor = Color.parseColor("#0A162C"),
            surfaceEndColor = Color.parseColor("#040812"),
            accentColor = Color.parseColor("#00F2FE"),
            secondaryAccentColor = Color.parseColor("#10B981"),
            titleColor = Color.parseColor("#ECFEFF"),
            subtitleColor = Color.parseColor("#8BB8CC"),
            badgeTextColor = Color.parseColor("#43E8D2"),
            iconTintColor = Color.parseColor("#ECFEFF"),
            playIconTintColor = Color.parseColor("#03131A"),
            isLightSystemBars = false,
            widgetBgRes = R.drawable.widget_bg_armaco,
            widgetPlayBtnRes = R.drawable.widget_btn_primary,
            widgetSecondaryBtnRes = R.drawable.widget_btn_secondary,
            widgetBadgeBgRes = R.drawable.widget_badge_armaco
        )
    }

    /**
     * Builds a rich 512x512 Liquid 3D glass artwork bitmap keyed to the active theme.
     * Android 13–16 Media Controls extract their dynamic notification shade palette directly
     * from MediaMetadataCompat ALBUM_ART, so supplying this when a track lacks cover art
     * ensures the notification player always matches the Liquid 3D UI instead of grey fallback.
     */
    fun createFallbackArtwork(context: Context, spec: Spec = forContext(context)): Bitmap {
        fallbackArtworkCache[spec.id]?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(spec.surfaceStartColor, spec.windowBgColor, spec.surfaceEndColor),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Primary Liquid 3D ambient glow orb (top-right)
        val orb1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size * 0.78f, size * 0.24f, size * 0.62f,
                withAlpha(spec.accentColor, 155),
                withAlpha(spec.accentColor, 0),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(size * 0.78f, size * 0.24f, size * 0.62f, orb1)

        // Secondary ambient glow orb (bottom-left)
        val orb2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size * 0.22f, size * 0.80f, size * 0.56f,
                withAlpha(spec.secondaryAccentColor, 130),
                withAlpha(spec.secondaryAccentColor, 0),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(size * 0.22f, size * 0.80f, size * 0.56f, orb2)

        // Frosted inner glass card
        val inset = 56f
        val glassRect = RectF(inset, inset, size - inset, size - inset)
        val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (spec.isLightSystemBars) Color.argb(170, 255, 255, 255) else Color.argb(68, 255, 255, 255)
        }
        canvas.drawRoundRect(glassRect, 72f, 72f, glassFill)

        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            shader = LinearGradient(
                inset, inset, size - inset, size - inset,
                withAlpha(spec.accentColor, 220),
                withAlpha(spec.secondaryAccentColor, 90),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(glassRect, 72f, 72f, rimPaint)

        // Center MG crest if available, framed cleanly
        val logo = try {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_tigerbeats_mg_logo)
        } catch (_: Exception) {
            null
        }
        if (logo != null) {
            val logoBox = 244f
            val left = (size - logoBox) / 2f
            val top = (size - logoBox) / 2f - 14f
            val roundedLogo = createRoundedBitmap(logo, logoBox.toInt(), 52f)
            canvas.drawBitmap(roundedLogo, left, top, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            if (roundedLogo !== logo) roundedLogo.recycle()
            logo.recycle()
        }

        // Crisp 7-bar Liquid audio waveform accent along bottom of glass card
        val barHeights = floatArrayOf(22f, 44f, 32f, 56f, 38f, 48f, 24f)
        val barWidth = 14f
        val barGap = 16f
        val totalWaveW = barHeights.size * barWidth + (barHeights.size - 1) * barGap
        var x = (size - totalWaveW) / 2f
        val baselineY = size - 96f
        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                x, baselineY - 56f, x + totalWaveW, baselineY,
                spec.accentColor,
                spec.secondaryAccentColor,
                Shader.TileMode.CLAMP
            )
        }
        for (h in barHeights) {
            val r = RectF(x, baselineY - h, x + barWidth, baselineY)
            canvas.drawRoundRect(r, barWidth / 2f, barWidth / 2f, wavePaint)
            x += barWidth + barGap
        }

        fallbackArtworkCache[spec.id] = bmp
        return bmp
    }

    /**
     * Center-crops and clips any album cover bitmap into a crisp rounded square for the widget.
     */
    fun createRoundedBitmap(src: Bitmap, sizePx: Int = 192, cornerRadiusPx: Float = 36f): Bitmap {
        val target = sizePx.coerceAtLeast(32)
        val out = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dst = RectF(0f, 0f, target.toFloat(), target.toFloat())
        canvas.drawRoundRect(dst, cornerRadiusPx, cornerRadiusPx, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)

        val minEdge = min(src.width, src.height).coerceAtLeast(1)
        val srcLeft = (src.width - minEdge) / 2
        val srcTop = (src.height - minEdge) / 2
        val srcRect = Rect(srcLeft, srcTop, srcLeft + minEdge, srcTop + minEdge)
        canvas.drawBitmap(src, srcRect, dst, paint)
        return out
    }

    fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
