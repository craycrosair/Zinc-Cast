# Zinc Cast — Phase 2 DLNA Core & Direct URL Casting Specification

> [!IMPORTANT]
> **Partly superseded (2026-11-17).** The architecture remediation replaced the hand-written
> JNI/JSON bridge with UniFFI (`rust/crates/zinc-ffi`), removed `tv-rs-dlna`, and added the
> network policy, protocol-neutral casting layer and engine lifecycle described in
> [`decisions/ADR-0001-rust-first-android-first.md`](decisions/ADR-0001-rust-first-android-first.md)
> and [`ARCHITECTURE_REMEDIATION_REPORT.md`](ARCHITECTURE_REMEDIATION_REPORT.md).
> This document is kept unchanged below as the Phase 1/2 record. Where it conflicts with those
> documents, they take precedence.


## 1. Overview & Architectural Scope

Phase 2 introduces real local-network media casting capabilities to Zinc Cast, adhering strictly to the **Rust-first, Android-first** architectural paradigm established in Phase 1:

- **Core Protocol & Domain Engine in Pure Rust**: All UPnP discovery, SSDP packet crafting, device description XML parsing, service control URL resolution, DIDL-Lite metadata formatting, SOAP action construction, and state tracking reside inside `zinc-core`.
- **Zero FFI Data Copying for Media Bytes**: Media payloads stream directly from remote HTTP/HTTPS endpoints to the DLNA MediaRenderer TV. No phone-side media relay server, transcoding, or byte-shuffling exists.
- **Native Android Network Integration**: Android manages Wi-Fi multicast reception locks (`WifiManager.MulticastLock`) strictly during the active SSDP discovery window and releases them on all lifecycle exit paths.
- **Direct JNI Bridge**: Clean JSON-based communication across JNI ensures type safety, backward compatibility, and clean testability.

```
┌────────────────────────────────────────────────────────┐
│            Android UI & Multicast Coordinator          │
│       - MainActivity (Scan, Cast, Transport Controls)  │
│       - MulticastLockManager (WifiManager lock)        │
│       - NetworkSecurityConfig (Local HTTP policy)      │
└──────────────────────────┬─────────────────────────────┘
                           │ Strongly-typed Kotlin API
┌──────────────────────────▼─────────────────────────────┐
│                 Kotlin Bridge Layer                    │
│               com.zinccast.app.ZincCore                │
│       - MiniJson Parser (Zero Android stub dependence) │
└──────────────────────────┬─────────────────────────────┘
                           │ JNI C-ABI Boundary (libzinc_core.so)
═══════════════════════════╪══════════════════════════════
┌──────────────────────────▼─────────────────────────────┐
│              zinc-android (Bridge Crate)               │
│       - nativeStartDiscovery, nativeCastUrl, etc.      │
└──────────────────────────┬─────────────────────────────┘
                           │ Rust Domain API
┌──────────────────────────▼─────────────────────────────┐
│               zinc-core (Engine Coordinator)           │
│  ┌───────────────────────┬──────────────────────────┐  │
│  │   discovery::Engine   │      dlna::DlnaPlayer    │  │
│  │ - SSDP M-SEARCH       │ - SetAVTransportURI      │  │
│  │ - UPnP XML Parser     │ - Play, Pause, Stop, Seek│  │
│  │ - UDN Deduplication   │ - GetTransportInfo       │  │
│  │ - TTL/Cache Expiry    │ - GetPositionInfo        │  │
│  ├───────────────────────┴──────────────────────────┤  │
│  │              media::ValidatedMediaUrl            │  │
│  │ - Direct URL Validation & Signed Param Preserving│  │
│  │ - MIME Type Detection (mp4, mkv, webm, etc.)     │  │
│  │ - DIDL-Lite XML Metadata Builder (XXE-Safe)      │  │
│  └──────────────────────────────────────────────────┘  │
└────────────────────────────────────────────────────────┘
```

---

## 2. Rust DLNA Dependency Evaluation & Selection

Per Phase 2 requirements, available Rust UPnP/DLNA crates were evaluated:

| Criterion | `tv-rs-dlna` (v0.8.0) [Selected] | `rupnp` (v3.0.0) |
| :--- | :--- | :--- |
| **Maintenance & Ecosystem** | Actively maintained under the `tv-rs` smart TV workspace | Actively maintained standalone crate |
| **License** | MIT | MIT / Apache-2.0 |
| **MSRV** | 1.89 (Current toolchain: rustc 1.100.0) | ~1.80+ |
| **Android ARM64 Compatibility** | Fully verified (`aarch64`, `armv7`, `x86_64`, `x86`) | Fully verified (`aarch64`, `armv7`, `x86_64`, `x86`) |
| **SSDP Discovery Support** | Specialized MediaRenderer SSDP discovery with retry/backoff | Generic UPnP SSDP via `ssdp-client` |
| **MediaRenderer Focus** | First-class `Renderer` models (UDN, friendly name, AVTransport, RC) | Generic device/service models |
| **AVTransport SOAP Actions** | Built-in (`SetAVTransportURI`, `Play`, `Pause`, `Stop`, `Seek`, etc.) | None (Requires building raw SOAP XML manually) |
| **DIDL-Lite Metadata** | Built-in DIDL-Lite metadata builder | None |
| **Receiver & Mock Testing** | Built-in `receiver` SOAP request parser and response mock engine | None |
| **Code Safety** | `#![forbid(unsafe_code)]` enforced across crate | Uses safe Rust |

