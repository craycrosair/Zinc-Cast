# Zinc Cast — Navigation: final production spec

Status: **implemented, production default** (product decision by the owner, 2026-11-18). This
supersedes the reference bundle's "not approved / preview only" status for Quarter-Donut V3. The
four-tab bar and the Settings toggle that enabled the ring are removed.

Source of truth for behaviour: `navigation-v3/navigation-v3-spec-and-test-plan.md` rev 4 (reference
bundle). This document records how it is implemented and where it differs.

## 1. One navigation system, three adaptive forms

| Window | Form | Code |
|---|---|---|
| Portrait phone (height ≥ 600 dp and width < 600 dp) | Quarter-Donut corner trigger + ring | `ui/navigation/QuarterDonutNavView.kt` |
| Phone landscape (height < 600 dp) or tablet (width ≥ 600 dp) | Leading rail, 96 dp | `ui/navigation/NavRailView.kt` |
| Font scale ≥ 1.3, or Settings › **List navigation** on | Trigger opens the "Go to" list sheet (76 dp rows, Current marker, Close) | `ui/navigation/GoToSheet.kt` |

All three drive the same `NavigationManager` and the same four destinations (Home, Browser,
Library, Live). Settings is reached from the gear on Home. Screens are kept alive (visibility
switch with a 280 ms cross-fade, 150 ms under reduced motion), so scroll position, the browser page
and any casting session are preserved.

## 2. Geometry (`RadialGeometry.kt`)

- Ring r1 72 dp – r2 200 dp, four 22.5° sectors, 180° (Home, horizontal arm) → 270° (Live).
- One function, `sectorAt(dx, dy, r1, r2, mirrored)`, serves drawing, tap hit-testing, Gesture
  Scrubbing and accessibility bounds. r1/r2 inclusive; shared interior edges belong to the higher
  sector; non-finite input rejected.
- Deviation: the edge snap tolerance is 1e-6 sector units (≈ 0.00002°), not the prototype's 1e-9,
  because Android pointer coordinates are `Float`. Found by `RadialGeometryTest`.
- Left-handed mirrors x only (Home stays nearest the horizontal arm). The previous build put Live
  there — fixed.

## 3. Trigger

- 56 dp (68 dp at large text), current destination icon in accent + four-segment rim (current
  segment accent, others `line-control`). Never an X.
- Position: centre = measured top of the topmost bottom control − 40 dp (12 dp gap). Inputs: the
  Dock (chip or mini-player) on Home/Library/Live, the address bar in Browser, the system bar
  inset. Recomputed on every layout pass. Upward moves snap; downward moves animate 220 ms
  (instant under reduced motion).
- Hidden on Settings, while the keyboard is up, and in rail mode.
- Real focusable child view: `contentDescription` "Navigation: Home", state "Collapsed/Expanded",
  click label "Open/Close navigation", tooltip "Opens Home, Browser, Library and Live." No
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

- Radial gestures are never required: tap-to-open + tap a sector (each sector ≥ 53 × 128 dp at
  the label radius), keyboard, TalkBack, Switch Access, the Go-to list, and the rail all reach every
  destination.
- TalkBack: the ring is an `ExploreByTouchHelper` host exposing four virtual buttons (name,
  selected state, collection position "n of 4"); focus moves to the current destination on open;
  "Navigation, 4 destinations" / "Navigation closed" announcements.
- Keyboard/D-pad: Enter/Space on the trigger opens (focus to current sector); Up/Left → toward
  Live, Down/Right → toward Home, Home/End jump, Enter selects, Esc closes and returns focus to the
  trigger, Tab cycles ring ↔ trigger. Focus indicator = 2 dp accent outline of the sector.
- Back order: keyboard → sheet → ring → browser history → Home → exit (`BackPolicy`, unit-tested).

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

Not verified (needs hardware or services the emulator lacks): TalkBack speech output, Switch
Access scanning, a physical keyboard/D-pad, predictive Back animation, haptic feel, and the
usability study in section 3 of the V3 test plan.
