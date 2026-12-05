package com.mg.tigerbeats.studio;

import android.media.MediaPlayer;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.Equalizer;
import android.media.audiofx.PresetReverb;

/** Optional, bounded effects attached to the Android player's audio session. */
final class ListeningEffects {
    enum Profile {
        ORIGINAL("original", 1f, false, 1f, PresetReverb.PRESET_NONE, 0f, 0, 0, 0, 0, 0),
        CINEMA("dolby_cinema", 1f, false, .73f, PresetReverb.PRESET_MEDIUMROOM, .12f, 260, -130, 30, 150, 170),
        SLOWED("slowed_reverb", .84f, true, .77f, PresetReverb.PRESET_MEDIUMHALL, .18f, 100, -135, 70, 75, -110),
        LOFI("lofi_chill", .92f, true, .82f, PresetReverb.PRESET_SMALLROOM, .11f, 80, 165, 35, -250, -570),
        BASS("bass_boost", 1f, false, .65f, PresetReverb.PRESET_NONE, 0f, 360, -100, 0, 40, 70),
        NIGHTCORE("nightcore", 1.18f, true, .81f, PresetReverb.PRESET_SMALLROOM, .07f, 80, -80, 30, 105, -30);

        private static final float[] CENTERS = {65, 240, 1000, 3200, 9000};
        final String id;
        final float rate;
        final boolean tapePitch;
        final float headroom;
        final short room;
        final float send;
        final int[] millibels;

        Profile(String id, float rate, boolean tapePitch, float headroom, short room, float send, int... millibels) {
            this.id = id;
            this.rate = rate;
            this.tapePitch = tapePitch;
            this.headroom = headroom;
            this.room = room;
            this.send = send;
            this.millibels = millibels;
        }

        static Profile fromId(String id) {
            for (Profile p : values()) if (p.id.equals(id)) return p;
            return null;
        }

        int gainAt(float hz) {
            if (hz <= CENTERS[0]) return millibels[0];
            for (int i = 1; i < CENTERS.length; i++) {
                if (hz <= CENTERS[i]) {
                    double mix = Math.log(hz / CENTERS[i - 1]) / Math.log(CENTERS[i] / CENTERS[i - 1]);
                    return (int) Math.round(millibels[i - 1] * (1 - mix) + millibels[i] * mix);
                }
            }
            return millibels[4];
        }
    }

    private Equalizer equalizer;
    private PresetReverb reverb;
    private boolean eqEnabled;
    private boolean roomEnabled;

    boolean hasEq() { return eqEnabled; }
    boolean hasRoom() { return roomEnabled; }

    void apply(MediaPlayer player, Profile profile) {
        if (profile == Profile.ORIGINAL) {
            clearRoom(player);
            clearEq();
            return;
        }

        try {
            if (equalizer == null) equalizer = new Equalizer(0, player.getAudioSessionId());
            short[] range = equalizer.getBandLevelRange();
            for (short band = 0; band < equalizer.getNumberOfBands(); band++) {
                int gain = profile.gainAt(equalizer.getCenterFreq(band) / 1000f);
                equalizer.setBandLevel(band, (short) Math.max(range[0], Math.min(range[1], gain)));
            }
            eqEnabled = equalizer.setEnabled(true) == AudioEffect.SUCCESS;
            if (!eqEnabled) clearEq();
        } catch (RuntimeException e) {
            clearEq();
        }

        if (profile.send == 0f) {
            clearRoom(player);
            return;
        }
        try {
            // An auxiliary reverb lives on the output mix; only this player sends signal to it.
            if (reverb == null) reverb = new PresetReverb(0, 0);
            reverb.setPreset(profile.room);
            if (reverb.setEnabled(true) != AudioEffect.SUCCESS) {
                clearRoom(player);
                return;
            }
            player.attachAuxEffect(reverb.getId());
            player.setAuxEffectSendLevel(profile.send);
            roomEnabled = true;
        } catch (RuntimeException e) {
            clearRoom(player);
        }
    }

    private void clearEq() {
        eqEnabled = false;
        if (equalizer != null) {
            equalizer.release();
            equalizer = null;
        }
    }

    private void clearRoom(MediaPlayer player) {
        roomEnabled = false;
        if (reverb != null) {
            try {
                player.setAuxEffectSendLevel(0f);
                player.attachAuxEffect(0);
            } catch (RuntimeException ignored) { }
            reverb.release();
            reverb = null;
        }
    }

    void release(MediaPlayer player) {
        clearRoom(player);
        clearEq();
    }
}
