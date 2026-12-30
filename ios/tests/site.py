"""A made-up playlist with a guide and two channels (one is off the air), and a page with a video. Usage: site.py PORT FILMS"""
import sys, time
from datetime import datetime, timedelta, timezone
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

port, films, here = int(sys.argv[1]), Path(sys.argv[2]), Path(__file__).parent / "site"
base = f"http://127.0.0.1:{port}"
names = [("News One", "News"), ("Harbour News", "News"), ("Goal Sports", "Sports"), ("Court Side", "Sports"), ("Little Planet", "Kids"), ("Old Movies", "Films"), ("Night Films", "Films"), ("Kitchen Table", "Food"), ("Off Air", "News")]

def playlist():
    return f'#EXTM3U x-tvg-url="{base}/guide.xml"\n' + "".join(f'#EXTINF:-1 tvg-id="c{i}" group-title="{g}",{n}\n{base}/{"gone" if n == "Off Air" else "live"}{i}.m3u8\n' for i, (n, g) in enumerate(names))

def guide():
    t = datetime.now(timezone.utc).replace(minute=0, second=0, microsecond=0)
    f = lambda h: (t + timedelta(hours=h)).strftime("%Y%m%d%H%M%S +0000")
    shows = ["Morning in the Harbour", "The Long Match", "Weather and Tides", "Letters from the Sea"]
    return "<tv>" + "".join(f'<channel id="c{i}"><display-name>{n}</display-name></channel>' for i, (n, _) in enumerate(names)) + \
        "".join(f'<programme start="{f(h)}" stop="{f(h + 1)}" channel="c{i}"><title>{shows[(i + h) % 4]}</title></programme>' for i in range(len(names)) for h in range(-1, 6)) + "</tv>"

def live():
    n = int(time.time() / 2)
    return f"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:{n}\n#EXT-X-DISCONTINUITY-SEQUENCE:{n // 8}\n" + "".join(("#EXT-X-DISCONTINUITY\n" if (n + i) % 8 == 0 and i else "") + f"#EXTINF:2.0,\n{base}/s{(n + i) % 8}.ts\n" for i in range(6))

PAGE = """<!doctype html><meta name=viewport content="width=device-width"><title>Harbour film night</title>
<style>body{font:17px system-ui;margin:0;background:#f7f4ef;color:#222}main{padding:18px}video{width:100%;background:#000}.ad-banner{background:#fd0;height:90px}</style>
<video src="/film.mp4" controls playsinline preload=metadata></video>
<main><h1>Harbour film night</h1><p>Two short films from the harbour, shown on Friday.</p><p><a href="/film2.mp4">The second film</a></p></main>"""

class H(SimpleHTTPRequestHandler):
    def log_message(self, *a): print(self.command, self.path, self.headers.get("Range", ""), self.headers.get("User-Agent", "")[:40], flush=True)
    def do_HEAD(self): self.do_GET()
    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/list.m3u": return self.give(playlist(), "audio/x-mpegurl")
        if p == "/guide.xml": return self.give(guide(), "text/xml")
        if p.startswith("/live"): return self.give(live(), "application/vnd.apple.mpegurl")
        if p == "/page": return self.give(PAGE, "text/html; charset=utf-8")
        f = films / "Harbour Lights (2024).mp4" if p.startswith("/film") else here / p[1:]
        if ".." in p or not f.is_file(): return self.send_error(404)
        self.give(f.read_bytes(), "video/mp4" if p.startswith("/film") else "video/mp2t")
    def give(self, body, kind):
        body = body.encode() if isinstance(body, str) else body
        r, whole = self.headers.get("Range"), len(body)
        if r and r.startswith("bytes="):
            a, _, b = r[6:].partition("-"); a = int(a or 0); b = min(int(b) if b else whole - 1, whole - 1)
            self.send_response(206); self.send_header("Content-Range", f"bytes {a}-{b}/{whole}"); body = body[a:b + 1]
        else: self.send_response(200)
        self.send_header("Content-Type", kind); self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Length", str(len(body))); self.end_headers()
        if self.command != "HEAD": self.wfile.write(body)

ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
