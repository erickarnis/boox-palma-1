"""Build a super image for a GSI from a stock super backup (liblp v10.x), metadata slot 1 (_b).

Usage: python3 -I build_super.py <stock_super.bin> <system.img> <out_super.img>

Same approach as booxctl/lp.py in github.com/jonaseck2/boox-note5 (Apache-2.0), reimplemented:
- copy the stock super;
- in metadata slot 1 (primary + backup): keep vendor_b's exact extents and attributes, drop
  system_ext_b / product_b / system_b-cow, give system_b as many free sectors as system.img needs;
- write system.img into system_b's new extents;
- leave metadata slots 0 and 2 and vendor_b's sectors byte-identical;
- verify by re-parsing the written metadata and re-reading vendor_b and system_b.
"""
import hashlib
import os
import shutil
import struct
import sys

HDR_MAGIC, GEO_MAGIC = 0x414C5030, 0x616C4467


def geometry(path):
    with open(path, "rb") as f:
        f.seek(4096); g = f.read(52)
    assert struct.unpack_from("<I", g, 0)[0] == GEO_MAGIC, "bad geometry"
    return struct.unpack_from("<III", g, 40)  # metadata_max_size, slot_count, logical_block_size


def offsets(path, slot):
    mx, n, _ = geometry(path)
    return 12288 + slot * mx, 12288 + n * mx + slot * mx, mx


def parse(raw):
    magic, major, minor, hsz = struct.unpack_from("<IHHI", raw, 0)
    assert magic == HDR_MAGIC, "bad header magic"
    hcopy = bytearray(raw[:hsz]); hcopy[12:44] = bytes(32)
    assert hashlib.sha256(hcopy).digest() == raw[12:44], "header checksum mismatch"
    tsize, = struct.unpack_from("<I", raw, 44)
    tables = raw[hsz:hsz + tsize]
    assert hashlib.sha256(tables).digest() == raw[48:80], "tables checksum mismatch"
    d = [struct.unpack_from("<III", raw, 80 + 12 * i) for i in range(4)]
    rows = lambda i: [tables[d[i][0] + k * d[i][2]: d[i][0] + (k + 1) * d[i][2]] for k in range(d[i][1])]
    ext = []
    for e in rows(1):
        n, ttype, tdata, tsrc = struct.unpack_from("<QIQI", e, 0)
        assert ttype == 0 and tsrc == 0, "only linear extents on block device 0"
        ext.append((n, tdata))
    parts = []
    for p in rows(0):
        attrs, first, num, grp = struct.unpack_from("<IIII", p, 36)
        parts.append({"name": p[:36].rstrip(bytes(1)).decode(), "attributes": attrs, "group": grp,
                      "extents": ext[first:first + num]})
    return {"major": major, "minor": minor, "hsz": hsz, "flags": struct.unpack_from("<I", raw, 128)[0] if hsz >= 132 else 0,
            "header_rest": bytes(raw[132:hsz]) if hsz > 132 else b"",
            "parts": parts, "groups_raw": rows(2), "bdevs_raw": rows(3)}


