"""The cooling screen before the update's and the factory reset's restart (CoolDownGate, user decision 2026-12-18):
its texts in all 10 locales, the user's English and French exactly, and the screen's wiring (no button, no hint).
User 2026-12-19: fans at full speed and the picture dimmed during the cooling, said on a banner (a dark-glass pill,
cooldown_body) that is part of the cooling panel and stays from the moment the cooling starts until it ends.
Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools.tests.test_cooldown_texts -v
"""
import os
import re
import unittest

import sys  # noqa: E402
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import LOCALES, RES, SRC, read, strings

APPROVED = {   # the user's texts, 2026-12-18
    "cooldown_title_update": "Cooling down before the update",
    "cooldown_title_reset": "Cooling down before the reset",
    "cooldown_body": "The fans run at full speed to cool the projector down: this noise is normal. "
                     "The picture is dimmed for a moment. It restarts by itself when it's ready.",
    "cooldown_temps": "Now %1$d °C · Target %2$d °C",      # asked 2026-12-23
    # after an update's restart, asked 2026-12-25 (BootCoolCard)
    "cooldown_title_after": "Cooling down after the update",
    "cooldown_after_body": "The fans run at full speed to cool the projector down: this noise is normal. "
                           "It stops by itself.",
}
FRENCH = {
    "cooldown_title_update": "Refroidissement avant la mise à jour",
    "cooldown_title_reset": "Refroidissement avant la réinitialisation",
    "cooldown_body": "Les ventilateurs tournent à pleine vitesse pour refroidir le projecteur : ce bruit est normal. "
                     "L'image est assombrie un moment. Il redémarre tout seul dès qu'il est prêt.",
    "cooldown_temps": "Actuelle : %1$d °C · Cible : %2$d °C",
    "cooldown_title_after": "Refroidissement après la mise à jour",
    "cooldown_after_body": "Les ventilateurs tournent à pleine vitesse pour refroidir le projecteur : ce bruit est "
                           "normal. Il s'arrête tout seul.",
}
GATE = os.path.join(SRC, "CoolDownGate.java")


def texts(folder):
    return strings(os.path.join(RES, folder, "strings_cooldown.xml"))


class CoolDownTexts(unittest.TestCase):
    def test_english_exact(self):
        self.assertEqual(texts("values"), APPROVED)

    def test_french_exact(self):
        self.assertEqual(texts("values-fr"), FRENCH)

    def test_all_locales_same_keys_translated(self):
        for folder in LOCALES:
            t = texts(folder)
            self.assertEqual(set(t), set(APPROVED), folder)
            for name, value in t.items():
                self.assertTrue(value.strip(), "%s %s" % (folder, name))
                self.assertLessEqual(len(value), 200 if name.endswith("_body") else 120, "%s %s" % (folder, name))
                if folder != "values":
                    self.assertNotEqual(value, APPROVED[name], "%s %s untranslated" % (folder, name))

    def test_no_other_cooldown_strings(self):
        for dirpath, _, files in os.walk(RES):
            for f in files:
                if f.endswith(".xml") and f != "strings_cooldown.xml":
                    self.assertNotIn('name="cooldown_', read(os.path.join(dirpath, f)), os.path.join(dirpath, f))

    def test_body_says_full_speed_and_dimmed_everywhere(self):
        # the old text ("speed up for a moment") is gone from every locale: each now has three sentences
        for folder in LOCALES:
            body = texts(folder)["cooldown_body"]
            self.assertNotIn("speed up for a moment", body, folder)
            self.assertGreaterEqual(len(re.findall(r"[.。]", body)), 3, folder)

    def test_screen_has_title_line_bar_and_nothing_else(self):
        src = read(GATE)
        self.assertIn("R.string.cooldown_body", src)
        self.assertEqual(set(re.findall(r"R\.string\.(\w+)", src)), {"cooldown_body", "cooldown_temps"})
        self.assertIn("FilesActivity.Bar", src)
        self.assertNotRegex(src, r"buttonBg|setOnClickListener|Toast")
        self.assertIn("R.string.cooldown_title_update", read(os.path.join(SRC, "AboutUpdateActivity.java")))
        self.assertIn("R.string.cooldown_title_reset", read(os.path.join(SRC, "GeneralFactory.java")))

    def test_back_does_nothing_while_cooling(self):
        self.assertRegex(read(os.path.join(SRC, "AboutUpdateActivity.java")),
                         r"public void onBackPressed\(\) \{\s+if \(cool\.back\(\)\) return;")
        # the factory reset's Back is already ignored while busy (from Confirm to the restart or the answer)
        self.assertRegex(read(os.path.join(SRC, "GeneralFactory.java")), r"boolean back\(\) \{\s+if \(busy\) return true;")


