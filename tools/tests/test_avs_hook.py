"""Host test of tools/aosp/compat/hook-avs.py on the real AVS smali (build/vsmali/AVS) copied to a temp dir."""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
HOOK = os.path.join(ROOT, 'tools', 'aosp', 'compat', 'hook-avs.py')
SRC = os.path.join(ROOT, 'build', 'vsmali', 'AVS')
AIM = 'com/zeasn/avsself/AvsInitManager.smali'
SM = 'com/zeasn/saasapi/SaasManager.smali'
MARK = '    # chroma: switched off (hook-avs.py)'


def methods(text, prefix):
    """(header line, body lines) of every method whose header contains prefix."""
    lines = text.split('\n')
    out = []
    for i, l in enumerate(lines):
        if l.startswith('.method ') and prefix in l:
            e = next(j for j in range(i, len(lines)) if lines[j].startswith('.end method'))
            out.append((l, lines[i + 1:e]))
    return out


def first_instruction(body):
    in_ann = False
    for l in body:
        s = l.strip()
        if s.startswith('.annotation'):
            in_ann = True
        elif s.startswith('.end annotation'):
            in_ann = False
        elif not in_ann and s and not s.startswith(('.registers', '.locals', '.param', '.end param', '#')):
            return s
    return None


@unittest.skipUnless(os.path.exists(os.path.join(SRC, AIM)), 'build/vsmali/AVS missing')
class Hook(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name
        for f in (AIM, SM):
            p = os.path.join(self.d, f)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            shutil.copy(os.path.join(SRC, f), p)

    def tearDown(self):
        self.t.cleanup()

    def get(self, f):
        return open(os.path.join(self.d, f)).read()

    def orig(self, f):
        return open(os.path.join(SRC, f)).read()

    def run_hook(self):
        return subprocess.run([sys.executable, HOOK, self.d], capture_output=True, text=True)

    def test_both_start_with_return_void_rest_unchanged(self):
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '3'), r.stderr)
        for f, prefix, n in ((AIM, ' disableAccessibility(', 1), (SM, ' checkAppUpdate(', 3)):
            ms = methods(self.get(f), prefix)
            self.assertEqual(len(ms), n)
            for _, body in ms:
                self.assertEqual(first_instruction(body), 'return-void')
            # taking out the three added lines gives the original file back
            text = self.get(f)
            self.assertEqual(text.count(MARK), n)
            self.assertEqual(text.replace(MARK + '\n    return-void\n\n', ''), self.orig(f))

    def test_other_methods_untouched(self):
        self.run_hook()
        for f, prefix in ((AIM, ' disableAccessibility('), (SM, ' checkAppUpdate(')):
            strip = lambda t: '\n'.join(l for l in t.split('\n') if prefix not in l)
            self.assertEqual(len(methods(self.get(f), '.method ')), len(methods(self.orig(f), '.method ')))
            for (h1, b1), (h2, b2) in zip(methods(self.get(f), ''), methods(self.orig(f), '')):
                self.assertEqual(h1, h2)
                if prefix not in h1:
                    self.assertEqual(b1, b2)

    def test_idempotent(self):
        self.run_hook()
        first = (self.get(AIM), self.get(SM))
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '3'), r.stderr)
        self.assertEqual(first, (self.get(AIM), self.get(SM)))

    def test_only_one_class_present(self):
        os.remove(os.path.join(self.d, SM))
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '1'))

    def test_missing_accessibility_method_fails(self):
        p = os.path.join(self.d, AIM)
        open(p, 'w').write(self.orig(AIM).replace('disableAccessibility', 'somethingElse'))
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('disableAccessibility', r.stderr)

    def test_missing_update_method_fails(self):
        p = os.path.join(self.d, SM)
        open(p, 'w').write(self.orig(SM).replace('checkAppUpdate', 'somethingElse'))
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('checkAppUpdate', r.stderr)


