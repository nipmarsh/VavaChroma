#!/usr/bin/env python3
"""Read or change the VAVA Chroma bootloader (MBOOT) settings over adb (root).

The settings live in the MPOOL partition as two identical U-Boot environment
copies (64 KiB each, CRC32 header) at offsets 0x2e0000 and 0x2f0000.

  mboot-env.py IP:PORT get [NAME]
  mboot-env.py IP:PORT set NAME VALUE [NAME VALUE ...]
                                           (VALUE "" deletes NAME; several pairs go in one save)
  mboot-env.py IP:PORT check-probe [FILE]  read-only: chroma_check_t must equal FILE (default
                                           tools/fallback/chroma_check.txt, minus one final LF) byte for byte
  mboot-env.py IP:PORT oad-upgrade         set upgrade_mode=oad: the next boot runs
                                           /upgrade/MTKUpgrade.bin from 3rd_rw (internal)
  mboot-env.py IP:PORT usb-upgrade         set upgrade_mode=usb: the next boot
                                           runs /MstarUpgrade.bin from the USB stick

How MBOOT uses these (from its code): at boot, if MstarUpgrade_complete is 0
and upgrade_mode is "usb", it runs custar, which installs /MstarUpgrade.bin.
On any failure it sets upgrade_status=ERROR, and the next boot clears
upgrade_mode, so a bad or missing file cannot cause a boot loop.
"""
import os
import shlex
import subprocess
import sys
import zlib

DEV = "/dev/block/platform/mstar_mci.0/by-name/MPOOL"
OFFS = (0x2E0000, 0x2F0000)
SIZE = 0x10000


ADB = os.environ.get("ADB") or "adb"


def adb(serial, *args, data=None):
    r = subprocess.run([ADB, "-s", serial, *args], input=data, capture_output=True, timeout=60)
    if r.returncode:
        sys.exit(f"adb failed: {r.stderr.decode(errors='replace')}")
    return r.stdout


def root(serial, cmd):
    return adb(serial, "exec-out", "su 0 sh -c " + shlex.quote(cmd))


def read_copy(serial, off):
    b = root(serial, f"dd if={DEV} bs=65536 skip={off // SIZE} count=1 2>/dev/null")
    if len(b) != SIZE:
        sys.exit(f"read {len(b)} bytes at {off:#x}")
    return b


def parse(blk):
    crc = int.from_bytes(blk[:4], "little")
    if zlib.crc32(blk[4:]) != crc:
        return None
    env = {}
    for item in blk[4:].split(b"\0"):
        if not item:
            break
        k, _, v = item.partition(b"=")
        env[k.decode("latin1")] = v.decode("latin1")
    return env


def build(env):
    data = b"".join(f"{k}={v}".encode("latin1") + b"\0" for k, v in env.items()) + b"\0"
    if len(data) > SIZE - 4:
        sys.exit("environment too large")
    data = data.ljust(SIZE - 4, b"\0")
    return zlib.crc32(data).to_bytes(4, "little") + data


def load(serial):
    a, b = (read_copy(serial, o) for o in OFFS)
    ea, eb = parse(a), parse(b)
    if ea is None or eb is None:
        sys.exit("a settings copy has a bad CRC: not touching anything")
    if ea != eb:
        sys.exit("the two settings copies differ: not touching anything")
    return a, ea


def save(serial, env):
    blk = build(env)
    if parse(blk) != env:
        sys.exit("internal check failed")
    import hashlib, os, tempfile
    tmp = "/data/local/tmp/mboot-env.bin"
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(blk)
    try:
        adb(serial, "push", f.name, tmp)
    finally:
        os.unlink(f.name)
    got = root(serial, f"sha1sum {tmp}").split()[:1]
    if got != [hashlib.sha1(blk).hexdigest().encode()]:
        sys.exit("upload check failed: nothing written")
    for off in OFFS:
        # toybox dd here refuses conv=; a block device is never truncated anyway
        out = root(serial, f"dd if={tmp} of={DEV} bs=65536 seek={off // SIZE} count=1 2>&1 && sync && echo DD-OK")
        if b"DD-OK" not in out:
            sys.exit(f"write failed at {off:#x}: {out.decode(errors='replace')}")
    root(serial, f"rm -f {tmp}")
    for off in OFFS:
        if read_copy(serial, off) != blk:
            sys.exit(f"verify failed at {off:#x}: restore MPOOL from backup")
    print("saved and verified both copies")


def probe_check(env, expected):
    """(ok, message): chroma_check_t as stored by a --fallback-probe stick against the expected text."""
    got = env.get("chroma_check_t")
    if got is None:
        return False, "chroma_check_t is not set"
    if got == expected:
        return True, "chroma_check_t equals the expected text (%d bytes)" % len(expected)
    n = next((i for i, (x, y) in enumerate(zip(got, expected)) if x != y), min(len(got), len(expected)))
    return False, "chroma_check_t differs at byte %d (stored %d bytes, expected %d)" % (n, len(got), len(expected))


def main(a):
    if len(a) < 3:
        sys.exit(__doc__)
    serial, cmd = a[1], a[2]
    subprocess.run([ADB, "connect", serial], capture_output=True, timeout=15)
    raw, env = load(serial)
    if cmd == "get":
        for k, v in env.items():
            if len(a) < 4 or k == a[3]:
                print(f"{k}={v}")
        return
    if cmd == "check-probe":
        path = a[3] if len(a) > 3 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "fallback",
                                                    "chroma_check.txt")
        with open(path, "rb") as f:
            t = f.read().decode("latin1")
        ok, msg = probe_check(env, t[:-1] if t.endswith("\n") else t)
        print(("OK: " if ok else "MISMATCH: ") + msg)
        sys.exit(0 if ok else 1)
    if cmd == "set" and len(a) >= 5 and len(a) % 2 == 1:
        changes = dict(zip(a[3::2], a[4::2]))
        for k in changes:
            # an empty name would be written as "=v" (some U-Boot importers then drop the whole env)
            if not k or "=" in k or any(c.isspace() for c in k):
                sys.exit(f"bad setting name {k!r}: nothing written")
    elif cmd == "usb-upgrade":
        changes = {"upgrade_mode": "usb", "MstarUpgrade_complete": "0"}
    elif cmd == "oad-upgrade":
        # costar: runs /upgrade/MTKUpgrade.bin from 3rd_rw (mmc part 19)
        changes = {"upgrade_mode": "oad", "MstarUpgrade_complete": "0", "OadUpgradeStatus": ""}
    else:
        sys.exit(__doc__)
    for k, v in changes.items():
        print(f"{k}: {env.get(k)!r} -> {v!r}")
        if v == "":
            env.pop(k, None)
        else:
            env[k] = v
    save(serial, env)


if __name__ == "__main__":
    main(sys.argv)
