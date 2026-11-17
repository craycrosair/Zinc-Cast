# Zinc Cast — Independent Architecture Review: Phase 1 + Phase 2

| | |
| :--- | :--- |
| **Reviewer** | Claude Code (independent review; model Claude Opus 5.5. The first part of the session ran as Claude Fable 5.2) |
| **Date** | 2026-11-17 |
| **Scope** | `rust/` workspace, `android/` project, `build.sh`, `docs/`, `phase0/` (read-only reference) |
| **Change control** | Review only. No application code, build file or Phase 0 artefact was modified. This file is the only file created in the project tree. |
| **Verdict** | **B. APPROVE WITH CONDITIONS** (see §19) |

---

## 0. Method and skills used

**Skills read and applied.** These are Antigravity-installed community skills, read from `~/.gemini/config/skills/` and used as guidance only. Every recommendation below was checked against the actual code.

| Skill | File read | Applied to |
| :--- | :--- | :--- |
| `rust-pro` | `rust-pro/SKILL.md` | Ownership/type design, error handling, FFI safety, testing (proptest/fuzzing), tooling (clippy, cargo-audit/deny) |
| `rust-async-patterns` | `rust-async-patterns/SKILL.md`, `resources/implementation-playbook.md` | Runtime use, cancellation (`CancellationToken`), channels/actors, bounded concurrency, graceful shutdown |

**Skills not available.** I found no `security-auditor` skill and no native-interop skill in any accessible directory (`~/.claude/skills`, `~/.gemini/config/skills`, `~/.agents`). The security review in §10 is my own analysis and does not follow a skill. No skills were installed.

**Evidence base.** I read every Rust and Kotlin source file, every manifest and Gradle file, and `docs/*.md`. From Phase 0 I read the Blueprint (§1, §3, §4, §5, §16), `BATCH_FINAL_REPORT.md` and `results/quirks.md`. I ran the tests, clippy, rustfmt, a Gradle build and four runtime probes (§18).

---

## 1. Executive verdict

**APPROVE WITH CONDITIONS.**

The basic structure is sound and should be kept. It has a platform-free Rust core crate (`zinc-core`), a separate bridge crate (`zinc-android`) and a native Kotlin shell. The code builds for 4 Android ABIs with verified 16 KB alignment, has no `unsafe`, passes all its tests and is rustfmt-clean. Nothing found here justifies a rewrite.

The **interfaces** built on that structure will not scale to the planned product as they stand, and some security boundaries are missing:

1. **The bridge/engine API is synchronous and blocking.** Every operation is a `Runtime::block_on` behind a global singleton. Results come back as hand-parsed JSON. There are no events, no cancellation and no typed errors. Every feature added on top of this API raises the cost of replacing it later. **This must be redesigned before Phase 3.**
2. **SSDP and description handling trust the network.** LOCATION is not bound to the responding host, redirects are followed, response bodies are unbounded, control URLs may point at any host, and a UDN can be overwritten by another device. Three of these were confirmed with runtime probes.
3. **Documentation does not match the implementation in three places.** The DLNA dependency is not used as described, the cleartext policy is not bounded as described, and JSON-over-JNI is not "type safe".
4. **The Rust-first / Android-first direction was authorized by the project owner, but no formal ADR records it.** The Phase 0 Blueprint recommends a different option, so the repository should record the decision.

---

## 2. Current architecture (as implemented)

```
┌──────────────────────────── Android app (Kotlin, single Activity) ───────────────────────────┐
│ MainActivity ── single-thread Executor ──► ZincCore (object) ──► MiniJson (hand-written)      │
│      │                                         │  17 × external fun nativeXxx(): String       │
│ MulticastLockManager (global object)           │                                              │
│ network_security_config: base-config cleartext=true (applies to Java stack only)              │
└────────────────────────────────────────────────┼──────────────────────────────────────────────┘
                                   JNI (jni 0.21) │  blocking call; JSON string out
┌────────────────────────────────────────────────▼──────────────────────────────────────────────┐
│ zinc-android (cdylib, lib name "zinc_core")  — 17 extern "system" fns, no catch_unwind         │
└────────────────────────────────────────────────┬──────────────────────────────────────────────┘
                                                 │ sync Rust API
┌────────────────────────────────────────────────▼──────────────────────────────────────────────┐
│ zinc-core                                                                                     │
│  engine::ZincEngine  static OnceLock singleton; owns Tokio multi-thread runtime (2 workers);  │
│                      every method = runtime.block_on(...)                                     │
│  discovery::{ssdp, description, registry, DiscoveryManager}  (own SSDP + quick-xml parser)    │
│  dlna::{DlnaPlayer, av_transport, types}                     (own SOAP client)                │
│  media::ValidatedMediaUrl                                    (URL check, MIME, DIDL-Lite)     │
│  error::DlnaCoreError                                        (crate-wide, String payloads)    │
│  deps: tokio, reqwest(no default features), quick-xml, url, serde, thiserror, log,            │
│        tv-rs-dlna (used ONLY for an error-type conversion; see F-06)                          │
└───────────────────────────────────────────────────────────────────────────────────────────────┘
Network: phone ──UDP M-SEARCH──► 239.255.255.250:1900 ; phone ──HTTP GET/POST (reqwest)──► TV
```

There are no events in the other direction (Rust to Kotlin), no GENA, no local HTTP server and no persistence.

---

## 3. Phase 1 assessment — Foundation

| Aspect | Finding |
| :--- | :--- |
| Workspace split | Good. `zinc-core` has no JNI/Android imports. Bridge isolated in `zinc-android`. |
| ABI packaging | 4 ABIs built with `cargo ndk`. I checked `readelf -lW` on arm64: every `LOAD` segment is aligned to `0x4000`. Libraries are committed to `src/main/jniLibs` unstripped (`file`: "not stripped", 5.5 MB arm64). |
| Toolchain | rustc/cargo 1.100.0, NDK r28c, AGP 9.3.1, Gradle 9.5.0, JDK 21. `build.sh` hardcodes absolute paths and calls a Gradle distribution directly instead of `./gradlew`. |
| Diagnostics | `ping`, `format_greeting` and `get_core_info` are fine as smoke tests but should not grow into the product API. |
| Naming | The `zinc-android` crate produces `libzinc_core.so`, which clashes with the `zinc-core` crate name. Low severity, but confusing. |
| Process | **The workspace is not a git repository.** There is no history, no diffs between phases and no CI. See F-15. |

