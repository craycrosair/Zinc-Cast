#!/usr/bin/env python3
"""Summarise a PlaybackMatrixTest jsonl file as a table."""
import json, sys

def tracks(o):
    out = []
    for t in o.get("tracks", []):
        if t["type"] in (1, 2):
            out.append(f"{t['mime'].split('/')[-1]}{'' if t['supported'] else '!'}")
    return ",".join(dict.fromkeys(out))

rows = []
for l in open(sys.argv[1]):
    o = json.loads(l)
    if "name" not in o and "scenario" not in o:
        if "playlist" in o: print("#", o)
        continue
    if "scenario" in o: print("SCENARIO", json.dumps(o)[:1500]); continue
    res = o.get("result", "")
    why = o.get("failureCategory") or o.get("errorCode", "")
    det = (o.get("failureDetail") or o.get("errorCause") or "")[:70]
    print(f"{res[:22]:<22} {o['name'][:34]:<34} {o['scheme']:<5} ttff={o.get('firstFrameMs',-1):>6} rebuf={o.get('rebuffers','')}/{o.get('rebufferMs','')}ms seg={o.get('segmentMsMedian','')}ms kbps={o.get('segmentKbpsMedian','')} {why} {det} [{tracks(o)}] {o.get('notice') or ''} rec={o.get('recoveredFrom','')}")
