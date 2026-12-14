# Zinc Cast — Player, Casting & UX Upgrade: audit and plan

**Date:** 2026-12-05 · Claude Code (controller) · task `upgrade-plan` · **Status: Batch 2 done (2026-12-05, see below); Batch 3 next.**
**Inputs:** owner directive "Player, Casting & UX Upgrade" (2026-12-05); `Zinc Cast Player & Remote.pdf` (34 pp., unchanged
since the full-read reconciliation in `docs/ZINC_CAST_PLAYER_REMOTE_ROADMAP.md`, sha256 `714aa051…`; its §17 acceptance
criteria and §18 limitations were re-checked for this plan); owner screen recording `screen-20261205-183022.mp4`
(2 min 42 s, 1080×2408 portrait, build **40013 / 0.4.0-alpha.13**, captured by the owner; every distinct state
reviewed: 162 frames at 1 fps, 85 distinct states, close-ups at 0:12–0:14, 1:07–1:09, 1:27–1:29, 2:09–2:16, 2:25–2:33);
the repository at `main@7f77d97` plus uncommitted work.
Frames contain personal media and are kept outside the repo: `~/ZincCast-Setup/tasks/upgrade-plan/recording/`.
Status words: implemented / built / host-tested / emulator-verified (LDPlayer) / device-verified / TV-verified / planned.

## 1. Executive assessment
- **Local player:** Stage A is implemented and host-tested (654 tests), **not yet emulator-verified**. Stage B (PiP,
  background video, aspect/zoom, A-B loop, speed 0.25–4×, sidecar subtitles, subtitle style, manual decoder) is **missing**.
- **Chromecast remote:** receiver status callbacks exist (CC-01); device volume/mute listener, `requestStatus` on
  re-attach, echo suppression, pending-command state and capability gating are **missing/partial**. Kotlin-only work.
- **DLNA remote:** AVTransport + RenderingControl volume exist; **GENA, mute, adaptive polling, error-based capability
  downgrade are missing**. Rust + FFI work → needs the owner's binding regeneration (hard rule 3).
- **External subtitle casting:** missing end to end (Rust WebVTT conversion, multi-resource share, CORS, Cast `MediaTrack`).
- **UX:** the recording shows a cluttered bottom (nav trigger + mini player + "Choose a TV" pill = three floating
  layers), a Browser rendering defect, verbose copy (Live TV, Settings, sheets), and a Photos screen that still
  offers Phone slideshow and large Add/Cast buttons. One defect candidate (94-item queue) was **disproved** by the
  frames (the owner pressed *Add to queue* at 2:31).
- **Order change:** Rust work for DLNA (Batch 5) and subtitle casting (Batch 6) is merged into **one Rust batch** so the
  owner regenerates bindings **once**; Kotlin wiring for both follows that checkpoint.

## 2. Requirement status matrix
Legend: **V** complete + emulator-verified · **H** implemented, host-tested, not device-verified · **P** partial ·
**M** missing · **U** unsupported by receiver/protocol · **A** needs approval. IDs from the roadmap §2.

