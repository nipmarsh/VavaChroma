"""docs/porting-kernel-4.9.md must name every Android 16 patch and every Android 16 init file.

    python3 -m unittest tools/tests/test_porting_ledger.py
"""
import glob
import os
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


class PortingLedger(unittest.TestCase):
    def test_every_adaptation_has_an_entry(self):
        with open(os.path.join(ROOT, "docs", "porting-kernel-4.9.md")) as f:
            ledger = f.read()
        files = glob.glob(os.path.join(ROOT, "tools/aosp/patches-16/*.diff"))
        files += glob.glob(os.path.join(ROOT, "tools/aosp/device/chroma/prebuilt/chroma-a16-*.rc"))
        self.assertGreater(len(files), 10)
        missing = sorted(os.path.basename(f) for f in files if os.path.basename(f) not in ledger)
        self.assertEqual(missing, [], "add a row to docs/porting-kernel-4.9.md")


if __name__ == "__main__":
    unittest.main()
