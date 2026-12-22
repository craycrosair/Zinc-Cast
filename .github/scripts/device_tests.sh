#!/usr/bin/env bash
# Boots a throwaway emulator, installs the debug app and runs the given instrumentation classes.
# Exits non-zero unless every test passed.
set -euo pipefail
classes="$1"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
work="$(mktemp -d)"
export ANDROID_AVD_HOME="$work/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb="$ANDROID_HOME/platform-tools/adb"
apks="$root/android/app/build/outputs/apk"

echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n ci -d pixel_6 -k "$IMAGE" >/dev/null
"$ANDROID_HOME/emulator/emulator" -avd ci -no-window -no-audio -no-boot-anim -no-snapshot -camera-back none \
    -gpu "${GPU:-swiftshader_indirect}" -memory 4096 >"$work/emulator.log" 2>&1 &
emulator=$!
finish() {
    code=$?
    if [ "$code" -ne 0 ]; then
        echo "--- emulator still running: $(kill -0 "$emulator" 2>/dev/null && echo yes || echo no)"
        echo "--- emulator log"; tail -25 "$work/emulator.log"
        echo "--- crashes"; timeout 20 "$adb" logcat -d -b crash | tail -60 || true
        echo "--- last device log lines"; tail -60 "$work/logcat.log" 2>/dev/null || true
    fi
    kill "$emulator" 2>/dev/null || true
}
trap finish EXIT

timeout 60 "$adb" wait-for-device
timeout 300 "$adb" shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
"$adb" shell settings put global window_animation_scale 0
"$adb" shell settings put global transition_animation_scale 0
"$adb" shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
"$adb" shell settings put secure immersive_mode_confirmations confirmed
"$adb" shell wm dismiss-keyguard
echo "Android $("$adb" shell getprop ro.build.version.release), WebView $("$adb" shell dumpsys package com.google.android.webview | grep -m1 versionName | tr -d ' ')"
echo "Navigation mode (2 = gestures): $("$adb" shell settings get secure navigation_mode)"

"$adb" install -r "$apks/debug/app-debug.apk"
"$adb" install -r "$apks/androidTest/debug/app-debug-androidTest.apk"
"$adb" logcat -c
"$adb" logcat '*:W' ZincPlayback:I >"$work/logcat.log" 2>&1 &
"$adb" shell am instrument -w -r -e class "$classes" \
    com.zinccast.app.debug.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$work/out"
grep -q '^OK (' "$work/out"
