"""Tests for tools/native-lib-check.py with small fake ELF files, APKs and dexdump text (no device files)."""
import importlib.util
import io
import os
import shutil
import struct
import subprocess
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
SPEC = importlib.util.spec_from_file_location("native_lib_check", os.path.join(TOOLS, "native-lib-check.py"))
nlc = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(nlc)
MKE2FS = "/opt/homebrew/opt/e2fsprogs/sbin/mke2fs"


def make_elf(soname="", needed=(), defined=(), undefined=(), weak_undefined=(), sections=True):
    """A tiny ELF32 ARM shared object with .dynsym/.dynstr/.dynamic (and PT_LOAD/PT_DYNAMIC + DT_HASH)."""
    strtab = b"\0"
    offs = {}

    def s(x):
        nonlocal strtab
        if x not in offs:
            offs[x] = len(strtab)
            strtab += x.encode() + b"\0"
        return offs[x]
    syms = [(0, 0, 0)]                      # (name, info, shndx)
    for n in defined:
        syms.append((s(n), (1 << 4) | 2, 5))
    for n in undefined:
        syms.append((s(n), (1 << 4) | 2, 0))
    for n in weak_undefined:
        syms.append((s(n), (2 << 4) | 2, 0))
    dyn = [(1, s(n)) for n in needed]
    if soname:
        dyn.append((14, s(soname)))
    ehsize, phsize = 52, 32
    base = ehsize + 2 * phsize
    symoff = base
    symdata = b"".join(struct.pack("<IIIBBH", n, 0, 0, i, 0, sh) for n, i, sh in syms)
    hashoff = symoff + len(symdata)
    hashdata = struct.pack("<II", 1, len(syms)) + struct.pack("<I", 0) + struct.pack("<%dI" % len(syms), *([0] * len(syms)))
    stroff = hashoff + len(hashdata)
    dynoff = stroff + len(strtab)
    dyn_full = dyn + [(5, stroff), (6, symoff), (4, hashoff), (0, 0)]
    dyndata = b"".join(struct.pack("<iI", t, v) for t, v in dyn_full)
    end = dynoff + len(dyndata)
    shstr = b"\0.dynsym\0.dynstr\0.dynamic\0.shstrtab\0.text\0"
    shstroff = end
    shoff = shstroff + len(shstr)
    shoff += (-shoff) % 4
    shdrs = [struct.pack("<10I", *([0] * 10)),
             struct.pack("<10I", 1, 11, 2, symoff, symoff, len(symdata), 2, 1, 4, 16),
             struct.pack("<10I", 9, 3, 2, stroff, stroff, len(strtab), 0, 0, 1, 0),
             struct.pack("<10I", 17, 6, 3, dynoff, dynoff, len(dyndata), 2, 0, 4, 8),
             struct.pack("<10I", 26, 3, 0, 0, shstroff, len(shstr), 0, 0, 1, 0),
             struct.pack("<10I", 36, 1, 6, 0, 0, 0, 0, 0, 4, 0)]
    nsh = len(shdrs) if sections else 0
    eh = b"\x7fELF" + bytes([1, 1, 1]) + b"\0" * 9 + struct.pack(
        "<HHIIIIIHHHHHH", 3, 40, 1, 0, ehsize, shoff if sections else 0, 0x5000000, ehsize, phsize, 2, 40, nsh, 4)
    ph = struct.pack("<8I", 1, 0, 0, 0, end, end, 5, 0x1000) + struct.pack("<8I", 2, dynoff, dynoff, dynoff,
                                                                          len(dyndata), len(dyndata), 6, 4)
    body = eh + ph + symdata + hashdata + strtab + dyndata + shstr
    body += b"\0" * (shoff - len(body))
    return body + b"".join(shdrs)


def readtext(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)


