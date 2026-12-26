"""Host test of tools/aosp/compat/hook-livetv.py on small synthetic smali (same shape as VAVA's LiveTV)."""
import os
import re
import subprocess
import sys
import tempfile
import unittest

HOOK = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'compat', 'hook-livetv.py')
BBR = 'com/mediatek/wwtv/tvcenter/util/BootBroadcastReceiver.smali'
MA = 'com/android/tv/menu/MenuAction.smali'
IPA = 'com/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity.smali'

BBR_SRC = """.class public Lcom/mediatek/wwtv/tvcenter/util/BootBroadcastReceiver;
.super Landroid/content/BroadcastReceiver;

.method public other(Landroid/content/Context;)V
    .registers 4
    new-instance v0, Landroid/content/Intent;
    const-string v1, "x.y.OTHER"
    invoke-direct {v0, v1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V
    const-string v1, "com.other"
    invoke-virtual {v0, v1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;
    return-void
.end method

.method public startInputsPanel(Landroid/content/Context;)V
    .registers 5

    new-instance v0, Landroid/content/Intent;

    const-string v1, "com.android.tv.action.VIEW_INPUTS"

    invoke-direct {v0, v1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V

    const/high16 v1, 0x10000000

    invoke-virtual {v0, v1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;

    .line 221
    const-string v1, "com.mediatek.wwtv.tvcenter"

    invoke-virtual {v0, v1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;

    .line 222
    const-string v1, "extra_is_turnkey_top_running"

    invoke-virtual {v0, v1, v2}, Landroid/content/Intent;->putExtra(Ljava/lang/String;Z)Landroid/content/Intent;

    return-void
.end method
"""

MA_SRC = """.class public Lcom/android/tv/menu/MenuAction;
.super Ljava/lang/Object;

.method public static enterAndroidSource(Landroid/app/Activity;)V
    .registers 3

    new-instance v0, Landroid/content/Intent;

    const-string v1, "com.android.tv.action.VIEW_INPUTS"

    invoke-direct {v0, v1}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V

    .line 351
    const-string v1, "com.mediatek.wwtv.tvcenter"

    invoke-virtual {v0, v1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;

    .line 352
    invoke-virtual {p0, v0}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V

    return-void
.end method
"""

# start_USB lines copied from VAVA's LiveTV (build/vsmali/LiveTV/com/mediatek/wwtv/tvcenter/nav/inputpanel/
# InputsPanelActivity.smali); the "other" method is synthetic and must stay untouched.
IPA_SRC = """.class public Lcom/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity;
.super Landroid/app/Activity;

.method private other()V
    .registers 3
    const-string v1, "com.xming.xmexplorer"
    const-string v2, "com.xming.xmexplorer.MainActivity"
    return-void
.end method

.method private start_USB()V
    .registers 5

    .line 307
    new-instance v0, Landroid/content/Intent;

    invoke-direct {v0}, Landroid/content/Intent;-><init>()V

    .line 308
    .local v0, "intent":Landroid/content/Intent;
    const-string v1, "com.xming.xmexplorer"

    const-string v2, "com.xming.xmexplorer.MainActivity"

    invoke-virtual {v0, v1, v2}, Landroid/content/Intent;->setClassName(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;

    .line 311
    :try_start_c
    invoke-virtual {p0, v0}, Lcom/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity;->startActivity(Landroid/content/Intent;)V
    :try_end_f
    .catch Ljava/lang/Exception; {:try_start_c .. :try_end_f} :catch_10

    .line 316
    goto :goto_18

    .line 313
    :catch_10
    move-exception v1

    .line 315
    .local v1, "exception":Ljava/lang/Exception;
    const-string v2, "hhc"

    const-string v3, "startActivity  start_USB false"

    invoke-static {v2, v3}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I

    .line 317
    .end local v1    # "exception":Ljava/lang/Exception;
    :goto_18
    return-void
.end method
"""


def method(text, name):
    a = text.index(name)
    return text[a:text.index('.end method', a)]


TIME = 'com/mediatek/tv/agent/TimeMsgProcess$1.smali'

