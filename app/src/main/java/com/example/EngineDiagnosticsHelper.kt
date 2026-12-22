package com.example

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

enum class DiagStatus { OK, WARN, ERROR }

data class EngineCheckItem(
    val id: String,
    val title: String,
    val status: DiagStatus,
    val detail: String
)

/**
 * Real runtime diagnostics for TigerBeats Studio's download, media, and authentication stack.
 */
object EngineDiagnosticsHelper {

    fun runChecks(context: Context): List<EngineCheckItem> {
        val appCtx = context.applicationContext
        val checks = ArrayList<EngineCheckItem>()

        // 1) yt-dlp version & readiness
        val ytdlpVer = runCatching { YoutubeDL.getInstance().version(appCtx) }.getOrNull()
        checks.add(
            if (!ytdlpVer.isNullOrBlank()) {
                EngineCheckItem("ytdlp", "yt-dlp Engine", DiagStatus.OK, "Installed version: $ytdlpVer")
            } else {
                EngineCheckItem("ytdlp", "yt-dlp Engine", DiagStatus.WARN, "Not yet initialized or version unavailable")
            }
        )

        // 2) FFmpeg & libavdevice.so.61 check
        val pkgDir = File(appCtx.noBackupFilesDir, "youtubedl-android/packages")
        val ffmpegLibDir = File(pkgDir, "ffmpeg/usr/lib")
        val ffmpegBin = File(pkgDir, "ffmpeg/usr/bin/ffmpeg")
        val libavdevice = File(ffmpegLibDir, "libavdevice.so.61")
        val hasFfmpegOk = (ffmpegBin.exists() && ffmpegBin.length() > 10_000L) ||
            File(appCtx.applicationInfo.nativeLibraryDir, "libffmpeg.so").exists()
        val hasAvDev = libavdevice.exists() && libavdevice.length() > 1_000L
        checks.add(
            when {
                hasFfmpegOk && hasAvDev -> EngineCheckItem("ffmpeg", "FFmpeg & libavdevice.so.61", DiagStatus.OK, "Bundled binary & shared libraries healthy")
                hasFfmpegOk -> EngineCheckItem("ffmpeg", "FFmpeg & libavdevice.so.61", DiagStatus.WARN, "FFmpeg present; libavdevice.so.61 may need re-extract")
                else -> EngineCheckItem("ffmpeg", "FFmpeg & libavdevice.so.61", DiagStatus.ERROR, "FFmpeg binary missing — tap Update/Repair")
            }
        )

        // 3) Python runtime check
        val pyDir = File(pkgDir, "python/usr")
        val pyZip = File(appCtx.noBackupFilesDir, "youtubedl-android/youtubedl-android/yt-dlp")
        checks.add(
            if (pyDir.exists() || pyZip.exists()) {
                EngineCheckItem("python", "Python 3 Runtime", DiagStatus.OK, "Embedded runtime directory detected")
            } else {
                EngineCheckItem("python", "Python 3 Runtime", DiagStatus.WARN, "Extracted lazily on first YouTube job")
            }
        )

        // 4) QuickJS JS runtime check
        val qjs = File(appCtx.applicationInfo.nativeLibraryDir, "libqjs.so")
        checks.add(
            if (qjs.exists()) {
                EngineCheckItem("qjs", "QuickJS (Signature Solver)", DiagStatus.OK, "libqjs.so ready (${qjs.length() / 1024} KB)")
            } else {
                EngineCheckItem("qjs", "QuickJS (Signature Solver)", DiagStatus.WARN, "libqjs.so not found in nativeLibraryDir")
            }
        )

        // 5) PO Token / BotGuard freshness
        val pot = PoTokenManager.getCached(appCtx)
        val potFresh = pot.isFresh()
        checks.add(
            when {
                potFresh -> EngineCheckItem("pot", "PO Token (BotGuard)", DiagStatus.OK, "Fresh token (${pot.source})")
                pot.hasVisitorData -> EngineCheckItem("pot", "PO Token (BotGuard)", DiagStatus.WARN, "Visitor data cached; token refreshes on demand")
                else -> EngineCheckItem("pot", "PO Token (BotGuard)", DiagStatus.WARN, "Will auto-mint on next YouTube challenge")
            }
        )

        // 6) YouTube Auth Cookies
        val hasCookies = runCatching { PoTokenManager.hasAuthenticatedYouTubeCookies() }.getOrDefault(false)
        checks.add(
            if (hasCookies) {
                EngineCheckItem("cookies", "YouTube Session Cookies", DiagStatus.OK, "Signed in — bypasses guest bot checks")
            } else {
                EngineCheckItem("cookies", "YouTube Session Cookies", DiagStatus.WARN, "Guest mode — sign in once if YouTube asks for bot verification")
            }
        )

        // 7) Ad Shield status
        val adCfg = UBlockLiteEngine.ensureLoaded(appCtx)
        checks.add(
            EngineCheckItem(
                "adblock",
                "uBlock Lite Ad Shield",
                if (adCfg.enabled) DiagStatus.OK else DiagStatus.WARN,
                if (adCfg.enabled) "ON (${adCfg.mode.label} · ${adCfg.activeRuleCount()} rules)" else "OFF — ads allowed"
            )
        )

        // 8) Network connectivity
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(net)
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val netKind = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile Data"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "VPN"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            else -> "Offline"
        }
        checks.add(
            if (hasInternet) {
                EngineCheckItem("net", "Network Connectivity", DiagStatus.OK, "Online via $netKind")
            } else {
                EngineCheckItem("net", "Network Connectivity", DiagStatus.ERROR, "No active internet connection")
            }
        )

