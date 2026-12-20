"""`tools/projector-check.sh stage3 remote` and `stage3 remote user` against a fake adb (tools/tests/fake-adb-remote.sh).
Never touches a device. Run:  python3 -m unittest tools/tests/test_remote_check.py -v"""
import os
import re
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
SCRIPT = os.path.join(TOOLS, "projector-check.sh")
FORBIDDEN = ("KEYCODE_HOME", "KEYCODE_POWER", "AUTOPAIR_RESCAN", "removeBond", "createBond", "cancelBondProcess", "unpair",
             "bluetooth_manager enable", "bluetooth_manager disable", "svc ", "settings put", "wifi", "ifconfig", "ip addr",
             "reboot", "setprop", "pm disable", "pm clear")


def run(args=("stage3", "remote"), env=None, stdin=""):
    d = tempfile.mkdtemp(prefix="remotecheck-")
    e = dict(os.environ, FAKE_DIR=d + "/fake", CHROMA_LOGS=d + "/logs", ADB=os.path.join(HERE, "fake-adb-remote.sh"),
             CHROMA_SERIAL="10.0.0.9:5555", REMOTE_CHECK_NAP="0.1", REMOTE_CHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"),
             HOME=d)
    e.update(env or {})
    p = subprocess.run(["bash", SCRIPT, *args], env=e, capture_output=True, input=stdin.encode(), timeout=240)
    p.stdout = p.stdout.decode()
    p.stderr = p.stderr.decode()
    return d, p


def calls(d):
    return open(d + "/fake/calls.log").read()


def outdir(p):
    """The stage's log folder, from the last table line (config.sh may move CHROMA_LOGS)."""
    return re.search(r"logs in (\S+)\)", p.stdout).group(1)


def table(p):
    return p.stdout.replace("\r", "\n")


