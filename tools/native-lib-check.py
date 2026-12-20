#!/usr/bin/env python3
"""Static native-library check for the Android 13 system image (32-bit ARM userspace).

For every APK in the image it lists the native libraries the app can load:
  - System.loadLibrary / Runtime.loadLibrary / System.load names found in its dex (dexdump -d),
  - .so files bundled in the APK (lib/armeabi-v7a, else lib/armeabi),
  - .so files extracted next to it (<app dir>/lib/arm).
Each one and its whole DT_NEEDED chain is resolved against the image's own libraries (/system/lib, system_ext,
product, the flattened APEXes) and a copy of the projector's /vendor/lib, /vendor/lib/hw, /odm/lib. Then every
undefined (non-weak) dynamic symbol of every library in the chain must be defined somewhere in that chain (or in
app_process32), as the Android linker requires.

Result per app: OK / MISSING LIB / MISSING SYMBOL (plus NOT LOADABLE for an APK-only library that is compressed
or not page-aligned: Android does not extract native libraries of apps that live on /system).
Exit code: 0 when every failure is on the expected list (tools/native-lib-expected.txt), 1 otherwise, 2 on a usage
or tool error.

Usage:
  tools/native-lib-check.py SYSTEM_IMG --vendor-dir DIR      # DIR from tools/native-lib-pull.sh
  tools/native-lib-check.py SYSTEM_IMG --vendor-img VENDOR_IMG   # a saved vendor partition image (read-only)
  tools/native-lib-check.py SYSTEM_IMG --system-only         # no vendor copy: /system alone
Options: --expected FILE, --app NAME (repeatable), --all (also list apps without native code), --work DIR (keep the
extracted files there), --debugfs PATH, --dexdump PATH, --demangle, --system-dir DIR (an unpacked system tree
instead of an image).

The image is read with debugfs (no mount, no sudo). Nothing is written to the image or to the device. Key and factory
partitions/folders (keybin, tvcertificate, factory) are never read.
"""
import argparse
import collections
import concurrent.futures
import glob
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_EXPECTED = os.path.join(HERE, "native-lib-expected.txt")
DEBUGFS_CANDIDATES = ["/opt/homebrew/opt/e2fsprogs/sbin/debugfs", "/usr/local/opt/e2fsprogs/sbin/debugfs",
                      "/sbin/debugfs", "/usr/sbin/debugfs"]
APP_ROOTS = ["/system/app", "/system/priv-app", "/system/product/app", "/system/product/priv-app",
             "/system/system_ext/app", "/system/system_ext/priv-app"]
SYSTEM_LIB_DIRS = ["/system/lib", "/system/system_ext/lib", "/system/product/lib"]
APEX_ROOTS = ["/system/apex", "/system/system_ext/apex"]
VENDOR_LIB_DIRS = ["/vendor/lib", "/odm/lib", "/vendor/lib/hw"]
APP_PROCESS = "/system/bin/app_process32"
ABIS = ["armeabi-v7a", "armeabi"]       # 32-bit device: the package manager picks the first one the APK has
PAGE = 4096
FORBIDDEN_PART = re.compile(r"^(keybin.*|tvcertificate.*|factory(_[ab])?(\.img)?)$", re.I)
LIBNAME_OK = re.compile(r"^[A-Za-z0-9_+.\-]+$")
SEVERITY = {"OK": 0, "NOT LOADABLE": 1, "MISSING SYMBOL": 2, "MISSING LIB": 3}


class ToolError(Exception):
    pass


def forbidden(path):
    return any(FORBIDDEN_PART.match(p) for p in path.split("/") if p)


