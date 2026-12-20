"""Boot probe, Prism first setup part (chroma-probe.sh prism_setup): same rule as SetupDone.existingOwner,
SetupActivity enabled while setup is not done and disabled when done; GFBootWizard gone from the image."""
import os
import re
import subprocess
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "aosp", "device", "chroma")
PROBE = os.path.join(ROOT, "prebuilt", "chroma-probe.sh")
SA = "org.prism.projector/.SetupActivity"


def probe_text():
    return open(PROBE).read()


def function_body():
    m = re.search(r"^prism_setup\(\) \{\n(.*?)^\}\n", probe_text(), re.S | re.M)
    assert m, "prism_setup() not found"
    return m.group(0)


def run(settings, pm_fails=False):
    """Runs prism_setup with stub settings/pm/log; returns (settings after, pm calls, log lines)."""
    with tempfile.TemporaryDirectory() as t:
        store = os.path.join(t, "store")
        with open(store, "w") as f:
            for k, v in settings.items():
                f.write("%s=%s\n" % (k, v))
        script = """
store=%s
settings() {
  if [ "$1" = get ]; then v=$(grep "^$3=" $store | cut -d= -f2-); echo "${v:-null}"
  else { grep -v "^$3=" $store; echo "$3=$4"; } > $store.new; mv $store.new $store; fi
}
pm() { echo "pm $*" >> %s/pm; %s }
input() { echo "input $*" >> %s/pm; }
log() { echo "$*" >> %s/log; }
%s
prism_setup; exit 0
""" % (store, t, ("echo 'Exception: Shell cannot change component state' >&2; return 1;" if pm_fails else ""), t, t, function_body())
        r = subprocess.run(["sh", "-c", script], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        after = {}
        for l in open(store):
            k, v = l.rstrip("\n").split("=", 1)
            after[k] = v
        rd = lambda n: open(os.path.join(t, n)).read().splitlines() if os.path.exists(os.path.join(t, n)) else []
        return after, rd("pm"), rd("log")


class ProbeSetupTest(unittest.TestCase):
    def test_existing_owner_is_marked_done_and_setup_disabled(self):
        after, pm, log = run({"general_language": "de-DE"})
        self.assertEqual(after["prism_setup_done"], "1")
        self.assertIn("pm disable " + SA, pm)
        self.assertNotIn("pm enable " + SA, pm)
        self.assertTrue(any("existing owner" in l for l in log))

    def test_step_set_means_setup_is_in_progress(self):
        after, pm, _ = run({"general_language": "de-DE", "prism_setup_step": "network"})
        self.assertNotIn("prism_setup_done", after)
        self.assertIn("pm enable " + SA, pm)

    def test_new_owner_without_language_gets_setup(self):
        after, pm, _ = run({})
        self.assertNotIn("prism_setup_done", after)
        self.assertIn("pm enable " + SA, pm)
        self.assertNotIn("pm disable " + SA, pm)

    def test_done_stays_done(self):
        after, pm, _ = run({"prism_setup_done": "1"})
        self.assertIn("pm disable " + SA, pm)
        self.assertNotIn("pm enable " + SA, pm)

    def test_done_zero_is_not_done_and_not_existing_owner(self):
        after, pm, _ = run({"prism_setup_done": "0", "general_language": "fr-FR"})
        self.assertEqual(after["prism_setup_done"], "0")
        self.assertIn("pm enable " + SA, pm)

    def test_vava_wizard_kept_disabled_and_no_key_sent(self):
        _, pm, _ = run({})
        self.assertIn("pm disable com.smc.gf.bootwizard/.MainActivity", pm)
        self.assertFalse(any(l.startswith("input") for l in pm))
        code = "\n".join(l for l in probe_text().splitlines() if not l.lstrip().startswith("#"))
        self.assertNotIn("keyevent", code)

    def test_literal_null_stored_counts_as_unset(self):
        after, pm, _ = run({"prism_setup_done": "null", "prism_setup_step": "null", "general_language": "null"})
        self.assertEqual(after["prism_setup_done"], "null")
        self.assertIn("pm enable " + SA, pm)
        after, pm, _ = run({"prism_setup_done": "null", "prism_setup_step": "null", "general_language": "ja-JP"})
        self.assertEqual(after["prism_setup_done"], "1")
        self.assertIn("pm disable " + SA, pm)

    def test_failed_pm_is_logged_not_claimed(self):
        _, _, log = run({"prism_setup_done": "1"}, pm_fails=True)
        self.assertTrue(any("FAILED" in l and "Shell cannot change" in l for l in log), log)
        self.assertFalse(any("SetupActivity disabled" in l for l in log), log)
        _, _, log = run({}, pm_fails=True)
        self.assertTrue(any("pm enable" in l and "FAILED" in l for l in log), log)
        self.assertFalse(any("SetupActivity enabled" in l for l in log), log)

    def test_successful_pm_is_logged(self):
        _, _, log = run({"prism_setup_done": "1"})
        self.assertIn("setup: done, SetupActivity disabled", log)
        _, _, log = run({})
        self.assertIn("setup: not done, SetupActivity enabled", log)

    def test_booted_calls_it(self):
        text = probe_text()
        arm = text[text.index("\nbooted)"):text.index("\ndown)")]
        self.assertIn("\n    prism_setup\n", arm)
        self.assertLess(arm.index("\n    prism_setup\n"), arm.index('log "booted"'))


SETUP_DONE_JAVA = os.path.join(ROOT, "apps", "Prism", "core", "org", "prism", "projector", "core", "SetupDone.java")


class ParityTest(unittest.TestCase):
    """The probe's existing-owner keys and rule must stay the ones of SetupDone.java (BootHomeActivity uses the Java rule)."""

    def java(self):
        src = open(SETUP_DONE_JAVA).read()
        keys = dict(re.findall(r'static final String (\w+) = "([^"]+)";', src))
        m = re.search(r"static boolean existingOwner\(.*?\{(.*?)\n    \}", src, re.S)
        self.assertIsNotNone(m)
        return keys, m.group(1)

    def test_same_key_names(self):
        keys, _ = self.java()
        body = function_body()
        got = set(re.findall(r"settings get global ([\w]+)", body))
        self.assertEqual(got, {keys["DONE"], keys["STEP"], keys["LANGUAGE"]})
        self.assertIn("settings put global %s 1" % keys["DONE"], body)

    def test_same_rule(self):
        keys, rule = self.java()
        # Java: DONE == null && STEP == null && LANGUAGE != null
        self.assertEqual(re.findall(r"(\w+)\) (==|!=) null", rule), [("DONE", "=="), ("STEP", "=="), ("LANGUAGE", "!=")])
        for done, step, lang in ((None, None, "de-DE"), (None, None, None), (None, "network", "de-DE"),
                                 ("0", None, "de-DE"), ("1", None, "de-DE"), (None, "language", None)):
            java_owner = done is None and step is None and lang is not None
            st = {}
            if done is not None: st[keys["DONE"]] = done
            if step is not None: st[keys["STEP"]] = step
            if lang is not None: st[keys["LANGUAGE"]] = lang
            after, _, _ = run(st)
            shell_owner = done is None and after.get(keys["DONE"]) == "1"
            self.assertEqual(shell_owner, java_owner, (done, step, lang))


class ImageTest(unittest.TestCase):
    def test_gfbootwizard_not_in_mk_or_bp_modules(self):
        mk = open(os.path.join(ROOT, "chroma_tv_arm.mk")).read()
        bp = open(os.path.join(ROOT, "Android.bp")).read()
        mk_code = "\n".join(l for l in mk.splitlines() if not l.lstrip().startswith("#"))
        bp_code = "\n".join(l for l in bp.splitlines() if not l.lstrip().startswith("//"))
        self.assertNotIn("GFBootWizard", mk_code)
        self.assertNotIn("GFBootWizard", bp_code)
        self.assertIn("GFBootWizard", bp)  # the comment saying why


if __name__ == "__main__":
    unittest.main()
