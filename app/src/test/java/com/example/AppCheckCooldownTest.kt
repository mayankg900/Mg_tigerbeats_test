package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppCheckCooldownTest {

    @Before
    fun setUp() {
        resetAppCheckRefreshCooldownForTests()
    }

    @Test
    fun `debug token resolution follows intent then BuildConfig then prefs`() {
        assertEquals(
            "intent-tok",
            resolveAppCheckDebugToken("  intent-tok  ", "build-tok", "prefs-tok")
        )
        assertEquals(
            "build-tok",
            resolveAppCheckDebugToken("   ", "  build-tok ", "prefs-tok")
        )
        assertEquals(
            "prefs-tok",
            resolveAppCheckDebugToken(null, "", "  prefs-tok  ")
        )
        assertEquals(
            "",
            resolveAppCheckDebugToken(null, "  ", null)
        )
    }

    @Test
    fun `manual refresh cooldown blocks rapid retries for 30 seconds`() {
        val t0 = 1_000_000L
        assertEquals(0L, remainingAppCheckRefreshCooldownMs(nowMs = t0))
        assertTrue(tryAcquireManualAppCheckRefresh(nowMs = t0))
        assertEquals(30_000L, remainingAppCheckRefreshCooldownMs(nowMs = t0))
        assertFalse(tryAcquireManualAppCheckRefresh(nowMs = t0 + 10_000L))
        assertEquals(20_000L, remainingAppCheckRefreshCooldownMs(nowMs = t0 + 10_000L))
        assertFalse(tryAcquireManualAppCheckRefresh(nowMs = t0 + 29_999L))
        assertTrue(tryAcquireManualAppCheckRefresh(nowMs = t0 + 30_000L))
        assertEquals(30_000L, remainingAppCheckRefreshCooldownMs(nowMs = t0 + 30_000L))
    }
}
