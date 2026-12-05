package com.mg.tigerbeats.studio;

import java.util.Locale;

/** Classify native diagnostics locally; only fixed messages may reach the UI or preferences. */
enum ConversionFailure {
    UNSUPPORTED_URL("Paste a single HTTPS YouTube video link."),
    UNSUPPORTED_OUTPUT("Choose MP3 or MP4 output."),
    RATE_LIMITED("YouTube is rate limiting requests. Wait before trying again."),
    CHALLENGE_REQUIRED("YouTube requires verification. Open YouTube or import your original file."),
    ACCESS_DENIED("YouTube refused access (403). Open YouTube or import your original file."),
    RESTRICTED("This video is unavailable or restricted. Open it on YouTube to check access."),
    FORMAT_UNAVAILABLE("The requested format is unavailable. Choose another quality."),
    STORAGE("Cannot write the output. Check free storage and permissions."),
    LOCAL_INPUT("Choose a readable local audio or video file."),
    FFMPEG("Could not convert or merge the media. Check the input format."),
    NETWORK("The network connection failed. Check connectivity and try again."),
    UNKNOWN("Conversion failed. Check the input and available storage.");

    final String message;
    ConversionFailure(String message) { this.message = message; }

    static ConversionFailure classify(Throwable error) {
        String m = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
        if (contains(m,"http error 429","429 too many requests","retry-after","too many requests")) return RATE_LIMITED;
        if (contains(m,"po token","po_token","proof of origin","challenge","not a bot","ejs challenge")) return CHALLENGE_REQUIRED;
        if (contains(m,"http error 403","403 forbidden")) return ACCESS_DENIED;
        if (contains(m,"private video","sign in","login required","members-only","age-restricted","age restricted",
                "not available in your country","geo restricted","video unavailable","video is unavailable")) return RESTRICTED;
        if (contains(m,"unsupported youtube link","unsupported url")) return UNSUPPORTED_URL;
        if (contains(m,"choose mp3 or mp4","choose a supported video resolution")) return UNSUPPORTED_OUTPUT;
        if (contains(m,"no space","enospc","storage","permission denied","output already exists","save the file","downloads file")) return STORAGE;
        if (contains(m,"choose a local file","read the selected file")) return LOCAL_INPUT;
        if (contains(m,"ffmpeg","postprocessing","could not convert")) return FFMPEG;
        if (contains(m,"requested format","did not provide a compatible","no video formats")) return FORMAT_UNAVAILABLE;
        if (error instanceof java.net.SocketTimeoutException || contains(m,"connection reset","connection timed out","read timed out",
                "temporary failure in name resolution","network is unreachable")) return NETWORK;
        return UNKNOWN;
    }

    private static boolean contains(String text, String... candidates) {
        for (String candidate : candidates) if (text.contains(candidate)) return true;
        return false;
    }

    // At most two retries, with jitter of 0–499 ms added to one and two seconds.
    int retryDelay(int retries, int jitter) {
        if (this != NETWORK || retries < 0 || retries >= 2) return -1;
        return (1000 << retries) + Math.min(499, Math.max(0, jitter));
    }

    String diagnostic() { return message + " [" + name() + "]"; }
}
