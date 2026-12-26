"""Prism's tiles for other home screens (Projectivy), moved from VavaMenu (removed): Help, All apps and the input cards
with the "HDMI connected" swap.

Pins: the LEANBACK_LAUNCHER aliases and their targets, labels, icons and banners (Prism vectors, all locales); the input
card pairs (plain enabled, connected disabled, meta-data input = VAVA's number); the receiver InputCardsReceiver and
its triggers (android.smc.action.HDMI_PLUGGED allowed by sysconfig, BOOT_COMPLETED, every Home press); the alias names
in core InputCards equal to the manifest's; Prism Home leaves its own package out.
Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools/tests/test_prism_tiles.py -v
"""
import os
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PRISM = os.path.join(ROOT, "tools", "aosp", "device", "chroma", "apps", "Prism")
SRC = os.path.join(PRISM, "src", "org", "prism", "projector")
CORE = os.path.join(PRISM, "core", "org", "prism", "projector", "core")
RES = os.path.join(PRISM, "res")
A = "{http://schemas.android.com/apk/res/android}"
LOCALES = ("values", "values-ar", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-pt",
           "values-zh-rCN", "values-zh-rTW")
LEANBACK = "android.intent.category.LEANBACK_LAUNCHER"
INPUTS = {"Hdmi1": 7, "Hdmi2": 6, "Hdmi3": 5, "Av": 2}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def manifest():
    return ET.parse(os.path.join(PRISM, "AndroidManifest.xml")).getroot()


def aliases():
    return {a.get(A + "name"): a for a in manifest().iter("activity-alias")}


def categories(el):
    return {c.get(A + "name") for c in el.iter("category")}


def strings(locale):
    names = {}
    d = os.path.join(RES, locale)
    for f in os.listdir(d):
        if f.endswith(".xml"):
            for s in ET.parse(os.path.join(d, f)).getroot().iter("string"):
                names[s.get("name")] = s
    return names


def ref(el, attr, kind):
    v = el.get(A + attr)
    m = re.fullmatch(r"@%s/(\w+)" % kind, v or "")
    return m.group(1) if m else None


def activities():
    return {a.get(A + "name"): a for a in manifest().iter("activity")}


class HelpAndAppsTiles(unittest.TestCase):
    """Own activities (empty subclasses), not aliases: an alias takes its target's task affinity, so the tile could open
    on top of a Prism settings / Prism Home task and Back would land there."""
    TILES = {".TileHelpActivity": ("AboutHelpActivity", "@string/home_help", "org.prism.projector.tile.help"),
             ".TileAppsActivity": ("HomeAllAppsActivity", "@string/home_all_apps", "org.prism.projector.tile.apps")}

    def test_subclasses(self):
        for name, (parent, _, _) in self.TILES.items():
            src = read(os.path.join(SRC, name[1:] + ".java"))
            self.assertIn("public class %s extends %s {" % (name[1:], parent), src)

    def test_own_task_affinity(self):
        acts = activities()
        seen = set()
        for name, (parent, _, affinity) in self.TILES.items():
            a = acts[name]
            self.assertEqual(a.get(A + "taskAffinity"), affinity, name)
            self.assertNotEqual(acts["." + parent].get(A + "taskAffinity"), affinity, name)
            seen.add(affinity)
        self.assertEqual(len(seen), 2)
        self.assertNotIn(".TileHelp", aliases())
        self.assertNotIn(".TileApps", aliases())

    def test_reuse_home_strings(self):
        acts = activities()
        for name, (_, label, _) in self.TILES.items():
            self.assertEqual(acts[name].get(A + "label"), label)

    def test_launcher_entries_enabled(self):
        acts = activities()
        for name in self.TILES:
            a = acts[name]
            self.assertEqual(a.get(A + "exported"), "true", name)
            self.assertIsNone(a.get(A + "enabled"), name)
            self.assertIn(LEANBACK, categories(a), name)
            self.assertIn("android.intent.action.MAIN", {x.get(A + "name") for x in a.iter("action")}, name)


