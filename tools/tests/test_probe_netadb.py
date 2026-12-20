"""chroma-probe.sh netadb on|off (Settings > Toolbox > Network debugging, release builds): the request file must be
Prism's (uid, 0600, plain file, one link, at most 16 bytes, fresh, exact text) and is deleted whatever the answer;
"on" needs Global adb_enabled=1 and sets only service.adb.tcp.port 5555 and restarts the daemon; test builds change
nothing. tool_dir makes the request folder at each start. Run: python3 -m unittest tools/tests/test_probe_netadb.py"""
import os
import re
import shutil
import subprocess
import tempfile
import time
import unittest

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "aosp", "device", "chroma")
PROBE = os.path.join(ROOT, "prebuilt", "chroma-probe.sh")

# toybox stat -c '%u %a %h %s %Y' (no link followed) for macOS/Linux test hosts
STAT = r'''_stat() {
    [ "$1" = -c ] || return 1
    python3 -c '
import os, sys
fmt, path = sys.argv[1], sys.argv[2]
try:
    st = os.lstat(path)
except OSError:
    sys.exit(1)
v = {"u": str(st.st_uid), "a": "%o" % (st.st_mode & 0o7777), "h": str(st.st_nlink), "s": str(st.st_size),
     "Y": str(int(st.st_mtime))}
print(" ".join(v[p[1]] for p in fmt.split()))
' "$2" "$3"
}
'''


def fn(name):
    m = re.search(r"^%s\(\) \{\n(.*?)^\}\n" % name, open(PROBE).read(), re.S | re.M)
    assert m, name + "() not found"
    return m.group(0)