def make_apk(path, libs=None, dex=b"dex\n035\0", align=True, compress=False):
    """libs: {'armeabi-v7a/libx.so': bytes}"""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("classes.dex", dex)
        for name, data in (libs or {}).items():
            zi = zipfile.ZipInfo("lib/" + name)
            zi.compress_type = zipfile.ZIP_DEFLATED if compress else zipfile.ZIP_STORED
            if align and not compress:
                # pad with an extra field so the data starts on a 4096 boundary
                cur = z.fp.tell() if hasattr(z.fp, "tell") else 0
                hdr = cur + 30 + len(zi.filename)
                pad = (-(hdr + 4)) % 4096
                zi.extra = struct.pack("<HH", 0xD935, pad) + b"\0" * pad
            z.writestr(zi, data)


def libc():
    return make_elf("libc.so", defined=["malloc", "free", "printf", "__cxa_finalize"])


class FakeSystem:
    """An unpacked device tree: /system/lib, /system/app/<A>/<A>.apk, /system/bin/app_process32, /vendor/lib."""

    def __init__(self):
        self.root = tempfile.mkdtemp(prefix="nlc-sys-")
        self.vendor = tempfile.mkdtemp(prefix="nlc-ven-")
        write(self.p("/system/lib/libc.so"), libc())
        write(self.p("/system/lib/liblog.so"), make_elf("liblog.so", ["libc.so"], ["__android_log_print"],
                                                         ["malloc"]))
        write(self.p("/system/bin/app_process32"), make_elf("", ["libc.so"], ["main_exe_sym"]))

    def p(self, path):
        return os.path.join(self.root, path.lstrip("/"))

    def v(self, path):
        return os.path.join(self.vendor, "vendor", path.lstrip("/"))

    def cleanup(self):
        shutil.rmtree(self.root, ignore_errors=True)
        shutil.rmtree(self.vendor, ignore_errors=True)


def run_check(fake, *extra, dexdump_out=None, expected_text=""):
    exp = os.path.join(fake.root, "expected.txt")
    with open(exp, "w") as f:
        f.write(expected_text)
    args = ["--system-dir", fake.root, "--expected", exp, "--progress"] + list(extra)
    if "--system-only" not in extra:
        args += ["--vendor-dir", fake.vendor]
    out, err = io.StringIO(), io.StringIO()
    orig = nlc.run_dexdump
    if dexdump_out is not None:
        nlc.run_dexdump = lambda _d, _p: nlc.scan_dexdump(dexdump_out.splitlines())
        args += ["--dexdump", "/bin/sh"]
    else:
        args += ["--no-dex"]
    ns = nlc_parse(args)
    try:
        code = nlc.run(ns, out=out, err=err)
    finally:
        nlc.run_dexdump = orig
    return code, out.getvalue(), err.getvalue()


def nlc_parse(argv):
    import argparse
    holder = {}
    real = nlc.run

    def capture(a, **_k):
        holder["a"] = a
        return 0
    nlc.run = capture
    try:
        nlc.main(argv)
    finally:
        nlc.run = real
    return holder["a"]


DEXDUMP = """\
000100:                                        |[000100] com.ex.Native.<clinit>:()V
000110: 1a00 0100                              |0000: const-string v0, "good" // string@0100
000114: 7110 0200 0000                         |0002: invoke-static {v0}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0002
00011a: 1a00 0101                              |0005: const-string v0, "gone" // string@0101
00011e: 7110 0200 0000                         |0007: invoke-static {v0}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0002
000120:                                        |[000120] com.ex.Other.x:()V
000130: 1a01 0102                              |0000: const-string v1, "badsym" // string@0102
000134: 6e10 0300 0100                         |0002: invoke-static {v1}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0003
000136: 6e20 0400 1200                         |0005: invoke-virtual {v2, v1}, Ljava/lang/Runtime;.loadLibrary:(Ljava/lang/String;)V // method@0004
"""


