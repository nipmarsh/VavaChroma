"""Android 16 audio HAL 4.0 client patch (tools/aosp/patches-16/frameworks-av.diff, frameworks-base.diff): static checks.

VAVA's vendor audio HAL is android.hardware.audio@4.0 (HIDL); 16 dropped that client from libaudiohal.
    python3 -m unittest tools/tests/test_patches16_audio.py -v
"""
import os
import re
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PATCHES = os.path.join(ROOT, "tools", "aosp", "patches-16")


def added(name):
    """Added lines (without the leading +) of one diff, grouped by the file they belong to."""
    files, cur = {}, None
    with open(os.path.join(PATCHES, name)) as f:
        for line in f:
            if line.startswith("+++ b/"):
                cur = line[6:].strip()
                files[cur] = []
            elif cur and line.startswith("+") and not line.startswith("+++"):
                files[cur].append(line[1:].rstrip("\n"))
    return files


class AudioHal40(unittest.TestCase):
    def setUp(self):
        self.av = added("frameworks-av.diff")

    def test_module_with_version_flags(self):
        text = "\n".join(self.av["media/libaudiohal/impl/Android.bp"])
        m = re.search(r'name: "libaudiohal@4\.0"(.*?)\n}', text, re.S)
        self.assertIsNotNone(m, "no libaudiohal@4.0 module added")
        body = m.group(1)
        self.assertIn('"-DMAJOR_VERSION=4"', body)
        self.assertIn('"-DMINOR_VERSION=0"', body)
        self.assertIn('"android.hardware.audio@4.0-util"', body)
        self.assertIn('"android.hardware.audio.effect@4.0"', body)

    def test_factory_entry_last(self):
        text = (open(os.path.join(PATCHES, "frameworks-av.diff")).read())
        m = re.search(r"sAudioHALVersions = \{(.*?)\n[ +]\};", text, re.S)
        self.assertIsNotNone(m)
        entries = [l.lstrip("+ ").strip() for l in m.group(1).splitlines()
                   if re.search(r"Type::(HIDL|AIDL)", l)]
        self.assertTrue(entries[-1].replace(" ", "").startswith("{AudioHalVersionInfo::Type::HIDL,4,0}"),
                        entries)
        self.assertIn("std::array<AudioHalVersionInfo, 5>", "\n".join(self.av["media/libaudiohal/FactoryHal.cpp"]))

    def test_required(self):
        self.assertIn('"libaudiohal@4.0",', [l.strip() for l in self.av["media/libaudiohal/Android.bp"]])

    def test_java_versions_in_sync(self):
        j = added("frameworks-base.diff")["media/java/android/media/AudioHalVersionInfo.java"]
        self.assertTrue(any("HIDL_6_0, HIDL_4_0" in l for l in j), j)

    def test_each_output_has_its_own_level(self):
        # V51: VAVA's Android 9 sent spk_volume for the speakers, headphone_volume for the jack, nothing for ARC
        j = "\n".join(added("frameworks-base.diff")["services/core/java/com/android/server/tv/TvInputHardwareManager.java"])
        self.assertIn('"spk_volume="', j)
        self.assertIn('"headphone_volume="', j)
        self.assertIn("TYPE_BUILTIN_SPEAKER", j)
        self.assertIn("addAction(AudioManager.STREAM_DEVICES_CHANGED_ACTION)", j)

    def test_changes_commented(self):
        for name in ("frameworks-av.diff", "frameworks-base.diff"):
            for path, lines in added(name).items():
                self.assertTrue(any("chroma:" in l.lower() for l in lines), (name, path))


if __name__ == "__main__":
    unittest.main()
