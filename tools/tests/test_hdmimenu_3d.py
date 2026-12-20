"""`tools/projector-check.sh stage3 hdmimenu 3d` (plan Task 12: 3D and 3D Sync Invert through .ImageHook and the
panel, with undo, HDR's temperature rule while 3D is changed, and the input / picture mode check with a re-tune)
against the fake adb (tools/tests/fake-adb-hdmimenu.sh). Never touches a device.
Run from tools/tests (stage_proc import):  python3 -m unittest test_hdmimenu_3d -v   (minutes: in a Terminal tab)"""
import re
import shutil
import time
import unittest

from test_hdmimenu_check import FORBIDDEN, calls, fake, run, status, table

HOOK = "shell am start -n org.prism.projector/.ImageHook "
KEY = "g_video__vid_3d_mode"
LR = "g_video__vid_3d_lr_switch"
G = "tv_picture_advance_video_3d_mode"
RETUNE = "shell am start -n org.prism.projector/.InputsActivity --ei showSourceId "
THREE_D_FORBIDDEN = tuple(f for f in FORBIDDEN if f != "ImageHook")


class Base(unittest.TestCase):
    def three_d(self, env=None):
        e = {"HDMIMENU_CHECK_NO_CAMERA": "1", "FAKE_TS": "real"}     # log lines carry the real, increasing time
        e.update(env or {})
        d, p = run(args=("stage3", "hdmimenu", "3d"), env=e)
        self.addCleanup(shutil.rmtree, d, True)
        return d, p

    def rows(self, p):
        m = re.search(r"logs in (\S+?)\)", p.stdout)
        return open(m.group(1) + "/rows.tsv").read()

    def assert_safe_3d_end(self, d, p, tv="0", lr="0", g="0", lc="7", pick="7"):
        c = calls(d)
        for bad in THREE_D_FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        self.assertNotIn("force-stop", c)          # am kill keeps Prism's alarms (a sleep timer)
        for k in [l for l in c.splitlines() if l.startswith("shell input keyevent")]:
            self.assertRegex(k, r"^shell input keyevent KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)$")
        # hook requests: status, undo, 3D = Off / Left and Right (never frame packing / sequential), 3D Sync 0 / 1
        for h in [l for l in c.splitlines() if l.startswith(HOOK)]:
            self.assertRegex(h[len(HOOK):], r"^(--ei org\.prism\.projector\.image\.start 2 --ez status true|--ez status true|"
                             r"--ez undo true|--es tv %s --ei value [04]|--es tv %s --ei value [01])$" % (KEY, LR))
        for w in [l for l in c.splitlines() if re.match(r"shell settings (put|delete)", l)]:
            self.assertRegex(w, r"^shell settings (put|delete) global (%s|general_last_channel)( |$)" % G)
        last = [l for l in c.splitlines() if l.startswith("shell am start")][-1]
        self.assertEqual(last, "shell am start -n org.prism.projector/.InputsHook --ei pick " + pick + " --ez force true")
        self.assertEqual(fake(d, "top"), "livetv")
        self.assertEqual(fake(d, "tv.3d"), tv)
        self.assertEqual(fake(d, "tv.3dlr"), lr)
        self.assertEqual(fake(d, "g." + G), g)
        self.assertEqual(fake(d, "g.general_last_channel"), lc)
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def assert_nothing_written(self, d):
        c = calls(d)
        self.assertNotIn(HOOK + "--es ", c)
        self.assertNotIn("shell settings put global " + G, c)
        self.assertNotIn("KEYCODE_DPAD_CENTER", c)
        self.assertNotIn("write tv %s" % KEY, open(d + "/fake/log").read())


