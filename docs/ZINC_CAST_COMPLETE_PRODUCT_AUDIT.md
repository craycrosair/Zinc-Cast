# Zinc Cast — Complete Product Audit (forensic, pre-remediation)

Date: 2026-11-18 · Audited revision: `a8664c0` (HEAD, clean tree) · Auditor: Claude (Opus 5.5) in Claude Code

## 1. Method

- Read every Kotlin source file (25 files, 6.6 k lines), every layout/resource file, the manifest,
  Gradle config, the UniFFI surface (`rust/crates/zinc-ffi/src/lib.rs`) and the four JVM test files.
- Ran the Rust suite (`cargo test --workspace`: 66/66 pass) and the Android JVM suite.
- Installed build already on LDPlayer (`192.168.1.38:5555`, Android 14 / API 34, 720 × 1280 @ 320 dpi,
  model G82U8) was exercised with adb: cold start captured as 15 sequential frames, each screen
  screenshotted, the UI tree dumped with `uiautomator`.
- Rendered the reference frames (H, N, B, L, V, P, D, S, K, Q, V3) headlessly from the reference bundle
  and compared them with the running app.
- Verified the brand assets byte-for-byte (see §4).

Severity: **S1** blocks a core journey or misrepresents the product · **S2** major UX/functional defect ·
**S3** minor/polish. Frequency: **A** every session · **B** common · **C** edge case.

## 2. Confirmed user-reported issues — root causes

| # | Report | Root cause (evidence) |
|---|---|---|
| U1 | Two loading screens at startup | Android 12+ always shows a system splash. The theme has no `windowSplashScreen*` items, so the system draws the launcher icon — and the adaptive-icon foreground is a placeholder **white 46 × 46 square** (`res/drawable/ic_launcher_foreground.xml`, path `M31,31h46v46h-46z`). Frames 1–7 of the capture show a white square on ink for ≈ 1.2 s; frames 8–14 then show the Lottie boot loader. The approved design (K1, `boot-loader.md` "Native splash hand-off") requires a **background-only** native splash so the logo is drawn once. |
| U2 | Logo missing / incorrectly integrated | Launcher + adaptive icon use the white-square placeholder (U1). `ic_launcher_round` is not referenced (manifest points `roundIcon` at `ic_launcher`). The 1.2 MB SVG is shipped inside the APK (`assets/brand/zinc-cast-icon.svg`) but never used; `zinc_cast_master_1024.png` (318 KB) is shipped but never used. Header uses a 256 px derivative at 40 dp (spec: 30 dp). |
| U3 | Quarter-Donut not default | `activity_main.xml` sets `quarter_donut_nav` `visibility="gone"`; only a Settings switch enables it; the tab bar remains primary. |
| U4 | Redundant settings | See §3.7 and `ZINC_CAST_SETTINGS_SIMPLIFICATION.md`: 6 rows, 4 of them dead or fake. |
| U5 | App does not resemble references | See §3.4 (Home/Browser/Library/Live/sheets deviate structurally, not just cosmetically). |
| U6 | Previous reports overclaim | `ZINC_CAST_PHASE2_VERIFICATION_REPORT.md` marks screens verified while they render fabricated data (Library, Live, Home continue-watching) and a non-functional Settings screen; the boot double-splash and the white launcher icon are not mentioned. |

## 3. Defect inventory

### 3.1 Startup and lifecycle

| ID | Sev/Freq | Defect | Evidence |
|---|---|---|---|
| ZC-D-001 | S1/A | Duplicate startup: system splash (white square) then Lottie loader | U1 |
| ZC-D-002 | S2/A | Boot "gate" is fake: the engine is built synchronously on the **main thread** in `ZincApplication.onCreate` (native lib load + Tokio runtime), before any UI; `executeBootSequence` then calls two in-memory getters and declares success. The loader reflects nothing. | `ZincApplication.kt:33-34`, `MainActivity.kt:175-186` |
| ZC-D-003 | S2/C | A failure in `ZincEngine()` crashes the process (no boot-failure UI is reachable for the real failure) | same |
| ZC-D-004 | S3/B | Loop exit "speed-up" is a no-op: `speed = 2f` is set and immediately reset to 1 in `playOutro()`; spec is 3× | `BootLoaderView.kt:149-161` |
| ZC-D-005 | S3/C | Reduced-motion fade is 280 ms with scale; spec 220 ms opacity only. In-app reduced-motion setting is ignored everywhere (only system scale is read) | `BootLoaderView.kt`, `SettingsScreen.kt:104` |
| ZC-D-006 | S3/B | Warm start / activity recreation (font scale, density change) replays the full loader | `MainActivity.onCreate` |
| ZC-D-007 | S3/C | Broken/missing Lottie asset has no fallback (user could be trapped) | no `setFailureListener` |
| ZC-D-008 | S2/B | Events are only collected while STARTED, but nothing re-syncs dock/home state on return to foreground | `MainActivity.observeEvents` |

