"""Drive the shipped APK through real model generation on a CI emulator."""
import json
import os
import ssl
import sqlite3
import time
import urllib.request
from pathlib import Path
import android_https_integration as ui

cert = Path(os.environ['RUNNER_TEMP']) / 'server-cert.pem'
context = ssl.create_default_context(cafile=str(cert))

def api(path):
    request = urllib.request.Request('https://127.0.0.1:8443/api/v1/' + path,
                                     headers={'Authorization': 'Bearer ' + ui.TOKEN})
    with urllib.request.urlopen(request, context=context, timeout=10) as response:
        return response.read()

def main():
    # Tests HTTPS, voice preview, deletion, SAF import, consent and upload first.
    ui.main()
    ui.click('Studio')
    ui.tap(ui.find_scroll('What should your voice say?'))
    ui.text('Hello%sOpenVoice')
    ui.adb('shell', 'input', 'keyevent', '4')
    ui.tap(ui.find_scroll('Generate speech  ✦'))

    deadline = time.monotonic() + 600
    while time.monotonic() < deadline:
        audio = json.loads(api('audio'))
        if audio:
            break
        with sqlite3.connect(Path(os.environ['RUNNER_TEMP']) / 'data' / 'studio.sqlite3') as db:
            job = db.execute('SELECT status, error FROM jobs ORDER BY created_at DESC LIMIT 1').fetchone()
        if job and job[0] in ('failed', 'cancelled'):
            raise AssertionError('Real generation job failed: ' + str(job))
        time.sleep(3)
    else:
        raise AssertionError('Android-initiated real generation did not complete')
    if audio[0]['name'] != 'Hello OpenVoice':
        raise AssertionError('Unexpected generated audio metadata')
    data = api('audio/' + audio[0]['id'])
    if len(data) < 1000 or not data.startswith(b'RIFF'):
        raise AssertionError('Generated audio is not a valid WAV')

    ui.click('History')
    ui.find('Hello OpenVoice', timeout=60)
    ui.click('Play')
    ui.swipe_up()
    ui.find('NOW PLAYING', timeout=60)
    print('Android initiated real OpenVoice V2 generation and played the downloaded WAV.')

if __name__ == '__main__':
    main()
