"""Single-owner self-hosted API. Run one uvicorn worker per data directory."""
import hmac
import audioop
import importlib.util
import logging
import os
import shutil
import sqlite3
import subprocess
import tempfile
import threading
import uuid
import wave
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path
from typing import Literal

from fastapi import FastAPI, Depends, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import FileResponse, JSONResponse
from starlette.concurrency import run_in_threadpool
from pydantic import BaseModel, Field
from .engine import LANGUAGES, OpenVoiceEngine

log = logging.getLogger('openvoice')
DATA = Path(os.getenv('OPENVOICE_DATA', 'data')).resolve()
DATA.mkdir(parents=True, exist_ok=True, mode=0o700)
os.chmod(DATA, 0o700)
for folder in ('voices', 'audio', 'tmp'):
    (DATA / folder).mkdir(exist_ok=True, mode=0o700)
CHECKPOINTS = Path(os.getenv('OPENVOICE_CHECKPOINTS', 'checkpoints_v2')).resolve()
engine = OpenVoiceEngine(CHECKPOINTS)
lock = threading.RLock()
active_uploads = 0
executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix='inference')
app = FastAPI(title='OpenVoice Studio API', version='0.1.0', docs_url=None, redoc_url=None, openapi_url=None)
MAX_UPLOAD = 20 * 1024 * 1024

@app.middleware('http')
async def reject_large_declared_requests(request, call_next):
    # Multipart overhead is allowed; enforce a hard body limit at the proxy too,
    # including for chunked requests, before Starlette spools multipart data.
    length = request.headers.get('content-length')
    if length:
        try:
            if int(length) > MAX_UPLOAD + 1024 * 1024:
                return JSONResponse({'detail': 'Request body too large'}, status_code=413)
        except ValueError:
            return JSONResponse({'detail': 'Invalid Content-Length'}, status_code=400)
    return await call_next(request)

def db():
    conn = sqlite3.connect(DATA / 'studio.sqlite3', timeout=30)
    conn.row_factory = sqlite3.Row
    return conn

with db() as c:
    c.executescript('''CREATE TABLE IF NOT EXISTS voices (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at TEXT NOT NULL, duration REAL NOT NULL);
    CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, voice_id TEXT NOT NULL, status TEXT NOT NULL, created_at TEXT NOT NULL, error TEXT, audio_id TEXT);
    CREATE TABLE IF NOT EXISTS audio (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at TEXT NOT NULL, language TEXT NOT NULL, voice_id TEXT NOT NULL);
    UPDATE jobs SET status='failed', error='Server restarted during generation' WHERE status IN ('queued','running');''')
# Clean abandoned upload and generation files after an unclean shutdown.
for p in (DATA / 'tmp').iterdir():
    if p.is_dir(): shutil.rmtree(p, ignore_errors=True)
    else: p.unlink(missing_ok=True)

def auth(authorization: str = Header(default='')):
    token = os.getenv('OPENVOICE_API_TOKEN', '')
    if len(token) < 32:
        raise HTTPException(503, 'Server API token is not configured (minimum 32 characters)')
    if not hmac.compare_digest(authorization, 'Bearer ' + token):
        raise HTTPException(401, 'Invalid bearer token', headers={'WWW-Authenticate': 'Bearer'})

def now(): return datetime.now(timezone.utc).isoformat()
def uid(): return uuid.uuid4().hex

def row_or_404(table, item_id):
    with db() as c:
        r = c.execute(f'SELECT * FROM {table} WHERE id=?', (item_id,)).fetchone()
    if not r: raise HTTPException(404, 'Not found')
    return dict(r)

@app.get('/api/v1/health', dependencies=[Depends(auth)])
def health():
    missing = [name for name in ('torch', 'openvoice', 'melo') if importlib.util.find_spec(name) is None]
    ffmpeg = shutil.which('ffmpeg') is not None
    return {'status': 'ok' if engine.available() and not missing and ffmpeg else 'setup_required', 'checkpoints_available': engine.available(), 'missing_packages': missing, 'ffmpeg_available': ffmpeg, 'converter_loaded': engine.converter is not None}

@app.get('/api/v1/models', dependencies=[Depends(auth)])
def models():
    return {'voice_conversion': 'OpenVoice V2', 'tts': 'MeloTTS', 'languages': LANGUAGES, 'controls': {'speed': {'min': 0.5, 'max': 2.0}}}

