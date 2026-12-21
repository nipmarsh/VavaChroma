"""Host test of tools/aosp/compat/hook-home-stub.py: VAVA ProjectorSettings' home stub (HOME priority 1, reached only
when Prism's own Home cannot be) opens Prism's HomeForwarder, and a failed start opens Android's TV Settings instead
of crashing the HOME activity again and again. Synthetic smali in the shape of VAVA's HomeActivity.goHome(), plus the
real one when build/vsmali has it. Host-only. Run:
    python3 -m unittest tools/tests/test_home_stub_hook.py -v
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
HOOK = os.path.join(ROOT, 'tools', 'aosp', 'compat', 'hook-home-stub.py')
PATCH = os.path.join(ROOT, 'tools', 'aosp', 'patch-vava-apks.sh')
F = 'com/smc/android/projectorsettings/HomeActivity.smali'
REAL = os.path.join(ROOT, 'build', 'vsmali', 'ProjectorSettings', F)
CLS = 'Lcom/smc/android/projectorsettings/HomeActivity;'

SRC = """.class public Lcom/smc/android/projectorsettings/HomeActivity;
.super Landroid/app/Activity;

.method private goHome()V
    .registers 5

    .line 96
    new-instance v0, Landroid/content/Intent;

    invoke-direct {v0}, Landroid/content/Intent;-><init>()V

    .line 97
    .local v0, "intent":Landroid/content/Intent;
    new-instance v1, Landroid/content/ComponentName;

    const-string v2, "com.appo.launcher6"

    const-string v3, "com.appo.launcher6.ui.activities.MainActivity"

    invoke-direct {v1, v2, v3}, Landroid/content/ComponentName;-><init>(Ljava/lang/String;Ljava/lang/String;)V

    invoke-virtual {v0, v1}, Landroid/content/Intent;->setComponent(Landroid/content/ComponentName;)Landroid/content/Intent;

    .line 98
    const/high16 v1, 0x10000000

    invoke-virtual {v0, v1}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;

    .line 99
    invoke-virtual {p0, v0}, Lcom/smc/android/projectorsettings/HomeActivity;->startActivity(Landroid/content/Intent;)V

    .line 100
    invoke-virtual {p0}, Lcom/smc/android/projectorsettings/HomeActivity;->getContentResolver()Landroid/content/ContentResolver;

    move-result-object v1

    const-string v2, "general_last_channel"

    const/4 v3, 0x0

    invoke-static {v1, v2, v3}, Landroid/provider/Settings$Global;->putInt(Landroid/content/ContentResolver;Ljava/lang/String;I)Z

    .line 101
    return-void
.end method

.method protected onResume()V
    .registers 2
    invoke-super {p0}, Landroid/app/Activity;->onResume()V
    invoke-direct {p0}, Lcom/smc/android/projectorsettings/HomeActivity;->goHome()V
    return-void
