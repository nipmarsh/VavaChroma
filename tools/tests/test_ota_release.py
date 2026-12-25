"""tools/make-ota-release.py on small fake images (sparse 1,887,436,800-byte system, 1 MiB boot)."""
import gzip
import hashlib
import importlib.util
import os
import re
import struct
import subprocess
import sys
import tempfile
import unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MAKER = os.path.join(REPO, "tools", "make-ota-release.py")
PACK = os.path.join(REPO, "tools", "mstar-pack.py")
SYSTEM_SIZE = 1887436800
BOOT_SIZE = 1 << 20
SMALL = 8 << 20          # fast fake system for tests that do not check the real size
LANGS = ["ar", "de", "es", "fr", "it", "ja", "pt", "zh-CN", "zh-TW"]
NOTES = ["notes.txt"] + [f"notes-{l}.txt" for l in LANGS]
SHA = r"[0-9a-f]{64}"
LINES = [r"\{", r'"format": 1,', r'"version": "\d+\.\d+\.\d+",', r'"serial": \d+,', r'"min_serial": \d+,',
         r'"notes_url": "https://github\.com/nipmarsh/VavaChroma/releases/download/v\d+\.\d+\.\d+/notes\.txt",',
         r'"system_file": "system-\d+\.\d+\.\d+\.img\.gz",', r'"system_gz_size": \d+,', rf'"system_gz_sha256": "{SHA}",',
         r'"system_size": \d+,', rf'"system_sha256": "{SHA}",',
         r'"boot_file": "boot-\d+\.\d+\.\d+\.img\.gz",', r'"boot_gz_size": \d+,', rf'"boot_gz_sha256": "{SHA}",',
         r'"boot_size": \d+,', rf'"boot_sha256": "{SHA}",',
         r'"apply_file": "ota-apply-\d+\.\d+\.\d+\.bin",', r'"apply_size": \d+,', rf'"apply_sha256": "{SHA}"', r"\}"]


def fake_boot(path, size):
    """a size-byte boot image the pack tools can read (header v0, gzipped ramdisk without a chroma-android mark = 13)"""
    ps, rd = 2048, gzip.compress(b"/init\0")
    hdr = b"ANDROID!" + struct.pack("<8I", 16, 0, len(rd), 0, 0, 0, 0, ps) + struct.pack("<I", 0)
    body = hdr + bytes(ps - len(hdr)) + b"K" * 16 + bytes(ps - 16) + rd
    with open(path, "wb") as f:
        f.write(body + bytes(size - len(body)))


def sha(path):
    return hashlib.sha256(open(path, "rb").read()).hexdigest()


