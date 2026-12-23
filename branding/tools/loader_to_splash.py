#!/usr/bin/env python3
"""Turns the start of the approved loading animation (Lottie) into Android drawables, so that the
system's own start window can show the loading animation from its first moment.

  branding/tools/loader_to_splash.py            writes both drawables
  branding/tools/loader_to_splash.py --check    fails if they differ from the animation

- drawable/splash_loader.xml: frames FIRST to CALM as an animated vector (Android 12+ start window).
- drawable/loader_mark.xml:       the finished mark, frame CALM (Android 11 and older, reduced motion).

Only what the first 49 frames use is supported; anything else stops the script instead of being
left out. BootLoaderView goes on from the frame the start window has reached.
"""
import json
import pathlib
import sys

RES = pathlib.Path(__file__).resolve().parents[2] / "android/app/src/main"
LOTTIE = RES / "assets/lottie/zinc-cast-loader.json"
# The mark fades in from nothing during the first frames; it starts where it can already be seen.
# Same number as BootLoaderView.FIRST_FRAME.
FIRST, CALM = 4, 48
FPS = 60
# The app shows the 600-unit animation at 240 dp. Android draws a start icon at 288 dp and lets a
# circle of 192 dp in its middle be seen, so 288 dp are 720 units with the animation in the middle.
SPLASH_UNITS, SPLASH_DP, MARGIN = 720, 288, 60


def n(x):
    s = f"{x:.4f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def first(x):
    return x[0] if isinstance(x, list) else x


def split_ease(o, i, at):
    """The part of the cubic ease (0,0) o i (1,1) after time [at], stretched to 0..1 again, and its value there."""
    lo, hi = 0.0, 1.0
    for _ in range(60):
        s = (lo + hi) / 2
        x = 3 * (1 - s) ** 2 * s * o[0] + 3 * (1 - s) * s * s * i[0] + s ** 3
        lo, hi = (s, hi) if x < at else (lo, s)
    mix = lambda a, b: (a[0] + (b[0] - a[0]) * s, a[1] + (b[1] - a[1]) * s)
    p01, p12, p23 = mix((0, 0), o), mix(o, i), mix(i, (1, 1))
    p012, p123 = mix(p01, p12), mix(p12, p23)
    at_x, at_y = mix(p012, p123)
    norm = lambda p: ((p[0] - at_x) / (1 - at_x), (p[1] - at_y) / (1 - at_y) if at_y < 1 else 1)
    return at_y, norm(p123), norm(p23)


class Track:
    """One animated number: its value at FIRST and at CALM, and the moves between them."""

    def __init__(self, prop, index=0, scale=1.0, plus=0.0):
        value = lambda s: (s[index] if isinstance(s, list) else s) * scale + plus
        self.moves = []
        if not prop["a"]:
            self.start = self.end = value(prop["k"])
            return
        keys = prop["k"]
        self.start = None
        now = value(keys[0]["s"])
        for a, b in zip(keys, keys[1:]):
            if a["t"] >= CALM:
                break
            va, vb = value(a["s"]), value(b["s"])
            now = va
            if a.get("h") or b["t"] <= a["t"]:
                if self.start is None and b["t"] > FIRST:
                    self.start = va
                if self.moves and abs(self.moves[-1][3] - va) > 1e-6 and a["t"] > FIRST:
                    raise SystemExit("a jump between two held values is not supported")
                continue
            o = (first(a["o"]["x"]), first(a["o"]["y"]))
            i = (first(a["i"]["x"]), first(a["i"]["y"]))
            begin = a["t"]
            if b["t"] <= FIRST:
                now = vb
                continue
            if begin < FIRST:
                part, o, i = split_ease(o, i, (FIRST - begin) / (b["t"] - begin))
                va += (vb - va) * part
                begin = FIRST
            if self.start is None:
                self.start = va
            if abs(va - vb) > 1e-6:
                self.moves.append((begin, b["t"], va, vb, o, i))
            now = vb
        if self.start is None:
            self.start = now
        self.end = self.moves[-1][3] if self.moves else self.start


def path_data(shape):
    v, i, o = shape["v"], shape["i"], shape["o"]
    pairs = list(zip(range(len(v)), range(1, len(v))))
    if shape["c"]:
        pairs.append((len(v) - 1, 0))
    out = [f"M{n(v[0][0])},{n(v[0][1])}"]
    for a, b in pairs:
        c1 = (v[a][0] + o[a][0], v[a][1] + o[a][1])
        c2 = (v[b][0] + i[b][0], v[b][1] + i[b][1])
        out.append(f"C{n(c1[0])},{n(c1[1])} {n(c2[0])},{n(c2[1])} {n(v[b][0])},{n(v[b][1])}")
    return "".join(out) + ("Z" if shape["c"] else "")


