#!/usr/bin/env bash
# Cross-compiles libzinc_ffi.so into android/app/src/main/jniLibs (a git-ignored build output).
# Usage: scripts/build-native.sh [abi ...]   (default: every ABI the app ships)
# Needs only rustup and the pinned NDK. It never touches the UniFFI bindings.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
api=26 # minSdk in android/app/build.gradle.kts
ndk_version="$(sed -n 's/.*ndkVersion = "\(.*\)".*/\1/p' "$root/android/app/build.gradle.kts")"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
bin="$sdk/ndk/$ndk_version/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$bin/clang" ] || { echo "NDK $ndk_version not found in $sdk/ndk" >&2; exit 1; }

abis=("$@")
[ ${#abis[@]} -gt 0 ] || abis=(arm64-v8a armeabi-v7a x86_64 x86)

cd "$root/rust"
for abi in "${abis[@]}"; do
    case "$abi" in
        arm64-v8a)   target=aarch64-linux-android;   clang=aarch64-linux-android ;;
        armeabi-v7a) target=armv7-linux-androideabi; clang=armv7a-linux-androideabi ;;
        x86_64)      target=x86_64-linux-android;    clang=x86_64-linux-android ;;
        x86)         target=i686-linux-android;      clang=i686-linux-android ;;
        *) echo "Unknown ABI: $abi" >&2; exit 1 ;;
    esac
    key="${target//-/_}"
    echo "Building libzinc_ffi.so for $abi"
    env "CC_$key=$bin/$clang$api-clang" "AR_$key=$bin/llvm-ar" \
        "CARGO_TARGET_${key^^}_LINKER=$bin/$clang$api-clang" \
        cargo build --release --locked -p zinc-ffi --lib --target "$target"
    out="$root/android/app/src/main/jniLibs/$abi"
    lib="$root/rust/target/$target/release/libzinc_ffi.so"
    # Google Play and 16 KB-page phones need 16 KB aligned LOAD segments on 64-bit ABIs.
    case "$abi" in
        arm64-v8a|x86_64)
            "$bin/llvm-readelf" -lW "$lib" | awk '$1=="LOAD" && $NF!="0x4000"{bad=1} END{exit bad}' ||
                { echo "$lib is not 16 KB aligned" >&2; exit 1; } ;;
    esac
    mkdir -p "$out"
    cp "$lib" "$out/"
done
