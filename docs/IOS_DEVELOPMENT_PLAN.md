# Zinc Cast — iOS development plan (IOS-0 audit and feasibility)

**Written:** 2026-12-06 · Claude Code · task `ios-0` (snapshot `~/ZincCast-Setup/snapshots/20261206T073841Z-ios-0`)
**Objective (owner directive 2026-12-06):** a genuinely working native Zinc Cast app (Swift + SwiftUI) installed on
the owner's own iPhone through an Apple-supported workflow. Personal use only: no App Store or public distribution.
**Scope rule:** iOS work stays in `ios/` and `docs/IOS_*`. No Android, shared Rust, generated-binding or toolchain change
without a separate reviewed proposal and owner approval.

Markers used below: **[C]** confirmed by inspecting this repo/host, or stated by an official Apple/Google/AWS/swift.org
source (listed in §15). **[A]** assumption or unverified claim: it has to be checked before anything depends on it.

---

## 1. Answers in brief

| Question | Answer |
|---|---|
| Does an iOS implementation exist? | **No app.** [C] Only the generated Swift bindings `rust/bindings/swift/` (`ZincCore.swift` 4,497 lines, `ZincCoreFFI.h`, `.modulemap`), last generated 2026-12-01 together with the Kotlin bindings. No `ios/` folder, Xcode project, Swift package, plist or entitlements. |
| What can Kali build and test? | Today: Rust host tests only. **No Swift toolchain is installed** [C]. With the owner's approval to pull the official `swift` Docker image, Kali can compile and test the platform-independent Swift package (models, queues, state machines, parsers, cast state) and run a **Swift ↔ Rust host interop smoke test** against the Linux `libzinc_ffi.so`. SwiftUI, AVFoundation, WebKit, PhotosKit and the Cast SDK do not exist on Linux. |
| What needs macOS + Xcode? | Every iOS SDK compile, the Rust `aarch64-apple-ios(-sim)` static libraries + XCFramework, the Simulator, signing, provisioning, install and on-device debugging. |
| What is reusable from Rust? | Playlist parsing + secure fetch, the network policy (redirect/target validation, limits, credential redaction), DLNA AVTransport control + volume, the engine event stream, the local media server (`OwnedFile` + `share_file[_to]`), media checks. Missing in Rust today (Android Batch 5 plans them): GENA eventing, mute, subtitle delivery. |
| Recommended architecture | Native SwiftUI app + a pure-Swift `ZincCastKit` package (Linux-testable logic) + thin platform adapters (AVPlayer, WKWebView, PhotosPicker, file importer, Cast SDK, Rust engine via UniFFI). §5. |
| First implementation batch | IOS-1 foundation (§12): `ios/ZincCastKit` package + tests, SwiftUI app shell with six destinations, tokens, components, empty/error states, service protocols. |
| Will a Mac be needed? | **Yes**, eventually and unavoidably, for any build that runs on an iPhone. A borrowed Mac is the lowest-cost route. A hosted macOS CI runner can do the compile + Simulator tests without one. §10. |
| Personal install options | (1) Free Apple Account "Personal Team" + borrowed Mac + USB: $0, but the app stops launching after **7 days** and has to be re-installed from a Mac. (2) Apple Developer Program $99/yr + borrowed or rented Mac: one-year development profiles or TestFlight. §10. |
| Approvals/credentials needed | Swift Docker image (now), Antigravity sign-in fix or "Claude writes iOS code" (now), later: Mac access, Apple Account sign-in in Xcode (owner types it), bundle ID, Cast SDK dependency, Info.plist privacy keys, optional $99 membership, optional multicast entitlement, Rust iOS-target build + Swift binding generation on the Mac. §13. |

---

## 2. Existing state (inspected 2026-12-06)

- Repo `~/zc` → `/home/kali/Downloads/Zinc Cast/zc`, branch `main` @ `7f77d97`, 235 porcelain entries of uncommitted
  owner work (preserved untouched). Writer lock was free (`owner=none`) before IOS-0; no Gradle, Cargo or agent process
  running. [C]
