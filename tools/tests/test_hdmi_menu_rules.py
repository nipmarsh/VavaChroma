"""Source rules for Prism's HDMI menu (LiveTV's MENU panel): texts against the spec, and source-level rules.

Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_hdmi_menu_rules.py -v
Plan: docs/superpowers/plans/2026-12-18-prism-hdmi-menu.md (Task 4; later tasks add HdmiMenuRules tests).
"""
import os
import re
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_smc_interface import APP, ROOT, read  # noqa: E402

SPEC = os.path.join(ROOT, "docs", "superpowers", "specs", "2026-12-17-prism-hdmi-menu-design.md")
RES = os.path.join(APP, "res")
FILE = "strings_hdmimenu.xml"
# Spec table column -> values dir.
LOCALES = [("en", "values"), ("fr", "values-fr"), ("de", "values-de"), ("es", "values-es"), ("it", "values-it"),
           ("pt", "values-pt"), ("ja", "values-ja"), ("zh-rCN", "values-zh-rCN"), ("zh-rTW", "values-zh-rTW"),
           ("ar", "values-ar")]
RATIOS = {"hdmimenu_r16_9": "16:9", "hdmimenu_r4_3": "4:3", "hdmimenu_r14_9": "14:9"}
REUSED = ("image_mode", "light_mode", "light_mode0", "light_mode1", "light_mode2", "audio_mode", "audio_mode_standard",
          "audio_mode_movie", "audio_mode_news", "audio_mode_sports", "audio_mode_music", "image_keystone", "image_focus")


def spec_table():
    """{values dir: {key: text}} from the spec's table under "## Texts" (rows starting with `| hdmimenu_`)."""
    text = read(SPEC)
    sec = text[text.index("## Texts"):]
    sec = sec[:sec.index("\n## ", 1)]
    header, out = None, {d: {} for _, d in LOCALES}
    for line in sec.splitlines():
        if not line.startswith("|"):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if cells[0] == "key":
            header = cells
            continue
        if not cells[0].startswith("hdmimenu_"):
            continue
        assert header is not None, "table header missing"
        for col, d in LOCALES:
            out[d][cells[0]] = cells[header.index(col)]
    return out


def unescape(s):
    """Android string resource escapes back to the shown text."""
    return re.sub(r"\\(.)", lambda m: {"n": "\n", "t": "\t"}.get(m.group(1), m.group(1)), s)


def strings(values_dir, name=FILE):
    """{key: (text, attrib)} of one strings file; {} when it is missing."""
    path = os.path.join(RES, values_dir, name)
    if not os.path.exists(path):
        return {}
    root = ET.parse(path).getroot()
    return {e.get("name"): (unescape(e.text or ""), dict(e.attrib)) for e in root.findall("string")}


def all_strings(values_dir):
    out = {}
    d = os.path.join(RES, values_dir)
    for f in sorted(os.listdir(d)):
        if f.endswith(".xml"):
            out.update(strings(values_dir, f))
    return out


class HdmiMenuStrings(unittest.TestCase):
    def test_spec_table_has_fifteen_keys(self):
        table = spec_table()
        self.assertEqual(15, len(table["values"]), sorted(table["values"]))
        for _, d in LOCALES:
            self.assertEqual(set(table["values"]), set(table[d]), d)

    def test_strings_match_spec_table(self):
        table = spec_table()
        for _, d in LOCALES:
            got = {k: v[0] for k, v in strings(d).items() if k not in RATIOS}
            self.assertEqual(table[d], got, d)

    def test_ratios_not_translated(self):
        base = strings("values")
        for k, v in RATIOS.items():
            self.assertIn(k, base)
            self.assertEqual(v, base[k][0])
            self.assertEqual("false", base[k][1].get("translatable"), k)
        for _, d in LOCALES[1:]:
            for k in RATIOS:
                self.assertNotIn(k, all_strings(d), d)

    def test_reused_keys_exist(self):
        for _, d in LOCALES:
            have = all_strings(d)
            for k in REUSED:
                self.assertIn(k, have, d)

    def test_no_extra_hdmimenu_texts(self):
        allowed = set(spec_table()["values"]) | set(RATIOS)
        for _, d in LOCALES:
            extra = {k for k in all_strings(d) if k.startswith("hdmimenu_")} - allowed
            self.assertEqual(set(), extra, d)


SRC = os.path.join(APP, "src", "org", "prism", "projector")
UI = os.path.join(SRC, "HdmiMenuUi.java")
ACT = os.path.join(SRC, "ImageActivity.java")
FORBIDDEN = ("setVideoInfoValue", "MtkTvAVMode", "TVNative", "setConfigValue", "SetCurrent", "powerOff",
             "PowerOff", "Hdcp", "HDCP", "calibr", "factory", "IHwBinder", "HwParcel")


