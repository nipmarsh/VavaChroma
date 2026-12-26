"""Remote pairing rewrite: VAVA's text, AutoPair's numbers and the safety rules of our pairing code.

VAVA's resources come from `tools/aosp/dump-vava-res.sh` (build/vava-res, git-ignored); the AutoPair smali from
build/vsmali/AutoPair. Tests that need them skip when they are missing. Host-only:
    python3 -m unittest tools/tests/test_remote_pairing.py -v
"""
import glob
import os
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
APP = os.path.join(ROOT, "tools", "aosp", "device", "chroma", "apps", "Prism")
RES = os.path.join(APP, "res")
DUMP = os.path.join(ROOT, "build", "vava-res")
AP_SMALI = os.path.join(ROOT, "build", "vsmali", "AutoPair", "com", "mediatek", "autopair")
COMPAT = os.path.join(ROOT, "tools", "aosp", "compat")
SESSION = os.path.join(APP, "core", "org", "prism", "projector", "core", "RemotePairSession.java")
NEED_DUMP = "run tools/aosp/dump-vava-res.sh first"

LOCALE_DIR = {"": "values", "de-rDE": "values-de", "fr-rFR": "values-fr", "es-rES": "values-es",
              "it-rIT": "values-it", "ja-rJP": "values-ja", "pt-rPT": "values-pt", "ar": "values-ar",
              "zh-rCN": "values-zh-rCN", "zh-rTW": "values-zh-rTW"}
# our name -> AutoPair's name (the overlay: bond_start.xml title/tips/success, buttons, "Device ... paired" line)
OVERLAY = {
    "remote_overlay_title": "str_connect_remote",
    "remote_overlay_tip_1": "str_pair_tip_1", "remote_overlay_tip_2": "str_pair_tip_2",
    "remote_overlay_tip_3": "str_pair_tip_3",
    "remote_overlay_success": "str_pair_success",
    "remote_overlay_ok": "str_pair_ok", "remote_overlay_retry": "str_pair_retry",
    "remote_overlay_cancel": "str_pair_cancel",
    "remote_overlay_failed": "str_pair_failed",
    "remote_paired_start": "paired_text_start", "remote_paired_pairing": "paired_text_pairing",
    "remote_paired_bonded": "paired_text_bonded", "remote_paired_end": "paired_text_end",
    "remote_paired_failed": "paired_text_failed",
}

# Prism's own wording where VAVA's text is wrong or unclear ("Ripensa" = "rethink", "glued" for paired; user,
# 2026-12-26: "Check if translations are ok too. Correct, meaningful"). Only these entries are compared against the
# corrected value; every other string must equal VAVA's.
CORRECTED = {
    "str_connect_remote": {
        "es-rES": "Conectar el mando",
        "ja-rJP": "リモコンを接続",
        "pt-rPT": "Ligar o telecomando",
        "ar": "توصيل جهاز التحكم عن بعد",
        "zh-rCN": "连接遥控器",
    },
    "str_pair_tip_1": {
        "": "Hold「 」",
        "de-rDE": "Halten Sie「 」",
        "fr-rFR": "Maintenez「 」",
        "es-rES": "Mantenga pulsados「 」",
        "it-rIT": "Tieni premuti「 」",
        "ja-rJP": "「 」",
        "pt-rPT": "Mantenha premidos「 」",
        "ar": "اضغط مع الاستمرار على「 」",
        "zh-rCN": "同时按住「 」",
        "zh-rTW": "同時按住「 」",
    },
    "str_pair_tip_2": {
        "": "and!",
        "de-rDE": "und!",
        "fr-rFR": "et!",
        "es-rES": "y!",
        "it-rIT": "e!",
        "ja-rJP": "と!",
        "pt-rPT": "e!",
        "ar": "و!",
        "zh-rCN": "和!",
        "zh-rTW": "和!",
    },
    "str_pair_tip_3": {
        "": "for 3 seconds to pair the remote by Bluetooth. After that, it works in any direction.",
        "de-rDE": "3 Sekunden lang gedrückt, um die Fernbedienung per Bluetooth zu koppeln. Danach funktioniert sie in jede Richtung.",
        "fr-rFR": "pendant 3 secondes pour appairer la télécommande en Bluetooth. Elle fonctionne ensuite dans toutes les directions.",
        "es-rES": "durante 3 segundos para emparejar el mando por Bluetooth. Después funciona en cualquier dirección.",
        "it-rIT": "per 3 secondi per associare il telecomando via Bluetooth. Poi funziona in qualsiasi direzione.",
        "ja-rJP": "を3秒間長押しすると、リモコンをBluetoothでペアリングします。その後はどの方向からでも操作できます。",
        "pt-rPT": "durante 3 segundos para emparelhar o telecomando por Bluetooth. Depois funciona em qualquer direção.",
        "ar": "لمدة 3 ثوانٍ لإقران جهاز التحكم عبر Bluetooth. بعد ذلك يعمل في أي اتجاه.",
        "zh-rCN": "3 秒，即可通过蓝牙配对遥控器。配对后可从任意方向操作。",
        "zh-rTW": "3 秒，即可透過藍牙配對遙控器。配對後可從任意方向操作。",
    },
    "str_pair_success": {
        "es-rES": "¡Mando conectado correctamente!",
        "ja-rJP": "リモコンを接続しました！",
        "pt-rPT": "Telecomando ligado com êxito!",
        "ar": "تم توصيل جهاز التحكم عن بعد بنجاح!",
        "zh-rCN": "成功连接遥控器！",
    },
    "str_pair_ok": {
        "": "OK",
        "de-rDE": "OK",
        "fr-rFR": "OK",
        "es-rES": "Aceptar",
        "it-rIT": "OK",
        "ja-rJP": "OK",
        "pt-rPT": "OK",
        "ar": "حسنًا",
        "zh-rTW": "確定",
    },
    "str_pair_retry": {
        "de-rDE": "Wiederholen",
        "fr-rFR": "Réessayer",
        "it-rIT": "Riprova",
        "pt-rPT": "Tentar novamente",
        "zh-rCN": "重试",
    },
    "str_pair_cancel": {
        "fr-rFR": "Annuler",
        "ja-rJP": "キャンセル",
        "ar": "إلغاء",
    },
    "str_pair_failed": {
        "fr-rFR": "Échec de l'appairage de la télécommande",
        "es-rES": "No se pudo emparejar el mando",
        "it-rIT": "Associazione del telecomando non riuscita",
        "pt-rPT": "Falha ao emparelhar o telecomando",
        "ar": "فشل إقران جهاز التحكم عن بعد",
        "zh-rCN": "遥控器配对失败",
    },
    "paired_text_start": {
        "zh-rCN": "设备",
    },
    "paired_text_pairing": {
        "": "pairing.",
        "de-rDE": "wird gekoppelt.",
        "fr-rFR": "appairage en cours.",
        "es-rES": "emparejándose.",
        "it-rIT": "associazione in corso.",
        "pt-rPT": "a emparelhar.",
        "ar": "جارٍ الإقران.",
        "zh-rCN": "自动配对.",
    },
    "paired_text_bonded": {
        "": "connected.",
        "fr-rFR": "associé.",
        "es-rES": "vinculado.",
        "it-rIT": "associato.",
        "ja-rJP": "登録済み.",
        "pt-rPT": "ligado.",
        "zh-rCN": "已连接.",
        "zh-rTW": "已連線.",
    },
    "paired_text_end": {
        "fr-rFR": "appairé.",
        "es-rES": "emparejado.",
        "it-rIT": "associato.",
        "zh-rCN": "已配对.",
    },
    "paired_text_failed": {
        "": "could not be paired.",
        "de-rDE": "wurde nicht gekoppelt.",
        "fr-rFR": "n'a pas pu être appairé.",
        "es-rES": "no se pudo emparejar.",
        "it-rIT": "non è stato associato.",
        "pt-rPT": "não foi emparelhado.",
        "ar": "فشل الإقران.",
        "zh-rCN": "自动配对失败.",
        "zh-rTW": "自動配對失敗.",
    },
}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def unescape(s):
    """Android string unescaping for the few escapes our files use."""
    return re.sub(r"\\(.)", lambda m: {"n": "\n", "t": "\t"}.get(m.group(1), m.group(1)), s)


