# Zinc Cast — Video Player & Remote Roadmap (assessment of "Zinc Cast Player & Remote.pdf")

**Date:** 2026-12-05 · Claude Code · task `player-assess` · **Status: assessment complete; Stage A implemented + host-tested (2026-12-05, `docs/STAGE_A_PLAYER_REPORT.md`; not device-verified; import limit now 3 MB).**
**Input:** `Zinc Cast Player & Remote.pdf` (34 pp., owner-supplied research). Read in full: executive summary, XPlayer
analysis, 14 player subsystems, subtitle/audio/Cast/DLNA/subtitle-casting/remote architecture, capability matrix,
security, performance, layer split, dependencies, backlog tables (Stages 1–3), acceptance criteria, limitations,
risks, bibliography. Treated as **claims to verify, not facts** (09_RESEARCH_DOCUMENT_INVENTORY rule).
Evidence words: implemented / built / tested / partial / planned / unavailable (AGENTS.md).

## 1. Verified baseline and corrections to the report

| Item | Report assumes | Repository fact (verified 2026-12-05) | Consequence |
|---|---|---|---|
| Media3 | 1.11.0 | **1.9.4** (`android/app/build.gradle.kts:259-263`), pinned by decision (`.claude/rules/android.md`) | **No upgrade.** Every API the plan needs exists in 1.9.4 (checked with `javap` on the cached AARs): `ForwardingRenderer` (full delegate incl. `render`, `resetPosition`), `DefaultRenderersFactory.buildTextRenderers` (protected), `MediaItem.SubtitleConfiguration`, `TrackSelectionOverride`, `TrackSelectionParameters.Builder.setPreferredAudioLanguages/…TextLanguages`, `AspectRatioFrameLayout` resize modes, `PlayerView.setResizeMode/setTimeBarScrubbingEnabled/getSubtitleView`, `ExoPlayer.setSeekParameters/getVideoFormat/getAudioFormat`. `TextRenderer.experimentalSetLegacyDecodingEnabled` is present (not used). |
| Google Cast SDK | "Google Cast SDK" | `play-services-cast-framework` **22.3.1** + `mediarouter` 1.8.1; Default Media Receiver; `media3-cast` deliberately not used | `Cast.Listener` (`onVolumeChanged`, `onApplicationDisconnected`, `onStandbyStateChanged`), `CastSession.addCastListener/getVolume/isMute/setMute`, `RemoteMediaClient.setActiveMediaTracks/setStreamVolume/setPlaybackRate/requestStatus/setTextTrackStyle` all present in 22.3.1. |
| minSdk | API 24 | **26** | PiP (API 26+) is available on every supported device; the report's API 24–25 fallback is moot. |
| Persistence | DataStore / Room | Neither is a dependency | Use existing app-private JSON/SharedPreferences patterns (crash-safe writer as in `core/queue/QueueStore.kt`). **No new dependency.** |
| MediaSessionService | Media3 `MediaSessionService` | `media3-session` is **not** a dependency; Music uses `androidx.media` `MediaSessionCompat` (`media/MusicService.kt:125`) | Stage B either reuses the `MediaSessionCompat` pattern (no new dependency) or the owner approves `media3-session:1.9.4` (OD-3). |
| ProcessLifecycleOwner | lifecycle-process | Not a dependency | Drive DLNA poll suspension from Activity lifecycle (already how the Remote is hosted). |
| Charset/subtitle work in Rust | Rust via UniFFI | Any new FFI export needs an owner-run binding regeneration + native rebuild/installation | Stage A does import/normalisation **in Kotlin** (local playback needs no Rust); Stage C adds Rust SRT/ASS→WebVTT + serving, which needs the owner checkpoint anyway (D-7). |
| ASS override tags | must be stripped by Zinc Cast | Media3's `SsaParser` already strips `{…}` override blocks | Only ASS **drawing** lines (`\p1`…) need dropping at import (they would show as `m 0 0 l …`). To verify on LDPlayer. |
| Speed range | 0.25–4.0× | Media3's settings menu offers 0.25–2.0× today | Stage A keeps speed available in our own sheet (0.5–2.0×); Stage B extends to 0.25–4.0× with steppers. |

