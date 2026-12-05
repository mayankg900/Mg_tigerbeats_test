package com.mg.tigerbeats.studio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Owns audio playback independently of the WebView/Activity lifecycle. */
public class ArmacoPlaybackService extends Service implements AudioManager.OnAudioFocusChangeListener {
    public static final String CHANNEL_ID = "armaco_mg_playback_channel";
    public static final int NOTIF_ID = 9401;
    public static final String ACTION_PLAY_URI = "com.mg.tigerbeats.studio.ACTION_PLAY_URI";
    public static final String ACTION_TOGGLE_PLAY = "com.mg.tigerbeats.studio.ACTION_TOGGLE_PLAY";
    public static final String ACTION_PREV = "com.mg.tigerbeats.studio.ACTION_PREV";
    public static final String ACTION_NEXT = "com.mg.tigerbeats.studio.ACTION_NEXT";
    public static final String ACTION_SEEK = "com.mg.tigerbeats.studio.ACTION_SEEK";
    public static final String ACTION_STOP_CLEAR = "com.mg.tigerbeats.studio.ACTION_STOP_CLEAR";
    static final String ACTION_PAUSE = "com.mg.tigerbeats.studio.ACTION_PAUSE";
    static final String ACTION_PROFILE = "com.mg.tigerbeats.studio.ACTION_PROFILE";
    private static final String LISTENING_PREFS = "armaco_listening";
    static final String ACTION_RATE = "com.mg.tigerbeats.studio.ACTION_RATE";
    static final String ACTION_STATE = "com.mg.tigerbeats.studio.PLAYBACK_STATE";
    private static final AtomicInteger nextRequestId = new AtomicInteger();
    private static volatile JSONObject snapshot;

    static JSONObject playbackSnapshot() { return snapshot; }

    static boolean isLocalAudioUri(Uri uri) {
        return uri != null && ("content".equals(uri.getScheme()) || "file".equals(uri.getScheme()));
    }

    static int openTrack(Context context, Uri uri, String title, String artist, String queue, float speed) {
        int requestId = nextRequestId.incrementAndGet();
        Intent intent = new Intent(context, ArmacoPlaybackService.class).setAction(ACTION_PLAY_URI).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("title", title).putExtra("artist", artist)
                .putExtra("queue", queue).putExtra("speed", speed).putExtra("request_id", requestId);
        androidx.core.content.ContextCompat.startForegroundService(context, intent);
        return requestId;
    }

