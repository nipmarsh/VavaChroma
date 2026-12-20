#!/bin/bash
# Device checks of Prism, one stage at a time (plan: docs/superpowers/plans/2026-12-14-projector-settings-rewrite.md).
# stage2 reads only; stage3 projection makes the first hardware write (projection mode, with undo). The only
# things started on the projector are our own activities (am start). No root needed:
# crashes come from `dumpsys dropbox`, SELinux denials from logcat `avc:` lines.
#
# usage: tools/projector-check.sh stage2 | stage3 projection | stage3 focus | stage3 keystone | stage3 light | stage3 top | stage3 image | stage3 audio | stage3 network | stage3 bluetooth | stage3 personalization | stage3 general | stage3 about | stage3 inputs vava | stage3 inputs read
#        | soak [--min-hours H] 'YYYY-MM-DD HH:MM' [logcat-file]
#        (stage2 and stage3 are the stage names of the plan)
#   stage2  read-only status page: clears logcat, starts StatusActivity, collects 60 s of logcat (our
#           "Prism: status" lines (logcat pads the tag to "Prism   :"; every capture below normalises it to "Prism:"), AT+ lines, VAVA's MonitorService event lines), checks the first
#           temperatures arrive passively within 15 s of registering, takes a camera photo,
#           then prints a PASS/FAIL/INFO table. Exit 0 only when nothing FAILs.
#   stage3 projection  photo before; for each of VAVA's four projection modes: set it through our app
#           (am start .ProjectionHook --ei mode N --ez force true), photo, check (our log line result=ok + settings get = N; the HAL's getter always says 0 and is only INFO); then undo
#           back to the start mode (--ez undo true), photo. Temperature lines must keep arriving (at least 10, and no
#           gap over 12 s from the first write to the end) and must not rise by more than 3 C on any sensor, else FAIL: it stops at once and restores the start mode. Prints the
#           manual VAVA side-by-side and reboot steps at the end (not automated).
#   stage3 focus  photo before; through our hook (am start .FocusHook): +5 motor steps, photo; -10, photo; undo
#           (+5, back to the start), photo. Each phase must log exactly its steps (`focus step dir=+1|-1 n=N
#           result=ok`), the setMotorFocus calls counted in the log must equal the steps sent (20) and their net sum 0.
#           Force-stops our app first. Temperatures: at least 3 readings and no gap over 12 s from the first
#           motor step to the end of the log (edges included), no sensor up by more than 3 C; checked (report only)
#           during the restore too. An EXIT trap sends the opposite of the net steps found in the log and
#           checks the log again; if that fails it prints a loud NOT RESTORED with the command to run. Prints the manual
#           steps at the end (held key against VAVA's screen, sharpness at the same step counts).
#   stage3 keystone  saves the user's live keystone (the screen's first getTrapzoidCorrection, logged as `keystone
#           screen opened, values ...`), photo before; through our hook (am broadcast $PKG.KEYSTONE_HOOK to the open
#           screen, so it is never paused by the test; am start .KeystoneHook only when no screen is open): top left 3 x right and
#           3 x left; then for each of the 8 points and both coordinates: set the limit (all else 0), one press outward
#           (must send nothing), one press inward; each request ends with a read-back that must equal what was sent and
#           the expected values, else it stops at once. Then VAVA's reset (all zeros, photo) and at once the saved values
#           back (photo). The end, and the EXIT trap whatever stops the run, put the saved values back with --es set,
#           check the hook's read-back, close the screen with Back (VAVA's leave: SET, SAVE, TERMINATE) and read again
#           read-only (StatusActivity `status keystone=`); both must equal the saved values, else a loud NOT RESTORED with
#           the exact values and the command. Temperatures: report only during that restore.
#   stage3 light  saves the user's light_model / light_brightness / light_brightness_customer first; force-stops our
#           app, opens the light screen (am start .LightHook) and waits for the heat lock to unlock (3 cool readings);
#           then through the hook: the dim rows first (mode tile 2, slider 1..8, each read back with `settings get`),
#           then, on a temperature reading under 5 s old, the bright rows 8-9 once each and back to back (tiles 1, 0,
#           slider 9, 10; one read-back after the last, no photo) and at once the restore; the seconds on rows 8-9 are
#           logged. Each must log `light write request=... row=R cmd=<LightPresets row R> result=ok` with the expected
#           Settings. Temperatures checked every second: no gap over 10 s (before our heat lock goes stale at 15 s and
#           would refuse the restore), cw >= 68 C or any other sensor >= 64 C, or any sensor up more than 3 C stops it
#           at once. The saved values are put back by VAVA's own paths (slider to the saved custom value, then the saved
#           mode tile) at the end and in the EXIT trap (a heat-lock refusal: waits for fresh readings and retries, 60 s
#           in all), verified by Settings and the last write's command; else a loud NOT RESTORED with the last known row
#           (bright or not) and the commands. Prints the manual steps at the end.
#           Absolute limits (all stages): cw >= 68 C, any other sensor >= 64 C stops the stage at once.
#   soak SINCE  (Task 10) after one evening of normal use, read only: logcat and dropbox since SINCE (the projector's clock),
#           or a saved logcat file as 2nd argument. PASS needs: the log covers the evening, temperature readings span at least
#           --min-hours (default 2), all six sensors reported, every sensor below the Android 9 limits (CW 68, others 64; see
#           SOAK_LIMIT_*), no sensor error, no SmcService TEMP_WARNING/level-5 line, no crash. Year-safe across New Year.
#   stage3 top  read only, nothing is pressed or written: force-stops our app, starts the top menu (am start .MainActivity), waits for
#           its log line `top menu opened, 7 rows: A|B|...`, takes a uiautomator dump and checks that all 7 row texts
#           from that line are on the screen (in order). Needs no restore. Files: $CHROMA_LOGS/projector-check/stage3-top-DATE/
#   stage3 image  force-stops our app, opens the image screen through .ImageHook (needs 'tvconfig=ok'), saves the
#           TvConfig picture mode (status line) and settings g_video__brightness; hook writes brightness +1 and another
#           picture mode (each: result=ok line, read back), then undo: 'image undo done ok', both equal the start and
#           the whole status line equal. EXIT trap sends undo and checks; else a loud NOT RESTORED with the commands.
#           Temperatures as for focus.
#   stage3 audio  opens the Audio menu through .AudioHook (read-only: status line and the g_audio__spdif open-fix
#           line must appear, no saved value may change), then sets sound_style through .AudioModeHook (Settings only),
#           checks log + settings, undoes and checks all five saved audio values equal; temperatures watched throughout.
#           EXIT trap restores sound_style (verified) or prints a loud NOT RESTORED with the command to run.
#   stage3 network  READ ONLY (adb runs over the projector's Wi-Fi): through the read-only hook .NetworkHook it opens
#           the network panel, the Wi-Fi screen (the scan must show at least one network), the diagnosis and the wired
#           details, screencaps each, presses only Back. FAIL on any "network write" line or when Wi-Fi / the network
#           in use / the IPv4 address differ after; temperatures, crashes and avc as the other stages.
#   stage3 bluetooth  READ-ONLY (the remote is Bluetooth): opens our Bluetooth menu, Connection Mode and Device
#           Management screens through their read-only hooks, screencap of each, Back; checks the adapter state, tvMode
#           and bonded devices are the same before and after and that no Bluetooth write line of ours is in the log;
#           MonitorService temperatures keep arriving. Never toggles, unpairs, scans, changes the mode or presses OK.
#   stage3 personalization  Plain Settings only (no hardware, no network, no Bluetooth). Saves the six values this menu
#           touches (Key Tone, screensaver picture, timed-screensaver choice, screen-off time, screensaver enabled and
#           components), starts the status page (it registers for the temperatures), then through our hooks: Key Tone
#           to the other value (.KeyToneHook), undo; the default screensaver picture (.ScreensaverHook position 0), undo;
#           the 10-minute timed screensaver (.TimedHook index 4, 5 minutes when that is the start), undo. Each step is
#           read back with `settings get` and its write lines checked; after the undos all six values must equal the
#           saved ones. Temperatures: >= 3 readings, no gap over 12 s from the first write, no sensor up by more
#           than 3 C. An EXIT trap puts the saved values back (settings put/delete) and verifies; if that fails it
#           prints a loud NOT RESTORED with the command to run.
#   stage3 general  saves every General value; through our hook (am start .GeneralHook): sets the default boot channel
#           (a value read only at the next boot) to another value, checks the log line and settings, undoes it, checks
#           settings equals the saved value and every General value is unchanged. Temperatures as for focus. An EXIT
#           trap puts the saved value back (hook undo, then settings) and prints a loud NOT RESTORED with the command.
#   stage3 about  About menu. Read only: the menu (status line, storage figures), the update screen (must say this build is up
#           to date and contact no network), Disclaimer, Help, with a camera photo each. One harmless write: through our hook
#           (am start .AboutNameHook --es name Prism-check) Settings device_name is set, read back, then undone to the saved
#           value (--ez undo true). Never touches Bluetooth (the hook leaves the Bluetooth name alone) or the network. The
#           StatusActivity stays under the screens for the temperature check (>= 3 readings, no gap over 12 s from the first
#           write, rise <= 3 C). An EXIT trap puts the saved name back with `settings put/delete global device_name` and
#           checks it; if that fails it prints a loud NOT RESTORED with the command to run.
#   stage3 inputs vava  (HDMI inputs rewrite, Task 1) READ ONLY: saves the top activity and Settings general_last_channel, sends the
#           source key (KEYCODE_TV_DATA_SERVICE), waits for VAVA's InputsPanelActivity, screencaps it (vava-bar.png, header text stripped),
#           saves `dumpsys tv_input` and `resolve-activity -a com.android.tv.action.VIEW_INPUTS`, presses Back once, and checks the top
#           activity and general_last_channel are as before. Presses no OK, switches nothing. Files (never in git): ~/chroma-work/inputs/stage3-inputs-vava-DATE/
#           (CHROMA_INPUTS_DIR to change). Later tasks add: inputs switch | callers.
#   stage3 inputs read  (Task 4) READ ONLY, never presses OK, switches nothing, writes nothing. Saves the top activity, general_last_channel,
#           SmcService pids and the dropbox list; clears logcat. Checks `resolve-activity -a com.android.tv.action.VIEW_INPUTS` still names LiveTV's
#           InputsPanelActivity (our alias .InputsBar is disabled until Task 5); `am start .InputsHook --ez status true` logs each bar input's TIF state, equal to `dumpsys
#           tv_input` for the same id (AV on CompositeInputService/HW2). Opens our bar by component
#           (am start -n org.prism.projector/.InputsActivity, no extra; the action and the source KEY still open VAVA's bar), waits for `inputs bar opened`, tiles must be CHROMA_INPUTS_TILES (default Salon|HDMI2|HDMI3|AV|USB, Task 1's
#           texts; set it when the CEC device on HDMI 1 is off or other), focus=0; screencap ours-bar.png (also copied next to vava-bar.png);
#           DPAD_RIGHT twice, screencap ours-bar-focus.png (teal box on tile 1 first, tile 3 after, read from the pixels); Back. Then
#           opens VAVA's panel (am start -n com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity), screencap vava-bar-now.png, Back.
#           End: top activity and general_last_channel unchanged, no new dropbox crash, no avc: naming org.prism.projector, SmcService pids
#           unchanged, MonitorService temperature lines keep arriving (gap <= 12 s). An EXIT trap sends Back while either bar is on top;
#           loud NOT RESTORED if it stays open.
# Known items shown as INFO, not FAIL: the TV app's blue-mute wtf (com.mediatek.wwtv.tvcenter, "mtk.intent.blue.mute"),
# the "Sending non-protected broadcast" wtfs for exactly com.ecloud.intent.EAIRPLAY_SERVER / START_DLNA from
# com.ecloud.eshare.server and com.zeasn.avscore.action.KEY_BACK from android (KNOWN_BROADCASTS), and the avc denial of find SmcService for our platform_app domain (sepolicy fix lands with the image, Task 10).
# Files: $CHROMA_LOGS/projector-check/stageN-DATE/ (logcat.txt, before/after lists, photos, table.txt)
. "$(dirname "$0")/config.sh"; cd "$CHROMA_REPO" || exit 2
PKG=org.prism.projector
SECONDS_TO_COLLECT=60
line() {
    local cols w f i b= t
    cols=$(tput cols 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}

# Python shared by the stage tables: the two known items that are INFO instead of FAIL.
read -r -d '' COMMON_PY <<'PY'
import re
# "Sending non-protected broadcast" wtfs that are known: exactly these (broadcast, sending package) pairs
KNOWN_BROADCASTS = {
    ("com.ecloud.intent.EAIRPLAY_SERVER", "com.ecloud.eshare.server"): "VAVA's eShare restarting",
    ("com.ecloud.intent.START_DLNA", "com.ecloud.eshare.server"): "VAVA's eShare restarting",
    ("com.zeasn.avscore.action.KEY_BACK", "android"): "the Back key the script presses",
}
NON_PROTECTED = re.compile(r"^android\.util\.Log\$TerribleFailure: Sending non-protected broadcast (\S+) from [^\n]+? pkg (\S+)\s*$", re.M)
def wtf_label(b):
    """What a known wtf entry text is, or None."""
    if "mtk.intent.blue.mute" in b and "com.mediatek.wwtv.tvcenter" in b:
        return "TV app blue-mute (our activity covers live TV)"
    m = NON_PROTECTED.findall(b)
    if len(m) == 1 and m[0] in KNOWN_BROADCASTS:
        return "non-protected broadcast %s from %s (%s)" % (m[0][0], m[0][1], KNOWN_BROADCASTS[m[0]])
    return None
def wtf_known(header, printed):
    """A dropbox wtf entry is known when every printed entry with exactly its header line is a known wtf; returns
    the label (truthy) or None."""
    if "wtf" not in header:
        return None
    labels = []
    for block in re.split(r"^={10,}[ \t]*$", printed, flags=re.M):
        b = block.strip()
        if b.splitlines() and b.splitlines()[0].strip() == header.strip():
            labels.append(wtf_label(b))
    if not labels or None in labels:
        return None
    return labels[0] if len(set(labels)) == 1 else "; ".join(sorted(set(labels)))
LOGTIME = re.compile(r"^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})\s")
def logtime(l):
    """Seconds of a logcat threadtime line (month/day/time; no year), or None."""
    m = LOGTIME.match(l)
    if not m:
        return None
    mo, d, h, mi, se, ms = (int(x) for x in m.groups())
    return (((mo * 31 + d) * 24 + h) * 60 + mi) * 60 + se + ms / 1000.0
def temp_coverage(log, first_write, max_gap=12, min_n=3):
    """Temperature readings from the first write (regex) to the end of the log (its last timed line): (ok, detail).
    ok when there are at least min_n readings in that window and no gap over max_gap seconds, the start and end
    edges included."""
    timed = [(logtime(l), l) for l in log.splitlines()]
    timed = [(t, l) for t, l in timed if t is not None]
    start = next((t for t, l in timed if re.search(first_write, l)), None)
    if start is None or not timed:
        return False, "no first write in the log"
    end = max(t for t, l in timed)
    reads = sorted(t for t, l in timed if "status temperatures=" in l and t >= start)
    edges = [start] + reads + [end]
    gap = max(b - a for a, b in zip(edges, edges[1:]))
    ok = len(reads) >= min_n and gap <= max_gap
    return ok, "%d readings in %.1f s from the first write to the end, largest gap %.1f s (max %d, >= %d readings)" % (
        len(reads), end - start, gap, max_gap, min_n)
def known_wtf_detail(known, printed):
    from collections import Counter
    c = Counter(wtf_known(l, printed) for l in known)
    return "; ".join("%d x %s" % (n, k) for k, n in sorted(c.items()))
def temp_peaks(log, abs_cw=68, abs_other=64):
    """Highest reading per sensor and the sensors at or above the absolute limits (cw abs_cw, others abs_other)."""
    peak = {}
    for r in re.findall(r"status temperatures=(\S+)", log):
        for x in r.split(","):
            k, _, v = x.partition(":")
            if re.fullmatch(r"-?\d+", v):
                peak[k] = max(peak.get(k, -999), int(v))
    over = ["%s %d" % (k, v) for k, v in sorted(peak.items()) if v >= (abs_cw if k == "cw" else abs_other)]
    return peak, over
def bright_seconds(log, bright=(8, 9)):
    """Seconds the light spent on the bright LightPresets rows, from our ok light write lines (each row lasts until
    the next ok write; the last one until the end of the log): (seconds, bright writes, still bright at the end)."""
    timed = [(logtime(l), l) for l in log.splitlines()]
    timed = [(t, l) for t, l in timed if t is not None]
    if not timed:
        return 0.0, 0, False
    end = max(t for t, l in timed)
    w = [(t, int(m.group(1))) for t, l in timed for m in [re.search(r"light write .* row=(\d+) .*result=ok ", l + " ")] if m]
    total, n = 0.0, 0
    for i, (t, r) in enumerate(w):
        if r in bright:
            n += 1
            total += (w[i + 1][0] if i + 1 < len(w) else end) - t
    return total, n, bool(w) and w[-1][1] in bright
def avc_known(l):
    """The avc denial of find SmcService from our platform_app domain."""
    return ("denied" in l and "{ find }" in l and "name=SmcService" in l and "platform_app" in l
            and "default_android_service" in l)
PY

stage2() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    local A="$ADB -s $CHROMA_SERIAL" O
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage2-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"

    line 3 "Reading the state before (services, crashes, settings)"
    sh_ pm path $PKG > "$O/pm-path.txt"
    sh_ 'lshal --neat -i -p 2>/dev/null || lshal 2>/dev/null' | sort > "$O/lshal-before.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    sh_ settings get global projection_mode > "$O/projection_mode.txt"
    sh_ getprop smc.hardware.projector.fan_speed_mode > "$O/fan_speed_mode.txt"

    line 6 "Clearing logcat, starting StatusActivity"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt") &
    local lpid=$!
    if [ -s "$O/pm-path.txt" ]; then
        sh_ am start -W -n $PKG/.StatusActivity > "$O/am-start.txt"
    else
        echo "app missing" > "$O/am-start.txt"
    fi

    local start=$(date +%s) e photo=0 ourpid=
    while :; do
        e=$(($(date +%s) - start))
        [ $e -ge $SECONDS_TO_COLLECT ] && break
        [ -z "$ourpid" ] && ourpid=$(sh_ pidof $PKG)
        line $((8 + e * 82 / SECONDS_TO_COLLECT)) "Collecting logcat ${e}/${SECONDS_TO_COLLECT} s  ($(grep -c 'Prism: status' "$O/logcat.txt") status lines)"
        if [ $photo = 0 ] && [ $e -ge 20 ]; then
            photo=1
            if [ -n "$CHROMA_CAMERA_URL" ]; then bash tools/screen-photo.sh "$O/status.jpg" > "$O/photo.txt" 2>&1
            else echo "no camera (CHROMA_CAMERA_URL empty)" > "$O/photo.txt"; fi
        fi
        perl -e 'select(undef, undef, undef, 1)'
    done
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    echo "$ourpid" > "$O/our-pid.txt"

    line 92 "Reading the state after"
    sh_ 'lshal --neat -i -p 2>/dev/null || lshal 2>/dev/null' | sort > "$O/lshal-after.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo

    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))

ours = {}
for m in re.finditer(r"Prism: status (\w+)=(.*)", log):
    ours.setdefault(m.group(1), []).append(m.group(2).strip())
last = lambda k: ours.get(k, [None])[-1]

# 1. app there and started
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "org.prism.projector missing")
started = "Status: ok" in rd("am-start.txt") or "Activity:" in rd("am-start.txt")
row("PASS" if started else "FAIL", "StatusActivity started", rd("am-start.txt").strip().splitlines()[-1:] or "")
row("PASS" if "available" in ours.get("service", []) else "FAIL", "service found", ", ".join(ours.get("service", [])) or "no 'status service=' line")
row("PASS" if "registered" in ours.get("events", []) else "FAIL", "events registered (addClient)", ", ".join(ours.get("events", [])) or "no 'status events=' line")

# 2. temperatures: ours equal VAVA's MonitorService readings (same AT+Temperature replies)
NAMES = [("NtcCw1", "cw"), ("NtcDmd1", "dmd"), ("NtcRedLaser1", "red"), ("NtcGreenLaser1", "green"),
         ("NtcBlueLaser1", "blue"), ("NtcEnv1", "env")]
def canon(raw):
    f = dict(re.findall(r"(Ntc\w+?):(-?\d+)", raw))
    return ",".join("%s:%s" % (s, f.get(n, "?")) for n, s in NAMES)
vava = re.findall(r"OUYANG\b[^:]*:\s*temperature info: (AT\+Temperature#\S*)", log)
vava_set = {canon(v) for v in vava}
our_t = ours.get("temperatures", [])
bad = [t for t in our_t if t not in vava_set]
row("PASS" if our_t and not bad else "FAIL", "temperatures = MonitorService's",
    "%d of ours, %d of VAVA's%s; last ours %s" % (len(our_t), len(vava), ("; not in VAVA's: %s" % bad[:3]) if bad else "", last("temperatures")))
row("PASS" if len(vava) >= 6 else "FAIL", "MonitorService still gets events", "%d 'temperature info' lines in 60 s (polls every 5 s)" % len(vava))
at_temp = len(re.findall(r"Send \d+ AT\+Temperature\?", log))
row("INFO", "AT+Temperature? sent (by VAVA)", "%d in 60 s" % at_temp)
row("INFO", "heat lock", last("heatLock") or "no 'status heatLock=' line")

# 3. projection mode: equals the Settings.Global key VAVA's screen shows
pm = rd("projection_mode.txt").strip()
pm = "0" if pm in ("", "null") else pm
row("PASS" if last("projectionMode") == pm else "FAIL", "projection mode = settings projection_mode",
    "ours (from Settings, missing = 0) %s, settings %s" % (last("projectionMode"), pm))
row("INFO", "getProjectionMirrorType (never used; this HAL says 0)", ", ".join(sorted(set(ours.get("projectionGetter", [])))) or "none")

# 4. passive: the first temperatures arrive within ~15 s of registering (MonitorService polls every 5 s; we ask nothing)
from datetime import datetime
def ts(pat):
    m = re.search(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+).*" + pat, log, re.M)
    return datetime.strptime("2000-" + m.group(1), "%Y-%m-%d %H:%M:%S.%f") if m else None
t_reg, t_temp = ts(r"Prism: status events=registered"), ts(r"Prism: status temperatures=")
if t_reg and t_temp:
    d = (t_temp - t_reg).total_seconds()
    row("PASS" if 0 <= d <= 15 else "FAIL", "first temperatures within 15 s (passive)", "%.1f s after registering" % d)
else:
    row("FAIL", "first temperatures within 15 s (passive)", "registered %s, first temperatures %s" % (t_reg, t_temp))
other_at = sorted(set(re.findall(r"Send \d+ (AT\+\w+)", log)) - {"AT+Temperature"})
row("INFO", "other AT commands sent (by anyone)", ", ".join(other_at) or "none")
unread = sorted(k for k, v in ours.items() if any(x.startswith("unreadable") for x in v))
row("PASS" if not unread else "FAIL", "no unreadable reading", ", ".join("%s=%s" % (k, ours[k][-1]) for k in unread) or "none")

# 5. other readings (no VAVA log to compare with): present and well-formed
ks = last("keystone")
ok = ks is not None and len(ks.split(",")) == 19
row("PASS" if ok else "FAIL", "keystone read (19 ints)", ks or "no 'status keystone=' line")
row("INFO", "keystone MiddleX,MiddleY", "%s (all readings: %s)" % (last("keystoneMiddle"), sorted(set(ours.get("keystoneMiddle", [])))))
fs = last("fanSpeeds")
row("PASS" if fs and fs != "null" else "FAIL", "fan speeds read", fs or "no 'status fanSpeeds=' line")
others = sorted(k for k in ours if re.match(r"event\d+$", k) or k in ("generalInfo", "fanDuty", "fanRpm", "savedDcIndex"))
row("INFO", "other events (asked by other apps)", "; ".join("%s=%s" % (k, ours[k][-1]) for k in others) or "none")

# 6. nothing disturbed
lb, la = rd("lshal-before.txt"), rd("lshal-after.txt")
row("PASS" if lb.strip() and lb == la else ("FAIL" if lb != la else "INFO"), "lshal identical before/after",
    "%d lines%s" % (len(lb.splitlines()), "" if lb == la else "; differ: see lshal-before/after.txt"))
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pid = rd("our-pid.txt").strip()
avc = [l for l in log.splitlines() if "avc:" in l and ("org.prism.projector" in l or "prism.projector" in l
       or (pid and re.search(r"\bpid=%s\b" % re.escape(pid), l)))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pid %s)" % (pid or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
