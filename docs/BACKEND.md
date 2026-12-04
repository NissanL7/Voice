# Backend and model setup

## Upstream analysis

Reviewed OpenVoice at commit `74a1d147b17a8c3092dd5430504bd83ef6c7eb23`, including `README.md`, `docs/USAGE.md`, `requirements.txt`, `openvoice/se_extractor.py`, and `demo_part3.ipynb`; MeloTTS at `209145371cff8fc3bd60d7be902ea69cbdb7965a` (`melo/api.py` and requirements). OpenVoice's guide recommends Python 3.9. The V2 notebook initializes `ToneColorConverter` with `converter/config.json` and `checkpoint.pth`, extracts a target speaker embedding with `se_extractor.get_se(..., vad=True)`, initializes MeloTTS `TTS(language, device)`, calls `tts_to_file` with a speaker ID and speed, loads the corresponding `base_speakers/ses/<speaker>.pth`, and invokes `convert` with source and target embeddings. `backend/app/engine.py` follows that sequence and retains the converter and language models in memory. It uses EN-US for English when available, otherwise the first upstream speaker. No emotion, accent, rhythm, or pronunciation widgets are exposed because this implementation does not wire them to validated controls.

Upstream supports EN, ES, FR, ZH, JP and KR. Actual model availability and quality on your hardware must be verified; Hindi is not supported here. Upstream's VAD can reject a short or mostly silent reference even if it meets the API duration check. Use 10–30 seconds of clean speech from one consenting speaker.

## Install (Linux, example)

You need Python 3.9, `git`, FFmpeg on PATH, a C/C++ build environment where required by pip, and adequate RAM/disk. CUDA is optional; install a PyTorch/torchaudio build appropriate for your host. Exact memory and GPU requirements are not established by this project. Large model downloads and substantial CPU/GPU time are expected. CPU and GPU inference are unbenchmarked here.

```sh
# From this repository root, with Python 3.9 installed:
python3.9 -m venv .venv
. .venv/bin/activate
python -m pip install --upgrade pip setuptools wheel
# Install compatible torch + torchaudio for your platform following pytorch.org.
# Example for Linux CPU (check compatibility with your platform):
pip install torch==2.1.2 torchaudio==2.1.2 --index-url https://download.pytorch.org/whl/cpu
# Install the inspected upstream source revisions, then the API dependencies.
pip install 'git+https://github.com/myshell-ai/OpenVoice.git@74a1d147b17a8c3092dd5430504bd83ef6c7eb23'
pip install 'git+https://github.com/myshell-ai/MeloTTS.git@209145371cff8fc3bd60d7be902ea69cbdb7965a'
python -m unidic download
pip install -r backend/requirements-api.txt
pip check
```

These commands reflect upstream documentation, but the complete dependency set has **not** been installed or verified in this sandbox. The upstream repositories have many transitive dependencies, some unpinned; resolve any platform-specific conflicts in an isolated environment, record a tested lockfile, and test before deploying. New PyTorch releases can change checkpoint loading behavior; do not assume they are compatible. MeloTTS and its text-processing dependencies may fetch pretrained assets from their upstream hosts on first use. Pre-download/cache these assets for your chosen languages if your inference host is offline. The VAD implementation may also need its upstream model assets. Reference audio and user text are not intentionally uploaded to model asset hosts by this application, but audit upstream dependencies and network access for your own privacy requirements.

## OpenVoice V2 checkpoints

Download the official V2 archive from the link in [upstream usage](https://github.com/myshell-ai/OpenVoice/blob/74a1d147b17a8c3092dd5430504bd83ef6c7eb23/docs/USAGE.md) and extract it to a private location. Set `OPENVOICE_CHECKPOINTS` to the extracted `checkpoints_v2` directory. It must contain:

```
checkpoints_v2/converter/config.json
checkpoints_v2/converter/checkpoint.pth
checkpoints_v2/base_speakers/ses/*.pth
```

Checkpoint archive download and actual model loading were not possible in the current sandbox. Verify the origin and integrity of downloaded assets before use; only load checkpoints from trusted sources, since PyTorch checkpoints can contain executable pickle data.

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

See [API.md](API.md) for curl commands. Create a voice from an authorized recording, submit a job, poll until `completed`, download the resulting WAV, and listen to it. Check each target language. This is a real-model test only after models are installed; the included pytest suite uses a fake engine and cannot verify synthesis quality or model compatibility.

## Operational limitations

- Max reference file size 20 MiB (enforced after multipart parsing; a strict proxy body limit is also required, especially for chunked requests), normalized to mono 16 kHz PCM, 6–60 seconds; rejects very quiet files. This is only basic validation, not a guarantee of speech quality or permission. ffmpeg conversion has a 45-second timeout.
- Jobs run in a single process with a queue limit of 10. Inference can take a long time, especially on CPU, and has no hard timeout. Cancelling a running job suppresses its output but cannot interrupt PyTorch; compute and temporary files persist until the current call finishes. A server restart marks queued/running jobs failed. Client polling ends if the app is closed; the server continues and completed audio appears after refresh.
- Temporary preprocessing files are cleaned on completion and backend startup. Server data is private by directory permissions, not encrypted by the app. Delete operations cannot erase backups, copies shared/exported elsewhere, or guarantee secure disk erasure. Logs may include diagnostic details from upstream libraries. Deleting while cancelled inference is still finishing cannot erase data already held in process memory. Stop clients and wait for outstanding requests before delete-all; a newly arriving upload can create data afterwards.
- Checkpoint presence and import discovery are reported by health; `ok` does not prove that model loading, downstream downloads, or inference will succeed. Models are lazily initialized; cached models for multiple languages increase memory usage.
- This implementation is an initial personal-use foundation, not a hardened production/multi-tenant service. No Android on-device inference is implemented.
