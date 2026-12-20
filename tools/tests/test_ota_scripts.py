"""MBOOT scripts for over-the-air updates (mstar-pack.py ota-apply / ota-rollback), offline checks only.

The files are script-only MStar upgrade files (16 KiB header + one 4 KiB 0xFF chunk + 32-byte footer):
MBOOT runs them from 3rd_rw /upgrade/MTKUpgrade.bin; they read the images from userdata (mmc part 29).
"""
import hashlib
import importlib.util
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PACK = os.path.join(REPO, "tools", "mstar-pack.py")
RB_BIN = os.path.join(REPO, "tools", "ota", "ota-rollback.bin")
SYSTEM_SIZE = 1887436800
BOOT_SIZE = 15259648            # size of boot-release.img the committed ota-rollback.bin is built for
BOOT_RELEASE = "/Volumes/Data/chroma-gsi/a13/boot-release.img"
FILE_SIZE = 0x4000 + 0x1000 + 32
STAMP = "20260101000000"

# sha256 of every existing mode's output on the fake images below, made with mstar-pack.py as it was
# before the ota modes were added (time frozen at STAMP). Any change here means an existing mode changed.
PINNED = {
    "test": "c08653ef917c37d0f6cd1b4f9b1d7d6fb0e237c23497a6b56e5f35b93224d87b",
    "restore": "4a6f7c4a6ef0c3243f2f5d13ad699431f9788a14836beb05e2b67b2913146056",
    "restore-wipe": "9b52fbff03c91c4058b7ff4d9e2f3866d3b99bfeddeeb30b46ab08d32f9caf3f",
    "restore-format": "a35a097df05cb44ea8e080bffdd1531b6c6fd4fca5943ba1107171e35efa5f22",
    "restore-template": "69e55f6006530d1209e2f81f426a0168e2d0b6aec2bd7b4add3a3ae8f9f58dfa",
    "wipe-format": "31ea3c5a6be67895ccb8723f06ec7a74decf43c82893ddaf5b87918d76b1088c",
    "install": "a35a097df05cb44ea8e080bffdd1531b6c6fd4fca5943ba1107171e35efa5f22",
    "oad-test": "79acaae60b929d856626d8281d4e9dddb4ad6e8e67407f3c78bc38afd47f650f",
    "oad-script": "52020b0fb615b60eeeb3508a8b36d37c6ea8bd3b9b055272bc311aec16fff4e4",
    "oad-flash": "f00a351ead4bd35e816923b2153e919634f915ca70a9e9f29db5802682109eaa",
    "oad-restore": "c4fca51c723cb5c2ca5fef6b5d63af500f5e66a541dea4fbad5a91fd3762db7d",
}
# modes mstar-pack.py at git HEAD already had when this test was written
# restore-wipe left out: 2026-12-20 its chroma_fail unset gained a set first (UNSET_FAIL), on purpose
HEAD_CASES = ["test", "restore", "oad-test", "oad-script", "oad-flash", "oad-restore"]
IMG_SIZES = {"boot": 0x3000, "recovery": 0x2000, "dtb": 0x1000, "vbmeta_a": 0x1000, "vendor": 0x2001000,
             "system": 0x5000, "tvservice": 0x1000}


def run(*args, script=PACK):
    env = dict(os.environ, CHROMA_STAMP=STAMP)
    return subprocess.run([sys.executable, script, *args], capture_output=True, text=True, env=env)


def rd(path):
    with open(path, "rb") as f:
        return f.read()


def header_text(path):
    data = rd(path)
    head = data[:0x4000]
    end = head.index(b"\n% <- this is end of file symbol\n")
    return head[:end].decode().split("\n")


def footer_ok(path):
    data = rd(path)
    head, body, foot = data[:0x4000], data[0x4000:-32], data[-32:]
    return (foot[:8] == b"12345678" and struct.unpack("<II", foot[8:16]) == (zlib.crc32(head), zlib.crc32(body))
            and foot[16:] == head[:16])


