package com.mg.tigerbeats.studio;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

/** A separate launcher task for the official mobile site. No Studio bridge or media interception. */
public final class YouTubeActivity extends Activity {
    private static final String HOME_URL = "https://m.youtube.com/";
    private WebView page;
    private LinearLayout root;

    static boolean allowed(String address) {
        try {
            java.net.URI uri = java.net.URI.create(address);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null
                && uri.getPort() == -1 && uri.getHost() != null
                && uri.getHost().matches("(?i)(www\\.|m\\.|consent\\.)?youtube\\.com");
        } catch (RuntimeException ignored) { return false; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Color.rgb(16, 25, 42));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.yt_browser_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        int pad = (int)(16 * getResources().getDisplayMetrics().density);
        title.setPadding(pad, 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button actions = new Button(this);
        actions.setText(R.string.yt_options);
        actions.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, actions);
            menu.getMenu().add(R.string.yt_home).setOnMenuItemClickListener(i -> { page.loadUrl(HOME_URL); return true; });
            menu.getMenu().add(R.string.yt_reload).setOnMenuItemClickListener(i -> { page.reload(); return true; });
            String video = MediaLink.canonical(page.getUrl());
            menu.getMenu().add(R.string.yt_send_video).setEnabled(video != null)
                .setOnMenuItemClickListener(i -> {
                    startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("open_converter_tab", true).putExtra("shared_youtube_url", video));
                    return true;
                });
            menu.getMenu().add(R.string.yt_yandex).setOnMenuItemClickListener(i -> {
                String url = page.getUrl();
                openInYandex(allowed(url) ? url : HOME_URL);
                return true;
            });
            menu.getMenu().add(R.string.yt_ubol_listing).setOnMenuItemClickListener(i -> {
                openInYandex("https://chromewebstore.google.com/detail/ublock-origin-lite/ddkjiahejlhfcafbddmgiahcphecmpfh");
                return true;
            });
            menu.show();
        });
        bar.addView(actions);
        root.addView(bar);
        page = new WebView(this);
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        page.getSettings().setJavaScriptEnabled(true);
        page.getSettings().setDomStorageEnabled(true);
        page.getSettings().setAllowFileAccess(false);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                if (allowed(request.getUrl().toString())) return false;
                message(R.string.yt_external);
                return true;
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) message(R.string.yt_load_error);
            }
        });
        if (state == null || page.restoreState(state) == null) page.loadUrl(HOME_URL);
    }

    private void openInYandex(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.yandex.browser"));
        } catch (ActivityNotFoundException e) {
            message(R.string.yt_yandex_unavailable);
        }
    }

    private void message(int text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
    @Override public void onBackPressed() { if (page.canGoBack()) page.goBack(); else super.onBackPressed(); }
    @Override protected void onSaveInstanceState(Bundle state) { super.onSaveInstanceState(state); page.saveState(state); }
    @Override protected void onPause() { page.onPause(); super.onPause(); }
    @Override protected void onResume() { super.onResume(); page.onResume(); }
    @Override protected void onDestroy() { page.stopLoading(); root.removeView(page); page.destroy(); super.onDestroy(); }
}
