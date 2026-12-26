"""Source rules for the power / standby rewrite (Prism's shutdown timer, countdown and PowerCalls).

Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_power_rules.py -v
"""
import os
import re
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_smc_interface import APP, CORE, ROOT, code_of, read  # noqa: E402

SRC = os.path.join(APP, "src", "org", "prism", "projector")
MANIFEST = os.path.join(APP, "AndroidManifest.xml")
PRODUCT = os.path.join(ROOT, "tools", "aosp", "device", "chroma")
SPEC = os.path.join(ROOT, "docs", "superpowers", "specs", "2026-12-15-power-standby-rewrite-design.md")
RES = os.path.join(APP, "res")
ANDROID = "{http://schemas.android.com/apk/res/android}"
VAVA_SAFETY = ("ShutDownService", "ShutDownActivity", "RebootService", "TempWarningActivity")


def java_files():
    out = []
    for base in (os.path.join(APP, "src"), os.path.join(APP, "core")):
        for dirpath, _, files in os.walk(base):
            out += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    return sorted(out)


LOCALE_DIRS = {"default (en)": "values", "de-rDE": "values-de", "ar": "values-ar", "fr-rFR": "values-fr",
               "es-rES": "values-es", "it-rIT": "values-it", "pt-rPT": "values-pt", "ja-rJP": "values-ja",
               "zh-rCN": "values-zh-rCN", "zh-rTW": "values-zh-rTW"}


def recorded_texts():
    """{values dir: {string name: text}} parsed from the spec's "Texts" tables (VAVA's PowerMenu.apk, recorded by Task 1).
    `str_min_tip` = `str_timer_tip` rows give both names; `app_name` is not on screen and not shipped."""
    text = read(SPEC)
    sec = text[text.index("### Texts"):text.index("Notes for the tests")]
    out, cols = {}, None
    for line in sec.splitlines():
        if not line.startswith("|"):
            cols = None
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if cols is None:
            cols = cells
            continue
        if set(cells[0]) <= set("-"):
            continue
        names = re.findall(r"`(\w+)`", cells[0])
        if "app_name" in names:
            continue
        for name in names:
            for col, value in zip(cols[1:], cells[1:]):
                out.setdefault(LOCALE_DIRS[col], {})[name] = value
    return out


# Where Prism ships its own wording instead of VAVA's recorded text (code review 2026-12-15): VAVA's dial / toast text
# "%s Min Turn Off" was mistranslated as "minimum closing" (fr, es, ar, pt), "off turn" (ja), left in English (it) or
# written in traditional characters (zh-rCN). Both names keep the same text, and the same single %s.
PRISM_TIP = {"values-fr": "Arrêt dans %s min", "values-es": "Apagado en %s min",
             "values-ar": "إيقاف التشغيل بعد %s دقيقة", "values-pt": "Desligar em %s min",
             "values-it": "Spegnimento tra %s min", "values-ja": "%s 分後にオフ", "values-zh-rCN": "%s 分钟后关闭"}


# VAVA's other mistranslations, corrected ("turn off the engine", "close the door"; user, 2026-12-26: "Fix them all").
PRISM_TEXT = {
    "values": {
        "str_timed_shutdown": "Shutdown Timer",
        "cancel_timing": "Cancel Timer",
        "str_min_tip": "Off in %s min",
        "str_timer_tip": "Off in %s min",
        "str_shutdown_tip": "The projector is about to turn off.",
    },
    "values-fr": {
        "str_power_off": "Éteindre",
        "str_sleep": "Éteindre l'écran",
        "cancel_timing": "Annuler l'arrêt",
        "str_shutdown_tip": "Le projecteur va s'éteindre.",
        "str_cancel": "Annuler",
    },
    "values-de": {
        "str_power_off": "Ausschalten",
        "str_timed_shutdown": "Abschalttimer",
        "cancel_timing": "Timer abbrechen",
        "str_min_tip": "Ausschalten in %s Min.",
        "str_timer_tip": "Ausschalten in %s Min.",
        "str_shutdown_tip": "Der Projektor schaltet sich gleich aus.",
        "str_cancel": "Abbrechen",
    },
    "values-es": {
        "str_timed_shutdown": "Apagado programado",
        "cancel_timing": "Cancelar el apagado",
        "str_shutdown_tip": "El proyector se va a apagar.",
    },
    "values-it": {
        "str_power_off": "Spegni",
        "str_timed_shutdown": "Timer di spegnimento",
        "cancel_timing": "Annulla il timer",
        "str_shutdown_tip": "Il proiettore sta per spegnersi.",
    },
    "values-pt": {
        "str_sleep": "Desligar o ecrã",
        "str_power_off": "Desligar",
        "str_timed_shutdown": "Temporizador",
        "cancel_timing": "Cancelar temporizador",
        "str_shutdown_tip": "O projetor vai desligar-se.",
    },
    "values-ja": {
        "str_power_off": "電源を切る",
        "str_timed_shutdown": "オフタイマー",
        "cancel_timing": "タイマーを取り消す",
        "str_shutdown_tip": "まもなく電源が切れます。",
        "str_cancel": "キャンセル",
    },
    "values-zh-rCN": {
        "str_power_off": "关机",
        "str_timed_shutdown": "定时关机",
        "str_sleep": "关闭屏幕",
        "cancel_timing": "取消定时",
        "str_shutdown_tip": "即将关机。",
    },
    "values-zh-rTW": {
        "str_sleep": "關閉螢幕",
    },
    "values-ar": {
        "str_timed_shutdown": "مؤقت الإيقاف",
        "cancel_timing": "إلغاء المؤقت",
        "str_shutdown_tip": "سيتم إيقاف تشغيل جهاز العرض.",
        "str_cancel": "إلغاء",
    },
}


