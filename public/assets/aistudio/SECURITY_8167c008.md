<!-- coderabbit-ai-generated:v1 -->

# Security and release response

**Hold public releases.** Signing credentials appeared in app/build.gradle in reachable history. local.properties was tracked. The current index omits both the literals and the machine-specific file. No keystore was identified by filename in fetched branches/tags. That does not prove a private key was never copied. The scanner is pattern-based; it is not proof of absence. Use GitHub private vulnerability reporting if enabled or contact the maintainer privately; omit URLs with credentials, logs with tokens, and user media.

1. Identify the Play App Signing owner and separate the upload key from the app signing key. Inventory all signing copies and preserve a secure backup.
2. Rotate exposed store/key passwords and any reused credentials. Password rotation does not invalidate a previously stolen private key. If an upload key is suspect, use Play Console's upload-key reset procedure. For a compromised app signing key, use the supported key upgrade procedure with the owner. An arbitrary new key generally cannot update an existing installation.
3. Review CI, backups, artifacts, forks and access logs. Only after rotation, coordinate any history cleanup with collaborators; retain a private backup and expect existing clones/forks still to have old data. No key, account, or remote history was changed here.

See [Android app signing](https://developer.android.com/studio/publish/app-signing).

### Trust boundaries

Only the bundled appassets studio document should receive the native bridge. Android adds a generated response policy restricted to packaged scripts and the exact inline script hashes. Blob workers/worklets are used for audio. Remote previews have their own WebView without AndroidBridge. The trusted WebView disallows frames, file/content URL access, forms, plugins, and remote top-level navigation. HTTPS navigation following a user gesture can launch an external handler. The previous generic forwarding route returns Gone. Cross-origin suggestions are fetched as data, never executed as JSONP. Legacy bridge methods remain synchronous; native device isolation testing is required.

SAF and MediaStore are the native file boundary. The export sink checks filename, size, per-write limit, token and total byte count; incomplete writes are discarded on handled failure. API 29+ uses pending Downloads entries. Legacy devices require storage access. Power loss during an API 24–28 public write and other abrupt-kill recovery still need qualification.

The converter accepts canonical single-video YouTube links or the current local picker selection. Explicitly authorized content only. No external update in response to provider 403s, no credentials or token collection, no CORS relay. The wrapper is pinned; the inspected ARM64 debug APK contains yt-dlp 2024.09.27 and FFmpeg 7.0.1. No compatible Android EJS runtime or provider availability was verified. Use official YouTube playback or import an authorized original if unavailable. See [upstream runtime notes](https://github.com/yt-dlp/yt-dlp/wiki/EJS) and [provider token requirements](https://github.com/yt-dlp/yt-dlp/wiki/PO-Token-Guide).

OSV matched five package/version pairs including the bundled yt-dlp. Review these with the owner, update and qualify the native wrapper in a separate device-tested change. The scan is version-based, not a reachability analysis.