def code_of(path):
    """The Java source without comments (strings kept)."""
    return re.sub(r"/\*.*?\*/|//[^\n]*", "", read(path), flags=re.S)


def method(code, signature):
    """The body of the first method whose header contains {@code signature} (brace matched)."""
    i = code.index(signature)
    i = code.index("{", i)
    depth, j = 0, i
    while True:
        if code[j] == "{":
            depth += 1
        elif code[j] == "}":
            depth -= 1
            if depth == 0:
                return code[i:j + 1]
        j += 1


class HdmiMenuRules(unittest.TestCase):
    """Source-level rules; Tasks 5-12 add their tests here."""

    # Task 5
    def test_ui_geometry_is_video_menus(self):
        code = code_of(UI)
        for k in ("VideoMenu.PANEL_W", "VideoMenu.EDGE", "VideoMenu.RADIUS", "VideoMenu.PAD", "VideoMenu.ROW_H"):
            self.assertIn(k, code)
        self.assertNotRegex(code, r"\b(680|48)\b", "own panel width / edge instead of the Video menu's")
        self.assertIn("Gravity.END | Gravity.TOP", code)
        self.assertNotIn("Ui.title(", code, "the Video menu's 34 px title, not Prism Settings' 40 px")
        self.assertRegex(code, r"MediaUi\.label\(a, title, 34, ")
        self.assertNotIn("FLAG_DIM_BEHIND", code.replace("Ui.root(", ""))     # no dim: Ui.root clears it

    def test_no_forbidden_calls(self):
        for f in (os.path.join(APP, "core", "org", "prism", "projector", "core", "HdmiMenu.java"), UI):
            code = code_of(f)
            for bad in FORBIDDEN:
                self.assertNotIn(bad, code, f)
        # all of src/ but the generated JNI shape stub of MtkTvAVModeBase (never called; only native code looks it up)
        stub = os.path.join(APP, "src", "com", "mediatek", "twoworlds", "tv", "MtkTvAVModeBase.java")
        self.assertTrue(os.path.exists(stub))
        for d, _, files in os.walk(os.path.join(APP, "src")):
            for n in files:
                if n.endswith(".java") and os.path.join(d, n) != stub:
                    code = code_of(os.path.join(d, n))
                    # 3D only (user 2026-12-22: TvConfig refuses it): the guard's one checked call and its declaration
                    if n not in ("HardwareGuard.java", "TVNative.java"):
                        self.assertNotIn("setVideoInfoValue", code, n)
                    self.assertNotIn("MtkTvAVMode", code, n)

    def test_ui_draws_only(self):
        code = code_of(UI)
        for bad in ("ImageSession", "HardwareGuard", "Settings.Global", "putInt", "startActivity"):
            self.assertNotIn(bad, code)

    # Task 6
    def test_start_input_constant(self):
        code = code_of(ACT)
        self.assertIn("static final int START_INPUT = 2;", code)
        body = method(code, "private static int startScreen(")
        self.assertIn("START_INPUT", body)
        self.assertRegex(body, r"\bINPUT\b")

    def test_menu_key_goes_through_core(self):
        code = code_of(ACT)
        body = method(code, "public boolean onKeyDown(")
        first = body.index("KEYCODE_MENU")
        for later in ("resetting", "confirm", "KEYCODE_DPAD"):
            self.assertLess(first, body.index(later), later)
        self.assertIn("HdmiMenu.onMenu(", body)
        menu = body[first:body.index("KEYCODE_DPAD")]
        # held MENU: the down only starts tracking (the repeats stay ignored), so no part of the press reaches LiveTV
        self.assertRegex(menu, r"CLOSE\)\s*\{\s*event\.startTracking\(\);[^}]*return true;")
        self.assertNotIn("finish()", menu, "MENU closes on the key up, not on the down")
        self.assertIn("MenuKey.IGNORE", menu)
        up = method(code, "public boolean onKeyUp(")
        self.assertIn("KEYCODE_MENU", up)
        self.assertRegex(up, r"event\.isTracking\(\)\s*&&\s*!event\.isCanceled\(\)")
        self.assertIn("panelStart()", up)
        self.assertIn("finish()", up)

    def test_new_intent_panel_already_open_keeps_stack(self):
        body = method(code_of(ACT), "protected void onNewIntent(")
        self.assertIn("HdmiMenu.newIntentRebuilds(", body)

    def test_cec_row_uses_session(self):
        code = code_of(ACT)
        self.assertIn("session.setCec(", code)
        for d, _, files in os.walk(os.path.join(APP, "src", "org")):
            for n in files:
                if n.endswith(".java"):
                    c = code_of(os.path.join(d, n))
                    self.assertNotIn("hdmi_control_", c, n)
                    self.assertNotRegex(c, r"put\w*\(\s*ImageValues\.CEC_", n)

    def test_children_set_child_open(self):
        code = code_of(ACT)
        body = method(code, "private void showInput(")
        self.assertIn("LightActivity.START", body)
        self.assertIn("LightActivity.START_MODE_BAR", body)
        for cls in ("AudioOptionsActivity", "KeystoneActivity", "FocusActivity", "LightActivity"):
            self.assertIn(cls + ".class", body)
        self.assertNotIn("AudioOptionsActivity.WHICH", body)        # the mode bar: no extra
        start = method(code, "private void startChild(")
        self.assertIn("childOpen = true", start)
        self.assertIn("startActivity(", start)
        self.assertNotRegex(body, r"(?<!\.)startActivity\(", "children start only through startChild")

    def test_manifest_unchanged(self):
        man = read(os.path.join(APP, "AndroidManifest.xml"))
        m = re.search(r'<activity android:name="\.ImageActivity"[^>]*>', man, re.S)
        self.assertIsNotNone(m)
        e = m.group(0)
        for need in ('android:launchMode="singleTop"', 'android:taskAffinity="org.prism.projector.image"',
                     'android:process=":image"', 'android:exported="false"'):
            self.assertIn(need, e)

    def test_tvconfig_open_reshows_panel_screens(self):
        body = method(code_of(ACT), "protected void onCreate(")
        for s in ("INPUT", "SUB_3D", "SUB_ASPECT"):
            self.assertRegex(body, r"\b%s\b" % s)

    def test_no_reshow_under_a_child(self):
        code = code_of(ACT)
        cb = method(code, "protected void onCreate(")
        cb = cb[cb.index("runOnUiThread"):]
        self.assertRegex(cb, r"if \(childOpen\)[^;]*;|!childOpen", "door callback re-shows only without a child on top")
        self.assertLess(cb.index("childOpen"), cb.index("show()"))
        hk = method(code, "private void hook(")
        self.assertIn("!childOpen", hk[hk.index("status"):])

    def test_cold_focus_on_first_row(self):
        code = code_of(ACT)
        cb = method(code, "protected void onCreate(")
        self.assertIn("inputFocusMoved", cb, "door opening: first row unless the user moved")
        kd = method(code, "public boolean dispatchKeyEvent(")     # the ScrollView takes Up/Down before onKeyDown
        self.assertIn("inputFocusMoved = true", kd)
        self.assertIn("KEYCODE_MENU", kd)

    def test_shown_log_line(self):
        code = code_of(ACT)
        self.assertIn('"hdmi menu shown source="', code)
        for part in ('" rows="', '" tv="', '" values=3d:"', '",hdr:"', '",edid:"', '",aspect:"', '",cec:"'):
            self.assertIn(part, code)

    def test_group_a_writes_nothing_on_tvconfig_from_the_panel(self):
        code = code_of(ACT)
        for b in ("setTv(ImageValues.HDR", "setTv(ImageValues.EDID", "setTv(ImageValues.VID_3D",
                  "setTv(HdmiMenu.ASPECT_KEY", "setTv(ImageValues.PICTURE_FORMAT", "setTv(ImageValues.SCREEN_MODE"):
            self.assertNotIn(b, code)

    def test_aspect_choice_writes_through_choose_aspect(self):     # plan Task 9
        code = code_of(ACT)
        cs = method(code, "private void chooseSub(")
        self.assertIn("SUB_ASPECT", cs)
        self.assertIn("int v = HdmiMenu.ASPECT_TV[index];", cs)
        self.assertIn("session.chooseAspect(v)", cs)
        self.assertIn("HdmiMenuUi.check(subPanel", cs)
        self.assertIn("not written: no such choice", cs)               # an index outside both lists
        self.assertNotIn("setTv(", cs)
        self.assertNotIn("putGlobal(", cs)

    def test_choose_aspect_tv_first_then_global(self):
        core = code_of(os.path.join(APP, "core", "org", "prism", "projector", "core", "ImageSession.java"))
        m = method(core, "public boolean chooseAspect(")
        self.assertLess(m.index("setTv(HdmiMenu.ASPECT_KEY"), m.index("putGlobal(ImageValues.PICTURE_FORMAT_GLOBAL"))
        self.assertIn("return false", m[:m.index("putGlobal(")])

    def test_hdr_switch_writes_through_set_hdr(self):     # plan Task 10
        code = code_of(ACT)
        self.assertIn("inputSwitch(p, HdmiMenuUi.I_HDR, R.string.hdmimenu_hdr, HdmiMenu.switchOn(hdr), can, on -> session.setHdr(on));", code)

    def test_edid_switch_writes_through_set_edid(self):     # plan Task 11
        code = code_of(ACT)
        self.assertIn("inputSwitch(p, HdmiMenuUi.I_HDMI, R.string.hdmimenu_hdmi20, HdmiMenu.switchOn(edid),\n"
                      "                            can && HdmiMenu.edidKnown(edid), on -> session.setEdid(on));", code)

    def test_set_edid_tv_first_then_global(self):
        core = code_of(os.path.join(APP, "core", "org", "prism", "projector", "core", "ImageSession.java"))
        m = method(core, "public boolean setEdid(")
        self.assertLess(m.index("HdmiMenu.edidKnown("), m.index("setTv(ImageValues.EDID"))
        self.assertLess(m.index("setTv(ImageValues.EDID"), m.index("putGlobal(ImageValues.EDID_GLOBAL"))
        self.assertIn("return false", m[:m.index("putGlobal(")])

    # Task 12: 3D and 3D Sync Invert
    def test_3d_choice_writes_through_choose_3d(self):
        code = code_of(ACT)
        cs = method(code, "private void chooseSub(")
        i = cs.index("SUB_3D")
        b = cs[i:cs.index("return;", i)]
        self.assertIn("session.choose3d(index)", b)
        self.assertIn("HdmiMenuUi.check(subPanel", b)
        self.assertRegex(b, r"if \(ok\) Toast\.makeText\(this, R\.string\.hdmimenu_3d_wait, Toast\.LENGTH_LONG\)\.show\(\);")
        self.assertNotIn("setTv(", cs)
        self.assertNotIn("putGlobal(", cs)

    def test_3d_rows_only_on_known_values(self):
        code = code_of(ACT)
        self.assertIn("can && HdmiMenu.threeDKnown(v3d), () -> push(SUB_3D", code)
        self.assertIn("inputSwitch(p, HdmiMenuUi.I_SYNC, R.string.hdmimenu_3d_sync, HdmiMenu.switchOn(sync),\n"
                      "                            can && HdmiMenu.syncKnown(sync), on -> session.set3dSync(on));", code)
        # the sync row's "3D on" comes from the TvConfig 3D read (HdmiMenu.choosable's threeDOn)
        self.assertIn("HdmiMenu.choosable(r, tvOpen, threeD > 0)", code)

    def test_choose_3d_tv_first_then_vava_global(self):
        core = code_of(os.path.join(APP, "core", "org", "prism", "projector", "core", "ImageSession.java"))
        m = method(core, "public boolean choose3d(")
        self.assertLess(m.index("HdmiMenu.threeDKnown("), m.index("setTv(ImageValues.VID_3D"))
        self.assertLess(m.index("setTv(ImageValues.VID_3D"), m.index("putGlobal(ImageValues.THREE_D_GLOBAL"))
        self.assertIn("return false", m[:m.index("putGlobal(")])
        self.assertIn("HdmiMenu.THREE_D_TV[index]", m)
        self.assertIn("HdmiMenu.THREE_D_VAVA[index]", m)
        s = method(core, "public boolean set3dSync(")
        self.assertIn("setTv(ImageValues.VID_3D_LR", s)
        self.assertNotIn("putGlobal(", s)

    def test_set_hdr_tv_first_then_global(self):
        core = code_of(os.path.join(APP, "core", "org", "prism", "projector", "core", "ImageSession.java"))
        m = method(core, "public boolean setHdr(")
        self.assertLess(m.index("setTv(ImageValues.HDR"), m.index("putGlobal(ImageValues.HDR_ENABLED"))
        self.assertIn("return false", m[:m.index("putGlobal(")])

    def test_hook_redraws_the_lists(self):     # Task 9 review: the dot follows a hook undo
        hk = method(code_of(ACT), "private void hook(")
        tail = hk[hk.index("image hook done"):]
        for sc in ("INPUT", "SUB_ASPECT", "SUB_3D"):
            self.assertIn("s == " + sc, tail)

    def test_rows_do_not_scale_on_focus(self):
        """Device 2026-12-18: the 1.06 focus scale moved the focused row's icon and label ~16 px left."""
        ui = code_of(UI)
        self.assertNotIn("focusScale", method(ui, "private static LinearLayout baseRow("))
        self.assertNotIn("setScaleX", ui)

    def test_core_has_no_forbidden_calls(self):
        core = os.path.join(APP, "core", "org", "prism", "projector", "core", "HdmiMenu.java")
        code = re.sub(r"/\*.*?\*/|//[^\n]*", "", read(core), flags=re.S)
        for bad in ("setVideoInfoValue", "MtkTvAVMode", "TVNative", "setConfigValue", "SetCurrent", "powerOff",
                    "PowerOff", "Hdcp", "HDCP", "calibr", "factory", "IHwBinder", "HwParcel"):
            self.assertNotIn(bad, code)


if __name__ == "__main__":
    unittest.main()