| Area | Requirement | Status | Evidence / gap | Batch |
|---|---|---|---|---|
| Stage A | Gestures, seek drag, double-tap (PR-06/07/08) | H | `PlayerGestures`, `PlayerUiTest` | 3 (LDPlayer) |
| Stage A | Brightness / volume / quick mute (PR-09) | H (R1 emulator for volume keys) | `PlayerActivity` | 3 |
| Stage A | Screen lock, orientation (PR-13/15) | H | `PlayerActivity` | 3 |
| Stage A | Subtitle import, selection, timing (SU-01…08) | H | `SubtitleImport`, `SubtitleOffsetRenderer` | 3 |
| Stage A | Audio tracks + language preference (AU-01…03) | H | `TrackOptions` | 3 |
| Stage A | Resume (A-R1/R2) — seen working in the recording (0:04 "Resumed at 6:40") | H + owner recording | `PlaybackMemory` | 3 |
| Stage A | Error cards / media info (PR-19/20) | H | `PlayerSheets` | 3 |
| Stage B | Picture-in-Picture (PR-17) | M | no `supportsPictureInPicture` | 3 |
| Stage B | Background video + MediaSession + system controls (PR-18) | M | reuse `androidx.media` `MediaSessionCompat` (no new dep; OD-3) | 3 |
| Stage B | Speed 0.25–4.0× (PR-10) | P (0.5–2.0×) | `PlayerSheets` | 3 |
| Stage B | Aspect / zoom (PR-14) | M | | 3 |
| Stage B | A-B loop | M | | 3 |
| Stage B | Sidecar subtitle matching (SU-06) | M | SAF tree grant only, no storage permission | 3 |
| Stage B | Subtitle appearance (PR-11 style) | M | `CaptionStyleCompat` presets | 3 |
| Stage B | Decoder diagnostics / SW fallback (PR-20, PF-01) | P (auto fallback **H**; manual switch M) | `ZincPlayers` | 3 |
| Stage B | Software AC-3/DTS | U/A (excluded, OD-2) | | — |
| Cast | Status callbacks, position (CC-01/05) | H | `ChromecastManager` | 4 |
| Cast | Device volume / mute / standby via `Cast.Listener` (CC-02/07) | M | | 4 |
| Cast | No echo, pending-command state (CC-03/04) | P/M | `RemoteSheet` | 4 |
| Cast | Re-attach + `requestStatus` + notification/mini-controller (CC-06, RS-03) | P | | 4 |
| Cast | Changes from TV remote / other senders | P (callbacks exist; never TV-tested) | | 4 (TV: A) |
| Cast | Audio-track switching on Default Media Receiver | U (Custom Web Receiver, OD-1) | | — |
| DLNA | AVTransport, GetVolume/SetVolume (DL-A1/A2) | H | Rust `dlna/` | — |
| DLNA | Get/SetMute (DL-A3), GENA (DL-A4), adaptive polling (DL-A5), capability downgrade (DL-A6) | M/P | Rust + FFI | 5 → regen → 6 |
| DLNA | External subtitles on generic DLNA | U (Samsung `sec:CaptionInfoEx` only after a TV test, OD-5) | | 6 (honest message) |
| Subtitles→TV | WebVTT conversion, multi-resource share, CORS, Cast `MediaTrack` (SC-01…05) | M | Rust `serve.rs` single share | 5 → 6 |
| Capability | Every remote control gated by a receiver capability (RS-01/02) | P | | 4, 6 |
| Photos | Remove Phone slideshow; compact `+`; Cast primary; options sheet | M | `PhotosScreen.kt:156-170` | 2 |
| Photos | Interval / repeat (app-side) | H | `PhotoSlideshow` | 2 (move into sheet) |
| Photos | Shuffle | M | app-side order | 2 |
| Photos | Transition, fit/fill on the TV | U (Default Media Receiver and DLNA render images themselves) | hidden, one-line note | 2 |
| UX | Floating-control overlap (9.4) | P (insets clear list ends; mid-list overlap) | §3 R-02 | 2 |
| UX | Remove top-left logo (9.9) | M | `HomeScreen.kt:65-71` (only screen with it) | 2 |
| UX | Home / Music / Videos / Live / Settings concision (9.3–9.8) | P | §3 | 2 |
| Security | No broad storage, tokens, LAN-only, no raw paths | H (SE-01…04) | keep | all |

## 3. UX defect register (recording + source investigation)
Severity: S1 data loss/crash · S2 broken function or content hidden · S3 usability · S4 polish.

