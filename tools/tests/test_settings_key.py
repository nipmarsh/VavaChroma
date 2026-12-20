"""The remote's settings key opens Prism's settings menu, not VAVA's GFSettings (com.smc.gf.setting).

Pins: the framework patch (frameworks-base.diff) starts no GFSettings component and sends no
FINISH_GFSETTINGS_BROADCAST; the only GFSettings name left in it is the launcher hide list. chromaVavaKey opens
org.prism.projector/.MainActivity and, when that menu is on top, sends the close action Prism's MainActivity listens
for (registered not exported, so only Prism and the system reach it). Every hunk header of the diff matches its body.
Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_settings_key.py -v
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
AOSP = os.path.join(ROOT, "tools", "aosp")
FW_DIFF = os.path.join(AOSP, "patches", "frameworks-base.diff")
PRISM = os.path.join(AOSP, "device", "chroma", "apps", "Prism")
MAIN = os.path.join(PRISM, "src", "org", "prism", "projector", "MainActivity.java")
MANIFEST = os.path.join(PRISM, "AndroidManifest.xml")
CLOSE = "org.prism.projector.action.CLOSE_SETTINGS"


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def added_lines(diff):
    return [l[1:] for l in diff.splitlines() if l.startswith("+") and not l.startswith("+++")]


def vava_key_method(diff):
    body = "\n".join(added_lines(diff))
    m = re.search(r"private boolean chromaVavaKey\(.*?\n    }\n", body, re.S)
    if not m:
        raise AssertionError("chromaVavaKey not found in frameworks-base.diff")
    return m.group(0)


class SettingsKey(unittest.TestCase):
    def setUp(self):
        self.diff = read(FW_DIFF)

    def test_no_gfsettings_component(self):
        added = "\n".join(added_lines(self.diff))
        self.assertNotIn("com.smc.gf.setting.", added)
        self.assertNotIn("FINISH_GFSETTINGS_BROADCAST", added)
        self.assertNotIn("SettingFragment", added)
        self.assertNotRegex(added, r'(setClassName|ComponentName)\(\s*"com\.smc\.gf\.setting"')
        # the one allowed mention: the launcher hide list (a package name, not a component)
        mentions = [l for l in added_lines(self.diff) if "com.smc.gf.setting" in l]
        self.assertEqual(len(mentions), 1, mentions)
        self.assertIn('"com.android.systemui", "com.smc.gf.setting"', mentions[0])

    def test_key_opens_prism_settings(self):
        added = "\n".join(added_lines(self.diff))
        self.assertRegex(added, r'CHROMA_PRISM_SETTINGS = new ComponentName\(\s*"org\.prism\.projector",\s*'
                                r'"org\.prism\.projector\.MainActivity"\)')
        method = vava_key_method(self.diff)
        self.assertIn(".setComponent(CHROMA_PRISM_SETTINGS)", method)
        self.assertIn("catch (RuntimeException e)", method)    # a missing Prism never takes system_server down
        self.assertIn('chromaVavaBroadcast("com.zeasn.avscore.action.KEY_SETTING")', method)

    def test_second_press_closes_prism_menu(self):
        added = "\n".join(added_lines(self.diff))
        self.assertIn('CHROMA_PRISM_CLOSE_SETTINGS =\n            "%s"' % CLOSE, added)
        method = vava_key_method(self.diff)
        self.assertRegex(method, r'new Intent\(CHROMA_PRISM_CLOSE_SETTINGS\)\s*\.setPackage\("org\.prism\.projector"\)')
        self.assertIn("!CHROMA_PRISM_POWER_MENU.equals(top.topActivity)", method)

    def test_prism_main_activity_listens(self):
        main = read(MAIN)
        self.assertIn('ACTION_CLOSE = "%s"' % CLOSE, main)
        self.assertIn("registerReceiver(closeReceiver, new IntentFilter(ACTION_CLOSE), Context.RECEIVER_NOT_EXPORTED)",
                      main)
        self.assertIn("unregisterReceiver(closeReceiver)", main)
        self.assertIn("finishAndRemoveTask()", main)
        self.assertRegex(read(MANIFEST), r'<activity android:name="\.MainActivity" android:exported="true"')

    def test_hunk_headers_match_bodies(self):
        lines = self.diff.split("\n")
        offset = 0
        for i, l in enumerate(lines):
            if l.startswith("diff --git"):
                offset = 0
            m = re.match(r"^@@ -(\d+),(\d+) \+(\d+),(\d+) @@", l)
            if not m:
                continue
            old_start, old_n, new_start, new_n = map(int, m.groups())
            o = n = 0
            for t in lines[i + 1:]:
                if t.startswith(("@@", "diff --git")):
                    break
                if t.startswith("-"):
                    o += 1
                elif t.startswith("+"):
                    n += 1
                elif t.startswith(" "):
                    o += 1
                    n += 1
            self.assertEqual((o, n), (old_n, new_n), "line %d: %s" % (i + 1, l))
            self.assertEqual(new_start, old_start + offset, "line %d: %s" % (i + 1, l))
            offset += n - o


if __name__ == "__main__":
    unittest.main()
