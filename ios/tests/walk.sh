#!/bin/bash
# The app in the simulator, walked through against the made-up TV, playlist and site. Pictures go into the log.
set -uo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"; t="${RUNNER_TEMP:-/tmp}"; out="$t/pictures"; mkdir -p "$out"
ip="$(ipconfig getifaddr en0 || ipconfig getifaddr en1)"
rustc -O --edition 2021 -o "$t/pretend_tv" "$root/.github/perf/pretend_tv.rs" || exit 1
"$t/pretend_tv" "$ip" 8911 240 60000 > "$t/tv.log" & a=$!
python3 "$root/ios/tests/tv_answers.py" "$ip" 8911 > "$t/answers.log" & b=$!
python3 "$root/ios/tests/site.py" 8920 "$root/ios/tests/films" > "$t/site.log" 2>&1 & c=$!
trap 'kill $a $b $c' EXIT
device="$(xcrun simctl list devices available | grep -E "${1:-iPhone 17 Pro} \(" | head -1 | grep -oE "[0-9A-F-]{36}")"
xcrun simctl boot "$device"; xcrun simctl bootstatus "$device" -b > /dev/null
xcrun simctl status_bar "$device" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3
cd "$root/ios"
TEST_RUNNER_ZINC_SAMPLES="$root/ios/tests/films" TEST_RUNNER_ZINC_OUT="$out" TEST_RUNNER_ZINC_SITE="http://127.0.0.1:8920" \
  xcodebuild test-without-building -project ZincCast.xcodeproj -scheme ZincCast -destination "id=$device" -derivedDataPath DerivedData ${ONLY:+-only-testing:ZincCastUITests/Walk/$ONLY} > "$t/tests.log" 2>&1
code=$?
grep -E "error:|Test Case .*(passed|failed)|Fatal|crashed|TEST" "$t/tests.log" | sort -u | head -60
grep -v "^status" "$t/tv.log" | tail -30; tail -25 "$t/site.log"
find ~/Library/Logs/DiagnosticReports -name "Zinc Cast*" -newer "$t/tv.log" 2>/dev/null | head -2 | while read -r f; do echo "CRASH $f"; head -c 9000 "$f"; echo; done
[ -f "$out/missing.txt" ] && head -c 6000 "$out/missing.txt"
for f in "$out"/*.jpg; do sips -Z 1000 -s formatOptions 65 "$f" > /dev/null; echo "=== $(basename "$f")"; base64 -i "$f" | tr -d '\n'; echo; done
exit $code