| ID | Time | Screen | Observed | Expected | Root cause (source) | Sev | Correction | Verification |
|---|---|---|---|---|---|---|---|---|
| R-01 | 0:12–0:14, 1:07–1:09, 1:27–1:29 | Browser + nav ring | Opening the ring blanks the web page (black in dark, grey in light; at 1:08 a stale low-res ghost of the ring) | Page stays visible under the scrim | Ring's live blur records `content` (which holds the WebView) into its own RenderNode (`QuarterDonutNavView.kt:602-615`; `nav.backdrop = content`, `MainActivity.kt:664`), breaking the `Glass.kt:129` rule "never use a WebView page as the backdrop". A WebView's draw functor cannot be drawn into a second node. **Likely root cause of F-10 / DL-01.** | S2 | No live blur while Browser is the current screen (solid wedges); JVM-testable selection rule | LDPlayer: open ring on a page, screenshots dark/light |
| R-02 | 0:00, 0:28–0:30, 0:39, 1:41–1:45, 2:29 | All destinations with the stack | Three floating layers (trigger, mini player, "Choose a TV" pill) take ≈ 25 % of the height; while scrolling, the trigger sits over each row's trailing ⋯ (Music) and over card thumbnails (Videos); the pill sits over row titles | One compact bottom band; trailing actions never under a control at rest | Separate overlays: trigger floats 12 dp above the stack at the content's trailing edge (`updateScreenInsets`, `MainActivity.kt:786-807`: 80 dp trigger zone + stack). List ends are padded (0:29 shows clearance) | S2 | Single bottom band: when the mini player is shown, the cast chip becomes a TV icon inside it (Dock shown alone otherwise); trigger aligned beside the band, not above; insets recomputed; landscape/short-screen rules (also closes DL-37) | LDPlayer portrait, landscape, short portrait; last-row reachability |
| R-03 | 0:00, 0:42 | Home hero | Filename title in TITLE_L over 2 lines breaks mid-word ("…KO / REAN…"); empty gradient art band | Readable name, ellipsis, compact card | `FeaturedCardView.kt:55` TITLE_L, 2 lines; dotted file names have no break points | S3 | Display-name cleanup (separators → spaces, no extension), TITLE_M, 2 lines + end ellipsis; shorter art band when no artwork | JVM test of the name cleanup; LDPlayer |
| R-04 | all Home frames | Home header | Top-left Zinc mark (directive 9.9) | No in-app logo | `HomeScreen.kt:65-71` (other screens use text titles) | S4 | Remove; header row = search field + Settings gear | LDPlayer |
| R-05 | 0:18–0:24 | Photos | Big "Add photos" CTA + explanation; Cast slideshow, Add photos and Phone slideshow buttons | `+` icon, Cast primary, no phone slideshow | `PhotosScreen.kt:156-170` | S3 | Directive 9.1/9.2: compact `+` in the header, Cast primary, options sheet (interval, repeat, shuffle; transition/fit hidden with "Your TV decides transitions and fit") ; Phone slideshow UI removed (the full-screen viewer for a tapped photo stays) | JVM test of options persistence; LDPlayer flow select → Cast → sheet |
| R-06 | 2:06, 2:24, 2:39 | Videos / Music queue (empty) | Disabled "Play on this phone", Repeat, Clear queue shown under the empty state | Empty state only | `QueueSheet.kt` footer always shown | S3 | Hide footer when empty | LDPlayer |
| R-07 | 2:17–2:38 | Music queue | ▲ ▼ 🗑 on each of 94 rows | Lighter rows, same function | `QueueSheet.kt` row layout | S3 | Drag handle + one ⋯ (Move up/down, Remove) with accessibility actions | JVM (reorder ops exist); LDPlayer |
| R-08 | 1:42, 2:27 | Song action sheet | Two explanatory lines ("No TV chosen yet…", "Casting streams the song…") | Title, actions | `ActionSheets.kt` (`MusicTrackSheet`) | S4 | Drop the footer; one short TV line only when a TV is chosen | LDPlayer |
| R-09 | 0:34 | Live TV | Subtitle under the title; each row shows host + "Updated" time; disclaimer footer | Name + channel count; details in the playlist page | `LiveScreen.kt` | S4 | Concise rows; disclaimer moves to the Add page | LDPlayer |
| R-10 | 0:45, 0:54 | Settings | Long descriptions on every row; About paragraph | Short labels, details on demand | `SettingsScreen.kt` | S4 | One-line subtitles; About details in a secondary sheet | LDPlayer |
| R-11 | 1:27 / 0:11 | Browser | The trigger covers the page's own bottom navigation (site "Home" tab, left-handed) | Page controls reachable | Trigger floats over the WebView; WebView bottom margin = system bar only (`BrowserScreen.kt:1221`) | S3 | Reserve a trigger band below the WebView while the bar is shown (existing tuck when the bar hides stays) | LDPlayer |
| R-12 | 0:04 | Player (opening) | "06:40 · 00:00" while the item prepares | Duration hidden until known | Media3 duration view shows 0 before prepare | S4 | Hide duration text until `duration > 0` | LDPlayer |
| N-1 | 1:51, 2:31 | Music | *Add to queue* on an artist already queued silently doubles the queue (47 → 94) | Not a defect (user action); clarity | — | S4 | Snackbar states the count ("Added 47 songs") | JVM |
| N-2 | 0:41, 1:17 | Destination change | One frame shows both screens superimposed | — | Crossfade by design | — | none | — |
| N-3 | 2:13–2:14 | Now playing | Sheet shows Play | Consistent: playback was paused at 2:13 | — | — | none | — |

