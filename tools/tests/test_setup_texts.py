"""Prism first-setup texts (res/values*/strings_setup.xml): the same names in all 10 languages.

The spec's "New texts" list is the approved set; `setup_retry` ("Retry" on the remote step's pairing failure) was
added by the user's decision of 2026-12-16. Any other new setup text needs the user first. Host-only:
    python3 -m unittest tools/tests/test_setup_texts.py -v
"""
import os
import sys
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_smc_interface import APP, read  # noqa: E402

RES = os.path.join(APP, "res")
LOCALES = ("values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-pt",
           "values-zh-rCN", "values-zh-rTW")
# the 22 texts of the setup plan, plus Retry (user's decision, 2026-12-16)
APPROVED = {
    "setup_language_title", "setup_remote_title", "setup_remote_hint", "setup_remote_connected", "setup_ok",
    "setup_skip", "setup_next", "setup_network_title", "setup_ethernet", "setup_not_connected", "setup_ip_settings",
    "setup_dhcp", "setup_static", "setup_picture_title", "setup_picture_hint", "setup_complete", "setup_alexa_title",
    "setup_sign_in", "setup_not_now", "setup_done_title", "setup_continue", "setup_wifi_turn_on",
    "setup_retry",
    "setup_apps_title", "setup_apps_hint",      # the Home screen and apps step (user asked for it, 2026-12-18)
}
RETRY = {"values": "Retry", "values-ar": "إعادة المحاولة", "values-de": "Wiederholen", "values-es": "Reintentar",
         "values-fr": "Réessayer", "values-it": "Riprova", "values-ja": "再試行", "values-pt": "Tentar novamente",
         "values-zh-rCN": "重试", "values-zh-rTW": "重試"}


def texts(values_dir):
    root = ET.parse(os.path.join(RES, values_dir, "strings_setup.xml")).getroot()
    return {e.get("name"): e.text for e in root.findall("string")}


class SetupTexts(unittest.TestCase):
    def test_only_approved_texts_in_every_language(self):
        for d in LOCALES:
            self.assertEqual(set(texts(d)), APPROVED, d)

    def test_retry_wording(self):
        for d, want in RETRY.items():
            self.assertEqual(texts(d)["setup_retry"], want, d)

    def test_retry_on_the_remote_failure_focused_first(self):
        src = read(os.path.join(APP, "src", "org", "prism", "projector", "SetupRemoteStep.java"))
        self.assertIn("R.string.setup_retry", src)
        self.assertIn("state == State.FAILED ? retry : skip", src)


if __name__ == "__main__":
    unittest.main()
