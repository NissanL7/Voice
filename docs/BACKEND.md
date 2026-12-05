# Backend and model setup

## Upstream analysis

Reviewed OpenVoice at commit `74a1d147b17a8c3092dd5430504bd83ef6c7eb23`, including `README.md`, `docs/USAGE.md`, `requirements.txt`, `openvoice/se_extractor.py`, and `demo_part3.ipynb`; MeloTTS at `209145371cff8fc3bd60d7be902ea69cbdb7965a` (`melo/api.py` and requirements). OpenVoice's guide recommends Python 3.9. The V2 notebook initializes `ToneColorConverter` with `converter/config.json` and `checkpoint.pth`, extracts a target speaker embedding with `se_extractor.get_se(..., vad=True)`, initializes MeloTTS `TTS(language, device)`, calls `tts_to_file` with a speaker ID and speed, loads the corresponding `base_speakers/ses/<speaker>.pth`, and invokes `convert` with source and target embeddings. `backend/app/engine.py` follows that sequence and retains the converter and language models in memory. It uses EN-US for English when available, otherwise the first upstream speaker. No emotion, accent, rhythm, or pronunciation widgets are exposed because this implementation does not wire them to validated controls.

Upstream supports EN, ES, FR, ZH, JP and KR. Actual model availability and quality on your hardware must be verified; Hindi is not supported here. Upstream's VAD can reject a short or mostly silent reference even if it meets the API duration check. Use 10–30 seconds of clean speech from one consenting speaker.

## Install (Linux, example)

You need Python 3.9 (which is end-of-life and is not recommended for an internet-facing production service), `git`, FFmpeg on PATH, a C/C++ build environment where required by pip, and adequate RAM/disk. CUDA is optional; install a PyTorch/torchaudio build appropriate for your host. Exact memory and GPU requirements are not established by this project. Large model downloads and substantial CPU/GPU time are expected. CPU and GPU inference are unbenchmarked here.

```sh
# Ubuntu 22.04 example: PyAV 10, an upstream dependency, requires a source build.
sudo apt-get update
sudo apt-get install -y ffmpeg git build-essential pkg-config libavformat-dev libavcodec-dev libavdevice-dev libavutil-dev libavfilter-dev libswscale-dev libswresample-dev
# From this repository root, with Python 3.9 installed:
python3.9 -m venv .venv
. .venv/bin/activate
python -m pip install --upgrade pip setuptools wheel
pip install 'Cython<3'
pip install av==10.0.0 --no-build-isolation
# Install compatible torch + torchaudio for your platform following pytorch.org.
# Example for Linux CPU (check compatibility with your platform):
pip install torch==2.1.2 torchaudio==2.1.2 --index-url https://download.pytorch.org/whl/cpu
# Install the inspected upstream source revisions and API dependencies together.
pip install 'git+https://github.com/myshell-ai/OpenVoice.git@74a1d147b17a8c3092dd5430504bd83ef6c7eb23' 'git+https://github.com/myshell-ai/MeloTTS.git@209145371cff8fc3bd60d7be902ea69cbdb7965a' -r backend/requirements-api.txt httpx
python -m unidic download
python -m nltk.downloader averaged_perceptron_tagger_eng punkt_tab cmudict
pip check
```

These commands were used to install the engine dependencies on a GitHub-hosted Ubuntu 22.04 runner; other environments have not been verified. The upstream repositories have many transitive dependencies, some unpinned; resolve any platform-specific conflicts in an isolated environment, record a tested lockfile, and test before deploying. New PyTorch releases can change checkpoint loading behavior; do not assume they are compatible. MeloTTS and its text-processing dependencies may fetch pretrained assets from their upstream hosts on first use. Pre-download/cache these assets for your chosen languages if your inference host is offline. The upstream VAD implementation downloads and runs code from the `snakers4/silero-vad` GitHub repository through Torch Hub; review that dependency and pre-provision trusted assets before deployment. Reference audio and user text are not intentionally uploaded to model asset hosts by this application, but audit upstream dependencies and network access for your own privacy requirements.

## OpenVoice V2 checkpoints

