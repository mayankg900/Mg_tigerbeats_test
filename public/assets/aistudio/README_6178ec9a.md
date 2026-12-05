# TigerBeats Studio V9.4 — ARMaco MG Edition 🎵⚡

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android SDK](https://img.shields.io/badge/Android-API%2024%2B-brightgreen.svg)](https://developer.android.com/)
<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:dd800e587a7714d88c86a0490f626cd4f3f98ddcd6faddb66e61663f55b4023d -->

[![Testing](https://img.shields.io/badge/Testing-see%20report-blue.svg)](TEST_REPORT.md)

section:v1:96a7cd03d8ac7cfd3a2d8ece764b68052b75af7c7cf31b8d2f2258168f8c6e96 -->

[![Audio Engine](https://img.shields.io/badge/Engine-ARMaco%20DSP-cyan.svg)](#-audio-dsp--playback-engine)

section:v1:a0068397f72a786b6b20f797bf4715d02610dd4c3310e2c4633eefbe822d8f56 -->

**TigerBeats Studio V9.4 (ARMaco MG Edition)** is an Android audio studio with a DAW, local player, DSP profiles and on-device media converter. See the [test report](TEST_REPORT.md) for tested behavior and device checks still outstanding.


---

## 🌟 Key Features

### ⚡ 1. On-Device yt-dlp + FFmpeg Converter
* **High-Speed Conversion**: Download and convert YouTube videos directly on your Android device without cloud servers.
* **Format Options**:
  * **YouTube → MP3**: Audio extraction at up to 320 kbps.
  * **YouTube → MP4 (720p/1080p)**: Download video and audio streams seamlessly merged into a single MP4 container via FFmpeg.

section:v1:ff37652f33af176be225b0112f2955b5c526a84bdc5a46e1cb9f739d8ab898b7 -->

* **Reliability**: Conversion runs locally for content you are authorized to download. Upstream restrictions can prevent a download; the app reports the failure. The extractor is pinned and does not update itself automatically.

<!-- /coderabbit-ai-generated:v1 -->

### 💿 2. Realistic Vinyl Player & Physics Tonearm
<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:7a4bb143060fef87357c9544791eeb8f0f81e946141be5b896818178826f7e57 -->

* **Vinyl Visualizer**: Interactive spinning record with neon FFT waveform bars.

<!-- /coderabbit-ai-generated:v1 -->
* **Realistic Tonearm Tracking**: Smooth physics-based tonearm movement that positions the stylus needle directly onto the outer grooves of the spinning vinyl disc during playback.

### 🌌 3. Ambient Visual Themes
* 🖤 **Obsidian 3D**: Ultra-sleek dark glassmorphism interface with neon cyan accents.
* 🌸 **Creamy Pink**: Floating Sakura blossom particle canvas visible through translucent glass panels.
* 👑 **Royal Gold**: Deluxe gold-amber studio aesthetic with high-contrast UI controls.
* 🌿 **Cyber Violet (Jugnu Fireflies)**: 5 peaceful glowing green Jugnu (fireflies) drifting across the **entire 100% screen** with 3D Z-axis depth scaling and audio-reactive green glowing auras.
* 🤖 **Obsidian Fury Easter Egg**: Secret Jaeger Reactor modal reveal unlocked via a triple-tap gesture on the signature heart icon.

### 🎧 4. Audio DSP & Playback Engine
<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:bbf5651cd9038c66ac30bda6e510fe88b2467c0a0de5dbfe328d91b6334f9a20 -->

* **Armaco 3D Spatial V-CURVE**: Studio DSP controls and sound profiles.

<!-- /coderabbit-ai-generated:v1 -->
* **Local Sound Profiles**: Preset preview filters including *Original Studio Master*, *Lo-Fi Chill*, *Slowed + Reverb*, *Nightcore*, *Sub-Bass Boost*, and *8D Spatial*.

### 📱 5. Deep Android System Integration
* 🖼️ **Picture-in-Picture (PiP) Mode**: Automatically enters a floating mini-player window when minimizing or switching away from the app.
* 📁 **Folder Music Library**: MediaStore data path integration that automatically groups your local device music into organized folders.
* 📂 **Native File Picker (`📂 Open`)**: Integrated `onShowFileChooser` allowing you to select and load local audio files seamlessly.
* 🎙️ **Microphone Recording (MIC REC)**: WebMedia microphone capture with `RECORD_AUDIO` permission integration.
* 📲 **Home-Screen Music Widget**: Interactive Android home-screen widget for background playback control and track updates.

---

## 🛠️ Architecture & Tech Stack

* **Language**: Java / Android SDK (Min SDK 24 / Target SDK 35).
* **UI Layer**: Web-based responsive DAW frontend served locally via `WebViewAssetLoader` (`index.html`, `tailwindcss.js`, `lame.all.js`).
* **Conversion Core**: `youtubedl-android` (`yt-dlp`) & `FFmpeg` binary integration.
* **Media Playback**: Android `MediaPlayer`, `ArmacoPlaybackService` (Foreground Media Playback Service), and `MediaSession`.

---

## 🔨 Building the Project

section:v1:7614b3bc32f3d72e7dd7868ee6385c622932ddb4963fbda438409af18c4ea4d5 -->

### Prerequisites

section:v1:061fb7b7b53084aa32ae25594786e2f88b47f0db79949a4624e4ca9ee4482110 -->

Use JDK 17, Android SDK platform 35 and build-tools 34.0.0. Open the project in Android Studio and configure the SDK. The Gradle wrapper downloads and verifies Gradle 8.4.

<!-- /coderabbit-ai-generated:v1 -->

```bash
git clone https://github.com/mayankg900/MG-armaco-edition.git
cd MG-armaco-edition


section:v1:c4e2f1a9549c0dde21e1e88c437311613d13bdbf96eedd506ccdd070849ffb21 -->

./gradlew :app:assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. It is a testing build; Android runtime behavior is not verified on every device. For tests and release signing, see [BUILDING.md](BUILDING.md) and [TEST_REPORT.md](TEST_REPORT.md). Preserve the existing signing key when upgrading an installed app.

### Website and desktop extension

The [TigerBeats website](https://mayankg900.github.io/MG-armaco-edition/) uses the root landing page and links to the browser DAW. Publication requires GitHub Pages to be configured for GitHub Actions. See [Pages setup](docs/PAGES.md).

TigerBeats FX is a separate desktop Chrome extension; see its [installation guide](desktop-extension/README.md).
![Uploading Screenshot_2026-11-12-17-34-58-297.jpeg…]()
<img width="800" height="1280" alt="Screenshot_2026-11-15-12-32-24-622" src="https://github.com/user-attachments/assets/13a196bd-10d2-4808-aa80-06c2133cdf21" />
<img width="1280" height="800" alt="Screenshot_2026-11-13-17-00-23-180" src="https://github.com/user-attachments/assets/8c540ae5-d5ce-4ba5-8cbd-27a676ee9ee4" />


---

## 📄 License

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)** - see the [LICENSE](LICENSE) file for details. Included third-party FFmpeg and yt-dlp binaries belong to their respective open-source copyright holders.

---

## 👤 Author & Credits

* **Developer**: Mayank Gaur ([@mayankg900](https://github.com/mayankg900))
* **Project Name**: TigerBeats Studio V9.4 — ARMaco MG Edition
