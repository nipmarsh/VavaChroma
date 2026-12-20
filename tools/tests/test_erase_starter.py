"""Tests of the starter's erase step (tools/bootlog/erase.c) and its template (tools/make-erase-template.py).

erase.c is built for the host with -DHOST_TEST: a fake root per test ($CHROMA_ERASE_ROOT) with cache/, the
sysfs uevent files, proc/, the template under newroot/system/etc/chroma and userdata as the file dev/mmcblk0p29
(a 64 MiB ext4 by default). Discard modes, a fake slow clock and power cuts (kill points) come from env
variables. The checks: the file system after the wipe is the template's exactly (e2fsck clean, only
lost+found), the owner's bytes are gone, the cache is cleaned, refusals change nothing, every power cut ends
in a finished wipe at the next start, a half-erased userdata is never handed over (exit 75 = restart back on, 76 =
standby restart: attempt cap, uncountable restart, or a cache that cannot be read over an unmountable userdata), no
failure restarts forever (device 2026-12-19), and test builds keep erase.kmsg (the fake kernel log is dev/kmsg).

Needs cc and e2fsprogs (macOS: brew install e2fsprogs); skipped without them. No device access.
"""
import hashlib, os, shutil, stat, struct, subprocess, tempfile, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BOOTLOG = os.path.join(REPO, "tools", "bootlog")
GEN = os.path.join(REPO, "tools", "make-erase-template.py")
E2 = [None, "/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin", "/sbin", "/usr/sbin"]
SIZE = 64 << 20
NONCE = "0123456789abcdef0123456789abcdef"
SECRET = b"OWNER-SECRET-PHOTO-"
BOOT_ID = "5c1d0d3e-8b39-4f0e-9a51-6f1e7c0a1b2c\n"
C_ENV = dict(os.environ, LC_ALL="C", LANG="C", LANGUAGE="C")


def e2(name):
    for d in E2:
        p = shutil.which(name) if d is None else os.path.join(d, name)
        if p and os.path.isfile(p):
            return p
    return None


HAVE = shutil.which("cc") and e2("mke2fs") and e2("e2fsck") and e2("debugfs") and e2("dumpe2fs")


