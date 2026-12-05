#!/usr/bin/env bash
set -Eeuo pipefail
exec > >(tee /tmp/android-integration.log) 2>&1
trap 'status=$?; python3 -c "from pathlib import Path; s=Path(\"/tmp/android-integration.log\").read_text(errors=\"replace\")[-3000:]; print(\"::error::\"+s.replace(\"%\",\"%25\").replace(\"\\r\",\"%0D\").replace(\"\\n\",\"%0A\"))"; exit "$status"' ERR

# API 28 userdebug emulator: install an ephemeral CA in the emulator system
# trust store. This does not alter the app or its HTTPS enforcement.
adb root
adb wait-for-device
adb remount
hash=$(openssl x509 -in "$RUNNER_TEMP/server-cert.pem" -subject_hash_old -noout)
adb push "$RUNNER_TEMP/server-cert.pem" "/system/etc/security/cacerts/$hash.0"
adb shell chmod 644 "/system/etc/security/cacerts/$hash.0"
adb reboot
adb wait-for-device
for i in $(seq 1 120); do
  if [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; then break; fi
  sleep 2
done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]
adb install deliverables/OpenVoice-Studio-debug.apk
adb shell pm grant com.openvoice.studio android.permission.RECORD_AUDIO
adb push "$RUNNER_TEMP/reference.wav" /sdcard/Download/test-reference.wav
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/test-reference.wav >/dev/null
if [ "${OPENVOICE_REAL_TEST:-0}" = 1 ]; then
  python3 ci/android_real_generation.py "$RUNNER_TEMP/token"
else
  python3 ci/android_https_integration.py "$RUNNER_TEMP/token"
fi
