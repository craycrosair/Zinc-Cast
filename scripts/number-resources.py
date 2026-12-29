#!/usr/bin/env python3
"""New numbers for the app's resources, the ones that stay after shrinking first.

  scripts/number-resources.py <ids from aapt2 --emit-ids> <shrunk app file> <ids for aapt2 --stable-ids>
  scripts/number-resources.py --check <app file built with those ids>

The table in the app file has a place for every number up to the highest one, in each of 85 languages
and all screen sizes. After shrinking, two thirds of the numbers are empty, and Android doesn't allow
the table to be packed. With the empty ones at the end, the table simply stops before them.

Attributes keep their numbers: code reads them in sorted order.
"""
import pathlib
import re
import struct
import sys
import zipfile

KEEP_AS_THEY_ARE = {"attr"}


def kept(apk):
    """{type: {entry number: in how many versions}} of what the app file's table holds."""
    d = zipfile.ZipFile(apk).read("resources.arsc")

    def chunk(at):
        return struct.unpack_from("<HHI", d, at)

    def strings(at):
        _, head, _ = chunk(at)
        count, _, flags, start, _ = struct.unpack_from("<IIIII", d, at + 8)
        out = []
        for i in range(count):
            p = at + start + struct.unpack_from("<I", d, at + head + 4 * i)[0]
            if flags & 0x100:
                out.append(d[p + 2:p + 2 + d[p + 1]].decode())
            else:
                out.append(d[p + 2:p + 2 + 2 * struct.unpack_from("<H", d, p)[0]].decode("utf-16le"))
        return out

    at = chunk(0)[1]
    at += chunk(at)[2]  # the values' strings
    _, head, size = chunk(at)
    end, types, found = at + size, None, {}
    at += head
    while at < end:
        kind, head, size = chunk(at)
        if kind == 0x0001 and types is None:
            types = strings(at)
        elif kind == 0x0201:
            assert d[at + 9] == 0, "a kind of table this script doesn't know"
            count = struct.unpack_from("<I", d, at + 12)[0]
            offsets = struct.unpack_from(f"<{count}I", d, at + head)
            versions = found.setdefault(types[d[at + 8] - 1], {})
            for i, o in enumerate(offsets):
                if o != 0xFFFFFFFF:
                    versions[i] = versions.get(i, 0) + 1
        at += size
    return found


def main(ids, apk, out):
    stays, lines = kept(apk), []
    by_type = {}
    for line in pathlib.Path(ids).read_text().splitlines():
        name, number = re.fullmatch(r"(\S+) = 0x([0-9a-f]{8})", line).groups()
        by_type.setdefault(name.split(":")[1].split("/")[0], []).append((name, int(number, 16)))
    for kind, entries in by_type.items():
        entries.sort(key=lambda e: e[1])
        if kind not in KEEP_AS_THEY_ARE:
            versions, first = stays.get(kind, {}), entries[0][1] & 0xFFFF0000
            entries.sort(key=lambda e: -versions.get(e[1] & 0xFFFF, 0))  # the most translated ones first
            entries = [(name, first + i) for i, (name, _) in enumerate(entries)]
        lines += [f"{name} = 0x{number:08x}" for name, number in entries]
        print(f"{kind}: {len(entries)} numbers, {len(stays.get(kind, {}))} in use")
    pathlib.Path(out).write_text("\n".join(lines) + "\n")


def check(apk):
    """Fails if numbers are still missing in between."""
    for kind, versions in kept(apk).items():
        if kind not in KEEP_AS_THEY_ARE and max(versions) + 1 > len(versions) * 1.1 + 5:
            sys.exit(f"{kind}: {len(versions)} resources, but numbers up to {max(versions)}")
    print("The resources lie side by side")


if __name__ == "__main__":
    check(sys.argv[2]) if sys.argv[1] == "--check" else main(*sys.argv[1:])