class ElfParsing(unittest.TestCase):
    def test_sections(self):
        i = nlc.parse_elf(make_elf("libx.so", ["liba.so", "libb.so"], ["f1", "f2"], ["u1"], ["w1"]))
        self.assertTrue(i.ok, i.error)
        self.assertEqual(i.machine, 40)
        self.assertEqual(i.soname, "libx.so")
        self.assertEqual(i.needed, ["liba.so", "libb.so"])
        self.assertEqual(i.defined, {"f1", "f2"})
        self.assertEqual(i.undefined, {"u1"})        # weak undefined is not required

    def test_segments_only(self):
        i = nlc.parse_elf(make_elf("liby.so", ["libc.so"], ["g"], ["h"], sections=False))
        self.assertTrue(i.ok, i.error)
        self.assertEqual(i.needed, ["libc.so"])
        self.assertEqual(i.defined, {"g"})
        self.assertEqual(i.undefined, {"h"})

    def test_not_elf(self):
        i = nlc.parse_elf(b"hello world" * 10)
        self.assertFalse(i.ok)


class DexScan(unittest.TestCase):
    def test_names_and_dynamic(self):
        text = DEXDUMP + """\
000140:                                        |[000140] com.ex.Dyn.y:(Ljava/lang/String;)V
000150: 7110 0200 0300                         |0000: invoke-static {v3}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0002
000160: 1a00 0105                              |0003: const-string v0, "/system/lib/libabs.so" // string@0105
000164: 7110 0500 0000                         |0005: invoke-static {v0}, Ljava/lang/System;.load:(Ljava/lang/String;)V // method@0005
000170: 1a00 0106                              |0008: const-string v0, "stale" // string@0106
000174: 0c00                                   |000a: move-result-object v0
000176: 7110 0200 0000                         |000b: invoke-static {v0}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0002
000180: 1a04 0107                              |000e: const-string v4, "relinked" // string@0107
000184: 7130 0600 5403                         |0010: invoke-static {v5, v4, v3}, Lcom/getkeepsafe/relinker/ReLinker;.loadLibrary:(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V // method@0006
000190: 1a00 0108                              |0013: const-string v0, "unrelated" // string@0108
"""
        got = nlc.scan_dexdump(text.splitlines())
        self.assertIn(("loadLibrary", "good"), got)
        self.assertIn(("loadLibrary", "gone"), got)
        self.assertIn(("loadLibrary", "badsym"), got)
        self.assertEqual(got.count(("loadLibrary", "badsym")), 2)   # System + Runtime.getRuntime()
        self.assertIn(("loadLibrary", None), got)                    # computed name
        self.assertIn(("load", "/system/lib/libabs.so"), got)
        self.assertIn(("loadLibrary", "relinked"), got)
        self.assertNotIn(("loadLibrary", "stale"), got)              # register overwritten before the call
        self.assertNotIn(("loadLibrary", "unrelated"), got)

    def test_bytes_lines(self):
        got = nlc.scan_dexdump([ln.encode() for ln in DEXDUMP.splitlines()])
        self.assertIn(("loadLibrary", "good"), got)
        self.assertEqual(got.count(("loadLibrary", "badsym")), 2)

    def test_range_registers(self):
        text = """\
000100:                                        |[000100] a.b.c:()V
000110: 1a10 0100                              |0000: const-string v16, "rng" // string@0100
000114: 7710 0200 1000                         |0002: invoke-static/range {v16 .. v16}, Ljava/lang/System;.loadLibrary:(Ljava/lang/String;)V // method@0002
"""
        self.assertEqual(nlc.scan_dexdump(text.splitlines()), [("loadLibrary", "rng")])

    def test_prefilter(self):
        self.assertTrue(nlc.dex_may_load(b"xx\x0bloadLibrary\0"))
        self.assertFalse(nlc.dex_may_load(b"nothing here"))


