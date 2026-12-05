"""Exercise the shipped APK against a real HTTPS API on an Android emulator.

The API-only workflow uses a synthetic tone as its reference and does not
simulate AI generation. The real-model workflow uses upstream demo audio and
continues with genuine inference in android_real_generation.py.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

BASE_URL = 'https://10.0.2.2:8443'
TOKEN = Path(sys.argv[1]).read_text().strip()
last_xml = ''

def adb(*args):
    return subprocess.run(['adb', *args], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True).stdout

def hierarchy():
    global last_xml
    adb('shell', 'uiautomator', 'dump', '/sdcard/window.xml')
    last_xml = adb('exec-out', 'cat', '/sdcard/window.xml')
    return ET.fromstring(last_xml)

def find(label, timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = hierarchy()
        nodes = [n for n in root.iter('node') if label in (n.get('text'), n.get('content-desc'))]
        if nodes:
            return next((n for n in nodes if n.get('clickable') == 'true'), nodes[0])
        time.sleep(1)
    raise AssertionError('UI element not found: ' + label)

def tap(node):
    bounds = node.get('bounds', '')
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', bounds)
    if not match:
        raise AssertionError('Missing bounds: ' + bounds)
    x1, y1, x2, y2 = map(int, match.groups())
    adb('shell', 'input', 'tap', str((x1+x2)//2), str((y1+y2)//2))

def click(label, timeout=30): tap(find(label, timeout))

def find_scroll(label):
    for direction in (swipe_up, swipe_down):
        for _ in range(5):
            try:
                return find(label, timeout=3)
            except AssertionError:
                direction()
    return find(label, timeout=5)

def wait_for_editor(timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        inputs = [n for n in hierarchy().iter('node') if n.get('class') == 'android.widget.EditText']
        if inputs: return inputs[0]
        time.sleep(1)
    raise AssertionError('Rename editor not found')

def text(value): adb('shell', 'input', 'text', value)

def screen_size():
    result = adb('shell', 'wm', 'size')
    match = re.findall(r'(\d+)x(\d+)', result)
    if not match: raise AssertionError('Could not determine emulator screen size')
    return tuple(map(int, match[-1]))

def swipe_up():
    width, height = screen_size()
    adb('shell', 'input', 'swipe', str(int(width * .9)), str(int(height * .78)), str(int(width * .9)), str(int(height * .3)), '500')

def swipe_down():
    width, height = screen_size()
    adb('shell', 'input', 'swipe', str(int(width * .9)), str(int(height * .3)), str(int(width * .9)), str(int(height * .78)), '500')

def main():
    try:
        adb('shell', 'am', 'start', '-W', '-n', 'com.openvoice.studio/.MainActivity')
        click('Settings')
        tap(find('HTTPS backend URL')); text(BASE_URL)
        tap(find('API token')); text(TOKEN)
        adb('shell', 'input', 'keyevent', '4')  # dismiss keyboard
        click('Save & connect')
        click('Library')
        find('CI reference', timeout=60)
        click('Play')
        # Player is near the bottom of the scrollable screen.
        swipe_up()
        find('NOW PLAYING', timeout=60)
        click('More')
        click('Delete')
        click('Delete')  # confirmation
        find('Nothing here yet.', timeout=60)

        # Import a synthetic tone through the system document picker. The test
        # asserts consent because this is test-generated audio, not a voice.
        click('Studio')
        click('● Record')
        time.sleep(3)
        click('■ Stop')
        find('Preview', timeout=30)
        tap(find('Voice name')); text('CIimported')
        adb('shell', 'input', 'keyevent', '4')
        click('Import')
        try:
            click('test-reference.wav', timeout=8)
        except AssertionError:
            click('Show roots', timeout=10)
            click('Downloads', timeout=10)
            click('test-reference.wav', timeout=15)
        find('Preview', timeout=30)
        root = hierarchy()
        checkboxes = [n for n in root.iter('node') if n.get('class') == 'android.widget.CheckBox']
        if not checkboxes:
            raise AssertionError('Consent checkbox is not visible')
        tap(checkboxes[-1])
        tap(find_scroll('Save voice profile'))
        find('Voice saved', timeout=90)
        click('Library')
        find('CIimported', timeout=60)
        click('Studio')
        find_scroll('What should your voice say?')
        find_scroll('Generate speech  ✦')
        if os.getenv('OPENVOICE_REAL_TEST') != '1':
            click('History')
            find('CI fixture', timeout=60)
            click('Play')
            swipe_up(); find('NOW PLAYING', timeout=60)
            swipe_down(); click('More'); click('Export')
            click('SAVE', timeout=30)
            find('Audio exported', timeout=60)
            click('More'); click('Share')
            find('Share AI-generated audio', timeout=30)
            adb('shell', 'input', 'keyevent', '4')
            click('More'); click('Rename')
            tap(wait_for_editor()); adb('shell', 'input', 'keyevent', '123', *(['67'] * len('CI fixture')))
            text('CIrenamed'); click('Save')
            find('CIrenamed', timeout=60)
            click('More'); click('Delete'); click('Delete')
            find('Nothing here yet.', timeout=60)
        print('HTTPS profiles, recording, SAF import and consent passed; fixture history controls exercised when enabled.')
    except Exception:
        # Avoid printing potentially sensitive URL/token fields in CI output.
        labels = []
        try:
            for node in ET.fromstring(last_xml).iter('node'):
                value = node.get('content-desc') or node.get('text') or ''
                if value and TOKEN not in value and BASE_URL not in value:
                    labels.append(value)
        except ET.ParseError:
            pass
        print('Emulator screen:', adb('shell', 'wm', 'size').strip())
        print('Visible UI labels:', labels)
        raise

if __name__ == '__main__': main()
