#!/usr/bin/env python3
"""Runs SpeedTest on versions of the app in turn, on one emulator, and compares.

speed.py ADB APKS CLIPS ROUNDS "TESTS" LABEL...   (APKS/LABEL/app.apk and APKS/LABEL/test.apk)
"""
import re
import statistics
import subprocess
import sys
import time

ADB, APKS, CLIPS, ROUNDS, TESTS, LABELS = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), sys.argv[5].split(), sys.argv[6:]
APP = "com.zinccast.app.debug"


def adb(*a, limit=180):
    return subprocess.run([ADB, *a], capture_output=True, text=True, timeout=limit, errors="replace")


def must(*a, limit=180):
    r = adb(*a, limit=limit)
    if r.returncode:
        sys.exit(f"{a}: {r.stdout}{r.stderr}")
    return r.stdout


for k in ("window_animation_scale", "transition_animation_scale"):
    adb("shell", "settings", "put", "global", k, "0")
adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
adb("shell", "wm", "dismiss-keyguard")
must("push", CLIPS, "/data/local/tmp/speed", limit=300)
must("shell", "chmod", "-R", "a+rX", "/data/local/tmp/speed")

seen = {}
for n in range(ROUNDS):
    # In turn, and the other way round every second time: the emulator gets slower or faster with time.
    for label in LABELS if n % 2 == 0 else LABELS[::-1]:
        for p in (APP, APP + ".test"):
            adb("uninstall", p)
        must("install", "-g", f"{APKS}/{label}/app.apk", limit=300)
        must("install", "-g", f"{APKS}/{label}/test.apk", limit=300)
        must("shell", "run-as", APP, "sh", "-c", "'mkdir -p files && cp -r /data/local/tmp/speed files/speed'", limit=300)
        time.sleep(8)
        for test in TESTS:
            # A film seen before begins with a question; each try begins as if it was new.
            adb("shell", "run-as", APP, "rm", "-f", "files/playback_memory.json")
            out = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", f"com.zinccast.app.SpeedTest#{test}",
                      APP + ".test/androidx.test.runner.AndroidJUnitRunner", limit=400).stdout
            got = re.findall(r"INSTRUMENTATION_STATUS: speed=(.*?)\|(.*?)\|(-?\d+)", out)
            print(f"--- round {n + 1} {label} {test}: {len(got)} values", flush=True)
            if "OK (1 test)" not in out:
                print(out[-3000:])
                print(adb("logcat", "-d", "-b", "crash").stdout[-3000:], flush=True)
            print("    " + "; ".join(f"{what} {value}" for _, what, value in got), flush=True)
            print("    " + " / ".join(adb("logcat", "-d", "-v", "time", "-s", "ZincPreview").stdout.splitlines()[1:][-8:]), flush=True)
            adb("logcat", "-c")
            for where, what, value in got:
                seen.setdefault((where, what), {}).setdefault(label, []).append(int(value))


def cell(v):
    return f"{statistics.median(v):.0f} ({min(v)} to {max(v)})" if v else "-"


print("| | " + " | ".join(LABELS) + " |")
print("|" + "---|" * (len(LABELS) + 1))
for (where, what), by in seen.items():
    print(f"| {where}, {what} | " + " | ".join(cell(by.get(x, [])) for x in LABELS) + " |")
