"""Help answer 12: Settings > Toolbox (Prism's own text, 2026-12-20), in all ten languages, with its animation's
storyboard and capture steps, and the Toolbox in the user docs. Nothing touches the projector."""
import json
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import PRISM, RES, ROOT, read, strings  # noqa: E402

LOCALES = ["values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-pt",
           "values-zh-rCN", "values-zh-rTW"]
HELP = os.path.join(PRISM, "src", "org", "prism", "projector", "AboutHelpActivity.java")
ANIMS = os.path.join(ROOT, "tools", "help-anims")

EN_Q = "What is in the Toolbox?"
EN_A = ("Open Settings > Toolbox, for app developers and for solving problems. Developer options turns on "
        "Android's options for app developers and opens them. Network debugging lets a computer on your network "
        "connect with ADB; turn it on only while you need it, it turns off at every restart. IP address shows the "
        "projector's address on your network.")


def names(folder):
    """Every string of one locale folder."""
    out = {}
    for f in sorted(os.listdir(os.path.join(RES, folder))):
        if f.endswith(".xml") and f.startswith("strings"):
            out.update(strings(os.path.join(RES, folder, f)))
    return out


class HelpToolboxText(unittest.TestCase):
    def test_english_exact(self):
        en = strings(os.path.join(RES, "values", "strings_about.xml"))
        self.assertEqual(en["about_help_q12"], EN_Q)
        self.assertEqual(en["about_help_a12"], EN_A)

    def test_every_locale_names_the_screens_as_they_show(self):
        # the path and the two rows use each locale's own labels: Settings > Toolbox, Developer options, Network
        # debugging, IP address (the Toolbox screen's rows; IP address added 2026-12-20)
        for folder in LOCALES:
            n = names(folder)
            q, a = n.get("about_help_q12", ""), n.get("about_help_a12", "")
            self.assertTrue(q.strip() and a.strip(), folder)
            self.assertIn(n["top_toolbox"], q, folder)
            self.assertIn(n["home_settings"] + " > " + n["top_toolbox"], a, folder)
            self.assertIn(n["tb_row_developer"], a, folder)
            self.assertIn(n["tb_row_netadb"], a, folder)
            self.assertIn(n["tb_row_address"], a, folder)
            self.assertIn("ADB", a, folder)

    def test_translated(self):
        en = strings(os.path.join(RES, "values", "strings_about.xml"))
        for folder in LOCALES[1:]:
            t = strings(os.path.join(RES, folder, "strings_about.xml"))
            self.assertNotEqual(t["about_help_q12"], en["about_help_q12"], folder)
            self.assertNotEqual(t["about_help_a12"], en["about_help_a12"], folder)

    def test_no_forbidden_or_invented_words(self):
        # no eShare/WPS; no remote-key hints or project links (the answer says where, what and when, like the others)
        for folder in LOCALES:
            t = strings(os.path.join(RES, folder, "strings_about.xml"))
            for v in (t["about_help_q12"], t["about_help_a12"]):
                self.assertNotRegex(v, r"(?i)eshare|wps|github|http|5555|192\.168", folder)

    def test_same_length_as_the_other_answers(self):
        # Help's answers are short: at most the longest existing answer + 45 % (this one names three rows)
        for folder in LOCALES:
            t = strings(os.path.join(RES, folder, "strings_about.xml"))
            others = [len(t["about_help_a%d" % i]) for i in range(1, 11) if "about_help_a%d" % i in t]
            self.assertLessEqual(len(t["about_help_a12"]), max(others) * 1.45, folder)

    def test_format_and_escapes(self):
        for folder in LOCALES:
            raw = read(os.path.join(RES, folder, "strings_about.xml"))
            for name in ("about_help_q12", "about_help_a12"):
                m = re.search(r'<string name="%s">(.*?)</string>' % name, raw)
                self.assertTrue(m, "%s %s" % (folder, name))
                self.assertNotRegex(m.group(1), r"(?<!\\)'", "%s %s: unescaped apostrophe" % (folder, name))
                self.assertNotIn("%", m.group(1), "%s %s" % (folder, name))

    def test_help_lists_it_last(self):
        h = read(HELP)
        q = re.search(r"QUESTIONS = \{(.*?)\};", h, re.S).group(1)
        a = re.search(r"ANSWERS = \{(.*?)\};", h, re.S).group(1)
        qs = re.findall(r"about_help_q(\d+)", q)
        as_ = re.findall(r"about_help_a(\d+)", a)
        self.assertEqual(qs, [str(i) for i in range(1, 13)])
        self.assertEqual(as_, qs)