class Hook(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name
        self.put(BBR, BBR_SRC)
        self.put(MA, MA_SRC)
        self.put(IPA, IPA_SRC)

    def tearDown(self):
        self.t.cleanup()

    def put(self, f, s):
        p = os.path.join(self.d, f)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, 'w').write(s)

    def get(self, f):
        return open(os.path.join(self.d, f)).read()

    def run_hook(self, usb=None):
        env = dict(os.environ)
        env.pop('CHROMA_LIVETV_USB_FILES', None)
        if usb is not None:
            env['CHROMA_LIVETV_USB_FILES'] = usb
        return subprocess.run([sys.executable, HOOK, self.d], capture_output=True, text=True, env=env)

    def test_both_hooked(self):
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '7'), r.stderr)
        b = method(self.get(BBR), '.method public startInputsPanel')
        m = method(self.get(MA), '.method public static enterAndroidSource')
        for body in (b, m):
            self.assertNotIn('setPackage', body)
            self.assertNotIn('com.mediatek.wwtv.tvcenter"', body)
            self.assertIn('"com.android.tv.action.VIEW_INPUTS"', body)
        # other fields untouched
        self.assertIn('addFlags', b)
        self.assertIn('0x10000000', b)
        self.assertIn('"extra_is_turnkey_top_running"', b)
        self.assertIn('putExtra', b)
        self.assertIn('startActivity', m)

    def test_other_setpackage_untouched(self):
        self.run_hook()
        o = method(self.get(BBR), '.method public other')
        self.assertIn('setPackage', o)
        self.assertIn('"com.other"', o)

    def test_only_one_class_present(self):
        os.remove(os.path.join(self.d, MA))
        os.remove(os.path.join(self.d, IPA))
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '1'))

    def test_no_classes(self):
        os.remove(os.path.join(self.d, MA))
        os.remove(os.path.join(self.d, BBR))
        os.remove(os.path.join(self.d, IPA))
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '0'))

    def test_method_without_setpackage_fails(self):
        s = MA_SRC.replace('    invoke-virtual {v0, v1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;\n', '')
        self.put(MA, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('setPackage', r.stderr)

    def test_idempotent(self):
        self.run_hook()
        first = (self.get(BBR), self.get(MA), self.get(IPA))
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '7'), r.stderr)
        self.assertEqual(first, (self.get(BBR), self.get(MA), self.get(IPA)))

    def test_register_still_read_keeps_const(self):
        # v1 is read after the call: the const-string must stay
        s = MA_SRC.replace('    .line 352\n', '    .line 352\n    invoke-virtual {v0, v1}, Landroid/content/Intent;->setAction(Ljava/lang/String;)Landroid/content/Intent;\n')
        self.put(MA, s)
        self.run_hook()
        m = method(self.get(MA), '.method public static enterAndroidSource')
        self.assertNotIn('setPackage', m)
        self.assertIn('const-string v1, "com.mediatek.wwtv.tvcenter"', m)


    def test_intent_without_view_inputs_fails(self):
        # VAVA changed the action: the hook must not touch an intent it does not know
        s = MA_SRC.replace('com.android.tv.action.VIEW_INPUTS', 'com.android.tv.action.OTHER')
        self.put(MA, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('VIEW_INPUTS', r.stderr)
        self.assertEqual(self.get(MA), s)

    def test_two_setpackage_calls_fail(self):
        call = '    invoke-virtual {v0, v1}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;\n'
        s = MA_SRC.replace(call, call + call)
        self.put(MA, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('2 Intent.setPackage', r.stderr)
        self.assertEqual(self.get(MA), s)

    def test_string_literal_naming_register_is_not_a_use(self):
        # a later const-string whose TEXT is "v1" (or has "#v1") is no read of v1: the load is dropped
        s = MA_SRC.replace('    .line 352\n', '    .line 352\n    const-string v2, "v1 # v1"\n')
        self.put(MA, s)
        self.run_hook()
        m = method(self.get(MA), '.method public static enterAndroidSource')
        self.assertNotIn('"com.mediatek.wwtv.tvcenter"', m)
        self.assertIn('"v1 # v1"', m)

    def test_register_read_after_string_with_hash_keeps_const(self):
        s = MA_SRC.replace('    .line 352\n', '    .line 352\n    const-string v2, "a#b"\n    invoke-virtual {v0, v1}, Landroid/content/Intent;->setAction(Ljava/lang/String;)Landroid/content/Intent;\n')
        self.put(MA, s)
        self.run_hook()
        m = method(self.get(MA), '.method public static enterAndroidSource')
        self.assertIn('const-string v1, "com.mediatek.wwtv.tvcenter"', m)

    # Target 4: the input bar's USB tile (InputsPanelActivity.start_USB) opens Prism Files.
    def test_usb_on_by_default(self):
        # Task 25: the image ships Prism Files and no XMExplorer, so the flag is on without any env
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '7'), r.stderr)
        u = method(self.get(IPA), '.method private start_USB')
        self.assertIn('const-string v1, "org.prism.projector"\n', u)
        self.assertIn('const-string v2, "org.prism.projector.FilesActivity"\n', u)
        self.assertNotIn('xmexplorer', u)

    def test_usb_flag_off_changes_nothing(self):
        r = self.run_hook(usb='0')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '3'), r.stderr)
        self.assertEqual(self.get(IPA), IPA_SRC)

    def test_usb_rewritten_when_on(self):
        r = self.run_hook(usb='1')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '7'), r.stderr)
        u = method(self.get(IPA), '.method private start_USB')
        self.assertNotIn('xmexplorer', u)
        self.assertIn('const-string v1, "org.prism.projector"\n', u)
        self.assertIn('const-string v2, "org.prism.projector.FilesActivity"\n', u)
        self.assertIn('setClassName', u)
        self.assertIn('startActivity', u)
        self.assertIn('"startActivity  start_USB false"', u)
        o = method(self.get(IPA), '.method private other')
        self.assertIn('"com.xming.xmexplorer"', o)
        self.assertIn('"com.xming.xmexplorer.MainActivity"', o)
        # only the two names and the mark line differ from VAVA's code
        before = IPA_SRC.split('\n')
        after = [l for l in self.get(IPA).split('\n') if 'chroma:' not in l]
        diff = [(a, b) for a, b in zip(before, after) if a != b]
        self.assertEqual(len(before), len(after))
        self.assertEqual(diff, [
            ('    const-string v1, "com.xming.xmexplorer"', '    const-string v1, "org.prism.projector"'),
            ('    const-string v2, "com.xming.xmexplorer.MainActivity"', '    const-string v2, "org.prism.projector.FilesActivity"'),
        ])

    def test_usb_twice_is_noop(self):
        self.run_hook(usb='1')
        first = (self.get(BBR), self.get(MA), self.get(IPA))
        r = self.run_hook(usb='1')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '7'), r.stderr)
        self.assertEqual(first, (self.get(BBR), self.get(MA), self.get(IPA)))

    def test_usb_alone_in_its_dex(self):
        os.remove(os.path.join(self.d, MA))
        os.remove(os.path.join(self.d, BBR))
        r = self.run_hook(usb='1')
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '4'), r.stderr)

    def test_usb_names_changed_fails(self):
        # VAVA renamed the activity inside start_USB: refuse, change nothing
        head, tail = IPA_SRC.split('.method private start_USB')
        s = head + '.method private start_USB' + tail.replace('"com.xming.xmexplorer.MainActivity"', '"com.xming.xmexplorer.Other"')
        self.put(IPA, s)
        r = self.run_hook(usb='1')
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('xmexplorer.MainActivity', r.stderr)
        self.assertEqual(self.get(IPA), s)


