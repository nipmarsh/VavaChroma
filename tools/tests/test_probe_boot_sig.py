"""Test builds only: chroma-probe.sh's early phase logs one probe.log line per start (boot_sig) to classify a dark
start afterwards (2026-12-19, second-restart-dark-report.md section 6): the kernel's wake signature, the MBOOT env's
chroma_cid, the boot token file and the uptime (never misc). Read only. The function runs with sh on a temp
tree (dmesg, sleep and the device paths stubbed); the release audit refuses it outside the ro.debuggable gate.
Run: python3 -m unittest tools.tests.test_probe_boot_sig -v"""
import os
import re
import subprocess
import tempfile
import unittest

from tools.tests.test_ota_probe import PROBE, MPOOL, env_block, function, text

MISC = "/dev/block/platform/mstar_mci.0/by-name/misc"
DMESG = ("[    7.786134] init: processing action (post-fs)\n"
         "[   21.240422] [GLUE]_MTGPDWNC_GetWakeupReason[3136]_u4MTWakeupSource = 52 \n"
         "[   21.240427] [GLUE]_MTGPDWNC_GetWakeupReason[3158]u4WakeupReason = 0 \n")


def code(s):
    return "\n".join(l for l in s.splitlines() if not l.strip().startswith("#"))


class BootSig(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.mkdtemp()
        self.addCleanup(subprocess.run, ["rm", "-rf", self.t])
        os.makedirs(self.t + "/chroma")
        with open(self.t + "/uptime", "w") as f:
            f.write("14.27 30.11\n")
        with open(self.t + "/misc", "wb") as f:
            f.write(b"boot-poweron\0\0\0\0" + b"\xff" * 16 + b"later-bytes-not-read")

    def run_sig(self, dmesg=DMESG, cid="chroma_cid=63", token=b"b"):
        env_block(self.t, [cid, "chroma_armed=1"])
        if token is not None:
            with open(self.t + "/chroma/bootok", "wb") as f:
                f.write(token)
        with open(self.t + "/dmesg", "w") as f:
            f.write(dmesg)
        body = function("boot_sig")
        for a, b in ((MPOOL, self.t + "/MPOOL"), (MISC, self.t + "/misc"), ("/proc/uptime", self.t + "/uptime"),
                     ("/data/chroma", self.t + "/chroma")):
            body = body.replace(a, b)
        before = {n: open(os.path.join(self.t, n), "rb").read() for n in ("MPOOL", "misc")}
        script = """
log() { echo "$*" >> %(t)s/log; }
dmesg() { cat %(t)s/dmesg; }
sleep() { echo x >> %(t)s/slept; }
%(body)s
boot_sig
""" % {"t": self.t, "body": body}
        r = subprocess.run(["sh", "-c", script], capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        for n, b in before.items():                     # read only
            self.assertEqual(open(os.path.join(self.t, n), "rb").read(), b, n)
        p = self.t + "/log"
        lines = open(p).read().splitlines() if os.path.exists(p) else []
        self.assertEqual(len(lines), 1, lines)          # one line per start
        return lines[0]

    def slept(self):
        p = self.t + "/slept"
        return len(open(p).read().splitlines()) if os.path.exists(p) else 0

    def test_voice_wake_line(self):
        l = self.run_sig()
        self.assertTrue(l.startswith("boot sig: "), l)
        self.assertIn("wake=52/0", l)
        self.assertIn("wake_at=21.240422", l)
        self.assertIn("cid=63", l)
        self.assertIn("token=b", l)
        self.assertNotIn("misc", l)
        self.assertIn("up=14.27", l)
        self.assertEqual(self.slept(), 0)                # already in the kernel log: no wait

    def test_reset_signature_and_nothing_readable(self):
        l = self.run_sig(DMESG.replace("Source = 52", "Source = 0").replace("Reason = 0", "Reason = 6"),
                         cid="chroma_x=1", token=None)
        self.assertIn("wake=0/6", l)
        self.assertIn("cid=? ", l)
        self.assertIn("token=? ", l)

    def test_never_opens_misc(self):
        # rule: our code never opens misc, not even to read it (memory kernel-misc-note-allowed)
        self.assertNotIn("misc", function("boot_sig"))

    def test_waits_bounded_when_the_driver_never_prints(self):
        l = self.run_sig(dmesg="[ 1.0] nothing\n")
        self.assertIn("wake=?/?", l)
        self.assertIn("wake_at=?", l)
        n = self.slept()
        self.assertGreater(n, 0)
        self.assertLessEqual(n, 90)                     # bounded (2 s steps: at most about 3 min)

    def test_early_runs_it_in_the_background_after_the_debug_gate(self):
        s = code(text(PROBE))
        arm = s[s.index("\nearly)"):s.index("\nbooted)")]
        gate = arm.index('[ "$DEBUG" = 1 ] || exit 0')
        call = arm.index("(boot_sig &)")
        self.assertLess(gate, call)
        self.assertEqual(len(re.findall(r"\bboot_sig\b", s)), 2)   # the definition and that one call

    def test_read_only_body(self):
        b = code(function("boot_sig"))
        for banned in ("of=", "printf", "setprop", "mboot", "fw_setenv", "saveenv", " rm ", "chmod", "chown",
                       "1<>", "mkdir", "touch", "reboot"):
            self.assertNotIn(banned, b, banned)
        # the only redirections: 2>/dev/null
        for m in re.finditer(r"(\d?)>+\s*([^\s)]+)", b):
            self.assertEqual(m.group(2), "/dev/null", m.group(0))


if __name__ == "__main__":
    unittest.main()
