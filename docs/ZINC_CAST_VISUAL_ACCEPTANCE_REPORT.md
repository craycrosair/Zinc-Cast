# Zinc Cast — Visual acceptance report

Environment: LDPlayer emulator (`192.168.1.38:5555`), Android 14 / API 34, model G82U8,
720 × 1280 @ 320 dpi (360 × 640 dp), x86_64. **Emulator results, not physical-device
validation.** Casting was exercised against a real LG webOS TV (NANO79TND, 192.168.1.45) on the
same LAN. Reference frames were rendered headlessly from the reference bundle (no network; Inter
falls back, bundle images that live only on the canvas server are missing).

All screenshots: `docs/evidence/2026-11-18/{before,after}/`.

## 1. Before → after

| Area | Before (`before/`) | After (`after/`) | Reference |
|---|---|---|---|
| Startup | Icon splash with a white square, then a second (Lottie) screen | One ink → Lottie → Home sequence | K1–K6 |
| Home | Tagline "Your Media, Cast Anywhere", CTA in welcome, invented Continue-watching films, duplicate source chips, Dock overlapping cards, tab bar with clipped label | Logo-only header, Smart Search, Z-cut welcome card with approved copy and no buttons, Shortcuts, Dock chip, corner trigger | H5, H1 |
| Navigation | Tab bar; ring hidden behind a toggle | Quarter-Donut default; ring, scrub highlight, Go-to list, rail | Q1–Q6, V3 frames |
| Browser | Blank WebView, 3 stacked bottom rows, truncated field | New Tab (Shortcuts + Recently visited), 2-row bottom with in-field cast button | N1, N9, B1 |
| Library | Invented "local" films that were Google URLs; fake Downloads/Playlists | Permission state → real MediaStore grid with thumbnails → honest item sheet | L1, L3, L7 |
| Live | Three invented channels pointing at a rain-sound file | Add-playlist onboarding → real import → group chips, favourites, channel sheet | V1, V3, V6 |
| Devices | "READY" badge on every row | Connect / spinner / Connected / cause-on-row; five-check "No TVs found" | D1–D5 |
| Remote | Invented TV, title, quality, volume | Real title/position/volume; only supported controls | P1 |
| Settings | 6 rows, 4 dead or fake, experimental toggle | 5 useful rows | S1/S5 (simplified) |
| Launcher icon | White square | Original mark on brand ink | — |

## 2. Brand assets

- Master: `branding/source/zinc-cast-icon.svg` (owner's file; its embedded 2000 px raster + mask).
  Fallback: `branding/source/zinc-cast-icon.png` (1024 px — the brief mentions 1250 px; no 1250 px
  file exists, and the 1024 px file is pixel-identical to the master at that size).
- Derived bitmaps were produced by scaling and centring only (script recorded in the session;
  procedure in `branding/README.md`). No redraw, crop of the mark, stretch or recolour.
- Launcher: adaptive foreground with the mark's farthest pixel at 31 dp (inside the 33 dp safe
  circle), monochrome layer for themed icons, round icon wired in the manifest. Verified in the
  LDPlayer launcher (`after/launcher-icon.png`).
- In-app: 30 dp mark in the Home header, accessible name "Zinc Cast", not focusable; no wordmark,
  no slogan.

## 3. Design-system conformance (checked in code and on screen)

| Token group | Status |
|---|---|
| Colour | All surfaces/text/accent from `colors.xml` tokens; non-token red banner removed; accent only for selection/progress/focus/connected; CTA gradient only on primary buttons and the remote play button |
| Type | `ZType` mirrors `tokens.json` (size, line height, weight, tracking); Inter 500/600/700 now actually applied (previously everything rendered Regular) |
| Spacing | 20 dp screen margin, 24 dp section gaps, 12 dp bottom-stack inset, scroll padding = stack + trigger zone + 24 |
| Shape | radius-3xl featured card and sheets, 22 dp Dock/mini-player, 16 dp rows, 14 dp thumbnails, pills for 44–48 dp controls; Z-cut used once on Home |
| States | Pressed = 0.85 opacity; keyboard focus = 2 dp accent ring; disabled = reduced alpha |
| Motion | Durations/easings from tokens; reduced motion = opacity only |

## 4. Known visual gaps (honest list)

- Thumbnails/artwork for cast history and Live channels: no artwork source exists, so letter tiles
  and a play glyph are used (no placeholder imagery shipped).
- Featured card is not the fixed 372 × 284 frame; it is min-height 236 dp and fills the width.
- Shortcut labels truncate at 360 dp width with 5 tiles per row (as on the reference H1 frame).
- Phone landscape Home reuses the portrait column beside the rail; R1's side-by-side featured
  layout is not implemented.
- Browser scroll-collapse strip (B2), tabs (B6), private tab (N10), DRM notice (B8), the in-app
  phone player (P7–P9) and Settings sub-pages (S2–S7) are not implemented.

## 5. Verdict for this report

The running app now follows the approved Home/New Tab/boot frames and the V3 navigation
frames structurally and in tokens; proposed frames are implemented where a real data source
exists. See `ZINC_CAST_DEFECT_REMEDIATION_REPORT.md` for the overall verdict.
