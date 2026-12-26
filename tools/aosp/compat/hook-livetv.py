#!/usr/bin/env python3
"""VAVA LiveTV: the source key and the TV menu's "source" entry open the input bar with
VIEW_INPUTS, but pin it to LiveTV's own package (Intent.setPackage("com.mediatek.wwtv.tvcenter")), so
no other app can answer. Prism's enabled alias .InputsBar (same action, priority 1) never saw them.
In exactly these two methods the setPackage call is removed (and the const-string that only loaded its
package name); every other field of the intent (flags, extras) is untouched:
  com/mediatek/wwtv/tvcenter/util/BootBroadcastReceiver.startInputsPanel(Context)   source key  (1)
  com/android/tv/menu/MenuAction.enterAndroidSource(Activity)                       TV menu      (2)
With Prism installed the intent resolves to its alias; without it LiveTV's own bar is still the only
handler. Other setPackage calls in those classes are not touched.

Target 4 (when USB_FILES is on, the default): the input bar's USB tile opened VAVA's file manager by name,
  com/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity.start_USB()                 USB tile     (4)
In that method only, the two const-strings "com.xming.xmexplorer" and
"com.xming.xmexplorer.MainActivity" become Prism Files' package and activity; nothing else changes.
USB_FILES is on: the image ships Prism Files and no longer VAVA's file manager (the env
CHROMA_LIVETV_USB_FILES=1/0 overrides it, for the tests).

Target 8: the MENU quick panel on an input (VAVA's quicksettinglib, bundled in LiveTV) opened five screens of
VAVA's settings app GFSettings by name, in com/smc/gf/quicksettinglib/proxy/SettingProxy:
  lunchImageModel()     Image mode           GFSettings .picture.image.ImageSettingActivity    -> Prism .ImageActivity
  lunchSoundModel()     Audio mode           GFSettings .sound.model.AudioModeActivity         -> Prism .AudioOptionsActivity
  lunchSourceModel()    Light source mode    GFSettings .picture.light.LightSourceActivity     -> Prism .LightActivity
  lunchTC()             Keystone correction  GFSettings .picture.trapezoidal.TCorrectionActivity -> Prism .KeystoneActivity
  lunchElectricFocus()  Electronic focus     GFSettings .picture.electric.ElectricFocusActivity -> Prism .FocusActivity
In each of these methods only, the two const-strings (package, class) of the ComponentName become Prism's; the
flags (NEW_TASK) and the startActivity call stay. Prism's screens are not exported: LiveTV runs with the system
uid, which may start them (as the framework starts Prism's power menu). AudioOptionsActivity with no extra is
VAVA's Audio Mode bar. Image and Light also get an int extra, put on the intent just before startActivity, so they
open on the same screen as VAVA's: org.prism.projector.image.start = 1 (Image Settings, not the Image menu) and
org.prism.projector.light.start = 1 (the light mode bar alone). With this, nothing in LiveTV opens GFSettings.

Target 16: MENU on an input opened VAVA's QuickSetting dialog, in
  com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.KeyHandler(ILandroid/view/KeyEvent;Z)Z
  (keyCode 0x52, mIsLiveTVInited: new QuickSetting(this).show(); return vR).
In that method only, before the new-instance, a start of Prism's .ImageActivity with the int extra
org.prism.projector.image.start = 2 (the HDMI menu panel, NEW_TASK) goes in a try; VAVA's three QuickSetting lines
stay unchanged as the catch branch, so MENU still opens VAVA's panel when Prism is missing or refuses. A held MENU
(KeyEvent repeatCount > 0) starts nothing and opens nothing: it jumps to VAVA's "return vR", the same value LiveTV
returns after show() (true: consumed). A null event (LiveTV's native path) counts as a first press. The scratch
registers are the intent register of the QuickSetting and the two lowest locals that are not the activity, the
return value or the QuickSetting; they are dead because only "return vR" follows.

usage: hook-livetv.py SMALI_DIR  prints what is hooked in that dex: 1 = source key, 2 = TV menu,
4 = USB tile, 8 = MENU panel screens, 16 = MENU opens Prism's HDMI menu, or their sum (31 = all), 0 = none
(each class is in one dex only).
Exit 1 if a method is there but its setPackage call (or its file manager or GFSettings names) is not the
expected one (VAVA changed it). Running it twice changes nothing.
"""
import os
import re
import sys

