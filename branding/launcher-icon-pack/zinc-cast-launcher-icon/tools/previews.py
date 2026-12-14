import os, sys, math
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter
sys.path.insert(0, os.path.dirname(__file__))
from zc_icon import *

OUT = "/home/claude/out/zinc-cast-launcher-icon/previews"
os.makedirs(OUT, exist_ok=True)
FONT = "/usr/share/fonts/opentype/inter/Inter-{}.otf"
def font(sz, w="Medium"):
    return ImageFont.truetype(FONT.format(w), sz)

ROWS = ["current"] + VARIANTS
DARK_SURF, LIGHT_SURF = (23, 23, 28), (245, 245, 248)

# ------------------------------------------------ neutral stand-in neighbour icons
# Generic placeholders matching the colour weight of popular neighbours
# (white tile + red glyph, saturated red tiles). No third-party marks reproduced.
def neighbour(kind, base=512):
    im = Image.new("RGBA", (base, base))
    d = ImageDraw.Draw(im)
    c = base / 2
    if kind == "video":
        im.paste((255, 255, 255, 255), (0, 0, base, base))
        r = base * 0.22
        d.polygon([(c, c - r), (c + r, c), (c, c + r), (c - r, c)], fill=(235, 30, 35))
    elif kind == "music":
        im.paste((226, 28, 33, 255), (0, 0, base, base))
        for i, h in enumerate([0.22, 0.36, 0.28]):
            x = c + (i - 1) * base * 0.13
            d.rounded_rectangle([x - base * 0.04, c - base * h, x + base * 0.04, c + base * h], radius=base * 0.04, fill="white")
    elif kind == "food":
        im.paste((226, 55, 68, 255), (0, 0, base, base))
        for dx in (-1, 0, 1):
            d.ellipse([c + dx * base * 0.15 - base * 0.05, c - base * 0.05, c + dx * base * 0.15 + base * 0.05, c + base * 0.05], fill="white")
    elif kind == "files":
        im.paste((37, 99, 235, 255), (0, 0, base, base))
        d.rounded_rectangle([c - base * 0.2, c - base * 0.14, c + base * 0.2, c + base * 0.16], radius=base * 0.04, fill="white")
        d.rounded_rectangle([c - base * 0.2, c - base * 0.2, c - base * 0.02, c - base * 0.1], radius=base * 0.03, fill="white")
    return im

def neighbour_mono(kind, bgc, fgc, base=512):
    src = neighbour(kind, base)
    arr = np.array(src.convert("RGB")).astype(int)
    tile = arr[2, 2]
    glyph = (np.abs(arr - tile).sum(-1) > 60).astype(np.uint8) * 255
    out = Image.new("RGBA", (base, base), bgc)
    t = Image.new("RGBA", (base, base), fgc); t.putalpha(Image.fromarray(glyph, "L"))
    out.alpha_composite(t)
    return out

NEIGH = [("video", "Video"), ("music", "Music"), ("food", "Food"), ("files", "Files")]

# ------------------------------------------------ wallpapers
def wallpaper(w, h, dark):
    rng = np.random.default_rng(7 if dark else 11)
    base = np.array([14, 16, 32] if dark else [236, 238, 244], float)
    blobs = ([(59, 42, 107), (30, 58, 95), (90, 33, 72), (20, 70, 80)] if dark else
             [(247, 217, 201), (207, 224, 245), (230, 216, 242), (214, 238, 226)])
    Y, X = np.mgrid[0:h, 0:w].astype(float)
    img = np.broadcast_to(base, (h, w, 3)).copy()
    for i, col in enumerate(blobs):
        cx, cy = rng.uniform(0.1, 0.9) * w, rng.uniform(0.1, 0.9) * h
        s = rng.uniform(0.25, 0.45) * max(w, h)
        a = np.exp(-(((X - cx) ** 2 + (Y - cy) ** 2) / (2 * s * s)))[..., None] * 0.85
        img = img * (1 - a) + np.array(col) * a
    return Image.fromarray(img.clip(0, 255).astype(np.uint8), "RGB").convert("RGBA")

