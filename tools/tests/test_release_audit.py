"""Release audit (tools/aosp/check-release.py), release file maker (tools/make-release-a13.sh)
and the --release check in tools/pack-usb.py. Run: python3 -m unittest tools/tests/test_release_audit.py"""
import hashlib
import importlib.util
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SCRIPT = os.path.join(REPO, 'tools/aosp/check-release.py')
FILES = ['tools/aosp/build.sh', 'tools/pack-usb.py', 'tools/aosp/patches/frameworks-base.diff',
         'tools/aosp/patches/system-core.diff', 'tools/aosp/device/chroma/chroma_tv_arm.mk',
         'tools/aosp/device/chroma/prebuilt/chroma-probe.sh', 'tools/aosp/device/chroma/prebuilt/chroma-probe.rc',
         'docs/release/NOTICE', 'docs/release/NOTICE.no-kernel', 'tools/make-release-a13.sh',
         'tools/aosp/patch-vava-apks.sh', 'docs/README-USB.txt', 'tools/aosp/device/chroma/Android.mk',
         'tools/bootlog/build-boot-release.sh', 'tools/bootlog/starter.c']
RC = 'tools/aosp/device/chroma/prebuilt/chroma-probe.rc'
BOOT_RECIPE = 'tools/bootlog/build-boot-release.sh'
STARTER = 'tools/bootlog/starter.c'
HB_LOOP = 'for (int s = 0; s < HB_SECONDS; s++) {'
MK = 'tools/aosp/device/chroma/chroma_tv_arm.mk'
PACK = 'tools/pack-usb.py'
FB = 'tools/aosp/patches/frameworks-base.diff'
SC = 'tools/aosp/patches/system-core.diff'
PROBE = 'tools/aosp/device/chroma/prebuilt/chroma-probe.sh'
OTA_PUB = 'tools/aosp/device/chroma/prebuilt/ota-pub.bin'
OTA_RC = 'tools/aosp/device/chroma/prebuilt/chroma-ota.rc'
OTA_C = 'tools/ota/chroma-ota.c'
OTA_FILES = [OTA_PUB, OTA_RC, OTA_C, 'tools/aosp/device/chroma/Android.bp', 'tools/ota/ota-rollback.bin', 'tools/aosp/device/chroma/prebuilt/ota-rollback.bin']
# rule ota_prebuilt_fresh: the prebuilt helper and its sources, copied WITH their times (shutil.copy2), read-only here
OTA_PREBUILT = 'tools/aosp/device/chroma/prebuilt/chroma-ota'
OTA_SOURCES = ['tools/ota/chroma-ota.c', 'tools/ota/ota-env.c', 'tools/ota/ota-env.h', 'tools/ota/ota-manifest.c',
               'tools/ota/ota-manifest.h', 'tools/ota/tweetnacl.c']


def copy_ota_build(t):
    """the helper's sources and prebuilt into the temp tree t with their modification times kept"""
    for f in OTA_SOURCES + [OTA_PREBUILT]:
        if os.path.isfile(os.path.join(REPO, f)):
            os.makedirs(os.path.dirname(os.path.join(t, f)), exist_ok=True)
            shutil.copy2(os.path.join(REPO, f), os.path.join(t, f))

spec = importlib.util.spec_from_file_location('check_release', SCRIPT)
cr = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cr)


_SANDBOX = []


def maker():
    """make-release-a13.sh in a copy of the repo whose OTA key is not the fixtures' test key. The real repo holds the
    test key until Task 13, so its audit (the maker's first gate) fails there on purpose; these tests cover the
    maker's later gates. test_maker_refuses_test_key checks the real repo's refusal."""
    if not _SANDBOX:
        t = tempfile.mkdtemp()
        import atexit
        atexit.register(shutil.rmtree, t, True)
        for f in FILES + OTA_FILES + ['tools/aosp/device/chroma/ota-version.txt', 'tools/aosp/device/chroma/ota-version-16.txt', 'tools/make-release-a13.sh', 'tools/config.sh', 'tools/mstar-pack.py',
                                     'tools/aosp/check-release.py', 'chroma.conf', 'tools/fallback/chroma_check.txt', 'tools/fallback/bootcmd-stock.txt']:
            if os.path.isfile(os.path.join(REPO, f)):
                os.makedirs(os.path.dirname(os.path.join(t, f)), exist_ok=True)
                shutil.copy(os.path.join(REPO, f), os.path.join(t, f))
        os.makedirs(os.path.join(t, 'tools/aosp/device/chroma/apps'), exist_ok=True)
        if not os.path.isfile(os.path.join(t, OTA_C)):
            with open(os.path.join(t, OTA_C), 'w') as f:
                f.write('/* stand-in for tools/ota/chroma-ota.c */\n')
        copy_ota_build(t)
        with open(os.path.join(t, OTA_PUB), 'wb') as f:
            f.write(bytes(range(1, 33)))
        _SANDBOX.append(t)
    return os.path.join(_SANDBOX[0], 'tools/make-release-a13.sh')


def run(root):
    p = subprocess.run([sys.executable, '-I', SCRIPT, '--root', root], capture_output=True, text=True)
    return p.returncode, p.stdout


