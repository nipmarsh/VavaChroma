#!/usr/bin/env python3
"""Static audit of the sources for the public release rules (no docker, no key material is opened).

usage: python3 tools/aosp/check-release.py [--root DIR]
Prints one line per rule: "OK name" or "FAIL name: why". Exit 1 on any FAIL.
Also holds check_build_prop(), used on the signed image's build.prop by tools/aosp/sign-release.sh.
"""
import ast
import fnmatch
import gzip
import hashlib
import os
import re
import struct
import sys

ROOT_DEFAULT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEV = 'tools/aosp/device/chroma'
PROBE = DEV + '/prebuilt/chroma-probe.sh'
RC = DEV + '/prebuilt/chroma-probe.rc'
MK = DEV + '/chroma_tv_arm.mk'


def read(root, rel):
    p = os.path.join(root, rel)
    if not os.path.isfile(p):
        return None
    with open(p, encoding='utf-8', errors='replace') as f:
        return f.read()


def need(root, rel):
    t = read(root, rel)
    if t is None:
        raise FileNotFoundError(rel + ' missing')
    return t


def code_lines(text, marker='#'):
    """Lines without full-line comments and without trailing ' #...' comments (outside quotes)."""
    out = []
    for ln in text.splitlines():
        s = ln.strip()
        if s.startswith(marker):
            continue
        m = re.search(r'\s' + re.escape(marker), ln)
        if m and ln[:m.start()].count('"') % 2 == 0 and ln[:m.start()].count("'") % 2 == 0:
            ln = ln[:m.start()]
        out.append(ln.rstrip())
    return out


def sh_branches(lines):
    """case-branch bodies at column 0 ('early)' ... '    ;;'), by label."""
    br, cur = {}, None
    for ln in lines:
        m = re.match(r'^([A-Za-z_*|]+)\)\s*$', ln)
        if cur is None and m:
            cur = m.group(1)
            br[cur] = []
            continue
        if cur is not None:
            if re.match(r'^\s*;;\s*$', ln):
                cur = None
            else:
                br[cur].append(ln)
    return br


def sh_function(lines, name):
    body, on = [], False
    for ln in lines:
        if not on and re.match(r'^' + name + r'\(\)\s*\{\s*$', ln):
            on = True
            continue
        if on:
            if ln.startswith('}'):
                return body
            body.append(ln)
    return None


def user_variant(root):
    c = code_lines(need(root, 'tools/aosp/build.sh'))
    if not any('lunch $CHROMA_LUNCH_BASE-$VARIANT' in l for l in c):
        return False, 'no "lunch $CHROMA_LUNCH_BASE-$VARIANT"'
    goals = [l.strip() for l in c if re.match(r'^\s*(\[.*\]\s*&&\s*)?GOAL=', l)]
    want = ['GOAL=systemimage', '[ "$VARIANT" = user ] && GOAL=target-files-package']
    modules = '[ -n "$CHROMA_MODULES" ] && GOAL=$CHROMA_MODULES'
    if goals == want + [modules]:
        # quick device tests (CHROMA_MODULES): builds those modules only, then must stop before any image is made
        if not any(l.strip() == 'echo "BUILD DONE (modules: $CHROMA_MODULES)"; exit 0' for l in c):
            return False, 'CHROMA_MODULES builds do not stop before the image (no "BUILD DONE (modules...; exit 0")'
    elif goals != want:
        return False, 'GOAL assignments are %r, want %r' % (goals, want)
    return True, ''


def release_key_path(root):
    c = code_lines(need(root, MK))
    a = [l.strip() for l in c if 'PRODUCT_DEFAULT_DEV_CERTIFICATE' in l]
    if a != ['PRODUCT_DEFAULT_DEV_CERTIFICATE := vendor/chroma/security/releasekey']:
        return False, 'PRODUCT_DEFAULT_DEV_CERTIFICATE must be set exactly once to vendor/chroma/security/releasekey, got %r' % a
    return True, ''


ADB_RE = re.compile(r'adbd|\b5555\b|adb_keys|persist\.sys\.usb\.config|sys\.usb\.config|service\.adb|persist\.adb|ro\.adb|ro\.debuggable|ro\.secure')
GATE_EXIT = re.compile(r'^\s*\[\s*"\$DEBUG"\s*=\s*1\s*\]\s*\|\|\s*exit 0\s*$')
GATE_IF = re.compile(r'^\s*if\s+\[\s*"\$DEBUG"\s*=\s*1\s*\]\s*;\s*then\s*$')
GATE_INLINE = re.compile(r'\[\s*"\$DEBUG"\s*=\s*1\s*\]\s*&&')


def adb_gated(root):
    c = code_lines(need(root, PROBE))
    assigns = [l.strip() for l in c if re.match(r'^\s*DEBUG=', l)]
    if assigns != ['DEBUG=$(getprop ro.debuggable)']:
        return False, 'DEBUG must be assigned once, as DEBUG=$(getprop ro.debuggable): %r' % assigns
    br = sh_branches(c)
    for need_b in ('early', 'booted', 'down'):
        if need_b not in br:
            return False, 'no %s) branch' % need_b
    if not any(GATE_EXIT.match(l) for l in br['early']):
        return False, 'early) does not exit when ro.debuggable is not 1'
    if not any(GATE_EXIT.match(l) for l in br['down']):
        return False, 'down) does not exit when ro.debuggable is not 1'
    # every adb-enabling line anywhere (functions and all branches) must sit behind a DEBUG gate, except the exact
    # lines of netadb() (Toolbox > Network debugging, release builds; netadb_guards checks what comes before them)
    in_branch, gated, depth, func = None, False, 0, None
    for ln in c:
        f = re.match(r'^(\w+)\(\)\s*\{\s*$', ln)
        if f:
            func = f.group(1)
            continue
        if func and ln.startswith('}'):
            func = None
            continue
        if func == 'netadb' and ln.strip() in NETADB_ADB_LINES:
            continue
        m = re.match(r'^([A-Za-z_*|]+)\)\s*$', ln)
        if m:
            in_branch, gated, depth = m.group(1), False, 0
            continue
        if re.match(r'^\s*;;\s*$', ln):
            in_branch, gated, depth = None, False, 0
            continue
        if GATE_EXIT.match(ln):
            gated = True
            continue
        if GATE_IF.match(ln):
            depth += 1
            continue
        if depth and re.match(r'^\s*fi\s*$', ln):
            depth -= 1
            continue
        if re.match(r'^\s*DEBUG=', ln):
            continue
        if ADB_RE.search(ln) and not (gated or depth or GATE_INLINE.search(ln)):
            return False, 'adb line outside a DEBUG gate (%s): %s' % (in_branch or 'top level', ln.strip()[:70])
    return rc_adb_scan(root)