The V2 archive linked in [upstream usage](https://github.com/myshell-ai/OpenVoice/blob/74a1d147b17a8c3092dd5430504bd83ef6c7eb23/docs/USAGE.md) returned HTTP 404 on 4 December 2026. MyShell's official [Hugging Face repository](https://huggingface.co/myshell-ai/OpenVoiceV2) also supplies the V2 converter and base speaker embeddings. With the environment above active, download them to a private directory:

```sh
python -c "from huggingface_hub import snapshot_download; snapshot_download(repo_id='myshell-ai/OpenVoiceV2', local_dir='checkpoints_v2', allow_patterns=['converter/*', 'base_speakers/ses/*'])"
```

Set `OPENVOICE_CHECKPOINTS` to the absolute path of that `checkpoints_v2` directory. It must contain:

```
checkpoints_v2/converter/config.json
checkpoints_v2/converter/checkpoint.pth
checkpoints_v2/base_speakers/ses/*.pth
```

The official Hugging Face checkpoint files were downloaded on the hosted runner; they are not included in this repository. Real API inference passed on that runner for English, Spanish, French, Chinese, Japanese and Korean; validate quality and performance on your own hardware separately. Verify the origin and integrity of downloaded assets before use; only load checkpoints from trusted sources, since PyTorch checkpoints can contain executable pickle data.

## Optional CPU container

The `backend/Dockerfile` packages the same upstream engines and CPU PyTorch on Debian 12. It was built and its HTTPS health/profile routes exercised in CI; model inference on this image should also be validated on your host. It runs as UID 10001, and the model directory must already contain the checkpoints above. For example, from the repository root:

```sh
docker build -t openvoice-backend ./backend
mkdir -p studio-data
# Allow the container's non-root user to own the private server data directory.
sudo chown 10001:10001 studio-data
sudo chmod 700 studio-data
# Set OPENVOICE_API_TOKEN securely in your shell before starting.
docker run --rm --name openvoice-backend \
  -p 127.0.0.1:8000:8000 \
  -e OPENVOICE_API_TOKEN -e OPENVOICE_DEVICE=cpu \
  -v "$(pwd)/studio-data:/data" \
  -v "$(pwd)/checkpoints_v2:/models:ro" openvoice-backend
```

The container exposes **HTTP only** on the host loopback address in this example. Put a trusted HTTPS reverse proxy in front of it before connecting Android. Docker administrators can inspect container environment variables; protect the host and Docker socket. Pretrained MeloTTS, text-processing and VAD assets can still be downloaded on first use. The image contains an end-of-life Python runtime, so treat it as a personal-use compatibility image, not a hardened public production deployment.

## Run

```sh
cd backend
export OPENVOICE_CHECKPOINTS=/absolute/path/to/checkpoints_v2
export OPENVOICE_DATA=/absolute/path/to/private/studio-data
# Generate and store this secret securely; share it only with your client.
export OPENVOICE_API_TOKEN="$(python -c 'import secrets; print(secrets.token_urlsafe(48))')"
# Optional: OPENVOICE_DEVICE=cpu or cuda:0 (default auto-detects CUDA)
uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1
```

Save the generated token securely before configuring Android. Use a private reverse proxy with a publicly trusted TLS certificate and strong network access controls; Android requires HTTPS and rejects cleartext. `127.0.0.1` is the server's local interface, not an address the phone can use. Configure the phone with the proxy's reachable HTTPS URL. Do not expose Uvicorn directly to the public internet. Do not log authorization headers, text, or audio at the proxy. Put the data directory and system backups on encrypted storage with restricted access; the application restricts the data directory to the server user, but does not provide encryption at rest. Disable or carefully protect backups. Only one server process may use a data directory: the in-process queue and startup recovery are not coordinated across processes.

Every endpoint requires `Authorization: Bearer <token>` (minimum 32 characters). This is a **single shared secret**, not multi-user authentication or per-user isolation. Rotate it by changing the environment and restarting. Add a hard request-body limit (including chunked requests), rate limiting, connection limits, storage quotas, access control and auditing at the proxy for any deployment beyond a trusted personal network. Authorization cannot prove actual voice consent; it is the operator's responsibility.

## API smoke test

To exercise the real API end to end on an installed backend with a recording you have permission to use:

```sh
cd backend
python scripts/real_model_smoke.py --checkpoints /absolute/path/to/checkpoints_v2 --reference /absolute/path/to/authorized-reference.wav --confirm-permission --language EN
```

The script uses a temporary private data directory, invokes the real API and model, validates the generated WAV and removes the test files. Set `--language` to EN, ES, FR, ZH, JP, or KR and optionally supply `--text` to test other inputs. See [API.md](API.md) for curl commands. Create a voice from an authorized recording, submit a job, poll until `completed`, download the resulting WAV, and listen to it. Check each target language. This is a real-model test only after models are installed; the included pytest suite uses a fake engine and cannot verify synthesis quality or model compatibility.

## Operational limitations

- Max reference file size 20 MiB (enforced after multipart parsing; a strict proxy body limit is also required, especially for chunked requests), normalized to mono 16 kHz PCM, 6–60 seconds; rejects very quiet files. This is only basic validation, not a guarantee of speech quality or permission. ffmpeg conversion has a 45-second timeout.
- Jobs run in a single process with a queue limit of 10. Inference can take a long time, especially on CPU, and has no hard timeout. Cancelling a running job suppresses its output but cannot interrupt PyTorch; compute and temporary files persist until the current call finishes. A server restart marks queued/running jobs failed. Client polling ends if the app is closed; the server continues and completed audio appears after refresh.
- Temporary preprocessing files are cleaned on completion and backend startup. Server data is private by directory permissions, not encrypted by the app. Delete operations cannot erase backups, copies shared/exported elsewhere, or guarantee secure disk erasure. Logs may include diagnostic details from upstream libraries. Deleting while cancelled inference is still finishing cannot erase data already held in process memory. Stop clients and wait for outstanding requests before delete-all; a newly arriving upload can create data afterwards.
- Checkpoint presence and import discovery are reported by health; `ok` does not prove that model loading, downstream downloads, or inference will succeed. Models are lazily initialized; cached models for multiple languages increase memory usage.
- This implementation is an initial personal-use foundation, not a hardened production/multi-tenant service. No Android on-device inference is implemented.