The navigation/interaction audit beyond the recording (landscape, short screens, sheets over the stack, back
behaviour, error/empty states) runs on LDPlayer in Batch 2 and Batch 7; new findings are added here.

## 4. Constraints carried into every batch
Kotlin + Views, coroutines/Flow, Media3 **1.9.4**, Cast SDK 22.3.1, `androidx.media` 1.7.0, Rust/Tokio + UniFFI 0.32.2.
No new dependency, permission, toolchain or signing change. No `build.sh`, no binding regeneration, no jniLibs writes
(hard rules 3, 7). LAN-only token shares, peer allowlist, no raw paths, Photo Picker only (D-12). Polling only while
the Remote/Dock is visible; no new always-on service. Debug identity only on LDPlayer (`192.168.1.34`, check `adb devices`).

## 5. Batches, scope and acceptance criteria
Each batch: brief → snapshot → lock → Antigravity runs (≤ 3 large files, `--timeout 1500`) → scope check → Claude
review → one correction batch → android/security review where relevant → guarded `testDebugUnitTest` + `lintDebug`
(+ `cargo test` for Rust) → LDPlayer where applicable → records → lock release. Usage figure checked before each run.

**Batch 2 — UX corrections (Kotlin/UI only).** Files: `MainActivity.kt`, `QuarterDonutNavView.kt`,
`MiniPlayerView.kt`, `CastDockView.kt`, `HomeScreen.kt`, `FeaturedCardView.kt`, `PhotosScreen.kt`, `PhotoSlideshow.kt`,
`ActionSheets.kt`, `QueueSheet.kt`, `LiveScreen.kt`, `SettingsScreen.kt`, `BrowserScreen.kt`, new `PhotoCastOptionsSheet.kt`, tests.
Accept: R-01…R-12 corrected; no Phone slideshow entry point; `+` adds photos; Cast opens the options sheet (defaults:
5 s, repeat off, shuffle off; remembered), nothing casts before *Start*; no logo; at rest no list action or card
under a floating control in portrait, landscape and short portrait; Browser page never blanks; tests + lint pass.
*Status 2026-12-05: implemented, unit-tested (669 pass), lint at baseline, independently reviewed, LDPlayer-verified at
360 dp and 411 dp (both hands); landscape/rail and TalkBack not re-checked on the emulator. Record:
`docs/evidence/2026-12-05-batch2/RECORD.md`. Deviation: R-07 uses a ⋯ menu with accessibility actions, no drag handle.*

