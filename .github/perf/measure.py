"""Measures installed versions of the app on one emulator, in turns so that a slow minute hits all alike.

Usage: measure.py <adb> <folder with apks> <folder for pictures>
The versions come from the environment variable VARIANTS (see perf.yml).
"""
import json
import os
import pathlib
import re
import statistics
import subprocess
import sys
import time

from phone import ADB, adb, go_to, find, make_videos, maybe_tap, screen, sh, small_screen, start, stop, swipe

APKS, PICTURES = pathlib.Path(sys.argv[2]), pathlib.Path(sys.argv[3])
PICTURES.mkdir(parents=True, exist_ok=True)
VARIANTS = json.loads(os.environ["VARIANTS"])["include"]
ROUNDS, STARTS, SCROLLS = int(os.environ.get("ROUNDS", 3)), 5, int(os.environ.get("SCROLLS", 3))
IDLE = os.environ.get("IDLE") != "false"
WIDTH = 270  # films are looked at this small


def fully_drawn():
    """Milliseconds from launch until Home was on screen with its data (the app's own report)."""
    for _ in range(40):
        m = re.findall(r"Fully drawn \S+: \+(?:(\d+)s)?(\d+)ms", sh("logcat", "-d", "-s", "ActivityTaskManager:I"))
        if m:
            s, ms = m[-1]
            return int(s or 0) * 1000 + int(ms)
        time.sleep(0.25)
    return None


def ticks(pkg):
    pid = sh("pidof", pkg).split()
    if not pid:
        return None
    f = sh("cat", f"/proc/{pid[0]}/stat").rsplit(")", 1)[1].split()
    return (int(f[11]) + int(f[12])) * 10  # clock ticks of 10 ms


def film(v, n):
    """Films one cold start. Returns (dark ms before the first light in the middle, ms until the mark)."""
    pkg = v["pkg"]
    stop(pkg)
    rec = subprocess.Popen([ADB, "shell", "screenrecord", "--bit-rate", "12000000", "--time-limit", "12", "/sdcard/s.mp4"])
    time.sleep(1.5)
    start(pkg)
    rec.wait(timeout=60)
    local = PICTURES.parent / f"{v['label']}-{n}.mp4"
    adb("pull", "/sdcard/s.mp4", str(local))
    probe = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "frame=pts_time",
                            "-of", "csv=p=0", str(local)], capture_output=True, text=True).stdout
    pts = [float(x.strip(",")) for x in probe.split()]
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", str(local), "-vf", f"scale={WIDTH}:600,format=gray",
                          "-fps_mode", "passthrough", "-f", "rawvideo", "-"], capture_output=True).stdout
    size = WIDTH * 600
    frames = [raw[i * size:(i + 1) * size] for i in range(len(raw) // size)]
    ink = mark = None
    for t, f in zip(pts, frames):
        # The whole screen but the bars: dark on average means that our start window covers it.
        body = f[WIDTH * 60:WIDTH * 540]
        mean = sum(body) / len(body)
        if ink is None:
            if mean < 25:
                ink = t
            else:
                continue
        middle = b"".join(f[WIDTH * y + 60:WIDTH * y + 210] for y in range(225, 375))
        lit = sum(1 for p in middle if p > 45)
        if lit > 40:
            mark = t
            break
    # Every dark stretch of the middle after the mark first showed, for the hand-over to the app.
    gaps, dark_since = [], None
    for t, f in zip(pts, frames):
        if mark is None or t < mark or t > mark + 6:
            continue
        lit = sum(1 for y in range(150, 450) for p in f[WIDTH * y + 40:WIDTH * y + 230] if p > 45) > 40
        if lit and dark_since is not None:
            gaps.append(round((t - dark_since) * 1000))
            dark_since = None
        elif not lit and dark_since is None:
            dark_since = t
    print(f"   dark stretches after the mark, ms: {gaps}")
    if n == 0:
        # Ten pictures a second, from just before the launcher has gone.
        since = max((ink or 1.5) - 0.4, 0)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(local), "-vf",
                        f"fps=10,trim=start={since:.3f}:duration=3,setpts=PTS-STARTPTS,scale=140:-2,tile=15x2",
                        "-frames:v", "1", "-q:v", "4", str(PICTURES / f"{v['label']}-start.jpg")])
    print(f"   film {v['label']} {n}: {len(frames)} frames in {pts[-1] if pts else 0} s, dark from {ink}, mark at {mark}")
    return None if ink is None or mark is None else round((mark - ink) * 1000)


