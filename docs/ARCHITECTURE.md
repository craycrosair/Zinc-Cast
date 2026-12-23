# Zinc Cast — Architecture Specification (Phase 1 Foundation & Phase 2 DLNA Core)

> [!IMPORTANT]
> **Partly superseded (2026-11-17).** The architecture remediation replaced the hand-written
> JNI/JSON bridge with UniFFI (`rust/crates/zinc-ffi`), removed `tv-rs-dlna`, and added the
> network policy, protocol-neutral casting layer and engine lifecycle described in
> [`decisions/ADR-0001-rust-first-android-first.md`](decisions/ADR-0001-rust-first-android-first.md)
> and [`ARCHITECTURE_REMEDIATION_REPORT.md`](ARCHITECTURE_REMEDIATION_REPORT.md).
> This document is kept unchanged below as the Phase 1/2 record. Where it conflicts with those
> documents, they take precedence.

## 0. Current architecture (2026-11-26, WP-9) — authoritative summary

**Layers.** Android app (Kotlin, classic Views/XML, coroutines, Media3 1.9.4) → generated UniFFI Kotlin bindings
(`android/app/src/generated/uniffi`, JNA, library mode, UniFFI 0.32.2) → `rust/crates/zinc-ffi` (FFI surface) →
`rust/crates/zinc-core` (one Tokio runtime owned by the engine; no Android references). The JNI/`zinc-android` bridge
described in §2–3 below no longer exists.

**zinc-core modules.** `engine` (lifecycle, sessions, events, `playlist_fetch`), `cast` (protocol-neutral `CastBackend`;
DLNA is the only backend), `dlna` (SSDP discovery, description, SOAP actions, session, LG transition quirk), `serve`
(local media server: per-share CSPRNG tokens, range requests, bounded lifetime), `relay`, `net` (`policy` LAN rules,
`public` playlist/stream fetch with redirect re-validation, `http`, `tls` via rustls + platform verifier), `playlist`
(bounded M3U parser), `media` (URL → MIME/UPnP class), `source`.

**Android packages.** `core` (stores, prefs, playlists, restricted sites, video detection, URL redaction, platform /
MediaStore), `player` (PlaybackController/Session, PlayerActivity, Matroska index, failure text), `media`
(MediaSessionCompat notification, `LocalCastService` foreground service for local-file casting), `ui/navigation`
(Quarter-Donut ring, rail, Go-to sheet, NavigationManager, BackPolicy), `ui/screens` (Home, Browser, Library, Live,
Settings), `ui/sheets`, `ui/kit` (design system), `ui/components`.

**Network & security.** Java/WebView traffic: verifier-supplied network security config (no cleartext except CRL hosts).
The phone player alone opens http streams, over its own socket client (`player/PlainHttp.kt`, ADR-0003). Browser requests pass the
ad blocker (`core/AdBlocker.kt`, engine in `zinc-core/src/ads.rs`) after video detection has seen them.
Rust sockets: `net/policy.rs` (LAN only for DLNA) and `net/public.rs` (public-only playlists, ≤ 5 re-validated redirects,
16 MiB decoded cap). Restricted platforms and DRM are never detected or cast (WP-3). Backup and device transfer
exclude all app data (WP-6).

**Implemented destinations:** Home, Browser, Library (local videos), Live (user-managed playlists).
**Approved, not yet built (WP-10…WP-14 and the Chromecast package):** Videos as its own destination, Music
(READ_MEDIA_AUDIO), Photos (Photo Picker only), three persistent queues, a phone audio
playback service, and a Chromecast backend through the official Google Cast Sender SDK on the Kotlin side. AirPlay is
unsupported. Fire TV works only through compatible DLNA receiver apps.


## 1. Executive Summary

Phase 1 established the **Rust-first, Android-first** architectural foundation for Zinc Cast.
Phase 2 introduces real local-network functionality: DLNA/UPnP MediaRenderer SSDP discovery, AVTransport SOAP playback control, and direct HTTP/HTTPS media URL casting without a phone-side relay or transcoding layer.

```
┌────────────────────────────────────────────────────────┐
│              Android Application Shell                 │
│         (Native Kotlin / Material Components)          │
│               com.zinccast.app.MainActivity            │
└──────────────────────────┬─────────────────────────────┘
                           │ Direct Calls
┌──────────────────────────▼─────────────────────────────┐
│                 Kotlin Bridge Layer                    │
│               com.zinccast.app.ZincCore                │
└──────────────────────────┬─────────────────────────────┘
                           │ JNI C-ABI Boundary (ART)
═══════════════════════════╪══════════════════════════════
                           │ libzinc_core.so
┌──────────────────────────▼─────────────────────────────┐
│              zinc-android (Bridge Crate)               │
│        Java Native Interface (JNI 0.21 bindings)       │
└──────────────────────────┬─────────────────────────────┘
                           │ Pure Rust API
┌──────────────────────────▼─────────────────────────────┐
│               zinc-core (Domain Engine)                │
│       Pure, platform-agnostic Rust library             │
│    (Domain models, protocol state, versioning)         │
└────────────────────────────────────────────────────────┘
```

