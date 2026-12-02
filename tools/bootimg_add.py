"""Add one file to the ramdisk of an Android boot image (header v2, gzip cpio newc ramdisk).

Usage: python3 -I bootimg_add.py <in.img> <out.img> <path-in-ramdisk> <local-file> [octal-mode]
Keeps kernel, second, recovery_dtbo and dtb byte-identical; recomputes ramdisk_size and the SHA-1 id.
Refuses to overwrite an existing ramdisk entry.
"""
import gzip
import hashlib
import struct
import sys

src, dst, name, local = sys.argv[1:5]
mode = int(sys.argv[5], 8) if len(sys.argv) > 5 else 0o100644
d = bytearray(open(src, "rb").read())
assert d[:8] == b"ANDROID!", "not an Android boot image"
ks, _, rs, _, ss, _, _, ps, hv = struct.unpack_from("<IIIIIIIII", d, 8)
assert hv == 2, f"header v{hv} not supported"
rec_size, = struct.unpack_from("<I", d, 1632)
dtb_size, = struct.unpack_from("<I", d, 1648)
al = lambda n: (n + ps - 1) // ps * ps
off = ps
kernel = bytes(d[off:off + ks]); off += al(ks)
ramdisk = bytes(d[off:off + rs]); off += al(rs)
second = bytes(d[off:off + ss]); off += al(ss)
rec = bytes(d[off:off + rec_size]); off += al(rec_size)
dtb = bytes(d[off:off + dtb_size]); off += al(dtb_size)

cpio = gzip.decompress(ramdisk)
entries, i = [], 0
while True:
    assert cpio[i:i + 6] == b"070701", f"bad cpio magic at {i}"
    f = [int(cpio[i + 6 + 8 * k:i + 14 + 8 * k], 16) for k in range(13)]
    nsz, fsz = f[11], f[6]
    nm = cpio[i + 110:i + 110 + nsz - 1].decode()
    j = (i + 110 + nsz + 3) & ~3
    k = (j + fsz + 3) & ~3
    if nm == "TRAILER!!!":
        trailer_at = i
        break
    entries.append(nm)
    i = k
assert name not in entries, f"{name} already in ramdisk"
assert "/" not in name or name.rsplit("/", 1)[0] in entries, "parent directory missing in ramdisk"

body = open(local, "rb").read()
nb = name.encode() + b"\0"
hdr = b"070701" + b"".join(b"%08X" % v for v in (0x5A5A0001, mode, 0, 0, 1, 0, len(body), 0, 0, 0, 0, len(nb), 0))
ent = hdr + nb
ent += b"\0" * (-len(ent) % 4) + body
ent += b"\0" * (-len(ent) % 4)
new_cpio = cpio[:trailer_at] + ent + cpio[trailer_at:]
new_rd = gzip.compress(new_cpio, 9, mtime=0)

h = bytearray(d[:ps])
struct.pack_into("<I", h, 16, len(new_rd))
sha = hashlib.sha1()
for blob in (kernel, new_rd, second, rec, dtb):
    sha.update(blob); sha.update(struct.pack("<I", len(blob)))
h[576:608] = sha.digest().ljust(32, b"\0")
pad = lambda b: b + b"\0" * (al(len(b)) - len(b))
out = bytes(h) + pad(kernel) + pad(new_rd) + pad(second) + pad(rec) + pad(dtb)
out = out.ljust(len(d), b"\0") if len(out) <= len(d) else out
assert len(out) <= len(d), f"new image {len(out)} larger than original {len(d)} (partition size)"
open(dst, "wb").write(out)
print(f"added {name} ({len(body)} B); ramdisk {rs} -> {len(new_rd)} B; image {len(out)} B")
