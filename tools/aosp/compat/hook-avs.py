#!/usr/bin/env python3
"""VAVA Alexa (AVS.apk, com.zeasn.avsself): two behaviours switched off, nothing else changes.
  com/zeasn/avsself/AvsInitManager.disableAccessibility(Context)   (1)
      wrote enabled_accessibility_services="" and accessibility_enabled=0 at every app start, which
      switched off every accessibility service of the system (e.g. the remote's pointer).
  com/zeasn/saasapi/SaasManager.checkAppUpdate(...)                (2)
      silent self-update from Zeasn's server through com.zeasn.installer (system uid). All three
      overloads are emptied; the only caller is AvsInitManager.checkAppUpdate, whose callback
      ($1$1) is the only caller of AppDownloadManager.startDownload (-> Installer.addInstallApk).
Each method gets a return-void before its first instruction (annotations stay in front of it).

usage: hook-avs.py SMALI_DIR  prints what is hooked in that dex: 1 = accessibility, 2 = update check,
3 = both, 0 = neither (each class is in one dex only). Exit 1 if a class is there but its method is not
(VAVA changed it). Running it twice changes nothing.

Third patch, Alexa's card page let go when idle (org.chroma.compat.AvsWebViewRelease, in the chroma-compat dex):
  com/zeasn/tvappalexa/core/key/VoiceKeyReceiver.onReceive    (4)   AvsWebViewRelease.onVoiceKey: a mic key press
      loads the page again (after VAVA's receiver ran, so listening starts as fast as before)
  com/zeasn/avsself/AvsSelfApp.onCreate                       (8)   AvsWebViewRelease.onAppCreate: idle check, screens
  com/zeasn/tvappalexa/AvsObserver.startAvs, action states    (16)  AvsWebViewRelease.onAvsStarted / onActionState
Alexa itself still starts at boot and stays, as on VAVA's system.

Fourth patch: com/zeasn/tvappalexa/AvsManager.getDebugLevel (32) says INFO, not DEBUG9. With a DEBUG level its library
runs "logcat | grep" for as long as Alexa lives (5 % of a core) and sets the log buffers to 10 MB. All six bits: 63.
"""
import os
import sys

MARK = '    # chroma: switched off (hook-avs.py)'
TARGETS = [
    (1, 'com/zeasn/avsself/AvsInitManager.smali', 'disableAccessibility(Landroid/content/Context;)V'),
    (2, 'com/zeasn/saasapi/SaasManager.smali', 'checkAppUpdate('),
]


def fail(msg):
    sys.stderr.write('hook-avs: %s\n' % msg)
    raise SystemExit(1)


def hook(path, sig):
    lines = open(path).read().split('\n')
    starts = [i for i, l in enumerate(lines) if l.startswith('.method ') and sig in l]
    if not starts:
        fail('%s: method %s not found' % (path, sig))
    for start in reversed(starts):          # bottom up: insertions do not shift the next start
        end = next(i for i in range(start, len(lines)) if lines[i].startswith('.end method'))
        if MARK in lines[start:end]:
            continue
        i = start + 1
        in_ann = False
        while i < end:
            s = lines[i].strip()
            if s.startswith('.annotation'):
                in_ann = True
            elif s.startswith('.end annotation'):
                in_ann = False
            elif not in_ann and s and not s.startswith(('.registers', '.locals', '.param', '.end param', '#')):
                break
            i += 1
        if i >= end:
            fail('%s: %s has no instructions' % (path, lines[start]))
        # ahead of the first instruction or .line / .prologue directive
        lines[i:i] = [MARK, '    return-void', '']
    open(path, 'w').write('\n'.join(lines))
    return len(starts)


