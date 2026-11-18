# Zinc Cast — Implementation Baseline & Forensic Audit Report

**Document Status:** Complete Baseline  
**Date:** November 18, 2026  
**Author:** Principal Product Designer, Principal Android Engineer, Senior UX Architect, Accessibility Specialist  
**Target Repository:** `~/zc/`  
**Reference Bundle:** `Zinc-Cast-Design-Reference-Bundle-Corrected.zip` (`Zinc-Cast-Design-Reference-Bundle.zip`)  

---

## 1. Executive Summary & Forensic Inspection Overview

A comprehensive forensic inspection of the existing Zinc Cast repository (`~/zc/`) and the supplied design reference bundle was conducted prior to any source code modifications.

### Current State of the Codebase
- **Core Architecture:** The backend and casting engine are implemented in Rust (`zinc-core` and `zinc-ffi` crates) using UniFFI to generate Kotlin bindings. The Rust core provides DLNA/UPnP MediaRenderer discovery (SSDP M-SEARCH), AVTransport state-machine control (SetAVTransportURI, Play, Pause, Stop, Seek, GetPositionInfo, GetTransportInfo, SetVolume, GetVolume), network policy enforcement (SSDP source IP binding, private LAN enforcement, SSRF prevention), and a cold event stream exposed via `EventStream.next()`.
- **Android UI Implementation:** The current Android application (`com.zinccast.app`) consists of a single activity (`MainActivity.kt`) and layout (`activity_main.xml`). This implementation is a functional testing harness developed for DLNA core verification in Phase 2. It does **not** yet implement the product UI/UX, screen flows, design tokens, navigation, or motion system.
- **Branding & Visuals:** The Android app currently uses default Android Material blue styling (`#1976D2`, `#1565C0`) and system Roboto typography. The authentic Zinc Cast brand palette (`#08080C #212632 #963259 #CE3F1E #F18250 #F5F1F3`), Inter typography, 62 custom SVG icons, and master logo assets have not yet been integrated into the native Android resource pipeline.
- **Build & Verification Baseline:** The baseline verification script (`build.sh`) passes all checks cleanly:
  - 43 `zinc-core` unit tests pass.
  - 3 integration discovery tests pass.
  - 9 engine lifecycle and cancellation tests pass.
  - 9 network hardening and security tests pass.
  - Dependency audits (`cargo audit`, `cargo deny check`) pass.
  - ELF segment alignment for 64-bit ABIs passes 16 KB page verification (`arm64-v8a`, `x86_64`).
  - Android JVM unit tests (`ZincBridgeTest.kt`) pass against the host UniFFI library.
  - Android debug APK compiles and packages successfully (`app-debug.apk`).

---

## 2. Forensic Analysis of Existing Implementation

### 2.1 Rust Engine & UniFFI Interface
- **Crates:**
  - `rust/crates/zinc-core`: Core engine, SSDP network discovery, XML parsing, AVTransport SOAP actions, device registry, playback state machine, network policy, and event broadcasting.
  - `rust/crates/zinc-ffi`: UniFFI scaffold generating Kotlin bindings (`zinc_ffi.kt`) and Swift bindings.
- **Engine Lifecycle:**
  - `ZincEngine`: Initialized once per process in `ZincApplication.kt`.
  - Discovery: `scan(duration_ms)`, `start_discovery(scan_duration_ms, interval_ms)`, `stop_discovery()`, `is_discovering()`.
  - Device Management: `renderers()`, `select_renderer(id)`, `selected_renderer()`, `add_renderer(location)`.
  - Casting & Transport: `cast(url, title)`, `play()`, `pause()`, `stop()`, `seek(position_ms)`, `set_volume(volume)`, `volume()`, `refresh_status()`, `playback_status()`.
  - Events: `subscribe()` returns `Arc<EventStream>` with suspend `next()` calls, mapped to Kotlin `Flow<EngineEvent>` in `com.zinccast.app.core.EngineEvents.kt`.
  - Network Lifecycle: `notify_network_changed(available, interface_address)` tied to Android `ConnectivityManager` callbacks.
  - Shutdown: `shutdown()`, `is_shut_down()`.

