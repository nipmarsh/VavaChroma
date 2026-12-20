#!/usr/bin/env python3
# VAVA's AirPlay receiver (EAirPlay 8.9.15) closes its mirroring screen only when a TEARDOWN has no
# body, or a body naming the mirroring stream (streams: [{type: 110}]). Current macOS stops mirroring
# with a TEARDOWN whose body is an empty plist ({}): the app took that for "stop a video link"
# (playcontrol stopvideo) and left the mirroring screen open with a frozen picture.
# This keeps the video-link stop, then sends a body without "streams" down the same path as an empty
# TEARDOWN, which ends the whole session (and closes mirroring if this connection is the mirror one).
# Usage: fix-eairplay-teardown.py <baksmali dir>   (edits if.smali in place)
import re, sys, pathlib

f = pathlib.Path(sys.argv[1]) / "if.smali"
s = f.read_text()
start = s.index('" tearDown stream "')
body = s[start:start + 6000]

empty = re.search(r'if-lez v1, (:cond_\w+)', body)                      # empty body -> whole teardown
nostreams = re.search(r'const-string v3, "streams"\n(?:\s*\.line \d+\n)?'
                      r'\s*invoke-virtual \{v1, v3\}, Lfv;->c\(Ljava/lang/String;\)Z\n'
                      r'(?:\s*\.line \d+\n)?\s*move-result v3\n(?:\s*\.line \d+\n)?'
                      r'(\s*)if-eqz v3, (:cond_\w+)\n', body)
if not empty or not nostreams:
    sys.exit("EAirPlay: TEARDOWN code not found")
ind = nostreams.group(1).lstrip("\n")
new = (f"\n{ind}if-nez v3, :chroma_has_streams\n"
       f"{ind}invoke-static {{}}, Lhd;->a()Lhd;\n"
       f"{ind}move-result-object v1\n"
       f"{ind}invoke-virtual {{v1}}, Lhd;->E()V\n"
       f"{ind}goto {empty.group(1)}\n"
       f"{ind}:chroma_has_streams\n")
old = nostreams.group(0)
patched = old[:old.rindex(nostreams.group(1) + "if-eqz")] + new
s = s[:start] + body.replace(old, patched, 1) + s[start + 6000:]
f.write_text(s)
print(f"EAirPlay: TEARDOWN without streams now ends the session ({empty.group(1)})")
