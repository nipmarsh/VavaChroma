"""VAVA's str_option_close ("Off" in the MEMC, timer and key-tone bars) was translated literally: fr "Francés",
de "schließen", es "Cerrar", it "chiusura", pt "Fechar", en "Close". Prism shows Off instead (user, 2026-12-18)."""
import glob
import os
import re
import unittest

RES = os.path.join(os.path.dirname(__file__), "..", "aosp", "device", "chroma", "apps", "Prism", "res")
KEYS = ("general_close", "image_opt_close", "pers_close")


def strings(folder):
    out = {}
    for f in glob.glob(os.path.join(RES, folder, "*.xml")):
        for k, v in re.findall(r'<string name="([a-z_]+)">([^<]*)</string>', open(f, encoding="utf-8").read()):
            out[k] = v
    return out


class OffTexts(unittest.TestCase):
    def test_off_options_say_off_in_every_language(self):
        folders = sorted(os.path.basename(d) for d in glob.glob(os.path.join(RES, "values*"))
                         if glob.glob(os.path.join(d, "strings_general.xml")))
        self.assertEqual(len(folders), 10)
        for folder in folders:
            s = strings(folder)
            for k in KEYS:
                self.assertEqual(s[k], s["media_off"], f"{folder} {k}")
                self.assertNotIn(s[k].lower(), ("francés", "close", "schließen", "cerrar", "chiusura", "fechar"))


if __name__ == "__main__":
    unittest.main()
