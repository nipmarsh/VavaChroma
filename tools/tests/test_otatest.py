"""tools/bootlog/otatest.c: the test-only update from a USB stick (1.0 -> 16 without the public channel)."""
import os
import re
import stat
import subprocess
import tempfile
import unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(REPO, "tools/bootlog/otatest.c")
FILES = ["ota.json", "ota.json.sig", "boot.img", "ota-apply.bin", "system.img"]


class Deliver(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = tempfile.TemporaryDirectory()
        cls.exe = os.path.join(cls.t.name, "x")
        subprocess.run(["cc", "-Wall", "-Werror", "-DOTATEST_HOST", "-o", cls.exe, SRC], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.t.cleanup()

    def setUp(self):
        self.d = tempfile.TemporaryDirectory()
        self.addCleanup(self.d.cleanup)
        self.stick, self.inc = os.path.join(self.d.name, "usb"), os.path.join(self.d.name, "incoming")
        self.src = os.path.join(self.stick, "chroma-ota-test")
        os.makedirs(self.src)
        os.mkdir(self.inc, 0o700)
        for i, f in enumerate(FILES):
            with open(os.path.join(self.src, f), "wb") as o:
                o.write(os.urandom((3 << 20) + i if f == "system.img" else 100 + i))
        open(os.path.join(self.src, "DELIVER"), "w").close()

    def run_it(self):
        return subprocess.run([self.exe, self.stick, self.inc], capture_output=True, text=True, check=True).stdout.strip()

    def test_delivers_once(self):
        with open(os.path.join(self.inc, "system.img"), "w") as o:
            o.write("an older download")
        self.assertEqual(self.run_it(), "0 DELIVERED")
        for f in FILES:
            a, b = os.path.join(self.src, f), os.path.join(self.inc, f)
            self.assertEqual(open(a, "rb").read(), open(b, "rb").read(), f)
            self.assertEqual(stat.S_IMODE(os.stat(b).st_mode), 0o600)
        self.assertTrue(os.path.exists(os.path.join(self.inc, "READY")))
        self.assertTrue(os.path.exists(os.path.join(self.src, "DELIVERED")))
        os.remove(os.path.join(self.inc, "READY"))
        self.assertEqual(self.run_it(), "1")                                   # the next start copies nothing
        self.assertFalse(os.path.exists(os.path.join(self.inc, "READY")))

    def test_missing_file_changes_nothing(self):
        os.remove(os.path.join(self.src, "ota.json.sig"))
        self.assertEqual(self.run_it(), "-1 FAILED ota.json.sig is not on the stick")
        self.assertEqual(os.listdir(self.inc), [])

    def test_no_folder(self):
        os.rmdir(self.inc)
        self.assertEqual(self.run_it(), "-1 FAILED no download folder")

    def disarm(self):
        r = subprocess.run([self.exe, self.stick, self.d.name, "disarm"], capture_output=True, text=True, check=True)
        return r.stdout.strip()

    def test_disarm_note(self):
        self.assertEqual(self.disarm(), "1")                                   # not asked
        self.assertFalse(os.path.exists(os.path.join(self.d.name, "pending")))
        open(os.path.join(self.src, "DISARM"), "w").close()
        self.assertEqual(self.disarm(), "0")
        self.assertEqual(open(os.path.join(self.d.name, "pending")).read(), "test\n")
        self.assertEqual(self.disarm(), "1")                                   # once
        open(os.path.join(self.src, "DISARM"), "w").close()
        with open(os.path.join(self.d.name, "pending"), "w") as o:
            o.write("3 2.0.0 0\n")
        self.assertEqual(self.disarm(), "-1")                                  # a real install's note is kept
        self.assertEqual(open(os.path.join(self.d.name, "pending")).read(), "3 2.0.0 0\n")

    def test_break_only_when_asked(self):
        c = open(SRC).read()
        self.assertEqual(c.count("erase_restart_standby();"), 1)
        self.assertRegex(c[:c.index("erase_restart_standby();")], r"#ifdef OTA_BREAK\n[^#]*$")
        sh = open(os.path.join(REPO, "tools/bootlog/build-boot-release.sh")).read()
        self.assertIn('case "${CHROMA_OTA_BREAK:-0}" in\n    0) ;;', sh)

    def test_only_in_test_builds(self):
        st = open(os.path.join(REPO, "tools/bootlog/starter.c")).read()
        self.assertEqual(st.count("ota_test_start"), 2)
        for m in re.finditer("ota_test_start", st):
            self.assertRegex(st[:m.start()], r"#ifdef OTA_TEST\n[^#]*$")
        sh = open(os.path.join(REPO, "tools/bootlog/build-boot-release.sh")).read()
        self.assertIn('case "${CHROMA_OTA_TEST:-0}" in\n    0) OTATEST= ;;', sh)

    def test_userdata_only_through_android(self):
        c = open(SRC).read()
        self.assertNotIn("mmcblk", c)                                          # no partition is opened
        body = c[c.index("void ota_test_start("):]
        self.assertEqual(re.findall(r"[^a-z]mount\((\w+)", body), ["NULL", "devs"])
        self.assertLess(body.index('" /data ext4 "'), body.index("ota_test_deliver("))
        self.assertLess(body.index('" /data ext4 "'), body.index("ot_adb();"))


if __name__ == "__main__":
    unittest.main()
