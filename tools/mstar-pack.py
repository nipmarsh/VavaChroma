#!/usr/bin/env python3
"""Build an MStar USB upgrade file (MstarUpgrade.bin) for the VAVA Chroma.

The projector's bootloader (MBOOT) runs this file from the root of a FAT32
USB stick when the projector's power button is held while it powers on (Volume+ on the remote
does not start it).

Layout (classic MStar format, see github.com/dipcore/mstar-bin-tool):
  header  16 KiB: MBOOT script, ends with a '%' line, padded with 0xFF
  bin     the images, each chunk padded to 4 KiB with 0xFF
  footer  '12345678' | crc32(header) LE | crc32(bin) LE | header[:16]

Usage:
  mstar-pack.py test OUT                  harmless: only sets env chroma_usb_test
  mstar-pack.py restore OUT BACKUP_DIR [--wipe-data] [--disarm] [--fallback-install|--fallback-probe|--fallback-remove] [--parts=a,b,...] [--format-data=DIR]
                [--template]              with --template, OUT is a folder: the file's fixed parts, from
                                          which the Chroma Toolbox builds the same file on the projector
  mstar-pack.py install OUT SYSTEM_IMG DATA_DIR
                                          Android 13 install: system only (boot, vendor and the rest stay
                                          VAVA's), then cache and userdata formatted empty from
                                          DATA_DIR/{cache,userdata}.img; the boot fallback is turned off
  mstar-pack.py wipe-format OUT DIR       erase misc, cache, userdata; write DIR/cache.img, DIR/userdata.img
  mstar-pack.py ota-apply OUT --system-size N --boot-size N [--dry]
                                          over-the-air update, script only (for 3rd_rw): writes boot and system
                                          from /data/chroma/ota/staged/, then puts the rollback script
                                          (/data/chroma/ota/rollback/ota-rb.bin) over its own blocks at sector
                                          0xSSSSSSSS, which the projector fills in; ends by clearing MBOOT's
                                          update request (upgrade_mode null) and a reset. --dry: no mmc write
  mstar-pack.py ota-rollback OUT --system-size N --boot-size N [--dry]
                                          the same back from /data/chroma/ota/rollback/{boot,system}.img;
                                          tools/ota/ota-rollback.bin is this with --system-size 1887436800
                                          --boot-size <size of boot-release.img> (rebuild it if that changes)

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


# Over-the-air update scripts (ota-apply, ota-rollback): MBOOT runs them from 3rd_rw /upgrade/MTKUpgrade.bin
# and reads the images from userdata (mmc part 29). They write only these two partitions.
OTA_PARTS = ("boot", "system")
OTA_FILE_SIZE = HEADER_SIZE + ALIGN + 32    # script-only file: header, one 0xFF chunk, footer (0x5020)
OTA_SWAP_SIZE = 0x5200                      # OTA_FILE_SIZE rounded up to 512-byte sectors
# The 3rd_rw sector of MTKUpgrade.bin differs per device: the signed apply file is a template holding this
# exactly once, and the projector's helper puts the sector (8 hex digits) in its place.
PLACEHOLDER = "0xSSSSSSSS"
OTA_USAGE = """usage: mstar-pack.py ota-apply OUT --system-size N --boot-size N [--dry]
       mstar-pack.py ota-rollback OUT --system-size N --boot-size N [--dry]"""


def ota_chunks(part, path, size):
    """MBOOT lines copying size bytes of userdata file path (mmc part 29) to partition part, 32 MiB at a
    time, as oad-flash does. Only boot and system."""
    if part in NEVER or part not in OTA_PARTS:
        sys.exit(f"{part}: not a partition the update writes")
    if size <= 0 or size % 512:
        sys.exit(f"{part}: size {size} not a positive multiple of 512")
    lines, off = [], 0
    while off < size:
        n = min(CHUNK, size - off)
        lines.append(f"ext4partload mmc 0:29 {BUF:x} {path} {off:x} {n:x}")
        lines.append(f"mmc write.p.continue {BUF:#x} {part} {off // 512:#x} {n:#x} 0")
        off += n
    return lines


def ota_script(mode, system_size, boot_size, dry=False):
    """ota-apply: staged images -> boot, system, then the rollback script over this file's own blocks.
    ota-rollback: the rollback copies -> boot, system. Each first loads the last 512 bytes of every file it
    needs (a missing or short file stops MBOOT there, before anything is written)."""
    if boot_size > CHUNK:
        sys.exit(f"boot: {boot_size} bytes, more than the {CHUNK:#x} bootcmd reads")
    if mode == "ota-apply":
        src, mark, title = "/chroma/ota/staged", "chroma_ota", "apply"
        steps = ("start", "boot", "system", "done")
    else:
        src, mark, title = "/chroma/ota/rollback", "chroma_restore", "rollback"
        steps = ("ota-rb-start", "ota-rb-boot", "ota-rb-system", "ota-rb-done")
    rb = "/chroma/ota/rollback/ota-rb.bin"
    s = [f"# VAVA Chroma OTA {title}", f"setenv {mark} {steps[0]}", "saveenv"]
    for p, size in (("boot", boot_size), ("system", system_size)):
        if size < 512 or size % 512:
            sys.exit(f"{p}: size {size} not a positive multiple of 512")
        s.append(f"ext4partload mmc 0:29 {BUF:x} {src}/{p}.img {size - 0x200:x} 200")
    if mode == "ota-apply":
        s.append(f"ext4partload mmc 0:29 {BUF:x} {rb} 0 {OTA_FILE_SIZE:x}")
    for p, size, step in (("boot", boot_size, steps[1]), ("system", system_size, steps[2])):
        s += ota_chunks(p, f"{src}/{p}.img", size)
        s += [f"setenv {mark} {step}", "saveenv"]
    if mode == "ota-apply":
        # From here on MTKUpgrade.bin is the rollback script (same size, same blocks): the boot fallback's
        # restore runs it, and so does MBOOT if the power fails before the request is cleared just below.
        s += [f"mw.b {BUF:#x} 0 {OTA_SWAP_SIZE:#x}",
              f"ext4partload mmc 0:29 {BUF:x} {rb} 0 {OTA_FILE_SIZE:x}",
              f"mmc write.p.continue {BUF:#x} 3rd_rw {PLACEHOLDER} {OTA_SWAP_SIZE:#x} 0"]
    # MBOOT runs MTKUpgrade.bin again at every power-on while upgrade_mode is oad (device, 2026-12-18: after the
    # script it powered off and ran it again at the next power-on). So the end marker and the cleared request
    # (MBOOT's own end values: upgrade_mode null, OadUpgradeStatus finish) go in one save, then the script
    # restarts the projector itself into the new system. force_onetime_direct 1: without it MBOOT waits in standby
    # after an install until the power key (device, OTA retest #8, 2026-12-18: kernel started 5 s after the
    # voice wake, 4 min after the install); VAVA's PoweronService sets it back to 0 at each start.
    s += [f"setenv {mark} {steps[3]}", "setenv upgrade_mode null", "setenv MstarUpgrade_complete 1",
          "setenv OadUpgradeStatus finish", "setenv force_onetime_direct 1", "saveenv", "reset"]
    if dry:
        n = 0
        for i, line in enumerate(s):
            if line.startswith("mmc write.p.continue "):
                n += 1
                s[i] = f"setenv chroma_dry {n}"
    return s


def ota_main(argv):
    """ota-apply / ota-rollback OUT --system-size N --boot-size N [--dry]; nothing else is accepted."""
    mode, out, rest = argv[1], argv[2], argv[3:]
    sizes, dry, i = {}, False, 0
    while i < len(rest):
        a = rest[i]
        if a == "--dry" and not dry:
            dry, i = True, i + 1
        elif a in ("--system-size", "--boot-size") and a not in sizes and i + 1 < len(rest):
            try:
                sizes[a] = int(rest[i + 1], 10)
            except ValueError:
                sys.exit(f"{a}: not a number: {rest[i + 1]}")
            i += 2
        else:
            sys.exit(f"{a}: unknown argument\n{OTA_USAGE}")
    if len(sizes) != 2:
        sys.exit(OTA_USAGE)
    b = Builder()
    b.script += ota_script(mode, sizes["--system-size"], sizes["--boot-size"], dry)
    dummy = out + ".dummy"
    with open(dummy, "wb") as f:
        f.write(b"\xff" * ALIGN)
    try:
        b.add_data(dummy, 0, ALIGN)
        b.write(out)
    finally:
        os.remove(dummy)
    if os.path.getsize(out) != OTA_FILE_SIZE:
        os.remove(out)
        sys.exit(f"{out}: not {OTA_FILE_SIZE} bytes")


def pad(data, size):
    return data + b"\xff" * (-len(data) % size)


class Builder:
    def __init__(self, header_size=HEADER_SIZE):
        self.header_size = header_size   # MBOOT reads 16 KiB
        self.script = []
        self.crc = 0
        self.size = 0
        self.chunks = []        # (path, offset, length)

    def add_data(self, path, offset, length):
        """Queue length bytes of path; return their offset in the file."""
        at = self.header_size + self.size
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

    def partition_sparse(self, name, path, step=1 << 20):
        """Write only the parts of path that are not all zero (the partition is erased first).
        For an empty ext4 image made on the Mac: about 10 MiB of a 25 GiB file."""
        total = os.path.getsize(path)
        runs = []
        prog = os.environ.get("CHROMA_PACK_PROGRESS")   # tools/pack-usb.py reads this for its "Scan" bar
        last = 0.0
        with open(path, "rb") as f:
            off = 0
            while off < total:
                if prog and time.monotonic() - last >= 0.2:
                    last = time.monotonic()
                    with open(prog, "w") as pf:
                        pf.write(f"scan {name} {off} {total}\n")
                n = min(step, total - off)
                if f.read(n).strip(b"\0"):
                    if runs and runs[-1][0] + runs[-1][1] == off and runs[-1][1] + n <= CHUNK:
                        runs[-1][1] += n
                    else:
                        runs.append([off, n])
                off += n
        if prog:
            with open(prog, "w") as pf:
                pf.write(f"scan {name} {total} {total}\n")
        self.script.append(f"# {name}: {sum(r[1] for r in runs):#x} of {total:#x} bytes from {os.path.basename(path)}")
        for off, n in runs:
            at = self.add_data(path, off, n)
            self.script.append(f"filepartload {BUF:#x} {FILE} {at:#x} {n:#x}")
            self.script.append(f"mmc write.p.continue {BUF:#x} {name} {off // 512:#x} {n:#x} 0")

    def header(self):
        header = ("\n".join(self.script) + "\n% <- this is end of file symbol\n").encode()
        if len(header) > self.header_size:
            sys.exit(f"script too long: {len(header)} bytes")
        return pad(header, self.header_size)

    def template(self, out_dir, parts):
        """The restore file's fixed parts, for the Chroma Toolbox to build it on the projector from the
        partitions themselves (assets/chroma-backup.sh):
          restore-header.bin   the 16 KiB header (script), as written by write()
          restore-tail.bin.gz  every byte after the partitions (formatted cache/userdata runs, 0xFF pads)
          restore-layout.txt   'part NAME OFFSET SIZE' in file order, 'tail OFFSET SIZE', 'hcrc HEX'
        The partitions must come first, whole and in order, each a multiple of 4 KiB (no padding between)."""
        os.makedirs(out_dir, exist_ok=True)
        header = self.header()
        at, layout, tail, i = self.header_size, [], [], 0
        for name in parts:
            start, size = at, 0
            while i < len(self.chunks) and os.path.basename(self.chunks[i][0]) == name + ".img":
                n = self.chunks[i][2]
                if n % ALIGN:
                    sys.exit(f"{name}: chunk not a multiple of {ALIGN:#x}")
                size += n
                at += n
                i += 1
            if not size:
                sys.exit(f"{name}: not found in file order")
            layout.append(f"part {name} {start} {size}")
        tail_at = at
        for path, offset, length in self.chunks[i:]:
            with open(path, "rb") as src:
                src.seek(offset)
                tail.append(src.read(length) + b"\xff" * (-length % ALIGN))
        tail = b"".join(tail)
        layout.append(f"tail {tail_at} {len(tail)}")
        layout.append(f"hcrc {zlib.crc32(header):08x}")
        import gzip
        with open(os.path.join(out_dir, "restore-header.bin"), "wb") as f:
            f.write(header)
        with open(os.path.join(out_dir, "restore-tail.bin.gz"), "wb") as f:
            f.write(gzip.compress(tail, 9, mtime=0))
        with open(os.path.join(out_dir, "restore-layout.txt"), "w") as f:
            f.write("\n".join(layout) + "\n")
        print(f"{out_dir}: template for {tail_at + len(tail) + 32} bytes, tail {len(tail)} bytes")

    def write(self, out):
        header = self.header()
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


# Unset chroma_fail in a USB/OAD script. U-Boot 2011.06's setenv without a value fails when the variable is
# absent (hdelete_r finds nothing), and a failed line stops MBOOT's script before its end lines. A projector
# coming from VAVA's Android 9 has no chroma_fail: give it a value first, so the unset always finds it.
UNSET_FAIL = ["setenv chroma_fail 0", "setenv chroma_fail"]

FALLBACK_OPTS = ("--fallback-install", "--fallback-probe", "--fallback-remove")


def fallback_text(name):
    """tools/fallback/NAME (or $CHROMA_FALLBACK_DIR/NAME) with ONE final line feed removed, the same way the root
    helper (tools/ota/chroma-ota.c) reads chroma_check.txt before comparing it with MBOOT's chroma_check."""
    d = os.environ.get("CHROMA_FALLBACK_DIR") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "fallback")
    with open(os.path.join(d, name), "rb") as f:
        raw = f.read()
    if any(c < 0x20 and c != 0x0a or c > 0x7e for c in raw):
        sys.exit("fallback: %s has a byte that is not printable ASCII" % name)
    t = raw.decode()
    return t[:-1] if t.endswith("\n") else t