class Helpers(unittest.TestCase):
    def test_libname(self):
        for n in ("androidcap", "libandroidcap.so", "/system/lib/libandroidcap.so"):
            self.assertEqual(nlc.libname(n), "androidcap")

    def test_expected_file(self):
        d = tempfile.mkdtemp()
        p = os.path.join(d, "e.txt")
        with open(p, "w") as f:
            f.write("# c\n\nEShareServer:androidcap  dead code (B11)\n*:libfoo.so  everywhere\n")
        e = nlc.read_expected(p)
        self.assertEqual(e[("EShareServer", "androidcap")], "dead code (B11)")
        self.assertEqual(e[("*", "foo")], "everywhere")
        with open(p, "w") as f:
            f.write("nocolon reason\n")
        with self.assertRaises(nlc.ToolError):
            nlc.read_expected(p)
        shutil.rmtree(d)

    def test_repo_expected_file_parses(self):
        e = nlc.read_expected(nlc.DEFAULT_EXPECTED)
        self.assertIn(("EShareServer", "androidcap"), e)
        self.assertIn(("EAirPlay", "tvmanager_jni"), e)
        self.assertTrue(all(r for r in e.values()), "every expected line needs a reason")

    def test_forbidden_paths(self):
        for p in ("/keybin", "/x/tvcertificate/a", "/factory/x", "/backup/keybin.img", "/factory_a.img"):
            self.assertTrue(nlc.forbidden(p), p)
        for p in ("/system/lib/libfactorymanager_jni.so", "/vendor/lib/libc.so"):
            self.assertFalse(nlc.forbidden(p), p)

    def test_progress_line_fits(self):
        pr = nlc.Progress(io.StringIO(), enabled=True)
        for cols in (20, 40, 80, 200):
            ln = pr.line(72, 100, "a very long label " * 5, (1012e6, 1407e6), cols=cols)
            self.assertLess(len(ln), cols)
            self.assertNotIn("\n", ln)
        self.assertIn("72%", pr.line(72, 100, "", cols=80))
        s = io.StringIO()
        pr = nlc.Progress(s, enabled=True)
        pr.update(5, 5, "x")
        self.assertTrue(s.getvalue().startswith("\r\033[K["))
        self.assertNotIn("\n", s.getvalue())

    def test_ls_p_and_blocks(self):
        text = ("debugfs: ls -p \"/system/lib\"\n/1/040755/0/0/.//\n/2/040755/0/0/..//\n"
                "/9/100644/0/0/libc++.so/487448/\n/10/120644/0/0/libc.so/44/\n/11/040755/0/0/hw//\n"
                "debugfs: ls -p \"/nope\"\n")
        b = nlc.split_debugfs_blocks(text)
        self.assertEqual([c for c, _ in b], ['ls -p "/system/lib"', 'ls -p "/nope"'])
        ents = nlc.parse_ls_p(b[0][1])
        self.assertEqual(ents["libc++.so"].kind, "f")
        self.assertEqual(ents["libc++.so"].size, 487448)
        self.assertEqual(ents["libc.so"].kind, "l")
        self.assertEqual(ents["hw"].kind, "d")
        self.assertEqual(nlc.parse_ls_p(b[1][1]), {})


