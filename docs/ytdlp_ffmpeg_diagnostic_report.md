# Diagnostic Audit Report: Bundled `yt-dlp` & `FFmpeg` Runtime Integration

**Target:** TigerBeats Studio (`applicationId = com.aistudio.tigerbeats.armaco`, `namespace = com.example`, `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`)  
**Scope:** Static source audit (`SealYtDlpEngine.kt`, `ConversionService.kt`, `AndroidManifest.xml`, `build.gradle.kts`, `proguard-rules.pro`), bytecode inspection of `io.github.junkfood02.youtubedl-android:*:0.18.1`, and binary/ELF inspection of `.build-outputs/app-debug.apk`.  
**Mode:** Report only (no solutions or code changes).

---

## Executive Summary

The app does **not** use Chaquopy or GNU libc binaries. It bundles Android Bionic (`linker64`) ELF executables via `youtubedl-android:library:0.18.1` and `youtubedl-android:ffmpeg:0.18.1`. While the base binaries and architectures are properly targeted for `arm64-v8a` and `x86_64`, **multiple confirmed runtime failure vectors** exist across dynamic linking (`libc++_shared.so` omission + 4 KB-aligned WebP libraries under `targetSdk = 36`), symlink extraction fallback, silent readiness false-positives, and `youtubedl-android` wrapper behavior.

---

## 1. `yt-dlp` Integration

- **Invocation mechanism:** Wrapper library (`io.github.junkfood02.youtubedl-android:library:0.18.1`, `app/build.gradle.kts:180`, `gradle/libs.versions.toml:49,112-113`). It is **not** invoked via Chaquopy or direct Python embedding.
  - Internally, `YoutubeDL.executeImpl()` spawns a subprocess via `java.lang.ProcessBuilder` executing `<nativeLibraryDir>/libpython.so <noBackupFilesDir>/youtubedl-android/yt-dlp/yt-dlp ...`.
  - App call sites:
    - `SealYtDlpEngine.kt:1074` — `YoutubeDL.getInstance().execute(request, processId, true) { ... }` (cancellable, redirects stderr).
    - `SealYtDlpEngine.kt:1344` & `1488` — `YoutubeDL.getInstance().execute(req)` (no `processId`, no progress callback, no stderr merge flag).
- **Binary / script path resolution:**
  - `YoutubeDL.init()` resolves:
    - Python binary: `<nativeLibraryDir>/libpython.so`
    - `yt-dlp` script zipapp: `<noBackupFilesDir>/youtubedl-android/yt-dlp/yt-dlp` (extracted from bundled `res/raw/ytdlp`, verified at `3,170,726` bytes inside `.build-outputs/app-debug.apk`).
    - QuickJS binary: `<nativeLibraryDir>/libqjs.so` (verified present in APK for both ABIs).
  - Updates use `YoutubeDL.getInstance().updateYoutubeDL(appCtx, channel)` (`SealYtDlpEngine.kt:461`).
- **`ffmpeg_location` passing from app code:**
  - `SealYtDlpEngine.kt:1051-1052` explicitly passes `ffmpegLocationDir = null` into `buildCommandSpec()`, relying on `YoutubeDL.executeImpl()` to inject it.
  - Bytecode verification of `YoutubeDL.executeImpl()` confirms the wrapper **unconditionally** executes:
    - `request.addOption("--ffmpeg-location", "<nativeLibraryDir>/libffmpeg.so")`
    - `request.addOption("--js-runtimes", "quickjs:<nativeLibraryDir>/libqjs.so")`