### 2.2 Android Application & UI Layer
- **Package:** `com.zinccast.app`
- **Application Class:** `ZincApplication.kt` manages native library initialization via `ZincPlatform.init()`, instantiates `ZincEngine`, and registers `ConnectivityManager.NetworkCallback` to notify the engine of Wi-Fi state and local IPv4 address changes.
- **Activity:** `MainActivity.kt` acts as a developer debug dashboard containing:
  - Text error banner.
  - DLNA Renderers discovery card (SSDP 3s scan button, list of found renderers).
  - Selected device display.
  - Direct media URL input with 3 preset buttons (Big Buck Bunny, Tears of Steel, Google Audio) and a Cast button.
  - Playback status card (Play, Pause, Stop, Refresh buttons, seek bar, time display).
  - Diagnostics card (Device Primary ABI, Rust Core Version, Bridge info).
- **Resources:**
  - `res/values/colors.xml`: Contains generic Material blue `#1976D2`, green `#2E7D32`, orange `#F57F17`, red `#C62828`. None of the design tokens from `tokens.json` are present.
  - `res/values/themes.xml`: Basic `Theme.MaterialComponents.DayNight.DarkActionBar` with blue primary.
  - `res/layout/activity_main.xml`: Vertical ScrollView with basic cards and default Android widgets.

---

## 3. Reference Material & Approval Status Inventory

The supplied reference bundle (`Zinc-Cast-Design-Reference-Bundle`) contains 360 reference files, 83 UI canvas frames, 22 component specifications, 62 custom icons, 4 Inter font weights, the boot-loader Lottie asset, and the UX audit.

### 3.1 Approval Status Matrix
| Scope / Material | Approved | Remediated (Needs Sign-Off) | Proposed (Needs Review) | Not Approved | Notes |
|---|:---:|:---:|:---:|:---:|---|
| **Home (H)** | H1, H2, H4 | H3, H5, H6 | H7 | — | H1 (Casting), H2 (Crolled), H4 (Live IPTV fav) approved. H3 (Resume <= 48h), H5 (Welcome), H6 (Connection Lost) remediated. H7 (Cold start) proposed. |
| **New Tab (N)** | N1, N2, N3 | N4–N10 | — | — | N1 (New Tab), N2 (Typing/suggestions), N3 (Copied link) approved. N4-N10 remediated with audit fixes. |
| **Browser (B)** | — | — | B1–B8 | — | B1 (Video found), B2 (Scrolled/collapse), B3 (Choose video), B4 (Loading), B5 (Offline), B6 (Tabs), B7 (Casting seam), B8 (DRM). Proposed. |
| **Library (L)** | — | — | L1–L8 | — | L1 (Local casting), L2 (Scanning), L3 (Perms), L4 (Downloads), L5 (Empty), L6 (Playlists), L7 (Item actions), L8 (Delete confirm). Proposed. |
| **Live (V)** | — | — | V1–V7 | — | V1 (Empty/add), V2 (Importing), V3 (Guide), V4 (No guide), V5 (Import failed), V6 (Actions), V7 (Stream down). Proposed. |
| **Player / Remote (P)** | — | — | P1–P9 | — | P1 (Playing), P2 (Connecting), P3 (Buffering), P4 (Lost), P5 (Limited renderer), P6 (Finished), P7-P9 (Phone player). Proposed. |
| **Devices (D)** | — | D1, D5 | D2, D3, D4, D6, D7 | — | D1 (Searching), D5 (No TVs) remediated. D2 (Connecting), D3 (Error), D4 (Controls/switch), D6 (No Wi-Fi), D7 (Perms) proposed. |
| **Settings (S)** | — | — | S1–S7 | — | S1 (Settings root), S2 (Casting), S3 (Privacy), S4 (Clear confirm), S5 (Nav & A11y), S6-S7 (Backup & restore). Proposed. |
| **Navigation** | Q0 (Tab Bar) | — | R1 (Rail) | Q1–Q7 (Quarter-Donut V3) | Tab bar (Home, Browser, Library, Live) is approved production navigation. Quarter-Donut V3 & Gesture Scrubbing are NOT approved; gated prototype only. |
| **Loading / Boot (K)** | K1–K6 | — | K7, K8 | — | K1-K6 (Splash, Intro, Loop, Outro, Boot failed, Reduced motion) approved. K7-K8 (In-app loaders) proposed. |

