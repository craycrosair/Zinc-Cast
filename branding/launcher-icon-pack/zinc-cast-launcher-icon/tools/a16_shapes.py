"""Approximate Android 16 QPR2 Pixel icon shapes (Material 3 Expressive MaterialShapes)
using the RoundedPolygon fillet model, then measure clipping of the Zinc Cast foreground.

Approximation notes:
- cookie4: exact control points from MaterialShapes (1.237,1.236 r.258 / 0.5,0.918 r.233, reps 4).
- cookie7: star(7, innerRadius .75, rounding .5) rotated -90deg (MaterialShapes definition, from memory).
- arch:   square, per-vertex rounding [1,1,.2,.2] rotated -135deg (MaterialShapes definition, from memory).
- Fillets are true circular arcs (smoothing 0); cuts are scaled down when they overrun an edge.
- Shape is normalised to its bounding box and mapped onto the 72dp viewport (as a circle mask is).
"""
import math, os, sys
import numpy as np
from PIL import Image, ImageDraw
sys.path.insert(0, os.path.dirname(__file__))


def rounded_outline(verts, radii, n_arc=48):
    V = [np.array(v, float) for v in verts]
    n = len(V)
    info = []
    for i in range(n):
        P, C, N = V[i - 1], V[i], V[(i + 1) % n]
        u1 = (P - C) / np.linalg.norm(P - C)
        u2 = (N - C) / np.linalg.norm(N - C)
        th = math.acos(np.clip(u1 @ u2, -1, 1))
        d = radii[i] / math.tan(th / 2) if radii[i] > 0 else 0.0
        info.append([u1, u2, th, d])
    # scale cuts that overrun an edge
    for i in range(n):
        j = (i + 1) % n
        L = np.linalg.norm(V[j] - V[i])
        s = info[i][3] + info[j][3]
        if s > L:
            k = L / s
            info[i].append(k); info[j].append(k)
    pts = []
    for i in range(n):
        u1, u2, th, d, *ks = info[i]
        d = d * (min(ks) if ks else 1.0)
        C = V[i]
        if d <= 1e-9:
            pts.append(C); continue
        r = d * math.tan(th / 2)
        bis = (u1 + u2); bis /= np.linalg.norm(bis)
        ctr = C + bis * (r / math.sin(th / 2))
        T1, T2 = C + u1 * d, C + u2 * d
        a1 = math.atan2(*(T1 - ctr)[::-1]); a2 = math.atan2(*(T2 - ctr)[::-1])
        da = (a2 - a1 + math.pi) % (2 * math.pi) - math.pi      # shorter arc
        for t in np.linspace(0, 1, n_arc):
            a = a1 + da * t
            pts.append(ctr + r * np.array([math.cos(a), math.sin(a)]))
    return np.array(pts)


def rot(pts, deg, c=(0, 0)):
    a = math.radians(deg); c = np.array(c)
    R = np.array([[math.cos(a), -math.sin(a)], [math.sin(a), math.cos(a)]])
    return (pts - c) @ R.T + c


def shape_outline(name):
    if name == "cookie4":
        base = [((1.237, 1.236), .258), ((0.5, 0.918), .233)]
        verts, radii = [], []
        for k in range(4):
            for p, r in base:
                verts.append(tuple(rot(np.array([p]), 90 * k, (0.5, 0.5))[0])); radii.append(r)
        out = rounded_outline(verts, radii)
    elif name == "cookie7":
        verts, radii = [], []
        for k in range(14):
            a = math.pi * k / 7
            rr = 1.0 if k % 2 == 0 else 0.75
            verts.append((rr * math.cos(a), rr * math.sin(a))); radii.append(0.5)
        out = rot(rounded_outline(verts, radii), -90)
    elif name == "arch":
        verts = [(math.cos(math.pi / 2 * k), math.sin(math.pi / 2 * k)) for k in range(4)]
        out = rot(rounded_outline(verts, [1.0, 1.0, 0.2, 0.2]), -135)
    else:
        raise ValueError(name)
    lo, hi = out.min(0), out.max(0)
    s = (hi - lo).max()
    return (out - (lo + hi) / 2) / s * 2          # fit into [-1,1], centred


def shape_mask(name, px, ss=3):
    o = shape_outline(name)
    n = px * ss
    im = Image.new("L", (n, n), 0)
    ImageDraw.Draw(im).polygon([tuple((p + 1) / 2 * n) for p in o], fill=255)
    return np.array(im.resize((px, px), Image.BOX)).astype(np.float32) / 255


def min_reach_dp(name):
    o = shape_outline(name)
    # densify and take min distance from centre to the boundary
    return float(np.hypot(o[:, 0], o[:, 1]).min() * 36.0)
