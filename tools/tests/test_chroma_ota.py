"""chroma-ota helper tests.

Part 1 (Task 7): the C core in tools/ota/ota-env.c and ota-manifest.c, through the host
driver tools/ota/test-driver.c (cc -DHOST_TEST). No device access.

Part 2 (Task 8): the root helper tools/ota/chroma-ota.c (stage, apply, booted, clear) on a fake root
tree per test ($CHROMA_OTA_ROOT). The host build uses a 4 MiB fake system (-DOTA_TEST_SYSTEM_SIZE) so the
suite runs in seconds; CHROMA_OTA_FULL=1 also runs one stage + apply with the real 1,887,436,800 bytes.
"""
import hashlib, importlib.util, os, shutil, subprocess, tempfile, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
OTA = os.path.join(REPO, "tools", "ota")

_spec = importlib.util.spec_from_file_location("mboot_env", os.path.join(REPO, "tools", "mboot-env.py"))
mboot_env = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mboot_env)

MPOOL_SIZE = 0x300000
OFF1, OFF2 = mboot_env.OFFS
SIZE = mboot_env.SIZE

# ---- Fixture shared with Prism's OtaFixtures (Task 2): throwaway test key ----
# Made once with tools/ota/ota-sign keygen in a temp dir; the private half was deleted.
FIXTURE_PUB = "ad61f49981d519ac04a07947da04bfe53a223345bc2b7841910607d0c2e42509"
FIXTURE_SIG = ("fc1772796f23abfb71e7f53b39af3640cf43b0a8de540c8d094b724ff3fbb5c7"
               "cd6a15b88de9bff861ed7a4c26430f9da97ec175b69c7ed50e285d0053f62e07")
FIXTURE_FIELDS = [
    ("format", 1),
    ("version", "1.1.0"),
    ("serial", 2),
    ("min_serial", 1),
    ("notes_url", "https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/notes.txt"),
    ("system_file", "system-1.1.0.img.gz"),
    ("system_gz_size", 812345678),
    ("system_gz_sha256", "0d892be8a7b01cba49b6e92616fdedeb0a3352feb3642b1910cfb29759885e04"),
    ("system_size", 1887436800),
    ("system_sha256", "bbc5e661e106c6dcd8dc6dd186454c2fcba3c710fb4d8e71a60c93eaf077f073"),
    ("boot_file", "boot-1.1.0.img.gz"),
    ("boot_gz_size", 9876543),
    ("boot_gz_sha256", "b3a1f6c7d21f7e920a5399085bb7e7e30d14e200478a1f957c1e04055b4a4689"),
    ("boot_size", 16777216),
    ("boot_sha256", "4509beb0ab401d71fa4a5cd94a55c9a74f13332776ae4019c5bfc4c2005157ff"),
    ("apply_file", "ota-apply-1.1.0.bin"),
    ("apply_size", 20512),
    ("apply_sha256", "97a5e41b45ddd2b2381046e77ccfa5c45d3553b81b66aeba7ed5c460c660f93f"),
]


def canonical(fields):
    def val(v):
        return str(v) if isinstance(v, int) else '"%s"' % v
    return ("{\n" + ",\n".join('"%s": %s' % (k, val(v)) for k, v in fields) + "\n}\n").encode()


FIXTURE_JSON = canonical(FIXTURE_FIELDS)

BASE_ENV = {
    "bootdelay": "0",
    "bootcmd": "run chroma_check; bootm 0x25000000",
    "chroma_check": "if test x${chroma_armed} = x1; then echo armed; fi",
    "upgrade_mode": "usb",
    "MstarUpgrade_complete": "1",
    "OadUpgradeStatus": "OK",
    "chroma_cid": "test",
    "upgrade_status": "",
    "baudrate": "115200",
}


def sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp(prefix="chroma-ota-")
        cls.drv = os.path.join(cls.tmp, "test-driver")
        ours = [os.path.join(OTA, n) for n in ("test-driver.c", "ota-env.c", "ota-manifest.c")]
        # warnings checked on our files only (vendored tweetnacl.c is left as it is)
        w = subprocess.run(["cc", "-DHOST_TEST", "-Wall", "-Wextra", "-fsyntax-only", *ours],
                           capture_output=True, text=True)
        cls.warnings = w.stderr
        r = subprocess.run(["cc", "-DHOST_TEST", "-O2", "-w", "-o", cls.drv, *ours,
                            os.path.join(OTA, "tweetnacl.c")], capture_output=True, text=True)
        if r.returncode:
            raise RuntimeError(r.stderr)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def setUp(self):
        self.d = tempfile.mkdtemp(prefix="case-", dir=self.tmp)

    def p(self, name):
        return os.path.join(self.d, name)

    def put(self, name, data):
        with open(self.p(name), "wb") as f:
            f.write(data)
        return self.p(name)

    def drive(self, *args):
        r = subprocess.run([self.drv, *args], capture_output=True, text=True)
        lines = r.stdout.splitlines()
        self.assertTrue(lines and lines[-1].startswith("rc="), r.stdout + r.stderr)
        rc = int(lines[-1][3:])
        self.assertEqual(r.returncode, rc & 0xFF)
        out = dict(l.split("=", 1) for l in lines[:-1] if "=" in l)
        return rc, out


class EnvTest(Base):
    def mpool(self, env1=None, env2=None, blk1=None, blk2=None):
        data = bytearray(b"\xa5" * MPOOL_SIZE)
        data[OFF1:OFF1 + SIZE] = blk1 if blk1 is not None else mboot_env.build(env1 or BASE_ENV)
        data[OFF2:OFF2 + SIZE] = blk2 if blk2 is not None else mboot_env.build(env2 or env1 or BASE_ENV)
        return self.put("MPOOL", bytes(data))

    def read(self, path):
        with open(path, "rb") as f:
            return f.read()

    def assert_env_written(self, path, env, before):
        data = self.read(path)
        want = mboot_env.build(env)
        self.assertEqual(data[OFF1:OFF1 + SIZE], want)
        self.assertEqual(data[OFF2:OFF2 + SIZE], want)
        # nothing outside the two blocks changed
        self.assertEqual(data[:OFF1], before[:OFF1])
        self.assertEqual(data[OFF2 + SIZE:], before[OFF2 + SIZE:])
        self.assertEqual(mboot_env.parse(data[OFF1:OFF1 + SIZE]), env)

    def test_build_has_no_warnings(self):
        self.assertEqual(self.warnings.strip(), "")

    def test_env_roundtrip_matches_mboot_env_py(self):
        mp = self.mpool()
        before = self.read(mp)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, 0)
        self.assert_env_written(mp, {**BASE_ENV, "chroma_armed": "1"}, before)

    def test_env_apply_set_matches_python(self):
        # the helper's apply: five keys in one save; changed keys keep their place (Python dict)
        mp = self.mpool()
        before = self.read(mp)
        rc, _ = self.drive("env-set", mp, "upgrade_mode=oad", "MstarUpgrade_complete=0",
                           "OadUpgradeStatus=", "chroma_armed=1", "chroma_fail=")
        self.assertEqual(rc, 0)
        env = dict(BASE_ENV)
        env.update(upgrade_mode="oad", MstarUpgrade_complete="0", chroma_armed="1")
        env.pop("OadUpgradeStatus")
        self.assert_env_written(mp, env, before)
        rc, out = self.drive("env-get", mp, "upgrade_mode")
        self.assertEqual((rc, out.get("value")), (0, "oad"))

    def test_env_refuses_bad_crc(self):
        for which in (1, 2):
            blk = bytearray(mboot_env.build(BASE_ENV))
            blk[50] ^= 0x01
            mp = self.mpool(blk1=bytes(blk)) if which == 1 else self.mpool(blk2=bytes(blk))
            h = sha(mp)
            rc, _ = self.drive("env-set", mp, "chroma_armed=1")
            self.assertEqual(rc, -1, which)
            self.assertEqual(sha(mp), h)

    def test_env_refuses_different_copies(self):
        mp = self.mpool(env1=BASE_ENV, env2={**BASE_ENV, "chroma_fail": "1"})
        h = sha(mp)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, -2)
        self.assertEqual(sha(mp), h)

    def test_env_same_items_other_order_accepted_like_python(self):
        # mboot-env.py compares the two copies as dicts: order does not matter; copy 1 is used
        rev = dict(reversed(list(BASE_ENV.items())))
        mp = self.mpool(env1=BASE_ENV, env2=rev)
        before = self.read(mp)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, 0)
        self.assert_env_written(mp, {**BASE_ENV, "chroma_armed": "1"}, before)

    def test_env_refuses_other_keys(self):
        mp = self.mpool()
        h = sha(mp)
        for key in ("bootcmd", "chroma_check", "chroma_cid", "upgrade_status", "chroma_restore",
                    "chroma_ota", "bootdelay", "chroma_armed2", "Upgrade_mode", ""):
            rc, _ = self.drive("env-set", mp, key + "=x")
            self.assertEqual(rc, -1, key)
            rc, _ = self.drive("env-set", mp, key + "=")
            self.assertEqual(rc, -1, key)
            self.assertEqual(sha(mp), h, key)
        # one bad key among good ones: nothing written
        rc, _ = self.drive("env-set", mp, "chroma_armed=1", "bootcmd=boot")
        self.assertEqual(rc, -1)
        self.assertEqual(sha(mp), h)

    def test_env_empty_value_deletes(self):
        mp = self.mpool()
        before = self.read(mp)
        rc, _ = self.drive("env-set", mp, "OadUpgradeStatus=")
        self.assertEqual(rc, 0)
        env = dict(BASE_ENV)
        env.pop("OadUpgradeStatus")
        self.assert_env_written(mp, env, before)
        rc, _ = self.drive("env-get", mp, "OadUpgradeStatus")
        self.assertEqual(rc, 1)
        # deleting an absent key changes nothing
        rc, _ = self.drive("env-set", mp, "chroma_fail=")
        self.assertEqual(rc, 0)
        self.assert_env_written(mp, env, before)

    def test_env_readback_failure_stops(self):
        mp = self.mpool()
        old = mboot_env.build(BASE_ENV)
        new = mboot_env.build({**BASE_ENV, "chroma_armed": "1"})
        rc, _ = self.drive("--flip-readback=1", "env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, -3)
        data = self.read(mp)
        self.assertEqual(data[OFF1:OFF1 + SIZE], new)      # copy 1 was written, its check failed
        self.assertEqual(data[OFF2:OFF2 + SIZE], old)      # copy 2 untouched
        mp = self.mpool()
        rc, _ = self.drive("--flip-readback=2", "env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, -3)

    def test_env_too_large_refused(self):
        env = {**BASE_ENV, "filler": "x" * (SIZE - 4 - len(mboot_env.build(BASE_ENV).rstrip(b"\0")) - 20)}
        mp = self.mpool(env1=env)
        h = sha(mp)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, -4)
        self.assertEqual(sha(mp), h)

    def test_env_missing_mpool_not_created(self):
        rc, _ = self.drive("env-set", self.p("nope"), "chroma_armed=1")
        self.assertEqual(rc, -4)
        self.assertFalse(os.path.exists(self.p("nope")))

    def test_env_item_without_equals_kept_like_python(self):
        # Python parse: "foo" -> foo="" ; build writes "foo="
        raw = b"bootcmd=boot\0lonely\0baudrate=115200\0\0"
        data = raw.ljust(SIZE - 4, b"\0")
        import zlib
        blk = zlib.crc32(data).to_bytes(4, "little") + data
        mp = self.mpool(blk1=blk, blk2=blk)
        before = self.read(mp)
        env = mboot_env.parse(blk)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, 0)
        self.assert_env_written(mp, {**env, "chroma_armed": "1"}, before)

    # ---- fix round 1: env_save re-reads MPOOL and only lets the five keys differ ----
    def test_env_save_refuses_empty_env(self):
        mp = self.mpool()
        h = sha(mp)
        rc, _ = self.drive("env-save-empty", mp)
        self.assertEqual(rc, -5)
        self.assertEqual(sha(mp), h)

    def test_env_save_refuses_other_key_changed(self):
        mp = self.mpool()
        h = sha(mp)
        for change in ("bootcmd=bootm 0x0", "chroma_check=", "chroma_restore=x", "upgrade_status=ERROR"):
            rc, _ = self.drive("env-save-raw", mp, "chroma_armed=1", change)
            self.assertEqual(rc, -5, change)
            self.assertEqual(sha(mp), h, change)

    def test_env_save_refuses_key_removed(self):
        mp = self.mpool()
        h = sha(mp)
        for key in ("bootcmd", "chroma_check", "baudrate", "upgrade_status"):
            rc, _ = self.drive("env-save-raw", mp, "-" + key)
            self.assertEqual(rc, -5, key)
            self.assertEqual(sha(mp), h, key)

    def test_env_save_raw_allowed_keys_still_written(self):
        mp = self.mpool()
        before = self.read(mp)
        rc, _ = self.drive("env-save-raw", mp, "chroma_armed=1", "-OadUpgradeStatus")
        self.assertEqual(rc, 0)
        env = {**BASE_ENV, "chroma_armed": "1"}
        env.pop("OadUpgradeStatus")
        self.assert_env_written(mp, env, before)

    def test_env_too_many_keys_is_io_not_crc(self):
        env = {"k%d" % i: "" for i in range(2100)}
        mp = self.mpool(env1=env)
        h = sha(mp)
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")
        self.assertEqual(rc, -4)
        self.assertEqual(sha(mp), h)

    def test_env_last_item_without_nul(self):
        import zlib
        data = (b"bootcmd=boot\0" + b"x" * (SIZE - 4)).ljust(SIZE - 4, b"\0")[:SIZE - 4]
        blk = zlib.crc32(data).to_bytes(4, "little") + data
        mp = self.mpool(blk1=blk, blk2=blk)
        h = sha(mp)
        rc, out = self.drive("env-get", mp, "bootcmd")
        self.assertEqual((rc, out.get("value")), (0, "boot"))
        rc, _ = self.drive("env-set", mp, "chroma_armed=1")   # does not fit any more: nothing written
        self.assertEqual(rc, -4)
        self.assertEqual(sha(mp), h)


class ManifestTest(Base):
    def parse(self, data):
        return self.drive("manifest", self.put("ota.json", data))

    def test_manifest_parse_same_as_java_fixture(self):
        rc, out = self.parse(FIXTURE_JSON)
        self.assertEqual(rc, 0)
        self.assertEqual(out, {k: str(v) for k, v in FIXTURE_FIELDS})

    def refused(self, data, why):
        rc, out = self.parse(data)
        self.assertEqual(rc, -1, why)
        self.assertEqual(out, {}, why)

    def test_variants_refused(self):
        f = list(FIXTURE_FIELDS)
        self.refused(canonical([f[1], f[0]] + f[2:]), "reordered")
        self.refused(FIXTURE_JSON.replace(b"\n", b"\r\n"), "CRLF")
        self.refused(canonical(f[:5] + [("extra", 1)] + f[5:]), "extra key")
        self.refused(canonical(f + [("extra", 1)]), "extra key at end")
        self.refused(canonical(f[:-1]), "missing key")
        self.refused(canonical(f[:3] + [f[2]] + f[3:]), "repeated key")
        self.refused(FIXTURE_JSON.replace(b"0d892be8", b"0D892BE8"), "uppercase hex")
        self.refused(FIXTURE_JSON.replace(b"9876543", b"-9876543"), "negative size")
        self.refused(FIXTURE_JSON.replace(b"20512", b"020512"), "leading zero")
        self.refused(FIXTURE_JSON.replace(b"20512", b"+20512"), "plus sign")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2', b'"serial": 2147483648'), "int overflow")
        self.refused(FIXTURE_JSON.replace(b"812345678", b"9223372036854775808"), "long overflow")
        self.refused(FIXTURE_JSON.replace(b'"format": 1', b'"format": 2'), "format 2")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2', b'"serial": "2"'), "quoted int")
        self.refused(FIXTURE_JSON.replace(b'"1.1.0"', b'1.1'), "unquoted string")
        self.refused(FIXTURE_JSON.replace(b'"1.1.0"', b'"1.1\\"0"'), "escape")
        self.refused(FIXTURE_JSON.replace(b'"1.1.0"', b'""'), "empty string")
        self.refused(FIXTURE_JSON.replace(b"0d892be8", b"0d892be"), "short hex")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2', b'"serial":2'), "no space")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2', b'"serial":  2'), "two spaces")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2,', b'"serial": 2 ,'), "space before comma")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2,', b'"serial": 2, '), "trailing space")
        self.refused(FIXTURE_JSON.replace(b'\n"serial"', b'\n  "serial"'), "indent")
        self.refused(FIXTURE_JSON.replace(b'\n"serial"', b'\n\t"serial"'), "tab")
        self.refused(FIXTURE_JSON.replace(b'"serial": 2,\n', b'"serial": 2,\n\n'), "blank line")
        self.refused(FIXTURE_JSON[:-1], "no final newline")
        self.refused(FIXTURE_JSON + b"\n", "extra newline")
        self.refused(FIXTURE_JSON + b"x", "trailing bytes")
        self.refused(FIXTURE_JSON.replace(b'f93f"\n}', b'f93f",\n}'), "trailing comma")
        self.refused(FIXTURE_JSON.replace(b'"format": 1,', b'"format": 1'), "missing comma")
        self.refused(FIXTURE_JSON.replace(b'"1.1.0"', '"1.1.0é"'.encode()), "non-ASCII")
        self.refused(FIXTURE_JSON.replace(b'"1.1.0"', b'"' + b"1" * 40 + b'"'), "string too long")
        for key in ("system_file", "boot_file", "apply_file"):
            for bad in ("../x.gz", "a/b.gz", "/abs.gz", ".hidden.gz", "..", "a..b.gz"):
                self.refused(canonical([(k, bad if k == key else v) for k, v in f]), key + " " + bad)
        self.refused(b"", "empty")
        self.refused(b"{}\n", "empty object")

    def test_size_cap(self):
        # a canonical manifest bigger than 64 KiB is refused; just under is fine
        f = list(FIXTURE_FIELDS)
        url = "https://x/" + "a" * 200
        f[4] = ("notes_url", url)
        self.assertEqual(self.parse(canonical(f))[0], 0)
        big = canonical(f) + b" " * (64 * 1024)
        self.refused(big, "over 64 KiB")


