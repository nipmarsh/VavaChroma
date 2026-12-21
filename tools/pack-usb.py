#!/usr/bin/env python3
"""Pack an Android 13 test build into MstarUpgrade.bin and put it on the USB key, with a progress bar
for each step (one line, redrawn in place, sized to the terminal).

usage: tools/pack-usb.py VERSION [STICK] [--release | --release-boot | --fallback-probe]   e.g. tools/pack-usb.py v5o /Volumes/CHROMAB

--release: for system-release.img from tools/aosp/sign-release.sh (VERSION "release"): boot is
boot-release.img (Android 13 only: packing a 16 release needs a marked 16 release boot, not built yet),
our starter built with -DNO_LOG (mounts system read-only, records nothing).
VAVA's own boot image cannot start Android 13 (see tools/bootlog/starter.c), so boot is always written.
--release-boot: system-VERSION.img (e.g. a CHROMA_VARIANT=user build, not signed: test keys) with the release
boot, as the release installs it: the final version tried before signing, fixes still installable over ADB.

Writes system (the build) and boot (the boot logger, boot-log3.img, or boot-a16-log.img for an Android 16 system; kept until Android 13 boots for
sure), formats cache and userdata, and turns the boot fallback off (--disarm), like the earlier test
installs. A system and a boot for different Androids are refused ("mixed Android versions"). Then copies the file to the key and reads it back to compare.
"""
import os
import shutil
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import android_mix

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
G = os.environ.get('CHROMA_GSI') or '/Volumes/Data/chroma-gsi'
BOOT = G + '/a13/boot-log3.img'             # logger boot for an Android 13 system
BOOT_A16 = G + '/a13/boot-a16-log.img'      # logger boot for an Android 16 system (its starter says chroma-android=16)
BOOT_RELEASE = G + '/a13/boot-release.img'


