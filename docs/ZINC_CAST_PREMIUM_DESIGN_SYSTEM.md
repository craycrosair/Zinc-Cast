# Zinc Cast — Premium Design System Specification

**Document Version:** 1.0.0 (Production Implementation)  
**Date:** November 18, 2026  
**Status:** Approved & Implemented in Native Android  
**Target Codebase:** `~/zc/android/app/`  

---

## 1. Brand Identity & Master Assets

Zinc Cast is a high-performance, privacy-focused media discovery and local casting application. The brand identity reflects precision, speed, and premium cinematic immersion.

### 1.1 Master Logo Specifications
- **Geometry & Proportion:** The mark consists of dual angled blades separated by a high-tension cut aperture, accented with an ember energy core and gold crease facets. The geometry, angle, and internal proportions are mathematically locked and must never be altered, skewed, or redrawn.
- **Primary Master Asset:** Vector SVG (`zinc-cast-icon.svg`, 1500×1500 viewBox) preserving all gradients and path geometries.
- **Raster Fallbacks:** 
  - 1024×1024 master PNG (`zinc-cast-icon.png`) for high-density app stores and system icon generation.
  - 256×256 master PNG (`zinc-mark-256.png`) for legacy launcher mipmaps and notification badges.
- **Header Presentation:** The logo mark stands alone in the app header (40dp height). In accordance with Decision #10:
  - No redundant text wordmark is placed beside the header logo.
  - Accessible Name: `Zinc Cast` (exposed via `contentDescription="Zinc Cast"` for screen readers).
  - No slogan, tagline, or decorative marketing text anywhere in the interface.

---

## 2. Color System & Token Architecture

The color system is dark-first, engineered for low ambient light viewing typical of casting and cinema environments. Every token enforces strict WCAG 2.2 AA contrast ratios.

### 2.1 Core Brand Palette
| Token Name | Hex Value | Purpose / Role | WCAG Contrast Rule |
|---|:---:|---|---|
| `brand-ink` | `#08080C` | Base canvas background (`surface-0`). Deepest black-slate. | Canvas background |
| `brand-slate` | `#212632` | Structural shadow tone, borders, dark well accents. | Never text |
| `brand-plum` | `#963259` | Ambient glow tail, private tab indicator, gradient root. | Never text on dark |
| `brand-flame` | `#CE3F1E` | LIVE badge fill, warning accents, CTA family. | White text only (≥12sp bold) |
| `brand-ember` | `#F18250` | Primary interactive accent, progress bars, focus rings. | 4.6:1 on surface-0 |
| `brand-pearl` | `#F5F1F3` | Primary text and icons on dark surfaces. | 16.2:1 on surface-0 |

### 2.2 Surface & Elevation Tokens
Zinc Cast constructs visual hierarchy through luminance elevation rather than heavy drop shadows:

| Surface Token | Hex / RGBA | Luminance / Usage |
|---|:---:|---|
| `surface-0` | `#08080C` | Root app background behind all activities and screens. |
| `surface-welcome` | `#0F1016` | Flat first-launch welcome card. |
| `surface-card` | `#111218` | Featured media cards, clipboard rows, grouped container cards. |
| `surface-field` | `#14151B` | Search input fields, URL address bar, segmented control troughs. |
| `surface-tile` | `#15161C` | Speed dial shortcut tiles, media grid tiles, bottom sheet bodies. |
| `surface-raised` | `#1A1B22` | Floating elements: Cast Dock chip, mini-player, popup menus. |
| `surface-overlay` | `#1C1D25` | Coachmarks, modal dialogs, and sheets above scrims. |
| `surface-control` | `#1F2028` | Icon wells, action buttons inside bottom sheets. |
| `surface-pressed` | `#24252D` | Active pressed state for list items, rows, and buttons. |
| `surface-selected` | `#2E2F38` | Active segment indicator in SegmentedControl. |
| `surface-nav` | `rgba(11, 12, 16, 0.94)` | Bottom navigation bar background with 20dp backdrop blur. |