def body(text, signature):
    m = re.search(signature, text)
    if not m:
        raise AssertionError("not found: " + signature)
    start = text.index("{", m.start())
    depth = 0
    for i in range(start, len(text)):
        depth += {"{": 1, "}": -1}.get(text[i], 0)
        if depth == 0:
            return text[start:i + 1]
    raise AssertionError("unbalanced: " + signature)


class CoolingBanner(unittest.TestCase):
    """The explanation (fans at full speed, picture dimmed) as a banner: a dark-glass pill inside the cooling layer
    (one panel: never added to the screen by itself, never a Toast), up with the cooling screen, gone with it."""

    def setUp(self):
        self.src = read(GATE)
        self.show = body(self.src, r"private void show\(\)\s*")
        self.hide = body(self.src, r"private void hide\(\)\s*")

    def test_banner_is_a_glass_pill_with_the_body_text(self):
        self.assertIn("banner = new TextView(a)", self.show)
        self.assertRegex(self.show, r"banner\.setText\(R\.string\.cooldown_body\)")
        self.assertRegex(self.show, r"Ui\.glass\(banner, \d+\)")
        self.assertNotIn("Toast", self.src)

    def test_banner_is_part_of_the_cooling_layer(self):
        self.assertRegex(self.show, r"\bl\.addView\(banner\b")
        self.assertNotRegex(self.show, r"content\.addView\(banner\b")
        self.assertEqual(len(re.findall(r"content\.addView\(", self.show)), 1)
        # shown when the cooling starts: show() runs at the COOLING step, with the fans' hold and the dim
        cooling = self.src[self.src.index("case COOLING:"):self.src.index("default:", self.src.index("case COOLING:"))]
        self.assertLess(cooling.index("show()"), cooling.index("holdFansAsync()"))
        self.assertIn("dimLightAsync()", cooling)

    def test_banner_stays_until_the_end(self):
        # no timer takes it away: only hide() removes it (with the whole layer)
        self.assertNotRegex(self.src, r"banner[^;\n]*(postDelayed|setVisibility\(View\.(GONE|INVISIBLE)\)|removeView\(banner)")
        self.assertIn("banner = null", self.hide)
        self.assertRegex(self.hide, r"removeView\(layer\)")
        # the restart path keeps the screen (and the banner) up to the restart
        default = self.src[self.src.index("default:", self.src.index("case COOLING:")):]
        default = default[:default.index("\n    }\n")]
        self.assertNotIn("hide()", default)

    def test_banner_goes_on_cancel_failure_and_destroy(self):
        end = body(self.src, r"void end\(\)\s*")
        self.assertIn("hide()", end)
        self.assertIn("restoreLightAsync(", end)
        self.assertIn("releaseFansAsync()", end)
        destroy = body(self.src, r"void destroy\(\)\s*")
        self.assertIn("end()", destroy)
        self.assertIn("hide()", destroy)

    def test_light_given_back_before_the_restart(self):
        default = self.src[self.src.index("default:", self.src.index("case COOLING:")):]
        self.assertRegex(default, r"guard\.restoreLightAsync\(\(\) -> ")

    def test_update_keeps_the_light_dimmed_until_the_restart(self):
        src = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                           "aosp/device/chroma/apps/Prism/src/org/prism/projector")
        with open(os.path.join(src, "AboutUpdateActivity.java"), encoding="utf-8") as f:
            self.assertIn("cool.keepDimUntilRestart()", f.read())
        with open(os.path.join(src, "CoolDownGate.java"), encoding="utf-8") as f:
            gate = f.read()
        self.assertIn("if (dimmed && !keepDim)", gate)
        for m in ("void end()", "void destroy()"):          # no restart after all: the user's light comes back
            self.assertIn("if (dimmed) guard.restoreLightAsync(null)", gate[gate.index(m):gate.index(m) + 900], m)
        with open(os.path.join(src, "TimerBootReceiver.java"), encoding="utf-8") as f:
            self.assertIn("restorePendingLight()", f.read())    # and at the next start


if __name__ == "__main__":
    unittest.main()
