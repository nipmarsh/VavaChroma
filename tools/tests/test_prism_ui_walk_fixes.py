"""Prism fixes after the read-only UI walk (2026-12-19, .superpowers/sdd/release-prep/ui-walk-report.md).

Source and text rules for the fixes whose logic sits in Android views (B1's timing decision is JUnit-tested in core:
BluetoothDeviceSession.mayStartDiscovery / RESCAN_PAUSE_MS; the power menu in test_power_rules; the AutoPair smali
pacing in test_remote_pairing). Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools.tests.test_prism_ui_walk_fixes -v
"""
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import PRISM, RES, read, strings  # noqa: E402
from tools.tests.test_prism_one_panel import src  # noqa: E402

LOCALES = ["values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-pt",
           "values-zh-rCN", "values-zh-rTW"]
MANIFEST = os.path.join(PRISM, "AndroidManifest.xml")
DEVICE_MK = os.path.join(os.path.dirname(os.path.dirname(PRISM)), "chroma_tv_arm.mk")


def res(folder, name):
    return strings(os.path.join(RES, folder, name))


class TestNoRelaunchOnRemoteChange(unittest.TestCase):
    """S5/S6: the BT remote coming and going (keyboard config change) must not re-create the screens."""

    def test_every_activity_handles_keyboard_changes(self):
        xml = read(MANIFEST)
        acts = re.findall(r"<activity\s[^>]*>", xml, re.S)
        self.assertGreater(len(acts), 40)
        for a in acts:
            name = re.search(r'android:name="([^"]+)"', a).group(1)
            m = re.search(r'android:configChanges="([^"]+)"', a)
            self.assertIsNotNone(m, name)
            flags = m.group(1).split("|")
            for f in ("keyboard", "keyboardHidden", "navigation"):
                self.assertIn(f, flags, name)

    def test_bluetooth_back_focuses_the_opened_row(self):
        bt = src("BluetoothActivity")
        self.assertIn("new Ui.ChildCover(this, panel.root, this::refocusOpened)", bt)
        self.assertIn("private void refocusOpened()", bt)


class TestTexts(unittest.TestCase):
    def test_s8_model_name(self):
        self.assertIn("PRODUCT_MODEL := VAVA Chroma\n", read(DEVICE_MK))
        self.assertNotIn("TV GSI", read(DEVICE_MK))

    def test_s9_simplified_chinese_in_language_settings(self):
        for loc in LOCALES:
            path = os.path.join(RES, loc, "strings_general.xml")
            if not os.path.exists(path) or "general_language_tags" not in read(path):
                continue
            arr = re.search(r'general_language_tags".*?</string-array>', read(path), re.S).group(0)
            tags = re.findall(r"<item>([^<]+)</item>", arr)
            self.assertEqual(tags.index("zh-CN"), tags.index("zh-TW") + 1, loc)
        g = src("GeneralActivity")
        self.assertIn('"zh-TW", "zh-CN"', g)
        self.assertIn("R.string.general_lang_zh_cn", g)

    def test_s11_help_matches_audio_menu(self):
        for loc in LOCALES:
            about, audio = res(loc, "strings_about.xml"), res(loc, "strings_audio.xml")
            a6 = about["about_help_a6"]
            self.assertIn(audio["audio_device"], a6, loc)
            self.assertIn(audio["audio_output_mode"], a6, loc)
            self.assertIn("SPDIF", a6)
            self.assertIn("HDMI ARC", a6)

    def test_s16_no_full_width_bang_in_latin_and_arabic(self):
        for loc in ["values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-pt"]:
            net = res(loc, "strings_network.xml")
            for k in ("network_diag_ok_1", "network_diag_ok_2", "network_diag_ok_3"):
                self.assertNotIn("！", net[k], loc + " " + k)

    def test_s16_wired_picture(self):
        self.assertIn("setWired(a == Active.ETHERNET)", src("NetworkDiagnosisActivity"))
        self.assertIn("kind == NETWORK && wired", src("NetworkActivity"))

    def test_s17_german(self):
        de = {}
        for f in ("strings_about.xml", "strings_general.xml", "strings_personalization.xml"):
            de.update(res("values-de", f))
        self.assertEqual(de["about_row_disclaimer"], "Haftungsausschluss")
        self.assertEqual(de["about_row_device_info"], "Geräteinfo")
        self.assertEqual(de["general_auto_switch"], "Automatischer Signalquellenwechsel")
        self.assertEqual(de["pers_timed"], "Zeitgesteuerter Bildschirmschoner")
        self.assertIn(de["general_auto_switch"], de["about_help_a8"])

    def test_s18_disclaimer_gives_the_address(self):
        for loc in LOCALES:
            self.assertIn("github.com/nipmarsh/VavaChroma", res(loc, "strings_about.xml")["about_disclaimer_text"], loc)
        d = src("AboutDisclaimerActivity")
        self.assertIn("setVerticalFadingEdgeEnabled(true)", d)
        self.assertIn("new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)", d)

    def test_n3_one_minute(self):
        for loc in LOCALES:
            p = res(loc, "strings_personalization.xml")
            self.assertTrue(p["pers_one_minute"], loc)
            if loc not in ("values-ja", "values-zh-rCN", "values-zh-rTW"):      # no plural there: same text
                self.assertNotEqual(p["pers_one_minute"], p["pers_minutes"].replace("%s", "1"), loc)
        for name in ("PersonalizationActivity", "PersonalizationTimedActivity"):
            self.assertIn("if (m == 1) return getString(R.string.pers_one_minute);", src(name))

    def test_n8_n9_general(self):
        g = src("GeneralActivity")
        self.assertNotIn('"HDMI 1"', g)
        self.assertIn("getText(R.string.tile_hdmi1)", g)
        self.assertIn("R.string.general_language_row, R.string.general_time_row", g)


class TestLayout(unittest.TestCase):
    def test_s12_right_from_qa_takes_the_first_question(self):
        h = src("AboutHelpActivity")
        self.assertIn("keyCode == KeyEvent.KEYCODE_DPAD_RIGHT", h)
        self.assertIn("questions.getChildAt(0).requestFocus()", h)

    def test_s13_audio_value_ellipsizes(self):
        a = src("AudioActivity")
        self.assertIn("t.setEllipsize(android.text.TextUtils.TruncateAt.END)", a)
        self.assertIn("new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)", a)

    def test_s14_light_panel_does_not_clip(self):
        self.assertIn("Ui.noClip(p.view)", src("LightUi"))

    def test_n5_personalization_rows_grow(self):
        self.assertIn("setStateListAnimator(Ui.focusScale(this, Ui.ROW_SCALE))", src("PersonalizationUi"))


if __name__ == "__main__":
    unittest.main()