## 2. Gap assessment and requirements traceability matrix

Status: **I** implemented (host-tested where a test is named) · **P** partial · **M** missing · **C** compliant by absence ·
**V** needs verification. Stage = where the gap is closed. Tests: JVM unit tests under `android/app/src/test/…`,
instrumented under `android/app/src/androidTest/…` (run on LDPlayer only).

### 2.1 Local player (report §4, §16 Stage 1–2)
| ID | Recommendation | Status | Source (current) | Existing tests | Stage |
|---|---|---|---|---|---|
| PR-01 | Tier 1 overlay: back, title, Cast route, overflow; centre prev/play/next; bottom time + seek bar; auto-hide 3.5 s, stays while paused | P — back/title/cast/±10/prev-next(chapter/channel/queue)/3.5 s present; no overflow, quick mute, orientation lock, screen lock, resolution badge | `player/PlayerActivity.kt:675-729`, `:453-491` | `PlayerUiTest` (androidTest) | A |
| PR-02 | Tier 2 pills: Speed, Subtitles, Audio, Aspect | M — Media3 subtitle button + settings gear stand in (unstyled) | `PlayerActivity.kt:681` | — | A (Speed/CC/Audio), B (Aspect) |
| PR-03 | Tier 3 overflow: A-B, background audio, PiP, decoder, media info, sleep timer | M | — | — | A (Media info), B (rest) |
| PR-04 | SurfaceView default; gradient scrims | P — PlayerView default surface; top gradient | `PlayerActivity.kt:707` | — | A (bottom scrim via Media3 default) |
| PR-05 | Orange played / grey buffered; keyframe seek while dragging, exact on release; floating time pill | P — colours done; Media3 seeks on release (exact); no live scrub preview | `PlayerActivity.kt:686-689` | — | A (scrub: CLOSEST_SYNC while dragging, EXACT on release) |
| PR-06 | Vertical brightness (left) / volume (right) drags | **I** | `PlayerActivity.kt:900-948`, `player/PlaybackSession.kt:187` (`Levels`) | `PlaybackReliabilityTest` (Levels), `PlayerUiTest.brightnessIsWindowOnly…`, `…volumeButtonsHardwareKeysAndMute` | — |
| PR-07 | Horizontal drag seek in a safe zone with delta overlay | M | — | — | A |
| PR-08 | Double-tap left/right third ±10 s, stacking | M | — | — | A |
| PR-09 | Volume = STREAM_MUSIC 0–100 %, mute at 0; brightness window-only, restore on exit | **I** (min 2 % instead of 1 %; quick mute = player gain, phone volume untouched) | `PlayerActivity.kt:555-586` | `PlayerUiTest` | — |
| PR-10 | Speed chips 0.5–2.0 + 0.05 steps to 4.0 | P — Media3 menu 0.25–2.0 | Media3 default | — | A (chips), B (steppers to 4.0) |
| PR-11 | Subtitle sheet: Off, embedded, imported, Import…, timing offset −0.5/−0.1/+0.1/+0.5/Reset, style presets | P — embedded selection via Media3 button | Media3 default | — | A (all but style), B (style) |
| PR-12 | Audio sheet: language, channels, codec, support status | P — Media3 list (language only) | Media3 default | — | A |
| PR-13 | Orientation follows video aspect; manual lock that leaves global auto-rotate alone | **P/conflict** — fullscreen forces `SENSOR_LANDSCAPE`, so 9:16 videos open sideways | `PlayerActivity.kt:659-665` | `PlayerUiTest.fullscreenToggle` | A |
| PR-14 | Aspect modes Fit/Fill/Stretch/16:9/4:3 + pinch zoom 100–200 % | M | — | — | B |
| PR-15 | Screen lock (all gestures off, Unlock pill ≈2.5 s) | M | — | — | A |
| PR-16 | Per-item resume (position, duration, audio lang, subtitle id) + "Resumed · Start over" | P — rotation/process via `onSaveInstanceState`; queue entries persisted (WP-11); **no per-item store outside queues** | `PlayerActivity.kt:149-194, 299-323`, `core/queue/QueueStore.kt` | `QueuePlaybackTest`, `QueueStoreTest` | A |
| PR-17 | PiP on Home with Play/Pause and +10 s RemoteActions | M | — | — | B |
| PR-18 | Background audio-only with session + notification + lock screen | M for video (Music has its own service) | `media/MusicService.kt` | `MusicPlaybackLogicTest` | B |
| PR-19 | Media info inspector (container, codecs, resolution/fps, HDR, decoder path, streams) | M — decoder names already collected | `player/PlaybackController.kt:112-113`, `PlaybackSession.kt:22-89` | — | A |
| PR-20 | Diagnostic error cards: retry, retry with SW decoder, relocate revoked file, cast compatibility | P — categorised causes + Try again / Next / Open elsewhere; **automatic** decoder exclusion and track fallback | `player/PlaybackFailure.kt`, `ZincPlayers.kt:105-131`, `PlaybackController.kt:195-232` | `PlaybackReliabilityTest` | A (choose file again, media info), B (manual decoder) |
| PR-21 | Sleep timer one tap deep | M | — | — | B |

