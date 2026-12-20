"""Tests for tools/check-stale-apps.py with fake debugfs listings."""
import importlib.util
import os
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SPEC = importlib.util.spec_from_file_location("csa", os.path.join(os.path.dirname(HERE), "check-stale-apps.py"))
csa = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(csa)

LS = """/2/16877/0/0/./1024/
/2/16877/0/0/../1024/
/12/16877/0/0/Prism/1024/
/13/16877/0/0/ChromaProjector/1024/
"""


class T(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(csa.parse_ls(LS), ["Prism", "ChromaProjector"])

    def test_clean(self):
        self.assertEqual(csa.check({"/system/priv-app": ["Prism", "Shell"], "/system/app": []}), [])

    def test_each_denied_fails(self):
        for n in ("ChromaProjector", "VavaMenu", "BootVideo", "moffice"):
            self.assertEqual(len(csa.check({"/system/product/app": ["Prism", n]})), 1, n)

    def test_listing_fails(self):
        bad = csa.check({"/system/priv-app": csa.parse_ls(LS)})
        self.assertIn("ChromaProjector", bad[0])


if __name__ == "__main__":
    unittest.main()
