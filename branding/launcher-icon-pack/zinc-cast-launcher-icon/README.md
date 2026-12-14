# Zinc Cast — Android launcher icon pack

Scope: Android launcher icon only. No changes to the in-app header logo, loading animation, other branding, or project source.
**Recommended variant: `a2_bright_metallic_silver`.** Added after on-device review: on an Android 16 dark drawer, A read as dull grey beside white-tile apps. A2 is the same gradient raised so the tile averages ~16% brighter (relative luminance 0.76 → 0.88), with the darker lower-right edge kept for light drawers. The logo layers are unchanged, so only `drawable/ic_launcher_background.xml`, the legacy PNGs and the Play Store icon differ from A.

## Source handling
- `zinc-cast-icon.svg` is a Canva export: a 2000×2000 RGB PNG plus a second PNG used as a luminance mask.
- Extracted as RGB + (mask luminance → alpha) → `master/zc_logo_extracted_2000.png`. Edges are straight alpha with no black matte fringe, so no cleanup was needed.
- The logo is **only scaled and translated** (premultiplied-alpha Lanczos). Alpha-weighted mean colour: original `127.37/56.62/66.50`, exported `127.38/56.64/66.52`. No recolour, redraw, effects, text or border.

## Geometry (108dp adaptive canvas)
| Item | Value |
|---|---|
| Layer canvas | 108 × 108 dp |
| Masked viewport | 72 × 72 dp |
| Safe zone (never clipped) | 66dp-diameter circle (r = 33dp) |
| Logo placement | Minimum enclosing circle of the opaque pixels, centred, r = **32.5dp** |
| Max opaque radius (measured) | 32.59dp (AA edge), 32.45dp at alpha > 50% |
| Alpha outside the 66dp safe circle | **0** |
| Clipped alpha: circle / squircle / rounded-square | **0 / 0 / 0** |
| Logo bounding box | 52.6 × 49.3dp = 73% × 68% of the visible viewport |

The enclosing-circle centre, bounding-box centre and visual mass centre are within ~0.7% of each other, so the logo is optically centred.

## Android 16 (QPR2+) compatibility
- **User-selectable icon shapes (Pixel launcher):** circle, square, 4-sided cookie, 7-sided cookie and arch. I approximated these from the Material 3 Expressive shape definitions and tested them in `previews/06_android16_pixel_shapes.png`.
  - Clipping is **0 px** for every shape.
  - The cookie shapes dip to about 31.7dp from centre, inside the classic 33dp safe circle, but their troughs don't line up with the Z's corners.
  - The tightest shape is the 7-sided cookie. Clipping would only start if the logo's enclosing radius grew to ~34.7dp, which leaves **2.2dp of headroom** at the current 32.5dp. **Don't raise `LOGO_R_DP` above ~34dp.**
- **Auto-themed icons:** QPR2 colour-filters launcher icons that don't ship a monochrome layer. This pack ships `ic_launcher_monochrome`, so Android uses the clean Z silhouette instead of a filtered version of the gradient logo.
- **Samsung One UI on Android 16:** uses a squircle mask, also covered (`02_mask_matrix.png`, `04_context_squircle.png`).
- **Shape approximations:** the shapes in the preview are reconstructed, not taken from the launcher itself. Confirm on device: Settings → Wallpaper & style → Icons, cycle the shapes, and switch themed icons on.

## Backgrounds
| Variant | Definition (108-unit viewport) |
|---|---|
| A · Soft metallic silver | linear (0,0)→(108,108): `#F4F5F7` 0 · `#DCDFE3` .40 · `#E5E7EA` .56 · `#BDC2CA` 1 |
| B · Light neutral silver | linear (54,0)→(54,108): `#E8EAED` → `#D2D5DA` |
| C · Soft off-white | solid `#F6F5F2` |
| **A2 · Bright metallic silver** | linear (0,0)→(108,108): `#FBFBFC` 0 · `#EEF0F2` .40 · `#F4F5F7` .56 · `#CFD4DA` 1 |