### 2.2 Subtitles (§5, §12)
| ID | Recommendation | Status | Source | Tests | Stage |
|---|---|---|---|---|---|
| SU-01 | Embedded SRT/VTT/TTML/CEA/SSA via Media3; side-loaded `SubtitleConfiguration` | P — embedded: Media3 default; side-load: M | `ZincPlayers.kt:203-232` (no subtitle configs) | — | A |
| SU-02 | Live timing offset via `ForwardingRenderer` around text renderers; reset per item | M (API verified present in 1.9.4) | — | — | A |
| SU-03 | Strip unrendered ASS override tags; libass deferred | P/V — Media3 strips override blocks; drawing lines not handled | — | — | A (drop drawing lines) |
| SU-04 | OpenDocument import, copy into `filesDir/subtitles/<videoKey>/` | M | — | — | A |
| SU-05 | Normalise UTF-8/16 BOM, Windows-1251/1252, ISO-8859-1 → UTF-8 | M | — | — | A (auto detect), B (manual encoding override) |
| SU-06 | Sidecar match by filename stem in a user-granted folder | M | — | — | B |
| SU-07 | Show format, inferred language, short preview | M | — | — | A (format, cue count, language from file name), B (preview) |
| SU-08 | Reject oversized (10 MB), binary, malformed; cue cap; strip `<script>`/`javascript:` | M | — | — | A |
| SU-09 | No third-party subtitle download in MVP | **C** | — | — | — |

### 2.3 Audio tracks (§6)
| ID | Recommendation | Status | Source | Tests | Stage |
|---|---|---|---|---|---|
| AU-01 | Track list from `Tracks`; in-place switch via `TrackSelectionOverride` | P (Media3 menu) | — | — | A |
| AU-02 | Preferred primary/secondary language memory applied on load | M | — | — | A |
| AU-03 | Label unsupported (DTS/AC-3 without decoder) and fall back to a playable track | P — `assessTracks` notice + Media3 selects supported tracks | `PlaybackController.kt:260-276`, `PlaybackFailure.kt:190-208` | `PlaybackReliabilityTest` | A (label in sheet) |
| AU-04 | No local audio delay | **C** | — | — | — |
| AU-05 | No unlicensed AC-3/DTS software decoding | **C** (no FFmpeg extension) | — | — | — (OD-2) |

### 2.4 Chromecast (§7)
| ID | Recommendation | Status | Source | Tests | Stage |
|---|---|---|---|---|---|
| CC-01 | `RemoteMediaClient.Callback` + `ProgressListener` as the truth | **I** | `cast/ChromecastManager.kt:288-306` | `ChromecastMediaTest` | — |
| CC-02 | `Cast.Listener` for device volume/mute/standby/app disconnect | M | — | — | C |
| CC-03 | Incoming updates never echo commands (`fromUser`) | P — one SetVolume per gesture on stop-tracking; incoming level set programmatically | `ui/sheets/RemoteSheet.kt:135-137, 167` | — | C |
| CC-04 | Pending-command indicator; no permanent optimistic state | M | — | — | C |
| CC-05 | Position interpolation from `currentTime` + `playbackRate` | P — `approximateStreamPosition`, 1 s progress | `ChromecastManager.kt:357-378` | — | C |
| CC-06 | Re-attach + `requestStatus()` after app restart | P — session resume handled; `requestStatus` never called | `ChromecastManager.kt:243-260` | `CastSessionGateTest` | C |
| CC-07 | Cast mute control + state | M | — | — | C |
| CC-08 | Speed/queue controls only when `supportedMediaCommands` allows | M | — | — | C |

