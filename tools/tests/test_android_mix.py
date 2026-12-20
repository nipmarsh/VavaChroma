"""Android 13 / 16 mixed-image refusal (pack-usb.py, make-ota-release.py) and the build's system size gate.

The Android of a system image is ro.chroma.android in its build.prop (none = 13); the Android of a boot image is
the chroma-android=<n> string its starter embeds in the ramdisk (none = 13: the released 1.0 boots have no mark).
    python3 -m unittest tools/tests/test_android_mix.py -v
"""
import gzip
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
TOOLS = os.path.join(ROOT, "tools")
sys.path.insert(0, TOOLS)
import android_mix  # noqa: E402

PACK_USB = os.path.join(TOOLS, "pack-usb.py")
MAKER = os.path.join(TOOLS, "make-ota-release.py")
SIZE_GATE = os.path.join(TOOLS, "aosp", "size-gate.sh")
MKE2FS = next((p for p in (shutil.which("mke2fs"), "/opt/homebrew/opt/e2fsprogs/sbin/mke2fs",
                           "/usr/local/opt/e2fsprogs/sbin/mke2fs", "/sbin/mke2fs") if p and os.path.isfile(p)), None)
HAVE_E2 = bool(MKE2FS and os.path.isfile(android_mix.DEBUGFS))


def make_boot(path, android=None):
    """a boot image (header v0, page 2048) whose gzipped ramdisk holds the starter's mark for `android`, if any"""
    ps = 2048
    kernel = b"KERNEL" * 10
    rd = gzip.compress(b"/init\0" + (b"chroma-android=%s\0" % android.encode() if android else b"") + b"x" * 100)
    pad = lambda b: b + bytes(-len(b) % ps)
    hdr = b"ANDROID!" + struct.pack("<8I", len(kernel), 0, len(rd), 0, 0, 0, 0, ps)
    with open(path, "wb") as f:
        f.write(pad(hdr) + pad(kernel) + pad(rd))


def make_system(path, android=None):
    """a small raw ext4 system image with /system/build.prop (ro.chroma.android only when `android`)"""
    d = tempfile.mkdtemp()
    try:
        os.makedirs(os.path.join(d, "system"))
        with open(os.path.join(d, "system", "build.prop"), "w") as f:
            f.write("# build.prop\nro.build.type=user\n" + ("ro.chroma.android=%s\n" % android if android else ""))
        with open(path, "wb") as f:
            f.truncate(8 << 20)
        subprocess.run([MKE2FS, "-q", "-F", "-t", "ext4", "-b", "4096", "-d", d, path], check=True,
                       capture_output=True, env=dict(os.environ, MKE2FS_CONFIG="/dev/null"))
    finally:
        shutil.rmtree(d)


class Detect(unittest.TestCase):
    def test_props(self):
        self.assertEqual(android_mix.android_of_props("a=b\nro.chroma.android=16\n"), "16")
        self.assertEqual(android_mix.android_of_props("ro.chroma.android=13\n"), "13")
        self.assertEqual(android_mix.android_of_props("ro.build.type=user\n"), "13")   # no mark = 13

    def test_boot_mark_is_read_from_the_unpacked_ramdisk(self):
        with tempfile.TemporaryDirectory() as t:
            for a, want in (("16", "16"), ("13", "13"), (None, "13")):
                p = os.path.join(t, "boot.img")
                make_boot(p, a)
                self.assertEqual(android_mix.boot_android(p), want)
                # the mark is inside gzip: the packed bytes do not show it
                with open(p, "rb") as f:
                    self.assertFalse(b"chroma-android=" in f.read())

    def test_mixed_error(self):
        self.assertIsNone(android_mix.mixed_error("13", "13"))
        self.assertIsNone(android_mix.mixed_error("16", "16"))
        self.assertEqual(android_mix.mixed_error("16", "13"), "mixed Android versions: system 16, boot 13")

    @unittest.skipUnless(HAVE_E2, "needs e2fsprogs")
    def test_system_image(self):
        with tempfile.TemporaryDirectory() as t:
            for a, want in (("16", "16"), ("13", "13"), (None, "13")):
                p = os.path.join(t, "system.img")
                make_system(p, a)
                self.assertEqual(android_mix.system_android(p), want)
            with open(p, "wb") as f:
                f.write(b"not ext4" * 1000)
            with self.assertRaises(RuntimeError):
                android_mix.system_android(p)


