package com.example

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Engine 1 — Sub-second pure-Kotlin YouTube extractor powered by NewPipeExtractor v0.27.2.
 * Extracts metadata, best direct audio stream, and best muxed or paired HD video+audio streams
 * over OkHttp without launching Python/yt-dlp.
 */
object NewPipeExtractorEngine {

    private const val TAG = "NewPipeEngine"
    const val GATEWAY_LABEL = "NewPipe Native"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"

    @Volatile
    private var initialized = false

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private class OkHttpNewPipeDownloader(
        private val client: OkHttpClient
    ) : Downloader() {

        @Throws(IOException::class, ReCaptchaException::class)
        override fun execute(request: Request): Response {
            val httpMethod = request.httpMethod()
            val url = request.url()
            val headers = request.headers()
            val dataToSend = request.dataToSend()

            val body = when {
                dataToSend != null -> dataToSend.toRequestBody(null)
                httpMethod.equals("POST", ignoreCase = true) ||
                    httpMethod.equals("PUT", ignoreCase = true) ||
                    httpMethod.equals("PATCH", ignoreCase = true) ->
                    ByteArray(0).toRequestBody(null)
                else -> null
            }

            val reqBuilder = okhttp3.Request.Builder()
                .method(httpMethod, body)
                .url(url)
                .header("User-Agent", USER_AGENT)

            for ((headerName, values) in headers) {
                if (values.size > 1) {
                    reqBuilder.removeHeader(headerName)
                    for (value in values) {
                        reqBuilder.addHeader(headerName, value)
                    }
                } else if (values.size == 1) {
                    reqBuilder.header(headerName, values[0])
                }
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", url)
                }
                val respBody = resp.body?.string().orEmpty()
                val latestUrl = resp.request.url.toString()
                return Response(
                    resp.code,
                    resp.message,
                    resp.headers.toMultimap(),
                    respBody,
                    latestUrl
                )
            }
        }
    }

    @Synchronized
    fun ensureInitialized(client: OkHttpClient = defaultHttpClient) {
        if (initialized) return
        NewPipe.init(
            OkHttpNewPipeDownloader(client),
            Localization.DEFAULT,
            ContentCountry.DEFAULT
        )
        initialized = true
    }

    data class ExtractedMedia(
        val title: String,
        val uploader: String,
        val durationSec: Long,
        val resolvedStream: ResolvedStream
    )

    fun extractYouTubeMedia(
        urlOrVideoId: String,
        wantVideo: Boolean,
        quality: Int,
        proxyUrl: String? = null
    ): ExtractedMedia {
        val videoId = MediaLink.extractVideoId(urlOrVideoId)
        val canonicalUrl = if (videoId != null) {
            "https://www.youtube.com/watch?v=$videoId"
        } else {
            val cleaned = urlOrVideoId.trim()
            if (!cleaned.startsWith("https://", ignoreCase = true) &&
                !cleaned.startsWith("http://", ignoreCase = true)
            ) {
                throw IllegalArgumentException("NewPipeExtractor requires a valid YouTube or HTTPS URL.")
            }
            cleaned
        }

        val httpClient = if (!proxyUrl.isNullOrBlank()) {
            YouTubeGatewayClient.buildClient(proxyUrl)
        } else {
            defaultHttpClient
        }
        ensureInitialized(httpClient)
        if (!proxyUrl.isNullOrBlank()) {
            NewPipe.init(
                OkHttpNewPipeDownloader(httpClient),
                Localization.DEFAULT,
                ContentCountry.DEFAULT
            )
        }

        val info = StreamInfo.getInfo(ServiceList.YouTube, canonicalUrl)
        val title = info.name.orEmpty().trim().ifBlank { "YouTube Track" }
        val uploader = info.uploaderName.orEmpty().trim().ifBlank { "YouTube" }
        val durationSec = info.duration.coerceAtLeast(0L)
        val hlsUrl = info.hlsUrl?.trim().takeIf { !it.isNullOrEmpty() }

        val resolved = if (wantVideo) {
            selectBestVideoStream(info, title, uploader, quality, hlsUrl)
        } else {
            selectBestAudioStream(info, title, uploader, hlsUrl)
        } ?: throw IllegalStateException("NewPipeExtractor found no direct ${if (wantVideo) "MP4" else "audio"} stream.")

        Log.i(TAG, "Extracted via NewPipe [$title] wantVideo=$wantVideo mime=${resolved.mimeType}")
        return ExtractedMedia(
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            resolvedStream = resolved
        )
    }

    private fun selectBestAudioStream(
        info: StreamInfo,
        title: String,
        uploader: String,
        hlsUrl: String?
    ): ResolvedStream? {
        val candidates = info.audioStreams
            .orEmpty()
            .filter { stream ->
                stream.isUrl && stream.content.startsWith("https://", ignoreCase = true)
            }
        val bestAudio = pickBestAudio(candidates)
        if (bestAudio != null) {
            val mime = bestAudio.format?.mimeType?.takeIf { it.isNotBlank() } ?: "audio/mp4"
            return ResolvedStream(
                streamUrl = bestAudio.content,
                title = title,
                author = uploader,
                mimeType = mime,
                gatewayName = GATEWAY_LABEL,
                userAgent = USER_AGENT,
                contentLength = CorsRangeWebViewInterceptor.extractClen(bestAudio.content),
                hlsManifestUrl = hlsUrl
            )
        }
        return hlsUrl?.let {
            ResolvedStream(
                streamUrl = it,
                title = title,
                author = uploader,
                mimeType = "application/x-mpegurl",
                gatewayName = "$GATEWAY_LABEL HLS",
                userAgent = USER_AGENT,
                hlsManifestUrl = it
            )
        }
    }

    private fun selectBestVideoStream(
        info: StreamInfo,
        title: String,
        uploader: String,
        quality: Int,
        hlsUrl: String?
    ): ResolvedStream? {
        val targetHeight = ConversionFormats.validateHeight(quality).let { if (it > 0) it else 1080 }
        val audioCandidates = info.audioStreams
            .orEmpty()
            .filter { it.isUrl && it.content.startsWith("https://", ignoreCase = true) }
        val bestAudio = pickBestAudio(audioCandidates)

        val videoOnlyCandidates = info.videoOnlyStreams
            .orEmpty()
            .filter { it.isUrl && it.content.startsWith("https://", ignoreCase = true) }
        val muxedCandidates = info.videoStreams
            .orEmpty()
            .filter { !it.isVideoOnly && it.isUrl && it.content.startsWith("https://", ignoreCase = true) }

        if (bestAudio != null && videoOnlyCandidates.isNotEmpty()) {
            val bestVidOnly = pickBestVideo(videoOnlyCandidates, targetHeight)
            if (bestVidOnly != null && bestVidOnly.height >= 480) {
                val mime = bestVidOnly.format?.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
                return ResolvedStream(
                    streamUrl = bestVidOnly.content,
                    title = title,
                    author = uploader,
                    mimeType = mime,
                    gatewayName = "$GATEWAY_LABEL HD",
                    userAgent = USER_AGENT,
                    contentLength = CorsRangeWebViewInterceptor.extractClen(bestVidOnly.content),
                    hlsManifestUrl = hlsUrl,
                    pairedAudioUrl = bestAudio.content,
                    pairedAudioContentLength = CorsRangeWebViewInterceptor.extractClen(bestAudio.content)
                )
            }
        }

        val bestMuxed = pickBestVideo(muxedCandidates, targetHeight)
        if (bestMuxed != null) {
            val mime = bestMuxed.format?.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
            return ResolvedStream(
                streamUrl = bestMuxed.content,
                title = title,
                author = uploader,
                mimeType = mime,
                gatewayName = GATEWAY_LABEL,
                userAgent = USER_AGENT,
                contentLength = CorsRangeWebViewInterceptor.extractClen(bestMuxed.content),
                hlsManifestUrl = hlsUrl
            )
        }

        if (bestAudio != null && videoOnlyCandidates.isNotEmpty()) {
            val fallbackVid = pickBestVideo(videoOnlyCandidates, targetHeight)
            if (fallbackVid != null) {
                return ResolvedStream(
                    streamUrl = fallbackVid.content,
                    title = title,
                    author = uploader,
                    mimeType = fallbackVid.format?.mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4",
                    gatewayName = "$GATEWAY_LABEL HD",
                    userAgent = USER_AGENT,
                    contentLength = CorsRangeWebViewInterceptor.extractClen(fallbackVid.content),
                    hlsManifestUrl = hlsUrl,
                    pairedAudioUrl = bestAudio.content,
                    pairedAudioContentLength = CorsRangeWebViewInterceptor.extractClen(bestAudio.content)
                )
            }
        }

        return hlsUrl?.let {
            ResolvedStream(
                streamUrl = it,
                title = title,
                author = uploader,
                mimeType = "application/x-mpegurl",
                gatewayName = "$GATEWAY_LABEL HLS",
                userAgent = USER_AGENT,
                hlsManifestUrl = it
            )
        }
    }

    private fun pickBestAudio(streams: List<AudioStream>): AudioStream? {
        return streams.maxWithOrNull(
            compareBy<AudioStream>(
                {
                    val mime = it.format?.mimeType?.lowercase(Locale.ROOT).orEmpty()
                    if (mime.contains("mp4") || mime.contains("m4a")) 2 else 1
                },
                { it.averageBitrate }
            )
        )
    }

    private fun pickBestVideo(streams: List<VideoStream>, maxHeight: Int): VideoStream? {
        val withinCap = streams.filter { it.height <= 0 || it.height <= maxHeight }
        val pool = withinCap.ifEmpty { streams }
        return pool.maxWithOrNull(
            compareBy<VideoStream>(
                {
                    val suffix = it.format?.suffix?.lowercase(Locale.ROOT).orEmpty()
                    val codec = it.codec.orEmpty().lowercase(Locale.ROOT)
                    when {
                        suffix == "mp4" && codec.startsWith("avc") -> 4
                        suffix == "mp4" -> 3
                        suffix == "webm" -> 2
                        else -> 1
                    }
                },
                { it.height },
                { it.bitrate }
            )
        )
    }
}
