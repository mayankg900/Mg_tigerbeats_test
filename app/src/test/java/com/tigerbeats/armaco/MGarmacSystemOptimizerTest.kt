package com.tigerbeats.armaco

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MGarmacSystemOptimizerTest {

    @Test
    fun formatBytes_rendersHumanReadableUnits() {
        assertEquals("0 B", MGarmacSystemOptimizer.formatBytes(0L))
        assertEquals("512 B", MGarmacSystemOptimizer.formatBytes(512L))
        assertEquals("2.0 KB", MGarmacSystemOptimizer.formatBytes(2048L))
        assertEquals("1.5 MB", MGarmacSystemOptimizer.formatBytes(1_572_864L))
        assertEquals("2.00 GB", MGarmacSystemOptimizer.formatBytes(2L * 1024L * 1024L * 1024L))
    }

    @Test
    fun performanceMode_mapsToRealAudioRoutingAndVideoEnhanceTiers() {
        assertEquals(MGarmacPerformanceMode.POWER_SAVE, MGarmacPerformanceMode.fromId("power_save"))
        assertEquals(SessionRoutingMode.SESSION_0_ONLY, MGarmacPerformanceMode.POWER_SAVE.routingMode)
        assertEquals(SessionRoutingMode.AUTO, MGarmacPerformanceMode.BALANCED.routingMode)
        assertEquals(SessionRoutingMode.HYBRID_SAFE, MGarmacPerformanceMode.PERFORMANCE.routingMode)
        assertEquals(MGarmacPerformanceMode.BALANCED, MGarmacPerformanceMode.fromId("unknown"))
    }

    @Test
    fun clearDirectoryContents_returnsExactVerifiedBytesFreed() {
        val tempRoot = Files.createTempDirectory("mgarmac_cache_test").toFile()
        try {
            val subDir = tempRoot.resolve("thumbs").apply { mkdirs() }
            val f1 = tempRoot.resolve("a.tmp").apply { writeBytes(ByteArray(1024)) }
            val f2 = subDir.resolve("b.tmp").apply { writeBytes(ByteArray(2048)) }
            assertTrue(f1.exists() && f2.exists())

            val before = MGarmacSystemOptimizer.computeDirectorySize(tempRoot)
            assertEquals(3072L, before)

            val freed = MGarmacSystemOptimizer.clearDirectoryContents(tempRoot)
            assertEquals(3072L, freed)
            assertEquals(0L, MGarmacSystemOptimizer.computeDirectorySize(tempRoot))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
