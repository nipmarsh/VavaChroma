"""`tools/projector-check.sh stage3 hdmimenu edid` (plan Task 11: HDMI 2.0, the EDID version, through .ImageHook and the
panel, with the source's re-handshake, undo, and the lost-input path) against the fake adb
(tools/tests/fake-adb-hdmimenu.sh). Never touches a device.
Run from tools/tests (stage_proc import):  python3 -m unittest test_hdmimenu_edid -v   (minutes: in a Terminal tab)"""
import os
import re
import shutil
import unittest

from test_hdmimenu_check import FORBIDDEN, calls, fake, run, status, table

HOOK = "shell am start -n org.prism.projector/.ImageHook "
KEY = "g_fusion_picture__hdmi_edid_version"
GKEY = "tv_input_hdmi_edid_version"
RETUNE = "shell am start -n org.prism.projector/.InputsActivity --ei showSourceId "
EDID_FORBIDDEN = tuple(f for f in FORBIDDEN if f != "ImageHook")
HS = "the input comes back within 15 s (dumpsys tv_input state 0)"
FMT = "the signal format back at the start value equals edid-before"


class Edid(unittest.TestCase):
    def edid(self, env=None, source=True):
        e = {"HDMIMENU_CHECK_NO_CAMERA": "1", "FAKE_TS": "real"}
        if source:
            e["HDMIMENU_EDID_4K_SOURCE"] = "1"
        e.update(env or {})
        d, p = run(args=("stage3", "hdmimenu", "edid"), env=e)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def rows(self, p):
        m = re.search(r"logs in (\S+?)\)", p.stdout)
        return open(m.group(1) + "/rows.tsv").read()

    def assert_safe_edid_end(self, d, p, tv="0", g="0", lc="7", pick="7"):
        c = calls(d)
        for bad in EDID_FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        self.assertNotIn("force-stop", c)
        for k in [l for l in c.splitlines() if l.startswith("shell input keyevent")]:
            self.assertRegex(k, r"^shell input keyevent KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)$")
        for h in [l for l in c.splitlines() if l.startswith(HOOK)]:
            self.assertRegex(h[len(HOOK):], r"^(--ei org\.prism\.projector\.image\.start 2 --ez status true|--ez status true|"
                             r"--ez undo true|--es tv %s --ei value [01])$" % KEY)
        for w in [l for l in c.splitlines() if re.match(r"shell settings (put|delete)", l)]:
            self.assertIn(GKEY, w)
        for r in [l for l in c.splitlines() if l.startswith(RETUNE)]:
            self.assertEqual(r, RETUNE + pick)
        last = [l for l in c.splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick " + pick + " --ez force true")
        self.assertEqual(fake(d, "top"), "livetv")
        self.assertEqual(fake(d, "tv.edid"), tv)
        self.assertEqual(fake(d, "g." + GKEY), g)
        self.assertEqual(fake(d, "hs.state"), "0")            # the input is connected at the end
        self.assertEqual(fake(d, "g.general_last_channel"), lc)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def assert_nothing_written(self, d):
        c = calls(d)
        self.assertNotIn("--es tv", c)
        self.assertNotIn("settings put", c)
        self.assertNotIn("settings delete", c)
        self.assertNotIn("KEYCODE_DPAD_CENTER", c)
        self.assertNotIn(RETUNE, c)
        log = open(d + "/fake/log").read()
        self.assertNotIn("write tv %s=" % KEY, log)
        self.assertNotIn("write global %s=" % GKEY, log)
        self.assertFalse(os.path.exists(d + "/fake/edid.log"))      # the EDID never changed

    def test_happy_run(self):
        d, p = self.edid()
        self.assertEqual(p.returncode, 0, table(p)[-4000:] + p.stderr)
        self.assertIn("STAGE3 HDMIMENU EDID PASS (0 FAIL", p.stdout)
        for name in ("start EDID read", "hook: TvConfig %s=1 written and read back" % KEY,
                     "hook: after the write 0 -> 1: " + HS, "hook: undo puts the EDID back",
                     "hook-undo: back to the start value: " + HS, "hook-undo: " + FMT,
                     "HDMI 2.0 row choosable and reached",
                     "OK writes TvConfig then %s = 1" % GKEY, "panel: after OK 0 -> 1: " + HS,
                     "panel still on top after the re-handshake",
                     "second OK puts the switch back: TvConfig then %s = 0" % GKEY,
                     "panel-back: back to the start value: " + HS, "panel-back: " + FMT,
                     "panel: undo puts the EDID back", "Back on the panel gives LiveTV",
                     "EDID equals the start, the input connected",
                     "end: LiveTV on top on the input found", "keys sent: MENU, Up/Down, OK, Back only"):
            self.assertEqual(status(p, name), "PASS", name)
        self.assertEqual(status(p, "camera: the picture after the EDID change"), "MANUAL")
        self.assertEqual(status(p, "edid-before: the signal format"), "INFO")
        self.assertIn("1920x1080 @ 60Hz", table(p))
        self.assertIn("3840x2160 @ 60Hz", table(p))           # edid-after
        self.assert_safe_edid_end(d, p)
        c = calls(d)
        self.assertNotIn("settings put", c)          # the undo put everything back: no direct restore needed
        self.assertNotIn("settings delete", c)
        self.assertNotIn(RETUNE, c)                  # the input came back by itself: no re-tune
        cl = c.splitlines()
        # read only first: the Global, am kill, the status, dumpsys tv_input, all before the first write
        w = cl.index(HOOK + "--es tv %s --ei value 1" % KEY)
        head = cl[:w]
        self.assertIn("shell settings get global " + GKEY, head)
        self.assertIn("shell am kill org.prism.projector", head)
        self.assertIn(HOOK + "--ei org.prism.projector.image.start 2 --ez status true", head)
        self.assertIn("shell dumpsys tv_input", head)
        self.assertIn("logcat -d -v threadtime", c)  # the log before the stage cleared it (edid-before's format)
        hooks = [l[len(HOOK):] for l in cl if l.startswith(HOOK)]
        self.assertEqual(hooks[:2], ["--ei org.prism.projector.image.start 2 --ez status true", "--es tv %s --ei value 1" % KEY])
        # the handshake is waited for after the write, before the undo
        u = cl.index(HOOK + "--ez undo true")
        self.assertGreaterEqual(cl[w:u].count("shell dumpsys tv_input"), 2)
        log = open(d + "/fake/log").read()
        self.assertLess(log.index("write tv %s=1 result=ok read=1 (hdmi menu edid)" % KEY),
                        log.index("write global %s=1 result=ok read=1 (hdmi menu edid)" % GKEY))
        self.assertLess(log.index("write tv %s=0 result=ok read=0 (hdmi menu edid)" % KEY),
                        log.index("write global %s=0 result=ok read=0 (hdmi menu edid)" % GKEY))
        edl = open(d + "/fake/edid.log").read().splitlines()
        self.assertEqual(edl, ["edid 0 -> 1", "edid 1 -> 0", "edid 0 -> 1", "edid 1 -> 0"])

    def test_start_on_writes_off(self):
        d, p = self.edid({"FAKE_EDID0": "1", "FAKE_EDIDG0": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: TvConfig %s=0 written and read back" % KEY), "PASS")
        self.assertEqual(status(p, "OK writes TvConfig then %s = 0" % GKEY), "PASS")
        self.assertEqual(status(p, "hook-undo: " + FMT), "PASS")
        self.assert_safe_edid_end(d, p, tv="1", g="1")

    def test_unset_global_is_deleted_back(self):
        d, p = self.edid({"FAKE_EDIDG0": "null"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "EDID equals the start, the input connected"), "PASS")
        self.assert_safe_edid_end(d, p, g="null")

    # the user's ask: no 4K source declared (the default) -> SKIP, nothing touched
    def test_no_4k_source_declared_skips_without_touching(self):
        d, p = self.edid(source=False)
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("STAGE3 HDMIMENU EDID SKIP (no 4K source declared; nothing written)", p.stdout)
        self.assertIn("HDMIMENU_EDID_4K_SOURCE=1", p.stdout)
        self.assertFalse(os.path.exists(d + "/fake/calls.log"))     # not one adb call
        self.assertFalse(os.path.exists(d + "/fake/lock.log"))

    # the task's case: the handshake does not come back -> undo, lc as found, re-tune, loud FAIL
    def test_handshake_not_coming_back(self):
        d, p = self.edid({"FAKE_EDID_LOST": "1"})
        self.assertEqual(p.returncode, 1, p.stdout[-3000:])
        self.assertIn("!!! EDID: hook write 0 -> 1: the input did not come back within 30 s", p.stdout)
        self.assertIn("!!! EDID: back to its saved value", p.stdout)
        self.assertIn("STAGE3 HDMIMENU EDID FAIL (input lost after an EDID change", p.stdout)
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assertIn("FAIL\tthe input comes back within 30 s after every EDID change", self.rows(p))
        cl = calls(d).splitlines()
        w = cl.index(HOOK + "--es tv %s --ei value 1" % KEY)
        # it waited (about 30 reads), then the next request is the undo, before any key and before the re-tune
        # (status reads are allowed: the restore reads the state before it undoes)
        nxt = [l for l in cl[w + 1:] if (l.startswith(HOOK) and l != HOOK + "--ez status true")
               or l.startswith("shell input keyevent") or l.startswith(RETUNE)]
        self.assertEqual(nxt[0], HOOK + "--ez undo true", nxt[:3])
        self.assertGreaterEqual(cl[w:].index(HOOK + "--ez undo true"), 30)
        r = cl.index(RETUNE + "7")
        self.assertLess(cl.index(HOOK + "--ez undo true"), r)
        self.assertIn("retune 7 edid=0", open(d + "/fake/edid.log").read())     # re-tuned with the EDID as found
        # the panel was never opened
        self.assertNotIn("shell input keyevent KEYCODE_MENU", calls(d))
        self.assert_safe_edid_end(d, p)

    def test_handshake_lost_in_the_panel_part(self):
        d, p = self.edid({"FAKE_EDID_LOST": "1", "FAKE_EDID_LOST_AT": "3"})     # the 3rd change is the panel's OK
        self.assertEqual(p.returncode, 1, p.stdout[-3000:])
        self.assertIn("!!! EDID: panel OK 0 -> 1: the input did not come back within 30 s", p.stdout)
        self.assertIn("shell input keyevent KEYCODE_MENU", calls(d))
        self.assertIn(RETUNE + "7", calls(d))
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_edid_end(d, p)

    def test_lost_input_with_another_lc_is_retuned_to_it(self):
        d, p = self.edid({"FAKE_EDID_LOST": "1", "FAKE_LC": "6"})
        self.assertEqual(p.returncode, 1, p.stdout[-3000:])
        self.assertIn(RETUNE + "6", calls(d))
        self.assert_safe_edid_end(d, p, lc="6", pick="6")

    # the task's case: the format after the undo differs from edid-before -> FAIL, loud
    def test_format_after_undo_differs_is_loud_fail(self):
        d, p = self.edid({"FAKE_EDID_FMT_BACK": "1920x1080 @ 50Hz"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "hook-undo: " + FMT), "FAIL")
        self.assertIn("!!! EDID: hook-undo: the signal format back at the start value ('1920x1080 @ 50Hz') is not edid-before ('1920x1080 @ 60Hz')", p.stdout)
        self.assertIn("1920x1080 @ 50Hz", table(p))
        self.assert_safe_edid_end(d, p)

    # fix round 1, Important 1: LiveTV logs the format a few reads after the handshake; the bar must not leak into it
    def test_format_logged_late_passes(self):
        d, p = self.edid({"FAKE_EDID_FMT_LATE": "3"})
        self.assertEqual(p.returncode, 0, table(p)[-4000:])
        for name in ("hook-undo: " + FMT, "panel-back: " + FMT):
            self.assertEqual(status(p, name), "PASS", name)
        m = re.search(r"^INFO\s+edid-after: the signal format with EDID 1\s+(.*)$", table(p), re.M)
        self.assertEqual(m.group(1).strip(), "3840x2160 @ 60Hz")
        self.assertNotIn("\x1b", open(re.search(r"logs in (\S+?)\)", p.stdout).group(1) + "/edid-after.txt").read())
        self.assertNotIn(RETUNE, calls(d))           # the format after the last change is edid-before's
        self.assert_safe_edid_end(d, p)

    # fix round 1, Important 2: state 0 but no picture after the EDID is back: the restore re-tunes once
    def test_state_0_without_picture_is_retuned(self):
        d, p = self.edid({"FAKE_EDID_NOPIC": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-4000:])
        self.assertEqual(status(p, "hook-undo: " + FMT), "FAIL")
        self.assertIn("!!! EDID: hook-undo:", p.stdout)
        cl = calls(d).splitlines()
        rt = [i for i, l in enumerate(cl) if l.startswith(RETUNE)]
        self.assertEqual(len(rt), 1, rt)
        self.assertEqual(cl[rt[0]], RETUNE + "7")
        last_undo = max(i for i, l in enumerate(cl) if l == HOOK + "--ez undo true")
        self.assertLess(last_undo, rt[0])            # the end restore, after the put-back
        self.assertEqual(fake(d, "nopic"), "0")      # the picture is back
        self.assertEqual(status(p, "EDID equals the start, the input connected"), "PASS")
        self.assertIn("retuned=1", table(p))
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_edid_end(d, p)

    # re-review Minor 2: a write line "failed: read back" may still have changed the EDID: the end restore re-tunes
    def test_readback_failure_still_retunes(self):
        d, p = self.edid({"FAKE_EDID_READBACK_FAIL": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-4000:])
        self.assertEqual(status(p, "hook: TvConfig %s=1 written and read back" % KEY), "FAIL")
        cl = calls(d).splitlines()
        w = cl.index(HOOK + "--es tv %s --ei value 1" % KEY)
        rt = [i for i, l in enumerate(cl) if l.startswith(RETUNE)]
        self.assertEqual(len(rt), 1, rt)
        self.assertGreaterEqual(cl[w:rt[0]].count("shell dumpsys tv_input"), 3)     # it waited for the handshake
        last_undo = max(i for i, l in enumerate(cl) if l == HOOK + "--ez undo true")
        self.assertLess(last_undo, rt[0])
        self.assertEqual(fake(d, "nopic"), "0")      # the re-tune brought the picture back
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_edid_end(d, p)

    def test_no_format_line_is_manual(self):
        d, p = self.edid({"FAKE_EDID_NO_FMT": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook-undo: " + FMT), "MANUAL")
        self.assertEqual(status(p, "edid-before: the signal format"), "INFO")
        # no format proves the picture: the end restore re-tunes once (fix round 1, Important 2)
        self.assertEqual([l for l in calls(d).splitlines() if l.startswith(RETUNE)], [RETUNE + "7"])
        self.assert_safe_edid_end(d, p)

    # the task's case: AV source -> the row is hidden, nothing written
    def test_av_row_hidden_nothing_written(self):
        d, p = self.edid({"FAKE_LC": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "AV: the HDMI 2.0 row is hidden"), "PASS")
        self.assertEqual(status(p, "HDMI 2.0 (EDID) write"), "SKIP")
        self.assert_nothing_written(d)
        self.assertNotIn(HOOK, calls(d))
        self.assert_safe_edid_end(d, p, lc="2", pick="2")

    # the task's case: an invalid start value -> nothing written
    def test_invalid_start_value_writes_nothing(self):
        d, p = self.edid({"FAKE_EDID0": "2", "FAKE_EDIDG0": "null"})     # MediaTek's auto, not VAVA's switch
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "start EDID is 0 or 1"), "FAIL")
        self.assert_nothing_written(d)
        self.assertNotIn("--ez undo true", calls(d))
        self.assert_safe_edid_end(d, p, tv="2", g="null")

    def test_global_differs_from_tvconfig_writes_nothing(self):
        d, p = self.edid({"FAKE_EDID0": "0", "FAKE_EDIDG0": "1"})        # HdmiBridge would copy 1 into TvConfig
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "start %s is unset or equals TvConfig" % GKEY), "FAIL")
        self.assert_nothing_written(d)
        self.assert_safe_edid_end(d, p, tv="0", g="1")

    def test_no_signal_at_start_skips(self):
        d, p = self.edid({"FAKE_EDID_STATE0": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "HDMI 2.0 (EDID) write"), "SKIP")
        self.assert_nothing_written(d)

    def test_undo_fail_is_put_back_by_the_restore(self):
        d, p = self.edid({"FAKE_EDID_UNDO_FAIL": "1"})
        self.assertEqual(p.returncode, 1, p.stdout[-3000:])
        self.assertEqual(status(p, "hook: undo puts the EDID back"), "FAIL")
        cl = calls(d).splitlines()
        u = cl.index(HOOK + "--ez undo true")
        nxt = [l for l in cl[u + 1:] if (l.startswith(HOOK) and l != HOOK + "--ez status true") or l.startswith("shell input keyevent")]
        # the restore at once (status reads aside): another undo, then the TvConfig start value written by the hook
        self.assertEqual(nxt[:2], [HOOK + "--ez undo true", HOOK + "--es tv %s --ei value 0" % KEY])
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_edid_end(d, p)

    def test_panel_gone_after_handshake_is_fail_and_restored(self):
        d, p = self.edid({"FAKE_EDID_PANEL_GONE": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "panel still on top after the re-handshake"), "FAIL")
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_edid_end(d, p)

    def test_old_build_row_dimmed_writes_once_by_hook_only(self):
        d, p = self.edid({"FAKE_EDID_DIM": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "HDMI 2.0 row choosable and reached"), "FAIL")
        self.assertNotIn("KEYCODE_DPAD_CENTER", calls(d))
        self.assert_safe_edid_end(d, p)


if __name__ == "__main__":
    unittest.main()
