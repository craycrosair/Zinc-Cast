"""Pictures of every screen and the size of everything that can be touched, for the design audit.
A made-up DLNA TV runs on this machine; the emulator reaches it at 10.0.2.2.

Usage: shots.py <adb> <apk> <folder for pictures>
"""
import pathlib
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from phone import adb, find, maybe_tap, screen, sh, start, tap

OUT = pathlib.Path(sys.argv[3])
OUT.mkdir(parents=True, exist_ok=True)
PKG = "com.zinccast.app.debug"
PORT = 8911


class Tv:
    uri, state, at, since, volume, mute, dur = "", "NO_MEDIA_PRESENT", 0.0, 0.0, 31, 0, 1321


def place():
    return int(Tv.at + (time.time() - Tv.since if Tv.state == "PLAYING" else 0))


def hms(s):
    return f"{s // 3600}:{s // 60 % 60:02}:{s % 60:02}"


DESC = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Living room TV</friendlyName>
<manufacturer>LG Electronics</manufacturer><modelName>LG TV</modelName><UDN>uuid:11111111-2222-3333-4444-555555555555</UDN><serviceList>""" + "".join(
    f"<service><serviceType>urn:schemas-upnp-org:service:{s}:1</serviceType><serviceId>urn:upnp-org:serviceId:{s}</serviceId>"
    f"<SCPDURL>/{s}.xml</SCPDURL><controlURL>/{s}</controlURL><eventSubURL>/{s}/e</eventSubURL></service>"
    for s in ("AVTransport", "RenderingControl", "ConnectionManager")) + "</serviceList></device></root>"


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send(self, body, kind="text/xml; charset=\"utf-8\"", code=200):
        b = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_SUBSCRIBE(self):
        self.send("", code=501)

    def do_GET(self):
        if self.path == "/d.xml":
            return self.send(DESC)
        self.send("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"/>" if self.path.endswith(".xml") else "", code=200)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
        urn, action = self.headers.get("SOAPACTION", "").strip('"').split("#")
        out = {}
        if action == "SetAVTransportURI":
            Tv.uri = re.search(r"<CurrentURI>(.*?)</CurrentURI>", body, re.S)[1]
            Tv.state, Tv.at = "STOPPED", 0
        elif action == "Play":
            Tv.state, Tv.since = "PLAYING", time.time()
        elif action == "Pause":
            Tv.at, Tv.state = place(), "PAUSED_PLAYBACK"
        elif action == "Stop":
            Tv.state, Tv.at = "STOPPED", 0
        elif action == "Seek":
            h, m, s = re.search(r"<Target>(.*?)</Target>", body)[1].split(":")
            Tv.at, Tv.since = int(h) * 3600 + int(m) * 60 + float(s), time.time()
        elif action == "GetTransportInfo":
            out = {"CurrentTransportState": Tv.state, "CurrentTransportStatus": "OK", "CurrentSpeed": 1}
        elif action == "GetPositionInfo":
            out = {"Track": 1, "TrackDuration": hms(Tv.dur), "TrackMetaData": "", "TrackURI": Tv.uri,
                   "RelTime": hms(place()), "AbsTime": hms(place()), "RelCount": 0, "AbsCount": 0}
        elif action == "GetMediaInfo":
            out = {"NrTracks": 1, "MediaDuration": hms(Tv.dur), "CurrentURI": Tv.uri}
        elif action == "GetVolume":
            out = {"CurrentVolume": Tv.volume}
        elif action == "SetVolume":
            Tv.volume = int(re.search(r"<DesiredVolume>(\d+)", body)[1])
        elif action == "GetMute":
            out = {"CurrentMute": Tv.mute}
        elif action == "GetProtocolInfo":
            out = {"Source": "", "Sink": "http-get:*:video/mp4:*,http-get:*:video/x-matroska:*,http-get:*:video/mpeg:*,http-get:*:image/jpeg:*"}
        print("   TV:", action, flush=True)
        self.send('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
                  f'<s:Body><u:{action}Response xmlns:u="{urn}">' + "".join(f"<{k}>{v}</{k}>" for k, v in out.items()) +
                  f"</u:{action}Response></s:Body></s:Envelope>")


threading.Thread(target=ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever, daemon=True).start()
density = 280


def shot(name):
    png = OUT / f"{name}.png"
    png.write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(png), "-q:v", "5", str(OUT / f"{name}.jpg")])
    png.unlink()
    # Everything that can be touched, in dp.
    xml = ""
    for _ in range(3):
        sh("rm", "-f", "/sdcard/ui.xml")
        sh("uiautomator", "dump", "/sdcard/ui.xml")
        xml = sh("cat", "/sdcard/ui.xml")
        if "<hierarchy" in xml:
            break
    print(f"## {name}", flush=True)
    if "<hierarchy" not in xml:
        return
    n_touch = 0
    for n in ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node"):
        if n.get("clickable") == "true" or n.get("focusable") == "true" and n.get("class", "").endswith("SeekBar"):
            x1, y1, x2, y2 = (round(int(v) * 160 / density) for v in re.findall(r"-?\d+", n.get("bounds")))
            label = n.get("content-desc") or n.get("text") or next((c.get("text") or c.get("content-desc") for c in n.iter("node") if c.get("text") or c.get("content-desc")), "?")
            n_touch += 1
            print(f"t {x2 - x1}x{y2 - y1} at {(x1 + x2) // 2},{(y1 + y2) // 2} {label[:70]!r}", flush=True)
    print(f"touchable: {n_touch}", flush=True)


def step(name, *acts, wait=2.5, pic=True):
    try:
        for a in acts:
            a() if callable(a) else tap(a, 20)
        time.sleep(wait)
        if pic:
            shot(name)
        return True
    except Exception as e:  # one screen that can't be reached must not cost the others
        print(f"!! {name}: {type(e).__name__} {str(e)[:900]}", flush=True)
        shot(name + "-failed")
        return False


def back(n=1):
    for _ in range(n):
        sh("input", "keyevent", "BACK")
        time.sleep(1.2)


def fresh():
    sh("am", "force-stop", PKG)
    start(PKG)
    find("Search or type URL|^Home", 90)
    time.sleep(4)


def text(s):
    sh("input", "text", s.replace("&", "\\&"))


def go(name):
    tap("^Navigation: ")
    tap(rf"^{name}$|^{name}[,.]")
    time.sleep(1)


def videos():
    d = OUT.parent / "media"
    (d / "Movies").mkdir(parents=True)
    (d / "Download").mkdir()
    names = ["Movies/Harbour lights S01E01.mkv", "Movies/Harbour lights S01E02.mkv", "Movies/Harbour lights S01E03.mkv",
             "Download/Street food night market.mp4", "Download/Mountain ride 4K.mp4", "Movies/Birthday.mp4"]
    src = ["mandelbrot=s=640x360:r=10", "testsrc2=s=640x360:r=10", "life=s=640x360:r=10:mold=10:life_color=#e08040:death_color=#203040",
           "gradients=s=640x360:r=10:c0=#203050:c1=#e07030", "gradients=s=640x360:r=10:c0=#104030:c1=#c0d060", "rgbtestsrc=s=640x360:r=10"]
    for n, s in zip(names, src):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", s, "-f", "lavfi", "-i", "sine=220", "-t", "60", "-c:v", "libx264",
                        "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac", str(d / n)], check=True)
    adb("push", str(d / "Movies"), "/sdcard/", timeout=300)
    adb("push", str(d / "Download"), "/sdcard/", timeout=300)
    sh("content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary", timeout=300)


def size(w, h, d):
    global density
    density = d
    sh("wm", "size", f"{w}x{h}")
    sh("wm", "density", str(d))
    time.sleep(6)


size(720, 1600, 280)  # 411 x 914 dp, a usual phone
sh("settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
sh("cmd", "overlay", "enable-exclusive", "--category", "com.android.internal.systemui.navbar.gestural")
videos()
print(adb("install", "-r", "-g", sys.argv[2], timeout=300).strip().splitlines()[-1])
fresh()
shot("01-home-first")
maybe_tap("^Got it$", 5)
step("02-home-empty")
step("03-fan", "^Navigation: ")
back()
fresh()
step("04-browser-start", lambda: go("Browser"))
step("05-browser-video-page", "Search or type URL|Search or type|Address", lambda: text("https://www.w3schools.com/html/html5_video.asp"),
     lambda: sh("input", "keyevent", "ENTER"), wait=15)
step("06-found-videos", "^Cast", wait=8)
back()
step("07-page-menu", "^Page menu")
back()
fresh()
step("08-videos", lambda: go("Videos"), wait=5)
step("09-video-sheet", "Mountain ride", wait=2)
step("10-devices", "^Cast to")
if step("11-add-tv", "Add it by address"):
    try:
        text(f"http://10.0.2.2:{PORT}/d.xml")
        time.sleep(1)
        maybe_tap("^Add$|^ADD$|^Connect$", 5)
        time.sleep(10)
        shot("12-casting-dock")
    except Exception as e:
        print("!! add tv", e)
step("13-remote", "^Now casting|Open cast controls|Open remote", wait=3)
step("14-remote-paused", "^Pause$", wait=3)
back()
step("15-videos-while-casting")
fresh()
step("16-home-after", wait=4)
step("17-live-empty", lambda: go("Live TV"))
step("18-live-add", "Add playlist link")
try:
    x, y = find("https://|Playlist link|link", 5)
    sh("input", "tap", str(x), str(y))
    text("https://iptv-org.github.io/iptv/languages/mal.m3u")
    sh("input", "keyevent", "ENTER")
    time.sleep(3)
    shot("19-live-adding")
    maybe_tap("^Add playlist$|^Add$", 5)
    time.sleep(20)
    shot("20-live-channels")
    items = [x for x, _ in screen()]
    print(items[:40])
except Exception as e:
    print("!! live", str(e)[:500])
step("21-live-channel-sheet", lambda: sh("input", "tap", "360", "1000"), wait=2)
back(2)
step("22-live-root")
fresh()
step("23-music", lambda: go("Music"), wait=5)
fresh()
step("24-photos", lambda: go("Photos"), wait=3)
fresh()
step("25-settings", "^Settings$")
fresh()
step("26-player", lambda: go("Videos"), "Harbour lights S01E02", "^Play on this phone", wait=5)
step("27-player-controls", lambda: sh("input", "tap", "360", "800"), wait=0.3)
step("28-player-more", lambda: sh("input", "tap", "360", "800"), "^More options", wait=1)
back(3)
sh("settings", "put", "system", "accelerometer_rotation", "0")
sh("settings", "put", "system", "user_rotation", "1")
fresh()
step("30-landscape-home")
sh("settings", "put", "system", "user_rotation", "0")
size(540, 960, 270)  # 320 x 569 dp
fresh()
step("31-small-home")
step("32-small-videos", lambda: go("Videos"), wait=4)
size(720, 1600, 280)
sh("settings", "put", "system", "font_scale", "1.5")
fresh()
step("33-large-text-home")
step("34-large-text-videos", "^Navigation: ", "^Videos", wait=4)
step("35-large-text-sheet", "Mountain ride")
sh("settings", "put", "system", "font_scale", "1.0")
size(1600, 1200, 240)  # 1067 x 800 dp
fresh()
step("36-tablet-home")
step("37-tablet-videos", "^Videos$|^Videos[,.]", wait=4)
print(sh("logcat", "-d", "-b", "crash")[-2500:])