# netadb() in chroma-probe.sh: the only adb lines a release build runs, on Prism's checked request
NETADB_ADB_LINES = ('setprop service.adb.tcp.port 5555', 'setprop ctl.restart adbd',
                    'setprop service.adb.tcp.port 0', 'setprop ctl.stop adbd')
# chroma-probe.rc: network debugging off at every release start (persistent choices cleared)
RC_RESET_HEAD = 'on early-boot && property:ro.debuggable=0'
RC_RESET_LINES = ('setprop persist.sys.usb.config none', 'setprop persist.adb.tcp.port 0')
CFG_ADB_RE = re.compile(r'start\s+adbd|ctl\.(start|restart)\s+adbd|usb\.config\S*(\s+|=)\S*adb|ro\.adb\.secure\s*[= ]\s*0|'
                        r'service\.adb\.tcp\.port|persist\.adb|ro\.debuggable\s*[= ]\s*1|ro\.secure\s*[= ]\s*0|ro\.allow\.mock')


def rc_adb_scan(root):
    """No .rc/.mk/.prop file of the device dir may enable adb, except in an rc block that only runs when
    ro.debuggable=1 ("on property:ro.debuggable=1 ...")."""
    base = os.path.join(root, DEV)
    for d, _, fs in os.walk(base):
        if os.path.join(base, 'prebuilt', 'vava9') in d:
            continue
        for f in fs:
            if not f.endswith(('.rc', '.mk', '.prop')):
                continue
            rel = os.path.relpath(os.path.join(d, f), root)
            text = read(root, rel) or ''
            if f.endswith('.rc'):
                for h, b in rc_blocks(text):
                    if re.search(r'property:ro\.debuggable=1\b', h):
                        continue
                    for l in [h] + b:
                        if rel == RC and h == RC_RESET_HEAD and l in RC_RESET_LINES:
                            continue        # the release reset turns debugging off
                        if CFG_ADB_RE.search(l):
                            return False, '%s enables adb outside a ro.debuggable=1 block: %s' % (rel, l[:70])
            else:
                for l in code_lines(text):
                    if CFG_ADB_RE.search(l):
                        return False, '%s enables adb: %s' % (rel, l.strip()[:70])
    return True, ''


OTA_LINE = 'setprop vendor.appo.sw.otaPath http://127.0.0.1:9'


def rc_blocks(text):
    blocks, cur = [], None
    for ln in code_lines(text):
        if re.match(r'^on\s+\S', ln):
            cur = [ln.strip(), []]
            blocks.append(cur)
        elif ln.strip() and not ln[0].isspace():
            cur = None
        elif cur is not None and ln.strip():
            cur[1].append(ln.strip())
    return blocks


# Test-build-only probe functions: called only in early), after its "[ "$DEBUG" = 1 ] || exit 0" line, and read only
# (boot_sig: one probe.log line per start with the kernel wake signature, chroma_cid, boot token, uptime; never misc).
DEBUG_ONLY_FUNCS = ('boot_sig',)
WRITE_RE = re.compile(r'\bof=|printf|setprop|fw_setenv|saveenv|mboot|\brm\b|chmod|chown|1<>|mkdir|touch|reboot|'
                      r'>\s*(?!/dev/null)[^\s)]')


def debug_only_probe(root):
    c = code_lines(need(root, PROBE))
    br = sh_branches(c)
    for name in DEBUG_ONLY_FUNCS:
        body = sh_function(c, name)
        if body is None:
            return False, '%s() missing in chroma-probe.sh' % name
        for ln in body:
            if WRITE_RE.search(ln):
                return False, '%s() must be read only: %s' % (name, ln.strip()[:70])
        call = re.compile(r'(^|[\s(;&|])' + name + r'(\s|&|\)|;|$)')
        for label, lines in br.items():
            for i, ln in enumerate(lines):
                if not call.search(ln):
                    continue
                if label != 'early':
                    return False, '%s called in %s), only early) after its DEBUG gate may' % (name, label)
                if not any(GATE_EXIT.match(l) for l in lines[:i]):
                    return False, '%s called in early) before its DEBUG gate' % name
        outside = [ln for ln in c if call.search(ln) and not re.match(r'^' + name + r'\(\)', ln)]
        inside = sum(1 for lines in br.values() for ln in lines if call.search(ln))
        if len(outside) != inside:
            return False, '%s called outside the case branches' % name
    return True, ''


def update_guards(root):
    blocks = rc_blocks(need(root, RC))
    for trig in ('early-boot', 'boot', 'property:sys.boot_completed=1'):
        if not any(h == 'on ' + trig and OTA_LINE in b for h, b in blocks):
            return False, 'chroma-probe.rc does not run "%s" on %s' % (OTA_LINE, trig)
    for h, b in blocks:
        for l in b:
            if 'otaPath' in l and l != OTA_LINE:
                return False, 'other otaPath line in "%s": %s' % (h, l)
    fb = need(root, 'tools/aosp/patches/frameworks-base.diff')
    if not any(re.match(r'^\+[^+].*command\.contains\("--update_package"\)', l)
               and not l[1:].strip().startswith(('//', '*', '/*')) for l in fb.splitlines()):
        return False, 'frameworks-base.diff has no added (+) code line refusing --update_package'
    c = code_lines(need(root, PROBE))
    body = sh_function(c, 'clean_oad')
    if not body:
        return False, 'clean_oad is missing or empty'
    for l in body:
        if re.match(r'^\s*(return|exit)\b', l):
            return False, 'clean_oad returns unconditionally: ' + l.strip()[:40]
    ri = next((i for i, l in enumerate(body) if re.match(r'^\s*rm\s+-rf\s', l)), None)
    if ri is None:
        return False, 'clean_oad has no real "rm -rf" command'
    if not any(re.match(r'^\s*for\s', l) for l in body[:ri]) or not any(re.match(r'^\s*done\b', l) for l in body[ri:]):
        return False, 'clean_oad: rm -rf is not inside the for loop over the update files'
    br = sh_branches(c)
    for b in ('booted', 'down'):
        if not any(l.strip() == 'clean_oad' for l in br.get(b, [])):
            return False, 'clean_oad is not run in %s)' % b
    return True, ''


