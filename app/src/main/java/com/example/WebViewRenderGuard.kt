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
     * Applies `View.LAYER_TYPE_NONE` (Chromium's safest native compositing path) and returns
     * whether lightweight CSS compositing mode is recommended.
     */
    fun configureSafeLayer(webView: WebView): Boolean {
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        return shouldUseLightweightCompositing(webView.context)
    }
}
