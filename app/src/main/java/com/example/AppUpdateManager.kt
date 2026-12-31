package com.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object AppUpdateManager {

    const val REPO_OWNER = "mayankg900"
    const val REPO_NAME = "Mg_tigerbeats_test"
    const val RELEASES_PAGE_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_LATEST_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val UPDATE_CACHE_DIR = "updates"

    private const val MIN_VALID_APK_BYTES = 64L * 1024L
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    private val downloadInFlight = AtomicBoolean(false)

    @Volatile
    private var cachedLatestUpdate: UpdateInfo? = null

    @Volatile
    private var downloadedApkPath: String? = null

    @Volatile
    private var downloadedVersionTag: String? = null

    @Volatile
    private var awaitingInstallPermission: Boolean = false

    private val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    data class UpdateInfo(
        val currentVersion: String,
        val currentVersionCode: Int,
        val latestVersion: String,
        val tagName: String,
        val releaseName: String,
        val releaseNotes: String,
        val releasePageUrl: String,
        val apkName: String,
        val apkDownloadUrl: String,
        val apkSizeBytes: Long,
        val hasUpdate: Boolean
    ) {
        fun toJson(state: String, message: String, progress: Int = 0): JSONObject =
            JSONObject()
                .put("state", state)
                .put("message", message)
                .put("progress", progress.coerceIn(0, 100))
                .put("currentVersion", currentVersion)
                .put("currentVersionCode", currentVersionCode)
                .put("displayVersion", formatDisplayVersion(currentVersion))
                .put("latestVersion", latestVersion)
                .put("tagName", tagName)
                .put("releaseName", releaseName)
                .put("releaseNotes", releaseNotes)
                .put("releasePageUrl", releasePageUrl)
                .put("apkName", apkName)
                .put("apkSizeBytes", apkSizeBytes)
                .put("hasUpdate", hasUpdate)
    }

    sealed class CheckResult {
        data class Success(val info: UpdateInfo) : CheckResult()
        data class Error(val message: String, val httpCode: Int = 0) : CheckResult()
    }

    enum class InstallResult {
        LAUNCHED,
        NEEDS_INSTALL_PERMISSION,
        MISSING_FILE,
        FAILED
    }

    fun formatDisplayVersion(versionName: String): String {
        val clean = versionName.trim().removePrefix("v").removePrefix("V")
        return if (clean.isNotEmpty()) "v$clean" else "v0.0.0"
    }

    fun versionInfoJson(
        versionName: String = BuildConfig.VERSION_NAME,
        versionCode: Int = BuildConfig.VERSION_CODE
    ): String {
        return JSONObject()
            .put("versionName", versionName)
            .put("versionCode", versionCode)
            .put("displayVersion", formatDisplayVersion(versionName))
            .put("releasesUrl", RELEASES_PAGE_URL)
            .put("hasDownloadedApk", getDownloadedApkFile()?.isFile == true)
            .put("downloadedTag", downloadedVersionTag.orEmpty())
            .toString()
    }

    fun stateJson(
        state: String,
        message: String,
        progress: Int = 0,
        info: UpdateInfo? = cachedLatestUpdate,
        currentVersion: String = BuildConfig.VERSION_NAME,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): String {
        val obj = info?.toJson(state = state, message = message, progress = progress)
            ?: JSONObject()
                .put("state", state)
                .put("message", message)
                .put("progress", progress.coerceIn(0, 100))
                .put("currentVersion", currentVersion)
                .put("currentVersionCode", currentVersionCode)
                .put("displayVersion", formatDisplayVersion(currentVersion))
                .put("hasUpdate", false)
                .put("releasePageUrl", RELEASES_PAGE_URL)
        return obj.toString()
    }

    /**
     * Compares two semantic version strings (with optional leading 'v'/'V' and pre-release suffix).
     * Returns < 0 if [current] is older than [remote], 0 if equal, > 0 if [current] is newer.
     */
    fun compareSemVer(current: String, remote: String): Int {
        val cur = parseVersionParts(current)
        val rem = parseVersionParts(remote)
        val maxLen = maxOf(cur.numbers.size, rem.numbers.size)
        for (i in 0 until maxLen) {
            val a = cur.numbers.getOrElse(i) { 0 }
            val b = rem.numbers.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return when {
            cur.isPreRelease == rem.isPreRelease -> 0
            cur.isPreRelease && !rem.isPreRelease -> -1
            else -> 1
        }
    }

    private data class ParsedVersion(val numbers: List<Int>, val isPreRelease: Boolean)

    private fun parseVersionParts(raw: String): ParsedVersion {
        val stripped = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val dashIdx = stripped.indexOf('-')
        val core = if (dashIdx >= 0) stripped.substring(0, dashIdx) else stripped
        val isPre = dashIdx >= 0 && stripped.substring(dashIdx + 1).isNotBlank()
        val numbers = core.split('.')
            .mapNotNull { part -> part.trim().takeWhile { it.isDigit() }.toIntOrNull() }
            .ifEmpty { listOf(0) }
        return ParsedVersion(numbers, isPre)
    }

    fun isSafeGitHubAssetUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        val port = uri.port
        if (scheme != "https" || uri.userInfo != null || (port != -1 && port != 443)) return false
        return host == "api.github.com" ||
            host == "github.com" ||
            host == "objects.githubusercontent.com" ||
            host == "release-assets.githubusercontent.com"
    }

    fun isInsideUpdatesCache(context: Context, file: File): Boolean {
        return runCatching {
            val updatesRoot = File(context.cacheDir, UPDATE_CACHE_DIR).canonicalFile
            val candidate = file.canonicalFile
            candidate.parentFile == updatesRoot &&
                candidate.name.lowercase(Locale.ROOT).endsWith(".apk")
        }.getOrDefault(false)
    }

    private fun executeWithVerifiedRedirects(
        client: OkHttpClient,
        initialRequest: Request,
        maxHops: Int = 5
    ): okhttp3.Response {
        var req = initialRequest
        var hops = 0
        while (true) {
            if (!isSafeGitHubAssetUrl(req.url.toString())) {
                throw SecurityException("Refusing untrusted URL or redirect target.")
            }
            val resp = client.newCall(req).execute()
            if (resp.code == 301 || resp.code == 302 || resp.code == 303 || resp.code == 307 || resp.code == 308) {
                val location = resp.header("Location")
                resp.close()
                if (location.isNullOrBlank()) {
                    throw SecurityException("Redirect missing Location header.")
                }
                if (++hops > maxHops) {
                    throw SecurityException("Too many redirects while contacting GitHub.")
                }
                val resolved = req.url.resolve(location)
                    ?: throw SecurityException("Malformed redirect URL.")
                if (!isSafeGitHubAssetUrl(resolved.toString())) {
                    throw SecurityException("Download redirected to an untrusted host or scheme.")
                }
                req = Request.Builder()
                    .url(resolved)
                    .header("Accept", req.header("Accept") ?: "application/octet-stream")
                    .header("User-Agent", req.header("User-Agent") ?: "TigerBeats-Studio")
                    .build()
                continue
            }
            return resp
        }
    }

    fun sanitizeApkFileName(rawName: String?, fallbackTag: String): String {
        val candidate = rawName?.trim().orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val safe = if (candidate.isNotBlank() && candidate.lowercase(Locale.ROOT).endsWith(".apk")) {
            candidate
        } else {
            val tag = fallbackTag.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "latest" }
            "TigerBeats-Studio-$tag.apk"
        }
        return safe.take(120)
    }

    fun parseReleaseJson(
        body: String,
        currentVersion: String = BuildConfig.VERSION_NAME,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): Result<UpdateInfo> {
        return runCatching {
            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim()
            if (tagName.isEmpty()) {
                throw IllegalArgumentException("Release response missing tag_name.")
            }
            val latestClean = tagName.removePrefix("v").removePrefix("V")
            val releaseName = json.optString("name").trim().ifEmpty { "TigerBeats Studio $tagName" }
            val releaseNotes = json.optString("body").trim().take(600)
            val htmlUrl = json.optString("html_url").trim()
                .takeIf { isSafeGitHubAssetUrl(it) && it.startsWith("https://github.com/") }
                ?: RELEASES_PAGE_URL

            val assets = json.optJSONArray("assets")
            var chosenName = ""
            var chosenUrl = ""
            var chosenSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val url = asset.optString("browser_download_url").trim()
                    val size = asset.optLong("size", 0L).coerceAtLeast(0L)
                    if (!name.lowercase(Locale.ROOT).endsWith(".apk")) continue
                    if (!isSafeGitHubAssetUrl(url)) continue
                    val isPreferred = name.contains("TigerBeats", ignoreCase = true)
                    if (chosenUrl.isEmpty() || isPreferred) {
                        chosenName = name
                        chosenUrl = url
                        chosenSize = size
                        if (isPreferred) break
                    }
                }
            }

            val isDraft = json.optBoolean("draft", false)
            val isPre = json.optBoolean("prerelease", false)
            val hasUpdate = !isDraft && !isPre &&
                chosenUrl.isNotEmpty() &&
                compareSemVer(currentVersion, tagName) < 0

            UpdateInfo(
                currentVersion = currentVersion,
                currentVersionCode = currentVersionCode,
                latestVersion = latestClean,
                tagName = tagName,
                releaseName = releaseName,
                releaseNotes = releaseNotes,
                releasePageUrl = htmlUrl,
                apkName = sanitizeApkFileName(chosenName, tagName),
                apkDownloadUrl = chosenUrl,
                apkSizeBytes = chosenSize,
                hasUpdate = hasUpdate
            )
        }
    }

    fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): CheckResult {
        if (!isSafeGitHubAssetUrl(RELEASES_LATEST_API_URL)) {
            return CheckResult.Error("Refusing untrusted update API URL.")
        }
        val request = Request.Builder()
            .url(RELEASES_LATEST_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "TigerBeats-Studio/$currentVersion")
            .build()

        return try {
            executeWithVerifiedRedirects(apiClient, request).use { response ->
                when (response.code) {
                    200 -> {
                        val body = response.body?.string().orEmpty()
                        parseReleaseJson(body, currentVersion, currentVersionCode).fold(
                            onSuccess = { info ->
                                cachedLatestUpdate = info
                                CheckResult.Success(info)
                            },
                            onFailure = { err ->
                                CheckResult.Error(
                                    err.message ?: "Could not parse GitHub release metadata."
                                )
                            }
                        )
                    }
                    404 -> CheckResult.Error("No published GitHub releases yet.", 404)
                    403, 429 -> CheckResult.Error("GitHub rate limit reached. Try again later.", response.code)
                    else -> CheckResult.Error("GitHub returned HTTP ${response.code}.", response.code)
                }
            }
        } catch (t: Throwable) {
            CheckResult.Error("Unable to reach GitHub. Check your internet connection.")
        }
    }

    fun getCachedUpdate(): UpdateInfo? = cachedLatestUpdate

    fun getDownloadedApkFile(): File? {
        val path = downloadedApkPath ?: return null
        val file = File(path)
        return if (file.isFile && file.length() >= MIN_VALID_APK_BYTES) file else null
    }

    fun hasDownloadedUpdateFor(tagName: String): Boolean =
        tagName.isNotBlank() && downloadedVersionTag == tagName && getDownloadedApkFile() != null

    fun hasZipApkHeader(header: ByteArray, length: Int): Boolean {
        return length >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    fun downloadLatestApk(
        context: Context,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> {
        val update = cachedLatestUpdate
            ?: return Result.failure(IllegalStateException("Check for updates first."))
        if (!update.hasUpdate || update.apkDownloadUrl.isBlank()) {
            return Result.failure(IllegalStateException("No newer APK release is available."))
        }
        return downloadApk(context, update, onProgress)
    }

    private fun downloadApk(
        context: Context,
        update: UpdateInfo,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> {
        if (!isSafeGitHubAssetUrl(update.apkDownloadUrl)) {
            return Result.failure(IllegalArgumentException("Refusing untrusted download URL."))
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("An update download is already in progress."))
        }
        val updatesDir = File(context.cacheDir, UPDATE_CACHE_DIR)
        val fileName = sanitizeApkFileName(update.apkName, update.tagName)
        val targetFile = File(updatesDir, fileName)
        val partFile = File(updatesDir, "$fileName.part")
        if (!isInsideUpdatesCache(context, targetFile) ||
            runCatching { partFile.canonicalFile.parentFile != updatesDir.canonicalFile }.getOrDefault(true)
        ) {
            downloadInFlight.set(false)
            return Result.failure(SecurityException("Refusing unsafe update cache path."))
        }

        return try {
            if (!updatesDir.exists()) updatesDir.mkdirs()
            updatesDir.listFiles()?.forEach { old ->
                if (old.isFile && old.name != fileName) {
                    runCatching { old.delete() }
                }
            }

            val req = Request.Builder()
                .url(update.apkDownloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "TigerBeats-Studio/${update.currentVersion}")
                .build()

            executeWithVerifiedRedirects(downloadClient, req).use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(IllegalStateException("Download failed (HTTP ${response.code})."))
                }
                val finalUrl = response.request.url.toString()
                if (!isSafeGitHubAssetUrl(finalUrl)) {
                    return Result.failure(SecurityException("Download redirected to an untrusted host."))
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                if (contentType.startsWith("text/html")) {
                    return Result.failure(IllegalStateException("Server returned HTML instead of an APK file."))
                }
                val body = response.body
                    ?: return Result.failure(IllegalStateException("Empty APK download response."))
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: update.apkSizeBytes

                var downloaded = 0L
                var lastPct = -1
                var lastEmitMs = 0L
                val firstHeader = ByteArray(4)
                var headerRead = 0

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        onProgress(0, 0L, totalBytes)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            if (headerRead < 4) {
                                val take = minOf(4 - headerRead, read)
                                System.arraycopy(buffer, 0, firstHeader, headerRead, take)
                                headerRead += take
                            }
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            val pct = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            } else 0
                            if (pct != lastPct && (pct - lastPct >= 2 || now - lastEmitMs >= 250L)) {
                                lastPct = pct
                                lastEmitMs = now
                                onProgress(pct, downloaded, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }

                if (downloaded < MIN_VALID_APK_BYTES || !hasZipApkHeader(firstHeader, headerRead)) {
                    runCatching { partFile.delete() }
                    return Result.failure(IllegalStateException("Downloaded file is not a valid APK package."))
                }
                if (targetFile.exists()) {
                    runCatching { targetFile.delete() }
                }
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    runCatching { partFile.delete() }
                }
                downloadedApkPath = targetFile.absolutePath
                downloadedVersionTag = update.tagName
                onProgress(100, downloaded, downloaded)
                Result.success(targetFile)
            }
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            Result.failure(t)
        } finally {
            downloadInFlight.set(false)
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun launchApkInstaller(activity: Activity, apkFile: File? = getDownloadedApkFile()): InstallResult {
        val file = apkFile ?: return InstallResult.MISSING_FILE
        if (!isInsideUpdatesCache(activity, file) || !file.isFile || file.length() < MIN_VALID_APK_BYTES) {
            return InstallResult.MISSING_FILE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages(activity)) {
            awaitingInstallPermission = true
            downloadedApkPath = file.absolutePath
            return try {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(permIntent)
                InstallResult.NEEDS_INSTALL_PERMISSION
            } catch (_: ActivityNotFoundException) {
                InstallResult.FAILED
            }
        }

        awaitingInstallPermission = false
        return try {
            val contentUri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                file
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(installIntent)
            InstallResult.LAUNCHED
        } catch (_: Throwable) {
            InstallResult.FAILED
        }
    }

    fun resumePendingInstallIfPermitted(activity: Activity): InstallResult? {
        if (!awaitingInstallPermission) return null
        if (!canInstallPackages(activity)) return null
        val file = getDownloadedApkFile() ?: run {
            awaitingInstallPermission = false
            return null
        }
        return launchApkInstaller(activity, file)
    }

    fun openReleasesPage(activity: Activity, rawUrl: String? = cachedLatestUpdate?.releasePageUrl): Boolean {
        val safeUrl = rawUrl?.takeIf {
            isSafeGitHubAssetUrl(it) && it.startsWith("https://github.com/$REPO_OWNER/$REPO_NAME")
        } ?: RELEASES_PAGE_URL
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
