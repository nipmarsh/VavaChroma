"""tools/aosp/check-keys.sh: certificate fingerprints of the build volume, $CHROMA_KEYS and a system image.

Throwaway certificates; the volume copy comes from CHROMA_KEYS_TREE and debugfs is a fake that "dumps" a fixture apk.
    python3 -m unittest tools/tests/test_check_keys.py -v
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPT = os.path.join(ROOT, "tools", "aosp", "check-keys.sh")


def make_cert(path, cn):
    key = path + ".tmpkey"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", path,
                    "-subj", "/CN=" + cn, "-days", "2"], check=True, capture_output=True)
    os.remove(key)


class CheckKeys(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = self.tmp.name
        self.keys, self.vol, self.bin = (os.path.join(t, d) for d in ("keys", "vol", "bin"))
        for d in (self.keys, self.vol, self.bin):
            os.makedirs(d)
        for n in ("platform", "releasekey"):
            make_cert(os.path.join(self.keys, n + ".x509.pem"), n)
            shutil.copy(os.path.join(self.keys, n + ".x509.pem"), self.vol)
        self.img = os.path.join(t, "system.img")
        open(self.img, "w").close()
        self.set_image_cert(os.path.join(self.keys, "platform.x509.pem"))
        dbg = os.path.join(self.bin, "debugfs")
        with open(dbg, "w") as f:   # debugfs -R "dump <src> <dest>" img  -> copy the fixture apk
            f.write('#!/bin/sh\ncp "%s" "$(echo "$2" | cut -d" " -f3)"\n' % self.apk)
        os.chmod(dbg, os.stat(dbg).st_mode | stat.S_IEXEC)

    def set_image_cert(self, pem):
        der = os.path.join(self.tmp.name, "cert.rsa")
        subprocess.run(["openssl", "crl2pkcs7", "-nocrl", "-certfile", pem, "-outform", "DER", "-out", der], check=True)
        self.apk = os.path.join(self.tmp.name, "framework-res.apk")
        with zipfile.ZipFile(self.apk, "w") as z:
            z.write(der, "META-INF/CERT.RSA")

    def run_check(self):
        env = dict(os.environ, CHROMA_KEYS=self.keys, CHROMA_KEYS_TREE=self.vol,
                   DEBUGFS=os.path.join(self.bin, "debugfs"), CHROMA_DATA=self.tmp.name)
        return subprocess.run(["bash", SCRIPT, self.img], env=env, capture_output=True, text=True)

    def test_same_keys_ok(self):
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("platform same", r.stdout)
        self.assertIn("image-platform same", r.stdout)
        self.assertTrue(r.stdout.rstrip().endswith("KEYS OK"))

    def test_one_differs(self):
        make_cert(os.path.join(self.vol, "platform.x509.pem"), "other")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("platform DIFFERENT", r.stdout)
        self.assertIn("releasekey same", r.stdout)
        self.assertTrue(r.stdout.rstrip().endswith("KEYS DIFFER"))

    def test_missing_cert(self):
        os.remove(os.path.join(self.vol, "releasekey.x509.pem"))
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("releasekey missing", r.stdout)

    def test_image_differs(self):
        other = os.path.join(self.tmp.name, "other.pem")
        make_cert(other, "other")
        self.set_image_cert(other)
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("image-platform DIFFERENT", r.stdout)

    def test_never_prints_pem(self):
        for make_bad in (False, True):
            if make_bad:
                make_cert(os.path.join(self.vol, "platform.x509.pem"), "other")
            r = self.run_check()
            self.assertNotIn("BEGIN", r.stdout + r.stderr)


if __name__ == "__main__":
    unittest.main()
