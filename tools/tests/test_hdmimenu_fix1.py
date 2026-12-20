"""Task 8 fix round 1 (review .superpowers/sdd/night-1217/hdmimenu-task8-review.md): `stage3 hdmimenu read|cec`
against tools/tests/fake-adb-hdmimenu-fix1.sh (a wrapper over fake-adb-hdmimenu.sh). Never touches a device.
Run:  python3 -m unittest tools/tests/test_hdmimenu_fix1.py -v   (a few minutes: run it in a Terminal tab)"""
import os
import re
import shutil
import signal
import subprocess
import tempfile
import time
import unittest

from stage_proc import run_stage

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(os.path.dirname(HERE), "projector-check.sh")
CEC_KEYS = ("hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled", "hdmi_control_auto_device_off_enabled")


def env_for(d, extra):
    e = dict(os.environ, FAKE_DIR=d + "/fake", CHROMA_LOGS=d + "/logs", ADB=os.path.join(HERE, "fake-adb-hdmimenu-fix1.sh"),
             CHROMA_SERIAL="10.0.0.9:5555", HDMIMENU_CHECK_NAP="0.05", HDMIMENU_CHECK_NO_CAMERA="1",
             HDMIMENU_CHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"), HOME=d, FAKE_DOOR_S="4")
    for k in ("REMOTE_CHECK_LOCK_HELD", "REMOTE_CHECK_LOCK"):
        e.pop(k, None)
    e.update(extra or {})
    return e


def run(stage="read", env=None):
    d = tempfile.mkdtemp(prefix="hdmimenufix1-")
    p = run_stage(["bash", SCRIPT, "stage3", "hdmimenu", stage], env_for(d, env))   # own process group, killed after
    assert not p.leftovers, "processes left running after the stage ended: %s" % p.leftovers
    p.stdout = p.stdout.replace("\r", "\n")
    return d, p


def rd(d, n):
    with open("%s/fake/%s" % (d, n)) as f:
        return f.read()


def status(p, name):
    m = re.search(r"^(PASS|FAIL|INFO|SKIP|MANUAL)\s+%s" % re.escape(name), p.stdout, re.M)
    return m.group(1) if m else None


def prism_writes(d):
    return [l for l in rd(d, "log").splitlines() if "Prism" in l and "write global" in l]


class Base(unittest.TestCase):
    def go(self, stage="read", env=None):
        d, p = run(stage, env)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def assert_lock_released(self, d):
        self.assertEqual([l for l in rd(d, "lock.log").split("\n") if l], ["take hdmimenu-check", "release hdmimenu-check"])

    def assert_cec_as_found(self, d, v="null"):
        for k in CEC_KEYS:
            self.assertEqual(rd(d, "g." + k).strip(), v, k)


class EndRestore(Base):
    """Important 1: an interrupt during the end restore must not skip it nor report it done."""
    def test_term_during_the_end_restore(self):
        d = tempfile.mkdtemp(prefix="hdmimenufix1-")
        self.addCleanup(shutil.rmtree, d, True)
        def term(proc):
            t = time.time()
            while time.time() - t < 120:
                if os.path.exists(d + "/fake/calls.log") and "InputsHook --ei pick" in rd(d, "calls.log"):
                    break
                time.sleep(0.1)
            time.sleep(0.5)
            proc.send_signal(signal.SIGTERM)
        p = run_stage(["bash", SCRIPT, "stage3", "hdmimenu", "cec"], env_for(d, {"FAKE_LC": "null", "FAKE_SLOW_PICK": "3"}),
                      timeout=120, on_start=term)
        out = p.stdout + p.stderr
        self.assertEqual(p.leftovers, [], out[-2000:])
        self.assert_lock_released(d)
        self.assertEqual(rd(d, "g.general_last_channel").strip(), "null", out[-2000:])     # put back unset
        self.assert_cec_as_found(d)

    def test_script_ignores_int_term_in_the_cleanup_and_marks_it_done_at_its_end(self):
        s = open(SCRIPT).read()
        f = s[s.index("hm_cleanup() {"):]
        f = f[:f.index("\n}\n")]
        self.assertIn("trap '' INT TERM", f)
        self.assertLess(f.index("bash \"$HM_LOCK\" release"), f.rindex("HM_CLEANED=1"))

    def test_trap_before_the_lock(self):
        s = open(SCRIPT).read()
        f = s[s.index("hm_begin() {"):]
        f = f[:f.index("\n}\n")]
        self.assertLess(f.index("trap stage3_exit EXIT"), f.index("take hdmimenu-check"))


class ReadWritesNothing(Base):
    """Important 2: the read stage saves and restores the CEC keys, presses OK only on a checked focus, fails on writes."""
    def test_cold_focus_elsewhere_never_toggles_cec(self):
        d, p = self.go(env={"FAKE_COLD_FOCUS": "2"})        # cold panel with the focus on Audio: a counted Down hits CEC
        self.assertEqual(prism_writes(d), [], p.stdout[-3000:])
        self.assert_cec_as_found(d)

    def test_settings_back_focus_elsewhere_sends_no_ok(self):
        d, p = self.go(env={"FAKE_SETTINGS_BACK_FOCUS": "6"})   # Back from Image Settings: focus on CEC Function
        self.assertEqual(status(p, "Back from Image Settings returns to the panel, focus on Image Mode"), "FAIL")
        self.assertEqual(prism_writes(d), [], p.stdout[-3000:])
        self.assert_cec_as_found(d)

    def test_read_saves_the_cec_keys(self):
        d, p = self.go()
        out = re.search(r"logs in (\S+)\)", p.stdout).group(1)
        self.assertTrue(os.path.exists(out + "/cec-saved.txt"))

    def test_a_write_line_fails_the_read_stage(self):
        d, p = self.go(env={"FAKE_READ_WRITE": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "read stage wrote no setting (no Prism 'write global' line)"), "FAIL")

    def test_clean_read_has_the_no_write_row(self):
        d, p = self.go()
        self.assertEqual(p.returncode, 0, p.stdout[-3000:])
        self.assertEqual(status(p, "read stage wrote no setting (no Prism 'write global' line)"), "PASS")


class AdbDrop(Base):
    """Important 3: the end restore reconnects adb first."""
    def test_drop_after_the_flip_reconnects_and_restores(self):
        d, p = self.go("cec", {"FAKE_ADB_DROP_ON": "KEYCODE_DPAD_CENTER"})
        self.assertIn("connect", [l.split(" ")[0] for l in rd(d, "calls.log").splitlines()])
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_cec_as_found(d)
        self.assert_lock_released(d)

    def test_projector_gone_is_loud_with_the_commands_and_releases_the_lock(self):
        d, p = self.go("cec", {"FAKE_ADB_DROP_ON": "KEYCODE_DPAD_CENTER", "FAKE_ADB_STAY_DOWN": "1"})
        self.assertIn("NOT RESTORED: the projector is not reachable over adb", p.stdout)
        self.assertIn("settings delete global hdmi_control_keyevent", p.stdout)
        self.assert_lock_released(d)


class SavedCecChecked(Base):
    """Important 4: each saved CEC value is null, 0 or 1 before the first OK, else the flip is skipped."""
    def test_odd_value_skips_the_flip(self):
        for v in ("2", "abc"):
            d, p = self.go("cec", {"FAKE_CEC0": v})
            self.assertEqual(status(p, "OK flips CEC"), "SKIP", (v, p.stdout[-3000:]))
            c = rd(d, "calls.log")
            self.assertNotIn("KEYCODE_DPAD_CENTER", c, v)
            self.assertNotIn("settings put", c, v)
            self.assertNotIn("settings delete global hdmi_control", c, v)
            self.assert_cec_as_found(d, v)


class Cold(Base):
    """Minors: am kill instead of force-stop; the screencap after OK, not between MENU and OK."""
    def test_am_kill_not_force_stop(self):
        d, p = self.go()
        c = rd(d, "calls.log")
        self.assertNotIn("force-stop", c)
        self.assertEqual(c.count("shell am kill org.prism.projector"), 2)
        self.assertEqual(status(p, "cold MENU (light): panel not drawn under the light bar"), "PASS", p.stdout[-3000:])

    def test_no_screencap_between_cold_menu_and_ok(self):
        d, p = self.go()
        c = rd(d, "calls.log").splitlines()
        kills = [i for i, l in enumerate(c) if l == "shell am kill org.prism.projector"]
        self.assertEqual(len(kills), 2)
        for k in kills:
            m = next(i for i in range(k, len(c)) if c[i] == "shell input keyevent KEYCODE_MENU")
            ok = next(i for i in range(m, len(c)) if c[i] == "shell input keyevent KEYCODE_DPAD_CENTER")
            self.assertFalse([l for l in c[m:ok] if "screencap" in l], c[m:ok])
        out = re.search(r"logs in (\S+)\)", p.stdout).group(1)
        for tag in ("light", "audio"):
            self.assertTrue(os.path.getsize("%s/cold-%s-panel.png" % (out, tag)) > 1000)

    def test_prism_kept_alive_is_not_exercised(self):
        d, p = self.go(env={"FAKE_PRISM_SERVICE": "1"})
        self.assertEqual(p.returncode, 0, p.stdout[-3000:])
        self.assertEqual(status(p, "cold MENU (light): panel shows at once"), "INFO")
        self.assertIn("still running", p.stdout)


class Title(Base):
    """Minor: the spec's title check (input name, the CEC device name under it)."""
    ROW = "panel title: the input name, the CEC device name under it"

    def test_input_and_cec_name(self):
        d, p = self.go(env={"FAKE_CEC_NAME": "Salon"})
        self.assertEqual(status(p, self.ROW), "PASS", p.stdout[-3000:])
        self.assertRegex(p.stdout, r"HDMI1.*Salon")

    def test_input_only(self):
        d, p = self.go()
        self.assertEqual(status(p, self.ROW), "PASS", p.stdout[-3000:])

    def test_wrong_input_name_fails(self):
        d, p = self.go(env={"FAKE_TITLE": "HDMI2"})
        self.assertEqual(status(p, self.ROW), "FAIL")

    def test_av(self):
        d, p = self.go(env={"FAKE_LC": "2"})
        self.assertEqual(status(p, self.ROW), "PASS", p.stdout[-3000:])
        self.assertIn("AV", p.stdout)


class NeverHangs(unittest.TestCase):
    """A stage never hangs: adb stuck mid-run (every call blocks) -> the stage stops within its bounds, says what
    to run by hand, releases the lock and leaves no process behind (its logcat capture included)."""
    def run_hung(self, stage, on):
        d = tempfile.mkdtemp(prefix="hdmimenufix1-")
        self.addCleanup(shutil.rmtree, d, True)
        t = time.time()
        p = run_stage(["bash", SCRIPT, "stage3", "hdmimenu", stage], env_for(d, {"FAKE_ADB_HANG_ON": on}), timeout=360)
        took = time.time() - t
        out = (p.stdout + p.stderr).replace("\r", "\n")
        self.assertLess(took, 300, out[-2000:])            # 30 s for the stuck call, then the end restore's bound
        self.assertEqual(p.leftovers, [], out[-2000:])
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("adb shell did not answer within 30 s", out)
        self.assertIn("NOT RESTORED", out)
        log = rd(d, "lock.log") if os.path.exists(d + "/fake/lock.log") else ""
        self.assertIn("release hdmimenu-check", log, out[-2000:])
        return out

    def test_read_with_adb_stuck_after_menu(self):
        self.run_hung("read", "KEYCODE_MENU")

    def test_cec_with_adb_stuck_after_the_first_ok(self):
        out = self.run_hung("cec", "KEYCODE_DPAD_CENTER")
        self.assertIn("settings", out)                     # the commands to put the CEC keys back by hand


if __name__ == "__main__":
    unittest.main()