def selinux(root):
    t = need(root, 'tools/aosp/patches/system-core.diff')
    plus = [l for l in t.splitlines() if l.startswith('+') and not l.startswith('+++')]
    good = [l for l in plus if re.match(r'^\+\s*"-DALLOW_PERMISSIVE_SELINUX=1",', l)]
    if len(good) < 2:
        return False, 'system-core.diff adds %d live "-DALLOW_PERMISSIVE_SELINUX=1" lines (want 2)' % len(good)
    if any('ALLOW_PERMISSIVE_SELINUX=0' in l for l in plus):
        return False, 'system-core.diff adds ALLOW_PERMISSIVE_SELINUX=0'
    return True, ''


BAD_NAMES = ['adb_keys*', 'WifiConfigStore*', '*.keystore', '*.pem', '*.p12', '*.jks', '*.pk8', '*.key',
             '*tvcertificate*', 'keybin*', '*factory*dump*', '*.pfx']


def no_device_data(root):
    bad = []
    for sub in (DEV, 'docs/release'):
        base = os.path.join(root, sub)
        if sub == DEV and not os.path.isdir(base):
            return False, DEV + ' missing'
        for d, _, files in os.walk(base):
            for f in files:
                if any(fnmatch.fnmatch(f.lower(), p.lower()) for p in BAD_NAMES):
                    bad.append(os.path.relpath(os.path.join(d, f), root))
    if bad:
        return False, 'forbidden file names: ' + ', '.join(sorted(bad))
    return True, ''


def optional_downloads(root):
    files = ['tools/aosp/patch-vava-apks.sh']
    base = os.path.join(root, DEV)
    for d, _, fs in os.walk(base):
        if os.sep + 'prebuilt' in d + os.sep and os.path.join(base, 'prebuilt') in d:
            continue
        for f in fs:
            if f.endswith(('.mk', '.bp')):
                files.append(os.path.relpath(os.path.join(d, f), root))
    bad = []
    for rel in files:
        t = read(root, rel)
        if t is None:
            continue
        for ln in code_lines(t):
            if '//' in ln and rel.endswith('.bp'):
                ln = ln.split('//', 1)[0]
            if re.search(r'aptoide', ln, re.I):
                bad.append('%s: %s' % (rel, ln.strip()[:50]))
            for m in re.finditer(r'(\w*Projectivy\w*)', ln):
                if m.group(1) != 'ProjectivyInputs':
                    bad.append('%s: %s' % (rel, m.group(1)))
    if bad:
        return False, 'in the image build: ' + '; '.join(bad)
    return True, ''


def no_toolbox_in_image(root):
    # ChromaToolbox needs network ADB (127.0.0.1:5555), off in release builds; it only ships as the A9 stick APK.
    bad = []
    for rel in ('tools/aosp/build.sh',) + tuple(
            os.path.relpath(os.path.join(d, f), root)
            for d, _, fs in os.walk(os.path.join(root, DEV)) for f in fs
            if f.endswith(('.mk', '.bp')) and os.sep + 'ChromaToolbox' not in d):
        t = read(root, rel)
        if t is None:
            continue
        for ln in code_lines(t):
            if re.search(r'ChromaToolbox', ln):
                bad.append('%s: %s' % (rel, ln.strip()[:50]))
    if os.path.isdir(os.path.join(root, DEV, 'apps', 'ChromaToolbox')):
        bad.append(DEV + '/apps/ChromaToolbox exists')
    if bad:
        return False, 'Toolbox in the Android 13 image: ' + '; '.join(bad)
    return True, ''


def adb_secure_wins(root):
    # VAVA's vendor/build.prop says ro.adb.secure=0 and is read after /system/build.prop: only /product's, read last,
    # makes a release ask on the screen before a computer can debug (found on the device 2026-12-20).
    c = [l.strip() for l in code_lines(need(root, MK))]
    want = ['ifeq ($(TARGET_BUILD_VARIANT),user)', 'PRODUCT_PRODUCT_PROPERTIES += ro.adb.secure=1', 'endif']
    at = [i for i, l in enumerate(c) if 'ro.adb.secure' in l]
    if len(at) != 1 or c[at[0] - 1:at[0] + 2] != want:
        return False, '%s must set ro.adb.secure=1 once, in PRODUCT_PRODUCT_PROPERTIES, for user builds' % MK
    return True, ''


def no_provision_home(root):
    # AOSP's TvProvision stub is a HOME activity of priority 3, the same as Prism's SetupActivity: Android then shows
    # a home chooser ("Use com.android.tv.provision as Home"). chroma_slim (device/chroma/Android.mk) must keep it out.
    t = need(root, DEV + '/Android.mk')
    lines = code_lines(t)
    mods, on = [], False
    for ln in lines:
        if re.match(r'^\s*LOCAL_OVERRIDES_MODULES\s*:?=', ln):
            on = True
            ln = ln.split('=', 1)[1]
        if on:
            mods += ln.replace('\\', ' ').split()
            if not ln.rstrip().endswith('\\'):
                on = False
    miss = [m for m in ('TvProvision', 'privapp_whitelist_com.android.tv.provision') if m not in mods]
    if miss:
        return False, 'not in LOCAL_OVERRIDES_MODULES of %s/Android.mk: %s (the TV setup stub is a second Home)' % (
            DEV, ', '.join(miss))
    return True, ''


def pack_release(root):
    try:
        tree = ast.parse(need(root, 'tools/pack-usb.py'))
    except SyntaxError as e:
        return False, 'pack-usb.py does not parse: %s' % e
    release_def = boot_if = disarm = boot_const = fb_pack = False
    for n in ast.walk(tree):
        if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'release' for t in n.targets):
            v = n.value
            if (isinstance(v, ast.Compare) and isinstance(v.left, ast.Constant) and v.left.value == '--release'
                    and isinstance(v.ops[0], ast.In)):
                release_def = True
        if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'BOOT_RELEASE' for t in n.targets):
            if 'boot-release.img' in ast.dump(n.value):
                boot_const = True
        if isinstance(n, ast.IfExp) and isinstance(n.test, ast.Name) and n.test.id == 'release' \
                and isinstance(n.body, ast.Name) and n.body.id == 'BOOT_RELEASE':
            boot_if = True
        if isinstance(n, ast.List):
            vals = [e.value for e in n.elts if isinstance(e, ast.Constant)]
            if '--parts=system,boot' in vals and '--disarm' in vals:
                disarm = True
        if isinstance(n, ast.Constant) and n.value == '--fallback-install':
            fb_pack = True   # 2026-12-20: chroma-ota booted sets the hook up; no stick carries the fallback lines
    miss = [k for k, v in (('release = "--release" in sys.argv', release_def),
                           ('BOOT_RELEASE = .../boot-release.img', boot_const),
                           ('boot = BOOT_RELEASE if release', boot_if),
                           ('--disarm in the mstar-pack arguments', disarm)) if not v]
    try:
        maker = code_lines(need(root, 'tools/make-release-a13.sh'))
    except Exception:  # noqa
        maker = None
        miss.append('tools/make-release-a13.sh')
    if miss:
        return False, 'pack-usb.py (code, not comments) lacks: ' + ', '.join(miss)
    # the release stick must not run the 682-byte chroma_check line on MBOOT (the hook comes from Android)
    if fb_pack:
        return False, 'pack-usb.py passes --fallback-install to mstar-pack (the hook is set up by chroma-ota booted)'
    if any('--fallback-install' in l for l in maker):
        return False, 'make-release-a13.sh passes --fallback-install (the hook is set up by chroma-ota booted)'
    return True, ''


