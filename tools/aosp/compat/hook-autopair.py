#!/usr/bin/env python3
"""MediaTek's AutoPair hands its pairing screens to Prism (org.chroma.compat.AutoPairHook):

1 = UI hand-off: in AutoPairService.showPairingDeviceInfo, after AutoPair has built its window (inflate, fields, tip)
    and just before it adds it (updateDisplay(true, mView)), AutoPairHook.handOff(this, info) decides; true = return
    (Prism's RemotePairActivity shows the attempt, or setup's remote step does). showPairedDeviceInfo starts with
    AutoPairHook.handedOffPaired(this), showPairfailedDeviceInfo with handedOffFailed(this): true = return (Prism shows
    the result); false = AutoPair's own code, its window then added by the hook (a failure after the overlay is gone).
2 = rescan receiver: AutoPairService.onCreate ends with AutoPairHook.register(this) (Prism's Retry asks AutoPair for
    a new scan through org.chroma.compat.AUTOPAIR_RESCAN).
4 = scan pacing (UI walk B1/S20, 2026-12-19): AutoPairBluetoothDevice.startScan starts with AutoPairHook.scanWait():
    true = a classic discovery runs, the start is put off by 2 s (AutoPair's own MSG_START_SCAN, MSG_DELAY_2S) and
    nothing else is done; an LE scan set up during a discovery made this controller answer COMMAND_DISALLOWED, which
    aborts the Android 13 Bluetooth stack (the remote then disconnects). AutoPairBluetoothDevice$2.onScanFailed starts
    with AutoPairHook.scanRetry(errorCode): false = return (SCAN_FAILED_ALREADY_STARTED: its scan runs; retrying it
    at once looped ~140 times a second, 78 % of all log lines and ~17 % CPU).

usage: hook-autopair.py SMALI_DIR  prints the mask of what is hooked in that dex (1|2 with AutoPairService, 4 with
AutoPairBluetoothDevice and its scan callback; 7 = all, 0 = none of them is in it). Idempotent: a second run changes nothing and prints the same mask. Stops (SystemExit) when a method has an
unexpected shape.
"""
import os
import re
import sys

F = 'com/mediatek/autopair/AutoPairService.smali'
INFO = 'Lcom/mediatek/autopair/AutoPairBluetoothDevice$DeviceInfo;'
HOOK = 'Lorg/chroma/compat/AutoPairHook;'
PAIRING = ('showPairingDeviceInfo', '(%s)V' % INFO, 6)
# result methods: (name, signature, expected .registers, hook method); v0 is a free local at their start
RESULTS = (
    ('showPairedDeviceInfo', '(%sLjava/lang/String;)V' % INFO, 7, 'handedOffPaired'),
    ('showPairfailedDeviceInfo', '(%sLjava/lang/String;)V' % INFO, 7, 'handedOffFailed'),
)
HAND_OFF = ('    invoke-static {p0, p1}, %s->handOff(Ljava/lang/Object;Ljava/lang/Object;)Z\n' % HOOK)


def handed(call):
    return '    invoke-static {p0}, %s->%s(Ljava/lang/Object;)Z\n' % (HOOK, call)
# AutoPair adding its pairing window: mView read into a register, then updateDisplay(true, that register)
ADD = re.compile(r'    iget-object (v\d+), p0, Lcom/mediatek/autopair/AutoPairService;->mView:Landroid/widget/LinearLayout;\n'
                 r'\n?    invoke-direct \{p0, v\d+, \1\}, Lcom/mediatek/autopair/AutoPairService;->'
                 r'updateDisplay\(ZLandroid/widget/LinearLayout;\)V\n')


def guard(reg):
    return ('    move-result %s\n'
            '    if-eqz %s, :chroma_autopair_ui\n'
            '    return-void\n'
            '    :chroma_autopair_ui\n') % (reg, reg)
REGISTER = '    invoke-static {p0}, %s->register(Ljava/lang/Object;)V\n' % HOOK


def method(s, name, sig):
    """(start, end) of the one method `name sig`; SystemExit when it is missing or there twice."""
    head = re.compile(r'^\.method [^\n]*\b%s%s\n' % (re.escape(name), re.escape(sig)), re.M)
    found = list(head.finditer(s))
    if len(found) != 1:
        raise SystemExit('AutoPairService.%s: unexpected shape (%d definitions)' % (name, len(found)))
    end = s.find('\n.end method', found[0].start())
    if end < 0:
        raise SystemExit('AutoPairService.%s: unexpected shape (no end)' % name)
    return found[0].start(), end


def registers(name, body, regs):
    m = re.match(r'\.method [^\n]*\n    \.registers (\d+)\n((?:    \.param [^\n]*\n)*)', body)
    if not m or int(m.group(1)) != regs:
        raise SystemExit('AutoPairService.%s: unexpected shape (registers)' % name)
    return m


def hook_ui(s):
    """The hand-off before AutoPair adds its pairing window, and the guards at the start of the result methods."""
    name, sig, regs = PAIRING
    a, b = method(s, name, sig)
    body = s[a:b]
    registers(name, body, regs)
    if HAND_OFF not in body:
        adds = list(ADD.finditer(body))
        if len(adds) != 1 or body.count('->updateDisplay(') != 1:
            raise SystemExit('AutoPairService.%s: unexpected shape (window add)' % name)
        reg = adds[0].group(1)      # overwritten by the mView read right after: free here
        at = a + adds[0].start()
        s = s[:at] + HAND_OFF + guard(reg) + s[at:]
    for name, sig, regs, call in RESULTS:
        a, b = method(s, name, sig)
        body = s[a:b]
        m = registers(name, body, regs)
        if handed(call) in body:
            continue
        at = a + m.end()
        s = s[:at] + handed(call) + guard('v0') + s[at:]
    return s