ph = rd("photo.txt").strip()
row("INFO", "camera photo", (os.path.join(O, "status.jpg") if os.path.exists(os.path.join(O, "status.jpg")) else "none") + (" (%s)" % ph.splitlines()[-1] if ph else ""))
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE2 %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 projection: the first write
# ---------------------------------------------------------------------------------------------------------------
MAX_RISE=3          # degrees C any sensor may rise during the stage
ABS_CW=68           # absolute stop: the colour wheel (cw) at or above this, degrees C
ABS_OTHER=64        # absolute stop: any other sensor (dmd, red, green, blue, env) at or above this
NO_TEMP_S=25        # temperature lines must keep arriving (MonitorService polls every 5 s); stage3 light: 10
NO_TEMP_FIRST_S=25  # until the first reading arrives (the first one comes within ~15 s of registering)
MARK=0

stage3_projection() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-projection-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local pct=0 m rc
    start_mode=; lpid=; STAGE3_DONE=0; RESTORE_OK=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    trap stage3_exit EXIT      # whatever ends the run (Ctrl-C, error, abort): the start mode is put back and checked

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    sh_ settings get global projection_mode > "$O/projection_mode-before.txt"

    line 4 "Clearing logcat, starting the projection screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am start -W -n $PKG/.ProjectionHook > "$O/am-start.txt"
    note_pid

    wait_log "projection screen opened, mode [0-9]" 15 6 "Waiting for the projection screen to read the mode" || abort_stage3 "the screen did not report the start mode"
    start_mode=$(grep -o 'projection screen opened, mode [0-9]' "$LOG" | tail -1 | grep -o '[0-9]$')
    echo "$start_mode" > "$O/start-mode.txt"
    wait_s 6 8 "Reading the first temperatures"

    line 10 "Photo before (mode $start_mode)"
    photo before
    for m in 0 1 2 3; do
        pct=$((12 + m * 15))
        line $pct "Setting mode $m through our app"
        mark_log
        sh_ am start -n $PKG/.ProjectionHook --ei mode $m --ez force true > /dev/null     # force: also written when equal
        wait_log "write projection_mode=$m result=" 12 $pct "Waiting for the write of mode $m" || abort_stage3 "no write line for mode $m"
        wait_s 4 $((pct + 6)) "Mode $m: letting the image settle"
        photo mode$m
        note_pid
        sh_ settings get global projection_mode > "$O/settings-mode$m.txt"
        line $((pct + 12)) "Mode $m done (settings $(cat "$O/settings-mode$m.txt"))"
        check_temps || abort_stage3 "$TEMPERR"
    done

    line 74 "Undo: back to mode $start_mode"
    mark_log
    sh_ am start -n $PKG/.ProjectionHook --ez undo true --ez force true > /dev/null
    wait_log "write projection_mode=$start_mode result=\|write projection_mode undo: nothing to undo" 12 76 "Waiting for the undo" || abort_stage3 "no undo line"
    wait_s 4 82 "Undo: letting the image settle"
    photo after-undo
    sh_ settings get global projection_mode > "$O/settings-final.txt"
    check_temps || abort_stage3 "$TEMPERR"
    sh_ input keyevent KEYCODE_BACK > /dev/null     # leaves the screen; nothing left to undo
    wait_s 3 88 "Closing the screen"
    # the end is verified like an abort: the start mode must really be in settings (else it is put back and checked)
    if [ "$(sh_ settings get global projection_mode | tr -d ' ')" = "$start_mode" ]; then RESTORE_OK=1
    else echo; echo "start mode $start_mode is not in settings after the undo: restoring"; restore_start; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_table
    rc=$?
    stage3_manual
    return $rc
}

# saves our pid (the avc check matches pid=N: Android 13 service_manager denials carry no package name)
note_pid() {
    local p
    p=$(sh_ pidof $PKG | tr -d ' ')
    [ -n "$p" ] && echo "$p" >> "$O/our-pids.txt"
    return 0
}

# restore_start: put the start mode back through our hook (force: written even when the app thinks it is in use), wait for
# its `result=ok` line, and compare settings with it.
# Sets RESTORE_OK=1 only when both agree; otherwise prints a loud NOT RESTORED with the manual command.
restore_start() {
    local i got
    RESTORE_OK=0
    [ -n "$start_mode" ] || { echo "NOT RESTORED: the start mode was never read. Current value: $(sh_ settings get global projection_mode)"; return 1; }
    mark_log
    sh_ am start -n $PKG/.ProjectionHook --ei mode "$start_mode" --ez force true > /dev/null
    for ((i = 0; i < 15; i++)); do
        tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "write projection_mode=$start_mode result=ok" && break
        perl -e 'select(undef, undef, undef, 1)'
    done
    got=$(sh_ settings get global projection_mode | tr -d ' ')
    if [ "$got" = "$start_mode" ] && tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "write projection_mode=$start_mode result=ok"; then
        RESTORE_OK=1
        echo "Start mode $start_mode restored and verified (settings $got)"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: settings projection_mode is '$got', the start mode was $start_mode (no confirming log line, or adb is gone)."
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ProjectionHook --ei mode $start_mode"
    return 1
}

# EXIT trap: unless the run finished, restore the start mode (verified) and stop the logcat
stage3_exit() {
    local rc=$?
    trap - EXIT
    trap '' INT TERM            # a Ctrl-C now would leave the projector changed: the restore runs to its end
    if [ "$STAGE3_DONE" != 1 ]; then
        echo; echo "STAGE3 ${STAGE3_NAME:-PROJECTION} did not finish (exit $rc); logs in $O"
        ${RESTORE_FN:-restore_start}
        [ "$RESTORE_OK" = 1 ] || echo "!!! RESTORE NOT VERIFIED (see the lines above for what to run)"
    fi
    trap - INT TERM
    kill $lpid 2>/dev/null
    exit $rc
}

# marks the current end of the logcat file: wait_log only looks at lines after it
mark_log() { MARK=$(wc -l < "$LOG" | tr -d ' '); }

# photo NAME: camera photo into $O/NAME.jpg (or a note when there is no camera)
photo() {
    if [ -n "$CHROMA_CAMERA_URL" ]; then bash tools/screen-photo.sh "$O/$1.jpg" > "$O/photo-$1.txt" 2>&1
    else echo "no camera (CHROMA_CAMERA_URL empty)" > "$O/photo-$1.txt"; fi
}

# wait_s SECONDS PCT LABEL: a bar while waiting, watching the temperatures every second
wait_s() {
    local i
    for ((i = 0; i < $1; i++)); do
        line $(($2 + i * 6 / $1)) "$3 ($((i + 1))/$1 s)"
        perl -e 'select(undef, undef, undef, 1)'
        check_temps || abort_stage3 "$TEMPERR"
    done
}

# wait_log REGEX SECONDS PCT LABEL: until a line after the mark matches (grep basic regex); 1 when it never does
wait_log() {
    local i
    for ((i = 0; i < $2; i++)); do
        if tail -n +$((MARK + 1)) "$LOG" | grep -q -e "$1"; then return 0; fi
        line $3 "$4 ($((i + 1))/$2 s)"
        perl -e 'select(undef, undef, undef, 1)'
        check_temps || abort_stage3 "$TEMPERR"
    done
    tail -n +$((MARK + 1)) "$LOG" | grep -q -e "$1"
}

# check_temps: 0 while the temperature lines keep arriving (a gap over NO_TEMP_S, NO_TEMP_FIRST_S before the first
# one), no reading is at or above the absolute limits (cw ABS_CW, any other sensor ABS_OTHER) and no sensor is more
# than MAX_RISE above its first reading; else 1 with the reason in TEMPERR
check_temps() {
    local n now r prc lim=$NO_TEMP_S
    n=$(grep -c 'status temperatures=' "$LOG")
    now=$(date +%s)
    if [ "$n" != "$LASTN" ]; then LASTN=$n; LASTCHG=$now; fi
    [ "$LASTN" = 0 ] && lim=$NO_TEMP_FIRST_S
    TEMPERR=
    if [ $((now - LASTCHG)) -gt $lim ]; then
        TEMPERR="no new temperature line for $((now - LASTCHG)) s (limit $lim s)"
        return 1
    fi
    r=$(python3 - "$LOG" "$MAX_RISE" "$ABS_CW" "$ABS_OTHER" <<'PY'
import re, sys
try:
    rows = [m.group(1).strip() for m in re.finditer(r"status temperatures=(\S+)", open(sys.argv[1], errors="replace").read())]
    limit, abs_cw, abs_other = int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    def parse(r):
        return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
    for r in rows:
        for k, v in parse(r).items():
            top = abs_cw if k == "cw" else abs_other
            if v is not None and v >= top:
                print("%s at %d C (absolute limit %d C)" % (k, v, top)); sys.exit()
    if len(rows) > 1:
        base = parse(rows[0])
        for r in rows[1:]:
            for k, v in parse(r).items():
                b = base.get(k)
                if v is not None and b is not None and v - b > limit:
                    print("%s rose from %d to %d (more than %d)" % (k, b, v, limit)); sys.exit()
    print("OK")
except Exception as e:
    print("check error: %r" % (e,))
    sys.exit(3)
PY
)
    prc=$?
    # fails closed: only a clean exit that printed exactly OK passes
    [ "$prc" = 0 ] && [ "$r" = OK ] && return 0
    TEMPERR="temperature check: ${r:-no result} (exit $prc)"
    return 1
}

# abort_stage3 REASON: FAIL and stop at once; the EXIT trap puts the start state back and checks it
abort_stage3() {
    echo; echo "FAIL  $1"
    echo "STAGE3 ${STAGE3_NAME:-PROJECTION} FAIL (stopped at once; logs in $O)"
    exit 1
}

stage3_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
def norm(v):
    v = v.strip()
    return "0" if v in ("", "null") else v

start = rd("start-mode.txt").strip()
before_set = norm(rd("projection_mode-before.txt"))
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
row("PASS" if start.isdigit() and start == before_set else "FAIL", "start mode = settings projection_mode",
    "ours %s, settings %s" % (start or "unread", before_set))
writes = re.findall(r"write projection_mode=(\d+) result=(.*)", log)
for m in "0123":
    got = [r for (mm, r) in writes if mm == m]
    st = norm(rd("settings-mode%s.txt" % m))
    ok = any(r.strip().startswith("ok setting=%s " % m) for r in got)
    row("PASS" if ok and st == m else "FAIL", "mode %s set, read back" % m,
        "log: %s; settings get: %s" % ("; ".join(g.strip() for g in got) or "no write line", st))
undo = [r for (mm, r) in writes if mm == start]
undo_note = "write projection_mode undo: nothing to undo" in log
final = norm(rd("settings-final.txt"))
undo_ok = undo_note or any(r.strip().startswith("ok setting=%s " % start) for r in undo[-1:])
row("PASS" if undo_ok and final == start else "FAIL", "undo back to start mode %s" % start,
    "log: %s; settings now %s" % ((undo[-1].strip() if undo else ("nothing to undo" if undo_note else "no line")), final))
bad = [w for w in writes if w[1].strip().startswith(("refused", "failed"))]
row("PASS" if not bad else "FAIL", "no refused/failed/mismatching write", "; ".join("%s: %s" % w for w in bad) or "none")

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"write projection_mode=\d+ result=")
row("PASS" if len(rows_t) >= 10 and cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving, rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)
row("INFO", "heat lock (last)", (re.findall(r"status heatLock=(\S+)", log) or ["none"])[-1])
row("INFO", "getProjectionMirrorType (never used)", "%s" % sorted(set(re.findall(r"status projectionGetter=(\S+)", log))))

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
photos = [n for n in ("before", "mode0", "mode1", "mode2", "mode3", "after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye: before == after-undo)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 PROJECTION %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); the start mode was $start_mode, photos and settings are in $O:
 A. Side by side with VAVA's own screen (stage 4 for this screen): with the remote open VAVA's Settings >
    Picture > Projection mode. For each of the four values pick it there, wait 4 s, take a photo
      bash $CHROMA_REPO/tools/screen-photo.sh /path/vava-modeN.jpg
    and read the value
      $ADB -s $CHROMA_SERIAL shell settings get global projection_mode
    Compare with $O/modeN.jpg and settings-modeN.txt: same picture, same value.
    Then open our screen, change the value there, and check VAVA's screen shows the same selection, and back.
    End on the start mode ($start_mode); the photo must equal $O/before.jpg.
 B. Reboot test: set another mode N through our app
      $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ProjectionHook --ei mode N
    reboot the projector; after boot 'settings get global projection_mode' must still say N and the image
    must still be as with VAVA's app. Repeat with VAVA's app setting the same N and compare the two photos.
    Finish by putting the start mode back: ... --ei mode $start_mode
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 focus: motor focus steps through our hook, undone to the start position
# ---------------------------------------------------------------------------------------------------------------
FOCUS_WAIT_S=60     # one hook request (up to 10 steps) must end within this

stage3_focus() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-focus-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc
    STAGE3_NAME=FOCUS; RESTORE_FN=focus_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"

    line 4 "Clearing logcat, starting the focus screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the net steps in the log are undone and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh FocusActivity: no screen or hook left over from an earlier run
    sh_ am start -W -n $PKG/.FocusHook > "$O/am-start.txt"
    note_pid
    wait_log "focus screen opened" 15 6 "Waiting for the focus screen" || abort_stage3 "the focus screen did not open"
    wait_s 6 8 "Reading the first temperatures"

    line 14 "Photo before"
    photo before
    focus_phase plus5 5 18 "+5 steps"
    focus_phase minus5 -10 40 "-10 steps"
    focus_phase after-undo undo 64 "undo (back to the start)"
    sh_ input keyevent KEYCODE_BACK > /dev/null     # leaves the screen; Back sends nothing (as VAVA's)
    wait_s 3 84 "Closing the screen"
    focus_counts
    echo "$F_NET $F_CALLS $F_FAILED" > "$O/net-calls-failed.txt"
    # the end is verified like an abort: the log must show net 0 and no failed call (else it is put back and checked)
    if [ "$F_NET" = 0 ] && [ "$F_FAILED" = 0 ]; then RESTORE_OK=1
    else echo; echo "net steps $F_NET (failed calls $F_FAILED) after the undo: restoring"; focus_restore; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_focus_table
    rc=$?
    stage3_focus_manual
    return $rc
}

# focus_phase NAME ARG PCT LABEL: one hook request (ARG = a step count, or "undo"), its end line, its own log lines
# into $O/steps-NAME.txt, settle, photo NAME
focus_phase() {
    line $3 "$4 through our hook"
    mark_log
    if [ "$2" = undo ]; then sh_ am start -n $PKG/.FocusHook --ez undo true > /dev/null
    else sh_ am start -n $PKG/.FocusHook --ei steps "$2" > /dev/null; fi
    wait_log "focus hook done \|focus hook stopped\|focus hook undo: nothing to undo\|focus hook steps=.* refused" $FOCUS_WAIT_S $(($3 + 2)) "$4: waiting for the steps" \
        || { tail -n +$((MARK + 1)) "$LOG" | grep -e 'focus hook\|focus step' > "$O/steps-$1.txt"; abort_stage3 "$4: the hook did not end within $FOCUS_WAIT_S s"; }
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'focus hook\|focus step' > "$O/steps-$1.txt"
    note_pid
    grep -q 'focus hook done ' "$O/steps-$1.txt" || abort_stage3 "$4: $(grep 'focus hook' "$O/steps-$1.txt" | tail -1 | sed 's/.*Prism: //')"
    wait_s 3 $(($3 + 10)) "$4: letting the image settle"
    photo "$1"
    check_temps || abort_stage3 "$TEMPERR"
}

# focus_counts: from the whole log, F_NET = sum of the directions of the calls that returned, F_CALLS = setMotorFocus
# calls (every `focus step dir=` line), F_FAILED = calls that threw (motor position unknown), F_OPEN = hook requests
# started and not ended (0 when the screen is idle)
focus_counts() {
    local r
    r=$(python3 - "$LOG" <<'PY'
import re, sys
try:
    t = open(sys.argv[1], errors="replace").read()
except Exception:
    t = ""
steps = re.findall(r"focus step dir=([+-]1) n=\d+ result=(\w+)", t)
net = sum(int(d) for d, r in steps if r == "ok")
failed = sum(1 for d, r in steps if r != "ok")
starts = len(re.findall(r"focus hook steps=-?\d+ \(net|focus hook undo: steps=", t))
ends = len(re.findall(r"focus hook done |focus hook stopped", t))
print(net, len(steps), failed, max(0, starts - ends))
PY
)
    read -r F_NET F_CALLS F_FAILED F_OPEN <<< "${r:-x x x x}"
}

# focus_idle: waits (up to 90 s) until no hook request is running and no new step line came for 2 s
focus_idle() {
    local i last=-1 same=0
    for ((i = 0; i < 90; i++)); do
        focus_counts
        if [ "$F_OPEN" = 0 ] && [ "$F_CALLS" = "$last" ]; then same=$((same + 1)); else same=0; fi
        last=$F_CALLS
        [ $same -ge 2 ] && return 0
        perl -e 'select(undef, undef, undef, 1)'
        [ "$IN_RESTORE" = 1 ] && restore_temps
    done
    return 1
}

# restore_temps: the temperature check while the focus is being restored. Report only (the restore goes on: focus
# steps add no heat, and stopping would leave the picture out of focus); each new reason is printed once and
# RESTORE_TEMP_BAD=1 makes the end of the restore say it.
restore_temps() {
    check_temps && return 0
    RESTORE_TEMP_BAD=1
    [ "$TEMPERR" = "$RESTORE_TEMP_LAST" ] && return 1
    RESTORE_TEMP_LAST=$TEMPERR
    echo "!!! temperatures during the focus restore: $TEMPERR"
    return 1
}

# focus_restore: sends the opposite of the net steps found in the log (at most 20 per request, through the hook, as
# steps, so it works even when the screen was closed or re-created), then counts again. RESTORE_OK=1 only when the
# log then shows net 0 and no failed call; otherwise a loud NOT RESTORED with the command to run.
focus_restore() {
    local round k i
    RESTORE_OK=0; IN_RESTORE=1; RESTORE_TEMP_BAD=0; RESTORE_TEMP_LAST=
    restore_temps
    if ! focus_idle; then
        echo "!!! focus screen still busy after 90 s: not sending more steps"
    else
        for ((round = 0; round < 10; round++)); do
            focus_counts
            [ "$F_NET" = 0 ] && break
            case "$F_NET" in ''|x|*[!0-9-]*) break ;; esac
            k=$((-F_NET)); [ $k -gt 20 ] && k=20; [ $k -lt -20 ] && k=-20
            echo "Restoring the focus: net $F_NET in the log, sending $k steps"
            mark_log
            sh_ am start -n $PKG/.FocusHook --ei steps "$k" > /dev/null
            # never send again before this request is seen to start (or to be refused): no double correction
            for ((i = 0; i < 30; i++)); do
                tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "focus hook steps=$k \|focus hook stopped\|focus hook ignored" && break
                perl -e 'select(undef, undef, undef, 1)'
                restore_temps
            done
            tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "focus hook steps=$k (net" || { echo "!!! the correction did not start within 30 s"; break; }
            focus_idle || { echo "!!! focus screen still busy after 90 s"; break; }
        done
    fi
    restore_temps
    IN_RESTORE=0
    [ "$RESTORE_TEMP_BAD" = 1 ] && echo "!!! the temperature check failed during the focus restore (see above; $LOG)"
    focus_counts
    if [ "$F_NET" = 0 ] && [ "$F_FAILED" = 0 ]; then
        RESTORE_OK=1
        echo "Focus start position restored and verified: net 0 over $F_CALLS setMotorFocus calls (log)"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: the focus motor is NOT back at the start position (log: net $F_NET steps, $F_CALLS calls, $F_FAILED failed; adb may be gone)."
    case "$F_NET" in ''|x|*[!0-9-]*) echo "!!! The log could not be read: compare the picture with $O/before.jpg and adjust by hand." ;;
        0) ;;
        *) echo "!!! Run (at most 20 steps per command, + = Right, repeat until the total is $((-F_NET))):"
           echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.FocusHook --ei steps $((-F_NET))" ;;
    esac
    [ "$F_FAILED" = 0 ] || echo "!!! $F_FAILED call(s) failed: the motor position is unknown, compare with $O/before.jpg and adjust by hand."
    return 1
}

stage3_focus_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
STEP = re.compile(r"focus step dir=([+-]1) n=(\d+) result=(.*)")

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
row("PASS" if "focus screen opened" in log else "FAIL", "focus screen opened", "yes" if "focus screen opened" in log else "no line")
sent = 0
for name, count, d, start in (("plus5", 5, "+1", "focus hook steps=5 (net 0)"),
                              ("minus5", 10, "-1", "focus hook steps=-10 (net 5)"),
                              ("after-undo", 5, "+1", "focus hook undo: steps=5 (net -5)")):
    t = rd("steps-%s.txt" % name)
    st = STEP.findall(t)
    good = [s for s in st if s[0] == d and s[2].startswith("ok")]
    done = re.findall(r"focus hook done sent=(\d+) net=(-?\d+) calls=(\d+)", t)
    ok = start in t and len(st) == count and len(good) == count and done and done[-1][0] == str(count)
    sent += count
    row("PASS" if ok else "FAIL", "%s: %d step(s) dir=%s" % (name, count, d),
        "%d call(s), %d ok in that direction; %s; end %s" % (len(st), len(good), "start line ok" if start in t else "start line missing",
                                                            ("done sent=%s net=%s calls=%s" % done[-1]) if done else "none"))
allst = STEP.findall(log)
ns = [int(s[1]) for s in allst]
row("PASS" if len(allst) == sent and ns == list(range(1, sent + 1)) else "FAIL", "setMotorFocus calls in the log = steps sent",
    "%d calls, %d sent; n %s" % (len(allst), sent, ("1..%d in order" % sent) if ns == list(range(1, sent + 1)) else ns[:40]))
