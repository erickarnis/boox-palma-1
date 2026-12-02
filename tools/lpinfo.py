"""Read-only dump of Android dynamic-partition (liblp) metadata in a super image.

Usage: python3 -I lpinfo.py <super.img>
Format: geometry at 4096 (backup 8192); metadata slots from 12288, each metadata_max_size,
primaries then backups. Header 256 B; tables: partitions 52 B, extents 24 B, groups 48 B,
block devices 64 B. Verifies the tables' SHA-256.
"""
import hashlib
import os
import struct
import sys

path = sys.argv[1]
size = os.path.getsize(path)
with open(path, "rb") as f:
    f.seek(4096)
    g = f.read(52)
    magic, = struct.unpack_from("<I", g, 0)
    assert magic == 0x616C4467, "bad geometry magic"
    max_size, nslots, lbs = struct.unpack_from("<III", g, 40)
    print(f"super {size / 2**30:.2f} GiB, metadata_max_size {max_size}, slots {nslots}, block {lbs}")
    for slot in range(nslots):
        f.seek(12288 + slot * max_size)
        raw = f.read(max_size)
        hmagic, major, minor, hsz = struct.unpack_from("<IHHI", raw, 0)
        if hmagic != 0x414C5030:
            print(f"slot {slot}: no metadata"); continue
        tsize, = struct.unpack_from("<I", raw, 44)
        tables = raw[hsz:hsz + tsize]
        ok = hashlib.sha256(tables).digest() == raw[48:80]
        d = [struct.unpack_from("<III", raw, 80 + 12 * i) for i in range(4)]
        rows = lambda i: [tables[d[i][0] + k * d[i][2]: d[i][0] + (k + 1) * d[i][2]] for k in range(d[i][1])]
        ext = [struct.unpack_from("<QIQI", e, 0) for e in rows(1)]
        groups = [(r[:36].rstrip(b"\0").decode(), struct.unpack_from("<Q", r, 40)[0]) for r in rows(2)]
        print(f"== slot {slot}: v{major}.{minor} header {hsz} tables_ok={ok}")
        for name, mx in groups:
            print(f"   group {name:20} max {mx / 2**20:9.1f} MiB")
        for p in rows(0):
            attrs, first, num, grp = struct.unpack_from("<IIII", p, 36)
            e = ext[first:first + num]
            secs = sum(x[0] for x in e)
            span = ", ".join(f"{s}+{n}" for n, t, s, src in e)
            pname = p[:36].rstrip(bytes(1)).decode()
            print(f"   {pname:20} {secs * 512 / 2**20:9.1f} MiB group {grp} attr {attrs} extents [{span}]")
