#!/usr/bin/env python3
"""VAVA's eye protection warning (ProjectorSettings IrDetectBroadcastActivity), two changes (user 2026-12-20):

1. enter(): the light it sets while the warning shows is VAVA's lowest brightness level (Contants.LIGHT_R_G_B[0],
   level 1, the one Settings > brightness 1 uses) instead of level 2 (LIGHT_R_G_B[1]). Only the row of VAVA's own
   table changes: same command, same Y value, nothing else. Its exit() still sets the user's level back.
2. onCreate(): right after VAVA's setContentView, org.chroma.compat.EyeLook.apply(this) draws the Prism screen
   (EyeLook.java), keeping the views VAVA's code uses.

usage: hook-eye-protection.py SMALI_DIR  prints 1 when the warning is in that dex (hooked now or already), 0 when it
is not. Exit 1 when the methods are not in the expected shape (VAVA changed them).
"""
import os
import sys

F = 'com/smc/android/projectorsettings/IrDetectBroadcastActivity.smali'
CLS = 'Lcom/smc/android/projectorsettings/IrDetectBroadcastActivity;'
ENTER = '.method private enter()V\n'
CREATE = '.method protected onCreate(Landroid/os/Bundle;)V\n'
ROW = '    aget-object v2, v2, v3\n'          # v3 = 1: LIGHT_R_G_B[1] (also the G index and the GPIO value: kept)
ROW_MIN = '    aget-object v2, v2, v5\n'      # v5 = 0: LIGHT_R_G_B[0]
SET_V5 = '    const/4 v5, 0x0    # chroma: lowest brightness level while the warning shows (hook-eye-protection.py)\n\n'
SETCV = '    invoke-virtual {p0, v0}, %s->setContentView(I)V\n' % CLS
LOOK = ('    invoke-static {p0}, Lorg/chroma/compat/EyeLook;->apply(Landroid/app/Activity;)V'
        '    # chroma: Prism look (hook-eye-protection.py)\n')


def fail(msg):
    sys.stderr.write('hook-eye-protection: %s\n' % msg)
    raise SystemExit(1)


def method(s, sig):
    a = s.find(sig)
    if a < 0:
        fail('%s: %s not found' % (F, sig.strip()))
    return a, s.index('.end method', a)


def main():
    p = os.path.join(sys.argv[1], F)
    if not os.path.exists(p):
        print(0)
        return
    s = open(p).read()

    a, b = method(s, ENTER)
    body = s[a:b]
    if 'chroma: lowest brightness' not in body:
        if '.registers 6\n' not in body:
            fail('enter(): register count changed')
        if body.count('"AT+SetCurrent=R:"') != 1 or body.count(ROW) != 3 or ', v5' in body:
            fail('enter(): not the expected light command (one AT+SetCurrent, three LIGHT_R_G_B[1] reads)')
        if body.count('const/4 v3, 0x1\n') != 1 or body.count('const/16 v2, 0x64\n') != 1:
            fail('enter(): level or Y value changed')
        # 7 registers: p0 moves to v6, v5 is free for the row index
        body = body.replace('.registers 6\n', '.registers 7\n\n' + SET_V5, 1).replace(ROW, ROW_MIN)
        s = s[:a] + body + s[b:]

    a, b = method(s, CREATE)
    body = s[a:b]
    if 'EyeLook;->apply' not in body:
        if body.count(SETCV) != 1:
            fail('onCreate(): setContentView not found once')
        body = body.replace(SETCV, SETCV + '\n' + LOOK)
        s = s[:a] + body + s[b:]

    open(p, 'w').write(s)
    print(1)


if __name__ == '__main__':
    main()