# Target 8: the MENU panel's SettingProxy (quicksettinglib, bundled in LiveTV). The lunch* methods have the shape of
# VAVA's (build/vsmali/LiveTV/com/smc/gf/quicksettinglib/proxy/SettingProxy.smali); "other" is synthetic and stays.
SP = 'com/smc/gf/quicksettinglib/proxy/SettingProxy.smali'
SP_METHOD = """.method public %s()V
    .registers 5

    .line 141
    new-instance v0, Landroid/content/Intent;

    invoke-direct {v0}, Landroid/content/Intent;-><init>()V

    .line 142
    .local v0, "intent":Landroid/content/Intent;
    new-instance v1, Landroid/content/ComponentName;

    const-string v2, "com.smc.gf.setting"

    const-string v3, "com.smc.gf.setting.%s"

    invoke-direct {v1, v2, v3}, Landroid/content/ComponentName;-><init>(Ljava/lang/String;Ljava/lang/String;)V

    invoke-virtual {v0, v1}, Landroid/content/Intent;->setComponent(Landroid/content/ComponentName;)Landroid/content/Intent;

    .line 143
    const/high16 v1, 0x10000000

    invoke-virtual {v0, v1}, Landroid/content/Intent;->setFlags(I)Landroid/content/Intent;

    .line 144
    iget-object v1, p0, Lcom/smc/gf/quicksettinglib/proxy/SettingProxy;->context:Landroid/content/Context;

    invoke-virtual {v1, v0}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V

    .line 145
    return-void
.end method
"""
# method, GFSettings class (after the package), expected Prism class
SP_ROWS = [
    ('lunchElectricFocus', 'picture.electric.ElectricFocusActivity', 'org.prism.projector.FocusActivity'),
    ('lunchImageModel', 'picture.image.ImageSettingActivity', 'org.prism.projector.ImageActivity'),
    ('lunchSoundModel', 'sound.model.AudioModeActivity', 'org.prism.projector.AudioOptionsActivity'),
    ('lunchSourceModel', 'picture.light.LightSourceActivity', 'org.prism.projector.LightActivity'),
    ('lunchTC', 'picture.trapezoidal.TCorrectionActivity', 'org.prism.projector.KeystoneActivity'),
]
SP_SRC = """.class public Lcom/smc/gf/quicksettinglib/proxy/SettingProxy;
.super Ljava/lang/Object;

.method public other()V
    .registers 3
    const-string v1, "com.smc.gf.setting"
    const-string v2, "com.smc.gf.setting.SettingFragment"
    return-void
.end method

""" + '\n'.join(SP_METHOD % (m, c) for m, c, _ in SP_ROWS)