def no_forbidden_words(root):
    bad = []
    base = os.path.join(root, DEV, 'apps')
    if os.path.isdir(base):
        for app in os.listdir(base):
            res = os.path.join(base, app, 'res')
            for d, _, files in os.walk(res):
                if not os.path.basename(d).startswith('values'):
                    continue
                for f in files:
                    if f.endswith('.xml'):
                        bad.append(os.path.join(d, f))
    for rel in ('docs/README-USB.txt', 'docs/README-USB-16.txt', 'docs/release/NOTICE', 'docs/release/NOTICE.no-kernel'):
        if os.path.isfile(os.path.join(root, rel)):
            bad.append(os.path.join(root, rel))
    hit = []
    for p in bad:
        with open(p, encoding='utf-8', errors='replace') as fh:
            if re.search(r'eshare|\bWPS\b', fh.read(), re.I):
                hit.append(os.path.relpath(p, root))
    if hit:
        return False, 'eShare/WPS in: ' + ', '.join(sorted(hit))
    return True, ''


NOTICE = 'docs/release/NOTICE'
NOTICE_NK = 'docs/release/NOTICE.no-kernel'
REPO_URL = 'https://github.com/nipmarsh/VavaChroma/issues'


def notice(root):
    full, nk = read(root, NOTICE), read(root, NOTICE_NK)
    for name, t in ((NOTICE, full), (NOTICE_NK, nk)):
        if t is None:
            return False, name + ' missing'
        if 'GPL' not in t or 'source' not in t.lower() or REPO_URL not in t:
            return False, name + ' lacks "GPL", "source" or the offer address ' + REPO_URL
        if re.search(r'eshare|\bWPS\b', t, re.I):
            return False, name + ' mentions eShare/WPS'
    if '4.9.118' not in full or not re.search(r"VAVA'?s? to provide|VAVA is responsible", full, re.I) \
            or not re.search(r"we (do not|don't) have it", full, re.I):
        return False, NOTICE + ' must name kernel 4.9.118, say its source is VAVA\'s to provide and that we do not have it'
    if re.search(r'we will (send|provide)[^.]*kernel|kernel[^.]*we will (send|provide)', full, re.I):
        return False, NOTICE + ' promises kernel source we do not have'
    if '4.9.118' in nk or re.search(r'kernel', nk, re.I):
        return False, NOTICE_NK + ' must not have a kernel section'
    mk = code_lines(need(root, 'tools/make-release-a13.sh'))
    zips = [l for l in mk if re.search(r'(^|[\s(;&|])zip\s+-\w+.*\bNOTICE\b', l)]
    if not zips:
        return False, 'make-release-a13.sh does not add NOTICE to the zip (in code)'
    # User 2026-12-17 (Q36 reversed): the public zip ships boot-release.img; VAVA's stock boot cannot start A13
    if not any(re.search(r'(^|;)\s*NOKERNEL=\s*$', l) for l in mk) or any(re.search(r'(^|;)\s*NOKERNEL=1\s*$', l) for l in mk) \
            or not any('--no-kernel)' in l and 'NOKERNEL=1' in l for l in mk) \
            or not any('NOTICE.no-kernel' in l and 'NOKERNEL' in l for l in mk):
        return False, 'make-release-a13.sh must ship the kernel by default (NOKERNEL= empty; --no-kernel sets NOKERNEL=1, NOTICE.no-kernel)'
    return True, ''


OTA_PUB = DEV + '/prebuilt/ota-pub.bin'
OTA_RC = DEV + '/prebuilt/chroma-ota.rc'
OTA_C = 'tools/ota/chroma-ota.c'
OTA_RB = 'tools/ota/ota-rollback.bin'
OTA_RB_IMAGE = DEV + '/prebuilt/ota-rollback.bin'
# sha256 of the THROWAWAY TEST public key of the fixtures (Prism OtaFixtures.PUB, test_chroma_ota.FIXTURE_PUB,
# ad61f499...c2e42509): its private half was deleted, so a release holding it could never be updated.
OTA_TEST_KEY_SHA256 = 'ee30a280bfd145d627f835d97484ee37c9e0eab58aa11c147354e10065da131f'
OTA_CMDS = ('stage', 'apply', 'clear', 'erase')


def read_bytes(root, rel):
    p = os.path.join(root, rel)
    if not os.path.isfile(p):
        raise FileNotFoundError(rel + ' missing')
    with open(p, 'rb') as f:
        return f.read()


def ota_key(root):
    k = read_bytes(root, OTA_PUB)
    if len(k) != 32:
        return False, '%s is %d bytes (want a 32-byte Ed25519 public key)' % (OTA_PUB, len(k))
    if hashlib.sha256(k).hexdigest() == OTA_TEST_KEY_SHA256:
        return False, '%s is still the throwaway test key: put the real OTA public key in (Task 13)' % OTA_PUB
    return True, ''


def rc_services(text):
    """service name -> (command, [option lines]) of an .rc text (comments removed)."""
    svc, cur = {}, None
    for ln in code_lines(text):
        m = re.match(r'^service\s+(\S+)\s+(.*\S)\s*$', ln)
        if m:
            cur = svc[m.group(1)] = (m.group(2), [])
        elif ln.strip() and not ln[0].isspace():
            cur = None
        elif cur is not None and ln.strip():
            cur[1].append(ln.strip())
    return svc