class HelpToolboxAnimation(unittest.TestCase):
    def test_storyboard_walks_settings_to_the_toolbox_rows(self):
        board = json.loads(read(os.path.join(ANIMS, "storyboards.json")))
        a12 = next(a for a in board["answers"] if a["id"] == "a12")
        rings = [(s.get("shot"), (s.get("focus") or {}).get("text")) for s in a12["steps"]]
        self.assertEqual(rings[0], ("settings-toolbox.png", "Image"))
        self.assertIn(("settings-toolbox.png", "Toolbox"), rings)
        self.assertEqual(rings[-3:], [("toolbox.png", "Developer options"), ("toolbox.png", "Network debugging"),
                                      ("toolbox.png", "IP address")])
        self.assertIn("IP address", next(s for s in a12["steps"] if s.get("shot") == "toolbox.png")["capture"])
        keys = [k for s in a12["steps"] for k in s.get("key", [])]
        self.assertEqual(set(keys), {"DOWN", "OK"})            # moves and opens; nothing is turned on

    def test_capture_is_read_only(self):
        cap = read(os.path.join(ANIMS, "capture.sh"))
        self.assertRegex(cap, r"SCREENS=\"[^\"]*\bsettings-toolbox toolbox\"")
        # A release build refuses the hooks: 7 x DOWN to Settings' last row, one OK that opens the Toolbox, then only
        # BACK, so none of the Toolbox's own rows is ever acted on.
        tb = re.search(r"^\s*toolbox\)(.*?);;", cap, re.M | re.S).group(1)
        self.assertIn(".MainActivity", tb)
        self.assertIn("for k in 1 2 3 4 5 6 7; do key DPAD_DOWN; done", tb)
        self.assertEqual(re.findall(r"key (\w+)", tb), ["DPAD_DOWN", "ENTER", "BACK", "BACK"])
        self.assertRegex(tb, r"key ENTER; shot toolbox; key BACK")
        st = re.search(r"^\s*settings-toolbox\)(.*?);;", cap, re.M).group(1)
        self.assertEqual(re.findall(r"key (\w+)", st), ["BACK"])

    def test_missing_clip_is_explained(self):
        clip = os.path.join(PRISM, "res", "raw", "help_a12.mp4")
        if not os.path.exists(clip):
            todo = read(os.path.join(ANIMS, "TODO.md"))
            self.assertRegex(todo, r"\*\*a12\*\*: ")
            self.assertIn("`toolbox.png`", todo)


class ToolboxInDocs(unittest.TestCase):
    def test_user_docs_name_the_toolbox(self):
        for rel in ("README.md", "docs/README-USB.txt", "docs/release/RELEASE-NOTES-1.0.0.md"):
            t = read(os.path.join(ROOT, rel))
            self.assertIn("Settings > Toolbox", t, rel)
            self.assertIn("Network debugging".lower(), t.lower(), rel)
            self.assertIn("IP address", t, rel)
            self.assertRegex(t, r"(?i)off again at every restart|turns off again at every restart", rel)

    def test_docs_tell_the_two_toolboxes_apart(self):
        for rel in ("README.md", "docs/README-USB.txt", "docs/release/RELEASE-NOTES-1.0.0.md"):
            t = read(os.path.join(ROOT, rel))
            self.assertIn("Chroma Toolbox", t, rel)
            self.assertRegex(t, r"Android 9", rel)

    def test_no_forbidden_words_added(self):
        for rel in ("docs/README-USB.txt", "docs/release/RELEASE-NOTES-1.0.0.md"):
            self.assertNotRegex(read(os.path.join(ROOT, rel)), r"(?i)eshare|\bwps\b", rel)


if __name__ == "__main__":
    unittest.main()
