package com.mg.tigerbeats.studio;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SuperX-inspired Ad-Free YouTube & Multi-Site Video Extraction Browser (ARMaco Liquid 3D themed).
 * - Pill address bar with inline clear (X), Home, Back, Reload, and Ad-Blocker toggle.
 * - Dual-layer stream detection: WebViewClient.shouldInterceptRequest + injected JS fetch/XHR hooks.
 * - Floating Action Button (FAB) with live detected-stream badge.
 * - Clean dark Found Media sheet with Rename field, Quality Cards (MP3 320K/192K, MP4 1080P/720P/480P),
 *   1-tap direct ConversionService download, or handoff to TigerBeats Studio.
 * - Strictly isolated read-only JS hook (zero access to Studio AndroidBridge or filesystem).
 */
public class YouTubeActivity extends AppCompatActivity {

    private WebView webView;
    private EditText addressBar;
    private Button btnAdBlock;
    private Button fabDownload;
    private volatile boolean adBlockEnabled = true;
    private final Map<String, String> detected = new LinkedHashMap<>();

    private static final String AD_CLEAN_AND_SNIFF_JS =
            "(function(){try{" +
            "if(window.__tbSnifferInstalled)return;window.__tbSnifferInstalled=true;" +
            "var s=document.createElement('style');" +
            "s.innerHTML='ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,.ad-showing .video-ads,.ytp-ad-overlay-container{display:none!important;}';" +
            "document.head&&document.head.appendChild(s);" +
            "setInterval(function(){" +
            "var skip=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button');" +
            "if(skip)skip.click();" +
            "var ad=document.querySelector('.ad-showing video');" +
            "if(ad&&isFinite(ad.duration)&&ad.duration>0){ad.currentTime=ad.duration;}" +
            "},600);" +
            "var notify=function(u){try{if(typeof u==='string'&&window.TbStreamSniffer){window.TbStreamSniffer.onMediaUrl(u);}}catch(e){}};" +
            "var origFetch=window.fetch;" +
            "if(origFetch){window.fetch=function(input){try{notify(typeof input==='string'?input:(input&&input.url));}catch(e){}return origFetch.apply(this,arguments);};}" +
            "var origOpen=XMLHttpRequest.prototype.open;" +
            "if(origOpen){XMLHttpRequest.prototype.open=function(m,u){try{notify(u);}catch(e){}return origOpen.apply(this,arguments);};}" +
            "}catch(e){}})();";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#07090E"));

        // Top ARMaco Liquid Bar with Pill Address Bar + Clear X + AdBlock toggle
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(12, 12, 12, 12);
        top.setBackgroundColor(Color.parseColor("#101622"));

        Button btnBack = makePillBtn("←", "#EFFCF5", "#142438");
        btnBack.setOnClickListener(v -> { if (webView.canGoBack()) webView.goBack(); else finish(); });

        Button btnHome = makePillBtn("YT", "#66E5DF", "#142438");
        btnHome.setOnClickListener(v -> loadInput("https://m.youtube.com/"));

        LinearLayout addrPill = new LinearLayout(this);
        addrPill.setOrientation(LinearLayout.HORIZONTAL);
        addrPill.setGravity(Gravity.CENTER_VERTICAL);
        addrPill.setBackground(makeRoundedBg("#0B0F17", "#4A66E5DF", 28));
        addrPill.setPadding(16, 4, 8, 4);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pillLp.setMargins(8, 0, 8, 0);
        addrPill.setLayoutParams(pillLp);