def serialize(m):
    name36 = lambda s: s.encode().ljust(36, bytes(1))
    pt, et = b"", b""
    for p in m["parts"]:
        first = len(et) // 24
        for n, start in p["extents"]:
            et += struct.pack("<QIQI", n, 0, start, 0)
        pt += name36(p["name"]) + struct.pack("<IIII", p["attributes"], first, len(p["extents"]), p["group"])
    gt, bt = b"".join(m["groups_raw"]), b"".join(m["bdevs_raw"])
    tables = pt + et + gt + bt
    h = bytearray(m["hsz"])
    struct.pack_into("<IHHI", h, 0, HDR_MAGIC, m["major"], m["minor"], m["hsz"])
    struct.pack_into("<I", h, 44, len(tables))
    h[48:80] = hashlib.sha256(tables).digest()
    descs = [(0, len(m["parts"]), 52), (len(pt), len(et) // 24, 24),
             (len(pt) + len(et), len(m["groups_raw"]), 48), (len(pt) + len(et) + len(gt), len(m["bdevs_raw"]), 64)]
    for i, (o, n, s) in enumerate(descs):
        struct.pack_into("<III", h, 80 + 12 * i, o, n, s)
    if m["hsz"] >= 132:
        struct.pack_into("<I", h, 128, m["flags"]); h[132:m["hsz"]] = m["header_rest"]
    h[12:44] = hashlib.sha256(bytes(h)).digest()
    return bytes(h) + tables


def read_extents(path, extents):
    out = b""
    with open(path, "rb") as f:
        for n, s in extents:
            f.seek(s * 512); out += f.read(n * 512)
    return out


def main(src, system_img, out):
    total = os.path.getsize(src) // 512
    p1, b1, mx = offsets(src, 1)
    with open(src, "rb") as f:
        f.seek(p1); meta = parse(f.read(mx))
    vendor = next(p for p in meta["parts"] if p["name"] == "vendor_b")
    sysb = next(p for p in meta["parts"] if p["name"] == "system_b")
    need = -(-os.path.getsize(system_img) // 512); need = -(-need // 8) * 8
    taken = sorted((s, s + n) for n, s in vendor["extents"])
    free, cur = [], 2048
    for a, b in taken:
        if a > cur: free.append((cur, a))
        cur = max(cur, b)
    if cur < total: free.append((cur, total))
    ext, left = [], need
    for a, b in free:
        a8 = -(-a // 8) * 8
        if left <= 0 or b - a8 < 8: continue
        take = min(left, (b - a8) // 8 * 8); ext.append((take, a8)); left -= take
    if left > 0:
        sys.exit(f"system.img does not fit: short by {left * 512} bytes (free {sum(b - a for a, b in free) * 512})")
    new = dict(meta)
    new["parts"] = [{"name": "system_b", "attributes": sysb["attributes"], "group": vendor["group"], "extents": ext},
                    {"name": "vendor_b", "attributes": vendor["attributes"], "group": vendor["group"], "extents": vendor["extents"]}]
    blob = serialize(new)
    assert len(blob) <= mx
    vendor_before = hashlib.sha256(read_extents(src, vendor["extents"])).hexdigest()
    shutil.copyfile(src, out)
    with open(out, "r+b") as o, open(system_img, "rb") as s:
        for off in (p1, b1):
            o.seek(off); o.write(blob.ljust(mx, bytes(1)))
        for n, start in ext:
            o.seek(start * 512); o.write(s.read(n * 512).ljust(n * 512, bytes(1)))
    with open(out, "rb") as f:
        f.seek(p1); chk = parse(f.read(mx)); f.seek(b1); chk_b = parse(f.read(mx))
    assert [p["name"] for p in chk["parts"]] == ["system_b", "vendor_b"] and chk_b["parts"] == chk["parts"]
    assert hashlib.sha256(read_extents(out, vendor["extents"])).hexdigest() == vendor_before, "vendor_b changed"
    sys_h = hashlib.sha256(); size = os.path.getsize(system_img); got = read_extents(out, ext)[:size]
    with open(system_img, "rb") as s:
        assert got == s.read(), "system_b content mismatch"
    for slot in (0, 2):
        a, b, _ = offsets(src, slot)
        for off in (a, b):
            with open(src, "rb") as x, open(out, "rb") as y:
                x.seek(off); y.seek(off); assert x.read(mx) == y.read(mx), f"metadata slot {slot} changed"
    print(f"system_b: {need * 512} B in {len(ext)} extents {ext}; vendor_b unchanged ({vendor_before[:16]}); "
          f"slots 0/2 unchanged; free left {(sum(b - a for a, b in free) - need) * 512} B")


if __name__ == "__main__":
    main(*sys.argv[1:4])