### 2.5 DLNA/UPnP (§8)
| ID | Recommendation | Status | Source | Tests | Stage |
|---|---|---|---|---|---|
| DL-A1 | AVTransport Play/Pause/Stop/Seek/GetTransportInfo/GetPositionInfo | **I** | `rust/crates/zinc-core/src/dlna/actions.rs`, `dlna/session.rs` | `rust/crates/zinc-core/tests/engine.rs` | — |
| DL-A2 | RenderingControl Get/SetVolume | **I** (volume shown only after GetVolume answers) | `dlna/actions.rs`, `engine/session.rs:219-220` | `tests/engine.rs` | — |
| DL-A3 | Get/SetMute | M | — | — | C |
| DL-A4 | GENA SUBSCRIBE/renew/NOTIFY LastChange | M (no SUBSCRIBE anywhere in the tree) | — | — | C |
| DL-A5 | Adaptive polling: ~2 s playing, 5 s paused, suspended in background, volume polled only without GENA | P — fixed `status_poll_interval` + failure cap | `engine/session.rs:73-146`, `zinc-ffi/src/lib.rs:775-833` | `tests/engine.rs` | C |
| DL-A6 | SCPD capability check; `supportsRemoteVolume=false` after repeated errors | P — RC SCPD parsed for volume range | `dlna/description.rs:201-282` | Rust unit tests | C |
| DL-A7 | Samsung `sec:CaptionInfoEx` best effort | M | — | — | C (OD-5) |

### 2.6 Subtitle casting and unified remote (§9–§10, §12–§13)
| ID | Recommendation | Status | Source | Tests | Stage |
|---|---|---|---|---|---|
| SC-01 | Rust SRT/ASS→WebVTT, sanitise, bake offset, streaming conversion | M | — | — | C |
| SC-02 | Token-scoped LAN server serves the subtitle next to the video | P — 128-bit token, peer allowlist, 206/HEAD, 64 KiB chunks; **one share at a time** | `rust/crates/zinc-core/src/serve.rs:1-46, 93-140` | `serve.rs` tests | C |
| SC-03 | Cast `MediaTrack` (text/vtt) + reload at current position on change | M | `cast/ChromecastMedia.kt` (no tracks) | `ChromecastMediaTest` | C |
| SC-04 | CORS headers + OPTIONS preflight | M (GET/HEAD only) | `serve.rs` | — | C |
| SC-05 | Plain explanation for generic DLNA (no subtitle injection / track switching) | M | — | — | C |
| RS-01 | One immutable `RemoteSessionState` for both protocols | P — protocol-neutral `PlaybackStatus` + `RemoteModel` | `ui/sheets/RemoteSheet.kt:21-27`, `cast/ChromecastManager.kt:357` | — | C |
| RS-02 | Explicit capability flags gate every control | P — seek needs duration; volume after GetVolume | `RemoteSheet.kt:30-34` | — | C |
| RS-03 | Mini-controller on all six destinations | **I** (Cast Dock) | `ui/components/CastDockView.kt` | `NavigationModelTest` | — |
| RS-04 | Disconnect offers Stop on TV / Resume on phone | P — `disconnect(stopCasting)` | `ChromecastManager.kt:178-197` | — | C |
| SE-01 | No `MANAGE_EXTERNAL_STORAGE`; SAF only | **C** | `AndroidManifest.xml` | `PrivacyConfigTest` | — |
| SE-02 | LAN-only bind, no listing, no path concatenation | **I** | `serve.rs` | `serve.rs` tests | — |
| SE-03 | Log redaction (URIs, paths, titles, IPs, tokens) | **I** | `player/PlaybackSession.kt:11-15`, `UrlRedaction` | `UrlRedactionTest` | keep |
| SE-04 | Subtitle files never leave the device via backup | **I** (all domains excluded) | `res/xml/data_extraction_rules.xml` | `PrivacyConfigTest` | — |
| PF-01 | HW decode first, SW only after a decoder failure | **I** | `ZincPlayers.kt:105-131, 188-190` | `PlaybackReliabilityTest` | — |

