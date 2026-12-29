"""Uses the app on an emulator like a person: finds what the screen says and touches it."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = sys.argv[1]
ACTIVITY = "com.zinccast.app.MainActivity"


def adb(*args, timeout=120, binary=False):
    r = subprocess.run([ADB, *args], capture_output=True, timeout=timeout)
    return r.stdout if binary else (r.stdout + r.stderr).decode(errors="replace")


def sh(*args, **kw):
    return adb("shell", *args, **kw)


def start(pkg):
    return sh("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
              "-n", f"{pkg}/{ACTIVITY}")


def small_screen():
    """A quarter of the pixels: the runner draws without a graphics chip, which would hide everything else."""
    sh("wm", "size", "540x1200")
    sh("wm", "density", "210")
    sh("settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
    time.sleep(8)


def stop(pkg):
    sh("am", "force-stop", pkg)
    sh("input", "keyevent", "KEYCODE_HOME")
    time.sleep(1.5)


def screen():
    """[(text or description, (x, y))] of everything on the screen."""
    for _ in range(15):
        sh("rm", "-f", "/sdcard/ui.xml")
        said = sh("uiautomator", "dump", "/sdcard/ui.xml")
        xml = sh("cat", "/sdcard/ui.xml")
        if "<hierarchy" in xml:
            out = []
            for n in ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node"):
                x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds")))
                out += [(s, ((x1 + x2) // 2, (y1 + y2) // 2)) for s in (n.get("text"), n.get("content-desc")) if s]
            return out
        time.sleep(2)
    raise LookupError("the screen could not be read: " + said)


def find(pattern, wait=40):
    end = time.time() + wait
    while True:
        items = screen()
        for label, at in items:
            if re.search(pattern, label):
                return at
        if time.time() > end:
            raise LookupError(f"nothing on the screen matches {pattern!r}: {[label for label, _ in items]}")
        time.sleep(1)


def tap(pattern, wait=40):
    x, y = find(pattern, wait)
    sh("input", "tap", str(x), str(y))
    time.sleep(1.5)


def maybe_tap(pattern, wait=1):
    try:
        tap(pattern, wait)
        return True
    except LookupError:
        return False


def go_to(name):
    tap("^Navigation: ")
    tap(rf"^{name}$|^{name}[,.]")


def swipe(up=True, ms=120):
    a, b = ("850", "350") if up else ("350", "850")
    sh("input", "swipe", "270", a, "270", b, str(ms))


def make_videos(count):
    """[count] short videos on the phone, each with its own picture."""
    import pathlib
    import tempfile
    d = pathlib.Path(tempfile.mkdtemp()) / "Movies"
    d.mkdir()
    for i in range(count):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
                        f"testsrc2=s=640x360:d=1:r=10,hue=h={i * 7 % 360}", "-c:v", "libx264", "-preset", "ultrafast",
                        "-pix_fmt", "yuv420p", str(d / f"clip_{i:03}.mp4")], check=True)
    adb("push", str(d), "/sdcard/", timeout=300)
    sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
    if int(sh("getprop", "ro.build.version.sdk")) < 29:  # knows no scan_volume
        for i in range(count):
            sh("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", f"file:///sdcard/Movies/clip_{i:03}.mp4")
