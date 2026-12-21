"""End-to-end test of tools/post-install-check.sh against a fake adb (tools/tests/fake-adb.sh). Never touches a device."""
import os
import re
import shutil
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
RUNNER = os.path.join(TOOLS, "post-install-check.sh")
FORBIDDEN = ("KEYCODE_HOME", "KEYCODE_POWER", "reboot", "poweroff", "svc ", "settings put", "wifi", "ifconfig", "ip addr",
             "am start -n com.smc.android.projectorsettings")


def run(extra_env=None, args=(), pc=None):
    d = tempfile.mkdtemp(prefix="postcheck-")
    env = dict(os.environ, FAKE_DIR=d + "/fake", POSTCHECK_OUT=d + "/out", POSTCHECK_NAP="0",
               POSTCHECK_PC=pc or os.path.join(HERE, "fake-projector-check.sh"),
               POSTCHECK_LOCK=os.path.join(HERE, "fake-device-lock.sh"),
               ADB=os.path.join(HERE, "fake-adb.sh"), CHROMA_SERIAL="10.0.0.9:5555", HOME=d)
    env.update(extra_env or {})
    p = subprocess.run(["bash", RUNNER, *args], env=env, capture_output=True, timeout=120)
    p.stdout = p.stdout.decode(); p.stderr = p.stderr.decode()
    return d, p


def rows(d):
    out = {}
    for line in open(d + "/out/rows.tsv"):
        i, st, name, det = (line.rstrip("\n").split("\t") + [""] * 4)[:4]
        out.setdefault(i, []).append((st, name, det))
    return out


def calls(d):
    return open(d + "/fake/calls.log").read()


