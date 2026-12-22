"""chroma-smc.sh's timeouts block (Timed Screensaver across power-on), run on the host with /bin/sh.

Only the lines between `# >>> timeouts` and `# <<< timeouts` run, with a fake `settings` (backed by a temp file)
and a fake `pm` (`pm path` answers for the packages listed in FAKE_PKGS) first in PATH. Nothing touches the projector.
    python3 -m unittest tools/tests/test_chroma_smc.py -v
The start of the script (everything before the timeouts block: the waits and the MonitorService disable) runs the
same way with a fake `service` (names answer "found" after a set number of checks), `pm`, `getprop` and an instant
`sleep`, all logging to one event list in order.
"""
import os
import stat
import subprocess
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPT = os.path.join(ROOT, "tools", "aosp", "device", "chroma", "prebuilt", "chroma-smc.sh")
NEVER = "2147483647"
DREAM = "com.android.dreams.basic/com.android.dreams.basic.Colors"

FAKE_SETTINGS = r"""#!/bin/sh
case "$1" in
get) v=$(grep "^$2 $3=" "$FAKE_DB" | tail -1 | cut -d= -f2-); if [ -n "$v" ]; then echo "$v"; else echo null; fi;;
put) grep -v "^$2 $3=" "$FAKE_DB" > "$FAKE_DB.t"; mv "$FAKE_DB.t" "$FAKE_DB"; echo "$2 $3=$4" >> "$FAKE_DB"
     echo "put $2 $3 $4" >> "$FAKE_LOG";;
*) exit 2;;
esac
"""
FAKE_GETPROP = r"""#!/bin/sh
[ "$1" = ro.chroma.timeout_guard ] && echo "$FAKE_GUARD"
exit 0
"""
FAKE_PM = r"""#!/bin/sh
[ "$1" = path ] || exit 2
for p in $FAKE_PKGS; do [ "$p" = "$2" ] && { echo "package:/system/app/$2.apk"; exit 0; }; done
exit 1
"""


def text_of(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def block():
    text = text_of(SCRIPT)
    start, end = text.index("# >>> timeouts"), text.index("# <<< timeouts")
    return text[start:end]


def run(values, pkgs=("com.android.dreams.basic",), guard="1"):
    """Runs the block on a store holding `values` {("global", key): value}; returns (store, puts in order, logs)."""
    with tempfile.TemporaryDirectory() as d:
        for name, body in (("settings", FAKE_SETTINGS), ("pm", FAKE_PM), ("getprop", FAKE_GETPROP)):
            p = os.path.join(d, name)
            with open(p, "w") as f:
                f.write(body)
            os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)
        db, log = os.path.join(d, "db"), os.path.join(d, "log")
        with open(db, "w") as f:
            f.writelines("%s %s=%s\n" % (ns, k, v) for (ns, k), v in values.items())
        open(log, "w").close()
        env = dict(os.environ, PATH=d + os.pathsep + os.environ["PATH"], FAKE_DB=db, FAKE_LOG=log,
                   FAKE_PKGS=" ".join(pkgs), FAKE_GUARD=guard)
        prog = 'log() { echo "LOG $*" >> "$FAKE_LOG"; }\n' + block()
        subprocess.run(["/bin/sh", "-c", prog], env=env, check=True, timeout=20)
        store = {}
        with open(db) as f:
            rows = f.read().splitlines()
        for line in rows:
            head, v = line.split("=", 1)
            ns, k = head.split(" ", 1)
            store[(ns, k)] = v
        with open(log) as f:
            lines = f.read().splitlines()
        return store, [l for l in lines if l.startswith("put ")], [l for l in lines if l.startswith("LOG ")]


def timed(index, extra=None):
    v = {("global", "customer_screen_saver_timer"): index, ("system", "screen_off_timeout"): "300000",
         ("secure", "screensaver_enabled"): "1", ("secure", "screensaver_components"): DREAM,
         ("secure", "screensaver_default_component"): DREAM, ("secure", "screensaver_activate_on_sleep"): "0",
         ("global", "stay_on_while_plugged_in"): "7"}
    v.update(extra or {})
    return v