def bar(label, done, total, extra=''):
    cols = shutil.get_terminal_size((80, 20)).columns
    p = min(100, int(done * 100 / total)) if total else 0
    w = max(10, min(50, cols // 3))
    f = p * w // 100
    t = '%s [%s%s] %3d%%  %s' % (label, '#' * f, '.' * (w - f), p, extra)
    sys.stdout.write('\r\033[K' + t[:cols - 1])
    sys.stdout.flush()


def scan_state(path):
    """(name, done, total) from the packer's progress file, or None."""
    try:
        with open(path) as f:
            k, name, d, t = f.read().split()
        return (name, int(d), int(t)) if k == 'scan' and int(t) else None
    except (OSError, ValueError):
        return None


def mb(n):
    return '{:,} / '.format(n // 1048576)


def main():
    release = '--release' in sys.argv
    relboot = '--release-boot' in sys.argv
    if relboot and (release or '--fallback-probe' in sys.argv):
        print('--release-boot is alone: not with --release or --fallback-probe')
        return 1
    probe = '--fallback-probe' in sys.argv   # test stick: chroma_check_t only (tools/mstar-pack.py --fallback-probe)
    if probe and release:
        print('--fallback-probe is for test sticks, not with --release')
        return 1
    args = [a for a in sys.argv[1:] if a not in ('--release', '--release-boot', '--fallback-probe')]
    v = args[0]
    stick = args[1] if len(args) > 1 else '/Volumes/CHROMAB'
    images = os.environ.get('CHROMA_IMAGES') or G + '/atv13'
    system = '%s/system-%s.img' % (images, v)
    if release:
        system = images + '/system-release.img'
        if not os.path.isfile(system):
            print('no system-release.img in %s (run tools/aosp/sign-release.sh)' % images)
            return 1
        newer = [f for f in os.listdir(images) if f.startswith('system-') and f.endswith('.img')
                 and f != 'system-release.img'
                 and os.path.getmtime(os.path.join(images, f)) > os.path.getmtime(system)]
        if newer:
            print('system-release.img is older than %s: sign the newest build first' % ', '.join(sorted(newer)))
            return 1
    out = '%s/usb-%s%s' % (images, v, '' if release else '-relboot' if relboot else '-log3')
    if not os.path.isfile(system):
        print('no %s' % system)
        return 1
    try:
        sys_a = android_mix.system_android(system)
    except RuntimeError as e:
        print('cannot tell which Android %s is for: %s' % (system, e))
        return 1
    boot = BOOT_RELEASE if release else BOOT_A16 if sys_a == '16' else BOOT
    if relboot:
        boot = BOOT_RELEASE
    if os.environ.get('CHROMA_BOOT'):   # test sticks only: another logger boot (e.g. boot-a16-usblog.img)
        if release or relboot:
            print('CHROMA_BOOT is for test sticks, not with --release or --release-boot')
            return 1
        boot = os.environ['CHROMA_BOOT']
        out += '-' + os.path.basename(boot).replace('.img', '')
    if not os.path.isfile(boot):
        print('no %s' % boot)
        return 1
    try:
        err = android_mix.mixed_error(sys_a, android_mix.boot_android(boot))
    except RuntimeError as e:
        print('%s: %s' % (boot, e))
        return 1
    if err:
        print(err)
        return 1
    img = out + '/img'
    os.makedirs(img, exist_ok=True)
    srcs = [('boot.img', boot), ('system.img', system)]
    for name, src in srcs:
        link = os.path.join(img, name)
        if os.path.lexists(link):
            os.remove(link)
        os.symlink(src, link)
    binf = out + '/MstarUpgrade.bin'
    if os.path.exists(binf):
        os.remove(binf)
    sys.stdout.write('\033[?25l')
    try:
        # 1. pack: the file grows to about system + boot (+ small format images)
        want = os.path.getsize(system) + os.path.getsize(boot) + 40 * 1048576
        log = open(out + '/pack.log', 'w')
        prog = out + '/pack.progress'
        if os.path.exists(prog):
            os.remove(prog)
        env = dict(os.environ, CHROMA_PACK_PROGRESS=prog)
        p = subprocess.Popen([sys.executable, REPO + '/tools/mstar-pack.py', 'restore', binf, img,
                              '--parts=system,boot', '--format-data=' + G + '/usb-wipe', '--disarm']
                             # no --fallback-install, release included (2026-12-20): chroma-ota booted sets the
                             # boot-failure hook up from Android at the first start, so no long line runs on MBOOT
                             + (['--fallback-probe'] if probe else []),
                             stdout=log, stderr=subprocess.STDOUT, env=env)
        # mstar-pack.py first scans the big empty data image for non-zero parts (minutes, the file does not
        # grow); it reports that to CHROMA_PACK_PROGRESS and this loop draws it as its own bar
        while p.poll() is None:
            n = max([os.path.getsize(f) for f in (binf, binf + '.part') if os.path.exists(f)] or [0])   # mstar-pack writes .part first
            sc = scan_state(prog) if n == 0 else None
            if sc:
                bar('1/3 Scan ', sc[1], sc[2], '{:,} / {:,} MB {}'.format(sc[1] // 1048576, sc[2] // 1048576, sc[0]))
            else:
                bar('1/3 Pack ', min(n, want - 1), want, mb(n) + '{:,} MB'.format(want // 1048576))
            time.sleep(0.25)
        log.close()
        if p.returncode != 0:
            print('\nPACK FAILED, see ' + out + '/pack.log')
            return 1
        total = os.path.getsize(binf)
        bar('1/3 Pack ', total, total, '{:,} MB'.format(total // 1048576))
        print()
        if not os.path.isdir(stick):
            print('No USB key at ' + stick + '; the file is ' + binf)
            return 1
        # 2. copy to the key (same name, replaces the previous test file)
        dst = os.path.join(stick, 'MstarUpgrade.bin')
        done = 0
        with open(binf, 'rb') as a, open(dst, 'wb') as b:
            while True:
                c = a.read(8 * 1048576)
                if not c:
                    break
                b.write(c)
                done += len(c)
                bar('2/3 Copy ', done, total, mb(done) + '{:,} MB'.format(total // 1048576))
            b.flush()
            os.fsync(b.fileno())
        dot = os.path.join(stick, '._MstarUpgrade.bin')
        if os.path.exists(dot):
            os.remove(dot)
        subprocess.call(['sync'])
        print()
        # 3. read back from the key and compare
        subprocess.call(['purge'], stderr=subprocess.DEVNULL)  # needs root; harmless if refused
        done = 0
        with open(binf, 'rb') as a, open(dst, 'rb') as b:
            while True:
                x = a.read(8 * 1048576)
                y = b.read(8 * 1048576)
                if x != y:
                    print('\nCOMPARE FAILED at %d MB' % (done // 1048576))
                    return 1
                if not x:
                    break
                done += len(x)
                bar('3/3 Check', done, total, mb(done) + '{:,} MB'.format(total // 1048576))
        # the Toolbox goes along: its "Back up to USB" is the step before the install (README, step 4)
        apk = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'build', 'chroma-toolbox.apk')
        if os.path.exists(apk):
            shutil.copyfile(apk, os.path.join(stick, 'chroma-toolbox.apk'))
            print('\nchroma-toolbox.apk copied (for the backup before the install)')
        else:
            print('\nWARNING: build/chroma-toolbox.apk missing (sh tools/build-apk.sh): no backup tool on the stick')
        print('\nSTICK_OK: %s on %s matches (%s MB)' % (v, stick, '{:,}'.format(total // 1048576)))
        return 0
    finally:
        sys.stdout.write('\033[?25h')
        sys.stdout.flush()


if __name__ == '__main__':
    sys.exit(main())
