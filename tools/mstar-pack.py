#!/usr/bin/env python3
"""Build an MStar USB upgrade file (MstarUpgrade.bin) for the VAVA Chroma.

The projector's bootloader (MBOOT) runs this file from the root of a FAT32
USB stick when Volume+ on the remote is held while it powers on.

Layout (classic MStar format, see github.com/dipcore/mstar-bin-tool):
  header  16 KiB: MBOOT script, ends with a '%' line, padded with 0xFF
  bin     the images, each chunk padded to 4 KiB with 0xFF
  footer  '12345678' | crc32(header) LE | crc32(bin) LE | header[:16]

Usage:
  mstar-pack.py test OUT                  harmless: only sets env chroma_usb_test
  mstar-pack.py restore OUT BACKUP_DIR [--wipe-data] [--disarm] [--parts=a,b,...]

The restore file only writes the Android partitions listed below. It never
touches the bootloader (MBOOT, MPOOL), keys, factory or calibration data.
"""
import os
import struct
import sys
import time
import zlib

HEADER_SIZE = 0x4000
ALIGN = 0x1000
MAGIC = b"12345678"
BUF = 0x25000000        # where MBOOT itself loads the kernel (bootcmd), 32 MiB free
CHUNK = 0x02000000      # 32 MiB per load, fits the kernel load area
FILE = "MstarUpgrade.bin"

# Android partitions a new system would replace. Nothing else is written.
RESTORE_PARTS = ["boot", "recovery", "dtb", "vbmeta_a", "vendor", "system", "tvservice"]
OAD_ORDER = ["dtb", "vbmeta_a", "boot", "recovery", "tvservice", "vendor", "system"]
NEVER = {"MBOOT", "MBOOTBAK", "MPOOL", "keybin", "tvcertificate", "factory_a",
         "eeprom_a", "tvconfig", "demura", "optee", "armfw", "RTPM", "cm4", "frc",
         "linux_rootfs_a", "mmcblk0boot0", "mmcblk0boot1", "userdata"}


def pad(data, size):
    return data + b"\xff" * (-len(data) % size)


class Builder:
    def __init__(self):
        self.script = []
        self.crc = 0
        self.size = 0
        self.chunks = []        # (path, offset, length)

    def add_data(self, path, offset, length):
        """Queue length bytes of path; return their offset in the file."""
        at = HEADER_SIZE + self.size
        self.chunks.append((path, offset, length))
        self.size += length + (-length % ALIGN)
        return at

    def partition(self, name, path):
        total = os.path.getsize(path)
        self.script.append(f"# {name}: {total:#x} bytes from {os.path.basename(path)}")
        off = 0
        while off < total:
            n = min(CHUNK, total - off)
            at = self.add_data(path, off, n)
            self.script.append(f"filepartload {BUF:#x} {FILE} {at:#x} {n:#x}")
            if off == 0 and n == total:
                self.script.append(f"mmc write.p {BUF:#x} {name} {n:#x} 0")
            else:
                # offset in 512-byte sectors
                self.script.append(f"mmc write.p.continue {BUF:#x} {name} {off // 512:#x} {n:#x} 0")
            off += n

    def write(self, out):
        header = ("\n".join(self.script) + "\n% <- this is end of file symbol\n").encode()
        if len(header) > HEADER_SIZE:
            sys.exit(f"script too long: {len(header)} bytes")
        header = pad(header, HEADER_SIZE)
        hcrc = zlib.crc32(header)
        bcrc = 0
        tmp = out + ".part"
        with open(tmp, "wb") as f:
            f.write(header)
            for path, offset, length in self.chunks:
                with open(path, "rb") as src:
                    src.seek(offset)
                    left = length
                    while left:
                        b = src.read(min(left, 8 << 20))
                        if not b:
                            sys.exit(f"short read: {path}")
                        f.write(b)
                        bcrc = zlib.crc32(b, bcrc)
                        left -= len(b)
                    tail = b"\xff" * (-length % ALIGN)
                    f.write(tail)
                    bcrc = zlib.crc32(tail, bcrc)
            f.write(MAGIC + struct.pack("<II", hcrc, bcrc) + header[:16])
        os.replace(tmp, out)
        print(f"{out}: {os.path.getsize(out)} bytes, header crc {hcrc:08x}, bin crc {bcrc:08x}")


