"""VavaMenu (org.chroma.vavamenu, our own app) is out of the image (user decision); what still needed it lives in Prism.

Pins: VavaMenu is not in PRODUCT_PACKAGES (its sources stay for rollback); no file the image ships names
org.chroma.vavamenu (Prism, compat, our other apps, the framework patch, every PRODUCT_COPY_FILES text file, the
text patch-vava-apks.sh writes into VAVA's ProjectorSettings); the Home stub, the Home forwarding and the recent apps
screen point at Prism; the Interface choices are exactly Prism, Projectivy and the Aptoide TV store.
Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_vavamenu_removed.py -v
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
AOSP = os.path.join(ROOT, "tools", "aosp")
DEVICE = os.path.join(AOSP, "device", "chroma")
APPS = os.path.join(DEVICE, "apps")
PRISM = os.path.join(APPS, "Prism")
SRC = os.path.join(PRISM, "src", "org", "prism", "projector")
MK = os.path.join(DEVICE, "chroma_tv_arm.mk")
PATCH = os.path.join(AOSP, "patch-vava-apks.sh")
FW_DIFF = os.path.join(AOSP, "patches", "frameworks-base.diff")
PROBE = os.path.join(DEVICE, "prebuilt", "chroma-probe.sh")
PKG = "org.chroma.vavamenu"
TEXT = (".java", ".xml", ".kt", ".sh", ".rc", ".txt", ".mk", ".bp", ".diff", ".py", ".kl", ".json", ".flags", ".aidl",
        ".te", ".cil", ".prop", "_contexts")


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def code_lines(text):
    return "\n".join(l for l in text.splitlines() if not l.lstrip().startswith("#"))


def product_packages():
    code = code_lines(read(MK))
    blocks = re.findall(r"PRODUCT_PACKAGES\s*\+?=\s*((?:[^\n]*\\\n)*[^\n]*)", code)
    return set(" ".join(blocks).replace("\\", " ").split())


def text_files(top):
    for d, _, files in os.walk(top):
        for f in files:
            if f.endswith(TEXT):
                yield os.path.join(d, f)


def shipped_text_files():
    """Text sources that end up in the image: our apps in PRODUCT_PACKAGES, compat, sepolicy, framework patches,
    every PRODUCT_COPY_FILES source that is text."""
    packages = product_packages()
    out = []
    for app in os.listdir(APPS):
        if app in packages:
            out += list(text_files(os.path.join(APPS, app)))
    out += list(text_files(os.path.join(AOSP, "compat")))
    out += list(text_files(os.path.join(DEVICE, "sepolicy")))
    out += list(text_files(os.path.join(AOSP, "patches")))
    for src in re.findall(r"(device/chroma/[^\s:\\]+):", code_lines(read(MK))):
        p = os.path.join(AOSP, src)
        if os.path.isfile(p) and p.endswith(TEXT + (".sh",)):
            out.append(p)
    for f in ("Android.bp", "Android.mk", "chroma_tv_arm.mk"):
        out.append(os.path.join(DEVICE, f))
    return out


def projector_settings_branch():
    s = read(PATCH)
    start = s.index("if [ $app = ProjectorSettings ]; then")
    return s[start:s.index("home stub now opens", start)]


class VavaMenuOutOfTheImage(unittest.TestCase):
    def test_not_installed(self):
        self.assertNotIn("VavaMenu", product_packages())

    def test_reason_in_the_mk(self):
        comments = "\n".join(l for l in read(MK).splitlines() if l.lstrip().startswith("#"))
        self.assertIn("VavaMenu (", comments)

    def test_sources_kept_for_rollback(self):
        self.assertTrue(os.path.isfile(os.path.join(APPS, "VavaMenu", "Android.bp")))

    def test_no_shipped_file_names_it(self):
        files = shipped_text_files()
        self.assertTrue(any(f.endswith("PersonalizationInterfaceActivity.java") for f in files), "Prism scanned")
        self.assertTrue(any(f.endswith("chroma-probe.sh") for f in files), "copy files scanned")
        hits = [os.path.relpath(f, ROOT) for f in files
                if os.sep + "VavaMenu" + os.sep not in f and PKG in read(f)]
        self.assertEqual(hits, [])

    def test_projector_settings_stub_patch_names_prism(self):
        branch = projector_settings_branch()
        self.assertNotIn(PKG, branch)
        self.assertIn("/compat/hook-home-stub.py", branch)
        hook = read(os.path.join(AOSP, "compat", "hook-home-stub.py"))
        self.assertIn("NEW_CLS = '\"org.prism.projector.HomeForwarder\"'", hook)
        self.assertIn("NEW_PKG = '\"org.prism.projector\"'", hook)
        self.assertIn('"android.settings.SETTINGS"', hook)


class HomeMovedIntoPrism(unittest.TestCase):
    def setUp(self):
        self.manifest = read(os.path.join(PRISM, "AndroidManifest.xml"))

    def test_forwarder_in_prism(self):
        a = re.search(r'<activity android:name="\.HomeForwarder"[^>]*>', self.manifest)
        self.assertIsNotNone(a)
        self.assertIn('android:exported="true"', a.group(0))
        self.assertIn("Theme.NoDisplay", a.group(0))
        boot = read(os.path.join(SRC, "BootHomeActivity.java"))
        self.assertIn("HomeForwarder.forward(app)", boot)
        fwd = read(os.path.join(SRC, "HomeForwarder.java"))
        self.assertIn("HomeForward.decide(", fwd)
        self.assertIn("HomeChoice.migrate(", fwd)

    def test_recents_in_prism(self):
        a = re.search(r'<activity android:name="\.RecentsActivity"[^>]*>(.*?)</activity>', self.manifest, re.S)
        self.assertIsNotNone(a)
        self.assertIn('android:name="org.prism.projector.RECENTS"', a.group(1))
        diff = read(FW_DIFF)
        self.assertIn('+                        startActivityAsUser(new Intent("org.prism.projector.RECENTS")', diff)
        self.assertIn('+                                .setPackage("org.prism.projector")', diff)

    def test_privileged_permissions_listed(self):
        priv = read(os.path.join(PRISM, "etc", "privapp-permissions-prism.xml"))
        for p in ("INSTALL_PACKAGES", "MANAGE_USERS", "START_TASKS_FROM_RECENTS", "FORCE_STOP_PACKAGES"):
            self.assertIn('android:name="android.permission.%s"' % p, self.manifest, p)
            self.assertIn('name="android.permission.%s"' % p, priv, p)

    def test_boot_jobs_moved_to_probe(self):
        probe = read(PROBE)
        self.assertIn("vava_apps_boot() {", probe)
        booted = probe[probe.index("booted)"):probe.index("down)")]
        self.assertLess(booted.index("    prism_setup\n"), booted.index("    vava_apps_boot"))
        for want in ("eshare_device_name", "eshare_airplay_mode", "SYSTEM_ALERT_WINDOW", "com.ecloud.eairplay"):
            self.assertIn(want, probe, want)

    def test_probe_popup_appops_exact(self):
        probe = read(PROBE)
        body = probe[probe.index("vava_apps_boot() {"):]
        body = body[:body.index("\n}\n")]
        m = re.search(r"for p in ((?:[^;]|\\\n)*?); do", body)
        self.assertIsNotNone(m)
        pkgs = m.group(1).replace("\\", " ").split()
        self.assertEqual(pkgs, ["com.ecloud.eairplay", "com.ecloud.emedia", "com.ecloud.eshare.server",
                                "com.airoha.ble.hid", "cn.zeasn.sunvalley.mtk9669.vstoresubclient"])
        self.assertNotIn("*", m.group(1))
        ops = re.findall(r"appops set (\S+) (\S+) (\S+)", body)
        self.assertEqual(ops, [("$p", "SYSTEM_ALERT_WINDOW", "allow")])
        self.assertIn("pm path $p >/dev/null 2>&1 || continue", body)


def java_code(path):
    """Java source without comments."""
    return re.sub(r"/\*.*?\*/|//[^\n]*", "", read(path), flags=re.S)


class NoHomeLoop(unittest.TestCase):
    def test_forwarder_starts_explicit_targets_only(self):
        code = java_code(os.path.join(SRC, "HomeForwarder.java"))
        intents = re.findall(r"new Intent\(([^;]*?)\)(?=[.;)])", code)
        self.assertTrue(intents)
        allowed = ('Intent.ACTION_MAIN).setComponent(PRISM_HOME', 'Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)'
                   '.setComponent(cn', 'c, PersonalizationInterfaceActivity.class', 'Settings.ACTION_SETTINGS',
                   # a query, not a start: Projectivy's HOME activity, resolved to an explicit component
                   'resolveActivity(newIntent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)'
                   '.setPackage(HomeScreens.PROJECTIVY_PKG),0)')
        for stmt in re.findall(r"[^;{}]*new Intent\([^;]*;", code):
            flat = re.sub(r"\s+", "", stmt)
            self.assertTrue(any(re.sub(r"\s+", "", a) in flat for a in allowed), stmt)
        for bad in ("BootHomeActivity.class", "HomeForwarder.class", "HomeActivity.class"):
            self.assertNotIn(bad, code)
        # the only CATEGORY_HOME intent carries an explicit component (Projectivy's resolved one) or is a query
        for stmt in re.findall(r"[^;]*CATEGORY_HOME[^;]*;", code):
            self.assertTrue("setComponent(" in stmt or "setPackage(" in stmt, stmt)

    def test_failed_starts_respect_prism_failing(self):
        code = java_code(os.path.join(SRC, "HomeForwarder.java"))
        sw = code[code.index("switch (a)"):code.index("static String migrated")]
        self.assertNotIn("start(c, prismHome()) || fallback(c)", sw.split("default:")[0])
        self.assertEqual(sw.split("default:")[0].count("startFailed(c, failing)"), 3)
        helper = code[code.index("static boolean startFailed"):]
        self.assertIn("HomeForward.whenStartFailed(failing) == HomeForward.Action.FALLBACK) return fallback(c)", helper)

    def test_question_crash_guard(self):
        code = java_code(os.path.join(SRC, "HomeForwarder.java"))
        self.assertIn("Settings.Global.putInt(cr, HomeForward.ASK_STARTS, askStarts + 1)", code)
        act = java_code(os.path.join(SRC, "PersonalizationInterfaceActivity.java"))
        resume = act[act.index("protected void onResume()"):]
        self.assertIn("Settings.Global.putInt(getContentResolver(), HomeForward.ASK_STARTS, 0)", resume)
        # cleared in both modes (not inside an "if (first)")
        before = resume[:resume.index("HomeForward.ASK_STARTS, 0)")]
        self.assertNotIn("if (first", before)


class RecentsNeverStopsProtectedApps(unittest.TestCase):
    def test_deny_list_pinned(self):
        core = read(os.path.join(PRISM, "core", "org", "prism", "projector", "core", "RecentsStop.java"))
        m = re.search(r"PROTECTED = \{(.*?)\};", core, re.S)
        self.assertEqual(re.findall(r'"([^"]+)"', m.group(1)),
                         ["com.mediatek.wwtv.tvcenter", "com.smc.", "com.zeasn.", "com.mediatek.", "com.ecloud."])
        self.assertIn("FIRST_APPLICATION_UID = 10000", core)
        self.assertIn('SELF = "org.prism.projector"', core)

    def test_force_stop_only_through_the_rule(self):
        code = java_code(os.path.join(SRC, "RecentsActivity.java"))
        self.assertEqual(code.count("forceStopPackage("), 1)
        close = code[code.index("private void close("):code.index("private boolean mayForceStop(")]
        self.assertLess(close.index("removeTask(taskId)"), close.index("if (!mayForceStop(p))"))
        self.assertLess(close.index("if (!mayForceStop(p))"), close.index("forceStopPackage(p)"))
        rule = code[code.index("private boolean mayForceStop("):]
        self.assertIn("RecentsStop.mayForceStop(p, true, (ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0, ai.uid)",
                      rule)
        for src in os.listdir(SRC):
            if src != "RecentsActivity.java":
                self.assertNotIn("forceStopPackage(", java_code(os.path.join(SRC, src)), src)


class Downloads(unittest.TestCase):
    def setUp(self):
        self.code = java_code(os.path.join(SRC, "HomeDownloads.java"))

    def test_signer_pins(self):
        self.assertIn('PROJECTIVY_SIGNER =\n            "F6697BF4082EE97511E4DE07863193884A015B7AB5860430321BDA1042B0AADD"',
                      self.code)
        self.assertIn('APTOIDE_SIGNER =\n            "73534D45C1345A4783C7EFF2CF6038551AB5FDF09673F32C68C3B0864BAA80E4"',
                      self.code)
        for pkg, pin in (("PROJECTIVY_PKG", "PROJECTIVY_SIGNER"), ("APTOIDE_PKG", "APTOIDE_SIGNER")):
            check = "checkSigner(c, apk, %s, %s)" % (pkg, pin)
            self.assertEqual(self.code.count(check), 1, check)
            i = self.code.index(check)
            tail = self.code[i:]
            self.assertLess(tail.index("if (why != null) return why;"), tail.index("install(c, apk, %s)" % pkg))
        self.assertEqual(self.code.count("install(c, apk,"), 2)
        self.assertNotRegex(self.code, r"\b(PROJECTIVY|APTOIDE)_CERT\b")

    def test_one_download_at_a_time(self):
        start = self.code[self.code.index("static boolean start("):]
        self.assertIn("if (running != null) return false;", start[:start.index("new Thread(")])
        act = java_code(os.path.join(SRC, "PersonalizationInterfaceActivity.java"))
        self.assertNotIn("new Thread(", act)
        self.assertIn("HomeDownloads.start(this, what, downloads)", act)
        self.assertIn("HomeDownloads.detach(downloads)", act)
        # the Projectivy choice is stored by the download itself, so Home meanwhile loses nothing
        self.assertIn("if (err == null) apply(app, HomeChoice.PROJECTIVY);", start)
        # the running flag is released in a finally: a crashed download never blocks the next one
        fin = start[start.index("} finally {"):start.index('"prism-home-download"')]
        self.assertIn("running = null;", fin)
        self.assertEqual(self.code.count("running = null;"), 1)

    def test_failed_write_abandons_the_session(self):
        inst = self.code[self.code.index("private static String install("):]
        self.assertIn("if (!committed) abandon(pi, id);", inst)
        self.assertLess(inst.index("s.commit("), inst.index("committed = true;"))


# Permissions Prism declared for the VavaMenu move, each with the call that needs it.
MOVED_PERMISSIONS = {
    "INSTALL_PACKAGES": ("HomeDownloads.java", "getPackageInstaller()"),
    "MANAGE_USERS": ("HomeDownloads.java", "setApplicationHiddenSettingAsUser("),
    "GRANT_RUNTIME_PERMISSIONS": ("HomeDownloads.java", "grantRuntimePermission("),
    "START_TASKS_FROM_RECENTS": ("RecentsActivity.java", "startActivityFromRecents("),
    "REMOVE_TASKS": ("RecentsActivity.java", "removeTask("),
    "FORCE_STOP_PACKAGES": ("RecentsActivity.java", "forceStopPackage("),
    "REORDER_TASKS": ("HomeForwarder.java", "moveTaskToFront("),
}


class PermissionAudit(unittest.TestCase):
    def test_each_moved_permission_is_used(self):
        manifest = read(os.path.join(PRISM, "AndroidManifest.xml"))
        for perm, (f, call) in MOVED_PERMISSIONS.items():
            self.assertIn('<uses-permission android:name="android.permission.%s" />' % perm, manifest, perm)
            self.assertIn(call, java_code(os.path.join(SRC, f)), perm)

    def test_no_unused_task_permission(self):
        manifest = read(os.path.join(PRISM, "AndroidManifest.xml"))
        priv = read(os.path.join(PRISM, "etc", "privapp-permissions-prism.xml"))
        for gone in ("MANAGE_ACTIVITY_TASKS",):
            self.assertNotIn(gone, manifest)
            self.assertNotIn(gone, priv)


class InterfaceChoices(unittest.TestCase):
    def test_exactly_prism_projectivy_aptoide(self):
        act = read(os.path.join(SRC, "PersonalizationInterfaceActivity.java"))
        rows = re.findall(r"(?:choiceRow\(|PersonalizationUi\.Row\(this, getString\()R\.string\.(\w+)", act)
        self.assertEqual(rows, ["home_choice_prism", "home_choice_projectivy", "home_store_aptoide"])
        code = re.sub(r"/\*.*?\*/|//[^\n]*", "", act, flags=re.S).lower()
        self.assertNotRegex(code, r'"vava"|home_choice_vava|vava_home')
        self.assertNotIn(PKG, act)

    def test_core_choices(self):
        core = read(os.path.join(PRISM, "core", "org", "prism", "projector", "core", "HomeChoice.java"))
        self.assertIn("CHOICES = {PRISM, PROJECTIVY}", core)
        self.assertIn('PRISM = "prism"', core)
        self.assertIn('PROJECTIVY = "projectivy"', core)

    def test_no_vava_home_string(self):
        for d in os.listdir(os.path.join(PRISM, "res")):
            if not d.startswith("values"):
                continue
            for f in os.listdir(os.path.join(PRISM, "res", d)):
                if f.endswith(".xml"):
                    self.assertNotRegex(read(os.path.join(PRISM, "res", d, f)), r'name="home_choice_vava"', d + "/" + f)


if __name__ == "__main__":
    unittest.main()