def fallback_texts(need_stock=True):
    """(chroma_check text, stock bootcmd text or None), checked. chroma_check legitimately holds ${..} and "..";
    the stock text sits inside test "..." so it gets the stricter rules."""
    check = fallback_text("chroma_check.txt")
    if "'" in check or "\n" in check or "\\" in check or "%" in check:
        sys.exit("fallback: chroma_check.txt has a single quote, line feed, backslash or %")
    if not need_stock:
        return check, None
    stock = fallback_text("bootcmd-stock.txt")
    if stock.strip() == "UNKNOWN" or not stock.strip():
        sys.exit("fallback: tools/fallback/bootcmd-stock.txt is UNKNOWN (record the stock bootcmd first)")
    if any(c in stock for c in "'\"$\\%\n"):
        sys.exit("fallback: bootcmd-stock.txt has a quote, $, backslash, % or line feed")
    return check, stock


def fallback_lines(opt):
    """Script lines for --fallback-install / --fallback-remove / --fallback-probe (all after the --disarm lines).
    The text between the single quotes of setenv chroma_check is chroma_check.txt minus its final LF, byte for byte.
    install: chroma_check, bootcmd = 'run chroma_check; <stock>', marker chroma_fallback 1 (plain setenv lines).
    remove:  bootcmd = '<stock>', chroma_fallback 0 (chroma_check stays, nothing runs it).
    probe:   test stick: writes the same text to chroma_check_t only; bootcmd and chroma_check stay untouched,
             tools/mboot-env.py check-probe reads it back."""
    if opt == "--fallback-probe":
        return ["setenv chroma_check_t '%s'" % fallback_texts(False)[0]]
    # MBOOT runs script lines with U-Boot's plain run_command (2026-12-18 probe, mboot-probe-analysis.md): it
    # skips if/then/fi pieces and runs every other ';' piece. So no if and no bare ';' here: plain setenv lines
    # whose value sits in single quotes, the one thing that parser protects (';' and '$' kept, quotes removed).
    # A setenv with a value never fails, so these lines cannot stop the script before its end lines.
    # Unconditional (redesign 2026-12-20): the hook replaces bootcmd with 'run chroma_check; <stock>' whatever it
    # held. Every VAVA Chroma runs the same MBOOT (U-Boot 2011.06, Oct 20 2022) with the same dtb/boot
    # partitions, and this install writes our boot image to that boot partition anyway. If MBOOT cut the long
    # chroma_check line, bootcmd's 'run chroma_check' fails, hush goes on with the ';' pieces after it and the
    # projector starts normally; chroma-ota then finds the text differs and refuses updates (fail-safe).
    check, stock = fallback_texts()
    if opt == "--fallback-install":
        lines = ["setenv chroma_check '%s'" % check,
                 "setenv bootcmd 'run chroma_check; %s'" % stock,
                 "setenv chroma_fallback 1"]
    else:
        # back to the stock start command; chroma_check stays but nothing runs it any more (unsetting an absent
        # variable fails on this parser and would stop the script)
        lines = ["setenv bootcmd '%s'" % stock, "setenv chroma_fallback 0"]
    # The probe stick only proves that MBOOT keeps a line as long as its own: refuse anything longer.
    longest = len("setenv chroma_check_t '%s'" % check)
    for l in lines:
        if len(l) > longest:
            sys.exit("fallback: a script line is %d bytes, longer than the probe's %d (not proven on MBOOT)"
                     % (len(l), longest))
    return lines


