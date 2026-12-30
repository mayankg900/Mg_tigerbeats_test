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

## Rule 3 — Persistent Secret-Based Signing
- **Never** commit `debug.keystore`, any `.jks`/`.keystore`/`.p12` file, or hardcoded keystore passwords to this repository (all are gitignored).
- Every GitHub Actions build must restore the permanent signing keystore from the `DEBUG_KEYSTORE_BASE64` secret and supply `$KEYSTORE_PASSWORD`, `$KEY_ALIAS`, and `$KEY_PASSWORD` via secrets/environment variables so APK upgrades install cleanly without signature conflicts.
- Local/AI Studio builds should supply a local gitignored `debug.keystore` with `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` env vars (optional `DEBUG_KEYSTORE_PATH` override). If unset, debug builds fall back to AGP's default debug keystore.
- **Never** remove `android:extractNativeLibs="true"` from `app/src/main/AndroidManifest.xml`.
- Verify signing certificate fingerprints locally only (never commit or print them in public logs/docs/UI):
  - Run `keytool -list -v -keystore "$DEBUG_KEYSTORE_PATH" -alias "$KEY_ALIAS"` locally when configuring OAuth/Firebase.

## Rule 4 — Safe Room Migrations
- **Never** add `fallbackToDestructiveMigration()` (or any destructive fallback variant) to `app/src/main/java/com/example/queue/DownloadQueueDatabase.kt`.
- Whenever any Room `@Entity` schema changes, **always** increment `@Database(..., version = N)` and add explicit non-destructive `Migration(oldVersion, newVersion)` blocks via `.addMigrations(...)` so user download queue records are preserved across upgrades.
