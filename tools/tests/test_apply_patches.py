"""apply-patches.sh --export / --revert with a fake docker that runs the git commands on real temp git repos.

/aosp is mapped to a temp dir; the patch folder is the temp repo's tools/aosp/patches.
    python3 -m unittest tools/tests/test_apply_patches.py -v
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
TOOLS = os.path.join(ROOT, "tools")
PROJECTS = ("build/make build/soong cts frameworks/base packages/apps/TvSettings packages/modules/Bluetooth "
            "packages/modules/Connectivity packages/modules/Wifi system/core system/sepolicy").split()

# docker run ... IMAGE cmd...: drop everything up to the image, run cmd with /aosp mapped to $FAKE_AOSP
FAKE_DOCKER = r"""
[ "$1" = run ] || exit 0
shift
while [ $# -gt 0 ]; do
  case "$1" in chroma-aosp:*) shift; break ;; esac
  shift
done
case "$*" in *"repo info"*) echo "Manifest branch: refs/tags/android-13.0.0_r84"; exit 0 ;; esac
args=()
for a in "$@"; do args+=("${a//\/aosp/$FAKE_AOSP}"); done
exec "${args[@]}"
"""

GIT = ["git", "-c", "user.name=t", "-c", "user.email=t@t"]


class ApplyPatches(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        t = self.tmp.name
        self.repo = os.path.join(t, "repo")
        self.aosp_scripts = os.path.join(self.repo, "tools", "aosp")
        self.patches = os.path.join(self.aosp_scripts, "patches")
        os.makedirs(self.patches)
        shutil.copy(os.path.join(TOOLS, "config.sh"), os.path.join(self.repo, "tools"))
        shutil.copy(os.path.join(TOOLS, "aosp", "apply-patches.sh"), self.aosp_scripts)
        with open(os.path.join(self.repo, "chroma.conf"), "w") as f:
            f.write("CHROMA_VM_DIR=%s\nCHROMA_DATA=%s\n" % (os.path.join(t, "vm"), os.path.join(t, "data")))
        self.aosp = os.path.join(t, "aosp")
        for p in PROJECTS:
            d = os.path.join(self.aosp, p)
            os.makedirs(d)
            self.git(p, "init", "-q")
            self.write(p, "base.txt", "base\n")
            self.git(p, "add", "-A")
            self.git(p, "commit", "-q", "-m", "init")
        self.bin = os.path.join(t, "bin")
        os.makedirs(self.bin)
        dk = os.path.join(self.bin, "docker")
        with open(dk, "w") as f:
            f.write("#!/bin/bash\n" + FAKE_DOCKER)
        os.chmod(dk, os.stat(dk).st_mode | stat.S_IEXEC)

    def git(self, p, *args):
        r = subprocess.run(GIT + ["-C", os.path.join(self.aosp, p)] + list(args), capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout

    def write(self, p, name, text):
        path = os.path.join(self.aosp, p, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as f:
            f.write(text)

    def patch_path(self, p):
        return os.path.join(self.patches, p.replace("/", "-") + ".diff")

    def run_script(self, arg):
        env = {k: v for k, v in os.environ.items() if not k.startswith("CHROMA_")}
        env["PATH"] = self.bin + ":" + env["PATH"]
        env["FAKE_AOSP"] = self.aosp
        env["TMPDIR"] = self.tmp.name
        r = subprocess.run(["bash", os.path.join(self.aosp_scripts, "apply-patches.sh"), arg], cwd=self.repo, env=env,
                           capture_output=True, text=True, stdin=subprocess.DEVNULL, timeout=60)
        return r

    def make_patch(self, p):
        """Create a tracked-file change plus a new file in project p, save it as the project's patch, then undo it."""
        self.write(p, "base.txt", "changed\n")
        self.write(p, "private/new.cil", "(new)\n")
        self.git(p, "add", "-N", "private/new.cil")
        diff = self.git(p, "diff", "--binary", "--full-index")
        self.git(p, "reset", "-q")
        self.git(p, "checkout", "--", ".")
        os.remove(os.path.join(self.aosp, p, "private/new.cil"))
        os.rmdir(os.path.join(self.aosp, p, "private"))
        with open(self.patch_path(p), "w") as f:
            f.write(diff)
        return diff

    def apply_tree(self, p):
        with open(self.patch_path(p)) as f:
            r = subprocess.run(["git", "-C", os.path.join(self.aosp, p), "apply"], stdin=f, capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_export_keeps_created_file(self):
        p = "system/sepolicy"
        diff = self.make_patch(p)
        self.assertIn("new file mode", diff)
        self.apply_tree(p)
        r = self.run_script("--export")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        with open(self.patch_path(p)) as f:
            self.assertEqual(f.read(), diff)
        # the index is back to HEAD: the new file is untracked again
        self.assertIn("?? private/", self.git(p, "status", "--porcelain"))

    def test_export_refuses_to_shrink(self):
        p = "system/sepolicy"
        diff = self.make_patch(p)
        self.apply_tree(p)
        os.remove(os.path.join(self.aosp, p, "private/new.cil"))   # the created file is gone from the tree
        r = self.run_script("--export")
        self.assertEqual(r.returncode, 1)
        self.assertIn("EXPORT CHANGED THE FILE LIST of", r.stdout)
        self.assertIn("private/new.cil", r.stdout)
        with open(self.patch_path(p)) as f:
            self.assertEqual(f.read(), diff)

    def test_export_refuses_empty_over_nonempty(self):
        p = "system/core"
        diff = self.make_patch(p)    # patch file exists but the tree has no change at all
        r = self.run_script("--export")
        self.assertEqual(r.returncode, 1)
        self.assertIn("EXPORT CHANGED THE FILE LIST of", r.stdout)
        with open(self.patch_path(p)) as f:
            self.assertEqual(f.read(), diff)

    def test_export_writes_no_empty_diff(self):
        r = self.run_script("--export")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(os.listdir(self.patches), [])

    def test_revert_leaves_project_clean(self):
        p = "system/sepolicy"
        self.make_patch(p)
        self.apply_tree(p)
        self.git(p, "add", "-N", "private/new.cil")     # something marked the created file
        r = self.run_script("--revert")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.git(p, "status", "--porcelain"), "")


if __name__ == "__main__":
    unittest.main()
