package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LiquidWidgetAndNotificationTest {

    @Test
    fun liquidThemePaletteCoversAllSixStudioThemesAndAliases() {
        val ids = listOf("dark", "light", "gold", "violet", "winter", "obsidian-fury-armaco")
        val specs = ids.map { LiquidThemePalette.forTheme(it) }

        assertEquals(6, specs.map { it.widgetBgRes }.toSet().size)
        assertEquals(6, specs.map { it.accentColor }.toSet().size)
        assertTrue(LiquidThemePalette.forTheme("light").isLightSystemBars)
        assertFalse(LiquidThemePalette.forTheme("dark").isLightSystemBars)
        assertFalse(LiquidThemePalette.forTheme("winter").isLightSystemBars)
        assertEquals("gold", LiquidThemePalette.forTheme("diwali").id)
        assertEquals("winter", LiquidThemePalette.forTheme("frost-2027").id)
        assertEquals("obsidian-fury-armaco", LiquidThemePalette.forTheme("unknown_theme").id)
    }

    @Test
    fun liquidFallbackArtworkGenerates512pxBitmapAndRoundsCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val spec = LiquidThemePalette.forTheme("violet")
        val art = LiquidThemePalette.createFallbackArtwork(ctx, spec)
        assertNotNull(art)
        assertEquals(512, art.width)
        assertEquals(512, art.height)
        assertFalse(art.isRecycled)

        val rounded = LiquidThemePalette.createRoundedBitmap(art, 180, 34f)
        assertEquals(180, rounded.width)
        assertEquals(180, rounded.height)
        // Corner pixel at (0,0) should be transparent due to rounded clip
        assertEquals(0, Color.alpha(rounded.getPixel(0, 0)))
    }

    @Test
    fun widgetRemoteViewsInflatesAndSyncsLiquidThemesCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val parent = FrameLayout(ctx)
        val themes = listOf("dark", "light", "gold", "violet", "winter", "rose", "azure", "obsidian-fury-armaco")

        for (themeId in themes) {
            val spec = LiquidThemePalette.forTheme(themeId)
            val rv = TigerBeatsStudioWidgetProvider.buildRemoteViews(
                context = ctx,
                title = "Midnight Synthwave",
                artist = "TigerBeats MGarmac-o",
                status = "Playing",
                isPlaying = true,
                artwork = null,
                spec = spec
            )
            val inflated = rv.apply(ctx, parent)
            assertNotNull("Widget layout must inflate for theme $themeId", inflated)
            val titleView = inflated.findViewById<TextView>(R.id.widget_track_title)
            val statusView = inflated.findViewById<TextView>(R.id.widget_playback_status)
            val brandView = inflated.findViewById<TextView>(R.id.widget_brand_tag)
            assertEquals("Midnight Synthwave", titleView.text.toString())
            assertEquals("PLAYING", statusView.text.toString())
            assertTrue(brandView.text.toString().contains(spec.displayLabel.uppercase()))
            assertEquals(spec.titleColor, titleView.currentTextColor)
        }
    }

    @Test
    fun sixCuratedThemesResolveWithDistinctAccentsAndLegacyAliases() {
        val curatedIds = listOf("obsidian-fury-armaco", "dark", "violet", "gold", "light", "winter")
        val specs = curatedIds.map { LiquidThemePalette.forTheme(it) }
        assertEquals(6, specs.map { it.id }.toSet().size)
        assertEquals(6, specs.map { it.accentColor }.toSet().size)
        assertEquals("Lambo Aurora", LiquidThemePalette.forTheme("obsidian-fury-armaco").displayLabel)
        assertEquals("Obsidian 3D", LiquidThemePalette.forTheme("dark").displayLabel)
        assertEquals(Color.parseColor("#00F2FE"), LiquidThemePalette.forTheme("dark").accentColor)
        assertEquals("Aurora Sakura", LiquidThemePalette.forTheme("violet").displayLabel)
        assertEquals("Royal Gold", LiquidThemePalette.forTheme("gold").displayLabel)
        assertEquals("Creamy Rose", LiquidThemePalette.forTheme("light").displayLabel)
        assertEquals("Frost Aurora 2027", LiquidThemePalette.forTheme("winter").displayLabel)
        assertEquals(Color.parseColor("#7DD3FC"), LiquidThemePalette.forTheme("winter").accentColor)
        // Legacy aliases normalize cleanly into the 6 curated themes
        assertEquals("light", LiquidThemePalette.forTheme("rose").id)
        assertEquals("obsidian-fury-armaco", LiquidThemePalette.forTheme("azure").id)
        assertEquals("winter", LiquidThemePalette.forTheme("frost").id)
    }

    @Test
    fun widgetUpdatePersistsStateAndHandlesCustomArtwork() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val customArt = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        TigerBeatsStudioWidgetProvider.updateAllWidgets(
            context = ctx,
            title = "Neon Horizon",
            artist = "MGarmac-o Lab",
            status = "Paused",
            isPlaying = false,
            artwork = customArt
        )
        val prefs = ctx.getSharedPreferences("tigerbeats_widget_state", Context.MODE_PRIVATE)
        assertEquals("Neon Horizon", prefs.getString("title", null))
        assertEquals("MGarmac-o Lab", prefs.getString("artist", null))
        assertEquals("Paused", prefs.getString("status", null))
        assertFalse(prefs.getBoolean("is_playing", true))

        val provider = TigerBeatsStudioWidgetProvider()
        provider.onReceive(ctx, Intent(TigerBeatsStudioWidgetProvider.ACTION_WIDGET_REFRESH))
    }

    @Test
    fun widgetProviderXmlDeclaresModernAndroid12To16PickerAttributes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val attrs = mutableSetOf<String>()
        ctx.resources.getXml(R.xml.tigerbeats_studio_widget_info).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                    for (i in 0 until parser.attributeCount) {
                        attrs.add(parser.getAttributeName(i))
                    }
                }
                event = parser.next()
            }
        }
        assertTrue("previewLayout required for modern Android widget picker", attrs.contains("previewLayout"))
        assertTrue("previewImage required as launcher fallback", attrs.contains("previewImage"))
        assertTrue("description required for widget picker", attrs.contains("description"))
        assertTrue("targetCellWidth required", attrs.contains("targetCellWidth"))
        assertTrue("targetCellHeight required", attrs.contains("targetCellHeight"))
    }
}