**Batch 3 — Stage A verification + Stage B player.** Files: `player/*`, manifest (`supportsPictureInPicture`,
existing `mediaPlayback` service type), new `media/VideoSessionService.kt` (MediaSessionCompat). Accept: roadmap §8
Stage A on LDPlayer (A-G1…A-E1 where the emulator allows) and Stage B (PiP with Play/Pause/+10 s, background audio
with notification + lock-screen controls, stops on noisy/focus loss; speed 0.25–4.0×; aspect Fit/Fill/Stretch/16:9/4:3
+ pinch 100–200 %; A-B loop; sidecar match inside a user-granted tree; subtitle size/colour/background presets; manual
decoder list = installed decoders only).

**Batch 4 — Chromecast remote (Kotlin).** Files: `cast/ChromecastManager.kt`, new `cast/RemoteSessionState.kt`,
`ui/sheets/RemoteSheet.kt`, `CastDockView.kt`, `MediaNotificationManager.kt`. Accept: one immutable state with
capability flags; volume/mute from `Cast.Listener` only (labelled "Cast volume"); incoming updates never send commands;
one command in flight per control with a pending indicator, reconciled by receiver status; `requestStatus()` on
re-attach after recreation; notification + Dock follow receiver state; host tests with fakes. **TV behaviour = A.**

**Batch 5 — Rust core: DLNA eventing + subtitle delivery (one FFI change).** Files: `rust/crates/zinc-core/src/dlna/*`,
`engine/session.rs`, `serve.rs`, new `subtitle.rs`, `zinc-ffi/src/lib.rs`, Rust tests. Accept: GENA SUBSCRIBE/renew/
UNSUBSCRIBE + NOTIFY listener (renderer IP only, SID match, ≤ 64 KiB body, LastChange parsed: state, volume, mute);
polling 2 s playing / 5 s paused, volume polled only without GENA, suspended when not observed; Get/SetMute;
RenderingControl hidden after repeated faults; SRT/ASS/VTT → sanitised WebVTT with baked offset (size/cue caps);
share bundle (one token, video + subtitle, no listing, no paths) with CORS only on the subtitle resource and OPTIONS
preflight; 404 without token; `cargo test` green. **Then owner checkpoint: binding regeneration + native build/install.**

**Batch 6 — Kotlin wiring for DLNA remote + subtitle casting.** Files: DLNA session controller, `RemoteSheet.kt`,
`ChromecastMedia.kt`, player subtitle → cast path. Accept: DLNA state from events/polling in the same
`RemoteSessionState`; Cast `MediaTrack` (text/vtt) + reload at position on change; DLNA shows "This TV can't show
subtitle files from Zinc Cast" instead of controls; curl checks of headers (CORS, `text/vtt; charset=utf-8`, 206, 404).

**Batch 7 — Consolidated quality.** Full navigation/interaction audit on LDPlayer (portrait, landscape, short, light/
dark, left-handed, list navigation, TalkBack labels), host suite, perf spot checks (startup, polling counts, memory),
security review of the new listener and share bundle, records. Host, LDPlayer, device and TV evidence kept separate.

## 6. Approval blockers (genuine)
1. **Binding regeneration + native library build/installation** after Batch 5 (hard rule 3; OD-10). Batches 2–5 do not wait for it.
2. **Real-TV testing** (Chromecast and a DLNA TV) for every "TV remote / other sender / GENA on a real TV" criterion (D-11).
   Until then those rows are host-tested with fakes only.
3. Already decided by default, change only on request: no Custom Web Receiver (OD-1), no AC-3/DTS software decoders
   (OD-2), `MediaSessionCompat` instead of `media3-session` (OD-3), no Samsung caption injection (OD-5), Media3 stays 1.9.4 (OD-6).
4. Not needed: no new permission (PiP is a manifest attribute; `FOREGROUND_SERVICE_MEDIA_PLAYBACK` exists), no signing change.
