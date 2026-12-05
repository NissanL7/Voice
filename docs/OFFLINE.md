# Experimental offline English preview

This is a separate Android app (`com.openvoice.offline`), not an update to the server-based app. It uses real MeloTTS English plus OpenVoice V2 on the device, through ONNX Runtime. **No server, token or paid service is required for generation.**

## Use

1. Install the experimental APK. It supports 64-bit ARM phones (and x86-64 emulators) running Android 8 or later. It is debug-signed, not a production release.
2. Open the app and tap **Download / verify models** while online. This downloads roughly 426 MB from the public `utyujinn/openvoice-server` GitHub release. All four models are checked against pinned SHA-256 hashes. Keep the app open during the download. Allow additional free storage for the application, temporary downloads, reference and output.
3. Tap **Choose reference WAV** and select a 6–60 second uncompressed PCM WAV recording (max 20 MiB) of one speaker. This preview does not record audio itself or support MP3/M4A input. Only use your own voice or one whose owner has explicitly agreed.
4. Confirm permission, enter up to 1,000 English words (and no more than 12,000 characters), and tap **Generate on phone**. Keep the app open; long passages are split into shorter chunks and can take many minutes, particularly on a phone. Once the model download is complete, inference does not need the network. Playback and WAV export are available in the app.
5. The delete button removes the private reference and most recent output; exported copies remain. Uninstall the app to remove its downloaded models and private data. Android backups are disabled for this app. Generated audio is not watermarked; disclose that it is AI-generated.

## Limitations and verification

This is an engineering preview. The native library was compiled for ARM64 and x86-64. The x86-64 Android emulator test generated and played real English model output on CPU, with an authorized public-domain reference ([CI run](https://github.com/NissanL7/Voice/actions/runs/47490872205)). This does **not** prove it will work on any particular phone. Performance, peak memory, 16 KB page compatibility, power use and voice quality on a physical device have not been measured; loading or inference may be slow or fail. No Hindi or other language is provided in this preview. The reference encoder differs from the original server pipeline (it embeds the full recording without VAD); quality may differ. The app is not a replacement for the feature-complete server client: it currently has no voice library, recording, long-running background work, job cancellation or multi-item history.

The converted model files come from the public `models-v1` release of `utyujinn/openvoice-server`, not directly from MyShell. Their integrity is checked but this does not independently establish their provenance or guarantee safety. The port's source at commit `621776627ec071f28bd40d3f5afd2169cfcdfc6e`, notices, and component licenses are included under `offline-native/` and in the APK. No voice recordings or text are intentionally sent to GitHub during download. Model assets and native dependencies are third-party software; review before trusting them with sensitive recordings.

## Build

The CI workflow `.github/workflows/offline-android.yml` builds the Rust JNI bridge for both architectures using the Android NDK, builds `:offline:assembleDebug`, and exercises inference on an emulator. It requires Rust, Android SDK/NDK, JDK 17, access to Gradle/Maven and Cargo, and a 64-bit runner. The resulting APK is `android/offline/build/outputs/apk/debug/offline-debug.apk`.

Individual-word pitch and emotion controls are not implemented by this preview. Speed applies to the whole text; chunk boundaries may introduce short pauses.
