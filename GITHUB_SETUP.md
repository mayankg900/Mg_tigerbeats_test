# TigerBeats Studio — GitHub Build & Firebase Sign-In Setup

This repository includes a verified `app/google-services.json`, hardened `firestore.rules`, and R8 keep rules (`app/src/main/res/raw/keep.xml`) for `com.aistudio.tigerbeats.armaco`.

## Why Google Sign-In Fails After Cloning from GitHub
Android **Google Sign-In (Credential Manager)** checks that your APK's signing certificate **SHA-1** matches an entry registered in Firebase Console. When you build on a different machine, Android Studio signs debug APKs with your local `~/.android/debug.keystore`, which has a different SHA-1 than the repository's original `debug.keystore`.

### Automatic Browser Fallback (Already Built-In)
If Credential Manager detects a SHA-1 mismatch (`DEVELOPER_ERROR` / code `10`), TigerBeats Studio automatically falls back to **Firebase Chrome Custom Tab OAuth**, so sign-in still works without blocking users.

### Enable Native One-Tap Sign-In on Your Machine
1. Print your local debug SHA-1 fingerprint:
   ```bash
   ./gradlew :app:signingReport
   ```
   *(Or run `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android`.)*
2. Open **Firebase Console → Project Settings → Your apps (`com.aistudio.tigerbeats.armaco`) → Add fingerprint**.
3. Paste both your **SHA-1** and **SHA-256** fingerprints (add your release keystore fingerprints too before publishing).
4. Download the updated `google-services.json` and replace `app/google-services.json`.
5. Ensure **Authentication → Sign-in method → Google** is enabled and your `support email` is selected.
6. Ensure **Firestore** uses the named database configured in `app/src/main/res/values/firebase_applet_config.xml` (`firestore_database_id`).

## App Check Build Separation
- **Debug builds** use `DebugAppCheckProviderFactory` (`app/src/debug/java/com/example/AppCheckProviderInstaller.kt`).
- **Release builds** use `RecaptchaAppCheckProviderFactory` (`app/src/release/java/com/example/AppCheckProviderInstaller.kt`). The debug App Check library is scoped to `debugImplementation` and is never packaged into release APKs.

## Database Security Rules
`firestore.rules` enforces default-deny globally with strict owner-only access on:
- `/users/{userId}`
- `/backups/{backupId}`
- `/presets/{presetId}`
