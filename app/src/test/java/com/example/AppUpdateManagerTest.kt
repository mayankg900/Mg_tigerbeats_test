package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateManagerTest {

    @Test
    fun `compareSemVer compares semantic versions numerically and handles prefixes`() {
        assertEquals(0, AppUpdateManager.compareSemVer("1.0.0", "v1.0.0"))
        assertTrue(AppUpdateManager.compareSemVer("1.0.0", "v1.0.1") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.0.0", "v1.1.0") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.0.0", "v2.0.0") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.2.0", "v1.10.0") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.0.0", "v0.9.9") > 0)
        assertTrue(AppUpdateManager.compareSemVer("0.1", "v1.0.0") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.0.0-beta.1", "v1.0.0") < 0)
        assertTrue(AppUpdateManager.compareSemVer("1.0.0", "v1.0.0-beta.1") > 0)
    }

    @Test
    fun `parseReleaseJson detects newer apk release and ignores older or missing assets`() {
        val newerJson = """
            {
              "tag_name": "v1.0.1",
              "name": "TigerBeats Studio v1.0.1",
              "body": "Bug fixes and performance improvements.",
              "html_url": "https://github.com/mayankg900/Mg_tigerbeats_test/releases/tag/v1.0.1",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/mayankg900/Mg_tigerbeats_test/releases/download/v1.0.1/checksums.txt",
                  "size": 128
                },
                {
                  "name": "TigerBeats-Studio-v1.0.1.apk",
                  "browser_download_url": "https://github.com/mayankg900/Mg_tigerbeats_test/releases/download/v1.0.1/TigerBeats-Studio-v1.0.1.apk",
                  "size": 85000000
                }
              ]
            }
        """.trimIndent()

        val newer = AppUpdateManager.parseReleaseJson(newerJson, currentVersion = "1.0.0", currentVersionCode = 2)
            .getOrThrow()
        assertTrue(newer.hasUpdate)
        assertEquals("v1.0.1", newer.tagName)
        assertEquals("1.0.1", newer.latestVersion)
        assertEquals("TigerBeats-Studio-v1.0.1.apk", newer.apkName)
        assertEquals(85000000L, newer.apkSizeBytes)

        val same = AppUpdateManager.parseReleaseJson(newerJson, currentVersion = "1.0.1", currentVersionCode = 3)
            .getOrThrow()
        assertFalse(same.hasUpdate)

        val noApkJson = """
            {
              "tag_name": "v1.2.0",
              "name": "TigerBeats Studio v1.2.0",
              "draft": false,
              "prerelease": false,
              "assets": []
            }
        """.trimIndent()
        val noApk = AppUpdateManager.parseReleaseJson(noApkJson, currentVersion = "1.0.0", currentVersionCode = 2)
            .getOrThrow()
        assertFalse(noApk.hasUpdate)
    }

    @Test
    fun `isSafeGitHubAssetUrl allows only trusted https GitHub hosts`() {
        assertTrue(AppUpdateManager.isSafeGitHubAssetUrl("https://github.com/mayankg900/Mg_tigerbeats_test/releases/download/v1.0.0/TigerBeats-Studio-v1.0.0.apk"))
        assertTrue(AppUpdateManager.isSafeGitHubAssetUrl("https://objects.githubusercontent.com/github-production-release-asset/12345"))
        assertTrue(AppUpdateManager.isSafeGitHubAssetUrl("https://release-assets.githubusercontent.com/github-production-release-asset/12345"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("http://github.com/mayankg900/Mg_tigerbeats_test/releases/download/v1.0.0/app.apk"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("https://evil.example/TigerBeats-Studio-v1.0.0.apk"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("https://github.com.evil.example/app.apk"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("https://user:pass@github.com/app.apk"))
    }

    @Test
    fun `sanitizeApkFileName and zip header check protect installer pipeline`() {
        assertEquals(
            "TigerBeats-Studio-v1.0.0.apk",
            AppUpdateManager.sanitizeApkFileName("../../TigerBeats-Studio-v1.0.0.apk", "v1.0.0")
        )
        assertEquals(
            "TigerBeats-Studio-v1.0.1.apk",
            AppUpdateManager.sanitizeApkFileName("bad.txt", "v1.0.1")
        )
        assertTrue(AppUpdateManager.hasZipApkHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04), 4))
        assertFalse(AppUpdateManager.hasZipApkHeader(byteArrayOf('<'.code.toByte(), 'h'.code.toByte(), 't'.code.toByte(), 'm'.code.toByte()), 4))
    }

    @Test
    fun `settingsModal exposes Check for Update row and installed version v1_2_4`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val html = ctx.assets.open("index.html").bufferedReader().use { it.readText() }
        val themeCss = ctx.assets.open("obsidian-fury-theme.css").bufferedReader().use { it.readText() }
        val customCss = ctx.assets.open("custom-theme-studio.css").bufferedReader().use { it.readText() }
        val compiledTwCss = ctx.assets.open("tailwind-compiled.css").bufferedReader().use { it.readText() }
        val enhancementsJs = ctx.assets.open("armaco-enhancements.js").bufferedReader().use { it.readText() }
        val heroBytes = ctx.assets.open("new-year-2027-hero.webp").use { it.readBytes() }
        assertTrue(heroBytes.size in 10_000..150_000)
        assertTrue(html.contains("id=\"tbNewYear2027Banner\""))
        assertTrue(html.contains("src=\"new-year-2027-hero.webp\""))
        assertTrue(html.contains("loading=\"lazy\" decoding=\"async\""))
        assertTrue(html.contains("tb-ny2027-swag is-left"))
        assertTrue(html.contains("tb-ny2027-swag is-right"))
        assertTrue(html.contains("tb-ny2027-curtain is-left"))
        assertTrue(html.contains("tb-ny2027-curtain is-right"))
        assertTrue(html.contains("id=\"btnReplayNewYearCurtain\""))
        assertTrue(html.contains("tb-ny2027-script"))
        assertTrue(html.contains("tb-winter-deck-snowman"))
        assertTrue(html.contains("tb-winter-deck-flakes"))
        assertTrue(customCss.contains("tbc-scope-deck"))
        assertTrue(customCss.contains("tbc-scope-modals"))
        assertFalse(customCss.contains("backdrop-filter: blur"))
        assertTrue(themeCss.contains("ArmacoCalligraphy"))
        assertTrue(themeCss.contains(".tb-ny2027-card"))
        assertTrue(themeCss.contains("@keyframes tbNyCurtainOpenL"))
        assertTrue(themeCss.contains("@keyframes tbNyCurtainOpenR"))
        assertTrue(enhancementsJs.contains("initNewYear2027CardToggle"))
        assertTrue(enhancementsJs.contains("btnReplayNewYearCurtain"))
        assertTrue(html.contains("<link rel=\"stylesheet\" href=\"tailwind-compiled.css\" />"))
        assertFalse(html.contains("tailwindcss.js"))
        assertTrue(compiledTwCss.length > 10_000)
        assertTrue(html.contains("data-v01-theme=\"winter\""))
        assertTrue(html.contains("<option value=\"winter\">Frost Aurora 2027</option>"))
        assertTrue(html.contains("6 Editions"))
        assertFalse(html.contains("5 Editions"))
        assertTrue(html.contains("tb-winter-only"))
        assertTrue(themeCss.contains("html.armaco-winter-theme"))
        assertTrue(themeCss.contains("#tbWinterSnowCanvas"))
        assertTrue(themeCss.contains("z-index: 25;"))
        assertTrue(enhancementsJs.contains("initWinterSnowAtmosphere"))
        assertTrue(html.contains("id=\"btnSettingsCheckUpdate\""))
        assertTrue(html.contains("Check for Update"))
        assertTrue(html.contains("id=\"settingsAppVersionLabel\""))
        assertTrue(html.contains("id=\"settingsAppUpdateStatus\""))
        assertFalse(html.contains("id=\"settingsModal\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Studio Settings\" class=\"fixed inset-0 z-50 hidden items-end sm:items-center justify-center bg-slate-950/75 backdrop-blur-xl p-0 sm:p-5\""))
        assertTrue(html.contains("relative w-11 h-6 bg-slate-800"))
        assertTrue(html.contains("id=\"googleAuthModal\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Google Profile Sign-In and Progress Sync\" class=\"fixed inset-0 z-50 hidden overflow-y-auto items-start sm:items-center justify-center bg-slate-950/80 py-4 px-3\""))
        assertFalse(html.contains("id=\"btnCopyAppSha1\""))
        assertFalse(html.contains("id=\"gAuthShaRow\""))
        assertFalse(html.contains("APK SHA-1:"))
        assertFalse(html.contains("Firebase Console"))
        assertFalse(html.contains("getAppSigningSha1"))
        assertFalse(html.contains("setTimeout(() => { ensureLameJsLoaded(); }, 2800);"))
        assertTrue(themeCss.contains("#settingsModal .tb-settings-switch > div"))
        assertTrue(themeCss.contains("html #googleAuthModal > .sl-system-modal-card"))
        assertTrue(themeCss.contains("max-height: 90dvh !important;"))
        assertTrue(themeCss.contains("height: min(88dvh, 760px)"))
        assertTrue(themeCss.contains("flex: 1 1 0%"))
        assertFalse(themeCss.contains("animation: tbSettingsSlideUp"))
        assertEquals("1.2.12", BuildConfig.VERSION_NAME)
        assertEquals(20, BuildConfig.VERSION_CODE)
        assertTrue(html.contains("isBluetoothAudioOutput"))
        assertTrue(html.contains("isBtRealtime"))
        assertFalse(html.contains("latencyHint: 0.25"))
        assertTrue(html.contains("S._initCtxPromise"))
        assertTrue(html.contains("_releaseRamBeforeDecode"))
        assertTrue(html.contains("_ctxBuiltForBluetooth"))
        assertTrue(html.contains("ctx.createDynamicsCompressor()"))
        assertFalse(html.contains("useBtLightLimiter"))
        assertEquals(24L * 1024L * 1024L, MainActivity.MAX_STUDIO_DECODE_BYTES)
    }

    @Test
    fun `isPrivateAppFileUri blocks private app directories and allows public or content URIs`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val privCache = android.net.Uri.fromFile(java.io.File(ctx.cacheDir, "secret.mp3"))
        val privFiles = android.net.Uri.fromFile(java.io.File(ctx.filesDir, "vault.m4a"))
        val privData = android.net.Uri.parse("file:///data/data/com.aistudio.tigerbeats.armaco/shared_prefs/a.xml")
        val privUser = android.net.Uri.parse("file:///data/user/0/com.aistudio.tigerbeats.armaco/files/x")
        val contentUri = android.net.Uri.parse("content://media/external/audio/media/123")
        val publicFile = android.net.Uri.parse("file:///storage/emulated/0/Music/song.mp3")

        assertTrue(ArmacoPlaybackService.isPrivateAppFileUri(ctx, privCache))
        assertTrue(ArmacoPlaybackService.isPrivateAppFileUri(ctx, privFiles))
        assertTrue(ArmacoPlaybackService.isPrivateAppFileUri(ctx, privData))
        assertTrue(ArmacoPlaybackService.isPrivateAppFileUri(ctx, privUser))
        assertFalse(ArmacoPlaybackService.isPrivateAppFileUri(ctx, contentUri))
        assertFalse(ArmacoPlaybackService.isPrivateAppFileUri(ctx, publicFile))
        assertFalse(ArmacoPlaybackService.isPrivateAppFileUri(ctx, null))
    }

    @Test
    fun `strict updater allowlist rejects wildcard subdomains and non-https schemes`() {
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("https://evil.githubusercontent.com/app.apk"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("file:///data/local/tmp/app.apk"))
        assertFalse(AppUpdateManager.isSafeGitHubAssetUrl("javascript:alert(1)"))
        assertTrue(AppUpdateManager.isSafeGitHubAssetUrl("https://api.github.com/repos/mayankg900/Mg_tigerbeats_test/releases/latest"))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val validApk = java.io.File(java.io.File(ctx.cacheDir, AppUpdateManager.UPDATE_CACHE_DIR), "TigerBeats-Studio-v1.2.12.apk")
        val nonApk = java.io.File(java.io.File(ctx.cacheDir, AppUpdateManager.UPDATE_CACHE_DIR), "payload.sh")
        val outside = java.io.File(ctx.cacheDir, "TigerBeats-Studio-v1.2.12.apk")
        assertTrue(AppUpdateManager.isInsideUpdatesCache(ctx, validApk))
        assertFalse(AppUpdateManager.isInsideUpdatesCache(ctx, nonApk))
        assertFalse(AppUpdateManager.isInsideUpdatesCache(ctx, outside))
    }

    @Test
    fun `SystemArmacoSessionReceiver validates actions, session ids, and package names`() {
        assertTrue(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isAllowedAction(android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION))
        assertTrue(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isAllowedAction(android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION))
        assertFalse(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isAllowedAction("com.evil.SPOOFED_ACTION"))
        assertFalse(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isAllowedAction(null))

        assertTrue(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isValidSessionId(42))
        assertFalse(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isValidSessionId(0))
        assertFalse(com.tigerbeats.armaco.SystemArmacoSessionReceiver.isValidSessionId(-1))

        assertEquals("com.spotify.music", com.tigerbeats.armaco.SystemArmacoSessionReceiver.sanitizePackageName("com.spotify.music"))
        assertEquals(null, com.tigerbeats.armaco.SystemArmacoSessionReceiver.sanitizePackageName("bad package\nname"))
        assertEquals(null, com.tigerbeats.armaco.SystemArmacoSessionReceiver.sanitizePackageName(""))
    }
}
