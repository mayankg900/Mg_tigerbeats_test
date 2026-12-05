package com.mg.tigerbeats.studio;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pipeline B Network Layer:
 * 1) Keeps legacy /proxy/ route retired (410 Gone) for security audit compliance.
 * 2) Blocks YouTube & web ad/tracker hosts at the WebView layer.
 * 3) Sniffs HLS (.m3u8), DASH (.mpd), YouTube videoplayback, and direct audio/video streams.
 * 4) Proxies /__cors_proxy__?url=... with HTTP 206 Partial Content Range support for allowlisted HTTPS media/API hosts.
 */
final class CorsRangeWebViewInterceptor {

    private static final List<String> AD_BLOCK_RULES = Arrays.asList(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "youtube.com/pagead/",
            "youtube.com/api/stats/ads",
            "youtube.com/ptracking",
            "youtube.com/get_midroll_info",
            "youtube.com/youtubei/v1/log_event",
            "google-analytics.com",
            "googletagmanager.com",
            "adnxs.com",
            "taboola.com",
            "outbrain.com",
            "popads.net"
    );

    static boolean isBlockedAdUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) return false;
        String lower = rawUrl.toLowerCase(Locale.ROOT);
        for (String rule : AD_BLOCK_RULES) {
            if (lower.contains(rule)) return true;
        }
        return false;
    }

    static WebResourceResponse emptyBlockedResponse() {
        return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    static String detectStreamType(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty() || isBlockedAdUrl(rawUrl)) return null;
        String u = rawUrl.toLowerCase(Locale.ROOT);
        if (u.contains(".m3u8") || u.contains("format=m3u8") || u.contains("hls_playlist")) return "HLS (.m3u8)";
        if (u.contains(".mpd") || u.contains("dash_manifest")) return "DASH (.mpd)";
        if (u.contains("googlevideo.com/videoplayback")) return "YouTube Stream";
        if (u.matches(".*\.(mp4|webm|mkv)(\?.*)?$")) return "Video";
        if (u.matches(".*\.(mp3|m4a|aac|flac|opus|ogg)(\?.*)?$")) return "Audio";
        return null;
    }

    private static boolean isAllowedProxyTarget(String target) {
        try {
            Uri u = Uri.parse(target);
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) return false;
            String host = u.getHost().toLowerCase(Locale.ROOT);
            return host.endsWith("googlevideo.com")
                    || host.endsWith("kavin.rocks")
                    || host.endsWith("private.coffee")
                    || host.endsWith("adminforge.de")
                    || host.endsWith("drgns.space")
                    || host.endsWith("r4fo.com")
                    || host.endsWith("lrclib.net")
                    || host.endsWith("ytimg.com")
                    || host.endsWith("noembed.com");
        } catch (Exception ignored) {
            return false;
        }
    }

    static WebResourceResponse handleProxyRequest(WebResourceRequest r) {
        if (r == null || r.getUrl() == null) return null;
        String host = r.getUrl().getHost();
        String path = r.getUrl().getPath();
        if (!"appassets.androidplatform.net".equals(host) || path == null) return null;

        // Keep legacy /proxy/ retired
        if (path.startsWith("/proxy/")) {
            return new WebResourceResponse("text/plain", "UTF-8", 410, "Gone",
                    Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
        }

        if (!"/__cors_proxy__".equals(path)) return null;

        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net");
        headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
        headers.put("Access-Control-Allow-Headers", "Range, Content-Type");
        headers.put("Access-Control-Expose-Headers", "Content-Range, Content-Length, Accept-Ranges");

        if ("OPTIONS".equalsIgnoreCase(r.getMethod())) {
            return new WebResourceResponse("text/plain", "UTF-8", 200, "OK",
                    headers, new ByteArrayInputStream(new byte[0]));
        }

        String target = r.getUrl().getQueryParameter("url");
        if (target == null || !isAllowedProxyTarget(target)) {
            return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                    headers, new ByteArrayInputStream("Host not allowed".getBytes(StandardCharsets.UTF_8)));
        }

        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("HEAD".equalsIgnoreCase(r.getMethod()) ? "HEAD" : "GET");
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36");

            Map<String, String> reqHeaders = r.getRequestHeaders();
            if (reqHeaders != null && reqHeaders.containsKey("Range")) {
                conn.setRequestProperty("Range", reqHeaders.get("Range"));
            }

            int status = conn.getResponseCode();
            String reason = conn.getResponseMessage() != null ? conn.getResponseMessage() : (status == 206 ? "Partial Content" : "OK");
            String mime = conn.getContentType() != null ? conn.getContentType().split(";")[0].trim() : "application/octet-stream";

            if (conn.getHeaderField("Content-Range") != null) headers.put("Content-Range", conn.getHeaderField("Content-Range"));
            if (conn.getHeaderField("Content-Length") != null) headers.put("Content-Length", conn.getHeaderField("Content-Length"));
            headers.put("Accept-Ranges", conn.getHeaderField("Accept-Ranges") != null ? conn.getHeaderField("Accept-Ranges") : "bytes");

            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (stream == null) stream = new ByteArrayInputStream(new byte[0]);
            return new WebResourceResponse(mime, null, status, reason, headers, stream);
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "UTF-8", 502, "Bad Gateway",
                    headers, new ByteArrayInputStream(("Proxy error").getBytes(StandardCharsets.UTF_8)));
        }
    }
}
