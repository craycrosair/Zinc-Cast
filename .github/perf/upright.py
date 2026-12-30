"""What the TV is told and given for upright phone videos, beside a wide one. Everything the app sends to
pretend_tv is written down, and the bytes that arrive are compared with the file.

Usage: upright.py <adb> <apk> <pretend_tv>
"""
import re
import subprocess
import sys
import tempfile
import time

from phone import ADB, adb, find, go_to, maybe_tap, screen, sh, small_screen, start, tap

APK, TV = sys.argv[2:4]
PKG = "com.zinccast.app.debug"
LOG = "/data/local/tmp/tv.log"
AVC = ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p"]
HEVC = ["-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error", "-pix_fmt", "yuv420p10le", "-tag:v", "hvc1"]
# As phones write them: some pictures a third of a millisecond early or late.
UNSTEADY = ["-vf", "settb=1/90000,setpts=PTS+0.0003*sin(N/3)/TB", "-fps_mode", "passthrough", "-enc_time_base", "1/90000", "-video_track_timescale", "90000",
            "-color_primaries", "bt470bg", "-color_trc", "bt709", "-colorspace", "smpte170m"]
# What it is, size, pictures per second, seconds, turned by its rotation mark, format.
CLIPS = [
    ("wide", "1920x1080", 30, 15, 0, AVC),
    ("camera, upright by its mark, 60 pictures", "1920x1080", 60, 15, 90, AVC),
    ("the same with unsteady times", "1920x1080", 60, 15, 90, AVC + UNSTEADY),
    ("camera, upright by its mark, HEVC 10 bit, 60 pictures", "1920x1080", 60, 15, 90, HEVC),
    ("camera 4K, upright by its mark", "3840x2160", 30, 12, 90, AVC),
    ("really tall", "1080x1920", 60, 15, 0, AVC),
    ("wide again", "1920x1080", 60, 15, 0, AVC),
]


def fnv(path):
    """The same sum as in pretend_tv; the TV program does it, Python would take minutes."""
    return subprocess.run([sys.argv[3] + "-sum", path], capture_output=True, text=True, check=True).stdout.strip()


def make(n, clip):
    _, size, rate, seconds, turned, codec = clip
    d = tempfile.mkdtemp()
    out = f"{d}/Zinc test - {n}.mp4"
    flat = f"{d}/flat.mp4" if turned else out
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=s={size}:r={rate}:d={seconds}",
                    "-f", "lavfi", "-i", f"sine=f=330:r=48000:d={seconds}", *codec, "-b:v", "6000k", "-c:a", "aac", "-shortest", flat], check=True)
    if turned:
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-display_rotation", str(turned), "-i", flat, "-c", "copy", out], check=True)
    files[n] = out
    adb("push", out, f"/sdcard/Movies/Series/Zinc test - {n}.mp4", timeout=300)
    return fnv(out)


def about(path):
    """The different lengths of its pictures but the last one's, its mark, colour note, and a sum of the pictures as they are stored."""
    def probe(*a):
        return subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", *a, "-of", "csv=p=0", path], capture_output=True, text=True, check=True).stdout.split()
    pictures = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-map", "0:v", "-c", "copy", "-f", "md5", "-"], capture_output=True, text=True, check=True).stdout.strip()
    sound = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-map", "0:a", "-c", "copy", "-f", "md5", "-"], capture_output=True, text=True, check=True).stdout.strip()
    data = open(path, "rb").read()
    note = data[data.index(b"colrnclx") + 8:][:6].hex() if b"colrnclx" in data else None
    return {"lengths": len(set(probe("-show_entries", "packet=duration")[:-1])), "mark": probe("-show_entries", "stream_side_data=rotation"),
            "size": len(data), "colour": note, "pictures": pictures, "sound": sound}


def steadied(n):
    """An upright film with wavering times: everything as in the file but even times and the colour note."""
    got = f"{tempfile.mkdtemp()}/got.mp4"
    adb("pull", f"/data/local/tmp/got_{n}.mp4", got, timeout=300)
    before, after = about(files[n]), about(got)
    print("in the file:", before, "\nat the TV: ", after)
    return before["lengths"] > 5 and after == {**before, "lengths": 1, "colour": "000500010005"}


def log():
    return sh("cat", LOG)


