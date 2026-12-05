package com.mg.tigerbeats.studio;

/** yt-dlp format selection for the converter's explicitly selected resolution. */
final class ConversionFormats {
    private ConversionFormats() { }

    static String videoSelector(int height) {
        if (height == 0) return "bestvideo+bestaudio/best";
        if (height != 360 && height != 480 && height != 720 && height != 1080)
            throw new IllegalArgumentException("Choose a supported video resolution.");
        return "bestvideo[height<=" + height + "][ext=mp4]+bestaudio[ext=m4a]"
                + "/best[height<=" + height + "][ext=mp4]/best[height<=" + height + "]";
    }
}
