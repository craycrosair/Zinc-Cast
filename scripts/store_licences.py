"""Collects the licences of everything in the store version into android/app/src/release/assets/licences.txt,
which the app shows in Settings, Licences (core/Licences.kt says how the file is laid out).

It reads the Rust crates' own licence files from Cargo's folder, FFmpeg's from its source and the list
of Android libraries from Gradle, so it can't fall behind them. A library it doesn't know stops it.

Usage: scripts/store_licences.py [Gradle options...]   (after scripts/build-native.sh --store, with JAVA_HOME set)
"""
import json
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "android/app/src/release/assets/licences.txt"
APACHE, SDK = "Apache License 2.0", "Android Software Development Kit License"

# Group of an Android library -> its licence, as its publisher states it.
ANDROID = [
    (r"androidx\..*", APACHE),
    (r"com\.google\.android\.material", APACHE),
    (r"com\.google\.android\.gms", SDK),
    (r"com\.google\.android\.datatransport", APACHE),
    (r"com\.google\.firebase", APACHE),
    (r"com\.google\.(guava|errorprone|j2objc|code\.findbugs)", APACHE),
    (r"com\.airbnb\.android", APACHE),
    (r"com\.squareup\.okio", APACHE),
    (r"javax\.inject", APACHE),
    (r"net\.java\.dev\.jna", APACHE),  # or the LGPL, as one likes
    (r"org\.jetbrains(\.kotlin|\.kotlinx)?", APACHE),
    (r"org\.jspecify", APACHE),
    (r"org\.rustls", APACHE),  # or MIT
]

MIT = """Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""


def crates():
    """The Rust packages in the library itself: no build tools, no macros, no test helpers."""
    meta = json.loads(subprocess.run(
        ["cargo", "metadata", "--format-version", "1", "--locked", "--features", "zinc-ffi/store",
         "--filter-platform", "aarch64-linux-android"],
        cwd=ROOT / "rust", check=True, stdout=subprocess.PIPE, text=True).stdout)
    packages = {p["id"]: p for p in meta["packages"]}
    nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
    todo = [i for i, p in packages.items() if p["name"] == "zinc-ffi"]
    seen = set()
    while todo:
        i = todo.pop()
        if i in seen or any("proc-macro" in t["kind"] for t in packages[i]["targets"]):
            continue
        seen.add(i)
        todo += [d["pkg"] for d in nodes[i]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]
    return sorted((packages[i] for i in seen if packages[i]["source"]), key=lambda p: p["name"])


def crate_texts(p):
    files = sorted(f for f in pathlib.Path(p["manifest_path"]).parent.iterdir()
                   if f.is_file() and re.match(r"(un)?licen[cs]e|copying|copyright|notice", f.name, re.I))
    if " OR " in (p["license"] or "") or "/" in (p["license"] or ""):  # one of them is enough; MIT is the short one
        files = [f for f in files if "mit" in f.name.lower()] or files
    return [f.read_text(errors="replace") for f in files]


def libraries(options):
    tree = subprocess.run(["./gradlew", *options, "-q", ":app:dependencies", "--configuration", "releaseRuntimeClasspath"],
                          cwd=ROOT / "android", check=True, stdout=subprocess.PIPE, text=True).stdout
    found = {}
    for line in tree.splitlines():
        m = re.search(r"--- ([\w.-]+):([\w.-]+)(?::([\w.+-]+))?(?: -> ([\w.+-]+))?", line)
        if m:
            found[m[1], m[2]] = m[4] or m[3]
    if len(found) < 20:
        sys.exit(f"Gradle listed only {len(found)} libraries:\n{tree[-2000:]}")
    return found


entries = {}  # licence text without its line breaks -> [licence, text, parts]


def add(licence, text, part):
    text = text.replace("\r", "").replace("\f", "").strip()
    key = re.sub(r"\W+", " ", text).lower()
    entries.setdefault(key, [licence, text, []])[2].append(part)


apache = None
rust = crates()
for p in rust:
    for f in sorted(pathlib.Path(p["manifest_path"]).parent.glob("LICENSE-APACHE*")):
        apache = apache or f.read_text()
if not apache or "END OF TERMS AND CONDITIONS" not in apache:
    sys.exit("no full text of the Apache licence was found")

for p in rust:
    part, licence = f"{p['name']} {p['version']}", p["license"] or "see the text"
    texts = crate_texts(p)
    if licence == "MPL-2.0":
        texts = [f"The source code of {part} is at https://crates.io/crates/{p['name']}/{p['version']}"] + texts
    if not texts:
        by = ", ".join(re.sub(r" *<.*?>", "", a) for a in p["authors"]) or "its authors"
        texts = [f"Copyright {by}. {p['repository'] or ''}\n\n" + (MIT if "MIT" in licence else f"Licensed under {licence}.")]
    for t in texts:
        add(licence, t, part)

unknown = []
for (group, name), version in sorted(libraries(sys.argv[1:]).items()):
    licence = next((l for pattern, l in ANDROID if re.fullmatch(pattern, group)), None)
    if licence is None:
        unknown.append(f"{group}:{name}")
    elif licence == APACHE:
        add(APACHE, apache, f"{group}:{name} {version}")
    else:
        add(SDK, "Google's software for Android, under the terms at https://developer.android.com/studio/terms", f"{group}:{name} {version}")
if unknown:
    sys.exit("Look up the licence of these and add it to scripts/store_licences.py: " + ", ".join(unknown))

add(APACHE, apache, "the Rust standard library")
add("SIL Open Font License 1.1", (ROOT / "licences/Inter-OFL.txt").read_text(), "Inter typeface")
add("MIT", "libffi - Copyright (c) 1996-2024 Anthony Green, Red Hat, Inc and others.\n\n" + MIT, "libffi (in JNA)")
ffmpeg = next((ROOT / "rust/target/ffmpeg").glob("ffmpeg-*/COPYING.LGPLv2.1"))
add("GNU Lesser General Public License 2.1 or later", ffmpeg.read_text(), ffmpeg.parent.name.replace("-", " "))
# The LGPL asks for the code that FFmpeg is linked with, and how. Here it reaches everyone, also when the project is private.
glue = "\n\n".join(f"---- {f} ----\n{(ROOT / f).read_text()}" for f in ("android/app/src/main/cpp/zinc_audio.c", "scripts/build-native.sh"))
add("Source code that goes with FFmpeg", "You may change FFmpeg or this code, build libzinc_audio.so again and use it in this app.\n\n" + glue,
    "libzinc_audio.so: the code FFmpeg is linked with, and how it is built")

OUT.parent.mkdir(parents=True, exist_ok=True)
listed = sorted(entries.values(), key=lambda e: (-len(e[2]), e[0]))
OUT.write_text("\f\n".join(f"{', '.join(dict.fromkeys(parts))}\n{licence}\n{text}\n" for licence, text, parts in listed))
print(f"{OUT.relative_to(ROOT)}: {len(rust)} Rust packages and the Android libraries, {len(listed)} texts, {OUT.stat().st_size // 1024} KB")
