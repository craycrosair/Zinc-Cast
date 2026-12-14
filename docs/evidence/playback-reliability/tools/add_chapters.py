#!/usr/bin/env python3
"""Append a real Matroska Chapters element (3 chapters) to the end of a known-size Segment.
Usage: add_chapters.py in.mkv out.mkv  — the media data is untouched; only the Segment size grows."""
import sys

def ebml_id(i): return i.to_bytes((i.bit_length() + 7) // 8, "big")
def size(n, width=None):
    w = width or next(w for w in range(1, 9) if n < (1 << (7 * w)) - 1)
    return ((1 << (7 * w)) | n).to_bytes(w, "big")
def el(i, payload): return ebml_id(i) + size(len(payload)) + payload
def uint(i, v): return el(i, v.to_bytes(max(1, (v.bit_length() + 7) // 8), "big"))
def string(i, s): return el(i, s.encode())

def atom(uid, start_ns, title):
    return el(0xB6, uint(0x73C4, uid) + uint(0x91, start_ns) + el(0x80, string(0x85, title) + string(0x437C, "eng")))

chapters = el(0x1043A770, el(0x45B9, uint(0x45BC, 1) + uint(0x45DB, 1) +
              atom(11, 0, "Opening") + atom(12, 20_000_000_000, "Middle part") + atom(13, 60_000_000_000, "Final scene")))

d = bytearray(open(sys.argv[1], "rb").read())
# EBML header
def vint(b, p, keep):
    first = b[p]; n = 1; m = 0x80
    while not first & m: n += 1; m >>= 1
    v = first if keep else first & (m - 1)
    for c in b[p + 1:p + n]: v = (v << 8) | c
    return v, n
hid, n = vint(d, 0, True); hs, m = vint(d, n, False); p = n + m + hs
sid, n = vint(d, p, True); assert sid == 0x18538067
ss, m = vint(d, p + n, False)
assert ss != (1 << (7 * m)) - 1, "unknown-size segment"
seg_data = p + n + m
assert seg_data + ss == len(d), (seg_data + ss, len(d))
d[p + n:p + n + m] = size(ss + len(chapters), m)
d += chapters
open(sys.argv[2], "wb").write(d)
print("segment size", ss, "->", ss + len(chapters), "width", m)
