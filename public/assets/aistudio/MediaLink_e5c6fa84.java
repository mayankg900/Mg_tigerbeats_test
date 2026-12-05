package com.mg.tigerbeats.studio;

import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;

/** Canonical public video ID for YouTube + safe HTTPS media link validation for multi-site extraction. */
final class MediaLink {

    static String canonical(String input) {
        if (input == null || input.length() > 2048) return null;
        try {
            URI u = new URI(input.trim());
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getRawUserInfo() != null || u.getPort() != -1) return null;
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getRawPath() == null ? "" : u.getRawPath();
            String id = null;
            String query = u.getRawQuery();
            if (query != null) {
                for (String parameter : query.split("&", -1)) {
                    String key = parameter.split("=", 2)[0];
                    if ("list".equalsIgnoreCase(URLDecoder.decode(key, "UTF-8"))) return null;
                }
            }
            if (host.equals("youtu.be")) {
                id = path.length() > 1 ? path.substring(1) : null;
            } else if (host.matches("(www\.|m\.|music\.)?youtube\.com")) {
                if ("/watch".equals(path) && query != null) {
                    for (String pair : query.split("&")) if (pair.startsWith("v=")) id = pair.substring(2);
                } else if (path.matches("/(shorts|embed|live)/[A-Za-z0-9_-]{11}")) {
                    id = path.substring(path.lastIndexOf('/') + 1);
                }
            }
            return id != null && id.matches("[A-Za-z0-9_-]{11}") ? "https://www.youtube.com/watch?v=" + id : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Accepts canonical YouTube links OR safe HTTPS multi-site / HLS (.m3u8) / DASH (.mpd) URLs (no private/loopback hosts). */
    static String canonicalOrDirectMedia(String input) {
        String yt = canonical(input);
        if (yt != null) return yt;
        if (input == null || input.length() > 2048) return null;
        try {
            URI u = new URI(input.trim());
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getRawUserInfo() != null) return null;
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            if (host.isEmpty() || host.equals("localhost") || host.startsWith("127.") || host.startsWith("10.")
                    || host.startsWith("192.168.") || host.endsWith(".local")) return null;
            return u.toASCIIString();
        } catch (Exception ignored) {
            return null;
        }
    }
}
