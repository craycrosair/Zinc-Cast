#!/usr/bin/env bash
# Cross-compiles the app's native libraries into android/app/src/main/jniLibs (a git-ignored build output):
#   libzinc_ffi.so    the Rust core
#   libzinc_audio.so  FFmpeg's sound decoders with android/app/src/main/cpp/zinc_audio.c
# Usage: scripts/build-native.sh [abi ...]   (default: every ABI the app ships)
# Needs rustup, the pinned NDK, make, curl and xz. It never touches the UniFFI bindings.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
api=26 # minSdk in android/app/build.gradle.kts
ndk_version="$(sed -n 's/.*ndkVersion = "\(.*\)".*/\1/p' "$root/android/app/build.gradle.kts")"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
bin="$sdk/ndk/$ndk_version/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$bin/clang" ] || { echo "NDK $ndk_version not found in $sdk/ndk" >&2; exit 1; }

# Equal functions once, the list of addresses to fill in at load in Android's packed form (Android 6
# and newer), no build number. None of this changes the code that runs.
smaller=(-Wl,--icf=all -Wl,--pack-dyn-relocs=android -Wl,--build-id=none)

abis=("$@")
[ ${#abis[@]} -gt 0 ] || abis=(arm64-v8a armeabi-v7a x86_64 x86)

# ---- FFmpeg: the official release, checked against this checksum (its signature, by the release key
# FCF986EA15E6E293A5644F10B4322F04D67658D8, was verified when the version was chosen on 2026-12-23).
# Sound decoders only, and nothing under the GPL or a non-free licence: neither --enable-gpl nor
# --enable-nonfree may ever be added here, or the app's licence changes.
ffmpeg_version=8.1.4
ffmpeg_sha256=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac
ffmpeg_decoders=mp1float,mp2float,mp3float,aac,alac,ac3,eac3,mlp,truehd,dca # see SoftSound.kt
ffmpeg_work="$root/rust/target/ffmpeg"
ffmpeg_source="$ffmpeg_work/ffmpeg-$ffmpeg_version"

fetch_ffmpeg() {
    [ -f "$ffmpeg_source/.unpacked" ] && return
    local archive="$ffmpeg_work/ffmpeg-$ffmpeg_version.tar.xz"
    mkdir -p "$ffmpeg_work"
    if ! echo "$ffmpeg_sha256  $archive" | sha256sum --check --status 2>/dev/null; then
        echo "Downloading FFmpeg $ffmpeg_version"
        curl -fL --proto '=https' --retry 3 --retry-all-errors -o "$archive.part" "https://ffmpeg.org/releases/ffmpeg-$ffmpeg_version.tar.xz"
        echo "$ffmpeg_sha256  $archive.part" | sha256sum --check --status ||
            { echo "The FFmpeg download doesn't match its checksum" >&2; exit 1; }
        mv "$archive.part" "$archive"
    fi
    tar -xJf "$archive" -C "$ffmpeg_work"
    touch "$ffmpeg_source/.unpacked"
}

# build_audio <abi> <clang prefix> <FFmpeg arch> [extra configure options...]
build_audio() {
    local abi="$1" cc="$bin/$2$api-clang" arch="$3"
    shift 3
    local options=(
        --prefix="$ffmpeg_work/$abi/install" --enable-cross-compile --target-os=android --arch="$arch"
        --cc="$cc" --ar="$bin/llvm-ar" --nm="$bin/llvm-nm" --ranlib="$bin/llvm-ranlib" --strip="$bin/llvm-strip"
        --disable-everything --disable-autodetect --disable-programs --disable-doc --disable-debug
        --disable-avdevice --disable-avfilter --disable-avformat --disable-swscale --disable-network
        --enable-swresample --enable-decoder="$ffmpeg_decoders" --enable-static --disable-shared --enable-pic
        # Small code: ten minutes of any sound took the same time on an ARM machine (.github/perf/bench.sh sound).
        # Separate sections let the linker leave out each unused part.
        --optflags=-Os --extra-cflags="-ffunction-sections -fdata-sections" "$@"
    )
    local out="$root/android/app/src/main/jniLibs/$abi" stamp
    stamp="$ffmpeg_version ${options[*]}"
    mkdir -p "$ffmpeg_work/$abi" "$out"
    if [ "$(cat "$ffmpeg_work/$abi/stamp" 2>/dev/null)" != "$stamp" ]; then
        echo "Building FFmpeg's sound decoders for $abi"
        rm -rf "${ffmpeg_work:?}/$abi/build"
        mkdir -p "$ffmpeg_work/$abi/build"
        (
            cd "$ffmpeg_work/$abi/build"
            "$ffmpeg_source/configure" "${options[@]}" >configure.log || { tail -20 configure.log ffbuild/config.log; exit 1; }
            grep -q '^License: LGPL' configure.log || { echo "FFmpeg isn't configured under the LGPL" >&2; exit 1; }
            make -j"$(nproc)" install >make.log 2>&1 || { tail -30 make.log; exit 1; }
        )
        echo "$stamp" >"$ffmpeg_work/$abi/stamp"
    fi
    "$cc" -O2 -fPIC -shared -Wall -Wextra -Werror -std=c11 -fvisibility=hidden -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
        -I"$ffmpeg_work/$abi/install/include" -o "$out/libzinc_audio.so" \
        "$root/android/app/src/main/cpp/zinc_audio.c" -L"$ffmpeg_work/$abi/install/lib" \
        -lavcodec -lswresample -lavutil -lm -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -Wl,--gc-sections \
        -Wl,--no-undefined -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now "${smaller[@]}" -Wl,-s
}

# Google Play and 16 KB-page phones need 16 KB aligned LOAD segments on 64-bit ABIs.
check_alignment() {
    case "$1" in
        arm64-v8a|x86_64)
            "$bin/llvm-readelf" -lW "$2" | awk '$1=="LOAD" && $NF!="0x4000"{bad=1} END{exit bad}' ||
                { echo "$2 is not 16 KB aligned" >&2; exit 1; } ;;
    esac
}

fetch_ffmpeg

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
        "CARGO_TARGET_${key^^}_RUSTFLAGS=${smaller[*]/#/-C link-arg=}" \
        cargo build --release --locked -p zinc-ffi --lib --target "$target"
    out="$root/android/app/src/main/jniLibs/$abi"
    lib="$root/rust/target/$target/release/libzinc_ffi.so"
    check_alignment "$abi" "$lib"
    mkdir -p "$out"
    cp "$lib" "$out/"

    # Assembler for x86 needs nasm, which isn't worth another tool: only emulators use these two.
    case "$abi" in
        arm64-v8a)   build_audio "$abi" "$clang" aarch64 ;;
        armeabi-v7a) build_audio "$abi" "$clang" arm --cpu=armv7-a --enable-neon ;;
        x86_64)      build_audio "$abi" "$clang" x86_64 --disable-x86asm ;;
        x86)         build_audio "$abi" "$clang" x86 --disable-asm ;;
    esac
    check_alignment "$abi" "$out/libzinc_audio.so"
done
