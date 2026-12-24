"""OTA (GitHub release update) privacy pins on Prism's sources.

The update requests carry nothing that identifies the projector or its owner: no serial, MAC, Android id or install
id, no GitHub token or Authorization header (there is no token on the device, ever), a fixed User-Agent and only the
headers the check and the download need. Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_ota_texts.py -v
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PRISM = os.path.join(ROOT, "tools", "aosp", "device", "chroma", "apps", "Prism")
SRC = os.path.join(PRISM, "src", "org", "prism", "projector")
HTTP = os.path.join(SRC, "OtaHttp.java")
REDIRECTS = os.path.join(PRISM, "core", "org", "prism", "projector", "core", "OtaRedirects.java")
NSC = os.path.join(PRISM, "res", "xml", "network_security_config.xml")
GITHUB_HOSTS = ("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

DEVICE_IDS = ("Build.SERIAL", "getSerial", "ANDROID_ID", "MacAddress", "getHardwareAddress", "Authorization", "token")
ALLOWED_HEADERS = {"User-Agent", "If-None-Match", "Range", "If-Range"}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


class OtaHttpPrivacy(unittest.TestCase):
    def test_no_device_ids_in_http(self):
        text = read(HTTP)
        low = text.lower()
        for word in DEVICE_IDS:
            self.assertNotIn(word.lower(), low, "OtaHttp.java mentions %s" % word)

    def test_fixed_user_agent(self):
        text = read(HTTP)
        self.assertIn('"VavaChroma-OTA/1"', text)
        self.assertRegex(text, r'setRequestProperty\("User-Agent",\s*USER_AGENT\)')

    def test_only_allowed_headers(self):
        text = read(HTTP)
        names = set(re.findall(r'(?:set|add)RequestProperty\(\s*"([^"]+)"', text))
        self.assertTrue(names, "no request header found")
        self.assertLessEqual(names, ALLOWED_HEADERS, "extra headers: %s" % sorted(names - ALLOWED_HEADERS))
        for m in re.finditer(r'(?:set|add)RequestProperty\(\s*([^",)]+)', text):
            self.fail("header name from a variable: %s" % m.group(1))

    def test_redirects_checked_by_hand(self):
        text = read(HTTP)
        self.assertIn("setInstanceFollowRedirects(false)", text)
        self.assertIn("OtaRedirects.walk(", text)
        self.assertNotIn("setFollowRedirects(true)", text)
        self.assertIn("OtaHosts.allowed(", read(REDIRECTS))
        self.assertIn("setUseCaches(false)", text)
        self.assertNotIn("CookieHandler.setDefault", text)
        self.assertNotIn("CookieManager", text)

    def test_cleartext_blocked_for_github_hosts(self):
        text = read(NSC)
        m = re.search(r'<domain-config\s+cleartextTrafficPermitted="false"\s*>(.*?)</domain-config>', text, re.S)
        self.assertIsNotNone(m, "no cleartext-blocking domain-config")
        domains = re.findall(r'<domain\s+includeSubdomains="false"\s*>([^<]+)</domain>', m.group(1))
        self.assertEqual(sorted(domains), sorted(GITHUB_HOSTS))

    def test_no_cookie_handler_anywhere_in_prism(self):
        for dirpath, _, files in os.walk(SRC):
            for name in files:
                if name.endswith(".java"):
                    t = read(os.path.join(dirpath, name))
                    self.assertNotIn("CookieHandler.setDefault", t, name)


# --- Task 10: the Software update screen's texts -----------------------------------------------------------------
RES = os.path.join(PRISM, "res")
SPEC = os.path.join(ROOT, "docs", "superpowers", "specs", "2026-12-17-ota-github-design-draft.md")
LOCALES = ("values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-pt",
           "values-zh-rCN", "values-zh-rTW")
SCREEN = os.path.join(SRC, "AboutUpdateActivity.java")
HELP = os.path.join(SRC, "AboutHelpActivity.java")
CORE_SCREEN = os.path.join(PRISM, "core", "org", "prism", "projector", "core", "OtaScreen.java")


def spec_texts():
    """The approved English, read from the design's "## Texts" table: {name: text} (Help (short) -> help)."""
    text = read(SPEC)
    part = text[text.index("## Texts"):]
    part = part[:part.index("\n## ", 5)] if "\n## " in part[5:] else part
    out = {}
    for m in re.finditer(r"^\| ([^|]+?) \| (.+?) \|$", part, re.M):
        key, value = m.group(1).strip(), m.group(2).strip()
        if key in ("Key",) or set(key) <= set("-"):
            continue
        out["help" if key == "Help (short)" else key] = value
    return out


