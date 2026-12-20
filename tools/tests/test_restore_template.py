"""The restore file the Chroma Toolbox assembles on the projector (header + partitions + tail + footer, see
assets/chroma-backup.sh) must be byte for byte the file `mstar-pack.py restore` writes from the same images."""
import gzip
import os
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib

TOOLS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
PACK = os.path.join(TOOLS, "mstar-pack.py")
PARTS = ["boot", "recovery", "dtb", "vbmeta_a", "vendor", "system", "tvservice"]
# small stand-ins; vendor spans two 32 MiB chunks, as system does on the projector
SIZES = {"boot": 0x3000, "recovery": 0x2000, "dtb": 0x1000, "vbmeta_a": 0x1000, "vendor": 0x2001000,
         "system": 0x5000, "tvservice": 0x1000}


def pack(*args, stamp="20261214000000"):
    env = dict(os.environ, CHROMA_STAMP=stamp)
    r = subprocess.run([sys.executable, PACK, *args], capture_output=True, text=True, env=env)
    assert r.returncode == 0, r.stderr
    return r


def assemble(tdir, imgdir):
    """What the projector does (chroma-backup.sh), in Python."""
    layout = [l.split() for l in open(os.path.join(tdir, "restore-layout.txt"))]
    header = open(os.path.join(tdir, "restore-header.bin"), "rb").read()
    out = bytearray(header)
    for f in layout:
        if f[0] == "part":
            assert int(f[2]) == len(out), f
            data = open(os.path.join(imgdir, f[1] + ".img"), "rb").read()
            assert len(data) == int(f[3]), f
            out += data
        elif f[0] == "tail":
            assert int(f[1]) == len(out), f
            tail = gzip.decompress(open(os.path.join(tdir, "restore-tail.bin.gz"), "rb").read())
            assert len(tail) == int(f[2])
            out += tail
    hcrc = int(next(f for f in layout if f[0] == "hcrc")[1], 16)
    bcrc = zlib.crc32(bytes(out[len(header):]))
    out += b"12345678" + struct.pack("<II", hcrc, bcrc) + header[:16]
    return bytes(out)


class RestoreTemplate(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.d = tempfile.mkdtemp()
        cls.img = os.path.join(cls.d, "img")
        cls.wipe = os.path.join(cls.d, "wipe")
        os.makedirs(cls.img)
        os.makedirs(cls.wipe)
        for i, p in enumerate(PARTS):
            with open(os.path.join(cls.img, p + ".img"), "wb") as f:
                f.write(bytes([(i * 37 + k) & 0xff for k in range(251)]) * (SIZES[p] // 251) +
                        b"\x5a" * (SIZES[p] % 251))
        # sparse ext4 stand-ins: a few non-zero MiB in a big empty file
        for p, size in (("cache", 64 << 20), ("userdata", 256 << 20)):
            with open(os.path.join(cls.wipe, p + ".img"), "wb") as f:
                f.truncate(size)
                for at in (0, 5 << 20, size - (1 << 20)):
                    f.seek(at)
                    f.write(os.urandom(1000) + b"\0" * 2000 + b"\x01")
        cls.ref = os.path.join(cls.d, "ref.bin")
        pack("restore", cls.ref, cls.img, "--format-data=" + cls.wipe, "--disarm")
        cls.tdir = os.path.join(cls.d, "template")
        pack("restore", cls.tdir, cls.img, "--format-data=" + cls.wipe, "--disarm", "--template")

    def test_template_files(self):
        for n in ("restore-header.bin", "restore-tail.bin.gz", "restore-layout.txt"):
            self.assertTrue(os.path.isfile(os.path.join(self.tdir, n)), n)
        self.assertEqual(os.path.getsize(os.path.join(self.tdir, "restore-header.bin")), 0x4000)
        names = [l.split()[1] for l in open(os.path.join(self.tdir, "restore-layout.txt")) if l.startswith("part")]
        self.assertEqual(names, PARTS)

    def test_assembled_equals_packer(self):
        self.assertEqual(assemble(self.tdir, self.img), open(self.ref, "rb").read())

    def test_template_has_no_partition_data(self):
        # the template only carries the script and the formatted data runs, never a partition's bytes
        tail = gzip.decompress(open(os.path.join(self.tdir, "restore-tail.bin.gz"), "rb").read())
        boot = open(os.path.join(self.img, "boot.img"), "rb").read()
        self.assertNotIn(boot[:4096], tail)


if __name__ == "__main__":
    unittest.main()
