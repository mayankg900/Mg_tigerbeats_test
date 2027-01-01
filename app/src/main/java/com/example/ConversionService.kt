package com.example

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.queue.PersistentDownloadQueue
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Pipeline A — On-Device Media Download & Export Service.
 * - Multi-connection 2 MB byte-range parallel downloader + instant direct-stream fallback with strict magic-byte & size validation.
 * - Parallel adaptive HD video+audio fetching and 4-worker HLS segment downloader with per-segment retry.
 * - Honors custom SAF Download Folder when set in Settings, falling back cleanly to Downloads/TigerBeatsStudio.
 * - Live notification progress bar with 1-tap Cancel action and monochrome status bar icon.
 */
class ConversionService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var running = false
    private val activeCalls = Collections.synchronizedSet(HashSet<Call>())
    @Volatile private var activeYtDlpProcessId: String? = null
    @Volatile private var activeQueueJobId: String? = null
    @Volatile private var workDir: File? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        YouTubeGatewayClient.bindContext(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "TigerBeats Conversion", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
        }
    }

    private fun ensureForegroundSafe(statusText: String = "Preparing download…") {
        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(statusText, 0), fgsType)
        } catch (fgsErr: Exception) {
            Log.w("TigerBeats", "Primary FGS start fallback: ${fgsErr.message}")
            try {
                val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(statusText, 0), fallbackType)
            } catch (_: Exception) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val workId = intent.getStringExtra(EXTRA_WORK_REQUEST_ID)
            if (!workId.isNullOrBlank()) {
                PersistentDownloadQueue.mirrorAsync {
                    PersistentDownloadQueue.cancelByWorkId(applicationContext, workId)
                }
            }
            cancelCurrent()
            if (!running) {
                active = false
                update("Conversion cancelled.", 0, "cancelled", null, null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE) {
            val jobId = intent.getStringExtra(EXTRA_QUEUE_JOB_ID) ?: activeQueueJobId
            val workId = intent.getStringExtra(EXTRA_WORK_REQUEST_ID)
            if (!jobId.isNullOrBlank()) {
                PersistentDownloadQueue.mirrorAsync {
                    PersistentDownloadQueue.pause(applicationContext, jobId)
                }
            } else if (!workId.isNullOrBlank()) {
                PersistentDownloadQueue.mirrorAsync {
                    PersistentDownloadQueue.pauseByWorkId(applicationContext, workId)
                }
            }
            if (running) cancelCurrent()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESUME) {
            val jobId = intent.getStringExtra(EXTRA_QUEUE_JOB_ID)
            if (!jobId.isNullOrBlank()) {
                PersistentDownloadQueue.mirrorAsync {
                    PersistentDownloadQueue.resume(applicationContext, jobId)
                }
            }
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RETRY) {
            val jobId = intent.getStringExtra(EXTRA_QUEUE_JOB_ID)
            if (!jobId.isNullOrBlank()) {
                PersistentDownloadQueue.mirrorAsync {
                    PersistentDownloadQueue.retry(applicationContext, jobId)
                }
            }
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SAVE_PO_TOKEN) {
            PoTokenManager.save(
                context = this,
                poToken = intent.getStringExtra("gvs_po_token"),
                visitorData = intent.getStringExtra("visitor_data"),
                source = "manual_override",
                isManual = true,
                playerPoToken = intent.getStringExtra("player_po_token")
            )
            return START_NOT_STICKY
        }
        if (intent == null || intent.action != ACTION_START) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        // Always satisfy startForegroundService() contract immediately, even if another job is already running
        ensureForegroundSafe(if (running) "Conversion in progress…" else "Preparing download…")
        if (running) return START_NOT_STICKY
        running = true
        active = true
        activeQueueJobId = intent.getStringExtra(EXTRA_QUEUE_JOB_ID)?.takeIf { it.isNotBlank() }
        cancelled.set(false)

        try {
            val power = getSystemService(POWER_SERVICE) as? PowerManager
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TigerBeats:Conversion")
                wakeLock?.acquire(TimeUnit.HOURS.toMillis(2))
            }

            update("Starting on-device conversion…", 5, "running", null, null)

            val input = intent.getStringExtra("input")
            val source = intent.getStringExtra("source")
            val mode = intent.getStringExtra("mode")
            val rawQuality = intent.getIntExtra("quality", 0)
            val rawBitrate = intent.getIntExtra("bitrate", -1)
            val normalizedFormat = (mode ?: "mp3").replace("yt-", "").replace("audio-", "").replace("video-", "").lowercase(Locale.ROOT)
            val isAudioOutput = normalizedFormat in setOf("mp3", "m4a", "wav", "flac", "opus")
            val quality = if (isAudioOutput && rawBitrate in 64..320) rawBitrate else rawQuality
            val outName = intent.getStringExtra("outName")
            val proxyUrl = intent.getStringExtra("proxyUrl")
            val reqGvsPoToken = intent.getStringExtra("poToken")
            val reqPlayerPoToken = intent.getStringExtra("playerPoToken")
            val reqVisitorData = intent.getStringExtra("visitorData")
            val eqLow = intent.getFloatExtra("eqLow", 0f)
            val eqMid = intent.getFloatExtra("eqMid", 0f)
            val eqHigh = intent.getFloatExtra("eqHigh", 0f)
            val normalizeLoudness = intent.getBooleanExtra("normalizeLoudness", false)
            val sampleRateHz = intent.getIntExtra("sampleRateHz", 0)
            val artistTag = intent.getStringExtra("artist")
            val trimStartSec = intent.getDoubleExtra("trimStartSec", 0.0)
            val trimEndSec = intent.getDoubleExtra("trimEndSec", 0.0)

            executor.execute {
                process(
                    input, source, mode, quality, outName, proxyUrl,
                    reqGvsPoToken, reqPlayerPoToken, reqVisitorData,
                    eqLow, eqMid, eqHigh,
                    normalizeLoudness, sampleRateHz, artistTag, trimStartSec, trimEndSec
                )
            }
        } catch (startErr: Throwable) {
            Log.e("TigerBeats", "ConversionService startup failed: ${startErr.message}", startErr)
            running = false
            active = false
            releaseWakeLock()
            update("Failed to start conversion: ${startErr.message ?: startErr.javaClass.simpleName}", 0, "error", null, null)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun process(
        rawUrl: String?,
        source: String?,
        mode: String?,
        quality: Int,
        outputName: String?,
        proxyUrl: String?,
        reqGvsPoToken: String? = null,
        reqPlayerPoToken: String? = null,
        reqVisitorData: String? = null,
        eqLow: Float = 0f,
        eqMid: Float = 0f,
        eqHigh: Float = 0f,
        normalizeLoudness: Boolean = false,
        sampleRateHz: Int = 0,
        artistTag: String? = null,
        trimStartSec: Double = 0.0,
        trimEndSec: Double = 0.0
    ) {
        try {
            val format = (mode ?: "mp3").replace("yt-", "").replace("audio-", "").replace("video-", "").lowercase(Locale.ROOT)
            val supportedAudioFormats = setOf("mp3", "m4a", "wav", "flac", "opus")
            if (format !in supportedAudioFormats && format != "mp4") {
                throw IllegalArgumentException("Choose MP3, M4A, OPUS, WAV, FLAC, or MP4 output.")
            }
            if (source != null && Uri.parse(source).scheme != "content") {
                throw IllegalArgumentException("Choose a local file.")
            }
            val targetUrl = if (source == null) {
                MediaLink.canonicalOrQuery(rawUrl) ?: throw IllegalArgumentException("Unsupported media link or query")
            } else {
                null
            }
            if (format == "mp4") ConversionFormats.validateHeight(quality)

            val jobs = File(cacheDir, "conversion-jobs")
            jobs.listFiles { f -> f.name.matches(Regex("[0-9a-f-]{36}")) }?.forEach { deleteTree(it) }
            val dir = File(jobs, UUID.randomUUID().toString())
            workDir = dir
            if (!dir.mkdirs()) {
                throw IllegalStateException("Temporary storage is unavailable. Free up device space and try again.")
            }

            val title: String
            val outputFile: File
            val outMime: String
            val outExt: String

            if (source != null) {
                val uri = Uri.parse(source)
                title = displayName(uri)
                val srcExt = extensionNoDot(title).ifBlank { if (format == "mp4") "mp4" else "m4a" }
                val rawCopy = File(dir, "input_local.$srcExt")
                update("Reading local media…", 18, "running", null, null)
                copyInput(uri, rawCopy)
                checkCancelled()

                val targetExt = format
                val transcoded = File(dir, "transcoded.$targetExt")
                val bitrate = if (format in supportedAudioFormats && quality in 64..320) quality else 320
                val hasEq = SealYtDlpEngine.buildThreeBandEqFilter(eqLow, eqMid, eqHigh) != null
                val hasStudioDsp = hasEq || normalizeLoudness || sampleRateHz > 0 || !artistTag.isNullOrBlank() || trimStartSec > 0.05 || trimEndSec > 0.25
                val canTryNativeM4aFirst = format == "m4a" && !hasStudioDsp &&
                    ConversionPriorityMemory.preferredId(this, ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A) ==
                    ConversionPriorityMemory.ROUTE_NATIVE_EXTRACTOR

                var localResult: DownloadedMedia? = null
                if (canTryNativeM4aFirst) {
                    update("Extracting M4A audio track…", 35, "running", null, null)
                    val extractedM4a = File(dir, "extracted_audio.m4a")
                    if (extractAudioTrackNative(rawCopy, extractedM4a)) {
                        ConversionPriorityMemory.recordSuccess(
                            this,
                            ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A,
                            ConversionPriorityMemory.ROUTE_NATIVE_EXTRACTOR
                        )
                        localResult = DownloadedMedia(extractedM4a, title, "audio/mp4", "m4a")
                    } else if (!cancelled.get()) {
                        ConversionPriorityMemory.recordFailure(
                            this,
                            ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A,
                            ConversionPriorityMemory.ROUTE_NATIVE_EXTRACTOR
                        )
                    }
                }

                if (localResult == null) {
                    val ffprobeResult = SealYtDlpEngine.probeMediaWithBundledFfprobe(this, rawCopy)
                    val needsDownscale = format == "mp4" && quality > 0 && (ffprobeResult?.height ?: 0) > quality
                    val useStreamCopy = SealYtDlpEngine.canStreamCopyToFormat(
                        targetFormat = format,
                        probe = ffprobeResult,
                        inputExt = srcExt,
                        hasDsp = hasStudioDsp,
                        needsDownscale = needsDownscale
                    )
                    val convertLabel = if (useStreamCopy) {
                        "FFmpeg Stream-Copy Fast ${targetExt.uppercase(Locale.ROOT)}…"
                    } else {
                        "FFmpeg converting to ${targetExt.uppercase(Locale.ROOT)}…"
                    }
                    update(convertLabel, 28, "running", null, null)
                    val didTranscode = SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(
                        context = this,
                        inputFile = rawCopy,
                        outputFile = transcoded,
                        targetFormat = format,
                        bitrateKbps = bitrate,
                        title = stripExtension(title),
                        eqLow = eqLow,
                        eqMid = eqMid,
                        eqHigh = eqHigh,
                        maxHeight = if (format == "mp4") quality else 0,
                        normalizeLoudness = normalizeLoudness,
                        sampleRateHz = sampleRateHz,
                        artist = artistTag,
                        trimStartSec = trimStartSec,
                        trimEndSec = trimEndSec,
                        onProgress = { ffPct, ffMsg ->
                            if (!cancelled.get()) {
                                val mapped = (28 + (ffPct * 0.65f).toInt()).coerceIn(28, 93)
                                update(ffMsg, mapped, "running", null, null)
                            }
                        },
                        isCancelled = { cancelled.get() },
                        mediaProbe = ffprobeResult
                    )
                    if (didTranscode) {
                        if (format == "m4a" && !hasEq) {
                            ConversionPriorityMemory.recordSuccess(
                                this,
                                ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A,
                                ConversionPriorityMemory.ROUTE_FFMPEG
                            )
                        }
                        localResult = DownloadedMedia(transcoded, title, mimeForExtension(targetExt), targetExt)
                    } else if (format in supportedAudioFormats) {
                        if (format == "m4a" && !hasEq && !cancelled.get()) {
                            ConversionPriorityMemory.recordFailure(
                                this,
                                ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A,
                                ConversionPriorityMemory.ROUTE_FFMPEG
                            )
                        }
                        val ffErr = SealYtDlpEngine.getLastFfmpegError()
                        // If FFmpeg actually executed and exited non-zero, fail loudly with the exact stderr tail.
                        if (hasFfmpegNonZeroExit(ffErr)) {
                            val loudMsg = formatFfmpegFailureMessage(format, ffErr)
                            Log.w("TigerBeats", loudMsg)
                            throw IllegalStateException(loudMsg)
                        }
                        // Honest native Android fallback for M4A only (genuine AAC-in-M4A remux when FFmpeg is unavailable and no DSP requested).
                        val extractedM4a = File(dir, "extracted_audio.m4a")
                        if (format == "m4a" && !hasStudioDsp && !canTryNativeM4aFirst && extractAudioTrackNative(rawCopy, extractedM4a)) {
                            ConversionPriorityMemory.recordSuccess(
                                this,
                                ConversionPriorityMemory.BUCKET_LOCAL_AUDIO_M4A,
                                ConversionPriorityMemory.ROUTE_NATIVE_EXTRACTOR
                            )
                            localResult = DownloadedMedia(extractedM4a, title, "audio/mp4", "m4a")
                        } else {
                            val loudMsg = formatFfmpegFailureMessage(format, ffErr)
                            Log.w("TigerBeats", loudMsg)
                            throw IllegalStateException(loudMsg)
                        }
                    } else {
                        val ffErr = SealYtDlpEngine.getLastFfmpegError()
                        val loudMsg = formatFfmpegFailureMessage("mp4", ffErr)
                        Log.w("TigerBeats", loudMsg)
                        throw IllegalStateException(loudMsg)
                    }
                }
                outputFile = localResult.file
                outExt = localResult.extension
                outMime = localResult.mimeType
            } else {
                val safeRawTarget = targetUrl ?: throw IllegalStateException("No target URL or query provided.")
                val detectedPlatform = MediaLink.detectPlatform(safeRawTarget)
                val wantVideo = format == "mp4"
                val rvSettings = ReVancedEngine.getSettings(this)
                val hasExplicitPoToken = !reqGvsPoToken.isNullOrBlank() || !reqPlayerPoToken.isNullOrBlank()

                var resolvedMeta: MultiPlatformMusicResolver.ResolvedTrackMeta? = null
                var activeTargetUrl = safeRawTarget
                var videoId = MediaLink.extractVideoId(activeTargetUrl)

                fun resolveAndMatchToYouTube(platform: MediaLink.Platform, raw: String): Boolean {
                    val label = if (platform == MediaLink.Platform.SEARCH_QUERY) "song" else platform.displayName
                    update("🎵 Resolving $label track…", 4, "running", null, null)
                    val meta = MultiPlatformMusicResolver.resolveTrackMetadata(raw, proxyUrl)
                        ?: if (platform == MediaLink.Platform.SEARCH_QUERY) {
                            MultiPlatformMusicResolver.ResolvedTrackMeta(
                                platform = platform,
                                title = raw.take(140),
                                searchQuery = raw.take(140)
                            )
                        } else {
                            return false
                        }
                    checkCancelled()
                    val matchedVid = MultiPlatformMusicResolver.matchToYouTubeVideoId(meta, proxyUrl, context = this)
                        ?: return false
                    resolvedMeta = meta
                    videoId = matchedVid
                    activeTargetUrl = "https://www.youtube.com/watch?v=$matchedVid"
                    Log.i("TigerBeats", "Matched ${platform.displayName} [${meta.title}] -> YouTube:$matchedVid")
                    return true
                }

                if (MediaLink.isMetadataOnlyMusicPlatform(detectedPlatform, safeRawTarget)) {
                    if (!resolveAndMatchToYouTube(detectedPlatform, safeRawTarget)) {
                        throw IllegalStateException("Could not resolve ${detectedPlatform.displayName} track to a matching official stream. Try pasting the song name or YouTube link.")
                    }
                }

                val effectivePlatform = if (videoId != null && detectedPlatform != MediaLink.Platform.YOUTUBE) {
                    detectedPlatform
                } else {
                    detectedPlatform
                }
                val engineBucket = ConversionPriorityMemory.platformEngineBucket(effectivePlatform, wantVideo)

                fun engineDisplayName(engineId: String): String = when (engineId) {
                    ConversionPriorityMemory.ENGINE_NEWPIPE -> "NewPipe"
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO -> "YTDLnis Turbo"
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP -> "Seal yt-dlp"
                    else -> "Gateway"
                }

                fun runQuadraCascade(
                    cascadeUrl: String,
                    cascadeVideoId: String?,
                    cascadeBucket: String,
                    cascadeOrder: List<String>,
                    metaOverride: MultiPlatformMusicResolver.ResolvedTrackMeta?
                ): DownloadedMedia {
                    val preferredCoverUrl = metaOverride?.coverArtUrl
                    val effectiveArtist = artistTag?.takeIf { it.isNotBlank() }
                        ?: metaOverride?.artist?.takeIf { it.isNotBlank() }
                    val effectiveTitleOverride = metaOverride?.title?.takeIf { it.isNotBlank() }

                    // Fetch original platform cover art (fallback: YouTube thumbnail) IN PARALLEL.
                    val artworkExecutor = if (!wantVideo && (format == "mp3" || format == "m4a") &&
                        (!preferredCoverUrl.isNullOrBlank() || cascadeVideoId != null)
                    ) {
                        Executors.newSingleThreadExecutor()
                    } else {
                        null
                    }
                    val coverArtworkFuture = if (artworkExecutor != null) {
                        artworkExecutor.submit(Callable {
                            try {
                                fetchCoverArtworkFromUrl(preferredCoverUrl, cascadeVideoId, proxyUrl, dir)
                            } catch (_: Exception) {
                                null
                            }
                        })
                    } else {
                        null
                    }
                    var coverArtResolved = false
                    var cachedCoverArt: File? = null
                    fun resolveCoverArtworkFast(): File? {
                        if (coverArtResolved) return cachedCoverArt
                        coverArtResolved = true
                        if (coverArtworkFuture == null) return null
                        cachedCoverArt = try {
                            coverArtworkFuture.get(2_200L, TimeUnit.MILLISECONDS)
                        } catch (_: Exception) {
                            coverArtworkFuture.cancel(true)
                            null
                        } finally {
                            artworkExecutor?.shutdownNow()
                        }
                        return cachedCoverArt
                    }

                    val hasAudioDsp = SealYtDlpEngine.buildThreeBandEqFilter(eqLow, eqMid, eqHigh) != null ||
                        normalizeLoudness || sampleRateHz > 0 || !effectiveArtist.isNullOrBlank() || trimStartSec > 0.05 || trimEndSec > 0.25
                    val hasVideoDsp = normalizeLoudness || !effectiveArtist.isNullOrBlank() || trimStartSec > 0.05 || trimEndSec > 0.25
                    val needsVideoTranscode: (DownloadedMedia) -> Boolean = { media ->
                        wantVideo && (!media.extension.equals("mp4", ignoreCase = true) || hasVideoDsp)
                    }
                    val finalizeMedia: (DownloadedMedia) -> DownloadedMedia = { rawMedia ->
                        val media = if (effectiveTitleOverride != null) {
                            rawMedia.copy(title = effectiveTitleOverride)
                        } else {
                            rawMedia
                        }
                        val coverArt = if (!wantVideo) resolveCoverArtworkFast() else null
                        val needsAudioTranscode = !wantVideo && (!media.extension.equals(format, ignoreCase = true) || hasAudioDsp || coverArt != null)
                        when {
                            needsAudioTranscode -> maybeTranscodeAudioFormat(
                                media, format, quality, dir, eqLow, eqMid, eqHigh,
                                normalizeLoudness, sampleRateHz, effectiveArtist, trimStartSec, trimEndSec,
                                artworkFile = coverArt
                            )
                            needsVideoTranscode(media) -> maybeTranscodeVideoToMp4(
                                media, quality, dir, normalizeLoudness, effectiveArtist, trimStartSec, trimEndSec
                            )
                            else -> media
                        }
                    }

                    fun executeEngine(engineId: String, isPrimary: Boolean): DownloadedMedia {
                        return when (engineId) {
                            ConversionPriorityMemory.ENGINE_NEWPIPE -> {
                                val npRes = downloadFromNewPipe(cascadeUrl, wantVideo, quality, proxyUrl, dir)
                                finalizeMedia(npRes)
                            }
                            ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO -> {
                                val turboRes = runSealBackupDownload(
                                    cascadeUrl, wantVideo, quality, proxyUrl, dir,
                                    reason = if (isPrimary) "YTDLnis Turbo Engine" else "Backup YTDLnis Turbo",
                                    reqGvsPoToken = reqGvsPoToken,
                                    reqPlayerPoToken = reqPlayerPoToken,
                                    reqVisitorData = reqVisitorData,
                                    turboMode = true,
                                    targetContainerExt = format
                                )
                                finalizeMedia(turboRes)
                            }
                            ConversionPriorityMemory.ENGINE_SEAL_YTDLP -> {
                                val sealRes = runSealBackupDownload(
                                    cascadeUrl, wantVideo, quality, proxyUrl, dir,
                                    reason = if (isPrimary) "MGarmac-o Fast Engine" else "Backup Fast Engine",
                                    reqGvsPoToken = reqGvsPoToken,
                                    reqPlayerPoToken = reqPlayerPoToken,
                                    reqVisitorData = reqVisitorData,
                                    turboMode = false,
                                    targetContainerExt = format
                                )
                                finalizeMedia(sealRes)
                            }
                            else -> {
                                val fast = if (cascadeVideoId != null) {
                                    downloadFromYouTube(cascadeVideoId, wantVideo, quality, proxyUrl, dir)
                                } else {
                                    downloadFromDirectOrHls(cascadeUrl, wantVideo, quality, proxyUrl, dir)
                                }
                                finalizeMedia(fast)
                            }
                        }
                    }

                    return try {
                        val failureReasons = ArrayList<Pair<String, Exception>>()
                        var winner: DownloadedMedia? = null
                        for ((idx, engineId) in cascadeOrder.withIndex()) {
                            checkCancelled()
                            val engineStartMs = android.os.SystemClock.elapsedRealtime()
                            try {
                                val res = executeEngine(engineId, isPrimary = idx == 0)
                                val elapsedMs = (android.os.SystemClock.elapsedRealtime() - engineStartMs).coerceAtLeast(1L)
                                ConversionPriorityMemory.recordSuccess(this, cascadeBucket, engineId, elapsedMs)
                                winner = res
                                break
                            } catch (e: CancelledException) {
                                throw e
                            } catch (err: Exception) {
                                if (cancelled.get()) throw CancelledException()
                                ConversionPriorityMemory.recordFailure(this, cascadeBucket, engineId)
                                failureReasons.add(engineId to err)
                                val nextId = cascadeOrder.getOrNull(idx + 1)
                                if (nextId != null) {
                                    Log.w(
                                        "TigerBeats",
                                        "Engine ($engineId) failed (${err.message}); switching automatically to $nextId"
                                    )
                                }
                            }
                        }
                        winner ?: run {
                            val combined = failureReasons.joinToString(" | ") { (id, err) ->
                                val isFfmpeg = ConversionFailure.classify(err) == ConversionFailure.FFMPEG
                                val msg = err.message?.trim().orEmpty().let { if (isFfmpeg) it else it.take(110) }
                                "${engineDisplayName(id)}: ${msg.ifEmpty { "failed" }}"
                            }.ifEmpty { "Conversion failed" }
                            val primaryCause = failureReasons.firstOrNull {
                                ConversionFailure.classify(it.second) == ConversionFailure.FFMPEG
                            }?.second ?: failureReasons.firstOrNull()?.second
                            throw IllegalStateException(combined, primaryCause)
                        }
                    } finally {
                        coverArtworkFuture?.cancel(true)
                        artworkExecutor?.shutdownNow()
                    }
                }

                val isNativeScOrBc = (detectedPlatform == MediaLink.Platform.SOUNDCLOUD ||
                    detectedPlatform == MediaLink.Platform.BANDCAMP) && videoId == null

                val engineOrder = resolveQuadraEngineOrder(
                    context = this,
                    engineBucket = engineBucket,
                    downloadEngineMode = rvSettings.downloadEngineMode,
                    preferYtDlpEngine = rvSettings.preferYtDlpEngine,
                    hasExplicitPoToken = hasExplicitPoToken,
                    isYouTube = (videoId != null),
                    platform = if (videoId != null) MediaLink.Platform.YOUTUBE else detectedPlatform
                )

                val downloaded = try {
                    runQuadraCascade(activeTargetUrl, videoId, engineBucket, engineOrder, resolvedMeta)
                } catch (primaryErr: Exception) {
                    if (isNativeScOrBc && !cancelled.get()) {
                        Log.w("TigerBeats", "${detectedPlatform.displayName} native engines failed; attempting metadata-match fallback")
                        if (resolveAndMatchToYouTube(detectedPlatform, safeRawTarget) && videoId != null) {
                            val ytOrder = resolveQuadraEngineOrder(
                                context = this,
                                engineBucket = engineBucket,
                                downloadEngineMode = rvSettings.downloadEngineMode,
                                preferYtDlpEngine = rvSettings.preferYtDlpEngine,
                                hasExplicitPoToken = hasExplicitPoToken,
                                isYouTube = true,
                                platform = MediaLink.Platform.YOUTUBE
                            )
                            runQuadraCascade(activeTargetUrl, videoId, engineBucket, ytOrder, resolvedMeta)
                        } else {
                            throw primaryErr
                        }
                    } else {
                        throw primaryErr
                    }
                }
                title = downloaded.title
                outputFile = downloaded.file
                outMime = downloaded.mimeType
                outExt = downloaded.extension
            }

            checkCancelled()
            if (!outputFile.isFile || outputFile.length() < MIN_VALID_MEDIA_BYTES) {
                throw IllegalStateException("The site did not provide a compatible ${format.uppercase(Locale.ROOT)} stream (incomplete response).")
            }

            var verifiedBadge = ""
            if (format == "mp4") {
                update("Verifying MP4 video & audio tracks…", 94, "running", null, null)
                val videoReport = VideoIntegrityVerifier.verifyVideoFile(
                    file = outputFile,
                    requireAudio = (source == null)
                )
                if (!videoReport.valid) {
                    throw IllegalStateException(
                        "YouTube MP4 verification failed: ${videoReport.errorReason ?: "corrupt or incomplete video"}"
                    )
                }
                verifiedBadge = videoReport.formatBadge()
            }

            val requested = outputName?.trim().takeIf { !it.isNullOrEmpty() } ?: title
            val finalName = "${safeName(stripExtension(requested))}.$outExt"
            val sizeBytes = outputFile.length()
            val sizeLabel = CorsRangeWebViewInterceptor.formatBytes(sizeBytes)
            val folderLabel = DownloadFolderStore.getLabel(this)
            val badgePart = if (verifiedBadge.isNotEmpty()) "$verifiedBadge · " else ""
            update("Saving $badgePart$sizeLabel to $folderLabel…", 96, "running", null, null)
            val saved = saveToDownloads(outputFile, finalName, outMime)
                ?: throw IllegalStateException("Android could not save the file to Downloads.")
            remember(saved, finalName, format, sizeBytes)
            update("Completed · $badgePart$sizeLabel · $folderLabel/$finalName", 100, "complete", saved.toString(), finalName)
        } catch (_: CancelledException) {
            update("Download cancelled.", 0, "cancelled", null, null)
        } catch (e: Exception) {
            Log.w("TigerBeats", "Conversion stopped: ${e.javaClass.simpleName}: ${e.message}")
            if (cancelled.get()) {
                update("Conversion cancelled.", 0, "cancelled", null, null)
            } else {
                update(ConversionFailure.formatDetailedError(e), 0, "error", null, null)
            }
        } finally {
            activeYtDlpProcessId = null
            activeQueueJobId = null
            deleteTree(workDir)
            workDir = null
            cancelActiveCalls()
            running = false
            active = false
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun mimeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "mp4" -> "video/mp4"
        else -> "audio/mpeg"
    }

    private fun maybeTranscodeAudioFormat(
        raw: DownloadedMedia,
        targetFormat: String,
        quality: Int,
        dir: File,
        eqLow: Float = 0f,
        eqMid: Float = 0f,
        eqHigh: Float = 0f,
        normalizeLoudness: Boolean = false,
        sampleRateHz: Int = 0,
        artistTag: String? = null,
        trimStartSec: Double = 0.0,
        trimEndSec: Double = 0.0,
        artworkFile: File? = null
    ): DownloadedMedia {
        checkCancelled()
        val fmt = targetFormat.lowercase(Locale.ROOT)
        val dest = File(dir, "encoded_track.$fmt")
        val bitrate = if (quality in 64..320) quality else 320
        val eqSuffix = buildString {
            if (SealYtDlpEngine.buildThreeBandEqFilter(eqLow, eqMid, eqHigh) != null) append(" + EQ")
            if (normalizeLoudness) append(" + -14 LUFS")
            if (trimStartSec > 0.05 || trimEndSec > 0.25) append(" + Trim")
            if (artworkFile != null && (fmt == "mp3" || fmt == "m4a")) append(" + Art")
        }
        val ffprobeResult = SealYtDlpEngine.probeMediaWithBundledFfprobe(this, raw.file)
        val hasCustomDsp = SealYtDlpEngine.buildThreeBandEqFilter(eqLow, eqMid, eqHigh) != null ||
            normalizeLoudness || sampleRateHz > 0 || trimStartSec > 0.05 || trimEndSec > 0.25
        val useStreamCopy = SealYtDlpEngine.canStreamCopyToFormat(
            targetFormat = fmt,
            probe = ffprobeResult,
            inputExt = raw.extension,
            hasDsp = hasCustomDsp
        )
        val rateLabel = if (fmt == "wav" || fmt == "flac") fmt.uppercase(Locale.ROOT) else "${bitrate}k ${fmt.uppercase(Locale.ROOT)}"
        val stageLabel = if (useStreamCopy) {
            "FFmpeg Stream-Copy Fast $rateLabel$eqSuffix…"
        } else {
            "FFmpeg encoding $rateLabel$eqSuffix…"
        }
        update(stageLabel, 74, "running", null, null)
        var ok = SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(
            context = this,
            inputFile = raw.file,
            outputFile = dest,
            targetFormat = fmt,
            bitrateKbps = bitrate,
            title = raw.title,
            eqLow = eqLow,
            eqMid = eqMid,
            eqHigh = eqHigh,
            normalizeLoudness = normalizeLoudness,
            sampleRateHz = sampleRateHz,
            artist = artistTag,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            artworkFile = artworkFile,
            onProgress = { ffPct, ffMsg ->
                if (!cancelled.get()) {
                    val mapped = (74 + (ffPct * 0.20f).toInt()).coerceIn(74, 94)
                    update(ffMsg, mapped, "running", null, null)
                }
            },
            isCancelled = { cancelled.get() },
            mediaProbe = ffprobeResult
        )
        if (!ok && !cancelled.get() && !SealYtDlpEngine.isFfmpegVerified && SealYtDlpEngine.repairFfmpegIfNeeded(this, forceFullReextract = true)) {
            dest.delete()
            ok = SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(
                context = this,
                inputFile = raw.file,
                outputFile = dest,
                targetFormat = fmt,
                bitrateKbps = bitrate,
                title = raw.title,
                eqLow = eqLow,
                eqMid = eqMid,
                eqHigh = eqHigh,
                normalizeLoudness = normalizeLoudness,
                sampleRateHz = sampleRateHz,
                artist = artistTag,
                trimStartSec = trimStartSec,
                trimEndSec = trimEndSec,
                artworkFile = artworkFile,
                onProgress = { ffPct, ffMsg ->
                    if (!cancelled.get()) {
                        val mapped = (74 + (ffPct * 0.20f).toInt()).coerceIn(74, 94)
                        update(ffMsg, mapped, "running", null, null)
                    }
                },
                isCancelled = { cancelled.get() },
                mediaProbe = ffprobeResult
            )
        }
        if (ok) {
            raw.file.delete()
            return DownloadedMedia(dest, raw.title, mimeForExtension(fmt), fmt)
        }
        val ffErr = SealYtDlpEngine.getLastFfmpegError()
        // Never mask an explicit non-zero FFmpeg exit code with a silent fallback.
        if (!hasFfmpegNonZeroExit(ffErr) && fmt == "m4a" && !hasCustomDsp && !cancelled.get()) {
            dest.delete()
            if (extractAudioTrackNative(raw.file, dest) &&
                VideoIntegrityVerifier.verifyAudioFile(dest, expectedExtension = "m4a", minBytes = MIN_VALID_MEDIA_BYTES).valid
            ) {
                raw.file.delete()
                return DownloadedMedia(dest, raw.title, mimeForExtension("m4a"), "m4a")
            }
            dest.delete()
        }
        dest.delete()
        val loudMsg = formatFfmpegFailureMessage(fmt, ffErr)
        Log.w("TigerBeats", loudMsg)
        throw IllegalStateException(loudMsg)
    }

    /**
     * Fetches the YouTube video's JPEG cover thumbnail with a short 2.5s timeout so MP3/M4A exports
     * get crisp embedded album art without ever slowing down or failing a conversion.
     */
    /**
     * Fetches original platform cover art (Spotify, Apple Music, Deezer, JioSaavn, Shazam, etc.)
     * over SSRF-safe HTTPS with JPEG/PNG magic-byte verification, falling back to YouTube thumbnail.
     */
    private fun fetchCoverArtworkFromUrl(
        coverUrl: String?,
        fallbackVideoId: String?,
        proxyUrl: String?,
        dir: File
    ): File? {
        val safeCoverUrl = MediaLink.canonicalOrDirectMedia(coverUrl)
        if (safeCoverUrl != null && !cancelled.get()) {
            try {
                val artClient = YouTubeGatewayClient.buildClient(proxyUrl).newBuilder()
                    .connectTimeout(3_000, TimeUnit.MILLISECONDS)
                    .readTimeout(3_000, TimeUnit.MILLISECONDS)
                    .build()
                val req = Request.Builder()
                    .url(safeCoverUrl)
                    .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                    .build()
                artClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes()
                        if (bytes != null && bytes.size in 1_024..5_000_000) {
                            val isJpeg = (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8
                            val isPng = (bytes[0].toInt() and 0xFF) == 0x89 &&
                                (bytes[1].toInt() and 0xFF) == 0x50 &&
                                (bytes[2].toInt() and 0xFF) == 0x4E &&
                                (bytes[3].toInt() and 0xFF) == 0x47
                            if (isJpeg || isPng) {
                                val ext = if (isPng) "png" else "jpg"
                                val dest = File(dir, "platform_cover.$ext")
                                dest.writeBytes(bytes)
                                return dest
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Fall back to YouTube thumbnail cleanly
            }
        }
        return fallbackVideoId?.let { fetchYoutubeCoverArtwork(it, proxyUrl, dir) }
    }

    private fun fetchYoutubeCoverArtwork(videoId: String, proxyUrl: String?, dir: File): File? {
        if (videoId.isBlank()) return null
        val dest = File(dir, "yt_cover_$videoId.jpg")
        val urls = listOf(
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
        )
        val artClient = YouTubeGatewayClient.buildClient(proxyUrl).newBuilder()
            .connectTimeout(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        for (artUrl in urls) {
            if (cancelled.get()) return null
            try {
                val req = Request.Builder()
                    .url(artUrl)
                    .header("User-Agent", YouTubeGatewayClient.UA_CHROME_MOBILE)
                    .build()
                artClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes()
                        if (bytes != null && bytes.size in 1_024..4_000_000) {
                            // Verify JPEG magic bytes (FF D8)
                            if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8) {
                                dest.writeBytes(bytes)
                                return dest
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Non-fatal: continue to next fallback or proceed without embedded artwork
            }
        }
        return null
    }

    private fun maybeTranscodeVideoToMp4(
        raw: DownloadedMedia,
        maxHeight: Int,
        dir: File,
        normalizeLoudness: Boolean = false,
        artistTag: String? = null,
        trimStartSec: Double = 0.0,
        trimEndSec: Double = 0.0
    ): DownloadedMedia {
        checkCancelled()
        val dest = File(dir, "encoded_video.mp4")
        val ffprobeResult = SealYtDlpEngine.probeMediaWithBundledFfprobe(this, raw.file)
        val hasVideoDsp = normalizeLoudness || trimStartSec > 0.05 || trimEndSec > 0.25
        val needsDownscale = maxHeight > 0 && (ffprobeResult?.height ?: 0) > maxHeight
        val useStreamCopy = SealYtDlpEngine.canStreamCopyToFormat(
            targetFormat = "mp4",
            probe = ffprobeResult,
            inputExt = raw.extension,
            hasDsp = hasVideoDsp,
            needsDownscale = needsDownscale
        )
        val stageLabel = if (useStreamCopy) {
            "FFmpeg Stream-Copy Fast MP4…"
        } else {
            "FFmpeg converting video to MP4…"
        }
        update(stageLabel, 82, "running", null, null)
        var ok = SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(
            context = this,
            inputFile = raw.file,
            outputFile = dest,
            targetFormat = "mp4",
            title = raw.title,
            maxHeight = maxHeight,
            normalizeLoudness = normalizeLoudness,
            artist = artistTag,
            trimStartSec = trimStartSec,
            trimEndSec = trimEndSec,
            onProgress = { ffPct, ffMsg ->
                if (!cancelled.get()) {
                    val mapped = (82 + (ffPct * 0.12f).toInt()).coerceIn(82, 94)
                    update(ffMsg, mapped, "running", null, null)
                }
            },
            isCancelled = { cancelled.get() },
            mediaProbe = ffprobeResult
        )
        if (!ok && !cancelled.get() && SealYtDlpEngine.repairFfmpegIfNeeded(this, forceFullReextract = !SealYtDlpEngine.isFfmpegVerified)) {
            dest.delete()
            ok = SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(
                context = this,
                inputFile = raw.file,
                outputFile = dest,
                targetFormat = "mp4",
                title = raw.title,
                maxHeight = maxHeight,
                normalizeLoudness = normalizeLoudness,
                artist = artistTag,
                trimStartSec = trimStartSec,
                trimEndSec = trimEndSec,
                onProgress = { ffPct, ffMsg ->
                    if (!cancelled.get()) {
                        val mapped = (82 + (ffPct * 0.12f).toInt()).coerceIn(82, 94)
                        update(ffMsg, mapped, "running", null, null)
                    }
                },
                isCancelled = { cancelled.get() },
                mediaProbe = ffprobeResult
            )
        }
        return if (ok) {
            raw.file.delete()
            DownloadedMedia(dest, raw.title, "video/mp4", "mp4")
        } else {
            dest.delete()
            val loudMsg = formatFfmpegFailureMessage("mp4", SealYtDlpEngine.getLastFfmpegError())
            Log.w("TigerBeats", loudMsg)
            throw IllegalStateException(loudMsg)
        }
    }

    private fun runSealBackupDownload(
        url: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        dir: File,
        reason: String,
        reqGvsPoToken: String? = null,
        reqPlayerPoToken: String? = null,
        reqVisitorData: String? = null,
        turboMode: Boolean = false,
        targetContainerExt: String? = null
    ): DownloadedMedia {
        checkCancelled()
        val isYt = MediaLink.extractVideoId(url) != null
        val cached = if (isYt) PoTokenManager.getCached(this) else null
        // Never block cookieless android_vr for 4.5s waiting on headless WebView PO minting;
        // use any cached token immediately and warm a fresh token asynchronously in the background.
        if (isYt && cached != null && !cached.isFresh() && reqGvsPoToken.isNullOrBlank() && reqPlayerPoToken.isNullOrBlank()) {
            PoTokenManager.mintPoTokenAsync(this)
        }
        val tokenBundle = if (isYt) {
            PoTokenManager.mergeOverrides(cached, reqGvsPoToken, reqPlayerPoToken, reqVisitorData)
        } else {
            null
        }
        checkCancelled()
        val startNote = if (turboMode) "Starting YTDLnis Turbo…" else "Starting yt-dlp…"
        update("$reason · $startNote", 6, "running", null, null)
        val result = SealYtDlpEngine.downloadWithYtDlp(
            context = this,
            url = url,
            wantVideo = wantVideo,
            quality = quality,
            proxyUrl = proxyUrl,
            workDir = dir,
            tokenBundle = tokenBundle,
            onProcessId = { pid -> activeYtDlpProcessId = pid },
            onProgress = { pct, msg ->
                if (!cancelled.get()) {
                    update(msg, pct, "running", null, null)
                }
            },
            isCancelled = { cancelled.get() },
            turboMode = turboMode,
            targetContainerExt = targetContainerExt
        )
        activeYtDlpProcessId = null
        return DownloadedMedia(result.file, result.title, result.mimeType, result.extension)
    }

    private data class DownloadedMedia(
        val file: File,
        val title: String,
        val mimeType: String,
        val extension: String
    )

    private fun downloadFromNewPipe(
        targetUrl: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        dir: File
    ): DownloadedMedia {
        update("Extracting stream via NewPipe Native…", 4, "running", null, null)
        val extracted = NewPipeExtractorEngine.extractYouTubeMedia(
            urlOrVideoId = targetUrl,
            wantVideo = wantVideo,
            quality = quality,
            proxyUrl = proxyUrl
        )
        val candidate = extracted.resolvedStream
        val client = YouTubeGatewayClient.buildDownloadClient(proxyUrl)
        val candidateFile = File(dir, "newpipe_cand.tmp")
        try {
            if (candidate.mimeType.contains("mpegurl") || candidate.streamUrl.contains(".m3u8", ignoreCase = true)) {
                return downloadHlsPlaylist(
                    client,
                    candidate.streamUrl,
                    candidate.userAgent,
                    candidate.title,
                    if (wantVideo) quality else 0,
                    dir,
                    wantVideo
                )
            }
            if (wantVideo && !candidate.pairedAudioUrl.isNullOrBlank()) {
                val vidTmp = File(dir, "newpipe_vid.tmp")
                val audTmp = File(dir, "newpipe_aud.tmp")
                val pairPool = Executors.newFixedThreadPool(2)
                try {
                    val vidFuture = pairPool.submit(Callable {
                        downloadChunkedOrDirect(
                            client = client,
                            rawUrl = candidate.streamUrl,
                            userAgent = candidate.userAgent,
                            knownLength = candidate.contentLength,
                            dest = vidTmp,
                            label = "HD Video via ${candidate.gatewayName}",
                            reportProgress = true
                        )
                    })
                    val audFuture = pairPool.submit(Callable {
                        downloadChunkedOrDirect(
                            client = client,
                            rawUrl = candidate.pairedAudioUrl,
                            userAgent = candidate.userAgent,
                            knownLength = candidate.pairedAudioContentLength,
                            dest = audTmp,
                            label = "Audio via ${candidate.gatewayName}",
                            reportProgress = false
                        )
                    })
                    val vidWritten = try { vidFuture.get() } catch (e: ExecutionException) { throw (e.cause as? Exception) ?: e }
                    val audWritten = try { audFuture.get() } catch (e: ExecutionException) { throw (e.cause as? Exception) ?: e }
                    if (vidWritten >= MIN_VALID_MEDIA_BYTES && audWritten >= MIN_VALID_MEDIA_BYTES) {
                        val muxedFile = File(dir, "newpipe_hd.mp4")
                        update("Muxing HD video + audio…", 90, "running", null, null)
                        val muxStrategies = ConversionPriorityMemory.prioritize(
                            this,
                            ConversionPriorityMemory.BUCKET_HD_MUX,
                            listOf(
                                ConversionPriorityMemory.MUX_FFMPEG_COPY,
                                ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC,
                                ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER
                            )
                        ) { it }
                        var ok = false
                        for (muxId in muxStrategies) {
                            checkCancelled()
                            muxedFile.delete()
                            val worked = when (muxId) {
                                ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER ->
                                    muxVideoAndAudioNative(vidTmp, audTmp, muxedFile)
                                else ->
                                    SealYtDlpEngine.runFfmpegMuxStrategy(
                                        context = this,
                                        strategyId = muxId,
                                        videoFile = vidTmp,
                                        audioFile = audTmp,
                                        outputFile = muxedFile,
                                        title = candidate.title,
                                        isCancelled = { cancelled.get() }
                                    )
                            }
                            val verifiedOk = worked && VideoIntegrityVerifier.verifyVideoFile(muxedFile, requireAudio = true).valid
                            if (verifiedOk) {
                                ConversionPriorityMemory.recordSuccess(this, ConversionPriorityMemory.BUCKET_HD_MUX, muxId)
                                ok = true
                                break
                            } else {
                                muxedFile.delete()
                                if (!cancelled.get()) {
                                    ConversionPriorityMemory.recordFailure(this, ConversionPriorityMemory.BUCKET_HD_MUX, muxId)
                                }
                            }
                        }
                        if (ok) {
                            return DownloadedMedia(muxedFile, candidate.title, "video/mp4", "mp4")
                        }
                    }
                    throw IllegalStateException("NewPipe HD mux unavailable.")
                } finally {
                    pairPool.shutdownNow()
                    vidTmp.delete()
                    audTmp.delete()
                }
            }

            val totalWritten = downloadChunkedOrDirect(
                client = client,
                rawUrl = candidate.streamUrl,
                userAgent = candidate.userAgent,
                knownLength = candidate.contentLength,
                dest = candidateFile,
                label = "Turbo download via ${candidate.gatewayName}"
            )
            if (totalWritten >= MIN_VALID_MEDIA_BYTES) {
                val ext = when {
                    wantVideo -> "mp4"
                    candidate.mimeType.contains("webm") -> "webm"
                    candidate.mimeType.contains("ogg") || candidate.mimeType.contains("opus") -> "ogg"
                    else -> "m4a"
                }
                val finalFile = File(dir, "newpipe_verified.$ext")
                if (!candidateFile.renameTo(finalFile)) {
                    candidateFile.copyTo(finalFile, overwrite = true)
                    candidateFile.delete()
                }
                if (wantVideo) {
                    val report = VideoIntegrityVerifier.verifyVideoFile(finalFile, requireAudio = true)
                    if (!report.valid) {
                        finalFile.delete()
                        throw IllegalStateException(
                            "NewPipe stream failed video verification (${report.errorReason ?: "invalid stream"})"
                        )
                    }
                }
                val mime = if (wantVideo) "video/mp4" else candidate.mimeType
                return DownloadedMedia(finalFile, candidate.title, mime, ext)
            }
            throw IllegalStateException("NewPipe stream returned insufficient data.")
        } finally {
            candidateFile.delete()
        }
    }

    private fun downloadFromYouTube(
        videoId: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        dir: File
    ): DownloadedMedia {
        update("Resolving zero-login media streams…", 4, "running", null, null)
        val client = YouTubeGatewayClient.buildDownloadClient(proxyUrl)
        val candidates = ArrayList<ResolvedStream>()
        PoTokenManager.getCachedLiveStream(videoId, wantVideo)?.let { candidates.add(it) }
        candidates.addAll(YouTubeGatewayClient.resolveStreamCandidates(videoId, wantVideo, quality, proxyUrl))
        if (candidates.isEmpty()) {
            update("Resolving via built-in YouTube engine…", 7, "running", null, null)
            PoTokenManager.resolveStreamViaWebViewBlocking(this, videoId, wantVideo)?.let { candidates.add(it) }
        }
        if (candidates.isEmpty()) {
            throw IllegalStateException("The site did not provide a compatible ${if (wantVideo) "MP4" else "audio"} stream.")
        }

        var lastError: Exception? = null
        val triedHls = HashSet<String>()
        var triedWebViewHarvester = candidates.any { it.gatewayName.startsWith("WebView Live") }

        val innerTubeBucket = if (wantVideo) {
            ConversionPriorityMemory.BUCKET_INNERTUBE_VIDEO
        } else {
            ConversionPriorityMemory.BUCKET_INNERTUBE_AUDIO
        }

        var index = 0
        while (index < candidates.size) {
            val candidate = candidates[index]
            val profileId = YouTubeGatewayClient.profileIdFromGatewayName(candidate.gatewayName)
            checkCancelled()
            val candidateFile = File(dir, "cand_$index.tmp")
            try {
                update("Fetching via ${candidate.gatewayName} (${index + 1}/${candidates.size})…", 8, "running", null, null)
                if (candidate.mimeType.contains("mpegurl") || candidate.streamUrl.contains(".m3u8", ignoreCase = true)) {
                    if (triedHls.add(candidate.streamUrl)) {
                        val hlsRes = downloadHlsPlaylist(client, candidate.streamUrl, candidate.userAgent, candidate.title, if (wantVideo) quality else 0, dir, wantVideo)
                        if (profileId != null) {
                            ConversionPriorityMemory.recordSuccess(this, innerTubeBucket, profileId)
                        }
                        return hlsRes
                    }
                    index++
                    continue
                }

                if (wantVideo && !candidate.pairedAudioUrl.isNullOrBlank()) {
                    val vidTmp = File(dir, "cand_${index}_vid.tmp")
                    val audTmp = File(dir, "cand_${index}_aud.tmp")
                    val pairPool = Executors.newFixedThreadPool(2)
                    try {
                        val vidFuture = pairPool.submit(Callable {
                            downloadChunkedOrDirect(
                                client = client,
                                rawUrl = candidate.streamUrl,
                                userAgent = candidate.userAgent,
                                knownLength = candidate.contentLength,
                                dest = vidTmp,
                                label = "HD Video + Audio via ${candidate.gatewayName}",
                                reportProgress = true
                            )
                        })
                        val audFuture = pairPool.submit(Callable {
                            downloadChunkedOrDirect(
                                client = client,
                                rawUrl = candidate.pairedAudioUrl,
                                userAgent = candidate.userAgent,
                                knownLength = candidate.pairedAudioContentLength,
                                dest = audTmp,
                                label = "Audio via ${candidate.gatewayName}",
                                reportProgress = false
                            )
                        })
                        val vidWritten = try {
                            vidFuture.get()
                        } catch (e: ExecutionException) {
                            throw (e.cause as? Exception) ?: e
                        }
                        val audWritten = try {
                            audFuture.get()
                        } catch (e: ExecutionException) {
                            throw (e.cause as? Exception) ?: e
                        }
                        if (vidWritten >= MIN_VALID_MEDIA_BYTES && audWritten >= MIN_VALID_MEDIA_BYTES) {
                            val muxedFile = File(dir, "verified_hd.mp4")
                            update("Muxing HD video + audio…", 90, "running", null, null)
                            val muxStrategies = ConversionPriorityMemory.prioritize(
                                this,
                                ConversionPriorityMemory.BUCKET_HD_MUX,
                                listOf(
                                    ConversionPriorityMemory.MUX_FFMPEG_COPY,
                                    ConversionPriorityMemory.MUX_FFMPEG_VCOPY_AAC,
                                    ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER
                                )
                            ) { it }
                            var ok = false
                            for (muxId in muxStrategies) {
                                checkCancelled()
                                muxedFile.delete()
                                val worked = when (muxId) {
                                    ConversionPriorityMemory.MUX_NATIVE_MEDIAMUXER ->
                                        muxVideoAndAudioNative(vidTmp, audTmp, muxedFile)
                                    else ->
                                        SealYtDlpEngine.runFfmpegMuxStrategy(
                                            context = this,
                                            strategyId = muxId,
                                            videoFile = vidTmp,
                                            audioFile = audTmp,
                                            outputFile = muxedFile,
                                            title = candidate.title,
                                            isCancelled = { cancelled.get() }
                                        )
                                }
                                val verifiedOk = worked && VideoIntegrityVerifier.verifyVideoFile(
                                    file = muxedFile,
                                    requireAudio = true
                                ).valid
                                if (verifiedOk) {
                                    ConversionPriorityMemory.recordSuccess(this, ConversionPriorityMemory.BUCKET_HD_MUX, muxId)
                                    ok = true
                                    break
                                } else {
                                    muxedFile.delete()
                                    if (!cancelled.get()) {
                                        ConversionPriorityMemory.recordFailure(this, ConversionPriorityMemory.BUCKET_HD_MUX, muxId)
                                    }
                                }
                            }
                            if (ok) {
                                if (profileId != null) {
                                    ConversionPriorityMemory.recordSuccess(this, innerTubeBucket, profileId)
                                }
                                vidTmp.delete()
                                audTmp.delete()
                                return DownloadedMedia(muxedFile, candidate.title, "video/mp4", "mp4")
                            }
                        }
                        throw IllegalStateException("Adaptive HD mux unavailable; trying next candidate.")
                    } finally {
                        pairPool.shutdownNow()
                        vidTmp.delete()
                        audTmp.delete()
                    }
                }

                val totalWritten = downloadChunkedOrDirect(
                    client = client,
                    rawUrl = candidate.streamUrl,
                    userAgent = candidate.userAgent,
                    knownLength = candidate.contentLength,
                    dest = candidateFile,
                    label = "Downloading via ${candidate.gatewayName}"
                )

                if (totalWritten >= MIN_VALID_MEDIA_BYTES) {
                    val ext = when {
                        wantVideo -> "mp4"
                        candidate.mimeType.contains("webm") -> "webm"
                        candidate.mimeType.contains("ogg") || candidate.mimeType.contains("opus") -> "ogg"
                        else -> "m4a"
                    }
                    val finalFile = File(dir, "verified.$ext")
                    if (!candidateFile.renameTo(finalFile)) {
                        candidateFile.copyTo(finalFile, overwrite = true)
                        candidateFile.delete()
                    }
                    if (wantVideo) {
                        val report = VideoIntegrityVerifier.verifyVideoFile(finalFile, requireAudio = true)
                        if (!report.valid) {
                            finalFile.delete()
                            throw IllegalStateException(
                                "Candidate ${candidate.gatewayName} failed video verification (${report.errorReason ?: "invalid stream"})"
                            )
                        }
                    }
                    val mime = if (wantVideo) "video/mp4" else candidate.mimeType
                    if (profileId != null) {
                        ConversionPriorityMemory.recordSuccess(this, innerTubeBucket, profileId)
                    }
                    return DownloadedMedia(finalFile, candidate.title, mime, ext)
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                if (cancelled.get()) throw CancelledException()
                lastError = e
                candidateFile.delete()
                if (profileId != null) {
                    ConversionPriorityMemory.recordFailure(this, innerTubeBucket, profileId)
                }
                Log.w("TigerBeats", "Candidate ${candidate.gatewayName} failed: ${e.message}")
                val hls = candidate.hlsManifestUrl
                if (!hls.isNullOrBlank() && triedHls.add(hls)) {
                    try {
                        update("Switching to HLS manifest via ${candidate.gatewayName}…", 10, "running", null, null)
                        val hlsRes = downloadHlsPlaylist(client, hls, candidate.userAgent, candidate.title, if (wantVideo) quality else 0, dir, wantVideo)
                        if (profileId != null) {
                            ConversionPriorityMemory.recordSuccess(this, innerTubeBucket, profileId)
                        }
                        return hlsRes
                    } catch (hlsErr: CancelledException) {
                        throw hlsErr
                    } catch (hlsErr: Exception) {
                        lastError = hlsErr
                        Log.w("TigerBeats", "HLS fallback failed: ${hlsErr.message}")
                    }
                }
            }
            index++
            if (index >= candidates.size && !triedWebViewHarvester) {
                triedWebViewHarvester = true
                checkCancelled()
                // First mint a per-video BotGuard PO Token if not fresh, then harvest via real Chromium WebView
                val curPot = PoTokenManager.getCached(this)
                if (!curPot.isFresh()) {
                    update("Minting per-video BotGuard PO Token…", 10, "running", null, null)
                    val minted = try {
                        PoTokenManager.mintForVideoBlocking(this, client, videoId, timeoutMs = 7_500L)
                    } catch (_: Throwable) {
                        null
                    }
                    if (minted != null && minted.isFresh()) {
                        YouTubeGatewayClient.resolveStreamCandidates(videoId, wantVideo, quality, proxyUrl)
                            .filter { fresh -> candidates.none { it.streamUrl == fresh.streamUrl } }
                            .forEach { candidates.add(it) }
                    }
                }
                if (index >= candidates.size) {
                    update("Verifying stream via built-in browser…", 11, "running", null, null)
                    PoTokenManager.resolveStreamViaWebViewBlocking(this, videoId, wantVideo)?.let { candidates.add(it) }
                }
            }
        }

        throw lastError ?: IllegalStateException("The site did not provide a compatible ${if (wantVideo) "MP4" else "audio"} stream.")
    }

    private fun downloadFromDirectOrHls(
        mediaUrl: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        dir: File
    ): DownloadedMedia {
        update("Connecting to media stream…", 6, "running", null, null)
        val client = YouTubeGatewayClient.buildClient(proxyUrl)
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(mediaUrl)
        val lower = cleanUrl.lowercase(Locale.ROOT)
        if (lower.contains(".m3u8") || lower.contains("format=m3u8") || lower.contains("hls_playlist")) {
            return downloadHlsPlaylist(client, cleanUrl, YouTubeGatewayClient.UA_CHROME_MOBILE, "HLS_Stream", if (wantVideo) quality else 0, dir, wantVideo)
        }

        var retries = 0
        while (true) {
            checkCancelled()
            val dest = File(dir, "direct.tmp")
            try {
                val clen = CorsRangeWebViewInterceptor.extractClen(cleanUrl)
                val written = downloadChunkedOrDirect(
                    client = client,
                    rawUrl = cleanUrl,
                    userAgent = YouTubeGatewayClient.UA_CHROME_MOBILE,
                    knownLength = clen,
                    dest = dest,
                    label = "Downloading media stream"
                )
                if (written < MIN_VALID_MEDIA_BYTES) {
                    throw IllegalStateException("The site did not provide a compatible media stream (only $written bytes received).")
                }
                val ext = detectExt(cleanUrl, "", wantVideo)
                val finalFile = File(dir, "direct.$ext")
                if (!dest.renameTo(finalFile)) {
                    dest.copyTo(finalFile, overwrite = true)
                    dest.delete()
                }
                val mime = when (ext) {
                    "mp3" -> "audio/mpeg"
                    "m4a" -> "audio/mp4"
                    "webm" -> if (wantVideo) "video/webm" else "audio/webm"
                    "ogg" -> "audio/ogg"
                    "flac" -> "audio/flac"
                    "aac" -> "audio/aac"
                    else -> if (wantVideo) "video/mp4" else "audio/mp4"
                }
                val title = Uri.parse(cleanUrl).lastPathSegment?.takeIf { it.isNotBlank() && it != "videoplayback" }
                    ?: "TigerBeats_Stream"
                return DownloadedMedia(finalFile, title, mime, ext)
            } catch (e: HlsRedirectDetectedException) {
                dest.delete()
                return downloadHlsSegmentsFromText(client, cleanUrl, e.playlistText, YouTubeGatewayClient.UA_CHROME_MOBILE, "HLS_Stream", if (wantVideo) quality else 0, dir, wantVideo)
            } catch (e: CancelledException) {
                dest.delete()
                throw e
            } catch (e: Exception) {
                dest.delete()
                cancelActiveCalls()
                checkCancelled()
                val delay = ConversionFailure.classify(e)
                    .retryDelay(retries, ThreadLocalRandom.current().nextInt(500))
                if (delay < 0) throw e
                retries++
                update("Connection interrupted. Retrying ($retries/2)…", 6, "running", null, null)
                var remaining = delay
                while (remaining > 0) {
                    checkCancelled()
                    val step = minOf(100, remaining)
                    Thread.sleep(step.toLong())
                    remaining -= step
                }
            }
        }
    }

    internal fun downloadChunkedOrDirect(
        client: OkHttpClient,
        rawUrl: String,
        userAgent: String,
        knownLength: Long,
        dest: File,
        label: String,
        reportProgress: Boolean = true
    ): Long {
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(rawUrl)
        val isGoogleVideo = cleanUrl.contains("googlevideo.com/videoplayback", ignoreCase = true)
        var totalExpected = if (knownLength > 0L) knownLength else CorsRangeWebViewInterceptor.extractClen(cleanUrl)

        val progressLock = Any()
        val downloadStartMs = android.os.SystemClock.elapsedRealtime()
        var lastPct = 8
        var lastUnknownEmitBytes = 0L
        fun maybeEmitProgress(doneBytes: Long) {
            if (!reportProgress) return
            val elapsedMs = (android.os.SystemClock.elapsedRealtime() - downloadStartMs).coerceAtLeast(250L)
            val bytesPerSec = (doneBytes * 1000L) / elapsedMs
            val speedSuffix = if (bytesPerSec >= 1024L) {
                " · ${CorsRangeWebViewInterceptor.formatBytes(bytesPerSec)}/s"
            } else {
                ""
            }
            if (totalExpected <= 0L) {
                synchronized(progressLock) {
                    if (doneBytes - lastUnknownEmitBytes >= 262_144L) {
                        lastUnknownEmitBytes = doneBytes
                        val estPct = (14 + (doneBytes / 131_072L).toInt()).coerceIn(14, 88)
                        val doneStr = CorsRangeWebViewInterceptor.formatBytes(doneBytes)
                        update("$label ($doneStr$speedSuffix)…", estPct, "running", null, null)
                    }
                }
                return
            }
            val pct = (10 + (doneBytes * 82 / totalExpected)).toInt().coerceIn(10, 92)
            synchronized(progressLock) {
                if (pct >= lastPct + 3 || (pct >= 92 && lastPct < 92)) {
                    lastPct = pct
                    val doneStr = CorsRangeWebViewInterceptor.formatBytes(doneBytes)
                    val totStr = CorsRangeWebViewInterceptor.formatBytes(totalExpected)
                    update("$label ($doneStr / $totStr$speedSuffix)…", pct, "running", null, null)
                }
            }
        }

        fun executeSingleRangeToRaf(
            raf: RandomAccessFile,
            rafLock: Any,
            rangeStart: Long,
            rangeEnd: Long,
            useChunked: Boolean,
            downloadedCounter: AtomicLong,
            allowDirect403Retry: Boolean
        ): RangeFetchOutcome {
            val reqUrl = if (isGoogleVideo && useChunked) {
                YouTubeGatewayClient.appendRangeQueryIfGoogleVideo(cleanUrl, rangeStart, rangeEnd)
            } else {
                cleanUrl
            }
            val reqBuilder = Request.Builder()
                .url(reqUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "*/*")
            // Only send Web Origin/Referer/Cookie headers for Web-family User-Agents;
            // attaching Web Origin/Referer to native ANDROID_VR/IOS UAs triggers 403 fingerprint rejection!
            if (isGoogleVideo && userAgent.contains("Mozilla/5.0", ignoreCase = true)) {
                reqBuilder.header("Origin", "https://www.youtube.com")
                reqBuilder.header("Referer", "https://www.youtube.com/")
                PoTokenManager.getYouTubeCookieHeader()?.let { cookie ->
                    reqBuilder.header("Cookie", cookie)
                }
            }
            if (!isGoogleVideo && useChunked) {
                reqBuilder.header("Range", "bytes=$rangeStart-$rangeEnd")
            }

            val call = client.newCall(reqBuilder.build())
            trackCall(call)
            var bytesReadThisRange = 0L
            try {
                val buf = ByteArray(65536)
                call.execute().use { resp ->
                    val code = resp.code
                    if (!resp.isSuccessful) {
                        if ((code == 403 || code == 400 || code == 416) && allowDirect403Retry) {
                            return RangeFetchOutcome(
                                bytesRead = 0L,
                                responseCode = code,
                                isPartial = false,
                                upstreamTotal = -1L,
                                bodyLen = -1L,
                                retryDirectWithoutRange = true
                            )
                        }
                        throw IllegalStateException("HTTP error $code")
                    }
                    val rawMime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    if (rangeStart == 0L && (rawMime.contains("mpegurl") || rawMime.contains("vnd.apple.mpegurl"))) {
                        val playlistText = resp.body?.string().orEmpty()
                        throw HlsRedirectDetectedException(playlistText)
                    }
                    if (rawMime.startsWith("text/html") || rawMime.contains("application/json") || rawMime.startsWith("text/plain")) {
                        throw IllegalStateException("The site returned $rawMime instead of a media stream.")
                    }
                    val body = resp.body ?: throw IllegalStateException("The site did not provide a compatible stream.")
                    val upstreamTotal = parseContentRangeTotal(resp.header("Content-Range"))
                    val bodyLen = body.contentLength()
                    val requestedLen = if (rangeEnd >= rangeStart) (rangeEnd - rangeStart + 1L) else -1L
                    val isPartial = isRangeResponsePartial(
                        responseCode = code,
                        upstreamTotal = upstreamTotal,
                        isGoogleVideo = isGoogleVideo,
                        useChunked = useChunked,
                        bodyLen = bodyLen,
                        requestedRangeLen = requestedLen
                    )
                    var writePos = rangeStart
                    var checkedHeader = rangeStart > 0L

                    body.byteStream().use { input ->
                        while (true) {
                            checkCancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (!checkedHeader && n > 0) {
                                checkedHeader = true
                                val prefix = buf.copyOf(minOf(n, 64))
                                if (YouTubeGatewayClient.looksLikeHtmlOrJson(prefix)) {
                                    throw IllegalStateException("The site returned text/HTML instead of real audio/video data.")
                                }
                            }
                            synchronized(rafLock) {
                                raf.seek(writePos)
                                raf.write(buf, 0, n)
                                writePos += n
                            }
                            bytesReadThisRange += n
                            val totalDone = downloadedCounter.addAndGet(n.toLong())
                            maybeEmitProgress(totalDone)
                        }
                    }
                    return RangeFetchOutcome(
                        bytesRead = bytesReadThisRange,
                        responseCode = code,
                        isPartial = isPartial,
                        upstreamTotal = upstreamTotal,
                        bodyLen = bodyLen,
                        retryDirectWithoutRange = false
                    )
                }
            } catch (e: Exception) {
                if (bytesReadThisRange > 0L) {
                    downloadedCounter.addAndGet(-bytesReadThisRange)
                }
                throw e
            } finally {
                untrackCall(call)
            }
        }

        val downloadedCounter = AtomicLong(0L)
        val rafLock = Any()
        var forceDirectStream = false
        var usedParallelPrealloc = false

        RandomAccessFile(dest, "rw").use { raf ->
            raf.setLength(0L)

            // Stage 1: Fetch chunk 0 (validates headers, magic bytes, exact Content-Range total, and range support)
            var chunk0: RangeFetchOutcome
            while (true) {
                checkCancelled()
                val useChunked0 = !forceDirectStream && (isGoogleVideo || totalExpected > CHUNK_SIZE_BYTES)
                val end0 = if (totalExpected > 0L) {
                    minOf(CHUNK_SIZE_BYTES - 1L, totalExpected - 1L)
                } else {
                    CHUNK_SIZE_BYTES - 1L
                }
                chunk0 = executeSingleRangeToRaf(
                    raf = raf,
                    rafLock = rafLock,
                    rangeStart = 0L,
                    rangeEnd = end0,
                    useChunked = useChunked0,
                    downloadedCounter = downloadedCounter,
                    allowDirect403Retry = isGoogleVideo && useChunked0 && !forceDirectStream
                )
                if (chunk0.retryDirectWithoutRange) {
                    forceDirectStream = true
                    downloadedCounter.set(0L)
                    synchronized(rafLock) { raf.setLength(0L) }
                    continue
                }
                if (chunk0.upstreamTotal > 0L) {
                    totalExpected = chunk0.upstreamTotal
                } else if (!chunk0.isPartial && chunk0.bodyLen > 0L) {
                    totalExpected = chunk0.bodyLen
                }
                val finishedInSingleRequest = !useChunked0 ||
                    (!chunk0.isPartial && chunk0.responseCode == 200) ||
                    chunk0.bytesRead <= 0L ||
                    (totalExpected > 0L && chunk0.bytesRead >= totalExpected) ||
                    (totalExpected <= 0L && chunk0.bytesRead < CHUNK_SIZE_BYTES)
                if (finishedInSingleRequest) {
                    break
                }

                // Stage 2A: Known total size -> fast 3-worker parallel range downloader with per-chunk retry
                if (totalExpected > chunk0.bytesRead) {
                    val remainingRanges = computeRemainingRanges(chunk0.bytesRead, totalExpected, CHUNK_SIZE_BYTES)
                    if (remainingRanges.isNotEmpty()) {
                        synchronized(rafLock) {
                            if (raf.length() < totalExpected) {
                                raf.setLength(totalExpected)
                                usedParallelPrealloc = true
                            }
                        }
                        val workers = minOf(PARALLEL_RANGE_WORKERS, remainingRanges.size)
                        val pool = Executors.newFixedThreadPool(workers)
                        val cursor = AtomicInteger(0)
                        try {
                            val futures = (0 until workers).map {
                                pool.submit(Callable {
                                    while (true) {
                                        checkCancelled()
                                        val idx = cursor.getAndIncrement()
                                        if (idx >= remainingRanges.size) break
                                        val range = remainingRanges[idx]
                                        var attempt = 0
                                        while (true) {
                                            try {
                                                val res = executeSingleRangeToRaf(
                                                    raf = raf,
                                                    rafLock = rafLock,
                                                    rangeStart = range.first,
                                                    rangeEnd = range.last,
                                                    useChunked = true,
                                                    downloadedCounter = downloadedCounter,
                                                    allowDirect403Retry = false
                                                )
                                                if (res.bytesRead <= 0L) {
                                                    throw IllegalStateException("Empty range response at ${range.first}-${range.last}")
                                                }
                                                break
                                            } catch (e: CancelledException) {
                                                throw e
                                            } catch (e: Exception) {
                                                if (cancelled.get()) throw CancelledException()
                                                if (attempt >= 2) throw e
                                                attempt++
                                                Thread.sleep(200L * attempt)
                                            }
                                        }
                                    }
                                })
                            }
                            for (f in futures) {
                                try {
                                    f.get()
                                } catch (e: ExecutionException) {
                                    throw (e.cause as? Exception) ?: e
                                }
                            }
                        } finally {
                            pool.shutdownNow()
                        }
                    }
                    break
                }

                // Stage 2B: Unknown total size -> sequential ranged continuation with retry
                var offset = chunk0.bytesRead
                var chunkIndex = 1
                while (true) {
                    checkCancelled()
                    val end = offset + CHUNK_SIZE_BYTES - 1L
                    var attempt = 0
                    var nextRes: RangeFetchOutcome
                    while (true) {
                        try {
                            nextRes = executeSingleRangeToRaf(
                                raf = raf,
                                rafLock = rafLock,
                                rangeStart = offset,
                                rangeEnd = end,
                                useChunked = true,
                                downloadedCounter = downloadedCounter,
                                allowDirect403Retry = false
                            )
                            break
                        } catch (e: CancelledException) {
                            throw e
                        } catch (e: Exception) {
                            if (cancelled.get()) throw CancelledException()
                            if (attempt >= 2) throw e
                            attempt++
                            Thread.sleep(200L * attempt)
                        }
                    }
                    offset += nextRes.bytesRead
                    chunkIndex++
                    if (nextRes.bytesRead <= 0L || nextRes.bytesRead < CHUNK_SIZE_BYTES) break
                    if (chunkIndex > 2048) {
                        throw IllegalStateException("Stream exceeded maximum safe download size.")
                    }
                }
                break
            }
        }

        val actualWritten = if (usedParallelPrealloc) {
            downloadedCounter.get()
        } else {
            maxOf(downloadedCounter.get(), if (dest.isFile) dest.length() else 0L)
        }
        if (actualWritten < MIN_VALID_MEDIA_BYTES) {
            throw IllegalStateException("Downloaded data too small ($actualWritten bytes) — stream incomplete.")
        }
        if (totalExpected > MIN_VALID_MEDIA_BYTES && actualWritten < (totalExpected * 0.98).toLong()) {
            throw IllegalStateException("Connection reset mid-stream ($actualWritten of $totalExpected bytes received).")
        }
        return actualWritten
    }

    private data class RangeFetchOutcome(
        val bytesRead: Long,
        val responseCode: Int,
        val isPartial: Boolean,
        val upstreamTotal: Long,
        val bodyLen: Long,
        val retryDirectWithoutRange: Boolean
    )

    private fun downloadHlsPlaylist(
        client: OkHttpClient,
        playlistUrl: String,
        userAgent: String,
        title: String,
        targetHeight: Int,
        dir: File,
        wantVideo: Boolean = true
    ): DownloadedMedia {
        val req = Request.Builder()
            .url(playlistUrl)
            .header("User-Agent", userAgent)
            .build()
        val call = client.newCall(req)
        trackCall(call)
        val text = try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP error ${resp.code}")
                resp.body?.string().orEmpty()
            }
        } finally {
            untrackCall(call)
        }
        return downloadHlsSegmentsFromText(client, playlistUrl, text, userAgent, title, targetHeight, dir, wantVideo)
    }

    private fun downloadHlsSegmentsFromText(
        client: OkHttpClient,
        baseUrl: String,
        playlistText: String,
        userAgent: String,
        title: String,
        targetHeight: Int,
        dir: File,
        wantVideo: Boolean = true
    ): DownloadedMedia {
        val lines = playlistText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it.startsWith("#EXT-X-KEY") && it.contains("METHOD=AES-128", ignoreCase = true) }) {
            throw IllegalStateException("Encrypted HLS stream is not supported for direct download.")
        }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val bestVariant = selectBestHlsVariant(lines, targetHeight)
            val resolvedVariant = bestVariant?.let { resolveRelativeUrl(baseUrl, it) }
                ?: throw IllegalStateException("The site did not provide a compatible HLS stream.")
            return downloadHlsPlaylist(client, resolvedVariant, userAgent, title, targetHeight, dir, wantVideo)
        }

        val initMapUrl = lines.firstOrNull { it.startsWith("#EXT-X-MAP:") }?.let { mapLine ->
            Regex("URI=\"([^\"]+)\"").find(mapLine)?.groupValues?.get(1)?.let { resolveRelativeUrl(baseUrl, it) }
        }

        val segmentUrls = ArrayList<String>()
        if (initMapUrl != null) segmentUrls.add(initMapUrl)
        lines.filter { !it.startsWith("#") }.mapNotNullTo(segmentUrls) { resolveRelativeUrl(baseUrl, it) }

        if (segmentUrls.isEmpty()) {
            throw IllegalStateException("The site did not provide a compatible HLS stream.")
        }
        val capped = segmentUrls.take(800)
        val hlsTmpDir = File(dir, "hls_parts_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        val dest = File(dir, "hls_stream.mp4")
        val workers = minOf(HLS_PARALLEL_WORKERS, capped.size)
        val pool = Executors.newFixedThreadPool(workers)
        val completion = ExecutorCompletionService<Int>(pool)
        var written = 0L
        val completedCount = AtomicInteger(0)

        try {
            capped.forEachIndexed { idx, segUrl ->
                completion.submit(Callable {
                    var attempt = 0
                    val partFile = File(hlsTmpDir, "seg_$idx.part")
                    while (true) {
                        checkCancelled()
                        val segReq = Request.Builder()
                            .url(segUrl)
                            .header("User-Agent", userAgent)
                            .build()
                        val segCall = client.newCall(segReq)
                        trackCall(segCall)
                        try {
                            segCall.execute().use { resp ->
                                if (!resp.isSuccessful) throw IllegalStateException("HTTP error ${resp.code}")
                                val bytes = resp.body?.bytes() ?: ByteArray(0)
                                partFile.writeBytes(bytes)
                            }
                            val done = completedCount.incrementAndGet()
                            val pct = (10 + (done * 72 / capped.size)).coerceIn(10, 82)
                            if (done == 1 || done % 4 == 0 || done == capped.size) {
                                update("Downloading HLS ($done/${capped.size})…", pct, "running", null, null)
                            }
                            return@Callable idx
                        } catch (e: CancelledException) {
                            partFile.delete()
                            throw e
                        } catch (e: Exception) {
                            partFile.delete()
                            if (cancelled.get()) throw CancelledException()
                            if (attempt >= 2) throw e
                            attempt++
                            Thread.sleep(180L * attempt)
                        } finally {
                            untrackCall(segCall)
                        }
                    }
                    idx
                })
            }

            val readySet = HashSet<Int>()
            var nextFlushIdx = 0
            FileOutputStream(dest).use { out ->
                val copyBuf = ByteArray(65536)
                for (i in capped.indices) {
                    checkCancelled()
                    val finishedIdx = try {
                        completion.take().get()
                    } catch (e: ExecutionException) {
                        throw (e.cause as? Exception) ?: e
                    }
                    readySet.add(finishedIdx)
                    while (readySet.remove(nextFlushIdx)) {
                        val partFile = File(hlsTmpDir, "seg_$nextFlushIdx.part")
                        if (partFile.isFile) {
                            FileInputStream(partFile).use { pin ->
                                while (true) {
                                    checkCancelled()
                                    val n = pin.read(copyBuf)
                                    if (n < 0) break
                                    out.write(copyBuf, 0, n)
                                    written += n
                                }
                            }
                            partFile.delete()
                        }
                        nextFlushIdx++
                    }
                }
                out.flush()
            }
        } finally {
            pool.shutdownNow()
            deleteTree(hlsTmpDir)
        }
        if (written < MIN_VALID_MEDIA_BYTES) {
            throw IllegalStateException("HLS download incomplete ($written bytes received).")
        }
        val header = ByteArray(256)
        val readHeader = try {
            FileInputStream(dest).use { it.read(header) }
        } catch (_: Exception) {
            0
        }
        val detectedExt = detectHlsContainerExt(
            if (readHeader > 0) header.copyOf(readHeader) else ByteArray(0)
        )
        val finalDest = if (detectedExt != "mp4") {
            val renamed = File(dir, "hls_stream.$detectedExt")
            if (dest.renameTo(renamed)) {
                renamed
            } else {
                dest.copyTo(renamed, overwrite = true)
                dest.delete()
                renamed
            }
        } else {
            dest
        }
        val mime = when (detectedExt) {
            "ts" -> if (wantVideo) "video/mp2t" else "audio/mp2t"
            "aac" -> "audio/aac"
            else -> if (wantVideo) "video/mp4" else "audio/mp4"
        }
        return DownloadedMedia(finalDest, title, mime, detectedExt)
    }

    private fun resolveRelativeUrl(base: String, relative: String): String? {
        return try {
            val resolved = java.net.URI(base).resolve(relative).toASCIIString()
            MediaLink.canonicalOrDirectMedia(resolved)
        } catch (_: Exception) {
            null
        }
    }

    private fun detectExt(url: String, mime: String, wantVideo: Boolean): String {
        val lower = url.lowercase(Locale.ROOT)
        val urlMime = try { Uri.parse(url).getQueryParameter("mime")?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
        val combinedMime = "$mime $urlMime"
        return when {
            combinedMime.contains("mpeg") || lower.contains(".mp3") -> "mp3"
            (combinedMime.contains("audio/mp4") || lower.contains(".m4a")) -> "m4a"
            combinedMime.contains("webm") || lower.contains(".webm") -> "webm"
            combinedMime.contains("ogg") || combinedMime.contains("opus") || lower.contains(".ogg") || lower.contains(".opus") -> "ogg"
            combinedMime.contains("flac") || lower.contains(".flac") -> "flac"
            combinedMime.contains("aac") || lower.contains(".aac") -> "aac"
            wantVideo || combinedMime.contains("video/") -> "mp4"
            else -> "m4a"
        }
    }

    private fun saveToDownloads(file: File, name: String, mime: String): Uri? {
        DownloadFolderStore.copyFileToCustomFolder(this, file, name, mime)?.let { return it }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TigerBeatsStudio")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            var committed = false
            try {
                FileInputStream(file).use { input ->
                    val out = contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException("Could not open the Downloads file.")
                    out.use { stream ->
                        val buf = ByteArray(65536)
                        while (true) {
                            checkCancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            stream.write(buf, 0, n)
                        }
                        stream.flush()
                    }
                }
                checkCancelled()
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (contentResolver.update(uri, ready, null, null) != 1) {
                    throw IllegalStateException("Could not save the file to Downloads.")
                }
                committed = true
                return uri
            } finally {
                if (!committed) contentResolver.delete(uri, null, null)
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Storage permission is required to save to Downloads on Android 7–9.")
        }
        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "TigerBeatsStudio"
        )
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Could not create the Downloads folder.")
        var dest = File(dir, name)
        if (dest.exists()) {
            val base = stripExtension(name)
            val ext = extensionNoDot(name)
            var suffix = 1
            while (dest.exists() && suffix < 100) {
                dest = File(dir, if (ext.isNotEmpty()) "${base}_$suffix.$ext" else "${base}_$suffix")
                suffix++
            }
        }
        if (!dest.createNewFile()) throw IllegalStateException("Output already exists.")
        var saved = false
        try {
            FileInputStream(file).use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        checkCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            val values = ContentValues().apply {
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, dest.absolutePath)
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
            }
            val collection = if (mime.startsWith("video/")) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            val result = contentResolver.insert(collection, values)
            saved = result != null
            return result
        } finally {
            if (!saved) dest.delete()
        }
    }

    /**
     * Native Android zero-FFmpeg fallback muxer for adaptive H.264/HEVC MP4 video + AAC M4A audio
     * so HD MP4 downloads still succeed even if the bundled FFmpeg binary fails on a device.
     */
    private fun muxVideoAndAudioNative(videoFile: File, audioFile: File, outputFile: File): Boolean {
        val vidExtractor = android.media.MediaExtractor()
        val audExtractor = android.media.MediaExtractor()
        var muxer: android.media.MediaMuxer? = null
        return try {
            vidExtractor.setDataSource(videoFile.absolutePath)
            audExtractor.setDataSource(audioFile.absolutePath)
            var vidIdx = -1
            var vidFormat: android.media.MediaFormat? = null
            for (i in 0 until vidExtractor.trackCount) {
                val fmt = vidExtractor.getTrackFormat(i)
                if (fmt.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) {
                    vidIdx = i
                    vidFormat = fmt
                    break
                }
            }
            var audIdx = -1
            var audFormat: android.media.MediaFormat? = null
            for (i in 0 until audExtractor.trackCount) {
                val fmt = audExtractor.getTrackFormat(i)
                if (fmt.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    audIdx = i
                    audFormat = fmt
                    break
                }
            }
            if (vidIdx < 0 || vidFormat == null || audIdx < 0 || audFormat == null) return false

            vidExtractor.selectTrack(vidIdx)
            audExtractor.selectTrack(audIdx)
            outputFile.delete()
            muxer = android.media.MediaMuxer(outputFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVidTrack = muxer.addTrack(vidFormat)
            val muxAudTrack = muxer.addTrack(audFormat)
            muxer.start()

            val buf = java.nio.ByteBuffer.allocate(512 * 1024)
            val info = android.media.MediaCodec.BufferInfo()

            fun copyTrack(ext: android.media.MediaExtractor, muxTrack: Int) {
                while (true) {
                    checkCancelled()
                    val size = ext.readSampleData(buf, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = ext.sampleTime.coerceAtLeast(0L)
                    info.flags = if ((ext.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(muxTrack, buf, info)
                    ext.advance()
                }
            }
            copyTrack(vidExtractor, muxVidTrack)
            copyTrack(audExtractor, muxAudTrack)
            muxer.stop()
            outputFile.isFile && outputFile.length() >= MIN_VALID_MEDIA_BYTES
        } catch (e: Exception) {
            Log.w("TigerBeats", "Native MediaMuxer HD fallback failed: ${e.message}")
            outputFile.delete()
            false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { vidExtractor.release() } catch (_: Exception) {}
            try { audExtractor.release() } catch (_: Exception) {}
        }
    }

    private fun extractAudioTrackNative(inputFile: File, outputFile: File): Boolean {
        val extractor = android.media.MediaExtractor()
        var muxer: android.media.MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIdx = -1
            var audioFormat: android.media.MediaFormat? = null
            var fallbackTrackIdx = -1
            var fallbackFormat: android.media.MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(android.media.MediaFormat.KEY_MIME).orEmpty().lowercase(Locale.ROOT)
                // MediaMuxer(MUXER_OUTPUT_MPEG_4) only supports AAC reliably across API 24-28; skip Opus/Vorbis.
                if (mime == "audio/mp4a-latm") {
                    audioTrackIdx = i
                    audioFormat = fmt
                    break
                }
                if (mime == "audio/mpeg" && fallbackTrackIdx < 0) {
                    fallbackTrackIdx = i
                    fallbackFormat = fmt
                }
            }
            if (audioTrackIdx < 0) {
                audioTrackIdx = fallbackTrackIdx
                audioFormat = fallbackFormat
            }
            if (audioTrackIdx < 0 || audioFormat == null) return false
            extractor.selectTrack(audioTrackIdx)
            muxer = android.media.MediaMuxer(outputFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(audioFormat)
            muxer.start()
            val buf = java.nio.ByteBuffer.allocate(256 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                checkCancelled()
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                info.flags = if ((extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(muxTrack, buf, info)
                extractor.advance()
            }
            muxer.stop()
            outputFile.isFile && outputFile.length() >= MIN_VALID_MEDIA_BYTES
        } catch (_: Exception) {
            outputFile.delete()
            false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun copyInput(uri: Uri, destination: File) {
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Android could not read the selected file. Choose it again.")
        input.use { src ->
            FileOutputStream(destination).use { out ->
                val buf = ByteArray(65536)
                while (true) {
                    checkCancelled()
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment ?: "Local_media"
    }

    private fun extensionNoDot(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot < 8) {
            name.substring(dot + 1).replace(Regex("[^A-Za-z0-9]"), "")
        } else {
            ""
        }
    }

    private fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    private fun safeName(name: String?): String {
        val safe = (name ?: "TigerBeats_Export")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .ifEmpty { "TigerBeats_Export" }
        return safe.take(100)
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw CancelledException()
    }

    private fun remember(uri: Uri, name: String, mode: String, sizeBytes: Long) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("conversion_history", "[]")) } catch (_: Exception) { JSONArray() }
        val rows = JSONArray()
        rows.put(
            JSONObject()
                .put("uri", uri.toString())
                .put("name", name)
                .put("mode", mode)
                .put("sizeBytes", sizeBytes)
                .put("date", System.currentTimeMillis())
        )
        for (i in 0 until old.length().coerceAtMost(39)) {
            rows.put(old.getJSONObject(i))
        }
        prefs.edit().putString("conversion_history", rows.toString()).apply()
    }

    private fun update(message: String?, progress: Int, state: String?, uri: String?, name: String?) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString("message", message.orEmpty())
            .putInt("progress", progress)
            .putString("state", state.orEmpty())
            .putString("uri", if (state == "complete" && uri != null) uri else "")
            .putString("name", if (state == "complete" && name != null) name else "")
            .apply()
        val event = Intent(ACTION_BROADCAST_UPDATE)
            .setPackage(packageName)
            .putExtra("message", message)
            .putExtra("progress", progress)
            .putExtra("state", state)
        if (uri != null) event.putExtra("uri", uri)
        if (name != null) event.putExtra("name", name)
        sendBroadcast(event)
        if (!state.isNullOrBlank()) {
            val safeMsg = message.orEmpty()
            DownloadQueueManager.onServiceBroadcast(
                applicationContext,
                state,
                safeMsg,
                progress,
                uri.orEmpty()
            )
            PersistentDownloadQueue.recordServiceStateAsync(
                context = applicationContext,
                jobId = activeQueueJobId,
                state = state,
                message = safeMsg,
                progress = progress,
                savedUri = uri.orEmpty(),
                isBotCheckError = state == "error" && DownloadQueueManager.isBotCheckMessage(safeMsg)
            )
        }
        if (state == "running") {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(message.orEmpty(), progress))
        }
    }

    private fun notification(text: String, progress: Int): Notification {
        val themeSpec = LiquidThemePalette.forContext(this)
        val clampedProgress = progress.coerceIn(0, 100)
        val cancelPi = PendingIntent.getService(
            this,
            9404,
            Intent(this, ConversionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPi = PendingIntent.getActivity(
            this,
            9405,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_converter_tab", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (clampedProgress > 0) {
            "TigerBeats Downloader · $clampedProgress%"
        } else {
            "TigerBeats Studio Downloader"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("MGarmac-o · yt-dlp × FFmpeg")
            .setSmallIcon(R.drawable.ic_stat_tigerbeats)
            .setLargeIcon(LiquidThemePalette.createFallbackArtwork(this, themeSpec))
            .setColor(themeSpec.accentColor)
            .setColorized(true)
            .setContentIntent(openPi)
            .setProgress(100, clampedProgress, clampedProgress <= 0)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_notif_close, "Cancel", cancelPi)
            .build()
    }

    private fun trackCall(call: Call) {
        activeCalls.add(call)
    }

    private fun untrackCall(call: Call) {
        activeCalls.remove(call)
    }

    private fun cancelActiveCalls() {
        val snapshot = synchronized(activeCalls) { activeCalls.toList() }
        for (call in snapshot) {
            try { call.cancel() } catch (_: Exception) {}
        }
        activeCalls.clear()
    }

    private fun cancelCurrent() {
        cancelled.set(true)
        cancelActiveCalls()
        SealYtDlpEngine.cancelProcess(activeYtDlpProcessId)
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    private fun deleteTree(dir: File?) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) deleteTree(child) else child.delete()
        }
        dir.delete()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("TigerBeats", "ConversionService FGS timeout (startId=$startId, fgsType=$fgsType)")
        cancelCurrent()
        running = false
        active = false
        releaseWakeLock()
        update("Conversion stopped: system processing time limit reached.", 0, "error", null, null)
        val openPi = PendingIntent.getActivity(
            this,
            TIMEOUT_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_converter_tab", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val timeoutNotif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Conversion paused by system limit")
            .setContentText("Android processing time limit reached. Tap to reopen TigerBeats.")
            .setSmallIcon(R.drawable.ic_stat_tigerbeats)
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.notify(TIMEOUT_NOTIFICATION_ID, timeoutNotif)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelCurrent()
        running = false
        active = false
        releaseWakeLock()
        executor.shutdownNow()
        super.onDestroy()
    }

    private class CancelledException : Exception()
    private class HlsRedirectDetectedException(val playlistText: String) : Exception()

    companion object {
        const val ACTION_START = "com.example.ACTION_START_CONVERSION"
        const val ACTION_CANCEL = "com.example.ACTION_CANCEL_CONVERSION"
        const val ACTION_PAUSE = "com.example.ACTION_PAUSE_CONVERSION"
        const val ACTION_RESUME = "com.example.ACTION_RESUME_CONVERSION"
        const val ACTION_RETRY = "com.example.ACTION_RETRY_CONVERSION"
        const val EXTRA_QUEUE_JOB_ID = "queue_job_id"
        const val EXTRA_WORK_REQUEST_ID = "queue_work_request_id"
        const val ACTION_SAVE_PO_TOKEN = "com.example.ACTION_SAVE_PO_TOKEN"
        const val ACTION_BROADCAST_UPDATE = "com.example.CONVERSION_UPDATE"
        const val PREFS_NAME = "conversion_service_prefs"
        private const val CHANNEL_ID = "conversion_channel"
        private const val NOTIFICATION_ID = 9403
        private const val TIMEOUT_NOTIFICATION_ID = 9406
        private const val CHUNK_SIZE_BYTES = 2_097_152L // 2 MB high-throughput bounded chunks
        private const val PARALLEL_RANGE_WORKERS = 4
        private const val HLS_PARALLEL_WORKERS = 6
        internal const val MIN_VALID_MEDIA_BYTES = 16_384L // Reject tiny/corrupt byte-sized downloads
        @Volatile
        internal var active = false

        fun isConversionRunning(): Boolean = active

        /** Returns true when FFmpeg reported an explicit non-zero process exit code. */
        internal fun hasFfmpegNonZeroExit(rawFfmpegError: String?): Boolean {
            val err = rawFfmpegError?.trim().orEmpty()
            val match = Regex("exit=(-?\\d+)").find(err) ?: return false
            val code = match.groupValues[1].toIntOrNull() ?: return false
            return code != 0
        }

        /** Formats a loud FFmpeg failure preserving the exact exit code and stderr tail verbatim. */
        internal fun formatFfmpegFailureMessage(targetFormat: String, rawFfmpegError: String?): String {
            val fmt = targetFormat.trim().uppercase(Locale.ROOT)
            val tail = rawFfmpegError?.trim().orEmpty().ifBlank { "no stderr output" }
            return "FFmpeg transcode to $fmt failed: $tail"
        }

        /**
         * Resolves top-level online engine priority order.
         * Prioritizes the upgraded yt-dlp + PO Token + FFmpeg engine FIRST by default (and whenever
         * a PO Token is provided), keeping Fast Gateway immediately behind as automatic fallback.
         */
        internal fun resolveEngineOrder(
            downloadEngineMode: String,
            preferYtDlpEngine: Boolean,
            hasExplicitPoToken: Boolean = false
        ): List<String> {
            val forceGatewayOnly = !hasExplicitPoToken &&
                !preferYtDlpEngine &&
                downloadEngineMode == ReVancedEngine.ENGINE_GATEWAY_FAST
            return if (forceGatewayOnly) {
                listOf(
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP
                )
            } else {
                listOf(
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY
                )
            }
        }

        /**
         * Resolves Quadra-Engine routing order across all 4 engines:
         * - Engine 1: `newpipe_extractor` (sub-second pure-Kotlin extractor)
         * - Engine 2: `ytdlnis_turbo` (YTDLnis-style 8-fragment Turbo yt-dlp profile)
         * - Engine 3: `seal_ytdlp` (Seal yt-dlp Nightly)
         * - Engine 4: `fast_gateway` (multi-client InnerTube/Piped/Invidious fallback)
         * Ranked dynamically by [ConversionPriorityMemory] success-history weighted scoring.
         */
        internal fun resolveQuadraEngineOrder(
            context: Context?,
            engineBucket: String,
            downloadEngineMode: String,
            preferYtDlpEngine: Boolean,
            hasExplicitPoToken: Boolean = false,
            isYouTube: Boolean = true,
            platform: MediaLink.Platform = MediaLink.Platform.YOUTUBE
        ): List<String> {
            val defaults = when {
                !isYouTube && (platform == MediaLink.Platform.SOUNDCLOUD || platform == MediaLink.Platform.BANDCAMP) -> listOf(
                    ConversionPriorityMemory.ENGINE_NEWPIPE,
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP
                )
                !isYouTube -> listOf(
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY
                )
                hasExplicitPoToken -> listOf(
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                    ConversionPriorityMemory.ENGINE_NEWPIPE,
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY
                )
                !preferYtDlpEngine && downloadEngineMode == ReVancedEngine.ENGINE_GATEWAY_FAST -> listOf(
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY,
                    ConversionPriorityMemory.ENGINE_NEWPIPE,
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP
                )
                else -> listOf(
                    ConversionPriorityMemory.ENGINE_NEWPIPE,
                    ConversionPriorityMemory.ENGINE_YTDLNIS_TURBO,
                    ConversionPriorityMemory.ENGINE_SEAL_YTDLP,
                    ConversionPriorityMemory.ENGINE_FAST_GATEWAY
                )
            }
            return ConversionPriorityMemory.prioritize(context, engineBucket, defaults) { it }
        }

        fun computeRemainingRanges(
            startOffset: Long,
            totalLength: Long,
            chunkSize: Long = CHUNK_SIZE_BYTES
        ): List<LongRange> {
            if (startOffset >= totalLength || chunkSize <= 0L) return emptyList()
            val out = ArrayList<LongRange>()
            var pos = startOffset
            while (pos < totalLength) {
                val end = minOf(pos + chunkSize - 1L, totalLength - 1L)
                out.add(pos..end)
                pos = end + 1L
            }
            return out
        }

        fun parseContentRangeTotal(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val slash = header.lastIndexOf('/')
            if (slash < 0 || slash == header.lastIndex) return -1L
            return header.substring(slash + 1).trim().toLongOrNull() ?: -1L
        }

        /**
         * Determines whether an HTTP response is a partial byte range rather than a full 200 OK body.
         * Avoids issuing bogus Stage 2B range requests when `googlevideo.com` ignores `&range=` and
         * returns the complete file with status 200.
         */
        fun isRangeResponsePartial(
            responseCode: Int,
            upstreamTotal: Long,
            isGoogleVideo: Boolean,
            useChunked: Boolean,
            bodyLen: Long,
            requestedRangeLen: Long
        ): Boolean {
            if (responseCode == 206 || upstreamTotal > 0L) return true
            return isGoogleVideo && useChunked && bodyLen > 0L && requestedRangeLen > 0L && bodyLen <= requestedRangeLen
        }

        /**
         * Sniffs merged HLS segment header bytes so MPEG-TS streams (sync byte 0x47 every 188 B)
         * or raw ADTS AAC streams aren't mislabeled as `.mp4` and rejected by container verification.
         */
        fun detectHlsContainerExt(header: ByteArray): String {
            if (header.size >= 189 && header[0] == 0x47.toByte() && header[188] == 0x47.toByte()) {
                return "ts"
            }
            if (header.size >= 1 && header[0] == 0x47.toByte() && header.size < 188) {
                return "ts"
            }
            if (header.size >= 2 && header[0] == 0xFF.toByte() &&
                ((header[1].toInt() and 0xF6) == 0xF0)
            ) {
                return "aac"
            }
            return "mp4"
        }

        /** Picks the HLS variant matching targetHeight (0 = Auto/Best Available, or 360/480/720/1080), falling back to highest bandwidth. */
        fun selectBestHlsVariant(lines: List<String>, targetHeight: Int): String? {
            var bestUrl: String? = null
            var bestScore = Long.MIN_VALUE
            val cap = if (targetHeight > 0) targetHeight else Int.MAX_VALUE
            for (i in lines.indices) {
                val line = lines[i]
                if (!line.startsWith("#EXT-X-STREAM-INF") || i + 1 >= lines.size) continue
                val nextLine = lines[i + 1]
                if (nextLine.startsWith("#")) continue
                val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val height = Regex("RESOLUTION=\\d+x(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val score = if (height > 0) {
                    if (height <= cap) {
                        1_000_000_000L + height * 100_000L + bw / 1000L
                    } else {
                        500_000_000L - abs(height - cap) * 100_000L
                    }
                } else {
                    bw
                }
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = nextLine
                }
            }
            return bestUrl
        }
    }
}
