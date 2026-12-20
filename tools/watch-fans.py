#!/usr/bin/env python3
"""Fan and temperature guard for a test Android on the VAVA Chroma.

Follows VAVA's fan app (com.smc.common) through adb logcat: its temperature request every 5 s
("AT+Temperature#NtcCw1:62,NtcBlueLaser1:57,...") and the fan speeds it sets. Shuts the projector
down (reboot -p) if the app never reports a temperature, or if any sensor goes past a limit set
below VAVA's own 70 C power-off.

  watch-fans.py [SERIAL] [--no-shutdown]   (default SERIAL: CHROMA_IP from chroma.conf)
Prints one line per change: "temps ...", "fans ...", "SHUTDOWN: reason", "STOP: reason".
"""
import re, subprocess, sys, time

# adb and the default projector address come from tools/config.sh (chroma.conf).
import os
_cfg = dict(l.split("=", 1) for l in subprocess.run(
    ["sh", "-c", '. "$0"/config.sh && echo ADB=$ADB && echo CHROMA_SERIAL=$CHROMA_SERIAL',
     os.path.dirname(os.path.abspath(__file__))], capture_output=True, text=True).stdout.split())
ADB = _cfg.get("ADB", "adb")
SERIAL = sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith("-") else _cfg.get("CHROMA_SERIAL", "")
if not SERIAL:
    sys.exit("Give the projector's address (watch-fans.py 192.168.x.y:5555) or set CHROMA_IP in chroma.conf")
ARMED = "--no-shutdown" not in sys.argv
LIMITS = {"NtcCw1": 68}          # color wheel: 62 C at idle on Android 9
DEFAULT_LIMIT = 64               # lasers, DMD, ambient: 57 C max at idle on Android 9
FIRST_TEMP_WITHIN = 120          # s after boot completed


def adb(*a, timeout=20):
    try:
        return subprocess.run([ADB, "-s", SERIAL, *a], capture_output=True, text=True, timeout=timeout).stdout
    except Exception:
        return ""


def connect():
    try:
        subprocess.run([ADB, "connect", SERIAL], capture_output=True, timeout=15)
    except subprocess.TimeoutExpired:
        pass


def say(m):
    print(time.strftime("%H:%M:%S"), m, flush=True)


def shutdown(reason):
    say(("SHUTDOWN: " if ARMED else "WOULD SHUT DOWN: ") + reason)
    if ARMED:
        adb("root"); time.sleep(3); connect()
        adb("shell", "reboot -p")
    sys.exit(0)


booted_at, last_temp, last_fans, last_seen = None, None, None, None
start = time.time()
while time.time() - start < 3600:
    try:
        connect()
    except subprocess.TimeoutExpired:
        pass
    if booted_at is None:
        if adb("shell", "getprop sys.boot_completed").strip() == "1":
            booted_at = time.time(); say("boot completed: Android " + adb("shell", "getprop ro.build.version.release").strip())
        else:
            time.sleep(5); continue
    log = adb("logcat", "-d", "-t", "400", timeout=30)
    temps = re.findall(r"AT\+Temperature#([A-Za-z0-9:,]+)", log)
    if temps:
        t = dict((k, int(v)) for k, v in re.findall(r"(Ntc\w+?):(-?\d+)", temps[-1]))
        if t != last_temp:
            say("temps " + " ".join(f"{k[3:]}={v}" for k, v in t.items())); last_temp = t
        last_seen = time.time()
        for k, v in t.items():
            if v >= LIMITS.get(k, DEFAULT_LIMIT):
                shutdown(f"{k} at {v} C (limit {LIMITS.get(k, DEFAULT_LIMIT)})")
    fans = adb("shell", "for i in 1 2 3 4 5; do settings get global fan${i}_percent; done").split()
    if fans != last_fans:
        say("fans " + " ".join(fans) + " % (fan app setting)"); last_fans = fans
    if last_seen is None and time.time() - booted_at > FIRST_TEMP_WITHIN:
        shutdown(f"no temperature report from the fan app within {FIRST_TEMP_WITHIN} s of boot")
    if last_seen is not None and time.time() - last_seen > 60:
        shutdown("temperature reports stopped for 60 s")
    time.sleep(5)
say("STOP: 1 h watch done")