### 3.2 Branding

| ID | Sev/Freq | Defect |
|---|---|---|
| ZC-D-010 | S1/A | Launcher/adaptive icon foreground is a white square placeholder |
| ZC-D-011 | S2/A | Legacy mipmaps exist but `roundIcon` points to the square icon; no monochrome layer for themed icons |
| ZC-D-012 | S2/A | Welcome card shows the eyebrow "ZINC CAST" + slogan "Your Media, Cast Anywhere" — violates "no slogan or tagline anywhere" and duplicates the header identity |
| ZC-D-013 | S3/A | ~1.5 MB of unused brand files shipped in the APK |

### 3.3 Navigation

| ID | Sev/Freq | Defect | Evidence |
|---|---|---|---|
| ZC-D-020 | S1/A | Quarter-Donut hidden behind an experimental toggle; tab bar is primary | U3 |
| ZC-D-021 | S2/B | Trigger draws an **X** when open and a chevron when closed; spec: current destination icon + 4-segment rim, never an X | `QuarterDonutNavView.kt:315-323` |
| ZC-D-022 | S2/A | Trigger position hard-coded (`height − 46dp`, `width − 36dp`): ignores the bottom stack, overlaps the Dock/tab bar region; no reposition rule | `:116-120` |
| ZC-D-023 | S2/B | No input gate: when open, taps outside the ring but inside r1..r2 of other angles fall through to content; a Dock tap acts while the ring is open | `onTouchEvent` returns false |
| ZC-D-024 | S2/B | Multi-touch not handled: a second finger re-anchors the gesture; no pointer id tracking | `:158-231` |
| ZC-D-025 | S2/C | Left-handed sector order wrong: Live sits nearest the horizontal arm (spec: mirror x, Home nearest the arm) | `:249-254` |
| ZC-D-026 | S2/B | No scrim, no labels' icons, no 120 ms press confirmation, no open motion (scale/unwind/stagger), no reposition animation | `onDraw` |
| ZC-D-027 | S1/B | Not accessible: a single View with a generic description; no virtual nodes for destinations, no selected state, no "n of 4", no keyboard/D-pad, no large-text sheet, no TalkBack scrub suppression | whole file |
| ZC-D-028 | S2/C | Not cancelled on backgrounding, sheet opening, keyboard or anchor movement | — |
| ZC-D-029 | S3/A | `Paint` allocated on every `onDraw` | `:309` |
| ZC-D-030 | S2/B | Tab bar label "Home" clipped at the left edge; tab bar not inset-aware | screenshot `before/01_home.png` |
| ZC-D-031 | S2/C | No landscape/tablet rail; ring would cover content in landscape | — |

### 3.4 Screens (fabricated content, dead controls, layout)