class VerifyTest(Base):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.sign = os.path.join(cls.tmp, "ota-sign")
        subprocess.run(["cc", "-O2", "-o", cls.sign, os.path.join(OTA, "ota-sign.c"),
                        os.path.join(OTA, "tweetnacl.c")], check=True)
        # throwaway key, in the temp dir only, deleted with it
        cls.priv, cls.pub = os.path.join(cls.tmp, "t.priv"), os.path.join(cls.tmp, "t.pub")
        subprocess.run([cls.sign, "keygen", cls.priv, cls.pub], check=True)

    def signed(self, name, data):
        path = self.put(name, data)
        subprocess.run([self.sign, "sign", self.priv, path, path + ".sig"], check=True)
        return path, path + ".sig"

    def fixture(self):
        return (self.put("pub", bytes.fromhex(FIXTURE_PUB)), self.put("ota.json", FIXTURE_JSON),
                self.put("ota.json.sig", bytes.fromhex(FIXTURE_SIG)))

    def test_verify_fixture_signature(self):
        pub, js, sig = self.fixture()
        self.assertEqual(self.drive("verify", pub, js, sig)[0], 0)
        for i in (0, 100, len(FIXTURE_JSON) - 2):
            bad = bytearray(FIXTURE_JSON)
            bad[i] ^= 0x01
            self.assertEqual(self.drive("verify", pub, self.put("bad.json", bytes(bad)), sig)[0], -1, i)
        for i in (0, 40, 63):
            bad = bytearray.fromhex(FIXTURE_SIG)
            bad[i] ^= 0x01
            self.assertEqual(self.drive("verify", pub, js, self.put("bad.sig", bytes(bad)))[0], -1, i)
        self.assertEqual(self.drive("verify", self.pub, js, sig)[0], -1)   # wrong key

    def test_verify_strict_rules_apply(self):
        pub, js, _ = self.fixture()
        L = 2**252 + 27742317777372353535851937790883648493
        raw = bytes.fromhex(FIXTURE_SIG)
        s = int.from_bytes(raw[32:], "little")
        mal = raw[:32] + (s + L).to_bytes(32, "little")
        self.assertEqual(self.drive("verify", pub, js, self.put("mal.sig", mal))[0], -1)
        ident = bytes.fromhex("01" + "00" * 31)
        self.assertEqual(self.drive("verify", self.put("id.pub", ident), js,
                                    self.put("id.sig", ident + bytes(32)))[0], -1)

    def test_verify_size_cap(self):
        big, sig = self.signed("big.json", os.urandom(64 * 1024 + 1))
        self.assertEqual(subprocess.run([self.sign, "verify", self.pub, big, sig]).returncode, 0)
        self.assertEqual(self.drive("verify", self.pub, big, sig)[0], -1)
        ok, sig2 = self.signed("ok.json", os.urandom(64 * 1024))
        self.assertEqual(self.drive("verify", self.pub, ok, sig2)[0], 0)

    def test_load_verified(self):
        pub, js, sig = self.fixture()
        rc, out = self.drive("load-verified", js, sig, pub)
        self.assertEqual(rc, 0)
        self.assertEqual(out, {k: str(v) for k, v in FIXTURE_FIELDS})
        # signature checked before parsing: garbage + bad signature -> -2, not -3
        self.assertEqual(self.drive("load-verified", self.put("g.json", b"garbage"), sig, pub)[0], -2)
        # well signed but not canonical -> -3
        nc, ncsig = self.signed("nc.json", FIXTURE_JSON.replace(b"\n", b"\r\n"))
        self.assertEqual(self.drive("load-verified", nc, ncsig, self.pub)[0], -3)
        # wrong sizes of key or signature files, missing files, oversize json -> -1
        self.assertEqual(self.drive("load-verified", js, sig, self.put("p31", bytes(31)))[0], -1)
        self.assertEqual(self.drive("load-verified", js, sig, self.put("p33", bytes(33)))[0], -1)
        self.assertEqual(self.drive("load-verified", js, self.put("s65", bytes(65)), pub)[0], -1)
        self.assertEqual(self.drive("load-verified", js, self.p("none"), pub)[0], -1)
        big, bigsig = self.signed("big.json", FIXTURE_JSON + b" " * (64 * 1024))
        self.assertEqual(self.drive("load-verified", big, bigsig, self.pub)[0], -1)


class OpenRegularTest(Base):
    def test_open_regular(self):
        reg = self.put("reg", b"x")
        os.symlink(reg, self.p("link"))
        os.mkfifo(self.p("fifo"))
        os.mkdir(self.p("dir"))
        self.assertEqual(self.drive("open-regular", reg)[0], 0)
        for name in ("link", "fifo", "dir", "missing"):
            self.assertEqual(self.drive("open-regular", self.p(name))[0], -1, name)
        # sha256_file follows links (by-name partitions) but never opens a FIFO
        self.assertEqual(self.drive("sha256", self.p("link"), "-1")[1].get("sha256"), hashlib.sha256(b"x").hexdigest())
        self.assertEqual(self.drive("sha256", self.p("fifo"), "-1")[0], -1)
        self.assertEqual(self.drive("sha256", self.p("dir"), "-1")[0], -1)

    def test_load_verified_refuses_links_and_fifos(self):
        js = self.put("ota.json", FIXTURE_JSON)
        sig = self.put("ota.json.sig", bytes.fromhex(FIXTURE_SIG))
        pub = self.put("pub", bytes.fromhex(FIXTURE_PUB))
        self.assertEqual(self.drive("load-verified", js, sig, pub)[0], 0)
        os.symlink(js, self.p("js-link"))
        self.assertEqual(self.drive("load-verified", self.p("js-link"), sig, pub)[0], -1)
        os.mkfifo(self.p("sig-fifo"))
        self.assertEqual(self.drive("load-verified", js, self.p("sig-fifo"), pub)[0], -1)


class Sha256Test(Base):
    def test_sha256_file(self):
        for n in (0, 1, 55, 56, 63, 64, 65, 119, 120, 1000, (1 << 20) + 7, 3 << 20):
            data = os.urandom(n)
            path = self.put("f", data)
            rc, out = self.drive("sha256", path, "-1")
            self.assertEqual((rc, out.get("sha256")), (0, hashlib.sha256(data).hexdigest()), n)
            if n:
                k = n // 2
                rc, out = self.drive("sha256", path, str(k))
                self.assertEqual((rc, out.get("sha256")), (0, hashlib.sha256(data[:k]).hexdigest()), n)
            rc, out = self.drive("sha256", path, str(n))
            self.assertEqual((rc, out.get("sha256")), (0, hashlib.sha256(data).hexdigest()), n)
            rc, out = self.drive("sha256", path, str(n + 1))
            self.assertEqual((rc, out), (-1, {}), n)          # shorter than the limit
        self.assertEqual(self.drive("sha256", self.p("missing"), "-1")[0], -1)


# ======================================================================== part 2: chroma-ota

import fcntl, stat, struct, time, zlib

MSTAR = os.path.join(REPO, "tools", "mstar-pack.py")
CHECK_TXT = os.path.join(REPO, "tools", "fallback", "chroma_check.txt")
TEST_SYS = 4 * 1024 * 1024
RB_BOOT = 65536
NEW_BOOT = 49152
TPL_SIZE = 0x5020
MARGIN = 524288000
BYNAME = "dev/block/platform/mstar_mci.0/by-name"
CONTROL = {"props", "free", "fiemap", "powerctl", "setprops", "3rd_rw-sectors", "cache-ro", "cache-free"}
FIEMAP_PHYS = 0x1234000


def boot_image(kernel=30000, ramdisk=20000, page=2048, version=1, second=0, dtbo=0, dtb=0, magic=b"ANDROID!"):
    """an Android boot image (header v0-2): header page, then each part padded to the page size"""
    hdr = bytearray(page if page >= 1664 else 1664)
    hdr[:8] = magic
    struct.pack_into("<8I", hdr, 8, kernel, 0x80008000, ramdisk, 0x81000000, second, 0x80F00000, 0x80000100, page)
    struct.pack_into("<I", hdr, 40, version)
    if version >= 1:
        struct.pack_into("<IQI", hdr, 1632, dtbo, 0, 1660 if version == 2 else 1648)
    if version == 2:
        struct.pack_into("<IQ", hdr, 1648, dtb, 0x83000000)
    rnd = lambda n: -(-n // page) * page if page else n
    body = sum(rnd(n) for n in (kernel, ramdisk, second) + ((dtbo,) if version >= 1 else ()) +
               ((dtb,) if version == 2 else ()))
    return bytes(hdr[:page]) + os.urandom(body)


def boot_part(img, size=2 * 65536):
    """the boot partition: the image, then other bytes up to the partition's size"""
    assert len(img) <= size
    return img + os.urandom(size - len(img))


def check_text():
    with open(CHECK_TXT, "rb") as f:
        t = f.read().decode()
    assert t.endswith("\n") and t.count("\n") == 1
    return t[:-1]


def helper_env():
    return {"bootdelay": "0", "bootcmd": "run chroma_check; bootm 0x25000000", "chroma_check": check_text(),
            "chroma_cid": "62", "upgrade_mode": "usb", "MstarUpgrade_complete": "1",
            "OadUpgradeStatus": "OK", "chroma_armed": "0", "baudrate": "115200"}


def mpool_bytes(env):
    data = bytearray(b"\xa5" * MPOOL_SIZE)
    blk = mboot_env.build(env)
    data[OFF1:OFF1 + SIZE] = blk
    data[OFF2:OFF2 + SIZE] = blk
    return bytes(data)


def hexsha(b):
    return hashlib.sha256(b).hexdigest()


def footer_ok(d):
    h = d[:0x4000]
    return d[0x5000:] == b"12345678" + struct.pack("<II", zlib.crc32(h), zlib.crc32(d[0x4000:0x5000])) + h[:16]


class HelperBase(unittest.TestCase):
    """chroma-ota on a fake root: by-name partitions, /system/etc/chroma, /data/chroma/ota, 3rd_rw."""
    helper_cmd = None
    system_size = TEST_SYS

    @classmethod
    def build_helper(cls, out, defines):
        srcs = [os.path.join(OTA, n) for n in ("chroma-ota.c", "ota-env.c", "ota-manifest.c")]
        w = subprocess.run(["cc", "-DHOST_TEST", *defines, "-Wall", "-Wextra", "-fsyntax-only", *srcs],
                           capture_output=True, text=True)
        r = subprocess.run(["cc", "-DHOST_TEST", *defines, "-O2", "-w", "-o", out, *srcs,
                            os.path.join(OTA, "tweetnacl.c")], capture_output=True, text=True)
        if r.returncode:
            raise RuntimeError(r.stderr)
        return w.stderr

    @classmethod
    def mstar(cls, mode, out, boot, dry=False):
        subprocess.run(["python3", MSTAR, mode, out, "--system-size", str(cls.system_size),
                        "--boot-size", str(boot)] + (["--dry"] if dry else []), check=True, capture_output=True)
        with open(out, "rb") as f:
            return f.read()

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp(prefix="chroma-ota-h-")
        cls.helper = os.path.join(cls.tmp, "chroma-ota")
        defs = [] if cls.system_size == 1887436800 else ["-DOTA_TEST_SYSTEM_SIZE=%d" % cls.system_size]
        cls.warnings = cls.build_helper(cls.helper, defs)
        cls.sign = os.path.join(cls.tmp, "ota-sign")
        subprocess.run(["cc", "-O2", "-w", "-o", cls.sign, os.path.join(OTA, "ota-sign.c"),
                        os.path.join(OTA, "tweetnacl.c")], check=True)
        # throwaway test key in the temp dir only
        cls.priv, cls.pubf = os.path.join(cls.tmp, "t.priv"), os.path.join(cls.tmp, "t.pub")
        subprocess.run([cls.sign, "keygen", cls.priv, cls.pubf], check=True, capture_output=True)
        with open(cls.pubf, "rb") as f:
            cls.pub = f.read()
        cls.tpl = cls.mstar("ota-apply", os.path.join(cls.tmp, "apply.bin"), NEW_BOOT)
        cls.tpl_dry = cls.mstar("ota-apply", os.path.join(cls.tmp, "apply-dry.bin"), NEW_BOOT, dry=True)
        cls.rb = cls.mstar("ota-rollback", os.path.join(cls.tmp, "rb.bin"), RB_BOOT)
        cls.sys_img = cls.big_file("new-system.img", cls.system_size, b"N")
        cls.boot_img = os.urandom(NEW_BOOT)
        cls.rel = cls.release("1.2.0", 5, 1, cls.sys_img, cls.boot_img, cls.tpl)
        cls.old_sys = cls.big_file("old-system.img", cls.system_size, b"O")
        cls.rel_old = cls.release("1.1.0", 4, 1, cls.old_sys, os.urandom(NEW_BOOT), cls.tpl)
        cls.rel_min3 = cls.release("1.2.0", 5, 3, cls.sys_img, cls.boot_img, cls.tpl)
        cls.rel_dry = cls.release("1.2.0", 5, 1, cls.sys_img, cls.boot_img, cls.tpl_dry)
        cls.rel_six = cls.release("1.3.0", 6, 1, cls.sys_img, cls.boot_img, cls.tpl)
        cls.rel_big = cls.release("1.2.0", 1000000000, 1, cls.sys_img, cls.boot_img, cls.tpl)
        cls.rb_small = cls.mstar("ota-rollback", os.path.join(cls.tmp, "rb-small.bin"), NEW_BOOT - 1024)

    @classmethod
    def big_file(cls, name, size, tag):
        """a file of size bytes: mostly zeros (sparse), a marker every MiB so partitions differ"""
        path = os.path.join(cls.tmp, name)
        with open(path, "wb") as f:
            f.truncate(size)
            for off in range(0, size, 1 << 20):
                f.seek(off)
                f.write(tag + os.urandom(31))
        return path

    @classmethod
    def file_sha(cls, path):
        h = hashlib.sha256()
        with open(path, "rb") as f:
            for b in iter(lambda: f.read(1 << 20), b""):
                h.update(b)
        return h.hexdigest()

    @classmethod
    def release(cls, version, serial, min_serial, sys_path, boot, tpl):
        fields = [("format", 1), ("version", version), ("serial", serial), ("min_serial", min_serial),
                  ("notes_url", "https://github.com/nipmarsh/VavaChroma/releases/download/v%s/notes.txt" % version),
                  ("system_file", "system-%s.img.gz" % version), ("system_gz_size", 1000),
                  ("system_gz_sha256", "a" * 64), ("system_size", cls.system_size),
                  ("system_sha256", cls.file_sha(sys_path)),
                  ("boot_file", "boot-%s.img.gz" % version), ("boot_gz_size", 1000), ("boot_gz_sha256", "b" * 64),
                  ("boot_size", len(boot)), ("boot_sha256", hexsha(boot)),
                  ("apply_file", "ota-apply-%s.bin" % version), ("apply_size", len(tpl)),
                  ("apply_sha256", hexsha(tpl))]
        js = canonical(fields)
        d = tempfile.mkdtemp(prefix="rel-", dir=cls.tmp)
        jp = os.path.join(d, "ota.json")
        with open(jp, "wb") as f:
            f.write(js)
        subprocess.run([cls.sign, "sign", cls.priv, jp, jp + ".sig"], check=True)
        with open(jp + ".sig", "rb") as f:
            sig = f.read()
        return {"ota.json": js, "ota.json.sig": sig, "system.img": sys_path, "boot.img": boot,
                "ota-apply.bin": tpl}

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    # ---------------------------------------------------------------- fake root

    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="root-", dir=self.tmp)
        r = self.root
        for d in (BYNAME, "system/etc/chroma", "data/data/org.prism.projector", "data/vendor/3rd_rw/upgrade"):
            os.makedirs(os.path.join(r, d))
        os.makedirs(self.p("data/chroma/ota"))
        os.chmod(self.p("data/chroma"), 0o711)
        os.chmod(self.p("data/chroma/ota"), 0o711)
        self.put("data/chroma/bootok", b"b")
        os.makedirs(self.p("data/chroma/ota/incoming"), 0o700)
        self.put(BYNAME + "/MPOOL", mpool_bytes(helper_env()))
        shutil.copyfile(self.big_file("sys-part-%s" % os.path.basename(r), self.system_size, b"S"),
                        self.p(BYNAME + "/system"))
        os.remove(os.path.join(self.tmp, "sys-part-%s" % os.path.basename(r)))
        self.put(BYNAME + "/boot", boot_part(boot_image()))       # 53,248 bytes: fits the 65,536 of rb_boot
        self.put("system/etc/chroma/ota-pub.bin", self.pub)
        self.put("system/etc/chroma/ota-rollback.bin", self.rb)
        self.put("props", b"ro.chroma.ota.serial=4\nro.chroma.version=1.1.0\n")
        self.put("free", b"%d\n" % (64 << 30))
        self.put("fiemap", b"%d 24576 1\n" % FIEMAP_PHYS)
        self.put("3rd_rw-sectors", b"262144\n")
        self.incoming(self.rel)
        self.before = self.snapshot()

    def tearDown(self):
        # test_never_writes_other_partitions, for every test: outside data/ only the two MPOOL env blocks
        # may change; under 3rd_rw only upgrade/MTKUpgrade.bin may appear
        after = self.snapshot()
        for name, h in self.before["outside"].items():
            self.assertIn(name, after["outside"])
            if name != BYNAME + "/MPOOL":
                self.assertEqual(after["outside"][name], h, name)
        self.assertEqual(set(after["outside"]), set(self.before["outside"]))
        with open(self.p(BYNAME + "/MPOOL"), "rb") as f:
            mp = f.read()
        self.assertEqual(hexsha(mp[:OFF1]), self.before["mp_head"])
        self.assertEqual(hexsha(mp[OFF1 + SIZE:OFF2]), self.before["mp_mid"])
        self.assertEqual(hexsha(mp[OFF2 + SIZE:]), self.before["mp_tail"])
        self.assertEqual(mp[OFF1:OFF1 + SIZE], mp[OFF2:OFF2 + SIZE])
        self.assertTrue(set(after["rw"]) <= set(self.before["rw"]) | {"upgrade/MTKUpgrade.bin"}, after["rw"])

    def snapshot(self):
        out, rw = {}, {}
        for dp, dns, fns in os.walk(self.root):
            for fn in fns:
                full = os.path.join(dp, fn)
                rel = os.path.relpath(full, self.root)
                if rel.startswith("data/vendor/3rd_rw/"):
                    rw[rel[len("data/vendor/3rd_rw/"):]] = 1
                elif (not rel.startswith(("data/", "cache/chroma/", "proc/")) and rel not in CONTROL and
                      not os.path.islink(full)):     # erase writes /cache/chroma (EraseTest checks it)
                    out[rel] = self.file_sha(full)
        with open(self.p(BYNAME + "/MPOOL"), "rb") as f:
            mp = f.read()
        return {"outside": out, "rw": rw, "mp_head": hexsha(mp[:OFF1]), "mp_mid": hexsha(mp[OFF1 + SIZE:OFF2]),
                "mp_tail": hexsha(mp[OFF2 + SIZE:])}

    def p(self, rel):
        return os.path.join(self.root, rel)

    def put(self, rel, data, mode=None):
        with open(self.p(rel), "wb") as f:
            f.write(data)
        if mode is not None:
            os.chmod(self.p(rel), mode)

    def read(self, rel):
        with open(self.p(rel), "rb") as f:
            return f.read()

    def incoming(self, rel, ready=True):
        for name, v in rel.items():
            dst = self.p("data/chroma/ota/incoming/" + name)
            if isinstance(v, str):
                shutil.copyfile(v, dst)
            else:
                with open(dst, "wb") as f:
                    f.write(v)
        if ready:
            self.put("data/chroma/ota/incoming/READY", b"")

    def request(self, cmd):
        self.put("data/chroma/ota/incoming/REQUEST", cmd.encode() + b"\n", 0o600)

    def run_helper(self, cmd, request=True, rc=0, kill_at=None, extra=None):
        if request and cmd != "booted":
            self.request(cmd)
        env = {"CHROMA_OTA_ROOT": self.root, **(extra or {})}
        if kill_at:
            env["CHROMA_OTA_KILL_AT"] = kill_at
            rc = 137
        r = subprocess.run([self.helper, cmd], env=env, capture_output=True, text=True)
        self.assertEqual(r.returncode, rc, r.stderr)
        self.last_stderr = r.stderr
        return r

    def status(self):
        try:
            return self.read("data/chroma/ota/status").decode()
        except FileNotFoundError:
            return None

    def exists(self, rel):
        return os.path.lexists(self.p(rel))

    def env(self):
        mp = self.read(BYNAME + "/MPOOL")
        return mboot_env.parse(mp[OFF1:OFF1 + SIZE])

    def set_env(self, env):
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        blk = mboot_env.build(env)
        mp[OFF1:OFF1 + SIZE] = blk
        mp[OFF2:OFF2 + SIZE] = blk
        self.put(BYNAME + "/MPOOL", bytes(mp))

    def mboot_ran(self, marker="done", serial=5, complete=True):
        """MBOOT ran the apply script up to its marker (chroma_ota); this start runs the system of serial. On done
        the script swapped MTKUpgrade.bin to the rollback script and cleared MBOOT's request in the same save
        (upgrade_mode null, MstarUpgrade_complete 1, OadUpgradeStatus finish; mstar-pack.py ota_script)."""
        self.set_env({**self.env(), "chroma_ota": marker,
                      **({"MstarUpgrade_complete": "1", "upgrade_mode": "null", "OadUpgradeStatus": "finish"}
                         if marker == "done" and complete else {})})
        if marker == "done":
            self.put("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin", self.rb)
        self.put("props", b"ro.chroma.ota.serial=%d\n" % serial)

    def fallback_rolled(self, marker="ota-rb-done", serial=4):
        """chroma_check counted xxx while armed: chroma_armed 0, upgrade_mode oad, MstarUpgrade_complete 0,
        OadUpgradeStatus emptied, then MBOOT ran the rollback script (MTKUpgrade.bin) up to its marker; its end clears
        the request (upgrade_mode null, MstarUpgrade_complete 1, OadUpgradeStatus finish; mstar-pack.py ota_script).
        This start runs the system of serial."""
        env = {**self.env(), "chroma_armed": "0", "chroma_restore": marker}
        env.pop("OadUpgradeStatus", None)
        if marker == "ota-rb-done":
            env.update({"upgrade_mode": "null", "MstarUpgrade_complete": "1", "OadUpgradeStatus": "finish"})
        else:
            env.update({"upgrade_mode": "oad", "MstarUpgrade_complete": "0"})
        self.set_env(env)
        self.put("props", b"ro.chroma.ota.serial=%d\n" % serial)

    def staged(self):
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)

    def applied(self):
        self.staged()
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)