class PostInstall(unittest.TestCase):
    def test_happy_run(self):
        d, p = run()
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        r = rows(d)
        for i in [f"C{n}" for n in range(1, 45)] + ["N1", "N2", "N3", "N4", "N5", "N6", "S2"] + [f"C42{c}" for c in "abcdefgh"] \
                + ["C25a", "C25b"]:
            self.assertIn(i, r, "missing row " + i)
        st = lambda i: r[i][0][0]
        for i in ("C2", "C12", "C13", "C20", "C30", "C37", "N1", "N2", "N3", "N4", "N5", "C44", "C42a", "C25"):
            self.assertEqual(st(i), "PASS", (i, r[i]))
        for i in ("C14", "C17", "C28", "C36", "C38", "C41"):
            self.assertEqual(st(i), "MANUAL", i)
        self.assertEqual(st("N6"), "SKIP")
        self.assertEqual(st("C43"), "SKIP")
        self.assertEqual({s for v in r.values() for s, _, _ in v} - {"PASS", "FAIL", "SKIP", "MANUAL"}, set())
        rep = open(d + "/out/report.md").read()
        self.assertIn("| C44 | PASS |", rep)
        self.assertLess(rep.index("| C2 |"), rep.index("| C10 |"))      # numeric order
        self.assertLess(rep.index("| C42a |"), rep.index("| C43 |"))
        self.assertTrue(os.path.exists(d + "/out/shots/start.png") and os.path.exists(d + "/out/shots/end.png"))
        self.assertGreaterEqual(len(open(d + "/out/temps.log").read().splitlines()), 4)
        # the progress line is redrawn in place and counts checks
        self.assertRegex(p.stdout, r"check 12/\d+ ")
        self.assertIn("\r\033[K", p.stdout)
        # safety: nothing forbidden was sent
        c = calls(d)
        for bad in FORBIDDEN:
            self.assertNotIn(bad, c, bad)
        self.assertNotIn("input keyevent KEYCODE_HOME", c)
        # ends on LiveTV through our hook, and it is the last command that changes anything
        self.assertIn("am start -n org.prism.projector/.InputsHook --ei pick 7", c)
        self.assertEqual(open(d + "/fake/lc").read().strip(), "7")
        lock = open(d + "/fake/lock.log").read().split("\n")
        self.assertEqual([x for x in lock if x], ["take post-install", "release post-install"])
        # test-hook stages ran after the read-only ones
        st_log = open(d + "/fake/stages.log").read().split("\n")
        self.assertLess(st_log.index("stage3 top"), st_log.index("stage3 image"))
        self.assertLess(st_log.index("stage3 inputs read"), st_log.index("stage3 inputs switch"))

    def test_wps_installed_fails_n2(self):
        d, _ = run({"FAKE_PM_EXTRA": "cn.wps.moffice_i18n_TV"}); self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(rows(d)["N2"][0][0], "FAIL")

    def test_failures_are_reported(self):
        d, p = run({"FAKE_AIPQ": "1", "FAKE_STAGE_FAIL": "stage3 audio"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 1)
        r = rows(d)
        self.assertEqual(r["N1"][0][0], "FAIL")
        d0, _ = run({"FAKE_AIPQ": "0"}); self.addCleanup(shutil.rmtree, d0, True)
        self.assertEqual(rows(d0)["N1"][0][0], "PASS")
        d2, _ = run({"FAKE_SETUP_RECORDS": "2"}); self.addCleanup(shutil.rmtree, d2, True)
        self.assertEqual(rows(d2)["C5"][0][0], "FAIL")
        d1, _ = run({"FAKE_SETUP_RECORDS": "1"}); self.addCleanup(shutil.rmtree, d1, True)
        self.assertEqual(rows(d1)["C5"][0][0], "PASS")
        self.assertEqual(r["C42g"][0][0], "FAIL")
        self.assertEqual(r["C42h"][0][0], "PASS")           # one failing stage does not stop the others
        self.assertEqual(r["C44"][0][0], "PASS")

    def test_hot_sensor_stops_everything(self):
        d, p = run({"FAKE_HOT_AT": "5"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 3, p.stdout)
        rep = open(d + "/out/report.md").read()
        self.assertIn("STOPPED: temperature over the limit", rep)
        self.assertIn("NtcCw1=70(limit 68)", rep)
        c = calls(d)
        self.assertNotIn("InputsHook", c)
        self.assertNotIn("KEYCODE", c)
        self.assertFalse(os.path.exists(d + "/fake/stages.log"), "no stage after the stop")
        r = rows(d)
        self.assertIn("SKIP", [x[0] for x in r["C44"]])
        self.assertIn("release post-install", open(d + "/fake/lock.log").read())

    def test_hot_at_start_runs_nothing(self):
        d, p = run({"FAKE_HOT_AT": "1"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(p.returncode, 3)
        self.assertNotIn("shell", "".join(l for l in calls(d).splitlines() if not l.startswith(("connect", "logcat", "shell getprop"))))
        self.assertFalse(os.path.exists(d + "/fake/stages.log"))

    def test_remote_stage_when_present(self):
        d = tempfile.mkdtemp(prefix="postcheck-pc-")
        self.addCleanup(shutil.rmtree, d, True)
        pc = d + "/projector-check.sh"
        shutil.copy(os.path.join(HERE, "fake-projector-check.sh"), pc)
        with open(pc, "a") as f:
            f.write("\n        remote) :;;\n")
        d2, p = run(pc=pc)
        self.addCleanup(shutil.rmtree, d2, True)
        self.assertEqual(rows(d2)["N6"][0][0], "PASS")
        self.assertIn("stage3 remote", open(d2 + "/fake/stages.log").read())

    def test_boot_animation_is_the_prism_zip_by_size(self):
        # the image installs prebuilt/bootanimation-prism-<Android version>.zip AS /system/media/bootanimation.zip
        d, _ = run(); self.addCleanup(shutil.rmtree, d, True)
        self.assertIn("stat -c %s /system/media/bootanimation.zip", calls(d))
        self.assertEqual(rows(d)["C13"][0][0], "PASS")
        d2, _ = run({"FAKE_BOOTANIM_SIZE": "3928028"}); self.addCleanup(shutil.rmtree, d2, True)
        self.assertEqual(rows(d2)["C13"][0][0], "FAIL")          # VAVA's zip
        self.assertIn("3928028", rows(d2)["C13"][0][2])

    def test_overlay_appop_default_follows_the_granted_permission(self):
        d, _ = run({"FAKE_SAW": "default"}); self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(rows(d)["C20"][0][0], "PASS", rows(d)["C20"])
        self.assertIn("default + permission granted", rows(d)["C20"][0][2])
        d2, _ = run({"FAKE_SAW": "default-nogrant"}); self.addCleanup(shutil.rmtree, d2, True)
        self.assertEqual(rows(d2)["C20"][0][0], "FAIL")

    def test_video_resolve_uses_a_file_uri(self):
        d, _ = run(); self.addCleanup(shutil.rmtree, d, True)
        self.assertIn("resolve-activity --brief -a android.intent.action.VIEW -d file:///sdcard/Movies/check.mp4 -t video/mp4", calls(d))

    def test_stages_run_inside_our_lock(self):
        # stage3 remote takes the device lock itself: it is told we hold it (else it waits 600 s and aborts, exit 2)
        d, _ = run(); self.addCleanup(shutil.rmtree, d, True)
        env = open(d + "/fake/stages-env.log").read().splitlines()
        self.assertTrue(env and all(l.endswith(" held=post-install") for l in env), env[:3])

    def test_hdmi_menu_without_prism_fails(self):
        d, p = run({"FAKE_NOTOP": "1"})
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(rows(d)["N5"][0][0], "FAIL")

    def test_hdmi_menu_prism_passes(self):
        # Prism's HDMI menu: ImageActivity on top, its 'hdmi menu shown' line since MENU, LiveTV paused (not stopped)
        d, p = run({"FAKE_TOP": "prism-image"})
        self.addCleanup(shutil.rmtree, d, True)
        st, name, det = rows(d)["N5"][0]
        self.assertEqual(st, "PASS", det)
        self.assertIn("ImageActivity", det)
        self.assertIn("state=PAUSED stopped=false", det)
        self.assertIn("hdmi menu shown source=7", det)
        self.assertNotIn("known gap", det)
        c = calls(d)
        self.assertRegex(c, r"logcat -d -b main -T 1797600000\.000")         # only the lines since MENU
        n5 = c[c.index("date +%s"):]
        self.assertLess(n5.index("input keyevent KEYCODE_MENU"), n5.index("input keyevent KEYCODE_BACK"))

    def test_hdmi_menu_needs_the_panel_line_and_a_paused_livetv(self):
        for top, why in (("prism-other", "not org.prism.projector/.ImageActivity"), ("livetv-stopped", "must be paused, not stopped")):
            d, p = run({"FAKE_TOP": top})
            self.addCleanup(shutil.rmtree, d, True)
            st, name, det = rows(d)["N5"][0]
            self.assertEqual(st, "FAIL", (top, det))
            self.assertIn(why, det)

    def test_hdmi_menu_without_device_time_fails_and_sends_no_key(self):
        # no `-T 0.000` fallback: an old 'hdmi menu shown' line must not count
        d, p = run({"FAKE_NO_DATE": "1"})
        self.addCleanup(shutil.rmtree, d, True)
        st, name, det = rows(d)["N5"][0]
        self.assertEqual(st, "FAIL", det)
        self.assertIn("time could not be read", det)
        c = calls(d).splitlines()
        i = [n for n, l in enumerate(c) if "date +%s" in l][0]
        self.assertNotIn("logcat -d -b main -T", "\n".join(c))
        self.assertNotIn("KEYCODE_MENU", c[i + 1])                       # N5 stopped before its key

    def test_n5_has_no_known_gap_text(self):
        self.assertNotIn("known gap", open(RUNNER).read())

    def test_only(self):
        d, p = run(args=("--only", "n1,c12"))
        self.addCleanup(shutil.rmtree, d, True)
        self.assertEqual(sorted(rows(d)), ["C12", "N1"])
        self.assertEqual(p.returncode, 0)


if __name__ == "__main__":
    unittest.main()
