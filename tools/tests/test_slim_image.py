"""Which VAVA / MediaTek apps the Android 13 image installs (chroma_tv_arm.mk PRODUCT_PACKAGES), and that every
GSI module chroma_slim (Android.mk) leaves out still exists in the Android 16 tree (tools/aosp/module-names-16.txt).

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
SLIM_MK = os.path.join(DEVICE, "Android.mk")
NAMES16 = os.path.join(ROOT, "tools", "aosp", "module-names-16.txt")

# chroma_slim names Android 16 no longer has (each one noted in Android.mk, added only when CHROMA_ANDROID is not 16).
GONE_IN_16 = ("com.android.apex.cts.shim.v1_with_prebuilts.flattened",)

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


def slim_overrides(android):
    """The names chroma_slim overrides for one Android version, read the way make reads the module block."""
    mk = read(SLIM_MK)
    block = mk[mk.index("LOCAL_MODULE := chroma_slim"):]
    block = block[:block.index("include $(BUILD_PREBUILT)")]
    names, active, stack = [], True, []
    lines = iter(block.splitlines())
    for line in lines:
        code = line.split("#", 1)[0].strip()
        m = re.match(r"(ifeq|ifneq)\s*\(\$\(CHROMA_ANDROID\),\s*(\d+)\)", code)
        if m:
            stack.append(active)
            same = android == m.group(2)
            active = active and (same if m.group(1) == "ifeq" else not same)
            continue
        if code == "else":
            active = stack[-1] and not active
            continue
        if code == "endif":
            active = stack.pop()
            continue
        m = re.match(r"LOCAL_OVERRIDES_MODULES\s*(\+?:?=)(.*)", code)
        if not m:
            continue
        text = m.group(2)
        while text.rstrip().endswith("\\"):
            text = text.rstrip()[:-1] + " " + next(lines).split("#", 1)[0]
        if active:
            if m.group(1) != "+=":
                names = []
            names += text.split()
    return names


class SlimNamesExist(unittest.TestCase):
    def test_every_slim_name_exists_in_16(self):
        with open(NAMES16) as f:
            known = {l.strip() for l in f if l.strip() and not l.startswith("#")}
        self.assertGreater(len(known), 10000, "module-names-16.txt is not a full module list")
        names = slim_overrides("16")
        self.assertTrue(names)
        for name in names:
            self.assertIn(name, known, name + " is not a module of the 16 tree")

    def test_names_gone_in_16_only_on_13(self):
        for name in GONE_IN_16:
            self.assertNotIn(name, slim_overrides("16"), name)
            self.assertIn(name, slim_overrides("13"), name)

    def test_names_gone_in_16_have_a_note(self):
        comments = "\n".join(l for l in read(SLIM_MK).splitlines() if l.lstrip().startswith("#"))
        for name in GONE_IN_16:
            self.assertIn(name, comments, name)

    def test_13_list_unchanged(self):
        self.assertEqual(sorted(slim_overrides("13")), sorted([
            "NetworkStack", "ManagedProvisioning", "PrintSpooler", "SecureElement", "CompanionDeviceManager",
            "DynamicSystemInstallationService", "com.android.apex.cts.shim.v1_prebuilt",
            "com.android.apex.cts.shim.v1_with_prebuilts.flattened", "cameraserver", "com.android.neuralnetworks",
            "TvProvision", "privapp_whitelist_com.android.tv.provision"]))


if __name__ == "__main__":
    unittest.main()