---

## 2. Architectural Pillars

### 2.1 Pure Rust Core (`zinc-core`)
- **Isolation**: Has zero dependencies on Android SDK/NDK, JVM, JNI, or iOS runtimes.
- **Portability**: Compiles cleanly on any standard target (`x86_64-unknown-linux-gnu`, `aarch64-linux-android`, `aarch64-apple-ios`, etc.).
- **Independent Testability**: Domain logic, state machines, and protocols are 100% testable via `cargo test` in sub-second times without requiring an emulator, device, or JVM.

### 2.2 Platform Adapter Layer (`zinc-android`)
- **Responsibility**: Exposes the pure `zinc-core` to the Android Runtime (ART) via standard JNI bindings (`libzinc_core.so`).
- **Encapsulation**: Converts JVM types (`jstring`, `jlong`, `jobject`) to Rust native types, catches errors, and guarantees memory safety across the boundary.
- **ABI Coverage**: Compiled for all 4 Android ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) using `cargo-ndk`.
- **16 KB Page Alignment**: Full compliance with Android 15 (API 35+) 16 KB page-size requirement verified on ELF program headers.

### 2.3 Minimal Native Android Shell (`com.zinccast.app`)
- **Language**: Modern Kotlin running on Android SDK 35 (Android 15), minSdk 26 (Android 8.0 Oreo).
- **Presentation**: Native Activities using AndroidX and Material Components.
- **Bridge Gateway**: Singleton `ZincCore` companion object managing library loading (`System.loadLibrary("zinc_core")`) and type-safe Kotlin method wrappers.

---

## 3. Directory and Workspace Layout

```
~/zc/
├── build.sh                  # Unified build, test, and packaging pipeline
├── rust/
│   ├── Cargo.toml            # Root workspace manifest
│   └── crates/
│       ├── zinc-core/        # Pure domain core library
│       │   ├── Cargo.toml
│       │   ├── src/
│       │   │   ├── lib.rs    # Core engine entrypoint and diagnostics
│       │   │   ├── discovery/# SSDP M-SEARCH, UPnP XML, device registry
│       │   │   ├── dlna/     # AVTransport SOAP client, PlaybackState
│       │   │   ├── media/    # Direct URL validation, MIME, DIDL-Lite
│       │   │   ├── engine.rs # Coordinator singleton & runtime
│       │   │   └── error.rs  # Strongly-typed error enum
│       │   └── tests/
│       │       └── integration_tests.rs # Mock UPnP server integration tests
│       └── zinc-android/     # JNI export crate (outputs libzinc_core.so)
│           ├── Cargo.toml
│           └── src/lib.rs    # JNI boundary functions
├── android/
│   ├── build.gradle.kts      # Root Android build configuration
│   ├── settings.gradle.kts   # Project and repository settings
│   ├── gradle.properties     # JVM and build flags
│   ├── local.properties      # Android SDK & NDK paths
│   └── app/
│       ├── build.gradle.kts  # App module build configuration
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   ├── java/com/zinccast/app/
│           │   │   ├── MainActivity.kt        # Casting UI & lifecycle
│           │   │   ├── MulticastLockManager.kt# Safe Wi-Fi MulticastLock
│           │   │   └── ZincCore.kt            # Native bridge & MiniJson
│           │   ├── res/                       # UI layouts, strings, and icons
│           │   │   └── xml/network_security_config.xml # LAN cleartext policy
│           │   └── jniLibs/                   # Pre-packaged native libraries
│           │       ├── arm64-v8a/libzinc_core.so
│           │       ├── armeabi-v7a/libzinc_core.so
│           │       ├── x86/libzinc_core.so
│           │       └── x86_64/libzinc_core.so
│           └── test/
│               └── java/com/zinccast/app/
│                   └── ZincCoreTest.kt        # JVM JNI integration tests
├── docs/                     # Architectural records & evaluations
└── phase0/                   # Preserved historical Phase 0 evidence
```

---

## 4. Multiplatform & Future iOS Interoperability Roadmap

Because `zinc-core` contains zero JNI or Android references, future iOS support does not require refactoring or rewriting any core domain logic:

1. **Option A (Dedicated Swift/C-FFI Bridge)**:
   A companion crate `zinc-ios` (or `zinc-swift`) can expose C-ABI functions or Swift bindings via `cbindgen` or `swift-bridge`, wrapping `zinc-core`.
2. **Option B (UniFFI Scaffolding Layer)**:
   UniFFI can be added as a thin export layer on top of `zinc-core` specifically targeting Swift XCFramework generation for iOS, while Android can either continue using the direct JNI bridge or migrate to the generated bindings.

This layered architecture provides strict isolation and zero platform lock-in.