def hook_register(s):
    a, b = method(s, 'onCreate', '()V')
    body = s[a:b + 1]
    if REGISTER in body:
        return s
    if body.count('    return-void\n') != 1 or not body.rstrip().endswith('return-void'):
        raise SystemExit('AutoPairService.onCreate: unexpected shape (return)')
    at = a + body.rindex('    return-void\n')
    return s[:at] + REGISTER + '\n' + s[at:]


BT = 'com/mediatek/autopair/AutoPairBluetoothDevice.smali'
CALLBACK = 'com/mediatek/autopair/AutoPairBluetoothDevice$2.smali'
SCAN_WAIT = ('    invoke-static {}, %s->scanWait()Z\n'
             '\n'
             '    move-result v0\n'
             '\n'
             '    if-eqz v0, :chroma_scan_go\n'
             '\n'
             '    invoke-static {}, Landroid/os/Message;->obtain()Landroid/os/Message;\n'
             '\n'
             '    move-result-object v0\n'
             '\n'
             '    const/high16 v1, 0x10000000\n'
             '\n'
             '    iput v1, v0, Landroid/os/Message;->what:I\n'
             '\n'
             '    const/16 v1, 0x7d0\n'
             '\n'
             '    invoke-direct {p0, v0, v1}, Lcom/mediatek/autopair/AutoPairBluetoothDevice;->'
             'sendMessage(Landroid/os/Message;I)V\n'
             '\n'
             '    return-void\n'
             '\n'
             '    :chroma_scan_go\n') % HOOK
SCAN_RETRY = ('    invoke-static {p1}, %s->scanRetry(I)Z\n'
              '\n'
              '    move-result v0\n'
              '\n'
              '    if-nez v0, :chroma_scan_retry\n'
              '\n'
              '    return-void\n'
              '\n'
              '    :chroma_scan_retry\n') % HOOK


def hook_at_start(s, cls, name, sig, regs, code):
    """`code` as the first instructions of `cls`.`name`, idempotent; SystemExit on an unexpected shape."""
    head = re.compile(r'^\.method [^\n]*\b%s%s\n' % (re.escape(name), re.escape(sig)), re.M)
    found = list(head.finditer(s))
    if len(found) != 1:
        raise SystemExit('%s.%s: unexpected shape (%d definitions)' % (cls, name, len(found)))
    end = s.find('\n.end method', found[0].start())
    body = s[found[0].start():end]
    m = re.match(r'\.method [^\n]*\n    \.registers (\d+)\n((?:    \.param [^\n]*\n)*)', body)
    if not m or int(m.group(1)) != regs:
        raise SystemExit('%s.%s: unexpected shape (registers)' % (cls, name))
    if code in body:
        return s
    at = found[0].start() + m.end()
    return s[:at] + '\n' + code + s[at:]


def hook_scan(s_bt, s_cb):
    """Mask 4: startScan waits while a discovery runs; onScanFailed does not retry a scan that already runs."""
    if '.method public startScan()V' not in s_bt or 'const-string v1, "startScan."' not in s_bt:
        raise SystemExit('AutoPairBluetoothDevice.startScan: unexpected shape (missing)')
    if '.field public static final MSG_START_SCAN:I = 0x10000000' not in s_bt:
        raise SystemExit('AutoPairBluetoothDevice: unexpected shape (MSG_START_SCAN)')
    if '.method private sendMessage(Landroid/os/Message;I)V' not in s_bt:
        raise SystemExit('AutoPairBluetoothDevice: unexpected shape (sendMessage with delay)')
    if '.super Landroid/bluetooth/le/ScanCallback;' not in s_cb:
        raise SystemExit('AutoPairBluetoothDevice$2: unexpected shape (not the scan callback)')
    s_bt = hook_at_start(s_bt, 'AutoPairBluetoothDevice', 'startScan', '()V', 8, SCAN_WAIT)
    s_cb = hook_at_start(s_cb, 'AutoPairBluetoothDevice$2', 'onScanFailed', '(I)V', 5, SCAN_RETRY)
    return s_bt, s_cb


def main():
    mask = 0
    p = os.path.join(sys.argv[1], F)
    if os.path.exists(p):
        s = open(p).read()
        new = hook_register(hook_ui(s))
        if new != s:
            open(p, 'w').write(new)
        mask |= 3
    pb, pc = os.path.join(sys.argv[1], BT), os.path.join(sys.argv[1], CALLBACK)
    if os.path.exists(pb) or os.path.exists(pc):
        if not (os.path.exists(pb) and os.path.exists(pc)):
            raise SystemExit('AutoPairBluetoothDevice and its scan callback are in different dex files')
        sb, sc = open(pb).read(), open(pc).read()
        nb, nc = hook_scan(sb, sc)
        if nb != sb:
            open(pb, 'w').write(nb)
        if nc != sc:
            open(pc, 'w').write(nc)
        mask |= 4
    print(mask)


if __name__ == '__main__':
    main()
