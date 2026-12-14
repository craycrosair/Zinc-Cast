# Zinc Cast — Navigation: final production spec

> [!IMPORTANT]
> **Six destinations (owner decision 2026-11-26, supersedes the seven-destination D-4; Radio cancelled).** WP-10 built
> 7 destinations; the six-destination reconcile (task `p2-six-destinations`, 2026-11-26) removed Radio. The ring, rail and
> Go-to list carry Home, Browser, Videos, Live TV, Music, Photos. Music (Batch A) and Photos (Batch B, 2026-11-27) are full
> destinations (host-verified; not device-verified, D-11). Queues: WP-11. Sections 1–6a describe the six-destination build.
> Section 8 is the 2026-11-18 emulator run of the earlier 4-destination build; the current build is **not** device- or
> emulator-verified (D-11 closed).

Status: **implemented, production default** (product decision by the owner, 2026-11-18). This
supersedes the reference bundle's "not approved / preview only" status for Quarter-Donut V3. The
four-tab bar and the Settings toggle that enabled the ring are removed.

Source of truth for behaviour: `navigation-v3/navigation-v3-spec-and-test-plan.md` rev 4 (reference
bundle). This document records how it is implemented and where it differs.

## 1. One navigation system, three adaptive forms

| Window | Form | Code |
|---|---|---|
| Width < 600 dp, unless landscape and height < 600 dp (all portrait phones, incl. short ones) | Quarter-Donut corner trigger + ring | `ui/navigation/QuarterDonutNavView.kt` |
| Landscape (width > height) with height < 600 dp, or width ≥ 600 dp | Leading rail, 96 dp | `ui/navigation/NavRailView.kt` |
| Font scale ≥ 1.3, or Settings › **List navigation** on | Trigger opens the "Go to" list sheet (76 dp rows, Current marker, Close) | `ui/navigation/GoToSheet.kt` |

All three drive the same `NavigationManager` and the same six destinations, in this order:
Home, Browser, Videos, Live TV, Music, Photos (`Destination`, `QuarterDonutNavView.kt`; `Screen` = these + SETTINGS).
Music uses `MusicScreen.kt` (Batch A) and Photos `PhotosScreen.kt` (Batch B); `UnavailableScreen.kt` is no longer used
(DL-28). Back from a destination goes Home (`BackPolicy`). Settings is reached from the gear on Home. Screens are kept alive (visibility
switch with a 280 ms cross-fade, 150 ms under reduced motion), so scroll position, the browser page
and any casting session are preserved.

## 2. Geometry (`RadialGeometry.kt`) — two-tier fan (WP-10)

- Six sectors in one 90° band would be 15° each (≈ 36 dp wide at the inner label radius), under the 48 dp touch minimum.
  The quarter donut is therefore a **two-tier fan** from 180° (horizontal arm) to 270°:
  - inner tier r 64–160 dp, 3 × 30° — Home, Browser, Videos (icon r 96, label r 138);
  - outer tier r 168–264 dp, 3 × 30° — Live TV, Music, Photos (icon r 200, label r 240).
- The 8 dp gap between tiers splits at r 164 dp (nearer tier wins; no dead zone). Inside the inner r1 = ORIGIN;
  beyond the outer r2 or outside the quadrant = OUTSIDE; non-finite input rejected.
- Radii scale down (factor ≥ 0.85) when the window is too narrow for 264 dp from the trigger. At 0.85 the narrowest
  sector is ≈ 61 dp wide at its label radius (inner tier) and every sector is ≥ 81 dp deep.
- One function serves drawing, tap hit-testing, Gesture Scrubbing and accessibility bounds. Shared edges are
  deterministic; edge snap tolerance 1e-6 sector units (Android pointer coordinates are `Float`).
- Left-handed mirrors x only (Home stays nearest the horizontal arm).
- Keyboard/scrub order stays linear 0..6. Tests: `RadialGeometryTest` (10 tests: tiers, edges, gap split, scale 0.85,
  touch-target minimums, mirroring).

## 3. Trigger

- 56 dp (68 dp at large text), current destination icon in accent + six-segment rim (current
  segment accent, others `line-control`). Never an X.
- Position: centre = measured top of the topmost bottom control − 40 dp (12 dp gap). Inputs: the
  Dock (chip or mini-player) on Home/Videos/Live TV and the unavailable screens, the address bar in Browser, the system bar
  inset. Recomputed on every layout pass. Upward moves snap; downward moves animate 220 ms
  (instant under reduced motion).