FAKE_SERVICE = r"""#!/bin/sh
[ "$1" = check ] || exit 2
n=$(cat "$FAKE_DIR/count.$2" 2>/dev/null || echo 0); n=$((n+1)); echo $n > "$FAKE_DIR/count.$2"
need=$(eval echo "\${FAKE_AFTER_$2:-never}")
if [ "$need" != never ] && [ $n -ge $need ]; then echo "check $2 found" >> "$FAKE_LOG"; echo "Service $2: found"
else echo "check $2 missing" >> "$FAKE_LOG"; echo "Service $2: not found"; fi
"""
FAKE_PM_EVENTS = r"""#!/bin/sh
echo "pm $*" >> "$FAKE_LOG"
"""
FAKE_GETPROP_BOOT = r"""#!/bin/sh
[ "$1" = sys.boot_completed ] && echo "$FAKE_BOOTED"
exit 0
"""
FAKE_SLEEP = r"""#!/bin/sh
echo "sleep $1" >> "$FAKE_LOG"
"""
FAKE_DUMPSYS = r"""#!/bin/sh
case "$*" in *power*) ;; *) exit 0;; esac
n=$(cat "$FAKE_DIR/count.power" 2>/dev/null || echo 0); n=$((n+1)); echo $n > "$FAKE_DIR/count.power"
if [ "$FAKE_AFTER_power" != never ] && [ $n -ge "${FAKE_AFTER_power:-1}" ]; then r=true; else r=false; fi
echo "power ready $r" >> "$FAKE_LOG"; echo "  mSystemReady=$r"
"""
FAKE_AM = r"""#!/bin/sh
echo "am $*" >> "$FAKE_LOG"
"""
FAKE_SETTINGS_NULL = r"""#!/bin/sh
[ "$1" = get ] && echo null
exit 0
"""
MON = "com.smc.common/.service.MonitorService"


def start_part():
    text = text_of(SCRIPT)
    return text[:text.index("# >>> timeouts")]


def through_smc():
    """The script's start, then (timeouts block skipped) the SmcService wait up to MonitorService's start."""
    text = text_of(SCRIPT)
    end = text.index("\n", text.index('log "MonitorService started"'))
    return start_part() + text[text.index("# <<< timeouts"):end + 1]


def ends_enabled(events):
    """MonitorService is not left disabled: its last pm change (if any) is an enable."""
    last = [e for e in events if e in ("pm disable " + MON, "pm enable " + MON)]
    return not last or last[-1] == "pm enable " + MON


def run_start(after, booted="", smc=False):
    """Runs the script's start (with smc=True also the SmcService wait) with `after` {service name: found from
    that check on}; returns (exit code, events in order, smc.log lines)."""
    with tempfile.TemporaryDirectory() as d:
        for name, body in (("service", FAKE_SERVICE), ("pm", FAKE_PM_EVENTS), ("getprop", FAKE_GETPROP_BOOT),
                           ("sleep", FAKE_SLEEP), ("am", FAKE_AM), ("dumpsys", FAKE_DUMPSYS),
                           ("settings", FAKE_SETTINGS_NULL)):
            p = os.path.join(d, name)
            with open(p, "w") as f:
                f.write(body)
            os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)
        log = os.path.join(d, "events")
        open(log, "w").close()
        env = dict(os.environ, PATH=d + os.pathsep + os.environ["PATH"], FAKE_DIR=d, FAKE_LOG=log, FAKE_BOOTED=booted)
        for name, n in after.items():
            env["FAKE_AFTER_" + name] = str(n)
        prog = (through_smc() if smc else start_part()).replace("/data/chroma/a16log", os.path.join(d, "a16log")).replace("/system/bin/log", ":")
        r = subprocess.run(["/bin/sh", "-c", prog], env=env, timeout=30)
        with open(log) as f:
            events = f.read().splitlines()
        smc = os.path.join(d, "a16log", "smc.log")
        lines = text_of(smc).splitlines() if os.path.exists(smc) else []
        return r.returncode, events, lines


