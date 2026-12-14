package com.example

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Seal / YTDLnis-Grade On-Device yt-dlp + FFmpeg + QuickJS EJS + PO Token Engine
 * (powered by io.github.junkfood02.youtubedl-android 0.18.1).
 *
 * - Fixes youtubedl-android 0.18.1 GitHub Issue #369 (`libffmpeg.zip.so` missing `libc++_shared.so` required by
 *   `librubberband.so`, `libx265.so`, `libsrt.so`, `libvmaf.so`, `libzimg.so`) by ensuring `libc++_shared.so` is
 *   extracted from `libpython.zip.so` and mirrored into `packages/ffmpeg/usr/lib/libc++_shared.so`.
 * - Supports official `YoutubeDL.updateYoutubeDL` (pure-Python `yt-dlp` script zipapp update, no native `.so`/`.dex`/`.jar`
 *   downloads) so stale bundled `yt-dlp` (`2025.11.12`) upgrades cleanly to current YouTube-compatible releases.
 * - Decoupled 2-stage audio pipeline: yt-dlp extracts raw audio cleanly (`bestaudio[ext=m4a]/bestaudio/best`, 2–72%)
 *   and dedicated bundled FFmpeg encodes genuine MP3 (libmp3lame), M4A (AAC), WAV (PCM 16-bit), or FLAC (+ optional 3-band EQ, 74–94%).
 * - Uses ASCII-safe on-disk output template (`tb_media.%(ext)s`) + `--print-to-file before_dl:title` so Unicode/emoji YouTube titles
 *   never cause Android filesystem errors while preserving the exact track title.
 */
object SealYtDlpEngine {
    private const val TAG = "SealYtDlpEngine"
    private const val ENGINE_PREFS = "tigerbeats_seal_engine_prefs"
    private const val KEY_LAST_UPDATE_CHECK_MS = "last_ytdlp_update_check_ms"
    private const val AUTO_UPDATE_INTERVAL_MS = 12L * 60L * 60L * 1000L

    private val initAttempted = AtomicBoolean(false)
    private val sessionUpdateAttempted = AtomicBoolean(false)
    @Volatile var isYtDlpReady: Boolean = false
        private set
    @Volatile var isFfmpegReady: Boolean = false
        private set
    @Volatile var isFfmpegVerified: Boolean = false
        private set
    @Volatile private var ytDlpVersion: String = ""
    @Volatile private var ffmpegVersion: String = ""
    @Volatile private var lastUpdateChannel: String = "stable"
    @Volatile private var lastUpdateNote: String = ""
    @Volatile private var lastInitError: String? = null
    @Volatile private var lastFfmpegError: String? = null
    @Volatile private var activeFfmpegProcess: Process? = null
    @Volatile private var cachedFfmpegBinName: String = ""
    @Volatile private var cachedJsRuntimeName: String = ""
    @Volatile private var cachedFfmpegLibsOk: Boolean = false
    @Volatile private var cachedCppOk: Boolean = false
    @Volatile private var cachedBundledLibPaths: String? = null

    private fun refreshCachedBinaryFlags(context: Context) {
        val appCtx = context.applicationContext
        cachedFfmpegBinName = findBundledFfmpegBinary(appCtx)?.name.orEmpty()
        cachedJsRuntimeName = findBundledJsRuntime(appCtx)?.first.orEmpty()
        cachedFfmpegLibsOk = hasExtractedFfmpegLibs(appCtx)
        cachedCppOk = hasCppSharedLib(appCtx)
        cachedBundledLibPaths = null
    }

    data class SealDownloadResult(
        val file: File,
        val title: String,
        val mimeType: String,
        val extension: String
    )

    data class BuiltCommandSpec(
        val options: List<Pair<String, String?>>,
        val extractorArgs: String?,
        val formatSelector: String
    )

    data class UpdateResult(
        val updated: Boolean,
        val upToDate: Boolean,
        val version: String,
        val message: String
    )

    private fun packagesRootDir(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "youtubedl-android/packages")

    /** Returns true when `libffmpeg.zip.so` shared codec libraries (`libavcodec`, `libavformat`) are extracted on disk. */
    internal fun hasExtractedFfmpegLibs(context: Context): Boolean {
        val libDir = File(packagesRootDir(context), "ffmpeg/usr/lib")
        if (!libDir.isDirectory) return false
        val files = libDir.listFiles() ?: return false
        var hasAvCodec = false
        var hasAvFormat = false
        for (f in files) {
            val name = f.name
            if (name.startsWith("libavcodec.so")) hasAvCodec = true
            if (name.startsWith("libavformat.so")) hasAvFormat = true
            if (hasAvCodec && hasAvFormat) return true
        }
        return false
    }

    /**
     * Returns true when `libc++_shared.so` (required by `librubberband.so`, `libx265.so`, `libsrt.so`, etc.
     * in `youtubedl-android:ffmpeg:0.18.1` — GitHub Issue #369) is present in `ffmpeg/usr/lib` or `python/usr/lib`.
     */
    internal fun hasCppSharedLib(context: Context): Boolean {
        val ffCpp = File(packagesRootDir(context), "ffmpeg/usr/lib/libc++_shared.so")
        if (ffCpp.isFile && ffCpp.length() > 16_384L) return true
        val pyCpp = File(packagesRootDir(context), "python/usr/lib/libc++_shared.so")
        return pyCpp.isFile && pyCpp.length() > 16_384L
    }

    /** Returns true when `libpython.zip.so` shared libraries and the `yt-dlp` entrypoint exist on disk. */
    private fun hasExtractedPythonAndYtDlp(context: Context): Boolean {
        val baseDir = File(context.applicationContext.noBackupFilesDir, "youtubedl-android")
        val pyLibDir = File(baseDir, "packages/python/usr/lib")
        val ytDlpScript = File(baseDir, "yt-dlp/yt-dlp")
        return pyLibDir.isDirectory && (pyLibDir.listFiles()?.isNotEmpty() == true) && ytDlpScript.isFile && ytDlpScript.length() > 10_000L
    }

    private fun deleteRecursivelyQuiet(target: File) {
        try {
            if (target.isDirectory) {
                target.listFiles()?.forEach { deleteRecursivelyQuiet(it) }
            }
            target.delete()
        } catch (_: Exception) {}
    }

    private fun unzipPreservingSymlinks(zipFile: File, targetDir: File) {
        try {
            val cls = Class.forName("com.yausername.youtubedl_common.utils.ZipUtils")
            val instance = cls.getField("INSTANCE").get(null)
            val unzipMethod = cls.getMethod("unzip", File::class.java, File::class.java)
            unzipMethod.invoke(instance, zipFile, targetDir)
            return
        } catch (e: Exception) {
            Log.w(TAG, "ZipUtils reflection fallback to direct ZipInputStream: ${e.message}")
        }
        val canonicalRoot = targetDir.canonicalPath
        java.util.zip.ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            val buf = ByteArray(65536)
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { out ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    /**
     * Extracts `usr/lib/libc++_shared.so` from `libpython.zip.so` (if missing) and mirrors it into
     * `packages/ffmpeg/usr/lib/libc++_shared.so` to solve youtubedl-android 0.18.1 Issue #369.
     */
    @Synchronized
    internal fun ensureCppSharedLib(context: Context): Boolean {
        val appCtx = context.applicationContext
        val ffLibDir = File(packagesRootDir(appCtx), "ffmpeg/usr/lib")
        val ffCpp = File(ffLibDir, "libc++_shared.so")
        val pyLibDir = File(packagesRootDir(appCtx), "python/usr/lib")
        val pyCpp = File(pyLibDir, "libc++_shared.so")

        if (ffCpp.isFile && ffCpp.length() > 16_384L) {
            return true
        }
        if (pyCpp.isFile && pyCpp.length() > 16_384L) {
            return try {
                ffLibDir.mkdirs()
                pyCpp.copyTo(ffCpp, overwrite = true)
                ffCpp.isFile && ffCpp.length() > 16_384L
            } catch (e: Exception) {
                Log.w(TAG, "Copy libc++_shared.so to ffmpeg lib dir failed: ${e.message}")
                true // Still present in python/usr/lib which is on LD_LIBRARY_PATH
            }
        }

        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val pyZip = nativeDir?.let { File(it, "libpython.zip.so") }
        if (pyZip == null || !pyZip.isFile || pyZip.length() < 1024L) {
            return false
        }
        return try {
            java.util.zip.ZipInputStream(pyZip.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                val buf = ByteArray(65536)
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith("libc++_shared.so")) {
                        ffLibDir.mkdirs()
                        ffCpp.outputStream().use { out ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                        if (!pyCpp.isFile && pyLibDir.isDirectory) {
                            try { ffCpp.copyTo(pyCpp, overwrite = true) } catch (_: Exception) {}
                        }
                        return ffCpp.isFile && ffCpp.length() > 16_384L
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed extracting libc++_shared.so from libpython.zip.so: ${e.message}")
            false
        }
    }

    /**
     * Repairs a missing or partial `packages/ffmpeg/usr/lib` extraction by unzipping `nativeLibraryDir/libffmpeg.zip.so`
     * with `youtubedl_common`'s `ZipUtils.unzip` (which preserves POSIX `.so` symlinks required by Android's dynamic linker)
     * and ensuring `libc++_shared.so` is present alongside FFmpeg's codec libraries.
     */
    @Synchronized
    fun repairFfmpegIfNeeded(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (hasExtractedFfmpegLibs(appCtx) && findBundledFfmpegBinary(appCtx) != null) {
            ensureCppSharedLib(appCtx)
            if (hasCppSharedLib(appCtx)) {
                return true
            }
        }
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val zipLib = nativeDir?.let { File(it, "libffmpeg.zip.so") }
        if (zipLib == null || !zipLib.isFile || zipLib.length() < 1024L) {
            lastFfmpegError = "libffmpeg.zip.so missing from nativeLibraryDir (${nativeDir?.absolutePath ?: "null"})"
            Log.w(TAG, lastFfmpegError.orEmpty())
            return false
        }
        val ffmpegDir = File(packagesRootDir(appCtx), "ffmpeg")
        return try {
            deleteRecursivelyQuiet(ffmpegDir)
            ffmpegDir.mkdirs()
            unzipPreservingSymlinks(zipLib, ffmpegDir)
            ensureCppSharedLib(appCtx)
            cachedBundledLibPaths = null
            val ok = hasExtractedFfmpegLibs(appCtx) && hasCppSharedLib(appCtx)
            if (ok) {
                lastFfmpegError = null
                isFfmpegReady = findBundledFfmpegBinary(appCtx) != null
                isFfmpegVerified = false
            } else {
                lastFfmpegError = if (!hasExtractedFfmpegLibs(appCtx)) {
                    "FFmpeg shared libraries did not unpack cleanly"
                } else {
                    "libc++_shared.so missing for FFmpeg dynamic linker"
                }
            }
            ok
        } catch (e: Exception) {
            lastFfmpegError = "FFmpeg repair failed: ${e.message ?: e.javaClass.simpleName}"
            Log.w(TAG, lastFfmpegError.orEmpty())
            false
        }
    }

    /** Runs a quick `libffmpeg.so -version` probe to confirm dynamic linking succeeds on this device. */
    @Synchronized
    private fun verifyFfmpegExecutable(context: Context, force: Boolean = false): Boolean {
        if (isFfmpegVerified && !force) return true
        val bin = findBundledFfmpegBinary(context) ?: return false
        if (!hasExtractedFfmpegLibs(context)) return false
        ensureCppSharedLib(context)
        return try {
            val pb = ProcessBuilder(listOf(bin.absolutePath, "-version")).redirectErrorStream(true)
            configureFfmpegEnvironment(context, pb)
            val proc = pb.start()
            val outText = StringBuilder()
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(512)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            if (outText.length < 800) outText.append(buf, 0, n)
                        }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            val done = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                proc.waitFor(15, TimeUnit.SECONDS)
            } else {
                proc.waitFor()
                true
            }
            if (!done) {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        proc.destroyForcibly()
                    } else {
                        proc.destroy()
                    }
                } catch (_: Exception) {}
                lastFfmpegError = "FFmpeg self-test timed out"
                return false
            }
            try { reader.join(500L) } catch (_: InterruptedException) {}
            val rawOut = outText.toString()
            val ok = proc.exitValue() == 0 && rawOut.contains("ffmpeg version", ignoreCase = true)
            if (ok) {
                val verMatch = Regex("ffmpeg version\\s+([^\\s]+)", RegexOption.IGNORE_CASE).find(rawOut)
                ffmpegVersion = verMatch?.groupValues?.getOrNull(1)?.take(24).orEmpty()
                isFfmpegVerified = true
                lastFfmpegError = null
            } else {
                isFfmpegVerified = false
                lastFfmpegError = "FFmpeg probe exit=${proc.exitValue()} ${rawOut.trim().take(240)}"
                Log.w(TAG, lastFfmpegError.orEmpty())
            }
            ok
        } catch (e: Exception) {
            isFfmpegVerified = false
            lastFfmpegError = "FFmpeg probe failed: ${e.message ?: e.javaClass.simpleName}"
            Log.w(TAG, lastFfmpegError.orEmpty())
            false
        }
    }

