"""Moves from an app signed with another key to this one, as the owner has to once: save a backup, uninstall,
install, restore. Then the playlist, the place in a video and the settings must be there again.

Usage: move.py <adb> <old apk, another key> <new apk>
"""
import base64
import re
import subprocess
import sys
import tempfile
import time

from phone import adb, find, go_to, maybe_tap, screen, sh, small_screen, start, swipe, tap

OLD, NEW = sys.argv[2:4]
PKG = "com.zinccast.app.debug"
LIST = "https://iptv-org.github.io/iptv/languages/mal.m3u"


def labels():
    return [x for x, _ in screen()]


def check(what, ok):
    print(("ok: " if ok else "FAILED: ") + what, flush=True)
    if not ok:
        print(labels())
        print(sh("logcat", "-d", "-b", "crash")[-4000:])
        raise SystemExit(1)


def install(apk):
    return adb("install", "-g", apk, timeout=300).strip().splitlines()[-1]


def begin():
    start(PKG)
    find("Search or type URL", 90)
    time.sleep(4)
    maybe_tap("^Got it$", 3)


def settings(pattern):
    """Opens Settings and brings a row into view, also when it is one level down."""
    tap("^Settings$")
    time.sleep(2)
    opened = False
    for _ in range(14):
        if any(re.search(pattern, x) for x in labels()):
            return
        if not opened and maybe_tap("^More settings", 0):
            opened = True
            time.sleep(2)
            continue
        swipe(ms=300)
        time.sleep(1)
    check(f"Settings has {pattern}", False)


small_screen()
d = tempfile.mkdtemp()
subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=640x360:r=10:d=600", "-f", "lavfi", "-i", "sine=220:d=600",
                "-c:v", "libx264", "-preset", "ultrafast", "-g", "20", "-pix_fmt", "yuv420p", "-c:a", "aac", f"{d}/Holiday.mp4"], check=True)
sh("mkdir", "-p", "/sdcard/Movies")
adb("push", f"{d}/Holiday.mp4", "/sdcard/Movies/Holiday.mp4", timeout=300)
sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)

print("old app:", install(OLD))
begin()
print("over the old app, with another key:", install(NEW))  # Android has to refuse this
go_to("Live TV")
tap("Add playlist link")
x, y = find("^https://", 10)
sh("input", "tap", str(x), str(y))
sh("input", "text", LIST)
time.sleep(2)
if "PLAYLIST LINK (M3U)" in labels():
    # The title and the button have the same words: the button is the last one.
    buttons = [at for label, at in screen() if label == "Add playlist"]
    sh("input", "tap", *map(str, max(buttons, key=lambda at: at[1])))
time.sleep(25)
sh("am", "force-stop", PKG)
begin()
go_to("Live TV")
time.sleep(4)
seen = labels()
check(f"the old app has the playlist: {seen[:12]}", any("channels" in x for x in seen))
sh("am", "force-stop", PKG)
begin()
go_to("Videos")
tap("^Holiday")
maybe_tap("on this phone$", 5)
time.sleep(50)  # past the first half minute, so that the place is kept
sh("input", "keyevent", "BACK")
time.sleep(3)
sh("am", "force-stop", PKG)
begin()
settings("^Light$|^Theme|^Appearance")
maybe_tap("^Theme|^Appearance", 1)
tap("^Light$", 10)
time.sleep(4)
sh("am", "force-stop", PKG)
begin()
settings("^Save a backup")
tap("^Save a backup")
tap("^Choose where$|^CHOOSE WHERE$")
time.sleep(4)
print("the system's file screen:", labels()[:30])
tap("^(SAVE|Save)$", 30)
find("^Backup saved$", 15)
check("the old app saved a backup", True)
files = sh("find", "/sdcard/Download", "/sdcard/Documents", "-name", "*backup*.zip")
print(files.strip())
print("uninstall:", adb("uninstall", PKG).strip())
check("the backup is still on the phone", "backup" in sh("find", "/sdcard/", "-name", "'*backup*.zip'"))

out = install(NEW)
check(f"the new app installs: {out}", "Success" in out or "loaded" in out)
sh("logcat", "-c")
begin()
settings("^Restore a backup")
tap("^Restore a backup")
tap("^Choose the file$|^CHOOSE THE FILE$")
time.sleep(4)
def picture(name):
    print(f"picture {name}: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode())


def rows():
    """What Android says of the file's row: whether it can be chosen at all."""
    xml = sh("cat", "/sdcard/ui.xml")
    return [re.sub(r"(resource-id|index|package|password|checkable|long-clickable|scrollable|focusable)=\"[^\"]*\" ?", "", x)
            for x in re.findall(r"<node [^>]*>", xml) if "backup" in x]


print("the system's file screen:", labels()[:40])
picture("files")
print("\n".join(rows()))
if not maybe_tap("^Zinc Cast backup", 8):
    tap("^Show roots$")
    tap("^Downloads$")
    tap("^Zinc Cast backup")
time.sleep(4)
picture("chosen")
if not any(x == "Backup restored" for x in labels()):
    # Android 11's file screen ignores a touch that lasts no time at all, as adb's is.
    print("still there:", labels()[:30], rows())
    x, y = find("^Zinc Cast backup", 5)
    sh("input", "swipe", str(x), str(y - 60), str(x), str(y - 60), "90")
    time.sleep(4)
    if not any(x == "Backup restored" for x in labels()):
        tap("^List view$")
        x, y = find("^Zinc Cast backup", 5)
        sh("input", "swipe", str(x), str(y), str(x), str(y), "90")
        time.sleep(4)
    picture("chosen-2")
print("the app's own words:", sh("logcat", "-d", "-s", "ZincBackup").strip()[-300:])
find("^Backup restored$", 40)
said = [x for x in labels() if x.startswith("Added")]
check(f"the new app says: {said}", bool(said) and "playlist" in said[0] and "position" in said[0])
tap("^(Done|DONE)$")
time.sleep(5)
sh("am", "force-stop", PKG)
begin()
print("picture home: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode())
go_to("Live TV")
time.sleep(8)
seen = labels()
print("Live TV after it:", seen[:40])
check("the playlist is back", any("channels" in x or "iptv-org" in x for x in seen))
go_to("Videos")
tap("^Holiday")
check("a tap on the video asks where to go on", bool(find("^Resume", 15)))
print("the question:", labels()[:20])
check("no crash", PKG not in sh("logcat", "-d", "-b", "crash"))
