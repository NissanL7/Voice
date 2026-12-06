#!/usr/bin/env bash
set -euo pipefail
pkg=com.openvoice.offline
dir="/data/data/$pkg/files/qwen-models"
adb root >/dev/null
adb wait-for-device
adb shell mkdir -p "$dir"
for model in /tmp/qwen-models/*.gguf; do adb push "$model" "$dir/$(basename "$model")"; done
owner=$(adb shell stat -c '%u:%g' "/data/data/$pkg/files" | tr -d '\r')
adb shell chown -R "$owner" "$dir"
