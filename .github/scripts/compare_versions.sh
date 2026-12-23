#!/usr/bin/env bash
# Checks that the owner's own version kept everything and that only the store version is cut down.
#   compare_versions.sh <personal .apk> <store .apk>
set -euo pipefail
aapt2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
property() { sed -n "s/^$1=//p" "$(dirname "$0")/../../android/$2.properties"; }
failed=0
check() { if [ "$2" = "$3" ]; then echo "ok      $1: $2"; else echo "FAILED  $1: $2, not $3"; failed=1; fi; }
has() { if [ "$(unzip -p "$1" "$2" 2>/dev/null | grep -a -c -- "$3")" -gt 0 ]; then echo yes; else echo no; fi; }
badging() { "$aapt2" dump badging "$1" | sed -n "s/^package: name='\([^']*\)' versionCode='\([^']*\)' versionName='\([^']*\)'.*/\1 \3/p"; }
label() { "$aapt2" dump badging "$1" | sed -n "s/^application-label:'\(.*\)'/\1/p"; }

for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    check "$abi: DTS and TrueHD decoders, own" "$(has "$1" "lib/$abi/libzinc_audio.so" 'DCA decoder')$(has "$1" "lib/$abi/libzinc_audio.so" 'TrueHD decoder')" yesyes
    check "$abi: DTS and TrueHD decoders, store" "$(has "$2" "lib/$abi/libzinc_audio.so" 'DCA decoder\|TrueHD decoder')" no
    check "$abi: encrypted streams refused, own" "$(has "$1" "lib/$abi/libzinc_ffi.so" "this version doesn't send those to a TV")" no
    check "$abi: encrypted streams refused, store" "$(has "$2" "lib/$abi/libzinc_ffi.so" "this version doesn't send those to a TV")" yes
done
check "licence texts, store" "$(has "$2" assets/licences.txt 'END OF TERMS AND CONDITIONS')" yes
check "privacy policy, store" "$(has "$2" assets/privacy-policy.html 'What stays on your phone')" yes
check "store texts, own" "$(has "$1" assets/licences.txt .)$(has "$1" assets/privacy-policy.html .)" nono
check "ID and version, own" "$(badging "$1")" "com.zinccast.app.debug $(property VERSION_NAME version)-personal"
check "ID and version, store" "$(badging "$2")" "$(property STORE_ID store) $(property STORE_VERSION_NAME store)"
check "name, own" "$(label "$1")" "Zinc Cast"
check "name, store" "$(label "$2")" "$(property STORE_NAME store)"
exit "$failed"
