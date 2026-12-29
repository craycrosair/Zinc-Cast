#!/usr/bin/env python3
"""Packs an app file again as tightly as Android allows, without changing what is in it.

  scripts/pack-apk.py <in.apk> <out.apk>

- Everything Android may read packed is packed with Zopfli, which takes minutes to save a few percent
  and unpacks as fast as ever. Whatever doesn't get smaller is stored.
- resources.arsc stays unpacked and aligned, as Android 11 and newer require.
- The picture data inside PNG files is packed again too; the pixels and all other parts stay.
- Every entry is compared with the original before the new file counts.

The old signature goes: sign the result (zipalign isn't needed any more).
Needs the Python package "zopfli".
"""
import concurrent.futures
import pathlib
import struct
import sys
import zipfile
import zlib

import zopfli.zlib

STORED = {"resources.arsc"}


def deflate(data, turns):
    """Raw deflate data, the smaller of Zopfli's and zlib's."""
    best = zopfli.zlib.compress(data, numiterations=turns)[2:-4]
    return min(best, zlib.compress(data, 9)[2:-4], key=len)


def png(data):
    """The same picture with its data packed again, or as it was."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        return data
    parts, at = [], 8
    while at < len(data):
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        parts.append((kind, data[at + 8:at + 8 + size]))
        at += size + 12
    raw = zlib.decompress(b"".join(d for k, d in parts if k == b"IDAT"))
    packed = zopfli.zlib.compress(raw, numiterations=50)
    assert zlib.decompress(packed) == raw
    out, done = [data[:8]], False
    for kind, body in parts:
        if kind == b"IDAT":
            if done:
                continue
            body, done = packed, True
        out.append(struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body)))
    new = b"".join(out)
    return new if len(new) < len(data) else data


def pack(job):
    name, data = job
    if name.endswith(".png"):
        data = png(data)
    if name in STORED:
        return name, data, None
    small = deflate(data, 15 if len(data) > 1 << 20 else 60)
    return name, data, small if len(small) < len(data) else None


def main(source, target):
    with zipfile.ZipFile(source) as z:
        jobs = [(i.filename, z.read(i)) for i in z.infolist()
                if not i.is_dir() and not i.filename.startswith(("META-INF/CERT.", "META-INF/MANIFEST.MF"))]
    with concurrent.futures.ProcessPoolExecutor() as pool:
        packed = list(pool.map(pack, jobs))
    # Zip by hand: no times, no extra fields but the padding of what must be aligned.
    out, index = bytearray(), bytearray()
    day = struct.pack("<HH", 0, 0x21)  # 1 January 1980
    for name, data, small in packed:
        n, body, method = name.encode(), data if small is None else small, 0 if small is None else 8
        pad = -(len(out) + 30 + len(n)) % 4 if method == 0 else 0
        head = struct.pack("<HHH", 20, 0x800 if not name.isascii() else 0, method) + day + struct.pack(
            "<III", zlib.crc32(data), len(body), len(data))
        index += struct.pack("<IH", 0x02014B50, 20) + head + struct.pack("<HHHHHII", len(n), 0, 0, 0, 0, 0, len(out)) + n
        out += struct.pack("<I", 0x04034B50) + head + struct.pack("<HH", len(n), pad) + n + b"\0" * pad + body
    start = len(out)
    out += index + struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(packed), len(packed), len(index), start, 0)
    pathlib.Path(target).write_bytes(out)

    with zipfile.ZipFile(target) as z:
        assert z.testzip() is None
        assert [i.filename for i in z.infolist()] == [n for n, _ in jobs]
        for name, data in jobs:
            new = z.read(name)
            assert new == data or name.endswith(".png") and pixels(new) == pixels(data), name
    print(f"{pathlib.Path(source).stat().st_size} -> {len(out)} bytes, {len(packed)} entries, all compared")


def pixels(data):
    """Everything in a PNG but the way its picture data is packed."""
    parts, body, at = [], b"", 8
    while at < len(data):
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        if kind == b"IDAT":
            body += data[at + 8:at + 8 + size]
        else:
            parts.append((kind, data[at + 8:at + 8 + size]))
        at += size + 12
    return parts, zlib.decompress(body)


if __name__ == "__main__":
    main(*sys.argv[1:])