def ellipse_data(el):
    r = el["s"]["k"][0] / 2
    x, y = el["p"]["k"]
    return f"M{n(x - r)},{n(y)}A{n(r)},{n(r)} 0 1,1 {n(x + r)},{n(y)}A{n(r)},{n(r)} 0 1,1 {n(x - r)},{n(y)}Z"


def argb(rgb, alpha=1.0):
    return "#" + "".join(f"{round(c * 255):02X}" for c in (alpha, *rgb[:3]))


def gradient(g):
    count, k = g["g"]["p"], g["g"]["k"]["k"]
    start = g["s"]["k"]
    end = [Track(g["e"], axis).start for axis in (0, 1)] if g["e"]["a"] else g["e"]["k"]
    stops = []
    for j in range(count):
        offset, *rgb = k[j * 4:j * 4 + 4]
        a_offset, alpha = k[count * 4 + j * 2:count * 4 + j * 2 + 2]
        assert abs(offset - a_offset) < 1e-6
        stops.append(f'<item android:offset="{n(offset)}" android:color="{argb(rgb, alpha)}"/>')
    if g["t"] == 1:
        kind = (f'android:type="linear" android:startX="{n(start[0])}" android:startY="{n(start[1])}" '
                f'android:endX="{n(end[0])}" android:endY="{n(end[1])}"')
    else:
        radius = ((end[0] - start[0]) ** 2 + (end[1] - start[1]) ** 2) ** 0.5
        kind = (f'android:type="radial" android:centerX="{n(start[0])}" android:centerY="{n(start[1])}" '
                f'android:gradientRadius="{n(radius)}"')
    return f'<aapt:attr name="android:fillColor"><gradient {kind}>{"".join(stops)}</gradient></aapt:attr>'


class Drawing:
    def __init__(self, calm):
        self.calm, self.lines, self.moves, self.names, self.depth = calm, [], {}, 0, 2

    def attrs(self, tracks):
        """Attributes for the numbers in {attribute: Track}, with a name when one of them moves."""
        out, moving = [], {}
        for attr, t in tracks.items():
            value = t.end if self.calm else t.start
            default = {"scaleX": 1, "scaleY": 1, "fillAlpha": 1, "trimPathEnd": 1}.get(attr, 0)
            if abs(value - default) > 1e-6 or attr == "strokeWidth":
                out.append(f'android:{attr}="{n(value)}"')
            if t.moves and not self.calm:
                moving[attr] = t.moves
        if moving:
            self.names += 1
            out.insert(0, f'android:name="m{self.names}"')
            self.moves[f"m{self.names}"] = moving
        return " ".join(out)

    def add(self, line):
        self.lines.append("    " * self.depth + line)

    def open(self, tracks, fixed=""):
        self.add(f"<group {fixed}{' ' if fixed else ''}{self.attrs(tracks)}>".replace(" >", ">"))
        self.depth += 1

    def close(self):
        self.depth -= 1
        self.add("</group>")

    def shapes(self, groups, opacity):
        """Shape groups of a layer; the first in the file is on top."""
        for group in reversed(groups):
            items = group["it"]
            tr = items[-1]
            assert group["ty"] == "gr" and tr["ty"] == "tr" and tr["a"]["k"] == [0, 0] and tr["o"]["k"] == 100
            moved = tr["p"]["k"] != [0, 0] or tr["r"]["k"] or tr["s"]["a"]
            if moved:
                self.open({"scaleX": Track(tr["s"], 0, 0.01), "scaleY": Track(tr["s"], 1, 0.01)},
                          f'android:translateX="{n(tr["p"]["k"][0])}" android:translateY="{n(tr["p"]["k"][1])}" '
                          f'android:rotation="{n(tr["r"]["k"])}"')
            data = next(path_data(s["ks"]["k"]) if s["ty"] == "sh" else ellipse_data(s) for s in items if s["ty"] in ("sh", "el"))
            trim = next((s for s in items if s["ty"] == "tm"), None)
            for s in reversed(items):
                if s["ty"] == "gf":
                    assert s["o"]["k"] == 100 and s["r"] == 1
                    a = self.attrs({"fillAlpha": Track(opacity, 0, 0.01)})
                    self.add(f'<path {a}{" " if a else ""}android:pathData="{data}">{gradient(s)}</path>')
                elif s["ty"] == "st":
                    assert not opacity["a"] and opacity["k"] == 100 and s["lc"] == 2 and trim
                    if self.calm:
                        assert Track(trim["s"]).end == Track(trim["e"]).end  # the beam has passed: nothing to draw
                        continue
                    a = self.attrs({"trimPathStart": Track(trim["s"], 0, 0.01), "trimPathEnd": Track(trim["e"], 0, 0.01),
                                    "strokeWidth": Track(s["w"])})
                    self.add(f'<path {a} android:strokeColor="{argb(s["c"]["k"])}" android:strokeAlpha="{n(s["o"]["k"] / 100)}" '
                             f'android:strokeLineCap="round" android:strokeLineJoin="round" android:pathData="{data}"/>')
                else:
                    assert s["ty"] in ("sh", "el", "tm", "tr"), s["ty"]
            if moved:
                self.close()