## 3. Technical conflicts and items that need verification
1. **Media3 version** (report 1.11.0 vs pinned 1.9.4): no feature needs the upgrade → stay (OD-6).
2. **Subtitle offset renderer internals:** Media3 1.9.4 `TextRenderer` parses during extraction and discards cues behind
   the render position. Shifting subtitles *later* after cues were discarded can drop the cue on screen for up to the
   shift amount; shifting while paused updates at ExoPlayer's paused render tick (≈1 s), not 16 ms. Acceptable;
   **verify on LDPlayer** with a side-loaded SRT and an embedded MKV track (acceptance A-S2).
3. **Adding a subtitle mid-playback** re-prepares the item in Media3 (new `SubtitleConfiguration`): one short rebuffer at
   the current position. Only the *offset* is zero-rebuffer, as the report states.
4. **Double-tap vs Media3 controls:** taps on visible controls must keep working; double-tap seek is therefore active
   only while the controls are hidden (then a confirmed single tap shows them; ≈250 ms delay). Off under TalkBack.
5. **Orientation vs fullscreen:** current fullscreen = forced landscape. Stage A separates *immersive* (system bars)
   from *orientation* (auto by aspect, or user lock), restoring `UNSPECIFIED` on exit.
6. **Media3 settings gear** duplicates our Speed/Audio sheets; Stage A hides it and the Media3 CC button once our
   sheets cover speed, audio and subtitles (no lost function).
7. **One share at a time** in `serve.rs` blocks video + subtitle casting; Stage C needs a share *bundle* (one token, a
   few resources) — Rust + FFI change, owner binding regeneration (D-7).
8. **CORS `*`** on a token-scoped, peer-allowlisted server: low risk but a security-review item (OD-9).
9. **Cast volume semantics:** bind the slider to `CastSession` device volume only; never infer IR/CEC amplifier volume.
   `onVolumeChanged` fires only for the Cast device's own volume — UI copy must not promise more.
10. **DLNA GENA:** needs a TCP callback listener on the LAN interface (new inbound surface) — security review, bounded
    body size, SID validation, only from the renderer's IP.
11. **Samsung `sec:CaptionInfoEx`** and any TV behaviour: unverifiable without a TV (D-11 gate) → ship hidden or
    marked "experimental" only after an authorised TV test (OD-5).
12. **Custom Web Receiver:** needs Cast Developer Console registration + public HTTPS hosting + maintenance (OD-1).

## 4. Proposed architecture (fits Kotlin Views + Media3 1.9.4 + Rust/UniFFI)
- **Player UI** (`PlayerActivity` + new `player/PlayerSheets.kt`): renders `PlaybackController.state` and reads
  `Tracks`/formats on the main thread; no protocol logic. Gesture classification in a pure `player/PlayerGestures.kt`.
- **Playback layer** (`PlaybackController`, `ZincPlayers`): builds `MediaItem` with side-loaded
  `SubtitleConfiguration`s; `ZincRenderersFactory` wraps text renderers in `SubtitleOffsetRenderer`
  (`AtomicLong` offset, reset on every `open`); track preferences applied through `TrackSelectionParameters`.
- **Local stores** (pure + IO, app-private, excluded from backup): `PlaybackMemory` (per-item resume + audio/subtitle
  choice + offset, keyed by SHA-256 of the URL, bounded LRU, crash-safe atomic write off the main thread);
  `SubtitleLibrary` (imported files under `filesDir/subtitles/<key>/`, index JSON).
