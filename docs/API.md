# API reference

All endpoints use `/api/v1`, require `Authorization: Bearer <OPENVOICE_API_TOKEN>`, and return JSON errors using FastAPI's `detail` field. Run one backend worker. HTTPS must be terminated by a trusted reverse proxy. Dates are UTC ISO-8601; IDs are server-generated opaque identifiers.

| Method | Path | Description |
| --- | --- | --- |
| GET | `/health` | Check checkpoint files, Python package discovery, FFmpeg and whether converter is loaded. Not an inference test. |
| GET | `/models` | Engine names, language codes and speed range. |
| POST | `/voices` | Multipart `name`, `consent=true`, `file`; accepts WAV, MP3, M4A up to 20 MiB and 6–60 seconds. |
| GET | `/voices` | List profiles. |
| GET | `/voices/{id}/audio` | Download normalized reference WAV. |
| PATCH | `/voices/{id}` | JSON `{ "name": "..." }`. |
| DELETE | `/voices/{id}` | Delete profile unless referenced by a queued/running job. |
| POST | `/generate` | JSON `{ "voice_id": "...", "text": "...", "language": "EN", "speed": 1.0 }`. Returns 202 and a job. Text limit 2,000 characters; speed 0.5–2. |
| GET | `/jobs/{id}` | Job state `queued`, `running`, `completed`, `failed`, or `cancelled`, plus `audio_id` when completed. |
| DELETE | `/jobs/{id}` | Cancel queued work or discard running result; inference itself cannot be interrupted. |
| GET | `/audio` | List generated recordings. |
| GET | `/audio/{id}` | Download generated WAV. |
| PATCH | `/audio/{id}` | JSON `{ "name": "..." }`. |
| DELETE | `/audio/{id}` | Delete recording. |
| DELETE | `/data` | Delete all profiles, audio and jobs; returns 409 if a job is queued/running or an upload is being processed. Cancelled inference may still be winding down. |

Example from the server host; use the real HTTPS proxy for remote access. Avoid including the token in shell history or command traces.

```sh
# Set TOKEN in your shell securely and set BASE to your HTTPS origin.
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/health"
curl -H "Authorization: Bearer $TOKEN" -F 'name=My voice' -F 'consent=true' -F 'file=@reference.wav' "$BASE/api/v1/voices"
# Substitute the returned voice ID, then poll the returned job ID.
curl -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"voice_id":"YOUR_VOICE_ID","text":"Hello there.","language":"EN","speed":1.0}' "$BASE/api/v1/generate"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/jobs/YOUR_JOB_ID"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/audio/YOUR_AUDIO_ID" -o ai-generated.wav
```

Typical errors: 401 missing/invalid token; 413 file too large; 415 unsupported file extension; 422 invalid data/audio; 409 conflicting operation; 429 queue full; 503 model/server not configured. Inference failures appear in job status and diagnostics are logged server-side.
