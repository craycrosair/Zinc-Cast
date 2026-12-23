#!/usr/bin/env bash
# Installs the two signed files of scripts/build-release.sh on a throwaway emulator, one after the
# other, and uses them. The bundle is first turned into the parts Play would send to this phone.
#   release_on_emulator.sh <folder with the .aab and .apk> <throwaway key> <file with its password>
set -euo pipefail
files="$1"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
work="$(mktemp -d)"
export ANDROID_AVD_HOME="$work/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb="$ANDROID_HOME/platform-tools/adb"
pictures="${PICTURES:-$work/pictures}"

echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd --force -n ci -d pixel_6 -k "$IMAGE" >/dev/null
"$ANDROID_HOME/emulator/emulator" -avd ci -no-window -no-audio -no-boot-anim -no-snapshot -camera-back none \
    -gpu swangle_indirect -memory 4096 >"$work/emulator.log" 2>&1 &
emulator=$!
trap 'kill "$emulator" 2>/dev/null || true' EXIT
timeout 60 "$adb" wait-for-device
timeout 300 "$adb" shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
"$adb" shell settings put secure immersive_mode_confirmations confirmed
"$adb" shell wm dismiss-keyguard
echo "Android $("$adb" shell getprop ro.build.version.release), page size $("$adb" shell getconf PAGE_SIZE)"

use() {
    python3 -I "$root/.github/scripts/release_ui.py" "$adb" "$root/android/app/src/androidTest/assets/solid_16x9.mp4" "$pictures/$1"
}
echo "######## the .apk"
"$adb" install "$files"/*.apk
"$adb" shell dumpsys package com.zinccast.app | grep -E "versionName|versionCode|flags=" | head -3
use apk
"$adb" uninstall com.zinccast.app

echo "######## the .aab, as Play would deliver it"
# Gradle has bundletool and what it needs in its cache already: nothing is downloaded for this.
classpath="$(find ~/.gradle/caches/modules-2 -name '*.jar' -size +0 ! -name '*-sources.jar' | tr '\n' ':')"
bundletool() { "$JAVA_HOME_21_X64/bin/java" -cp "$classpath" com.android.tools.build.bundletool.BundleToolMain "$@"; }
bundletool validate --bundle "$(ls "$files"/*.aab)" >/dev/null && echo "bundle: valid"
bundletool build-apks --connected-device --adb "$adb" --bundle "$(ls "$files"/*.aab)" --output "$work/app.apks" \
    --aapt2 "$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)" --ks "$2" --ks-key-alias upload --ks-pass "file:$3"
bundletool get-size total --apks "$work/app.apks" || true
bundletool install-apks --adb "$adb" --apks "$work/app.apks"
use aab