- **Subtitle import** (`player/SubtitleImport.kt`): pure validation/decoding/sanitising, IO copy with a hard byte cap.
- **Stage C:** `RemoteSessionState` (immutable data class with `capabilities`) produced by a `CastSessionController`
  (wrapping `ChromecastManager` + `Cast.Listener`) and a `DlnaSessionController` (engine events); Rust gains GENA,
  adaptive polling, mute, SRT/ASS→WebVTT, bundle shares with CORS. Kotlin↔Rust calls stay coarse (no per-frame FFI).

## 5. Dependency assessment
| Need | Decision |
|---|---|
| Media3 upgrade | **Not needed**; stay on 1.9.4 (pinned). |
| `media3-session` | Only if the owner prefers it for Stage B video background play (OD-3); otherwise reuse `androidx.media` 1.7.0 (present). |
| FFmpeg / software AC-3/DTS | **Excluded** (licensing, OD-2; also not on Maven — would need a native build). |
| DataStore / Room / lifecycle-process | Not added; existing patterns suffice. |
| Rust crates for charset (e.g. `encoding_rs`) | Stage C only if needed for Rust-side conversion; Kotlin's JDK charsets cover Stage A. New crate = approval + `deny.toml`. |
| Cast Web Receiver SDK (hosted) | Only with OD-1. |

## 6. Receiver capability matrix (what Zinc Cast will expose)
| Feature | Phone (Media3 1.9.4) | Chromecast — Default Media Receiver | DLNA TV (generic) | Shown when |
|---|---|---|---|---|
| Play/Pause/Stop | yes | yes | yes (some TVs refuse Pause on some containers → error shown) | always; DLNA errors surfaced |
| Seek | yes (VOD) | yes (VOD) | when the TV reports a duration and our server serves 206 | duration known |
| Volume | media stream | Cast **device** volume (`CastSession`) | RenderingControl, if GetVolume answers | receiver reported a value |
| Mute | player gain | `CastSession.setMute` (Stage C) | Get/SetMute if declared (Stage C) | receiver declares/answers |
| TV-remote changes reflected | n/a | play/pause/seek always; volume only if the Cast device's own volume changed | only via GENA LastChange or polling, if the TV reports it | **never claim IR/CEC amplifier volume** |
| Embedded subtitle selection | yes | HLS/DASH manifest tracks only | **no** (TV remote) | Cast: tracks in `MediaInfo`; DLNA: explanation |
| External subtitle | yes (import) | yes, WebVTT over CORS (Stage C), reload on change | **no**; Samsung `sec:CaptionInfoEx` only after a TV test (OD-5) | capability flag |
| Subtitle timing | live (renderer) | re-offset WebVTT + reload (Stage C) | no | capability flag |
| Audio track switching | yes | **no** on Default Receiver (Custom Web Receiver only, OD-1) | **no** | phone only; Cast shows a locked info chip |
| Speed | 0.5–2.0× (A), 0.25–4.0× (B) | 0.5–2.0× if `supportedMediaCommands` allows | no | capability flag |
| Queue next/previous | yes | Cast queue (Stage C) | app-orchestrated on STOPPED (TV-verified later) | capability flag |

## 7. Prioritised implementation plan (batches; ≤3 large files per agy run, `--timeout 1500`)
**Stage A — Complete local Video Player** (standing authorisation; no new dependency, no FFI, no manifest change)
- A1 `player/SubtitleImport.kt`, `player/PlaybackMemory.kt`, `player/TrackOptions.kt` — pure logic + IO helpers.
- A2 `player/SubtitleOffsetRenderer.kt`, `player/ZincPlayers.kt`, `player/PlaybackController.kt` — renderer wrapper,
  side-loaded subtitles, offset reset, preferences, media-info snapshot.
- A3 `player/PlayerGestures.kt`, `player/PlayerSheets.kt` — gesture classifier; Subtitles/Audio/Speed/Media-info/
  overflow sheets (Zinc glass, 48 dp targets, TalkBack labels).
- A4 `player/PlayerActivity.kt` — wiring: gestures, lock, quick mute, orientation, pills, sheets, resume chip, SAF
  import, choose-file-again.
- A5 tests: `SubtitleImportTest`, `PlaybackMemoryTest`, `PlayerGesturesTest`, `TrackOptionsTest`.
- Then one consolidated review (android-reviewer; security-reviewer for the untrusted-file import path), one
  correction batch, guarded `testDebugUnitTest` + `lintDebug`, scope/integrity checks.

