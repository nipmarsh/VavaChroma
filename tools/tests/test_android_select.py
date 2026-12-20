"""CHROMA_ANDROID selector in tools/config.sh (13 default, 16): tag, patch folder, projects, lunch, tree check.

config.sh runs in sh from a temp copy of the repo layout (its own chroma.conf); `docker` is a fake first in PATH.
    python3 -m unittest tools/tests/test_android_select.py -v
"""
import os
import stat
import subprocess
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
CONFIG = os.path.join(ROOT, "tools", "config.sh")

REPO_INFO_13 = r"""#!/bin/sh
# the shape of the real `repo info platform/manifest` (its non-zero exit is swallowed inside the container)
echo "warning: gpg.ssh.allowedSignersFile needs to be configured"
echo "error: project platform/manifest not found"
echo "Manifest branch: refs/tags/android-13.0.0_r84"
echo "Manifest merge branch: refs/heads/android-13.0.0_r84"
exit 0
"""


class AndroidSelect(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = os.path.join(self.tmp.name, "repo")
        os.makedirs(os.path.join(self.repo, "tools"))
        with open(CONFIG) as f, open(os.path.join(self.repo, "tools", "config.sh"), "w") as g:
            g.write(f.read())
        self.bin = os.path.join(self.tmp.name, "bin")
        os.makedirs(self.bin)

    def fake(self, name, body):
        p = os.path.join(self.bin, name)
        with open(p, "w") as f:
            f.write("#!/bin/sh\n" + body)
        os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)

    def fake_text(self, name, text):
        self.fake(name, text.split("\n", 1)[1])

    def sh(self, conf, script):
        with open(os.path.join(self.repo, "chroma.conf"), "w") as f:
            f.write(conf)
        env = {k: v for k, v in os.environ.items() if not k.startswith("CHROMA_")}
        env["PATH"] = self.bin + ":" + env["PATH"]
        return subprocess.run(["sh", "-c", ". ./tools/config.sh; " + script], cwd=self.repo, env=env,
                              capture_output=True, text=True)

    def test_default_is_13(self):
        r = self.sh("", 'echo "$CHROMA_AOSP_TAG|$CHROMA_PATCH_DIR|$CHROMA_LUNCH_BASE"')
        tag, d, lunch = r.stdout.strip().split("|")
        self.assertEqual(tag, "android-13.0.0_r84")
        self.assertTrue(d.endswith("tools/aosp/patches"), d)
        self.assertEqual(lunch, "chroma_tv_arm")

    def test_explicit_tag_wins_for_13(self):
        r = self.sh("CHROMA_AOSP_TAG=android-13.0.0_r1\n", 'echo "$CHROMA_AOSP_TAG"')
        self.assertEqual(r.stdout.strip(), "android-13.0.0_r1")

    def test_16_selects_tag_patches_projects(self):
        r = self.sh("CHROMA_ANDROID=16\nCHROMA_RELEASE16=bp1a\n",
                    'echo "$CHROMA_AOSP_TAG|$CHROMA_PATCH_DIR|$CHROMA_PROJECTS|$CHROMA_LUNCH_BASE"')
        tag, d, projects, lunch = r.stdout.strip().split("|")
        self.assertEqual(tag, "android-16.0.0_r4")
        self.assertTrue(d.endswith("patches-16"), d)
        self.assertIn("frameworks/av", projects.split())
        self.assertIn("packages/modules/vndk", projects.split())
        self.assertIn("system/sepolicy", projects.split())
        self.assertEqual(lunch, "chroma_tv_arm-bp1a")

    def test_16_tag_override(self):
        r = self.sh("CHROMA_ANDROID=16\nCHROMA_AOSP_TAG16=android-16.0.0_r9\n", 'echo "$CHROMA_AOSP_TAG"')
        self.assertEqual(r.stdout.strip(), "android-16.0.0_r9")

    def test_bad_version_refused(self):
        r = self.sh("CHROMA_ANDROID=14\n", "echo reached")
        self.assertNotEqual(r.returncode, 0)
        self.assertNotIn("reached", r.stdout)

    def test_tree_mismatch_refused(self):
        self.fake_text("docker", REPO_INFO_13)
        r16 = self.sh("CHROMA_ANDROID=16\n", "chroma_tree_check")
        self.assertEqual(r16.returncode, 1)
        self.assertIn("android-13.0.0_r84", r16.stderr)
        self.assertIn("android-16.0.0_r4", r16.stderr)
        self.assertEqual(self.sh("", "chroma_tree_check").returncode, 0)

    def test_tree_check_unreadable_tree_fails(self):
        self.fake("docker", "echo boom; exit 1\n")
        self.assertEqual(self.sh("", "chroma_tree_check").returncode, 1)

    def test_tree_check_no_manifest_line_fails(self):
        self.fake("docker", "echo 'error: no .repo'; exit 0\n")
        r = self.sh("", "chroma_tree_check")
        self.assertEqual(r.returncode, 1)
        self.assertIn("tree is unknown", r.stderr)

    def test_environment_beats_conf_for_the_android_version(self):
        with open(os.path.join(self.repo, "chroma.conf"), "w") as f:
            f.write("CHROMA_ANDROID=16\nCHROMA_RELEASE16=bp1a\n")
        env = {k: v for k, v in os.environ.items() if not k.startswith("CHROMA_")}
        env.update(PATH=self.bin + ":" + env["PATH"], CHROMA_ANDROID="13")
        r = subprocess.run(["sh", "-c", '. ./tools/config.sh; echo "$CHROMA_ANDROID|$CHROMA_LUNCH_BASE|$CHROMA_RELEASE16"'],
                           cwd=self.repo, env=env, capture_output=True, text=True)
        self.assertEqual(r.stdout.strip(), "13|chroma_tv_arm|bp1a")

    def test_build_scripts_16_need_release_config(self):
        # run from a temp copy of the scripts: the real chroma.conf must never be read
        aosp = os.path.join(self.repo, "tools", "aosp")
        os.makedirs(aosp)
        for n in ("build.sh", "build-app.sh", "build-vavamenu.sh", "apply-patches.sh", "size-gate.sh"):
            with open(os.path.join(ROOT, "tools", "aosp", n)) as f, open(os.path.join(aosp, n), "w") as g:
                g.write(f.read())
        open(os.path.join(self.repo, "chroma.conf"), "w").write("CHROMA_ANDROID=16\n")
        log = os.path.join(self.tmp.name, "docker.log")
        self.fake("docker", "echo docker-was-called >> \"$DOCKER_LOG\"; exit 0\n")
        env = {k: v for k, v in os.environ.items() if not k.startswith("CHROMA_")}
        env.update(PATH=self.bin + ":" + env["PATH"], DOCKER_LOG=log)
        for n, args in (("build.sh", []), ("build-app.sh", ["Prism"]), ("build-vavamenu.sh", [])):
            r = subprocess.run(["bash", os.path.join(aosp, n)] + args, cwd=self.repo, env=env,
                               capture_output=True, text=True)
            self.assertEqual(r.returncode, 1, n)
            self.assertIn("BUILD FAILED: set CHROMA_RELEASE16 (the tag's release config)", r.stdout + r.stderr, n)
            self.assertFalse(os.path.exists(log), n)
        # CHROMA_ANDROID=13 in the environment beats the conf's 16: build.sh gets past the release check, into docker
        env["CHROMA_ANDROID"] = "13"
        r = subprocess.run(["bash", os.path.join(aosp, "build.sh")], cwd=self.repo, env=env, capture_output=True, text=True)
        self.assertNotIn("CHROMA_RELEASE16", r.stdout + r.stderr)
        self.assertTrue(os.path.exists(log))


if __name__ == "__main__":
    unittest.main()
