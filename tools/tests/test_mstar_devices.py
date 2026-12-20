"""MStar hardware files are not open to every app (VAVA's 0666 let any app reach flash, I2C, GPIO, the laser
controller's serial line). chroma-probe.rc makes them 0660 system:drmrpc; Prism gets drmrpc by its permission."""
import os
import re
import unittest

ROOT = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma')
RC = os.path.join(ROOT, 'prebuilt', 'chroma-probe.rc')
PRISM = os.path.join(ROOT, 'apps', 'Prism')
OTHER = ('miomap malloc mma cmapool mstar_share_resource semutex scaler tuner system gflip msmailbox mdlactl smart ir '
         'apm_bios rtc0 ttyS1 ttyS2 tee0 teepriv0 opteearmtz00').split()
DANGEROUS_MIK = 'flash iic gpio pwm pm wdt uart sar cipher sys'.split()


def sections(text):
    """[(trigger line, [command lines])] of an init rc."""
    out = []
    for line in text.splitlines():
        if re.match(r'^(on|service) ', line):
            out.append((line, []))
        elif out and line.startswith('    ') and not line.strip().startswith('#'):
            out[-1][1].append(line.strip())
    return out


class MstarDevices(unittest.TestCase):
    def setUp(self):
        self.rc = open(RC).read()
        self.secs = sections(self.rc)
        # commands that run on every boot (everything but the undo switch)
        self.normal = [c for t, cmds in self.secs if 'persist.chroma.devices_open' not in t for c in cmds]

    def test_mik_nodes_are_0660_system_drmrpc(self):
        mik = re.findall(r'^    chmod (\d+) /dev/mik/(\w+)$', self.rc, re.M)
        normal = [(m, n) for m, n in mik if 'chmod %s /dev/mik/%s' % (m, n) in self.normal]
        self.assertGreaterEqual(len(normal), 38)
        for mode, name in normal:
            self.assertEqual(mode, '0660', name)
            self.assertIn('chown system drmrpc /dev/mik/' + name, self.normal)
        for name in DANGEROUS_MIK:
            self.assertIn('chmod 0660 /dev/mik/' + name, self.normal)

    def test_other_vava_nodes_restricted_at_boot(self):
        boot = [c for t, cmds in self.secs if t == 'on boot' for c in cmds]
        for n in OTHER:
            self.assertIn('chown system drmrpc /dev/' + n, boot)
            self.assertIn('chmod 0660 /dev/' + n, boot)

    def test_nothing_world_writable_outside_the_undo_switch(self):
        self.assertFalse([c for c in self.normal if re.match(r'chmod 0?6[0-7]6 ', c)])

    def test_app_drawing_files_untouched(self):
        for n in ('mali0', 'ion', 'sw_sync', 'binder', 'ashmem'):
            self.assertNotIn('/dev/' + n + '\n', self.rc.replace(' /dev/' + n + ' ', ' /dev/' + n + '\n'))

    def test_undo_switch(self):
        undo = [cmds for t, cmds in self.secs if t == 'on boot && property:persist.chroma.devices_open=1']
        self.assertEqual(len(undo), 1)
        self.assertIn('chmod 0666 /dev/mik/flash', undo[0])
        self.assertIn('chmod 0666 /dev/ttyS1', undo[0])

    def test_prism_gets_drmrpc(self):
        man = open(os.path.join(PRISM, 'AndroidManifest.xml')).read()
        self.assertRegex(man, r'<permission android:name="org.prism.projector.permission.MSTAR_DEVICES" '
                              r'android:protectionLevel="signature" />')
        self.assertIn('<uses-permission android:name="org.prism.projector.permission.MSTAR_DEVICES" />', man)
        xml = open(os.path.join(PRISM, 'etc', 'mstar-devices-prism.xml')).read()
        self.assertRegex(xml, r'<permission name="org.prism.projector.permission.MSTAR_DEVICES">\s*'
                              r'<group gid="drmrpc" />')
        bp = open(os.path.join(PRISM, 'Android.bp')).read()
        self.assertIn('"mstar-devices-prism.xml",\n    ],', bp)
        self.assertRegex(bp, r'name: "mstar-devices-prism.xml",\s*src: "etc/mstar-devices-prism.xml",\s*'
                             r'sub_dir: "permissions",')


if __name__ == '__main__':
    unittest.main()
