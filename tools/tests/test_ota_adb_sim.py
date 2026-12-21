"""Tests of tools/ota-adb-sim.sh against a fake adb (tools/tests/fake-adb-ota-sim.sh). Never touches a device.

The release build is skipped: each test makes a small "already built" work folder (the script reuses a build whose
recorded inputs match), so make-ota-release.py's 1.8 GB path is not run here (it has its own tests)."""
import gzip
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.dirname(HERE)
SCRIPT = os.path.join(TOOLS, "ota-adb-sim.sh")
PREBUILT = os.path.join(TOOLS, "aosp", "device", "chroma", "prebuilt", "chroma-ota")
PACK = os.path.join(TOOLS, "mstar-pack.py")
RB_END = (b"\nsetenv chroma_restore ota-rb-done\nsetenv upgrade_mode null\nsetenv MstarUpgrade_complete 1\n"
          b"setenv OadUpgradeStatus finish\nsetenv force_onetime_direct 1\nsaveenv\nreset\n")
WRITES = ("push", "setprop", "mount -o", " mv ", "chown", "chmod", "rm -", "reboot", "dd of=", "keyevent")


def sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


class Sim(unittest.TestCase):
    def setUp(self):
        self.d = os.path.realpath(tempfile.mkdtemp(prefix="otasim-"))
        self.fake = os.path.join(self.d, "fake")
        os.makedirs(self.fake)
        self.system = os.path.join(self.d, "system-v10.img")
        with open(self.system, "wb") as f:
            f.write(b"\0" * 4096 + b"\nro.build.type=userdebug\nro.chroma.version=1.0.1\nro.chroma.ota.serial=2\n" + b"\0" * 4096)
        self.boot = os.path.join(self.d, "boot-log3.img")
        with open(self.boot, "wb") as f:
            # a readable boot (header v0, gzipped ramdisk, no chroma-android mark = 13) that is 8192 bytes long
            hdr = b"ANDROID!" + struct.pack("<8I", 16, 0, 26, 0, 0, 0, 0, 2048) + struct.pack("<I", 0)
            body = hdr + bytes(2048 - len(hdr)) + b"\1" * 16 + bytes(2048 - 16) + gzip.compress(b"/init\0", mtime=0)
            f.write(body + b"\1" * (8192 - len(body)))
        self.work = os.path.join(self.d, "work")
        self.rel = os.path.join(self.work, "release")
        os.makedirs(self.rel)
        manifest = {"format": 1, "version": "1.0.1", "serial": 2, "system_gz_size": 1000, "system_size": 1887436800,
                    "boot_gz_size": 100, "boot_size": 8192}
        with open(os.path.join(self.rel, "ota.json"), "w") as f:
            json.dump(manifest, f)
        for n in ("ota.json.sig", "ota-apply-1.0.1.bin"):
            with open(os.path.join(self.rel, n), "wb") as f:
                f.write(b"x" * 64)
        with open(os.path.join(self.work, "system.img"), "wb") as f:
            f.write(b"s" * 1000)
        st, bt = os.stat(self.system), os.stat(self.boot)
        with open(os.path.join(self.work, "built"), "w") as f:
            f.write(f"{self.system} {st.st_size} {int(st.st_mtime)} | {self.boot} {bt.st_size} {int(bt.st_mtime)} | 1.0.1 2"
                    f" | pack {sha(PACK)[:16]}\n")

    def tearDown(self):
        shutil.rmtree(self.d, ignore_errors=True)

    def run_sim(self, *args, **knobs):
        env = dict(os.environ, FAKE_DIR=self.fake, OTASIM_LOCK=os.path.join(HERE, "fake-device-lock.sh"),
                   ADB=os.path.join(HERE, "fake-adb-ota-sim.sh"), CHROMA_SERIAL="10.0.0.9:5555", HOME=self.d,
                   OTASIM_POLL="0", OTASIM_KEYDIR=os.path.join(self.d, "key"), FAKE_BOOT_SHA=sha(self.boot),
                   FAKE_PREBUILT_SHA=sha(PREBUILT), OTASIM_MBOOT_ENV=os.path.join(HERE, "fake-mboot-env.py"))
        env.update({k: str(v) for k, v in knobs.items()})
        cmd = ["bash", SCRIPT, "--system", self.system, "--boot", self.boot, "--running-boot", self.boot,
               "--work", self.work] + list(args)
        p = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=120)
        return p

    def calls(self):
        try:
            with open(os.path.join(self.fake, "calls.log")) as f:
                return f.read().splitlines()
        except FileNotFoundError:                  # stopped before any adb call
            return []

    def assert_no_writes(self):
        for c in self.calls():
            for w in WRITES:
                self.assertNotIn(w, c, c)

    # ---- check: read-only
    def test_check_is_read_only(self):
        p = self.run_sim("--check")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    check done (read-only)", p.stdout)
        self.assertIn("needs --bind-test-trust", p.stdout)
        self.assert_no_writes()
        with open(os.path.join(self.fake, "lock.log")) as f:
            self.assertEqual(f.read().split("\n")[:3], ["who", "take ota-sim", "release ota-sim"])

    def test_hot_projector_stops(self):
        p = self.run_sim("--check", FAKE_TEMP_CW=68)
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  temperatures: over the limit: NtcCw1=68", p.stdout)

    def test_limits_match_watch_fans(self):
        src = open(os.path.join(TOOLS, "watch-fans.py")).read()
        sim = open(SCRIPT).read()
        cw = re.search(r'LIMITS = \{"NtcCw1": (\d+)\}', src).group(1)
        dflt = re.search(r"DEFAULT_LIMIT = (\d+)", src).group(1)
        self.assertIn(f"TEMP_CW_LIMIT={cw}; TEMP_LIMIT={dflt}", sim)

    def test_wrong_running_boot_stops(self):
        p = self.run_sim("--check", FAKE_BOOT_SHA="ab" * 32)
        self.assertEqual(p.returncode, 1)
        self.assertIn("boot partition is not", p.stdout)

    def test_no_root_stops(self):
        p = self.run_sim("--check", FAKE_NO_ROOT=1)
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  no answer from the projector as root", p.stdout)

    def test_busy_lock_stops_before_any_device_call(self):
        lock = os.path.join(self.d, "busy-lock.sh")
        with open(lock, "w") as f:
            f.write('#!/bin/bash\n[ "$1" = who ] && echo "post-install 23:15"\n')
        os.chmod(lock, 0o755)
        p = self.run_sim(OTASIM_LOCK=lock)
        self.assertEqual(p.returncode, 1)
        self.assertIn("projector busy", p.stdout)
        self.assertFalse(os.path.exists(os.path.join(self.fake, "calls.log")))

    # ---- stage
    def test_stage_needs_bind_flag_for_fixture_key(self):
        p = self.run_sim()
        self.assertEqual(p.returncode, 1)
        self.assertIn("--bind-test-trust", p.stdout)
        self.assertFalse(any(c.startswith("push") for c in self.calls()))
        self.assertFalse(any("setprop" in c for c in self.calls()))

    def test_stage_mirrors_prism(self):
        p = self.run_sim("--bind-test-trust")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    chroma-ota: STAGED 2 1.0.1", p.stdout)
        calls = self.calls()
        pushes = [c.split()[-1] for c in calls if c.startswith("push")]
        self.assertEqual([os.path.basename(x) for x in pushes[:3]], ["chroma-ota", "ota-pub.bin", "ota-rollback.bin"])
        self.assertEqual([os.path.basename(x) for x in pushes[3:]],
                         ["ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin"])
        i_bind = next(i for i, c in enumerate(calls) if "mount -o bind" in c)
        i_move = next(i for i, c in enumerate(calls) if "echo MOVED" in c)
        i_ring = next(i for i, c in enumerate(calls) if "setprop sys.chroma.ota stage" in c)
        self.assertLess(i_bind, i_move)
        self.assertLess(i_move, i_ring)
        move = calls[i_move]
        for n in ("ota.json", "ota.json.sig", "system.img", "boot.img", "ota-apply.bin"):
            self.assertIn(f"chown 10016:10016 {n} && chmod 600 {n}", move)
        self.assertLess(move.index("mv /data/local/tmp/chroma-ota-sim/ota-apply.bin"), move.index("mv READY.tmp READY"))
        ring = calls[i_ring]
        self.assertIn('printf "stage\\n" > /data/chroma/ota/incoming/REQUEST.tmp', ring)
        self.assertIn("chown 10016:10016 /data/chroma/ota/incoming/REQUEST.tmp", ring)
        self.assertIn("chmod 600 /data/chroma/ota/incoming/REQUEST.tmp", ring)
        self.assertLess(ring.index("mv /data/chroma/ota/incoming/REQUEST.tmp"), ring.index("setprop"))
        self.assertFalse(any("sys.chroma.ota apply" in c for c in calls))
        for c in calls:
            self.assertNotRegex(c, r"MPOOL.*of=|mboot-env|of=/dev/block|reboot")

    def test_stage_refusal_is_reported(self):
        p = self.run_sim("--bind-test-trust", FAKE_STAGE_ANSWER="REFUSED 2 boot_size")
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  chroma-ota answered 'REFUSED 2 boot_size'", p.stdout)

    def test_doorbell_not_taken(self):
        p = self.run_sim("--bind-test-trust", FAKE_IGNORE=1, OTASIM_STAGE_LIMIT=1000)
        self.assertEqual(p.returncode, 1)
        self.assertIn("doorbell not taken", p.stdout)

    def test_stage_refuses_when_incoming_not_empty(self):
        p = self.run_sim("--bind-test-trust", FAKE_INC_FILES="system.img.gz.part")
        self.assertEqual(p.returncode, 1)
        self.assertIn("incoming/ is not empty", p.stdout)
        # only the bind sources (helper, key, rollback script) went, no release file
        self.assertFalse(any(c.startswith("push") and not c.endswith(("/chroma-ota", "/ota-pub.bin", "/ota-rollback.bin"))
                             for c in self.calls()))

    def test_stage_refuses_when_armed(self):
        p = self.run_sim("--bind-test-trust", FAKE_ARMED=1)
        self.assertEqual(p.returncode, 1)
        self.assertIn("chroma_armed=1", p.stdout)

    def test_not_newer_image_needs_same_length_bump(self):
        p = self.run_sim("--bind-test-trust", "--bump", "1.0.10", "2")
        self.assertEqual(p.returncode, 1)
        self.assertIn("changes the length", p.stdout)

    def test_real_build_bumps_and_signs(self):
        """The host build for real (tiny system padded to the partition size, sparse): a serial-1 image is bumped in
        place to 1.0.1 / 2, the manifest is signed with the throwaway key and verifies; nothing is pushed."""
        with open(self.system, "wb") as f:
            f.write(b"\0" * 4096 + b"\nro.build.type=userdebug\nro.chroma.version=1.0.0\nro.chroma.ota.serial=1\n" + b"\0" * 4096)
        os.remove(os.path.join(self.work, "built"))
        p = self.run_sim("--bind-test-trust", FAKE_STAGE_ANSWER="STAGED 2 1.0.1")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("the test copy becomes 1.0.1 serial 2", p.stdout)
        m = json.load(open(os.path.join(self.rel, "ota.json")))
        self.assertEqual((m["version"], m["serial"], m["system_size"]), ("1.0.1", 2, 1887436800))
        padded = os.path.join(self.work, "system.img")
        self.assertEqual(os.path.getsize(padded), 1887436800)
        with open(padded, "rb") as f:
            head = f.read(16384)
        self.assertIn(b"\nro.chroma.ota.serial=2\n", head)
        self.assertIn(b"\nro.chroma.version=1.0.1\n", head)
        r = subprocess.run([os.path.join(self.work, "bin", "ota-sign"), "verify", os.path.join(self.d, "key", "test.pub"),
                            os.path.join(self.rel, "ota.json"), os.path.join(self.rel, "ota.json.sig")])
        self.assertEqual(r.returncode, 0)

    # ---- apply
    def test_apply_refuses_unless_staged(self):
        p = self.run_sim("--apply")
        self.assertEqual(p.returncode, 1)
        self.assertIn("not 'STAGED 2 1.0.1'", p.stdout)
        self.assertFalse(any("setprop" in c for c in self.calls()))

    def test_apply_refuses_restart_needed(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_TOKEN="a")
        self.assertEqual(p.returncode, 1)
        self.assertIn("REFUSED restart", p.stdout)
        self.assertFalse(any("setprop" in c for c in self.calls()))

    def test_apply_installs_and_checks(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    chroma-ota: APPLYING 2 1.0.1", p.stdout)
        self.assertIn("PASS  status INSTALLED 2 1.0.1 (first good start)", p.stdout)
        self.assertIn("PASS  fallback still armed until the 2nd good start", p.stdout)
        self.assertIn("Result: OK", p.stdout)
        calls = self.calls()
        self.assertEqual(sum("setprop sys.chroma.ota apply" in c for c in calls), 1)
        self.assertFalse(any("sys.chroma.ota stage" in c for c in calls))
        self.assertTrue(any(c.startswith("connect") for c in calls))

    def test_result_checks_request_cleared(self):
        # 2026-12-18 device run: the request left at oad made MBOOT run MTKUpgrade.bin again at the next power-on
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1")
        self.assertIn("PASS  MBOOT's update request cleared (upgrade_mode=null)", p.stdout)
        self.assertIn("PASS  OadUpgradeStatus=finish", p.stdout)

    def test_result_accepts_complete_0(self):
        # mboot-probe-analysis.md: MBOOT sets MstarUpgrade_complete back to 0 at the start after the script's 1
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_INSTALL_COMPLETE="0")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("INFO  MstarUpgrade_complete='0' (MBOOT sets 0 at the start after a 1)", p.stdout)
        self.assertNotIn("FAIL  MstarUpgrade_complete", p.stdout)
        p = self.run_sim("--result")
        self.assertEqual(p.returncode, 0, p.stdout)

    def test_result_removes_upgradeimage_after_good_result(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("OK    UpgradeImage='/upgrade/MTKUpgrade.bin' removed (one env save)", p.stdout)
        calls = self.calls()
        sets = [c for c in calls if c.startswith("mboot-env") and " set " in c]
        self.assertEqual(sets, ["mboot-env 10.0.0.9:5555 set UpgradeImage ''"])
        i_booted = max(i for i, c in enumerate(calls) if c == "logcat -d")
        self.assertLess(i_booted, calls.index(sets[0]))
        with open(os.path.join(self.fake, "uimg")) as f:
            self.assertEqual(f.read(), "")
        p = self.run_sim("--result")                          # nothing left: no second save
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertEqual(sum(c.startswith("mboot-env") and " set " in c for c in self.calls()), 1)

    def test_result_keeps_upgradeimage_on_fail_or_other_value(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_UPGRADE_MODE="oad")
        self.assertEqual(p.returncode, 1)
        self.assertFalse(any(c.startswith("mboot-env") for c in self.calls()))
        shutil.rmtree(self.fake)
        os.makedirs(self.fake)
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_INSTALL_UPGRADE_IMAGE="/MstarUpgrade.bin")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("INFO  UpgradeImage='/MstarUpgrade.bin' is not the OAD file: left as it is", p.stdout)
        self.assertFalse(any(c.startswith("mboot-env") and " set " in c for c in self.calls()))

    def test_result_fails_when_request_left(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_UPGRADE_MODE="oad", FAKE_OAD_STATUS="x")
        self.assertEqual(p.returncode, 1, p.stdout)
        self.assertIn("FAIL  upgrade_mode=null", p.stdout)
        self.assertIn("FAIL  OadUpgradeStatus=finish", p.stdout)

    # ---- cool-down before the apply's restart (user decision 2026-12-18)
    def cool_calls(self):
        calls = self.calls()
        ring = next(i for i, c in enumerate(calls) if "setprop sys.chroma.ota apply" in c)
        holds = [i for i, c in enumerate(calls) if "HardwareGuard cool-hold" in c]
        reads = [i for i, c in enumerate(calls) if c == "logcat -d -b main -v epoch -t 2000"]
        stops = [i for i, c in enumerate(calls) if "touch /data/local/tmp/chroma-cool.stop" in c]
        return ring, holds, reads, stops

    def test_cool_values_match_prism(self):
        src = open(os.path.join(TOOLS, "aosp", "device", "chroma", "apps", "Prism", "core", "org", "prism",
                                "projector", "core", "CoolDown.java")).read()
        sim = open(SCRIPT).read()
        for java, sh in (("FAN_PERCENT", "COOL_FAN"), ("BLUE_MAX", "COOL_BLUE"), ("CW_MAX", "COOL_CW"),
                         ("READINGS", "COOL_READINGS")):
            v = re.search(r"\b%s = (\d+)" % java, src).group(1)
            self.assertRegex(sim, r"\b%s=%s\b" % (sh, v), sh)
        self.assertIn("MAX_MS = 300_000", src)
        self.assertIn("COOL_MAX=${OTASIM_COOL_MAX:-300}", sim)
        self.assertEqual(re.search(r"\bCOOL_FAN=(\d+)", sim).group(1), "100")

    def test_apply_already_cool_goes_without_fans(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_COOL="59/52")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    cool after", p.stdout)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual(holds, [])
        self.assertEqual(len(reads), 3)
        self.assertLess(reads[-1], ring)

    def test_apply_hot_holds_fans_then_waits_for_three_cool_readings(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1",
                         FAKE_COOL="66/61 63/58 62/58 62/59 62/58 61/57 60/56 60/56")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual(len(holds), 1)
        self.assertLess(holds[0], ring)
        self.assertEqual(len(reads), 7)        # hot, (63: Cw over), 1, (Blue 59 over), 1, 2, 3
        self.assertLess(reads[-1], ring)
        self.assertIn("INFO  fans held at 100 %", p.stdout)
        self.assertIn("OK    cool after", p.stdout)
        self.assertEqual(stops, [])            # APPLYING: the hold stays until the restart
        hold = self.calls()[holds[0]]
        self.assertIn("cool-hold 600 /data/local/tmp/chroma-cool.stop", hold)
        self.assertNotRegex(hold, r"SetFan|SetCurrent|LightSource")

    def test_apply_cool_goes_ahead_after_the_limit(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_COOL="70/66", OTASIM_COOL_MAX="0")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("INFO  not cool after 0:00 (Blue 66, Cw 70): going ahead anyway", p.stdout)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual(len(holds), 1)
        self.assertLess(holds[0], ring)

    def test_apply_refused_after_cooling_gives_the_fans_back(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_COOL="66/61 60/55",
                         FAKE_APPLY_ANSWER="REFUSED 2 fallback")
        self.assertEqual(p.returncode, 1)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual(len(holds), 1)
        self.assertEqual(len(stops), 1)
        self.assertGreater(stops[0], ring)
        self.assertIn("INFO  fans given back to VAVA's control", p.stdout)

    def test_apply_sensor_error_is_never_cool(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_COOL="-99/50 60/-99 60/55",
                         FAKE_NO_HOLD="1")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("INFO  Prism's fan hold did not start: cooling wait only", p.stdout)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual(len(reads), 5)        # error, error, then 3 cool
        self.assertEqual(stops, [])

    def test_no_cool_skips_the_cool_down(self):
        p = self.run_sim("--apply", "--no-cool", FAKE_STATUS="STAGED 2 1.0.1", FAKE_COOL="70/66")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("INFO  --no-cool: no cool-down before the restart", p.stdout)
        ring, holds, reads, stops = self.cool_calls()
        self.assertEqual((holds, reads), ([], []))

    def test_apply_adb_gone_before_the_status_is_read_is_the_restart(self):
        # the helper armed MBOOT and restarted before a poll read APPLYING: adb drops (2026-12-19 run: "STOP no
        # answer from chroma-ota apply within 5:00 (status '')"); that is the restart into MBOOT, not a failure
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_APPLY_DROP="1")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    projector restarting into MBOOT (adb gone after apply)", p.stdout)
        self.assertNotIn("no answer from chroma-ota apply", p.stdout)
        self.assertIn("PASS  status INSTALLED 2 1.0.1 (first good start)", p.stdout)
        self.assertIn("Result: OK", p.stdout)
        self.assertEqual(sum("setprop sys.chroma.ota apply" in c for c in self.calls()), 1)

    def test_apply_one_missed_poll_still_reads_applying(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_POLL_FLAKE="1")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    chroma-ota: APPLYING 2 1.0.1", p.stdout)
        self.assertNotIn("adb gone after apply", p.stdout)

    def test_stage_projector_not_answering_still_stops(self):
        # only the apply's restart explains a lost adb; a stage that loses it still stops at its limit
        p = self.run_sim("--bind-test-trust", FAKE_STAGE_DROP="1", OTASIM_STAGE_LIMIT="0")
        self.assertEqual(p.returncode, 1, p.stdout + p.stderr)
        self.assertIn("no answer from chroma-ota stage", p.stdout)
        self.assertNotIn("adb gone", p.stdout)

    def test_apply_refusal_is_reported(self):
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_APPLY_ANSWER="REFUSED 2 fallback")
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  chroma-ota answered 'REFUSED 2 fallback'", p.stdout)

    def test_clear(self):
        p = self.run_sim("--clear", FAKE_STATUS="REFUSED 2 boot_size")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("OK    clear done: status 'IDLE'", p.stdout)

    # ---- the new helper on an older image (2026-12-18 retest on v9, no stick install)
    def test_check_reports_running_helper(self):
        p = self.run_sim("--check")
        self.assertIn("INFO  running chroma-ota: older than the prebuilt (9f9f9f9f9f9f...", p.stdout)
        self.assertIn("label 'u:object_r:system_file:s0', SELinux 'Permissive'", p.stdout)
        self.assertIn("stage needs --bind-test-helper", p.stdout)
        shutil.rmtree(self.fake)                     # a fresh fake projector, the new helper already in the image
        os.makedirs(self.fake)
        p = self.run_sim("--check", FAKE_HELPER_SHA=sha(PREBUILT))
        self.assertIn(f"INFO  running chroma-ota: the new prebuilt ({sha(PREBUILT)[:12]}...)", p.stdout)
        self.assertNotIn("needs --bind-test-helper", p.stdout)

    def test_stage_without_flag_stops_on_old_helper(self):
        p = self.run_sim()
        self.assertEqual(p.returncode, 1)
        self.assertIn("Add --bind-test-helper (or --bind-test-trust)", p.stdout)
        self.assertIn("refuses the new script ends", p.stdout)
        self.assertFalse(any(c.startswith("push") or "mount -o" in c for c in self.calls()))

    def test_stage_binds_new_helper(self):
        p = self.run_sim("--bind-test-trust")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        calls = self.calls()
        push = [c for c in calls if c.startswith("push") and c.endswith("/chroma-ota-sim/chroma-ota")]
        self.assertEqual(push, [f"push {PREBUILT} /data/local/tmp/chroma-ota-sim/chroma-ota"])
        i_h = next(i for i, c in enumerate(calls) if "/chroma-ota /system/bin/chroma-ota" in c)
        bind = calls[i_h]
        self.assertIn("cp /data/local/tmp/chroma-ota-sim/chroma-ota /data/local/tmp/chroma-ota-trust/chroma-ota", bind)
        self.assertIn("chown 0:2000 /data/local/tmp/chroma-ota-trust/chroma-ota && chmod 755", bind)
        self.assertIn("chcon u:object_r:system_file:s0 /data/local/tmp/chroma-ota-trust/chroma-ota", bind)
        # init cannot exec a seclabel service from a nosuid mount (/data is nosuid): device 2026-12-18
        self.assertIn("mount -o bind /data/local/tmp/chroma-ota-trust/chroma-ota /system/bin/chroma-ota && "
                      "mount -o remount,bind,suid /system/bin/chroma-ota && echo BOUND", bind)
        i_t = next(i for i, c in enumerate(calls) if "mount -o bind /data/local/tmp/chroma-ota-trust/ota-pub.bin" in c)
        i_ring = next(i for i, c in enumerate(calls) if "setprop sys.chroma.ota stage" in c)
        self.assertLess(i_h, i_t)
        self.assertLess(i_t, i_ring)
        self.assertIn(f"OK    bound until the next restart: /system/bin/chroma-ota = the new prebuilt ({sha(PREBUILT)[:12]}...)"
                      ", bind-mounted until the next restart", p.stdout)
        self.assertIn("INFO  SELinux label of /system/bin/chroma-ota: image 'u:object_r:system_file:s0', bound "
                      "'u:object_r:system_file:s0'; SELinux 'Permissive'", p.stdout)
        with open(os.path.join(self.work, "bound")) as f:
            self.assertEqual(f.read().split(), ["1", "1", "1"])
        # nothing left over: no settle and no clear, only the bound helper's booted to write the fallback flag again
        # (the image's own older helper wrote it at this start, maybe from another release check text)
        i_b = [i for i, c in enumerate(calls) if "chroma-ota booted" in c]
        self.assertEqual(len(i_b), 1)
        self.assertLess(i_t, i_b[0])
        self.assertLess(i_b[0], i_ring)
        self.assertFalse(any("setprop sys.chroma.ota clear" in c for c in calls))
        self.assertIn("INFO  fallback flag written again by the bound helper:", p.stdout)

    def test_helper_only_flag_still_needs_trust(self):
        p = self.run_sim("--bind-test-helper")
        self.assertEqual(p.returncode, 1)
        self.assertIn("OK    bound until the next restart: /system/bin/chroma-ota", p.stdout)
        self.assertIn("Add --bind-test-trust", p.stdout)

    def test_enforcing_with_other_label_stops(self):
        p = self.run_sim("--bind-test-trust", FAKE_SELINUX="Enforcing")
        self.assertEqual(p.returncode, 0, p.stdout)                           # same label kept: init may exec it
        self.assertIn("SELinux 'Enforcing'", p.stdout)

    def test_bound_rollback_is_new_style(self):
        # an old-style rollback script cached from tonight's run (same size, same running boot) is made again
        rb_old = os.path.join(TOOLS, "ota", "ota-rollback.bin")
        with open(rb_old, "rb") as f:
            old = f.read().replace(b"setenv upgrade_mode null\n", b"setenv upgrade_moXX null\n")
        with open(os.path.join(self.work, "rb-running.bin"), "wb") as f:
            f.write(old)
        with open(os.path.join(self.work, "rb-running.size"), "w") as f:
            f.write(f"{os.path.getsize(self.boot)}\n")
        p = self.run_sim("--bind-test-trust")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("ota-rollback.bin = boot 8192, new-style end", p.stdout)
        with open(os.path.join(self.fake, "remote", "ota-rollback.bin")) as f:
            pushed = f.read().split(" ", 1)[1].strip()
        with open(pushed, "rb") as f:
            self.assertIn(RB_END, f.read())

    def test_image_rollback_old_style_is_bound_even_when_boot_fits(self):
        p = self.run_sim("--bind-test-trust", FAKE_FALLBACK="ok")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertTrue(any("mount -o bind /data/local/tmp/chroma-ota-trust/ota-rollback.bin" in c for c in self.calls()))

    def test_old_release_build_is_rebuilt(self):
        # a release built before the new script end (other mstar-pack.py) is not reused
        with open(os.path.join(self.work, "built")) as f:
            line = f.read()
        with open(os.path.join(self.work, "built"), "w") as f:
            f.write(line.replace(" | pack ", " | pack 0"))
        p = self.run_sim("--bind-test-trust")
        self.assertNotIn("test release already built", p.stdout)

    def test_v9_leftovers_settled_by_new_helper(self):
        # tonight's v9: status APPLYING, pending, armed, staged/, rollback/; clear alone keeps them (may_free)
        p = self.run_sim("--bind-test-trust", FAKE_STATUS="APPLYING 2 1.0.1",
                         FAKE_OTA_FILES="armed oad-allow pending rollback staged")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("INFO  left by an earlier apply: status 'APPLYING 2 1.0.1'", p.stdout)
        self.assertIn("OK    chroma-ota booted (RC=0): status 'ROLLED_BACK 2'", p.stdout)
        self.assertIn("OK    clear done: status 'IDLE'", p.stdout)
        self.assertIn("OK    chroma-ota: STAGED 2 1.0.1", p.stdout)
        calls = self.calls()
        i_h = next(i for i, c in enumerate(calls) if "/chroma-ota /system/bin/chroma-ota" in c)
        i_rb = next(i for i, c in enumerate(calls) if "mount -o bind /data/local/tmp/chroma-ota-trust/ota-rollback.bin" in c)
        i_b = next(i for i, c in enumerate(calls) if "/system/bin/chroma-ota booted" in c)
        i_c = next(i for i, c in enumerate(calls) if "setprop sys.chroma.ota clear" in c)
        i_s = next(i for i, c in enumerate(calls) if "setprop sys.chroma.ota stage" in c)
        self.assertLess(i_h, i_rb)          # new helper and new-style rollback script first
        self.assertLess(i_rb, i_b)          # booted rewrites the fallback flag from the bound script
        self.assertLess(i_b, i_c)
        self.assertLess(i_c, i_s)

    def test_leftovers_left_while_armed(self):
        p = self.run_sim("--bind-test-trust", FAKE_STATUS="APPLYING 2 1.0.1", FAKE_OTA_FILES="pending armed", FAKE_ARMED=1)
        self.assertEqual(p.returncode, 1)
        self.assertIn("chroma_armed=1", p.stdout)
        self.assertFalse(any("chroma-ota booted" in c for c in self.calls()))

    def test_check_reports_leftovers_read_only(self):
        p = self.run_sim("--check", FAKE_STATUS="APPLYING 2 1.0.1", FAKE_OTA_FILES="pending armed staged rollback")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("the stage runs the new helper's booted, then clear, first", p.stdout)
        self.assert_no_writes()
        self.assertFalse(any("chroma-ota booted" in c for c in self.calls()))

    def test_clear_alone_keeps_pending_leftovers(self):
        p = self.run_sim("--clear", FAKE_STATUS="APPLYING 2 1.0.1", FAKE_OTA_FILES="pending armed")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertIn("OK    clear done: status 'APPLYING 2 1.0.1'", p.stdout)

    def test_apply_stops_when_helper_bind_gone(self):
        with open(os.path.join(self.work, "bound"), "w") as f:
            f.write("0 0 1\n")
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1")
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  the chroma-ota bind mount is gone", p.stdout)
        self.assertFalse(any("setprop" in c for c in self.calls()))

    def test_apply_with_bound_helper(self):
        with open(os.path.join(self.work, "bound"), "w") as f:
            f.write("0 0 1\n")
        p = self.run_sim("--apply", FAKE_STATUS="STAGED 2 1.0.1", FAKE_HELPER_SHA=sha(PREBUILT))
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("INFO  running chroma-ota: the new prebuilt", p.stdout)


    # ---- MBOOT probe (review C1): the new script end (saveenv, reset) on this MBOOT, no partition write
    # 2026-12-18 01:57 probe (mboot-probe-analysis.md): MBOOT runs each line with the plain run_command, which skips
    # if/then/else/fi pieces and runs the rest. The probe is now flat lines only, a counter instead of an if
    PROBE_TEXT = ("setenv chroma_probe ${chroma_probe}r\n"
                  "setenv chroma_probe_env u${upgrade_mode}-m${MstarUpgrade_complete}-o${OadUpgradeStatus}"
                  "-s${upgrade_status}-i${UpgradeImage}\n"
                  "setenv chroma_armed 0\nsetenv upgrade_mode null\nsetenv MstarUpgrade_complete 1\n"
                  "setenv OadUpgradeStatus finish\nsaveenv\nreset\n")

    def probe_env(self, name):
        with open(os.path.join(self.work, "probe", name)) as f:
            return dict(l.rstrip("\n").split("=", 1) for l in f if "=" in l)

    def test_probe_text_is_the_review_script(self):
        with open(os.path.join(TOOLS, "ota", "mboot-probe.txt")) as f:
            self.assertEqual(f.read(), self.PROBE_TEXT)
        self.assertNotRegex(self.PROBE_TEXT, r"mmc|filepartload|ext4|erase")
        lines = self.PROBE_TEXT.splitlines()
        # one command per line, as the OTA files: nothing the plain parser splits or skips
        for l in lines:
            self.assertNotRegex(l, r";|&&|\|\||'|\"|^(if|then|else|fi|test)\b", l)
        # the new OTA scripts' exact end
        self.assertEqual(lines[-5:], ["setenv upgrade_mode null", "setenv MstarUpgrade_complete 1",
                                      "setenv OadUpgradeStatus finish", "saveenv", "reset"])
        self.assertEqual(lines[0], "setenv chroma_probe ${chroma_probe}r")
        self.assertIn("-i${UpgradeImage}", lines[1])

    def test_probe_passes_and_cleans_up(self):
        p = self.run_sim("--probe")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        out = p.stdout
        for line in ("OK    temperatures before arming: NtcCw1:54", "OK    probe in /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin",
                     "OK    MBOOT armed (upgrade_mode=oad, MstarUpgrade_complete=0", "OK    back by itself after",
                     "PASS  MBOOT ran the probe once, its reset restarted into Android (chroma_probe=r)",
                     "chroma_probe_env='uoad-m0-o-s-i'", "PASS  upgrade_mode=null kept",
                     "INFO  MstarUpgrade_complete='0' (MBOOT sets 0 at the start after a 1)",
                     "PASS  OadUpgradeStatus=finish kept", "OK    cleaned up: probe file removed, chroma_armed '0' as before",
                     "Result: OK"):
            self.assertIn(line, out)
        self.assertIn("      +chroma_probe=r", out)                             # the full env diff
        self.assertIn("      +UpgradeImage=/upgrade/MTKUpgrade.bin", out)
        calls = self.calls()
        menv = [c for c in calls if c.startswith("mboot-env")]
        self.assertEqual(menv, ["mboot-env 10.0.0.9:5555 get",
                                "mboot-env 10.0.0.9:5555 set chroma_armed 1 upgrade_mode oad MstarUpgrade_complete 0 OadUpgradeStatus '' UpgradeImage ''",
                                "mboot-env 10.0.0.9:5555 get",
                                "mboot-env 10.0.0.9:5555 set chroma_probe '' chroma_probe_env '' chroma_armed 0 UpgradeImage ''",
                                "mboot-env 10.0.0.9:5555 get"])
        i_temp = next(i for i, c in enumerate(calls) if c == "logcat -d -b main -t 5000" and i > calls.index(menv[0]))
        i_arm = calls.index(menv[1])
        i_cp = next(i for i, c in enumerate(calls) if "cp /data/local/tmp/chroma-ota-sim/MTKUpgrade.bin" in c)
        i_boot = calls.index(next(c for c in calls if c.endswith("reboot")))
        self.assertLess(i_temp, i_cp)
        self.assertLess(i_cp, i_arm)
        self.assertLess(i_arm, i_boot)
        self.assertTrue(any("rm -f /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin" in c for c in calls))
        clean = self.probe_env("env-clean.txt")
        self.assertNotIn("chroma_probe", clean)
        self.assertNotIn("chroma_probe_env", clean)
        self.assertEqual(clean["chroma_armed"], "0")
        self.assertNotIn("UpgradeImage", clean)
        for c in calls:                                                        # no partition, no MPOOL dd
            self.assertNotRegex(c, r"of=/dev/block|mmc |MPOOL.*of=")
        with open(os.path.join(self.work, "probe", "MTKUpgrade.bin"), "rb") as f:
            self.assertEqual(f.read()[:0x4000].rstrip(b"\xff"),
                             (self.PROBE_TEXT + "% <- this is end of file symbol\n").encode())

    def test_probe_restores_absent_chroma_armed(self):
        with open(os.path.join(self.fake, "init"), "w"):
            pass
        for n, v in (("status", ""), ("mtime", "100"), ("serial", "1"), ("version", "1.0.0"), ("armed", ""),
                     ("complete", "0"), ("cota", ""), ("fail", "x"), ("inc", ""), ("pub", "p"), ("rb", "r"),
                     ("req", ""), ("offline", "0"), ("bin", "b"), ("binmnt", "0"), ("otaf", ""), ("umode", "null"),
                     ("oadst", "finish"), ("probe", ""), ("probeenv", ""), ("upg", ""), ("offmode", ""), ("uimg", "")):
            with open(os.path.join(self.fake, n), "w") as f:
                f.write(v)
        p = self.run_sim("--probe")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("cleaned up: probe file removed, chroma_armed 'absent' as before", p.stdout)
        self.assertIn("set chroma_probe '' chroma_probe_env '' chroma_armed '' UpgradeImage ''", "\n".join(self.calls()))
        self.assertNotIn("chroma_armed", self.probe_env("env-clean.txt"))

    def test_probe_rerun_fails_and_keeps_device(self):
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="rerun")
        self.assertEqual(p.returncode, 1)
        self.assertIn("FAIL  probe ran once: chroma_probe=rr: MBOOT ran MTKUpgrade.bin 2 times", p.stdout)
        self.assertIn("probe FAILED: nothing cleaned up", p.stdout)
        self.assert_lock_kept(p)
        calls = self.calls()
        self.assertEqual(sum(c.startswith("mboot-env") and " set " in c for c in calls), 1)   # the arming only
        self.assertFalse(any("rm -f /data/vendor/3rd_rw" in c for c in calls))

    def assert_lock_kept(self, p):
        self.assertIn("PROBE FAILED: no device work until the user is back", p.stdout)
        with open(os.path.join(self.fake, "lock.log")) as f:
            log = f.read().split("\n")
        self.assertIn("take ota-sim", log)
        self.assertNotIn("release ota-sim", log)

    def test_probe_pass_releases_lock(self):
        p = self.run_sim("--probe")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertNotIn("PROBE FAILED", p.stdout)
        with open(os.path.join(self.fake, "lock.log")) as f:
            self.assertIn("release ota-sim", f.read().split("\n"))

    def test_probe_ran_without_shell(self):
        # the lines after the counter ran, the counter did not: the probe's count cannot be trusted
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="noshell")
        self.assertEqual(p.returncode, 1)
        self.assertIn("FAIL  probe ran: chroma_probe_env set but chroma_probe not: the counter line did not run",
                      p.stdout)
        self.assert_lock_kept(p)

    def test_probe_stop_keeps_lock(self):
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="off", OTASIM_PROBE_LIMIT=2)
        self.assertIn("STOP  not back within", p.stdout)
        self.assert_lock_kept(p)

    def test_kept_lock_blocks_other_modes(self):
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="rerun")
        self.assertEqual(p.returncode, 1)
        q = self.run_sim("--check", FAKE_LOCK_WHO="ota-sim 03:12")
        self.assertEqual(q.returncode, 1)
        self.assertIn("STOP  device lock kept by ota-sim since 'ota-sim 03:12'", q.stdout)
        r = self.run_sim("--probe-result", FAKE_LOCK_WHO="ota-sim 03:12")
        self.assertIn("FAIL  probe ran once", r.stdout)
        with open(os.path.join(self.fake, "lock.log")) as f:
            self.assertEqual(f.read().split("\n").count("take ota-sim"), 1)

    def test_other_modes_release_lock_on_stop(self):
        p = self.run_sim("--apply")
        self.assertEqual(p.returncode, 1)
        self.assertNotIn("PROBE FAILED", p.stdout)
        with open(os.path.join(self.fake, "lock.log")) as f:
            self.assertIn("release ota-sim", f.read().split("\n"))

    def test_probe_save_has_no_timeout(self):
        src = open(SCRIPT).read()
        self.assertIn('menv_set() { ADB="$ADB" python3 "$ENVTOOL"', src)
        self.assertEqual(re.findall(r"menv set", src), [])
        self.assertGreaterEqual(len(re.findall(r"menv_set ", src)), 4)    # arm, probe clean-up, --probe-cleanup, --result

    def test_probe_cleanup_waits_for_booted(self):
        p = self.run_sim("--probe")
        calls = self.calls()
        i_wait = max(i for i, c in enumerate(calls) if c == "logcat -d")
        i_clean = next(i for i, c in enumerate(calls) if c.startswith("mboot-env") and "chroma_probe ''" in c)
        self.assertLess(i_wait, i_clean)

    def test_mboot_env_refuses_bad_names(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("mboot_env_t", os.path.join(TOOLS, "mboot-env.py"))
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        saved = []
        m.load = lambda serial: (b"", {"a": "1"})
        m.save = lambda serial, env: saved.append(dict(env))
        m.subprocess = type("S", (), {"run": staticmethod(lambda *a, **k: None)})
        for bad in ("", "a=b", "a b", "a\tb", "x\n"):
            with self.subTest(name=bad):
                with self.assertRaises(SystemExit) as cm:
                    m.main(["mboot-env.py", "s", "set", "ok", "1", bad, "v"])
                self.assertIn("nothing written", str(cm.exception))
        self.assertEqual(saved, [])
        m.main(["mboot-env.py", "s", "set", "chroma_probe", "", "chroma_armed", "0"])
        self.assertEqual(saved, [{"a": "1", "chroma_armed": "0"}])

    def test_mboot_env_set_empty_deletes(self):
        # --probe-cleanup / --result remove keys with NAME "" in the one multi-pair save
        import importlib.util
        spec = importlib.util.spec_from_file_location("mboot_env_d", os.path.join(TOOLS, "mboot-env.py"))
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        saved = []
        m.load = lambda serial: (b"", {"a": "1", "chroma_probe_env": "uoad-m0-o-s",
                                       "UpgradeImage": "/upgrade/MTKUpgrade.bin"})
        m.save = lambda serial, env: saved.append(dict(env))
        m.subprocess = type("S", (), {"run": staticmethod(lambda *a, **k: None)})
        m.main(["mboot-env.py", "s", "set", "chroma_probe_env", "", "UpgradeImage", ""])
        self.assertEqual(saved, [{"a": "1"}])

    # ---- --probe-cleanup: tonight's (2026-12-18 01:57) env, lock kept by the failed probe
    TONIGHT = dict(FAKE_LOCK_WHO="ota-sim 01:57", FAKE_PROBEENV="uoad-m0-o-s",
                   FAKE_UPGRADE_IMAGE="/upgrade/MTKUpgrade.bin", FAKE_OAD_STATUS="finish")

    def lock_log(self):
        try:
            with open(os.path.join(self.fake, "lock.log")) as f:
                return [l for l in f.read().split("\n") if l]
        except FileNotFoundError:
            return []

    def test_probe_cleanup_tonight(self):
        p = self.run_sim("--probe-cleanup", **self.TONIGHT)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        menv = [c for c in self.calls() if c.startswith("mboot-env")]
        self.assertEqual(menv, ["mboot-env 10.0.0.9:5555 get",
                                "mboot-env 10.0.0.9:5555 set chroma_probe_env '' UpgradeImage ''",
                                "mboot-env 10.0.0.9:5555 get"])
        self.assertIn("OK    env cleaned: chroma_probe_env and UpgradeImage removed", p.stdout)
        self.assertIn("Result: OK", p.stdout)
        log = self.lock_log()
        self.assertNotIn("take ota-sim", log)
        self.assertIn("release ota-sim", log)
        for k in ("probeenv", "uimg"):
            with open(os.path.join(self.fake, k)) as f:
                self.assertEqual(f.read(), "", k)
        for c in self.calls():
            self.assertNotRegex(c, r"of=/dev/block|mmc |reboot|setprop")

    def test_probe_cleanup_needs_kept_lock(self):
        knobs = dict(self.TONIGHT)
        del knobs["FAKE_LOCK_WHO"]
        p = self.run_sim("--probe-cleanup", **knobs)
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  --probe-cleanup needs the device lock kept by ota-sim", p.stdout)
        self.assertFalse(any(" set " in c for c in self.calls()))
        self.assertEqual(self.lock_log(), ["who"])
        p = self.run_sim("--probe-cleanup", **{**knobs, "FAKE_LOCK_WHO": "hdmimenu-check 01:00"})
        self.assertEqual(p.returncode, 1)
        self.assertNotIn("release ota-sim", self.lock_log())

    def test_probe_cleanup_refuses_other_states(self):
        for knobs, msg in (({"FAKE_PROBE": "r"}, "chroma_probe='r'"),
                           ({"FAKE_PROBEENV": "uoad-m0-o-s-i"}, "chroma_probe_env='uoad-m0-o-s-i'"),
                           ({"FAKE_PROBEENV": ""}, "chroma_probe_env=''"),
                           ({"FAKE_UPGRADE_MODE": "oad"}, "upgrade_mode='oad'"),
                           ({"FAKE_ARMED": "1"}, "chroma_armed='1'"),
                           ({"FAKE_UPG_FILES": "MTKUpgrade.bin "}, "3rd_rw/upgrade holds"),
                           ({"FAKE_UPGRADE_IMAGE": "/MstarUpgrade.bin"}, "UpgradeImage='/MstarUpgrade.bin'")):
            with self.subTest(knobs=knobs):
                shutil.rmtree(self.fake)
                os.makedirs(self.fake)
                p = self.run_sim("--probe-cleanup", **{**self.TONIGHT, **knobs})
                self.assertEqual(p.returncode, 1, p.stdout)
                self.assertIn("not tonight's", p.stdout)
                self.assertIn(msg, p.stdout)
                self.assertIn("PROBE FAILED: no device work until the user is back", p.stdout)
                self.assertFalse(any(" set " in c for c in self.calls()))
                self.assertNotIn("release ota-sim", self.lock_log())

    def test_probe_cleanup_save_failure_keeps_lock(self):
        p = self.run_sim("--probe-cleanup", FAKE_MENV_FAIL=1, **self.TONIGHT)
        self.assertEqual(p.returncode, 1)
        self.assertIn("STOP  env clean-up failed", p.stdout)
        self.assertNotIn("release ota-sim", self.lock_log())

    def test_probe_cleanup_absent_upgradeimage_is_fine(self):
        p = self.run_sim("--probe-cleanup", **{**self.TONIGHT, "FAKE_UPGRADE_IMAGE": ""})
        self.assertEqual(p.returncode, 0, p.stdout)

    def test_probe_not_run_fails(self):
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="notrun")
        self.assertEqual(p.returncode, 1)
        self.assertIn("FAIL  probe ran: chroma_probe not set: MBOOT did not run the probe", p.stdout)
        self.assert_lock_kept(p)

    def test_probe_projector_stays_off(self):
        p = self.run_sim("--probe", FAKE_PROBE_OUTCOME="off", OTASIM_PROBE_LIMIT=2)
        self.assertEqual(p.returncode, 1)
        self.assertIn("probe FAILED, keep the projector as it is", p.stdout)
        self.assertEqual(sum(c.startswith("mboot-env") and " set " in c for c in self.calls()), 1)

    def test_probe_hot_projector_never_arms(self):
        p = self.run_sim("--probe", FAKE_TEMP_CW=68)
        self.assertEqual(p.returncode, 1)
        self.assertIn("temperatures", p.stdout)
        calls = self.calls()
        self.assertFalse(any(" set " in c or c.endswith("reboot") or c.startswith("push") for c in calls))

    def test_probe_refuses_when_armed_or_busy(self):
        for knobs, msg in (({"FAKE_ARMED": 1}, "chroma_armed=1"), ({"FAKE_UPGRADE_MODE": "oad"}, "upgrade_mode=oad already"),
                           ({"FAKE_UPG_FILES": "MTKUpgrade.bin "}, "3rd_rw/upgrade is not empty"),
                           ({"FAKE_OTA_FILES": "pending"}, "ota/ holds apply files"),
                           ({"FAKE_PROBE": "ran1"}, "--probe-result first")):
            with self.subTest(knobs=knobs):
                shutil.rmtree(self.fake)
                os.makedirs(self.fake)
                p = self.run_sim("--probe", **knobs)
                self.assertEqual(p.returncode, 1, p.stdout)
                self.assertIn(msg, p.stdout)
                self.assertFalse(any(c.startswith("push") or " set " in c or c.endswith("reboot") for c in self.calls()))

    def test_probe_arming_failure_does_not_restart(self):
        p = self.run_sim("--probe", FAKE_MENV_FAIL=1)
        self.assertEqual(p.returncode, 1)
        self.assertIn("arming failed", p.stdout)
        self.assertFalse(any(c.endswith("reboot") for c in self.calls()))

    def test_probe_result_alone(self):
        self.assertEqual(self.run_sim("--probe").returncode, 0)
        p = self.run_sim("--probe-result")                     # again after the clean-up: chroma_probe gone
        self.assertEqual(p.returncode, 1)
        self.assertIn("FAIL  probe ran: chroma_probe not set", p.stdout)
        shutil.rmtree(os.path.join(self.work, "probe"))
        p = self.run_sim("--probe-result")
        self.assertIn("STOP  no ", p.stdout)


if __name__ == "__main__":
    unittest.main()