# ------------------------------------------------ 1. safe-zone diagnostic
def diag():
    S = 900; W = S * 2 + 120
    im = Image.new("RGBA", (W, S + 170), (18, 18, 22, 255))
    d = ImageDraw.Draw(im)
    d.text((40, 30), "Adaptive icon geometry · 108dp layer", font=font(34, "SemiBold"), fill=(235, 235, 240))
    d.text((40, 76), "dashed = 72dp masked viewport · green = 66dp safe zone · orange = logo enclosing circle "
           f"(r = {LOGO_R_DP}dp, 0.5dp inside safe zone)", font=font(20), fill=(170, 170, 180))
    px_dp = S / CANVAS_DP
    for col, (title, layer) in enumerate([
            ("Foreground + background A (full 108dp bleed)", "full"),
            ("Monochrome layer (Android 13+ themed)", "mono")]):
        x0 = 40 + col * (S + 40); y0 = 130
        fg = render_foreground(S)
        if layer == "full":
            tile = render_background("a_metallic_silver", S); tile.alpha_composite(fg)
        else:
            tile = Image.new("RGBA", (S, S), (40, 40, 48, 255))
            tile.alpha_composite(monochrome_from(fg))
        # dim area outside the 72dp viewport
        dim = Image.new("RGBA", (S, S), (0, 0, 0, 120))
        hole = Image.new("L", (S, S), 255)
        ImageDraw.Draw(hole).rectangle([18 * px_dp, 18 * px_dp, 90 * px_dp, 90 * px_dp], fill=0)
        dim.putalpha(Image.fromarray((np.array(hole) * 120 / 255).astype(np.uint8)))
        tile.alpha_composite(dim)
        td = ImageDraw.Draw(tile)
        c = S / 2
        # 72dp viewport circle (dashed)
        R = 36 * px_dp
        for a0 in range(0, 360, 6):
            td.arc([c - R, c - R, c + R, c + R], a0, a0 + 3, fill=(255, 255, 255, 200), width=2)
        td.ellipse([c - 33 * px_dp, c - 33 * px_dp, c + 33 * px_dp, c + 33 * px_dp], outline=(40, 210, 120, 255), width=3)
        td.ellipse([c - LOGO_R_DP * px_dp, c - LOGO_R_DP * px_dp, c + LOGO_R_DP * px_dp, c + LOGO_R_DP * px_dp], outline=(255, 140, 40, 255), width=2)
        td.rectangle([18 * px_dp, 18 * px_dp, 90 * px_dp, 90 * px_dp], outline=(255, 255, 255, 90), width=1)
        im.alpha_composite(tile, (int(x0), y0))
        d.text((x0, y0 + S + 10), title, font=font(22), fill=(200, 200, 208))
    im.convert("RGB").save(f"{OUT}/01_safe_zone_geometry.png", optimize=True)

# ------------------------------------------------ 2. mask matrix
def matrix():
    cell = 200; lab = 330; ic = 150
    cols = [("circle", "dark"), ("circle", "light"), ("squircle", "dark"), ("squircle", "light"),
            ("rounded", "dark"), ("rounded", "light")]
    W = lab + cell * len(cols) + 2 * cell + 40
    H = 150 + cell * len(ROWS) + 30
    im = Image.new("RGBA", (W, H), (12, 12, 15, 255))
    d = ImageDraw.Draw(im)
    d.text((30, 26), "Launcher masks × backgrounds", font=font(34, "SemiBold"), fill=(235, 235, 240))
    heads = ["Circle", "Circle", "Squircle", "Squircle", "Rounded sq.", "Rounded sq.", "48 px (mdpi)", "36 px"]
    for i, hname in enumerate(heads):
        d.text((lab + i * cell + cell / 2, 100), hname, font=font(20), fill=(170, 170, 180), anchor="mm")
    for r, key in enumerate(ROWS):
        y = 140 + r * cell
        d.text((30, y + cell / 2), BACKGROUNDS[key]["label"], font=font(24, "Medium"), fill=(230, 230, 236), anchor="lm")
        vp = composite_viewport(key)
        for i, (shape, surf) in enumerate(cols):
            x = lab + i * cell
            col = DARK_SURF if surf == "dark" else LIGHT_SURF
            d.rectangle([x, y, x + cell - 1, y + cell - 1], fill=col)
            icon, pad = masked_icon(vp, shape, ic)
            im.alpha_composite(icon, (int(x + (cell - ic) / 2 - pad), int(y + (cell - ic) / 2 - pad)))
        # actual small sizes, 1:1 pixels, on split surfaces
        for j, sz in enumerate((48, 36)):
            x = lab + (len(cols) + j) * cell
            d.rectangle([x, y, x + cell - 1, y + cell / 2 - 1], fill=DARK_SURF)
            d.rectangle([x, y + cell / 2, x + cell - 1, y + cell - 1], fill=LIGHT_SURF)
            for k in range(2):
                icon, pad = masked_icon(vp, "circle", sz)
                im.alpha_composite(icon, (int(x + (cell - sz) / 2 - pad), int(y + k * cell / 2 + (cell / 2 - sz) / 2 - pad)))
    im.convert("RGB").save(f"{OUT}/02_mask_matrix.png", optimize=True)

