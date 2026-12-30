#!/bin/bash
# The app in the simulator finds the made-up TV and plays a file on it.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
t="${RUNNER_TEMP:-/tmp}"
ip="$(ipconfig getifaddr en0 || ipconfig getifaddr en1)"
echo "address $ip"
rustc -O --edition 2021 -o "$t/pretend_tv" "$root/.github/perf/pretend_tv.rs"
"$t/pretend_tv" "$ip" 8911 60 375000 > "$t/tv.log" & tv=$!
python3 "$root/ios/tests/tv_answers.py" "$ip" 8911 > "$t/answers.log" & answers=$!
trap 'kill $tv $answers; tail -5 "$t/answers.log"' EXIT
head -c 20000000 /dev/urandom > "$t/film.mp4"
device="$(xcrun simctl list devices available | grep -E "iPhone" | head -1 | grep -oE "[0-9A-F-]{36}")"
xcrun simctl boot "$device"
xcrun simctl bootstatus "$device" -b > /dev/null
app="$root/ios/DerivedData/Build/Products/Debug-iphonesimulator/Zinc Cast.app"
xcrun simctl install "$device" "$app"
SIMCTL_CHILD_ZINC_FILE="$t/film.mp4" xcrun simctl launch --console-pty "$device" com.zinccast.app > "$t/app.log" 2>&1 & 
for _ in $(seq 60); do sleep 1; grep -qE "PROOF (playing|not playing|failed|nothing)" "$t/app.log" && break; done
grep PROOF "$t/app.log" || tail -30 "$t/app.log"
grep -v "^status" "$t/tv.log"; tail -2 "$t/tv.log"
xcrun simctl io "$device" screenshot --type=jpeg "$t/proof.jpg" > /dev/null
echo "=== proof.jpg"; sips -Z 900 "$t/proof.jpg" > /dev/null; base64 -i "$t/proof.jpg" | tr -d '\n'; echo
grep -q "PROOF playing" "$t/app.log"
