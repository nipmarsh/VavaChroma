"""A focused button grows; nothing around it may cut it (user, 2026-12-20: several times, must never come back).
Only Grow.java and Ui.focusScale may scale a view: both tell the boxes around it not to cut it."""
import glob, os, re, unittest

SRC = os.path.join(os.path.dirname(os.path.abspath(__file__)), '../aosp/device/chroma/apps/Prism/src/org/prism/projector')
SCALE = re.compile(r'\.setScale[XY]\(|\.scale[XY](By)?\(|"scale[XY]"|View\.SCALE_[XY]|ScaleAnimation')


def code(name):
    with open(os.path.join(SRC, name), encoding='utf-8') as f:
        t = f.read()
    return re.sub(r'//[^\n]*', '', re.sub(r'/\*.*?\*/', '', t, flags=re.S))


class NoCrop(unittest.TestCase):
    def test_only_the_shared_code_scales(self):
        bad = []
        for p in sorted(glob.glob(SRC + '/**/*.java', recursive=True)):
            n = os.path.relpath(p, SRC)
            if n not in ('Grow.java', 'Ui.java') and SCALE.search(code(n)):
                bad.append(n)
        self.assertEqual(bad, [], 'use Ui.focusScale or Grow.set / Grow.ease: they keep the button whole')

    def test_ui_scales_only_in_focus_scale(self):
        t = code('Ui.java')
        i = t.index('static StateListAnimator focusScale(View v, float sx, float sy, float z) {')
        body = t[i:t.index('\n    }\n', i)]
        self.assertIn('Grow.whole(v);', body)
        self.assertEqual(len(SCALE.findall(t)), len(SCALE.findall(body)))

    def test_grow_unclips_first(self):
        t = code('Grow.java')
        for m in ('static void set(View v, float sx, float sy) {', 'static void ease(View v, float s, int ms) {'):
            self.assertTrue(t[t.index(m) + len(m):].lstrip().startswith('unclip(v);'), m)
        self.assertIn('Ui.noClip(g);', t)
        self.assertIn('Grow.check(', code('PrismApp.java'))


if __name__ == '__main__':
    unittest.main()
