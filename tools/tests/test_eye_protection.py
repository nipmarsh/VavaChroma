"""The eye protection warning (user 2026-12-20): VAVA's ProjectorSettings IrDetectBroadcastActivity keeps its logic,
uses VAVA's lowest brightness level while it shows, and is drawn in Prism's look (EyeLook, mockup A).
Host-only: reads the tree and runs the hook on a stand-in of VAVA's two methods. Run:
    python3 -m unittest tools.tests.test_eye_protection -v
"""
import os
import re
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import LOCALES, RES, strings

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
HOOK = os.path.join(ROOT, 'tools/aosp/compat/hook-eye-protection.py')
LOOK = os.path.join(ROOT, 'tools/aosp/compat/src/org/chroma/compat/EyeLook.java')
PATCH = os.path.join(ROOT, 'tools/aosp/patch-vava-apks.sh')
F = 'com/smc/android/projectorsettings/IrDetectBroadcastActivity.smali'
CLS = 'Lcom/smc/android/projectorsettings/IrDetectBroadcastActivity;'

ENGLISH = {
    'eye_title': 'Eye protection',
    'eye_body': 'Someone is close to the lens. The light is turned down to its lowest. '
                'Step back, or remove what is in front of it.',
    'eye_hint': 'Press any key to go back',
    'eye_turn_off': 'Turn off eye protection',
}


def row(col_reg):
    return ('    sget-object v2, Lcom/smc/android/projectorsettings/Contants;->LIGHT_R_G_B:[[I\n\n'
            '    aget-object v2, v2, v3\n\n'
            '    aget v2, v2, %s\n\n'
            '    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;\n\n' % col_reg)


# The shape of VAVA's enter() and onCreate() (baksmali of ProjectorSettings, Android 9 V1.8.5), trimmed
SMALI = ('.class public L' + F[:-6] + ';\n.super Landroid/app/Activity;\n\n'
         '.method private enter()V\n    .registers 6\n\n'
         '    iget-object v0, p0, %s->smcProjectorManager:Lcom/smc/android/smcapi/SmcProjectorManager;\n\n'
         '    const-string v2, "AT+SetCurrent=R:"\n\n'
         '    const/4 v3, 0x1\n\n    const/4 v4, 0x0\n\n' % CLS
         + row('v4') + row('v3') + '    const/4 v4, 0x2\n\n' + row('v4') +
         '    const/16 v2, 0x64\n\n'
         '    invoke-virtual {v0, v1}, Lcom/smc/android/smcapi/SmcProjectorManager;->setGeneralStrCmd(Ljava/lang/String;)V\n\n'
         '    const/16 v1, 0x364\n\n'
         '    invoke-virtual {v0, v1, v3}, Lcom/mediatek/twoworlds/factory/MtkTvFApiPeripheral;->controlGpio(II)I\n\n'
         '    return-void\n.end method\n\n'
         '.method protected onCreate(Landroid/os/Bundle;)V\n    .registers 4\n\n'
         '    invoke-super {p0, p1}, Landroid/app/Activity;->onCreate(Landroid/os/Bundle;)V\n\n'
         '    const v0, 0x7f0c001c\n\n'
         '    invoke-virtual {p0, v0}, %s->setContentView(I)V\n\n'
         '    const v0, 0x7f0a00f3\n\n    return-void\n.end method\n' % CLS)


def run_hook(text):
    d = tempfile.mkdtemp()
    p = os.path.join(d, F)
    os.makedirs(os.path.dirname(p))
    open(p, 'w').write(text)
    r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
    return r, (open(p).read() if os.path.exists(p) else None), d


def method(s, name):
    a = s.index('.method ' + name)
    return s[a:s.index('.end method', a)]


class Texts(unittest.TestCase):
    def test_english(self):
        self.assertEqual(strings(os.path.join(RES, 'values', 'strings_eye.xml')), ENGLISH)

    def test_all_locales_translated(self):
        for folder in LOCALES:
            t = strings(os.path.join(RES, folder, 'strings_eye.xml'))
            self.assertEqual(set(t), set(ENGLISH), folder)
            for k, v in t.items():
                self.assertTrue(v.strip(), (folder, k))
                if folder != 'values':
                    self.assertNotEqual(v, ENGLISH[k], (folder, k))

    def test_english_fallback_in_eyelook_matches(self):
        with open(LOOK) as f:
            src = re.sub(r'"\s*\+\s*"', '', f.read())
        for k, v in ENGLISH.items():
            self.assertRegex(src, r'"%s",\s*"%s"' % (re.escape(k), re.escape(v)), k)


class Hook(unittest.TestCase):
    def test_lowest_level_and_look(self):
        r, out, _ = run_hook(SMALI)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '1'), r.stderr)
        enter = method(out, 'private enter()V')
        self.assertIn('.registers 7\n', enter)
        self.assertIn('const/4 v5, 0x0', enter)
        self.assertEqual(enter.count('aget-object v2, v2, v5\n'), 3)     # R, G and B from LIGHT_R_G_B[0]
        self.assertNotIn('aget-object v2, v2, v3\n', enter)
        # the columns, the Y value and the GPIO call are VAVA's, unchanged
        for line in ('aget v2, v2, v4\n', 'aget v2, v2, v3\n', 'const/16 v2, 0x64\n', 'controlGpio(II)I\n',
                     'const/4 v3, 0x1\n'):
            self.assertIn(line, enter)
        self.assertEqual(enter.count('AT+SetCurrent'), 1)
        create = method(out, 'protected onCreate')
        sc = create.index('->setContentView(I)V')
        look = create.index('Lorg/chroma/compat/EyeLook;->apply(Landroid/app/Activity;)V')
        self.assertLess(sc, look)
        self.assertLess(look, create.index('const v0, 0x7f0a00f3'))   # before VAVA looks its views up

    def test_twice_is_once(self):
        _, once, d = run_hook(SMALI)
        r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
        self.assertEqual(r.stdout.strip(), '1')
        self.assertEqual(open(os.path.join(d, F)).read(), once)

    def test_not_in_this_dex(self):
        r = subprocess.run([sys.executable, HOOK, tempfile.mkdtemp()], capture_output=True, text=True)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '0'))

    def test_changed_shape_stops_the_build(self):
        for bad in (SMALI.replace('.registers 6', '.registers 8', 1),
                    SMALI.replace('const/16 v2, 0x64', 'const/16 v2, 0x50', 1),
                    SMALI.replace('aget-object v2, v2, v3\n', 'aget-object v2, v2, v4\n', 1),
                    SMALI.replace('->setContentView(I)V', '->setTitle(I)V', 1)):
            r, _, _ = run_hook(bad)
            self.assertEqual(r.returncode, 1, r.stdout)

    def test_build_runs_it_and_requires_it(self):
        s = open(PATCH).read()
        self.assertIn('python3 /compat/hook-eye-protection.py s_$d', s)
        self.assertIn('ProjectorSettings: eye protection warning not found', s)


class Look(unittest.TestCase):
    def test_keeps_vava_views_and_never_touches_the_light(self):
        src = open(LOOK).read()
        for name in ('"message"', '"button"', '"close_eyeprotection"'):
            self.assertIn(name, src)
        for word in ('SetCurrent', 'SmcProjectorManager', 'controlGpio', 'light_brightness', 'putInt'):
            self.assertNotIn(word, src)
        self.assertIn('getMethod("onClick", View.class)', src)


if __name__ == '__main__':
    unittest.main()