### 2.3 Text Hierarchy & Contrast
| Text Token | Hex / Value | Min Contrast | Usage |
|---|:---:|:---:|---|
| `text-primary` | `#F5F1F3` (`brand-pearl`) | 16.2:1 | Screen titles, card headings, active button labels. |
| `text-secondary` | `#ABA5B3` | 7.6:1 | Metadata, subtitles, input field hints, secondary actions. |
| `text-tertiary` | `#8C8695` | 4.8:1 | Timestamps, durations, subtle captions (WCAG AA pass). |
| `text-icon` | `#CFC9D6` | 10.4:1 | Unselected navigation icons, standard action icons. |
| `text-on-accent` | `#FFFFFF` | 5.1:1 – 6.1:1 | Text and icons inside CTA buttons, LIVE tags, and badges. |
| `accent` | `#F18250` (`brand-ember`) | 4.6:1 | Selected navigation items, active playback indicators, focus rings. |

### 2.4 Semantic Status Tokens
| Semantic Token | Hex Value | Icon Requirement | Usage |
|---|:---:|:---:|---|
| `status-warning` | `#E9A23B` | `warn` / `wifioff` | Disconnected states, network warnings, slow discovery. |
| `status-danger` | `#FF8A80` | `alert` / `stop` | Playback errors, connection failures, destructive actions. |
| `status-success` | `#7FD1AE` | `check` | Download complete, backup successful, TV paired. |
| `status-live` | `#CE3F1E` | `live` / broadcast | Real-time IPTV streaming badge. |

### 2.5 Borders, Hairlines & Scrims
- `line-subtle`: `rgba(245, 241, 243, 0.06)` — Hairline dividers between list items.
- `line-field`: `rgba(245, 241, 243, 0.10)` — Inset border for text fields at rest.
- `line-control`: `rgba(245, 241, 243, 0.42)` — High-contrast control borders (3.4:1 contrast on surface-0).
- `track`: `rgba(245, 241, 243, 0.13)` — Seek bar and progress bar track fill.
- `scrim`: `rgba(6, 6, 10, 0.66)` — Backdrop scrim behind sheets and modal dialogs.

### 2.6 Primary CTA Button Gradient
To satisfy WCAG 2.2 AA (contrast ≥ 4.5:1 for normal text) when displaying white bold text, the CTA gradient is calibrated to:
- **Gradient Start (Top):** `#C63E1F` (Contrast: 5.11:1 on `#FFFFFF`)
- **Gradient End (Bottom):** `#B53417` (Contrast: 6.05:1 on `#FFFFFF`)
- **Orientation:** Vertical (Top to Bottom, `270deg`).

---

## 3. Typography System

The typography is built around **Inter**, optimized for optical clarity on mobile screens.

### 3.1 Type Scale
| Style Name | Size | Line Height | Weight | Letter Spacing | Native Android Mapping |
|---|:---:|:---:|:---:|:---:|---|
| `display` | 30sp | 36sp | Bold (700) | -0.7sp | Top-level screen titles (Library, Live, Settings). |
| `title-l` | 26sp | 30sp | Bold (700) | -0.6sp | Featured media card title, full player title (max 2 lines). |
| `title-m` | 22sp | 28sp | Bold (700) | -0.4sp | Bottom sheet headers, modal dialog titles. |
| `title-s` | 19sp | 24sp | Bold (700) | -0.35sp | Section headers ("Continue watching", "Devices"). |
| `body-strong` | 15sp | 20sp | SemiBold (600) | 0sp | Device names, list item titles, search input text. |
| `body` | 14sp | 20sp | Medium (500) | 0sp | Explanatory copy, descriptions, dialog messages. |
| `label` | 14.5sp | 18sp | SemiBold (600) | 0sp | Button text, chip labels, segmented control labels. |
| `meta` | 12.5sp | 16sp | Medium (500) | 0sp | Sub-metadata, file sizes, subtitle languages. |
| `eyebrow` | 12sp | 16sp | SemiBold (600) | +0.2sp | Uppercase status eyebrow above featured cards. |
| `micro` | 11sp | 13sp | SemiBold (600) | 0sp | Navigation tab labels, media duration tags. Never <11sp. |
| `numeric` | 11.5sp | 14sp | Medium (500) | 0sp | Seek counters (`04:12 / 12:40`) with tabular numbers. |

