package com.mg.tigerbeats.studio;

import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.util.Collections;

/** The retired proxy route never forwards requests or caller headers. */
final class CorsRangeWebViewInterceptor {
    static WebResourceResponse handleProxyRequest(WebResourceRequest r) {
        if (!"appassets.androidplatform.net".equals(r.getUrl().getHost())
                || !r.getUrl().getPath().startsWith("/proxy/")) return null;
        return new WebResourceResponse("text/plain","UTF-8",410,"Gone",
                Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
    }
}
