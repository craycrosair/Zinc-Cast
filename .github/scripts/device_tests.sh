#!/usr/bin/env bash
# Boots a throwaway emulator, installs the debug app and runs instrumentation classes (comma-separated).
# Exits non-zero unless every test finished and passed.
# The emulator itself sometimes dies (a segmentation fault in its graphics). Only then is a new one
# started and the tests that had not finished are run; a failed test is never run again.
set -euo pipefail
class="$1"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
work="$(mktemp -d)"
export ANDROID_AVD_HOME="$work/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb="$ANDROID_HOME/platform-tools/adb"
apks="$root/android/app/build/outputs/apk"
emulator=
trap '[ -z "$emulator" ] || kill "$emulator" 2>/dev/null || true' EXIT

boot() {
    echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd --force -n ci -d pixel_6 -k "$IMAGE" >/dev/null
    "$ANDROID_HOME/emulator/emulator" -avd ci -no-window -no-audio -no-boot-anim -no-snapshot -camera-back none \
        -gpu "${GPU:-swiftshader_indirect}" -memory 4096 >"$work/emulator.log" 2>&1 &
    emulator=$!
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
}

details() {
    echo "--- emulator log"; tail -8 "$work/emulator.log"
    echo "--- the app's own log"
    timeout 30 "$adb" logcat -d -v time -s TestRunner ZincPlayback ZincVideoSession PlayerActivity ZincPlayerB ActivityTaskManager ActivityManager AudioFocus MediaFocusControl 2>&1 |
        grep -vE 'TestRunner\([ 0-9]+\): +(at|\.\.\.) |TestRunner\([ 0-9]+\): 	at |Slow operation|Killing|Background start not allowed' | cut -c1-260 | tail -${LOG_LINES:-60} || true
    echo "--- crashes"; timeout 20 "$adb" logcat -d -b crash 2>&1 | grep -v crashpad | tail -40 || true
}

for attempt in 1 2 3 4; do
    boot
    # Finished tests of earlier attempts: a status code other than 1 (started) closes a test.
    done_tests="$({ cat "$work"/out.* 2>/dev/null || true; } | awk '
        /^INSTRUMENTATION_STATUS: class=/ { sub(/.*class=/, ""); c = $0 }
        /^INSTRUMENTATION_STATUS: test=/ { sub(/.*test=/, ""); name = $0 }
        /^INSTRUMENTATION_STATUS_CODE: / && $2 != 1 { printf "%s%s#%s", sep, c, name; sep = "," }')"
    set +e
    # shellcheck disable=SC2086
    "$adb" shell am instrument -w -r -e class "$class" ${done_tests:+-e notClass "$done_tests"} \
        com.zinccast.app.debug.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$work/out.$attempt"
    set -e
    sleep 2
    if kill -0 "$emulator" 2>/dev/null && [ "$("$adb" get-state 2>/dev/null)" = device ]; then
        grep -q '^OK (' "$work/out.$attempt" || { details; exit 1; }
        # Every attempt counts: no test may have failed before the emulator died.
        ! cat "$work"/out.* | grep -Eq '^INSTRUMENTATION_STATUS_CODE: -[12]$' || { details; exit 1; }
        exit 0
    fi
    echo "The emulator died during attempt $attempt"
    details
    wait "$emulator" 2>/dev/null || true
    "$adb" kill-server || true
done
exit 1
