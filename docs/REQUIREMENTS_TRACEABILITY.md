# Zinc Cast — requirements traceability matrix (Phases 0–7)

> Living document. Updated at each WP closure. Last update: 2026-12-01 (**Batch E host audit**: versioning DL-36, F-26, R8 minify check; **Batch D closed**: D2–D5 implemented, host-verified, android + security reviewed, corrections applied; P-2d native rebuild installed). Earlier: 2026-11-30 (Batch D started: D1 casting lifecycle + entry-point security closed; earlier the same day: Batch C Chromecast closed: implemented + host-tested, reviews closed; P-2c native rebuild installed, host-verified). Earlier: 2026-11-27 (Batch B Photos closed; P-1c archive; P-2b native rebuild installed, host-verified). Owner decisions D-12 (media access: Option A),
> D-13 (Chromecast via Google Cast Sender SDK; AirPlay unsupported; Fire TV via DLNA receiver apps), P-1, P-2 approved 2026-11-26.
> Research inputs: `~/ZincCast-Setup/12_PHASE1_CONSOLIDATED_RESEARCH_AUDIT.md` (kept unchanged as history).

Built 2026-11-26 by Claude Code from: handoff WP5-CLOSED, PROGRESS.md, 12 (audit F-01…F-27), 13 (D-1…D-11), 14 (plan),
all WP reports (WP-0, E, 1, 2, 3, 4a, 4a5, 4b, 5, 6), docs/*, and read-only code inspection at HEAD 7f77d97 + working tree.
Status key: **CV** complete & independently verified (host) · **IV** implemented, not fully verified (device pending) ·
**P** partial · **M** missing · **D** defective · **DF** deferred · **B** blocked (external approval/device).
No row is device-verified: no build has run on a device since WP-1 (D-11 open).

## Phase 0 — Preservation & baseline
| Req | Planned | Current | Evidence | Missing work | Status |
|---|---|---|---|---|---|
| P0-1 Local preservation branch | branch of uncommitted work | `preserve/2026-11-20-uncommitted` exists; HEAD/main untouched | WP-0 report, `git branch -a` | covers the 2026-11-22 tree (120 entries) only | CV (stale) |
| P0-2 Off-machine archive | verified Drive archive | WP-0 (2026-11-22, download-back PASS); P-1, P-1b (2026-11-26) and **P-1c (2026-11-27: worktree 915 files, bundle, native libs, 1 736 records; local verify 19/19)** uploaded by the owner, download-back waived | `tasks/p1c-preserve/P1C_REPORT.md` | Drive copies after WP-0 unverified (owner waiver, LIM-12) | CV local / P Drive |
| P0-3 Working-tree baseline | identical between sessions | porcelain list identical to pause-evidence + 2 WP-6 files; staged e3820d06… | this session | — | CV |
| P0-4 Bindings preserved | hashes recorded | zinc_ffi.kt 14043b94…, Swift/header/modulemap hashed | handoff | — | CV |
| P0-5 Packaged native libraries | match current Rust | **P-2d (2026-12-01):** 4 ABIs rebuilt from current Rust to match the G3 regenerated bindings (Batch D4), validated 61/61 (ELF/ABI, 16 KB on 64-bit, 155 FFI exports = bindings, 47/47 UniFFI checksums, OwnedFile `discard`, identical across ABIs), security-reviewed SAFE TO RUN, installed by the owner, installed bytes = reviewed 4/4, post-install JVM 601/599/0/2 (earlier: P-2c 2026-11-30, P-2b 2026-11-27) | `tasks/p2d-native-rebuild/P2D_REPORT.md`, LIM-02 | load on an emulator/device | CV host / B device |
| P0-6 Toolchain | Rust 1.100 / AGP 9.3.1 / SDK 36 / JDK 21 | builds and tests pass | WP-6 run | — | CV |
| P0-7 Sandbox + writer lock | agy confined, one writer | zc lock/snapshot/scope-check working | this session | — | CV |

## Phase 1 — Research audit findings (report 12)
| ID | Subject | Status now | Where |
|---|---|---|---|
| F-01 | bundled playlists | CV (removed, BYO) | WP-2 |
| F-02/F-15 | API 36, predictive back | IV | WP-1 (conditional) |
| F-03 | preservation | P (see P0-2) | WP-0 |
| F-04/F-21 | playlist fetch policy, redirects | CV host (loopback) | WP-4a |
| F-05 | restricted platforms/DRM | CV host | WP-3 |
| **F-06** | **6 destinations + 3 queues** (owner 2026-11-26; Radio cancelled) | **IV** — all six implemented, host-verified: navigation + Videos (WP-10); three persistent queues (WP-11); Music (Batch A); Photos (Batch B, 2026-11-27). Device verification pending (D-11) | D-4 build-out |
| F-07 | legal screens | DF (final text needs owner legal inputs D-9) | WP-7 |
| F-08 | READ_MEDIA_VIDEO policy | IV (declaration drafted) | WP-6 |
| F-09 | IPTV pipeline | IV host; native libs current (P-2d); runtime: LDPlayer Round 1 | WP-4b |
| F-10 | Home↔Browser flicker | M (diagnostics only) — B device | WP-5 |
| F-11/F-13/F-20 | renderer loss, clear data, pop-ups | IV | WP-5 |
| F-12 | docs drift | CV (docs) | WP-9 |
| F-14 | dataExtractionRules | IV | WP-6 |
| F-16 | DLNA volume range | IV host (Batch D4, DL-05 closed: SCPD allowedValueRange; LIM-39); TV unverified | Batch D4 |
| F-17 | DLNA profiles, subtitles to TV | P (no vendor profiles; a DLNA TV gets no subtitle files and the app says so; a Chromecast gets WebVTT beside a phone video, IV host, receiver unverified) | Batch 6 |
| F-18 | per-entry playlist headers | IV host (Batch D4, DL-06 closed, ADR-0002: phone player, DLNA relay/proxy, Chromecast refused); residuals DL-33, DL-34, LIM-40 | Batch D4 |
| F-19 | native symbols | DF (release phase, owner deferral) | WP-8 |
| F-22 | local-server nits | P (12 h lifetime, bind iface) | — |
| F-23 | WebMessage origin `*` | CV host (Batch D1: FrameReports origin binding + caps; LIM-38) | Batch D1 |
| F-24 | player retry tuning | DF → measure on LDPlayer Round 1 (DL-07; research: tune only from measurements) | — |
| F-25 | nav a11y insets/contrast | unverified (device) | — |
| F-26 | toolchain pin, deny bans | CV host (Batch E1: `rust/rust-toolchain.toml` 1.100.0; deny bans openssl/openssl-sys/native-tls; Gradle content filters D5) | D5, E1 |
| F-27 | "…aren't supported yet" wording | CV host (About: "AirPlay isn't supported"; DL-10 closed in Batch C) | Batch C |

## Phase 2 — Core functionality (6 destinations; Radio cancelled 2026-11-26)
| Req | Planned | Current implementation | Evidence | Missing | Status |
|---|---|---|---|---|---|
| Nav | 6-destination pie/fan | **WP-10 + six-destination reconcile:** two-tier quarter-donut fan (3 × 30° + 3 × 30°) with 6 destinations (Home, Browser, Videos, Live TV, Music, Photos); rail ≥ 48 dp items, scrolls when short (owner 2026-11-26); Go-to list 7 | `RadialGeometry.kt`, `QuarterDonutNavView.kt`, `NavRailView.kt`, `NavigationManager.kt`; `RadialGeometryTest` 9, `NavigationModelTest` 4, `BackPolicyTest` 13; suite 427/0 failed; lint 0; android + security reviews closed (C1, C2) | device/emulator rendering, TalkBack/keyboard/Switch Access, landscape rail (D-11) | IV |
| Home | discovery, quick access | shortcuts, cast history, featured card, smart search | `HomeScreen.kt` | per-destination "continue" rows once queues exist | IV |
| Browser | Brave-style browsing + detection | tabs, detection, restricted sites, pop-ups, clear data | WP-3, WP-5 | device verification | IV |
| Videos | local video library + queue | **WP-10:** own destination; title search (case/accent-insensitive), sort Recent/Name/Size/Duration (persisted), folder chips by BUCKET_ID, count, states permission/scanning/empty/no-match/**error + Try again**, auto-refresh (ContentObserver, debounced, ≥ 5 s throttle, only while started), search/folder survive recreate | `core/VideoLibrary.kt`, `LibraryScreen.kt`, `Platform.kt` (LocalMedia); `VideoLibraryTest` 13; reviews closed | API 34 partial media access, device verification | IV (library WP-10, queue WP-11) |
| Live TV | user-managed M3U only | BYO add/import, cache, filter, channel up/down, WP-4b pipeline | WP-2, WP-4a/4b | runtime needs native libs; F-18 | IV / B |
| Music | local music + queue, cast, background | **Batch A:** READ_MEDIA_AUDIO library (songs/albums/artists, search, persisted sorts, album/artist pages, artwork), permission states incl. permanently denied + revoked, background playback service (FGS mediaPlayback, MediaSession, MediaStyle notification, audio focus, noisy), mini player + Now Playing, persistent Music queue (WP-11 store) with play/shuffle/add/play next, resume after process death, DLNA cast of the current song | `core/Music*.kt`, `media/Music*.kt`, `ui/screens/MusicScreen.kt`, `MiniPlayerView`, `NowPlayingSheet`; `MusicLibraryTest` 15, `MusicPlaybackLogicTest` 11; suite 506 / 0 failed; lint 0; android review (blocker + 4 major closed in one correction) + security review PASS | device/emulator verification; Chromecast device test (LIM-34); TV auto-advance | IV (host-verified) |
| Photos | picked photos + queue, cast/slideshow | **Batch B:** Photo Picker multi-select only (no media-image permission, no scanning; D-12), persisted read grants (tri-state, released on remove/clear, reconciled on load), workspace = persistent Photos queue (cap 500 / 120 on API 26–29), grid with EXIF-correct thumbnails, selection/move/remove/clear, unavailable-photo handling; full-screen viewer (swipe, metadata, bounded decoding, "too large" message); slideshow on phone (intervals persisted, loop, screen-on, pause in background) and on TV (DLNA, JPEG cast copy ≤ 1920 px without metadata, generic "Photo n" title, `object.item.imageItem.photo`, single cast path, stop on TV end); Rust image MIME/class | `core/Photo*.kt`, `media/PhotoSlideshow.kt`, `ui/screens/PhotosScreen.kt`, `ui/components/PhotoViewerView.kt`, `MainActivity` photo cast, `zinc-core media.rs/serve.rs`; `PhotoLibraryTest` 13, `PhotoSlideshowTest` 12; suite 531 / 0 failed; lint 0; Rust 218 / 0 failed; android review + C1–C5 + re-review; security P9 PASS | device/emulator/TV verification (LIM-27, LIM-28); residual lows DL-22…DL-28 | IV (host-verified) |
| ~~Radio~~ | **Cancelled** by the owner 2026-11-26 (requirement withdrawn; not unfinished work) | navigation entry removed (six-destination reconcile) | — | — | N/A |
| Queues ×3 | independent, persistent | **WP-11:** Music, Videos, Photos queues — immutable model + ops (add, play next, remove, move, clear, select, next/previous, end, repeat), one store/file/writer per queue, crash-safe write (temp + fsync + rename + dir sync, CRC32), recovery (newer complete temp wins, corrupt file quarantined, failed read never overwritten), kind checks against cross-contamination; Videos: queue sheet, add / play next, phone playback with auto-advance and resume | `core/queue/*`, `player/QueuePlayback.kt`, `PlayerActivity.kt`, `ui/sheets/QueueSheet.kt`; `MediaQueueTest` 14, `QueueCodecTest` 14, `QueueStoreTest` 17, `QueuePlaybackTest` 7; suite 479 / 0 failed; lint 0; android + security reviews closed (C1, C2) | TV auto-advance (photos: phone-driven TV slideshow); device verification | IV (Videos WP-11, Music Batch A, Photos Batch B) |
| Playback persistence | resume positions | queue current-item position persisted per queue (WP-11); cast history records | `QueueStore.kt`, `PlayerActivity.kt` | resume outside queues | P |
| Casting | DLNA/UPnP + Chromecast (D-13) | DLNA/UPnP (Rust engine) **+ Chromecast (Batch C)**: Google Cast Sender SDK 22.3.1 + mediarouter 1.8.1 (no Compose, no androidx bump), Default Media Receiver; DLNA and Chromecast in one device list, one active target; sessions start/resume/suspend/end; remote links (Browser, history, Live TV with stream type LIVE) loaded directly; phone files (Videos, Music, Photos incl. TV slideshow) served by the engine to the Chromecast's IPv4 only (`share_local_media_to`, C2); controls/status in Dock, Remote, notification; failure messages; share revoked on stop/end/switch/failure/cancel and 60 s after the receiver stops (`LocalCastService` Chromecast mode); provider MIME types validated (Kotlin + Rust) | `cast/Chromecast*.kt`, `CastSessionGate.kt`, `ZincCastOptionsProvider.kt`, `MainActivity` cast paths, `media/LocalCastService.kt`, `zinc-ffi lib.rs share_local_media_to`, `zinc-core engine/mod.rs, media.rs`; `ChromecastMediaTest` 15, `CastSessionGateTest` 7, `UrlRedactionTest` 17, `ZincBridgeTest` +2; suite 555 / 0 failed; lint 0; Rust 221 / 0 failed; android + security reviews (C1, C2) with corrections C1b, C2b, C2c closed | P-2c native rebuild + owner install (required before any APK); device + Chromecast verification (LIM-34); header-requiring sources to Chromecast (LIM-33). AirPlay: **unsupported**. Fire TV: compatible DLNA receiver apps only | IV (host-verified) |
| Background operation | audio continues, controls | Music: foreground media service + MediaSession (Batch A); cast session MediaSessionCompat; no PiP | `media/MusicService.kt` | PiP (Videos); device verification | P |
| Legal/About | policy, terms, licences, non-affiliation | none | grep | WP-7 (final text deferred) | M / DF |

## Phase 3 — Reliability
| Item | Status |
|---|---|
| Crash/ANR sweep (main-thread I/O, FFI on main) | P: Batch D audit (sync FFI on main = short getters only; disk I/O off main) — runtime sweep → LDPlayer Round 1 |
| Process death / restoration (tabs after IO hop, Live pages, queues) | IV host (double rotation fixed Batch D2/DL-04; queues WP-11); runtime → LDPlayer Round 1 (T13) |
| WP-5 residuals: no clear watchdog; PARTIAL removes marker | IV host (Batch D2, DL-03/DL-04 closed; message precision batchD-fix1) |
| WP-4b: My playlists stale "Updated" row | D (DL-02, not reproducible from the record) → LDPlayer Round 1 |
| Playback stall/recovery | IV (PLAYBACK_RELIABILITY; F-24 tuning open) |
| Phone-file share lifecycle (revoke isolation, replay after revoke) | IV host (Batch D1: PhoneShares + ShareIdleWatch, JVM-tested; device behaviour D-11) |
| Cast failure/reconnect, discovery reliability | IV (ARCH remediation, runtime pending) |
| Network loss behaviour | not verified (device) |
| `onTrimMemory` / memory pressure handling | IV host (Batch D2, DL-12 closed: MemoryTrim; device behaviour unverified) |

## Phase 4 — UI/UX
Premium design system + remediation done for Home/Browser/Library/Live/sheets (docs ZINC_CAST_PREMIUM_*, VISUAL_ACCEPTANCE);
no app-wide audit since WP-2…WP-5 changes; WP-10 Videos/unavailable screens use the existing kit (not visually verified);
Music (Batch A) and Photos (Batch B) built with the existing kit, not visually verified on a device. Batch D3 accessibility code audit (labels, 48 dp, live regions, custom-view a11y) with fixes DL-13/14/18. F-10 open (device). TalkBack, Switch Access,
keyboard, predictive-back animation unverified. Status: P.

## Phase 5 — Compatibility
DLNA/UPnP implemented, LG quirk only; no Samsung/Sony matrix (F-17); emulator-only historical runs. No compatibility
matrix document; partial device plan (ARCHITECTURE_REMEDIATION §9). Chromecast implemented (Batch C, host-only; no Cast device tested); AirPlay unsupported; Fire TV via DLNA receiver apps only. Status: P / B.

## Phase 6 — Security & privacy
Per-WP security reviews all closed (WP-3, 4a, 4a5, 4b, 5, 6, 10, 11, Batch A, Batch B final review P9 PASS, P-2b libraries, Batch C final review PASS, P-2c installer SAFE TO RUN, **P-2d SAFE TO RUN**).
Batch D (2026-11-30…12-01): D1 closed DL-20, F-23/DL-09, HLS cap. **D2–D5 consolidated android + security review 2026-12-01: no High; 2 Medium (reqwest Referer overwritten on redirects; upgraded caches never refetched) + 5 Low fixed in batchD-fix1**; residuals DL-33…DL-35, LIM-39, LIM-40 (`tasks/batchD-fix1/REVIEW_TRIAGE.md`). Merged-manifest permission allowlist enforced (DL-27).
cargo audit (231 crates, 1 593 advisories) and cargo deny (advisories/bans/licenses/sources) PASS 2026-12-01. Status: IV host (device behaviour unverified).

## Phase 7 — Performance
Baselines: playlist transfer bench (WP-4b0), parser/filter tests. No launch, memory, frame, battery or casting-handoff
measurements on current code; these need a device (D-11). Status: M (host part) / B (device part).
