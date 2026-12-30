"""A whole film on a TV while the phone does other things: another app in front, the screen off, asleep on
battery, battery saver, little memory, a short Wi-Fi drop, the app swiped away, the next episode. The TV is
pretend_tv in the emulator's own shell; it plays in real time and writes down every moment without a picture.

Usage: background.py <adb> <apk> <pretend_tv> [website]    with "website" only the last part, a website's stream
"""
import re
import subprocess
import sys
import tempfile
import time

from phone import ADB, adb, find, go_to, maybe_tap, screen, sh, small_screen, start, tap

APK, TV = sys.argv[2:4]
ONLY = sys.argv[4] if len(sys.argv) > 4 else ""
PKG = "com.zinccast.app.debug"
DETAIL = ONLY != ""
LENGTH = 60 if ONLY.startswith("gone") else 690
SECOND = 40 if ONLY.startswith("gone") else 120
results = []


def film(name, seconds, *sound):
    out = f"{tempfile.mkdtemp()}/{name}"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=s=1280x720:r=25:d={seconds},noise=alls=20:allf=t",
                    "-f", "lavfi", "-i", f"sine=f=330:r=48000:d={seconds}", "-c:v", "libx264", "-preset", "ultrafast", "-b:v", "3000k",
                    "-maxrate", "3000k", "-bufsize", "6000k", "-g", "50", "-pix_fmt", "yuv420p", *sound, out], check=True)
    adb("push", out, f"/sdcard/Movies/Series/{name}", timeout=300)


def status():
    lines = [x for x in sh("tail", "-n", "40", "/data/local/tmp/tv.log").splitlines() if x.startswith("status ")]
    return dict(x.split("=") for x in lines[-1].split()[1:]) if lines else {}


def used():
    """Processor time of the app so far, in seconds."""
    pid = sh("pidof", PKG).strip().split(" ")[0]
    if not pid.isdigit():
        return None
    f = sh("cat", f"/proc/{pid}/stat").rsplit(")", 1)[-1].split()
    return (int(f[11]) + int(f[12])) / 100


def phase(what, seconds):
    a, cpu, began = status(), used(), time.time()
    time.sleep(seconds)
    b, cpu2, took = status(), used(), time.time() - began
    stops = int(b["stalls"]) - int(a["stalls"])
    dark = float(b["stalled"]) - float(a["stalled"])
    moved = float(b["at"]) - float(a["at"]) if a["film"] == b["film"] else -1
    busy = "app gone" if cpu is None or cpu2 is None else f"{(cpu2 - cpu) / took * 100:.0f} %"
    results.append((what, f"{took:.0f} s", stops, f"{dark:.1f} s", int(b["broken"]) - int(a["broken"]), f"{moved:.0f} s", busy, b["state"]))
    print("| " + " | ".join(map(str, results[-1])) + " |", flush=True)
    return b


def wait_for(what, seconds, cond):
    end = time.time() + seconds
    while time.time() < end:
        s = status()
        if s and cond(s):
            return True
        time.sleep(1)
    print(f"not seen within {seconds} s: {what}; the TV says {status()}", flush=True)
    return False