VKR = 'com/zeasn/tvappalexa/core/key/VoiceKeyReceiver.smali'
APP = 'com/zeasn/avsself/AvsSelfApp.smali'
OBS = 'com/zeasn/tvappalexa/AvsObserver.smali'
SVC = 'com/zeasn/tvappalexa/AvsAccessibilityService.smali'   # copied to show it stays untouched (sticky as before)
OD_MARK = '    # chroma: card page release (hook-avs.py)'
OD = 'Lorg/chroma/compat/AvsWebViewRelease;->'


def strip_blocks(text):
    """The file without the card page release blocks (marker, the lines up to the next empty line, that line)."""
    out, skip = [], False
    for l in text.split('\n'):
        if l == OD_MARK:
            skip = True
            continue
        if skip:
            if l == '':
                skip = False
            continue
        out.append(l)
    return '\n'.join(out)


@unittest.skipUnless(os.path.exists(os.path.join(SRC, VKR)), 'build/vsmali/AVS missing')
class CardPageRelease(unittest.TestCase):
    FILES = (AIM, SM, VKR, APP, OBS, SVC, 'com/zeasn/tvappalexa/AvsManager.smali')

    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.d = self.t.name
        for f in self.FILES:
            p = os.path.join(self.d, f)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            shutil.copy(os.path.join(SRC, f), p)

    def tearDown(self):
        self.t.cleanup()

    def get(self, f):
        return open(os.path.join(self.d, f)).read()

    def orig(self, f):
        return open(os.path.join(SRC, f)).read()

    def run_hook(self, *args):
        return subprocess.run([sys.executable, HOOK] + list(args or [self.d]), capture_output=True, text=True)

    def test_mask_63_and_only_blocks_added(self):
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '63'), r.stderr)
        self.assertEqual(self.get(SVC), self.orig(SVC))
        for f, n in ((VKR, 1), (APP, 1), (OBS, 2)):
            self.assertEqual(self.get(f).count(OD_MARK), n, f)
            self.assertEqual(strip_blocks(self.get(f)), self.orig(f), f)

    def test_no_debug_log_level(self):
        f = 'com/zeasn/tvappalexa/AvsManager.smali'
        self.run_hook()
        (_, body), = methods(self.get(f), ' getDebugLevel()')
        self.assertEqual(first_instruction(body), 'sget-object v0, Lcom/zeasn/tvappalexa/bean/DebugLevel;->INFO:'
                                                  'Lcom/zeasn/tvappalexa/bean/DebugLevel;')
        self.assertIn('.field public static final enum INFO:', self.orig('com/zeasn/tvappalexa/bean/DebugLevel.smali'))

    def test_voice_key_first(self):
        self.run_hook()
        (_, body), = methods(self.get(VKR), ' onReceive(')
        self.assertEqual(first_instruction(body), 'invoke-static {p2}, ' + OD + 'onVoiceKey(Landroid/content/Intent;)V')

    def test_calls_in_app_and_observer(self):
        self.run_hook()
        (_, body), = methods(self.get(APP), ' onCreate()V')
        code = [l.strip() for l in body if l.strip() and not l.strip().startswith(('.', '#'))]
        self.assertEqual(code[-2:], ['invoke-static {p0}, ' + OD + 'onAppCreate(Landroid/app/Application;)V', 'return-void'])
        (_, body), = methods(self.get(OBS), ' startAvs()V')
        code = [l.strip() for l in body if l.strip() and not l.strip().startswith(('.', '#'))]
        self.assertEqual(code[-2:], ['invoke-static {}, ' + OD + 'onAvsStarted()V', 'return-void'])
        (_, body), = methods(self.get(OBS), ' lambda$addActionStateObserver$6(')
        self.assertEqual(first_instruction(body), 'invoke-static {p0}, ' + OD + 'onActionState(Ljava/lang/Object;)V')

    def test_idempotent(self):
        self.run_hook()
        first = [self.get(f) for f in self.FILES]
        r = self.run_hook()
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '63'), r.stderr)
        self.assertEqual(first, [self.get(f) for f in self.FILES])

    def test_missing_method_fails(self):
        p = os.path.join(self.d, OBS)
        with open(p, 'w') as f:
            f.write(self.orig(OBS).replace(' startAvs()V', ' startSomething()V'))
        r = self.run_hook()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn('startAvs', r.stderr)


if __name__ == '__main__':
    unittest.main()