MARK = '    # chroma: VIEW_INPUTS is not limited to one package (hook-livetv.py)\n'
TARGETS = [
    (1, 'com/mediatek/wwtv/tvcenter/util/BootBroadcastReceiver.smali', 'startInputsPanel(Landroid/content/Context;)V'),
    (2, 'com/android/tv/menu/MenuAction.smali', 'enterAndroidSource(Landroid/app/Activity;)V'),
]
USB_FILES = True
USB_TARGET = (4, 'com/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity.smali', 'start_USB()V')
USB_MARK = '    # chroma: the USB tile opens Prism Files (hook-livetv.py)'
USB_NAMES = [
    ('"com.xming.xmexplorer"', '"org.prism.projector"'),
    ('"com.xming.xmexplorer.MainActivity"', '"org.prism.projector.FilesActivity"'),
]
MENU_FILE = 'com/smc/gf/quicksettinglib/proxy/SettingProxy.smali'
MENU_BIT = 8
MENU_MARK = '    # chroma: the MENU panel opens Prism, not GFSettings (hook-livetv.py)'
GFS = 'com.smc.gf.setting'
PRISM = 'org.prism.projector'
# method, GFSettings class, Prism class, start-screen int extra (name, value) or None
MENU_TARGETS = [
    ('lunchImageModel()V', GFS + '.picture.image.ImageSettingActivity', PRISM + '.ImageActivity',
     (PRISM + '.image.start', 1)),
    ('lunchSoundModel()V', GFS + '.sound.model.AudioModeActivity', PRISM + '.AudioOptionsActivity', None),
    ('lunchSourceModel()V', GFS + '.picture.light.LightSourceActivity', PRISM + '.LightActivity',
     (PRISM + '.light.start', 1)),
    ('lunchTC()V', GFS + '.picture.trapezoidal.TCorrectionActivity', PRISM + '.KeystoneActivity', None),
    ('lunchElectricFocus()V', GFS + '.picture.electric.ElectricFocusActivity', PRISM + '.FocusActivity', None),
]
STARTACT = re.compile(r'^\s*invoke-virtual \{(v\d+), (v\d+)\}, Landroid/content/Context;->startActivity\(Landroid/content/Intent;\)V\s*$')


def extra_lines(lines, start, end, sig, name, value):
    """putExtra(name, value) on the started intent, just before startActivity. Two scratch registers that are not
    the context or the intent; only allowed when nothing but return-void follows the call (they are dead there)."""
    regs = re.match(r'^\s*\.registers (\d+)\s*$', lines[start + 1])
    hits = [i for i in range(start, end) if STARTACT.match(lines[i])]
    if not regs or len(hits) != 1:
        fail('%s: no single startActivity in a .registers method' % sig)
    at = hits[0]
    ctx, intent = STARTACT.match(lines[at]).groups()
    rest = [l.strip() for l in lines[at + 1:end] if l.strip() and not l.strip().startswith('.line')]
    if rest != ['return-void']:
        fail('%s: code after startActivity, cannot pick scratch registers' % sig)
    # instance method without arguments: the last register is p0
    free = ['v%d' % k for k in range(min(int(regs.group(1)) - 1, 16)) if 'v%d' % k not in (ctx, intent)]
    if len(free) < 2 or not 0 <= value <= 7:
        fail('%s: no room for the start-screen extra' % sig)
    a, b = free[:2]
    return at, ['    const-string %s, "%s"' % (a, name), '    const/4 %s, 0x%x' % (b, value),
                '    invoke-virtual {%s, %s, %s}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;'
                % (intent, a, b), '']