adb("root")
time.sleep(3)
adb("wait-for-device")
sdk = int(sh("getprop", "ro.build.version.sdk"))
print("Android", sh("getprop", "ro.build.version.release").strip())
small_screen()
sh("mkdir", "-p", "/sdcard/Movies/Series")
film("Episode 1.mp4", LENGTH, "-c:a", "aac", "-b:a", "128k", "-ac", "2")
film("Episode 2.mkv", SECOND, "-c:a", "ac3", "-b:a", "384k", "-ac", "6")  # a sound that TVs like the owner's play as silence
sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
adb("push", TV, "/data/local/tmp/pretend_tv")
sh("chmod", "755", "/data/local/tmp/pretend_tv")
ip = re.search(r"inet (10\.[\d.]+)", sh("ip", "-4", "addr", "show", "wlan0"))[1]
subprocess.Popen([ADB, "shell", f"/data/local/tmp/pretend_tv 0.0.0.0 7000 {LENGTH},{SECOND} 420000 > /data/local/tmp/tv.log 2>&1"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
print(adb("install", "-g", APK, timeout=300).strip().splitlines()[-1], "TV at", ip)

start(PKG)
find("Search or type URL", 90)
time.sleep(4)
maybe_tap("^Got it$", 5)
for attempt in range(4):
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
    print("the TV isn't there yet:", seen[:40], "the TV:", sh("tail", "-3", "/data/local/tmp/tv.log"), sh("pidof", "pretend_tv"))
    sh("input", "keyevent", "BACK")
    time.sleep(1)
sh("input", "keyevent", "BACK") if "Cast to a TV" in seen else None
time.sleep(2)
start(PKG)  # the list may have closed by itself, and then Back left the app
time.sleep(2)
go_to("Videos")
maybe_tap("^Allow access$", 4)
def play_series():
    """The episodes stand in one row for the series, whose main button plays them one after the other."""
    if maybe_tap("^Series ", 3) and maybe_tap("^(Play|Resume) ", 6):
        return True
    try:
        x, y = find("^Episode 1", 3)
    except LookupError:
        print("on the screen:", [label for label, _ in screen()][:30])
        return False
    # Without such a row: a long press shows every option.
    sh("input", "swipe", str(x), str(y), str(x), str(y), "900")
    return maybe_tap("videos from here on the TV$", 10)


for _ in range(6):
    if play_series():
        break
    sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
    time.sleep(5)
    maybe_tap("^Search again$", 1)
time.sleep(3)
for word in ("^Start over$", "^Replace$"):
    maybe_tap(word, 1)
if not wait_for("the film to begin", 40, lambda s: s["film"] != "0" and s["state"] == "PLAYING"):
    print([x for x, _ in screen()])
    print(sh("logcat", "-d", "-t", "200"))
    raise SystemExit(1)

def press(what, action):
    """A button of the notification; where Android draws it in motion, which can't be read, what the button sends."""
    if sdk < 33:
        return maybe_tap(f"^{what}$", 5)
    return "result=0" in sh("am", "broadcast", "-a", f"com.zinccast.app.ACTION_{action}", "-p", PKG, "--ei", "com.zinccast.app.TARGET_EPOCH", "1000003")


def whole_film():
    phase("the app in front", 20)
    sh("am", "start", "-W", "-a", "android.settings.SETTINGS")
    loads = [subprocess.Popen([ADB, "shell", "timeout 45 dd if=/dev/zero of=/dev/null"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) for _ in range(4)]
    phase("a heavy app in front", 45)
    sh("input", "keyevent", "KEYCODE_SLEEP")
    phase("screen off", 45)
    sh("dumpsys", "battery", "unplug")
    sh("dumpsys", "deviceidle", "enable")
    print(sh("dumpsys", "deviceidle", "force-idle", "deep").strip())
    phase("on battery, phone fully asleep (Doze)", 90)
    sh("settings", "put", "global", "low_power", "1")
    phase("and battery saver", 45)
    sh("am", "set-inactive", PKG, "true")
    sh("am", "set-standby-bucket", PKG, "restricted" if sdk >= 31 else "rare")
    phase("and the app marked as rarely used", 45)
    sh("settings", "put", "global", "low_power", "0")
    sh("dumpsys", "deviceidle", "unforce")
    sh("dumpsys", "battery", "set", "ac", "1")
    phase("charger in", 30)
    sh("am", "send-trim-memory", PKG, "COMPLETE" if sdk < 34 else "BACKGROUND")
    sh("am", "memory-factor", "set", "CRITICAL")
    phase("little memory left", 30)
    sh("am", "memory-factor", "reset")
    sh("dumpsys", "battery", "unplug")
    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    tasks = sh("am", "stack", "list")
    task = re.search(rf"taskId=(\d+): {re.escape(PKG)}/", tasks)
    stack = re.findall(r"(?:Stack|RootTask) id=(\d+)[^\n]*(?:\n(?!(?:Stack|RootTask) id=)[^\n]*)*?" + re.escape(PKG), tasks)
    print("task", task and task[1], "stack", stack, sh("am", "stack", "remove", (stack or [task[1] if task else "0"])[0]).strip())
    time.sleep(2)
    print("the app's screen is", "still there" if f"{PKG}/com.zinccast.app.MainActivity" in sh("dumpsys", "activity", "activities") else "gone")
    sh("input", "keyevent", "KEYCODE_SLEEP")
    sh("dumpsys", "deviceidle", "force-idle", "deep")
    phase("the app swiped away, screen off, asleep", 45)
    # As a person does: the buttons in the notification.
    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    sh("cmd", "statusbar", "expand-notifications")
    time.sleep(3)
    press("Pause", "PAUSE")
    paused = wait_for("a pause from the lock screen", 6, lambda s: s["state"] == "PAUSED_PLAYBACK")
    press("Play", "PLAY")
    going = wait_for("play from the lock screen", 6, lambda s: s["state"] == "PLAYING")
    sh("cmd", "statusbar", "collapse")
    print("the notification's buttons without the app's screen:", "work" if paused and going else "don't work")
    # An emulator that is forced asleep doesn't look for its Wi-Fi again.
    sh("dumpsys", "deviceidle", "unforce")
    sh("svc", "wifi", "disable")
    time.sleep(6)
    sh("svc", "wifi", "enable")
    for back in range(60):
        if "inet " in sh("ip", "-4", "addr", "show", "wlan0"):
            break
        time.sleep(1)
    print(f"the Wi-Fi was back after {back} s more")
    phase("after a Wi-Fi drop of 6 s and more", 45)
    sh("input", "keyevent", "KEYCODE_SLEEP")
    sh("dumpsys", "deviceidle", "force-idle", "deep")
    phase("asleep again", 30)
    left = LENGTH - float(status()["at"])
    print(f"the end of the first episode comes in {left:.0f} s")
    if wait_for("the next episode", int(left) + 45, lambda s: s["film"] == "2" and s["state"] == "PLAYING"):
        print("the next episode began by itself")
        phase("the next episode, its sound converted", 45)


print("| what | for | stops | without a picture | broken connections | film moved | processor | TV |\n|---|---|---|---|---|---|---|---|")
def gone():
    """The app is swiped away, the queue plays to its end without it, and only then comes the website's video."""
    tasks = sh("am", "stack", "list")
    task = re.search(rf"taskId=(\d+): {re.escape(PKG)}/", tasks)
    stack = re.findall(r"(?:Stack|RootTask) id=(\d+)[^\n]*(?:\n(?!(?:Stack|RootTask) id=)[^\n]*)*?" + re.escape(PKG), tasks)
    sh("input", "keyevent", "HOME")
    print("swiped away:", sh("am", "stack", "remove", (stack or [task[1] if task else "0"])[0]).strip())
    if "idle" in ONLY:
        sh("dumpsys", "battery", "unplug")
        sh("input", "keyevent", "KEYCODE_SLEEP")
        sh("dumpsys", "deviceidle", "enable")
        sh("dumpsys", "deviceidle", "force-idle", "deep")
        sh("settings", "put", "global", "low_power", "1")
        time.sleep(8)
        sh("settings", "put", "global", "low_power", "0")
    if "bucket" in ONLY:
        sh("am", "set-inactive", PKG, "true")
        sh("am", "set-standby-bucket", PKG, "restricted" if sdk >= 31 else "rare")
    if "memory" in ONLY:
        sh("am", "send-trim-memory", PKG, "COMPLETE" if sdk < 34 else "BACKGROUND")
        sh("am", "memory-factor", "set", "CRITICAL")
        time.sleep(8)
        sh("am", "memory-factor", "reset")
    if "press" in ONLY:
        press("Pause", "PAUSE")
        time.sleep(4)
        press("Play", "PLAY")
        time.sleep(2)
    if "wifi" in ONLY:
        sh("svc", "wifi", "disable")
        time.sleep(6)
        sh("svc", "wifi", "enable")
    wait_for("the next episode", LENGTH + 45, lambda s: s["film"] == "2" and s["state"] == "PLAYING")
    wait_for("its end", SECOND + 45, lambda s: s["film"] == "2" and s["state"] == "STOPPED")
    time.sleep(3)


sh("logcat", "-c")
if ONLY.startswith("gone"):
    gone()
elif ONLY != "website":
    whole_film()
else:
    # The app asks for a few seconds whether to replace what plays: the first film makes room before.
    tap("^Stop casting$")
    wait_for("the first film to stop", 15, lambda s: s["state"] == "STOPPED")
# A website's stream, which the phone passes on to the TV as it comes.
try:
    sh("dumpsys", "deviceidle", "unforce")
    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    given = int(status()["film"])
    sh("am", "start", "-W", "-a", "android.intent.action.VIEW", "-t", "application/x-mpegURL", "-d",
       "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", "-n", f"{PKG}/com.zinccast.app.OpenVideoActivity")
    time.sleep(12)
    if DETAIL:
        import base64
        # Cast is touched where it is: 32 dp from the edge, the player lies on its side.
        # Android 11's three buttons take 64 of the width.
        for n in range(12):
            sh(f"input tap 568 250; sleep {(0.7, 1.1, 0.5)[n % 3]}; input tap {1158 if sdk >= 33 else 1094} {(69, 46)[n // 6]}")
            time.sleep(1.5)
            if "PlayerActivity" not in "".join(x for x in sh("dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in x):
                break
            time.sleep(5)
        print("cast touched at", sh("date", "+%T").strip())
        for n in range(14):
            print(f"picture after-{n}: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode())
            time.sleep(0.3)
    else:
        # The controls stay while the video is paused: a tap for the controls, one on the pause button.
        # How soon they come after a tap depends on how busy the emulator is.
        for gap in (0.7, 1.0, 1.4, 1.8, 0.5, 1.2, 1.6, 2.2):
            try:
                items = dict(screen())
            except SystemExit:  # a screen that moves all the time can't be read: the film is wide, so its middle is here
                items = {"Show player controls": (568, 270)}
            if "Cast to TV" in items and maybe_tap("^Cast to TV$", 1):
                for _ in range(3):
                    try:
                        print("after Cast:", [label for label, _ in screen()][:25])
                    except SystemExit as e:
                        print("after Cast:", e)
                    if any(re.search("^Start over$|^Replace$", label) for label, _ in screen()):
                        break
                break
            # A wide video turns the screen on its side: the middle is where the player says it is.
            x, y = items.get("Show player controls", (270, 600))
            print("on the screen:", list(items)[:12], "middle at", x, y)
            sh(f"input tap {x} {y}; sleep {gap}; input tap {x} {y}")
            time.sleep(2)
    maybe_tap("^Start over$", 3)
    # "Replace what plays?" stays for six seconds only.
    maybe_tap("^Cast$", 1)
    if wait_for("the website's video to begin", 60, lambda s: int(s["film"]) > given and s["state"] == "PLAYING"):
        phase("a website's stream, the app in front", 20)
        sh("am", "start", "-W", "-a", "android.settings.SETTINGS")
        phase("a website's stream, another app in front", 45)
        sh("input", "keyevent", "KEYCODE_SLEEP")
        print(sh("dumpsys", "deviceidle", "force-idle", "deep").strip())
        phase("a website's stream, screen off, asleep", 90)
        sh("dumpsys", "deviceidle", "unforce")
        sh("input", "keyevent", "KEYCODE_WAKEUP")
        sh("wm", "dismiss-keyguard")
        sh("cmd", "statusbar", "expand-notifications")
        time.sleep(3)
        if sdk < 33:
            import base64
            def look(name):
                print(f"picture {name}: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode())
            time.sleep(5)  # the shade opens the first notification by itself, a moment later
            if not any(label == "Stop" for label, _ in screen()):
                maybe_tap("^Expand", 1)
                time.sleep(3)
            look("stop-before")
            print("Stop is at", [at for label, at in screen() if label == "Stop"])
            maybe_tap("^Stop$", 5) or print("in the notifications:", [x for x, _ in screen()][:40])
            time.sleep(1)
            look("stop-after")
            print("Stop in the notification:", "works" if wait_for("a stop", 8, lambda s: s["state"] == "STOPPED") else "doesn't work")
    else:
        print([x for x, _ in screen()])
except LookupError as e:
    print("the website's stream was not tried:", str(e)[:600])
print("--- the TV's own notes")
notes = [x for x in sh("cat", "/data/local/tmp/tv.log").splitlines() if not x.startswith("status")]
print("\n".join(x for x, before in zip(notes, [""] + notes) if x != before))
if DETAIL:
    time.sleep(60)
    pid = sh("pidof", PKG).strip()
    print("--- everything the app logged")
    print("\n".join(x for x in sh("logcat", "-d", "-v", "time", f"--pid={pid}").splitlines() if "EGL_emul" not in x)[-60000:])
print("--- the app's log")
print("\n".join(x for x in sh("logcat", "-d", "-v", "time").splitlines()
                if re.search(r" [A-Z]/Zinc|TvAlone|LocalCastService: |zinc_core|ForegroundService|FATAL|Freez.*zinc|am_kill.*zinc", x) and "MediaSession" not in x)[-9000:])
sh("pkill", "pretend_tv")