    private fun refreshYtDlpVersion(context: Context): String {
        val ver = try {
            YoutubeDL.getInstance().version(context.applicationContext).orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
        if (ver.isNotEmpty()) {
            ytDlpVersion = ver
        }
        return ytDlpVersion
    }

    /**
     * Updates the pure-Python `yt-dlp` script zipapp via `youtubedl-android`'s built-in updater
     * (matching Seal & YTDLnis on GitHub/F-Droid). Tries STABLE first, then NIGHTLY fallback;
     * when [escalateToNightlyIfUpToDate] is true (e.g. after a YouTube extractor break), if
     * STABLE is already up-to-date it automatically escalates to NIGHTLY for the latest hotfix.
     */
    @Synchronized
    fun updateYtDlp(
        context: Context,
        preferNightly: Boolean = false,
        escalateToNightlyIfUpToDate: Boolean = false
    ): UpdateResult {
        val appCtx = context.applicationContext
        if (!ensureInitialized(appCtx)) {
            val msg = "yt-dlp not initialized (${lastInitError ?: "unavailable"})"
            lastUpdateNote = msg
            return UpdateResult(updated = false, upToDate = false, version = ytDlpVersion, message = msg)
        }
        val channels = if (preferNightly) {
            listOf(
                "nightly" to YoutubeDL.UpdateChannel._NIGHTLY,
                "stable" to YoutubeDL.UpdateChannel._STABLE
            )
        } else {
            listOf(
                "stable" to YoutubeDL.UpdateChannel._STABLE,
                "nightly" to YoutubeDL.UpdateChannel._NIGHTLY
            )
        }
        var lastErr: String? = null
        var sawUpToDateResult: UpdateResult? = null
        for ((name, channel) in channels) {
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(appCtx, channel)
                val ver = refreshYtDlpVersion(appCtx).ifBlank { "latest" }
                appCtx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis())
                    .apply()
                sessionUpdateAttempted.set(true)
                if (status == YoutubeDL.UpdateStatus.DONE) {
                    lastUpdateChannel = name
                    val msg = "yt-dlp updated ($name · $ver)"
                    lastUpdateNote = msg
                    return UpdateResult(updated = true, upToDate = true, version = ver, message = msg)
                }
                val msg = "yt-dlp up to date ($name · $ver)"
                sawUpToDateResult = UpdateResult(updated = false, upToDate = true, version = ver, message = msg)
                // If YouTube broke extraction on the latest stable release, escalate to nightly automatically
                if (escalateToNightlyIfUpToDate && name == "stable") {
                    Log.i(TAG, "yt-dlp stable is up to date ($ver) but YouTube failed; escalating to nightly channel")
                    continue
                }
                lastUpdateChannel = name
                lastUpdateNote = msg
                return sawUpToDateResult
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "yt-dlp $name update failed: $lastErr")
            }
        }
        if (sawUpToDateResult != null) {
            lastUpdateNote = sawUpToDateResult.message
            return sawUpToDateResult
        }
        val ver = refreshYtDlpVersion(appCtx)
        val msg = "yt-dlp update skipped (${lastErr?.take(120) ?: "offline"})"
        lastUpdateNote = msg
        return UpdateResult(updated = false, upToDate = false, version = ver, message = msg)
    }

    /** Silently refreshes `yt-dlp` once per 12h (or immediately if still on stale 2025 bundled version). */
    fun autoUpdateYtDlpIfStale(context: Context) {
        val appCtx = context.applicationContext
        if (!ensureInitialized(appCtx)) return
        val ver = refreshYtDlpVersion(appCtx)
        val prefs = appCtx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        val isBundledStale = ver.isBlank() || ver.startsWith("2025.") || ver.startsWith("2024.")
        val due = isBundledStale || (System.currentTimeMillis() - lastCheck > AUTO_UPDATE_INTERVAL_MS)
        if (due && sessionUpdateAttempted.compareAndSet(false, true)) {
            updateYtDlp(appCtx, preferNightly = false)
        }
    }

    /** Full 1-tap repair + live FFmpeg link verification + yt-dlp update (called from Converter UI). */
    fun runEngineUpdateAndSelfTest(context: Context, preferNightly: Boolean = false): String {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        repairFfmpegIfNeeded(appCtx)
        verifyFfmpegExecutable(appCtx, force = true)
        updateYtDlp(appCtx, preferNightly = preferNightly, escalateToNightlyIfUpToDate = preferNightly)
        refreshCachedBinaryFlags(appCtx)
        return statusJson(appCtx)
    }

    @Synchronized
    fun ensureInitialized(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isYtDlpReady || !hasExtractedPythonAndYtDlp(appCtx)) {
            if (initAttempted.get()) {
                initAttempted.set(false)
            }
            initAttempted.set(true)
            try {
                YoutubeDL.getInstance().init(appCtx)
                if (!hasExtractedPythonAndYtDlp(appCtx)) {
                    // Self-heal python libs if directory existed empty from an interrupted install
                    val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
                    val pyZip = nativeDir?.let { File(it, "libpython.zip.so") }
                    val pyDir = File(packagesRootDir(appCtx), "python")
                    if (pyZip != null && pyZip.isFile && pyZip.length() > 1024L &&
                        (!File(pyDir, "usr/lib").isDirectory || File(pyDir, "usr/lib").listFiles().isNullOrEmpty())
                    ) {
                        deleteRecursivelyQuiet(pyDir)
                        pyDir.mkdirs()
                        unzipPreservingSymlinks(pyZip, pyDir)
                    }
                }
                isYtDlpReady = true
                lastInitError = null
                refreshYtDlpVersion(appCtx)
            } catch (e: Exception) {
                lastInitError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "yt-dlp init unavailable in this runtime: $lastInitError")
                isYtDlpReady = false
            }
        }

        // Always initialize & verify FFmpeg independently (including libc++_shared.so for Issue #369)
        if (!isFfmpegReady || !hasExtractedFfmpegLibs(appCtx) || !hasCppSharedLib(appCtx)) {
            try {
                FFmpeg.getInstance().init(appCtx)
            } catch (e: Exception) {
                lastFfmpegError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "FFmpeg module init warning: $lastFfmpegError")
            }
            ensureCppSharedLib(appCtx)
            if (!hasExtractedFfmpegLibs(appCtx) || !hasCppSharedLib(appCtx)) {
                repairFfmpegIfNeeded(appCtx)
            }
            val binFile = findBundledFfmpegBinary(appCtx)
            val binOk = binFile != null
            val libsOk = hasExtractedFfmpegLibs(appCtx)
            val cppOk = hasCppSharedLib(appCtx)
            cachedFfmpegBinName = binFile?.name.orEmpty()
            cachedFfmpegLibsOk = libsOk
            cachedCppOk = cppOk
            isFfmpegReady = binOk && libsOk && cppOk
            if (isFfmpegReady) {
                verifyFfmpegExecutable(appCtx)
            } else if (lastFfmpegError.isNullOrBlank()) {
                lastFfmpegError = when {
                    !binOk -> "Bundled libffmpeg.so unavailable on this ABI"
                    !libsOk -> "Bundled FFmpeg shared libraries missing"
                    else -> "libc++_shared.so missing for FFmpeg linker"
                }
            }
        }
        return isYtDlpReady
    }

    /** Pure unit-testable builder for Seal yt-dlp options (MP3/MP4 + Auto Best + PO Token + Cookies + FFmpeg + proxy). */
    fun buildCommandSpec(
        url: String,
        wantVideo: Boolean,
        quality: Int,
        outputTemplate: String,
        tokenBundle: PoTokenManager.TokenBundle?,
        proxyUrl: String? = null,
        ffmpegAvailable: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        relaxedFormat: Boolean = false,
        overrideExtractorArgs: String? = null,
        omitExtractorArgs: Boolean = false,
        omitFormatSelector: Boolean = false,
        cookiesFile: File? = null,
        ffmpegLocationDir: File? = null,
        rawExtractOnly: Boolean = false,
        enableRemoteEjs: Boolean = false,
        titleOutputFile: File? = null,
        forceIpv4: Boolean = false,
        clearCache: Boolean = false,
        jsRuntimeArg: String? = null
    ): BuiltCommandSpec {
        val opts = ArrayList<Pair<String, String?>>()
        opts.add("--no-playlist" to null)
        opts.add("--no-warnings" to null)
        opts.add("--newline" to null)
        opts.add("--no-mtime" to null)
        opts.add("--socket-timeout" to "20")
        opts.add("--retries" to "3")
        opts.add("--extractor-retries" to "2")
        opts.add("--fragment-retries" to "3")
        opts.add("--file-access-retries" to "2")
        opts.add("--retry-sleep" to "1")
        opts.add("--geo-bypass" to null)
        opts.add("--no-check-formats" to null)
        if (clearCache) {
            opts.add("--rm-cache-dir" to null)
        }
        if (!relaxedFormat) {
            // 10M chunks minimize HTTP round trips on HD videos while bypassing YouTube single-stream throttling
            opts.add("--http-chunk-size" to if (wantVideo) "10M" else "2M")
        }
        if (forceIpv4) {
            opts.add("--force-ipv4" to null)
        }
        opts.add("--concurrent-fragments" to if (relaxedFormat) "3" else "4")

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        if (isYouTube && enableRemoteEjs) {
            opts.add("--remote-components" to "ejs:github")
            if (!jsRuntimeArg.isNullOrBlank()) {
                opts.add("--js-runtimes" to jsRuntimeArg.trim())
            }
        }

        val extractorArgs = if (isYouTube && !omitExtractorArgs) {
            val resolvedArgs = overrideExtractorArgs ?: PoTokenManager.buildYtDlpExtractorArgs(tokenBundle, nowMs)
            opts.add("--extractor-args" to resolvedArgs)
            resolvedArgs
        } else {
            null
        }

        if (isYouTube && cookiesFile != null && cookiesFile.isFile && cookiesFile.length() > 0L) {
            opts.add("--cookies" to cookiesFile.absolutePath)
        }

        val allowYtDlpFfmpeg = ffmpegAvailable && !rawExtractOnly
        if (allowYtDlpFfmpeg) {
            opts.add("--fixup" to "detect_or_warn")
        }
        if (allowYtDlpFfmpeg && ffmpegLocationDir != null && ffmpegLocationDir.exists()) {
            opts.add("--ffmpeg-location" to ffmpegLocationDir.absolutePath)
        }

        if (!proxyUrl.isNullOrBlank() && (proxyUrl.startsWith("http://") || proxyUrl.startsWith("https://") || proxyUrl.startsWith("socks"))) {
            opts.add("--proxy" to proxyUrl.trim())
        }

        if (titleOutputFile != null) {
            opts.add("--no-simulate" to null)
            opts.add("--print-to-file" to "before_dl:title")
            opts.add(titleOutputFile.absolutePath to null)
        }

        val formatSelector: String
        if (!wantVideo) {
            val bitrateK = when {
                quality in 64..320 -> quality
                else -> 320
            }
            formatSelector = if (relaxedFormat) "bestaudio/best" else "bestaudio[ext=m4a]/bestaudio/best"
            if (!omitFormatSelector) {
                opts.add("-f" to formatSelector)
            }
            if (allowYtDlpFfmpeg) {
                opts.add("-x" to null)
                opts.add("--audio-format" to "mp3")
                opts.add("--audio-quality" to "${bitrateK}K")
                if (!relaxedFormat) {
                    opts.add("--embed-metadata" to null)
                }
            }
        } else {
            val safeHeight = ConversionFormats.validateHeight(quality)
            formatSelector = when {
                relaxedFormat -> {
                    if (allowYtDlpFfmpeg) {
                        "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b[ext=mp4]/b/best"
                    } else {
                        "b[ext=mp4]/b/best"
                    }
                }
                safeHeight <= 0 -> {
                    if (allowYtDlpFfmpeg) {
                        // Prefer direct HTTPS H.264 MP4 + AAC M4A (avoids slow Safari HLS m3u8 fragmentation & slow CPU re-encoding)
                        "bv*[ext=mp4][vcodec^=avc1][protocol!=m3u8_native]+ba[ext=m4a][protocol!=m3u8_native]/bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b[ext=mp4]/b/best"
                    } else {
                        "b[ext=mp4]/b/best"
                    }
                }
                safeHeight > 1080 && allowYtDlpFfmpeg -> {
                    // 1440p/2160p on YouTube are VP9/AV1 (not H.264/avc1); prefer direct HTTPS MP4+M4A then best VP9/AV1+audio
                    "bv*[height<=$safeHeight][ext=mp4][protocol!=m3u8_native]+ba[ext=m4a][protocol!=m3u8_native]/bv*[height<=$safeHeight][protocol!=m3u8_native]+ba[ext=m4a]/bv*[height<=$safeHeight]+ba/b[height<=$safeHeight]/bv*+ba/b/best"
                }
                allowYtDlpFfmpeg -> {
                    "bv*[height<=$safeHeight][ext=mp4][vcodec^=avc1][protocol!=m3u8_native]+ba[ext=m4a][protocol!=m3u8_native]/bv*[height<=$safeHeight][ext=mp4]+ba[ext=m4a]/bv*[height<=$safeHeight]+ba/b[height<=$safeHeight][ext=mp4]/b[height<=$safeHeight]/bv*+ba/b/best"
                }
                else -> {
                    "b[height<=$safeHeight][ext=mp4]/b[height<=$safeHeight]/b/best"
                }
            }
            if (!omitFormatSelector) {
                opts.add("-f" to formatSelector)
                if (!relaxedFormat) {
                    when {
                        safeHeight > 1080 -> opts.add("--format-sort" to "res:$safeHeight,proto:https,acodec:mp4a,ext:mp4:m4a")
                        safeHeight > 0 -> opts.add("--format-sort" to "res:$safeHeight,proto:https,vcodec:h264,acodec:mp4a,ext:mp4:m4a")
                        else -> opts.add("--format-sort" to "proto:https,vcodec:h264,acodec:mp4a,ext:mp4:m4a")
                    }
                }
            }
            if (allowYtDlpFfmpeg) {
                opts.add("--merge-output-format" to "mp4")
                if (!relaxedFormat) {
                    opts.add("--postprocessor-args" to "Merger+ffmpeg_o:-movflags +faststart")
                    opts.add("--embed-metadata" to null)
                }
            }
        }
        opts.add("-o" to outputTemplate)
        return BuiltCommandSpec(opts, extractorArgs, if (omitFormatSelector) "auto" else formatSelector)
    }

    /**
     * Returns true for any extraction, HTTP, client, PO Token, bot-check, SABR, JS runtime,
     * format, or FFmpeg post-processing error where the next cascade plan can still succeed.
     * Only stops immediately on user cancellation, disk-full, or malformed URL.
     */
    internal fun isRetryableFormatOrClientError(err: Throwable): Boolean {
        if (err is InterruptedException) return false
        val msg = (err.message ?: "").lowercase(Locale.ROOT)
        if (msg.contains("cancel") ||
            msg.contains("no space") ||
            msg.contains("enospc") ||
            msg.contains("is not a valid url") ||
            msg.contains("unsupported url")
        ) {
            return false
        }
        return true
    }

    /** Returns true when yt-dlp failed due to an outdated YouTube extractor/JS challenge/SABR parser that a live update can fix. */
    internal fun needsYtDlpBinaryUpdate(errMessage: String?): Boolean {
        val msg = errMessage.orEmpty().lowercase(Locale.ROOT)
        return msg.contains("page needs to be reloaded") ||
            msg.contains("precondition check failed") ||
            msg.contains("unable to extract") ||
            msg.contains("signature extraction failed") ||
            msg.contains("nsig extraction failed") ||
            msg.contains("n challenge") ||
            msg.contains("js challenge") ||
            msg.contains("challenge solving failed") ||
            msg.contains("only images are available") ||
            msg.contains("sabr") ||
            msg.contains("failed to extract any player response")
    }

    private val YTDLP_FORMAT_FRAGMENT_REGEX = Regex("\\.f\\d+\\.", RegexOption.IGNORE_CASE)

    /** Returns true when a filename looks like an unmerged yt-dlp format fragment (e.g. `tb_media.f137.mp4`). */
    internal fun isUnmergedYtDlpFragment(file: File): Boolean {
        return YTDLP_FORMAT_FRAGMENT_REGEX.containsMatchIn(file.name)
    }

    /**
     * Detects when yt-dlp downloaded separate video + audio fragments (e.g. `tb_media.f137.mp4` and
     * `tb_media.f140.m4a`) without producing a merged final container, returning `(videoFile, audioFile)`
     * so bundled FFmpeg can mux them losslessly instead of silently returning a silent video-only file.
     */
    internal fun findUnmergedVideoAudioPair(files: List<File>, probeTracks: Boolean = false): Pair<File, File>? {
        if (files.size < 2) return null
        // If yt-dlp already created a non-fragment merged video file (e.g., tb_media.mp4), no fragment recovery needed
        val alreadyMerged = files.any { !isUnmergedYtDlpFragment(it) && it.extension.lowercase(Locale.ROOT) in setOf("mp4", "mkv", "webm") }
        if (alreadyMerged) return null

        val audioExts = setOf("m4a", "opus", "ogg", "aac", "mp3", "wav", "flac")
        val videoExts = setOf("mp4", "webm", "mkv", "mov")

        var bestVideo: File? = null
        var bestAudio: File? = null

        if (probeTracks) {
            for (f in files) {
                val (hasV, hasA) = VideoIntegrityVerifier.inspectTracks(f)
                if (hasV && !hasA && (bestVideo == null || f.length() > bestVideo.length())) {
                    bestVideo = f
                } else if (hasA && !hasV && (bestAudio == null || f.length() > bestAudio.length())) {
                    bestAudio = f
                }
            }
            if (bestVideo != null && bestAudio != null) return bestVideo to bestAudio
        }

        // Fast deterministic heuristic by extension + size (largest video container + audio extension or smaller fragment)
        val sortedBySize = files.sortedByDescending { it.length() }
        val vidCandidate = sortedBySize.firstOrNull { it.extension.lowercase(Locale.ROOT) in videoExts } ?: sortedBySize.first()
        val audCandidate = sortedBySize.firstOrNull { it != vidCandidate && it.extension.lowercase(Locale.ROOT) in audioExts }
            ?: sortedBySize.lastOrNull { it != vidCandidate }
        return if (audCandidate != null && audCandidate != vidCandidate) {
            vidCandidate to audCandidate
        } else {
            null
        }
    }

    /**
     * Executes a fast, verified Seal-grade yt-dlp + FFmpeg download into [workDir]:
     * - For Audio (MP3/M4A/WAV/FLAC): extracts clean raw audio (`rawExtractOnly = true`, 2–72%) so yt-dlp never fails inside
     *   Python FFmpeg post-processing; ConversionService then runs dedicated bundled FFmpeg encoding (+ optional EQ, 74–94%).
     * - For Video (MP4): prioritizes fast direct-HTTPS DASH clients (`android_vr,tv`, `android_vr,ios`) with H.264+AAC
     *   format sort & instant `+faststart` FFmpeg muxing — demoting slow `web_safari` HLS to a last-resort fallback.
     * - Recovers unmerged video+audio fragments via bundled FFmpeg and verifies video+audio integrity before returning.
     */
    fun downloadWithYtDlp(
        context: Context,
        url: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        workDir: File,
        tokenBundle: PoTokenManager.TokenBundle?,
        onProcessId: (String) -> Unit,
        onProgress: (percent: Int, message: String) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): SealDownloadResult {
        if (!ensureInitialized(context)) {
            throw IllegalStateException("yt-dlp engine unavailable (${lastInitError ?: "unsupported runtime"})")
        }

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        var cookiesFile = if (isYouTube) PoTokenManager.exportYouTubeCookiesFile(workDir, context.filesDir) else null
        ensureCppSharedLib(context)
        val hasFfmpeg = isFfmpegReady && hasExtractedFfmpegLibs(context) && hasCppSharedLib(context)
        // Decouple audio extraction from yt-dlp post-processing so Stage 2 FFmpeg encodes MP3/M4A/WAV/FLAC + EQ reliably
        val rawAudioStage = !wantVideo

        data class AttemptPlan(
            val id: String,
            val label: String,
            val relaxedFormat: Boolean,
            val overrideExtractorArgs: String?,
            val omitExtractorArgs: Boolean,
            val omitFormatSelector: Boolean,
            val useCookies: Boolean,
            val useFfmpeg: Boolean,
            val enableRemoteEjs: Boolean = false,
            val forceIpv4: Boolean = false
        )

        val ytVideoId = if (isYouTube) MediaLink.extractVideoId(url) else null
        // Never block 8.5s upfront minting a Web BotGuard PO Token when cookieless android_vr/tv works immediately.
        // Reuse any cached or manual token right away; only mint on-demand mid-cascade if YouTube requests it.
        var activeTokenBundle = tokenBundle
        val hasFreshPoToken = activeTokenBundle?.isFresh() == true
        val hasManualPoToken = hasFreshPoToken && activeTokenBundle.isManual
        val hasAuthCookies = isYouTube && cookiesFile != null && PoTokenManager.hasAuthenticatedYouTubeCookies()
        val potTag = if (hasFreshPoToken) " + PO Token" else ""
        val ytdlpBucket = when {
            !isYouTube -> ConversionPriorityMemory.BUCKET_YTDLP_OTHER
            wantVideo -> ConversionPriorityMemory.BUCKET_YTDLP_YT_VIDEO
            else -> ConversionPriorityMemory.BUCKET_YTDLP_YT_AUDIO
        }
        // CRITICAL: Never send --cookies with cookieless android_vr/android_sdkless/ios clients;
        // yt-dlp skips android_vr whenever --cookies is present. Prioritize fast direct-HTTPS DASH
        // clients (`android_vr,tv` and `android_vr,ios`) FIRST and demote slow `web_safari` HLS to last resort!
        val defaultPlans = if (isYouTube) {
            when {
                hasManualPoToken -> listOf(
                    AttemptPlan("pot_direct_fast", "yt-dlp Fast$potTag", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = false, omitFormatSelector = false, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Fast Direct", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_native_ejs", "yt-dlp Native EJS", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_safari,mweb,web_embedded", omitExtractorArgs = false, omitFormatSelector = true, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false)
                )
                hasAuthCookies -> listOf(
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Fast Direct", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_auth_native", "yt-dlp Authenticated Fast", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = true, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_auth_compat", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_safari,mweb,web", omitExtractorArgs = false, omitFormatSelector = false, useCookies = true, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false)
                )
                hasFreshPoToken -> listOf(
                    AttemptPlan("pot_direct_fast", "yt-dlp Fast$potTag", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Fast Direct", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_native_ejs", "yt-dlp Native EJS", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_safari,mweb,web_embedded", omitExtractorArgs = false, omitFormatSelector = true, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false)
                )
                else -> listOf(
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Fast Direct", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless;player_skip=webpage,configs", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_native_default", "yt-dlp Native Fast", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = false),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_safari,mweb,web_embedded", omitExtractorArgs = false, omitFormatSelector = true, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = false)
                )
            }
        } else {
            listOf(
                AttemptPlan("generic_default", "yt-dlp Fast Engine", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, forceIpv4 = false),
                AttemptPlan("generic_auto", "yt-dlp Auto-Quality", relaxedFormat = true, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = true, useCookies = false, useFfmpeg = false, forceIpv4 = false)
            )
        }
        val plans = if (hasManualPoToken) {
            defaultPlans
        } else {
            ConversionPriorityMemory.prioritize(context, ytdlpBucket, defaultPlans) { it.id }
        }

        val maxStagePct = if (rawAudioStage) 72 else 92
        val spanFactor = if (rawAudioStage) 0.62f else 0.82f

        var lastError: Exception? = null
        var mintedMidCascade = false
        var updateRetried = false
        var saw403OrSigError = false

        fun listProducedMedia(outDir: File): List<File> {
            return outDir.listFiles()
                ?.filter {
                    it.isFile &&
                        it.name != "tb_title.txt" &&
                        !it.name.endsWith(".part") &&
                        !it.name.endsWith(".ytdl") &&
                        !it.name.endsWith(".txt") &&
                        !it.name.endsWith(".temp") &&
                        it.length() >= 16_384L
                }
                .orEmpty()
        }

        fun resolveTitle(titleFile: File, produced: File): String {
            val parsedTitle = try {
                if (titleFile.isFile) {
                    titleFile.readLines(Charsets.UTF_8)
                        .firstOrNull { it.isNotBlank() && it.trim() != "NA" }
                        ?.trim()
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
            return parsedTitle?.takeIf { it.isNotBlank() }
                ?: ytVideoId?.let { SmartAdFreeMirrorResolver.fetchOEmbedMeta(it)?.title }
                ?: produced.nameWithoutExtension.takeIf { it.isNotBlank() && it != "tb_media" && !it.startsWith("tb_media.") }
                ?: "TigerBeats Track"
        }

        fun recoverUnmergedPairIfPresent(outDir: File, titleFile: File): File? {
            if (!wantVideo) return null
            val mediaFiles = listProducedMedia(outDir)
            val pair = findUnmergedVideoAudioPair(mediaFiles, probeTracks = true) ?: return null
            val (vidFrag, audFrag) = pair
            val muxedOut = File(outDir, "tb_media_muxed.mp4")
            onProgress(maxStagePct.coerceAtLeast(86), "FFmpeg muxing HD MP4 (stream copy)…")
            val parsedTitle = resolveTitle(titleFile, vidFrag)
            val muxedOk = muxVideoAndAudioWithFfmpeg(
                context = context,
                videoFile = vidFrag,
                audioFile = audFrag,
                outputFile = muxedOut,
                title = parsedTitle,
                isCancelled = isCancelled
            )
            if (muxedOk && muxedOut.isFile && muxedOut.length() >= 16_384L) {
                vidFrag.delete()
                audFrag.delete()
                return muxedOut
            }
            muxedOut.delete()
            return null
        }

        fun buildVerifiedResult(outDir: File, titleFile: File, produced: File, plan: AttemptPlan): SealDownloadResult {
            val resolvedFile = if (wantVideo) {
                // Never silently return an unmerged video-only fragment; mux fragment pairs with bundled FFmpeg first
                val recovered = recoverUnmergedPairIfPresent(outDir, titleFile) ?: produced
                val report = VideoIntegrityVerifier.verifyVideoFile(recovered, requireAudio = isYouTube)
                if (!report.valid) {
                    throw IllegalStateException(
                        "YouTube video verification failed: ${report.errorReason ?: "invalid video stream"}"
                    )
                }
                val badge = report.formatBadge()
                if (badge.isNotBlank()) {
                    onProgress(maxStagePct, "Verified $badge")
                }
                recovered
            } else {
                produced
            }
            val ext = resolvedFile.extension.lowercase(Locale.ROOT).ifBlank { if (wantVideo) "mp4" else "m4a" }
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "webm" -> if (wantVideo) "video/webm" else "audio/webm"
                "opus", "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                "mp4", "mkv" -> "video/mp4"
                else -> if (wantVideo) "video/mp4" else "audio/mp4"
            }
            val title = resolveTitle(titleFile, resolvedFile)
            ConversionPriorityMemory.recordSuccess(context, ytdlpBucket, plan.id)
            return SealDownloadResult(resolvedFile, title, mime, ext)
        }

        fun runSingleAttempt(attemptKey: String, plan: AttemptPlan): SealDownloadResult {
            if (isCancelled()) throw InterruptedException("Cancelled")
            val outDir = File(workDir, "seal_out_$attemptKey").apply {
                listFiles()?.forEach { it.delete() }
                mkdirs()
            }
            val titleFile = File(outDir, "tb_title.txt")
            // Pure-ASCII output file avoids Android filesystem errors on Unicode/emoji/long YouTube titles
            val template = "${outDir.absolutePath}/tb_media.%(ext)s"
            val bundledJsRuntimeArg = findBundledJsRuntime(context)?.let { (name, bin) -> "$name:${bin.absolutePath}" }
            val spec = buildCommandSpec(
                url = url,
                wantVideo = wantVideo,
                quality = quality,
                outputTemplate = template,
                tokenBundle = activeTokenBundle,
                proxyUrl = proxyUrl,
                ffmpegAvailable = plan.useFfmpeg,
                relaxedFormat = plan.relaxedFormat,
                overrideExtractorArgs = plan.overrideExtractorArgs,
                omitExtractorArgs = plan.omitExtractorArgs,
                omitFormatSelector = plan.omitFormatSelector,
                cookiesFile = if (plan.useCookies) cookiesFile else null,
                // Note: YoutubeDL.executeImpl automatically injects --ffmpeg-location <nativeLibraryDir>/libffmpeg.so
                ffmpegLocationDir = null,
                rawExtractOnly = rawAudioStage,
                enableRemoteEjs = plan.enableRemoteEjs,
                titleOutputFile = if (plan.relaxedFormat) null else titleFile,
                forceIpv4 = plan.forceIpv4,
                clearCache = saw403OrSigError,
                jsRuntimeArg = bundledJsRuntimeArg
            )

            val request = YoutubeDLRequest(url)
            for ((flag, value) in spec.options) {
                if (value == null) request.addOption(flag) else request.addOption(flag, value)
            }

            val processId = "tb-seal-${UUID.randomUUID()}"
            val capturedErrLine = AtomicReference<String?>(null)
            val recentLines = ArrayDeque<String>(12)
            onProcessId(processId)
            onProgress(10, "${plan.label} starting…")

            try {
                // redirectErrorStream = true so stderr ERROR: lines & live progress are both captured reliably
                YoutubeDL.getInstance().execute(request, processId, true) { progress, etaSec, line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        synchronized(recentLines) {
                            if (recentLines.size >= 10) recentLines.removeFirst()
                            recentLines.addLast(trimmed.take(220))
                        }
                        if (trimmed.contains("ERROR:", ignoreCase = true) ||
                            trimmed.contains("Postprocessing", ignoreCase = true) ||
                            trimmed.contains("CANNOT LINK", ignoreCase = true) ||
                            trimmed.contains("Traceback", ignoreCase = true) ||
                            trimmed.contains("Exception", ignoreCase = true) ||
                            trimmed.contains("Sign in to confirm", ignoreCase = true)
                        ) {
                            capturedErrLine.set(trimmed.take(240))
                        }
                    }
                    val pct = when {
                        progress >= 0f -> (10 + (progress * spanFactor).toInt()).coerceIn(10, maxStagePct)
                        line.contains("[Merger]", ignoreCase = true) -> maxStagePct
                        else -> 14
                    }
                    val statusMsg = when {
                        line.contains("[Merger]", ignoreCase = true) -> "FFmpeg muxing faststart MP4…"
                        line.contains("[Metadata]", ignoreCase = true) -> "Writing metadata…"
                        progress > 0f && etaSec > 0L -> "${plan.label} · ${progress.toInt()}% (ETA ${etaSec}s)"
                        progress > 0f -> "${plan.label} · ${progress.toInt()}%"
                        else -> "${plan.label} resolving stream…"
                    }
                    onProgress(pct, statusMsg)
                }

                val mediaFiles = listProducedMedia(outDir)
                val recoveredMuxed = recoverUnmergedPairIfPresent(outDir, titleFile)
                val produced = recoveredMuxed
                    ?: mediaFiles.filter { !wantVideo || !isUnmergedYtDlpFragment(it) }.maxByOrNull { it.length() }
                    ?: mediaFiles.maxByOrNull { it.length() }
                    ?: throw IllegalStateException(
                        capturedErrLine.get()
                            ?: synchronized(recentLines) { recentLines.lastOrNull() }
                            ?: "yt-dlp finished without producing a valid media file."
                    )

                return buildVerifiedResult(outDir, titleFile, produced, plan)
            } catch (e: Exception) {
                if (isCancelled()) throw e
                // If yt-dlp already downloaded both video + audio fragments and only its Python FFmpeg postprocessor failed,
                // recover instantly using our bundled native FFmpeg muxer without re-downloading!
                if (wantVideo) {
                    val recovered = try {
                        recoverUnmergedPairIfPresent(outDir, titleFile)
                    } catch (_: Exception) {
                        null
                    }
                    if (recovered != null) {
                        try {
                            return buildVerifiedResult(outDir, titleFile, recovered, plan)
                        } catch (_: Exception) {
                            recovered.delete()
                        }
                    }
                }
                ConversionPriorityMemory.recordFailure(context, ytdlpBucket, plan.id)
                val tailLine = capturedErrLine.get() ?: synchronized(recentLines) {
                    recentLines.lastOrNull { !it.startsWith("[download]") } ?: recentLines.lastOrNull()
                }
                val baseMsg = e.message?.trim().orEmpty()
                val errDetail = when {
                    tailLine.isNullOrBlank() -> e
                    baseMsg.isBlank() -> IllegalStateException(tailLine, e)
                    baseMsg.contains(tailLine, ignoreCase = true) -> e
                    else -> IllegalStateException("$baseMsg | $tailLine", e)
                }
                outDir.listFiles()?.forEach { it.delete() }
                throw errDetail
            }
        }

        for ((attemptIdx, plan) in plans.withIndex()) {
            try {
                return runSingleAttempt(attemptIdx.toString(), plan)
            } catch (errDetail: Exception) {
                if (isCancelled()) throw errDetail
                lastError = errDetail
                Log.w(TAG, "Attempt ${attemptIdx + 1}/${plans.size} (${plan.label}) failed: ${errDetail.message}")
                val errLower = errDetail.message.orEmpty().lowercase(Locale.ROOT)
                if (errLower.contains("403") || errLower.contains("forbidden") || errLower.contains("signature") || errLower.contains("nsig")) {
                    saw403OrSigError = true
                }
                val needsFreshPoToken = errLower.contains("not a bot") ||
                    errLower.contains("sign in") ||
                    errLower.contains("403") ||
                    errLower.contains("forbidden") ||
                    errLower.contains("format is not available") ||
                    errLower.contains("po token") ||
                    errLower.contains("login_required")
                if (isYouTube && needsFreshPoToken && !mintedMidCascade && activeTokenBundle?.isFresh() != true) {
                    mintedMidCascade = true
                    onProgress(11, "Minting per-video BotGuard PO Token…")
                    activeTokenBundle = PoTokenManager.mintForVideoBlocking(
                        context = context,
                        client = YouTubeGatewayClient.defaultClient,
                        videoId = ytVideoId,
                        timeoutMs = 8_500L
                    )
                    cookiesFile = PoTokenManager.exportYouTubeCookiesFile(workDir, context.filesDir)
                    // Immediately execute a PO Token attempt bound to this videoId!
                    if (activeTokenBundle.isFresh()) {
                        val freshPotPlan = AttemptPlan(
                            id = "pot_mid_cascade",
                            label = "yt-dlp Fast + PO Token",
                            relaxedFormat = false,
                            overrideExtractorArgs = null,
                            omitExtractorArgs = false,
                            omitFormatSelector = false,
                            useCookies = hasAuthCookies,
                            useFfmpeg = hasFfmpeg,
                            enableRemoteEjs = true,
                            forceIpv4 = false
                        )
                        try {
                            return runSingleAttempt("pot_fresh", freshPotPlan)
                        } catch (potErr: Exception) {
                            if (isCancelled()) throw potErr
                            lastError = potErr
                            Log.w(TAG, "Mid-cascade PO Token attempt failed: ${potErr.message}")
                        }
                    }
                }
                if (isYouTube && !updateRetried && needsYtDlpBinaryUpdate(errDetail.message)) {
                    updateRetried = true
                    onProgress(11, "Updating yt-dlp to latest YouTube release…")
                    val upd = updateYtDlp(context, preferNightly = false, escalateToNightlyIfUpToDate = true)
                    if (upd.updated) {
                        try {
                            return runSingleAttempt("post_live_update", plan)
                        } catch (updErr: Exception) {
                            if (isCancelled()) throw updErr
                            lastError = updErr
                            Log.w(TAG, "Post-live-update retry failed: ${updErr.message}")
                        }
                    }
                }
                if (!isRetryableFormatOrClientError(errDetail)) {
                    throw errDetail
                }
                if (attemptIdx < plans.lastIndex) {
                    onProgress(12, "Switching to ${plans[attemptIdx + 1].label}…")
                }
            }
        }

        // Only update yt-dlp live if all fast cascade plans failed cleanly, escalating to nightly if stable is unchanged.
        val terminalError = lastError
        if (isYouTube && terminalError != null && !updateRetried && isRetryableFormatOrClientError(terminalError)) {
            updateRetried = true
            onProgress(11, "Updating yt-dlp for final recovery attempt…")
            val upd = updateYtDlp(context, preferNightly = false, escalateToNightlyIfUpToDate = true)
            if (upd.updated) {
                return runSingleAttempt("post_update", plans.first())
            }
        }
        throw lastError ?: IllegalStateException("yt-dlp finished without producing a valid media file.")
    }

    fun cancelProcess(processId: String?) {
        if (!processId.isNullOrBlank() && isYtDlpReady) {
            try {
                YoutubeDL.getInstance().destroyProcessById(processId)
            } catch (_: Exception) {}
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                activeFfmpegProcess?.destroyForcibly()
            } else {
                activeFfmpegProcess?.destroy()
            }
        } catch (_: Exception) {}
        activeFfmpegProcess = null
    }

    /**
     * Resolves a playable direct audio URL via ARMAC-O Fast Engine (yt-dlp + WebView cookies +
     * BotGuard PO Token + exact matched HTTP User-Agent) when fast InnerTube clients are blocked.
     */
    fun resolveAudioStreamFallback(
        context: Context,
        videoIdOrUrl: String,
        proxyUrl: String? = null
    ): ResolvedStream? {
        if (!ensureInitialized(context)) return null
        val url = MediaLink.canonicalOrDirectMedia(videoIdOrUrl) ?: return null
        val cleanVid = MediaLink.extractVideoId(url)
        val isYt = cleanVid != null
        var tokenBundle = PoTokenManager.getCached(context)
        if (isYt && !tokenBundle.isFresh()) {
            try {
                tokenBundle = PoTokenManager.mintForVideoBlocking(
                    context = context,
                    client = YouTubeGatewayClient.defaultClient,
                    videoId = cleanVid,
                    timeoutMs = 6_500L
                )
            } catch (_: Throwable) {}
        }
        val cookieWorkDir = File(context.cacheDir, "tb_stream_cookies").apply { mkdirs() }
        val cookiesFile = if (isYt) PoTokenManager.exportYouTubeCookiesFile(cookieWorkDir, context.filesDir) else null

        val defaultCascade = if (isYt) {
            listOf(
                "android_vr" to "youtube:player_client=android_vr,tv;player_skip=webpage,configs",
                "pot_token" to PoTokenManager.buildYtDlpExtractorArgs(tokenBundle),
                "tv_safari" to "youtube:player_client=tv_simply,web_safari",
                "default" to null
            )
        } else {
            listOf("default" to null)
        }
        val extractorCascade = ConversionPriorityMemory.prioritize(
            context,
            ConversionPriorityMemory.BUCKET_YTDLP_STREAM_FALLBACK,
            defaultCascade
        ) { it.first }

        val probeClient = YouTubeGatewayClient.buildClient(proxyUrl)
        val jsRuntimeArg = findBundledJsRuntime(context)?.let { (name, bin) -> "$name:${bin.absolutePath}" }
        var unverifiedFallback: ResolvedStream? = null

        for ((planId, extractorArgs) in extractorCascade) {
            try {
                val isCookielessPlan = planId == "android_vr"
                val useRemoteEjs = isYt && (planId == "tv_safari" || planId == "default")
                val req = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--no-check-formats")
                    addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                    addOption("--print", "%(title)s")
                    addOption("--print", "%(http_headers.User-Agent)s")
                    addOption("--print", "%(url)s")
                    if (useRemoteEjs) {
                        addOption("--remote-components", "ejs:github")
                        if (!jsRuntimeArg.isNullOrBlank()) {
                            addOption("--js-runtimes", jsRuntimeArg)
                        }
                    }
                    if (!extractorArgs.isNullOrBlank()) {
                        addOption("--extractor-args", extractorArgs)
                    }
                    // Never send --cookies with cookieless android_vr; yt-dlp skips android_vr when cookies are present
                    if (!isCookielessPlan && cookiesFile != null && cookiesFile.isFile && cookiesFile.length() > 0L) {
                        addOption("--cookies", cookiesFile.absolutePath)
                    }
                    if (!proxyUrl.isNullOrBlank()) {
                        addOption("--proxy", proxyUrl.trim())
                    }
                }
                val resp = YoutubeDL.getInstance().execute(req)
                val lines = resp.out.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val rawStreamUrl = lines.firstOrNull { it.startsWith("https://") }
                if (rawStreamUrl == null) {
                    ConversionPriorityMemory.recordFailure(context, ConversionPriorityMemory.BUCKET_YTDLP_STREAM_FALLBACK, planId)
                    continue
                }
                val title = lines.firstOrNull {
                    !it.startsWith("https://") && !it.startsWith("Mozilla/") && !it.startsWith("com.google.")
                } ?: "YouTube Audio"
                val printedUa = lines.firstOrNull {
                    !it.startsWith("https://") && (it.startsWith("Mozilla/") || it.startsWith("com.google.") || it.contains("AppleWebKit"))
                }?.takeIf { it != "NA" && it.length >= 12 } ?: YouTubeGatewayClient.UA_CHROME_MOBILE
                val finalUrl = if (printedUa.contains("Mozilla/5.0", ignoreCase = true) && tokenBundle.isFresh()) {
                    YouTubeGatewayClient.appendPoTokenToGoogleVideoUrl(rawStreamUrl, tokenBundle.poToken)
                } else {
                    rawStreamUrl
                }
                val mime = when {
                    finalUrl.contains(".m3u8", ignoreCase = true) -> "application/vnd.apple.mpegurl"
                    finalUrl.contains("mime=audio%2Fwebm", ignoreCase = true) -> "audio/webm"
                    else -> "audio/mp4"
                }
                val candidate = ResolvedStream(
                    streamUrl = finalUrl,
                    title = title,
                    author = "YouTube",
                    mimeType = mime,
                    gatewayName = "ARMAC-O Fast Engine" + if (tokenBundle.isFresh()) " + PO Token" else "",
                    userAgent = printedUa
                )
                if (unverifiedFallback == null) unverifiedFallback = candidate
                if (YouTubeGatewayClient.probeStreamReachable(candidate, probeClient)) {
                    ConversionPriorityMemory.recordSuccess(context, ConversionPriorityMemory.BUCKET_YTDLP_STREAM_FALLBACK, planId)
                    return candidate
                }
                ConversionPriorityMemory.recordFailure(context, ConversionPriorityMemory.BUCKET_YTDLP_STREAM_FALLBACK, planId)
            } catch (e: Exception) {
                ConversionPriorityMemory.recordFailure(context, ConversionPriorityMemory.BUCKET_YTDLP_STREAM_FALLBACK, planId)
                Log.w(TAG, "ARMAC-O stream fallback attempt ($planId) failed: ${e.message}")
            }
        }
        return unverifiedFallback
    }

    /** Verifies a file begins with ELF magic bytes (`0x7F 'E' 'L' 'F'`) or a shell shebang (`#!`), rejecting zip archives. */
    internal fun isRunnableBinaryFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        return try {
            val header = ByteArray(4)
            file.inputStream().use { input ->
                if (input.read(header) < 4) return false
            }
            val isElf = header[0] == 0x7F.toByte() &&
                header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte()
            val isShebang = header[0] == '#'.code.toByte() && header[1] == '!'.code.toByte()
            isElf || isShebang
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Locates the directory containing executable `ffmpeg` / `ffprobe` wrappers when present.
     * Note: youtubedl-android 0.18.1 ships `libffmpeg.so` directly in `nativeLibraryDir` and
     * `YoutubeDL.executeImpl()` passes `--ffmpeg-location <nativeLibraryDir>/libffmpeg.so` automatically.
     */
    fun findFfmpegLocationDir(context: Context): File? {
        val appCtx = context.applicationContext
        val dirs = listOf(
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin"),
            File(appCtx.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin")
        )
        return dirs.firstOrNull { dir ->
            val bin = File(dir, "ffmpeg")
            dir.isDirectory && bin.isFile && isRunnableBinaryFile(bin) && bin.canExecute()
        }
    }

    /**
     * Locates the bundled FFmpeg executable packaged by youtubedl-android:ffmpeg (`libffmpeg.so` in
     * `nativeLibraryDir` for Android 10+ W^X compatibility, or unpacked `usr/bin/ffmpeg`), verifying
     * ELF magic bytes so zipped `.so` bundles are never executed directly.
     */
    fun findBundledFfmpegBinary(context: Context): File? {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val candidates = listOfNotNull(
            nativeDir?.let { File(it, "libffmpeg.so") },
            nativeDir?.let { File(it, "libffmpeg_exec.so") },
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(appCtx.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg")
        )
        for (file in candidates) {
            if (isRunnableBinaryFile(file)) {
                if (file.canExecute()) return file
                if (nativeDir == null || file.parentFile != nativeDir) {
                    try {
                        if (file.setExecutable(true) && file.canExecute()) return file
                    } catch (_: Exception) {}
                }
            }
        }
        return null
    }

    /**
     * Locates any bundled external JS runtime (QuickJS, Deno, Node) for yt-dlp 2025/2026 `--js-runtimes`
     * EJS challenge solving without downloading native binaries.
     */
    fun findBundledJsRuntime(context: Context): Pair<String, File>? {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val candidates = listOfNotNull(
            nativeDir?.let { "quickjs" to File(it, "libqjs.so") },
            nativeDir?.let { "quickjs" to File(it, "libquickjs.so") },
            "quickjs" to File(appCtx.noBackupFilesDir, "youtubedl-android/packages/quickjs/usr/bin/qjs"),
            "quickjs" to File(appCtx.filesDir, "youtubedl-android/packages/quickjs/usr/bin/qjs"),
            nativeDir?.let { "deno" to File(it, "libdeno.so") },
            nativeDir?.let { "node" to File(it, "libnode.so") }
        )
        for ((runtimeName, file) in candidates) {
            if (isRunnableBinaryFile(file) && file.canExecute()) {
                return runtimeName to file
            }
        }
        return null
    }

    /** Collects `LD_LIBRARY_PATH` in exact priority order: ffmpeg usr/lib -> python usr/lib -> discovered .so dirs -> nativeLibraryDir. */
    private fun collectBundledLibPaths(context: Context): String {
        cachedBundledLibPaths?.takeIf { it.isNotEmpty() }?.let { return it }
        val appCtx = context.applicationContext
        val dirs = LinkedHashSet<String>()
        val explicitDirs = listOf(
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib"),
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib"),
            File(appCtx.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib"),
            File(appCtx.filesDir, "youtubedl-android/packages/python/usr/lib")
        )
        for (d in explicitDirs) {
            if (d.isDirectory) dirs.add(d.absolutePath)
        }
        fun scan(root: File?, depth: Int) {
            if (root == null || !root.isDirectory || depth > 5) return
            val children = root.listFiles() ?: return
            var hasSo = false
            for (c in children) {
                if (c.isFile && (c.name.endsWith(".so") || c.name.contains(".so."))) {
                    hasSo = true
                } else if (c.isDirectory) {
                    scan(c, depth + 1)
                }
            }
            if (hasSo) dirs.add(root.absolutePath)
        }
        scan(File(appCtx.noBackupFilesDir, "youtubedl-android"), 0)
        scan(File(appCtx.filesDir, "youtubedl-android"), 0)
        appCtx.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let { dirs.add(it) }
        val joined = dirs.joinToString(":")
        if (joined.isNotEmpty()) cachedBundledLibPaths = joined
        return joined
    }

    private fun configureFfmpegEnvironment(context: Context, pb: ProcessBuilder) {
        val appCtx = context.applicationContext
        val env = pb.environment()
        val libPaths = collectBundledLibPaths(appCtx)
        if (libPaths.isNotEmpty()) {
            env["LD_LIBRARY_PATH"] = libPaths
        }
        val tmpPath = appCtx.cacheDir.absolutePath
        env["TMPDIR"] = tmpPath
        env["HOME"] = tmpPath
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir
        if (!nativeDir.isNullOrBlank()) {
            val existingPath = System.getenv("PATH").orEmpty()
            env["PATH"] = if (existingPath.isNotEmpty()) "$existingPath:$nativeDir" else nativeDir
        }
    }

    /** Builds a 3-band parametric FFmpeg `-af` filter when any EQ band is non-zero. */
    fun buildThreeBandEqFilter(eqLow: Float, eqMid: Float, eqHigh: Float): String? {
        val l = eqLow.coerceIn(-12f, 12f)
        val m = eqMid.coerceIn(-12f, 12f)
        val h = eqHigh.coerceIn(-12f, 12f)
        if (abs(l) < 0.25f && abs(m) < 0.25f && abs(h) < 0.25f) return null
        val filters = ArrayList<String>(3)
        if (abs(l) >= 0.25f) filters.add(String.format(Locale.US, "equalizer=f=100:width_type=o:width=1.5:g=%.2f", l))
        if (abs(m) >= 0.25f) filters.add(String.format(Locale.US, "equalizer=f=1000:width_type=o:width=1.5:g=%.2f", m))
        if (abs(h) >= 0.25f) filters.add(String.format(Locale.US, "equalizer=f=8000:width_type=o:width=1.5:g=%.2f", h))
        return filters.joinToString(",")
    }

    private val FFMPEG_DURATION_REGEX = Regex("Duration:\\s*(\\d{2}):(\\d{2}):(\\d{2}(?:\\.\\d+)?)")
    private val FFMPEG_TIME_REGEX = Regex("time=(\\d{2}):(\\d{2}):(\\d{2}(?:\\.\\d+)?)")
    private val FFMPEG_SPEED_REGEX = Regex("speed=\\s*([0-9.]+x)")

    /** Parses an FFmpeg `HH:MM:SS.xx` match into seconds. */
    internal fun parseFfmpegTimestampSeconds(line: String, isDuration: Boolean): Double? {
        val match = (if (isDuration) FFMPEG_DURATION_REGEX else FFMPEG_TIME_REGEX).find(line) ?: return null
        val h = match.groupValues[1].toDoubleOrNull() ?: return null
        val m = match.groupValues[2].toDoubleOrNull() ?: return null
        val s = match.groupValues[3].toDoubleOrNull() ?: return null
        return h * 3600.0 + m * 60.0 + s
    }

    private fun runBundledFfmpegCommand(
        context: Context,
        cmd: List<String>,
        outputFile: File,
        progressLabel: String = "FFmpeg encoding",
        onProgress: ((percent: Int, message: String) -> Unit)? = null
    ): Boolean {
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            configureFfmpegEnvironment(context, pb)
            val proc = pb.start()
            activeFfmpegProcess = proc
            val outputTail = StringBuilder()
            val drainThread = Thread {
                var totalDurationSec = 0.0
                var lastReportedPct = -1
                var lastReportTimeMs = 0L
                val lineBuf = StringBuilder()
                fun handleLine(rawLine: String) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) return
                    if (totalDurationSec <= 0.0) {
                        parseFfmpegTimestampSeconds(line, isDuration = true)?.let { dur ->
                            if (dur > 0.0) totalDurationSec = dur
                        }
                    }
                    if (onProgress != null && line.contains("time=")) {
                        val curSec = parseFfmpegTimestampSeconds(line, isDuration = false)
                        if (curSec != null && totalDurationSec > 0.1) {
                            val pct = ((curSec / totalDurationSec) * 100.0).toInt().coerceIn(1, 99)
                            val now = System.currentTimeMillis()
                            if (pct != lastReportedPct && (pct - lastReportedPct >= 2 || now - lastReportTimeMs >= 450L)) {
                                lastReportedPct = pct
                                lastReportTimeMs = now
                                val speed = FFMPEG_SPEED_REGEX.find(line)?.groupValues?.getOrNull(1)
                                val suffix = if (!speed.isNullOrBlank()) " · $pct% ($speed)" else " · $pct%"
                                onProgress(pct, "$progressLabel$suffix")
                            }
                        }
                    }
                }
                try {
                    proc.inputStream.bufferedReader().use { reader ->
                        val cbuf = CharArray(1024)
                        while (true) {
                            val n = reader.read(cbuf)
                            if (n < 0) break
                            synchronized(outputTail) {
                                outputTail.append(cbuf, 0, n)
                                if (outputTail.length > 1400) {
                                    outputTail.delete(0, outputTail.length - 900)
                                }
                            }
                            for (i in 0 until n) {
                                val ch = cbuf[i]
                                if (ch == '\r' || ch == '\n') {
                                    if (lineBuf.isNotEmpty()) {
                                        handleLine(lineBuf.toString())
                                        lineBuf.setLength(0)
                                    }
                                } else if (lineBuf.length < 512) {
                                    lineBuf.append(ch)
                                }
                            }
                        }
                        if (lineBuf.isNotEmpty()) {
                            handleLine(lineBuf.toString())
                        }
                    }
                } catch (_: Exception) {}
            }.apply {
                isDaemon = true
                start()
            }

            val finished = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                proc.waitFor(4, TimeUnit.MINUTES)
            } else {
                proc.waitFor()
                true
            }
            activeFfmpegProcess = null
            if (!finished) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    proc.destroyForcibly()
                } else {
                    proc.destroy()
                }
                lastFfmpegError = "FFmpeg timed out"
                return false
            }
            try { drainThread.join(500L) } catch (_: InterruptedException) {}
            val code = proc.exitValue()
            val valid = code == 0 && outputFile.isFile && outputFile.length() >= 8_192L
            if (!valid) {
                val tail = synchronized(outputTail) { outputTail.toString().trim().takeLast(320) }
                lastFfmpegError = "exit=$code ${tail.ifBlank { "no output" }}"
                Log.w(TAG, "Bundled FFmpeg non-zero exit ($code): $tail")
            } else {
                lastFfmpegError = null
                isFfmpegVerified = true
            }
            valid
        } catch (e: Exception) {
            lastFfmpegError = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "Bundled FFmpeg command failed: $lastFfmpegError")
            activeFfmpegProcess = null
            false
        }
    }

    internal data class FfmpegPass(
        val id: String,
        val label: String,
        val args: List<String>
    )

    internal data class LoudnormStats(
        val inputI: String,
        val inputTp: String,
        val inputLra: String,
        val inputThresh: String,
        val targetOffset: String
    )

    /** Parses FFmpeg's `loudnorm=print_format=json` stderr summary for true 2-pass linear EBU R128 normalization. */
    internal fun parseLoudnormStats(ffmpegOutput: String): LoudnormStats? {
        val start = ffmpegOutput.lastIndexOf('{')
        val end = ffmpegOutput.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val json = JSONObject(ffmpegOutput.substring(start, end + 1))
            val i = json.optString("input_i").trim()
            val tp = json.optString("input_tp").trim()
            val lra = json.optString("input_lra").trim()
            val thresh = json.optString("input_thresh").trim()
            val offset = json.optString("target_offset").trim()
            if (i.isEmpty() || tp.isEmpty() || lra.isEmpty() || thresh.isEmpty() || offset.isEmpty()) return null
            if (i.contains("inf", ignoreCase = true) || tp.contains("inf", ignoreCase = true)) return null
            if (i.toDoubleOrNull() == null || tp.toDoubleOrNull() == null || lra.toDoubleOrNull() == null) return null
            LoudnormStats(i, tp, lra, thresh, offset)
        } catch (_: Exception) {
            null
        }
    }

    /** Builds the linear Pass-2 EBU R128 `-af` loudnorm filter from Pass-1 measurements. */
    internal fun buildTwoPassLoudnormFilter(stats: LoudnormStats): String =
        "loudnorm=I=-14:TP=-1.0:LRA=11:linear=true:measured_I=${stats.inputI}:measured_LRA=${stats.inputLra}:measured_TP=${stats.inputTp}:measured_thresh=${stats.inputThresh}:offset=${stats.targetOffset}"

    /** Runs a fast FFmpeg Pass-1 `-f null -` loudness scan so Pass-2 applies transparent linear normalization. */
    private fun measureLoudnessForTwoPass(
        context: Context,
        ffmpegBin: File,
        inputFile: File,
        eqFilter: String?,
        trimStartSec: Double,
        trimEndSec: Double,
        isCancelled: () -> Boolean
    ): String? {
        if (isCancelled()) return null
        val safeTrimStart = if (trimStartSec.isFinite() && trimStartSec > 0.05) trimStartSec else 0.0
        val safeTrimEnd = if (trimEndSec.isFinite() && trimEndSec > safeTrimStart + 0.25) trimEndSec else 0.0
        val analysisFilter = listOfNotNull(eqFilter, "loudnorm=I=-14:TP=-1.0:LRA=11:print_format=json").joinToString(",")
        val cmd = ArrayList<String>().apply {
            add(ffmpegBin.absolutePath)
            add("-nostdin"); add("-hide_banner"); add("-loglevel"); add("info")
            add("-threads"); add("0")
            if (safeTrimStart > 0.0) {
                add("-ss"); add(String.format(Locale.US, "%.2f", safeTrimStart))
            }
            add("-i"); add(inputFile.absolutePath)
            if (safeTrimEnd > 0.0) {
                add("-t"); add(String.format(Locale.US, "%.2f", (safeTrimEnd - safeTrimStart).coerceAtLeast(0.25)))
            }
            add("-vn"); add("-sn"); add("-dn")
            add("-af"); add(analysisFilter)
            add("-f"); add("null")
            add("-")
        }
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            configureFfmpegEnvironment(context, pb)
            val proc = pb.start()
            activeFfmpegProcess = proc
            val outBuf = StringBuilder()
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val cbuf = CharArray(1024)
                        while (true) {
                            val n = r.read(cbuf)
                            if (n < 0) break
                            outBuf.append(cbuf, 0, n)
                            if (outBuf.length > 6_000) {
                                outBuf.delete(0, outBuf.length - 4_000)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            val done = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                proc.waitFor(45, TimeUnit.SECONDS)
            } else {
                proc.waitFor()
                true
            }
            activeFfmpegProcess = null
            if (!done) {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        proc.destroyForcibly()
                    } else {
                        proc.destroy()
                    }
                } catch (_: Exception) {}
                return null
            }
            try { reader.join(400L) } catch (_: InterruptedException) {}
            if (proc.exitValue() != 0) return null
            parseLoudnormStats(outBuf.toString())?.let { buildTwoPassLoudnormFilter(it) }
        } catch (_: Exception) {
            activeFfmpegProcess = null
            null
        }
    }

    /** Builds resilient FFmpeg HD adaptive mux args with `+genpts`, `make_zero`, large mux queue, and ADTS fixup. */
    internal fun buildMuxCommandArgs(
        ffmpegPath: String,
        strategyId: String,
        videoFile: File,
        audioFile: File,
        outputFile: File,
        title: String? = null
    ): List<String> = ArrayList<String>().apply {
        add(ffmpegPath); add("-nostdin"); add("-hide_banner"); add("-loglevel"); add("info")
        add("-threads"); add("0")
        add("-y")
        add("-fflags"); add("+genpts")
        add("-i"); add(videoFile.absolutePath)
        add("-i"); add(audioFile.absolutePath)
        add("-map"); add("0:v:0")
        add("-map"); add("1:a:0")
        add("-sn"); add("-dn")
        if (strategyId == ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC) {
            add("-c:v"); add("copy")
            add("-c:a"); add("aac")
            add("-b:a"); add("192k")
        } else {
            add("-c"); add("copy")
            if (audioFile.extension.equals("aac", ignoreCase = true)) {
                add("-bsf:a"); add("aac_adtstoasc")
            }
        }
        add("-max_muxing_queue_size"); add("1024")
        add("-avoid_negative_ts"); add("make_zero")
        add("-shortest")
        add("-movflags"); add("+faststart")
        if (!title.isNullOrBlank()) {
            add("-metadata"); add("title=$title")
        }
        add(outputFile.absolutePath)
    }

    /**
     * Runs a single named FFmpeg HD mux strategy ([ConversionPriorityMemory.MUX_FFMPEG_COPY] or
     * [ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC]) so callers coordinating FFmpeg and native
     * MediaMuxer can execute them in automatically learned priority order.
     */
    fun runFfmpegMuxStrategy(
        context: Context,
        strategyId: String,
        videoFile: File,
        audioFile: File,
        outputFile: File,
        title: String? = null,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        if (isCancelled()) return false
        ensureInitialized(context)
        ensureCppSharedLib(context)
        if (!hasExtractedFfmpegLibs(context) || !hasCppSharedLib(context)) repairFfmpegIfNeeded(context)
        val ffmpegBin = findBundledFfmpegBinary(context) ?: return false

        val cmd = buildMuxCommandArgs(
            ffmpegPath = ffmpegBin.absolutePath,
            strategyId = strategyId,
            videoFile = videoFile,
            audioFile = audioFile,
            outputFile = outputFile,
            title = title
        )
        outputFile.delete()
        val ok = runBundledFfmpegCommand(context, cmd, outputFile, "FFmpeg HD Mux")
        if (!ok) outputFile.delete()
        return ok
    }

    /**
     * Muxes separate adaptive video + audio files (from YouTube adaptiveFormats) into a single playable MP4
     * using the bundled FFmpeg binary, automatically prioritizing the FFmpeg mux set that worked last time.
     */
    fun muxVideoAndAudioWithFfmpeg(
        context: Context,
        videoFile: File,
        audioFile: File,
        outputFile: File,
        title: String? = null,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        val strategies = ConversionPriorityMemory.prioritize(
            context,
            ConversionPriorityMemory.BUCKET_HD_MUX,
            listOf(
                ConversionPriorityMemory.MUX_FFMPEG_COPY,
                ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC
            )
        ) { it }

        for (strategyId in strategies) {
            if (isCancelled()) return false
            if (runFfmpegMuxStrategy(context, strategyId, videoFile, audioFile, outputFile, title, isCancelled)) {
                ConversionPriorityMemory.recordSuccess(context, ConversionPriorityMemory.BUCKET_HD_MUX, strategyId)
                return true
            }
            if (!isCancelled()) {
                ConversionPriorityMemory.recordFailure(context, ConversionPriorityMemory.BUCKET_HD_MUX, strategyId)
            }
        }
        return false
    }

    /**
     * Transcodes [inputFile] to genuine CBR MP3 (at [bitrateKbps] via libmp3lame + optional 3-band EQ)
     * or faststart MP4 using the bundled FFmpeg binary.
     */
    fun transcodeWithBundledFfmpeg(
        context: Context,
        inputFile: File,
        outputFile: File,
        toMp3: Boolean,
        bitrateKbps: Int = 320,
        title: String? = null,
        eqLow: Float = 0f,
        eqMid: Float = 0f,
        eqHigh: Float = 0f,
        onProgress: ((percent: Int, message: String) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Boolean = transcodeFormatWithBundledFfmpeg(
        context = context,
        inputFile = inputFile,
        outputFile = outputFile,
        targetFormat = if (toMp3) "mp3" else "mp4",
        bitrateKbps = bitrateKbps,
        title = title,
        eqLow = eqLow,
        eqMid = eqMid,
        eqHigh = eqHigh,
        onProgress = onProgress,
        isCancelled = isCancelled
    )

    /**
     * Fast zero-copy on-device media metadata probe using Android MediaExtractor &
     * MediaMetadataRetriever so local audio/video files display real codec, sample rate,
     * channels, bitrate, resolution, and duration before FFmpeg transcoding starts.
     */
    fun probeLocalMediaMetadata(context: Context, uri: android.net.Uri): JSONObject {
        val out = JSONObject()
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val bitrateBps = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val artist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
            val title = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            val width = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val mime = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            if (durMs > 0L) out.put("durationSec", (durMs / 100.0).toInt() / 10.0)
            if (bitrateBps > 0L) out.put("bitrateKbps", (bitrateBps / 1000L).toInt())
            if (artist.isNotEmpty()) out.put("artist", artist)
            if (title.isNotEmpty()) out.put("title", title)
            if (width > 0 && height > 0) {
                out.put("width", width)
                out.put("height", height)
            }
            if (mime.isNotEmpty()) out.put("mime", mime)
        } catch (_: Exception) {
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val trackMime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (trackMime.startsWith("audio/") && !out.has("audioCodec")) {
                    out.put("audioCodec", trackMime.substringAfter("/").uppercase(Locale.ROOT))
                    if (format.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) {
                        out.put("sampleRate", format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE))
                    }
                    if (format.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT)) {
                        out.put("channels", format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT))
                    }
                    if (!out.has("durationSec") && format.containsKey(android.media.MediaFormat.KEY_DURATION)) {
                        val durUs = format.getLong(android.media.MediaFormat.KEY_DURATION)
                        if (durUs > 0L) out.put("durationSec", (durUs / 100_000.0).toInt() / 10.0)
                    }
                } else if (trackMime.startsWith("video/") && !out.has("videoCodec")) {
                    out.put("videoCodec", trackMime.substringAfter("/").uppercase(Locale.ROOT))
                }
            }
        } catch (_: Exception) {
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
        return out
    }

    /**
     * Multi-format on-device FFmpeg transcoder supporting `mp3`, `m4a`, `wav`, `flac`, `opus`, and `mp4`
     * with real-time progress telemetry, subtitle/data stream stripping (`-sn -dn`), optional
     * target resolution scaling (`maxHeight`), optional 3-band parametric EQ, EBU R128 loudness
     * normalization (`normalizeLoudness`), sample rate selection (`sampleRateHz`), precision trim
     * (`trimStartSec`/`trimEndSec`), custom artist metadata tags, and automatic backend compatibility
     * priority (whichever FFmpeg command set worked last time runs first).
     */
    fun transcodeFormatWithBundledFfmpeg(
        context: Context,
        inputFile: File,
        outputFile: File,
        targetFormat: String,
        bitrateKbps: Int = 320,
        title: String? = null,
        eqLow: Float = 0f,
        eqMid: Float = 0f,
        eqHigh: Float = 0f,
        maxHeight: Int = 0,
        normalizeLoudness: Boolean = false,
        sampleRateHz: Int = 0,
        artist: String? = null,
        trimStartSec: Double = 0.0,
        trimEndSec: Double = 0.0,
        artworkFile: File? = null,
        onProgress: ((percent: Int, message: String) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        if (isCancelled()) return false
        ensureInitialized(context)
        ensureCppSharedLib(context)
        if (!hasExtractedFfmpegLibs(context) || !hasCppSharedLib(context)) {
            repairFfmpegIfNeeded(context)
        }
        val ffmpegBin = findBundledFfmpegBinary(context) ?: run {
            lastFfmpegError = "Bundled FFmpeg binary unavailable on this ABI"
            return false
        }
        if (!hasExtractedFfmpegLibs(context) || !hasCppSharedLib(context)) {
            lastFfmpegError = if (!hasExtractedFfmpegLibs(context)) {
                "Bundled FFmpeg codec libraries missing"
            } else {
                "libc++_shared.so missing for FFmpeg linker"
            }
            return false
        }
        // Probe stage (Probe-Edit-Verify): inspect real codecs & dimensions before building FFmpeg commands
        val mediaProbe = VideoIntegrityVerifier.probeMediaProfile(inputFile)
        val inputHeight = mediaProbe?.height ?: 0
        val measuredLoudnormFilter = if (normalizeLoudness) {
            onProgress?.invoke(6, "FFmpeg analyzing loudness (2-pass EBU R128)…")
            measureLoudnessForTwoPass(
                context = context,
                ffmpegBin = ffmpegBin,
                inputFile = inputFile,
                eqFilter = buildThreeBandEqFilter(eqLow, eqMid, eqHigh),
                trimStartSec = trimStartSec,
                trimEndSec = trimEndSec,
                isCancelled = isCancelled
            )
        } else {
            null
        }
        val (bucket, defaultPasses) = buildTranscodePasses(
            ffmpegPath = ffmpegBin.absolutePath,
            inputFile = inputFile,
            outputFile = outputFile,
            targetFormat = targetFormat,
            bitrateKbps = bitrateKbps,
            title = title,
            eqLow = eqLow,
            eqMid = eqMid,
            eqHigh = eqHigh,
            maxHeight = maxHeight,
            inputVideoHeight = inputHeight,
            normalizeLoudness = normalizeLoudness,
            sampleRateHz = sampleRateHz,
            artist = artist,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            artworkFile = artworkFile,
            probe = mediaProbe,
            measuredLoudnormFilter = measuredLoudnormFilter
        )

        // Automatically run whichever FFmpeg command set worked last time on this device FIRST.
        val prioritizedPasses = ConversionPriorityMemory.prioritize(context, bucket, defaultPasses) { it.id }
        for (pass in prioritizedPasses) {
            if (isCancelled()) {
                outputFile.delete()
                return false
            }
            outputFile.delete()
            if (runBundledFfmpegCommand(context, pass.args, outputFile, pass.label, onProgress)) {
                // Verify stage (Probe-Edit-Verify): ensure FFmpeg output has valid container & tracks before accepting
                if (verifyFfmpegOutput(outputFile, targetFormat)) {
                    ConversionPriorityMemory.recordSuccess(context, bucket, pass.id)
                    return true
                }
                lastFfmpegError = "FFmpeg pass ${pass.id} produced invalid ${targetFormat.uppercase(Locale.ROOT)} output"
                Log.w(TAG, lastFfmpegError.orEmpty())
            }
            outputFile.delete()
            if (!isCancelled()) {
                ConversionPriorityMemory.recordFailure(context, bucket, pass.id)
            }
        }
        return false
    }

    /** Verifies FFmpeg output container & stream integrity as the Verify stage of Probe-Edit-Verify. */
    internal fun verifyFfmpegOutput(outputFile: File, targetFormat: String): Boolean {
        val fmt = targetFormat.trim().lowercase(Locale.ROOT)
        return if (fmt == "mp4") {
            VideoIntegrityVerifier.verifyVideoFile(outputFile, requireAudio = false, minBytes = 8_192L).valid
        } else {
            VideoIntegrityVerifier.verifyAudioFile(outputFile, expectedExtension = fmt, minBytes = 4_096L).valid
        }
    }

    internal fun buildTranscodePasses(
        ffmpegPath: String,
        inputFile: File,
        outputFile: File,
        targetFormat: String,
        bitrateKbps: Int = 320,
        title: String? = null,
        eqLow: Float = 0f,
        eqMid: Float = 0f,
        eqHigh: Float = 0f,
        maxHeight: Int = 0,
        inputVideoHeight: Int = 0,
        normalizeLoudness: Boolean = false,
        sampleRateHz: Int = 0,
        artist: String? = null,
        trimStartSec: Double = 0.0,
        trimEndSec: Double = 0.0,
        artworkFile: File? = null,
        probe: VideoIntegrityVerifier.MediaProbeResult? = null,
        measuredLoudnormFilter: String? = null
    ): Pair<String, List<FfmpegPass>> {
        val fmt = targetFormat.trim().lowercase(Locale.ROOT)
        val inputExt = inputFile.extension.trim().lowercase(Locale.ROOT)
        val safeBitrate = bitrateKbps.coerceIn(64, 320)
        val safeSampleRate = when (sampleRateHz) {
            44100, 48000 -> sampleRateHz
            else -> 0
        }
        val safeTrimStart = if (trimStartSec.isFinite() && trimStartSec > 0.05) trimStartSec else 0.0
        val safeTrimEnd = if (trimEndSec.isFinite() && trimEndSec > safeTrimStart + 0.25) trimEndSec else 0.0
        val hasTrim = safeTrimStart > 0.0 || safeTrimEnd > 0.0
        val safeArtist = artist?.trim()?.take(120)?.takeIf { it.isNotEmpty() }

        val eqFilter = buildThreeBandEqFilter(eqLow, eqMid, eqHigh)
        val normFilter = if (normalizeLoudness) {
            measuredLoudnormFilter?.takeIf { it.isNotBlank() } ?: "loudnorm=I=-14:TP=-1.0:LRA=11"
        } else {
            null
        }
        val combinedAudioFilter = listOfNotNull(eqFilter, normFilter).joinToString(",").ifEmpty { null }
        val hasAudioDsp = combinedAudioFilter != null || safeSampleRate > 0 || hasTrim
        val validArtwork = artworkFile?.takeIf { it.isFile && it.length() in 1_024L..6_000_000L }
        val dspTags = buildString {
            if (eqFilter != null) append(" + EQ")
            if (normalizeLoudness) append(" + -14 LUFS")
            if (hasTrim) append(" + Trim")
            if (validArtwork != null && (fmt == "mp3" || fmt == "m4a")) append(" + Art")
        }

        fun baseArgs(resilientInput: Boolean = false): ArrayList<String> = ArrayList<String>().apply {
            add(ffmpegPath)
            add("-nostdin"); add("-hide_banner"); add("-loglevel"); add("info")
            add("-threads"); add("0")
            add("-y")
            if (resilientInput) {
                add("-err_detect"); add("ignore_err")
                add("-fflags"); add("+genpts")
            }
            if (safeTrimStart > 0.0) {
                add("-ss"); add(String.format(Locale.US, "%.2f", safeTrimStart))
            }
            add("-i"); add(inputFile.absolutePath)
            if (safeTrimEnd > 0.0) {
                val clipDuration = (safeTrimEnd - safeTrimStart).coerceAtLeast(0.25)
                add("-t"); add(String.format(Locale.US, "%.2f", clipDuration))
            }
        }

        fun ArrayList<String>.addTrimSafetyIfNeeded() {
            if (hasTrim) {
                add("-avoid_negative_ts"); add("make_zero")
            }
        }

        fun ArrayList<String>.addStudioMetadata() {
            addTrimSafetyIfNeeded()
            if (!title.isNullOrBlank()) { add("-metadata"); add("title=$title") }
            if (safeArtist != null) { add("-metadata"); add("artist=$safeArtist") }
            add("-metadata"); add("comment=TigerBeats Studio MGarmac-o")
        }

        return when (fmt) {
            "mp3" -> {
                val labelEq = "FFmpeg ${safeBitrate}k MP3$dspTags"
                val sr = if (safeSampleRate > 0) safeSampleRate.toString() else "44100"
                val passes = ArrayList<FfmpegPass>(4)
                if (validArtwork != null) {
                    passes.add(
                        FfmpegPass(
                            id = "mp3_cover_art",
                            label = labelEq,
                            args = baseArgs().apply {
                                add("-i"); add(validArtwork.absolutePath)
                                add("-map"); add("0:a:0"); add("-map"); add("1:0")
                                add("-sn"); add("-dn")
                                if (safeSampleRate > 0) { add("-ar"); add(sr) }
                                if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                                add("-c:a"); add("libmp3lame"); add("-b:a"); add("${safeBitrate}k")
                                add("-compression_level"); add("7")
                                // Stream-copy JPEG cover art losslessly (0ms vs slow mjpeg re-encode)
                                add("-c:v"); add("copy")
                                add("-id3v2_version"); add("3")
                                add("-metadata:s:v"); add("title=Album cover")
                                add("-metadata:s:v"); add("comment=Cover (front)")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                passes.add(
                    FfmpegPass(
                        id = "mp3_direct",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                            if (safeSampleRate > 0) { add("-ar"); add(sr) }
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("libmp3lame"); add("-b:a"); add("${safeBitrate}k")
                            add("-compression_level"); add("7")
                            add("-id3v2_version"); add("3")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "mp3_norm_44k",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("libmp3lame"); add("-b:a"); add("${safeBitrate}k")
                            add("-compression_level"); add("7")
                            add("-id3v2_version"); add("3")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "mp3_resilient",
                        label = "FFmpeg ${safeBitrate}k MP3",
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (eqFilter != null) { add("-af"); add(eqFilter) }
                            add("-c:a"); add("libmp3lame"); add("-b:a"); add("${safeBitrate}k")
                            add("-compression_level"); add("7")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                ConversionPriorityMemory.BUCKET_FFMPEG_MP3 to passes
            }
            "m4a" -> {
                val aacBitrate = safeBitrate.coerceIn(128, 320)
                val labelEq = "FFmpeg ${aacBitrate}k M4A$dspTags"
                val sr = if (safeSampleRate > 0) safeSampleRate.toString() else "44100"
                val probedAacOk = probe == null || probe.isAacAudio
                val canStreamCopyM4a = !hasAudioDsp && probedAacOk && (inputExt == "m4a" || inputExt == "mp4" || inputExt == "aac")
                val passes = ArrayList<FfmpegPass>(5)
                if (canStreamCopyM4a && validArtwork != null) {
                    passes.add(
                        FfmpegPass(
                            id = "m4a_copy_art",
                            label = "FFmpeg Turbo M4A + Art",
                            args = baseArgs().apply {
                                add("-i"); add(validArtwork.absolutePath)
                                add("-map"); add("0:a:0"); add("-map"); add("1:0")
                                add("-sn"); add("-dn")
                                add("-c:a"); add("copy")
                                if (inputExt == "aac") { add("-bsf:a"); add("aac_adtstoasc") }
                                add("-c:v"); add("copy")
                                add("-disposition:v:0"); add("attached_pic")
                                add("-movflags"); add("+faststart")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                } else if (canStreamCopyM4a) {
                    passes.add(
                        FfmpegPass(
                            id = "m4a_copy",
                            label = "FFmpeg Turbo M4A",
                            args = baseArgs().apply {
                                add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                                add("-c:a"); add("copy")
                                if (inputExt == "aac") { add("-bsf:a"); add("aac_adtstoasc") }
                                add("-movflags"); add("+faststart")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                if (validArtwork != null) {
                    passes.add(
                        FfmpegPass(
                            id = "m4a_cover_art",
                            label = labelEq,
                            args = baseArgs().apply {
                                add("-i"); add(validArtwork.absolutePath)
                                add("-map"); add("0:a:0"); add("-map"); add("1:0")
                                add("-sn"); add("-dn")
                                if (safeSampleRate > 0) { add("-ar"); add(sr) }
                                if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                                add("-c:a"); add("aac"); add("-b:a"); add("${aacBitrate}k")
                                add("-c:v"); add("copy")
                                add("-disposition:v:0"); add("attached_pic")
                                add("-movflags"); add("+faststart")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                passes.add(
                    FfmpegPass(
                        id = "m4a_direct",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                            if (safeSampleRate > 0) { add("-ar"); add(sr) }
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("aac"); add("-b:a"); add("${aacBitrate}k")
                            add("-movflags"); add("+faststart")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "m4a_norm_44k",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("aac"); add("-b:a"); add("${aacBitrate}k")
                            add("-movflags"); add("+faststart")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "m4a_resilient",
                        label = "FFmpeg ${aacBitrate}k M4A",
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (eqFilter != null) { add("-af"); add(eqFilter) }
                            add("-c:a"); add("aac"); add("-b:a"); add("${aacBitrate}k")
                            add("-movflags"); add("+faststart")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                ConversionPriorityMemory.BUCKET_FFMPEG_M4A to passes
            }
            "opus" -> {
                val opusBitrate = safeBitrate.coerceIn(64, 256)
                val labelEq = "FFmpeg ${opusBitrate}k OPUS$dspTags"
                val probedOpusOk = probe == null || probe.isOpusAudio
                val canStreamCopyOpus = !hasAudioDsp && probedOpusOk && (inputExt == "opus" || inputExt == "ogg" || inputExt == "webm")
                val passes = ArrayList<FfmpegPass>(4)
                if (canStreamCopyOpus) {
                    passes.add(
                        FfmpegPass(
                            id = "opus_copy",
                            label = "FFmpeg Turbo OPUS",
                            args = baseArgs().apply {
                                add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                                add("-c:a"); add("copy")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                passes.add(
                    FfmpegPass(
                        id = "opus_libopus",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                            add("-ar"); add("48000"); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("libopus"); add("-b:a"); add("${opusBitrate}k")
                            add("-compression_level"); add("5")
                            add("-vbr"); add("on"); add("-application"); add("audio")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "opus_native",
                        label = labelEq,
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn")
                            add("-ar"); add("48000"); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("opus"); add("-strict"); add("-2")
                            add("-b:a"); add("${opusBitrate}k")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "opus_resilient",
                        label = "FFmpeg ${opusBitrate}k OPUS",
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add("48000"); add("-ac"); add("2")
                            add("-c:a"); add("libopus"); add("-b:a"); add("${opusBitrate}k")
                            add("-compression_level"); add("5")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                ConversionPriorityMemory.BUCKET_FFMPEG_OPUS to passes
            }
            "wav" -> {
                val labelEq = "FFmpeg Studio WAV$dspTags"
                val sr = if (safeSampleRate > 0) safeSampleRate.toString() else "44100"
                ConversionPriorityMemory.BUCKET_FFMPEG_WAV to listOf(
                    FfmpegPass(
                        id = "wav_direct",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-ar"); add(sr); add("-ac"); add("2")
                            add("-c:a"); add("pcm_s16le")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    ),
                    FfmpegPass(
                        id = "wav_compat",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("pcm_s16le")
                            add(outputFile.absolutePath)
                        }
                    ),
                    FfmpegPass(
                        id = "wav_resilient",
                        label = "FFmpeg Studio WAV",
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            add("-c:a"); add("pcm_s16le")
                            add(outputFile.absolutePath)
                        }
                    )
                )
            }
            "flac" -> {
                val labelEq = "FFmpeg Lossless FLAC$dspTags"
                val sr = if (safeSampleRate > 0) safeSampleRate.toString() else "44100"
                ConversionPriorityMemory.BUCKET_FFMPEG_FLAC to listOf(
                    FfmpegPass(
                        id = "flac_direct",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-map"); add("0:a:0"); add("-vn"); add("-sn"); add("-dn")
                            if (safeSampleRate > 0) { add("-ar"); add(sr) }
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("flac"); add("-compression_level"); add("2")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    ),
                    FfmpegPass(
                        id = "flac_norm_44k",
                        label = labelEq,
                        args = baseArgs().apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:a"); add("flac"); add("-compression_level"); add("2")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    ),
                    FfmpegPass(
                        id = "flac_resilient",
                        label = "FFmpeg Lossless FLAC",
                        args = baseArgs(resilientInput = true).apply {
                            add("-vn"); add("-sn"); add("-dn"); add("-ar"); add(sr); add("-ac"); add("2")
                            add("-c:a"); add("flac"); add("-compression_level"); add("2")
                            add(outputFile.absolutePath)
                        }
                    )
                )
            }
            else -> {
                val effectiveInputHeight = if (inputVideoHeight > 0) inputVideoHeight else (probe?.height ?: 0)
                val needsDownscale = maxHeight > 0 && effectiveInputHeight > maxHeight
                val scaleFilter = if (needsDownscale) "scale=-2:'min(ih,$maxHeight)'" else null
                val mp4Bucket = if (needsDownscale) {
                    ConversionPriorityMemory.BUCKET_FFMPEG_MP4_SCALED
                } else {
                    ConversionPriorityMemory.BUCKET_FFMPEG_MP4_FULL
                }
                val probedMp4CopyOk = probe == null || (probe.isMp4FriendlyVideo && probe.isMp4FriendlyAudio)
                val passes = ArrayList<FfmpegPass>(4)
                if (!needsDownscale) {
                    if (inputExt == "mp4" && probedMp4CopyOk && combinedAudioFilter == null && !hasTrim) {
                        passes.add(
                            FfmpegPass(
                                id = "mp4_copy_all",
                                label = "FFmpeg Turbo MP4",
                                args = baseArgs().apply {
                                    add("-map"); add("0:v:0"); add("-map"); add("0:a:0?"); add("-sn"); add("-dn")
                                    add("-c"); add("copy")
                                    add("-movflags"); add("+faststart")
                                    addStudioMetadata()
                                    add(outputFile.absolutePath)
                                }
                            )
                        )
                    }
                    passes.add(
                        FfmpegPass(
                            id = "mp4_copy_aac",
                            label = "FFmpeg Fast MP4$dspTags",
                            args = baseArgs().apply {
                                add("-map"); add("0:v:0"); add("-map"); add("0:a:0?"); add("-sn"); add("-dn")
                                add("-c:v"); add("copy")
                                if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                                add("-c:a"); add("aac"); add("-b:a"); add("192k")
                                add("-movflags"); add("+faststart")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                passes.add(
                    FfmpegPass(
                        id = "mp4_libx264",
                        label = "FFmpeg H.264 MP4$dspTags",
                        args = baseArgs().apply {
                            add("-map"); add("0:v:0"); add("-map"); add("0:a:0?"); add("-sn"); add("-dn")
                            if (scaleFilter != null) { add("-vf"); add(scaleFilter) }
                            if (combinedAudioFilter != null) { add("-af"); add(combinedAudioFilter) }
                            add("-c:v"); add("libx264"); add("-preset"); add("ultrafast"); add("-crf"); add("23")
                            add("-pix_fmt"); add("yuv420p"); add("-c:a"); add("aac"); add("-b:a"); add("192k")
                            add("-movflags"); add("+faststart")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                passes.add(
                    FfmpegPass(
                        id = "mp4_mpeg4",
                        label = "FFmpeg MP4",
                        args = baseArgs(resilientInput = true).apply {
                            add("-sn"); add("-dn")
                            if (scaleFilter != null) { add("-vf"); add(scaleFilter) }
                            add("-c:v"); add("mpeg4"); add("-q:v"); add("4")
                            add("-c:a"); add("aac"); add("-b:a"); add("192k")
                            add("-movflags"); add("+faststart")
                            addStudioMetadata()
                            add(outputFile.absolutePath)
                        }
                    )
                )
                mp4Bucket to passes
            }
        }
    }

    fun getLastFfmpegError(): String = lastFfmpegError.orEmpty()

    fun statusJson(context: Context): String {
        val binName = cachedFfmpegBinName
        val jsRuntime = cachedJsRuntimeName
        val libsOk = cachedFfmpegLibsOk
        val cppOk = cachedCppOk
        return JSONObject()
            .put("ytDlpReady", isYtDlpReady)
            .put("ytDlpVersion", ytDlpVersion)
            .put("updateChannel", lastUpdateChannel)
            .put("jsRuntime", jsRuntime)
            .put("ffmpegReady", (isFfmpegReady || (binName.isNotEmpty() && libsOk && cppOk)))
            .put("ffmpegVerified", isFfmpegVerified)
            .put("ffmpegVersion", ffmpegVersion)
            .put("cppSharedReady", cppOk)
            .put("ffmpegPath", binName)
            .put("updateNote", lastUpdateNote)
            .put("lastInitError", lastInitError.orEmpty())
            .put("lastFfmpegError", lastFfmpegError.orEmpty())
            .put("adaptivePriorities", ConversionPriorityMemory.summaryJson(context))
            .toString()
    }
}
