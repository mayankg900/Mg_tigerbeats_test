package com.example

import android.content.Context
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

/**
 * Seal-Grade On-Device yt-dlp + FFmpeg + PO Token Engine (powered by io.github.junkfood02.youtubedl-android).
 *
 * - Strictly uses the static build-time bundled yt-dlp & FFmpeg binaries (NO runtime binary downloads / DCL).
 * - Automatically injects fresh BotGuard PO Token + VisitorData via `--extractor-args`.
 * - Serves as:
 *   1) Unstoppable fallback converter for YouTube (403/BotGuard/SABR) and 1000+ sites (SoundCloud, TikTok, Vimeo, X, etc.)
 *   2) Real on-device FFmpeg MP3/MP4 transcoder for local media files and fast-path M4A -> MP3 conversions
 *   3) Backup live audio URL extractor if fast InnerTube clients fail during playback.
 */
object SealYtDlpEngine {
    private const val TAG = "SealYtDlpEngine"
    private val initAttempted = AtomicBoolean(false)
    @Volatile var isYtDlpReady: Boolean = false
        private set
    @Volatile var isFfmpegReady: Boolean = false
        private set
    @Volatile private var lastInitError: String? = null
    @Volatile private var activeFfmpegProcess: Process? = null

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

    @Synchronized
    fun ensureInitialized(context: Context): Boolean {
        if (isYtDlpReady) return true
        val appCtx = context.applicationContext
        if (initAttempted.get() && !isYtDlpReady) {
            // Allow retry once if first attempt failed transiently
            initAttempted.set(false)
        }
        initAttempted.set(true)
        return try {
            YoutubeDL.getInstance().init(appCtx)
            isYtDlpReady = true
            try {
                FFmpeg.getInstance().init(appCtx)
                isFfmpegReady = true
            } catch (e: Exception) {
                Log.w(TAG, "FFmpeg module init warning: ${e.message}")
                isFfmpegReady = false
            }
            lastInitError = null
            true
        } catch (e: Exception) {
            lastInitError = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "yt-dlp init unavailable in this runtime: $lastInitError")
            isYtDlpReady = false
            false
        }
    }

    /** Pure unit-testable builder for Seal yt-dlp options (MP3/MP4 + PO Token + FFmpeg + proxy). */
    fun buildCommandSpec(
        url: String,
        wantVideo: Boolean,
        quality: Int,
        outputTemplate: String,
        tokenBundle: PoTokenManager.TokenBundle?,
        proxyUrl: String? = null,
        ffmpegAvailable: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): BuiltCommandSpec {
        val opts = ArrayList<Pair<String, String?>>()
        opts.add("--no-playlist" to null)
        opts.add("--no-mtime" to null)
        opts.add("--socket-timeout" to "20")
        opts.add("--retries" to "3")
        opts.add("--fragment-retries" to "3")
        opts.add("--geo-bypass" to null)

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        val extractorArgs = if (isYouTube) {
            PoTokenManager.buildYtDlpExtractorArgs(tokenBundle, nowMs).also {
                opts.add("--extractor-args" to it)
            }
        } else {
            null
        }

        if (!proxyUrl.isNullOrBlank() && (proxyUrl.startsWith("http://") || proxyUrl.startsWith("https://") || proxyUrl.startsWith("socks"))) {
            opts.add("--proxy" to proxyUrl.trim())
        }

        val formatSelector: String
        if (!wantVideo) {
            val bitrateK = when {
                quality in 64..320 -> quality
                else -> 320
            }
            formatSelector = "bestaudio[ext=m4a]/bestaudio/best"
            opts.add("-f" to formatSelector)
            if (ffmpegAvailable) {
                opts.add("-x" to null)
                opts.add("--audio-format" to "mp3")
                opts.add("--audio-quality" to "${bitrateK}K")
                opts.add("--embed-metadata" to null)
                opts.add("--add-metadata" to null)
            }
        } else {
            val safeHeight = ConversionFormats.validateHeight(quality)
            formatSelector = if (ffmpegAvailable) {
                "bestvideo[height<=$safeHeight][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$safeHeight]+bestaudio/best[height<=$safeHeight]/best"
            } else {
                "best[height<=$safeHeight][ext=mp4]/best[height<=$safeHeight]/best"
            }
            opts.add("-f" to formatSelector)
            if (ffmpegAvailable) {
                opts.add("--merge-output-format" to "mp4")
                opts.add("--embed-metadata" to null)
            }
        }
        opts.add("-o" to outputTemplate)
        return BuiltCommandSpec(opts, extractorArgs, formatSelector)
    }

    /** Executes a real Seal-grade yt-dlp + FFmpeg + PO Token download into [workDir]. */
    fun downloadWithYtDlp(
        context: Context,
        url: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        workDir: File,
        tokenBundle: PoTokenManager.TokenBundle?,
        onProcessId: (String) -> Unit,
        onProgress: (percent: Int, message: String) -> Unit
    ): SealDownloadResult {
        if (!ensureInitialized(context)) {
            throw IllegalStateException("yt-dlp engine unavailable (${lastInitError ?: "unsupported runtime"})")
        }

        val outDir = File(workDir, "seal_out").apply { mkdirs() }
        val template = "${outDir.absolutePath}/%(title).100B.%(ext)s"
        val spec = buildCommandSpec(
            url = url,
            wantVideo = wantVideo,
            quality = quality,
            outputTemplate = template,
            tokenBundle = tokenBundle,
            proxyUrl = proxyUrl,
            ffmpegAvailable = isFfmpegReady
        )

        val request = YoutubeDLRequest(url)
        for ((flag, value) in spec.options) {
            if (value == null) request.addOption(flag) else request.addOption(flag, value)
        }

        val processId = "tb-seal-${UUID.randomUUID()}"
        onProcessId(processId)
        val potTag = if (tokenBundle?.isFresh() == true) " + PO Token" else ""
        onProgress(10, "Seal yt-dlp$potTag starting…")

        YoutubeDL.getInstance().execute(request, processId) { progress, etaSec, line ->
            val pct = when {
                progress >= 0f -> (10 + (progress * 0.82f).toInt()).coerceIn(10, 92)
                line.contains("[ExtractAudio]", ignoreCase = true) || line.contains("[Merger]", ignoreCase = true) -> 90
                else -> 15
            }
            val statusMsg = when {
                line.contains("[ExtractAudio]", ignoreCase = true) -> "FFmpeg encoding MP3…"
                line.contains("[Merger]", ignoreCase = true) -> "FFmpeg muxing HD MP4…"
                line.contains("[Metadata]", ignoreCase = true) -> "Writing ID3 metadata…"
                progress > 0f && etaSec > 0L -> "Seal yt-dlp$potTag · ${progress.toInt()}% (ETA ${etaSec}s)"
                progress > 0f -> "Seal yt-dlp$potTag · ${progress.toInt()}%"
                else -> "Seal yt-dlp$potTag extracting…"
            }
            onProgress(pct, statusMsg)
        }

        val produced = outDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() >= 16_384L }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("yt-dlp finished without producing a valid media file.")

        val ext = produced.extension.lowercase(Locale.ROOT).ifBlank { if (wantVideo) "mp4" else "mp3" }
        val mime = when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "webm" -> if (wantVideo) "video/webm" else "audio/webm"
            "opus", "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "mp4", "mkv" -> "video/mp4"
            else -> if (wantVideo) "video/mp4" else "audio/mpeg"
        }
        val title = produced.nameWithoutExtension.ifBlank { "TigerBeats Track" }
        return SealDownloadResult(produced, title, mime, ext)
    }

    fun cancelProcess(processId: String?) {
        if (!processId.isNullOrBlank() && isYtDlpReady) {
            try {
                YoutubeDL.getInstance().destroyProcessById(processId)
            } catch (_: Exception) {}
        }
        try {
            activeFfmpegProcess?.destroyForcibly()
        } catch (_: Exception) {}
        activeFfmpegProcess = null
    }

    /**
     * Resolves a playable direct audio URL via yt-dlp + PO Token as an unstoppable fallback
     * when fast InnerTube clients are blocked during live playback.
     */
    fun resolveAudioStreamFallback(
        context: Context,
        videoIdOrUrl: String,
        proxyUrl: String? = null
    ): ResolvedStream? {
        if (!ensureInitialized(context)) return null
        val url = MediaLink.canonicalOrDirectMedia(videoIdOrUrl) ?: return null
        val tokenBundle = PoTokenManager.getCached(context)
        return try {
            val req = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("-f", "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio/best")
                addOption("--get-url")
                addOption("--get-title")
                if (MediaLink.extractVideoId(url) != null) {
                    addOption("--extractor-args", PoTokenManager.buildYtDlpExtractorArgs(tokenBundle))
                }
                if (!proxyUrl.isNullOrBlank()) {
                    addOption("--proxy", proxyUrl.trim())
                }
            }
            val resp = YoutubeDL.getInstance().execute(req)
            val lines = resp.out.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val streamUrl = lines.firstOrNull { it.startsWith("https://") } ?: return null
            val title = lines.firstOrNull { !it.startsWith("https://") } ?: "YouTube Audio"
            val mime = if (streamUrl.contains("mime=audio%2Fwebm", ignoreCase = true)) "audio/webm" else "audio/mp4"
            ResolvedStream(
                streamUrl = streamUrl,
                title = title,
                author = "YouTube",
                mimeType = mime,
                gatewayName = "Seal yt-dlp" + if (tokenBundle.isFresh()) " + PO Token" else "",
                userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE
            )
        } catch (e: Exception) {
            Log.w(TAG, "yt-dlp stream fallback failed: ${e.message}")
            null
        }
    }

    /**
     * Locates the bundled FFmpeg binary extracted by youtubedl-android:ffmpeg so we can
     * transcode M4A/WebM/WAV/MP4 -> true MP3 (320/256/192/128 kbps) or remux MP4 directly on-device!
     */
    fun findBundledFfmpegBinary(context: Context): File? {
        val appCtx = context.applicationContext
        val nativeDir = appCtx.applicationInfo.nativeLibraryDir?.let { File(it) }
        val candidates = listOfNotNull(
            nativeDir?.let { File(it, "libffmpeg.so") },
            File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(appCtx.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg")
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    /**
     * Transcodes [inputFile] to genuine MP3 (at [bitrateKbps]) or MP4 using the bundled FFmpeg binary.
     * Returns true if [outputFile] was cleanly produced and validated.
     */
    fun transcodeWithBundledFfmpeg(
        context: Context,
        inputFile: File,
        outputFile: File,
        toMp3: Boolean,
        bitrateKbps: Int = 320,
        title: String? = null
    ): Boolean {
        ensureInitialized(context)
        val ffmpegBin = findBundledFfmpegBinary(context) ?: return false
        val safeBitrate = bitrateKbps.coerceIn(64, 320)
        val cmd = ArrayList<String>().apply {
            add(ffmpegBin.absolutePath)
            add("-y")
            add("-i")
            add(inputFile.absolutePath)
            if (toMp3) {
                add("-vn")
                add("-c:a")
                add("libmp3lame")
                add("-b:a")
                add("${safeBitrate}k")
                add("-id3v2_version")
                add("3")
            } else {
                add("-c:v")
                add("copy")
                add("-c:a")
                add("aac")
                add("-b:a")
                add("192k")
                add("-movflags")
                add("+faststart")
            }
            if (!title.isNullOrBlank()) {
                add("-metadata")
                add("title=$title")
            }
            add(outputFile.absolutePath)
        }

        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            val libPaths = listOfNotNull(
                context.applicationInfo.nativeLibraryDir,
                File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.isDirectory }?.absolutePath,
                File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.isDirectory }?.absolutePath
            ).joinToString(":")
            if (libPaths.isNotEmpty()) {
                pb.environment()["LD_LIBRARY_PATH"] = libPaths
            }
            val proc = pb.start()
            activeFfmpegProcess = proc
            // Drain output so process never deadlocks on full stdout buffer
            proc.inputStream.bufferedReader().use { it.readText() }
            val finished = proc.waitFor(4, TimeUnit.MINUTES)
            activeFfmpegProcess = null
            if (!finished) {
                proc.destroyForcibly()
                return false
            }
            proc.exitValue() == 0 && outputFile.isFile && outputFile.length() >= 16_384L
        } catch (e: Exception) {
            Log.w(TAG, "Bundled FFmpeg transcode skipped: ${e.message}")
            activeFfmpegProcess = null
            false
        }
    }

    fun statusJson(context: Context): String {
        val ffmpegBin = findBundledFfmpegBinary(context)
        return JSONObject()
            .put("ytDlpReady", isYtDlpReady)
            .put("ffmpegReady", isFfmpegReady || ffmpegBin != null)
            .put("lastInitError", lastInitError.orEmpty())
            .toString()
    }
}