@unittest.skipUnless(HAVE, "needs cc and e2fsprogs")
class EraseStep(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp(prefix="chroma-erase-")
        cls.bin = os.path.join(cls.tmp, "erase-host")
        # -DERASE_SECURE: secure discard first (the projector build starts with plain discard until secure trim is
        # measured; test_default_build_uses_plain_discard covers that build)
        subprocess.run(["cc", "-DHOST_TEST", "-DERASE_SECURE", "-O1", "-Wall", "-o", cls.bin,
                        os.path.join(BOOTLOG, "erase.c"), os.path.join(REPO, "tools", "ota", "tweetnacl.c")],
                       check=True, capture_output=True)
        cls.empty = os.path.join(cls.tmp, "empty.img")
        with open(cls.empty, "wb") as f:
            f.truncate(SIZE)
        # the USB install's empty userdata is mke2fs'd the same way (Android 9 features, no metadata_csum here
        # so older e2fsprogs read it too)
        subprocess.run([e2("mke2fs"), "-q", "-F", "-t", "ext4", "-b", "4096", "-O", "^metadata_csum,^orphan_file",
                        "-E", "nodiscard", cls.empty], check=True, env=C_ENV)
        cls.tpl = os.path.join(cls.tmp, "userdata-empty.tpl")
        subprocess.run(["python3", GEN, cls.empty, cls.tpl], check=True, capture_output=True)
        with open(cls.empty, "rb") as f:
            cls.empty_sha = hashlib.sha256(f.read()).hexdigest()

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    # ---------------------------------------------------------------- fake root

    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="root-", dir=self.tmp)
        r = self.root
        for d in ["cache", "dev", "proc/sys/kernel/random", "sys/class/block/mmcblk0p29",
                  "sys/class/block/mmcblk0p24", "newroot/system/etc/chroma"]:
            os.makedirs(os.path.join(r, d))
        self.put("sys/class/block/mmcblk0p29/uevent", "MAJOR=179\nMINOR=29\nDEVNAME=mmcblk0p29\nDEVTYPE=partition\n"
                 "PARTN=29\nPARTNAME=userdata\n")
        self.put("sys/class/block/mmcblk0p24/uevent", "MAJOR=179\nMINOR=24\nDEVNAME=mmcblk0p24\nDEVTYPE=partition\n"
                 "PARTN=24\nPARTNAME=cache\n")
        # sysfs reports st_size 4096 for every file: pad both to that size (the projector refused them, 2026-12-18)
        for u in ("sys/class/block/mmcblk0p29/uevent", "sys/class/block/mmcblk0p24/uevent"):
            with open(self.p(u), "r+") as f:
                t = f.read()
                f.seek(0)
                f.write(t + "\n" * (4096 - len(t)))
        self.put("proc/sys/kernel/random/boot_id", BOOT_ID)
        self.put("proc/mounts", "rootfs / rootfs rw 0 0\n/dev/mmcblk0p23 /newroot ext4 ro 0 0\n"
                 "/dev/mmcblk0p24 /cache ext4 rw 0 0\n")
        shutil.copy(self.tpl, self.p("newroot/system/etc/chroma/userdata-empty.tpl"))
        self.owner_data()

    def p(self, rel):
        return os.path.join(self.root, rel)

    def put(self, rel, text, mode=None):
        path = self.p(rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as f:
            f.write(text)
        if mode is not None:
            os.chmod(path, mode)

    def get(self, rel):
        try:
            with open(self.p(rel)) as f:
                return f.read()
        except FileNotFoundError:
            return None

    def owner_data(self):
        """userdata full of the owner's bytes (no zero anywhere), as a used /data would be"""
        block = (SECRET * (4096 // len(SECRET) + 1))[:4096]
        with open(self.p("dev/mmcblk0p29"), "wb") as f:
            for _ in range(SIZE // 4096):
                f.write(block)

    def request(self, mode="real", nonce=NONCE, text=None, perm=0o600):
        os.makedirs(self.p("cache/chroma"), mode=0o700, exist_ok=True)
        self.put("cache/chroma/erase.req", text if text is not None else "chroma-erase 1 %s %s\n" % (mode, nonce),
                 perm)

    def run_step(self, rc=0, **env):
        e = dict(os.environ, CHROMA_ERASE_ROOT=self.root)
        e.update({k: str(v) for k, v in env.items()})
        r = subprocess.run([self.bin], env=e, capture_output=True, text=True, timeout=120)
        self.assertEqual(r.returncode, rc, r.stderr)
        return r.stderr

    def dev_sha(self):
        with open(self.p("dev/mmcblk0p29"), "rb") as f:
            return hashlib.sha256(f.read()).hexdigest()

    def dev_has_secret(self):
        with open(self.p("dev/mmcblk0p29"), "rb") as f:
            while True:
                b = f.read(1 << 20)
                if not b:
                    return False
                if SECRET[:12] in b:
                    return True

    def assert_fresh_fs(self, method=None):
        dev = self.p("dev/mmcblk0p29")
        r = subprocess.run([e2("e2fsck"), "-fn", dev], capture_output=True, text=True, env=C_ENV)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        r = subprocess.run([e2("debugfs"), "-R", "ls -p /", dev], capture_output=True, text=True, env=C_ENV)
        names = sorted(l.split("/")[5] for l in r.stdout.splitlines() if l.count("/") >= 6)
        self.assertEqual(names, [".", "..", "lost+found"])
        if method != "-":       # "-": discard failed part-way; free blocks may keep old bytes (no restart loop)
            self.assertFalse(self.dev_has_secret(), "owner bytes left on userdata")

    def assert_done(self, attempts, method):
        res = self.get("cache/chroma/erase.result")
        self.assertIsNotNone(res)
        w = res.split()
        self.assertEqual((w[0], w[1], w[3]), ("done", str(attempts), method), res)
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.state"))
        self.assert_fresh_fs(method)

    def assert_untouched(self):
        self.assertTrue(self.dev_has_secret())
        with open(self.p("dev/mmcblk0p29"), "rb") as f:
            self.assertNotIn(b"\x53\xef", f.read(2048)[1080:1082])

    def assert_refused(self, why):
        self.assertEqual(self.get("cache/chroma/erase.result"), "refused %s\n" % why)
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assertIsNotNone(self.get("cache/chroma/erase.failed"))
        self.assertIsNone(self.get("cache/chroma/erase.state"))
        self.assert_untouched()

    # ---------------------------------------------------------------- normal starts

    def test_no_request_marks_support_only(self):
        before = self.dev_sha()
        self.run_step()
        self.assertEqual(self.get("cache/chroma/erase.support"), BOOT_ID)
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma")).st_mode), 0o700)
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))), ["erase.support"])
        self.assertEqual(self.dev_sha(), before)

    def test_support_follows_boot_id(self):
        self.run_step()
        self.put("proc/sys/kernel/random/boot_id", "other\n")
        self.run_step()
        self.assertEqual(self.get("cache/chroma/erase.support"), "other\n")

    def test_cache_not_named_cache_skips_everything(self):
        self.put("sys/class/block/mmcblk0p24/uevent", "PARTNAME=tvconfig\n")
        self.request()
        before = self.dev_sha()
        self.run_step()
        self.assertEqual(self.dev_sha(), before)
        self.assertIsNotNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.support"))

    # ---------------------------------------------------------------- cache not usable (review I5)

    def ext4_magic(self):
        """the host model of "userdata mounts": an ext4 superblock magic (the owner's /data is a real ext4)"""
        with open(self.p("dev/mmcblk0p29"), "r+b") as f:
            f.seek(1080)
            f.write(b"\x53\xef")

    def test_cache_unmountable_userdata_mounts_hands_over(self):
        # cache broken, userdata a mountable ext4: the owner's data (or a finished erase): Android starts
        self.ext4_magic()
        shutil.rmtree(self.p("cache"))
        before = self.dev_sha()
        out = self.run_step()
        self.assertIn("cache not mounted", out)
        self.assertIn("userdata mounts", out)
        self.assertEqual(self.dev_sha(), before)

    def test_cache_unmountable_userdata_not_mountable_goes_to_standby(self):
        # review I5: a wipe cut halfway (its state on a cache that no longer mounts) must never reach Android's
        # init (VAVA's recovery with --wipe_data): a standby restart, no ON loop, nothing written
        self.misc_part()
        shutil.rmtree(self.p("cache"))
        before = self.dev_sha()
        out = self.run_step(rc=76)
        self.assertIn("not handed over", out)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))
        self.assertEqual(self.dev_sha(), before)

    def test_cut_mid_discard_then_cache_lost_goes_to_standby(self):
        self.misc_part()
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="mid_discard", CHROMA_ERASE_CHUNK=16 << 20)
        shutil.rmtree(self.p("cache"))
        out = self.run_step(rc=76)
        self.assertIn("not handed over", out)

    def test_cache_dir_unusable_userdata_not_mountable_goes_to_standby(self):
        os.makedirs(self.p("cache"), exist_ok=True)
        os.chmod(self.p("cache"), 0o500)            # /cache/chroma cannot be made
        try:
            out = self.run_step(rc=76)
        finally:
            os.chmod(self.p("cache"), 0o700)
        self.assertIn("/cache/chroma not usable", out)
        self.assertIn("not handed over", out)

    def test_cache_unmountable_userdata_not_ours_hands_over(self):
        # userdata not named userdata: not this layout, the erase never touches it: Android starts as before
        self.put("sys/class/block/mmcblk0p29/uevent", "PARTNAME=tvcertificate\n")
        shutil.rmtree(self.p("cache"))
        self.run_step()

    # ---------------------------------------------------------------- erase.kmsg (test builds)

    def test_test_build_saves_kmsg_after_a_successful_wipe(self):
        # device 2026-12-19 (boot-log6): a good wipe left no erase.kmsg, it was saved only before restarts
        self.request()
        self.run_step()
        self.assert_done(1, "secdiscard")
        k = self.get("cache/chroma/erase.kmsg")
        self.assertIsNotNone(k)
        self.assertIn("chroma-erase: erase done: done 1", k)
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/erase.kmsg")).st_mode), 0o600)

    def test_test_build_saves_kmsg_after_dry_run_and_refusal(self):
        self.request("dry")
        self.run_step()
        self.assertIn("dry ok", self.get("cache/chroma/erase.kmsg"))
        self.request(perm=0o644)
        self.run_step()
        k = self.get("cache/chroma/erase.kmsg")
        self.assertIn("erase refused: request", k)
        self.assertNotIn("dry ok", k)              # this start's log only

    def test_test_build_saves_kmsg_before_a_restart(self):
        self.request()
        self.run_step(rc=75, CHROMA_ERASE_WRITE_FAIL="always")
        self.assertIn("restarting the projector", self.get("cache/chroma/erase.kmsg"))

    def test_no_request_writes_no_kmsg(self):
        self.run_step()
        self.assertIsNone(self.get("cache/chroma/erase.kmsg"))

    def test_release_build_saves_no_kmsg(self):
        b = os.path.join(self.tmp, "erase-host-nolog")
        if not os.path.exists(b):
            subprocess.run(["cc", "-DHOST_TEST", "-DNO_LOG", "-O1", "-Wall", "-o", b, os.path.join(BOOTLOG, "erase.c"),
                            os.path.join(REPO, "tools", "ota", "tweetnacl.c")], check=True, capture_output=True)
        self.request()
        old, type(self).bin = type(self).bin, b
        try:
            self.run_step()
        finally:
            type(self).bin = old
        self.assert_done(1, "discard")
        self.assertIsNone(self.get("cache/chroma/erase.kmsg"))

    # ---------------------------------------------------------------- real erase

    def test_erase_secure_discard_gives_the_template_exactly(self):
        self.request()
        self.run_step()
        self.assert_done(1, "secdiscard")
        self.assertEqual(self.dev_sha(), self.empty_sha)
        self.assertEqual(self.get("userdata-done"), NONCE + "\n")

    def test_erase_plain_discard(self):
        self.request()
        self.run_step(CHROMA_ERASE_DISCARD="plain", CHROMA_ERASE_CHUNK=16 << 20)
        self.assert_done(1, "discard")
        self.assertEqual(self.dev_sha(), self.empty_sha)

    def test_slow_secure_discard_falls_back(self):
        self.request()
        out = self.run_step(CHROMA_ERASE_DISCARD="slow", CHROMA_ERASE_CHUNK=16 << 20)
        self.assertIn("plain discard for the rest", out)
        self.assert_done(1, "discard")

    def test_discard_that_does_not_zero_still_gives_a_clean_fs(self):
        # free blocks keep the discard's garbage, but every block the file system uses is zeroed or written
        self.request()
        self.run_step(CHROMA_ERASE_DISCARD="garbage")
        self.assert_done(1, "secdiscard")

    def test_no_discard_refused_nothing_changed(self):
        self.request()
        self.run_step(CHROMA_ERASE_DISCARD="none")
        self.assert_refused("no-discard")

    def test_discard_error_later_goes_on_without_discard(self):
        # review 2026-12-18: a discard error after the point of no return restarted at every start (a loop
        # needing a USB reinstall); now the rest is left undiscarded and the zero-out + template still give the fs
        self.request()
        out = self.run_step(CHROMA_ERASE_DISCARD="fail-later", CHROMA_ERASE_CHUNK=16 << 20)
        self.assertIn("the rest is not discarded", out)
        self.assert_done(1, "-")       # result word "-": not discarded

    def test_secure_discard_error_falls_back_to_plain(self):
        self.request()
        out = self.run_step(CHROMA_ERASE_DISCARD="sec-eio", CHROMA_ERASE_CHUNK=16 << 20)
        self.assertIn("plain discard from here", out)
        self.assert_done(1, "discard")
        self.assertEqual(self.dev_sha(), self.empty_sha)

    def test_no_discard_on_a_later_attempt_wipes_without_it(self):
        # power cut right after the state was written, then the eMMC refuses discard: no refusal (userdata may be
        # half erased) and no restart loop
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="after_state")
        self.run_step(CHROMA_ERASE_DISCARD="none")
        self.assert_done(2, "-")

    def test_default_build_uses_plain_discard(self):
        b = os.path.join(self.tmp, "erase-host-plain")
        if not os.path.exists(b):
            subprocess.run(["cc", "-DHOST_TEST", "-O1", "-Wall", "-o", b, os.path.join(BOOTLOG, "erase.c"),
                            os.path.join(REPO, "tools", "ota", "tweetnacl.c")], check=True, capture_output=True)
        self.request()
        old, type(self).bin = type(self).bin, b
        try:
            self.run_step()
        finally:
            type(self).bin = old
        self.assert_done(1, "discard")
        self.assertEqual(self.dev_sha(), self.empty_sha)

    def test_cache_cleaned_testkit_kept(self):
        self.put("cache/recovery/last_log", "x")
        self.put("cache/backup/a/b", "y")
        os.makedirs(self.p("cache/lost+found"))
        self.request()
        self.put("cache/chroma/bootlog-1.txt", "log")
        self.put("cache/chroma/testkit/adb_keys", "key", 0o600)
        self.run_step()
        self.assert_done(1, "secdiscard")
        self.assertEqual(sorted(os.listdir(self.p("cache"))), ["chroma", "lost+found"])
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))),
                         ["erase.kmsg", "erase.result", "erase.support", "testkit"])
        self.assertEqual(self.get("cache/chroma/testkit/adb_keys"), "key")

    def test_mount_check_fails_once_retried_same_start(self):
        self.request()
        self.run_step(CHROMA_ERASE_MOUNT_FAIL="once")
        self.assert_done(1, "secdiscard")

    def test_mount_check_always_fails_hands_over_the_verified_template(self):
        # device 2026-12-19: the mount check failed at every start (userdata still open O_EXCL: EBUSY) and the
        # starter restarted forever. A failing check cannot be fixed by a restart; the read-back already proved
        # every in-use block equals the USB install's empty userdata, so it is handed over, marked "unchecked"
        self.request()
        self.run_step(CHROMA_ERASE_MOUNT_FAIL="always")
        res = self.get("cache/chroma/erase.result")
        self.assertEqual((res.split()[0], res.split()[1], res.split()[3:]), ("done", "1", ["secdiscard", "unchecked"]))
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.state"))
        self.assert_fresh_fs()

    # ---------------------------------------------------------------- device 2026-12-19: the wipe loop

    def test_new_fs_mounts_after_userdata_is_closed(self):
        # the host build models the kernel: a mount of userdata fails with EBUSY while the starter holds it
        # O_EXCL (fs/block_dev.c bd_may_claim: the open file is another holder than the mount's fs type)
        self.request()
        out = self.run_step(CHROMA_ERASE_DISCARD="plain")
        self.assertNotIn("errno 16", out)
        self.assert_done(1, "discard")
        self.assertEqual(self.get("userdata-done"), NONCE + "\n")
        self.assertNotIn("unchecked", self.get("cache/chroma/erase.result"))

    def test_done_marker_read_after_userdata_is_closed(self):
        # a power cut between the new file system's check and data-done: the next start must find erase-done
        # (it mounts userdata read-only) instead of wiping again
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="before_data_done")
        out = self.run_step()
        self.assertIn("clean-up only", out)
        self.assert_done(1, "-")

    def misc_part(self):
        self.put("sys/class/block/mmcblk0p5/uevent", "MAJOR=179\nMINOR=5\nDEVNAME=mmcblk0p5\nDEVTYPE=partition\n"
                 "PARTN=5\nPARTNAME=misc\n")
        self.put("sys/class/block/mmcblk0p6/uevent", "MAJOR=179\nMINOR=6\nDEVNAME=mmcblk0p6\nDEVTYPE=partition\n"
                 "PARTN=6\nPARTNAME=recovery\n")

    def test_restart_gives_the_kernel_the_misc_link_android_has(self):
        # MStar's reboot notifier (kernel chip_arch.c) writes "boot-poweron" to
        # /dev/block/platform/mstar_mci.0/by-name/misc on a plain restart; without that link (ueventd makes it,
        # the starter's devtmpfs has none) nothing is written and MBOOT starts in standby
        self.misc_part()
        self.request()
        self.run_step(rc=75, CHROMA_ERASE_WRITE_FAIL="always")
        link = self.p("dev/block/platform/mstar_mci.0/by-name/misc")
        self.assertEqual(os.readlink(link), "/dev/mmcblk0p5")
        self.assertEqual(sorted(os.listdir(os.path.dirname(link))), ["misc"])

    def test_restart_without_a_misc_partition_still_restarts(self):
        self.request()
        out = self.run_step(rc=75, CHROMA_ERASE_WRITE_FAIL="always")
        self.assertIn("no partition named misc", out)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))

    def test_write_errors_restart_then_standby_at_the_cap(self):
        # an eMMC that refuses writes: two more starts that come back ON, then a restart into MBOOT standby (the
        # old restart, no misc link: wakes by remote; never a power off, unproven on this hardware). No endless
        # restart, no half-erased userdata handed to Android; the request stays, a wake-up tries once more
        self.misc_part()
        self.request()
        self.run_step(rc=75, CHROMA_ERASE_WRITE_FAIL="always")
        self.assertEqual(self.get("cache/chroma/erase.state"), "attempt 1 %s\n" % NONCE)
        self.run_step(rc=75, CHROMA_ERASE_WRITE_FAIL="always")
        shutil.rmtree(self.p("dev/block"))
        out = self.run_step(rc=76, CHROMA_ERASE_WRITE_FAIL="always")
        self.assertIn("standby", out)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))
        self.assertEqual(self.get("cache/chroma/erase.result"), "failed write 3\n")
        self.assertEqual(self.get("cache/chroma/erase.state"), "attempt 3 %s\n" % NONCE)
        self.assertIsNotNone(self.get("cache/chroma/erase.req"))
        self.run_step()
        self.assert_done(4, "secdiscard")

    def test_state_unwritable_after_ponr_restarts_to_standby(self):
        # review I1: erase.state cannot be written (cache read-only or full) after a wipe started: nothing can be
        # counted, so no ON restart (that looped forever): a standby restart
        self.misc_part()
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="mid_discard", CHROMA_ERASE_CHUNK=16 << 20)
        os.makedirs(self.p("cache/chroma/erase.state.tmp/x"))          # put_file of erase.state fails
        out = self.run_step(rc=76)
        self.assertIn("erase.state not written", out)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))
        self.assertEqual(self.get("cache/chroma/erase.state"), "attempt 1 %s\n" % NONCE)

    def test_flush_error_is_a_warning(self):
        # review I3: BLKFLSBUF / fdatasync on the block device refused: logged, the read-back decides
        self.request()
        out = self.run_step(CHROMA_ERASE_FLUSH_FAIL="1")
        self.assertIn("flush: errno 5 (warning", out)
        self.assert_done(1, "secdiscard")

    def test_failed_step_is_named(self):
        # review I3: erase.result names the step that failed (zero, write, open), not "write" for all
        self.request()
        env = dict(CHROMA_ERASE_ZEROOUT_FAIL="1", CHROMA_ERASE_ZEROWRITE_FAIL="1")
        self.run_step(rc=75, **env)
        self.run_step(rc=75, **env)
        self.run_step(rc=76, **env)
        self.assertEqual(self.get("cache/chroma/erase.result"), "failed zero 3\n")

    def test_standby_restart_makes_no_misc_link(self):
        # the starter's own failures (review I2) use this one: the old restart, lands in standby
        self.misc_part()
        out = self.run_step(rc=76, CHROMA_ERASE_CALL="restart_standby")
        self.assertIn("standby", out)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))

    def test_readback_mismatch_hands_over_at_the_cap(self):
        # writes and flush succeed but the read-back never agrees: a checker fault, not the data; after the cap
        # the written template is handed over ("unverified") instead of restarting forever
        self.request()
        self.run_step(rc=75, CHROMA_ERASE_READBACK_FAIL="always")
        self.run_step(rc=75, CHROMA_ERASE_READBACK_FAIL="always")
        self.run_step(CHROMA_ERASE_READBACK_FAIL="always")
        res = self.get("cache/chroma/erase.result").split()
        self.assertEqual((res[0], res[1], res[3:]), ("done", "3", ["secdiscard", "unverified"]))
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assert_fresh_fs()

    def test_zeroout_error_falls_back_to_zero_writes(self):
        self.request()
        out = self.run_step(CHROMA_ERASE_DISCARD="garbage", CHROMA_ERASE_ZEROOUT_FAIL="1")
        self.assertIn("written as zeros", out)
        self.assert_done(1, "secdiscard")

    def test_restart_is_androids_plain_reboot(self):
        # Android's "reboot" = reboot(2) LINUX_REBOOT_CMD_RESTART2 with "" (init reboot_utils.cpp RebootSystem)
        with open(os.path.join(BOOTLOG, "erase.c")) as f:
            src = f.read()
        self.assertIn('LINUX_REBOOT_CMD_RESTART2, ""', src)
        self.assertNotIn("RB_POWER_OFF", src)          # coordinator 2026-12-19: no power off (unproven here)
        with open(os.path.join(BOOTLOG, "starter.c")) as f:
            st = f.read()
        self.assertNotIn("RB_AUTOBOOT", st)
        # starter failures a restart cannot fix: standby, not an endless ON loop (review I2)
        body = st[st.index("static void fail_and_restart(const char *what)\n{"):]
        body = body[:body.index("\n}\n")]
        self.assertIn("erase_restart_standby();", body)
        self.assertNotIn("erase_restart();", body)

    # ---------------------------------------------------------------- power cuts

    def power_cut_then_finish(self, point, attempts, method="secdiscard", **env):
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT=point, CHROMA_ERASE_CHUNK=16 << 20, **env)
        self.run_step(CHROMA_ERASE_CHUNK=16 << 20)
        res = self.get("cache/chroma/erase.result")
        self.assertIsNotNone(res, point)
        w = res.split()
        self.assertEqual((w[0], w[1]), ("done", str(attempts)), (point, res))
        if method:
            self.assertEqual(w[3], method)
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.state"))
        self.assert_fresh_fs()

    def test_cut_after_state(self):
        self.power_cut_then_finish("after_state", 2)

    def test_cut_mid_discard(self):
        self.power_cut_then_finish("mid_discard", 2)

    def test_cut_after_zero(self):
        self.power_cut_then_finish("after_zero", 2)

    def test_cut_mid_runs(self):
        self.power_cut_then_finish("mid_runs", 2)

    def test_cut_after_readback(self):
        self.power_cut_then_finish("after_readback", 2)

    def test_cut_before_data_done_does_not_wipe_again(self):
        self.power_cut_then_finish("before_data_done", 1, method="-")

    def test_cut_after_data_done(self):
        self.power_cut_then_finish("after_data_done", 0, method="-")

    def test_cut_mid_cleanup(self):
        self.power_cut_then_finish("mid_cleanup", 0, method="-")

    def test_cut_after_request_removed(self):
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="after_req_gone")
        self.assertEqual(self.get("cache/chroma/erase.state"), "data-done %s\n" % NONCE)
        self.run_step()
        self.assertIsNone(self.get("cache/chroma/erase.state"))
        self.assert_done(1, "secdiscard")

    def test_request_lost_after_wipe_started_goes_on(self):
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="mid_discard", CHROMA_ERASE_CHUNK=16 << 20)
        os.unlink(self.p("cache/chroma/erase.req"))
        self.run_step()
        self.assert_done(2, "secdiscard")

    def test_request_garbled_after_wipe_started_goes_on(self):
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="mid_discard", CHROMA_ERASE_CHUNK=16 << 20)
        self.put("cache/chroma/erase.req", "garbage", 0o600)
        self.run_step()
        self.assert_done(2, "secdiscard")

    def test_check_failure_after_wipe_started_restarts(self):
        self.request()
        self.run_step(rc=137, CHROMA_ERASE_KILL_AT="mid_discard", CHROMA_ERASE_CHUNK=16 << 20)
        os.unlink(self.p("newroot/system/etc/chroma/userdata-empty.tpl"))
        self.run_step(rc=75)
        self.assertIsNotNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.result"))
        # counted like a failed wipe: at the cap a standby restart (no misc link) instead of restarting forever
        self.assertEqual(self.get("cache/chroma/erase.state"), "attempt 2 %s\n" % NONCE)
        self.run_step(rc=76)
        self.assertFalse(os.path.lexists(self.p("dev/block/platform/mstar_mci.0/by-name/misc")))
        self.assertEqual(self.get("cache/chroma/erase.result"), "failed check-template-missing 3\n")

    def test_new_nonce_over_old_state_starts_at_one(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700)
        self.put("cache/chroma/erase.state", "data-done %s\n" % ("f" * 32), 0o600)
        self.request()
        self.run_step()
        self.assert_done(1, "secdiscard")

    # ---------------------------------------------------------------- dry run

    def test_dry_run_never_writes_userdata(self):
        self.request("dry")
        before = self.dev_sha()
        self.run_step()
        self.assertEqual(self.dev_sha(), before)
        res = self.get("cache/chroma/erase.result")
        self.assertTrue(res.startswith("dry ok tpl="), res)
        self.assertIsNone(self.get("cache/chroma/erase.req"))
        self.assertIsNone(self.get("cache/chroma/erase.state"))

    # ---------------------------------------------------------------- refusals (nothing changed)

    def test_bad_request_texts(self):
        for text in ["chroma-erase 1 real %s" % NONCE,                 # no newline
                     "chroma-erase 2 real %s\n" % NONCE,
                     "chroma-erase 1 wipe %s\n" % NONCE,
                     "chroma-erase 1 real %s\n" % NONCE.upper(),
                     "chroma-erase 1 real %s0\n" % NONCE,
                     "chroma-erase 1 real %s extra\n" % NONCE,
                     "chroma-erase  1 real %s\n" % NONCE,
                     "chroma-erase 1 real %s\n\n" % NONCE]:
            with self.subTest(text=text):
                self.setUp()
                self.request(text=text)
                self.run_step()
                self.assert_refused("request")

    def test_request_mode_must_be_0600(self):
        self.request(perm=0o644)
        self.run_step()
        self.assert_refused("request")

    def test_request_symlink_refused(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700)
        self.put("elsewhere", "chroma-erase 1 real %s\n" % NONCE, 0o600)
        os.symlink(self.p("elsewhere"), self.p("cache/chroma/erase.req"))
        self.run_step()
        self.assertEqual(self.get("cache/chroma/erase.result"), "refused request\n")
        self.assert_untouched()

    def test_userdata_not_named_userdata(self):
        self.put("sys/class/block/mmcblk0p29/uevent", "PARTNAME=tvcertificate\n")
        self.request()
        self.run_step()
        self.assert_refused("partname-userdata")

    def test_userdata_mounted(self):
        self.put("proc/mounts", "/dev/block/mmcblk0p29 /data ext4 rw 0 0\n")
        self.request()
        self.run_step()
        self.assert_refused("userdata-mounted")

    def test_template_missing(self):
        os.unlink(self.p("newroot/system/etc/chroma/userdata-empty.tpl"))
        self.request()
        self.run_step()
        self.assert_refused("template-missing")

    def test_template_tampered(self):
        path = self.p("newroot/system/etc/chroma/userdata-empty.tpl")
        with open(path, "r+b") as f:
            f.seek(200)
            b = f.read(1)
            f.seek(200)
            f.write(bytes([b[0] ^ 1]))
        self.request()
        self.run_step()
        self.assert_refused("template-hash")

    def test_template_bad_ranges_with_good_hash(self):
        with open(self.tpl, "rb") as f:
            body = bytearray(f.read()[:-64])
        nz = struct.unpack_from("<I", body, 24)[0]
        self.assertGreater(nz, 0)
        struct.pack_into("<Q", body, 48, 1)                       # first zero range not 4 KiB aligned
        body += hashlib.sha512(bytes(body)).digest()
        with open(self.p("newroot/system/etc/chroma/userdata-empty.tpl"), "wb") as f:
            f.write(body)
        self.request()
        self.run_step()
        self.assert_refused("template-ranges")

    def test_userdata_size_differs(self):
        with open(self.p("dev/mmcblk0p29"), "r+b") as f:
            f.truncate(SIZE + 4096)
        self.request()
        self.run_step()
        self.assert_refused("userdata-size")

    # ---------------------------------------------------------------- Android 16 starter (-DCHROMA_ANDROID=16)
    # 16's own erase uses erase16.*; erase.req is never a request but the rollback guard: a valid real request left
    # for 1.0's unchanged starter, which wipes the 16-upgraded userdata if MBOOT rolls the projector back to 13.

    GUARD_RE = r"\Achroma-erase 1 real [0-9a-f]{32}\n\Z"

    def build_variant(self, name, *defines):
        b = os.path.join(self.tmp, name)
        if not os.path.exists(b):
            subprocess.run(["cc", "-DHOST_TEST", *defines, "-O1", "-Wall", "-Werror", "-o", b,
                            os.path.join(BOOTLOG, "erase.c"), os.path.join(REPO, "tools", "ota", "tweetnacl.c")],
                           check=True, capture_output=True)
        return b

    def run_a16(self, rc=0, **env):
        b = self.build_variant("erase-host-a16", "-DERASE_SECURE", "-DCHROMA_ANDROID=16")
        old, type(self).bin = type(self).bin, b
        try:
            return self.run_step(rc, **env)
        finally:
            type(self).bin = old

    def assert_guard(self):
        self.assertRegex(self.get("cache/chroma/erase.req") or "", self.GUARD_RE)
        st = os.lstat(self.p("cache/chroma/erase.req"))
        self.assertTrue(stat.S_ISREG(st.st_mode))
        self.assertEqual(stat.S_IMODE(st.st_mode), 0o600)
        self.assertFalse(os.path.lexists(self.p("cache/chroma/.erase.req.tmp")))

    def test_a16_writes_guard_when_missing(self):
        before = self.dev_sha()
        self.run_a16()
        self.assert_guard()
        self.assertEqual(self.dev_sha(), before)
        self.assertEqual(self.get("cache/chroma/erase16.support"), BOOT_ID)
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))), ["erase.req", "erase16.support"])

    def test_a16_guard_nonce_is_random(self):
        self.run_a16()
        a = self.get("cache/chroma/erase.req")
        os.remove(self.p("cache/chroma/erase.req"))
        self.run_a16()
        self.assertNotEqual(a, self.get("cache/chroma/erase.req"))

    def test_a16_ignores_erase_req_as_request(self):
        self.request()
        req = self.get("cache/chroma/erase.req")
        st = os.stat(self.p("cache/chroma/erase.req"))
        before = self.dev_sha()
        self.run_a16()
        self.assertEqual(self.dev_sha(), before)
        self.assert_untouched()
        self.assertEqual(self.get("cache/chroma/erase.req"), req)
        self.assertEqual(os.stat(self.p("cache/chroma/erase.req")).st_ino, st.st_ino)     # left as it is
        for n in ("erase.state", "erase.result", "erase.failed", "erase16.state", "erase16.result", "erase16.failed"):
            self.assertIsNone(self.get("cache/chroma/" + n), n)

    def test_a16_replaces_malformed_guard(self):
        for text, perm in (("garbage", 0o600), ("chroma-erase 1 dry %s\n" % NONCE, 0o600),
                           ("chroma-erase 1 real %s\n" % NONCE.upper(), 0o600),
                           ("chroma-erase 1 real %s\n" % NONCE, 0o644),
                           ("chroma-erase 1 real %s" % NONCE, 0o600), ("", 0o600)):
            with self.subTest(text=text, perm=oct(perm)):
                self.request(text=text, perm=perm)
                before = self.dev_sha()
                self.run_a16()
                self.assert_guard()
                self.assertEqual(self.dev_sha(), before)

    def test_a16_replaces_guard_that_is_a_link_or_folder(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700)
        self.put("elsewhere", "chroma-erase 1 real %s\n" % NONCE, 0o600)
        os.symlink(self.p("elsewhere"), self.p("cache/chroma/erase.req"))
        self.run_a16()
        self.assert_guard()
        self.assertEqual(self.get("elsewhere"), "chroma-erase 1 real %s\n" % NONCE)
        os.remove(self.p("cache/chroma/erase.req"))
        self.put("cache/chroma/erase.req/x", "y")
        self.run_a16()
        self.assert_guard()

    def test_a16_honours_erase16_req(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700, exist_ok=True)
        self.put("cache/chroma/erase16.req", "chroma-erase 1 real %s\n" % NONCE, 0o600)
        self.put("cache/recovery/last_log", "x")
        self.run_a16()
        res = (self.get("cache/chroma/erase16.result") or "").split()
        self.assertEqual((res[:2], res[3:4]), (["done", "1"], ["secdiscard"]), res)
        self.assertIsNone(self.get("cache/chroma/erase16.req"))
        self.assertIsNone(self.get("cache/chroma/erase16.state"))
        self.assert_fresh_fs("secdiscard")
        self.assertEqual(self.dev_sha(), self.empty_sha)
        self.assertEqual(self.get("userdata-done"), NONCE + "\n")
        # the cache clean-up keeps the guard and 16's own erase files
        self.assertEqual(sorted(os.listdir(self.p("cache"))), ["chroma"])
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))),
                         ["erase.req", "erase16.kmsg", "erase16.result", "erase16.support"])
        self.assert_guard()
        for n in ("erase.state", "erase.result", "erase.failed", "erase.kmsg", "erase.support"):
            self.assertIsNone(self.get("cache/chroma/" + n), n)

    def test_a16_cut_mid_wipe_finishes_and_keeps_guard(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700, exist_ok=True)
        self.put("cache/chroma/erase16.req", "chroma-erase 1 real %s\n" % NONCE, 0o600)
        self.run_a16(rc=137, CHROMA_ERASE_KILL_AT="mid_cleanup")
        self.assert_guard()
        g = self.get("cache/chroma/erase.req")
        self.run_a16()
        self.assertTrue((self.get("cache/chroma/erase16.result") or "").startswith("done "))
        self.assertEqual(self.get("cache/chroma/erase.req"), g)

    def test_a16_refusal_uses_erase16_names(self):
        os.makedirs(self.p("cache/chroma"), mode=0o700, exist_ok=True)
        self.put("cache/chroma/erase16.req", "garbage\n", 0o600)
        self.run_a16()
        self.assertEqual(self.get("cache/chroma/erase16.result"), "refused request\n")
        self.assertIsNotNone(self.get("cache/chroma/erase16.failed"))
        self.assertIsNone(self.get("cache/chroma/erase16.req"))
        self.assert_untouched()
        self.assert_guard()

    def test_a16_cache_unusable_boots(self):
        self.ext4_magic()
        shutil.rmtree(self.p("cache"))
        before = self.dev_sha()
        out = self.run_a16()                     # rc 0: handed over, no restart, no standby
        self.assertIn("cache not mounted", out)
        self.assertEqual(self.dev_sha(), before)
        self.assertFalse(os.path.lexists(self.p("cache")))

    def test_a16_cache_dir_unusable_boots_without_guard(self):
        self.ext4_magic()
        os.makedirs(self.p("cache"), exist_ok=True)
        os.chmod(self.p("cache"), 0o500)            # /cache/chroma cannot be made
        try:
            out = self.run_a16()
        finally:
            os.chmod(self.p("cache"), 0o700)
        self.assertIn("/cache/chroma not usable", out)
        self.assertFalse(os.path.lexists(self.p("cache/chroma/erase.req")))

    def test_a16_guard_not_writable_still_boots(self):
        # the starter chmods /cache/chroma back to 0700, so the temp name is blocked by a folder instead
        os.makedirs(self.p("cache/chroma/.erase.req.tmp/x"))
        self.put("cache/chroma/erase.req", "garbage", 0o600)
        before = self.dev_sha()
        out = self.run_a16()                     # rc 0: handed over, no restart, no standby
        self.assertIn("rollback guard not written", out)
        self.assertEqual(self.get("cache/chroma/erase.req"), "garbage")
        self.assertEqual(self.dev_sha(), before)

    def test_a16_cache_not_named_cache_writes_nothing(self):
        self.put("sys/class/block/mmcblk0p24/uevent", "PARTNAME=tvconfig\n")
        self.run_a16()
        self.assertFalse(os.path.lexists(self.p("cache/chroma")))

    def test_13_build_unchanged(self):
        # the 13 host binary (the default, and -DCHROMA_ANDROID=13) never writes a guard
        for b in (type(self).bin, self.build_variant("erase-host-13", "-DERASE_SECURE", "-DCHROMA_ANDROID=13")):
            with self.subTest(bin=os.path.basename(b)):
                shutil.rmtree(self.p("cache/chroma"), ignore_errors=True)
                old, type(self).bin = type(self).bin, b
                try:
                    self.run_step()
                finally:
                    type(self).bin = old
                self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))), ["erase.support"])

    def test_other_android_values_refused_at_build(self):
        r = subprocess.run(["cc", "-DHOST_TEST", "-DCHROMA_ANDROID=14", "-fsyntax-only",
                            os.path.join(BOOTLOG, "erase.c")], capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("CHROMA_ANDROID", r.stderr)


ZIG = shutil.which("zig")
STOCK_BOOT = os.path.join(REPO, "backup", "boot.img")


@unittest.skipUnless(ZIG, "needs zig")
class StarterBuild(unittest.TestCase):
    """the projector build of the starter (zig, 32-bit ARM): the 16 build embeds chroma-android=16 (the pack tools'
    mixed-image check reads it), the 13 build is the released one byte for byte."""

    def zig(self, out, *defines):
        subprocess.run([ZIG, "cc", "-target", "arm-linux-musleabi", "-static", "-Os", "-DHB_SECONDS=180", *defines,
                        "-o", out, os.path.join(BOOTLOG, "starter.c"), os.path.join(BOOTLOG, "erase.c"),
                        os.path.join(REPO, "tools", "ota", "tweetnacl.c")], check=True, capture_output=True)
        with open(out, "rb") as f:
            return f.read()

    def test_a16_starter_embeds_its_android(self):
        with tempfile.TemporaryDirectory() as d:
            a16 = self.zig(os.path.join(d, "init16"), "-DCHROMA_ANDROID=16")
            a13 = self.zig(os.path.join(d, "init13"))
        # assertTrue/False, not assertIn: a failure would print the whole binary
        self.assertTrue(b"chroma-android=16\0" in a16)
        self.assertTrue(b"/cache/chroma/erase16.req\0" in a16)
        self.assertTrue(b"/cache/chroma/erase.req\0" in a16)    # the guard's name
        self.assertFalse(b"chroma-android=" in a13)             # 1.0's starter has none: no mark = 13
        self.assertFalse(b"erase16" in a13)

    @unittest.skipUnless(os.path.isfile(STOCK_BOOT), "needs backup/boot.img (VAVA's stock boot)")
    def test_13_release_boot_unchanged(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("check_release", os.path.join(REPO, "tools", "aosp",
                                                                                     "check-release.py"))
        cr = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cr)
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "boot.img")
            env = {k: v for k, v in os.environ.items() if k != "CHROMA_ANDROID"}
            subprocess.run(["sh", os.path.join(BOOTLOG, "build-boot-release.sh"), STOCK_BOOT, out], check=True,
                           capture_output=True, env=env)
            with open(out, "rb") as f:
                self.assertEqual(hashlib.sha256(f.read()).hexdigest(), cr.RELEASE_BOOT_SHA256)
            out16 = os.path.join(d, "boot16.img")
            subprocess.run(["sh", os.path.join(BOOTLOG, "build-boot-release.sh"), STOCK_BOOT, out16], check=True,
                           capture_output=True, env=dict(env, CHROMA_ANDROID="16"))
            self.assertEqual(cr.check_boot_image(out16, pin=False), [])
            with open(out16, "rb") as f:
                d16 = f.read()
            ks, _, rs, _, _, _, _, ps = struct.unpack('<8I', d16[8:40])
            off = ps + ((ks + ps - 1) // ps) * ps
            import gzip
            self.assertTrue(b"chroma-android=16" in gzip.decompress(d16[off:off + rs]))


@unittest.skipUnless(HAVE, "needs e2fsprogs")
class Template(unittest.TestCase):
    def test_runs_and_ranges_rebuild_the_image(self):
        tmp = tempfile.mkdtemp(prefix="chroma-tpl-")
        try:
            img = os.path.join(tmp, "u.img")
            with open(img, "wb") as f:
                f.truncate(32 << 20)
            subprocess.run([e2("mke2fs"), "-q", "-F", "-t", "ext4", "-b", "4096", "-E", "nodiscard", img],
                           check=True, env=C_ENV)
            tpl = os.path.join(tmp, "t.tpl")
            subprocess.run(["python3", GEN, img, tpl], check=True, capture_output=True)
            with open(tpl, "rb") as f:
                t = f.read()
            self.assertEqual(hashlib.sha512(t[:-64]).digest(), t[-64:])
            self.assertEqual(t[:8], b"CHRERASE")
            ver, flags, part, nz, nr, dlen, nn, nlen = struct.unpack_from("<IIQIIQII", t, 8)
            self.assertEqual((ver, flags, part), (1, 0, 32 << 20))
            at = 48
            zero = [struct.unpack_from("<QQ", t, at + 16 * i) for i in range(nz)]
            at += 16 * nz
            runs = [struct.unpack_from("<QQ", t, at + 16 * i) for i in range(nr)]
            at += 16 * nr
            self.assertEqual(t[at:at + nlen], b"lost+found\0")
            data = t[at + nlen:at + nlen + dlen]
            self.assertEqual(len(data), dlen)
            # image rebuilt from runs over zeros equals the image
            out = bytearray(part)
            k = 0
            for o, l in runs:
                out[o:o + l] = data[k:k + l]
                k += l
            with open(img, "rb") as f:
                self.assertEqual(bytes(out), f.read())
            # aligned, sorted, disjoint
            allr = sorted(zero + runs)
            for (o1, l1), (o2, _) in zip(allr, allr[1:]):
                self.assertLessEqual(o1 + l1, o2)
            for o, l in allr:
                self.assertEqual((o % 4096, l % 4096), (0, 0))
            self.assertEqual(runs[0][0], 0)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
