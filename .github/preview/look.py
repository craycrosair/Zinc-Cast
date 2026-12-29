"""Opens a page of this folder in the runner's own Chrome like a phone, touches it, and keeps pictures. Reports script errors."""
import base64, json, os, pathlib, subprocess, sys, threading, time, urllib.request
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

here, out = pathlib.Path(__file__).parent, pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
class Q(SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", 8777), partial(Q, directory=str(here / "page"))).serve_forever, daemon=True).start()
subprocess.Popen([os.path.join(os.environ["CHROMEWEBDRIVER"], "chromedriver"), "--port=9515"], stdout=subprocess.DEVNULL); time.sleep(2)

def rq(method, path, body=None):
    r = urllib.request.Request("http://127.0.0.1:9515" + path, method=method, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    try:
        return json.load(urllib.request.urlopen(r, timeout=60))["value"]
    except urllib.error.HTTPError as e:
        raise RuntimeError(e.read().decode()[:600])

class Phone:
    def __init__(self, w, h, touch=True, dark=True):
        o = {"args": ["--headless=new", "--no-sandbox", "--hide-scrollbars", f"--window-size={w},{h}"] + ([] if dark else [])}
        if touch: o["mobileEmulation"] = {"deviceMetrics": {"width": w, "height": h, "pixelRatio": 2, "touch": True, "mobile": True}}
        self.s = "/session/" + rq("POST", "/session", {"capabilities": {"alwaysMatch": {"browserName": "chrome", "goog:chromeOptions": o, "goog:loggingPrefs": {"browser": "ALL"}}}})["sessionId"]
        rq("POST", self.s + "/goog/cdp/execute", {"cmd": "Emulation.setEmulatedMedia", "params": {"features": [{"name": "prefers-color-scheme", "value": "dark" if dark else "light"}]}})
        rq("POST", self.s + "/url", {"url": "http://127.0.0.1:8777/index.html"}); time.sleep(2.5)
    def js(self, code, *a): return rq("POST", self.s + "/execute/sync", {"script": code, "args": list(a)})
    def shot(self, name):
        p = out / f"{name}.png"; p.write_bytes(base64.b64decode(rq("GET", self.s + "/screenshot")))
        subprocess.run(["convert", str(p), "-resize", "50%" if "wide" not in name else "70%", "-quality", "82", str(p.with_suffix(".jpg"))]); p.unlink()
        for e in rq("POST", self.s + "/se/log", {"type": "browser"}): print("LOG", name, e["level"], e["message"][:300])
        over = self.js("return [document.documentElement.scrollWidth, innerWidth]"); print(name, over, flush=True)
    def at(self, sel):
        r = self.js("const e=[...document.querySelectorAll(arguments[0])].find(x=>{const b=x.getBoundingClientRect();return b.width&&!x.closest('[inert]')});if(!e)return null;e.scrollIntoView({block:'nearest',inline:'nearest'});const b=e.getBoundingClientRect();return [b.x+b.width/2,b.y+b.height/2]", sel)
        if not r: raise LookupError(sel)
        return r
    def move(self, pts, hold=0):
        acts = [{"type": "pointerMove", "duration": 0, "x": round(pts[0][0]), "y": round(pts[0][1])}, {"type": "pointerDown", "button": 0}]
        if hold: acts.append({"type": "pause", "duration": hold})
        acts += [{"type": "pointerMove", "duration": 60, "x": round(x), "y": round(y)} for x, y in pts[1:]]
        self.up = len(acts)
        rq("POST", self.s + "/actions", {"actions": [{"type": "pointer", "id": "f", "parameters": {"pointerType": "touch"}, "actions": acts}]})
    def lift(self): rq("DELETE", self.s + "/actions")
    def tap(self, sel, wait=0.7):
        x, y = self.at(sel)
        rq("POST", self.s + "/actions", {"actions": [{"type": "pointer", "id": "f", "parameters": {"pointerType": "touch"}, "actions": [{"type": "pointerMove", "duration": 0, "x": round(x), "y": round(y)}, {"type": "pointerDown", "button": 0}, {"type": "pause", "duration": 50}, {"type": "pointerUp", "button": 0}]}]}); time.sleep(wait)
    def end(self): rq("DELETE", self.s)

exec((here / "steps.py").read_text())
