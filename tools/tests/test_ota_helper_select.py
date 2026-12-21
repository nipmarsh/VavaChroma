"""Which OTA helper each image installs: 13 gets prebuilt/chroma-ota (erase.req), 16 gets prebuilt/chroma-ota-a16
(erase16.* only), both as /system/bin/chroma-ota. A 16 image with the 13 helper would do nothing on a factory reset or
OTA and leave an erase.req that a later 13 starter acts on. Host-only, reads the tree. Run:
    python3 -m unittest tools/tests/test_ota_helper_select.py -v
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEVICE = os.path.join(ROOT, "tools", "aosp", "device", "chroma")
MK = os.path.join(DEVICE, "chroma_tv_arm.mk")
BP = os.path.join(DEVICE, "Android.bp")
PREBUILT = os.path.join(DEVICE, "prebuilt")


def read(path, mode="r"):
    with open(path, mode) as f:
        return f.read()


def product_packages(android):
    """PRODUCT_PACKAGES of chroma_tv_arm.mk for CHROMA_ANDROID=<android>, following its ifeq/ifneq CHROMA_ANDROID
    blocks (other conditionals are taken as true)."""
    names, active, stack = [], True, []
    lines = iter(read(MK).splitlines())
    for line in lines:
        code = line.split("#", 1)[0].strip()
        m = re.match(r"(ifeq|ifneq)\s*\(\$\(CHROMA_ANDROID\),\s*(\d+)\)", code)
        if m:
            stack.append(active)
            same = android == m.group(2)
            active = active and (same if m.group(1) == "ifeq" else not same)
            continue
        if code.startswith(("ifeq", "ifneq", "ifdef", "ifndef")):
            stack.append(active)
            continue
        if code == "else":
            active = stack[-1] and not active
            continue
        if code.startswith("endif"):
            active = stack.pop()
            continue
        m = re.match(r"PRODUCT_PACKAGES\s*\+?=(.*)", code)
        if not m:
            continue
        text = m.group(1)
        while text.rstrip().endswith("\\"):
            text = text.rstrip()[:-1] + " " + next(lines).split("#", 1)[0]
        if active:
            names += text.split()
    return names


def bp_module(name):
    for block in re.findall(r"cc_prebuilt_binary\s*\{(.*?)\n\}", read(BP), re.S):
        if re.search(r'^\s*name:\s*"%s",' % re.escape(name), block, re.M):
            return block
    return None


class OtaHelperSelection(unittest.TestCase):
    def test_16_installs_the_a16_helper_only(self):
        pkgs = product_packages("16")
        self.assertIn("chroma-ota-a16", pkgs)
        self.assertNotIn("chroma-ota", pkgs)

    def test_13_installs_the_13_helper_only(self):
        pkgs = product_packages("13")
        self.assertIn("chroma-ota", pkgs)
        self.assertNotIn("chroma-ota-a16", pkgs)

    def test_13_module_unchanged(self):
        # The same check check-release.py (ota_prebuilt) makes on the 13 module.
        self.assertRegex(read(BP), r'cc_prebuilt_binary\s*\{\s*name:\s*"chroma-ota",\s*srcs:\s*\["prebuilt/chroma-ota"\]')
        self.assertNotIn("stem:", bp_module("chroma-ota"))

    def test_a16_module_installs_as_chroma_ota(self):
        block = bp_module("chroma-ota-a16")
        self.assertIsNotNone(block)
        self.assertRegex(block, r'stem:\s*"chroma-ota",')
        self.assertRegex(block, r'srcs:\s*\["prebuilt/chroma-ota-a16"\]')
        self.assertRegex(block, r'compile_multilib:\s*"32"')

    def test_prebuilts_are_the_right_builds(self):
        a16 = read(os.path.join(PREBUILT, "chroma-ota-a16"), "rb")
        a13 = read(os.path.join(PREBUILT, "chroma-ota"), "rb")
        self.assertIn(b"erase16", a16)
        self.assertNotIn(b"erase.req", a16)
        self.assertIn(b"erase.req", a13)
        self.assertNotIn(b"erase16", a13)


if __name__ == "__main__":
    unittest.main()