- Android: six destinations implemented; Stage A player host-tested; Upgrade Batch 2 UX done; **Batch 3 (Stage A verify +
  Stage B player) is next** (`docs/PROGRESS.md`, `docs/PLAYER_CAST_UX_UPGRADE_PLAN.md`). [C]
- Antigravity: last run attempt 2026-12-05 failed with `agy-run` exit 7 (sign-in stored in the keyring, not the file
  store `zc` accepts). Owner then had Claude write Android Batch 2. Current state unknown until the next run. [C/A]
- iOS: nothing beyond generated bindings (§1). `docs/decisions/ADR-0001` §6 already fixes the iOS direction: native
  Swift app, same core, XCFramework built on macOS, manual renderer pairing because multicast needs an entitlement,
  no TLS init needed (Security.framework), locally served media stops when the app is suspended. [C]
- `zinc-core` already has iOS conditionals (`net/tls.rs`: platform verifier, no extra roots on iOS). `zinc-ffi`
  builds `cdylib`, `staticlib` and `lib`; its only platform-specific code is the Android JNI init. [C]
- `uniffi.toml` already configures Swift (`module_name = ZincCore`, `ffi_module_name = ZincCoreFFI`, module map). [C]

## 3. Kali toolchain report (inspected 2026-12-06)

| Item | State |
|---|---|
| OS / host | Kali, Linux 7.1.5 amd64, VirtualBox VM; 4 CPUs, 7.8 GiB RAM, 31 GiB free disk [C] |
| Swift / SwiftPM | **Update 2026-12-06:** owner-approved official image `swift:6.4.3-bookworm` (digest in `docs/IOS_PROGRESS.md`) runs `swift build/test` offline in Docker. Originally **not installed** [C]. swift.org supports Debian 12 via tarball or swiftly [C], but the tarball needs apt packages that are missing here (`libcurl4-openssl-dev`, `libicu-dev`, `libsqlite3-dev`, `libstdc++-12-dev`, `pkg-config`, `gnupg2`) → sudo, which is not allowed. |
| Docker | Installed, user in `docker` group, usable without sudo [C]; image pulled 2026-12-06 after approval. The official `swift` image is the clean route: no host package changes, runs with `--network none`, repo mounted read-only, build output in a scratch volume. Needs approval (download ≈ 1–1.5 GB [A]). |
| Rust | rustc/cargo 1.100.0 pinned (`rust-toolchain.toml`), targets: 4 Android + `x86_64-unknown-linux-gnu`. No Apple targets [C]. Adding `aarch64-apple-ios` std on Kali would allow `cargo check` at most; `ring`'s C/asm build and linking need Apple SDK headers/linker, so it is **not** a useful iOS build check [A]. |
| UniFFI | `=0.32.2`, library mode, bindgen binary inside `zinc-ffi` (feature `bindgen`) [C]. Running it is forbidden by hard rule 3 without owner approval. |
| Apple tools | No xcodebuild, xcrun, clang, lld, zig, libimobiledevice, ldid [C]. Correct: none are to be faked or obtained unofficially. |
| Android tools | JDK 21, SDK `~/Android/Sdk`, guarded Gradle (unchanged, not used by iOS work). |

## 4. Android → iOS feature comparison

Platform API column = what Apple provides without third-party code. **Gap** = a real difference to document, not force.