def med(xs):
    xs = [x for x in xs if x is not None]
    return f"{statistics.median(xs):.0f}" if xs else "?"


def median_and_range(xs):
    xs = sorted(x for x in xs if x is not None)
    return f"{statistics.median(xs):.0f} ({xs[0]:.0f}-{xs[-1]:.0f})" if xs else "?"


results = {v["label"]: {"first": [], "full": [], "dark": [], "ready": []} for v in VARIANTS}
small_screen()
sh("svc", "power", "stayon", "true")
sh("settings", "put", "system", "screen_off_timeout", "1800000")

for v in VARIANTS:
    apk = APKS / f"{v['label']}.apk"
    others = [w for w in VARIANTS if w["pkg"] == v["pkg"] and w is not v]
    v["shared"] = bool(others)
    results[v["label"]]["size"] = apk.stat().st_size


def install(v):
    if v["shared"]:
        adb("uninstall", v["pkg"])
    print(v["label"], adb("install", "-r", "-g", str(APKS / f"{v['label']}.apk"), timeout=300).strip().splitlines()[-1])
    start(v["pkg"])  # first start: one-time work and the coachmark
    time.sleep(10)
    sh("input", "tap", "270", "450")
    time.sleep(2)
    if v.get("compile", v["task"] != "assembleDebug"):
        # What the phone does by itself overnight with the app's own profile.
        print("   ", sh("cmd", "package", "compile", "-m", "speed-profile", "-f", v["pkg"], timeout=300).strip())
    print("   ", " ".join(re.findall(r"\[status=[^\]]*\]", sh("dumpsys", "package", v["pkg"]))[:1]))


for r in range(ROUNDS):
    for v in VARIANTS:
        if r == 0 or v["shared"]:
            install(v)
        res = results[v["label"]]
        for _ in range(STARTS):
            stop(v["pkg"])
            adb("logcat", "-c")
            m = re.search(r"TotalTime: (\d+)", start(v["pkg"]))
            res["first"].append(int(m[1]) if m else None)
            res["full"].append(fully_drawn())
        res["dark"].append(film(v, r))
        print(v["label"], {k: x for k, x in res.items()})

for v in VARIANTS if IDLE else []:
    if v["shared"]:
        install(v)
    pkg, res = v["pkg"], results[v["label"]]
    stop(pkg)
    start(pkg)
    time.sleep(25)
    mem = sh("dumpsys", "meminfo", pkg)
    m = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL\s+(\d+)", mem)
    res["pss"] = int(m[1]) // 1024 if m else 0
    print("\n".join(line for line in mem.splitlines()[:40]))
    a = ticks(pkg)
    time.sleep(40)
    b = ticks(pkg)
    sh("input", "keyevent", "KEYCODE_HOME")
    time.sleep(10)
    c = ticks(pkg)
    time.sleep(40)
    d = ticks(pkg)
    res["idle"], res["back"] = (b - a if a and b else None), (d - c if c and d else None)
    # Which threads work while nothing happens.
    print(sh("ps", "-T", "-p", (sh("pidof", pkg).split() or ["1"])[0], "-o", "TIME+,CMD", "--sort=-TIME+")[:900])