class MenuHook(unittest.TestCase):
    """Target 8: the MENU panel's five GFSettings screens open Prism's."""
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name
        self.put(SP, SP_SRC)

    def tearDown(self):
        self.t.cleanup()

    put = Hook.put
    get = Hook.get
    run_hook = Hook.run_hook

    def test_alone_in_its_dex(self):
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '8'), r.stderr)

    def test_each_screen_opens_prism(self):
        self.run_hook()
        text = self.get(SP)
        for m, _, prism in SP_ROWS:
            body = method(text, '.method public %s()V' % m)
            self.assertIn('const-string v2, "org.prism.projector"\n', body)
            self.assertIn('const-string v3, "%s"\n' % prism, body)
            self.assertNotIn('com.smc.gf.setting', body)
            # the rest of the intent stays: ComponentName, NEW_TASK, startActivity
            self.assertIn('ComponentName;-><init>(Ljava/lang/String;Ljava/lang/String;)V', body)
            self.assertIn('setComponent', body)
            self.assertIn('0x10000000', body)
            self.assertIn('startActivity', body)

    def test_prism_classes_exist(self):
        # every target is a real Prism activity in its manifest (no invented screen)
        root = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma', 'apps', 'Prism')
        manifest = open(os.path.join(root, 'AndroidManifest.xml')).read()
        for _, _, prism in SP_ROWS:
            short = prism.replace('org.prism.projector', '')
            self.assertIn('<activity android:name="%s"' % short, manifest)
            self.assertTrue(os.path.exists(os.path.join(root, 'src', *prism.split('.')) + '.java'), prism)

    def test_audio_screen_opens_mode_bar_without_extra(self):
        # VAVA's AudioModeActivity is the Audio Mode bar; Prism's AudioOptionsActivity shows it when no extra is set
        root = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma', 'apps', 'Prism')
        src = open(os.path.join(root, 'src', 'org', 'prism', 'projector', 'AudioOptionsActivity.java')).read()
        self.assertIn('int w = i.getIntExtra(WHICH, MODE);', src)
        self.assertIn('return w == DEVICE || w == SURROUND ? w : MODE;', src)

    def test_only_names_marks_and_extras_change(self):
        self.run_hook()
        after_all = self.get(SP).split('\n')
        # take out what the hook adds: marks, and the 3 extra lines + 1 blank before startActivity in Image and Light
        added = []
        for i, l in enumerate(after_all):
            if 'chroma:' in l or '.start"' in l or l.startswith('    const/4 v3, 0x1') or 'putExtra(Ljava/lang/String;I)' in l:
                added.append(i)
            elif l == '' and i > 0 and 'putExtra(Ljava/lang/String;I)' in after_all[i - 1]:
                added.append(i)
        self.assertEqual(len(added), 5 + 2 * 4)
        after = [l for i, l in enumerate(after_all) if i not in added]
        before = SP_SRC.split('\n')
        self.assertEqual(len(before), len(after))
        diff = [(a, b) for a, b in zip(before, after) if a != b]
        self.assertEqual(len(diff), 10)
        for a, b in diff:
            self.assertIn('com.smc.gf.setting', a)
            self.assertIn('org.prism.projector', b)
        self.assertEqual(self.get(SP).count('# chroma: the MENU panel opens Prism'), 5)
        o = method(self.get(SP), '.method public other')
        self.assertIn('"com.smc.gf.setting.SettingFragment"', o)

    def test_start_screen_extras(self):
        # Image opens on Image Settings, Light on the mode bar alone (as VAVA's screens); the others get no extra
        self.run_hook()
        text = self.get(SP)
        want = {'lunchImageModel': 'org.prism.projector.image.start', 'lunchSourceModel': 'org.prism.projector.light.start'}
        for m, _, _ in SP_ROWS:
            body = method(text, '.method public %s()V' % m)
            if m not in want:
                self.assertNotIn('putExtra', body)
                continue
            extra = ('    const-string v2, "%s"\n    const/4 v3, 0x1\n'
                     '    invoke-virtual {v0, v2, v3}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;\n'
                     '\n    invoke-virtual {v1, v0}, Landroid/content/Context;->startActivity' % want[m])
            self.assertIn(extra, body)
            # after the context load, before the call: v1 (context) and v0 (intent) untouched
            self.assertLess(body.index('->context:'), body.index('putExtra'))

    def test_extras_match_prism(self):
        # the names and values the hook puts are the ones Prism's two screens read
        src = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma', 'apps', 'Prism', 'src',
                           'org', 'prism', 'projector')
        img = open(os.path.join(src, 'ImageActivity.java')).read()
        light = open(os.path.join(src, 'LightActivity.java')).read()
        self.assertIn('static final String START = "org.prism.projector.image.start";', img)
        self.assertIn('static final int START_SETTINGS = 1;', img)
        self.assertIn('static final String START = "org.prism.projector.light.start";', light)
        self.assertIn('static final int START_MODE_BAR = 1;', light)

    def test_code_after_start_activity_fails(self):
        # the scratch registers are only safe when the call is the method's last act
        a = SP_SRC.index('.method public lunchImageModel()V')
        e = SP_SRC.index('    return-void', a)
        s = SP_SRC[:e] + '    invoke-virtual {v0, v2}, Ljava/lang/Object;->equals(Ljava/lang/Object;)Z\n' + SP_SRC[e:]
        self.put(SP, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('lunchImageModel', r.stderr)
        self.assertEqual(self.get(SP), s)

    def test_twice_is_noop(self):
        self.run_hook()
        first = self.get(SP)
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '8'), r.stderr)
        self.assertEqual(first, self.get(SP))

    def test_all_four_targets(self):
        for f, s in ((BBR, BBR_SRC), (MA, MA_SRC), (IPA, IPA_SRC)):
            self.put(f, s)
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '15'), r.stderr)

    def test_changed_class_fails_and_writes_nothing(self):
        # VAVA renamed one screen: refuse, and leave even the other four methods as they were
        s = SP_SRC.replace('"com.smc.gf.setting.picture.trapezoidal.TCorrectionActivity"',
                           '"com.smc.gf.setting.picture.trapezoidal.Other"')
        self.put(SP, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('TCorrectionActivity', r.stderr)
        self.assertEqual(self.get(SP), s)

    def test_missing_method_fails(self):
        a = SP_SRC.index('.method public lunchTC()V')
        s = SP_SRC[:a] + SP_SRC[SP_SRC.index('.end method', a) + len('.end method'):]
        self.put(SP, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('lunchTC', r.stderr)
        self.assertEqual(self.get(SP), s)

    def test_no_gfsettings_left_in_lunch_methods(self):
        # with the hook, no lunch* method of the panel names GFSettings any more
        self.run_hook()
        text = self.get(SP)
        for m, _, _ in SP_ROWS:
            self.assertNotIn('gf.setting', method(text, '.method public %s()V' % m))


# Target 16: MENU on an input (TurnkeyUiMainActivity.KeyHandler(ILandroid/view/KeyEvent;Z)Z) opens Prism's HDMI menu.
# The MENU block is copied from VAVA's LiveTV (spec "Reference facts", TurnkeyUiMainActivity.smali l.3653-3674);
# the method head has the shape of l.3422-3427 (.registers 22, v0 = p0, v1 = p2, v7 = 1, the return value).
TK = 'com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali'
TK_MENU = """    const/16 v8, 0x52

    if-ne v5, v8, :cond_d2

    .line 863
    sget-boolean v6, Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;->mIsLiveTVInited:Z

    if-eqz v6, :cond_d1

    .line 864
    new-instance v6, Lcom/smc/gf/quicksettinglib/QuickSetting;

    invoke-direct {v6, v0}, Lcom/smc/gf/quicksettinglib/QuickSetting;-><init>(Landroid/content/Context;)V

    .line 865
    .local v6, "quickSetting":Lcom/smc/gf/quicksettinglib/QuickSetting;
    invoke-virtual {v6}, Lcom/smc/gf/quicksettinglib/QuickSetting;->show()V

    .line 867
    .end local v6    # "quickSetting":Lcom/smc/gf/quicksettinglib/QuickSetting;
    :cond_d1
    return v7
"""
QS_LINES = [
    '    new-instance v6, Lcom/smc/gf/quicksettinglib/QuickSetting;',
    '    invoke-direct {v6, v0}, Lcom/smc/gf/quicksettinglib/QuickSetting;-><init>(Landroid/content/Context;)V',
    '    invoke-virtual {v6}, Lcom/smc/gf/quicksettinglib/QuickSetting;->show()V',
]
TK_TWO = """.method public KeyHandler(ILandroid/view/KeyEvent;)Z
    .registers 4
    .param p1, "keyCode"    # I
    .param p2, "event"    # Landroid/view/KeyEvent;

    const/4 v1, 0x0

    .line 845
    invoke-virtual {p0, p1, p2, v1}, Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;->KeyHandler(ILandroid/view/KeyEvent;Z)Z

    move-result v0

    return v0
.end method
"""
TK_HEAD = """.method public KeyHandler(ILandroid/view/KeyEvent;Z)Z
    .registers 22
    .param p1, "keyCode"    # I
    .param p2, "event"    # Landroid/view/KeyEvent;
    .param p3, "fromNative"    # Z

    .line 849
    move-object/from16 v0, p0

    move-object/from16 v1, p2

    move/from16 v2, p3

    invoke-static/range {p1 .. p2}, Lcom/mediatek/wwtv/tvcenter/util/KeyMap;->getKeyCode(ILandroid/view/KeyEvent;)I

    move-result v5

    const/4 v7, 0x1

    const-string v8, "TurnkeyUiMainActivity"

    const-string v9, "step 3. the active component do not handle the key, call isKeyHandler"

    invoke-static {v8, v9}, Lcom/mediatek/wwtv/tvcenter/util/MtkLog;->d(Ljava/lang/String;Ljava/lang/String;)V

"""
TK_TAIL = """    :cond_d2
    iget-object v8, v0, Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;->mNavCompsMagr:Lcom/mediatek/wwtv/tvcenter/nav/util/ComponentsManager;

    invoke-virtual {v8, v5, v1}, Lcom/mediatek/wwtv/tvcenter/nav/util/ComponentsManager;->showNavComponent(ILandroid/view/KeyEvent;)Lcom/mediatek/wwtv/tvcenter/nav/view/common/NavBasic;

    const/4 v3, 0x0

    return v3
.end method
"""
TK_RESUME = """
.method protected onResume()V
    .registers 8

    iget-object v1, p0, Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;->curInputName:Ljava/lang/String;

    const-string v2, "Composite"

    invoke-virtual {v1, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v1

    return-void
.end method
"""
TK_SRC = """.class public Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;
.super Landroid/app/Activity;

.field public static mIsLiveTVInited:Z

""" + TK_TWO + '\n' + TK_HEAD + TK_MENU + TK_TAIL + TK_RESUME
KM_SIG = '.method public KeyHandler(ILandroid/view/KeyEvent;Z)Z'
SMALI_INSN = re.compile(r'^\s+([a-z][a-z0-9/-]*)\s*(.*)$')


def km_insns(body):
    """(opcode, operands) of every instruction of a method body; directives, labels, comments and blanks left out."""
    out = []
    for l in body.split('\n'):
        m = SMALI_INSN.match(l)
        if m:
            out.append((m.group(1), m.group(2)))
    return out


class KeyMenuHook(unittest.TestCase):
    """Target 16: MENU on an input starts Prism's HDMI menu, VAVA's QuickSetting stays as the fallback."""
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name
        self.put(TK, TK_SRC)

    def tearDown(self):
        self.t.cleanup()

    put = Hook.put
    get = Hook.get
    run_hook = Hook.run_hook

    def hooked(self):
        r = self.run_hook()
        self.assertEqual(r.returncode, 0, r.stderr)
        return method(self.get(TK), KM_SIG)

    def added(self):
        """The lines the hook added to the 3-arg KeyHandler, in order (the original lines are all still there)."""
        before = method(TK_SRC, KM_SIG).split('\n')
        after = self.hooked().split('\n')
        out, j = [], 0
        for l in after:
            if j < len(before) and l == before[j]:
                j += 1
            else:
                out.append(l)
        self.assertEqual(j, len(before), 'an original line was changed or dropped')
        return out

    def assert_refused(self, s, word):
        self.put(TK, s)
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn(word, r.stderr)
        self.assertEqual(self.get(TK), s)

    def test_resume_without_input_name(self):
        """2026-12-26: right after the update's restart the input had no name yet: LiveTV stopped in onResume."""
        self.hooked()
        body = method(self.get(TK), '.method protected onResume()V')
        self.assertIn('invoke-virtual {v2, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z', body)
        self.assertNotIn('{v1, v2}', body)
        self.assert_refused(TK_SRC.replace('"Composite"', '"Other"'), 'onResume')

    def test_alone_in_its_dex(self):
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '80'), r.stderr)

    def test_starts_prism_panel(self):
        body = self.hooked()
        for want in ('const-string v1, "org.prism.projector"', 'const-string v2, "org.prism.projector.ImageActivity"',
                     'const-string v1, "org.prism.projector.image.start"', 'const/4 v2, 0x2',
                     'const/high16 v1, 0x10000000',
                     'invoke-virtual {v0, v6}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V'):
            self.assertIn(want, body)
        self.assertEqual(body.count("# chroma: MENU opens Prism's HDMI menu, VAVA's panel if that fails (hook-livetv.py)"), 1)

    def test_inserted_block_verbatim(self):
        # the plan's lines, word for word, with vQ = v6, vC = v0, vA = v1, vB = v2
        want = """    :chroma_menu_try_start
    new-instance v6, Landroid/content/Intent;
    invoke-direct {v6}, Landroid/content/Intent;-><init>()V
    const-string v1, "org.prism.projector"
    const-string v2, "org.prism.projector.ImageActivity"
    invoke-virtual {v6, v1, v2}, Landroid/content/Intent;->setClassName(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;
    const-string v1, "org.prism.projector.image.start"
    const/4 v2, 0x2
    invoke-virtual {v6, v1, v2}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;
    const/high16 v1, 0x10000000
    invoke-virtual {v6, v1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
    invoke-virtual {v0, v6}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V
    :chroma_menu_try_end
    .catch Ljava/lang/Exception; {:chroma_menu_try_start .. :chroma_menu_try_end} :chroma_menu_fallback
    goto :chroma_menu_done
    :chroma_menu_fallback
""" + '\n'.join(QS_LINES[:2])
        self.assertIn(want, self.hooked().replace('\n\n', '\n'))

    def test_repeat_does_nothing(self):
        # a held MENU (repeatCount > 0) starts nothing and opens no QuickSetting: it goes to "return v7" (true,
        # consumed, as LiveTV returns after show()); a null event (the native path) counts as a first press
        body = self.hooked()
        guard = """    if-eqz p2, :chroma_menu_first
    invoke-virtual/range {p2 .. p2}, Landroid/view/KeyEvent;->getRepeatCount()I
    move-result v1
    if-nez v1, :chroma_menu_done
    :chroma_menu_first
    :chroma_menu_try_start
"""
        self.assertIn(guard, body.replace('\n\n', '\n'))
        self.assertLess(body.index('mIsLiveTVInited'), body.index('getRepeatCount'))
        tail = body[body.index('    :chroma_menu_done'):].split('\n')[1:]
        nxt = [l.strip() for l in tail if l.strip() and not l.strip().startswith(('.line', '.end local', ':'))]
        self.assertEqual(nxt[0], 'return v7')

    def test_keymenu_fallback_keeps_quicksetting(self):
        body = self.hooked()
        after = body[body.index('    :chroma_menu_fallback'):]
        flat = [l for l in after.split('\n') if l.strip() and not l.strip().startswith(('.line', '.local'))]
        self.assertEqual(flat[1:4], QS_LINES)
        self.assertEqual(flat[4], '    :chroma_menu_done')
        self.assertEqual(body.count('QuickSetting;->show()V'), 1)

    def test_return_register_untouched(self):
        # the inserted lines never write v7 (the return value), v0 (this, used by the fallback) or p2
        for op, args in km_insns('\n'.join(self.added())):
            if op.startswith(('invoke', 'if-', 'goto')):
                continue
            dest = args.split(',')[0].strip()
            self.assertNotIn(dest, ('v7', 'v0', 'p2'), (op, args))

    def test_emitted_smali_valid(self):
        # registers: .registers 22 with 4 ins (this, I, KeyEvent, Z) -> locals v0..v17, p2 = v20; non-range invokes
        # only use v0..v15; every label used is defined once; the catch range is ordered
        body = self.hooked()
        added = '\n'.join(self.added())
        for op, args in km_insns(added):
            regs = re.findall(r'\b([vp])(\d+)\b', args.split('"')[0] if op == 'const-string' else args)
            for kind, n in regs:
                n = int(n)
                if kind == 'v':
                    self.assertLess(n, 18, (op, args))
                    if op.startswith('invoke') and '/range' not in op:
                        self.assertLess(n, 16, (op, args))
                else:
                    self.assertEqual(n, 2, (op, args))
                    self.assertTrue(op.endswith('/range') or op.startswith('if-'), (op, args))
        used = set(re.findall(r':(chroma_menu_\w+)', body))
        for lab in used:
            self.assertEqual(len(re.findall(r'^\s*:%s\s*$' % lab, body, re.M)), 1, lab)
        self.assertLess(body.index('    :chroma_menu_try_start'), body.index('    :chroma_menu_try_end'))
        self.assertLess(body.index('    :chroma_menu_try_end'), body.index('    :chroma_menu_fallback'))

    def test_twice_is_noop(self):
        self.run_hook()
        first = self.get(TK)
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '80'), r.stderr)
        self.assertEqual(first, self.get(TK))

    def test_menu_keycode_check_missing_fails(self):
        self.assert_refused(TK_SRC.replace('const/16 v8, 0x52', 'const/16 v8, 0x53'), '0x52')

    def test_liveTV_inited_check_missing_fails(self):
        self.assert_refused(TK_SRC.replace('->mIsLiveTVInited:Z', '->mOther:Z'), 'mIsLiveTVInited')

    def test_two_quicksettings_fail(self):
        a = TK_SRC.index('    new-instance v6, Lcom/smc/gf/quicksettinglib/QuickSetting;')
        s = TK_SRC[:a] + '\n'.join(QS_LINES[:1]) + '\n\n' + TK_SRC[a:]
        self.assert_refused(s, 'QuickSetting')

    def test_code_after_show_fails(self):
        s = TK_SRC.replace('    :cond_d1\n    return v7\n', '    :cond_d1\n    const/4 v1, 0x0\n    return v7\n')
        self.assert_refused(s, 'return')

    def test_event_register_written_fails(self):
        # the repeat guard reads p2 at the MENU block: refuse when the method writes p2 anywhere
        s = TK_SRC.replace('    move/from16 v2, p3\n', '    move/from16 v2, p3\n\n    const/4 p2, 0x0\n')
        self.assert_refused(s, 'p2')

    def test_no_room_for_scratch_fails(self):
        # with 4 ins, .registers 6 leaves locals v0, v1 only: v6 / v7 would be parameters, so refuse
        self.assert_refused(TK_SRC.replace('    .registers 22\n', '    .registers 6\n', 1), 'register')

    def test_other_methods_untouched(self):
        self.run_hook()
        self.assertEqual(method(self.get(TK), '.method public KeyHandler(ILandroid/view/KeyEvent;)Z'),
                         method(TK_SRC, '.method public KeyHandler(ILandroid/view/KeyEvent;)Z'))
        self.assertTrue(self.get(TK).startswith(TK_SRC[:TK_SRC.index(KM_SIG)]))

    def test_all_six_targets(self):
        for f, s in ((BBR, BBR_SRC), (MA, MA_SRC), (IPA, IPA_SRC), (SP, SP_SRC)):
            self.put(f, s)
        real = os.path.join(os.path.dirname(__file__), '..', '..', 'build', 'vsmali', 'LiveTV', TIME)
        self.put(TIME, open(real).read())
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '127'), r.stderr)
        # automatic time: neither switched off nor on, and a second run changes nothing
        once = self.get(TIME)
        self.assertNotIn('->setSystemTimeAutomatic(', once)
        self.run_hook()
        self.assertEqual(self.get(TIME), once)

    def test_prism_side_matches(self):
        src = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma', 'apps', 'Prism', 'src',
                           'org', 'prism', 'projector', 'ImageActivity.java')
        img = open(src).read()
        self.assertIn('static final String START = "org.prism.projector.image.start";', img)
        self.assertIn('static final int START_INPUT = 2;', img)

    def test_scripts_expect_127(self):
        root = os.path.join(os.path.dirname(__file__), '..', 'aosp')
        self.assertIn('[ $h = 127 ]', open(os.path.join(root, 'test-livetv-hook.sh')).read())
        patch = open(os.path.join(root, 'patch-vava-apks.sh')).read()
        self.assertIn('"$ltvhook" = 127', patch)
        # the check runs inside bash -c '...': no apostrophe in it
        self.assertIn('"$ltvhook" = 127 ] || { echo "LiveTV: input name after a start, automatic time, source key, TV menu source entry, USB entry, MENU panel '
                      'screens or MENU opens the Prism HDMI menu not found', patch)


if __name__ == '__main__':
    unittest.main()
