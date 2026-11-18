# Zinc Cast brand sources

| File | What it is |
|---|---|
| `source/zinc-cast-icon.svg` | Original master supplied by the owner (Canva export). `viewBox 0 0 1500 1500`; contains a 2000 × 2000 RGB PNG and a 2000 × 2000 luminance mask — no vector paths. RGB + mask → alpha gives the 2000 px transparent master. |
| `source/zinc-cast-icon.png` | Original 1024 × 1024 RGBA raster (fallback). Pixel-identical to the SVG master at that size. |

Shipped derivatives (scale and placement only; nothing redrawn):

- `android/app/src/main/res/mipmap-*/ic_launcher_foreground.png` — mark centred on the 108 dp adaptive canvas, farthest opaque pixel inside 31 dp (safe circle 33 dp).
- `android/app/src/main/res/mipmap-*/ic_launcher_monochrome.png` — same placement, alpha only (Android 13 themed icons).
- `android/app/src/main/res/drawable-nodpi/zinc_mark.png` — 240 px square, used for the 30 dp header mark.
- Background: `@color/ic_launcher_background` = brand ink `#08080C`.

The boot loader (`assets/lottie/zinc-cast-loader.json`) is the approved vector trace of the same mark.
