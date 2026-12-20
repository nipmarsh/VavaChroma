"""`tools/projector-check.sh stage3 hdmimenu read` and `stage3 hdmimenu cec` against a fake adb
(tools/tests/fake-adb-hdmimenu.sh, a model of the hooked LiveTV and Prism's HDMI menu, group A). Never touches a device.
Also `stage3 hdmimenu aspect` (plan Task 9: the Aspect ratio write through .ImageHook and the panel, with undo).
Run:  python3 -m unittest tools/tests/test_hdmimenu_check.py -v   (several minutes: run it in a Terminal tab)"""
import os
import re
import shutil
import subprocess
import tempfile
import unittest

from stage_proc import run_stage

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
SCRIPT = os.path.join(TOOLS, "projector-check.sh")
# never: Home, power, package-state changes, light / power / factory calls, any write but the CEC keys and the input key
FORBIDDEN = ("KEYCODE_HOME", "KEYCODE_POWER", "reboot", "setprop", "pm disable", "pm enable", "pm clear", "svc ",
             "LightHook", "PowerMenuHook", "SetCurrent", "powerOff", "factory", "ImageHook", "wifi")


def run(args=("stage3", "hdmimenu", "read"), env=None):
    d = tempfile.mkdtemp(prefix="hdmimenucheck-")
    e = dict(os.environ, FAKE_DIR=d + "/fake", CHROMA_LOGS=d + "/logs", ADB=os.path.join(HERE, "fake-adb-hdmimenu.sh"),
             CHROMA_SERIAL="10.0.0.9:5555", HDMIMENU_CHECK_NAP="0.05",
             HDMIMENU_CHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"), HOME=d, FAKE_DOOR_S="4")   # the door opens when the child does, not between the keys
    for k in ("REMOTE_CHECK_LOCK_HELD", "REMOTE_CHECK_LOCK"):
        e.pop(k, None)
    e.update(env or {})
    p = run_stage(["bash", SCRIPT, *args], e)          # own process group: nothing it starts outlives the test
    assert not p.leftovers, "processes left running after the stage ended: %s" % p.leftovers
    return d, p


def calls(d):
    return open(d + "/fake/calls.log").read()


def table(p):
    return p.stdout.replace("\r", "\n")


def status(p, name):
    """The result column of the table row whose name starts with NAME."""
    m = re.search(r"^(PASS|FAIL|INFO|SKIP|MANUAL)\s+%s" % re.escape(name), table(p), re.M)
    return m.group(1) if m else None


def fake(d, key):
    return open("%s/fake/%s" % (d, key)).read().strip()


class Common:
    """Checks every run must pass, whatever it found."""
    def assert_safe_end(self, d, p, lc="7", pick="7"):
        c = calls(d)
        for bad in FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        keys = [l for l in c.splitlines() if l.startswith("shell input keyevent")]
        for k in keys:
            self.assertRegex(k, r"^shell input keyevent (--longpress )?KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)$")
        last = [l for l in c.splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick " + pick + " --ez force true")
        self.assertEqual(fake(d, "top"), "livetv")
        self.assertEqual(fake(d, "g.general_last_channel"), lc)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])


