"""Host test of tools/aosp/compat/hook-factory-lock.py: VAVA's factory screen (ProjectorSettings .MainActivity)
gets android:permission=HARDWARE_TEST and nothing else in the manifest changes. Runs on the real manifest of
ProjectorSettings.apk.orig; also checked with aapt2 when the Android SDK is there."""
import glob
import importlib.util
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(__file__)
HOOK = os.path.join(HERE, '..', 'aosp', 'compat', 'hook-factory-lock.py')
APK = os.path.join(HERE, '..', 'aosp', 'device', 'chroma', 'prebuilt', 'vava9', 'ProjectorSettings.apk.orig')

spec = importlib.util.spec_from_file_location('hook_factory_lock', HOOK)
hook = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hook)


def short(n):
    return n.replace(hook.PACKAGE, '')


def tree(b):
    """[(element, [(ns, name, resid, raw, type, value)])] with every string resolved."""
    strs, _, psize = hook.read_pool(b, 8)
    mo = 8 + psize
    _, mh, ms = struct.unpack_from('<HHI', b, mo)
    ids = struct.unpack_from('<%dI' % ((ms - mh) // 4), b, mo + mh)
    g = lambda i: None if i == hook.NONE else strs[i]
    out = []
    for o, t, nh, size in hook.nodes(b, mo + ms, len(b)):
        if t == hook.RES_XML_START_ELEMENT:
            ns, nm, ast, asz, ac = struct.unpack_from('<IIHHH', b, o + nh)
            attrs = []
            for k in range(ac):
                a = struct.unpack_from('<IIIHBBI', b, o + nh + ast + k * asz)
                val = g(a[6]) if a[5] == hook.TYPE_STRING else a[6]
                attrs.append((g(a[0]), g(a[1]), ids[a[1]] if a[1] < len(ids) else 0, g(a[2]), a[5], val))
            out.append((g(nm), attrs))
        elif t == hook.RES_XML_END_ELEMENT:
            out.append(('/' + g(struct.unpack_from('<II', b, o + nh)[1]), []))
    return out


@unittest.skipUnless(os.path.exists(APK), 'ProjectorSettings.apk.orig not extracted')
class FactoryLock(unittest.TestCase):
    def setUp(self):
        with zipfile.ZipFile(APK) as z:
            self.orig = z.read('AndroidManifest.xml')
        self.new, self.done = hook.patch(self.orig)

    LOCKED = ['.MainActivity', '.ShutDownActivity', '.TempWarningActivity', '.IrDetectBroadcastActivity']
    PERM = (hook.ANDROID_NS, 'permission', 0x01010006, 'android.permission.HARDWARE_TEST', hook.TYPE_STRING,
            'android.permission.HARDWARE_TEST')

    def test_adds_permission_to_the_four_activities_only(self):
        self.assertEqual(self.done, 4)
        a, b = tree(self.orig), tree(self.new)
        self.assertEqual(len(a), len(b))
        changed = [(x, y) for x, y in zip(a, b) if x != y]
        self.assertEqual(sorted(short(x[1][0][3]) for x, _ in changed), sorted(self.LOCKED))
        for (el, before), (_, after) in changed:
            self.assertEqual(el, 'activity')
            self.assertEqual([x for x in after if x != self.PERM], before)   # sorted by resource id: not always last
            self.assertEqual(after.count(self.PERM), 1)

    def test_other_components_stay_open(self):
        locked = 0
        for el, attrs in tree(self.new):
            if el in ('activity', 'service', 'receiver', 'provider'):
                names = [x[1] for x in attrs]
                if short(attrs[0][3]) in self.LOCKED:
                    locked += 1
                else:
                    self.assertNotIn('permission', names, attrs[0][3])
        self.assertEqual(locked, 4)

    def test_safety_activities_keep_their_filters(self):
        """TempWarning, ShutDown and IrDetect keep the intent filters SmcService / system_server resolve."""
        out = tree(self.new)
        actions = [a[5] for el, attrs in out if el == 'action' for a in attrs if a[1] == 'name']
        for act in ('android.intent.action.SHUTDOWN', 'android.intent.action.TEMP_WARNING',
                    'android.intent.action.IR_DETECTED'):
            self.assertIn(act, actions)

    def test_single_activity_list(self):
        new, done = hook.patch(self.orig, ['.TempWarningActivity'])
        self.assertEqual(done, 1)
        locked = [short(attrs[0][3]) for el, attrs in tree(new)
                  if el == 'activity' and 'permission' in [x[1] for x in attrs]]
        self.assertEqual(locked, ['.TempWarningActivity'])
        again, done = hook.patch(new)           # the other three are added on top
        self.assertEqual(done, 3)

    def test_idempotent(self):
        again, done = hook.patch(self.new)
        self.assertEqual(done, 0)
        self.assertEqual(again, self.new)

    def test_cli(self):
        d = tempfile.mkdtemp()
        p = os.path.join(d, 'AndroidManifest.xml')
        with open(p, 'wb') as f:
            f.write(self.orig)
        r = subprocess.run([sys.executable, HOOK, p], capture_output=True, text=True)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '4'))
        r = subprocess.run([sys.executable, HOOK, p], capture_output=True, text=True)
        self.assertEqual((r.returncode, r.stdout.strip()), (0, '0'))

    def test_missing_activity_fails(self):
        for name in ('.MainActivity', '.TempWarningActivity', '.ShutDownActivity', '.IrDetectBroadcastActivity'):
            bad = self.orig.replace(name.encode('utf-16-le'), (name[:-1] + 'z').encode('utf-16-le'))
            self.assertNotEqual(bad, self.orig, name)
            with self.assertRaises(SystemExit, msg=name):
                hook.patch(bad)

    def test_aapt2_reads_it(self):
        tools = sorted(glob.glob(os.path.expanduser('~/Library/Android/sdk/build-tools/*/aapt2')) +
                       glob.glob(os.path.expanduser('~/Android/Sdk/build-tools/*/aapt2')))
        if not tools:
            self.skipTest('no aapt2')
        d = tempfile.mkdtemp()
        dumps = []
        for name, data in (('a.apk', self.orig), ('b.apk', self.new)):
            with zipfile.ZipFile(os.path.join(d, name), 'w') as z:
                z.writestr('AndroidManifest.xml', data)
            r = subprocess.run([tools[-1], 'dump', 'xmltree', '--file', 'AndroidManifest.xml',
                                os.path.join(d, name)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            dumps.append(r.stdout.splitlines())
        added = [l for l in dumps[1] if l not in dumps[0]]
        self.assertEqual(len(dumps[1]), len(dumps[0]) + 4)
        self.assertEqual(len(added), 4)           # four identical new lines
        self.assertEqual(len(set(l.strip() for l in added)), 1)
        self.assertIn('android:permission(0x01010006)="android.permission.HARDWARE_TEST"', added[0])


if __name__ == '__main__':
    unittest.main()
