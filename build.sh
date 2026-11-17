#!/usr/bin/env bash
# Zinc Cast — unified build and verification pipeline (Rust core + UniFFI + Android).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUST_DIR="$ROOT_DIR/rust"
ANDROID_DIR="$ROOT_DIR/android"
GRADLE_BIN="${GRADLE_BIN:-/home/kali/.gradle/wrapper/dists/gradle-9.5.0-all/aca6g93cdtcf0oapcfka748qh/gradle-9.5.0/bin/gradle}"

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
export ANDROID_HOME="${ANDROID_HOME:-/home/kali/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export ANDROID_USER_HOME="$ROOT_DIR/.android"
export GRADLE_USER_HOME="$ROOT_DIR/.gradle"

step() { echo; echo "[$1] $2"; }

step "1/7" "Rust formatting, lints and tests"
cd "$RUST_DIR"
cargo fmt --all --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace

step "2/7" "Dependency audit (RustSec) and policy (cargo-deny)"
cargo audit
cargo deny check

step "3/7" "Host build of libzinc_ffi + UniFFI binding generation (Kotlin, Swift)"
./scripts/gen-bindings.sh

step "4/7" "Cross-compiling libzinc_ffi.so for Android ABIs"
JNI_DIR="$ANDROID_DIR/app/src/main/jniLibs"
rm -rf "$JNI_DIR"
mkdir -p "$JNI_DIR"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 -o "$JNI_DIR" build --release -p zinc-ffi

step "5/7" "Verifying 16 KB ELF segment alignment (64-bit ABIs; 16 KB page devices are 64-bit only)"
for so in "$JNI_DIR"/arm64-v8a/libzinc_ffi.so "$JNI_DIR"/x86_64/libzinc_ffi.so; do
    if readelf -lW "$so" | awk '$1=="LOAD" && $NF!="0x4000"{bad=1} END{exit bad}'; then
        echo "  OK  $so"
    else
        echo "  FAIL $so (LOAD segment not 16 KB aligned)"; exit 1
    fi
done

step "6/7" "Android JVM tests (UniFFI bindings against host library)"
cd "$ANDROID_DIR"
"$GRADLE_BIN" testDebugUnitTest

step "7/7" "Android debug APK"
"$GRADLE_BIN" assembleDebug

echo
echo "APK: $ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
