# Zinc Cast — Build & Development Guide

## 1. Prerequisites

- **Host OS**: Linux (tested on Kali Rolling 2026.2 / Debian-based x86_64)
- **Rust Toolchain**: 1.80+ (tested with rustc 1.100.0)
  - Installed targets:
    - `aarch64-linux-android`
    - `armv7-linux-androideabi`
    - `x86_64-linux-android`
    - `i686-linux-android`
    - `x86_64-unknown-linux-gnu`
  - Cargo NDK: `cargo-ndk` 4.1.2+
- **JDK**: OpenJDK 21 (`/usr/lib/jvm/java-21-openjdk-amd64`)
- **Android SDK**: Android 15 (Platform 35 / Build-tools 36.0.0)
- **Android NDK**: 28.2.13676358

---

## 2. Environment Setup

Ensure the following environment variables are exported (or source `~/.zc_toolchain.env`):

```bash
export JAVA_HOME="/usr/lib/jvm/java-21-openjdk-amd64"
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export NDK_HOME="$ANDROID_NDK_HOME"
export PATH="$HOME/.cargo/bin:$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
```

---

## 3. One-Command Build & Verification

Execute the unified build script from the repository root:

```bash
./build.sh
```

This script automatically executes:
1. Pure Rust unit tests (`cargo test --workspace`).
2. Host native shared library compilation (`cargo build --package zinc-android`).
3. Multi-ABI cross-compilation (`cargo ndk` for `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`).
4. Android JVM JNI integration tests (`./gradlew testDebugUnitTest`).
5. Android debug APK packaging (`./gradlew assembleDebug`).

---

## 4. Manual Step-by-Step Instructions

### Step 4.1: Run Rust Core Unit Tests

```bash
cd rust
cargo test --workspace
```

### Step 4.2: Build Host Library for JVM Unit Tests

```bash
cd rust
cargo build --package zinc-android
```
Produces `rust/target/debug/libzinc_core.so`.

### Step 4.3: Cross-Compile for Android ABIs

```bash
cd rust
cargo ndk \
    -t arm64-v8a \
    -t armeabi-v7a \
    -t x86_64 \
    -t x86 \
    -o ../android/app/src/main/jniLibs \
    build --release -p zinc-android
```

### Step 4.4: Verify 16 KB Page Alignment

To confirm 16 KB ELF segment alignment for Google Play compliance:

```bash
readelf -l android/app/src/main/jniLibs/arm64-v8a/libzinc_core.so | grep LOAD
```
Verify that the alignment column displays `0x4000` (16384 bytes).

### Step 4.5: Run Android JVM Unit Tests

```bash
cd android
GRADLE_USER_HOME=../.gradle ANDROID_USER_HOME=../.android \
    ./gradlew testDebugUnitTest
```

### Step 4.6: Build Android Debug APK

```bash
cd android
GRADLE_USER_HOME=../.gradle ANDROID_USER_HOME=../.android \
    ./gradlew assembleDebug
```
Output artifact: `android/app/build/outputs/apk/debug/app-debug.apk`.
