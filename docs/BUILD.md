# Zinc Cast — Build & Development Guide

## 1. Prerequisites

- **Host OS**: Linux x86_64 (tested on Kali Rolling 2026.2).
- **Rust**: 1.89+ (tested with rustc 1.100.0). Targets: `aarch64-linux-android`,
  `armv7-linux-androideabi`, `x86_64-linux-android`, `i686-linux-android`, `x86_64-unknown-linux-gnu`.
- **Cargo tools**: `cargo-ndk` 4.1.2+, `cargo-audit` 0.23+, `cargo-deny` 0.21+
  (`cargo install --locked cargo-audit cargo-deny`).
- **JDK**: OpenJDK 21. **Android SDK**: Platform 36. **NDK**: 28.2.13676358. **Gradle**: 9.5.0, **AGP** 9.3.1.
- **iOS (future)**: macOS with Xcode is required. It is not available on the current host.

## 2. One-command build and verification

```bash
./build.sh
```

| Step | What it does |
| :--- | :--- |
| 1 | `cargo fmt --check`, `cargo clippy --workspace --all-targets -D warnings`, `cargo test --workspace` |
| 2 | `cargo audit` (RustSec; exceptions in `rust/.cargo/audit.toml`) and `cargo deny check` (`rust/deny.toml`) |
| 3 | Host build of `libzinc_ffi.so`, then UniFFI binding generation (`rust/scripts/gen-bindings.sh`) |
| 4 | `cargo ndk` release build of `libzinc_ffi.so`, and FFmpeg's sound decoders as `libzinc_audio.so` (`scripts/build-native.sh`; source from ffmpeg.org, checked by SHA-256; needs `make` and `xz`), for 4 ABIs into `android/app/src/main/jniLibs/` |
| 5 | 16 KB `LOAD` alignment check of the 64-bit libraries |
| 6 | Android JVM tests: the generated Kotlin bindings run against the host library through JNA (`ZincBridgeTest`) |
| 7 | `assembleDebug` → `android/app/build/outputs/apk/debug/app-debug.apk` |

### Only the app, from nothing (no tests, no bindings)

```bash
scripts/build-app.sh          # --check only lists what is missing
```

Checks JDK 21, rustup, a C compiler and the Android SDK, asks before it installs anything, leaves Google's licences to you,
then builds the native libraries for phones (`scripts/build-native.sh`; `--all` adds the two ABIs that only emulators use) and
`assemblePersonal` →
`android/app/build/outputs/apk/personal/app-personal.apk`: shrunk by R8 and not debuggable, like the release, but with the
debug build's name (`com.zinccast.app.debug`) and this PC's debug key, so it installs over a debug build and keeps its data.
It is not for a store. Tests and `assembleDebug` still use the debug build. It never touches the
bindings, tracked files or your data. CI tries it on a fresh Kali container (`.github/workflows/kali-build.yml`).

### The smallest app file

```bash
scripts/build-small.sh zinc-cast.apk                      # 64-bit phones
scripts/build-small.sh zinc-cast.apk arm64-v8a armeabi-v7a  # old 32-bit phones too, about 4 MB more
```

The same app as `build-app.sh` makes, in a smaller file. It builds twice: the first build shows which resources stay, the
second gives those the lowest numbers (`scripts/number-resources.py`), because Android doesn't let the resource table be
packed and it has a place for every number. Then aapt2 takes the resource names out and `scripts/pack-apk.py` packs every
entry again. The file is not signed; the key of the personal app is not in this repository. `.github/workflows/try.yml`
uses the result on emulators, `size.yml` says what fills a file, and `bench.yml` times the native code on an ARM machine.

`android/app/proguard-rules.pro` names what R8 can't see. After changing it, or updating JNA or UniFFI, run `try.yml`: a
missing rule only shows when the optimized app starts.

## 3. Layout

```
rust/
  crates/zinc-core/     platform-independent core (engine, cast abstraction, DLNA, net policy)
  crates/zinc-ffi/      UniFFI bindings crate (cdylib + staticlib), uniffi.toml, uniffi-bindgen bin
  bindings/swift/       generated Swift bindings (ZincCore.swift, ZincCoreFFI.h/.modulemap)
  scripts/gen-bindings.sh
  deny.toml, .cargo/audit.toml
android/app/
  src/generated/uniffi/ generated Kotlin bindings (package com.zinccast.core)
  src/main/java/com/zinccast/app/   app (MainActivity, ZincApplication, core/ZincPlatform, core/EngineEvents)
  src/main/jniLibs/     build output of step 4 (git-ignored)
```

## 4. Regenerating bindings only

```bash
rust/scripts/gen-bindings.sh
```

Commit the regenerated `android/app/src/generated/uniffi/**` and `rust/bindings/swift/**`
together with the Rust change that caused them.

## 5. Notes

- **One runtime.** Do not enable UniFFI's `tokio` feature. The engine owns the only Tokio
  runtime (ADR-0001).
- **TLS on Android** requires `ZincPlatform.init(context)` before the first network call. It is
  done in `ZincApplication.onCreate()`. The Gradle build resolves `org.rustls:rustls-platform-verifier`
  to the version pinned in `rust/Cargo.lock`.
- **Release minification** is enabled (`isMinifyEnabled = true`, `isShrinkResources = true` in the
  release build type). The keep rules in `android/app/proguard-rules.pro` (JNA, UniFFI,
  `org.rustls.platformverifier`, JNI entry point) are guarded by unit tests but **not yet verified on a
  release build**: release builds are deferred until the keystore decision (D-11).
