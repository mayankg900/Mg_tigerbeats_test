package com.example

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pipeline B Network Layer & Stream Sanitizer:
 * 1) Keeps legacy /proxy/ route retired (410 Gone) for security audit compliance.
 * 2) Blocks YouTube & web ad/tracker hosts at the WebView layer.
 * 3) Sniffs HLS (.m3u8), DASH (.mpd), YouTube videoplayback, and direct audio/video streams,
 *    stripping MSE chunk parameters (&range=, &rn=, &rbuf=, &ump=) so downloads fetch full files instead of tiny byte ranges.
 * 4) Proxies /__cors_proxy__?url=... with HTTP 206 Partial Content Range support for allowlisted HTTPS media/API hosts.
 */
object CorsRangeWebViewInterceptor {

    private val adBlockRules = listOf(
        "doubleclick.net",
        "googleads.g.doubleclick.net",
        "pubads.g.doubleclick.net",
        "static.doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "fundingchoicesmessages.google.com",
        "s0.2mdn.net",
        "ads.youtube.com",
        "youtube.com/pagead/",
        "youtube.com/api/stats/ads",
        "youtube.com/api/stats/atr",
        "youtube.com/ptracking",
        "youtube.com/get_midroll_info",
        "youtube.com/youtubei/v1/log_event",
        "youtube.com/api/stats/qoe",
        "youtube.com/api/stats/playback",
        "youtube.com/api/stats/watchtime",
        "youtube.com/generate_204",
        "play.google.com/log",
        "google-analytics.com",
        "googletagmanager.com",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "popads.net"
    )

    private val videoExtRegex = Regex(".*\\.(mp4|webm|mkv)(\\?.*)?$")
    private val audioExtRegex = Regex(".*\\.(mp3|m4a|aac|flac|opus|ogg)(\\?.*)?$")

    private val strippedChunkParams = setOf("range", "rn", "rbuf", "ump", "srfvp", "alr")

    private val allowedProxySuffixes = listOf(
        "googlevideo.com",
        "kavin.rocks",
        "private.coffee",
        "adminforge.de",
        "drgns.space",
        "r4fo.com",
        "leptons.xyz",
        "nadeko.net",
        "nerdvpn.de",
        "artemislena.eu",
        "protokolla.fi",
        "lrclib.net",
        "ytimg.com",
        "noembed.com"
    )

