#!/usr/bin/env python3
"""VAVA setup wizard (GFBootWizard): its confirmation window (ConfirmWindow, e.g. "Remote Connected
Successfully!") closes on Back. Right after the remote pairs, one Back key arrives from the infrared side,
0.6 s after the window opens: the window closed before it could be read, and as the pairing page had
already stopped listening, the wizard stayed stuck on it. org.chroma.compat.WizardHook ignores Back for the
first 2 s of the window.

The wizard ends by opening Alexa's sign-in (TimeZoneFragment), right after turning itself off. Alexa opened
inside the wizard's own task, and Android 13 closes every activity of a task whose app is turned off, so the
sign-in vanished after one second. It now opens in a task of its own (FLAG_ACTIVITY_NEW_TASK).

usage: hook-bootwizard.py SMALI_DIR  prints what it hooked in that dex: 1 = confirmation window,
2 = Alexa sign-in, 3 = both, 0 = neither (each class is in one dex only).
"""
import os
import sys

F = 'com/smc/gf/bootwizard/widget/ConfirmWindow.smali'
SHOW = '.method public show()V\n    .registers 3\n'
SHOWN = '    invoke-static {p0}, Lorg/chroma/compat/WizardHook;->shown(Ljava/lang/Object;)V\n'
KEY = '.method public onKeyDown(ILandroid/view/KeyEvent;)Z\n    .registers 4\n'
IGNORE = ('    invoke-static {p0, p1}, Lorg/chroma/compat/WizardHook;->ignoreKey(Ljava/lang/Object;I)Z\n'
          '    move-result v0\n'
          '    if-eqz v0, :chroma_key_ok\n'
          '    const/4 v0, 0x1\n'
          '    return v0\n'
          '    :chroma_key_ok\n')


ALEXA_F = 'com/smc/gf/bootwizard/timezone/TimeZoneFragment.smali'
ALEXA = ('    const-string v4, "com.zeasn.avscore.action.AVS_LOGIN"\n\n'
         '    invoke-direct {v3, v4}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V\n')
NEW_TASK = ('    const/high16 v4, 0x10000000\n'
            '    invoke-virtual {v3, v4}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;\n')


def confirm_window(d):
    p = os.path.join(d, F)
    if not os.path.exists(p):
        return 0
    s = open(p).read()
    if 'WizardHook' in s:
        return 1
    if s.count(SHOW) != 1 or s.count(KEY) != 1:
        raise SystemExit('ConfirmWindow: unexpected shape')
    open(p, 'w').write(s.replace(SHOW, SHOW + SHOWN).replace(KEY, KEY + IGNORE))
    return 1


def alexa_sign_in(d):
    p = os.path.join(d, ALEXA_F)
    if not os.path.exists(p):
        return 0
    s = open(p).read()
    if NEW_TASK in s:
        return 2
    if s.count(ALEXA) != 1:
        raise SystemExit('TimeZoneFragment: Alexa sign-in call has an unexpected shape')
    open(p, 'w').write(s.replace(ALEXA, ALEXA + NEW_TASK))
    return 2


def main():
    print(confirm_window(sys.argv[1]) | alexa_sign_in(sys.argv[1]))


if __name__ == '__main__':
    main()