def vava_strings(app):
    """{name: {locale: text}} from `aapt2 dump resources`."""
    path = os.path.join(DUMP, app + ".res.txt")
    out, cur = {}, None
    for line in read(path).splitlines():
        m = re.match(r"\s+resource 0x\w+ string/(\S+)", line)
        if m:
            cur = m.group(1)
            continue
        if re.match(r"\s+resource ", line):
            cur = None
            continue
        m = re.match(r'\s+\((.*?)\) "(.*)"\s*$', line)
        if m and cur:
            out.setdefault(cur, {})[m.group(1)] = m.group(2)
    return out


def our_strings(values_dir):
    root = ET.parse(os.path.join(RES, values_dir, "strings_remote.xml")).getroot()
    return {e.get("name"): unescape(e.text or "") for e in root.findall("string")}


class VavaText(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not os.path.isfile(os.path.join(DUMP, "AutoPair.res.txt")):
            raise unittest.SkipTest(NEED_DUMP)
        cls.vava = vava_strings("AutoPair")

    def test_overlay_strings_match(self):
        for ours, theirs in OVERLAY.items():
            locales = self.vava[theirs]
            self.assertEqual(set(locales), set(LOCALE_DIR), theirs + ": VAVA's locales changed")
            for loc, text in locales.items():
                want = CORRECTED.get(theirs, {}).get(loc, text)
                self.assertEqual(our_strings(LOCALE_DIR[loc]).get(ours), want, "%s [%s]" % (ours, loc or "default"))

    def test_corrections_differ_from_vava(self):
        """A correction that equals VAVA's text is stale (remove it)."""
        for theirs, locs in CORRECTED.items():
            for loc, text in locs.items():
                self.assertNotEqual(self.vava[theirs][loc], text, "stale correction %s [%s]" % (theirs, loc))

    def test_no_extra_strings(self):
        for d in LOCALE_DIR.values():
            self.assertEqual(set(our_strings(d)), set(OVERLAY), d)


class AutoPairValues(unittest.TestCase):
    """The numbers RemotePairSession repeats from AutoPair (R 3.5)."""

    @classmethod
    def setUpClass(cls):
        if not os.path.isdir(AP_SMALI):
            raise unittest.SkipTest("build/vsmali/AutoPair is missing")
        cls.session = read(SESSION) if os.path.isfile(SESSION) else ""

    def java_int(self, name):
        m = re.search(r"\b%s\s*=\s*([0-9_]+)L?;" % name, self.session)
        self.assertIsNotNone(m, name + " missing in RemotePairSession")
        return int(m.group(1).replace("_", ""))

    def test_remote_names(self):
        if not os.path.isfile(os.path.join(DUMP, "AutoPair.res.txt")):
            self.skipTest(NEED_DUMP)
        res = read(os.path.join(DUMP, "AutoPair.res.txt"))
        m = re.search(r"array/supported_device_name\n\s+\(\) \(array\) size=\d+\n\s+\[(.*?)\]", res)
        self.assertIsNotNone(m)
        names = re.findall(r'"([^"]*)"', m.group(1))
        m = re.search(r"REMOTE_NAMES\s*=\s*\{(.*?)\}", self.session, re.S)
        self.assertIsNotNone(m)
        self.assertEqual(re.findall(r'"([^"]*)"', m.group(1)), names)

    def test_state_timers_are_20_seconds(self):
        smali = read(os.path.join(AP_SMALI, "AutoPairStateMachine$PairState.smali"))
        for state in ("BONDING", "CONNECTTING"):
            m = re.search(r'const-string v\d+, "%s"\n(?:.*\n){1,8}?\s+const/16 v\d+, (0x[0-9a-f]+)' % state, smali)
            self.assertIsNotNone(m, state)
            self.assertEqual(int(m.group(1), 16), 20000, state)
        self.assertEqual(self.java_int("BOND_TIMEOUT_MS"), 20000)
        self.assertEqual(self.java_int("CONNECT_TIMEOUT_MS"), 20000)

    def test_success_overlay_hides_after_one_second(self):
        lines = read(os.path.join(AP_SMALI, "AutoPairService.smali")).splitlines()
        # str_pair_success (0x7f1001a7) is set, then the hide message is posted with 0x3e8
        i = next(n for n, l in enumerate(lines) if "0x7f1001a7" in l)
        self.assertTrue(any("const-wide/16 v2, 0x3e8" in l for l in lines[i:i + 60]))
        self.assertEqual(self.java_int("OVERLAY_SUCCESS_HIDE_MS"), 1000)

    def test_back_guard(self):
        # WizardHook is no longer the reference (setup is Prism's); the stray IR Back guard stays at 2 s.
        self.assertEqual(self.java_int("BACK_GUARD_MS"), 2000)

    def test_bond_and_hid_constants(self):
        for name, value in (("BOND_NONE", 10), ("BOND_BONDING", 11), ("BOND_BONDED", 12), ("HID_CONNECTED", 2)):
            self.assertEqual(self.java_int(name), value, name)


class SafetyRules(unittest.TestCase):
    FORBIDDEN = re.compile(r"removeBond|cancelBondProcess|createBond|\.disable\(|setScanMode|setDiscoverableTimeout|"
                           r"persist\.bluetooth\.autopair|autopair_status|A002|writeCharacteristic|"
                           r"setPairingConfirmation|Settings\.(Global|Secure)\.put")
    REFLECTION = re.compile(r"Class\.forName|getDeclaredMethod|setAccessible")

    def files(self):
        pats = [os.path.join(APP, "src", "**", "Remote*.java"), os.path.join(APP, "core", "**", "RemotePair*.java"),
                os.path.join(COMPAT, "src", "org", "chroma", "compat", "AutoPairHook.java"),
                os.path.join(COMPAT, "src", "org", "chroma", "compat", "WizardHook.java"),
                os.path.join(COMPAT, "hook-autopair.py"), os.path.join(COMPAT, "hook-bootwizard.py")]
        found = sorted({f for p in pats for f in glob.glob(p, recursive=True)})
        return found

    @staticmethod
    def code(path):
        text = read(path)
        if path.endswith(".java"):
            text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
            text = re.sub(r"//[^\n]*", "", text)
        else:
            # comments (by token, so a "#" inside a string hides nothing) and docstrings only: a triple-quoted
            # smali template is code and stays scanned
            import ast, io, tokenize
            lines = text.splitlines()
            for node in ast.walk(ast.parse(text)):
                if isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
                    first = node.body[0] if node.body else None
                    if isinstance(first, ast.Expr) and isinstance(getattr(first, "value", None), ast.Constant) \
                            and isinstance(first.value.value, str):
                        for n in range(first.lineno - 1, first.end_lineno):
                            lines[n] = ""
            for tok in tokenize.generate_tokens(io.StringIO("\n".join(lines) + "\n").readline):
                if tok.type == tokenize.COMMENT:
                    row, col = tok.start
                    lines[row - 1] = lines[row - 1][:col]
            text = "\n".join(lines)
        return text

    def test_files_exist(self):
        self.assertTrue(self.files(), "no pairing source found")

    def test_forbidden_calls(self):
        for f in self.files():
            text = self.code(f)
            if os.path.basename(f) == "WizardHook.java":
                # the one allowed write: gf_language_changed
                text = re.sub(r"Settings\.(Global|Secure)\.put\w*\([^;]*gf_language_changed[^;]*;", "", text)
            m = self.FORBIDDEN.search(text)
            self.assertIsNone(m, "%s: %s" % (f, m and m.group(0)))

    def test_no_reflection_in_prism_remote_files(self):
        for f in self.files():
            if f.startswith(APP):
                self.assertIsNone(self.REFLECTION.search(self.code(f)), f)



# ---------------------------------------------------------------------------------------------------------------------
# Task B: the overlay (RemotePairActivity) and the AutoPair hook
# ---------------------------------------------------------------------------------------------------------------------

import shutil
import subprocess
import sys
import tempfile

PRISM_SRC = os.path.join(APP, "src", "org", "prism", "projector")
MANIFEST = os.path.join(APP, "AndroidManifest.xml")
HOOK_PY = os.path.join(COMPAT, "hook-autopair.py")
HOOK_JAVA = os.path.join(COMPAT, "src", "org", "chroma", "compat", "AutoPairHook.java")
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def java_code(path):
    """Java source without comments."""
    text = read(path)
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


class OverlayRules(unittest.TestCase):
    def component(self, tag, name):
        root = ET.parse(MANIFEST).getroot()
        found = [e for e in root.iter(tag) if e.get(ANDROID_NS + "name") == name]
        self.assertEqual(len(found), 1, name)
        return found[0]

    def test_manifest(self):
        a = self.component("activity", ".RemotePairActivity")
        self.assertEqual(a.get(ANDROID_NS + "exported"), "true")
        self.assertEqual(a.get(ANDROID_NS + "permission"), "android.permission.BLUETOOTH_PRIVILEGED")
        self.assertEqual(a.get(ANDROID_NS + "excludeFromRecents"), "true")
        self.assertEqual(a.get(ANDROID_NS + "launchMode"), "singleTask")
        h = self.component("activity-alias", ".RemotePairHook")
        self.assertEqual(h.get(ANDROID_NS + "targetActivity"), ".RemotePairActivity")
        self.assertEqual(h.get(ANDROID_NS + "permission"), "android.permission.WRITE_SECURE_SETTINGS")

    def test_fake_only_through_the_alias(self):
        code = java_code(os.path.join(PRISM_SRC, "RemotePairActivity.java"))
        self.assertIn('HOOK = "org.prism.projector.RemotePairHook"', code)
        self.assertRegex(code, r"getComponent\(\)\.getClassName\(\)")
        # the one read of the fake extra sits in the hook branch of begin()
        self.assertEqual(code.count("getStringExtra(EXTRA_FAKE)"), 1)
        m = re.search(r"hook = viaHook\(i\);.*?if \(hook\) \{(.*?)\} else \{", code, re.S)
        self.assertIsNotNone(m)
        self.assertIn("getStringExtra(EXTRA_FAKE)", m.group(1))

    def test_only_broadcasts_are_rescan_and_setup_step(self):
        sends = []
        for f in glob.glob(os.path.join(PRISM_SRC, "Remote*.java")) + [os.path.join(PRISM_SRC, "SetupRemoteStep.java")]:
            for m in re.finditer(r"sendBroadcast\w*\(", java_code(f)):
                sends.append(os.path.basename(f))
        self.assertEqual(sends, ["RemoteEvents.java", "RemoteEvents.java"])
        code = java_code(os.path.join(PRISM_SRC, "RemoteEvents.java"))
        m = re.search(r"static void requestScan\(Context c\) \{(.*?)\n    \}", code, re.S)
        self.assertIsNotNone(m)
        self.assertIn("sendBroadcast(new Intent(ACTION_RESCAN).setPackage(AUTOPAIR))", m.group(1))
        m = re.search(r"static void setupStep\(Context c, boolean on\) \{(.*?)\n    \}", code, re.S)
        self.assertIsNotNone(m)
        self.assertIn("sendBroadcast(new Intent(ACTION_SETUP_STEP).setPackage(AUTOPAIR).putExtra(EXTRA_ON, on))",
                      m.group(1))
        self.assertIn('ACTION_RESCAN = "org.chroma.compat.AUTOPAIR_RESCAN"', code)
        self.assertIn('ACTION_SETUP_STEP = "org.chroma.compat.AUTOPAIR_SETUP_STEP"', code)
        self.assertIn('AUTOPAIR = "com.mediatek.autopair"', code)
        # the setup step says when it shows (shown) and when it goes (hidden), nothing else sends it
        setup = java_code(os.path.join(PRISM_SRC, "SetupRemoteStep.java"))
        self.assertEqual(setup.count("RemoteEvents.setupStep(c, true)"), 1)
        self.assertEqual(setup.count("RemoteEvents.setupStep(c, false)"), 1)
        self.assertRegex(setup, r"public void hidden\(\) \{[^}]*RemoteEvents\.setupStep\(c, false\)")
        hook = java_code(HOOK_JAVA)
        self.assertIn('ACTION_SETUP_STEP = "org.chroma.compat.AUTOPAIR_SETUP_STEP"', hook)
        self.assertIn('EXTRA_ON = "on"', hook)

    def test_back_closes_on_tracked_key_up_only(self):
        code = java_code(os.path.join(PRISM_SRC, "RemotePairActivity.java"))
        down = re.search(r"public boolean onKeyDown\(int keyCode, KeyEvent e\) \{(.*?)\n    \}", code, re.S).group(1)
        back = re.search(r"if \(keyCode == KeyEvent\.KEYCODE_BACK\) \{(.*?)\n        \}", down, re.S).group(1)
        self.assertIn("e.getRepeatCount() == 0", back)
        self.assertIn("e.startTracking()", back)
        self.assertNotIn("finish()", back)
        up = re.search(r"public boolean onKeyUp\(int keyCode, KeyEvent e\) \{(.*?)\n    \}", code, re.S).group(1)
        self.assertIn("if (!e.isTracking() || e.isCanceled()) return true;", up)
        self.assertIn("finish()", up)
        self.assertNotIn("onBackPressed", code)

    def test_bonded_from_bond_state(self):
        code = java_code(os.path.join(PRISM_SRC, "RemotePairActivity.java"))
        m = re.search(r"private boolean bonded\(\) \{(.*?)\n    \}", code, re.S)
        self.assertIn("device.getBondState() == BluetoothDevice.BOND_BONDED", m.group(1))
        self.assertNotIn("session.log()", code)

    def test_rescan_only_from_retry(self):
        calls = {}
        for f in glob.glob(os.path.join(PRISM_SRC, "*.java")):
            n = java_code(f).count("RemoteEvents.requestScan(")
            if n:
                calls[os.path.basename(f)] = n
        self.assertEqual(calls, {"RemotePairActivity.java": 1})
        code = java_code(os.path.join(PRISM_SRC, "RemotePairActivity.java"))
        m = re.search(r"private void retry\(\) \{(.*?)\n    \}", code, re.S)
        self.assertIsNotNone(m)
        body = m.group(1)
        self.assertIn("RemoteEvents.requestScan(this)", body)
        self.assertIn("if (!session.retry(", body)
        self.assertRegex(body, r"if \(hook\) Log\.i\(TAG, \"remote rescan skipped \(test\)\"\);\s*else RemoteEvents")

    def test_setup_uses_the_shared_art(self):
        # setup: the shared rings, badge and glow around its own close-up remote (user's pick B of 2026-12-17)
        code = java_code(os.path.join(PRISM_SRC, "SetupRemoteStep.java"))
        self.assertIn("new RemoteArt.Rings(c, 1f)", code)
        self.assertIn("RemoteArt.badge(c, 1f)", code)
        self.assertIn("new RemoteArt.BadgeGlow(c)", code)
        self.assertIn("R.drawable.setup_remote_closeup", code)
        self.assertIn("R.drawable.setup_remote_closeup_hold", code)
        self.assertNotIn("RemoteArt.Remote", code)
        self.assertNotRegex(code, r"class (Art|Check|BadgeGlow|Rings)\b")
        self.assertIn("new RemoteArt.Remote(this, 0.5f)", java_code(os.path.join(PRISM_SRC, "RemotePairActivity.java")))
        res = os.path.join(APP, "res", "drawable")
        anim = read(os.path.join(res, "setup_remote_closeup_hold.xml"))
        self.assertIn('android:drawable="@drawable/setup_remote_closeup"', anim)
        art = read(os.path.join(res, "setup_remote_closeup.xml"))
        for target in re.findall(r'<target android:name="(\w+)"', anim):
            self.assertIn('android:name="%s"' % target, art)

    def test_setup_paired_only_on_the_input_connection(self):
        # review 2026-12-17 (Important): BT_PAIRED is any device's ACL connection, before the bond and HID; setup must
        # not show Paired on it, so a later bond or HID failure still shows on the step
        code = java_code(os.path.join(PRISM_SRC, "SetupRemoteStep.java"))
        self.assertIn("RemotePairSession.forSetup(", code)
        self.assertIn("new RemoteEvents(c, session, this::sync)", code)
        self.assertNotIn("ACTION_PAIRED", code)
        self.assertNotIn("registerReceiver", code)
        core = java_code(os.path.join(APP, "core", "org", "prism", "projector", "core", "RemotePairSession.java"))
        m = re.search(r"public boolean onAclPaired\(long nowMs\) \{(.*?)\n    \}", core, re.S)
        self.assertIn("if (setup || view != View.WAITING) return false;", m.group(1))


class AutoPairHookScript(unittest.TestCase):
    FILES = ("AutoPairService.smali", "AutoPairBluetoothDevice.smali", "AutoPairBluetoothDevice$2.smali",
             "AutoPairStateMachine.smali")

    def setUp(self):
        if not os.path.isdir(AP_SMALI):
            self.skipTest("build/vsmali/AutoPair is missing")
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp)
        d = os.path.join(self.tmp, "com", "mediatek", "autopair")
        os.makedirs(d)
        for f in self.FILES:
            shutil.copy(os.path.join(AP_SMALI, f), d)
        self.service = os.path.join(d, "AutoPairService.smali")
        self.bt = os.path.join(d, "AutoPairBluetoothDevice.smali")
        self.callback = os.path.join(d, "AutoPairBluetoothDevice$2.smali")

    def run_hook(self, where=None):
        r = subprocess.run([sys.executable, HOOK_PY, where or self.tmp], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def method(self, text, name):
        m = re.search(r"\.method [^\n]*\b%s\([^\n]*\n(.*?)\n\.end method" % name, text, re.S)
        self.assertIsNotNone(m, name)
        return m.group(1)

    def first_code(self, body):
        return [l.strip() for l in body.splitlines()
                if l.strip() and not l.strip().startswith((".registers", ".param", ".line", ".local"))][:4]

    def test_hooks(self):
        self.assertEqual(self.run_hook(), "7")
        s = read(self.service)
        hook = "Lorg/chroma/compat/AutoPairHook;"
        # the hand-off sits after AutoPair built its window (inflate, fields, tip) and right before it adds it
        code = [l.strip() for l in self.method(s, "showPairingDeviceInfo").splitlines()
                if l.strip() and not l.strip().startswith((".line", ".local", ".end local"))]
        at = code.index("invoke-static {p0, p1}, %s->handOff(Ljava/lang/Object;Ljava/lang/Object;)Z" % hook)
        self.assertEqual(code[at + 1:at + 7], [
            "move-result v1", "if-eqz v1, :chroma_autopair_ui", "return-void", ":chroma_autopair_ui",
            "iget-object v1, p0, Lcom/mediatek/autopair/AutoPairService;->mView:Landroid/widget/LinearLayout;",
            "invoke-direct {p0, v0, v1}, Lcom/mediatek/autopair/AutoPairService;->"
            "updateDisplay(ZLandroid/widget/LinearLayout;)V"])
        before = "\n".join(code[:at])
        for done in ("LinearLayout;->inflate(", "->iv_pair_start:", "->tv_pair_start:", "->iv_pair_result:",
                     "->showInitTip()V", "->isTopActivity("):
            self.assertIn(done, before)
        # each result method asks its own question: success and failure are kept by Prism in different cases
        for name, call in (("showPairedDeviceInfo", "handedOffPaired"), ("showPairfailedDeviceInfo", "handedOffFailed")):
            self.assertEqual(self.first_code(self.method(s, name)), [
                "invoke-static {p0}, %s->%s(Ljava/lang/Object;)Z" % (hook, call),
                "move-result v0", "if-eqz v0, :chroma_autopair_ui", "return-void"], name)
        code = [l.strip() for l in self.method(s, "onCreate").splitlines() if l.strip() and not l.strip().startswith(".")]
        self.assertEqual(code[-2:], ["invoke-static {p0}, %s->register(Ljava/lang/Object;)V" % hook, "return-void"])

    def test_idempotent(self):
        self.assertEqual(self.run_hook(), "7")
        once = {f: read(os.path.join(self.tmp, "com", "mediatek", "autopair", f)) for f in self.FILES}
        self.assertEqual(self.run_hook(), "7")
        for f, text in once.items():
            self.assertEqual(read(os.path.join(self.tmp, "com", "mediatek", "autopair", f)), text, f)
        # the state machine is left alone
        self.assertEqual(once["AutoPairStateMachine.smali"],
                         read(os.path.join(AP_SMALI, "AutoPairStateMachine.smali")))

    def test_scan_pacing(self):
        """UI walk B1/S20: AutoPair's scan start waits while a discovery runs (an LE scan set up during one aborted
        the Bluetooth stack), and a scan that already runs is not retried (the endless ALREADY_STARTED loop)."""
        self.run_hook()
        hook = "Lorg/chroma/compat/AutoPairHook;"
        start = self.first_code(self.method(read(self.bt), "startScan"))
        self.assertEqual(start, ["invoke-static {}, %s->scanWait()Z" % hook, "move-result v0",
                                 "if-eqz v0, :chroma_scan_go",
                                 "invoke-static {}, Landroid/os/Message;->obtain()Landroid/os/Message;"])
        body = self.method(read(self.bt), "startScan")
        wait = body[:body.index("\n    :chroma_scan_go")]
        # the wait re-sends AutoPair's own MSG_START_SCAN 2 s later, then returns before anything else
        self.assertIn("const/high16 v1, 0x10000000", wait)
        self.assertIn("const/16 v1, 0x7d0", wait)
        self.assertIn("invoke-direct {p0, v0, v1}, Lcom/mediatek/autopair/AutoPairBluetoothDevice;->"
                      "sendMessage(Landroid/os/Message;I)V", wait)
        self.assertTrue(wait.rstrip().endswith("return-void"))
        self.assertNotIn("startScan(", wait)
        failed = self.first_code(self.method(read(self.callback), "onScanFailed"))
        self.assertEqual(failed, ["invoke-static {p1}, %s->scanRetry(I)Z" % hook, "move-result v0",
                                  "if-nez v0, :chroma_scan_retry", "return-void"])
        # AutoPair's own code follows unchanged
        orig = self.method(read(os.path.join(AP_SMALI, "AutoPairBluetoothDevice$2.smali")), "onScanFailed")
        self.assertTrue(self.method(read(self.callback), "onScanFailed").endswith(orig.split(".param p1", 1)[1]
                                                                                    .split("\n", 1)[1]))

    def test_scan_pacing_needs_both_classes(self):
        os.remove(self.callback)
        r = subprocess.run([sys.executable, HOOK_PY, self.tmp], capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)

    def test_other_dex_is_zero(self):
        empty = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, empty)
        self.assertEqual(self.run_hook(empty), "0")

    def test_unexpected_shape_stops(self):
        s = read(self.service).replace(".method private showPairedDeviceInfo(", ".method private showPairedDeviceInfoX(")
        with open(self.service, "w") as f:
            f.write(s)
        r = subprocess.run([sys.executable, HOOK_PY, self.tmp], capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("unexpected shape", r.stderr)

    def test_hook_java_names_exist_in_autopair(self):
        """The names AutoPairHook reads by reflection, and the messages it sends, are AutoPair's."""
        java = java_code(HOOK_JAVA)
        bt = read(os.path.join(AP_SMALI, "AutoPairBluetoothDevice.smali"))
        svc = read(os.path.join(AP_SMALI, "AutoPairService.smali"))
        sm = read(os.path.join(AP_SMALI, "AutoPairStateMachine.smali"))
        handler = read(os.path.join(AP_SMALI, "AutoPairBluetoothDevice$InternalHandler.smali"))
        self.assertIn('"mBTAutoPair"', java)
        self.assertIn(".field private mBTAutoPair:Lcom/mediatek/autopair/AutoPairBluetoothDevice;", svc)
        self.assertIn('"mInternalHandler"', java)
        self.assertIn(".field private mInternalHandler:Landroid/os/Handler;", bt)
        self.assertIn("MSG_START_SCAN = 0x10000000", java)
        self.assertIn(".field public static final MSG_START_SCAN:I = 0x10000000", bt)
        self.assertIn("MSG_STOP_SCAN = 0x10000001", java)
        self.assertIn(".field public static final MSG_STOP_SCAN:I = 0x10000001", bt)
        self.assertRegex(handler, r"const/high16 v2, 0x10000000\n(?:.*\n){1,12}?.*->startScan\(\)V")
        self.assertIn('"com.mediatek.autopair.AutoPairStateMachine"', java)
        self.assertIn(".method public static getInstance()Lcom/mediatek/autopair/AutoPairStateMachine;", sm)
        self.assertIn(".method public getState()Lcom/mediatek/autopair/AutoPairStateMachine$PairState;", sm)
        self.assertIn('"WAITPAIR"', java)
        # the fallback adds AutoPair's own window: field mView, private updateDisplay(boolean, LinearLayout)
        self.assertIn('field(service, "mView")', java)
        self.assertIn(".field private mView:Landroid/widget/LinearLayout;", svc)
        self.assertIn('getDeclaredMethod("updateDisplay", boolean.class,', java)
        self.assertIn(".method private updateDisplay(ZLandroid/widget/LinearLayout;)V", svc)
        info = read(os.path.join(AP_SMALI, "AutoPairBluetoothDevice$DeviceInfo.smali"))
        self.assertIn('getMethod("getDevice")', java)
        self.assertIn(".method public getDevice()Landroid/bluetooth/BluetoothDevice;", info)
        self.assertIn('"org.prism.projector.RemotePairActivity"', java)
        self.assertIn('"org.prism.projector.SetupActivity"', java)
        self.assertIn('ACTION_RESCAN = "org.chroma.compat.AUTOPAIR_RESCAN"', java)
        self.assertIn('SENDER_PERMISSION = "android.permission.BLUETOOTH_PRIVILEGED"', java)

    def test_patch_script_checks_the_mask(self):
        sh = read(os.path.join(ROOT, "tools", "aosp", "patch-vava-apks.sh"))
        self.assertIn("h=$(python3 /compat/hook-autopair.py s_$d) || exit 1", sh)
        self.assertIn('[ $app != AutoPair ] || [ "$aphook" = 7 ]', sh)
        self.assertIn("[ $((h & 4)) = 0 ]", sh)


def android_jar():
    """The newest android.jar of the host SDK (ANDROID_HOME, ANDROID_SDK_ROOT or ~/Library/Android/sdk), or None."""
    for sdk in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
                os.path.expanduser("~/Library/Android/sdk")):
        jars = sorted(glob.glob(os.path.join(sdk or "/nonexistent", "platforms", "android-*", "android.jar")))
        if jars:
            return jars[-1]
    return None


