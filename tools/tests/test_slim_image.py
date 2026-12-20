"""Which VAVA / MediaTek apps the Android 13 image installs (chroma_tv_arm.mk PRODUCT_PACKAGES).

Pins the apps taken out as unused (evidence: .superpowers/sdd/vava-removal/report.md) and the ones that
must stay: SmcService (fans and temperature) with its HIDL libraries, the HDMI picture stack, and the apps
the user decided to keep. Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_slim_image.py -v
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEVICE = os.path.join(ROOT, "tools", "aosp", "device", "chroma")
MK = os.path.join(DEVICE, "chroma_tv_arm.mk")
PATCH = os.path.join(ROOT, "tools", "aosp", "patch-vava-apks.sh")
PREBUILT = os.path.join(DEVICE, "prebuilt", "vava9")

# Left out: nothing in the image starts, binds or names them.
REMOVED = ("AIPQDisplay", "A2dpSinkPlayer", "VendorDisclaimer", "moffice")

# Fans and temperature: never removed.
SMC = (
    "SmcService", "libchroma_hidlp9",
    "libfanmanager_hidl", "libfanmanager_jni", "libkeytouchmanager_hidl", "libkeytouchmanager_jni",
    "libledmanager_hidl", "libledmanager_jni", "liblightmanager_hidl", "liblightmanager_jni",
    "libmotormanager_hidl", "libmotormanager_jni", "libprojectormanager_hidl", "libprojectormanager_jni",
    "libserialmanager_jni", "libsmcmanager_jni",
    "vendor.smc.hardware.fan@1.0", "vendor.smc.hardware.keytouch@1.0", "vendor.smc.hardware.led@1.0",
    "vendor.smc.hardware.light@1.0", "vendor.smc.hardware.motor@1.0", "vendor.smc.hardware.projector@1.0",
)

# Still needed, or kept by the user's decision (PowerMenu and GFSettings until their checks). VavaMenu left out by
# the user's decision; tools/tests/test_vavamenu_removed.py pins it.
KEEP = (
    "MtkTvInput", "LiveTV", "Arbitratorservice", "ProjectorSettings", "PowerMenu", "GFSettings", "AVS",
    "HotKeyDispatcher", "AutoPair", "EAirPlay", "EShareServer", "EDLNA", "MtkNetworkMonitorService",
    "AppStore", "Prism",
)


def read(path):
    with open(path) as f:
        return f.read()


def product_packages():
    mk = read(MK)
    code = "\n".join(l for l in mk.splitlines() if not l.lstrip().startswith("#"))
    blocks = re.findall(r"PRODUCT_PACKAGES\s*\+?=\s*((?:[^\n]*\\\n)*[^\n]*)", code)
    return set(" ".join(blocks).replace("\\", " ").split())


class VavaAppsInImage(unittest.TestCase):
    def setUp(self):
        self.packages = product_packages()

    def test_removed_apps_not_installed(self):
        for app in REMOVED:
            self.assertNotIn(app, self.packages, app)

    def test_removed_apps_have_a_reason(self):
        mk = read(MK)
        comments = "\n".join(l for l in mk.splitlines() if l.lstrip().startswith("#"))
        for app in REMOVED:
            self.assertIn(app + " (", comments, app)

    def test_removed_apks_kept_for_rollback(self):
        for app in REMOVED:
            self.assertTrue(os.path.isfile(os.path.join(PREBUILT, app + ".apk")), app)

    def test_smc_service_and_hidl_libraries_installed(self):
        for name in SMC:
            self.assertIn(name, self.packages, name)

    def test_kept_apps_installed(self):
        for app in KEEP:
            self.assertIn(app, self.packages, app)

    def test_patch_loop_skips_removed_apps(self):
        for line in read(PATCH).splitlines():
            if line.startswith("COMPAT_APPS=") or line.startswith("for app in "):
                for app in REMOVED:
                    self.assertNotIn(app, line.split(), app)


if __name__ == "__main__":
    unittest.main()