adb("root")
time.sleep(3)
adb("wait-for-device")
print("Android", sh("getprop", "ro.build.version.release").strip())
small_screen()
sh("mkdir", "-p", "/sdcard/Movies/Series")
files = {}
sums = [make(n, c) for n, c in enumerate(CLIPS, 1)]
sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
adb("push", TV, "/data/local/tmp/pretend_tv")
sh("chmod", "755", "/data/local/tmp/pretend_tv")
ip = re.search(r"inet (10\.[\d.]+)", sh("ip", "-4", "addr", "show", "wlan0"))[1]
lengths = ",".join(str(c[3]) for c in CLIPS)
subprocess.Popen([ADB, "shell", f"/data/local/tmp/pretend_tv 0.0.0.0 7000 {lengths} 420000 talk > {LOG} 2>&1"],
                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
print(adb("install", "-g", APK, timeout=300).strip().splitlines()[-1], "TV at", ip)

start(PKG)
find("Search or type URL", 90)
time.sleep(4)
maybe_tap("^Got it$", 5)
for _ in range(4):
    tap("^Cast. |^Choose a TV")
    if not maybe_tap("^Pretend TV", 2):
        tap("TV not listed")
        tap("^(http://)?192")
        sh("input", "text", f"http://{ip}:7000/desc.xml")
        time.sleep(1)
        maybe_tap("^Add$", 5) or maybe_tap("^ADD$", 1)
        time.sleep(5)
        maybe_tap("^Pretend TV.*Connect$", 5)
    time.sleep(4)
    seen = [x for x, _ in screen()]
    if any(x.startswith("Pretend TV") for x in seen):
        break
    sh("input", "keyevent", "BACK")
    time.sleep(1)
if "Cast to a TV" in seen:
    sh("input", "keyevent", "BACK")
time.sleep(2)
start(PKG)
time.sleep(2)
go_to("Videos")
maybe_tap("^Allow access$", 4)


def play_series():
    if maybe_tap("^Series ", 3) and maybe_tap("^(Play|Resume) ", 6):
        return True
    try:
        x, y = find("^Zinc test - 1", 3)
    except LookupError:
        print("on the screen:", [label for label, _ in screen()][:40])
        return False
    sh("input", "swipe", str(x), str(y), str(x), str(y), "900")
    return maybe_tap("videos from here on the TV$", 10)


for _ in range(6):
    if play_series():
        break
    sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
    time.sleep(5)
    maybe_tap("^Search again$", 1)

end = time.time() + sum(c[3] for c in CLIPS) + 25 * len(CLIPS)
while time.time() < end and log().count("finished at") < len(CLIPS):
    time.sleep(3)
time.sleep(12)  # nothing more should come
text = log()
lines = [x for x in text.splitlines() if x and not x.startswith("status")]
notes = [x for x in lines if not x.startswith("asked")]
questions = re.split(r"(?=told SetAVTransportURI)", "\n".join(lines))[1:]
parts = re.split(r"(?=told SetAVTransportURI)", "\n".join(notes))[1:]
print("| video | told | asked: every so many seconds | requests | stops | bytes |\n|---|---|---|---|---|---|")
wrong = []
for n, clip in enumerate(CLIPS):
    if n >= len(parts):
        print(f"| {clip[0]} | never given to the TV | | | | |")
        wrong.append(clip[0])
        continue
    p = parts[n]
    told = re.findall(r"^told (\w+)", p, re.M)
    got = re.search(r"sum of video \d+ is (\w+)", p)
    good = bool(got) and (steadied(n + 1) if "unsteady" in clip[0] else got[1] == sums[n])
    same = "the same pictures and sound, even times" if good and "unsteady" in clip[0] else "the file itself" if got and got[1] == sums[n] else "OTHER BYTES" if got else "not all loaded"
    asked = []
    for name in sorted(set(re.findall(r"^asked (\w+)", questions[n], re.M))):
        at = [float(x) for x in re.findall(rf"^asked {name} on ([\d.]+)", questions[n], re.M)]
        gaps = sorted(b - a for a, b in zip(at, at[1:]))
        asked.append(f"{name} {len(at)} times" + (f", {gaps[0]:.2f} to {gaps[-1]:.2f}, mostly {gaps[len(gaps) // 2]:.2f}" if gaps else ""))
    print(f"| {clip[0]} | {', '.join(told)} | {'; '.join(asked)} | {p.count('asks for bytes')} | {p.count('nothing to play')} | {same} |")
    if told != ["SetAVTransportURI", "Play"] or not good:
        wrong.append(clip[0])
if len(parts) > len(CLIPS):
    wrong.append(f"{len(parts) - len(CLIPS)} videos too many")
print("different:", wrong or "none")
print("--- the TV's own notes")
print("\n".join(notes))
print("--- the app's log")
print("\n".join(x for x in sh("logcat", "-d", "-v", "time").splitlines()
                if re.search(r" [A-Z]/Zinc|TvAlone|LocalCastService: |zinc_core|FATAL", x) and "MediaSession" not in x)[-6000:])
sh("pkill", "pretend_tv")
sys.exit(1 if wrong else 0)