    private final List<Uri> queueUris = new ArrayList<>();
    private final List<String> queueTitles = new ArrayList<>();
    private final List<String> queueArtists = new ArrayList<>();
    private MediaPlayer player;
    private MediaSessionCompat mediaSession;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private int currentIndex = -1;
    private int currentRequestId;
    private String currentTitle = "TigerBeats Studio";
    private String currentArtist = "Armaco MG Edition";
    private boolean playWhenReady;
    private boolean focusGranted;
    private boolean prepared;
    private boolean completed;
    private boolean foreground;
    private Integer pendingSeek;
    private float speed = 1f;
    private boolean ducked;
    private final ListeningEffects effects = new ListeningEffects();
    private ListeningEffects.Profile profile = ListeningEffects.Profile.ORIGINAL;

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) pausePlayback();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        ListeningEffects.Profile saved = ListeningEffects.Profile.fromId(
                getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE).getString("profile", null));
        if (saved != null) profile = saved;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "TigerBeats Playback", NotificationManager.IMPORTANCE_LOW));
        }
        initMediaSession();
        try { registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); } catch (Exception ignored) { }
    }

    private void initMediaSession() {
        mediaSession = new MediaSessionCompat(this, "TigerBeatsMediaSession");
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { resumePlayback(); }
            @Override public void onPause() { pausePlayback(); }
            @Override public void onSkipToNext() { skipToNextTrack(); }
            @Override public void onSkipToPrevious() { skipToPreviousTrack(); }
            @Override public void onSeekTo(long position) { seekPlaybackTo((int) position); }
            @Override public void onStop() { clearNotificationAndStop(); }
        });
        mediaSession.setActive(true);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PLAY_URI.equals(action)) {
            Uri uri = intent.getData();
            if (!isLocalAudioUri(uri)) { clearNotificationAndStop(); return START_NOT_STICKY; }
            currentRequestId = intent.getIntExtra("request_id", 0);
            loadQueue(intent.getStringExtra("queue"));
            float requestedSpeed = intent.getFloatExtra("speed", Float.NaN);
            speed = Float.isFinite(requestedSpeed) && requestedSpeed >= 0.5f && requestedSpeed <= 1.5f
                    ? requestedSpeed : profile.rate;
            playUri(uri, intent.getStringExtra("title"), intent.getStringExtra("artist"));
        } else if (ACTION_STOP_CLEAR.equals(action)) {
            String expectedUri = intent.getStringExtra("expected_uri");
            int expectedRequestId = intent.getIntExtra("expected_request_id", 0);
            if ((expectedUri == null || expectedUri.equals(currentUri()))
                    && (expectedRequestId == 0 || expectedRequestId == currentRequestId)) clearNotificationAndStop();
        } else if (player == null) {
            stopSelf();
        } else if (ACTION_TOGGLE_PLAY.equals(action)) {
            if (isPlaying() || (!prepared && playWhenReady)) pausePlayback(); else resumePlayback();
        } else if (ACTION_PAUSE.equals(action)) pausePlayback();
        else if (ACTION_PREV.equals(action)) skipToPreviousTrack();
        else if (ACTION_NEXT.equals(action)) skipToNextTrack();
        else if (ACTION_SEEK.equals(action)) seekPlaybackTo(intent.getIntExtra("position_ms", 0));
        else if (ACTION_RATE.equals(action)) setPlaybackRate(intent.getFloatExtra("speed", 1f));
        else if (ACTION_PROFILE.equals(action) && currentRequestId == intent.getIntExtra("request_id", 0)) {
            setProfile(intent.getStringExtra("profile"));
        }
        return START_NOT_STICKY;
    }

    private String currentUri() {
        return currentIndex >= 0 && currentIndex < queueUris.size() ? queueUris.get(currentIndex).toString() : "";
    }

    private void loadQueue(String json) {
        queueUris.clear(); queueTitles.clear(); queueArtists.clear();
        currentIndex = -1;
        if (json == null) return;
        try {
            JSONArray items = new JSONArray(json);
            for (int i = 0; i < Math.min(items.length(), 500); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                Uri uri = Uri.parse(item.optString("uri", ""));
                if (!isLocalAudioUri(uri) || queueUris.contains(uri)) continue;
                queueUris.add(uri);
                queueTitles.add(item.optString("title", "Audio Track"));
                queueArtists.add(item.optString("artist", "TigerBeats Studio"));
            }
        } catch (Exception e) { android.util.Log.w("TigerBeatsPlayback", "Ignoring invalid playback queue", e); }
    }

    private AudioAttributes musicAttributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    private boolean requestAudioFocus() {
        if (focusGranted || audioManager == null) { focusGranted = true; return true; }
        int result;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(musicAttributes()).setOnAudioFocusChangeListener(this).build();
            }
            result = audioManager.requestAudioFocus(focusRequest);
        } else {
            result = audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        focusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return focusGranted;
    }

    private void abandonAudioFocus() {
        focusGranted = false;
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
        else if (Build.VERSION.SDK_INT < 26) audioManager.abandonAudioFocus(this);
    }

    @Override public void onAudioFocusChange(int change) {
        if (player == null) return;
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            focusGranted = false;
            pausePlayer();
            updateMediaSessionAndNotification();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            pausePlayback();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            ducked = true;
            applyVolume();
        } else if (change == AudioManager.AUDIOFOCUS_GAIN && playWhenReady) {
            focusGranted = true;
            ducked = false;
            applyVolume();
            startIfReady();
            if (player != null) updateMediaSessionAndNotification();
        }
    }

    private void playUri(Uri uri, String title, String artist) {
        int index = queueUris.indexOf(uri);
        if (index >= 0) currentIndex = index;
        else {
            queueUris.add(uri); queueTitles.add(title == null || title.isEmpty() ? "Audio Track" : title);
            queueArtists.add(artist == null || artist.isEmpty() ? "TigerBeats Studio" : artist);
            currentIndex = queueUris.size() - 1;
        }
        currentTitle = title == null || title.isEmpty() ? queueTitles.get(currentIndex) : title;
        currentArtist = artist == null || artist.isEmpty() ? queueArtists.get(currentIndex) : artist;
        releasePlayer();
        playWhenReady = true;
        try {
            // Promote before requesting focus, including when a queue change comes from the background.
            updateMediaSessionAndNotification();
            if (!requestAudioFocus()) {
                failPlayback("Audio focus is unavailable.");
                return;
            }
            MediaPlayer next = new MediaPlayer();
            player = next;
            next.setAudioAttributes(musicAttributes());
            next.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK);
            next.setOnPreparedListener(mp -> {
                if (player != mp) return;
                prepared = true;
                effects.apply(mp, profile);
                broadcastAudioEffectSession(true, mp.getAudioSessionId());
                applyVolume();
                if (pendingSeek != null) {
                    mp.seekTo(pendingSeek);
                    pendingSeek = null;
                }
                startIfReady();
                if (player == mp) updateMediaSessionAndNotification();
            });
            next.setOnSeekCompleteListener(mp -> {
                if (player == mp) updateMediaSessionAndNotification();
            });
            next.setOnCompletionListener(mp -> {
                if (player != mp) return;
                if (queueUris.size() > 1 && playWhenReady) skipToNextTrack();
                else {
                    completed = true;
                    playWhenReady = false;
                    abandonAudioFocus();
                    updateMediaSessionAndNotification();
                }
            });
            next.setOnErrorListener((mp, what, extra) -> {
                if (player == mp) failPlayback("Could not play this local track.");
                return true;
            });
            next.setDataSource(this, uri);
            next.prepareAsync();
        } catch (Exception e) {
            android.util.Log.w("TigerBeatsPlayback", "Could not open media URI", e);
            failPlayback("Could not open this local track.");
        }
    }

    private boolean isPlaying() {
        return player != null && prepared && player.isPlaying();
    }

    private void startIfReady() {
        if (!prepared || !playWhenReady || !focusGranted || isPlaying()) return;
        try {
            if (completed) player.seekTo(0);
            completed = false;
            if (!applyRate(speed)) {
                // A route may reject speed/pitch processing. Keep playing at normal speed.
                speed = 1f;
                applyRate(speed);
            }
            player.start();
        } catch (IllegalStateException | IllegalArgumentException e) {
            failPlayback("Could not start this local track.");
        }
    }

    private void resumePlayback() {
        if (player == null) return;
        if (!requestAudioFocus()) { failPlayback("Audio focus is unavailable."); return; }
        playWhenReady = true;
        ducked = false;
        applyVolume();
        startIfReady();
        if (player != null) updateMediaSessionAndNotification();
    }

    private void pausePlayer() {
        if (isPlaying()) player.pause();
    }

    private void pausePlayback() {
        playWhenReady = false;
        pausePlayer();
        abandonAudioFocus();
        if (player != null) updateMediaSessionAndNotification();
    }

    private void seekPlaybackTo(int positionMs) {
        if (!prepared) { pendingSeek = Math.max(0, positionMs); return; }
        completed = false;
        player.seekTo(Math.max(0, Math.min(positionMs, player.getDuration())));
    }

    private void applyVolume() {
        if (player == null) return;
        float gain = (effects.hasEq() || effects.hasRoom() ? profile.headroom : 1f) * (ducked ? 0.063f : 1f);
        player.setVolume(gain, gain);
    }

    private boolean applyRate(float rate) {
        try {
            player.setPlaybackParams(new PlaybackParams().setSpeed(rate)
                    .setPitch(profile.tapePitch ? rate : 1f).allowDefaults());
            return true;
        } catch (IllegalStateException | IllegalArgumentException e) {
            return false;
        }
    }

    private void setPlaybackRate(float rate) {
        if (!Float.isFinite(rate) || rate < 0.5f || rate > 1.5f) return;
        if (!isPlaying() || applyRate(rate)) speed = rate;
        updateMediaSessionAndNotification();
    }

    private void setProfile(String id) {
        ListeningEffects.Profile target = ListeningEffects.Profile.fromId(id);
        if (target == null) return;
        if (prepared) {
            // Lower the send before adding boosts; keep the old headroom while removing them.
            float trim = Math.min(profile.headroom, target.headroom) * (ducked ? 0.063f : 1f);
            player.setVolume(trim, trim);
        }
        profile = target;
        if (prepared) {
            effects.apply(player, profile);
            applyVolume();
        }
        setPlaybackRate(profile.rate);
        getSharedPreferences(LISTENING_PREFS, MODE_PRIVATE).edit().putString("profile", id).apply();
    }

    private void skipToNextTrack() {
        if (queueUris.size() < 2) return;
        currentIndex = (currentIndex + 1) % queueUris.size(); playUri(queueUris.get(currentIndex), queueTitles.get(currentIndex), queueArtists.get(currentIndex));
    }
    private void skipToPreviousTrack() {
        if (queueUris.isEmpty()) return;
        try { if (player != null && prepared && (queueUris.size() == 1 || player.getCurrentPosition() > 3500)) { seekPlaybackTo(0); return; } } catch (Exception ignored) { }
        currentIndex = (currentIndex - 1 + queueUris.size()) % queueUris.size(); playUri(queueUris.get(currentIndex), queueTitles.get(currentIndex), queueArtists.get(currentIndex));
    }

    private void updateMediaSessionAndNotification() {
        boolean playing = isPlaying(); long pos = 0, duration = 0;
        try { if (player != null && prepared) { pos = player.getCurrentPosition(); duration = Math.max(0, player.getDuration()); } } catch (Exception ignored) { }
        String state = playing ? "playing" : completed ? "completed" : prepared ? "paused" : "loading";
        publishSnapshot(state, pos, duration, null);
        if (mediaSession != null) {
            mediaSession.setActive(true);
            long actions = PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE | PlaybackStateCompat.ACTION_PLAY_PAUSE | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS | PlaybackStateCompat.ACTION_SEEK_TO | PlaybackStateCompat.ACTION_STOP;
            mediaSession.setPlaybackState(new PlaybackStateCompat.Builder().setActions(actions).setState(playing ? PlaybackStateCompat.STATE_PLAYING : prepared ? PlaybackStateCompat.STATE_PAUSED
                    : PlaybackStateCompat.STATE_BUFFERING, pos, playing ? speed : 0f).build());
            mediaSession.setMetadata(new MediaMetadataCompat.Builder().putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle).putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist).putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration).build());
        }
        PendingIntent open = PendingIntent.getActivity(this, 10, new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent previous = servicePendingIntent(ACTION_PREV, 11), playPause = servicePendingIntent(ACTION_TOGGLE_PLAY, 12), next = servicePendingIntent(ACTION_NEXT, 13), stop = servicePendingIntent(ACTION_STOP_CLEAR, 14);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID).setSmallIcon(R.mipmap.ic_launcher).setContentTitle(currentTitle).setContentText(currentArtist)
                .setContentIntent(open).setDeleteIntent(stop).setOngoing(playing).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "Previous", previous)
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, playing ? "Pause" : "Play", playPause)
                .addAction(android.R.drawable.ic_media_next, "Next", next)
                .setStyle(new MediaStyle().setMediaSession(mediaSession == null ? null : mediaSession.getSessionToken()).setShowActionsInCompactView(0, 1, 2)).build();
        if (!foreground) {
            startForeground(NOTIF_ID, notification);
            foreground = true;
        } else {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.notify(NOTIF_ID, notification);
        }
        TigerBeatsStudioWidgetProvider.updateAllWidgets(this, currentTitle, currentArtist, playing ? "Playing" : (prepared ? "Paused" : "Loading"), playing);
    }

    private void publishSnapshot(String state, long position, long duration, String error) {
        JSONObject next = new JSONObject();
        try {
            next.put("state", state).put("requestId", currentRequestId).put("uri", currentUri()).put("title", currentTitle).put("artist", currentArtist)
                    .put("positionMs", position).put("durationMs", duration).put("speed", speed)
                    .put("profile", profile.id).put("equalized", effects.hasEq()).put("room", effects.hasRoom())
                    .put("elapsedRealtime", SystemClock.elapsedRealtime()).put("error", error);
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
        snapshot = next;
        sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName()));
    }

    private PendingIntent servicePendingIntent(String action, int code) {
        Intent intent = new Intent(this, ArmacoPlaybackService.class).setAction(action);
        return PendingIntent.getService(this, code, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void releasePlayer() {
        MediaPlayer old = player; player = null; prepared = false;
        if (old != null) { try { broadcastAudioEffectSession(false, old.getAudioSessionId()); } catch (Exception ignored) {} effects.release(old); }
        if (old != null) { try { old.setOnPreparedListener(null); old.setOnCompletionListener(null); old.setOnErrorListener(null); old.reset(); } catch (Exception ignored) { } try { old.release(); } catch (Exception ignored) { } }
        playWhenReady = false;
        completed = false;
        pendingSeek = null;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Keep audio alive when the launcher task is swiped away; stop is an explicit user action.
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        try { unregisterReceiver(noisyReceiver); } catch (Exception ignored) { }
        releasePlayer(); abandonAudioFocus();
        if (foreground) publishSnapshot("stopped", 0, 0, null);
        if (mediaSession != null) { try { mediaSession.setActive(false); mediaSession.release(); } catch (Exception ignored) { } mediaSession = null; }
        try { stopForeground(true); } catch (Exception ignored) { }
        super.onDestroy();
    }

    private void failPlayback(String message) {
        endPlayback("error", message);
    }

    private void clearNotificationAndStop() {
        endPlayback("stopped", null);
    }

    private void endPlayback(String state, String error) {
        releasePlayer(); abandonAudioFocus();
        publishSnapshot(state, 0, 0, error);
        if (mediaSession != null) mediaSession.setActive(false);
        if (foreground) stopForeground(true);
        foreground = false;
        TigerBeatsStudioWidgetProvider.updateAllWidgets(this, "TigerBeats Studio", "Ready", "Stopped", false);
        stopSelf();
    }

    private void broadcastAudioEffectSession(boolean open, int sessionId) {
        if (sessionId <= 0) return;
        Intent i = new Intent(open
                ? android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION
                : android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        i.putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, sessionId);
        i.putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, getPackageName());
        i.putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC);
        sendBroadcast(i);
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