class StartOrder(unittest.TestCase):
    """system_server crashed (NPE in RootWindowContainer.finishDisabledPackageActivities) when the component
    change came before ActivityTaskManagerService had its window manager: pm disable waits for "window"."""

    def test_disable_waits_for_the_window_manager_and_a_settle(self):
        code, ev, _ = run_start({"package": 1, "window": 4})
        self.assertEqual(code, 0)
        self.assertIn("pm disable com.smc.common/.service.MonitorService", ev)
        dis = ev.index("pm disable com.smc.common/.service.MonitorService")
        self.assertIn("check window found", ev[:dis])
        found = ev.index("check window found")
        self.assertLess(found, dis)
        settle = [e for e in ev[found:dis] if e.startswith("sleep ")]
        self.assertTrue(settle and 1 <= int(settle[-1].split()[1]) <= 2, ev[found:dis])
        self.assertNotIn("pm", " ".join(e.split()[0] for e in ev[:found]))   # no pm call of any kind before

    def test_disable_waits_for_the_power_manager(self):
        """A package change during the power manager's own start hangs Android 16 (twice on 2026-12-22)."""
        _, ev, _ = run_start({"package": 1, "window": 1, "power": 4})
        self.assertEqual(ev.count("power ready false"), 3)
        first = min(i for i, e in enumerate(ev) if e.startswith(("pm ", "am ")))
        self.assertLess(ev.index("power ready true"), first)

    def test_power_manager_wait_is_bounded(self):
        _, ev, _ = run_start({"package": 1, "window": 1, "power": "never"})
        self.assertLess(ev.count("power ready false"), 70)

    def test_package_manager_still_waited_for(self):
        code, ev, _ = run_start({"package": 3, "window": 1})
        self.assertEqual(code, 0)
        self.assertIn("check package found", ev)
        self.assertLess(ev.index("check package found"), ev.index("pm disable com.smc.common/.service.MonitorService"))

    def test_no_package_manager_times_out_cleanly(self):
        code, ev, lines = run_start({})
        self.assertEqual(code, 1)
        self.assertFalse(any(e.startswith("pm ") for e in ev))       # nothing can be changed without it
        self.assertTrue(any("no package manager" in l for l in lines), lines)

    def test_no_window_manager_times_out_cleanly(self):
        code, ev, lines = run_start({"package": 1})
        self.assertEqual(code, 1)
        self.assertEqual([e for e in ev if e.startswith("pm ")], ["pm enable " + MON])   # never left off
        self.assertTrue(ends_enabled(ev))
        self.assertEqual(sum(e == "check window missing" for e in ev), 151)      # 300 s at 2 s, as the others
        self.assertTrue(any("no window manager" in l for l in lines), lines)

    def test_rerun_after_boot_completed_does_not_disable(self):
        code, ev, lines = run_start({"package": 1, "window": 1}, booted="1")
        self.assertEqual(code, 0)
        self.assertFalse(any(e.startswith("pm disable") for e in ev), ev)
        self.assertIn("pm enable " + MON, ev)                    # an earlier run cut short may have left it off
        self.assertTrue(ends_enabled(ev))
        self.assertTrue(any("MonitorService not disabled, enabled" in l for l in lines), lines)

    def test_rerun_with_smcservice_up_does_not_disable(self):
        code, ev, lines = run_start({"package": 1, "window": 1, "SmcService": 1})
        self.assertEqual(code, 0)
        self.assertFalse(any(e.startswith("pm disable") for e in ev), ev)
        self.assertIn("pm enable " + MON, ev)                    # an earlier run cut short may have left it off
        self.assertTrue(ends_enabled(ev))
        self.assertTrue(any("MonitorService not disabled, enabled" in l for l in lines), lines)

    def test_normal_path_ends_enabled_and_started(self):
        code, ev, lines = run_start({"package": 1, "window": 1, "SmcService": 3, "activity": 1}, smc=True)
        self.assertEqual(code, 0)
        self.assertIn("pm disable " + MON, ev)
        self.assertTrue(ends_enabled(ev))
        self.assertLess(ev.index("pm enable " + MON), ev.index("am startservice --user 0 -n " + MON))
        self.assertTrue(any("MonitorService started" in l for l in lines), lines)

    def test_smcservice_timeout_ends_enabled_and_started(self):
        code, ev, lines = run_start({"package": 1, "window": 1, "activity": 1}, smc=True)
        self.assertEqual(code, 1)
        self.assertTrue(ends_enabled(ev))
        self.assertLess(ev.index("pm disable " + MON), ev.index("pm enable " + MON))
        self.assertLess(ev.index("pm enable " + MON), ev.index("am startservice --user 0 -n " + MON))
        self.assertTrue(any("SmcService still missing" in l for l in lines), lines)

    def test_rerun_paths_through_smc_end_enabled_and_started(self):
        for after, booted in (({"package": 1, "window": 1, "activity": 1}, "1"),
                              ({"package": 1, "window": 1, "activity": 1, "SmcService": 1}, "")):
            code, ev, _ = run_start(after, booted=booted, smc=True)
            self.assertNotIn("pm disable " + MON, ev)
            self.assertTrue(ends_enabled(ev))
            self.assertIn("am startservice --user 0 -n " + MON, ev)

    def test_every_pm_component_change_comes_after_the_window_wait(self):
        text = "\n".join(l for l in text_of(SCRIPT).splitlines() if not l.lstrip().startswith("#"))
        w = text.index("service check window")
        for m in ("pm disable", "pm enable", "pm uninstall"):
            self.assertLess(w, text.index(m), m)


