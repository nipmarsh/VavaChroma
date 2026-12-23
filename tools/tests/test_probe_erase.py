"""chroma-probe.sh erase_leftover (Restore Factory Settings): a request the starter did not handle is removed and
reported, /data/chroma/erase-done goes once no request is left, the test-build testkit goes back to
/data/chroma/probe, release builds only delete it."""
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "aosp", "device", "chroma")
PROBE = os.path.join(ROOT, "prebuilt", "chroma-probe.sh")
NONCE = "0123456789abcdef0123456789abcdef"


def body():
    m = re.search(r"^erase_leftover\(\) \{\n(.*?)^\}\n", open(PROBE).read(), re.S | re.M)
    assert m, "erase_leftover() not found"
    return m.group(0)


class EraseLeftover(unittest.TestCase):
    def tearDown(self):
        if getattr(self, "t", None):
            shutil.rmtree(self.t, ignore_errors=True)

    def run_fn(self, debug=False, req=None, done=None, testkit=None, probe_keys=False, link_kit=False, android="13", guard=None):
        t = self.t = tempfile.mkdtemp(prefix="probe-erase-")
        C, D, P = t + "/cache/chroma", t + "/data/chroma", t + "/data/chroma/probe"
        os.makedirs(C)
        os.makedirs(D)
        if req is not None:
            e = "/erase16" if android == "16" else "/erase"
            open(C + e + ".req", "w").write(req)
            open(C + e + ".state", "w").write("attempt 1 %s\n" % NONCE)
        if guard is not None:
            open(C + "/erase.req", "w").write(guard)
        if done is not None:
            open(D + "/erase-done", "w").write(done)
        if testkit is not None:
            if link_kit:
                os.makedirs(t + "/elsewhere")
                for k, v in testkit.items():
                    open(t + "/elsewhere/" + k, "w").write(v)
                os.symlink(t + "/elsewhere", C + "/testkit")
            else:
                os.makedirs(C + "/testkit")
                for k, v in testkit.items():
                    open(C + "/testkit/" + k, "w").write(v)
        if probe_keys:
            os.makedirs(P)
            open(P + "/adb_keys", "w").write("OLD")
        code = body().replace("/cache/chroma", C).replace("/data/chroma", D)
        script = ('getprop() { [ "$1" = ro.chroma.android ] && echo ' + android + '; }\n') + ('P=%s\nDEBUG=%s\nchown() { :; }\nsync() { :; }\nlog() { echo "$*" >> %s/log; }\n'
                  % (P, "1" if debug else "0", t)) + code + "\nerase_leftover; exit 0\n"
        r = subprocess.run([os.environ.get("TEST_SHELL", "sh"), "-c", script], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.C, self.D, self.P = C, D, P
        self.log = open(t + "/log").read() if os.path.exists(t + "/log") else ""

    def read(self, path):
        return open(path).read() if os.path.exists(path) else None

    def test_nothing_to_do(self):
        self.run_fn()
        self.assertEqual(os.listdir(self.C), [])
        self.assertEqual(self.log, "")

    def test_leftover_request_refused_not_handled(self):
        self.run_fn(req="chroma-erase 1 real %s\n" % NONCE)
        self.assertEqual(sorted(os.listdir(self.C)), ["erase.result"])
        self.assertEqual(self.read(self.C + "/erase.result"), "refused not-handled\n")
        self.assertEqual(oct(os.stat(self.C + "/erase.result").st_mode & 0o777), "0o600")
        self.assertIn("removed", self.log)

    def test_leftover_request_with_matching_erase_done(self):
        self.run_fn(req="chroma-erase 1 real %s\n" % NONCE, done=NONCE + "\n")
        self.assertEqual(self.read(self.C + "/erase.result"), "done 0 0 -\n")
        self.assertIsNone(self.read(self.D + "/erase-done"))

    def test_other_nonce_is_not_done(self):
        self.run_fn(req="chroma-erase 1 real %s\n" % NONCE, done="f" * 32 + "\n")
        self.assertEqual(self.read(self.C + "/erase.result"), "refused not-handled\n")

    def test_16_keeps_the_rollback_guard(self):
        """On 16 erase.req is the starter's guard: 1.0's starter wipes with it after a rollback. Found gone 2026-12-23."""
        g = "chroma-erase 1 real %s\n" % NONCE
        for debug in (False, True):
            self.run_fn(debug=debug, android="16", guard=g)
            self.assertEqual(os.listdir(self.C), ["erase.req"])
            self.assertEqual(self.read(self.C + "/erase.req"), g)
            self.assertEqual(self.log, "")
            shutil.rmtree(self.t)

    def test_16_settles_its_own_request(self):
        g = "chroma-erase 1 real %s\n" % ("e" * 32)
        self.run_fn(android="16", guard=g, req="chroma-erase 1 real %s\n" % NONCE, done=NONCE + "\n")
        self.assertEqual(sorted(os.listdir(self.C)), ["erase.req", "erase16.result"])
        self.assertEqual(self.read(self.C + "/erase16.result"), "done 0 0 -\n")
        self.assertEqual(self.read(self.C + "/erase.req"), g)
        self.assertIsNone(self.read(self.D + "/erase-done"))

    def test_erase_done_removed_without_request(self):
        self.run_fn(done=NONCE + "\n")
        self.assertIsNone(self.read(self.D + "/erase-done"))

    def test_testkit_restored_on_test_builds(self):
        self.run_fn(debug=True, testkit={"adb_keys": "KEY", "WifiConfigStore.xml": "<w/>"})
        self.assertEqual(self.read(self.P + "/adb_keys"), "KEY")
        self.assertEqual(self.read(self.P + "/WifiConfigStore.xml"), "<w/>")
        self.assertEqual(os.stat(self.P).st_mode & 0o777, 0o700)
        self.assertEqual(os.stat(self.P + "/adb_keys").st_mode & 0o777, 0o600)
        self.assertFalse(os.path.exists(self.C + "/testkit"))
        self.assertIn("testkit restored", self.log)

    def test_testkit_not_over_existing_keys(self):
        self.run_fn(debug=True, testkit={"adb_keys": "KEY"}, probe_keys=True)
        self.assertEqual(self.read(self.P + "/adb_keys"), "OLD")
        self.assertFalse(os.path.exists(self.C + "/testkit"))

    def test_release_only_deletes_testkit(self):
        self.run_fn(debug=False, testkit={"adb_keys": "KEY"})
        self.assertFalse(os.path.exists(self.P))
        self.assertFalse(os.path.exists(self.C + "/testkit"))

    def test_testkit_link_ignored(self):
        self.run_fn(debug=True, testkit={"adb_keys": "KEY"}, link_kit=True)
        self.assertFalse(os.path.exists(self.P + "/adb_keys"))
        self.assertTrue(os.path.exists(self.t + "/elsewhere/adb_keys"))


if __name__ == "__main__":
    unittest.main()
