"""Checks that our own SMC interface library (Prism aidl) is wire-compatible with VAVA's.

VAVA's decompiled classes live in build/smcjar (git-ignored); ours are produced by
`tools/aosp/build-app.sh --smali` into build/chroma-aidl-smali. Both are baksmali output, so we parse
them the same way and compare what goes over the binder: the transaction number, whether the call is
oneway, and the order of Parcel write*/read* calls in each Stub$Proxy method.
"""
import os
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
VAVA = os.path.join(ROOT, "build", "smcjar", "com", "smc", "android", "aidl")
OURS = os.path.join(ROOT, "build", "chroma-aidl-smali", "com", "smc", "android", "aidl")
APP = os.path.join(ROOT, "tools", "aosp", "device", "chroma", "apps", "Prism")
# Files of the over-the-air update allowed to use java.net (see test_no_sockets_and_exec_only_for_the_ping).
OTA_NET = {"OtaHttp.java", "OtaHosts.java", "OtaRedirects.java", "OtaDownloadService.java"}
CORE = os.path.join(APP, "core", "org", "prism", "projector", "core")
GF = os.path.join(ROOT, "build", "vsmali", "GFSettings", "com", "smc", "gf", "setting")

# Parcel calls plus the two calls that move a parcelable object (obj.writeToParcel, CREATOR.createFromParcel).
PARCEL_CALL = re.compile(r"Landroid/os/Parcel;->((?:write|read|create)\w+)\(|"
                         r";->(writeToParcel)\(Landroid/os/Parcel;I\)V|"
                         r"Landroid/os/Parcelable\$Creator;->(createFromParcel)\(")
# The aidl tool of VAVA's day and the one of this tree spell the same bytes differently:
#   boolean: writeInt(b?1:0) / readInt()          = writeBoolean / readBoolean
#   parcelable argument: if (o != null) {writeInt(1); o.writeToParcel()} else {writeInt(0)}   = writeTypedObject(o, 0)
#   parcelable result:   readInt() then CREATOR.createFromParcel()                            = readTypedObject(CREATOR)
# Both spellings are expanded to VAVA's long form and then compared exactly (no collapsing of VAVA's side, so a real
# neighbouring writeInt can never be swallowed).
EXPAND = {"writeBoolean": ["writeInt"], "readBoolean": ["readInt"],
          "writeTypedObject": ["writeInt", "writeToParcel", "writeInt"],
          "readTypedObject": ["readInt", "createFromParcel"]}


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def methods(text):
    """{name+descriptor: body lines} for every .method in a smali file."""
    out = {}
    for m in re.finditer(r"^\.method (.*?)\n(.*?)^\.end method", text, re.S | re.M):
        head = m.group(1).split()[-1]
        out[head] = m.group(2).splitlines()
    return out


def parcel_calls(lines):
    calls = []
    for ln in lines:
        m = PARCEL_CALL.search(ln)
        name = m and (m.group(1) or m.group(2) or m.group(3))
        if name and name not in ("readException", "writeInterfaceToken"):
            calls.append(name)
    return calls


def split_proxy_calls(lines):
    """(writes, reads): calls before the transact are the request, calls after it the reply."""
    for i, ln in enumerate(lines):
        if "->transact(" in ln:
            return parcel_calls(lines[:i]), parcel_calls(lines[i + 1:])
    return None, None


def norm(seq):
    """Expand our tool's short spellings into VAVA's: exact comparison afterwards."""
    out = []
    for c in seq:
        out.extend(EXPAND.get(c, [c]))
    return out


def const_value(text, name):
    m = re.search(r"\.field static final %s:I = (0x[0-9a-f]+|\d+)" % name, text)
    return int(m.group(1), 0) if m else None


def descriptor(text):
    m = re.search(r'\.field (?:private|public) static final DESCRIPTOR:Ljava/lang/String; = "([^"]*)"', text)
    return m.group(1) if m else None


def interfaces(directory):
    """{interface: {method: (transaction, oneway, writes, reads)}}"""
    result = {}
    for fn in sorted(os.listdir(directory)):
        if not fn.endswith("$Stub.smali"):
            continue
        iface = fn[: -len("$Stub.smali")]
        stub = read(os.path.join(directory, fn))
        proxy = read(os.path.join(directory, iface + "$Stub$Proxy.smali"))
        table = {}
        for name, body in methods(proxy).items():
            mname = name.split("(")[0]
            if mname in ("<init>", "asBinder", "getInterfaceDescriptor"):
                continue
            tx = None
            flags = None
            for i, ln in enumerate(body):
                m = re.search(r"sget v\d+, L[^;]*\$Stub;->TRANSACTION_(\w+):I", ln)
                if m:
                    tx = const_value(stub, "TRANSACTION_" + m.group(1))
                if "->transact(" in ln:
                    args = re.search(r"invoke-interface \{(.*?)\}", ln).group(1).split(", ")
                    flag_reg = args[-1]
                    # find the last const assigned to the flag register before the transact
                    for prev in reversed(body[:i]):
                        mm = re.search(r"const/\w+ %s, (0x[0-9a-f]+)" % flag_reg, prev)
                        if mm:
                            flags = int(mm.group(1), 16)
                            break
                    if tx is None:
                        # baksmali inlines small ints: const/4 v3, 0x5 before the call
                        txreg = args[1]
                        for prev in reversed(body[:i]):
                            mm = re.search(r"const/\w+ %s, (0x[0-9a-f]+)" % txreg, prev)
                            if mm:
                                tx = int(mm.group(1), 16)
                                break
                    break
            w, r = split_proxy_calls(body)
            table[name] = (tx, bool((flags or 0) & 1), norm(w or []), norm(r or []))
        # older aidl keeps DESCRIPTOR in the Stub, newer in the interface itself
        result[iface] = {"descriptor": descriptor(stub) or descriptor(read(os.path.join(directory, iface + ".smali"))), "methods": table}
    return result


def parcelables(directory):
    """{class: ordered write* list of writeToParcel}"""
    result = {}
    for fn in sorted(os.listdir(directory)):
        if not fn.endswith(".smali") or "$" in fn:
            continue
        text = read(os.path.join(directory, fn))
        if ".implements Landroid/os/Parcelable;" not in text:
            continue
        body = methods(text).get("writeToParcel(Landroid/os/Parcel;I)V", [])
        result[fn[:-6]] = parcel_calls(body)
    return result


def diff(a, b, label):
    lines = []
    for k in sorted(set(a) | set(b)):
        if a.get(k) != b.get(k):
            lines.append("%s %s:\n  VAVA: %s\n  ours: %s" % (label, k, a.get(k), b.get(k)))
    return "\n".join(lines)