class Timeouts(unittest.TestCase):
    def assertNever(self, store):
        self.assertEqual(store[("system", "screen_off_timeout")], NEVER)
        self.assertEqual(store[("secure", "screensaver_enabled")], "0")
        self.assertEqual(store[("global", "stay_on_while_plugged_in")], "7")

    def test_close_forces_never_sleep(self):
        for start in ({}, {("global", "customer_screen_saver_timer"): "0", ("system", "screen_off_timeout"): "60000",
                           ("secure", "screensaver_enabled"): "1",
                           ("global", "stay_on_while_plugged_in"): "0"}):
            store, puts, _ = run(start)
            self.assertNever(store)
            self.assertEqual(puts[0], "put global stay_on_while_plugged_in 7")   # never-sleep first

    def test_timed_choice_kept(self):
        store, _, logs = run(timed("3"))
        self.assertEqual(store[("global", "customer_screen_saver_timer")], "3")
        self.assertEqual(store[("system", "screen_off_timeout")], "300000")
        self.assertEqual(store[("secure", "screensaver_enabled")], "1")
        self.assertEqual(store[("secure", "screensaver_components")], DREAM)
        self.assertEqual(store[("global", "stay_on_while_plugged_in")], "0")
        self.assertTrue(any("timed screensaver 3" in l for l in logs))

    def test_odd_value_forces_never_sleep(self):
        for odd in ("9", "-1", "abc", "5"):
            store, _, _ = run(timed(odd))
            self.assertNever(store)

    def test_sleep_and_attentive_always_off(self):
        for start in ({}, timed("0"), timed("2"), timed("9")):
            store, _, _ = run(start)
            self.assertEqual(store[("secure", "sleep_timeout")], "-1")
            self.assertEqual(store[("secure", "attentive_timeout")], "-1")

    def test_timed_arms_the_dream_before_stay_on_goes(self):
        store, puts, _ = run(timed("1", {("secure", "screensaver_enabled"): "0"}))
        self.assertEqual(puts[-1], "put global stay_on_while_plugged_in 0")       # last write, after the dream
        for need in ("put secure screensaver_enabled 1", "put secure screensaver_activate_on_sleep 1",
                     "put secure sleep_timeout -1", "put secure attentive_timeout -1"):
            self.assertIn(need, puts[:-1])
        self.assertEqual(store[("secure", "screensaver_activate_on_sleep")], "1")

    def test_timeout_follows_the_choice_unless_a_timed_value_is_stored(self):
        store, _, _ = run(timed("4", {("system", "screen_off_timeout"): NEVER}))
        self.assertEqual(store[("system", "screen_off_timeout")], "600000")
        store, _, _ = run(timed("2", {("system", "screen_off_timeout"): "1234"}))
        self.assertEqual(store[("system", "screen_off_timeout")], "120000")
        store, _, _ = run(timed("2", {("system", "screen_off_timeout"): "600000"}))   # TvSettings' Daydream list
        self.assertEqual(store[("system", "screen_off_timeout")], "600000")

    def test_empty_or_missing_dream_falls_back_to_the_default(self):
        for comps in ("null", "", "gone.pkg/.Dream"):
            store, puts, _ = run(timed("2", {("secure", "screensaver_components"): comps}))
            self.assertEqual(store[("secure", "screensaver_components")], DREAM)
            self.assertEqual(store[("global", "stay_on_while_plugged_in")], "0")

    def test_stored_dream_list_untouched_when_valid(self):
        two = DREAM + ",other.pkg/.D"
        _, puts, _ = run(timed("2", {("secure", "screensaver_components"): two}))
        self.assertFalse(any("screensaver_components" in p for p in puts))

    def test_no_installed_dream_forces_never_sleep(self):
        store, _, logs = run(timed("3"), pkgs=())
        self.assertNever(store)
        self.assertTrue(any("no dream installed" in l for l in logs))
        store, _, _ = run(timed("3", {("secure", "screensaver_components"): "null",
                                        ("secure", "screensaver_default_component"): "null"}))
        self.assertNever(store)

    def test_no_timeout_guard_in_the_image_forces_never_sleep(self):
        for guard in ("", "0", "true"):
            store, puts, logs = run(timed("3"), guard=guard)
            self.assertNever(store)
            self.assertNotIn("put global stay_on_while_plugged_in 0", puts)
            self.assertTrue(any("no timeout guard" in l for l in logs))

    def test_guard_read_with_getprop_before_any_zero(self):
        code = block()
        self.assertIn("G=$(getprop ro.chroma.timeout_guard)", code)
        self.assertLess(code.index("getprop ro.chroma.timeout_guard"), code.index("stay_on_while_plugged_in 0"))

    def test_guard_marker_set_by_the_image(self):
        mk = text_of(os.path.join(ROOT, "tools", "aosp", "device", "chroma", "chroma_tv_arm.mk"))
        self.assertRegex(mk, r"(?m)^PRODUCT_SYSTEM_PROPERTIES \+= ro\.chroma\.timeout_guard=1$")
        diff = text_of(os.path.join(ROOT, "tools", "aosp", "patches", "frameworks-base.diff"))
        self.assertIn("+    private boolean chromaBedTimeLocked(PowerGroup powerGroup, long time) {", diff)

    def test_prism_checks_the_guard_before_zero(self):
        src = text_of(os.path.join(ROOT, "tools", "aosp", "device", "chroma", "apps", "Prism", "src", "org", "prism",
                                   "projector", "PersonalizationSettings.java"))
        self.assertIn('static final String TIMEOUT_GUARD_PROP = "ro.chroma.timeout_guard";', src)
        self.assertIn('return "1".equals(android.os.SystemProperties.get(TIMEOUT_GUARD_PROP, ""));', src)
        body = src[src.index("public boolean keepAwake(boolean timed)"):]
        body = body[:body.index("\n        }\n")]
        self.assertRegex(body, r"if \(dream != null && !timeoutGuard\(\)\) \{[^}]*dream = null;\s+\}")
        self.assertLess(body.index("!timeoutGuard()"), body.index("if (dream == null) return putGlobalInt"))
        self.assertLess(body.index("if (dream == null) return putGlobalInt"), body.index("putGlobalInt(cr, GLOBAL_STAY_ON, 0)"))

    def test_block_never_sleeps_or_powers_off(self):
        code = "\n".join(l for l in block().splitlines() if not l.lstrip().startswith("#"))
        for bad in ("input keyevent", "svc power", "reboot", "shutdown", "goToSleep", "sleep_timeout 0",
                    "attentive_timeout 0", "powerctl"):
            self.assertNotIn(bad, code)


if __name__ == "__main__":
    unittest.main()
