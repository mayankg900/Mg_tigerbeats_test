# TigerBeats Studio — Permanent Project Rules

These rules are mandatory for all future edits, pull requests, CI workflows, AI Studio exports, and autonomous subagents working in `mayankg900/Mg_tigerbeats_test`.

## Rule 1 — Locked Package ID
- `applicationId` in `app/build.gradle.kts` is **permanently locked** to `"com.aistudio.tigerbeats.armaco"`.
- **Never** add `applicationIdSuffix` or change `applicationId` in any build type or product flavor.

## Rule 2 — Versioning
- On every new build or release update, **always**:
  - Increment `versionCode` by `+1`.
  - Bump semantic `versionName` (`MAJOR.MINOR.PATCH`), e.g., `1.0.0` → `1.0.1` → `1.1.0` → `2.0.0`.
- Baseline release configuration: `versionCode = 2`, `versionName = "1.0.0"`.
- GitHub Actions automatically reads `versionName` from `app/build.gradle.kts`, stages `dist/TigerBeats-Studio-v<VERSION>.apk`, and publishes the GitHub Release tagged `v<VERSION>`.

## Rule 3 — Persistent Signing
- **Never** delete, regenerate, overwrite, or `.gitignore` the root `debug.keystore`.
- Every GitHub Actions, Antigravity, local, and AI Studio debug build must sign with the exact same committed root `debug.keystore` (`alias = "androiddebugkey"`, `storepass = "android"`, `keypass = "android"`) so APK upgrades install cleanly without signature conflicts.
- **Never** modify `signingConfigs` (`release` or `debugConfig`) or `buildTypes.*.signingConfig` assignments in `app/build.gradle.kts`.
- **Never** remove `android:extractNativeLibs="true"` from `app/src/main/AndroidManifest.xml`.
- Verify permanent signing certificate fingerprints locally (never commit or print them in public logs/docs/UI):
  - Run `keytool -list -v -keystore debug.keystore -alias androiddebugkey` locally when configuring OAuth/Firebase.

## Rule 4 — Safe Room Migrations
- **Never** add `fallbackToDestructiveMigration()` (or any destructive fallback variant) to `app/src/main/java/com/example/queue/DownloadQueueDatabase.kt`.
- Whenever any Room `@Entity` schema changes, **always** increment `@Database(..., version = N)` and add explicit non-destructive `Migration(oldVersion, newVersion)` blocks via `.addMigrations(...)` so user download queue records are preserved across upgrades.