class StageTest(HelperBase):
    def test_build_has_no_warnings(self):
        self.assertEqual(self.warnings.strip(), "")

    def test_no_forbidden_words(self):
        with open(os.path.join(OTA, "chroma-ota.c")) as f:
            src = f.read()
        for w in ("RecoverySystem", "otaPath", "--update_package"):
            self.assertNotIn(w, src)

    def test_stage_happy_path(self):
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
        rb = "data/chroma/ota/rollback/"
        self.assertEqual(self.file_sha(self.p(rb + "system.img")), self.file_sha(self.p(BYNAME + "/system")))
        self.assertEqual(self.read(rb + "boot.img"), self.read(BYNAME + "/boot")[:RB_BOOT])
        self.assertEqual(self.read(rb + "ota-rb.bin"), self.rb)
        self.assertEqual(self.read(rb + "SHA256").decode(),
                         "%s  system.img\n%s  boot.img\n%s  ota-rb.bin\n" % (
                             self.file_sha(self.p(rb + "system.img")), hexsha(self.read(rb + "boot.img")),
                             hexsha(self.rb)))
        self.assertEqual(os.listdir(self.p("data/chroma/ota/incoming")), [])     # files, READY, REQUEST taken
        for name in ("ota.json", "ota.json.sig", "boot.img", "ota-apply.bin"):
            self.assertEqual(self.read("data/chroma/ota/staged/" + name),
                             self.rel[name] if not isinstance(self.rel[name], str) else open(self.rel[name], "rb").read())
            self.assertEqual(stat.S_IMODE(os.stat(self.p("data/chroma/ota/staged/" + name)).st_mode), 0o600)
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/chroma/ota/staged")).st_mode), 0o700)
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/chroma/ota/status")).st_mode), 0o644)
        self.assertEqual(self.read("setprops"), b"sys.chroma.ota=idle\nsys.chroma.ota=idle\n")
        self.assertEqual(self.env(), helper_env())          # stage never writes the env
        # the parents are never loosened
        for d in ("data/chroma", "data/chroma/ota"):
            self.assertEqual(stat.S_IMODE(os.stat(self.p(d)).st_mode), 0o711)
        self.assertFalse(self.exists("powerctl"))

    def test_stage_writes_staging_first(self):
        # the rollback copy cannot be made (system partition too small): STAGING was written before
        self.put(BYNAME + "/system", b"x" * 512)
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 partition\n")
        self.assertIn("status STAGING 5", self.read("data/chroma/ota/log").decode())

    def test_stage_bad_signature_deletes(self):
        sig = bytearray(self.rel["ota.json.sig"])
        sig[10] ^= 1
        self.put("data/chroma/ota/incoming/ota.json.sig", bytes(sig))
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertFalse(self.exists("data/chroma/ota/rollback"))

    def test_stage_wrong_key_refused(self):
        self.put("system/etc/chroma/ota-pub.bin", bytes.fromhex(FIXTURE_PUB))
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_stage_mixed_release_refused(self):
        # Review Focus 2: manifest of 1.2.0, images of 1.1.0
        mixed = dict(self.rel_old)
        mixed["ota.json"], mixed["ota.json.sig"] = self.rel["ota.json"], self.rel["ota.json.sig"]
        self.incoming(mixed)
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 5\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertFalse(self.exists("data/chroma/ota/rollback"))
        self.assertEqual(self.env(), helper_env())

    def test_stage_missing_file_refused(self):
        os.remove(self.p("data/chroma/ota/incoming/boot.img"))
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_stage_link_or_hardlink_refused(self):
        inc = self.p("data/chroma/ota/incoming/")
        os.remove(inc + "boot.img")
        self.put("data/elsewhere", self.boot_img)
        os.symlink(self.p("data/elsewhere"), inc + "boot.img")
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.assertEqual(self.read("data/elsewhere"), self.boot_img)
        self.incoming(self.rel)
        os.remove(inc + "boot.img")
        os.link(self.p("data/elsewhere"), inc + "boot.img")
        os.chmod(self.p("data/elsewhere"), 0o644)
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/elsewhere")).st_mode), 0o644)   # not touched

    def test_stage_not_newer(self):
        self.put("props", b"ro.chroma.ota.serial=5\n")
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "NOT_NEWER 5\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_stage_too_old(self):
        self.incoming(self.rel_min3)
        self.put("props", b"ro.chroma.ota.serial=2\n")
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 too_old\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_stage_no_serial_prop(self):
        self.put("props", b"ro.chroma.version=1.1.0\n")
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 no_serial\n")

    def test_stage_dry_template_refused(self):
        self.incoming(self.rel_dry)
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 template\n")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_stage_dry_rollback_script_refused(self):
        self.put("system/etc/chroma/ota-rollback.bin",
                 self.mstar("ota-rollback", os.path.join(self.root, "rbdry"), RB_BOOT, dry=True))
        os.remove(os.path.join(self.root, "rbdry"))
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 rollback_script\n")
        self.assertFalse(self.exists("data/chroma/ota/rollback"))

    def test_stage_no_space_keeps_download(self):
        # Review Focus 3
        free = 100 * 1024 * 1024
        self.put("free", b"%d\n" % free)
        self.run_helper("stage")
        need = self.system_size + RB_BOOT + TPL_SIZE + MARGIN
        self.assertEqual(self.status(), "NO_SPACE 5 %d\n" % (need - free))
        self.assertEqual(sorted(os.listdir(self.p("data/chroma/ota/staged"))),
                         sorted(["ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin"]))
        self.assertFalse(self.exists("data/chroma/ota/rollback/system.img"))
        # the screen sends stage again (no READY): staged again from staged/ once there is room
        self.put("free", b"%d\n" % (64 << 30))
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))

    def test_stage_without_ready_does_nothing(self):
        os.remove(self.p("data/chroma/ota/incoming/READY"))
        self.run_helper("stage")
        self.assertIsNone(self.status())
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertTrue(self.exists("data/chroma/ota/incoming/system.img"))

    def test_doorbell_without_request_ignored(self):
        cases = [None, b"apply\n", b"stage", b"stage\n\n", b"STAGE\n"]
        for content in cases:
            with self.subTest(content=content):
                if content is not None:
                    self.put("data/chroma/ota/incoming/REQUEST", content, 0o600)
                self.run_helper("stage", request=False)
                self.assertIsNone(self.status())
                self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))
                self.assertFalse(self.exists("data/chroma/ota/staged"))
                if content is not None:
                    self.assertTrue(self.exists("data/chroma/ota/incoming/REQUEST"))
                    os.remove(self.p("data/chroma/ota/incoming/REQUEST"))

    def test_doorbell_request_mode_link_tmp_refused(self):
        inc = "data/chroma/ota/incoming/"
        self.put(inc + "REQUEST", b"stage\n", 0o644)
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())
        os.remove(self.p(inc + "REQUEST"))
        self.put("data/req", b"stage\n", 0o600)
        os.symlink(self.p("data/req"), self.p(inc + "REQUEST"))
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())
        self.assertTrue(self.exists("data/req"))
        os.remove(self.p(inc + "REQUEST"))
        self.put(inc + "REQUEST.tmp", b"stage\n", 0o600)
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())
        self.assertTrue(self.exists(inc + "REQUEST.tmp"))
        os.remove(self.p(inc + "REQUEST.tmp"))
        # incoming/ not owned like Prism's data folder: refused (the test owns both, so check via a link)
        shutil.rmtree(self.p(inc))
        os.makedirs(self.p("data/other"))
        os.symlink(self.p("data/other"), self.p(inc[:-1]))
        self.put("data/other/REQUEST", b"stage\n", 0o600)
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())

    def test_doorbell_stale_request_removed(self):
        self.request("stage")
        old = os.path.getmtime(self.p("data/chroma/ota/incoming/REQUEST")) - 301
        os.utime(self.p("data/chroma/ota/incoming/REQUEST"), (old, old))
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())
        self.assertFalse(self.exists("data/chroma/ota/incoming/REQUEST"))
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertIn("older than 5 minutes", self.read("data/chroma/ota/log").decode())
        self.request("stage")                     # a fresh one is taken
        self.run_helper("stage", request=False)
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_request_files_never_staged(self):
        self.put("data/chroma/ota/incoming/REQUEST.tmp", b"apply\n", 0o600)
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertEqual(os.listdir(self.p("data/chroma/ota/incoming")), ["REQUEST.tmp"])
        self.assertEqual(sorted(os.listdir(self.p("data/chroma/ota/staged"))),
                         sorted(["ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin"]))

    def test_ota_dir_not_root_safe_refused(self):
        os.chmod(self.p("data/chroma/ota"), 0o777)
        self.run_helper("stage", rc=1)
        self.assertIsNone(self.status())
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        os.chmod(self.p("data/chroma/ota"), 0o711)

    def test_stage_refused_while_pending(self):
        self.put("data/chroma/ota/pending", b"4 1.1.0 1\n")
        os.makedirs(self.p("data/chroma/ota/rollback"))
        self.put("data/chroma/ota/rollback/system.img", b"keep")
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 0 pending\n")
        self.assertEqual(self.read("data/chroma/ota/rollback/system.img"), b"keep")
        self.assertFalse(self.exists("data/chroma/ota/staged"))

    def test_clear(self):
        self.staged()
        self.incoming(self.rel)
        self.run_helper("clear")
        self.assertEqual(self.status(), "IDLE\n")
        self.assertEqual(os.listdir(self.p("data/chroma/ota/incoming")), [])
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertFalse(self.exists("data/chroma/ota/rollback"))

    def test_clear_keeps_rollback_while_pending(self):
        self.applied()
        self.run_helper("clear")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))