class EndToEnd(unittest.TestCase):
    def setUp(self):
        self.f = FakeSystem()
        f = self.f
        # libgood: needs liblog (system) and libvend (vendor), all symbols resolvable.
        write(f.v("/lib/libvend.so"), make_elf("libvend.so", ["libc.so"], ["vend_fn"], ["free"]))
        good = make_elf("libgood.so", ["liblog.so", "libvend.so"], ["Java_x"],
                        ["__android_log_print", "vend_fn", "main_exe_sym"], ["maybe_weak"])
        # libbadsym: needs a symbol nobody defines (like the MStar-patched libmedia ones).
        badsym = make_elf("libbadsym.so", ["libc.so"], [], ["_ZN7android9MStarOnlyEv", "malloc"])
        # libchain: needs a library that does not exist.
        chain = make_elf("libchain.so", ["libnowhere.so"], [], [])
        make_apk(f.p("/system/app/Demo/Demo.apk"),
                 {"armeabi-v7a/libgood.so": good, "armeabi-v7a/libbadsym.so": badsym,
                  "armeabi-v7a/libchain.so": chain, "arm64-v8a/libgood.so": b"ignored"},
                 dex=b"dex\n035\0\x0bloadLibrary\0")
        make_apk(f.p("/system/app/Plain/Plain.apk"))
        write(f.p("/system/app/Extracted/lib/arm/libext.so"), make_elf("libext.so", ["libc.so"], [], ["printf"]))
        make_apk(f.p("/system/app/Extracted/Extracted.apk"))
        make_apk(f.p("/system/priv-app/Squeezed/Squeezed.apk"),
                 {"armeabi/libz1.so": make_elf("libz1.so", ["libc.so"])}, compress=True)

    def tearDown(self):
        self.f.cleanup()

    def test_full_table(self):
        code, out, err = run_check(self.f, dexdump_out=DEXDUMP)
        self.assertEqual(code, 1, out)
        lines = out.splitlines()
        row = {}
        for ln in lines:
            for lib in ("good", "gone", "badsym", "chain", "ext", "z1"):
                parts = ln.split()
                if lib in parts:
                    row[lib] = ln
        self.assertIn("OK", row["good"])
        self.assertIn("MISSING LIB *", row["gone"])
        self.assertIn("libgone.so not found", row["gone"])
        self.assertIn("MISSING SYMBOL *", row["badsym"])
        self.assertIn("_ZN7android9MStarOnlyEv", row["badsym"])
        self.assertNotIn("malloc", row["badsym"])
        self.assertIn("libnowhere.so (needed by libchain.so)", row["chain"])
        self.assertIn("OK", row["ext"])
        self.assertIn("NOT LOADABLE *", row["z1"])
        self.assertIn("compressed", row["z1"])
        self.assertNotIn("Plain", "\n".join(lines[5:-3]))      # no native code: not listed without --all
        self.assertIn("RESULT: FAIL (4 unexpected", out)
        self.assertTrue(err.startswith("\r\033[K") or err == "")
        self.assertNotIn("\n", err)

    def test_expected_makes_it_pass(self):
        exp = ("Demo:gone  test reason\nDemo:libbadsym.so  patched libmedia\n*:chain  anywhere\n"
               "Squeezed:z1  compressed on purpose\nDemo:neverfails  stale entry\n")
        code, out, _ = run_check(self.f, dexdump_out=DEXDUMP, expected_text=exp)
        self.assertEqual(code, 0, out)
        self.assertIn("RESULT: PASS", out)
        self.assertIn("[test reason]", out)
        self.assertIn("Demo:neverfails", out.split("can be removed")[1])

    def test_vendor_libs_use_vndk_apex_first(self):
        f = self.f
        # /system has a new libhidlbase without the old symbol; the VNDK v28 APEX has the Android 9 one.
        write(f.p("/system/lib/libhidlbase.so"), make_elf("libhidlbase.so", ["libc.so"], ["getBnMap"]))
        write(f.p("/system/system_ext/apex/com.android.vndk.v28/lib/libhidlbase.so"),
              make_elf("libhidlbase.so", ["libc.so"], ["gBnConstructorMap"]))
        write(f.v("/lib/vendor.x@1.0.so"), make_elf("vendor.x@1.0.so", ["libhidlbase.so"], [], ["gBnConstructorMap"]))
        write(f.p("/system/lib/libtv_jni.so"), make_elf("libtv_jni.so", ["vendor.x@1.0.so"], [], []))
        dex = DEXDUMP.replace('"gone"', '"tv_jni"')
        code, out, _ = run_check(f, "--verbose", dexdump_out=dex)
        tv = [ln for ln in out.splitlines() if " tv_jni " in ln][0]
        self.assertIn("OK", tv)
        self.assertIn("com.android.vndk.v28", out)
        # without the APEX the old symbol is missing
        shutil.rmtree(f.p("/system/system_ext/apex"))
        code, out, _ = run_check(f, "--verbose", dexdump_out=dex)
        tv = [ln for ln in out.splitlines() if " tv_jni " in ln][0]
        self.assertIn("MISSING SYMBOL", tv)
        self.assertIn("gBnConstructorMap", tv)

    def test_system_load_path_must_exist(self):
        dex = DEXDUMP.replace('"gone" // string@0101', '"/system/lib/libgood.so" // string@0101').replace(
            "|0007: invoke-static {v0}, Ljava/lang/System;.loadLibrary:", "|0007: invoke-static {v0}, Ljava/lang/System;.load:")
        _code, out, _ = run_check(self.f, dexdump_out=dex)
        ln = [x for x in out.splitlines() if "/system/lib/libgood.so" in x][0]
        self.assertIn("MISSING LIB *", ln)
        self.assertIn("probably a fallback", ln)

    def test_ok_rows_collapse(self):
        _code, out, _ = run_check(self.f, dexdump_out=DEXDUMP.replace('"badsym"', '"chain"'))
        self.assertNotIn("(2 libs)", out)
        _code, out, _ = run_check(self.f, "--verbose", dexdump_out=DEXDUMP)
        self.assertIn(" good ", out)

    def test_system_only_flags_vendor_libs(self):
        code, out, _ = run_check(self.f, "--system-only", dexdump_out=DEXDUMP)
        self.assertEqual(code, 1)
        self.assertIn("libvend.so (needed by libgood.so)", out)
        self.assertIn("vendor libraries not checked", out)

    def test_all_lists_plain_apps(self):
        _code, out, _ = run_check(self.f, "--all")
        self.assertIn("Plain", out)
        self.assertIn("OK (no native code)", out)

    def test_missing_vendor_choice_is_usage_error(self):
        args = nlc_parse(["--system-dir", self.f.root, "--no-dex"])
        self.assertEqual(nlc.run(args, out=io.StringIO(), err=io.StringIO()), 2)

    def test_missing_tool_reported(self):
        args = nlc_parse(["--system-dir", self.f.root, "--system-only", "--dexdump", "/nonexistent/dexdump"])
        err = io.StringIO()
        self.assertEqual(nlc.run(args, out=io.StringIO(), err=err), 2)
        self.assertIn("missing tool", err.getvalue())


