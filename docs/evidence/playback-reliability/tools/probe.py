#!/usr/bin/env python3
"""Stage-by-stage probe of M3U channels: URL -> redirects -> TLS -> manifest -> variant -> segment -> codecs.

Usage: probe.py <playlist.m3u> <out.json> [ua-mode: app|declared|both]
Does not bypass anything: TLS is verified, no auth/DRM handling. Prints a redacted table.
"""
import json, re, ssl, socket, sys, time, urllib.request, urllib.error, urllib.parse
from concurrent.futures import ThreadPoolExecutor

APP_UA = "ZincCast"
BROWSER_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
TIMEOUT = 15
SEG_CAP = 1_500_000

def redact(u):
    p = urllib.parse.urlsplit(u)
    return urllib.parse.urlunsplit((p.scheme, p.netloc, p.path, "…" if p.query else "", ""))

def parse_m3u(text):
    out, cur = [], None
    for raw in text.splitlines():
        l = raw.strip()
        if l.startswith("#EXTINF"):
            stripped = re.sub(r'\s[\w-]+="[^"]*"', '', l)
            name = stripped.split(",", 1)[1].strip() if "," in stripped else "?"
            ua = re.search(r'http-user-agent="([^"]*)"', l)
            ref = re.search(r'http-referrer="([^"]*)"', l)
            cur = {"name": name, "ua": ua.group(1) if ua else None, "referrer": ref.group(1) if ref else None}
        elif l.startswith("#EXTVLCOPT:http-user-agent=") and cur is not None:
            cur["ua"] = cur.get("ua") or l.split("=", 1)[1]
        elif l.startswith("#EXTVLCOPT:http-referrer=") and cur is not None:
            cur["referrer"] = cur.get("referrer") or l.split("=", 1)[1]
        elif l and not l.startswith("#") and cur is not None:
            cur["url"] = l; out.append(cur); cur = None
    return out

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k): return None

OPENER = urllib.request.build_opener(NoRedirect)

def fetch(url, ua, referrer=None, cap=None, hops=None):
    """GET following redirects manually; returns dict with chain/status/ctype/body/timings/error."""
    hops = [] if hops is None else hops
    t0 = time.monotonic()
    for _ in range(6):
        hdr = {"User-Agent": ua, "Accept": "*/*"}
        if referrer: hdr["Referer"] = referrer
        req = urllib.request.Request(url, headers=hdr)
        try:
            r = OPENER.open(req, timeout=TIMEOUT)
            ttfb = time.monotonic() - t0
            body = r.read(cap) if cap else r.read(4_000_000)
            dt = time.monotonic() - t0
            return {"status": r.status, "ctype": r.headers.get("Content-Type"), "final": url, "hops": hops,
                    "body": body, "ttfb": ttfb, "total": dt}
        except urllib.error.HTTPError as e:
            if e.code in (301, 302, 303, 307, 308) and e.headers.get("Location"):
                nxt = urllib.parse.urljoin(url, e.headers["Location"])
                hops.append({"code": e.code, "from": urllib.parse.urlsplit(url).scheme, "to": urllib.parse.urlsplit(nxt).scheme, "host": urllib.parse.urlsplit(nxt).hostname})
                url = nxt; continue
            return {"status": e.code, "ctype": e.headers.get("Content-Type") if e.headers else None, "final": url, "hops": hops, "error": f"HTTP {e.code}", "total": time.monotonic() - t0}
        except urllib.error.URLError as e:
            r = e.reason
            if isinstance(r, ssl.SSLCertVerificationError): kind = f"TLS: {r.verify_message}"
            elif isinstance(r, ssl.SSLError): kind = f"TLS: {r}"
            elif isinstance(r, socket.gaierror): kind = "DNS failure"
            elif isinstance(r, (TimeoutError, socket.timeout)): kind = "timeout"
            elif isinstance(r, ConnectionRefusedError): kind = "connection refused"
            else: kind = f"network: {r}"
            return {"final": url, "hops": hops, "error": kind, "total": time.monotonic() - t0}
        except (TimeoutError, socket.timeout):
            return {"final": url, "hops": hops, "error": "timeout", "total": time.monotonic() - t0}
        except Exception as e:  # noqa
            return {"final": url, "hops": hops, "error": f"network: {type(e).__name__}: {e}", "total": time.monotonic() - t0}
    return {"final": url, "hops": hops, "error": "too many redirects", "total": time.monotonic() - t0}