class Netadb(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.mkdtemp(prefix="probe-netadb-")
        self.addCleanup(shutil.rmtree, self.t, True)
        self.tool = self.t + "/data/chroma/tool"
        self.prism = self.t + "/data/data/org.prism.projector"
        os.makedirs(self.prism)
        os.makedirs(self.tool + "/in", 0o700)

    def request(self, text="netadb-on\n", mode=0o600, age=0):
        f = self.tool + "/in/REQUEST"
        with open(f, "w") as h:
            h.write(text)
        os.chmod(f, mode)
        if age:
            past = time.time() - age
            os.utime(f, (past, past))
        return f

    def run_sh(self, call, debug=False, adb_enabled="1", prism_uid=None):
        for f in ("log", "props"):
            if os.path.exists(self.t + "/" + f):
                os.remove(self.t + "/" + f)
        code = (fn("tool_dir") + fn("take_tool_request") + fn("netadb")) \
            .replace("/data/data/org.prism.projector", self.prism)
        script = ("TOOL=%s\nDEBUG=%s\n" % (self.tool, "1" if debug else "0")
                  + STAT
                  + ('stat() { if [ "$3" = "%s" ]; then echo %s; else _stat "$@"; fi; }\n' % (self.prism, prism_uid)
                     if prism_uid is not None else 'stat() { _stat "$@"; }\n')
                  + "chown() { :; }\nsync() { :; }\n"
                  + 'log() { echo "$*" >> %s/log; }\n' % self.t
                  + 'setprop() { echo "$1=$2" >> %s/props; }\n' % self.t
                  + 'settings() { [ "$*" = "get global adb_enabled" ] && echo %s; }\n' % adb_enabled
                  + code + "\n" + call + "\necho rc=$?\n")
        r = subprocess.run([os.environ.get("TEST_SHELL", "sh"), "-c", script], capture_output=True, text=True)
        self.out = r.stdout
        self.log = self.read(self.t + "/log") or ""
        self.props = (self.read(self.t + "/props") or "").splitlines()
        return r

    def read(self, p):
        return open(p).read() if os.path.exists(p) else None

    def assertRefused(self):
        self.assertIn("rc=1", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle"])
        self.assertFalse(os.path.lexists(self.tool + "/in/REQUEST"))

    # ---- on / off
    def test_on(self):
        self.request()
        self.run_sh("netadb on")
        self.assertIn("rc=0", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle", "service.adb.tcp.port=5555", "ctl.restart=adbd"])
        self.assertFalse(os.path.exists(self.tool + "/in/REQUEST"))

    def test_off(self):
        self.request("netadb-off\n")
        self.run_sh("netadb off", adb_enabled="0")
        self.assertIn("rc=0", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle", "service.adb.tcp.port=0", "ctl.stop=adbd"])

    def test_on_refused_while_android_debugging_off(self):
        self.request()
        self.run_sh("netadb on", adb_enabled="0")
        self.assertRefused()
        self.assertIn("Android debugging is off", self.log)

    def test_test_build_changes_nothing(self):
        f = self.request()
        self.run_sh("netadb on", debug=True)
        self.assertIn("rc=0", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle"])
        self.assertTrue(os.path.exists(f))      # not taken: the test build's adb is the probe's

    def test_unknown_word(self):
        self.request()
        self.run_sh("netadb report")
        self.assertIn("rc=1", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle"])

    # ---- the request file's checks
    def test_no_request(self):
        self.run_sh("netadb on")
        self.assertRefused()

    def test_word_for_the_other_verb(self):
        self.request("netadb-off\n")
        self.run_sh("netadb on")
        self.assertRefused()

    def test_text_not_exact(self):
        for text in ("netadb-on", "netadb-on\n\n", "netadb-on \n", "netadb-onn\n", "NETADB-ON\n", "netadb-on\r"):
            with self.subTest(text=text):
                self.request(text)
                self.run_sh("netadb on")
                self.assertRefused()

    def test_too_big(self):
        self.request("netadb-on\n" + "x" * 20)
        self.run_sh("netadb on")
        self.assertRefused()

    def test_mode_not_0600(self):
        for mode in (0o644, 0o640, 0o400, 0o700, 0o4600):
            with self.subTest(mode=oct(mode)):
                self.request(mode=mode)
                self.run_sh("netadb on")
                self.assertRefused()

    def test_stale(self):
        self.request(age=301 + 5)
        self.run_sh("netadb on")
        self.assertRefused()

    def test_from_the_future(self):
        f = self.request()
        future = time.time() + 3600
        os.utime(f, (future, future))
        self.run_sh("netadb on")
        self.assertRefused()

    def test_symlink(self):
        os.makedirs(self.t + "/elsewhere")
        target = self.t + "/elsewhere/r"
        with open(target, "w") as h:
            h.write("netadb-on\n")
        os.chmod(target, 0o600)
        os.symlink(target, self.tool + "/in/REQUEST")
        self.run_sh("netadb on")
        self.assertRefused()
        self.assertTrue(os.path.exists(target))     # the link goes, not what it points at

    def test_hard_link(self):
        f = self.request()
        os.link(f, self.t + "/second")
        self.run_sh("netadb on")
        self.assertRefused()

    def test_directory(self):
        os.makedirs(self.tool + "/in/REQUEST")
        self.run_sh("netadb on")
        self.assertIn("rc=1", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle"])

    def test_other_owner(self):
        self.request()
        self.run_sh("netadb on", prism_uid=os.getuid() + 1)
        self.assertRefused()

    def test_prism_uid_unknown_or_root(self):
        for uid in ("", "0"):
            with self.subTest(uid=uid):
                self.request()
                self.run_sh("netadb on", prism_uid=uid)
                self.assertRefused()

    def test_in_folder_is_a_link(self):
        shutil.rmtree(self.tool + "/in")
        os.makedirs(self.t + "/elsewhere", 0o700)
        os.symlink(self.t + "/elsewhere", self.tool + "/in")
        self.request()
        self.run_sh("netadb on")
        self.assertIn("rc=1", self.out)
        self.assertEqual(self.props, ["sys.chroma.tool=idle"])

    # ---- tool_dir (each start)
    def test_tool_dir_clears_old_requests(self):
        self.request()
        with open(self.tool + "/in/REQUEST.tmp", "w") as h:
            h.write("x")
        self.run_sh("tool_dir")
        self.assertIn("rc=0", self.out)
        self.assertEqual(os.listdir(self.tool + "/in"), [])
        self.assertEqual(oct(os.stat(self.tool).st_mode & 0o777), "0o711")
        self.assertEqual(oct(os.stat(self.tool + "/in").st_mode & 0o777), "0o700")

    def test_tool_dir_replaces_links(self):
        shutil.rmtree(self.tool)
        os.makedirs(self.t + "/elsewhere")
        os.symlink(self.t + "/elsewhere", self.tool)
        self.run_sh("tool_dir")
        self.assertFalse(os.path.islink(self.tool))
        self.assertTrue(os.path.isdir(self.tool + "/in"))
        self.assertEqual(os.listdir(self.t + "/elsewhere"), [])

    def test_tool_dir_without_prism(self):
        shutil.rmtree(self.prism)
        shutil.rmtree(self.tool)
        self.run_sh("tool_dir")
        self.assertIn("rc=1", self.out)
        self.assertFalse(os.path.exists(self.tool + "/in"))
        self.assertIn("Prism's data folder not found", self.log)


if __name__ == "__main__":
    unittest.main()
