#!/usr/bin/env python3
"""Fake tools/mboot-env.py for tools/tests/test_ota_adb_sim.py: the MBOOT env of the fake projector of
fake-adb-ota-sim.sh (state files in $FAKE_DIR). get, and set NAME VALUE [...] in one save ("" deletes).
FAKE_MENV_FAIL=1: set fails, nothing changed. Every call goes to $FAKE_DIR/calls.log."""
import os
import sys

D = os.environ["FAKE_DIR"]
KEYS = [("bootcmd", None), ("chroma_armed", "armed"), ("chroma_cid", None), ("chroma_fail", "fail"),
        ("chroma_ota", "cota"), ("MstarUpgrade_complete", "complete"), ("upgrade_mode", "umode"),
        ("OadUpgradeStatus", "oadst"), ("chroma_probe", "probe"), ("chroma_probe_env", "probeenv"),
        ("UpgradeImage", "uimg")]
FIXED = {"bootcmd": "run chroma_check; mmc read.p 0x2300", "chroma_cid": "62"}


def st(name):
    try:
        with open(os.path.join(D, name)) as f:
            return f.read()
    except FileNotFoundError:
        return ""


with open(os.path.join(D, "calls.log"), "a") as f:
    f.write("mboot-env " + " ".join(repr(a) if a == "" else a for a in sys.argv[1:]) + "\n")
cmd = sys.argv[2]
if cmd == "get":
    for k, fn in KEYS:
        v = FIXED.get(k) if fn is None else st(fn)
        if v:
            print(f"{k}={v}")
elif cmd == "set" and len(sys.argv) >= 5 and len(sys.argv) % 2 == 1:
    if os.environ.get("FAKE_MENV_FAIL"):
        sys.exit("write failed at 0x2e0000")
    files = dict((k, fn) for k, fn in KEYS if fn)
    pairs = list(zip(sys.argv[3::2], sys.argv[4::2]))
    for k, _ in pairs:
        if k not in files:
            sys.exit(f"fake: unknown key {k}")
    for k, v in pairs:
        with open(os.path.join(D, files[k]), "w") as f:
            f.write(v)
    print("saved and verified both copies")
else:
    sys.exit("usage")
