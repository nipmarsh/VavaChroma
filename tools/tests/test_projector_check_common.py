"""The shared Python helpers of tools/projector-check.sh (COMMON_PY): log-time windows.

Right after a restart logcat still holds lines stamped with the clock before network time (12-31 ...). logcat
sorts them after today's lines, so the last line of the dump is not the end of the test (post-install run
2026-12-18 15:57: seven stages FAILed with a 'largest gap 1155816 s')."""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "projector-check.sh")


def common():
    with open(SCRIPT) as f:
        src = f.read()
    body = re.search(r"read -r -d '' COMMON_PY <<'PY'\n(.*?)\nPY\n", src, re.S).group(1)
    ns = {}
    exec(compile("import re\n" + body, "COMMON_PY", "exec"), ns)
    return ns


def temp(t):
    return f"12-18 {t}.000  4226  4649 I Prism   : status temperatures=cw:60 blue:55"


class LogEnd(unittest.TestCase):
    def setUp(self):
        self.ns = common()
        self.log = "\n".join([
            "12-18 05:59:00.000  1 1 I Prism   : first write",
            temp("05:59:05"), temp("05:59:10"), temp("05:59:15"),
            "12-18 05:59:18.000  1 1 I Prism   : last line of the test",
            "12-31 15:00:05.000  1 1 I init    : before network time",   # sorts last in the dump
        ])

    def test_restart_lines_are_not_the_end(self):
        ok, detail = self.ns["temp_coverage"](self.log, r"first write")
        self.assertTrue(ok, detail)
        self.assertIn("largest gap 5.0 s", detail)

    def test_real_gap_still_fails(self):
        log = self.log.replace(temp("05:59:10") + "\n", "").replace(temp("05:59:15") + "\n", "")
        ok, detail = self.ns["temp_coverage"](log, r"first write")
        self.assertFalse(ok, detail)

    def test_bright_seconds_ignores_restart_lines(self):
        log = "\n".join([
            "12-18 05:59:00.000  1 1 I Prism   : light write x row=8 result=ok ",
            "12-18 05:59:20.000  1 1 I Prism   : last line",
            "12-31 15:00:05.000  1 1 I init    : before network time",
        ])
        total, n, still = self.ns["bright_seconds"](log)
        self.assertEqual((total, n, still), (20.0, 1, True))


class AvcKnown(unittest.TestCase):
    def test_bluetooth_in_zygote_domain_is_known(self):
        ns = common()
        a = ('12-18 06:03:23.359  9451  9451 I prism.projector: type=1400 audit(0.0:17031): avc: denied { call } for '
             'scontext=u:r:platform_app:s0:c512,c768 tcontext=u:r:zygote:s0 tclass=binder permissive=1 app=org.prism.projector')
        b = ('avc: denied { transfer } for comm="prism.projector" scontext=u:r:platform_app:s0:c512,c768 '
             'tcontext=u:r:zygote:s0 tclass=binder permissive=1 app=org.prism.projector')
        c = ('avc: denied { call } for comm="binder:4473_2" scontext=u:r:zygote:s0 '
             'tcontext=u:r:platform_app:s0:c512,c768 tclass=binder permissive=1')
        for l in (a, b, c):
            self.assertTrue(ns["avc_known"](l), l)
        other = ('avc: denied { read } for comm="prism.projector" name="x" scontext=u:r:platform_app:s0:c512,c768 '
                 'tcontext=u:object_r:system_data_file:s0 tclass=file permissive=1')
        self.assertFalse(ns["avc_known"](other))

    def test_mediatek_tv_library_in_prism_is_known(self):
        ns = common()
        ctx = 'scontext=u:r:platform_app:s0:c512,c768 '
        known = [
            'avc: denied { open } for comm="Prism-tvconfig-" path="/dev/mtal_media" dev="tmpfs" ' + ctx +
            'tcontext=u:object_r:mtal_device:s0 tclass=chr_file permissive=1 app=org.prism.projector',
            'avc: denied { read write } for name="mtal_media" dev="tmpfs" ' + ctx +
            'tcontext=u:object_r:mtal_device:s0 tclass=chr_file permissive=1 app=org.prism.projector',
            'avc: denied { create } for comm="mtnetlink_18629" ' + ctx + 'tcontext=u:r:platform_app:s0:c512,c768 '
            'tclass=netlink_kobject_uevent_socket permissive=1 app=org.prism.projector',
        ]
        for l in known:
            self.assertTrue(ns["avc_known"](l), l)
        unknown = [
            # another domain on the same device: not ours to excuse
            'avc: denied { open } for path="/dev/mtal_media" scontext=u:r:untrusted_app:s0:c1,c256 '
            'tcontext=u:object_r:mtal_device:s0 tclass=chr_file permissive=1',
            # another device file of the mtal type
            'avc: denied { open } for path="/dev/mtal_other" ' + ctx +
            'tcontext=u:object_r:mtal_device:s0 tclass=chr_file permissive=1',
            # a permission the library does not use
            'avc: denied { unlink } for name="mtal_media" ' + ctx +
            'tcontext=u:object_r:mtal_device:s0 tclass=chr_file permissive=1',
        ]
        for l in unknown:
            self.assertFalse(ns["avc_known"](l), l)


if __name__ == "__main__":
    unittest.main()