# ------------------------------------------------ 3. context panels
def context(shape, fname):
    PW, PH = 1000, 980
    ic = 120; step = 150; gutter = 250
    panels = [("Home · dark wallpaper", "wall", True), ("Home · light wallpaper", "wall", False),
              ("App drawer · dark", "drawer", True), ("App drawer · light", "drawer", False)]
    sheet = Image.new("RGBA", (PW * 2 + 30, PH * 2 + 120), (10, 10, 12, 255))
    sd = ImageDraw.Draw(sheet)
    sd.text((24, 30), f"In context · {shape} mask · neighbours are neutral stand-ins at real-world colour weight "
            "(white tile + red glyph, saturated reds, blue)", font=font(24, "Medium"), fill=(220, 220, 228))
    for p, (title, kind, dark) in enumerate(panels):
        if kind == "wall":
            bg = wallpaper(PW, PH, dark)
        else:
            bg = Image.new("RGBA", (PW, PH), DARK_SURF if dark else LIGHT_SURF)
        d = ImageDraw.Draw(bg)
        tc = (236, 236, 242) if dark else (28, 28, 32)
        sc = (190, 190, 200) if dark else (90, 90, 100)
        d.text((40, 34), title, font=font(30, "SemiBold"), fill=tc)
        for r, key in enumerate(ROWS):
            y = 120 + r * 210
            l1, l2 = BACKGROUNDS[key]["label"].split(" · ")
            d.text((40, y + ic / 2 - 16), l1, font=font(26, "SemiBold"), fill=tc, anchor="lm")
            d.text((40, y + ic / 2 + 16), l2, font=font(20), fill=sc, anchor="lm")
            apps = [("zinc", "Zinc Cast")] + NEIGH
            for i, (k, name) in enumerate(apps):
                x = gutter + i * step
                vp = composite_viewport(key) if k == "zinc" else neighbour(k)
                icon, pad = masked_icon(vp, shape, ic)
                bg.alpha_composite(icon, (int(x - pad), int(y - pad)))
                fw = "SemiBold" if k == "zinc" else "Regular"
                d.text((x + ic / 2, y + ic + 26), name, font=font(21, fw), fill=tc, anchor="mm")
        sheet.alpha_composite(bg, (10 + (p % 2) * (PW + 10), 90 + (p // 2) * (PH + 10)))
    sheet.convert("RGB").save(f"{OUT}/{fname}", optimize=True)

# ------------------------------------------------ 4. themed icons
THEMES = {  # Material You–style tonal pairs (approximate Pixel rendering)
    "light": dict(bg=(220, 228, 250, 255), fg=(26, 35, 66, 255), wall=False),
    "dark": dict(bg=(36, 40, 54, 255), fg=(206, 220, 255, 255), wall=True),
}
def themed():
    PW, PH = 1000, 560; ic = 136; step = 180
    sheet = Image.new("RGBA", (PW * 2 + 30, PH + 110 + 40 + 432 + 50), (10, 10, 12, 255))
    sd = ImageDraw.Draw(sheet)
    sd.text((24, 30), "Android 13+ themed icons · monochrome silhouette tinted by the system", font=font(28, "SemiBold"), fill=(230, 230, 236))
    for p, (tname, t) in enumerate(THEMES.items()):
        bg = wallpaper(PW, PH, t["wall"])
        d = ImageDraw.Draw(bg)
        tc = (236, 236, 242) if t["wall"] else (28, 28, 32)
        d.text((40, 34), f"Themed icons · {tname} theme", font=font(28, "SemiBold"), fill=tc)
        for row, shape in enumerate(["circle", "squircle"]):
            y = 110 + row * 220
            apps = [("zinc", "Zinc Cast")] + NEIGH
            for i, (k, name) in enumerate(apps):
                x = 60 + i * step
                vp = (composite_viewport("current", mono=(t["bg"], t["fg"])) if k == "zinc"
                      else neighbour_mono(k, t["bg"], t["fg"]))
                icon, pad = masked_icon(vp, shape, ic)
                bg.alpha_composite(icon, (int(x - pad), int(y - pad)))
                d.text((x + ic / 2, y + ic + 26), name, font=font(21, "SemiBold" if k == "zinc" else "Regular"), fill=tc, anchor="mm")
        sheet.alpha_composite(bg, (10 + p * (PW + 10), 90))
    # raw monochrome layer strip at actual densities
    y = PH + 110
    sd.text((24, y), "Raw monochrome layer (white + alpha) per density:", font=font(22), fill=(190, 190, 200))
    x = 24
    for dname, k in DENSITIES.items():
        m = monochrome_from(render_foreground(round(108 * k)))
        tile = Image.new("RGBA", m.size, (60, 60, 72, 255)); tile.alpha_composite(m)
        sheet.alpha_composite(tile, (x, y + 40)); sd.text((x, y + 40 + m.height + 4), f"{dname} {m.width}px", font=font(16), fill=(160, 160, 170))
        x += m.width + 30
    sheet.convert("RGB").save(f"{OUT}/05_themed_monochrome.png", optimize=True)

if __name__ == "__main__":
    diag(); matrix()
    context("circle", "03_context_circle.png")
    context("squircle", "04_context_squircle.png")
    themed()
    print("ok")


# ------------------------------------------------ 6. Android 16 QPR2 Pixel shapes
def android16():
    from a16_shapes import shape_mask
    shapes = [("circle", "Circle"), ("rounded", "Square"), ("cookie4", "4-sided cookie"),
              ("cookie7", "7-sided cookie"), ("arch", "Arch")]
    def masked(vp, shape, size):
        ic = vp.resize((size, size), Image.LANCZOS)
        m = mask_array(shape, size) if shape in ("circle", "rounded") else shape_mask(shape, size)
        ic.putalpha(Image.fromarray((m * 255).round().astype(np.uint8), "L"))
        pad = size // 10
        out = Image.new("RGBA", (size + 2 * pad, size + 2 * pad), (0, 0, 0, 0))
        sa = Image.new("L", out.size, 0)
        sa.paste(Image.fromarray((m * 255 * 0.28).astype(np.uint8), "L"), (pad, pad + max(1, size // 60)))
        sh = Image.new("RGBA", out.size, (0, 0, 0, 255)); sh.putalpha(sa.filter(ImageFilter.GaussianBlur(size / 45)))
        out.alpha_composite(sh); out.alpha_composite(ic, (pad, pad))
        return out, pad
    cell, ic, lab = 190, 140, 330
    rows = [(k, BACKGROUNDS[k]["label"], None) for k in ROWS] + [
        ("current", "Themed · light", (THEMES["light"]["bg"], THEMES["light"]["fg"])),
        ("current", "Themed · dark", (THEMES["dark"]["bg"], THEMES["dark"]["fg"]))]
    W = lab + cell * len(shapes) * 2 + 30
    H = 170 + cell * len(rows) + 20
    im = Image.new("RGBA", (W, H), (12, 12, 15, 255)); d = ImageDraw.Draw(im)
    d.text((30, 24), "Android 16 QPR2 · Pixel launcher icon shapes (approximated from Material 3 Expressive shapes)",
           font=font(30, "SemiBold"), fill=(235, 235, 240))
    d.text((30, 66), "Left of each pair: dark surface · right: light surface. Measured clipping: 0 px for every shape; "
           "tightest headroom 2.2dp (7-sided cookie).", font=font(20), fill=(170, 170, 180))
    for s, (sk, sname) in enumerate(shapes):
        d.text((lab + s * 2 * cell + cell, 128), sname, font=font(21), fill=(190, 190, 200), anchor="mm")
    for r, (key, label, mono) in enumerate(rows):
        y = 160 + r * cell
        d.text((30, y + cell / 2), label, font=font(23), fill=(230, 230, 236), anchor="lm")
        vp = composite_viewport(key, mono=mono)
        for s, (sk, _) in enumerate(shapes):
            for k, surf in enumerate((DARK_SURF, LIGHT_SURF)):
                x = lab + (2 * s + k) * cell
                d.rectangle([x, y, x + cell - 1, y + cell - 1], fill=surf)
                icon, pad = masked(vp, sk, ic)
                im.alpha_composite(icon, (int(x + (cell - ic) / 2 - pad), int(y + (cell - ic) / 2 - pad)))
    im.convert("RGB").save(f"{OUT}/06_android16_pixel_shapes.png", optimize=True)
