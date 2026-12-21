"""Which OTA helper each image installs: 13 gets prebuilt/chroma-ota (erase.req), 16 gets prebuilt/chroma-ota-a16
(erase16.* only), both as /system/bin/chroma-ota. A 16 image with the 13 helper would do nothing on a factory reset or
OTA and leave an erase.req that a later 13 starter acts on. One Soong module does it (soong_config chroma.a16, set by
chroma_tv_arm.mk on 16 only): Soong writes an install rule for every module, so a second module installing
/system/bin/chroma-ota breaks kati ("overriding commands for target"). Host-only, reads the tree. Run:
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


def product_config(android):
    """(PRODUCT_PACKAGES, soong_config_set calls as (namespace, name, value)) of chroma_tv_arm.mk for
    CHROMA_ANDROID=<android>, following its ifeq/ifneq CHROMA_ANDROID blocks (other conditionals are taken as true)."""
    names, soong, active, stack = [], [], True, []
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
        m = re.match(r"\$\(call soong_config_set(?:_bool)?,(\w+),(\w+),(\w+)\)$", code)
        if m:
            if active:
                soong.append(m.groups())
            continue
        m = re.match(r"PRODUCT_PACKAGES\s*\+?=(.*)", code)
        if not m:
            continue
        text = m.group(1)
        while text.rstrip().endswith("\\"):
            text = text.rstrip()[:-1] + " " + next(lines).split("#", 1)[0]
        if active:
            names += text.split()
    return names, soong


def bp_blocks():
    """(module type, body) of every top-level Android.bp module."""
    return re.findall(r"(?m)^(\w+)\s*\{(.*?)\n\}", read(BP), re.S)


def one_module(type_, name):
    hits = [b for t, b in bp_blocks() if t == type_ and re.search(r'^\s*name:\s*"%s",' % re.escape(name), b, re.M)]
    return hits[0] if len(hits) == 1 else None


class OtaHelperSelection(unittest.TestCase):
    def test_16_sets_chroma_a16(self):
        pkgs, soong = product_config("16")
        self.assertIn(("chroma", "a16", "true"), soong)
        self.assertIn("chroma-ota", pkgs)
        self.assertNotIn("chroma-ota-a16", pkgs)

    def test_13_does_not_set_chroma_a16(self):
        pkgs, soong = product_config("13")
        self.assertFalse([v for v in soong if v[:2] == ("chroma", "a16")])
        self.assertIn("chroma-ota", pkgs)
        self.assertNotIn("chroma-ota-a16", pkgs)

    def test_one_module_installs_chroma_ota(self):
        # No second module may install /system/bin/chroma-ota (by name or stem), whatever PRODUCT_PACKAGES picks.
        bp = read(BP)
        self.assertEqual(len(re.findall(r'^\s*name:\s*"chroma-ota",', bp, re.M)), 1)
        self.assertNotRegex(bp, r'name:\s*"chroma-ota-a16"')
        self.assertNotRegex(bp, r'stem:\s*"chroma-ota"')

    def test_module_type_is_soong_config_on_cc_prebuilt_binary(self):
        mt = one_module("soong_config_module_type", "chroma_ota_prebuilt_binary")
        self.assertIsNotNone(mt)
        self.assertRegex(mt, r'module_type:\s*"cc_prebuilt_binary"')
        self.assertRegex(mt, r'config_namespace:\s*"chroma"')
        self.assertRegex(mt, r'bool_variables:\s*\["a16"\]')
        self.assertRegex(mt, r'properties:\s*\["srcs"\]')

    def test_srcs_per_android(self):
        body = one_module("chroma_ota_prebuilt_binary", "chroma-ota")
        self.assertIsNotNone(body)
        self.assertRegex(body, r'a16:\s*\{\s*srcs:\s*\["prebuilt/chroma-ota-a16"\],\s*'
                               r'conditions_default:\s*\{\s*srcs:\s*\["prebuilt/chroma-ota"\],?\s*\}')
        # soong_config appends lists: a top-level srcs would give the module two files.
        self.assertEqual(len(re.findall(r"srcs:", body)), 2)
        self.assertRegex(body, r'compile_multilib:\s*"32"')

    def test_no_select_in_android_bp(self):
        # 13's Soong (the same Android.bp builds 13) has no select().
        code = "\n".join(l.split("//", 1)[0] for l in read(BP).splitlines())
        self.assertNotRegex(code, r"\bselect\s*\(")

    def test_prebuilts_are_the_right_builds(self):
        a16 = read(os.path.join(PREBUILT, "chroma-ota-a16"), "rb")
        a13 = read(os.path.join(PREBUILT, "chroma-ota"), "rb")
        self.assertIn(b"erase16", a16)
        self.assertNotIn(b"erase.req", a16)
        self.assertIn(b"erase.req", a13)
        self.assertNotIn(b"erase16", a13)


if __name__ == "__main__":
    unittest.main()