class ApplyTest(HelperBase):
    def expected_env(self):
        env = helper_env()
        env["upgrade_mode"] = "oad"
        env["MstarUpgrade_complete"] = "0"
        env.pop("OadUpgradeStatus")
        env["chroma_armed"] = "1"
        env.pop("chroma_fail", None)
        return env

    def test_apply_happy_path(self):
        self.staged()
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        final = self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin")
        self.assertEqual(len(final), TPL_SIZE)
        pos = self.tpl.find(b"0xSSSSSSSS")
        self.assertEqual(self.tpl.count(b"0xSSSSSSSS"), 1)
        allowed = set(range(pos + 2, pos + 10)) | set(range(0x5008, 0x5020))
        diff = {i for i in range(TPL_SIZE) if final[i] != self.tpl[i]}
        self.assertTrue(diff <= allowed, sorted(diff - allowed))
        self.assertEqual(final[pos:pos + 10], b"0x%08x" % (FIEMAP_PHYS // 512))
        self.assertTrue(footer_ok(final))
        self.assertEqual(self.env(), self.expected_env())
        self.assertEqual(self.read("powerctl"), b"reboot,ota")
        self.assertEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 0\n")
        self.assertEqual(self.read("data/chroma/ota/oad-allow").decode(),
                         "%s  MTKUpgrade.bin\n%s  ota-rb.bin\n" % (hexsha(final), hexsha(self.rb)))

    def test_apply_needs_staged_status(self):
        self.staged()
        self.put("data/chroma/ota/status", b"STAGING 5\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "STAGING 5\n")
        self.assertFalse(self.exists("powerctl"))
        self.assertEqual(self.env(), helper_env())

    def refuse_apply(self, want, restore=None):
        self.put("data/chroma/ota/status", b"STAGED 5 1.2.0\n")
        mp = self.read(BYNAME + "/MPOOL")
        self.run_helper("apply")
        self.assertEqual(self.status(), want, self.last_stderr)
        self.assertEqual(self.read(BYNAME + "/MPOOL"), mp)
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
        self.assertFalse(self.exists("data/chroma/ota/pending"))
        self.assertFalse(self.exists("data/chroma/ota/oad-allow"))
        self.assertFalse(self.exists("powerctl"))
        # a final refusal: the space goes back (review I3 ruling); stage the release again for the next case
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertFalse(self.exists("data/chroma/ota/rollback"))
        if restore:
            restore()                       # stage checks the fallback too (fix wave I4)
        self.incoming(self.rel)
        self.staged()

    def test_apply_refuses_without_fallback(self):
        self.staged()
        bad_check = check_text()
        bad_check = bad_check[:-1] + chr(ord(bad_check[-1]) ^ 1)
        for name, change in (("check", {"chroma_check": bad_check}),
                             ("check+lf", {"chroma_check": check_text() + "\n"}),
                             ("bootcmd", {"bootcmd": "bootm 0x25000000"}),
                             ("bootcmd2", {"bootcmd": "run chroma_check;bootm 0x25000000"})):
            with self.subTest(name):
                self.set_env({**helper_env(), **change})
                self.refuse_apply("REFUSED 5 fallback\n", lambda: self.set_env(helper_env()))
        self.set_env(helper_env())
        os.remove(self.p("data/chroma/bootok"))
        self.refuse_apply("REFUSED 5 fallback\n", lambda: self.put("data/chroma/bootok", b"b"))
        env = helper_env()
        env.pop("chroma_check")
        self.set_env(env)
        self.refuse_apply("REFUSED 5 fallback\n", lambda: self.set_env(helper_env()))
        self.set_env({**helper_env(), "chroma_fail": ""})     # empty value counts as empty
        self.put("data/chroma/ota/status", b"STAGED 5 1.2.0\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    def test_apply_refuses_fragmented(self):
        self.staged()
        self.put("fiemap", b"%d 8192 0\n%d 16384 1\n" % (FIEMAP_PHYS, FIEMAP_PHYS + 65536))
        self.refuse_apply("REFUSED 5 fragmented\n")
        for line in (b"%d 24576 2049\n" % FIEMAP_PHYS,      # unwritten
                     b"%d 24576 5\n" % FIEMAP_PHYS,         # delalloc
                     b"%d 24576 129\n" % FIEMAP_PHYS,       # encrypted
                     b"%d 16384 1\n" % FIEMAP_PHYS,         # shorter than the swap
                     b"%d 24576 1\n" % (FIEMAP_PHYS + 100)):  # not on a sector
            with self.subTest(line):
                self.put("fiemap", line)
                self.refuse_apply("REFUSED 5 fragmented\n")

    def test_apply_sector_inside_partition(self):
        self.staged()
        self.put("3rd_rw-sectors", b"%d\n" % (FIEMAP_PHYS // 512 + 40))
        self.refuse_apply("REFUSED 5 partition\n")
        self.put("3rd_rw-sectors", b"%d\n" % (FIEMAP_PHYS // 512 + 41))
        self.put("data/chroma/ota/status", b"STAGED 5 1.2.0\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    def test_apply_refuses_other_upgrade_files(self):
        self.staged()
        self.put("data/vendor/3rd_rw/upgrade/MstarUpgrade.bin", b"vava")
        self.before = self.snapshot()
        mp = self.read(BYNAME + "/MPOOL")
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 oad_busy\n")
        self.assertEqual(self.read(BYNAME + "/MPOOL"), mp)
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), ["MstarUpgrade.bin"])

    def test_apply_rechecks_after_stage(self):
        self.staged()
        with open(self.p("data/chroma/ota/staged/system.img"), "r+b") as f:
            f.seek(12345)
            b = f.read(1)
            f.seek(12345)
            f.write(bytes([b[0] ^ 1]))
        self.refuse_apply("VERIFY_FAILED 5\n")     # staged/ and rollback/ removal checked inside

    def test_apply_rechecks_rollback(self):
        self.staged()
        with open(self.p("data/chroma/ota/rollback/boot.img"), "r+b") as f:
            f.write(b"\0\1")
        self.refuse_apply("REFUSED 5 rollback\n")

    def test_apply_second_trigger_ignored(self):
        # Review Focus 4: a run holds the lock -> the second exits at once, nothing changes
        self.staged()
        status = self.status()
        mp = self.read(BYNAME + "/MPOOL")
        with open(self.p("data/chroma/ota/.lock"), "a") as lk:
            fcntl.flock(lk, fcntl.LOCK_EX)
            self.run_helper("apply")
        self.assertEqual(self.status(), status)
        self.assertEqual(self.read(BYNAME + "/MPOOL"), mp)
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
        self.assertFalse(self.exists("powerctl"))
        self.assertTrue(self.exists("data/chroma/ota/incoming/REQUEST"))   # not taken

    def test_apply_twice_asks_restart_again(self):
        # armed, no restart came: everything is checked again, nothing rewritten, the restart asked again
        self.applied()
        mp = self.read(BYNAME + "/MPOOL")
        mtk = self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin")
        os.remove(self.p("powerctl"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")
        self.assertEqual(self.read(BYNAME + "/MPOOL"), mp)
        self.assertEqual(self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"), mtk)
        self.assertEqual(self.read("powerctl"), b"reboot,ota")

    def test_apply_refuses_upgrade_dir_writable_by_apps(self):
        self.staged()
        for rel, mode in (("data/vendor/3rd_rw/upgrade", 0o777), ("data/vendor/3rd_rw/upgrade", 0o703),
                          ("data/vendor/3rd_rw", 0o757)):
            with self.subTest(rel=rel, mode=oct(mode)):
                os.chmod(self.p(rel), mode)
                self.refuse_apply("REFUSED 5 upgrade_dir\n")
                os.chmod(self.p(rel), 0o755)
        os.chmod(self.p("data/vendor/3rd_rw/upgrade"), 0o775)    # group root's (here: the test's own group)
        self.put("data/chroma/ota/status", b"STAGED 5 1.2.0\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    def test_booted_leaves_unsafe_upgrade_dir_alone(self):
        self.applied()
        os.chmod(self.p("data/vendor/3rd_rw/upgrade"), 0o777)
        self.mboot_ran()
        self.run_helper("booted")
        self.run_helper("booted")
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), ["MTKUpgrade.bin"])
        os.chmod(self.p("data/vendor/3rd_rw/upgrade"), 0o755)


class BootedTest(HelperBase):
    def test_booted_first_and_second_good_start(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.env()["chroma_armed"], "1")      # I3: the fallback stays armed until the 2nd start
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.assertEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 1\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")             # R10: the next release can be staged
        self.assertEqual(self.env()["chroma_armed"], "0")
        self.assertEqual(self.env()["upgrade_mode"], "null")   # the script's own end value, left as it is
        for gone in ("rollback", "oad-allow", "pending", "staged"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])

    def test_booted_rolled_back(self):
        self.applied()
        self.fallback_rolled()
        self.run_helper("booted")
        self.assertEqual(self.status(), "ROLLED_BACK 5\n")
        self.assertEqual(self.env()["chroma_armed"], "0")
        for gone in ("staged", "pending", "oad-allow", "rollback"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)

    def test_booted_install_failed(self):
        self.applied()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_FAILED 5\n")
        self.assertEqual(self.env()["chroma_armed"], "0")
        for gone in ("staged", "pending", "oad-allow", "rollback"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)

    def test_booted_without_pending_changes_nothing(self):
        self.run_helper("booted")
        self.assertIsNone(self.status())
        self.assertEqual(self.env(), helper_env())

    def test_booted_makes_incoming(self):
        shutil.rmtree(self.p("data/chroma/ota/incoming"))
        self.run_helper("booted")
        st = os.lstat(self.p("data/chroma/ota/incoming"))
        prism = os.stat(self.p("data/data/org.prism.projector"))
        self.assertTrue(stat.S_ISDIR(st.st_mode))
        self.assertEqual((st.st_uid, stat.S_IMODE(st.st_mode)), (prism.st_uid, 0o700))
        # a link in its place is replaced by a folder; the link target is left alone
        shutil.rmtree(self.p("data/chroma/ota/incoming"))
        os.makedirs(self.p("data/target"))
        os.chmod(self.p("data/target"), 0o755)
        os.symlink(self.p("data/target"), self.p("data/chroma/ota/incoming"))
        self.run_helper("booted")
        self.assertFalse(os.path.islink(self.p("data/chroma/ota/incoming")))
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/target")).st_mode), 0o755)
        for d in ("data/chroma", "data/chroma/ota"):
            self.assertEqual(stat.S_IMODE(os.stat(self.p(d)).st_mode), 0o711)


class KillTest(HelperBase):
    """the helper stopped (SIGKILL, e.g. ctl.stop from an app) at each step; the next run or start recovers"""

    def not_armed(self):
        env = self.env()
        self.assertNotEqual(env.get("chroma_armed"), "1")
        self.assertFalse(env.get("upgrade_mode") == "oad" and env.get("MstarUpgrade_complete") == "0")

    def copies_differ(self):
        mp = self.read(BYNAME + "/MPOOL")
        return mp[OFF1:OFF1 + SIZE] != mp[OFF2:OFF2 + SIZE]

    def test_stage_killed_during_moves(self):
        for boot in (False, True):
            with self.subTest(boot=boot):
                self.run_helper("stage", kill_at="moved_two")
                self.assertEqual(self.status(), "STAGING 0\n")
                self.assertFalse(self.exists("data/chroma/ota/incoming/READY"))
                if boot:
                    self.run_helper("booted")
                    self.assertEqual(self.status(), "REFUSED 0 interrupted\n")
                self.run_helper("stage")
                self.assertTrue(self.status().startswith("VERIFY_FAILED "), self.status())
                self.assertFalse(self.exists("data/chroma/ota/staged"))
                self.incoming(self.rel)
                self.staged()
                shutil.rmtree(self.p("data/chroma/ota/staged"))
                shutil.rmtree(self.p("data/chroma/ota/rollback"))
                os.remove(self.p("data/chroma/ota/status"))
                self.incoming(self.rel)

    def test_stage_killed_before_staged_made(self):
        self.put("data/chroma/ota/status", b"STAGING 0\n")
        self.run_helper("stage", request=True)
        # READY was there: a normal stage
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        shutil.rmtree(self.p("data/chroma/ota/staged"))
        self.put("data/chroma/ota/status", b"STAGING 0\n")
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")

    def test_stage_killed_during_rollback_copy(self):
        for boot in (False, True):
            with self.subTest(boot=boot):
                self.run_helper("stage", kill_at="rb_boot")
                self.assertEqual(self.status(), "STAGING 5\n")
                if boot:
                    self.run_helper("booted")
                    self.assertEqual(self.status(), "REFUSED 5 interrupted\n")
                self.staged()
                self.assertEqual(sorted(os.listdir(self.p("data/chroma/ota/rollback"))),
                                 ["SHA256", "boot.img", "ota-rb.bin", "system.img"])
                os.remove(self.p("data/chroma/ota/status"))
                shutil.rmtree(self.p("data/chroma/ota/rollback"))
                shutil.rmtree(self.p("data/chroma/ota/staged"))
                self.incoming(self.rel)

    def test_apply_killed_before_arming(self):
        for step in ("tpl_written", "final_written", "oad_allow", "pending"):
            for boot in (False, True):
                with self.subTest(step=step, boot=boot):
                    self.staged()
                    self.run_helper("apply", kill_at=step)
                    self.assertEqual(self.env(), helper_env())          # MBOOT never armed
                    self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
                    if boot:
                        self.run_helper("booted")
                        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
                        self.assertFalse(self.exists("data/chroma/ota/pending"))
                        self.assertFalse(self.exists("data/chroma/ota/oad-allow"))
                        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
                        self.assertEqual(self.env(), helper_env())
                    self.run_helper("apply")
                    self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
                    self.assertEqual(self.env(), ApplyTest.expected_env(self))
                    # the next start runs the new release
                    self.mboot_ran()
                    self.run_helper("booted")
                    self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
                    self.run_helper("booted")
                    self.assertEqual(self.status(), "IDLE\n")
                    self.put("props", b"ro.chroma.ota.serial=4\n")
                    self.set_env(helper_env())
                    os.remove(self.p("powerctl"))
                    os.remove(self.p("data/chroma/ota/status"))
                    self.incoming(self.rel)

    def test_apply_killed_between_env_copies(self):
        # copy 1 armed, copy 2 not: the next run finishes the save (the apply files are all there)
        self.staged()
        self.run_helper("apply", kill_at="env_copy1")
        self.assertTrue(self.copies_differ())
        self.run_helper("apply")
        self.assertFalse(self.copies_differ())
        self.assertEqual(self.env(), ApplyTest.expected_env(self))
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.read("powerctl"), b"reboot,ota")

    def test_env_copies_differ_at_start(self):
        # MBOOT read the unarmed copy 2 and started the old release: booted finishes the save, then disarms
        self.staged()
        self.run_helper("apply", kill_at="env_copy1")
        self.run_helper("booted")
        self.assertFalse(self.copies_differ())
        self.not_armed()
        self.assertEqual(self.status(), "INSTALL_FAILED 5\n")
        self.assertFalse(self.exists("data/chroma/ota/pending"))
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])

    def test_env_copies_differ_without_apply_files(self):
        # copy 1 arms but the apply files are gone: the unarmed copy 2 goes back over copy 1
        self.staged()
        self.run_helper("apply", kill_at="env_copy1")
        os.remove(self.p("data/chroma/ota/oad-allow"))
        self.run_helper("booted")
        self.assertFalse(self.copies_differ())
        self.assertEqual(self.env(), helper_env())

    def test_env_copies_differ_other_keys_untouched(self):
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        mp[OFF2:OFF2 + SIZE] = mboot_env.build({**helper_env(), "bootdelay": "3"})
        self.put(BYNAME + "/MPOOL", bytes(mp))
        self.run_helper("booted")
        self.assertEqual(self.read(BYNAME + "/MPOOL"), bytes(mp))
        self.set_env(helper_env())               # tearDown wants equal copies

    def test_apply_killed_after_arming(self):
        for step in ("env_saved", "armed_file", "status_applying"):
            for nxt in ("apply", "booted4", "booted5"):
                with self.subTest(step=step, nxt=nxt):
                    self.staged()
                    self.run_helper("apply", kill_at=step)
                    self.assertEqual(self.env(), ApplyTest.expected_env(self))
                    self.assertFalse(self.exists("powerctl"))
                    if nxt == "apply":
                        self.run_helper("apply")
                        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
                        self.assertEqual(self.read("powerctl"), b"reboot,ota")
                        os.remove(self.p("powerctl"))
                        self.mboot_ran()
                    elif nxt == "booted4":                 # MBOOT did not run it
                        self.run_helper("booted")
                        self.assertEqual(self.status(), "INSTALL_FAILED 5\n")
                        self.not_armed()
                        self.assertFalse(self.exists("data/chroma/ota/pending"))
                        self.assertFalse(self.exists("data/chroma/ota/armed"))
                    else:
                        self.mboot_ran()
                    if nxt != "booted4":
                        self.run_helper("booted")
                        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
                        self.assertEqual(self.env()["chroma_armed"], "1")
                        self.run_helper("booted")
                        self.not_armed()
                        self.assertFalse(self.exists("data/chroma/ota/armed"))
                    self.put("props", b"ro.chroma.ota.serial=4\n")
                    self.set_env(helper_env())
                    os.remove(self.p("data/chroma/ota/status"))
                    shutil.rmtree(self.p("data/chroma/ota/rollback"), ignore_errors=True)
                    self.incoming(self.rel)

    def test_armed_but_staged_changed_disarms(self):
        self.staged()
        self.run_helper("apply", kill_at="status_applying")
        with open(self.p("data/chroma/ota/staged/boot.img"), "r+b") as f:
            f.write(b"\0\1")
        self.run_helper("apply")
        self.assertEqual(self.status(), "VERIFY_FAILED 5\n", self.last_stderr)
        self.not_armed()
        self.assertFalse(self.exists("powerctl"))
        for gone in ("pending", "oad-allow", "armed", "staged"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])

    def test_armed_but_upgrade_file_changed_disarms(self):
        self.staged()
        self.run_helper("apply", kill_at="armed_file")
        with open(self.p("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"), "r+b") as f:
            f.seek(2)
            f.write(b"X")
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 rearm\n", self.last_stderr)
        self.not_armed()
        self.assertFalse(self.exists("powerctl"))
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))   # Install can be pressed again
        self.run_helper("apply")                                            # accepted from REFUSED <s> rearm
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    def test_abort_killed_after_disarm(self):
        self.staged()
        self.run_helper("apply", kill_at="status_applying")
        os.remove(self.p("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"))
        self.run_helper("apply", kill_at="abort_disarmed")
        self.not_armed()
        self.run_helper("apply")                              # the clean-up is finished
        self.not_armed()
        for gone in ("pending", "oad-allow", "armed"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)

    def test_booted_killed_at_each_step(self):
        cases = (("installed_settled", b"5", "INSTALLED 5 1.2.0\n", 0),
                 ("installed_status", b"5", "INSTALLED 5 1.2.0\n", 0),
                 ("second_disarmed", b"5", "IDLE\n", 1),
                 ("second_pending_gone", b"5", "IDLE\n", 1),
                 ("failed_status", b"4", "INSTALL_FAILED 5\n", 0))
        for step, serial, want, second in cases:
            with self.subTest(step=step):
                self.applied()
                if serial == b"5":
                    self.mboot_ran()
                self.put("props", b"ro.chroma.ota.serial=" + serial + b"\n")
                if second:
                    self.run_helper("booted")
                self.run_helper("booted", kill_at=step)
                self.run_helper("booted")
                self.assertEqual(self.status(), want)
                if serial == b"5" and not second:
                    self.assertEqual(self.env()["chroma_armed"], "1")       # I3: armed until the 2nd start
                    self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
                    self.assertEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 1\n")
                    self.run_helper("booted")
                    self.assertEqual(self.status(), "IDLE\n")
                self.not_armed()
                self.assertFalse(self.exists("data/chroma/ota/rollback"))
                for gone in ("pending", "oad-allow", "armed", "staged"):
                    self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)
                self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
                self.put("props", b"ro.chroma.ota.serial=4\n")
                self.set_env(helper_env())
                os.remove(self.p("powerctl"))
                os.remove(self.p("data/chroma/ota/status"))
                shutil.rmtree(self.p("data/chroma/ota/rollback"), ignore_errors=True)
                self.incoming(self.rel)

    def test_booted_killed_restoring_staged(self):
        self.staged()
        self.run_helper("apply", kill_at="pending")
        self.run_helper("booted", kill_at="unarmed_status")
        self.run_helper("booted")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertFalse(self.exists("data/chroma/ota/pending"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)


class ReviewFixTest(HelperBase):
    """task-8-review.md fix round 1"""

    def props_set(self):
        try:
            return self.read("setprops").decode()
        except FileNotFoundError:
            return ""

    def gone(self, *names):
        for n in names:
            self.assertFalse(self.exists("data/chroma/ota/" + n), n)

    def test_i1_template_hashed_on_the_bytes_written(self):
        self.staged()
        self.run_helper("apply", extra={"CHROMA_OTA_TEST_TAMPER": "1"})
        self.assertEqual(self.status(), "VERIFY_FAILED 5\n", self.last_stderr)
        self.assertEqual(self.env(), helper_env())
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
        self.gone("staged", "rollback", "pending", "oad-allow")

    def test_i1_lease_rules_in_source(self):
        with open(os.path.join(OTA, "chroma-ota.c")) as f:
            src = f.read()
        self.assertIn('#error "F_SETLEASE is needed', src)
        self.assertNotIn("lease check unavailable", src)

    def test_i2_idle_on_every_exit(self):
        cases = []
        # doorbell with no REQUEST
        self.run_helper("stage", request=False)
        cases.append(("no request", self.props_set()))
        os.remove(self.p("setprops"))
        # REQUEST with the wrong text
        self.put("data/chroma/ota/incoming/REQUEST", b"apply\n", 0o600)
        self.run_helper("stage", request=False)
        cases.append(("wrong request", self.props_set()))
        os.remove(self.p("setprops"))
        # lock busy
        with open(self.p("data/chroma/ota/.lock"), "a") as lk:
            fcntl.flock(lk, fcntl.LOCK_EX)
            self.run_helper("clear")
        cases.append(("busy", self.props_set()))
        os.remove(self.p("setprops"))
        # ota dir refused
        os.chmod(self.p("data/chroma/ota"), 0o777)
        self.run_helper("apply", request=False, rc=1)
        os.chmod(self.p("data/chroma/ota"), 0o711)
        cases.append(("ota dir", self.props_set()))
        for name, got in cases:
            self.assertEqual(got, "sys.chroma.ota=idle\n", name)
        # booted never touches the property
        os.remove(self.p("setprops"))
        self.run_helper("booted")
        self.assertEqual(self.props_set(), "")

    def test_i3_apply_refusal_frees_space(self):
        self.staged()
        self.put("fiemap", b"%d 8192 0\n%d 16384 1\n" % (FIEMAP_PHYS, FIEMAP_PHYS + 65536))
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 fragmented\n")
        self.gone("staged", "rollback")

    def test_i3_stage_refusal_frees_space(self):
        self.put("system/etc/chroma/ota-rollback.bin", self.rb[:-1] + b"\0")
        self.before = self.snapshot()
        os.makedirs(self.p("data/chroma/ota/rollback"))
        self.put("data/chroma/ota/rollback/system.img", b"old")
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 rollback_script\n")
        self.gone("staged", "rollback")

    def test_i3_refusal_keeps_files_while_armed(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_armed": "1"})
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 armed\n")
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.set_env(helper_env())

    def test_i3_retry_after_rearm_and_interrupted(self):
        self.staged()
        self.put("data/chroma/ota/status", b"REFUSED 5 rearm\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        # other REFUSED lines are final: apply does nothing on them
        self.setUp_again()
        self.staged()
        self.put("data/chroma/ota/status", b"REFUSED 5 fragmented\n")
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 fragmented\n")
        self.assertFalse(self.exists("powerctl"))
        # stage again from staged/ after interrupted
        self.put("data/chroma/ota/status", b"REFUSED 5 interrupted\n")
        os.remove(self.p("data/chroma/ota/incoming/READY")) if self.exists("data/chroma/ota/incoming/READY") else None
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)

    def setUp_again(self):
        self.set_env(helper_env())
        for n in ("pending", "oad-allow", "armed", "status"):
            if self.exists("data/chroma/ota/" + n):
                os.remove(self.p("data/chroma/ota/" + n))
        for n in ("staged", "rollback"):
            shutil.rmtree(self.p("data/chroma/ota/" + n), ignore_errors=True)
        for n in os.listdir(self.p("data/vendor/3rd_rw/upgrade")):
            os.remove(self.p("data/vendor/3rd_rw/upgrade/" + n))
        if self.exists("powerctl"):
            os.remove(self.p("powerctl"))
        self.incoming(self.rel)

    def test_clear_lines(self):
        # nothing pending, nothing armed: both folders go, IDLE
        self.staged()
        self.run_helper("clear")
        self.assertEqual(self.status(), "IDLE\n")
        self.gone("staged", "rollback")
        # MBOOT armed by someone else: kept, line unchanged
        self.incoming(self.rel)
        self.staged()
        self.set_env({**helper_env(), "chroma_armed": "1"})
        self.run_helper("clear")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.set_env(helper_env())
        # pending: kept, line unchanged
        self.run_helper("apply")
        self.run_helper("clear")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))

    def retry_writes(self, cmd, line, prep=None):
        self.put("data/chroma/ota/status", line)
        if prep:
            prep()
        st = os.stat(self.p("data/chroma/ota/status"))
        os.utime(self.p("data/chroma/ota/status"), ns=(st.st_atime_ns, st.st_mtime_ns - 10 ** 9 * 10))
        before = os.stat(self.p("data/chroma/ota/status")).st_mtime_ns
        self.run_helper(cmd)
        self.assertNotEqual(os.stat(self.p("data/chroma/ota/status")).st_mtime_ns, before, (cmd, line, self.status()))
        return self.status()

    def test_retries_always_write_a_line(self):
        rm_staged = lambda: shutil.rmtree(self.p("data/chroma/ota/staged"), ignore_errors=True)
        rm_ready = lambda: os.path.exists(self.p("data/chroma/ota/incoming/READY")) and \
            os.remove(self.p("data/chroma/ota/incoming/READY"))
        # stage from interrupted: no staged/
        rm_ready()
        self.assertEqual(self.retry_writes("stage", b"REFUSED 5 interrupted\n", rm_staged), "VERIFY_FAILED 0\n")
        # stage from interrupted while pending
        self.put("data/chroma/ota/pending", b"5 1.2.0 1\n")
        self.assertEqual(self.retry_writes("stage", b"REFUSED 5 interrupted\n"), "REFUSED 0 pending\n")
        os.remove(self.p("data/chroma/ota/pending"))
        # apply from rearm / armed: no staged/
        for word in (b"rearm", b"armed"):
            self.assertEqual(self.retry_writes("apply", b"REFUSED 5 " + word + b"\n", rm_staged), "VERIFY_FAILED 0\n")
        # apply from rearm while waiting for the second good start
        self.put("data/chroma/ota/pending", b"5 1.2.0 1\n")
        self.assertEqual(self.retry_writes("apply", b"REFUSED 5 rearm\n"), "REFUSED 5 pending\n")
        os.remove(self.p("data/chroma/ota/pending"))
        # apply from armed, still armed: a new REFUSED armed line
        self.incoming(self.rel)
        self.staged()
        self.set_env({**helper_env(), "chroma_armed": "1"})
        self.assertEqual(self.retry_writes("apply", b"REFUSED 5 armed\n"), "REFUSED 5 armed\n")
        # and accepted once MBOOT is no longer armed
        self.set_env(helper_env())
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    def test_r10_idle_after_second_good_start_then_stage(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.run_helper("booted", kill_at="second_pending_gone")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.gone("pending", "rollback")
        self.run_helper("booted")                         # the stopped step is finished
        self.assertEqual(self.status(), "IDLE\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")
        # a later release stages normally
        self.incoming(self.rel_six)
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 6 1.3.0\n", self.last_stderr)

    def test_r10_refused_pending_line_cleared_at_start(self):
        self.put("data/chroma/ota/status", b"REFUSED 5 pending\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")

    def test_failed_install_frees_rollback(self):
        for step in ("failed_status", None):
            with self.subTest(step=step):
                self.applied()
                if step:
                    self.run_helper("booted", kill_at=step)
                self.run_helper("booted")
                self.assertEqual(self.status(), "INSTALL_FAILED 5\n")
                self.gone("rollback", "staged", "pending", "armed", "oad-allow")
                self.set_env(helper_env())
                os.remove(self.p("powerctl"))
                self.incoming(self.rel)

    def test_rm3_malformed_pending_disarms_first(self):
        self.applied()
        self.put("data/chroma/ota/pending", b"garbage\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_FAILED 5\n")   # I-B: the line was APPLYING 5
        self.not_armed_env()
        self.gone("pending", "staged", "rollback", "oad-allow", "armed")
        # stage now may free the old copies
        self.incoming(self.rel)
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)

    def not_armed_env(self):
        env = self.env()
        self.assertNotEqual(env.get("chroma_armed"), "1")
        self.assertFalse(env.get("upgrade_mode") == "oad" and env.get("MstarUpgrade_complete") == "0")

    def test_malformed_pending_other_line_gives_idle(self):
        self.staged()
        self.put("data/chroma/ota/pending", b"garbage\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")
        self.gone("pending", "staged", "rollback")

    def test_rm3_stage_waits_while_armed_without_pending(self):
        # I-A: nothing moved or deleted, READY left, no line; staged once MBOOT is no longer armed
        self.staged()
        self.set_env({**helper_env(), "chroma_armed": "1"})
        self.incoming(self.rel)
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.set_env(helper_env())
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
        self.assertFalse(self.exists("data/chroma/ota/incoming/READY"))

    def test_stage_waits_while_env_unreadable(self):
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        good = bytes(mp)
        mp[OFF2:OFF2 + SIZE] = mboot_env.build({**helper_env(), "bootdelay": "3"})
        self.put(BYNAME + "/MPOOL", bytes(mp))
        self.run_helper("stage")
        self.assertIsNone(self.status())
        self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))
        self.assertTrue(self.exists("data/chroma/ota/incoming/system.img"))
        self.put(BYNAME + "/MPOOL", good)
        self.staged()

    def test_stage_ring_quiet_while_installed(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.put("data/chroma/ota/incoming/READY", b"")
        log = self.read("data/chroma/ota/log")
        self.run_helper("stage")
        self.assertEqual(self.read("data/chroma/ota/log"), log)
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))

    def test_rm2_hole_check_only_on_mboot_files(self):
        with open(os.path.join(OTA, "chroma-ota.c")) as f:
            src = f.read()
        i = src.index("st.st_blocks * 512")
        for name in ("system.img", "boot.img", "ota-apply.bin"):
            self.assertIn('"%s"' % name, src[i - 300:i])
        self.assertNotIn('"ota.json"', src[i - 300:i])

    def test_m3_request_dated_ahead_is_stale(self):
        self.request("stage")
        t = time.time() + 120
        os.utime(self.p("data/chroma/ota/incoming/REQUEST"), (t, t))
        self.run_helper("stage", request=False)
        self.assertIsNone(self.status())
        self.assertFalse(self.exists("data/chroma/ota/incoming/REQUEST"))
        self.request("stage")
        t = time.time() + 30                                  # small clock skew still accepted
        os.utime(self.p("data/chroma/ota/incoming/REQUEST"), (t, t))
        self.run_helper("stage", request=False)
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_m5_new_boot_bigger_than_partition(self):
        # the old boot (43,008 bytes) fits rb_boot (48,128), the new one (49,152) not the partition (48,640)
        self.put(BYNAME + "/boot", boot_part(boot_image(20000, 20000), NEW_BOOT - 512))
        self.put("system/etc/chroma/ota-rollback.bin", self.rb_small)
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 partition\n", self.last_stderr)
        self.gone("staged", "rollback")

    def test_m5_checked_again_at_apply(self):
        self.staged()
        self.put(BYNAME + "/boot", os.urandom(NEW_BOOT - 512))
        self.before = self.snapshot()
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 partition\n", self.last_stderr)
        self.assertEqual(self.env(), helper_env())

    def test_m6_no_space_never_too_small(self):
        self.run_helper("stage", extra={"CHROMA_OTA_TEST_ENOSPC": "1"})
        st = self.status().split()
        self.assertEqual(st[:2], ["NO_SPACE", "5"], self.status())
        self.assertGreaterEqual(int(st[2]), self.system_size)
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_m8_serial_over_nine_digits(self):
        for name in list(self.rel):
            os.remove(self.p("data/chroma/ota/incoming/" + name))
        self.incoming(self.rel_big)
        self.put("props", b"ro.chroma.ota.serial=4\n")
        self.run_helper("stage")
        self.assertTrue(self.status().startswith("VERIFY_FAILED "), self.status())
        self.gone("staged")

    def test_m9_pending_keeps_installed_line(self):
        self.staged()
        self.run_helper("apply")
        self.mboot_ran()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.put("data/chroma/ota/incoming/READY", b"")
        self.run_helper("stage")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))

    def test_m10_rolled_back_without_armed_marker(self):
        self.staged()
        self.run_helper("apply", kill_at="env_saved")
        # MBOOT ran it, the fallback rolled it back and disarmed
        self.set_env({**helper_env(), "chroma_armed": "0", "chroma_restore": "ota-rb-done"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "ROLLED_BACK 5\n")
        self.gone("pending", "staged")

    def test_m12_sparse_staged_file_refused(self):
        dst = self.p("data/chroma/ota/incoming/system.img")
        os.remove(dst)
        with open(self.sys_img, "rb") as src, open(dst, "wb") as out:
            out.truncate(self.system_size)
            for off in range(0, self.system_size, 1 << 20):
                src.seek(off)
                out.seek(off)
                out.write(src.read(32))
        st = os.stat(dst)
        if st.st_blocks * 512 >= st.st_size:
            self.skipTest("this file system does not keep holes")
        self.run_helper("stage")
        self.assertEqual(self.status(), "VERIFY_FAILED 0\n")
        self.gone("staged")


class FixWaveTest(HelperBase):
    """final-review.md fix wave: I1 (boot image fits rb_boot), I2 (apply marker), I4 (fallback at stage, flag), M1, M3"""

    RELEASE_FILES = sorted(["ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin"])

    def incoming_files(self):
        return sorted(os.listdir(self.p("data/chroma/ota/incoming")))

    def gone(self, *names):
        for n in names:
            self.assertFalse(self.exists("data/chroma/ota/" + n), n)

    def kept(self, *names):
        for n in names:
            self.assertTrue(self.exists("data/chroma/ota/" + n), n)

    # ---- I1: the boot image on the partition must fit the rollback copy (rb_boot = 65,536 here)

    def refused_boot(self, img, part=2 * RB_BOOT):
        self.put(BYNAME + "/boot", boot_part(img, part))
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 boot_size\n", self.last_stderr)
        self.assertEqual(self.incoming_files(), self.RELEASE_FILES)      # the download is kept, READY taken
        self.gone("staged", "rollback")
        self.assertEqual(self.env(), helper_env())

    def test_i1_boot_bigger_than_rollback_copy_refused(self):
        self.refused_boot(boot_image(kernel=50000))                       # 2048 + 51200 + 20480 = 73,728

    def test_i1_each_header_version_counts_its_parts(self):
        for name, img in (("v0 second", boot_image(30000, 20000, version=0, second=20000)),
                          ("v1 dtbo", boot_image(30000, 20000, version=1, dtbo=20000)),
                          ("v2 dtb", boot_image(30000, 20000, version=2, dtb=20000)),
                          ("page 4096", boot_image(30000, 29000, page=4096))):        # 4096+32768+32768
            with self.subTest(name):
                self.refused_boot(img)
                self.put("data/chroma/ota/incoming/READY", b"")

    def test_i1_fitting_images_accepted(self):
        for name, img in (("exact fit", boot_image(30000, 2048 * 16, version=1)),   # 2048+30720+32768
                          ("v0", boot_image(20000, 20000, version=0, second=4000)),
                          ("v2", boot_image(20000, 20000, version=2, dtb=4000)),
                          ("page 4096", boot_image(20000, 20000, page=4096))):
            with self.subTest(name):
                self.put(BYNAME + "/boot", boot_part(img))
                self.before = self.snapshot()
                self.run_helper("stage")
                self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
                self.run_helper("clear")
                self.incoming(self.rel)
        self.assertEqual(len(boot_image(30000, 2048 * 16, version=1)), RB_BOOT)

    def test_i1_unknown_header_refused(self):
        good = boot_image()
        cases = {"magic": boot_image(magic=b"ANDROIX!"), "version 3": boot_image(version=3),
                 "page 1000": bytearray(good), "page 0": bytearray(good), "no kernel": boot_image(kernel=0),
                 "huge kernel": bytearray(good), "random": os.urandom(4096)}
        struct.pack_into("<I", cases["page 1000"], 36, 1000)
        struct.pack_into("<I", cases["page 0"], 36, 0)
        struct.pack_into("<I", cases["huge kernel"], 8, 0xFFFFFFFF)
        for name, img in cases.items():
            with self.subTest(name):
                self.refused_boot(bytes(img))
                self.put("data/chroma/ota/incoming/READY", b"")

    def test_i1_checked_again_from_staged(self):
        self.run_helper("stage", extra={"CHROMA_OTA_TEST_ENOSPC": "1"})
        self.assertTrue(self.status().startswith("NO_SPACE 5 "), self.status())
        self.put(BYNAME + "/boot", boot_part(boot_image(kernel=50000)))
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 boot_size\n", self.last_stderr)
        self.kept("staged/system.img")                                      # the download is kept
        self.gone("rollback")

    # ---- I2: the apply script's marker decides the install's result

    def incomplete(self, marker, serial):
        self.applied()
        env_applied = self.env()
        self.mboot_ran(marker, serial)
        env = self.env()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 %s\n" % marker, self.last_stderr)
        self.assertEqual(self.env(), env)                                   # still armed: nothing saved
        self.assertEqual(env_applied["chroma_armed"], "1")
        self.kept("staged/system.img", "rollback/system.img", "rollback/boot.img", "pending", "oad-allow", "armed")
        self.assertEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 0\n")
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), ["MTKUpgrade.bin"])

    def test_i2_cut_during_system_old_system_runs(self):
        for marker in ("start", "boot", "system"):
            with self.subTest(marker):
                self.incomplete(marker, 4)
                self.run_helper("booted")                                   # the next start: the same
                self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 %s\n" % marker)
                self.kept("rollback/system.img", "pending")
                self.mboot_ran("done", 5)                                   # MBOOT finished it at last
                self.run_helper("booted")
                self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
                self.run_helper("booted")
                self.assertEqual(self.status(), "IDLE\n")
                self.set_env(helper_env())
                self.put("props", b"ro.chroma.ota.serial=4\n")
                os.remove(self.p("powerctl"))
                self.incoming(self.rel)

    def test_i2_half_written_system_that_starts_is_not_installed(self):
        self.incomplete("system", 5)
        self.assertNotEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 1\n")

    def test_i2_rollback_wins_over_marker(self):
        self.applied()
        self.mboot_ran("system", 4)
        self.fallback_rolled()
        self.run_helper("booted")
        self.assertEqual(self.status(), "ROLLED_BACK 5\n")

    def test_i2_stale_done_without_new_serial_is_failed(self):
        self.applied()
        self.mboot_ran("done", 4)
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_FAILED 5\n")
        self.gone("pending", "rollback", "staged")

    def test_i2_stage_ring_quiet_while_incomplete(self):
        self.incomplete("boot", 4)
        self.put("data/chroma/ota/incoming/READY", b"")
        self.run_helper("stage")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 boot\n")
        self.kept("rollback/system.img", "staged/system.img")

    def test_i2_install_again_while_incomplete(self):
        # the old system runs: Install again re-arms and asks the restart again
        self.incomplete("system", 4)
        os.remove(self.p("powerctl"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.read("powerctl"), b"reboot,ota")

    def test_i2_install_again_on_half_written_system_keeps_all(self):
        # the new serial runs on a half-written system: the staged release is "not newer", yet nothing goes
        self.incomplete("system", 5)
        env = self.env()
        os.remove(self.p("powerctl"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 system\n", self.last_stderr)
        self.assertEqual(self.env(), env)
        self.assertFalse(self.exists("powerctl"))
        self.kept("staged/system.img", "rollback/system.img", "pending", "oad-allow")

    # ---- I4: the fallback at stage, a non-final chroma_fail at apply, the flag file

    def test_i4_stage_refuses_without_fallback_before_moving(self):
        bad_check = check_text()[:-1] + "X"
        for name, change in (("check", {"chroma_check": bad_check}), ("bootcmd", {"bootcmd": "bootm 0x25000000"}),
                             ("bootok", None)):
            with self.subTest(name):
                if change:
                    self.set_env({**helper_env(), **change})
                else:
                    os.remove(self.p("data/chroma/bootok"))
                self.run_helper("stage")
                self.assertEqual(self.status(), "REFUSED 5 fallback\n", self.last_stderr)
                self.assertEqual(self.incoming_files(), self.RELEASE_FILES)  # kept, READY taken
                self.gone("staged", "rollback")
                self.set_env(helper_env())
                self.put("data/chroma/bootok", b"b")
                self.put("data/chroma/ota/incoming/READY", b"")
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_i4_stage_accepts_failed_start_count(self):
        self.set_env({**helper_env(), "chroma_fail": "xx"})
        self.staged()

    def test_i4_apply_accepts_x_with_this_sessions_token(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_fail": "x"})        # chroma_cid 62 = token b, bootok holds b
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.env(), ApplyTest.expected_env(self))

    def test_i4_apply_chroma_fail_is_not_final(self):
        for fail, token in (("x", b"a"), ("xx", b"b"), ("x", b"")):
            with self.subTest(fail=fail, token=token):
                self.staged()
                self.set_env({**helper_env(), "chroma_fail": fail})
                self.put("data/chroma/bootok", token)
                mp = self.read(BYNAME + "/MPOOL")
                self.run_helper("apply")
                self.assertEqual(self.status(), "REFUSED 5 restart\n", self.last_stderr)
                self.assertEqual(self.read(BYNAME + "/MPOOL"), mp)
                self.kept("staged/system.img", "rollback/system.img", "rollback/boot.img")
                self.gone("pending", "oad-allow", "armed")
                self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])
                self.assertFalse(self.exists("powerctl"))
                # after a restart (token written, chroma_fail cleared by MBOOT) Install works from this line
                self.set_env(helper_env())
                self.put("data/chroma/bootok", b"b")
                self.run_helper("apply")
                self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
                self.set_env(helper_env())
                for n in ("pending", "oad-allow", "armed", "status"):
                    os.remove(self.p("data/chroma/ota/" + n))
                os.remove(self.p("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"))
                os.remove(self.p("powerctl"))
                shutil.rmtree(self.p("data/chroma/ota/staged"))
                shutil.rmtree(self.p("data/chroma/ota/rollback"))
                self.incoming(self.rel)

    def flag(self):
        st = os.lstat(self.p("data/chroma/ota/fallback"))
        self.assertEqual(stat.S_IMODE(st.st_mode), 0o644)
        return self.read("data/chroma/ota/fallback")

    def test_i4_flag_file_at_booted(self):
        self.run_helper("booted")
        self.assertEqual(self.flag(), b"ok\n")
        bad_check = check_text()[:-1] + "X"
        for word, prep in (("check", lambda: self.set_env({**helper_env(), "chroma_check": bad_check})),
                           ("bootcmd", lambda: self.set_env({**helper_env(), "bootcmd": "bootm 0x25000000"})),
                           ("bootok", lambda: os.remove(self.p("data/chroma/bootok"))),
                           ("boot_size", lambda: self.put(BYNAME + "/boot", boot_part(boot_image(kernel=50000)))),
                           ("ok", lambda: self.set_env({**helper_env(), "chroma_fail": "xx"}))):
            with self.subTest(word):
                old_boot = self.read(BYNAME + "/boot")
                prep()
                self.before = self.snapshot()
                self.run_helper("booted")
                self.assertEqual(self.flag(), word.encode() + b"\n", self.last_stderr)
                self.set_env(helper_env())
                self.put("data/chroma/bootok", b"b")
                self.put(BYNAME + "/boot", old_boot)
                self.before = self.snapshot()

    def test_i4_flag_env_unreadable(self):
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        mp[OFF2 + 8] ^= 1                                        # copy 2 bad CRC: env refused
        self.put(BYNAME + "/MPOOL", bytes(mp))
        self.run_helper("booted")
        self.assertEqual(self.flag(), b"env\n")
        self.set_env(helper_env())

    # ---- M1, M3

    def test_m1_sync_before_arming(self):
        with open(os.path.join(OTA, "chroma-ota.c")) as f:
            src = f.read()
        body = src[src.index("static int cmd_apply(void)"):src.index("/* ---", src.index("static int cmd_apply(void)"))]
        arm = body.index("rc = env_commit();")
        self.assertIn("sync();", body[body.rindex("kill_point(\"pending\")"):arm])

    def test_m3_upgrade_mode_removed_when_concluded(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.run_helper("booted")
        # the apply script itself ends with MBOOT's own "no request" values (2026-12-18); the helper leaves them
        env = helper_env()
        env.pop("chroma_fail", None)
        self.assertEqual(self.env(), {**env, "chroma_armed": "0", "MstarUpgrade_complete": "1", "chroma_ota": "done",
                                      "upgrade_mode": "null", "OadUpgradeStatus": "finish"})

    def test_m3_old_script_end_oad_removed_when_concluded(self):
        # an install whose env still says oad at the end (old scripts, or MBOOT left it): removed at the 2nd start
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "upgrade_mode": "oad"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.run_helper("booted")
        self.assertNotIn("upgrade_mode", self.env())

    def test_m3_after_failed_install_and_rollback(self):
        for rolled in (False, True):
            with self.subTest(rolled=rolled):
                self.applied()
                if rolled:
                    self.fallback_rolled()
                self.run_helper("booted")
                self.assertIn(self.status(), ("INSTALL_FAILED 5\n", "ROLLED_BACK 5\n"))
                # never left asking MBOOT: removed (oad from the arming) or the rollback script's own null
                self.assertEqual(self.env().get("upgrade_mode"), "null" if rolled else None)
                self.set_env(helper_env())
                os.remove(self.p("powerctl"))
                self.incoming(self.rel)

    def test_m3_other_upgrade_mode_left(self):
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "upgrade_mode": "usb"})
        self.run_helper("booted")
        self.assertEqual(self.env()["upgrade_mode"], "usb")


