#!/bin/bash
# Prints the texts on the projector's screen (through uiautomator; works with the image off), after
# running the optional shell commands given as arguments (e.g. "input keyevent DPAD_DOWN").
. "$(dirname "$0")/../config.sh"
for c in "$@"; do timeout 30 "$ADB" -s "$CHROMA_SERIAL" shell "$c"; sleep 1.5; done
timeout 60 "$ADB" -s "$CHROMA_SERIAL" shell 'dumpsys activity activities | grep -m1 topResumedActivity; uiautomator dump /data/local/tmp/ui.xml >/dev/null && cat /data/local/tmp/ui.xml' |
python3 -c '
import sys, re
s = sys.stdin.read()
print(s.split("<?xml")[0].strip())
nodes = re.findall(r"<node [^>]*>", s)
out = []
for n in nodes:
    t = re.search(r"text=\"([^\"]*)\"", n).group(1)
    f = "focused=\"true\"" in n
    if t: out.append(("[" + t + "]") if f else t)
    elif f: out.append("[*focus " + re.search(r"class=\"([^\"]*)\"", n).group(1).split(".")[-1] + "]")
print(" | ".join(out))'
