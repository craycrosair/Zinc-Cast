"""Pictures of every screen and the size of everything that can be touched, for the design audit.
A made-up DLNA TV runs on this machine; the emulator reaches it at 10.0.2.2.

Usage: shots.py <adb> <apk> <folder for pictures>
"""
import pathlib
import math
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
    for _ in range(2):
        sh("rm", "-f", "/sdcard/ui.xml")
        try:
            sh("uiautomator", "dump", "/sdcard/ui.xml", timeout=25)
        except subprocess.TimeoutExpired:
            continue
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


def hold(pattern):
    x, y = find(pattern, 20)
    sh("input", "swipe", str(x), str(y), str(x), str(y), "900")


def turn():
    """A quarter turn on the remote's outer ring, from the right to below; the finger stays down for the picture."""
    x1, y1 = find("^Volume up$", 10)
    x2, y2 = find("^Volume down$", 10)
    cx, cy = x1, (y1 + y2) // 2
    r = int((y2 - y1) * 0.95)
    ev = lambda what, a: sh("input", "motionevent", what, str(int(cx + r * math.cos(a))), str(int(cy + r * math.sin(a))))
    ev("DOWN", 0.35)
    for k in range(1, 9):
        ev("MOVE", 0.35 + k * 0.16)
    time.sleep(1.5)
    shot("16-remote-turning")
    ev("UP", 0.35 + 8 * 0.16)


