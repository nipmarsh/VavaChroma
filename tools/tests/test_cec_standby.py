"""A source's HDMI-CEC standby never powers the projector off by itself: a 60 s warning, and only while that source is on screen (2026-12-20: an idle
streamer switched the projector off under the Home screen, several times)."""
import os
import unittest

AOSP = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'aosp')
PATH = 'services/core/java/com/android/server/hdmi/HdmiCecLocalDeviceTv.java'


PRISM = os.path.join(AOSP, 'device', 'chroma', 'apps', 'Prism')


def read(path):
    with open(os.path.join(PRISM, path), encoding='utf-8') as f:
        return f.read()


class CecStandby(unittest.TestCase):
    def setUp(self):
        with open(os.path.join(AOSP, 'patches', 'frameworks-base.diff'), encoding='utf-8') as f:
            d = f.read()
        part = d[d.index('diff --git a/' + PATH):]
        part = part[:part.index('\ndiff --git ', 1)]
        self.added = '\n'.join(l[1:] for l in part.split('\n') if l.startswith('+') and not l.startswith('+++'))

    def test_never_powers_off_by_itself(self):
        a = self.added
        self.assertIn('protected int handleStandby(HdmiCecMessage message)', a)
        self.assertNotIn('super.handleStandby', a)      # the direct power-off
        self.assertLess(a.index('if (!chromaOnScreen(source))'), a.index('startForegroundServiceAsUser('))
        self.assertIn('"org.prism.projector.SourceStandbyService"', a)
        self.assertEqual(a.count('        chromaSourceAwake();'), 2)    # Active Source, Text / Image View On

    def test_any_key_keeps_it_on(self):
        # 2026-12-20, seen on the projector: volume, mute, settings and source never reach the warning's window
        self.assertIn('PhoneWindowManager.sChromaSourceWarningUntil =', self.added)
        with open(os.path.join(AOSP, 'patches', 'frameworks-base.diff'), encoding='utf-8') as f:
            d = f.read()
        p = d[d.index('diff --git a/services/core/java/com/android/server/policy/PhoneWindowManager.java'):]
        p = p[:p.index('\ndiff --git ', 1)]
        block = p[p.index('if (down && sChromaSourceWarningUntil != 0)'):]
        self.assertLess(block.index('putExtra("key", keyCode)'), block.index('return 0;'))
        self.assertLess(p.index('if (down && sChromaSourceWarningUntil != 0)'), p.index('case KeyEvent.KEYCODE_HOME'))

    def test_prisms_warning(self):
        s = read('src/org/prism/projector/SourceStandbyService.java')
        self.assertIn('SECONDS = 60;', s)
        self.assertIn('ACTION_AWAKE = "org.prism.projector.action.SOURCE_AWAKE"', s)
        self.assertIn('"org.prism.projector.action.SOURCE_AWAKE"', self.added)
        self.assertNotIn('PowerCalls', s)               # only the shared countdown turns off, at 0
        self.assertRegex(read('AndroidManifest.xml'), r'SourceStandbyService" android:exported="true"\s+'
                         r'android:permission="android.permission.DEVICE_POWER"')
        o = read('src/org/prism/projector/ShutdownCountdownOverlay.java')
        self.assertIn('if (armed != null) return armed.getAsBoolean();', o)
        # the timer's stored rows are written by the timer's own warning only
        self.assertEqual(o.count('if (armed == null) store.put('), o.count('store.put('))
        self.assertIn('SourceStandbyService.dismiss(this)', read('src/org/prism/projector/PowerMenuActivity.java'))

    def test_texts_in_every_language(self):
        dirs = [d for d in os.listdir(os.path.join(PRISM, 'res'))
                if os.path.exists(os.path.join(PRISM, 'res', d, 'strings_power.xml'))]
        self.assertEqual(len(dirs), 10)
        for d in dirs:
            t = read('res/%s/strings_standby.xml' % d)
            self.assertIn('source_standby_tip', t, d)
            self.assertIn('source_standby_stay_on', t, d)

    def test_on_screen_means_this_port_and_visible(self):
        a = self.added
        self.assertIn('input < 5 || input - 4 != mService.pathToPortId(info.getPhysicalAddress())', a)
        self.assertIn('t.isVisible', a)
        self.assertIn('"com.mediatek.wwtv.tvcenter"', a)
        self.assertTrue(a[a.index('private boolean chromaOnScreen'):].split('\n    }\n')[0].endswith('return false;'))     # anything unknown: stay on

    def test_build_refuses_a_tree_without_our_patches(self):
        with open(os.path.join(AOSP, 'build.sh'), encoding='utf-8') as f:
            b = f.read()
        self.assertLess(b.index('apply-patches.sh --check'), b.index('m -j$JOBS $GOAL'))
        self.assertIn('BUILD FAILED: the source tree differs', b)


if __name__ == '__main__':
    unittest.main()
