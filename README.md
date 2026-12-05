# OpenVoice Studio

A self-hosted Android voice studio in progress. The Android client sends reference audio and text to a personal Python server; inference is **not** performed on the phone. The backend implements the OpenVoice V2 + MeloTTS pipeline from the official V2 notebook, not a third-party voice API.

> **Status: debug build, not a verified production release.** The Android debug APK compiled on GitHub Actions, API tests pass with a stubbed engine, and WAV/MP3/M4A decoding was exercised with FFmpeg. Real OpenVoice V2 and MeloTTS inference passed through the API for English, Spanish, French, Chinese, Japanese and Korean on a hosted CPU runner. The APK installed and launched on an Android 15 emulator. An Android 9 emulator connected to the real HTTPS API and exercised microphone recording, document import, consent, voice management and preview; audio history, rename, export, share and deletion were exercised with a labelled synthetic fixture. An Android 9 emulator also submitted an English generation request to the real CPU model backend over HTTPS and played the resulting WAV. Physical-device behavior and subjective audio quality still need validation. Do not deploy the backend as a production service without completing the checks below and an independent security review.

## What's here

- `backend/app`: FastAPI, private single-owner file store, SQLite records, bounded single-worker job queue and OpenVoice V2 inference adapter.
- `android`: Kotlin / Compose client, Room metadata cache, encrypted connection settings, Media3 playback, microphone recording, SAF import/export and sharing.
- `docs/BACKEND.md`: setup, checkpoints, security, limitations and hardware notes.
- `docs/API.md`: HTTP API and examples.

## Experimental offline English app

A separate English-only Android preview can run real MeloTTS and OpenVoice V2 locally, without a server after a one-time model download. It has passed an x86-64 emulator inference test but has not been tested on a physical phone. See [the offline guide](docs/OFFLINE.md) for setup, limitations and privacy.

## Install the debug APK

Download [OpenVoice-Studio-debug.apk](deliverables/OpenVoice-Studio-debug.apk) (Android 8.0 / API 26 or newer) and open it on your phone, or run `adb install deliverables/OpenVoice-Studio-debug.apk`. Android may ask you to allow installation from the source you used. This is a debug-signed build, not a Play Store release; uninstall a build signed with a different key before installing it. SHA-256: `1d36020ec5060e3faab32ca1cf0b716a19ab7700117ecc5b2e37c02d3617b625`.

The APK does **not** bundle the AI models and needs a separately configured HTTPS backend. It has not yet been tested on a physical device.

## Quick start

1. Set up the backend and official models as described in [the backend guide](docs/BACKEND.md). The server requires Python 3.9, FFmpeg, OpenVoice V2 checkpoints and MeloTTS model assets. A machine with an NVIDIA GPU is recommended; CPU inference is supported by the upstream API but may be slow and has not been benchmarked here.
2. Expose the backend **only over HTTPS** through a private, authenticated reverse proxy. Configure a long random bearer token; keep your backend and recordings private. The Android application does not permit cleartext HTTP.
3. Install the debug APK above, or open `android/` in Android Studio with JDK 17 and Android SDK 35 installed. Let Gradle sync, then run on an Android 8.0+ device. Or build with `cd android && ./gradlew assembleDebug`; the expected file is `app/build/outputs/apk/debug/app-debug.apk`. The first build downloads Gradle and dependencies.
4. In Settings enter your HTTPS backend URL and token. In Studio, record or import a clear reference, confirm permission, save the voice, enter text, select language and generate. Play/export/share from History.

For a release APK: create your own Android signing key securely, configure signing via Android Studio's **Build → Generate Signed Bundle / APK**, and select APK and release. Never commit the keystore or credentials. Test the signed build on target devices before distribution.

## Responsible use and privacy

Use only voices you own or have explicit permission to use. Do not use this project for fraud or deceptive impersonation. The app asks for consent and marks the share intent as AI-generated; a recipient can remove that text, so disclosure still depends on the user and context. Reference recordings and generated audio live on the server and may be cached privately on the phone. Deleting all data removes server files and local cache, but cannot retract exported/shared copies, backups, or data on a recipient's device. Keep server storage, logs and backups private. See the backend guide for threat-model limitations.

## Verification remaining

- Verify speed and listening quality on your own hardware. Real API inference passed for all six supported languages on a hosted CPU runner.
- Test microphone permissions, import, upload, playback, seeking, sharing, export, cancellations, network failures and delete-all on physical phones/tablets; the emulator checks are not a substitute for this.
- Load-test, assess hardware/memory requirements, add production monitoring, durable worker management, isolation, authentication/authorization and a security review before exposure to any untrusted network. Current backend is designed for a single trusted owner and a single server process.

## Running backend tests

```sh
cd backend
pip install -r requirements-api.txt pytest httpx
python -m pytest -q
```

The tests stub the model and some decoder calls; an additional test exercises installed FFmpeg codecs when available. They do not verify real voice inference. `.github/workflows/verify.yml` built the debug APK and passed API tests on GitHub Actions. The separate real-model smoke test in `backend/scripts/real_model_smoke.py` has passed for all six supported languages on the hosted CPU runner. The [Android-to-real-model end-to-end test](https://github.com/NissanL7/Voice/actions/runs/47484907275) also passed for English; the history-control regression uses a synthetic fixture, not model output.