def many_tracks():
    """A film with 4 sounds and 15 subtitles."""
    f = OUT.parent / "long.mkv"
    srt = OUT.parent / "a.srt"
    srt.write_text("1\n00:00:01,000 --> 00:00:58,000\nThe road goes on.\n")
    langs = "ara:Arabic chi:Chinese_(Simplified) chi:Chinese_(Traditional) eng:English eng:English,_hard_of_hearing eng:English,_signs fre:French ger:German hin:Hindi ind:Indonesian mal:Malayalam spa:Spanish spa:Spanish_(Latin_America) tam:Tamil tel:Telugu".split()
    sounds = "jpn:Original eng:Dub hin:Stereo tam:Stereo".split()
    cmd = ["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "gradients=s=640x360:r=10:c0=#30406a:c1=#d9703a", "-f", "lavfi", "-i", "sine=220", "-i", str(srt), "-t", "60", "-map", "0:v"]
    for _ in sounds: cmd += ["-map", "1:a"]
    for _ in langs: cmd += ["-map", "2:s"]
    for kind, l in (("a", sounds), ("s", langs)):
        for n, t in enumerate(l):
            code, title = t.split(":")
            cmd += [f"-metadata:s:{kind}:{n}", f"language={code}", f"-metadata:s:{kind}:{n}", f"title={title.replace('_', ' ')}"]
    subprocess.run(cmd + ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac", "-c:s", "srt", str(f)], check=True)
    adb("push", str(f), "/sdcard/Movies/The long road south.mkv", timeout=300)


def paused():
    maybe_tap("^Start over", 3)
    time.sleep(6)
    Tv.at, Tv.state = 299, "PAUSED_PLAYBACK"
    time.sleep(3)


def home_film():
    """With the rail at the side there is no round menu."""
    tap("^Videos$")
    tap("^Birthday", 20)
    maybe_tap("^Start over", 3)
    time.sleep(6)
    Tv.at, Tv.state = 299, "PAUSED_PLAYBACK"  # a time that runs leaves the screen reader no pause
    time.sleep(3)


REMOTE = "Now casting|Open cast controls|Open remote"


def film():
    """One tap sends the film to the TV; the remote opens from the bar."""
    go("Videos")
    tap("long road south", 20)
    maybe_tap("^Start over", 3)
    time.sleep(6)
    Tv.at, Tv.state = 299, "PAUSED_PLAYBACK"  # a time that runs leaves the screen reader no pause
    time.sleep(3)

size(720, 1600, 280)  # 411 x 914 dp, a usual phone
sh("settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
sh("cmd", "overlay", "enable-exclusive", "--category", "com.android.internal.systemui.navbar.gestural")
try:
    many_tracks()
except Exception as e:
    print("!! tracks", str(e)[:300])
videos()
print(adb("install", "-r", "-g", sys.argv[2], timeout=300).strip().splitlines()[-1])
fresh()
shot("01-home-first")
maybe_tap("^Got it$", 5)
fresh()
step("02-menu", "^Navigation: ")
back()
step("03-videos", lambda: go("Videos"), wait=5)
step("04-series", "^Series Harbour|^Harbour lights")
back()
step("05-video-more", lambda: hold("Mountain ride"), wait=2)
step("06-devices", "^Cast to")
if step("07-add-tv", "Add it by address"):
    try:
        address = f"http://10.0.2.2:{PORT}/d.xml"
        for turn_ in range(3):
            if turn_:  # half an address from the try before
                sh("input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 60)
            text(address)  # the field has the focus from the start
            time.sleep(2)
            seen = [label for label, _ in screen()]
            print("typed:", seen)
            if any("d.xml" in x for x in seen):
                break
            maybe_tap("^192.168.1.20", 3)
        shot("07b-address")
        tap("^Add$|^ADD$", 10)
        time.sleep(10)
        Tv.at, Tv.state = 299, "PAUSED_PLAYBACK"
        time.sleep(4)
        shot("08-casting-dock")
        print(sh("logcat", "-d", "-s", "ZincMain:I", "ZincCore:I")[-1500:])
    except Exception as e:
        print("!! add tv", e)
step("09-home-casting", lambda: go("Home"), wait=2)
step("10-remote", REMOTE, wait=3)
step("11-remote-more", "^More$")
back(2)
# One tap replaces what the TV plays.
step("12-tap-plays", film, wait=1)
step("13-remote-film", REMOTE, wait=4, pic=False)
Tv.since, Tv.state = time.time(), "PLAYING"
time.sleep(4)
(OUT / "13-remote-film.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(OUT / "13-remote-film.png"), "-q:v", "5", str(OUT / "13-remote-film.jpg")])
(OUT / "13-remote-film.png").unlink()
Tv.at, Tv.state = place(), "PAUSED_PLAYBACK"
time.sleep(4)
step("14-subtitles", "^Subtitles", wait=2)
step("15-subtitles-search", "Find a language", lambda: text("mal"), wait=2)
back(2)
step("15b-audio", "^Audio")
back()
try:
    turn()
except Exception as e:
    print("!! turn", str(e)[:300])
back(2)
fresh()
step("17-search", "Search or type URL", lambda: text("har"), wait=4)
fresh()
step("18-live-empty", lambda: go("Live TV"))
step("19-live-add", "Add playlist link")
try:
    x, y = find("^https://", 5)
    sh("input", "tap", str(x), str(y))
    text("https://iptv-org.github.io/iptv/languages/mal.m3u")
    sh("input", "keyevent", "ENTER")
    time.sleep(3)
    maybe_tap("^Add playlist$|^Add$", 5)
    time.sleep(20)
    shot("20-live-channels")
    for _ in range(4):
        maybe_tap("^Add .* to favourites|^Star |to favourites$", 4)
        time.sleep(1)
    sh("input", "tap", "360", "1000")
    time.sleep(6)
    shot("21-channel-on-tv")
except Exception as e:
    print("!! live", str(e)[:500])
back()
Tv.at, Tv.state = 13, "PAUSED_PLAYBACK"
time.sleep(3)
step("22-remote-channel", REMOTE, wait=2)
step("23-channel-list", "^Channels$")
back(3)
step("24-live-mine", lambda: go("Live TV"), wait=3)
fresh()
step("25-home-favourites", wait=3)
sh("input", "swipe", "360", "1200", "360", "500", "300")
step("26-home-scrolled", wait=2)
fresh()
step("27-music", lambda: go("Music"), wait=5)
fresh()
step("28-photos", lambda: go("Photos"), wait=3)
fresh()
step("29-settings", "^Settings$")
step("30-settings-more", "^More settings")
# The TV goes, so that a tap plays on the phone.
fresh()
step("31-remote-stop", film, REMOTE, "^Stop casting", wait=2)
step("32-phone-player", lambda: go("Videos"), lambda: hold("Street food"), "^Play on this phone", wait=5)
def middle():
    """The controls appear and the button in the middle is pressed: paused, they stay."""
    w, h = 1600, 720
    sh(f"input tap {w // 2} {h // 2}; sleep 0.8; input tap {w // 2} {h // 2}")
    time.sleep(2)


middle()
step("33-player-controls", wait=1)
step("34-player-more", "^More options", wait=1)
back(1)
step("35-resume-question", fresh, lambda: go("Videos"), "long road south", wait=3)
back(2)
sh("settings", "put", "system", "accelerometer_rotation", "0")
sh("settings", "put", "system", "user_rotation", "1")
fresh()
step("40-landscape-home")
step("41-landscape-remote", home_film, REMOTE, wait=3)
sh("settings", "put", "system", "user_rotation", "0")
size(540, 960, 270)  # 320 x 569 dp
fresh()
step("42-small-home")
step("43-small-remote", lambda: go("Videos"), "^Birthday", paused, wait=3) and step("43-small-remote", REMOTE, wait=3)
back()
step("44-small-videos", lambda: go("Videos"), wait=4)
size(720, 1600, 280)
sh("settings", "put", "system", "font_scale", "1.5")
fresh()
step("45-large-text-home")
step("46-large-text-remote", film, REMOTE, wait=3)
back()
step("47-large-text-videos", "^Navigation: ", "^Videos", wait=4)
sh("settings", "put", "system", "font_scale", "1.0")
size(1600, 1200, 240)  # 1067 x 800 dp
fresh()
step("48-tablet-home")
step("49-tablet-remote", home_film, REMOTE, wait=3)
back()
size(720, 1600, 280)
fresh()
step("50-light-settings", "^Settings$", "^Theme|^Appearance", "^Light", wait=4)
fresh()
step("51-light-home")
step("52-light-remote", film, REMOTE, wait=3)
back()
step("53-light-menu", "^Navigation: ")
print(sh("logcat", "-d", "-b", "crash")[-2500:])