def ota_guards(root):
    rc = need(root, OTA_RC)
    svc = rc_services(rc)
    want = {'chroma-ota-' + c: '/system/bin/chroma-ota ' + c for c in OTA_CMDS}
    if set(svc) != set(want):
        return False, 'chroma-ota.rc services are %s, want exactly %s' % (sorted(svc), sorted(want))
    for name, (cmd, opts) in sorted(svc.items()):
        if cmd != want[name]:
            return False, '%s runs "%s", want "%s"' % (name, cmd, want[name])
        if 'disabled' not in opts or 'oneshot' not in opts:
            return False, '%s is not "disabled" and "oneshot"' % name
        if any(re.match(r'^(class|critical|restart_period)\b', o) for o in opts):
            return False, '%s starts by itself or restarts: %s' % (name, [o for o in opts if not o.startswith(('user', 'group', 'seclabel'))])
    starts = [(h, b) for h, b in rc_blocks(rc) if any(l.startswith('start ') for l in b)]
    for c in OTA_CMDS:
        if not any(h == 'on property:sys.chroma.ota=' + c and b == ['start chroma-ota-' + c] for h, b in starts):
            return False, 'chroma-ota.rc has no "on property:sys.chroma.ota=%s" that only starts chroma-ota-%s' % (c, c)
    if len(starts) != len(OTA_CMDS):
        return False, 'chroma-ota.rc starts its services from other triggers too: %s' % [h for h, _ in starts]
    if any(re.search(r'\bctl\.', l) for l in code_lines(rc)):
        return False, 'chroma-ota.rc sends init control messages (ctl.*)'
    # nothing else in the device dir starts the helper's services (rc start, setprop ctl.start, start from a script)
    base = os.path.join(root, DEV)
    for d, _, fs in os.walk(base):
        if os.path.join(base, 'prebuilt', 'vava9') in d:
            continue
        for f in fs:
            rel = os.path.relpath(os.path.join(d, f), root)
            if rel == OTA_RC or not f.endswith(('.rc', '.sh', '.mk', '.prop')):
                continue
            for l in code_lines(read(root, rel) or ''):
                if re.search(r'chroma-ota-(stage|apply|clear|erase)\b|sys\.chroma\.ota\s*[= ]', l):
                    return False, '%s starts or triggers the OTA helper: %s' % (rel, l.strip()[:70])
    c = code_lines(need(root, PROBE))
    body = sh_function(c, 'clean_oad')
    allow = sh_function(c, 'oad_allowed')
    if not body or not allow:
        return False, 'chroma-probe.sh lacks clean_oad or oad_allowed'
    allow = [l for l in allow if l.strip()]
    for l in allow:
        if re.match(r'^\s*return\b', l) or any(m != 'return 1' for m in re.findall(r'\breturn\b(?:\s+\S+)?', l)):
            return False, 'oad_allowed may say yes before its checks: ' + l.strip()[:60]
    if not any(re.search(r'\bA=/data/chroma/ota/oad-allow\b', l) for l in allow) \
            or not any(re.search(r'h=\$\(sha256sum \$U/MTKUpgrade\.bin\b', l) for l in allow) \
            or not any(re.match(r'^\s*\[ \$n = 1 \] \|\| return 1\s*$', l) for l in allow) \
            or not re.match(r'''^\s*cut -d ' ' -f 1 \$A \| grep -q -x "\$h"\s*$''', allow[-1]):
        return False, ('oad_allowed does not end by checking that MTKUpgrade.bin, the only file, has its sha256 in '
                       '/data/chroma/ota/oad-allow')
    if not any(re.match(r'^\s*oad_allowed\s*&&', l) for l in body):
        return False, 'clean_oad does not use oad_allowed'
    for l in body:
        if re.search(r'\breturn\b', l) and not re.match(r'^\s*\[ -d \$U \] \|\| return\s*$', l) \
                and not GATE_INLINE.search(l) and not re.match(r'^\s*oad_allowed\s*&&', l):
            return False, 'clean_oad keeps the folder without the oad-allow check (release builds): ' + l.strip()[:60]
    src = need(root, OTA_C)
    bad = [w for w in ('RecoverySystem', 'otaPath', '--update_package') if w in src]
    if bad:
        return False, '%s contains %s' % (OTA_C, ', '.join(bad))
    if read_bytes(root, OTA_RB) != read_bytes(root, OTA_RB_IMAGE):
        return False, '%s differs from %s (copy it again)' % (OTA_RB_IMAGE, OTA_RB)
    mk = code_lines(need(root, MK))
    if not any(re.match(r'^\s*PRODUCT_PACKAGES\s*\+=\s*chroma-ota\s*$', l) for l in mk):
        return False, 'chroma_tv_arm.mk does not install the chroma-ota module'
    bp = need(root, os.path.join(os.path.dirname(MK), 'Android.bp'))
    # One chroma-ota module (soong_config chroma.a16 picks the 16 build); a 13 release takes the default, prebuilt/chroma-ota.
    if not (re.search(r'soong_config_module_type\s*\{\s*name:\s*"chroma_ota_prebuilt_binary",\s*'
                      r'module_type:\s*"cc_prebuilt_binary"', bp)
            and re.search(r'chroma_ota_prebuilt_binary\s*\{\s*name:\s*"chroma-ota",[^}]*?conditions_default:\s*\{\s*'
                          r'srcs:\s*\["prebuilt/chroma-ota"\]', bp)):
        return False, 'Android.bp has no chroma-ota prebuilt binary from prebuilt/chroma-ota'
    for src_f, dst in (('chroma-ota.rc', '$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-ota.rc'),
                       ('ota-pub.bin', '$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/ota-pub.bin'),
                       ('ota-rollback.bin', '$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/ota-rollback.bin')):
        pair = 'device/chroma/prebuilt/%s:%s' % (src_f, dst)
        if not any(re.match(r'^\s*' + re.escape(pair) + r'(\s|\\|$)', l) for l in mk):
            return False, 'chroma_tv_arm.mk does not copy ' + pair
    return True, ''


def fallback_hook(root):
    """The boot-failure hook is set up from Android (2026-12-20): chroma-ota booted runs hook_install, which knows
    the stock bootcmd (STOCK_BOOTCMD) and saves with env_save_hook; the release stick has no fallback lines."""
    src = need(root, OTA_C)
    if 'static const char STOCK_BOOTCMD[]' not in src:
        return False, '%s has no STOCK_BOOTCMD' % OTA_C
    if not re.search(r'static void hook_install\(void\) \{[^\0]*?env_save_hook\(', src):
        return False, '%s has no hook_install saving with env_save_hook' % OTA_C
    try:
        start = src.index('static int cmd_booted(void) {')
        body = src[start:src.index('\n}\n', start)]
    except ValueError:
        return False, '%s has no cmd_booted' % OTA_C
    calls = [l for l in code_lines(body, '//') if re.match(r'^\s*hook_install\(\);\s*$', l)]
    if len(calls) != 1:
        return False, 'cmd_booted does not call hook_install() exactly once'
    return True, ''