net = sum(int(s[0]) for s in allst if s[2].startswith("ok"))
row("PASS" if net == 0 else "FAIL", "back at the start position (net steps 0)", "net %d" % net)
bad = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(r"focus step refused|focus step dir=\S+ n=\d+ result=failed|focus hook stopped|focus hook steps=.* refused", l)]
row("PASS" if not bad else "FAIL", "no refused/failed step, no stopped hook", "; ".join(bad[:5]) or "none")
row("INFO", "setMotorFocus return values", "%s" % sorted(set(re.findall(r"focus step dir=\S+ n=\d+ result=ok value=(-?\d+)", log))))

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"focus step dir=")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the first write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)
row("INFO", "heat lock (last; focus does not use it)", (re.findall(r"status heatLock=(\S+)", log) or ["none"])[-1])

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
photos = [n for n in ("before", "plus5", "minus5", "after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye: before == after-undo)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 FOCUS %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_focus_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); photos and step logs are in $O:
 A. Held key, ours against VAVA's (5 s each, same remote, same key). Ours may send fewer calls, never more.
    Ours:   $ADB -s $CHROMA_SERIAL logcat -c
            $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.FocusHook        (opens our focus screen, nothing sent)
            hold Right on the remote for 5 s, then count our calls:
            $ADB -s $CHROMA_SERIAL logcat -d | grep -cE 'Prism +: focus step dir=\+1'
            back to the start: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.FocusHook --ez undo true
            (at most 20 steps per undo: repeat it after each 'focus hook done' until logcat shows
            'focus hook done ... net=0' or 'nothing to undo'), then Back.
    VAVA's: $ADB -s $CHROMA_SERIAL logcat -c
            open VAVA's Settings > Picture > electronic focus, hold Right for 5 s, then count VAVA's calls (its
            screen logs ' GFSetting:  num-<result>' after each setMotorFocus):
            $ADB -s $CHROMA_SERIAL logcat -d | grep -c 'GFSetting:  num-'
            close VAVA's screen with Back, and put the focus back with our hook, K = VAVA's count, at most 20 per command:
            $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.FocusHook --ei steps -20   (repeat, the last one -rest)
    PASS when our count <= VAVA's count. If a 5 s hold reaches the end of the lens travel, the way back can be off:
    compare with $O/before.jpg and fix with single presses.
 B. Sharpness at the same step counts: on VAVA's screen press Right 5 times (one by one), photo
      bash $CHROMA_REPO/tools/screen-photo.sh /path/vava-plus5.jpg
    then Left 10 times, photo vava-minus5.jpg, then Right 5 times, photo vava-back.jpg. Count VAVA's calls as above
    (must be 20). The live focus must look the same as in $O/plus5.jpg, minus5.jpg and before.jpg (the test patterns
    differ: ours are our own drawings; compare how sharp the lines are, not the patterns).
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 keystone: the user's live keystone is saved first, every point to both limits and back, reset, and the
# saved values put back exactly (verified by read-back) in the normal path and in the EXIT trap
# ---------------------------------------------------------------------------------------------------------------
KS_WAIT_S=30        # one hook request (a few calls, 100 ms apart, then a read-back) must end within this
KS_NAMES=(TopLeft TopMiddle TopRight LeftMiddle RightMiddle BottomLeft BottomMiddle BottomRight)
KS_POINT_X=(0 2 4 6 10 12 14 16)
# per coordinate 0..17: VAVA's range (KeystoneLimits: X -400..400, Y -300..300, one-sided at the edges; 8, 9 never moved)
KS_LOW=(0 0 -400 0 -400 0 0 -300 0 0 -400 -300 0 -300 -400 -300 -400 -300)
KS_HIGH=(400 300 400 300 0 300 400 300 0 0 0 300 400 0 400 0 0 0)

stage3_keystone() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-keystone-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc p c side lim out in val i n total pct
    STAGE3_NAME=KEYSTONE; RESTORE_FN=keystone_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; KS_SAVED=; KS_SAVED19=
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"

    line 2 "Clearing logcat, starting the keystone screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the saved keystone is put back and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh KeystoneActivity: no screen or hook left over from an earlier run
    sh_ am start -W -n $PKG/.KeystoneHook > "$O/am-start.txt"
    note_pid
    wait_log "keystone screen opened, values [-0-9,]*" 15 3 "Waiting for the keystone screen to read the values" || abort_stage3 "the keystone screen did not open"
    # the user's live keystone, exactly as read (CoordinatesIndex + 18 coordinates): put back at the end, whatever happens
    KS_SAVED19=$(grep -o 'keystone screen opened, values [-0-9,]*' "$LOG" | head -1 | sed 's/.*values //')
    KS_SAVED=$(echo "$KS_SAVED19" | cut -d, -f2-)
    echo "$KS_SAVED19" > "$O/saved-values.txt"
    [ "$(echo "$KS_SAVED" | tr ',' '\n' | grep -c .)" = 18 ] || abort_stage3 "the saved values are not 18 coordinates: '$KS_SAVED19'"
    echo; echo "Saved keystone (restored at the end): $KS_SAVED19"
    wait_s 6 4 "Reading the first temperatures"
    line 8 "Photo before"
    photo before

    # 1. keys on the live values: top left 3 x right, then 3 x left (back to the saved values)
    ks_expect_from_saved
    KS_EXP[0]=$((KS_EXP[0] + 3))
    ks_op tl-right3 "--ei point 0 --es key right --ei presses 3" 10 "Top left: 3 x right"
    KS_EXP[0]=$((KS_EXP[0] - 3))
    ks_op tl-left3 "--ei point 0 --es key left --ei presses 3" 12 "Top left: 3 x left (back)"

    # 2. every point to both limits and back: from all zeros but the one coordinate (so no span rule is in the way):
    #    set the limit, one press outward (nothing may be sent), one press inward (limit -/+ 1)
    n=0; total=64
    for p in 0 1 2 3 4 5 6 7; do
        for c in ${KS_POINT_X[$p]} $((KS_POINT_X[$p] + 1)); do
            for side in high low; do
                if [ $side = high ]; then lim=${KS_HIGH[$c]}; else lim=${KS_LOW[$c]}; fi
                if [ $((c % 2)) = 0 ]; then
                    [ $side = high ] && { out=right; in=left; } || { out=left; in=right; }
                else
                    [ $side = high ] && { out=down; in=up; } || { out=up; in=down; }
                fi
                pct=$((14 + n * 60 / total))
                ks_expect_zero; KS_EXP[$c]=$lim
                ks_op "c$c-$side-set" "--es set $(ks_csv)" $pct "${KS_NAMES[$p]} coordinate $c: $side limit $lim"
                ks_op "c$c-$side-out" "--ei point $p --es key $out --ei presses 1" $pct "${KS_NAMES[$p]} coordinate $c: $out at the limit (nothing sent)" limit
                if [ $side = high ]; then val=$((lim - 1)); else val=$((lim + 1)); fi
                KS_EXP[$c]=$val
                ks_op "c$c-$side-in" "--ei point $p --es key $in --ei presses 1" $pct "${KS_NAMES[$p]} coordinate $c: $in, one step back"
                n=$((n + 1))
            done
        done
    done

    # 3. VAVA's reset: all zeros; right after it the saved values go back (a reset would wipe the user's keystone)
    ks_expect_zero
    ks_op reset "--ez reset true" 76 "Reset (VAVA's Reset button)"
    wait_s 3 78 "Reset: letting the image settle"
    photo reset
    ks_expect_from_saved
    ks_op restore-after-reset "--es set $KS_SAVED" 80 "Putting the saved keystone back after the reset"
    wait_s 3 82 "Saved keystone: letting the image settle"
    photo after-restore

    # 4. close the screen (VAVA's leave: SET + SAVE of the kept values, then TERMINATE) and read the values again
    #    read-only (StatusActivity): the same check as the EXIT trap
    line 84 "Closing the keystone screen and checking the saved values"
    keystone_restore
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_keystone_table
    rc=$?
    stage3_keystone_manual
    return $rc
}

# expected 18 coordinates of the next hook request, in KS_EXP[0..17]
ks_expect_from_saved() { IFS=, read -r -a KS_EXP <<< "$KS_SAVED"; }
ks_expect_zero() { KS_EXP=(0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0); }
ks_csv() { local IFS=,; echo "${KS_EXP[*]}"; }

# ks_send "EXTRAS": one hook request. To the open (resumed) screen as a broadcast (the screen is not paused by it, so
# it never sends VAVA's leave because of the test); result=1 taken, 2 ignored (screen closing, logged), 0 no open
# screen: then through the alias, which opens or brings the screen first.
ks_send() {
    local r
    # shellcheck disable=SC2086
    r=$(sh_ am broadcast -a $PKG.KEYSTONE_HOOK -p $PKG $1 | grep -o 'result=[0-9]*')
    echo "$(date +%T) ks_send $1 -> broadcast ${r:-no result}" >> "$O/hook-sends.txt"
    case "$r" in
        result=1|result=2) return 0 ;;
        result=0) ;;       # no resumed screen: only then the alias (nothing open to pause)
        *)  # no answer (adb hiccup): do NOT start the alias, it would pause an open screen and send VAVA's leave;
            # the caller's wait for `keystone hook done` then times out and the stage stops (the trap restores)
            echo "$(date +%T) ks_send: no broadcast result, alias not started" >> "$O/hook-sends.txt"
            return 1 ;;
    esac
    # shellcheck disable=SC2086
    sh_ am start -n $PKG/.KeystoneHook $1 > /dev/null
}

# ks_op NAME "EXTRAS" PCT LABEL [limit]: one hook request, its end line (`keystone hook done op=`), its log lines into
# $O/op-NAME.txt and the expected coordinates into $O/expect-NAME.txt. Stops the stage (the trap restores) when the
# request is refused, the read-back differs from what was sent (match=no) or from the expected values, or, with
# "limit", when anything but the SAVE of OK was written (a press at a limit must send nothing).
ks_op() {
    local got
    line $3 "$4"
    ks_csv > "$O/expect-$1.txt"
    mark_log
    # shellcheck disable=SC2086
    ks_send "$2"
    wait_log "keystone hook done op=" $KS_WAIT_S $3 "$4: waiting for the read-back" \
        || { tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism: keystone' > "$O/op-$1.txt"; abort_stage3 "$4: the hook did not end within $KS_WAIT_S s"; }
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism: keystone' > "$O/op-$1.txt"
    note_pid
    grep -q 'keystone hook done op=.* match=yes' "$O/op-$1.txt" \
        || abort_stage3 "$4: $(grep 'keystone hook done' "$O/op-$1.txt" | tail -1 | sed 's/.*Prism: //')"
    got=$(grep -o 'keystone hook done op=.* readback=[-0-9,]*' "$O/op-$1.txt" | tail -1 | sed 's/.*readback=//' | cut -d, -f2-)
    [ "$got" = "$(ks_csv)" ] || abort_stage3 "$4: read back $got, expected $(ks_csv)"
    if [ "$5" = limit ]; then
        grep -q 'at limit, nothing sent' "$O/op-$1.txt" || abort_stage3 "$4: no 'at limit' line"
        ! grep -q 'keystone write mode=3 ' "$O/op-$1.txt" || abort_stage3 "$4: a SET was sent at the limit"
    fi
    check_temps || abort_stage3 "$TEMPERR"
}

# ks_wait REGEX SECONDS: like wait_log, but the temperature check only reports (used while restoring: stopping then
# would leave the user's keystone changed)
ks_wait() {
    local i
    for ((i = 0; i < $2; i++)); do
        tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "$1" && return 0
        perl -e 'select(undef, undef, undef, 1)'
        restore_temps
    done
    tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "$1"
}

# keystone_restore: puts the saved keystone back through the hook (SET + SAVE of exactly the saved 18 coordinates;
# opens the screen if it was closed), checks the hook's read-back, closes the screen with Back (VAVA's leave: SET +
# SAVE of the same values, TERMINATE), then reads the values again read-only (StatusActivity's getTrapzoidCorrection
# line `status keystone=`). RESTORE_OK=1 only when both read-backs equal the saved values; otherwise a loud NOT
# RESTORED with the exact values and the command to run.
keystone_restore() {
    local i got st
    RESTORE_OK=0; IN_RESTORE=1; RESTORE_TEMP_BAD=0; RESTORE_TEMP_LAST=
    if [ -z "$KS_SAVED" ]; then
        echo "!!! NOT RESTORED (nothing to restore): the keystone was never read, so this run changed nothing; check it:"
        echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.StatusActivity; $ADB -s $CHROMA_SERIAL logcat -d | grep 'status keystone='"
        echo "!!! and compare with the last saved values (e.g. keystone-saved/user-keystone-*.txt); to put them back:"
        echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.KeystoneHook --es set <18 values>   (then Back once)"
        IN_RESTORE=0
        return 1
    fi
    for ((i = 0; i < 4; i++)); do                  # a hook request still running refuses a new one: wait and retry
        mark_log
        ks_send "--es set $KS_SAVED"
        # "ignored: screen closing" / "still running" / "not open" come at once: retry after 3 s, not after 30
        ks_wait "keystone hook done op=set \|keystone hook op=set refused\|keystone hook op=set ignored\|keystone hook ignored: screen closing" $KS_WAIT_S || break
        tail -n +$((MARK + 1)) "$LOG" | grep -q "keystone hook done op=set " && break
        perl -e 'select(undef, undef, undef, 3)'
    done
    got=$(tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -o 'keystone hook done op=set.* readback=[-0-9,]*' | tail -1 | sed 's/.*readback=//' | cut -d, -f2-)
    echo "$got" > "$O/restore-readback.txt"
    mark_log
    sh_ input keyevent KEYCODE_BACK > /dev/null    # the screen is outside direction mode after a set: Back closes it
    ks_wait "keystone write mode=1 " 10 || true
    perl -e 'select(undef, undef, undef, 2)'
    tail -n +1 "$LOG" 2>/dev/null | grep 'Prism: keystone write' | tail -3 > "$O/close-writes.txt"
    mark_log
    sh_ am start -W -n $PKG/.StatusActivity > /dev/null
    ks_wait "status keystone=[-0-9,]*" 15 || true
    st=$(tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -o 'status keystone=[-0-9,]*' | tail -1 | sed 's/.*=//')
    echo "$st" > "$O/final-status-keystone.txt"
    sh_ input keyevent KEYCODE_BACK > /dev/null
    restore_temps
    IN_RESTORE=0
    [ "$RESTORE_TEMP_BAD" = 1 ] && echo "!!! the temperature check failed during the keystone restore (see above; $LOG)"
    if [ "$got" = "$KS_SAVED" ] && [ "$(echo "$st" | cut -d, -f2-)" = "$KS_SAVED" ]; then
        RESTORE_OK=1
        echo "Saved keystone restored and verified (hook read-back and a fresh read): $KS_SAVED"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: the keystone is NOT the saved one (adb may be gone)."
    echo "!!!   saved (CoordinatesIndex,18 coordinates): $KS_SAVED19"
    echo "!!!   hook read-back:                          ${got:-none}"
    echo "!!!   last read (status keystone):             ${st:-none}"
    echo "!!! Run, then press Back once on the remote (it closes the screen and keeps the values):"
    echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.KeystoneHook --es set $KS_SAVED"
    echo "!!! and check: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.StatusActivity; $ADB -s $CHROMA_SERIAL logcat -d | grep 'status keystone='"
    return 1
}

stage3_keystone_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import glob, os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
WRITE = re.compile(r"keystone write mode=(-?\d+) coordinate=(-?\d+) values=([-0-9,]+) why=(.*?) result=(.*)")
saved19 = rd("saved-values.txt").strip()
saved = saved19.split(",")[1:]

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
first_read = (re.findall(r"keystone read values=([-0-9,]+)", log) or [""])[0]
row("PASS" if saved19 and first_read == saved19 else "FAIL", "saved values = the first getTrapzoidCorrection", "saved %s; read %s" % (saved19 or "none", first_read or "none"))
writes = WRITE.findall(log)
row("PASS" if writes and writes[0][0] == "0" and writes[0][2] == saved19 and writes[0][4].startswith("ok") else "FAIL",
    "open: one STARTUP (mode 0) with the values read, unchanged", "first write: %s" % (" ".join(writes[0][:3]) if writes else "none"))
bad = [w for w in writes if not w[4].startswith("ok")]
row("PASS" if not bad else "FAIL", "every setTrapzoidCorrection result=ok (none refused/failed)", "; ".join("mode=%s %s: %s" % (w[0], w[3], w[4]) for w in bad[:5]) or "%d writes" % len(writes))
modes = sorted(set(w[0] for w in writes))
row("PASS" if set(modes) <= {"0", "1", "3", "5"} else "FAIL", "only VAVA's modes 0/1/3/5", "%s" % modes)
stopped = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if "keystone stopped:" in l or "keystone screen: setting not readable" in l]
row("PASS" if not stopped else "FAIL", "no stopped session", "; ".join(stopped[:3]) or "none")
ops = sorted(glob.glob(os.path.join(O, "op-*.txt")), key=os.path.getmtime)
okc, badops = 0, []
for f in ops:
    name = os.path.basename(f)[3:-4]
    t = open(f, errors="replace").read()
    exp = rd("expect-%s.txt" % name).strip()
    m = re.findall(r"keystone hook done op=\S+ readback=([-0-9,]+) expected=([-0-9,]+) match=(\w+)", t)
    rb = m[-1][0].split(",", 1)[1] if m and "," in m[-1][0] else ""
    good = bool(m) and m[-1][2] == "yes" and rb == exp
    if name.endswith("-out"):
        good = good and "at limit, nothing sent" in t and "keystone write mode=3 " not in t
    if good:
        okc += 1
    else:
        badops.append("%s: read %s expected %s" % (name, rb or "none", exp))
row("PASS" if ops and not badops else "FAIL", "each request: read-back = what was sent = expected",
    "%d/%d ok%s" % (okc, len(ops), ("; " + "; ".join(badops[:3])) if badops else ""))
lim = [os.path.basename(f)[3:-4] for f in ops if f.endswith("-set.txt") and "-high-" in f or f.endswith("-set.txt") and "-low-" in f]
row("PASS" if len(lim) == 32 else "FAIL", "8 points x 2 coordinates x both limits", "%d limit settings" % len(lim))
z = ",".join(["0"] * 19)
rs = [w for w in writes if w[3] == "reset"]
row("PASS" if [(w[0], w[2]) for w in rs] == [("3", z), ("5", z)] else "FAIL", "reset = VAVA's: SET zeros, SAVE zeros",
    "; ".join("mode=%s %s" % (w[0], w[2]) for w in rs) or "none")
rb = rd("restore-readback.txt").strip()
st = rd("final-status-keystone.txt").strip()
row("PASS" if rb == ",".join(saved) and st.split(",", 1)[-1] == ",".join(saved) else "FAIL", "saved keystone restored exactly (hook read-back and a fresh read)",
    "saved %s; hook %s; status %s" % (",".join(saved), rb or "none", st or "none"))
cw = WRITE.findall(rd("close-writes.txt"))
row("PASS" if [w[0] for w in cw] == ["3", "5", "1"] and all(w[2].split(",", 1)[1] == ",".join(saved) for w in cw) else "FAIL",
    "closing = VAVA's leave: SET, SAVE, TERMINATE with the saved values", "; ".join("mode=%s %s" % (w[0], w[3]) for w in cw) or "none")
ts = [logtime(l) for l in log.splitlines() if "keystone write mode=" in l]
ts = [t for t in ts if t is not None]
gaps = [b - a for a, b in zip(ts, ts[1:])]
row("INFO", "smallest gap between two writes (log time, after each call returned)", ("%.3f s" % min(gaps)) if gaps else "-")

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"keystone write mode=")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the first write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
photos = [n for n in ("before", "reset", "after-restore") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye: before == after-restore)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 KEYSTONE %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_keystone_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); the saved keystone was $KS_SAVED19, photos and logs are in $O:
 A. Reset picture, ours against VAVA's: open VAVA's Settings > Picture > Keystone correction, move to Reset, OK,
    take a photo   bash $CHROMA_REPO/tools/screen-photo.sh /path/vava-reset.jpg
    and compare with $O/reset.jpg (same picture). VAVA's Reset wipes the user's keystone: put it back at once with
      $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.KeystoneHook --es set $KS_SAVED
    then Back once, and check  $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.StatusActivity;
    $ADB -s $CHROMA_SERIAL logcat -d | grep 'status keystone='   (must end with $KS_SAVED).
 B. Side by side: in our screen (menu > Keystone Correction) move a point a few steps, OK, Back; open VAVA's screen:
    the picture and its point positions must be the same; move a point there, OK, Back; reopen ours: the
    'keystone screen opened, values' line in logcat must show VAVA's values. Put the saved values back as in A.
 C. Reboot test: change one point in our screen (OK, Back), note the 'status keystone=' line, reboot the projector;
    after boot the same line (StatusActivity) and the picture must be unchanged, as after the same change made with
    VAVA's screen. Put the saved values back as in A.
 D. Held key, ours against VAVA's: hold Right on the top-left point for 3 s in each screen and count the writes:
    ours  $ADB -s $CHROMA_SERIAL logcat -d | grep -c 'keystone write mode=3 '   (at most one per 100 ms, never more
    than VAVA's). Put the saved values back as in A.
MANUAL
}


# ---------------------------------------------------------------------------------------------------------------
# stage3 light: VAVA's light preset commands through our hook, then the user's start values put back and checked
# ---------------------------------------------------------------------------------------------------------------
LIGHT_JAVA=tools/aosp/device/chroma/apps/Prism/core/org/prism/projector/core/LightPresets.java
LIGHT_UNLOCK_S=60   # the heat lock needs 3 cool readings 5 s apart after the screen registers
LIGHT_WRITE_S=8     # one hook request must log its write within this (the slider sends 500 ms after the move)
LIGHT_FRESH_S=5     # the bright block starts only on a temperature reading younger than this
# Order: the dim rows first (customised mode from the saved values, then the slider 1..8: rows 0-7), each read back
# with `settings get`. Then the bright requests (rows 8, 9), each once and back to back, no photo and no read-back
# between them (one `settings get` after the last), and straight after them the restore. The seconds on rows 8-9 are
# logged (bright-seconds.txt and the table).
LIGHT_DIM_STEPS="mode:2 slider:1 slider:2 slider:3 slider:4 slider:5 slider:6 slider:7 slider:8"
LIGHT_BRIGHT_STEPS="mode:1 mode:0 slider:9 slider:10"
LIGHT_STEPS="$LIGHT_DIM_STEPS $LIGHT_BRIGHT_STEPS"

# light_cmd ROW: the AT command of LightPresets row ROW (read from our source, the table checked against VAVA's)
light_cmd() {
    python3 - "$LIGHT_JAVA" "$1" <<'PY'
import re, sys
src = open(sys.argv[1]).read()
body = re.search(r"ROWS\s*=\s*\{(.*?)\}\s*;", src, re.S).group(1)
rows = [[int(n) for n in re.findall(r"\d+", r)] for r in re.findall(r"\{([^{}]*)\}", body)]
r = rows[int(sys.argv[2])]
print("AT+SetCurrent=R:%d,G:%d,B:%d,Y:100" % tuple(r))
PY
}

# light_get: "model brightness customer" from Settings.Global ("null" for a missing key)
light_get() {
    echo "$(sh_ settings get global light_model | tr -d ' ') $(sh_ settings get global light_brightness | tr -d ' ') $(sh_ settings get global light_brightness_customer | tr -d ' ')"
}

# light_unlocked SECONDS PCT LABEL: waits for our app's heat lock to say unlocked (temperatures checked every second)
light_unlocked() {
    local i
    for ((i = 0; i < $1; i++)); do
        [ "$(grep -o 'status heatLock=[a-z:]*' "$LOG" | tail -1)" = "status heatLock=unlocked" ] && return 0
        line $2 "$3 ($((i + 1))/$1 s)"
        perl -e 'select(undef, undef, undef, 1)'
        if [ "$IN_RESTORE" = 1 ]; then restore_light_temps; else check_temps || abort_stage3 "$TEMPERR"; fi
    done
    return 1
}

# light_step NAME REQUEST PCT [noread]: one hook request (mode:M or slider:B), its write line, the settings read back
# (not with noread)
light_step() {
    local kind=${2%%:*} v=${2#*:} l
    line $3 "$2 through our hook"
    mark_log
    if [ "$kind" = mode ]; then sh_ am start -n $PKG/.LightHook --ei model "$v" > /dev/null
    else sh_ am start -n $PKG/.LightHook --ei brightness "$v" > /dev/null; fi
    wait_log "light write request=$kind:$v .*result=" $LIGHT_WRITE_S $(($3 + 1)) "$2: waiting for the write" \
        || abort_stage3 "$2: no write line within $LIGHT_WRITE_S s"
    l=$(tail -n +$((MARK + 1)) "$LOG" | grep -e "light write request=$kind:$v " | tail -1 | sed 's/.*Prism: //')
    echo "$l" > "$O/write-$1.txt"
    [ "$4" = noread ] || light_get > "$O/settings-$1.txt"
    note_pid
    echo "$l" | grep -q ' result=ok ' || abort_stage3 "$2: $l"
    check_temps || abort_stage3 "$TEMPERR"
}

stage3_light() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-light-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc s n pct
    STAGE3_NAME=LIGHT; RESTORE_FN=light_restore
    NO_TEMP_S=10       # a missing reading stops the run before our heat lock goes stale (15 s) and would refuse the restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; L_SAVED=; IN_RESTORE=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    [ -f "$LIGHT_JAVA" ] || { line 100 "$LIGHT_JAVA missing"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    # the user's light values: saved before anything else, put back at the end and in the EXIT trap
    L_SAVED=$(light_get)
    echo "$L_SAVED" > "$O/light-saved.txt"
    read -r L_M L_B L_C <<< "$L_SAVED"
    case "$L_M $L_B $L_C" in
        *[!0-9\ ]*|'') line 100 "unexpected saved light values '$L_SAVED' (expected three numbers): nothing written"; echo; exit 2 ;;
    esac
    { [ "$L_M" -ge 0 ] && [ "$L_M" -le 2 ] && [ "$L_C" -ge 1 ] && [ "$L_C" -le 10 ]; } \
        || { line 100 "saved light values '$L_SAVED' are outside VAVA's range: nothing written"; echo; exit 2; }
    for ((n = 0; n < 10; n++)); do light_cmd $n; done > "$O/light-rows.txt"
    echo "light_model=$L_M light_brightness=$L_B light_brightness_customer=$L_C saved in $O/light-saved.txt"

    line 3 "Clearing logcat, starting the light screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the saved light values are put back and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh screen: no write waiting from an earlier run
    sh_ am start -W -n $PKG/.LightHook > "$O/am-start.txt"
    note_pid
    wait_log "light screen opened" 15 5 "Waiting for the light screen" || abort_stage3 "the light screen did not open"
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'light screen opened' | tail -1 | sed 's/.*Prism: //' > "$O/opened.txt"
    light_unlocked $LIGHT_UNLOCK_S 8 "Waiting for 3 cool temperature readings (heat lock)" \
        || abort_stage3 "the heat lock did not unlock within $LIGHT_UNLOCK_S s ($(grep -o 'status heatLock=[a-z:]*' "$LOG" | tail -1)): nothing written"
    line 14 "Photo before ($L_SAVED)"
    photo before

    n=0
    for s in $LIGHT_DIM_STEPS; do
        pct=$((16 + n * 6))
        light_step "$(echo "$s" | tr ':' '-')" "$s" $pct
        case "$s" in slider:5|slider:1) wait_s 2 $((pct + 2)) "$s: settling"; photo "$(echo "$s" | tr ':' '-')" ;; esac
        n=$((n + 1))
    done

    light_fresh 70 || abort_stage3 "no fresh temperature reading before the bright rows: $TEMPERR"
    pct=72
    for s in $LIGHT_BRIGHT_STEPS; do
        light_step "$(echo "$s" | tr ':' '-')" "$s" $pct noread
        pct=$((pct + 3))
    done
    light_get > "$O/settings-$(echo "${LIGHT_BRIGHT_STEPS##* }" | tr ':' '-').txt"

    line 84 "Putting the saved light values back"
    light_restore
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }
    photo after-restore
    sh_ input keyevent KEYCODE_BACK > /dev/null     # closes the screen; nothing is waiting
    wait_s 2 90 "Closing the screen"

    line 92 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    light_get > "$O/settings-final.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_light_table
    rc=$?
    stage3_light_manual
    return $rc
}