class Happy(Base):
    @classmethod
    def setUpClass(cls):
        e = {"HDMIMENU_CHECK_NO_CAMERA": "1", "FAKE_TS": "real"}
        cls.d, cls.p = run(args=("stage3", "hdmimenu", "3d"), env=e)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.d, True)

    def test_passes(self):
        p = self.p
        self.assertEqual(p.returncode, 0, table(p)[-4000:] + p.stderr)
        self.assertIn("STAGE3 HDMIMENU 3D PASS (0 FAIL", p.stdout)
        for name in ("start 3D read", "hook: before the 3D write, >= 3 temperature readings within 15 s",
                     "hook: TvConfig %s=4 written and read back" % KEY,
                     "hook: 20 s watch with 3D changed, >= 1 reading per 12 s, none at the limits",
                     "hook-sync: before the 3D write", "hook: TvConfig %s=1 written and read back" % LR,
                     "hook: undo puts 3D back", "hook: after 3D Off the input is connected and the picture mode as found",
                     "3D row choosable and reached", "3D Sync Invert dimmed while 3D is Off",
                     "OK opens the 3D list, focus on Off", "panel: before the 3D write",
                     "OK writes TvConfig then %s = 4" % G, "panel: 10 s watch with 3D changed",
                     "Back from the list shows the panel, focus on 3D", "3D Sync Invert choosable with 3D on",
                     "OK on 3D Sync Invert writes TvConfig %s = 1 only" % LR, "OK again writes TvConfig %s = 0" % LR,
                     "OK on Off writes TvConfig then %s = 0" % G, "panel: undo puts 3D back",
                     "Back on the panel gives LiveTV", "panel: after 3D Off the input is connected",
                     "3D equals the start", "3D: temperatures kept arriving from the first 3D write to the end",
                     "3D: no fan app warning", "no sensor at the absolute limits",
                     "end: LiveTV on top on the input found", "keys sent: MENU, Up/Down, OK, Back only"):
            self.assertEqual(status(p, name), "PASS", name + "\n" + table(p)[-3000:])
        for name in ("camera: the picture is split in two halves", "camera: 3D Sync Invert swaps the two halves",
                     "toast: 'The screen goes black for a moment",
                     "camera: the picture is whole again in 3d-end.jpg, as in 3d-start.jpg"):
            self.assertEqual(status(p, name), "MANUAL", name)
        self.assertRegex(table(p), r"hook: after 3D Off the input is connected.*LiveTV re-tuned: 3D was written")

    def test_safe_end(self):
        self.assert_safe_3d_end(self.d, self.p)
        c = calls(self.d)
        self.assertNotIn("settings put", c.replace("settings put global general_last_channel", ""))
        # 3D was written: LiveTV re-tuned once after each 3D Off (hook, panel), general_last_channel put back each
        # time; none at the end restore (nothing changed since)
        cl = c.splitlines()
        rt = [i for i, l in enumerate(cl) if l.startswith(RETUNE)]
        self.assertEqual([cl[i] for i in rt], [RETUNE + "7"] * 2, c)
        undos = [i for i, l in enumerate(cl) if l == HOOK + "--ez undo true"]
        self.assertEqual(len(undos), 2)
        self.assertLess(undos[0], rt[0])
        self.assertLess(rt[0], undos[1])
        self.assertLess(undos[1], rt[1])
        for i in rt:      # general_last_channel read (put back only when the re-tune changed it: here it did not)
            self.assertIn("shell settings get global general_last_channel", cl[i + 1:i + 6])

    def test_tv_before_global_and_sync_tv_only(self):
        log = open(self.d + "/fake/log").read()
        for v in ("4", "0"):
            self.assertLess(log.index("write tv %s=%s result=ok read=%s (hdmi menu 3d)" % (KEY, v, v)),
                            log.index("write global %s=%s result=ok read=%s (hdmi menu 3d)" % (G, v, v)))
        self.assertIn("write tv %s=1 result=ok read=1 (hdmi menu 3d sync)" % LR, log)
        self.assertIn("write tv %s=0 result=ok read=0 (hdmi menu 3d sync)" % LR, log)
        self.assertNotRegex(log, r"write global \S+ .*\(hdmi menu 3d sync\)")
        self.assertIn("hdmi menu 3d choice 1 value=4 result=ok shown=1 toast=true", log)

    def test_order_start_read_then_writes(self):
        cl = calls(self.d).splitlines()
        i = cl.index("shell am kill org.prism.projector")
        self.assertEqual(cl[i + 1], "shell pidof org.prism.projector")
        hooks = [l[len(HOOK):] for l in cl if l.startswith(HOOK)]
        self.assertEqual(hooks[:2], ["--ei org.prism.projector.image.start 2 --ez status true", "--es tv %s --ei value 4" % KEY])
        # the watch reads the 3D Global while 3D is on (keeps adb and the readings going)
        w = cl.index(HOOK + "--es tv %s --ei value 4" % KEY)
        u = cl.index(HOOK + "--ez undo true")
        self.assertGreaterEqual(cl[w:u].count("shell settings get global " + G), 5)

    def test_files(self):
        m = re.search(r"logs in (\S+?)\)", self.p.stdout)
        o = m.group(1)
        saved = open(o + "/3d-saved.txt").read()
        for l in ("tv=0", "lr=0", "global=0", "pm=7", "input=HW7"):
            self.assertIn(l, saved)
        self.assertIn("tv=0", open(o + "/3d-restored.txt").read())
        self.assertIn("input_ok=1", open(o + "/3d-restored.txt").read())
        rt = open(o + "/3d-retune.txt").read()
        self.assertEqual(rt.count("InputsActivity showSourceId 7"), 2, rt)
        self.assertIn("re-tune (hook): 3D was written", rt)
        self.assertIn("re-tune (panel): 3D was written", rt)

    def test_panel_part_well_inside_the_limit(self):
        """The panel part from the 3D write to Off fits the 120 s limit with room to spare: the 3D Sync step is
        pressed (>= 45 s left), and the 3D Off write comes well before the limit."""
        log = open(self.d + "/fake/log").read()
        self.assertNotIn("not pressed:", table(self.p))
        self.assertIn("write tv %s=1 result=ok read=1 (hdmi menu 3d sync)" % LR, log)


