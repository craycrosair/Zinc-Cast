# Zinc Cast — Architecture Remediation Report (Phase 1 + Phase 2 corrections)

| | |
| :--- | :--- |
| **Date** | 2026-11-17 |
| **Implementer** | Claude Code (model Claude Opus 5.5), authorised by the project owner |
| **Input** | `docs/ARCHITECTURE_REVIEW_PHASE1_2.md` (unchanged) |
| **Decision record** | `docs/decisions/ADR-0001-rust-first-android-first.md` |
| **Baseline** | Local git commit `38bbf58` (no remote) and tarball `~/zc-backups/zc-baseline-2026-11-17-pre-remediation.tar.gz` (SHA-256 `6eda43fb…a4590`, includes all 2,568 Phase 0 files) |
| **Result commits** | `735df34` (core) and `8b67b7c` (UniFFI/Android), plus the commit adding this report. All local. Nothing was pushed or sent anywhere. |
| **Scope kept** | No Phase 3 features. Layout, visual design and loading indicator unchanged. Phase 0 evidence unchanged (`git diff 38bbf58 -- phase0` is empty). |

---

## 1. Executive summary

Every confirmed defect from the review is fixed, and each is pinned by an automated regression test:
- **Four runtime-probe defects** (P1–P4).
- **SSDP trust boundary:** discovery replies are now bound to their source.
- **Unused dependency:** `tv-rs-dlna` is removed.
- **TLS:** configured explicitly, using the OS trust store.
- **Cleartext:** the policy now matches its documentation.

The JSON-over-JNI bridge has been **replaced by UniFFI 0.32.2**:
- **Typed and async:** records, enums and errors; `suspend` functions in Kotlin and `async` in Swift.
- **Pull-based events:** consumed as a Kotlin `Flow`.
- **Cancellation:** cancelling a coroutine drops the Rust future and aborts its HTTP request.
- **Explicit lifecycle:** the engine is a normal instance with `shutdown()`, owning a **single** Tokio runtime.

A small protocol-neutral casting layer (`CastBackend` / `RendererSession`) now sits under the engine, with DLNA as its only backend.

**Verification on this Linux host:**
- 66 Rust tests and 6 Kotlin/JVM bridge tests pass.
- `clippy -D warnings`, `cargo fmt`, `cargo audit` (0 vulnerabilities) and `cargo deny` all pass.
- `build.sh` exits 0.
- The 4-ABI Android debug APK builds.

**Not verified:**
- Anything on a physical Android device, on the LG TV, or on iOS. No device is attached, and there is no Xcode or Swift toolchain on this host.

These items are marked **FIXED, RUNTIME VERIFICATION PENDING**, and §9 is the hardware validation plan.

## 2. Skills used

The installed Antigravity community skills were read from `~/.gemini/config/skills/` and used as guidance. Every recommendation was checked against the actual crate sources before use.

| Skill | Applied to |
| :--- | :--- |
| `rust-pro` (`SKILL.md`) | Typed error model with stable codes. FFI safety: no `unsafe` in the workspace, and panics contained by UniFFI's `catch_unwind` and jni's `with_env`. Ownership: `Arc` shared state with no raw pointers (an early raw-pointer draft of the DLNA backend was discarded and rewritten). Clippy `-D warnings`, rustfmt, cargo-audit and cargo-deny. Tests include TLS fixtures and mock servers. |
| `rust-async-patterns` (`SKILL.md`, `resources/implementation-playbook.md`) | `tokio_util::sync::CancellationToken` root and child tokens. `JoinSet` with a `Semaphore` for bounded description fetches. Actor with `mpsc` + `oneshot` (cancellation through `reply.closed()`). `broadcast` events with lag handling, `watch` status. Bounded graceful shutdown. No lock held across `.await`. |

No security-auditor or native-interoperability skill exists in any accessible skills directory. None was installed.

## 3. Findings: status, root cause, fix and tests

Status values: **FIXED AND VERIFIED** (automated tests executed and passing on this host) · **FIXED, RUNTIME VERIFICATION PENDING** (code fixed and host-tested, but the decisive runtime is a device, TV or iOS that is unavailable here) · **NOT FIXED** · **BLOCKED**.

IDs follow the remediation brief. Review IDs are given in brackets.

