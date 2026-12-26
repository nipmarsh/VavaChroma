"""The fan hold at the first start after MBOOT wrote an update or a rollback (OtaBootCoolJob + core BootCool,
2026-12-19): scheduled first at BOOT_COMPLETED, declared as a job only the system binds, and using only the
cool-down's existing fan path (HardwareGuard.holdFansAsync / releaseFansAsync): no light call, no other hardware
call, no new on-screen text. Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools.tests.test_boot_fan_hold -v
"""
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import PRISM, SRC, read  # noqa: E402

JOB = os.path.join(SRC, "OtaBootCoolJob.java")
BOOT = os.path.join(SRC, "TimerBootReceiver.java")
CORE = os.path.join(PRISM, "core", "org", "prism", "projector", "core", "BootCool.java")
EARLY = os.path.join(SRC, "BootCoolEarlyReceiver.java")
HOME = os.path.join(SRC, "BootHomeActivity.java")


def code(path):
    """The Java source without comments."""
    s = read(path)
    s = re.sub(r"/\*.*?\*/", "", s, flags=re.S)
    return re.sub(r"//[^\n]*", "", s)


class BootFanHold(unittest.TestCase):
    def test_declared_as_a_system_bound_job(self):
        m = read(os.path.join(PRISM, "AndroidManifest.xml"))
        decl = re.search(r'<service android:name="\.OtaBootCoolJob"[^>]*/>', m)
        self.assertIsNotNone(decl)
        self.assertIn('android:exported="false"', decl.group(0))
        self.assertIn('android:permission="android.permission.BIND_JOB_SERVICE"', decl.group(0))

    def test_scheduled_first_at_boot(self):
        s = code(BOOT)
        i = s.find("OtaBootCoolJob.schedule(c)")
        self.assertGreater(i, 0)
        for other in ("OtaCheckJob.apply", "restorePendingLight", "OtaResultNoticeJob.schedule"):
            self.assertLess(i, s.find(other), other)

    def test_runs_at_once(self):
        self.assertIn(".setOverrideDeadline(0)", code(JOB))
        self.assertNotIn("setMinimumLatency", code(JOB))

    def test_only_the_cool_downs_fan_path(self):
        s = code(JOB)
        guard_calls = set(re.findall(r"guard\.(\w+)\(", s))
        self.assertEqual(guard_calls, {"holdFansAsync", "releaseFansAsync", "start", "stop"})
        for banned in ("Light", "setFanSpeed", "IFanService", "setProjection", "Keystone", "focus", "Power",
                       "SystemProperties.set", "Settings.Global.put", "addView", "Toast", "getString(R.",
                       "Runtime.getRuntime", "ProcessBuilder"):
            self.assertNotIn(banned, s, banned)

    def test_fans_given_back_at_every_end(self):
        s = code(JOB)
        end = s[s.find("private void end("):]
        end = end[:end.find("\n    }\n") + 1]
        self.assertIn("guard.releaseFansAsync()", end)
        self.assertIn("guard.stop(this)", end)
        self.assertIn("end(true)", s[s.find("private void finish("):])
        self.assertIn("end(timeout)", s[s.find("public boolean onStopJob("):])

    def test_once_per_start_kept_before_the_first_fan_write(self):
        s = code(JOB)
        self.assertIn("Settings.Global.BOOT_COUNT", s)
        self.assertIn("BootCool.resume(", s)
        kept = s.find(".putLong(KEY_START, start)")
        self.assertGreater(kept, 0)
        self.assertLess(kept, s.find("guard.start(this)"))
        self.assertIn(".commit()", s[kept:kept + 200])      # written before the hold, not later on a worker

    def test_core_uses_the_cool_downs_limits(self):
        s = code(CORE)
        self.assertIn("CoolDown.cool(t)", s)
        self.assertIn("CoolDown.READINGS", s)
        self.assertIn("CoolDown.FRESH_MS", s)
        self.assertNotRegex(s, r"\b(58|62)\b")          # no second copy of Blue<=58 / Cw<=62

    def test_no_new_strings(self):
        for dirpath, _, files in os.walk(os.path.join(PRISM, "res")):
            for f in files:
                if f.endswith(".xml"):
                    # but the message of the cooling after a restart (BootCoolCard, asked by the user 2026-12-25)
                    names = re.findall(r'name="([^"]*bootcool[^"]*)"', read(os.path.join(dirpath, f)).lower())
                    self.assertEqual([n for n in names if not (f == "strings_cooldown.xml" and n.startswith("bootcool_"))],
                                     [], os.path.join(dirpath, f))


class BootFanHoldEarly(unittest.TestCase):
    """2026-12-19 v18: BOOT_COMPLETED reached Prism > 9 s after boot_completed, the restart came first. The job is
    also asked at LOCKED_BOOT_COMPLETED and when Prism's front door (BootHomeActivity, ~1 s before the broadcast)
    starts; a second ask never stops or doubles a hold."""

    def test_locked_boot_receiver_is_direct_boot_aware_and_only_schedules(self):
        m = read(os.path.join(PRISM, "AndroidManifest.xml"))
        decl = re.search(r'<receiver android:name="\.BootCoolEarlyReceiver"[^>]*>(.*?)</receiver>', m, re.S)
        self.assertIsNotNone(decl)
        self.assertIn('android:exported="false"', decl.group(0))
        self.assertIn('android:directBootAware="true"', decl.group(0))
        self.assertIn("android.intent.action.LOCKED_BOOT_COMPLETED", decl.group(1))
        # the job itself stays credential-storage only (its prefs): the system runs it once the user is unlocked
        job = re.search(r'<service android:name="\.OtaBootCoolJob"[^>]*/>', m).group(0)
        self.assertNotIn("directBootAware", job)
        self.assertNotIn('android:directBootAware="true"', re.search(r"<application[^>]*>", m).group(0))
        s = code(EARLY)
        self.assertIn("Intent.ACTION_LOCKED_BOOT_COMPLETED", s)
        self.assertIn("OtaBootCoolJob.scheduleOnce(c)", s)
        for banned in ("SharedPreferences", "getSharedPreferences", "HardwareGuard.get", "SettingsStore",
                       "Settings.", "startActivity", "File("):
            self.assertNotIn(banned, s, banned)

    def test_front_door_asks_once_per_process(self):
        s = code(HOME)
        i = s.find("OtaBootCoolJob.scheduleOnce(")
        self.assertGreater(i, 0)
        self.assertLess(i, s.find("run(app, dry)"))       # before the input jump / Home work
        self.assertGreater(i, s.find("new Thread("))       # off the main thread
        j = code(JOB)
        once = j[j.find("static void scheduleOnce("):]
        self.assertIn("compareAndSet(false, true)", once[:400])

    def test_a_second_ask_never_replaces_a_pending_or_running_job(self):
        s = code(JOB)
        sch = s[s.find("static void schedule("):]
        sch = sch[:sch.find("\n    }\n")]
        self.assertIn("getPendingJob(JOB_ID) != null", sch)
        self.assertLess(sch.find("getPendingJob(JOB_ID)"), sch.find("js.schedule("))

    def test_a_check_with_nothing_due_counts_for_this_start(self):
        s = code(JOB)
        none = s[s.find("if (!BootCool.due("):]
        none = none[:none.find("return false;")]
        self.assertIn(".putInt(KEY_BOOT, boot)", none)
        self.assertIn(".putBoolean(KEY_DONE, true)", none)
        self.assertNotIn("putString(KEY_COOLED", none)


if __name__ == "__main__":
    unittest.main()