---

## 4. UX Audit Defect Analysis (Forensic Evaluation)

The forensic UX audit identified 31 findings (2 Critical, 19 Major, 10 Minor). Every finding was verified against the current codebase and target designs:

| ID | Title | Severity | Current Code Status | Remediation Plan |
|---|---|:---:|---|---|
| **ZC-UX-001** | No failure path when TV can't play media | **Critical** | Engine emits `CastFailed` or `PlaybackStalled`, but UI previously had no timeout, retry, or fallback. | Implement 15s buffering/loading timeout with actionable sheet: "TV couldn't play this media", Retry, Change Format, or Play on Phone fallback. |
| **ZC-UX-002** | Browser page view has no browser controls | **Critical** | No browser view existed in Android app. | Implement bottom navigation bar with back, forward, reload/stop, page menu (share, bookmark, desktop site, find in page). |
| **ZC-UX-003** | Casting session conflicts have no defined outcome | **Major** | Direct engine calls would overwrite active AVTransport state without user confirmation. | Add session dispute dialog/snackbar ("Cast instead of [Current Track]?", with Undo option). Keep session intact when switching TVs. Cancel button on connecting state. |
| **ZC-UX-004** | First launch never explains casting | **Major** | H5 welcome text had no cast explanation; chip showed "Choose a TV". | Update H5 welcome copy: "Find a video, then cast it to your TV from the button below." Chip shows dynamic discovery badge ("2 TVs found"). |
| **ZC-UX-005** | Interactive targets below platform minimums | **Major** | Canvas measured 36–40px targets violating 48dp Android standards. | Enforce minimum 48dp bounding box for all touch targets (`touch-min` token). 44px visual controls expand hit areas to 48dp. |
| **ZC-UX-006** | Live playlist fields share wrong accessible name | **Major** | Canvas had duplicate labels. | Disambiguate M3U playlist URL field vs XMLTV EPG URL field with unique accessible labels and hints. |
| **ZC-UX-007** | Toggles nested inside links; actions coded as links | **Major** | Canvas HTML had nested clickable semantics. | Separate row tap target from discrete toggle/button widget; use proper native accessibility roles (`Switch`, `Button`). |
| **ZC-UX-008** | Bottom sheets have no visible close | **Major** | Canvas sheets lacked explicit dismiss icon button. | Add explicit 48dp Close (`x`) button in header of all bottom sheets, alongside drag handle and scrim tap. |
| **ZC-UX-009** | Stop casting is one tap next to Pause with no undo | **Major** | Stop button was adjacent to Pause. | Separate Stop/Disconnect into secondary action or require confirmation / snackbar with 5-second Undo grace period. |
| **ZC-UX-010** | Long device names and titles overflow Dock | **Major** | No marquee or 2-line handling. | Implement middle truncation for URLs and ellipsize/marquee for device names and track titles with max line constraints. |
| **ZC-UX-011** | Featured card does not reflow below 372px | **Major** | Hardcoded heights clipped content. | Implement flex/vertical stacking on compact screens (<360dp) or large text (>130%). |
| **ZC-UX-012** | Large text specified for Home only; fixed rows clip | **Major** | Fixed 60px row heights clip text at 200% scaling. | Dynamic `minHeight` with `wrap_content` for all list rows and cards; test at 200% font scale. |
| **ZC-UX-013** | No search/filter in large Library or channel list | **Major** | Missing filter bar. | Add quick search/filter header in Library and Live channel lists. |
| **ZC-UX-014** | Library covers video only | **Major** | DLNA audio/images omitted. | Add Audio and Image media support tabs/filters in Library. |
| **ZC-UX-015** | Casting status weak while browsing | **Major** | Only small icon seam in address bar. | Add persistent Cast Dock / mini-player anchor bar in browser view with clear animated casting indicator. |
| **ZC-UX-016** | No system-level playback controls | **Major** | No MediaSession / notification. | Implement Android `MediaSessionCompat` and foreground playback notification with Play/Pause/Stop and transport controls. |
| **ZC-UX-017** | Network-change & slow-discovery states missing | **Major** | App lacked offline banner and slow scan feedback. | Bind `ConnectivityManager` and engine `NetworkChanged` to a persistent "No Wi-Fi Connection" banner and "Still searching..." helper. |
| **ZC-UX-018** | Back behaviour across tabs/screens unspecified | **Major** | Standard Android Back could exit app unexpectedly. | Implement predictable Back navigation: Dismiss sheets -> Browser back -> Return to Home tab -> Exit app. |
| **ZC-UX-019** | DLNA-only MVP vs 4 casting ecosystems | **Major** | Requirements confusion. | Strictly maintain DLNA/UPnP as the functional protocol for MVP; design device sheets to support protocol-agnostic expansion. |
| **ZC-UX-020** | Quarter-Donut V3 & Gesture Scrubbing ergonomics | **Major** | Complex gesture risky for primary navigation. | Keep approved Tab Bar as production navigation; build Quarter-Donut V3 & Gesture Scrubbing as an experimental opt-in prototype behind Settings gate. |
| **ZC-UX-021** | "Close all" tabs is immediate and irreversible | **Minor** | No confirmation or undo. | Add Undo snackbar on "Close all tabs". |
| **ZC-UX-022** | Video count in collapsed strip looks tappable | **Minor** | Bad visual cue. | Clarify visual style of video count badge to show it is a non-interactive counter. |
| **ZC-UX-023** | Every featured eyebrow is a live region | **Minor** | TalkBack announce spam. | Remove `accessibilityLiveRegion` from static eyebrows; announce only real state transitions. |
| **ZC-UX-024** | Generic or misleading labels | **Minor** | "Cast" vs "Play" ambiguity. | Disambiguate "Cast to TV" vs "Play on Phone" with explicit icons and descriptive copy. |
| **ZC-UX-025** | User-paused download coloured as warning | **Minor** | Yellow/orange icon used for normal pause. | Use neutral secondary color (`#ABA5B3`) for paused downloads; reserve warning (`#E9A23B`) for stalled/interrupted. |
| **ZC-UX-026** | Disabled "Add playlist" without a reason | **Minor** | Button disabled with no tooltip. | Show helper text: "Enter a valid M3U or M3U8 URL to continue". |
| **ZC-UX-027** | Settings for unavailable feature | **Minor** | Dead options. | Hide or clearly badge "(Coming Soon)" for non-MVP features. |
| **ZC-UX-028** | "Explore sources" chips have no destination | **Minor** | Unmapped buttons. | Wire chips directly to New Tab speed dial presets and Library import. |
| **ZC-UX-029** | No way to stop a page load | **Minor** | Missing stop button. | Address bar shows reload icon when idle, 'X' (stop) icon during page loading. |
| **ZC-UX-030** | One-line title truncation | **Minor** | Essential info cut off. | Allow 2-line title wrapping for media cards and list rows. |
| **ZC-UX-031** | "Live" label may be misread | **Minor** | Ambiguity with live tv vs verb. | Add distinctive broadcast/tower icon and "Live TV" content description. |

