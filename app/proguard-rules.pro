# Keep runtime annotations, generic signatures, and inner-class metadata required by WebView/JNI/reflection
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Preserve line numbers for symbolicated release crash reports while scrubbing source filenames
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# WebView @JavascriptInterface bridges (R8 full mode):
# Keep every class declaring any @JavascriptInterface method (named, private inner, or anonymous)
# along with all annotated bridge methods and their exact JS-facing signatures.
-keepclasseswithmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Explicit anchors for the 5 verified bridge hosts (141 + 4 + 5 + 4 + 1 = 155 methods):
#   1. com.example.MainActivity$AndroidDawBridge (141 methods, "AndroidBridge")
#   2. com.example.YouTubeActivity$ReadOnlySnifferBridge (4 methods, "TbStreamSniffer")
#   3. com.example.PoTokenManager anonymous bridges (5 methods, "TbPotMint" / stream sniffer)
#   4. com.example.BotGuardPoTokenEngine anonymous bridges (4 methods, BotGuard harness)
#   5. com.example.RoundDiscYouTubeController inner bridge (1 method, telemetry)
-keep class com.example.MainActivity$AndroidDawBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.YouTubeActivity$ReadOnlySnifferBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.PoTokenManager$* {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.example.BotGuardPoTokenEngine$* {
    @android.webkit.JavascriptInterface <methods>;
}

# Bundled yt-dlp & FFmpeg Android wrappers (Jackson JSON mappers + native binary extraction)
-keep class com.yausername.youtubedl_android.mapper.** { *; }
-keep class com.yausername.youtubedl_android.** {
    public <methods>;
}
-keep class com.yausername.ffmpeg.** {
    public <methods>;
}
-keep class com.yausername.youtubedl_common.** {
    *;
}
-keep class org.apache.commons.compress.archivers.zip.** {
    *;
}

# ARMAC-O SOP Whole-Device Audio Engine (com.tigerbeats.armaco)
-keep class com.tigerbeats.armaco.SystemArmacoService { *; }
-keep class com.tigerbeats.armaco.SystemArmacoSessionReceiver { *; }
-keep class com.tigerbeats.armaco.SystemArmacoActivity { *; }
-keepclassmembers enum com.tigerbeats.armaco.ArmacoPreset {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.tigerbeats.armaco.AudioOutputDevice {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.tigerbeats.armaco.SoundTestMode {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Jetpack Media3 ExoPlayer reflective factories & audio processors
-keep class androidx.media3.exoplayer.audio.DefaultAudioSink { *; }
-keep class androidx.media3.datasource.okhttp.OkHttpDataSource$Factory { *; }
-keep class com.example.ArmacoFloatDspProcessor { *; }

# Harsh-Condition Multi-Source Lyrics Engine & Inbuilt Lyrics Browser
-keep class com.example.LyricsHarshEngine { *; }
-keep class com.example.LyricsHarshEngine$* { *; }
-keep class com.example.InbuiltLyricsBrowserSheet { *; }
-keep class com.example.SmartAdFreeMirrorResolver { *; }
-keep class com.example.RoundDiscYouTubeController { *; }
-keep class com.example.RoundDiscYouTubeController$* {
    @android.webkit.JavascriptInterface <methods>;
}

# Jetpack Credential Manager, Google Identity, Firebase Auth, App Check & Chrome Custom Tabs (prevent R8 stripping in release APKs)
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.firebase.auth.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keep class com.google.android.recaptcha.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class androidx.browser.customtabs.** { *; }
-keep class com.example.FirebaseAuthManager { *; }

# NewPipeExtractor v0.27.2 (Engine 1 native YouTube extractor)
-keep class org.schabi.newpipe.** { *; }
-keep class com.example.NewPipeExtractorEngine { *; }