class T(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        t = cls.tmp.name
        cls.system = os.path.join(t, "system.img")
        with open(cls.system, "wb") as f:
            f.write(b"SYSTEM" * 100)
            f.truncate(SYSTEM_SIZE)
        cls.boot = os.path.join(t, "boot.img")
        fake_boot(cls.boot, BOOT_SIZE)
        with open(cls.boot, "r+b") as f:
            f.seek(8192)
            f.write(os.urandom(4096))
        cls.small = os.path.join(t, "small-system.img")
        with open(cls.small, "wb") as f:
            f.write(b"SYSTEM" * 100)
            f.truncate(SMALL)
        cls.rb = os.path.join(t, "rb.bin")
        r = subprocess.run([sys.executable, PACK, "ota-rollback", cls.rb, "--system-size", str(SYSTEM_SIZE),
                            "--boot-size", str(BOOT_SIZE)], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        cls.rb_small = os.path.join(t, "rb-small.bin")
        r = subprocess.run([sys.executable, PACK, "ota-rollback", cls.rb_small, "--system-size", str(SMALL),
                            "--boot-size", str(BOOT_SIZE)], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        cls.notes = os.path.join(t, "notes")
        os.mkdir(cls.notes)
        for n in NOTES:
            with open(os.path.join(cls.notes, n), "w", encoding="utf-8") as f:
                f.write("What is new – 新しい\n")
        cls.n = 0

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def prop(self, **kw):
        d = {"ro.build.type": "userdebug", "ro.chroma.version": "1.2.3", "ro.chroma.ota.serial": "7"}
        d.update({k.replace("_", "."): v for k, v in kw.items()})
        d = {k: v for k, v in d.items() if v is not None}
        T.n += 1
        p = os.path.join(self.tmp.name, f"build{T.n}.prop")
        with open(p, "w") as f:
            f.write("# comment\n" + "".join(f"{k}={v}\n" for k, v in d.items()))
        return p

    def run_maker(self, prop=None, test=True, system=None, boot=None, notes=None, rb=None, extra=()):
        T.n += 1
        out = os.path.join(self.tmp.name, f"out{T.n}")
        full = system == "FULL"
        cmd = [sys.executable, MAKER, "--system", self.system if full else (system or self.small), "--boot", boot or self.boot,
               "--build-prop", prop or self.prop(), "--notes-dir", notes or self.notes, "--out", out,
               "--rollback", rb or (self.rb if full else self.rb_small), *extra]
        if test:
            cmd.append("--test")
            if not full and not system:
                cmd += ["--test-system-size", str(SMALL)]
        r = subprocess.run(cmd, capture_output=True, text=True)
        return r, out

    def test_a16_release_needs_its_own_build_number(self):
        for inc in ("eng.root", None, "1.2.2.6.2612250645"):   # 2.0.8: same fingerprint as 2.0.7, Prism crashed
            r, _ = self.run_maker(test=False, prop=self.prop(ro_build_type="user", ro_chroma_android="16",
                                                              ro_build_version_incremental=inc))
            self.assertNotEqual(r.returncode, 0)
            self.assertIn("build number", r.stderr)
        r, _ = self.run_maker(test=False, prop=self.prop(ro_build_type="user", ro_chroma_android="16",
                                                          ro_build_version_incremental="1.2.3.7.2612250645"))
        self.assertNotIn("build number", r.stderr)

    def test_outputs_and_manifest_canonical(self):
        r, out = self.run_maker(system="FULL", test=False, prop=self.prop(ro_build_type="user"),
                                extra=["--min-serial", "2"])
        self.assertEqual(r.returncode, 0, r.stderr)
        text = open(os.path.join(out, "ota.json"), encoding="utf-8").read()
        lines = text.split("\n")
        self.assertEqual(lines[-1], "")
        lines = lines[:-1]
        self.assertEqual(len(lines), len(LINES))
        for line, rx in zip(lines, LINES):
            self.assertRegex(line, "^" + rx + "$")
        self.assertNotIn("\r", text)
        v = {m.group(1): m.group(2).strip('"') for m in re.finditer(r'^"(\w+)": (.+?),?$', text, re.M)}
        self.assertEqual(v["version"], "1.2.3")
        self.assertEqual(v["serial"], "7")
        self.assertEqual(v["min_serial"], "2")
        self.assertEqual(v["system_size"], str(SYSTEM_SIZE))
        self.assertEqual(v["system_sha256"], sha(self.system))
        self.assertEqual(v["system_file"], "system-1.2.3.img.gz")
        self.assertEqual(v["boot_size"], str(BOOT_SIZE))
        self.assertEqual(v["boot_sha256"], sha(self.boot))
        for k in ("system", "boot"):
            gz = os.path.join(out, v[k + "_file"])
            self.assertEqual(v[k + "_gz_size"], str(os.path.getsize(gz)))
            self.assertEqual(v[k + "_gz_sha256"], sha(gz))
        ap = os.path.join(out, v["apply_file"])
        self.assertEqual(v["apply_size"], "20512")
        self.assertEqual(os.path.getsize(ap), 20512)
        self.assertEqual(v["apply_sha256"], sha(ap))
        self.assertIn("ota-sign sign", r.stdout)
        self.assertIn("ota.json.sig", r.stdout)
        # Prism checks the fixed channel release ota-stable (never "latest") and fetches the images from v<version>
        self.assertIn("releases/download/v1.2.3/notes.txt", open(os.path.join(out, "ota.json")).read())
        self.assertIn("gh release upload v1.2.3", r.stdout)
        self.assertIn("gh release upload ota-stable", r.stdout)
        self.assertIn("--clobber", r.stdout)
        self.assertLess(r.stdout.index("gh release upload v1.2.3"), r.stdout.index("gh release upload ota-stable"),
                        "the channel is switched last, when the images are already there")

    def test_gz_deterministic(self):
        r1, o1 = self.run_maker()
        r2, o2 = self.run_maker()
        self.assertEqual(r1.returncode, 0, r1.stderr)
        self.assertEqual(r2.returncode, 0, r2.stderr)
        for n in ("system-1.2.3.img.gz", "boot-1.2.3.img.gz", "ota.json"):
            self.assertEqual(sha(os.path.join(o1, n)), sha(os.path.join(o2, n)), n)

    def refused(self, r, out, why=None):
        self.assertNotEqual(r.returncode, 0)
        self.assertNotIn("Traceback", r.stderr)
        if why:
            self.assertIn(why, r.stderr)
        self.assertFalse(os.path.exists(os.path.join(out, "ota.json")))

    def test_refuses_wrong_system_size(self):
        bad = os.path.join(self.tmp.name, "small.img")
        with open(bad, "wb") as f:
            f.truncate(SYSTEM_SIZE - 512)
        self.refused(*self.run_maker(system=bad), "system is")
        self.refused(*self.run_maker(system=self.small, test=False, prop=self.prop(ro_build_type="user"),
                                     extra=["--test-system-size", "1"]), "--test-system-size needs --test")
        self.refused(*self.run_maker(system=self.small, extra=["--test-system-size", "1"]), "system is")

    def test_refuses_big_boot(self):
        bad = os.path.join(self.tmp.name, "bigboot.img")
        with open(bad, "wb") as f:
            f.truncate((32 << 20) + 512)
        self.refused(*self.run_maker(boot=bad), "boot is")

    def test_refuses_missing_props(self):
        self.refused(*self.run_maker(prop=self.prop(ro_chroma_ota_serial=None)), "needs ro.chroma.version")
        self.refused(*self.run_maker(prop=self.prop(ro_chroma_version=None)), "needs ro.chroma.version")

    def test_refuses_userdebug_without_test(self):
        self.refused(*self.run_maker(test=False), "ro.build.type=user")

    def test_refuses_bad_version(self):
        for v in ("1.2", "1.2.3.4", "v1.2.3", "1.2.x", "1.2.3-rc1", "01.2.3", "1.02.3"):
            self.refused(*self.run_maker(prop=self.prop(ro_chroma_version=v)), "bad version")

    def test_refuses_bad_notes(self):
        d = os.path.join(self.tmp.name, "n2")
        os.mkdir(d)
        for n in NOTES:
            open(os.path.join(d, n), "w").write("x\n")
        # missing
        os.remove(os.path.join(d, "notes-fr.txt"))
        self.refused(*self.run_maker(notes=d), "missing notes file")
        # over 8 KiB
        open(os.path.join(d, "notes-fr.txt"), "wb").write(b"a" * 8193)
        self.refused(*self.run_maker(notes=d), "over 8192")
        # exactly 8 KiB passes
        open(os.path.join(d, "notes-fr.txt"), "wb").write(b"a" * 8192)
        self.assertEqual(self.run_maker(notes=d)[0].returncode, 0)
        # not UTF-8
        open(os.path.join(d, "notes-fr.txt"), "wb").write(b"\xff\xfe\x00bad")
        self.refused(*self.run_maker(notes=d), "not valid UTF-8")

    def test_refuses_rollback_boot_mismatch(self):
        other = os.path.join(self.tmp.name, "boot2.img")
        fake_boot(other, BOOT_SIZE + 512)
        self.refused(*self.run_maker(boot=other), "ota-rollback")

    def test_refuses_nonempty_out_and_bad_min_serial(self):
        self.refused(*self.run_maker(extra=["--min-serial", "8"]), "min-serial")
        self.refused(*self.run_maker(extra=["--min-serial", "0"]), "min-serial")
        full = os.path.join(self.tmp.name, "full-out")
        os.mkdir(full)
        open(os.path.join(full, "x"), "w").close()
        r = subprocess.run([sys.executable, MAKER, "--system", self.small, "--boot", self.boot, "--build-prop",
                            self.prop(), "--notes-dir", self.notes, "--out", full, "--rollback", self.rb_small,
                            "--test", "--test-system-size", str(SMALL)], capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("new or empty", r.stderr)
        self.assertEqual(os.listdir(full), ["x"])

    def load(self):
        spec = importlib.util.spec_from_file_location("mkota", MAKER)
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        return m

    def test_gz_caps(self):
        m = self.load()
        m.check_gz_sizes(1888485376, 33619968)
        with self.assertRaises(SystemExit):
            m.check_gz_sizes(1888485377, 1)
        with self.assertRaises(SystemExit):
            m.check_gz_sizes(1, 33619969)

    def test_cleanup_on_oserror_and_interrupt(self):
        m = self.load()
        for exc in (OSError(28, "No space left on device"), KeyboardInterrupt()):
            def boom(*a, **k):
                raise exc
            m.gz_image = boom
            out = os.path.join(self.tmp.name, f"clean-{type(exc).__name__}")
            argv = ["--system", self.small, "--boot", self.boot, "--build-prop", self.prop(), "--notes-dir",
                    self.notes, "--out", out, "--rollback", self.rb_small, "--test", "--test-system-size", str(SMALL)]
            with self.assertRaises(SystemExit if isinstance(exc, OSError) else KeyboardInterrupt) as c:
                m.main(argv)
            if isinstance(exc, OSError):
                self.assertIn("write failed", str(c.exception))
            self.assertFalse(os.path.exists(out))

    def test_no_private_material(self):
        r, out = self.run_maker(extra=["--key", "/nonexistent/private.key"])
        self.assertEqual(r.returncode, 0, r.stderr)
        want = sorted(["system-1.2.3.img.gz", "boot-1.2.3.img.gz", "ota-apply-1.2.3.bin", "ota.json"] + NOTES)
        self.assertEqual(sorted(os.listdir(out)), want)
        self.assertIn("/nonexistent/private.key", r.stdout)
        for n in NOTES:
            self.assertEqual(open(os.path.join(out, n), "rb").read(), open(os.path.join(self.notes, n), "rb").read())


if __name__ == "__main__":
    unittest.main()
