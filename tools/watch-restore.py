#!/usr/bin/env python3
"""Watch the projector through the AmbiVision camera and the network until Android is up.

Prints one line per state change (for a Monitor). Wakes the projector by voice only when the
screen has been dark for 60 s after an install/restore screen was seen, and the projector is
not on the network; at most 3 tries, 3 minutes apart.
"""
import os, struct, subprocess, sys, tempfile, time

TOOLS = os.path.dirname(os.path.abspath(__file__))
# Settings come from tools/config.sh (chroma.conf), read through the shell.
_cfg = dict(l.split("=", 1) for l in subprocess.run(
    ["sh", "-c", '. "$0"/config.sh && echo CHROMA_IP=$CHROMA_IP && echo CHROMA_SERIAL=$CHROMA_SERIAL && echo ADB=$ADB', TOOLS],
    capture_output=True, text=True).stdout.split())
IP, SERIAL, ADB = _cfg.get("CHROMA_IP", ""), os.environ.get("E", _cfg.get("CHROMA_SERIAL", "")), _cfg.get("ADB", "adb")
if not IP:
    sys.exit("Set the projector's address first: CHROMA_IP=192.168.x.y in chroma.conf")
tmp = tempfile.mkdtemp()


def screen():
    """Mean (r, g, b) of the centre of the projected picture, or None."""
    jpg, bmp = os.path.join(tmp, "s.jpg"), os.path.join(tmp, "s.bmp")
    subprocess.run([os.path.join(TOOLS, "screen-photo.sh"), jpg], capture_output=True)
    if subprocess.run(["sips", "-s", "format", "bmp", "-z", "9", "16", jpg, "--out", bmp],
                      capture_output=True).returncode:
        return None
    d = open(bmp, "rb").read()
    off, w, h, bpp = struct.unpack_from("<I", d, 10)[0], *struct.unpack_from("<ii", d, 18), struct.unpack_from("<H", d, 28)[0]
    bp = bpp // 8; row = (w * bp + 3) & ~3; s = [0, 0, 0]; n = 0
    for y in range(2, 5):           # rows 2..4 from the top, where the picture's text band is
        for x in range(4, 12):
            p = off + (y if h < 0 else h - 1 - y) * row + x * bp
            b, g, r = d[p], d[p + 1], d[p + 2]
            s[0] += r; s[1] += g; s[2] += b; n += 1
    return tuple(v // n for v in s)


def kind(rgb):
    if rgb is None: return "unknown"
    r, g, b = rgb
    if b > 120 and b > r + 40: return "blue (install screen)"
    if max(rgb) < 70: return "dark"
    return "picture"


def net():
    return subprocess.run(["nc", "-z", "-G", "2", IP, "5555"], capture_output=True).returncode == 0


def booted():
    subprocess.run([ADB, "connect", SERIAL], capture_output=True, timeout=15)
    r = subprocess.run([ADB, "-s", SERIAL, "shell", "getprop sys.boot_completed; getprop ro.build.version.release"],
                       capture_output=True, text=True, timeout=15)
    v = r.stdout.split()
    return v[1] if len(v) == 2 and v[0] == "1" else None


def say(m):
    print(time.strftime("%H:%M:%S"), m, flush=True)


last, seen_install, dark_since, wakes, last_wake = None, False, None, 0, 0
start = time.time()
while time.time() - start < 3600:
    if net():
        try:
            v = booted()
        except Exception:
            v = None
        if v:
            say(f"ANDROID UP: Android {v}")
            sys.exit(0)
    k = kind(screen())
    if k != last:
        say(f"screen: {k}")
        last = k
    if k.startswith("blue"):
        seen_install, dark_since = True, None
    elif k == "dark" and seen_install and not net():
        dark_since = dark_since or time.time()
        if time.time() - dark_since > 60 and wakes < 3 and time.time() - last_wake > 180:
            subprocess.run(["say", "-v", "Thomas", "OK Google. [[slnc 1500]] Allume la télé."])
            wakes += 1; last_wake = time.time()
            say(f"voice wake {wakes} (screen dark {int(time.time() - dark_since)} s, no network)")
    else:
        dark_since = None
    if wakes >= 3 and time.time() - last_wake > 180:
        say("STUCK: 3 voice wakes, still dark and off the network")
        sys.exit(1)
    time.sleep(15)
say("TIMEOUT after 1 h")