OD_MARK = '    # chroma: card page release (hook-avs.py)'
OD = 'Lorg/chroma/compat/AvsWebViewRelease;->'
# (bit, file, method header text, where, lines): where 'start' = ahead of the first instruction,
# otherwise the exact instruction line (stripped) the lines go in front of (each occurrence).
ON_DEMAND = [
    (4, 'com/zeasn/tvappalexa/core/key/VoiceKeyReceiver.smali',
     'onReceive(Landroid/content/Context;Landroid/content/Intent;)V', 'start',
     ['invoke-static {p2}, ' + OD + 'onVoiceKey(Landroid/content/Intent;)V']),
    (8, 'com/zeasn/avsself/AvsSelfApp.smali', ' onCreate()V', 'return-void',
     ['invoke-static {p0}, ' + OD + 'onAppCreate(Landroid/app/Application;)V']),
    (16, 'com/zeasn/tvappalexa/AvsObserver.smali', ' startAvs()V', 'return-void',
     ['invoke-static {}, ' + OD + 'onAvsStarted()V']),
    (16, 'com/zeasn/tvappalexa/AvsObserver.smali',
     ' lambda$addActionStateObserver$6(Lcom/zeasn/tvappalexa/bean/ActionState;)V', 'start',
     ['invoke-static {p0}, ' + OD + 'onActionState(Ljava/lang/Object;)V']),
]


def first_instruction(lines, start, end):
    i = start + 1
    in_ann = False
    while i < end:
        s = lines[i].strip()
        if s.startswith('.annotation'):
            in_ann = True
        elif s.startswith('.end annotation'):
            in_ann = False
        elif not in_ann and s and not s.startswith(('.registers', '.locals', '.param', '.end param', '#')):
            return i
        i += 1
    return None


def hook_on_demand(path, sig, where, add):
    lines = open(path).read().split('\n')
    starts = [i for i, l in enumerate(lines) if l.startswith('.method ') and sig in l]
    if len(starts) != 1:
        fail('%s: method %s found %d times' % (path, sig, len(starts)))
    start = starts[0]
    end = next(i for i in range(start, len(lines)) if lines[i].startswith('.end method'))
    if OD_MARK in lines[start:end]:
        return
    block = [OD_MARK] + ['    ' + a for a in add] + ['']
    if where == 'start':
        at = [first_instruction(lines, start, end)]
        if at[0] is None:
            fail('%s: %s has no instructions' % (path, lines[start]))
    else:
        at = [i for i in range(start, end) if lines[i].strip() == where]
        if not at:
            fail('%s: %s has no "%s"' % (path, lines[start], where))
    for i in reversed(at):
        lines[i:i] = block
    open(path, 'w').write('\n'.join(lines))


LOG_FILE = 'com/zeasn/tvappalexa/AvsManager.smali'
LOG_MARK = '    # chroma: no debug log (hook-avs.py)'
LEVEL = 'Lcom/zeasn/tvappalexa/bean/DebugLevel;'


def hook_log_level(path):
    lines = open(path).read().split('\n')
    starts = [i for i, l in enumerate(lines) if l.startswith('.method ') and 'getDebugLevel()' + LEVEL in l]
    if len(starts) != 1:
        fail('%s: getDebugLevel found %d times' % (path, len(starts)))
    end = next(i for i in range(starts[0], len(lines)) if lines[i].startswith('.end method'))
    if LOG_MARK in lines[starts[0]:end]:
        return
    if '    .registers 2' not in lines[starts[0]:end]:
        fail('%s: getDebugLevel changed' % path)
    at = first_instruction(lines, starts[0], end)
    lines[at:at] = [LOG_MARK, '    sget-object v0, %s->INFO:%s' % (LEVEL, LEVEL), '', '    return-object v0', '']
    open(path, 'w').write('\n'.join(lines))


def main():
    d = sys.argv[1]
    mask = 0
    p = os.path.join(d, LOG_FILE)
    if os.path.exists(p):
        hook_log_level(p)
        mask |= 32
    for bit, f, sig in TARGETS:
        p = os.path.join(d, f)
        if not os.path.exists(p):
            continue
        hook(p, sig)
        mask |= bit
    for bit, f, sig, where, add in ON_DEMAND:
        p = os.path.join(d, f)
        if not os.path.exists(p):
            continue
        hook_on_demand(p, sig, where, add)
        mask |= bit
    print(mask)


if __name__ == '__main__':
    main()