class InterfaceMatch(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not os.path.isdir(VAVA):
            raise unittest.SkipTest("build/smcjar is missing (git-ignored): decompile VAVA's smc jar there first")
        if not os.path.isdir(OURS):
            raise AssertionError("build/chroma-aidl-smali is missing: run tools/aosp/build-app.sh --smali")

    def test_transactions_match(self):
        va, ours = interfaces(VAVA), interfaces(OURS)
        a = {i: v["methods"] for i, v in va.items()}
        b = {i: v["methods"] for i, v in ours.items()}
        msg = []
        for i in sorted(set(a) | set(b)):
            if a.get(i) != b.get(i):
                msg.append(diff(a.get(i, {}), b.get(i, {}), i))
        self.assertEqual(sorted(a), sorted(b), "interface sets differ")
        self.assertFalse(msg, "\n".join(msg))

    def test_descriptors_match(self):
        va, ours = interfaces(VAVA), interfaces(OURS)
        self.assertEqual({i: v["descriptor"] for i, v in va.items()},
                         {i: v["descriptor"] for i, v in ours.items()})

    def test_parcelables_match(self):
        a, b = parcelables(VAVA), parcelables(OURS)
        # only the parcelables the interfaces use or that we chose to carry; ours must equal VAVA's
        missing = {k: a[k] for k in b if k not in a}
        self.assertFalse(missing, "parcelables we have that VAVA lacks: %s" % sorted(missing))
        self.assertEqual({k: a[k] for k in b}, b, diff({k: a[k] for k in b}, b, "parcelable"))
        for needed in ("TrapezoidSetting", "MotorFocusParameters", "FanData", "BrightMode",
                       "MotorCorrectResult", "ProjectorImageAllInfo", "BinderString",
                       "EventSavedDcIndex"):
            self.assertIn(needed, b)


# ---------------------------------------------------------------------------------------------------------------
# Hardware rules (core/) proved equal to VAVA's own decompiled GFSettings (build/vsmali/GFSettings, git-ignored).
# ---------------------------------------------------------------------------------------------------------------
def vava_smali(*parts):
    path = os.path.join(GF, *parts)
    if not os.path.isfile(path):
        raise unittest.SkipTest("%s is missing (git-ignored): decompile VAVA's GFSettings into build/vsmali" % path)
    return read(path)


def core_source(name):
    path = os.path.join(CORE, name)
    if not os.path.isfile(path):
        raise AssertionError("missing %s" % path)
    return re.sub(r"//[^\n]*|/\*.*?\*/", "", read(path), flags=re.S)


def int_const(src, name):
    m = re.search(r"static final int %s\s*=\s*(-?0x[0-9a-fA-F]+|-?\d+)\s*;" % name, src)
    if not m:
        raise AssertionError("constant %s not found" % name)
    return int(m.group(1), 0)


def number(tok):
    return int(tok, 0)


def array_data(text):
    """{label: [ints]} of every .array-data block."""
    out = {}
    for m in re.finditer(r"(:array_\w+)\s+\.array-data \d+\s+(.*?)\.end array-data", text, re.S):
        out[m.group(1)] = [number(x) for x in m.group(2).split()]
    return out


class Harness:
    """Compiles core/ with javac and runs a tiny main that prints what the classes answer."""
    out = None

    MAIN = """
import org.prism.projector.core.*;
import java.util.*;
public class Harness {
  static String arr(int[] a) { return a == null ? "null" : Arrays.toString(a).replace(" ", ""); }
  public static void main(String[] x) {
    System.out.println("ROWS " + Arrays.deepToString(LightPresets.ROWS).replace(" ", ""));
    for (int i = 0; i < LightPresets.ROWS.length; i++) System.out.println("CMD " + i + " " + LightPresets.command(i).replace("\\n", "\\\\n"));
    for (int i : new int[]{-1, LightPresets.ROWS.length}) {
      try { LightPresets.command(i); System.out.println("CMDBAD " + i + " accepted"); } catch (IllegalArgumentException e) { System.out.println("CMDBAD " + i + " rejected"); }
    }
    for (int m = 0; m <= 2; m++) for (int b = -3; b <= 14; b++) System.out.println("IDX " + m + " " + b + " " + LightPresets.indexFor(m, b));
    for (int m : new int[]{-1, 3}) {
      try { LightPresets.indexFor(m, 5); System.out.println("IDXBAD " + m + " accepted"); } catch (IllegalArgumentException e) { System.out.println("IDXBAD " + m + " rejected"); }
    }
    for (int b = -3; b <= 14; b++) System.out.println("CLAMP " + b + " " + LightPresets.clampStored(b));
    for (int c = 0; c < 18; c++) System.out.println("KEY " + c + " " + KeystoneLimits.clamp(c, -100000) + " " + KeystoneLimits.clamp(c, 100000) + " " + KeystoneLimits.clamp(c, 0));
    for (int c : new int[]{-1, 18}) {
      try { KeystoneLimits.clamp(c, 0); System.out.println("KEYBAD " + c + " accepted"); } catch (IllegalArgumentException e) { System.out.println("KEYBAD " + c + " rejected"); }
    }
    System.out.println("RESET " + arr(KeystoneLimits.reset()));
    StringBuilder sp = new StringBuilder();
    for (int[] p : KeystoneLimits.SPAN_PAIRS) sp.append(arr(p));
    System.out.println("SPAN " + sp);
    System.out.println("SPANOK " + KeystoneLimits.spanOk(KeystoneLimits.MAX_SPAN, 0) + " " + KeystoneLimits.spanOk(KeystoneLimits.MAX_SPAN + 1, 0));
    System.out.println("PROJ " + arr(ProjectionMode.values()));
    StringBuilder v = new StringBuilder();
    for (int i = -2; i < 7; i++) v.append(i).append(ProjectionMode.isValid(i) ? "y" : "n").append(' ');
    System.out.println("PVALID " + v.toString().trim());
    for (int k : new int[]{19, 20, 21, 22, 23, 0, 66}) System.out.println("FOCUS " + k + " " + arr(FocusStep.forKey(k)));
    for (int m = 0; m <= 2; m++) for (int c : new int[]{3, 14, 0, LightPlan.DEFAULT_BRIGHTNESS}) {
      LightPlan p = LightPlan.of(m, LightPlan.STORED, c);
      System.out.println("PLAN mode " + m + " " + c + " " + p.sequence() + " " + p.index() + " " + p.brightness);
    }
    for (int b = 1; b <= 10; b++) {
      LightPlan p = LightPlan.of(2, b, 9);
      System.out.println("PLAN slider 2 " + b + " " + p.sequence() + " " + p.index() + " " + p.brightness);
    }
    for (int[] r : new int[][]{{0, 5}, {1, 9}, {2, 0}, {2, 11}, {3, -1}, {-1, -1}}) System.out.println("PLANBAD " + r[0] + " " + r[1] + " " + (LightPlan.valid(r[0], r[1]) ? "accepted" : "rejected"));
  }
}
"""

    @classmethod
    def run(cls):
        if cls.out is not None:
            return cls.out
        if not shutil.which("javac") or not shutil.which("java"):
            raise unittest.SkipTest("javac/java not found")
        sources = []
        for dirpath, _, files in os.walk(os.path.join(APP, "core")):
            sources += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
        if not sources:
            raise AssertionError("no .java files under %s/core" % APP)
        tmp = tempfile.mkdtemp(prefix="chroma-core-")
        try:
            hp = os.path.join(tmp, "Harness.java")
            with open(hp, "w") as f:
                f.write(cls.MAIN)
            r = subprocess.run(["javac", "-d", tmp] + sources + [hp], capture_output=True, text=True)
            if r.returncode:
                raise AssertionError("core/ does not compile:\n" + r.stderr)
            r = subprocess.run(["java", "-cp", tmp, "Harness"], capture_output=True, text=True)
            if r.returncode:
                raise AssertionError("harness failed:\n" + r.stderr)
            cls.out = r.stdout
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        return cls.out

    @classmethod
    def lines(cls, tag):
        return [ln.split(" ")[1:] for ln in cls.run().splitlines() if ln.startswith(tag + " ")]


def vava_light_rows():
    """LIGHT_R_G_B rows in assignment order, read from DataUtil.<clinit>."""
    text = vava_smali("data", "DataUtil.smali")
    clinit = methods(text)["<clinit>()V"]
    data = array_data(text)
    regs, pending, rows = {}, {}, {}
    for ln in clinit:
        ln = ln.strip()
        m = re.match(r"const(?:/\w+)? (v\d+), (-?0x[0-9a-f]+)$", ln)
        if m:
            regs[m.group(1)] = number(m.group(2))
            continue
        m = re.match(r"new-array (v\d+),", ln)
        if m:
            regs.pop(m.group(1), None)
            continue
        m = re.match(r"fill-array-data (v\d+), (:array_\w+)", ln)
        if m:
            pending[m.group(1)] = m.group(2)
            continue
        m = re.match(r"aput-object (v\d+), (v\d+), (v\d+)$", ln)
        if m and m.group(1) in pending:
            rows[regs[m.group(3)]] = data[pending[m.group(1)]]
    return [rows[i] for i in sorted(rows)], sorted(rows)


class LightTable(unittest.TestCase):
    def test_rows_match_vava(self):
        vava, idx = vava_light_rows()
        self.assertEqual(idx, list(range(10)), "VAVA fills LIGHT_R_G_B rows 0..9 in order")
        src = core_source("LightPresets.java")
        body = re.search(r"ROWS\s*=\s*\{(.*?)\}\s*;", src, re.S).group(1)
        ours = [[number(n) for n in re.findall(r"-?\d+|-?0x[0-9a-fA-F]+", row)] for row in re.findall(r"\{([^{}]*)\}", body)]
        self.assertEqual(ours, vava)

    def test_command_format_matches_vava(self):
        text = vava_smali("picture", "light", "LightBrightnessFragment.smali")
        for piece in ("AT+SetCurrent=R:", ",G:", ",B:", ",Y:", "\\n"):
            self.assertRegex(text, r'const-string v\d+, "%s"' % re.escape(piece))
        self.assertIn("const/16 v1, 0x64", text)   # Y:100
        out = Harness.lines("CMD")
        r, g, b = vava_light_rows()[0][0]
        self.assertEqual(out[0][1], "AT+SetCurrent=R:%d,G:%d,B:%d,Y:100\\n" % (r, g, b))
        self.assertEqual(len(out), 10)
        self.assertEqual(sorted(x[0] for x in Harness.lines("CMDBAD")), ["-1", "10"])
        for x in Harness.lines("CMDBAD"):
            self.assertEqual(x[1], "rejected")

    def test_mapping_matches_vava(self):
        text = vava_smali("picture", "light", "LSMBottomFragment.smali")
        body = methods(text)["onOptionClick(Landroid/view/ViewGroup;I)V"]
        joined = "\n".join(l.strip() for l in body)
        sw = re.search(r"\.packed-switch 0x0\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+\.end packed-switch", joined)
        self.assertTrue(sw, "light_model switch not found")
        labels = sw.groups()
        blocks = {}
        for lab in labels:
            blocks[lab] = re.search(re.escape(lab) + r"\n(.*?)(?=\n:pswitch_|\n:goto_134)", joined, re.S).group(1)
        # model 0 and model 1: fixed rows (index register v4 = 9, or literal 8)
        self.assertIn("const/16 v4, 0x9", joined)
        self.assertIn("aget-object v8, v8, v4", blocks[labels[0]])
        self.assertIn("const/16 v8, 0x8", blocks[labels[1]])
        # model 2 (custom): stored brightness clamped to 1..10, row = brightness - 1
        custom = blocks[labels[2]]
        self.assertIn("if-le v4, v3", custom)          # > 10  -> 10   (v3 = 0xa)
        self.assertIn("if-ge v4, v5", custom)          # < 1   -> 1    (v5 = 1)
        self.assertIn("add-int/lit8 v8, v4, -0x1", custom)
        self.assertIn("const/16 v3, 0xa", joined)
        # the slider (LightBrightnessFragment) writes row = progress 0..9, stored brightness = progress + 1
        lb = vava_smali("picture", "light", "LightBrightnessFragment.smali")
        self.assertIn("aget-object v3, v3, p1", lb)
        self.assertIn("add-int/lit8 v2, p1, 0x1", lb)
        got = {(int(a), int(b)): int(i) for a, b, i in Harness.lines("IDX")}
        for b in range(-3, 15):
            self.assertEqual(got[(0, b)], 9)
            self.assertEqual(got[(1, b)], 8)
            self.assertEqual(got[(2, b)], min(10, max(1, b)) - 1)
        for x in Harness.lines("IDXBAD"):
            self.assertEqual(x[1], "rejected")
        self.assertEqual(sorted(x[0] for x in Harness.lines("IDXBAD")), ["-1", "3"])
        for b, v in Harness.lines("CLAMP"):
            self.assertEqual(int(v), min(10, max(1, int(b))))


def vava_keystone():
    """(constants, per-index (low, high) limits, span pairs, indices touched) from TCPresent."""
    text = vava_smali("picture", "trapezoidal", "TCPresent.smali")
    ms = methods(text)
    regs, consts = {}, {}
    for ln in ms["<init>(Lcom/smc/gf/setting/picture/trapezoidal/ITCView;)V"]:
        ln = ln.strip()
        m = re.match(r"const(?:/\w+)? (v\d+), (-?0x[0-9a-f]+)$", ln)
        if m:
            regs[m.group(1)] = number(m.group(2))
        m = re.match(r"iput (v\d+), p0, .*->(\w+):I$", ln)
        if m and m.group(1) in regs:
            consts[m.group(2)] = regs[m.group(1)]
    low, high, pairs, touched = {}, {}, set(), set()
    names = {}
    for key, decreasing in (("executeKeyLeft", True), ("executeKeyRight", False),
                            ("executeKeyUp", True), ("executeKeyDown", False)):
        body = [l.strip() for l in ms[key + "(Landroid/view/View;)V"]
                if l.strip() and not l.strip().startswith((".line", ".local", ".end local"))]
        joined = "\n".join(body)
        for cm in re.finditer(r"\n(:sswitch_\w+)\n(.*?)(?=\n:sswitch_|\n:goto_|\Z)", "\n" + joined, re.S):
            blk = cm.group(2)
            if "setCoordinatesIndex" not in blk:
                continue
            field = re.match(r"iget v0, p0, .*->(\w+):I", blk).group(1)
            idx = number(re.search(r"const(?:/\w+)? v1, (0x[0-9a-f]+)\ninvoke-virtual \{v0, v1\}, .*setCoordinatesIndex", blk).group(1))
            names[field] = idx
            touched.add(idx)
            # the first conditional is the limit: against zero or against a named constant
            g = re.search(r"(?:iget v1, p0, .*->(MAX_\w+):I\n)?if-(\w+) v0,(?: v1,)? :cond", blk)
            kind = g.group(2)
            limit = consts[g.group(1)] if g.group(1) else 0
            (low if decreasing else high)[idx] = limit
            # span rule: other-field minus this-field (or this minus other) must stay <= MIN_DIFF_STEP - STEP
            sp = re.search(r"iget v0, p0, .*->(\w+):I\niget v1, p0, .*->(\w+):I\nsub-int/2addr v0, v1\niget v1, p0, .*->STEP:I\nrsub-int v1, v1, (0x[0-9a-f]+)", blk)
            if sp:
                pairs.add((sp.group(1), sp.group(2), number(sp.group(3))))
    return consts, low, high, pairs, touched, names, ms


class SourceRules(unittest.TestCase):
    def test_keystone_limits_match(self):
        consts, low, high, pairs, touched, names, ms = vava_keystone()
        self.assertEqual((consts["MAX_LEFT_OFFSET"], consts["MAX_RIGHT_OFFSET"], consts["MAX_TOP_OFFSET"],
                          consts["MAX_BOTTOM_OFFSET"], consts["MIN_DIFF_STEP"], consts["STEP"]),
                         (-0x190, 0x190, -0x12c, 0x12c, 0x14a, 1))
        src = core_source("KeystoneLimits.java")
        self.assertEqual([int_const(src, n) for n in ("MIN_X", "MAX_X", "MIN_Y", "MAX_Y", "MAX_SPAN")],
                         [-0x190, 0x190, -0x12c, 0x12c, 0x14a])
        # the index of each coordinate is its position in TrapezoidSetting's parcel after CoordinatesIndex
        parcel = os.path.join(ROOT, "build", "smcjar", "com", "smc", "android", "aidl", "TrapezoidSetting.smali")
        if os.path.isfile(parcel):
            order = re.findall(r"iget v\d+, p0, .*->(\w+):I", "\n".join(methods(read(parcel))["writeToParcel(Landroid/os/Parcel;I)V"]))
            self.assertEqual(order[0], "CoordinatesIndex")
            for field, idx in names.items():
                self.assertEqual(order.index(field) - 1, idx, field)
        # VAVA never moves the two "Middle" coordinates (8, 9) and moves all 16 others with one key each
        self.assertEqual(touched, set(range(18)) - {8, 9})
        self.assertEqual(sorted(low), sorted(set(range(18)) - {8, 9}))
        self.assertEqual(sorted(high), sorted(set(range(18)) - {8, 9}))
        keys = {int(c): (int(lo), int(hi), int(z)) for c, lo, hi, z in Harness.lines("KEY")}
        for c in sorted(low):
            self.assertEqual(keys[c][:2], (low[c], high[c]), "coordinate %d" % c)
            self.assertEqual(keys[c][2], max(low[c], min(high[c], 0)))
        for c in (8, 9):
            self.assertEqual(keys[c], (0, 0, 0))
        self.assertEqual(sorted(x[0] for x in Harness.lines("KEYBAD")), ["-1", "18"])
        for x in Harness.lines("KEYBAD"):
            self.assertEqual(x[1], "rejected")
        # span pairs: (upper, lower) coordinate whose Y difference may not exceed MIN_DIFF_STEP
        vava_pairs = sorted((names[a], names[b]) for a, b, d in pairs)
        self.assertEqual({d for a, b, d in pairs}, {0x14a})   # rsub-int (MIN_DIFF_STEP - STEP): 0x14a - 1 once STEP is 1
        ours = Harness.lines("SPAN")[0][0]
        got = sorted(tuple(int(n) for n in p.split(",")) for p in re.findall(r"\[([^\]]*)\]", ours))
        self.assertEqual(got, vava_pairs)
        self.assertEqual(Harness.lines("SPANOK")[0], ["true", "false"])

    def test_keystone_reset_is_all_zero_like_vava(self):
        ms = vava_keystone()[6]
        reset = "\n".join(ms["resetConfig()V"])
        self.assertIn("new-instance v0, Lcom/smc/android/aidl/TrapezoidSetting;", reset)
        self.assertNotRegex(reset, r"TrapezoidSetting;->set\w+\(")    # nothing is set: every field stays 0
        self.assertEqual(Harness.lines("RESET")[0][0], "[" + ",".join(["0"] * 18) + "]")

    def test_keystone_session_modes_like_vava(self):
        """KeystoneSession's setTrapzoidCorrection modes and SAVE delay are TCPresent's."""
        consts, ms = vava_keystone()[0], vava_keystone()[6]
        src = core_source("KeystoneSession.java")
        m = re.search(r"static final int STARTUP = (\d+), TERMINATE = (\d+), SET = (\d+), SAVE = (\d+);", src)
        self.assertIsNotNone(m, "KeystoneSession mode constants not found")
        self.assertEqual(tuple(int(x) for x in m.groups()),
                         (consts["TRAPEZOID_CORRECT_STARTUP"], consts["TRAPEZOID_CORRECT_TERMINATE"],
                          consts["TRAPEZOID_CORRECT_SET"], consts["TRAPEZOID_CORRECT_SAVE"]))
        save = "\n".join(ms["saveValue()V"])
        self.assertIn("const-wide/16 v0, 0x64", save)        # Thread.sleep(100) before SAVE
        self.assertEqual(int_const(src, "SAVE_DELAY_MS"), 0x64)

    def test_projection_values_match(self):
        text = vava_smali("picture", "projection", "ProjectionFragment.smali")
        vals = array_data(text)
        self.assertEqual(list(vals.values()), [[0, 1, 2, 3]])
        opt = "\n".join(methods(text)["onOptionClick(Landroid/view/ViewGroup;I)V"])
        self.assertIn("setProjectionMirrorType(I)V", opt)
        self.assertRegex(opt, r"invoke-virtual \{v0, p2\}, .*->setProjectionMirrorType\(I\)V")   # the position itself
        self.assertEqual(Harness.lines("PROJ")[0][0], "[0,1,2,3]")
        valid = dict((x[:-1], x[-1]) for x in (t for t in Harness.lines("PVALID")[0]))
        self.assertEqual(valid, {"-2": "n", "-1": "n", "0": "y", "1": "y", "2": "y", "3": "y", "4": "n", "5": "n", "6": "n"})
        # the factory reset in ConfirmWindow also uses one of these values (0)
        cw = vava_smali("widget", "ConfirmWindow.smali")
        reset = "\n".join(methods(cw)["resetProjector()V"])
        self.assertRegex(reset, r"const/4 v2, 0x0[\s\S]*setProjectionMirrorType\(I\)V")

    def test_focus_values_match(self):
        text = vava_smali("picture", "electric", "ElectricFocusFragment.smali")
        ms = methods(text)
        regs, params, last = {}, {}, None
        for name, body in ms.items():
            if not name.startswith("<init>") and name != "initData()V":
                continue
            for ln in body:
                ln = ln.strip()
                m = re.match(r"const(?:/\w+)? (v\d+), (-?0x[0-9a-f]+)$", ln)
                if m:
                    regs[m.group(1)] = number(m.group(2))
                m = re.match(r"invoke-direct \{v0, (v\d+), (v\d+), (v\d+)\}, .*MotorFocusParameters;-><init>\(III\)V", ln)
                if m:
                    last = tuple(regs[r] for r in m.groups())
                m = re.match(r"iput-object v0, p0, .*->(parameters_\w+):", ln)
                if m:
                    params[m.group(1)] = last
        self.assertEqual(params, {"parameters_left": (1, 1, 1), "parameters_right": (1, 2, 1)})
        # which key reaches which parameters: onKeyDown packed-switch 0x13 (DPAD_UP, DOWN, LEFT, RIGHT)
        down = "\n".join(l.strip() for l in ms["onKeyDown(I)Z"])
        sw = re.search(r"\.packed-switch 0x13\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+\.end packed-switch", down)
        up_l, down_l, left_l, right_l = sw.groups()
        self.assertEqual(up_l, down_l)    # UP and DOWN fall into the same "consumed, no motor call" branch
        def target(lab):
            blk = re.search(re.escape(lab) + r"\n(.*?)(?=\n:pswitch_|\n:goto_5c)", down, re.S).group(1)
            m = re.search(r"->(parameters_\w+):", blk)
            return m.group(1) if m else None
        self.assertIsNone(target(up_l))
        self.assertEqual(target(left_l), "parameters_left")
        self.assertEqual(target(right_l), "parameters_right")
        # the switch starts at 0x13: DPAD_UP = 19, DPAD_DOWN = 20, DPAD_LEFT = 21, DPAD_RIGHT = 22 (android.view.KeyEvent)
        out = {int(k): v for k, v in Harness.lines("FOCUS")}
        self.assertEqual(out[21], "[1,1,1]")
        self.assertEqual(out[22], "[1,2,1]")
        for k in (19, 20, 23, 0, 66):
            self.assertEqual(out[k], "null")


class CoreIsPlainJava(unittest.TestCase):
    def test_no_android_or_smc_imports(self):
        files = [f for f in os.listdir(CORE) if f.endswith(".java")] if os.path.isdir(CORE) else []
        self.assertTrue(files, "no core classes")
        for f in files:
            src = core_source(f)
            self.assertNotRegex(src, r"\bimport\s+(android|com\.smc|java\.lang\.reflect)", f)
            self.assertNotIn("com.smc.android", src, f)


SRC = os.path.join(APP, "src")
AIDL_USERS = ("HardwareGuard.java", "EventClient.java")
# Task 5 (read-only): the guard may only fetch the sub-services, register for events and read SmcService's stored
# values. No request that goes down to the MCU/DDP through the vendor projector HAL: VAVA's own apps never call
# getMcuTemperature, getFanDutyAndTemperature, getFanRPMAndTemperature, getSavedDCIndex, getMcuFwVersion,
# getFpgaFwVersion or getDdpVersion (controller ruling 2026-12-14), so they are forbidden here like the writes.
# Temperatures come passively (MonitorService's own AT+Temperature? replies reach every event client).
# Writes are added one at a time, each with its own task (6: projection, 7: focus, 8: keystone, 9: light).
GUARD_ALLOWED = {"getIProjectorService", "getIMotorService", "getIFanService", "addClient", "removeClient",
                 "getProjectionMirrorType", "getTrapzoidCorrection", "getFanSpeeds", "setProjectionMirrorType",
                 # Task 7: the one call of VAVA's focus screen (ElectricFocusFragment.onKeyDown). IMotorService.autoCorrect
                 # and getMotorGpioStatus stay forbidden.
                 "setMotorFocus",
                 # Task 8: the one write of VAVA's keystone screen (TCPresent), modes 0/1/3/5 only (KeystoneSession.refusal).
                 "setTrapzoidCorrection",
                 # Task 9: the one call of VAVA's light screens (LSMBottomFragment.onOptionClick,
                 # LightBrightnessFragment.updateValues), only with a LightPresets row (LightRules below).
                 "setGeneralStrCmd",
                 # Cool-down before the update's / factory reset's restart (user decision 2026-12-18): MonitorService's
                 # own fan call (SmcFanManager.setFanSpeed on fans 2 and 4) at CoolDown.FAN_PERCENT, never lowered, and
                 # the read of one fan for the log only (getFanSpeed answers RPM; decisions use VavaFanCurve).
                 # setFanSpeeds (all fans) stays forbidden (FanWrites below).
                 "setFanSpeed", "getFanSpeed"}
# The one method of IEventClient: EventClient implements it, nobody calls it.
EVENT_CLIENT_METHODS = {"onEvent"}


def src_files():
    out = []
    for dirpath, _, files in os.walk(SRC):
        out += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    return out


def code_of(path):
    """Java source without comments and without the text of string/char literals (names inside a log message
    or a string are not calls; a reflective call by name is caught by test_no_reflection)."""
    text = re.sub(r"//[^\n]*|/\*.*?\*/", "", read(path), flags=re.S)
    return re.sub(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', '""', text)


def interface_methods():
    names = set()
    for dirpath, _, files in os.walk(os.path.join(APP, "aidl")):
        for f in files:
            if f.endswith(".aidl") and f.startswith("I"):
                text = re.sub(r"//[^\n]*|/\*.*?\*/", "", read(os.path.join(dirpath, f)), flags=re.S)
                names |= set(re.findall(r"\b(\w+)\s*\([^)]*\)\s*;", text))
    return names


def used_interface_names(code, names):
    """Every SMC interface method name the code touches in any form: obj.name(...), name(...) without a receiver
    (e.g. inside an anonymous Stub), obj::name / Type::name method references, or the bare word anywhere else.
    A whole-word match is the strictest form: a name that is not allowed may not appear at all."""
    return {w for w in re.findall(r"\b([A-Za-z_]\w*)\b", code) if w in names}


# The one class allowed to use reflection, and the hidden Bluetooth methods it may reach (BluetoothCalls.java).
REFLECTION_ALLOWED = ("BluetoothCalls.java",)
BLUETOOTH_REFLECTED = {"getTvMode", "setTvMode", "isConnected", "connect", "disconnect", "removeBond",
                       "cancelBondProcess", "setPasskey", "setRemoteOutOfBandData"}
# Ui.java's glass look: the one method blurDrawable() reaches Android 12+'s hidden region blur (View.getViewRootImpl ->
# ViewRootImpl.createBackgroundBlurDrawable -> BackgroundBlurDrawable setters) by reflection, so the glass falls back
# to the solid tint when the platform has no blur. Pure drawing, no service, binder or hardware: only these names, only
# in that method, each by a string literal. Anything else in Ui.java (or a new reflective call) still fails.
UI_BLUR_FILE = "Ui.java"
UI_BLUR_METHOD = "private static Drawable blurDrawable("
UI_BLUR_REFLECTED = {"getViewRootImpl", "createBackgroundBlurDrawable", "setColor", "setCornerRadius", "setBlurRadius"}
REFLECTION_RE = r"java\.lang\.reflect|getDeclaredMethod|getMethod\s*\(|Class\.forName"


def method_body(code, head):
    """The text of the method that starts with `head`, up to its closing brace at 4-space indent."""
    start = code.index(head)
    return code[start:code.index("\n    }", start) + 6]


class FanWrites(unittest.TestCase):
    """The cool-down's fan hold: one setFanSpeed call in the whole app, in HardwareGuard.fanStep, with the value
    FanHold decided (CoolDown.FAN_PERCENT, or VAVA's own value given back), on CoolDown.FANS only."""

    def guard(self):
        return code_of(next(f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"))

    def raw_guard(self):
        return read(next(f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"))

    def test_one_fan_write_in_fan_step(self):
        code = self.guard()
        self.assertEqual(len(re.findall(r"\bsetFanSpeed\s*\(", code)), 1)
        body = method_body(code, "private static String fanStep(")
        self.assertRegex(body, r"\.setFanSpeed\(h\.fan, v\)")
        self.assertRegex(body, r"int vava = curve\.percent\(h\.fan\);")
        self.assertRegex(body, r"v = release \? h\.release\(vava\) : h\.hold\(vava\)")
        # the fan's read is RPM (setFanSpeed takes a percent): logged only, never stored or compared
        self.assertRegex(body, r'b\.append\(""\)\.append\(f\.getFanSpeed\(h\.fan\)\);')   # strings blanked
        self.assertIn('b.append(" rpm=").append(f.getFanSpeed(h.fan));', self.raw_guard())
        self.assertEqual(len(re.findall(r"\bgetFanSpeed\s*\(", code)), 1)
        self.assertNotRegex(code, r"\bsetFanSpeeds\b|setFanSpeedMax|autoControlTemperature")
        for f in src_files():
            if os.path.basename(f) != "HardwareGuard.java":
                self.assertNotRegex(code_of(f), r"\bsetFanSpeed\b", f)

    def test_holds_are_coolDown_fans(self):
        self.assertRegex(self.guard(), r"new FanHold\(CoolDown\.FANS\[i\]\)")
        core = core_source("CoolDown.java")
        self.assertIn("FAN_PERCENT = 100;", core)
        self.assertIn("FANS = {2, 4};", core)

    def test_no_mcu_fan_or_light_switch_command(self):
        """The fans move through Android's fan service only: never the MCU's AT+SetFan, never the light switched."""
        for f in src_files():
            text = re.sub(r"//[^\n]*|/\*.*?\*/", "", read(f), flags=re.S)
            for word in ("AT+SetFan", "AT+LightSource"):
                self.assertNotIn(word, text, f)


class ImportRule(unittest.TestCase):
    def test_only_guard_imports_aidl(self):
        bad = [os.path.relpath(f, SRC) for f in src_files()
               if os.path.basename(f) not in AIDL_USERS
               and ("com.smc.android" in code_of(f) or "com.smc.android.aidl" in read(f))]
        # (a package name inside a string, e.g. BootHomeActivity's NOT_A_HOME, is not a use of the aidl)
        self.assertEqual(bad, [], "only HardwareGuard.java and EventClient.java may use com.smc.android.aidl")

    def check_guard(self, code, names):
        used = used_interface_names(code, names)
        return sorted(used - GUARD_ALLOWED)

    def test_guard_calls_only_allowed(self):
        names = interface_methods()
        self.assertIn("setMotorFocus", names)    # sanity: the interface list was read
        self.assertIn("setGeneralStrCmd", names)
        guards = [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"]
        for g in guards:
            bad = self.check_guard(code_of(g), names)
            self.assertEqual(bad, [], "HardwareGuard uses SMC methods that are not allowed: %s" % bad)

    def test_guard_check_catches_every_call_form(self):
        """The check itself: each way of reaching a forbidden method is caught; allowed reads and strings pass."""
        names = interface_methods()
        for snippet in ("projector.setBlackScreen(1);",
                        "projector . setVKeyStone (0, t);",
                        "Runnable r = projector::powerOffSomething; Consumer<String> c = projector::sendPassthroughCmd;",
                        "Supplier<Object> c = IMotorService::autoCorrect;",
                        "int g = motor.getMotorGpioStatus();",
                        "new IProjectorService.Stub() { void x() { setBlackScreen(1); } };",
                        "int v = fan.setFanSpeeds(100);",
                        "motor.autoCorrect();",
                        "p.getMcuTemperature();", "p.getFanDutyAndTemperature();", "p.getFanRPMAndTemperature();",
                        "p.getSavedDCIndex();", "String v = p.getMcuFwVersion();", "p.getFpgaFwVersion();",
                        "p.getDdpVersion();"):
            self.assertNotEqual(self.check_guard(snippet, names), [], snippet)
        ok = 'int m = projector.getProjectionMirrorType(); fan.getFanSpeeds(); Log.i(T, "setBlackScreen is never sent");'
        self.assertEqual(self.check_guard(re.sub(r'"[^"]*"', '""', ok), names), [])

    def test_motor_only_focus_step(self):
        """Of IMotorService the guard calls setMotorFocus only; autoCorrect must never be called."""
        self.assertNotIn("autoCorrect", GUARD_ALLOWED)
        self.assertNotIn("getMotorGpioStatus", GUARD_ALLOWED)
        for g in [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"]:
            self.assertNotRegex(code_of(g), r"\bautoCorrect\b")

    def test_event_client_calls_nothing(self):
        names = interface_methods() - EVENT_CLIENT_METHODS
        for f in src_files():
            if os.path.basename(f) == "EventClient.java":
                used = sorted(used_interface_names(code_of(f), names))
                self.assertEqual(used, [], "EventClient must not call SMC methods: %s" % used)

    def test_no_reflection_and_no_leak(self):
        """No class reaches the service by reflection, and the guard never hands out a service object."""
        for f in src_files():
            code = code_of(f)
            if os.path.basename(f) in REFLECTION_ALLOWED:
                continue                # checked below: Bluetooth framework calls only, never the SMC service
            if os.path.basename(f) == UI_BLUR_FILE:
                code = code.replace(method_body(code, UI_BLUR_METHOD), "")  # checked in test_ui_reflection_is_blur_only
            self.assertNotRegex(code, REFLECTION_RE, os.path.relpath(f, SRC))
            self.assertNotIn("ServiceManager", code if os.path.basename(f) != "HardwareGuard.java" else "",
                             os.path.relpath(f, SRC))
        for g in [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"]:
            self.assertNotRegex(code_of(g), r"\b(public|protected)\s+(static\s+)?(final\s+)?I\w*(Service|Common)\b",
                                "HardwareGuard must not return or expose an SMC interface")

    def test_bluetooth_reflection_is_bluetooth_only(self):
        """BluetoothCalls (Bluetooth menu) reaches hidden BluetoothAdapter/BluetoothDevice methods by reflection: only
        on those two classes, only the listed method names, never a class by name, a binder or the SMC service."""
        for f in [f for f in src_files() if os.path.basename(f) in REFLECTION_ALLOWED]:
            code, raw = code_of(f), read(f)
            self.assertNotRegex(code, r"Class\.forName|getDeclaredMethod|setAccessible|ServiceManager|IBinder|"
                                      r"com\.smc|IProjectorService|\bI\w*Service\b", os.path.relpath(f, SRC))
            self.assertRegex(code, r"private static Object call\(Object target,")
            for sig in re.findall(r"static \w+ \w+\(([^)]*)\)", code):
                for t in re.findall(r"\b([A-Z]\w+) \w+", sig):
                    self.assertIn(t, ("BluetoothAdapter", "BluetoothDevice", "Object", "String", "Class"),
                                  "BluetoothCalls takes Bluetooth objects only (%s)" % t)
            nocomment = re.sub(r"//[^\n]*|/\*.*?\*/", "", raw, flags=re.S)
            sites = re.findall(r'\b(?:call\(\s*\w+\s*,|getMethod\()\s*([^,)\s]+)', nocomment)
            # the one non-literal site is call()'s own body: getMethod(name, types), name being call()'s parameter
            body = nocomment[nocomment.index("private static Object call("):]
            body = body[:body.index("\n    }")]
            self.assertEqual(re.findall(r"getMethod\(\s*(\w+)\s*,", body), ["name"], "call() reflects its own name parameter only")
            other = [x for x in sites if not x.startswith('"')]
            self.assertEqual(other, ["name"], "every call(...)/getMethod(...) outside call() names its method with a string literal: %s" % other)
            names = set(re.findall(r'(?:call\(\w+,|getMethod\()\s*"(\w+)"', raw))
            self.assertTrue(names, "no reflected method names found")
            self.assertLessEqual(names, BLUETOOTH_REFLECTED, "unexpected reflected methods: %s" % (names - BLUETOOTH_REFLECTED))

    def test_ui_reflection_is_blur_only(self):
        """Ui.blurDrawable reflects only the platform blur names, on the view, its ViewRootImpl and the drawable it
        returns: never a class by name, a declared/private member, setAccessible, a binder or the SMC service."""
        files = [f for f in src_files() if os.path.basename(f) == UI_BLUR_FILE]
        self.assertEqual(len(files), 1)
        raw = re.sub(r"//[^\n]*|/\*.*?\*/", "", read(files[0]), flags=re.S)
        body = method_body(raw, UI_BLUR_METHOD)
        self.assertNotRegex(body, r"Class\.forName|getDeclaredMethod|setAccessible|ServiceManager|IBinder|com\.smc|"
                                  r"\bI\w*Service\b|Smc|Mstar|TvManager|Power|Light|Factory|Hdcp")
        sites = re.findall(r"getMethod\(\s*([^,)\s]+)", body)
        self.assertTrue(sites, "blurDrawable no longer reflects: drop the Ui.java allowlist")
        self.assertTrue(all(x.startswith('"') for x in sites), "every getMethod names its method by a literal: %s" % sites)
        names = {x.strip('"') for x in sites}
        self.assertLessEqual(names, UI_BLUR_REFLECTED, "unexpected reflected methods: %s" % (names - UI_BLUR_REFLECTED))
        # the receivers are the view, its root and the blur drawable, never a class looked up by name
        self.assertEqual(set(re.findall(r"(\w+(?:\.class|\.getClass\(\)))\.getMethod\(", body)),
                         {"View.class", "root.getClass()", "d.getClass()"})
        self.assertNotIn("java.lang.reflect", raw)

    def test_no_sockets_and_exec_only_for_the_ping(self):
        """Prism opens no network connection of its own: no java.net Socket/URL/HttpURLConnection/URLConnection
        anywhere (app or core) but HomeDownloads (the user's optional Projectivy / Aptoide TV download, HTTPS to the
        developers' fixed hosts), and Runtime.exec / ProcessBuilder only in NetworkDiagnosisActivity (VAVA's ping)."""
        files = src_files() + [os.path.join(d, f) for d, _, fs in os.walk(os.path.join(APP, "core")) for f in fs
                               if f.endswith(".java")]
        for f in files:
            code = code_of(f)
            rel = os.path.relpath(f, APP)
            if os.path.basename(f) == "HomeDownloads.java":
                # The one exception (moved from VavaMenu, no longer in the image): Interface's optional Projectivy /
                # Aptoide TV downloads, started only by the user's OK, over HTTPS from the developers' fixed hosts,
                # installed only when signed with the developer's certificate. No socket of its own.
                self.assertNotRegex(code, r"\b(Socket|ServerSocket|DatagramSocket|SSLSocket)\b", rel)
                urls = [u for u in re.findall(r'"(\w+://[^"]*)"', read(f)) if u != "https://"]
                self.assertTrue(urls, "HomeDownloads names its hosts")
                for u in urls:
                    self.assertRegex(u, r"^https://(raw\.githubusercontent\.com/spocky/|github\.com/spocky/|"
                                        r"ws75\.aptoide\.com/|pool\.apk\.aptoide\.com/)", u)
                self.assertIn('startsWith("https://")', read(f), "redirects stay on HTTPS")
                self.assertIn("checkSigner(", code)
                continue
            base = os.path.basename(f)
            if base in OTA_NET:
                # The second exception: the over-the-air update (design 2026-12-17). Only OtaHttp opens connections,
                # and only through OtaRedirects.walk, which checks every hop with OtaHosts (HTTPS, GitHub's 3 hosts,
                # default port) before it is opened; redirects are never followed by the library. The others only
                # parse URLs (OtaHosts, OtaRedirects) or read the answer OtaHttp opened (OtaDownloadService).
                self.assertNotRegex(code, r"\b(Socket|ServerSocket|DatagramSocket|SSLSocket)\b", rel)
                self.assertNotRegex(code, r"https?://", rel + ": no host written outside OtaCheck/OtaHosts")
                opens = re.findall(r"\bopenConnection\s*\(", code)
                if base == "OtaHttp.java":
                    self.assertEqual(len(opens), 2, "OtaHttp opens in one place (job network or default)")
                    self.assertIn("OtaRedirects.walk(", code)
                    self.assertIn("setInstanceFollowRedirects(false)", code)
                    self.assertNotRegex(code, r"TrustManager|HostnameVerifier|setSSLSocketFactory", rel)
                else:
                    self.assertFalse(opens, rel + " opens no connection")
                    self.assertNotRegex(code, r"new\s+URL\s*\([^)]*\)\s*\.\s*openConnection", rel)
                continue
            self.assertNotRegex(code, r"\bjava\.net\.(\w*Socket\w*|URL|URI|HttpURLConnection|URLConnection|"
                                      r"HttpsURLConnection|DatagramSocket|ServerSocket)\b", rel)
            self.assertNotRegex(code, r"\b(Socket|ServerSocket|DatagramSocket|SSLSocket|URL|HttpURLConnection|"
                                      r"HttpsURLConnection|URLConnection)\s*[\(\)]|new\s+(Socket|URL|ServerSocket|"
                                      r"DatagramSocket)\s*\(|\bopenConnection\s*\(", rel)
            if os.path.basename(f) != "NetworkDiagnosisActivity.java":
                self.assertNotRegex(code, r"Runtime\s*\.\s*getRuntime\s*\(\s*\)\s*\.\s*exec|\bProcessBuilder\b|"
                                          r"\.exec\s*\(", rel + ": Runtime.exec only in NetworkDiagnosisActivity")
        nd = [f for f in src_files() if os.path.basename(f) == "NetworkDiagnosisActivity.java"]
        self.assertEqual(len(nd), 1)
        raw = read(nd[0])
        execs = re.findall(r"\.exec\s*\(([^;]*)\)", raw)
        self.assertEqual(len(execs), 1, "one exec: VAVA's ping")
        self.assertRegex(execs[0], r'^new String\[\]\s*\{\s*"ping"', "the exec is the ping, with fixed arguments")

    def test_guard_exists(self):
        self.assertTrue([f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"],
                        "src/.../HardwareGuard.java is missing")



def vava_light_sequences():
    """VAVA's light writes in order, per request: {"mode0"|"mode1"|"mode2"|"slider": [key=value | key | "CMD"]}.
    A value is given when VAVA puts a constant; consecutive repeats of one key (model 2's clamp branches) collapse."""
    def walk(lines, regs):
        out = []
        for ln in lines:
            ln = ln.strip()
            m = re.match(r'const-string (v\d+), "(light_\w+)"$', ln)
            if m:
                regs[m.group(1)] = m.group(2)
                continue
            m = re.match(r"const(?:/\w+)? (v\d+), (-?0x[0-9a-f]+)$", ln)
            if m:
                regs[m.group(1)] = number(m.group(2))
                continue
            m = re.match(r"invoke-virtual \{p0, (v\d+), (\w+)\}, .*->putSettingGlobalInt\(", ln)
            if m:
                key = regs.get(m.group(1))
                val = regs.get(m.group(2))
                item = "%s=%d" % (key, val) if isinstance(val, int) and key != "light_model" else key
                if not out or out[-1].split("=")[0] != key:
                    out.append(item)
                continue
            if "->setGeneralStrCmd(" in ln:
                out.append("CMD")
            if re.match(r"(move-result|add-int|sub-int|aget|iget|sget)\S* (v\d+)", ln):
                regs.pop(re.match(r"\S+ (v\d+)", ln).group(1), None)
        return out

    lsm = methods(vava_smali("picture", "light", "LSMBottomFragment.smali"))["onOptionClick(Landroid/view/ViewGroup;I)V"]
    text = [l for l in lsm if l.strip()]
    first = next(i for i, l in enumerate(text) if l.strip().startswith(":pswitch_"))
    pre_regs = {}
    pre = walk(text[:first], pre_regs)
    sw = re.search(r"\.packed-switch 0x0\s+(:pswitch_\w+)\s+(:pswitch_\w+)\s+(:pswitch_\w+)", "\n".join(l.strip() for l in text))
    labels = sw.groups()
    starts = {}
    for i, l in enumerate(text):             # the first place of each label is its code (later: the switch table)
        if l.strip().startswith(":pswitch_") and not l.strip().startswith(":pswitch_data"):
            starts.setdefault(l.strip(), i)
    data = next(i for i, l in enumerate(text) if l.strip().startswith(":pswitch_data"))
    order = sorted(starts.values())
    seqs = {}
    for model, lab in enumerate(labels):
        a = starts[lab]
        b = min([x for x in order if x > a] + [data])
        seqs["mode%d" % model] = pre + walk(text[a:b], dict(pre_regs))
    lb = methods(vava_smali("picture", "light", "LightBrightnessFragment.smali"))["updateValues(I)V"]
    seqs["slider"] = walk(lb, {})
    return seqs


class LightRules(unittest.TestCase):
    """Task 9: the light write is VAVA's, and the guard can send nothing else."""

    def guard_files(self):
        g = [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"]
        self.assertTrue(g)
        return g

    def test_plan_matches_vava_order(self):
        vava = vava_light_sequences()
        # VAVA: model 2 puts the customer value only when it was outside 1..10 (=10 or =1, collapsed to one item)
        self.assertEqual(vava["mode0"], ["light_model", "CMD", "light_brightness=10"])
        self.assertEqual(vava["mode1"], ["light_model", "CMD", "light_brightness=9"])
        self.assertEqual(vava["mode2"], ["light_model", "light_brightness_customer=10", "CMD"])
        self.assertEqual(vava["slider"], ["light_model", "light_brightness", "light_brightness_customer", "CMD"])
        plans = {(k, int(m), int(c)): (seq, int(row), int(br)) for k, m, c, seq, row, br in Harness.lines("PLAN")}

        def keys(items):      # key names before the command, key=value after it (VAVA's constants)
            cut = items.index("CMD")
            return [x.split("=")[0] for x in items[:cut]] + items[cut:]

        for name, ours in (("mode0", ("mode", 0, 3)), ("mode1", ("mode", 1, 3)), ("mode2", ("mode", 2, 14)),
                           ("slider", ("slider", 2, 5))):
            self.assertEqual(keys(plans[ours][0].split(",")), keys(vava[name]), name)
        self.assertEqual(plans[("mode", 2, 14)][0], "light_model=2,light_brightness_customer=10,CMD")
        self.assertEqual(plans[("mode", 2, 0)][0], "light_model=2,light_brightness_customer=1,CMD")
        self.assertEqual(plans[("mode", 2, 3)][0], "light_model=2,CMD")      # in range: VAVA writes nothing more
        for b in range(1, 11):
            seq, row, br = plans[("slider", 2, b)]
            self.assertEqual(seq, "light_model=2,light_brightness=%d,light_brightness_customer=%d,CMD" % (b, b))
            self.assertEqual((row, br), (b - 1, b))
        self.assertEqual(plans[("mode", 0, 3)][1:], (9, 10))
        self.assertEqual(plans[("mode", 1, 3)][1:], (8, 9))
        self.assertEqual(plans[("mode", 2, 3)][1:], (2, 3))
        self.assertEqual(plans[("mode", 2, 9)][1:], (8, 9))          # missing customer: VAVA's default 9
        self.assertEqual(plans[("mode", 2, 14)][1:], (9, 10))
        self.assertEqual(plans[("mode", 2, 0)][1:], (0, 1))
        for m, b, v in Harness.lines("PLANBAD"):
            self.assertEqual(v, "rejected", (m, b))

    def test_slider_spacing(self):
        # VAVA waits 500 ms after a move; ours is live at 150 ms (user 2026-12-20: 500 ms looked late), never under
        # the pacer's 100 ms gap after a light command (the projector answers OK in about 65 ms)
        lb = vava_smali("picture", "light", "LightBrightnessFragment$1.smali")
        self.assertRegex(lb, r"const-wide/16 (v\d+), 0x1f4\s+invoke-virtual \{v\d+, v\d+, \1, v\d+\}, Landroid/os/Handler;->postDelayed")
        delay = int_const(core_source("LightSession.java"), "SLIDER_DELAY_MS")
        self.assertEqual(delay, 150)
        self.assertGreater(delay, int_const(core_source("CommandPacer.java"), "GAP_MS"))

    def test_guard_sends_only_preset_rows(self):
        for g in self.guard_files():
            code = code_of(g)
            calls = re.findall(r"\bsetGeneralStrCmd\b", code)
            self.assertEqual(len(calls), 1, "exactly one setGeneralStrCmd call in the guard")
            # built once, logged and sent: cmd = LightPresets.command(LightPresets.indexFor(...)), never reassigned
            self.assertRegex(code, r"\bsetGeneralStrCmd\(\s*cmd\s*\)", "the command sent is the logged string cmd")
            self.assertEqual(len(re.findall(r"\bcmd\s*=[^=]", code)), 1, "cmd assigned once")
            self.assertRegex(code, r"\bfinal String cmd\s*=\s*LightPresets\.command\(\s*LightPresets\.indexFor\(",
                             "the only command is LightPresets.command(LightPresets.indexFor(...))")
            with_strings = re.sub(r"//[^\n]*|/\*.*?\*/", "", read(g), flags=re.S)
            self.assertNotRegex(with_strings, r'"[^"\n]*AT\+', "no AT command text in the guard")
            self.assertNotRegex(code, r"(?i)\b\w*(powerOff|factory|hdcp)\w*\b")
            body = code[code.index("public LightResult setLight("):]
            body = body[:body.index("\n    }\n")]
            before = body[:body.index("setGeneralStrCmd")]
            self.assertLess(before.find("heatLockSource()"), before.find("putInt("), "heat lock checked first, before any write")
            self.assertGreaterEqual(before.find("heatLockSource()"), 0)
            # the last check and the command: one HeatGate.whileOpen (the lock held across the send), after the writes
            gate = before.rfind("heat.whileOpen(")
            self.assertGreater(gate, before.rindex("putInt("), "the heat lock is checked again after the Settings writes")
            held = before[gate + len("heat.whileOpen("):]
            m = re.match(r"\s*(\w+)\s*->\s*\{", held)
            self.assertTrue(m, "whileOpen(src -> { ... }) holds the send")
            self.assertRegex(held, r"if\s*\(\s*%s\s*!=\s*null\s*\)\s*return\s+%s\s*;" % (m.group(1), m.group(1)),
                             "refused inside the lock when it is not open")
            depth = 0
            for ch in held[m.end() - 1:]:
                depth += {"{": 1, "}": -1}.get(ch, 0)
                self.assertGreaterEqual(depth, 1, "the whileOpen body stays open up to the command")
            gate_src = code_of(os.path.join(CORE, "HeatGate.java"))
            wo = gate_src[gate_src.index("T whileOpen("):]
            wo = wo[:wo.index("\n    }\n")]
            self.assertRegex(wo, r"synchronized \(lock\) \{\s*return body\.run\(lock\.source\(", "whileOpen holds the lock")
            self.assertNotIn("synchronized", "".join(re.findall(r"public \w+ heatLock\w*\(\)\s*\{[^}]*\}", code)),
                             "the any-thread reads never take the lock")
            self.assertIn("Looper.getMainLooper()", body)

    def test_only_guard_and_core_mention_the_command(self):
        for f in src_files():
            if os.path.basename(f) in AIDL_USERS:
                continue
            self.assertNotRegex(code_of(f), r"\bsetGeneralStrCmd\b|AT\+", os.path.relpath(f, SRC))
            self.assertNotRegex(read(f), r'"AT\+', os.path.relpath(f, SRC))

    def test_lock_drops_waiting_light_command(self):
        src = core_source("LightSession.java")
        self.assertRegex(src, r"drop\(CommandPacer\.KIND_STR_CMD\)")
        self.assertEqual(re.search(r'KIND_STR_CMD = "(\w+)"', core_source("CommandPacer.java")).group(1), "generalStrCmd")

    def test_no_temp_warning_activity(self):
        manifest = read(os.path.join(APP, "AndroidManifest.xml"))
        self.assertNotIn("TEMP_WARNING", re.sub(r"<!--.*?-->", "", manifest, flags=re.S))
        self.assertIn('android:name=".LightHook"', manifest)
        self.assertRegex(manifest, r'\.LightHook"[^>]*android:permission="android\.permission\.WRITE_SECURE_SETTINGS"')
        self.assertRegex(manifest, r'android:name="\.LightActivity" android:exported="false"')
# Task 11: the Image menu reaches MediaTek's TvConfig through our own minimal TVNative (two natives of the vendor TV
# library) and only through HardwareGuard's tvConfig* methods, which check ImageValues' allow-lists.
TVN = os.path.join(ROOT, "build", "vsmali", "GFSettings", "com", "mediatek", "twoworlds", "tv", "TVNative.smali")
PIC = os.path.join(GF, "picture")
TV_USERS = ("HardwareGuard.java", "TVNative.java")
TVJNI_MARK = "GENERATED by tools/aosp/gen-tvjni-stubs.py"


def tvjni_stub_files():
    """The generated MediaTek JNI stub sources: under src/com/mediatek/twoworlds/tv, first line carries the mark."""
    out = []
    for f in src_files():
        if os.path.relpath(f, SRC).startswith(os.path.join("com", "mediatek", "twoworlds", "tv") + os.sep):
            with open(f, encoding="utf-8") as h:
                if TVJNI_MARK in h.readline():
                    out.append(f)
    return out


class ImageRules(unittest.TestCase):
    def test_only_guard_uses_tvnative(self):
        # The generated MediaTek JNI stubs (tools/aosp/gen-tvjni-stubs.py) live in com.mediatek and are exempt from
        # the com.mediatek part only; tools/tests/test_tvjni_stubs.py checks they are bodiless and never named by
        # Prism's own code, and none of them may mention TVNative.
        stubs = set(tvjni_stub_files())
        bad = [os.path.relpath(f, SRC) for f in src_files()
               if os.path.basename(f) not in TV_USERS
               and re.search(r"\bTVNative\b" if f in stubs else r"com\.mediatek|\bTVNative\b", code_of(f))]
        self.assertEqual(bad, [], "only HardwareGuard.java may use TVNative")

    def test_tvnative_declares_its_natives_and_loads_lazily(self):
        f = [f for f in src_files() if os.path.basename(f) == "TVNative.java"]
        self.assertEqual(len(f), 1)
        code = code_of(f[0])
        natives = re.findall(r"\bnative\s+\w+\s+(\w+)\s*\(", code)
        self.assertEqual(sorted(natives), ["getConfigValue_native", "getVideoInfoValue_native", "setConfigValue_native",
                                           "setVideoInfoValue_native"])
        self.assertNotRegex(code, r"\bstatic\s*\{", "no static initializer: the library loads on the first use only")

    def test_tvnative_signatures_match_vava(self):
        if not os.path.exists(TVN):
            self.skipTest("VAVA smali not present")
        t = read(TVN)
        self.assertIn("static native getConfigValue_native(ILjava/lang/String;)I", t)
        self.assertIn("static native setConfigValue_native(ILjava/lang/String;II)I", t)

    def test_image_reset_keystone_is_vavas_confirm_window(self):
        """Image > Reset = ConfirmWindow.resetProjector: read, STARTUP(read), SET(0s), TERMINATE(0s), no SAVE, no
        sleep; projection 0 only after the keystone steps succeeded. The keystone screen's Reset stays SET/SAVE."""
        g = code_of([f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"][0])
        body = g[g.index("KeystoneResult resetKeystoneLikeVava("):]
        body = body[:body.index("\n    }")]
        self.assertLess(body.index("readKeystone()"), body.index("imageResetSteps("))
        self.assertIn("setKeystone(w.mode, w.coordinate, w.values, w.why)", body, "through the allow-listed write")
        self.assertRegex(body, r"if\s*\(\s*!r\.ok\s*\)\s*return r;", "stops at the first failure")
        self.assertNotRegex(body, r"SAVE|sleep|setTrapzoidCorrection")
        pj = g[g.index("void resetProjectorLikeVavaAsync("):]
        pj = pj[:pj.index("\n    }")]
        self.assertRegex(pj, r"k\.ok\s*\?\s*setProjectionMode\(0\)\s*:\s*null", "projection only after the keystone")
        core = code_of(os.path.join(CORE, "KeystoneSession.java"))
        steps = core[core.index("Write[] imageResetSteps("):]
        steps = steps[:steps.index("\n    }")]
        self.assertEqual(re.findall(r"new Write\((\w+),", steps), ["STARTUP", "SET", "TERMINATE"])
        act = code_of([f for f in src_files() if os.path.basename(f) == "ImageActivity.java"][0])
        self.assertIn("resetProjectorLikeVavaAsync(", act)
        self.assertNotRegex(act, r"resetKeystone\b|resetKeystoneAsync|keystoneAsync")
        rk = g[g.index("KeystoneResult resetKeystone()"):]
        rk = rk[:rk.index("\n    }")]
        self.assertIn("KeystoneSession.SAVE", rk, "the keystone screen's own Reset is unchanged (SET, 100 ms, SAVE)")

    def test_guard_tv_calls_are_checked(self):
        g = [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"][0]
        code = code_of(g)
        self.assertEqual(len(re.findall(r"setConfigValue_native\s*\(", code)), 1, "one TvConfig write call")
        body = code[code.index("boolean tvConfigSet("):]
        body = body[:body.index("setConfigValue_native")]
        self.assertIn("ImageValues.tvWriteAllowed(", body)
        self.assertIn("ImageValues.tvRestoreAllowed(key, value, read, tvWritten)", body,
                      "an undo only restores the session's first read of a key written forward in the session")
        self.assertRegex(body, r"if\s*\(\s*!restore\s*\)\s*ImageValues\.tvRecordWrite\(tvWritten, key\)",
                         "forward writes are recorded before the call")
        rd0 = code[code.index("Integer tvConfigGet("):]
        self.assertIn("ImageValues.tvRecordRead(tvRead, key, v)", rd0[:rd0.index("return v")],
                      "reads go to the first-read table (a later read never replaces the first)")
        self.assertIn("tvLast.get(key)", body, "brightness etc. only rewrite the value last read")
        self.assertRegex(body, r"if\s*\(\s*!allowed\s*\)")
        rd = code[code.index("Integer tvConfigGet("):]
        self.assertIn("ImageValues.tvReadable(", rd[:rd.index("getConfigValue_native")])
        ns = code[code.index("void tvConfigNewSession("):]
        self.assertIn("tvRead.clear()", ns[:ns.index("}")])
        self.assertIn("tvWritten.clear()", ns[:ns.index("}")])
        raw = read(g)
        op = raw[raw.index("String tvConfigOpen("):]
        op = op[:op.index("TVNative.load()") + 20]
        self.assertRegex(op, r'getProcessName\(\)[\s\S]*endsWith\(":image"\)\s*\?\s*TVNative\.load\(\)',
                         "the TV library is loaded only in the :image process")
        act = [f for f in src_files() if os.path.basename(f) == "ImageActivity.java"][0]
        a = code_of(act)
        self.assertLess(a.index("tvConfigNewSession()"), a.index("new ImageSession("), "a new guard session per ImageSession")

    def test_3d_goes_through_vavas_call_and_keeps_the_keystone(self):
        """TvConfig refuses 3D on the device; VAVA's setVideoInfoValue(6 / 8) works but zeroes the keystone (2026-12-22)."""
        code = code_of([f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"][0])
        self.assertEqual(len(re.findall(r"setVideoInfoValue_native\s*\(", code)), 1, "one video info write call")
        body = code[code.index("boolean tvConfigSet("):code.index("boolean holdKeystone(")]
        self.assertLess(body.index("ImageValues.tvWriteAllowed("), body.index("setVideoInfoValue_native"))
        self.assertLess(body.index("!holdKeystone()"), body.index("setVideoInfoValue_native"), "keystone read first")
        self.assertRegex(body, r"finally\s*\{\s*if\s*\(threeD\)\s*worker\.postDelayed\(keystoneKeeper", "checked after")
        keep = code[code.index("private void keepKeystone("):code.index("private void endKeystoneHold(")]
        self.assertRegex(keep, r"last = --keystoneChecks <= 0;\s*restoreHeldKeystone\(last\)", "always sent at the end")
        self.assertGreaterEqual(int(re.search(r"KEYSTONE_CHECKS = (\d+)", code).group(1)), 14, "after the light is back (12.6 s)")
        back = code[code.index("private void restoreHeldKeystone("):]
        order = [back.index("KeystoneSession." + m + ", -1, keystoneHeld") for m in ("STARTUP", "SET", "SAVE", "TERMINATE")]
        self.assertEqual(order, sorted(order), "VAVA's sequence")
        v = code_of(os.path.join(CORE, "ImageValues.java"))
        self.assertIn("VID_3D.equals(key) ? 6 : VID_3D_LR.equals(key) ? 8 : -1", v)

    def test_values_match_vava(self):
        if not os.path.isdir(PIC):
            self.skipTest("VAVA smali not present")
        v = read(os.path.join(CORE, "ImageValues.java"))
        def arr(path):
            t = read(path)
            m = re.search(r"\.array-data 4\s+((?:0x[0-9a-f]+\s+)+)\.end array-data", t)
            return [int(x, 16) for x in m.group(1).split()]
        modes = arr(os.path.join(PIC, "image", "ImageSchemaFragment.smali"))
        cts = arr(os.path.join(PIC, "advanced", "CTBottomFragment.smali"))
        self.assertIn("MODES = {%s}" % ", ".join(map(str, modes)), v)
        self.assertIn("COLOR_TEMPS = {%s}" % ", ".join(map(str, cts)), v)
        ip = read(os.path.join(PIC, "image", "ImageParamFragment.smali"))
        for c in ("const/16 v3, 0x14", "const/16 v3, 0x64", "const/16 v3, 0x32"):     # max 20, max 100, hue offset 50
            self.assertIn(c, ip)
        self.assertIn("new Param(HUE, 100, 50)", v)
        self.assertIn("new Param(SHARPNESS, 20, 0)", v)
        rgb = read(os.path.join(PIC, "advanced", "RGBFragment.smali"))
        self.assertIn("const/16 v1, 0xc8", rgb)
        self.assertIn("new Param(GAIN_R, 200, 100)", v)

    def test_vava_sliders_write_settings_global(self):
        """VAVA's sliders are MultiSeekBarView with setSettingGlobal(true): Settings.Global only, no TvConfig write."""
        if not os.path.isdir(PIC):
            self.skipTest("VAVA smali not present")
        for f in (os.path.join(PIC, "image", "ImageParamFragment.smali"), os.path.join(PIC, "advanced", "RGBFragment.smali")):
            self.assertRegex(read(f), r"const/4 v1, 0x1\s+invoke-virtual \{v0, v1\}, Lcom/smc/gf/setting/widget/MultiSeekBarView;->setSettingGlobal\(Z\)V")
        s = read(os.path.join(CORE, "ImageSession.java"))
        step = s[s.index("public int sliderStep("):]
        step = step[:step.index("\n    }\n")]
        self.assertIn("putGlobal(", step)
        self.assertNotIn("setTv(", step)

    def test_no_factory_ini_or_light_writes_in_image(self):
        for f in src_files() + [os.path.join(CORE, "ImageSession.java"), os.path.join(CORE, "ImageValues.java")]:
            if not os.path.basename(f).startswith("Image"):
                continue
            code = code_of(f)
            self.assertNotRegex(code, r"saveDisplayIni|setDispIniParameter|setMfcLevel|setGeneralStrCmd|setTrapzoidCorrection",
                                os.path.basename(f))

# ---------------------------------------------------------------------------------------------------------------
# Audio menu: the guard's only two calls to MediaTek's factory audio HAL (HIDL), the allow-list for that HAL.
# set_mute (0x14) on VAVA's four paths, set_speaker_delay (6) with VAVA's 0..250 in steps of 25. Same codes and
# parcel layout as VAVA's own proxy (build/vsmali/GFSettings/vendor/..., git-ignored), and nobody else talks HIDL.
# ---------------------------------------------------------------------------------------------------------------
AUDIO_HAL_PROXY = os.path.join(ROOT, "build", "vsmali", "GFSettings", "vendor", "mediatek", "tv", "mtktvfactory",
                               "V1_0", "IMtkTvFApiAudio$Proxy.smali")
AUDIO_HAL_ALLOWED = {"HIDL_AUDIO_SET_MUTE": ("a_hidl_mtktvfapi_aud_adv_set_mute", "(IZ)I",
                                             ["writeInterfaceToken", "writeInt32", "writeBool"]),
                     "HIDL_AUDIO_SET_SPEAKER_DELAY": ("a_hidl_mtktvfapi_aud_adv_set_speaker_delay", "(I)I",
                                                      ["writeInterfaceToken", "writeInt32"])}
HW_CALL = re.compile(r"Landroid/os/(?:HwParcel;->(\w+)|IHwBinder;->(transact))\(")


GUARD_JAVA = os.path.join(APP, "src", "org", "prism", "projector", "HardwareGuard.java")


def guard_code():
    g = [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"]
    if not g:
        raise AssertionError("HardwareGuard.java is missing")
    return code_of(g[0])


def method_body(code, head):
    """The text of the Java method starting at `head` up to its closing brace (members are indented 4)."""
    i = code.index(head)
    return code[i:code.index("\n    }\n", i)]


def proxy_method(text, name, sig):
    m = re.search(r"\.method public %s%s\n(.*?)\.end method" % (re.escape(name), re.escape(sig)), text, re.S)
    if not m:
        raise AssertionError("%s%s not in VAVA's proxy" % (name, sig))
    return m.group(1)


class AudioHal(unittest.TestCase):
    def test_codes_and_parcels_match_vava(self):
        if not os.path.isfile(AUDIO_HAL_PROXY):
            raise unittest.SkipTest("%s is missing (git-ignored)" % AUDIO_HAL_PROXY)
        text = read(AUDIO_HAL_PROXY)
        code = guard_code()
        for const, (name, sig, writes) in AUDIO_HAL_ALLOWED.items():
            body = proxy_method(text, name, sig)
            calls = [a or b for a, b in HW_CALL.findall(body)]
            first = calls[:calls.index("transact")]
            self.assertEqual([c for c in first if c.startswith("write")], writes, name)
            m = re.search(r"const(?:/4|/16)? v3, (0x[0-9a-f]+)\s+const/4 v4, 0x0\s+invoke-interface \{v2, v3, v0, v1, v4\}"
                          r", Landroid/os/IHwBinder;->transact", body)
            self.assertTrue(m, name)
            self.assertEqual(int_const(code, const), int(m.group(1), 16), name)     # same code, flags 0 (not oneway)

    def test_guard_sends_only_allowed_codes(self):
        code = guard_code()
        # exactly two transacts, one per helper, each with its own allowed code set
        found = re.findall(r"(\w+)\.transact\s*\(\s*(\w+)", code)
        self.assertEqual(len(re.findall(r"\.transact\s*\(", code)), 2, "two HIDL transacts: audioCall and readWakeReason")
        self.assertEqual(sorted(found), [("audioHal", "code"), ("wakeHal", "HIDL_SYSTEM_WAKE_READ")],
                         "HIDL transact with a literal or unknown code: %s" % found)
        audio = method_body(code, "private String audioCall(")
        self.assertEqual(audio.count(".transact("), 1)
        self.assertIn("audioHal.transact(code,", audio)
        sent = set(re.findall(r"audioCall\(\s*\w+\s*,\s*(\w+)", code))
        self.assertEqual(sent, set(AUDIO_HAL_ALLOWED), "HIDL codes sent: %s" % sorted(sent))
        wake = method_body(code, "private int readWakeReason()")
        self.assertEqual(wake.count(".transact("), 1)
        self.assertIn("wakeHal.transact(HIDL_SYSTEM_WAKE_READ,", wake)
        self.assertIn('"vendor.mediatek.tv.mtktvfactory@1.0::IMtkTvFApiAudio"', read(
            [f for f in src_files() if os.path.basename(f) == "HardwareGuard.java"][0]))

    def test_paths_and_delays_are_vavas(self):
        dev = core_source("AudioDeviceSession.java")
        paths = {n: int(re.search(r"\b%s\s*=\s*(\d+)" % n, dev).group(1))
                 for n in ("PATH_ALL", "PATH_SPDIF", "PATH_MAIN_SPEAKER", "PATH_HDMI_ARC")}
        self.assertEqual(paths, {"PATH_ALL": 0, "PATH_SPDIF": 2, "PATH_MAIN_SPEAKER": 4, "PATH_HDMI_ARC": 7})
        m = re.search(r"static boolean isMutePath\(int path\)\s*\{\s*return ([^;]+);", dev)
        self.assertTrue(m, "isMutePath")
        self.assertEqual(sorted(re.findall(r"path == (\w+)", m.group(1))),
                         ["PATH_ALL", "PATH_HDMI_ARC", "PATH_MAIN_SPEAKER", "PATH_SPDIF"])
        sync = core_source("AudioSyncSession.java")
        self.assertEqual((int_const(sync, "DELAY_STEP"), int_const(sync, "DELAY_MAX")), (25, 250))
        code = guard_code()
        self.assertRegex(code, r"if \(!AudioDeviceSession\.isMutePath\(path\)\) return audioDone")
        self.assertRegex(code, r"if \(!AudioSyncSession\.isDelay\(delay\)\) return audioDone")

    def test_only_guard_talks_hidl(self):
        bad = [os.path.relpath(f, SRC) for f in src_files() if os.path.basename(f) != "HardwareGuard.java"
               and re.search(r"\b(HwBinder|IHwBinder|HwParcel|IHwInterface)\b", code_of(f))]
        self.assertEqual(bad, [], "only HardwareGuard may use HIDL")


SYSTEM_HAL_PROXY = os.path.join(ROOT, "build", "vsmali", "ProjectorSettings", "vendor", "mediatek", "tv",
                                "mtktvfactory", "V1_0", "IMtkTvFApiSystem$Proxy.smali")


class WakeRegister(unittest.TestCase):
    """Boot-to-input (power rewrite, Task 5): the one fixed wake read of IMtkTvFApiSystem, same call as VAVA's HomeActivity."""

    @staticmethod
    def wake_body(code):
        return method_body(code, "private int readWakeReason()")

    def test_code_and_parcel_match_vava(self):
        if not os.path.isfile(SYSTEM_HAL_PROXY):
            raise unittest.SkipTest("%s is missing (git-ignored)" % SYSTEM_HAL_PROXY)
        body = proxy_method(read(SYSTEM_HAL_PROXY), "a_hidl_a_mtktvfapi_sys_read_reg",
                            "(IILvendor/mediatek/tv/mtktvfactory/V1_0/IMtkTvFApiSystem$a_hidl_a_mtktvfapi_sys_read_regCallback;)V")
        calls = [a or b for a, b in HW_CALL.findall(body)]
        first = calls[:calls.index("transact")]
        self.assertEqual([c for c in first if c.startswith("write")],
                         ["writeInterfaceToken", "writeInt32", "writeInt32"])
        m = re.search(r"const(?:/4|/16)? v3, (0x[0-9a-f]+)\s+const/4 v4, 0x0\s+invoke-interface \{v2, v3, v0, v1, v4\}"
                      r", Landroid/os/IHwBinder;->transact", body)
        self.assertTrue(m)
        code = guard_code()
        self.assertEqual(int_const(code, "HIDL_SYSTEM_WAKE_READ"), int(m.group(1), 16))   # flags 0 (not oneway)
        self.assertEqual(re.search(r'SYSTEM_HAL = "([^"]+)"', read(GUARD_JAVA)).group(1),
                         re.search(r'const-string v1, "(vendor[^"]+IMtkTvFApiSystem)"', body).group(1))
        mine = self.wake_body(code)
        order = re.findall(r"request\.(writeInterfaceToken|writeInt32)\(", mine)
        self.assertEqual(order, ["writeInterfaceToken", "writeInt32", "writeInt32"])
        # reply: verifySuccess, then value, then ret (VAVA keeps only the value)
        self.assertLess(mine.index("verifySuccess"), mine.index("readInt32"))
        self.assertEqual(mine.count("reply.readInt32()"), 2)

    def test_wake_read_has_fixed_args(self):
        code = guard_code()
        self.assertEqual(len(re.findall(r"\breadWakeReason\s*\(", code)), 2, "one definition, one caller")
        self.assertRegex(code, r"private int readWakeReason\(\)\s*\{")
        mine = self.wake_body(code)
        self.assertEqual(re.findall(r"request\.writeInt32\((\w+)\)", mine), ["0x0e", "0x39"])
        self.assertIn("reply.readInt32() & 0xff", mine)
        self.assertRegex(mine, r"Looper\.myLooper\(\) == Looper\.getMainLooper\(\)")
        self.assertIn("return -1;", mine)
        public = re.findall(r"public int (\w*[Ww]ake\w*)\(\)", code)
        self.assertEqual(public, ["bootWakeReason"], "the only public wake method takes no argument")
        for f in src_files():
            self.assertNotRegex(code_of(f), r"readReg", f)
        for f in core_files_all():
            self.assertNotRegex(code_of(f), r"readReg", f)

    def test_guard_sends_no_other_system_code(self):
        code = guard_code()
        self.assertEqual(re.findall(r"HIDL_SYSTEM_\w+", " ".join(re.findall(r"static final int (HIDL_SYSTEM_\w+)", code))),
                         ["HIDL_SYSTEM_WAKE_READ"])
        self.assertEqual(int_const(code, "HIDL_SYSTEM_WAKE_READ"), 0x19)
        self.assertEqual(len(re.findall(r"\bSYSTEM_HAL\b", code)), 3)        # declaration, getService, interface token
        for bad in ("setEmmcEnvVar", "EnvVar", "env_var", "sys_write", "write_reg"):
            self.assertNotIn(bad, code)
        for f in src_files():
            if os.path.basename(f) != "HardwareGuard.java":
                self.assertNotIn("IMtkTvFApiSystem", code_of(f), f)


def core_files_all():
    out = []
    for dirpath, _, files in os.walk(CORE):
        out += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    return out


class InputsRules(unittest.TestCase):
    """The input bar (HDMI inputs rewrite, Task 4): read only, VAVA's filter beaten by priority, no hint text, no HPD."""
    LIVETV_PRIORITY = 0         # Task 1: LiveTV's VIEW_INPUTS filter has no priority set (resolve.txt priority=0)
    FORBIDDEN = ("setHdmiHpdOnOff", "readReg", "writeReg", "setConfigValue", "setChgSource", "HdmiTvClient",
                 "InputChangeListener", "twoworlds", "MtkTv", "com.smc", "setComponentEnabledSetting", "hdmi_control_")

    @staticmethod
    def inputs_files():
        files = [os.path.join(SRC, "org", "prism", "projector", n) for n in ("InputsActivity.java", "InputsUi.java")]
        files += [os.path.join(CORE, n) for n in sorted(os.listdir(CORE)) if n.startswith("Input")]
        return files

    @staticmethod
    def raw_code(path):
        """Comments stripped, string literals kept (the forbidden settings names appear as strings)."""
        return re.sub(r"//[^\n]*|/\*.*?\*/", "", read(path), flags=re.S)

    def test_files_exist(self):
        for f in self.inputs_files():
            self.assertTrue(os.path.isfile(f), f)

    def test_no_forbidden_calls(self):
        for f in self.inputs_files():
            code, raw = code_of(f), self.raw_code(f)
            for name in self.FORBIDDEN:
                self.assertNotIn(name, code, "%s uses %s" % (os.path.basename(f), name))
                self.assertNotIn(name, raw, "%s names %s in a string" % (os.path.basename(f), name))

    def test_manifest_filter(self):
        m = read(os.path.join(APP, "AndroidManifest.xml"))
        act = re.search(r'<activity android:name="\.InputsActivity"([^>]*)/>', m, re.S)
        self.assertTrue(act, "manifest has no .InputsActivity")
        for attr in ('android:exported="true"', 'android:launchMode="singleInstance"',
                     'android:excludeFromRecents="true"', 'android:screenOrientation="landscape"'):
            self.assertIn(attr, act.group(1), attr)
        al = re.search(r'<activity-alias android:name="\.InputsBar"([^>]*)>(.*?)</activity-alias>', m, re.S)
        self.assertTrue(al, "no .InputsBar alias")
        self.assertIn('android:targetActivity=".InputsActivity"', al.group(1))
        # Task 7: enabled, so the real callers (Launcher, SMC library, SmcService, VavaMenu) reach our bar
        self.assertNotIn('android:enabled', al.group(1))
        flt = re.search(r'<intent-filter android:priority="(-?\d+)">(.*?)</intent-filter>', al.group(2), re.S)
        self.assertTrue(flt, "no prioritised intent-filter")
        self.assertGreater(int(flt.group(1)), self.LIVETV_PRIORITY)
        self.assertIn('android:name="com.android.tv.action.VIEW_INPUTS"', flt.group(2))
        self.assertIn('android:name="android.intent.category.DEFAULT"', flt.group(2))
        self.assertNotIn("VIEW_INPUTS", act.group(0))
        hook = re.search(r'<activity-alias android:name="\.InputsHook"([^>]*)/>', m, re.S)
        self.assertTrue(hook, "no .InputsHook alias")
        self.assertIn('android:permission="android.permission.WRITE_SECURE_SETTINGS"', hook.group(1))
        self.assertIn('android:exported="true"', hook.group(1))
        self.assertIn('android.permission.REAL_GET_TASKS', m)
        self.assertIn('android.permission.REAL_GET_TASKS', read(os.path.join(APP, "etc", "privapp-permissions-prism.xml")))

    def test_switch_target(self):
        """The switch (Task 5): the only component named is LiveTV's TurnkeyUiMainActivity (or the files app for USB), the URI comes
        from buildChannelUriForPassthroughInput, after the write; one write path (the session), NEW_TASK, first press only."""
        path = os.path.join(SRC, "org", "prism", "projector", "InputsActivity.java")
        code, raw = code_of(path), self.raw_code(path)
        consts = dict(re.findall(r'static final String (\w+) = "([^"]+)"', raw))
        self.assertEqual(consts.get("TV_PKG"), "com.mediatek.wwtv.tvcenter")
        self.assertEqual(consts.get("TV_MAIN"), "com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity")
        self.assertEqual(consts.get("FILES_PKG"), "org.prism.projector")
        self.assertEqual(consts.get("FILES_MAIN"), "org.prism.projector.FilesActivity")
        calls = [tuple(a.strip() for a in c.split(",")) for c in re.findall(r"\bsetClassName\s*\(([^)]*)\)", raw)]
        self.assertEqual(sorted(calls), [("FILES_PKG", "FILES_MAIN"), ("TV_PKG", "TV_MAIN")])
        self.assertEqual(len(re.findall(r"\bComponentName\s*\(", raw)), 0, "no ComponentName built by hand")
        self.assertRegex(raw, r"new Intent\(Intent\.ACTION_VIEW,\s*TvContract\.buildChannelUriForPassthroughInput\(target\)\)"
                              r"\s*\.setClassName\(TV_PKG, TV_MAIN\)\.addFlags\(Intent\.FLAG_ACTIVITY_NEW_TASK\)")
        self.assertNotIn("ReadOnlyStore", raw)
        self.assertEqual(len(re.findall(r"\.put\(", raw)), 0, "all writes go through InputSwitchSession")
        self.assertRegex(raw, r"getRepeatCount\(\) == 0")
        self.assertRegex(raw, r"getRunningTasks\(3\)")
        self.assertRegex(raw, r"inputs switch n=")
        self.assertRegex(raw, r"inputs undo done ")

    def test_no_hint_text(self):
        """The bar shows tile names and nothing else: setText only with a variable, never a literal or a resource."""
        for n in ("InputsActivity.java", "InputsUi.java"):
            code = code_of(os.path.join(SRC, "org", "prism", "projector", n))
            for arg in re.findall(r"\bsetText\s*\(\s*([^)]*)\)", code):
                self.assertRegex(arg.strip(), r"^[a-z]\w*$", "%s: setText(%s) is not a tile name" % (n, arg))
            self.assertNotRegex(code, r"\bR\.string\b|\bgetString\s*\(|\bgetText\s*\(|\bToast\b|\bsetContentDescription\b", n)

    def test_prism_never_hpd(self):
        files = src_files() + [os.path.join(d, f) for d, _, fs in os.walk(os.path.join(APP, "core")) for f in fs
                               if f.endswith(".java")]
        for f in files:
            code = self.raw_code(f)
            for name in ("setHdmiHpdOnOff", "readReg", "writeReg"):
                self.assertNotRegex(code, r"\b%s\b" % name, "%s uses %s" % (os.path.relpath(f, APP), name))

    def test_vavamenu_no_auto_switch(self):
        """VAVA's SmcService MonitorService owns the HDMI auto-switch (general_auto_change_signal); VavaMenu has none."""
        vm = os.path.join(APP, "..", "VavaMenu")
        app = os.path.join(vm, "src", "org", "chroma", "vavamenu", "MenuApp.java")
        code, raw = code_of(app), self.raw_code(app)
        for name in ("HDMI_PLUGGED", "auto_hdmi", "PREF_AUTO"):
            self.assertNotIn(name, raw, name)
        self.assertNotRegex(code, r"\bopenInput\s*\(")
        self.assertNotIn("registerReceiver", code)
        self.assertIn("registerCallback", code, "the input cards stay")
        self.assertIn("showInput", code)
        act = self.raw_code(os.path.join(vm, "src", "org", "chroma", "vavamenu", "MenuActivity.java"))
        self.assertNotIn("auto_hdmi", act)
        for d in ("values", "values-fr"):
            self.assertNotIn("auto_hdmi", read(os.path.join(vm, "res", d, "strings.xml")))

    def test_projectivy_writes_last_channel(self):
        """Projectivy's switch writes general_last_channel through the same table (InputIds) before it starts the TV app."""
        pi = os.path.join(APP, "..", "ProjectivyInputs")
        raw = self.raw_code(os.path.join(pi, "src", "org", "chroma", "inputs", "MainActivity.java"))
        self.assertIn("general_last_channel", raw)
        self.assertIn("InputIds.number", raw)
        code = code_of(os.path.join(pi, "src", "org", "chroma", "inputs", "MainActivity.java"))
        put, start = code.find("putInt"), code.find("startActivity")
        self.assertTrue(0 <= put < start, "putInt must come before startActivity (code only, no comments)")
        self.assertRegex(code, r"=\s*Settings\.Global\.putInt\(", "the putInt result is kept and checked")
        self.assertRegex(raw, r"last channel write failed")
        self.assertNotIn("HDMIInputService", raw, "no second input table")
        self.assertNotIn("CompositeInputService", raw, "no second input table")
        self.assertIn("chroma-projector-core", read(os.path.join(pi, "Android.bp")))
        self.assertIn("WRITE_SECURE_SETTINGS", read(os.path.join(pi, "AndroidManifest.xml")))



FW_DIFF = os.path.join(ROOT, "tools", "aosp", "patches", "frameworks-base.diff")


def fw_added(path_part):
    """The added lines (without the leading +) of the frameworks-base.diff section of one file, joined."""
    text = read(FW_DIFF)
    sections = re.split(r"(?m)^diff --git ", text)
    sec = [x for x in sections if x.split("\n", 1)[0].find(path_part) >= 0]
    assert len(sec) == 1, path_part
    return "\n".join(l[1:] for l in sec[0].split("\n") if l.startswith("+") and not l.startswith("+++"))


def java_block(code, start):
    """The text from `start` to its matching closing brace."""
    i = code.index(start)
    depth, j = 0, code.index("{", i)
    while True:
        if code[j] == "{":
            depth += 1
        elif code[j] == "}":
            depth -= 1
            if depth == 0:
                return code[i:j + 1]
        j += 1


class PowerPatch(unittest.TestCase):
    """Power key and Prism's power op in the framework patch (power rewrite, Task 6, without the projector button)."""

    @classmethod
    def setUpClass(cls):
        cls.pwm = fw_added("policy/PhoneWindowManager.java")
        cls.pms = fw_added("power/PowerManagerService.java")
        cls.key = java_block(cls.pwm, "private void chromaPowerKey()")

    def test_menu_is_prism(self):
        key = self.key
        prism = key.index('.setClassName("org.prism.projector", "org.prism.projector.PowerMenuActivity")')
        vava = key.index('.setClassName("com.smc.gf.powermenu", "com.smc.gf.powermenu.MainActivity")')
        off = key.rindex('chromaPowerOff("power key, no power menu");')
        self.assertLess(prism, vava, "Prism's menu first, VAVA's only as the fallback")
        self.assertLess(vava, off, "the power-off only when neither menu starts")
        # the fallback runs only when Prism's start throws: a return right after Prism's start, then the catch
        between = key[prism:vava]
        self.assertRegex(between, r"UserHandle\.CURRENT\);\s+return;\s+\} catch \(RuntimeException e\)")
        self.assertRegex(key[vava:], r'\} catch \(RuntimeException e\) \{[^}]*chromaPowerOff\("power key, no power menu"\);')
        self.assertEqual(key.count("startActivityAsUser("), 2)

    def test_confirm_needs_menu_on_top(self):
        key = self.key
        # the one confirming chromaPowerOff() needs power_state != 0, the menu on top and > 800 ms since opening
        m = re.search(r"if \(chromaPowerState != 0 && chromaMenuOnTop\) \{\s+"
                      r"if \(SystemClock\.uptimeMillis\(\) - mChromaMenuOpenedAt > 800\) \{\s+"
                      r'Settings\.Global\.putInt\(mContext\.getContentResolver\(\), "power_state", 0\);\s+'
                      r'chromaPowerOff\("power key confirmed in the menu"\);\s+\}\s+return;\s+\}', key)
        self.assertIsNotNone(m, "confirm rule")
        self.assertEqual(key.count("chromaPowerOff("), 2, "confirm + nothing could start")
        # otherwise a stale power_state is reset to 0 and the menu opens
        rest = key[m.end():]
        self.assertRegex(rest, r'if \(chromaPowerState != 0\) \{[^}]*"power_state", 0\);\s+\}')
        self.assertLess(rest.index('"power_state", 0'), rest.index("org.prism.projector.PowerMenuActivity"))
        self.assertLess(rest.index("mChromaMenuOpenedAt = SystemClock.uptimeMillis();"),
                        rest.index("startActivityAsUser("))
        self.assertIn("final boolean chromaMenuOnTop = chromaPowerMenuOnTop();", key)
        top = java_block(self.pwm, "private boolean chromaPowerMenuOnTop()")
        self.assertIn("ActivityTaskManager.getInstance().getTasks(1)", top)
        self.assertIn("tasks.get(0).topActivity", top)
        self.assertRegex(top, r"catch \(RuntimeException e\) \{[^}]*return false;")
        self.assertRegex(self.pwm, r'CHROMA_PRISM_POWER_MENU = new ComponentName\(\s*'
                                   r'"org\.prism\.projector", "org\.prism\.projector\.PowerMenuActivity"\)')
        self.assertRegex(self.pwm, r'CHROMA_VAVA_POWER_MENU = new ComponentName\(\s*'
                                   r'"com\.smc\.gf\.powermenu", "com\.smc\.gf\.powermenu\.MainActivity"\)')

    def test_op_receiver_needs_power_op_permission(self):
        reg = re.findall(r"registerReceiver\(mChromaPowerOpReceiver,\s*"
                         r'new IntentFilter\("([^"]+)"\),\s*"([^"]+)", mHandler, Context\.RECEIVER_EXPORTED\)', self.pwm)
        self.assertEqual(reg, [("org.prism.projector.action.POWER", "org.prism.projector.permission.POWER_OP")])
        self.assertNotIn("permission.REBOOT", self.pwm)
        ready = self.pwm[self.pwm.index("mHandler.postDelayed(mChromaIrRun, 10000);"):].split("\n", 1)[1]
        self.assertTrue(ready.lstrip().startswith("// chroma: Prism's power op"), "registered in systemReady")
        self.assertLess(ready.index("registerReceiver(mChromaPowerOpReceiver"), 120)
        # the same names as the shipped sender and its signature permission
        calls = read(os.path.join(APP, "src", "org", "prism", "projector", "PowerCalls.java"))
        self.assertIn('ACTION = "org.prism.projector.action.POWER"', calls)
        self.assertIn('PERMISSION = "org.prism.projector.permission.POWER_OP"', calls)
        self.assertRegex(read(os.path.join(APP, "AndroidManifest.xml")),
                         r'<permission android:name="org\.prism\.projector\.permission\.POWER_OP"\s+'
                         r'android:protectionLevel="signature"\s*/>')

    def test_only_two_ops(self):
        rcv = java_block(self.pwm, "public void onReceive(Context context, Intent intent)")
        self.assertEqual(re.findall(r'"([^"]*)"\.equals\(op\)', rcv), ["off", "screen_off"])
        self.assertEqual(len(re.findall(r"\bop\b", re.sub(r'"[^"]*"', '""', rcv))), 5,
                         "declared, logged, compared twice, logged when ignored")
        self.assertIn('intent.getStringExtra("op")', rcv)
        self.assertRegex(rcv, r'Slog\.i\(TAG, "chroma: power op=" \+ op \+ " from claimed uid "\s+\+ intent\.getIntExtra\("uid", -1\)\);')
        self.assertRegex(rcv, r'"off"\.equals\(op\)\) \{\s+chromaPowerOff\("power op=off"\);\s+\} else if')
        self.assertRegex(rcv, r'\} else \{\s+Slog\.w\(TAG, "chroma: power op " \+ op \+ " ignored"\);\s+\}')
        for bad in ("sys.powerctl", "shutdown(", "reboot", "goToSleep"):
            self.assertNotIn(bad, rcv)

    def test_screen_off_sets_property_and_broadcast(self):
        rcv = java_block(self.pwm, "public void onReceive(Context context, Intent intent)")
        scr = rcv[rcv.index('"screen_off".equals(op)'):rcv.index("} else {")]
        b = scr.index('mContext.sendBroadcast(new Intent("com.smc.common.service.DISPLAY_ON_OFF")')
        self.assertIn('.putExtra("state", 1));', scr)
        p = scr.index('SystemProperties.set("com.smc.common.service.DISPLAY_ON_OFF", "1");')
        self.assertLess(b, p, "broadcast first, then the property")
        self.assertNotIn("chromaPowerOff", scr)

    def test_shutdown_and_reboot_service_names_unchanged(self):
        off = java_block(self.pwm, "private void chromaPowerOff(String why)")
        self.assertIn('"com.smc.android.projectorsettings.ShutDownService"', off)
        self.assertIn("}, 20000);", off)
        self.assertIn("mWindowManagerFuncs.shutdown(false);", off)
        self.assertIn("if (!mChromaPowerOffStarted.compareAndSet(false, true)) {", off)
        self.assertIn("java.util.concurrent.atomic.AtomicBoolean mChromaPowerOffStarted", self.pwm)
        self.assertNotRegex(self.pwm, r"mChromaPowerOffStarted\s*=\s*(true|false)")
        # the log says what triggered it (no "power key" text for the op)
        self.assertIn('Slog.i(TAG, "chroma: " + why + ", starting VAVA ShutDownService");', off)
        self.assertIn('"chroma: still on 20 s after " + why + ", shutting down"', off)
        self.assertEqual(len(re.findall(r"chromaPowerOff\(\)", self.pwm)), 0)
        self.assertIn('"com.smc.android.projectorsettings.RebootService"', self.pms)
        self.assertIn('SystemProperties.set("sys.powerctl", "shutdown,");', self.pms)

    def test_timeout_never_dozes_or_sleeps(self):
        """A user-activity timeout only starts the screensaver or keeps the screen on (fans: no plain sleep)."""
        sec = [x for x in re.split(r"(?m)^diff --git ", read(FW_DIFF)) if "power/PowerManagerService.java" in
               x.split("\n", 1)[0]][0]
        new = "\n".join(l[1:] for l in sec.split("\n") if l[:1] in (" ", "+") and not l.startswith("+++"))
        # nothing added calls a sleep or a doze
        for bad in ("sleepPowerGroupLocked(", "dozePowerGroupLocked(", "goToSleepInternal(", "napInternal("):
            self.assertNotIn(bad, self.pms)
        # bed time in updateWakefulnessLocked goes to chromaBedTimeLocked before Android's sleep/nap/doze choice
        self.assertRegex(new, r"if \(true\) \{\s+changed \|= chromaBedTimeLocked\(powerGroup, time\);\s+continue;\s+\}"
                              r"\s+if \(isAttentiveTimeoutExpired\(powerGroup, time\)\) \{")
        bed = java_block(self.pms, "private boolean chromaBedTimeLocked(")
        self.assertIn("mDreamsSupportedConfig && mDreamsEnabledSetting", bed)
        self.assertNotIn("mDreamsActivateOnSleepSetting", bed)        # whatever activate_on_sleep says
        self.assertIn("dreamPowerGroupLocked(powerGroup, time, Process.SYSTEM_UID", bed)
        self.assertRegex(bed, r"return userActivityNoUpdateLocked\(powerGroup, time,\s+"
                              r"PowerManager\.USER_ACTIVITY_EVENT_OTHER, 0, Process\.SYSTEM_UID\);\s+\}$")
        # a dream that ends or cannot start: screen back on (user activity, then wake), never doze/sleep
        m = re.search(r"// Dream has ended or will be stopped\.  Update the power state\.\s+if \(true\) \{(.*?)"
                      r"\} else if \(isItBedTimeYetLocked\(powerGroup\)\) \{", new, flags=re.S)
        self.assertIsNotNone(m)
        ended = m.group(1)
        self.assertLess(ended.index("userActivityNoUpdateLocked(powerGroup, now"), ended.index("wakePowerGroupLocked("))
        self.assertIn("PowerManager.WAKE_REASON_DREAM_FINISHED", ended)
        self.assertNotIn("Sleep", ended.replace("GO_TO_SLEEP", ""))
        # explicit sleep requests (binder goToSleep: VAVA RebootService) stay as they were
        self.assertIn("powering off through VAVA RebootService", self.pms)

    def test_diff_hunks_well_formed(self):
        """Every @@ header of frameworks-base.diff matches its counted lines (new start = old start + earlier deltas)."""
        head = re.compile(r"^@@ -(\d+),(\d+) \+(\d+),(\d+) @@")
        lines = read(FW_DIFF).split("\n")
        delta, hunks = 0, 0
        for i, l in enumerate(lines):
            if l.startswith("diff --git"):
                delta = 0
            m = head.match(l)
            if not m:
                continue
            o = n = 0
            for x in lines[i + 1:]:
                if x.startswith(("@@", "diff --git")) or x == "":
                    break
                o += x[0] in " -"
                n += x[0] in " +"
            self.assertEqual((int(m[2]), int(m[3]), int(m[4])), (o, int(m[1]) + delta, n), "line %d" % (i + 1))
            delta += n - o
            hunks += 1
        self.assertGreater(hunks, 20)

    def test_wake_key_is_consumed(self):
        """Round 2, Important 1: the key that turns the picture back on after Turn Off Screen does nothing else, for
        every key (POWER and OK included): its down returns 0 before the key switch, its repeats and up too."""
        pwm = self.pwm
        start = pwm.index('if ("1".equals(SystemProperties.get("com.smc.common.service.DISPLAY_ON_OFF"))) {')
        wake = java_block(pwm[start:], 'if ("1".equals(SystemProperties.get("com.smc.common.service.DISPLAY_ON_OFF")))')
        self.assertLess(wake.index('.putExtra("state", 0));'), wake.index('SystemProperties.set('))
        self.assertIn("mChromaWakeKey = down ? keyCode : KeyEvent.KEYCODE_UNKNOWN;", wake)
        self.assertTrue(wake.rstrip("}").rstrip().endswith("return 0;"), "the waking key is consumed")
        after = pwm[start + len(wake):]
        follow = java_block(after, "if (mChromaWakeKey != KeyEvent.KEYCODE_UNKNOWN && keyCode == mChromaWakeKey)")
        self.assertRegex(follow, r"if \(!down\) \{\s+mChromaWakeKey = KeyEvent\.KEYCODE_UNKNOWN;\s+\}\s+return 0;")
        self.assertLess(after.index(follow), after.index("// Eye protection warning"), "right after the wake block")
        # both sit in the hunk at "// Handle special keys.", before the key switch (POWER, OK cases)
        diff = read(FW_DIFF)
        hunk = diff[diff.index(" // Handle special keys.\n"):diff.index(" switch (keyCode) {\n")]
        self.assertIn("picture back on by key", hunk)
        self.assertIn("keyCode == mChromaWakeKey", hunk)
        self.assertNotIn("keyCode ==", wake, "no key is let through")
        self.assertIn("private int mChromaWakeKey = KeyEvent.KEYCODE_UNKNOWN;", pwm)
        self.assertEqual(len(re.findall(r"mChromaWakeKey = ", pwm)), 4)    # field, wake, cleared on the up, CEC warning's key
        check = read(os.path.join(ROOT, "tools", "projector-check.sh"))
        self.assertIn("picture back on by key", pwm)
        for k in ("KEYCODE_POWER", "KEYCODE_DPAD_CENTER"):
            self.assertRegex(check, r"pw_screen_wake_case %s " % k)

    def test_projector_button_unchanged(self):
        """The projector button's forced reboot / device-name match waits for the user (A2): not in the patch yet."""
        for bad in ("chromaIsProjectorButton", "mChromaForceReboot", "getInputDevice", '"reboot"'):
            self.assertNotIn(bad, self.pwm)
        self.assertRegex(self.pwm, r"if \(interactiveAndOn\) \{\s+if \(!down && !canceled\) \{\s+"
                                   r"chromaPowerKey\(\);\s+\}\s+break;\s+\}")

class CoolingLightDim(unittest.TestCase):
    """User 2026-12-19: during the cool-down the light goes to VAVA's level 5 through the light screen's own slider
    request (HardwareGuard.setLight(MODEL_CUSTOM, 5): one LightPresets row, never a current value), only when above
    5; the user's light is given back through the light screen's own mode request, exactly once (a saved marker),
    and at the next start when a restart or a crash came first (TimerBootReceiver)."""

    def test_dim_and_restore_only_through_set_light(self):
        g = guard_code()
        dim = method_body(g, "private void dimLight(")
        self.assertRegex(dim, r"setLight\(LightDim\.DIM_MODEL, LightDim\.LEVEL\)")
        self.assertIn("LightDim.needed(", dim)
        # the original is saved before the command (a crash mid-cooling still finds it)
        self.assertLess(dim.index("LightDim.KEY_SAVED"), dim.index("setLight("))
        restore = method_body(g, "private boolean restoreLight(")
        self.assertRegex(restore, r"setLight\(r\.model, LightPlan\.STORED\)")
        self.assertIn("LightDim.plan(", restore)
        self.assertNotRegex(dim + restore, re.compile(r"setGeneralStrCmd|setFanSpeed|powerOff|factory", re.I))
        # the marker goes only after the command was sent: never left at 5 without a retry
        self.assertLess(restore.index(".sent"), restore.rindex("LightDim.KEY_SAVED"))

    def test_light_dim_core_is_vavas_slider(self):
        core = core_source("LightDim.java")
        self.assertIn("LEVEL = 5;", core)
        self.assertIn("DIM_MODEL = LightPresets.MODEL_CUSTOM;", core)
        self.assertNotRegex(code_of(os.path.join(CORE, "LightDim.java")), r"AT\+|SetCurrent")

    def test_boot_restores_a_pending_dim(self):
        boot = code_of(next(f for f in src_files() if os.path.basename(f) == "TimerBootReceiver.java"))
        self.assertRegex(boot, r"HardwareGuard\.get\(c\)\.restorePendingLight\(\)")


if __name__ == "__main__":
    unittest.main()
