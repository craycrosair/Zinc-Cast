"""The optimized version over an installed debug build, as on the owner's phone: Android accepts it, the
data stays, and the shrunk app still does its work (engine, web page, ad lists, a phone video, Back).

Usage: own_phone.py <adb> <debug apk> <personal apk>
"""
import re
import sys
import time

from phone import adb, find, go_to, make_videos, maybe_tap, screen, sh, small_screen, start, swipe, tap

DEBUG, PERSONAL = sys.argv[2:4]
PKG = "com.zinccast.app.debug"


def check(what, ok):
    print(("ok: " if ok else "FAILED: ") + what, flush=True)
    if not ok:
        print(sh("logcat", "-d", "-b", "crash")[-6000:])
        print([label for label, _ in screen()])
        raise SystemExit(1)


def install(apk):
    out = adb("install", "-r", apk, timeout=300)
    check(f"{apk.rsplit('/', 1)[-1]} installs: {out.strip().splitlines()[-1]}", "Success" in out)


def version():
    d = sh("dumpsys", "package", PKG)
    return re.search(r"versionName=(\S+)", d)[1], "DEBUGGABLE" in d


small_screen()
make_videos(3)
install(DEBUG)
start(PKG)
find("Search or type URL", 90)
time.sleep(4)
# Something of the person's own: a visited page, and the first-start hint put away.
maybe_tap("^Got it$", 5)
tap("Search or type URL")
sh("input", "text", "https://example.com")
sh("input", "keyevent", "ENTER")
find("Example Domain", 90)
time.sleep(2)
check(f"debug build runs {version()}", version()[1])

install(PERSONAL)
sh("logcat", "-c")
start(PKG)
find("Search or type URL", 90)
time.sleep(4)
name, debuggable = version()
check(f"the optimized version is there: {name}", name.endswith("-personal") and not debuggable)
check("the first-start hint stays away, so the settings were kept", not any(x == "Got it" for x, _ in screen()))
tap("^Settings$")
time.sleep(2)
for _ in range(4):
    if maybe_tap("^More settings", 2):
        break
    swipe(ms=300)
for _ in range(10):
    engine = [x for x, _ in screen() if re.search(r"^Engine \S+", x)]
    if engine:
        break
    swipe(ms=300)
    time.sleep(1)
check(f"native library {engine}", bool(engine))
sh("input", "keyevent", "BACK")
time.sleep(1)
tap("Search or type URL")
sh("input", "text", "https://example.com")
sh("input", "keyevent", "ENTER")
find("Example Domain", 90)
check("a web page opens", True)
go_to("Videos")
maybe_tap("^Allow access$", 8)
maybe_tap("^Allow all$|^(Allow|ALLOW)$", 8)
tap("^clip")
time.sleep(6)
check("the player is open", "PlayerActivity" in "".join(x for x in sh("dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in x))
check("no crash", PKG not in sh("logcat", "-d", "-b", "crash"))
log = sh("logcat", "-d")
check("nothing missing after shrinking", not re.search(r"ClassNotFoundException|NoSuchMethodError|NoClassDefFoundError|UnsatisfiedLinkError|own sound decoders missing",
                                                      "\n".join(x for x in log.splitlines() if "zinc" in x.lower())))
print("\n".join(x for x in log.splitlines() if "ZincPlayback" in x or "ZincAds" in x)[-1500:])