### F-01 — Blocking JNI/JSON bridge, global engine, no events, cancellation or typed errors [review F-01, F-03, F-10, F-16, F-17]
- **Status:** FIXED, RUNTIME VERIFICATION PENDING (verified on host JVM with the real generated bindings. Not yet run on ART or a device).
- **Root cause:** `ZincEngine::get_instance()` was a static `OnceLock` singleton whose every method called `runtime.block_on`. The 17 hand-written `extern "system"` functions returned JSON strings parsed by a hand-written Kotlin `MiniJson`. Panics could unwind into `extern "system"`, and errors were free text.
- **Fix:**
  - `zinc-core::engine::Engine` is an explicit instance (`new`, `with_backends`, `shutdown`, `Drop`) that owns exactly one multi-threaded Tokio runtime.
  - Every async operation is spawned onto that runtime and awaited through `AbortOnDrop<JoinHandle>`. The returned futures do not depend on any runtime, and dropping one aborts the task.
  - A per-renderer **session actor** is the single writer of playback state, which removes the select-during-cast race.
  - `zinc-ffi` exports the engine through UniFFI. UniFFI's `tokio` feature is deliberately **not** used: it wraps futures in `async-compat`, which starts a second global runtime (verified in `uniffi_macros-0.32.2/src/export/scaffolding.rs:274`).
  - The only hand-written JNI function left is `ZincPlatform.nativeInit(Context)`, needed for TLS trust-store initialisation.
- **Files:** `rust/crates/zinc-core/src/engine/{mod,events,session}.rs`, `src/error.rs`, `src/lib.rs`, `rust/crates/zinc-ffi/**` (new; replaces deleted `rust/crates/zinc-android/**`), `android/app/src/generated/uniffi/com/zinccast/core/zinc_ffi.kt` (generated), `android/app/src/main/java/com/zinccast/app/{MainActivity,ZincApplication}.kt`, `.../core/{ZincPlatform,EngineEvents}.kt`. Deleted: `ZincCore.kt` (MiniJson), `ZincCoreTest.kt`.
- **Tests:** `engine.rs`: `dropping_operation_cancels_rust_work_and_http_request`, `shutdown_cancels_in_flight_operations`, `engine_shutdown_blocking_path`, `event_listener_removal`, `mock_backend_through_engine`. `zinc-ffi`: `error_conversion_is_total_and_codes_match`, `engine_lifecycle_through_ffi_types`. Kotlin `ZincBridgeTest`: all 6 tests.
- **Panic safety** (review F-03) is established from source, not a forced-panic test. UniFFI `rust_call` uses `catch_unwind` (`uniffi_core-0.32.2/src/ffi/rustcalls.rs:207`), future polling is wrapped (`rustfuture/future.rs:96–123`), and the JNI init uses `EnvUnowned::with_env`, which catches panics (`jni-0.22.4/src/env.rs:2153`). No test deliberately panics across the boundary.

### F-02 — False SOAP fault from the word "Fault" [review F-09, probe P1]
- **Status:** FIXED AND VERIFIED.
- **Root cause:** `parse_soap_fault` treated any body containing `Fault` or `UPnPError` as a fault.
- **Fix:** `dlna/soap.rs::parse_response` resolves namespaces (`NsReader`). It reports a fault only if the first element child of `{SOAP-ENV}Body` is `{SOAP-ENV}Fault`, then extracts `faultstring`, `UPnPError/errorCode` and `errorDescription` structurally. DOCTYPE is rejected structurally. `<Fault>` outside the SOAP namespace is not a fault.
- **Related defect found during this work:** quick-xml 0.41 delivers `&lt;`/`&#x7;` as separate `GeneralRef` events. The Phase 2 parsers (and the first draft here) kept only the last text fragment, which truncated escaped DIDL in `TrackMetaData` and names containing entities. `dlna/xmltext.rs::TextBuf` now accumulates fragments, resolves only the 5 predefined entities plus character references, and rejects undeclared entities.
- **Tests:** `soap::tests::fault_word_in_track_uri_is_not_a_fault` (`San_Andreas_Fault.mp4` and "Fault UPnPError" in metadata), `parses_upnp_fault_with_namespaces`, `fault_element_outside_soap_namespace_is_not_a_fault`, `rejects_non_soap_doctype_and_wrong_action`. End to end: `engine.rs::dlna_cast_flow_follows_renderer_state` and Kotlin `suspendCallsCastFlowAndStateFromRenderer` (the mock TrackURI is `San_Andreas_Fault.mp4`).