OTA_PREBUILT = DEV + '/prebuilt/chroma-ota'
OTA_SOURCES = ['tools/ota/chroma-ota.c', 'tools/ota/ota-env.c', 'tools/ota/ota-env.h', 'tools/ota/ota-manifest.c',
               'tools/ota/ota-manifest.h', 'tools/ota/tweetnacl.c']
OTA_HOOK_MARK = b'fallback: hook installed'


def ota_prebuilt_fresh(root):
    """/system/bin/chroma-ota is the prebuilt (tools/ota/build-chroma-ota.sh), not built by AOSP: it must be at least
    as new as every source it is made from, and hold the hook install (two signed images once shipped a stale one)."""
    data = read_bytes(root, OTA_PREBUILT)
    if OTA_HOOK_MARK not in data:
        return False, '%s has no "%s": rebuild it (sh tools/ota/build-chroma-ota.sh)' % (OTA_PREBUILT, OTA_HOOK_MARK.decode())
    built = os.stat(os.path.join(root, OTA_PREBUILT)).st_mtime_ns
    for rel in OTA_SOURCES:
        p = os.path.join(root, rel)
        if not os.path.isfile(p):
            raise FileNotFoundError(rel + ' missing')
        if os.stat(p).st_mtime_ns > built:
            return False, '%s is newer than %s: rebuild it (sh tools/ota/build-chroma-ota.sh)' % (rel, OTA_PREBUILT)
    return True, ''


NETADB_WORDS = ('on', 'off')
TAKE_CHECKS = (
    r"""^\s*u=\$\(stat -c %u /data/data/org\.prism\.projector 2>/dev/null\)\s*$""",
    r'\[ -n "\$u" \] && \[ "\$u" != 0 \] && \[ ! -L \$TOOL/in \] && \[ -d \$TOOL/in \] && \[ -f \$f \] && \[ ! -L \$f \]',
    r"""s=\$\(stat -c '%u %a %h %s %Y' \$f 2>/dev/null\)""",
    r'\[ "\$1" = "\$u" \] && \[ "\$2" = 600 \] && \[ "\$3" = 1 \] && \[ "\$4" -le 16 \]',
    r'\[ "\$4" = \$\(\( \$\{#want\} \+ 1 \)\) \] && \[ "\$5" -ge \$\(\( now - 300 \)\) \]',
    r'\[ "\$5" -le \$\(\( now \+ 60 \)\) \] && \[ "\$\(cat \$f 2>/dev/null\)" = "\$want" \]',
    r'^\s*rm -f \$f\s*$',
)