SETPKG = re.compile(r'^\s*invoke-virtual \{(v\d+|p\d+), (v\d+|p\d+)\}, Landroid/content/Intent;->setPackage\(Ljava/lang/String;\)Landroid/content/Intent;\s*$')
LOAD = re.compile(r'^\s*const-string (v\d+|p\d+), "[^"]*"\s*$')
DEFINES = re.compile(r'^\s*(?:const\S*|move-result\S*|new-instance|move\S*|new-array|sget\S*|iget\S*) (v\d+|p\d+),')


def fail(msg):
    sys.stderr.write('hook-livetv: %s\n' % msg)
    raise SystemExit(1)


STRING = re.compile(r'"(?:[^"\\]|\\.)*"')


def code_of(line):
    """The instruction without its string literals ("" kept as placeholder) and without a trailing # comment."""
    return STRING.sub('""', line).split('#', 1)[0]


def reg_free_after(lines, i, reg):
    """True when reg is written (or never mentioned) after line i, before any other use."""
    pat = re.compile(r'\b%s\b' % reg)
    for l in lines[i + 1:]:
        if l.startswith('.end method'):
            return True
        code = code_of(l)   # string literals and comments never count as register uses
        if not pat.search(code):
            if ' .. ' in code and code.lstrip().startswith(('invoke', 'filled')):
                return False   # register range: do not guess
            continue
        m = DEFINES.match(code)
        return bool(m and m.group(1) == reg and not pat.search(code.split(',', 1)[1]))
    return True


def method_span(path, sig):
    lines = open(path).read().split('\n')
    start = next((i for i, l in enumerate(lines) if l.startswith('.method ') and l.endswith(' ' + sig)), None)
    if start is None:
        fail('%s: method %s not found' % (path, sig))
    end = next(i for i in range(start, len(lines)) if lines[i].startswith('.end method'))
    return lines, start, end


def usb_files_on():
    v = os.environ.get('CHROMA_LIVETV_USB_FILES')
    return USB_FILES if v is None else v == '1'


def hook_usb(path, sig):
    """Target 4: in start_USB only, the file manager's package and activity names become Prism's."""
    lines, start, end = method_span(path, sig)
    if USB_MARK in lines[start:end]:
        return False
    for old, new in USB_NAMES:
        pat = re.compile(r'^\s*const-string (v\d+|p\d+), %s\s*$' % re.escape(old))
        hits = [i for i in range(start, end) if pat.match(lines[i])]
        if len(hits) != 1:
            fail('%s: %s loads %s %d times, expected 1' % (path, sig, old, len(hits)))
        lines[hits[0]] = lines[hits[0]].replace(old, new)
    at = start + 1
    while lines[at].lstrip().startswith(('.registers', '.locals')):
        at += 1
    lines.insert(at, USB_MARK)
    open(path, 'w').write('\n'.join(lines))
    return True


def hook_menu(path):
    """Target 8: in the five SettingProxy.lunch* methods only, GFSettings' package and class names become Prism's.
    Every method is checked before anything is written, so a changed method leaves the file as it was."""
    lines = open(path).read().split('\n')
    changes, marks, extras = [], [], []
    for sig, old_cls, new_cls, extra in MENU_TARGETS:
        start = next((i for i, l in enumerate(lines) if l.startswith('.method ') and l.endswith(' ' + sig)), None)
        if start is None:
            fail('%s: method %s not found' % (path, sig))
        end = next(i for i in range(start, len(lines)) if lines[i].startswith('.end method'))
        if MENU_MARK in lines[start:end]:
            continue
        for old, new in (('"%s"' % GFS, '"%s"' % PRISM), ('"%s"' % old_cls, '"%s"' % new_cls)):
            pat = re.compile(r'^\s*const-string (v\d+|p\d+), %s\s*$' % re.escape(old))
            hits = [i for i in range(start, end) if pat.match(lines[i])]
            if len(hits) != 1:
                fail('%s: %s loads %s %d times, expected 1' % (path, sig, old, len(hits)))
            changes.append((hits[0], old, new))
        if not any('Landroid/content/ComponentName;-><init>(Ljava/lang/String;Ljava/lang/String;)V' in l
                   for l in lines[start:end]):
            fail('%s: %s no longer builds a ComponentName' % (path, sig))
        if not sig.endswith('()V') or not lines[start].startswith('.method public ') or ' static ' in lines[start]:
            fail('%s: %s is not the instance method expected' % (path, sig))
        if extra:
            extras.append(extra_lines(lines, start, end, sig, *extra))
        at = start + 1
        while lines[at].lstrip().startswith(('.registers', '.locals')):
            at += 1
        marks.append(at)
    if not changes:
        return False
    for i, old, new in changes:
        lines[i] = lines[i].replace(old, new)
    # insert from the bottom up, so the line numbers found above stay right
    for at, new in sorted([(m, [MENU_MARK]) for m in marks] + extras, key=lambda x: x[0], reverse=True):
        lines[at:at] = new
    open(path, 'w').write('\n'.join(lines))
    return True


