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
    """the Android of a boot image: the marker in the unpacked ramdisk; a ramdisk without one = 13 (the released 1.0
    boots). Anything that is not a readable v0-v2 ANDROID! image with a gzipped ramdisk raises RuntimeError: it is
    not guessed to be 13."""
    why = "cannot tell which Android this boot is for: "
    try:
        with open(img, "rb") as f:
            d = f.read()
    except OSError as e:
        raise RuntimeError(why + str(e))
    if d[:8] != b"ANDROID!" or len(d) < 48:
        raise RuntimeError(why + "not an ANDROID! boot image")
    ks, _, rs, _, _, _, _, ps = struct.unpack("<8I", d[8:40])
    ver = struct.unpack("<I", d[40:44])[0]   # header_version
    if ver > 2:
        raise RuntimeError(why + "boot header version %d (only 0-2 are read)" % ver)
    if ps == 0 or rs == 0:
        raise RuntimeError(why + "no ramdisk")
    off = ps + ((ks + ps - 1) // ps) * ps
    try:
        rd = gzip.decompress(d[off:off + rs])
    except (OSError, EOFError, ValueError) as e:
        raise RuntimeError(why + "the ramdisk does not unpack (%s)" % e)
    m = MARK.search(rd)
    return m.group(1).decode() if m else "13"


def mixed_error(system_a, boot_a):
    """None when the two match, else the refusal text."""
    if system_a != boot_a:
        return "mixed Android versions: system %s, boot %s" % (system_a, boot_a)
    return None