.end method
"""


def tree(src):
    d = tempfile.mkdtemp()
    p = os.path.join(d, F)
    os.makedirs(os.path.dirname(p))
    with open(p, 'w') as f:
        f.write(src)
    return d, p


def run(d):
    r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
    return r.returncode, r.stdout.strip(), r.stderr


def go_home(text):
    a = text.index('.method private goHome()V')
    return text[a:text.index('.end method', a)]


class HomeStubHook(unittest.TestCase):
    def hooked(self, src=SRC):
        d, p = tree(src)
        self.addCleanup(shutil.rmtree, d)
        rc, out, err = run(d)
        self.assertEqual((rc, out), (0, '1'), err)
        with open(p) as f:
            return d, p, f.read()

    def test_targets_prism_forwarder(self):
        _, _, s = self.hooked()
        body = go_home(s)
        self.assertIn('const-string v2, "org.prism.projector"', body)
        self.assertIn('const-string v3, "org.prism.projector.HomeForwarder"', body)
        self.assertNotIn('com.appo.launcher6', s)

    def test_failed_start_opens_tv_settings(self):
        _, _, s = self.hooked()
        body = go_home(s)
        start = '    invoke-virtual {p0, v0}, %s->startActivity(Landroid/content/Intent;)V\n' % CLS
        self.assertEqual(body.count(start), 1)
        i = body.index(start)
        self.assertTrue(body[:i].endswith(':chroma_try_home\n'))
        self.assertIn('.catch Ljava/lang/RuntimeException; {:chroma_try_home .. :chroma_try_home_end} '
                      ':chroma_home_failed', body)
        h = body[body.index('    :chroma_home_failed\n'):]
        self.assertTrue(h.split('\n')[1].strip() == 'move-exception v1', 'handler starts with move-exception')
        self.assertIn('const-string v2, "android.settings.SETTINGS"', h)
        self.assertIn('invoke-virtual {p0, v1}, %s->startActivity(Landroid/content/Intent;)V' % CLS, h)
        # the Settings start is guarded too, and both paths go on to the original tail (last channel, return)
        self.assertIn('.catch Ljava/lang/RuntimeException; {:chroma_try_settings .. :chroma_try_settings_end} '
                      ':chroma_home_done', h)
        self.assertIn('    goto :chroma_home_done\n', h)
        done = body.index('    :chroma_home_done\n')
        self.assertLess(done, body.index('general_last_channel'))
        # the handler sits after the method's return-void: no fall-through into it
        self.assertLess(body.index('    return-void\n'), body.index('    :chroma_home_failed\n'))

    def test_no_loop_targets(self):
        _, _, s = self.hooked()
        body = go_home(s)
        self.assertNotIn('android.intent.category.HOME', body)
        self.assertNotIn('Lcom/smc/android/projectorsettings/HomeActivity;->goHome', body)
        self.assertNotIn('BootHomeActivity', body)

    def test_registers_in_range(self):
        _, _, s = self.hooked()
        body = go_home(s)
        self.assertIn('.registers 5\n', body)          # v0-v3 + p0: the handler uses v1-v3 only
        for r in ('v4', 'v5', 'v6'):
            self.assertNotIn(' %s,' % r, body)
            self.assertNotIn('{%s' % r, body)

    def test_idempotent(self):
        d, p, s = self.hooked()
        rc, out, _ = run(d)
        self.assertEqual((rc, out), (0, '1'))
        with open(p) as f:
            self.assertEqual(f.read(), s)

    def test_absent_prints_0(self):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d)
        self.assertEqual(run(d)[:2], (0, '0'))

    def test_changed_shape_fails(self):
        for bad in (SRC.replace('"com.appo.launcher6.ui.activities.MainActivity"', '"x.Y"'),
                    SRC.replace('.registers 5', '.registers 4'),
                    SRC.replace('    .line 100\n', '    invoke-virtual {p0, v0}, %s->startActivity(Landroid/content/'
                                'Intent;)V\n    .line 100\n' % CLS)):
            d, _ = tree(bad)
            self.addCleanup(shutil.rmtree, d)
            rc, _, err = run(d)
            self.assertEqual(rc, 1, err)

    @unittest.skipUnless(os.path.isfile(REAL), 'build/vsmali/ProjectorSettings not unpacked')
    def test_real_stub(self):
        with open(REAL) as f:
            src = f.read()
        if ':chroma_home_done' in src:
            self.skipTest('build/vsmali copy already hooked')
        _, _, s = self.hooked(src)
        self.assertIn(':chroma_home_failed', go_home(s))
        self.assertIn('"org.prism.projector.HomeForwarder"', s)

    def test_patch_script_calls_it(self):
        with open(PATCH) as f:
            s = f.read()
        b = s[s.index('if [ $app = ProjectorSettings ]; then'):]
        b = b[:b.index('home stub now opens')]
        self.assertIn('[ "$(python3 /compat/hook-home-stub.py s_$d)" = 1 ] || { echo', b)
        self.assertIn('exit 1; }', b)
        self.assertNotIn('sed -i', b)



class PatchScriptQuoting(unittest.TestCase):
    def test_docker_script_has_no_stray_quote(self):
        """The docker step is one single-quoted bash -c script: an apostrophe inside it (even in a comment) ends it early."""
        src = open(os.path.join(ROOT, "tools/aosp/patch-vava-apks.sh")).read()
        start = src.index("bash -c '\n") + len("bash -c '")     # the long script, not the one-line copy step before it
        body = src[start:src.rindex("'")]
        self.assertNotIn("'", body)


if __name__ == '__main__':
    unittest.main()
