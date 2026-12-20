"""Tests of tools/ota-night-check.sh against a fake adb (tools/tests/fake-adb-ota-night.sh). Never touches a device."""
import os
import re
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
SCRIPT = os.path.join(TOOLS, "ota-night-check.sh")
FORBIDDEN = ("setprop", "rm ", "chmod", "chown", "reboot", "keyevent", "settings put", "am start", "force-stop",
             "svc ", "wifi", "mboot-env", "mv ", "dd ", "tee ")


def run(**knobs):
    d = tempfile.mkdtemp(prefix="otanight-")
    env = dict(os.environ, FAKE_DIR=d, OTACHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"),
               ADB=os.path.join(HERE, "fake-adb-ota-night.sh"), CHROMA_SERIAL="10.0.0.9:5555", HOME=d)
    env.update({k: str(v) for k, v in knobs.items()})
    p = subprocess.run(["bash", SCRIPT], env=env, capture_output=True, text=True, timeout=60)
    return d, p


class OtaNight(unittest.TestCase):
    def fails(self, p):
        return [l for l in p.stdout.splitlines() if l.startswith("FAIL")]

    def test_good_device(self):
        d, p = run()
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(self.fails(p), [])
        self.assertIn("PASS  3rd_rw partition PARTNAME=3rd_rw", p.stdout)
        self.assertIn("INFO  /data ext4 inline_data", p.stdout)
        self.assertRegex(p.stdout, r"Summary: \d+ PASS, 0 FAIL")
        self.assertEqual(open(d + "/lock.log").read().split("\n")[:2], ["take ota-night", "release ota-night"])

    def expect_fail(self, text, **knobs):
        d, p = run(**knobs)
        self.assertEqual(p.returncode, 1, p.stdout)
        self.assertTrue(any(text in l for l in self.fails(p)), p.stdout)

    def test_wrong_binary_mode(self): self.expect_fail("chroma-ota 0755", FAKE_OTA_MODE=775)
    def test_missing_binary(self): self.expect_fail("chroma-ota 0755", FAKE_NO_OTA=1)
    def test_wrong_serial(self): self.expect_fail("ro.chroma.ota.serial", FAKE_SERIAL=2)
    def test_wrong_version(self): self.expect_fail("ro.chroma.version", FAKE_VERSION="0.9")
    def test_busy_state(self): self.expect_fail("sys.chroma.ota", FAKE_STATE="apply")
    def test_ota_dir_mode(self): self.expect_fail("/data/chroma/ota 0711", FAKE_OTA_DIR_MODE=700)
    def test_leaky_child(self): self.expect_fail("other /data/chroma children", FAKE_LEAK_MODE=755)
    def test_mik_mode(self): self.expect_fail("/dev/mik", FAKE_MIK_MODE=666)
    def test_no_booted(self): self.expect_fail("chroma-ota booted ran", FAKE_NO_BOOTED=1)
    def test_error_line(self): self.expect_fail("error lines in logcat", FAKE_ERR_LINE=1)
    def test_no_3rd_rw(self): self.expect_fail("3rd_rw", FAKE_NO_3RD=1)
    def test_stale_logs(self): self.expect_fail("probe / a16log", FAKE_NO_FRESH=1)
    def test_incoming_wrong_owner(self): self.expect_fail("ota/incoming", FAKE_INC="0 700")
    def test_no_root(self): self.expect_fail("root through su 0", FAKE_NO_ROOT=1)

    def lines(self, **knobs):
        d, p = run(**knobs)
        return p, p.stdout

    def test_fallback_ok(self):
        p, out = self.lines()
        self.assertIn("PASS  ota/fallback", out)
        self.assertNotIn("updates blocked", out)

    def test_fallback_blocked_is_info(self):
        for w in ("check", "bootcmd", "bootok", "boot_size", "rollback_script", "env"):
            p, out = self.lines(FAKE_FALLBACK=w)
            self.assertEqual(p.returncode, 0, out)
            self.assertIn("PASS  ota/fallback", out)
            self.assertIn("INFO  updates blocked: " + w, out)

    def test_fallback_missing_or_unknown(self):
        self.expect_fail("ota/fallback", FAKE_FALLBACK="none")
        self.expect_fail("ota/fallback", FAKE_FALLBACK="banana")

    def test_fallback_bad_mode(self):
        self.expect_fail("ota/fallback", FAKE_FALLBACK_MODE="666 root:root")
        self.expect_fail("ota/fallback", FAKE_FALLBACK_MODE="644 shell:shell")

    def test_new_status_words_parse(self):
        for st in ("INSTALL_INCOMPLETE 7", "ROLLBACK_INCOMPLETE 7 boot", "REFUSED 7 restart", "REFUSED 7 boot_size"):
            p, out = self.lines(FAKE_STATUS=st)
            self.assertEqual(p.returncode, 0, out)
            self.assertIn("INFO  ota/status word", out)
            self.assertIn(st, out)

    def test_rb_asks(self):
        p, out = self.lines(FAKE_RBASKS=1)
        self.assertEqual(p.returncode, 0, out)
        self.assertIn("INFO  ota/rb-asks present", out)
        p, out = self.lines()
        self.assertNotIn("rb-asks", out)

    def test_only_read_commands_reach_the_device(self):
        d, p = run()
        calls = open(d + "/calls.log").read()
        self.assertTrue(calls)
        for bad in FORBIDDEN:
            self.assertNotIn(bad, calls)

    def test_script_has_no_write_commands(self):
        src = open(SCRIPT).read()
        code = "\n".join(l for l in src.splitlines() if not l.lstrip().startswith("#"))
        for bad in FORBIDDEN:
            self.assertNotRegex(code, r"(?<![\w-])" + re.escape(bad), "forbidden: " + bad)
        self.assertNotIn("mboot-env", code)


if __name__ == "__main__":
    unittest.main()
