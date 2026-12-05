<!-- coderabbit-ai-generated:v1 -->

# Engineering audit — TigerBeats Studio 9.4

Baseline: 5c4c221 on the assigned task branch; root index.html is an unrelated pending Pages repair. Roll back individual hardening commits in reverse order. Do not restore exposed signing values.

| Area | Confirmed source path and flow | Verification boundary |
|---|---|---|
| Launch / library | MainActivity → WebViewAssetLoader /assets/index.html → AndroidDawBridge → MediaStore/SAF | Java and local UI inspected; device grants pending |
| Studio | decoded AudioBuffer → workingBuf → preview graph or OfflineAudioContext → worklet/JS limiter → verification → encoder → Downloads | Offline render is stereo, selection is sliced before rendering |
| Playback | ArmacoPlaybackService owns MediaSession, notification and player; widget and PiP forward controls | No headset, lock-screen or device qualification |
| Conversion | ConverterActivity / local UI → ConversionService single executor → yt-dlp/FFmpeg → private workdir → MediaStore | Native wrapper pinned at 0.17.2; service availability unverified |
| Public web | root marketing page, Pages redirect, desktop-extension | Separate from Android bootstrap |

Confirmed P0: credentials in app/build.gradle history; an unrestricted bridge visible in frames and a forwarding HTTP interceptor. P1: startup microphone permission, tracked local.properties, raw WebCodecs packets mislabeled as containers, redundant stereo allocation, synchronous CPU encoders and unacknowledged native saves. Suspected: large-project OOM and lifecycle races. Unverified: historical APK equivalence, low-memory performance, API/device compatibility and third-party availability.

Dependency roots: AGP 8.2.2, Gradle 8.4, SDK 35, Java 17, AppCompat 1.6.1, Material 1.11.0, WebKit 1.10.0, AndroidX Media 1.7.0 and youtubedl-android library/ffmpeg 0.17.2. Current repository license GPL-3.0. Transitive vulnerability and notice review is a release gate.

Regression map: launch → Player → local library / picker → Studio → edit / export; YouTube → preview / source import → converter; settings → themes → restart; native player → notification / widget / PiP. Cloud Chromium screenshots are web fixtures only. <!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:c27dd133f10e6c240dc9851fcc8cddb6c5b56fe635a505b1e1361ef4baa9e709 -->

No original supplied APK pair available.

### Disposition

The signing guard, generated Android CSP, isolated preview, export workers, container fixes, bounded native writes and downloader changes are implemented and compiled. The debug build and lint pass. See [test evidence and limits](TEST_REPORT.md), [bridge method index](docs/ANDROID_BRIDGE.md), [build guide](BUILDING.md), and [incident response](SECURITY.md).

Highest remaining risks: public signing history, dependency advisories, absence of native runtime evidence for bridge/permissions/storage and lack of physical low-memory qualification. FFmpeg and yt-dlp extraction/merge remain unverified on Android. The player, widget, PiP, microphone, lock-screen controls and multiple API generations require device acceptance. Unimplemented stub methods are indexed separately; avoid treating the presence of a JavaScript button as evidence of a native implementation.

<!-- /coderabbit-ai-generated:v1 -->