def fallback_args(argv):
    """The fallback option given, or None. At most one; only for the restore mode with --disarm."""
    given = [o for o in FALLBACK_OPTS if o in argv]
    if not given:
        return None
    if len(given) > 1:
        sys.exit("only one of %s" % ", ".join(FALLBACK_OPTS))
    if len(argv) < 2 or argv[1] != "restore":
        sys.exit("%s only works with the restore mode (it would be ignored)" % given[0])
    if "--disarm" not in argv:
        sys.exit("%s needs --disarm" % given[0])
    return given[0]


def main(argv):
    fallback_args(argv)   # refuses a fallback option in a mode that would ignore it
    if len(argv) >= 3 and argv[1] in ("ota-apply", "ota-rollback"):
        ota_main(argv)
        return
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
    if len(argv) == 5 and argv[1] == "install":
        # same as: restore OUT <dir holding system.img> --parts=system --format-data=DATA_DIR --disarm
        d = argv[2] + ".parts"
        os.makedirs(d, exist_ok=True)
        link = os.path.join(d, "system.img")
        if os.path.lexists(link):
            os.remove(link)
        os.symlink(os.path.abspath(argv[3]), link)
        argv = [argv[0], "restore", argv[2], d, "--parts=system", f"--format-data={argv[4]}", "--disarm"]
    if len(argv) < 3 or argv[1] not in ("test", "restore", "wipe-format"):
        sys.exit(__doc__)
    mode, out = argv[1], argv[2]
    stamp = os.environ.get("CHROMA_STAMP") or time.strftime("%Y%m%d%H%M%S")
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
    elif mode == "wipe-format":
        # Factory-fresh data without relying on Android: erase misc, cache and userdata, then write empty
        # ext4 file systems (DIR/cache.img, DIR/userdata.img, made with Android 9's ext4 features).
        # Also turns the boot-failure fallback off: its token file on /data is gone.
        if len(argv) < 4:
            sys.exit(__doc__)
        src = argv[3]
        b.script.append("mmc erase.p misc")
        for p in ("cache", "userdata"):
            b.script.append(f"mmc erase.p {p}")
            b.partition_sparse(p, os.path.join(src, p + ".img"))
        b.script.append("setenv chroma_armed 0")
        b.script.extend(UNSET_FAIL)
        b.script.append(f"setenv chroma_restore wipe{stamp}")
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
        fmt = next((a.split("=", 1)[1] for a in argv[4:] if a.startswith("--format-data=")), None)
        if fmt:
            # fresh, empty file systems, as after a factory reset (Android 9's data can't be used by 13)
            for p in ("cache", "userdata"):
                b.script.append(f"mmc erase.p {p}")
                b.partition_sparse(p, os.path.join(fmt, p + ".img"))
        elif "--wipe-data" in argv:
            b.script.append("mmc erase.p cache")
            b.script.append("mmc erase.p userdata")
        if "--disarm" in argv:
            # turn the boot-failure fallback off (chroma_check keeps counting, never fires)
            b.script.append("setenv chroma_armed 0")
            b.script.extend(UNSET_FAIL)
        fb = fallback_args(argv)
        if fb:
            for l in fallback_lines(fb):
                b.script.append(l)
        b.script.append(f"setenv chroma_restore {stamp}")
        b.script.append("saveenv")
    b.script.append("setenv MstarUpgrade_complete 1")
    b.script.append("saveenv")
    if "--template" in argv:   # restore only: OUT is a folder, see Builder.template
        b.template(out, parts)
        return
    b.write(out)
    if mode == "test":
        os.remove(out + ".dummy")


if __name__ == "__main__":
    main(sys.argv)
