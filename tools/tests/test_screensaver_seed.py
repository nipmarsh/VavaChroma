"""VAVA's three bundled screensaver pictures survive GFSettings' removal: shipped in /product/media/screensaver,
seeded once into /sdcard/ScreenSaver by chroma-probe.sh (seed_screensaver), never overwriting a user file."""
import os
import re
import subprocess
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "aosp", "device", "chroma")
PROBE = os.path.join(ROOT, "prebuilt", "chroma-probe.sh")
MK = os.path.join(ROOT, "chroma_tv_arm.mk")
PICS = ["screen_img_%s_n.png" % n for n in ("beach", "island", "rock")]


def body():
    m = re.search(r"^seed_screensaver\(\) \{\n(.*?)^\}\n", open(PROBE).read(), re.S | re.M)
    assert m, "seed_screensaver() not found"
    return m.group(0)


def run(existing=None, flag=False, folder=False, src=True, restorecon_fails=False, cp_fails_on=None, mkdir_fails=False):
    """Runs seed_screensaver with the paths moved under a temp dir and stub chown/chmod/restorecon/log."""
    with tempfile.TemporaryDirectory() as t:
        S, M, C = t + "/product/media/screensaver", t + "/data/media/0", t + "/data/chroma"
        os.makedirs(M)
        os.makedirs(C)
        if src:
            os.makedirs(S)
            for p in PICS:
                open(S + "/" + p, "w").write("vava " + p)
        if folder or existing:
            os.makedirs(M + "/ScreenSaver")
        for k, v in (existing or {}).items():
            open(M + "/ScreenSaver/" + k, "w").write(v)
        if flag:
            open(C + "/screensaver-seeded", "w").close()
        code = (body().replace("/product/media", t + "/product/media").replace("/data/media", t + "/data/media")
                .replace("/data/chroma", t + "/data/chroma"))
        stubs = (
            'chown() { echo "chown $*" >> %s/ops; }\n'
            'chmod() { echo "chmod $*" >> %s/ops; }\n'
            'restorecon() { echo "restorecon $*" >> %s/ops; return %d; }\n'
            'sync() { :; }\ntimeout() { shift; "$@"; }\n'
            'log() { echo "$*" >> %s/log; }\n' % (t, t, t, 1 if restorecon_fails else 0, t))
        if cp_fails_on:   # writes half of the file, then fails
            stubs += 'cp() { case "$2" in *%s) head -c 5 "$1" > "$2"; return 1;; esac; command cp "$@"; }\n' % cp_fails_on
        if mkdir_fails:
            stubs += 'mkdir() { case "$*" in *ScreenSaver*) return 1;; esac; command mkdir "$@"; }\n'
        script = stubs + code + "\nseed_screensaver; exit 0\n"
        r = subprocess.run([os.environ.get("TEST_SHELL", "sh"), "-c", script], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        D = M + "/ScreenSaver"
        files = {f: open(D + "/" + f).read() for f in sorted(os.listdir(D))} if os.path.isdir(D) else None
        log = open(t + "/log").read() if os.path.exists(t + "/log") else ""
        ops = open(t + "/ops").read().splitlines() if os.path.exists(t + "/ops") else []
        run.ops = [o.replace(t, "") for o in ops]
        return files, os.path.exists(C + "/screensaver-seeded"), log


class ScreensaverSeed(unittest.TestCase):
    def test_pictures_in_tree(self):
        d = os.path.join(ROOT, "prebuilt", "vava9", "screensaver")
        if not os.path.isdir(d):
            self.skipTest("prebuilt/vava9/screensaver missing: run tools/aosp/extract-vava.sh (prepare-vava.py) first")
        for p in PICS:
            f = os.path.join(d, p)
            self.assertTrue(os.path.isfile(f), f)
            self.assertEqual(open(f, "rb").read(8), b"\x89PNG\r\n\x1a\n")
            self.assertGreater(os.path.getsize(f), 1000000)

    def test_copy_rule_in_makefile(self):
        mk = open(MK).read()
        for p in PICS:
            self.assertIn("device/chroma/prebuilt/vava9/screensaver/%s:$(TARGET_COPY_OUT_PRODUCT)/media/screensaver/%s" % (p, p), mk)

    def test_boot_calls_seed_once(self):
        t = open(PROBE).read()
        booted = t[t.index("\nbooted)"):t.index("\ndown)")]
        self.assertEqual(booted.count("seed_screensaver"), 1)

    def test_fresh_install_creates_folder_and_copies_three(self):
        files, flag, log = run()
        self.assertEqual(sorted(files), sorted(PICS))
        self.assertTrue(flag)
        self.assertIn("3 picture(s) seeded", log)

    def test_never_overwrites_existing_file(self):
        files, flag, _ = run(existing={PICS[0]: "mine", "own.jpg": "x"})
        self.assertEqual(files[PICS[0]], "mine")
        self.assertEqual(files["own.jpg"], "x")
        self.assertEqual(sorted(files), sorted(PICS + ["own.jpg"]))
        self.assertTrue(flag)

    def test_once_only_deleted_picture_stays_deleted(self):
        files, flag, log = run(existing={"own.jpg": "x"}, flag=True)
        self.assertEqual(files, {"own.jpg": "x"})
        self.assertEqual(log, "")

    def test_no_source_does_nothing_and_no_flag(self):
        files, flag, log = run(src=False)
        self.assertIsNone(files)
        self.assertFalse(flag)

    def test_no_delete_of_user_files(self):
        self.assertNotRegex(body().replace('rm -f "$D/$b"', ""), r"\brm\b")


class Failures(unittest.TestCase):
    def test_owner_and_modes(self):
        run()
        ops = run.ops
        joined = "\n".join(ops)
        self.assertEqual(joined.count("chown media_rw:media_rw"), 4)   # folder + 3 files
        self.assertEqual(joined.count("chmod 770"), 1)
        self.assertEqual(joined.count("chmod 660"), 3)

    def test_restorecon_failure_does_not_fail_the_copy(self):
        files, flag, log = run(restorecon_fails=True)
        self.assertEqual(sorted(files), sorted(PICS))
        self.assertTrue(flag)
        self.assertNotIn("FAILED", log)

    def test_cp_failure_removes_only_the_partial_file_and_sets_no_flag(self):
        files, flag, log = run(existing={"own.jpg": "x", PICS[0]: "mine"}, cp_fails_on=PICS[1])
        self.assertFalse(flag)
        self.assertEqual(files["own.jpg"], "x")
        self.assertEqual(files[PICS[0]], "mine")
        self.assertNotIn(PICS[1], files)
        self.assertIn("FAILED", log)

    def test_cp_failure_never_touches_a_file_that_existed(self):
        files, flag, _ = run(existing={PICS[1]: "mine"}, cp_fails_on=PICS[1])   # existing: never even copied
        self.assertEqual(files[PICS[1]], "mine")
        self.assertTrue(flag)

    def test_mkdir_failure_sets_no_flag(self):
        files, flag, log = run(mkdir_fails=True)
        self.assertFalse(flag)
        self.assertIsNone(files)
        self.assertIn("cannot create", log)

    def test_restorecon_not_in_an_and_chain(self):
        for l in body().splitlines():
            if "restorecon" in l:
                self.assertIn("|| true", l)
                self.assertNotIn("&&", l)

    def test_flush_is_bounded(self):
        self.assertIn("timeout 20 sync", body())


class ExtractStep(unittest.TestCase):
    PREP = os.path.join(ROOT, "..", "..", "prepare-vava.py")

    def test_prepare_extracts_the_three_pictures(self):
        t = open(self.PREP).read()
        self.assertIn("assets/screen_saver/", t)
        self.assertRegex(t, r'extract_screensaver\(os\.path\.join\(OUT, "vava9", "GFSettings\.apk"\), os\.path\.join\(OUT, "vava9", "screensaver"\)\)')

    def test_extract_is_idempotent_and_exact(self):
        import importlib.util, zipfile
        spec = importlib.util.spec_from_file_location("prepare_vava", self.PREP)
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        with tempfile.TemporaryDirectory() as t:
            apk = t + "/g.apk"
            with zipfile.ZipFile(apk, "w") as z:
                for p in PICS:
                    z.writestr("assets/screen_saver/" + p, b"\x89PNG" + p.encode())
                z.writestr("assets/other.png", b"no")
            out = t + "/o/screensaver"
            self.assertEqual(m.extract_screensaver(apk, out), 3)
            self.assertEqual(m.extract_screensaver(apk, out), 3)
            self.assertEqual(sorted(os.listdir(out)), sorted(PICS))


if __name__ == "__main__":
    unittest.main()
