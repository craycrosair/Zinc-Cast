#!/usr/bin/env bash
# Runs Gradle tasks on a CI runner. Repeats a run only when a repository answered 429 (rate limit)
# while dependencies were being resolved; a compile, test or lint failure is never retried.
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../android"
log="$(mktemp)"
user_home="$(mktemp -d)"
for attempt in 1 2 3 4; do
    # gradle.properties points ANDROID_USER_HOME at the owner's machine; override it here.
    ./gradlew --no-daemon --continue -DANDROID_USER_HOME="$user_home" "$@" 2>&1 | tee "$log"
    status=${PIPESTATUS[0]}
    [ "$status" -eq 0 ] && exit 0
    grep -q "status code 429" "$log" || exit "$status"
    [ "$attempt" -lt 4 ] || exit "$status"
    echo "Rate limited while downloading (attempt $attempt of 4); waiting before the next one."
    sleep $((attempt * 30))
done
