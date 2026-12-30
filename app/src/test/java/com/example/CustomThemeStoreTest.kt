package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CustomThemeStoreTest {

    @Test
    fun `all 6 original curated themes remain preserved when custom theme is inactive`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CustomThemeStore.clearActive(context)

        val expectedIds = listOf("obsidian-fury-armaco", "dark", "violet", "gold", "light", "winter")
        for (id in expectedIds) {
            CustomThemeStore.clearActive(context, switchToPresetId = id)
            assertNull(CustomThemeStore.loadActive(context))
            val spec = LiquidThemePalette.forContext(context)
            assertEquals(id, spec.id)
            assertEquals(LiquidThemePalette.forTheme(id).accentColor, spec.accentColor)
        }
    }

    @Test
    fun `saving custom theme overrides LiquidThemePalette forContext and resets cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val custom = CustomThemeStore.fromPreset("gold").copy(
            name = "Emerald Gold",
            primaryAccent = "#10B981",
            secondaryAccent = "#00F2FE",
            tertiaryAccent = "#FDE68A",
            borderWidthPx = 1.6f,
            textScale = 1.04f,
            cornerRadiusPx = 26,
            blurIntensity = 28,
            glassOpacity = 0.55f,
            fontStyle = CustomThemeStore.FontStyle.EDITORIAL.id,
            applyToModals = false,
            enabled = true
        )
        CustomThemeStore.saveAndApply(context, custom, enable = true)

        val appliedSpec = LiquidThemePalette.forContext(context)
        assertTrue(appliedSpec.id.startsWith("custom_"))
        assertEquals("Emerald Gold", appliedSpec.displayLabel)
        assertEquals(android.graphics.Color.parseColor("#10B981"), appliedSpec.accentColor)

        val reloaded = CustomThemeStore.loadActive(context)
        assertNotNull(reloaded)
        assertEquals("#FDE68A", reloaded!!.tertiaryAccent)
        assertEquals(1.6f, reloaded.borderWidthPx, 0.01f)
        assertEquals(1.04f, reloaded.textScale, 0.01f)
        assertFalse(reloaded.applyToModals)
        assertTrue(reloaded.applyToDeck)

        CustomThemeStore.clearActive(context, switchToPresetId = "gold")
        val restored = LiquidThemePalette.forContext(context)
        assertEquals("gold", restored.id)
        assertEquals(LiquidThemePalette.forTheme("gold").accentColor, restored.accentColor)
    }

    @Test
    fun `export and import JSON sanitizes invalid hex and clamps out of bounds metrics`() {
        val valid = CustomThemeStore.starterPalettes.first().copy(
            name = "Test Vapor",
            tertiaryAccent = "#5EEAD4",
            borderWidthPx = 1.75f,
            textScale = 1.06f,
            applyToLibrary = false
        )
        val json = valid.exportCompactJson()
        val parsed = CustomThemeStore.parseJson(json)
        assertNotNull(parsed)
        assertEquals("Test Vapor", parsed!!.name)
        assertEquals(valid.primaryAccent, parsed.primaryAccent)
        assertEquals("#5EEAD4", parsed.tertiaryAccent)
        assertEquals(1.75f, parsed.borderWidthPx, 0.01f)
        assertEquals(1.06f, parsed.textScale, 0.01f)
        assertFalse(parsed.applyToLibrary)
        assertTrue(parsed.applyToControls)

        val maliciousJson = """{"name":"Bad\nName","primaryAccent":"not-a-hex","tertiaryAccent":"bad","glassOpacity":99.0,"blurIntensity":999,"borderWidthPx":9.0,"textScale":0.2,"cornerRadiusPx":-10,"gradientAngle":725}"""
        val sanitized = CustomThemeStore.parseJson(maliciousJson)
        assertNotNull(sanitized)
        assertEquals("#00F2FE", sanitized!!.primaryAccent)
        assertEquals("#FDE68A", sanitized.tertiaryAccent)
        assertEquals(0.95f, sanitized.glassOpacity, 0.001f)
        assertEquals(32, sanitized.blurIntensity)
        assertEquals(2.5f, sanitized.borderWidthPx, 0.001f)
        assertEquals(0.90f, sanitized.textScale, 0.001f)
        assertEquals(8, sanitized.cornerRadiusPx)
        assertEquals(5, sanitized.gradientAngle)
        // Legacy JSON lacking applyTo* keys defaults all 7 scopes to true
        assertTrue(sanitized.applyToDeck && sanitized.applyToControls && sanitized.applyToNav && sanitized.applyToModals && sanitized.applyToLibrary && sanitized.applyToLyrics && sanitized.applyToTypography)
        assertEquals(10, CustomThemeStore.FontStyle.entries.size)
        assertEquals(24, CustomThemeStore.MAX_SAVED_THEMES)
    }

    @Test
    fun `harmony generator and WCAG contrast produce valid accessible outputs`() {
        val comp = CustomThemeStore.generateHarmonizedSecondary("#00F2FE", CustomThemeStore.ColorHarmony.COMPLEMENT)
        val analog = CustomThemeStore.generateHarmonizedSecondary("#00F2FE", CustomThemeStore.ColorHarmony.ANALOGOUS)
        assertTrue(comp.startsWith("#") && comp.length == 7)
        assertTrue(analog.startsWith("#") && analog.length == 7)
        assertNotEquals(comp, analog)

        val highContrast = CustomThemeStore.contrastRatio("#F8FAFC", "#03060E")
        assertTrue("Expected AAA contrast, got $highContrast", highContrast >= 15.0)
        assertTrue(CustomThemeStore.contrastBadgeLabel(highContrast).startsWith("AAA"))
    }

    @Test
    fun `vault saves, caps at MAX_SAVED_THEMES, and deletes cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (i in 1..(CustomThemeStore.MAX_SAVED_THEMES + 4)) {
            CustomThemeStore.saveToVault(
                context,
                CustomThemeStore.starterPalettes[i % CustomThemeStore.starterPalettes.size].copy(
                    id = "vault_test_$i",
                    name = "Vault Theme $i"
                )
            )
        }
        val vault = CustomThemeStore.loadVault(context)
        assertEquals(CustomThemeStore.MAX_SAVED_THEMES, vault.size)
        val afterDelete = CustomThemeStore.deleteFromVault(context, vault.first().id)
        assertEquals(CustomThemeStore.MAX_SAVED_THEMES - 1, afterDelete.size)
    }

    @Test
    fun `ThemeStudioActivity creates and resumes cleanly without crashing`() {
        val controller = org.robolectric.Robolectric.buildActivity(ThemeStudioActivity::class.java)
        val activity = controller.create().start().resume().get()
        assertNotNull(activity)
        controller.pause().stop().destroy()
    }
}
