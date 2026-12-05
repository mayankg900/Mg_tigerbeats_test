package com.mg.tigerbeats.studio;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;

/** Canonical public video ID only; discard tracking parameters before handing off. */
final class MediaLink {
    static String canonical(String input) {
        if (input == null || input.length() > 2048) return null;
        try {
            URI u = new URI(input.trim());
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getRawUserInfo()!=null || u.getPort()!=-1) return null;
            String host=u.getHost().toLowerCase(Locale.ROOT), path=u.getRawPath(), id=null;
            String query = u.getRawQuery();
            if (query != null) {
                for (String parameter : query.split("&", -1)) {
                    String key = parameter.split("=", 2)[0];
                    if ("list".equalsIgnoreCase(URLDecoder.decode(key, "UTF-8"))) return null;
                }
            }
            if (host.equals("youtu.be")) id=path.substring(1);
            else if (host.matches("(www\\.|m\\.|music\\.)?youtube\\.com")) {
                if ("/watch".equals(path) && u.getRawQuery()!=null) {
                    for (String pair:u.getRawQuery().split("&")) if(pair.startsWith("v=")) id=pair.substring(2);
                } else if (path.matches("/(shorts|embed|live)/[A-Za-z0-9_-]{11}")) id=path.substring(path.lastIndexOf('/')+1);
            }
            return id!=null && id.matches("[A-Za-z0-9_-]{11}") ? "https://www.youtube.com/watch?v="+id : null;
        } catch (Exception ignored) { return null; }
    }
}
