"""Host test of tools/aosp/compat/hook-hdmi-bridge.py on synthetic smali (same shape as VAVA's ProjectorSettings
PoweronService), and of the keys org.chroma.compat.HdmiBridge carries."""
import os
import re
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(__file__)
HOOK = os.path.join(HERE, '..', 'aosp', 'compat', 'hook-hdmi-bridge.py')
BRIDGE = os.path.join(HERE, '..', 'aosp', 'compat', 'src', 'org', 'chroma', 'compat', 'HdmiBridge.java')
VSMALI = os.path.join(HERE, '..', '..', 'build', 'vsmali', 'LiveTV', 'com', 'smc', 'gf', 'quicksettinglib')
PS = 'com/smc/android/projectorsettings/PoweronService.smali'
CALL = 'invoke-static {p0}, Lorg/chroma/compat/HdmiBridge;->start(Landroid/content/Context;)V'

SRC = """.class public Lcom/smc/android/projectorsettings/PoweronService;
.super Landroid/app/Service;

.method public onBind(Landroid/content/Intent;)Landroid/os/IBinder;
    .registers 3
    const/4 v0, 0x0
    return-object v0
.end method

.method public onCreate()V
    .registers 5

    .line 60
    invoke-super {p0}, Landroid/app/Service;->onCreate()V

    .line 61
    new-instance v0, Landroid/os/HandlerThread;

    const-string v1, "IrDetectThread"

    invoke-direct {v0, v1}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;)V

    return-void
.end method

.method public onStartCommand(Landroid/content/Intent;II)I
    .registers 6
    invoke-super {p0, p1, p2, p3}, Landroid/app/Service;->onStartCommand(Landroid/content/Intent;II)I
    move-result v0
    return v0
.end method
"""


def run(d):
    r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
    return r.returncode, r.stdout.strip(), r.stderr


def tree(src):
    d = tempfile.mkdtemp()
    p = os.path.join(d, PS)
    os.makedirs(os.path.dirname(p))
    with open(p, 'w') as f:
        f.write(src)
    return d, p


class HookTest(unittest.TestCase):
    def test_absent(self):
        self.assertEqual(run(tempfile.mkdtemp())[:2], (0, '0'))

    def test_hooks_once_after_super(self):
        d, p = tree(SRC)
        self.assertEqual(run(d)[:2], (0, '1'))
        s = open(p).read()
        self.assertEqual(s.count(CALL), 1)
        body = s[s.index('.method public onCreate()V'):]
        body = body[:body.index('.end method')]
        self.assertLess(body.index('Landroid/app/Service;->onCreate()V'), body.index(CALL))
        self.assertLess(body.index(CALL), body.index('new-instance v0, Landroid/os/HandlerThread;'))
        # nothing else touched
        self.assertEqual(s.replace(s[s.index('\n    # chroma:'):s.index(CALL) + len(CALL) + 1], ''), SRC)

    def test_idempotent(self):
        d, p = tree(SRC)
        run(d)
        once = open(p).read()
        self.assertEqual(run(d)[:2], (0, '1'))
        self.assertEqual(open(p).read(), once)

    def test_unexpected_shape_fails(self):
        d, p = tree(SRC.replace('    invoke-super {p0}, Landroid/app/Service;->onCreate()V\n', ''))
        code, out, err = run(d)
        self.assertEqual(code, 1)
        self.assertIn('expected 1', err)
        self.assertNotIn(CALL, open(p).read())

    def test_no_oncreate_fails(self):
        d, p = tree(SRC.replace('onCreate()V', 'onCreated()V'))
        self.assertEqual(run(d)[0], 1)


class BridgeKeysTest(unittest.TestCase):
    """The pairs are TvSettingsPlus' (VAVA A9) and the quick panel's own key names."""

    def setUp(self):
        self.src = open(BRIDGE).read()

    def test_pairs(self):
        pairs = re.findall(r'\{"(\w+)", "(\w+)"\}', self.src)
        self.assertEqual(pairs, [('tv_input_hdmi_edid_version', 'g_fusion_picture__hdmi_edid_version'),
                                 ('picture_format', 'g_fusion_picture__pictrue_format')])
        self.assertIn('"hdmi_control_keyevent"', self.src)
        self.assertIn('"hdr_enabled"', self.src)
        self.assertIn('"g_video__vid_hdr"', self.src)

    def test_no_hdr_write_back(self):
        # g_video__vid_hdr is only read (the panel writes it itself); no setConfigValue with HDR_CONFIG
        self.assertNotRegex(self.src, r'setConfigValue\(HDR_CONFIG')

    @unittest.skipUnless(os.path.isdir(VSMALI), 'decompiled LiveTV not present')
    def test_panel_uses_these_keys(self):
        qs = open(os.path.join(VSMALI, 'QuickSetting.smali')).read()
        proxy = open(os.path.join(VSMALI, 'proxy', 'SettingProxy.smali')).read()
        for k in ('"tv_input_hdmi_edid_version"', '"picture_format"'):
            self.assertIn(k, qs)
        for k in ('"hdmi_control_keyevent"', '"hdr_enabled"'):
            self.assertIn(k, proxy)


if __name__ == '__main__':
    unittest.main()
