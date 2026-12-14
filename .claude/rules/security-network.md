---
paths:
  - "**/AndroidManifest.xml"
  - "android/app/src/main/res/xml/**"
  - "android/**/BrowserScreen.kt"
  - "android/**/VideoDetection.kt"
  - "android/**/M3u.kt"
  - "rust/crates/zinc-core/src/net/**"
  - "rust/crates/zinc-core/src/serve.rs"
  - "rust/crates/zinc-core/src/dlna/**"
  - "rust/crates/zinc-core/src/cast/**"
---
# Security & network rules (loaded for security-relevant files)
Findings must cite file:line and a concrete exploit or failure path. No speculative issues.
- WebView: JS interfaces and WebMessage origins, file/content access, mixed content, Safe Browsing,
  URL-scheme allowlist for navigation and intents, scope of injected document-start scripts.
- Intents/URIs from web content, shares and deep links are untrusted: validate scheme and host.
- SSRF: SSDP `LOCATION` and DLNA description URLs are attacker-controlled on the LAN. Require
  local-address checks, timeouts, response-size caps, and no redirects to non-LAN hosts.
- Local media server: CSPRNG share tokens, expiry/revocation, bind scope, path traversal,
  range requests, no directory listing.
- IPTV playlists are untrusted input: size limits, parse-time limits, malformed attributes.
- Cleartext policy: the app intentionally has NO `res/xml/network_security_config.xml`; the
  rustls-platform-verifier AAR supplies it (cleartext off except CRL hosts). Adding one would shadow
  it (see the AndroidManifest comment; guarded by `PlacementAndTlsConfigTest`). Verify the intended
  cleartext policy before approving network changes.
- Privacy: never log URLs with tokens, playlist credentials or local file paths in release builds.