- **Notable defect in option construction:**
  - When `enableRemoteEjs == true` (fallback plans `yt_native_ejs`, `yt_fallback_safari`, `yt_auth_compat`), `SealYtDlpEngine.kt:638-640` **also** adds `--js-runtimes quickjs:<nativeLibraryDir>/libqjs.so` without knowing `YoutubeDL.executeImpl()` injects the same flag unconditionally, resulting in duplicate `--js-runtimes` arguments.
  - `buildCommandSpec()` (`SealYtDlpEngine.kt:636-641`) gates app-side `--js-runtimes` behind `enableRemoteEjs`, which also forces `--remote-components ejs:github` (requires live GitHub access).
  - For audio downloads, `rawAudioStage = true` sets `rawExtractOnly = true` (`SealYtDlpEngine.kt:827, 1053`), disabling FFmpeg inside `yt-dlp` itself and delegating encoding to `ConversionService`.

---

## 2. FFmpeg Integration

- **Dual execution paths:**
  1. **Indirectly via `yt-dlp`:** `YoutubeDL.executeImpl()` unconditionally passes `--ffmpeg-location <nativeLibraryDir>/libffmpeg.so` (verified in `library-0.18.1-runtime.jar` bytecode). Metadata/stream-probe calls at `SealYtDlpEngine.kt:1344, 1488` also inherit this injection.
  2. **Directly via `ProcessBuilder`:** `SealYtDlpEngine.kt:361` (`verifyFfmpegExecutable`), `1724` (`runBundledFfmpegCommand`), and `1897` (`measureLoudnessForTwoPass`), called from `ConversionService.kt:271, 616, 730, 940`.
- **Binary location resolution:**
  - `findBundledFfmpegBinary()` (`SealYtDlpEngine.kt:1593-1613`) checks in order:
    1. `<nativeLibraryDir>/libffmpeg.so`
    2. `<nativeLibraryDir>/libffmpeg_exec.so`
    3. `<noBackupFilesDir>/youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg`
    4. `<filesDir>/youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg`
  - APK inspection confirms `usr/bin/` inside both `libffmpeg.zip.so` and `libpython.zip.so` is **empty** (`[]`); only `<nativeLibraryDir>/libffmpeg.so` and `<nativeLibraryDir>/libffprobe.so` exist as executables.
  - Consequently, `findFfmpegLocationDir()` (`SealYtDlpEngine.kt:1576-1586`) checks paths (`usr/bin/ffmpeg`) that never exist in `0.18.1`.
  - `libffprobe.so` is bundled for both ABIs but is never referenced by `SealYtDlpEngine.kt`.
- **Silent fallback masking FFmpeg failures:**
  - In `ConversionService.kt:671-672` and `775`, if `SealYtDlpEngine.transcodeFormatWithBundledFfmpeg(...)` fails, the service logs a warning and returns the raw un-transcoded file instead of failing loudly.
- **Diagnostics blind spot:**
  - `statusJson()` (`SealYtDlpEngine.kt:2760`) writes only `file.name` (e.g., `"libffmpeg.so"`) to `"ffmpegPath"`, hiding whether resolution hit `nativeLibraryDir` or an app-data fallback path.

---

## 3. Binary Compatibility (Verified on `.build-outputs/app-debug.apk`)

- **Platform / libc:** **Compatible (Android Bionic).** All top-level executables use `PT_INTERP = /system/bin/linker64` and link against Bionic (`libc.so`, `libm.so`, `libdl.so`), **not** GNU `glibc`.
- **Bundled ABIs (`app/build.gradle.kts:28`):**
  - `abiFilters += listOf("arm64-v8a", "x86_64")`
  - Present in APK (all compressed as `DEFLATED`):
    - `lib/arm64-v8a/`: `libffmpeg.so` (317 KB), `libffprobe.so` (234 KB), `libffmpeg.zip.so` (35.6 MB), `libpython.so` (4.4 KB), `libpython.zip.so` (14.3 MB), `libqjs.so` (916 KB)
    - `lib/x86_64/`: `libffmpeg.so` (335 KB), `libffprobe.so` (231 KB), `libffmpeg.zip.so` (38.6 MB), `libpython.so` (4.3 KB), `libpython.zip.so` (14.3 MB), `libqjs.so` (982 KB)
  - **Missing ABIs:** `armeabi-v7a` and `x86` are stripped. Any 32-bit Android device or emulator has no executable binaries.
