"""Zinc Cast launcher icon pipeline — shared geometry, layers and rendering helpers.

The logo artwork is only ever scaled + translated (premultiplied Lanczos resampling).
No colour, shape or effect changes are applied to it.
"""
import json, math
import numpy as np
from PIL import Image, ImageFilter

WORK = "/home/claude/work"
MASTER = f"{WORK}/master_rgba.png"          # extracted 2000x2000 RGBA (RGB layer + luminance mask)
GEOM = json.load(open(f"{WORK}/geom.json"))  # minimum enclosing circle of opaque pixels

CANVAS_DP = 108.0     # adaptive layer size
VIEWPORT_DP = 72.0    # visible masked area
SAFE_R_DP = 33.0      # 66dp safe circle — never clipped by any OEM mask
LOGO_R_DP = 32.5      # chosen radius of the logo's enclosing circle (0.5dp AA margin)

DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}

# ---------------------------------------------------------------- backgrounds
# Defined in 108x108 viewport units so raster PNG and VectorDrawable match exactly.
BACKGROUNDS = {
    "current": dict(label="Current · #08080C", kind="solid", color="#08080C"),
    "a_metallic_silver": dict(
        label="A · Soft metallic silver", kind="linear",
        start=(0, 0), end=(108, 108),
        stops=[(0.00, "#F4F5F7"), (0.40, "#DCDFE3"), (0.56, "#E5E7EA"), (1.00, "#BDC2CA")]),
    "b_neutral_silver": dict(
        label="B · Light neutral silver", kind="linear",
        start=(54, 0), end=(54, 108),
        stops=[(0.00, "#E8EAED"), (1.00, "#D2D5DA")]),
    "c_off_white": dict(label="C · Soft off-white", kind="solid", color="#F6F5F2"),
}
VARIANTS = ["a_metallic_silver", "b_neutral_silver", "c_off_white"]


def hex_rgb(h):
    h = h.lstrip("#")
    return np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], float)


def render_background(key, px):
    spec = BACKGROUNDS[key]
    if spec["kind"] == "solid":
        arr = np.broadcast_to(hex_rgb(spec["color"]), (px, px, 3)).copy()
    else:
        u = (np.arange(px) + 0.5) * CANVAS_DP / px
        X, Y = np.meshgrid(u, u)
        (x0, y0), (x1, y1) = spec["start"], spec["end"]
        dx, dy = x1 - x0, y1 - y0
        t = np.clip(((X - x0) * dx + (Y - y0) * dy) / (dx * dx + dy * dy), 0, 1)
        offs = np.array([s[0] for s in spec["stops"]])
        cols = np.stack([hex_rgb(s[1]) for s in spec["stops"]])
        arr = np.stack([np.interp(t, offs, cols[:, c]) for c in range(3)], -1)
    return Image.fromarray(np.round(arr).astype(np.uint8), "RGB").convert("RGBA")


def background_vector_xml(key):
    spec = BACKGROUNDS[key]
    head = ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<!-- Zinc Cast launcher background: {} -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '{}    android:width="108dp"\n    android:height="108dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n')
    if spec["kind"] == "solid":
        return (head.format(spec["label"], "") +
                f'    <path\n        android:fillColor="#FF{spec["color"][1:].upper()}"\n'
                '        android:pathData="M0,0h108v108h-108z" />\n</vector>\n')
    (x0, y0), (x1, y1) = spec["start"], spec["end"]
    items = "\n".join(f'                <item android:offset="{o:.2f}" android:color="#FF{c[1:].upper()}" />'
                      for o, c in spec["stops"])
    return (head.format(spec["label"], '    xmlns:aapt="http://schemas.android.com/aapt"\n') +
            '    <path android:pathData="M0,0h108v108h-108z">\n'
            '        <aapt:attr name="android:fillColor">\n'
            f'            <gradient\n                android:type="linear"\n'
            f'                android:startX="{x0}" android:startY="{y0}"\n'
            f'                android:endX="{x1}" android:endY="{y1}">\n'
            f'{items}\n            </gradient>\n        </aapt:attr>\n    </path>\n</vector>\n')


# ---------------------------------------------------------------- foreground
_master = None


def _padded_master():
    global _master
    if _master is None:
        m = Image.open(MASTER).convert("RGBA")
        pad = 1200
        big = Image.new("RGBA", (m.width + 2 * pad, m.height + 2 * pad), (0, 0, 0, 0))
        big.paste(m, (pad, pad))
        _master = (big.convert("RGBa"), pad)   # premultiplied for correct edge filtering
    return _master


