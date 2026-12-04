"""API tests use a fake engine/decoder. They do NOT test real ML inference."""
import io
import os
import struct
import time
import wave
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace

os.environ['OPENVOICE_API_TOKEN'] = 'x' * 40
os.environ['OPENVOICE_DATA'] = __import__('tempfile').mkdtemp(prefix='openvoice-tests-')
from fastapi.testclient import TestClient
from app import main

client = TestClient(main.app)
headers = {'Authorization': 'Bearer ' + 'x' * 40}

def wav_bytes(silent=False):
    buf = io.BytesIO()
    with wave.open(buf, 'wb') as f:
        f.setnchannels(1); f.setsampwidth(2); f.setframerate(16000)
        f.writeframes(struct.pack('<h', 0 if silent else 1200) * 16000 * 8)
    return buf.getvalue()

def create_voice():
    return client.post('/api/v1/voices', headers=headers, data={'name':'My voice', 'consent':'true'}, files={'file':('voice.wav', wav_bytes(), 'audio/wav')})

def test_auth_and_setup():
    assert client.get('/api/v1/health').status_code == 401
    assert client.get('/api/v1/models', headers=headers).json()['languages']['JP'] == 'Japanese'
    assert client.post('/api/v1/generate', headers=headers, json={'voice_id':'a'*32, 'text':'Hi', 'language':'HI'}).status_code == 422
    assert client.post('/api/v1/generate', headers=headers, json={'voice_id':'a'*32, 'text':'Hi', 'language':'EN', 'speed':3}).status_code == 422

def test_voice_consent_and_validation(monkeypatch):
    assert client.post('/api/v1/voices', headers=headers, data={'name':'Test', 'consent':'false'}, files={'file':('test.wav', wav_bytes(), 'audio/wav')}).status_code == 422
    assert client.post('/api/v1/voices', headers=headers, data={'name':'Test', 'consent':'true'}, files={'file':('test.exe', b'bad', 'application/octet-stream')}).status_code == 415
    def decode(cmd, **kw):
        Path(cmd[-1]).write_bytes(wav_bytes()); return SimpleNamespace(returncode=0)
    monkeypatch.setattr(main.subprocess, 'run', decode)
    voice = create_voice(); assert voice.status_code == 201, voice.text
    vid = voice.json()['id']
    assert client.get('/api/v1/voices/' + vid + '/audio', headers=headers).status_code == 200
    assert client.patch('/api/v1/voices/' + vid, headers=headers, json={'name':'Renamed'}).json()['name'] == 'Renamed'
    assert client.delete('/api/v1/voices/' + vid, headers=headers).status_code == 200
    assert client.get('/api/v1/voices/' + vid + '/audio', headers=headers).status_code == 404
    assert list((main.DATA / 'tmp').iterdir()) == []

def test_job_and_deletion(monkeypatch):
    def decode(cmd, **kw):
        Path(cmd[-1]).write_bytes(wav_bytes()); return SimpleNamespace(returncode=0)
    monkeypatch.setattr(main.subprocess, 'run', decode)
    monkeypatch.setattr(main.engine, 'available', lambda: True)
    def fake_generation(text, language, speed, reference, output):
        assert reference.exists() and text == 'Hello'
        output.write_bytes(wav_bytes())
    monkeypatch.setattr(main.engine, 'generate', fake_generation)
    vid = create_voice().json()['id']
    result = client.post('/api/v1/generate', headers=headers, json={'voice_id':vid, 'text':'Hello', 'language':'EN', 'speed':1.2})
    assert result.status_code == 202, result.text
    jid = result.json()['id']
    for _ in range(100):
        job = client.get('/api/v1/jobs/' + jid, headers=headers).json()
        if job['status'] in ('completed', 'failed'): break
        time.sleep(.01)
    assert job['status'] == 'completed', job
    aid = job['audio_id']
    assert client.get('/api/v1/audio/' + aid, headers=headers).content == wav_bytes()
    assert client.patch('/api/v1/audio/' + aid, headers=headers, json={'name':'New name'}).json()['name'] == 'New name'
    assert client.delete('/api/v1/data', headers=headers).status_code == 200
    assert client.get('/api/v1/audio/' + aid, headers=headers).status_code == 404
    assert not list((main.DATA / 'audio').iterdir())
    assert not list((main.DATA / 'voices').iterdir())

