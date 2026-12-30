#!/usr/bin/env python3
"""Android's own icons and typeface, as the iPhone takes them. Run from the repository's root after they change."""
import json, pathlib, re, shutil
import xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
res = pathlib.Path("android/app/src/main/res")
out = pathlib.Path("ios/App/Assets.xcassets/Icons")
shutil.rmtree(out, ignore_errors=True); out.mkdir(parents=True)
info = {"info": {"author": "xcode", "version": 1}}
(out / "Contents.json").write_text(json.dumps(info))
for f in sorted((res / "drawable").glob("ic_zinc_*.xml")):
    name = f.stem.removeprefix("ic_zinc_")
    root = ET.parse(f).getroot()
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 {root.get(A+"viewportWidth")} {root.get(A+"viewportHeight")}">'
    for p in root.iter("path"):
        fill = p.get(A + "fillColor", "")
        svg += f'<path d="{p.get(A+"pathData")}" fill="{"none" if not fill or re.match("#00", fill) else "#000"}"'
        if p.get(A + "strokeColor"):
            svg += f' stroke="#000" stroke-width="{p.get(A+"strokeWidth")}" stroke-linecap="{p.get(A+"strokeLineCap", "butt")}" stroke-linejoin="{p.get(A+"strokeLineJoin", "miter")}"'
        svg += "/>"
    d = out / f"{name}.imageset"; d.mkdir()
    (d / f"{name}.svg").write_text(svg + "</svg>\n")
    (d / "Contents.json").write_text(json.dumps({"images": [{"filename": f"{name}.svg", "idiom": "universal"}], **info,
        "properties": {"preserves-vector-representation": True, "template-rendering-intent": "template"}}))
fonts = pathlib.Path("ios/App/Fonts"); fonts.mkdir(exist_ok=True)
for f in (res / "font").glob("*.ttf"): shutil.copy(f, fonts / f.name)
shutil.copy("android/app/src/main/assets/lottie/zinc-cast-loader.json", "ios/App/zinc-cast-loader.json")
# The scripts that look for videos and hide ads in a page are the Android app's own.
for n in ("zinc_video_reporter.js", "zinc_hide_ads.js"): shutil.copy(f"android/app/src/main/assets/{n}", f"ios/App/{n}")