class AliasOrder(unittest.TestCase):
    """Android 13 (ParsedActivityUtils.parseActivityAlias) finds an alias's target only among the activities parsed
    BEFORE it; otherwise the whole package fails to parse (aapt2 does not check this). Whole Prism manifest."""

    def test_every_alias_target_declared_earlier(self):
        app = manifest().find("application")
        seen = set()
        checked = 0
        for el in app:
            name = el.get(A + "name")
            if el.tag == "activity":
                seen.add(name)
            elif el.tag == "activity-alias":
                target = el.get(A + "targetActivity")
                self.assertIn(target, seen, "%s -> %s is not declared before the alias" % (name, target))
                checked += 1
        self.assertGreater(checked, 10)


class InputCardAliases(unittest.TestCase):
    def test_pairs(self):
        al = aliases()
        for key, number in INPUTS.items():
            plain, lit = al[".Tile" + key], al[".Tile" + key + "On"]
            self.assertIsNone(plain.get(A + "enabled"), key)                 # plain card enabled by default
            self.assertEqual(lit.get(A + "enabled"), "false", key)            # connected card off until a plug
            for a in (plain, lit):
                self.assertEqual(a.get(A + "targetActivity"), ".InputTileActivity", key)
                self.assertEqual(a.get(A + "exported"), "true", key)
                self.assertIn(LEANBACK, categories(a), key)
                meta = {m.get(A + "name"): m.get(A + "value") for m in a.iter("meta-data")}
                self.assertEqual(meta, {"input": str(number)}, key)
            low = key.lower()
            self.assertEqual(plain.get(A + "label"), "@string/tile_" + low)
            self.assertEqual(lit.get(A + "label"), "@string/tile_%s_on" % low)
            self.assertEqual(ref(plain, "banner", "drawable"), "tile_banner_" + low)
            self.assertEqual(ref(lit, "banner", "drawable"), "tile_banner_%s_on" % low)

    def test_trampoline_not_exported(self):
        act = [a for a in manifest().iter("activity") if a.get(A + "name") == ".InputTileActivity"]
        self.assertEqual(len(act), 1)
        self.assertEqual(act[0].get(A + "exported"), "false")
        self.assertEqual(act[0].get(A + "theme"), "@android:style/Theme.NoDisplay")
        src = read(os.path.join(SRC, "InputTileActivity.java"))
        self.assertIn('getInt("input", InputIds.NONE)', src)
        self.assertIn("InputSwitchSession", src)
        self.assertIn("finish();", src)

    def test_core_names_match_manifest(self):
        core = read(os.path.join(CORE, "InputCards.java"))
        al = aliases()
        for key, number in INPUTS.items():
            name = ".Tile" + key
            self.assertIn('return "%s";' % name, core)
            self.assertIn(name, al)
            self.assertIn(name + "On", al)
        self.assertIn('+ "On"', core)


class TileArt(unittest.TestCase):
    def test_drawables_are_prism_vectors(self):
        al = dict(aliases())
        al.update({n: a for n, a in activities().items() if n.startswith(".Tile")})
        names = [n for n in al if n.startswith(".Tile")]
        self.assertEqual(len(names), 10)
        for n in names:
            for attr in ("icon", "banner"):
                d = ref(al[n], attr, "drawable")
                self.assertIsNotNone(d, n + " " + attr)
                path = os.path.join(RES, "drawable", d + ".xml")
                self.assertTrue(os.path.isfile(path), path)
                root = ET.parse(path).getroot()
                self.assertEqual(root.tag, "vector", path)
                text = read(path)
                self.assertIn("#FF3D8BFF", text, path)                # Prism blue
                self.assertNotIn("@drawable/", text, path)            # no picture pulled in
            banner = read(os.path.join(RES, "drawable", ref(al[n], "banner", "drawable") + ".xml"))
            self.assertIn('android:viewportWidth="160" android:viewportHeight="90"', banner)
            self.assertIn("#FF0A0A0D", banner)                         # near-black tile as banner.xml
            self.assertEqual("#FF4CD97B" in banner, n.endswith("On"), n)  # green mark only on connected cards


