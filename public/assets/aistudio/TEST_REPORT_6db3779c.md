<!-- coderabbit-ai-generated:v1 -->

# Verification report — Android hardening

Baseline 5c4c221; implementation df2a6f2, regression harness a51a502. Ubuntu 26.04 sandbox, Java 17, Gradle 8.4, AGP 8.2.2, compile/target 35, build tools 34.0.0. No physical Android device, remote device, or usable KVM. Browser observations are cloud Chromium, not Android WebView.

| Check | Result |
|---|---|
| Baseline assembleDebug / testDebugUnitTest / lintDebug | Debug APK 39,973,200 bytes. No baseline JVM tests. Lint failed: unguarded API 26 PiP callback and missing broadcast receiver export flag, 30 warnings. |
| gradle clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest | Passed; 2 JVM URL tests; lint 0 errors / 24 warnings. Instrumentation APK compiled. |
| gradle :app:connectedDebugAndroidTest | Blocked: no connected devices. StudioLaunchTest not run on Android. |
| gradle :app:assembleRelease without credentials | Expected failure at requireReleaseSigning with actionable message. No signed release built. |
| apksigner verify --verbose / aapt dump badging | Debug APK passes v2 verification. ARM64, com.mg.tigerbeats.studio, versionCode 94 / 9.4.0-Liquid3D. 40,003,554 bytes, SHA-256 ad0b46814dc2a3129dc42ed4058dc4ff8b7202a8d95625f8b54477fe00e687b0. |
| python3 tools/check-secrets.py [--history] | Index clean; historical paths app/build.gradle and local.properties flagged. |
| node tools/tests/encoder-regression.mjs | WAV16/24 PCM matches baseline; RIFF size checked. MP3 320 output matches reference bytes. FLAC decoded by ffmpeg matches expected quantized PCM. Fixtures: 44,101 mono frames at 44.1 kHz; 1,440,001 stereo frames at 48 kHz; additional 13,230,001-frame stereo WAV16 at 44.1 kHz. Includes silence crossings, near silence and clipped transients. |
| Browser master and Opus tests | Cloud Chromium served with packaged CSP. DSP and bypass on a three-second stereo fixture: 576,536-byte WAV output identical to reference verification of the same raw render. Reference measured peaks approximately −1.010 and −1.000 dBTP respectively. Duplicate submit rejected; cancel preserved the project buffer and released the job. Ogg/Opus decoded to exactly 96,101 stereo frames. AAC API configuration unavailable on this browser. |
| Browser timing | Single 30 s stereo / 48 kHz MP3 320 run: reference with progress callbacks 5.070 s, longest 10 ms timer interval 520 ms; worker 5.525 s, longest interval 51 ms. Measures responsiveness only; no device RAM, thermal or battery result. |
| UI | Player, Library, Studio, YouTube and Settings sampled at 390×844 and 1280×800 against an archive of baseline assets. The Studio capture has different scroll positions. No pixel-identical claim. |
| Supply chain | 70 resolved release Maven artifacts inventoried with SHA-256; 3 lack a direct POM license label. OSV returned matches for Jackson core/databind, Commons IO, Commons Compress and yt-dlp. Triage and complete native notice review pending. New mp4-muxer 5.2.2 includes its MIT notice. |

<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:202670dcc33812bcca21aec8bb1c07110b483c9dba81b0b997ee3ea2bf5fe873 -->

### Native conversion follow-up

Debug assembly, all five JVM tests and lint passed after adding fixed error categories and a maximum of two delayed retries for recognized transient network failures. Unit fixtures cover precedence of terminal failures over incidental network text, backoff bounds and suppression of raw diagnostics. A 403, 429, provider challenge or Retry-After message stops automatic retries. ADB listed no devices, so this is not a live YouTube or Android runtime qualification. The APK and timing table above describe the earlier hardening build.

### Reproduction

<!-- /coderabbit-ai-generated:v1 -->

Serve app/src/main/assets, open index.html in cloud Chromium, then use coderabbit-agent-browser eval with the contents of tools/tests/master-browser.js, opus-browser.js or encode-benchmark-browser.js. Use a disposable page: these fixtures replace the in-memory working track. To test Android's CSP, serve index.html with the generated studio-policy.txt as the Content-Security-Policy response header. The two independent active-DSP renders tested initially differed. The regression harness therefore compares the exact same rendered input to isolate the verifier/encoder change.

### Outstanding gates

No runtime pass for APIs 24–28, 29–32, 33, 34, 35+, low-memory hardware, native SAF/MediaStore permission denial, storage exhaustion, mic revocation, background service timeouts, widget/notification/media session, process death, physical audio quality, production YouTube or FFmpeg conversion. Test AAC on a supported encoder, edit/save/reopen real projects, full automation/tails, all cancellation stages and 30-minute memory behavior before release. Verification needs a full-channel copy since AudioBuffer is not transferable; the finished output is still held as a Blob. <!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:d864c23dacbbe3843aba66b400fecd3918080e1f33100a8ff121baa112655c8a -->

No promise of constant total memory.

Additional cloud Chromium test: tools/tests/export-lifecycle-browser.js passed with the packaged CSP. A mono 44.1 kHz input selected 132,273 frames after timeline snapping; WAV24 reported exactly that count at the existing stereo export layout. Cancelling in DSP_RENDER, VERIFYING or ENCODING returned false, cleared the job and preserved the source buffer. DSP_RENDER cancellation discards the result when OfflineAudioContext settles. Finalization and OS download cancellation still need device coverage.

<!-- /coderabbit-ai-generated:v1 --> Browser download handoff cannot confirm that a user accepted the OS download. APK comparison with historical builds was not possible.

Rollback: revert a51a502 then df2a6f2 on a test branch. Keep 7892ad7 (signing cleanup). Reverting df2a6f2 reopens native trust and output defects: do not publish that state. No project schema or user storage migration was made.
