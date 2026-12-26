"""OTA wiring in the image (Task 9): chroma-probe.sh's clean_oad (the OAD door) and boot token, chroma-ota.rc,
the image files in chroma_tv_arm.mk. The shell functions run with sh on a temp tree: the device paths (3rd_rw's
upgrade folder, MPOOL, /data/chroma) are pointed at temp files, log and sha256sum are stubs.
Run: python3 -m unittest tools/tests/test_ota_probe.py"""
import hashlib
import os
import re
import subprocess
import tempfile
import unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEV = os.path.join(REPO, "tools", "aosp", "device", "chroma")
PROBE = os.path.join(DEV, "prebuilt", "chroma-probe.sh")
RC = os.path.join(DEV, "prebuilt", "chroma-ota.rc")
MK = os.path.join(DEV, "chroma_tv_arm.mk")
UPG = "/data/vendor/3rd_rw/upgrade"
MPOOL = "/dev/block/platform/mstar_mci.0/by-name/MPOOL"
TEST_PUB = "ad61f49981d519ac04a07947da04bfe53a223345bc2b7841910607d0c2e42509"


def text(p):
    with open(p) as f:
        return f.read()


def function(name):
    m = re.search(r"^" + name + r"\(\) \{\n.*?^\}\n", text(PROBE), re.S | re.M)
    assert m, name + "() not found"
    return m.group(0)


def sh(t, body, debug, call):
    """Runs the probe functions in `body` with the device paths under temp dir t; returns the log lines."""
    for a, b in ((UPG, t + "/upgrade"), (MPOOL, t + "/MPOOL"), ("/data/chroma", t + "/chroma")):
        body = body.replace(a, b)
    script = """
DEBUG=%s
log() { echo "$*" >> %s/log; }
sha256sum() { shasum -a 256 "$@"; }
%s
%s
""" % (debug, t, body, call)
    r = subprocess.run(["sh", "-c", script], capture_output=True, text=True)
    assert r.returncode == 0, r.stderr
    p = os.path.join(t, "log")
    return text(p).splitlines() if os.path.exists(p) else []


def env_block(t, keys):
    """A fake MPOOL whose env block (64 KiB block 46, as clean_oad reads it) holds keys."""
    with open(os.path.join(t, "MPOOL"), "wb") as f:
        f.seek(46 * 65536)
        blk = b"\0\0\0\0" + b"\0".join(k.encode() for k in keys) + b"\0\0"
        f.write(blk + b"\0" * (65536 - len(blk)))


