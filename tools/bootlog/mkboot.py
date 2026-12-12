#!/usr/bin/env python3
"""Build boot.img = the stock boot.img's kernel and header, plus a ramdisk holding the boot logger.

Usage: mkboot.py STOCK_BOOT_IMG STARTER_BINARY OUT_BOOT_IMG

The ramdisk (gzip'd cpio, newc) holds /init (the starter) and the folders it mounts on.
Everything else in the header (addresses, page size, command line, version) is kept.
"""
import gzip
import hashlib
import io
import struct
import sys


def cpio(entries):
    out = io.BytesIO()
    ino = 1
    for name, mode, data in entries + [("TRAILER!!!", 0, b"")]:
        nb = name.encode() + b"\0"
        hdr = "070701" + "".join(f"{v:08X}" for v in (
            ino, mode, 0, 0, 1, 0, len(data), 0, 0, 0, 0, len(nb), 0))
        out.write(hdr.encode() + nb)
        out.write(b"\0" * (-out.tell() % 4))
        out.write(data)
        out.write(b"\0" * (-out.tell() % 4))
        ino += 1
    return out.getvalue()


def main(stock, starter, outp):
    d = open(stock, "rb").read()
    assert d[:8] == b"ANDROID!", "not an Android boot image"
    ks, ka, rs, ra, ss, sa, ta, ps = struct.unpack("<8I", d[8:40])
    hv = struct.unpack("<I", d[40:44])[0]
    assert rs == 0 and ss == 0 and hv == 1, (rs, ss, hv)
    kernel = d[ps:ps + ks]
    dtbo_size = struct.unpack("<I", d[1632:1636])[0]
    assert dtbo_size == 0, "recovery dtbo not handled"

    init = open(starter, "rb").read()
    rd = cpio([("dev", 0o40755, b""), ("proc", 0o40555, b""), ("cache", 0o40770, b""),
               ("newroot", 0o40755, b""), ("init", 0o100750, init)])
    ramdisk = gzip.compress(rd, 9, mtime=0)

    sha = hashlib.sha1()
    for blob in (kernel, ramdisk, b"", b""):  # kernel, ramdisk, second, recovery dtbo (v1)
        sha.update(blob)
        sha.update(struct.pack("<I", len(blob)))
    hdr = bytearray(d[:ps])
    struct.pack_into("<I", hdr, 16, len(ramdisk))
    hdr[576:576 + 32] = sha.digest().ljust(32, b"\0")

    pad = lambda b: b + b"\0" * (-len(b) % ps)
    img = bytes(hdr) + pad(kernel) + pad(ramdisk)
    open(outp, "wb").write(img)
    print(f"{outp}: {len(img)} bytes, kernel {len(kernel)}, ramdisk {len(ramdisk)} (cpio {len(rd)})")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
