package com.example

enum class FaqCategory(val label: String) {
    ALL("All"),
    YOUTUBE("YouTube"),
    AUDIO("Audio"),
    PRIVACY("Privacy"),
    LYRICS("Lyrics"),
    APP("App")
}

enum class FaqActionType {
    NONE,
    OPEN_YOUTUBE_SIGN_IN,
    OPEN_ENGINE_HEALTH,
    OPEN_ARMACO,
    OPEN_LAUNCHER_ICONS,
    OPEN_PRIVATE_BROWSER
}

data class FaqItem(
    val id: String,
    val category: FaqCategory,
    val question: String,
    val answer: String,
    val actionLabel: String? = null,
    val actionType: FaqActionType = FaqActionType.NONE
)

/**
 * Curated Support & FAQ knowledge base covering every common TigerBeats Studio issue.
 */
object TigerBeatsFaqData {
    val items: List<FaqItem> = listOf(
        FaqItem(
            id = "yt_bot_check",
            category = FaqCategory.YOUTUBE,
            question = "Why does YouTube say 'Sign in to confirm you're not a bot'?",
            answer = "On shared, VPN, or cloud IPs, YouTube blocks guest downloads. TigerBeats no longer swaps in fake/other songs from third-party mirrors. Sign in once inside the built-in YouTube tab so yt-dlp can use your real session cookies, then tap Retry.",
            actionLabel = "Open YouTube Sign-In",
            actionType = FaqActionType.OPEN_YOUTUBE_SIGN_IN
        ),
        FaqItem(
            id = "wrong_audio",
            category = FaqCategory.YOUTUBE,
            question = "How do I make sure I get the exact original audio?",
            answer = "Downloads now download strictly from the exact YouTube video ID and prefer the original audio track (avoiding dubbed/audio-description tracks). If a video fails, check Engine Health or sign in to YouTube instead of falling back to another site.",
            actionLabel = "Open Engine Health",
            actionType = FaqActionType.OPEN_ENGINE_HEALTH
        ),
        FaqItem(
            id = "ffmpeg_missing",
            category = FaqCategory.YOUTUBE,
            question = "FFmpeg or libavdevice.so.61 error during conversion",
            answer = "Open Engine Health to verify yt-dlp, FFmpeg, libavdevice.so.61, Python, and QuickJS status. If any component warns or errors, tap Update yt-dlp / Refresh Diagnostics so the bundled native libraries re-verify cleanly.",
            actionLabel = "Check Engine Health",
            actionType = FaqActionType.OPEN_ENGINE_HEALTH
        ),
        FaqItem(
            id = "disable_adblock",
            category = FaqCategory.PRIVACY,
            question = "How do I turn off uBlock Lite Ad Blocker if a site breaks?",
            answer = "You can turn uBlock Lite Ad Shield ON/OFF or switch between Basic, Optimal, and Complete modes right inside MG ARMAC-O, App Shortcuts & Launcher Icons, the main Settings modal, or YouTube's shield pill. All screens sync immediately.",
            actionLabel = "Open MG ARMAC-O",
            actionType = FaqActionType.OPEN_ARMACO
        ),
        FaqItem(
            id = "private_browser",
            category = FaqCategory.PRIVACY,
            question = "How private is the Private Browser Vault?",
            answer = "It runs in an isolated OS process (:private_browser) with its own separate WebView data directory, zero saved history or cookies, FLAG_SECURE screenshot blocking, WebRTC leak guard, anti-fingerprinting canvas noise, DNS-over-HTTPS preference, optional Vault PIN lock, and one-tap Burn Vault shredding.",
            actionLabel = "Launch Private Browser",
            actionType = FaqActionType.OPEN_PRIVATE_BROWSER
        ),
        FaqItem(
            id = "extra_icons",
            category = FaqCategory.APP,
            question = "Why don't I see the extra Browser and YouTube home-screen icons?",
            answer = "Both extra launcher icons start hidden (disabled) by default so your home screen stays clean. Open App Shortcuts & Launcher Icons in Settings to turn either icon ON. Pixel, One UI, and MIUI/HyperOS launchers may take 1–2 seconds to refresh.",
            actionLabel = "Manage App Icons",
            actionType = FaqActionType.OPEN_LAUNCHER_ICONS
        ),
        FaqItem(
            id = "lyrics_offline",
            category = FaqCategory.LYRICS,
            question = "Can I edit synced lyrics or fix timing offset offline?",
            answer = "Yes. Open Studio Hub → Lyrics to view cached lyrics, nudge all timestamps by -0.5s or +0.5s, edit lines offline, and export a clean .lrc file straight to Downloads/TigerBeatsStudio."
        ),
        FaqItem(
            id = "output_eq",
            category = FaqCategory.AUDIO,
            question = "Why does sound change between Speaker, Wired, and Bluetooth?",
            answer = "MG ARMAC-O detects your active audio output route (Speaker, Headphones, Bluetooth, USB DAC). Use Studio Hub → Audio Routing to bind a preferred EQ preset for each output device automatically.",
            actionLabel = "Open MG ARMAC-O",
            actionType = FaqActionType.OPEN_ARMACO
        ),
        FaqItem(
            id = "background_play",
            category = FaqCategory.AUDIO,
            question = "Audio pauses when locking the screen or switching apps",
            answer = "Use Background Play / PiP in the Browser sidebar for YouTube audio, and make sure Android battery optimization is set to Unrestricted for TigerBeats Studio on aggressive OEM skins (MIUI, One UI, ColorOS)."
        ),
        FaqItem(
            id = "contact_support",
            category = FaqCategory.APP,
            question = "Still stuck or found a bug? How do I report it?",
            answer = "Check Engine Health first and note whether yt-dlp, FFmpeg, or YouTube Cookies show a warning. You can share bug reports and feature feedback with the developer at github.com/mayankg900."
        )
    )
}