class I3ReviewTest(HelperBase):
    """I3 (user decision 2026-12-17: disarmed at the second good start) and fixwave-review.md I-1..I-3, m1, m2, m4"""

    RELEASE_FILES = FixWaveTest.RELEASE_FILES

    def gone(self, *names):
        for n in names:
            self.assertFalse(self.exists("data/chroma/ota/" + n), n)

    def kept(self, *names):
        for n in names:
            self.assertTrue(self.exists("data/chroma/ota/" + n), n)

    def installed(self, **kw):
        self.applied()
        self.mboot_ran(**kw)
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)

    def both_copies(self, env1, env2):
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        mp[OFF1:OFF1 + SIZE] = mboot_env.build(env1)
        mp[OFF2:OFF2 + SIZE] = mboot_env.build(env2)
        self.put(BYNAME + "/MPOOL", bytes(mp))

    # ---- I3

    def test_i3_armed_until_second_good_start(self):
        self.installed()
        env = self.env()
        self.assertEqual((env["chroma_armed"], env["MstarUpgrade_complete"]), ("1", "1"))
        self.kept("rollback/system.img", "rollback/boot.img", "rollback/ota-rb.bin", "oad-allow", "armed")
        self.assertEqual(self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"), self.rb)   # the rollback script
        self.gone("staged")
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")
        env = self.env()
        self.assertEqual(env["chroma_armed"], "0")
        self.assertNotEqual(env.get("upgrade_mode"), "oad")
        self.gone("rollback", "pending", "oad-allow", "armed")
        self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), [])

    def test_i3_first_start_sets_complete(self):
        # the script's last saveenv (MstarUpgrade_complete 1) was cut: MBOOT must not run the rollback script now
        self.installed(complete=False)
        env = self.env()
        self.assertEqual((env["chroma_armed"], env["MstarUpgrade_complete"]), ("1", "1"))

    def test_i3_crash_loop_after_first_good_start_rolls_back(self):
        self.installed()
        self.fallback_rolled()                        # three failed starts: chroma_check ran the rollback script
        self.run_helper("booted")
        self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
        self.assertNotEqual(self.env().get("chroma_armed"), "1")
        self.gone("rollback", "pending", "oad-allow", "armed")

    def test_i3_second_start_disarm_failure_keeps_copy(self):
        self.installed()
        env = self.env()
        mp = bytearray(self.read(BYNAME + "/MPOOL"))
        mp[OFF2 + 8] ^= 1                             # copy 2 bad CRC: the env cannot be saved
        self.put(BYNAME + "/MPOOL", bytes(mp))
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.kept("rollback/system.img", "pending", "oad-allow")
        self.assertEqual(self.read("data/chroma/ota/pending"), b"5 1.2.0 1\n")
        self.set_env(env)
        self.run_helper("booted")                     # the next start tries again
        self.assertEqual(self.status(), "IDLE\n")
        self.gone("rollback", "pending")
        self.assertEqual(self.env()["chroma_armed"], "0")

    def test_i3_env_repair_keeps_arming_after_the_swap(self):
        # copies differ in a key of the five (a save cut by a kill): copy 1 arms, MTKUpgrade.bin is already the
        # rollback script (listed second in oad-allow); copy 1 is the one written over copy 2
        self.applied()
        self.mboot_ran()
        env = self.env()
        self.both_copies(env, {**env, "chroma_armed": "0"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.env()["chroma_armed"], "1")

    # ---- review I-1: a stale chroma_restore=ota-rb-done (chroma_armed still 1) is not a rollback

    def test_r1_stale_rollback_marker_ignored_while_armed(self):
        self.applied()
        self.mboot_ran("boot", 4)
        self.set_env({**self.env(), "chroma_restore": "ota-rb-done"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 boot\n", self.last_stderr)
        self.kept("rollback/system.img", "staged/system.img", "pending")
        self.assertEqual(self.env()["chroma_armed"], "1")

    def test_r1_stale_rollback_marker_and_done_is_installed(self):
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "chroma_restore": "ota-rb-done"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)

    # ---- review I-2: a rollback stopped part way

    def test_r2_rollback_incomplete_keeps_everything(self):
        for first, serial, marker in ((False, 4, "boot"), (False, 5, "system"), (True, 4, "start"), (True, 5, "boot")):
            with self.subTest(first=first, serial=serial, marker=marker):
                if first:
                    self.installed()
                else:
                    self.applied()
                    self.mboot_ran()
                self.fallback_rolled("ota-rb-" + marker, serial)
                env = self.env()
                self.run_helper("booted")
                self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 %s\n" % marker, self.last_stderr)
                self.assertEqual(self.env(), env)
                self.kept("rollback/system.img", "rollback/boot.img", "pending", "oad-allow")
                self.assertEqual(os.listdir(self.p("data/vendor/3rd_rw/upgrade")), ["MTKUpgrade.bin"])
                # Install and a stage ring change nothing; the line is written again for Install
                self.run_helper("apply")
                self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 %s\n" % marker, self.last_stderr)
                self.put("data/chroma/ota/incoming/READY", b"")
                self.run_helper("stage")
                self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 %s\n" % marker)
                self.assertEqual(self.env(), env)
                self.kept("rollback/system.img", "pending")
                # MBOOT finished the rollback at a later start
                self.fallback_rolled("ota-rb-done", 4)
                self.run_helper("booted")
                self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
                self.gone("rollback", "pending")
                self.set_env(helper_env())
                self.put("props", b"ro.chroma.ota.serial=4\n")
                for n in ("powerctl", "data/chroma/ota/incoming/READY"):
                    if self.exists(n):
                        os.remove(self.p(n))
                self.incoming(self.rel)

    # ---- review I-3: REFUSED <s> restart becomes STAGED after the restart

    def test_r3_restart_line_back_to_staged(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_fail": "xx"})
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")
        self.run_helper("apply")                      # pressed again before the restart: same line
        self.assertEqual(self.status(), "REFUSED 5 restart\n")
        self.set_env(helper_env())                   # the restart reached Android: MBOOT cleared chroma_fail
        self.run_helper("booted")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)

    # ---- review m1: Install under INSTALL_INCOMPLETE with nothing armed keeps everything

    def test_rm1_incomplete_unarmed_install_keeps_pending(self):
        self.applied()
        self.mboot_ran("system", 4)
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 system\n")
        os.remove(self.p("data/chroma/ota/armed"))
        self.set_env({**self.env(), "chroma_armed": "0", "MstarUpgrade_complete": "1"})
        os.remove(self.p("powerctl"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 system\n", self.last_stderr)
        self.kept("pending", "rollback/system.img", "staged/system.img")
        self.assertFalse(self.exists("powerctl"))

    # ---- review m2, m4: stage-time refusals

    def test_rm2_refused_download_reused_once_fallback_ok(self):
        self.set_env({**helper_env(), "bootcmd": "bootm 0x25000000"})
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 fallback\n")
        self.assertEqual(sorted(os.listdir(self.p("data/chroma/ota/incoming"))), self.RELEASE_FILES)
        self.run_helper("stage")                      # still refused: same line, files kept
        self.assertEqual(self.status(), "REFUSED 5 fallback\n")
        self.set_env(helper_env())
        self.run_helper("stage")                      # no READY: the kept files are staged, no new download
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)

    def test_rm2_kill_after_refusal_line_keeps_ready(self):
        self.set_env({**helper_env(), "bootcmd": "bootm 0x25000000"})
        self.run_helper("stage", kill_at="preflight_status")
        self.assertEqual(self.status(), "REFUSED 5 fallback\n")
        self.assertTrue(self.exists("data/chroma/ota/incoming/READY"))
        self.set_env(helper_env())
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_rm4_preflight_serial_range_checked(self):
        for name in list(self.rel):
            os.remove(self.p("data/chroma/ota/incoming/" + name))
        self.incoming(self.rel_big)
        self.set_env({**helper_env(), "bootcmd": "bootm 0x25000000"})
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 0 fallback\n")
        self.set_env(helper_env())


class ReReviewTest(HelperBase):
    """fixwave-rereview.md: Important 1 (a rollback stopped part way must stay runnable on the device, where
    chroma-probe.sh runs clean_oad before the helper), m-a (a rollback MBOOT re-ran by itself with chroma_armed=1),
    m-b (booted after REFUSED restart checks the signed manifest only)"""

    PROBE = os.path.join(REPO, "tools", "aosp", "device", "chroma", "prebuilt", "chroma-probe.sh")

    def probe_function(self, name):
        import re
        with open(self.PROBE) as f:
            m = re.search(r"^" + name + r"\(\) \{\n.*?^\}\n", f.read(), re.S | re.M)
        self.assertTrue(m, name)
        return m.group(0)

    def probe_booted(self):
        """the real start order of chroma-probe.sh booted: clean_oad (release build), then chroma-ota booted"""
        body = self.probe_function("oad_allowed") + self.probe_function("clean_oad")
        for a, b in (("/data/vendor/3rd_rw/upgrade", self.p("data/vendor/3rd_rw/upgrade")),
                     ("/dev/block/platform/mstar_mci.0/by-name/MPOOL", self.p(BYNAME + "/MPOOL")),
                     ("/data/chroma", self.p("data/chroma"))):
            body = body.replace(a, b)
        script = "DEBUG=0\nlog() { :; }\nsync() { :; }\nsha256sum() { shasum -a 256 \"$@\"; }\n%s\nclean_oad\n" % body
        r = subprocess.run(["sh", "-c", script], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.run_helper("booted")

    def upgrade_files(self):
        return os.listdir(self.p("data/vendor/3rd_rw/upgrade"))

    def kept(self, *names):
        for n in names:
            self.assertTrue(self.exists("data/chroma/ota/" + n), n)

    def gone(self, *names):
        for n in names:
            self.assertFalse(self.exists("data/chroma/ota/" + n), n)

    def installed(self):
        self.applied()
        self.mboot_ran()
        self.probe_booted()
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)

    # ---- Important 1

    def test_i1_probe_order_normal_install_and_rollback(self):
        # the whole I3 path through clean_oad: kept while armed, rolled back by the fallback, then all freed
        self.installed()
        self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
        self.fallback_rolled()
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
        self.assertEqual(self.upgrade_files(), [])
        self.gone("rollback", "pending", "oad-allow")

    def test_i1_rollback_incomplete_keeps_rollback_script_through_clean_oad(self):
        for first, serial, marker in ((False, 4, "boot"), (False, 5, "system"), (True, 4, "start"), (True, 5, "boot")):
            with self.subTest(first=first, serial=serial, marker=marker):
                if first:
                    self.installed()
                else:
                    self.applied()
                    self.mboot_ran()
                self.fallback_rolled("ota-rb-" + marker, serial)
                env = self.env()
                for _ in range(2):                        # every start until MBOOT finishes the rollback
                    self.probe_booted()
                    self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 %s\n" % marker, self.last_stderr)
                    self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
                    self.assertEqual(self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"), self.rb)
                    self.assertEqual(self.env(), env)     # MBOOT still asked to run it: nothing written
                    self.kept("rollback/system.img", "rollback/boot.img", "pending", "oad-allow")
                self.fallback_rolled("ota-rb-done", 4)
                self.probe_booted()
                self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
                self.assertEqual(self.upgrade_files(), [])
                self.gone("rollback", "pending", "oad-allow")
                self.set_env(helper_env())
                self.put("props", b"ro.chroma.ota.serial=4\n")
                for n in ("powerctl", "data/chroma/ota/incoming/READY"):
                    if self.exists(n):
                        os.remove(self.p(n))
                self.incoming(self.rel)

    def test_i1_rollback_incomplete_asks_mboot_again(self):
        # MBOOT gave up and cleared its update request: the helper asks for the rollback script again
        # (upgrade_mode=oad, MstarUpgrade_complete=0), and clean_oad keeps it at the next start
        self.installed()
        self.fallback_rolled("ota-rb-system", 4)
        env = self.env()
        del env["upgrade_mode"]
        env["MstarUpgrade_complete"] = "1"
        self.set_env(env)
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 system\n", self.last_stderr)
        env = self.env()
        self.assertEqual((env.get("upgrade_mode"), env["MstarUpgrade_complete"], env["chroma_armed"]),
                         ("oad", "0", "0"))
        self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
        self.probe_booted()                               # MBOOT did not run it yet: still there
        self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])

    def test_i1_rollback_incomplete_not_rearmed_with_other_file(self):
        # MTKUpgrade.bin is not this install's rollback script: nothing is asked of MBOOT, clean_oad removes it
        self.installed()
        self.fallback_rolled("ota-rb-boot", 4)
        env = self.env()
        del env["upgrade_mode"]
        env["MstarUpgrade_complete"] = "1"
        self.set_env(env)
        self.put("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin", b"vava firmware")
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 boot\n", self.last_stderr)
        self.assertEqual(self.env(), env)
        self.assertEqual(self.upgrade_files(), [])

    def test_i1_clean_oad_still_removes_after_rollback_done(self):
        # ota-rb-done is not a rollback to finish: an unarmed folder is emptied, even with a listed file
        self.installed()
        self.fallback_rolled()
        self.run_helper("booted")
        self.assertEqual(self.status(), "ROLLED_BACK 5\n")
        self.put("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin", self.rb)
        self.put("data/chroma/ota/oad-allow", (hashlib.sha256(self.rb).hexdigest() + "  x\n").encode())
        self.probe_booted()
        self.assertEqual(self.upgrade_files(), [])

    # ---- m-a: MBOOT re-ran the rollback script by itself (cut after the apply's swap), chroma_armed still 1

    def test_ma_rerun_rollback_partial_with_armed(self):
        for mk in ("system", "done"):
            with self.subTest(mk=mk):
                self.applied()
                self.mboot_ran()                          # MTKUpgrade.bin is the rollback script
                # chroma_check's re-ask empties OadUpgradeStatus (the script's "finish" from mboot_ran goes)
                self.set_env({**{k: v for k, v in self.env().items() if k != "OadUpgradeStatus"}, "chroma_ota": mk,
                              "MstarUpgrade_complete": "0", "upgrade_mode": "oad", "chroma_restore": "ota-rb-system"})
                self.put("props", b"ro.chroma.ota.serial=4\n")
                env = self.env()
                self.probe_booted()
                self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 system\n", self.last_stderr)
                self.assertEqual(self.env(), env)
                self.kept("rollback/system.img", "pending", "oad-allow")
                self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
                self.set_env({**self.env(), "chroma_restore": "ota-rb-done", "MstarUpgrade_complete": "1"})
                self.probe_booted()
                self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
                self.assertNotEqual(self.env().get("chroma_armed"), "1")
                self.gone("rollback", "pending", "oad-allow")
                self.set_env(helper_env())
                for n in ("powerctl", "data/chroma/ota/incoming/READY"):
                    if self.exists(n):
                        os.remove(self.p(n))
                self.incoming(self.rel)

    def test_ma_partial_before_swap_still_stale(self):
        # chroma_ota boot: MTKUpgrade.bin is still the apply script, so a partial ota-rb-* is from an older rollback
        self.applied()
        self.mboot_ran("boot", 4)
        self.set_env({**self.env(), "chroma_restore": "ota-rb-boot"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALL_INCOMPLETE 5 boot\n", self.last_stderr)

    # ---- m-b: booted after REFUSED restart reads the signed manifest, not the images

    def test_mb_restart_line_does_not_hash_images(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_fail": "xx"})
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")
        with open(self.p("data/chroma/ota/staged/boot.img"), "r+b") as f:
            f.write(b"\0\1")                              # only apply's full check sees this
        self.set_env(helper_env())
        self.run_helper("booted")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)
        self.run_helper("apply")
        self.assertNotEqual(self.status(), "APPLYING 5 1.2.0\n")
        self.assertFalse(self.exists("powerctl"))

    def test_mb_restart_line_kept_when_manifest_bad(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_fail": "xx"})
        self.run_helper("apply")
        sig = bytearray(self.read("data/chroma/ota/staged/ota.json.sig"))
        sig[0] ^= 1
        self.put("data/chroma/ota/staged/ota.json.sig", bytes(sig))
        self.set_env(helper_env())
        self.run_helper("booted")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")


class TidyTest(HelperBase):
    """fixwave-rereview2.md: Minor 1 (malformed pending under a partial rollback; a stale partial ota-rb-* never
    next to a fresh install), Minor 2 (OadUpgradeStatus counts in "already asked"; at most 3 re-asks), Minor 3
    (STAGED at booted also needs serial > installed and >= min_serial)"""

    PROBE = ReReviewTest.PROBE
    probe_function = ReReviewTest.probe_function
    probe_booted = ReReviewTest.probe_booted
    upgrade_files = ReReviewTest.upgrade_files
    kept = ReReviewTest.kept
    gone = ReReviewTest.gone
    installed = ReReviewTest.installed

    def rollback_stopped(self, marker="ota-rb-system"):
        self.installed()
        self.fallback_rolled(marker, 4)
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 %s\n" % marker[7:], self.last_stderr)

    def mboot_gave_up(self):
        env = self.env()
        env.pop("upgrade_mode", None)
        env["MstarUpgrade_complete"] = "1"
        self.set_env(env)

    # ---- Minor 1

    def test_t1_malformed_pending_keeps_partial_rollback(self):
        self.rollback_stopped()
        self.put("data/chroma/ota/pending", b"garbage\n")
        self.mboot_gave_up()
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 system\n", self.last_stderr)
        self.kept("rollback/system.img", "rollback/boot.img", "oad-allow", "pending")
        self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
        env = self.env()
        self.assertEqual((env.get("upgrade_mode"), env["MstarUpgrade_complete"], env["chroma_armed"]), ("oad", "0", "0"))
        self.fallback_rolled("ota-rb-done", 4)    # MBOOT finished it: the copies can go
        self.probe_booted()
        self.gone("rollback", "pending", "oad-allow")
        self.assertEqual(self.upgrade_files(), [])

    def test_t1_malformed_pending_partial_without_line_serial_0(self):
        self.rollback_stopped()
        self.put("data/chroma/ota/pending", b"garbage\n")
        self.put("data/chroma/ota/status", b"IDLE\n")
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 0 system\n", self.last_stderr)
        self.kept("rollback/system.img")

    def test_t1_stale_partial_refuses_apply(self):
        self.set_env({**helper_env(), "chroma_restore": "ota-rb-boot"})
        self.staged()
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 fallback\n", self.last_stderr)
        self.assertFalse(self.exists("powerctl"))
        self.assertNotEqual(self.env().get("chroma_armed"), "1")
        self.assertEqual(self.upgrade_files(), [])

    # ---- Minor 2

    def test_t2_oad_status_counts_as_not_asked(self):
        self.installed()
        self.fallback_rolled("ota-rb-boot", 4)
        self.set_env({**self.env(), "OadUpgradeStatus": "fail"})
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 boot\n", self.last_stderr)
        env = self.env()
        self.assertNotIn("OadUpgradeStatus", env)
        self.assertEqual((env["upgrade_mode"], env["MstarUpgrade_complete"]), ("oad", "0"))

    def test_t2_at_most_three_asks(self):
        self.rollback_stopped()                   # env as chroma_check left it: nothing asked, nothing counted
        for i in range(3):
            self.mboot_gave_up()
            self.probe_booted()
            self.assertEqual(self.env()["MstarUpgrade_complete"], "0", i)
            self.assertEqual(self.read("data/chroma/ota/rb-asks"), b"%d\n" % (i + 1))
        self.mboot_gave_up()
        env = self.env()
        for _ in range(2):
            self.probe_booted()
            self.assertEqual(self.status(), "ROLLBACK_INCOMPLETE 5 system\n", self.last_stderr)
            self.assertEqual(self.env(), env)     # no fourth ask
            self.kept("rollback/system.img", "pending")
            self.assertEqual(self.upgrade_files(), ["MTKUpgrade.bin"])
        self.fallback_rolled("ota-rb-done", 4)
        self.probe_booted()
        self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
        self.gone("rb-asks", "rollback", "pending")

    # ---- Minor 3

    def restart_refused(self):
        self.staged()
        self.set_env({**helper_env(), "chroma_fail": "xx"})
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")
        self.set_env(helper_env())

    def test_t3_restart_line_kept_when_not_newer(self):
        self.restart_refused()
        self.put("props", b"ro.chroma.ota.serial=5\n")   # a USB install of this release before the restart
        self.run_helper("booted")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")

    def test_t3_restart_line_kept_below_min_serial(self):
        self.restart_refused()
        self.put("props", b"ro.chroma.ota.serial=0\n")
        self.run_helper("booted")
        self.assertEqual(self.status(), "REFUSED 5 restart\n")


_mp_spec = importlib.util.spec_from_file_location("mstar_pack_t", MSTAR)
mstar_pack = importlib.util.module_from_spec(_mp_spec)
_mp_spec.loader.exec_module(mstar_pack)


def script_file(lines, tmpdir):
    """a script-only MBOOT file (0x5020 bytes) with these exact lines, built like mstar-pack.py ota_main"""
    import contextlib, io
    d = tempfile.mkdtemp(prefix="script-", dir=tmpdir)
    out = os.path.join(d, "s.bin")
    b = mstar_pack.Builder()
    b.script += lines
    with open(out + ".dummy", "wb") as f:
        f.write(b"\xff" * mstar_pack.ALIGN)
    b.add_data(out + ".dummy", 0, mstar_pack.ALIGN)
    with contextlib.redirect_stdout(io.StringIO()):
        b.write(out)
    with open(out, "rb") as f:
        data = f.read()
    shutil.rmtree(d)
    return data


CLEAR_END = ["setenv upgrade_mode null", "setenv MstarUpgrade_complete 1", "setenv OadUpgradeStatus finish",
             "setenv force_onetime_direct 1", "saveenv", "reset"]
OLD_END = ["saveenv", "setenv MstarUpgrade_complete 1", "saveenv"]


class RerunFixTest(HelperBase):
    """2026-12-18 device run: MBOOT re-ran MTKUpgrade.bin (by then the rollback script) at the next power-on because
    the apply script left upgrade_mode=oad. The scripts now clear the request and reset; booted reports both ends."""

    def lines(self, mode, boot):
        return mstar_pack.ota_script(mode, self.system_size, boot)

    def tonight(self, armed):
        """the env read on the projector after the re-run (rollback script of the old form, then MBOOT's own end
        values), 3rd_rw/upgrade emptied, the old release (serial 4) running"""
        self.set_env({**self.env(), "chroma_ota": "done", "chroma_restore": "ota-rb-done", "upgrade_mode": "null",
                      "MstarUpgrade_complete": "0", "OadUpgradeStatus": "finish", "chroma_fail": "x",
                      "chroma_armed": armed})
        for f in os.listdir(self.p("data/vendor/3rd_rw/upgrade")):
            os.remove(self.p("data/vendor/3rd_rw/upgrade/" + f))
        self.put("props", b"ro.chroma.ota.serial=4\n")

    def assert_rolled_back(self):
        self.assertEqual(self.status(), "ROLLED_BACK 5\n", self.last_stderr)
        self.assertEqual(self.env()["chroma_armed"], "0")
        for gone in ("staged", "pending", "oad-allow", "rollback", "armed", "rb-asks", "progress"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)

    def test_new_scripts_end_with_clear_and_reset(self):
        for mode in ("ota-apply", "ota-rollback"):
            self.assertEqual(self.lines(mode, NEW_BOOT)[-len(CLEAR_END):], CLEAR_END, mode)

    def test_device_rerun_reports_rolled_back(self):
        for armed in ("0", "1"):
            with self.subTest(armed=armed):
                if armed == "1":
                    self.tearDown()
                    self.setUp()
                self.applied()
                self.tonight(armed)
                self.run_helper("booted")
                self.assert_rolled_back()
                self.assertEqual(self.env()["upgrade_mode"], "null")      # MBOOT's own value, left as it is
                self.run_helper("booted")                                  # next start: the result stays shown
                self.assertEqual(self.status(), "ROLLED_BACK 5\n")

    def test_installed_with_new_end_values(self):
        self.applied()
        self.mboot_ran()
        self.assertEqual((self.env()["upgrade_mode"], self.env()["OadUpgradeStatus"]), ("null", "finish"))
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.env()["chroma_armed"], "1")       # fallback armed until the second good start
        self.assertEqual(self.env()["MstarUpgrade_complete"], "1")
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")
        self.assertEqual(self.env()["chroma_armed"], "0")
        self.assertEqual(self.env()["upgrade_mode"], "null")
        for gone in ("rollback", "oad-allow", "pending", "armed"):
            self.assertFalse(self.exists("data/chroma/ota/" + gone), gone)

    def test_cut_after_swap_before_clear_rolls_back(self):
        # power cut between the swap and the last save: MBOOT runs the rollback script (new form) at power-on
        self.applied()
        self.set_env({**self.env(), "chroma_ota": "system", "chroma_restore": "ota-rb-done", "upgrade_mode": "null",
                      "MstarUpgrade_complete": "1", "OadUpgradeStatus": "finish"})
        self.put("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin", self.rb)
        self.put("props", b"ro.chroma.ota.serial=4\n")
        self.run_helper("booted")
        self.assert_rolled_back()

    def test_fallback_rollback_with_new_end_values(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")                                   # INSTALLED, still armed
        self.set_env({**self.env(), "chroma_armed": "0", "chroma_restore": "ota-rb-done", "upgrade_mode": "null",
                      "MstarUpgrade_complete": "1", "OadUpgradeStatus": "finish"})
        self.put("props", b"ro.chroma.ota.serial=4\n")
        self.run_helper("booted")
        self.assert_rolled_back()

    def test_v9_leftovers_need_booted_then_clear(self):
        # 2026-12-18 retest on v9 with the new helper bound over /system/bin/chroma-ota: the old helper left
        # "APPLYING", pending, armed, staged/ and rollback/ (old-form scripts) after tonight's run. clear alone keeps
        # all of it (an install looks pending); the new helper's booted settles it, then clear, then a stage works.
        self.applied()
        self.tonight("0")
        self.run_helper("clear")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")
        for kept in ("pending", "staged", "rollback"):
            self.assertTrue(self.exists("data/chroma/ota/" + kept), kept)
        self.run_helper("booted", request=False)
        self.assert_rolled_back()
        self.run_helper("clear")
        self.assertEqual(self.status(), "IDLE\n")
        self.incoming(self.rel)
        self.run_helper("stage")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n", self.last_stderr)

    # ---- 2026-12-18 probe (mboot-probe-analysis.md): the new end skips MBOOT's own end, which deletes UpgradeImage;
    # booted removes it after a finished OTA, in the same save as the other keys
    OAD_IMG = "/upgrade/MTKUpgrade.bin"

    def test_upgradeimage_removed_first_good_start(self):
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "UpgradeImage": self.OAD_IMG, "MstarUpgrade_complete": "0"})
        before = self.env()
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
        after = self.env()
        self.assertNotIn("UpgradeImage", after)
        before.pop("UpgradeImage")
        self.assertEqual(after, before)                         # nothing else changed: still armed, complete 0

    def test_upgradeimage_removed_with_settle_in_one_save(self):
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "UpgradeImage": self.OAD_IMG, "upgrade_mode": "oad"})
        self.run_helper("booted")
        env = self.env()
        self.assertNotIn("UpgradeImage", env)
        self.assertNotIn("upgrade_mode", env)
        self.assertIn("UpgradeImage removed", self.read("data/chroma/ota/log").decode())

    def test_upgradeimage_removed_second_good_start(self):
        self.applied()
        self.mboot_ran()
        self.run_helper("booted")
        self.set_env({**self.env(), "UpgradeImage": self.OAD_IMG})
        self.run_helper("booted")
        self.assertEqual(self.status(), "IDLE\n")
        self.assertNotIn("UpgradeImage", self.env())
        self.assertEqual(self.env()["chroma_armed"], "0")

    def test_upgradeimage_removed_after_rollback(self):
        for armed in ("0", "1"):
            with self.subTest(armed=armed):
                if armed == "1":
                    self.tearDown()
                    self.setUp()
                self.applied()
                self.tonight(armed)
                self.set_env({**self.env(), "UpgradeImage": self.OAD_IMG})
                self.run_helper("booted")
                self.assert_rolled_back()
                self.assertNotIn("UpgradeImage", self.env())

    def test_upgradeimage_other_value_kept(self):
        self.applied()
        self.mboot_ran()
        self.set_env({**self.env(), "UpgradeImage": "/MstarUpgrade.bin"})
        self.run_helper("booted")
        self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n")
        self.assertEqual(self.env()["UpgradeImage"], "/MstarUpgrade.bin")

    def test_upgradeimage_left_without_an_ota(self):
        self.set_env({**self.env(), "UpgradeImage": self.OAD_IMG})
        before = self.env()
        self.run_helper("booted")
        self.assertEqual(self.env(), before)

    def test_i2_settle_removes_upgrade_mode(self):
        # review I2: oad with complete=1 does not stop MBOOT (tonight's pass 1), so the first good start removes
        # the request as disarm does; complete 1, the fallback stays armed
        for uc in ("0", "1"):
            with self.subTest(complete=uc):
                if uc == "1":
                    self.tearDown()
                    self.setUp()
                self.applied()
                self.mboot_ran()
                self.set_env({**self.env(), "upgrade_mode": "oad", "MstarUpgrade_complete": uc})
                self.run_helper("booted")
                self.assertEqual(self.status(), "INSTALLED 5 1.2.0\n", self.last_stderr)
                env = self.env()
                self.assertNotIn("upgrade_mode", env)
                self.assertEqual((env["MstarUpgrade_complete"], env["chroma_armed"]), ("1", "1"))

    def test_i2_settle_leaves_null_alone(self):
        self.applied()
        self.mboot_ran()
        before = self.env()
        self.run_helper("booted")
        self.assertEqual(self.env()["upgrade_mode"], "null")
        self.assertEqual(self.env()["MstarUpgrade_complete"], before["MstarUpgrade_complete"])

    def test_i2_oad_with_complete_1_counts_as_armed(self):
        # whatever complete says, upgrade_mode=oad makes MBOOT run MTKUpgrade.bin: clear keeps the copies,
        # apply refuses
        self.staged()
        self.set_env({**helper_env(), "upgrade_mode": "oad", "MstarUpgrade_complete": "1", "chroma_armed": "0"})
        self.run_helper("clear")
        self.assertTrue(self.exists("data/chroma/ota/staged/system.img"))
        self.assertTrue(self.exists("data/chroma/ota/rollback/system.img"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "REFUSED 5 armed\n")

    def test_old_form_apply_script_refused(self):
        lines = self.lines("ota-apply", NEW_BOOT)
        tpl = script_file(lines[:-6] + [lines[-6]] + OLD_END, self.tmp)
        self.incoming(self.release("1.2.0", 5, 1, self.sys_img, self.boot_img, tpl))
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 template\n")

    def test_old_form_rollback_script_refused(self):
        lines = self.lines("ota-rollback", RB_BOOT)
        self.put("system/etc/chroma/ota-rollback.bin", script_file(lines[:-6] + [lines[-6]] + OLD_END, self.tmp))
        self.before = self.snapshot()
        self.run_helper("stage")
        self.assertEqual(self.status(), "REFUSED 5 rollback_script\n")

    def test_script_end_variants_refused(self):
        lines = self.lines("ota-apply", NEW_BOOT)
        i = lines.index("mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0")
        swap = lines[i - 2:i + 1]
        variants = {
            "no reset": lines[:-1],
            "reset twice": lines + ["reset"],
            "line after reset": lines + ["saveenv"],
            "reset early": lines[:3] + ["reset"] + lines[3:],
            "clear before swap": lines[:i - 2] + lines[-6:-1] + swap + ["saveenv", "reset"],
            "other mode value": lines[:-5] + ["setenv upgrade_mode usb"] + lines[-4:],
            "status other": lines[:-3] + ["setenv OadUpgradeStatus x"] + lines[-2:],
            "clear twice": lines[:-1] + ["setenv upgrade_mode null", "reset"],
        }
        for n, (name, v) in enumerate(variants.items()):
            with self.subTest(name=name):
                if n:
                    self.tearDown()
                    self.setUp()
                self.incoming(self.release("1.2.0", 5, 1, self.sys_img, self.boot_img, script_file(v, self.tmp)))
                self.run_helper("stage")
                self.assertEqual(self.status(), "REFUSED 5 template\n", name)

    # ---- progress (scope addition 2026-12-18): bytes checked so far, for the screen's bar

    def progress(self):
        t = self.read("data/chroma/ota/progress").decode()
        self.assertTrue(t.endswith("\n"))
        phase, done, total = t.split()
        return phase, int(done), int(total)

    def test_progress_during_stage(self):
        self.run_helper("stage", kill_at="rb_boot")
        phase, done, total = self.progress()
        self.assertEqual(phase, "stage")
        self.assertTrue(0 < done < total, (done, total))
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/chroma/ota/progress")).st_mode), 0o644)
        # the whole stage: staged files once, the rollback copy three times (hash, copy, read back)
        self.assertEqual(total, TPL_SIZE + NEW_BOOT + self.system_size + 3 * (RB_BOOT + self.system_size))

    def test_progress_during_apply(self):
        self.staged()
        self.assertFalse(self.exists("data/chroma/ota/progress"))
        self.run_helper("apply", kill_at="tpl_written")
        phase, done, total = self.progress()
        self.assertEqual(phase, "apply")
        # staged files, then the rollback copy and its script, then the running system (pieces to write, 2026-12-19)
        self.assertEqual(total, TPL_SIZE + NEW_BOOT + self.system_size + RB_BOOT + self.system_size + TPL_SIZE +
                         self.system_size)
        self.assertTrue(total * 9 // 10 <= done <= total, (done, total))

    def test_progress_gone_after_each_run(self):
        self.staged()
        self.assertFalse(self.exists("data/chroma/ota/progress"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")
        self.assertFalse(self.exists("data/chroma/ota/progress"))

    def test_stale_progress_removed_at_boot(self):
        self.put("data/chroma/ota/progress", b"apply 1 2\n", 0o644)
        self.run_helper("booted")
        self.assertFalse(self.exists("data/chroma/ota/progress"))


@unittest.skipUnless(os.environ.get("CHROMA_OTA_FULL") == "1", "full-size run: CHROMA_OTA_FULL=1 (minutes, 8 GB)")
class FullSizeTest(HelperBase):
    """the real 1,887,436,800-byte system (sparse fakes), stage + apply, no size override in the build"""
    system_size = 1887436800

    def test_full_size_stage_apply(self):
        self.applied()
        self.assertEqual(self.file_sha(self.p("data/chroma/ota/rollback/system.img")),
                         self.file_sha(self.p(BYNAME + "/system")))


ERASE_BOOT_ID = "8d6c2a7e-1f3b-4c55-9e0a-2b7d9c4e6f10\n"


class EraseTest(HelperBase):
    """chroma-ota erase (Prism's Restore Factory Settings): refusals, request file, testkit, stage/apply guard,
    booted's erase result. MPOOL is never written (checked in every test)."""

    def setUp(self):
        super().setUp()
        os.makedirs(self.p("proc/sys/kernel/random"))
        self.put("proc/sys/kernel/random/boot_id", ERASE_BOOT_ID.encode())
        os.makedirs(self.p("cache/chroma"), 0o700)
        os.chmod(self.p("cache/chroma"), 0o700)
        self.put("cache/chroma/erase.support", ERASE_BOOT_ID.encode())   # what the starter leaves at each start
        self.mp0 = self.read(BYNAME + "/MPOOL")
        self.before = self.snapshot()

    def erase(self, word="erase", **kw):
        self.request(word)
        return self.run_helper("erase", request=False, **kw)

    def tearDown(self):
        self.assertEqual(self.read(BYNAME + "/MPOOL"), self.mp0, "erase must never write MPOOL")
        super().tearDown()

    def debuggable(self, on=True):
        self.put("props", b"ro.chroma.ota.serial=4\nro.chroma.version=1.1.0\n" + (b"ro.debuggable=1\n" if on else b""))

    def estatus(self):
        try:
            return self.read("data/chroma/ota/erase-status").decode()
        except FileNotFoundError:
            return None

    def req(self):
        try:
            return self.read("cache/chroma/erase.req").decode()
        except FileNotFoundError:
            return None

    def powerctl(self):
        return self.read("powerctl").decode() if self.exists("powerctl") else None

    def assert_armed(self, mode):
        r = self.req()
        self.assertRegex(r or "", r"\Achroma-erase 1 %s [0-9a-f]{32}\n\Z" % mode, self.last_stderr)
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/erase.req")).st_mode), 0o600)
        self.assertTrue(self.estatus().startswith("ERASE_ARMED "), self.estatus())
        # a plain restart: "reboot,ota" without an update to write leaves MBOOT in standby (device test 2026-12-18)
        self.assertEqual(self.powerctl(), "reboot")
        self.assertFalse(self.exists("data/chroma/ota/incoming/REQUEST"))
        self.assertTrue(self.read("setprops").decode().endswith("sys.chroma.ota=idle\nsys.powerctl=reboot\n"))

    def assert_refused(self, word):
        self.assertTrue((self.estatus() or "").startswith("ERASE_REFUSED_%s " % word), (self.estatus(), self.last_stderr))
        self.assertIsNone(self.req())
        self.assertFalse(self.exists("cache/chroma/testkit"))
        self.assertIsNone(self.powerctl())

    # ---------------------------------------------------------------- accepted

    def test_release_erase(self):
        self.run_helper("erase")
        self.assert_armed("real")
        self.assertFalse(self.exists("cache/chroma/testkit"))
        self.assertIsNone(self.status())                      # the OTA status line is not touched
        self.assertEqual(self.env(), helper_env())

    def test_nonce_differs_each_time(self):
        self.run_helper("erase")
        a = self.req()
        self.run_helper("erase")
        self.assertNotEqual(a, self.req())

    def test_test_build_erase_keeps_testkit(self):
        self.debuggable()
        os.makedirs(self.p("data/chroma/probe"), 0o700)
        self.put("data/chroma/probe/adb_keys", b"KEY\n", 0o600)
        self.put("data/chroma/probe/WifiConfigStore.xml", b"<wifi/>", 0o600)
        self.run_helper("erase")
        self.assert_armed("real")
        self.assertEqual(self.read("cache/chroma/testkit/adb_keys"), b"KEY\n")
        self.assertEqual(self.read("cache/chroma/testkit/WifiConfigStore.xml"), b"<wifi/>")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/testkit")).st_mode), 0o700)
        for f in ("adb_keys", "WifiConfigStore.xml"):
            self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/testkit/" + f)).st_mode), 0o600)

    def test_testkit_never_follows_a_link(self):
        self.debuggable()
        os.makedirs(self.p("data/chroma/probe"), 0o700)
        self.put("data/secret", b"S")
        os.symlink(self.p("data/secret"), self.p("data/chroma/probe/adb_keys"))
        self.run_helper("erase")
        self.assert_refused("TESTKIT")

    def test_erase_bare_and_dry_on_test_builds(self):
        self.debuggable()
        os.makedirs(self.p("data/chroma/probe"), 0o700)
        self.put("data/chroma/probe/adb_keys", b"KEY\n", 0o600)
        self.erase("erase-bare")
        self.assert_armed("real")
        self.assertFalse(self.exists("cache/chroma/testkit"))
        self.erase("erase-dry")
        self.assert_armed("dry")
        self.assertFalse(self.exists("cache/chroma/testkit"))

    def test_staged_download_does_not_block(self):
        self.staged()
        self.run_helper("erase")
        self.assert_armed("real")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")

    def test_stale_files_removed_and_release_drops_old_testkit(self):
        for f in ("erase.state", "erase.result", "erase.failed", "erase.kmsg"):    # kmsg: an earlier request's log
            self.put("cache/chroma/" + f, b"old\n", 0o600)
        os.makedirs(self.p("cache/chroma/testkit"), 0o700)
        self.put("cache/chroma/testkit/adb_keys", b"K", 0o600)
        self.run_helper("erase")
        self.assert_armed("real")
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))), ["erase.req", "erase.support"])

    def test_cache_chroma_made_root_0700(self):
        shutil.rmtree(self.p("cache/chroma"))
        os.makedirs(self.p("cache/chroma"), 0o755)
        self.put("cache/chroma/erase.support", ERASE_BOOT_ID.encode())
        self.run_helper("erase")
        self.assert_armed("real")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma")).st_mode), 0o700)

    # ---------------------------------------------------------------- refused

    def test_wrong_request_word_does_nothing(self):
        self.request("erase-now")
        self.run_helper("erase", request=False)
        self.assertIsNone(self.estatus())
        self.assertIsNone(self.req())
        self.assertIsNone(self.powerctl())

    def test_stage_request_does_not_erase(self):
        self.request("stage")
        self.run_helper("erase", request=False)
        self.assertIsNone(self.req())
        self.assertTrue(self.exists("data/chroma/ota/incoming/REQUEST"))

    def test_dry_and_bare_refused_on_release(self):
        for w in ("erase-dry", "erase-bare"):
            with self.subTest(w=w):
                self.erase(w)
                self.assert_refused("REQUEST")

    def test_boot_image_without_erase_step(self):
        os.remove(self.p("cache/chroma/erase.support"))
        self.run_helper("erase")
        self.assert_refused("BOOT")
        self.put("cache/chroma/erase.support", b"an-older-start\n")
        self.run_helper("erase")
        self.assert_refused("BOOT")

    def test_update_pending_matrix(self):
        cases = [
            ("pending file", lambda: self.put("data/chroma/ota/pending", b"5 1.2.0 0\n")),
            ("malformed pending", lambda: self.put("data/chroma/ota/pending", b"junk\n")),
            ("armed file", lambda: self.put("data/chroma/ota/armed", b"x\n")),
            ("oad-allow", lambda: self.put("data/chroma/ota/oad-allow", b"x\n")),
            ("STAGING", lambda: self.put("data/chroma/ota/status", b"STAGING 5\n")),
            ("APPLYING", lambda: self.put("data/chroma/ota/status", b"APPLYING 5 1.2.0\n")),
            ("INSTALLED", lambda: self.put("data/chroma/ota/status", b"INSTALLED 5 1.2.0\n")),
            ("INSTALL_INCOMPLETE", lambda: self.put("data/chroma/ota/status", b"INSTALL_INCOMPLETE 5 boot\n")),
            ("ROLLBACK_INCOMPLETE", lambda: self.put("data/chroma/ota/status", b"ROLLBACK_INCOMPLETE 5 boot\n")),
            ("chroma_armed", lambda: self.set_env({**helper_env(), "chroma_armed": "1"})),
            ("oad asked", lambda: self.set_env({**helper_env(), "upgrade_mode": "oad", "MstarUpgrade_complete": "0"})),
            ("rollback part way", lambda: self.set_env({**helper_env(), "chroma_restore": "ota-rb-boot"})),
            ("apply part way", lambda: self.set_env({**helper_env(), "chroma_ota": "boot"})),
        ]
        for name, make in cases:
            with self.subTest(case=name):
                for f in ("pending", "armed", "oad-allow", "status", "erase-status"):
                    if self.exists("data/chroma/ota/" + f):
                        os.remove(self.p("data/chroma/ota/" + f))
                self.set_env(helper_env())
                make()
                self.mp0 = self.read(BYNAME + "/MPOOL")
                st = self.status()
                self.run_helper("erase")
                self.assert_refused("UPDATE")
                self.assertEqual(self.status(), st)
        self.set_env(helper_env())
        self.mp0 = self.read(BYNAME + "/MPOOL")

    def test_applied_update_refused(self):
        self.applied()
        os.remove(self.p("powerctl"))
        self.mp0 = self.read(BYNAME + "/MPOOL")
        self.run_helper("erase")
        self.assert_refused("UPDATE")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n")

    def test_cache_problems(self):
        self.put("cache-ro", b"1\n")
        self.run_helper("erase")
        self.assert_refused("CACHE")
        os.remove(self.p("cache-ro"))
        self.put("cache-free", b"4096\n")
        self.run_helper("erase")
        self.assert_refused("CACHE")
        os.remove(self.p("cache-free"))
        # /cache/chroma a link: refused, the link target untouched
        shutil.rmtree(self.p("cache/chroma"))
        os.makedirs(self.p("elsewhere"), 0o700)
        self.put("elsewhere/erase.support", ERASE_BOOT_ID.encode())
        os.symlink(self.p("elsewhere"), self.p("cache/chroma"))
        self.run_helper("erase")
        self.assertTrue(self.estatus().startswith("ERASE_REFUSED_BOOT "), self.estatus())
        self.assertEqual(os.listdir(self.p("elsewhere")), ["erase.support"])
        os.remove(self.p("cache/chroma"))
        shutil.rmtree(self.p("elsewhere"))

    def test_no_cache_at_all(self):
        shutil.rmtree(self.p("cache"))
        self.run_helper("erase")
        self.assert_refused("BOOT")

    def test_env_unreadable(self):
        with open(self.p(BYNAME + "/MPOOL"), "r+b") as f:
            f.seek(OFF1 + 10)
            f.write(b"\x00" * 64)
            f.seek(OFF2 + 10)
            f.write(b"\x00" * 64)
        self.mp0 = self.read(BYNAME + "/MPOOL")
        self.run_helper("erase")
        self.assert_refused("ENV")

    def test_cut_after_request_written(self):
        self.run_helper("erase", kill_at="erase_req_written")
        self.assertRegex(self.req(), r"\Achroma-erase 1 real [0-9a-f]{32}\n\Z")
        self.assertIsNone(self.powerctl())

    # ---------------------------------------------------------------- stage / apply wait for the restart

    def test_stage_and_apply_ignored_while_erase_waits(self):
        self.put("cache/chroma/erase.req", b"chroma-erase 1 real " + b"0" * 32 + b"\n", 0o600)
        self.run_helper("stage")
        self.assertIsNone(self.status())
        self.assertFalse(self.exists("data/chroma/ota/staged"))
        os.remove(self.p("cache/chroma/erase.req"))
        self.staged()
        self.put("cache/chroma/erase.req", b"chroma-erase 1 real " + b"0" * 32 + b"\n", 0o600)
        self.run_helper("apply")
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertFalse(self.exists("data/chroma/ota/pending"))
        self.assertEqual(self.env(), helper_env())

    # ---------------------------------------------------------------- booted

    def test_booted_reports_refusal_once(self):
        self.put("cache/chroma/erase.result", b"refused template-hash\n", 0o600)
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_FAILED \d+ template-hash\n\Z")
        self.assertFalse(self.exists("cache/chroma/erase.result"))
        t = self.estatus()
        self.run_helper("booted")
        self.assertEqual(self.estatus(), t)

    def test_booted_done_result_removed_quietly(self):
        self.put("cache/chroma/erase.result", b"done 1 42 secdiscard\n", 0o600)
        self.run_helper("booted")
        self.assertIsNone(self.estatus())
        self.assertFalse(self.exists("cache/chroma/erase.result"))

    def armed_before_restart(self):
        os.makedirs(self.p("data/chroma/ota"), exist_ok=True)
        self.put("data/chroma/ota/erase-status", b"ERASE_ARMED 1766000000\n", 0o644)

    def test_booted_dry_run_ends_armed(self):
        # device 2026-12-19: erase-status still read ERASE_ARMED after a dry run (Prism's notice job kept waiting)
        self.armed_before_restart()
        self.put("cache/chroma/erase.result", b"dry ok tpl=1 zero=2 runs=3 ranges=4 discard_max=- gran=- zeroes=- "
                 b"sec=- fitrim_ms=35\n", 0o600)
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_DRY_OK \d+\n\Z")
        self.assertFalse(self.exists("cache/chroma/erase.result"))

    def test_booted_done_ends_armed(self):
        self.armed_before_restart()
        self.put("cache/chroma/erase.result", b"done 1 16 discard\n", 0o600)
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_DONE \d+\n\Z")

    def test_booted_failed_result_ends_armed(self):
        self.armed_before_restart()
        self.put("cache/chroma/erase.result", b"failed write 3\n", 0o600)
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_STOPPED \d+ write 3\n\Z")

    def test_booted_armed_without_result_ends(self):
        self.armed_before_restart()
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_NO_RESULT \d+\n\Z")

    def test_booted_armed_kept_while_the_request_waits(self):
        self.armed_before_restart()
        self.put("cache/chroma/erase.req", b"chroma-erase 1 real " + b"0" * 32 + b"\n", 0o600)
        self.run_helper("booted")
        self.assertEqual(self.estatus(), "ERASE_ARMED 1766000000\n")

    def test_booted_other_status_left_alone(self):
        os.makedirs(self.p("data/chroma/ota"), exist_ok=True)
        self.put("data/chroma/ota/erase-status", b"ERASE_REFUSED_UPDATE 1766000000\n", 0o644)
        self.run_helper("booted")
        self.assertEqual(self.estatus(), "ERASE_REFUSED_UPDATE 1766000000\n")
        self.put("cache/chroma/erase.result", b"done 1 16 discard\n", 0o600)
        self.run_helper("booted")
        self.assertEqual(self.estatus(), "ERASE_REFUSED_UPDATE 1766000000\n")

    def test_booted_keeps_the_kmsg(self):
        self.put("cache/chroma/erase.kmsg", b"<3>chroma-erase: erase done\n", 0o600)
        self.put("cache/chroma/erase.result", b"done 1 16 discard\n", 0o600)
        self.run_helper("booted")
        self.assertEqual(self.read("cache/chroma/erase.kmsg"), b"<3>chroma-erase: erase done\n")

    def test_booted_erase_ok_follows_the_boot_image(self):
        self.run_helper("booted")
        self.assertEqual(self.read("data/chroma/ota/erase-ok"), b"1\n")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("data/chroma/ota/erase-ok")).st_mode), 0o644)
        self.put("proc/sys/kernel/random/boot_id", b"next-start\n")     # an older boot image did not mark it
        self.run_helper("booted")
        self.assertFalse(self.exists("data/chroma/ota/erase-ok"))


