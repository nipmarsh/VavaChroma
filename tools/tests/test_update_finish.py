"""The projector's own second restart after an update (OtaFinishActivity, user decision 2026-12-23): its texts in all
10 locales, the permission in both files, and that the restart is remembered before it is asked (no restart loop).
Host-only. Run: python3 -m unittest tools.tests.test_update_finish -v
"""
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import LOCALES, RES, SRC, read, strings

APP = os.path.dirname(RES)
KEYS = {"update_finish_title", "update_finish_body", "update_status_unpacking", "update_status_preparing"}


class UpdateFinish(unittest.TestCase):
    def test_texts_in_all_locales(self):
        en = strings(os.path.join(RES, "values", "strings_update_finish.xml"))
        self.assertEqual(set(en), KEYS)
        for folder in LOCALES[1:]:
            t = strings(os.path.join(RES, folder, "strings_update_finish.xml"))
            self.assertEqual(set(t), KEYS, folder)
            for k in KEYS:
                self.assertTrue(t[k].strip() and t[k] != en[k], "%s %s" % (folder, k))

    def test_reboot_permission_asked_and_allowed(self):
        # asked without being in the privapp list, Android refuses to start
        self.assertIn('"android.permission.REBOOT"', read(os.path.join(APP, "AndroidManifest.xml")))
        self.assertIn('<permission name="android.permission.REBOOT" />',
                      read(os.path.join(APP, "etc", "privapp-permissions-prism.xml")))

    def test_remembered_before_the_restart(self):
        s = read(os.path.join(SRC, "OtaFinishActivity.java"))
        self.assertEqual(len(re.findall(r"\.reboot\(", s)), 1)
        # plain: "ota" with no update to write leaves the projector in standby (device 2026-12-18, 2026-12-24)
        self.assertIn(".reboot(null)", s)
        self.assertLess(s.index("KEY_FINISHED, OtaFinish.key(s, mtime)).commit()"), s.index(".reboot("))

    def test_a_key_does_not_cancel_the_restart(self):
        s = read(os.path.join(SRC, "OtaFinishActivity.java"))
        stop = s[s.index("void onStop()"):s.index("void onDestroy()")]
        self.assertIn("isInteractive()", stop)              # only standby closes the card
        self.assertEqual(stop.count("close()"), 1)
        self.assertLess(stop.index("close()"), stop.index("this::showAgain"))


if __name__ == "__main__":
    unittest.main()
