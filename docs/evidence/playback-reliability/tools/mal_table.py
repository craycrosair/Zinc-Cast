#!/usr/bin/env python3
"""Joins probe (host), device baseline, device production and cast readiness into a markdown table.
Usage: mal_table.py probe.json baseline.jsonl production.jsonl cast.tsv"""
import json, sys, re

probe = {x["name"]: x for x in json.load(open(sys.argv[1]))}
def jl(f):
    d = {}
    for l in open(f):
        o = json.loads(l)
        if "name" in o: d[o["name"]] = o
    return d
base, prod = jl(sys.argv[2]), jl(sys.argv[3])
cast = {}
for l in open(sys.argv[4]):
    p = l.rstrip("\n").split("\t")
    if p[0] == "CAST" and len(p) >= 6: cast[p[2]] = (p[4], p[5], p[6] if len(p) > 6 else "")

def redact(u):
    u = re.sub(r"\?.*", "?…", u)
    return u if len(u) < 70 else u[:67] + "…"

def codecs(pr, dv):
    v = []
    for t in (dv or {}).get("tracks", []):
        if t["type"] in (1, 2):
            m = t["mime"].split("/")[-1].replace("mp4a-latm", "AAC").replace("avc", "H.264").replace("hevc", "HEVC").replace("mpeg2", "MPEG-2").replace("mpeg", "MPEG audio")
            v.append(m + ("" if t["supported"] else " (no decoder)"))
    if not v and pr and pr.get("streams"):
        v = pr["streams"]
    return ", ".join(dict.fromkeys(v)) or "–"

def fmt(pr):
    if not pr: return "–"
    if pr.get("manifest_kind") == "unknown" and pr.get("ctype", "").startswith("application/dash"): return "DASH"
    k = "HLS"
    if pr.get("master"): k += " multivariant"
    seg = pr.get("segment_kind")
    if pr.get("fmp4_map"): k += " / fMP4"
    elif seg == "mpeg-ts": k += " / TS"
    if pr.get("encryption"): k += " / " + ",".join(pr["encryption"])
    if pr.get("alt_audio"): k += " / separate audio"
    return k

def reach(pr):
    if not pr: return "–"
    if pr["stage"] == "ok": return "yes"
    e = pr.get("error") or ""
    return {"manifest": "no", "segment": "manifest yes, segment no", "variant playlist": "master yes, variant no"}.get(pr["stage"], pr["stage"]) + f" ({e})"

def outcome(o):
    if not o: return "–"
    r = o.get("result", "")
    if r.startswith("http link"): return "not opened (http → other app)"
    if r == "PLAYED": return f"plays (first frame {o['firstFrameMs']} ms)"
    if r.startswith("PLAYED(audio"): return "sound only"
    if r.startswith("FAIL"):
        return "fails: " + (o.get("failureCategory") or o.get("errorCode", "").replace("ERROR_CODE_", ""))
    return r

def reason(name, pr, b, p, c):
    r = (p or {}).get("result", "")
    if r.startswith("http link"):
        live = pr and pr["stage"] == "ok"
        return ("http stream is live, but the app's built-in player refuses cleartext; plays via another app / TV relay" if live
                else f"upstream unavailable over http ({(pr or {}).get('error','?')}); also cleartext")
    cat = (p or {}).get("failureCategory")
    det = (p or {}).get("failureDetail", "")
    if cat == "TLS":
        why = "expired certificate" if "Expired" in (b or {}).get("errorCause", "") else ("certificate not valid for host" if "PeerUnverified" in det or "Hostname" in (pr or {}).get("error", "") else "certificate rejected")
        return f"TLS failure: {why} (not bypassed)"
    if cat == "HTTP_NOT_FOUND": return "upstream: playlist entry out of date (HTTP 404)"
    if r.startswith("PLAYED(audio"): return "manifest declares CODECS=\",mp4a.40.2\" (malformed) → video hidden; video is MPEG-2, no decoder on test device"
    if r == "PLAYED":
        notes = []
        if (p or {}).get("segmentMsMedian", 0) and pr and pr.get("target_duration") and p["segmentMsMedian"] > 0.8 * 1000 * float(pr["target_duration"]):
            notes.append(f"slow source: segment download {p['segmentMsMedian']} ms vs {pr['target_duration']} s segments")
        return "; ".join(notes) or "—"
    return det or r

print("| # | Channel | Source (redacted) | Reachable | Format | Codecs (device) | Before | After | Cast (relay check) | Failure stage / reason |")
print("|---|---|---|---|---|---|---|---|---|---|")
for i, name in enumerate(sorted(prod, key=str.lower), 1):
    pr, b, p = probe.get(name), base.get(name), prod.get(name)
    c = cast.get(name)
    cs = "–" if not c else (c[0] + (f" ({c[2]})" if c[2] and c[0] != "Ready" else ""))
    src = redact(p.get("source") or (pr or {}).get("url", ""))
    print(f"| {i} | {name} | `{src}` | {reach(pr)} | {fmt(pr)} | {codecs(pr, p)} | {outcome(b)} | {outcome(p)} | {cs} | {reason(name, pr, b, p, c)} |")