@app.post('/api/v1/voices', dependencies=[Depends(auth)], status_code=201)
async def create_voice(name: str = Form(...), consent: bool = Form(...), file: UploadFile = File(...)):
    name = name.strip()
    if not 1 <= len(name) <= 80: raise HTTPException(422, 'Name must be 1–80 characters')
    if not consent: raise HTTPException(422, 'Permission to use this voice is required')
    suffix = Path(file.filename or '').suffix.lower()
    if suffix not in ('.wav', '.mp3', '.m4a'): raise HTTPException(415, 'Use WAV, MP3 or M4A')
    global active_uploads
    with lock:
        active_uploads += 1
    try:
        voice_id = uid()
        with tempfile.TemporaryDirectory(dir=DATA / 'tmp') as tmp:
            src, out = Path(tmp) / ('input' + suffix), Path(tmp) / 'reference.wav'
            size = 0
            try:
                with src.open('wb') as f:
                    while chunk := await file.read(1024 * 1024):
                        size += len(chunk)
                        if size > MAX_UPLOAD: raise HTTPException(413, 'Recording exceeds 20 MB')
                        f.write(chunk)
                if not size: raise HTTPException(422, 'Recording is empty')
                try:
                    result = await run_in_threadpool(subprocess.run, ['ffmpeg', '-nostdin', '-v', 'error', '-protocol_whitelist', 'file,pipe', '-f', {'.wav': 'wav', '.mp3': 'mp3', '.m4a': 'mov'}[suffix], '-i', str(src), '-t', '61', '-ac', '1', '-ar', '16000', '-c:a', 'pcm_s16le', '-y', str(out)], capture_output=True, timeout=45)
                except (FileNotFoundError, subprocess.TimeoutExpired):
                    raise HTTPException(503, 'Audio decoder unavailable or timed out')
                if result.returncode: raise HTTPException(422, 'Could not decode recording')
                with wave.open(str(out), 'rb') as wav:
                    duration = wav.getnframes() / wav.getframerate()
                    rms = audioop.rms(wav.readframes(wav.getnframes()), 2)
                if rms < 50: raise HTTPException(422, 'Recording is silent or too quiet')
                if not 6 <= duration <= 60: raise HTTPException(422, 'Recording must be between 6 and 60 seconds')
                with lock, db() as c:
                    shutil.move(str(out), DATA / 'voices' / (voice_id + '.wav'))
                    c.execute('INSERT INTO voices VALUES (?,?,?,?)', (voice_id, name, now(), duration))
            finally:
                await file.close()
        return row_or_404('voices', voice_id)
    finally:
        with lock:
            active_uploads -= 1

@app.get('/api/v1/voices', dependencies=[Depends(auth)])
def voices():
    with db() as c: return [dict(r) for r in c.execute('SELECT * FROM voices ORDER BY created_at DESC')]

@app.get('/api/v1/voices/{voice_id}/audio', dependencies=[Depends(auth)])
def voice_audio(voice_id: str):
    row_or_404('voices', voice_id)
    return FileResponse(DATA / 'voices' / (voice_id + '.wav'), media_type='audio/wav')

class Rename(BaseModel):
    name: str = Field(min_length=1, max_length=80)

@app.patch('/api/v1/voices/{voice_id}', dependencies=[Depends(auth)])
def rename_voice(voice_id: str, data: Rename):
    if not data.name.strip(): raise HTTPException(422, 'Name cannot be blank')
    with lock, db() as c:
        if not c.execute('UPDATE voices SET name=? WHERE id=?', (data.name.strip(), voice_id)).rowcount: raise HTTPException(404, 'Not found')
    return row_or_404('voices', voice_id)

@app.delete('/api/v1/voices/{voice_id}', dependencies=[Depends(auth)])
def delete_voice(voice_id: str):
    with lock, db() as c:
        if c.execute("SELECT 1 FROM jobs WHERE voice_id=? AND status IN ('queued','running')", (voice_id,)).fetchone(): raise HTTPException(409, 'Voice is in use by a job')
        if not c.execute('DELETE FROM voices WHERE id=?', (voice_id,)).rowcount: raise HTTPException(404, 'Not found')
        (DATA / 'voices' / (voice_id + '.wav')).unlink(missing_ok=True)
    return {'deleted': True}

class Generation(BaseModel):
    voice_id: str = Field(pattern=r'^[a-f0-9]{32}$')
    text: str = Field(min_length=1, max_length=2000)
    language: Literal['EN', 'ES', 'FR', 'ZH', 'JP', 'KR']
    speed: float = Field(default=1, ge=0.5, le=2)