class Hot(Base):
    def test_hot_puts_3d_back_at_once(self):
        d, p = self.three_d({"FAKE_HDR_HOT": "1"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("!!! HOT:", p.stdout)
        self.assertIn("while 3D was changed: 3D goes back to its saved value now", p.stdout)
        self.assertIn("STAGE3 HDMIMENU 3D FAIL (hot: 3D put back at once", p.stdout)
        self.assertIn("3D is back to its saved value", p.stdout)
        self.assertNotIn("NOT RESTORED", p.stdout)
        cl = calls(d).splitlines()
        w = cl.index(HOOK + "--es tv %s --ei value 4" % KEY)
        nxt = [l for l in cl[w + 1:] if l.startswith(HOOK) or l.startswith("shell input keyevent")]
        self.assertEqual(nxt[:1], [HOOK + "--ez undo true"], nxt[:4])             # hot: the undo first, no read before it
        self.assertIn("FAIL\twhile 3D is changed: valid readings every 12 s, none at the limits", self.rows(p))
        self.assertNotIn(HOOK + "--es tv %s --ei value 1" % LR, calls(d))     # no 3D Sync write after the stop
        self.assert_safe_3d_end(d, p)

    def test_hot_between_write_and_its_line_still_retunes(self):
        """A heat stop after the hook's 3D write but before the stage reads the write line: 3D counts as written from
        the arm on, so after the undo the restore re-tunes LiveTV and checks the picture (FAKE_3D_NOPIC: the picture
        stays split without the re-tune)."""
        d, p = self.three_d({"FAKE_3D_HOT_ON_WRITE": "1", "FAKE_3D_NOPIC": "1"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("!!! HOT: cw at 70 C", p.stdout)
        self.assertEqual(fake(d, "hotonwrite"), "")
        self.assertNotIn("write tv %s=4 result=" % KEY, open(d + "/fake/log").read())
        self.assertIn("3D is back to its saved value", p.stdout)
        self.assertIn(RETUNE + "7", calls(d))
        self.assertEqual(fake(d, "pic3d"), "whole")
        self.assertIn("PASS\trestore: after 3D Off the input is connected", self.rows(p))   # hot: no table, the rows
        self.assert_safe_3d_end(d, p)

    def test_rise_in_the_panel_part(self):
        d, p = self.three_d({"FAKE_HDR_RISE_AT": "4", "FAKE_HDR_RISE_TO": "49", "FAKE_HDR_RISE_EPISODE": "2"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("!!! HOT:", p.stdout)
        self.assertIn("since the reading before the 3D write", p.stdout)       # the shared text names 3D
        self.assertIn("3D is back to its saved value", p.stdout)
        self.assert_safe_3d_end(d, p)

    def test_capture_while_3d_on_is_checked(self):
        """A screencap while 3D is on runs in the background: a hot reading during it stops the stage at once (the
        capture takes 20 s in the fake; a capture in the foreground would wait for it)."""
        t0 = time.time()
        d, p = self.three_d({"FAKE_CAP_HOT": "1"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("capture while 3D on", open(d + "/fake/cap.log").read())
        self.assertRegex(p.stdout, r"!!! HOT: cw at 70 C")
        self.assertIn("3D is back to its saved value", p.stdout)
        self.assertLess(time.time() - t0, 60)
        log = open(d + "/fake/log").read()
        hot = log.index("NtcCw1:70")
        self.assertIn("write tv %s=0 result=ok read=0 (undo)" % KEY, log[hot:])
        self.assert_safe_3d_end(d, p)

    def test_hard_limit(self):
        d, p = self.three_d({"HDMIMENU_3D_MAX_CHANGED_S": "1", "HDMIMENU_3D_WATCH_S": "60"})
        self.assertEqual(p.returncode, 3, p.stdout[-3000:])
        self.assertIn("3D changed for 1 s since the write (the hard limit)", p.stdout)
        self.assert_safe_3d_end(d, p)


class Refused(Base):
    def test_start_3d_on(self):
        d, p = self.three_d({"FAKE_3D0": "4", "FAKE_3DG0": "4"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "start 3D is Off, 3D Sync 0 or 1"), "FAIL")
        self.assert_nothing_written(d)
        self.assert_safe_3d_end(d, p, tv="4", g="4")

    def test_unknown_values(self):
        for env, tv, lr, g in (({"FAKE_3D0": "1"}, "1", "0", "0"), ({"FAKE_3DLR0": "2"}, "0", "2", "0"),
                               ({"FAKE_3DG0": "1"}, "0", "0", "1")):
            d, p = self.three_d(env)
            self.assertEqual(p.returncode, 1, table(p)[-3000:])
            self.assertEqual(status(p, "start 3D is Off, 3D Sync 0 or 1"), "FAIL", env)
            self.assert_nothing_written(d)
            self.assert_safe_3d_end(d, p, tv=tv, lr=lr, g=g)

    def test_av_skip(self):
        d, p = self.three_d({"FAKE_LC": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "3D write"), "SKIP")
        self.assert_nothing_written(d)
        self.assertNotIn(HOOK, calls(d))
        self.assert_safe_3d_end(d, p, lc="2", pick="2")

    def test_no_signal_skip(self):
        d, p = self.three_d({"FAKE_EDID_STATE0": "2"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "3D write"), "SKIP")
        self.assert_nothing_written(d)

    def test_old_build_dimmed_panel(self):
        d, p = self.three_d({"FAKE_3D_DIM": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "3D row choosable and reached"), "FAIL")
        self.assertEqual(status(p, "3D equals the start"), "PASS")
        self.assert_safe_3d_end(d, p)


class Repair(Base):
    def test_global_unset_at_start(self):
        d, p = self.three_d({"FAKE_3DG0": "null"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assert_safe_3d_end(d, p, g="null")

    def test_undo_fail_repaired_at_once(self):
        d, p = self.three_d({"FAKE_3D_UNDO_FAIL": "1"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "hook: undo puts 3D back"), "FAIL")
        self.assertEqual(status(p, "3D equals the start"), "PASS")
        cl = calls(d).splitlines()
        u = cl.index(HOOK + "--ez undo true")
        nxt = [l for l in cl[u + 1:] if l.startswith(HOOK) or l.startswith("shell input keyevent")]
        w = nxt.index(HOOK + "--es tv %s --ei value 0" % KEY)               # put back before any key
        self.assertFalse([l for l in nxt[:w] if l.startswith("shell input keyevent")], nxt[:w])
        self.assertNotIn("NOT RESTORED", p.stdout)
        self.assert_safe_3d_end(d, p)

    def test_stuck_not_restored_loud(self):
        d, p = self.three_d({"FAKE_3D_STUCK": "1"})
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("!!! NOT RESTORED: 3D differs from the start:", p.stdout)
        # the printed commands: 3D Sync while 3D is still on, then 3D Off
        sync = p.stdout.index("ImageHook --es tv %s --ei value 0      (3D Sync as found, while 3D is still on)" % LR)
        off = p.stdout.index("ImageHook --es tv %s --ei value 0      (3D as found, right after)" % KEY)
        self.assertLess(sync, off)
        self.assertIn("InputsActivity --ei showSourceId 7", p.stdout)
        self.assertNotIn("KEYCODE_MENU", calls(d))                # stopped at the hook part: no panel with 3D on
        lock = [l for l in open(d + "/fake/lock.log").read().split("\n") if l]
        self.assertEqual(lock, ["take hdmimenu-check", "release hdmimenu-check"])

    def test_input_lost_retuned(self):
        d, p = self.three_d({"FAKE_3D_LOST": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(status(p, "hook: after 3D Off the input is connected"), "PASS")
        self.assertRegex(table(p), r"hook: after 3D Off the input is connected.*LiveTV re-tuned")
        self.assertIn(RETUNE + "7", calls(d))
        self.assertEqual(fake(d, "hs.state"), "0")
        self.assert_safe_3d_end(d, p)

    def test_split_picture_after_off_retuned(self):
        """FAKE_3D_NOPIC: after 3D Off the input reads state 0 and the picture mode as found, but the picture stays
        split / black until LiveTV tunes again: the stage re-tunes anyway (3D was written) and the picture is whole."""
        d, p = self.three_d({"FAKE_3D_NOPIC": "1"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertEqual(fake(d, "pic3d"), "whole")
        self.assertEqual(status(p, "hook: after 3D Off the input is connected"), "PASS")
        self.assertEqual(status(p, "panel: after 3D Off the input is connected"), "PASS")
        self.assertEqual(calls(d).count(RETUNE + "7"), 2)
        self.assertEqual(status(p, "camera: the picture is whole again in 3d-end.jpg"), "MANUAL")
        self.assert_safe_3d_end(d, p)

    def test_restore_differs_at_first_read_retunes(self):
        """The end restore finds 3D changed at its first read (the hook's undo failed, the flag cleared by nothing):
        it marks 3D written, so after 3D Off it re-tunes LiveTV even though the write lines were read."""
        d, p = self.three_d({"FAKE_3D_UNDO_FAIL": "1", "FAKE_3D_NOPIC": "1"})
        self.assertEqual(fake(d, "pic3d"), "whole")
        self.assertIn(RETUNE + "7", calls(d))
        self.assertEqual(status(p, "3D equals the start"), "PASS")
        self.assert_safe_3d_end(d, p)

    def test_restore_writes_sync_before_3d_off(self):
        """The end restore's direct writes (the session's undo failed): 3D Sync back while 3D is still on, then 3D
        Off; then the re-tune."""
        d, p = self.three_d({"FAKE_3D_UNDO_FAIL": "1", "FAKE_3D_UNDO_LR_FAIL": "1"})
        cl = calls(d).splitlines()
        s = cl.index(HOOK + "--es tv %s --ei value 0" % LR)
        o = cl.index(HOOK + "--es tv %s --ei value 0" % KEY)
        self.assertLess(s, o)
        self.assertIn(RETUNE + "7", cl[o:])
        self.assertEqual(status(p, "3D equals the start"), "PASS")
        self.assert_safe_3d_end(d, p)

    def test_picture_mode_changed_retuned(self):
        d, p = self.three_d({"FAKE_3D_PM": "3"})
        self.assertEqual(p.returncode, 0, table(p)[-3000:])
        self.assertRegex(table(p), r"hook: after 3D Off the input is connected.*picture mode 7 \(LiveTV re-tuned")
        self.assertIn(RETUNE + "7", calls(d))
        self.assertEqual(fake(d, "tv.pm"), "7")
        self.assert_safe_3d_end(d, p)

    def test_readback_fail_counts_as_written(self):
        d, p = self.three_d({"FAKE_3D_READBACK_FAIL": "1", "FAKE_3D_PM": "3"})
        self.assertEqual(p.returncode, 1, table(p)[-3000:])
        self.assertEqual(status(p, "hook: TvConfig %s=4 written and read back" % KEY), "FAIL")
        self.assertNotIn(HOOK + "--es tv %s --ei value 1" % LR, calls(d))   # no 3D Sync after a failed 3D write
        self.assertIn(RETUNE + "7", calls(d))                               # the picture mode check still ran
        self.assertEqual(status(p, "3D equals the start"), "PASS")
        self.assert_safe_3d_end(d, p)


if __name__ == "__main__":
    unittest.main()
