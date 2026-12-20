#!/usr/bin/env python3
"""Make the empty-userdata template of Prism's "Restore Factory Settings" (erase.c in tools/bootlog).

    python3 tools/make-erase-template.py USERDATA_IMG OUT [--expect-size BYTES]

USERDATA_IMG is the empty ext4 file system the USB install writes (usb-wipe/userdata.img, Android 9's ext4
features, the exact size of the userdata partition). OUT goes into the system image as
/system/etc/chroma/userdata-empty.tpl. The starter writes it after discarding the whole partition:

  - runs:   every 4 KiB block of the image that is not all zero (merged), written as they are;
  - ranges: every block the file system has in use (block bitmaps: superblocks, group descriptors, reserved GDT,
            bitmaps, inode tables, journal, root and lost+found) that is not in a run: zeroed with BLKZEROOUT,
            because a discard does not promise zeros;
  - names:  the entries of the root folder (normally lost+found only): after the wipe the starter mounts the new
            file system and refuses any other entry.

Format (little endian), then the SHA-512 of everything before it:
  0  "CHRERASE"   8  u32 version (1)   12 u32 flags (0)   16 u64 partition size
  24 u32 ranges   28 u32 runs           32 u64 run bytes   40 u32 names   44 u32 names bytes
  48 ranges (u64 offset, u64 length)..., runs (u64 offset, u64 length)..., names (NUL-terminated), run bytes

Needs dumpe2fs and debugfs (e2fsprogs; macOS: brew install e2fsprogs). Prints the sizes the dry run needs (R1).
A 26 GB image is read once: holes are skipped (SEEK_DATA), a one-line progress bar shows the scan.
"""
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys

BLK = 4096
MAGIC = b"CHRERASE"
VERSION = 1
C_ENV = dict(os.environ, LC_ALL="C", LANG="C", LANGUAGE="C")


def tool(name):
    for d in [None, "/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin", "/sbin", "/usr/sbin"]:
        p = shutil.which(name) if d is None else os.path.join(d, name)
        if p and os.path.isfile(p) and os.access(p, os.X_OK):
            return p
    sys.exit("%s not found (macOS: brew install e2fsprogs)" % name)