| ID | Sev/Freq | Screen | Defect |
|---|---|---|---|
| ZC-D-040 | S1/A | Home | "Continue watching" shows three hard-coded Google sample films with invented progress ("8 min left") |
| ZC-D-041 | S1/A | Home | Featured RESUME state always titled "Big Buck Bunny" and casts a hard-coded URL once a TV is selected |
| ZC-D-042 | S1/B | Home | Featured ACTIVE_CASTING secondary "Stop" calls `onSecondaryClicked` → "Playing Big Buck Bunny on phone" toast. Stop does not stop |
| ZC-D-043 | S2/A | Home | Welcome has a CTA button (spec H5: one message, no buttons) |
| ZC-D-044 | S2/A | Home | "Explore sources" chips duplicate navigation destinations (dedupe rule; ZC-UX-028) |
| ZC-D-045 | S2/A | Home | Dock chip overlaps the Continue-watching cards (scroll padding ignores the measured stack) |
| ZC-D-046 | S2/A | Home | No Shortcuts (Speed Dial) row although it is part of approved H1/H5 |
| ZC-D-050 | S1/A | Library | All "local media" are remote Google URLs with invented sizes; Downloads and Playlists tabs list invented items (`example.com`) |
| ZC-D-051 | S2/A | Library | Row tap and "⋯" both cast immediately (menu is a duplicate cast button) |
| ZC-D-052 | S2/B | Library | No storage permission flow; never reads MediaStore |
| ZC-D-055 | S1/A | Live | Three invented channels ("Bloomberg", "NASA", "France 24") whose stream URL is a **rain-sound OGG** |
| ZC-D-056 | S1/B | Live | "Add playlist" never downloads or parses the M3U; it inserts one fake "Custom IPTV Stream" row; nothing persists |
| ZC-D-057 | S2/A | Live | "Guide" tab re-renders the same list; "Playlists" tab is the add form; guide URL is collected and discarded |
| ZC-D-060 | S2/A | Browser | Three stacked bottom rows (address bar + Dock + tab bar) — design limit is two |
| ZC-D-061 | S2/A | Browser | Address field truncated to "Search or typ" by five 48 dp icons in one row |
| ZC-D-062 | S2/A | Browser | Empty Browser is a blank WebView: no New Tab (Speed Dial, Recently visited) |
| ZC-D-063 | S2/B | Browser | WebView `bottomMargin` hard-coded 176 dp; content hidden or gapped depending on state |
| ZC-D-064 | S2/B | Browser | Video sniffer JSON result parsed by stripping quotes; escaped URLs (`&`, `\/`) break. Sub-resource media requests are never seen (only `shouldOverrideUrlLoading`) |
| ZC-D-065 | S2/A | Browser | Every sniffed video is labelled "1080p Full HD" |
| ZC-D-066 | S2/B | Browser | Cast button with no detected video casts the **page URL** (HTML) to the TV |
| ZC-D-067 | S2/B | Browser | Page menu: "Add bookmark" only shows a toast (no store); desktop-site state resets every time the sheet opens; no back/forward/history |
| ZC-D-068 | S3/B | Browser | WebView never paused when hidden/backgrounded (audio/JS keep running) |
| ZC-D-070 | S2/A | Dock | Mini-player progress initialised to a fake 35 %, title "Big Buck Bunny", TV "Living Room TV" defaults |
| ZC-D-071 | S2/B | Dock | No LOADING/buffering or connection-lost state; "1 TV found" chip implies nothing is selected even when a TV is selected |
| ZC-D-072 | S2/A | Dock | Dock shown on Settings and over content without inset-aware padding |
| ZC-D-075 | S2/B | Remote | Header defaults to "Living Room TV", title "Tears of Steel", meta "1080p Full HD • DLNA AVTransport", volume 50 % — all invented |
| ZC-D-076 | S2/B | Remote | Volume sends a SOAP `SetVolume` on **every** slider tick (request flood); initial volume never read from the TV |
| ZC-D-077 | S2/B | Remote | "Play on phone instead" fallback only shows a toast |
| ZC-D-078 | S3/B | Remote | Seek/±10 s shown even when the renderer reports no duration (P5) |
| ZC-D-080 | S2/A | Devices | Every device row shows a green "READY" badge (no such verification exists) |
| ZC-D-081 | S2/B | Devices | No per-row connecting/failed state (D2/D3); sheet dismisses before the selection result |
| ZC-D-082 | S2/B | Devices | "No TVs found" lacks the five checks and the DLNA-only note (D5) |
| ZC-D-085 | S2/B | Global | "Play on phone" everywhere is a toast; nothing plays |
| ZC-D-086 | S2/B | Global | Error banner uses non-token red `#D32F2F`, never auto-clears, shows raw engine codes (`renderer_unavailable: …`) and internal ids (`RendererConflict`) |
| ZC-D-087 | S2/B | Global | Stall dialog duplicates the Remote's own 15 s watchdog → two competing stall UIs |

### 3.5 Design system