- **Dynamic dependency mismatch (`libc++_shared.so`):**
  - `libffmpeg.zip.so` **omits `libc++_shared.so`** (upstream `youtubedl-android:ffmpeg:0.18.1` Issue #369).
  - ELF `DT_NEEDED` scanning inside `lib/arm64-v8a/libffmpeg.zip.so` confirms **12 libraries require `libc++_shared.so`:** `libgme.so`, `libgmpxx.so`, `libgnutlsxx.so`, `libgraphite2.so`, `libopenmpt.so`, `librubberband-jni.so`, `librubberband.so`, `libsrt.so`, `libvmaf.so`, `libx265.so`, `libzimg.so`, and `libzmq.so`.
  - Crucially, `libavcodec.so.61.19.101` directly declares **`DT_NEEDED: libx265.so`**, so **every** invocation of `libffmpeg.so` (including `-version`) transitively requires `libc++_shared.so`.
  - `libc++_shared.so` (`1,253,544` bytes) exists only inside `libpython.zip.so`.
- **16 KB page-size alignment conflict (`targetSdk = 36` / Android 15–16):**
  - Top-level binaries (`libffmpeg.so`, `libffprobe.so`, `libpython.so`, `libqjs.so`) and all `.so` files in `libpython.zip.so` have `PT_LOAD` alignment `0x4000` (16 KB).
  - **However, 5 shared libraries inside `lib/arm64-v8a/libffmpeg.zip.so` are only 4 KB (`0x1000`) aligned:**
    - `usr/lib/libsharpyuv.so`
    - `usr/lib/libwebp.so`
    - `usr/lib/libwebpdecoder.so`
    - `usr/lib/libwebpdemux.so`
    - `usr/lib/libwebpmux.so`
  - `libavcodec.so.61.19.101` directly declares **`DT_NEEDED: libwebpmux.so` and `libwebp.so`**, making this a transitive load-time blocker on 16 KB page-size kernels.
- **Python `zlib` dependency:**
  - `libpython.zip.so` contains `usr/lib/python3.12/lib-dynload/zlib.cpython-312.so` (`DT_NEEDED: libandroid-support.so, libz.so.1, libpython3.12.so.1.0, libc.so`) plus `usr/lib/libz.so.1.3.1` and **symlinks** `usr/lib/libz.so` and `usr/lib/libz.so.1` -> `libz.so.1.3.1`.
  - `libffmpeg.zip.so` also contains its own `usr/lib/libz.so.1.3.1` + symlinks.
- **Packaging / extraction reliance:**
  - All `.so` entries in `.build-outputs/app-debug.apk` are `DEFLATED`, relying on `packaging.jniLibs.useLegacyPackaging = true` (`app/build.gradle.kts:38`) so the package manager extracts them to `nativeLibraryDir`.

---

## 4. Runtime Environment

Two **different** environments are constructed depending on which binary runs:

| Env Var | `YoutubeDL.executeImpl()` (`youtubedl-android:0.18.1`) | `SealYtDlpEngine.configureFfmpegEnvironment()` (`SealYtDlpEngine.kt:1673-1688`) |
|---|---|---|
| `LD_LIBRARY_PATH` | `<noBackupFilesDir>/youtubedl-android/packages/python/usr/lib:<...>/ffmpeg/usr/lib:<...>/aria2c/usr/lib` (`nativeLibraryDir` **omitted**) | `ffmpeg/usr/lib` -> `python/usr/lib` -> scanned `.so` dirs -> `nativeLibraryDir` (cached globally in `cachedBundledLibPaths`) |
| `PATH` | `System.getenv("PATH") + ":" + binDir.absolutePath` (**no null check** — yields `"null:..."` if `PATH` is unset) | `System.getenv("PATH").orEmpty() + ":" + nativeDir` |
| `TMPDIR` | `appContext.cacheDir.absolutePath` | `appCtx.cacheDir.absolutePath` |
| `HOME` | `ENV_PYTHONHOME` (`<...>/packages/python/usr`) | `appCtx.cacheDir.absolutePath` |
| `PYTHONHOME` | `<...>/packages/python/usr` | Not set |
| `SSL_CERT_FILE` | `<...>/packages/python/usr/etc/tls/cert.pem` (verified present in `libpython.zip.so`, `227,919` bytes) | Not set |

Key environment defects:
- **`cachedBundledLibPaths` stale-cache risk (`SealYtDlpEngine.kt:1640, 1669`):** Once populated with *any* non-empty value (e.g., just `nativeLibraryDir` before extraction completes), it is reused indefinitely. `ensureCppSharedLib()` (`SealYtDlpEngine.kt:249-303`) does **not** clear `cachedBundledLibPaths` after copying `libc++_shared.so` into `ffmpeg/usr/lib`.
- **`LD_LIBRARY_PATH` ordering mismatch:** `YoutubeDL.executeImpl()` puts `python/usr/lib` before `ffmpeg/usr/lib`, whereas `configureFfmpegEnvironment()` puts `ffmpeg/usr/lib` first. Both contain their own `libz.so.1.3.1` and `.so` sets.
- **No app control over `YoutubeDL.executeImpl()` env:** Custom paths discovered by `SealYtDlpEngine` (such as `filesDir` fallbacks) are never propagated into `YoutubeDL.execute()`.

---

## 5. Likely Failure Points (Ranked by Probability)

1. **Dynamic linker failure (`CANNOT LINK EXECUTABLE` / `library not found`) on `libffmpeg.so`:**
   - **Cause A (Missing `libc++_shared.so`):** `libavcodec.so.61` -> `libx265.so` -> `libc++_shared.so`, which is missing from `libffmpeg.zip.so`. Any run where `python/usr/lib` is absent/incomplete, unextracted, or excluded from a stale `cachedBundledLibPaths` fails immediately—even for `libffmpeg.so -version`.
   - **Cause B (Broken `.so` symlinks):** `libffmpeg.zip.so` contains **55 POSIX symlinks** and `libpython.zip.so` contains **49 POSIX symlinks** (including `libz.so.1` and `libavcodec.so.61`). If `SealYtDlpEngine.unzipPreservingSymlinks()` (`SealYtDlpEngine.kt:208-242`) falls back from `ZipUtils` reflection to `java.util.zip.ZipInputStream`, symlinks are written as plain text stub files, causing both `dlopen` failures and Python **`zlib not found` / `zipimport.ZipImportError`**.
   - **Cause C (4 KB alignment on Android 15/16 16 KB page-size devices):** `libavcodec.so.61` directly needs `libwebp.so` and `libwebpmux.so`, which are `0x1000`-aligned inside `libffmpeg.zip.so`. Under `targetSdk = 36`, 16 KB kernels reject these at load time.
2. **False-positive readiness & unrecovered partial extraction:**
   - `SealYtDlpEngine.kt:538` sets `isYtDlpReady = hasHealthyPythonZlib(appCtx) || File(packagesRootDir(appCtx), "python/usr/lib").isDirectory`, marking `yt-dlp` "ready" even when `libz.so.1` or `yt-dlp/yt-dlp` is missing.
   - `hasZlibInDirectory()` (`SealYtDlpEngine.kt:137-151`) checks `entry.isFile && entry.length() > 4_096L`, which matches `libz.so.1.3.1` even if the required `libz.so.1` symlink is missing or corrupted.
   - `YoutubeDL.initialized` and `FFmpeg.initialized` are sticky process-global booleans; re-calling `init()` is a no-op once set. `shouldUpdatePython()` / `shouldUpdateFFmpeg()` compare **only `zipFile.length()`** stored in `SharedPreferences` (which is backed up because `allowBackup="true"` at `AndroidManifest.xml:32`), so a partial or corrupted `noBackupFilesDir` directory is not automatically detected or re-extracted by the wrapper library.
3. **Extraction / execution failure on non-legacy packaging or 32-bit devices:**
   - `abiFilters = ["arm64-v8a", "x86_64"]` excludes `armeabi-v7a` / `x86`, yielding zero binaries on 32-bit hardware/emulators.
   - All `.so` files are `DEFLATED`; if an installer/distribution channel fails to honor `useLegacyPackaging = true`, `nativeLibraryDir` lacks runnable ELF files, and Android 10+ W^X / SELinux `noexec` blocks execution from `noBackupFilesDir`/`filesDir`.
4. **Silent FFmpeg skip / non-binary YouTube failures misattributed to binaries:**
   - `ConversionService.kt:671-672, 775` swallow FFmpeg failure and keep the raw file.
   - YouTube HTTP 403, BotGuard/PO Token, SABR, and JS challenge failures (including `--remote-components ejs:github` requiring live GitHub access on fallback plans) cause `yt-dlp` to exit non-zero even when `libpython.so` and `libffmpeg.so` execute properly.

---

## 6. Additional Issues Not Mentioned in Prompt

- **Indefinite hangs / missing timeouts:**
  - `YoutubeDL.executeImpl()` uses `Process.waitFor()` with **no timeout**.
  - `SealYtDlpEngine.kt:377-382`, `1791-1796`, and `1917-1922` use `proc.waitFor()` with **no timeout on Android 7.0–7.1 (API 24–25)**, which are inside `minSdk = 24`.
- **Uncancellable secondary `yt-dlp` calls:**
  - `SealYtDlpEngine.kt:1344` and `1488` omit `processId`, so `cancelProcess()` (`ConversionService.kt:2013`) cannot kill them via `destroyProcessById()`.
- **Backup / restore state skew (`AndroidManifest.xml:32`):**
  - `android:allowBackup="true"` allows `SharedPreferences` (holding `pythonLibVersion` / `ffmpegLibVersion`) to be restored independently of `noBackupFilesDir`, where the extracted `python` and `ffmpeg` directories live.
- **Cleartext traffic disabled (`AndroidManifest.xml:40`):**
  - `android:usesCleartextTraffic="false"` blocks plain `http://` app-layer connections (relevant for fallback HTTP endpoints or cleartext `--proxy http://...` setups at `SealYtDlpEngine.kt:663`).
- **Foreground service timeout constraints (`AndroidManifest.xml:147`):**
  - `ConversionService` declares `foregroundServiceType="mediaProcessing|dataSync"` under `targetSdk = 36`, making long or hung subprocesses subject to Android 15/16 foreground-service execution limits.
- **ProGuard / R8 note (`proguard-rules.pro:32-42`):**
  - Rules keep `youtubedl_android.**` / `ffmpeg.**` public methods and `youtubedl_common.**`, so `ZipUtils` reflection is currently preserved in release builds—however, if `ZipUtils` fails for any other reason (e.g., `Os.symlink` failure on restricted FS), the silent `ZipInputStream` fallback loses all POSIX symlinks without failing the repair call.
- **Large APK/storage footprint:**
  - `libffmpeg.zip.so` + `libpython.zip.so` total ~`50–53 MB` compressed **per ABI** (~`103 MB` across `arm64-v8a` + `x86_64`), and must also be extracted in full to `noBackupFilesDir`, creating low-storage extraction failure risk (`ENOSPC` / truncated extraction).
- **Redundant cache flags:**
  - `YoutubeDL.executeImpl()` injects `--no-cache-dir` whenever `--cache-dir` is absent, while `SealYtDlpEngine.kt:620-622` passes `--rm-cache-dir` on 403/signature retries.
- **No `libffprobe.so` integration:**
  - `libffprobe.so` is packaged in both ABIs (`231–234 KB`) but unused by `SealYtDlpEngine.kt`.
- **Single-attempt auto-repair flag:**
  - `pythonAutoRepairAttempted` (`SealYtDlpEngine.kt:534`) prevents automatic re-repair within the same process after the first attempt.
