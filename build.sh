#!/usr/bin/env bash
# Zinc Cast — Unified Build & Verification Script (Phase 1 Foundation)
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUST_DIR="$ROOT_DIR/rust"
ANDROID_DIR="$ROOT_DIR/android"
GRADLE_BIN="/home/kali/.gradle/wrapper/dists/gradle-9.5.0-all/aca6g93cdtcf0oapcfka748qh/gradle-9.5.0/bin/gradle"

export JAVA_HOME="/usr/lib/jvm/java-21-openjdk-amd64"
export ANDROID_HOME="/home/kali/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export ANDROID_USER_HOME="$ROOT_DIR/.android"
export GRADLE_USER_HOME="$ROOT_DIR/.gradle"

echo "=================================================="
echo " Zinc Cast Phase 2 Build & Test Pipeline"
echo " (DLNA Core & Direct URL Casting)"
echo "=================================================="

echo ""
echo "[Step 1/5] Running pure Rust core unit tests..."
cd "$RUST_DIR"
cargo test --workspace

echo ""
echo "[Step 2/5] Building host native shared library (for local JVM tests)..."
cargo build --package zinc-android

echo ""
echo "[Step 3/5] Cross-compiling Rust core for Android ABIs via cargo-ndk..."
mkdir -p "$ANDROID_DIR/app/src/main/jniLibs"
cargo ndk \
    -t arm64-v8a \
    -t armeabi-v7a \
    -t x86_64 \
    -t x86 \
    -o "$ANDROID_DIR/app/src/main/jniLibs" \
    build --release -p zinc-android

echo ""
echo "[Step 4/5] Executing Android JVM unit tests (Rust-to-Android JNI call)..."
cd "$ANDROID_DIR"
"$GRADLE_BIN" testDebugUnitTest

echo ""
echo "[Step 5/5] Building Android debug APK (assembleDebug)..."
"$GRADLE_BIN" assembleDebug

echo ""
echo "=================================================="
echo " Build & Verification Complete!"
echo " APK location: $ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
echo "=================================================="
