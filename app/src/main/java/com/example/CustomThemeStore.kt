package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Persistent, validated custom theme engine layered cleanly ON TOP of all 6 curated
 * TigerBeats flagship presets (Lambo Aurora, Obsidian 3D, Aurora Sakura, Royal Gold, Creamy Rose, Frost Aurora 2027).
 *
 * When [CustomThemeConfig.enabled] is false, every surface renders the original 6 presets
 * untouched. When enabled, users get wide-scope control over 3-stop gradients, material depth,
 * glow, rim width, corner geometry, text scale, 10 bundled fonts, per-surface scope switches,
 * saved vault themes, and JSON sharing.
 */
object CustomThemeStore {

    const val KEY_CUSTOM_THEME_JSON = "custom_theme_config_json"
    const val KEY_SAVED_VAULT_JSON = "custom_theme_vault_json"
    const val MAX_SAVED_THEMES = 24

    private val HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

    enum class FontStyle(val id: String, val label: String, val subtitle: String, val fontRes: Int, val cssFamily: String) {
        MODERN("modern", "Modern Display", "Clean geometric studio sans", R.font.plus_jakarta_sans, "'Plus Jakarta Sans', system-ui, sans-serif"),
        SPACE("space", "Cyber Grotesk", "Sharp futuristic headlines", R.font.space_grotesk, "'Space Grotesk', system-ui, sans-serif"),
        EDITORIAL("editorial", "Editorial Serif", "Haute couture high-contrast serif", R.font.playfair_display, "'ArmacoEditorial', Georgia, serif"),
        ROYAL("royal", "Royal Calligraphy", "Imperial flowing script accent", R.font.great_vibes, "'ArmacoCalligraphy', Georgia, cursive"),
        SCRIPT("script", "Allura Script", "Graceful romantic calligraphy", R.font.allura, "'ArmacoAllura', 'ArmacoCalligraphy', Georgia, cursive"),
        RUNNING("running", "Alex Brush", "Signature brushed calligraphy", R.font.alex_brush, "'ArmacoRunning', Georgia, cursive"),
        SATISFY("satisfy", "Satisfy Retro", "Vintage vinyl jacket script", R.font.satisfy, "'ArmacoSatisfy', Georgia, cursive"),
        CINEMA("cinema", "Cinema Condensed", "Bold theater poster headlines", R.font.bebas_neue, "'Bebas Neue', system-ui, sans-serif"),
        POETRY("poetry", "Classic Poetry", "Delicate lyrical book serif", R.font.cormorant_garamond, "'ArmacoPoetry', Georgia, serif"),
        MONO("mono", "Studio Console", "Precision audio engineering mono", R.font.jetbrains_mono, "'JetBrains Mono', monospace")
    }

    enum class ColorHarmony(val label: String) {
        ANALOGOUS("Analogous"),
        COMPLEMENT("Complement"),
        TRIADIC("Triadic"),
        MONO("Mono Glow")
    }

