import os, sys, json, shutil
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(__file__))
from zc_icon import *

OUT = "/home/claude/out/zinc-cast-launcher-icon"
shutil.rmtree(OUT, ignore_errors=True)

def save(img, path, **kw):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True, **kw)

ADAPTIVE_XML = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />
</adaptive-icon>
"""

# ---- masters (variant-independent)
fg2048 = render_foreground(2048)
save(Image.open(MASTER), f"{OUT}/master/zc_logo_extracted_2000.png")
save(fg2048, f"{OUT}/master/zc_foreground_108dp_2048.png")
save(monochrome_from(fg2048), f"{OUT}/master/zc_monochrome_108dp_2048.png")
for v in VARIANTS + ["current"]:
    if v == "current":
        continue
    save(render_background(v, 2048).convert("RGB"), f"{OUT}/master/zc_background_{v}_108dp_2048.png")

# ---- per-density foreground / monochrome (shared by all variants)
shared = {}
for d, k in DENSITIES.items():
    px = round(108 * k)
    fg = render_foreground(px)
    shared[d] = (fg, monochrome_from(fg))

for v in VARIANTS:
    res = f"{OUT}/android/{v}/res"
    for d, k in DENSITIES.items():
        fg, mono = shared[d]
        save(fg, f"{res}/mipmap-{d}/ic_launcher_foreground.png")
        save(mono, f"{res}/mipmap-{d}/ic_launcher_monochrome.png")
        # Legacy (API < 26) fallbacks: 48dp, rounded-square and circle.
        lp = round(48 * k)
        vp = composite_viewport(v, base=1024)
        sq, _ = masked_icon(vp, "rounded", lp, shadow=False)
        rd, _ = masked_icon(vp, "circle", lp, shadow=False)
        save(sq, f"{res}/mipmap-{d}/ic_launcher.png")
        save(rd, f"{res}/mipmap-{d}/ic_launcher_round.png")
    os.makedirs(f"{res}/drawable", exist_ok=True)
    with open(f"{res}/drawable/ic_launcher_background.xml", "w") as f:
        f.write(background_vector_xml(v))
    os.makedirs(f"{res}/mipmap-anydpi-v26", exist_ok=True)
    for n in ("ic_launcher.xml", "ic_launcher_round.xml"):
        open(f"{res}/mipmap-anydpi-v26/{n}", "w").write(ADAPTIVE_XML)
    # raster backgrounds as separate assets (not referenced by res; for tooling / design)
    for d, k in DENSITIES.items():
        save(render_background(v, round(108 * k)).convert("RGB"),
             f"{OUT}/android/{v}/background_png/ic_launcher_background_{d}_{round(108*k)}px.png")
    # Play Store 512×512: full-bleed square, Play applies its own corner mask
    ps = composite_viewport(v, base=2048).resize((512, 512), Image.LANCZOS).convert("RGB")
    save(ps, f"{OUT}/playstore/zc_playstore_512_{v}.png")

print("ok")