def make_fakes(d):
    img, fmt = os.path.join(d, "img"), os.path.join(d, "fmt")
    os.makedirs(img)
    os.makedirs(fmt)
    for i, (p, n) in enumerate(IMG_SIZES.items()):
        with open(os.path.join(img, p + ".img"), "wb") as f:
            f.write(bytes([(i * 37 + k) & 0xff for k in range(251)]) * (n // 251) + b"\x5a" * (n % 251))
    for j, p in enumerate(("cache", "userdata")):
        with open(os.path.join(fmt, p + ".img"), "wb") as f:
            f.write(b"\x11" * 4096 + b"\0" * ((1 << 20) - 4096))       # MiB 0: data
            f.write(b"\0" * (1 << 20))                                 # MiB 1: zero (skipped)
            f.write(bytes([j + 1]) * (1 << 20))                        # MiB 2: data
    with open(os.path.join(d, "script.txt"), "w") as f:
        f.write("setenv a 1\n\nsaveenv\n")
    with open(os.path.join(d, "small.bin"), "wb") as f:
        f.write(b"\x42" * 0x5020)
    return img, fmt


def legacy_cases(d, img, fmt):
    out = lambda name: os.path.join(d, "out-" + name)
    return {
        "test": ["test", out("test")],
        "restore": ["restore", out("restore"), img],
        "restore-wipe": ["restore", out("restore-wipe"), img, "--wipe-data", "--disarm", "--parts=boot,system"],
        "restore-format": ["restore", out("restore-format"), img, "--parts=system", f"--format-data={fmt}", "--disarm"],
        "restore-template": ["restore", out("restore-template"), img, f"--format-data={fmt}", "--template"],
        "wipe-format": ["wipe-format", out("wipe-format"), fmt],
        "install": ["install", out("install"), os.path.join(img, "system.img"), fmt],
        "oad-test": ["oad-test", out("oad-test")],
        "oad-script": ["oad-script", out("oad-script"), os.path.join(d, "script.txt")],
        "oad-flash": ["oad-flash", out("oad-flash"), f"boot={img}/boot.img:/data/chroma/x/boot.img",
                      f"@3rd_rw:0x1234:0x5200={d}/small.bin:/data/chroma/x/rb.bin"],
        "oad-restore": ["oad-restore", out("oad-restore"), img],
    }


def digest(path):
    h = hashlib.sha256()
    if os.path.isdir(path):
        for name in sorted(os.listdir(path)):
            h.update(name.encode() + b"\0" + rd(os.path.join(path, name)))
    else:
        h.update(rd(path))
    return h.hexdigest()


def frozen_run(script, args):
    """Run script's main with time.strftime fixed at STAMP (old modes stamp their scripts with the time)."""
    code = ("import runpy, sys, time; time.strftime = lambda *a: %r; sys.argv = [%r] + sys.argv[1:]; "
            "runpy.run_path(%r, run_name='__main__')" % (STAMP, script, script))
    env = dict(os.environ, CHROMA_STAMP=STAMP)
    r = subprocess.run([sys.executable, "-c", code, *args], capture_output=True, text=True, env=env)
    assert r.returncode == 0, (args, r.stderr)


def legacy_digests(script, names, workdir):
    os.makedirs(workdir)
    img, fmt = make_fakes(workdir)
    cases = legacy_cases(workdir, img, fmt)
    res = {}
    for name in names:
        frozen_run(script, cases[name])
        res[name] = digest(cases[name][1])
    return res


def load_pack():
    spec = importlib.util.spec_from_file_location("mstar_pack", PACK)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


class OtaScripts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.d = tempfile.mkdtemp(prefix="otascripts-")
        cls.apply = os.path.join(cls.d, "apply.bin")
        cls.rb = os.path.join(cls.d, "rb.bin")
        cls.apply_dry = os.path.join(cls.d, "apply-dry.bin")
        cls.rb_dry = os.path.join(cls.d, "rb-dry.bin")
        sizes = ["--system-size", str(SYSTEM_SIZE), "--boot-size", str(BOOT_SIZE)]
        for mode, out, extra in (("ota-apply", cls.apply, []), ("ota-rollback", cls.rb, []),
                                 ("ota-apply", cls.apply_dry, ["--dry"]), ("ota-rollback", cls.rb_dry, ["--dry"])):
            r = run(mode, out, *sizes, *extra)
            assert r.returncode == 0, r.stderr

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.d, ignore_errors=True)

    # --- shape -------------------------------------------------------------------------------------
    def test_apply_size_is_20512(self):
        self.assertEqual(os.path.getsize(self.apply), FILE_SIZE)
        self.assertEqual(FILE_SIZE, 0x5020)
        self.assertTrue(footer_ok(self.apply))
        self.assertEqual(rd(self.apply)[0x4000:0x5000], b"\xff" * 0x1000)

    def test_rollback_same_size_as_apply(self):
        # the apply script's last step copies 0x5020 bytes of ota-rb.bin over its own blocks
        self.assertEqual(os.path.getsize(self.rb), os.path.getsize(self.apply))
        self.assertEqual(os.path.getsize(self.rb_dry), FILE_SIZE)
        self.assertEqual(os.path.getsize(self.apply_dry), FILE_SIZE)
        self.assertTrue(footer_ok(self.rb))

    def test_apply_header_under_16k(self):
        for f in (self.apply, self.apply_dry):
            text = ("\n".join(header_text(f)) + "\n% <- this is end of file symbol\n").encode()
            self.assertLess(len(text), 0x4000)
            self.assertEqual(rd(f)[len(text):0x4000], b"\xff" * (0x4000 - len(text)))

    def test_rollback_header_under_16k(self):
        for f in (self.rb, self.rb_dry):
            text = ("\n".join(header_text(f)) + "\n% <- this is end of file symbol\n").encode()
            self.assertLess(len(text), 0x4000)

    # --- apply order -------------------------------------------------------------------------------
    def test_apply_exact_frame(self):
        lines = header_text(self.apply)
        self.assertEqual(lines[:3], ["# VAVA Chroma OTA apply", "setenv chroma_ota start", "saveenv"])
        self.assertEqual(lines[3:6], [
            f"ext4partload mmc 0:29 25000000 /chroma/ota/staged/boot.img {BOOT_SIZE - 0x200:x} 200",
            f"ext4partload mmc 0:29 25000000 /chroma/ota/staged/system.img {SYSTEM_SIZE - 0x200:x} 200",
            "ext4partload mmc 0:29 25000000 /chroma/ota/rollback/ota-rb.bin 0 5020"])
        self.assertEqual(lines[-10:], [
            "mw.b 0x25000000 0 0x5200",
            "ext4partload mmc 0:29 25000000 /chroma/ota/rollback/ota-rb.bin 0 5020",
            "mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0",
            "setenv chroma_ota done", "setenv upgrade_mode null", "setenv MstarUpgrade_complete 1",
            "setenv OadUpgradeStatus finish", "setenv force_onetime_direct 1", "saveenv", "reset"])
        i = lines.index("setenv chroma_ota boot")
        self.assertEqual(lines[i + 1], "saveenv")
        self.assertTrue(lines[i - 1].startswith("mmc write.p.continue 0x25000000 boot "))
        j = lines.index("setenv chroma_ota system")
        self.assertEqual(lines[j + 1], "saveenv")
        self.assertTrue(lines[j - 1].startswith("mmc write.p.continue 0x25000000 system "))
        self.assertEqual(lines[j + 2], "mw.b 0x25000000 0 0x5200")

    def test_apply_preflight_before_first_write(self):
        lines = header_text(self.apply)
        first_write = next(i for i, l in enumerate(lines) if l.startswith("mmc write"))
        pre = [l for l in lines[:first_write] if l.startswith("ext4partload")]
        self.assertEqual(len(pre), 4)   # the 3 preflight loads + the first boot chunk's own load
        self.assertTrue(pre[0].split()[4].endswith("/staged/boot.img") and pre[0].endswith(" 200"))
        self.assertTrue(pre[1].split()[4].endswith("/staged/system.img") and pre[1].endswith(" 200"))
        self.assertTrue(pre[2].endswith("/rollback/ota-rb.bin 0 5020"))

    def test_apply_writes_boot_then_system_only(self):
        parts = [l.split()[3] for l in header_text(self.apply) if l.startswith("mmc ")]
        self.assertTrue(all(l.startswith("mmc write.p.continue ") for l in header_text(self.apply)
                            if l.startswith("mmc ")))
        nb = parts.index("system")
        self.assertTrue(nb > 0 and set(parts[:nb]) == {"boot"})
        self.assertEqual(parts[-1], "3rd_rw")
        self.assertEqual(set(parts[nb:-1]), {"system"})
        self.assertEqual(parts.count("3rd_rw"), 1)

    def test_rollback_writes_boot_then_system_only(self):
        lines = header_text(self.rb)
        parts = [l.split()[3] for l in lines if l.startswith("mmc ")]
        nb = parts.index("system")
        self.assertEqual(set(parts[:nb]), {"boot"})
        self.assertEqual(set(parts[nb:]), {"system"})
        loads = [l.split()[4] for l in lines if l.startswith("ext4partload")]
        self.assertTrue(all(p in ("/chroma/ota/rollback/boot.img", "/chroma/ota/rollback/system.img") for p in loads))
        self.assertNotIn("3rd_rw", "\n".join(lines))
        self.assertNotIn("0xSSSSSSSS", "\n".join(lines))
        for m in ("ota-rb-boot", "ota-rb-system", "ota-rb-done"):
            self.assertIn(f"setenv chroma_restore {m}", lines)
        self.assertLess(lines.index("setenv chroma_restore ota-rb-boot"),
                        lines.index("setenv chroma_restore ota-rb-system"))
        self.assertEqual(lines[-7:], ["setenv chroma_restore ota-rb-done", "setenv upgrade_mode null",
                                      "setenv MstarUpgrade_complete 1", "setenv OadUpgradeStatus finish",
                                      "setenv force_onetime_direct 1", "saveenv", "reset"])
        self.assertEqual(lines[:3], ["# VAVA Chroma OTA rollback", "setenv chroma_restore ota-rb-start", "saveenv"])
        # preflight: last 512 bytes of each rollback image before the first write
        first_write = next(i for i, l in enumerate(lines) if l.startswith("mmc write"))
        self.assertIn(f"ext4partload mmc 0:29 25000000 /chroma/ota/rollback/boot.img {BOOT_SIZE - 0x200:x} 200",
                      lines[:first_write])
        self.assertIn(f"ext4partload mmc 0:29 25000000 /chroma/ota/rollback/system.img {SYSTEM_SIZE - 0x200:x} 200",
                      lines[:first_write])

    def test_chunks_cover_exact_size(self):
        for f, src in ((self.apply, "/chroma/ota/staged/"), (self.rb, "/chroma/ota/rollback/")):
            lines = header_text(f)
            for part, size in (("system", SYSTEM_SIZE), ("boot", BOOT_SIZE)):
                writes = [l.split() for l in lines if l.startswith(f"mmc write.p.continue 0x25000000 {part} ")]
                loads = [l.split() for l in lines
                         if l.startswith(f"ext4partload mmc 0:29 25000000 {src}{part}.img ")][1:]  # skip preflight
                self.assertEqual(len(writes), len(loads))
                off = 0
                for w, ld in zip(writes, loads):
                    n = int(w[5], 16)
                    self.assertEqual(int(w[4], 16), off // 512)
                    self.assertEqual(int(ld[5], 16), off)
                    self.assertEqual(int(ld[6], 16), n)
                    self.assertLessEqual(n, 0x2000000)
                    self.assertEqual(w[6], "0")
                    off += n
                self.assertEqual(off, size)
                # each write follows its own load
                for i, l in enumerate(lines):
                    if l.startswith(f"mmc write.p.continue 0x25000000 {part} "):
                        self.assertTrue(lines[i - 1].startswith(f"ext4partload mmc 0:29 25000000 {src}{part}.img "))
            sys_writes = [l.split() for l in lines if l.startswith("mmc write.p.continue 0x25000000 system ")]
            self.assertEqual(int(sys_writes[-1][5], 16), 8 << 20)
            self.assertEqual(len(sys_writes), 57)

    def test_request_cleared_then_reset_at_the_end(self):
        # MBOOT re-runs MTKUpgrade.bin at the next power-on while upgrade_mode is oad (device 2026-12-18): the
        # last save clears the request (MBOOT's own end values: upgrade_mode null, OadUpgradeStatus finish) in the
        # same save as the done marker, then the script restarts the projector itself (MBOOT would power off)
        for f, done in ((self.apply, "setenv chroma_ota done"), (self.rb, "setenv chroma_restore ota-rb-done"),
                        (self.apply_dry, "setenv chroma_ota done"), (self.rb_dry, "setenv chroma_restore ota-rb-done")):
            lines = header_text(f)
            self.assertEqual(lines[-1], "reset")
            self.assertEqual(lines.count("reset"), 1)
            self.assertEqual(lines.count("setenv upgrade_mode null"), 1)
            self.assertEqual(lines.count("setenv OadUpgradeStatus finish"), 1)
            self.assertEqual(lines.count("setenv MstarUpgrade_complete 1"), 1)
            i = lines.index(done)
            self.assertEqual(lines[i:], [done, "setenv upgrade_mode null", "setenv MstarUpgrade_complete 1",
                                         "setenv OadUpgradeStatus finish", "setenv force_onetime_direct 1",
                                         "saveenv", "reset"])
            self.assertEqual(lines.count("setenv force_onetime_direct 1"), 1)
            # no save between the last write and the done marker's save: done and "no request" are one save
            self.assertFalse(any(l.startswith(("mmc ", "ext4partload", "mw.b")) for l in lines[i:]))

    def test_swap_before_request_cleared(self):
        # the swap to the rollback script comes before the request is cleared: a cut in between re-runs the
        # rollback script (old version back, safe); never a cleared request with the apply script still in 3rd_rw
        lines = header_text(self.apply)
        self.assertLess(lines.index("mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0"),
                        lines.index("setenv upgrade_mode null"))

    def test_placeholder_once(self):
        self.assertEqual(load_pack().PLACEHOLDER, "0xSSSSSSSS")
        hits = [l for l in header_text(self.apply) if "SSSSSSSS" in l]
        self.assertEqual(hits, ["mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0"])
        self.assertEqual(rd(self.apply).count(b"SSSSSSSS"), 1)

    def test_never_parts_refused(self):
        sizes = ["--system-size", str(SYSTEM_SIZE), "--boot-size", str(BOOT_SIZE)]
        out = os.path.join(self.d, "never.bin")
        for extra in (["MBOOT"], ["vendor=x"], ["--parts=system,MPOOL"], ["--part", "keybin"], ["--whatever"]):
            r = run("ota-apply", out, *sizes, *extra)
            self.assertNotEqual(r.returncode, 0, extra)
            r = run("ota-rollback", out, *sizes, *extra)
            self.assertNotEqual(r.returncode, 0, extra)
        self.assertFalse(os.path.exists(out))
        m = load_pack()
        for name in sorted(m.NEVER) + ["vendor", "recovery", "dtb", "3rd_rw", "userdata"]:
            with self.assertRaises(SystemExit, msg=name):
                m.ota_chunks(name, "/chroma/ota/staged/x.img", 0x1000)
        self.assertTrue(m.ota_chunks("boot", "/chroma/ota/staged/boot.img", 0x1000))

    def test_bad_sizes_refused(self):
        out = os.path.join(self.d, "bad.bin")
        for sysz, bootz in ((SYSTEM_SIZE + 1, BOOT_SIZE), (SYSTEM_SIZE, BOOT_SIZE + 100), (0, BOOT_SIZE),
                            (SYSTEM_SIZE, 0), (SYSTEM_SIZE, 0x2000000 + 512), ("x", BOOT_SIZE)):
            for mode in ("ota-apply", "ota-rollback"):
                r = run(mode, out, "--system-size", str(sysz), "--boot-size", str(bootz))
                self.assertNotEqual(r.returncode, 0, (mode, sysz, bootz))
        for args in ([], ["--system-size", str(SYSTEM_SIZE)], ["--boot-size", str(BOOT_SIZE)]):
            self.assertNotEqual(run("ota-apply", out, *args).returncode, 0, args)
        self.assertFalse(os.path.exists(out))

    def test_dry_has_no_mmc_write(self):
        for real, dry in ((self.apply, self.apply_dry), (self.rb, self.rb_dry)):
            rl, dl = header_text(real), header_text(dry)
            self.assertFalse(any("mmc write" in l for l in dl))
            self.assertFalse(any(l.startswith("mmc ") for l in dl))
            self.assertEqual(sum(l.startswith("ext4partload") for l in rl),
                             sum(l.startswith("ext4partload") for l in dl))
            nums = [int(l.split()[2]) for l in dl if l.startswith("setenv chroma_dry ")]
            nwrites = sum(l.startswith("mmc write") for l in rl)
            self.assertEqual(nums, list(range(1, nwrites + 1)))
            # everything else is the same, line for line
            self.assertEqual(len(rl), len(dl))
            for a, b in zip(rl, dl):
                if a.startswith("mmc write"):
                    self.assertTrue(b.startswith("setenv chroma_dry "))
                else:
                    self.assertEqual(a, b)
        self.assertNotIn(b"0xSSSSSSSS", rd(self.apply_dry))

    def test_deterministic(self):
        again = os.path.join(self.d, "again.bin")
        r = run("ota-apply", again, "--system-size", str(SYSTEM_SIZE), "--boot-size", str(BOOT_SIZE))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(rd(again), rd(self.apply))
        self.assertFalse(os.path.exists(again + ".dummy"))

    # --- existing modes ----------------------------------------------------------------------------
    def test_existing_modes_unchanged(self):
        now = legacy_digests(PACK, list(PINNED), os.path.join(self.d, "now"))
        self.assertEqual(now, PINNED)

    def test_existing_modes_same_as_head(self):
        head = os.path.join(self.d, "head-mstar-pack.py")
        r = subprocess.run(["git", "-C", REPO, "show", "HEAD:tools/mstar-pack.py"], capture_output=True)
        if r.returncode:
            self.skipTest("no git HEAD")
        with open(head, "wb") as f:
            f.write(r.stdout)
        src = r.stdout.decode()
        names = [n for n in HEAD_CASES if (n.split("-")[0] if n.startswith("restore") else n) in src]
        want = legacy_digests(head, names, os.path.join(self.d, "head"))
        now = legacy_digests(PACK, names, os.path.join(self.d, "now-head"))
        self.assertEqual(now, want)

    # --- committed file ----------------------------------------------------------------------------
    def test_committed_rollback_bin_matches_builder(self):
        out = os.path.join(self.d, "rebuilt-rb.bin")
        r = run("ota-rollback", out, "--system-size", str(SYSTEM_SIZE), "--boot-size", str(BOOT_SIZE))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(rd(out), rd(RB_BIN))

    def test_committed_rollback_bin_fits_boot_release(self):
        if not os.path.exists(BOOT_RELEASE):
            self.skipTest("boot-release.img not on this Mac")
        self.assertEqual(os.path.getsize(BOOT_RELEASE), BOOT_SIZE,
                         "boot-release.img changed size: rebuild tools/ota/ota-rollback.bin")

    # --- part 2: --fallback-install ----------------------------------------------------------------
    def fb_run(self, name, check=None, stock=None, extra=("--disarm", "--fallback-install"), mode="restore"):
        d = os.path.join(self.d, "fb-" + name)
        os.makedirs(d)
        img, fmt = make_fakes(d)
        fbd = os.path.join(d, "fallback")
        os.makedirs(fbd)
        with open(os.path.join(fbd, "chroma_check.txt"), "wb") as f:
            f.write(rd(os.path.join(REPO, "tools", "fallback", "chroma_check.txt")) if check is None else check)
        with open(os.path.join(fbd, "bootcmd-stock.txt"), "wb") as f:
            f.write(b"run a; run b\n" if stock is None else stock)
        out = os.path.join(d, "out.bin")
        env = dict(os.environ, CHROMA_STAMP=STAMP, CHROMA_FALLBACK_DIR=fbd)
        r = subprocess.run([sys.executable, PACK, mode, out, img, "--parts=system", f"--format-data={fmt}", *extra],
                           capture_output=True, text=True, env=env)
        return r, out

    @staticmethod
    def plain_pieces(line):
        """MBOOT's plain run_command (mboot-probe-analysis.md): split at ';' outside single quotes, drop the quotes."""
        out, cur, q = [], "", False
        for c in line:
            if c == "'":
                q = not q
            elif c == ";" and not q:
                out.append(cur.strip()); cur = ""
            else:
                cur += c
        out.append(cur.strip())
        return out

    def test_fallback_install_plain_setenv_lines(self):
        # redesign 2026-12-20: plain setenv lines, values in single quotes; no if (skipped by MBOOT's plain runner)
        r, out = self.fb_run("inst")
        self.assertEqual(r.returncode, 0, r.stderr)
        t = header_text(out)
        check = rd(os.path.join(REPO, "tools", "fallback", "chroma_check.txt"))[:-1].decode()
        want = ["setenv chroma_check '%s'" % check, "setenv bootcmd 'run chroma_check; run a; run b'",
                "setenv chroma_fallback 1"]
        got = [l for l in t if l.startswith(("setenv chroma_check ", "setenv bootcmd", "setenv chroma_fallback"))]
        self.assertEqual(got, want)
        i = t.index(want[0])
        self.assertEqual(t[i:i + 3], want, "the three lines together, in this order")
        self.assertTrue(any(l.startswith("setenv chroma_armed 0") for l in t[:i]), "after the --disarm lines")
        for l in want:
            pieces = self.plain_pieces(l)
            self.assertEqual(len(pieces), 1, ("one piece for the plain parser", l))
            self.assertTrue(pieces[0].startswith("setenv "), l)
            self.assertNotRegex(l, r"^\s*(if|then|else|fi)\b")
        # what MBOOT stores: the quotes removed, the text byte for byte
        self.assertEqual(self.plain_pieces(want[0])[0], "setenv chroma_check " + check)
        self.assertTrue(footer_ok(out))

    def test_fallback_remove_plain_setenv_lines(self):
        r, out = self.fb_run("rm", extra=("--disarm", "--fallback-remove"))
        self.assertEqual(r.returncode, 0, r.stderr)
        t = header_text(out)
        self.assertIn("setenv bootcmd 'run a; run b'", t)
        self.assertIn("setenv chroma_fallback 0", t)
        # never unset a variable that may be absent: that setenv fails and stops MBOOT's script
        self.assertFalse([l for l in t if re.fullmatch(r"setenv (chroma_check|chroma_check_t|chroma_fallback)", l)])

    def test_no_unset_of_a_possibly_absent_variable(self):
        # U-Boot 2011.06: setenv without a value fails when the variable is absent, and a failed line stops MBOOT's
        # script before its end lines. Every bare "setenv X" must come right after a "setenv X <value>".
        for name, extra in (("dis", ("--disarm",)), ("fbi", ("--disarm", "--fallback-install")),
                            ("fbr", ("--disarm", "--fallback-remove"))):
            r, out = self.fb_run("unset-" + name, extra=extra)
            self.assertEqual(r.returncode, 0, r.stderr)
            t = header_text(out)
            for i, l in enumerate(t):
                m = re.fullmatch(r"setenv (\w+)", l)
                if m:
                    self.assertTrue(i and t[i - 1].startswith("setenv %s " % m.group(1)), (name, i, l))
            self.assertIn("setenv chroma_fail 0", t)

    def test_fallback_install_off_by_default(self):
        r, out = self.fb_run("off", extra=("--disarm",))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse(any("chroma_check" in l for l in header_text(out)))

    def test_fallback_install_refuses_unknown_bootcmd(self):
        for stock in (b"UNKNOWN\n", b"UNKNOWN", b"\n"):
            r, out = self.fb_run("unk%d" % len(stock), stock=stock)
            self.assertNotEqual(r.returncode, 0)
            self.assertFalse(os.path.exists(out))
        # the recorded stock bootcmd (read from the test projector 2026-12-19, "run chroma_check; " prefix removed)
        self.assertEqual(rd(os.path.join(REPO, "tools", "fallback", "bootcmd-stock.txt")).strip(),
                         b"mmc read.p 0x23000000 dtb 0x00100000; mmc read.p 0x25000000 boot 0x02000000; bootm 0x25000000")

    def test_fallback_install_refuses_single_quote(self):
        r, out = self.fb_run("q1", check=b"setenv a 'x'\n")
        self.assertNotEqual(r.returncode, 0)
        r, out = self.fb_run("q2", stock=b"run 'a'\n")
        self.assertNotEqual(r.returncode, 0)

    def test_fallback_line_longer_than_probe_refused(self):
        r, out = self.fb_run("long", check=b"a\n", stock=b"run x; " + b"b" * 60 + b"\n")
        self.assertNotEqual(r.returncode, 0)
        self.assertFalse(os.path.exists(out))

    def test_fallback_install_needs_disarm(self):
        r, out = self.fb_run("nodisarm", extra=("--fallback-install",))
        self.assertNotEqual(r.returncode, 0)

    def test_release_pack_does_not_pass_option(self):
        # 2026-12-20: chroma-ota booted sets the hook up from Android; no stick runs the fallback lines on MBOOT
        for rel in ("tools/pack-usb.py", "tools/make-release-a13.sh"):
            code = [l for l in rd(os.path.join(REPO, rel)).decode().splitlines() if not l.strip().startswith("#")]
            self.assertFalse([l for l in code if "--fallback-install" in l], rel)
        self.assertRegex(rd(os.path.join(REPO, "tools/make-release-a13.sh")).decode(), r'--format-data="\$WIPE" --disarm >')

    # --- fix round 1: probe, remove, character rules, modes -----------------------------------------
    def test_fallback_probe_only_chroma_check_t(self):
        r, out = self.fb_run("probe", extra=("--disarm", "--fallback-probe"))
        self.assertEqual(r.returncode, 0, r.stderr)
        t = header_text(out)
        want = rd(os.path.join(REPO, "tools", "fallback", "chroma_check.txt"))[:-1]
        self.assertIn("setenv chroma_check_t '" + want.decode() + "'", t)
        self.assertFalse([l for l in t if "bootcmd" in l or l.startswith("setenv chroma_check ")])
        self.assertTrue(footer_ok(out))

    def test_fallback_probe_works_with_unknown_stock(self):
        r, out = self.fb_run("probeunk", stock=b"UNKNOWN\n", extra=("--disarm", "--fallback-probe"))
        self.assertEqual(r.returncode, 0, r.stderr)


    def test_fallback_remove_refuses_unknown_and_quote(self):
        self.assertNotEqual(self.fb_run("rmu", stock=b"UNKNOWN\n", extra=("--disarm", "--fallback-remove"))[0].returncode, 0)
        self.assertNotEqual(self.fb_run("rmq", stock=b"run 'a'\n", extra=("--disarm", "--fallback-remove"))[0].returncode, 0)

    def test_fallback_stock_refuses_dollar_backslash_percent_nonascii(self):
        for i, st in enumerate((b"run $a\n", b"run \\a\n", b"run 5%\n", "run \u00e9\n".encode(), b"run \"a\"\n", b"run\ta\n")):
            self.assertNotEqual(self.fb_run("bad%d" % i, stock=st)[0].returncode, 0, st)

    def test_fallback_check_tests_never_empty_and_no_and_in_if_test(self):
        # MBOOT's hush misfired `if test "${chroma_fail}" = xxx && test "${chroma_armed}" = 1` with an empty
        # chroma_fail: every first start after an install fired the rollback (OTA retests #1-#7, experiment C,
        # 2026-12-18). One `test` with a value that is never empty, no && inside an `if test`.
        for name in ("chroma_check.txt", "chroma_check_t.txt"):
            t = rd(os.path.join(REPO, "tools", "fallback", name)).decode()
            self.assertIn('if test "${chroma_fail}a${chroma_armed}" = xxxa1; then', t, name)
            for cond in re.findall(r"(?:if|elif) (test [^;]*);", t):
                self.assertNotIn("&&", cond, (name, cond))
                self.assertNotIn("||", cond, (name, cond))
                if "chroma_fail" in cond or "chroma_armed" in cond:   # the test that starts the rollback
                    for q in re.findall(r'"([^"]*)"', cond):
                        self.assertTrue(re.sub(r"\$\{\w+\}", "", q), (name, cond, "a quoted operand that can be empty"))

    def test_fallback_check_allows_dollar_refuses_percent_backslash(self):
        self.assertIn(b"${", rd(os.path.join(REPO, "tools", "fallback", "chroma_check.txt")))
        pr = ("--disarm", "--fallback-probe")
        self.assertEqual(self.fb_run("chkok", extra=pr)[0].returncode, 0)
        self.assertNotEqual(self.fb_run("chk1", check=b"echo 5%\n", extra=pr)[0].returncode, 0)
        self.assertNotEqual(self.fb_run("chk2", check=b"echo \\n\n", extra=pr)[0].returncode, 0)
        self.assertNotEqual(self.fb_run("chk3", check="echo \u00e9\n".encode(), extra=pr)[0].returncode, 0)

    def test_fallback_options_refused_in_other_modes(self):
        for opt in ("--fallback-install", "--fallback-probe", "--fallback-remove"):
            for mode in ("test", "wipe-format"):
                r, out = self.fb_run("m-%s-%s" % (opt, mode), extra=("--disarm", opt), mode=mode)
                self.assertNotEqual(r.returncode, 0, (opt, mode))
        d = os.path.join(self.d, "inst")
        os.makedirs(d)
        img, fmt = make_fakes(d)
        r = run("install", os.path.join(d, "o.bin"), os.path.join(img, "system.img"), fmt, "--fallback-install")
        self.assertNotEqual(r.returncode, 0)

    def test_fallback_options_exclusive(self):
        r, out = self.fb_run("excl", extra=("--disarm", "--fallback-install", "--fallback-remove"))
        self.assertNotEqual(r.returncode, 0)

    def test_pack_usb_probe_not_with_release(self):
        src = rd(os.path.join(REPO, "tools", "pack-usb.py")).decode()
        self.assertIn("(['--fallback-probe'] if probe else [])", src)
        self.assertRegex(src, r"if probe and release:\n\s+print\(")

    def test_mboot_env_probe_check(self):
        spec = importlib.util.spec_from_file_location("mboot_env2", os.path.join(REPO, "tools", "mboot-env.py"))
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        want = rd(os.path.join(REPO, "tools", "fallback", "chroma_check.txt")).decode()[:-1]
        self.assertTrue(m.probe_check({"chroma_check_t": want}, want)[0])
        self.assertFalse(m.probe_check({}, want)[0])
        self.assertFalse(m.probe_check({"chroma_check_t": want[:-5]}, want)[0])
        ok, msg = m.probe_check({"chroma_check_t": want[:10] + "X" + want[11:]}, want)
        self.assertFalse(ok)
        self.assertIn("byte 10", msg)


if __name__ == "__main__":
    unittest.main()