# light_fresh PCT: waits (up to 12 s) for a new temperature line, then 0 if the checks pass and it is younger than
# LIGHT_FRESH_S; the bright block starts at once after it
light_fresh() {
    local n0 i
    n0=$(grep -c 'status temperatures=' "$LOG")
    for ((i = 0; i < 60; i++)); do
        if [ "$(grep -c 'status temperatures=' "$LOG")" != "$n0" ]; then
            check_temps || return 1
            [ $(($(date +%s) - LASTCHG)) -lt $LIGHT_FRESH_S ] && return 0
            TEMPERR="the new reading is $(($(date +%s) - LASTCHG)) s old"; return 1
        fi
        line $1 "Waiting for a fresh temperature reading before the bright rows ($((i / 5 + 1)) s)"
        perl -e 'select(undef, undef, undef, 0.2)'
        [ $((i % 5)) = 4 ] && { check_temps || return 1; }
    done
    TEMPERR="no new temperature line within 12 s"
    return 1
}

# light_bright_seconds: seconds on rows 8-9 so far (from our write lines) into bright-seconds.txt, and printed
light_bright_seconds() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import sys
t, n, still = bright_seconds(open(sys.argv[1], errors="replace").read().replace("\r", ""))
print("%.1f s on rows 8-9 (%d bright writes)%s" % (t, n, "; STILL ON A BRIGHT ROW at the end of the log" if still else ""))
PY
    } | python3 - "$LOG" | tee "$O/bright-seconds.txt"
}

# restore_light_temps: the temperature check during the restore. Report only (the restore goes on: it brings the light
# back to the saved row, dimmer than the bright rows of the test); each new reason is printed once.
restore_light_temps() {
    check_temps && return 0
    RESTORE_TEMP_BAD=1
    [ "$TEMPERR" = "$RESTORE_TEMP_LAST" ] && return 1
    RESTORE_TEMP_LAST=$TEMPERR
    echo "!!! temperatures during the light restore: $TEMPERR"
    return 1
}

# light_restore_request REQUEST: one restore request through the hook; 0 when its write line says result=ok. Refused
# by the heat lock (e.g. stale after a gap in the readings): waits for a fresh temperature line and the lock to open
# again, then retries, until RESTORE_END (60 s after the restore started).
light_restore_request() {
    local kind=${1%%:*} v=${1#*:} i l left n0
    while :; do
        left=$((RESTORE_END - $(date +%s)))
        [ $left -gt 0 ] || { echo "Restore $1: the 60 s for the restore are used up"; return 1; }
        light_unlocked $left 86 "Restore: waiting for the heat lock to unlock" || { echo "Restore $1: heat lock still locked"; return 1; }
        mark_log
        if [ "$kind" = mode ]; then sh_ am start -n $PKG/.LightHook --ei model "$v" > /dev/null
        else sh_ am start -n $PKG/.LightHook --ei brightness "$v" > /dev/null; fi
        for ((i = 0; i < LIGHT_WRITE_S; i++)); do
            l=$(tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -e "light write request=$kind:$v " | tail -1)
            [ -n "$l" ] && break
            perl -e 'select(undef, undef, undef, 1)'
            restore_light_temps
        done
        echo "$l" | sed 's/.*Prism: //' >> "$O/restore-writes.txt"
        echo "$l" | grep -q ' result=ok ' && return 0
        echo "$l" | grep -q 'result=refused: heat lock' || return 1
        echo "Restore $1 refused by the heat lock: waiting for a fresh temperature reading, then trying again"
        n0=$(grep -c 'status temperatures=' "$LOG")
        while [ "$(grep -c 'status temperatures=' "$LOG")" = "$n0" ] && [ "$(date +%s)" -lt "$RESTORE_END" ]; do
            line 86 "Restore: waiting for a fresh temperature reading ($((RESTORE_END - $(date +%s))) s left)"
            perl -e 'select(undef, undef, undef, 1)'
            restore_light_temps
        done
    done
}

# light_last_row: "R" of the last light write with result=ok in the log (empty when none)
light_last_row() {
    grep -e 'light write .* row=[0-9]* .*result=ok ' "$LOG" 2>/dev/null | tail -1 | sed 's/.* row=\([0-9]*\) .*/\1/'
}

# light_restore: the saved values back through VAVA's own paths (no other way exists): the slider to the saved custom
# brightness (light_model=2, light_brightness=light_brightness_customer=C, row C-1), then for a saved fixed mode its tile
# (light_model=M, light_brightness=10|9, row 9|8). Verified by Settings read back (all three keys equal the saved
# ones) and the final write line with result=ok and exactly the saved state's AT+SetCurrent; RESTORE_OK=1 only then.
light_restore() {
    local want_row want_cmd got last lrow ok=1
    RESTORE_OK=0; IN_RESTORE=1; RESTORE_TEMP_BAD=0; RESTORE_TEMP_LAST=; RESTORE_END=$(($(date +%s) + 60))
    if [ -z "$L_SAVED" ]; then
        echo "!!! NOT RESTORED: the light values were never read (nothing was written by this run)"; IN_RESTORE=0; return 1
    fi
    if ! grep -q 'light write .*cmd=' "$LOG" 2>/dev/null && [ "$(light_get)" = "$L_SAVED" ]; then
        RESTORE_OK=1; IN_RESTORE=0
        light_get > "$O/settings-restored.txt"
        echo "Light untouched: no light command was sent by this run and the settings are the saved '$L_SAVED'"
        return 0
    fi
    mark_log
    : > "$O/restore-writes.txt"
    light_restore_request "slider:$L_C" || ok=0
    if [ $ok = 1 ] && [ "$L_M" != 2 ]; then light_restore_request "mode:$L_M" || ok=0; fi
    restore_light_temps
    IN_RESTORE=0
    case "$L_M" in 0) want_row=9 ;; 1) want_row=8 ;; *) want_row=$((L_C - 1)) ;; esac
    want_cmd=$(light_cmd $want_row)
    got=$(light_get)
    last=$(tail -n 1 "$O/restore-writes.txt" 2>/dev/null)
    echo "$got" > "$O/settings-restored.txt"
    [ "$RESTORE_TEMP_BAD" = 1 ] && echo "!!! the temperature check failed during the light restore (see above; $LOG)"
    if [ $ok = 1 ] && [ "$got" = "$L_SAVED" ] && echo "$last" | grep -qF "cmd=$want_cmd result=ok "; then
        RESTORE_OK=1
        echo "Light restored and verified: settings '$got' = saved, last command $want_cmd (row $want_row)"
        tail -n +$((MARK + 1)) "$LOG" | grep -v 'Prism' | grep -qF "$want_cmd" \
            && echo "  SmcService's own log line for $want_cmd seen" \
            || echo "  (no SmcService log line for $want_cmd; our write line is the proof)"
        light_bright_seconds
        return 0
    fi
    lrow=$(light_last_row)
    echo
    echo "!!! NOT RESTORED: light settings are '$got', saved '$L_SAVED' (model brightness customer); last write: ${last:-none}"
    case "$lrow" in
        8|9) echo "!!! LAST KNOWN ROW IS $lrow: A BRIGHT ROW (8-9). The laser is probably still bright." ;;
        '') echo "!!! last known row: none (no light write with result=ok in the log)" ;;
        *) echo "!!! last known row: $lrow (not a bright row; rows 8-9 are the bright ones)" ;;
    esac
    light_bright_seconds
    echo "!!! The laser may be at another preset than the user's. With the projector cool, run:"
    echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.LightHook --ei brightness $L_C"
    [ "$L_M" != 2 ] && echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.LightHook --ei model $L_M"
    echo "!!! then check: $ADB -s $CHROMA_SERIAL shell settings get global light_model   (and light_brightness, light_brightness_customer)"
    echo "!!! and: $ADB -s $CHROMA_SERIAL logcat -d | grep 'light write' | tail -2   (must end with cmd=$want_cmd result=ok)"
    return 1
}

stage3_light_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
STEPS = sys.argv[2].split()
BRIGHT = sys.argv[3].split()
ABS_CW, ABS_OTHER, MAX_RISE = int(sys.argv[4]), int(sys.argv[5]), int(sys.argv[6])
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
cmds = [l.strip() for l in rd("light-rows.txt").splitlines()]
saved = rd("light-saved.txt").split()

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
row("PASS" if len(cmds) == 10 else "FAIL", "LightPresets rows read", "%d rows" % len(cmds))
row("PASS" if len(saved) == 3 else "FAIL", "saved light values", " ".join(saved) or "none")
row("PASS" if "light screen opened" in log else "FAIL", "light screen opened", rd("opened.txt").strip() or "no line")
row("PASS" if not re.search(r"light write .*cmd=", log.split("status heatLock=unlocked")[0]) else "FAIL",
    "no light command before the heat lock unlocked", "checked")

state = [int(x) for x in saved] if len(saved) == 3 else [1, 9, 9]
for s in STEPS:
    kind, v = s.split(":")
    v = int(v)
    if kind == "mode":
        m, b, c = v, state[1], state[2]
        if v == 0: b, rowi = 10, 9
        elif v == 1: b, rowi = 9, 8
        else: rowi = min(10, max(1, c)) - 1; c = min(10, max(1, c))
        state = [m, b, c]
    else:
        state = [2, v, v]; rowi = v - 1
    name = s.replace(":", "-")
    w = rd("write-%s.txt" % name).strip()
    st = rd("settings-%s.txt" % name).split()
    want = "%d %d %d" % tuple(state)
    noread = s in BRIGHT and s != BRIGHT[-1]     # bright block: one `settings get`, after its last step
    ok = (" result=ok " in w + " " and "cmd=%s " % cmds[rowi] in w and " row=%d " % rowi in w
          and "settings=light_model=%d,light_brightness=%d,light_brightness_customer=%d" % tuple(state) in w
          and (noread or " ".join(st) == want))
    row("PASS" if ok else "FAIL", "%s: row %d, settings %s" % (s, rowi, want),
        "log: %s; settings get: %s" % (w.split("cmd=")[-1] if w else "no write line",
                                        "after the bright block" if noread else (" ".join(st) or "-")))

sent = re.findall(r"light write request=(\S+) .*cmd=(\S+) result=ok", log)
expected = len(STEPS) + len([l for l in rd("restore-writes.txt").splitlines() if " result=ok " in l])
row("PASS" if len(sent) == expected else "FAIL", "light commands sent = requests (nothing extra)", "%d sent, %d expected" % (len(sent), expected))
bad = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(r"light write .*result=(refused|failed)", l)]
row("PASS" if not bad else "FAIL", "no refused/failed light write", "; ".join(bad[:4]) or "none")
other = sorted(set(re.findall(r"(AT\+SetCurrent=R:\d+,G:\d+,B:\d+,Y:\d+)", "\n".join(l for l in log.splitlines() if "Prism" not in l))) - set(cmds))
row("PASS" if not other else "FAIL", "no AT+SetCurrent outside the preset table in the log", ", ".join(other) or "none")
seen = [c for c in set(c for _, c in sent) if any(c in l and "Prism" not in l for l in log.splitlines())]
row("INFO", "SmcService's own log lines for our commands", "%d of %d distinct commands seen" % (len(seen), len(set(c for _, c in sent))))

final = rd("settings-final.txt").split()
restored = rd("settings-restored.txt").split()
row("PASS" if saved and final == saved and restored == saved else "FAIL", "saved light values back (restore verified)",
    "saved %s, after restore %s, at the end %s; last restore write: %s" % (" ".join(saved), " ".join(restored), " ".join(final),
    (rd("restore-writes.txt").strip().splitlines() or ["none"])[-1].split("cmd=")[-1]))

rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"light write .*cmd=", max_gap=10)
row("PASS" if cov_ok and rise <= MAX_RISE else "FAIL",
    "temperatures kept arriving (no gap > 10 s from the first write to the end, >= 3), rise <= %d C" % MAX_RISE,
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)
peak, over = temp_peaks(log, ABS_CW, ABS_OTHER)
row("PASS" if peak and not over else "FAIL", "absolute limits: cw < %d C, every other sensor < %d C" % (ABS_CW, ABS_OTHER),
    ("AT OR ABOVE THE LIMIT: %s; " % ", ".join(over) if over else "") +
    "highest: %s" % (", ".join("%s %d" % kv for kv in sorted(peak.items())) or "no reading"))
bs, bn, still = bright_seconds(log)
saved_bright = len(saved) == 3 and saved[0] in ("0", "1")    # the user's own mode is a bright row: the restore ends there
want_bn = len(BRIGHT) + (len([l for l in rd("restore-writes.txt").splitlines() if " result=ok " in l and "request=mode:" in l]) if saved_bright else 0)
row("PASS" if bn == want_bn and (saved_bright or not still) else "FAIL", "time on the bright rows 8-9 (then restored)",
    "%.1f s over %d bright writes (%d expected)%s%s" % (bs, bn, want_bn, "; STILL BRIGHT at the end of the log" if still else "",
    " (the saved mode %s is itself a bright row: its time to the end of the log is counted)" % saved[0] if saved_bright else ""))
locks = re.findall(r"status heatLock=(\S+)", log)
after = locks[locks.index("unlocked"):] if "unlocked" in locks else []
row("PASS" if after and all(x == "unlocked" for x in after) else "FAIL", "heat lock stayed unlocked once open", "states after unlock: %s" % sorted(set(after)))
row("INFO", "heat-lock refusal on the device", "not triggered: it needs the projector at VAVA's heat-warning temperatures; covered by host tests (LightSessionTest, HardwareGuard rules)")

sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
photos = [n for n in ("before", "slider-5", "slider-1", "after-restore") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye: before == after-restore)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 LIGHT %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" "$LIGHT_STEPS" "$LIGHT_BRIGHT_STEPS" "$ABS_CW" "$ABS_OTHER" "$MAX_RISE" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_light_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); the saved light values were '$L_SAVED' (model brightness customer),
photos and write lines are in $O:
 A. Side by side with VAVA's own screens (stage 4), projector cool (our status page: heat lock unlocked):
    VAVA: Settings > Picture > Light Source Settings. Pick Standard, Bright, Customized on its mode bar, and move
    its brightness slider; after each, read
      $ADB -s $CHROMA_SERIAL logcat -d | grep 'AT+SetCurrent' | tail -1
      $ADB -s $CHROMA_SERIAL shell settings get global light_model   (and light_brightness, light_brightness_customer)
    and compare with $O/write-*.txt and settings-*.txt: same command, same values. Take photos at slider 5 and 1
    (bash $CHROMA_REPO/tools/screen-photo.sh /path/vava-slider5.jpg) and compare with slider-5.jpg, slider-1.jpg.
 B. Our screen by hand: open it from our menu, check the look against vava-ui/5-light-screen.png (rows, values,
    focused row, mode info box), OK on each row (mode bar, brightness bar), Back closes a bar, then the screen.
 C. Heat lock: it cannot be triggered safely on the device (it needs VAVA's heat-warning temperatures); host tests
    cover it. Optional: right after a fresh start of our app (force-stop, then open the light screen; from our menu
    the readings already flow and the lock is usually open) a key press is held while the lock is starting, up to
    20 s, and sent if the lock opens meanwhile, else refused with the toast "Locked (heat)"; the log says
    "light press ... held" then "released" or "result=refused".
 D. End on the saved values: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.LightHook --ei brightness ${L_C:-C}$( [ "${L_M:-2}" != 2 ] && echo " ; then --ei model $L_M")
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# soak: one evening of normal use (Task 10). Reads only: logcat and dropbox since SINCE, nothing is started.
# ---------------------------------------------------------------------------------------------------------------
# Android 9 range: what VAVA's own Android 9 showed. watch-fans.py records 62 C (color wheel) and 57 C (lasers,
# DMD, ambient) at idle and shuts down at 68 / 64, below VAVA's 70 C power-off; we use those same two limits,
# so a soak that passes would not have tripped the guard either. VAVA's warning (level 5) starts lower for
# some sensors (env 38, DMD 62, red 48, blue 69, CW 92 or red 54): a TEMP_WARNING in the log is a FAIL by itself.
SOAK_LIMIT_CW=68
SOAK_LIMIT_OTHER=64

soak() {
    local SINCE FILE MIN_HOURS=2 A O mmdd
    while [ $# -gt 0 ]; do
        case "$1" in
            --min-hours) MIN_HOURS=$2; shift 2 ;;
            --min-hours=*) MIN_HOURS=${1#*=}; shift ;;
            *) if [ -z "$SINCE" ]; then SINCE=$1; else FILE=$1; fi; shift ;;
        esac
    done
    # a plain decimal number above 0 ("2", "1.5"); "1.2.3", ".", "0" are refused
    [[ "$MIN_HOURS" =~ ^[0-9]+(\.[0-9]+)?$ ]] && [[ ! "$MIN_HOURS" =~ ^0+(\.0+)?$ ]] \
        || { echo "--min-hours needs a number above 0 (e.g. 2 or 1.5), got '$MIN_HOURS'"; exit 2; }
    if ! date -j -f '%Y-%m-%d %H:%M' "$SINCE" +%s >/dev/null 2>&1 && ! date -d "$SINCE" +%s >/dev/null 2>&1; then
        echo "usage: $0 soak [--min-hours H] 'YYYY-MM-DD HH:MM' [saved-logcat-file]   (the projector's clock, when the evening started; H default 2)"; exit 2
    fi
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/soak-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    sh_() { timeout 60 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    mmdd=${SINCE:5:11}      # "MM-DD HH:MM" of logcat's "MM-DD HH:MM:SS.mmm"
    echo "$SINCE" > "$O/since.txt"; echo "$MIN_HOURS" > "$O/min-hours.txt"

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ cat /proc/uptime > "$O/uptime.txt"
    line 15 "Reading the logcat since $SINCE"
    if [ -n "$FILE" ]; then tr -d '\r' < "$FILE" > "$O/logcat.txt"
    else timeout 120 $A logcat -d -v threadtime -t "${mmdd}:00.000" 2>/dev/null | tr -d '\r' | perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt"; fi
    timeout 60 $A logcat -b crash -d -v threadtime 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 60 "Reading the dropbox"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    sh_ 'pidof com.smc.common' > "$O/smc-pid-after.txt"
    line 100 "Collected in $O"; echo

    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys, datetime
O, LIM_CW, LIM_OTHER = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
SINCE = rd("since.txt").strip()                       # YYYY-MM-DD HH:MM
MIN_H = float(rd("min-hours.txt").strip() or 2)
S_DT = datetime.datetime.strptime(SINCE, "%Y-%m-%d %H:%M")
since_t = S_DT.timestamp()
def abst(l):
    """Absolute time of a logcat threadtime line. Logcat has no year: take SINCE's year, and the next one when the
    line's month-day is before SINCE's (an evening across New Year). None when the line has no time."""
    m = re.match(r"(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})\s", l)
    if not m:
        return None
    mo, d, h, mi, se, ms = (int(x) for x in m.groups())
    y = S_DT.year + (1 if (mo, d) < (S_DT.month, S_DT.day) else 0)
    try:
        return datetime.datetime(y, mo, d, h, mi, se).timestamp() + ms / 1000.0
    except ValueError:
        return None
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
timed = [(abst(l), l) for l in rd("logcat.txt").replace("\r", "").splitlines()]
timed = [(t, l) for t, l in timed if t is not None and t >= since_t]
log = "\n".join(l for t, l in timed)

# 1. the log covers the evening (logcat is a ring buffer: a long evening can roll over)
if timed:
    late = timed[0][0] - since_t
    row("PASS" if late <= 600 else "FAIL", "log covers the evening",
        "%d lines, %s .. %s; first line %.0f min after %s%s" % (len(timed), timed[0][1][:14], timed[-1][1][:14], late / 60.0, SINCE,
        "" if late <= 600 else " (the buffer rolled over: save the evening's log with adb logcat > file next time)"))
else:
    row("FAIL", "log covers the evening", "no logcat lines since %s" % SINCE)

# 2. temperatures: VAVA's MonitorService reply lines (every 5 s, whether or not our app is open)
NAMES = [("NtcCw1", "cw"), ("NtcDmd1", "dmd"), ("NtcRedLaser1", "red"), ("NtcGreenLaser1", "green"),
         ("NtcBlueLaser1", "blue"), ("NtcEnv1", "env")]
reads = []
for t, l in timed:
    m = re.search(r"AT\+Temperature#(\S+)", l)
    if m:
        reads.append((t, l[:14], dict((k, int(v)) for k, v in re.findall(r"(Ntc\w+?):(-?\d+)", m.group(1)))))
row("PASS" if len(reads) >= 20 else "FAIL", "temperature log present", "%d readings (one per 5 s while the projector is on)" % len(reads))
span_h = (reads[-1][0] - reads[0][0]) / 3600.0 if reads else 0
row("PASS" if span_h >= MIN_H else "FAIL", "temperature log spans the evening",
    "%.2f h from the first to the last reading (at least %g h; --min-hours)" % (span_h, MIN_H))
if reads:
    seen = set(k for t, stamp, d in reads for k in d)
    missing = [n for n, _ in NAMES if n not in seen]
    row("PASS" if not missing else "FAIL", "all six sensors reported", ("missing: " + ", ".join(missing)) if missing else ", ".join(s_ for _, s_ in NAMES))
    mx = {}
    for t, stamp, d in reads:
        for k, v in d.items():
            if v > mx.get(k, (-999, ""))[0]:
                mx[k] = (v, stamp)
    over = []
    for k, (v, stamp) in sorted(mx.items()):
        lim = LIM_CW if k == "NtcCw1" else LIM_OTHER
        if v >= lim:
            over.append("%s %d C at %s (limit %d)" % (k[3:], v, stamp, lim))
    row("PASS" if not over else "FAIL", "temperatures within the Android 9 range",
        "; ".join(over) or "highest per sensor: " + ", ".join("%s %d" % (k[3:], v[0]) for k, v in sorted(mx.items())) +
        " (limits CW %d, others %d; Android 9 idle 62 / 57)" % (LIM_CW, LIM_OTHER))
    bad = [(stamp, d) for t, stamp, d in reads if any(v < 0 for v in d.values())]
    row("PASS" if not bad else "FAIL", "no sensor error (negative reading)", ("%d, first at %s: %s" % (len(bad), bad[0][0], bad[0][1])) if bad else "none")
    ts = [t for t, s_, d in reads]
    gaps = [(b - a, a) for a, b in zip(ts, ts[1:]) if b - a > 60]
    row("INFO", "gaps over 60 s between readings", ("%d, largest %.0f s (projector off or asleep is normal)" % (len(gaps), max(g for g, a in gaps))) if gaps else "none")

# 3. no warnings. SmcService (VAVA's fan app) starts the warning at level 5 with the TEMP_WARNING intent, level 6 with
# ShutDownService (design, "Hardware safety rules"); it logs no end. Any such line in the evening is a FAIL. A missing
# line means "no warning" only because the readings above show the fan app running and reporting the whole time.
warn = [l for l in log.splitlines() if re.search(r"TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage|ShutDownService", l)]
row("PASS" if not warn else "FAIL", "no temperature warning (SmcService TEMP_WARNING / level 5)",
    ("%d, first: %s" % (len(warn), warn[0][:160])) if warn else "none seen; evidence: %d readings over %.2f h" % (len(reads), span_h))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)\s+(\S+)", re.M)
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and entry.match(l).group(1) >= SINCE + ":00"
       and CRASH.search(entry.match(l).group(2))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no dropbox crash entries since", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
avc = [l for l in log.splitlines() if "avc:" in l and re.search(r"org\.(prism|chroma)\.projector|rism\.projector", l)]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known (the image's sepolicy rule removes it)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
crash_since = [l for l in rd("crash-buffer.txt").replace("\r", "").splitlines() if (abst(l) or 0) >= since_t]
fatal = [l for l in crash_since + log.splitlines()
         if re.search(r"org\.(prism|chroma)\.projector", l) and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("smc-pid-after.txt").strip() else "FAIL", "SmcService (fan app) running", rd("smc-pid-after.txt").strip() or "not running")
up = float((rd("uptime.txt").split() or ["0"])[0])
row("INFO", "uptime / build", "%.1f h; %s, %s" % (up / 3600, rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSOAK %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" $SOAK_LIMIT_CW $SOAK_LIMIT_OTHER | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 top: the top menu, read only (opens it, checks the 7 row texts in a uiautomator dump, presses nothing)
# ---------------------------------------------------------------------------------------------------------------
stage3_top() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    local A="$ADB -s $CHROMA_SERIAL" O L i rows=""
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-top-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    line 15 "Clearing logcat, starting the top menu"
    timeout 15 $A logcat -c 2>/dev/null
    sh_ am force-stop $PKG
    sh_ am start -W -n $PKG/.MainActivity > "$O/am-start.txt"
    for ((i = 0; i < 15; i++)); do
        timeout 15 $A logcat -d -v threadtime 2>/dev/null | perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt"
        rows=$(grep -o 'top menu opened, [0-9]* rows: .*' "$O/logcat.txt" | tail -1 | tr -d '\r')
        [ -n "$rows" ] && break
        line $((20 + i * 2)) "Waiting for the top menu ($((i + 1))/15 s)"
        perl -e 'select(undef, undef, undef, 1)'
    done
    [ -n "$rows" ] || { line 100 "FAIL: the top menu did not report opening"; echo; exit 1; }
    perl -e 'select(undef, undef, undef, 2)'
    line 60 "Reading the screen (uiautomator dump)"
    sh_ uiautomator dump /sdcard/prism-top.xml > "$O/dump-msg.txt"
    sh_ cat /sdcard/prism-top.xml > "$O/dump.xml"
    sh_ rm -f /sdcard/prism-top.xml
    python3 - "$O/dump.xml" "$rows" > "$O/table.txt" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
n, labels = re.match(r"top menu opened, (\d+) rows: (.*)$", sys.argv[2]).groups()
labels = labels.split("|")
texts = re.findall(r'text="([^"]*)"[^>]*package="org\.prism\.projector"', xml)
ok = int(n) == 7 and len(labels) == 7
print("%s  7 rows reported by the app (%s)" % ("PASS" if ok else "FAIL", n))
pos = -1
for l in labels:
    esc = l.replace("&", "&amp;")
    found = [i for i, t in enumerate(texts) if t == esc or t == l]
    good = bool(found) and found[0] > pos
    if found: pos = found[0]
    ok = ok and good
    print("%s  row text on screen: %s" % ("PASS" if good else "FAIL", l))
print("RESULT " + ("PASS" if ok else "FAIL"))
sys.exit(0 if ok else 1)
PY
    local rc=$?
    line 100 "stage3 top: $([ $rc = 0 ] && echo PASS || echo FAIL), files in $O"; echo
    cat "$O/table.txt"
    echo "Nothing was pressed or written, so there is nothing to restore; no temperature coverage needed."
    return $rc
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 image: one Settings.Global slider value and one TvConfig picture mode through our hook, undone and checked
# ---------------------------------------------------------------------------------------------------------------
IMAGE_WAIT_S=15     # one hook request must end (`image hook done`) within this

# image_status_field FILE NAME: the value of NAME (e.g. tv.picture_mode, g.brightness) in the last status line of FILE
image_status_field() {
    grep -o "status image .*" "$1" 2>/dev/null | tail -1 | tr ' ' '\n' | grep "^$2=" | head -1 | cut -d= -f2
}

# image_hook PHASE PCT LABEL ARGS...: one hook request; its own log lines go to $O/hook-PHASE.txt
image_hook() {
    local ph=$1 pct=$2 lab=$3
    shift 3
    mark_log
    sh_ am start -n $PKG/.ImageHook "$@" > "$O/am-$ph.txt"
    note_pid
    wait_log "image hook done" $IMAGE_WAIT_S $pct "$lab" \
        || { tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism: ' > "$O/hook-$ph.txt"; abort_stage3 "$lab: no 'image hook done' within $IMAGE_WAIT_S s"; }
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism: ' > "$O/hook-$ph.txt"
    wait_s 3 $((pct + 2)) "$lab: watching the temperatures"
}

# image_restore: EXIT trap. Sends undo through the hook (the screen keeps the values from before its first write),
# then compares settings / the status line with the saved values. Loud NOT RESTORED with the commands on failure.
image_restore() {
    local i gb tm
    RESTORE_OK=0
    if [ -z "$IMG_MODE0" ]; then
        echo "Nothing was written yet (the start values were never read): nothing to restore."
        RESTORE_OK=1; return 0
    fi
    mark_log
    sh_ am start -n $PKG/.ImageHook --ez undo true > /dev/null
    for ((i = 0; i < IMAGE_WAIT_S; i++)); do
        tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "image hook done" && break
        perl -e 'select(undef, undef, undef, 1)'
    done
    tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -e 'Prism: ' > "$O/hook-restore.txt"
    gb=$(sh_ settings get global g_video__brightness | tr -d ' ')
    tm=$(image_status_field "$O/hook-restore.txt" tv.picture_mode)
    if grep -q "image undo done ok" "$O/hook-restore.txt" && [ "$gb" = "$IMG_GB0" ] && [ "$tm" = "$IMG_MODE0" ]; then
        RESTORE_OK=1
        echo "Image values restored and verified (picture_mode $tm, settings g_video__brightness $gb)"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: picture_mode is '${tm:-unread}' (start $IMG_MODE0), settings g_video__brightness is '$gb' (start $IMG_GB0); no 'image undo done ok', or adb is gone."
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --ez undo true"
    echo "!!! and if the screen was closed (undo then has nothing to put back):"
    echo "!!!   $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv g_video__picture_mode --ei value $IMG_MODE0"
    if [ "$IMG_GB0" = null ]; then
        echo "!!!   $ADB -s $CHROMA_SERIAL shell settings delete global g_video__brightness"
    else
        echo "!!!   $ADB -s $CHROMA_SERIAL shell settings put global g_video__brightness $IMG_GB0"
    fi
    return 1
}

stage3_image() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-image-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc
    STAGE3_NAME=IMAGE; RESTORE_FN=image_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; IMG_MODE0=; IMG_GB0=
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"

    line 4 "Clearing logcat, starting the image screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the values written are undone and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh ImageActivity (process :image): nothing left over from an earlier run
    sh_ am start -W -n $PKG/.ImageHook --ez status true > "$O/am-start.txt"
    wait_log "image hook done" $IMAGE_WAIT_S 6 "Waiting for the image screen" || abort_stage3 "the image screen did not open"
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism: ' > "$O/hook-open.txt"
    grep -q "image screen opened tvconfig=ok" "$O/hook-open.txt" \
        || abort_stage3 "TvConfig is closed: $(grep -o 'image screen opened .*' "$O/hook-open.txt" | tail -1)"
    p=$(sh_ pidof $PKG:image | tr -d ' '); [ -n "$p" ] && echo "$p" >> "$O/our-pids.txt"
    note_pid
    wait_s 6 8 "Reading the first temperatures"

    # the start values: the status line (TvConfig) and settings (Settings.Global)
    IMG_MODE0=$(image_status_field "$O/hook-open.txt" tv.picture_mode)
    IMG_GB0=$(sh_ settings get global g_video__brightness | tr -d ' ')
    echo "$IMG_MODE0" > "$O/start-picture_mode.txt"; echo "$IMG_GB0" > "$O/start-brightness.txt"
    grep -o "status image .*" "$O/hook-open.txt" | tail -1 > "$O/status-before.txt"
    case "$IMG_MODE0" in 7|9|3|2|10|11|0) ;; *) IMG_MODE0=; abort_stage3 "picture_mode not read or not one of VAVA's modes: '$(image_status_field "$O/hook-open.txt" tv.picture_mode)'" ;; esac
    case "$IMG_GB0" in null) GB1=50 ;; 100) GB1=99 ;; [0-9]|[0-9][0-9]) GB1=$((IMG_GB0 + 1)) ;; *) IMG_MODE0=; abort_stage3 "g_video__brightness is not 0..100 or unset: '$IMG_GB0'" ;; esac
    [ "$IMG_MODE0" = 7 ] && MODE1=9 || MODE1=7
    echo "$GB1 $MODE1" > "$O/written-values.txt"

    line 20 "Photo before"
    photo before
    image_hook brightness 26 "Settings.Global g_video__brightness $IMG_GB0 -> $GB1" --es global g_video__brightness --ei value $GB1
    sh_ settings get global g_video__brightness > "$O/settings-brightness.txt"
    grep -q "write global g_video__brightness=$GB1 result=ok" "$O/hook-brightness.txt" || abort_stage3 "brightness write: $(grep 'write global' "$O/hook-brightness.txt" | tail -1 | sed 's/.*Prism: //')"
    image_hook mode 44 "TvConfig picture_mode $IMG_MODE0 -> $MODE1" --es tv g_video__picture_mode --ei value $MODE1
    grep -q "write tv g_video__picture_mode=$MODE1 result=ok" "$O/hook-mode.txt" || abort_stage3 "picture mode write: $(grep 'write tv' "$O/hook-mode.txt" | tail -1 | sed 's/.*Prism: //')"
    photo mode$MODE1
    image_hook undo 64 "undo (back to the start values)" --ez undo true
    sh_ settings get global g_video__brightness > "$O/settings-final.txt"
    photo after-undo
    grep -o "status image .*" "$O/hook-undo.txt" | tail -1 > "$O/status-after.txt"
    if grep -q "image undo done ok" "$O/hook-undo.txt" && [ "$(tr -d ' \n' < "$O/settings-final.txt")" = "$IMG_GB0" ] \
        && [ "$(image_status_field "$O/hook-undo.txt" tv.picture_mode)" = "$IMG_MODE0" ]; then RESTORE_OK=1
    else echo; echo "the undo did not verify: restoring"; image_restore; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }
    sh_ input keyevent KEYCODE_BACK > /dev/null     # leaves the screen; Back writes nothing (as VAVA's)
    wait_s 3 84 "Closing the screen"

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ "pidof $PKG; pidof $PKG:image" > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_image_table
    rc=$?
    stage3_image_manual
    return $rc
}

