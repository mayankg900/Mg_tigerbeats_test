package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

enum class SafetyRiskLevel {
    LOW,
    CAUTION,
    HIGH
}

data class DownloadSafetyReport(
    val riskLevel: SafetyRiskLevel,
    val title: String,
    val summary: String,
    val sha256: String? = null,
    val virusTotalUrl: String? = null,
    val findings: List<String> = emptyList()
)

/**
 * Real, honest on-device download safety & integrity checker (zero fake AV animations).
 *
 * Performs:
 * - Risky/double-extension inspection (e.g., .mp4.apk, .exe, .dex, .sh, .bat).
 * - Magic-byte disguise detection (catches APKs/ZIPs/ELF/PE executables disguised as media).
 * - Source URL reputation lookup against UBlockLiteEngine's risky/malware blocklist.
 * - Real SHA-256 cryptographic hash + 1-tap VirusTotal cloud multi-engine lookup URL.
 */
object DownloadSafetyScanner {

    private const val PREFS_NAME = "tigerbeats_safety_prefs"
    private const val KEY_AUTO_SCAN = "auto_scan_downloads"

    private val DANGEROUS_EXTS = setOf(
        "apk", "xapk", "apks", "dex", "jar", "exe", "msi", "bat", "cmd", "ps1", "sh", "scr", "vbs", "so"
    )
    private val MEDIA_EXTS = setOf("mp3", "mp4", "m4a", "flac", "wav", "ogg", "webm", "mkv", "mov", "jpg", "png")

    fun isAutoScanEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SCAN, true)
    }

    fun setAutoScanEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SCAN, enabled)
            .apply()
    }

    fun inspectUrlBeforeDownload(url: String, suggestedFilename: String? = null): DownloadSafetyReport {
        val findings = mutableListOf<String>()
        var level = SafetyRiskLevel.LOW

        val risky = UBlockLiteEngine.evaluateRiskySite(url)
        if (risky.blocked) {
            findings.add("Blocked source domain (${risky.listName})")
            level = SafetyRiskLevel.HIGH
        }
        if (url.startsWith("http://", ignoreCase = true)) {
            findings.add("Unencrypted HTTP download link")
            if (level == SafetyRiskLevel.LOW) level = SafetyRiskLevel.CAUTION
        }

        val nameToCheck = (suggestedFilename?.takeIf { it.isNotBlank() }
            ?: runCatching { Uri.parse(url).lastPathSegment.orEmpty() }.getOrDefault(""))
            .lowercase(Locale.ROOT)
        val parts = nameToCheck.split('.').filter { it.isNotBlank() }
        val finalExt = parts.lastOrNull().orEmpty()
        if (finalExt in DANGEROUS_EXTS) {
            findings.add("Executable/installer file (.$finalExt) — verify publisher before opening")
            level = SafetyRiskLevel.HIGH
        }
        if (parts.size >= 3 && parts[parts.size - 2] in MEDIA_EXTS && finalExt in DANGEROUS_EXTS) {
            findings.add("Suspicious double extension (.$finalExt disguised as media)")
            level = SafetyRiskLevel.HIGH
        }

        return when (level) {
            SafetyRiskLevel.HIGH -> DownloadSafetyReport(
                riskLevel = level,
                title = "High Risk Link",
                summary = findings.joinToString(" · "),
                findings = findings
            )
            SafetyRiskLevel.CAUTION -> DownloadSafetyReport(
                riskLevel = level,
                title = "Caution",
                summary = findings.joinToString(" · "),
                findings = findings
            )
            SafetyRiskLevel.LOW -> DownloadSafetyReport(
                riskLevel = level,
                title = "Link Looks Clean",
                summary = "HTTPS source & safe file type. Always verify unfamiliar downloads.",
                findings = emptyList()
            )
        }
    }

    suspend fun scanLocalFile(file: File, sourceUrl: String? = null): DownloadSafetyReport =
        withContext(Dispatchers.IO) {
            if (!file.exists() || !file.isFile) {
                return@withContext DownloadSafetyReport(
                    riskLevel = SafetyRiskLevel.CAUTION,
                    title = "File Unavailable",
                    summary = "Could not read file for integrity check."
                )
            }
            val findings = mutableListOf<String>()
            var level = SafetyRiskLevel.LOW

            if (!sourceUrl.isNullOrBlank()) {
                val urlReport = inspectUrlBeforeDownload(sourceUrl, file.name)
                findings.addAll(urlReport.findings)
                level = urlReport.riskLevel
            } else {
                val nameReport = inspectUrlBeforeDownload("https://local.file/${file.name}", file.name)
                findings.addAll(nameReport.findings)
                level = nameReport.riskLevel
            }

            // Inspect magic bytes for executables disguised as media files
            val header = ByteArray(8)
            val readCount = runCatching {
                FileInputStream(file).use { it.read(header) }
            }.getOrDefault(0)
            val ext = file.extension.lowercase(Locale.ROOT)
            if (readCount >= 4 && ext in MEDIA_EXTS) {
                val isZipOrApk = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
                val isElf = header[0] == 0x7F.toByte() && header[1] == 0x45.toByte() &&
                    header[2] == 0x4C.toByte() && header[3] == 0x46.toByte()
                val isPeExe = header[0] == 0x4D.toByte() && header[1] == 0x5A.toByte()
                if (isZipOrApk || isElf || isPeExe) {
                    findings.add("File signature mismatch: executable/archive bytes inside .$ext file")
                    level = SafetyRiskLevel.HIGH
                }
            }

            // Compute real SHA-256 digest for optional VirusTotal cloud AV check
            val sha256 = runCatching {
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(16 * 1024)
                FileInputStream(file).use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }.getOrNull()

            val vtUrl = sha256?.let { "https://www.virustotal.com/gui/file/$it" }

            val (title, summary) = when (level) {
                SafetyRiskLevel.HIGH -> "Threat Warning" to findings.joinToString(" · ")
                SafetyRiskLevel.CAUTION -> "Caution" to findings.joinToString(" · ")
                SafetyRiskLevel.LOW -> "Integrity Check Passed" to
                    "No dangerous signature or disguised executable found. Tap VirusTotal for 70-engine cloud scan."
            }
            DownloadSafetyReport(
                riskLevel = level,
                title = title,
                summary = summary,
                sha256 = sha256,
                virusTotalUrl = vtUrl,
                findings = findings
            )
        }

    fun openVirusTotalReport(context: Context, virusTotalUrl: String) {
        val intent = Intent(context, YouTubeActivity::class.java)
            .putExtra(YouTubeActivity.EXTRA_INITIAL_URL, virusTotalUrl)
            .putExtra(YouTubeActivity.EXTRA_BROWSER_MODE, true)
        context.startActivity(intent)
    }
}