### F-03 — Untrusted command endpoint [review F-04b, probe P2]
- **Status:** FIXED AND VERIFIED.
- **Root cause:** `resolve_relative_url` returned absolute URLs unchanged, and no policy checked resolved service URLs.
- **Fix:** `net/policy.rs::EndpointPolicy` (explicit per-device trust):
  1. **IP literals only.** DNS names are refused, so nothing is resolved: no DNS rebinding and no host substitution.
  2. **LOCATION must equal the SSDP datagram's source IP.**
  3. **Every service URL**, after `URLBase` and relative resolution, must be on the trusted origin's IP. A foreign `URLBase` simply fails validation.
  4. **Private ranges only:** RFC 1918 or link-local IPv4; loopback only when `allow_loopback` is set, which only tests do.
  5. **Scheme and port:** `http`/`https` only; port 80, 443 or 1024–65535; no user-info.
  6. **Peer check:** each response's actual peer address is checked against the URL's IP (`check_response_peer`).

  A rejected AVTransport makes the whole device invalid. Rejected optional services are dropped and logged. Relative UPnP URLs keep working (`resolves_relative_urls_and_drops_foreign_optional_service`).
- **Tests:** `description::rejects_avtransport_on_unrelated_public_host` (probe P2 input), `rejects_url_base_pointing_to_unrelated_host`, `policy::service_url_must_stay_on_origin_host`, `rejects_public_hostname_ipv6_loopback_and_bad_ports`, `response_peer_must_match`, `network_hardening.rs::description_with_foreign_control_url_is_refused`, `manual_pairing_refuses_names_and_public_hosts`.

### F-04 — Cross-host redirect and oversized response [review F-04c, F-05, probe P3]
- **Status:** FIXED AND VERIFIED.
- **Root cause:** reqwest's default redirect policy (up to 10 hops) and `resp.text()` with no size limit.
- **Fix:** `net/http.rs::LanHttpClient`:
  - **No redirects** (`redirect::Policy::none()`); any 3xx is an `InvalidEndpoint` error. Same-host redirects are refused too: UPnP documents no need for them, and allowing one would let a validated URL be swapped afterwards.
  - **No proxy.**
  - **Timeouts:** connect timeout 3 s, plus total per-request deadlines (description 5 s, SOAP 7 s) covering headers and body.
  - **Size limits:** `Content-Length` above the limit is refused before reading; bodies without a length are read chunk by chunk and abandoned past the cap. Description limit 256 KiB, SOAP limit 128 KiB.
  - **Truncated bodies** map to `RendererUnavailable`.
- **Tests (`tests/network_hardening.rs`):** `cross_host_redirect_is_refused_and_not_followed` (server B on 127.0.0.2 gets **0** hits), `same_host_redirect_is_refused`, `oversized_description_with_content_length_is_refused` (48 MiB, the P3 size), `oversized_chunked_description_is_cut_off` (8 MiB chunked), `oversized_soap_response_is_refused` (end to end through the engine), `slow_response_times_out`, `connection_terminated_mid_response_is_an_error`.

### F-05 — Duplicate-UDN takeover [review F-04d, probe P4]
- **Status:** FIXED AND VERIFIED.
- **Root cause:** `DeviceRegistry::upsert` did an unconditional `insert` keyed by the attacker-supplied UDN.
- **Fix:** `cast/registry.rs::Registry<E>` is generic and shared by all backends. Its rules are deterministic:
  - **Not known:** the device is added.
  - **Live, same address:** the entry is refreshed.
  - **Live, different address:** a **Conflict**. The trusted entry stays unchanged and the engine emits `RendererConflict`; a manual `add_renderer` call fails with `InvalidDevice`.
  - **Expired:** the device is replaced. This is legitimate rediscovery, e.g. a new DHCP lease.

  UDNs are validated (`uuid:` prefix, bounded length and character set). The SSDP `USN` UDN must belong to a device in the description, and an embedded MediaRenderer's identity is used correctly. Sessions keep the endpoints they were opened with, so registry changes never redirect an active session. TTLs use `Instant`, not wall-clock time.
- **Tests:** `registry::duplicate_udn_from_different_source_does_not_take_over` (P4 input), `expired_device_rediscovery_is_accepted`, `same_source_refresh_and_prune`, `description::usn_must_match_a_described_device`, `embedded_media_renderer_supplies_identity`, `discovery.rs::duplicate_udn_from_different_source_is_a_conflict`. That last test runs a real impostor renderer on 127.0.0.3 and verifies it receives **no** commands after the conflict.