stage3_image_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
def last(t, pat):
    m = re.findall(pat, t)
    return m[-1].strip() if m else ""
def fields(line):
    return dict(x.split("=", 1) for x in line.split()[2:] if "=" in x)

gb0, mode0 = rd("start-brightness.txt").strip(), rd("start-picture_mode.txt").strip()
gb1, mode1 = (rd("written-values.txt").split() + ["?", "?"])[:2]
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
op = last(log, r"image screen opened (.*)")
row("PASS" if op.startswith("tvconfig=ok") else "FAIL", "image screen opened, TvConfig door open", op or "no line")
row("INFO", "tvconfig probe", last(log, r"tvconfig (?:open|closed)[^\n]*") or "no line")
hb = rd("hook-brightness.txt")
w = last(hb, r"write global (g_video__brightness=.*)")
st = rd("settings-brightness.txt").strip()
row("PASS" if w.startswith("g_video__brightness=%s result=ok" % gb1) and st == gb1 else "FAIL",
    "Settings.Global brightness %s -> %s, read back" % (gb0, gb1), "log: %s; settings get: %s" % (w or "no line", st))
hm = rd("hook-mode.txt")
w = last(hm, r"write tv (g_video__picture_mode=.*)")
sm = fields("status " + last(hm, r"status (image .*)"))
row("PASS" if w.startswith("g_video__picture_mode=%s result=ok" % mode1) and sm.get("tv.picture_mode") == mode1 else "FAIL",
    "TvConfig picture_mode %s -> %s, read back" % (mode0, mode1), "log: %s; status tv.picture_mode=%s" % (w or "no line", sm.get("tv.picture_mode")))
row("PASS" if "tvconfig set g_video__picture_mode=%s code=" % mode1 in log else "FAIL", "guard logged the TvConfig call",
    last(log, r"tvconfig set g_video__picture_mode=%s code=\S+" % re.escape(mode1)) or "no line")
hu = rd("hook-undo.txt")
ud = last(hu, r"image undo done (.*)")
fin = rd("settings-final.txt").strip()
sa = fields("status " + last(hu, r"status (image .*)"))
row("PASS" if ud.startswith("ok") and fin == gb0 and sa.get("tv.picture_mode") == mode0 else "FAIL",
    "undo back to the start values", "undo %s; brightness %s (start %s); picture_mode %s (start %s)" % (ud or "no line", fin, gb0, sa.get("tv.picture_mode"), mode0))
before = fields("status " + rd("status-before.txt").strip().replace("status ", "", 1))
after = fields("status " + rd("status-after.txt").strip().replace("status ", "", 1))
diff = ["%s %s->%s" % (k, before.get(k), after.get(k)) for k in sorted(set(before) | set(after)) if before.get(k) != after.get(k)]
row("PASS" if before and not diff else "FAIL", "whole status line equal before / after the undo",
    "; ".join(diff) or ("equal, %d values" % len(before)))
bad = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(r"write (tv|global) \S+ result=(refused|failed)|image undo done FAILED", l)]
row("PASS" if not bad else "FAIL", "no refused/failed write", "; ".join(bad[:5]) or "none")
row("INFO", "write-on-open lines (screens opened by the hook: none expected)",
    "%d" % len(re.findall(r"write (?:tv|global) \S+ result=\S+ read=\S+ \((?:open|advanced|memc)", log)))

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"write (?:tv|global) ")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the first write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)
row("INFO", "heat lock (last; image does not use it)", (re.findall(r"status heatLock=(\S+)", log) or ["none"])[-1])

# nothing disturbed
sb, sa_ = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa_ else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa_))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before_d = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before_d and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries (the MediaTek JNI library included)", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l or "JNI DETECTED ERROR" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR/CheckJNI abort of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", " ".join(rd("our-pid-after.txt").split()) or "not running")
photos = [n for n in ("before", "mode" + mode1, "after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye: before == after-undo)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 IMAGE %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_image_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); the start values were picture_mode $IMG_MODE0, settings g_video__brightness $IMG_GB0; files in $O:
 A. Side by side with VAVA's own screen: open VAVA's Settings > Image > Image Settings, pick each image mode,
    photo it (bash $CHROMA_REPO/tools/screen-photo.sh /path/vava-modeN.jpg), then the same mode on ours
      $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv g_video__picture_mode --ei value N
    and compare. Move one slider by one step on each screen: does the picture change on Android 13 (VAVA writes
    Settings.Global only; see the report's open question)? End with
      $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --ez undo true
 B. Write-on-open: open Advanced Settings and MEMC on our screen; logcat must show the same writes VAVA makes
    (clr_temp, MJC level), each 'result=ok', and the picture must not change. Back writes nothing.
 C. Reboot: after a mode change through ours, reboot; the mode must stay as it does with VAVA's app.
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 audio: the Audio menu read-only (status line, VAVA's g_audio__spdif open fix logged as skipped), then one
# safe write through .AudioModeHook: sound_style (a Settings value only; no HAL call, no Bluetooth, no network),
# read back, undo, and every saved audio value checked equal to the start. The EXIT trap puts sound_style back.
# ---------------------------------------------------------------------------------------------------------------
AUDIO_KEYS="sound_style sound_output_device sound_audio_video_sync hdmi_system_audio_control_enabled hdmi_arc_control_enabled"

audio_save() {
    local k
    : > "$O/audio-start.txt"
    for k in $AUDIO_KEYS; do echo "$k=$(sh_ settings get global $k | tr -d ' ')" >> "$O/audio-start.txt"; done
}

# audio_same: 0 when every saved value reads the same again (differences into $O/audio-diff.txt)
audio_same() {
    local k
    : > "$O/audio-now.txt"
    for k in $AUDIO_KEYS; do echo "$k=$(sh_ settings get global $k | tr -d ' ')" >> "$O/audio-now.txt"; done
    diff "$O/audio-start.txt" "$O/audio-now.txt" > "$O/audio-diff.txt"
}

audio_restore() {
    local i got
    RESTORE_OK=0
    [ -n "$audio_start_style" ] || { echo "NOT RESTORED: sound_style was never read. Current value: $(sh_ settings get global sound_style)"; return 1; }
    if [ "$audio_start_style" = null ]; then
        sh_ settings delete global sound_style > /dev/null
    else
        mark_log
        sh_ am start -n $PKG/.AudioModeHook --ei style "$audio_start_style" > /dev/null
        for ((i = 0; i < 15; i++)); do
            tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "write sound_style=$audio_start_style result=ok" && break
            perl -e 'select(undef, undef, undef, 1)'
        done
    fi
    got=$(sh_ settings get global sound_style | tr -d ' ')
    if [ "$got" = "$audio_start_style" ]; then
        RESTORE_OK=1
        echo "sound_style $audio_start_style restored and verified"
        return 0
    fi
    # fallback: the app's hook did not put it back (app gone, refused...): write the stored value directly
    if [ "$audio_start_style" != null ]; then
        echo "sound_style is '$got' after the app's restore; writing $audio_start_style with settings put"
        sh_ settings put global sound_style "$audio_start_style" > /dev/null
        got=$(sh_ settings get global sound_style | tr -d ' ')
        if [ "$got" = "$audio_start_style" ]; then
            RESTORE_OK=1
            echo "sound_style $audio_start_style restored (settings put fallback) and verified"
            return 0
        fi
    fi
    echo
    echo "!!! NOT RESTORED: settings sound_style is '$got', the start value was $audio_start_style (or adb is gone)."
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global sound_style $audio_start_style"
    return 1
}

stage3_audio() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-audio-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local fail=0 want got
    STAGE3_NAME=AUDIO; RESTORE_FN=audio_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; audio_start_style=
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    audio_save
    audio_start_style=$(sh_ settings get global sound_style | tr -d ' ')
    [ -n "$audio_start_style" ] || { line 100 "sound_style could not be read"; echo; exit 2; }

    line 4 "Clearing logcat, opening the Audio menu (read-only)"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG
    sh_ am start -W -n $PKG/.AudioHook > "$O/am-start-menu.txt"
    wait_log "audio screen opened" 15 8 "Waiting for the Audio menu" || abort_stage3 "the Audio menu did not open"
    tail -n +$((MARK + 1)) "$LOG" | grep -q "status audio style=" || abort_stage3 "no 'status audio' line"
    tail -n +$((MARK + 1)) "$LOG" | grep -q "audio open fix g_audio__spdif" || abort_stage3 "no open-fix line for g_audio__spdif"
    wait_s 6 14 "Reading the first temperatures"
    photo menu
    audio_same || abort_stage3 "opening the menu changed a value: $(tr '\n' ' ' < "$O/audio-diff.txt")"
    sh_ input keyevent KEYCODE_BACK > /dev/null
    wait_s 2 24 "Closing the menu"

    # one write: a style other than the start one (Movie 4, or Music 5 when Movie is in use)
    if [ "$audio_start_style" = 4 ]; then want=5; else want=4; fi
    line 30 "Audio Mode: sound_style -> $want"
    mark_log
    sh_ am start -n $PKG/.AudioModeHook --ei style $want > "$O/am-start-style.txt"
    wait_log "write sound_style=$want result=ok setting=$want" 15 34 "Waiting for the write" || abort_stage3 "no 'write sound_style=$want result=ok' line"
    got=$(sh_ settings get global sound_style | tr -d ' ')
    [ "$got" = "$want" ] || abort_stage3 "sound_style reads '$got' after the write (want $want)"
    wait_s 5 40 "Watching temperatures"
    photo style-$want

    line 56 "Undo"
    mark_log
    sh_ am start -n $PKG/.AudioModeHook --ez undo true > "$O/am-start-undo.txt"
    if [ "$audio_start_style" != null ]; then
        wait_log "write sound_style=$audio_start_style result=ok" 15 60 "Waiting for the undo" || abort_stage3 "no undo line"
    else
        wait_s 3 60 "Waiting for the undo"
    fi
    sh_ input keyevent KEYCODE_BACK > /dev/null
    wait_s 3 70 "Closing the bar"
    if [ "$audio_start_style" = null ]; then audio_restore || abort_stage3 "sound_style not restored"; fi
    audio_same && RESTORE_OK=1
    [ "$RESTORE_OK" = 1 ] || { echo; echo "values differ after the undo: $(tr '\n' ' ' < "$O/audio-diff.txt")"; audio_restore; STAGE3_DONE=1; exit 1; }
    check_temps || abort_stage3 "$TEMPERR"

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    {
        echo "PASS  Audio menu opened, status line: $(grep -o 'status audio .*' "$LOG" | head -1)"
        echo "INFO  $(grep -o 'audio open fix g_audio__spdif.*' "$LOG" | head -1)"
        echo "PASS  sound_style $audio_start_style -> $want (log + settings), undo back"
        echo "PASS  all saved audio values equal at the end ($AUDIO_KEYS)"
        echo "INFO  temperature lines: $(grep -c 'status temperatures=' "$LOG")"
        if grep -q "FATAL EXCEPTION" "$O/crash-buffer.txt" "$LOG"; then echo "FAIL  a crash is in the log"; fail=1; fi
    } | tee "$O/table.txt"
    [ "$fail" = 0 ] && echo "STAGE3 AUDIO PASS" || echo "STAGE3 AUDIO FAIL"
    return $fail
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 network: READ ONLY. adb runs over this projector's Wi-Fi and the remote is Bluetooth, so this stage never
# toggles Wi-Fi, connects, disconnects, forgets, or changes IP / proxy settings, and never presses OK: it only starts
# our read-only hook (.NetworkHook, which logs status lines and writes nothing), presses Back, and reads state.
# ---------------------------------------------------------------------------------------------------------------

# the network state that must be the same before and after (Wi-Fi on, the network in use, our IPv4 address)
network_state() {
    {
        echo "wifi_on=$(sh_ settings get global wifi_on)"
        sh_ cmd wifi status 2>/dev/null | grep -i -e 'wifi is' -e 'connected to' | sed 's/RSSI[^,]*,//; s/Link speed[^,]*,//; s/Tx Link[^,]*,//; s/Rx Link[^,]*,//; s/Frequency[^,]*,//'
        sh_ ip -4 -o addr show 2>/dev/null | awk '$2 != "lo" {print $2, $4}'
    } > "$1"
}

# the EXIT trap's restore step: nothing was written, so there is nothing to put back; only report the state
network_nothing_to_restore() {
    RESTORE_OK=1
    echo "stage3 network is read only: nothing to restore."
}

# network_screen NAME EXTRA WAITREGEX SECONDS PCT LABEL: open a screen through the read-only hook, wait for its line,
# screencap it (the UI is a normal app layer: adb screencap, not the camera)
network_screen() {
    mark_log
    sh_ am start -n $PKG/.NetworkHook $2 > "$O/am-start-$1.txt"
    note_pid
    wait_log "$3" "$4" "$5" "$6" || echo "no '$3' line within $4 s" > "$O/missing-$1.txt"
    wait_s 2 $(($5 + 4)) "$6: settling"
    timeout 30 $A exec-out screencap -p > "$O/$1.png" 2>/dev/null
}

stage3_network() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-network-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc
    STAGE3_NAME=NETWORK; RESTORE_FN=network_nothing_to_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    line 3 "Reading the network state before"
    network_state "$O/network-before.txt"

    line 6 "Clearing logcat, opening the network panel (read-only hook)"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT
    LASTCHG=$(date +%s); LASTN=0
    sh_ am force-stop $PKG     # a fresh panel: no screen left over from an earlier run
    network_screen panel "" "network hook status" 15 8 "Waiting for the network panel"
    wait_s 6 16 "Reading the first temperatures"
    network_screen wifi "--es screen wifi" "network wifi list networks=[1-9]" 40 24 "Waiting for the Wi-Fi list to show networks"
    wait_s 12 34 "Keeping the Wi-Fi screen open (list refreshes)"
    network_screen diagnosis "--es screen diagnosis" "network diagnosis result=" 25 50 "Waiting for the diagnosis result"
    network_screen wired "--es screen wired" "network ip screen opened" 15 64 "Opening the wired details"
    network_screen panel-again "" "network hook status" 15 74 "Back to the panel"
    sh_ input keyevent KEYCODE_BACK > /dev/null     # closes the panel (Back writes nothing)
    wait_s 3 84 "Closing the panel"

    line 88 "Reading the state after"
    network_state "$O/network-after.txt"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_network_table
    rc=$?
    stage3_network_manual
    return $rc
}

stage3_network_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
def ok_line(regex):
    m = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(regex, l)]
    return m

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
st = ok_line(r"network hook status")
row("PASS" if st else "FAIL", "panel opened through the read-only hook, status line", st[0][:160] if st else "no line")
lists = [int(n) for n in re.findall(r"network wifi list networks=(\d+)", log)]
row("PASS" if lists and max(lists) >= 1 else "FAIL", "Wi-Fi screen opened and the scan shows networks",
    "networks per refresh %s" % lists[:12] if lists else "no 'network wifi list' line")
d = ok_line(r"network diagnosis result=")
row("PASS" if d else "FAIL", "diagnosis screen ran", d[-1][:160] if d else "no result line")
w = ok_line(r"network ip screen opened, wired")
row("PASS" if w else "FAIL", "wired details opened (read only)", w[-1][:160] if w else "no line")
writes = ok_line(r"network write |write projection_mode|focus step")
row("PASS" if not writes else "FAIL", "nothing written (no 'network write' line)", "; ".join(writes[:5]) or "none")
nb, na = rd("network-before.txt").strip(), rd("network-after.txt").strip()
row("PASS" if nb and nb == na else "FAIL", "network state unchanged (Wi-Fi on, network in use, IPv4 address)",
    ("same: " + nb.replace("\n", " | ")[:200]) if nb == na else "before: %s / after: %s" % (nb.replace("\n", " | ")[:150], na.replace("\n", " | ")[:150]))

rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"network hook status")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the panel opening to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)

sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
eth = ok_line(r"network ethernet ")
if eth:
    row("INFO", "Ethernet manager calls (reflection)", "; ".join(eth[:3])[:200])
shots = [n for n in ("panel", "wifi", "diagnosis", "wired", "panel-again") if os.path.exists(os.path.join(O, n + ".png")) and os.path.getsize(os.path.join(O, n + ".png")) > 0]
row("INFO", "screencaps", ", ".join(shots) or "none")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w_ = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w_, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 NETWORK %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_network_manual() {
    cat <<MANUAL

Manual steps still to do (not automated; screencaps are in $O). Look only, change nothing: adb runs over Wi-Fi.
 A. Compare each screencap with VAVA's own screen (Settings > Network on the Android 9 image, or its photos):
    panel.png, wifi.png, diagnosis.png, wired.png: layout, sizes, colours, texts.
 B. On the remote, in our Wi-Fi screen: move the focus over the list (no OK), check the focus look, Back.
 C. Writing paths (switch, connect, password, forget, static IP) are NOT tested here. Test them only on a
    projector reached over Ethernet or USB adb, one write at a time, and put the old setting back after each.
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 bluetooth: READ-ONLY. The projector's remote ("VAVA Remote") is Bluetooth: this stage never turns
# Bluetooth off, never unpairs, never changes the mode, never scans, never presses OK. It opens our three Bluetooth
# screens through their read-only hooks (.BluetoothHook, .BluetoothModeHook, .BluetoothDevicesHook: they only log a
# "bluetooth status" line), takes a screencap of each, closes each with Back, and checks that nothing changed:
# adapter state, tvMode and the bonded devices equal before and after, no write line of ours in the log
# (enable/disable/setTvMode/createBond/removeBond/cancelBondProcess/connect/disconnect/startDiscovery).
# Temperatures: VAVA's MonitorService "temperature info: AT+Temperature#" lines (our Bluetooth screens do not start
# the SMC listener): at least 3 and no gap over 12 s from the first screen to the end, no sensor up by more than 3 C.
# The EXIT trap closes our screens (Back, then force-stop of our app only) and compares the Bluetooth state with the
# start; if it differs it prints a loud NOT RESTORED with the manual commands. It never touches the adb (Wi-Fi)
# connection.
# ---------------------------------------------------------------------------------------------------------------
BT_WRITES='Prism *: bluetooth \(enable()\|disable()\|switch: \|mode: setTvMode\|createBond\|removeBond\|cancelBondProcess\|connect()\|disconnect()\|startDiscovery\|setPin\|setPasskey\|setPairingConfirmation\|setRemoteOutOfBandData\|pair \)'

stage3_bluetooth() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-bluetooth-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc s
    STAGE3_NAME=BLUETOOTH; RESTORE_FN=bt_restore_check
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; BT_CLOSED=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    bt_state before

    line 4 "Clearing logcat, opening the Bluetooth menu (read-only hook)"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: our screens are closed and the state compared
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # fresh screens, nothing left over from an earlier run
    bt_screen BluetoothHook "open" "bluetooth open: state=" 8 menu
    bt_screen BluetoothModeHook "mode" "bluetooth mode open: tvMode=" 34 mode
    bt_screen BluetoothDevicesHook "devices" "bluetooth devices open" 60 devices
    bt_wait_s 6 84 "Letting the temperatures come in"
    BT_CLOSED=1                # every screen was closed with Back: nothing to close in the check

    line 88 "Reading the state after"
    bt_state after
    bt_restore_check >/dev/null 2>&1 && RESTORE_OK=1
    [ "$RESTORE_OK" = 1 ] || { echo; bt_restore_check; STAGE3_DONE=1; exit 1; }
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_bluetooth_table
    rc=$?
    return $rc
}

# bt_state NAME: the Bluetooth state, read only: settings bluetooth_on, the manager's enabled/state lines, the bonded
# devices of `dumpsys bluetooth_manager` (addresses masked like our log does)
bt_state() {
    sh_ settings get global bluetooth_on > "$O/bluetooth_on-$1.txt"
    sh_ dumpsys bluetooth_manager > "$O/dumpsys-bt-$1.raw"
    python3 - "$O/dumpsys-bt-$1.raw" > "$O/bt-state-$1.txt" <<'PY'
import re, sys
t = open(sys.argv[1], errors="replace").read()
out = []
for k in ("enabled", "state", "TvMode", "tvMode"):
    m = re.search(r"^\s*%s:\s*(\S+)" % k, t, re.M)
    if m: out.append("%s=%s" % (k, m.group(1)))
b = re.search(r"Bonded devices:\n((?:\s+[0-9A-F:]{17}.*\n)*)", t)
devs = sorted(re.sub(r"([0-9A-F]{2}:){4}", "XX:XX:XX:XX:", l.strip()) for l in (b.group(1).splitlines() if b else []))
out.append("bonded=%d" % len(devs))
out += ["  " + d for d in devs]
print("\n".join(out))
PY
    rm -f "$O/dumpsys-bt-$1.raw"
}

# bt_screen HOOK TAG OPENLINE PCT NAME: open one screen through its read-only hook, wait for its open line and its
# status line, screencap, Back
bt_screen() {
    line $4 "Opening $1 (read-only)"
    mark_log
    sh_ am start -W -n $PKG/.$1 > "$O/am-start-$5.txt"
    note_pid
    bt_wait_log "$3" 15 $(($4 + 2)) "Waiting for the $5 screen" || abort_stage3 "the $5 screen did not open"
    bt_wait_log "bluetooth status ($2): " 10 $(($4 + 4)) "Waiting for the $5 status line" || abort_stage3 "no status line from the $5 screen"
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism *: bluetooth' > "$O/lines-$5.txt"
    bt_wait_s 3 $(($4 + 8)) "$5 screen: settling"
    timeout 30 $A exec-out screencap -p > "$O/$5.png" 2>/dev/null
    photo "$5"
    sh_ input keyevent KEYCODE_BACK > /dev/null      # Back writes nothing on VAVA's screens nor ours
    bt_wait_s 2 $(($4 + 14)) "$5 screen: closed with Back"
}

# temperatures from VAVA's MonitorService lines (passive, every 5 s); same rules as check_temps
bt_check_temps() {
    local n now r prc
    n=$(grep -c 'temperature info: AT+Temperature' "$LOG")
    now=$(date +%s)
    if [ "$n" != "$LASTN" ]; then LASTN=$n; LASTCHG=$now; fi
    TEMPERR=
    if [ $((now - LASTCHG)) -gt $NO_TEMP_S ]; then
        TEMPERR="no new MonitorService temperature line for $((now - LASTCHG)) s"
        return 1
    fi
    r=$(python3 - "$LOG" "$MAX_RISE" <<'PY'
import re, sys
try:
    rows = re.findall(r"temperature info: AT\+Temperature#(\S+)", open(sys.argv[1], errors="replace").read())
    limit = int(sys.argv[2])
    def nums(r):
        return [int(x) for x in re.findall(r"-?\d+", r)]
    if len(rows) > 1:
        base = nums(rows[0])
        for r in rows[1:]:
            for i, v in enumerate(nums(r)):
                if i < len(base) and v - base[i] > limit:
                    print("sensor %d rose from %d to %d (more than %d)" % (i, base[i], v, limit)); sys.exit()
    print("OK")
except Exception as e:
    print("check error: %r" % (e,))
    sys.exit(3)
PY
)
    prc=$?
    [ "$prc" = 0 ] && [ "$r" = OK ] && return 0
    TEMPERR="temperature check: ${r:-no result} (exit $prc)"
    return 1
}

bt_wait_s() {
    local i
    for ((i = 0; i < $1; i++)); do
        line $(($2 + i * 4 / $1)) "$3 ($((i + 1))/$1 s)"
        perl -e 'select(undef, undef, undef, 1)'
        bt_check_temps || abort_stage3 "$TEMPERR"
    done
}

bt_wait_log() {
    local i
    for ((i = 0; i < $2; i++)); do
        if tail -n +$((MARK + 1)) "$LOG" | grep -q -F -e "$1"; then return 0; fi
        line $3 "$4 ($((i + 1))/$2 s)"
        perl -e 'select(undef, undef, undef, 1)'
        bt_check_temps || abort_stage3 "$TEMPERR"
    done
    tail -n +$((MARK + 1)) "$LOG" | grep -q -F -e "$1"
}

# EXIT-trap check (nothing to undo: the stage writes nothing). Closes our screens (Back, then force-stop of our own
# app; neither touches Bluetooth), reads the state again and compares it with the start. On a difference, or when it
# cannot read it: a loud NOT RESTORED with the manual commands.
bt_restore_check() {
    RESTORE_OK=0
    [ -n "$lpid" ] && [ "$BT_CLOSED" != 1 ] && { sh_ input keyevent KEYCODE_BACK > /dev/null; sh_ am force-stop $PKG; }
    [ -s "$O/bt-state-before.txt" ] || { echo "!!! NOT RESTORED: the Bluetooth state was never read before the run; check it by hand:"; bt_manual; return 1; }
    bt_state after
    if [ -s "$O/bt-state-after.txt" ] && diff -q "$O/bt-state-before.txt" "$O/bt-state-after.txt" >/dev/null \
        && diff -q "$O/bluetooth_on-before.txt" "$O/bluetooth_on-after.txt" >/dev/null \
        && ! grep -q -e "$BT_WRITES" "$LOG" 2>/dev/null; then
        RESTORE_OK=1
        echo "Bluetooth state unchanged (verified: $(head -3 "$O/bt-state-after.txt" | tr '\n' ' '))"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: the Bluetooth state differs from the start, or a write line of ours is in the log."
    echo "!!! before: $(tr '\n' ' ' < "$O/bt-state-before.txt")"
    echo "!!! after:  $(tr '\n' ' ' < "$O/bt-state-after.txt" 2>/dev/null)"
    grep -e "$BT_WRITES" "$LOG" 2>/dev/null | head -5 | sed 's/^/!!! write: /'
    bt_manual
    return 1
}

bt_manual() {
    echo "!!! Bluetooth back on:   $ADB -s $CHROMA_SERIAL shell cmd bluetooth_manager enable"
    echo "!!! Mode back to speaker: open Settings > Bluetooth > Bluetooth Connection Mode, choose Speaker/earphone"
    echo "!!! Remote unpaired: hold the remote's pairing keys near the projector (com.mediatek.autopair pairs it again;"
    echo "!!! see docs remote-pairing-notes.md; can take several tries on Android 13)"
}

stage3_bluetooth_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))

status = re.findall(r"Prism\s*: bluetooth status \((\w+)\): (.*)", log)
for name in ("open", "mode", "devices"):
    got = [s for n, s in status if n == name]
    row("PASS" if got else "FAIL", "%s screen opened, status read" % name, got[0][:160] if got else "no status line")
def strip(s):
    return re.sub(r"^\S+\s*", "", s)
same = len(set(s for _, s in status)) <= 1 and status
row("PASS" if same else "FAIL", "state equal on all screens", "%d status lines, %s" % (len(status), "same" if same else "differ"))
m = re.search(r"bonded=(\d+)", status[0][1]) if status else None
row("INFO", "bonded devices", (m.group(1) if m else "?") + ((" : " + " ".join(re.findall(r"\[[^\]]*\]", status[0][1]))) if status else ""))
mo = re.search(r"tvMode=(\S+)", status[0][1]) if status else None
row("INFO", "tvMode (MediaTek; stub 0 on our 13)", mo.group(1) if mo else "?")
before, after = rd("bt-state-before.txt"), rd("bt-state-after.txt")
row("PASS" if before and before == after else "FAIL", "dumpsys bluetooth_manager unchanged", before.splitlines()[0] if before else "not read")
row("PASS" if rd("bluetooth_on-before.txt") == rd("bluetooth_on-after.txt") else "FAIL", "settings bluetooth_on unchanged",
    rd("bluetooth_on-after.txt").strip())
writes = [l for l in log.splitlines() if re.search(r"Prism\s*: bluetooth (enable\(\)|disable\(\)|switch: |mode: setTvMode|createBond|removeBond|cancelBondProcess|connect\(\)|disconnect\(\)|startDiscovery|setPin|setPasskey|setPairingConfirmation|setRemoteOutOfBandData|pair )", l)]
row("PASS" if not writes else "FAIL", "no Bluetooth write of ours", "; ".join(re.split(r"Prism\s*: ", w)[-1] for w in writes[:3]) or "none")
opens = re.findall(r"Prism\s*: (bluetooth (?:mode |devices )?open[^\n]*nothing written on open)", log)
row("PASS" if len(opens) >= 3 else "FAIL", "each screen logged 'nothing written on open'", "%d of 3" % len(opens))
# temperatures (VAVA MonitorService), from the first screen to the end
ts = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d)\.\d+")
def t(l):
    m = ts.match(l)
    return m and m.group(1)
import datetime
def secs(s):
    return datetime.datetime.strptime("2000-" + s, "%Y-%m-%d %H:%M:%S")
lines = log.splitlines()
first = next((secs(t(l)) for l in lines if t(l) and re.search(r"Prism\s*: bluetooth", l)), None)
last = next((secs(t(l)) for l in reversed(lines) if t(l)), None)
reads = sorted(secs(t(l)) for l in lines if t(l) and "temperature info: AT+Temperature" in l)
reads = [r for r in reads if first and r >= first]
gaps = [(b - a).total_seconds() for a, b in zip([first] + reads, reads + [last])] if first and last else [999]
row("PASS" if len(reads) >= 3 and max(gaps) <= 12 else "FAIL", "temperatures kept arriving (MonitorService)",
    "%d readings, largest gap %.0f s" % (len(reads), max(gaps)))
vals = [[int(x) for x in re.findall(r"-?\d+", r)] for r in re.findall(r"temperature info: AT\+Temperature#(\S+)", log)]
rise = max([v - vals[0][i] for r in vals[1:] for i, v in enumerate(r) if i < len(vals[0])] or [0])
row("PASS" if rise <= 3 else "FAIL", "no sensor up by more than 3 C", "max rise %d" % rise)
crash = rd("crash-buffer.txt")
row("PASS" if "org.prism.projector" not in crash else "FAIL", "no crash of our app", "crash buffer clean" if "org.prism.projector" not in crash else "see crash-buffer.txt")
fatal = [l for l in lines if "FATAL EXCEPTION" in l or ("AndroidRuntime" in l and "org.prism.projector" in l)]
row("PASS" if not fatal else "FAIL", "no AndroidRuntime error", fatal[0][:120] if fatal else "none")
caps = [n for n in ("menu", "mode", "devices") if os.path.getsize(os.path.join(O, n + ".png")) > 1000] if all(os.path.exists(os.path.join(O, n + ".png")) for n in ("menu", "mode", "devices")) else []
row("INFO", "screencaps (compare with VAVA's screens)", ", ".join(caps) or "none")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))
w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 BLUETOOTH %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 personalization: Key Tone, Screensaver picture and Timed Screensaver through our hooks, each undone.
# Plain Android Settings only (no hardware write, no network, no Bluetooth). Every value is read back with
# `settings get` and the whole saved set is compared after the undo; the EXIT trap puts the saved values back
# (settings put / delete over adb, so it works even if our app is gone) and prints a loud NOT RESTORED otherwise.
# ---------------------------------------------------------------------------------------------------------------
PERS_WAIT_S=15
# "NAMESPACE KEY" of every value this menu can change
# The status page also shows the home choice (read only: this stage never switches the home screen).
PERS_KEYS=("system sound_effects_enabled" "global gf_screen_saver" "global customer_screen_saver_timer"
           "system screen_off_timeout" "secure screensaver_enabled" "secure screensaver_components")

# pers_get NS KEY: the value as `settings get` prints it ("null" when unset)
pers_get() { sh_ settings get "$1" "$2" | tr -d '\r' | head -1; }

# pers_snapshot FILE: every value, one "NS KEY VALUE" line each
pers_snapshot() {
    local k
    : > "$1"
    for k in "${PERS_KEYS[@]}"; do echo "$k $(pers_get $k)" >> "$1"; done
}

# pers_effective FILE: the snapshot with unset values replaced by VAVA's defaults, so an explicit default (what an undo
# writes when the key was unset) compares equal to an unset key: sound_effects_enabled 1, screen_off_timeout 1800000,
# customer_screen_saver_timer 0
pers_effective() {
    awk '$3=="null" && $2=="sound_effects_enabled"{$3=1} $3=="null" && $2=="screen_off_timeout"{$3=1800000} $3=="null" && $2=="customer_screen_saver_timer"{$3=0} {print}' "$1"
}

# pers_restore: put every saved value back (only where it differs now) and compare; RESTORE_OK=1 only when all agree
pers_restore() {
    local ns key want now bad= cmds=
    RESTORE_OK=0
    [ -s "$O/saved.txt" ] || { echo "nothing was saved yet, nothing was changed"; RESTORE_OK=1; return 0; }
    while read -r ns key want; do
        now=$(pers_get $ns $key)
        [ "$now" = "$want" ] && continue
        if [ "$want" = null ]; then sh_ settings delete $ns $key > /dev/null
        else sh_ settings put $ns $key "'$want'" > /dev/null; fi
        now=$(pers_get $ns $key)
        if [ "$now" != "$want" ]; then
            bad="$bad $ns/$key is '$now', saved '$want';"
            if [ "$want" = null ]; then cmds="$cmds
!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete $ns $key"
            else cmds="$cmds
!!! Run: $ADB -s $CHROMA_SERIAL shell settings put $ns $key '$want'"; fi
        fi
    done < "$O/saved.txt"
    if [ -z "$bad" ]; then RESTORE_OK=1; echo "Saved values restored and verified"; return 0; fi
    echo
    echo "!!! NOT RESTORED:$bad"
    echo "$cmds"
    return 1
}

# pers_hook NAME EXTRAS... : starts the alias NAME (e.g. KeyToneHook) with extras; waits for its end line
# (pers_end_re set by the caller), results into $O/hook-<tag>.txt
pers_hook() {
    local alias=$1 tag=$2 regex=$3; shift 3
    mark_log
    sh_ am start -n $PKG/.$alias "$@" > /dev/null
    wait_log "$regex" $PERS_WAIT_S $PERS_PCT "$tag: waiting for the hook" \
        || { tail -n +$((MARK + 1)) "$LOG" | grep -e 'hook\|write ' > "$O/hook-$tag.txt"; abort_stage3 "$tag: no hook end line within $PERS_WAIT_S s"; }
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'hook\|write \|personalization status' > "$O/hook-$tag.txt"
    note_pid
    wait_s 2 $((PERS_PCT + 2)) "$tag: letting it settle"
    check_temps || abort_stage3 "$TEMPERR"
}

stage3_personalization() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-personalization-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc tone_new idx_new
    STAGE3_NAME=PERSONALIZATION; RESTORE_FN=pers_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    sh_ cmd package resolve-activity --brief -a com.zeasn.avscore.action.AVS_SETTING > "$O/alexa-resolve.txt"
    pers_snapshot "$O/saved.txt"                       # BEFORE anything is started or written
    local nsaved; nsaved=$(wc -l < "$O/saved.txt" | tr -d ' ')
    [ "$nsaved" = "${#PERS_KEYS[@]}" ] || { line 100 "could not read the saved values"; echo; exit 2; }

    line 4 "Clearing logcat, starting the status page (it registers for the temperatures)"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the saved values are put back and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG
    sh_ am start -W -n $PKG/.StatusActivity > "$O/am-start.txt"
    note_pid
    wait_s 8 6 "Reading the first temperatures"
    wait_log "status temperatures=" 20 12 "Waiting for a temperature line" || abort_stage3 "no temperature line from the status page"

    line 14 "Photo before"
    photo before

    # --- Key Tone: the other value, then undo ---
    local saved_tone; saved_tone=$(awk '$2=="sound_effects_enabled"{print $3}' "$O/saved.txt")
    [ "$saved_tone" = null ] || [ "$saved_tone" = 0 ] || saved_tone=1
    [ "$saved_tone" = null ] && saved_tone=1           # unset counts as on, as VAVA reads it
    tone_new=$((1 - saved_tone))
    PERS_PCT=18
    pers_hook KeyToneHook keytone-set "keytone hook value=$tone_new result=" --ei keytone $tone_new
    echo "$(pers_get system sound_effects_enabled)" > "$O/readback-keytone.txt"
    PERS_PCT=30
    pers_hook KeyToneHook keytone-undo "keytone hook undo result=" --ez undo true
    echo "$(pers_get system sound_effects_enabled)" > "$O/readback-keytone-undo.txt"

    # --- Screensaver picture: the default picture's value, then undo ---
    PERS_PCT=42
    pers_hook ScreensaverHook saver-set "screensaver hook position=0 .*result=" --ei position 0
    echo "$(pers_get global gf_screen_saver)" > "$O/readback-saver.txt"
    PERS_PCT=54
    pers_hook ScreensaverHook saver-undo "screensaver hook undo result=" --ez undo true
    echo "$(pers_get global gf_screen_saver)" > "$O/readback-saver-undo.txt"

    # --- Timed Screensaver: 10 minutes (or 5 when that is the start), then undo ---
    local saved_idx; saved_idx=$(awk '$2=="customer_screen_saver_timer"{print $3}' "$O/saved.txt")
    idx_new=4; [ "$saved_idx" = 4 ] && idx_new=3
    PERS_PCT=66
    pers_hook TimedHook timed-set "timed hook index=$idx_new result=" --ei index $idx_new
    { pers_get global customer_screen_saver_timer; pers_get system screen_off_timeout; pers_get secure screensaver_enabled; } > "$O/readback-timed.txt"
    PERS_PCT=78
    pers_hook TimedHook timed-undo "timed hook undo result=" --ez undo true
    pers_snapshot "$O/after-undo.txt"

    sh_ input keyevent KEYCODE_BACK > /dev/null
    wait_s 3 88 "Closing the screens"
    # the end is verified like an abort: every saved value must be back (else it is put back and checked)
    if [ "$(pers_effective "$O/saved.txt")" = "$(pers_effective "$O/after-undo.txt")" ]; then RESTORE_OK=1
    else echo; echo "the saved values are not all back after the undo: restoring"; pers_restore; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }
    echo "$tone_new $idx_new" > "$O/steps.txt"

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    photo after-undo
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_personalization_table
    rc=$?
    stage3_personalization_manual
    return $rc
}

stage3_personalization_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
def lines(n):
    return [l.strip() for l in rd(n).splitlines() if l.strip()]

saved = {}
for l in rd("saved.txt").splitlines():
    p = l.split(None, 2)
    if len(p) == 3:
        saved[p[1]] = p[2]
after = {}
for l in rd("after-undo.txt").splitlines():
    p = l.split(None, 2)
    if len(p) == 3:
        after[p[1]] = p[2]
tone_new, idx_new = (rd("steps.txt").split() + ["?", "?"])[:2]
TIME = {"0": "2147483647", "1": "60000", "2": "120000", "3": "300000", "4": "600000"}

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
for key in ("screen opened", ):
    pass
row("PASS" if "personalization screen opened, no writes on open" in log else "FAIL", "Personalization screen opened, no write on open",
    "yes" if "personalization screen opened, no writes on open" in log else "no line")
row("PASS" if "screensaver screen opened," in log and "timed screensaver screen opened," in log else "FAIL",
    "Screensaver and Timed Screensaver screens opened (no write on open)", "yes" if "screensaver screen opened," in log else "no line")

def ok_line(text, name, expect_write):
    t = rd("hook-%s.txt" % name)
    good = text in t and ("result=failed" not in t)
    w = re.findall(r"write (\S+) result=(\w+)", t)
    row("PASS" if good and (not expect_write or any(x[0] == expect_write and x[1] == "ok" for x in w)) else "FAIL", name,
        "; ".join("write %s %s" % x for x in w) or "no write line")

