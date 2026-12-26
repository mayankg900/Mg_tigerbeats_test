package com.example

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast

/**
 * Real external downloader integration (1DM / 1DM+ / IDM / ADM) with headers preserved,
 * falling back cleanly to Android's system DownloadManager when no external downloader is installed.
 */
object ExternalDownloaderBridge {

    data class InstalledDownloader(
        val packageName: String,
        val displayName: String
    )

    private val KNOWN_DOWNLOADERS = listOf(
        "idm.internet.download.manager.plus" to "1DM+",
        "idm.internet.download.manager" to "1DM",
        "idm.internet.download.manager.adm.lite" to "IDM Lite",
        "com.dv.adm" to "ADM",
        "com.dv.adm.pay" to "ADM Pro"
    )

    fun detectInstalled(context: Context): InstalledDownloader? {
        val pm = context.packageManager
        for ((pkg, name) in KNOWN_DOWNLOADERS) {
            val found = runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
                true
            }.getOrDefault(false)
            if (found) return InstalledDownloader(pkg, name)
        }
        return null
    }

    /**
     * Dispatches [url] to installed 1DM/IDM/ADM with matching Referer, User-Agent, and Cookies.
     * Falls back to Android DownloadManager when none is installed.
     */
    fun dispatchDownload(
        context: Context,
        url: String,
        refererUrl: String? = null,
        userAgent: String? = null,
        suggestedFilename: String? = null,
        mimeType: String? = null,
        preferExternal: Boolean = true
    ): Boolean {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("https://", true) && !cleanUrl.startsWith("http://", true)) {
            Toast.makeText(context, "Invalid download URL.", Toast.LENGTH_SHORT).show()
            return false
        }

        // Pre-download real safety check
        val report = DownloadSafetyScanner.inspectUrlBeforeDownload(cleanUrl, suggestedFilename)
        if (report.riskLevel == SafetyRiskLevel.HIGH && DownloadSafetyScanner.isAutoScanEnabled(context)) {
            Toast.makeText(context, "Blocked risky download: ${report.summary}", Toast.LENGTH_LONG).show()
            return false
        }

        val cookies = runCatching {
            CookieManager.getInstance().getCookie(cleanUrl)
                ?: refererUrl?.let { CookieManager.getInstance().getCookie(it) }
        }.getOrNull()

        if (preferExternal) {
            val installed = detectInstalled(context)
            if (installed != null) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                    `package` = installed.packageName
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (!refererUrl.isNullOrBlank()) putExtra("extra_referer", refererUrl)
                    if (!userAgent.isNullOrBlank()) putExtra("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) putExtra("extra_cookies", cookies)
                    if (!suggestedFilename.isNullOrBlank()) putExtra("title", suggestedFilename)
                    putExtra("secure_uri", true)
                }
                val launched = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (launched) {
                    Toast.makeText(context, "Sent to ${installed.displayName}", Toast.LENGTH_SHORT).show()
                    return true
                }
            }
        }

        // System DownloadManager fallback (resumable, survives app close, shows progress notification)
        return try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return false
            val fileName = suggestedFilename?.takeIf { it.isNotBlank() }
                ?: URLUtil.guessFileName(cleanUrl, null, mimeType)
            val req = DownloadManager.Request(Uri.parse(cleanUrl)).apply {
                setTitle(fileName)
                setDescription("Downloading via TigerBeats Studio")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                if (!refererUrl.isNullOrBlank()) addRequestHeader("Referer", refererUrl)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
            }
            dm.enqueue(req)
            Toast.makeText(context, "Downloading: $fileName", Toast.LENGTH_SHORT).show()
            true
        } catch (_: Exception) {
            Toast.makeText(context, "Could not start download.", Toast.LENGTH_SHORT).show()
            false
        }
    }
}
