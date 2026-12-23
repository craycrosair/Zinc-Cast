"""Uses the installed release version on an emulator like a person: opens it, reads the engine version in
Settings, loads a web page and plays a video stored on the phone. The app has no test hooks; everything
goes through the screen (uiautomator) and Android's own media session list.

Usage: release_ui.py <adb> <video file> <folder for pictures> <ID of the app>
"""
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB, VIDEO, PICTURES = sys.argv[1], sys.argv[2], pathlib.Path(sys.argv[3])
APP, CLASSES = sys.argv[4], "com.zinccast.app"


def sh(*args, check=False, timeout=60):
    r = subprocess.run([ADB, "shell", *args], capture_output=True, text=True, timeout=timeout, errors="replace")
    if check and r.returncode:
        raise SystemExit(f"adb shell {args}: {r.stdout}{r.stderr}")
    return r.stdout


def picture(name):
    png = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    PICTURES.mkdir(parents=True, exist_ok=True)
    (PICTURES / f"{name}.png").write_bytes(png)


def screen():
    """[(text, description, (x, y))] of everything on the screen."""
    for _ in range(6):
        sh("rm", "-f", "/sdcard/ui.xml")
        sh("uiautomator", "dump", "/sdcard/ui.xml")
        xml = sh("cat", "/sdcard/ui.xml")
        if "<hierarchy" in xml:
            out = []
            for n in ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node"):
                x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds")))
                if n.get("text") or n.get("content-desc"):
                    out.append((n.get("text"), n.get("content-desc"), ((x1 + x2) // 2, (y1 + y2) // 2)))
            return out
        time.sleep(2)
    raise SystemExit("the screen could not be read")


def alive():
    if not sh("pidof", APP).strip():
        print(sh("logcat", "-d", "-b", "crash"))
        raise SystemExit("FAILED: the app is not running")


def find(pattern, wait=40):
    end = time.time() + wait
    while True:
        items = screen()
        for text, desc, at in items:
            if re.search(pattern, text or "") or re.search(pattern, desc or ""):
                return text or desc, at
        alive()
        if time.time() > end:
            picture("not-found")
            print("\n".join(f"  {t!r} / {d!r} at {a}" for t, d, a in items))
            raise SystemExit(f"FAILED: nothing on the screen matches {pattern!r}")
        time.sleep(1)


def tap(pattern, wait=40):
    label, (x, y) = find(pattern, wait)
    print(f"tap {label!r}", flush=True)
    sh("input", "tap", str(x), str(y))
    time.sleep(1.5)


def scroll_to(pattern):
    for _ in range(8):
        items = screen()
        for text, desc, _at in items:
            if re.search(pattern, text or "") or re.search(pattern, desc or ""):
                return text or desc
        sh("input", "swipe", "540", "1700", "540", "700", "400")
        time.sleep(1)
    return find(pattern, 1)[0]


def maybe_tap(pattern):
    for text, desc, (x, y) in screen():
        if re.search(pattern, text or "") or re.search(pattern, desc or ""):
            sh("input", "tap", str(x), str(y))
            time.sleep(1.5)
            return True
    return False


sh("mkdir", "-p", "/sdcard/Movies")
subprocess.run([ADB, "push", VIDEO, "/sdcard/Movies/zinc-test.mp4"], check=True, capture_output=True)
sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")
sh("logcat", "-c")

print(sh("am", "start", "-W", "-n", f"{APP}/{CLASSES}.MainActivity", check=True))
find("Search or type URL", 90)
maybe_tap("^Got it$")
picture("1-home")
print("home screen: shown")

tap("^Settings$")
scroll_to("^Ad blocking is off")
scroll_to("^Licences$")
tap("^Privacy policy$")
find("Test & Owner")
picture("2-privacy-policy")
tap("^Close$")
tap("^Licences$")
find("^FFmpeg")
scroll_to("^MIT")
picture("2-licences")
sh("input", "keyevent", "BACK")
time.sleep(1)
engine = scroll_to(r"^Engine \S+")
picture("2-settings")
print(f"native library: works ({engine})")
sh("input", "keyevent", "BACK")
time.sleep(1)

tap("Search or type URL")
sh("input", "text", "https://example.com")
sh("input", "keyevent", "ENTER")
find("Example Domain", 90)
picture("3-browser")
print("browser: page shown")

tap("^Navigation: ")
picture("4-ring")
tap("^Videos$|^Videos[,.]")
time.sleep(2)
tap("^Choose one video instead$")
time.sleep(3)
picture("5-picker")
if any(re.search("^Allow access$", t or "") for t, _d, _at in screen()):
    raise SystemExit("FAILED: Android's picker didn't open")
sh("input", "keyevent", "BACK")
time.sleep(1.5)
tap("^Allow access$")
tap("^Allow all$|^Allow$")  # Android's own question
tap("zinc.test")
picture("5-video-sheet")
tap("^Play on this phone", 10)
time.sleep(8)
picture("6-player")
alive()


def position():
    s = sh("dumpsys", "media_session")
    m = re.search(rf"package={APP}.*?state=PlaybackState \{{state=(\w+(?:\(\d\))?), position=(\d+)", s, re.S)
    return (m[1], int(m[2])) if m else (None, 0)


print("media session:", position())
log = [l for l in sh("logcat", "-d").splitlines() if "ZincPlayback" in l or "ZincPlayer" in l]
print("\n".join(log[-12:]))
focus = [l for l in sh("dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in l]
print("\n".join(focus))
first = position()[1]
time.sleep(4)
second = position()[1]
print(f"position: {first} ms, then {second} ms")
if not any("PlayerActivity" in l for l in focus):
    raise SystemExit("FAILED: the player isn't open")
crash = sh("logcat", "-d", "-b", "crash")
if APP in crash:
    print(crash)
    raise SystemExit("FAILED: something crashed")
if not any('"event":"first_frame"' in l or "firstFrame" in l for l in log) and second <= first:
    raise SystemExit("FAILED: nothing shows that the video plays")
print("RELEASE VERSION: started, engine works, page shown, player open")
