"""Live channels that don't play, in the app itself: it has to say so, stay open, and play the next one.

Usage: live.py <adb> <apk> <mapping.txt or -> <what> [pretend_tv]
  made        channels made here, each broken in its own way, gone through one by one and with Next
  real:I/N    part I of N of a sample of the public iptv-org list, as the owner uses it
  tv          the made channels, sent to a TV
"""
import base64
import http.client
import json
import os
import pathlib
import random
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from phone import ADB, adb, find, go_to, maybe_tap, screen, sh, small_screen, start, tap

APK, MAPPING, WHAT = sys.argv[2:5]
PKG = "com.zinccast.app.debug"
PLAYER = f"{PKG}/com.zinccast.app.player.PlayerActivity"
# For a TV the phone passes a channel on only from a public address: this one is given to the test machine itself.
HOST, PORT, TLS = "44.128.0.5" if WHAT.startswith("tv") else "10.0.2.2", 8912, 8913
WORK = pathlib.Path(tempfile.mkdtemp())
crashes = []

# ------------------------------------------------------------------ the made channels


def ff(*args):
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True)


def segments(name, *codec, seconds=20):
    d = WORK / name
    d.mkdir()
    ff("-f", "lavfi", "-i", f"testsrc2=s=640x360:r=25:d={seconds}", "-f", "lavfi", "-i", f"sine=f=440:r=48000:d={seconds}",
       *codec, "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", "-hls_segment_type", "mpegts", str(d / "all.m3u8"))
    return sorted(d.glob("*.ts"), key=lambda p: int(re.search(r"(\d+)\.ts", p.name)[1]))


H264 = ("-c:v", "libx264", "-preset", "ultrafast", "-g", "50", "-pix_fmt", "yuv420p")
SETS = {}