        return checks
    }
}

data class CachedLyricsEntry(
    val key: String,
    val title: String,
    val artist: String,
    val content: String,
    val offsetMs: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Offline lyrics cache supporting manual timing offset nudging, offline editing, and `.lrc` export.
 */
object OfflineLyricsCache {
    private const val DIR_NAME = "lyrics_cache_v1"
    private val LRC_TAG_REGEX = Pattern.compile("\\[(\\d{2}):(\\d{2})\\.(\\d{2,3})\\]")

    private fun cacheDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun sanitizeKey(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(64).ifEmpty { "track" }

    fun save(
        context: Context,
        title: String,
        artist: String,
        content: String,
        offsetMs: Long = 0L,
        customKey: String? = null
    ): CachedLyricsEntry {
        val key = customKey?.let { sanitizeKey(it) } ?: sanitizeKey("${artist}_$title")
        val entry = CachedLyricsEntry(
            key = key,
            title = title.ifBlank { "Untitled Track" },
            artist = artist.ifBlank { "Unknown Artist" },
            content = content,
            offsetMs = offsetMs,
            updatedAtMs = System.currentTimeMillis()
        )
        val obj = org.json.JSONObject()
            .put("key", entry.key)
            .put("title", entry.title)
            .put("artist", entry.artist)
            .put("content", entry.content)
            .put("offsetMs", entry.offsetMs)
            .put("updatedAtMs", entry.updatedAtMs)
        runCatching { File(cacheDir(context), "$key.json").writeText(obj.toString()) }
        return entry
    }

    fun listAll(context: Context): List<CachedLyricsEntry> {
        val files = cacheDir(context).listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                val obj = org.json.JSONObject(file.readText())
                CachedLyricsEntry(
                    key = obj.optString("key", file.nameWithoutExtension),
                    title = obj.optString("title", file.nameWithoutExtension),
                    artist = obj.optString("artist", ""),
                    content = obj.optString("content", ""),
                    offsetMs = obj.optLong("offsetMs", 0L),
                    updatedAtMs = obj.optLong("updatedAtMs", file.lastModified())
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun delete(context: Context, key: String) {
        runCatching { File(cacheDir(context), "${sanitizeKey(key)}.json").delete() }
    }

    /** Applies a timing offset (in milliseconds) to all `[mm:ss.xx]` LRC tags inside [raw]. */
    fun applyOffset(raw: String, offsetMs: Long): String {
        if (offsetMs == 0L) return raw
        val matcher = LRC_TAG_REGEX.matcher(raw)
        val sb = StringBuffer()
        while (matcher.find()) {
            val min = matcher.group(1)?.toLongOrNull() ?: 0L
            val sec = matcher.group(2)?.toLongOrNull() ?: 0L
            val fracRaw = matcher.group(3) ?: "00"
            val fracMs = if (fracRaw.length == 2) fracRaw.toLong() * 10L else fracRaw.toLong()
            val total = (min * 60_000L + sec * 1000L + fracMs + offsetMs).coerceAtLeast(0L)
            val nMin = total / 60_000L
            val nSec = (total % 60_000L) / 1000L
            val nCs = (total % 1000L) / 10L
            val formatted = String.format(Locale.US, "[%02d:%02d.%02d]", nMin, nSec, nCs)
            matcher.appendReplacement(sb, formatted)
        }
        matcher.appendTail(sb)
        return sb.toString()
    }

    /** Exports lyrics as a `.lrc` file into Downloads/TigerBeatsStudio via MediaStore. */
    fun exportLrcToDownloads(context: Context, title: String, lrcText: String): Boolean {
        val safeName = title.replace(Regex("[^a-zA-Z0-9._\\- ]+"), "_").trim().ifEmpty { "lyrics" }
        val fileName = "${safeName}_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())}.lrc"
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TigerBeatsStudio")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(lrcText.toByteArray(Charsets.UTF_8))
                }
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TigerBeatsStudio").apply { mkdirs() }
                File(dir, fileName).writeText(lrcText, Charsets.UTF_8)
                true
            }
        }.getOrDefault(false)
    }
}
