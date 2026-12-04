"""End-to-end smoke test against real installed OpenVoice V2 and MeloTTS.

Run from backend/ with --reference pointing to audio you have permission to use.
This creates a temporary private API store, exercises the same API as Android,
validates the resulting WAV, and deletes all test data on exit.
"""
import argparse
import os
from pathlib import Path
import secrets
import sys
import tempfile
import time
import wave


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--reference', type=Path, required=True)
    parser.add_argument('--checkpoints', type=Path, required=True)
    parser.add_argument('--confirm-permission', action='store_true')
    parser.add_argument('--timeout', type=int, default=1200)
    parser.add_argument('--language', choices=['EN', 'ES', 'FR', 'ZH', 'JP', 'KR'], default='EN')
    parser.add_argument('--text', help='Override the built-in short test sentence')
    args = parser.parse_args()
    if not args.confirm_permission:
        parser.error('Confirm you have permission to use the reference with --confirm-permission')
    reference = args.reference.resolve(strict=True)
    checkpoints = args.checkpoints.resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix='openvoice-smoke-') as data:
        os.environ['OPENVOICE_DATA'] = data
        os.environ['OPENVOICE_CHECKPOINTS'] = str(checkpoints)
        os.environ['OPENVOICE_API_TOKEN'] = secrets.token_urlsafe(48)
        os.environ.setdefault('OPENVOICE_DEVICE', 'cpu')
        sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
        samples = {'EN': 'This is an OpenVoice voice generation test.', 'ES': 'Esta es una prueba de generación de voz.', 'FR': 'Ceci est un test de génération vocale.', 'ZH': '这是一个语音生成测试。', 'JP': 'これは音声生成のテストです。', 'KR': '이것은 음성 생성 테스트입니다.'}
        from fastapi.testclient import TestClient
        from app.main import app
        auth = {'Authorization': 'Bearer ' + os.environ['OPENVOICE_API_TOKEN']}
        with TestClient(app) as client:
            health = client.get('/api/v1/health', headers=auth)
            health.raise_for_status()
            if health.json()['status'] != 'ok':
                raise RuntimeError('Backend is not ready: ' + str(health.json()))
            with reference.open('rb') as f:
                response = client.post('/api/v1/voices', headers=auth,
                                       data={'name': 'Smoke test', 'consent': 'true'},
                                       files={'file': (reference.name, f, 'application/octet-stream')})
            response.raise_for_status()
            voice = response.json()['id']
            response = client.post('/api/v1/generate', headers=auth, json={
                'voice_id': voice, 'text': args.text or samples[args.language],
                'language': args.language, 'speed': 1.0,
            })
            response.raise_for_status()
            job_id = response.json()['id']
            deadline = time.monotonic() + args.timeout
            while time.monotonic() < deadline:
                job = client.get('/api/v1/jobs/' + job_id, headers=auth).json()
                if job['status'] == 'completed':
                    audio = client.get('/api/v1/audio/' + job['audio_id'], headers=auth)
                    audio.raise_for_status()
                    output = Path(data) / 'result.wav'
                    output.write_bytes(audio.content)
                    with wave.open(str(output), 'rb') as wav:
                        duration = wav.getnframes() / wav.getframerate()
                        if duration < 0.2:
                            raise RuntimeError('Generated audio is unexpectedly short')
                    print(f'Real OpenVoice V2 + MeloTTS {args.language} pipeline completed: {duration:.2f}s WAV')
                    return
                if job['status'] in ('failed', 'cancelled'):
                    raise RuntimeError('Generation failed: ' + str(job))
                time.sleep(3)
            raise TimeoutError('Generation did not finish before the smoke test timeout')

if __name__ == '__main__':
    main()