# Key Tone
ok_line("keytone hook value=%s result=ok" % tone_new, "keytone-set", "sound_effects_enabled=%s" % tone_new)
rb = lines("readback-keytone.txt")
row("PASS" if rb == [tone_new] else "FAIL", "Key Tone read back (settings get system)", "got %s, expected %s" % (rb, tone_new))
ok_line("keytone hook undo result=ok", "keytone-undo", None)
sv = saved.get("sound_effects_enabled", "null")
sv_eff = "1" if sv == "null" else sv
rb = lines("readback-keytone-undo.txt")
row("PASS" if rb == [sv_eff] else "FAIL", "Key Tone undo read back = saved", "got %s, saved %s (unset counts as 1)" % (rb, sv))
# Screensaver picture
ok_line("screensaver hook position=0", "saver-set", "gf_screen_saver=null,null,null")
rb = lines("readback-saver.txt")
row("PASS" if rb == ["null,null,null"] else "FAIL", "Screensaver read back (settings get global)", "got %s" % rb)
ok_line("screensaver hook undo result=ok", "saver-undo", None)
rb = lines("readback-saver-undo.txt")
row("PASS" if rb == [saved.get("gf_screen_saver", "?")] else "FAIL", "Screensaver undo read back = saved", "got %s, saved %s" % (rb, saved.get("gf_screen_saver")))
# Timed Screensaver
ok_line("timed hook index=%s result=ok" % idx_new, "timed-set", "customer_screen_saver_timer=%s" % idx_new)
rb = lines("readback-timed.txt")
want = [idx_new, TIME.get(idx_new, "?")]
row("PASS" if rb[:2] == want else "FAIL", "Timed Screensaver read back (index, screen_off_timeout)", "got %s, expected %s" % (rb[:2], want))
# VAVA turns the screensaver on only inside its loop over the installed dreams: with none installed nothing is enabled
row("INFO", "screensaver_enabled after the timed choice", "%s (1 expected when a dream service is installed)" % (rb[2] if len(rb) > 2 else "?"))
ok_line("timed hook undo result=ok", "timed-undo", None)
# everything back
DEFAULTS = {"sound_effects_enabled": "1", "screen_off_timeout": "1800000", "customer_screen_saver_timer": "0"}
def eff(d, k):
    v = d.get(k)
    return DEFAULTS.get(k) if v == "null" and k in DEFAULTS else v