### Discovery security — unchecked SSDP replies [review F-04a]
- **Status:** FIXED AND VERIFIED (UDP path tested with a unicast responder; multicast on real Wi-Fi is pending, §9).
- **Fix:**
  - `dlna/ssdp.rs::accept_datagram` captures the datagram source and requires a MediaRenderer (or `ssdp:all`/`uuid:`) search target. It applies `validate_location` with that source, caps header length, and refuses non-UTF-8.
  - The scan caps distinct LOCATIONs (64), retransmits M-SEARCH (3 probes), fetches descriptions concurrently (bounded to 8), and can be cancelled at every await.
  - One `RendererRejected` diagnostic is emitted per offending source.
  - **IPv4 only**, matching the project's SSDP implementation. IPv6 LOCATIONs are refused.
- **Tests:** `ssdp::accept_requires_location_to_match_source`, `accept_rejects_garbage_and_unrelated_targets`, and `discovery.rs::location_must_match_ssdp_source`. That end-to-end test sends a spoofed LOCATION pointing at 127.0.0.2; the victim gets **0** hits, and the M-SEARCH count is ≥ 2.

### F-06 — `tv-rs-dlna`
- **Status:** FIXED AND VERIFIED.
- **Root cause:** It was used only in an uncalled `impl From<tv_rs_dlna::DlnaError>`.
- **Fix:** Removed. `cargo tree -i tv-rs-dlna` matches nothing. The superseded Phase 2 design document now carries a banner pointing to this report.

### F-07 — TLS only through a transitive feature, with bundled roots
- **Status:** FIXED, RUNTIME VERIFICATION PENDING (verified on the Linux host; Android system trust store not yet exercised on a device).
- **Fix:**
  - `zinc-core` now declares `reqwest 0.13.5` with `rustls-no-provider`, plus an explicit `rustls 0.23` using the **ring** provider (already proven to cross-compile with the NDK; aws-lc-rs avoided) and `rustls-platform-verifier 0.7.1`.
  - `net/tls.rs::client_config()` builds the `ClientConfig` with the platform verifier, and `LanHttpClient` installs it through `tls_backend_preconfigured`. It is the same client used for every description and SOAP request, so any `https` endpoint uses this TLS stack.
  - **Root certificates come from the OS** and update with it: Android `X509TrustManager`, iOS Security.framework, the host CA bundle on Linux. `webpki-roots` is **gone** from the dependency tree (`cargo tree -i webpki-roots` matches nothing).
  - Verification is never disabled. The `dangerous()` call in rustls is only the API path for plugging in a custom verifier.
  - Android needs `rustls_platform_verifier::android::init_with_env` (done in `ZincPlatform.init` from `ZincApplication.onCreate`) and the Kotlin component `org.rustls:rustls-platform-verifier`. Gradle pins that component to the version in `Cargo.lock`, the mechanism the crate documents. Its repository is restricted to group `org.rustls`.
  - **No current feature fetches internet HTTPS.** Media URLs are fetched by the TV, not the phone.
- **Tests (`net/http.rs::tls_tests`, real TLS servers using rcgen and tokio-rustls):** `valid_https_endpoint_succeeds` (trusted chain plus matching IP SAN), `untrusted_certificate_is_rejected` (`UnknownIssuer`), `hostname_mismatch_is_rejected` (SAN 10.9.9.9 requested via 127.0.0.1), `production_client_does_not_trust_test_ca`.
- **Bug fixed during testing:** TLS failures first surfaced as `RendererUnavailable`. `std::io::Error::source()` skips its wrapped error, so the TLS cause sat in `io::Error(Other, io::Error(InvalidData, rustls::Error))` without being found. `contains_rustls_error` now unwraps recursively.

### F-08 — Cleartext policy did not match its documentation
- **Status:** FIXED, RUNTIME VERIFICATION PENDING (configuration and build verified; on-device DLNA run pending).
- **Root cause:** `base-config cleartextTrafficPermitted="true"`, while a comment claimed cleartext was restricted to private IPs.
- **Fix:** `res/xml/network_security_config.xml` now sets `cleartextTrafficPermitted="false"`, and its comment states the actual platform facts:
  - NSC governs only the Java/WebView stacks.
  - The app makes no HTTP requests from those stacks.
  - DLNA plain-HTTP traffic goes through Rust sockets, which NSC does not govern, so it is unaffected.
  - NSC `domain-config` cannot express IP ranges.
  - LAN restrictions for Rust traffic are enforced in `net/policy.rs`.
  - A future browser needs its own cleartext decision in its ADR.

