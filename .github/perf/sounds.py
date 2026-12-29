"""Every sound format that the app brings a decoder for, in the shrunk app: each test film is opened in the
player and played to its end, and the app's own log says which decoder made its sound.

Usage: sounds.py <adb> <apk> <folder with the test films>
"""
import json
import pathlib
import re
import sys
import time

from phone import adb, find, maybe_tap, sh, small_screen, start

APK, FILMS = sys.argv[2], pathlib.Path(sys.argv[3])
PKG = "com.zinccast.app.debug"
WANT = {"ac3_500.mkv": "ac3", "eac3_600.mp4": "eac3", "dts_700.mkv": "dca", "truehd_800.mkv": "truehd", "mp2_900.ts": "",
        "alac_1000.m4a": "", "surround_1100.mkv": "ac3", "tracks_dts_700_1300.mkv": "dca", "tracks_700_1200.mkv": "", "joined_1200.ts": ""}
TYPES = {"mkv": "video/x-matroska", "mp4": "video/mp4", "ts": "video/mp2t", "m4a": "video/mp4"}
small_screen()
sh("mkdir", "-p", "/sdcard/Movies", "/sdcard/Music")
for f in WANT:
    adb("push", str(FILMS / f), f"/sdcard/{'Music' if f.endswith('m4a') else 'Movies'}/{f}")
sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)
print(adb("install", "-g", APK, timeout=300).strip().splitlines()[-1])
start(PKG)
find("Search or type URL", 90)
time.sleep(3)
maybe_tap("^Got it$", 3)
bad = 0
for f, codec in WANT.items():
    kind = "audio" if f.endswith("m4a") else "video"
    row = sh("content", "query", "--uri", f"content://media/external/{kind}/media", "--projection", "_id:_display_name", "--where", f"\"_display_name='{f}'\"")
    m = re.search(r"_id=(\d+)", row)
    if not m:
        print(f"FAILED: {f} isn't in the phone's list: {row.strip()[:200]}")
        bad += 1
        continue
    sh("logcat", "-c")
    sh("am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", f"content://media/external/{kind}/media/{m[1]}", "-t", TYPES[f.rsplit('.', 1)[1]],
       "-n", f"{PKG}/com.zinccast.app.OpenVideoActivity")
    time.sleep(9)
    sh("input", "keyevent", "BACK")
    time.sleep(3)
    log = sh("logcat", "-d", "-v", "raw", "-s", "ZincPlayback", "ZincPlayer")
    events = []
    for line in log.splitlines():
        try:
            events.append(json.loads(line))
        except ValueError:
            pass
    text = json.dumps(events[-1]) if events else ""
    ok = bool(events) and "fallback" not in log and "error session" not in log and "missing" not in log and (f"FFmpeg {codec}" in log if codec else True)
    print(f"{'ok' if ok else 'FAILED'}: {f}", text[:900], "" if ok else log[-1500:], flush=True)
    bad += not ok
    sh("am", "force-stop", PKG)
crash = PKG in sh("logcat", "-d", "-b", "crash")
print("crash" if crash else "no crash")
sys.exit(1 if bad or crash else 0)