class Audit(unittest.TestCase):
    def tree(self):
        t = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, t)
        for f in FILES:
            os.makedirs(os.path.dirname(os.path.join(t, f)), exist_ok=True)
            shutil.copy(os.path.join(REPO, f), os.path.join(t, f))
        os.makedirs(os.path.join(t, 'tools/aosp/device/chroma/apps'))
        for f in OTA_FILES:
            os.makedirs(os.path.dirname(os.path.join(t, f)), exist_ok=True)
            if os.path.isfile(os.path.join(REPO, f)):
                shutil.copy(os.path.join(REPO, f), os.path.join(t, f))
        if not os.path.isfile(os.path.join(REPO, OTA_C)):   # Task 8's helper not written yet: a clean stand-in
            with open(os.path.join(t, OTA_C), 'w') as f:
                f.write('/* stand-in for tools/ota/chroma-ota.c */\nint main(void) { return 0; }\n')
        copy_ota_build(t)
        with open(os.path.join(t, OTA_PUB), 'wb') as f:      # a key that is not the test key (the real one: Task 13)
            f.write(bytes(range(1, 33)))
        return t

    def edit(self, t, rel, fn):
        p = os.path.join(t, rel)
        with open(p) as f:
            s = f.read()
        n = fn(s)
        self.assertNotEqual(s, n)
        with open(p, 'w') as f:
            f.write(n)

    def test_repo_passes(self):
        # Until Task 13 the image holds the fixtures' test key: ota_key must FAIL, every other rule pass
        # (ota_guards too once Task 8's tools/ota/chroma-ota.c exists).
        code, out = run(REPO)
        fails = sorted(l.split()[1].rstrip(':') for l in out.splitlines() if l.startswith('FAIL'))
        expect = []
        with open(os.path.join(REPO, OTA_PUB), 'rb') as f:
            if hashlib.sha256(f.read()).hexdigest() == cr.OTA_TEST_KEY_SHA256:
                expect.append('ota_key')
        if not os.path.isfile(os.path.join(REPO, OTA_C)):
            expect.append('ota_guards')
        self.assertEqual(fails, sorted(expect), out)
        self.assertEqual(code, 1 if expect else 0, out)

    def test_temp_tree_passes(self):
        code, out = run(self.tree())
        self.assertEqual(code, 0, out)

    # ---- ota_prebuilt_fresh (temp copies only; the real prebuilt is never touched)
    def fresh_fails(self, t, why):
        code, out = run(t)
        self.assertEqual(code, 1, out)
        self.assertIn('FAIL ota_prebuilt_fresh', out)
        self.assertIn(why, out)

    def test_prebuilt_without_hook_fails(self):
        t = self.tree()
        p = os.path.join(t, OTA_PREBUILT)
        st = os.stat(p)
        with open(p, 'rb') as f:
            data = f.read()
        self.assertIn(b'fallback: hook installed', data)
        with open(p, 'wb') as f:
            f.write(data.replace(b'fallback: hook installed', b'fallback: hook INSTALLED'))
        os.utime(p, ns=(st.st_atime_ns, st.st_mtime_ns))          # same time: only the bytes differ
        self.fresh_fails(t, 'has no "fallback: hook installed"')

    def test_source_newer_than_prebuilt_fails(self):
        for rel in OTA_SOURCES:
            with self.subTest(rel):
                t = self.tree()
                built = os.stat(os.path.join(t, OTA_PREBUILT)).st_mtime_ns
                os.utime(os.path.join(t, rel), ns=(built + 10**9, built + 10**9))
                self.fresh_fails(t, rel + ' is newer than')

    def test_source_as_old_as_prebuilt_passes(self):
        t = self.tree()
        built = os.stat(os.path.join(t, OTA_PREBUILT)).st_mtime_ns
        for rel in OTA_SOURCES:
            os.utime(os.path.join(t, rel), ns=(built, built))
        self.assertIn('OK   ota_prebuilt_fresh', run(t)[1])

    def test_prebuilt_or_source_missing_fails(self):
        for rel in [OTA_PREBUILT, 'tools/ota/tweetnacl.c']:
            with self.subTest(rel):
                t = self.tree()
                os.remove(os.path.join(t, rel))
                self.fresh_fails(t, rel + ' missing')

    def test_adb_ungated_fails(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('    [ "$DEBUG" = 1 ] || exit 0\n    # crash', '    # crash', 1))
        code, out = run(t)
        self.assertEqual(code, 1)
        self.assertIn('FAIL adb_gated', out)

    def test_boot_sig_before_the_gate_fails(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('    [ "$DEBUG" = 1 ] || exit 0\n    # crash',
                                                '    (boot_sig &)\n    [ "$DEBUG" = 1 ] || exit 0\n    # crash', 1))
        self.assertIn('FAIL debug_only_probe', run(t)[1])

    def test_boot_sig_in_booted_fails(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('    clean_oad\n', '    clean_oad\n    boot_sig\n', 1))
        self.assertIn('FAIL debug_only_probe', run(t)[1])

    def test_boot_sig_writing_fails(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('boot_sig() {\n', 'boot_sig() {\n    printf x > /dev/block/platform/mstar_mci.0/by-name/misc\n', 1))
        self.assertIn('FAIL debug_only_probe', run(t)[1])

    def test_booted_adb_ungated_fails(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('    if [ "$DEBUG" = 1 ]; then\n        setprop service.adb.tcp.port 5555\n        setprop ctl.restart adbd\n    fi\n',
                                                  '    setprop service.adb.tcp.port 5555\n', 1))
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_missing_otapath_fails(self):
        t = self.tree()
        rc = 'tools/aosp/device/chroma/prebuilt/chroma-probe.rc'
        self.edit(t, rc, lambda s: s.replace('on boot\n    setprop vendor.appo.sw.otaPath http://127.0.0.1:9\n', 'on boot\n', 1))
        self.assertIn('FAIL update_guards', run(t)[1])

    def test_adb_keys_file_fails(self):
        t = self.tree()
        d = os.path.join(t, 'tools/aosp/device/chroma/prebuilt')
        with open(os.path.join(d, 'adb_keys'), 'w'):
            pass
        code, out = run(t)
        self.assertEqual(code, 1)
        self.assertIn('FAIL no_device_data', out)

    def test_aptoide_in_image_fails(self):
        t = self.tree()
        self.edit(t, 'tools/aosp/device/chroma/chroma_tv_arm.mk',
                  lambda s: s.replace('    ProjectivyInputs\n', '    ProjectivyInputs AptoideTV\n', 1))
        self.assertIn('FAIL optional_downloads', run(t)[1])

    def test_toolbox_in_image_fails(self):
        # The Toolbox needs network ADB, which release builds keep off: it must not ship in the Android 13 image.
        t = self.tree()
        self.edit(t, 'tools/aosp/device/chroma/chroma_tv_arm.mk',
                  lambda s: s.replace('    ProjectivyInputs\n', '    ProjectivyInputs ChromaToolbox\n', 1))
        self.assertIn('FAIL no_toolbox_in_image', run(t)[1])

    def test_adb_secure_lost_to_vendor_fails(self):
        line = 'PRODUCT_PRODUCT_PROPERTIES += ro.adb.secure=1\n'
        for new in ('', line.replace('PRODUCT_PRODUCT_', 'PRODUCT_SYSTEM_'), line.replace('=1', '=0'), line + line):
            t = self.tree()
            self.edit(t, 'tools/aosp/device/chroma/chroma_tv_arm.mk', lambda s: s.replace(line, new, 1))
            self.assertIn('FAIL adb_secure_wins', run(t)[1], new)

    def test_missing_notice_fails(self):
        t = self.tree()
        os.remove(os.path.join(t, 'docs/release/NOTICE'))
        self.assertIn('FAIL notice', run(t)[1])

    def test_forbidden_word_fails(self):
        t = self.tree()
        d = os.path.join(t, 'tools/aosp/device/chroma/apps/X/res/values')
        os.makedirs(d)
        with open(os.path.join(d, 'strings.xml'), 'w') as f:
            f.write('<resources><string name="a">eShare</string></resources>')
        self.assertIn('FAIL no_forbidden_words', run(t)[1])

    def test_notice_content(self):
        with open(os.path.join(REPO, 'docs/release/NOTICE')) as f:
            n = f.read()
        self.assertIn('GPL', n)
        self.assertIn('source', n.lower())
        self.assertIn('nipmarsh/VavaChroma', n)


