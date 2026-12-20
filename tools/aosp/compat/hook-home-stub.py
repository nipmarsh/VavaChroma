#!/usr/bin/env python3
"""VAVA ProjectorSettings home stub (HomeActivity, HOME priority 1): its goHome() opened VAVA's launcher by name.

1. The target becomes Prism's HomeForwarder (org.prism.projector/.HomeForwarder), which opens the home screen chosen
   in Personalization > Interface.
2. The stub is only reached when Prism's own Home (priority 2) cannot be, so Prism may be disabled or broken: then the
   forwarder is gone too. goHome()'s startActivity had no try/catch, so the HOME activity crashed and Android started
   it again, a crash loop. Now a failed start opens Android's TV Settings (android.settings.SETTINGS: every app, with
   Open); if that fails too the stub just finishes, as before. Never a crash.

usage: hook-home-stub.py SMALI_DIR  prints 1 when the home stub is in that dex (hooked now or already), 0 when it is
not. Exit 1 when goHome() is there but not in the expected shape (VAVA changed it).
"""
import os
import sys

F = 'com/smc/android/projectorsettings/HomeActivity.smali'
CLS = 'Lcom/smc/android/projectorsettings/HomeActivity;'
SIG = '.method private goHome()V'
OLD_PKG = '"com.appo.launcher6"'
OLD_CLS = '"com.appo.launcher6.ui.activities.MainActivity"'
NEW_PKG = '"org.prism.projector"'
NEW_CLS = '"org.prism.projector.HomeForwarder"'
START = '    invoke-virtual {p0, v0}, %s->startActivity(Landroid/content/Intent;)V\n' % CLS
DONE = ':chroma_home_done'
TRY = ('    # chroma: a failed start (Prism disabled or broken) opens TV Settings, never a crash loop (hook-home-stub.py)\n'
       '    :chroma_try_home\n' + START +
       '    :chroma_try_home_end\n'
       '    .catch Ljava/lang/RuntimeException; {:chroma_try_home .. :chroma_try_home_end} :chroma_home_failed\n\n'
       '    ' + DONE + '\n')
HANDLER = ('\n    :chroma_home_failed\n'
           '    move-exception v1\n\n'
           '    const-string v2, "HomeActivity"\n\n'
           '    const-string v3, "home screen not startable, opening TV Settings"\n\n'
           '    invoke-static {v2, v3, v1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;'
           'Ljava/lang/Throwable;)I\n\n'
           '    new-instance v1, Landroid/content/Intent;\n\n'
           '    const-string v2, "android.settings.SETTINGS"\n\n'
           '    invoke-direct {v1, v2}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V\n\n'
           '    const/high16 v2, 0x10000000\n\n'
           '    invoke-virtual {v1, v2}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;\n\n'
           '    :chroma_try_settings\n'
           '    invoke-virtual {p0, v1}, %s->startActivity(Landroid/content/Intent;)V\n'
           '    :chroma_try_settings_end\n'
           '    .catch Ljava/lang/RuntimeException; {:chroma_try_settings .. :chroma_try_settings_end} %s\n\n'
           '    goto %s\n' % (CLS, DONE, DONE))


def fail(msg):
    sys.stderr.write('hook-home-stub: %s\n' % msg)
    raise SystemExit(1)


def main():
    p = os.path.join(sys.argv[1], F)
    if not os.path.exists(p):
        print(0)
        return
    s = open(p).read()
    a = s.find(SIG + '\n')
    if a < 0:
        fail('%s: goHome()V not found' % F)
    b = s.index('.end method', a)
    body = s[a:b]
    if DONE in body:
        print(1)
        return
    if OLD_CLS not in body or body.count(OLD_PKG) != 1:
        fail('%s: goHome() does not name the VAVA launcher' % F)
    if '.registers 5\n' not in body:
        fail('%s: goHome() register count changed' % F)
    if body.count(START) != 1 or '.catch' in body:
        fail('%s: goHome() has %d startActivity calls, expected 1 and no try block' % (F, body.count(START)))
    body = body.replace(OLD_CLS, NEW_CLS).replace(OLD_PKG, NEW_PKG).replace(START, TRY)
    body = body.rstrip('\n') + '\n' + HANDLER + '\n'
    open(p, 'w').write(s[:a] + body + s[b:])
    print(1)


if __name__ == '__main__':
    main()
