<!-- coderabbit-ai-generated:v1 -->

# Building TigerBeats Studio

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:8fc922639258ba634119e84bcbebc5dc5d397d20d18ae3af95f9906ac78226dd -->

Use JDK 17, the included Gradle 8.4 wrapper, Android SDK platform 35 and build-tools 34.0.0.

<!-- /coderabbit-ai-generated:v1 --> Set ANDROID_HOME or create an ignored local.properties pointing to your SDK. AGP 8.2.2 warns that it was tested only through compile SDK 34. The application ID, API floor 24 and version 94 are unchanged.

From the repository root:

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:faa92f55cc022c00d9a14342cb2fbe4292de658f47c0214dadc29dd50d0ab917 -->

    ./gradlew clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
    ./gradlew :app:connectedDebugAndroidTest

<!-- /coderabbit-ai-generated:v1 -->
    python3 tools/check-secrets.py
    node tools/tests/encoder-regression.mjs

The codec check needs Node, Git history containing 2463ddd, and ffmpeg on PATH. The device command requires an attached device. Debug builds contain ARM64 native libraries. For UI-only testing serve app/src/main/assets over localhost. The generated Android CSP is in app/build/generated/studio-policy/studio-policy.txt; a plain HTTP server does not apply that policy.

### Release signing

Set TB_STORE_FILE, TB_KEY_ALIAS, TB_STORE_PASSWORD and TB_KEY_PASSWORD in the build environment or in ignored keystore.properties at the project root (same property names). Relative store paths resolve against the repository root. Environment values take precedence. Never pass passwords on a command line. <!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:de438f0758f58f056eb441ca29d36fcdea013006d3aaf1736ca837d242184937 -->

Run ./gradlew :app:assembleRelease, then apksigner verify

<!-- /coderabbit-ai-generated:v1 --> on the resulting APK. Without signing configuration the build fails before release packaging.

For a manual CI build on main, protect the GitHub environment named release, require owner review, and configure its encrypted secrets TB_STORE_BASE64 plus the three alias/password values. The verification workflow decodes the private store to a temporary file, removes it on exit, and does not publish it or the APK. Owner setup and a CI signing run are pending.
