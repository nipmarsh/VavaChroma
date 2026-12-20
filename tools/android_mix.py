"""Which Android a system image and a boot image are for, and the refusal to pack them mixed.

system.img: ro.chroma.android in its build.prop (read with debugfs); none = 13.
boot image: the starter inside the gzipped ramdisk embeds "chroma-android=<n>" (tools/bootlog/starter.c); the
released 1.0 boot images have no such string, so none = 13.
Used by pack-usb.py and make-ota-release.py.
"""
import gzip
import os
import re
import struct
import subprocess

DEBUGFS = os.environ.get("DEBUGFS", "/opt/homebrew/opt/e2fsprogs/sbin/debugfs")
MARK = re.compile(rb"chroma-android=(\d+)")
PROP = re.compile(r"^ro\.chroma\.android=(\d+)\s*$", re.M)


def android_of_props(text):
    """'13' or '16' from build.prop text; no ro.chroma.android = 13."""
    m = PROP.search(text)
    return m.group(1) if m else "13"


def system_android(img):
    """the Android of a raw ext4 system.img (from its /system/build.prop). Raises RuntimeError if unreadable."""
    for path in ("/system/build.prop", "/build.prop"):
        try:
            r = subprocess.run([DEBUGFS, "-R", "cat " + path, img], capture_output=True, text=True)
        except OSError as e:
            raise RuntimeError("cannot run debugfs (brew install e2fsprogs): %s" % e)
        if r.returncode == 0 and "ro.build." in r.stdout:
            return android_of_props(r.stdout)
    raise RuntimeError("no build.prop found in %s (is it a raw ext4 system image?)" % img)


def boot_android(img):
    """the Android of a boot image: the marker in the unpacked ramdisk; none = 13."""
    with open(img, "rb") as f:
        d = f.read()
    if d[:8] == b"ANDROID!":
        ks, _, rs, _, _, _, _, ps = struct.unpack("<8I", d[8:40])
        off = ps + ((ks + ps - 1) // ps) * ps
        rd = d[off:off + rs]
        try:
            rd = gzip.decompress(rd)
        except (OSError, EOFError):
            pass   # not gzipped: search it as it is
        m = MARK.search(rd)
    else:
        m = MARK.search(d)
    return m.group(1).decode() if m else "13"


def mixed_error(system_a, boot_a):
    """None when the two match, else the refusal text."""
    if system_a != boot_a:
        return "mixed Android versions: system %s, boot %s" % (system_a, boot_a)
    return None
