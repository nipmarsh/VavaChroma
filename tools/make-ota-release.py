#!/usr/bin/env python3
"""Release asset maker for over-the-air updates. Writes files into --out; never signs, never uploads.

  make-ota-release.py --system IMG --boot IMG --build-prop FILE --notes-dir DIR --out DIR
                      [--min-serial N] [--rollback FILE] [--key PATH] [--test]

--notes-dir holds the 10 release notes: notes.txt (English) and notes-<lang>.txt for ar de es fr it ja pt
zh-CN zh-TW; plain UTF-8, at most 8 KiB each. --key is only echoed in the printed signing command; its
contents are never read.
"""
import argparse
import gzip
import hashlib
import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import android_mix

HERE = os.path.dirname(os.path.abspath(__file__))
PACK = os.path.join(HERE, "mstar-pack.py")
RB_DEFAULT = os.path.join(HERE, "ota", "ota-rollback.bin")
SYSTEM_SIZE = 1887436800
BOOT_MAX = 32 << 20
NOTES_MAX = 8192
LANGS = ("ar", "de", "es", "fr", "it", "ja", "pt", "zh-CN", "zh-TW")
NOTES_FILES = ("notes.txt",) + tuple(f"notes-{l}.txt" for l in LANGS)
REPO_URL = "https://github.com/nipmarsh/VavaChroma/releases/download"
VER_RE = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")  # no leading zeros
SYSTEM_GZ_MAX = 1888485376
BOOT_GZ_MAX = 33619968
INT_RE = re.compile(r"^[1-9]\d{0,8}$")
APPLY_SIZE = 20512


def die(msg):
    sys.exit(f"make-ota-release: {msg}")


def read_props(path):
    props = {}
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f:
                line = line.strip()
                if line and not line.startswith("#") and "=" in line:
                    k, v = line.split("=", 1)
                    props[k.strip()] = v.strip()
    except OSError as e:
        die(f"cannot read build.prop: {e}")
    return props


def rollback_sizes(path):
    """(boot, system) sizes the rollback script is built for: its preflight lines load size-0x200."""
    try:
        with open(path, "rb") as f:
            head = f.read(0x4000).decode("latin-1")
    except OSError as e:
        die(f"cannot read rollback file: {e}")
    res = []
    for p in ("boot", "system"):
        m = re.search(rf"/rollback/{p}\.img ([0-9a-f]+) 200\b", head)
        if not m:
            die(f"rollback file: {p} size not found")
        res.append(int(m.group(1), 16) + 0x200)
    return tuple(res)


def bar(done, total, state):
    if not sys.stderr.isatty():
        return
    cols = shutil.get_terminal_size((80, 24)).columns
    mb = f" {done / 1048576:,.0f} / {total / 1048576:,.0f} MB"
    pct = 100 * done // total if total else 100
    width = max(10, min(40, cols - len(mb) - 12))
    fill = width * pct // 100
    sys.stderr.write(f"\r\033[K[{'#' * fill}{'.' * (width - fill)}] {pct:3d}%{mb}"[: cols - 1])
    sys.stderr.flush()


def gz_image(src, dst, label, base, total):
    """gzip level 6, mtime 0, empty name: deterministic. Returns (raw sha256, size, gz sha256, gz size)."""
    raw, gzh, n = hashlib.sha256(), hashlib.sha256(), 0

    class Sink:
        size = 0

        def write(self, b):
            gzh.update(b)
            Sink.size += len(b)
            out.write(b)
            return len(b)

        def flush(self):
            pass

    with open(src, "rb") as f, open(dst, "wb") as out:
        with gzip.GzipFile(filename="", mode="wb", compresslevel=6, mtime=0, fileobj=Sink()) as z:
            while True:
                b = f.read(1 << 20)
                if not b:
                    break
                raw.update(b)
                z.write(b)
                n += len(b)
                bar(base + n, total, label)
    return raw.hexdigest(), n, gzh.hexdigest(), Sink.size


def sha_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def check_gz_sizes(sgn, bgn):
    if sgn > SYSTEM_GZ_MAX:
        die(f"system gz is {sgn} bytes, over the {SYSTEM_GZ_MAX} download cap")
    if bgn > BOOT_GZ_MAX:
        die(f"boot gz is {bgn} bytes, over the {BOOT_GZ_MAX} download cap")