**Selection Rationale**: `tv-rs-dlna` was selected because it is purpose-built for MediaRenderer AVTransport control and provides both client actions and built-in mock receiver request/response builders, eliminating custom protocol overhead.

---

## 3. SSDP Discovery & Device Management

### 3.1 SSDP M-SEARCH Protocol
- Multicast address: `239.255.255.250:1900`
- Target: `ST: urn:schemas-upnp-org:device:MediaRenderer:1`
- MX: Configurable bounded window (1 to 5 seconds, default 3s).
- Datagram parsing: Tolerant of status lines (`HTTP/1.1 200 OK`), case-insensitive headers, multiline responses, and preserves URL colons.

### 3.2 Device Description Parsing & Security
- Extracts friendly name, manufacturer, model name, UDN, AVTransport control/event URLs, and RenderingControl URLs.
- Relative URL resolution complies with UPnP 1.0 (resolves against `URLBase` or location URL).
- **XXE Defense**: Documents containing `<!DOCTYPE` or `<!ENTITY` declarations are immediately rejected to protect against entity expansion and SSRF vulnerabilities.

### 3.3 Cache & Expiration Handling
- `DeviceRegistry` stores discovered devices indexed by stable UDN (`Arc<RwLock<HashMap<String, DiscoveredDevice>>>`).
- Tracks `last_seen_epoch_secs` and `expiration_epoch_secs` derived from `CACHE-CONTROL: max-age` (bounded 5s to 7 days, default 1800s).
- `prune_expired()` removes devices that have timed out from the network.

---

## 4. Direct Media URL Casting & Metadata Generation

### 4.1 URL Validation
- Supported schemes: `http://` and `https://`.
- Non-empty host validation.
- Query parameters, auth tokens, and signatures (`?token=...&expires=...&sig=...`) are preserved verbatim.

### 4.2 MIME Type Detection
- Extension-based mapping to standard DLNA MIME types (`video/mp4`, `video/x-matroska`, `video/webm`, `application/x-mpegURL`, `audio/mpeg`, `audio/flac`, `audio/aac`, etc.).
- Default fallback: `video/mp4`.

### 4.3 DIDL-Lite Metadata
- Compliant XML envelope:
  ```xml
  <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
    <item id="0" parentID="-1" restricted="1">
      <dc:title>{safe_title}</dc:title>
      <upnp:class>{upnp_class}</upnp:class>
      <res protocolInfo="http-get:*:{mime_type}:*">{safe_url}</res>
    </item>
  </DIDL-Lite>
  ```
- All user titles and URLs are strictly XML-escaped (`&`, `<`, `>`, `"`, `'`).

---

## 5. Android Network Integration & Security

### 5.1 Permissions Declared
1. `android.permission.INTERNET`: Required for local network HTTP SOAP requests.
2. `android.permission.ACCESS_NETWORK_STATE`: Required to detect network availability.
3. `android.permission.ACCESS_WIFI_STATE`: Required to inspect Wi-Fi state.
4. `android.permission.CHANGE_WIFI_MULTICAST_STATE`: Required for SSDP UDP multicast reception.

### 5.2 MulticastLock Lifecycle Management
Android Wi-Fi drivers discard multicast packets by default to preserve battery.
- `MulticastLockManager` acquires a `WifiManager.MulticastLock` with tag `"zinc_cast_ssdp_lock"` exclusively for the 3-second discovery window.
- The lock is guaranteed to be released in `finally` blocks on success, error, timeout, and during Android Activity lifecycle events (`onStop()`, `onDestroy()`).

### 5.3 Cleartext Traffic Configuration
DLNA MediaRenderers on local networks communicate over HTTP without TLS.
`res/xml/network_security_config.xml` configures `cleartextTrafficPermitted="true"` for local network endpoints, documented and justified for UPnP interoperability.

---

## 6. Verification Summary

- **Pure Rust Unit Tests**: 33 passed.
- **Rust Integration Tests (Mock UPnP Server)**: 5 passed (Device description parsing, end-to-end SetAVTransportURI/Play/Pause/Stop/Seek flow, UPnP 701 error handling, network failure, missing AVTransport service).
- **Android ABIs Cross-Compilation**: 4 ABIs built with release optimization and 16 KB ELF segment alignment (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`).
- **Android JVM Integration Tests**: 10 passed (`ZincCoreTest.kt`).
- **Android Debug APK**: Assembled at `android/app/build/outputs/apk/debug/app-debug.apk`.