def run_job(job_id, request):
    with lock, db() as c:
        r = c.execute('SELECT status FROM jobs WHERE id=?', (job_id,)).fetchone()
        if not r or r[0] != 'queued': return
        c.execute("UPDATE jobs SET status='running' WHERE id=?", (job_id,))
    audio_id = uid()
    try:
        with tempfile.TemporaryDirectory(dir=DATA / 'tmp') as tmp:
            output = Path(tmp) / 'generated.wav'
            engine.generate(request.text, request.language, request.speed, DATA / 'voices' / (request.voice_id + '.wav'), output)
            with lock, db() as c:
                status = c.execute('SELECT status FROM jobs WHERE id=?', (job_id,)).fetchone()
                if not status or status[0] == 'cancelled': return
                shutil.move(str(output), DATA / 'audio' / (audio_id + '.wav'))
                c.execute('INSERT INTO audio VALUES (?,?,?,?,?)', (audio_id, request.text[:60], now(), request.language, request.voice_id))
                c.execute("UPDATE jobs SET status='completed', audio_id=? WHERE id=?", (audio_id, job_id))
    except Exception:
        log.exception('Inference failed for job %s', job_id)
        with lock, db() as c:
            c.execute("UPDATE jobs SET status='failed', error='Inference failed. Check backend logs and model setup.' WHERE id=? AND status != 'cancelled'", (job_id,))

@app.post('/api/v1/generate', dependencies=[Depends(auth)], status_code=202)
def generate(request: Generation):
    if not request.text.strip(): raise HTTPException(422, 'Text cannot be blank')
    if not engine.available(): raise HTTPException(503, 'Model checkpoints are not installed')
    job_id = uid()
    with lock, db() as c:
        if not c.execute('SELECT 1 FROM voices WHERE id=?', (request.voice_id,)).fetchone(): raise HTTPException(404, 'Voice not found')
        if c.execute("SELECT COUNT(*) FROM jobs WHERE status IN ('queued','running')").fetchone()[0] >= 10: raise HTTPException(429, 'Generation queue is full')
        c.execute('INSERT INTO jobs (id,voice_id,status,created_at) VALUES (?,?,?,?)', (job_id, request.voice_id, 'queued', now()))
    executor.submit(run_job, job_id, request)
    return row_or_404('jobs', job_id)

@app.get('/api/v1/jobs/{job_id}', dependencies=[Depends(auth)])
def job(job_id: str): return row_or_404('jobs', job_id)

@app.delete('/api/v1/jobs/{job_id}', dependencies=[Depends(auth)])
def cancel_job(job_id: str):
    with lock, db() as c:
        r = c.execute('SELECT status FROM jobs WHERE id=?', (job_id,)).fetchone()
        if not r: raise HTTPException(404, 'Not found')
        if r[0] not in ('queued', 'running'): raise HTTPException(409, 'Job already finished')
        c.execute("UPDATE jobs SET status='cancelled' WHERE id=?", (job_id,))
    return {'status': 'cancelled', 'note': 'Running inference cannot be interrupted; its result will be discarded.'}

@app.get('/api/v1/audio', dependencies=[Depends(auth)])
def audio_list():
    with db() as c: return [dict(r) for r in c.execute('SELECT * FROM audio ORDER BY created_at DESC')]

@app.get('/api/v1/audio/{audio_id}', dependencies=[Depends(auth)])
def get_audio(audio_id: str):
    row_or_404('audio', audio_id)
    return FileResponse(DATA / 'audio' / (audio_id + '.wav'), media_type='audio/wav', filename='ai-generated.wav')

@app.patch('/api/v1/audio/{audio_id}', dependencies=[Depends(auth)])
def rename_audio(audio_id: str, data: Rename):
    if not data.name.strip(): raise HTTPException(422, 'Name cannot be blank')
    with lock, db() as c:
        if not c.execute('UPDATE audio SET name=? WHERE id=?', (data.name.strip(), audio_id)).rowcount: raise HTTPException(404, 'Not found')
    return row_or_404('audio', audio_id)

@app.delete('/api/v1/audio/{audio_id}', dependencies=[Depends(auth)])
def delete_audio(audio_id: str):
    with lock, db() as c:
        if not c.execute('DELETE FROM audio WHERE id=?', (audio_id,)).rowcount: raise HTTPException(404, 'Not found')
        (DATA / 'audio' / (audio_id + '.wav')).unlink(missing_ok=True)
    return {'deleted': True}

@app.delete('/api/v1/data', dependencies=[Depends(auth)])
def delete_all():
    with lock, db() as c:
        if active_uploads: raise HTTPException(409, 'Wait for active uploads to finish')
        # Cancel queued jobs; do not delete records until their worker has observed cancellation.
        if c.execute("SELECT 1 FROM jobs WHERE status IN ('queued','running')").fetchone(): raise HTTPException(409, 'Wait for jobs to finish')
        for table in ('audio', 'voices', 'jobs'): c.execute('DELETE FROM ' + table)
        for folder in ('audio','voices'):
            for p in (DATA / folder).glob('*.wav'): p.unlink(missing_ok=True)
    return {'deleted': True}