@unittest.skipUnless(HAVE_E2, "needs e2fsprogs")
class PackUsb(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.gsi = os.path.join(self.tmp.name, "gsi")
        self.images = os.path.join(self.tmp.name, "images")
        os.makedirs(os.path.join(self.gsi, "a13"))
        os.makedirs(self.images)

    def boot(self, name, android=None):
        make_boot(os.path.join(self.gsi, "a13", name), android)

    def system(self, android=None):
        make_system(os.path.join(self.images, "system-v1.img"), android)

    def pack(self, *flags):
        env = dict(os.environ, CHROMA_IMAGES=self.images, CHROMA_GSI=self.gsi)
        r = subprocess.run([sys.executable, "-I", PACK_USB, "v1", os.path.join(self.tmp.name, "nostick"), *flags],
                           capture_output=True, text=True, env=env, timeout=120)
        return r.returncode, r.stdout + r.stderr

    def test_pack_refuses_mixed_android(self):
        self.system("16")
        self.boot("boot-release.img")                       # the 1.0 release boot: no mark = 13
        code, out = self.pack("--release-boot")
        self.assertEqual(code, 1)
        self.assertIn("mixed Android versions: system 16, boot 13", out)

    def test_pack_refuses_13_system_with_16_boot(self):
        self.system()                                       # no ro.chroma.android = 13
        self.boot("boot-log3.img", "16")
        code, out = self.pack()
        self.assertEqual(code, 1)
        self.assertIn("mixed Android versions: system 13, boot 16", out)

    def test_pack_refuses_16_system_with_an_unmarked_logger_boot(self):
        self.system("16")
        self.boot("boot-a16-log.img")
        code, out = self.pack()
        self.assertIn("mixed Android versions: system 16, boot 13", out)

    def test_16_system_defaults_to_the_16_logger_boot(self):
        self.system("16")
        self.boot("boot-log3.img")                          # a 13 logger boot alone is not used for a 16 system
        code, out = self.pack()
        self.assertEqual(code, 1)
        self.assertIn("boot-a16-log.img", out)
        self.assertNotIn("mixed", out)

    def test_matching_versions_pass_the_check(self):
        for system, boot_name, mark in (("13", "boot-log3.img", None), (None, "boot-log3.img", None),
                                        ("13", "boot-log3.img", "13"), ("16", "boot-a16-log.img", "16")):
            with self.subTest(system=system, boot=boot_name, mark=mark):
                self.system(system)
                self.boot(boot_name, mark)
                code, out = self.pack()
                self.assertNotIn("mixed", out)              # it goes on to packing (which fails here: no usb-wipe)
                self.assertNotIn("cannot tell", out)


class OtaRelease(unittest.TestCase):
    def run_maker(self, prop_android, boot_android_mark):
        with tempfile.TemporaryDirectory() as t:
            system, boot, prop = (os.path.join(t, n) for n in ("system.img", "boot.img", "build.prop"))
            with open(system, "wb") as f:
                f.truncate(1 << 20)
            make_boot(boot, boot_android_mark)
            with open(boot, "ab") as f:
                f.write(bytes(-os.path.getsize(boot) % 512))
            with open(prop, "w") as f:
                f.write("ro.build.type=userdebug\nro.chroma.version=1.2.3\nro.chroma.ota.serial=7\n"
                        + ("ro.chroma.android=%s\n" % prop_android if prop_android else ""))
            r = subprocess.run([sys.executable, MAKER, "--system", system, "--boot", boot, "--build-prop", prop,
                                "--notes-dir", t, "--out", os.path.join(t, "out"), "--test",
                                "--test-system-size", str(1 << 20), "--rollback", os.path.join(t, "none")],
                               capture_output=True, text=True)
            return r.returncode, r.stdout + r.stderr

    def test_refuses_mixed(self):
        code, out = self.run_maker("16", None)
        self.assertNotEqual(code, 0)
        self.assertIn("mixed Android versions: system 16, boot 13", out)
        code, out = self.run_maker(None, "16")
        self.assertIn("mixed Android versions: system 13, boot 16", out)

    def test_matching_versions_pass_the_check(self):
        for prop, mark in (("16", "16"), (None, None), ("13", None)):
            code, out = self.run_maker(prop, mark)
            self.assertNotIn("mixed", out)
            self.assertIn("rollback file not found", out)   # the next check: this one passed


class SizeGate(unittest.TestCase):
    def gate(self, size):
        with tempfile.TemporaryDirectory() as t:
            img = os.path.join(t, "system.img")
            with open(img, "wb") as f:
                f.truncate(size)                            # sparse: no disk used
            r = subprocess.run(["bash", "-c", '. "$1"; chroma_size_gate "$2"', "x", SIZE_GATE, img],
                               capture_output=True, text=True)
            return r.returncode, r.stdout + r.stderr

    def test_size_gate(self):
        code, out = self.gate(1887436801)
        self.assertEqual(code, 1)
        self.assertEqual(out.strip(), "BUILD FAILED: system.img is 1887436801 bytes, over 1887436800")
        code, out = self.gate(1887436800)
        self.assertEqual((code, out), (0, ""))
        self.assertEqual(self.gate(1 << 20)[0], 0)


if __name__ == "__main__":
    unittest.main()