KEYMENU_FILE = 'com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali'
KEYMENU_SIG = 'KeyHandler(ILandroid/view/KeyEvent;Z)Z'
KEYMENU_BIT = 16
KEYMENU_MARK = '    # chroma: MENU opens Prism\'s HDMI menu, VAVA\'s panel if that fails (hook-livetv.py)'
KEYMENU_INS = 4          # this, int keyCode, KeyEvent event, boolean: the last 4 registers are p0..p3
KEYMENU_EVENT = 'p2'     # the KeyEvent parameter
QS = 'Lcom/smc/gf/quicksettinglib/QuickSetting;'
QS_NEW = re.compile(r'^\s*new-instance (v\d+), %s\s*$' % re.escape(QS))
QS_INIT = re.compile(r'^\s*invoke-direct \{(v\d+), (v\d+)\}, %s-><init>\(Landroid/content/Context;\)V\s*$' % re.escape(QS))
QS_SHOW = re.compile(r'^\s*invoke-virtual \{(v\d+)\}, %s->show\(\)V\s*$' % re.escape(QS))
INSN = re.compile(r'^\s+([a-z][a-z0-9/-]*)\s+([vp]\d+)\b')
# opcodes whose first register is read, not written (everything else with a first register writes it)
READS_FIRST = ('invoke', 'filled-new-array', 'if-', 'return', 'throw', 'monitor-', 'iput', 'sput', 'aput',
               'fill-array-data', 'packed-switch', 'sparse-switch')


def writes(line, reg):
    """True when the instruction on this line writes reg (its first operand, for an opcode that writes it)."""
    m = INSN.match(code_of(line))
    return bool(m and m.group(2) == reg and not m.group(1).startswith(READS_FIRST))