### Protocol-independent casting abstraction [review F-11]
- **Status:** FIXED AND VERIFIED.
- **Fix:** `cast/mod.rs` defines `RendererInfo`, `PlaybackState`, `RemoteStatus`, `MediaRequest`, `MediaSupport`, `ScanRequest` and `RendererChange`, plus two object-safe traits: `CastBackend` (scan, add_by_address, expire, renderers, open_session) and `RendererSession` (load, play, pause, stop, seek, status, volume, media_support). `cast/registry.rs` is the generic identity-bound registry. SSDP, SOAP and DIDL stay inside `dlna/`. No speculative Chromecast, AirPlay or Fire TV types exist. The traits only assume that a backend may wrap a platform SDK.
- **Tests:** `engine.rs::MockBackend`/`MockSession`, implemented **outside** the crate, drive the engine (`mock_backend_through_engine`, `event_listener_removal`, shutdown tests).

### Phase 0 device quirks [review F-12]

Changes are limited to what Phase 0 evidenced. Hardware behaviour is not claimed.

| Quirk | Status | What changed | Test |
| :--- | :--- | :--- | :--- |
| Q01: empty metadata → UPnP 714 | FIXED AND VERIFIED (mock) | DIDL-Lite always sent (unchanged) and asserted | `dlna_cast_flow_follows_renderer_state` |
| Q02: HLS accepted though not advertised | FIXED, RUNTIME VERIFICATION PENDING | `.m3u8` now sent as `application/vnd.apple.mpegurl`, the string P0-10 recorded as accepted, instead of the never-tested `application/x-mpegURL`. `GetProtocolInfo` is queried once per session; an unadvertised type emits `MediaSupportAdvisory` but never blocks the cast. | `unadvertised_hls_is_cast_with_advisory`, `media::hls_uses_registered_mime` |
| Q03 (provisional): an https URL → 716 | NOT FIXED (cause unresolved in Phase 0) | No behaviour invented. Hardware plan H-5. | — |
| Q04: TV sends `HEAD` to the relay | N/A: no relay exists (relay is out of scope) | Recorded as a requirement for the future local server | — |
| Q05: seek can latch `LG_TRANSITIONING` | FIXED, RUNTIME VERIFICATION PENDING | Any `*TRANSITIONING*` state maps to `Loading`; unknown states map to `Unknown` instead of keeping a stale state. **Seek is refused unless the renderer reports `PLAYING`/`PAUSED_PLAYBACK`**, which the session checks first with `GetTransportInfo`. After a failed seek the status is re-queried rather than assumed. A renderer stuck loading for longer than `stall_threshold` (default 20 s, a design choice, not measured) emits `PlaybackStalled`. **No automatic recovery**, because Stop + re-load is unverified. | `seek_guard_and_typed_soap_fault`, `latched_transitioning_emits_stall_event`, `actions::seek_guard_follows_q05` |

Also: playback state is no longer optimistic. After `Play` the state stays `Loading` until the renderer reports `PLAYING` (Phase 0 OBS-01 caution).