## Contrast (WCAG ratio, visible viewport)
| Variant | Logo vs bg | Navy segments vs bg | Tile edge vs dark drawer `#17171C` | Tile edge vs light drawer `#F5F5F8` |
|---|---|---|---|---|
| Current `#08080C` | 2.94 | 1.38 | **1.12** (disappears) | 18.4 |
| A metallic silver | 5.23 | 11.1 | 13.6 | 1.21 + darker lower-right edge |
| B neutral silver | 5.11 | 10.9 | 13.5 | 1.22 |
| C off-white | 6.23 | 13.3 | 16.4 | **1.00** (disappears) |

## Why A
- **Works on both themes.** The diagonal falloff (lightest top-left, `#BDC2CA` lower-right) gives the tile a defined edge on light drawers and wallpapers, where C's tile disappears. It also contrasts strongly with dark drawers, where the current tile disappears.
- **Logo legibility.** The logo's navy segments get 11:1 against the tile, so the Z's characteristic cuts stay readable even at 36–48px.
- **Brand fit.** Zinc is a metal, and the cool, restrained silver lets the magenta and orange gradient carry the colour. Next to saturated-red and white neighbours it reads as distinct rather than competing.
- **Low risk.** It's a VectorDrawable, so it's resolution-independent, has no banding risk on device, and is about 0.6 KB.
- B is the safe fallback if a flatter tile is preferred. C suits light-only contexts.

## Files
```
android/<variant>/res/                  → drop into android/app/src/main/res/
  mipmap-anydpi-v26/ic_launcher.xml        adaptive icon (bg + fg + monochrome)
  mipmap-anydpi-v26/ic_launcher_round.xml  same content
  drawable/ic_launcher_background.xml      VectorDrawable background (referenced)
  mipmap-{m,h,xh,xxh,xxxh}dpi/
    ic_launcher_foreground.png   108/162/216/324/432 px, RGBA, transparent
    ic_launcher_monochrome.png   108/162/216/324/432 px, white + alpha (API 33+)
    ic_launcher.png              48/72/96/144/192 px legacy (API < 26), rounded square
    ic_launcher_round.png        48/72/96/144/192 px legacy, circle
android/<variant>/background_png/      raster backgrounds per density (not referenced; tooling/design)
master/                                 2048px 108dp masters: foreground, monochrome, 3 backgrounds; extracted logo
playstore/zc_playstore_512_<variant>.png  512×512 RGB, opaque, full-bleed (Play applies its own mask)
previews/                               geometry, mask matrix, light/dark contexts (circle + squircle), themed, Android 16 Pixel shapes
tools/                                  build scripts (reference; paths are absolute to the build workspace)
```
All PNGs are 8-bit sRGB. Foreground and monochrome are RGBA. Legacy, background and Play Store icons are opaque. Density scale is 1 / 1.5 / 2 / 3 / 4.

## Integration (for Claude Code)
1. Copy `android/a2_bright_metallic_silver/res/*` into `android/app/src/main/res/`, overwriting the existing `ic_launcher*` files.
2. **Delete any existing same-name resources with a different extension**, such as `mipmap-*/ic_launcher*.webp` or old `ic_launcher_foreground.xml`. Otherwise AAPT fails with "Duplicate resources".
3. If `values/ic_launcher_background.xml` defines a `<color name="ic_launcher_background">`, it can stay (it's a different resource type) but is now unused, so remove it for hygiene.
4. Manifest should already have `android:icon="@mipmap/ic_launcher"` and `android:roundIcon="@mipmap/ic_launcher_round"`. If those attributes are missing, add them.
5. Don't run `flutter_launcher_icons` (or remove its config), because it would regenerate and overwrite these assets.
6. Verify: Android Studio → `res/mipmap-anydpi-v26/ic_launcher.xml` preview (incl. the icon shape & colour test). On device: Pixel (circle), Samsung One UI (squircle), and Android 13+ with themed icons on.
7. Upload `playstore/zc_playstore_512_a2_bright_metallic_silver.png` as the Play Store listing icon.

Optional: convert the PNGs to lossless WebP (Android Studio → Convert to WebP) to reduce APK size. Delete the PNGs afterwards so the resource names don't collide.

## Tuning
- Logo size: `LOGO_R_DP` in `tools/zc_icon.py` (hard ceiling 33.0). If you want more breathing room, 31.0 makes the logo about 5% smaller.
- Background stops: `BACKGROUNDS` dict. The VectorDrawable and PNGs are generated from the same definition.