Phase 1 achieved its foundation goals.

## 4. Phase 2 assessment — DLNA core

Phase 2 provides a small control point that works against mocks: an SSDP M-SEARCH, description parsing that resolves `URLBase` and relative URLs, a TTL registry, SOAP SetAVTransportURI/Play/Pause/Stop/Seek/GetTransportInfo/GetPositionInfo/Get/SetVolume, and DIDL-Lite metadata with XML escaping.

Weaknesses:

- **Discovery is one-shot.** It sends a single probe; `DiscoveryConfig::probe_retries` is never read. Description fetches run sequentially with a 5 s timeout each, so the user's timeout does not bound total discovery time.
- **Playback state is optimistic.** After `Play` returns HTTP 200, `cast_url` sets `Playing`. Phase 0 (OBS-01) warns that a SOAP state is not a picture on screen.
- **The Phase 0 quirks are not implemented** (§9.3).
- **There is no Phase 2 evidence against real hardware** in the workspace. All Phase 2 tests use mocks or loopback.
- **The documentation misdescribes the implementation** (F-06, F-08).

---

## 5. Rust architecture assessment

**Strengths.** Clear module boundaries (discovery / dlna / media). No `unsafe`. No lock is held across an `.await`, because every `RwLock` guard is scoped before the network call. XML output is escaped. `thiserror` errors. `quick-xml` is a sound parser choice (it does not resolve external entities).

**Weaknesses.**

- **F-01 Engine shape.** The code uses a global `OnceLock<ZincEngine>`, a runtime that is never shut down, and `block_on` per call. This makes the core untestable as an instance and hard to reset. It also cannot push events.
- **F-10 Error model.** `DlnaCoreError` is the error for the whole crate, even for future non-DLNA features. It derives `Clone + PartialEq`, which forces every source error into a `String` and loses `io::ErrorKind`. Only `to_string()` crosses the FFI, so Kotlin can only match on substrings (`ZincCoreTest.testSelectNonExistentDevice` does exactly that). Separately, `send_soap_action` reports `Timeout(5s)` while the client timeout is 7 s.
- **Silent failures.** `get_volume` returns 0 when the reply cannot be parsed. `extract_string` in the bridge turns a JNI error into `""`. `reqwest::Client::builder().build().unwrap_or_default()` quietly drops the configured timeout if the build fails.
- **Domain model.** `DiscoveredDevice` is DLNA-specific and doubles as the UI DTO. There is no protocol-neutral `CastTarget` (F-11).
- **Time.** The TTL uses `SystemTime` (wall clock), so a clock change on the phone expires or extends every device. Use `Instant`.
- `parse_device_description` takes the first `friendlyName`/`UDN` in document order, which is the root device. Services are collected across embedded devices. This works for common TVs but is not modelled explicitly.

## 6. Android architecture assessment

- **Single Activity holds all logic** (407 lines). Work runs on one `Executor` whose lambdas capture the Activity, and results are posted to it after it may be destroyed. `android:configChanges="orientation|screenSize"` avoids recreation instead of using a `ViewModel`. Acceptable for a probe UI, **not** as the base for the product UI. Target: ViewModel + coroutines/Flow, Jetpack Compose (or Views), a process-scoped session/discovery owner, and a foreground service for active cast sessions.
- **Head-of-line blocking.** One worker thread serves discovery, cast and transport. A Pause tapped during a scan waits for the whole scan, including every 5 s description timeout.
- **Seek uses UI text as data.** `parseDurationFromLabel()` reads the duration back from the `mm:ss` label.
- **MulticastLock.** `MulticastLockManager` is used correctly: acquired on the worker thread, released in `finally`, `onStop` and `onDestroy`, `setReferenceCounted(false)`. Holding it only during scans means passive `NOTIFY`/`byebye` listening is impossible. That is a valid choice, but it should be documented. Ownership should move to the process-scoped discovery service.
- **Manifest and SDK.** `allowBackup="true"` with no data-extraction rules matters once history, bookmarks and cookies exist. `targetSdk = 35`. The Phase 0 Blueprint (§1, marked [Verified] there, not re-verified by me) states that Play currently requires target API 36, and that API 37 requires `ACCESS_LOCAL_NETWORK` for all LAN traffic. No permission flow exists yet.
- **Release build.** `isMinifyEnabled = false`.
- **Lint.** `lintDebug` could not run offline (see §18).

## 7. Rust ↔ Android interoperability assessment

| Claim in docs | Actual |
| :--- | :--- |
| "Clean JSON-based communication … ensures type safety" (PHASE2 §1) | The JSON is stringly typed and parsed by a hand-written `MiniJson`. A renamed field silently becomes a default (`"Unknown Renderer"`, `0`, `null`). There is no schema shared between Rust and Kotlin. `MiniJson` does not decode `\uXXXX` escapes, and `parseObject` can loop forever on malformed input (it does not advance when a key does not start with `"`). Rust currently only emits valid JSON, so the infinite loop is latent. |
| "catches errors, and guarantees memory safety across the boundary" (ARCH §2.2) | There is **no `catch_unwind`**. Panics can occur at the boundary: `to_jstring` calls `.expect`, `ZincEngine::get_instance` calls `.expect` on runtime build, and many `.unwrap()`/`.expect("Registry lock poisoned")` calls sit on locks. Since Rust 1.81 a panic that unwinds out of an `extern "C"`/`"system"` function **aborts the process**. **F-03.** |

**Blocking JNI calls (F-01).** Every `native*` function blocks the calling Java thread until the network finishes. Worst cases:

- `nativeStartDiscovery`: the timeout (1–10 s) plus 5 s for every unreachable LOCATION.
- `nativeCastUrl`: two SOAP calls, up to 7 s each.

A call from the main thread would ANR. The Activity currently avoids this only by convention.

