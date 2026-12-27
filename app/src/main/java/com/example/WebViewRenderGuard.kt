package com.example

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.view.View
import android.webkit.WebView
import java.io.File

/**
 * Keeps Chromium WebView stable across both physical Android GPUs and headless cloud emulators:
 * - Never forces `LAYER_TYPE_HARDWARE` (avoids extra EGL offscreen FBO allocation) and never
 *   forces `LAYER_TYPE_SOFTWARE` on full-screen WebViews (which allocates huge uncompressed CPU
 *   bitmaps and triggers Chromium `aw_browser_terminator` renderer OOM crashes with code -1).
 * - Uses `LAYER_TYPE_NONE` so Android/Chromium manages compositing natively, while signaling
 *   lightweight CSS blur mode on emulators/low-RAM devices lacking a DRM render node.
 */
object WebViewRenderGuard {

    @Volatile
    private var cachedEmulatorState: Boolean? = null

    @Volatile
    private var cachedHasDrmRenderNode: Boolean? = null

    fun isEmulatorEnvironment(): Boolean {
        cachedEmulatorState?.let { return it }
        val fp = Build.FINGERPRINT.orEmpty().lowercase()
        val model = Build.MODEL.orEmpty().lowercase()
        val hardware = Build.HARDWARE.orEmpty().lowercase()
        val product = Build.PRODUCT.orEmpty().lowercase()
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        val device = Build.DEVICE.orEmpty().lowercase()

        val result = fp.startsWith("generic") ||
            fp.startsWith("unknown") ||
            fp.contains("emulator") ||
            fp.contains("sdk_gphone") ||
            model.contains("google_sdk") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            model.contains("cuttlefish") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            hardware.contains("cutf") ||
            product.contains("sdk") ||
            product.contains("emulator") ||
            product.contains("simulator") ||
            product.contains("vsoc") ||
            manufacturer.contains("genymotion") ||
            (brand.startsWith("generic") && device.startsWith("generic"))
        cachedEmulatorState = result
        return result
    }

    fun hasDrmRenderNode(): Boolean {
        cachedHasDrmRenderNode?.let { return it }
        val found = try {
            val driDir = File("/dev/dri")
            driDir.isDirectory && (driDir.list()?.any { name ->
                name.startsWith("renderD") && File(driDir, name).exists()
            } == true)
        } catch (_: Throwable) {
            false
        }
        cachedHasDrmRenderNode = found
        return found
    }

    /**
     * Returns true when heavy CSS `backdrop-filter: blur(...)` and offscreen pre-rasterization
     * should be toned down to protect Chromium renderer memory on emulators or low-RAM devices.
     */
    fun shouldUseLightweightCompositing(context: Context): Boolean {
        if (isEmulatorEnvironment() && !hasDrmRenderNode()) {
            return true
        }
        val am = context.getSystemService(ActivityManager::class.java)
        return am != null && am.isLowRamDevice
    }

    /**
     * Removes empty, truncated, or unsigned Chromium WebView Finch seed files
     * (`variations_seed` / `variations_seed_new`) before the first `WebView` is initialized.
     * On emulators or interrupted first runs, Chromium leaves a 0-byte `variations_seed_new`
     * file that causes `variations_seed_loader.cc(37): Seed missing signature.` on every boot.
     */
    fun pruneInvalidVariationSeeds(context: Context) {
        try {
            val dataDirPath = context.applicationInfo?.dataDir ?: return
            val dataDir = File(dataDirPath)
            val webViewDirs = dataDir.listFiles { f ->
                f.isDirectory && f.name.startsWith("app_webview")
            } ?: return
            val onEmulator = isEmulatorEnvironment()
            for (dir in webViewDirs) {
                for (seedName in arrayOf("variations_seed", "variations_seed_new")) {
                    val seedFile = File(dir, seedName)
                    if (!seedFile.isFile) continue
                    val len = seedFile.length()
                    if (onEmulator || len < 64L || !looksLikeSignedSeed(seedFile)) {
                        try { seedFile.delete() } catch (_: Throwable) {}
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * Quick protobuf header check for `AwVariationsSeed.signature` (field #1, length-delimited:
     * tag byte `0x0A` followed by a non-zero varint length). Avoids false-deleting valid seeds.
     */
    private fun looksLikeSignedSeed(file: File): Boolean {
        return try {
            val header = ByteArray(16)
            val read = file.inputStream().use { it.read(header) }
            if (read < 4) return false
            // Field 1 (signature) is tag (1 << 3) | 2 = 0x0A, followed by non-zero length byte
            for (i in 0 until read - 1) {
                if (header[i] == 0x0A.toByte() && (header[i + 1].toInt() and 0xFF) >= 8) {
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Applies `View.LAYER_TYPE_NONE` (Chromium's safest native compositing path) and returns
     * whether lightweight CSS compositing mode is recommended.
     */
    fun configureSafeLayer(webView: WebView): Boolean {
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        return shouldUseLightweightCompositing(webView.context)
    }

    /**
     * Dynamically tunes WebView GPU/compositor budgets for Turbo GPU ("turbo"), Auto ("auto"),
     * or full Cinema visuals ("ultra") without risking EGL FBO leaks or software-layer OOM crashes.
     */
    fun applyTurboGpuProfile(webView: WebView, mode: String): String {
        val normalized = when (mode.lowercase()) {
            "turbo", "on", "1", "true" -> "turbo"
            "ultra", "off", "cinema", "0", "false" -> "ultra"
            else -> "auto"
        }
        val useLight = when (normalized) {
            "turbo" -> true
            "ultra" -> false
            else -> shouldUseLightweightCompositing(webView.context)
        }
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        webView.settings.offscreenPreRaster = !useLight && !isEmulatorEnvironment()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(
                WebView.RENDERER_PRIORITY_IMPORTANT,
                normalized == "turbo"
            )
        }
        // WebView.freeMemory() is deprecated and a no-op on Chromium WebView (API 24+).
        // Offscreen pre-rasterization is already disabled above when useLight is true.
        return if (useLight) "turbo" else "ultra"
    }
}
