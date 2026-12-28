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
    fun `all 5 original curated themes remain preserved when custom theme is inactive`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CustomThemeStore.clearActive(context)

        val expectedIds = listOf("obsidian-fury-armaco", "dark", "violet", "gold", "light")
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
            cornerRadiusPx = 26,
            blurIntensity = 28,
            glassOpacity = 0.55f,
            fontStyle = CustomThemeStore.FontStyle.EDITORIAL.id,
            enabled = true
        )
        CustomThemeStore.saveAndApply(context, custom, enable = true)

        val appliedSpec = LiquidThemePalette.forContext(context)
        assertTrue(appliedSpec.id.startsWith("custom_"))
        assertEquals("Emerald Gold", appliedSpec.displayLabel)
        assertEquals(android.graphics.Color.parseColor("#10B981"), appliedSpec.accentColor)

        CustomThemeStore.clearActive(context, switchToPresetId = "gold")
        val restored = LiquidThemePalette.forContext(context)
        assertEquals("gold", restored.id)
        assertEquals(LiquidThemePalette.forTheme("gold").accentColor, restored.accentColor)
    }

    @Test
    fun `export and import JSON sanitizes invalid hex and clamps out of bounds metrics`() {
        val valid = CustomThemeStore.starterPalettes.first().copy(name = "Test Vapor")
        val json = valid.exportCompactJson()
        val parsed = CustomThemeStore.parseJson(json)
        assertNotNull(parsed)
        assertEquals("Test Vapor", parsed!!.name)
        assertEquals(valid.primaryAccent, parsed.primaryAccent)

        val maliciousJson = """{"name":"Bad\nName","primaryAccent":"not-a-hex","glassOpacity":99.0,"blurIntensity":999,"cornerRadiusPx":-10,"gradientAngle":725}"""
        val sanitized = CustomThemeStore.parseJson(maliciousJson)
        assertNotNull(sanitized)
        assertEquals("#00F2FE", sanitized!!.primaryAccent)
        assertEquals(0.95f, sanitized.glassOpacity, 0.001f)
        assertEquals(32, sanitized.blurIntensity)
        assertEquals(8, sanitized.cornerRadiusPx)
        assertEquals(5, sanitized.gradientAngle)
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
        for (i in 1..15) {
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