GUARD = b"chroma-erase 1 real " + b"7" * 32 + b"\n"


class EraseA16Test(HelperBase):
    """chroma-ota built with -DCHROMA_ANDROID=16: its erase files are erase16.*; erase.req is the rollback guard 16's
    starter leaves for 1.0's starter (a wipe if MBOOT rolls back to 13) and the helper never names it."""

    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.helper13 = cls.helper
        cls.helper = os.path.join(cls.tmp, "chroma-ota-a16")
        defs = [] if cls.system_size == 1887436800 else ["-DOTA_TEST_SYSTEM_SIZE=%d" % cls.system_size]
        cls.warnings16 = cls.build_helper(cls.helper, defs + ["-DCHROMA_ANDROID=16"])

    def setUp(self):
        super().setUp()
        os.makedirs(self.p("proc/sys/kernel/random"))
        self.put("proc/sys/kernel/random/boot_id", ERASE_BOOT_ID.encode())
        os.makedirs(self.p("cache/chroma"), 0o700)
        os.chmod(self.p("cache/chroma"), 0o700)
        self.put("cache/chroma/erase16.support", ERASE_BOOT_ID.encode())  # what 16's starter leaves at each start
        self.put("cache/chroma/erase.req", GUARD, 0o600)                   # and its rollback guard
        self.mp0 = self.read(BYNAME + "/MPOOL")

    def tearDown(self):
        self.assertEqual(self.read(BYNAME + "/MPOOL"), self.mp0, "erase must never write MPOOL")
        self.assertEqual(self.read("cache/chroma/erase.req"), GUARD, "the rollback guard was touched")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/erase.req")).st_mode), 0o600)
        super().tearDown()

    def estatus(self):
        try:
            return self.read("data/chroma/ota/erase-status").decode()
        except FileNotFoundError:
            return None

    def test_build_has_no_warnings(self):
        self.assertEqual(self.warnings16.strip(), "")

    def test_a16_helper_never_touches_erase_req(self):
        with open(self.helper, "rb") as f:
            data = f.read()
        self.assertFalse(b"erase.req" in data, "the 16 helper names erase.req")     # not assertNotIn: no binary dump
        self.assertTrue(b"erase16.req" in data)
        with open(self.helper13, "rb") as f:
            self.assertFalse(b"erase16" in f.read(), "the 13 helper names erase16")
        for n in ("erase16.state", "erase16.result", "erase16.failed", "erase16.kmsg"):
            self.put("cache/chroma/" + n, b"old\n", 0o600)
        self.run_helper("erase")
        self.assertRegex(self.read("cache/chroma/erase16.req").decode(), r"\Achroma-erase 1 real [0-9a-f]{32}\n\Z")
        self.assertEqual(stat.S_IMODE(os.stat(self.p("cache/chroma/erase16.req")).st_mode), 0o600)
        self.assertTrue(self.estatus().startswith("ERASE_ARMED "), self.estatus())
        self.assertEqual(sorted(os.listdir(self.p("cache/chroma"))), ["erase.req", "erase16.req", "erase16.support"])

    def test_a16_refusal_keeps_the_guard(self):
        self.put("props", b"ro.chroma.ota.serial=4\nro.chroma.version=1.1.0\nro.debuggable=1\n")
        os.makedirs(self.p("data/chroma/probe"), 0o700)
        self.put("data/secret", b"S")
        os.symlink(self.p("data/secret"), self.p("data/chroma/probe/adb_keys"))
        self.run_helper("erase")
        self.assertTrue(self.estatus().startswith("ERASE_REFUSED_TESTKIT "), self.estatus())
        self.assertFalse(self.exists("cache/chroma/erase16.req"))

    def test_a16_boot_support_is_erase16(self):
        os.remove(self.p("cache/chroma/erase16.support"))
        self.put("cache/chroma/erase.support", ERASE_BOOT_ID.encode())    # 1.0's name: not 16's boot image
        self.run_helper("erase")
        self.assertTrue(self.estatus().startswith("ERASE_REFUSED_BOOT "), self.estatus())

    def test_a16_guard_does_not_block_updates(self):
        self.staged()                                        # the guard is no erase request: stage goes on
        self.put("cache/chroma/erase16.req", b"chroma-erase 1 real " + b"0" * 32 + b"\n", 0o600)
        self.run_helper("apply")                             # 16's own request waits: apply does nothing
        self.assertEqual(self.status(), "STAGED 5 1.2.0\n")
        self.assertFalse(self.exists("data/chroma/ota/pending"))

    def test_a16_booted_reads_erase16_result(self):
        os.makedirs(self.p("data/chroma/ota"), exist_ok=True)
        self.put("data/chroma/ota/erase-status", b"ERASE_ARMED 1766000000\n", 0o644)
        self.put("cache/chroma/erase.result", b"refused request\n", 0o600)    # 1.0's name: not read
        self.put("cache/chroma/erase16.result", b"done 1 16 discard\n", 0o600)
        self.run_helper("booted")
        self.assertRegex(self.estatus(), r"\AERASE_DONE \d+\n\Z")
        self.assertFalse(self.exists("cache/chroma/erase16.result"))
        self.assertEqual(self.read("data/chroma/ota/erase-ok"), b"1\n")