    fun isBlockedAdUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrEmpty()) return false
        val lower = rawUrl.lowercase(Locale.ROOT)
        return adBlockRules.any { lower.contains(it) }
    }

    fun emptyBlockedResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "UTF-8",
        204,
        "No Content",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0))
    )

    fun detectStreamType(rawUrl: String?): String? {
        if (rawUrl.isNullOrEmpty() || isBlockedAdUrl(rawUrl)) return null
        val u = rawUrl.lowercase(Locale.ROOT)
        if (u.contains("googlevideo.com/videoplayback")) {
            // Skip UMP/SABR multiplexed control packets that cannot be downloaded as standalone files
            if (u.contains("ump=1") && !u.contains("clen=")) return null
            val mime = try { Uri.parse(rawUrl).getQueryParameter("mime")?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
            val clen = extractClen(rawUrl)
            val sizeTag = if (clen > 0) " · ${formatBytes(clen)}" else ""
            return when {
                mime.startsWith("audio/") -> "YouTube Audio$sizeTag"
                mime.startsWith("video/") -> "YouTube Video$sizeTag"
                else -> "YouTube Stream$sizeTag"
            }
        }
        return when {
            u.contains(".m3u8") || u.contains("format=m3u8") || u.contains("hls_playlist") -> "HLS (.m3u8)"
            u.contains(".mpd") || u.contains("dash_manifest") -> "DASH (.mpd)"
            videoExtRegex.matches(u) -> "Video"
            audioExtRegex.matches(u) -> "Audio"
            else -> null
        }
    }

    /**
     * Strips MSE chunk-slicing parameters (&range=, &rn=, &rbuf=, &ump=, &srfvp=, &alr=) from
     * googlevideo.com/videoplayback URLs so downloads fetch the complete file rather than a 700-byte init atom.
     */
    fun normalizeStreamUrl(rawUrl: String): String {
        if (!rawUrl.contains("googlevideo.com/videoplayback", ignoreCase = true)) return rawUrl
        return try {
            val parsed = Uri.parse(rawUrl)
            val builder = parsed.buildUpon().clearQuery()
            for (name in parsed.queryParameterNames) {
                if (name.lowercase(Locale.ROOT) in strippedChunkParams) continue
                for (value in parsed.getQueryParameters(name)) {
                    builder.appendQueryParameter(name, value)
                }
            }
            builder.build().toString()
        } catch (_: Exception) {
            rawUrl
        }
    }

    /** Collapses repeated MSE chunks of the same YouTube itag+video into one clean entry in the sniffer list. */
    fun streamDedupeKey(rawUrl: String): String {
        val normalized = normalizeStreamUrl(rawUrl)
        if (!normalized.contains("googlevideo.com/videoplayback", ignoreCase = true)) return normalized
        return try {
            val parsed = Uri.parse(normalized)
            val itag = parsed.getQueryParameter("itag").orEmpty()
            val id = parsed.getQueryParameter("id") ?: parsed.getQueryParameter("ei") ?: parsed.getQueryParameter("clen").orEmpty()
            if (itag.isNotEmpty() && id.isNotEmpty()) "yt:$id:$itag" else normalized
        } catch (_: Exception) {
            normalized
        }
    }

    fun extractClen(rawUrl: String?): Long {
        if (rawUrl.isNullOrBlank()) return -1L
        return try {
            Uri.parse(rawUrl).getQueryParameter("clen")?.toLongOrNull() ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    private fun isAllowedProxyTarget(target: String?): Boolean {
        if (target.isNullOrBlank()) return false
        return try {
            val u = Uri.parse(target)
            if (!"https".equals(u.scheme, ignoreCase = true) || u.userInfo != null) return false
            val host = u.host?.lowercase(Locale.ROOT) ?: return false
            allowedProxySuffixes.any { host == it || host.endsWith(".$it") }
        } catch (_: Exception) {
            false
        }
    }

    fun handleProxyRequest(request: WebResourceRequest?): WebResourceResponse? {
        val uri = request?.url ?: return null
        val host = uri.host
        val path = uri.path
        if (host != "appassets.androidplatform.net" || path == null) return null

        // Keep legacy /proxy/ retired
        if (path.startsWith("/proxy/")) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                410,
                "Gone",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0))
            )
        }

        if (path != "/__cors_proxy__") return null

        val headers = HashMap<String, String>().apply {
            put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net")
            put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
            put("Access-Control-Allow-Headers", "Range, Content-Type")
            put("Access-Control-Expose-Headers", "Content-Range, Content-Length, Accept-Ranges")
        }

        val method = request.method ?: "GET"
        if ("OPTIONS".equals(method, ignoreCase = true)) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                200,
                "OK",
                headers,
                ByteArrayInputStream(ByteArray(0))
            )
        }

        val rawTarget = uri.getQueryParameter("url")
        if (!isAllowedProxyTarget(rawTarget)) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                403,
                "Forbidden",
                headers,
                ByteArrayInputStream("Host not allowed".toByteArray(StandardCharsets.UTF_8))
            )
        }

        val target = normalizeStreamUrl(rawTarget!!)

        return try {
            var currentUrl = target
            var conn: HttpURLConnection? = null
            var redirects = 0
            while (redirects < 4) {
                val nextConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 12000
                    instanceFollowRedirects = false
                    requestMethod = if ("HEAD".equals(method, ignoreCase = true)) "HEAD" else "GET"
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    )
                    val rangeHeader = request.requestHeaders?.entries
                        ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
                    if (!rangeHeader.isNullOrBlank()) {
                        setRequestProperty("Range", rangeHeader)
                    }
                }
                val code = nextConn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = nextConn.getHeaderField("Location")
                    nextConn.disconnect()
                    if (loc == null || !isAllowedProxyTarget(loc)) {
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Forbidden",
                            headers,
                            ByteArrayInputStream("Redirect host not allowed".toByteArray(StandardCharsets.UTF_8))
                        )
                    }
                    currentUrl = loc
                    redirects++
                    continue
                }
                conn = nextConn
                break
            }

            if (conn == null) {
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    502,
                    "Bad Gateway",
                    headers,
                    ByteArrayInputStream("Too many redirects".toByteArray(StandardCharsets.UTF_8))
                )
            }

            val status = conn.responseCode
            val reason = conn.responseMessage ?: if (status == 206) "Partial Content" else "OK"
            val mime = conn.contentType?.substringBefore(';')?.trim().takeIf { !it.isNullOrBlank() }
                ?: "application/octet-stream"

            val clen = extractClen(currentUrl)
            val upstreamRange = conn.getHeaderField("Content-Range")
            val upstreamLen = conn.getHeaderField("Content-Length")
            if (upstreamRange != null) {
                headers["Content-Range"] = upstreamRange
            }
            if (upstreamLen != null) {
                headers["Content-Length"] = upstreamLen
            } else if (clen > 0 && status == 200) {
                headers["Content-Length"] = clen.toString()
            }
            headers["Accept-Ranges"] = conn.getHeaderField("Accept-Ranges") ?: "bytes"

            val stream = (if (status >= 400) conn.errorStream else conn.inputStream)
                ?: ByteArrayInputStream(ByteArray(0))
            WebResourceResponse(mime, null, status, reason, headers, stream)
        } catch (_: Exception) {
            WebResourceResponse(
                "text/plain",
                "UTF-8",
                502,
                "Bad Gateway",
                headers,
                ByteArrayInputStream("Proxy error".toByteArray(StandardCharsets.UTF_8))
            )
        }
    }
}
