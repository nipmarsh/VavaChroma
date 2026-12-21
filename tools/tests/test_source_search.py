"""LiveTV's source search screens (user 2026-12-20): "Searching for source" (TurnkeyUiMainActivity.load) and the
search timeout screen (TwinkleView) keep LiveTV's logic and are drawn in Prism's look (SourceLook, mockup A).
Host-only: reads the tree and runs the hook on stand-ins of LiveTV's two methods. Run:
    python3 -m unittest tools.tests.test_source_search -v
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
HOOK = os.path.join(ROOT, 'tools/aosp/compat/hook-source-search.py')
LOOK = os.path.join(ROOT, 'tools/aosp/compat/src/org/chroma/compat/SourceLook.java')
PATCH = os.path.join(ROOT, 'tools/aosp/patch-vava-apks.sh')
MAIN = 'com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali'
TWINKLE = 'com/mediatek/wwtv/tvcenter/nav/view/TwinkleView.smali'
MC = 'Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;'
TC = 'Lcom/mediatek/wwtv/tvcenter/nav/view/TwinkleView;'

ENGLISH = {
    'source_searching': 'Searching for source…',
    'source_no_signal': 'No signal found',
}

# The shape of LiveTV's preInit() around "load" and of TwinkleView.init() (baksmali of VAVA's LiveTV.apk), trimmed
MAIN_SMALI = ('.class public ' + MC + '\n.super Landroid/app/Activity;\n\n'
              '.method private preInit()V\n    .registers 6\n\n'
              '    const v3, 0x7f0b0233\n\n'
              '    invoke-virtual {v2, v3}, Landroid/widget/FrameLayout;->findViewById(I)Landroid/view/View;\n\n'
              '    move-result-object v2\n\n    check-cast v2, Landroid/widget/RelativeLayout;\n\n'
              '    iput-object v2, p0, %s->load:Landroid/widget/RelativeLayout;\n\n'
              '    .line 1085\n    iget-object v2, p0, %s->load:Landroid/widget/RelativeLayout;\n\n'
              '    const/4 v3, 0x0\n\n'
              '    invoke-virtual {v2, v3}, Landroid/widget/RelativeLayout;->setVisibility(I)V\n\n'
              '    return-void\n.end method\n' % (MC, MC))
TWINKLE_SMALI = ('.class public ' + TC + '\n.super Lcom/mediatek/wwtv/tvcenter/nav/view/common/NavBasicView;\n\n'
                 '.method public init()V\n    .registers 4\n\n'
                 '    const v1, 0x7f0d011a\n\n'
                 '    invoke-virtual {v0, v1, p0}, Landroid/view/LayoutInflater;->inflate(ILandroid/view/ViewGroup;)Landroid/view/View;\n\n'
                 '    const v0, 0x7f0b03a8\n\n'
                 '    invoke-virtual {p0, v0}, %s->findViewById(I)Landroid/view/View;\n\n'
                 '    move-result-object v0\n\n    check-cast v0, Landroid/widget/RelativeLayout;\n\n'
                 '    iput-object v0, p0, %s->windows_right:Landroid/widget/RelativeLayout;\n\n'
                 '    .line 161\n    const v0, 0x1000010\n\n'
                 '    return-void\n.end method\n' % (TC, TC))


def run_hook(files):
    d = tempfile.mkdtemp()
    for f, text in files.items():
        p = os.path.join(d, f)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, 'w').write(text)
    r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
    return r, {f: open(os.path.join(d, f)).read() for f in files}, d


BOTH = {MAIN: MAIN_SMALI, TWINKLE: TWINKLE_SMALI}


class Texts(unittest.TestCase):
    def test_english(self):
        self.assertEqual(strings(os.path.join(RES, 'values', 'strings_source.xml')), ENGLISH)

    def test_all_locales_translated(self):
        for folder in LOCALES:
            t = strings(os.path.join(RES, folder, 'strings_source.xml'))
            self.assertEqual(set(t), set(ENGLISH), folder)
            for k, v in t.items():
                self.assertTrue(v.strip(), (folder, k))
                if folder != 'values':
                    self.assertNotEqual(v, ENGLISH[k], (folder, k))

    def test_english_fallback_in_sourcelook_matches(self):
        src = open(LOOK).read().replace('\\u2026', '…')
        for k, v in ENGLISH.items():
            self.assertRegex(src, r'"%s",\s*"%s"' % (re.escape(k), re.escape(v)), k)


class Hook(unittest.TestCase):
    def test_both_screens(self):
        r, out, _ = run_hook(BOTH)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '3'), r.stderr)
        m = out[MAIN]
        put = m.index('->load:Landroid/widget/RelativeLayout;\n')
        call = m.index('invoke-static {v2}, Lorg/chroma/compat/SourceLook;->searching(Landroid/view/ViewGroup;)V')
        self.assertLess(put, call)
        self.assertLess(call, m.index('iget-object v2, p0'))            # before LiveTV shows it
        self.assertEqual(m.count('SourceLook'), 1)
        t = out[TWINKLE]
        put = t.index('->windows_right:Landroid/widget/RelativeLayout;\n')
        call = t.index('invoke-static {p0}, Lorg/chroma/compat/SourceLook;->timeout(Landroid/view/ViewGroup;)V')
        self.assertLess(put, call)
        self.assertLess(call, t.index('const v0, 0x1000010'))
        self.assertEqual(t.count('SourceLook'), 1)
        # nothing else of LiveTV changes: only the two added lines and their marks
        for f, before in BOTH.items():
            added = [l for l in out[f].split('\n') if l not in before.split('\n')]
            self.assertEqual(len(added), 2, (f, added))

    def test_twice_is_once(self):
        _, once, d = run_hook(BOTH)
        r = subprocess.run([sys.executable, HOOK, d], capture_output=True, text=True)
        self.assertEqual(r.stdout.strip(), '3')
        for f in BOTH:
            self.assertEqual(open(os.path.join(d, f)).read(), once[f])

    def test_one_class_per_dex(self):
        r, _, _ = run_hook({TWINKLE: TWINKLE_SMALI})
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '2'))
        r, _, _ = run_hook({MAIN: MAIN_SMALI})
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '1'))

    def test_not_in_this_dex(self):
        r = subprocess.run([sys.executable, HOOK, tempfile.mkdtemp()], capture_output=True, text=True)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '0'))

    def test_changed_shape_stops_the_build(self):
        dup = MAIN_SMALI.replace('    .line 1085', '    iput-object v2, p0, %s->load:Landroid/widget/RelativeLayout;\n'
                                 '    .line 1085' % MC)
        for bad in ({MAIN: MAIN_SMALI.replace('->load:', '->loading:')},
                    {MAIN: dup},
                    {MAIN: MAIN_SMALI.replace('.method private preInit()V', '.method private static preInit()V')},
                    {TWINKLE: TWINKLE_SMALI.replace('->windows_right:', '->windows_left:')},
                    {TWINKLE: TWINKLE_SMALI.replace('->inflate(', '->inflateLater(')},
                    {TWINKLE: TWINKLE_SMALI.replace('.method public init()V', '.method public setup()V')}):
            r, _, _ = run_hook(bad)
            self.assertEqual(r.returncode, 1, (bad.keys(), r.stdout))

    def test_build_runs_it_requires_it_and_adds_compat(self):
        s = open(PATCH).read()
        self.assertIn('python3 /compat/hook-source-search.py s_$d', s)
        self.assertIn('LiveTV: source search screens not found', s)
        self.assertRegex(s, r'if \[ \$app = LiveTV \]; then\n\s+k=\$\(ls classes\*\.dex \| wc -l\); cp /tmp/compat/compat\.dex')
        self.assertIn('chroma-compat added as classes$((k+1)).dex (SourceLook)', s)
        # the docker script is one single-quoted string: no apostrophe may be added inside it
        body = s[s.index("bash -c '\n") + 9:s.rindex("echo PATCH DONE'")]     # not the one-line copy step before it
        self.assertNotIn("'", body)


class Look(unittest.TestCase):
    def test_keeps_livetv_views_and_logic(self):
        src = open(LOOK).read()
        for name in ('"loading"', '"source_name"', '"search_signal"'):
            self.assertIn(name, src)
        # LiveTV keeps writing the name and starting the animation on its own views: never replaced by new ones
        self.assertNotIn('setId(', src)
        self.assertNotIn('startAnimation', src)
        self.assertNotIn('setText(curInputName', src)
        # never touches the picture, the light or the input
        for word in ('MtkTv', 'SetCurrent', 'TvView', 'setVisibility(View.GONE)', 'Settings.'):
            self.assertNotIn(word, src)

    def test_never_throws_into_livetv(self):
        src = open(LOOK).read()
        self.assertIn('catch (RuntimeException | LinkageError e)', src)
        self.assertIn("LiveTV's screen kept", src)


if __name__ == '__main__':
    unittest.main()
