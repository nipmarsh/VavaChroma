"""Space gate (tools/aosp/space-gate.sh), switch-tree.sh and the sync / watch-build hooks, with fakes on PATH.

The scripts are copied into a temp repo layout (own chroma.conf); `docker`, `colima`, `df` are fakes that log their arguments.
    python3 -m unittest tools/tests/test_space_gate.py -v
"""
import os
import select
import shutil
import stat
import subprocess
import tempfile
import time
import types
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
TOOLS = os.path.join(ROOT, "tools")

KB_PER_GB = 1024 * 1024

# BSD df (macOS): 9 columns, the mount (here with a space in it) last
BSD_DF = """echo "Filesystem   1024-blocks      Used Available Capacity iused      ifree %iused  Mounted on"
echo "/dev/disk5s1  1000000000 900000000 @KB@    92%  1000 4000000000    0%   /Volumes/Big Data"
"""
GNU_DF = """echo "Filesystem     1K-blocks      Used Available Use% Mounted on"
echo "/dev/sda1     1000000000 900000000 @KB@  92% /mnt/big"
"""

# fake docker: logs "docker <args>"; the tree's manifest tag lives in $FAKE/tag, `repo init -b X` changes it,
# `repo sync` marks the tree synced (from then on `git apply --check -R` says "not applied")
FAKE_DOCKER = r"""
echo "docker $*" >> "$FAKE/log"
cat > /dev/null
case "$*" in
  "ps "*) [ -n "$FAKE_PS_FAIL" ] && exit 1; printf '%s' "${FAKE_PS:-}" ;;
  *"status --porcelain"*) printf '%s' "${FAKE_DIRTY:-}" ;;
  *"repo info"*) echo "Manifest branch: refs/tags/$(cat "$FAKE/tag")" ;;
  *"repo init -b "*) echo "$*" | sed 's/.*repo init -b \([^ ]*\).*/\1/' > "$FAKE/tag" ;;
  *"repo sync"*) touch "$FAKE/synced"; echo "Fetching:  50% (1/2)"; echo "Fetching: 100% (2/2)" ;;
  *"apply --check -R"*) [ -f "$FAKE/synced" ] && exit 1 ;;
  *"du -sh /aosp/out"*) [ -n "$FAKE_DU_FAIL" ] && exit 1; [ -f "$FAKE/noout" ] || echo "63G	/aosp/out" ;;
  *"du -sh /aosp"*) echo "120G	/aosp" ;;
  *"df -hP"*) echo "Filesystem Size Used Avail Use% Mounted"; echo "overlay 380G 120G 260G 32% /aosp" ;;
esac
exit 0
"""


