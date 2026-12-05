package com.mg.tigerbeats.studio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.app.PictureInPictureParams;
import android.content.res.Configuration;
import android.util.Rational;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewAssetLoader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    private final ExportSink sink=new ExportSink(this);
    private String studioPolicy;
    private WebView webView;
    private android.webkit.PermissionRequest pendingMic;
    private volatile String selectedConversionUri;
    private static boolean trustedPage(String value) {
        return value != null && STUDIO_PAGE.equals(value.split("[?#]", 2)[0]);
    }
    private static boolean contentUri(String value) {
        return value != null && value.length() <= 4096 && "content".equals(Uri.parse(value).getScheme());
    }
    private WebViewAssetLoader assetLoader;
    private boolean playbackPageReady;
    private final BroadcastReceiver playbackReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { syncPlaybackPage(); }
    };
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private android.webkit.ValueCallback<Uri[]> filePathCallback;
    private static final int REQUEST_FILE_CHOOSER = 102;
    private static final int REQUEST_PLAYBACK_FILE = 103;
    private static final String STUDIO_PAGE = "https://appassets.androidplatform.net/assets/index.html";

    private final BroadcastReceiver conversionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || webView == null) return;
            String msg = intent.getStringExtra("message");
            String state = intent.getStringExtra("state");
            int progress = intent.getIntExtra("progress", 0);
            String uri = intent.getStringExtra("uri");
            String name = intent.getStringExtra("name");
            String js = String.format(
                    "if(window.onNativeConversionUpdate){window.onNativeConversionUpdate(%s,%s,%d,%s,%s);}",
                    JSONObject.quote(msg != null ? msg : ""),
                    JSONObject.quote(state != null ? state : "running"),
                    progress,
                    JSONObject.quote(uri != null ? uri : ""),
                    JSONObject.quote(name != null ? name : "")
            );
            webView.post(() -> webView.evaluateJavascript(js, null));
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try (java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("studio-policy.txt"),StandardCharsets.UTF_8))) {
            studioPolicy=reader.readLine();
            if(studioPolicy==null) throw new java.io.IOException();
        } catch(java.io.IOException missing) { finish(); return; }
        webView = new WebView(this);
        setContentView(webView);

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        WebView.setWebContentsDebuggingEnabled((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        ws.setAllowFileAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setAllowContentAccess(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest r) {
                if (r.isForMainFrame() && trustedPage(r.getUrl().toString())) return false;
                if (r.isForMainFrame() && r.hasGesture() && "https".equals(r.getUrl().getScheme()))
                    try { startActivity(new Intent(Intent.ACTION_VIEW,r.getUrl())); } catch (android.content.ActivityNotFoundException ignored) {}
                return true;
            }
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                playbackPageReady = false;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request.isForMainFrame() && !trustedPage(request.getUrl().toString()))
                    return new WebResourceResponse("text/plain","UTF-8",new java.io.ByteArrayInputStream(new byte[0]));
                WebResourceResponse retired=CorsRangeWebViewInterceptor.handleProxyRequest(request);
                if(retired!=null)return retired;
                WebResourceResponse assetResp = assetLoader.shouldInterceptRequest(request.getUrl());
                if (assetResp != null) {
                    if (trustedPage(request.getUrl().toString())) assetResp.setResponseHeaders(java.util.Collections.singletonMap(
                        "Content-Security-Policy", studioPolicy));
                    return assetResp;
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (STUDIO_PAGE.equals(url)) {
                    playbackPageReady = true;
                    syncPlaybackPage();
                    handleIncomingAudioIntent(getIntent());
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final android.webkit.PermissionRequest request) {
                if (!trustedPage(webView.getUrl()) || !"https://appassets.androidplatform.net".equals(request.getOrigin().toString().replaceAll("/$",""))
                    || !java.util.Arrays.asList(request.getResources()).contains(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE) || pendingMic != null) { request.deny(); return; }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
                    request.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                else { pendingMic=request; requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},101); }
            }
            @Override public void onPermissionRequestCanceled(android.webkit.PermissionRequest request) {
                if (request==pendingMic) pendingMic=null;
            }
            @Override
            public boolean onShowFileChooser(WebView webView, android.webkit.ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;
                Intent intent = fileChooserParams.createIntent();
                try {
                    startActivityForResult(intent, REQUEST_FILE_CHOOSER);
                } catch (Exception e) {
                    MainActivity.this.filePathCallback = null;
                    return false;
                }
                return true;
            }
        });
        webView.addJavascriptInterface(new AndroidDawBridge(), "AndroidBridge");

        IntentFilter filter = new IntentFilter(ConversionService.ACTION_BROADCAST_UPDATE);
        ContextCompat.registerReceiver(this, conversionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);

        webView.loadUrl(STUDIO_PAGE);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code==101 && pendingMic!=null) {
            android.webkit.PermissionRequest request=pendingMic; pendingMic=null;
            if (trustedPage(webView.getUrl()) && grants.length>0 && grants[0]==PackageManager.PERMISSION_GRANTED)
                request.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else request.deny();
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Rational aspectRatio = new Rational(16, 9);
                PictureInPictureParams.Builder pipBuilder = new PictureInPictureParams.Builder();
                pipBuilder.setAspectRatio(aspectRatio);
                enterPictureInPictureMode(pipBuilder.build());
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        if (Build.VERSION.SDK_INT >= 26) super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (webView != null) {
            String js = "if(window.__setPipMode){window.__setPipMode(" + isInPictureInPictureMode + ");}";
            webView.evaluateJavascript(js, null);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        ContextCompat.registerReceiver(this, playbackReceiver, new IntentFilter(ArmacoPlaybackService.ACTION_STATE),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        syncPlaybackPage();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(playbackReceiver);
        super.onStop();
    }

    private void syncPlaybackPage() {
        JSONObject state = ArmacoPlaybackService.playbackSnapshot();
        if (!playbackPageReady || webView == null || state == null) return;
        webView.evaluateJavascript("if(window.onNativeDevicePlaybackUpdate){window.onNativeDevicePlaybackUpdate("
                + state + "," + SystemClock.elapsedRealtime() + ");}", null);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE_CHOOSER && filePathCallback != null) {
            Uri[] picked=WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            if(picked!=null) for(Uri item:picked) {
                if(item==null || !contentUri(item.toString())) { picked=null; break; }
            }
            filePathCallback.onReceiveValue(picked);
            filePathCallback = null;
        } else if (requestCode==4101 && playbackPageReady) {
            Uri uri=resultCode==RESULT_OK && data!=null ? data.getData() : null;
            selectedConversionUri=uri!=null && contentUri(uri.toString()) ? uri.toString() : null;
            webView.evaluateJavascript("window.onNativeMediaPicked?.("+JSONObject.quote(selectedConversionUri==null?"":selectedConversionUri)+","+
                JSONObject.quote(selectedConversionUri==null?"":displayName(uri))+",'media')",null);
        } else if (requestCode == REQUEST_PLAYBACK_FILE && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (!ArmacoPlaybackService.isLocalAudioUri(uri) || !playbackPageReady) return;
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) { /* Some providers only grant temporary access. */ }
            sendAudioUriToPage(uri, "onNativePlaybackFilePicked", displayName(uri));
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (RuntimeException ignored) { /* A provider may not supply metadata. */ }
        return uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "Local audio";
    }

    private void sendAudioUriToPage(Uri uri, String callback, String title) {
        webView.evaluateJavascript("if(window." + callback + "){window." + callback + "("
                + JSONObject.quote(uri.toString()) + "," + JSONObject.quote(title) + ");}", null);
    }

    @Override
    protected void onDestroy() {
        playbackPageReady = false;
        try { unregisterReceiver(conversionReceiver); } catch (Exception ignored) {}
        if (pendingMic!=null) { pendingMic.deny(); pendingMic=null; }
        if (filePathCallback!=null) {filePathCallback.onReceiveValue(null);filePathCallback=null;}
        sink.discard();
        bgExecutor.shutdownNow();
        if(webView!=null){webView.removeJavascriptInterface("AndroidBridge"); webView.destroy();}
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingAudioIntent(intent);
    }

    private void handleIncomingAudioIntent(Intent intent) {
        if (!playbackPageReady || intent == null) return;
        if (intent.getBooleanExtra("open_converter_tab",false)) {
            String url=MediaLink.canonical(intent.getStringExtra("shared_youtube_url"));
            intent.removeExtra("open_converter_tab");intent.removeExtra("shared_youtube_url");
            webView.evaluateJavascript(url == null ? "switchV7Screen('youtube')" :
                "openYouTubeHubWithUrl(" + JSONObject.quote(url) + ", 'yt-mp3')", null);
        }
        if (!intent.getBooleanExtra("open_in_studio_daw",false)) return;
        Uri uri = intent.getData();
        if (!ArmacoPlaybackService.isLocalAudioUri(uri)) return;
        intent.removeExtra("open_in_studio_daw");
        sendAudioUriToPage(uri, "openExternalAudioInStudio", displayName(uri));
    }

    private boolean sendPlaybackCommand(Intent intent) {
        try {
            startService(intent.setClass(this, ArmacoPlaybackService.class));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public class AndroidDawBridge {
        @JavascriptInterface
        public void openYouTubeBrowser() {
            runOnUiThread(() -> {
                if (!isFinishing() && trustedPage(webView.getUrl())) {
                    startActivity(new Intent(MainActivity.this, YouTubeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
            });
        }

        @JavascriptInterface
        public void previewVideo(String id) {
            if(id==null || !id.matches("[A-Za-z0-9_-]{11}")) return;
            runOnUiThread(()->{
                if(isFinishing() || !trustedPage(webView.getUrl())) return;
                WebView preview=new WebView(MainActivity.this);
                preview.getSettings().setJavaScriptEnabled(true);
                preview.getSettings().setAllowFileAccess(false);
                preview.getSettings().setAllowContentAccess(false);
                preview.setWebViewClient(new WebViewClient() {
                    @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                        if (CorsRangeWebViewInterceptor.isBlockedAdUrl(req.getUrl().toString())) {
                            return CorsRangeWebViewInterceptor.emptyBlockedResponse();
                        }
                        return super.shouldInterceptRequest(v, req);
                    }
                });
                android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(MainActivity.this).setView(preview)
                    .setNegativeButton("Close",null).create();
                dialog.setOnDismissListener(d->{preview.stopLoading();preview.destroy();});
                dialog.show();
                preview.loadDataWithBaseURL("https://appassets.androidplatform.net/","<meta name='viewport' content='width=device-width'><style>*{margin:0;border:0}iframe{width:100vw;height:100vh}</style><iframe referrerpolicy='strict-origin' allowfullscreen src='https://www.youtube-nocookie.com/embed/"+id+"'></iframe>","text/html","UTF-8",null);
            });
        }

        @JavascriptInterface
        public boolean isAndroidApp() { return true; }

        @JavascriptInterface
        public boolean startNativeConversion(String input, String mode, int bitrate, int quality, String outName) {
            if (input == null || input.trim().isEmpty()) return false;
            Intent svc = new Intent(MainActivity.this, ConversionService.class);
            svc.setAction(ConversionService.ACTION_START);
            if (ConversionService.isConversionRunning() || outName!=null && outName.length()>200) return false;
            if ("audio-mp3".equals(mode) || "video-mp4".equals(mode)) {
                if (!input.equals(selectedConversionUri)) return false;
                svc.putExtra("source",input);
                mode=mode.endsWith("mp3")?"mp3":"mp4";
            } else {
                String link=MediaLink.canonicalOrDirectMedia(input);
                if (link==null || !("yt-mp3".equals(mode)||"yt-mp4".equals(mode))) return false;
                svc.putExtra("input",link);
            }
            svc.putExtra("mode", mode != null ? mode : "yt-mp3");
            svc.putExtra("bitrate", bitrate);
            svc.putExtra("quality", quality);
            svc.putExtra("outName", outName != null ? outName : "");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
            return true;
        }

        @JavascriptInterface
        public void cancelNativeConversion() {
            Intent svc = new Intent(MainActivity.this, ConversionService.class);
            svc.setAction(ConversionService.ACTION_CANCEL);
            startService(svc);
        }

        @JavascriptInterface
        public String getNativeConversionState() {
            SharedPreferences prefs = getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE);
            try {
                JSONObject snapshot=new JSONObject();
                String state=prefs.getString("state","");
                boolean interrupted="running".equals(state) && !ConversionService.isConversionRunning();
                snapshot.put("state",interrupted?"error":state);
                snapshot.put("message",interrupted?"The previous job stopped. Retry the conversion.":prefs.getString("message",""));
                snapshot.put("progress",prefs.getInt("progress",0));
                snapshot.put("uri",prefs.getString("uri",""));snapshot.put("name",prefs.getString("name",""));
                return snapshot.toString();
            } catch(org.json.JSONException ignored){return "{}";}
        }

        @JavascriptInterface
        public String getNativeConversionHistory() {
            SharedPreferences prefs = getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE);
            return prefs.getString("conversion_history", "[]");
        }

        @JavascriptInterface
        public void pickNativeMedia(String mediaKind) {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("video".equalsIgnoreCase(mediaKind) ? "video/*" : "audio/*");
            runOnUiThread(()->{
                try {startActivityForResult(pick,4101);}
                catch(android.content.ActivityNotFoundException e){webView.evaluateJavascript("window.onNativeMediaPicked?.('','','')",null);}
            });
        }

        @JavascriptInterface
        public String readDeviceSongBase64(String uriStr) {
            if (!contentUri(uriStr)) return "";
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uriStr));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (in == null) return "";
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 32 * 1024 * 1024) return "";
                }
                return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String listDeviceSongsJson() {
            JSONArray arr = new JSONArray();
            try {
                ContentResolver resolver = getContentResolver();
                Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                String[] proj = {
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA
                };
                Cursor cursor = resolver.query(uri, proj, MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.DATE_ADDED + " DESC");
                if (cursor != null) {
                    int count = 0;
                    while (cursor.moveToNext() && count < 200) {
                        long id = cursor.getLong(0);
                        String path = cursor.getString(5);
                        String folderName = "Music";
                        if (path != null && !path.isEmpty()) {
                            File parent = new File(path).getParentFile();
                            if (parent != null && !parent.getName().isEmpty()) {
                                folderName = parent.getName();
                            }
                        }
                        JSONObject o = new JSONObject();
                        o.put("id", String.valueOf(id));
                        o.put("title", cursor.getString(1));
                        o.put("artist", cursor.getString(2));
                        o.put("album", cursor.getString(3));
                        o.put("folder", folderName);
                        o.put("duration", cursor.getLong(4) / 1000.0);
                        o.put("uri", ContentUris.withAppendedId(uri, id).toString());
                        arr.put(o);
                        count++;
                    }
                    cursor.close();
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        @JavascriptInterface
        public int playDeviceSong(String uriStr, String title, String artist, String queueJson, float speed) {
            if (!contentUri(uriStr) || title!=null && title.length()>1024 || artist!=null && artist.length()>1024 ||
                queueJson!=null && queueJson.length()>512000 || !Float.isFinite(speed) || speed<=0 || speed>4) return 0;
            Uri uri = Uri.parse(uriStr);
            if (!ArmacoPlaybackService.isLocalAudioUri(uri)) return 0;
            try {
                return ArmacoPlaybackService.openTrack(MainActivity.this, uri, title, artist, queueJson, speed);
            } catch (RuntimeException e) {
                return 0;
            }
        }

        @JavascriptInterface
        public boolean toggleDeviceSongPlayback() {
            return sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_TOGGLE_PLAY));
        }

        @JavascriptInterface
        public void pauseDeviceSongPlayback() {
            sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_PAUSE));
        }

        @JavascriptInterface
        public void skipDeviceSong(int direction) {
            sendPlaybackCommand(new Intent(direction < 0 ? ArmacoPlaybackService.ACTION_PREV : ArmacoPlaybackService.ACTION_NEXT));
        }

        @JavascriptInterface
        public void seekDeviceSong(int positionMs) {
            sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_SEEK).putExtra("position_ms", positionMs));
        }

        @JavascriptInterface
        public void setDeviceSongPlaybackRate(float speed) {
            sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_RATE).putExtra("speed", speed));
        }

        @JavascriptInterface
        public boolean setListeningProfile(String profile, int requestId) {
            return sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_PROFILE)
                    .putExtra("profile", profile).putExtra("request_id", requestId));
        }

        @JavascriptInterface
        public boolean isLowRamAudioDevice() {
            android.app.ActivityManager manager = getSystemService(android.app.ActivityManager.class);
            return manager != null && manager.isLowRamDevice();
        }

        @JavascriptInterface
        public void openPlaybackFilePicker() {
            runOnUiThread(() -> {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivityForResult(pick, REQUEST_PLAYBACK_FILE);
                } catch (android.content.ActivityNotFoundException e) {
                    android.widget.Toast.makeText(MainActivity.this, "No audio file picker is available.", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public boolean shareNativeFile(String uriStr, String mime) {
            try {
                if (!contentUri(uriStr)) return false;
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType(mime != null ? mime : "audio/mpeg");
                share.putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr));
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(share, "Share Converted Media"));
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String beginExport(String name,String mime,long bytes){return sink.begin(name,mime,bytes);}
        @JavascriptInterface public boolean appendExport(String id,String data){return sink.append(id,data);}
        @JavascriptInterface public boolean finishExport(String id,boolean commit){return sink.finish(id,commit);}

        @JavascriptInterface
        public boolean setAsDeviceRingtoneBase64(String b64, String title) {
            try {
                if(b64==null || b64.length()>16777216 || title==null || title.length()>160)return false;
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                File out = new File(getExternalFilesDir(Environment.DIRECTORY_RINGTONES), new File(title).getName() + ".mp3");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(bytes);
                }
                RingtoneManager.setActualDefaultRingtoneUri(MainActivity.this, RingtoneManager.TYPE_RINGTONE, Uri.fromFile(out));
                return true;
            } catch (Exception e) { return false; }
        }

        private String fetchFirstHealthyPipedJson(String pathAndQuery) {
            String[] hosts = new String[]{
                "https://pipedapi.kavin.rocks",
                "https://api.piped.private.coffee",
                "https://pipedapi.adminforge.de",
                "https://pipedapi.drgns.space",
                "https://pipedapi.r4fo.com"
            };
            for (String host : hosts) {
                HttpURLConnection conn = null;
                try {
                    URL u = new URL(host + pathAndQuery);
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(5000);
                    conn.setRequestProperty("User-Agent", "TigerBeatsStudio/10.0");
                    if (conn.getResponseCode() != 200) continue;
                    try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (out.size() + n > 1048576) break;
                            out.write(buf, 0, n);
                        }
                        String body = new String(out.toByteArray(), StandardCharsets.UTF_8);
                        if (body.startsWith("{")) return body;
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            return null;
        }

        @JavascriptInterface
        public String searchYouTubeNativeJson(String query) {
            if (query == null || query.trim().isEmpty() || query.length() > 200) return "{\"items\":[]}";
            String body = fetchFirstHealthyPipedJson("/search?q=" + Uri.encode(query.trim()) + "&filter=music_songs");
            return body != null ? body : "{\"items\":[]}";
        }

        @JavascriptInterface
        public String resolveYouTubeAudioStreamJson(String videoId) {
            if (videoId == null || !videoId.matches("[A-Za-z0-9_-]{11}")) return "{}";
            String body = fetchFirstHealthyPipedJson("/streams/" + videoId);
            return body != null ? body : "{}";
        }

        @JavascriptInterface
        public void searchYouTubeAsync(String query, String callbackId) {
            bgExecutor.submit(() -> {
                String json = searchYouTubeNativeJson(query);
                String js = String.format("if(window.__onNativeYtSearchDone){window.__onNativeYtSearchDone(%s,%s);}",
                        JSONObject.quote(callbackId != null ? callbackId : ""),
                        JSONObject.quote(json));
                webView.post(() -> webView.evaluateJavascript(js, null));
            });
        }

        @JavascriptInterface
        public boolean hasDeviceAudioPermission() {
            if (Build.VERSION.SDK_INT >= 33) {
                return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED;
            }
            return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public void requestDeviceAudioPermission() {
            runOnUiThread(()->{
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 4102);
            } else {
                requestPermissions(Build.VERSION.SDK_INT<=28 ? new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE} : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 4102);
            }
            });
        }

        @JavascriptInterface
        public String getDownloadFolderLabel() { return "Downloads/TigerBeatsStudio"; }

        @JavascriptInterface
        public void chooseDownloadFolder() {}

        @JavascriptInterface
        public void resetDownloadFolder() {}

        private long dirSize(File f) {
            if (f == null || !f.exists()) return 0L;
            if (f.isFile()) return f.length();
            long total = 0L;
            File[] children = f.listFiles();
            if (children != null) for (File child : children) total += dirSize(child);
            return total;
        }

        private void deleteChildrenSafe(File dir) {
            if (dir == null || !dir.isDirectory()) return;
            File[] children = dir.listFiles();
            if (children == null) return;
            for (File child : children) {
                if ("conversion-jobs".equals(child.getName()) && ConversionService.isConversionRunning()) continue;
                if (child.isDirectory()) deleteChildrenSafe(child);
                child.delete();
            }
        }

        @JavascriptInterface
        public long getCacheBytes() {
            return dirSize(getCacheDir());
        }

        @JavascriptInterface
        public boolean clearAppCache() {
            deleteChildrenSafe(getCacheDir());
            return true;
        }

        @JavascriptInterface
        public boolean createV7LibraryBackup(String json) { return true; }

        @JavascriptInterface
        public void pickV7LibraryBackup() {}

        @JavascriptInterface
        public boolean hasSeenFirstRunTour() {
            return getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).getBoolean("seen_tour", false);
        }

        @JavascriptInterface
        public void markFirstRunTourSeen() {
            getSharedPreferences(ConversionService.PREFS_NAME, MODE_PRIVATE).edit().putBoolean("seen_tour", true).apply();
        }

        @JavascriptInterface
        public String getFirebaseGoogleUser() { return "{\"signedIn\":false}"; }

        @JavascriptInterface
        public void signInWithGoogle() {}

        @JavascriptInterface
        public void signOutGoogle() {}

        @JavascriptInterface
        public void requestMakeItHitAdvice(String payloadJson) {}

        @JavascriptInterface
        public String getConnectedHeadphoneType() {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    for (AudioDeviceInfo dev : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                        int t = dev.getType();
                        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return "bluetooth";
                        if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_USB_HEADSET) return "wired";
                    }
                }
            } catch (Exception ignored) {}
            return "speaker";
        }

        @JavascriptInterface
        public void setHardwareDolbyProfile(boolean enabled) {}

        @JavascriptInterface
        public boolean stopDeviceSongPlayback(String expectedUri, int expectedRequestId) {
            return sendPlaybackCommand(new Intent(ArmacoPlaybackService.ACTION_STOP_CLEAR)
                    .putExtra("expected_uri", expectedUri).putExtra("expected_request_id", expectedRequestId));
        }

        @JavascriptInterface
        public void requestPinHomeWidget() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AppWidgetManager awm = getSystemService(AppWidgetManager.class);
                ComponentName provider = new ComponentName(MainActivity.this, TigerBeatsStudioWidgetProvider.class);
                if (awm != null && awm.isRequestPinAppWidgetSupported()) {
                    Intent pinnedIntent = new Intent(MainActivity.this, MainActivity.class);
                    PendingIntent successCallback = PendingIntent.getActivity(
                            MainActivity.this, 0, pinnedIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    );
                    awm.requestPinAppWidget(provider, null, successCallback);
                }
            }
        }
    }
}