class AutoPairHookDecision(unittest.TestCase):
    """AutoPairHook.prismKeeps, compiled with javac against android.jar and run on the host JVM.

    Bug of 2026-12-17 (v9 first setup): setup's remote step showed Paired on AutoPair's BT_PAIRED (ACL connected),
    moved on to Wi-Fi 1.5 s later and said "step hidden"; AutoPair's own success came later (after the HID connection
    and the input device), found the step gone and added its window over the Wi-Fi step.
    """
    HARNESS = """package org.chroma.compat;
public class Harness {
    public static void main(String[] a) {
        boolean[] f = {false, true};
        for (boolean handed : f) for (boolean setup : f) for (boolean success : f) for (boolean shows : f)
            System.out.println((handed ? "H" : "-") + (setup ? "S" : "O") + (success ? "+" : "x") + (shows ? "v" : "_")
                    + " " + AutoPairHook.prismKeeps(handed, setup, success, shows));
        // handOffEnds: E + handed + setup + kept + step shown + AutoPair waiting
        for (boolean handed : f) for (boolean setup : f) for (boolean kept : f) for (boolean shown : f)
            for (boolean waiting : f)
                System.out.println("E" + (handed ? "H" : "-") + (setup ? "S" : "O") + (kept ? "k" : "_")
                        + (shown ? "v" : "_") + (waiting ? "w" : "_") + " "
                        + AutoPairHook.handOffEnds(handed, setup, kept, shown, waiting));
        long d = AutoPairHook.DUPLICATE_MS;
        System.out.println("D-kept0 " + AutoPairHook.duplicateOfKept(false, 1000, 1000));
        System.out.println("D-keptEnd " + AutoPairHook.duplicateOfKept(false, 1000, 1000 + d));
        System.out.println("D-handed " + AutoPairHook.duplicateOfKept(true, 1000, 1001));
        System.out.println("D-none " + AutoPairHook.duplicateOfKept(false, -1, 1000));
        long st = AutoPairHook.STALE_MS;
        System.out.println("I-wait " + AutoPairHook.idleWaiting("WAITPAIR", 0));
        System.out.println("I-bonding " + AutoPairHook.idleWaiting("BONDING", 10 * st));
        System.out.println("I-nullFresh " + AutoPairHook.idleWaiting(null, st - 1));
        System.out.println("I-nullStale " + AutoPairHook.idleWaiting(null, st));
        for (int code = 1; code <= 6; code++) System.out.println("R" + code + " " + AutoPairHook.retries(code));
    }
}
"""

    @classmethod
    def setUpClass(cls):
        jar = android_jar()
        if not jar or not shutil.which("javac") or not shutil.which("java"):
            raise unittest.SkipTest("android.jar or javac/java not found")
        tmp = tempfile.mkdtemp()
        try:
            h = os.path.join(tmp, "Harness.java")
            with open(h, "w") as f:
                f.write(cls.HARNESS)
            out = os.path.join(tmp, "out")
            r = subprocess.run(["javac", "-nowarn", "-cp", jar, "-d", out, HOOK_JAVA, h], capture_output=True, text=True)
            if r.returncode != 0:
                raise AssertionError("javac failed:\n" + r.stderr)
            r = subprocess.run(["java", "-cp", out + os.pathsep + jar, "org.chroma.compat.Harness"],
                               capture_output=True, text=True)
            if r.returncode != 0:
                raise AssertionError("harness failed:\n" + r.stderr)
            cls.table = dict(l.split() for l in r.stdout.splitlines())
        finally:
            shutil.rmtree(tmp)

    def keeps(self, key):
        return self.table[key] == "true"

    def test_scan_retry_only_when_not_running(self):
        # SCAN_FAILED_ALREADY_STARTED (1): the scan runs, no retry (UI walk S20); every other error keeps AutoPair's
        self.assertFalse(self.keeps("R1"))
        for code in range(2, 7):
            self.assertTrue(self.keeps("R%d" % code), code)

    def test_not_handed_is_autopairs_own(self):
        # Prism unavailable (handOff false): AutoPair's own windows, always
        for k in self.table:
            if k.startswith("-"):
                self.assertFalse(self.keeps(k), k)

    def test_setup_keeps_every_result_even_after_moving_on(self):
        # "v"/"_" = setup's step still on top or not: after Paired setup moves on, AutoPair must stay quiet. Setup shows
        # Paired only on the HID connection and every failure while its step is on screen, so a result kept here after
        # the step went belongs to an attempt the user skipped (review 2026-12-17, Important 1)
        for k in ("HS+v", "HS+_", "HSxv", "HSx_"):
            self.assertTrue(self.keeps(k), k)

    def test_overlay_success_never_autopairs_window(self):
        # the overlay shows success on the HID connection, before AutoPair's own, and closes itself 1 s later
        self.assertTrue(self.keeps("HO+v"))
        self.assertTrue(self.keeps("HO+_"))

    def test_setup_hand_off_ends(self):
        # review 2026-12-17 Minor 1: a setup hand-off must not stay on for later attempts that skip handOff
        for k, v in self.table.items():
            if not k.startswith("E"):
                continue
            handed, setup, kept, shown, waiting = k[1] == "H", k[2] == "S", k[3] == "k", k[4] == "v", k[5] == "w"
            self.assertEqual(v == "true", handed and setup and (kept or (not shown and waiting)), k)
        self.assertTrue(self.keeps("EHSk__"))     # the kept result ends it
        self.assertTrue(self.keeps("EHS__w"))     # step gone, AutoPair waiting
        self.assertFalse(self.keeps("EHS___"))    # step gone, attempt in flight: its result is still setup's
        self.assertFalse(self.keeps("EHS_vw"))    # step still shown
        self.assertFalse(self.keeps("EHOk_w"))    # the overlay's hand-off is not ended here

    def test_duplicate_of_kept_result(self):
        self.assertTrue(self.keeps("D-kept0"))
        self.assertFalse(self.keeps("D-keptEnd"))
        self.assertFalse(self.keeps("D-handed"))
        self.assertFalse(self.keeps("D-none"))

    def test_idle_waiting(self):
        # review Minor 3: an unreadable AutoPair state ends the setup hand-off once it is stale
        self.assertTrue(self.keeps("I-wait"))
        self.assertFalse(self.keeps("I-bonding"))
        self.assertFalse(self.keeps("I-nullFresh"))
        self.assertTrue(self.keeps("I-nullStale"))

    def test_hook_end_paths(self):
        # review Minors 1 and 2: a failed handOff also forgets the kept time; the idle end sets it (late success kept)
        code = java_code(HOOK_JAVA)
        m = re.search(r"private static void unhand\(\) \{(.*?)\n    \}", code, re.S)
        self.assertIn("keptAt = -1;", m.group(1))
        m = re.search(r"public static boolean handOff\(Object service, Object deviceInfo\) \{(.*?)\n    \}", code, re.S)
        self.assertEqual(m.group(1).count("unhand();"), 2)
        self.assertNotIn("handed = false", m.group(1))
        m = re.search(r"private static void endIdleSetupHandOff\(final Object service\) \{(.*?)\n    \}", code, re.S)
        self.assertRegex(m.group(1), r"keptAt = SystemClock\.elapsedRealtime\(\);\s*handed = false;")

    def test_setup_step_guards(self):
        # review Important 1, 2 and Minors 4, 5 of 2026-12-17
        code = java_code(os.path.join(PRISM_SRC, "SetupRemoteStep.java"))
        key = re.search(r"public boolean key\(KeyEvent e\) \{(.*?)\n    \}", code, re.S).group(1)
        self.assertRegex(key, r"state == State\.PAIRED && \(k == KeyEvent\.KEYCODE_BACK \|\| k == KeyEvent\.KEYCODE_MENU\)")
        self.assertIn("RemotePairSession.isRemoteName(RemoteEvents.nameOf(d))", code)
        self.assertIn("((Animatable) remote.getDrawable()).stop()", code)
        self.assertIn("session.restartTimers(", code)

    def test_next_step_ignores_back_after_paired(self):
        # fix round 2: the step after Paired ignores Back and Menu for the overlay's 2 s window
        code = java_code(os.path.join(PRISM_SRC, "SetupRemoteStep.java"))
        self.assertIn("advance = host::nextAfterPaired;", code)
        self.assertIn("ok.setOnClickListener(v -> host.nextAfterPaired());", code)
        act = java_code(os.path.join(PRISM_SRC, "SetupActivity.java"))
        m = re.search(r"public boolean dispatchKeyEvent\(KeyEvent e\) \{(.*?)\n    \}", act, re.S).group(1)
        guard = m.index("RemotePairSession.inBackGuard(SystemClock.uptimeMillis() - pairedNextAt)")
        self.assertLess(guard, m.index("current.key(e)"))
        self.assertIn("k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU", m)
        m = re.search(r"void nextAfterPaired\(\) \{(.*?)\n    \}", act, re.S).group(1)
        self.assertIn("if (step != was) pairedNextAt = SystemClock.uptimeMillis();", m)

    def test_overlay_failure_fallback_kept(self):
        # the overlay never closes itself on a failure: gone means left before the result (Back, crash)
        self.assertTrue(self.keeps("HOxv"))
        self.assertFalse(self.keeps("HOx_"))


if __name__ == "__main__":
    unittest.main()