---

## 5. Visual Inconsistencies & Token Mapping

| Token Concept | Design System Value | Current Android Value | Action Required |
|---|---|---|---|
| Background (`surface-0`) | `#08080C` | `#F4F6F8` (Light Grey) | Replace with `@color/zinc_surface_0` (`#08080C`). |
| Card Surface (`surface-card`) | `#111218` | `#FFFFFF` | Replace with `@color/zinc_surface_card` (`#111218`). |
| Raised Surface (`surface-raised`) | `#1A1B22` | `#FFFFFF` | Implement `@color/zinc_surface_raised` (`#1A1B22`). |
| Primary Accent (`accent`) | `#F18250` (Brand Ember) | `#00B0FF` (Material Cyan) | Replace with `@color/zinc_brand_ember` (`#F18250`). |
| Primary CTA Top | `#C63E1F` | `#1976D2` (Material Blue) | Implement gradient drawable `@drawable/zinc_cta_gradient` (`#C63E1F` to `#B53417`). |
| Primary CTA Bottom | `#B53417` | `#1565C0` | End color for CTA gradient. Meets 5.1:1 contrast on white text. |
| Text Primary | `#F5F1F3` (Brand Pearl) | `#212121` | Replace with `@color/zinc_text_primary` (`#F5F1F3`). |
| Text Secondary | `#ABA5B3` | `#757575` | Replace with `@color/zinc_text_secondary` (`#ABA5B3`). |
| Text Tertiary | `#8C8695` | N/A | Add `@color/zinc_text_tertiary` (`#8C8695`). |
| Status Warning | `#E9A23B` | `#F57F17` | Add `@color/zinc_status_warning` (`#E9A23B`). |
| Status Danger | `#FF8A80` | `#C62828` | Add `@color/zinc_status_danger` (`#FF8A80`). |
| Status Success | `#7FD1AE` | `#2E7D32` | Add `@color/zinc_status_success` (`#7FD1AE`). |
| Line Subtle / Border | `rgba(245, 241, 243, 0.06)` | `#E0E0E0` | Add `@color/zinc_line_subtle` (`#10F5F1F3`). |
| Line Control | `rgba(245, 241, 243, 0.42)` | N/A | Add `@color/zinc_line_control` (`#6BF5F1F3`). |
| Typography | Inter (400, 500, 600, 700) | Roboto (system) | Import Inter font family into `res/font/`. |
| Iconography | 62 custom SVG icons | Standard Android drawables | Convert and import all 62 SVG icons into `res/drawable/`. |
| Logo Asset | 1250px SVG / PNG master | Generic launcher icon | Import master vector logo and high-res drawables. |