class ReadRun(unittest.TestCase, Common):
    @classmethod
    def setUpClass(cls):
        cls.d, cls.p = run()

    def test_passes(self):
        self.assertEqual(self.p.returncode, 0, table(self.p)[-4000:] + self.p.stderr)
        self.assertIn("STAGE3 HDMIMENU READ PASS (0 FAIL", self.p.stdout)

    def test_safe_and_ends_on_livetv(self):
        self.assert_safe_end(self.d, self.p)
        self.assertNotIn("settings put", calls(self.d))         # read writes nothing (the input key is as found)
        self.assertNotIn("settings delete", calls(self.d))

    def test_every_review_ask_is_a_pass_row(self):
        for name in ("MENU in LiveTV opens Prism's HDMI menu", "LiveTV paused under the panel, not stopped",
                     "11 rows in VAVA's order for source 7", "CEC value = settings hdmi_control_keyevent",
                     "MENU with the panel open closes it", "closed panel does not reopen",
                     "OK on Image Mode opens Image Settings", "Back from Image Settings returns to the panel, focus on Image Mode",
                     "MENU inside Image Settings closes the whole panel",
                     "Back from light returns to the panel, focus kept", "Back from audio returns to the panel, focus kept",
                     "Back from keystone returns to the panel, focus kept", "Back from focus returns to the panel, focus kept",
                     "panel not drawn under light", "panel not drawn under audio",
                     "held MENU in LiveTV opens the panel once and it stays open",
                     "held MENU on the panel closes it and it does not reopen",
                     "cold MENU (light): panel shows at once", "cold MENU (light): panel not drawn under the light bar",
                     "cold MENU (light): Back shows the panel with tv=ok, focus kept",
                     "cold MENU (audio): panel not drawn under the audio bar",
                     "Back on the panel returns to LiveTV, never Prism Settings", "end: LiveTV on top on the input found",
                     "temperatures kept arriving", "keys sent: MENU, Up/Down, OK, Back only"):
            self.assertEqual(status(self.p, name), "PASS", name)
        self.assertEqual(status(self.p, "fallback: VAVA's QuickSetting"), "MANUAL")

    def test_cold_menu_stops_prism_and_picks_the_input_then_presses_menu_at_once(self):
        c = calls(self.d).splitlines()
        self.assertNotIn("shell am force-stop org.prism.projector", c)    # am kill keeps Prism's alarms (sleep timer)
        for i, l in enumerate(c):
            if l == "shell am kill org.prism.projector":
                self.assertEqual(c[i + 1], "shell pidof org.prism.projector")
                i += 1
                self.assertEqual(c[i + 1], "shell am start -n org.prism.projector/.InputsHook --ei pick 7 --ez force true")
                after = [x for x in c[i + 2:] if x.startswith("shell input keyevent")]
                self.assertEqual(after[0], "shell input keyevent KEYCODE_MENU")
                k = c.index(after[0], i)
                ok = next(j for j in range(k, len(c)) if c[j] == "shell input keyevent KEYCODE_DPAD_CENTER")
                self.assertNotIn("exec-out screencap -p", c[k:ok])      # no screencap in the race window (MENU..OK)
        self.assertEqual(sum(1 for l in c if l == "shell am kill org.prism.projector"), 2)

    def test_screencaps_and_dumps(self):
        out = re.search(r"logs in (\S+)\)", self.p.stdout).group(1)
        for n in ("before", "panel", "settings", "child-light", "child-audio", "child-keystone", "child-focus",
                  "cold-light-panel", "cold-light-child", "cold-audio-panel", "cold-audio-child"):
            self.assertGreater(os.path.getsize("%s/%s.png" % (out, n)), 1000, n)
        self.assertIn("uiautomator dump /sdcard/prism-hdmimenu.xml", calls(self.d))
        self.assertIn("rm -f /sdcard/prism-hdmimenu.xml", calls(self.d))

    def test_held_menu_is_a_long_press(self):
        self.assertEqual(calls(self.d).count("input keyevent --longpress KEYCODE_MENU"), 2)


