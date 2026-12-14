# Stage A — Complete local Video Player: implementation report

**Date:** 2026-12-05 · Claude Code (controller/reviewer) + Antigravity (sandboxed implementer)
**Basis:** `docs/ZINC_CAST_PLAYER_REMOTE_ROADMAP.md` §7 (plan) and §8 (acceptance criteria A-G…A-Q).
**Status words:** *implemented* = code present; *host-tested* = JVM unit test passes; *built* = compiles in the
debug build; *device-verified* = seen working on LDPlayer or a phone. **Nothing in Stage A is device-verified yet.**

## 1. Runs and controls
| Run | Scope | Result |
|---|---|---|
| A1 | `player/SubtitleImport.kt`, `PlaybackMemory.kt`, `TrackOptions.kt` | agy SUCCESS, scope PASS |
| A2 | `player/SubtitleOffsetRenderer.kt`, `ZincPlayers.kt`, `PlaybackController.kt` | agy SUCCESS, scope PASS |
| A3 | `player/PlayerGestures.kt`, `PlayerSheets.kt` | agy SUCCESS, scope PASS |
| A4 / A4b | `player/PlayerActivity.kt` (wiring; then gestures, lock, orientation) | agy SUCCESS, scope PASS ×2 |
| A5 | four JVM test files | agy SUCCESS, scope PASS |
| c3 | one Claude correction batch (9 files, below) | scope PASS |

Every run had a snapshot, an exclusive writer lock and a scope check before release (`~/ZincCast-Setup/tasks/stageA-*`).
The writer lock was shared by negotiation with a concurrent performance session (zc-05); no overlapping writes or Gradle runs.
No dependency, permission, manifest, FFI, binding, jniLibs or toolchain change. Media3 stays on **1.9.4**.

## 2. What is implemented
- **Gestures** (`PlayerGestures` pure + `GestureFrame`): vertical brightness/volume (unchanged behaviour); horizontal
  seek drag with `−0:32 · 12:10/45:00` HUD (seekable, non-live only); with controls hidden, double-tap left/right
  third = −/+10 s, stacking within 700 ms, centre double-tap = play/pause, single tap shows controls; system-gesture
  edges, top bar and bottom controls are excluded; TalkBack/explore-by-touch bypasses custom gestures.
- **Screen lock** (Lock in the control strip): controls, panels and gestures off; a tap shows *Unlock* for 2.5 s;
  with TalkBack the Unlock pill stays visible. Back and hardware volume keys still work. Survives rotation.
- **Orientation:** video aspect decides portrait/landscape in fullscreen; *Rotate* pins the other orientation;
  the fullscreen button returns to automatic (clears Rotate).
- **Control strip** above the time bar: CC, Audio (only with ≥ 2 audio tracks), speed pill (hidden on live; live
  always plays at 1×), quick mute (player gain only), Rotate, Lock. Media3's own settings/subtitle buttons hidden.
- **Subtitles:** embedded + imported tracks, Off; import via the system picker (SRT, WebVTT, ASS/SSA, TTML) into
  app-private storage per item (≤ 20 per item); live offset −0.5/−0.1/+0.1/+0.5 s/Reset (±30 s) through a
  `ForwardingRenderer` (no re-prepare); remove imported files. Not offered for live channels without text tracks.
- **Audio tracks:** language, Mono/Stereo/5.1/7.1, codec, and "Not supported on this phone" (disabled, never
  selectable — no AC-3/DTS decoder added). Chosen language becomes the preference for the next items.
- **Resume memory:** per item (key = 32 hex of SHA-256(url); no URL or title stored), saved on pause, every 10 s,
  on stop and on item change, forgotten at the end; "Resumed at m:ss · Start over" chip; audio language, subtitle
  choice and offset restored. Queue mode keeps its own queue positions.
- **Errors/diagnostics:** "Choose the file again" for a missing/revoked phone file; *More* sheet → Media info
  (container, codecs, resolution, HDR, frame rate, bitrates, decoder name + hardware/software on API 29+) and Open
  in another app.