| Area | Android (state) | iOS plan | Platform API | Gap / note |
|---|---|---|---|---|
| Navigation | 6-destination fan + rail (V) | Custom compact fan (trigger + two-tier fan) + list alternative for VoiceOver | SwiftUI | iOS `TabView` puts items 6+ behind "More": rejected. Fan kept (owner decision). |
| Home | Resume, recents, featured (V) | Dashboard: resume, recents, queue shortcuts | SwiftUI | Long names: 2-line wrap + middle truncation of file names. |
| Browser | WebView, video detection, http refused (V) | WKWebView, back/forward/reload/URL, video detection via `WKUserScript` + message handler | WebKit | No `shouldInterceptRequest` equivalent; detection only via DOM/script and `WKNavigationDelegate`. Default ATS = https only (matches Android's http refusal). |
| Videos (local) | MediaStore + Media3 (H) | File importer (user-picked) + security-scoped bookmarks + AVPlayer | AVFoundation | No broad video library scan. **AVPlayer does not play MKV/AVI/most WebM**: shown as "Unsupported format", no transcoding. |
| Player Stage A | gestures, speed, subtitles, tracks, resume (H) | Same set where AVFoundation allows | AVKit/AVFoundation | External SRT/VTT need our own cue overlay (AVPlayer cannot side-load them). Speed 0.5–2.0× first. |
| Player Stage B | PiP, background, aspect, A-B (M on Android) | PiP (`AVPictureInPictureController`), background audio, aspect (`videoGravity`) + zoom, A-B via boundary observer | AVKit | PiP needs the `audio` background mode (Info.plist). |
| Music | READ_MEDIA_AUDIO scan + queue (H) | Files picker (multi-select, folders) + bookmarks; Now Playing + remote commands | AVFoundation, MediaPlayer | No Music-library access at launch (would need `NSAppleMusicUsageDescription`; separate approval). |
| Photos | Photo Picker, cast slideshow (V) | `PhotosPicker` (no permission), Cast options sheet (interval/repeat/shuffle) | PhotosUI | Identical policy: no library permission, no phone slideshow. |
| Live TV | Rust M3U parse + secure fetch (H) | Same Rust API; AVPlayer for HLS | AVFoundation | Raw MPEG-TS/`.ts` streams are not playable by AVPlayer → "plays on TV only". Per-channel HTTP headers have no public AVPlayer API → cast-only or unsupported locally. http media needs an ATS media exception (approval). |
| Queues | 3 independent (Music/Videos/Photos) (H) | Same model in `ZincCastKit` (Linux-tested) | — | none |
| Chromecast | Cast Sender SDK (H, no TV) | Google Cast iOS Sender SDK via SPM (approval) | Cast SDK | Needs Bonjour plist keys + local-network prompt. |
| DLNA | Rust SSDP + AVTransport (H, no TV) | Same Rust engine | — | **SSDP discovery needs the multicast entitlement** (Apple approval). Without it: manual TV address (`add_renderer`). |
| Local file → TV | Rust local server (H) | Same (`OwnedFile.adopt(fd)` from a security-scoped file) | — | iOS suspends the app in background → server stops. Casting a local file needs the app in the foreground (direct-URL casts survive). |
| Settings | (V) | Minimal: playback, cast, privacy, about | — | — |

## 5. Proposed native architecture

```
ios/
  ZincCastKit/                 Swift package, no Apple-only imports → compiles and tests on Linux
    Package.swift              platforms: iOS 17, macOS 14; Linux implicit
    Sources/ZincCastKit/       Destination, media models, 3 queues, persistence (Codable, injected store),
                               playback/resume state machine, subtitle cue parser (SRT/VTT), A-B loop logic,
                               RemoteSessionState (capabilities, pending commands, echo suppression),
                               photo cast options, display formatting, service protocols (ports)
    Tests/ZincCastKitTests/    XCTest (runs on Linux and in Xcode)
  ZincCastApp/                 SwiftUI app target sources (iOS only; Apple build pending)
    App/  Theme/  Components/  Navigation/  Screens/{Home,Browser,Videos,LiveTV,Music,Photos}/  Player/
    Adapters/                  AVPlayer, WKWebView, PhotosPicker, file importer, NowPlaying, Cast SDK, RustEngine
    Resources/                 Assets.xcassets (AppIcon from the existing master logo), Info.plist
  ZincCast.xcodeproj           minimal project using Xcode 16+ synchronized folders (validated on first Mac session)
  RustBridge/                  Mac build script for the XCFramework (approval-gated), Linux interop module map
  README.md                    Mac-session runbook
```

- **Layers:** Views → `@Observable` view models (app target) → `ZincCastKit` pure logic → ports (protocols) →
  adapters. Pure logic uses value types and reducer-style functions, so it needs neither Observation nor Combine on
  Linux. Constructor injection through one `AppEnvironment`; no DI framework.
- **Rust:** one `RustEngineAdapter` owns `ZincEngine`, one event-pump `Task` reading `EventStream.next()` and
  publishing on the main actor. **Cancellation must be explicit** (§6.2): `PlaylistFetch.cancel()`,
  `EventStream.unsubscribe()`, `stopSharing()`, `shutdown()` on scene teardown.
- **Concurrency:** Swift 6 language mode, `@MainActor` view models, adapters `Sendable`; nothing blocking on main.
- **Design tokens** (from `docs/ZINC_CAST_PREMIUM_DESIGN_SYSTEM.md`): surface-0 `#08080C`, card `#111218`, raised
  `#1A1B22`, overlay `#1C1D25`; text `#F5F1F3` / `#ABA5B3` / `#8C8695`; accent ember `#F18250`, flame `#CE3F1E`
  (LIVE). Frosted glass = `.ultraThinMaterial` on floating controls only, never a snapshot of the live web page.
  Dynamic Type, 44 pt minimum targets, safe areas respected.
- **Branding:** no logo in any in-app header; titles align to the leading margin. App icon keeps the logo.
- **Navigation:** floating trigger (bottom trailing, mirrored for left-handed) opening the two-tier fan of six
  destinations with haptics and spring motion; VoiceOver gets a plain list sheet; in Browser the trigger tucks away
  on scroll-down and returns on scroll-up. Page content runs to the bottom edge (no reserved strip).

## 6. Rust and UniFFI compatibility

### 6.1 API matrix (filled from `rust/crates/zinc-ffi/src/lib.rs` and `rust/bindings/swift/ZincCore.swift`)

| Functionality | Rust implementation | Exported API (zinc-ffi) | Swift binding | iOS integration |
|---|---|---|---|---|
| Playlist parse | `zinc-core/src/playlist.rs` (≤ 50,000 channels, 4096-char URLs, 200-char text) [C] | `parse_playlist(text)` → `Playlist` | `parsePlaylist(text:)` present [C] | Pending (IOS-3) |
| Playlist fetch | `engine/playlist_fetch.rs`, `net/public.rs` (≤ 5 redirects, every hop re-validated, LAN/self blocked) [C] | `fetch_playlist(url)`, `start_playlist_fetch` → `PlaylistFetch {progress, cancel, result}` | present [C] | Pending; use `start_playlist_fetch` (cancellable) |
| DLNA discovery | `dlna/ssdp.rs` (multicast M-SEARCH) [C] | `scan`, `start_discovery`, `stop_discovery`, `renderers`, `add_renderer(location)` | present [C] | Pending; SSDP blocked without multicast entitlement → `add_renderer` |
| DLNA control | `dlna/actions.rs`, `session.rs`: AVTransport + RenderingControl volume, GetPositionInfo [C] | `select_renderer`, `cast`, `cast_with_headers`, `play`, `pause`, `stop`, `seek`, `set_volume`, `volume`, `refresh_status`, `playback_status` | present [C] | Pending |
| DLNA mute / GENA / LastChange | **not implemented** [C] (Android Batch 5 plans it) | — | — | Blocked on the Rust batch + binding regeneration |
| Playback events | `engine/events.rs`: discovered/updated/lost/selected, state, position, stalled, failed, network, dropped, shut down [C] | `subscribe()` → `EventStream {next, unsubscribe, is_closed}` | present [C] | Pending |
| Local media sharing | `serve.rs`: token URL, selected-receiver-only access, range requests [C] | `OwnedFile.adopt(fd)`, `share_file`, `share_file_to(peer)`, `stop_sharing`, `is_sharing` (fd variants deprecated, DL-23) | present [C] | Pending; fd from a security-scoped URL; foreground only |
| Casting subtitles | **not implemented** [C] (Batch 5: WebVTT conversion + share bundle) | — | — | Blocked; Cast `MediaTrack` path waits for it |
| Media check | `source.rs`, `media.rs` [C] | `check_media(url)` → `MediaCheck` | present [C] | Pending |
| Errors | typed `ZincError` + `error_code` [C] | `uniffi::Error` | Swift `Error` enum [C] | Pending |
| Engine lifecycle | `ZincEngine::new / with_options / shutdown` [C] | — | `init()`, `withOptions`, `shutdown` [C] | Pending |

Binding sync check [C]: every `pub fn` in `zinc-ffi/src/lib.rs` has a Swift `func` except the constructor `new`, which
maps to `init`. `lib.rs` was modified 16 min after the bindings were generated on 2026-12-01, so the binding
**checksums** must be proven against a freshly built library before use (UniFFI aborts at first call on a mismatch).

### 6.2 Swift-specific findings
1. **No cancellation propagation** [C]: `uniffiRustCallAsync` in `ZincCore.swift` polls the Rust future without
   `withTaskCancellationHandler`. Cancelling a Swift `Task` does not cancel the Rust work (Kotlin's binding does).
   The adapters must use the explicit cancel/unsubscribe/stop methods and must not rely on task cancellation.
2. The module map says `use "Darwin"` [C]: the Linux interop test needs its own module map under `ios/RustBridge/`
   (the protected `rust/bindings/**` stays untouched).
3. TLS needs no init on iOS (`rustls-platform-verifier` → Security.framework) [C, ADR-0001 §6.4].
4. Android-only code is behind `cfg(target_os = "android")` [C]; no shared Rust change is needed to build for iOS [A]
   (to be proven by the first Apple build).
5. Raw sockets in Rust bypass ATS but **not** local-network privacy: the first LAN connection triggers the iOS prompt,
   and the attempt fails until the user allows it [C, TN3179]. The UI must expect that first failure.

### 6.3 DLNA without automatic discovery: manual pairing (investigated 2026-12-06)
Automatic SSDP discovery stays behind an **entitlement + verification gate**: it needs
`com.apple.developer.networking.multicast` on a physical iPhone [C]. Whether a free Personal Team can obtain it is
**not established** [A]. It is not assumed either way, and no request is made without owner approval.
- **(a) Full description URL. Works with today's API, no shared change.** The user types the receiver's device
  description URL (e.g. `http://192.168.1.20:9197/dmr`). `ZincCastKit.ManualReceiverAddress` pre-checks it with the
  same rules as Rust `EndpointPolicy::strict()`: IPv4 literal only, private or link-local, port 80/443/≥1024, no
  credentials, no host names. An independent review found no input it accepts that Rust refuses. The Rust
  `add_renderer` then validates again (`validate_location`) and stays the authority. Security is unchanged.
- **(b) IP-only entry via unicast M-SEARCH (proposal, not implemented).** Send one SSDP M-SEARCH by unicast UDP to
  `ip:1900` (UPnP Device Architecture 1.1 unicast search) and take the LOCATION from the reply. Unicast is not
  multicast, so the entitlement should not apply [A, TN3179 wording]; local-network permission is still needed.
  Older UPnP 1.0 devices may ignore unicast search. This needs a new Rust API, i.e. a shared-core change: a
  separate proposal (Android impact, tests) with owner approval before any work.
- **(c) Probing vendor ports and paths. Rejected as a default:** guesswork, many requests to one host, unverified.
- `ManualReceiverInput.address(ip:port:)` already parses IP-only input, so the UI can explain that the full URL is
  needed until (b) exists.

## 7. Permission and entitlement inventory (nothing is added until approved)

| Key / entitlement | Needed for | Type | Status |
|---|---|---|---|
| `NSLocalNetworkUsageDescription` | Chromecast discovery, DLNA control, local media server | Info.plist string | Needs approval (IOS-4) |
| `NSBonjourServices` = `_googlecast._tcp`, `_CC1AD845._googlecast._tcp` (Default Media Receiver) | Cast SDK discovery | Info.plist | Needs approval (IOS-4) [C, Google] |
| `UIBackgroundModes` = `audio` | Music in background, PiP | Info.plist (no entitlement) [A: available to a Personal Team] | Needs approval (IOS-2) |
| `NSAppTransportSecurity` → `NSAllowsArbitraryLoadsForMedia` | http IPTV streams in AVPlayer only | Info.plist | Needs approval (IOS-2/3); web content stays https-only |
| `com.apple.developer.networking.multicast` | SSDP DLNA discovery | Managed entitlement, Apple approval, requested by the account holder [C]; Personal Team eligibility **not established** [A] (§6.3) | Optional; only with the $99 membership |
| `NSPhotoLibraryUsageDescription` | — | — | **Not needed**: PhotosPicker runs out of process [C] |
| `NSAppleMusicUsageDescription` | Music library | — | Not requested (Files picker instead) |
| Camera, microphone, location, tracking, push, iCloud | — | — | Not used |

## 8. Dependency approval list

| Dependency | Why | When | Status |
|---|---|---|---|
| Docker image `swift:<6.x>` (official, swift.org) | Linux Swift compile + XCTest on Kali | IOS-1 | **Approval requested now** |
| Google Cast iOS Sender SDK via SPM (`google-cast-ios-sdk`, ≥ 4.8.x; CocoaPods ended at 4.8.6; min iOS 16 per release notes) [C] | Chromecast | IOS-4 | Later approval |
| Rust std for `aarch64-apple-ios`, `aarch64-apple-ios-sim` (`rustup target add` on the Mac only) | XCFramework | IOS-3/5 | Later approval; no change to `rust-toolchain.toml` |
| No other packages | — | — | SwiftUI/AVKit/WebKit/PhotosUI/MediaPlayer are system frameworks |

## 9. Apple-only requirements

- A Mac that runs the needed Xcode: Xcode 26.0 needs macOS Sequoia 15.6+; Xcode 26.4–26.6 need macOS Tahoe 26.2+ [C].
  Exact version is chosen from the iPhone's iOS version (Xcode must support it) [A: owner to tell us the iOS version].
- Xcode iOS SDK compile, Simulator, `xcodebuild test`, XCFramework creation (`xcodebuild -create-xcframework`),
  signing (Personal Team or paid team), install, Console/Instruments debugging.
- On the iPhone: **Developer Mode** on (iOS 16+), required for development-signed apps including Personal Team ones [C].

## 10. Personal iPhone installation strategy

| Route | Cost | How it works | Limits |
|---|---|---|---|
| **A. Free Personal Team + borrowed Mac** (recommended first) | $0 | Owner signs in to Xcode with their Apple Account, plugs in the iPhone, enables Developer Mode, Xcode builds/signs/installs | Profile **expires after 7 days** → the app stops launching until re-installed from a Mac [C]; ≤ 3 devices, ≤ 10 App IDs per 7 days [C]; multicast entitlement eligibility unverified → plan on manual DLNA pairing (§6.3); bundle ID must be globally unique |
| **B. Apple Developer Program + borrowed Mac** | $99/yr [C] | Same, but development profiles last a year [A]; multicast entitlement can be requested; device registration via the portal | Needs the membership |
| **C. Developer Program + rented cloud Mac + TestFlight** | $99/yr + cloud time | Build and upload from the cloud Mac; install from the TestFlight app; no physical Mac | AWS EC2 Mac: dedicated host, **24-hour minimum** billing [C]; TestFlight builds expire after 90 days [A]; App Store Connect record (not a public release) |
| **D. Hosted macOS CI runner** (e.g. GitHub Actions) | free tier minutes [A] | Unsigned compile + Simulator tests on real Apple hardware | **Needs pushing code to a hosted repo** (owner approval); no install by itself; signing in CI needs route B/C |
| E. Own a Mac | purchase | — | Not considered (directive) |

**Recommendation:** develop on Kali now (route-independent). For the first device install, **route A** with a
borrowed Mac (one session ≈ 2–3 h with the IOS-5 checklist). If the weekly 7-day re-install is unacceptable or DLNA
auto-discovery is wanted, move to **route B** (or **C** if no Mac can be borrowed). Route D is optional and only if
the owner wants Apple compile/Simulator evidence before any Mac session.

**Rejected (licence, security or directive):** macOS VM on the Lenovo; extracting the Xcode SDK onto Linux (Xcode is
licensed for Apple-branded hardware) and Linux "xtool"-style builds; AltStore/SideStore and other unofficial
re-signers; enterprise/third-party signing services; fake IPAs.

## 11. Build and test limitations (evidence labels)

**Kali verified** (executed here) · **Host tested** (`swift test` in Docker, `cargo test`) · **Static reviewed** ·
**Apple build pending** · **Simulator pending** · **iPhone pending** · **External integration pending** (real
Chromecast/DLNA TV, Cast SDK, accounts). Swift source creation is never reported as an iOS build; Linux tests never as
iPhone tests; fake receivers never as TV tests. All SwiftUI screens stay **Apple build pending** until compiled by Xcode.

## 12. Phased plan and acceptance criteria

Each batch: brief → `zc snapshot` → lock → Antigravity runs (≤ 3 files, `--timeout 1500`) → scope check → Claude
review → one correction run → host tests → records → lock release. Usage figure checked before each run.

**IOS-1 — foundation** (scope `ios/**`, `docs/IOS_*`). Runs: (1) `Package.swift` + domain models + `Destination`;
(2) queues + persistence store + formatting; (3) `ZincCastKit` tests; (4) Theme tokens + core components;
(5) navigation fan + root scaffold; (6–7) six screen foundations with loading/empty/error/unsupported states;
(8) service protocols, `AppEnvironment`, Info.plist skeleton (no privacy keys yet), Xcode project, README.
Accept: `swift build` + `swift test` pass in the Swift container with `--network none` (Host tested); app sources
static-reviewed against §5 (no logo in headers, no disabled actions on empty queues, no placeholder features, six
destinations, no Radio); everything Apple-dependent labelled pending.

**IOS-2 — local media + player.** File importer + bookmarks, AVPlayer video, Music queue + background audio + Now
Playing, PhotosPicker + Cast options sheet, resume, subtitle cue parser + overlay + offset, audio/subtitle track
selection, speed, aspect/zoom, A-B, PiP. Accept: logic host-tested; adapters static-reviewed; device behaviour pending.

**IOS-3 — Rust integration.** Linux interop smoke test (`ZincCore.swift` + Linux module map + host `libzinc_ffi.so`:
`coreVersion`, `parsePlaylist`, engine init/shutdown, `EventStream.unsubscribe`, `PlaylistFetch.cancel`) — Host
tested. `RustEngineAdapter` with explicit cancellation. Mac script for `aarch64-apple-ios` + `-sim` static libs →
XCFramework, and binding regeneration on the Mac **into a scratch folder** for a checksum diff (owner approval, hard
rule 3). Accept: integration maps to real exports; Apple compile pending.

**IOS-4 — casting.** `CastController` protocol; `ChromecastAdapter` (Cast SDK, after approval) and `DlnaAdapter`
(Rust); shared `RemoteSessionState` (receiver-authoritative, one command in flight per control, echo suppression,
capability-gated controls, adaptive polling). Accept: state/command tests with fakes pass; real TVs = External
integration pending.

**IOS-5 — installation readiness.** Checklist: Xcode version vs iPhone iOS, deployment target (iOS 17 proposed:
`@Observable`; Cast SDK needs 16), bundle ID, Personal Team, Developer Mode, Rust XCFramework, privacy strings,
first-launch checks, Console logs, 7-day re-install procedure. Then, with the owner present: real build, sign, install.

**IOS-6 — verification on the iPhone.** Launch/navigation, Browser, video, music (background/lock screen), photos,
playlists, queues, player controls, subtitles, Chromecast/DLNA where hardware exists, background/foreground,
permission prompts, memory/performance, VoiceOver/Dynamic Type. Passed vs unsupported vs untested reported separately.

## 13. Approvals and credentials (owner)

| # | Decision | Needed by |
|---|---|---|
| 1 | Pull the official Swift Docker image (≈ 1–1.5 GB) and use it offline for `ios/` builds/tests | IOS-1 tests |
| 2 | Antigravity: fix sign-in (file-store) **or** let Claude write the iOS code itself, as for Android Batch 2 | IOS-1 implementation |
| 3 | iPhone model + iOS version (sets Xcode version and deployment target) | IOS-1 config (default iOS 17) |
| 4 | Mac access: borrowed Mac (route A/B), cloud Mac (C) or CI (D, needs a push) | IOS-5 |
| 5 | Apple Account sign-in inside Xcode, 2FA (owner types it; never stored in the repo) | IOS-5 |
| 6 | Bundle ID (e.g. `com.<owner>.zinccast`) | IOS-5 |
| 7 | Google Cast iOS SDK dependency; Info.plist local-network/Bonjour keys | IOS-4 |
| 8 | `UIBackgroundModes audio`; ATS media exception for http streams | IOS-2 |
| 9 | Rust Apple targets + XCFramework build + Swift binding generation (on the Mac, outside protected paths) | IOS-3/5 |
| 10 | Optional: $99 Developer Program; multicast entitlement request | after first install |

## 14. Risks

- Hand-written Xcode project may not open cleanly → fallback in the README: new Xcode project, drop in the folders (≈ 10 min).
- Swift code is unverified against the iOS SDK until a Mac session; budget a fix-up pass in IOS-5.
- AVPlayer format coverage is narrower than ExoPlayer (MKV, raw TS): user-visible "unsupported" states, not silent failure.
- Multicast entitlement may be refused even with a paid account → manual DLNA pairing stays the baseline.
- iOS background suspension ends local-file casting when the app leaves the foreground.
- Shared Rust changes (Android Batch 5) will require a binding regeneration that both platforms consume; schedule
  iOS-3 after it or pin the iOS integration to the current API.

## 15. Sources (checked 2026-12-06)

- Apple TN3179 Local network privacy — https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy
- Apple, managed capabilities — https://developer.apple.com/help/account/reference/provisioning-with-managed-capabilities/
- Apple, multicast networking — https://developer.apple.com/news/?id=0oi77447
- Apple, supported capabilities (iOS) — https://developer.apple.com/help/account/reference/supported-capabilities-ios
- Apple, memberships / Personal Team limits — https://developer.apple.com/support/compare-memberships/
- Apple, Xcode system requirements — https://developer.apple.com/xcode/system-requirements
- Apple, Xcode 26.6 release notes — https://developer.apple.com/documentation/xcode-release-notes/xcode-26_6-release-notes
- Apple WWDC22 Developer Mode — https://developer.apple.com/videos/play/wwdc2022/110344/
- Google Cast iOS sender setup — https://developers.google.com/cast/docs/ios_sender
- Google Cast iOS permissions and discovery — https://developers.google.com/cast/docs/ios_sender/permissions_and_discovery
- Google Cast release notes — https://developers.google.com/cast/docs/release-notes
- AWS EC2 Mac instances — https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-mac-instances.html
- swift.org Debian install — https://www.swift.org/install/linux/debian/
