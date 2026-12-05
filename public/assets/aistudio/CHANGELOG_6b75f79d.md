<!-- coderabbit-ai-generated:v1 -->

# Android hardening changes — 9.4 development

- Kept the existing version, project data, Studio screens, presets and DSP topology. Release signing is now configured privately; tracked local SDK settings were removed.
- Full-track DSP is rendered once. Master verification and encoding run in dedicated workers. MP3 encoder state, WAV dither sequence and FLAC frame numbering span block boundaries. Added real encoder progress, cancellation, duplicate-job protection, and actual Ogg/MP4 container output.
- Native export writes bounded blocks and confirms completion. Conversion now accepts the local SAF selection, restores saved job status, refuses unsupported links and reports provider failures without raw diagnostics.
- Microphone permission moved from app startup to capture. The microphone is the only WebView resource granted. Remote video preview has a separate WebView, navigation is restricted, and the old proxy endpoint has no forwarding capability.
- Studio UI layout and product branding were retained. Intentional interaction differences include an export cancel control, an authorization prompt before remote conversion, and a closable Android video preview.