- Hidden on Settings, while the keyboard is up, and in rail mode.
- Real focusable child view: `contentDescription` "Navigation: Home", state "Collapsed/Expanded",
  click label "Open/Close navigation", tooltip "Opens Home, Browser, Videos, Live TV, Music and Photos." No
  `haspopup`/menu semantics.

## 4. Ring

- Opens in 320 ms (`ease-open`: scale 0.6 → 1, 10° unwind, 30 ms item stagger); closes in 200 ms
  (`ease-close`). Reduced motion: 150 ms opacity only.
- Scrim covers content above the bottom stack; the Dock and address bar stay undimmed.
- **Input gate:** while open, the first pointer-down outside the ring closes it and is consumed
  (including the whole tap, so nothing underneath — e.g. the Dock — fires).
- Selection: 120 ms pressed confirmation (sector scales to 0.92; 60 % opacity under reduced
  motion), then navigate, collapse, trigger icon updates, announcement "<Destination>".
- Closes on: trigger tap, outside tap, selection, Back, any sheet opening
  (`SheetCoordinator`), switching to rail mode.

## 5. Gesture Scrubbing

Press the collapsed trigger → move ≥ 8 dp → ring opens (trigger stays anchored) → the sector under
the finger lights (tinted band + hairline, bold white label and icon, icon ×1.12; no scale under
reduced motion) with a `CLOCK_TICK` haptic per sector change → release is **re-evaluated at the
release point**: inside a sector navigates (with `CONFIRM` haptic); at the origin or outside the
band cancels and closes.

- One controlling pointer (pointer id tracked; `POINTER_DOWN` ignored; lifting the controlling
  pointer cancels).
- No synthetic click after a drag (the trigger consumes its own events).
- Pressing an open trigger never starts a gesture.
- Cancelled safely on `ACTION_CANCEL`, Back, a sheet opening, `onPause` (backgrounding), keyboard
  showing (trigger hides), and the anchor moving mid-scrub.
- Disabled when TalkBack explore-by-touch is on, in list mode and at large text.

## 6. Accessibility and input alternatives

- Radial gestures are never required: tap-to-open + tap a sector (each sector ≥ 48 dp wide at its
  label radius and ≥ 48 dp deep, also at scale 0.85), keyboard, TalkBack, Switch Access, the Go-to list, and the rail all reach every
  destination.
- TalkBack: the ring is an `ExploreByTouchHelper` host exposing six virtual buttons (name,
  selected state, collection position "n of 6"); focus moves to the current destination on open;
  "Navigation, 6 destinations" / "Navigation closed" announcements.
- Keyboard/D-pad: Enter/Space on the trigger opens (focus to current sector); Up/Left → next (toward
  Photos), Down/Right → previous (toward Home), Home/End jump, Enter selects, Esc closes and returns focus to the
  trigger, Tab cycles ring ↔ trigger. Focus indicator = 2 dp accent outline of the sector.
- Back order: keyboard → sheet → ring → browser history → Live TV sub-page → Home → exit (`BackPolicy`, unit-tested;
  Videos, Music, Photos go Home).

## 6a. Rail (`NavRailView.kt`, `RailMetrics` in `NavigationManager.kt`) — owner decision 2026-11-26

- When: `RailMetrics.useRail(widthDp, heightDp) = widthDp >= 600 || (heightDp < 600 && widthDp > heightDp)` (LDPlayer R3
  D7, 2026-12-03: a 320×569 dp portrait phone previously got the rail; `NavigationModelTest` has 8 `useRail` cases).
- 96 dp leading rail with all 6 items. Pure sizing: `RailMetrics.layout(totalDp, count, extTopDp, extBottomDp)`.
  - Tier padding 24 dp when 6 × 72 dp items fit, else 8 dp; the real padding is the larger of the tier padding and the
    system/external inset (status bar + 16 dp top, navigation bar bottom), and items are sized from what remains.
  - Items 48–72 dp, 4 dp gaps when they fit, else 0. **Never below 48 dp** (Android minimum touch target).
  - When 6 × 48 dp (288 dp) does not fit, the rail **scrolls**. A typical phone in landscape (360 dp tall, 40 dp top inset)
    now fits without scrolling (312 dp available); windows below ≈ 336 dp with those insets still scroll. In rail mode the trigger is hidden; the rail is the navigation form.
  - Text labels are hidden below 56 dp item height; each item keeps its `contentDescription` for TalkBack.