def make_media():
    SETS["good"] = segments("good", *H264, "-c:a", "aac")
    SETS["mpeg2"] = segments("mpeg2", "-c:v", "mpeg2video", "-c:a", "mp2")
    SETS["hevc"] = segments("hevc", "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none", "-c:a", "aac")
    SETS["ac3"] = segments("ac3", *H264, "-c:a", "ac3")
    SETS["high"] = segments("high", "-c:v", "libx264", "-preset", "ultrafast", "-g", "50", "-pix_fmt", "yuv422p10le", "-c:a", "aac")
    rnd = random.Random(1)
    noise = WORK / "noise"
    noise.mkdir()
    SETS["noise"] = []
    for i in range(10):
        p = noise / f"{i}.ts"
        p.write_bytes(rnd.randbytes(300_000))
        SETS["noise"].append(p)
    for kind in ("good", "mpeg2", "ac3"):  # real streams, damaged on the way
        d = WORK / f"torn-{kind}"
        d.mkdir()
        SETS[f"torn-{kind}"] = []
        for i, src in enumerate(SETS[kind]):
            b = bytearray(src.read_bytes())
            for _ in range(len(b) // 400):
                at = rnd.randrange(len(b))
                if at % 188 > 4:
                    b[at] = rnd.randrange(256)
            (d / f"{i}.ts").write_bytes(b)
            SETS[f"torn-{kind}"].append(d / f"{i}.ts")


def window(kind, extra="", base="", now=None, size=4, only=None):
    """A live list: a few newest pieces, two seconds each, for ever."""
    n = int((now or time.time()) // 2) % 1_000_000
    first = n - size if only is None else only
    many = len(SETS[kind])
    out = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", f"#EXT-X-MEDIA-SEQUENCE:{first}", f"#EXT-X-DISCONTINUITY-SEQUENCE:{first // many}"]
    if extra:
        out.append(extra)
    for i in range(first, first + size):
        if i % many == 0:
            out.append("#EXT-X-DISCONTINUITY")
        out += ["#EXTINF:2.0,", f"{base}/seg/{kind}/{i % many}.ts"]
    return "\n".join(out) + "\n"


MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.42c01e,mp4a.40.2"\n{a}\n#EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.42c01e,mp4a.40.2"\n{b}\n'
HTML = "<!DOCTYPE html><html><head><title>Sorry</title></head><body>This channel is not available.</body></html>" + " " * 3000
seen = {}

M3U8 = "application/vnd.apple.mpegurl"


class Web(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send(self, body, kind=M3U8, code=200, **head):
        b = body if isinstance(body, bytes) else body.encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(b)))
        for k, v in head.items():
            self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        self.wfile.write(b)

    def drop(self):
        self.close_connection = True
        self.connection.close()

    def handle(self):
        try:
            super().handle()
        except OSError:  # a phone that hangs up, or doesn't like the certificate
            pass

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        try:
            self.answer(self.path.split("?")[0])
        except (BrokenPipeError, ConnectionResetError, OSError):
            self.close_connection = True

    def answer(self, path):
        first = seen.setdefault(path, time.time())
        if path.startswith("/seg/"):
            _, _, kind, name = path.split("/")
            return self.send(SETS[kind][int(name[:-3])].read_bytes(), "video/mp2t")
        name = path.strip("/").removesuffix(".m3u8").removesuffix(".mpd").removesuffix(".ts")
        if name.startswith("status-"):
            return self.send(HTML, "text/html", int(name[7:10]))
        if name in SETS:
            return self.send(window(name))
        if name.startswith("loop"):
            return self.send("", code=302, Location=f"/loop{random.randrange(10**6)}.m3u8")
        if name.startswith("same-loop"):
            return self.send("", code=302, Location=path)
        does = {
            "page": lambda: self.send(HTML, "text/html"),
            "empty": lambda: self.send(""),
            "head-only": lambda: self.send("#EXTM3U\n"),
            "no-variants": lambda: self.send("#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-STREAM-INF:BANDWIDTH=1\n"),
            "bad-numbers": lambda: self.send("#EXTM3U\n#EXT-X-TARGETDURATION:x\n#EXT-X-MEDIA-SEQUENCE:-9\n#EXTINF:abc,\nq.ts\n"),
            "bytes": lambda: self.send(random.randbytes(5000)),
            "cut": lambda: self.send(window("good")[:60]),
            "variants-404": lambda: self.send(MASTER.format(a="/status-404.m3u8", b="/status-403.m3u8")),
            "variants-page": lambda: self.send(MASTER.format(a="/page.m3u8", b="/page.m3u8")),
            "variants-one": lambda: self.send(MASTER.format(a="/good.m3u8", b="/status-404.m3u8")),
            "audio-404": lambda: self.send('#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",DEFAULT=YES,AUTOSELECT=YES,URI="/status-404.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="avc1.42c01e,mp4a.40.2",AUDIO="a"\n/good.m3u8\n'),
            "pieces-404": lambda: self.send(re.sub(r"/seg/.*", "/status-404.ts", window("good"))),
            "pieces-page": lambda: self.send(re.sub(r"/seg/.*", "/page", window("good"))),
            "pieces-empty": lambda: self.send(re.sub(r"/seg/.*", "/empty", window("good"))),
            "pieces-hang": lambda: self.send(re.sub(r"/seg/.*", "/hang", window("good"))),
            "key-404": lambda: self.send(window("good", '#EXT-X-KEY:METHOD=AES-128,URI="/status-404"')),
            "key-short": lambda: self.send(window("good", '#EXT-X-KEY:METHOD=AES-128,URI="/key5"')),
            "key-wrong": lambda: self.send(window("good", '#EXT-X-KEY:METHOD=AES-128,URI="/key16"')),
            "key5": lambda: self.send(b"12345", "application/octet-stream"),
            "key16": lambda: self.send(b"0123456789abcdef", "application/octet-stream"),
            "drm": lambda: self.send(window("good", '#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://x",KEYFORMAT="com.apple.streamingkeydelivery",KEYFORMATVERSIONS="1"')),
            "drm-widevine": lambda: self.send(window("good", '#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,KEYID=0x00112233445566778899aabbccddeeff,URI="data:text/plain;base64,AAAAOHBzc2gAAAAA7e+LqXnWSs6jyCfc1R0h7QAAABgSEAARIjNEVWZ3iJmqu8zd7v8aBHRlc3Q=",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",KEYFORMATVERSIONS="1"')),
            "map-404": lambda: self.send(window("good", '#EXT-X-MAP:URI="/status-404.mp4"')),
            "stuck": lambda: self.send(window("good", only=500)),
            "jumps-back": lambda: self.send(window("good", only=500 if time.time() - first > 9 else 9000 + int(time.time() // 2) % 100)),
            "stops-404": lambda: self.send(window("good")) if time.time() - first < 10 else self.send(HTML, "text/html", 404),
            "stops-drop": lambda: self.send(window("good")) if time.time() - first < 10 else self.drop(),
            "stops-page": lambda: self.send(window("good")) if time.time() - first < 10 else self.send(HTML, "text/html"),
            "stops-ended": lambda: self.send(window("good", only=500) + ("#EXT-X-ENDLIST\n" if time.time() - first > 6 else "")),
            "becomes-mpeg2": lambda: self.send(window("good" if time.time() - first < 10 else "mpeg2")),
            "becomes-noise": lambda: self.send(window("good" if time.time() - first < 10 else "noise")),
            "hang": lambda: time.sleep(60),
            "drops": lambda: self.drop(),
            "slow": lambda: (time.sleep(9), self.send(window("good"))),
            "to-nowhere": lambda: self.send("", code=302, Location="http://no-such-host.invalid/x.m3u8"),
            "to-secure": lambda: self.send("", code=302, Location=f"https://{HOST}:{TLS}/good.m3u8"),
            "to-phone": lambda: self.send("", code=302, Location="http://127.0.0.1:8080/x.m3u8"),
            "to-rtmp": lambda: self.send("", code=302, Location="rtmp://example.com/live"),
            "to-nothing": lambda: self.send("", code=302),
            "to-strange": lambda: self.send("", code=302, Location="http://[bad/ x|y.m3u8"),
            "mpd-page": lambda: self.send(HTML, "text/html"),
            "mpd-empty": lambda: self.send('<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" profiles="urn:mpeg:dash:profile:isoff-live:2011"></MPD>', "application/dash+xml"),
            "mpd-404s": lambda: self.send('<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" availabilityStartTime="2020-01-01T00:00:00Z" minimumUpdatePeriod="PT2S" timeShiftBufferDepth="PT30S" minBufferTime="PT2S" profiles="urn:mpeg:dash:profile:isoff-live:2011"><Period id="1" start="PT0S"><AdaptationSet mimeType="video/mp4" codecs="avc1.42c01e"><SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="/status-404.mp4" media="/status-404.m4s"/><Representation id="v" bandwidth="800000" width="640" height="360"/></AdaptationSet></Period></MPD>', "application/dash+xml"),
            "smooth.ism/manifest": lambda: self.send(HTML, "text/html", 404),
            "smooth.isml/Manifest": lambda: self.send(HTML, "text/html"),
            "no-end": self.no_end, "no-end-list": self.no_end_list, "lies": self.lies, "bad-chunks": self.bad_chunks, "old-server": self.old_server,
            "raw": self.raw, "raw-noise": lambda: self.send(random.randbytes(400_000), "video/mp2t"), "raw-stops": self.raw_stops, "raw-page": lambda: self.send(HTML, "video/mp2t"),
        }.get(name)
        does() if does else self.send(HTML, "text/html", 404)

    def stream(self, kind, parts):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        for p in parts:
            self.wfile.write(p)

    def no_end(self):
        self.stream("video/mp2t", (b"\0" * 65536 for _ in range(4000)))

    def no_end_list(self):
        def lines():
            yield b"#EXTM3U\n#EXT-X-TARGETDURATION:2\n"
            for i in range(3_000_000):
                yield b"#EXTINF:2.0,\n/seg/good/0.ts\n" * 100
        self.stream(M3U8, lines())

    def raw(self):
        def parts():
            while True:
                for s in SETS["good"]:
                    yield s.read_bytes()
                    time.sleep(1.8)
        self.stream("video/mp2t", parts())

    def raw_stops(self):
        self.stream("video/mp2t", (s.read_bytes() for s in SETS["good"][:3]))

    def lies(self):
        self.send_response(200)
        self.send_header("Content-Type", M3U8)
        self.send_header("Content-Length", "99999")
        self.end_headers()
        self.wfile.write(window("good").encode())
        self.drop()

    def bad_chunks(self):
        self.wfile.write(b"HTTP/1.1 200 OK\r\nContent-Type: application/x-mpegurl\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nhello\r\n")
        self.drop()

    def old_server(self):
        self.wfile.write(b"ICY 200 OK\r\n\r\n" + b"\0" * 5000)
        self.drop()


def names():
    w = f"http://{HOST}:{PORT}"
    s = f"https://{HOST}:{TLS}"
    hls = ("status-400 status-401 status-403 status-404 status-410 status-429 status-451 status-500 status-503 status-204 status-304 status-999 loop1 same-loop page empty head-only "
           "no-variants bad-numbers bytes cut variants-404 variants-page variants-one audio-404 pieces-404 pieces-page pieces-empty pieces-hang key-404 "
           "key-short key-wrong drm drm-widevine map-404 stuck jumps-back stops-404 stops-drop stops-page stops-ended becomes-mpeg2 becomes-noise hang drops "
           "to-nowhere to-secure to-phone to-rtmp to-nothing to-strange no-end-list lies bad-chunks old-server mpeg2 hevc ac3 high noise torn-good torn-mpeg2 torn-ac3").split()
    out = [(n, f"{w}/{n}.m3u8") for n in hls]
    out += [(f"{n} bare", f"{w}/{n}") for n in "page empty raw raw-noise raw-stops raw-page no-end drops hang status-404 loop1 good".split()]
    out += [(n, f"{w}/{n}.mpd") for n in "mpd-page mpd-empty mpd-404s status-404".split()]
    out += [("smooth", f"{w}/smooth.ism/manifest"), ("smooth live", f"{w}/smooth.isml/Manifest"), ("smooth secure", "https://no-such-host.invalid/live.isml/manifest"),
            ("no host", "http://no-such-host.invalid/x.m3u8"), ("no host secure", "https://no-such-host.invalid/x.m3u8"),
            ("refused", f"http://{HOST}:1/x.m3u8"), ("refused secure", f"https://{HOST}:1/x.m3u8"), ("no route", "http://192.0.2.1/x.m3u8"),
            ("own certificate", f"{s}/good.m3u8"), ("not secure at all", f"https://{HOST}:{PORT}/good.m3u8"), ("wrong name", "https://wrong.host.badssl.com/x.m3u8"),
            ("strange signs", f"{w}/a b|c[1]{{x}}.m3u8"), ("bad port", f"http://{HOST}:99999/x.m3u8"), ("no name", "http:///x.m3u8"), ("no name secure", "https:///x.m3u8"),
            ("bad address", "http://[bad/x.m3u8"), ("bad address secure", "https://[bad/x.m3u8"), ("percent", f"{w}/%zz%.m3u8"), ("underscore", "http://a_b.invalid/x.m3u8"),
            ("letters", "http://пример.invalid/канал.m3u8"), ("long", f"{w}/" + "a" * 5000 + ".m3u8"), ("query", f"{w}/status-404.m3u8?token=a|b&c=\"d\"#x")]
    return out


def serve():
    make_media()
    plain = ThreadingHTTPServer(("0.0.0.0", PORT), Web)
    secure = ThreadingHTTPServer(("0.0.0.0", TLS), Web)
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", str(WORK / "k.pem"), "-out", str(WORK / "c.pem"),
                    "-days", "2", "-subj", "/CN=somewhere.else"], check=True, capture_output=True)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(WORK / "c.pem", WORK / "k.pem")
    secure.socket = ctx.wrap_socket(secure.socket, server_side=True, do_handshake_on_connect=False)
    for s in (plain, secure):
        s.daemon_threads = True
        threading.Thread(target=s.serve_forever, daemon=True).start()


# ------------------------------------------------------------------ looking at the app


def readable(text):
    tool = shutil.which("retrace") or os.path.join(os.environ.get("ANDROID_HOME", ""), "cmdline-tools/latest/bin/retrace")
    if MAPPING == "-" or not os.path.exists(tool):
        return text
    f = WORK / "trace.txt"
    f.write_text(re.sub(r"(?m)^.*?AndroidRuntime: ?", "", text))
    r = subprocess.run([tool, MAPPING, str(f)], capture_output=True, text=True)
    return r.stdout or text + r.stderr


def pid():
    return sh("pidof", PKG).strip().split(" ")[0]


alive = ""


def crashed(during):
    """Whether the app was closed by a fault since the last look; writes down what Android has about it."""
    global alive
    now = pid()
    log = sh("logcat", "-d", "-b", "crash")
    frozen = [x for x in sh("logcat", "-d", "-s", "ActivityManager:E").splitlines() if f"ANR in {PKG}" in x]
    if now == alive and PKG not in log and not frozen:
        return False
    sh("logcat", "-b", "crash", "-c")
    whole = sh("logcat", "-d", "-v", "time")
    print(f"\n!!!!!! CRASH during: {during} (process {alive} -> {now or 'gone'}) frozen: {frozen[:1]}", flush=True)
    print(readable(log)[:9000], flush=True)
    if PKG not in log:
        print("--- no crash text; the end of the log:\n" + "\n".join(x for x in whole.splitlines() if re.search(r"zinc|Zinc|ActivityManager|lowmemorykiller|DEBUG|libc", x))[-5000:], flush=True)
    crashes.append((during, next((x.split("AndroidRuntime:")[-1].strip() for x in log.splitlines() if re.search(r"(Exception|Error)\b.*", x.split("AndroidRuntime:")[-1]) and "FATAL" not in x), log[:200] or "gone")))
    sh("logcat", "-c")
    alive = now
    return True


def texts():
    """What the screen says; empty while it moves too much to be read."""
    sh("rm", "-f", "/sdcard/ui.xml")
    try:
        sh("uiautomator", "dump", "/sdcard/ui.xml", timeout=20)
    except subprocess.TimeoutExpired:
        return []
    x = sh("cat", "/sdcard/ui.xml")
    return [t for pair in re.findall(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"', x) for t in pair if t]


def picture(name):
    print(f"picture {name}: " + base64.b64encode(adb("exec-out", "screencap", "-p", binary=True)).decode(), flush=True)


def opened(url, title, headers=None):
    q = lambda s: "'" + s.replace("'", "'\\''") + "'"
    cmd = f"am start -n {PLAYER} --es com.zinccast.app.player.URL {q(url)} --es com.zinccast.app.player.TITLE {q(title)}"
    for key, name in (("HEADER_UA", "http-user-agent"), ("HEADER_REFERER", "http-referrer")):
        if headers and headers.get(name):
            cmd += f" --es com.zinccast.app.player.{key} {q(headers[name])}"
    return adb("shell", cmd)


def outcome(limit):
    """Waits until the player gave up, or shows a picture."""
    end = time.time() + limit
    last = ""
    while time.time() < end:
        log = [x for x in sh("logcat", "-d", "-s", "ZincPlayback").splitlines() if "ZincPlayback" in x]
        for x in reversed(log):
            m = re.search(r'"event":"(failed|first_frame)"', x)
            if m:
                e = re.search(r'"error":"(\w+)"', x)
                return f"{m[1]} {e[1] if e else ''}".strip()
        last = log[-1][-160:] if log else ""
        if pid() != alive:
            return "the app is gone"
        time.sleep(1)
    return "nothing yet: " + last


def back_in_app():
    global alive
    maybe_tap("^Close app$", 0)
    start(PKG)
    find("Search or type URL", 90)
    time.sleep(4)
    maybe_tap("^Got it$", 4)
    alive = pid()


def by_link(channels, limit, look):
    global alive
    good = f"http://{HOST}:{PORT}/good.m3u8"
    for n, (name, url, head) in enumerate(channels):
        sh("logcat", "-c")
        said = opened(url, name, head)
        if "Error" in said or "Exception" in said:
            print(name, said[:300])
        got = outcome(limit)
        words = [t for t in texts() if len(t) > 25][:2] if look else ""
        dead = crashed(f"{name} {url[:140]}")
        print(f"{n:3} {'CRASH' if dead else 'ok':5} {name[:40]:40} {got[:120]} {words}", flush=True)
        if n % 5 == 4 and not dead:  # left with Back, as people do, and opened anew
            sh("input", "keyevent", "BACK")
            time.sleep(1.5)
            crashed(f"leaving {name}")
        if dead:
            back_in_app()
    if look:
        sh("logcat", "-c")
        opened(good, "good at the end")
        got = outcome(30)
        print("a working channel after all of them:", got)
        if "first_frame" not in got:
            crashes.append(("the working channel at the end", got))


def quickly(channels, gap):
    """Zapping: the next one before the last has given up."""
    for name, url, head in channels:
        opened(url, name, head)
        time.sleep(gap)
        if pid() != alive:
            break
    time.sleep(8)
    if crashed(f"zapping every {gap} s up to {name}"):
        back_in_app()


def home_and_back(channels):
    """The app leaves the screen while a channel is failing, and comes back."""
    for name, url, head in channels:
        opened(url, name, head)
        time.sleep(1.5)
        sh("input", "keyevent", "HOME")
        time.sleep(5)
        sh("am", "start", "-n", f"{PKG}/com.zinccast.app.MainActivity")
        time.sleep(2)
        if crashed(f"Home during {name}"):
            back_in_app()


def add_playlist(url):
    go_to("Live TV")
    tap("Add playlist link")
    for _ in range(4):
        tap("^https://", 10)
        sh("input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 160)
        for i in range(0, len(url), 10):  # a busy emulator loses letters of a long text
            sh("input", "text", url[i:i + 10])
            time.sleep(0.3)
        time.sleep(1)
        if url in texts():
            break
        print("typed:", [t for t in texts() if t.startswith("https://")])
    sh("input", "keyevent", "ENTER")
    for _ in range(20):
        time.sleep(3)
        said = texts()
        if "PLAYLIST LINK (M3U)" not in said:
            break
        if any("unavailable" in t for t in said):
            raise SystemExit(f"the playlist wasn't added: {said}")
        buttons = [at for label, at in screen() if label == "Add playlist"]
        if len(buttons) > 1:  # the title and the button have the same words: the button is the last one
            sh("input", "tap", *map(str, max(buttons, key=lambda at: at[1])))


def with_next(count, seconds):
    """Through the channel list with the player's own Next button."""
    for n in range(count):
        time.sleep(seconds)
        seen_ = texts()
        title = next((t for t in seen_ if t.startswith("T")), "")
        if crashed(f"Next, channel {n} {seen_[:4]}"):
            return n
        print(f"next {n}: {seen_[:6]}", flush=True)
        if not maybe_tap("^Next channel$", 1):
            sh("input", "tap", "270", "300")
            time.sleep(0.8)
            if not maybe_tap("^Next channel$", 3):
                sh("input", "tap", "600", "120")
                maybe_tap("^Next channel$", 3)
    return count


# ------------------------------------------------------------------ on a TV

TV_LIST = "good slow hang stops-404 stops-drop stops-page stops-ended stuck becomes-mpeg2 becomes-noise jumps-back mpeg2 hevc ac3 noise torn-good " \
          "status-403 status-404 status-503 page empty head-only variants-404 variants-one pieces-404 pieces-page key-404 key-wrong drm drops loop1 to-nowhere old-server".split()


def tv_says():
    lines = [x for x in sh("tail", "-n", "40", "/data/local/tmp/tv.log").splitlines() if x.startswith("status ")]
    return dict(x.split("=") for x in lines[-1].split()[1:]) if lines else {}


def why_ended():
    """Android's own record of why the app last ended."""
    said = sh("dumpsys", "activity", "exit-info", PKG)
    return re.findall(r"timestamp=(\S+ \S+).*?reason=(.*?) subreason=(.*?) status=(\S+).*?importance=(\d+).*?description=(.*?) state", said, re.S)[:4]


def service():
    said = sh("dumpsys", "activity", "services", PKG)
    return [x.strip()[:110] for x in said.splitlines() if re.search(r"ServiceRecord|isForeground=", x)]


def watch(what, seconds):
    a = tv_says()
    time.sleep(seconds)
    b = tv_says()
    asked = re.findall(r'cast requested: .*"(.*)"', sh("logcat", "-d", "-s", "ZincMain:I"))[-1:]
    dead = crashed(what)
    print(f"| {what} | {asked} | {seconds} s | {'CRASH' if dead else 'open' if pid() else 'gone'} | TV {b.get('state')} | film {b.get('film')} moved {float(b.get('at', 0)) - float(a.get('at', 0)):.0f} s "
          f"stops {int(b.get('stalls', 0)) - int(a.get('stalls', 0))} | {service()} |", flush=True)
    if dead or not pid():
        print("Android's record:", why_ended(), flush=True)
        if not dead:
            crashes.append((what, f"the app is gone: {why_ended()[:1]}"))
        wake()
        back_in_app()
        channels_page()
    return b


def wake():
    sh("dumpsys", "deviceidle", "unforce")
    sh("dumpsys", "battery", "reset")
    sh("input", "keyevent", "KEYCODE_WAKEUP")
    sh("wm", "dismiss-keyguard")
    time.sleep(2)


def screen_off(battery=True):
    sh("input", "keyevent", "KEYCODE_SLEEP")
    if battery:
        sh("dumpsys", "battery", "unplug")
        sh("dumpsys", "deviceidle", "enable")
        sh("dumpsys", "deviceidle", "force-idle", "deep")


def channels_page():
    """The list of the made channels, from wherever the app is."""
    for _ in range(3):
        if "good tv" in texts():
            return
        try:
            go_to("Live TV")
            time.sleep(2)
            if "good tv" not in texts():
                maybe_tap(r"^raw\.githubusercontent\.com$", 4)
                time.sleep(3)
        except LookupError as e:
            print("the list isn't there:", str(e)[:300])
            maybe_tap("^Close$", 1)  # the remote, or the list of TVs
            start(PKG)
            time.sleep(3)


def channel(name, again=True):
    row = rf"^{re.escape(name)} tv$"
    for n in range(14):
        # The channels watched last stand on top and move when a cast begins: only a row at rest is tapped.
        for _ in range(4):
            at = next((a for label, a in screen() if re.search(row, label)), None)
            if at is None:
                break
            if at == next((a for label, a in screen() if re.search(row, label)), None):
                sh("input", "tap", str(at[0]), str(at[1]))
                return
        up = n < 7
        a, b = ("750", "450") if up else ("450", "750")
        sh("input", "swipe", "270", a, "270", b, "300")
        time.sleep(0.7)
    # The remote's turning wheel keeps Android from reading the screen: out of it, and once more.
    if again:
        print(f"no channel {name}; from the start again: {texts()[:12]}", flush=True)
        sh("input", "keyevent", "BACK")
        channels_page()
        return channel(name, again=False)
    raise LookupError(f"no channel {name}: {texts()[:40]}")


def public_on_tv():
    """One public channel after the other, by a tap in the list, each fifth one with the screen going off."""
    def page():
        go_to("Live TV")
        time.sleep(2)
        if not any(t.endswith(" to favourites") for t in texts()):
            maybe_tap(r"^iptv-org\.github\.io$", 5)
            time.sleep(3)

    page()
    done, end, tries = set(), time.time() + 45 * 60, 0
    while time.time() < end and tries < 6:
        rows = [(m[1], at) for label, at in screen() if (m := re.match(r"Add (.*) to favourites$", label)) and m[1] not in done and 260 < at[1] < 880]
        if not rows:
            sh("input", "swipe", "270", "850", "270", "450", "400")
            time.sleep(1)
            tries += 1
            continue
        tries = 0
        name, (_, y) = rows[0]
        done.add(name)
        before = tv_says()
        sh("input", "tap", "200", str(y))
        off = len(done) % 5 == 0
        if off:
            time.sleep(len(done) % 4)
            screen_off()
            time.sleep(25)
        else:
            time.sleep(11)
        now = tv_says()
        dead = crashed(f"public channel on the TV: {name}{', screen off' if off else ''}")
        if off:
            wake()
            dead = crashed(f"unlocked after {name}") or dead
        print(f"{len(done):3} {'CRASH' if dead else 'open' if pid() else 'gone':5} {name[:44]:44} {'off' if off else ''} TV {now.get('state')} films {before.get('film')} -> {now.get('film')} loaded {now.get('ready')} "
              f"{'' if off else [t for t in texts() if re.search(r'play|answer|offline|kind of|went wrong|available', t)][:2]}", flush=True)
        if dead or not pid():
            print("Android's record:", why_ended(), flush=True)
            back_in_app()
            page()


def on_tv(part):
    subprocess.run(["sudo", "ip", "addr", "add", f"{HOST}/32", "dev", "lo"], check=True)
    rate = int(sum(p.stat().st_size for p in SETS["good"]) / 20)
    adb("push", sys.argv[5], "/data/local/tmp/pretend_tv")
    sh("chmod", "755", "/data/local/tmp/pretend_tv")
    ip = re.search(r"inet (10\.[\d.]+)", sh("ip", "-4", "addr", "show", "wlan0"))[1]
    subprocess.Popen([ADB, "shell", f"/data/local/tmp/pretend_tv 0.0.0.0 7000 86400 {rate} > /data/local/tmp/tv.log 2>&1"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print("the pieces reach the phone:", sh(f"curl -s -o /dev/null -w '%{{http_code}}' http://{HOST}:{PORT}/good.m3u8"))
    sha = os.environ["GITHUB_SHA"]
    public = part.startswith("public-")
    add_playlist(f"https://iptv-org.github.io/iptv/{part[7:]}.m3u" if public else
                 f"https://raw.githubusercontent.com/{os.environ['GITHUB_REPOSITORY']}/{sha}/.github/perf/broken-tv.m3u")
    time.sleep(8)
    print(texts()[:30])
    go_to("Home")
    for _ in range(4):
        tap("^Cast. |^Choose a TV|^Cast to")
        if not maybe_tap("^Pretend TV", 2):
            tap("TV not listed|Add it by address")
            tap("^(http://)?192")
            sh("input", "text", f"http://{ip}:7000/desc.xml")
            time.sleep(1)
            maybe_tap("^Add$", 5) or maybe_tap("^ADD$", 1)
            time.sleep(5)
            maybe_tap("^Pretend TV.*Connect$", 5)
        time.sleep(4)
        seen_ = texts()
        sh("input", "keyevent", "BACK") if "Cast to a TV" in seen_ else None
        if any(x.startswith("Pretend TV") for x in seen_):
            break
        print("the TV isn't there yet:", seen_[:30])
    start(PKG)
    time.sleep(2)
    if public:
        return public_on_tv()
    channels_page()
    if part == "quick":  # a dead one while another plays: the TV still has some seconds of that
        for name in ("status-404", "to-nowhere", "page", "status-503", "variants-404", "status-404"):
            channels_page()
            channel("good")
            watch("a channel that plays", 14)
            channels_page()
            channel(name)
            for _ in range(8):
                said = [t for t in texts() if re.search(r"play|answer|offline|kind of|went wrong|available", t)][:2]
                if said or not pid():
                    break
            watch(f"{name} while another plays; it says {said}", 8)
            print("   and shows:", [t for t in texts() if re.search(r"TV|channel", t)][:6], flush=True)
        channels_page()
        channel("good")
        watch("and a good one after them", 14)
    elif part == "long":
        channel("good")
        watch("a channel, the app in front", 25)
        screen_off(False)
        watch("screen off, charging", 60)
        screen_off()
        watch("screen off, on battery, asleep", 600)
        wake()
        watch("unlocked again", 20)
    elif part == "dying":
        for name in ("stops-404", "stops-drop", "stops-page", "stops-ended", "stuck", "becomes-mpeg2", "becomes-noise", "jumps-back"):
            seen.clear()
            channels_page()
            channel(name)
            time.sleep(6)
            screen_off()
            watch(f"{name}, screen off", 100)
            wake()
            watch(f"{name}, unlocked", 8)
    elif part == "early":
        for name in ("good", "slow", "hang", "status-404", "status-503", "drops", "good"):
            for wait in (0.1, 6):
                channels_page()
                channel(name)
                time.sleep(wait)
                screen_off()
                watch(f"{name}, screen off after {wait} s", 45)
                wake()
                watch(f"{name}, unlocked", 5)
    else:
        for name in TV_LIST:
            channels_page()
            channel(name)
            watch(name, 22)
            print("   says:", [t for t in texts() if re.search(r"play|TV|channel|server|stream", t)][:6], flush=True)
        for _ in range(3):  # quickly from one to the next
            channels_page()
            for name in ("status-404", "page", "hang", "good", "drops", "key-404"):
                channel(name)
                time.sleep(0.6)
            watch("quickly from one to the next", 25)


adb("root")
time.sleep(3)
adb("wait-for-device")
print("Android", sh("getprop", "ro.build.version.release").strip())
small_screen()
serve()
print(adb("install", "-g", APK, timeout=300).strip().splitlines()[-1])
sh("logcat", "-b", "all", "-G", "8M")
sh("settings", "put", "global", "hide_error_dialogs", "1")
back_in_app()
made = [(n, u, None) for n, u in names()]

if WHAT == "made":
    by_link(made, 32, True)
elif WHAT == "zap":
    home_and_back(made[::6])
    for gap in (0.3, 1.0, 2.5):
        quickly(made, gap)
elif WHAT.startswith("list"):
    # The same channels as a playlist, from the app's own list and with Next. The list is in this repository.
    sha = os.environ["GITHUB_SHA"]
    add_playlist(f"https://raw.githubusercontent.com/{os.environ['GITHUB_REPOSITORY']}/{sha}/.github/perf/broken.m3u")
    time.sleep(8)
    print(texts())
    tap("^status-400 0$", 20)
    with_next(len(made), 12)
elif WHAT.startswith("real"):
    part, of = map(int, WHAT[5:].split("/"))
    text = urllib.request.urlopen("https://iptv-org.github.io/iptv/index.m3u", timeout=60).read().decode()
    found, name, head = [], "", {}
    for line in text.splitlines():
        if line.startswith("#EXTINF"):
            name, head = line.rsplit(",", 1)[-1], dict(re.findall(r'(http-user-agent|http-referrer)="([^"]*)"', line))
        elif line.startswith("#EXTVLCOPT:"):
            k, _, v = line[11:].partition("=")
            head[k] = v
        elif line and not line.startswith("#"):
            found.append((name, line.strip(), head))
    print(len(found), "channels in the list; kinds:", {k: sum(1 for _, u, _ in found if re.search(k, u)) for k in (r"^http:", r"^https:", r"^(?!http)", r"\.m3u8", r"\.mpd", r"\.isml?/", r"\.ts\b")})
    odd = [c for c in found if not re.search(r"\.m3u8", c[1])]
    random.Random(7).shuffle(found)
    random.Random(7).shuffle(odd)
    mine = (odd[:120] + found[:520])[part::of]
    by_link(mine, 14, False)
    quickly(mine[:60], 1.5)
elif WHAT.startswith("tv"):
    on_tv(WHAT[3:])

print("\n======", len(crashes), "faults")
for c in crashes:
    print("FAULT", c)
raise SystemExit(1 if crashes else 0)