**Stage B — Advanced Player:** PiP (manifest `supportsPictureInPicture`, RemoteActions); background audio via
`MediaSessionCompat` service for video (OD-3); speed 0.25–4.0× steppers; aspect modes + pinch zoom; A-B loop; sleep
timer; manual decoder switch (HW/SW among *installed* MediaCodec decoders only); subtitle style presets; sidecar
matching via user-granted `OpenDocumentTree` + manual encoding override + cue preview; video thumbnails via
`ContentResolver.loadThumbnail` with a bounded cache.

**Stage C — Advanced Casting & Remote:** `RemoteSessionState` + capability flags; `Cast.Listener` volume/mute/standby/
takeover; `requestStatus` on re-attach; pending-command indicator; no-echo sliders; Rust GENA (subscribe/renew/
NOTIFY, SID + peer checks, bounded bodies) + adaptive polling + Get/SetMute + error-based capability downgrade; Rust
WebVTT conversion + bundle share + CORS/OPTIONS; Cast `MediaTrack` + reload at position; DLNA limitation copy;
Custom Web Receiver **evaluation document only** unless OD-1 approves. Needs owner binding regeneration + native
installation (D-7) and TV verification (D-11).

## 8. Acceptance criteria
**Stage A (host = JVM unit tests; E = LDPlayer emulator, when authorised)**
- A-G1 Vertical left/right drags change window brightness / media volume (existing behaviour unchanged). (E)
- A-G2 Horizontal drag starting ≥32 dp from the side edges and outside top 96 dp / bottom 140 dp seeks; overlay shows
  signed delta and target time; seek applied once on release; ignored for live/unseekable items. (host: classifier; E)
- A-G3 With controls hidden, double-tap in the left/right third seeks −/+10 s; further taps within 700 ms stack
  (−20, −30 …); centre double-tap toggles play/pause; disabled under touch exploration. (host; E)
- A-G4 Screen lock: all gestures and controls off; a tap shows only Unlock for 2.5 s; rotation stays as set. (E)
- A-G5 Quick mute toggles player gain only; phone volume unchanged. (E: existing `PlayerUiTest` still passes)
- A-G6 Portrait video (height > width) opens portrait, landscape video opens landscape; the user lock persists for
  the session; global auto-rotate never written; orientation `UNSPECIFIED` restored on exit. (E)
- A-S1 Import via the system picker accepts `.srt .vtt .ass .ssa .ttml/.xml`; rejects > 10 MB (by declared size *and*
  by bytes read), binary payloads (NUL bytes), unrecognised content and > 20 000 cues, with a specific message. File
  names never form paths; labels strip directories and control chars. (host)
- A-S2 UTF-8 (with/without BOM), UTF-16 LE/BE BOM, Windows-1251 Cyrillic and Windows-1252 Latin files are stored as
  UTF-8 without corruption; `<script>` blocks and `javascript:` text removed; ASS drawing lines dropped. (host)
- A-S3 Offset stepper (−0.5/−0.1/+0.1/+0.5 s, Reset) shifts cues without re-preparing the player (no `STATE_BUFFERING`
  transition caused by the change), range ±30 s, shown as "+1.5 s"; offset resets to 0 on the next item unless the
  item's remembered offset applies. (host: offset holder; E: −1.5 s/+2.0 s visual)
- A-S4 Subtitle sheet lists Off, embedded text tracks (language + format) and imported tracks; selection persists per
  item. (E)
- A-T1 Audio sheet lists each audio track with language, channel layout (Mono/Stereo/5.1/7.1) and codec
  (AAC/Opus/AC-3/E-AC-3/DTS/TrueHD/MP3/FLAC/Vorbis); unsupported tracks shown disabled "Not supported on this phone";
  switching uses `TrackSelectionOverride` (no re-prepare). (host: labels; E)
- A-T2 The chosen audio language becomes the preferred language and is applied to the next item. (host; E)
- A-R1 Per-item resume for non-live items: saved on pause, every 10 s while playing, on stop and on item change;
  resumes when 5 s < position < duration − max(30 s, 5 %); chip "Resumed at m:ss · Start over" for 6 s; finished
  items are forgotten; at most 300 entries (LRU); keys are SHA-256 hashes, no URLs or titles stored. (host)