class ReadFailures(unittest.TestCase, Common):
    def failed(self, env, row, rc=1):
        d, p = run(env=env)
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, rc, table(p)[-3000:])
        self.assertEqual(status(p, row), "FAIL", (row, table(p)[-3000:]))
        self.assert_safe_end(d, p, lc=env.get("FAKE_LC", "7") if env.get("FAKE_LC") != "null" else "null")
        return d, p

    def test_panel_drawn_under_the_bar_fails(self):
        self.failed({"FAKE_UNDER_BAR": "1"}, "cold MENU (light): panel not drawn under the light bar")

    def test_focus_lost_after_a_child_fails(self):
        self.failed({"FAKE_FOCUS_LOST": "1"}, "Back from light returns to the panel, focus kept")

    def test_back_opening_prism_settings_fails(self):
        self.failed({"FAKE_BACK_TO_SETTINGS": "1"}, "Back on the panel returns to LiveTV, never Prism Settings")

    def test_livetv_stopped_fails(self):
        self.failed({"FAKE_LIVETV_STOPPED": "1"}, "LiveTV paused under the panel, not stopped")

    def test_held_menu_reopening_fails(self):
        self.failed({"FAKE_HELD_REOPEN": "1"}, "held MENU on the panel closes it and it does not reopen")

    def test_menu_not_closing_fails(self):
        self.failed({"FAKE_MENU_NO_CLOSE": "1"}, "MENU with the panel open closes it")

    def test_no_panel_fails_and_ends_clean(self):
        d, p = self.failed({"FAKE_NO_PANEL": "1"}, "MENU in LiveTV opens Prism's HDMI menu")
        self.assertNotIn("force-stop", calls(d))                    # nothing else ran

    def test_hot_sensor_stops_at_once_and_restores(self):
        d, p = run(env={"FAKE_HOT_AT": "60"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 1)
        self.assertIn("STAGE3 HDMIMENU READ FAIL (stopped at once", p.stdout)
        self.assertIn("cw at 70 C", p.stdout)
        self.assert_safe_end(d, p)


class ReadSources(unittest.TestCase, Common):
    def test_av_shows_nine_rows_and_ends_on_av(self):
        d, p = run(env={"FAKE_LC": "2"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "9 rows in VAVA's order for source 2"), "PASS")
        self.assertIn("rows=IMAGE_MODE,LIGHT_MODE,AUDIO_MODE,THREE_D,THREE_D_SYNC,HDR,KEYSTONE,FOCUS,ASPECT", table(p))
        self.assert_safe_end(d, p, lc="2", pick="2")

    def test_unset_input_is_hdmi1_and_put_back_unset(self):
        d, p = run(env={"FAKE_LC": "null"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "panel source = general_last_channel"), "PASS")
        self.assertIn("settings delete global general_last_channel", calls(d))
        self.assert_safe_end(d, p, lc="null", pick="7")


class ColdRace(unittest.TestCase, Common):
    def test_door_opening_before_ok_is_info_not_fail(self):
        # TvConfig opens at once (fast device): the "not drawn under the bar" case can't be exercised; INFO, not a false FAIL
        d, p = run(env={"FAKE_DOOR_S": "0"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "cold MENU (light): panel not drawn under the light bar"), "INFO")
        self.assertIn("not exercised", table(p))
        self.assert_safe_end(d, p)


class Refusals(unittest.TestCase):
    def test_not_on_livetv_touches_nothing(self):
        d, p = run(env={"FAKE_START_TOP": "image"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 2)
        self.assertIn("ABORT: start this stage with an input playing in LiveTV", p.stdout)
        c = calls(d)
        for bad in ("input keyevent", "force-stop", "InputsHook", "settings put", "settings delete"):
            self.assertNotIn(bad, c, bad)
        self.assertFalse(os.path.exists(d + "/fake/lock.log"))

    def test_usage(self):
        d, p = run(args=("stage3", "hdmimenu", "nope"))      # no such stage
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 2)
        self.assertIn("usage:", p.stdout)


class Cec(unittest.TestCase, Common):
    def cec(self, env=None):
        d, p = run(args=("stage3", "hdmimenu", "cec"), env=env)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def test_flip_and_restore_from_unset(self):
        d, p = self.cec()
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "OK flips CEC: the three keys = 1"), "PASS")
        self.assertEqual(status(p, "OK again puts the switch back"), "PASS")
        self.assertEqual(status(p, "the three CEC keys equal the saved values"), "PASS")
        for k in ("hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled", "hdmi_control_auto_device_off_enabled"):
            self.assertEqual(fake(d, "g." + k), "null", k)          # unset again, as found
        self.assertNotIn("settings put", calls(d))
        self.assert_safe_end(d, p)
        # the only writes: the three CEC keys (through the panel, then deleted back to unset)
        writes = [l for l in calls(d).splitlines() if re.match(r"shell settings (put|delete)", l)]
        self.assertTrue(writes and all("hdmi_control_" in w for w in writes), writes)

    def test_flip_from_on(self):
        d, p = self.cec({"FAKE_CEC0": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "OK flips CEC: the three keys = 0"), "PASS")
        self.assertEqual(fake(d, "g.hdmi_control_keyevent"), "1")
        self.assertNotIn("settings delete", calls(d))

    def test_no_write_fails(self):
        d, p = self.cec({"FAKE_CEC_NO_WRITE": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "OK flips CEC"), "FAIL")
        self.assertEqual(status(p, "the three CEC keys equal the saved values"), "PASS")

    def test_restore_that_does_not_read_back_is_loud(self):
        d, p = self.cec({"FAKE_CEC_STUCK": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertIn("!!! NOT RESTORED: CEC keys differ from the saved values", p.stdout)
        self.assertIn("settings delete global hdmi_control_keyevent", p.stdout)
        self.assertEqual(status(p, "the three CEC keys equal the saved values"), "FAIL")

    def test_av_is_skipped(self):
        d, p = self.cec({"FAKE_LC": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "CEC Function switch"), "SKIP")
        self.assertNotIn("input keyevent", calls(d))
        self.assert_safe_end(d, p, lc="2", pick="2")

# the aspect stage: everything Common forbids except .ImageHook, which it uses for the reads, the hook write and the undo
ASPECT_FORBIDDEN = tuple(f for f in FORBIDDEN if f != "ImageHook")
HOOK = "shell am start -n org.prism.projector/.ImageHook "
KEY = "g_fusion_picture__pictrue_format"


class Aspect(unittest.TestCase):
    def aspect(self, env=None):
        e = {"HDMIMENU_CHECK_NO_CAMERA": "1"}
        e.update(env or {})
        d, p = run(args=("stage3", "hdmimenu", "aspect"), env=e)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def assert_safe_aspect_end(self, d, p, tv="10", g="10", lc="7", pick="7", key=KEY):
        c = calls(d)
        for bad in ASPECT_FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        for k in [l for l in c.splitlines() if l.startswith("shell input keyevent")]:
            self.assertRegex(k, r"^shell input keyevent KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)$")
        # hook requests: status, undo, or a write of the aspect key / an allowed value only
        for h in [l for l in c.splitlines() if l.startswith(HOOK)]:
            self.assertRegex(h[len(HOOK):], r"^(--ei org\.prism\.projector\.image\.start 2 --ez status true|--ez status true|"
                             r"--ez undo true|--es tv %s --ei value (10|8|3|1|9|7))$" % key)
        for w in [l for l in c.splitlines() if re.match(r"shell settings (put|delete)", l)]:
            self.assertIn("picture_format", w)
        last = [l for l in c.splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick " + pick + " --ez force true")
        self.assertEqual(fake(d, "top"), "livetv")
        self.assertEqual(fake(d, "tv.aspect"), tv)
        self.assertEqual(fake(d, "g.picture_format"), g)
        self.assertEqual(fake(d, "g.general_last_channel"), lc)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def test_happy_run(self):
        d, p = self.aspect()
        self.assertEqual(p.returncode, 0, table(p)[-4000:] + p.stderr)
        self.assertIn("STAGE3 HDMIMENU ASPECT PASS (0 FAIL", p.stdout)
        for name in ("start aspect read", "hook: TvConfig %s=8 written and read back" % KEY,
                     "hook: undo puts the aspect back", "Aspect ratio row choosable and reached",
                     "OK opens the Aspect ratio list, focus on the value read",
                     "OK writes TvConfig then picture_format = 8", "panel: undo puts the aspect back",
                     "Back from the list shows the panel", "aspect ratio equals the start",
                     "end: LiveTV on top on the input found", "keys sent: MENU, Up/Down, OK, Back only"):
            self.assertEqual(status(p, name), "PASS", name)
        self.assertEqual(status(p, "camera: the picture is narrower or wider"), "MANUAL")
        self.assert_safe_aspect_end(d, p)
        c = calls(d)
        self.assertNotIn("settings put", c)          # the undo put everything back: no direct restore needed
        self.assertNotIn("settings delete", c)
        hooks = [l[len(HOOK):] for l in c.splitlines() if l.startswith(HOOK)]
        self.assertEqual(hooks[:2], ["--ei org.prism.projector.image.start 2 --ez status true", "--es tv %s --ei value 8" % KEY])
        self.assertNotIn("force-stop", c)           # am kill keeps Prism's alarms (a sleep timer)
        cl = c.splitlines()
        i = cl.index("shell am kill org.prism.projector")
        self.assertEqual(cl[i + 1], "shell pidof org.prism.projector")
        self.assertTrue(cl[i + 2].startswith(HOOK))     # the start read comes on a fresh process, right after am kill
        self.assertEqual(status(p, "start picture_format is unset or equals TvConfig pictrue_format"), "PASS")
        self.assertIsNone(status(p, "fallback run"))
        log = open(d + "/fake/log").read()
        self.assertLess(log.index("write tv %s=8 result=ok read=8 (hdmi menu aspect)" % KEY),
                        log.index("write global picture_format=8 result=ok read=8 (hdmi menu aspect)"))

    def test_start_is_4_3_writes_16_9(self):
        d, p = self.aspect({"FAKE_ASPECT0": "8", "FAKE_PF0": "8"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: TvConfig %s=10 written and read back" % KEY), "PASS")
        self.assertEqual(status(p, "OK writes TvConfig then picture_format = 3"), "PASS")     # 4:3 -> Down -> Zoom 1
        self.assert_safe_aspect_end(d, p, tv="8", g="8")

    def test_auto_moves_up(self):
        d, p = self.aspect({"FAKE_ASPECT0": "7", "FAKE_PF0": "7"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "OK writes TvConfig then picture_format = 9"), "PASS")     # Auto is last: Up -> 14:9
        self.assertIn("shell input keyevent KEYCODE_DPAD_UP", calls(d))
        self.assert_safe_aspect_end(d, p, tv="7", g="7")

    def test_unset_global_is_deleted_back(self):
        d, p = self.aspect({"FAKE_PF0": "null"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assert_safe_aspect_end(d, p, g="null")

    def test_start_value_not_vavas_writes_nothing(self):
        d, p = self.aspect({"FAKE_ASPECT0": "2"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "start aspect is one of VAVA's six values"), "FAIL")
        c = calls(d)
        self.assertNotIn("--es tv", c)
        keys = [l for l in c.splitlines() if l.startswith("shell input keyevent")]
        self.assertEqual(keys, ["shell input keyevent KEYCODE_BACK"])     # only the end's Back out of the hook's panel
        self.assertNotIn("--ez undo true", c)
        self.assert_safe_aspect_end(d, p, tv="2")

    # review Important 1: HdmiBridge copies any Global picture_format into TvConfig pictrue_format, so the Global start
    # value must be unset or equal to TvConfig, else the undo / restore could put a non-VAVA value into TvConfig
    def assert_refused_global(self, d, p, tv, g):
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "start picture_format is unset or equals TvConfig pictrue_format"), "FAIL")
        c = calls(d)
        self.assertNotIn("--es tv", c)
        self.assertNotIn("--ez undo true", c)
        self.assertNotIn("settings put", c)
        self.assertNotIn("settings delete", c)
        keys = [l for l in c.splitlines() if l.startswith("shell input keyevent")]
        self.assertEqual(keys, ["shell input keyevent KEYCODE_BACK"])     # only the end's Back out of the hook's panel
        self.assert_safe_aspect_end(d, p, tv=tv, g=g)

    def test_global_zero_writes_nothing(self):
        d, p = self.aspect({"FAKE_PF0": "0"})
        self.assert_refused_global(d, p, tv="10", g="0")

    def test_global_differs_from_tvconfig_writes_nothing(self):
        d, p = self.aspect({"FAKE_ASPECT0": "10", "FAKE_PF0": "8"})
        self.assert_refused_global(d, p, tv="10", g="8")

    def test_prism_kept_by_a_service_is_info(self):
        d, p = self.aspect({"FAKE_PRISM_SERVICE": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "start read on a fresh Prism process"), "INFO")
        self.assertNotIn("force-stop", calls(d))
        self.assert_safe_aspect_end(d, p)

    def test_screen_mode_fallback_checks_pictrue_format(self):
        sm = "g_video__screen_mode"
        d, p = self.aspect({"HDMIMENU_ASPECT_KEY": sm})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: TvConfig %s=8 written and read back" % sm), "PASS")
        self.assertEqual(status(p, "fallback run: TvConfig pictrue_format (HdmiBridge's target) as found"), "PASS")
        self.assertEqual(fake(d, "tv.pf"), "10")
        self.assert_safe_aspect_end(d, p, key=sm)

    def test_old_build_row_dimmed_fails_and_restores(self):
        d, p = self.aspect({"FAKE_ASPECT_DIM": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "Aspect ratio row choosable and reached"), "FAIL")
        self.assertEqual(status(p, "aspect ratio equals the start"), "PASS")
        self.assert_safe_aspect_end(d, p)

    def test_failed_undo_is_repaired_by_a_hook_write_of_the_start(self):
        d, p = self.aspect({"FAKE_UNDO_FAIL": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "hook: undo puts the aspect back"), "FAIL")
        self.assertEqual(status(p, "aspect ratio equals the start"), "PASS")
        self.assertIn(HOOK + "--es tv %s --ei value 10" % KEY, calls(d))
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_aspect_end(d, p)

    def test_restore_that_does_not_read_back_is_loud(self):
        d, p = self.aspect({"FAKE_RESTORE_STUCK": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertIn("!!! NOT RESTORED: the aspect ratio differs from the start", p.stdout)
        self.assertIn("shell am start -n org.prism.projector/.ImageHook --es tv %s --ei value 10" % KEY, p.stdout)
        self.assertEqual(status(p, "aspect ratio equals the start"), "FAIL")

    def test_hot_sensor_stops_and_restores(self):
        d, p = self.aspect({"FAKE_HOT_AT": "45"})
        self.assertEqual(p.returncode, 1)
        self.assertIn("STAGE3 HDMIMENU ASPECT FAIL (stopped at once", p.stdout)
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_aspect_end(d, p)


if __name__ == "__main__":
    unittest.main()
