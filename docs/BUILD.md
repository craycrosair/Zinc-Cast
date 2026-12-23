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

### The signed version for Google Play

```bash
scripts/build-release.sh
```

Asks for what people see (developer name, support email, privacy policy address), then for the owner's upload key and password
(or makes a new key in `~/zinc-cast-keys`), builds the store version unsigned with `build-app.sh --store`, then signs the bundle with `jarsigner` and the `.apk` with `apksigner`. Both land in
`~/zinc-cast-release/`. Gradle never sees the key, so there is no signing block in `app/build.gradle.kts`. The password goes to
the tools through a pipe: never add an option, an environment variable or a file for it. Agents don't run this with the real key.
`.github/workflows/release-check.yml` tries it on a fresh Kali with a throwaway key and uses the result on an emulator.

The **store version** is the `release` build type. Its name, ID and version stand in `android/store.properties` and nowhere else.
The owner's own version (`build-app.sh`, build type `personal`) and `debug` are untouched by all of this. What only the store
version does, and where:

| Difference | Where |
|---|---|
| Ad blocking is off until switched on, and never touches YouTube and the other restricted services | `ZincPrefs`, `ZincApplication.adBlock` |
| Only Internet Archive as a ready-made shortcut | `Stores.firstShortcuts` |
| "Choose one video instead" with Android's picker | `MainActivity.wireLibrary` |
| No TrueHD and DTS decoders | `SoftSound.decoders`, `build-native.sh --store` |
| AES-128 streams aren't passed on to TVs | Cargo feature `store`, `relay.rs` |
| Privacy policy in Settings, every licence text | `src/release/assets`, `scripts/store_licences.py` |

Kotlin asks `Edition.store`. `.github/scripts/compare_versions.sh` checks both versions in every run of the checks. The store
version's libraries go to `src/release/jniLibs` (git-ignored), so they never replace the owner's.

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
