package com.example

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.system.Os
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Seal / YTDLnis-Grade On-Device yt-dlp + FFmpeg + QuickJS EJS + PO Token Engine
 * (powered by io.github.deniscerri.youtubedl-android 0.19.0).
 *
 * - Mitigates missing `libc++_shared.so` in `libffmpeg.zip.so` (required by `libavcodec.so.61` -> `libx265.so`
 *   -> `libc++_shared.so`, plus `librubberband.so`, `libsrt.so`, `libvmaf.so`, `libzimg.so`) by shipping
 *   `libc++_shared.so` in `jniLibs` and mirroring it into `packages/ffmpeg/usr/lib/libc++_shared.so`.
 * - Applies 16 KB-aligned WebP library overrides from `nativeLibraryDir` when present.
 * - Supports official `YoutubeDL.updateYoutubeDL` (pure-Python `yt-dlp` script zipapp update) so stale
 *   bundled `yt-dlp` (`2025.09.26` in 0.19.0) upgrades cleanly to current YouTube-compatible releases.
 * - Decoupled 2-stage audio pipeline: yt-dlp extracts raw audio cleanly (`bestaudio[ext=m4a]/bestaudio/best`, 2–72%)
 *   and dedicated bundled FFmpeg encodes genuine MP3 (libmp3lame), M4A (AAC), WAV (PCM 16-bit), or FLAC (+ optional 3-band EQ, 74–94%).
 * - Uses ASCII-safe on-disk output template (`tb_media.%(ext)s`) + `--print-to-file before_dl:title` so Unicode/emoji YouTube titles
 *   never cause Android filesystem errors while preserving the exact track title.
 */
object SealYtDlpEngine {
    private const val TAG = "SealYtDlpEngine"
    private const val ENGINE_PREFS = "tigerbeats_seal_engine_prefs"
    private const val KEY_LAST_UPDATE_CHECK_MS = "last_ytdlp_update_check_ms"
    private const val KEY_LAST_UPFRONT_YT_UPDATE_MS = "last_upfront_yt_update_ms"
    private const val AUTO_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val UPFRONT_YT_UPDATE_COOLDOWN_MS = 24L * 60L * 60L * 1000L

    /** Configurable subprocess timeouts (milliseconds). */
    const val TIMEOUT_PROBE_MS = 30_000L
    const val TIMEOUT_LOUDNORM_MS = 45_000L
    const val TIMEOUT_TRANSCODE_MS = 120_000L
    const val TIMEOUT_DOWNLOAD_MS = 300_000L

    private val WEBP_OVERRIDE_LIBS = listOf(
        "libsharpyuv.so",
        "libwebp.so",
        "libwebpdecoder.so",
        "libwebpdemux.so",
        "libwebpmux.so"
    )
    private val symlinkFallbackWarned: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private val initAttempted = AtomicBoolean(false)
    private val sessionUpdateAttempted = AtomicBoolean(false)
    private val pythonAutoRepairAttempted = AtomicBoolean(false)
    @Volatile var isYtDlpReady: Boolean = false
        private set
    @Volatile var isFfmpegReady: Boolean = false
        private set
    @Volatile var isFfmpegVerified: Boolean = false
        private set
    @Volatile private var ytDlpVersion: String = ""
    @Volatile private var ffmpegVersion: String = ""
    @Volatile private var lastUpdateChannel: String = "nightly"
    @Volatile private var lastUpdateNote: String = ""
    @Volatile private var lastInitError: String? = null
    @Volatile private var lastFfmpegError: String? = null
    @Volatile private var activeFfmpegProcess: Process? = null
    @Volatile private var cachedFfmpegBinPath: String = ""
    @Volatile private var cachedFfprobeBinPath: String = ""
    @Volatile private var cachedJsRuntimeName: String = ""
    @Volatile private var cachedFfmpegLibsOk: Boolean = false
    @Volatile private var cachedCppOk: Boolean = false
    @Volatile private var cachedBundledLibPaths: String? = null

    /** Invalidates the cached `LD_LIBRARY_PATH` so the next FFmpeg subprocess recomputes it from disk. */
    internal fun resetBundledLibCache() {
        cachedBundledLibPaths = null
    }