def check_notes(d):
    out = {}
    for name in NOTES_FILES:
        p = os.path.join(d, name)
        if not os.path.isfile(p):
            die(f"missing notes file {name}")
        if os.path.getsize(p) > NOTES_MAX:
            die(f"{name} is over {NOTES_MAX} bytes")
        with open(p, "rb") as f:
            data = f.read()
        try:
            data.decode("utf-8")
        except UnicodeDecodeError:
            die(f"{name} is not valid UTF-8")
        out[name] = data
    return out


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--system", required=True)
    ap.add_argument("--boot", required=True)
    ap.add_argument("--build-prop", required=True)
    ap.add_argument("--notes-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--min-serial", type=int, default=1)
    ap.add_argument("--rollback", default=RB_DEFAULT)
    ap.add_argument("--key", default="PRIVATE_KEY_FILE")
    ap.add_argument("--test", action="store_true")
    ap.add_argument("--test-system-size", type=int, help=argparse.SUPPRESS)  # unit tests only, needs --test
    a = ap.parse_args(argv)

    props = read_props(a.build_prop)
    ver, ser = props.get("ro.chroma.version"), props.get("ro.chroma.ota.serial")
    if ver is None or ser is None:
        die("build.prop needs ro.chroma.version and ro.chroma.ota.serial")
    if not VER_RE.match(ver):
        die(f"bad version {ver!r}")
    if not INT_RE.match(ser):
        die(f"bad serial {ser!r}")
    serial = int(ser)
    if props.get("ro.build.type") != "user" and not a.test:
        die("build.prop is not ro.build.type=user (use --test for a test build)")
    inc = props.get("ro.build.version.incremental", "")
    if props.get("ro.chroma.android") == "16" and not a.test and not inc.startswith(f"{ver}.{ser}."):
        die(f"build number {inc!r} is not this version's: Android would not notice the update (2.0.8: black screen)")
    if not 1 <= a.min_serial <= serial:
        die("min-serial must be between 1 and the serial")
    try:
        ssize, bsize = os.path.getsize(a.system), os.path.getsize(a.boot)
    except OSError as e:
        die(str(e))
    want = SYSTEM_SIZE
    if a.test_system_size:
        if not a.test:
            die("--test-system-size needs --test")
        want = a.test_system_size
    if ssize != want:
        die(f"system is {ssize} bytes, must be {want}")
    if bsize > BOOT_MAX or bsize <= 0 or bsize % 512:
        die(f"boot is {bsize} bytes: must be a positive multiple of 512 and at most 32 MiB")
    try:
        err = android_mix.mixed_error(props.get("ro.chroma.android", "13"), android_mix.boot_android(a.boot))
    except RuntimeError as e:
        die(str(e))
    if err:
        die(err)
    if not os.path.isfile(a.rollback):
        die("rollback file not found")
    if rollback_sizes(a.rollback) != (bsize, ssize):
        die(f"{os.path.basename(a.rollback)} is built for other image sizes than this boot ({bsize}) and "
            f"system ({ssize}): rebuild it with mstar-pack.py ota-rollback OUT --system-size {ssize} "
            f"--boot-size {bsize}")
    notes = check_notes(a.notes_dir)
    if os.path.exists(a.out) and (not os.path.isdir(a.out) or os.listdir(a.out)):
        die("--out must be a new or empty folder")
    os.makedirs(a.out, exist_ok=True)

    names = {"system": f"system-{ver}.img.gz", "boot": f"boot-{ver}.img.gz", "apply": f"ota-apply-{ver}.bin"}
    try:
        apply_path = os.path.join(a.out, names["apply"])
        r = subprocess.run([sys.executable, PACK, "ota-apply", apply_path, "--system-size", str(ssize),
                            "--boot-size", str(bsize)], capture_output=True, text=True)
        if r.returncode:
            die("ota-apply failed: " + r.stderr.strip())
        with open(apply_path, "rb") as f:
            tmpl = f.read()
        if len(tmpl) != APPLY_SIZE or tmpl.count(b"0xSSSSSSSS") != 1:
            die("ota-apply file has an unexpected size or does not hold 0xSSSSSSSS exactly once")
        total = ssize + bsize
        sh, sn, sgh, sgn = gz_image(a.system, os.path.join(a.out, names["system"]), "system", 0, total)
        bh, bn, bgh, bgn = gz_image(a.boot, os.path.join(a.out, names["boot"]), "boot", ssize, total)
        if sys.stderr.isatty():
            sys.stderr.write("\r\033[K")
        check_gz_sizes(sgn, bgn)
        for name, data in notes.items():
            with open(os.path.join(a.out, name), "wb") as f:
                f.write(data)
        manifest = (
            "{\n"
            f'"format": 1,\n"version": "{ver}",\n"serial": {serial},\n"min_serial": {a.min_serial},\n'
            f'"notes_url": "{REPO_URL}/v{ver}/notes.txt",\n'
            f'"system_file": "{names["system"]}",\n"system_gz_size": {sgn},\n"system_gz_sha256": "{sgh}",\n'
            f'"system_size": {sn},\n"system_sha256": "{sh}",\n'
            f'"boot_file": "{names["boot"]}",\n"boot_gz_size": {bgn},\n"boot_gz_sha256": "{bgh}",\n'
            f'"boot_size": {bn},\n"boot_sha256": "{bh}",\n'
            f'"apply_file": "{names["apply"]}",\n"apply_size": {os.path.getsize(apply_path)},\n'
            f'"apply_sha256": "{sha_file(apply_path)}"\n'
            "}\n"
        )
        with open(os.path.join(a.out, "ota.json"), "w", encoding="utf-8", newline="\n") as f:
            f.write(manifest)
    except BaseException as e:
        shutil.rmtree(a.out, ignore_errors=True)
        if isinstance(e, OSError):
            die(f"write failed, output removed: {e}")
        raise
    out = os.path.abspath(a.out)
    print("Assets to upload (plus ota.json.sig after you sign):")
    for n in sorted(os.listdir(out)):
        print(f"  {os.path.join(out, n)}")
    print("Sign with your key (this tool never signs):")
    print(f"  tools/ota/ota-sign sign {shlex.quote(a.key)} {shlex.quote(os.path.join(out, 'ota.json'))} "
          f"{shlex.quote(os.path.join(out, 'ota.json.sig'))}")
    # Prism asks releases/download/ota-stable/ota.json (a fixed channel, never "latest": the repo's Android 9
    # Toolbox releases may be latest) and fetches the images from releases/download/v<version>/ (OtaCheck.assetBase).
    j, sig = shlex.quote(os.path.join(out, "ota.json")), shlex.quote(os.path.join(out, "ota.json.sig"))
    print(f"Publish: the release v{ver} first (all of the files above, with ota.json.sig), then switch the channel:")
    print(f"  gh release upload v{ver} {shlex.quote(out)}/*")
    print(f"  gh release upload ota-stable {j} {sig} --clobber")
    print("  (once: gh release create ota-stable --prerelease --title 'OTA channel (do not delete)' "
          "--notes 'Update file Prism checks; never mark it latest.')")


if __name__ == "__main__":
    main(sys.argv[1:])