def hook_keymenu(path):
    """Target 16: in KeyHandler(ILandroid/view/KeyEvent;Z)Z only, MENU starts Prism's HDMI menu (ImageActivity,
    start = 2) in a try, with VAVA's QuickSetting as the catch branch; a held MENU does nothing. Every check runs
    before anything is written."""
    lines, start, end = method_span(path, KEYMENU_SIG)
    sig = KEYMENU_SIG
    if KEYMENU_MARK in lines[start:end]:
        return False
    if not lines[start].startswith('.method public ') or ' static ' in lines[start]:
        fail('%s: %s is not the instance method expected' % (path, sig))
    regs = re.match(r'^\s*\.registers (\d+)\s*$', lines[start + 1])
    if not regs:
        fail('%s: %s has no .registers line' % (path, sig))
    locals_ = int(regs.group(1)) - KEYMENU_INS
    news = [i for i in range(start, end) if QS_NEW.match(lines[i])]
    if len(news) != 1:
        fail('%s: %s creates %d QuickSetting, expected 1' % (path, sig, len(news)))
    at = news[0]
    q = QS_NEW.match(lines[at]).group(1)

    def next_insn(i):
        i += 1
        while i < end and (not lines[i].strip() or lines[i].lstrip().startswith(('.line', '.local', '.end local', ':'))):
            i += 1
        return i
    init = next_insn(at)
    m = QS_INIT.match(lines[init])
    if not m or m.group(1) != q:
        fail('%s: %s: the QuickSetting is not built from a Context right away' % (path, sig))
    ctx = m.group(2)
    show = next_insn(init)
    m = QS_SHOW.match(lines[show])
    if not m or m.group(1) != q:
        fail('%s: %s: QuickSetting.show() does not follow its constructor' % (path, sig))
    ret = next_insn(show)
    m = re.match(r'^\s*return (v\d+)\s*$', lines[ret])
    if not m:
        fail('%s: %s: code after QuickSetting.show() is not a return' % (path, sig))
    r = m.group(1)
    window = lines[max(start, at - 12):at]
    if not any(re.match(r'^\s*sget-boolean v\d+, \S+;->mIsLiveTVInited:Z\s*$', l) for l in window):
        fail('%s: %s: no mIsLiveTVInited check before the QuickSetting' % (path, sig))
    if not any(re.match(r'^\s*const/16 v\d+, 0x52\s*$', l) for l in window):
        fail('%s: %s: no MENU keycode (0x52) check before the QuickSetting' % (path, sig))
    if any(writes(lines[i], KEYMENU_EVENT) for i in range(start, end)):
        fail('%s: %s writes %s, the KeyEvent cannot be read at MENU' % (path, sig, KEYMENU_EVENT))
    for reg in (q, ctx, r):
        if int(reg[1:]) >= min(locals_, 16):
            fail('%s: %s: register %s is not a local below v16' % (path, sig, reg))
    free = ['v%d' % k for k in range(min(locals_, 16)) if 'v%d' % k not in (ctx, r, q)]
    if len(free) < 2:
        fail('%s: %s: no free register for the Prism intent' % (path, sig))
    a, b = free[:2]
    ev = KEYMENU_EVENT
    block = [
        '    if-eqz %s, :chroma_menu_first' % ev,
        '    invoke-virtual/range {%s .. %s}, Landroid/view/KeyEvent;->getRepeatCount()I' % (ev, ev),
        '    move-result %s' % a,
        '    if-nez %s, :chroma_menu_done' % a,
        '    :chroma_menu_first',
        '    :chroma_menu_try_start',
        '    new-instance %s, Landroid/content/Intent;' % q,
        '    invoke-direct {%s}, Landroid/content/Intent;-><init>()V' % q,
        '    const-string %s, "org.prism.projector"' % a,
        '    const-string %s, "org.prism.projector.ImageActivity"' % b,
        '    invoke-virtual {%s, %s, %s}, Landroid/content/Intent;->setClassName(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;' % (q, a, b),
        '    const-string %s, "org.prism.projector.image.start"' % a,
        '    const/4 %s, 0x2' % b,
        '    invoke-virtual {%s, %s, %s}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;' % (q, a, b),
        '    const/high16 %s, 0x10000000' % a,
        '    invoke-virtual {%s, %s}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;' % (q, a),
        '    invoke-virtual {%s, %s}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V' % (ctx, q),
        '    :chroma_menu_try_end',
        '    .catch Ljava/lang/Exception; {:chroma_menu_try_start .. :chroma_menu_try_end} :chroma_menu_fallback',
        '    goto :chroma_menu_done',
        '    :chroma_menu_fallback',
    ]
    mark = start + 1
    while lines[mark].lstrip().startswith(('.registers', '.locals')):
        mark += 1
    # bottom up, so the line numbers found above stay right
    lines[show + 1:show + 1] = ['    :chroma_menu_done']
    lines[at:at] = block
    lines[mark:mark] = [KEYMENU_MARK]
    open(path, 'w').write('\n'.join(lines))
    return True


