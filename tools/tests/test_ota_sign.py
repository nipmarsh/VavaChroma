import hashlib, importlib.util, os, shutil, stat, subprocess, tempfile, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PUB1 = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
SIG1 = ("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
        "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
SEED1 = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
L = 2**252 + 27742317777372353535851937790883648493


class OtaSignTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp(prefix="otasign-")
        cls.exe = os.path.join(cls.tmp, "ota-sign")
        subprocess.run(["cc", "-O2", "-o", cls.exe,
                        os.path.join(REPO, "tools/ota/ota-sign.c"),
                        os.path.join(REPO, "tools/ota/tweetnacl.c")], check=True)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def setUp(self):
        self.d = tempfile.mkdtemp(prefix="case-", dir=self.tmp)

    def run_tool(self, *a):
        return subprocess.run([self.exe, *a], capture_output=True).returncode

    def p(self, name):
        return os.path.join(self.d, name)

    def put(self, name, data):
        with open(self.p(name), "wb") as f:
            f.write(data)
        return self.p(name)

    def test_rfc8032_vector1(self):
        pub = self.put("pub", bytes.fromhex(PUB1))
        msg = self.put("msg", b"")
        sig = bytearray.fromhex(SIG1)
        self.assertEqual(self.run_tool("verify", pub, msg, self.put("sig", bytes(sig))), 0)
        sig[10] ^= 0x01
        self.assertEqual(self.run_tool("verify", pub, msg, self.put("sig2", bytes(sig))), 1)

    def rfc(self, sig=None, pub=PUB1):
        return (self.put("pub", bytes.fromhex(pub)), self.put("msg", b""),
                self.put("sig", sig if sig is not None else bytes.fromhex(SIG1)))

    def test_wrong_key_rejected(self):
        _, other = self.keys()
        _, msg, sig = self.rfc()
        self.assertEqual(self.run_tool("verify", other, msg, sig), 1)

    def test_flipped_byte_in_s_rejected(self):
        sig = bytearray.fromhex(SIG1)
        sig[40] ^= 0x01
        self.assertEqual(self.run_tool("verify", *self.rfc(bytes(sig))), 1)

    def test_s_plus_l_rejected(self):
        raw = bytes.fromhex(SIG1)
        s = int.from_bytes(raw[32:], "little")
        mal = raw[:32] + (s + L).to_bytes(32, "little")
        self.assertEqual(self.run_tool("verify", *self.rfc(mal)), 1)

    def test_s_equal_l_rejected(self):
        mal = bytes.fromhex(SIG1)[:32] + L.to_bytes(32, "little")
        self.assertEqual(self.run_tool("verify", *self.rfc(mal)), 1)

    def test_identity_key_forgery_rejected(self):
        ident = "01" + "00" * 31
        pub = self.put("pub", bytes.fromhex(ident))
        sig = self.put("sig", bytes.fromhex(ident) + bytes(32))
        for data in (b"", b"evil manifest"):
            self.assertEqual(self.run_tool("verify", pub, self.put("m", data), sig), 1)

    def test_identity_variants_forgery_rejected(self):
        # plain TweetNaCl accepts these keys with sig = identity || zero S
        sig = self.put("sig", bytes.fromhex("01" + "00" * 31) + bytes(32))
        for k in ("01" + "00" * 30 + "80", "ee" + "ff" * 30 + "7f"):
            pub = self.put("pub", bytes.fromhex(k))
            self.assertEqual(self.run_tool("verify", pub, self.put("m", b"evil"), sig), 1, k)

    def test_small_order_and_noncanonical_keys_rejected(self):
        keys = ["00" * 32, "ec" + "ff" * 30 + "7f", "ff" * 32,
                "ed" + "ff" * 30 + "7f"]  # last: y == p, non-canonical
        _, msg, sig = self.rfc()
        for k in keys:
            self.assertEqual(self.run_tool("verify", self.put("k", bytes.fromhex(k)), msg, sig), 1, k)

    def test_small_order_r_rejected(self):
        raw = bytes.fromhex(SIG1)
        bad = bytes.fromhex("01" + "00" * 31) + raw[32:]
        self.assertEqual(self.run_tool("verify", *self.rfc(bad)), 1)

    # Two forgeries plain TweetNaCl accepts, each refused by ONE strict check only (same as Prism's Ed25519Test).
    KEY_ONLY_PUB = "01" + "00" * 31                          # identity key
    KEY_ONLY_SIG = "58" + "66" * 31 + "01" + "00" * 31       # R = base point B, S = 1
    R_ONLY_SIG = ("01" + "00" * 31 +                         # R = identity, honest RFC key PUB1, empty message
                  "756cf9b1d6f0d7a979b9d2af3dc2bc1294ec7cb6daa20eaff534c024fc57920f")   # S = h*a mod L

    def test_r_only_forgery_derivation(self):
        d = bytearray(hashlib.sha512(bytes.fromhex(SEED1)).digest()[:32])
        d[0] &= 248; d[31] &= 127; d[31] |= 64
        a = int.from_bytes(d, "little")
        r = bytes.fromhex("01" + "00" * 31)
        h = int.from_bytes(hashlib.sha512(r + bytes.fromhex(PUB1)).digest(), "little") % L
        self.assertEqual((r + (h * a % L).to_bytes(32, "little")).hex(), self.R_ONLY_SIG)

    def test_forgery_only_key_check_refuses(self):
        pub = self.put("pub", bytes.fromhex(self.KEY_ONLY_PUB))
        sig = self.put("sig", bytes.fromhex(self.KEY_ONLY_SIG))
        for data in (b"", b"evil manifest"):
            self.assertEqual(self.run_tool("verify", pub, self.put("m", data), sig), 1)

    def test_forgery_only_r_check_refuses(self):
        self.assertEqual(self.run_tool("verify", *self.rfc(bytes.fromhex(self.R_ONLY_SIG))), 1)

    def test_rfc_secret_key_signs_vector1(self):
        priv = self.put("rfc.priv", bytes.fromhex(SEED1 + PUB1))
        msg = self.put("empty", b"")
        sig = self.p("out.sig")
        self.assertEqual(self.run_tool("sign", priv, msg, sig), 0)
        with open(sig, "rb") as f:
            self.assertEqual(f.read(), bytes.fromhex(SIG1))
        pub = self.p("out.pub")
        self.assertEqual(self.run_tool("pub", priv, pub), 0)
        with open(pub, "rb") as f:
            self.assertEqual(f.read(), bytes.fromhex(PUB1))

    def test_damaged_private_key_refused(self):
        bad = bytearray.fromhex(SEED1 + PUB1)
        bad[40] ^= 0x01
        priv = self.put("bad.priv", bytes(bad))
        self.assertEqual(self.run_tool("pub", priv, self.p("o.pub")), 2)
        self.assertEqual(self.run_tool("sign", priv, self.put("m", b"x"), self.p("o.sig")), 2)
        self.assertFalse(os.path.exists(self.p("o.sig")))

    def test_bad_signature_length_rejected(self):
        raw = bytes.fromhex(SIG1)
        for sig in (raw[:63], raw + b"\0"):
            self.assertEqual(self.run_tool("verify", *self.rfc(sig)), 1)

    def test_oversized_input_refused(self):
        big = self.p("big")
        with open(big, "wb") as f:
            f.truncate(65 << 20)
        priv, _ = self.keys()
        self.assertEqual(self.run_tool("sign", priv, big, self.p("big.sig")), 2)

    def test_keygen_refuses_git_file_worktree(self):
        wt = self.p("wt")
        os.mkdir(wt)
        with open(os.path.join(wt, ".git"), "w") as f:
            f.write("gitdir: /nonexistent\n")
        self.assertNotEqual(self.run_tool("keygen", os.path.join(wt, "k"), self.p("p")), 0)
        self.assertFalse(os.path.exists(os.path.join(wt, "k")))

    def keys(self):
        priv, pub = self.p("k.priv"), self.p("k.pub")
        self.assertEqual(self.run_tool("keygen", priv, pub), 0)
        return priv, pub

    def test_keygen_sign_verify_roundtrip(self):
        priv, pub = self.keys()
        self.assertEqual(os.path.getsize(priv), 64)
        self.assertEqual(os.path.getsize(pub), 32)
        f = self.put("f.bin", os.urandom(5000))
        sig = self.p("f.sig")
        self.assertEqual(self.run_tool("sign", priv, f, sig), 0)
        self.assertEqual(os.path.getsize(sig), 64)
        self.assertEqual(self.run_tool("verify", pub, f, sig), 0)
        pub2 = self.p("p2")
        self.assertEqual(self.run_tool("pub", priv, pub2), 0)
        with open(pub2, "rb") as a, open(pub, "rb") as b:
            self.assertEqual(a.read(), b.read())
        with open(f, "rb") as fh:
            data = bytearray(fh.read())
        data[100] ^= 0xFF
        self.put("f.bin", bytes(data))
        self.assertEqual(self.run_tool("verify", pub, f, sig), 1)

    def test_keygen_refuses_repo_path(self):
        priv = os.path.join(REPO, "x.key")
        pub = self.p("p")
        self.assertNotEqual(self.run_tool("keygen", priv, pub), 0)
        self.assertFalse(os.path.exists(priv))
        self.assertFalse(os.path.exists(pub))

    def test_keygen_refuses_overwrite(self):
        priv, pub = self.keys()
        before = open(priv, "rb").read()
        self.assertNotEqual(self.run_tool("keygen", priv, self.p("other.pub")), 0)
        self.assertEqual(open(priv, "rb").read(), before)
        self.assertFalse(os.path.exists(self.p("other.pub")))

    def test_private_key_mode_0600(self):
        priv, _ = self.keys()
        self.assertEqual(stat.S_IMODE(os.stat(priv).st_mode), 0o600)


SIZES_HARNESS = r"""
#include <stdio.h>
#include <stdlib.h>
#include "ota-manifest.h"
int main(int argc, char **argv) {
  static char buf[OTA_JSON_MAX + 1];
  struct manifest m;
  FILE *f = fopen(argv[1], "rb");
  size_t n = fread(buf, 1, sizeof buf, f);
  fclose(f);
  if (manifest_parse(buf, n, &m)) return 2;
  printf("%d", manifest_sizes_ok(argc > 2 ? NULL : &m));
  return 0;
}
"""


class ManifestSizesTest(unittest.TestCase):
    """manifest_sizes_ok in tools/ota/ota-manifest.c: the same size limits as Prism's OtaPolicy."""

    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location(
            "chroma_ota_fixture", os.path.join(REPO, "tools/tests/test_chroma_ota.py"))
        cls.fx = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.fx)
        cls.tmp = tempfile.mkdtemp(prefix="otasizes-")
        src = os.path.join(cls.tmp, "h.c")
        with open(src, "w") as f:
            f.write(SIZES_HARNESS)
        cls.exe = os.path.join(cls.tmp, "h")
        subprocess.run(["cc", "-I", os.path.join(REPO, "tools/ota"), "-o", cls.exe,
                        src, os.path.join(REPO, "tools/ota/ota-manifest.c"),
                        os.path.join(REPO, "tools/ota/tweetnacl.c")], check=True, capture_output=True)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def ok(self, **change):
        fields = [(k, change.get(k, v)) for k, v in self.fx.FIXTURE_FIELDS]
        path = os.path.join(self.tmp, "ota.json")
        with open(path, "wb") as f:
            f.write(self.fx.canonical(fields))
        r = subprocess.run([self.exe, path], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, change)
        return r.stdout == "1"

    def test_fixture_ok(self):
        self.assertTrue(self.ok())

    def test_system_size_exact(self):
        self.assertFalse(self.ok(system_size=1887436801))
        self.assertFalse(self.ok(system_size=1887436799))
        self.assertFalse(self.ok(system_size=1887436288))

    def test_boot_size(self):
        self.assertTrue(self.ok(boot_size=33554432))
        self.assertTrue(self.ok(boot_size=512))
        for bad in (0, 33554433, 33554944, 16777217):
            self.assertFalse(self.ok(boot_size=bad), bad)

    def test_gz_and_apply_caps(self):
        sys_max, boot_max, apply_max = 1887436800 + 1048576, 33554432 + 65536, 1048576
        self.assertTrue(self.ok(system_gz_size=sys_max))
        self.assertTrue(self.ok(system_gz_size=1))
        self.assertTrue(self.ok(boot_gz_size=boot_max))
        self.assertTrue(self.ok(apply_size=apply_max))
        for k, bad in (("system_gz_size", 0), ("system_gz_size", sys_max + 1), ("system_gz_size", 2**63 - 1),
                       ("boot_gz_size", 0), ("boot_gz_size", boot_max + 1),
                       ("apply_size", 0), ("apply_size", apply_max + 1), ("apply_size", 2**63 - 1)):
            self.assertFalse(self.ok(**{k: bad}), (k, bad))

    def test_null_refused(self):
        path = os.path.join(self.tmp, "ota.json")
        with open(path, "wb") as f:
            f.write(self.fx.FIXTURE_JSON)
        self.assertEqual(subprocess.run([self.exe, path, "null"], capture_output=True, text=True).stdout, "0")


if __name__ == "__main__":
    unittest.main()