def attrs(line):
    return dict((m.group(1), m.group(2) or m.group(3)) for m in re.finditer(r'([A-Z0-9-]+)=(?:"([^"]*)"|([^,]*))', line))

TS_TYPES = {0x01: "MPEG-1 video", 0x02: "MPEG-2 video", 0x03: "MP1/2 audio", 0x04: "MP2 audio", 0x0F: "AAC (ADTS)",
            0x11: "AAC (LATM)", 0x1B: "H.264", 0x24: "H.265/HEVC", 0x81: "AC-3", 0x87: "E-AC-3", 0x15: "ID3 metadata",
            0x06: "private (PES)", 0x86: "SCTE-35", 0xDB: "SAMPLE-AES H.264", 0xCF: "SAMPLE-AES AAC", 0xC1: "SAMPLE-AES AC-3"}

def ts_streams(b):
    if len(b) < 188 or b[0] != 0x47: return None
    pmt_pid, out = None, None
    for off in range(0, len(b) - 188, 188):
        p = b[off:off + 188]
        if p[0] != 0x47: return None
        pid = ((p[1] & 0x1F) << 8) | p[2]; pusi = p[1] & 0x40; afc = (p[3] >> 4) & 3
        i = 4
        if afc in (2, 3): i += 1 + p[4]
        if afc == 2 or not pusi or i >= 188: continue
        i += 1 + p[i]  # pointer field
        if pid == 0 and pmt_pid is None:
            sec_len = ((p[i + 1] & 0x0F) << 8) | p[i + 2]
            j = i + 8
            while j + 4 <= i + 3 + sec_len - 4:
                prog = (p[j] << 8) | p[j + 1]; ppid = ((p[j + 2] & 0x1F) << 8) | p[j + 3]
                if prog != 0: pmt_pid = ppid; break
                j += 4
        elif pmt_pid is not None and pid == pmt_pid:
            sec_len = ((p[i + 1] & 0x0F) << 8) | p[i + 2]
            pil = ((p[i + 10] & 0x0F) << 8) | p[i + 11]
            j = i + 12 + pil; end = min(i + 3 + sec_len - 4, 188)
            out = []
            while j + 5 <= end:
                st = p[j]; el = ((p[j + 3] & 0x0F) << 8) | p[j + 4]
                out.append(TS_TYPES.get(st, f"0x{st:02x}")); j += 5 + el
            return out
    return out

def sniff(b):
    if not b: return "empty"
    if b[:1] == b"\x47" and (len(b) < 189 or b[188:189] == b"\x47"): return "mpeg-ts"
    if b[4:8] in (b"ftyp", b"styp", b"moof", b"sidx"): return "fmp4"
    if b[:3] == b"ID3" or (b[0] == 0xFF and (b[1] & 0xF6) == 0xF0): return "aac/id3"
    if b[:7] == b"#EXTM3U": return "m3u8"
    if b.lstrip()[:5].lower() in (b"<!doc", b"<html"): return "html"
    if b[:4] == b"\x1aE\xdf\xa3": return "matroska/webm"
    return "unknown"

