"""Exercise actual offline model inference on an x86_64 Android emulator."""
import re
import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = 'com.openvoice.offline'
def adb(*args):
    return subprocess.run(['adb', *map(str,args)], text=True, check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout

def labels():
    adb('shell', 'uiautomator', 'dump', '/sdcard/window.xml')
    return ET.fromstring(adb('shell', 'cat', '/sdcard/window.xml'))

def find(text, timeout=60):
    until = time.monotonic() + timeout
    found=[]
    while time.monotonic() < until:
        root=labels()
        found = [n.get('text','') for n in root.iter('node') if n.get('text')]
        for node in root.iter('node'):
            if node.get('text', '').casefold() == text.casefold(): return node
        time.sleep(1)
    raise AssertionError(f'Not found: {text}; screen: {found}')

def tap(node):
    x1,y1,x2,y2=map(int,re.findall(r'\d+',node.get('bounds')))
    adb('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2))

def scroll(): adb('shell','input','swipe','300','500','300','200','500')
def scroll_top():
    for _ in range(18): adb('shell','input','swipe','300','200','300','520','400')

def find_scroll(text):
    for _ in range(18):
        try: return find(text, timeout=2)
        except AssertionError: scroll()
    return find(text, timeout=10)

def main():
    apk='android/offline/build/outputs/apk/debug/offline-debug.apk'
    adb('install','-r',apk)
    adb('shell','am','start','-n',PKG+'/.MainActivity')
    find('OpenVoice Offline')
    # Exercise the app's download on request; otherwise provision verified release
    # files in CI to keep the core inference test independent of network access.
    if os.getenv('OFFLINE_TEST_DOWNLOAD') == '1':
        find('Error: Models not installed. Tap Download / verify models.')
        tap(find('Download / verify models'))
        deadline = time.monotonic() + 1200
        while time.monotonic() < deadline:
            visible = [n.get('text','') for n in labels().iter('node')]
            if 'Models installed and verified. Choose a reference WAV.' in visible: break
            errors = [s for s in visible if s.startswith('Error:')]
            if errors: raise AssertionError(errors[0])
            time.sleep(5)
        else: raise AssertionError('In-app model download timed out')
    adb('root'); adb('wait-for-device')
    if os.getenv('OFFLINE_TEST_DOWNLOAD') != '1':
        adb('shell','mkdir','-p',f'/data/data/{PKG}/files/models')
        for name in ('bert10.onnx','converter.onnx','melo.onnx','ref_enc.onnx'):
            adb('push', str(Path('/tmp/offline-models')/name), f'/data/data/{PKG}/files/models/{name}')
    adb('push','ci/offline_reference.wav',f'/data/data/{PKG}/files/reference.wav')
    owner=adb('shell','stat','-c','%u:%g',f'/data/data/{PKG}/files').strip()
    adb('shell','chown','-R',owner,f'/data/data/{PKG}/files')
    adb('shell','am','force-stop',PKG)
    adb('shell','am','start','-n',PKG+'/.MainActivity')
    find('Ready. Choose a reference WAV and enter English text.',timeout=120)
    scroll(); tap(find_scroll('I own this voice or have explicit permission to use it.'))
    field=find_scroll('Enter text (up to 1,000 words)')
    print('Editor bounds:', field.get('bounds'))
    tap(field)
    word_count = int(os.getenv('OFFLINE_TEST_WORDS', '2'))
    if word_count == 2:
        adb('shell','input','text','Hello%sworld.')
    else:
        # Send bounded batches: Android's input utility can lose focus when
        # thousands of key events are injected in a single burst.
        for start in range(0, word_count, 40):
            batch = min(40, word_count - start)
            phrase = '%s'.join(['go'] * batch)
            if start + batch < word_count: phrase += '%s'
            adb('shell','input','text',phrase)
            time.sleep(.15)
            focus = adb('shell', 'dumpsys', 'window')
            if 'mCurrentFocus' in focus and 'com.android.quicksearchbox' in next((x for x in focus.splitlines() if 'mCurrentFocus' in x), ''):
                raise AssertionError(f'Editor lost focus after {start + batch} words')
    adb('shell','input','keyevent','4')
    if word_count != 2:
        scroll()
        find_scroll(f'{word_count} / 1,000 words • maximum 12,000 characters')
    scroll(); tap(find_scroll('Generate on phone'))
    scroll_top()
    deadline = time.monotonic() + (1800 if word_count > 2 else 900)
    while time.monotonic() < deadline:
        visible = [n.get('text','') for n in labels().iter('node')]
        if 'Finished. Play or export your AI-generated audio.' in visible: break
        errors = [s for s in visible if s.startswith('Error:')]
        if errors: raise AssertionError(errors[0])
        time.sleep(4)
    else: raise AssertionError('Offline generation timed out')
    scroll(); scroll(); tap(find_scroll('Play last output'))
    scroll_top(); find('Playing generated audio.')
    out='/data/data/'+PKG+'/files/generated.wav'
    adb('pull',out,'/tmp/offline-generated.wav')
    data=Path('/tmp/offline-generated.wav').read_bytes()
    assert data.startswith(b'RIFF') and len(data) > (1_000_000 if word_count > 2 else 1000), 'Invalid or unexpectedly short output WAV'
    print('SUCCESS: actual offline English inference generated and played a WAV on the emulator, bytes:',len(data))

if __name__ == '__main__':
    try: main()
    except Exception as e:
        try:
            nodes=[n.get('text','') for n in labels().iter('node') if n.get('text')]
            print('Visible:', nodes)
            print('UI nodes:', [(n.get('class'), n.get('package'), n.get('bounds'), (n.get('text') or '')[:60], n.get('scrollable')) for n in labels().iter('node')])
            print('\n'.join(line for line in adb('logcat','-d','-t','500').splitlines() if 'FATAL EXCEPTION' in line or 'Fatal signal' in line or 'openvoice' in line.lower())[-8000:])
        except Exception as log_error: print('Diagnostics:',log_error)
        raise
