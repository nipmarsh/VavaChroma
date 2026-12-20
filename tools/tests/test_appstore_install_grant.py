"""VAVA's app store needs the REQUEST_INSTALL_PACKAGES appop (install unknown apps) on Android 13; chroma-probe.sh
allows it at every boot, for the store's package only."""
import os
import re
import unittest

PROBE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "aosp", "device", "chroma", "prebuilt",
                     "chroma-probe.sh")
STORE = "cn.zeasn.sunvalley.mtk9669.vstoresubclient"


class AppStoreInstallGrant(unittest.TestCase):
    def setUp(self):
        self.text = open(PROBE).read()

    def test_store_gets_the_appop(self):
        self.assertIn("appops set %s REQUEST_INSTALL_PACKAGES allow" % STORE, self.text)

    def test_only_the_store_gets_it(self):
        pkgs = re.findall(r"appops set (\S+) REQUEST_INSTALL_PACKAGES", self.text)
        self.assertEqual(pkgs, [STORE])

    def test_grant_runs_in_the_booted_branch(self):
        booted = self.text.index("booted)")
        self.assertGreater(self.text.index("appops set " + STORE), booted)
        self.assertLess(self.text.index("appops set " + STORE), self.text.index('log "booted"'))


if __name__ == "__main__":
    unittest.main()