def draw(calm):
    layers = json.loads(LOTTIE.read_text())["layers"]
    by_id = {layer["ind"]: layer for layer in layers}
    d = Drawing(calm)
    for layer in reversed(layers):
        opacity = layer["ks"]["o"]
        if layer["ty"] == 3 or (Track(opacity).start == 0 and not Track(opacity).moves):
            continue  # a parent only, or not seen before the loop (the ripples)
        chain = [layer]
        while "parent" in chain[-1]:
            chain.append(by_id[chain[-1]["parent"]])
        opened = 0
        for step in reversed(chain):
            ks = step["ks"]
            assert ks["r"]["k"] == 0
            ax, ay, _ = ks["a"]["k"]
            margin = MARGIN if step is chain[-1] and not calm else 0
            tracks = {"translateX": Track(ks["p"], 0, plus=margin - ax), "translateY": Track(ks["p"], 1, plus=margin - ay),
                      "scaleX": Track(ks["s"], 0, 0.01), "scaleY": Track(ks["s"], 1, 0.01)}
            if any(t.moves or abs(t.start) > 1e-6 for k, t in tracks.items() if k[0] == "t") or \
                    any(t.moves or abs(t.start - 1) > 1e-6 for k, t in tracks.items() if k[0] == "s"):
                d.open(tracks, f'android:pivotX="{n(ax)}" android:pivotY="{n(ay)}"' if ax or ay else "")
                opened += 1
        before = len(d.lines)
        d.shapes(layer["shapes"], opacity)
        empty = len(d.lines) == before
        for _ in range(opened):
            d.close()
        if empty:  # nothing of this layer is seen: its groups go too
            del d.lines[before - opened:]
    return d


NOTE = "<!-- Made from assets/lottie/zinc-cast-loader.json by branding/tools/loader_to_splash.py. Do not edit. -->"


def vector(d, dp, units, indent="", ns=""):
    body = "\n".join(indent + line[4:] if indent == "" else line for line in d.lines)
    return (f'{indent}<vector{ns} android:width="{dp}dp" android:height="{dp}dp" '
            f'android:viewportWidth="{units}" android:viewportHeight="{units}">\n{body}\n{indent}</vector>')


def main():
    ns = ' xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"'
    head = '<?xml version="1.0" encoding="utf-8"?>\n' + NOTE + "\n"
    still = head + vector(draw(True), 240, 600, "", ns) + "\n"
    d = draw(False)
    targets = []
    ms = lambda frames: round(frames * 1000 / FPS)
    for name, props in d.moves.items():
        anims = []
        for prop, moves in props.items():
            for begin, end, a, b, o, i in moves:
                anims.append(
                    f'            <objectAnimator android:propertyName="{prop}" android:startOffset="{ms(begin - FIRST)}" '
                    f'android:duration="{ms(end - begin)}" android:valueFrom="{n(a)}" android:valueTo="{n(b)}" android:valueType="floatType">\n'
                    f'                <aapt:attr name="android:interpolator"><pathInterpolator android:controlX1="{n(o[0])}" '
                    f'android:controlY1="{n(o[1])}" android:controlX2="{n(i[0])}" android:controlY2="{n(i[1])}"/></aapt:attr>\n'
                    f'            </objectAnimator>')
        targets.append(f'    <target android:name="{name}"><aapt:attr name="android:animation">\n        <set>\n' +
                       "\n".join(anims) + "\n        </set>\n    </aapt:attr></target>")
    moving = (head + f"<animated-vector{ns}>\n    <aapt:attr name=\"android:drawable\">\n" +
              vector(d, SPLASH_DP, SPLASH_UNITS, "        ") + "\n    </aapt:attr>\n" + "\n".join(targets) + "\n</animated-vector>\n")
    files = {RES / "res/drawable/loader_mark.xml": still, RES / "res/drawable/splash_loader.xml": moving}
    if "--check" in sys.argv:
        old = [str(p) for p, text in files.items() if not p.exists() or p.read_text() != text]
        if old:
            raise SystemExit(f"out of date, run branding/tools/loader_to_splash.py: {old}")
        return
    for p, text in files.items():
        p.parent.mkdir(exist_ok=True)
        p.write_text(text)
        print(p, len(text))


main()