class ReadOnlyRun(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.d, cls.p = run()

    def test_passes(self):
        self.assertEqual(self.p.returncode, 0, table(self.p)[-3000:] + self.p.stderr)
        self.assertIn("STAGE3 REMOTE PASS (0 FAIL", self.p.stdout)

    def test_every_view_and_back(self):
        t = table(self.p)
        for v in ("overlay waiting", "overlay bonding", "overlay success", "overlay failure",
                  "setup searching", "setup paired", "setup failed"):
            self.assertRegex(t, r"PASS\s+view logged as expected: %s\s" % v)
            self.assertRegex(t, r"PASS\s+closed with Back: %s\s" % v)

    def test_views_match_the_fakes(self):
        c = calls(self.d)
        self.assertIn("--es fake bonding,bonded,hid", c)
        self.assertIn("--es fake bonding,none", c)
        self.assertRegex(c, r"RemotePairHook\n")                       # waiting: no fake extra
        self.assertIn("--ez dry_run true --es dry_step remote --es remote_look paired", c)
        views = open(outdir(self.p) + "/views.tsv").read()
        self.assertIn("overlay success\tSUCCESS\tSUCCESS", views)
        self.assertIn("overlay failure\tFAILED\tFAILED", views)

    def test_one_screencap_per_view(self):
        out = outdir(self.p)
        for n in ("overlay-waiting", "overlay-bonding", "overlay-success", "overlay-failure", "setup-searching",
                  "setup-paired", "setup-failed"):
            self.assertGreater(os.path.getsize("%s/%s.png" % (out, n)), 1000, n)
        self.assertEqual(len(re.findall(r"exec-out screencap -p", calls(self.d))), 7)   # one per view; the skipped broadcast check takes none

    def test_lock_taken_and_released_and_ends_on_livetv(self):
        lock = open(self.d + "/fake/lock.log").read().split("\n")
        self.assertEqual([l for l in lock if l], ["take remote-check", "release remote-check"])
        last = [l for l in calls(self.d).splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick 7 --ez force true")

    def test_nothing_forbidden_is_sent(self):
        c = calls(self.d)
        for bad in FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        self.assertNotIn("com.smc.action.BT_PAIRING", c)

    def test_broadcast_skipped_without_privilege(self):
        self.assertRegex(table(self.p), r"INFO\s+BT_PAIRED broadcast on the real overlay \(skipped\)")


class SetupGuard(unittest.TestCase):
    """C1: nothing is stopped or started unless first setup is really complete."""
    def refused(self, env):
        d, p = run(env=env)
        self.assertEqual(p.returncode, 2, table(p)[-1500:])
        self.assertIn("ABORT", p.stdout)
        c = calls(d)
        for bad in ("force-stop", "InputsHook", "RemotePairHook", "SetupHook", "input keyevent"):
            self.assertNotIn(bad, c, bad)
        self.assertFalse(os.path.exists(d + "/fake/lock.log"), "no lock taken either")

    def test_prism_setup_not_done(self):
        self.refused({"FAKE_SETUP_UNDONE": "prism_setup_done"})

    def test_device_not_provisioned(self):
        self.refused({"FAKE_SETUP_UNDONE": "device_provisioned"})

    def test_user_setup_not_complete(self):
        self.refused({"FAKE_SETUP_UNDONE": "user_setup_complete"})

    def test_setup_on_screen(self):
        self.refused({"FAKE_SETUP_TOP": "1"})

    def test_lock_failure_aborts(self):
        d = tempfile.mkdtemp(prefix="badlock-")
        lock = d + "/lock.sh"
        open(lock, "w").write("#!/bin/bash\nexit 1\n")
        os.chmod(lock, 0o755)
        dd, p = run(env={"REMOTE_CHECK_LOCK": lock})
        self.assertEqual(p.returncode, 2)
        self.assertNotIn("force-stop", calls(dd))

    def test_runs_inside_the_callers_lock(self):
        # post-install-check.sh holds the lock (holder post-install) and runs this stage inside it: no second take
        # (that waited 600 s and aborted with exit 2), and no release (the caller releases it)
        d = tempfile.mkdtemp(prefix="heldlock-")
        lock = d + "/lock.sh"
        open(lock, "w").write('#!/bin/bash\necho "$*" >> %s/lock.log\n[ "$1" = who ] && echo "post-install 23:00"\nexit 0\n' % d)
        os.chmod(lock, 0o755)
        dd, p = run(env={"REMOTE_CHECK_LOCK": lock, "REMOTE_CHECK_LOCK_HELD": "post-install"})
        self.assertNotIn("ABORT: the device lock", p.stdout)
        self.assertEqual([l for l in open(d + "/lock.log").read().split("\n") if l], ["who"])
        self.assertIn("force-stop", calls(dd), "the stage ran")

    def test_held_name_must_match_the_lock_file(self):
        # REMOTE_CHECK_LOCK_HELD alone does not skip the lock: the lock file must name that holder
        d = tempfile.mkdtemp(prefix="otherlock-")
        lock = d + "/lock.sh"
        open(lock, "w").write('#!/bin/bash\necho "$*" >> %s/lock.log\n[ "$1" = who ] && echo "diag 23:00"\nexit 0\n' % d)
        os.chmod(lock, 0o755)
        run(env={"REMOTE_CHECK_LOCK": lock, "REMOTE_CHECK_LOCK_HELD": "post-install"})
        self.assertIn("take remote-check", open(d + "/lock.log").read())


class Variants(unittest.TestCase):
    def test_idle_remote_is_not_a_fail(self):
        # I1: bonded but no HID input device (the normal idle state): HID is INFO
        d, p = run()
        self.assertRegex(table(p), r"PASS\s+remote bonded \(before\)")
        self.assertRegex(table(p), r"INFO\s+remote HID connected \(before;")

    def test_hid_flip_does_not_fail_snapshots(self):
        d, p = run(env={"FAKE_INPUT": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-1500:])

    def test_unreadable_top_is_unknown_not_closed(self):
        d, p = run(env={"FAKE_NO_TOP": "1"})
        self.assertRegex(table(p), r"INFO\s+closed with Back: overlay waiting\s+unknown")
        self.assertNotRegex(table(p), r"PASS\s+closed with Back")

    def test_real_overlay_broken_is_fail_not_skip(self):
        self.fails({"FAKE_REAL_BROKEN": "1"}, r"FAIL\s+BT_PAIRED broadcast leaves the overlay at PAIRING at most\s+the real overlay did not start")

    def fails(self, env, name_regex, rc=1):
        d, p = run(env=env)
        self.assertEqual(p.returncode, rc, table(p)[-2500:] + p.stderr)
        self.assertRegex(table(p), name_regex)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take remote-check", "release remote-check"], "lock released after a FAIL too")
        return d, p

    def test_hooks_missing_fail(self):
        # plan step 2: before the new Prism is installed the hooks are missing
        self.fails({"FAKE_NO_HOOK": "1"}, r"FAIL\s+view logged as expected: overlay waiting\s+wanted WAITING, got none")

    def test_setup_hook_missing_fails(self):
        self.fails({"FAKE_NO_SETUP": "1"}, r"FAIL\s+view logged as expected: setup paired")

    def test_real_broadcast_checked_when_startable(self):
        d, p = run(env={"FAKE_REAL": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-2500:])
        self.assertRegex(table(p), r"PASS\s+BT_PAIRED broadcast leaves the overlay at PAIRING at most\s+views after the broadcast: PAIRING")
        self.assertIn("am broadcast -a com.smc.action.BT_PAIRED", calls(d))

    def test_broadcast_reaching_success_fails(self):
        self.fails({"FAKE_REAL": "1", "FAKE_BROADCAST_SUCCESS": "1"}, r"FAIL\s+BT_PAIRED broadcast leaves the overlay at PAIRING at most")

    def test_state_change_fails(self):
        self.fails({"FAKE_BT_FLIP": "1"}, r"FAIL\s+snapshots identical before/after")

    def test_autopair_restart_fails(self):
        self.fails({"FAKE_AP_DIES": "1"}, r"FAIL\s+AutoPair alive, not restarted")

    def test_remote_missing_fails(self):
        self.fails({"FAKE_NO_REMOTE": "1"}, r"FAIL\s+remote bonded \(before\)")

    def test_real_rescan_line_fails(self):
        self.fails({"FAKE_RESCAN": "1"}, r"FAIL\s+no 'remote rescan requested' line")

    def test_avc_fails(self):
        self.fails({"FAKE_AVC": "1"}, r"FAIL\s+no avc: lines naming org.prism.projector")

    def test_crash_of_ours_fails(self):
        self.fails({"FAKE_CRASH": "1"}, r"FAIL\s+no new dropbox crash for org.prism.projector")

    def test_back_not_taken_fails(self):
        self.fails({"FAKE_NO_BACK": "1"}, r"FAIL\s+closed with Back: overlay waiting")

    def test_bad_screencap_fails(self):
        self.fails({"FAKE_BAD_PNG": "1"}, r"FAIL\s+one screencap per view")

    def test_unknown_mode_is_usage(self):
        d, p = run(args=("stage3", "remote", "bogus"))
        self.assertEqual(p.returncode, 2)


class UserPresent(unittest.TestCase):
    def prep(self, windows):
        """windows: four window dumps; lines: the log lines each step produces."""
        d = tempfile.mkdtemp(prefix="remoteuser-")
        os.makedirs(d + "/fake")
        for i, w in enumerate(windows, 1):
            open("%s/fake/windows.%d" % (d, i), "w").write(w[0])
            open("%s/fake/lines.%d" % (d, i), "w").write("\n".join(w[1]) + "\n")
        return d

    def go(self, windows, stdin="yes\n\n\n\n\n"):
        d = self.prep(windows)
        e = dict(os.environ, FAKE_DIR=d + "/fake", CHROMA_LOGS=d + "/logs", ADB=os.path.join(HERE, "fake-adb-remote.sh"),
                 CHROMA_SERIAL="10.0.0.9:5555", REMOTE_CHECK_NAP="0.1", REMOTE_CHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"), HOME=d)
        p = subprocess.run(["bash", SCRIPT, "stage3", "remote", "user"], env=e, capture_output=True, input=stdin.encode(), timeout=240)
        p.stdout = p.stdout.decode()
        return d, p

    # the real `dumpsys window windows` lists every window twice: "Window #n Window{..}:" and "#k Window{..}" under
    # "Hiding System Alert Windows"; only the first form counts
    @staticmethod
    def win(i, name):
        return ("  Window #%d Window{1ac93%d u0 %s}:\n    mDisplayId=0\n" % (i, i, name)
                + "  Hiding System Alert Windows:\n  #0 Window{1ac93%d u0 %s}\n" % (i, name))

    OVER = win.__func__(3, "org.prism.projector/org.prism.projector.RemotePairActivity")
    AP = win.__func__(2, "com.mediatek.autopair")
    SETUP = win.__func__(4, "org.prism.projector/org.prism.projector.SetupActivity")

    def good(self):
        return [(self.AP, ["remote back view=PAIRING"]),
                (self.SETUP, ["setup remote event com.smc.action.BT_PAIRED"]),
                (self.SETUP + self.OVER, ["remote overlay device=AA:XX:XX:XX:XX:FF"]),
                (self.OVER, [])]

    def test_all_four_pass(self):
        d, p = self.go(self.good())
        t = table(p)
        self.assertEqual(p.returncode, 0, t[-2500:])
        self.assertIn("STAGE3 REMOTE USER PASS (0 FAIL", t)
        self.assertEqual([l for l in open(d + "/fake/lock.log").read().split("\n") if l], ["take remote-check", "release remote-check"])
        self.assertEqual(len(re.findall(r"exec-out screencap -p", open(d + "/fake/calls.log").read())), 4)
        for bad in FORBIDDEN:
            self.assertNotIn(bad, open(d + "/fake/calls.log").read(), bad)

    def test_overlay_over_setup_remote_step_fails(self):
        g = self.good()
        g[1] = (self.SETUP + self.OVER, ["remote overlay device=AA:XX:XX:XX:XX:FF"])
        d, p = self.go(g)
        self.assertEqual(p.returncode, 1)
        self.assertRegex(table(p), r"FAIL\s+pairing on setup's Connect remote step shows nothing from us")

    def test_two_windows_fail(self):
        g = self.good()
        g[3] = (self.OVER + self.AP, [])
        d, p = self.go(g)
        self.assertEqual(p.returncode, 1)
        self.assertRegex(table(p), r"FAIL\s+system dialog on top after the 2 s grace: only one window shows")

    def test_no_overlay_on_other_step_fails(self):
        g = self.good()
        g[2] = (self.SETUP, [])
        d, p = self.go(g)
        self.assertRegex(table(p), r"FAIL\s+pairing on another setup step shows our overlay")

    def test_back_without_autopair_window_fails(self):
        g = self.good()
        g[0] = ("", ["remote back view=PAIRING"])
        d, p = self.go(g)
        self.assertRegex(table(p), r"FAIL\s+Back during pairing shows AutoPair's own result window")

    def test_user_mode_refuses_unfinished_setup(self):
        d = self.prep(self.good())
        e = dict(os.environ, FAKE_DIR=d + "/fake", CHROMA_LOGS=d + "/logs", ADB=os.path.join(HERE, "fake-adb-remote.sh"),
                 CHROMA_SERIAL="10.0.0.9:5555", REMOTE_CHECK_NAP="0.1", REMOTE_CHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"),
                 HOME=d, FAKE_SETUP_UNDONE="prism_setup_done")
        p = subprocess.run(["bash", SCRIPT, "stage3", "remote", "user"], env=e, capture_output=True, input=b"yes\n\n\n\n\n", timeout=60)
        self.assertEqual(p.returncode, 2)
        self.assertNotIn("force-stop", open(d + "/fake/calls.log").read())

    def test_needs_typed_yes(self):
        d, p = self.go(self.good(), stdin="no\n")
        self.assertEqual(p.returncode, 2)
        self.assertFalse(os.path.exists(d + "/fake/lock.log"), "no lock, no device access before the yes")
        self.assertFalse(os.path.exists(d + "/fake/calls.log"))


class ScriptText(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        s = open(SCRIPT).read()
        cls.block = s[s.index("# stage3 remote (remote pairing rewrite"):s.index("# stage3 hdmimenu (Prism HDMI menu")]
        cls.all = s

    def test_block_has_no_forbidden_command(self):
        for bad in ("KEYCODE_HOME", "KEYCODE_POWER", "removeBond", "createBond", "cancelBondProcess", "startDiscovery",
                    "bluetooth_manager enable", "bluetooth_manager disable", "settings put", "svc ", "ifconfig", "ip addr", "reboot"):
            self.assertNotIn(bad, self.block, bad)
        # AUTOPAIR_RESCAN is named only in comments
        for l in self.block.splitlines():
            if "AUTOPAIR_RESCAN" in l:
                self.assertTrue(l.lstrip().startswith("#"), l)

    def test_dispatcher_and_usage(self):
        self.assertIn('remote) stage3_remote "$3"; exit $? ;;', self.all)
        self.assertGreaterEqual(self.all.count("stage3 remote user"), 3)

    def test_trap_lock_and_livetv(self):
        self.assertIn("trap stage3_exit EXIT", self.block)
        self.assertIn("RESTORE_FN=rem_restore", self.block)
        self.assertIn('take remote-check', self.block)
        self.assertIn('release remote-check', self.block)
        self.assertIn("am start -n $PKG/.InputsHook --ei pick 7", self.block)

    def test_syntax(self):
        self.assertEqual(subprocess.run(["bash", "-n", SCRIPT]).returncode, 0)


if __name__ == "__main__":
    unittest.main()
