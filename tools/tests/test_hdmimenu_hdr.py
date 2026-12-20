"""`tools/projector-check.sh stage3 hdmimenu hdr` (plan Task 10: the HDR write through .ImageHook and the panel, with
undo and a live temperature watch) against the fake adb (tools/tests/fake-adb-hdmimenu.sh). Never touches a device.
Run from tools/tests (stage_proc import):  python3 -m unittest test_hdmimenu_hdr -v   (minutes: in a Terminal tab)"""
import os
import re
import shutil
import unittest

from test_hdmimenu_check import FORBIDDEN, SCRIPT, calls, fake, run, status, table

HOOK = "shell am start -n org.prism.projector/.ImageHook "
KEY = "g_video__vid_hdr"
HDR_FORBIDDEN = tuple(f for f in FORBIDDEN if f != "ImageHook")


class Hdr(unittest.TestCase):
    def hdr(self, env=None):
        e = {"HDMIMENU_CHECK_NO_CAMERA": "1", "FAKE_TS": "real"}     # log lines carry the real, increasing time
        e.update(env or {})
        d, p = run(args=("stage3", "hdmimenu", "hdr"), env=e)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def assert_safe_hdr_end(self, d, p, tv="0", g="0", lc="7", pick="7"):
        c = calls(d)
        for bad in HDR_FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        self.assertNotIn("force-stop", c)          # am kill keeps Prism's alarms (a sleep timer)
        for k in [l for l in c.splitlines() if l.startswith("shell input keyevent")]:
            self.assertRegex(k, r"^shell input keyevent KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)$")
        # hook requests: status, undo, or a write of the HDR key with 0 or 1 only
        for h in [l for l in c.splitlines() if l.startswith(HOOK)]:
            self.assertRegex(h[len(HOOK):], r"^(--ei org\.prism\.projector\.image\.start 2 --ez status true|--ez status true|"
                             r"--ez undo true|--es tv %s --ei value [01])$" % KEY)
        for w in [l for l in c.splitlines() if re.match(r"shell settings (put|delete)", l)]:
            self.assertIn("hdr_enabled", w)
        last = [l for l in c.splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick " + pick + " --ez force true")
        self.assertEqual(fake(d, "top"), "livetv")
        self.assertEqual(fake(d, "tv.hdr"), tv)
        self.assertEqual(fake(d, "g.hdr_enabled"), g)
        self.assertEqual(fake(d, "g.general_last_channel"), lc)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def assert_put_back_at_once(self, d, p):
        """Hot: exit 3, and the first ImageHook request after the HDR write is the undo, with no key in between."""
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("!!! HOT:", p.stdout)
        self.assertIn("STAGE3 HDMIMENU HDR FAIL (hot: HDR put back at once", p.stdout)
        self.assertIn("HDR is back to its saved value", p.stdout)
        self.assertNotIn("NOT RESTORED", p.stdout)
        cl = calls(d).splitlines()
        w = max(i for i, l in enumerate(cl) if l == HOOK + "--es tv %s --ei value 1" % KEY)
        nxt = [l for l in cl[w + 1:] if l.startswith(HOOK) or l.startswith("shell input keyevent")]
        self.assertEqual(nxt[0], HOOK + "--ez undo true", nxt[:3])
        rows = open(self.rows_file(p)).read()
        self.assertIn("FAIL\twhile HDR is changed: valid readings every 12 s, none at the limits", rows)
        self.assert_safe_hdr_end(d, p)

    def rows_file(self, p):
        m = re.search(r"logs in (\S+?)\)", p.stdout)
        return m.group(1) + "/rows.tsv"

    def test_happy_run(self):
        d, p = self.hdr()
        self.assertEqual(p.returncode, 0, table(p)[-4000:] + p.stderr)
        self.assertIn("STAGE3 HDMIMENU HDR PASS (0 FAIL", p.stdout)
        for name in ("start HDR read", "hook: before the HDR write, >= 3 temperature readings within 15 s",
                     "hook: TvConfig %s=1 written and read back" % KEY,
                     "hook: 120 s watch with HDR changed, >= 1 reading per 12 s, none at the limits",
                     "hook: undo puts HDR back", "HDR row choosable and reached",
                     "panel: before the HDR write, >= 3 temperature readings within 15 s",
                     "OK writes TvConfig then hdr_enabled = 1",
                     "panel: 60 s watch with HDR changed, >= 1 reading per 12 s",
                     "second OK puts the switch back: TvConfig then hdr_enabled = 0",
                     "panel: undo puts HDR back", "Back on the panel gives LiveTV", "HDR equals the start",
                     "HDR: temperatures kept arriving from the first HDR write to the end",
                     "HDR: no fan app warning", "no sensor at the absolute limits",
                     "end: LiveTV on top on the input found", "keys sent: MENU, Up/Down, OK, Back only"):
            self.assertEqual(status(p, name), "PASS", name)
        self.assertEqual(status(p, "camera: the picture is brighter or darker"), "MANUAL")
        self.assertEqual(status(p, "temperatures and fans before HDR"), "INFO")
        self.assertEqual(status(p, "temperatures and fans after HDR"), "INFO")
        self.assert_safe_hdr_end(d, p)
        c = calls(d)
        self.assertNotIn("settings put", c)          # the undo put everything back: no direct restore needed
        self.assertNotIn("settings delete", c)
        cl = c.splitlines()
        i = cl.index("shell am kill org.prism.projector")
        self.assertEqual(cl[i + 1], "shell pidof org.prism.projector")
        self.assertTrue(cl[i + 2].startswith(HOOK))
        hooks = [l[len(HOOK):] for l in cl if l.startswith(HOOK)]
        self.assertEqual(hooks[:2], ["--ei org.prism.projector.image.start 2 --ez status true", "--es tv %s --ei value 1" % KEY])
        # the watch reads settings while HDR is on (keeps adb and the readings going)
        w = cl.index(HOOK + "--es tv %s --ei value 1" % KEY)
        u = cl.index(HOOK + "--ez undo true")
        self.assertGreaterEqual(cl[w:u].count("shell settings get global hdr_enabled"), 20)
        # no screencap or screen dump while HDR is changed (hook part: the write to the undo; panel part: the
        # first OK to the panel's undo)
        undos = [i for i, l in enumerate(cl) if l == HOOK + "--ez undo true"]
        oks = [i for i, l in enumerate(cl[:undos[1]]) if l == "shell input keyevent KEYCODE_DPAD_CENTER"]
        for a, b in ((w, undos[0]), (oks[-2], undos[1])):
            seg = "\n".join(cl[a:b])
            self.assertNotIn("screencap", seg)
            self.assertNotIn("uiautomator", seg)
        log = open(d + "/fake/log").read()
        self.assertLess(log.index("write tv %s=1 result=ok read=1 (hdmi menu hdr)" % KEY),
                        log.index("write global hdr_enabled=1 result=ok read=1 (hdmi menu hdr)"))
        self.assertLess(log.index("write tv %s=0 result=ok read=0 (hdmi menu hdr)" % KEY),
                        log.index("write global hdr_enabled=0 result=ok read=0 (hdmi menu hdr)"))

    def test_start_on_writes_off(self):
        d, p = self.hdr({"FAKE_HDR0": "1", "FAKE_HDRG0": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: TvConfig %s=0 written and read back" % KEY), "PASS")
        self.assertEqual(status(p, "OK writes TvConfig then hdr_enabled = 0"), "PASS")
        self.assertEqual(status(p, "second OK puts the switch back: TvConfig then hdr_enabled = 1"), "PASS")
        self.assert_safe_hdr_end(d, p, tv="1", g="1")

    def test_unset_global_is_deleted_back(self):
        d, p = self.hdr({"FAKE_HDRG0": "null"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "HDR equals the start"), "PASS")
        self.assert_safe_hdr_end(d, p, g="null")

    def test_global_differs_is_info_and_put_back(self):
        d, p = self.hdr({"FAKE_HDRG0": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "start hdr_enabled differs from TvConfig HDR"), "INFO")
        self.assert_safe_hdr_end(d, p, g="1")

    def assert_nothing_written(self, d, p, tv, g):
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "start HDR is 0 or 1 and hdr_enabled unset, 0 or 1"), "FAIL")
        c = calls(d)
        self.assertNotIn("--es tv", c)
        self.assertNotIn("--ez undo true", c)
        self.assertNotIn("settings put", c)
        self.assertNotIn("settings delete", c)
        keys = [l for l in c.splitlines() if l.startswith("shell input keyevent")]
        self.assertEqual(keys, ["shell input keyevent KEYCODE_BACK"])     # only the end's Back out of the hook's panel
        self.assert_safe_hdr_end(d, p, tv=tv, g=g)

    def test_start_value_not_vavas_writes_nothing(self):
        d, p = self.hdr({"FAKE_HDR0": "2"})
        self.assert_nothing_written(d, p, tv="2", g="0")

    def test_global_not_vavas_writes_nothing(self):
        d, p = self.hdr({"FAKE_HDRG0": "5"})
        self.assert_nothing_written(d, p, tv="0", g="5")

    # the user's ask: a hot sensor puts HDR back at once (exit 3)
    def test_hot_sensor_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_HOT": "1"})            # the colour wheel reads 68 C (the limit) once HDR changed
        self.assert_put_back_at_once(d, p)
        self.assertIn("cw at 68 C (limit 68 C)", p.stdout)
        # it stopped during the hook part: the panel was never opened
        self.assertNotIn("shell input keyevent KEYCODE_MENU", calls(d))

    # the user's ask: a sensor rising mid-run (here the blue laser, from the 6th reading with HDR on)
    def test_sensor_rising_mid_run_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_RISE_AT": "6"})
        self.assert_put_back_at_once(d, p)
        self.assertIn("blue at 64 C (limit 64 C)", p.stdout)
        cl = calls(d).splitlines()
        w = cl.index(HOOK + "--es tv %s --ei value 1" % KEY)
        u = cl.index(HOOK + "--ez undo true")
        self.assertGreaterEqual(cl[w:u].count("shell settings get global hdr_enabled"), 3)   # it was watching first

    def test_sensor_rising_in_the_panel_part_puts_hdr_back_at_once(self):
        # the second HDR-changed episode (the panel's OK): its watch crosses the limit
        d, p = self.hdr({"FAKE_HDR_RISE_AT": "3", "FAKE_HDR_RISE_EPISODE": "2"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("blue at 64 C (limit 64 C)", p.stdout)
        self.assertIn("shell input keyevent KEYCODE_MENU", calls(d))
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_hdr_end(d, p)

    def test_rise_under_the_limit_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_RISE_AT": "4", "FAKE_HDR_RISE_TO": "50"})     # +5 C: over MAX_RISE (3), under 64
        self.assert_put_back_at_once(d, p)
        self.assertIn("blue rose from 45 to 50 (more than 3 since the reading before the HDR write)", p.stdout)

    # the coordinator's ruling: the 3 C rise counts from the reading just before each HDR write, not the stage start
    def test_rise_is_measured_from_the_reading_before_the_write(self):
        # blue warms 45 -> 47 before any write, then reads 50 with HDR changed: +3 from the write, +5 from the start
        d, p = self.hdr({"FAKE_BLUE_AT": "3:47", "FAKE_HDR_RISE_AT": "4", "FAKE_HDR_RISE_TO": "50"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:] + p.stdout[-2000:])
        self.assertEqual(status(p, "panel: undo puts HDR back"), "PASS")
        self.assert_safe_hdr_end(d, p)

    def test_rise_over_3_from_the_reading_before_the_write_puts_hdr_back(self):
        d, p = self.hdr({"FAKE_BLUE_AT": "3:47", "FAKE_HDR_RISE_AT": "4", "FAKE_HDR_RISE_TO": "51"})
        self.assert_put_back_at_once(d, p)
        self.assertIn("blue rose from 47 to 51 (more than 3 since the reading before the HDR write)", p.stdout)

    # review item 2: a reading counts only with all six sensors numeric and plausible
    def test_missing_sensor_while_changed_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_BAD": "?"})          # NtcGreenLaser1 missing from MonitorService's line
        self.assert_put_back_at_once(d, p)
        self.assertIn("a bad temperature reading while HDR is changed (cw:60,dmd:50,red:45,green:?,", p.stdout)
        self.assertNotIn("shell input keyevent KEYCODE_MENU", calls(d))

    def test_sensor_error_while_changed_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_BAD": "-99"})        # TemperatureReply's sensor error
        self.assert_put_back_at_once(d, p)
        self.assertIn("green:-99", p.stdout)

    def assert_no_hdr_write(self, d, p):
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "hook: before the HDR write"), "FAIL")
        c = calls(d)
        self.assertNotIn("--es tv", c)
        self.assertNotIn("settings put", c)
        self.assertNotIn("settings delete", c)
        self.assertNotIn("!!! HOT", p.stdout)
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_hdr_end(d, p)

    def test_bad_sensor_before_the_write_writes_nothing(self):
        d, p = self.hdr({"FAKE_BAD_SENSOR": "-99"})
        self.assert_no_hdr_write(d, p)
        self.assertIn("a bad reading (cw:60,dmd:50,red:45,green:-99,", table(p))
        self.assertEqual(status(p, "panel: before the HDR write"), "FAIL")

    def test_missing_sensor_before_the_write_writes_nothing(self):
        d, p = self.hdr({"FAKE_BAD_SENSOR": "?"})
        self.assert_no_hdr_write(d, p)

    # review item 4: the 15 s window, with real increasing logcat times
    def test_readings_spread_over_15_s_write_nothing(self):
        d, p = self.hdr({"FAKE_TEMP_TS_STEP": "8"})     # readings 8 s apart in logcat time: the last 3 span 16 s
        self.assert_no_hdr_write(d, p)
        self.assertRegex(table(p), r"\(last 3 within '1[6-9]\.\d' s\): nothing written")

    # review item 4: no reading for 12 s while HDR is changed
    def test_no_reading_for_12_s_while_changed_puts_hdr_back_at_once(self):
        # slower sleeps: the 120 s watch lasts 18 s of real time, longer than the 12 s gap
        d, p = self.hdr({"FAKE_HDR_NO_TEMP": "1", "HDMIMENU_CHECK_NAP": "0.15"})
        self.assert_put_back_at_once(d, p)
        self.assertRegex(p.stdout, r"no new temperature line for 1[3-9] s \(limit 12 s\)")

    # review item 3: a hard limit on how long HDR stays changed, from the write
    def test_hard_limit_on_hdr_changed_puts_hdr_back_at_once(self):
        d, p = self.hdr({"HDMIMENU_HDR_MAX_CHANGED_S": "2"})     # the knob can only lower the 150 s
        self.assert_put_back_at_once(d, p)
        self.assertIn("HDR changed for 2 s since the write (the hard limit)", p.stdout)

    # review item 1 and 4 (static): the start photo before the freshness check, nothing slow between it and the write
    def test_stage_order_photo_before_fresh_no_capture_while_changed(self):
        src = open(SCRIPT).read()
        body = src[src.index("stage3_hdmimenu_hdr() {"):src.index("stage3_hdmimenu_table() {")]
        self.assertLess(body.index("hm_photo hdr-start"), body.index("hm_hdr_fresh hook"))
        hook = body[body.index("hm_hdr_fresh hook"):body.index("hm_hook write-tv")]
        panel = body[body.index("hm_hdr_fresh panel"):body.index("hm_key KEYCODE_DPAD_CENTER")]
        for part in (hook, panel):
            for slow in ("hm_photo ", "hm_cap ", "hm_dump ", "hm_acts "):
                self.assertNotIn(slow, part)
        for a, b in (("hm_hook write-tv", "hm_hdr_now after-undo"), ("hm_hdr_fresh panel", "hm_hdr_now after-panel-undo")):
            changed = body[body.index(a):body.index(b)]
            for slow in ("hm_photo ", "hm_cap ", "hm_dump ", "hm_acts ", "hm_ui "):
                self.assertNotIn(slow, changed)
        self.assertEqual(src.count("HM_HDR_MAX_CHANGED_S=150"), 1)

    def test_fan_warning_puts_hdr_back_at_once(self):
        d, p = self.hdr({"FAKE_HDR_WARN": "1"})
        self.assert_put_back_at_once(d, p)
        self.assertIn("fan app warning (fans racing)", p.stdout)

    def test_watch_is_bounded_to_120_s(self):
        d, p = self.hdr({"HDMIMENU_HDR_WATCH_S": "900", "HDMIMENU_HDR_PANEL_WATCH_S": "500"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: 120 s watch with HDR changed"), "PASS")
        self.assertEqual(status(p, "panel: 120 s watch with HDR changed"), "PASS")

    def test_av_source(self):
        d, p = self.hdr({"FAKE_LC": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "OK writes TvConfig then hdr_enabled = 1"), "PASS")
        self.assert_safe_hdr_end(d, p, lc="2", pick="2")

    def test_old_build_row_dimmed_fails_and_restores(self):
        d, p = self.hdr({"FAKE_HDR_DIM": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "HDR row choosable and reached"), "FAIL")
        self.assertEqual(status(p, "HDR equals the start"), "PASS")
        self.assert_safe_hdr_end(d, p)

    def test_failed_undo_is_repaired_at_once_by_a_hook_write_of_the_start(self):
        d, p = self.hdr({"FAKE_HDR_UNDO_FAIL": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertEqual(status(p, "hook: undo puts HDR back"), "FAIL")
        self.assertEqual(status(p, "HDR equals the start"), "PASS")
        cl = calls(d).splitlines()
        u = cl.index(HOOK + "--ez undo true")
        menu = cl.index("shell input keyevent KEYCODE_MENU")
        # repaired before the panel part starts, not only at the end
        self.assertIn(HOOK + "--es tv %s --ei value 0" % KEY, cl[u:menu])
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_hdr_end(d, p)

    def test_restore_that_does_not_read_back_is_loud_and_stops(self):
        d, p = self.hdr({"FAKE_HDR_STUCK": "1"})
        self.assertEqual(p.returncode, 1)
        self.assertIn("!!! NOT RESTORED: HDR differs from the start", p.stdout)
        self.assertIn("shell am start -n org.prism.projector/.ImageHook --es tv %s --ei value 0" % KEY, p.stdout)
        self.assertIn("HDR could not be put back after the hook's undo", p.stdout)
        self.assertIn("!!! RESTORE NOT VERIFIED", p.stdout)
        self.assertNotIn("shell input keyevent KEYCODE_MENU", calls(d))    # never goes on with HDR left changed
        self.assertEqual(fake(d, "top"), "livetv")
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def test_general_hot_sensor_before_any_write_writes_nothing(self):
        d, p = self.hdr({"FAKE_HOT_AT": "8"})
        self.assertEqual(p.returncode, 1)
        self.assertNotIn("--es tv", calls(d))
        self.assertNotIn("NOT RESTORED", p.stdout)


if __name__ == "__main__":
    unittest.main()
