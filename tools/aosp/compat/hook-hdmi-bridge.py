#!/usr/bin/env python3
"""VAVA ProjectorSettings: start org.chroma.compat.HdmiBridge from PoweronService.onCreate, so the HDMI quick
panel's "HDMI2.0", "Aspect ratio" and "CEC Function" rows reach the hardware again (see HdmiBridge.java: on
Android 9 MediaTek's TvSettingsPlus did this, Android 13 has no such service). PoweronService runs as system
from boot (chroma-smc.sh) and is restarted with its process, so onCreate is the one place that always runs.

One call is added straight after onCreate's invoke-super; nothing else changes.

usage: hook-hdmi-bridge.py SMALI_DIR  prints 1 when PoweronService is in that dex (hooked now or already),
0 when it is not. Exit 1 when onCreate is there but not in the expected shape (VAVA changed it).
"""
import os
import sys

F = 'com/smc/android/projectorsettings/PoweronService.smali'
SIG = '.method public onCreate()V'
SUPER = '    invoke-super {p0}, Landroid/app/Service;->onCreate()V\n'
CALL = ('\n    # chroma: carries the HDMI quick panel settings to the hardware (hook-hdmi-bridge.py)\n'
        '    invoke-static {p0}, Lorg/chroma/compat/HdmiBridge;->start(Landroid/content/Context;)V\n')


def fail(msg):
    sys.stderr.write('hook-hdmi-bridge: %s\n' % msg)
    raise SystemExit(1)


def main():
    p = os.path.join(sys.argv[1], F)
    if not os.path.exists(p):
        print(0)
        return
    s = open(p).read()
    if 'Lorg/chroma/compat/HdmiBridge;->start' in s:
        print(1)
        return
    a = s.find(SIG + '\n')
    if a < 0:
        fail('%s: onCreate()V not found' % F)
    b = s.index('.end method', a)
    body = s[a:b]
    if body.count(SUPER) != 1:
        fail('%s: onCreate has %d Service.onCreate super calls, expected 1' % (F, body.count(SUPER)))
    body = body.replace(SUPER, SUPER + CALL)
    open(p, 'w').write(s[:a] + body + s[b:])
    print(1)


if __name__ == '__main__':
    main()
