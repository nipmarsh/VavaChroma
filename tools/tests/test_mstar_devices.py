"""MStar hardware files are not open to every app (VAVA's 0666 let any app reach flash, I2C, GPIO, the laser
controller's serial line). chroma-probe.rc makes them 0660 system:drmrpc; Prism gets drmrpc by its permission."""
import os
import re
import unittest

ROOT = os.path.join(os.path.dirname(__file__), '..', 'aosp', 'device', 'chroma')
RC = os.path.join(ROOT, 'prebuilt', 'chroma-probe.rc')
PRISM = os.path.join(ROOT, 'apps', 'Prism')
DEV = os.path.dirname(os.path.dirname(PRISM))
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
        undo = [cmds for t, cmds in self.secs if t == 'on boot && property:persist.chroma.devices_open=1 && property:ro.debuggable=1']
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

class BluetoothSound(unittest.TestCase):
    """V43: our own process for Bluetooth headphones (device/chroma/btaudio)."""
    def test_service_has_a_label(self):
        # init refuses a program without a domain of its own, permissive or not
        rc = open(os.path.join(DEV, 'btaudio', 'chroma_btaudio.rc')).read()
        self.assertRegex(rc, r'\n    seclabel u:r:\w+:s0\n')

    def test_policy_16_has_a2dp_in_our_module_only(self):
        import xml.etree.ElementTree as ET
        r = ET.parse(os.path.join(DEV, 'prebuilt', 'audio_policy_configuration-16.xml')).getroot()
        where = {m.get('name') for m in r.iter('module') for d in m.iter('devicePort') if 'A2DP' in d.get('type')}
        self.assertEqual(where, {'bluetooth'})


class SoundRecorder(unittest.TestCase):
    """The chip's recorder has 2 places and keeps that of a program that ended (V45)."""

    def test_aiaq_audio_is_not_started(self):
        rc = open(RC).read()
        services = [l for l in rc.splitlines() if l.startswith('service ')]
        self.assertTrue(any('chroma_aipq' in l for l in services))
        self.assertFalse([l for l in services if 'aiaq_audio' in l])


class HdmiSoundOutputs(unittest.TestCase):
    """V51 (GitHub issue 3): without a declared route from an input to an output, Android 10 and later record the HDMI
    sound and play it a second time over the chip's own: an echo on ARC, optical and headphones."""

    def test_every_wired_output_takes_the_inputs_directly(self):
        import xml.etree.ElementTree as ET
        r = ET.parse(os.path.join(DEV, 'prebuilt', 'audio_policy_configuration-16.xml')).getroot()
        primary = [m for m in r.iter('module') if m.get('name') == 'primary'][0]
        routes = {x.get('sink'): set(x.get('sources').split(',')) for x in primary.iter('route')}
        for sink in ('Speaker', 'Wired Headset', 'Wired Headphones', 'HDMI Out', 'HDMI ARC', 'Spdif'):
            self.assertLessEqual({'Tv Tuner', 'HDMI In', 'Line In'}, routes[sink], sink)


class SpeakerLevel(unittest.TestCase):
    """Prism mutes the speakers and gives them their level back; without the permission Android refuses both (V45)."""

    def test_prism_may_change_sound_settings(self):
        app = os.path.join(os.path.dirname(os.path.dirname(RC)), 'apps', 'Prism', 'AndroidManifest.xml')
        self.assertIn('android.permission.MODIFY_AUDIO_SETTINGS', open(app).read())


if __name__ == '__main__':
    unittest.main()
