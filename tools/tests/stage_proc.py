"""Runs a projector-check stage in its own process group, so nothing it starts can outlive the test.

run_stage() returns a CompletedProcess-like object with .returncode, .stdout, .stderr (text) and .leftovers: the
processes of the group still alive after the stage's main process ended (they are then killed). A stage must leave
none: its logcat capture and filters end with it.
"""
import os
import signal
import subprocess
import time


class Result:
    pass


def group_members(pgid):
    out = subprocess.run(["ps", "-axo", "pid=,pgid=,command="], capture_output=True, text=True).stdout
    found = []
    for l in out.splitlines():
        f = l.split(None, 2)
        if len(f) >= 2 and f[1] == str(pgid):
            found.append(l.strip())
    return found


def run_stage(cmd, env, timeout=400, on_start=None):
    import tempfile
    with tempfile.TemporaryFile() as fo, tempfile.TemporaryFile() as fe:
        # files, not pipes: a process left behind holding a pipe would keep the test waiting
        if cmd[0] == "bash":   # argv0 "hmtest-stage": a test's stage (and its forks) tells itself from a real run
            cmd = ["bash", "-c", 'exec -a hmtest-stage bash "$@"', "hmtest-stage"] + list(cmd[1:])
        p = subprocess.Popen(cmd, env=env, stdout=fo, stderr=fe, start_new_session=True)
        try:
            if on_start:
                on_start(p)
            p.wait(timeout=timeout)
        finally:
            time.sleep(0.3)                # what the stage killed at its end is gone by now
            left = [l for l in group_members(p.pid) if not l.startswith("%d " % p.pid)]
            try:
                os.killpg(p.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            p.wait()
        fo.seek(0); fe.seek(0)
        r = Result()
        r.returncode, r.stdout, r.stderr, r.leftovers = p.returncode, fo.read().decode(), fe.read().decode(), left
    return r