### 3.2 Dynamic Type & Large Text Reflow
- All text styles must use `sp` units.
- Fixed height containers are forbidden on rows and cards. List rows use `minHeight="60dp"` and `layout_height="wrap_content"`.
- When system font scaling exceeds 130% (up to 200%):
  - Featured card transitions from horizontal side-by-side layout into vertical stacked layout.
  - Cast Dock expands gracefully to accommodate two lines of text without truncation.
  - Quarter-Donut navigation (when enabled) reflows into a full vertical bottom sheet to prevent sector text clipping.

---

## 4. Spacing, Layout & Touch Ergonomics

Zinc Cast adheres strictly to an 8dp grid system with 4dp sub-grid increments.

### 4.1 Spacing Scale
| Token | Dimension | Application |
|---|:---:|---|
| `space-1` | 4dp | Icon-to-badge spacing, inner padding for tight chips. |
| `space-2` | 8dp | Gap between buttons in a row, field-to-preview gap. |
| `space-3` | 12dp | Side insets for floating controls, card internal gutters. |
| `space-3h`| 14dp | Navigation rail spacing, header-to-content gap. |
| `space-4` | 16dp | Default screen margin, sheet padding, list item padding. |
| `space-5` | 20dp | Large screen horizontal padding, tablet insets. |
| `space-6` | 24dp | Spacing between major screen sections. |
| `space-8` | 32dp | Hero section margin, empty state illustration margins. |
| `space-10`| 40dp | Top status bar inset, header clearance. |

### 4.2 Corner Radii
| Token | Radius | Application |
|---|:---:|---|
| `radius-xs` | 6dp | Duration badges, stream tags, counter pills. |
| `radius-sm` | 11dp | Small media thumbnails (44dp) in rows and mini-player. |
| `radius-md` | 14dp | Standard media thumbnails, video preview cards. |
| `radius-lg` | 16dp | Grouped list containers, clipboard preview row. |
| `radius-xl` | 18dp | Speed dial shortcut tiles, segmented control thumb. |
| `radius-2xl`| 22dp | Mini-player container, 44dp circular action buttons. |
| `radius-3xl`| 28dp | Featured hero card, bottom sheet top corners. |

### 4.3 Touch Target Sizing (Fitts's Law & WCAG 2.5.8)
- Minimum hit target across the entire application is **48×48dp** (`touch-min`).
- Visual elements styled at 44dp or smaller (e.g., 36dp segmented controls, 40dp icon buttons) extend their touch hit target via `TouchDelegate` or minimum layout boundaries to at least 48×48dp.
- Adjacent touch targets maintain a minimum 8dp separation (`space-2`).

---

## 5. Component Library Specifications

### 5.1 Buttons
- **Primary CTA Button:**
  - Background: Gradient `#C63E1F` to `#B53417`.
  - Corner Radius: 22dp (pill).
  - Height: 44dp (min 48dp touch area).
  - Text: `label` (14.5sp SemiBold, `#FFFFFF`).
  - Pressed State: Opacity 0.85, Scale 0.98.
- **Secondary Outlined Button:**
  - Background: Transparent with 1dp border `line-control` (`rgba(245, 241, 243, 0.42)`).
  - Text: `label` (`#F5F1F3`).
- **Ghost / Icon Button:**
  - Background: `surface-control` (`#1F2028`) or transparent.
  - Icon: 24×24dp optical size, centered in 48×48dp touch target.

### 5.2 Smart Search & Address Bar
- Background: `surface-field` (`#14151B`).
- Corner Radius: 22dp.
- Left Icon: `search` (24dp, `#CFC9D6`).
- Placeholder: "Search or type URL" (`text-secondary`).
- In-Field Cast Button: Trailing 44×44dp button with `tv` or `wifi` icon. Emits subtle ember pulse when active casting session exists.
- Privacy Invariant: Never polls clipboard automatically; checks clipboard only upon explicit user tap.

