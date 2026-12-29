"""Says what fills an app file: size.py <apk> [<folder with the NDK's llvm tools>]

"File" is what the entry takes up in the app file. "Installed" also counts the unpacked copy that
Android keeps of a compressed native library; the code that Android prepares by itself isn't in it.
"""
import collections
import pathlib
import subprocess
import sys
import tempfile
import zipfile
import zlib

apk = pathlib.Path(sys.argv[1])
tools = pathlib.Path(sys.argv[2]) if len(sys.argv) > 2 else None


def kind(name):
    if name.startswith("lib/"):
        return "native: " + name[4:]
    if name.endswith(".dex"):
        return "code: " + name
    if name.startswith("assets/dexopt/"):
        return "start-up profile"
    if name == "resources.arsc":
        return "resource table"
    if name.startswith("res/"):
        return "resources: " + (pathlib.Path(name).suffix or "other")
    if name.startswith("assets/"):
        return "assets"
    return "other: " + name.split("/")[0]


total = apk.stat().st_size
groups = collections.defaultdict(lambda: [0, 0, 0])
unpacked = 0
with zipfile.ZipFile(apk) as z:
    entries = z.infolist()
    for e in entries:
        g = groups[kind(e.filename)]
        g[0] += 1
        g[1] += e.compress_size
        g[2] += e.file_size
        if e.filename.startswith("lib/") and e.compress_type != zipfile.ZIP_STORED:
            unpacked += e.file_size
    print(f"SIZE file {total} installed {total + unpacked}")
    print(f"{'in the file':>12} {'unpacked':>10}  entries  what")
    for name, (n, packed, full) in sorted(groups.items(), key=lambda x: -x[1][1]):
        print(f"{packed:12} {full:10} {n:8}  {name}")
    print(f"{total - sum(e.compress_size for e in entries):12} {'':10} {'':8}  zip headers, alignment and signature")
    print("biggest entries that aren't native code or dex:")
    rest = [e for e in entries if not e.filename.startswith("lib/") and not e.filename.endswith(".dex")]
    for e in sorted(rest, key=lambda e: -e.compress_size)[:25]:
        print(f"{e.compress_size:12} {e.file_size:10}  {'stored' if e.compress_type == 0 else 'packed'}  {e.filename}")
    for e in entries:
        if e.filename.startswith("lib/"):
            print(f"NATIVE {e.filename} {e.file_size} compressed {len(zlib.compress(z.read(e), 9))}")
    if tools:
        with tempfile.TemporaryDirectory() as tmp:
            for e in entries:
                if e.filename.startswith("lib/"):
                    out = subprocess.run([str(tools / "llvm-readelf"), "-SW", z.extract(e, tmp)],
                                         capture_output=True, text=True).stdout
                    sizes = [(f[1], int(f[5], 16)) for f in
                             (line.split("]", 1)[1].split() for line in out.splitlines() if "] ." in line) for f in [["", *f]]]
                    print(e.filename, " ".join(f"{n}={s}" for n, s in sorted(sizes, key=lambda x: -x[1]) if s > 4000))