def bar(label, done, total):
    if not sys.stderr.isatty():
        return
    cols = shutil.get_terminal_size((80, 20)).columns
    pct = done * 100 // total if total else 100
    w = max(10, min(40, cols // 3))
    f = pct * w // 100
    t = "%s [%s%s] %3d%%  %s / %s MB" % (label, "#" * f, "." * (w - f), pct, format(done >> 20, ","),
                                         format(total >> 20, ","))
    sys.stderr.write("\r\033[K" + t[:cols - 1])
    sys.stderr.flush()


def used_blocks(img):
    """(block size, block count, sorted [start, end) ranges of blocks in use) from dumpe2fs's free block lists"""
    out = subprocess.run([tool("dumpe2fs"), img], capture_output=True, text=True, env=C_ENV)
    if out.returncode:
        sys.exit("dumpe2fs failed: " + out.stderr.strip())
    t = out.stdout
    bs = int(re.search(r"^Block size:\s+(\d+)", t, re.M).group(1))
    count = int(re.search(r"^Block count:\s+(\d+)", t, re.M).group(1))
    first = int(re.search(r"^First block:\s+(\d+)", t, re.M).group(1))
    if bs != BLK:
        sys.exit("block size %d, not %d" % (bs, BLK))
    free = []
    for m in re.finditer(r"^[ \t]+Free blocks: ?(.*)$", t, re.M):
        for part in m.group(1).split(","):
            part = part.strip()
            if not part:
                continue
            a, _, b = part.partition("-")
            free.append((int(a), int(b or a) + 1))
    free.sort()
    nfree = int(re.search(r"^Free blocks:\s+(\d+)", t, re.M).group(1))
    if sum(b - a for a, b in free) != nfree:
        sys.exit("dumpe2fs free block lists (%d blocks) do not add up to its count (%d)"
                 % (sum(b - a for a, b in free), nfree))
    used, at = [], first
    for a, b in free:
        if a > at:
            used.append((at, a))
        at = max(at, b)
    if at < count:
        used.append((at, count))
    if first:
        used.insert(0, (0, first))
    return bs, count, used


def root_names(img):
    out = subprocess.run([tool("debugfs"), "-R", "ls -p /", img], capture_output=True, text=True, env=C_ENV)
    if out.returncode:
        sys.exit("debugfs failed: " + out.stderr.strip())
    names = []
    for line in out.stdout.splitlines():
        f = line.split("/")
        if len(f) >= 7 and f[5] not in (".", ".."):
            names.append(f[5])
    if not names:
        sys.exit("no root entries listed by debugfs")
    return names


def nonzero_runs(img, size):
    """sorted [offset, length) runs of 4 KiB blocks that are not all zero, merged"""
    runs = []
    step = 1 << 20
    with open(img, "rb") as f:
        fd = f.fileno()
        off = 0
        while off < size:
            try:
                d = os.lseek(fd, off, os.SEEK_DATA)
            except (OSError, AttributeError):
                d = off
            if d >= size:
                break
            off = d - d % BLK
            f.seek(off)
            chunk = f.read(min(step, size - off))
            if not chunk:
                break
            if chunk.count(0) != len(chunk):
                for k in range(0, len(chunk), BLK):
                    b = chunk[k:k + BLK]
                    if b.count(0) != len(b):
                        o = off + k
                        if runs and runs[-1][0] + runs[-1][1] == o:
                            runs[-1][1] += BLK
                        else:
                            runs.append([o, BLK])
            off += len(chunk)
            bar("Scan", off, size)
    bar("Scan", size, size)
    if sys.stderr.isatty():
        sys.stderr.write("\n")
    return [tuple(r) for r in runs]


def subtract(used, runs):
    """byte ranges of used blocks not covered by runs"""
    out = []
    ri = 0
    for a, b in used:
        a, b = a * BLK, b * BLK
        while ri < len(runs) and runs[ri][0] + runs[ri][1] <= a:
            ri += 1
        k, cur = ri, a
        while cur < b:
            if k < len(runs) and runs[k][0] < b:
                ro, rl = runs[k]
                if ro > cur:
                    out.append((cur, min(ro, b) - cur))
                cur = max(cur, ro + rl)
                k += 1
            else:
                out.append((cur, b - cur))
                cur = b
    merged = []
    for o, l in out:
        if merged and merged[-1][0] + merged[-1][1] == o:
            merged[-1] = (merged[-1][0], merged[-1][1] + l)
        else:
            merged.append((o, l))
    return merged


def build(img):
    size = os.path.getsize(img)
    if size % BLK or size < (1 << 20):
        sys.exit("image size %d is not a multiple of %d" % (size, BLK))
    bs, count, used = used_blocks(img)
    if count * bs > size:
        sys.exit("file system (%d blocks) larger than the image" % count)
    names = root_names(img)
    runs = nonzero_runs(img, size)
    if not runs or runs[0][0] != 0:
        sys.exit("block 0 (superblock) is all zero")
    zero = subtract(used, runs)
    data = bytearray()
    with open(img, "rb") as f:
        for o, l in runs:
            f.seek(o)
            data += f.read(l)
    nb = b"".join(n.encode() + b"\0" for n in names)
    body = bytearray(MAGIC)
    body += struct.pack("<IIQIIQII", VERSION, 0, size, len(zero), len(runs), len(data), len(names), len(nb))
    for o, l in zero:
        body += struct.pack("<QQ", o, l)
    for o, l in runs:
        body += struct.pack("<QQ", o, l)
    body += nb
    body += data
    body += hashlib.sha512(bytes(body)).digest()
    return bytes(body), {"size": size, "runs": len(runs), "run_bytes": len(data), "ranges": len(zero),
                         "zero_bytes": sum(l for _, l in zero), "names": names}


def main(argv):
    if len(argv) not in (3, 5) or (len(argv) == 5 and argv[3] != "--expect-size"):
        sys.exit(__doc__)
    img, out = argv[1], argv[2]
    if len(argv) == 5 and os.path.getsize(img) != int(argv[4]):
        sys.exit("image is %d bytes, expected %s" % (os.path.getsize(img), argv[4]))
    tpl, info = build(img)
    tmp = out + ".tmp"
    with open(tmp, "wb") as f:
        f.write(tpl)
    os.replace(tmp, out)
    print("template %s: %d bytes; partition %d bytes; %d runs (%d bytes written); %d in-use ranges "
          "(%d bytes zeroed); root entries %s" % (out, len(tpl), info["size"], info["runs"], info["run_bytes"],
                                                  info["ranges"], info["zero_bytes"], ",".join(info["names"])))


if __name__ == "__main__":
    main(sys.argv)