**Bridge choice.** The direct `jni-rs` choice in `INTEROP_EVALUATION.md` was reasonable for Phase 1. One argument in it is weak: UniFFI's bindgen can be built as a binary inside the workspace, which removes the "CLI version skew" problem. The other trade-off, the JNA runtime cost, is real. With iOS planned, the deciding factor is that one interface definition should serve Kotlin (`suspend`/`Flow`) and Swift (`async`), with typed records, enums, errors and callback interfaces for events. See §14 and §15.

## 8. Async / concurrency assessment

- **Tokio is the right runtime and should be kept.** The product needs an async HTTP client, UDP, a GENA callback server and a local range server for local-media casting (Blueprint §1 finding 3). Tokio and hyper cover all four and run on Android and iOS. A purely blocking design (for example, `ureq`) would fail once server-side features arrive. smol/async-std have a smaller ecosystem and no advantage here.
- **The problem is how the runtime is used, not which runtime it is.**
  - `block_on` per call means callers cannot run operations concurrently or cancel them.
  - The custom `discovery::CancellationToken` is an `AtomicBool`. It is checked only between datagrams, never awaited, and is passed as `None` from the engine, so it is never reachable from Kotlin.
  - Description fetches are sequential and should use `buffer_unordered(n)`.
  - The runtime is never shut down.
- **Race conditions.** `DlnaPlayer` keeps `selected_device` and `status` in separate `RwLock`s and updates them in several steps. If `select_device` runs while `cast_url` is in flight, the status is reset, and the old cast then marks the new device as `Playing`. Android currently serializes calls on one executor, so this is latent, but the core API does not guarantee ordering. **Correction:** give each cast session an actor (one task owns the state, commands arrive over `mpsc`, state is published over `watch`/`broadcast`). This also gives GENA events and polling a single place to write state.
- **Resource leaks.** The UDP socket and HTTP clients are dropped correctly. Nothing leaks per call.

## 9. DLNA architecture assessment

### 9.1 Protocol coverage
- **Present:** M-SEARCH, description parsing, AVTransport basics, RenderingControl volume.
- **Missing, all required for a production control point:** retransmission, `NOTIFY`/`byebye` handling, GENA eventing, `ConnectionManager:GetProtocolInfo` capability detection (the URL is parsed but dropped and never stored on `DiscoveredDevice`), DLNA `protocolInfo` 4th-field flags (`DLNA.ORG_PN/OP/FLAGS`), interface binding, and a per-vendor quirk table.

### 9.2 Dependency choice — own implementation vs crates
`PHASE2_DLNA_DESIGN.md` §2 says `tv-rs-dlna` was selected for its SOAP actions, DIDL builder and mock receiver. **The code does not use any of these** (F-06). The team actually wrote its own implementation, about 1,000 lines. I recommend keeping it: it is small, readable, tested against mocks, and a control point is easier to adapt to vendor quirks when the team owns it. `rupnp` is a reasonable reference but not needed. The documentation must be corrected to say what was actually done.

### 9.3 Phase 0 device-quirk implementation assessment
Compared against `phase0/results/quirks.md` (LG 43NANO79TND):

| Quirk | Phase 2 status |
| :--- | :--- |
| Q01: empty `CurrentURIMetaData` → 714 | **Handled.** DIDL-Lite is always sent, with `protocolInfo` built from the MIME type. |
| Q02: HLS not in Sink list, but accepted | **Not handled.** There is no GetProtocolInfo, so there is no capability check. `.m3u8` is sent as `application/x-mpegURL`. Phase 0 recorded `application/vnd.apple.mpegurl` in its Sink analysis. Phase 2 does not record which MIME string the LG accepts. |
| Q03 (provisional): an https URL → 716 | **Not handled.** There is no warning or fallback for https media, and the cause is still open. |
| Q04: TV sends `HEAD` to the relay | **Not applicable yet.** There is no relay or local server. It must be a requirement of the future server. |
| Q05: Seek can latch the renderer in `LG_TRANSITIONING` | **Not handled.** `refresh_status` maps unknown states with `_ => {}`, keeping the previous state. A latched TV keeps showing the old state (for example, `Playing`). There is no detection of a stuck transition and no recovery (Stop + reload). |

**Conclusion.** Phase 0 renderer knowledge has not been carried into the code. Add a `quirks` module keyed by manufacturer/model/server string, starting with Q02/Q05 handling and vendor-state mapping.

## 10. Security assessment

### 10.1 Runtime-probe-confirmed defects

The probes are in `/tmp/claude-1000/-home-kali-zc/6f7ac99d-2e2e-4ea8-88d8-8428e35ff064/scratchpad/probe/tests/probes.rs`. This is a scratch crate that depends on `zinc-core` by path, is built with `--offline` into its own target directory, and is outside the project tree. It is temporary and may be cleared on reboot; the procedures below are enough to rebuild it. The command used was:
`CARGO_TARGET_DIR=<scratch>/target cargo test --offline -- --nocapture --test-threads=1` → **4 passed**. Each probe asserts that the defect is present, so "passed" means "defect reproduced".

#### P1 / F-09 — False UPnP fault on a successful response
- **Defect.** A successful `GetPositionInfo` response is reported as a fault when any text in it contains the substring `Fault` or `UPnPError`.
- **Location.** `rust/crates/zinc-core/src/dlna/av_transport.rs`, `parse_soap_fault()`, called by `parse_get_position_info_response()` and `parse_get_transport_info_response()`.
- **Reproduction.** Call `parse_get_position_info_response` on a well-formed `GetPositionInfoResponse` whose `<TrackURI>` is `http://nas/San_Andreas_Fault.mp4`.
- **Probe evidence.** `P1 result: Err(UpnpFault("Unknown UPnP SOAP Fault"))`.
- **Root cause.** `parse_soap_fault` uses `xml.contains("Fault") || xml.contains("UPnPError")` on the raw document instead of checking for a `s:Fault` element inside `s:Body`. With no `errorCode` or `faultstring`, it falls back to "Unknown UPnP SOAP Fault".
- **Severity.** **MEDIUM.** Any media whose URI, title or `TrackMetaData` contains "Fault" breaks status refresh permanently for that item.
- **Correction.** Detect a fault structurally: the first child element of `Body` is `Fault`. Better still, detect faults only on HTTP 500, as UPnP specifies. Add a regression test.
- **Blocks further development?** No. Fix within the Phase 2 remediation.