        addressBar = new EditText(this);
        addressBar.setSingleLine(true);
        addressBar.setBackgroundColor(Color.TRANSPARENT);
        addressBar.setTextColor(Color.parseColor("#EFFCF5"));
        addressBar.setHintTextColor(Color.parseColor("#8DA4A7"));
        addressBar.setHint("Search YouTube or site URL...");
        addressBar.setTextSize(13f);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        addressBar.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO) { loadInput(addressBar.getText().toString().trim()); return true; }
            return false;
        });

        Button btnClear = makePillBtn("✕", "#8DA4A7", "#00000000");
        btnClear.setPadding(12, 4, 12, 4);
        btnClear.setOnClickListener(v -> { addressBar.setText(""); addressBar.requestFocus(); });

        addrPill.addView(addressBar);
        addrPill.addView(btnClear);

        btnAdBlock = makePillBtn("AdBlk", "#66E5DF", "#142438");
        btnAdBlock.setOnClickListener(v -> {
            adBlockEnabled = !adBlockEnabled;
            btnAdBlock.setTextColor(Color.parseColor(adBlockEnabled ? "#66E5DF" : "#8DA4A7"));
            Toast.makeText(this, adBlockEnabled ? "Ad Blocker ON" : "Ad Blocker OFF", Toast.LENGTH_SHORT).show();
            webView.reload();
        });

        top.addView(btnBack);
        top.addView(btnHome);
        top.addView(addrPill);
        top.addView(btnAdBlock);

        // Content Frame: WebView + Floating Action Button (FAB)
        FrameLayout contentFrame = new FrameLayout(this);
        contentFrame.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        webView.addJavascriptInterface(new ReadOnlySnifferBridge(), "TbStreamSniffer");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Nullable
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (adBlockEnabled && CorsRangeWebViewInterceptor.isBlockedAdUrl(url)) {
                    return CorsRangeWebViewInterceptor.emptyBlockedResponse();
                }
                registerIfMedia(url);
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                addressBar.setText(url);
                if (adBlockEnabled) view.evaluateJavascript(AD_CLEAN_AND_SNIFF_JS, null);
                refreshFab();
            }
        });

        // Floating Action Button (SuperX-style bottom-right rounded FAB in ARMaco Cyan)
        fabDownload = new Button(this);
        fabDownload.setText("⬇");
        fabDownload.setTextSize(15f);
        fabDownload.setAllCaps(false);
        fabDownload.setTextColor(Color.parseColor("#07090E"));
        fabDownload.setBackground(makeRoundedBg("#66E5DF", "#D4FFFA", 42));
        fabDownload.setPadding(28, 16, 28, 16);
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        fabLp.setMargins(0, 0, 28, 36);
        fabDownload.setLayoutParams(fabLp);
        fabDownload.setElevation(14f);
        fabDownload.setOnClickListener(v -> showFoundMediaSheet());

        contentFrame.addView(webView);
        contentFrame.addView(fabDownload);

        root.addView(top);
        root.addView(contentFrame);
        setContentView(root);

        loadInput("https://m.youtube.com/");
    }

    private final class ReadOnlySnifferBridge {
        @JavascriptInterface
        public void onMediaUrl(String url) {
            registerIfMedia(url);
        }
    }

    private void registerIfMedia(String url) {
        String type = CorsRangeWebViewInterceptor.detectStreamType(url);
        if (type == null) return;
        synchronized (detected) {
            if (!detected.containsKey(url) && detected.size() < 25) {
                detected.put(url, type);
                runOnUiThread(this::refreshFab);
            }
        }
    }

    private GradientDrawable makeRoundedBg(String fillHex, String strokeHex, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(fillHex));
        d.setStroke(2, Color.parseColor(strokeHex));
        d.setCornerRadius(radiusPx);
        return d;
    }

    private Button makePillBtn(String label, String textHex, String bgHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextColor(Color.parseColor(textHex));
        b.setBackground(makeRoundedBg(bgHex, "#3366E5DF", 22));
        b.setPadding(18, 8, 18, 8);
        return b;
    }

    private void loadInput(String raw) {
        if (raw.isEmpty()) return;
        String url = raw;
        if (!url.startsWith("https://")) {
            if (url.startsWith("http://")) url = "https://" + url.substring(7);
            else if (url.contains(".") && !url.contains(" ")) url = "https://" + url;
            else url = "https://m.youtube.com/results?search_query=" + Uri.encode(url);
        }
        synchronized (detected) { detected.clear(); }
        refreshFab();
        webView.loadUrl(url);
    }

    private void refreshFab() {
        int count;
        synchronized (detected) { count = detected.size(); }
        fabDownload.setText(count > 0 ? "⬇ " + count : "⬇");
    }

    private void showFoundMediaSheet() {
        final List<String> labels = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        String current = MediaLink.canonicalOrDirectMedia(webView.getUrl());
        if (current != null) {
            labels.add("Current Page · " + (webView.getTitle() != null ? webView.getTitle() : current));
            urls.add(current);
        }
        synchronized (detected) {
            for (Map.Entry<String, String> e : detected.entrySet()) {
                String shortUrl = e.getKey().length() > 48 ? e.getKey().substring(0, 48) + "..." : e.getKey();
                labels.add("[" + e.getValue() + "] " + shortUrl);
                urls.add(e.getKey());
            }
        }
        if (urls.isEmpty()) {
            Toast.makeText(this, "Open a video page first.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (urls.size() == 1) {
            showQualityCardsDialog(urls.get(0), webView.getTitle());
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Found Media (" + urls.size() + ")")
                .setItems(labels.toArray(new String[0]), (d, which) -> showQualityCardsDialog(urls.get(which), webView.getTitle()))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showQualityCardsDialog(String targetUrl, @Nullable String pageTitle) {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(36, 28, 36, 20);
        sheet.setBackgroundColor(Color.parseColor("#0B0F17"));

        TextView heading = new TextView(this);
        heading.setText("Found Video · Choose Format");
        heading.setTextColor(Color.parseColor("#D4FFFA"));
        heading.setTextSize(16f);
        sheet.addView(heading);

        EditText renameInput = new EditText(this);
        renameInput.setText(pageTitle != null ? pageTitle.replace(" - YouTube", "").trim() : "");
        renameInput.setHint("Output filename (optional)");
        renameInput.setTextColor(Color.parseColor("#EFFCF5"));
        renameInput.setHintTextColor(Color.parseColor("#8DA4A7"));
        renameInput.setBackground(makeRoundedBg("#101622", "#4466E5DF", 18));
        renameInput.setPadding(20, 14, 20, 14);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 16, 0, 18);
        renameInput.setLayoutParams(rlp);
        sheet.addView(renameInput);

        final String[] modeNames = {"MP3 320K", "MP3 192K", "MP4 1080P", "MP4 720P", "MP4 480P"};
        final String[] modes = {"yt-mp3", "yt-mp3", "yt-mp4", "yt-mp4", "yt-mp4"};
        final int[] bitrates = {320, 192, 192, 192, 192};
        final int[] heights = {0, 0, 1080, 720, 480};
        final int[] selectedIdx = {0};

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        LinearLayout cardsRow = new LinearLayout(this);
        cardsRow.setOrientation(LinearLayout.HORIZONTAL);
        final Button[] cardBtns = new Button[modeNames.length];

        for (int i = 0; i < modeNames.length; i++) {
            final int idx = i;
            Button card = new Button(this);
            card.setText((idx == 0 ? "✓ " : "") + modeNames[idx]);
            card.setAllCaps(false);
            card.setTextColor(Color.parseColor(idx == 0 ? "#07090E" : "#EFFCF5"));
            card.setBackground(makeRoundedBg(idx == 0 ? "#66E5DF" : "#142438", "#66E5DF", 20));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, 14, 0);
            card.setLayoutParams(clp);
            card.setPadding(26, 20, 26, 20);
            card.setOnClickListener(v -> {
                selectedIdx[0] = idx;
                for (int j = 0; j < cardBtns.length; j++) {
                    boolean active = (j == idx);
                    cardBtns[j].setText((active ? "✓ " : "") + modeNames[j]);
                    cardBtns[j].setTextColor(Color.parseColor(active ? "#07090E" : "#EFFCF5"));
                    cardBtns[j].setBackground(makeRoundedBg(active ? "#66E5DF" : "#142438", "#66E5DF", 20));
                }
            });
            cardBtns[i] = card;
            cardsRow.addView(card);
        }
        scroll.addView(cardsRow);
        sheet.addView(scroll);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(sheet)
                .setPositiveButton("Download Now", (d, w) -> {
                    int idx = selectedIdx[0];
                    Intent svc = new Intent(this, ConversionService.class);
                    svc.setAction(ConversionService.ACTION_START);
                    svc.putExtra("input", targetUrl);
                    svc.putExtra("mode", modes[idx]);
                    svc.putExtra("bitrate", bitrates[idx]);
                    svc.putExtra("quality", heights[idx]);
                    svc.putExtra("outName", renameInput.getText().toString().trim());
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
                    else startService(svc);
                    Toast.makeText(this, "Downloading " + modeNames[idx] + " to Downloads/TigerBeatsStudio", Toast.LENGTH_LONG).show();
                })
                .setNeutralButton("Open in Studio", (d, w) -> {
                    Intent launch = new Intent(this, MainActivity.class);
                    launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    launch.putExtra("open_converter_tab", true);
                    launch.putExtra("shared_youtube_url", targetUrl);
                    startActivity(launch);
                })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.show();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