class TileStrings(unittest.TestCase):
    def test_every_label_in_every_locale(self):
        base = strings("values")
        for key in INPUTS:
            low = key.lower()
            self.assertEqual(base["tile_" + low].get("translatable"), "false")
            for loc in LOCALES:
                s = strings(loc)
                self.assertIn("tile_%s_on" % low, s, loc)
                self.assertIn("home_help", s, loc)
                self.assertIn("home_all_apps", s, loc)

    def test_connected_word_is_network_connected(self):
        for loc in LOCALES:
            s = strings(loc)
            word = s["network_connected"].text
            if loc == "values-zh-rTW":      # Taiwan: a network is 連線, a plugged-in cable is 連接
                self.assertEqual(word, "已連線")
                word = "已連接"
            for key in INPUTS:
                name = "HDMI1 HDMI2 HDMI3 AV".split()[list(INPUTS).index(key)]
                self.assertEqual(s["tile_%s_on" % key.lower()].text, "%s · %s" % (name, word), loc)


class CardSwap(unittest.TestCase):
    def test_receiver(self):
        rec = [r for r in manifest().iter("receiver") if r.get(A + "name") == ".InputCardsReceiver"]
        self.assertEqual(len(rec), 1)
        self.assertEqual(rec[0].get(A + "exported"), "true")
        actions = {a.get(A + "name") for a in rec[0].iter("action")}
        self.assertEqual(actions, {"android.smc.action.HDMI_PLUGGED", "android.intent.action.BOOT_COMPLETED"})
        perms = {p.get(A + "name") for p in manifest().iter("uses-permission")}
        self.assertIn("android.permission.RECEIVE_BOOT_COMPLETED", perms)

    def test_implicit_broadcast_allowed(self):
        cfg = ET.parse(os.path.join(PRISM, "etc", "sysconfig-prism.xml")).getroot()
        self.assertEqual([e.get("action") for e in cfg.iter("allow-implicit-broadcast")],
                         ["android.smc.action.HDMI_PLUGGED"])
        bp = read(os.path.join(PRISM, "Android.bp"))
        self.assertIn('"sysconfig-prism.xml",', bp[bp.index("required: ["):])
        self.assertRegex(bp, r'name: "sysconfig-prism.xml",\s*src: "etc/sysconfig-prism.xml",\s*sub_dir: "sysconfig",')

    def test_receiver_code(self):
        src = read(os.path.join(SRC, "InputCardsReceiver.java"))
        self.assertIn("InputCards.ACTION_PLUGGED.equals(action)", src)
        self.assertIn("Intent.ACTION_BOOT_COMPLETED.equals(action)", src)
        self.assertIn("InputCards.cards(tif)", src)
        # any app can send HDMI_PLUGGED: its extras are never read, it only triggers a full TIF sync
        self.assertNotRegex(src, r"getStringExtra|getIntExtra|getExtras|EXTRA_")
        self.assertIn("MATCH_DISABLED_COMPONENTS", read(os.path.join(SRC, "InputTileActivity.java")))
        self.assertIn("PackageManager.DONT_KILL_APP", src)
        self.assertIn("goAsync()", src)
        self.assertNotIn("startActivity", src)     # a plug only swaps cards, never switches input (no auto-switch)
        core = read(os.path.join(CORE, "InputCards.java"))
        self.assertIn('ACTION_PLUGGED = "android.smc.action.HDMI_PLUGGED"', core)

    def test_home_press_syncs(self):
        fwd = read(os.path.join(SRC, "HomeForwarder.java"))
        body = fwd[fwd.index("static boolean forward(Context c) {"):]
        self.assertIn("InputCardsReceiver.syncLater(c);", body[:400])


class PrismHomeLeavesThemOut(unittest.TestCase):
    def test_own_package_excluded(self):
        apps = read(os.path.join(CORE, "HomeApps.java"))
        excluded = apps[apps.index("EXCLUDED"):apps.index(")));", apps.index("EXCLUDED"))]
        self.assertIn('"org.prism.projector"', excluded)


if __name__ == "__main__":
    unittest.main()
