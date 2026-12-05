package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pipeline A — On-Device Media Download & Export Service.
 * Engineered with NewPipeExtractor / OuterTune chunked byte-range downloading and strict file-size verification:
 * - Strips MSE chunk parameters (&range=, &rn=, &rbuf=, &ump=) from googlevideo URLs.
 * - Downloads googlevideo streams in 512 KB bounded chunks using &range=start-end (or HTTP Range headers)
 *   to prevent open-ended GET throttling, HTTP 403 mid-stream cutoffs, and tiny byte-sized files.
 * - Verifies Content-Type, magic bytes (rejecting HTML/JSON error pages), minimum media size (>= 16 KB),
 *   and expected clen/Content-Range completeness before committing to MediaStore Downloads.
 * - Automatically fails over across InnerTube IOS, ANDROID_VR, TV_EMBEDDED, HLS manifests (with #EXT-X-MAP
 *   init segment support), Piped, and Invidious candidates.
 */
class ConversionService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var running = false
    @Volatile private var activeCall: Call? = null
    @Volatile private var workDir: File? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "TigerBeats Conversion", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelCurrent()
            return START_NOT_STICKY
        }
        if (intent == null || intent.action != ACTION_START) return START_NOT_STICKY
        if (running) return START_NOT_STICKY
        running = true
        active = true
        cancelled.set(false)

        val power = getSystemService(POWER_SERVICE) as? PowerManager
        if (power != null) {
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TigerBeats:Conversion")
            wakeLock?.acquire(TimeUnit.HOURS.toMillis(2))
        }
        startForeground(NOTIFICATION_ID, notification("Preparing download…"))

        val input = intent.getStringExtra("input")
        val source = intent.getStringExtra("source")
        val mode = intent.getStringExtra("mode")
        val quality = intent.getIntExtra("quality", 720)
        val outName = intent.getStringExtra("outName")
        val proxyUrl = intent.getStringExtra("proxyUrl")

        executor.execute { process(input, source, mode, quality, outName, proxyUrl) }
        return START_NOT_STICKY
    }

    private fun process(
        rawUrl: String?,
        source: String?,
        mode: String?,
        quality: Int,
        outputName: String?,
        proxyUrl: String?
    ) {
        try {
            val format = (mode ?: "mp3").replace("yt-", "").lowercase(Locale.ROOT)
            if (format != "mp3" && format != "mp4") {
                throw IllegalArgumentException("Choose MP3 or MP4 output.")
            }
            if (source != null && Uri.parse(source).scheme != "content") {
                throw IllegalArgumentException("Choose a local file.")
            }
            val targetUrl = if (source == null) {
                MediaLink.canonicalOrDirectMedia(rawUrl) ?: throw IllegalArgumentException("Unsupported media link")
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
                val ext = if (format == "mp4") "mp4" else extensionNoDot(title).ifBlank { "mp3" }
                outputFile = File(dir, "output.$ext")
                update("Processing local media", 25, "running", null, null)
                copyInput(uri, outputFile)
                outMime = if (format == "mp4") "video/mp4" else "audio/mpeg"
                outExt = ext
            } else {
                val videoId = MediaLink.extractVideoId(targetUrl)
                val wantVideo = format == "mp4"
                val downloaded = if (videoId != null) {
                    downloadFromYouTube(videoId, wantVideo, quality, proxyUrl, dir)
                } else {
                    downloadFromDirectOrHls(targetUrl!!, wantVideo, proxyUrl, dir)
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

            val requested = outputName?.trim().takeIf { !it.isNullOrEmpty() } ?: title
            val finalName = "${safeName(stripExtension(requested))}.$outExt"
            val sizeLabel = CorsRangeWebViewInterceptor.formatBytes(outputFile.length())
            update("Saving $sizeLabel to Downloads…", 95, "running", null, null)
            val saved = saveToDownloads(outputFile, finalName, outMime)
                ?: throw IllegalStateException("Android could not save the file to Downloads.")
            remember(saved, finalName, format)
            update("Completed · $sizeLabel · Downloads/TigerBeatsStudio/$finalName", 100, "complete", saved.toString(), finalName)
        } catch (_: CancelledException) {
            update("Download cancelled.", 0, "cancelled", null, null)
        } catch (e: Exception) {
            Log.w("TigerBeats", "Conversion stopped: ${e.javaClass.simpleName}: ${e.message}")
            if (cancelled.get()) {
                update("Conversion cancelled.", 0, "cancelled", null, null)
            } else {
                update(ConversionFailure.classify(e).diagnostic(), 0, "error", null, null)
            }
        } finally {
            deleteTree(workDir)
            workDir = null
            activeCall = null
            running = false
            active = false
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private data class DownloadedMedia(
        val file: File,
        val title: String,
        val mimeType: String,
        val extension: String
    )

    private fun downloadFromYouTube(
        videoId: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String?,
        dir: File
    ): DownloadedMedia {
        update("Resolving verified media streams…", 4, "running", null, null)
        val client = YouTubeGatewayClient.buildClient(proxyUrl)
        val candidates = YouTubeGatewayClient.resolveStreamCandidates(videoId, wantVideo, quality, proxyUrl)
        if (candidates.isEmpty()) {
            throw IllegalStateException("The site did not provide a compatible ${if (wantVideo) "MP4" else "audio"} stream.")
        }

        var lastError: Exception? = null
        val triedHls = HashSet<String>()

        for ((index, candidate) in candidates.withIndex()) {
            checkCancelled()
            val candidateFile = File(dir, "cand_$index.tmp")
            try {
                update("Fetching via ${candidate.gatewayName} (${index + 1}/${candidates.size})…", 8, "running", null, null)
                if (candidate.mimeType.contains("mpegurl") || candidate.streamUrl.contains(".m3u8", ignoreCase = true)) {
                    if (triedHls.add(candidate.streamUrl)) {
                        return downloadHlsPlaylist(client, candidate.streamUrl, candidate.userAgent, candidate.title, dir)
                    }
                    continue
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
                    val mime = if (wantVideo) "video/mp4" else candidate.mimeType
                    return DownloadedMedia(finalFile, candidate.title, mime, ext)
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                candidateFile.delete()
                Log.w("TigerBeats", "Candidate ${candidate.gatewayName} failed: ${e.message}")
                // If this candidate also supplied an HLS manifest (e.g., InnerTube iOS), try it next
                val hls = candidate.hlsManifestUrl
                if (!hls.isNullOrBlank() && triedHls.add(hls)) {
                    try {
                        update("Switching to HLS manifest via ${candidate.gatewayName}…", 10, "running", null, null)
                        return downloadHlsPlaylist(client, hls, candidate.userAgent, candidate.title, dir)
                    } catch (hlsErr: CancelledException) {
                        throw hlsErr
                    } catch (hlsErr: Exception) {
                        lastError = hlsErr
                        Log.w("TigerBeats", "HLS fallback failed: ${hlsErr.message}")
                    }
                }
            }
        }

        throw lastError ?: IllegalStateException("The site did not provide a compatible ${if (wantVideo) "MP4" else "audio"} stream.")
    }

    private fun downloadFromDirectOrHls(
        mediaUrl: String,
        wantVideo: Boolean,
        proxyUrl: String?,
        dir: File
    ): DownloadedMedia {
        update("Connecting to media stream…", 6, "running", null, null)
        val client = YouTubeGatewayClient.buildClient(proxyUrl)
        // Strip MSE chunk params (&range=0-715) from any sniffed googlevideo URL!
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(mediaUrl)
        val lower = cleanUrl.lowercase(Locale.ROOT)
        if (lower.contains(".m3u8") || lower.contains("format=m3u8") || lower.contains("hls_playlist")) {
            return downloadHlsPlaylist(client, cleanUrl, YouTubeGatewayClient.UA_CHROME_MOBILE, "HLS_Stream", dir)
        }

        var retries = 0
        while (true) {
            checkCancelled()
            val dest = File(dir, "direct.tmp")
            try {
                // Quick check if server responds with an M3U8 playlist even without .m3u8 extension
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
                return downloadHlsSegmentsFromText(client, cleanUrl, e.playlistText, YouTubeGatewayClient.UA_CHROME_MOBILE, "HLS_Stream", dir)
            } catch (e: CancelledException) {
                dest.delete()
                throw e
            } catch (e: Exception) {
                dest.delete()
                activeCall = null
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

    /**
     * NewPipeExtractor / OuterTune style bounded byte-range chunk downloader:
     * - For googlevideo.com streams (or any URL with known clen / range support), fetches in 512 KB chunks
     *   using &range=start-end (or HTTP Range headers) to avoid open-ended GET throttling & mid-stream 403s.
     * - Verifies Content-Type, rejects HTML/JSON error pages via magic-byte check, and enforces expected total size.
     */
    private fun downloadChunkedOrDirect(
        client: OkHttpClient,
        rawUrl: String,
        userAgent: String,
        knownLength: Long,
        dest: File,
        label: String
    ): Long {
        val cleanUrl = CorsRangeWebViewInterceptor.normalizeStreamUrl(rawUrl)
        val isGoogleVideo = cleanUrl.contains("googlevideo.com/videoplayback", ignoreCase = true)
        var totalExpected = if (knownLength > 0L) knownLength else CorsRangeWebViewInterceptor.extractClen(cleanUrl)

        var offset = 0L
        var lastPct = 8
        var chunkIndex = 0
        val buf = ByteArray(65536)

        FileOutputStream(dest).use { out ->
            while (true) {
                checkCancelled()
                val useChunked = isGoogleVideo || totalExpected > CHUNK_SIZE_BYTES
                val chunkEnd = if (totalExpected > 0L) {
                    minOf(offset + CHUNK_SIZE_BYTES - 1L, totalExpected - 1L)
                } else {
                    offset + CHUNK_SIZE_BYTES - 1L
                }

                val reqUrl = if (isGoogleVideo && useChunked) {
                    YouTubeGatewayClient.appendRangeQueryIfGoogleVideo(cleanUrl, offset, chunkEnd)
                } else {
                    cleanUrl
                }

                val reqBuilder = Request.Builder()
                    .url(reqUrl)
                    .header("User-Agent", userAgent)
                    .header("Accept", "*/*")

                if (!isGoogleVideo && useChunked) {
                    reqBuilder.header("Range", "bytes=$offset-$chunkEnd")
                }

                val call = client.newCall(reqBuilder.build())
                activeCall = call
                var chunkBytesRead = 0L
                var responseCode: Int
                var isPartial = false
                var upstreamTotal = -1L

                call.execute().use { resp ->
                    responseCode = resp.code
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP error $responseCode")
                    }
                    val rawMime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    if (offset == 0L && (rawMime.contains("mpegurl") || rawMime.contains("vnd.apple.mpegurl"))) {
                        val playlistText = resp.body?.string().orEmpty()
                        activeCall = null
                        throw HlsRedirectDetectedException(playlistText)
                    }
                    if (rawMime.startsWith("text/html") || rawMime.contains("application/json") || rawMime.startsWith("text/plain")) {
                        throw IllegalStateException("The site returned $rawMime instead of a media stream.")
                    }

                    isPartial = (responseCode == 206) || (isGoogleVideo && useChunked)
                    upstreamTotal = parseContentRangeTotal(resp.header("Content-Range"))
                    if (upstreamTotal > 0L) {
                        totalExpected = upstreamTotal
                    } else if (!isPartial && resp.body != null && resp.body!!.contentLength() > 0L) {
                        totalExpected = resp.body!!.contentLength()
                    }

                    val body = resp.body ?: throw IllegalStateException("The site did not provide a compatible stream.")
                    body.byteStream().use { input ->
                        var checkedHeader = offset > 0L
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
                            out.write(buf, 0, n)
                            chunkBytesRead += n
                            offset += n

                            if (totalExpected > 0L) {
                                val pct = (10 + (offset * 82 / totalExpected)).toInt().coerceIn(10, 92)
                                if (pct >= lastPct + 3) {
                                    lastPct = pct
                                    val doneStr = CorsRangeWebViewInterceptor.formatBytes(offset)
                                    val totStr = CorsRangeWebViewInterceptor.formatBytes(totalExpected)
                                    update("$label ($doneStr / $totStr)…", pct, "running", null, null)
                                }
                            }
                        }
                    }
                }
                activeCall = null
                chunkIndex++

                if (!useChunked || (!isPartial && responseCode == 200)) {
                    // Server delivered the full body in one shot
                    break
                }
                if (chunkBytesRead <= 0L) {
                    break
                }
                if (totalExpected > 0L && offset >= totalExpected) {
                    break
                }
                if (totalExpected <= 0L && chunkBytesRead < CHUNK_SIZE_BYTES) {
                    // Reached natural EOF on a server without Content-Range/clen
                    break
                }
                if (chunkIndex > 2048) {
                    throw IllegalStateException("Stream exceeded maximum safe download size.")
                }
            }
            out.flush()
        }

        // Strict completeness validation so truncated byte-sized files are NEVER saved as valid downloads
        if (offset < MIN_VALID_MEDIA_BYTES) {
            throw IllegalStateException("Downloaded data too small ($offset bytes) — stream incomplete.")
        }
        if (totalExpected > MIN_VALID_MEDIA_BYTES && offset < (totalExpected * 0.98).toLong()) {
            throw IllegalStateException(
                "Connection reset mid-stream ($offset of $totalExpected bytes received)."
            )
        }
        return offset
    }

    private fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash == header.lastIndex) return -1L
        return header.substring(slash + 1).trim().toLongOrNull() ?: -1L
    }

    private fun downloadHlsPlaylist(
        client: OkHttpClient,
        playlistUrl: String,
        userAgent: String,
        title: String,
        dir: File
    ): DownloadedMedia {
        val req = Request.Builder()
            .url(playlistUrl)
            .header("User-Agent", userAgent)
            .build()
        val call = client.newCall(req)
        activeCall = call
        val text = call.execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP error ${resp.code}")
            resp.body?.string().orEmpty()
        }
        activeCall = null
        return downloadHlsSegmentsFromText(client, playlistUrl, text, userAgent, title, dir)
    }

    private fun downloadHlsSegmentsFromText(
        client: OkHttpClient,
        baseUrl: String,
        playlistText: String,
        userAgent: String,
        title: String,
        dir: File
    ): DownloadedMedia {
        val lines = playlistText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it.startsWith("#EXT-X-KEY") && it.contains("METHOD=AES-128", ignoreCase = true) }) {
            throw IllegalStateException("Encrypted HLS stream is not supported for direct download.")
        }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            var bestBw = -1L
            var bestVariant: String? = null
            for (i in lines.indices) {
                if (lines[i].startsWith("#EXT-X-STREAM-INF") && i + 1 < lines.size) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val nextLine = lines[i + 1]
                    if (!nextLine.startsWith("#") && bw >= bestBw) {
                        bestBw = bw
                        bestVariant = nextLine
                    }
                }
            }
            val resolvedVariant = bestVariant?.let { resolveRelativeUrl(baseUrl, it) }
                ?: throw IllegalStateException("The site did not provide a compatible HLS stream.")
            return downloadHlsPlaylist(client, resolvedVariant, userAgent, title, dir)
        }

        // Support fragmented MP4 initialization segment (#EXT-X-MAP:URI="...")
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
        val dest = File(dir, "hls_stream.mp4")
        var written = 0L
        FileOutputStream(dest).use { out ->
            val buf = ByteArray(65536)
            capped.forEachIndexed { idx, segUrl ->
                checkCancelled()
                val segReq = Request.Builder()
                    .url(segUrl)
                    .header("User-Agent", userAgent)
                    .build()
                val segCall = client.newCall(segReq)
                activeCall = segCall
                segCall.execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP error ${resp.code}")
                    resp.body?.byteStream()?.use { input ->
                        while (true) {
                            checkCancelled()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                        }
                    }
                }
                activeCall = null
                val pct = (10 + ((idx + 1) * 82 / capped.size)).coerceIn(10, 92)
                if (idx == 0 || (idx + 1) % 4 == 0 || idx == capped.lastIndex) {
                    val sizeStr = CorsRangeWebViewInterceptor.formatBytes(written)
                    update("Downloading HLS (${idx + 1}/${capped.size} · $sizeStr)…", pct, "running", null, null)
                }
            }
            out.flush()
        }
        if (written < MIN_VALID_MEDIA_BYTES) {
            throw IllegalStateException("HLS download incomplete ($written bytes received).")
        }
        return DownloadedMedia(dest, title, "video/mp4", "mp4")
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
        @Suppress("DEPRECATION")
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "TigerBeatsStudio"
        )
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Could not create the Downloads folder.")
        val dest = File(dir, name)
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

    private fun remember(uri: Uri, name: String, mode: String) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("conversion_history", "[]")) } catch (_: Exception) { JSONArray() }
        val rows = JSONArray()
        rows.put(
            JSONObject()
                .put("uri", uri.toString())
                .put("name", name)
                .put("mode", mode)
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
        if (state == "running") {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(message.orEmpty()))
        }
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TigerBeats Studio Downloader")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .build()

    private fun cancelCurrent() {
        cancelled.set(true)
        try { activeCall?.cancel() } catch (_: Exception) {}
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (!running) active = false
        releaseWakeLock()
        executor.shutdownNow()
        super.onDestroy()
    }

    private class CancelledException : Exception()
    private class HlsRedirectDetectedException(val playlistText: String) : Exception()

    companion object {
        const val ACTION_START = "com.example.ACTION_START_CONVERSION"
        const val ACTION_CANCEL = "com.example.ACTION_CANCEL_CONVERSION"
        const val ACTION_BROADCAST_UPDATE = "com.example.CONVERSION_UPDATE"
        const val PREFS_NAME = "conversion_service_prefs"
        private const val CHANNEL_ID = "conversion_channel"
        private const val NOTIFICATION_ID = 9403
        private const val CHUNK_SIZE_BYTES = 524_288L // 512 KB bounded chunks (NewPipe/OuterTune pattern)
        private const val MIN_VALID_MEDIA_BYTES = 16_384L // Reject tiny/corrupt byte-sized downloads
        @Volatile
        private var active = false

        fun isConversionRunning(): Boolean = active
    }
}