def main(argv):
    if len(argv) >= 3 and argv[1] == "oad-test":
        # Internal-storage (OAD) test: script lives in 3rd_rw (mmc part 19) at
        # /upgrade/MTKUpgrade.bin; it reads 4 KiB from userdata (part 29) at
        # /chroma/oad-test.bin. Two markers tell which step worked.
        stamp = time.strftime("%Y%m%d%H%M%S")
        b = Builder()
        b.script += [f"# VAVA Chroma OAD test, built {stamp}",
                     f"setenv chroma_oad_a {stamp}", "saveenv",
                     f"ext4partload mmc 0:29 {BUF:x} /chroma/oad-test.bin 0 1000",
                     f"setenv chroma_oad_b {stamp}", "saveenv",
                     "setenv MstarUpgrade_complete 1", "saveenv"]
        dummy = argv[2] + ".dummy"
        with open(dummy, "wb") as f:
            f.write(b"\xff" * ALIGN)
        b.add_data(dummy, 0, ALIGN)
        b.write(argv[2])
        os.remove(dummy)
        return
    if len(argv) >= 4 and argv[1] == "oad-script":
        # Script-only internal-install file from a text file of MBOOT commands.
        b = Builder()
        with open(argv[3]) as f:
            b.script += [l.rstrip("\n") for l in f if l.strip()]
        dummy = argv[2] + ".dummy"
        with open(dummy, "wb") as f:
            f.write(b"\xff" * ALIGN)
        b.add_data(dummy, 0, ALIGN)
        b.write(argv[2])
        os.remove(dummy)
        return
    if len(argv) >= 4 and argv[1] == "oad-flash":
        # Internal install of chosen partitions: oad-flash OUT PART=LOCAL_IMG:/path/on/data ...
        # Same chunked copy as oad-restore; the image is read from userdata at /data/<path>.
        out = argv[2]
        stamp = time.strftime("%Y%m%d%H%M%S")
        b = Builder()
        b.script.append(f"# VAVA Chroma internal install, built {stamp}")
        b.script += [f"setenv chroma_flash start-{stamp}", "saveenv"]
        for spec in argv[3:]:
            if spec.startswith("@"):
                # @3rd_rw:SECTOR:BYTES=LOCAL_FILE:/data/path — overwrite a file's own blocks in 3rd_rw
                # (same size, found with debugfs), e.g. to put the restore script back in place first.
                tgt, rest = spec[1:].split("=", 1)
                part, sector, nbytes = tgt.split(":")
                local, dpath = rest.split(":", 1)
                if part != "3rd_rw" or not dpath.startswith("/data/"):
                    sys.exit(f"{spec}: only 3rd_rw, from /data")
                size = os.path.getsize(local)
                nbytes = int(nbytes, 0)
                if nbytes % 512 or size > nbytes:
                    sys.exit(f"{spec}: bad size")
                b.script += [f"mw.b {BUF:#x} 0 {nbytes:#x}",
                             f"ext4partload mmc 0:29 {BUF:x} {dpath[5:]} 0 {size:x}",
                             f"mmc write.p.continue {BUF:#x} {part} {int(sector, 0):#x} {nbytes:#x} 0",
                             f"setenv chroma_flash {part}-{stamp}", "saveenv"]
                continue
            p, rest = spec.split("=", 1)
            local, dpath = rest.split(":", 1)
            if p in NEVER or p not in RESTORE_PARTS:
                sys.exit(f"{p}: not a partition this tool writes")
            if not dpath.startswith("/data/"):
                sys.exit(f"{dpath}: must be under /data/")
            total = os.path.getsize(local)
            if total % 512:
                sys.exit(f"{p}: size not a multiple of 512")
            b.script.append(f"# {p} {total:#x}")
            off = 0
            while off < total:
                n = min(CHUNK, total - off)
                b.script.append(f"ext4partload mmc 0:29 {BUF:x} {dpath[5:]} {off:x} {n:x}")
                b.script.append(f"mmc write.p.continue {BUF:#x} {p} {off // 512:#x} {n:#x} 0")
                off += n
            b.script += [f"setenv chroma_flash {p}-{stamp}", "saveenv"]
        b.script += [f"setenv chroma_flash done-{stamp}", "saveenv",
                     "setenv MstarUpgrade_complete 1", "saveenv"]
        dummy = out + ".dummy"
        with open(dummy, "wb") as f:
            f.write(b"\xff" * ALIGN)
        b.add_data(dummy, 0, ALIGN)
        b.write(out)
        os.remove(dummy)
        return
    if len(argv) >= 4 and argv[1] == "oad-restore":
        # Internal restore: a script-only file for 3rd_rw /upgrade/MTKUpgrade.bin.
        # Each chunk is read from userdata (mmc part 29) /chroma/restore/<part>.img
        # with ext4partload, then written with mmc write.p(.continue): offset in
        # 512-byte sectors, size in bytes (as MBOOT's own raw_write_mmc does).
        # MBOOT stops at the first failed command, so a marker per partition shows
        # how far it got.
        out, src = argv[2], argv[3]
        stamp = time.strftime("%Y%m%d%H%M%S")
        b = Builder()
        b.script.append(f"# VAVA Chroma internal restore, built {stamp}")
        b.script += [f"setenv chroma_restore start-{stamp}", "saveenv"]
        for p in OAD_ORDER:
            path = os.path.join(src, p + ".img")
            total = os.path.getsize(path)
            if total % 512:
                sys.exit(f"{p}: size not a multiple of 512")
            b.script.append(f"# {p} {total:#x}")
            off = 0
            while off < total:
                n = min(CHUNK, total - off)
                b.script.append(f"ext4partload mmc 0:29 {BUF:x} /chroma/restore/{p}.img {off:x} {n:x}")
                b.script.append(f"mmc write.p.continue {BUF:#x} {p} {off // 512:#x} {n:#x} 0")
                off += n
            b.script += [f"setenv chroma_restore {p}-{stamp}", "saveenv"]
        b.script += [f"setenv chroma_restore done-{stamp}", "saveenv",
                     "setenv MstarUpgrade_complete 1", "saveenv"]
        dummy = out + ".dummy"
        with open(dummy, "wb") as f:
            f.write(b"\xff" * ALIGN)
        b.add_data(dummy, 0, ALIGN)
        b.write(out)
        os.remove(dummy)
        return
    if len(argv) < 3 or argv[1] not in ("test", "restore"):
        sys.exit(__doc__)
    mode, out = argv[1], argv[2]
    stamp = time.strftime("%Y%m%d%H%M%S")
    b = Builder()
    b.script.append(f"# VAVA Chroma {mode} file, built {stamp} by tools/mstar-pack.py")
    # Keep the bootloader's own notes from before this file ran (same setenv form as the tested dry runs).
    b.script.append("setenv chroma_prev f${chroma_fail}-c${chroma_cid}-a${chroma_armed}-u${upgrade_mode}"
                    "-r${chroma_restore}-l${chroma_flash}-o${OadUpgradeStatus}-m${MstarUpgrade_complete}")
    b.script.append("saveenv")
    if mode == "test":
        # Load 4 KiB into RAM (exercises filepartload), write nothing to eMMC.
        dummy = out + ".dummy"
        with open(dummy, "wb") as f:
            f.write(b"\xff" * ALIGN)
        at = b.add_data(dummy, 0, ALIGN)
        b.script.append(f"filepartload {BUF:#x} {FILE} {at:#x} {ALIGN:#x}")
        b.script.append(f"setenv chroma_usb_test {stamp}")
        b.script.append("saveenv")
    else:
        if len(argv) < 4:
            sys.exit(__doc__)
        src = argv[3]
        parts = RESTORE_PARTS
        for a in argv[4:]:
            if a.startswith("--parts="):
                parts = a.split("=", 1)[1].split(",")
        for p in parts:
            if p in NEVER:
                sys.exit(f"refusing to write {p}")
            path = os.path.join(src, p + ".img")
            if not os.path.isfile(path):
                sys.exit(f"missing {path}")
            b.partition(p, path)
        b.script.append("mmc erase.p misc")
        if "--wipe-data" in argv:
            b.script.append("mmc erase.p cache")
            b.script.append("mmc erase.p userdata")
        if "--disarm" in argv:
            # turn the boot-failure fallback off (chroma_check keeps counting, never fires)
            b.script.append("setenv chroma_armed 0")
            b.script.append("setenv chroma_fail")
        b.script.append(f"setenv chroma_restore {stamp}")
        b.script.append("saveenv")
    b.script.append("setenv MstarUpgrade_complete 1")
    b.script.append("saveenv")
    b.write(out)
    if mode == "test":
        os.remove(out + ".dummy")


if __name__ == "__main__":
    main(sys.argv)