### 5.3 Cast Dock & Mini-Player
The Cast Dock is a persistent interactive fixture anchored above the bottom navigation:
- **Idle State:** 44dp height floating pill on `surface-raised` (`#1A1B22`). Reads "Choose a TV" or "X TVs found". Tap opens Device Discovery Sheet.
- **Discovering State:** Dock pill pulses subtly with dual-ripple amber halo while SSDP discovery runs.
- **Connecting State:** Displays target TV name, spinning loader, and an explicit **Cancel** button (remediating ZC-UX-003).
- **Active Casting (Mini-Player):** Expands to 64dp height. Displays 44dp thumbnail, media title, target TV name, Play/Pause toggle, and Stop button. Tapping the mini-player body expands the full Remote Control sheet.

### 5.4 Featured Media Card (Home Hero)
- Priority Slot:
  1. Active Casting (if session active).
  2. Resume ≤ 48h (unfinished media).
  3. Live IPTV Favourite (with valid XMLTV guide data).
  4. Welcome / First Launch (educational card explaining casting).
- Dimensions: 372dp width on standard portrait; reflows vertically on narrow screens (<360dp) or large text.
- Visuals: Dark gradient artwork backdrop, status eyebrow, Title L (26sp), two primary action buttons ("Resume on TV" / "Play on Phone").

### 5.5 Segmented Control
- Background: `surface-field` (`#14151B`).
- Selected Thumb: `surface-selected` (`#2E2F38`) with 18dp radius.
- Height: 44dp visual (48dp touch target).
- Label: `label` (14.5sp SemiBold).

### 5.6 Bottom Sheets & Modals
- Background: `surface-tile` (`#15161C`) or `surface-overlay` (`#1C1D25`).
- Top Corners: 28dp radius (`radius-3xl`).
- Scrim: `rgba(6, 6, 10, 0.66)`.
- Header: Centered drag handle (36×4dp pill), Title M (22sp Bold), and an explicit **48dp Close (`x`) Button** (remediating ZC-UX-008).

---

## 6. Iconography System

62 custom icons are imported as native Android Vector Drawables:
- **Optical Box:** 24×24dp.
- **Stroke Width:** 1.8dp with `round` caps and `round` joins.
- **Fill:** Outline by default; solid fill for filled states (`play`, `starfill`, `stop`).
- **Coloring:** Default tint is `@color/zinc_text_icon` (`#CFC9D6`), active tint `@color/zinc_brand_ember` (`#F18250`), warning tint `@color/zinc_status_warning` (`#E9A23B`), error tint `@color/zinc_status_danger` (`#FF8A80`).

---

## 7. Motion & Animation Tokens

| Token | Duration | Easing | Usage |
|---|:---:|---|---|
| `dur-press` | 120ms | `ease-standard` | Tap feedback confirmation. |
| `dur-rm` | 150ms | `linear` | Reduced-motion opacity crossfades. |
| `dur-close` | 200ms | `cubic-bezier(0.4, 0, 1, 1)` | Dismissing sheets, menus, dialogs. |
| `dur-move` | 220ms | `cubic-bezier(0.2, 0, 0, 1)` | Downward transitions and collapses. |
| `dur-screen`| 280ms | `cubic-bezier(0.22, 0.9, 0.24, 1)` | Tab switches and screen transitions. |
| `dur-sheet` | 300ms | `cubic-bezier(0.22, 0.9, 0.24, 1)` | Bottom sheets rising from screen bottom. |
| `dur-open` | 320ms | `cubic-bezier(0.22, 0.9, 0.24, 1)` | Expanding mini-player, opening radial nav. |
| `dur-loader-intro` | 800ms | Custom spring | Boot loader blades slide in. |
| `dur-loader-loop` | 2000ms | `linear` | Discovery pulse and breathing loop. |
| `dur-loader-outro` | 500ms | Custom burst | Connection confirmed burst transition. |

---
*Design System Document Complete. Implemented natively in Zinc Cast Android.*