- Tests: `NavigationModelTest` (rail tiers for 6 items, ≥ 48 dp for heights 100–1000, inset case 576/40/48, inset > tier padding,
  phone landscape 360/40 fits, 300 dp scrolls). The Go-to sheet lists 6 rows inside a scrolling sheet.

## 6b. Compact header on short windows (`ui/kit/CompactHeader.kt`, LDPlayer R3 D6, 2026-12-03)

- Videos, Music and Photos keep their header above the list. When the window is < 480 dp tall (phone landscape), the
  header hides and shows with the list (180 ms AutoTransition, none under reduced motion); portrait is unchanged.
- Hide: scrolling down past half the header height, or an upward drag on a list that cannot scroll further. Show:
  scrolling up to the top or by ≥ half the header height, or a downward drag while the list is at its top.
- One change per touch gesture (the header moving the list under the finger must not reverse it); idle re-layout is
  ignored; never hides while a header control has focus; with TalkBack touch exploration on, the header stays shown.
- Photos caps its list bottom padding on short windows so ≥ 120 dp stays available for layout
  (`CompactHeader.bottomPaddingFor`); the floating mini player may overlap tiles until the header is hidden (R-1, S3).

## 7. Coachmark (Q7)

Shown once after the first cold start in portrait: "Navigation lives here…" + "Got it". Never
shown again after dismissal or the first successful navigation.

## 8. Verification (LDPlayer, Android 14, 720 × 1280 @ 320 dpi)

| Check | Result | Evidence |
|---|---|---|
| Default on launch, no tab bar | Pass | `evidence/2026-11-18/after/home2.png` |
| Tap open / input gate / Back closes | Pass (uiautomator: ring nodes appear; content tap and Back close without navigating) | session log |
| Scrub Home → Library, Home → Browser | Pass (real `MotionEvent` DOWN/MOVE/UP via adb) | `scrub_library.png`, `scrub_browser.png` |
| Scrub out and back to origin cancels | Pass | session log |
| Trigger above Dock (Home) / address bar (Browser) | Pass | `home2.png`, `browser1.png` |
| Left-handed mirroring | Pass | `q5_lefthanded.png` |
| Large text → Go-to list | Pass | `q6_goto.png` |
| Landscape → rail | Pass | `r1_landscape.png` |
| Geometry edge cases (GX) | Pass, 8 unit tests | `RadialGeometryTest` |

**WP-10 host evidence (2026-11-26):** `testDebugUnitTest` 427 tests, 0 failed, 2 skipped; lint 0 errors; independent
Android + security reviews, findings closed in corrections C1/C2 (`~/ZincCast-Setup/tasks/phase2-wp10-*`).
**Six-destination reconcile (2026-11-26):** 480 tests / 0 failed, lint 0, android review approved.
**LDPlayer Round 3 (2026-12-03, emulator, build 40010)** — `docs/LDPLAYER_R3_UX_VERIFICATION.md`,
evidence `docs/evidence/2026-12-03-ldplayer-r3/`:

| Check | Result | Evidence |
|---|---|---|
| Two-tier donut: 2 inner + 4 outer sectors, each ≥ 84×84 dp, labels unclipped | Pass | `p02-donut.png` |
| Narrow 320 dp and short 320×569 dp portrait: donut fits (no rail) | Pass | `n02-donut-320dp.png`, `r04-donut-569dp.png` |
| Landscape rail: 6 items 72×48 dp | Pass | `l04-home-landscape.png` |
| Donut open hides the background from accessibility (6 sectors + trigger only) | Pass (structural) | `r01-donut-a11y.png` |
| Compact header collapse/expand on Music, Videos, Photos (landscape) | Pass | `r-landscape-a10.png` |

**Still not verified:** TalkBack speech, Switch Access and a physical keyboard on the 6 items (TalkBack not installed on
LDPlayer); dial bead and open-stagger motion beyond screenshots; ring clipping in small multi-window.

Not verified (needs hardware or services the emulator lacks): TalkBack speech output, Switch
Access scanning, a physical keyboard/D-pad, predictive Back animation, haptic feel, and the
usability study in section 3 of the V3 test plan.
