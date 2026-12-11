#!/usr/bin/env python3
"""Restore HDMI-CEC <Standby> handling in the VAVA Chroma's services.jar (firmware LV068_V1.8.5_20221020).

VAVA emptied com.android.server.hdmi.HdmiControlService.standby(): the projector receives <Standby> (and the
CEC remote's power key) but does nothing. This puts the sleep call back, in place, within the method's 11 code
units:

    iget-object   v0, v4, HdmiControlService.mPowerManager
    invoke-static {}, SystemClock.uptimeMillis()J
    move-result-wide v1
    const/4       v3, #0
    invoke-virtual {v0, v1, v2, v3, v3}, PowerManager.goToSleep(JII)V   (reason 0, flags 0)
    return-void

Every byte it changes is checked first: on any other firmware it stops without writing.

    python3 patch-services.py services.jar services-patched.jar
"""
import hashlib
import struct
import sys
import zipfile
import zlib

CODE_ITEM = 0x39DFF0  # code_item of HdmiControlService.standby()V in classes.dex
# registers=2 ins=1 outs=1 tries=0 debug_info_off=? insns_size=11, then the emptied body
OLD_HEAD = struct.pack("<HHHH", 2, 1, 1, 0)
OLD_INSNS = bytes.fromhex("7010 3c7b 0100 7010 3d7b 0100 0a00 3900 0300 0e00 0e00".replace(" ", ""))
NEW_HEAD = struct.pack("<HHHHII", 5, 1, 5, 0, 0, 11)  # debug info dropped: its register map no longer fits
NEW_INSNS = bytes.fromhex("5440 233c 7100 6824 0000 0b01 1203 6e53 c623 1032 0e00".replace(" ", ""))
# references the new code uses, as they are in this dex: field@3c23 mPowerManager, method@2468 uptimeMillis,
# method@23c6 goToSleep(JII)V (checked below by name)


def u32(b, o):
    return struct.unpack_from("<I", b, o)[0]


def string(dex, idx):
    off = u32(dex, u32(dex, 0x3C) + 4 * idx)
    while dex[off] & 0x80:  # skip uleb128 length
        off += 1
    off += 1
    return dex[off:dex.index(b"\0", off)].decode("utf-8", "replace")


def type_name(dex, idx):
    return string(dex, u32(dex, u32(dex, 0x44) + 4 * idx))


def field(dex, idx):
    cls, typ, name = struct.unpack_from("<HHI", dex, u32(dex, 0x54) + 8 * idx)
    return f"{type_name(dex, cls)}->{string(dex, name)}:{type_name(dex, typ)}"


def method(dex, idx):
    cls, _proto, name = struct.unpack_from("<HHI", dex, u32(dex, 0x5C) + 8 * idx)
    return f"{type_name(dex, cls)}->{string(dex, name)}"


def main(src, dst):
    with zipfile.ZipFile(src) as z:
        dex = bytearray(z.read("classes.dex"))
        manifest = z.read("META-INF/MANIFEST.MF")
    expect = {
        "field 3c23": (field(dex, 0x3C23), "Lcom/android/server/hdmi/HdmiControlService;->mPowerManager:Landroid/os/PowerManager;"),
        "method 2468": (method(dex, 0x2468), "Landroid/os/SystemClock;->uptimeMillis"),
        "method 23c6": (method(dex, 0x23C6), "Landroid/os/PowerManager;->goToSleep"),
        "method 7ba4": (method(dex, 0x7BA4), "Lcom/android/server/hdmi/HdmiControlService;->standby"),
    }
    for what, (got, want) in expect.items():
        if got != want:
            sys.exit(f"not the expected firmware: {what} is {got}")
    if dex[CODE_ITEM:CODE_ITEM + 8] != OLD_HEAD or u32(dex, CODE_ITEM + 12) != 11 \
            or dex[CODE_ITEM + 16:CODE_ITEM + 38] != OLD_INSNS:
        sys.exit("not the expected firmware: standby() is not the emptied 11-unit method")

    dex[CODE_ITEM:CODE_ITEM + 16] = NEW_HEAD
    dex[CODE_ITEM + 16:CODE_ITEM + 38] = NEW_INSNS
    dex[12:32] = hashlib.sha1(dex[32:]).digest()
    dex[8:12] = struct.pack("<I", zlib.adler32(dex[12:]) & 0xFFFFFFFF)

    with zipfile.ZipFile(dst, "w") as z:
        for name, data, method_ in (("classes.dex", dex, zipfile.ZIP_DEFLATED),
                                    ("META-INF/MANIFEST.MF", manifest, zipfile.ZIP_STORED)):
            info = zipfile.ZipInfo(name, date_time=(2008, 1, 1, 0, 0, 0))
            info.compress_type = method_
            z.writestr(info, bytes(data))
    print(f"patched {dst}: HdmiControlService.standby() calls PowerManager.goToSleep again")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
