"""Records which code the app uses while it starts and is used, for android/app/src/main/baseline-prof.txt.

Usage: record.py <adb> <apk built with -PzincRecordProfile> <package> <file to write>
"""
import re
import subprocess
import sys
import time

from phone import ADB, adb, find, go_to, make_videos, maybe_tap, screen, sh, small_screen, start, stop, swipe, tap

APK, PKG, OUT = sys.argv[2:5]

adb("root")
time.sleep(5)
adb("uninstall", PKG)
print(adb("install", "-g", APK, timeout=300).strip().splitlines()[-1])
small_screen()
make_videos(20)


def save():
    """ART writes down what it has seen so far."""
    time.sleep(2)
    print(sh("kill", "-s", "SIGUSR1", (sh("pidof", PKG).split() or ["0"])[0]).strip())
    time.sleep(3)


def step(name, f):
    try:
        f()
        print("done:", name, flush=True)
    except LookupError as e:
        print("LEFT OUT:", name, e, flush=True)


for i in range(4):
    stop(PKG)
    start(PKG)
    find("Search or type URL", 90)
    time.sleep(6)
    maybe_tap("^Got it$")
    save()


def scroll(times=3):
    for _ in range(times):
        swipe()
        time.sleep(0.7)
    for _ in range(times):
        swipe(up=False)
        time.sleep(0.7)


def where_time_goes():
    """The app's own methods that a cold start spends the most time in, callees included."""
    stop(PKG)
    rec = subprocess.Popen([ADB, "shell", "simpleperf", "record", "--app", PKG, "-e", "cpu-clock", "-f", "2000", "-g",
                            "--duration", "9", "-o", "/data/local/tmp/perf.data"])
    time.sleep(2)
    start(PKG)
    rec.wait(timeout=60)
    report = sh("simpleperf", "report", "-i", "/data/local/tmp/perf.data", "--children", "--sort", "comm,symbol", "-n", timeout=300)
    lines = report.splitlines()
    print("\n".join(lines[:12]))
    own = [x for x in lines if "com.zinccast" in x or "Activity.onCreate" in x or "doFrame" in x or "performTraversals" in x]
    print("\n".join(x[:220] for x in own[:110]))


def videos():
    go_to("Videos")
    maybe_tap("^Allow access$", 5)
    maybe_tap("^Allow all$|^Allow$", 5)
    find("clip")
    scroll()
    save()
    tap("clip")
    tap("^Play on this phone", 10)
    time.sleep(5)
    sh("input", "tap", "270", "600")
    time.sleep(2)
    save()
    sh("input", "keyevent", "BACK")
    time.sleep(2)
    if not any("clip" in label for label, _ in screen()):
        sh("input", "keyevent", "BACK")


def browser():
    go_to("Home")
    tap("Search or type URL")
    sh("input", "text", "https://example.com")
    sh("input", "keyevent", "ENTER")
    find("Example Domain", 60)
    time.sleep(3)
    save()


step("where the time goes", where_time_goes)
step("videos and player", videos)
for name in ("Music", "Photos", "Live TV", "Home"):
    def one(name=name):
        go_to(name)
        time.sleep(2)
        scroll(1)
        save()
    step(name, one)
step("browser", browser)
step("settings", lambda: (go_to("Home"), tap("^Settings$"), scroll(1), save()))

print(sh("cmd", "package", "dump-profiles", "--dump-classes-and-methods", PKG))
text = sh("cat", f"/data/misc/profman/{PKG}-primary.prof.txt")
# "H" makes Android compile a method ahead; what only ran a few times on the emulator lacks it.
hot = lambda x: x if x.startswith(("H", "L")) else "H" + x
lines = [hot(x.strip()) for x in text.splitlines() if re.match(r"^[HSP]*L[\w/$-]+;", x.strip())]
open(OUT, "w").write("\n".join(sorted(set(lines))) + "\n")
print(len(lines), "lines;", sum(1 for x in lines if "S" in x.split("L")[0]), "used while starting")
if len(lines) < 1000:
    raise SystemExit("too few: the recording did not work")
