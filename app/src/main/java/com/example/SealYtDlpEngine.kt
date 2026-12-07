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

    /** Pure unit-testable builder for Seal yt-dlp options (MP3/MP4 + Auto Best + PO Token + FFmpeg + proxy). */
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
        omitFormatSelector: Boolean = false
    ): BuiltCommandSpec {
        val opts = ArrayList<Pair<String, String?>>()
        opts.add("--no-playlist" to null)
        opts.add("--no-mtime" to null)
        opts.add("--socket-timeout" to "20")
        opts.add("--retries" to "3")
        opts.add("--fragment-retries" to "3")
        opts.add("--geo-bypass" to null)
        opts.add("--no-check-formats" to null)

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        val extractorArgs = if (isYouTube && !omitExtractorArgs) {
            val resolvedArgs = overrideExtractorArgs ?: PoTokenManager.buildYtDlpExtractorArgs(tokenBundle, nowMs)
            opts.add("--extractor-args" to resolvedArgs)
            resolvedArgs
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
            formatSelector = if (relaxedFormat) "ba/b/best" else "ba[ext=m4a]/ba/b/best"
            if (!omitFormatSelector) {
                opts.add("-f" to formatSelector)
            }
            if (ffmpegAvailable) {
                opts.add("-x" to null)
                opts.add("--audio-format" to "mp3")
                opts.add("--audio-quality" to "${bitrateK}K")
                opts.add("--embed-metadata" to null)
                opts.add("--add-metadata" to null)
            }
        } else {
            val safeHeight = ConversionFormats.validateHeight(quality)
            formatSelector = when {
                relaxedFormat || safeHeight <= 0 -> {
                    if (ffmpegAvailable) {
                        "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b[ext=mp4]/b/best"
                    } else {
                        "b[ext=mp4]/b/best"
                    }
                }
                ffmpegAvailable -> {
                    "bv*[height<=$safeHeight][ext=mp4]+ba[ext=m4a]/bv*[height<=$safeHeight]+ba/b[height<=$safeHeight][ext=mp4]/b[height<=$safeHeight]/bv*+ba/b/best"
                }
                else -> {
                    "b[height<=$safeHeight][ext=mp4]/b[height<=$safeHeight]/b/best"
                }
            }
            if (!omitFormatSelector) {
                opts.add("-f" to formatSelector)
                if (!relaxedFormat && safeHeight > 0) {
                    opts.add("--format-sort" to "res:$safeHeight,ext:mp4:m4a")
                } else {
                    opts.add("--format-sort" to "ext:mp4:m4a")
                }
            }
            if (ffmpegAvailable) {
                opts.add("--merge-output-format" to "mp4")
                opts.add("--embed-metadata" to null)
            }
        }
        opts.add("-o" to outputTemplate)
        return BuiltCommandSpec(opts, extractorArgs, if (omitFormatSelector) "auto" else formatSelector)
    }

    internal fun isRetryableFormatOrClientError(err: Throwable): Boolean {
        val msg = (err.message ?: "").lowercase(Locale.ROOT)
        if (msg.contains("cancel") || err is InterruptedException) return false
        return msg.contains("requested format") ||
            msg.contains("format is not available") ||
            msg.contains("no video formats") ||
            msg.contains("no formats found") ||
            msg.contains("without producing a valid media file") ||
            msg.contains("sabr") ||
            msg.contains("403") ||
            msg.contains("signature") ||
            msg.contains("nsig") ||
            msg.contains("player response") ||
            msg.contains("unable to extract") ||
            msg.contains("failed to extract") ||
            msg.contains("po token") ||
            msg.contains("sign in to confirm")
    }

    /** Executes a real Seal-grade yt-dlp + FFmpeg + PO Token download into [workDir] with automatic multi-client & format retry cascade. */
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

        val isYouTube = MediaLink.extractVideoId(url) != null ||
            url.contains("youtube.com", ignoreCase = true) ||
            url.contains("youtu.be", ignoreCase = true)

        data class AttemptPlan(
            val label: String,
            val relaxedFormat: Boolean,
            val overrideExtractorArgs: String?,
            val omitExtractorArgs: Boolean,
            val omitFormatSelector: Boolean
        )

        val potTag = if (tokenBundle?.isFresh() == true) " + PO Token" else ""
        val plans = if (isYouTube) {
            listOf(
                AttemptPlan("Seal yt-dlp$potTag", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = false, omitFormatSelector = false),
                AttemptPlan("Seal Auto-Quality (VR/TV)", relaxedFormat = true, overrideExtractorArgs = PoTokenManager.buildFallbackYtDlpExtractorArgs(1), omitExtractorArgs = false, omitFormatSelector = false),
                AttemptPlan("Seal Universal Format", relaxedFormat = true, overrideExtractorArgs = PoTokenManager.buildFallbackYtDlpExtractorArgs(2), omitExtractorArgs = false, omitFormatSelector = true),
                AttemptPlan("Seal Direct Auto", relaxedFormat = true, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = true)
            )
        } else {
            listOf(
                AttemptPlan("Seal yt-dlp", relaxedFormat = false, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = false),
                AttemptPlan("Seal Auto-Quality", relaxedFormat = true, overrideExtractorArgs = null, omitExtractorArgs = true, omitFormatSelector = true)
            )
        }

        var lastError: Exception? = null
        for ((attemptIdx, plan) in plans.withIndex()) {
            val outDir = File(workDir, "seal_out_$attemptIdx").apply { mkdirs() }
            val template = "${outDir.absolutePath}/%(title).100B.%(ext)s"
            val spec = buildCommandSpec(
                url = url,
                wantVideo = wantVideo,
                quality = quality,
                outputTemplate = template,
                tokenBundle = tokenBundle,
                proxyUrl = proxyUrl,
                ffmpegAvailable = isFfmpegReady,
                relaxedFormat = plan.relaxedFormat,
                overrideExtractorArgs = plan.overrideExtractorArgs,
                omitExtractorArgs = plan.omitExtractorArgs,
                omitFormatSelector = plan.omitFormatSelector
            )

            val request = YoutubeDLRequest(url)
            for ((flag, value) in spec.options) {
                if (value == null) request.addOption(flag) else request.addOption(flag, value)
            }

            val processId = "tb-seal-${UUID.randomUUID()}"
            onProcessId(processId)
            onProgress(10, "${plan.label} starting…")

            try {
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
                        progress > 0f && etaSec > 0L -> "${plan.label} · ${progress.toInt()}% (ETA ${etaSec}s)"
                        progress > 0f -> "${plan.label} · ${progress.toInt()}%"
                        else -> "${plan.label} extracting…"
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
            } catch (e: Exception) {
                lastError = e
                outDir.listFiles()?.forEach { it.delete() }
                Log.w(TAG, "Attempt ${attemptIdx + 1}/${plans.size} (${plan.label}) failed: ${e.message}")
                if (attemptIdx == plans.lastIndex || !isRetryableFormatOrClientError(e)) {
                    throw e
                }
                onProgress(12, "Switching to ${plans[attemptIdx + 1].label}…")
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
        val isYt = MediaLink.extractVideoId(url) != null
        val tokenBundle = PoTokenManager.getCached(context)
        val extractorCascade = if (isYt) {
            listOf(
                PoTokenManager.buildYtDlpExtractorArgs(tokenBundle),
                PoTokenManager.buildFallbackYtDlpExtractorArgs(1),
                null
            )
        } else {
            listOf(null)
        }

        for (extractorArgs in extractorCascade) {
            try {
                val req = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--no-check-formats")
                    addOption("-f", "ba[ext=m4a]/ba/b/best")
                    addOption("--get-url")
                    addOption("--get-title")
                    if (!extractorArgs.isNullOrBlank()) {
                        addOption("--extractor-args", extractorArgs)
                    }
                    if (!proxyUrl.isNullOrBlank()) {
                        addOption("--proxy", proxyUrl.trim())
                    }
                }
                val resp = YoutubeDL.getInstance().execute(req)
                val lines = resp.out.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val streamUrl = lines.firstOrNull { it.startsWith("https://") } ?: continue
                val title = lines.firstOrNull { !it.startsWith("https://") } ?: "YouTube Audio"
                val mime = if (streamUrl.contains("mime=audio%2Fwebm", ignoreCase = true)) "audio/webm" else "audio/mp4"
                return ResolvedStream(
                    streamUrl = streamUrl,
                    title = title,
                    author = "YouTube",
                    mimeType = mime,
                    gatewayName = "Seal yt-dlp" + if (tokenBundle.isFresh()) " + PO Token" else "",
                    userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE
                )
            } catch (e: Exception) {
                Log.w(TAG, "yt-dlp stream fallback attempt failed: ${e.message}")
            }
        }
        return null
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

    private fun runBundledFfmpegCommand(context: Context, cmd: List<String>, outputFile: File): Boolean {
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
            proc.inputStream.bufferedReader().use { it.readText() }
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
                return false
            }
            proc.exitValue() == 0 && outputFile.isFile && outputFile.length() >= 16_384L
        } catch (e: Exception) {
            Log.w(TAG, "Bundled FFmpeg command failed: ${e.message}")
            activeFfmpegProcess = null
            false
        }
    }

    /**
     * Muxes separate adaptive video + audio files (from YouTube adaptiveFormats) into a single playable MP4
     * using the bundled FFmpeg binary.
     */
    fun muxVideoAndAudioWithFfmpeg(
        context: Context,
        videoFile: File,
        audioFile: File,
        outputFile: File,
        title: String? = null
    ): Boolean {
        ensureInitialized(context)
        val ffmpegBin = findBundledFfmpegBinary(context) ?: return false

        // Fast zero-reencode video copy + AAC audio (handles M4A/WebM/Opus cleanly in MP4 container)
        val cmdFast = ArrayList<String>().apply {
            add(ffmpegBin.absolutePath)
            add("-y")
            add("-i"); add(videoFile.absolutePath)
            add("-i"); add(audioFile.absolutePath)
            add("-map"); add("0:v:0")
            add("-map"); add("1:a:0")
            add("-c:v"); add("copy")
            add("-c:a"); add("aac")
            add("-b:a"); add("192k")
            add("-shortest")
            add("-movflags"); add("+faststart")
            if (!title.isNullOrBlank()) {
                add("-metadata"); add("title=$title")
            }
            add(outputFile.absolutePath)
        }
        if (runBundledFfmpegCommand(context, cmdFast, outputFile)) return true

        // Fallback: direct stream copy for both tracks if AAC encoder rejected input
        outputFile.delete()
        val cmdCopy = ArrayList<String>().apply {
            add(ffmpegBin.absolutePath)
            add("-y")
            add("-i"); add(videoFile.absolutePath)
            add("-i"); add(audioFile.absolutePath)
            add("-map"); add("0:v:0")
            add("-map"); add("1:a:0")
            add("-c"); add("copy")
            add("-shortest")
            add("-movflags"); add("+faststart")
            if (!title.isNullOrBlank()) {
                add("-metadata"); add("title=$title")
            }
            add(outputFile.absolutePath)
        }
        return runBundledFfmpegCommand(context, cmdCopy, outputFile)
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
        return runBundledFfmpegCommand(context, cmd, outputFile)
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
