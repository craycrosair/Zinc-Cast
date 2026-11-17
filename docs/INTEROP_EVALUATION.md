# Zinc Cast — Rust-to-Android Interoperability Evaluation

> [!IMPORTANT]
> **Partly superseded (2026-11-17).** The architecture remediation replaced the hand-written
> JNI/JSON bridge with UniFFI (`rust/crates/zinc-ffi`), removed `tv-rs-dlna`, and added the
> network policy, protocol-neutral casting layer and engine lifecycle described in
> [`decisions/ADR-0001-rust-first-android-first.md`](decisions/ADR-0001-rust-first-android-first.md)
> and [`ARCHITECTURE_REMEDIATION_REPORT.md`](ARCHITECTURE_REMEDIATION_REPORT.md).
> This document is kept unchanged below as the Phase 1/2 record. Where it conflicts with those
> documents, they take precedence.


**Task**: Phase 1 Bridge Evaluation & Selection  
**Decision**: Adopt **Direct JNI with Layered Architecture (`zinc-android` wrapping `zinc-core`)** for Phase 1.

---

## 1. Candidate Approaches Evaluated

Three primary interoperability approaches were evaluated for the Rust-to-Android bridge:

1. **Mozilla UniFFI (`uniffi-rs`)**
2. **Direct JNI via `jni-rs`**
3. **Raw C-ABI with manual JNA / `cbindgen`**

---

## 2. Evaluation Matrix

| Evaluation Criterion | Mozilla UniFFI | Direct JNI (`jni-rs`) [Selected] | Raw C-ABI + JNA |
| :--- | :--- | :--- | :--- |
| **Android Runtime Overhead** | Adds JNA runtime (~1.5 MB APK footprint, dynamic dispatch, reflection) | **Zero additional runtime footprint**; uses Android OS built-in ART/JVM loader | Moderate (requires JNA `.so` or manual `dlopen`) |
| **Toolchain Stability** | High friction: requires `uniffi-bindgen` CLI strictly matching crate versions; legacy Gradle plugins | **Ultra-stable**: requires standard `cargo` and `cargo-ndk`; standard Gradle NDK packaging | Moderate: requires `cbindgen` or manual C header sync |
| **Compilation Speed** | Slower (code generation step + heavy macro expansion) | **Fast** (direct compilation of JNI function stubs in ~1s) | Fast |
| **Multiplatform (iOS)** | First-class Swift generation from single UDL/macro spec | Requires separate iOS bridge module (`zinc-ios` / Swift-Bridge) | Requires bridging header and Swift modulemap |
| **Type Marshalling** | Automatic serialization for complex structs and enums | Direct for primitives/strings; serde/JSON/protobuf for complex structs | Manual pointer arithmetic and struct layout packing |
| **ProGuard / R8 Risk** | Moderate: JNA reflection requires keep rules and obfuscation exclusions | **Zero**: standard JNI `external` declarations natively supported by R8 | Moderate: JNA mapping requires reflection keep rules |
| **Google Play 16 KB Page Alignment** | Supported (depends on linker flags) | **Fully verified**: ELF program headers aligned to 16 KB (`0x4000`) with NDK r28 | Supported (depends on linker flags) |

---

## 3. Rationale for the Selected Approach

### Why Direct JNI via `jni-rs` for Phase 1:
1. **Zero External Dependencies on Android**:
   The native library `libzinc_core.so` is loaded directly by Android's `System.loadLibrary` with zero third-party dependencies (no JNA, no reflection, no code-generator sync issues).
2. **Deterministic, Offline-Capable Toolchain**:
   UniFFI requires a matching `uniffi-bindgen` CLI tool on the host. In restricted or offline environments, version skew between `uniffi` runtime and `uniffi-bindgen` creates severe build blockers. Direct JNI relies strictly on standard Rust and Android NDK toolchains.
3. **Maximum Performance**:
   Direct ART-to-native JNI calls incur sub-microsecond overhead. Per the blueprint's core design rule (*media bytes never cross the FFI boundary*), high-throughput network streaming stays inside Rust sockets, while lightweight control commands travel across JNI.
4. **Preserves 100% Clean iOS Path**:
   By enforcing the **Clean Core Pattern** (`zinc-core` is pure domain logic, separate from `zinc-android`), `zinc-core` contains zero JNI code. When iOS target implementation begins in a subsequent phase, an iOS bridge (`zinc-ios` or UniFFI Swift scaffolding) can be introduced on top of `zinc-core` without modifying a single line of core logic.

---

## 4. Verification Evidence

The selected JNI approach was verified with the following automated test suites:
- **Pure Rust Unit Tests (`cargo test --workspace`)**: 5 passed, 0 failed.
- **Android JVM Integration Tests (`testDebugUnitTest`)**: 4 passed, 0 failed (`ZincCoreTest.kt`).
- **APK Verification (`assembleDebug`)**: `libzinc_core.so` packaged across `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` with 16 KB page alignment.