def netadb_guards(root):
    """Toolbox > Network debugging (release builds) runs only what Prism asks for through a checked request file:
    chroma-probe.sh netadb on|off takes the request first, refuses "on" unless Android's own debugging switch is on,
    then sets only the non-persistent TCP port (never ro.adb.secure, never keys); init starts it only from Prism's
    doorbell; every release start clears the saved debugging choice."""
    c = code_lines(need(root, PROBE))
    br = sh_branches(c)
    if set(br) != {'early', 'booted', 'down', 'netadb'}:
        return False, 'chroma-probe.sh branches are %s, want early, booted, down, netadb' % sorted(br)
    if [l.strip() for l in br['netadb'] if l.strip()] != ['netadb "$2"']:
        return False, 'netadb) must only run netadb "$2": %r' % br['netadb']
    body = sh_function(c, 'netadb')
    take = sh_function(c, 'take_tool_request')
    if not body or not take:
        return False, 'chroma-probe.sh lacks netadb() or take_tool_request()'
    lines = [l.strip() for l in body if l.strip()]

    def at(pattern):
        for i, l in enumerate(lines):
            if re.search(pattern, l):
                return i
        return -1
    gate = at(r'^if \[ "\$DEBUG" = 1 \]; then log "[^"]*"; return 0; fi$')
    words = at(r'^case "\$1" in on\|off\) ;; \*\) log "[^"]*"; return 1 ;; esac$')
    taken = at(r'^take_tool_request "netadb-\$1" \|\| return 1$')
    if not (0 <= gate < words < taken):
        return False, 'netadb() must return on test builds, refuse other words, then take the request, in that order'
    adb = [i for i, l in enumerate(lines) if ADB_RE.search(l) or re.search(r'\bsetprop\b', l)]
    first_adb = [i for i in adb if i > 0]
    if sorted(lines[i] for i in first_adb) != sorted(NETADB_ADB_LINES):
        return False, 'netadb() sets %r, want exactly %r' % ([lines[i] for i in first_adb], NETADB_ADB_LINES)
    if lines[0] != 'setprop sys.chroma.tool idle':
        return False, 'netadb() must first set the doorbell back to idle'
    if min(first_adb) < taken:
        return False, 'netadb() sets a debugging property before take_tool_request'
    on = at(r'^if \[ "\$1" = on \]; then$')
    check = at(r'^if \[ "\$\(settings get global adb_enabled 2>/dev/null\)" != 1 \]; then$')
    port = lines.index('setprop service.adb.tcp.port 5555')
    if not (taken < on < check < port) or 'return 1' not in lines[check:port]:
        return False, 'netadb on must refuse (return 1) unless Global adb_enabled is 1, before setting port 5555'
    for l in lines[taken + 1:]:
        if re.search(r'\b(eval|exec|sh)\b|\$\(cat|\$2|\$@|\$\*', l) \
                or ('$1' in l and not re.match(r'^if \[ "\$1" = on \]; then$', l)):
            return False, 'netadb() uses its argument or other input after the checks: ' + l[:60]
    tk = '\n'.join(take)
    for pat in TAKE_CHECKS:
        if not re.search(pat, tk, re.M):
            return False, 'take_tool_request() lacks the check /%s/' % pat
    if not re.search(r'^\s*\[ \$ok = 1 \]\s*$', take[-1]):
        return False, 'take_tool_request() must end with [ $ok = 1 ]'
    ok_sets = [l for l in take if re.search(r'\bok=1\b', l)]
    if len(ok_sets) != 1:
        return False, 'take_tool_request() sets ok=1 more than once'
    calls = [l for l in c if re.search(r'(^|[\s;&|(])take_tool_request\b', l)
             and not l.startswith('take_tool_request()')]
    if calls != [l for l in body if 'take_tool_request' in l]:
        return False, 'take_tool_request is called outside netadb()'
    ncalls = [l.strip() for l in c if re.search(r'(^|[\s;&|(])netadb\s', l)]
    if ncalls != ['netadb "$2"']:
        return False, 'netadb is called outside its branch: %r' % ncalls
    lock = sh_function(c, 'lock_chroma_dir') or []
    if not any(re.match(r'^\s*\[ "\$e" = \$TOOL \] && continue\b', l) for l in lock):
        return False, 'lock_chroma_dir would lock /data/chroma/tool (Prism could not write its request)'
    if 'TOOL=/data/chroma/tool' not in [l.strip() for l in c]:
        return False, 'TOOL is not /data/chroma/tool'
    # init: the two services, started only by Prism's doorbell
    rc = need(root, RC)
    svc = rc_services(rc)
    for w in NETADB_WORDS:
        name = 'chroma-netadb-' + w
        if name not in svc:
            return False, 'chroma-probe.rc has no service ' + name
        cmd, opts = svc[name]
        if cmd != '/system/bin/sh /system/etc/chroma-probe.sh netadb ' + w:
            return False, '%s runs "%s"' % (name, cmd)
        if 'disabled' not in opts or 'oneshot' not in opts:
            return False, '%s is not "disabled" and "oneshot"' % name
        if any(re.match(r'^(class|critical|restart_period)\b', o) for o in opts):
            return False, '%s starts by itself or restarts' % name
        if not any(h == 'on property:sys.chroma.tool=netadb-' + w and b == ['start ' + name] for h, b in rc_blocks(rc)):
            return False, 'chroma-probe.rc has no "on property:sys.chroma.tool=netadb-%s" that only starts %s' % (w, name)
    for h, b in rc_blocks(rc):         # the only blocks that name the services or the doorbell are those two
        if any(re.search(r'chroma-netadb|sys\.chroma\.tool', l) for l in [h] + b) and not any(
                h == 'on property:sys.chroma.tool=netadb-' + w and b == ['start chroma-netadb-' + w] for w in NETADB_WORDS):
            return False, 'chroma-probe.rc starts or triggers network debugging from "%s"' % h
    base = os.path.join(root, DEV)
    for d, _, fs in os.walk(base):
        if os.path.join(base, 'prebuilt', 'vava9') in d:
            continue
        for f in fs:
            rel = os.path.relpath(os.path.join(d, f), root)
            if not f.endswith(('.rc', '.sh', '.mk', '.prop')):
                continue
            for l in code_lines(read(root, rel) or ''):
                s = l.strip()
                if rel == RC and (s in ('start chroma-netadb-on', 'start chroma-netadb-off')
                                  or s.startswith('service chroma-netadb-')
                                  or s in ('on property:sys.chroma.tool=netadb-on', 'on property:sys.chroma.tool=netadb-off')):
                    continue
                if rel == PROBE and s in ('netadb "$2"', 'setprop sys.chroma.tool idle'):
                    continue
                if re.search(r'chroma-netadb|sys\.chroma\.tool', s):
                    return False, '%s starts or triggers network debugging: %s' % (rel, s[:70])
    if not any(h == RC_RESET_HEAD and set(RC_RESET_LINES) <= set(b) for h, b in rc_blocks(rc)):
        return False, 'chroma-probe.rc does not clear the saved debugging choice at every release start (%s)' % RC_RESET_HEAD
    return True, ''


BOOT_RECIPE = 'tools/bootlog/build-boot-release.sh'
STARTER = 'tools/bootlog/starter.c'
HB_LOOP = 'for (int s = 0; s < HB_SECONDS; s++) {'


def c_function(src, head):
    """body of the C function whose definition line starts with head (up to its closing brace at column 0)"""
    i = src.find('\n' + head)
    if i < 0:
        return None
    j = src.find('\n}\n', i)
    return src[i:j + 3] if j >= 0 else None


def release_boot_logger(root):
    """User decision 2026-12-20 ("option 1"): the release boot is the logger starter that started Android 13 on the
    device, not the -DNO_LOG one that never did. It keeps the kernel log and heartbeat of the first minutes on
    /cache; the heartbeat must end (HB_SECONDS rounds, at most LOG_SECONDS), so the eMMC is not written every second
    for the whole session."""
    sh = [l for l in code_lines(need(root, BOOT_RECIPE)) if l.strip()]
    cc = [l for l in sh if re.match(r'^\s*zig cc\b', l)]
    if len(cc) != 1:
        return False, '%s must build the starter with exactly one zig cc line' % BOOT_RECIPE
    if any('NO_LOG' in l for l in sh):
        return False, '%s builds -DNO_LOG: that starter never started Android 13 on the device' % BOOT_RECIPE
    m = re.findall(r'(?<!\S)-DHB_SECONDS=(\d+)(?!\S)', cc[0])
    if len(m) != 1:
        return False, '%s does not bound the heartbeat (-DHB_SECONDS=N)' % BOOT_RECIPE
    src = re.sub(r'/\*.*?\*/', '', need(root, STARTER), flags=re.S)
    src = re.sub(r'//[^\n]*', '', src)
    ls = re.search(r'^#define LOG_SECONDS (\d+)\s*$', src, re.M)
    if not ls:
        return False, '%s has no #define LOG_SECONDS' % STARTER
    if not 0 < int(m[0]) <= int(ls.group(1)):
        return False, 'HB_SECONDS=%s: the heartbeat must end within the boot log (1..%s)' % (m[0], ls.group(1))
    hb = c_function(src, 'static void heartbeat(')
    if not hb:
        return False, '%s has no heartbeat()' % STARTER
    if hb.count(HB_LOOP) != 1:
        return False, 'heartbeat() is not one loop bounded by HB_SECONDS (%s)' % HB_LOOP
    if re.search(r'for\s*\(\s*;\s*;\s*\)|while\s*\(\s*(1|true)\s*\)|\bgoto\b', hb):
        return False, 'heartbeat() has an endless loop'
    if not re.search(r'_exit\(0\);\s*\}\s*$', hb):
        return False, 'heartbeat() does not end with _exit(0) after its loop'
    return True, ''