#### P2 / F-04b — Control URLs may point to any host
- **Defect.** A device description can direct the app's SOAP commands to any host, including one other than the device that served the description.
- **Location.** `discovery/description.rs`, `resolve_relative_url()` returns absolute URLs unchanged. `parse_device_description()` accepts them.
- **Reproduction.** Parse a description fetched from `http://192.168.1.45:1073/desc.xml` whose AVTransport `<controlURL>` is `http://203.0.113.9:80/evil`.
- **Probe evidence.** `P2 control url: Some("http://203.0.113.9:80/evil")`.
- **Root cause.** No same-origin or private-address policy on resolved service URLs.
- **Severity.** **HIGH**, combined with F-04a. A spoofed device makes the phone send POSTs with user media URLs, which can carry signed tokens, to an arbitrary internet or LAN host.
- **Correction.** Require control/event URLs to resolve to the same host as LOCATION, or at minimum to a private/link-local address. Allow vendor exceptions only through the quirk table.
- **Blocks further development?** Not by itself, but it must be fixed before any public or beta release and before GENA (which adds inbound callbacks).

#### P3 / F-04c + F-05 — Cross-host redirect followed; unbounded body accepted
- **Defect.** Fetching a description follows HTTP redirects to a different host and reads a body of any size into memory.
- **Location.** `discovery/mod.rs`, `DiscoveryManager::new()` (reqwest default redirect policy) and `fetch_and_parse_description()` (`resp.text()` with no limit). The same unbounded read exists in `dlna/av_transport.rs` `send_soap_action()`, but that was not probed.
- **Reproduction.** Server A on 127.0.0.1 answers `302 Location: http://<server B>/x`. Server B returns 200 with a valid description followed by a 48 MiB XML comment. Call `fetch_and_parse_description("http://<A>/desc.xml")`.
- **Probe evidence.** `P3 redirect hits on B=1 ok=true elapsed=290.721805ms`. The redirect was followed and the 48 MiB body was accepted and parsed.
- **Root cause.** reqwest's default policy follows up to 10 redirects. There is no `Content-Length` check and no streaming cap.
- **Severity.** **HIGH.** Any LAN host can cause SSRF from the phone (for example, to the router admin page or to services on the phone's loopback). It can also make the phone allocate large amounts of memory. On a 2–4 GB phone, a multi-hundred-MB body is an OOM kill.
- **Correction.** `redirect::Policy::none()` for description and SOAP clients. Reject bodies with `Content-Length` over the cap and read with a streaming cap (suggested: 256 KiB for descriptions, 64 KiB for SOAP). Bound the number of concurrent fetches.
- **Blocks further development?** It blocks release, not development. Schedule it with F-04 before Phase 3.

#### P4 / F-04d — UDN collision overwrites an existing device
- **Defect.** A second device announcing the same UDN replaces the stored record, including its control URL.
- **Location.** `discovery/registry.rs`, `DeviceRegistry::upsert()` (an unconditional `HashMap::insert` keyed by the UDN). The UDN is taken from the attacker-supplied description.
- **Reproduction.** `upsert` the device `uuid:tv` with AVTransport `http://192.168.1.45/avt`, then `upsert` `uuid:tv` again with `http://192.168.1.66/attacker`.
- **Probe evidence.** `P4 avt now: Some("http://192.168.1.66/attacker")`.
- **Root cause.** Identity is trusted from content. There is no binding of a UDN to its first-seen host or LOCATION.
- **Severity.** **MEDIUM.** It is LAN-adjacent and needs a spoofer, but it silently redirects casting for a device the user already selected. In addition, `DlnaPlayer` keeps a snapshot of the selected device, so a legitimate IP change is not picked up either.
- **Correction.** Bind a UDN to its LOCATION host. When the same UDN appears from a different host, either keep both entries flagged as a conflict or require the new host to match the SSDP source. Refresh the selected device from the registry by UDN before each command.
- **Blocks further development?** No.

### 10.2 Other security findings (from code review, not probed)

- **F-04a — SSDP LOCATION is unvalidated (HIGH).** `DiscoveryManager::run_discovery()` discards the datagram's source address (`Ok(Ok((len, _addr)))`) and fetches whatever `LOCATION` contains: any scheme, host or port. Any host that can send a UDP datagram to the ephemeral port can make the phone issue GETs anywhere. **Correction:** require the LOCATION host to equal the UDP source IP, require `http` and a private, link-local or loopback-excluded address, and cap the number of accepted responses per scan. This is the root that P2–P4 build on.
- **F-07 — TLS / root certificates (HIGH).** `zinc-core` declares `reqwest` with `default-features = false`, which means no TLS. `cargo tree -e features -i rustls` shows that TLS is enabled **only** because `tv-rs-dlna` turns on `reqwest/rustls-tls` (which pulls in `rustls-tls-webpki-roots`) through Cargo feature unification. Consequences:
  - Removing the unused dependency (F-06) would silently remove HTTPS support.
  - Rust HTTP uses a **bundled Mozilla root set (`webpki-roots`)**, not the Android system trust store. It ignores Android Network Security Config, user/enterprise CAs and any pinning configured there.

  This is acceptable for LAN SOAP. It is wrong for future browser downloads, IPTV playlists and EPG fetched by the core. **Correction:** declare TLS explicitly in `zinc-core`. Use `rustls-platform-verifier` (or reqwest's equivalent feature) so Android and iOS use system trust. Document that Rust traffic is outside NSC.
- **F-08 — Cleartext policy does not match its documentation (HIGH, documentation integrity).** The comment in `res/xml/network_security_config.xml` and PHASE2 §5.3 say cleartext is "explicitly bounded to local private IP addresses". The actual file has `<base-config cleartextTrafficPermitted="true">` and **no domain restrictions**. NSC also does not apply to Rust sockets, so the file governs only Java/WebView traffic. **Correction:** fix the comment and documentation now. Decide on the browser's cleartext policy in the browser-phase ADR (a browser realistically needs http). Enforce the LAN-only rule for SOAP inside Rust (F-04).
- **XML / XXE (LOW).** `quick-xml` does not expand external or custom entities; `unescape` errors on unknown entities. The `<!DOCTYPE`/`<!ENTITY` substring rejection in `parse_device_description` is case-sensitive, but no bypass is exploitable because the parser never resolves entities anyway. It is defence in depth only. The same substring-matching weakness as P1 means a legitimate description containing a DOCTYPE is rejected. That is acceptable.
- **SOAP construction (OK).** URLs and DIDL are XML-escaped (DIDL is escaped twice, which is correct for `CurrentURIMetaData`). Action names and URNs are constants. No injection found.
- **Media URL handling (OK for its scope).** Only http/https with a host is accepted. Query strings are preserved exactly. `detect_mime_type` falls back to `video/mp4` for unknown extensions; see Q02.
- **Android permissions (OK now).** Only `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` and `CHANGE_WIFI_MULTICAST_STATE` are declared, which is the minimum. A future `ACCESS_LOCAL_NETWORK` flow is needed (§6).
- **Multicast interface (MEDIUM, reliability).** The socket binds to `0.0.0.0:0` with no `IP_MULTICAST_IF` or Android `Network.bindSocket`. On a phone with Wi-Fi plus mobile data or a VPN, the M-SEARCH can leave on the wrong interface. The kernel's choice is not controlled.

---

## 11. Future iOS compatibility assessment

**iOS target compilation: NOT EXECUTED.** The installed Rust targets are `aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android`, `x86_64-linux-android` and `x86_64-unknown-linux-gnu`. No `*-apple-ios` target is installed. Installing one was not authorized, and linking for iOS needs Xcode, which this Linux host does not have. **iOS compatibility of `zinc-core` is therefore unverified.**

Assessment from the code:

- `zinc-core` has no Android or JNI imports. Its dependencies (tokio, reqwest+rustls, quick-xml, url, serde) are commonly built for iOS. `ring` needs the Apple toolchain. Confidence that it would compile is reasonable, but it has not been demonstrated.
- **Not reusable on iOS:** the JSON-over-JNI bridge and `MiniJson`. An iOS bridge would duplicate all 17 functions, which argues for a single generated bridge (§15).
- **Platform constraints that drive the design (Blueprint §1, [Verified] there):**
  - Sending multicast needs the restricted `com.apple.developer.networking.multicast` entitlement. Manual-IP pairing must be a first-class path, so the core API must accept "add device by IP/LOCATION".
  - iOS Local Network permission.
  - Relayed sessions stop when the app is suspended.
  - WKWebView cannot intercept sub-resource requests.

  None of these needs a core rewrite, provided discovery is pluggable (an SSDP source *or* a manual source) and the core does not assume it controls background execution.
- `block_on` in a singleton would be just as wrong on iOS (main-thread hangs). The F-01 redesign benefits both platforms.

## 12. Future product scalability assessment

| Area | What belongs in Rust core | What must be native | Gaps in current architecture |
| :--- | :--- | :--- | :--- |
| **Browser** (tabs, history, bookmarks, downloads, media discovery) | URL classification, media-candidate rules, HLS/DASH manifest parsing, history/bookmark storage, download engine (optional) | WebView/WKWebView, request interception (Android only), tab lifecycle, DownloadManager/WorkManager/background URLSession, cookies | No storage layer. No event channel for "media found" notifications. TLS trust (F-07). |
| **Universal casting** | `CastTarget`/`CastSession` abstraction, capability model, DLNA implementation, session state machine | Chromecast (Google Cast SDK is the supported sender path on Android and iOS), AirPlay (iOS `AVRoutePicker`; no supported Android sender), Fire TV (verify the protocol: DIAL/DLNA vs Amazon SDK) | **No protocol-neutral abstraction** (F-11). Core assumes it implements every target; Chromecast and AirPlay must be **platform-provided targets** registered into a core session manager through callback interfaces. |
| **Local media** | Local HTTP range server (also handles Q04 HEAD), DLNA profile mapping, library index | MediaStore / Photos access, picker, foreground service | No server component. Will need hyper/axum on the existing Tokio runtime; it must bind to the Wi-Fi address only (Blueprint §3). |
| **IPTV** | M3U/M3U8 and XMLTV streaming parsers (large, untrusted input, which suits Rust and quick-xml), EPG storage/query, channel model | Playback (Media3/ExoPlayer, AVPlayer), UI | Persistence owner undecided. |
| **Persistence** | Recommended: one SQLite owner in Rust (e.g. `rusqlite` with bundled SQLite) so Android and iOS share the schema and migrations | Platform secure storage for secrets | Not designed. Needs an ADR before the first stateful feature. |

The current architecture *can* grow into this scope **once** F-01 (async/event bridge), F-11 (cast abstraction) and the persistence decision are made. Without them, each feature would add another blocking JSON function, and the bridge would become the main obstacle to growth.

## 13. Dependency evaluation

| Dependency | Verdict |
| :--- | :--- |
| `tokio 1.54` | Keep. |
| `reqwest 0.12.28` | Keep. Declare TLS features explicitly (F-07), set redirect policy and body caps (F-04/F-05). |
| `quick-xml 0.41` | Keep. Consider `serde` deserialization or a small typed reader in place of repeated `extract_xml_tag_value` full re-scans. |
| `url 2.5`, `serde`, `serde_json`, `thiserror 2`, `log` | Keep. On Android, `log` has no logger installed, so all Rust logs are currently discarded. Add `android_logger` (or `tracing` + `tracing-android`) in the bridge crate. |
| `tv-rs-dlna 0.8.0` (MIT, `github.com/Zakarialabib/tv-rs`) | **Remove (F-06).** It is used only in `error.rs` for `impl From<tv_rs_dlna::DlnaError>`, which nothing calls. It adds supply-chain surface (async-trait, a TLS stack) and is the only source of TLS (F-07). PHASE2 §2 overstates its role. Its "actively maintained" claim was not verified by me. |
| `jni 0.21` | Fine while jni-rs remains the bridge. Superseded if UniFFI is adopted. |

**Licensing (based on `cargo metadata` license fields only; not a legal review).** 159 packages, all permissive: MIT/Apache-2.0 variants, ISC, BSD-3-Clause, Zlib, Unlicense-or-MIT, BSL-1.0 (dual), Unicode-3.0 (icu/zerovec family), and CDLA-Permissive-2.0 (`webpki-roots` data). `r-efi` offers LGPL-2.1 only as one *option* alongside MIT/Apache. The two packages without a license field are the project's own crates. **The project crates have no license declared**; decide on one. Android Gradle dependencies (androidx core/appcompat, material, junit) were not license-scanned.

**Security advisories: NOT AUDITED.** `cargo-audit`, `cargo-deny` and `cargo-geiger` are **not installed** and were not run. No vulnerability-database check was done on the 159 crates or on the Gradle dependencies. **This review does not include a dependency security audit.**

## 14. Comparison of realistic architectural alternatives

| Alternative | For | Against | Assessment |
| :--- | :--- | :--- | :--- |
| **A. Flutter + Dart core** (Phase 0 Blueprint recommendation) | One UI codebase. `dart:io` covers UDP, HTTP client and server. Lowest effort for a solo developer. | Browser is the weakest area (`flutter_inappwebview` maintenance risk; Blueprint §1 finding 5). Phase 0 was not signed off (P0-14 relay throughput FAIL; Trigger 2 unmeasured). Would discard Phase 1/2. | Not worth switching to now. The owner chose differently, and no technical failure of the current approach was shown. |
| **B. Rust core + native UIs** (current, owner-directed) | Memory-safe parsers of untrusted input. One protocol/data core for both platforms. Native WebView/MediaStore/Cast SDK access. Headroom for relay or remux. | Two UI codebases once iOS starts. FFI boundary. Cross-compilation. The Blueprint warns about iOS builds from Windows; this host is Linux and cannot build iOS either. | **Sound if the bridge and core APIs are fixed** (F-01, F-11). Recommended to continue. |
| **C. Kotlin Multiplatform core + native UIs** | Single language on Android. Coroutines/Flow end to end. Blueprint names it the "strongest runner-up" if the browser becomes the centre of the product. | Would replace the working Rust core. Ktor/KMP networking on iOS is less mature than Tokio for UDP and servers. | Credible, but would rewrite working components without a demonstrated reason. Not recommended. |
| **D. React Native** | — | Blueprint §4: no UDP, HTTP server or core without native modules. | Not suitable. |
| **Bridge: hand-written jni-rs + JSON** (current) | No extra runtime. Simple. | Not typed, no async, no events. Duplicated for iOS. | Replace or redesign (F-01). |
| **Bridge: UniFFI** | One definition serves Kotlin and Swift. `async` becomes `suspend`/Swift `async`. Callback interfaces carry events. Typed errors. | JNA runtime on Android (APK size, R8 keep rules). Code generation step. | **Recommended**, subject to owner authorization. |
| **Bridge: jni-rs redesigned** (async command + event callback + one schema, e.g. serde ⇄ kotlinx.serialization) | No JNA. | All of the work is still manual and must be done again for iOS. | Acceptable fallback if UniFFI's costs are rejected. |

## 15. Recommended target architecture

```
Android (Kotlin)                                   iOS (Swift, later)
 UI (Compose/Views) ─ ViewModels ─ Flow             SwiftUI ─ async/await
 Platform services: WebView, MediaStore,            WKWebView, Photos, Cast SDK,
 Cast SDK target, MulticastLock, FGS,               AirPlay target, LN permission
 ACCESS_LOCAL_NETWORK flow
        │  generated bindings (UniFFI preferred): typed records/enums/errors,
        │  async fns, callback interfaces (events, platform-provided CastTargets)
┌───────▼─────────────────────────────────────────────────────────────────────┐
│ zinc-ffi   (one bridge crate for both platforms; catch_unwind at boundary)  │
├─────────────────────────────────────────────────────────────────────────────┤
│ zinc-core  (instance, not singleton; owns Tokio runtime; CancellationToken) │
│  cast/      CastTarget trait + capabilities; SessionManager (actor per      │
│             session; watch/broadcast state)                                 │
│  dlna/      SSDP (retries, NOTIFY, iface binding), description, SOAP, GENA, │
│             quirks/                                                         │
│  net/       HTTP policy: LAN-only for control, no redirects, body caps;     │
│             platform-verifier TLS for internet fetches                      │
│  server/    local range server (HEAD, Wi-Fi bind, ephemeral, per-session)   │
│  media/     URL classifier, HLS parser, MIME/DLNA profiles                  │
│  iptv/      M3U, XMLTV streaming parsers                                    │
│  store/     SQLite (single owner), migrations                               │
└─────────────────────────────────────────────────────────────────────────────┘
```

Keep the existing `discovery`, `dlna` and `media` code; it moves under this structure. Only the engine/bridge layer and the error type are replaced.

## 16. Required architecture corrections (all findings)

| ID | Severity | Finding | Evidence | Fix now / later |
| :--- | :--- | :--- | :--- | :--- |
| **F-01** | **CRITICAL** | Blocking, singleton, JSON-string bridge/engine API with no events, cancellation or typed errors | `engine.rs` (every method `block_on`), `zinc-android/src/lib.rs`, `ZincCore.kt` | **Before Phase 3** |
| F-02 | HIGH | Architecture direction not recorded in an ADR (see §17) | `phase0/reference/...Blueprint` §5 vs `docs/ARCHITECTURE.md`; no ADR found | Before Phase 3 (documentation only) |
| F-03 | HIGH | Panics at the FFI boundary abort the process; no `catch_unwind` | `.expect`/`.unwrap` in `to_jstring`, `get_instance`, registry and player locks | With F-01 |
| F-04 | HIGH | SSDP trust boundary missing: (a) LOCATION unvalidated, (b) cross-host control URLs [**P2**], (c) cross-host redirects [**P3**], (d) UDN overwrite [**P4**, MEDIUM alone] | `discovery/mod.rs`, `description.rs`, `registry.rs` | Before Phase 3 / any beta |
| F-05 | HIGH | Unbounded HTTP body reads [**P3**] | `fetch_and_parse_description`, `send_soap_action` | With F-04 |
| F-06 | HIGH | `tv-rs-dlna` unused apart from dead error conversion; PHASE2 §2 misstates its role | `error.rs`; `grep` shows no other use | Now (small change; do it together with F-07) |
| F-07 | HIGH | TLS present only through transitive feature unification; bundled webpki roots, not system trust | `cargo tree -e features -i rustls` | With F-06 |
| F-08 | HIGH | NSC comment/docs claim bounded cleartext; file permits all cleartext; Rust is outside NSC | `network_security_config.xml`, PHASE2 §5.3 | Fix documentation now; policy in browser ADR |
| F-09 | MEDIUM | False SOAP fault detection [**P1**] | `av_transport.rs::parse_soap_fault` | Phase 2 remediation |
| F-10 | MEDIUM | Crate-wide `DlnaCoreError` with String payloads; no stable error codes across FFI; wrong timeout value | `error.rs`, `send_soap_action` | With F-01 |
| F-11 | HIGH | No protocol-neutral `CastTarget`/capabilities; Chromecast/AirPlay must be platform-provided | `dlna/mod.rs`, `DiscoveredDevice` | Before the next protocol, define the trait now (DLNA as the only implementation) |
| F-12 | MEDIUM | Phase 0 quirks Q02/Q03/Q05 not implemented; vendor states unmapped; optimistic `Playing` | §9.3 | Before real-TV acceptance |
| F-13 | MEDIUM | Discovery reliability: `probe_retries` unused, sequential 5 s fetches, no interface binding, `SystemTime` TTL, custom AtomicBool token | `discovery/mod.rs`, `registry.rs` | Next milestone |
| F-14 | MEDIUM | Android shell: Activity-owned logic, captured-Activity executor, `configChanges`, UI-label-as-data seek, single executor head-of-line blocking, `allowBackup`, targetSdk 35, no `ACCESS_LOCAL_NETWORK` design | `MainActivity.kt`, manifest, `app/build.gradle.kts` | When the product UI starts (before release for SDK/permission items) |
| F-15 | HIGH | No version control or CI; built `.so` artefacts committed to the source tree | `git` absent; `jniLibs/*/libzinc_core.so` | **Now** (process; no code change) |
| F-16 | MEDIUM | `MiniJson`: no `\uXXXX` decoding, possible infinite loop on malformed input | `ZincCore.kt` | Removed by F-01 |
| F-17 | LOW | Rust logs discarded on Android (no logger) | `log` with no backend | With F-01 |
| F-18 | LOW | Test gaps: no SSDP socket tests, no fuzz/property tests of SSDP/XML parsers, non-hermetic JVM discovery test, malformed fixture (`<AbsTime>…</RelTime>`) passes by accident, no instrumented or real-device Phase 2 tests | `integration_tests.rs`, `av_transport.rs` tests, `ZincCoreTest.kt` | Ongoing |
| F-19 | LOW | `build.sh` absolute paths and no wrapper; `isMinifyEnabled=false`; lib/crate naming clash; 2 default clippy warnings | — | Optional |

## 17. Architecture decision clarification, risks and trade-offs

**Decision record.**

- *Fact 1:* The Phase 0 Blueprint (§1, §3, §5) recommended Option A (Flutter, pure Dart core) and excluded Rust from the MVP unless Trigger 1, 2 or 3 fired. Phase 0's own final report records Trigger 1 as not fired and Trigger 2 as unmeasured, and records that Phase 0 was **not signed off**.
- *Fact 2:* The project owner subsequently and explicitly directed the project to a Rust-first, Android-first architecture with a native Android application. **This direction is authorized.** This review does not treat it as an unauthorized change.
- *Fact 3:* **No formal architecture decision record documenting that direction was found in the repository.** `docs/ARCHITECTURE.md` states the direction but does not record the decision, the alternatives or the trade-offs. The Blueprint therefore still reads as the governing recommendation to any later reader or auditor.

**Recommendation (F-02).** Add `docs/adr/ADR-0001-rust-core-native-ui.md` recording:
1. The owner's decision and its date.
2. The alternatives from §14 (Flutter/Dart, KMP, RN, Rust + native UIs).
3. Which Blueprint triggers or new reasons apply (e.g. browser-centric product, native WebView depth, parser safety, a shared core for iOS).
4. The accepted costs: two UI codebases, FFI and cross-compilation, an iOS build host requirement.
5. Its relation to the open Phase 0 sign-off items (OBS-01 on-screen verification, P0-09, P0-14).

Follow with ADR-0002 (bridge: UniFFI vs jni-rs) and ADR-0003 (persistence owner).

**Risks and trade-offs.**
- *iOS cost.* A native Swift UI is a second UI codebase. This is accepted by the direction and should be stated in the ADR. Rust does not reduce UI work.
- *UniFFI adoption* adds JNA and a code-generation step, in exchange for one typed async/event interface for both platforms.
- *Owning the DLNA stack* means the team maintains it, in exchange for quirk agility and smaller dependency risk.
- *Strict LAN policy* (same-host control URLs) may reject odd real devices. Mitigation: allow exceptions through the quirk table.
- *Open Phase 0 risks carry over unchanged:* nothing in this workspace has been verified on screen (OBS-01), and relay throughput remains unvalidated on a physical handset.

## 18. Tests and evidence (validation record)

| Check | Command | Result |
| :--- | :--- | :--- |
| **Rust tests** | `cargo test --workspace --offline` (rustc 1.100.0) | zinc-core unit **33 passed**, integration **5 passed**, zinc-android **0 tests**, doctests 0. **0 failed.** |
| **Clippy (default lints)** | `cargo clippy --workspace --all-targets --offline` | **0 errors, 2 warnings** ("this operation has no effect", "useless use of `format!`"), reported in lib-test and integration-test targets. |
| **Clippy (pedantic, informational)** | `… -- -W clippy::pedantic` | 151 warnings in zinc-core lib, 11 in zinc-android. Mostly docs/`must_use`; the relevant ones are casts (`i32→u32`, `i64→u64`, `u128→u64`) and two functions over 100 lines. |
| **rustfmt** | `cargo fmt --check` | Clean. |
| **ELF alignment** | `readelf -lW jniLibs/arm64-v8a/libzinc_core.so` | All 4 `LOAD` segments aligned to `0x4000`. Only arm64 was inspected. |
| **Android JVM tests** | `gradle --offline cleanTestDebugUnitTest testDebugUnitTest` | `ZincCoreTest`: **10 tests, 0 failures, 0 errors, 0 skipped**. These tests load the host `libzinc_core.so`; one test runs real SSDP and asserts only non-null. |
| **Android debug build** | `gradle --offline assembleDebug` | **BUILD SUCCESSFUL**; `app/build/outputs/apk/debug/app-debug.apk` (21,414,089 bytes). |
| **Android lint** | `gradle --offline lintDebug` | **Not executed.** It failed to start because `com.android.tools.lint:lint-gradle:32.3.1` is not cached for offline mode. No lint results. |
| **Runtime probes** | scratch crate, §10.1 | **4/4 defects reproduced:** P1 false fault, P2 cross-host control URL, P3 cross-host redirect + 48 MiB body, P4 UDN overwrite. |
| **iOS compilation** | — | **Not executed.** No Apple target installed; installation not authorized; no Xcode on host. Unverified. |
| **Dependency licences** | `cargo metadata` license fields | 159 crates, all permissive (§13). Project crates have no license. Gradle dependencies not scanned. Not a legal review. |
| **Dependency security** | — | **Not performed.** `cargo-audit`, `cargo-deny`, `cargo-geiger` not installed. **No advisory audit was done.** |
| **Real hardware** | — | Not performed in this review. The workspace contains no Phase 2 run against the LG TV. |

## 19. Recommendation: APPROVE WITH CONDITIONS

The architecture is fundamentally sound: a Rust core, a separate bridge crate, a native Android shell, Tokio, and an in-house DLNA control point. It is suitable for continued development **on the conditions below**. No rewrite of working components is recommended. **Phase 3 should not start until the "Before Phase 3" items are done.**

### Prioritized remediation plan

Every item requires project-owner authorization before implementation. Items marked † change the architecture or interfaces.

**Step 0: Process and records (no code; immediately)**
1. F-15: `git init`, commit the current tree as the Phase 2 baseline, and ignore `jniLibs/` and `target/`. Add a minimal CI script: `cargo test`, `cargo clippy -D warnings`, `cargo fmt --check`, Gradle tests and build.
2. F-02: Write ADR-0001 (the owner-authorized Rust-first / Android-first direction, alternatives, trade-offs).
3. F-06, F-08 documentation: correct `PHASE2_DLNA_DESIGN.md` §2 and §5.3, `ARCHITECTURE.md` §2.2 ("catches errors"), and the comment in `network_security_config.xml`.
4. Install `cargo-deny` and `cargo-audit` (authorization required) and run them. Record the results.

**Step 1: Small core fixes (before Phase 3; no interface change)**
5. F-06 + F-07: Remove `tv-rs-dlna` and the `From` impl in `error.rs`. Add explicit reqwest TLS features plus platform verification. *Affected:* `zinc-core/Cargo.toml`, `src/error.rs`.
6. F-04 + F-05: Bind LOCATION to the SSDP source IP with a private-address check, apply a same-host rule to service URLs, `redirect::Policy::none()`, body caps, and UDN-to-host binding. Add regression tests based on P2–P4. *Affected:* `discovery/mod.rs` (`run_discovery`, `DiscoveryManager::new`, `fetch_and_parse_description`), `discovery/description.rs` (`resolve_relative_url`, `parse_device_description`), `discovery/registry.rs` (`upsert`), `dlna/av_transport.rs` (`send_soap_action`), `dlna/mod.rs` (`DlnaPlayer::new`).
7. F-09: Structural fault detection plus the P1 regression test. *Affected:* `dlna/av_transport.rs::parse_soap_fault`.

**Step 2: Interface redesign† (before Phase 3, needs ADR-0002)**
8. F-01 / F-03 / F-10 / F-16 / F-17:
   - Replace `ZincEngine::get_instance` and `block_on` with an engine instance that exposes async methods, an event stream/callback interface and cancellation (`tokio_util::sync::CancellationToken`).
   - Introduce a cast-session actor.
   - Replace `DlnaCoreError` with a layered error type that has stable codes.
   - Make the bridge panic-safe (`catch_unwind` at every exported function, or UniFFI's handling).
   - Remove `MiniJson`. Install an Android logger.

   *Preferred:* UniFFI in a `zinc-ffi` crate (replacing `zinc-android`). *Fallback:* a redesigned jni-rs bridge.
   *Affected:* `zinc-core/src/engine.rs`, `src/error.rs`, `src/dlna/mod.rs`, `crates/zinc-android/*`, `android/.../ZincCore.kt`, `MainActivity.kt`, `app/build.gradle.kts`, `build.sh`, `ZincCoreTest.kt`.
9. F-11†: Define the `CastTarget`/`CastSession`/`Capabilities` trait in `zinc-core/src/cast/`, with DLNA as the only implementation. Make it accept platform-provided targets through the bridge. Do not implement other protocols.

**Step 3: Next milestone**
10. F-12: Add a `dlna/quirks` module covering Q02, Q03 and Q05, vendor-state mapping, stuck-`TRANSITIONING` detection, and GetProtocolInfo capability detection (store `connection_manager_url`).
11. F-13: M-SEARCH retries, concurrent bounded description fetch, Wi-Fi interface binding, `Instant`-based TTL.
12. F-14: Product Android shell (ViewModel/coroutines, process-scoped discovery owner, foreground service), targetSdk/`ACCESS_LOCAL_NETWORK` plan, `allowBackup` rules, R8 for release.
13. F-18: Fuzz/property tests for `parse_ssdp_response` and `parse_device_description`, a hermetic JVM test, a corrected fixture, and recorded on-screen acceptance on the LG TV (closing Phase 0 OBS-01 for Phase 2 functionality).
14. ADR-0003: Persistence owner (recommended: SQLite owned by the Rust core).

**Gate for Phase 3:** Steps 0–2 complete, all tests and clippy `-D warnings` green, the P1–P4 regression tests passing in their *fixed* form, and ADR-0001/0002 accepted by the project owner.