@unittest.skipUnless(os.access(MKE2FS, os.X_OK) and nlc.find_tool("debugfs"), "e2fsprogs not installed")
class DebugfsImage(unittest.TestCase):
    """Builds a real (tiny) ext4 image with mke2fs -d and reads it back through debugfs, symlinks and APEX too."""

    def test_image_with_symlinks_and_apex(self):
        d = tempfile.mkdtemp(prefix="nlc-img-")
        try:
            tree = os.path.join(d, "tree")
            write(os.path.join(tree, "system/system_ext/apex/com.android.runtime/lib/bionic/libc.so"), libc())
            os.makedirs(os.path.join(tree, "system/lib"))
            os.symlink("/apex/com.android.runtime/lib/bionic/libc.so", os.path.join(tree, "system/lib/libc.so"))
            os.makedirs(os.path.join(tree, "apex"))
            write(os.path.join(tree, "system/bin/app_process32"), make_elf("", ["libc.so"]))
            make_apk(os.path.join(tree, "system/app/A/A.apk"),
                     {"armeabi-v7a/liba.so": make_elf("liba.so", ["libc.so"], [], ["malloc", "nope_sym"])})
            img = os.path.join(d, "system.img")
            subprocess.run([MKE2FS, "-q", "-t", "ext4", "-d", tree, img, "8M"], check=True,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            exp = os.path.join(d, "e.txt")
            open(exp, "w").close()
            args = nlc_parse([img, "--system-only", "--no-dex", "--expected", exp])
            out = io.StringIO()
            code = nlc.run(args, out=out, err=io.StringIO())
            self.assertEqual(code, 1, out.getvalue())
            self.assertIn("nope_sym", out.getvalue())
            self.assertNotIn("malloc", out.getvalue())          # found through the symlink into the APEX
            self.assertNotIn("could not read", out.getvalue())
        finally:
            shutil.rmtree(d, ignore_errors=True)


FAKE_ADB = r"""#!/bin/bash
# fake adb for native-lib-pull.sh: the device is $FAKE_DEV (a folder). Logs every call.
echo "$*" >> "$FAKE_LOG"
[ "$1" = -s ] && shift 2
case "$1" in
  get-state) echo device;;
  shell)
    shift
    case "$*" in
      *"/odm/lib"*"echo yes"*) [ -d "$FAKE_DEV/odm/lib" ] && echo yes;;
      find*) for f in $(cd "$FAKE_DEV" && find vendor/lib odm/lib -type f 2>/dev/null); do stat -f %z "$FAKE_DEV/$f"; done;;
      *) echo "unexpected shell: $*" >&2; exit 1;;
    esac;;
  pull) mkdir -p "$3"; cp -R "$FAKE_DEV$2" "$3" 2>/dev/null || exit 1;;
  *) echo "unexpected: $*" >&2; exit 1;;
esac
"""


@unittest.skipUnless(shutil.which("bash"), "bash missing")
class PullScript(unittest.TestCase):
    def test_pull_with_fake_adb(self):
        d = tempfile.mkdtemp(prefix="nlc-pull-")
        try:
            dev = os.path.join(d, "dev")
            write(os.path.join(dev, "vendor/lib/libv.so"), b"x" * 1000)
            write(os.path.join(dev, "vendor/lib/hw/h.so"), b"y" * 500)
            write(os.path.join(dev, "vendor/etc/public.libraries.txt"), b"libv.so\n")
            write(os.path.join(dev, "vendor/tvcertificate/secret"), b"never")
            adb = os.path.join(d, "adb")
            with open(adb, "w") as f:
                f.write(FAKE_ADB)
            os.chmod(adb, 0o755)
            lock = os.path.join(d, "lock.sh")
            with open(lock, "w") as f:
                f.write('#!/bin/bash\necho "$*" >> "%s/lock.log"\n' % d)
            os.chmod(lock, 0o755)
            out = os.path.join(d, "out")
            env = dict(os.environ, ADB=adb, CHROMA_IP="10.0.0.9", CHROMA_SERIAL="10.0.0.9:5555", FAKE_DEV=dev,
                       FAKE_LOG=os.path.join(d, "adb.log"), NLP_LOCK=lock, TERM="dumb")
            p = subprocess.run(["bash", os.path.join(TOOLS, "native-lib-pull.sh"), out], env=env,
                               capture_output=True, text=True, timeout=60)
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
            self.assertTrue(os.path.isfile(os.path.join(out, "vendor/lib/libv.so")))
            self.assertTrue(os.path.isfile(os.path.join(out, "vendor/lib/hw/h.so")))
            self.assertTrue(os.path.isfile(os.path.join(out, "vendor/etc/public.libraries.txt")))
            self.assertFalse(os.path.exists(os.path.join(out, "vendor/tvcertificate")))
            log = readtext(os.path.join(d, "adb.log"))
            for bad in ("tvcertificate", "keybin", "factory", " push", " rm ", "reboot", "setprop"):
                self.assertNotIn(bad, log)
            self.assertNotIn("10.0.0.9", p.stdout + p.stderr)      # never prints the serial
            self.assertEqual(readtext(os.path.join(d, "lock.log")).split(),
                             ["take", "native-lib-pull", "release", "native-lib-pull"])
            self.assertIn("copied 2 libraries", p.stdout)
        finally:
            shutil.rmtree(d, ignore_errors=True)

    def test_refuses_unignored_repo_folder(self):
        root = os.path.dirname(TOOLS)
        env = dict(os.environ, ADB="/bin/false", CHROMA_IP="10.0.0.9", NLP_LOCK="/bin/true")
        target = os.path.join(root, "tools", "nlc-test-not-ignored")
        try:
            p = subprocess.run(["bash", os.path.join(TOOLS, "native-lib-pull.sh"), target], env=env,
                               capture_output=True, text=True, timeout=30)
            self.assertEqual(p.returncode, 1)
            self.assertIn("refusing", p.stderr)
        finally:
            shutil.rmtree(target, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