def render_foreground(px, logo_r_dp=LOGO_R_DP):
    """108dp foreground layer at px×px: logo's enclosing circle centred, radius logo_r_dp."""
    big, pad = _padded_master()
    cx, cy = GEOM["mec_center"]
    r = GEOM["mec_radius"]
    half_src = (CANVAS_DP / 2) * r / logo_r_dp          # source px covering half the canvas
    box = (cx + pad - half_src, cy + pad - half_src, cx + pad + half_src, cy + pad + half_src)
    out = big.resize((px, px), Image.LANCZOS, box=box).convert("RGBA")
    a = np.array(out)
    a[a[..., 3] == 0] = 0                                 # clean RGB under fully transparent px
    return Image.fromarray(a, "RGBA")


def monochrome_from(fg):
    """Silhouette: white with the foreground's exact alpha (system tints it)."""
    a = np.array(fg)[..., 3]
    out = np.zeros((*a.shape, 4), np.uint8)
    out[..., :3] = 255
    out[..., 3] = a
    out[a == 0] = 0
    return Image.fromarray(out, "RGBA")


# ---------------------------------------------------------------- masks
def mask_array(shape, px, ss=4):
    """Launcher mask over the 72dp viewport, px×px, antialiased by supersampling."""
    n = px * ss
    u = (np.arange(n) + 0.5) / n * 2 - 1                # -1..1 across the viewport
    X, Y = np.meshgrid(u, u)
    if shape == "circle":
        m = X * X + Y * Y <= 1
    elif shape == "squircle":
        e = 4.5
        m = np.abs(X) ** e + np.abs(Y) ** e <= 1
    elif shape == "rounded":
        rr = 0.36                                       # ~13dp radius on 72dp, Pixel-style rounded square
        qx, qy = np.maximum(np.abs(X) - (1 - rr), 0), np.maximum(np.abs(Y) - (1 - rr), 0)
        m = qx * qx + qy * qy <= rr * rr
    elif shape == "square":
        m = np.ones_like(X, bool)
    else:
        raise ValueError(shape)
    m = m.astype(np.float32).reshape(px, ss, px, ss).mean((1, 3))
    return m


def viewport_crop(img):
    w = img.width
    inset = round(w * (CANVAS_DP - VIEWPORT_DP) / 2 / CANVAS_DP)
    return img.crop((inset, inset, w - inset, w - inset))


_cache = {}


def composite_viewport(bg_key, base=1024, mono=None):
    """Full-colour (or themed) icon, 72dp viewport rendered at base px, square, opaque."""
    key = (bg_key, base, mono)
    if key in _cache:
        return _cache[key]
    canvas = round(base * CANVAS_DP / VIEWPORT_DP)
    fg = render_foreground(canvas)
    if mono:
        bgc, fgc = mono
        bg = Image.new("RGBA", (canvas, canvas), bgc)
        tint = Image.new("RGBA", (canvas, canvas), fgc)
        tint.putalpha(monochrome_from(fg).getchannel("A"))
        bg.alpha_composite(tint)
    else:
        bg = render_background(bg_key, canvas)
        bg.alpha_composite(fg)
    out = viewport_crop(bg).resize((base, base), Image.LANCZOS)
    _cache[key] = out
    return out


def masked_icon(src_viewport, shape, size, shadow=True):
    """Apply launcher mask at display size; optional subtle launcher drop shadow."""
    ic = src_viewport.resize((size, size), Image.LANCZOS)
    m = mask_array(shape, size)
    a = (m * 255).round().astype(np.uint8)
    ic.putalpha(Image.fromarray(a, "L"))
    if not shadow:
        return ic, 0
    pad = max(4, size // 10)
    out = Image.new("RGBA", (size + 2 * pad, size + 2 * pad), (0, 0, 0, 0))
    sh = Image.new("RGBA", out.size, (0, 0, 0, 0))
    sa = Image.new("L", out.size, 0)
    sa.paste(Image.fromarray((m * 255 * 0.28).astype(np.uint8), "L"), (pad, pad + max(1, size // 60)))
    sa = sa.filter(ImageFilter.GaussianBlur(max(1, size / 45)))
    sh.putalpha(sa)
    out.alpha_composite(sh)
    out.alpha_composite(ic, (pad, pad))
    return out, pad