| ID | Sev | Defect |
|---|---|---|
| ZC-D-090 | S2 | Typography: no style set; sizes are ad-hoc floats; Inter weights (600/700 titles) never used — everything renders Inter Regular |
| ZC-D-091 | S2 | Screen margin 16 dp everywhere (spec `space-5` = 20 dp); section spacing inconsistent |
| ZC-D-092 | S2 | Primary CTA ("Choose a TV") renders flat ember, not the CTA gradient; MaterialButton tint overrides the drawable |
| ZC-D-093 | S3 | `surface_nav` alpha `F0` vs spec 0.94; `accent_tint` 0x24 (14 %) vs nav's 20 % fill; `scrim` alpha 0xA8 (66 %) ok |
| ZC-D-094 | S3 | No pressed state (opacity 0.85 / scale 0.96) on custom rows/buttons; no visible focus ring for keyboard users |

### 3.6 Platform, security, lifecycle

| ID | Sev | Defect |
|---|---|---|
| ZC-D-100 | S2 | `POST_NOTIFICATIONS` declared but never requested → media notification silently never shows on Android 13+ |
| ZC-D-101 | S2 | `allowBackup="true"` would back up browsing history/shortcuts to cloud without disclosure |
| ZC-D-102 | S2 | Not edge-to-edge aware: `targetSdk 35` on Android 15 forces edge-to-edge; no inset handling, content would sit under bars |
| ZC-D-103 | S3 | Settings "Clear data" constructs a throw-away `WebView` on the main thread; does not clear cookies, storage or history |
| ZC-D-104 | S3 | WebView `databaseEnabled` deprecated; `mediaPlaybackRequiresUserGesture=false` allows autoplay of any site audio |
| ZC-D-105 | S3 | No `onPause`/`onResume` for WebView |

### 3.7 Settings

| Row | Finding |
|---|---|
| Quarter-Donut V3 Navigation | Experimental toggle; must be removed (Quarter-Donut becomes default) |
| Left-Handed Corner Mode | Works only while the app runs; not persisted; mirrors incorrectly (ZC-D-025) |
| Reduced Motion | **Dead** — only shows a toast |
| Default Renderer | **Fake** — always "None selected (Auto-discover)"; duplicates the Dock |
| SSDP Discovery Window | **Dead** + engineering detail — choice is shown in a toast and discarded |
| Clear Search History & Cache | Partially functional (cache only); no history exists to clear |
| About | Hard-coded "v0.3.0"; exposes internal details ("Bridge: UniFFI (libzinc_ffi.so)") |

### 3.8 Tests

| ID | Defect |
|---|---|
| ZC-D-110 | `BackNavigationPriorityTest` and `QuarterDonutNavMathTest` test **copies** of the logic defined inside the test, not production code |
| ZC-D-111 | `RemediationVerificationTest` asserts constants it declares itself (always passes) |
| ZC-D-112 | No test for radial geometry edges, M3U parsing, input classification or redaction |

## 4. Brand asset verification

| Asset | Location | Facts |
|---|---|---|
| SVG master | `~/Downloads/zinc-cast-icon.svg` (1,195,786 B) | Canva export, `viewBox 0 0 1500 1500`, 2000 × 2000 px. **No vector paths**: one 2000 × 2000 RGB PNG plus one 2000 × 2000 greyscale luminance mask. Composited (RGB + mask → alpha) it is a 2000 px transparent master; mark bounding box 1461 × 1369 at (311, 279). |
| PNG | `~/Downloads/zinc-cast-icon.png` (318,306 B) | **1024 × 1024 RGBA**, transparent corners, mark box 750 × 703. Not 1250 px as the brief states; no 1250 px file exists on disk. Visually identical to the SVG master. |

Decision: the SVG's embedded 2000 px raster is the highest-fidelity original and is used as the master
for every derived bitmap; the PNG is the fallback. Nothing is redrawn or traced.

## 5. Priorities

1. S1/A: ZC-D-001, 010, 020, 040, 041, 042, 050, 055, 056, 027.
2. S2/A: startup reality (002), Browser structure (060–062), Dock/Home overlap (045, 072), Settings, typography.
3. S2/B–C and S3: everything else, as time permits; leftovers are recorded in the remediation report.