---

## 6. Architecture Constraints & Invariants

1. **Rust-First Core:** All network operations, SSDP discovery, device management, HTTP/SOAP communications, TLS validation, and playback state machines must execute strictly in Rust. Kotlin code must never reimplement networking, SSDP parsing, or UPnP logic.
2. **UniFFI Interface Integrity:** All communication across the boundary occurs via the generated `zinc_ffi.kt` bindings. Suspend functions on Kotlin coroutines map directly to Rust futures. Cancelling a Kotlin coroutine drops the Rust future and cancels in-flight network sockets.
3. **Reactive Flow Lifecycle:** The engine exposes events via `ZincEngine.events(): Flow<EngineEvent>`. UI components must collect this flow only when the lifecycle is at least `STARTED` (via `repeatOnLifecycle`), preventing background battery drain and stale event processing.
4. **No Fake Data / Honesty:** Real engine events drive all UI states. When no TV is connected or discovery returns zero devices, the UI reflects this reality honestly. No simulated or fake discovery data is permitted in production builds.
5. **Security & Network Hardening:** The Rust network policy rejects SSRF, public host addresses, mismatching SSDP locations, and responses exceeding size limits. The Android UI must respect these security restrictions and present the typed `ZincException` errors cleanly to the user.
6. **16 KB Page Compatibility:** The JNI native libraries must retain 16 KB segment alignment for Android 15+ devices.

---

## 7. Existing Animation Capabilities

- **Lottie Infrastructure:** The design reference includes `zinc-cast-loader.json` (21.7 KB vector Lottie animation with markers: `intro` [frames 0-48], `loop` [frames 48-168], and `outro` [frames 168-198]).
- **Android Motion System:** ValueAnimators, ObjectAnimators, AnimatedVectorDrawables, and ViewPropertyAnimators are natively supported.
- **Timing Tokens:** The design system defines exact duration tokens:
  - `dur-press`: 120ms
  - `dur-rm`: 150ms (reduced-motion crossfades)
  - `dur-close`: 200ms
  - `dur-move`: 220ms
  - `dur-screen`: 280ms
  - `dur-sheet`: 300ms
  - `dur-open`: 320ms
  - `dur-stagger`: 30ms
  - `dur-loader-intro`: 800ms
  - `dur-loader-loop`: 2000ms
  - `dur-loader-outro`: 500ms
- **Reduced Motion:** When the user enables reduced motion or `ANIMATOR_DURATION_SCALE == 0`, spatial animations (scale, slide, rotation) must collapse into gentle opacity fades (`dur-rm` = 150ms) or instant state changes.

---

## 8. Proposed 12-Stage Implementation Sequence

To satisfy all requirements systematically without breaking existing builds or tests, the following execution sequence is established:

- **Stage 1: Forensic Inspection & Baseline (Current Stage)**
  - Complete deep codebase and reference inspection.
  - Deliver `docs/ZINC_CAST_IMPLEMENTATION_BASELINE.md`.
- **Stage 2: Brand Identity & Complete Design System**
  - Integrate master 1250px SVG and PNG logo assets.
  - Define complete color palette, typography (Inter), spacing, corner radius, elevation, and style tokens in `res/values/` and `res/font/`.
  - Import 62 custom SVG icons into Android drawables.
  - Deliver `docs/ZINC_CAST_PREMIUM_DESIGN_SYSTEM.md`.
- **Stage 3: Core Reusable UI Components & Screen Remediation Architecture**
  - Build reusable UI components: Cast Dock (chip & mini-player), Smart Search input bar, Featured Media Card, Segmented Controls, Action Rows, Bottom Sheets, Dialogs, Badges.
  - Set up view structure for multi-screen navigation.
- **Stage 4: Home, New Tab & Smart Search Implementation**
  - Implement Home screen supporting all four featured states (Active Casting, Resume <= 48h, Live IPTV Favourite, Welcome / First Launch, plus Connection Lost and Cold Start).
  - Implement New Tab with Speed Dial tiles, Smart Search, clipboard link detection, and private tab tinting.
- **Stage 5: Cast Dock, Mini-Player & Casting Workflows**
  - Implement persistent Cast Dock with idle chip, discovery pulse, and mini-player states.
  - Implement Full Remote / Player sheet with real AVTransport controls (Play, Pause, Stop, Seek, Volume) and Renderer-supported control gating.
  - Connect directly to `ZincEngine.events()` Flow.
- **Stage 6: Library, Live & Settings Screens**
  - Implement Library screen (Local Media scanning/casting, Downloads management, Playlists).
  - Implement Live TV screen (M3U import, channel grid/list, XMLTV guide viewer, playback routing).
  - Implement Settings screen (Casting/device management, Privacy & Data, Navigation & Accessibility, Backup & Restore, About).
- **Stage 7: Browser Page View & In-Page Media Sniffer**
  - Implement integrated web view with bottom address bar and collapsible navigation.
  - Add page navigation controls (Back, Forward, Reload/Stop, Bookmarks, Share, Page Menu).
  - Implement media sniffer bottom sheet ("Videos found · choose and cast") with quality selection.
- **Stage 8: Device Discovery & Management Sheets**
  - Implement "Choose a TV" bottom sheet (scanning animation, renderer list, manual IP addition).
  - Implement connection state sheets (Connecting with Cancel button, Couldn't Connect with retry, Connected TV controls, No TVs found empty state).
- **Stage 9: Motion & Loading System Integration**
  - Integrate boot loader (Lottie / vector animation with intro, loop, outro, and boot failure states).
  - Implement in-app loaders (discovery pulse, connecting sweep, media buffering, page loading).
  - Deliver `docs/ZINC_CAST_MOTION_AND_LOADING_SPEC.md`.
- **Stage 10: Quarter-Donut V3 & Gesture Scrubbing Prototypes**
  - Implement Quarter-Donut V3 radial navigation behind Settings feature gate.
  - Implement native Android Gesture Scrubbing (touch drag, angular sector tracking, selection, cancel return).
  - Preserve production Tab Bar as default.
- **Stage 11: Accessibility, Responsive Layouts & Edge Cases**
  - Validate WCAG 2.2 AA compliance: contrast ratios, 48dp minimum touch targets, TalkBack content descriptions and announcements.
  - Support large text scaling (up to 200%) with dynamic card reflow.
  - Support landscape and tablet layouts (Navigation Rail).
  - Deliver `docs/ZINC_CAST_PREMIUM_REMEDIATION_MATRIX.md`.
- **Stage 12: Complete Verification, Build Validation & Final Report**
  - Run full test suite (Rust unit & integration tests, Android JVM tests, APK assembly).
  - Deliver `docs/ZINC_CAST_PREMIUM_IMPLEMENTATION_REPORT.md`.

---
*Inspection Complete. Proceeding to Stage 2 upon baseline confirmation.*