    data class CustomThemeConfig(
        val id: String = "custom_active",
        val enabled: Boolean = false,
        val basePresetId: String = "obsidian-fury-armaco",
        val name: String = "My Signature",
        val primaryAccent: String = "#00F2FE",
        val secondaryAccent: String = "#A855F7",
        val tertiaryAccent: String = "#FDE68A",
        val bgStart: String = "#0A1429",
        val bgEnd: String = "#03060E",
        val surfaceTint: String = "#101E3A",
        val isLight: Boolean = false,
        val glassOpacity: Float = 0.62f,
        val blurIntensity: Int = 22,
        val glowIntensity: Float = 0.90f,
        val borderWidthPx: Float = 1.0f,
        val textScale: Float = 1.0f,
        val cornerRadiusPx: Int = 20,
        val gradientAngle: Int = 135,
        val fontStyle: String = FontStyle.MODERN.id,
        val borderGlow: Boolean = true,
        val auroraAnimation: Boolean = true,
        val applyToDeck: Boolean = true,
        val applyToControls: Boolean = true,
        val applyToNav: Boolean = true,
        val applyToModals: Boolean = true,
        val applyToLibrary: Boolean = true,
        val applyToLyrics: Boolean = true,
        val applyToTypography: Boolean = true
    ) {
        fun sanitized(): CustomThemeConfig {
            val cleanBase = LiquidThemePalette.normalizeThemeId(basePresetId)
            val cleanFont = FontStyle.entries.firstOrNull { it.id == fontStyle }?.id ?: FontStyle.MODERN.id
            val cleanName = name.trim().replace(Regex("[\\r\\n\\t]+"), " ").take(28).ifEmpty { "My Signature" }
            val cleanId = id.trim().take(40).ifEmpty { "custom_${System.currentTimeMillis()}" }
            return copy(
                id = cleanId,
                basePresetId = cleanBase,
                name = cleanName,
                primaryAccent = sanitizeHex(primaryAccent, "#00F2FE"),
                secondaryAccent = sanitizeHex(secondaryAccent, "#A855F7"),
                tertiaryAccent = sanitizeHex(tertiaryAccent, "#FDE68A"),
                bgStart = sanitizeHex(bgStart, if (isLight) "#FFF4F7" else "#0A1429"),
                bgEnd = sanitizeHex(bgEnd, if (isLight) "#F2E2EA" else "#03060E"),
                surfaceTint = sanitizeHex(surfaceTint, if (isLight) "#FFFFFF" else "#101E3A"),
                glassOpacity = glassOpacity.takeIf { it.isFinite() }?.coerceIn(0.18f, 0.95f) ?: 0.62f,
                blurIntensity = blurIntensity.coerceIn(0, 32),
                glowIntensity = glowIntensity.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 0.90f,
                borderWidthPx = borderWidthPx.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.5f) ?: 1.0f,
                textScale = textScale.takeIf { it.isFinite() }?.coerceIn(0.90f, 1.12f) ?: 1.0f,
                cornerRadiusPx = cornerRadiusPx.coerceIn(8, 32),
                gradientAngle = ((gradientAngle % 360) + 360) % 360,
                fontStyle = cleanFont
            )
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("enabled", enabled)
            put("basePresetId", basePresetId)
            put("name", name)
            put("primaryAccent", primaryAccent)
            put("secondaryAccent", secondaryAccent)
            put("tertiaryAccent", tertiaryAccent)
            put("bgStart", bgStart)
            put("bgEnd", bgEnd)
            put("surfaceTint", surfaceTint)
            put("isLight", isLight)
            put("glassOpacity", glassOpacity.toDouble())
            put("blurIntensity", blurIntensity)
            put("glowIntensity", glowIntensity.toDouble())
            put("borderWidthPx", borderWidthPx.toDouble())
            put("textScale", textScale.toDouble())
            put("cornerRadiusPx", cornerRadiusPx)
            put("gradientAngle", gradientAngle)
            put("fontStyle", fontStyle)
            put("borderGlow", borderGlow)
            put("auroraAnimation", auroraAnimation)
            put("applyToDeck", applyToDeck)
            put("applyToControls", applyToControls)
            put("applyToNav", applyToNav)
            put("applyToModals", applyToModals)
            put("applyToLibrary", applyToLibrary)
            put("applyToLyrics", applyToLyrics)
            put("applyToTypography", applyToTypography)
            put("fontCssFamily", resolveFont(fontStyle).cssFamily)
        }