    private fun refreshCachedBinaryFlags(context: Context) {
        val appCtx = context.applicationContext
        cachedFfmpegBinPath = findBundledFfmpegBinary(appCtx)?.absolutePath.orEmpty()
        cachedFfprobeBinPath = findBundledFfprobeBinary(appCtx)?.absolutePath.orEmpty()
        cachedJsRuntimeName = findBundledJsRuntime(appCtx)?.first.orEmpty()
        cachedFfmpegLibsOk = hasExtractedFfmpegLibs(appCtx)
        cachedCppOk = hasCppSharedLib(appCtx)
        resetBundledLibCache()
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

    private val REQUIRED_FFMPEG_SONAMES = listOf(
        "libavcodec.so.61",
        "libavdevice.so.61",
        "libavfilter.so.10",
        "libavformat.so.61",
        "libavutil.so.59",
        "libswresample.so.5",
        "libswscale.so.8",
        "libpostproc.so.58",
        "libmp3lame.so.0",
        "libz.so.1"
    )

    /** Returns true when a shared library entry resolves to a real ELF binary (>4 KB, starts with 0x7F 'E' 'L' 'F'). */
    internal fun isValidElfLibrary(file: File): Boolean {
        if (!file.exists() || file.length() <= 4_096L) return false
        return try {
            val h = ByteArray(4)
            file.inputStream().use { if (it.read(h) < 4) return false }
            h[0] == 0x7F.toByte() && h[1] == 'E'.code.toByte() && h[2] == 'L'.code.toByte() && h[3] == 'F'.code.toByte()
        } catch (_: Throwable) {
            false
        }
    }

    /** Returns true when EVERY core FFmpeg SONAME (`libavdevice.so.61`, `libavcodec.so.61`, etc.) resolves to a real ELF file. */
    internal fun hasExtractedFfmpegLibs(context: Context): Boolean {
        val libDir = File(packagesRootDir(context), "ffmpeg/usr/lib")
        if (!libDir.isDirectory) return false
        for (soname in REQUIRED_FFMPEG_SONAMES) {
            if (!isValidElfLibrary(File(libDir, soname))) {
                return false
            }
        }
        return true
    }

    /**
     * Returns true when `libc++_shared.so` (required by `libavcodec.so.61` -> `libx265.so`,
     * `librubberband.so`, `libsrt.so`, etc. in `youtubedl-android:ffmpeg:0.19.0`) is present in
     * `ffmpeg/usr/lib` or `python/usr/lib`.
     */
    internal fun hasCppSharedLib(context: Context): Boolean {
        val ffCpp = File(packagesRootDir(context), "ffmpeg/usr/lib/libc++_shared.so")
        if (ffCpp.isFile && ffCpp.length() > 16_384L) return true
        val pyCpp = File(packagesRootDir(context), "python/usr/lib/libc++_shared.so")
        return pyCpp.isFile && pyCpp.length() > 16_384L
    }

    private fun ytDlpScriptFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")

    /** Returns true when a shared library entry resolves to a real ELF/target (>4 KB), rejecting stub text files. */
    internal fun isValidLibEntry(file: File): Boolean =
        file.exists() && file.length() > 4_096L

    /**
     * Strict conjunction readiness check (TBS-INFRA-YTDLP-001 §1.10).
     * Returns true ONLY when all four runtime prerequisites exist and are non-empty:
     * 1. `python/usr/lib/libz.so.1`
     * 2. `python/usr/lib/libz.so`
     * 3. `<noBackupFilesDir>/youtubedl-android/yt-dlp/yt-dlp` (length > 0)
     * 4. `ffmpeg/usr/lib/libavcodec.so.61`
     */
    internal fun evaluateRuntimeReadiness(packagesRoot: File, ytDlpScript: File): Boolean {
        val pyLibDir = File(packagesRoot, "python/usr/lib")
        val ffLibDir = File(packagesRoot, "ffmpeg/usr/lib")
        val pyLibZ1 = File(pyLibDir, "libz.so.1")
        val pyLibZ = File(pyLibDir, "libz.so")
        val ffAvCodec61 = File(ffLibDir, "libavcodec.so.61")
        val ffAvDevice61 = File(ffLibDir, "libavdevice.so.61")
        val ffAvFormat61 = File(ffLibDir, "libavformat.so.61")
        val ffAvFilter10 = File(ffLibDir, "libavfilter.so.10")
        return isValidLibEntry(pyLibZ1) &&
            isValidLibEntry(pyLibZ) &&
            ytDlpScript.isFile && ytDlpScript.length() > 0L &&
            isValidLibEntry(ffAvCodec61) &&
            isValidLibEntry(ffAvDevice61) &&
            isValidLibEntry(ffAvFormat61) &&
            isValidLibEntry(ffAvFilter10)
    }

    /** Lists the exact missing runtime prerequisites so diagnostics never report a misleading static message. */
    internal fun diagnoseMissingPrerequisites(packagesRoot: File, ytDlpScript: File): List<String> {
        val missing = ArrayList<String>()
        val pyLibDir = File(packagesRoot, "python/usr/lib")
        val ffLibDir = File(packagesRoot, "ffmpeg/usr/lib")
        if (!isValidLibEntry(File(pyLibDir, "libz.so.1"))) missing.add("python/libz.so.1")
        if (!isValidLibEntry(File(pyLibDir, "libz.so"))) missing.add("python/libz.so")
        if (!ytDlpScript.isFile || ytDlpScript.length() <= 0L) missing.add("yt-dlp")
        for (soname in listOf("libavcodec.so.61", "libavdevice.so.61", "libavformat.so.61", "libavfilter.so.10")) {
            if (!isValidLibEntry(File(ffLibDir, soname))) missing.add("ffmpeg/$soname")
        }
        return missing
    }

    /** Returns true when all strict yt-dlp + FFmpeg runtime prerequisites are present. */
    internal fun isRuntimeReady(context: Context): Boolean =
        evaluateRuntimeReadiness(packagesRootDir(context), ytDlpScriptFile(context))

    /** Returns true when `libpython.zip.so` shared libraries, `zlib` (`libz.so` + `libz.so.1`), and `yt-dlp` exist. */
    private fun hasExtractedPythonAndYtDlp(context: Context): Boolean {
        val pyLibDir = File(packagesRootDir(context), "python/usr/lib")
        val ytDlpScript = ytDlpScriptFile(context)
        return pyLibDir.isDirectory &&
            hasHealthyPythonZlib(context) &&
            ytDlpScript.isFile &&
            ytDlpScript.length() > 0L
    }

    /** Checks `packages/python/usr/lib` strictly for both `libz.so.1` and `libz.so` resolving to >4 KB files. */
    internal fun hasHealthyPythonZlib(context: Context): Boolean {
        val pyLibDir = File(packagesRootDir(context), "python/usr/lib")
        return isValidLibEntry(File(pyLibDir, "libz.so.1")) &&
            isValidLibEntry(File(pyLibDir, "libz.so"))
    }

    internal fun hasZlibInDirectory(root: File, maxDepth: Int = 4): Boolean {
        if (!root.isDirectory || maxDepth < 0) return false
        val entries = root.listFiles() ?: return false
        for (entry in entries) {
            if (entry.isFile) {
                val n = entry.name.lowercase(Locale.ROOT)
                if ((n.startsWith("libz.so") || (n.startsWith("zlib") && n.contains(".so"))) && entry.length() > 4_096L) {
                    return true
                }
            } else if (entry.isDirectory && maxDepth > 0 && hasZlibInDirectory(entry, maxDepth - 1)) {
                return true
            }
        }
        return false
    }

    internal fun isPythonZlibError(errMessage: String?): Boolean {
        val msg = errMessage.orEmpty().lowercase(Locale.ROOT)
        return msg.contains("zlib not found") ||
            msg.contains("no module named 'zlib'") ||
            msg.contains("can't decompress data; zlib") ||
            msg.contains("zipimport.zipimporterror") ||
            msg.contains("libz.so")
    }

    private fun isSymbolicLinkCompat(file: File): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Files.isSymbolicLink(file.toPath())
            } else {
                val stat = Os.lstat(file.absolutePath)
                (stat.st_mode and 0xF000) == 0xA000 // S_IFLNK
            }
        } catch (_: Throwable) {
            false
        }
    }

    private val VERSIONED_SO_REGEX = Regex("^(lib[^/]+\\.so)\\.(\\d+)\\.([\\d.]+)$")

    /** Compares dotted numeric versions (e.g. `61.19.101` vs `61.7.100`). */
    private fun compareNumericVersionSuffix(a: String, b: String): Int {
        val pa = a.split('.').mapNotNull { it.toIntOrNull() }
        val pb = b.split('.').mapNotNull { it.toIntOrNull() }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /**
     * ZIP-metadata-independent self-healing for `.so` symlinks inside a `usr/lib` directory.
     * - Pass A: Detects small (1..512 B) plain-text symlink stubs left by non-POSIX unzip tools
     *   (e.g. `libavdevice.so.61` containing `"libavdevice.so.61.3.100"`) and replaces them with
     *   real POSIX symlinks (falling back to copying the resolved ELF file if `Os.symlink` fails).
     * - Pass B: Scans every real versioned ELF file (`libfoo.so.<MAJOR>.<MINOR>...`) and ensures
     *   both `libfoo.so.<MAJOR>` and `libfoo.so` exist and resolve to a valid ELF binary.
     * Returns the count of links/copies repaired.
     */
    internal fun repairAllSonameLinksInDir(libDir: File): Int {
        if (!libDir.isDirectory) return 0
        var repaired = 0
        val requiredSet = REQUIRED_FFMPEG_SONAMES.toHashSet()

        // Pass A: heal plain-text symlink stubs (2 rounds for multi-hop chains like .so -> .so.1 -> .so.1.3.1)
        for (round in 0 until 2) {
            val files = libDir.listFiles() ?: break
            val stubTargets = LinkedHashMap<String, String>()
            for (f in files) {
                if (isSymbolicLinkCompat(f) || !f.isFile) continue
                val len = f.length()
                if (len !in 1L..512L) continue
                if (!f.name.contains(".so")) continue
                val txt = try {
                    f.readText(Charsets.UTF_8).trim()
                } catch (_: Throwable) {
                    continue
                }
                if (txt.isEmpty() || txt.contains('\n') || txt.contains('\r') || txt.contains('\u0000')) continue
                if (txt.contains('/') || txt.contains('\\') || txt == "." || txt == "..") continue
                val targetFile = File(libDir, txt)
                if (targetFile.exists() || isSymbolicLinkCompat(targetFile)) {
                    stubTargets[f.name] = txt
                }
            }
            if (stubTargets.isEmpty()) break
            var roundRepaired = 0
            for ((stubName, targetName) in stubTargets) {
                val linkFile = File(libDir, stubName)
                if (ensureSingleSymlinkOrCopy(linkFile, targetName, stubTargets, libDir)) {
                    repaired++
                    roundRepaired++
                }
            }
            if (roundRepaired == 0) break
        }

        // Pass B: dynamically pair every real versioned ELF file with its major DT_SONAME (.so.<MAJOR>) and base (.so)
        val entries = libDir.listFiles() ?: return repaired
        val bestByMajor = LinkedHashMap<Pair<String, String>, Pair<String, File>>()
        for (f in entries) {
            if (!f.isFile || isSymbolicLinkCompat(f)) continue
            val match = VERSIONED_SO_REGEX.matchEntire(f.name) ?: continue
            if (!isValidElfLibrary(f)) continue
            try { f.setReadable(true, false) } catch (_: Throwable) {}
            val base = match.groupValues[1]
            val major = match.groupValues[2]
            val fullSuffix = "$major.${match.groupValues[3]}"
            val key = base to major
            val existing = bestByMajor[key]
            if (existing == null ||
                compareNumericVersionSuffix(fullSuffix, existing.first) > 0 ||
                (compareNumericVersionSuffix(fullSuffix, existing.first) == 0 && f.length() > existing.second.length())
            ) {
                bestByMajor[key] = fullSuffix to f
            }
        }

        for ((key, value) in bestByMajor) {
            val (base, major) = key
            val realFile = value.second
            val majorName = "$base.$major"
            val majorLink = File(libDir, majorName)
            if (!isValidElfLibrary(majorLink)) {
                if (ensureSingleSymlinkOrCopy(majorLink, realFile.name, emptyMap(), libDir)) {
                    repaired++
                }
            }
            // Ensure unversioned base name (e.g. libz.so). Prefer symlink always; only force copy fallback
            // for libz.so or required SONAME families to avoid duplicating large optional libs on no-symlink FS.
            val baseLink = File(libDir, base)
            if (!isValidElfLibrary(baseLink)) {
                val forceCopyAllowed = base == "libz.so" || requiredSet.contains(majorName)
                if (forceCopyAllowed) {
                    if (ensureSingleSymlinkOrCopy(baseLink, majorName, emptyMap(), libDir)) {
                        repaired++
                    }
                } else {
                    try {
                        if (baseLink.exists() || isSymbolicLinkCompat(baseLink)) baseLink.delete()
                        Os.symlink(majorName, baseLink.absolutePath)
                        if (isValidElfLibrary(baseLink)) repaired++
                    } catch (_: Throwable) {
                        // Leave optional unversioned link absent if filesystem rejects symlinks.
                    }
                }
            }
        }

        if (repaired > 0) {
            Log.i(TAG, "SONAME self-heal repaired $repaired ELF link(s) in ${libDir.absolutePath}")
            resetBundledLibCache()
        }
        return repaired
    }

    /** Finds the best matching real versioned ELF file for a required major SONAME (e.g. `libavdevice.so.61` or `libmp3lame.so.0 -> libmp3lame.so`). */
    internal fun findBestTargetForSoname(libDir: File, soname: String): String? {
        val exact = File(libDir, soname)
        if (exact.isFile && !isSymbolicLinkCompat(exact) && isValidElfLibrary(exact)) {
            return exact.name
        }
        val prefix = "$soname."
        val candidates = libDir.listFiles()
            ?.filter { it.isFile && !isSymbolicLinkCompat(it) && it.name.startsWith(prefix) && isValidElfLibrary(it) }
            .orEmpty()
        if (candidates.isNotEmpty()) {
            return candidates.maxWithOrNull(
                compareBy<File>(
                    { compareNumericVersionSuffix(it.name.removePrefix(prefix), "0") },
                    { it.length() }
                )
            )?.name
        }
        // Handle reverse symlinks shipped inside youtubedl-android's libffmpeg.zip.so
        // (e.g. `libmp3lame.so.0 -> libmp3lame.so`, `libOpenCL.so.1 -> libOpenCL.so`)
        val soIdx = soname.indexOf(".so.")
        if (soIdx > 0) {
            val baseName = soname.substring(0, soIdx + 3)
            val baseFile = File(libDir, baseName)
            if (baseFile.isFile && !isSymbolicLinkCompat(baseFile) && isValidElfLibrary(baseFile)) {
                return baseFile.name
            }
        }
        return null
    }

    /**
     * Verifies critical POSIX symlinks extracted from `libpython.zip.so` and `libffmpeg.zip.so`
     * (TBS-INFRA-YTDLP-001 §1.5). Runs ZIP-metadata-independent SONAME self-healing first,
     * then verifies EVERY required SONAME (all 10 FFmpeg ELF libs + `libz.so` for both runtimes).
     * Never reports success if a required library path cannot resolve to a valid ELF binary.
     */
    internal fun verifyAndRepairRequiredSymlinks(
        packagesRoot: File,
        checkPython: Boolean = true,
        checkFfmpeg: Boolean = true
    ): Boolean {
        val pyLib = File(packagesRoot, "python/usr/lib")
        val ffLib = File(packagesRoot, "ffmpeg/usr/lib")

        var mutated = false
        if (checkPython && pyLib.isDirectory) {
            if (repairAllSonameLinksInDir(pyLib) > 0) mutated = true
        }
        if (checkFfmpeg && ffLib.isDirectory) {
            if (repairAllSonameLinksInDir(ffLib) > 0) mutated = true
        }

        val specs = ArrayList<Triple<File, String, String>>()
        if (checkPython && pyLib.isDirectory) {
            val pyZTarget = findBestTargetForSoname(pyLib, "libz.so.1") ?: "libz.so.1.3.1"
            specs.add(Triple(pyLib, "libz.so.1", pyZTarget))
            specs.add(Triple(pyLib, "libz.so", pyZTarget))
        }
        if (checkFfmpeg && ffLib.isDirectory) {
            for (soname in REQUIRED_FFMPEG_SONAMES) {
                val target = findBestTargetForSoname(ffLib, soname) ?: soname
                specs.add(Triple(ffLib, soname, target))
            }
            val ffZTarget = findBestTargetForSoname(ffLib, "libz.so.1") ?: "libz.so.1.3.1"
            specs.add(Triple(ffLib, "libz.so", ffZTarget))
        }
        if (specs.isEmpty()) return false

        var allOk = true
        for ((dir, linkName, targetName) in specs) {
            val linkFile = File(dir, linkName)
            val isSym = isSymbolicLinkCompat(linkFile)
            val resolvesHealthy = isValidElfLibrary(linkFile)
            if (resolvesHealthy && (isSym || linkFile.isFile)) {
                continue
            }
            val targetFile = File(dir, targetName)
            if (!isValidElfLibrary(targetFile)) {
                Log.e(
                    TAG,
                    "Symlink target missing: path=${linkFile.absolutePath}, expected target=$targetName, actual=missing_or_corrupt"
                )
                allOk = false
                continue
            }
            if (ensureSingleSymlinkOrCopy(linkFile, targetName, emptyMap(), dir)) {
                mutated = true
                Log.i(TAG, "Recreated required ELF link ${linkFile.absolutePath} -> $targetName")
            } else {
                allOk = false
            }
        }
        if (mutated) {
            resetBundledLibCache()
        }
        return allOk
    }

    /**
     * Resolves a relative POSIX symlink chain (up to 8 hops, e.g. `libformw.so -> libformw.so.6 -> libformw.so.6.5`)
     * to a concrete non-symlink regular file on disk, or null if broken/cyclic.
     */
    private fun resolveSymlinkTargetFile(
        linkParent: File,
        initialTarget: String,
        symlinkMap: Map<String, String> = emptyMap(),
        targetRoot: File? = null
    ): File? {
        var currentDir = linkParent
        var currentTarget = initialTarget.trim()
        val seen = HashSet<String>()
        for (hop in 0 until 8) {
            if (currentTarget.isEmpty() || !seen.add("${currentDir.absolutePath}/$currentTarget")) return null
            val candidate = if (currentTarget.startsWith("/")) File(currentTarget) else File(currentDir, currentTarget)
            val normKey = if (targetRoot != null) {
                try {
                    val rootP = targetRoot.canonicalPath.trimEnd('/') + "/"
                    val candP = candidate.canonicalPath
                    if (candP.startsWith(rootP)) candP.removePrefix(rootP) else ""
                } catch (_: Throwable) {
                    ""
                }
            } else {
                ""
            }
            val chained = if (normKey.isNotEmpty()) symlinkMap[normKey] else null
            if (chained != null) {
                currentDir = candidate.parentFile ?: currentDir
                currentTarget = chained
                continue
            }
            if (candidate.isFile && !isSymbolicLinkCompat(candidate) && candidate.length() > 0L) {
                return candidate
            }
            if (isSymbolicLinkCompat(candidate)) {
                val nextTarget = try { Os.readlink(candidate.absolutePath) } catch (_: Throwable) { null } ?: return null
                currentDir = candidate.parentFile ?: currentDir
                currentTarget = nextTarget
                continue
            }
            return null
        }
        return null
    }

    /** Creates or repairs a single POSIX symlink, falling back to copying the resolved real target file on failure. */
    private fun ensureSingleSymlinkOrCopy(
        linkFile: File,
        targetName: String,
        symlinkMap: Map<String, String> = emptyMap(),
        targetRoot: File? = null
    ): Boolean {
        val cleanTarget = targetName.trim()
        if (cleanTarget.isEmpty()) return false
        val parent = linkFile.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false

        val isSym = isSymbolicLinkCompat(linkFile)
        val healthy = if (linkFile.name.contains(".so")) isValidElfLibrary(linkFile) else (linkFile.exists() && linkFile.length() > 0L)
        if (healthy && (isSym || (linkFile.isFile && linkFile.length() > 4_096L))) {
            return true
        }
        // Try creating real POSIX symlink first (saves ~40 MB of duplicate storage)
        try {
            if (linkFile.exists() || isSym) linkFile.delete()
            Os.symlink(cleanTarget, linkFile.absolutePath)
            val afterOk = if (linkFile.name.contains(".so")) isValidElfLibrary(linkFile) else (linkFile.exists() && linkFile.length() > 0L)
            if (afterOk) return true
        } catch (e: Throwable) {
            val warnKey = "${parent.name}/${linkFile.name}"
            if (symlinkFallbackWarned.add(warnKey)) {
                Log.w(TAG, "Os.symlink failed for ${linkFile.absolutePath} -> $cleanTarget (${e.message}); copying real target")
            }
        }
        // Fallback: copy the concrete resolved target file (100% reliable on Android 7.x / restricted filesystems)
        val resolved = resolveSymlinkTargetFile(parent, cleanTarget, symlinkMap, targetRoot) ?: return false
        return try {
            if (linkFile.exists() || isSymbolicLinkCompat(linkFile)) linkFile.delete()
            resolved.copyTo(linkFile, overwrite = true)
            linkFile.setReadable(true, false)
            if (linkFile.name.contains(".so")) isValidElfLibrary(linkFile) else (linkFile.exists() && linkFile.length() > 0L)
        } catch (copyErr: Throwable) {
            Log.e(TAG, "Copy fallback failed for ${linkFile.absolutePath} <- ${resolved.absolutePath}: ${copyErr.message}")
            false
        }
    }

    /**
     * Pure-Kotlin ZIP Central Directory parser returning POSIX `st_mode` bits (`externalFileAttributes >> 16`)
     * supporting standard ZIP32 and ZIP64 End of Central Directory records, as well as POSIX symlink bits
     * preserved even when `versionMadeBy` host OS differs from 3.
     */
    private fun readZipUnixModes(zipFile: File): Map<String, Int> {
        val modes = HashMap<String, Int>(256)
        RandomAccessFile(zipFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen < 22L) return modes
            val searchLen = minOf(fileLen, 65_557L).toInt()
            val tailOffset = fileLen - searchLen
            val tail = ByteArray(searchLen)
            raf.seek(tailOffset)
            raf.readFully(tail)
            var eocdIdx = -1
            for (i in searchLen - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() &&
                    tail[i + 1] == 0x4B.toByte() &&
                    tail[i + 2] == 0x05.toByte() &&
                    tail[i + 3] == 0x06.toByte()
                ) {
                    eocdIdx = i
                    break
                }
            }
            if (eocdIdx < 0) return modes
            val eocdBuf = ByteBuffer.wrap(tail, eocdIdx, searchLen - eocdIdx).order(ByteOrder.LITTLE_ENDIAN)
            val totalEntries = eocdBuf.getShort(10).toInt() and 0xFFFF
            var cdSize = eocdBuf.getInt(12).toLong() and 0xFFFF_FFFFL
            var cdOffset = eocdBuf.getInt(16).toLong() and 0xFFFF_FFFFL

            // Handle ZIP64 archives gracefully
            if (totalEntries == 0xFFFF || cdOffset == 0xFFFF_FFFFL || cdSize == 0xFFFF_FFFFL) {
                val locOffset = tailOffset + eocdIdx - 20L
                if (locOffset >= 0L) {
                    val locBytes = ByteArray(20)
                    raf.seek(locOffset)
                    raf.readFully(locBytes)
                    val locBuf = ByteBuffer.wrap(locBytes).order(ByteOrder.LITTLE_ENDIAN)
                    if (locBuf.getInt(0) == 0x07064b50) {
                        val zip64EocdOffset = locBuf.getLong(8)
                        if (zip64EocdOffset in 0L..(fileLen - 56L)) {
                            val z64 = ByteArray(56)
                            raf.seek(zip64EocdOffset)
                            raf.readFully(z64)
                            val z64Buf = ByteBuffer.wrap(z64).order(ByteOrder.LITTLE_ENDIAN)
                            if (z64Buf.getInt(0) == 0x06064b50) {
                                cdSize = z64Buf.getLong(40)
                                cdOffset = z64Buf.getLong(48)
                            }
                        }
                    }
                }
            }
            if (cdSize <= 0L || cdSize > 64L * 1024L * 1024L || cdOffset < 0L || cdOffset + cdSize > fileLen) return modes

            val cdBytes = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cdBytes)
            val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 0
            while (pos + 46 <= cdBuf.limit()) {
                if (cdBuf.getInt(pos) != 0x02014b50) break
                val versionMadeBy = cdBuf.getShort(pos + 4).toInt() and 0xFFFF
                val hostOs = versionMadeBy ushr 8
                val fileNameLen = cdBuf.getShort(pos + 28).toInt() and 0xFFFF
                val extraLen = cdBuf.getShort(pos + 30).toInt() and 0xFFFF
                val commentLen = cdBuf.getShort(pos + 32).toInt() and 0xFFFF
                val externalAttr = cdBuf.getInt(pos + 38)
                val nameStart = pos + 46
                val nextPos = nameStart + fileNameLen + extraLen + commentLen
                if (nextPos > cdBuf.limit()) break
                if (fileNameLen > 0) {
                    val unixMode = (externalAttr ushr 16) and 0xFFFF
                    val isUnixOrSymlink = hostOs == 3 || (unixMode and 0xF000) == 0xA000
                    if (isUnixOrSymlink && unixMode != 0) {
                        val name = String(cdBytes, nameStart, fileNameLen, Charsets.UTF_8)
                        modes[name] = unixMode
                    }
                }
                pos = nextPos
            }
        }
        return modes
    }

    /**
     * Manifest-driven in-place symlink repair reading EVERY POSIX symlink entry straight from
     * `libffmpeg.zip.so` (all 55) or `libpython.zip.so` (all 49), PLUS running ZIP-metadata-independent
     * `repairAllSonameLinksInDir` on `targetDir/usr/lib` so plain-text stubs are healed even if
     * archive POSIX attributes were stripped.
     */
    internal fun verifyAndRepairZipSymlinksFromArchive(zipFile: File, targetDir: File): Boolean {
        if (!zipFile.isFile || !targetDir.isDirectory) return false
        return try {
            val unixModes = readZipUnixModes(zipFile)
            val symlinkNames = unixModes.filterValues { (it and 0xF000) == 0xA000 }.keys
            var allOk = true
            var repaired = 0
            if (symlinkNames.isNotEmpty()) {
                val canonicalRoot = targetDir.canonicalPath.trimEnd('/') + "/"
                val symlinkEntries = LinkedHashMap<String, String>(symlinkNames.size)
                ZipFile(zipFile).use { zf ->
                    for (name in symlinkNames) {
                        val entry = zf.getEntry(name) ?: continue
                        val target = zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8).trim() }
                        if (target.isNotEmpty()) {
                            symlinkEntries[name] = target
                        }
                    }
                }
                if (symlinkEntries.isNotEmpty()) {
                    // 2 rounds so chained symlinks (e.g. libformw.so -> .6 -> .6.5) always resolve cleanly
                    for (pass in 0 until 2) {
                        var passOk = true
                        for ((relName, target) in symlinkEntries) {
                            val linkFile = File(targetDir, relName)
                            val parentCanonical = linkFile.parentFile?.canonicalPath?.trimEnd('/')?.plus("/") ?: continue
                            if (!parentCanonical.startsWith(canonicalRoot) && parentCanonical != canonicalRoot) continue
                            val wasOk = (if (linkFile.name.contains(".so")) isValidElfLibrary(linkFile) else (linkFile.exists() && linkFile.length() > 0L)) &&
                                (isSymbolicLinkCompat(linkFile) || linkFile.length() > 4_096L)
                            if (wasOk) continue
                            val ok = ensureSingleSymlinkOrCopy(linkFile, target, symlinkEntries, targetDir)
                            if (ok) repaired++ else passOk = false
                        }
                        allOk = passOk
                        if (allOk) break
                    }
                }
            }
            // Always run metadata-independent SONAME self-healing on usr/lib as well
            val usrLibDir = File(targetDir, "usr/lib")
            if (usrLibDir.isDirectory) {
                repaired += repairAllSonameLinksInDir(usrLibDir)
            }
            if (repaired > 0) {
                Log.i(TAG, "Repaired $repaired POSIX symlink(s)/SONAME link(s) from ${zipFile.name} into ${targetDir.name}")
                resetBundledLibCache()
            }
            allOk
        } catch (t: Throwable) {
            Log.w(TAG, "Archive symlink manifest check failed for ${zipFile.name}: ${t.message}")
            false
        }
    }

    /**
     * Bulletproof two-pass POSIX-symlink ZIP extractor fixing the upstream `ZipUtils.unzip` bug
     * (which invokes `Os.symlink` without calling `parentFile.mkdirs()` first and breaks when entries
     * arrive before their directories or targets).
     * - Pass 1: Extract all directories & regular files first via `java.util.zip.ZipFile`.
     * - Pass 2: Materialize all POSIX symlinks from Central Directory modes (with multi-hop copy fallback).
     * - Pass 3: Run metadata-independent `repairAllSonameLinksInDir` on `targetDir/usr/lib`.
     */
    private fun unzipPreservingSymlinks(zipFile: File, targetDir: File) {
        val canonicalRoot = targetDir.canonicalPath.trimEnd('/') + "/"
        val unixModes = readZipUnixModes(zipFile)
        val symlinkEntries = LinkedHashMap<String, String>()
        val buf = ByteArray(65_536)

        ZipFile(zipFile).use { zf ->
            // Pass 1: directories & regular files
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name ?: continue
                val outFile = File(targetDir, name)
                if (!outFile.canonicalPath.startsWith(canonicalRoot)) continue
                val unixMode = unixModes[name] ?: 0
                val isUnixSymlink = (unixMode and 0xF000) == 0xA000
                when {
                    entry.isDirectory -> outFile.mkdirs()
                    isUnixSymlink -> {
                        val target = zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8).trim() }
                        if (target.isNotEmpty()) symlinkEntries[name] = target
                    }
                    else -> {
                        outFile.parentFile?.mkdirs()
                        if (isSymbolicLinkCompat(outFile)) outFile.delete()
                        zf.getInputStream(entry).use { input ->
                            outFile.outputStream().use { out ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        try { outFile.setReadable(true, false) } catch (_: Throwable) {}
                        if ((unixMode and 0b001_000_000) != 0) {
                            try { outFile.setExecutable(true, false) } catch (_: Throwable) {}
                        }
                    }
                }
            }
        }

        // Pass 2: materialize ALL POSIX symlinks (2 rounds for chained symlinks like libformw.so -> .6 -> .6.5)
        for (round in 0 until 2) {
            var remaining = 0
            for ((relName, target) in symlinkEntries) {
                val linkFile = File(targetDir, relName)
                if (!linkFile.canonicalPath.startsWith(canonicalRoot)) continue
                val ok = ensureSingleSymlinkOrCopy(linkFile, target, symlinkEntries, targetDir)
                if (!ok) remaining++
            }
            if (remaining == 0) break
        }

        // Pass 3: guarantee every versioned ELF library & plain-text stub has valid SONAME links
        val usrLib = File(targetDir, "usr/lib")
        if (usrLib.isDirectory) {
            repairAllSonameLinksInDir(usrLib)
        }
    }

    @Synchronized
    internal fun repairPythonIfNeeded(context: Context, forceFullReextract: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val pyZip = nativeDir?.let { File(it, "libpython.zip.so") }
        val pyDir = File(packagesRootDir(appCtx), "python")

        if (!forceFullReextract && pyZip != null && pyZip.isFile && pyDir.isDirectory) {
            verifyAndRepairZipSymlinksFromArchive(pyZip, pyDir)
            val pySymlinksOk = verifyAndRepairRequiredSymlinks(packagesRootDir(appCtx), checkPython = true, checkFfmpeg = false)
            if (pySymlinksOk && hasHealthyPythonZlib(appCtx) && hasCppSharedLib(appCtx)) {
                return true
            }
        }
        if (pyZip == null || !pyZip.isFile || pyZip.length() < 1024L) {
            lastInitError = "libpython.zip.so missing from nativeLibraryDir"
            Log.e(TAG, "Python repair failed: path=${pyZip?.absolutePath}, expected=>=1024B, actual=missing")
            return false
        }
        return try {
            deleteRecursivelyQuiet(pyDir)
            pyDir.mkdirs()
            unzipPreservingSymlinks(pyZip, pyDir)
            val linksHealthy = verifyAndRepairRequiredSymlinks(packagesRootDir(appCtx), checkPython = true, checkFfmpeg = false)
            ensureCppSharedLib(appCtx)
            resetBundledLibCache()
            val ok = linksHealthy && hasHealthyPythonZlib(appCtx)
            if (ok) {
                Log.i(TAG, "Python runtime + zlib + all symlinks repaired cleanly from libpython.zip.so")
                lastInitError = null
                isYtDlpReady = isRuntimeReady(appCtx)
            } else {
                lastInitError = "Python zlib library or symlinks missing after re-extraction"
                Log.e(TAG, "Python repair verification failed: $lastInitError")
                isYtDlpReady = false
            }
            ok
        } catch (e: Exception) {
            lastInitError = "Python repair failed: ${e.message ?: e.javaClass.simpleName}"
            Log.e(TAG, lastInitError.orEmpty())
            isYtDlpReady = false
            false
        }
    }

    private fun deleteRecursivelyQuiet(target: File) {
        try {
            if (target.isDirectory) {
                target.listFiles()?.forEach { deleteRecursivelyQuiet(it) }
            }
            target.delete()
        } catch (_: Exception) {}
    }

    /**
     * Ensures `libc++_shared.so` is present in `packages/ffmpeg/usr/lib/libc++_shared.so` (TBS-INFRA-YTDLP-001 §1.2).
     * Prefers copying from `nativeLibraryDir/libc++_shared.so` (packaged via `jniLibs`), then falls back to
     * `packages/python/usr/lib/libc++_shared.so` or extracting from `libpython.zip.so`. Invalidates
     * `cachedBundledLibPaths` whenever the library directory is mutated.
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
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val nativeCpp = nativeDir?.let { File(it, "libc++_shared.so") }
        if (nativeCpp != null && nativeCpp.isFile && nativeCpp.length() > 16_384L) {
            return try {
                ffLibDir.mkdirs()
                nativeCpp.copyTo(ffCpp, overwrite = true)
                resetBundledLibCache()
                val ok = ffCpp.isFile && ffCpp.length() > 16_384L
                if (ok) Log.i(TAG, "Copied libc++_shared.so from nativeLibraryDir into ${ffCpp.absolutePath}")
                ok
            } catch (e: Exception) {
                Log.w(TAG, "Copy libc++_shared.so from nativeLibraryDir failed: ${e.message}")
                false
            }
        }
        if (pyCpp.isFile && pyCpp.length() > 16_384L) {
            return try {
                ffLibDir.mkdirs()
                pyCpp.copyTo(ffCpp, overwrite = true)
                resetBundledLibCache()
                ffCpp.isFile && ffCpp.length() > 16_384L
            } catch (e: Exception) {
                Log.w(TAG, "Copy libc++_shared.so to ffmpeg lib dir failed: ${e.message}")
                true // Still present in python/usr/lib which is on LD_LIBRARY_PATH
            }
        }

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
                        resetBundledLibCache()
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
     * Overwrites the 5 WebP codec libraries in `packages/ffmpeg/usr/lib/` with 16 KB-aligned builds from
     * `nativeLibraryDir` whenever packaged under `app/src/main/jniLibs/<abi>/` (TBS-INFRA-YTDLP-001 §1.3).
     * Invalidates `cachedBundledLibPaths` if any file is overwritten.
     */
    @Synchronized
    internal fun applyWebpOverridesFromNativeDir(context: Context): Int {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) } ?: return 0
        val ffLibDir = File(packagesRootDir(appCtx), "ffmpeg/usr/lib")
        if (!ffLibDir.isDirectory) return 0
        var copied = 0
        for (libName in WEBP_OVERRIDE_LIBS) {
            val src = File(nativeDir, libName)
            if (!src.isFile || src.length() <= 4_096L) continue
            val dst = File(ffLibDir, libName)
            if (dst.isFile && dst.length() == src.length()) continue
            try {
                src.copyTo(dst, overwrite = true)
                copied++
                Log.i(TAG, "Applied 16 KB WebP override: ${src.absolutePath} -> ${dst.absolutePath}")
            } catch (e: Exception) {
                Log.w(TAG, "Failed applying WebP override $libName: ${e.message}")
            }
        }
        if (copied > 0) {
            resetBundledLibCache()
        }
        return copied
    }

    /**
     * Repairs a missing or partial `packages/ffmpeg/usr/lib` extraction by unzipping `nativeLibraryDir/libffmpeg.zip.so`
     * with `youtubedl_common`'s `ZipUtils.unzip` (preserving POSIX `.so` symlinks), verifying required symlinks,
     * applying any 16 KB WebP overrides, and ensuring `libc++_shared.so` is present.
     */
    @Synchronized
    fun repairFfmpegIfNeeded(context: Context, forceFullReextract: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val zipLib = nativeDir?.let { File(it, "libffmpeg.zip.so") }
        val ffmpegDir = File(packagesRootDir(appCtx), "ffmpeg")

        // Step 1: fast in-place manifest repair of ALL 55 POSIX symlinks in libffmpeg.zip.so (~20ms)
        if (!forceFullReextract && zipLib != null && zipLib.isFile && ffmpegDir.isDirectory) {
            verifyAndRepairZipSymlinksFromArchive(zipLib, ffmpegDir)
            val ffSymlinksOk = verifyAndRepairRequiredSymlinks(packagesRootDir(appCtx), checkPython = false, checkFfmpeg = true)
            ensureCppSharedLib(appCtx)
            applyWebpOverridesFromNativeDir(appCtx)
            if (ffSymlinksOk && hasExtractedFfmpegLibs(appCtx) && hasCppSharedLib(appCtx) && findBundledFfmpegBinary(appCtx) != null) {
                refreshCachedBinaryFlags(appCtx)
                lastFfmpegError = null
                isFfmpegReady = true
                isYtDlpReady = isRuntimeReady(appCtx)
                return true
            }
        }

        if (zipLib == null || !zipLib.isFile || zipLib.length() < 1024L) {
            lastFfmpegError = "libffmpeg.zip.so missing from nativeLibraryDir (${nativeDir?.absolutePath ?: "null"})"
            Log.e(TAG, lastFfmpegError.orEmpty())
            return false
        }

        // Step 2: full clean two-pass extraction with POSIX symlink preservation + copy fallback
        return try {
            deleteRecursivelyQuiet(ffmpegDir)
            ffmpegDir.mkdirs()
            unzipPreservingSymlinks(zipLib, ffmpegDir)
            verifyAndRepairZipSymlinksFromArchive(zipLib, ffmpegDir)
            val linksHealthy = verifyAndRepairRequiredSymlinks(packagesRootDir(appCtx), checkPython = false, checkFfmpeg = true)
            ensureCppSharedLib(appCtx)
            applyWebpOverridesFromNativeDir(appCtx)
            refreshCachedBinaryFlags(appCtx)
            val libsHealthy = cachedFfmpegLibsOk
            val cppHealthy = cachedCppOk
            val ok = linksHealthy && libsHealthy && cppHealthy
            if (ok) {
                lastFfmpegError = null
                isFfmpegReady = cachedFfmpegBinPath.isNotEmpty()
                isFfmpegVerified = false
                isYtDlpReady = isRuntimeReady(appCtx)
            } else {
                val ffLibDir = File(ffmpegDir, "usr/lib")
                val missing = REQUIRED_FFMPEG_SONAMES.filter { !isValidElfLibrary(File(ffLibDir, it)) }
                val libCount = ffLibDir.listFiles()?.size ?: 0
                lastFfmpegError = when {
                    missing.isNotEmpty() -> "FFmpeg missing ELF libs after repair ($libCount in usr/lib): ${missing.joinToString(", ")}"
                    !linksHealthy -> "FFmpeg required symlinks missing or corrupted after extraction"
                    else -> "libc++_shared.so missing for FFmpeg dynamic linker"
                }
                Log.e(TAG, lastFfmpegError.orEmpty())
            }
            ok
        } catch (e: Exception) {
            lastFfmpegError = "FFmpeg repair failed: ${e.message ?: e.javaClass.simpleName}"
            Log.e(TAG, lastFfmpegError.orEmpty())
            false
        }
    }

    private fun runSingleFfmpegVersionProbe(context: Context, bin: File, timeoutMs: Long): Pair<Boolean, String> {
        resetBundledLibCache()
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
                        if (outText.length < 1400) outText.append(buf, 0, n)
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        waitForProcessWithTimeout(proc, timeoutMs, "FFmpeg -version probe")
        try { reader.join(500L) } catch (_: InterruptedException) {}
        val rawOut = outText.toString()
        val ok = proc.exitValue() == 0 && rawOut.contains("ffmpeg version", ignoreCase = true)
        return ok to if (ok) rawOut else "exit=${proc.exitValue()} ${rawOut.trim().take(240)}"
    }

    /**
     * Runs a quick `libffmpeg.so -version` probe to confirm dynamic linking succeeds on this device.
     * Automatically self-heals broken POSIX symlinks (e.g. `libavdevice.so.61 not found`, `exit=134`)
     * and retries once after full two-pass re-extraction if needed.
     */
    @Synchronized
    internal fun verifyFfmpegExecutable(
        context: Context,
        force: Boolean = false,
        timeoutMs: Long = TIMEOUT_PROBE_MS
    ): Boolean {
        if (isFfmpegVerified && !force) return true
        val bin = findBundledFfmpegBinary(context) ?: return false
        if (!hasExtractedFfmpegLibs(context)) {
            repairFfmpegIfNeeded(context, forceFullReextract = false)
        }
        ensureCppSharedLib(context)
        applyWebpOverridesFromNativeDir(context)
        return try {
            var (ok, detail) = runSingleFfmpegVersionProbe(context, bin, timeoutMs)
            // Auto-heal dynamic linker crashes (missing libavdevice.so.61, stub symlinks, exit=134) automatically
            if (!ok && (detail.contains("CANNOT LINK", ignoreCase = true) ||
                    detail.contains("not found", ignoreCase = true) ||
                    detail.contains("exit=134") ||
                    detail.contains("exit=127"))
            ) {
                Log.w(TAG, "FFmpeg probe failed ($detail); running full two-pass symlink repair and retrying…")
                if (repairFfmpegIfNeeded(context, forceFullReextract = true)) {
                    resetBundledLibCache()
                    val retry = runSingleFfmpegVersionProbe(context, bin, timeoutMs)
                    ok = retry.first
                    detail = retry.second
                }
            }
            if (ok) {
                val firstLine = detail.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                ffmpegVersion = firstLine.take(160)
                isFfmpegVerified = true
                isFfmpegReady = true
                lastFfmpegError = null
            } else {
                isFfmpegVerified = false
                isFfmpegReady = false
                lastFfmpegError = "FFmpeg probe $detail"
                Log.w(TAG, lastFfmpegError.orEmpty())
            }
            ok
        } catch (e: TimeoutException) {
            isFfmpegVerified = false
            lastFfmpegError = e.message ?: "FFmpeg self-test timed out"
            Log.w(TAG, lastFfmpegError.orEmpty())
            false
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
     * Explicit in-app updater for the bundled `yt-dlp` zipapp with clear status reporting so
     * yt-dlp can be refreshed at runtime without rebuilding the APK.
     * Defaults to [YoutubeDL.UpdateChannel._NIGHTLY] (`yt-dlp/yt-dlp-nightly-builds`).
     */
    @Synchronized
    fun updateYoutubeDL(
        context: Context,
        channel: YoutubeDL.UpdateChannel = YoutubeDL.UpdateChannel._NIGHTLY
    ): UpdateResult {
        val appCtx = context.applicationContext
        val channelName = when (channel) {
            YoutubeDL.UpdateChannel._NIGHTLY -> "nightly"
            YoutubeDL.UpdateChannel._MASTER -> "master"
            else -> "stable"
        }
        if (!ensureInitialized(appCtx)) {
            val msg = "yt-dlp not initialized (${lastInitError ?: "unavailable"})"
            lastUpdateNote = msg
            return UpdateResult(updated = false, upToDate = false, version = ytDlpVersion, message = msg)
        }
        return try {
            val prevVer = refreshYtDlpVersion(appCtx).ifBlank { "unknown" }
            val status = YoutubeDL.getInstance().updateYoutubeDL(appCtx, channel)
            val ver = refreshYtDlpVersion(appCtx).ifBlank { "latest" }
            appCtx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis())
                .apply()
            sessionUpdateAttempted.set(true)
            lastUpdateChannel = channelName
            if (status == YoutubeDL.UpdateStatus.DONE) {
                Log.i(TAG, "yt-dlp updated on $channelName channel: $prevVer -> $ver")
                val msg = "yt-dlp updated ($channelName · $prevVer -> $ver)"
                lastUpdateNote = msg
                UpdateResult(updated = true, upToDate = true, version = ver, message = msg)
            } else {
                val msg = "yt-dlp up to date ($channelName · $ver)"
                lastUpdateNote = msg
                UpdateResult(updated = false, upToDate = true, version = ver, message = msg)
            }
        } catch (e: Exception) {
            val errMsg = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "yt-dlp $channelName update failed: $errMsg")
            val ver = refreshYtDlpVersion(appCtx)
            val msg = "yt-dlp update failed ($channelName · ${errMsg.take(120)})"
            lastUpdateNote = msg
            UpdateResult(updated = false, upToDate = false, version = ver, message = msg)
        }
    }

    /**
     * Updates the pure-Python `yt-dlp` script zipapp via [updateYoutubeDL] (matching Seal & YTDLnis).
     * Defaults to NIGHTLY (`yt-dlp/yt-dlp-nightly-builds`) first, falling back to STABLE only if
     * nightly fails.
     */
    @Synchronized
    fun updateYtDlp(
        context: Context,
        preferNightly: Boolean = true,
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
        var lastFailedResult: UpdateResult? = null
        var sawUpToDateResult: UpdateResult? = null
        for ((name, channel) in channels) {
            val res = updateYoutubeDL(appCtx, channel)
            if (res.updated) return res
            if (res.upToDate) {
                sawUpToDateResult = res
                // If YouTube broke extraction on the latest stable release, escalate to nightly automatically
                if (escalateToNightlyIfUpToDate && name == "stable") {
                    Log.i(TAG, "yt-dlp stable is up to date (${res.version}) but YouTube failed; escalating to nightly channel")
                    continue
                }
                return res
            }
            lastFailedResult = res
        }
        if (sawUpToDateResult != null) {
            lastUpdateNote = sawUpToDateResult.message
            return sawUpToDateResult
        }
        return lastFailedResult ?: UpdateResult(
            updated = false,
            upToDate = false,
            version = refreshYtDlpVersion(appCtx),
            message = "yt-dlp update skipped (offline)"
        ).also { lastUpdateNote = it.message }
    }

    /** Silently refreshes `yt-dlp` nightly once per 24h (or immediately if still on stale bundled version). */
    fun autoUpdateYtDlpIfStale(context: Context) {
        val appCtx = context.applicationContext
        if (!ensureInitialized(appCtx)) return
        val ver = refreshYtDlpVersion(appCtx)
        val prefs = appCtx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        val isBundledStale = ver.isBlank() || ver.startsWith("2025.") || ver.startsWith("2024.")
        val due = isBundledStale || (System.currentTimeMillis() - lastCheck > AUTO_UPDATE_INTERVAL_MS)
        if (due && sessionUpdateAttempted.compareAndSet(false, true)) {
            updateYtDlp(appCtx, preferNightly = true)
        }
    }

    /**
     * Cold-start updater invoked on `Dispatchers.IO` before the first `YoutubeDL.execute()` in the process
     * (TBS-INFRA-YTDLP-001 §1.4). Logs previous & new version on update, logs failures at WARN, never crashes.
     */
    fun updateYtDlpOnColdStart(context: Context) {
        val appCtx = context.applicationContext
        try {
            if (!ensureInitialized(appCtx)) {
                Log.w(TAG, "Cold-start yt-dlp update skipped: runtime not initialized (${lastInitError ?: "unknown"})")
                return
            }
            if (!sessionUpdateAttempted.compareAndSet(false, true)) return
            val res = updateYtDlp(appCtx, preferNightly = true, escalateToNightlyIfUpToDate = false)
            Log.i(TAG, "Cold-start yt-dlp update check complete: ${res.message}")
        } catch (e: Throwable) {
            Log.w(TAG, "Cold-start yt-dlp update failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Full 1-tap repair + live FFmpeg link verification + yt-dlp nightly update (called from Converter UI). */
    fun runEngineUpdateAndSelfTest(context: Context, preferNightly: Boolean = true): String {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        repairPythonIfNeeded(appCtx)
        repairFfmpegIfNeeded(appCtx)
        verifyFfmpegExecutable(appCtx, force = true)
        updateYtDlp(appCtx, preferNightly = preferNightly, escalateToNightlyIfUpToDate = !preferNightly)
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
                verifyAndRepairRequiredSymlinks(packagesRootDir(appCtx), checkPython = true, checkFfmpeg = false)
                if (!hasExtractedPythonAndYtDlp(appCtx) && pythonAutoRepairAttempted.compareAndSet(false, true)) {
                    // Self-heal python libs once automatically if directory was partial or corrupt
                    repairPythonIfNeeded(appCtx)
                }
                refreshYtDlpVersion(appCtx)
            } catch (e: Exception) {
                lastInitError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "yt-dlp init unavailable in this runtime: $lastInitError")
                isYtDlpReady = false
            }
        }

        // Always initialize & verify FFmpeg independently (including libc++_shared.so + WebP overrides + symlinks)
        if (!isFfmpegReady || !hasExtractedFfmpegLibs(appCtx) || !hasCppSharedLib(appCtx)) {
            try {
                FFmpeg.getInstance().init(appCtx)
            } catch (e: Exception) {
                lastFfmpegError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "FFmpeg module init warning: $lastFfmpegError")
            }
            val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
            val pkgsRoot = packagesRootDir(appCtx)
            nativeDir?.let { nd ->
                val pyZip = File(nd, "libpython.zip.so")
                val pyDir = File(pkgsRoot, "python")
                if (pyZip.isFile && pyDir.isDirectory) {
                    verifyAndRepairZipSymlinksFromArchive(pyZip, pyDir)
                }
                val ffZip = File(nd, "libffmpeg.zip.so")
                val ffDir = File(pkgsRoot, "ffmpeg")
                if (ffZip.isFile && ffDir.isDirectory) {
                    verifyAndRepairZipSymlinksFromArchive(ffZip, ffDir)
                }
            }
            verifyAndRepairRequiredSymlinks(pkgsRoot, checkPython = true, checkFfmpeg = true)
            ensureCppSharedLib(appCtx)
            applyWebpOverridesFromNativeDir(appCtx)
            if (!hasExtractedFfmpegLibs(appCtx) || !hasCppSharedLib(appCtx)) {
                repairFfmpegIfNeeded(appCtx)
            }
            val binFile = findBundledFfmpegBinary(appCtx)
            val probeFile = findBundledFfprobeBinary(appCtx)
            val binOk = binFile != null
            val libsOk = hasExtractedFfmpegLibs(appCtx)
            val cppOk = hasCppSharedLib(appCtx)
            cachedFfmpegBinPath = binFile?.absolutePath.orEmpty()
            cachedFfprobeBinPath = probeFile?.absolutePath.orEmpty()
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

        // Strict conjunction readiness check (TBS-INFRA-YTDLP-001 §1.10) — no directory-only false positives
        isYtDlpReady = isRuntimeReady(appCtx)
        if (isYtDlpReady) {
            lastInitError = null
        } else if (lastInitError.isNullOrBlank()) {
            val missing = diagnoseMissingPrerequisites(packagesRootDir(appCtx), ytDlpScriptFile(appCtx))
            lastInitError = if (missing.isNotEmpty()) {
                "Missing: ${missing.joinToString(", ")}"
            } else {
                "Runtime prerequisites incomplete"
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
        jsRuntimeArg: String? = null,
        turboMode: Boolean = false,
        targetContainerExt: String? = null
    ): BuiltCommandSpec {
        val opts = ArrayList<Pair<String, String?>>()
        opts.add("--no-playlist" to null)
        opts.add("--no-warnings" to null)
        opts.add("--newline" to null)
        opts.add("--no-mtime" to null)
        opts.add("--socket-timeout" to "15")
        opts.add("--retries" to if (turboMode) "10" else "3")
        opts.add("--extractor-retries" to if (turboMode) "5" else "3")
        opts.add("--fragment-retries" to if (turboMode) "10" else "3")
        opts.add("--file-access-retries" to "2")
        opts.add("--retry-sleep" to "1")
        opts.add("--buffer-size" to "16K")
        opts.add("--geo-bypass" to null)
        opts.add("--no-check-formats" to null)
        if (clearCache) {
            opts.add("--rm-cache-dir" to null)
        }
        if (!relaxedFormat) {
            // Large chunks cut HTTP round trips & avoid YouTube single-stream bandwidth throttling
            opts.add("--http-chunk-size" to if (wantVideo) "10M" else "4M")
        }
        if (forceIpv4) {
            opts.add("-4" to null)
        }
        opts.add(
            "--concurrent-fragments" to when {
                turboMode -> "8"
                relaxedFormat -> "4"
                wantVideo -> "6"
                else -> "4"
            }
        )

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        if (isYouTube && enableRemoteEjs) {
            opts.add("--remote-components" to "ejs:github")
        }
        // youtubedl-android 0.19.0's YoutubeDL.executeImpl() injects --js-runtimes unconditionally;
        // omit it here so --js-runtimes is passed at most once per yt-dlp invocation.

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

        val chaptersSupported = supportsEmbeddedChapters(wantVideo, targetContainerExt)
        val formatSelector: String
        if (!wantVideo) {
            val bitrateK = when {
                quality in 64..320 -> quality
                else -> 320
            }
            formatSelector = if (relaxedFormat) {
                "bestaudio/best"
            } else {
                // Prefer the original audio track to avoid secondary dubbed or audio-description tracks
                "bestaudio[format_note*=original][ext=m4a]/bestaudio[format_note*=original]/bestaudio[ext=m4a][language_preference>=0]/bestaudio[ext=m4a]/bestaudio/best"
            }
            if (!omitFormatSelector) {
                opts.add("-f" to formatSelector)
            }
            if (allowYtDlpFfmpeg) {
                opts.add("-x" to null)
                opts.add("--audio-format" to "mp3")
                opts.add("--audio-quality" to "${bitrateK}K")
                if (!relaxedFormat || turboMode) {
                    opts.add("--embed-metadata" to null)
                }
                if (turboMode && chaptersSupported) {
                    opts.add("--add-chapters" to null)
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
                if (!relaxedFormat || turboMode) {
                    opts.add("--postprocessor-args" to "Merger+ffmpeg_o:-movflags +faststart")
                    opts.add("--embed-metadata" to null)
                }
                if (turboMode && chaptersSupported) {
                    opts.add("--add-chapters" to null)
                }
            }
        }
        opts.add("-o" to outputTemplate)
        return BuiltCommandSpec(
            deduplicateJsRuntimeOptions(opts),
            extractorArgs,
            if (omitFormatSelector) "auto" else formatSelector
        )
    }

    internal fun supportsEmbeddedChapters(wantVideo: Boolean, targetContainerExt: String?): Boolean {
        val ext = targetContainerExt?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".").orEmpty()
        return when {
            ext.isNotEmpty() -> ext in setOf("mp4", "mkv", "mov", "m4a", "mp3", "opus", "ogg", "webm", "flac")
            wantVideo -> true
            else -> true
        }
    }

    /**
     * Ensures `--js-runtimes` is emitted at most once per yt-dlp option list (keeping the first
     * non-blank entry and dropping duplicates or `--js-runtimes=...` duplicates).
     */
    internal fun deduplicateJsRuntimeOptions(options: List<Pair<String, String?>>): List<Pair<String, String?>> {
        var seenJsRuntime = false
        val deduped = ArrayList<Pair<String, String?>>(options.size)
        for (entry in options) {
            val flag = entry.first.trim()
            val isJsRuntimeFlag = flag == "--js-runtimes" || flag.startsWith("--js-runtimes=")
            if (isJsRuntimeFlag) {
                if (seenJsRuntime) continue
                seenJsRuntime = true
            }
            deduped.add(entry)
        }
        return deduped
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
            msg.contains("unsupported url") ||
            msg.contains("private video") ||
            msg.contains("members-only") ||
            msg.contains("members only") ||
            msg.contains("video unavailable") ||
            msg.contains("copyright") ||
            msg.contains("removed by the uploader")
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
            msg.contains("failed to extract any player response") ||
            msg.contains("not a bot") ||
            msg.contains("sign in to confirm") ||
            msg.contains("login_required") ||
            msg.contains("po token")
    }

    /**
     * Returns true when YouTube explicitly rejects a cookieless download due to account/visibility
     * restrictions (members-only, private video, unavailable, or age-restricted).
     */
    internal fun isNonRetryableYouTubeAuthError(msg: String?): Boolean {
        val lower = msg.orEmpty().lowercase(Locale.ROOT)
        return lower.contains("members-only") ||
            lower.contains("members only") ||
            lower.contains("join this channel") ||
            lower.contains("private video") ||
            lower.contains("this video is private") ||
            lower.contains("video unavailable") ||
            lower.contains("this video is unavailable") ||
            lower.contains("age-restricted") ||
            lower.contains("age restricted") ||
            lower.contains("confirm your age")
    }

    internal fun formatNonRetryableYouTubeAuthError(msg: String?): String {
        val lower = msg.orEmpty().lowercase(Locale.ROOT)
        return when {
            lower.contains("members-only") || lower.contains("members only") || lower.contains("join this channel") ->
                "This YouTube video is members-only and cannot be downloaded without an authorized member sign-in."
            lower.contains("private video") || lower.contains("this video is private") ->
                "This is a private video on YouTube and cannot be downloaded without access."
            lower.contains("age-restricted") || lower.contains("age restricted") || lower.contains("confirm your age") ->
                "This YouTube video is age-restricted and requires signed-in verification."
            else ->
                "Video unavailable on YouTube — it may be deleted, private, or restricted."
        }
    }

    private fun isTitlePrintFileError(msg: String?): Boolean {
        val lower = msg.orEmpty().lowercase(Locale.ROOT)
        return lower.contains("tb_title.txt") ||
            lower.contains("print-to-file") ||
            lower.contains("print_to_file") ||
            (lower.contains("unable to open") && lower.contains("title"))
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

        val audioExts = setOf("m4a", "opus", "ogg", "aac", "mp3", "wav", "flac")
        val videoExts = setOf("mp4", "webm", "mkv", "mov")

        var bestVideo: File? = null
        var bestAudio: File? = null

        if (probeTracks) {
            for (f in files) {
                val (hasV, hasA) = VideoIntegrityVerifier.inspectTracks(f)
                if (hasV && hasA && !isUnmergedYtDlpFragment(f) && f.extension.lowercase(Locale.ROOT) in setOf("mp4", "mkv", "webm")) {
                    return null
                }
                if (hasV && !hasA && (bestVideo == null || f.length() > bestVideo.length())) {
                    bestVideo = f
                } else if (hasA && !hasV && (bestAudio == null || f.length() > bestAudio.length())) {
                    bestAudio = f
                }
            }
            if (bestVideo != null && bestAudio != null) return bestVideo to bestAudio
        }

        // If yt-dlp already created a non-fragment merged video file (e.g., tb_media.mp4), no fragment recovery needed
        val alreadyMerged = files.any { !isUnmergedYtDlpFragment(it) && it.extension.lowercase(Locale.ROOT) in setOf("mp4", "mkv", "webm") }
        if (alreadyMerged) return null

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
        isCancelled: () -> Boolean = { false },
        turboMode: Boolean = false,
        targetContainerExt: String? = null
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
        // Upfront check: if cached yt-dlp version is null/blank/2024.x/2025.x, run a single update
        // (with a 24h SharedPreferences cooldown so it never stalls repeated downloads).
        var updateRetried = false
        if (isYouTube) {
            val cachedVer = try {
                YoutubeDL.getInstance().version(context)
            } catch (_: Exception) {
                null
            }?.trim().orEmpty().ifBlank { ytDlpVersion }
            val isBundledStale = cachedVer.isBlank() ||
                cachedVer.startsWith("2024.") ||
                cachedVer.startsWith("2025.")
            if (isBundledStale) {
                val prefs = context.applicationContext.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
                val nowMs = System.currentTimeMillis()
                val lastUpfrontMs = prefs.getLong(KEY_LAST_UPFRONT_YT_UPDATE_MS, 0L)
                if (nowMs - lastUpfrontMs >= UPFRONT_YT_UPDATE_COOLDOWN_MS) {
                    prefs.edit().putLong(KEY_LAST_UPFRONT_YT_UPDATE_MS, nowMs).apply()
                    sessionUpdateAttempted.set(true)
                    onProgress(6, "Updating yt-dlp nightly engine for YouTube…")
                    val upd = updateYtDlp(context, preferNightly = true, escalateToNightlyIfUpToDate = false)
                    updateRetried = upd.updated
                    Log.i(TAG, "Upfront yt-dlp update before attempt #1: ${upd.message}")
                }
            }
        }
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
                    AttemptPlan("pot_direct_fast", "yt-dlp Fast$potTag", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = false, omitFormatSelector = false, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Android VR / TV", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv,default", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_tv_embedded", "yt-dlp TV Embedded", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,android_vr", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = true),
                    AttemptPlan("yt_native_ejs", "yt-dlp Native EJS", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,web_safari,mweb", omitExtractorArgs = false, omitFormatSelector = true, useCookies = hasAuthCookies, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true)
                )
                hasAuthCookies -> listOf(
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Android VR / TV", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv,default", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_auth_native", "yt-dlp Authenticated Fast", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = true, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = true),
                    AttemptPlan("yt_auth_tv_embedded", "yt-dlp TV Embedded (Signed-In)", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,mweb", omitExtractorArgs = false, omitFormatSelector = false, useCookies = true, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = true),
                    AttemptPlan("yt_auth_compat", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,web_safari,mweb", omitExtractorArgs = false, omitFormatSelector = false, useCookies = true, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true)
                )
                hasFreshPoToken -> listOf(
                    AttemptPlan("pot_direct_fast", "yt-dlp Fast$potTag", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Android VR / TV", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv,default", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_tv_embedded", "yt-dlp TV Embedded", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,android_vr", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = true),
                    AttemptPlan("yt_native_ejs", "yt-dlp Native EJS", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,web_safari,mweb", omitExtractorArgs = false, omitFormatSelector = true, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true)
                )
                else -> listOf(
                    AttemptPlan("yt_direct_vr_tv", "yt-dlp Android VR / TV", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,tv,default", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_tv_embedded", "yt-dlp TV Embedded", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,android_vr", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_direct_vr_ios", "yt-dlp Android VR / iOS", relaxedFormat = false, overrideExtractorArgs = "youtube:player_client=android_vr,ios,android_sdkless", omitExtractorArgs = false, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = false, forceIpv4 = true),
                    AttemptPlan("yt_native_default", "yt-dlp Native Fast", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true),
                    AttemptPlan("yt_fallback_safari", "yt-dlp Compatibility", relaxedFormat = true, overrideExtractorArgs = "youtube:player_client=tv_simply,web_embedded,web_safari,mweb", omitExtractorArgs = false, omitFormatSelector = true, useCookies = false, useFfmpeg = hasFfmpeg, enableRemoteEjs = true, forceIpv4 = true)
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
        var zlibRepairedOnce = false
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

        fun runSingleAttempt(attemptKey: String, plan: AttemptPlan, suppressTitleFile: Boolean = false): SealDownloadResult {
            if (isCancelled()) throw InterruptedException("Cancelled")
            val outDir = File(workDir, "seal_out_$attemptKey").apply {
                listFiles()?.forEach { it.delete() }
                mkdirs()
            }
            val titleFile = File(outDir, "tb_title.txt")
            // Pure-ASCII output file avoids Android filesystem errors on Unicode/emoji/long YouTube titles
            val template = "${outDir.absolutePath}/tb_media.%(ext)s"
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
                // Note: youtubedl-android 0.19.0 injects --ffmpeg-location and --js-runtimes unconditionally.
                ffmpegLocationDir = null,
                rawExtractOnly = rawAudioStage,
                enableRemoteEjs = plan.enableRemoteEjs,
                titleOutputFile = if (plan.relaxedFormat || suppressTitleFile) null else titleFile,
                forceIpv4 = plan.forceIpv4,
                clearCache = saw403OrSigError,
                jsRuntimeArg = null,
                turboMode = turboMode,
                targetContainerExt = targetContainerExt
            )

            val request = YoutubeDLRequest(url)
            for ((flag, value) in deduplicateJsRuntimeOptions(spec.options)) {
                if (value == null) request.addOption(flag) else request.addOption(flag, value)
            }

            val attemptLabel = if (turboMode) "YTDLnis Turbo (${plan.label})" else plan.label
            val processId = "tb-seal-${UUID.randomUUID()}"
            val capturedErrLine = AtomicReference<String?>(null)
            val recentLines = ArrayDeque<String>(12)
            onProcessId(processId)
            onProgress(10, "$attemptLabel starting…")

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
                // Never abort a valid media download just because --print-to-file failed to write tb_title.txt.
                if (!suppressTitleFile && (isTitlePrintFileError(e.message) || isTitlePrintFileError(capturedErrLine.get()))) {
                    val existingMedia = listProducedMedia(outDir)
                    val producedFallback = existingMedia.filter { !wantVideo || !isUnmergedYtDlpFragment(it) }.maxByOrNull { it.length() }
                        ?: existingMedia.maxByOrNull { it.length() }
                    if (producedFallback != null) {
                        try {
                            return buildVerifiedResult(outDir, titleFile, producedFallback, plan)
                        } catch (_: Exception) {
                            // Fall through to normal recovery/error handling
                        }
                    }
                }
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
                if (isYouTube && !hasAuthCookies && isNonRetryableYouTubeAuthError(errDetail.message)) {
                    throw IllegalStateException(formatNonRetryableYouTubeAuthError(errDetail.message), errDetail)
                }
                if (!plan.relaxedFormat && isTitlePrintFileError(errDetail.message)) {
                    try {
                        return runSingleAttempt("${attemptIdx}_notitle", plan, suppressTitleFile = true)
                    } catch (titleRetryErr: Exception) {
                        if (isCancelled()) throw titleRetryErr
                        lastError = titleRetryErr
                        Log.w(TAG, "Retry without --print-to-file failed: ${titleRetryErr.message}")
                    }
                }
                val errLower = errDetail.message.orEmpty().lowercase(Locale.ROOT)
                if (isPythonZlibError(errDetail.message) && !zlibRepairedOnce) {
                    zlibRepairedOnce = true
                    onProgress(11, "Repairing Python zlib engine…")
                    if (repairPythonIfNeeded(context)) {
                        try {
                            return runSingleAttempt("zlib_repaired", plan)
                        } catch (zErr: Exception) {
                            if (isCancelled()) throw zErr
                            lastError = zErr
                            Log.w(TAG, "Post-zlib-repair retry failed: ${zErr.message}")
                        }
                    }
                }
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
                if (isYouTube && needsFreshPoToken && !mintedMidCascade && !hasManualPoToken) {
                    mintedMidCascade = true
                    // Discard any stale/poisoned auto PO Token so the next attempt never reuses a 403 token
                    PoTokenManager.invalidateAutoToken(context)
                    activeTokenBundle = null
                    onProgress(11, "Refreshing per-video BotGuard PO Token…")
                    activeTokenBundle = PoTokenManager.mintForVideoBlocking(
                        context = context,
                        client = YouTubeGatewayClient.defaultClient,
                        videoId = ytVideoId,
                        timeoutMs = 9_500L
                    )
                    cookiesFile = PoTokenManager.exportYouTubeCookiesFile(workDir, context.filesDir)
                    val refreshedHasAuth = cookiesFile != null && PoTokenManager.hasAuthenticatedYouTubeCookies()
                    // Immediately execute a PO Token attempt bound to this videoId!
                    if (activeTokenBundle.isFresh()) {
                        val freshPotPlan = AttemptPlan(
                            id = "pot_mid_cascade",
                            label = "yt-dlp Fast + Fresh PO Token",
                            relaxedFormat = false,
                            overrideExtractorArgs = null,
                            omitExtractorArgs = false,
                            omitFormatSelector = false,
                            useCookies = refreshedHasAuth,
                            useFfmpeg = hasFfmpeg,
                            enableRemoteEjs = true,
                            forceIpv4 = true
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
                    onProgress(11, "Updating yt-dlp nightly to latest YouTube release…")
                    val upd = updateYtDlp(context, preferNightly = true, escalateToNightlyIfUpToDate = false)
                    if (upd.updated) {
                        val ejsRetryPlan = plan.copy(
                            id = "${plan.id}_post_update_ejs",
                            label = "${plan.label} (Updated EJS)",
                            omitExtractorArgs = if (activeTokenBundle?.isFresh() == true) false else plan.omitExtractorArgs,
                            enableRemoteEjs = true
                        )
                        try {
                            return runSingleAttempt("post_live_update", ejsRetryPlan)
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
                    // Short backoff prevents rapid request bursts from triggering YouTube IP bot-flagging.
                    if (isYouTube && !isCancelled()) {
                        try {
                            Thread.sleep(600L)
                        } catch (_: InterruptedException) {
                            throw InterruptedException("Cancelled")
                        }
                    }
                }
            }
        }

        // Only update yt-dlp live if all fast cascade plans failed cleanly (nightly first, stable fallback).
        val terminalError = lastError
        if (isYouTube && terminalError != null && !updateRetried && isRetryableFormatOrClientError(terminalError)) {
            updateRetried = true
            onProgress(11, "Updating yt-dlp nightly for final recovery attempt…")
            val upd = updateYtDlp(context, preferNightly = true, escalateToNightlyIfUpToDate = false)
            if (upd.updated) {
                val basePlan = plans.firstOrNull { it.enableRemoteEjs } ?: plans.first()
                val ejsRecoveryPlan = basePlan.copy(
                    id = "post_update_ejs",
                    label = "yt-dlp Updated EJS",
                    omitExtractorArgs = if (activeTokenBundle?.isFresh() == true) false else basePlan.omitExtractorArgs,
                    enableRemoteEjs = true
                )
                return runSingleAttempt("post_update", ejsRecoveryPlan)
            }
        }
        throw lastError ?: IllegalStateException("yt-dlp finished without producing a valid media file.")
    }

    fun cancelProcess(processId: String?) {
        if (!processId.isNullOrBlank()) {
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
                "android_vr" to "youtube:player_client=android_vr,tv",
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
        var unverifiedFallback: ResolvedStream? = null

        for ((planId, extractorArgs) in extractorCascade) {
            try {
                val isCookielessPlan = planId == "android_vr"
                val useRemoteEjs = isYt && (planId == "tv_safari" || planId == "default")
                val req = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--no-check-formats")
                    if (isYt) addOption("-4")
                    addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                    addOption("--print", "%(title)s")
                    addOption("--print", "%(http_headers.User-Agent)s")
                    addOption("--print", "%(url)s")
                    if (useRemoteEjs) {
                        addOption("--remote-components", "ejs:github")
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
                    gatewayName = "MGarmac-o Fast Engine" + if (tokenBundle.isFresh()) " + PO Token" else "",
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
                Log.w(TAG, "MGarmac-o stream fallback attempt ($planId) failed: ${e.message}")
            }
        }
        return unverifiedFallback
    }

    /**
     * Playable video stream resolved by on-device yt-dlp with exact HTTP User-Agent
     * so Media3/ExoPlayer never hits HTTP 403 due to a client/UA mismatch.
     */
    data class ResolvedVideoStream(
        val videoUrl: String,
        val pairedAudioUrl: String? = null,
        val title: String,
        val userAgent: String,
        val mimeType: String,
        val isAdaptive: Boolean
    )

    /**
     * Resolves a playable direct VIDEO stream (muxed MP4/HLS preferred, or adaptive video+audio pair)
     * via on-device yt-dlp for Liquid Cinema Hub playback, preserving the exact matched HTTP User-Agent.
     */
    fun resolveVideoStreamFallback(
        context: Context,
        videoIdOrUrl: String,
        maxHeight: Int = 1080,
        proxyUrl: String? = null
    ): ResolvedVideoStream? {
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
                    timeoutMs = 5_500L
                )
            } catch (_: Throwable) {}
        }
        val cookieWorkDir = File(context.cacheDir, "tb_cinema_cookies").apply { mkdirs() }
        val cookiesFile = if (isYt) PoTokenManager.exportYouTubeCookiesFile(cookieWorkDir, context.filesDir) else null
        val hCap = maxHeight.coerceIn(360, 2160)

        data class VideoPlan(val id: String, val args: String?, val format: String, val cookieless: Boolean, val ejs: Boolean)
        val plans = if (isYt) {
            listOf(
                VideoPlan(
                    "vr_ios_mux",
                    "youtube:player_client=android_vr,ios",
                    "b[height<=$hCap][ext=mp4]/b[ext=mp4]/bv*[height<=$hCap][ext=mp4]+ba[ext=m4a]/b",
                    cookieless = true,
                    ejs = false
                ),
                VideoPlan(
                    "tv_safari_hls",
                    "youtube:player_client=tv_simply,web_safari,ios",
                    "b[height<=$hCap][ext=mp4]/b[protocol^=m3u8]/bv*[height<=$hCap]+ba/b",
                    cookieless = false,
                    ejs = true
                ),
                VideoPlan(
                    "pot_video",
                    PoTokenManager.buildYtDlpExtractorArgs(tokenBundle),
                    "b[height<=$hCap][ext=mp4]/bv*[height<=$hCap][ext=mp4]+ba[ext=m4a]/b",
                    cookieless = false,
                    ejs = false
                )
            )
        } else {
            listOf(VideoPlan("generic_video", null, "b[height<=$hCap][ext=mp4]/b/best", cookieless = true, ejs = false))
        }

        val probeClient = YouTubeGatewayClient.buildClient(proxyUrl)
        var unverified: ResolvedVideoStream? = null

        for ((planIdx, plan) in plans.withIndex()) {
            try {
                val req = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--no-check-formats")
                    if (isYt) addOption("-4")
                    // Only purge yt-dlp signature cache on retry plans so first attempt stays fast
                    if (planIdx > 0) addOption("--rm-cache-dir")
                    addOption("-f", plan.format)
                    addOption("--print", "%(title)s")
                    addOption("--print", "%(http_headers.User-Agent)s")
                    addOption("--print", "%(url)s")
                    addOption("--print", "%(requested_formats.0.url)s")
                    addOption("--print", "%(requested_formats.1.url)s")
                    if (plan.ejs) {
                        addOption("--remote-components", "ejs:github")
                    }
                    if (!plan.args.isNullOrBlank()) addOption("--extractor-args", plan.args)
                    if (!plan.cookieless && cookiesFile != null && cookiesFile.isFile && cookiesFile.length() > 0L) {
                        addOption("--cookies", cookiesFile.absolutePath)
                    }
                    if (!proxyUrl.isNullOrBlank()) addOption("--proxy", proxyUrl.trim())
                }
                val resp = YoutubeDL.getInstance().execute(req)
                val lines = resp.out.orEmpty().lineSequence().map { it.trim() }.toList()
                val title = lines.firstOrNull {
                    it.isNotEmpty() && it != "NA" && !it.startsWith("http") &&
                        !it.startsWith("Mozilla/") && !it.startsWith("com.google.")
                } ?: "YouTube Video"
                val printedUa = lines.firstOrNull {
                    it.isNotEmpty() && it != "NA" && !it.startsWith("http") &&
                        (it.startsWith("Mozilla/") || it.startsWith("com.google.") || it.contains("AppleWebKit"))
                }?.takeIf { it.length >= 12 } ?: YouTubeGatewayClient.UA_CHROME_MOBILE
                val urls = lines.filter { it.startsWith("https://") || it.startsWith("http://") }.distinct()
                if (urls.isEmpty()) continue

                // Guard order so adaptive audio-only stream is never assigned as videoUrl
                var primaryUrl = urls[0]
                var pairedAudioUrl = if (urls.size >= 2) urls[1] else null
                if (pairedAudioUrl != null &&
                    primaryUrl.contains("mime=audio", ignoreCase = true) &&
                    !pairedAudioUrl.contains("mime=audio", ignoreCase = true)
                ) {
                    val tmp = primaryUrl
                    primaryUrl = pairedAudioUrl
                    pairedAudioUrl = tmp
                }
                val finalPrimary = if (printedUa.contains("Mozilla/5.0", ignoreCase = true) && tokenBundle.isFresh()) {
                    YouTubeGatewayClient.appendPoTokenToGoogleVideoUrl(primaryUrl, tokenBundle.poToken)
                } else {
                    primaryUrl
                }
                val mime = when {
                    finalPrimary.contains(".m3u8", ignoreCase = true) -> "application/vnd.apple.mpegurl"
                    finalPrimary.contains("mime=video%2Fwebm", ignoreCase = true) -> "video/webm"
                    else -> "video/mp4"
                }
                val candidate = ResolvedVideoStream(
                    videoUrl = finalPrimary,
                    pairedAudioUrl = pairedAudioUrl,
                    title = title,
                    userAgent = printedUa,
                    mimeType = mime,
                    isAdaptive = pairedAudioUrl != null
                )
                if (unverified == null) unverified = candidate
                val probeCheck = ResolvedStream(
                    streamUrl = finalPrimary,
                    title = title,
                    author = "YouTube",
                    mimeType = mime,
                    gatewayName = "MGarmac-o Video Engine",
                    userAgent = printedUa
                )
                if (YouTubeGatewayClient.probeStreamReachable(probeCheck, probeClient)) {
                    return candidate
                }
            } catch (e: Exception) {
                if (isPythonZlibError(e.message)) {
                    repairPythonIfNeeded(context)
                }
                Log.w(TAG, "Cinema video fallback (${plan.id}) failed: ${e.message}")
            }
        }
        return unverified
    }

    /**
     * Fallback YouTube search via yt-dlp `ytsearch3:` for matching Spotify/Apple/Deezer/JioSaavn tracks
     * when NewPipeExtractor and direct InnerTube search return no candidates.
     */
    fun searchYouTubeCandidates(
        context: Context,
        query: String,
        proxyUrl: String? = null
    ): List<MultiPlatformMusicResolver.SearchCandidate> {
        val cleaned = query.trim().take(160)
        if (cleaned.isEmpty() || !ensureInitialized(context)) return emptyList()
        return try {
            val req = YoutubeDLRequest("ytsearch3:$cleaned").apply {
                addOption("--flat-playlist")
                addOption("--dump-single-json")
                addOption("--no-warnings")
                addOption("--no-playlist")
                addOption("--socket-timeout", "10")
                if (!proxyUrl.isNullOrBlank()) addOption("--proxy", proxyUrl.trim())
            }
            val resp = YoutubeDL.getInstance().execute(req)
            val root = org.json.JSONObject(resp.out.orEmpty())
            val entries = root.optJSONArray("entries") ?: return emptyList()
            val out = ArrayList<MultiPlatformMusicResolver.SearchCandidate>()
            for (i in 0 until minOf(entries.length(), 5)) {
                val item = entries.optJSONObject(i) ?: continue
                val vid = item.optString("id").trim()
                if (MediaLink.extractVideoId(vid) == null) continue
                out.add(
                    MultiPlatformMusicResolver.SearchCandidate(
                        videoId = vid,
                        title = item.optString("title").trim(),
                        uploader = item.optString("uploader").ifBlank { item.optString("channel") }.trim(),
                        durationSec = item.optDouble("duration", 0.0).toInt().coerceAtLeast(0)
                    )
                )
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "ytsearch3 fallback failed for '$cleaned': ${e.message}")
            emptyList()
        }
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
     * Locates the directory containing the bundled `libffmpeg.so` executable in `nativeLibraryDir`.
     * Relies exclusively on the resolved `youtubedl-android:ffmpeg` native binary directory.
     */
    fun findFfmpegLocationDir(context: Context): File? =
        findBundledFfmpegBinary(context)?.parentFile?.takeIf { it.isDirectory }

    /**
     * Locates the bundled FFmpeg executable packaged by youtubedl-android:ffmpeg (`libffmpeg.so` in
     * `nativeLibraryDir` for Android 10+ W^X compatibility), verifying ELF magic bytes so zipped `.so`
     * bundles are never executed directly.
     */
    fun findBundledFfmpegBinary(context: Context): File? {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) } ?: return null
        val candidates = listOf(
            File(nativeDir, "libffmpeg.so"),
            File(nativeDir, "libffmpeg_exec.so")
        )
        for (file in candidates) {
            if (isRunnableBinaryFile(file) && file.canExecute()) {
                return file
            }
        }
        return null
    }

    /** Locates the bundled `libffprobe.so` binary packaged by `youtubedl-android:ffmpeg` in `nativeLibraryDir`. */
    fun findBundledFfprobeBinary(context: Context): File? {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) } ?: return null
        val probe = File(nativeDir, "libffprobe.so")
        return if (isRunnableBinaryFile(probe) && probe.canExecute()) probe else null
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
        val appCtx = context.applicationContext
        val ffNoBackup = File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val ffFiles = File(appCtx.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        cachedBundledLibPaths?.takeIf { cached ->
            cached.isNotEmpty() &&
                ((ffNoBackup.isDirectory && isValidElfLibrary(File(ffNoBackup, "libavdevice.so.61")) && cached.contains(ffNoBackup.absolutePath)) ||
                    (ffFiles.isDirectory && isValidElfLibrary(File(ffFiles, "libavdevice.so.61")) && cached.contains(ffFiles.absolutePath)))
        }?.let { return it }
        val dirs = LinkedHashSet<String>()
        val explicitDirs = listOf(
            ffNoBackup,
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib"),
            ffFiles,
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

    /**
     * Waits for [proc] with a hard timeout across all supported API levels (TBS-INFRA-YTDLP-001 §1.11).
     * Uses `Process.waitFor(timeoutMs, MILLISECONDS)` on API 26+ and a cancellable daemon watchdog thread
     * on API 24–25. Throws [TimeoutException] if the process does not terminate in time.
     */
    @Throws(TimeoutException::class, InterruptedException::class)
    internal fun waitForProcessWithTimeout(
        proc: Process,
        timeoutMs: Long,
        label: String
    ) {
        val safeTimeoutMs = timeoutMs.coerceAtLeast(100L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val finished = proc.waitFor(safeTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                try { proc.destroyForcibly() } catch (_: Exception) {}
                throw TimeoutException("$label timed out after ${safeTimeoutMs}ms")
            }
            return
        }
        val timedOut = AtomicBoolean(false)
        val doneLatch = CountDownLatch(1)
        val watchdog = Thread {
            try {
                if (!doneLatch.await(safeTimeoutMs, TimeUnit.MILLISECONDS)) {
                    timedOut.set(true)
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            proc.destroyForcibly()
                        } else {
                            proc.destroy()
                        }
                    } catch (_: Exception) {}
                }
            } catch (_: InterruptedException) {}
        }.apply {
            isDaemon = true
            name = "SealProcWatchdog"
            start()
        }
        try {
            proc.waitFor()
        } finally {
            doneLatch.countDown()
            watchdog.interrupt()
        }
        if (timedOut.get()) {
            throw TimeoutException("$label timed out after ${safeTimeoutMs}ms")
        }
    }

    private fun runBundledFfmpegCommand(
        context: Context,
        cmd: List<String>,
        outputFile: File,
        progressLabel: String = "FFmpeg encoding",
        onProgress: ((percent: Int, message: String) -> Unit)? = null,
        timeoutMs: Long = TIMEOUT_TRANSCODE_MS
    ): Boolean {
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            configureFfmpegEnvironment(context, pb)
            val proc = pb.start()
            activeFfmpegProcess = proc
            val tailLines = ArrayDeque<String>(22)
            val drainThread = Thread {
                var totalDurationSec = 0.0
                var lastReportedPct = -1
                var lastReportTimeMs = 0L
                val lineBuf = StringBuilder()
                fun handleLine(rawLine: String) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) return
                    synchronized(tailLines) {
                        if (tailLines.size >= 20) tailLines.removeFirst()
                        tailLines.addLast(line.take(240))
                    }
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

            waitForProcessWithTimeout(proc, timeoutMs, progressLabel)
            activeFfmpegProcess = null
            try { drainThread.join(500L) } catch (_: InterruptedException) {}
            val code = proc.exitValue()
            val valid = code == 0 && outputFile.isFile && outputFile.length() >= 8_192L
            if (!valid) {
                val tail = synchronized(tailLines) { tailLines.joinToString("\n") }
                lastFfmpegError = "exit=$code\n${tail.ifBlank { "no stderr output" }}"
                Log.w(TAG, "Bundled FFmpeg non-zero exit ($code): $tail")
            } else {
                lastFfmpegError = null
                isFfmpegVerified = true
            }
            valid
        } catch (e: TimeoutException) {
            lastFfmpegError = e.message ?: "FFmpeg timed out"
            Log.w(TAG, "Bundled FFmpeg timeout: $lastFfmpegError")
            activeFfmpegProcess = null
            false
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
            waitForProcessWithTimeout(proc, TIMEOUT_LOUDNORM_MS, "FFmpeg loudnorm probe")
            activeFfmpegProcess = null
            try { reader.join(400L) } catch (_: InterruptedException) {}
            if (proc.exitValue() != 0) return null
            parseLoudnormStats(outBuf.toString())?.let { buildTwoPassLoudnormFilter(it) }
        } catch (e: TimeoutException) {
            activeFfmpegProcess = null
            Log.w(TAG, "FFmpeg loudnorm timed out: ${e.message}")
            null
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
     * Parses `libffprobe.so -v error -print_format json -show_format -show_streams` output into a
     * structured [VideoIntegrityVerifier.MediaProbeResult] so transcoding can accurately choose
     * **Stream-Copy Fast** (`-c:v copy -c:a copy -movflags +faststart`) before invoking FFmpeg.
     */
    internal fun parseFfprobeJson(jsonText: String): VideoIntegrityVerifier.MediaProbeResult? {
        val start = jsonText.indexOf('{')
        val end = jsonText.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val root = JSONObject(jsonText.substring(start, end + 1))
            val formatObj = root.optJSONObject("format")
            val containerFormat = formatObj?.optString("format_name").orEmpty().trim().lowercase(Locale.ROOT)
            val formatDurSec = formatObj?.optString("duration")?.toDoubleOrNull() ?: 0.0
            val streams = root.optJSONArray("streams") ?: return null

            var hasVideo = false
            var hasAudio = false
            var videoCodecRaw = ""
            var audioCodecRaw = ""
            var width = 0
            var height = 0
            var sampleRate = 0
            var channels = 0
            var maxStreamDurSec = 0.0

            for (i in 0 until streams.length()) {
                val stream = streams.optJSONObject(i) ?: continue
                val codecType = stream.optString("codec_type").trim().lowercase(Locale.ROOT)
                val codecName = stream.optString("codec_name").trim().lowercase(Locale.ROOT)
                val streamDurSec = stream.optString("duration").toDoubleOrNull() ?: 0.0
                if (streamDurSec > maxStreamDurSec) maxStreamDurSec = streamDurSec

                when (codecType) {
                    "video" -> {
                        val attachedPic = stream.optJSONObject("disposition")?.optInt("attached_pic", 0) == 1
                        if (!hasVideo && !attachedPic) {
                            hasVideo = true
                            videoCodecRaw = codecName
                            width = stream.optInt("width", 0)
                            height = stream.optInt("height", 0)
                        }
                    }
                    "audio" -> {
                        if (!hasAudio) {
                            hasAudio = true
                            audioCodecRaw = codecName
                            sampleRate = stream.optString("sample_rate").toIntOrNull() ?: 0
                            channels = stream.optInt("channels", 0)
                        }
                    }
                }
            }

            if (!hasVideo && !hasAudio) return null
            val durationMs = ((if (formatDurSec > 0.0) formatDurSec else maxStreamDurSec) * 1000.0).toLong().coerceAtLeast(0L)
            VideoIntegrityVerifier.MediaProbeResult(
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                videoCodec = if (videoCodecRaw.isNotEmpty()) VideoIntegrityVerifier.friendlyCodecLabel(videoCodecRaw) else "",
                audioCodec = if (audioCodecRaw.isNotEmpty()) VideoIntegrityVerifier.friendlyCodecLabel(audioCodecRaw) else "",
                videoMime = if (videoCodecRaw.isNotEmpty()) "video/$videoCodecRaw" else "",
                audioMime = if (audioCodecRaw.isNotEmpty()) "audio/$audioCodecRaw" else "",
                width = width,
                height = height,
                sampleRate = sampleRate,
                channels = channels,
                durationMs = durationMs,
                containerFormat = containerFormat
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Inspects stream codecs and container format of [inputFile] using the bundled
     * `<nativeLibraryDir>/libffprobe.so` binary before FFmpeg transcoding.
     * Returns `null` if `libffprobe.so` is unavailable, times out, or fails to parse the input.
     */
    fun probeMediaWithBundledFfprobe(
        context: Context,
        inputFile: File,
        timeoutMs: Long = TIMEOUT_PROBE_MS
    ): VideoIntegrityVerifier.MediaProbeResult? {
        if (!inputFile.isFile || inputFile.length() == 0L) return null
        val ffprobeBin = findBundledFfprobeBinary(context) ?: return null
        val cmd = listOf(
            ffprobeBin.absolutePath,
            "-v", "error",
            "-print_format", "json",
            "-show_format",
            "-show_streams",
            inputFile.absolutePath
        )
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(false)
            configureFfmpegEnvironment(context, pb)
            val proc = pb.start()
            val stdoutBuf = StringBuilder()
            val stderrDrain = Thread {
                try {
                    proc.errorStream.bufferedReader().use { r ->
                        while (r.readLine() != null) { /* drain stderr so pipe never blocks */ }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            val stdoutReader = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val cbuf = CharArray(2048)
                        while (true) {
                            val n = r.read(cbuf)
                            if (n < 0) break
                            if (stdoutBuf.length < 64_000) {
                                stdoutBuf.append(cbuf, 0, n)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }

            waitForProcessWithTimeout(proc, timeoutMs, "ffprobe codec inspection")
            try { stdoutReader.join(500L) } catch (_: InterruptedException) {}
            try { stderrDrain.join(250L) } catch (_: InterruptedException) {}
            if (proc.exitValue() != 0) return null
            parseFfprobeJson(stdoutBuf.toString())
        } catch (e: TimeoutException) {
            Log.w(TAG, "libffprobe.so timed out inspecting ${inputFile.name}: ${e.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "libffprobe.so probe failed for ${inputFile.name}: ${e.message}")
            null
        }
    }

    /**
     * Returns `true` when [probe] confirms the source codecs and container already match [targetFormat]
     * so FFmpeg can select **Stream-Copy Fast** (`-c:v copy -c:a copy -movflags +faststart`) with zero re-encoding.
     */
    internal fun canStreamCopyToFormat(
        targetFormat: String,
        probe: VideoIntegrityVerifier.MediaProbeResult?,
        inputExt: String,
        hasDsp: Boolean = false,
        needsDownscale: Boolean = false
    ): Boolean {
        if (hasDsp || needsDownscale) return false
        val fmt = targetFormat.trim().lowercase(Locale.ROOT)
        val ext = inputExt.trim().lowercase(Locale.ROOT)
        val container = probe?.containerFormat.orEmpty().lowercase(Locale.ROOT)
        return when (fmt) {
            "mp4" -> {
                val containerOk = ext == "mp4" || container.contains("mp4") || container.contains("mov")
                val codecsOk = probe == null || (probe.isMp4FriendlyVideo && probe.isMp4FriendlyAudio)
                containerOk && codecsOk
            }
            "m4a" -> {
                val containerOk = ext == "m4a" || ext == "mp4" || ext == "aac" || container.contains("m4a") || container.contains("mp4")
                val codecsOk = probe == null || probe.isAacAudio
                containerOk && codecsOk
            }
            "opus" -> {
                val containerOk = ext == "opus" || ext == "ogg" || ext == "webm" || container.contains("ogg") || container.contains("webm")
                val codecsOk = probe == null || probe.isOpusAudio
                containerOk && codecsOk
            }
            else -> false
        }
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
        isCancelled: () -> Boolean = { false },
        mediaProbe: VideoIntegrityVerifier.MediaProbeResult? = null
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
        // Probe stage (Probe-Edit-Verify): inspect real codecs & dimensions via bundled libffprobe.so first
        val resolvedProbe = mediaProbe
            ?: probeMediaWithBundledFfprobe(context, inputFile)
            ?: VideoIntegrityVerifier.probeMediaProfile(inputFile)
        val inputHeight = resolvedProbe?.height ?: 0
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
            probe = resolvedProbe,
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
                val canStreamCopyM4a = canStreamCopyToFormat("m4a", probe, inputExt, hasDsp = hasAudioDsp)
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
                val canStreamCopyOpus = canStreamCopyToFormat("opus", probe, inputExt, hasDsp = hasAudioDsp)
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
                val passes = ArrayList<FfmpegPass>(4)
                if (canStreamCopyToFormat(
                        targetFormat = "mp4",
                        probe = probe,
                        inputExt = inputExt,
                        hasDsp = combinedAudioFilter != null || hasTrim,
                        needsDownscale = needsDownscale
                    )
                ) {
                    passes.add(
                        FfmpegPass(
                            id = "mp4_copy_all",
                            label = "FFmpeg Stream-Copy Fast MP4",
                            args = baseArgs().apply {
                                add("-map"); add("0:v:0"); add("-map"); add("0:a:0?"); add("-sn"); add("-dn")
                                add("-c:v"); add("copy")
                                add("-c:a"); add("copy")
                                add("-movflags"); add("+faststart")
                                addStudioMetadata()
                                add(outputFile.absolutePath)
                            }
                        )
                    )
                }
                if (!needsDownscale) {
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
        val resolvedFfmpeg = findBundledFfmpegBinary(context)
        val resolvedFfprobe = findBundledFfprobeBinary(context)
        val binPath = resolvedFfmpeg?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            ?: cachedFfmpegBinPath
        val probePath = resolvedFfprobe?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            ?: cachedFfprobeBinPath
        val ffmpegLocDir = findFfmpegLocationDir(context)?.let {
            runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
        }.orEmpty()
        val jsRuntime = cachedJsRuntimeName
        val libsOk = cachedFfmpegLibsOk
        val cppOk = cachedCppOk
        val resolvedYtVer = ytDlpVersion.ifBlank { refreshYtDlpVersion(context) }
        val resolvedFfmpegReady = isFfmpegVerified || (isFfmpegReady && binPath.isNotEmpty() && libsOk && cppOk && lastFfmpegError.isNullOrBlank())
        return JSONObject()
            .put("ytDlpReady", isYtDlpReady)
            .put("ytDlpVersion", resolvedYtVer)
            .put("updateChannel", lastUpdateChannel)
            .put("jsRuntime", jsRuntime)
            .put("ffmpegReady", resolvedFfmpegReady)
            .put("ffmpegVerified", isFfmpegVerified)
            .put("ffmpegLibsOk", libsOk)
            .put("ffmpegVersion", ffmpegVersion)
            .put("cppSharedReady", cppOk)
            .put("ffmpegPath", binPath)
            .put("ffmpegLocationDir", ffmpegLocDir)
            .put("ffprobePath", probePath)
            .put("updateNote", lastUpdateNote)
            .put("lastInitError", lastInitError.orEmpty())
            .put("lastFfmpegError", lastFfmpegError.orEmpty())
            .put("adaptivePriorities", ConversionPriorityMemory.summaryJson(context))
            .toString()
    }
}
