#!/usr/bin/env python3
"""The packer's progress reporting must not change MstarUpgrade.bin: pack small fake images with the current
mstar-pack.py twice, progress reporting off and on, and compare bytes. (It compared with a saved copy of the
old packer until 2026-12-20; the install script has changed on purpose since, so that copy is no reference.)
Also checks the progress file and pack-usb's scan_state parser.   python3 tools/tests/test_pack_progress_identical.py"""
import importlib.util, os, random, subprocess, sys, tempfile, time, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def load(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def pack(script, binf, src, fmt, name, env=None):
    m = load(script, name)
    m.time.strftime = lambda *a, **k: '20261217000000'
    old = dict(os.environ)
    os.environ.update(env or {})
    try:
        m.main([script, 'restore', binf, src, '--parts=system,boot', '--format-data=' + fmt, '--disarm'])
    finally:
        os.environ.clear(); os.environ.update(old)


class T(unittest.TestCase):
    def test_identical(self):
        r = random.Random(7)
        with tempfile.TemporaryDirectory() as d:
            src, fmt = d + '/src', d + '/fmt'
            os.mkdir(src); os.mkdir(fmt)
            for n, size in (('system', 3 * 1048576 + 8192), ('boot', 1048576)):
                open('%s/%s.img' % (src, n), 'wb').write(r.randbytes(size))
            open(fmt + '/cache.img', 'wb').write(b'\0' * (5 << 20))
            u = bytearray(7 << 20)          # sparse: a few non-zero spots, one crossing a 1 MiB step
            u[1024:2048] = b'x' * 1024; u[3 * 1048576 - 5:3 * 1048576 + 5] = b'y' * 10; u[-1] = 1
            open(fmt + '/userdata.img', 'wb').write(u)
            a, b = d + '/a.bin', d + '/b.bin'
            prog = d + '/prog'
            os.environ.pop('CHROMA_PACK_PROGRESS', None)
            pack(os.path.join(REPO, 'tools/mstar-pack.py'), a, src, fmt, 'plain')
            pack(os.path.join(REPO, 'tools/mstar-pack.py'), b, src, fmt, 'cur', {'CHROMA_PACK_PROGRESS': prog})
            self.assertEqual(open(a, 'rb').read(), open(b, 'rb').read())
            self.assertGreater(os.path.getsize(a), 4 << 20)
            u = load(os.path.join(REPO, 'tools/pack-usb.py'), 'pu')
            self.assertEqual(u.scan_state(prog), ('userdata', 7 << 20, 7 << 20))
            self.assertIsNone(u.scan_state(d + '/missing'))
            open(prog, 'w').write('scan x 1')       # half-written file
            self.assertIsNone(u.scan_state(prog))


if __name__ == '__main__':
    unittest.main()
