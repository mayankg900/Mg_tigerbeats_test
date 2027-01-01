# TigerBeats Studio

**TigerBeats Studio** (`com.aistudio.tigerbeats.armaco`) is a flagship Android audio studio, media player, visualizer, and converter built with Kotlin, Jetpack Compose, Material 3, Android WebView (Liquid Glass UI), Room, FFmpeg, and Firebase.

> **Current Version:** `v1.2.15` (`versionCode = 23`)

---

## Features

- **Audiophile Playback & Spatial DSP**
  - Hardware-accelerated 60 FPS turntable deck with S-curve tonearm, live FFT visualizations, synced lyrics, and gapless local playback.
  - 3D spatial processing (`ArmacoFloatDspProcessor` / `SystemArmacoEngine`), parametric EQ curves, loudness leveling, sound profiles, DJ mixer decks, and system-wide audio management.
- **6 Flagship Liquid Glass Themes + Custom Theme Studio**
  - Preserved original editions: **Lambo Aurora**, **Obsidian 3D**, **Aurora Sakura**, **Royal Gold**, **Creamy Rose**, and **Frost Aurora 2027** (featuring Sonmarg foreground snowfall, 3-sphere snowman & crystalline snowflake ornaments, and a cinematic New Year 2027 banner with opening red velvet curtains).
  - **Wide-Scope Theme Studio** (`ThemeStudioActivity`): 3-stop accents, rim border width, typography scale, corner geometry, glass depth, 10 bundled offline fonts, 7 per-surface scope toggles, 24-theme vault, and JSON import/export.
- **Quadra-Engine Media Extraction & Conversion**
  - Success-history weighted cascade across **NewPipeExtractor**, **YTDLnis-style Turbo**, **yt-dlp Nightly**, and **Fast Gateway** fallback (`ConversionPriorityMemory`), paired with Room-backed download queueing (`DownloadQueueDatabase`) and FFmpeg encoding.
- **Cinema Hub & Private Browser**
  - Built-in YouTube Hub with background playback, Picture-in-Picture (PiP), and MediaSession lock-screen controls.
  - Private browser vault, audio preview dialog, home-screen widgets, and in-app GitHub Release auto-updater (`AppUpdateManager`).
- **Performance & Reliability**
  - Static pre-compiled Tailwind CSS (`tailwind-compiled.css`), lazy-loaded heavy web assets, GPU-safe translucent glass (no nested `backdrop-filter` corruption), `arm64Only` release splits, and WebView render-process crash recovery.

---

## Prerequisites

- **JDK 21** (CI runner) with Java 17 bytecode compatibility (`sourceCompatibility` / `targetCompatibility = 17`)
- **Android SDK 36** (`compileSdk = 36`, `minorApiLevel = 1`, `targetSdk = 36`, `minSdk = 24`)
- **Build Tools** `36.0.0` (and `36.1.0` optional)
- **Gradle** `9.3.1` (via `./gradlew` wrapper)
- **Optional environment config** (never commit real secrets):
  - Copy `.env.example` to `.env` for optional build-time properties (`FIRESTORE_DATABASE_ID`, `RECAPTCHA_SITE_KEY`, `WAA_API_KEY`).
  - Place your Firebase `google-services.json` in `app/google-services.json` locally (gitignored) or provide `GOOGLE_SERVICES_JSON` in CI secrets to enable Google Sign-In and Firebase features.
  - For signing builds, use environment variables (`KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`, `KEY_ALIAS`) or your local keystore rather than committing secrets.

---

## Build Instructions

### Clone the Repository

```bash
git clone https://github.com/mayankg900/Mg_tigerbeats_test.git
cd Mg_tigerbeats_test
```

### Run Unit Tests & Build Debug APK

Default build (`arm64-v8a` + `x86_64`, suitable for emulators and local testing):

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Lean phone-only build (`arm64-v8a` only, ~88 MiB, matching GitHub Releases):

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug -Parm64Only=true
```

### Full Gradle Build Check

```bash
./gradlew build
```

### Release Signing (Environment Variables)

```bash
export KEYSTORE_PATH="/path/to/my-upload-key.jks"
export STORE_PASSWORD="<your-keystore-password>"
export KEY_PASSWORD="<your-key-password>"
./gradlew :app:assembleRelease
```

### Output Locations

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release.apk`
- CI Releases: `.github/workflows/build-apk.yml` extracts `versionName` from `app/build.gradle.kts`, stages `dist/TigerBeats-Studio-v<VERSION>.apk`, and publishes a GitHub Release on pushes to `main`/`master`/`v*` tags.

---

## Project Rules & Security

Read [PROJECT_RULES.md](PROJECT_RULES.md) before making changes:
1. Keep `applicationId` locked to `"com.aistudio.tigerbeats.armaco"`.
2. Increment `versionCode` by `+1` and bump semantic `versionName` on every new build/release.
3. Preserve consistent signing and `android:extractNativeLibs="true"` in `AndroidManifest.xml` without hardcoding credentials or printing certificate fingerprints in public logs, UI, or docs.
4. Never use `fallbackToDestructiveMigration()` on `DownloadQueueDatabase.kt`; always add explicit Room `Migration` blocks.

**Never commit** `.env`, `google-services.json`, `*.jks`, `*.p12`, `*.pem`, `*.key`, service-account JSONs, or raw debug tokens.

---

## Contributing

1. **Fork & Branch**: Create a feature branch off `main` (e.g., `feat/my-feature` or `fix/my-bug`).
2. **Follow Conventional Commits**: Prefix commit messages with `feat:`, `fix:`, `docs:`, `chore:`, `perf:`, `refactor:`, or `test:`.
3. **Keep PRs Focused**: Avoid unrelated edits, preserve existing DOM IDs/themes, and follow [PROJECT_RULES.md](PROJECT_RULES.md).
4. **Verify Before Submitting**:
   - Run `./gradlew :app:testDebugUnitTest :app:assembleDebug` (or verify GitHub Actions passes on your branch/PR).
   - Ensure zero secrets, credentials, or large unused screenshots (`public/assets/aistudio/`) are staged.
5. **Open a Pull Request**: Describe what changed, why, and how it was tested.

---

## License

This project is licensed under the **MIT License** — see [LICENSE](LICENSE) for full details.
