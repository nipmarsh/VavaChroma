#!/usr/bin/env python3
"""Which platform classes/methods/fields do the VAVA/MediaTek apps reference that Android 13 does not have?

apicheck.py A13_FRAMEWORK_DIR A9_FRAMEWORK_DIR EXTRA_LIB_DIRS... -- APK...
Reads dex tables only (no code). A reference is reported when its class is not defined in the app
itself and (a) the class is absent from Android 13 or (b) the member is not found on the class or
its super classes/interfaces in Android 13. "A9" marks whether Android 9's framework had it.
"""
import struct, sys, zipfile, os, re, glob, collections


def uleb(b, p):
    r = s = 0
    while True:
        c = b[p]; p += 1
        r |= (c & 0x7F) << s
        if c < 0x80:
            return r, p
        s += 7


class Dex:
    def __init__(self, b):
        self.b = b
        (self.ss, self.so, self.ts, self.to, self.ps, self.po, self.fs, self.fo, self.ms, self.mo, self.cs,
         self.co) = struct.unpack_from("<12I", b, 0x38)
        self._s = {}

    def s(self, i):
        v = self._s.get(i)
        if v is None:
            off = struct.unpack_from("<I", self.b, self.so + 4 * i)[0]
            _, p = uleb(self.b, off)
            e = self.b.index(b"\0", p)
            v = self._s[i] = self.b[p:e].decode("utf-8", "replace")
        return v

    def t(self, i):
        return self.s(struct.unpack_from("<I", self.b, self.to + 4 * i)[0])

    def tl(self, off):
        if not off:
            return []
        n = struct.unpack_from("<I", self.b, off)[0]
        return [self.t(x) for x in struct.unpack_from("<%dH" % n, self.b, off + 4)]

    def proto(self, i):
        sh, ret, par = struct.unpack_from("<III", self.b, self.po + 12 * i)
        return "(" + "".join(self.tl(par)) + ")" + self.t(ret)

    def method(self, i):
        c, p, n = struct.unpack_from("<HHI", self.b, self.mo + 8 * i)
        return self.t(c), self.s(n), self.proto(p)

    def field(self, i):
        c, t, n = struct.unpack_from("<HHI", self.b, self.fo + 8 * i)
        return self.t(c), self.s(n), self.t(t)

    def classes(self):
        for k in range(self.cs):
            ci, acc, sup, ifo, src, ann, cdo, sv = struct.unpack_from("<8I", self.b, self.co + 32 * k)
            name = self.t(ci)
            supn = self.t(sup) if sup != 0xFFFFFFFF else None
            meths, flds = set(), set()
            if cdo:
                p = cdo
                sf, p = uleb(self.b, p); inf, p = uleb(self.b, p); dm, p = uleb(self.b, p); vm, p = uleb(self.b, p)
                for cnt in (sf, inf):
                    idx = 0
                    for _ in range(cnt):
                        d, p = uleb(self.b, p); idx += d; _, p = uleb(self.b, p)
                        f = self.field(idx); flds.add((f[1], f[2]))
                for cnt in (dm, vm):
                    idx = 0
                    for _ in range(cnt):
                        d, p = uleb(self.b, p); idx += d; _, p = uleb(self.b, p); _, p = uleb(self.b, p)
                        m = self.method(idx); meths.add((m[1], m[2]))
            yield name, supn, self.tl(ifo), meths, flds


def dexes(path):
    out = []
    try:
        if zipfile.is_zipfile(path):
            z = zipfile.ZipFile(path)
            for n in z.namelist():
                if re.fullmatch(r"classes\d*\.dex", n):
                    out.append(z.read(n))
            if out:
                return out
    except Exception:
        pass
    b = open(path, "rb").read()
    for m in re.finditer(rb"dex\n03\d\0", b):       # dex files embedded in a .vdex
        size = struct.unpack_from("<I", b, m.start() + 0x20)[0]
        if 0x70 <= size <= len(b) - m.start():
            out.append(b[m.start():m.start() + size])
    return out


def load(paths):
    cl = {}
    for p in paths:
        for d in dexes(p):
            try:
                for name, sup, ifs, me, fl in Dex(d).classes():
                    cl.setdefault(name, (sup, ifs, me, fl))
            except Exception as e:
                print("skip", p, e, file=sys.stderr)
    return cl


def find(cl, c, key, kind, seen=None):
    """True/False, or None when the hierarchy leaves the known classes."""
    seen = seen or set()
    if c in seen:
        return False
    seen.add(c)
    if c not in cl:
        return None
    sup, ifs, me, fl = cl[c]
    if key in (me if kind == "m" else fl):
        return True
    unknown = False
    for x in ([sup] if sup else []) + list(ifs):
        r = find(cl, x, key, kind, seen)
        if r:
            return True
        if r is None:
            unknown = True
    return None if unknown else False


def files(d):
    return [f for f in glob.glob(os.path.join(d, "**", "*"), recursive=True)
            if os.path.isfile(f) and f.rsplit(".", 1)[-1] in ("jar", "apk", "vdex", "dex")]


args = sys.argv[1:]
k = args.index("--")
a13 = load(files(args[0])); a9 = load(files(args[1]))
extra = load([f for d in args[2:k] for f in files(d)])
print("# classes: A13 %d, A9 %d, extra libs %d" % (len(a13), len(a9), len(extra)), file=sys.stderr)
PLAT = re.compile(r"L(android|com/android|java|javax|dalvik|libcore|org/apache/http|org/json|org/xml|org/w3c|com/mediatek|com/mstar|com/smc|vendor|com/google/android/collect|sun)/")
for apk in args[k + 1:]:
    ds = dexes(apk)
    own = {}
    for d in ds:
        for name, sup, ifs, me, fl in Dex(d).classes():
            own[name] = (sup, ifs, me, fl)
    world = dict(a13); world.update(extra); world.update(own)
    miss = collections.OrderedDict()
    for d in ds:
        x = Dex(d)
        refs = [("m",) + x.method(i) for i in range(x.ms)] + [("f",) + x.field(i) for i in range(x.fs)]
        for kind, c, n, sig in refs:
            if c.startswith("["):
                continue
            if c in own or c in extra:
                # own class that inherits a platform member: resolve through the hierarchy
                r = find(world, c, (n, sig), kind)
                if r is False and kind == "m" and not n.startswith("<"):
                    # only report when a platform super class used to have it
                    w9 = dict(a9); w9.update(extra); w9.update(own)
                    if find(w9, c, (n, sig), kind):
                        miss[(c, kind, n, sig)] = "inherited member gone (A9 had it)"
                continue
            if not PLAT.match(c):
                continue
            if c not in a13:
                miss[(c, "c", "", "")] = "class missing" + (" (in A9 framework)" if c in a9 else " (not in A9 framework either)")
                continue
            r = find(a13, c, (n, sig), kind)
            if r is False:
                had = find(a9, c, (n, sig), kind)
                miss[(c, kind, n, sig)] = "member missing" + (" (A9 had it)" if had else " (A9: no)" if had is False else "")
    print("== %s: %d" % (os.path.basename(apk), len(miss)))
    for (c, kind, n, sig), why in miss.items():
        print("   %s %s%s%s%s" % (why, c[1:-1].replace("/", "."), "." if n else "", n, (" " + sig) if kind == "m" else ""))
