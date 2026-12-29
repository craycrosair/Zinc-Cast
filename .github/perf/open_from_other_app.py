"""A video opened from another app, through Android's own "Open with" list, into the optimized version that
is installed. Zinc Cast isn't running then, as on a phone. The other app is the test package.

Usage: open_from_other_app.py <adb> <test package apk>
"""
import base64
import re
import sys
import time

from phone import adb, find, maybe_tap, screen, sh, tap

PKG = "com.zinccast.app.debug"
SENDER = f"{PKG}.test/com.zinccast.sender.SenderActivity"


def front():
    return " ".join(x.strip() for x in sh("dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in x)


def check(what, ok):
    print(("ok: " if ok else "FAILED: ") + what, flush=True)
    if not ok:
        print(front())
        print(sh("logcat", "-d", "-b", "crash")[-6000:])
        print([label for label, _ in screen()])
        raise SystemExit(1)


def wait(what, ok, seconds=40):
    end = time.time() + seconds
    while not ok() and time.time() < end:
        time.sleep(0.5)
    check(what, ok())


def picture(name):
    print(f"picture {name}: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode(), flush=True)


def send(name, kind="video", mime="video/mp4"):
    # An action of its own each time: Android only brings the task back for the same intent again.
    print(sh("am", "start", "-a", f"open.{name}", "-n", SENDER,
             "--es", "uri", f"content://com.zinccast.sender.files/{kind}/files/{name}", "--es", "type", mime).strip())


def first_frame():
    return len(re.findall(r"first_frame", sh("logcat", "-d", "-s", "ZincPlayback")))


out = adb("install", "-r", sys.argv[2], timeout=300)
check("the other app installs", "Success" in out)
sh("am", "force-stop", PKG)
sh("logcat", "-c")

send("Holiday.mp4")
time.sleep(3)
labels = [label for label, _ in screen()]
picture("open-with")
print("on the screen:", labels)
# Android shows the list, or the last choice with "Use a different app"; with one candidate it asks nothing.
if "PlayerActivity" not in front():
    if not any(x == "Zinc Cast" for x in labels) and not any("Zinc Cast" in x for x in labels):
        maybe_tap("^Use a different app$", 5)
    check("Android's list names Zinc Cast", any("Zinc Cast" in x for x in [label for label, _ in screen()]))
    if not any("Open with Zinc Cast" in label for label, _ in screen()):
        tap("^Zinc Cast$")
    if "PlayerActivity" not in front():
        maybe_tap("^(Always|ALWAYS)$", 5)
wait("the player opens, with Zinc Cast not running before", lambda: "PlayerActivity" in front())
wait("a picture is drawn", lambda: first_frame() == 1)
time.sleep(2)
picture("player")
sh("input", "keyevent", "BACK")
wait("Back returns to the other app", lambda: "SenderActivity" in front())

sh("am", "force-stop", PKG)
send("Second.mp4")
wait("after “Always” the next one opens at once", lambda: "PlayerActivity" in front(), 20)
wait("a picture is drawn", lambda: first_frame() == 2)

# A running app, Cast, and the main screen that starts for it.
# The controls hide again before the slow screen reader has read them, so Cast is touched where it is:
# third from the right in the top bar (picture "player": 1200 x 540, landscape).
for _ in range(5):
    if "PlayerActivity" not in front():
        break
    time.sleep(6)  # hidden by now
    sh("input tap 600 250; sleep 0.7; input tap 1090 69")
    time.sleep(3)
wait("Cast starts the main screen", lambda: "MainActivity" in front())
find("^Cast to a TV$", 90)
picture("cast")
check("Cast asks for a TV", True)
check("no crash", PKG not in sh("logcat", "-d", "-b", "crash"))
log = sh("logcat", "-d")
check("nothing missing after shrinking", not re.search(r"ClassNotFoundException|NoSuchMethodError|NoClassDefFoundError|UnsatisfiedLinkError",
                                                      "\n".join(x for x in log.splitlines() if "zinc" in x.lower())))