# VAVA's dial word for "no timer" (str_close: "Close", fr "Approche", es "Aproximación") is not shipped: the dial shows
# General > Shutdown timer's own word (general_close, "Off"), so both places say the same (UI walk S3, 2026-12-19).
NOT_SHIPPED = ("str_close",)


def expected_texts():
    """The recorded table with Prism's corrections (PRISM_TIP, PRISM_TEXT, NOT_SHIPPED) applied."""
    table = recorded_texts()
    for values_dir, tip in PRISM_TIP.items():
        table[values_dir]["str_min_tip"] = table[values_dir]["str_timer_tip"] = tip
    for values_dir, texts in PRISM_TEXT.items():
        table[values_dir].update(texts)
    for texts in table.values():
        for name in NOT_SHIPPED:
            texts.pop(name, None)
    return table


def shipped_texts(values_dir):
    """{name: text} of res/<values_dir>/strings_power.xml, Android escapes undone."""
    root = ET.parse(os.path.join(RES, values_dir, "strings_power.xml")).getroot()
    return {e.get("name"): (e.text or "").replace("\\'", "'") for e in root.findall("string")}


class PowerRules(unittest.TestCase):
    def test_only_powercalls_sends_the_op(self):
        calls = os.path.join(SRC, "PowerCalls.java")
        self.assertTrue(os.path.isfile(calls), "PowerCalls.java missing")
        self.assertIn("org.prism.projector.action.POWER", read(calls))
        for path in java_files():
            if path != calls:
                self.assertNotIn("org.prism.projector.action.POWER", read(path), path)

    def test_op_broadcast_needs_the_signature_permission(self):
        calls = read(os.path.join(SRC, "PowerCalls.java"))
        self.assertIn("org.prism.projector.permission.POWER_OP", calls)
        self.assertRegex(calls, r"sendBroadcastAsUser\([^;]*PERMISSION\)")
        manifest = read(MANIFEST)
        self.assertRegex(manifest, r'<permission android:name="org\.prism\.projector\.permission\.POWER_OP"\s+'
                                   r'android:protectionLevel="signature"\s*/>')
        self.assertIn('<uses-permission android:name="org.prism.projector.permission.POWER_OP"', manifest)

    def test_no_forbidden_power_calls(self):
        banned = ["setLightMode", "controlGpio", "setEmmcEnvVar", "setPowerOnOffMode", "powerOff(", ".shutdown(",
                  ".reboot(", "goToSleep", "sys.powerctl", "ShutDownService", "RebootService"]
        for path in java_files():
            code = code_of(path)
            if os.path.basename(path) == "OtaFinishActivity.java":     # the one restart after an update (user 2026-12-24)
                self.assertEqual(code.count(".reboot("), 1)
                code = code.replace(".reboot(null)", "")
            for text in banned:
                self.assertNotIn(text, code, "%s in %s" % (text, path))
        # "sys.powerctl" is a string, which code_of blanks: check the raw text of every file too
        for path in java_files():
            self.assertNotIn("sys.powerctl", read(path), path)

    def test_no_shutdown_or_temp_warning_filter(self):
        manifest = read(MANIFEST)
        manifest = re.sub(r"<!--.*?-->", "", manifest, flags=re.S)
        self.assertNotIn("android.intent.action.SHUTDOWN", manifest)
        self.assertNotIn("TEMP_WARNING", manifest)

    def test_vava_safety_components_untouched(self):
        mk = read(os.path.join(PRODUCT, "chroma_tv_arm.mk"))
        packages = " ".join(re.findall(r"PRODUCT_PACKAGES\s*\+?=\s*((?:[^\n]*\\\n)*[^\n]*)", mk))
        self.assertIn("ProjectorSettings", packages.replace("\\", " ").split())
        patch = read(os.path.join(ROOT, "tools", "aosp", "patch-vava-apks.sh"))
        # The patch may only lock them (hook-factory-lock.py adds a platform permission); it never removes,
        # disables or hides one.
        for line in patch.splitlines():
            if re.search(r"\b(disable|disable-user|hide|suspend|rm|delete)\b", line) and not line.lstrip().startswith("#"):
                for name in VAVA_SAFETY:
                    self.assertNotIn(name, line)
        smc = read(os.path.join(PRODUCT, "prebuilt", "chroma-smc.sh"))
        for line in smc.splitlines():
            if re.search(r"\b(disable|disable-user|hide|suspend)\b", line) and not line.lstrip().startswith("#"):
                for name in VAVA_SAFETY + ("projectorsettings", "ProjectorSettings"):
                    self.assertNotIn(name, line)

    def test_timer_values_are_vavas(self):
        service = read(os.path.join(SRC, "ShutdownTimerService.java"))
        self.assertIn("GeneralTimerSession.TIMEOUT_MS", service)
        self.assertRegex(service, r'EXTRA\s*=\s*"timer-service"')
        self.assertIn('"org.prism.projector.action.TIMER"', service)

    def test_dry_run_is_a_setting_read_at_zero_not_a_static_flag(self):
        service = code_of(os.path.join(SRC, "ShutdownTimerService.java"))
        self.assertNotRegex(service, r"static\s+(?:volatile\s+)?boolean\s+dryRun")
        overlay = read(os.path.join(SRC, "ShutdownCountdownOverlay.java"))
        self.assertIn('"prism_power_dry_run"', overlay)
        core = read(os.path.join(CORE, "ShutdownCountdown.java"))
        self.assertRegex(core, r"catch \(RuntimeException e\) \{\s*dry = true;")  # fail closed

    def test_timer_service_is_private_and_countdown_is_an_overlay(self):
        manifest = re.sub(r"<!--.*?-->", "", read(MANIFEST), flags=re.S)
        m = re.search(r'<service android:name="\.ShutdownTimerService"[^>]*>', manifest)
        self.assertIsNotNone(m)
        self.assertIn('android:exported="false"', m.group(0))
        self.assertNotIn("ShutdownCountdownActivity", manifest)
        self.assertFalse(os.path.exists(os.path.join(SRC, "ShutdownCountdownActivity.java")))
        self.assertNotIn("com.smc.gf.powermenu", manifest)
        self.assertIn("android.permission.SYSTEM_ALERT_WINDOW", manifest)
        # signature|setup|appop|installer|pre23|development on Android 13 (A9): no privileged flag, so it is granted by
        # the platform certificate and stays out of the privapp file
        self.assertNotIn('"android.permission.SYSTEM_ALERT_WINDOW"', read(os.path.join(APP, "etc", "privapp-permissions-prism.xml")))
        self.assertIn('certificate: "platform"', read(os.path.join(APP, "Android.bp")))
        overlay = read(os.path.join(SRC, "ShutdownCountdownOverlay.java"))
        self.assertIn("TYPE_APPLICATION_OVERLAY", overlay)

    def test_overlay_is_a_system_application_overlay(self):
        self.assertIn("android.permission.SYSTEM_APPLICATION_OVERLAY", read(MANIFEST))
        # signature|recents|role|installer on Android 13 (A9): granted by the platform certificate, not a privapp entry
        self.assertNotIn('"android.permission.SYSTEM_APPLICATION_OVERLAY"',
                         read(os.path.join(APP, "etc", "privapp-permissions-prism.xml")))
        self.assertIn('certificate: "platform"', read(os.path.join(APP, "Android.bp")))
        overlay = read(os.path.join(SRC, "ShutdownCountdownOverlay.java"))
        self.assertIn("lp.setSystemApplicationOverlay(true)", overlay)
        # inside show()'s try, so a refusal ends in cancelClosed() and never a turn off
        show = overlay[overlay.index("boolean show()"):overlay.index("private void firstFrame")]
        self.assertLess(show.index("try {"), show.index("setSystemApplicationOverlay"))
        self.assertLess(show.index("setSystemApplicationOverlay"), show.index("cancelClosed()"))
        self.assertIn("removeOnDrawListener", overlay)

    def test_countdown_fails_closed(self):
        core = read(os.path.join(CORE, "ShutdownCountdown.java"))
        # the armed check comes before the dry-run read and the turn off, and a throwing read means not armed
        self.assertRegex(core, r"catch \(RuntimeException e\) \{\s*armed = false;")
        self.assertLess(core.index("host.stillArmed()"), core.index("host.dryRun()"))
        overlay = read(os.path.join(SRC, "ShutdownCountdownOverlay.java"))
        # the count starts only from the first drawn frame
        self.assertEqual(overlay.count("countdown.start()"), 1)
        self.assertIn("firstFrame", overlay)
        # Cancel writes row 0 itself before closing the timer
        body = overlay[overlay.index("private void cancelClosed()"):]
        self.assertLess(body.index("GeneralTimerSession.KEY"), body.index("owner.closeTimer()"))
        service = read(os.path.join(SRC, "ShutdownTimerService.java"))
        self.assertIn("countdown not shown, timer closed", service)
        self.assertIn("15000", service)

    def test_power_strings_are_vavas(self):
        # The recorded PowerMenu.apk table (spec, Texts) in all 9 locales + default, except
        # the texts Prism words itself (PRISM_TIP, PRISM_TEXT).
        table = expected_texts()
        self.assertEqual(sorted(table), sorted(LOCALE_DIRS.values()))
        for values_dir, expected in table.items():
            self.assertEqual(len(expected), 8, values_dir)
            self.assertEqual(shipped_texts(values_dir), expected, values_dir)
        act = read(os.path.join(SRC, "PowerMenuActivity.java"))
        self.assertIn("getString(R.string.general_close) : GeneralTimerSession.MINUTES[p]", act)
        self.assertNotIn("R.string.str_close", act)

    def test_no_extra_power_texts(self):
        table = recorded_texts()
        for values_dir in LOCALE_DIRS.values():
            for name in shipped_texts(values_dir):
                self.assertIn(name, table[values_dir], "%s: %s is not a PowerMenu text" % (values_dir, name))
        # no other resource file declares one of these names
        names = set(table["values"])
        for dirpath, _, files in os.walk(RES):
            for f in files:
                if f.endswith(".xml") and f != "strings_power.xml" and "values" in dirpath:
                    for n in names:
                        self.assertNotIn('name="%s"' % n, read(os.path.join(dirpath, f)), os.path.join(dirpath, f))

    def test_power_menu_manifest_and_hook(self):
        manifest = re.sub(r"<!--.*?-->", "", read(MANIFEST), flags=re.S)
        m = re.search(r'<activity android:name="\.PowerMenuActivity"[^>]*>', manifest, flags=re.S)
        self.assertIsNotNone(m)
        for want in ('android:exported="false"', 'android:excludeFromRecents="true"', 'android:launchMode="singleTask"'):
            self.assertIn(want, m.group(0))
        a = re.search(r'<activity-alias android:name="\.PowerMenuHook"[^>]*>', manifest, flags=re.S)
        self.assertIsNotNone(a)
        self.assertIn('android:targetActivity=".PowerMenuActivity"', a.group(0))
        self.assertIn('android:exported="true"', a.group(0))
        self.assertIn('android:permission="android.permission.WRITE_SECURE_SETTINGS"', a.group(0))
        self.assertNotIn("intent-filter", manifest[manifest.index(".PowerMenuActivity"):][:600])

    def test_power_menu_state_and_hook_rules(self):
        src = read(os.path.join(SRC, "PowerMenuActivity.java"))
        code = code_of(os.path.join(SRC, "PowerMenuActivity.java"))
        # power_state 1 on open, 0 on pause; the hook's read mode writes nothing (F2)
        self.assertRegex(code, r"setPowerState\(1\)")
        self.assertRegex(code, r"setPowerState\(0\)")
        body = code[code.index("private void setPowerState"):]
        self.assertRegex(body[:200], r"if \(readOnly\) return;")
        self.assertIn("power menu opened timer=", src)
        self.assertIn("power menu closed power_state=0", src)
        # the hook only acts through the alias; Turn Off from the hook needs confirm_off AND the armed setting (F4)
        self.assertIn('"org.prism.projector.PowerMenuHook"', src)
        gate = src[src.index("private boolean offAllowed"):][:260]
        self.assertRegex(gate, r'"confirm_off", false\) && "1"\.equals\(store\.get\(GeneralStore\.GLOBAL, ARMED_KEY\)\)')
        # Turn Off, Turn Off Screen and a started timer from the hook all pass that gate (or, for the timer, dry_run)
        hook = src[src.index("private void hook(Intent i)"):]
        timer = hook[hook.index('i.hasExtra("timer")'):hook.index('i.hasExtra("tile")')]
        self.assertRegex(timer, r'dry \|\| offAllowed\(i\)')
        self.assertLess(timer.index("offAllowed"), timer.index("startTimer(row, start, true)"))
        tile = hook[hook.index('i.hasExtra("tile")'):]
        self.assertRegex(tile, r"t == 0 \|\| t == 2")
        self.assertLess(tile.index("offAllowed(i)"), tile.index("tileScreenOff()"))
        self.assertLess(tile.index("offAllowed(i)"), tile.index("tileOff()"))
        self.assertIn("a timer is set", tile)  # tile=1 refused while a timer is set
        # a timer started from the real UI clears a stale dry-run flag first; the hook's start does not
        self.assertRegex(src, r"if \(!fromHook\) clearStaleDryRun\(\);")
        self.assertRegex(code, r'put\(GeneralStore\.GLOBAL, ShutdownCountdownOverlay\.DRY_RUN_KEY, ""\)')
        self.assertIn("startTimer(dial.position(), System.currentTimeMillis(), false)", src)
        # the open line is written once per open, and updateUi runs on resume (VAVA)
        self.assertIn("if (openMode == want) return;", src)
        self.assertRegex(src, r"markOpen\(\);\s+updateUi\(\);")
        self.assertIn('"prism_power_off_armed"', src)
        # dry_run is the setting, set to 1 only, never a static flag (F3)
        self.assertIn("ShutdownCountdownOverlay.DRY_RUN_KEY, \"1\"", src)
        self.assertNotIn("dryRun", code)
        # the only ways out are PowerCalls: no direct power call, no VAVA component
        self.assertEqual(len(re.findall(r"PowerCalls\.turnOff\(", code)), 1)
        self.assertEqual(len(re.findall(r"PowerCalls\.screenOff\(", code)), 1)
        # timer: the toast text is str_timer_tip, the service commands are VAVA's
        self.assertIn("R.string.str_timer_tip", src)
        self.assertIn("ShutdownTimer.UPDATE : ShutdownTimer.INIT", src)

    def test_power_menu_look_is_prism_glass(self):
        """The power menu uses Prism's own dark glass look (user ruling 2026-12-15, replacing the exact-VAVA look):
        an overlay over the live picture, a glass card holding the three tiles and Cancel Timing, Prism's shared Ui
        colours and focus constants, vector icons only. VAVA's features stay; VAVA's colours are gone."""
        ui_path = os.path.join(SRC, "PowerUi.java")
        act_path = os.path.join(SRC, "PowerMenuActivity.java")
        ui, act = code_of(ui_path), code_of(act_path)
        # focus look: white ring on brighter glass, scale 1.06, a tile that lost focus rests at 0.85
        self.assertIn("FOCUS_SCALE = 1.06f", ui)
        self.assertIn("LOST_ALPHA = 0.85f", ui)
        focus = ui[ui.index("static void tileFocus("):ui.index("static void cancelFocus(")]
        for want in ("Grow.set(tile, has ? FOCUS_SCALE : 1f)",
                     "setAlpha(has ? 1f : LOST_ALPHA)", "setActivated(has)"):
            self.assertIn(want, focus)
        self.assertRegex(ui, r"state_activated\}, Ui\.shape\(Ui\.FILL_ON, r, Ui\.ringWidth\(c\), Ui\.RING\)")
        # text and accent colours are Prism's shared palette, not literals of their own
        self.assertIn("WHITE = Ui.INK_ON, DIM_TEXT = Ui.INK, ACCENT = Ui.ORANGE, TOAST_TEXT = Ui.INK_ON", ui)
        self.assertIn("Ui.glass(card, ", ui)
        self.assertIn("Ui.buttonBg(c, ", ui)
        self.assertIn("Ui.shape(Ui.GLASS_SOLID, ", ui)  # the toast pill
        # no colour of VAVA's old power menu is left (grey panel, teal gradient, light-grey ring)
        for vava in ("0xFF2C2C2C", "0xFF6D6D6D", "0xFF3C3C3C", "0xFF00877E", "0xFF00BFB2", "0xFF0BA49A", "0xFFF0F0F0"):
            self.assertNotIn(vava.lower(), (ui + act).lower(), vava)
        # an overlay: transparent root and window, no dim behind, the Overlay theme (the picture stays visible)
        root = ui[ui.index("static RelativeLayout root("):ui.index("static void card(")]
        self.assertIn("setBackgroundColor(Color.TRANSPARENT)", root)
        self.assertIn("clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)", root)
        self.assertIn("setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))", root)
        acts = {a.get(ANDROID + "name"): a for a in ET.parse(MANIFEST).getroot().iter("activity")}
        self.assertEqual(acts[".PowerMenuActivity"].get(ANDROID + "theme"), "@style/Overlay")
        # VAVA's three tiles in VAVA's order (Turn Off | Timed Shutdown with the dial | Turn Off Screen) and Cancel
        # Timing under the dial, all on one glass card drawn under them
        for want in ("PowerUi.tile(this, getString(R.string.str_timed_shutdown), 130, dv)",
                     "PowerUi.tile(this, getString(R.string.str_power_off), 116, PowerUi.ring(this, R.drawable.power_ic_off))",
                     "PowerUi.tile(this, getString(R.string.str_sleep), 116, PowerUi.ring(this, R.drawable.power_ic_screen_off))",
                     "cancel = PowerUi.button(this, getString(R.string.cancel_timing))",
                     "cp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)",
                     "cp.bottomMargin = PowerUi.dp(this, CANCEL_BOTTOM_DP)",
                     "CANCEL_BOTTOM_DP = TILE_BOTTOM_DP - 24 - 46",
                     "op.addRule(RelativeLayout.START_OF, timerTile.getId())",
                     "sp.addRule(RelativeLayout.END_OF, timerTile.getId())",
                     "PowerUi.card(root, offTile, sleepTile, timerTile, cancel)"):
            self.assertIn(want, act)
        self.assertEqual(len(re.findall(r"PowerUi\.tile\(", act)), 3, "exactly three tiles")
        # never BELOW the dial tile: RelativeLayout adds the anchor's own bottom margin (117 dp), which put Cancel
        # Timing and the card's bottom below the screen (UI walk S2)
        self.assertNotIn("RelativeLayout.BELOW, timerTile", act)
        self.assertIn("root.addView(card, 0, lp)", ui)  # the card is the first child: drawn under the tiles
        self.assertIn("PowerUi.tileFocus(v, has)", act)
        self.assertIn("PowerUi.cancelFocus(cancel, timerTile, has)", act)
        # no image file copied from VAVA: the power icons are our own vector drawings, nothing else named power_*
        for name in ("power_ic_off", "power_ic_timer", "power_ic_screen_off", "power_ic_arrow_up", "power_ic_arrow_down"):
            path = os.path.join(RES, "drawable", name + ".xml")
            self.assertTrue(os.path.isfile(path), name)
            self.assertIn("<vector", read(path), name)
        for dirpath, _, files in os.walk(RES):
            bitmaps = [f for f in files if f.startswith("power_") and not f.endswith(".xml")]
            self.assertEqual(bitmaps, [], "power menu bitmaps in %s" % os.path.relpath(dirpath, RES))
        self.assertNotRegex(ui + act, r"R\.mipmap\.|ic_clock_normal|ic_sleep_normal|ic_powering")

    # ---- Task 5: boot-to-input moves to Prism --------------------------------------------------------------

    def test_no_ps_component_disabled(self):
        # VAVA's ProjectorSettings is never disabled: Prism's HOME filter (priority 2) beats its HomeActivity (1)
        sh = read(os.path.join(PRODUCT, "prebuilt", "chroma-smc.sh"))
        disabled = re.findall(r"pm disable (\S+)", sh)
        self.assertEqual(disabled, ["$M"], "only MonitorService is ever disabled (and put back)")
        self.assertIn("M=$P/.service.MonitorService", sh)
        self.assertNotRegex(sh, r"pm (?:disable|disable-user|hide|suspend)[^\n]*projectorsettings")
        setup_java = os.path.join(SRC, "SetupActivity.java")
        home_java = os.path.join(SRC, "HomeActivity.java")
        boot_java = os.path.join(SRC, "BootHomeActivity.java")
        cards_java = os.path.join(SRC, "InputCardsReceiver.java")
        for f in java_files():
            if os.path.abspath(f) == os.path.abspath(cards_java):
                # the input cards for other home screens: only Prism's own .Tile* aliases (test_prism_tiles.py)
                code = code_of(f)
                # one ComponentName, built from Prism's own package and a core InputCards alias, and the one
                # setComponentEnabledSetting call writes exactly that cn; no other way to name a component
                self.assertEqual(re.findall(r"new ComponentName\(([^;]*)\);", code),
                                 ["c.getPackageName(), c.getPackageName() + card.alias"], f)
                self.assertEqual(re.findall(r"setComponentEnabledSetting\(\s*(\w+)\s*,", code), ["cn"], f)
                self.assertNotRegex(code, r"unflattenFromString|createRelative|ComponentName\.\w+\(", f)
                self.assertNotRegex(code, r"pm\s+disable", f)
                continue
            if os.path.abspath(f) == os.path.abspath(boot_java):
                # the boot screen enables setup (the one ENABLED call, checked below); it never disables anything
                self.assertNotRegex(code_of(f), r"pm\s+disable", f)
                continue
            if os.path.abspath(f) in (os.path.abspath(setup_java), os.path.abspath(home_java)):
                # first setup disables its own HOME activity when it is done; Home does the same on its first frame
                # once prism_setup_done=1, nothing else (below)
                self.assertNotRegex(code_of(f), r"pm\s+disable", f)
                continue
            self.assertNotRegex(code_of(f), r"setComponentEnabledSetting|pm\s+disable", f)
        setup = code_of(setup_java)
        self.assertEqual(len(re.findall(r"setComponentEnabledSetting", setup)), 1)
        call = re.search(r"setComponentEnabledSetting\(\s*(\w+),\s*([\w.]+),", setup)
        self.assertIsNotNone(call)
        self.assertEqual(call.group(2), "PackageManager.COMPONENT_ENABLED_STATE_DISABLED")
        self.assertRegex(setup, call.group(1) + r" = new ComponentName\(this, SetupActivity\.class\)")
        self.assertNotIn("COMPONENT_ENABLED_STATE_ENABLED", setup)
        self.assertNotIn("COMPONENT_ENABLED_STATE_DEFAULT", setup)
        # Home: the same single call (SetupActivity only, DISABLED, DONT_KILL_APP), only when the component is ENABLED
        home = code_of(home_java)
        self.assertEqual(len(re.findall(r"setComponentEnabledSetting\(", home)), 1)
        hcall = re.search(r"setComponentEnabledSetting\(\s*(\w+),\s*([\w.]+),\s*([\w.]+)\)", home)
        self.assertIsNotNone(hcall)
        self.assertEqual(hcall.group(2), "PackageManager.COMPONENT_ENABLED_STATE_DISABLED")
        self.assertEqual(hcall.group(3), "PackageManager.DONT_KILL_APP")
        self.assertRegex(home, hcall.group(1) + r" = new ComponentName\(this, SetupActivity\.class\)")
        self.assertIn("SetupDone.isDone(store)", home)
        self.assertIn("getComponentEnabledSetting(", home)
        body = home[home.index("void disableFinishedSetup("):]
        body = body[:body.index("\n    }")]
        i_done, i_state = body.index("SetupDone.isDone(store)"), body.index("getComponentEnabledSetting(")
        i_set = body.index("setComponentEnabledSetting(")
        self.assertLess(i_done, i_set, "the done check comes before the disable call")
        self.assertLess(i_state, i_set, "the ENABLED check comes before the disable call")
        self.assertRegex(body[:i_set], r"if \(!SetupDone\.isDone\(store\)\) return;")
        self.assertRegex(body[:i_set], r"getComponentEnabledSetting\(\w+\) != PackageManager\.COMPONENT_ENABLED_STATE_ENABLED\) return;")
        self.assertNotIn("COMPONENT_ENABLED_STATE_DEFAULT", home)

    def test_boot_home_enables_setup_only_after_the_decision(self):
        # BootHomeActivity: exactly one setComponentEnabledSetting, ENABLED + DONT_KILL_APP, on SetupActivity only,
        # reached only when SetupBootDecision says START_SETUP and this is not a dry run (guards before it)
        boot = code_of(os.path.join(SRC, "BootHomeActivity.java"))
        self.assertEqual(len(re.findall(r"setComponentEnabledSetting\(", boot)), 1)
        call = re.search(r"setComponentEnabledSetting\(\s*(\w+),\s*([\w.]+),\s*([\w.]+)\)", boot)
        self.assertIsNotNone(call)
        self.assertEqual(call.group(2), "PackageManager.COMPONENT_ENABLED_STATE_ENABLED")
        self.assertEqual(call.group(3), "PackageManager.DONT_KILL_APP")
        self.assertRegex(boot, call.group(1) + r" = new ComponentName\(app, SetupActivity\.class\)")
        self.assertNotIn("COMPONENT_ENABLED_STATE_DISABLED", boot)
        self.assertNotIn("COMPONENT_ENABLED_STATE_DEFAULT", boot)
        body = boot[boot.index("boolean setupFirst("):]
        body = body[:body.index("\n    }\n")]
        i_set = body.index("setComponentEnabledSetting(")
        before = body[:i_set]
        self.assertIn("SetupBootDecision.decide(store)", before)
        self.assertRegex(before, r"if \(a == SetupBootDecision\.Action\.NONE\) return false;")
        self.assertRegex(before, r"if \(dry\) \{[^}]*return false;")
        self.assertRegex(before, r"if \(a == SetupBootDecision\.Action\.MARK_DONE\) \{[^}]*return false;")
        # N1: started as the real Home activity (MAIN + CATEGORY_HOME + our package) once enabled, so a later Home press
        # reuses the instance; the plain explicit start is only the fallback when the enable did not take
        raw_boot = read(os.path.join(SRC, "BootHomeActivity.java"))
        self.assertRegex(raw_boot, r"new Intent\(Intent\.ACTION_MAIN\)\.addCategory\(Intent\.CATEGORY_HOME\)\.setPackage\(app\.getPackageName\(\)\)")
        self.assertRegex(raw_boot, r"enabled\s*\?\s*new Intent\(Intent\.ACTION_MAIN\)\.addCategory\(Intent\.CATEGORY_HOME\)")
        self.assertIn("go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)", raw_boot)
        # N2/M2: this boot's jump marker is consumed only AFTER the wizard started (a failed start keeps the normal jump)
        self.assertLess(raw_boot.index("app.startActivity(go.addFlags"), raw_boot.index("BootInput.decide(store, -1, bootCount);"))
        self.assertEqual(raw_boot.count("BootInput.decide(store, -1, bootCount);"), 1)
        # `enabled` comes only from the read-back of the component state
        self.assertRegex(raw_boot, r"enabled = app\.getPackageManager\(\)\.getComponentEnabledSetting\(setup\)\s*==\s*PackageManager\.COMPONENT_ENABLED_STATE_ENABLED;")
        self.assertEqual(len(re.findall(r"\benabled = ", raw_boot)), 2, "declared false, then set once from the read-back")
        self.assertIn("boolean enabled = false;", raw_boot)
        # M1/M3: SetupActivity consumes the marker on a real SHOW start, the safety net and completedHere
        sa = read(os.path.join(SRC, "SetupActivity.java"))
        self.assertRegex(sa, r"act == SetupGate\.Action\.SHOW && !dry\) \{[^}]*BootInput\.decide\(real, -1, ")
        self.assertIn("if (!dry && !isFinishing() && !completedHere && !alexaLaunched && flow != null && SetupDone.isDone(store)) {", sa)
        self.assertEqual(len(re.findall(r"completedHere = !dry;", sa)), 1, "set only in finishSetup")
        fin = sa[sa.index("void finishSetup("):]
        self.assertLess(fin.index("completedHere = !dry;"), fin.index("busy = true;"))
        self.assertIn("(alexaLaunched || completedHere)", sa)
        self.assertRegex(sa, r"if \(step == null \|\| changing \|\| completedHere\) return;")
        # Prism's only HOME filters: SetupActivity (3) and BootHomeActivity (2)
        mf = re.sub(r"<!--.*?-->", "", read(MANIFEST), flags=re.S)
        homes = []
        for chunk in re.split(r"(?=<activity(?:-alias)?[ ])", mf)[1:]:
            nm = re.match(r'<activity(?:-alias)? android:name="(\.\w+)"', chunk)
            if nm and "android.intent.category.HOME" in chunk.split("</activity>")[0]:
                homes.append(nm.group(1))
        self.assertEqual(sorted(homes), [".BootHomeActivity", ".SetupActivity"])
        # it runs at the very start of the decision, before the boot marker and the wake register are read
        run = boot[boot.index("private static void run("):]
        self.assertLess(run.index("setupFirst(app, store, dry, bootCount)"), run.index("BootInput.peek("))
        self.assertLess(run.index("setupFirst(app, store, dry, bootCount)"), run.index("bootWakeReason()"))

    def test_boot_home_manifest(self):
        manifest = re.sub(r"<!--.*?-->", "", read(MANIFEST), flags=re.S)
        m = re.search(r'<activity android:name="\.BootHomeActivity"[^>]*>(.*?)</activity>', manifest, flags=re.S)
        self.assertIsNotNone(m)
        head = re.search(r'<activity android:name="\.BootHomeActivity"[^>]*>', manifest, flags=re.S).group(0)
        for want in ('android:theme="@android:style/Theme.Translucent.NoTitleBar"', 'android:excludeFromRecents="true"',
                     'android:noHistory="true"'):
            self.assertIn(want, head)
        filt = re.search(r'<intent-filter ([^>]*)>(.*?)</intent-filter>', m.group(1), flags=re.S)
        self.assertIsNotNone(filt)
        self.assertIn('android:priority="2"', filt.group(1))          # > PS HomeActivity's 1 (Task 1, F17)
        self.assertEqual(sorted(re.findall(r'<(?:action|category) android:name="([^"]+)"', filt.group(2))),
                         ["android.intent.action.MAIN", "android.intent.category.DEFAULT",
                          "android.intent.category.HOME"])
        a = re.search(r'<activity-alias android:name="\.BootInputHook"[^>]*>', manifest, flags=re.S)
        self.assertIsNotNone(a)
        self.assertIn('android:targetActivity=".BootHomeActivity"', a.group(0))
        self.assertIn('android:permission="android.permission.WRITE_SECURE_SETTINGS"', a.group(0))
        # BootHomeActivity (2) and the first setup (3, shipped disabled) are the only HOME filters
        self.assertEqual(len(re.findall(r"android\.intent\.category\.HOME", manifest)), 2, "two HOME filters")
        s = re.search(r'<activity android:name="\.SetupActivity"[^>]*>(.*?)</activity>', manifest, flags=re.S)
        self.assertIsNotNone(s)
        self.assertIn('android:enabled="false"', re.search(r'<activity android:name="\.SetupActivity"[^>]*>', manifest).group(0))
        self.assertIn('android:priority="3"', s.group(1))
        h = re.search(r'<activity-alias android:name="\.SetupHook"[^>]*>', manifest)
        self.assertIsNotNone(h)
        self.assertIn('android:permission="android.permission.WRITE_SECURE_SETTINGS"', h.group(0))

    def test_boot_home_rules(self):
        act = code_of(os.path.join(SRC, "BootHomeActivity.java"))
        raw = read(os.path.join(SRC, "BootHomeActivity.java"))
        # once per boot through BootInput (marker + boot count), nothing parsed or written here
        self.assertIn("BootInput.decide(store, wake, bootCount)", act)
        self.assertIn("BootInput.peek(store, wake, bootCount)", act)
        self.assertIn("Settings.Global.BOOT_COUNT", act)
        self.assertNotIn("general_last_channel", raw)
        self.assertNotIn("general_default_boot_channel", raw)
        self.assertNotRegex(act, r"parseInt|\.put\(")
        self.assertEqual(act.count("BootInput.recordHome(store)"), 2, "DONE and HOME both record Home")
        done = act[act.index("target == BootInput.DONE"):act.index("InputIds.valid(target)")]
        self.assertIn("BootInput.recordHome(store)", done)
        self.assertLess(done.index("recordHome"), done.index("forwardHome"))
        self.assertNotIn("BootInput.decide(store", done)
        # DONE is handled before anything is started; a source id is a VIEW_INPUTS jump, home goes to the forwarder
        self.assertIn("target == BootInput.DONE", act)
        self.assertLess(act.index("target == BootInput.DONE"), act.index("InputIds.valid(target)"))
        self.assertIn("com.android.tv.action.VIEW_INPUTS", raw)
        self.assertIn('"showSourceId"', raw)
        # home goes to Prism's own forwarder (VavaMenu, which held it before, is no longer in the image)
        self.assertIn("HomeForwarder.forward(app)", raw)
        self.assertNotIn("vavamenu", raw)
        # the hook: dry_run only through the alias, and a dry run returns before any start or write
        self.assertIn('HOOK = "org.prism.projector.BootInputHook"', raw)
        self.assertIn("viaHook(getIntent()) && getIntent().getBooleanExtra(\"dry_run\", false)", raw)
        dry = act.index("if (dry) return;")
        self.assertLess(raw.index("if (dry) return;"), raw.index('app.startActivity(new Intent("com.android.tv.action.VIEW_INPUTS")'))
        self.assertLess(dry, act.index("recordHome"))
        self.assertIn("dry ? BootInput.peek(", act)
        self.assertIn("dry_run=", raw)
        # off the main thread (the HIDL read refuses it); the next screen starts BEFORE finish() (I1), under one lock (I2)
        self.assertIn("new Thread(", act)
        self.assertNotRegex(act, r"onCreate\(Bundle b\) \{[^}]*?\n        finish\(\);\n    \}")
        self.assertEqual(act.count("finish();"), 1)
        self.assertIn("finally {\n                runOnUiThread(", act)
        self.assertLess(act.index("run(app, dry);"), act.index("finish();"))
        self.assertRegex(act, r"static final Object LOCK = new Object\(\)")
        body = act[act.index("private static void run("):act.index("private static String name(")]
        lock = body[body.index("synchronized (LOCK) {"):]
        for want in ("BootInput.decide(store", "InputIds.valid(target)", "startActivity", "forwardHome(app)"):
            self.assertIn(want, lock)
        self.assertLess(body.index("synchronized (LOCK)"), body.index("BootInput.decide(store"))
        # M1: the marker is checked before the wake register is read
        self.assertLess(lock.index("BootInput.peek(store, -1, bootCount)"), lock.index("bootWakeReason()"))
        # M2: the hook javadoc says a hook run without dry_run is the real jump
        self.assertIn("uses up this boot's jump", raw)

    def test_privapp_lists_only_privileged(self):
        """A9: the privapp file lists exactly the privileged permissions Prism requests (levels read from the A13
        framework: source manifest and framework-res.apk agree), and no longer says "not read"."""
        priv = read(os.path.join(APP, "etc", "privapp-permissions-prism.xml"))
        listed = re.findall(r'<permission name="android\.permission\.(\w+)" />', priv)
        self.assertEqual(sorted(listed), sorted([
            "WRITE_SECURE_SETTINGS", "MODIFY_AUDIO_ROUTING", "BLUETOOTH_PRIVILEGED", "LOCAL_MAC_ADDRESS",
            "PACKAGE_USAGE_STATS", "SET_TIME_ZONE", "CHANGE_CONFIGURATION", "CHANGE_COMPONENT_ENABLED_STATE",
            "REAL_GET_TASKS", "MEDIA_CONTENT_CONTROL",
            "MODIFY_PHONE_STATE",   # BluetoothDevice.connect / disconnect
            "REBOOT",               # OtaFinishActivity: the second restart after an update
            # moved from VavaMenu: Interface downloads / hide, recent apps screen
            "INSTALL_PACKAGES", "MANAGE_USERS", "START_TASKS_FROM_RECENTS", "FORCE_STOP_PACKAGES"]))
        self.assertNotIn("not yet read", priv)
        self.assertNotIn("not read", priv)
        requested = re.findall(r'<uses-permission android:name="android\.permission\.(\w+)"', read(MANIFEST))
        for p in listed:
            self.assertIn(p, requested, p)

    def test_other_home_skips_stubs(self):
        """A5: Home is never passed to ourselves, a FallbackHome, VAVA ProjectorSettings' HomeActivity stub or the TV
        provisioning stub, so no Home loop is possible (with nothing else left the screen is "stranded")."""
        raw = read(os.path.join(SRC, "BootHomeActivity.java"))
        act = code_of(os.path.join(SRC, "BootHomeActivity.java"))
        m = re.search(r'static final String\[\] NOT_A_HOME = \{([^}]*)\};', raw)
        self.assertIsNotNone(m, "NOT_A_HOME list missing")
        self.assertEqual(sorted(re.findall(r'"([^"]+)"', m.group(1))),
                         ["com.android.tv.provision", "com.smc.android.projectorsettings"])
        body = act[act.index("private static ComponentName otherHome("):act.index("private static boolean viaHook(")]
        loop = body[body.index("for (ResolveInfo r : homes)"):body.index("return best == null")]
        skips = loop[:loop.index("if (best == null ||")]
        self.assertIn("app.getPackageName().equals(r.activityInfo.packageName)", skips)
        self.assertIn('r.activityInfo.name.endsWith("")', skips)        # FallbackHome (string text blanked)
        self.assertIn('"FallbackHome"', raw)
        self.assertIn("Arrays.asList(NOT_A_HOME).contains(r.activityInfo.packageName)", skips)
        self.assertEqual(skips.count("continue;"), 3)
        self.assertIn("stranded = true;", act)


if __name__ == "__main__":
    unittest.main()
