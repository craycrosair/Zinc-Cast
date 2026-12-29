#!/usr/bin/env bash
# Builds the smallest personal app file: everything build-app.sh builds, for 64-bit phones, packed as
# tightly as Android allows. It takes longer (two Gradle builds, then minutes of packing).
#
#   scripts/build-small.sh <out.apk> [abi ...]     default: arm64-v8a, every phone sold for years
#   scripts/build-small.sh <out.apk> arm64-v8a armeabi-v7a     also for old 32-bit phones
#
# The result is NOT signed; sign it with apksigner, v2 only. The tools build-app.sh checks for must be
# there, and Python 3 with the package "zopfli". ZINC_GRADLE can name another way to run Gradle.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[ $# -ge 1 ] || { echo "Usage: scripts/build-small.sh <out.apk> [abi ...]" >&2; exit 2; }
out="$(realpath -m "$1")"; shift
abis=("$@"); [ ${#abis[@]} -gt 0 ] || abis=(arm64-v8a)
aapt2="$(ls "${ANDROID_HOME:?}"/build-tools/*/aapt2 | sort -V | tail -1)"
gradle="${ZINC_GRADLE:-$root/android/gradlew -p $root/android -DANDROID_USER_HOME=$HOME/.android}"
built="$root/android/app/build/outputs/apk/personal/app-personal.apk"
work="$(mktemp -d)"
trap 'rm -r "$work"' EXIT
python3 -c "import zopfli" || { echo "Needs: python3 -m pip install zopfli" >&2; exit 1; }

"$root/scripts/build-native.sh" "${abis[@]}"
app=(assemblePersonal "-PzincAbis=$(IFS=,; echo "${abis[*]}")")
$gradle "${app[@]}" "-PzincEmitIds=$work/ids.txt"
# The Android plugin can ask aapt2 for the same list itself, and then only its own copy is written.
if [ ! -s "$work/ids.txt" ]; then
    find "$root/android/app/build/intermediates" -path '*table_resource_ids*' -path '*ersonal*' -type f -size +0 -exec cp {} "$work/ids.txt" \;
fi
if [ ! -s "$work/ids.txt" ]; then
    # From the table before shrinking.
    linked="$(find "$root/android/app/build/intermediates" -path '*linked_resources*' -path '*ersonal*' -name '*.ap_' | head -1)"
    echo "Resource numbers from ${linked#"$root/"}"
    "$aapt2" dump resources "$linked" | awk '$1 == "Package" { sub(/^name=/, "", $2); p = $2 } $1 == "resource" { print p ":" $3 " = " $2 }' >"$work/ids.txt"
fi
python3 "$root/scripts/number-resources.py" "$work/ids.txt" "$built" "$work/stable-ids.txt"
rm "$built" # so that a build that does nothing can't pass for the second one
$gradle cleanProcessPersonalResources "${app[@]}" "-PzincStableIds=$work/stable-ids.txt"
python3 "$root/scripts/number-resources.py" --check "$built"
# Resource names are for developers: nothing in the app looks a resource of its own up by name.
"$aapt2" optimize --collapse-resource-names --deduplicate-entry-values -o "$work/named.apk" "$built"
python3 "$root/scripts/pack-apk.py" "$work/named.apk" "$out"