diff = ["%s: saved '%s', now '%s'" % (k, v, after.get(k)) for k, v in saved.items() if eff(after, k) != eff(saved, k)]
row("PASS" if not diff and len(saved) == len(after) == 6 else "FAIL", "all 6 values back to the saved ones after the undos (an unset key equals VAVA's default)", "; ".join(diff) or "equal")
unexpected = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(r"result=failed|refused", l) and "Prism" in l]
row("PASS" if not unexpected else "FAIL", "no failed or refused write", "; ".join(unexpected[:5]) or "none")
alx = rd("alexa-resolve.txt").strip().replace("\n", " ")
row("INFO", "amazon alexa row (shown only when this resolves)", ("%s; status line: %s" % (alx[:80], (re.findall(r"personalization status [^\n]*alexa=(\w+)", log) or ["?"])[-1])))

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"write \S+=\S* result=")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the first write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
photos = [n for n in ("before", "after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 PERSONALIZATION %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_personalization_manual() {
    cat <<MANUAL

Manual steps still to do (not automated); logs and photos are in $O:
 A. Side by side with VAVA's Settings > Personalization (VAVA's apps stay installed): change Key Tone, the Screensaver
    picture and the Timed Screensaver in ours, open VAVA's screen and see the same state; then the reverse.
 B. amazon alexa: OK on the row in ours and in VAVA's must start the same app screen (only when the app is installed;
    ours hides the row when no activity answers com.zeasn.avscore.action.AVS_SETTING, VAVA toasts "App not installed").
 C. Screensaver pictures: put two or three images in /sdcard/ScreenSaver, open the screen, move the focus, press Menu
    for the full-screen preview, press OK on one, and check \`settings get global gf_screen_saver\` is its name without
    the extension. Then OK on the first (default) picture: the value is null,null,null.
 D. Reboot: the values must survive exactly as with VAVA's app.
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 general: one safe General value (the default boot channel, a Settings.Global value read only at the next
# boot) set through our hook and undone; nothing else of the General menu is written
# ---------------------------------------------------------------------------------------------------------------
GENERAL_KEY=general_default_boot_channel

stage3_general() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-general-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local rc got
    STAGE3_NAME=GENERAL; RESTORE_FN=general_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; general_saved=
    trap 'echo; echo "interrupted"; exit 130' INT TERM

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    # every value the General menu shows, saved before anything (only the boot channel is written)
    for k in $GENERAL_KEY general_auto_change_signal general_eye_protection general_standby_effects \
             general_timing_on_standby general_time_format general_language; do
        echo "$k=$(sh_ settings get global $k)"
    done > "$O/saved-global.txt"
    echo "time_12_24=$(sh_ settings get system time_12_24)" >> "$O/saved-global.txt"
    echo "persist.sys.timezone=$(sh_ getprop persist.sys.timezone)" >> "$O/saved-global.txt"
    general_saved=$(sed -n "s/^$GENERAL_KEY=//p" "$O/saved-global.txt")
    [ -n "$general_saved" ] || { line 100 "could not read $GENERAL_KEY"; echo; exit 2; }
    echo "$general_saved" > "$O/saved.txt"
    if [ "$general_saved" = 0 ]; then general_target=1; else general_target=0; fi
    echo "$general_target" > "$O/target.txt"

    line 4 "Clearing logcat, starting the General screen"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    trap stage3_exit EXIT      # from here, whatever ends the run: the saved value is put back and checked
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh GeneralActivity: no hook undo left over from an earlier run
    sh_ am start -W -n $PKG/.GeneralHook > "$O/am-start.txt"
    note_pid
    wait_log "general screen opened" 15 6 "Waiting for the General screen" || abort_stage3 "the General screen did not open"
    wait_s 6 8 "Reading the first temperatures"
    line 14 "Photo before"
    photo before

    line 20 "Setting $GENERAL_KEY=$general_target through our hook"
    mark_log
    sh_ am start -n $PKG/.GeneralHook --es set boot_channel --ei value "$general_target" > /dev/null
    wait_log "general write $GENERAL_KEY=$general_target result=" 15 22 "Waiting for the write line" \
        || abort_stage3 "no write line for $GENERAL_KEY=$general_target"
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'general write' > "$O/write-set.txt"
    note_pid
    got=$(sh_ settings get global $GENERAL_KEY | tr -d ' ')
    echo "$got" > "$O/settings-set.txt"
    grep -q "general write $GENERAL_KEY=$general_target result=ok" "$O/write-set.txt" \
        || abort_stage3 "write not ok: $(tail -1 "$O/write-set.txt" | sed 's/.*Prism: //')"
    [ "$got" = "$general_target" ] || abort_stage3 "settings says '$got' after the write of $general_target"
    wait_s 8 30 "Holding the new value"
    photo set

    line 50 "Undo through our hook"
    mark_log
    sh_ am start -n $PKG/.GeneralHook --ez undo true > /dev/null
    wait_log "general hook undo $GENERAL_KEY result=" 15 52 "Waiting for the undo line" \
        || abort_stage3 "no undo line"
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'general hook undo' > "$O/undo.txt"
    got=$(sh_ settings get global $GENERAL_KEY | tr -d ' ')
    echo "$got" > "$O/settings-final.txt"
    if grep -q "general hook undo $GENERAL_KEY result=ok" "$O/undo.txt" && [ "$got" = "$general_saved" ]; then RESTORE_OK=1
    else echo; echo "undo did not give back '$general_saved' (settings '$got'): restoring"; general_restore; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }
    wait_s 8 60 "Holding the saved value"
    photo after-undo
    sh_ input keyevent KEYCODE_BACK > /dev/null     # closes the General list; Back writes nothing (as VAVA's)
    wait_s 3 80 "Closing the screen"

    line 90 "Reading the state after"
    for k in $(sed 's/=.*//' "$O/saved-global.txt"); do
        case $k in
            time_12_24) echo "$k=$(sh_ settings get system $k)" ;;
            persist.sys.timezone) echo "$k=$(sh_ getprop $k)" ;;
            *) echo "$k=$(sh_ settings get global $k)" ;;
        esac
    done > "$O/after-global.txt"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_general_table
    rc=$?
    stage3_general_manual
    return $rc
}

# general_restore: puts the saved boot channel back (our hook's undo first, then settings directly) and compares.
# RESTORE_OK=1 only when settings then equals the saved value; otherwise a loud NOT RESTORED with the command to run.
general_restore() {
    local got i
    RESTORE_OK=0
    [ -n "$general_saved" ] || { echo "Nothing written yet ($GENERAL_KEY was never read): nothing to restore"; RESTORE_OK=1; return 0; }
    got=$(sh_ settings get global $GENERAL_KEY | tr -d ' ')
    if [ "$got" != "$general_saved" ]; then
        mark_log
        sh_ am start -n $PKG/.GeneralHook --ez undo true > /dev/null
        for ((i = 0; i < 10; i++)); do
            tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -q -e "general hook undo" && break
            perl -e 'select(undef, undef, undef, 1)'
        done
        got=$(sh_ settings get global $GENERAL_KEY | tr -d ' ')
    fi
    if [ "$got" != "$general_saved" ]; then
        if [ "$general_saved" = null ]; then sh_ settings delete global $GENERAL_KEY > /dev/null
        else sh_ settings put global $GENERAL_KEY "$general_saved" > /dev/null; fi
        got=$(sh_ settings get global $GENERAL_KEY | tr -d ' ')
    fi
    if [ "$got" = "$general_saved" ]; then
        RESTORE_OK=1
        echo "$GENERAL_KEY restored and verified (settings $got)"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: settings $GENERAL_KEY is '$got', the saved value was '$general_saved' (adb may be gone)."
    if [ "$general_saved" = null ]; then
        echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global $GENERAL_KEY"
    else
        echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global $GENERAL_KEY $general_saved"
    fi
    return 1
}

stage3_general_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
KEY = "general_default_boot_channel"
saved, target = rd("saved.txt").strip(), rd("target.txt").strip()

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
opened = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if "general screen opened" in l]
row("PASS" if opened and "read only, nothing written" in opened[0] else "FAIL", "General screen opened, read only",
    opened[0][:200] if opened else "no line")
w = rd("write-set.txt")
st = rd("settings-set.txt").strip()
ok = ("general write %s=%s result=ok" % (KEY, target)) in w and st == target
row("PASS" if ok else "FAIL", "%s set to %s through the hook, read back" % (KEY, target),
    "log: %s; settings get: %s" % (w.strip().split("Prism: ")[-1] or "no line", st))
u = rd("undo.txt")
final = rd("settings-final.txt").strip()
row("PASS" if ("general hook undo %s result=ok" % KEY) in u and final == saved else "FAIL",
    "undo back to the saved value", "saved %s, settings now %s; log: %s" % (saved, final, u.strip().split("Prism: ")[-1] or "no line"))
writes = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if re.search(r"Prism: general write ", l)]
others = [x for x in writes if not x.startswith("general write %s=" % KEY)]
row("PASS" if len(writes) == 1 and not others else "FAIL", "exactly one write, of the boot channel only",
    "; ".join(writes[:5]) or "none")
bad = [l.split("Prism: ", 1)[-1] for l in log.splitlines() if "Prism: general" in l and re.search(r"result=(refused|failed)", l)]
row("PASS" if not bad else "FAIL", "no refused/failed write", "; ".join(bad[:5]) or "none")
sv, af = rd("saved-global.txt").split(), rd("after-global.txt").split()
diff = sorted(set(sv) ^ set(af))
row("PASS" if sv and sv == af else "FAIL", "every General value equal before and after", "; ".join(diff) or "%d values equal" % len(sv))

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"general write ")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
row("PASS" if rd("our-pid-after.txt").strip() else "FAIL", "our app still running", rd("our-pid-after.txt").strip() or "not running")
photos = [n for n in ("before", "set", "after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (the boot channel changes nothing on screen)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 GENERAL %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_general_manual() {
    cat <<MANUAL

Manual steps still to do (not automated; saved values in $O/saved-global.txt). Note each value before, put it back after:
 A. Side by side with VAVA's General menu: every row, value, switch, check mark and the eye protection description
    must look and move the same (Up/Down, OK, Right only on rows with ›, Left nothing, Back one screen).
 B. One write at a time on our screen, each undone on our screen at once, with VAVA's screen showing the same value:
    Auto-switch Signal Source, Eye protection switch, Shutdown light effect, Default Boot Channel, 24-hour clock,
    a time zone of the list (back to the saved one), a language (back to the saved one).
 C. Shutdown timer: choose 15 minutes, check VAVA's PowerMenu countdown starts
      $ADB -s $CHROMA_SERIAL shell settings get global power_shutdown_timer_start
    then choose Close at once (the timer must stop). Never let it run out during a test.
 D. Bluetooth mouse switch (only shown with the VAVA Remote connected): on, the remote moves a pointer; off again.
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 about: About menu. Read-only screens (menu, update check, disclaimer, help) and one harmless write: the
# device name (Settings.Global device_name) through our hook, undone to the saved value. It never touches Bluetooth or
# the network connection (the hook leaves the Bluetooth name alone, the update screen has no network source), and the
# adb connection is the one in use. StatusActivity stays under the translucent screens so temperature lines keep arriving.
# ---------------------------------------------------------------------------------------------------------------
ABOUT_TEST_NAME=Prism-check

stage3_about() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-about-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    local pct=0
    start_name=; start_read=0; lpid=; STAGE3_DONE=0; RESTORE_OK=0; STAGE3_NAME=ABOUT; RESTORE_FN=about_restore
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    trap stage3_exit EXIT      # whatever ends the run: the saved device name is put back and checked

    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ getprop ro.build.version.incremental > "$O/incremental.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    local raw; raw=$(sh_ 'settings get global device_name; echo "rc=$?"')
    case "$raw" in *rc=0) start_read=1; start_name=${raw%rc=0}; start_name=${start_name%$'\n'} ;; esac    # rc=0: really read, even when the name is empty
    echo "$start_name" > "$O/device_name-before.txt"
    case "$start_name" in *\'*) echo "REFUSED: the stored device name contains a single quote (') and cannot be restored safely with a shell command. Rename the projector's device name without a quote, then run this stage again."; STAGE3_DONE=1; trap - EXIT INT TERM; exit 2 ;; esac

    line 4 "Clearing logcat, starting the status page (temperatures)"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    LASTCHG=$(date +%s); LASTN=0
    mark_log
    sh_ am force-stop $PKG     # a fresh start: no screen left over from an earlier run
    sh_ am start -W -n $PKG/.StatusActivity > "$O/am-start-status.txt"
    note_pid
    wait_log "status temperatures=" 20 6 "Waiting for the first temperatures" || abort_stage3 "no temperature line within 20 s"

    line 10 "Menu (read only)"
    mark_log
    sh_ am start -W -n $PKG/.AboutHook > "$O/am-start-menu.txt"
    wait_log "about status software=" 15 12 "Waiting for the About menu's status line" || abort_stage3 "the About menu did not log its status line"
    wait_s 3 14 "Menu on screen"
    photo menu
    sh_ input keyevent KEYCODE_DPAD_DOWN > /dev/null; wait_s 2 18 "Device Name row"
    sh_ input keyevent KEYCODE_DPAD_DOWN > /dev/null; sh_ input keyevent KEYCODE_DPAD_DOWN > /dev/null; wait_s 2 22 "Diskinfo row (the disk box)"
    photo diskinfo
    wait_log "about disk total=" 10 24 "Waiting for the storage figures" || abort_stage3 "no storage figures"

    line 26 "Update check screen (read only, no network)"
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo pid=\$p; [ -n \"\$p\" ] && ls -l /proc/\$p/fd 2>&1" > "$O/fds-before-update.txt"
    mark_log
    sh_ am start -n $PKG/.AboutUpdateHook > /dev/null
    wait_log "about update: running=" 10 28 "Waiting for the update result" || abort_stage3 "the update screen reported nothing"
    wait_s 2 30 "Update screen on screen"
    photo update
    # real behaviour, not a log string: no new socket in our process while the update screen ran (INTERNET is
    # requested since the merge: the Network menu's diagnosis ping needs it)
    sh_ dumpsys package $PKG > "$O/package-dump.txt"
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo pid=\$p; [ -n \"\$p\" ] && ls -l /proc/\$p/fd 2>&1" > "$O/fds-update.txt"
    sh_ input keyevent KEYCODE_BACK > /dev/null; wait_s 1 33 "Back to the menu"

    line 34 "Disclaimer and Help screens (read only)"
    sh_ am start -n $PKG/.AboutDisclaimerHook > /dev/null; wait_s 3 36 "Disclaimer on screen"
    photo disclaimer
    sh_ input keyevent KEYCODE_BACK > /dev/null; wait_s 1 40 "Back"
    sh_ am start -n $PKG/.AboutHelpHook > /dev/null; wait_s 3 42 "Help on screen"
    photo help
    sh_ input keyevent KEYCODE_BACK > /dev/null; wait_s 1 46 "Back"
    note_pid
    check_temps || abort_stage3 "$TEMPERR"

    line 48 "Device name screen through the hook"
    mark_log
    sh_ am start -W -n $PKG/.AboutNameHook > "$O/am-start-name.txt"
    wait_log "about name screen opened, device_name=" 15 50 "Waiting for the device name screen" || abort_stage3 "the device name screen did not open"
    wait_log "about name: bluetooth name left alone" 5 52 "Waiting for the Bluetooth note" || abort_stage3 "the screen did not log that it left Bluetooth alone"
    photo name-before

    line 56 "Setting the name '$ABOUT_TEST_NAME'"
    mark_log
    sh_ am start -n $PKG/.AboutNameHook --es name "$ABOUT_TEST_NAME" > /dev/null
    wait_log "write device_name=$ABOUT_TEST_NAME result=" 12 58 "Waiting for the write" || abort_stage3 "no write line for the test name"
    wait_s 2 62 "Letting it settle"
    sh_ settings get global device_name > "$O/device_name-test.txt"
    photo name-set
    note_pid
    check_temps || abort_stage3 "$TEMPERR"

    line 70 "Undo: back to the saved name"
    mark_log
    sh_ am start -n $PKG/.AboutNameHook --ez undo true > /dev/null
    wait_log "write device_name=.* result=\|write device_name undo: nothing to undo" 12 72 "Waiting for the undo" || abort_stage3 "no undo line"
    wait_s 2 78 "Undo: letting it settle"
    sh_ settings get global device_name > "$O/device_name-final.txt"
    photo name-after-undo
    check_temps || abort_stage3 "$TEMPERR"
    # the temperature rule wants >= 3 readings from the first write to the end; this stage is short (~13 s) and the
    # readings come every 5 s from our app, so keep it open until 3 have arrived after the first write (at most 20 s)
    local tw tn i
    for ((i = 0; i < 20; i++)); do
        tw=$(grep -n "write device_name=$ABOUT_TEST_NAME result=" "$LOG" 2>/dev/null | head -1 | cut -d: -f1)
        tn=$([ -n "$tw" ] && tail -n +"$tw" "$LOG" | grep -c "status temperatures=" || echo 0)
        [ "${tn:-0}" -ge 3 ] && break
        line 80 "Waiting for temperature readings ($tn/3)"
        perl -e 'select(undef, undef, undef, 1)'
    done
    sh_ am force-stop $PKG > /dev/null          # closes every screen of ours; nothing is left to undo
    wait_s 2 84 "Closing our screens"
    # the end is verified like an abort: the saved name must really be in settings (else it is put back and checked)
    if [ "$(sh_ settings get global device_name)" = "$start_name" ]; then RESTORE_OK=1
    else echo; echo "the saved device name is not in settings after the undo: restoring"; about_restore; fi
    [ "$RESTORE_OK" = 1 ] || { STAGE3_DONE=1; exit 1; }

    line 90 "Reading the state after"
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_about_table
    return $?
}

# about_restore: put the saved device name back with a plain settings command (not through our app, which may be gone)
# and compare. Sets RESTORE_OK=1 only when settings agree; else a loud NOT RESTORED with the manual command.
about_restore() {
    local got cmd
    RESTORE_OK=0
    if [ "$start_read" != 1 ]; then
        echo "NOT RESTORED: the saved device name was never read. Current value: $(sh_ settings get global device_name)"; return 1
    fi
    if [ "$start_name" = null ]; then cmd="settings delete global device_name"; else cmd="settings put global device_name '$start_name'"; fi
    sh_ "$cmd" > /dev/null
    got=$(sh_ settings get global device_name)
    if [ "$got" = "$start_name" ]; then
        RESTORE_OK=1
        echo "Device name restored and verified (settings '$got')"
        return 0
    fi
    echo
    echo "!!! NOT RESTORED: settings device_name is '$got', it was '$start_name' (adb may be gone)."
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell \"$cmd\""
    return 1
}

stage3_about_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
TEST = "Prism-check"
start = rd("device_name-before.txt").strip()

row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")
inc = rd("incremental.txt").strip()
st = re.findall(r"about status software=(\S*) model=(.*?) device_name=", log)
row("PASS" if st and st[-1][0] == inc else "FAIL", "menu status line, software version = this build's",
    "log %s, ro.build.version.incremental %s" % (st[-1] if st else "no line", inc))
row("PASS" if re.search(r"about status .* serial=(present|none) rows=6", log) else "FAIL", "menu has the six rows, serial/MAC not logged",
    "ok" if re.search(r"about status .* rows=6", log) else "no line")
disk = re.findall(r"about disk total=(-?\d+) avail=(-?\d+) used=(-?\d+) system=(-?\d+)", log)
d = [int(x) for x in disk[-1]] if disk else None
row("PASS" if d and d[0] > 0 and d[1] >= 0 and d[2] >= 0 and d[3] >= 0 and d[1] + d[2] + d[3] <= d[0] + 1 else "FAIL",
    "storage figures measured", "total/avail/used/system %s" % (d or "no line"))
pk = rd("package-dump.txt")
req = pk.split("requested permissions:")[1].split("install permissions:")[0] if "requested permissions:" in pk else None
row("INFO", "app requests INTERNET (the Network menu's diagnosis ping); the update screen is checked by its sockets",
    "no requested-permissions list in dumpsys" if req is None else ("INTERNET requested" if "android.permission.INTERNET" in req else "not requested"))
fds = rd("fds-update.txt")
fds0 = rd("fds-before-update.txt")
def socks(t):
    return set(re.findall(r"socket:\[\d+\]", t))
new_socks = socks(fds) - socks(fds0)
def fd_pid(t):
    m = re.search(r"^pid=(\d*)", t, re.M)
    return m.group(1) if m else ""
def fd_unreadable(t):
    # no pid (app not running), no listing, or ls refused / found nothing: nothing can be concluded -> INFO, never PASS
    return (not fd_pid(t) or "Permission denied" in t or "No such file" in t or "not found" in t
            or not re.search(r"->", t))
unreadable = fd_unreadable(fds) or fd_unreadable(fds0) or fd_pid(fds) != fd_pid(fds0)
why_unreadable = ("app restarted between the two lists (pid %s -> %s)" % (fd_pid(fds0), fd_pid(fds))
                  if fd_pid(fds) and fd_pid(fds0) and fd_pid(fds) != fd_pid(fds0) else
                  "fd list not readable (pid before '%s', after '%s')" % (fd_pid(fds0), fd_pid(fds)))
row("INFO" if unreadable else ("PASS" if not new_socks else "FAIL"), "no new socket opened in our process by the update check",
    why_unreadable if unreadable else "%d socket fds before, %d after, new: %s" % (len(socks(fds0)), len(socks(fds)), sorted(new_socks) or "none"))
upd = re.findall(r"about update: running=(\S*) result=(\w+) \((.*?)\)", log)
row("PASS" if upd and upd[-1][1] == "latest" and upd[-1][0] == inc and "no network contact" in upd[-1][2] else "FAIL",
    "update screen: this build is up to date, no network contact", "%s" % ((upd[-1] if upd else "no line"),))
row("PASS" if "about name screen opened, device_name=" in log and "about name: bluetooth name left alone (test hook)" in log else "FAIL",
    "name screen opened, Bluetooth left alone", "yes" if "about name screen opened" in log else "no line")
w = re.findall(r"write device_name=(.*?) result=(\w+) setting=(.*)", log)
test_ok = [x for x in w if x[0] == TEST and x[1] == "ok" and x[2].strip() == TEST]
row("PASS" if test_ok and rd("device_name-test.txt").strip() == TEST else "FAIL", "test name written and read back",
    "log: %s; settings get: %s" % (test_ok[-1] if test_ok else "no ok line", rd("device_name-test.txt").strip()))
exp = "(unset)" if start == "null" else start
und = [x for x in w if x[0] == exp and x[1] == "ok"]
final = rd("device_name-final.txt").strip()
row("PASS" if und and final == start else "FAIL", "undo back to the saved name '%s'" % start,
    "log: %s; settings now %s" % (und[-1] if und else "no ok line", final))
bad = [x for x in w if x[1] != "ok"]
refused = re.findall(r"write device_name=.* result=refused.*", log)
row("PASS" if not bad and not refused else "FAIL", "no refused/failed write", "; ".join(str(b) for b in bad + refused) or "none")
bt = re.findall(r"about name: bluetooth name .*", log)
row("PASS" if not [b for b in bt if "left alone" not in b] else "FAIL", "Bluetooth name never set", "; ".join(bt) or "none")
row("PASS" if not [l for l in log.splitlines() if "Prism" in l and re.search(r"https?://", l)] else "FAIL", "no URL in our log lines", "none")

# temperatures kept arriving, no sensor up by more than 3 C
rows_t = re.findall(r"status temperatures=(\S+)", log)
def parse(r):
    return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
rise, who = 0, ""
if rows_t:
    b = parse(rows_t[0])
    for r in rows_t[1:]:
        for k, v in parse(r).items():
            if v is not None and b.get(k) is not None and v - b[k] > rise:
                rise, who = v - b[k], k
cov_ok, cov = temp_coverage(log, r"write device_name=" + TEST + " result=")
row("PASS" if cov_ok and rise <= 3 else "FAIL", "temperatures kept arriving (no gap > 12 s from the first write to the end, >= 3), rise <= 3 C",
    "%d lines; first %s, last %s; largest rise %d C%s" % (len(rows_t), rows_t[0] if rows_t else "-", rows_t[-1] if rows_t else "-", rise, " (%s)" % who if who else "") + "; " + cov)

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService not restarted", "pid before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
pids = set(rd("our-pids.txt").split())
avc = [l for l in log.splitlines() if "avc:" in l and ("prism.projector" in l or any(re.search(r"\bpid=%s\b" % re.escape(p), l) for p in pids))]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none (pids %s)" % (sorted(pids) or "?"))
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
photos = [n for n in ("menu", "diskinfo", "update", "disclaimer", "help", "name-before", "name-set", "name-after-undo") if os.path.exists(os.path.join(O, n + ".jpg"))]
row("INFO", "camera photos", ", ".join(photos) or "none (compare by eye)")
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

wd = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], wd, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 ABOUT %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 inputs vava: READ ONLY. VAVA's own input bar (LiveTV InputsPanelActivity) opened with the source key, screencapped, closed
# ---------------------------------------------------------------------------------------------------------------
# top_component: the component of the top resumed activity ("pkg/.Cls"), empty when unreadable
top_component() { sh_ "dumpsys activity activities | grep -m1 topResumedActivity" | grep -o 'u0 [^ }]*' | head -1 | cut -c4-; }

# inputs_vava_close: EXIT trap and the normal close. One Back when VAVA's bar is on top, then checks it; loud NOT RESTORED if still open.
inputs_vava_close() {
    [ "$bar" = 1 ] || return 0
    [ "$(top_component)" = "$BAR" ] || { bar=0; return 0; }
    sh_ input keyevent KEYCODE_BACK >/dev/null
    perl -e 'select(undef, undef, undef, 1.5)'
    if [ "$(top_component)" = "$BAR" ]; then
        echo
        echo "!!! NOT RESTORED: input bar $BAR still open — run: $ADB -s $CHROMA_SERIAL shell input keyevent KEYCODE_BACK"
        return 1
    fi
    bar=0
}

stage3_inputs_vava() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    # bar, BAR, A, O are not `local`: the EXIT trap runs after this function has returned on some paths and must still see them.
    local top0 last0 top1 last1 i rc=0 LP=
    A="$ADB -s $CHROMA_SERIAL"; bar=0
    # BAR is the SHORT component form `dumpsys activity` prints (pkg/.sub.Class), not the full class name; a mismatch below prints the observed top.
    BAR=com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity
    O=${CHROMA_INPUTS_DIR:-$HOME/chroma-work/inputs}/stage3-inputs-vava-$(date +%Y%m%d-%H%M%S)   # pictures stay out of the repository
    mkdir -p "$O"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    top0=$(top_component); last0=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top0" "$last0" > "$O/before.txt"
    # Whatever stops the run while VAVA's bar is open: close it with one Back (the bar is its own task, so one Back is all it needs).
    trap inputs_vava_close EXIT
    timeout 15 $A logcat -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt") &
    LP=$!
    line 15 "Opening VAVA's bar with the source key"
    bar=1
    sh_ input keyevent KEYCODE_TV_DATA_SERVICE
    for ((i = 0; i < 12; i++)); do
        [ "$(top_component)" = "$BAR" ] && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    if [ "$(top_component)" != "$BAR" ]; then
        line 100 "FAIL: InputsPanelActivity did not come to the top within 6 s (top is '$(top_component)', expected $BAR)"; echo
        bar=1; exit 1     # the trap closes it if it came up late
    fi
    perl -e 'select(undef, undef, undef, 2)'
    line 40 "Screencap, dumpsys tv_input, resolve-activity"
    timeout 30 $A exec-out screencap -p > "$O/raw.bin" 2>/dev/null
    python3 -I - "$O/raw.bin" "$O/vava-bar.png" <<'PY'
import sys
b = open(sys.argv[1], "rb").read()
i = b.find(b"\x89PNG\r\n\x1a\n")      # text such as a warning can come before the PNG header
if i < 0:
    sys.exit("no PNG header in the screencap")
open(sys.argv[2], "wb").write(b[i:])
PY
    rm -f "$O/raw.bin"
    [ -s "$O/vava-bar.png" ] || echo "no screencap picture" > "$O/nopng.txt"
    sh_ dumpsys tv_input > "$O/tv_input.txt"
    sh_ cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS > "$O/resolve.txt"
    line 70 "Closing the bar with Back"
    sh_ input keyevent KEYCODE_BACK
    for ((i = 0; i < 10; i++)); do
        [ "$(top_component)" != "$BAR" ] && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    if [ "$(top_component)" != "$BAR" ]; then bar=0
    else inputs_vava_close; rc=1; fi      # still open: the trap function retries once and prints NOT RESTORED if it stays
    perl -e 'select(undef, undef, undef, 1)'
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; }
    top1=$(top_component); last1=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top1" "$last1" > "$O/after.txt"
    python3 -I - "$O/vava-bar.png" > "$O/table.txt" <<'PY'
import os, struct, sys
if not os.path.isfile(sys.argv[1]) or os.path.getsize(sys.argv[1]) == 0:
    print("FAIL  vava-bar.png is missing or empty")
    sys.exit(1)
b = open(sys.argv[1], "rb").read()
ok = b[:8] == b"\x89PNG\r\n\x1a\n" and len(b) > 10000
w, h = struct.unpack(">II", b[16:24]) if ok else (0, 0)
print("%s  vava-bar.png is a PNG, %dx%d, %d bytes" % ("PASS" if ok and (w, h) == (1920, 1080) else "FAIL", w, h, len(b)))
sys.exit(0 if ok and (w, h) == (1920, 1080) else 1)
PY
    [ $? = 0 ] || rc=1
    if [ -n "$top0" ] && [ "$top1" = "$top0" ]; then echo "PASS  top activity is the same as before ($top0)" >> "$O/table.txt"
    else echo "FAIL  top activity was $top0, is now $top1 (the bar closed with Back; someone may also have moved on the projector)" >> "$O/table.txt"; rc=1; fi
    if [ -n "$last0" ] && [ "$last1" = "$last0" ]; then echo "PASS  general_last_channel is the same as before ($last0)" >> "$O/table.txt"
    else echo "FAIL  general_last_channel was '$last0', is now '$last1'" >> "$O/table.txt"; rc=1; fi
    grep -q "InputsPanelActivity" "$O/resolve.txt" && echo "PASS  VIEW_INPUTS resolves to LiveTV's InputsPanelActivity ($(grep -m1 -o 'priority=[0-9-]*' "$O/resolve.txt"), $(grep -m1 -o 'launchMode=[A-Z_]*' "$O/resolve.txt"))" >> "$O/table.txt" \
        || { echo "FAIL  VIEW_INPUTS does not resolve to InputsPanelActivity" >> "$O/table.txt"; rc=1; }
    echo "RESULT $([ $rc = 0 ] && echo PASS || echo FAIL)" >> "$O/table.txt"
    line 100 "stage3 inputs vava: $([ $rc = 0 ] && echo PASS || echo FAIL), files in $O"; echo
    cat "$O/table.txt"
    echo "Read only: the source key and Back were the only keys sent, no input was switched and no setting written."
    return $rc
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 inputs read: READ ONLY. OUR input bar (org.prism.projector/.InputsActivity) opened by component, read, screencapped, closed
# ---------------------------------------------------------------------------------------------------------------
# inputs_cap FILE: a screencap as a clean PNG (text such as a warning can come before the header)
inputs_cap() {
    timeout 30 $A exec-out screencap -p > "$O/raw.bin" 2>/dev/null
    python3 -I - "$O/raw.bin" "$1" <<'PY'
import sys
b = open(sys.argv[1], "rb").read()
i = b.find(b"\x89PNG\r\n\x1a\n")
if i < 0:
    sys.exit("no PNG header in the screencap")
open(sys.argv[2], "wb").write(b[i:])
PY
    rm -f "$O/raw.bin"
}

# inputs_wait_top COMPONENT [SECONDS]: waits until it is the top activity; 0 when it came
inputs_wait_top() {
    local i n=$(( ${2:-6} * 2 ))
    for ((i = 0; i < n; i++)); do
        [ "$(top_component)" = "$1" ] && return 0
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    return 1
}

# inputs_wait_log REGEX [SECONDS]: waits for a line of the live logcat capture; 0 when it came
inputs_wait_log() {
    local i n=$(( ${2:-6} * 2 ))
    for ((i = 0; i < n; i++)); do
        grep -q -E "$1" "$O/logcat.txt" 2>/dev/null && return 0
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    return 1
}

stage3_inputs_read() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    # bar, BAR, A, O are not `local`: the EXIT trap runs after this function has returned on some paths and must still see them.
    local top0 last0 top1 last1 i rc=0 LP= OURS VAVA
    A="$ADB -s $CHROMA_SERIAL"; bar=0
    OURS=org.prism.projector/.InputsActivity
    VAVA=com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity
    BAR=$OURS
    local D=${CHROMA_INPUTS_DIR:-$HOME/chroma-work/inputs}
    O=$D/stage3-inputs-read-$(date +%Y%m%d-%H%M%S)      # pictures stay out of the repository
    mkdir -p "$O"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }

    line 4 "Reading the state before"
    top0=$(top_component); last0=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top0" "$last0" > "$O/before.txt"
    sh_ pm path $PKG > "$O/pm-path.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    trap inputs_vava_close EXIT       # whichever bar is on top (BAR) gets one Back; loud NOT RESTORED if it stays
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt") &
    LP=$!

    line 10 "resolve-activity for VIEW_INPUTS"
    sh_ cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS > "$O/resolve.txt"

    line 18 "Input states: our hook against dumpsys tv_input"
    sh_ am start -n $PKG/.InputsHook --ez status true > "$O/am-status.txt"
    inputs_wait_log "Prism: inputs status" 8
    sh_ dumpsys tv_input > "$O/tv_input.txt"
    perl -e 'select(undef, undef, undef, 1)'

    line 30 "Opening our bar by component (no showSourceId extra)"
    bar=1; BAR=$OURS
    sh_ am start -n $PKG/.InputsActivity > "$O/am-bar.txt"
    if ! inputs_wait_top "$OURS" 8; then
        line 100 "FAIL: our bar did not come to the top within 8 s (top is '$(top_component)', expected $OURS; see $O/am-bar.txt)"; echo
        exit 1      # the trap closes whatever is open
    fi
    inputs_wait_log "Prism: inputs bar opened" 6
    perl -e 'select(undef, undef, undef, 1.5)'
    line 42 "Screencap of the bar"
    inputs_cap "$O/ours-bar.png"
    cp "$O/ours-bar.png" "$D/ours-bar.png" 2>/dev/null          # next to Task 1's vava-bar.png for the side-by-side

    line 52 "DPAD_RIGHT twice"
    sh_ input keyevent KEYCODE_DPAD_RIGHT
    perl -e 'select(undef, undef, undef, 0.7)'
    sh_ input keyevent KEYCODE_DPAD_RIGHT
    perl -e 'select(undef, undef, undef, 1)'
    inputs_cap "$O/ours-bar-focus.png"
    line 62 "Closing our bar with Back"
    sh_ input keyevent KEYCODE_BACK
    for ((i = 0; i < 10; i++)); do
        [ "$(top_component)" != "$OURS" ] && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    if [ "$(top_component)" != "$OURS" ]; then bar=0
    else inputs_vava_close; rc=1; fi

    line 72 "VAVA's bar, for the side-by-side"
    bar=1; BAR=$VAVA
    sh_ am start -n com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity > "$O/am-vava.txt"
    if inputs_wait_top "$VAVA" 8; then
        perl -e 'select(undef, undef, undef, 2)'
        inputs_cap "$O/vava-bar-now.png"
    else
        echo "VAVA's panel did not come to the top (top is '$(top_component)')" > "$O/vava-nopanel.txt"; rc=1
    fi
    line 84 "Closing VAVA's bar with Back"
    sh_ input keyevent KEYCODE_BACK
    for ((i = 0; i < 10; i++)); do
        [ "$(top_component)" != "$VAVA" ] && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    if [ "$(top_component)" != "$VAVA" ]; then bar=0
    else inputs_vava_close; rc=1; fi

    line 92 "Reading the state after"
    perl -e 'select(undef, undef, undef, 6)'      # the temperature poll runs every 5 s: the log must reach past the last bar
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; }
    top1=$(top_component); last1=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top1" "$last1" > "$O/after.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"

    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, struct, sys, zlib
O, EXPECT = sys.argv[1], sys.argv[2]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))

def png(name):
    """(w, h, pixel(x, y) -> (r, g, b)) of an 8-bit RGB/RGBA PNG, or None."""
    p = os.path.join(O, name)
    if not os.path.isfile(p) or os.path.getsize(p) == 0:
        return None
    b = open(p, "rb").read()
    if b[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    pos, idat, w = 8, b"", None
    while pos < len(b):
        n, typ = struct.unpack(">I4s", b[pos:pos + 8])
        data = b[pos + 8:pos + 8 + n]
        if typ == b"IHDR":
            w, h, depth, ctype = struct.unpack(">IIBB", data[:10])
        elif typ == b"IDAT":
            idat += data
        pos += 12 + n
    if w is None or depth != 8 or ctype not in (2, 6):
        return (w or 0, h if w else 0, None)
    bpp = 3 if ctype == 2 else 4
    raw = zlib.decompress(idat)
    stride = w * bpp
    rowsb, prev = [], bytearray(stride)
    for y in range(h):
        f = raw[y * (stride + 1)]
        cur = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        for i in range(stride):
            a = cur[i - bpp] if i >= bpp else 0
            up = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if f == 1: cur[i] = (cur[i] + a) & 255
            elif f == 2: cur[i] = (cur[i] + up) & 255
            elif f == 3: cur[i] = (cur[i] + (a + up) // 2) & 255
            elif f == 4:
                pa, pb, pc = abs(up - c), abs(a - c), abs(a + up - 2 * c)
                pr = a if pa <= pb and pa <= pc else (up if pb <= pc else c)
                cur[i] = (cur[i] + pr) & 255
        rowsb.append(cur)
        prev = cur
    return (w, h, lambda x, y: tuple(rowsb[y][x * bpp:x * bpp + 3]))
def teal(px):
    r, g, b = px
    return r < 60 and g > 100 and b > 90 and g - r > 70
def focused_tile(name):
    """Index (0-4) of the tile whose box shows VAVA's teal gradient at its lower left, else None / list when several."""
    im = png(name)
    if not im or im[2] is None or (im[0], im[1]) != (1920, 1080):
        return None
    hit = [k for k in range(5) if teal(im[2](420 * k + 80, 960))]
    return hit

# 1. the app and the intent
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "org.prism.projector missing")
res = rd("resolve.txt")
ok = "name=com.mediatek.wwtv.tvcenter.nav.inputpanel.InputsPanelActivity" in res and "org.prism.projector" not in res.split("ApplicationInfo:")[0]
row("PASS" if ok else "FAIL", "VIEW_INPUTS still resolves to LiveTV's InputsPanelActivity (our .InputsBar alias is disabled until Task 5)",
    "%s, %s, %s" % (re.search(r"priority=-?\d+", res).group(0) if re.search(r"priority=-?\d+", res) else "no priority",
                    re.search(r"launchMode=\w+", res).group(0) if re.search(r"launchMode=\w+", res) else "no launchMode",
                    "resolve.txt names " + (re.search(r"^\s*name=(\S+)", res, re.M).group(1) if re.search(r"^\s*name=(\S+)", res, re.M) else "nothing")))

# 2. states: our hook against dumpsys tv_input, same TIF id
st = re.findall(r"Prism: inputs status (.*)", log)
tv = dict(re.findall(r"^\s+(\S+): info: .*?; state: (\d+)\s*$", rd("tv_input.txt"), re.M))
want = ["HDMI1=com.mediatek.tvinput/.hdmi.HDMIInputService/HW7", "HDMI2=com.mediatek.tvinput/.hdmi.HDMIInputService/HW6",
        "HDMI3=com.mediatek.tvinput/.hdmi.HDMIInputService/HW5", "AV=com.mediatek.tvinput/.composite.CompositeInputService/HW2"]
if not st:
    row("FAIL", "hook status line", "no 'Prism: inputs status' line")
else:
    ents = re.findall(r"(\w+)=(\S+):(-?\d+)", st[-1])
    last = re.search(r"last=(\S*)", st[-1])
    order = ["%s=%s" % (n, i) for n, i, s in ents]
    row("PASS" if order == want else "FAIL", "status lists the four inputs in bar order, on the right TIF ids", "; ".join(order))
    bad = [(n, i, s, tv.get(i)) for n, i, s in ents if tv.get(i) != s]
    row("PASS" if ents and not bad else "FAIL", "each tile's state = dumpsys tv_input",
        ", ".join("%s=%s" % (n, s) for n, i, s in ents) + ("; differ: %s" % bad if bad else ""))
    before = dict(l.split("=", 1) for l in rd("before.txt").split("\n") if "=" in l)
    row("PASS" if last and last.group(1) == before.get("general_last_channel") else "FAIL", "status last= is general_last_channel",
        "last=%s, settings %s" % (last.group(1) if last else None, before.get("general_last_channel")))

# 3. our bar
op = re.findall(r"Prism: inputs bar opened, tiles (\S+), focus=(\d+)", log)
if not op:
    row("FAIL", "bar opened", "no 'inputs bar opened' line")
else:
    tiles, focus = op[-1]
    row("PASS" if tiles == EXPECT else "FAIL", "tiles = Task 1's texts, in order", "%s (expected %s)" % (tiles, EXPECT))
    row("PASS" if focus == "0" else "FAIL", "first focus is tile 0", "focus=%s" % focus)
    row("PASS" if len(op) == 1 else "FAIL", "the bar opened once", "%d 'inputs bar opened' lines" % len(op))
for name, what in (("ours-bar.png", "ours-bar.png"), ("ours-bar-focus.png", "ours-bar-focus.png"), ("vava-bar-now.png", "vava-bar-now.png")):
    im = png(name)
    good = bool(im) and (im[0], im[1]) == (1920, 1080)
    row("PASS" if good else "FAIL", what + " is a 1920x1080 PNG", "%s" % (("%dx%d" % im[:2]) if im else "missing or not a PNG"))
f1, f2 = focused_tile("ours-bar.png"), focused_tile("ours-bar-focus.png")
row("PASS" if f1 == [0] else "FAIL", "teal focus box on tile 1 when opened (pixels)", "tiles with the box: %s" % f1)
row("PASS" if f2 == [2] else "FAIL", "teal focus box on tile 3 after DPAD_RIGHT x2 (pixels)", "tiles with the box: %s" % f2)
row("INFO", "side-by-side", "compare ours-bar.png with vava-bar.png and vava-bar-now.png by eye (geometry, colour, font, icons, text)")

# 4. nothing written, nothing disturbed
wr = [l for l in log.splitlines() if "Prism: inputs write" in l or "inputs switch" in l]
row("PASS" if not wr else "FAIL", "no write or switch attempted", wr[0][:160] if wr else "none")
b, a = dict(l.split("=", 1) for l in rd("before.txt").split("\n") if "=" in l), dict(l.split("=", 1) for l in rd("after.txt").split("\n") if "=" in l)
row("PASS" if b.get("top") and a.get("top") == b.get("top") else "FAIL", "top activity as before", "%s -> %s" % (b.get("top"), a.get("top")))
row("PASS" if b.get("general_last_channel") and a.get("general_last_channel") == b.get("general_last_channel") else "FAIL",
    "general_last_channel as before", "%s -> %s" % (b.get("general_last_channel"), a.get("general_last_channel")))
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
row("PASS" if sb and sb == sa else "FAIL", "SmcService (com.smc.common) pids unchanged", "before %s, after %s" % (sb, sa))
CRASH = re.compile(r"crash|anr|tombstone|native|wtf|lowmem", re.I)
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and CRASH.search(entry.match(l).group(1))]
known = [l for l in new if wtf_known(l, rd("dropbox-wtf-after.txt"))]
new = [l for l in new if l not in known]
row("PASS" if not new else "FAIL", "no new dropbox crash entries", "; ".join(new[:5]) or "none")
if known:
    row("INFO", "known wtf", known_wtf_detail(known, rd("dropbox-wtf-after.txt")))
avc = [l for l in log.splitlines() if "avc:" in l and ("org.prism.projector" in l or "prism.projector" in l)]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: find SmcService denied", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming org.prism.projector", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
# MonitorService alive: its 'temperature info' lines (every 5 s) keep arriving from the first hook line to the end of the log
timed = [(logtime(l), l) for l in log.splitlines()]
timed = [(t, l) for t, l in timed if t is not None]
start = next((t for t, l in timed if "Prism: inputs status" in l), None)
if start is None or not timed:
    row("FAIL", "MonitorService temperature lines keep arriving", "no hook line to start from")
else:
    end = max(t for t, l in timed)
    reads = sorted(t for t, l in timed if re.search(r"temperature info: AT\+Temperature#", l) and t >= start)
    edges = [start] + reads + [end]
    gap = max(y - x for x, y in zip(edges, edges[1:]))
    row("PASS" if len(reads) >= 3 and gap <= 12 else "FAIL", "MonitorService temperature lines keep arriving",
        "%d lines in %.0f s, largest gap %.1f s (max 12, >= 3 lines)" % (len(reads), end - start, gap))

fails = sum(1 for r in rows if r[0] == "FAIL")
for r in rows:
    print("%-5s %s: %s" % r)
print("\nSTAGE3 INPUTS READ %s (%d FAIL, files in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 -I - "$O" "${CHROMA_INPUTS_TILES:-Salon|HDMI2|HDMI3|AV|USB}" > "$O/table.txt"
    [ $? = 0 ] || rc=1
    line 100 "stage3 inputs read: $([ $rc = 0 ] && echo PASS || echo FAIL), files in $O"; echo
    cat "$O/table.txt"
    echo "Read only: the explicit start of our bar, resolve-activity, the hook's status request, DPAD_RIGHT and Back were the only things sent; no OK, no input switched, no setting written."
    return $rc
}

stage3_inputs() {
    case "$1" in
        vava) stage3_inputs_vava ;;
        read) stage3_inputs_read ;;
        *) echo "usage: $0 stage3 inputs vava | read"; return 2 ;;
    esac
}

case "$1" in
    stage2) stage2 ;;
    soak) shift; soak "$@" ;;
    stage3) case "$2" in
                projection) stage3_projection ;;
                focus) stage3_focus ;;
                keystone) stage3_keystone ;;
                light) stage3_light ;;
                top) stage3_top; exit $? ;;
                image) stage3_image ;;
                audio) stage3_audio ;;
                network) stage3_network ;;
                bluetooth) stage3_bluetooth ;;
                personalization) stage3_personalization ;;
                general) stage3_general ;;
                about) stage3_about ;;
                inputs) stage3_inputs "$3"; exit $? ;;
                *) echo "usage: $0 stage3 projection | focus | keystone | light | top | image | audio | network | bluetooth | personalization | general | about | inputs vava | inputs read"; exit 2 ;;
            esac ;;
    *) echo "usage: $0 stage2 | soak [--min-hours H] 'YYYY-MM-DD HH:MM' [logcat-file] | stage3 projection | stage3 focus | stage3 keystone | stage3 light | stage3 top | stage3 image | stage3 audio | stage3 network | stage3 bluetooth | stage3 personalization | stage3 general | stage3 about | stage3 inputs vava | stage3 inputs read"; exit 2 ;;
esac