def android_unescape(v):
    out, i = [], 0
    while i < len(v):
        c = v[i]
        if c == "\\" and i + 1 < len(v):
            n = v[i + 1]
            out.append({"n": "\n", "t": "\t"}.get(n, n))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def strings(path):
    """{name: unescaped value} of one strings XML file."""
    import xml.etree.ElementTree as ET
    root = ET.parse(path).getroot()
    return {e.get("name"): android_unescape("".join(e.itertext())) for e in root.findall("string")}


def ota(folder):
    return strings(os.path.join(RES, folder, "strings_ota.xml"))


class OtaTexts(unittest.TestCase):
    def test_spec_table_read(self):
        t = spec_texts()
        # 31 table rows + Help (short); error_restart_first approved 2026-12-17; status_restarting and
        # notice_update_kept added 2026-12-18 (waiting for the user's OK)
        self.assertEqual(len(t), 33, sorted(t))
        self.assertEqual(t["button_release_notes"], "What's new")
        self.assertEqual(t["status_downloading"], "Downloading... %1$d%%")

    def test_english_exact(self):
        want = {"ota_" + k: v for k, v in spec_texts().items()}
        self.assertEqual(ota("values"), want)

    def test_all_locales_same_keys(self):
        names = set("ota_" + k for k in spec_texts())
        for folder in LOCALES:
            self.assertEqual(set(ota(folder)), names, folder)

    def test_format_args_match(self):
        en = ota("values")
        for folder in LOCALES:
            for name, value in ota(folder).items():
                self.assertEqual(sorted(re.findall(r"%\d\$[sd]|%%", value)),
                                 sorted(re.findall(r"%\d\$[sd]|%%", en[name])), "%s %s" % (folder, name))
                self.assertNotRegex(value.replace("%%", ""), r"%(?!\d\$[sd])", "%s %s" % (folder, name))

    def test_no_forbidden_words(self):
        for folder in LOCALES:
            texts = list(ota(folder).values()) + [strings(os.path.join(RES, folder, "strings_about.xml"))
                                                  .get("about_help_q11", "")]
            for v in texts:
                self.assertNotRegex(v, r"(?i)eshare|wps", folder)

    def test_translations_not_empty_or_english(self):
        en = ota("values")
        for folder in LOCALES[1:]:
            t = ota(folder)
            for name, value in t.items():
                self.assertTrue(value.strip(), "%s %s" % (folder, name))
            same = [n for n in t if t[n] == en[n]]
            self.assertLessEqual(len(same), 2, "%s: untranslated %s" % (folder, same))

    def test_no_other_new_strings(self):
        names = set("ota_" + k for k in spec_texts())
        for dirpath, _, files in os.walk(RES):
            for f in files:
                if f.endswith(".xml"):
                    found = set(re.findall(r'name="(ota_[a-z_]+)"', read(os.path.join(dirpath, f))))
                    self.assertLessEqual(found, names, os.path.join(dirpath, f))

    def test_about_update_strings_gone(self):
        for top in (RES, SRC):
            for dirpath, _, files in os.walk(top):
                for f in files:
                    if f.endswith((".xml", ".java")):
                        self.assertFalse("about_update_" in read(os.path.join(dirpath, f)), os.path.join(dirpath, f))

    def test_screen_uses_every_text(self):
        src = read(SCREEN)
        for k in spec_texts():
            self.assertTrue("R.string.ota_" + k in src, "AboutUpdateActivity does not use ota_" + k)
        keys = set(re.findall(r'"((?:status|error|button)_[a-z_]+)"', read(CORE_SCREEN)))
        # the unpacking line (user 2026-12-24) is in strings_update_finish.xml: test_update_finish checks its 10 texts
        self.assertIn("R.string.update_status_unpacking", src)
        self.assertIn("R.string.update_status_last_check", src)
        self.assertLessEqual(keys - {"status_unpacking", "status_last_check"}, set(spec_texts()), "the table names a key without an approved text")

    def test_help_answer_is_the_privacy_text(self):
        self.assertIn('<string name="about_help_a11">@string/ota_help</string>',
                      read(os.path.join(RES, "values", "strings_about.xml")))
        for folder in LOCALES:
            q = strings(os.path.join(RES, folder, "strings_about.xml")).get("about_help_q11")
            self.assertTrue(q, folder)
            if folder != "values":
                self.assertNotEqual(q, strings(os.path.join(RES, "values", "strings_about.xml"))["about_help_q11"])
                self.assertNotIn("about_help_a11", read(os.path.join(RES, folder, "strings_about.xml")))
        h = read(HELP)
        self.assertTrue("R.string.about_help_q11" in h and "R.string.about_help_a11" in h, "Help lists q11/a11")

    def test_help_a10_points_to_the_screen(self):
        # approved by the user 2026-12-17; the path uses each locale's own menu names, as the screens show them
        en = "Go to Settings > About > Software update to check for a new version and install it. You can also " \
             "install a version from a USB stick: start the projector while holding its power button."
        self.assertEqual(strings(os.path.join(RES, "values", "strings_about.xml"))["about_help_a10"], en)
        for folder in LOCALES:
            about = strings(os.path.join(RES, folder, "strings_about.xml"))
            names = {}
            for f in os.listdir(os.path.join(RES, folder)):
                if f.endswith(".xml"):
                    names.update(strings(os.path.join(RES, folder, f)))
            a10 = about["about_help_a10"]
            path = " > ".join((names["home_settings"], names["about_title"], names["ota_title"]))
            self.assertIn(path, a10, folder)
            self.assertRegex(a10, r"USB|U 盘", folder)
            self.assertNotRegex(a10, r"(?i)eshare|wps|project page|github", folder)

    def test_about_row_is_software_update(self):
        # user 2026-12-17: the About row that opens the screen reads like the screen's title (and Help a10's path)
        about = read(os.path.join(SRC, "AboutActivity.java"))
        labels = re.search(r"LABELS = \{(.*?)\};", about, re.S).group(1)
        screens = re.search(r"SCREENS = \{(.*?)\};", about, re.S).group(1)
        i = [x.strip() for x in screens.split(",")].index("AboutUpdateActivity.class")
        self.assertEqual([x.strip() for x in labels.split(",")][i], "R.string.ota_title")
        for top in (RES, SRC):
            for dirpath, _, files in os.walk(top):
                for f in files:
                    if f.endswith((".xml", ".java")):
                        self.assertFalse("about_row_update" in read(os.path.join(dirpath, f)), f)


class OtaRateLimitDay(unittest.TestCase):
    """A 403/429 outside a check (assets, release notes) records the rate-limit day only, not a check."""

    def test_set_rate_limited_writes_only_that_key(self):
        src = read(os.path.join(SRC, "OtaStore.java"))
        m = re.search(r"void setRateLimited\(long now\) \{(.*?)\n    \}", src, re.S)
        self.assertIsNotNone(m, "OtaStore.setRateLimited missing")
        self.assertEqual(re.findall(r"put\((\w+)", m.group(1)), ["KEY_RATE_LIMITED"])

    def test_only_real_checks_save_a_rate_limited_result(self):
        for name in ("OtaDownloadService.java", "AboutUpdateActivity.java"):
            src = read(os.path.join(SRC, name))
            self.assertNotRegex(src, r"save\(OtaCheck\.Result\.of\(OtaCheck\.Kind\.RATE_LIMITED", name)
            self.assertIn("setRateLimited(", src, name)


if __name__ == "__main__":
    unittest.main()