# ---- the fallback hook installed from Android by booted (the release way: the release USB stick has no fallback lines)

STOCK_TXT = os.path.join(REPO, "tools", "fallback", "bootcmd-stock.txt")


def stock_text():
    with open(STOCK_TXT, "rb") as f:
        t = f.read().decode()
    assert t.endswith("\n") and t.count("\n") == 1
    return t[:-1]


def c_string(name):
    """the C string literal static const char NAME[] = "..." "..."; of chroma-ota.c, pieces joined"""
    import re
    with open(os.path.join(OTA, "chroma-ota.c")) as f:
        src = f.read()
    start = src.index("static const char %s[] =" % name)
    body = src[start:src.index(";\n", start)]
    pieces = re.findall(r'"((?:[^"\\]|\\.)*)"', body)
    return "".join(p.replace('\\"', '"').replace("\\\\", "\\") for p in pieces)


class HookTest(HelperBase):
    def stock_env(self, **extra):
        env = {k: v for k, v in helper_env().items() if k not in ("chroma_check", "chroma_armed")}
        env["bootcmd"] = stock_text()
        env.update(extra)
        return env

    def hooked(self):
        return "run chroma_check; " + stock_text()

    def mpool_state(self):
        st = os.stat(self.p(BYNAME + "/MPOOL"))
        return self.read(BYNAME + "/MPOOL"), st.st_mtime_ns

    def log(self):
        try:
            return self.read("data/chroma/ota/log").decode()
        except FileNotFoundError:
            return ""

    def booted_no_write(self):
        before = self.mpool_state()
        time.sleep(0.01)
        self.run_helper("booted")
        self.assertEqual(self.mpool_state(), before, self.last_stderr)

    def test_compiled_texts_equal_the_files(self):
        self.assertEqual(c_string("STOCK_BOOTCMD"), stock_text())
        self.assertEqual(c_string("CHECK_TEXT"), check_text())

    def test_stock_bootcmd_gets_the_hook(self):
        self.set_env(self.stock_env())
        self.before = self.snapshot()
        self.run_helper("booted")
        want = {**self.stock_env(), "bootcmd": self.hooked(), "chroma_check": check_text(),
                "chroma_fallback": "1", "chroma_armed": "0"}
        self.assertEqual(self.env(), want, self.last_stderr)
        self.assertEqual(self.log().count("fallback: hook installed"), 1)
        self.assertEqual(self.read("data/chroma/ota/fallback"), b"ok\n")    # the same start reports ok
        self.booted_no_write()                                                # a second start writes nothing
        self.assertEqual(self.env(), want)
        self.assertEqual(self.log().count("fallback: hook installed"), 1)

    def test_stock_keeps_an_existing_chroma_armed(self):
        self.set_env(self.stock_env(chroma_armed="0", chroma_check="echo old"))
        self.before = self.snapshot()
        self.run_helper("booted")
        env = self.env()
        self.assertEqual((env["bootcmd"], env["chroma_check"], env["chroma_fallback"], env["chroma_armed"]),
                         (self.hooked(), check_text(), "1", "0"), self.last_stderr)

    def test_older_text_replaced(self):
        old = {**helper_env(), "bootcmd": self.hooked(), "chroma_check": check_text().replace("saveenv; reset", "reset"),
               "chroma_fallback": "1"}
        self.set_env(old)
        self.before = self.snapshot()
        self.run_helper("booted")
        self.assertEqual(self.env(), {**old, "chroma_check": check_text()}, self.last_stderr)
        self.assertIn("fallback: chroma_check replaced with the release text", self.log())
        self.assertEqual(self.read("data/chroma/ota/fallback"), b"ok\n")
        self.booted_no_write()

    def test_hooked_and_current_writes_nothing(self):
        env = {**helper_env(), "bootcmd": self.hooked(), "chroma_fallback": "1"}
        self.set_env(env)
        self.before = self.snapshot()
        self.booted_no_write()
        self.assertEqual(self.env(), env)
        self.assertNotIn("fallback: hook", self.log())
        self.assertEqual(self.read("data/chroma/ota/fallback"), b"ok\n")

    def test_other_bootcmd_writes_nothing(self):
        for bc in ("bootm 0x25000000", stock_text() + " ", stock_text().replace("; ", ";"),
                   "run chroma_check; bootm 0x25000000", "run chroma_check;" + stock_text(),
                   "run chroma_check; " + stock_text() + "; echo mine"):
            with self.subTest(bc):
                self.set_env(self.stock_env(bootcmd=bc))
                self.before = self.snapshot()
                self.booted_no_write()
                self.assertIn("fallback: bootcmd is not the stock one, hook not installed", self.log())
                self.assertNotEqual(self.read("data/chroma/ota/fallback"), b"ok\n")
        self.set_env({k: v for k, v in self.stock_env().items() if k != "bootcmd"})   # no bootcmd at all
        self.before = self.snapshot()
        self.booted_no_write()

    def test_unreadable_env_writes_nothing(self):
        for which in (OFF1, OFF2):
            with self.subTest(hex(which)):
                self.set_env(self.stock_env())
                mp = bytearray(self.read(BYNAME + "/MPOOL"))
                mp[which + 8] ^= 1                                  # bad CRC in one copy
                self.put(BYNAME + "/MPOOL", bytes(mp))
                before = self.mpool_state()
                time.sleep(0.01)
                self.run_helper("booted")
                self.assertEqual(self.mpool_state(), before)
                self.assertIn("fallback: env load failed", self.log())
                self.assertEqual(self.read("data/chroma/ota/fallback"), b"env\n")
        # copies that differ in a key outside the hook's and the six: not repaired, nothing written
        mp = bytearray(mpool_bytes(self.stock_env()))
        mp[OFF2:OFF2 + SIZE] = mboot_env.build(self.stock_env(baudrate="9600"))
        self.put(BYNAME + "/MPOOL", bytes(mp))
        before = self.mpool_state()
        time.sleep(0.01)
        self.run_helper("booted")
        self.assertEqual(self.mpool_state(), before)
        self.set_env(helper_env())                                   # tearDown: copies equal again

    def test_armed_waits(self):
        for extra in ({"chroma_armed": "1"}, {"upgrade_mode": "oad", "MstarUpgrade_complete": "1"}):
            with self.subTest(extra):
                os.makedirs(self.p("data/chroma/ota"), exist_ok=True)
                self.set_env(self.stock_env(**extra))
                self.before = self.snapshot()
                self.run_helper("booted")
                self.assertEqual(self.env()["bootcmd"], stock_text(), self.last_stderr)
                self.assertNotIn("chroma_fallback", self.env())
                self.assertIn("hook left for a later start", self.log())

    def test_killed_between_copies_finished_next_start(self):
        self.set_env(self.stock_env())
        self.before = self.snapshot()
        self.run_helper("booted", kill_at="env_copy1")
        mp = self.read(BYNAME + "/MPOOL")
        c1, c2 = mboot_env.parse(mp[OFF1:OFF1 + SIZE]), mboot_env.parse(mp[OFF2:OFF2 + SIZE])
        self.assertEqual((c1["bootcmd"], c2["bootcmd"]), (self.hooked(), stock_text()))
        self.run_helper("booted")                    # copy 1 (the hook) written over copy 2, nothing else saved
        self.assertIn("env copies differed: copy 1 written over copy 2", self.log())
        self.assertEqual(self.env(), c1)
        self.assertEqual(self.read("data/chroma/ota/fallback"), b"ok\n")
        self.booted_no_write()

    def test_env_writer_still_refuses_hook_keys(self):
        with open(os.path.join(OTA, "chroma-ota.c")) as f:
            src = f.read()
        # the hook's keys are set only by hook_install, and saved only there with env_save_hook
        self.assertEqual(src.count("env_save_hook("), 1)
        self.assertEqual(src.count("env_set_hook("), 3)

if __name__ == "__main__":
    unittest.main()
