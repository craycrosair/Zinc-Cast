# ADR-0001 — Rust-first shared core, Android-first native application, UniFFI bridge

| | |
| :--- | :--- |
| **Status** | Accepted |
| **Decision owner** | Project owner |
| **Recorded** | 2026-11-17 (the owner's direction predates this record; it is recorded here because the review found no ADR — `docs/ARCHITECTURE_REVIEW_PHASE1_2.md` F-02) |
| **Supersedes** | The architecture recommendation of `phase0/reference/Zinc-Cast-Technical-Research-Architecture-Blueprint` §1, §3, §5 (Option A, Flutter-first). The Blueprint stays in place as historical evidence and is not edited. |
| **Related** | `docs/ARCHITECTURE_REVIEW_PHASE1_2.md`, `docs/ARCHITECTURE_REMEDIATION_REPORT.md` |

## 1. Context

Zinc Cast is planned as a mobile browser with web-media discovery, universal casting (DLNA/UPnP first; Chromecast, AirPlay and Fire TV later), a local media library and IPTV (M3U/XMLTV). Android ships first and iOS follows.

The Phase 0 Blueprint recommended **Option A**: Flutter UI with a pure-Dart protocol core. It kept Rust out of the MVP unless one of three triggers fired (reuse of a tested Rust DLNA engine, a measured relay-throughput shortfall, or HLS→TS remuxing in scope). Phase 0 was not signed off. Trigger 1 did not fire, and Trigger 2 was never measured on a physical handset.

The project owner then **explicitly directed** a Rust-first, Android-first architecture with a native Android application. Phases 1 and 2 were built that way. That direction is authorized. This ADR records it, together with the alternatives and trade-offs, so that later readers do not take the Blueprint as the governing decision.

## 2. Decision

1. **Shared core in Rust** (`rust/crates/zinc-core`). It owns protocol logic, parsing of untrusted input, network policy, device registries, cast-session state and, later, persistence. It has no platform, JNI or UI dependencies.
2. **Native Android application in Kotlin.** It owns the UI, lifecycle, Android permissions, `WifiManager.MulticastLock`, and any OS-only API (WebView, MediaStore, foreground services, the Google Cast SDK). The core does not reimplement these.
3. **Bridge: UniFFI** (`rust/crates/zinc-ffi`, UniFFI 0.32.x, proc-macro mode, bindgen built inside the workspace). One interface definition generates Kotlin bindings (Android) and Swift bindings (iOS).
4. **Async runtime: Tokio.** There is exactly one runtime, created and owned by each `Engine` instance. UniFFI's `async_runtime = "tokio"` option is **not** used, because it wraps futures in `async-compat`, which runs a second, global runtime. Exported async functions instead spawn their work onto the engine's runtime and await the `JoinHandle` behind an abort-on-drop guard.
5. **Protocol-neutral casting layer** (`zinc-core::cast`). The interface is small: `CastBackend` plus `RendererSession`. DLNA is the only implementation. Chromecast and AirPlay must later plug in as backends, possibly implemented on the platform side. They are not designed in advance beyond this.
6. **iOS later**, as a native Swift application using the same core through the generated Swift bindings.

## 3. Alternatives considered

| Alternative | Strengths | Weaknesses for Zinc Cast | Outcome |
| :--- | :--- | :--- | :--- |
| **A. Flutter + Dart core** (Phase 0 Blueprint) | One UI codebase; `dart:io` provides UDP and HTTP client/server; least effort for one developer | The browser is the weakest area: the Blueprint itself rates `flutter_inappwebview` as the largest dependency risk. WebView feature depth must be bridged. Relay throughput in Dart was unproven (P0-14 FAIL, Trigger 2 unmeasured). Adopting it now would discard Phases 1–2. | Rejected by owner direction. No later evidence reverses that. |
| **B. Rust core + native UIs** | Memory-safe, fast parsing of untrusted SSDP/XML/M3U/XMLTV; one protocol and data core for both platforms; full native access to WebView, MediaStore and Cast SDK; room for relay or remux work | Two UI codebases once iOS starts; an FFI boundary; cross-compilation; iOS builds need macOS/Xcode | **Selected.** |
| **C. Kotlin Multiplatform core + native UIs** | One language on Android; coroutines end to end. The Blueprint called it the strongest runner-up if the browser became the centre of the product. | Would replace a working, tested Rust core. UDP multicast and HTTP-server support on iOS is less mature than Tokio/hyper. | Not selected. Switching would be a rewrite without a demonstrated technical reason. |
| **D. React Native** | Large ecosystem | No UDP or HTTP server without native modules (Blueprint §4) | Not suitable. |

### Bridge alternatives

| Bridge | Assessment |
| :--- | :--- |
| **Hand-written `jni-rs` + JSON strings** (Phase 1–2) | **Replaced.** Every network call blocked the calling Java thread through a global singleton `Runtime::block_on`. The contract was untyped JSON parsed by a hand-written Kotlin parser (`MiniJson`: no `\uXXXX` decoding, possible infinite loop on malformed input). There were no events and no cancellation, errors were free-form strings matched by substring, and panics in `extern "system"` functions abort the process. The same 17 functions would have had to be written again for iOS. |
| `jni-rs` redesigned (async command + event callback + shared schema) | Viable, and avoids JNA. All of it would still be manual and duplicated for Swift. Kept as the fallback if UniFFI proves unworkable. |
| **UniFFI** | **Selected.** Typed records, enums and errors; `async fn` → Kotlin `suspend` / Swift `async`; objects with explicit lifetime; generated Swift. Verified in the 0.32.2 source: panics are caught on sync calls (`rust_call` → `catch_unwind`) and while polling futures. Cancelling a Kotlin coroutine frees and drops the Rust future (`uniffiRustCallAsync`'s `finally { freeFunc }`). |
| cbindgen + C ABI | Manual on both sides. No advantage over the options above. |

### Runtime alternatives

| Runtime | Assessment |
| :--- | :--- |
| **Tokio** | **Selected.** reqwest/hyper, UDP and timers, and a future GENA callback server and local range server (needed for local-media casting) all run on it, on both Android and iOS. |
| Blocking I/O (`ureq`, threads) | Fails once server-side features arrive (GENA, local media serving). |
| smol / async-std | Smaller ecosystem and no benefit. async-std is discontinued. |

## 4. Rationale

- The hard parts of the product are protocol interoperability and parsing hostile network input: SSDP, UPnP XML, SOAP, and later M3U, XMLTV and HLS manifests. A shared Rust core gives memory-safe, well-tested implementations of these once for both platforms.
- The browser is a central feature. Native WebView access on Android (`shouldInterceptRequest`) and WKWebView on iOS is easier from native UI code than through a cross-platform UI plugin.
- Chromecast (Google Cast SDK) and AirPlay (AVFoundation) are only available as platform SDKs. A native application can host them directly. The core's casting layer must therefore accept backends implemented on the platform side, not assume Rust implements every protocol.

## 5. Consequences and trade-offs

**Benefits**
- One audited implementation of the protocol and parser code for Android and iOS.
- A typed, async, cancellable and event-capable API generated for Kotlin and Swift.
- Native platform capabilities without plugin indirection.

**Costs, accepted**
- Two UI codebases (Kotlin now, Swift later). Rust does not reduce UI work.
- An FFI boundary and code generation step. JNA becomes a runtime dependency on Android (APK size; R8 keep rules required before minification is enabled).
- Cross-compilation for 4 Android ABIs. iOS builds require macOS/Xcode, which the current Linux host does not have.
- Rust traffic is **outside Android's Network Security Configuration**. Network policy (LAN-only control endpoints, no redirects, response caps) is enforced in `zinc-core::net`, not by NSC. TLS trust comes from the OS through `rustls-platform-verifier`, which needs a small Kotlin component and a one-time JNI initialization with an Android `Context` (the only hand-written JNI function remaining).

## 6. Future iOS strategy

1. Generate the Swift bindings from the same `zinc-ffi` library: `rust/scripts/gen-bindings.sh` produces `rust/bindings/swift/`.
2. Build `aarch64-apple-ios` and `aarch64-apple-ios-sim` static libraries into an XCFramework on a macOS host. This is **not verified yet**, because there is no Xcode on the current host.
3. Discovery must work without multicast. The iOS multicast entitlement is granted at Apple's discretion (Blueprint §1), so `Engine::add_renderer_by_location` (manual pairing) is part of the core API from the start.
4. No additional bridge initialization is needed for TLS: `rustls-platform-verifier` uses Security.framework.
5. Any relayed or locally served media stops when the app is suspended. Only direct-URL casting survives backgrounding (Blueprint §1). The core must not assume it controls background execution.

## 7. Revisit if

- UniFFI cannot support a required pattern; fall back to a redesigned `jni-rs` bridge (§3).
- The browser becomes the dominant workload and the team grows; re-evaluate Kotlin Multiplatform for the shared non-protocol logic.
- Physical-handset measurements show that the Rust core's binary size or start-up cost is unacceptable.