# ---------------------------------------------------------------------------------------------------------------
# Progress bar: one line, redrawn in place, fits the terminal width (re-read at every redraw).
class Progress:
    def __init__(self, stream=None, enabled=None):
        self.stream = stream or sys.stderr
        self.enabled = self.stream.isatty() if enabled is None else enabled
        self.last = 0.0
        self.shown = False

    @staticmethod
    def _mb(n):
        return "{:,.0f} MB".format(n / 1e6) if n >= 1e7 else "{:,.1f} MB".format(n / 1e6)

    def line(self, done, total, label="", nbytes=None, cols=None):
        cols = cols or shutil.get_terminal_size((80, 24)).columns
        pct = 100 if not total else min(100, done * 100 // total)
        amount = "{:,} / {:,}".format(done, total)
        if nbytes:
            amount += "  " + self._mb(nbytes[0]) + " / " + self._mb(nbytes[1])
        tail = " {:3d}%  {}".format(pct, amount)
        if label:
            tail += "  " + label
        width = max(10, min(40, cols - len(tail) - 3))
        fill = width * pct // 100
        return ("[" + "#" * fill + "." * (width - fill) + "]" + tail)[:max(1, cols - 1)]

    def update(self, done, total, label="", nbytes=None):
        if not self.enabled:
            return
        now = time.monotonic()
        if done < total and now - self.last < 0.1:
            return
        self.last = now
        self.stream.write("\r\033[K" + self.line(done, total, label, nbytes))
        self.stream.flush()
        self.shown = True

    def clear(self):
        if self.enabled and self.shown:
            self.stream.write("\r\033[K")
            self.stream.flush()
            self.shown = False


# ---------------------------------------------------------------------------------------------------------------
# Minimal ELF reader (32 and 64 bit, little/big endian): DT_NEEDED, DT_SONAME, dynamic symbols.
class ElfInfo:
    def __init__(self):
        self.machine = 0
        self.bits = 32
        self.soname = ""
        self.needed = []
        self.defined = set()
        self.undefined = set()        # strong undefined only; weak undefined may stay unresolved
        self.ok = False
        self.error = ""


def parse_elf(data):
    info = ElfInfo()
    if len(data) < 52 or data[:4] != b"\x7fELF":
        info.error = "not an ELF file"
        return info
    cls, enc = data[4], data[5]
    if cls not in (1, 2) or enc not in (1, 2):
        info.error = "bad ELF class/encoding"
        return info
    e = "<" if enc == 1 else ">"
    info.bits = 32 if cls == 1 else 64
    try:
        if cls == 1:
            (_t, machine, _v, _entry, phoff, shoff, _fl, _eh, phentsize, phnum, shentsize, shnum,
             _shstrndx) = struct.unpack_from(e + "HHIIIIIHHHHHH", data, 16)
        else:
            (_t, machine, _v, _entry, phoff, shoff, _fl, _eh, phentsize, phnum, shentsize, shnum,
             _shstrndx) = struct.unpack_from(e + "HHIQQQIHHHHHH", data, 16)
        info.machine = machine
        sections = []
        if shoff and shnum:
            for i in range(shnum):
                o = shoff + i * shentsize
                if cls == 1:
                    (_n, stype, _f, addr, off, size, link, _i, _a, entsize) = struct.unpack_from(e + "IIIIIIIIII", data, o)
                else:
                    (_n, stype, _f, addr, off, size, link, _i, _a, entsize) = struct.unpack_from(e + "IIQQQQIIQQ", data, o)
                sections.append((stype, off, size, link, entsize, addr))
        dynsym = [s for s in sections if s[0] == 11]
        dynamic = [s for s in sections if s[0] == 6]
        if dynsym and dynamic:
            _read_from_sections(data, e, cls, sections, dynsym[0], dynamic[0], info)
        else:
            _read_from_segments(data, e, cls, phoff, phentsize, phnum, info)
        info.ok = True
    except (struct.error, IndexError, ValueError) as ex:
        info.error = "truncated or malformed ELF ({})".format(ex)
    return info


def _cstr(data, off):
    end = data.index(b"\0", off)
    return data[off:end].decode("utf-8", "replace")


def _symbols(data, e, cls, symoff, count, stroff, info):
    size = 16 if cls == 1 else 24
    for i in range(1, count):
        o = symoff + i * size
        if cls == 1:
            name, _val, _sz, stinfo, _other, shndx = struct.unpack_from(e + "IIIBBH", data, o)
        else:
            name, stinfo, _other, shndx, _val, _sz = struct.unpack_from(e + "IBBHQQ", data, o)
        bind, typ = stinfo >> 4, stinfo & 0xF
        if not name or bind == 0 or typ in (3, 4):          # local, section, file
            continue
        n = _cstr(data, stroff + name)
        if shndx == 0:
            if bind != 2:                                    # weak undefined is allowed to stay unresolved
                info.undefined.add(n)
        else:
            info.defined.add(n)


def _dyn_entries(data, e, cls, off, size):
    esz = 8 if cls == 1 else 16
    fmt = e + ("iI" if cls == 1 else "qQ")
    for i in range(size // esz):
        tag, val = struct.unpack_from(fmt, data, off + i * esz)
        if tag == 0:
            break
        yield tag, val


def _read_from_sections(data, e, cls, sections, dynsym, dynamic, info):
    dynstr_off = sections[dynamic[3]][1]
    for tag, val in _dyn_entries(data, e, cls, dynamic[1], dynamic[2]):
        if tag == 1:
            info.needed.append(_cstr(data, dynstr_off + val))
        elif tag == 14:
            info.soname = _cstr(data, dynstr_off + val)
    symstr_off = sections[dynsym[3]][1]
    entsize = dynsym[4] or (16 if cls == 1 else 24)
    _symbols(data, e, cls, dynsym[1], dynsym[2] // entsize, symstr_off, info)


def _read_from_segments(data, e, cls, phoff, phentsize, phnum, info):
    loads, dyn = [], None
    for i in range(phnum):
        o = phoff + i * phentsize
        if cls == 1:
            ptype, off, vaddr, _pa, filesz, _m, _f, _al = struct.unpack_from(e + "IIIIIIII", data, o)
        else:
            ptype, _f, off, vaddr, _pa, filesz, _m, _al = struct.unpack_from(e + "IIQQQQQQ", data, o)
        if ptype == 1:
            loads.append((vaddr, off, filesz))
        elif ptype == 2:
            dyn = (off, filesz)
    if not dyn:
        return                                           # static executable or no dynamic section

    def v2o(v):
        for va, off, sz in loads:
            if va <= v < va + sz:
                return off + (v - va)
        raise ValueError("address 0x%x not in a PT_LOAD" % v)

    ents = list(_dyn_entries(data, e, cls, dyn[0], dyn[1]))
    tags = {}
    for tag, val in ents:
        tags.setdefault(tag, val)
    stroff = v2o(tags[5])
    for tag, val in ents:
        if tag == 1:
            info.needed.append(_cstr(data, stroff + val))
        elif tag == 14:
            info.soname = _cstr(data, stroff + val)
    if 6 not in tags:
        return
    symoff = v2o(tags[6])
    if 4 in tags:                                        # DT_HASH: nchain = number of symbols
        count = struct.unpack_from(e + "I", data, v2o(tags[4]) + 4)[0]
    elif 0x6ffffef5 in tags:                             # DT_GNU_HASH: walk the chains
        h = v2o(tags[0x6ffffef5])
        nbuckets, symndx, maskwords, _shift = struct.unpack_from(e + "IIII", data, h)
        word = 4 if cls == 1 else 8
        buckets = h + 16 + maskwords * word
        chains = buckets + nbuckets * 4
        last = max(struct.unpack_from(e + "%dI" % nbuckets, data, buckets) or (0,))
        if last < symndx:
            count = symndx
        else:
            while not struct.unpack_from(e + "I", data, chains + (last - symndx) * 4)[0] & 1:
                last += 1
            count = last + 1
    else:
        raise ValueError("no DT_HASH/DT_GNU_HASH to size .dynsym")
    _symbols(data, e, cls, symoff, count, stroff, info)


# ---------------------------------------------------------------------------------------------------------------
# File sources: a debugfs-read ext4 image, or a folder on this computer.
class Entry(collections.namedtuple("Entry", "name kind size")):
    """kind: 'd' directory, 'l' symlink, 'f' file."""


def _kind(mode):
    t = mode & 0o170000
    return "d" if t == 0o040000 else "l" if t == 0o120000 else "f"


def parse_ls_p(text):
    """Parse `debugfs ls -p` lines: /inode/mode/uid/gid/name/size/"""
    out = {}
    for ln in text.splitlines():
        m = re.match(r"^/(\d+)/([0-7]+)/\d+/\d+/(.*)/(\d*)/$", ln)
        if not m:
            continue
        name = m.group(3)
        if name in (".", ".."):
            continue
        out[name] = Entry(name, _kind(int(m.group(2), 8)), int(m.group(4) or 0))
    return out


def split_debugfs_blocks(text):
    """`debugfs -f cmds` echoes every command as 'debugfs: CMD'. Returns [(cmd, output)] in order."""
    blocks, cur, buf = [], None, []
    for ln in text.splitlines():
        if ln.startswith("debugfs: "):
            if cur is not None:
                blocks.append((cur, "\n".join(buf)))
            cur, buf = ln[len("debugfs: "):], []
        elif cur is not None:
            buf.append(ln)
    if cur is not None:
        blocks.append((cur, "\n".join(buf)))
    return blocks


def _q(path):
    if '"' in path or "\n" in path:
        raise ToolError("unsupported character in path: %r" % path)
    return '"' + path + '"'


class DebugfsSource:
    def __init__(self, image, debugfs, work, label):
        self.image, self.debugfs, self.work, self.label = image, debugfs, work, label
        self.dirs = {}
        self.links = {}

    def _run(self, cmds):
        fd, cf = tempfile.mkstemp(prefix="dbgfs-", suffix=".txt", dir=self.work)
        with os.fdopen(fd, "w") as f:
            f.write("\n".join(cmds) + "\n")
        try:
            p = subprocess.run([self.debugfs, "-f", cf, self.image], stdout=subprocess.PIPE,
                               stderr=subprocess.DEVNULL, timeout=3600)
        finally:
            os.unlink(cf)
        return split_debugfs_blocks(p.stdout.decode("utf-8", "replace"))

    def listdirs(self, paths):
        todo = [p for p in dict.fromkeys(paths) if p not in self.dirs and not forbidden(p)]
        for i in range(0, len(todo), 400):
            chunk = todo[i:i + 400]
            res = dict(self._run(["ls -p " + _q(p) for p in chunk]))
            for p in chunk:
                out = res.get("ls -p " + _q(p), "")
                self.dirs[p] = parse_ls_p(out) if re.search(r"^/\d+/", out, re.M) else None
        return {p: self.dirs.get(p) for p in paths}

    def listdir(self, path):
        return self.listdirs([path])[path]

    def readlinks(self, paths):
        todo = [p for p in dict.fromkeys(paths) if p not in self.links]
        if todo:
            res = dict(self._run(["stat " + _q(p) for p in todo]))
            slow = []
            for p in todo:
                m = re.search(r'Fast link dest: "(.*)"', res.get("stat " + _q(p), ""))
                if m:
                    self.links[p] = m.group(1)
                else:
                    slow.append(p)
            if slow:                                     # long targets live in a data block: cat the inode
                res = dict(self._run(["cat " + _q(p) for p in slow]))
                for p in slow:
                    self.links[p] = res.get("cat " + _q(p), "").strip("\0\n") or None
        return {p: self.links.get(p) for p in paths}

    def readlink(self, path):
        return self.readlinks([path])[path]

    def fetch(self, paths, dest_root):
        """Dump files (no symlinks) to dest_root + path. Returns {path: host path or None}."""
        out, cmds = {}, []
        for p in dict.fromkeys(paths):
            if forbidden(p):
                raise ToolError("refusing to read %s" % p)
            hp = os.path.join(dest_root, p.lstrip("/"))
            out[p] = hp
            if not os.path.exists(hp):
                os.makedirs(os.path.dirname(hp), exist_ok=True)
                cmds.append("dump " + _q(p) + " " + _q(hp))
        for i in range(0, len(cmds), 400):
            self._run(cmds[i:i + 400])
        return {p: (hp if os.path.isfile(hp) else None) for p, hp in out.items()}


class DirSource:
    def __init__(self, root, label):
        self.root, self.label = root, label

    def _host(self, path):
        return os.path.join(self.root, path.lstrip("/"))

    def listdir(self, path):
        if forbidden(path):
            return None
        h = self._host(path)
        if not os.path.isdir(h) or os.path.islink(h):
            return None
        out = {}
        for n in os.listdir(h):
            fp = os.path.join(h, n)
            kind = "l" if os.path.islink(fp) else "d" if os.path.isdir(fp) else "f"
            out[n] = Entry(n, kind, os.lstat(fp).st_size)
        return out

    def listdirs(self, paths):
        return {p: self.listdir(p) for p in paths}

    def readlink(self, path):
        h = self._host(path)
        return os.readlink(h) if os.path.islink(h) else None

    def readlinks(self, paths):
        return {p: self.readlink(p) for p in paths}

    def fetch(self, paths, dest_root):
        out = {}
        for p in paths:
            if forbidden(p):
                raise ToolError("refusing to read %s" % p)
            h = self._host(p)
            out[p] = h if os.path.isfile(h) and not os.path.islink(h) else None
        return out


# ---------------------------------------------------------------------------------------------------------------
# The projector's file tree as Android sees it: /system from the image, /vendor and /odm from the vendor copy,
# /apex/NAME from the flattened APEX folders of the image.
class Device:
    def __init__(self, system, vendor=None, odm=None, work=None):
        self.system, self.vendor, self.odm = system, vendor, odm
        self.work = work
        self.apex = {}
        for root in APEX_ROOTS:
            for name, ent in (system.listdir(root) or {}).items():
                if ent.kind == "d":
                    self.apex.setdefault(name, root + "/" + name)

    def mount(self, path):
        """(source, path inside source) for a device path with no symlinks to follow, or (None, None)."""
        if path == "/vendor" or path.startswith("/vendor/"):
            return (self.vendor, path[len("/vendor"):] or "/") if self.vendor else (None, None)
        if (path == "/odm" or path.startswith("/odm/")) and self.odm:
            return self.odm, path[len("/odm"):] or "/"
        if path.startswith("/apex/"):
            parts = path.split("/", 3)
            base = self.apex.get(parts[2])
            if not base:
                return None, None
            return self.system, base + ("/" + parts[3] if len(parts) > 3 else "")
        if path == "/system/vendor" or path.startswith("/system/vendor/"):
            return self.mount(path[len("/system"):])
        return self.system, path

    def resolve(self, path, depth=0):
        """Follow symlinks component by component. Returns (source, inner path, Entry) or None."""
        if depth > 16:
            return None
        parts = [p for p in path.split("/") if p]
        cur = ""
        for i, part in enumerate(parts):
            nxt = cur + "/" + part
            if nxt == "/apex" and i + 1 < len(parts):        # /apex/NAME is served from the image's APEX folders
                cur = nxt
                continue
            if self.is_mount_root(nxt):                  # crossing into /vendor, /odm (own copy) or /apex/NAME
                src, inner = self.mount(nxt)
                if src is None or src.listdir(inner) is None:
                    return None
                cur = nxt
                continue
            src, inner = self.mount(cur or "/")
            if src is None:
                return None
            listing = src.listdir(inner)
            if not listing or part not in listing:
                return None
            ent = listing[part]
            if ent.kind == "l":
                target = src.readlink(inner.rstrip("/") + "/" + part)
                if not target:
                    return None
                if not target.startswith("/"):
                    target = os.path.normpath((cur or "/") + "/" + target)
                rest = "/".join(parts[i + 1:])
                return self.resolve(target + ("/" + rest if rest else ""), depth + 1)
            cur = nxt
        src, inner = self.mount(cur or "/")
        if src is None:
            return None
        if not parts or self.is_mount_root(cur) or inner == "/":
            return src, inner, Entry(os.path.basename(cur) or "/", "d", 0)
        parent = src.listdir(os.path.dirname(inner) or "/") or {}
        return src, inner, parent.get(os.path.basename(inner))

    def is_mount_root(self, path):
        if path == "/vendor":
            return True
        if path == "/odm":
            return self.odm is not None
        return bool(re.match(r"^/apex/[^/]+$", path))

    def listdir(self, path):
        r = self.resolve(path)
        if not r or not r[2] or r[2].kind != "d":
            return None
        return r[0].listdir(r[1])

    def fetch(self, paths):
        """Device paths -> host files. Symlinks are followed. Missing -> None."""
        groups, where = collections.defaultdict(list), {}
        for p in paths:
            r = self.resolve(p)
            if not r or not r[2] or r[2].kind != "f":
                where[p] = None
                continue
            groups[id(r[0])].append((p, r[0], r[1]))
        for items in groups.values():
            src = items[0][1]
            got = src.fetch([i for _p, _s, i in items], os.path.join(self.work, "fs-" + src.label))
            for p, _s, inner in items:
                where[p] = got.get(inner)
        return where


# ---------------------------------------------------------------------------------------------------------------
# Dex scan: library names passed to loadLibrary/load, from `dexdump -d` text.
INSN = re.compile(r"\|[0-9a-f]{4,}: (\S+)\s*(.*)$")
CONST_STRING = re.compile(r'^(v\d+), "(.*)" // string@')
INVOKE = re.compile(r"^\{([^}]*)\}, (L[^;]+;)\.([^:]+):\(([^)]*)\)")
METHOD_START = re.compile(r"\|\[[0-9a-f]+\] ")
NO_WRITE = ("if-", "return", "throw", "monitor-", "check-cast", "aput", "iput", "sput", "fill-array-data",
            "packed-switch", "sparse-switch", "goto", "nop", "invoke-", "filled-new-array")


def _regs(text):
    text = text.strip()
    m = re.match(r"^v(\d+) \.\. v(\d+)$", text)
    if m:
        return ["v%d" % i for i in range(int(m.group(1)), int(m.group(2)) + 1)]
    return [r.strip() for r in text.split(",") if r.strip()]


def _param_slots(desc):
    """Register slot of each parameter type in a descriptor's parameter list."""
    out, i, slot = [], 0, 0
    while i < len(desc):
        j = i
        while desc[j] == "[":
            j += 1
        if desc[j] == "L":
            j = desc.index(";", j)
        t = desc[i:j + 1]
        out.append((t, slot))
        slot += 2 if t in ("J", "D") else 1
        i = j + 1
    return out


def _method_calls(lines):
    regs, found = {}, []
    for ln in lines:
        m = INSN.search(ln)
        if not m:
            continue
        op, rest = m.group(1), m.group(2)
        if op.startswith("const-string"):
            c = CONST_STRING.match(rest)
            if c:
                regs[c.group(1)] = c.group(2)
            continue
        if op.startswith("invoke-"):
            c = INVOKE.match(rest)
            if not c:
                continue
            cls, name, desc = c.group(2), c.group(3), c.group(4)
            system = cls in ("Ljava/lang/System;", "Ljava/lang/Runtime;")
            if name == "loadLibrary" or (system and name == "load"):
                rs = _regs(c.group(1))
                base = 0 if op.startswith("invoke-static") else 1
                arg = None
                for t, slot in _param_slots(desc):
                    if t == "Ljava/lang/String;":
                        idx = base + slot
                        arg = regs.get(rs[idx]) if idx < len(rs) else None
                        break
                else:
                    continue
                kind = "load" if name == "load" else "loadLibrary"
                if arg is None:
                    if system:
                        found.append((kind, None))
                else:
                    found.append((kind, arg))
            continue
        if op.startswith("move-object") or op == "move/from16" or op == "move":
            ops = [o.strip() for o in rest.split(",")]
            if len(ops) == 2:
                if ops[1] in regs:
                    regs[ops[0]] = regs[ops[1]]
                else:
                    regs.pop(ops[0], None)
            continue
        if op.startswith(NO_WRITE):
            continue
        first = rest.split(",")[0].strip()
        regs.pop(first, None)
    return found


def scan_dexdump(lines):
    """Iterate over `dexdump -d` output lines (str or bytes). Returns a list of (kind, string or None).
    Only methods that call something named loadLibrary/load are decoded and followed register by register."""
    found, method = [], []
    interesting = False
    marks = None

    def flush():
        if interesting:
            found.extend(_method_calls([m.decode("utf-8", "replace") if isinstance(m, bytes) else m
                                        for m in method]))
    for ln in lines:
        if marks is None:
            marks = (b"|[", b"|", b"loadLibrary", b";.load:") if isinstance(ln, bytes) else \
                ("|[", "|", "loadLibrary", ";.load:")
        if marks[0] in ln and METHOD_START.search(ln if isinstance(ln, str) else ln.decode("utf-8", "replace")):
            flush()
            method, interesting = [], False
            continue
        if marks[1] in ln:
            method.append(ln)
            if marks[2] in ln or marks[3] in ln:
                interesting = True
    flush()
    return found


def dex_may_load(data):
    return b"loadLibrary" in data or b"\x04load\x00" in data


def run_dexdump(dexdump, dex_path):
    p = subprocess.Popen([dexdump, "-d", dex_path], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        return scan_dexdump(ln.rstrip(b"\n") for ln in p.stdout)
    finally:
        p.stdout.close()
        p.wait()


def libname(name):
    """'androidcap', 'libandroidcap.so', '/x/libandroidcap.so' -> 'androidcap'."""
    n = os.path.basename(name.strip())
    if n.endswith(".so"):
        n = n[:-3]
    if n.startswith("lib"):
        n = n[3:]
    return n


# ---------------------------------------------------------------------------------------------------------------
# APK side.
def zip_lib_entries(apk):
    """{abi: {file name: (stored, data offset)}} for lib/<abi>/*.so in the APK."""
    out = collections.defaultdict(dict)
    with zipfile.ZipFile(apk) as z, open(apk, "rb") as f:
        for i in z.infolist():
            parts = i.filename.split("/")
            if len(parts) != 3 or parts[0] != "lib" or not parts[2].endswith(".so"):
                continue
            f.seek(i.header_offset)
            hdr = f.read(30)
            if hdr[:4] != b"PK\x03\x04":
                continue
            nlen, xlen = struct.unpack("<HH", hdr[26:30])
            off = i.header_offset + 30 + nlen + xlen
            out[parts[1]][parts[2]] = (i.compress_type == zipfile.ZIP_STORED, off)
    return out


class App:
    def __init__(self, name, dev_dir, apk_dev):
        self.name = name                      # folder name, e.g. EShareServer
        self.dev_dir = dev_dir                # /system/app/EShareServer
        self.apk_dev = apk_dev                # /system/app/EShareServer/EShareServer.apk
        self.apk_host = None
        self.extracted = {}                   # file name -> device path (<dir>/lib/arm/x.so)
        self.bundled = {}                     # file name -> (host path, stored, offset)
        self.abi = None
        self.loads = []                       # (kind, value or None) from dex
        self.dex_error = ""

    def aliases(self):
        return {self.name, os.path.splitext(os.path.basename(self.apk_dev))[0]}


def find_apps(dev, only=None):
    roots = dev.system.listdirs(APP_ROOTS)
    subdirs = []
    for root, listing in roots.items():
        for n, e in sorted((listing or {}).items()):
            if e.kind == "d" and (not only or n in only):
                subdirs.append(root + "/" + n)
    listings = dev.system.listdirs(subdirs)
    apps, libdirs = [], []
    for d in subdirs:
        listing = listings.get(d) or {}
        apks = sorted(n for n, e in listing.items() if e.kind == "f" and n.endswith(".apk"))
        if not apks:
            continue
        name = os.path.basename(d)
        apk = name + ".apk" if name + ".apk" in apks else apks[0]
        a = App(name, d, d + "/" + apk)
        a.size = listing[apk].size
        apps.append(a)
        if "lib" in listing:
            libdirs.append((a, d + "/lib/arm"))
    got = dev.system.listdirs([p for _a, p in libdirs])
    for a, p in libdirs:
        for n, e in (got.get(p) or {}).items():
            if n.endswith(".so"):
                a.extracted[n] = p + "/" + n
    return apps


# ---------------------------------------------------------------------------------------------------------------
class Checker:
    def __init__(self, dev, work, progress, demangle=False, vendor_public=None):
        self.dev, self.work, self.progress, self.demangle = dev, work, progress, demangle
        self.index = {}                       # file name -> device path (search order, as /system libs see it)
        self.vindex = {}                      # the same for /vendor and /odm libs: vendor, odm, VNDK apex first
        self.vndk = None
        self.elf = {}                         # device path or host key -> ElfInfo
        self.host = {}                        # key -> host path
        self.vendor_public = vendor_public or set()
        self.global_defined = set()

    def build_index(self, system_only, vndk=None):
        vndks = sorted(n for n in self.dev.apex if re.match(r"^com\.android\.vndk\.v\d+$", n))
        if vndk and "com.android.vndk.v" + vndk in self.dev.apex:
            self.vndk = "com.android.vndk.v" + vndk
        elif len(vndks) == 1:
            self.vndk = vndks[0]
        apex_dirs = ["/apex/%s/lib" % n for n in sorted(self.dev.apex) if not n.startswith("com.android.vndk.")]
        dirs = list(SYSTEM_LIB_DIRS) + apex_dirs
        vdirs = []
        if not system_only:
            dirs += VENDOR_LIB_DIRS
            vdirs = ["/odm/lib", "/vendor/lib"]
        if self.vndk:
            vdirs.append("/apex/%s/lib" % self.vndk)
        vdirs += ["/vendor/lib/hw"] if not system_only else []
        listed = {d: self.dev.listdir(d) or {} for d in dict.fromkeys(dirs + vdirs)}
        for d in dirs:
            for n, e in sorted(listed[d].items()):
                if n.endswith(".so") and e.kind in ("f", "l"):
                    self.index.setdefault(n, d + "/" + n)
        for d in vdirs:
            for n, e in sorted(listed[d].items()):
                if n.endswith(".so") and e.kind in ("f", "l"):
                    self.vindex.setdefault(n, d + "/" + n)

    def load_elves(self, keys):
        """keys: device paths. Fetch in one batch and parse."""
        todo = [k for k in dict.fromkeys(keys) if k not in self.elf]
        if not todo:
            return
        where = self.dev.fetch(todo)
        for k in todo:
            hp = where.get(k)
            if hp is None:
                info = ElfInfo()
                info.error = "could not read %s" % k
            else:
                with open(hp, "rb") as f:
                    info = parse_elf(f.read())
                self.host[k] = hp
            self.elf[k] = info

    def add_host_elf(self, key, hp):
        if key not in self.elf:
            with open(hp, "rb") as f:
                self.elf[key] = parse_elf(f.read())
            self.host[key] = hp

    def is_vendor_side(self, key):
        return key.startswith(("/vendor/", "/odm/")) or (self.vndk and key.startswith("/apex/%s/" % self.vndk))

    def lookup(self, filename, app, by=None):
        """Device path / key for a library file name, from the app's point of view. A library that came from
        /vendor, /odm or the VNDK apex finds its own dependencies there first (vendor namespace), then in /system."""
        if by and self.is_vendor_side(by) and "/" not in filename:
            hit = self.vindex.get(filename)
            if hit:
                return hit
        if app is not None:
            if filename in app.extracted:
                return app.extracted[filename]
            if filename in app.bundled:
                return app.apk_dev + "!/lib/" + app.abi + "/" + filename
        if "/" in filename:
            return filename
        return self.index.get(filename)

    def closure(self, root, app):
        """BFS over DT_NEEDED. Returns (ordered keys, missing [(needed, by)])."""
        order, seen, missing = [], {root}, []
        frontier = [root]
        while frontier:
            self.load_elves([k for k in frontier if "!/" not in k])
            nxt = []
            for k in frontier:
                order.append(k)
                for n in self.elf[k].needed:
                    dep = self.lookup(n, app, k)
                    if dep is None:
                        missing.append((n, os.path.basename(k)))
                    elif dep not in seen:
                        seen.add(dep)
                        nxt.append(dep)
            frontier = nxt
        return order, missing

    def check_root(self, root, app):
        order, missing = self.closure(root, app)
        bad = [(os.path.basename(k), self.elf[k].error) for k in order if not self.elf[k].ok]
        if missing or bad:                   # symbols of an incomplete chain would only repeat the missing libs
            return order, missing, [], bad
        defined = set(self.global_defined)
        for k in order:
            defined |= self.elf[k].defined
        unresolved = []
        for k in order:
            info = self.elf[k]
            if not info.ok:
                continue
            miss = sorted(info.undefined - defined)
            if miss:
                unresolved.append((os.path.basename(k), miss))
        return order, missing, unresolved, bad


def human_syms(syms, demangle):
    if not demangle or not shutil.which("c++filt"):
        return syms
    p = subprocess.run(["c++filt"], input="\n".join(syms), capture_output=True, text=True)
    out = p.stdout.splitlines()
    return out if len(out) == len(syms) else syms


# ---------------------------------------------------------------------------------------------------------------
def read_expected(path):
    """'Package:lib  reason' lines -> {(package, libname): reason}. '#' comments, blank lines ignored."""
    out = {}
    if not path or not os.path.exists(path):
        return out
    with open(path, encoding="utf-8") as f:
        for no, ln in enumerate(f, 1):
            s = ln.strip()
            if not s or s.startswith("#"):
                continue
            key, _, reason = s.partition(" ")
            if ":" not in key:
                raise ToolError("%s:%d: expected 'Package:lib  reason', got %r" % (path, no, s))
            pkg, lib = key.split(":", 1)
            out[(pkg, libname(lib))] = reason.strip()
    return out


def expected_reason(expected, app, lib):
    for alias in sorted(app.aliases()) + ["*"]:
        r = expected.get((alias, libname(lib)))
        if r is not None:
            return r
    return None


def find_tool(name, explicit=None):
    if explicit:
        return explicit if os.path.isfile(explicit) and os.access(explicit, os.X_OK) else None
    if name == "debugfs":
        for c in DEBUGFS_CANDIDATES:
            if os.access(c, os.X_OK):
                return c
        return shutil.which("debugfs")
    if name == "dexdump":
        w = shutil.which("dexdump")
        if w:
            return w
        homes = [os.environ.get("ANDROID_HOME", ""), os.environ.get("ANDROID_SDK_ROOT", ""),
                 os.path.expanduser("~/Library/Android/sdk"), os.path.expanduser("~/Android/Sdk")]
        found = []
        for h in homes:
            if h:
                found += glob.glob(os.path.join(h, "build-tools", "*", "dexdump"))

        def ver(p):
            return [int(x) if x.isdigit() else 0 for x in re.split(r"[.\-]", os.path.basename(os.path.dirname(p)))]
        found.sort(key=ver)
        return found[-1] if found else None
    return shutil.which(name)


def vendor_dir_source(path):
    """--vendor-dir accepts the folder native-lib-pull.sh fills (vendor/ and odm/ inside) or a vendor copy itself."""
    v = os.path.join(path, "vendor")
    o = os.path.join(path, "odm")
    vendor = DirSource(v if os.path.isdir(v) else path, "vendor")
    odm = DirSource(o, "odm") if os.path.isdir(o) else None
    return vendor, odm


def read_public_libs(dev):
    names = set()
    for p in ("/vendor/etc/public.libraries.txt", "/system/etc/public.libraries.txt"):
        hp = dev.fetch([p]).get(p)
        if hp:
            with open(hp, encoding="utf-8", errors="replace") as f:
                for ln in f:
                    s = ln.split("#")[0].split()
                    if s:
                        names.add(s[0])
    return names


def run(args, out=sys.stdout, err=sys.stderr):
    progress = Progress(err, enabled=args.progress)
    missing_tools = []
    debugfs = None
    if not args.system_dir or args.vendor_img:
        debugfs = find_tool("debugfs", args.debugfs)
        if not debugfs:
            missing_tools.append("debugfs (e2fsprogs; expected at %s)" % DEBUGFS_CANDIDATES[0])
    dexdump = None if args.no_dex else find_tool("dexdump", args.dexdump)
    if not args.no_dex and not dexdump:
        missing_tools.append("dexdump (Android SDK build-tools)")
    if missing_tools:
        err.write("native-lib-check: missing tool(s): %s\n" % "; ".join(missing_tools))
        return 2
    if not args.system_only and not args.vendor_dir and not args.vendor_img:
        err.write("native-lib-check: give --vendor-dir DIR, --vendor-img IMG or --system-only\n")
        return 2
    for p in [args.image, args.vendor_img]:
        if p and forbidden(os.path.basename(p)):
            err.write("native-lib-check: refusing to read %s\n" % p)
            return 2

    expected = read_expected(args.expected)
    work = args.work or tempfile.mkdtemp(prefix="native-lib-check-")
    os.makedirs(work, exist_ok=True)
    try:
        if args.system_dir:
            system = DirSource(args.system_dir, "system")
        else:
            if not os.path.isfile(args.image):
                err.write("native-lib-check: no such image: %s\n" % args.image)
                return 2
            system = DebugfsSource(args.image, debugfs, work, "system")
        vendor = odm = None
        vendor_label = "none (--system-only: vendor libraries not checked)"
        if not args.system_only:
            if args.vendor_img:
                vendor = DebugfsSource(args.vendor_img, debugfs, work, "vendor")
                vendor_label = "image " + args.vendor_img
            else:
                vendor, odm = vendor_dir_source(args.vendor_dir)
                vendor_label = "folder " + args.vendor_dir
        dev = Device(system, vendor, odm, work)
        if dev.listdir("/system") is None:
            err.write("native-lib-check: %s has no /system folder (not a system-as-root image?)\n" % args.image)
            return 2

        progress.update(0, 1, "listing the image")
        apps = find_apps(dev, set(args.app) if args.app else None)
        chk = Checker(dev, work, progress, args.demangle)
        chk.build_index(args.system_only, args.vndk)
        if chk.vndk:
            vendor_label += "; vendor libraries also see /apex/%s" % chk.vndk
        chk.vendor_public = read_public_libs(dev) if not args.system_only else set()
        chk.load_elves([APP_PROCESS])
        chk.global_defined = set(chk.elf[APP_PROCESS].defined) if chk.elf[APP_PROCESS].ok else set()

        # 1. Copy the APKs out of the image.
        total_bytes = sum(getattr(a, "size", 0) for a in apps)
        done_bytes = 0
        for i, a in enumerate(apps):
            progress.update(i, len(apps), "APKs", (done_bytes, total_bytes))
            a.apk_host = dev.fetch([a.apk_dev]).get(a.apk_dev)
            done_bytes += getattr(a, "size", 0)
        progress.update(len(apps), len(apps), "APKs", (total_bytes, total_bytes))

        # 2. Bundled libraries and dex files.
        dex_jobs = []
        for a in apps:
            if not a.apk_host:
                continue
            try:
                libs = zip_lib_entries(a.apk_host)
                for abi in ABIS:
                    if abi in libs:
                        a.abi = abi
                        break
                if a.abi:
                    with zipfile.ZipFile(a.apk_host) as z:
                        for n, (stored, off) in libs[a.abi].items():
                            hp = os.path.join(work, "apk", a.name, "lib", a.abi, n)
                            os.makedirs(os.path.dirname(hp), exist_ok=True)
                            with open(hp, "wb") as f:
                                f.write(z.read("lib/%s/%s" % (a.abi, n)))
                            a.bundled[n] = (hp, stored, off)
                elif libs:
                    a.other_abis = sorted(libs)
                if dexdump:
                    with zipfile.ZipFile(a.apk_host) as z:
                        for n in z.namelist():
                            if re.match(r"^classes\d*\.dex$", n):
                                data = z.read(n)
                                if dex_may_load(data):
                                    hp = os.path.join(work, "dex", a.name, n)
                                    os.makedirs(os.path.dirname(hp), exist_ok=True)
                                    with open(hp, "wb") as f:
                                        f.write(data)
                                    dex_jobs.append((a, hp))
            except (zipfile.BadZipFile, OSError) as ex:
                a.dex_error = "unreadable APK: %s" % ex

        # 3. dexdump in parallel.
        if dex_jobs:
            with concurrent.futures.ThreadPoolExecutor(max_workers=max(2, min(8, os.cpu_count() or 2))) as pool:
                futs = {pool.submit(run_dexdump, dexdump, hp): (a, hp) for a, hp in dex_jobs}
                for i, fut in enumerate(concurrent.futures.as_completed(futs), 1):
                    a, hp = futs[fut]
                    try:
                        a.loads.extend(fut.result())
                    except OSError as ex:
                        a.dex_error = "dexdump failed: %s" % ex
                    progress.update(i, len(dex_jobs), "dex scan")

        # 4. Resolve.
        rows = []          # (app, lib, sources, status, details, expected reason)
        native_apps = []
        for i, a in enumerate(apps):
            progress.update(i, len(apps), "resolving libraries")
            roots = collections.OrderedDict()      # file name or device path -> set(sources)
            dynamic = 0
            for kind, val in a.loads:
                if val is None:
                    dynamic += 1
                    continue
                if kind == "loadLibrary":
                    if not LIBNAME_OK.match(val):
                        dynamic += 1
                        continue
                    roots.setdefault("lib%s.so" % val, set()).add("dex")
                elif val.endswith(".so") and val.startswith("/"):
                    roots.setdefault(val, set()).add("dex")
            for n in a.bundled:
                roots.setdefault(n, set()).add("apk")
            for n in a.extracted:
                roots.setdefault(n, set()).add("dir")
            a.dynamic = dynamic
            if not roots and not a.dex_error and not getattr(a, "other_abis", None):
                continue
            native_apps.append(a)
            for n, (hp, _s, _o) in a.bundled.items():
                chk.add_host_elf(a.apk_dev + "!/lib/" + a.abi + "/" + n, hp)
            if getattr(a, "other_abis", None):
                rows.append((a, "(apk)", "apk", "MISSING LIB",
                             ["APK has only %s libraries, none for 32-bit ARM" % ", ".join(a.other_abis)], None))
            if a.dex_error:
                rows.append((a, "(dex)", "dex", "MISSING LIB", [a.dex_error], None))
            for name, srcs in roots.items():
                lib = libname(name)
                src = ",".join(s for s in ("dex", "apk", "dir") if s in srcs)
                key = chk.lookup(name, a)
                details, status = [], "OK"
                if key is not None and key.startswith("/") and "/" in name:
                    r = dev.resolve(key)
                    if not r or not r[2] or r[2].kind != "f":
                        status = "MISSING LIB"
                        alt = os.path.basename(name)
                        details.append("System.load path %s does not exist%s" % (
                            name, " (%s is bundled with the app: probably a fallback)" % alt
                            if alt in a.bundled or alt in a.extracted else ""))
                        rows.append((a, name, src, status, details, expected_reason(expected, a, lib)))
                        continue
                if key is None:
                    status = "MISSING LIB"
                    details.append("%s not found (app, /system%s)" % (
                        os.path.basename(name), "" if args.system_only else ", /vendor, /odm"))
                else:
                    order, missing, unresolved, bad = chk.check_root(key, a)
                    if missing:
                        status = "MISSING LIB"
                        for n, by in missing:
                            details.append("%s (needed by %s)" % (n, by))
                    for by, errtext in bad:
                        status = "MISSING LIB"
                        details.append("%s: %s" % (by, errtext))
                    if unresolved:
                        if status == "OK":
                            status = "MISSING SYMBOL"
                        for by, syms in unresolved:
                            shown = human_syms(syms[:args.max_symbols], args.demangle)
                            more = len(syms) - len(shown)
                            details.append("%s: %d undefined: %s%s" % (
                                by, len(syms), ", ".join(shown), " (+%d more)" % more if more > 0 else ""))
                    root_name = os.path.basename(key)
                    if "!/" in key and name in a.bundled and name not in a.extracted:
                        _hp, stored, off = a.bundled[name]
                        if not stored or off % PAGE:
                            if status == "OK":
                                status = "NOT LOADABLE"
                            details.append("%s is only inside the APK and %s; Android does not extract native "
                                           "libraries of /system apps" % (
                                               root_name, "compressed" if not stored else
                                               "not page-aligned (offset %d)" % off))
                    if key.startswith(("/vendor/", "/odm/")) and "dex" in srcs and \
                            root_name not in chk.vendor_public:
                        details.append("note: %s comes from %s and is not in vendor public.libraries.txt"
                                       % (root_name, os.path.dirname(key)))
                reason = expected_reason(expected, a, lib) if status != "OK" else None
                rows.append((a, lib, src, status, details, reason))
        progress.update(len(apps), len(apps), "resolving libraries")
        progress.clear()
        return report(out, args, apps, native_apps, rows, expected, vendor_label)
    finally:
        progress.clear()
        if not args.work:
            shutil.rmtree(work, ignore_errors=True)


def report(out, args, apps, native_apps, rows, expected, vendor_label):
    w = out.write
    w("Native library check (32-bit ARM)\n")
    w("  system : %s\n" % (args.system_dir or args.image))
    w("  vendor : %s\n" % vendor_label)
    w("  apps   : %d APKs, %d with native code\n\n" % (len(apps), len(native_apps)))
    by_app = collections.OrderedDict()
    for r in rows:
        by_app.setdefault(r[0].name, []).append(r)
    names = [a.name for a in native_apps]
    if args.all:
        names += [a.name for a in apps if a not in native_apps]
    shown = collections.OrderedDict()
    for name in names:
        rs = by_app.get(name, [])
        if args.verbose:
            shown[name] = rs
            continue
        bad = [r for r in rs if r[3] != "OK"]
        good = [r for r in rs if r[3] == "OK"]
        if good:
            label = good[0][1] if len(good) == 1 else "(%d libs)" % len(good)
            bad.append((good[0][0], label, ",".join(sorted({x for r in good for x in r[2].split(",")})), "OK",
                        [] if len(good) == 1 else [", ".join(r[1] for r in good)], None))
        shown[name] = bad
    aw = max([len(n) for n in names] + [3])
    lw = max([len(r[1]) for rs in shown.values() for r in rs] + [3])
    w("%-*s  %-22s  %-*s  %-7s  %s\n" % (aw, "APP", "STATUS", lw, "LIB", "FROM", "DETAIL"))
    unexpected, expected_hits = 0, set()
    for name in names:
        rs = by_app.get(name, [])
        disp = shown[name]
        if not rs:
            w("%-*s  %-22s\n" % (aw, name, "OK (no native code)"))
            continue
        worst = max(rs, key=lambda r: SEVERITY[r[3]])[3]
        app_ok = all(r[3] == "OK" or r[5] is not None for r in rs)
        label = worst if worst == "OK" else worst + (" *" if not app_ok else " (expected)")
        first = True
        for r in rs:
            if r[3] != "OK":
                if r[5] is None:
                    unexpected += 1
                else:
                    expected_hits.add(r[1])
        for a, lib, src, status, details, reason in disp:
            head = "%-*s  %-22s" % (aw, name if first else "", label if first else "")
            st = status if status == "OK" else status + (" *" if reason is None else " (expected)")
            dets = list(details)
            if reason:                                   # expected: keep it to one line
                dets = ["%s  [%s]" % ("; ".join(dets[:2]) + (" ..." if len(dets) > 2 else ""), reason)]
            w("%s  %-*s  %-7s  %s%s\n" % (head, lw, lib, src, st, ("  " + dets[0]) if dets else ""))
            for d in dets[1:]:
                w("%s  %-*s  %-7s  %s\n" % (" " * len(head), lw, "", "", "    " + d))
            first = False
        if getattr(rs[0][0], "dynamic", 0):
            w("%-*s  %-22s  %s\n" % (aw, "", "", "(%d loadLibrary call(s) with a computed name not checked)"
                                     % rs[0][0].dynamic))
    checked = {a.name for a in apps}
    stale = sorted("%s:%s" % k for k in expected
                   if k[0] in checked or k[0] == "*"
                   if not any(r[3] != "OK" and r[5] is not None and k[1] == libname(r[1]) and
                              (k[0] == "*" or k[0] in r[0].aliases()) for r in rows))
    fails = sum(1 for r in rows if r[3] != "OK")
    w("\n%d app(s) with native code, %d library row(s), %d failure(s): %d expected, %d unexpected\n"
      % (len(native_apps), len(rows), fails, fails - unexpected, unexpected))
    if stale:
        w("expected entries that no longer fail (can be removed): %s\n" % ", ".join(stale))
    w("RESULT: %s\n" % ("PASS" if unexpected == 0 else "FAIL (%d unexpected, marked *)" % unexpected))
    return 0 if unexpected == 0 else 1


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0],
                                 formatter_class=argparse.RawDescriptionHelpFormatter, epilog=__doc__)
    ap.add_argument("image", nargs="?", help="system image (ext4, system-as-root)")
    ap.add_argument("--vendor-dir", help="folder from tools/native-lib-pull.sh (vendor/lib, vendor/lib/hw, odm/lib)")
    ap.add_argument("--vendor-img", help="a saved vendor partition image, read with debugfs (lib folders only)")
    ap.add_argument("--system-only", action="store_true", help="check against /system alone")
    ap.add_argument("--system-dir", help="an unpacked system tree (device root layout) instead of an image")
    ap.add_argument("--expected", default=DEFAULT_EXPECTED, help="expected failures file (default: %(default)s)")
    ap.add_argument("--app", action="append", default=[], help="only this app folder (repeatable)")
    ap.add_argument("--all", action="store_true", help="also list apps without native code")
    ap.add_argument("--work", help="keep extracted files in this folder (default: a temporary folder, removed)")
    ap.add_argument("--debugfs", help="debugfs binary")
    ap.add_argument("--dexdump", help="dexdump binary (default: newest Android SDK build-tools)")
    ap.add_argument("--no-dex", action="store_true", help="skip the dex scan (bundled/extracted libraries only)")
    ap.add_argument("--vndk", help="VNDK version the vendor libraries use (default: the only com.android.vndk.vNN "
                                   "APEX in the image)")
    ap.add_argument("--verbose", action="store_true", help="one line per OK library too")
    ap.add_argument("--demangle", action="store_true", help="demangle C++ symbol names with c++filt")
    ap.add_argument("--max-symbols", type=int, default=8, help="symbols shown per library (default 8)")
    ap.add_argument("--progress", action="store_true", default=None,
                    help="force the progress bar (default: only on a terminal)")
    args = ap.parse_args(argv)
    if not args.image and not args.system_dir:
        ap.error("give the system image (or --system-dir)")
    if sum(bool(x) for x in (args.vendor_dir, args.vendor_img, args.system_only)) > 1:
        ap.error("use only one of --vendor-dir, --vendor-img, --system-only")
    try:
        return run(args)
    except ToolError as ex:
        sys.stderr.write("\r\033[Knative-lib-check: %s\n" % ex)
        return 2
    except KeyboardInterrupt:
        sys.stderr.write("\r\033[Kinterrupted\n")
        return 130


if __name__ == "__main__":
    sys.exit(main())