## 3. Consolidated review → corrections (batch c3)
Security review (subtitle import path) and Android review ran on the A1–A5 result; all accepted findings were fixed:
- **High — ReDoS:** sanitiser regexes were quadratic (80 KB took 10–15 s). All patterns bounded, script-block
  removal is a linear scanner, lines > 8 192 chars rejected. Hostile-payload test: 0.43 s for five inputs of up to 0.8 MB.
- **Medium — hostile TTML:** nesting > 32, `smpte:image`/`backgroundImage`, oversized tags rejected before Media3
  parses them (its TTML parser recurses per level and decodes images); XML encoding declaration rewritten to UTF-8.
- **Medium — memory:** import limit lowered 10 MB → **3 MB**; `OutOfMemoryError` → rejection; read/process now run
  outside the library lock; orphaned/temp files swept on import/remove; invisible format chars (bidi overrides)
  stripped from labels; `en.srt` no longer read as English.
- **High — resume corruption:** saves could store the previous item's position under the new item's key during an
  open. All memory/queue/resume saves now require the player to hold the current request's item.
- **High — dead sheets:** open sheets are dismissed when the controller is released (no buttons that do nothing).
- **Medium:** subtitle import/remove no longer restarts at 0:00 or drops the audio/subtitle choice; Rotate lock can be
  cleared; slightly long taps (≤ long-press timeout) count as taps; remove waits for the pending open.
- **Low:** a positive subtitle delay no longer delays the end of playback; parser catches all runtime errors.
- JVM test fixes: Media3 `TrackGroup` with mixed languages logs through `android.util.Log` (stubbed on the JVM), so
  tests use one format per group; subtitle labels may contain ':'.

## 4. Evidence (host, 2026-12-05)
- `:app:testDebugUnitTest` exit 0 — **654 tests, 0 failures, 2 skipped** (31 new Stage A tests; all pre-existing pass).
- `:app:lintDebug` exit 0 — **0 errors**, 160 warnings + 1 hint (style; Stage A adds SetTextI18n/UseKtx-type warnings
  consistent with the codebase). `:app:compileDebugAndroidTestKotlin` exit 0 (`PlayerUiTest` still compiles).
- Guarded Gradle (`guarded-gradle.sh`, JDK 21). Logs: `~/ZincCast-Setup/tasks/stageA-c3/{test-1,test-2,verify-1}.log`.
- Protected paths untouched by Stage A (generated bindings last modified 2026-12-01, before this work).

## 5. Acceptance status (roadmap §8)
| ID | Status |
|---|---|
| A-G1…A-G6, A-S3, A-R2, A-E1 | implemented, built; classification logic host-tested; **device check pending** |
| A-S1 | implemented, host-tested — **limit changed to 3 MB** (security finding); malformed/deep/image TTML also rejected |
| A-S2, A-T1 | implemented, host-tested (charset detection; track labels/support flags) |
| A-S4, A-T2, A-R1 | implemented; persistence and policy host-tested; activity wiring needs a device check |
| A-Q1 | met (above) |

## 6. Residual risks / not done
- **No LDPlayer/device verification** of any Stage A UI (needs OD-7 approval and an LDPlayer window shared with zc-05).
- Imported labels keep the provider's file name (often the title) in app-private, backup-excluded storage; keys are an
  unsalted hash (a guessed URL can be confirmed on a compromised device). Accepted for Stage A; per-install HMAC key
  is a Stage B candidate.
- No global byte cap across items (≤ 20 × 3 MB per item). Stage B: global cap + LRU sweep.
- Offset renderer: a large *later* shift can miss cues already discarded by Media3's text renderer (roadmap §3, C-1).
- `PlayerUiTest.fullscreenToggle` assumes a landscape `test2.mkv`; GestureFrame touch handling has no automated test.
- "Choose the file again" opens the new file under a new key (old resume position not carried over).

## 7. Next
1. Owner: approve an LDPlayer round for Stage A (OD-7) — gestures, lock, orientation, sheets, import, resume.
2. Stage B per roadmap §7 (PiP, background audio/MediaSession decision OD-3, aspect/zoom, A-B loop, sidecar matching).
3. Stage C needs OD-10 (binding regeneration) and stays TV-gated (D-11).