### Other review items
| Review ID | Status | Note |
| :--- | :--- | :--- |
| F-02 (no ADR) | FIXED AND VERIFIED | `docs/decisions/ADR-0001-rust-first-android-first.md`. Banners added to `ARCHITECTURE.md`, `INTEROP_EVALUATION.md` and `PHASE2_DLNA_DESIGN.md`; `BUILD.md` rewritten. |
| F-13 (discovery reliability) | FIXED, RUNTIME VERIFICATION PENDING | Retransmission, bounded concurrent fetch, `Instant` TTL, cancellation. Wi-Fi interface binding (`IP_MULTICAST_IF` through socket2, with the address supplied by `ZincApplication`'s Wi-Fi `NetworkCallback`) is untested on a device. |
| F-15 (no VCS/CI) | FIXED AND VERIFIED (local) | Local git with baseline and `.gitignore`; `jniLibs` is no longer tracked. `build.sh` is the CI-equivalent pipeline. No hosted CI exists, and no remote was configured, as instructed. |
| F-14 (Android shell) | Partially fixed | Fixed: coroutines, process-scoped engine, no blocking, events. **Not fixed:** `configChanges` retained, `allowBackup="true"`, `targetSdk 35` (lint `OldTargetApi`), no `ACCESS_LOCAL_NETWORK` flow. These are outside this remediation's scope. |
| F-18 (tests) | Partially fixed | 66 Rust and 6 Kotlin tests now. **Not done:** fuzzing or property tests of the SSDP and XML parsers, and instrumented (device) tests. |
| F-19 (minor) | Partially fixed | `build.sh` paths are overridable through env vars. Release minification is still off; keep rules are drafted in `proguard-rules.pro`. |

## 4. UniFFI decisions and validation

| Item | Result | Evidence |
| :--- | :--- | :--- |
| 1. Kotlin binding generation | ✅ | `rust/scripts/gen-bindings.sh` → `android/app/src/generated/uniffi/com/zinccast/core/zinc_ffi.kt` (package from `uniffi.toml`; `cargo-metadata` feature needed for library mode) |
| 2. Swift binding generation | ✅ generated, **not compiled** | `rust/bindings/swift/ZincCore.swift`, `ZincCoreFFI.h`, `ZincCoreFFI.modulemap`: `async throws` methods and a `ZincError` enum. No `swiftc` or Xcode on this host. |
| 3. Async Rust API | ✅ | `pub async fn` on the `ZincEngine` and `EventStream` objects |
| 4. Kotlin coroutines | ✅ | Generated `suspend fun`s. JVM tests run them under `runBlocking`/`async`. |
| 5. Swift async | Generated only | `func scan(durationMs:) async throws` etc. Not executed. |
| 6. Cancellation | ✅ (Rust and JVM) | Kotlin `uniffiRustCallAsync` frees the Rust future in `finally`, and the engine's `AbortOnDrop` then aborts the task. Proven by `dropping_operation_cancels_rust_work_and_http_request` (the server observes the client abort) and Kotlin `coroutineCancellationCancelsRustWork` (the next cast is not blocked behind the cancelled 10 s request). |
| 7. Event delivery and lifecycle | ✅ | **Pull model:** `EventStream.next()` returns the next event or `null`/`nil` when closed. Kotlin wraps it in `ZincEngine.events(): Flow`. Rust never calls into the JVM from its own threads, so there is no JNA thread attachment and no callback lifetime hazard. Contract (documented in `engine/events.rs`): per-producer ordering, bounded queue (256) with an `EventsDropped{count}` event on lag, `unsubscribe()` releases the receiver immediately, and `EngineShutDown` is always the last event. `EventStream.close()` (from UniFFI) frees the native handle, which is why the unsubscribe method is named `unsubscribe`. |
| 8. Tokio compatibility | ✅ | A single engine-owned runtime. UniFFI `tokio` feature **off** (§F-01). Futures are polled from foreign threads without a runtime context, because all I/O runs inside spawned tasks. |
| 9. Android ARM64 build | ✅ | `cargo ndk` release build for arm64-v8a, armeabi-v7a, x86_64 and x86. Android-target `clippy -D warnings` is clean. 64 `uniffi_*` exports plus `Java_com_zinccast_app_core_ZincPlatform_nativeInit`. |

**Limitations and trade-offs**
- **APK size:** JNA adds `libjnidispatch.so` per ABI (116–166 KB each) plus classes.
- **Shutdown blocks briefly:** `shutdown()` blocks for up to 2 s (bounded), so call it off the main thread.
- **Exact pin:** UniFFI is pinned with `=0.32.2`, because bindings and scaffolding must match.
- **Engine is not a singleton:** each `ZincEngine` creates its own runtime. The app creates exactly one, in `ZincApplication`.

## 5. Dependency changes

**Rust, zinc-core**
- **Removed:** `tv-rs-dlna 0.8.0`, `serde`, `serde_json`.
- **Upgraded:** `reqwest` 0.12.28 → 0.13.5, configured with `rustls-no-provider`.
- **Added:** explicit `rustls 0.23.46` (ring), `rustls-platform-verifier 0.7.1`, `socket2 0.6`, `tokio-util 0.7.20`.
- **Dev-only:** `rcgen 0.14.10` (ring), `tokio-rustls 0.26`.

**Rust, zinc-ffi** (new; replaces zinc-android and its `jni 0.21` + `serde_json`)
- `uniffi =0.32.2`.
- Android only: `jni 0.22.4`, `rustls-platform-verifier`, `android_logger 0.15`.
- Host-only `bindgen` feature: `uniffi/cli` and `uniffi/cargo-metadata`.

**Lockfile**
- 159 → 222 entries. The Android build compiles 130 of them (proc-macros included). The rest are host-only bindgen and test tooling.
- `webpki-roots` (bundled roots) is no longer present.

**Android**
- `net.java.dev.jna:jna:5.19.1@aar` (jar for JVM tests).
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0`.
- `androidx.lifecycle:lifecycle-runtime-ktx:2.9.4`.
- `org.rustls:rustls-platform-verifier:0.2.0` (version resolved from Cargo.lock).
- Test-only: `kotlinx-coroutines-test 1.11.0`.

**Audits** (both tools installed during this work with `cargo install --locked` from crates.io)
- **`cargo audit` 0.23.0:**
  - Baseline: 159 crates, 0 vulnerabilities, 0 warnings.
  - Final: 222 crates, **0 vulnerabilities**. One unmaintained warning, RUSTSEC-2026-0374 (`basic-toml`): it reaches the tree only through askama, which uniffi_bindgen uses (host `bindgen` feature only, 0 occurrences in the aarch64-android tree). Recorded with this justification in `rust/.cargo/audit.toml`.
- **`cargo deny` 0.21.0** with `rust/deny.toml`: **advisories ok, bans ok, licenses ok, sources ok**.
  - Licences allowed: MIT, Apache-2.0 (incl. LLVM exception), BSD-3-Clause, ISC, Unicode-3.0, Unlicense, MPL-2.0.
  - Warnings only: duplicate versions of `getrandom` and `syn`.
  - Workspace crates have no licence (owner decision pending).
- **Not audited:** the Gradle/Maven dependencies (no OWASP or Gradle audit tool was run). This is not a complete dependency security audit.

## 6. Exact commands and results

All commands were run on this host on 2026-11-17. `./build.sh` ran end to end with **exit 0** (log: `/tmp/claude-1000/-home-kali-zc/6f7ac99d-2e2e-4ea8-88d8-8428e35ff064/scratchpad/build-final.log`, a temporary scratchpad file).

| Command | Result |
| :--- | :--- |
| `cargo fmt --all --check` | clean |
| `cargo clippy --workspace --all-targets -- -D warnings` | 0 warnings, 0 errors (both previously reported warnings are gone with the rewritten code) |
| `cargo ndk -t arm64-v8a clippy -p zinc-ffi --release -- -D warnings` | clean (covers the Android-only JNI module) |
| `cargo test --workspace` | zinc-core unit **43/43**; `tests/discovery.rs` **3/3**; `tests/engine.rs` **9/9**; `tests/network_hardening.rs` **9/9**; zinc-ffi **2/2**. **Total 66 passed, 0 failed.** |
| `cargo audit` | 0 vulnerabilities (222 crates); 1 justified ignore |
| `cargo deny check` | advisories ok, bans ok, licenses ok, sources ok |
| `rust/scripts/gen-bindings.sh` | Kotlin + Swift generated |
| `cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 -o android/app/src/main/jniLibs build --release -p zinc-ffi` | success |
| `readelf -lW` on 64-bit libs | arm64-v8a and x86_64: all LOAD segments `0x4000`. 32-bit ABIs are `0x1000`: 16 KB page devices are 64-bit only, so the check covers 64-bit only. |
| `gradle cleanTestDebugUnitTest testDebugUnitTest` | `ZincBridgeTest` **6/6 passed** (0 failures, 0 errors, 0 skipped) |
| `gradle assembleDebug` | BUILD SUCCESSFUL |
| `gradle lintDebug` | 0 errors, 90 warnings. The warnings are almost all pre-existing (HardcodedText 28, SetTextI18n 24, UseKtx 23 in the unchanged layout and UI code; GradleDependency 5; OldTargetApi 1). |
| `adb devices` | no device attached; no on-device run |

## 7. Android build result

- **APK:** `/home/kali/zc/android/app/build/outputs/apk/debug/app-debug.apk`, 23,337,036 bytes, SHA-256 `5dfd5ef4d9bba5b751361c42f49d2712b8475c8a1f30750f5de937adb580eb94`.
- **Native libraries:** `libzinc_ffi.so` and `libjnidispatch.so` for all 4 ABIs (arm64 `libzinc_ffi.so` is 4.2 MB packaged).
- **Not run:** the APK has **not** been installed or run on any device or emulator.

## 8. iOS limitations

- **What exists:** Swift bindings (module `ZincCore`, FFI module `ZincCoreFFI`) are generated and checked in. `zinc-ffi` declares `staticlib` for a future XCFramework, and `deny.toml` evaluates the `aarch64-apple-ios` target's dependency graph.
- **Not executed:**
  - iOS compilation of the Rust crates: no `*-apple-ios` Rust target is installed, and `ring` needs Apple's toolchain.
  - Swift compilation of the bindings: there is no `swiftc`.
  - Any iOS runtime test.
- **Unchanged constraints from Phase 0:** the multicast entitlement, the Local Network permission, and suspension of background relay work. `Engine::add_renderer` (manual pairing) exists for the no-multicast case.

## 9. Hardware validation plan (requires a physical Android phone and the LG 43NANO79TND)

None of these have been run. Each must record a log, plus a photo or video of the panel where noted (Phase 0 OBS-01).

| ID | Test | Pass criterion |
| :--- | :--- | :--- |
| H-1 | Install the APK on a physical arm64 phone; launch | `ZincPlatform.init` succeeds and no `UnsatisfiedLinkError`. The diagnostics row shows the core version. |
| H-2 | Scan on Wi-Fi with mobile data on | The LG is discovered. M-SEARCH leaves on Wi-Fi (pcap on the AP or the phone). MulticastLock is held only during the scan (`dumpsys wifi`). |
| H-3 | Cast an MP4 (progressive, HTTP) | `SetAVTransportURI` and `Play` succeed. The app shows PLAYING only after the TV reports it. **Picture visible on the panel.** |
| H-4 | Cast HLS (`.m3u8`, `application/vnd.apple.mpegurl`) | Advisory event shown. Record whether the panel renders, including segment rollover. |
| H-5 | Cast an HTTPS URL served by a project-controlled server with a valid certificate (Q03 / D06 control) | Record 716 or playback. Do not generalise from a single sample. |
| H-6 | Seek while PLAYING; seek while TRANSITIONING | First: effect on the panel recorded. Second: refused client-side with `InvalidState`, and no SOAP `Seek` sent. |
| H-7 | Reproduce the `LG_TRANSITIONING` latch (P0-14 conditions) | `PlaybackStalled` emitted. Then test Stop + re-cast manually and record whether it recovers. |
| H-8 | Rust HTTPS on the device against a public valid certificate and an invalid one | Valid succeeds through the Android trust store; invalid is rejected. This verifies `rustls-platform-verifier` initialisation. |
| H-9 | Spoofed SSDP responder on the LAN (second machine) | Spoofed LOCATION is rejected (`RendererRejected`) and the target host gets no request. |
| H-10 | Rotate the screen and background the app during a scan and during playback | No crash. The scan is cancelled and the lock released. Session state is restored from the process-scoped engine. |

## 10. Remaining risks

1. **No on-device or TV verification yet** (§9). Host JVM tests use the same generated bindings and JNA, but ART, the Android trust-store bridge and real multicast are unproven.
2. **targetSdk 35 and no `ACCESS_LOCAL_NETWORK` design.** The Phase 0 Blueprint reports a Play target-API requirement of 36 and enforcement of local-network permission for target API 37.
3. **Verifier component source.** The Kotlin component of `rustls-platform-verifier` is fetched from the rustls project's GitHub-hosted Maven archive, protected only by the repository's SHA-1 checksums. Consider vendoring the AAR with a pinned SHA-256.
4. **Endpoint policy strictness.** Same-host control URLs on another port are allowed. A real renderer that puts control endpoints on a *different* LAN IP would be rejected. Exceptions should go through a reviewed quirk table, never a global relaxation.
5. **IPv4-only discovery.**
6. **Seek precision:** seek sends whole seconds (REL_TIME `HH:MM:SS`).
7. **Stall threshold:** the 20 s threshold is a design choice, not a measurement.
8. **No fuzzing yet** of the SSDP and XML parsers, which handle untrusted input.
9. **Gradle dependency vulnerabilities are not audited.** The project crates have no licence declared.
10. **Release builds** still disable minification, and the keep rules are untested.

## 11. Recommendation for the next milestone (before Phase 3 features)

1. **Run hardware plan H-1 … H-10** on a physical phone and the LG TV. That turns every "RUNTIME VERIFICATION PENDING" into a recorded result, and closes OBS-01 for direct-URL casting.
2. **Platform currency:**
   - Raise `compileSdk`/`targetSdk` to the current Play requirement.
   - Design the `ACCESS_LOCAL_NETWORK` permission flow.
   - Set `allowBackup`/data-extraction rules before any user data exists.
3. **Parser hardening:** add `cargo-fuzz` targets for `parse_ssdp_response`, `parse_description` and `soap::parse_response`, and property tests for URL resolution and the policy.
4. **Release pipeline:** enable R8 with the drafted keep rules, verify a release APK, and vendor or pin the verifier AAR by hash.
5. **iOS feasibility spike** on a macOS host: build `aarch64-apple-ios` and the simulator target, wrap them in an XCFramework, and run one Swift test against `ZincCore` (scan, cast, cancel, events).
6. **Then Phase 3** on this foundation, with the browser-cleartext and persistence-owner decisions recorded as ADR-0002/0003 first.