RULES = [user_variant, release_key_path, adb_gated, debug_only_probe, netadb_guards, update_guards, selinux, no_device_data,
         optional_downloads, no_toolbox_in_image, pack_release, no_forbidden_words, notice, ota_key, ota_guards, fallback_hook,
         ota_prebuilt_fresh, no_provision_home, release_boot_logger, adb_secure_wins]


# SHA-256 of the current release boot image (tools/bootlog/build-boot-release.sh). Update it when starter.c,
# mkboot.py or the kernel in the boot image changes.
# 2026-12-20: the logger build (-DHB_SECONDS=180), byte-identical to boot-log7-prerel.img, the boot that started the
# release system on the device. The -DNO_LOG image (352fb242..., kept as boot-release-nolog.img) never started it.
RELEASE_BOOT_SHA256 = '2c055b0069705909067a2220364b284bd5b576a2a4ab9070b53ebe5108950db7'
# Android 16 (version 2): build-boot-release.sh with CHROMA_ANDROID=16, the boot of every 2.x update (boot-a16-log.img).
RELEASE_BOOT16_SHA256 = '23023164c474db035959491aa23b90a329bc084e36824396df5f1a3a0a362537'


# SHA-256 of the gzip ramdisk inside it (our part, built from tools/bootlog). Someone building the release from a
# projector whose VAVA kernel differs gets another whole-image checksum but must get this ramdisk byte for byte
# (CHROMA_OWN_KERNEL=1, see the README's "Make your own release").
RELEASE_RAMDISK_SHA256 = 'db972e5a09aaa8935dbe2208941d3f5eeea6d2d51829a2634e363d0702322e41'
RELEASE_RAMDISK16_SHA256 = '6df2dbeade2da5f7b03b6bfb812400d8dbd9897859908e32ea2fb3eda507fd6d'


def check_boot_image(path, pin=True, own_kernel=False, android='13'):
    """Failures for a boot image that must be the release one: ramdisk present, boot logger inside (the -DNO_LOG
    starter never started Android 13 on the device, 2026-12-20). own_kernel: the kernel may differ from the
    release's, the ramdisk may not. android: '13' or '16', which release's starter is expected."""
    want_boot, want_rd = ((RELEASE_BOOT16_SHA256, RELEASE_RAMDISK16_SHA256) if android == '16'
                          else (RELEASE_BOOT_SHA256, RELEASE_RAMDISK_SHA256))
    with open(path, 'rb') as fh:
        d = fh.read()
    if pin and not own_kernel and hashlib.sha256(d).hexdigest() != want_boot:
        return ['SHA-256 is not the known release boot image (update RELEASE_BOOT_SHA256 in check-release.py if the '
                'recipe changed on purpose; CHROMA_OWN_KERNEL=1 if your projector\'s VAVA kernel differs)']
    if d[:8] != b'ANDROID!':
        return ['not an Android boot image']
    ks, _, rs, _, _, _, _, ps = struct.unpack('<8I', d[8:40])
    if rs == 0:
        return ['no ramdisk: VAVA stock boot cannot start Android 13']
    off = ps + ((ks + ps - 1) // ps) * ps
    if pin and own_kernel and hashlib.sha256(d[off:off + rs]).hexdigest() != want_rd:
        return ['the ramdisk is not the release one (built with other sources or options than '
                'tools/bootlog/build-boot-release.sh)']
    try:
        rd = gzip.decompress(d[off:off + rs])
    except Exception as e:  # noqa
        return ['ramdisk does not unpack: %s' % e]
    fails = []
    if b'chroma-boot.log' not in rd or b'chroma-heartbeat.log' not in rd:
        fails.append('no boot logger inside (built with -DNO_LOG?): that starter never started Android 13')
    if b'init' not in rd:
        fails.append('no init in the ramdisk')
    return fails


def check_build_prop(text, listing):
    """Image rules on the signed build's SYSTEM/build.prop text and a file listing (unzip -l text).
    Returns a list of failure strings (empty = OK)."""
    props = {}
    for ln in text.splitlines():
        if '=' in ln and not ln.lstrip().startswith('#'):
            k, v = ln.split('=', 1)
            props[k.strip()] = v.strip()
    fails = []

    def want(k, v):
        if props.get(k) != v:
            fails.append('%s=%s (want %s)' % (k, props.get(k), v))
    want('ro.build.type', 'user')
    want('ro.build.tags', 'release-keys')
    want('ro.debuggable', '0')
    want('ro.adb.secure', '1')
    # Android 13 writes only ro.system.build.fingerprint in system/build.prop; ro.build.fingerprint is made at start
    fp = props.get('ro.build.fingerprint') or props.get('ro.system.build.fingerprint', '')
    if not fp.endswith('release-keys'):
        fails.append('fingerprint does not end in release-keys')
    if 'dev-keys' in props.get('ro.build.display.id', ''):
        fails.append('ro.build.display.id contains dev-keys')
    for ln in listing.splitlines():
        f = ln.split()[-1] if ln.split() else ''
        if f and not f.endswith('/') and f.rsplit('/', 1)[-1] == 'su':
            fails.append('su present: ' + f)
        if f and ('/TvProvision/' in f or f.endswith('/TvProvision') or f.endswith('com.android.tv.provision.xml')):
            fails.append('TvProvision present (a second Home next to Prism): ' + f)
        if f and re.search(r'/chroma-a16-(eth|logkmsg)\.', f):
            fails.append('Android 16 bring-up helper present (test builds only): ' + f)
    return fails


def main(argv):
    if argv[:1] == ['--image-check']:    # BUILD_PROP LISTING (sidecars of tools/aosp/sign-release.sh)
        f = check_build_prop(open(argv[1]).read(), open(argv[2]).read())
        print('\n'.join('IMAGE FAIL: ' + x for x in f) or 'RELEASE IMAGE CHECK OK')
        return 1 if f else 0
    if argv[:1] == ['--boot-check']:     # BOOT_IMG [13|16]
        f = check_boot_image(argv[1], own_kernel=os.environ.get('CHROMA_OWN_KERNEL') == '1',
                             android=argv[2] if len(argv) > 2 else '13')
        print('\n'.join('BOOT FAIL: ' + x for x in f) or 'BOOT IMAGE OK')
        return 1 if f else 0
    root = ROOT_DEFAULT
    if '--root' in argv:
        root = argv[argv.index('--root') + 1]
    bad = 0
    for r in RULES:
        try:
            ok, why = r(root)
        except FileNotFoundError as e:
            ok, why = False, str(e)
        if ok:
            print('OK   ' + r.__name__)
        else:
            bad += 1
            print('FAIL %s: %s' % (r.__name__, why))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
