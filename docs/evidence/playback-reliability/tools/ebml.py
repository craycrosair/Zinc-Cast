#!/usr/bin/env python3
"""Top-level Matroska layout: SeekHead->Cues reference, Cues present, Chapters, cluster count/size kinds, codecs."""
import sys

def vint(f, keep_marker):
    b = f.read(1)
    if not b: return None, 0
    first = b[0]; n = 1; mask = 0x80
    while n <= 8 and not first & mask: n += 1; mask >>= 1
    if n > 8: raise ValueError("bad vint")
    val = first if keep_marker else first & (mask - 1)
    rest = f.read(n - 1)
    for c in rest: val = (val << 8) | c
    unknown = (not keep_marker) and val == (1 << (7 * n)) - 1
    return (None if unknown else val), n

IDS = {0x1A45DFA3: "EBML", 0x18538067: "Segment", 0x114D9B74: "SeekHead", 0x1549A966: "Info", 0x1654AE6B: "Tracks",
       0x1F43B675: "Cluster", 0x1C53BB6B: "Cues", 0x1043A770: "Chapters", 0x1254C367: "Tags", 0x1941A469: "Attachments", 0xEC: "Void"}

def main(path):
    import os
    size = os.path.getsize(path)
    with open(path, "rb") as f:
        out = {"clusters": 0, "unknown_size_clusters": 0}
        eid, _ = vint(f, True); esz, _ = vint(f, False); f.seek(esz, 1)
        eid, _ = vint(f, True); ssz, _ = vint(f, False)
        if eid != 0x18538067: print(path, "no segment"); return
        seg_start = f.tell(); seg_end = seg_start + ssz if ssz else size
        seek_cues = False; codecs = []
        while f.tell() < seg_end:
            pos = f.tell()
            eid, _ = vint(f, True)
            if eid is None: break
            esz, _ = vint(f, False)
            name = IDS.get(eid, hex(eid))
            data_start = f.tell()
            if name == "SeekHead":
                body = f.read(esz); seek_cues = seek_cues or b"\x1c\x53\xbb\x6b" in body
                continue
            if name == "Tracks":
                body = f.read(esz)
                i = 0
                while True:
                    i = body.find(b"\x86", i)
                    if i < 0: break
                    l = body[i + 1] & 0x7F if body[i + 1] & 0x80 else None
                    if l and 2 < l < 30:
                        s = body[i + 2:i + 2 + l]
                        if s[:2] in (b"V_", b"A_", b"S_"): codecs.append(s.decode(errors="replace"))
                    i += 1
                continue
            if name == "Cluster":
                out["clusters"] += 1
                if esz is None:
                    out["unknown_size_clusters"] += 1
                    # scan forward for next Cluster ID (crude) to continue
                    buf = f.read(8 * 1024 * 1024); j = buf.find(b"\x1f\x43\xb6\x75", 1)
                    if j < 0: break
                    f.seek(data_start + j); continue
            else:
                out[name] = out.get(name, 0) + 1
            if esz is None: break
            f.seek(data_start + esz)
        print(f"{path.split('/')[-1]:<16} clusters={out['clusters']:<5} unknownSize={out['unknown_size_clusters']:<4} "
              f"Cues={'Y' if out.get('Cues') else '-'} SeekHead->Cues={'Y' if seek_cues else '-'} Chapters={'Y' if out.get('Chapters') else '-'} codecs={sorted(set(codecs))}")

for p in sys.argv[1:]:
    try: main(p)
    except Exception as e: print(p, "error", e)
