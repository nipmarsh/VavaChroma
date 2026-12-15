#!/usr/bin/env python3
"""Reads the VAVA Chroma's status over its network ADB and prints it as JSON. Changes nothing on the projector.

    python3 vava_status.py <projector-ip>

Prints {"power": "off"} when the projector cannot be reached: its network is down while it "sleeps".
Only needs Python's standard library, so it runs as is inside Home Assistant.
"""
import json
import re
import socket
import struct
import sys

# VAVA's own service asks for the temperatures every 5 seconds and logs the answer: read the last one.
CMD = (
    "logcat -d -s HidlProjectorListener | grep 'Temperature#' | tail -n 1; "
    "dumpsys window windows | grep mCurrentFocus; "
    "for k in light_model light_brightness fan1_percent; do echo \"$k=$(settings get global $k)\"; done; "
    "sh /data/local/tmp/chroma-cec-standby.sh status && echo watcher=on || echo watcher=off"
)


def adb_shell(host, command):
    with socket.create_connection((host, 5555), 4) as s:
        s.settimeout(12)
        f = s.makefile("rb")

        def send(cmd, a, b, data=b""):
            magic = struct.unpack("<I", cmd)[0] ^ 0xFFFFFFFF
            s.sendall(struct.pack("<4s5I", cmd, a, b, len(data), sum(data), magic) + data)

        def recv():
            cmd, a, _, size, _, _ = struct.unpack("<4s5I", f.read(24))
            return cmd, a, f.read(size)

        send(b"CNXN", 0x01000000, 4096, b"host::\0")
        if recv()[0] != b"CNXN":
            raise OSError("ADB refused the connection")
        send(b"OPEN", 1, 0, b"shell:" + command.encode() + b"\0")
        out = b""
        while True:
            cmd, remote, data = recv()
            if cmd == b"WRTE":
                out += data
                send(b"OKAY", 1, remote)
            elif cmd == b"CLSE":
                return out.decode(errors="replace")


def parse(text):
    status = {"power": "on"}
    for key, value in re.findall(r"Ntc(\w+?)1:(-?\d+)", text):
        status[key.lower()] = int(value)
    focus = re.search(r"mCurrentFocus=Window\{\S+ \S+ ([\w.]+)", text)
    app = focus.group(1) if focus else ""
    if app == "com.mediatek.wwtv.tvcenter":
        status["screen"] = "HDMI"
    elif app.startswith("com.smc."):
        status["screen"] = "VAVA"
    else:
        status["screen"] = app or "unknown"
    status.update(re.findall(r"^(light_model|light_brightness|fan1_percent|watcher)=(\w+)", text, re.M))
    return status


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: vava_status.py <projector-ip>")
    try:
        print(json.dumps(parse(adb_shell(sys.argv[1], CMD))))
    except (OSError, struct.error):
        print(json.dumps({"power": "off"}))
