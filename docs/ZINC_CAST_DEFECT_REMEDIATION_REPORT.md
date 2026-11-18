# Zinc Cast — Defect remediation report

Date: 2026-11-18 · Base: `a8664c0` · Work: `08b2a93` (audit) → `a8cb474` → `af708f9` → `9605367` (+ docs)
Defect IDs refer to `ZINC_CAST_COMPLETE_PRODUCT_AUDIT.md`.

## 1. Final verdict

**ACCEPTED WITH DOCUMENTED LIMITATIONS.**

All five user-reported issues are fixed, and the fixes were verified in the running app on LDPlayer
(Android 14). The core casting journey was verified against a real LG webOS TV. Every S1 defect is
resolved.

The limitations are listed in §5. They are features with no data source or backend yet (downloads, XMLTV guide, browser tabs, in-app phone player), plus checks that need hardware
or services the emulator lacks (TalkBack speech, Switch Access, physical keyboard, haptics,
physical-device performance). None of them shows fabricated content or a dead control.

## 2. Acceptance criteria

| # | Criterion | Result | Evidence |
|---|---|---|---|
| 1 | Duplicate startup screens eliminated | Pass | `evidence/…/before/startup-sequence.png` vs `after/startup-sequence.png` |
| 2 | One cohesive branded startup | Pass (incl. reduced motion, warm start, failure, broken asset) | `ZINC_CAST_STARTUP_AND_LOADING_FINAL_SPEC.md` |
| 3 | Original logo visible in-app | Pass (30 dp header mark, from the owner's master) | `after/final_home.png` |
| 4 | Original identity in the launcher | Pass (adaptive + round + monochrome; seen in the LDPlayer launcher) | `after/launcher-icon.png` |
| 5 | Quarter-Donut is the default navigation | Pass | `after/home2.png`, `ring_open.png` |
| 6 | Gesture Scrubbing works | Pass on emulator with real `MotionEvent`s; 8 geometry unit tests | `scrub_library.png`, `scrub_browser.png` |
| 7 | Redundant navigation removed | Pass (tab bar and toggle deleted; the rail is only the landscape/tablet form) | `ZINC_CAST_NAVIGATION_FINAL_SPEC.md` |
| 8 | Unnecessary settings removed | Pass (6 → 5 rows; 4 dead or fake rows removed or made real) | `ZINC_CAST_SETTINGS_SIMPLIFICATION.md` |
| 9 | Accessibility and privacy options kept | Pass (left-handed, list navigation, reduce motion, clear browsing data) | `after/s1_settings.png` |
| 10 | App matches the approved designs | Pass for the approved frames (H1/H2/H4/H5, N1–N3, K1–K6) and the V3 navigation frames; proposed frames are implemented where data exists | `ZINC_CAST_VISUAL_ACCEPTANCE_REPORT.md` |
| 11 | Every implemented screen is functional | Pass (no toast-only or fake controls remain) | §3 |
| 12 | Real state drives loading and connection feedback | Pass | §3, startup spec §3 |
| 13 | Critical defects resolved | Pass (all S1) | §3 |
| 14 | Architecture and security preserved | Pass (Rust core and UniFFI unchanged apart from one timeout; cleartext stays blocked; backup off) | §4 |
| 15 | Tests and emulator validation executed | Pass (33 JVM tests, 67 Rust tests, clippy clean, on-device pass) | §4 |
| 16 | Hardware-dependent work documented | Yes | §5 |

## 3. Defect status

### Startup and lifecycle
| ID | Status | Fix |
|---|---|---|
| 001 | Fixed | System splash is background-only (`values-v31/themes.xml`); the Lottie is the only loader |
| 002 | Fixed | `ZincApplication.boot()` runs native init and engine construction off the main thread; the loader waits on it |
| 003 | Fixed | Engine failure shows "Zinc Cast couldn't start…" with Try again |
| 004 | Fixed | 3× loop exit |
| 005 | Fixed | 220 ms opacity-only fade; in-app Reduce motion honoured app-wide |
| 006 | Fixed | Warm start skips the loader (verified: font-scale recreation) |
| 007 | Fixed | Lottie failure listener → Home; the boot error stays visible (review #13) |
| 008 | Fixed | Re-render on every STARTED; derived state, not one-off events |

### Branding
| ID | Status | Fix |
|---|---|---|
| 010, 011 | Fixed | Adaptive, round and monochrome icons from the 2000 px master |
| 012 | Fixed | Slogan and eyebrow removed; approved welcome copy only |
| 013 | Fixed | 1.5 MB of unused brand files removed from the APK; sources kept in `branding/` |

### Navigation
| ID | Status | Fix |
|---|---|---|
| 020–031 | Fixed | See the navigation spec. Left-handed order corrected; rail added for landscape and tablet |

### Screens
| ID | Status | Fix |
|---|---|---|
| 040–046 | Fixed | Home is built from real state, with shortcuts, cast history, H6 lost state and no chips |
| 050–052 | Fixed | MediaStore Library, permission flow with a settings fallback, honest item sheet |
| 055–057 | Fixed | Real https M3U import (8 MB cap), groups, favourites, search, failure states |
| 060–068 | Fixed | New Tab, 2-row bottom, in-field cast button, JSON-safe sniffing, request interception (no stream segments), page menu, WebView lifecycle, honest http state |
| 070–072 | Fixed | Dock states from the engine (no fake progress or names); hidden on Browser and Settings |
| 075–078 | Fixed | Remote shows real values only; volume read from the TV and set once per gesture; phone fallback really plays; seek only when the duration is known |
| 080–082 | Fixed | No fake READY badge; per-row connecting and failure states; D5 checks; D6 Wi-Fi state; add by address |
| 085 | Fixed | "Play on this phone" opens the user's player (ACTION_VIEW) |
| 086 | Fixed | Plain-language errors (`ErrorText`), including UPnP 716; no raw codes or internal IDs |
| 087 | Fixed | One stall UI |

### Design system
| ID | Status |
|---|---|
| 090–094 | Fixed. The `Zui` kit applies the token type, spacing, radius, surfaces, pressed and focus states |

### Platform and security
| ID | Status |
|---|---|
| 100 | Fixed: POST_NOTIFICATIONS is requested at the first cast (verified) |
| 101 | Fixed: `allowBackup=false` |
| 102 | Fixed: edge-to-edge with inset handling (status, navigation, IME, cut-out) |
| 103 | Fixed: clears history, cookies, storage, cache and form data |
| 104 | Fixed: autoplay needs a user gesture; deprecated setting removed |
| 105 | Fixed |

### Tests
| ID | Status |
|---|---|
| 110–112 | Fixed. Tautological tests replaced with tests of production code: geometry, back policy, input, redaction, M3U, domain rules, UPnP error text, segments, initials |

### Found during validation (not in the original audit)
| Defect | Fix |
|---|---|
| Engine: the 7 s SOAP deadline failed real `SetAVTransportURI` calls on the LG | 20 s deadline for SetAVTransportURI only (Rust, tested) |
| Snackbar text was invisible | Themed text and action styles |
| "Stop casting" crashed (shadowed `Dialog.onStop`) | Callback renamed |
| Nav trigger drew off-screen; ring line alpha was wrong; trigger icon dimmed | Explicit measure; token-scaled alpha; separate drawables |
| Playlist import crashed (listener ran on an IO thread) | Store listeners always run on the main thread |
| Float precision at exact sector edges | Snap tolerance of 1e-6 |
| Landscape rail overlapped content | Rail offset applied in the insets pass |
| Error pages recorded as visits | Skipped |

### Independent review (separate read-only agent): 13 findings, all fixed in `9605367`
1. "Lost" state was cleared by the same event that reports it.
2. Activity and WebView leaked through the Stores listener.
3. A stale pending cast fired later.
4. Live input was wiped by unrelated writes.
5. The native library loaded on the main thread from Settings.
6. HLS segments inflated the video count.
7. Reconnect after RendererLost.
8. Dock Cancel didn't really cancel.
9. A silent resume-seek failure.
10. The Remote dropped the sheet's dismiss bookkeeping.
11. New tab left the old page in history.
12. A tap during the 120 ms confirmation dropped the navigation.
13. Boot error was invisible after a broken-asset skip.

Fixes 1 and 13 were re-verified on the device: H6 "Connection lost" now appears (`after/h6_connection_lost.png`).

## 4. Verification performed

- **Rust:** `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test` — 67 pass. 16 KB ELF
  alignment verified on the 64-bit ABIs. `cargo audit` and `cargo deny` were not re-run (they need
  network database updates); dependencies did not change.
- **Android:** `assembleDebug` and `testDebugUnitTest` — 33 pass, including the 6 real
  engine-bridge tests against the host library.
- **Emulator (LDPlayer, Android 14):** cold-start frame capture, every screen, ring, input gate,
  Back, scrubbing, left-handed, large text, landscape rail, reduced motion, warm start, Library
  with real MediaStore files, Live with a real public M3U, Browser on https, the http refusal,
  page menu, launcher icon. No Zinc Cast crash or ANR in logcat for the final build.
- **Real TV (LG webOS NANO79TND):**
  - Discovery, connect, cast (HTTP from a LAN server), Playing state, live position, the remote's
    real volume read, Stop + Undo, and the plain-language UPnP 716 error for links the TV can't
    open.
  - Later in the session the TV stopped answering SSDP and returned empty SOAP bodies (standby).
    In that state, "Add a TV by address" connected, and the Lost state rendered correctly.
    A second full playback could not be repeated in that TV state.

Not done: network-loss behaviour on the device. Turning off the emulator's Wi-Fi also cuts the adb
link, so the Wi-Fi-off banner is verified only by code path.

## 5. Remaining work and limitations (honest list)

| Area | Limitation |
|---|---|
| Local media | **Implemented in `cabae55`** (see §6). Remaining: seeking is served from the TV's buffer for small files (a post-seek range request was not observed with the 5.7 MB test file); a ≥ 60 s file and long-session behaviour (P0-13 re-run items) are still untested; only one file can be shared at a time; photos and audio-only files are not listed in Library. |
| Browser | http pages are refused by the existing network security config. Whether a browser should allow cleartext with a "Not secure" indicator is an **open product/security decision** for an ADR. Tabs (B6), private tab (N10), scroll-collapse strip (B2), DRM notice (B8), Find in page, and the N5 link-check HEAD request are not implemented. Search uses DuckDuckGo (no search-engine setting). |
| Library | Downloads (L4/L5) and Playlists (L6) are not implemented, so they are not shown. |
| Live | No XMLTV guide (no programme names are shown). http playlists are refused (https only). The playlist is not auto-refreshed. |
| Casting | The engine does not persist the chosen TV across process restarts. The P7–P9 in-app phone player is not built (external player used). In-app loaders lack K7's 300 ms show-delay rule. |
| Accessibility | TalkBack speech, Switch Access scanning, external keyboard, predictive Back animation and haptic feel were not verified (emulator). The V3 usability study (5 per variant) has not been run. |
| Platform | Android 15 edge-to-edge is handled in code but was not run on an API 35 device. Not tested on small (360 × 640 is the emulator size) versus large physical phones, or on tablets. |
| Brand | The brief cites a 1250 px PNG. Only a 1024 px PNG exists, so the SVG's 2000 px embedded master was used. |

## 6. Addendum — local media casting (`cabae55`)

Videos stored on the phone can now be cast. The engine serves them to the TV from a small HTTP
range server in `zinc-core` (`serve.rs`), as the architecture review assigned (Tokio runtime, Wi-Fi
address only). Android supplies the MediaStore file descriptor and keeps serving alive with a
`mediaPlayback` foreground service.

| Requirement | How it is met |
|---|---|
| P0-13: HEAD must succeed; Content-Length/Type, Accept-Ranges, 206 Content-Range | Implemented. The TV probed with `HEAD 200` and streamed with `GET 206` (device log) |
| P0-13 §7 / P0-24: no hard-coded tokens; bounded lifetime; revocation | 128-bit CSPRNG token per file; revoked on Stop, a new share, shutdown, 60 s after playback ends, and at most 12 h |
| Blueprint §3: bind to Wi-Fi only | The listener binds to the local address that routes to the TV (`192.168.1.38`), never `0.0.0.0` |
| Only the TV may fetch | Peer-IP allowlist. Requests from another LAN host (this Kali machine) all got 404, including path traversal and POST |
| Survive screen-off / background | Foreground service (type `mediaPlayback`) plus a Wi-Fi lock; one shared notification |
| No new dependencies | Hand-written strict HTTP/1.1 subset; `ring` was already in the lock file |

Verification:
- 8 new Rust tests (75 total), clippy clean.
- On LDPlayer → LG webOS:
  - Library → Cast to TV → playing, with "/ On <TV>" in Library and "From this phone" in the Remote.
  - Stop revoked the share and closed the server; Undo re-shared on a fresh port and token.
  - Idle shutdown happened after the grace period.
- Evidence: `evidence/2026-11-18/after/l7_item.png`, `l1_local_casting.png`, `p1_remote_local.png`.