        fun exportCompactJson(): String = toJson().apply { put("v", 2) }.toString()
    }

    /** Bonus curated starter palettes users can remix in 1 tap (separate from the 6 original editions). */
    val starterPalettes: List<CustomThemeConfig> = listOf(
        CustomThemeConfig(
            id = "starter_emerald_pulse",
            enabled = true,
            basePresetId = "dark",
            name = "Emerald Pulse",
            primaryAccent = "#10B981",
            secondaryAccent = "#00F2FE",
            bgStart = "#041D18",
            bgEnd = "#020B0A",
            surfaceTint = "#092922",
            isLight = false,
            glassOpacity = 0.60f,
            blurIntensity = 24,
            glowIntensity = 1.0f,
            cornerRadiusPx = 22,
            gradientAngle = 140,
            fontStyle = FontStyle.SPACE.id
        ),
        CustomThemeConfig(
            id = "starter_sunset_vapor",
            enabled = true,
            basePresetId = "violet",
            name = "Sunset Vaporwave",
            primaryAccent = "#FF6B35",
            secondaryAccent = "#FF2E93",
            bgStart = "#240C2A",
            bgEnd = "#0B0414",
            surfaceTint = "#2D1234",
            isLight = false,
            glassOpacity = 0.56f,
            blurIntensity = 26,
            glowIntensity = 1.15f,
            cornerRadiusPx = 24,
            gradientAngle = 128,
            fontStyle = FontStyle.SPACE.id
        ),
        CustomThemeConfig(
            id = "starter_arctic_chrome",
            enabled = true,
            basePresetId = "obsidian-fury-armaco",
            name = "Arctic Chrome",
            primaryAccent = "#38BDF8",
            secondaryAccent = "#E2E8F0",
            bgStart = "#0C182C",
            bgEnd = "#040812",
            surfaceTint = "#13233D",
            isLight = false,
            glassOpacity = 0.52f,
            blurIntensity = 28,
            glowIntensity = 0.95f,
            cornerRadiusPx = 16,
            gradientAngle = 155,
            fontStyle = FontStyle.MODERN.id
        ),
        CustomThemeConfig(
            id = "starter_blood_carbon",
            enabled = true,
            basePresetId = "obsidian-fury-armaco",
            name = "Blood Carbon",
            primaryAccent = "#FF1E42",
            secondaryAccent = "#FF8A00",
            bgStart = "#1E060A",
            bgEnd = "#070305",
            surfaceTint = "#260B10",
            isLight = false,
            glassOpacity = 0.68f,
            blurIntensity = 18,
            glowIntensity = 1.1f,
            cornerRadiusPx = 12,
            gradientAngle = 132,
            fontStyle = FontStyle.SPACE.id
        ),
        CustomThemeConfig(
            id = "starter_matcha_pearl",
            enabled = true,
            basePresetId = "light",
            name = "Matcha Pearl",
            primaryAccent = "#15803D",
            secondaryAccent = "#65A30D",
            bgStart = "#F4FAF2",
            bgEnd = "#E2F0DE",
            surfaceTint = "#FFFFFF",
            isLight = true,
            glassOpacity = 0.78f,
            blurIntensity = 20,
            glowIntensity = 0.55f,
            cornerRadiusPx = 22,
            gradientAngle = 145,
            fontStyle = FontStyle.EDITORIAL.id
        ),
        CustomThemeConfig(
            id = "starter_ultraviolet",
            enabled = true,
            basePresetId = "violet",
            name = "Ultraviolet Drift",
            primaryAccent = "#C084FC",
            secondaryAccent = "#22D3EE",
            bgStart = "#190B36",
            bgEnd = "#060312",
            surfaceTint = "#231247",
            isLight = false,
            glassOpacity = 0.58f,
            blurIntensity = 28,
            glowIntensity = 1.2f,
            cornerRadiusPx = 26,
            gradientAngle = 160,
            fontStyle = FontStyle.MODERN.id
        ),
        CustomThemeConfig(
            id = "starter_espresso_gold",
            enabled = true,
            basePresetId = "gold",
            name = "Copper Espresso",
            primaryAccent = "#F59E0B",
            secondaryAccent = "#FDE68A",
            bgStart = "#21140B",
            bgEnd = "#090603",
            surfaceTint = "#2A1B10",
            isLight = false,
            glassOpacity = 0.68f,
            blurIntensity = 20,
            glowIntensity = 0.85f,
            cornerRadiusPx = 18,
            gradientAngle = 135,
            fontStyle = FontStyle.EDITORIAL.id
        ),
        CustomThemeConfig(
            id = "starter_tokyo_sky",
            enabled = true,
            basePresetId = "light",
            name = "Porcelain Sky",
            primaryAccent = "#0284C7",
            secondaryAccent = "#6366F1",
            tertiaryAccent = "#38BDF8",
            bgStart = "#EFF6FF",
            bgEnd = "#DCE8FA",
            surfaceTint = "#FFFFFF",
            isLight = true,
            glassOpacity = 0.80f,
            blurIntensity = 22,
            glowIntensity = 0.50f,
            cornerRadiusPx = 20,
            gradientAngle = 130,
            fontStyle = FontStyle.MODERN.id
        ),
        CustomThemeConfig(
            id = "starter_frost_2027",
            enabled = true,
            basePresetId = "winter",
            name = "Frost Aurora 2027 Remix",
            primaryAccent = "#7DD3FC",
            secondaryAccent = "#5EEAD4",
            tertiaryAccent = "#FDE68A",
            bgStart = "#0E2242",
            bgEnd = "#060E22",
            surfaceTint = "#0C1E3D",
            isLight = false,
            glassOpacity = 0.72f,
            blurIntensity = 18,
            glowIntensity = 1.05f,
            cornerRadiusPx = 22,
            gradientAngle = 142,
            fontStyle = FontStyle.ROYAL.id
        )
    )

    fun resolveFont(styleId: String?): FontStyle =
        FontStyle.entries.firstOrNull { it.id == styleId } ?: FontStyle.MODERN

    fun sanitizeHex(raw: String?, fallback: String): String {
        val candidate = raw?.trim().orEmpty().let {
            if (it.startsWith("#")) it else "#$it"
        }
        return if (HEX_COLOR_REGEX.matches(candidate)) candidate.uppercase() else fallback.uppercase()
    }

    fun parseColorSafe(hex: String?, fallback: Int): Int {
        val clean = hex?.trim().orEmpty().let { if (it.startsWith("#")) it else "#$it" }
        return if (HEX_COLOR_REGEX.matches(clean)) {
            try { Color.parseColor(clean) } catch (_: Throwable) { fallback }
        } else fallback
    }

    fun toHex(colorInt: Int): String = String.format(
        java.util.Locale.US,
        "#%06X",
        colorInt and 0xFFFFFF
    )

    fun fromPreset(presetId: String): CustomThemeConfig {
        val spec = LiquidThemePalette.forTheme(presetId)
        val surfaceHex = toHex(spec.surfaceStartColor)
        val bgEndHex = toHex(spec.surfaceEndColor)
        return CustomThemeConfig(
            id = "fork_${spec.id}",
            enabled = true,
            basePresetId = spec.id,
            name = "${spec.displayLabel} Remix",
            primaryAccent = toHex(spec.accentColor),
            secondaryAccent = toHex(spec.secondaryAccentColor),
            tertiaryAccent = toHex(spec.badgeTextColor),
            bgStart = toHex(ColorUtils.blendARGB(spec.surfaceStartColor, spec.windowBgColor, 0.35f)),
            bgEnd = bgEndHex,
            surfaceTint = surfaceHex,
            isLight = spec.isLightSystemBars,
            glassOpacity = if (spec.isLightSystemBars) 0.78f else 0.68f,
            blurIntensity = 20,
            glowIntensity = if (spec.isLightSystemBars) 0.55f else 0.95f,
            cornerRadiusPx = 20,
            gradientAngle = 135,
            fontStyle = when (spec.id) {
                "gold" -> FontStyle.EDITORIAL.id
                "light" -> FontStyle.EDITORIAL.id
                "winter" -> FontStyle.ROYAL.id
                "obsidian-fury-armaco" -> FontStyle.SPACE.id
                else -> FontStyle.MODERN.id
            },
            borderGlow = true,
            auroraAnimation = true
        )
    }

    fun applyConfigToSpec(base: LiquidThemePalette.Spec, config: CustomThemeConfig): LiquidThemePalette.Spec {
        val clean = config.sanitized()
        val primary = parseColorSafe(clean.primaryAccent, base.accentColor)
        val secondary = parseColorSafe(clean.secondaryAccent, base.secondaryAccentColor)
        val tertiary = parseColorSafe(clean.tertiaryAccent, base.badgeTextColor)
        val bgStart = parseColorSafe(clean.bgStart, base.surfaceStartColor)
        val bgEnd = parseColorSafe(clean.bgEnd, base.windowBgColor)
        val surface = parseColorSafe(clean.surfaceTint, base.surfaceStartColor)
        val title = if (clean.isLight) Color.parseColor("#18181B") else Color.parseColor("#F8FAFC")
        val subtitle = if (clean.isLight) ColorUtils.blendARGB(Color.parseColor("#334155"), primary, 0.25f)
        else ColorUtils.blendARGB(Color.parseColor("#CBD5E1"), secondary, 0.18f)
        val badge = if (clean.isLight) ColorUtils.blendARGB(tertiary, Color.BLACK, 0.35f)
        else ColorUtils.blendARGB(tertiary, Color.WHITE, 0.18f)
        val playTint = if (ColorUtils.calculateLuminance(primary) > 0.45) Color.parseColor("#0B0F19") else Color.WHITE
        val windowBg = ColorUtils.blendARGB(bgStart, bgEnd, 0.55f)
        return base.copy(
            id = "custom_${clean.basePresetId}",
            displayLabel = clean.name,
            windowBgColor = windowBg,
            surfaceStartColor = surface,
            surfaceEndColor = bgEnd,
            accentColor = primary,
            secondaryAccentColor = secondary,
            titleColor = title,
            subtitleColor = subtitle,
            badgeTextColor = badge,
            iconTintColor = title,
            playIconTintColor = playTint,
            isLightSystemBars = clean.isLight
        )
    }

    fun generateHarmonizedSecondary(primaryHex: String, harmony: ColorHarmony): String {
        val color = parseColorSafe(primaryHex, Color.CYAN)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        val targetHue = when (harmony) {
            ColorHarmony.ANALOGOUS -> (hsl[0] + 42f) % 360f
            ColorHarmony.COMPLEMENT -> (hsl[0] + 180f) % 360f
            ColorHarmony.TRIADIC -> (hsl[0] + 120f) % 360f
            ColorHarmony.MONO -> hsl[0]
        }
        val targetSat = when (harmony) {
            ColorHarmony.MONO -> (hsl[1] * 0.72f).coerceIn(0.25f, 1f)
            else -> hsl[1].coerceIn(0.55f, 1f)
        }
        val targetLight = when (harmony) {
            ColorHarmony.MONO -> if (hsl[2] > 0.55f) (hsl[2] - 0.18f) else (hsl[2] + 0.20f)
            else -> hsl[2].coerceIn(0.46f, 0.70f)
        }
        return toHex(ColorUtils.HSLToColor(floatArrayOf(targetHue, targetSat, targetLight.coerceIn(0.2f, 0.85f))))
    }

    fun contrastRatio(fgHex: String, bgHex: String): Double {
        val fg = parseColorSafe(fgHex, Color.WHITE)
        val bg = parseColorSafe(bgHex, Color.BLACK)
        val l1 = ColorUtils.calculateLuminance(fg)
        val l2 = ColorUtils.calculateLuminance(bg)
        val bright = max(l1, l2)
        val dark = min(l1, l2)
        return (bright + 0.05) / (dark + 0.05)
    }

    fun contrastBadgeLabel(ratio: Double): String = when {
        ratio >= 7.0 -> String.format(java.util.Locale.US, "AAA %.1f:1", ratio)
        ratio >= 4.5 -> String.format(java.util.Locale.US, "AA %.1f:1", ratio)
        ratio >= 3.0 -> String.format(java.util.Locale.US, "AA-L %.1f:1", ratio)
        else -> String.format(java.util.Locale.US, "LOW %.1f:1", ratio)
    }

    fun loadActive(context: Context): CustomThemeConfig? {
        val raw = context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_THEME_JSON, null) ?: return null
        return parseJson(raw)?.takeIf { it.enabled }
    }

    fun loadDraftOrActive(context: Context): CustomThemeConfig {
        val raw = context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_THEME_JSON, null)
        return raw?.let { parseJson(it) }
            ?: fromPreset(LiquidThemePalette.currentThemeId(context)).copy(enabled = false)
    }

    fun loadActiveJsonString(context: Context): String {
        val active = loadActive(context) ?: return ""
        return active.toJson().toString()
    }

    fun saveAndApply(context: Context, config: CustomThemeConfig, enable: Boolean = true): CustomThemeConfig {
        val clean = config.copy(enabled = enable).sanitized()
        context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(LiquidThemePalette.KEY_STUDIO_THEME, clean.basePresetId)
            .putString(KEY_CUSTOM_THEME_JSON, clean.toJson().toString())
            .apply()
        LiquidThemePalette.invalidateArtworkCache()
        refreshAllSurfaces(context)
        return clean
    }

    fun clearActive(context: Context, switchToPresetId: String? = null) {
        val prefs = context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_CUSTOM_THEME_JSON, null)?.let { parseJson(it) }
        val editor = prefs.edit()
        if (existing != null) {
            editor.putString(KEY_CUSTOM_THEME_JSON, existing.copy(enabled = false).toJson().toString())
        } else {
            editor.remove(KEY_CUSTOM_THEME_JSON)
        }
        if (!switchToPresetId.isNullOrBlank()) {
            editor.putString(LiquidThemePalette.KEY_STUDIO_THEME, LiquidThemePalette.normalizeThemeId(switchToPresetId))
        }
        editor.apply()
        LiquidThemePalette.invalidateArtworkCache()
        refreshAllSurfaces(context)
    }

    fun loadVault(context: Context): List<CustomThemeConfig> {
        val raw = context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_VAULT_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until min(arr.length(), MAX_SAVED_THEMES)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    parseJsonObject(obj)?.let { add(it.copy(enabled = true)) }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveToVault(context: Context, config: CustomThemeConfig): List<CustomThemeConfig> {
        val current = loadVault(context).toMutableList()
        val uniqueId = if (config.id.isBlank() || config.id.startsWith("fork_") || config.id.startsWith("starter_") || config.id == "custom_active") {
            "vault_${System.currentTimeMillis()}"
        } else config.id
        val clean = config.copy(id = uniqueId, enabled = true).sanitized()
        current.removeAll { it.id == clean.id || (it.name.equals(clean.name, ignoreCase = true) && abs(it.hashCode() - clean.hashCode()) >= 0 && it.name == clean.name) }
        current.add(0, clean)
        val trimmed = current.take(MAX_SAVED_THEMES)
        persistVault(context, trimmed)
        return trimmed
    }

    fun deleteFromVault(context: Context, id: String): List<CustomThemeConfig> {
        val trimmed = loadVault(context).filterNot { it.id == id }
        persistVault(context, trimmed)
        return trimmed
    }

    private fun persistVault(context: Context, list: List<CustomThemeConfig>) {
        val arr = JSONArray()
        list.take(MAX_SAVED_THEMES).forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(LiquidThemePalette.THEME_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_VAULT_JSON, arr.toString())
            .apply()
    }

    fun parseJson(raw: String?): CustomThemeConfig? {
        if (raw.isNullOrBlank() || raw.length > 8192) return null
        return try {
            parseJsonObject(JSONObject(raw))
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseJsonObject(obj: JSONObject): CustomThemeConfig? {
        return try {
            CustomThemeConfig(
                id = obj.optString("id", "custom_active"),
                enabled = obj.optBoolean("enabled", false),
                basePresetId = obj.optString("basePresetId", "obsidian-fury-armaco"),
                name = obj.optString("name", "My Signature"),
                primaryAccent = obj.optString("primaryAccent", "#00F2FE"),
                secondaryAccent = obj.optString("secondaryAccent", "#A855F7"),
                tertiaryAccent = obj.optString("tertiaryAccent", "#FDE68A"),
                bgStart = obj.optString("bgStart", "#0A1429"),
                bgEnd = obj.optString("bgEnd", "#03060E"),
                surfaceTint = obj.optString("surfaceTint", "#101E3A"),
                isLight = obj.optBoolean("isLight", false),
                glassOpacity = obj.optDouble("glassOpacity", 0.62).toFloat(),
                blurIntensity = obj.optInt("blurIntensity", 22),
                glowIntensity = obj.optDouble("glowIntensity", 0.90).toFloat(),
                borderWidthPx = obj.optDouble("borderWidthPx", 1.0).toFloat(),
                textScale = obj.optDouble("textScale", 1.0).toFloat(),
                cornerRadiusPx = obj.optInt("cornerRadiusPx", 20),
                gradientAngle = obj.optInt("gradientAngle", 135),
                fontStyle = obj.optString("fontStyle", FontStyle.MODERN.id),
                borderGlow = obj.optBoolean("borderGlow", true),
                auroraAnimation = obj.optBoolean("auroraAnimation", true),
                applyToDeck = obj.optBoolean("applyToDeck", true),
                applyToControls = obj.optBoolean("applyToControls", true),
                applyToNav = obj.optBoolean("applyToNav", true),
                applyToModals = obj.optBoolean("applyToModals", true),
                applyToLibrary = obj.optBoolean("applyToLibrary", true),
                applyToLyrics = obj.optBoolean("applyToLyrics", true),
                applyToTypography = obj.optBoolean("applyToTypography", true)
            ).sanitized()
        } catch (_: Throwable) {
            null
        }
    }

    fun refreshAllSurfaces(context: Context) {
        val app = context.applicationContext
        runCatching { TigerBeatsStudioWidgetProvider.refreshAllWidgets(app) }
        runCatching { BackgroundPlayCardController.refreshIfShowing(app) }
        if (ArmacoPlaybackService.playbackSnapshot() != null) {
            runCatching {
                app.startService(
                    Intent(app, ArmacoPlaybackService::class.java)
                        .setAction(ArmacoPlaybackService.ACTION_REFRESH_THEME)
                )
            }
        }
    }
}