def hook(path, sig):
    lines, start, end = method_span(path, sig)
    body = lines[start:end]
    if MARK.rstrip('\n') in body:
        return False
    if not any('"com.android.tv.action.VIEW_INPUTS"' in l for l in body):
        fail('%s: %s no longer builds a VIEW_INPUTS intent' % (path, sig))
    hits = [i for i in range(start, end) if SETPKG.match(lines[i])]
    if len(hits) != 1:
        fail('%s: %s has %d Intent.setPackage calls, expected 1' % (path, sig, len(hits)))
    i = hits[0]
    reg = SETPKG.match(lines[i]).group(2)
    drop = {i}
    # the const-string loading the package name, straight before the call (blank lines and .line aside)
    j = i - 1
    while j > start and (not lines[j].strip() or lines[j].lstrip().startswith(('.line', '.local', '.prologue'))):
        j -= 1
    m = LOAD.match(lines[j])
    if m and m.group(1) == reg and reg_free_after(lines, i, reg):
        drop.add(j)
    out = [l for k, l in enumerate(lines) if k not in drop]
    at = out.index(lines[start]) + 1
    while out[at].lstrip().startswith(('.registers', '.locals')):
        at += 1
    out.insert(at, MARK.rstrip('\n'))
    open(path, 'w').write('\n'.join(out))
    return True


TIME_FILE = 'com/mediatek/tv/agent/TimeMsgProcess$1.smali'
TIME_BIT = 32
TIME_MARK = '    # chroma: automatic time left alone (hook-livetv.py)'


def hook_time(path):
    """Every minute it switched automatic time off and on again when a network is there: the pair goes."""
    lines = open(path).read().split('\n')
    if TIME_MARK in lines:
        return
    call = ('invoke-static {v0, %s}, Lcom/mediatek/tv/agent/TimeMsgProcess;'
            '->setSystemTimeAutomatic(Landroid/content/Context;Z)Z')
    off = [i for i, l in enumerate(lines) if l.strip() == call % 'v2']
    on = [i for i, l in enumerate(lines) if l.strip() == call % 'v3']
    if len(off) != 1 or len(on) != 1 or not 0 < on[0] - off[0] < 5 or lines[off[0] - 2].strip() != 'const/4 v2, 0x0':
        fail('%s: the off and on calls are not where they were (%s %s)' % (path, off, on))
    lines[on[0]] = TIME_MARK
    del lines[off[0]]
    open(path, 'w').write('\n'.join(lines))


RESUME_BIT = 64
RESUME_MARK = '    # chroma: no input name yet right after a start (hook-livetv.py)'


def hook_resume(path, write=True):
    """Target 64: right after a start the inputs are not known yet, the current one has no name (null), and onResume
    asked name.equals("Composite"): it stopped. Asked the other way round, null is just "no"."""
    lines, start, end = method_span(path, 'onResume()V')
    if RESUME_MARK in lines[start:end]:
        return
    call = 'invoke-virtual {v1, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z'
    at = [i for i in range(start, end) if lines[i].strip() == call]
    before = [l.strip() for l in lines[start:at[0]] if l.strip() and not l.strip().startswith('.')] if len(at) == 1 else []
    if not before or before[-1] != 'const-string v2, "Composite"' or not before[-2].startswith('iget-object v1, p0, ') \
            or '->curInputName:Ljava/lang/String;' not in before[-2]:
        fail('%s: onResume does not compare the input name with Composite as expected (%s)' % (path, at))
    if not write:
        return
    lines[at[0]:at[0] + 1] = [RESUME_MARK, lines[at[0]].replace('{v1, v2}', '{v2, v1}')]
    open(path, 'w').write('\n'.join(lines))


def main():
    d = sys.argv[1]
    mask = 0
    p = os.path.join(d, TIME_FILE)
    if os.path.exists(p):
        hook_time(p)
        mask |= TIME_BIT
    for bit, f, sig in TARGETS:
        p = os.path.join(d, f)
        if not os.path.exists(p):
            continue
        hook(p, sig)
        mask |= bit
    bit, f, sig = USB_TARGET
    p = os.path.join(d, f)
    if usb_files_on() and os.path.exists(p):
        hook_usb(p, sig)
        mask |= bit
    p = os.path.join(d, MENU_FILE)
    if os.path.exists(p):
        hook_menu(p)
        mask |= MENU_BIT
    p = os.path.join(d, KEYMENU_FILE)
    if os.path.exists(p):
        hook_resume(p, write=False)     # both are checked before one is written
        hook_keymenu(p)
        mask |= KEYMENU_BIT
        hook_resume(p)
        mask |= RESUME_BIT
    print(mask)


if __name__ == '__main__':
    main()