class CleanOad(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.mkdtemp()
        self.addCleanup(subprocess.run, ["rm", "-rf", self.t])
        os.makedirs(self.t + "/upgrade")
        os.makedirs(self.t + "/chroma/ota")

    def put(self, name, data):
        with open(os.path.join(self.t, "upgrade", name), "wb") as f:
            f.write(data)
        return hashlib.sha256(data).hexdigest()

    def allow(self, *hexes):
        with open(self.t + "/chroma/ota/oad-allow", "w") as f:
            f.write("".join("%s  %s\n" % (h, n) for n, h in enumerate(hexes)))

    def run_oad(self, armed, debug="0"):
        env_block(self.t, ["bootcmd=run chroma_check; x", "chroma_armed=%d" % (1 if armed else 0)])
        return sh(self.t, function("oad_allowed") + function("clean_oad"), debug, "clean_oad")

    def left(self):
        return sorted(os.listdir(self.t + "/upgrade"))

    def test_clean_oad_release_removes_unlisted(self):
        self.put("MTKUpgrade.bin", b"vava firmware")
        self.allow("0" * 64)
        log = self.run_oad(armed=True)
        self.assertEqual(self.left(), [])
        self.assertTrue(any("not in oad-allow" in l for l in log), log)

    def test_clean_oad_release_removes_without_allow_file(self):
        self.put("MTKUpgrade.bin", b"ours")
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_keeps_listed(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.allow("1" * 64, h)
        log = self.run_oad(armed=True)
        self.assertEqual(self.left(), ["MTKUpgrade.bin"])
        self.assertTrue(any("kept" in l for l in log), log)

    def test_clean_oad_release_unarmed_removes_listed(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.allow(h)
        self.run_oad(armed=False)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_extra_file_removes_all(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.put("MstarUpgrade.bin", b"vava")
        self.allow(h)
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_hidden_file_removes_all(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.put(".x", b"vava")
        self.allow(h)
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_listed_name_wrong_removed(self):
        h = self.put("MstarUpgrade.bin", b"our signed apply script")
        self.allow(h)
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_symlink_removed(self):
        target = os.path.join(self.t, "elsewhere")
        with open(target, "wb") as f:
            f.write(b"x")
        os.symlink(target, os.path.join(self.t, "upgrade", "MTKUpgrade.bin"))
        self.allow(hashlib.sha256(b"x").hexdigest())
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_release_partial_hash_line_removed(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.allow(h[:63])
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def test_clean_oad_debug_keeps_when_armed(self):
        self.put("MTKUpgrade.bin", b"restore script from the Mac")
        self.put("other", b"y")
        self.run_oad(armed=True, debug="1")
        self.assertEqual(self.left(), ["MTKUpgrade.bin", "other"])

    def test_clean_oad_dotdot_name_counts_and_is_removed(self):
        h = self.put("MTKUpgrade.bin", b"our signed apply script")
        self.put("..x", b"vava")
        self.allow(h)
        self.run_oad(armed=True)
        self.assertEqual(self.left(), [])

    def run_restore(self, restore):
        env_block(self.t, ["bootcmd=run chroma_check; x", "chroma_armed=0", "chroma_restore=" + restore])
        return sh(self.t, function("oad_allowed") + function("clean_oad"), "0", "clean_oad")

    def test_clean_oad_unfinished_rollback_keeps_listed(self):
        # re-review Important 1: MBOOT must be able to run the rollback script again (chroma_armed is 0 by then)
        for step in ("start", "boot", "system"):
            with self.subTest(step=step):
                h = self.put("MTKUpgrade.bin", b"our rollback script")
                self.allow("1" * 64, h)
                self.run_restore("ota-rb-" + step)
                self.assertEqual(self.left(), ["MTKUpgrade.bin"])

    def test_clean_oad_unfinished_rollback_removes_unlisted(self):
        self.put("MTKUpgrade.bin", b"vava firmware")
        self.allow("1" * 64)
        self.run_restore("ota-rb-boot")
        self.assertEqual(self.left(), [])

    def test_clean_oad_finished_rollback_removes_listed(self):
        for restore in ("ota-rb-done", "done-20261217", "start-20261217"):
            with self.subTest(restore=restore):
                h = self.put("MTKUpgrade.bin", b"our rollback script")
                self.allow(h)
                self.run_restore(restore)
                self.assertEqual(self.left(), [])

    def test_clean_oad_debug_unarmed_removes(self):
        self.put("MTKUpgrade.bin", b"z")
        self.run_oad(armed=False, debug="1")
        self.assertEqual(self.left(), [])


class BootToken(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.mkdtemp()
        self.addCleanup(subprocess.run, ["rm", "-rf", self.t])
        self.c = self.t + "/chroma"

    def run_token(self, cid="chroma_cid=63", debug="0"):
        env_block(self.t, [cid, "chroma_armed=0"])
        return sh(self.t, function("boot_token"), debug, "boot_token")

    def token(self):
        p = self.c + "/bootok"
        return open(p, "rb").read() if os.path.exists(p) else None

    def test_bootok_created_when_missing(self):
        self.run_token()
        self.assertEqual(self.token(), b"c")
        self.assertEqual(os.stat(self.c + "/bootok").st_mode & 0o777, 0o600)

    def test_bootok_existing_made_0600(self):
        os.makedirs(self.c)
        with open(self.c + "/bootok", "wb") as f:
            f.write(b"a")
        os.chmod(self.c + "/bootok", 0o666)
        self.run_token("chroma_cid=61")
        self.assertEqual(os.stat(self.c + "/bootok").st_mode & 0o777, 0o600)

    def test_bootok_overwritten_byte0(self):
        os.makedirs(self.c)
        with open(self.c + "/bootok", "wb") as f:
            f.write(b"aXYZ")
        self.run_token("chroma_cid=65")
        self.assertEqual(self.token(), b"eXYZ")

    def test_no_cid_no_file(self):
        self.run_token("chroma_x=1")
        self.assertIsNone(self.token())

    def test_bootok_hold_only_on_debuggable(self):
        os.makedirs(self.c)
        for n, d in (("bootok", b"a"), ("bootok.hold", b"")):
            with open(os.path.join(self.c, n), "wb") as f:
                f.write(d)
        log = self.run_token("chroma_cid=62", debug="1")
        self.assertEqual(self.token(), b"a")
        self.assertIn("boot token held back", log)
        self.run_token("chroma_cid=62", debug="0")
        self.assertEqual(self.token(), b"b")

    def test_hold_on_debuggable_also_blocks_creation(self):
        os.makedirs(self.c)
        open(self.c + "/bootok.hold", "w").close()
        self.run_token(debug="1")
        self.assertIsNone(self.token())

    def test_booted_order(self):
        s = text(PROBE)
        arm = s[s.index("\nbooted)"):s.index("\ndown)")]
        i_oad, i_tok, i_ota = arm.index("\n    clean_oad\n"), arm.index("|| boot_token\n"), arm.index("ota_booted")
        self.assertLess(i_oad, i_tok)
        self.assertLess(i_tok, i_ota)
        self.assertNotIn("bootok", arm)    # only through boot_token

    def test_helper_is_last_action_of_booted(self):
        s = text(PROBE)
        arm = s[s.index("\nbooted)\n") + 9:s.index("\ndown)")]
        code = [l for l in arm.splitlines() if l.strip() and not l.lstrip().startswith("#")]
        self.assertEqual(code[-1].strip(), ";;")
        self.assertEqual(code[-2].strip(), 'log "booted"')
        self.assertEqual(code[-3].strip(), 'if [ "$PROOF" ]; then update_proof & else ota_booted; fi')
        self.assertEqual(code[-4].strip(), "seed_screensaver")
        for f in ("prism_setup", "vava_apps_boot", "seed_screensaver", "appops set org.prism.projector",
                  "appops set cn.zeasn"):
            self.assertLess(arm.index(f), arm.index("ota_booted"), f)


class UpdateProof(unittest.TestCase):
    """A new release's start counts only once Prism stays up (2.0.8's black screen)."""
    def setUp(self):
        self.t = tempfile.mkdtemp()
        self.addCleanup(subprocess.run, ["rm", "-rf", self.t])
        os.makedirs(self.t + "/chroma/ota")

    def new(self, pending, armed="1", serial="16"):
        if pending is not None:
            with open(self.t + "/chroma/ota/pending", "w") as f:
                f.write(pending)
        env_block(self.t, ["chroma_armed=" + armed])
        if os.path.exists(self.t + "/log"):
            os.remove(self.t + "/log")
        body = "getprop() { echo %s; }\n" % serial + function("update_new")
        return "NEW" in sh(self.t, body, "0", "if update_new; then log NEW; else log NO; fi")

    def proof(self, pids, fans="700", temps=9):
        """pids: what pidof says at each look, the last one from then on"""
        with open(self.t + "/pids", "w") as f:
            f.write("\n".join(pids) + "\n")
        body = ("sleep() { :; }\nsync() { :; }\nreboot() { log REBOOT; }\nboot_token() { log TOKEN; }\n"
                "ota_booted() { log RESULT; }\n"
                "logcat() { i=0; while [ $i -lt %d ]; do echo 'AT+Temperature#NtcCw1:63'; i=$((i + 1)); done; }\n"
                "pidof() { [ $1 = com.smc.common ] && { echo %s; return; }\n"
                "head -n 1 T/pids; [ $(wc -l < T/pids) -gt 1 ] && sed 1d T/pids > T/p2 && mv T/p2 T/pids; }\n"
                % (temps, fans)).replace("T/p", self.t + "/p") + function("release_steady") + function("update_proof")
        return sh(self.t, body, "0", "update_proof")

    def test_only_a_pending_install_of_the_running_release(self):
        self.assertTrue(self.new("16 2.1.0 0\n"))
        self.assertFalse(self.new("16 2.1.0 0\n", serial="15"))    # the old version is back: its result at once

    def test_normal_start_waits_for_nothing(self):
        self.assertFalse(self.new(None))

    def test_not_armed_never_restarts(self):
        self.assertFalse(self.new("16 2.1.0 0\n", armed="0"))

    def test_prism_up_counts(self):
        log = self.proof(["", "", "500"])
        self.assertIn("TOKEN", log); self.assertIn("RESULT", log); self.assertNotIn("REBOOT", log)

    def test_one_crash_then_up_counts(self):
        self.assertIn("TOKEN", self.proof(["500", "500", "", "612"]))

    def test_prism_missing_restarts(self):
        log = self.proof([""])
        self.assertIn("REBOOT", log); self.assertNotIn("TOKEN", log); self.assertNotIn("RESULT", log)

    def test_no_fan_service_restarts(self):
        log = self.proof(["500"], fans="")
        self.assertIn("REBOOT", log); self.assertNotIn("TOKEN", log)

    def test_no_temperatures_restarts(self):
        log = self.proof(["500"], temps=0)
        self.assertIn("REBOOT", log); self.assertNotIn("TOKEN", log)

    def test_prism_crash_loop_restarts(self):
        log = self.proof([str(500 + i) for i in range(80)])
        self.assertIn("REBOOT", log); self.assertNotIn("TOKEN", log)


class RcAndImage(unittest.TestCase):
    def blocks(self):
        out, cur = [], None
        for ln in text(RC).splitlines():
            if not ln.strip() or ln.lstrip().startswith("#"):
                continue
            if not ln[0].isspace():
                cur = [ln.strip(), []]
                out.append(cur)
            else:
                cur[1].append(ln.strip())
        return out

    def test_rc_services_disabled_oneshot(self):
        svc = {h.split()[1]: (h, b) for h, b in self.blocks() if h.startswith("service ")}
        self.assertEqual(sorted(svc), ["chroma-ota-apply", "chroma-ota-clear", "chroma-ota-erase", "chroma-ota-stage"])
        for c in ("stage", "apply", "clear", "erase"):
            h, b = svc["chroma-ota-" + c]
            self.assertEqual(h, "service chroma-ota-%s /system/bin/chroma-ota %s" % (c, c))
            self.assertEqual(sorted(b), sorted(["user root", "group root", "seclabel u:r:shell:s0", "disabled", "oneshot"]))

    def test_rc_triggers(self):
        trig = [[h, b] for h, b in self.blocks() if h.startswith("on property:")]
        self.assertEqual(sorted(trig), sorted([["on property:sys.chroma.ota=%s" % c, ["start chroma-ota-" + c]]
                                               for c in ("stage", "apply", "clear", "erase")]))

    def test_rc_folders_for_prism(self):
        pfd = [b for h, b in self.blocks() if h == "on post-fs-data"]
        self.assertEqual(pfd, [["mkdir /data/chroma 0711 root root encryption=None",
                                "mkdir /data/chroma/ota 0711 root root encryption=None",
                                # its own label, also on a folder made before the label existed (OTA fix 2026-12-18)
                                "restorecon_recursive /data/chroma/ota"]])
        # sorted before chroma-probe.rc, whose post-fs-data exec runs lock_chroma_dir
        self.assertLess("chroma-ota.rc", "chroma-probe.rc")

    def test_mk_copies_ota_files(self):
        mk = text(MK)
        self.assertRegex(mk, r"(?m)^PRODUCT_PACKAGES \+= chroma-ota$")
        self.assertNotIn("prebuilt/chroma-ota:", mk)   # an ELF in PRODUCT_COPY_FILES fails the build
        bp = text(os.path.join(DEV, "Android.bp"))
        # one module; 13 takes the default (prebuilt/chroma-ota), 16 the a16 build (tools/tests/test_ota_helper_select.py)
        self.assertRegex(bp, r'chroma_ota_prebuilt_binary \{\n    name: "chroma-ota",\n[^}]*conditions_default: \{\n'
                             r'\s*srcs: \["prebuilt/chroma-ota"\],')
        for src, dst in (("chroma-ota.rc", "etc/init/chroma-ota.rc"),
                         ("ota-pub.bin", "etc/chroma/ota-pub.bin"), ("ota-rollback.bin", "etc/chroma/ota-rollback.bin")):
            self.assertIn("device/chroma/prebuilt/%s:$(TARGET_COPY_OUT_SYSTEM)/%s" % (src, dst), mk)

    def test_mk_reads_ota_version(self):
        mk = text(MK)
        self.assertIn("CHROMA_OTA_VERSION_FILE := device/chroma/ota-version$(if $(filter 16,$(CHROMA_ANDROID)),-16).txt", mk)
        self.assertIn("$(file <$(CHROMA_OTA_VERSION_FILE))", mk)
        self.assertIn("PRODUCT_SYSTEM_PROPERTIES += ro.chroma.version=$(CHROMA_VERSION)", mk)
        self.assertIn("PRODUCT_SYSTEM_PROPERTIES += ro.chroma.ota.serial=$(CHROMA_OTA_SERIAL)", mk)
        self.assertIn("CHROMA_VERSION := $(word 1,$(CHROMA_OTA_VERSION_LINE))", mk)
        self.assertIn("CHROMA_OTA_SERIAL := $(word 2,$(CHROMA_OTA_VERSION_LINE))", mk)
        serial = {}
        for f in ("ota-version.txt", "ota-version-16.txt"):
            self.assertRegex(text(os.path.join(DEV, f)), r"^\d+\.\d+\.\d+ [1-9]\d*\n?$")
            serial[f] = int(text(os.path.join(DEV, f)).split()[1])
        self.assertGreater(serial["ota-version-16.txt"], serial["ota-version.txt"], "13 takes 16 only with a higher serial")

    def test_pub_key_is_32_bytes_and_marked_test(self):
        with open(os.path.join(DEV, "prebuilt", "ota-pub.bin"), "rb") as f:
            k = f.read()
        self.assertEqual(len(k), 32)
        if k.hex() == TEST_PUB:
            self.assertIn("THROWAWAY TEST KEY", text(MK))

    def test_rollback_copy_identical(self):
        with open(os.path.join(REPO, "tools", "ota", "ota-rollback.bin"), "rb") as a, \
                open(os.path.join(DEV, "prebuilt", "ota-rollback.bin"), "rb") as b:
            self.assertEqual(a.read(), b.read())


if __name__ == "__main__":
    unittest.main()


class LockChromaDir(unittest.TestCase):
    """/data/chroma is 0711 for Prism: everything in it except ota/ is root-only again before any app starts."""

    def test_children_locked_ota_left(self):
        with tempfile.TemporaryDirectory() as t:
            c = t + "/chroma"
            for d in ("ota", "a9data/data/com.x", "other-20261217", "probe", "a16log", "restore", ".hidden", "..odd"):
                os.makedirs(os.path.join(c, d))
                os.chmod(os.path.join(c, d), 0o755)
            os.chmod(c + "/ota", 0o711)
            os.chmod(c + "/a9data/data/com.x", 0o751)
            for n in ("services.jar", "screensaver-seeded"):
                with open(os.path.join(c, n), "w") as f:
                    f.write("x")
                os.chmod(os.path.join(c, n), 0o666)
            os.symlink(t + "/elsewhere", c + "/link")
            body = function("lock_chroma_dir").replace("chown root:root \"$e\" && ", "")   # not root here
            sh(t, body, "0", "lock_chroma_dir")
            mode = lambda p: os.stat(os.path.join(c, p)).st_mode & 0o777
            self.assertEqual(mode("ota"), 0o711)
            for d in ("a9data", "other-20261217", "probe", "a16log", "restore", ".hidden", "..odd"):
                self.assertEqual(mode(d), 0o700, d)
            self.assertEqual(mode("a9data/data/com.x"), 0o751)   # only the top level: inside is unreachable now
            self.assertEqual(mode("services.jar"), 0o644)
            self.assertEqual(mode("screensaver-seeded"), 0o644)

    def test_runs_first_in_early_for_every_build(self):
        s = text(PROBE)
        arm = s[s.index("\nearly)\n"):s.index("\nbooted)")]
        code = [l.strip() for l in arm.splitlines()[2:] if l.strip() and not l.lstrip().startswith("#")]
        self.assertEqual(code[0], "lock_chroma_dir")
        self.assertEqual(code[1], "erase_leftover")      # a leftover erase request is settled on every build
        self.assertEqual(code[2], '[ "$DEBUG" = 1 ] || exit 0')
        self.assertIn("chown root:root \"$e\" && chmod 0700 \"$e\"", function("lock_chroma_dir"))

    def test_hook_makes_other_root_only(self):
        hook = text(os.path.join(REPO, "root", "chroma-hook.sh"))
        self.assertIn('o="$D/other-$(date +%Y%m%d%H%M%S)"; mkdir -p "$o"; chmod 700 "$o"', hook)