class Mutations(Audit):
    """One realistic regression each: the audit must FAIL the named rule."""

    def mutate(self, rule, rel, old, new, count=1):
        t = self.tree()
        self.edit(t, rel, lambda s: (self.assertIn(old, s) or s).replace(old, new, count))
        code, out = run(t)
        self.assertEqual(code, 1, out)
        self.assertIn('FAIL ' + rule, out)

    def test_m01_debug_hardcoded(self):
        self.mutate('adb_gated', PROBE, 'DEBUG=$(getprop ro.debuggable)', 'DEBUG=1')

    def test_m02_adb_in_down(self):
        self.mutate('adb_gated', PROBE, 'down)\n', 'down)\n    setprop ctl.start adbd\n')

    def test_m03_usb_config_in_booted(self):
        self.mutate('adb_gated', PROBE, 'booted)\n', 'booted)\n    setprop persist.sys.usb.config adb\n')

    def test_m04_otapath_commented(self):
        self.mutate('update_guards', RC, 'on boot\n    setprop vendor', 'on boot\n    # setprop vendor')

    def test_m05_otapath_value(self):
        self.mutate('update_guards', RC, 'otaPath http://127.0.0.1:9', 'otaPath http://example.org/x', 1)

    def test_m06_update_package_removed_line(self):
        t = self.tree()
        def f(s):
            return '\n'.join(('-' + l[1:]) if l.startswith('+') and '--update_package' in l else l for l in s.split('\n'))
        self.edit(t, FB, f)
        self.assertIn('FAIL update_guards', run(t)[1])

    def test_m07_update_package_in_comment(self):
        t = self.tree()
        def f(s):
            return '\n'.join(('+// ' + l[1:].strip()) if l.startswith('+') and '--update_package' in l else l for l in s.split('\n'))
        self.edit(t, FB, f)
        self.assertIn('FAIL update_guards', run(t)[1])

    def test_m08_clean_oad_gutted(self):
        self.mutate('update_guards', PROBE, 'rm -rf "$f" && log "removed internal update file $f"', 'true')

    def test_m09_pack_release_off(self):
        self.mutate('pack_release', PACK, "release = '--release' in sys.argv", "release = False")

    def test_m10_disarm_in_comment(self):
        self.mutate('pack_release', PACK, "'/usb-wipe', '--disarm']", "'/usb-wipe']  # --disarm")

    # 2026-12-20: the hook is set up by chroma-ota booted; the release stick must not carry the fallback lines
    def test_pack_release_with_fallback_fails(self):
        self.mutate('pack_release', PACK, "+ (['--fallback-probe'] if probe else [])",
                    "+ (['--fallback-install'] if release else []) + (['--fallback-probe'] if probe else [])")

    def test_pack_release_fallback_unconditional_fails(self):
        self.mutate('pack_release', PACK, "+ (['--fallback-probe'] if probe else [])",
                    "+ ['--fallback-install'] + (['--fallback-probe'] if probe else [])")

    def test_pack_release_maker_with_fallback_fails(self):
        self.mutate('pack_release', 'tools/make-release-a13.sh', '--format-data="$WIPE" --disarm >',
                    '--format-data="$WIPE" --disarm --fallback-install >')

    def test_pack_release_fallback_in_comment_passes(self):
        t = self.tree()
        self.edit(t, 'tools/make-release-a13.sh', lambda s: s + '\n# --fallback-install is not used\n')
        self.assertIn('OK   pack_release', run(t)[1])

    def test_fallback_hook_missing_fails(self):
        self.mutate('fallback_hook', OTA_C, '  hook_install();\n  write_fallback_flag();', '  write_fallback_flag();')

    def test_fallback_hook_called_twice_fails(self):
        self.mutate('fallback_hook', OTA_C, '  hook_install();\n  write_fallback_flag();',
                    '  hook_install();\n  hook_install();\n  write_fallback_flag();')

    def test_fallback_hook_without_stock_fails(self):
        self.mutate('fallback_hook', OTA_C, 'static const char STOCK_BOOTCMD[] =', 'static const char STOCK_CMD[] =')

    def test_fallback_hook_plain_save_fails(self):
        self.mutate('fallback_hook', OTA_C, 'rc = env_save_hook(path, &g_env);', 'rc = env_save(path, &g_env);')

    def test_m11_selinux_commented(self):
        t = self.tree()
        def f(s):
            return '\n'.join(('+// ' + l[1:]) if l.startswith('+') and 'ALLOW_PERMISSIVE_SELINUX=1' in l else l for l in s.split('\n'))
        self.edit(t, SC, f)
        self.assertIn('FAIL selinux', run(t)[1])

    def test_m12_notice_only_in_comment(self):
        t = self.tree()
        self.edit(t, 'tools/make-release-a13.sh', lambda s: s.replace('NOTICE', '', 1) if False else
                  '\n'.join('# ' + l if re.search(r'zip -q.*NOTICE', l) else l for l in s.split('\n')))
        self.assertIn('FAIL notice', run(t)[1])

    def test_m13_pk8_file(self):
        t = self.tree()
        with open(os.path.join(t, 'tools/aosp/device/chroma/prebuilt/x.pk8'), 'w'):
            pass
        self.assertIn('FAIL no_device_data', run(t)[1])

    def test_m14_aptoide_in_other_mk(self):
        t = self.tree()
        with open(os.path.join(t, 'tools/aosp/device/chroma/Android.mk'), 'w') as f:
            f.write('include $(CLEAR_VARS)\nLOCAL_MODULE := AptoideTV\n')
        self.assertIn('FAIL optional_downloads', run(t)[1])

    def test_m15_user_variant(self):
        self.mutate('user_variant', 'tools/aosp/build.sh', '[ "$VARIANT" = user ] && GOAL=target-files-package', 'true')

    def test_m15b_modules_build_must_stop_before_image(self):
        self.mutate('user_variant', 'tools/aosp/build.sh', 'echo "BUILD DONE (modules: $CHROMA_MODULES)"; exit 0',
                    'echo "BUILD DONE (modules: $CHROMA_MODULES)"')

    def test_m16_release_key(self):
        self.mutate('release_key_path', MK, 'vendor/chroma/security/releasekey', 'build/make/target/product/security/testkey')

    def test_m17_notice_promises_kernel_source(self):
        self.mutate('notice', 'docs/release/NOTICE', 'we do not have it', 'we have it')

    def test_m18_no_kernel_notice_mentions_kernel(self):
        self.mutate('notice', 'docs/release/NOTICE.no-kernel', 'Android and our own changes', 'Linux kernel and our own changes')

    def test_m19_early_gate_removed_in_down(self):
        t = self.tree()
        self.edit(t, PROBE, lambda s: s.replace('down)\n    clean_oad\n    [ "$DEBUG" = 1 ] || exit 0\n', 'down)\n    clean_oad\n'))
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_m27_default_ships_kernel(self):
        # User 2026-12-17 13:53 reversed Q36: the public zip ships boot-release.img (VAVA's stock boot cannot start A13)
        self.mutate('notice', 'tools/make-release-a13.sh', 'NOKERNEL=   #', 'NOKERNEL=1   #')

    def test_m20_readme_mentions_eshare(self):
        self.mutate('no_forbidden_words', 'docs/README-USB.txt', 'USB', 'eShare USB')


    def test_m21_rc_start_adbd(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non property:sys.boot_completed=1\n    start adbd\n')
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_m22_rc_usb_config(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non boot\n    setprop persist.sys.usb.config mtp,adb\n')
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_m23_other_rc_and_prop(self):
        t = self.tree()
        d = os.path.join(t, 'tools/aosp/device/chroma/prebuilt')
        with open(os.path.join(d, 'x.rc'), 'w') as f:
            f.write('on boot\n    setprop service.adb.tcp.port 5555\n')
        self.assertIn('FAIL adb_gated', run(t)[1])
        os.remove(os.path.join(d, 'x.rc'))
        with open(os.path.join(d, 'default.prop'), 'w') as f:
            f.write('ro.adb.secure=0\n')
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_rc_debug_block_allowed(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non property:ro.debuggable=1\n    start adbd\n')
        self.assertEqual(run(t)[0], 0, run(t)[1])

    def test_m24_clean_oad_early_return(self):
        self.mutate('update_guards', PROBE, 'clean_oad() {\n    U=', 'clean_oad() {\n    return\n    U=')

    def test_m25_clean_oad_echo_rm(self):
        self.mutate('update_guards', PROBE, 'rm -rf "$f" && log', 'echo rm -rf "$f" && log')

    def test_m26_clean_oad_rm_outside_loop(self):
        self.mutate('update_guards', PROBE, 'for f in $U/* $U/.[!.]* $U/..?*; do', 'true')

    # OTA (Task 9)
    def test_ota_test_key_fails_ota_key(self):
        t = self.tree()
        shutil.copy(os.path.join(REPO, OTA_PUB), os.path.join(t, OTA_PUB))
        with open(os.path.join(t, OTA_PUB), 'wb') as f:
            f.write(bytes.fromhex('ad61f49981d519ac04a07947da04bfe53a223345bc2b7841910607d0c2e42509'))
        code, out = run(t)
        self.assertEqual(code, 1, out)
        self.assertIn('FAIL ota_key', out)
        self.assertIn('test key', out)

    def test_ota_key_wrong_size_fails(self):
        t = self.tree()
        with open(os.path.join(t, OTA_PUB), 'wb') as f:
            f.write(bytes(range(1, 34)))
        self.assertIn('FAIL ota_key', run(t)[1])

    def test_ota_key_missing_fails(self):
        t = self.tree()
        os.remove(os.path.join(t, OTA_PUB))
        self.assertIn('FAIL ota_key', run(t)[1])

    def test_clean_oad_without_allow_fails(self):
        self.mutate('ota_guards', PROBE, '        oad_allowed && { log', '        true && { log')

    def test_clean_oad_debug_gate_removed_fails(self):
        self.mutate('ota_guards', PROBE, '        [ "$DEBUG" = 1 ] && { log "fallback armed: $U kept"; return; }',
                    '        { log "fallback armed: $U kept"; return; }')

    def test_oad_allowed_without_sha_fails(self):
        self.mutate('ota_guards', PROBE, "cut -d ' ' -f 1 $A | grep -q -x \"$h\"", 'true')

    def test_rc_service_not_disabled_fails(self):
        self.mutate('ota_guards', OTA_RC, 'chroma-ota apply\n    user root\n    group root\n    seclabel u:r:shell:s0\n    disabled\n',
                    'chroma-ota apply\n    user root\n    group root\n    seclabel u:r:shell:s0\n')

    def test_rc_service_class_fails(self):
        self.mutate('ota_guards', OTA_RC, 'chroma-ota stage\n    user root\n', 'chroma-ota stage\n    class main\n    user root\n')

    def test_rc_other_trigger_fails(self):
        self.mutate('ota_guards', OTA_RC, 'on property:sys.chroma.ota=apply\n', 'on property:sys.boot_completed=1\n')

    def test_rc_extra_start_fails(self):
        t = self.tree()
        self.edit(t, OTA_RC, lambda s: s + '\non boot\n    start chroma-ota-apply\n')
        self.assertIn('FAIL ota_guards', run(t)[1])

    def test_helper_recovery_words_fail(self):
        for w in ('RecoverySystem', 'vendor.appo.sw.otaPath', '--update_package'):
            t = self.tree()
            with open(os.path.join(t, OTA_C), 'a') as f:
                f.write('/* %s */\n' % w)
            out = run(t)[1]
            self.assertIn('FAIL ota_guards', out, w)

    def test_rollback_copy_differs_fails(self):
        t = self.tree()
        with open(os.path.join(t, 'tools/aosp/device/chroma/prebuilt/ota-rollback.bin'), 'ab') as f:
            f.write(b'x')
        self.assertIn('FAIL ota_guards', run(t)[1])

    def test_oad_allowed_early_yes_fails(self):
        self.mutate('ota_guards', PROBE, '    [ -f $A ] || return 1\n', '    [ -f $A ] || return 0\n')
        self.mutate('ota_guards', PROBE, '    [ $n = 1 ] || return 1\n', '    [ $n = 1 ] || return 1\n    return 0\n')

    def test_helper_started_from_other_rc_fails(self):
        self.mutate('ota_guards', RC, 'on shutdown\n', 'on boot\n    start chroma-ota-apply\n\non shutdown\n')

    def test_helper_ctl_start_from_probe_fails(self):
        self.mutate('ota_guards', PROBE, '    seed_screensaver\n', '    seed_screensaver\n    setprop ctl.start chroma-ota-apply\n')

    def test_probe_sets_ota_property_fails(self):
        self.mutate('ota_guards', PROBE, '    seed_screensaver\n', '    seed_screensaver\n    setprop sys.chroma.ota apply\n')

    def test_ota_rc_ctl_fails(self):
        self.mutate('ota_guards', OTA_RC, 'on property:sys.chroma.ota=clear\n    start chroma-ota-clear\n',
                    'on property:sys.chroma.ota=clear\n    start chroma-ota-clear\n    setprop ctl.stop chroma-ota-apply\n')

    def test_m28_provision_override_removed(self):
        # TvProvision back in the image: a priority-3 HOME next to Prism's SetupActivity -> home chooser
        self.mutate('no_provision_home', 'tools/aosp/device/chroma/Android.mk',
                    '    TvProvision \\\n', '')

    def test_m29_provision_override_commented(self):
        self.mutate('no_provision_home', 'tools/aosp/device/chroma/Android.mk',
                    '    com.android.neuralnetworks \\\n    TvProvision \\\n    privapp_whitelist_com.android.tv.provision\n',
                    '    com.android.neuralnetworks\n#    TvProvision privapp_whitelist_com.android.tv.provision\n')

    def test_m30_provision_permissions_file_kept(self):
        self.mutate('no_provision_home', 'tools/aosp/device/chroma/Android.mk',
                    '    TvProvision \\\n    privapp_whitelist_com.android.tv.provision\n', '    TvProvision\n')

    def test_mk_copy_missing_fails(self):
        self.mutate('ota_guards', MK, '    device/chroma/prebuilt/ota-pub.bin:', '    device/chroma/prebuilt/ota-pubX.bin:')


class NetadbMutations(Audit):
    """Toolbox > Network debugging (release builds): netadb_guards and the exceptions it opens in adb_gated."""

    mutate = Mutations.mutate

    def test_n01_test_gate_removed(self):
        self.mutate('netadb_guards', PROBE, '    if [ "$DEBUG" = 1 ]; then log "tool: test build, network debugging is always on"; return 0; fi\n', '')

    def test_n02_request_not_taken(self):
        self.mutate('netadb_guards', PROBE, '    take_tool_request "netadb-$1" || return 1\n', '')

    def test_n03_request_failure_ignored(self):
        self.mutate('netadb_guards', PROBE, 'take_tool_request "netadb-$1" || return 1', 'take_tool_request "netadb-$1"')

    def test_n04_port_before_take(self):
        self.mutate('netadb_guards', PROBE, '    take_tool_request "netadb-$1" || return 1\n',
                    '    setprop service.adb.tcp.port 5555\n    take_tool_request "netadb-$1" || return 1\n')

    def test_n05_adb_enabled_check_removed(self):
        self.mutate('netadb_guards', PROBE,
                    '            log "tool: network debugging refused, Android debugging is off"\n            return 1\n',
                    '            log "tool: network debugging refused, Android debugging is off"\n')

    def test_n06_persistent_port(self):
        self.mutate('netadb_guards', PROBE, '        setprop service.adb.tcp.port 5555\n',
                    '        setprop service.adb.tcp.port 5555\n        setprop persist.adb.tcp.port 5555\n')

    def test_n07_adb_secure_off(self):
        self.mutate('netadb_guards', PROBE, '        setprop ctl.restart adbd\n',
                    '        setprop ctl.restart adbd\n        setprop ro.adb.secure 0\n')

    def test_n08_adb_line_outside_netadb(self):
        self.mutate('adb_gated', PROBE, '    tool_dir\n', '    tool_dir\n    setprop ctl.restart adbd\n')

    def test_n09_owner_check_removed(self):
        self.mutate('netadb_guards', PROBE, '[ "$1" = "$u" ] && ', '')

    def test_n10_mode_check_removed(self):
        self.mutate('netadb_guards', PROBE, '[ "$2" = 600 ] && ', '')

    def test_n11_age_check_removed(self):
        self.mutate('netadb_guards', PROBE, '[ "$5" -ge $(( now - 300 )) ]', '[ "$5" -ge 0 ]')

    def test_n12_content_check_removed(self):
        self.mutate('netadb_guards', PROBE, ' && [ "$(cat $f 2>/dev/null)" = "$want" ]', '')

    def test_n13_request_kept(self):
        self.mutate('netadb_guards', PROBE, '    rm -f $f\n    [ $ok = 1 ] ||', '    [ $ok = 1 ] ||')

    def test_n14_link_check_removed(self):
        self.mutate('netadb_guards', PROBE, ' && [ -f $f ] && [ ! -L $f ]', ' && [ -f $f ]')

    def test_n15_early_yes(self):
        self.mutate('netadb_guards', PROBE, '    local f=$TOOL/in/REQUEST want="$1" u s now ok=0\n',
                    '    local f=$TOOL/in/REQUEST want="$1" u s now ok=0\n    ok=1\n')

    def test_n16_branch_runs_more(self):
        self.mutate('netadb_guards', PROBE, 'netadb)\n    netadb "$2"\n', 'netadb)\n    netadb "$2"\n    netadb on\n')

    def test_n17_extra_branch(self):
        self.mutate('netadb_guards', PROBE, 'netadb)\n', 'tool)\n    netadb "$2"\n    ;;\nnetadb)\n')

    def test_n18_netadb_from_booted(self):
        self.mutate('netadb_guards', PROBE, '    tool_dir\n', '    tool_dir\n    netadb on\n')

    def test_n19_service_not_disabled(self):
        self.mutate('netadb_guards', RC, 'chroma-probe.sh netadb on\n    user root\n    group root\n    seclabel u:r:shell:s0\n    oneshot\n    disabled\n',
                    'chroma-probe.sh netadb on\n    user root\n    group root\n    seclabel u:r:shell:s0\n    oneshot\n')

    def test_n20_service_started_at_boot(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non property:sys.boot_completed=1\n    start chroma-netadb-on\n')
        code, out = run(t)
        self.assertIn('FAIL netadb_guards', out)

    def test_n21_doorbell_rung_by_rc(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non boot\n    setprop sys.chroma.tool netadb-on\n')
        self.assertIn('FAIL netadb_guards', run(t)[1])

    def test_n22_reset_removed(self):
        self.mutate('netadb_guards', RC, '    setprop persist.sys.usb.config none\n', '')

    def test_n23_reset_lines_only_in_reset_block(self):
        t = self.tree()
        self.edit(t, RC, lambda s: s + '\non boot\n    setprop persist.adb.tcp.port 0\n')
        self.assertIn('FAIL adb_gated', run(t)[1])

    def test_n24_reset_block_enables(self):
        self.mutate('adb_gated', RC, '    setprop persist.adb.tcp.port 0\n', '    setprop persist.adb.tcp.port 5555\n')

    def test_n25_lock_takes_tool_dir(self):
        self.mutate('netadb_guards', PROBE, '        [ "$e" = $TOOL ] && continue', '')

    def test_n26_argument_used_after_checks(self):
        self.mutate('netadb_guards', PROBE, '        log "tool: network debugging on"\n',
                    '        log "tool: network debugging on"\n        setprop service.adb.tcp.port $2\n')

    def test_n27_size_check_removed(self):
        self.mutate('netadb_guards', PROBE, '[ "$4" -le 16 ] 2>/dev/null', 'true 2>/dev/null')


class BootLoggerMutations(Audit):
    """release_boot_logger (user 2026-12-20, option 1): the release boot is the logger starter with a bounded
    heartbeat, never the -DNO_LOG one that did not start Android 13."""

    def bl(self, rel, old, new, count=1):
        Mutations.mutate(self, 'release_boot_logger', rel, old, new, count)

    def test_b01_no_log_build(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os -DHB_SECONDS=180 -DNO_LOG')

    def test_b02_no_log_instead_of_bound(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os -DNO_LOG')

    def test_b03_bound_dropped(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os')

    def test_b04_bound_longer_than_log(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os -DHB_SECONDS=86400')

    def test_b05_bound_zero(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os -DHB_SECONDS=0')

    def test_b06_loop_endless(self):
        self.bl(STARTER, HB_LOOP, 'for (;;) {')

    def test_b07_loop_unbounded(self):
        self.bl(STARTER, HB_LOOP, 'for (int s = 0; ; s++) {')

    def test_b08_loop_bound_by_other(self):
        self.bl(STARTER, HB_LOOP, 'for (int s = 0; s < 1000000; s++) {')

    def test_b09_endless_wait_after_loop(self):
        self.bl(STARTER, '        sleep(1);\n    }\n    _exit(0);\n}', '        sleep(1);\n    }\n    while (1)\n        sleep(1);\n}')

    def test_b10_no_exit_after_loop(self):
        self.bl(STARTER, '        sleep(1);\n    }\n    _exit(0);\n}', '        sleep(1);\n    }\n}')

    def test_b11_second_zig_line(self):
        self.bl(BOOT_RECIPE, 'python3 "$HERE/mkboot.py"',
                'zig cc -target arm-linux-musleabi -static -Os -DNO_LOG -o "$T/init" "$HERE/starter.c"\npython3 "$HERE/mkboot.py"')

    def test_b12_bound_not_a_number(self):
        self.bl(BOOT_RECIPE, '-Os -DHB_SECONDS=180', '-Os -DHB_SECONDS=1e9')

    def test_b13_log_seconds_missing(self):
        self.bl(STARTER, '#define LOG_SECONDS 180\n', '')


class BootCheck(unittest.TestCase):
    def img(self, rd_bytes, rs=True):
        import gzip
        import struct
        ps = 4096
        kernel = b'K' * 5000
        rd = gzip.compress(rd_bytes) if rs else b''
        h = bytearray(ps)
        h[:8] = b'ANDROID!'
        struct.pack_into('<8I', h, 8, len(kernel), 0, len(rd), 0, 0, 0, 0, ps)
        pad = lambda b: b + b'\0' * (-len(b) % ps)
        f = tempfile.NamedTemporaryFile(delete=False)
        f.write(bytes(h) + pad(kernel) + pad(rd))
        f.close()
        self.addCleanup(os.unlink, f.name)
        return f.name

    LOGGER = b'init /cache/chroma-boot.log /cache/chroma-heartbeat.log mount system'

    def test_release_boot_ok(self):
        self.assertEqual(cr.check_boot_image(self.img(self.LOGGER), pin=False), [])

    def test_nolog_boot_refused(self):
        # the -DNO_LOG starter never started Android 13 on the device (2026-12-20)
        f = cr.check_boot_image(self.img(b'init\0 mount system'), pin=False)
        self.assertTrue(any('no boot logger' in x for x in f), f)

    def test_half_logger_refused(self):
        self.assertTrue(cr.check_boot_image(self.img(b'init /cache/chroma-boot.log'), pin=False))

    def test_pinned_is_the_logger_boot(self):
        self.assertEqual(cr.RELEASE_BOOT_SHA256, '2c055b0069705909067a2220364b284bd5b576a2a4ab9070b53ebe5108950db7')
        for name in ('boot-release.img', 'boot-log7-prerel.img'):
            p = os.path.join('/Volumes/Data/chroma-gsi/a13', name)
            if os.path.exists(p):
                self.assertEqual(cr.check_boot_image(p), [], name)
        p = '/Volumes/Data/chroma-gsi/a13/boot-release-nolog.img'
        if os.path.exists(p):
            self.assertTrue(cr.check_boot_image(p))

    def test_android_16_boot_is_the_updates_boot(self):
        p = '/Volumes/Data/chroma-gsi/a13/boot-a16-log.img'
        if not os.path.exists(p):
            self.skipTest('no Android 16 boot image here')
        self.assertEqual(cr.check_boot_image(p, android='16'), [])
        self.assertEqual(cr.check_boot_image(p, own_kernel=True, android='16'), [])
        self.assertTrue(cr.check_boot_image(p))                 # not in an Android 13 release
        for test_boot in ('boot-release.img', 'boot-a16-usblog.img', 'boot-a16-otatest-adb.img'):
            t = os.path.join('/Volumes/Data/chroma-gsi/a13', test_boot)
            if os.path.exists(t):
                self.assertTrue(cr.check_boot_image(t, android='16'), test_boot)

    def test_own_kernel_needs_the_release_ramdisk(self):
        # CHROMA_OWN_KERNEL=1: another VAVA kernel is fine, another ramdisk is not
        f = cr.check_boot_image(self.img(self.LOGGER), own_kernel=True)
        self.assertTrue(any('ramdisk is not the release one' in x for x in f), f)

    def test_own_kernel_accepts_another_kernel(self):
        p = '/Volumes/Data/chroma-gsi/a13/boot-release.img'
        if not os.path.exists(p):
            self.skipTest('no release boot image here')
        d = bytearray(open(p, 'rb').read())
        d[4096 + 100] ^= 0xFF          # a byte of the kernel
        f = tempfile.NamedTemporaryFile(delete=False)
        f.write(bytes(d))
        f.close()
        self.addCleanup(os.unlink, f.name)
        self.assertTrue(any('SHA-256' in x for x in cr.check_boot_image(f.name)))
        self.assertEqual(cr.check_boot_image(f.name, own_kernel=True), [])

    def test_stock_boot_refused(self):
        self.assertTrue(cr.check_boot_image(self.img(b'', rs=False), pin=False))

    def test_unpinned_good_boot_refused(self):
        f = cr.check_boot_image(self.img(self.LOGGER))
        self.assertTrue(any('SHA-256' in x for x in f))

    def test_cli(self):
        p = subprocess.run([sys.executable, '-I', SCRIPT, '--boot-check', self.img(b'init\0 mount system')],
                           capture_output=True, text=True)
        self.assertEqual(p.returncode, 1)
        self.assertIn('BOOT FAIL', p.stdout)


GOOD = """ro.build.type=user
ro.build.tags=release-keys
ro.build.fingerprint=a/b/c:13/X/1:user/release-keys
ro.build.display.id=TP1A.221005.002
ro.debuggable=0
ro.adb.secure=1
"""
with open(os.path.join(REPO, 'tools/aosp/device/chroma/ota-version.txt')) as _f:
    OTA_VERSION, OTA_SERIAL = _f.read().split()[:2]
GOOD += 'ro.chroma.version=%s\n' % OTA_VERSION
GOOD += 'ro.chroma.ota.serial=%s\n' % OTA_SERIAL
LIST = "  123  2020-01-01 00:00   SYSTEM/bin/sh\n"


class BuildProp(unittest.TestCase):
    def test_good(self):
        self.assertEqual(cr.check_build_prop(GOOD, LIST), [])

    def test_bad(self):
        bad = GOOD.replace('release-keys', 'test-keys').replace('debuggable=0', 'debuggable=1') + 'ro.build.display.id=x dev-keys\n'
        f = cr.check_build_prop(bad, LIST + "  9  2020-01-01 00:00   SYSTEM/xbin/su\n")
        self.assertGreaterEqual(len(f), 4, f)
        self.assertTrue(any('su present' in x for x in f))


class BuildPropMore(unittest.TestCase):
    def test_single_faults(self):
        for a, b in (('ro.adb.secure=1', 'ro.adb.secure=0'), ('user/release-keys', 'userdebug/dev-keys'),
                     ('ro.build.type=user', 'ro.build.type=userdebug')):
            self.assertTrue(cr.check_build_prop(GOOD.replace(a, b), LIST), b)

    def test_su_anywhere(self):
        for path in ('SYSTEM/sbin/su', 'VENDOR/bin/su', 'SYSTEM/xbin/su', 'SYSTEM_EXT/bin/su'):
            self.assertTrue(cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   %s\n' % path), path)
        self.assertEqual(cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   SYSTEM/etc/sudoers\n'), [])

    def test_tv_provision_refused(self):
        # AOSP's TV setup stub is a second HOME (priority 3, as Prism's setup): the user would get a home chooser
        for path in ('SYSTEM/product/priv-app/TvProvision/', 'SYSTEM/product/priv-app/TvProvision/TvProvision.apk',
                     'SYSTEM/product/etc/permissions/com.android.tv.provision.xml'):
            f = cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   %s\n' % path)
            self.assertTrue(any('TvProvision' in x for x in f), path)
        self.assertEqual(cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   SYSTEM/priv-app/TvProvider/TvProvider.apk\n'), [])


class BringUpHelpers(unittest.TestCase):
    def test_refused_in_a_release(self):
        for f in ('etc/init/chroma-a16-eth.rc', 'etc/chroma-a16-eth.sh', 'etc/init/chroma-a16-logkmsg.rc', 'etc/chroma-a16-logkmsg.sh'):
            self.assertTrue(cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   SYSTEM/%s\n' % f), f)
        for f in ('etc/init/chroma-a16-odsign.rc', 'etc/init/chroma-a16-aconfig.rc'):
            self.assertEqual(cr.check_build_prop(GOOD, LIST + '  9  2020-01-01 00:00   SYSTEM/%s\n' % f), [])

    def test_only_test_builds_copy_them(self):
        with open(os.path.join(REPO, 'tools/aosp/device/chroma/chroma_tv_arm.mk')) as f:
            mk = f.read()
        block = mk[mk.index('ifneq ($(TARGET_BUILD_VARIANT),user)'):]
        block = block[:block.index('endif')]
        for n in ('chroma-a16-eth.rc', 'chroma-a16-eth.sh', 'chroma-a16-logkmsg.rc', 'chroma-a16-logkmsg.sh'):
            self.assertEqual(mk.count('prebuilt/' + n), 1)
            self.assertIn('prebuilt/' + n, block)


class BuildPropA13(unittest.TestCase):
    """Android 13's system/build.prop has only ro.system.build.fingerprint (ro.build.fingerprint is made at start)."""
    A13 = GOOD.replace('ro.build.fingerprint=', 'ro.system.build.fingerprint=')

    def test_system_fingerprint_accepted(self):
        self.assertEqual(cr.check_build_prop(self.A13, LIST), [])

    def test_system_fingerprint_dev_keys_refused(self):
        f = cr.check_build_prop(self.A13.replace('user/release-keys', 'user/dev-keys'), LIST)
        self.assertTrue(any('fingerprint' in x for x in f), f)

    def test_no_fingerprint_refused(self):
        bad = '\n'.join(l for l in GOOD.splitlines() if 'fingerprint' not in l) + '\n'
        self.assertTrue(any('fingerprint' in x for x in cr.check_build_prop(bad, LIST)))


class MakeRelease(unittest.TestCase):
    def sh(self, *args, images=None):
        env = dict(os.environ, CHROMA_IMAGES=images or tempfile.mkdtemp(), CHROMA_DIST=tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, env['CHROMA_IMAGES'], True)
        self.addCleanup(shutil.rmtree, env['CHROMA_DIST'], True)
        return subprocess.run(['sh', maker(), *args],
                              capture_output=True, text=True, env=env)

    def test_empty_images_refused(self):
        p = self.sh('1.0.0')
        self.assertEqual(p.returncode, 1, p.stdout + p.stderr)
        self.assertIn('no system-release.img', p.stderr)

    def test_dry_run_lists_four_files(self):
        p = self.sh('1.0.0', '--dry-run')
        self.assertEqual(p.returncode, 0, p.stderr)
        for n in ('MstarUpgrade.bin', 'README-USB.txt', 'NOTICE', 'chroma-toolbox.apk', 'chroma-android13-1.0.0.zip'):
            self.assertIn(n, p.stdout)
        for bad in ('adb_keys', 'keystore', '.pem', 'releasekey'):
            self.assertNotIn(bad, p.stdout.lower())

    def test_version_2_is_android_16(self):
        p = self.sh('2.0.7', '--dry-run')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn('chroma-android16-2.0.7.zip', p.stdout)
        self.assertNotIn('android13', p.stdout)

    def test_unknown_flag_and_leading_zero(self):
        p = self.sh('1.0.0', '--dryrun')
        self.assertEqual(p.returncode, 1)
        self.assertIn('unknown option', p.stderr)
        for v in ('01.0.0', '1.00.0', '1.0.007'):
            self.assertEqual(self.sh(v, '--dry-run').returncode, 1, v)

    def test_kernel_by_default(self):
        p = self.sh('1.0.0', '--dry-run')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertNotIn('no kernel', p.stdout)
        self.assertIn('boot-release.img', p.stdout)
        p = self.sh('1.0.0', '--dry-run', '--with-kernel')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertNotIn('no kernel', p.stdout)
        p = self.sh('1.0.0', '--no-kernel', '--dry-run')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn('no kernel', p.stdout)
        self.assertIn('NOT bootable', p.stdout)

    def test_image_without_sidecars_refused(self):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d)
        with open(os.path.join(d, 'system-release.img'), 'wb') as f:
            f.write(b'x' * 1024)
        boot = os.path.join(d, 'boot.img')
        with open(boot, 'wb') as f:
            f.write(b'x')
        env = dict(os.environ, CHROMA_IMAGES=d, CHROMA_DIST=tempfile.mkdtemp(), CHROMA_BOOT_RELEASE=boot)
        self.addCleanup(shutil.rmtree, env['CHROMA_DIST'], True)
        p = subprocess.run(['sh', maker(), '1.0.0'],
                           capture_output=True, text=True, env=env)
        self.assertEqual(p.returncode, 1)
        self.assertTrue('system-release.' in p.stderr or 'APK' in p.stderr or 'apk' in p.stderr, p.stderr)

    def test_version(self):
        self.assertEqual(self.sh('1.0.0', '--dry-run').returncode, 0)
        self.assertEqual(self.sh('2.13.4', '--dry-run').returncode, 0)
        for v in ('1.0', 'latest', '1.0.0.0', '1..0', 'v1.0.0', '1.0.x', ''):
            p = self.sh(v, '--dry-run')
            self.assertEqual(p.returncode, 1, v)
            self.assertIn('MAJOR.MINOR.PATCH', p.stderr, v)


class MakerRealRepo(unittest.TestCase):
    def test_maker_refuses_test_key(self):
        with open(os.path.join(REPO, OTA_PUB), 'rb') as f:
            if hashlib.sha256(f.read()).hexdigest() != cr.OTA_TEST_KEY_SHA256:
                self.skipTest('the real OTA key is in')
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        env = dict(os.environ, CHROMA_IMAGES=d, CHROMA_DIST=d)
        p = subprocess.run(['sh', os.path.join(REPO, 'tools/make-release-a13.sh'), '1.0.0', '--dry-run'],
                           capture_output=True, text=True, env=env)
        self.assertEqual(p.returncode, 1, p.stdout + p.stderr)
        self.assertIn('FAIL ota_key', p.stdout)
        self.assertIn('release audit failed', p.stderr)


class MakerGates(unittest.TestCase):
    """The maker refuses before packing: tampered or unchecked image, stale image, wrong boot."""

    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.d, True)
        self.dist = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dist, True)
        self.apk = os.path.join(self.d, 't.apk')
        for n, c in (('system-release.img', b'x' * 2048), ('t.apk', b'a'), ('boot-dummy.img', b'b')):
            with open(os.path.join(self.d, n), 'wb') as f:
                f.write(c)
        os.makedirs(os.path.join(self.d, 'wipe'))
        self.write_sidecars(GOOD)

    def write_sidecars(self, prop):
        with open(os.path.join(self.d, 'system-release.build.prop'), 'w') as f:
            f.write(prop)
        with open(os.path.join(self.d, 'system-release.listing.txt'), 'w') as f:
            f.write(LIST)
        import hashlib
        with open(os.path.join(self.d, 'system-release.sha256'), 'w') as f:
            for n in ('system-release.img', 'system-release.build.prop', 'system-release.listing.txt'):
                with open(os.path.join(self.d, n), 'rb') as g:
                    f.write('%s  %s\n' % (hashlib.sha256(g.read()).hexdigest(), n))

    def run_maker(self, *flags, boot=None):
        env = dict(os.environ, CHROMA_IMAGES=self.d, CHROMA_DIST=self.dist, CHROMA_TOOLBOX_APK=self.apk,
                   CHROMA_USB_WIPE=os.path.join(self.d, 'wipe'), CHROMA_BOOT_RELEASE=boot or os.path.join(self.d, 'boot-dummy.img'))
        return subprocess.run(['sh', maker(), OTA_VERSION, *flags],
                              capture_output=True, text=True, env=env)

    def test_tampered_image(self):
        with open(os.path.join(self.d, 'system-release.img'), 'ab') as f:
            f.write(b'y')
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('do not match system-release.sha256', p.stderr)

    def test_tampered_build_prop(self):
        with open(os.path.join(self.d, 'system-release.build.prop'), 'a') as f:
            f.write('# edit\n')
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('do not match system-release.sha256', p.stderr)

    def test_debuggable_image(self):
        self.write_sidecars(GOOD.replace('debuggable=0', 'debuggable=1'))
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('not a user/release-keys image', p.stderr)

    def test_serial_mismatch_refused(self):
        self.write_sidecars(GOOD.replace('ro.chroma.ota.serial=%s' % OTA_SERIAL, 'ro.chroma.ota.serial=%d' % (int(OTA_SERIAL) + 1)))
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('ro.chroma.ota.serial', p.stderr)
        self.write_sidecars(GOOD.replace('ro.chroma.ota.serial=%s\n' % OTA_SERIAL, ''))
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('ota-version.txt says', p.stderr)

    def test_version_mismatch_refused(self):
        # About and Software update show ro.chroma.version: the image, ota-version.txt and the release name agree
        self.write_sidecars(GOOD.replace('ro.chroma.version=%s' % OTA_VERSION, 'ro.chroma.version=9.9.9'))
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn("ro.chroma.version='9.9.9'", p.stderr)
        self.write_sidecars(GOOD.replace('ro.chroma.version=%s\n' % OTA_VERSION, ''))
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('ro.chroma.version', p.stderr)
        # the release asked for another version than the sources and the image
        self.write_sidecars(GOOD)
        env = dict(os.environ, CHROMA_IMAGES=self.d, CHROMA_DIST=self.dist, CHROMA_TOOLBOX_APK=self.apk,
                   CHROMA_USB_WIPE=os.path.join(self.d, 'wipe'), CHROMA_BOOT_RELEASE=os.path.join(self.d, 'boot-dummy.img'))
        p = subprocess.run(['sh', maker(), '1.9.9'], capture_output=True, text=True, env=env)
        self.assertEqual(p.returncode, 1)
        self.assertIn('release 1.9.9 asked', p.stderr)

    def test_stale_image(self):
        sysimg = os.path.join(self.d, 'system-release.img')
        newer = os.path.join(self.d, 'system-v9.img')
        with open(newer, 'w'):
            pass
        os.utime(sysimg, (1000, 1000))
        # the image changed time only: the hash still matches
        p = self.run_maker()
        self.assertEqual(p.returncode, 1)
        self.assertIn('older than another system', p.stderr)

    def test_nolog_boot(self):
        import gzip
        import struct
        ps = 4096
        rd = gzip.compress(b'init mount system')
        h = bytearray(ps)
        h[:8] = b'ANDROID!'
        struct.pack_into('<8I', h, 8, 100, 0, len(rd), 0, 0, 0, 0, ps)
        boot = os.path.join(self.d, 'boot.img')
        with open(boot, 'wb') as f:
            f.write(bytes(h) + b'\0' * ps + rd + b'\0' * ps)
        p = self.run_maker('--with-kernel', boot=boot)
        self.assertEqual(p.returncode, 1)
        self.assertIn('boot image is not the release one', p.stderr)

    def test_default_needs_boot(self):
        p = self.run_maker(boot=os.path.join(self.d, 'none'))
        self.assertEqual(p.returncode, 1)
        self.assertIn('no boot-release.img', p.stderr)
        # --no-kernel (parked on-device boot design) does not need it
        p = self.run_maker('--no-kernel', boot=os.path.join(self.d, 'none'))
        self.assertNotIn('no boot-release.img', p.stderr)


class PackUsbRelease(unittest.TestCase):
    def run_pack(self, images):
        env = dict(os.environ, CHROMA_IMAGES=images)
        return subprocess.run([sys.executable, '-I', os.path.join(REPO, 'tools/pack-usb.py'), 'release', '/nonexistent', '--release'],
                              capture_output=True, text=True, env=env)

    def test_missing_refused(self):
        with tempfile.TemporaryDirectory() as d:
            p = self.run_pack(d)
            self.assertEqual(p.returncode, 1)
            self.assertIn('no system-release.img', p.stdout)

    def test_older_refused(self):
        with tempfile.TemporaryDirectory() as d:
            for n, t in (('system-release.img', 1000), ('system-v9.img', 2000)):
                f = os.path.join(d, n)
                open(f, 'w').close()
                os.utime(f, (t, t))
            p = self.run_pack(d)
            self.assertEqual(p.returncode, 1)
            self.assertIn('older than system-v9.img', p.stdout)


if __name__ == '__main__':
    unittest.main()