make_videos(150)
MEDIA = "com.google.android.providers.media.module"
# Every other turn the other way round, so that no version always comes after the same one.
for v in ([x for n in range(SCROLLS) for x in VARIANTS[::-1 if n % 2 else 1]] if IDLE else []):
    pkg, res = v["pkg"], results[v["label"]]
    if v["shared"]:
        install(v)
    try:
        stop(pkg)
        start(pkg)
        find("Search or type URL", 90)
        time.sleep(4)
        go_to("Videos")
        maybe_tap("^Allow access$", 5)
        maybe_tap("^Allow all$|^Allow$", 5)
        find("clip")
        time.sleep(3)
        # A quick look through videos whose pictures Android has not made yet.
        sh("rm", "-rf", "/sdcard/Movies/.thumbnails")
        a, b = ticks(pkg), ticks(MEDIA)
        for _ in range(9):
            swipe(ms=60)
        time.sleep(12)
        res.setdefault("fresh", []).append(ticks(pkg) - a)
        res.setdefault("media", []).append((ticks(MEDIA) or 0) - (b or 0))
        for _ in range(12):
            swipe(up=False, ms=60)
        for turn in range(2):  # the first turn warms up
            # A slow emulator can take a quick swipe for a tap, and a tap plays the video.
            for _ in range(4):
                front = "".join(x for x in sh("dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in x)
                if "PlayerActivity" not in front and any(re.search("clip", label) for label, _ in screen()):
                    break
                print("not on the list:", front.strip()[:120])
                sh("input", "keyevent", "BACK")
                time.sleep(3)
            sh("dumpsys", "gfxinfo", pkg, "reset")
            a = ticks(pkg)
            for up in [True] * 8 + [False] * 8:
                swipe(up)
                time.sleep(0.35)
            used = ticks(pkg) - a
        g = sh("dumpsys", "gfxinfo", pkg)
        if int(re.search(r"Total frames rendered: (\d+)", g)[1]) < 70:
            print("it hardly scrolled: this turn doesn't count", v["label"])
            continue
        res.setdefault("scroll", []).append(used)
        print("\n".join(x for x in g.splitlines() if re.search(r"frames|percentile", x))[:900])
        res.setdefault("p50", []).append(int(re.search(r"50th percentile: (\d+)ms", g)[1]))
        res.setdefault("p90", []).append(int(re.search(r"90th percentile: (\d+)ms", g)[1]))
        png = adb("exec-out", "screencap", "-p", binary=True)
        (PICTURES / f"{v['label']}-videos.png").write_bytes(png)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(PICTURES / f"{v['label']}-videos.png"), "-vf", "scale=300:-2",
                        str(PICTURES / f"{v['label']}-videos.jpg")])
        (PICTURES / f"{v['label']}-videos.png").unlink()
    except LookupError as e:
        print("scrolling not measured:", v["label"], e)

print({v["label"]: {k: results[v["label"]].get(k) for k in ("scroll", "p50", "p90", "fresh")} for v in VARIANTS})
print()
print("| measured on the emulator | " + " | ".join(v["label"] for v in VARIANTS) + " |")
print("|---|" + "---|" * len(VARIANTS))
for name, key in [("start to first picture, ms", "first"), ("start to Home ready, ms", "full"),
                  ("dark screen before the mark, ms", "dark"),
                  ("scrolling 150 videos: processor time, ms", "scroll"),
                  ("scrolling: half of the frames ready within, ms", "p50"),
                  ("scrolling: nine in ten frames ready within, ms", "p90"),
                  ("quick look through new videos: processor time, ms", "fresh"),
                  ("the same, Android's own picture maker, ms", "media")]:
    print(f"| {name} | " + " | ".join(median_and_range(results[v["label"]].get(key, [])) for v in VARIANTS) + " |")
for name, key, f in [("memory on Home, MB", "pss", str), ("processor time in 40 s on an idle Home, ms", "idle", str),
                     ("processor time in 40 s in the background, ms", "back", str),
                     ("app file with one processor type, MB", "size", lambda x: f"{x / 1e6:.1f}")]:
    print(f"| {name} | " + " | ".join(f(results[v["label"]].get(key, "?")) for v in VARIANTS) + " |")