def probe(ch, ua_mode):
    ua = APP_UA if ua_mode == "app" else (ch.get("ua") or BROWSER_UA)
    if ua.startswith("#EXTVLCOPT"): ua = ua.split("=", 1)[1]
    r = {"name": ch["name"], "url": redact(ch["url"]), "scheme": urllib.parse.urlsplit(ch["url"]).scheme,
         "declared_ua": bool(ch.get("ua")), "declared_referrer": bool(ch.get("referrer")), "ua_used": "app" if ua_mode == "app" else "declared/browser"}
    m = fetch(ch["url"], ua, ch.get("referrer"))
    r["hops"] = m.get("hops"); r["manifest_ms"] = int(m["total"] * 1000)
    r["downgrade_redirect"] = any(h["from"] == "https" and h["to"] == "http" for h in m.get("hops") or [])
    if m.get("error"):
        r["stage"] = "manifest"; r["error"] = m["error"]; return r
    r["ctype"] = m.get("ctype"); body = m["body"]; kind = sniff(body)
    r["manifest_kind"] = kind
    if kind != "m3u8":
        r["stage"] = "manifest"; r["error"] = f"not an HLS playlist ({kind})" if kind != "mpeg-ts" else None
        if kind == "mpeg-ts": r["container"] = "mpeg-ts (progressive)"; r["streams"] = ts_streams(body); r["stage"] = "ok"
        return r
    text = body.decode("utf-8", "replace"); base = m["final"]
    lines = [l.strip() for l in text.splitlines()]
    variants = []
    for i, l in enumerate(lines):
        if l.startswith("#EXT-X-STREAM-INF"):
            a = attrs(l.split(":", 1)[1]); uri = next((x for x in lines[i + 1:] if x and not x.startswith("#")), None)
            if uri: variants.append({"bw": int(a.get("BANDWIDTH", 0) or 0), "codecs": a.get("CODECS"), "res": a.get("RESOLUTION"), "uri": urllib.parse.urljoin(base, uri), "audio": a.get("AUDIO")})
    r["master"] = bool(variants)
    media_text, media_base = text, base
    if variants:
        r["variants"] = [{k: v for k, v in x.items() if k != "uri"} for x in variants]
        r["alt_audio"] = any(l.startswith("#EXT-X-MEDIA") and "TYPE=AUDIO" in l and "URI=" in l for l in lines)
        v = sorted(variants, key=lambda x: x["bw"])[0]
        mm = fetch(v["uri"], ua, ch.get("referrer"))
        r["media_ms"] = int(mm["total"] * 1000)
        if mm.get("error"):
            r["stage"] = "variant playlist"; r["error"] = mm["error"]; return r
        if sniff(mm["body"]) != "m3u8":
            r["stage"] = "variant playlist"; r["error"] = f"variant is not a playlist ({sniff(mm['body'])})"; return r
        media_text, media_base = mm["body"].decode("utf-8", "replace"), mm["final"]
    ml = [l.strip() for l in media_text.splitlines()]
    keys = [attrs(l.split(":", 1)[1]).get("METHOD") for l in ml if l.startswith("#EXT-X-KEY")]
    r["encryption"] = sorted(set(k for k in keys if k and k != "NONE")) or None
    r["fmp4_map"] = any(l.startswith("#EXT-X-MAP") for l in ml)
    r["endlist"] = "#EXT-X-ENDLIST" in ml
    td = next((l.split(":", 1)[1] for l in ml if l.startswith("#EXT-X-TARGETDURATION")), None)
    r["target_duration"] = td
    segs = [l for l in ml if l and not l.startswith("#")]
    r["segments_listed"] = len(segs)
    if not segs:
        r["stage"] = "media playlist"; r["error"] = "no segments"; return r
    if r["encryption"] and any(k != "AES-128" for k in r["encryption"]):
        r["stage"] = "drm"; r["error"] = f"encrypted ({','.join(r['encryption'])})"; return r
    seg_url = urllib.parse.urljoin(media_base, segs[-1] if not r["endlist"] else segs[0])
    s = fetch(seg_url, ua, ch.get("referrer"), cap=SEG_CAP)
    if s.get("error"):
        r["stage"] = "segment"; r["error"] = s["error"]; return r
    b = s["body"]; r["segment_kind"] = sniff(b); r["segment_bytes"] = len(b)
    r["segment_ms"] = int(s["total"] * 1000)
    r["throughput_kbps"] = int(len(b) * 8 / max(s["total"] - s["ttfb"], 0.001) / 1000) if len(b) > 50_000 else None
    if r["segment_kind"] == "mpeg-ts": r["streams"] = ts_streams(b)
    if r["segment_kind"] in ("html", "unknown", "empty"):
        r["stage"] = "segment"; r["error"] = f"segment is not media ({r['segment_kind']})"; return r
    r["stage"] = "ok"
    return r

def main():
    chans = parse_m3u(open(sys.argv[1], encoding="utf-8", errors="replace").read())
    mode = sys.argv[3] if len(sys.argv) > 3 else "app"
    with ThreadPoolExecutor(12) as ex:
        res = list(ex.map(lambda c: probe(c, mode), chans))
    json.dump(res, open(sys.argv[2], "w"), indent=1)
    for x in res:
        print(f"{x['stage']:<17} {x.get('error') or '':<38.38} {x['name'][:40]:<40} {x['scheme']:<5} ua={'Y' if x['declared_ua'] else '-'} {x.get('segment_kind','')} {','.join(x.get('streams') or [])}")

if __name__ == "__main__":
    main()