- A-R2 Process death mid-playback resumes within 10 s of the last position. (E)
- A-E1 A revoked/missing phone file offers "Choose the file again" (system picker, video/*); Media info sheet shows
  container, video/audio codec, resolution, frame rate, HDR transfer (PQ/HLG) when known, bitrate, decoder name and
  hardware/software (API 29+), never the URL. (E)
- A-Q1 `testDebugUnitTest` 0 failures; `lintDebug` 0 errors; scope check PASS; no new dependency, permission or FFI.

**Stage B:** PiP enters on Home while playing (API 26+), aspect clamped to 1:2.39–2.39:1, Play/Pause and +10 s
actions; background audio continues with notification + lock-screen controls and stops on noisy/focus loss; speed
0.25–4.0× applied or corrected by Media3; A-B loop seeks to A within 300 ms of passing B; aspect/zoom label shown;
sidecar match only inside a user-granted tree; manual decoder list only shows installed decoders.
**Stage C:** report §17 Chromecast 1–3 and DLNA 1–3, with "TV" items evidenced only in an authorised D-11 session;
host evidence = Rust GENA/CORS/conversion tests + curl checks against the local server (404 without token, CORS and
`text/vtt; charset=utf-8` with token, 206 ranges).

## 9. Test strategy
- **Host (always):** JVM unit tests for every pure unit (gesture classifier, import validation/charset/sanitiser,
  memory store, track labels, offset holder); guarded Gradle wrapper with `timeout 600` + `sync` (crash-safe rule);
  `lintDebug`; Rust `cargo test -p zinc-core` for Stage C; scope check + snapshot integrity.
- **LDPlayer (emulator, debug identity, only when authorised — OD-7):** test media set (H.264 MP4 portrait + landscape,
  multi-audio MKV with AAC + AC-3 + embedded SRT/ASS, Windows-1251 SRT, UTF-16 SRT, 15 MB fake `.srt`, renamed
  binary, `<script>` SRT); scripted checks via `uiautomator dump` + screenshots for A-G*, A-S*, A-T*, A-R2
  (`am kill` while playing), A-E1 (revoke via deleting a MediaStore copy); existing `PlayerUiTest`/`PlaybackMatrixTest`.
  LDPlayer limits: x86_64 + libhoudini, software codecs, no HDR → HDR/decoder rows are "emulator only".
- **Physical device / TV:** D-11, separately gated; nothing in this roadmap is claimed device- or TV-verified.

## 10. Unresolved product-owner decisions
| ID | Decision | Recommendation |
|---|---|---|
| OD-1 | Custom Web Receiver (Cast Console registration, public HTTPS hosting, maintenance) | Defer; ship Stage C on the Default Media Receiver with documented limits; write an evaluation note only. |
| OD-2 | Software AC-3/DTS decoding (FFmpeg) | No; label unsupported tracks honestly. |
| OD-3 | Stage B video background playback: new `media3-session:1.9.4` vs existing `MediaSessionCompat` | Reuse `MediaSessionCompat` (no new dependency). |
| OD-4 | DLNA unsupported format/subtitle policy | Honest guidance ("play on phone", "use the TV remote", "use Chromecast for external subtitles"); no on-phone transcoding. |
| OD-5 | Samsung `sec:CaptionInfoEx` injection | Implement only with an authorised Samsung TV test; otherwise do not expose. |
| OD-6 | Media3 upgrade to 1.11.x | Not needed; stay on 1.9.4. |
| OD-7 | LDPlayer verification round for Stage A (debug identity, install via ADB) | Approve one round after Stage A host verification. |
| OD-8 | Online subtitle search | Excluded from MVP (legal/privacy review first). |
| OD-9 | CORS `Access-Control-Allow-Origin: *` on token-scoped shares (Stage C) | Accept with security review; tokens + peer allowlist remain the control. |
| OD-10 | Stage C FFI changes → owner binding regeneration + native installation | Schedule when Stage C Rust is ready. |