def test_cancel_running_discards_audio(monkeypatch):
    import threading
    started, release, finished = threading.Event(), threading.Event(), threading.Event()
    monkeypatch.setattr(main.subprocess, 'run', lambda cmd, **kw: (Path(cmd[-1]).write_bytes(wav_bytes()), SimpleNamespace(returncode=0))[1])
    monkeypatch.setattr(main.engine, 'available', lambda: True)
    def slow_generation(text, language, speed, reference, output):
        started.set(); release.wait(5); output.write_bytes(wav_bytes()); finished.set()
    monkeypatch.setattr(main.engine, 'generate', slow_generation)
    vid = create_voice().json()['id']
    job = client.post('/api/v1/generate', headers=headers, json={'voice_id':vid,'text':'Hello','language':'EN'}).json()
    assert started.wait(2)
    assert client.delete('/api/v1/voices/' + vid, headers=headers).status_code == 409
    assert client.delete('/api/v1/jobs/' + job['id'], headers=headers).json()['status'] == 'cancelled'
    release.set(); assert finished.wait(2)
    # Wait for worker to complete its post-inference cleanup.
    main.executor.submit(lambda: None).result(timeout=2)
    assert client.get('/api/v1/jobs/' + job['id'], headers=headers).json()['status'] == 'cancelled'
    assert client.get('/api/v1/audio', headers=headers).json() == []
    assert client.delete('/api/v1/data', headers=headers).status_code == 200

def test_real_ffmpeg_formats_if_installed(tmp_path):
    """Exercises the real decoder, not the ML pipeline."""
    import math
    import shutil
    import subprocess
    import pytest
    if not shutil.which('ffmpeg'): pytest.skip('ffmpeg not installed')
    source = tmp_path / 'source.wav'
    with wave.open(str(source), 'wb') as f:
        f.setnchannels(1); f.setsampwidth(2); f.setframerate(16000)
        f.writeframes(b''.join(struct.pack('<h', int(6000 * math.sin(2 * math.pi * 440 * i / 16000))) for i in range(8 * 16000)))
    for ext, codec in [('wav', None), ('mp3', 'libmp3lame'), ('m4a', 'aac')]:
        path = source if codec is None else tmp_path / ('source.' + ext)
        if codec:
            result = subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', str(source), '-c:a', codec, str(path)], capture_output=True)
            if result.returncode: pytest.skip(f'FFmpeg lacks {codec} encoder')
        with path.open('rb') as f:
            r = client.post('/api/v1/voices', headers=headers, data={'name':'Decoder test', 'consent':'true'}, files={'file':('sample.' + ext, f, 'application/octet-stream')})
        assert r.status_code == 201, r.text
        assert abs(r.json()['duration'] - 8) < .1
    assert client.delete('/api/v1/data', headers=headers).status_code == 200

def test_declared_large_request_and_silence(monkeypatch):
    large = client.post('/api/v1/voices', headers={**headers, 'content-length': str(main.MAX_UPLOAD + 1024 * 1024 + 1)}, content=b'')
    assert large.status_code == 413
    def decode(cmd, **kw):
        Path(cmd[-1]).write_bytes(wav_bytes(silent=True)); return SimpleNamespace(returncode=0)
    monkeypatch.setattr(main.subprocess, 'run', decode)
    response = create_voice()
    assert response.status_code == 422 and 'quiet' in response.json()['detail']
    assert list((main.DATA / 'tmp').iterdir()) == []