class SpaceGate(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = self.tmp.name
        self.repo = os.path.join(t, "repo")
        self.aosp = os.path.join(self.repo, "tools", "aosp")
        os.makedirs(self.aosp)
        shutil.copy(os.path.join(TOOLS, "config.sh"), os.path.join(self.repo, "tools"))
        shutil.copy(os.path.join(TOOLS, "watch-build.sh"), os.path.join(self.repo, "tools"))
        for f in ("space-gate.sh", "switch-tree.sh", "sync.sh", "apply-patches.sh"):
            shutil.copy(os.path.join(TOOLS, "aosp", f), self.aosp)
        shutil.copytree(os.path.join(TOOLS, "aosp", "local_manifests"), os.path.join(self.aosp, "local_manifests"))
        for d, name in (("patches", "build-make.diff"), ("patches-16", "build-make.diff")):
            os.makedirs(os.path.join(self.aosp, d))
            with open(os.path.join(self.aosp, d, name), "w") as f:
                f.write("diff --git a/x b/x\n")
        self.vm = os.path.join(t, "vm")
        os.makedirs(self.vm)
        with open(os.path.join(self.repo, "chroma.conf"), "w") as f:
            f.write("CHROMA_VM_DIR=%s\nCHROMA_DATA=%s\n" % (self.vm, os.path.join(t, "data")))
        self.fakedir = os.path.join(t, "fake")
        os.makedirs(self.fakedir)
        self.bin = os.path.join(t, "bin")
        os.makedirs(self.bin)
        self.log = os.path.join(self.fakedir, "log")
        open(self.log, "w").close()
        self.write_tag("android-13.0.0_r84")
        self.fake("docker", FAKE_DOCKER)
        self.fake("colima", 'echo "colima $*" >> "$FAKE/log"\n')
        self.fake("sleep", "exit 0\n")
        self.fake("df", BSD_DF.replace("@KB@", str(100 * KB_PER_GB)))

    def write_tag(self, tag):
        with open(os.path.join(self.fakedir, "tag"), "w") as f:
            f.write(tag)

    def fake(self, name, body):
        p = os.path.join(self.bin, name)
        with open(p, "w") as f:
            f.write("#!/bin/sh\n" + body)
        os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)

    def env(self, **extra):
        env = {k: v for k, v in os.environ.items() if not k.startswith("CHROMA_")}
        env["PATH"] = self.bin + ":" + env["PATH"]
        env["FAKE"] = self.fakedir
        env["TMPDIR"] = self.tmp.name
        env.update(extra)
        return env

    def run_script(self, args, **extra):
        r = subprocess.run(args, cwd=self.repo, env=self.env(**extra), capture_output=True,
                           stdin=subprocess.DEVNULL, timeout=60)   # bytes: the progress line's \r must stay a \r
        return types.SimpleNamespace(returncode=r.returncode, stdout=r.stdout.decode(), stderr=r.stderr.decode())

    def gate(self, minimum=None):
        arg = "" if minimum is None else " %d" % minimum
        return self.run_script(["bash", "-c", ". tools/config.sh; . tools/aosp/space-gate.sh; chroma_space_gate%s" % arg])

    def logged(self):
        with open(self.log) as f:
            return f.read().splitlines()

    def index(self, lines, needle, start=0):
        for i in range(start, len(lines)):
            if needle in lines[i]:
                return i
        self.fail("%r not in log after line %d:\n%s" % (needle, start, "\n".join(lines)))

    # --- the gate ---
    def test_space_gate_stops(self):
        self.fake("df", BSD_DF.replace("@KB@", str(19 * KB_PER_GB)))
        r = self.gate()
        self.assertEqual(r.returncode, 1)
        self.assertIn("SPACE STOP: 19 GB free on /Volumes/Big Data, need 20", r.stdout)

    def test_space_gate_passes(self):
        self.fake("df", BSD_DF.replace("@KB@", str(25 * KB_PER_GB)))
        r = self.gate()
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_space_gate_minimum_from_argument_and_env(self):
        self.fake("df", BSD_DF.replace("@KB@", str(25 * KB_PER_GB)))
        self.assertEqual(self.gate(30).returncode, 1)
        r = self.run_script(["bash", "-c", ". tools/config.sh; . tools/aosp/space-gate.sh; chroma_space_gate"],
                            CHROMA_MIN_FREE_GB="26")
        self.assertEqual(r.returncode, 1)

    def test_space_gate_gnu_df(self):
        self.fake("df", GNU_DF.replace("@KB@", str(19 * KB_PER_GB)))
        r = self.gate()
        self.assertEqual(r.returncode, 1)
        self.assertIn("SPACE STOP: 19 GB free on /mnt/big, need 20", r.stdout)

    def test_space_gate_checks_the_folder_of_the_vm(self):
        self.fake("df", 'echo "$@" > "$FAKE/df-args"\n' + BSD_DF.replace("@KB@", str(25 * KB_PER_GB)))
        shutil.rmtree(self.vm)   # not created yet: the nearest existing parent is checked
        self.assertEqual(self.gate().returncode, 0)
        with open(os.path.join(self.fakedir, "df-args")) as f:
            self.assertEqual(f.read().split()[-1], os.path.dirname(self.vm))

    def test_space_report(self):
        r = self.run_script(["bash", "-c", ". tools/config.sh; . tools/aosp/space-gate.sh; chroma_space_report"])
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(len(r.stdout.strip().splitlines()), 1)
        self.assertIn("120G used of 380G", r.stdout)

    # --- switch-tree ---
    def test_switch_needs_yes(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16"])
        self.assertEqual(r.returncode, 1)
        self.assertIn("63G", r.stdout)
        self.assertIn("run again with --yes to delete it", r.stdout)
        self.assertNotIn("rm -rf", "\n".join(self.logged()))

    def test_switch_order(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        log = self.logged()
        i = self.index(log, "repo info")
        i = self.index(log, "apply --check -R", i)
        i = self.index(log, "git -C /aosp/build/make apply -R", i)   # revert
        i = self.index(log, "status --porcelain", i)                  # clean check
        i = self.index(log, "rm -rf /aosp/out", i)
        i = self.index(log, "fstrim -av", i)
        self.assertIn("colima ssh -p aosp -- sudo fstrim -av", log[i])
        i = self.index(log, "repo init -b android-16.0.0_r4", i)
        i = self.index(log, "repo sync", i)
        last = max(n for n, line in enumerate(log) if "git -C /aosp/build/make apply" in line and "--check" not in line)
        self.assertGreater(last, i)
        self.assertIn("Android 16 tree ready", r.stdout)

    def test_switch_refuses_while_a_build_runs(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"], FAKE_PS="chroma-build\n")
        self.assertEqual(r.returncode, 1)
        self.assertIn("a build is running", r.stdout)
        self.assertNotIn("rm -rf", "\n".join(self.logged()))

    def test_switch_dirty_project_stops_before_anything_is_deleted(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"], FAKE_DIRTY="frameworks/base\n")
        self.assertEqual(r.returncode, 1)
        self.assertIn("frameworks/base", r.stdout)
        self.assertNotIn("rm -rf", "\n".join(self.logged()))

    def test_switch_without_yes_reverts_nothing(self):
        self.run_script(["bash", "tools/aosp/switch-tree.sh", "16"])
        self.assertNotIn("apply -R", "\n".join(self.logged()))

    def test_switch_continues_after_an_earlier_revert(self):
        # patches already reverted (check -R fails) but every project is clean: carry on
        self.fake("docker", FAKE_DOCKER.replace('*"apply --check -R"*) [ -f "$FAKE/synced" ] && exit 1', '*"apply --check -R"*) exit 1'))
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_switch_docker_unreachable(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"], FAKE_PS_FAIL="1")
        self.assertEqual(r.returncode, 1)
        self.assertIn("docker is unreachable", r.stdout)

    def test_switch_unreadable_out_size_fails(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"], FAKE_DU_FAIL="1")
        self.assertEqual(r.returncode, 1)
        self.assertNotIn("rm -rf", "\n".join(self.logged()))

    def test_switch_conf_pins_16_but_switching_to_13_works(self):
        with open(os.path.join(self.repo, "chroma.conf"), "a") as f:
            f.write("CHROMA_ANDROID=16\n")
        self.write_tag("android-16.0.0_r4")
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "13", "--yes"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.index(self.logged(), "repo init -b android-13.0.0_r84")

    def test_switch_wrong_tree(self):
        self.write_tag("android-14.0.0_r1")
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"])
        self.assertEqual(r.returncode, 1)
        self.assertIn("android-14.0.0_r1", r.stdout)
        self.assertIn("android-16.0.0_r4", r.stdout)
        self.assertNotIn("rm -rf", "\n".join(self.logged()))

    def test_switch_already_at_target_skips_to_sync(self):
        self.write_tag("android-16.0.0_r4")
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16"])   # no --yes: nothing is deleted
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("tree already at android-16.0.0_r4", r.stdout)
        log = "\n".join(self.logged())
        self.assertNotIn("rm -rf /aosp/out", log)
        self.assertNotIn("repo init", log)
        self.assertNotIn("fstrim", log)
        self.assertIn("repo sync", log)

    def test_switch_out_already_gone_needs_no_yes(self):
        open(os.path.join(self.fakedir, "noout"), "w").close()
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("rm -rf /aosp/out", "\n".join(self.logged()))

    def test_switch_back_to_13_syncs_local_first(self):
        self.write_tag("android-16.0.0_r4")
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "13", "--yes"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        log = self.logged()
        i = self.index(log, "repo init -b android-13.0.0_r84")
        i = self.index(log, "rm -f /aosp/.repo/local_manifests/chroma-vndk28.xml", i)
        i = self.index(log, "repo sync -l", i)
        self.index(log, "repo sync -c", i)

    def test_switch_16_copies_vndk28_manifest_when_it_exists(self):
        with open(os.path.join(self.aosp, "local_manifests", "chroma-vndk28.xml"), "w") as f:
            f.write("<manifest/>\n")
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("chroma-vndk28.xml", "\n".join(self.logged()))

    def test_switch_progress_is_one_line(self):
        r = self.run_script(["bash", "tools/aosp/switch-tree.sh", "16", "--yes"])
        self.assertIn("\r\033[K[", r.stdout)
        self.assertIn("%", r.stdout)

    # --- sync.sh ---
    def test_sync_stops_on_low_space_before_a_try(self):
        self.fake("df", BSD_DF.replace("@KB@", str(19 * KB_PER_GB)))
        r = self.run_script(["bash", "tools/aosp/sync.sh"])
        self.assertEqual(r.returncode, 1)
        self.assertIn("SPACE STOP", r.stdout)
        self.assertNotIn("repo sync", "\n".join(self.logged()))

    def test_sync_gates_every_try(self):
        # the sync always fails; df reports less and less space: the second try is refused
        self.fake("df", 'n=$(cat "$FAKE/dfn" 2>/dev/null || echo 0); echo $((n + 1)) > "$FAKE/dfn"\n'
                  'if [ $n -ge 1 ]; then kb=%d; else kb=%d; fi\n' % (19 * KB_PER_GB, 100 * KB_PER_GB) +
                  'echo "Filesystem 1024-blocks Used Available Capacity iused ifree %iused Mounted on"\n'
                  'echo "/dev/d1 1 1 $kb 9% 1 1 0% /Volumes/X"\n')
        self.fake("docker", FAKE_DOCKER.replace('touch "$FAKE/synced";', "exit 1;"))
        r = self.run_script(["bash", "tools/aosp/sync.sh"])
        self.assertEqual(r.returncode, 1)
        self.assertEqual(sum(1 for l in self.logged() if "repo sync -c" in l), 1)
        self.assertIn("SPACE STOP", r.stdout)

    def test_sync_ok(self):
        r = self.run_script(["bash", "tools/aosp/sync.sh"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("SYNC OK", r.stdout)
        self.assertIn("CLEAN DONE", r.stdout)
        self.assertIn("100%", r.stdout)   # repo's own percentage

    def test_sync_bar_moves_while_repo_is_still_running(self):
        # repo redraws with \r only; the bar must not wait for a newline or for repo to end
        fake = FAKE_DOCKER.replace('touch "$FAKE/synced"; echo "Fetching:  50% (1/2)"; echo "Fetching: 100% (2/2)"',
                                   'printf "Fetching:  10%% (1/9)\\r"; /bin/sleep 3; printf "Fetching: 100%% (9/9)\\r"')
        self.fake("docker", fake)
        p = subprocess.Popen(["bash", "tools/aosp/sync.sh"], cwd=self.repo, env=self.env(), stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        self.addCleanup(lambda: (p.kill(), p.wait(), p.stdout.close()))
        t0 = time.time()
        seen = b""
        while b"10%" not in seen.split(b"SYNC")[0][-300:] and time.time() - t0 < 2.6:
            r, _, _ = select.select([p.stdout], [], [], 0.1)
            if r:
                seen += os.read(p.stdout.fileno(), 4096)
        self.assertIn(b"\r\x1b[K[", seen)
        self.assertIn(b" 10%", seen)
        self.assertIsNone(p.poll(), "the bar only appeared when repo had ended")

    def test_sync_local_first_is_gated_too(self):
        self.fake("df", BSD_DF.replace("@KB@", str(19 * KB_PER_GB)))
        r = self.run_script(["bash", "tools/aosp/sync.sh"], CHROMA_SYNC_LOCAL_FIRST="1")
        self.assertEqual(r.returncode, 1)
        self.assertNotIn("repo sync", "\n".join(self.logged()))

    # --- watch-build ---
    def test_watch_build_stops_the_container_on_low_space(self):
        self.fake("df", BSD_DF.replace("@KB@", str(19 * KB_PER_GB)))
        biglog = os.path.join(self.tmp.name, "build.log")
        open(biglog, "w").close()
        r = self.run_script(["bash", "tools/watch-build.sh", biglog])
        self.assertIn("SPACE STOP: 19 GB free", r.stdout)
        self.assertIn("docker rm -f chroma-build", self.logged())

    def test_watch_build_stop_ends_a_job_that_has_no_container_yet(self):
        self.fake("df", BSD_DF.replace("@KB@", str(19 * KB_PER_GB)))
        biglog = os.path.join(self.tmp.name, "build.log")
        open(biglog, "w").close()
        late = os.path.join(self.tmp.name, "started-later")
        job = subprocess.Popen(["bash", "-c", "(/bin/sleep 3; touch '%s'); true" % late])
        try:
            r = self.run_script(["bash", "tools/watch-build.sh", biglog, str(job.pid)])
            self.assertIn("BUILD STOPPED", r.stdout)
            self.assertNotEqual(job.wait(timeout=2), 0)
            time.sleep(3.5)
            self.assertFalse(os.path.exists(late), "the job's child went on after the stop")
        finally:
            if job.poll() is None:
                job.kill()

    def test_watch_build_goes_on_after_a_crash_that_is_retried(self):
        # the FAILED: line comes seconds before "build try 1 crashed": the bar must still be there for try 2
        self.fake("df", BSD_DF.replace("@KB@", str(100 * KB_PER_GB)))
        log = os.path.join(self.tmp.name, "build.log")
        with open(log, "w") as f:
            f.write("== re-pack skipped\n[ 97% 42/43] finishing\nFAILED: out/x\nSegmentation fault\n")
        job = subprocess.Popen(["bash", "-c",
            "/bin/sleep 4; printf '=== build try 1 crashed (segfault), retrying in 10 s ===\nStarting ninja...\n"
            "[ 50%%%% 5/10 1h2m3s remaining] step\n' >> '%s'; /bin/sleep 4; echo 'BUILD DONE' >> '%s'; /bin/sleep 3" % (log, log)])
        try:
            r = self.run_script(["bash", "tools/watch-build.sh", log, str(job.pid)])
            self.assertNotIn("BUILD FAILED", r.stdout)
            self.assertIn("Compiling 5/10", r.stdout)
            self.assertIn("BUILD DONE", r.stdout)
        finally:
            job.kill()
            job.wait()

    def test_watch_build_reports_a_real_failure_when_the_job_ends(self):
        self.fake("df", BSD_DF.replace("@KB@", str(100 * KB_PER_GB)))
        log = os.path.join(self.tmp.name, "build.log")
        with open(log, "w") as f:
            f.write("== re-pack skipped\n[ 10% 1/10] step\nFAILED: out/x\nerror: broken\n")
        job = subprocess.Popen(["bash", "-c", "/bin/sleep 1"])
        job.wait()
        r = self.run_script(["bash", "tools/watch-build.sh", log, str(job.pid)])
        self.assertIn("BUILD FAILED", r.stdout)
        self.assertIn("error: broken", r.stdout)


if __name__ == "__main__":
    unittest.main()
