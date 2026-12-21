#!/bin/bash
# Device checks of Prism, one stage at a time (plan: docs/superpowers/plans/2026-12-14-projector-settings-rewrite.md).
# stage2 reads only; stage3 projection makes the first hardware write (projection mode, with undo). The only
# things started on the projector are our own activities (am start). No root needed:
# crashes come from `dumpsys dropbox`, SELinux denials from logcat `avc:` lines.
#
# usage: tools/projector-check.sh stage2 | stage3 projection | stage3 focus | stage3 keystone | stage3 light | stage3 top | stage3 image | stage3 audio | stage3 network | stage3 bluetooth | stage3 personalization | stage3 general | stage3 about | stage3 inputs vava | stage3 inputs read | stage3 inputs switch | stage3 inputs callers
#        | stage3 power read | stage3 power key (user present) | stage3 power screen (user present) | stage3 power timer (user present)
#        | stage3 power off (user present)
#        | stage3 remote | stage3 remote user (user present)   (remote pairing rewrite, Task 7: see the block "stage3 remote" before stage3_power)
#        | stage3 hdmimenu read | cec | aspect | hdr | edid   (Prism HDMI menu, plan 2026-12-18 Tasks 8-11: see the block "stage3 hdmimenu" before stage3_power)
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
#           its log line `top menu opened, 8 rows: A|B|...`, takes a uiautomator dump and checks that all 8 row texts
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
#   stage3 about  About menu. Read only: the menu (status line, storage figures), the update screen (OTA check rules: no key in the image =
#           FAILED and no socket; key present = port 443 only; a second press within 60 s sends no request), Disclaimer, Help, with a camera photo each. One harmless write: through our hook
#           (am start .AboutNameHook --es name Prism-check) Settings device_name is set, read back, then undone to the saved
#           value (--ez undo true). Never touches Bluetooth (the hook leaves the Bluetooth name alone) or the network. The
#           StatusActivity stays under the screens for the temperature check (>= 3 readings, no gap over 12 s from the first
#           write, rise <= 3 C). An EXIT trap puts the saved name back with `settings put/delete global device_name` and
#           checks it; if that fails it prints a loud NOT RESTORED with the command to run.
#   stage3 inputs vava  (HDMI inputs rewrite, Task 1) READ ONLY: saves the top activity and Settings general_last_channel, sends the
#           source key (KEYCODE_TV_DATA_SERVICE), waits for VAVA's InputsPanelActivity, screencaps it (vava-bar.png, header text stripped),
#           saves `dumpsys tv_input` and `resolve-activity -a com.android.tv.action.VIEW_INPUTS`, presses Back once, and checks the top
#           activity and general_last_channel are as before. Presses no OK, switches nothing. Files (never in git): $CHROMA_WORK/inputs/stage3-inputs-vava-DATE/
#           (CHROMA_INPUTS_DIR to change). Since Task 7 the VIEW_INPUTS resolve check there accepts our bar too; the source key opens VAVA's bar only while LiveTV still sends setPackage.
#   stage3 inputs switch  (Task 5) WRITES general_last_channel and switches the input, one at a time, ONLY HDMI 1 (7), HDMI 2 (6) and back to the
#           saved input (7/6/5/2). Saves general_last_channel, the top activity and the playing input (dumpsys tv_input); refuses to start when the
#           projector is asleep or a bar is open. 1) `am start -n org.prism.projector/.InputsHook --ei pick 7` (the OK path): log decision=SWITCH
#           result=ok, general_last_channel=7, TurnkeyUiMainActivity on top within 5 s, tv_input session on HW7, screencap. 2) the same for 6 through
#           `am start -n org.prism.projector/.InputsActivity --ei showSourceId 6` (explicit component);
#           the bar must not show. 4) with the TV app on HW6, `--ei pick 6` must log decision=CLOSE_ONLY and start nothing. 3) back: showSourceId
#           <saved input>, HOME when the saved top was not the TV app, then `settings put|delete global general_last_channel`; all three checked.
#           (When the TV app already plays HDMI 1 the order is 6 then 7, because OK on the playing input only closes.) An EXIT trap repeats step 3
#           and checks it; loud NOT RESTORED with the exact commands if not. Never calls light, power or factory functions.
#   stage3 inputs callers  (Task 7) every caller of the bar reaches OURS. Same save/restore as `inputs switch` (top activity, general_last_channel,
#           playing input; refuses to start asleep or with a bar open; EXIT trap, loud NOT RESTORED). 1) source key (cannot PASS until Task 4b's LiveTV hook is in the image) KEYCODE_TV_DATA_SERVICE then
#           KEYCODE_F2, each followed by Back: our log `inputs bar opened` (needs the LiveTV compat hook that drops setPackage; with
#           CHROMA_INPUTS_LIVETV_HOOK=0 VAVA's bar opening is INFO, not FAIL). 2) the launcher tile: HOME, screencap launcher.png, `uiautomator dump`, one tap on
#           the clickable node named HDMI 2 (never blind: no node = INFO and the hand steps); must log `inputs switch n=6 ... decision=SWITCH`. 3) VavaMenu card:
#           gone (VavaMenu is no longer in the image): an INFO row only.
#           4) SmcHdmiManager.jumpToInputSource / MonitorService / Launcher6 cannot be started by adb: resolve-activity (no package) must name our bar.
#           5) general_auto_change_signal is read, never written. 6) logcat has no `START u0 ... InputsPanelActivity` (INFO when the hook is 0).
#           Back to the saved input after each caller; only HW6 and the saved input are switched to. Manual steps are printed in the table.
#   stage3 inputs read  (Task 4) READ ONLY, never presses OK, switches nothing, writes nothing. Saves the top activity, general_last_channel,
#           SmcService pids and the dropbox list; clears logcat. Checks `resolve-activity -a com.android.tv.action.VIEW_INPUTS` now names OUR
#           InputsActivity (alias .InputsBar enabled, priority 1, Task 7); `am start .InputsHook --ez status true` logs each bar input's TIF state, equal to `dumpsys
#           tv_input` for the same id (AV on CompositeInputService/HW2). Opens our bar by component
#           (am start -n org.prism.projector/.InputsActivity, no extra), waits for `inputs bar opened`, tiles must be CHROMA_INPUTS_TILES (default Salon|HDMI2|HDMI3|AV|USB, Task 1's
#           texts; set it when the CEC device on HDMI 1 is off or other), focus=0; screencap ours-bar.png (also copied next to vava-bar.png);
#           DPAD_RIGHT twice, screencap ours-bar-focus.png (the lit glass tile: tile 1 first, tile 3 after, read from the pixels); Back. Then
#           opens VAVA's panel (am start -n com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity), screencap vava-bar-now.png, Back.
#           End: top activity and general_last_channel unchanged, no new dropbox crash, no avc: naming org.prism.projector, SmcService pids
#           unchanged, MonitorService temperature lines keep arriving (gap <= 12 s). An EXIT trap sends Back while either bar is on top;
#           loud NOT RESTORED if it stays open.
#   stage3 power read  (power/standby rewrite, Task 8) presses no key, never turns anything off. Saves power_state, the timer keys, the light,
#           the input and top activity. Our power menu through `am start -n org.prism.projector/.PowerMenuHook --ez read true` (writes
#           nothing, not even power_state): log `power menu opened read-only`, the three tile texts on screen (uiautomator, in the
#           projector's language from Prism's strings_power.xml), screencap, power_state unchanged; Back. Only when the image has the
#           Task 6 framework power rule (POWER_RULE_MARKER found in the patch and in services.jar/oat; else INFO "needs the Task 6
#           framework rule"): a plain hook open must log power_state=1 and read 1, Back must give 0. `cmd package resolve-activity` for
#           android.intent.action.SHUTDOWN and TEMP_WARNING names com.smc.android.projectorsettings (no chooser); `dumpsys package`
#           shows PS ShutDownService not disabled; `.BootInputHook --ez dry_run true` logs `boot input ... dry_run=true`.
#   stage3 power key  (USER PRESENT; asks for a typed yes: it presses POWER, and if the new rule is wrong the projector turns off)
#           needs the Task 6 rule. Plain hook open (power_state=1), force-stop of Prism with the menu open, one `input keyevent POWER`:
#           must log `power menu opened` again and never `power op=off`; Back, power_state=0.
#   stage3 power screen  (USER PRESENT; refuses without network ADB alive or without the Task 6 rule) photo, then the trap's restore path is tried with the
#           picture on (am broadcast DISPLAY_ON_OFF state 0, must be delivered, property 0). prism_power_off_armed=1 only around one
#           `.PowerMenuHook --ei tile 0 --ez confirm_off true` (deleted right after): `power op=screen_off`, AT+LightSource=Off,
#           getprop com.smc.common.service.DISPLAY_ON_OFF = 1, photo dark; DPAD_DOWN: AT+LightSource=On, property 0, photo
#           bright. With the consumed-wake-key rule in the image (WAKE_RULE_MARKER; after a typed yes, since a wrong rule
#           powers off): the same armed Turn Off Screen twice more, woken by OK (DPAD_CENTER) then POWER: the framework logs
#           `picture back on by key`, no power op=off / confirm / second screen_off, power_state stays 1, property 0,
#           photo bright. Back, power_state=0. EXIT trap: a key, then the state 0 broadcast, checked by property, log and photo.
#   stage3 power timer  (USER PRESENT) refuses when a real timer is set or without the Task 6 rule (it opens the menu). Dry timers ONLY through .PowerMenuHook (General's timer row
#           clears the dry flag): `--ei timer 1 --el start_ms <now-900000+20000> --ez dry_run true`, then settings
#           prism_power_dry_run must read 1 (else abort, timer closed); a plain hook open sends UPDATE so the countdown resumes
#           from that start (20 s left); Back. Run 1: the countdown window (an overlay, seen in `dumpsys window`) logs
#           `countdown 10`..`countdown 1`, `countdown done dry_run=true`, general_timing_on_standby back to 0. Run 2: at <= 7
#           DPAD_CENTER on its Cancel: `countdown cancelled`, timer closed. Any `power op=off` or `countdown done dry_run=false` line,
#           or a new Prism pid mid-stage = FAIL and abort. Never arms. End and EXIT trap: row 0 written first, hook `--ei timer 0`
#           (`timer cmd=2`), Back, prism_power_dry_run deleted, the saved timer keys put back (or deleted), checked; Prism force-stopped.
#   stage3 power off  (USER PRESENT; asks for a typed yes: "The projector will power off. Are you next to it?") saves the light;
#           prism_power_off_armed=1 only around one `.PowerMenuHook --ei tile 2 --ez confirm_off true`; records `power op=off`,
#           `chroma: power op=off` and ShutDownService lines until adb drops; waits (bar) for the user to power on; then
#           `ChromaSmc: PoweronService running`, `boot input ... target=`, 10 minutes of MonitorService AT+Temperature lines (no gap
#           over 12 s, cw < 68 C, others < 64 C, no TEMP_WARNING), the armed key gone, the SAVED light put back (light_restore).
#           Every power stage ends on HDMI1 (general_last_channel=7, LiveTV TurnkeyUiMainActivity on top) and the saved light, compared
#           to the values saved at its start (never to fixed numbers). Temperatures: MonitorService lines through check_temps
#           (absolute limits, rise <= 3 C; after the power-on only the absolute limits). Files: $CHROMA_LOGS/projector-check/stage3-power-*/
# Known items shown as INFO, not FAIL: the TV app's blue-mute wtf (com.mediatek.wwtv.tvcenter, "mtk.intent.blue.mute"),
# the "Sending non-protected broadcast" wtfs for exactly com.ecloud.intent.EAIRPLAY_SERVER / START_DLNA from
# com.ecloud.eshare.server and com.zeasn.avscore.action.KEY_BACK from android (KNOWN_BROADCASTS), and the avc denial of find SmcService for our platform_app domain (sepolicy fix lands with the image, Task 10).
# Files: $CHROMA_LOGS/projector-check/stageN-DATE/ (logcat.txt, before/after lists, photos, table.txt)
. "$(dirname "$0")/config.sh"; cd "$CHROMA_REPO" || exit 2
PKG=org.prism.projector
SECONDS_TO_COLLECT=60
line() {
    local cols w f i b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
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
    if "Subject: JobScheduler.Concurrency" in b and "Had fewer than 16 in existence" in b:
        return "Android JobScheduler worker pool (not ours)"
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
    end = max(t for t, l in timed if start <= t <= start + 21600)  # 12-31 lines of a restart: not the end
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
    w = [(t, int(m.group(1))) for t, l in timed for m in [re.search(r"light write .* row=(\d+) .*result=ok ", l + " ")] if m]
    start = w[0][0] if w else min(t for t, l in timed)
    end = max(t for t, l in timed if start <= t <= start + 21600)  # 12-31 lines of a restart: not the end
    total, n = 0.0, 0
    for i, (t, r) in enumerate(w):
        if r in bright:
            n += 1
            total += (w[i + 1][0] if i + 1 < len(w) else end) - t
    return total, n, bool(w) and w[-1][1] in bright
def avc_known(l):
    """Known denials, not our app's: find SmcService from our platform_app domain; and binder call/transfer between
    our app and com.android.bluetooth, which this GSI runs in the zygote domain (a system label, seen 2026-12-18 in the
    General menu; SELinux is permissive on this kernel, nothing is blocked)."""
    if ("denied" in l and "{ find }" in l and "name=SmcService" in l and "platform_app" in l
            and "default_android_service" in l):
        return True
    if ("denied" in l and re.search(r"\{ (call|transfer) \}", l) is not None and "tclass=binder" in l
            and re.search(r"[st]context=u:r:zygote:s0 ", l + " ") is not None and "platform_app" in l):
        return True
    # MediaTek's TV library inside Prism (the tvconfig thread) opens /dev/mtal_media and a uevent socket, as VAVA's
    # own TV apps do; only from our platform_app domain, only these permissions (seen 2026-12-18, C42h)
    if "denied" not in l or "scontext=u:r:platform_app:" not in l:
        return False
    if "tcontext=u:object_r:mtal_device:s0 tclass=chr_file" in l and "mtal_media" in l:
        return re.search(r"\{ (open|read write|read|write|ioctl)( [a-z]+)* \}", l) is not None
    return ("tclass=netlink_kobject_uevent_socket" in l and "tcontext=u:r:platform_app:" in l
            and re.search(r"\{ (create|bind|read|setopt|getattr)( [a-z]+)* \}", l) is not None)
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
RISE_FROM=0         # the rise base: the last reading at or before this log line (0: the first reading of the run)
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
# than MAX_RISE above its first reading (RISE_FROM > 0: above the last reading at or before log line RISE_FROM, e.g.
# the one just before an HDR or 3D write; HM_HOT_WHAT names it, default HDR); else 1 with the reason in TEMPERR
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
    r=$(python3 - "$LOG" "$MAX_RISE" "$ABS_CW" "$ABS_OTHER" "${RISE_FROM:-0}" "${HM_HOT_WHAT:-HDR}" <<'PY'
import re, sys
try:
    numbered = [(i + 1, m.group(1).strip()) for i, l in enumerate(open(sys.argv[1], errors="replace").read().split("\n"))
                for m in [re.search(r"status temperatures=(\S+)", l)] if m]
    rows = [r for _, r in numbered]
    limit, abs_cw, abs_other, rise_from = int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4]), int(sys.argv[5])
    since = ""
    if rise_from > 0 and any(n <= rise_from for n, _ in numbered):
        # the base is the last reading at or before line rise_from (just before an HDR / 3D write), compared with the later ones
        rows = [[r for n, r in numbered if n <= rise_from][-1]] + [r for n, r in numbered if n > rise_from]
        since = " since the reading before the %s write" % sys.argv[6]
    rows_all = [r for _, r in numbered]
    def parse(r):
        return {k: (int(v) if re.fullmatch(r"-?\d+", v) else None) for k, v in (x.split(":") for x in r.split(","))}
    for r in rows_all:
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
                    print("%s rose from %d to %d (more than %d%s)" % (k, b, v, limit, since)); sys.exit()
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    fresh_stop     # a fresh FocusActivity: no screen or hook left over from an earlier run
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    fresh_stop     # a fresh KeystoneActivity: no screen or hook left over from an earlier run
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
LIGHT_WRITE_S=8     # one hook request must log its write within this (the slider sends at once)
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
    STAGE3_NAME=LIGHT; RESTORE_FN=light_restore_close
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
    TOP0=$(top_component); echo "$TOP0" > "$O/top-before.txt"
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
    fresh_stop     # a fresh screen: no write waiting from an earlier run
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
    light_close_screen     # closes the screen (one Back only while it is on top); nothing is waiting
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

# light_close_screen: our light screen (.LightHook) closed with one Back, only while it is on top (a second Back would leave
# whatever is under it); the saved top is started again if it stays. Writes top-after.txt for the table.
light_close_screen() {
    local i
    LIGHT_TOP=$PKG/.LightHook
    for ((i = 0; i < 2; i++)); do
        [ "$(top_component)" = "$LIGHT_TOP" ] || break
        sh_ input keyevent KEYCODE_BACK > /dev/null
        perl -e 'select(undef, undef, undef, 1.5)'
    done
    # never restart one of our own screens (a hook started without its extras could act): only another app's top
    if [ "$(top_component)" = "$LIGHT_TOP" ] && [ -n "$TOP0" ] && [ "${TOP0%%/*}" != "$PKG" ]; then
        sh_ am start -n "$TOP0" > /dev/null
        perl -e 'select(undef, undef, undef, 1.5)'
    fi
    top_component > "$O/top-after.txt"
    [ "$(cat "$O/top-after.txt")" != "$LIGHT_TOP" ] || echo "!!! the light screen is still open: run $ADB -s $CHROMA_SERIAL shell input keyevent KEYCODE_BACK"
}

# light_restore_close: the restore (strict as ever), then, only when it is verified, the light screen closed
light_restore_close() {
    light_restore; local r=$?
    [ "$RESTORE_OK" = 1 ] && light_close_screen
    return $r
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
ta = rd("top-after.txt").strip()
row("PASS" if ta and ta != "org.prism.projector/.LightHook" else "FAIL", "light screen closed", "top after: %s" % (ta or "unread"))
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known (the image's sepolicy rule removes it)" % len(avc_k))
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
    fresh_stop     # Prism Home restarted by the stop no longer covers the screen opened next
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
ok = int(n) == 8 and len(labels) == 8
print("%s  8 rows reported by the app (%s)" % ("PASS" if ok else "FAIL", n))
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
    fresh_stop     # a fresh ImageActivity (process :image): nothing left over from an earlier run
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    fresh_stop     # Prism Home restarted by the stop no longer covers the screen opened next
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
    fresh_stop     # a fresh panel: no screen left over from an earlier run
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    fresh_stop     # fresh screens, nothing left over from an earlier run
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
last = max((secs(t(l)) for l in lines if t(l) and first and first <= secs(t(l)) <= first + datetime.timedelta(hours=6)), default=None)  # 12-31 lines of a restart: not the end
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
    fresh_stop     # Prism Home restarted by the stop no longer covers the screen opened next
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    fresh_stop     # a fresh GeneralActivity: no hook undo left over from an earlier run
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
 C. Shutdown timer: choose 15 minutes, check Prism's shutdown timer starts (Prism's countdown window comes at the end)
      $ADB -s $CHROMA_SERIAL shell settings get global power_shutdown_timer_start
    then choose Close at once (the timer must stop). Never let it run out during a test.
 D. Bluetooth mouse switch (only shown with the VAVA Remote connected): on, the remote moves a pointer; off again.
MANUAL
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 about: About menu. Read-only screens (menu, update check, disclaimer, help) and one harmless write: the
# device name (Settings.Global device_name) through our hook, undone to the saved value. It never touches Bluetooth or
# the network connection (the hook leaves the Bluetooth name alone, the update screen's only network use is the OTA check, tested below), and the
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
    fresh_stop     # a fresh start: no screen left over from an earlier run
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

    line 26 "Software update screen (read only; opening it makes no request)"
    # Since the GitHub OTA screen (AboutUpdateActivity, 2026-12-17) opening the screen sends no request and logs
    # nothing: it shows the last check's verdict from the cache; only its "Check now" button checks (needs a press,
    # not done here). So the screen is checked by being on top, and by no new TCP connection / socket of our app.
    sh_ 'ls -l /system/etc/chroma/ota-pub.bin 2>&1; echo serial=$(getprop ro.chroma.ota.serial)' > "$O/ota-key.txt"
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo uid=\$(stat -c %u /proc/\$p 2>/dev/null)" > "$O/app-uid.txt"
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo pid=\$p; [ -n \"\$p\" ] && ls -l /proc/\$p/fd 2>&1" > "$O/fds-before-update.txt"
    sh_ 'cat /proc/net/tcp /proc/net/tcp6 2>&1' > "$O/net-before-update.txt"
    mark_log
    sh_ am start -n $PKG/.AboutUpdateHook > /dev/null
    sleep 1                                        # a request would be open now: our sockets and every TCP row
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo pid=\$p; [ -n \"\$p\" ] && ls -l /proc/\$p/fd 2>&1" > "$O/fds-during-update.txt"
    sh_ 'cat /proc/net/tcp /proc/net/tcp6 2>&1' > "$O/net-during-update.txt"
    local ui ut=""
    for ((ui = 0; ui < 10; ui++)); do
        ut=$(top_component); case "$ut" in *AboutUpdate*) break ;; esac
        wait_s 1 28 "Waiting for the update screen on top"
    done
    echo "$ut" > "$O/update-top.txt"
    case "$ut" in *AboutUpdate*) ;; *) abort_stage3 "the update screen did not open (top '$ut')" ;; esac
    wait_s 2 30 "Update screen on screen"
    photo update
    sh_ dumpsys package $PKG > "$O/package-dump.txt"
    sh_ "p=\$(pidof $PKG | cut -d' ' -f1); echo pid=\$p; [ -n \"\$p\" ] && ls -l /proc/\$p/fd 2>&1" > "$O/fds-update.txt"
    sh_ 'cat /proc/net/tcp /proc/net/tcp6 2>&1' > "$O/net-after-update.txt"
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
row("INFO" if unreadable else ("PASS" if not new_socks else "FAIL"), "no new socket opened in our process by opening the update screen",
    why_unreadable if unreadable else "%d socket fds before, %d after, new: %s" % (len(socks(fds0)), len(socks(fds)), sorted(new_socks) or "none"))
# OTA key and our uid (the GitHub OTA screen only checks on "Check now"; opening it must send nothing)
keytxt = rd("ota-key.txt")
ser = re.search(r"serial=(\d*)", keytxt)
has_key = bool(re.search(r"\b32\b.*ota-pub\.bin", keytxt)) and bool(ser and ser.group(1) not in ("", "0"))
um = re.search(r"uid=(\d+)", rd("app-uid.txt"))
uid = um.group(1) if um else None
def conns(t):
    # (local, remote ip:port hex, state, uid) of every TCP row; remote 0 = listening
    out = []
    for ln in t.splitlines():
        f = ln.split()
        if len(f) > 8 and re.match(r"\d+:", f[0]) and not f[2].startswith(("00000000:0000", "0" * 32 + ":0000")):
            out.append((f[1], f[2], f[3], f[7]))
    return out
def ours(t):
    return [c for c in conns(t) if uid and c[3] == uid and c[2] != "0A"]
before = set(ours(rd("net-before-update.txt")))
new1 = sorted((set(ours(rd("net-during-update.txt"))) | set(ours(rd("net-after-update.txt")))) - before)
top = rd("update-top.txt").strip()
row("PASS" if "AboutUpdate" in top else "FAIL", "Software update screen opens (top activity)", top or "not read")
row("INFO", "OTA key in the image (ota-pub.bin 32 bytes + ro.chroma.ota.serial)", "yes" if has_key else "no: every check ends FAILED with no request")
row("INFO" if unreadable or not uid else ("PASS" if not new1 else "FAIL"),
    "opening the update screen sends no request (no new TCP connection of our app)",
    "uid unknown or fd list not readable" if unreadable or not uid else "new connections: %s" % (new1 or "none"))
chk = re.findall(r"ota screen: check result=.*", log)
row("PASS" if not chk else "FAIL", "opening the update screen runs no check (no 'ota screen: check result=' line)", "; ".join(chk) or "none")
row("INFO", "Check now, its 60 s cool-down, GitHub hosts only, no request on a metered network or in standby",
    "need a button press and the network (not read only); rules of OtaCheckJob/OtaSchedule/OtaHttp, covered by their unit tests")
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
# fresh_stop: force-stop our app for a fresh screen. When our Home was on top, the system starts HOME again at once
# (BootHomeActivity forwards to HomeActivity ~0.3 s later) and that Home covers a hook started right after (stage3 image,
# 2026-12-18: 'the image screen did not open'): then wait, at most 5 s, for our Home to be back before going on.
fresh_stop() {
    local top i
    top=$(top_component)
    sh_ am force-stop $PKG > /dev/null
    case "$top" in "$PKG/.HomeActivity"|"$PKG/.BootHomeActivity") ;; *) return 0 ;; esac
    for ((i = 0; i < 10; i++)); do
        perl -e 'select(undef, undef, undef, 0.5)'
        [ "$(top_component)" = "$PKG/.HomeActivity" ] && return 0
    done
    return 0
}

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

# inputs_stop_log: kills and reaps the background logcat ($LP, global), so an abort leaves no orphan adb logcat
inputs_stop_log() { [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; LP=; }; return 0; }
inputs_exit() { inputs_vava_close; local r=$?; inputs_stop_log; return $r; }

stage3_inputs_vava() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    # bar, BAR, A, O are not `local`: the EXIT trap runs after this function has returned on some paths and must still see them.
    local top0 last0 top1 last1 i rc=0
    LP=
    A="$ADB -s $CHROMA_SERIAL"; bar=0
    # BAR is the SHORT component form `dumpsys activity` prints (pkg/.sub.Class), not the full class name; a mismatch below prints the observed top.
    BAR=com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity
    O=${CHROMA_INPUTS_DIR:-$CHROMA_WORK/inputs}/stage3-inputs-vava-$(date +%Y%m%d-%H%M%S)   # pictures stay out of the repository
    mkdir -p "$O"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    top0=$(top_component); last0=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top0" "$last0" > "$O/before.txt"
    # Whatever stops the run while VAVA's bar is open: close it with one Back (the bar is its own task, so one Back is all it needs).
    trap inputs_exit EXIT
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
    inputs_protected "$O/vava-bar.png" > /dev/null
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
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; LP=; }
    top1=$(top_component); last1=$(sh_ settings get global general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top1" "$last1" > "$O/after.txt"
    python3 -I - "$O/vava-bar.png" > "$O/table.txt" <<'PY'
import os, struct, sys
if not os.path.isfile(sys.argv[1]) or os.path.getsize(sys.argv[1]) == 0:
    if os.path.isfile(sys.argv[1] + ".protected"):
        print("INFO  " + open(sys.argv[1] + ".protected").read().strip())
        sys.exit(0)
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
    if grep -q "InputsPanelActivity" "$O/resolve.txt"; then echo "PASS  VIEW_INPUTS resolves to LiveTV's InputsPanelActivity ($(grep -m1 -o 'priority=[0-9-]*' "$O/resolve.txt"), $(grep -m1 -o 'launchMode=[A-Z_]*' "$O/resolve.txt"))" >> "$O/table.txt"
    elif grep -q "name=org.prism.projector.Inputs" "$O/resolve.txt"; then echo "PASS  VIEW_INPUTS resolves to our input bar ($(grep -m1 -o 'priority=[0-9-]*' "$O/resolve.txt")): Task 7 is installed" >> "$O/table.txt"
    else echo "FAIL  VIEW_INPUTS resolves to neither LiveTV's InputsPanelActivity nor our bar" >> "$O/table.txt"; rc=1; fi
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
    inputs_protected "$1"
}

# inputs_protected FILE: after a screencap that gave no picture, say whether the frame buffer is protected (live HDMI video):
# FILE.protected holds the camera command, and inputs rows report INFO instead of FAIL
inputs_protected() {
    [ -s "$1" ] && return 0
    if $A logcat -d -s SurfaceFlinger:W 2>/dev/null | grep -q "FB is protected"; then
        echo "screen protected (live HDMI video); photo with the camera instead: bash $CHROMA_REPO/tools/screen-photo.sh ${1%.png}.jpg" > "$1.protected"
        echo "INFO: $(cat "$1.protected")"
    fi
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
    local top0 last0 top1 last1 i rc=0 OURS VAVA
    LP=
    A="$ADB -s $CHROMA_SERIAL"; bar=0
    OURS=org.prism.projector/.InputsActivity
    VAVA=com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity
    BAR=$OURS
    local D=${CHROMA_INPUTS_DIR:-$CHROMA_WORK/inputs}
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
    trap inputs_exit EXIT       # whichever bar is on top (BAR) gets one Back; loud NOT RESTORED if it stays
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
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; LP=; }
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
def lit(px):
    """Prism's focused glass tile: a neutral grey fill (65,65,68 on the device; plain tiles 31,31,35)."""
    r, g, b = px
    return 50 <= r <= 110 and 50 <= g <= 110 and 50 <= b <= 115 and max(r, g, b) - min(r, g, b) <= 12
def focused_tile(name):
    """Indexes (0-4) of the bar tiles drawn lit (Prism's glass focus), read at the middle of each tile; None when no
    picture. Tiles start at x=290 every 272 px; y=905 is below the icon and above the name."""
    im = png(name)
    if not im or im[2] is None or (im[0], im[1]) != (1920, 1080):
        return None
    hit = [k for k in range(5) if lit(im[2](415 + 272 * k, 905))]
    return hit

# 1. the app and the intent
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "org.prism.projector missing")
res = rd("resolve.txt")
ok = re.search(r"name=org\.prism\.projector\.Inputs(Bar|Activity)\b", res) is not None and "InputsPanelActivity" not in res
row("PASS" if ok else "FAIL", "VIEW_INPUTS resolves to our bar (alias .InputsBar enabled, priority 1 against LiveTV's 0)",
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
    prot = os.path.join(O, name + ".protected")
    if not im and os.path.isfile(prot):
        row("INFO", what + " is a 1920x1080 PNG", open(prot).read().strip())
        continue
    row("PASS" if good else "FAIL", what + " is a 1920x1080 PNG", "%s" % (("%dx%d" % im[:2]) if im else "missing or not a PNG"))
f1, f2 = focused_tile("ours-bar.png"), focused_tile("ours-bar-focus.png")
for f, want, name, what in ((f1, [0], "ours-bar.png", "tile 1 when opened"), (f2, [2], "ours-bar-focus.png", "tile 3 after DPAD_RIGHT x2")):
    if not png(name) and os.path.isfile(os.path.join(O, name + ".protected")):
        row("INFO", "focus (lit glass tile) on " + what + " (pixels)", "no picture (screen protected); photo it with the camera")
    else:
        row("PASS" if f == want else "FAIL", "focus (lit glass tile) on " + what + " (pixels)", "tiles with the box: %s" % f)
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
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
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
    end = max(t for t, l in timed if start <= t <= start + 21600)  # 12-31 lines of a restart: not the end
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

# ---------------------------------------------------------------------------------------------------------------
# stage3 inputs switch (Task 5): OUR bar's switch path, one input at a time: HDMI1 -> HDMI2 -> back to what was found
# ---------------------------------------------------------------------------------------------------------------
# sw_row RESULT NAME DETAIL: one table row (the python tail prints them with the log checks)
sw_row() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$O/rows.tsv"; }

# sw_playing: the input id (HWn) the TV session plays, read from `dumpsys tv_input`'s sessionStateMap section; empty when the
# TV app is not up or the section names no input (the format is not known from a device yet: callers then report INFO, not PASS).
sw_playing() {
    sh_ dumpsys tv_input | tee "$O/tv_input-last.txt" | awk '/^  sessionStateMap:/{f=1;next} /^  [a-zA-Z]/{f=0} f' \
        | grep -o '/HW[0-9]' | head -1 | cut -c2-
}

# sw_mark / sw_wait_new REGEX [SECONDS]: log lines newer than the mark (the live logcat capture)
sw_mark() { SWMARK=$(wc -l 2>/dev/null < "$O/logcat.txt" | tr -d ' '); SWMARK=${SWMARK:-0}; }
sw_new() { tail -n +$((SWMARK + 1)) "$O/logcat.txt" 2>/dev/null; }
sw_wait_new() {
    local i n=$(( ${2:-6} * 2 ))
    for ((i = 0; i < n; i++)); do
        sw_new | grep -q -E "$1" && return 0
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    return 1
}

# sw_restore: the EXIT trap and the normal end (once). Puts the input and general_last_channel back, checks, loud NOT RESTORED.
sw_restore() {
    [ "$swstate" = 1 ] && [ "$swwrote" = 1 ] || return 0
    swstate=2
    local bad= last now top n
    if [ "$top0" = "$TV" ]; then
        n=$play0
        case "$n" in HW7) n=7 ;; HW6) n=6 ;; HW5) n=5 ;; HW2) n=2 ;; *) n=$last0 ;; esac
        case "$n" in
            7|6|5|2) sh_ am start -n $PKG/.InputsActivity --ei showSourceId "$n" >/dev/null ;;
            *) bad="$bad the saved input is not one of HDMI 1-3/AV (playing='$play0' last='$last0'): nothing to switch back to;" ;;
        esac
    else
        [ "$(top_component)" = "$TV" ] && sh_ input keyevent HOME
    fi
    perl -e 'select(undef, undef, undef, 3)'
    if [ -n "$last0" ] && [ "$last0" != null ]; then sh_ settings put global general_last_channel "$last0"
    else sh_ settings delete global general_last_channel; fi
    perl -e 'select(undef, undef, undef, 1.5)'
    last=$(sh_ settings get global general_last_channel); top=$(top_component)
    [ "$last" = "${last0:-null}" ] || bad="$bad general_last_channel is '$last', was '${last0:-null}';"
    [ "$top" = "$top0" ] || bad="$bad top is '$top', was '$top0';"
    printf 'top=%s\ngeneral_last_channel=%s\n' "$top" "$last" > "$O/after.txt"
    if [ -n "$bad" ]; then
        echo
        echo "!!! NOT RESTORED:$bad"
        echo "!!! run: $A shell settings $([ -n "$last0" ] && [ "$last0" != null ] && echo "put global general_last_channel $last0" || echo "delete global general_last_channel")"
        case "$play0" in HW7|HW6|HW5|HW2) echo "!!! and: $A shell am start -n $PKG/.InputsActivity --ei showSourceId ${play0#HW}  (then the settings command again)" ;; esac
        [ "$top0" = "$TV" ] || echo "!!! and: $A shell input keyevent HOME   (the projector was on '$top0')"
        swbad=1
        [ "${swtry:-0}" = 0 ] && swstate=1       # the EXIT trap repeats it once
        swtry=1
        return 1
    fi
    swbad=0; swstate=3
}

sw_exit() { sw_restore; local r=$?; inputs_stop_log; return $r; }

stage3_inputs_switch() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    # not `local`: the EXIT trap runs after this function has returned on some paths and must still see them.
    local i rc=0 N1 N2 s
    LP=
    A="$ADB -s $CHROMA_SERIAL"; bar=0; swstate=0; swbad=0; swtry=0; swwrote=0
    TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
    local D=${CHROMA_INPUTS_DIR:-$CHROMA_WORK/inputs}
    O=$D/stage3-inputs-switch-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"; : > "$O/rows.tsv"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }

    line 3 "Reading the state before"
    top0=$(top_component); last0=$(sh_ settings get global general_last_channel); [ "$last0" = null ] && last0=
    play0=$(sw_playing)
    printf 'top=%s\ngeneral_last_channel=%s\nplaying=%s\n' "$top0" "${last0:-null}" "$play0" > "$O/before.txt"
    cp "$O/tv_input-last.txt" "$O/tv_input-before.txt" 2>/dev/null
    if [ -z "$top0" ] || ! sh_ dumpsys power | grep -q 'mWakefulness=Awake'; then
        line 100 "not started: the projector is asleep or its top activity cannot be read (top='$top0'); put it on an input or the home screen first"; echo; exit 2
    fi
    case "$top0" in */.nav.inputpanel.InputsPanelActivity|org.prism.projector/.InputsActivity|org.prism.projector/.InputsBar|org.prism.projector/.InputsHook)
        line 100 "not started: an input bar is open ($top0); close it first"; echo; exit 2 ;; esac
    sh_ pm path $PKG > "$O/pm-path.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    # HDMI 1 then HDMI 2; when the TV app is already on HDMI 1 a pick of 7 would only close (VAVA: not needed), so go 2 then 1
    N1=7; N2=6
    if [ "$top0" = "$TV" ] && { [ "$last0" = 7 ] || [ "$play0" = HW7 ]; }; then N1=6; N2=7; fi
    swstate=1
    trap sw_exit EXIT
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt") &
    LP=$!
    sw_mark

    # one input: checks after a switch to input $1 (HWn); $2 = file stem of the screencap
    sw_after() {
        local n=$1 stem=$2 hw p t
        hw=HW$n
        if sw_wait_new "inputs switch n=$n target=[^ ]*/$hw decision=SWITCH result=ok" 8; then sw_row PASS "$stem: log 'decision=SWITCH result=ok' for $hw" "ok"
        else sw_row FAIL "$stem: log 'decision=SWITCH result=ok' for $hw" "$(sw_new | grep 'inputs ' | tail -2 | tr '\n' ' ')"; fi
        s=$(sh_ settings get global general_last_channel)
        sw_row "$([ "$s" = "$n" ] && echo PASS || echo FAIL)" "$stem: general_last_channel = $n" "$s"
        if inputs_wait_top "$TV" 5; then sw_row PASS "$stem: TurnkeyUiMainActivity on top within 5 s" "$TV"
        else sw_row FAIL "$stem: TurnkeyUiMainActivity on top within 5 s" "top is '$(top_component)'"; fi
        perl -e 'select(undef, undef, undef, 2.5)'
        p=$(sw_playing); cp "$O/tv_input-last.txt" "$O/tv_input-$stem.txt" 2>/dev/null
        if [ -n "$p" ]; then sw_row "$([ "$p" = "$hw" ] && echo PASS || echo FAIL)" "$stem: dumpsys tv_input session on $hw" "$p"
        else sw_row INFO "$stem: dumpsys tv_input session on $hw" "no input id read from sessionStateMap; look at tv_input-$stem.txt and the screencap"; fi
        inputs_cap "$O/$stem.png"
        if [ ! -s "$O/$stem.png" ] && [ -s "$O/$stem.png.protected" ]; then sw_row INFO "$stem: screencap taken" "$(cat "$O/$stem.png.protected")"
        else sw_row "$([ -s "$O/$stem.png" ] && echo PASS || echo FAIL)" "$stem: screencap taken" "$stem.png"; fi
    }

    line 12 "Step 1: our hook, pick $N1 (the OK path)"
    sw_mark
    swwrote=1       # from here a switch may have been written: the restore runs
    sh_ am start -n $PKG/.InputsHook --ei pick $N1 --ez force true > "$O/am-step1.txt"
    sw_after $N1 step1-pick-$N1

    line 36 "Step 2: showSourceId $N2 to our bar by component (the caller path; the bar must not show)"
    sw_mark
    sh_ am start -n $PKG/.InputsActivity --ei showSourceId $N2 > "$O/am-step2.txt"
    sw_after $N2 step2-showSourceId-$N2
    if sw_new | grep -q "inputs bar opened"; then sw_row FAIL "step 2: the bar did not show" "'inputs bar opened' logged"
    else sw_row PASS "step 2: the bar did not show" "no 'inputs bar opened' line"; fi

    line 58 "Step 4: same input again ($N2): must only close"
    sw_mark
    sh_ am start -n $PKG/.InputsHook --ei pick $N2 > "$O/am-step4.txt"
    if sw_wait_new "inputs switch n=$N2 target=null decision=CLOSE_ONLY result=ok" 6; then sw_row PASS "step 4: decision=CLOSE_ONLY" "ok"
    else sw_row FAIL "step 4: decision=CLOSE_ONLY" "$(sw_new | grep 'inputs ' | tail -2 | tr '\n' ' ')"; fi
    perl -e 'select(undef, undef, undef, 2)'
    sw_new | grep -q "decision=SWITCH" && sw_row FAIL "step 4: nothing switched or written" "a SWITCH was logged" || sw_row PASS "step 4: nothing switched or written" "no SWITCH line"
    s=$(sh_ settings get global general_last_channel)
    sw_row "$([ "$s" = "$N2" ] && echo PASS || echo FAIL)" "step 4: general_last_channel still $N2" "$s"
    sw_row "$([ "$(top_component)" = "$TV" ] && echo PASS || echo FAIL)" "step 4: TV app still on top" "$(top_component)"

    line 72 "Step 3: switching back"
    sw_mark
    sw_restore || rc=1
    if [ "$swbad" = 0 ]; then
        sw_row PASS "step 3: top activity as before" "$top0"
        sw_row PASS "step 3: general_last_channel as before" "${last0:-null}"
        if [ -n "$play0" ]; then sw_row PASS "step 3: the saved input is back" "$play0"
        else sw_row INFO "step 3: the saved input is back" "playing input unknown before (home or unreadable): only general_last_channel and the top activity were checked"; fi
        p=$(sw_playing)
        [ -n "$p" ] && [ -n "$play0" ] && sw_row "$([ "$p" = "$play0" ] && echo PASS || echo FAIL)" "step 3: dumpsys tv_input session as before" "$play0 -> $p"
        inputs_cap "$O/step3-back.png"
    else
        sw_row FAIL "step 3: restored" "NOT RESTORED (see the loud message above)"; rc=1
    fi

    line 90 "Reading the state after"
    perl -e 'select(undef, undef, undef, 6)'      # the temperature poll runs every 5 s: the log must reach past the last step
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; LP=; }
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"

    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = [tuple(l.split("\t", 2)) for l in rd("rows.tsv").splitlines() if l.count("\t") >= 2]
def row(result, name, detail):
    rows.append((result, name, detail))
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "org.prism.projector missing")
# only the inputs the stage is allowed to switch to (the two test inputs and, for the restore, the saved one: HDMI 1-3 / AV)
sw = re.findall(r"Prism: inputs switch n=(-?\d+) target=(\S+) decision=(\w+) result=(\w+)", log)
bef = dict(l.split("=", 1) for l in rd("before.txt").splitlines() if "=" in l)
saved = bef.get("playing") or ("HW" + bef["general_last_channel"] if bef.get("general_last_channel", "").isdigit() else "")
allowed = {"HW7", "HW6", saved} - {""}
badt = [s for s in sw if s[2] == "SWITCH" and s[1].rsplit("/", 1)[-1] not in allowed]
row("PASS" if not badt else "FAIL", "only HW7, HW6 and the saved input (%s) were switched to" % (saved or "none"), "%d decisions: %s" % (len(sw), "; ".join("n=%s %s" % (s[0], s[2]) for s in sw)) if not badt else str(badt))
err = [s for s in sw if s[3] != "ok"]
row("PASS" if not err else "FAIL", "every decision logged result=ok", "none failed" if not err else str(err))
wr = [l for l in log.splitlines() if "Prism: inputs write" in l or "inputs start failed" in l]
row("PASS" if not wr else "FAIL", "no refused write or failed start", wr[0][:160] if wr else "none")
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
avc = [l for l in log.splitlines() if "avc:" in l and "prism.projector" in l]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming org.prism.projector", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
timed = [(logtime(l), l) for l in log.splitlines()]
timed = [(t, l) for t, l in timed if t is not None]
start = next((t for t, l in timed if "Prism: inputs switch" in l), None)
if start is None or not timed:
    row("FAIL", "MonitorService temperature lines keep arriving", "no switch line to start from")
else:
    end = max(t for t, l in timed if start <= t <= start + 21600)  # 12-31 lines of a restart: not the end
    reads = sorted(t for t, l in timed if re.search(r"temperature info: AT\+Temperature#", l) and t >= start)
    edges = [start] + reads + [end]
    gap = max(y - x for x, y in zip(edges, edges[1:]))
    row("PASS" if len(reads) >= 3 and gap <= 12 else "FAIL", "MonitorService temperature lines keep arriving",
        "%d lines in %.0f s, largest gap %.1f s (max 12, >= 3 lines)" % (len(reads), end - start, gap))
row("INFO", "side-by-side (manual)", "open each bar (ours: am start -n org.prism.projector/.InputsActivity; VAVA's: am start -n com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity), press OK on HDMI 2 in each, compare banner and no-signal screen, then switch back")
fails = sum(1 for r in rows if r[0] == "FAIL")
for r in rows:
    print("%-5s %s: %s" % r)
print("\nSTAGE3 INPUTS SWITCH %s (%d FAIL, files in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 -I - "$O" > "$O/table.txt"
    [ $? = 0 ] || rc=1
    [ "$swbad" = 0 ] || rc=1
    line 100 "stage3 inputs switch: $([ $rc = 0 ] && echo PASS || echo FAIL), files in $O"; echo
    cat "$O/table.txt"
    echo "Switched only: $N1 (HDMI $([ $N1 = 7 ] && echo 1 || echo 2)) then $N2, then back to what was found. No light, power or factory call was made."
    return $rc
}

# stage3 inputs callers (Task 7): every caller of the input bar reaches OUR bar. One caller at a time, back to the saved input after each.
# ---------------------------------------------------------------------------------------------------------------
# cb_bar_now: which bar is on top (ours|vava|none)
cb_bar_now() {
    case "$(top_component)" in
        # dumpsys names the record by the component that was started: .InputsActivity (am start -n), or the
        # alias .InputsBar (VIEW_INPUTS: source key, F2, SmcService) / .InputsHook; all three are our bar
        org.prism.projector/.InputsActivity|org.prism.projector/.InputsBar|org.prism.projector/.InputsHook) echo ours ;;
        */.nav.inputpanel.InputsPanelActivity) echo vava ;;
        *) echo none ;;
    esac
}

# cb_close: Back (twice at most) until no bar is on top; 0 when closed
cb_close() {
    local i
    for ((i = 0; i < 2; i++)); do
        [ "$(cb_bar_now)" = none ] && return 0
        sh_ input keyevent KEYCODE_BACK >/dev/null
        perl -e 'select(undef, undef, undef, 1.5)'
    done
    [ "$(cb_bar_now)" = none ]
}

# cb_back: after a switch, back to the saved input (Task 5's way: showSourceId by component) or HOME; the full check is sw_restore at the end
cb_back() {
    local n
    case "$play0" in HW7) n=7 ;; HW6) n=6 ;; HW5) n=5 ;; HW2) n=2 ;; *) n=$last0 ;; esac
    if [ "$top0" = "$TV" ]; then
        case "$n" in
            7|6|5|2) sw_mark; sh_ am start -n $PKG/.InputsActivity --ei showSourceId "$n" >/dev/null
                     sw_wait_new "inputs switch n=$n .*result=" 3 ;;       # polls the log up to 3 s (CLOSE_ONLY when it is already on it)
        esac
    else
        [ "$(top_component)" = "$TV" ] && sh_ input keyevent HOME
    fi
    perl -e 'select(undef, undef, undef, 1.5)'
}

# cb_home: the home screen first, so that "HDMI 2 again" is not the playing input with the TV app on top (that only closes)
cb_home() {
    CBHOME=0
    if [ "$(top_component)" = "$TV" ] || [ "$(cb_bar_now)" != none ]; then
        sh_ input keyevent HOME >/dev/null; CBHOME=1
        perl -e 'select(undef, undef, undef, 2)'
    fi
}

# cb_key NAME KEYCODE: the source key path; the row says which bar answered
cb_key() {
    local who=none i
    sw_mark
    sh_ input keyevent "$2" >/dev/null
    for ((i = 0; i < 12; i++)); do
        who=$(cb_bar_now); [ "$who" != none ] && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    if [ "$who" = ours ] && sw_wait_new "Prism: inputs bar opened" 3; then
        sw_row PASS "source key $1: our bar opened ('inputs bar opened' logged)" "$(sw_new | grep -m1 'inputs bar opened' | sed 's/.*Prism: //')"
    elif [ "$who" = vava ]; then
        if [ "${CHROMA_INPUTS_LIVETV_HOOK:-1}" = 0 ]; then
            sw_row INFO "source key $1: VAVA's bar opened" "LiveTV's setPackage still reaches only LiveTV's bar (CHROMA_INPUTS_LIVETV_HOOK=0: the LiveTV compat hook is not installed)"
        else
            sw_row FAIL "source key $1: our bar opened" "VAVA's InputsPanelActivity opened: the LiveTV hook that drops setPackage is missing or not active"
        fi
    elif [ "$who" = ours ]; then
        sw_row FAIL "source key $1: our bar on top but no 'inputs bar opened' log" "top is our InputsActivity, log line missing"
    else
        sw_row FAIL "source key $1: a bar opened" "no bar on top after 6 s: top is '$(top_component)'"
    fi
    if cb_close; then sw_row PASS "source key $1: Back closed the bar" "top $(top_component)"
    else sw_row FAIL "source key $1: Back closed the bar" "a bar is still open: $(cb_bar_now)"; fi
    perl -e 'select(undef, undef, undef, 1)'
}

# cb_switch6 NAME: after a caller was started: our decision=SWITCH n=6, no bar shown, general_last_channel 6, TV app on top
cb_switch6() {
    local s
    if sw_wait_new "inputs switch n=6 target=[^ ]*/HW6 decision=SWITCH result=ok" 8; then sw_row PASS "$1: our log 'n=6 decision=SWITCH result=ok'" "ok"
    else sw_row FAIL "$1: our log 'n=6 decision=SWITCH result=ok'" "$(sw_new | grep -E 'inputs |InputsPanelActivity' | tail -2 | tr '\n' ' ' | cut -c1-200)"; fi
    s=$(sh_ settings get global general_last_channel)
    sw_row "$([ "$s" = 6 ] && echo PASS || echo FAIL)" "$1: general_last_channel = 6" "$s"
    if inputs_wait_top "$TV" 5; then sw_row PASS "$1: TurnkeyUiMainActivity on top within 5 s" "$TV"
    else sw_row FAIL "$1: TurnkeyUiMainActivity on top within 5 s" "top is '$(top_component)'"; fi
    if sw_new | grep -q "inputs bar opened"; then sw_row FAIL "$1: the bar did not show" "'inputs bar opened' logged"
    else sw_row PASS "$1: the bar did not show" "no 'inputs bar opened' line"; fi
}

stage3_inputs_callers() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    # not `local`: the EXIT trap runs after this function has returned on some paths and must still see them.
    local i rc=0 hit x y p
    LP=
    A="$ADB -s $CHROMA_SERIAL"; bar=0; swstate=0; swbad=0; swtry=0; swwrote=0
    TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
    local D=${CHROMA_INPUTS_DIR:-$CHROMA_WORK/inputs}
    O=$D/stage3-inputs-callers-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"; : > "$O/rows.tsv"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }

    line 3 "Reading the state before"
    top0=$(top_component); last0=$(sh_ settings get global general_last_channel); [ "$last0" = null ] && last0=
    play0=$(sw_playing)
    printf 'top=%s\ngeneral_last_channel=%s\nplaying=%s\ngeneral_auto_change_signal=%s\n' "$top0" "${last0:-null}" "$play0" "$(sh_ settings get global general_auto_change_signal)" > "$O/before.txt"
    cp "$O/tv_input-last.txt" "$O/tv_input-before.txt" 2>/dev/null
    if [ -z "$top0" ] || ! sh_ dumpsys power | grep -q 'mWakefulness=Awake'; then
        line 100 "not started: the projector is asleep or its top activity cannot be read (top='$top0'); put it on an input or the home screen first"; echo; exit 2
    fi
    case "$top0" in */.nav.inputpanel.InputsPanelActivity|org.prism.projector/.InputsActivity|org.prism.projector/.InputsBar|org.prism.projector/.InputsHook)
        line 100 "not started: an input bar is open ($top0); close it first"; echo; exit 2 ;; esac
    sh_ pm path $PKG > "$O/pm-path.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    swstate=1
    trap sw_exit EXIT
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$O/logcat.txt") &
    LP=$!
    sw_mark

    line 8 "Read only: resolve-activity (who answers VIEW_INPUTS), auto-switch setting"
    sh_ cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS > "$O/resolve.txt"
    sh_ cmd package query-activities -a com.android.tv.action.VIEW_INPUTS > "$O/query-activities.txt"
    sh_ cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS -p com.mediatek.wwtv.tvcenter > "$O/resolve-livetv-package.txt"
    sh_ settings get global general_auto_change_signal > "$O/auto-change-signal.txt"

    line 14 "Caller 1: the source key (KEYCODE_TV_DATA_SERVICE, then KEYCODE_F2)"
    cb_home
    cb_key KEYCODE_TV_DATA_SERVICE KEYCODE_TV_DATA_SERVICE
    cb_key KEYCODE_F2 KEYCODE_F2

    line 34 "Caller 2: the launcher tile HDMI 2 (found by uiautomator, never blind)"
    cb_home
    [ "$CBHOME" = 1 ] || sh_ input keyevent HOME >/dev/null      # cb_home already pressed HOME when it had to
    perl -e 'select(undef, undef, undef, 2.5)'
    inputs_cap "$O/launcher.png"
    sh_ uiautomator dump /sdcard/chroma-callers-ui.xml >/dev/null
    sh_ cat /sdcard/chroma-callers-ui.xml > "$O/launcher-ui.xml"; sh_ rm -f /sdcard/chroma-callers-ui.xml
    hit=$(python3 -I - "$O/launcher-ui.xml" <<'PY'
import re, sys
try:
    x = open(sys.argv[1], errors="replace").read()
except OSError:
    sys.exit(0)
for m in re.finditer(r"<node\b[^>]*>", x):
    n = m.group(0)
    ts = [v.strip() for v in re.findall(r'\b(?:text|content-desc)="([^"]*)"', n)]
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if b and "HDMI 2" in ts and 'clickable="true"' in n:
        a = list(map(int, b.groups()))
        # never a container: smaller than half the 1920x1080 screen in both directions
        if a[2] - a[0] < 960 and a[3] - a[1] < 540:
            print("%d %d" % ((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)); break
PY
)
    if [ -n "$hit" ]; then
        x=${hit% *}; y=${hit#* }
        sw_mark; swwrote=1
        sh_ input tap "$x" "$y" >/dev/null
        sw_row INFO "launcher: tapped the HDMI 2 tile at $x,$y (launcher.png, launcher-ui.xml)" "$(top_component)"
        cb_switch6 "launcher tile HDMI 2"
        cb_back
    else
        sw_row INFO "launcher tile HDMI 2" "no clickable node with text/content-desc exactly 'HDMI 2' (smaller than half the screen) in launcher-ui.xml (the home may be Projectivy or a tile without text): look at launcher.png, press OK on the HDMI 2 tile by hand and read 'adb logcat -d | grep \"inputs switch n=6\"'"
    fi

    line 52 "Caller 3: VavaMenu card HDMI 2: gone"
    sw_row INFO "VavaMenu card HDMI 2" "VavaMenu is no longer in the image (its input cards are gone); nothing started"

    line 68 "Callers that adb cannot start: resolve-activity"
    # SmcHdmiManager.jumpToInputSource, MonitorService auto-switch and Launcher6 openTvSource send the action without a package.
    if grep -qE "name=org\.prism\.projector\.Inputs(Bar|Activity)" "$O/resolve.txt" && ! grep -q "InputsPanelActivity" "$O/resolve.txt"; then
        sw_row PASS "VIEW_INPUTS (no package) resolves to our bar: SmcHdmiManager.jumpToInputSource, SmcService auto-switch, Launcher6" "$(grep -m1 -o 'priority=-\?[0-9]*' "$O/resolve.txt")"
    else
        sw_row FAIL "VIEW_INPUTS (no package) resolves to our bar" "$(grep -m1 -E '^\s*name=' "$O/resolve.txt")"
    fi
    i=$(grep -c "InputsPanelActivity" "$O/query-activities.txt")
    sw_row "$([ "$i" -ge 1 ] && echo PASS || echo INFO)" "LiveTV's own bar is still installed as the fallback if Prism is missing" "$i match(es) in query-activities.txt"
    sw_row INFO "VIEW_INPUTS with setPackage=LiveTV (source key, TV menu 'source')" "resolve alone names $(grep -m1 -E '^\s*name=' "$O/resolve-livetv-package.txt" | tr -d ' '); the real path is the source key above, which needs the LiveTV compat hook"
    sw_row INFO "general_auto_change_signal (read only, never changed)" "$(cat "$O/auto-change-signal.txt")"

    line 76 "Switching back to what was found"
    sw_mark
    sw_restore || rc=1
    if [ "$swbad" = 0 ]; then
        sw_row PASS "top activity as before" "$top0"
        sw_row PASS "general_last_channel as before" "${last0:-null}"
        p=$(sw_playing)
        if [ -n "$play0" ]; then sw_row "$([ "$p" = "$play0" ] && echo PASS || echo FAIL)" "dumpsys tv_input session as before" "$play0 -> $p"; fi
        inputs_cap "$O/after.png"
        p=$(sh_ settings get global general_last_channel)
        [ "$p" = 7 ] || sw_row WARN "projector not on HDMI1 at the end" "was ${last0:-null} at start; general_last_channel is now $p (restored to what was saved, as designed)"
    else
        sw_row FAIL "restored" "NOT RESTORED (see the loud message above)"; rc=1
    fi

    line 90 "Reading the state after"
    perl -e 'select(undef, undef, undef, 6)'
    [ -n "$LP" ] && { kill "$LP" 2>/dev/null; wait "$LP" 2>/dev/null; LP=; }
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"

    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = [tuple(l.split("\t", 2)) for l in rd("rows.tsv").splitlines() if l.count("\t") >= 2]
def row(result, name, detail):
    rows.append((result, name, detail))
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "org.prism.projector missing")
hook = os.environ.get("CHROMA_INPUTS_LIVETV_HOOK", "1")
# Task 7 step 6: no start of LiveTV's own InputsPanelActivity during the stage
pan = [l for l in log.splitlines() if re.search(r"START u0 .*InputsPanelActivity", l)]
if not pan:
    row("PASS", "no start of LiveTV's InputsPanelActivity during the stage", "none")
elif hook == "0":
    row("INFO", "LiveTV's InputsPanelActivity started %d time(s) (expected: the source key without the LiveTV hook)" % len(pan), pan[0][:160])
else:
    row("FAIL", "no start of LiveTV's InputsPanelActivity during the stage", "%d, first: %s" % (len(pan), pan[0][:160]))
# only HW6 and the saved input may be switched to
sw = re.findall(r"Prism: inputs switch n=(-?\d+) target=(\S+) decision=(\w+) result=(\w+)", log)
bef = dict(l.split("=", 1) for l in rd("before.txt").splitlines() if "=" in l)
saved = bef.get("playing") or ("HW" + bef["general_last_channel"] if bef.get("general_last_channel", "").isdigit() else "")
allowed = {"HW6", saved} - {""}
badt = [s for s in sw if s[2] == "SWITCH" and s[1].rsplit("/", 1)[-1] not in allowed]
row("PASS" if not badt else "FAIL", "only HW6 and the saved input (%s) were switched to" % (saved or "none"), "%d decisions: %s" % (len(sw), "; ".join("n=%s %s" % (s[0], s[2]) for s in sw)) if not badt else str(badt))
err = [s for s in sw if s[3] != "ok"]
row("PASS" if not err else "FAIL", "every decision logged result=ok", "none failed" if not err else str(err))
wr = [l for l in log.splitlines() if "Prism: inputs write" in l or "inputs start failed" in l]
row("PASS" if not wr else "FAIL", "no refused write or failed start", wr[0][:160] if wr else "none")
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
avc = [l for l in log.splitlines() if "avc:" in l and "prism.projector" in l]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image (Task 10)" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming org.prism.projector", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
timed = [(logtime(l), l) for l in log.splitlines()]
timed = [(t, l) for t, l in timed if t is not None]
start = next((t for t, l in timed if "Prism: inputs " in l), timed[0][0] if timed else None)
if start is None or not timed:
    row("FAIL", "MonitorService temperature lines keep arriving", "no log lines")
else:
    end = max(t for t, l in timed if start <= t <= start + 21600)  # 12-31 lines of a restart: not the end
    reads = sorted(t for t, l in timed if re.search(r"temperature info: AT\+Temperature#", l) and t >= start)
    edges = [start] + reads + [end]
    gap = max(y - x for x, y in zip(edges, edges[1:]))
    row("PASS" if len(reads) >= 3 and gap <= 12 else "FAIL", "MonitorService temperature lines keep arriving",
        "%d lines in %.0f s, largest gap %.1f s (max 12, >= 3 lines)" % (len(reads), end - start, gap))
row("INFO", "manual: auto-switch on plug-in", "switch auto-switch on in Prism General (undo after), plug an HDMI device: SmcService MonitorService sends VIEW_INPUTS showSourceId, expect our 'inputs switch n=' line and no InputsPanelActivity start")
row("INFO", "manual: boot/wake jump", "not in this plan: it is checked with the power plan's Task 5 (.BootInputHook dry_run)")
fails = sum(1 for r in rows if r[0] == "FAIL")
for r in rows:
    print("%-5s %s: %s" % r)
print("\nSTAGE3 INPUTS CALLERS %s (%d FAIL, files in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 -I - "$O" > "$O/table.txt"
    [ $? = 0 ] || rc=1
    [ "$swbad" = 0 ] || rc=1
    line 100 "stage3 inputs callers: $([ $rc = 0 ] && echo PASS || echo FAIL), files in $O"; echo
    cat "$O/table.txt"
    echo "Sent: the source key and F2 (each followed by Back), HOME, one tap on the launcher's HDMI 2 tile, and the switch back. general_auto_change_signal was only read. No light, power or factory call was made."
    return $rc
}

stage3_inputs() {
    case "$1" in
        vava) stage3_inputs_vava ;;
        read) stage3_inputs_read ;;
        switch) stage3_inputs_switch ;;
        callers) stage3_inputs_callers ;;
        *) echo "usage: $0 stage3 inputs vava | read | switch | callers"; return 2 ;;
    esac
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 power (power/standby rewrite, Task 8): read | key | screen | timer | off
# Safety (preflight F2, F3, F4, F11, F12): nothing here sends the framework op itself; Turn Off Screen and Turn Off go
# through our menu's hook only with confirm_off AND Global prism_power_off_armed=1, set right before that one call and
# deleted right after it and in the EXIT trap. Dry timers only through .PowerMenuHook with the dry flag read back.
# The menu is never left open: Back and power_state=0 are checked at the end and in the trap.
# ---------------------------------------------------------------------------------------------------------------
# Task 6 puts a unique plain text (no quotes) into its framework power rule (a log text of the new top-activity check) and
# sets it here. Without it in the image the rows that need the rule are INFO, `stage3 power key` refuses.
POWER_RULE_MARKER=${CHROMA_POWER_RULE_MARKER:-but no power menu on top, resetting it}
# The waking key after Turn Off Screen is consumed (pre-image round 2): log text of that framework rule. Without it in the
# image, `stage3 power screen` skips its POWER and OK wake cases (INFO).
WAKE_RULE_MARKER="picture back on by key"
POWER_PS=com.smc.android.projectorsettings
POWER_TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
POWER_HDMI1=7
POWER_PROP=com.smc.common.service.DISPLAY_ON_OFF
POWER_MENU_RE='^org\.prism\.projector/(org\.prism\.projector)?\.PowerMenu(Activity|Hook)$'
POWER_ON_WAIT_S=1800    # `off`: how long to wait for the user to power the projector on again
POWER_SOAK_S=${CHROMA_POWER_SOAK_S:-600}   # `off`: temperature watch after the power-on (the table needs >= 570 s)
POWER_STRINGS=tools/aosp/device/chroma/apps/Prism/res
POWER_TIMER_KEYS="general_timing_on_standby power_shutdown_timer_start tv_timer_power_off_timer_values"

# pw_row RESULT NAME DETAIL: one table row
pw_row() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$O/rows.tsv"; }

# pw_get KEY: Settings.Global value ("null" when missing)
pw_get() { sh_ settings get global "$1" | tr -d ' ' | head -1; }

# pw_put_saved KEY VALUE: puts a saved Global value back (VALUE null = delete); only when it differs. The value is
# single-quoted for the device shell (it may hold commas, spaces or quotes).
pw_put_saved() {
    local q
    [ -z "$2" ] && set -- "$1" null
    [ "$(pw_get "$1")" = "$2" ] && return 0
    if [ "$2" = null ]; then sh_ settings delete global "$1" > /dev/null
    else q=$(printf '%s' "$2" | sed "s/'/'\\\\''/g"); sh_ "settings put global $1 '$q'" > /dev/null; fi
}

# pw_temps: check_temps on the MonitorService readings (the capture writes them as `status temperatures=` lines into TLOG)
pw_temps() { local l=$LOG r; LOG=$TLOG; check_temps; r=$?; LOG=$l; return $r; }

# pw_guard: every second of every wait. Temperatures (abort, or report only in the restore), any real turn off line
# (all stages but `off`), Prism's pid while PW_PID_WATCH=1 (the dry state of a countdown must not be lost to a restart).
pw_guard() {
    local p
    if ! pw_temps; then
        if [ "$PW_IN_RESTORE" = 1 ]; then
            [ "$TEMPERR" != "$PW_TLAST" ] && echo "!!! temperatures during the restore: $TEMPERR"
            PW_TLAST=$TEMPERR
        else
            abort_stage3 "$TEMPERR"
        fi
    fi
    if [ "$PW_STAGE" != off ] && grep -qE 'power op=off|countdown done dry_run=false' "$LOG" 2>/dev/null; then
        PW_OFFSEEN=1
        [ "$PW_IN_RESTORE" = 1 ] || abort_stage3 "a real turn-off line: $(grep -m1 -E 'power op=off|countdown done dry_run=false' "$LOG" | sed 's/.*: //')"
    fi
    if [ "$PW_PID_WATCH" = 1 ] && [ "$PW_IN_RESTORE" != 1 ]; then
        p=$(sh_ pidof $PKG | tr -d ' ')
        [ "$p" = "$PW_PID0" ] || abort_stage3 "Prism's pid changed mid-stage ($PW_PID0 -> ${p:-none}): the countdown state could be lost"
        # a dry timer is running: the flag must still read 1 (the trap then writes row 0 first, before anything else)
        p=$(pw_get prism_power_dry_run)
        [ "$p" = 1 ] || abort_stage3 "prism_power_dry_run reads '$p' while a dry timer runs: a real turn off could follow"
    fi
    return 0
}

# pw_wait_s SECONDS PCT LABEL / pw_wait_log ERE SECONDS PCT LABEL (lines after the mark; 1 when it never comes)
pw_wait_s() {
    local i
    for ((i = 0; i < $1; i++)); do
        line $2 "$3 ($((i + 1))/$1 s)"
        perl -e 'select(undef, undef, undef, 1)'
        pw_guard
    done
}
pw_wait_log() {
    local i
    for ((i = 0; i < $2; i++)); do
        tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -qE -e "$1" && return 0
        line $3 "$4 ($((i + 1))/$2 s)"
        perl -e 'select(undef, undef, undef, 1)'
        pw_guard
    done
    tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -qE -e "$1"
}
# pw_last ERE: the last matching line after the mark, from the message on
pw_last() { tail -n +$((MARK + 1)) "$LOG" 2>/dev/null | grep -E -e "$1" | tail -1 | sed 's/^.*Prism: //; s/\r$//'; }

pw_menu_top() { [[ "$(top_component)" =~ $POWER_MENU_RE ]]; }

# pw_rule_present: 0 when the Task 6 framework power rule is in this image (PW_RULE says why not)
pw_rule_present() {
    local f
    PW_RULE=
    if [ "$POWER_RULE_MARKER" = TODO-T6 ] || [ -z "$POWER_RULE_MARKER" ]; then
        PW_RULE="POWER_RULE_MARKER is not set yet (Task 6 defines it)"; return 1
    fi
    case "$POWER_RULE_MARKER" in *[\'\"]*)
        PW_RULE="POWER_RULE_MARKER contains a quote (it goes into a device shell command): use a quote-free marker"; return 1 ;;
    esac
    grep -qF -- "$POWER_RULE_MARKER" tools/aosp/patches/frameworks-base.diff \
        || { PW_RULE="'$POWER_RULE_MARKER' is not in tools/aosp/patches/frameworks-base.diff"; return 1; }
    f=$(sh_ "grep -a -l -F '$POWER_RULE_MARKER' /system/framework/services.jar /system/framework/oat/*/services.* 2>/dev/null" | head -1)
    [ -n "$f" ] || { PW_RULE="'$POWER_RULE_MARKER' not found in the image's services.jar/oat (image without the Task 6 rule)"; return 1; }
    PW_RULE="found in $f"
    return 0
}

# pw_confirm QUESTION: only a typed yes in the Terminal goes on; anything else exits 2 before anything is written
pw_confirm() {
    local ans
    [ -t 0 ] || { echo "Refused: this stage needs a typed yes in a terminal ($1)"; exit 2; }
    echo
    printf '%s Type yes to go on: ' "$1"
    read -r ans
    [ "$ans" = yes ] || { echo "Not yes: nothing was done."; exit 2; }
    echo "$(date '+%F %T') yes typed: $1" >> "$O/confirm.txt"
}

# pw_log_start [keep]: background logcat into LOG (Prism tag normalised), MonitorService readings into TLOG as
# `status temperatures=cw:..,dmd:..,red:..,green:..,blue:..,env:..` lines (the keys check_temps knows)
pw_log_start() {
    if [ "$1" != keep ]; then timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null; fi
    $A logcat -v threadtime 2>/dev/null > >(TLOG="$TLOG" perl -ne '
        BEGIN { $| = 1; open(T, ">>", $ENV{TLOG}) or die "TLOG"; my $o = select(T); $| = 1; select($o); }
        s/ Prism +: / Prism: /;
        print;
        if (/temperature info: AT\+Temperature#(\S+)/) {
            my %f = ($1 =~ /(Ntc\w+?):(-?\d+)/g);
            my @n = (["NtcCw1", "cw"], ["NtcDmd1", "dmd"], ["NtcRedLaser1", "red"], ["NtcGreenLaser1", "green"],
                     ["NtcBlueLaser1", "blue"], ["NtcEnv1", "env"]);
            my $t = substr($_, 0, 18) . " status temperatures=" .
                join(",", map { $_->[1] . ":" . (defined $f{$_->[0]} ? $f{$_->[0]} : "?") } @n) . "\n";
            print T $t;
            print $t;      # also into LOG: light_restore (pw_light_back) runs check_temps on LOG
        }' >> "$LOG") &
    lpid=$!
    LASTCHG=$(date +%s); LASTN=$(grep -c 'status temperatures=' "$TLOG" 2>/dev/null)
}

# pw_photo NAME: camera photo; prints its mean brightness 0..255 (empty without a camera or a picture)
pw_photo() {
    photo "$1"
    [ -s "$O/$1.jpg" ] || return 0
    sips -s format bmp --resampleWidth 64 "$O/$1.jpg" --out "$O/$1-small.bmp" > /dev/null 2>&1 || return 0
    python3 -I - "$O/$1-small.bmp" <<'PY' | tee "$O/$1-mean.txt"
import struct, sys
b = open(sys.argv[1], "rb").read()
off, = struct.unpack("<I", b[10:14]); w, h = struct.unpack("<ii", b[18:26]); bpp, = struct.unpack("<H", b[28:30])
if bpp not in (24, 32):
    sys.exit(0)
step = bpp // 8; row = (w * step + 3) & ~3; tot = n = 0
for y in range(abs(h)):
    for x in range(w):
        p = off + y * row + x * step
        tot += b[p] + b[p + 1] + b[p + 2]; n += 3
print(round(tot / n) if n else "")
PY
}

# pw_setup NAME: connection, the state saved before anything, stale test keys removed
pw_setup() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-power-$1-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"; : > "$O/rows.tsv"
    LOG="$O/logcat.txt"; TLOG="$O/temps.txt"; : > "$TLOG"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    PW_STAGE=$1; STAGE3_NAME="POWER $(echo "$1" | tr '[:lower:]' '[:upper:]')"; RESTORE_FN=pw_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; PW_IN_RESTORE=0; PW_PID_WATCH=0; PW_PID0=; PW_TIMER=0; PW_DARK=0
    PW_OFFSEEN=0; PW_TLAST=; PW_BEFORE_MEAN=; IN_RESTORE=0
    MAX_RISE=3; NO_TEMP_S=25; NO_TEMP_FIRST_S=25
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-before.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    line 2 "Saving the state before"
    PW_TOP0=$(top_component); TOP0=$PW_TOP0
    PW_LAST0=$(pw_get general_last_channel)
    for k in power_state $POWER_TIMER_KEYS prism_power_dry_run prism_power_off_armed general_last_channel; do
        echo "$k=$(pw_get $k)"
    done > "$O/saved-global.txt"
    echo "top=$PW_TOP0" >> "$O/saved-global.txt"
    echo "$PW_TOP0" > "$O/top-before.txt"
    L_SAVED=$(light_get); echo "$L_SAVED" > "$O/light-saved.txt"
    read -r L_M L_B L_C <<< "$L_SAVED"
    PW_LIGHT_OK=1
    case "$L_M $L_B $L_C" in *[!0-9\ ]*|'') PW_LIGHT_OK=0 ;; esac
    [ "$PW_LIGHT_OK" = 1 ] && { [ "$L_M" -ge 0 ] && [ "$L_M" -le 2 ] && [ "$L_C" -ge 1 ] && [ "$L_C" -le 10 ]; } || PW_LIGHT_OK=0
    echo; echo "Saved in $O: light '$L_SAVED' (model brightness customer), input $PW_LAST0, top $PW_TOP0"
}

# pw_need_rule: stages that open the menu for real (power_state=1) refuse without the Task 6 rule; nothing written yet
pw_need_rule() {
    pw_rule_present && return 0
    line 100 "Refused: the Task 6 framework power rule is not confirmed"; echo
    echo "Why: $PW_RULE"
    echo "This stage opens the power menu (power_state=1); without the rule a power press then turns the projector off. Nothing was written."
    exit 2
}

# pw_clean_stale: a left-over armed key (a dead script) would let the hook turn off; a left-over dry flag would make a
# person's timer dry. Called after the refusal checks (the first write of a stage).
pw_clean_stale() {
    if [ "$(pw_get prism_power_off_armed)" != null ]; then
        sh_ settings delete global prism_power_off_armed > /dev/null
        pw_row INFO "stale prism_power_off_armed removed" "was '$(sed -n 's/^prism_power_off_armed=//p' "$O/saved-global.txt")', now '$(pw_get prism_power_off_armed)'"
    fi
    if [ "$PW_STAGE" != timer ] && [ "$(pw_get prism_power_dry_run)" = 1 ]; then
        sh_ settings delete global prism_power_dry_run > /dev/null
        pw_row INFO "stale prism_power_dry_run=1 removed" "now '$(pw_get prism_power_dry_run)'"
    fi
}

# pw_close_menu: Back while our menu is on top (it may take two: the first can move the focus to Cancel Timing), then
# power_state must be 0 (null: never set, also 0 for the framework). Written to 0 when the menu is closed but it is not.
pw_close_menu() {
    local i ps
    for ((i = 0; i < 3; i++)); do
        pw_menu_top || break
        sh_ input keyevent KEYCODE_BACK > /dev/null
        perl -e 'select(undef, undef, undef, 1.5)'
    done
    if pw_menu_top; then
        echo "!!! NOT RESTORED: our power menu is still open (power_state may be 1): run $A shell input keyevent KEYCODE_BACK"
        return 1
    fi
    ps=$(pw_get power_state)
    if [ "$ps" != 0 ] && [ "$ps" != null ]; then
        echo "power_state is '$ps' with the menu closed: writing 0 (what the menu writes on close)"
        sh_ settings put global power_state 0 > /dev/null
        ps=$(pw_get power_state)
        echo "power_state written to 0 by the script (was not 0 after the menu closed)" >> "$O/notes.txt"
    fi
    echo "$(date +%T) $ps" >> "$O/power_state-closed.txt"
    [ "$ps" = 0 ] || [ "$ps" = null ] && return 0
    echo "!!! NOT RESTORED: power_state is '$ps': run $A shell settings put global power_state 0"
    return 1
}

# pw_light_back: the saved light, compared to the SAVED values only; put back through VAVA's own path (our light screen,
# light_restore) when it differs. 0 when equal.
pw_light_back() {
    [ "$(light_get)" = "$L_SAVED" ] && return 0
    if [ "$PW_LIGHT_OK" != 1 ] || [ ! -f "$LIGHT_JAVA" ]; then
        echo "!!! NOT RESTORED: light is '$(light_get)', saved '$L_SAVED' (not restorable by this script: saved values unusable or $LIGHT_JAVA missing)"
        return 1
    fi
    echo "Light is '$(light_get)', saved '$L_SAVED': putting it back through our light screen"
    mark_log
    sh_ am start -W -n $PKG/.LightHook > "$O/am-light.txt"
    pw_wait_log "light screen opened" 15 90 "Waiting for the light screen" || echo "!!! the light screen did not report opening"
    TOP0=$PW_TOP0; [ "${TOP0%%/*}" = "$PKG" ] && TOP0=$POWER_TV
    light_restore_close
}

# pw_end_state: every stage ends on HDMI1 (general_last_channel=7, the TV app on top) and the saved light. Rows + 0 when so.
pw_end_state() {
    local top last i ok=0 lr=0
    top=$(top_component); last=$(pw_get general_last_channel)
    if [ "$top" != "$POWER_TV" ] || [ "$last" != "$POWER_HDMI1" ]; then
        echo "Back to HDMI1 (top '$top', general_last_channel '$last')"
        sh_ am start -n $PKG/.InputsActivity --ei showSourceId $POWER_HDMI1 > /dev/null
        for ((i = 0; i < 16; i++)); do
            [ "$(top_component)" = "$POWER_TV" ] && break
            perl -e 'select(undef, undef, undef, 0.5)'
        done
        perl -e 'select(undef, undef, undef, 1.5)'
        [ "$(pw_get general_last_channel)" = "$POWER_HDMI1" ] || sh_ settings put global general_last_channel $POWER_HDMI1 > /dev/null
        top=$(top_component); last=$(pw_get general_last_channel)
    fi
    pw_light_back || lr=1
    top=$(top_component); last=$(pw_get general_last_channel)
    printf 'top=%s\ngeneral_last_channel=%s\nlight=%s\n' "$top" "$last" "$(light_get)" > "$O/end-state.txt"
    if [ "$top" = "$POWER_TV" ] && [ "$last" = "$POWER_HDMI1" ]; then
        pw_row PASS "ends on HDMI1 (TV app on top, general_last_channel=7)" "top $top; last $last (before: $PW_TOP0, $PW_LAST0)"
    else
        pw_row FAIL "ends on HDMI1 (TV app on top, general_last_channel=7)" "top '$top', last '$last'"
        echo "!!! NOT RESTORED: not on HDMI1: run $A shell am start -n $PKG/.InputsActivity --ei showSourceId 7"
        ok=1
    fi
    if [ "$(light_get)" = "$L_SAVED" ] && [ $lr = 0 ]; then
        pw_row PASS "light = the saved values" "saved '$L_SAVED', now '$(light_get)' (model brightness customer)"
    else
        pw_row FAIL "light = the saved values" "saved '$L_SAVED', now '$(light_get)'"
        ok=1
    fi
    return $ok
}

# pw_disarm: the armed key deleted and checked (every stage, every exit)
pw_disarm() {
    sh_ settings delete global prism_power_off_armed > /dev/null
    [ "$(pw_get prism_power_off_armed)" = null ] && return 0
    echo "!!! NOT RESTORED: prism_power_off_armed is still set: run $A shell settings delete global prism_power_off_armed"
    return 1
}

# pw_screen_on: the `screen` restore. A key, then VAVA's DISPLAY_ON_OFF state 0 broadcast; checked by the property, the
# AT+LightSource=On line and a photo. Nothing to do while the picture was never turned off.
pw_screen_on() {
    local p m ok=0
    p=$(sh_ getprop $POWER_PROP)
    [ "$PW_DARK" = 1 ] || [ "$p" = 1 ] || return 0
    mark_log
    sh_ input keyevent KEYCODE_DPAD_DOWN > /dev/null
    perl -e 'select(undef, undef, undef, 2)'
    sh_ am broadcast -a $POWER_PROP --ei state 0 > "$O/restore-broadcast.txt"
    pw_wait_log 'AT\+LightSource=On' 6 95 "Restore: waiting for AT+LightSource=On"
    p=$(sh_ getprop $POWER_PROP)
    m=$(pw_photo restore-on)
    echo "property=$p photo-mean=$m log=$(pw_last 'AT\+LightSource=On')" > "$O/screen-restore.txt"
    [ "$p" = 1 ] && ok=1
    if [ -n "$m" ] && [ -n "$PW_BEFORE_MEAN" ] && [ $((m * 10)) -lt $((PW_BEFORE_MEAN * 5)) ]; then ok=1; fi
    if [ $ok = 0 ]; then PW_DARK=0; echo "Picture back on: property '$p', photo mean ${m:-none} (before ${PW_BEFORE_MEAN:-none})"; return 0; fi
    echo "!!! NOT RESTORED: the picture may still be off (property '$p', photo mean ${m:-none}, before ${PW_BEFORE_MEAN:-none})."
    echo "!!! Run: $A shell input keyevent KEYCODE_DPAD_DOWN ; $A shell am broadcast -a $POWER_PROP --ei state 0"
    return 1
}

# pw_timer_close: a dry timer the stage started is closed. Row 0 first (at 0 the countdown then ends `armed=false`,
# never a turn off), then the hook's timer 0 (`timer cmd=2`), Back; no countdown window may stay.
pw_timer_close() {
    local i ok=0
    sh_ settings put global general_timing_on_standby 0 > /dev/null
    mark_log
    sh_ am start -n $PKG/.PowerMenuHook --ei timer 0 > /dev/null
    pw_wait_log 'timer cmd=2 ' 8 94 "Closing the timer (hook timer 0)" || { echo "!!! no 'timer cmd=2' line after the hook's timer 0"; ok=1; }
    pw_last 'timer cmd=2 ' > "$O/timer-close-line.txt"
    pw_close_menu || ok=1
    for ((i = 0; i < 15; i++)); do
        pw_overlay "window-after-close.txt" || break
        perl -e 'select(undef, undef, undef, 1)'
    done
    if pw_overlay "window-after-close.txt"; then echo "!!! our countdown window is still shown 15 s after the close"; ok=1; fi
    [ "$(pw_get general_timing_on_standby)" = 0 ] || { echo "!!! general_timing_on_standby is not 0 after the close"; ok=1; }
    [ $ok = 0 ] && PW_TIMER=0
    return $ok
}

# pw_timer_restore [CLOSE_FAILED]: called after Prism's force-stop. The saved timer keys put back (or deleted) and
# compared, then the dry flag deleted. CLOSE_FAILED=1 (pw_timer_close returned 1): the dry flag is KEPT (a timer that
# may still run stays dry) and the safe order to finish by hand is printed.
pw_timer_restore() {
    local k v bad=
    if [ "$1" = 1 ]; then
        sh_ settings put global general_timing_on_standby 0 > /dev/null
        for k in $POWER_TIMER_KEYS prism_power_dry_run; do echo "$k=$(pw_get $k)"; done > "$O/timer-after.txt"
        echo "!!! NOT RESTORED: the timer close failed, so prism_power_dry_run is KEPT ('$(pw_get prism_power_dry_run)') and the saved"
        echo "!!! timer keys are not put back. Check no countdown window is shown, then run, in this order:"
        echo "!!!   $A shell settings put global general_timing_on_standby 0"
        echo "!!!   $A shell am force-stop $PKG"
        for k in $POWER_TIMER_KEYS; do
            [ "$k" = general_timing_on_standby ] && continue
            v=$(sed -n "s/^$k=//p" "$O/saved-global.txt")
            if [ "$v" = null ] || [ -z "$v" ]; then echo "!!!   $A shell settings delete global $k"; else echo "!!!   $A shell \"settings put global $k '$v'\""; fi
        done
        echo "!!!   $A shell settings delete global prism_power_dry_run      (last)"
        return 1
    fi
    for k in $POWER_TIMER_KEYS; do
        v=$(sed -n "s/^$k=//p" "$O/saved-global.txt")
        pw_put_saved "$k" "$v"
    done
    for k in $POWER_TIMER_KEYS; do
        v=$(sed -n "s/^$k=//p" "$O/saved-global.txt")
        [ "$(pw_get $k)" = "${v:-null}" ] || bad="$bad $k='$(pw_get $k)' (saved '$v');"
    done
    sh_ settings delete global prism_power_dry_run > /dev/null      # last
    [ "$(pw_get prism_power_dry_run)" = null ] || bad="$bad prism_power_dry_run='$(pw_get prism_power_dry_run)';"
    for k in $POWER_TIMER_KEYS prism_power_dry_run; do echo "$k=$(pw_get $k)"; done > "$O/timer-after.txt"
    [ -z "$bad" ] && return 0
    echo "!!! NOT RESTORED:$bad"
    for k in $POWER_TIMER_KEYS; do
        v=$(sed -n "s/^$k=//p" "$O/saved-global.txt")
        if [ "$v" = null ] || [ -z "$v" ]; then echo "!!! run: $A shell settings delete global $k"; else echo "!!! run: $A shell \"settings put global $k '$v'\""; fi
    done
    echo "!!! and last: $A shell settings delete global prism_power_dry_run"
    return 1
}

# pw_overlay FILE: 0 when `dumpsys window` shows our countdown window (TYPE_APPLICATION_OVERLAY of org.prism.projector)
pw_overlay() {
    sh_ dumpsys window windows > "$O/$1"
    python3 -I - "$O/$1" <<'PY'
import re, sys
t = open(sys.argv[1], errors="replace").read()
blocks = re.split(r"\n(?=\s*Window #\d+)", t)
sys.exit(0 if any("APPLICATION_OVERLAY" in b and "org.prism.projector" in b for b in blocks) else 1)
PY
}

# pw_focus_prism: 0 when `dumpsys window`'s mCurrentFocus is a window of org.prism.projector. Our countdown window has
# no title, so the focus line may read `Window{hash u0 }`: then the block of that window in `dumpsys window windows`
# must name the package (`package=org.prism.projector`). PW_FOCUS: the focus line.
pw_focus_prism() {
    PW_FOCUS=$(sh_ "dumpsys window | grep mCurrentFocus" | head -1 | sed 's/^ *//')
    echo "$PW_FOCUS" > "$O/focus.txt"
    case "$PW_FOCUS" in *org.prism.projector*) return 0 ;; *Window\{*) ;; *) return 1 ;; esac
    sh_ dumpsys window windows > "$O/focus-windows.txt"
    python3 -I - "$O/focus-windows.txt" "$PW_FOCUS" <<'PY'
import re, sys
m = re.search(r"Window\{([0-9a-f]+) ", sys.argv[2])
if not m: sys.exit(1)
t = open(sys.argv[1], errors="replace").read()
blocks = re.split(r"\n(?=\s*Window #\d+)", t)
sys.exit(0 if any(re.search(r"Window #\d+ Window\{%s " % m.group(1), b) and "org.prism.projector" in b for b in blocks) else 1)
PY
}

# pw_restore: the EXIT trap (RESTORE_FN) and the normal end. Report-only temperatures; RESTORE_OK=1 only when all is back.
pw_restore() {
    local ok=0 tc=0
    RESTORE_OK=0; PW_IN_RESTORE=1; PW_PID_WATCH=0
    if [ "$(timeout 8 $A get-state 2>/dev/null)" != device ]; then
        timeout 15 $ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
        if [ "$(timeout 8 $A get-state 2>/dev/null)" != device ]; then
            echo "!!! NOT RESTORED: the projector is not reachable over adb. When it is on again run, in this order:"
            echo "!!!   $A shell settings delete global prism_power_off_armed"
            if [ "$PW_STAGE" = timer ]; then
                echo "!!!   $A shell settings put global general_timing_on_standby 0"
                echo "!!!   $A shell am force-stop $PKG"
                echo "!!!   $A shell settings delete global prism_power_dry_run      (last: only after the two lines above)"
            else
                echo "!!!   $A shell settings delete global prism_power_dry_run"
            fi
            echo "!!!   then this stage's checks by hand: light '$L_SAVED' (light_model light_brightness light_brightness_customer), HDMI1, power_state 0"
            PW_IN_RESTORE=0; return 1
        fi
    fi
    pw_disarm || ok=1
    [ "$PW_STAGE" = screen ] && { pw_screen_on || ok=1; }
    [ "$PW_STAGE" = timer ] && [ "$PW_TIMER" = 1 ] && { pw_timer_close || { ok=1; tc=1; }; }
    pw_close_menu || ok=1
    if [ "$PW_STAGE" = timer ]; then
        # Prism stopped FIRST: the timer service and any countdown end with the process (row 0: nothing restarts it);
        # only then the dry flag goes (pw_timer_restore keeps it when the timer close failed)
        sh_ am force-stop $PKG
        pw_timer_restore $tc || ok=1
    fi
    pw_end_state || ok=1
    pw_disarm || ok=1
    PW_IN_RESTORE=0
    [ $ok = 0 ] && { RESTORE_OK=1; echo "Restored and verified: menu closed, power_state 0, armed key gone, HDMI1, light '$L_SAVED'$([ "$PW_STAGE" = timer ] && echo ', timer keys as saved')"; }
    return $ok
}

# pw_collect: the state after, for the table
pw_collect() {
    sh_ 'pidof com.smc.common; pidof com.smc.common:remote' > "$O/smc-pid-after.txt"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    sh_ dumpsys dropbox --print system_server_wtf > "$O/dropbox-wtf-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    for k in power_state $POWER_TIMER_KEYS prism_power_dry_run prism_power_off_armed general_last_channel; do
        echo "$k=$(pw_get $k)"
    done > "$O/after-global.txt"
}

# pw_finish: the normal end of a stage: restore (as the trap would), collect, table
pw_finish() {
    local rc
    line 90 "Putting everything back"
    pw_restore
    [ "$RESTORE_OK" = 1 ] || echo "!!! RESTORE NOT VERIFIED (see the lines above for what to run)"
    line 95 "Reading the state after"
    pw_collect
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
    stage3_power_table
    rc=$?
    [ "$RESTORE_OK" = 1 ] || rc=1
    return $rc
}

stage3_power_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O, STAGE, ABS_CW, ABS_OTHER = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read().replace("\r", "") if os.path.exists(p) else ""
rows = [tuple((l.split("\t") + ["", "", ""])[:3]) for l in rd("rows.tsv").splitlines() if l.strip()]
def row(result, name, detail):
    rows.append((result, name, detail))
log = rd("logcat.txt") + "\n" + rd("logcat-boot.txt")
row("PASS" if rd("pm-path.txt").strip() else "FAIL", "app installed", rd("pm-path.txt").strip() or "missing")

# no real turn off, except in `off` (there it is the test)
if STAGE != "off":
    off = [l for l in log.splitlines() if re.search(r"power op=off|countdown done dry_run=false", l)]
    row("PASS" if not off else "FAIL", "no 'power op=off' / real countdown end line", off[0][:160] if off else "none")
arm = rd("after-global.txt")
row("PASS" if "prism_power_off_armed=null" in arm else "FAIL", "prism_power_off_armed deleted", (re.findall(r"prism_power_off_armed=\S*", arm) or ["unread"])[0])
ps = (re.findall(r"^power_state=(\S*)", arm, re.M) or ["unread"])[0]
row("PASS" if ps in ("0", "null") else "FAIL", "power_state 0 at the end (menu closed)", ps)

# temperatures (MonitorService readings) during the stage: >= 3, no gap over 12 s, under the absolute limits
def temps(name, need_span=0, rise=None):
    t = rd(name)
    reads = [(logtime(l), l) for l in t.splitlines()]
    reads = [(a, l) for a, l in reads if a is not None]
    peak, over = temp_peaks(t, ABS_CW, ABS_OTHER)
    if not reads:
        return False, "no readings", peak, over
    ts = [a for a, l in reads]
    gap = max([b - a for a, b in zip(ts, ts[1:])] or [0])
    span = ts[-1] - ts[0]
    ok = len(ts) >= 3 and gap <= 12 and span >= need_span and not over
    return ok, "%d readings over %.0f s, largest gap %.1f s (max 12); peaks %s%s" % (
        len(ts), span, gap, ", ".join("%s %d" % kv for kv in sorted(peak.items())),
        "; AT/ABOVE LIMIT: " + ", ".join(over) if over else ""), peak, over
ok, d, _, _ = temps("temps.txt")
row("PASS" if ok else "FAIL", "temperatures kept arriving, cw < %d C, others < %d C" % (ABS_CW, ABS_OTHER), d)
if STAGE == "off":
    ok, d, _, _ = temps("temps-boot-soak.txt", need_span=570)
    row("PASS" if ok else "FAIL", "after the power-on: 10 min of AT+Temperature, gap <= 12 s, under the limits", d)
    warn = [l for l in rd("logcat-boot.txt").splitlines() if re.search(r"TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage", l)]
    row("PASS" if not warn else "FAIL", "fans not racing: no SmcService warning (level 5) after the power-on", warn[0][:160] if warn else "none")
    row("INFO", "fan settings / mode (before, after)", "%s | %s" % (rd("fans-before.txt").strip().replace("\n", " "), rd("fans-after.txt").strip().replace("\n", " ")))

# nothing disturbed
sb, sa = rd("smc-pid-before.txt").split(), rd("smc-pid-after.txt").split()
if STAGE == "off":
    row("PASS" if sa else "FAIL", "SmcService running after the power-on", "pid before %s, after %s" % (sb, sa))
else:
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
avc = [l for l in log.splitlines() if "avc:" in l and "prism.projector" in l]
avc_k = [l for l in avc if avc_known(l)]
avc = [l for l in avc if not avc_known(l)]
if avc_k:
    row("INFO", "known avc: SmcService find, bluetooth in the zygote domain", "%d; known; sepolicy fix lands with the image" % len(avc_k))
row("PASS" if not avc else "FAIL", "no avc: lines naming our app", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
fatal = [l for l in (rd("crash-buffer.txt") + "\n" + log).splitlines() if "org.prism.projector" in l and ("FATAL" in l or "Process:" in l or "ANR in" in l)]
row("PASS" if not fatal else "FAIL", "no crash/ANR of our app", fatal[0][:160] if fatal else "none")
if rd("notes.txt").strip():
    row("INFO", "notes", rd("notes.txt").strip().replace("\n", "; "))
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))

w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 POWER %s %s (%d FAIL, logs in %s)" % (STAGE.upper(), "PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" "$PW_STAGE" "$ABS_CW" "$ABS_OTHER" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# pw_open_plain PCT: plain hook open (no extra: the real open, power_state=1); rows; leaves the menu open
pw_open_plain() {
    mark_log
    sh_ am start -n $PKG/.PowerMenuHook > /dev/null
    pw_wait_log 'power menu opened timer=[0-9]+ power_state=1' 10 $1 "Waiting for the menu (plain open)"
}

# ---------------------------------------------------------------------------------------------------------------
stage3_power_read() {
    local ps0 ps v l res
    pw_setup read
    pw_clean_stale
    ps0=$(sed -n 's/^power_state=//p' "$O/saved-global.txt")
    line 4 "Clearing logcat"
    pw_log_start
    trap stage3_exit EXIT      # from here, whatever ends the run: the menu closed, power_state 0, HDMI1, the saved light
    pw_wait_s 6 6 "Reading the first temperatures"

    line 14 "Our menu, read only (.PowerMenuHook --ez read true)"
    mark_log
    sh_ am start -n $PKG/.PowerMenuHook --ez read true > "$O/am-read.txt"
    if pw_wait_log 'power menu opened read-only' 10 16 "Waiting for the read-only menu"; then
        pw_row PASS "menu opened read only" "$(pw_last 'power menu opened read-only')"
    else
        pw_row FAIL "menu opened read only" "no 'power menu opened read-only' line"
    fi
    pw_menu_top && pw_row PASS "menu on top" "$(top_component)" || pw_row FAIL "menu on top" "top is '$(top_component)'"
    perl -e 'select(undef, undef, undef, 1.5)'
    line 24 "Reading the screen (uiautomator dump, screencap)"
    sh_ uiautomator dump /sdcard/prism-power.xml > "$O/dump-msg.txt"
    sh_ cat /sdcard/prism-power.xml > "$O/dump.xml"
    sh_ rm -f /sdcard/prism-power.xml
    inputs_cap "$O/menu.png" > /dev/null 2>&1
    res=$(python3 -I - "$O/dump.xml" "$POWER_STRINGS" "$(sh_ getprop persist.sys.locale)" <<'PY'
import os, re, sys, html
dump, res, loc = open(sys.argv[1], errors="replace").read(), sys.argv[2], sys.argv[3].strip()
lang, _, region = loc.partition("-")
cands = (["values-%s-r%s" % (lang, region)] if region else []) + ["values-%s" % lang, "values"]
for c in cands:
    p = os.path.join(res, c, "strings_power.xml")
    if lang and os.path.exists(p):
        break
else:
    p = os.path.join(res, "values", "strings_power.xml")
s = open(p).read()
def txt(name):
    m = re.search(r'<string name="%s">(.*?)</string>' % name, s, re.S)
    return html.unescape(m.group(1)).replace("\\'", "'").replace('\\"', '"') if m else None
want = [txt(n) for n in ("str_power_off", "str_timed_shutdown", "str_sleep")]
texts = [html.unescape(t) for t in re.findall(r' text="([^"]*)"', dump)]
miss = [w for w in want if w not in texts]
print("%s\t%s (%s): %s%s" % ("PASS" if want and not miss else "FAIL", os.path.relpath(p, res), loc or "no locale",
      " | ".join(str(w) for w in want), ("; MISSING: " + " | ".join(str(m) for m in miss)) if miss else ""))
PY
)
    pw_row "${res%%$'\t'*}" "three tile texts on screen" "${res#*$'\t'}"
    [ -s "$O/menu.png" ] && pw_row INFO "screencap" "$O/menu.png" || pw_row INFO "screencap" "$(cat "$O/menu.png.protected" 2>/dev/null || echo 'no picture')"
    ps=$(pw_get power_state)
    [ "$ps" = "$ps0" ] && pw_row PASS "read-only open wrote no power_state" "before '$ps0', open '$ps'" \
        || pw_row FAIL "read-only open wrote no power_state" "before '$ps0', open '$ps'"
    line 32 "Back"
    mark_log
    pw_close_menu > /dev/null
    pw_wait_log 'power menu closed read-only' 6 34 "Waiting for the close line" \
        && pw_row PASS "read-only menu closed with Back" "$(pw_last 'power menu closed read-only'); top $(top_component)" \
        || pw_row FAIL "read-only menu closed with Back" "no 'power menu closed read-only' line; top $(top_component)"

    line 40 "power_state 1 then 0 (needs the Task 6 framework rule)"
    if pw_rule_present; then
        if pw_open_plain 42; then
            v=$(pw_get power_state)
            [ "$v" = 1 ] && pw_row PASS "plain open: power_state=1" "$(pw_last 'power menu opened timer='); settings $v" \
                || pw_row FAIL "plain open: power_state=1" "log ok, settings '$v'"
        else
            pw_row FAIL "plain open: power_state=1" "no 'power menu opened timer=N power_state=1' line"
        fi
        mark_log
        pw_close_menu > /dev/null
        pw_wait_log 'power menu closed power_state=0' 6 46 "Waiting for the close line"
        v=$(pw_get power_state)
        [ "$v" = 0 ] && pw_row PASS "Back: power_state=0" "$(pw_last 'power menu closed power_state=0'); settings $v" \
            || pw_row FAIL "Back: power_state=0" "settings '$v'; $(pw_last 'power menu closed') "
    else
        pw_row INFO "power_state 1 then 0 after Back" "needs the Task 6 framework rule ($PW_RULE); skipped, no plain open"
    fi

    line 50 "VAVA's safety components (SHUTDOWN, TEMP_WARNING, ShutDownService)"
    for v in android.intent.action.SHUTDOWN android.intent.action.TEMP_WARNING; do
        l=$(sh_ cmd package resolve-activity --brief -a $v | tail -1)
        sh_ cmd package resolve-activity -a $v > "$O/resolve-${v##*.}.txt"
        case "$l" in
            $POWER_PS/*) pw_row PASS "$v resolves to PS" "$l" ;;
            *) pw_row FAIL "$v resolves to PS" "'$l' (expected $POWER_PS/...; a chooser or another app is wrong)" ;;
        esac
    done
    sh_ dumpsys package $POWER_PS > "$O/ps-package.txt"
    # ShutDownService has no intent filter, so dumpsys package never lists it (only resolver tables and
    # disabledComponents name components): ask the package manager to resolve the explicit component instead.
    sh_ cmd package query-services --brief --components -n $POWER_PS/.ShutDownService > "$O/ps-shutdownservice.txt"
    res=$(python3 -I - "$O/ps-package.txt" "$O/ps-shutdownservice.txt" <<'PY'
import re, sys
t = open(sys.argv[1], errors="replace").read()
q = open(sys.argv[2], errors="replace").read()
dis = re.search(r"disabledComponents:\n((?:\s{6,}\S.*\n)*)", t)
dis = dis.group(1) if dis else ""
there = ".ShutDownService" in q and "No services found" not in q
off = "ShutDownService" in dis
print("%s\t%s" % ("PASS" if there and not off else "FAIL",
      "resolves (query-services), not in disabledComponents" if there and not off
      else ("DISABLED" if off else "the component does not resolve (cmd package query-services -n)")))
PY
)
    pw_row "${res%%$'\t'*}" "PS ShutDownService enabled" "${res#*$'\t'}"

    line 58 "Boot input, dry run (.BootInputHook --ez dry_run true)"
    mark_log
    sh_ am start -n $PKG/.BootInputHook --ez dry_run true > "$O/am-bootinput.txt"
    if pw_wait_log 'boot input wake=.* target=.* dry_run=true' 10 60 "Waiting for the boot input line"; then
        pw_row PASS "boot input dry run line" "$(pw_last 'boot input wake=')"
    else
        pw_row FAIL "boot input dry run line" "no 'boot input ... dry_run=true' line ($(pw_last 'boot input'))"
    fi
    pw_wait_s 3 66 "Letting the hook close"
    pw_wait_s 6 70 "Temperatures"
    pw_finish
}

# ---------------------------------------------------------------------------------------------------------------
stage3_power_key() {
    local v
    pw_setup key
    pw_need_rule
    pw_confirm "This presses POWER. If the new rule is wrong the projector turns off. Are you next to it?"
    pw_clean_stale
    line 4 "Clearing logcat"
    pw_log_start
    trap stage3_exit EXIT
    pw_wait_s 6 6 "Reading the first temperatures"
    line 14 "Plain hook open (power_state=1)"
    pw_open_plain 16 && pw_row PASS "menu opened, power_state=1" "$(pw_last 'power menu opened timer='); settings $(pw_get power_state)" \
        || abort_stage3 "the menu did not open"
    line 30 "Force-stop of Prism with the menu open"
    sh_ am force-stop $PKG
    perl -e 'select(undef, undef, undef, 2)'
    v=$(pw_get power_state)
    pw_row INFO "after the force-stop" "power_state '$v' (1 = left by the killed menu), top '$(top_component)'"
    line 40 "One POWER key"
    mark_log
    sh_ input keyevent KEYCODE_POWER > /dev/null
    if pw_wait_log 'power menu opened' 10 42 "Waiting for the menu"; then
        pw_row PASS "POWER after the force-stop opens the menu" "$(pw_last 'power menu opened')"
    else
        pw_row FAIL "POWER after the force-stop opens the menu" "no 'power menu opened' line; top '$(top_component)'"
    fi
    tail -n +$((MARK + 1)) "$LOG" | grep -E 'chroma: power' > "$O/framework-power-lines.txt"
    pw_row INFO "framework lines" "$(tail -3 "$O/framework-power-lines.txt" | sed 's/^.*: chroma/chroma/' | tr '\n' ';')"
    pw_wait_s 3 60 "Menu open"
    mark_log
    pw_close_menu > /dev/null
    v=$(pw_get power_state)
    [ "$v" = 0 ] && pw_row PASS "Back: power_state=0" "settings $v" || pw_row FAIL "Back: power_state=0" "settings '$v'"
    pw_wait_s 4 70 "Temperatures"
    pw_finish
}

# ---------------------------------------------------------------------------------------------------------------
# pw_marker_in_image TEXT: 0 when TEXT (quote-free) is in frameworks-base.diff and in the image's services.jar/oat
pw_marker_in_image() {
    case "$1" in ''|*[\'\"]*) return 1 ;; esac
    grep -qF -- "$1" tools/aosp/patches/frameworks-base.diff || return 1
    [ -n "$(sh_ "grep -a -l -F '$1' /system/framework/services.jar /system/framework/oat/*/services.* 2>/dev/null" | head -1)" ]
}

# pw_screen_wake_case KEY PCT: Turn Off Screen again (armed for that one call), then KEY wakes the picture. The waking key
# must do nothing else: no `power op=off`, no confirm, no second `power op=screen_off` (OK re-clicking the tile), the menu
# still open (power_state=1), property 0, picture on. Called only with the menu open after the DPAD_DOWN case.
pw_screen_wake_case() {
    local k=$1 p=$2 l v m
    line $p "Turn Off Screen again, then $k wakes the picture"
    mark_log
    PW_DARK=1
    sh_ settings put global prism_power_off_armed 1 > /dev/null
    sh_ am start -n $PKG/.PowerMenuHook --ei tile 0 --ez confirm_off true > /dev/null
    pw_wait_log 'power op=screen_off result=|power menu hook tile=0 refused' 10 $((p + 1)) "Waiting for the op"
    pw_disarm || abort_stage3 "could not delete prism_power_off_armed"
    l=$(pw_last 'power op=screen_off result=|power menu hook tile=0 refused')
    case "$l" in *result=ok*) ;; *) pw_row FAIL "$k case: Turn Off Screen sent" "${l:-no line}"; abort_stage3 "$k case: Turn Off Screen not sent: ${l:-no line}" ;; esac
    pw_wait_log 'AT\+LightSource=Off' 10 $((p + 2)) "Waiting for AT+LightSource=Off" \
        || pw_row FAIL "$k case: AT+LightSource=Off" "no line within 10 s"
    v=$(sh_ getprop $POWER_PROP)
    [ "$v" = 1 ] || abort_stage3 "$k case: $POWER_PROP reads '$v' after Turn Off Screen, expected 1"
    pw_wait_s 3 $((p + 3)) "Picture off"
    mark_log
    sh_ input keyevent $k > /dev/null
    pw_wait_log 'AT\+LightSource=On' 10 $((p + 4)) "Waiting for AT+LightSource=On" \
        && pw_row PASS "$k wakes the picture: AT+LightSource=On" "$(pw_last 'AT\+LightSource=On')" \
        || pw_row FAIL "$k wakes the picture: AT+LightSource=On" "no line within 10 s"
    pw_wait_s 5 $((p + 5)) "Watching that $k does nothing else"
    tail -n +$((MARK + 1)) "$LOG" | grep -E 'chroma: (picture back on|power)|power op=|power menu' > "$O/wake-$k-lines.txt"
    grep -q 'picture back on by key' "$O/wake-$k-lines.txt" \
        && pw_row PASS "$k: framework consumed the waking key" "$(grep 'picture back on by key' "$O/wake-$k-lines.txt" | tail -1 | sed 's/^.*: chroma/chroma/')" \
        || pw_row FAIL "$k: framework consumed the waking key" "no 'picture back on by key' line"
    if grep -E -q 'power op=off|power key confirmed|starting VAVA ShutDownService|power op=screen_off' "$O/wake-$k-lines.txt"; then
        pw_row FAIL "$k did nothing else" "$(grep -E 'power op=off|power key confirmed|ShutDownService|power op=screen_off' "$O/wake-$k-lines.txt" | tail -1)"
    else
        pw_row PASS "$k did nothing else" "no power-off, no confirm, no second screen_off"
    fi
    v=$(sh_ getprop $POWER_PROP)
    [ "$v" = 0 ] && pw_row PASS "$k: $POWER_PROP = 0" "$v" || pw_row FAIL "$k: $POWER_PROP = 0" "'$v'"
    v=$(pw_get power_state)
    [ "$v" = 1 ] && pw_row PASS "$k: menu still open (power_state=1)" "top '$(top_component)'" \
        || pw_row FAIL "$k: menu still open (power_state=1)" "power_state '$v', top '$(top_component)'"
    m=$(pw_photo "bright-$k")
    if [ -n "$m" ] && [ -n "$PW_BEFORE_MEAN" ]; then
        if [ $((m * 10)) -ge $((PW_BEFORE_MEAN * 7)) ]; then pw_row PASS "$k: photo bright" "mean $m (before $PW_BEFORE_MEAN)"; PW_DARK=0
        else pw_row FAIL "$k: photo bright" "mean $m, before $PW_BEFORE_MEAN"; fi
    else
        pw_row INFO "$k: photo bright" "no camera picture to compare"
        [ "$(sh_ getprop $POWER_PROP)" = 0 ] && PW_DARK=0
    fi
}

stage3_power_screen() {
    local v m wake=0
    pw_setup screen
    if [ "$(timeout 8 $A get-state 2>/dev/null)" != device ] || [ "${CHROMA_SERIAL#*:}" = "$CHROMA_SERIAL" ]; then
        line 100 "Refused: network ADB ($CHROMA_SERIAL) is not alive (adb get-state); the picture could not be brought back"; echo
        exit 2
    fi
    pw_need_rule
    # POWER and OK wake cases: only with the consumed-key rule in the image; POWER would power off if that rule were wrong
    if pw_marker_in_image "$WAKE_RULE_MARKER"; then
        pw_confirm "This also wakes the picture with POWER. If the new rule is wrong the projector turns off. Are you next to it?"
        wake=1
    else
        pw_row INFO "POWER and OK wake cases" "skipped: '$WAKE_RULE_MARKER' not in the patch or the image's services.jar/oat"
    fi
    pw_clean_stale
    line 4 "Clearing logcat"
    pw_log_start
    trap stage3_exit EXIT      # from here: the picture on again (key + state 0), menu closed, HDMI1, the saved light
    pw_wait_s 6 6 "Reading the first temperatures"
    line 12 "Photo before"
    PW_BEFORE_MEAN=$(pw_photo before)

    line 16 "The trap's restore path, picture on: DISPLAY_ON_OFF state 0 broadcast"
    mark_log
    sh_ am broadcast -a $POWER_PROP --ei state 0 > "$O/precheck-broadcast.txt"
    pw_wait_s 3 17 "Waiting after the broadcast"
    v=$(sh_ getprop $POWER_PROP)
    if grep -q 'Broadcast completed' "$O/precheck-broadcast.txt" && [ "$v" != 1 ]; then
        pw_row PASS "restore path works with the picture on" "broadcast delivered, property '${v:-unset}'; $(pw_last 'AT\+LightSource')"
    else
        pw_row FAIL "restore path works with the picture on" "$(tail -1 "$O/precheck-broadcast.txt"); property '$v'"
        abort_stage3 "the restore path (state 0 broadcast) did not work with the picture on: the screen is not turned off"
    fi

    line 22 "Turn Off Screen through our hook (armed for this one call)"
    mark_log
    PW_DARK=1      # from the moment of the request: the trap brings the picture back
    sh_ settings put global prism_power_off_armed 1 > /dev/null
    sh_ am start -n $PKG/.PowerMenuHook --ei tile 0 --ez confirm_off true > /dev/null
    pw_wait_log 'power op=screen_off result=|power menu hook tile=0 refused' 10 25 "Waiting for the op"
    pw_disarm || abort_stage3 "could not delete prism_power_off_armed"
    l=$(pw_last 'power op=screen_off result=|power menu hook tile=0 refused')
    case "$l" in *result=ok*) pw_row PASS "Turn Off Screen sent (power op=screen_off)" "$l" ;;
                 *) pw_row FAIL "Turn Off Screen sent (power op=screen_off)" "${l:-no line}"; abort_stage3 "Turn Off Screen not sent: ${l:-no line}" ;; esac
    pw_wait_log 'AT\+LightSource=Off' 10 30 "Waiting for AT+LightSource=Off" \
        && pw_row PASS "AT+LightSource=Off" "$(pw_last 'AT\+LightSource=Off')" \
        || pw_row FAIL "AT+LightSource=Off" "no line within 10 s"
    tail -n +$((MARK + 1)) "$LOG" | grep -E 'chroma: power op' > "$O/framework-power-lines.txt"
    v=$(sh_ getprop $POWER_PROP)
    [ "$v" = 1 ] && pw_row PASS "$POWER_PROP = 1" "$v" || pw_row FAIL "$POWER_PROP = 1" "'$v'"
    pw_wait_s 2 36 "Settling"
    m=$(pw_photo dark)
    if [ -n "$m" ] && [ -n "$PW_BEFORE_MEAN" ]; then
        [ $((m * 10)) -lt $((PW_BEFORE_MEAN * 5)) ] && pw_row PASS "photo dark" "mean $m (before $PW_BEFORE_MEAN)" \
            || pw_row FAIL "photo dark" "mean $m, before $PW_BEFORE_MEAN (not under half)"
    else
        pw_row INFO "photo dark" "no camera picture to compare ($O/photo-dark.txt)"
    fi
    pw_wait_s 4 42 "Picture off"

    line 50 "A key (DPAD_DOWN) turns the picture back on"
    mark_log
    sh_ input keyevent KEYCODE_DPAD_DOWN > /dev/null
    pw_wait_log 'AT\+LightSource=On' 10 52 "Waiting for AT+LightSource=On" \
        && pw_row PASS "AT+LightSource=On after the key" "$(pw_last 'AT\+LightSource=On')" \
        || pw_row FAIL "AT+LightSource=On after the key" "no line within 10 s"
    perl -e 'select(undef, undef, undef, 2)'
    v=$(sh_ getprop $POWER_PROP)
    [ "$v" = 0 ] && pw_row PASS "$POWER_PROP = 0" "$v" || pw_row FAIL "$POWER_PROP = 0" "'$v'"
    m=$(pw_photo bright)
    if [ -n "$m" ] && [ -n "$PW_BEFORE_MEAN" ]; then
        if [ $((m * 10)) -ge $((PW_BEFORE_MEAN * 7)) ]; then pw_row PASS "photo bright" "mean $m (before $PW_BEFORE_MEAN)"; PW_DARK=0
        else pw_row FAIL "photo bright" "mean $m, before $PW_BEFORE_MEAN"; fi
    else
        pw_row INFO "photo bright" "no camera picture to compare ($O/photo-bright.txt)"
        [ "$v" = 0 ] && PW_DARK=0
    fi
    if [ $wake = 1 ]; then
        pw_screen_wake_case KEYCODE_DPAD_CENTER 56      # OK: must not click the still-focused Turn Off Screen tile again
        pw_screen_wake_case KEYCODE_POWER 61            # POWER: must not confirm the open menu (power off)
    fi
    line 66 "Back"
    mark_log
    pw_close_menu > /dev/null
    v=$(pw_get power_state)
    [ "$v" = 0 ] && pw_row PASS "menu closed: power_state=0" "$(pw_last 'power menu closed'); settings $v" \
        || pw_row FAIL "menu closed: power_state=0" "settings '$v'"
    pw_wait_s 4 72 "Temperatures"
    pw_finish
}

# ---------------------------------------------------------------------------------------------------------------
# pw_timer_start RUN PCT: one dry 15-minute timer whose start is 20 s short of due; returns with the countdown pending
pw_timer_start() {
    local now start v l
    now=$(sh_ date +%s)
    case "$now" in ''|*[!0-9]*) abort_stage3 "could not read the projector's clock ('$now')" ;; esac
    start=$((now * 1000 - 900000 + 20000))
    echo "$start" > "$O/run$1-start.txt"
    mark_log
    sh_ am start -n $PKG/.PowerMenuHook --ei timer 1 --el start_ms $start --ez dry_run true > /dev/null
    PW_TIMER=1      # from the request on, the trap closes the timer (row 0 first)
    pw_wait_log "power menu hook timer=1 start_ms=$start dry_run" 10 $2 "Run $1: waiting for the hook" \
        || abort_stage3 "run $1: no 'power menu hook timer=1 ... dry_run' line ($(pw_last 'power menu hook'))"
    v=$(pw_get prism_power_dry_run)
    [ "$v" = 1 ] || abort_stage3 "run $1: prism_power_dry_run reads '$v' after the hook: a real turn off would follow"
    [ "$(pw_get general_timing_on_standby)" = 1 ] && [ "$(pw_get power_shutdown_timer_start)" = "$start" ] \
        || abort_stage3 "run $1: timer keys are '$(pw_get general_timing_on_standby)' / '$(pw_get power_shutdown_timer_start)', expected 1 / $start"
    pw_row PASS "run $1: dry timer set, flag read back" "$(pw_last 'power menu hook timer=1'); prism_power_dry_run=$v"
    PW_PID0=$(sh_ pidof $PKG | tr -d ' '); PW_PID_WATCH=1
    # the hook's start sends CHANGE (counts 15 min from now); the real open sends UPDATE, which resumes from start_ms
    pw_open_plain $(($2 + 2)) || abort_stage3 "run $1: the menu did not open for the UPDATE"
    pw_wait_log 'timer cmd=3 pos=1 passed=' 8 $(($2 + 3)) "Run $1: waiting for the UPDATE" \
        || abort_stage3 "run $1: no 'timer cmd=3' line"
    l=$(pw_last 'timer cmd=3 pos=1 passed=')
    v=$(echo "$l" | sed -n 's/.*passed=\([0-9]*\).*/\1/p')
    [ -n "$v" ] && [ "$v" -ge 870000 ] || abort_stage3 "run $1: the timer did not resume near its end ($l)"
    pw_row PASS "run $1: resumed 20 s before due" "$l"
    pw_close_menu > /dev/null || abort_stage3 "run $1: the menu did not close"
    v=$(pw_get prism_power_dry_run)
    [ "$v" = 1 ] || abort_stage3 "run $1: prism_power_dry_run reads '$v' before the countdown: a real turn off would follow"
}

stage3_power_timer() {
    local r v l n
    pw_setup timer
    r=$(sed -n 's/^general_timing_on_standby=//p' "$O/saved-global.txt")
    case "$r" in 0|null) ;; *) line 100 "Refused: a shutdown timer is set (general_timing_on_standby=$r); close it first"; echo; exit 2 ;; esac
    pw_need_rule
    pw_clean_stale
    line 3 "Clearing logcat"
    pw_log_start
    trap stage3_exit EXIT      # from here: row 0 first, timer closed, dry flag deleted, saved keys back, HDMI1, light
    sh_ am force-stop $PKG      # no service or countdown left from an earlier run
    pw_wait_s 6 5 "Reading the first temperatures"

    # run 1: the countdown runs out as a dry run
    line 12 "Run 1: dry timer through our hook"
    pw_timer_start 1 12
    mark_log
    pw_wait_log 'Prism: countdown 10[[:space:]]*$' 45 22 "Run 1: waiting for the countdown window (20 s + one 5 s tick)" \
        || abort_stage3 "run 1: no 'countdown 10' line within 45 s ($(pw_last 'countdown|timer'))"
    pw_wait_log 'Prism: countdown [1-7][[:space:]]*$' 6 30 "Run 1: counting"
    pw_overlay window-run1.txt && pw_row PASS "run 1: countdown window shown (dumpsys window overlay)" "APPLICATION_OVERLAY of $PKG in window-run1.txt" \
        || pw_row FAIL "run 1: countdown window shown (dumpsys window overlay)" "no overlay window of $PKG (window-run1.txt)"
    if pw_wait_log 'countdown done ' 14 34 "Run 1: waiting for the end"; then
        l=$(pw_last 'countdown done ')
        case "$l" in *"dry_run=true"*) pw_row PASS "run 1: countdown done dry_run=true" "$l" ;;
                     *) pw_row FAIL "run 1: countdown done dry_run=true" "$l" ;; esac
    else
        pw_row FAIL "run 1: countdown done dry_run=true" "no 'countdown done' line"
    fi
    tail -n +$((MARK + 1)) "$LOG" > "$O/run1.txt"
    n=$(grep -cE 'Prism: countdown ([1-9]|10)[[:space:]]*$' "$O/run1.txt")
    [ "$n" = 10 ] && pw_row PASS "run 1: countdown 10..1" "10 lines" || pw_row FAIL "run 1: countdown 10..1" "$n lines"
    pw_wait_s 3 40 "Run 1: settling"
    v=$(pw_get general_timing_on_standby)
    [ "$v" = 0 ] && pw_row PASS "run 1: general_timing_on_standby back to 0" "$v" || pw_row FAIL "run 1: general_timing_on_standby back to 0" "'$v'"
    pw_overlay window-run1-after.txt && pw_row FAIL "run 1: window gone" "still shown" || pw_row PASS "run 1: window gone" "no overlay"
    [ "$v" = 0 ] && ! pw_overlay window-run1-after.txt && PW_TIMER=0
    [ "$PW_TIMER" = 0 ] || abort_stage3 "run 1 did not end cleanly (timer row '$v' or the window still shown)"

    # run 2: Cancel at <= 7
    line 46 "Run 2: dry timer, then Cancel"
    pw_timer_start 2 46
    mark_log
    pw_wait_log 'Prism: countdown 10[[:space:]]*$' 45 56 "Run 2: waiting for the countdown window" \
        || abort_stage3 "run 2: no 'countdown 10' line within 45 s"
    pw_wait_log 'Prism: countdown [1-7][[:space:]]*$' 8 64 "Run 2: waiting for 7" || abort_stage3 "run 2: no count <= 7"
    pw_overlay window-run2.txt && pw_row PASS "run 2: countdown window shown" "window-run2.txt" || pw_row FAIL "run 2: countdown window shown" "no overlay window"
    l=$(pw_last 'Prism: countdown [0-9]+[[:space:]]*$')
    # the Cancel press only when our countdown window has the focus (never a menu tile: DPAD_CENTER there acts on it)
    pw_menu_top && abort_stage3 "run 2: our power menu is on top before the Cancel press"
    pw_focus_prism || abort_stage3 "run 2: the focus is not Prism's window before the Cancel press ($PW_FOCUS)"
    sh_ input keyevent KEYCODE_DPAD_CENTER > /dev/null      # the window's Cancel has the focus
    if pw_wait_log 'countdown cancelled' 4 68 "Run 2: waiting for 'countdown cancelled'"; then
        pw_row PASS "run 2: Cancel at <= 7: countdown cancelled" "pressed at '$l'; $(pw_last 'countdown cancelled')"
    else
        pw_row FAIL "run 2: Cancel at <= 7: countdown cancelled" "no line after DPAD_CENTER at '$l'; closing through the hook"
        pw_timer_close
    fi
    pw_wait_s 3 72 "Run 2: settling"
    tail -n +$((MARK + 1)) "$LOG" > "$O/run2.txt"
    grep -q 'countdown done' "$O/run2.txt" && pw_row FAIL "run 2: no countdown end after Cancel" "$(grep 'countdown done' "$O/run2.txt" | tail -1 | sed 's/^.*Prism: //')" \
        || pw_row PASS "run 2: no countdown end after Cancel" "none"
    v=$(pw_get general_timing_on_standby)
    if [ "$v" = 0 ] && ! pw_overlay window-run2-after.txt; then pw_row PASS "run 2: timer closed, window gone" "general_timing_on_standby=0"; PW_TIMER=0
    else pw_row FAIL "run 2: timer closed, window gone" "general_timing_on_standby '$v'"; fi
    PW_PID_WATCH=0

    # the restore: hook timer 0 (`timer cmd=2`), Back, dry flag deleted, the saved keys, force-stop (pw_restore)
    PW_TIMER=1
    pw_finish
    v=$?
    l=$(cat "$O/timer-close-line.txt" 2>/dev/null)
    echo "restore: ${l:-no timer cmd=2 line}; keys after: $(tr '\n' ' ' < "$O/timer-after.txt" 2>/dev/null)"
    return $v
}

# ---------------------------------------------------------------------------------------------------------------
stage3_power_off() {
    local i n v l t0 ok
    pw_setup off
    [ "$PW_LIGHT_OK" = 1 ] || { line 100 "Refused: saved light values '$L_SAVED' are unusable: they could not be put back after the power-on"; echo; exit 2; }
    [ -f "$LIGHT_JAVA" ] || { line 100 "Refused: $LIGHT_JAVA missing (needed for the light restore)"; echo; exit 2; }
    pw_confirm "The projector will power off. Are you next to it?"
    pw_clean_stale
    for i in 1 2 3 4 5; do echo "fan${i}_percent=$(pw_get fan${i}_percent)"; done > "$O/fans-before.txt"
    echo "fan_speed_mode=$(sh_ getprop smc.hardware.projector.fan_speed_mode)" >> "$O/fans-before.txt"
    line 4 "Clearing logcat, streaming the temperatures"
    pw_log_start
    trap stage3_exit EXIT
    pw_wait_s 12 6 "Reading the first temperatures"
    photo before-off

    line 14 "Turn Off through our hook (armed for this one call)"
    mark_log
    sh_ settings put global prism_power_off_armed 1 > /dev/null
    sh_ am start -n $PKG/.PowerMenuHook --ei tile 2 --ez confirm_off true > /dev/null
    for ((i = 0; i < 10; i++)); do
        tail -n +$((MARK + 1)) "$LOG" | grep -qE 'power op=off result=|power menu hook tile=2 refused' && break
        perl -e 'select(undef, undef, undef, 0.5)'
    done
    sh_ settings delete global prism_power_off_armed > /dev/null      # at once (adb may drop any moment now)
    l=$(pw_last 'power op=off result=|power menu hook tile=2 refused')
    case "$l" in *"result=ok"*) ;; *) pw_row FAIL "Turn Off sent (power op=off)" "${l:-no line}"; abort_stage3 "Turn Off not sent: ${l:-no line}" ;; esac

    line 20 "Recording until adb drops"
    t0=$(date +%s); n=0
    while [ $(($(date +%s) - t0)) -lt 120 ]; do
        line 20 "Shutting down: recording the log until adb drops ($(($(date +%s) - t0)) s)"
        if [ "$(timeout 6 $A shell echo ok 2>/dev/null | tr -d '\r')" = ok ]; then n=0; else n=$((n + 1)); fi
        [ $n -ge 3 ] && break
        perl -e 'select(undef, undef, undef, 2)'
    done
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null; lpid=
    [ $n -ge 3 ] || abort_stage3 "the projector was still answering adb 120 s after the Turn Off"
    pw_row PASS "Turn Off sent (power op=off)" "$(grep -E 'Prism: power op=off' "$LOG" | tail -1 | sed 's/^.*Prism: //')"
    l=$(grep -E 'chroma: power op=off' "$LOG" | tail -1 | sed 's/^.*chroma:/chroma:/')
    [ -n "$l" ] && pw_row PASS "framework: chroma: power op=off" "$l" || pw_row FAIL "framework: chroma: power op=off" "no line before adb dropped"
    l=$(grep -E 'ShutDownService' "$LOG" | tail -1 | cut -c1-160)
    [ -n "$l" ] && pw_row PASS "VAVA's ShutDownService ran (log)" "$l" || pw_row FAIL "VAVA's ShutDownService ran (log)" "no ShutDownService line before adb dropped"
    grep -E 'power op=|chroma: power|ShutDownService|ShutDownActivity' "$LOG" > "$O/off-lines.txt"
    pw_row PASS "adb dropped" "$(($(date +%s) - t0)) s after the Turn Off"

    echo
    echo ">>> The projector is off. Press its power button now (the script waits up to $((POWER_ON_WAIT_S / 60)) min)."
    t0=$(date +%s)
    while :; do
        i=$(($(date +%s) - t0))
        [ $i -lt $POWER_ON_WAIT_S ] || abort_stage3 "the projector did not come back within $((POWER_ON_WAIT_S / 60)) min"
        line $((24 + i * 10 / POWER_ON_WAIT_S)) "Waiting for you to press the power button, then for Android ($((i / 60)) min $((i % 60)) s)"
        timeout 8 $ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
        [ "$(sh_ getprop sys.boot_completed)" = 1 ] && break
        perl -e 'select(undef, undef, undef, 4)'
    done
    pw_row PASS "powered on again, boot completed" "$((i / 60)) min $((i % 60)) s after the drop"

    # from here: the boot log (whole buffer, kept) and the 10-minute watch; rise is warm-up, only the absolute limits
    LOG="$O/logcat-boot.txt"; TLOG="$O/temps-boot.txt"; : > "$TLOG"
    MAX_RISE=999; NO_TEMP_S=15; NO_TEMP_FIRST_S=180
    pw_log_start keep
    pw_disarm && pw_row PASS "prism_power_off_armed gone after the power-on" "null" || pw_row FAIL "prism_power_off_armed gone after the power-on" "still set"
    line 36 "Boot lines"
    MARK=0
    pw_wait_log 'PoweronService running' 120 36 "Waiting for 'ChromaSmc: PoweronService running'" \
        && pw_row PASS "PoweronService started" "$(pw_last 'PoweronService running' | sed 's/^.*ChromaSmc/ChromaSmc/')" \
        || pw_row FAIL "PoweronService started" "no line within 120 s of boot completed"
    pw_wait_log 'boot input wake=.* target=' 60 38 "Waiting for the boot input line" \
        && pw_row PASS "boot input line" "$(pw_last 'boot input wake=')" \
        || pw_row FAIL "boot input line" "no 'boot input ... target=' line"

    line 40 "10 minutes of temperatures"
    : > "$O/temps-boot-soak.txt"
    n=$(wc -l < "$TLOG" | tr -d ' ')
    t0=$(date +%s)
    while [ $(($(date +%s) - t0)) -lt $POWER_SOAK_S ]; do
        i=$(($(date +%s) - t0))
        line $((40 + i * 40 / POWER_SOAK_S)) "Watching temperatures after the power-on ($((i / 60)) min $((i % 60)) s of $((POWER_SOAK_S / 60)) min; last $(tail -1 "$TLOG" | sed 's/.*temperatures=//')"
        perl -e 'select(undef, undef, undef, 1)'
        pw_guard
        if grep -qE 'TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage' "$LOG"; then
            abort_stage3 "SmcService temperature warning after the power-on: $(grep -m1 -E 'TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage' "$LOG" | cut -c1-160)"
        fi
    done
    tail -n +$((n + 1)) "$TLOG" > "$O/temps-boot-soak.txt"
    for i in 1 2 3 4 5; do echo "fan${i}_percent=$(pw_get fan${i}_percent)"; done > "$O/fans-after.txt"
    echo "fan_speed_mode=$(sh_ getprop smc.hardware.projector.fan_speed_mode)" >> "$O/fans-after.txt"
    line 82 "Light: the saved values"
    l=$(light_get)
    pw_row INFO "light after the power-on (PoweronService)" "'$l' (saved '$L_SAVED')"
    # the light restore needs Prism's own readings (light screen); the rise rule does not apply after a cold start
    NO_TEMP_S=25
    pw_finish
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 remote (remote pairing rewrite, Task 7). READ-ONLY on Bluetooth and the network: never unpairs, bonds,
# scans, presses Retry, sends AUTOPAIR_RESCAN, presses Home or changes Wi-Fi/Ethernet/IP. Takes the device lock
# (tools/device-lock.sh, holder remote-check) with an EXIT trap that releases it, closes our screens and ends on
# LiveTV (am start -n org.prism.projector/.InputsHook --ei pick 7).
#   stage3 remote        snapshots before/after (settings bluetooth_on, persist.bluetooth.autopair, autopair_status, the
#                        bonded devices of dumpsys bluetooth_manager, `dumpsys input | grep -c "VAVA Remote"`, pidof
#                        com.mediatek.autopair); then through the test hooks only: the overlay (.RemotePairHook, extra fake)
#                        waiting (no extra), bonding, bonding,bonded,hid (success), bonding,none (failure); the setup page
#                        (.SetupHook with dry_run, dry_step remote, remote_look searching | paired | failed: setup has no
#                        "bonding" look; nothing is written); one adb screencap per view; a real BT_PAIRED broadcast while
#                        the real (non-hook) overlay waits: it may reach PAIRING, never SUCCESS (skipped with an INFO row when
#                        the shell may not start the real overlay). Each screen is closed with Back.
#   stage3 remote user   USER PRESENT (typed yes): the checks that need a real pairing, started by the user with the
#                        remote's own keys. We only read windows, the log and screencaps. See stage3_remote_user.
# ---------------------------------------------------------------------------------------------------------------
REM_LOCK=${REMOTE_CHECK_LOCK:-$CHROMA_REPO/tools/device-lock.sh}
REM_NAP=${REMOTE_CHECK_NAP:-1}          # test knob: scales every sleep
REM_LOCKED=0; REM_CLEANED=0; REM_OPEN=0

rem_sleep() { perl -e 'select(undef, undef, undef, $ARGV[0] * $ARGV[1])' "$1" "$REM_NAP"; }

# rem_wait REGEX TRIES PCT LABEL: until a line after the mark matches (grep basic regex); 1 when it never does
rem_wait() {
    local i
    for ((i = 0; i < $2; i++)); do
        tail -n +$((MARK + 1)) "$LOG" | grep -q -e "$1" && return 0
        line $3 "$4 ($((i + 1))/$2)"
        rem_sleep 1
    done
    tail -n +$((MARK + 1)) "$LOG" | grep -q -e "$1"
}

# rem_top: the resumed activity line (read only)
rem_top() { sh_ 'dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"'; }

# rem_cleanup: once; whatever ended the run. Back for a screen left open (never Home), our app stopped, LiveTV, lock released.
rem_cleanup() {
    [ "$REM_CLEANED" = 1 ] && return 0
    REM_CLEANED=1
    if [ -n "$A" ]; then
        [ "$REM_OPEN" = 1 ] && case "$(rem_top)" in *RemotePair*|*SetupActivity*) sh_ input keyevent KEYCODE_BACK > /dev/null ;; esac
        sh_ am force-stop $PKG > /dev/null
        sh_ am start -n $PKG/.InputsHook --ei pick 7 --ez force true > /dev/null
    fi
    [ "$REM_LOCKED" = 1 ] && bash "$REM_LOCK" release remote-check > /dev/null
    return 0
}

# EXIT-trap restore (stage3_exit): the stage writes nothing, so "restored" means screens closed and lock released
rem_restore() {
    rem_cleanup
    RESTORE_OK=1
    echo "nothing was written (read-only); our screens are closed, LiveTV is up, the device lock is released"
}

# rem_state NAME: read only snapshot -> remote-state-NAME.txt, bt-state-NAME.txt, bluetooth_on-NAME.txt
rem_state() {
    {
        echo "bluetooth_on=$(sh_ settings get global bluetooth_on)"
        echo "persist.bluetooth.autopair=$(sh_ getprop persist.bluetooth.autopair)"
        echo "autopair_status=$(sh_ settings get global autopair_status)"
        echo "input_vava_remote=$(sh_ 'dumpsys input | grep -c "VAVA Remote"' | tr -d ' ')"
        echo "autopair_pid=$(sh_ pidof com.mediatek.autopair | tr -d ' ')"
    } > "$O/remote-state-$1.txt"
    bt_state "$1"
}

# rem_back TAG: Back (never Home); did our screen take it, and did it close
rem_back() {
    mark_log
    sh_ input keyevent KEYCODE_BACK > /dev/null
    rem_wait "Prism: remote back view=" 4 $1 "Back on the $2 screen"
    local acc=0 i top=
    tail -n +$((MARK + 1)) "$LOG" | grep -q "Prism: remote back view=" && acc=1
    for ((i = 0; i < 6; i++)); do
        top=$(rem_top)
        case "$top" in ''|*RemotePair*) rem_sleep 1 ;; *) break ;; esac
    done
    case "$top" in '') printf '%s\t%s\t?\t%s\n' "$2" "$acc" "top activity unreadable" >> "$O/backs.tsv" ;;
                   *RemotePair*) printf '%s\t%s\t0\t%s\n' "$2" "$acc" "still on top" >> "$O/backs.tsv" ;;
                   *) printf '%s\t%s\t1\t%s\n' "$2" "$acc" "closed" >> "$O/backs.tsv" ;; esac
}

# rem_overlay TAG FAKE WANTVIEW PCT: the overlay through .RemotePairHook; an empty FAKE sends no extra (waiting)
rem_overlay() {
    local tag=$1 fake=$2 want=$3 pct=$4 got
    line $pct "Overlay $tag (test hook)"
    mark_log
    if [ -n "$fake" ]; then sh_ am start -W -n $PKG/.RemotePairHook --es fake "$fake" > "$O/am-start-$tag.txt"
    else sh_ am start -W -n $PKG/.RemotePairHook > "$O/am-start-$tag.txt"; fi
    REM_OPEN=1
    rem_wait "Prism: remote view " 12 $pct "Waiting for the $tag overlay"
    got=$(tail -n +$((MARK + 1)) "$LOG" | sed -n 's/.*Prism: remote view \([A-Z]*\).*/\1/p' | tail -1)
    printf '%s\t%s\t%s\n' "overlay $tag" "$want" "${got:-none}" >> "$O/views.tsv"
    rem_sleep 3                                  # settled; for success also past the session's Back guard
    timeout 30 $A exec-out screencap -p > "$O/overlay-$tag.png" 2>/dev/null
    rem_back $((pct + 3)) "overlay $tag"
    REM_OPEN=0
}

# rem_setup TAG LOOK PCT: the setup page on the Connect remote step, drawn from sample data (dry run: nothing written)
rem_setup() {
    local tag=$1 look=$2 pct=$3 got=none top
    line $pct "Setup page $tag (test hook, dry run)"
    mark_log
    sh_ am start -W -n $PKG/.SetupHook --ez dry_run true --es dry_step remote --es remote_look "$look" > "$O/am-start-setup-$tag.txt"
    REM_OPEN=1
    rem_wait "Prism: setup \(show\|step\) remote" 12 $pct "Waiting for the setup $tag page" && got=remote
    printf '%s\t%s\t%s\n' "setup $tag" remote "$got" >> "$O/views.tsv"
    rem_sleep 3
    timeout 30 $A exec-out screencap -p > "$O/setup-$tag.png" 2>/dev/null
    sh_ input keyevent KEYCODE_BACK > /dev/null           # Back on setup goes to the step before: our app is stopped to close it
    rem_sleep 1
    sh_ am force-stop $PKG > /dev/null
    REM_OPEN=0
    top=$(rem_top)
    case "$top" in '') printf '%s\t-\t?\t%s\n' "setup $tag" "top activity unreadable" >> "$O/backs.tsv" ;;
                   *SetupActivity*) printf '%s\t-\t0\t%s\n' "setup $tag" "setup still on top" >> "$O/backs.tsv" ;;
                   *) printf '%s\t-\t1\t%s\n' "setup $tag" "setup closed (Back, then force-stop of our app)" >> "$O/backs.tsv" ;; esac
}

# rem_broadcast PCT: the real overlay (not the hook) waits; a real BT_PAIRED broadcast may reach PAIRING, never SUCCESS
rem_broadcast() {
    local pct=$1 out
    line $pct "Real overlay and a BT_PAIRED broadcast"
    mark_log
    out=$(sh_ am start -W -n $PKG/.RemotePairActivity 2>&1)
    REM_OPEN=1
    if echo "$out" | grep -qi "permission\|denied\|SecurityException"; then
        printf 'skip\t%s\n' "the shell may not start the real overlay (BLUETOOTH_PRIVILEGED); this check needs a real pairing: stage3 remote user" > "$O/broadcast.tsv"
        sh_ am force-stop $PKG > /dev/null
    elif rem_wait "Prism: remote overlay device=" 8 $pct "Waiting for the real overlay"; then
        mark_log
        sh_ am broadcast -a com.smc.action.BT_PAIRED > "$O/am-broadcast.txt"
        rem_sleep 3
        timeout 30 $A exec-out screencap -p > "$O/overlay-broadcast.png" 2>/dev/null
        local views
        views=$(tail -n +$((MARK + 1)) "$LOG" | sed -n 's/.*Prism: remote [^ ]* view=\([A-Z]*\).*/\1/p; s/.*Prism: remote view \([A-Z]*\).*/\1/p' | sort -u | tr '\n' ' ')
        if echo "$views" | grep -q SUCCESS; then printf 'bad\t%s\n' "BT_PAIRED alone reached SUCCESS (views: $views)" > "$O/broadcast.tsv"
        else printf 'ok\t%s\n' "views after the broadcast: ${views:-none (no line)}" > "$O/broadcast.tsv"; fi
        rem_back $((pct + 3)) "overlay real"
    else
        printf 'bad\t%s\n' "the real overlay did not start: $(echo "$out" | head -2 | tr '\n' ' ' | cut -c1-140)" > "$O/broadcast.tsv"
        sh_ am force-stop $PKG > /dev/null
    fi
    REM_OPEN=0
}

# rem_begin NAME: the shared start of both modes: lock, trap, connect, log, state before
rem_begin() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-$1-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
    STAGE3_NAME=REMOTE; RESTORE_FN=rem_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; REM_CLEANED=0; REM_OPEN=0
    : > "$O/views.tsv"; : > "$O/backs.tsv"
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    # first setup must be really complete before anything stops our app or starts LiveTV (read only here)
    local usc dp psd
    usc=$(sh_ settings get secure user_setup_complete); dp=$(sh_ settings get global device_provisioned); psd=$(sh_ settings get global prism_setup_done)
    if [ "$usc" != 1 ] || [ "$dp" != 1 ] || [ "$psd" != 1 ]; then
        line 100 "first setup is not complete"; echo
        echo "ABORT: user_setup_complete='$usc' device_provisioned='$dp' prism_setup_done='$psd' (all three must be 1). Nothing was touched."
        exit 2
    fi
    case "$(rem_top)" in *SetupActivity*) echo "ABORT: Prism's setup is on screen. Nothing was touched."; exit 2 ;; esac
    line 1 "Taking the device lock"
    # REMOTE_CHECK_LOCK_HELD=NAME: the caller (tools/post-install-check.sh, holder post-install) holds the lock for its
    # whole run and runs this stage inside it; taking it again would wait 600 s and abort. When the lock file really
    # names that holder, run under it and leave the release to the caller (REM_LOCKED stays 0).
    if [ -n "${REMOTE_CHECK_LOCK_HELD:-}" ] \
        && [ "$(bash "$REM_LOCK" who 2>/dev/null | cut -d' ' -f1)" = "$REMOTE_CHECK_LOCK_HELD" ]; then
        echo; echo "device lock held by the caller ($REMOTE_CHECK_LOCK_HELD): used, not taken or released here"
    elif timeout 600 bash "$REM_LOCK" take remote-check > /dev/null; then REM_LOCKED=1
    else echo "ABORT: the device lock could not be taken. Nothing was touched."; exit 2; fi
    trap stage3_exit EXIT      # from here, whatever ends the run: screens closed, LiveTV, lock released
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    rem_state before
    line 4 "Clearing logcat"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -pe 'BEGIN{$|=1} s/ Prism +: / Prism: /' > "$LOG") &
    lpid=$!
    mark_log
    fresh_stop     # fresh screens, nothing left over from an earlier run
}

# rem_end: the common end: state after, collect, close, table
rem_end() {
    line 90 "Reading the state after"
    rem_state after
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    if comm -13 <(sort "$O/dropbox-before.txt") <(sort "$O/dropbox-after.txt") | grep -Eqi 'crash|anr|tombstone'; then
        sh_ dumpsys dropbox --print > "$O/dropbox-print-after.txt"
    fi
    sh_ pidof $PKG > "$O/our-pid-after.txt"
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    rem_cleanup
    kill $lpid 2>/dev/null; wait $lpid 2>/dev/null
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
}

stage3_remote() {
    local rc
    case "$1" in user) stage3_remote_user; return $? ;; ''|read) ;; *) echo "usage: $0 stage3 remote | stage3 remote user"; return 2 ;; esac
    rem_begin remote
    rem_overlay waiting   ""                     WAITING 8
    rem_overlay bonding   "bonding"              PAIRING 22
    rem_overlay success   "bonding,bonded,hid"   SUCCESS 36
    rem_overlay failure   "bonding,none"         FAILED  50
    rem_setup   searching searching 64
    rem_setup   paired    paired    70
    rem_setup   failed    failed    76
    rem_broadcast 82
    rem_end
    stage3_remote_table
    rc=$?
    stage3_remote_manual
    return $rc
}

# What a read-only run cannot see: the checks that need a real pairing (stage3 remote user)
stage3_remote_manual() {
    cat <<'MANUAL'

Not covered here (they need a real pairing; run: tools/projector-check.sh stage3 remote user, user present):
  1. Back during pairing: AutoPair's own result window shows.
  2. Pairing while setup's "Connect remote" step is on screen: nothing from us shows.
  3. Pairing on another setup step: our overlay shows.
  4. A system dialog on top after the 2 s grace: only one window shows.
  5. Compare the screencaps (overlay-*.png, setup-*.png) with VAVA's overlay (layout dumps in build/vava-res).
MANUAL
}

stage3_remote_table() {
    { cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
def kv(n):
    return dict(l.split("=", 1) for l in rd(n).splitlines() if "=" in l)
def tsv(n):
    return [l.split("\t") for l in rd(n).splitlines() if l.strip()]
log = rd("logcat.txt").replace("\r", "")
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
b, a = kv("remote-state-before.txt"), kv("remote-state-after.txt")
# 1. AutoPair alive and not restarted
pb, pa = b.get("autopair_pid", ""), a.get("autopair_pid", "")
row("PASS" if pa and pa == pb else "FAIL", "AutoPair alive, not restarted", "pid before %s, after %s" % (pb or "none", pa or "none"))
# 2. the remote: bonded and HID connected, before and after
def remote(st, bt):
    inp = int(st.get("input_vava_remote", "0") or 0)
    bonded = "vava remote" in bt.lower() or (int(re.search(r"bonded=(\d+)", bt).group(1) if re.search(r"bonded=(\d+)", bt) else 0) >= 1 and inp > 0)
    return bonded, inp > 0
for when, st in (("before", b), ("after", a)):
    bonded, hid = remote(st, rd("bt-state-%s.txt" % when))
    row("PASS" if bonded else "FAIL", "remote bonded (%s)" % when, "bonded %s" % bonded)
    row("INFO", "remote HID connected (%s; an idle bonded remote is normal)" % when,
        "input device present %s (VAVA Remote lines in dumpsys input: %s)" % (hid, st.get("input_vava_remote", "?")))
# 3. snapshots identical
STABLE = ("bluetooth_on", "persist.bluetooth.autopair", "autopair_status", "autopair_pid")   # input/HID state may flip when the idle remote reconnects
sb = {k: b.get(k) for k in STABLE}; sa = {k: a.get(k) for k in STABLE}
same = [n for n in ("bt-state", "bluetooth_on") if rd("%s-before.txt" % n) and rd("%s-before.txt" % n) == rd("%s-after.txt" % n)]
diff = [k for k in STABLE if sb[k] != sa[k]] + [n for n in ("bt-state", "bluetooth_on") if n not in same]
row("PASS" if not diff and sb["bluetooth_on"] is not None else "FAIL", "snapshots identical before/after (settings, props, bonded list, AutoPair pid)",
    "equal" if not diff else "differ: " + ", ".join(diff))
# 4. each view logged as expected
want = ["overlay waiting", "overlay bonding", "overlay success", "overlay failure", "setup searching", "setup paired", "setup failed"]
views = {r[0]: r[1:] for r in tsv("views.tsv") if len(r) >= 3}
for v in want:
    w, g = (views.get(v) or ["?", "not run"])[:2]
    row("PASS" if g == w else "FAIL", "view logged as expected: %s" % v, "wanted %s, got %s" % (w, g))
# 5. Back closed each screen
backs = {r[0]: r[1:] for r in tsv("backs.tsv") if len(r) >= 3}
for v in want:
    r = backs.get(v)
    if r and r[1] == "?":
        row("INFO", "closed with Back: %s" % v, "unknown: %s" % (r[2] if len(r) > 2 else ""))
    else:
        row("PASS" if r and r[0] in ("1", "-") and r[1] == "1" else "FAIL", "closed with Back: %s" % v, (r[2] if r and len(r) > 2 else "not run"))
# 6. the real broadcast
bc = tsv("broadcast.tsv")
if bc:
    st, det = (bc[0] + [""])[:2]
    row({"ok": "PASS", "bad": "FAIL"}.get(st, "INFO"), "BT_PAIRED broadcast leaves the overlay at PAIRING at most" if st != "skip" else "BT_PAIRED broadcast on the real overlay (skipped)", det)
else:
    row("FAIL", "BT_PAIRED broadcast on the real overlay", "not run")
# 7. no real rescan request, only the test line
real = [l for l in log.splitlines() if re.search(r"Prism\s*: remote rescan requested", l)]
row("PASS" if not real else "FAIL", "no 'remote rescan requested' line (only '(test)')", "none" if not real else real[0][:140])
row("INFO", "'rescan skipped (test)' lines", str(len(re.findall(r"remote rescan skipped \(test\)", log))))
# 8. no new dropbox crash for our app
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and re.search(r"crash|anr|tombstone", entry.match(l).group(1), re.I)]
ours = bool(new) and "org.prism.projector" in rd("dropbox-print-after.txt")
row("FAIL" if ours else "PASS", "no new dropbox crash for org.prism.projector",
    ("new crash entries mention our app: " + "; ".join(new[:3])) if ours else (("%d new crash entries, none naming our app" % len(new)) if new else "none"))
crash = rd("crash-buffer.txt")
row("PASS" if "org.prism.projector" not in crash else "FAIL", "no crash-buffer lines for our app", "clean" if "org.prism.projector" not in crash else "see crash-buffer.txt")
fatal = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or ("AndroidRuntime" in l and "org.prism.projector" in l)]
row("PASS" if not fatal else "FAIL", "no AndroidRuntime error", fatal[0][:120] if fatal else "none")
# 9. avc
avc = [l for l in log.splitlines() if "avc:" in l and re.search(r"prism\.projector|org\.prism", l)]
row("PASS" if not avc else "FAIL", "no avc: lines naming org.prism.projector", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
# 10. screencaps: one per view
caps = ["overlay-waiting", "overlay-bonding", "overlay-success", "overlay-failure", "setup-searching", "setup-paired", "setup-failed"]
bad = [c for c in caps if not (os.path.exists(os.path.join(O, c + ".png")) and os.path.getsize(os.path.join(O, c + ".png")) > 1000
       and open(os.path.join(O, c + ".png"), "rb").read(4) == b"\x89PNG")]
row("PASS" if not bad else "FAIL", "one screencap per view (adb screencap)", "all %d in %s" % (len(caps), O) if not bad else "missing or empty: " + ", ".join(bad))
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))
w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 REMOTE %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# rem_win: the windows of interest right now: counts of our overlay, AutoPair's own window and our setup, from the window dump
rem_win() {
    sh_ 'dumpsys window windows' > "$O/windows-$1.txt"
    printf '%s\t%s\t%s\t%s\n' "$1" \
        "$(grep -Ec '^ *Window #[0-9]+ Window\{.*RemotePairActivity' "$O/windows-$1.txt")" \
        "$(grep -Ec '^ *Window #[0-9]+ Window\{.*com\.mediatek\.autopair' "$O/windows-$1.txt")" \
        "$(grep -Ec '^ *Window #[0-9]+ Window\{.*SetupActivity' "$O/windows-$1.txt")" >> "$O/win.tsv"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 remote user: USER PRESENT. Four checks that need a real pairing. The user starts each pairing with the
# remote's own keys; this script never unpairs, bonds, scans or presses a key on the projector. After each step it
# reads the log, the windows and one adb screencap. Reads stdin: a typed `yes` first, then Enter after each step.
# ---------------------------------------------------------------------------------------------------------------
stage3_remote_user() {
    local ans rc
    echo "USER PRESENT. Each check below needs a real remote pairing that YOU start with the remote's own keys."
    echo "Nothing here unpairs, bonds or scans; if the remote must be unpaired first, do that yourself in Prism's Bluetooth menu."
    echo "At the end our app is force-stopped and LiveTV is started: do not leave the setup wizard half done on this projector."
    printf 'Type yes to start: '
    read -r ans
    [ "$ans" = yes ] || { echo "not started"; return 2; }
    rem_begin remote-user
    : > "$O/win.tsv"; : > "$O/user.tsv"
    rem_user_step back "1/4 BACK DURING PAIRING: start a pairing, press Back on the overlay while it shows 'pairing', then press Enter here." 14
    rem_user_step setupremote "2/4 SETUP REMOTE STEP: open setup on 'Connect remote' (Settings, setup), start a pairing, press Enter here while it pairs." 34
    rem_user_step setupother "3/4 OTHER SETUP STEP: open setup on another step (not 'Connect remote'), start a pairing, press Enter while the overlay shows." 54
    rem_user_step dialog "4/4 SYSTEM DIALOG ON TOP: start a pairing, wait 3 s, open a system dialog over it (for example the volume panel or Bluetooth dialog), press Enter while both show." 74
    rem_end
    stage3_remote_user_table
    rc=$?
    return $rc
}

# rem_user_step NAME TEXT PCT: print the instruction, wait for Enter, then read what is on screen
rem_user_step() {
    local ans
    line $3 "Step $1: waiting for you"; echo
    echo "$2"
    mark_log
    read -r ans
    rem_win "$1"
    timeout 30 $A exec-out screencap -p > "$O/user-$1.png" 2>/dev/null
    rem_sleep 1                                          # let logcat catch up
    tail -n +$((MARK + 1)) "$LOG" | grep -e 'Prism *: remote ' -e 'Prism *: setup remote' > "$O/lines-$1.txt"
}

stage3_remote_user_table() {
    { cat <<'PY'
import os, re, sys
O = sys.argv[1]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
win = {r[0]: [int(x) for x in r[1:4]] for r in (l.split("\t") for l in rd("win.tsv").splitlines() if l.strip()) if len(r) >= 4}
rows = []
def row(result, name, detail):
    rows.append((result, name, detail))
def lines(n):
    return rd("lines-%s.txt" % n).splitlines()
w = win.get("back")
back = [l for l in lines("back") if re.search(r"remote back view=(WAITING|PAIRING)", l)]
row("PASS" if back and w and w[0] == 0 and w[1] >= 1 else "FAIL", "Back during pairing shows AutoPair's own result window",
    "back lines %d; overlay windows %s, AutoPair windows %s" % (len(back), w[0] if w else "?", w[1] if w else "?"))
w = win.get("setupremote")
started = [l for l in lines("setupremote") if "remote overlay device=" in l]
row("PASS" if w and w[0] == 0 and w[1] == 0 and w[2] >= 1 and not started else "FAIL", "pairing on setup's Connect remote step shows nothing from us",
    "overlay starts %d; windows: overlay %s, AutoPair %s, setup %s" % (len(started), *(w if w else ("?", "?", "?"))))
w = win.get("setupother")
started = [l for l in lines("setupother") if "remote overlay device=" in l]
row("PASS" if w and w[0] >= 1 and started else "FAIL", "pairing on another setup step shows our overlay",
    "overlay starts %d; windows: overlay %s, AutoPair %s, setup %s" % (len(started), *(w if w else ("?", "?", "?"))))
w = win.get("dialog")
row("PASS" if w and w[0] + w[1] == 1 else "FAIL", "system dialog on top after the 2 s grace: only one window shows",
    "overlay windows %s + AutoPair windows %s (must be 1 in all)" % (w[0] if w else "?", w[1] if w else "?"))
real = [l for l in rd("logcat.txt").splitlines() if re.search(r"Prism\s*: remote rescan requested", l)]
row("INFO", "'remote rescan requested' lines (the user may have pressed Retry)", str(len(real)))
for n in ("back", "setupremote", "setupother", "dialog"):
    p = os.path.join(O, "user-%s.png" % n)
    row("PASS" if os.path.exists(p) and os.path.getsize(p) > 1000 else "FAIL", "screencap %s" % n, p)
b, a = rd("remote-state-before.txt"), rd("remote-state-after.txt")
row("INFO", "autopair pid before/after", "%s / %s" % (re.findall(r"autopair_pid=(\S*)", b), re.findall(r"autopair_pid=(\S*)", a)))
wd = max(len(r[1]) for r in rows)
for r in rows:
    print("%-4s  %-*s  %s" % (r[0], wd, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 REMOTE USER %s (%d FAIL, logs in %s)" % ("PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

# ---------------------------------------------------------------------------------------------------------------
# stage3 hdmimenu (Prism HDMI menu, plan docs/superpowers/plans/2026-12-18-prism-hdmi-menu.md Task 8, group A).
# Start it with an input playing in LiveTV (TurnkeyUiMainActivity on top), the hooked LiveTV (hook-livetv.py target
# 16) and the Prism build with START_INPUT = 2 installed. Keys sent: MENU, DPAD_UP/DOWN, DPAD_CENTER (OK) and Back.
# Never Home. Never presses anything inside Light, Audio, Keystone or Focus but Back (Keystone's Back is VAVA's own
# leave: it saves the keystone it read). Takes the device lock (tools/device-lock.sh, holder hdmimenu-check; under
# tools/post-install-check.sh REMOTE_CHECK_LOCK_HELD names the caller's hold). Whatever ends the run (EXIT trap):
# Back while one of our screens is on top, `am start -n org.prism.projector/.InputsHook --ei pick N` (N = the input
# found, 7 when it was not a bar input), general_last_channel and the three CEC keys put back as found and read
# back, the lock released. The CEC keys are saved by every stage before its first key, and only when each is null,
# 0 or 1 (read twice; else nothing is saved and the cec stage presses nothing). The end restore cannot be stopped
# (INT/TERM ignored), is marked done only at its end, reconnects adb once when it has dropped, and when adb stays
# away prints NOT RESTORED with the commands to run. Never hangs: every adb shell call is bounded (30 s; one that
# times out stops the stage at the next key or wait), a stage stops past HDMIMENU_CHECK_MAX_S (1200 s), the end
# restore gives up on adb after 120 s, and its logcat capture (adb logcat and the perl filter) is killed as a tree.
# The panel is checked by `adb screencap` and `uiautomator dump` (the TV picture is black in screencaps, the panel
# is not); the camera is not used. MonitorService temperatures are watched every half second (absolute limits,
# rise <= 3 C, no gap over 25 s), as for the other stages.
#   stage3 hdmimenu read  writes nothing. MENU opens our panel (log `hdmi menu shown`, ImageActivity on top, LiveTV
#           state=PAUSED stopped=false); rows= are the 11 rows (9 on AV, input 2); values= cec equals settings
#           hdmi_control_keyevent (null = 0); MENU again closes it and it does not reopen; Back on the panel gives
#           LiveTV (never Prism Settings); OK on Image Mode opens Image Settings (its title on screen), Back returns to
#           the panel with the focus on Image Mode, MENU inside Image Settings closes everything; Light, Audio,
#           Keystone, Focus: OK opens the screen, the panel is not drawn under it, Back returns to the panel with the
#           focus kept on that row (uiautomator focused node), Back again gives LiveTV; held MENU (--longpress) in
#           LiveTV opens the panel once and it stays; held MENU on the panel closes it and it does not reopen; "cold
#           MENU" twice (`am kill` of Prism, InputsHook pick of the input found, MENU at once): the panel shows at
#           once, then Light (resp. Audio), reached with a checked focus, is opened before the TvConfig door opens
#           (no screencap between MENU and OK): the panel must not be drawn under the bar (no `hdmi menu shown`
#           while it is up; the door logs "shown on return"), Back shows it with tv=ok and the focus kept (screencap
#           then). `am kill`, not force-stop: it keeps Prism's alarms and services (a sleep timer); when a service
#           keeps Prism running the cold rows are INFO "not exercised". The panel's title is the input's name and
#           the line under it the CEC device's name (dumpsys hdmi_control display_name) when there is one. OK is
#           pressed only on a checked focus; any Prism `write global` line FAILs the stage. The VAVA fallback
#           (Prism missing) is MANUAL.
#   stage3 hdmimenu cec   (HDMI only; SKIP on AV) saves hdmi_control_keyevent, hdmi_control_auto_wakeup_enabled and
#           hdmi_control_auto_device_off_enabled; on the panel's CEC Function row, OK must flip all three (write lines
#           result=ok, read back with settings get), OK again puts the switch back; then the three keys are put back
#           exactly as saved (settings put / delete, read back), also from the EXIT trap, with a loud NOT RESTORED
#           and the commands when they do not read back. LiveTV's own keyevent log lines are INFO.
#   stage3 hdmimenu aspect   (plan Task 9: the first group-B write) saves Settings picture_format and, through
#           `.ImageHook --ei org.prism.projector.image.start 2 --ez status true` after `am kill`, the TvConfig aspect
#           (HDMIMENU_ASPECT_KEY, default g_fusion_picture__pictrue_format; g_video__screen_mode is the fallback when
#           the picture does not change); no write when it is not one of VAVA's six values (10 8 3 1 9 7), nor when
#           picture_format is set and differs from TvConfig pictrue_format (HdmiBridge copies any picture_format
#           there, so putting it back could leave another value). A screen-mode run also checks pictrue_format at the
#           end against the start. Hook part:
#           `--es tv KEY --ei value V1` (V1 = 4:3 = 8, or 16:9 = 10 when it is 8 already) must log result=ok, camera
#           photos aspect-start / aspect-V1 (MANUAL: the picture is narrower or wider), `--ez undo true` must log
#           `image undo done ok` with TvConfig and picture_format back. Panel part: MENU, Aspect ratio row, OK opens
#           the list with the focus on the value read, one Down (Up on Auto), OK must write TvConfig then
#           picture_format with the same value (both result=ok, in that order, settings read back), then the hook's
#           undo (same session, the list still open) puts both back; Back shows the panel, Back gives LiveTV. One key
#           per write, temperatures checked before every key and hook request. Whatever ends the run: the session's
#           undo, then picture_format put back as found (settings put / delete), then TvConfig written back to the
#           value found when it still differs, each read back (loud NOT RESTORED with the commands), Back to LiveTV,
#           InputsHook pick. Camera photos need CHROMA_CAMERA_URL (HDMIMENU_CHECK_NO_CAMERA=1: none, for tests).
#   stage3 hdmimenu hdr   (plan Task 10: HDR, with a live temperature check) saves Settings hdr_enabled and, through
#           `.ImageHook ... start 2 --ez status true` after `am kill`, TvConfig g_video__vid_hdr; no write unless
#           TvConfig is 0 or 1 and hdr_enabled is unset, 0 or 1. Before each write: >= 3 AT+Temperature readings within
#           15 s, none at the watch-fans limits (cw 68, others 64). Hook part: `--es tv g_video__vid_hdr --ei value
#           <the other value>` (result=ok), camera photos hdr-start / hdr-V (MANUAL), then a live watch of
#           HDMIMENU_HDR_WATCH_S (default 120, never more than 120) seconds, then `--ez undo true` (image undo done ok,
#           both keys read back). Panel part: MENU, HDR row, OK writes TvConfig then hdr_enabled (both result=ok, in
#           that order, settings read back), a watch of HDMIMENU_HDR_PANEL_WATCH_S (default 60, at most 120) s, OK
#           again writes the start value back, the hook's undo (panel still open), Back gives LiveTV. While HDR is
#           changed, every key, wait and hook request (and the watch, every half second) checks the log first, and
#           puts HDR back AT ONCE (session undo, TvConfig and hdr_enabled as found, read back) with exit 3 on: any
#           sensor at or over the limits; a fan app warning (SmcService TEMP_WARNING: the fans race); a reading with a
#           sensor missing or implausible (`?`, -99: all six must read -19..149 C); no reading for 12 s; a rise over
#           3 C from the reading just before that HDR write; adb stuck; or HDR changed for 150 s since the write (a
#           hard limit; HDMIMENU_HDR_MAX_CHANGED_S can only lower it). Before a write, a bad reading means no write.
#           No adb screencap or screen dump runs while HDR is changed: screencaps and the start photo come before the
#           write, the panel's second OK relies on the first OK's write lines (a switch keeps the focus), and the
#           camera photo with HDR changed (camera only, no adb) runs in the background, at most 25 s, while the watch
#           keeps checking every half second. Whatever ends the run, HDR is restored first, then the aspect/CEC/input
#           steps as in the other stages; loud NOT RESTORED with the commands. Remaining risk: adb lost for good or
#           this script killed (SIGKILL, host asleep) leaves HDR changed until it is put back by hand (the commands
#           are printed; nothing on the projector times it out).
#           RUN IT ONLY after the input has played for 15-20 min (warm, steady temperatures): the 3 C rise stop is
#           measured from the reading before each HDR write and is not widened.
#   stage3 hdmimenu edid  (plan Task 11: HDMI 2.0, the EDID version; the source re-handshakes) needs an HDMI source
#           that can send 4K on the playing input. The run is unattended, so nobody is asked: without
#           HDMIMENU_EDID_4K_SOURCE=1 (the user says such a source is attached and playing) the stage is SKIP "no 4K
#           source" and touches nothing (no adb call). On AV (2) it opens the panel read-only, checks the HDMI 2.0 row
#           is hidden, writes nothing (SKIP); on a value that is not an HDMI input, SKIP. Read-only first: Settings
#           tv_input_hdmi_edid_version, TvConfig g_fusion_picture__hdmi_edid_version through `.ImageHook ... start 2
#           --ez status true` after `am kill`, `dumpsys tv_input` (the playing HDMI input's state must be 0 =
#           connected, else SKIP "no signal": nothing written) and the signal format (resolution and refresh) from
#           the newest LiveTV log line matching HDMIMENU_EDID_FORMAT_RE (default: BannerImplement's `getInputResolution,
#           value ==`, MtkTvSrcVideoResolution, getInputTiming; the logcat before the stage cleared it is kept as
#           logcat-pre.txt), saved as edid-before (edid-saved.txt, tv_input-edid-before.txt). No write unless TvConfig
#           is 0 or 1 and the Global is unset or equal to it (compat HdmiBridge copies the Global into TvConfig, so
#           putting another Global back could leave it there). Hook part: `--es tv g_fusion_picture__hdmi_edid_version
#           --ei value <the other value>` (result=ok), then the re-handshake: the input's state must be 0 again within
#           15 s (FAIL when slower), edid-after (format, tv_input, camera photo edid-V, MANUAL), then `--ez undo true`
#           (image undo done ok, both keys read back), the handshake again, and the format must equal edid-before
#           (differs, or unread when edid-before was read: FAIL, loud). Panel part once: MENU, HDMI 2.0 row, OK writes
#           TvConfig then tv_input_hdmi_edid_version (in that order, both result=ok, settings read back), the
#           handshake, the panel still on top with the focus on HDMI 2.0, OK again (the start value), the handshake, the
#           hook's undo with the panel open, Back gives LiveTV. If the input does not come back within 30 s after any
#           EDID change: the EDID is put back at once (undo, TvConfig and the Global as found, read back),
#           general_last_channel as found, LiveTV re-tuned as `stage3 inputs switch` does (`am start .InputsActivity
#           --ei showSourceId N`), a loud "!!! EDID" note and FAIL (exit 1); the input is never left on a changed EDID.
#           Whatever ends the run, the end restore does the same EDID put-back (with the handshake wait and the re-tune)
#           before the aspect/CEC/input steps; loud NOT RESTORED with the commands. Knob HDMIMENU_EDID_HANDSHAKE_S
#           (default 15, the time a handshake may take; the lost limit is 30 s, never more). Once any EDID write
#           took effect, the restore re-tunes LiveTV once (showSourceId) unless LiveTV logged edid-before's format
#           after the last EDID change (state 0 alone does not prove a picture). Remaining risk: nothing on the
#           projector puts the EDID back by itself; adb lost for good or the script killed (SIGKILL, host asleep)
#           leaves it changed, maybe with no picture, until the printed commands run.
#   stage3 hdmimenu 3d   (plan Task 12: 3D and 3D Sync Invert) needs no 3D source and no glasses: Left and Right
#           (side by side) on a 2D picture shows it split in two halves, so the stage runs by default; only Left and
#           Right is chosen (never frame packing or frame sequential). Only on an HDMI input (7, 6, 5) that is
#           connected (`dumpsys tv_input` state 0); AV, another value or no signal: SKIP, nothing written. Read-only
#           first: Settings tv_picture_advance_video_3d_mode and, through `.ImageHook ... start 2 --ez status true`
#           after `am kill`, TvConfig g_video__vid_3d_mode, g_video__vid_3d_lr_switch and the picture mode
#           (3d-saved.txt). No write unless 3D is Off (0), 3D Sync reads 0 or 1 and the Global is unset or one of
#           VAVA's five values (0 4 5 11 3); compat HdmiBridge does not mirror it. 3D may change the light engine's
#           work, so HDR's temperature rule applies while 3D or 3D Sync is changed: >= 3 valid six-sensor readings
#           within 15 s before each write away from the start (before 3D Sync, readings from the watch just before
#           count); then 3D is put back AT ONCE (session undo first, no read before it; then TvConfig 3D, 3D Sync and
#           the Global as found, read back; the re-tune; camera photo 3d-end) with exit 3 on a sensor at the limits (cw 68, others 64), a
#           fan app warning, a bad reading, no reading for 12 s, a rise over 3 C from the reading before the write,
#           adb stuck, or 3D changed for HDMIMENU_3D_MAX_CHANGED_S (default 120, can only be lowered) since the 3D
#           write (the 3D Sync writes do not re-arm it). Screencaps and screen dumps while 3D is changed run in the
#           background (at most 35 s) while the temperatures are checked every half second; other adb calls (hook,
#           keys, settings reads) run in the foreground, each at most 30 s, checked before and after. Hook part: `--es tv g_video__vid_3d_mode --ei value 4` (Left
#           and Right; result=ok; "failed: read back" counts as written), a watch of HDMIMENU_3D_WATCH_S (default 20, at most 60)
#           s with camera photo 3d-4 (MANUAL: two halves), `--es tv g_video__vid_3d_lr_switch --ei value 1` (3D Sync
#           on) with photo 3d-sync, `--ez undo true` (image undo done ok, the three keys read back). Panel part: MENU,
#           the 3D row, OK opens the list (focus on Off), Down to Left and Right, OK writes TvConfig then the Global =
#           4 (in that order, settings read back) and shows VAVA's toast (screencap 3d-toast, MANUAL); a watch of
#           HDMIMENU_3D_PANEL_WATCH_S (default 10, at most 20) s, no photo; Back shows the panel with the focus on 3D;
#           Down reaches 3D Sync Invert (choosable now); OK writes 1, OK again 0 (only with >= 45 s left of the 120 s
#           limit, else FAIL "too slow" and not pressed); Up to 3D, OK, Up to Off, OK writes TvConfig then the Global
#           = 0; the hook's undo with the list open; Back, Back gives LiveTV. Budget of the panel part from the 3D
#           write to Off: about 60-75 s on a normal run (choice wait, toast capture, the watch, ~8 screen dumps of
#           3-6 s, two Sync writes), well under 120. After 3D goes back Off (hook undo, panel undo, end restore), once
#           any 3D write took effect ("failed: read back" included), LiveTV is re-tuned once (`am start
#           .InputsActivity --ei showSourceId N`, as the EDID stage: a 3D change does not re-handshake HDMI, so state
#           0 alone is not a picture) and general_last_channel put back as found; then the input must read state 0
#           within HDMIMENU_3D_BACK_S (default 15, at most 30) s and the picture mode must equal the start (else one
#           more re-tune). Camera photo 3d-end at the end (MANUAL: whole again, as 3d-start). Whatever ends the run,
#           the end restore puts 3D back first (read first, the undo only when it differs, then 3D Sync while 3D is
#           still on, then TvConfig 3D, the Global, read back, then the re-tune and input check); the printed
#           commands are in the same order (Sync, then 3D). The hot path is the exception: 3D Off first (heat first),
#           Sync after with 3D Off (the saved 0/1, no effect while 3D is Off). Loud NOT RESTORED with the commands.
#           Remaining risk: adb lost for good or the script killed (SIGKILL, host asleep) leaves 3D on (a split
#           picture, maybe more light-engine work) until the printed commands run; VAVA's PoweronService resets the
#           Global at boot, not TvConfig.
# Files: $CHROMA_LOGS/projector-check/stage3-hdmimenu-{read,cec,aspect,hdr,edid,3d}-DATE/ (logcat.txt, rows.tsv, *.png, ui-*.xml, table.txt)
# ---------------------------------------------------------------------------------------------------------------
HM_LOCK=${HDMIMENU_CHECK_LOCK:-${REMOTE_CHECK_LOCK:-$CHROMA_REPO/tools/device-lock.sh}}
HM_NAP=${HDMIMENU_CHECK_NAP:-1}          # test knob: scales every sleep
HM_RES=$CHROMA_REPO/tools/aosp/device/chroma/apps/Prism/res
HM_IMAGE_RE='org\.prism\.projector/(org\.prism\.projector)?\.ImageActivity'
HM_LIVETV_RE='TurnkeyUiMainActivity'
HM_CEC_KEYS="hdmi_control_keyevent hdmi_control_auto_wakeup_enabled hdmi_control_auto_device_off_enabled"
HM_LOCKED=0; HM_CLEANED=0; HM_RESTORING=0; HM_CLEAN_RC=0; HM_CEC_OK=0; HM_CEC_BAD=; HM_DEADLINE=0
HM_MAX_S=${HDMIMENU_CHECK_MAX_S:-1200}   # a stage stops (and restores) past this many seconds, whatever it waits for
HM_RESTORE_MAX_S=120                     # the end restore gives up on adb after this many seconds (loud, with commands)
HM_ASPECT_KEY=${HDMIMENU_ASPECT_KEY:-g_fusion_picture__pictrue_format}    # HdmiMenu.ASPECT_KEY of the build tested
HM_ASPECT_FIELD=tv.${HM_ASPECT_KEY##*__}                                  # its field in Prism's status line
HM_ASPECT_VALUES="10 8 3 1 9 7"                                           # HdmiMenu.ASPECT_TV, VAVA's order
HM_ASPECT_DONE=0
HM_HDR_KEY=g_video__vid_hdr                                               # ImageValues.HDR (TvConfig)
HM_HDR_MAX_WATCH_S=120                   # HDR is never kept changed longer than this per watch (plan Task 10)
HM_HDR_WATCH_S=${HDMIMENU_HDR_WATCH_S:-120}              # the hook part's watch after the toggle
HM_HDR_PANEL_WATCH_S=${HDMIMENU_HDR_PANEL_WATCH_S:-60}   # the panel part's watch
HM_HDR_MAX_CHANGED_S=150                 # hard limit: HDR changed at most this long from each write, all steps included
HM_HDR_CHANGED_S=${HDMIMENU_HDR_MAX_CHANGED_S:-150}      # test knob: can only lower it
case "$HM_HDR_WATCH_S" in ''|*[!0-9]*) HM_HDR_WATCH_S=120 ;; esac                  # not a number: the default
case "$HM_HDR_PANEL_WATCH_S" in ''|*[!0-9]*) HM_HDR_PANEL_WATCH_S=60 ;; esac
case "$HM_HDR_CHANGED_S" in ''|*[!0-9]*) HM_HDR_CHANGED_S=$HM_HDR_MAX_CHANGED_S ;; esac
HM_HDR_WATCH_S=$((10#$HM_HDR_WATCH_S)); HM_HDR_PANEL_WATCH_S=$((10#$HM_HDR_PANEL_WATCH_S)); HM_HDR_CHANGED_S=$((10#$HM_HDR_CHANGED_S))
[ "$HM_HDR_CHANGED_S" -gt "$HM_HDR_MAX_CHANGED_S" ] && HM_HDR_CHANGED_S=$HM_HDR_MAX_CHANGED_S
HM_HDR_CHANGED_S0=$HM_HDR_CHANGED_S
HM_HDR_DONE=0; HM_HDR_WATCH=0; HM_HDR_FROM=0; HM_HDR_UNTIL=0; HM_PHOTO_PID=; HM_CAP_PID=
# the temperature rule while a picture write is changed (HM_HDR_WATCH=1) is shared by HDR and 3D: what is changed (row
# texts), the function that puts it back at once (exit 3), and the Settings key the watch reads to keep adb busy
HM_HOT_WHAT=HDR; HM_HOT_FN=hm_hdr_hot; HM_HOT_KEEP=hdr_enabled
HM_EDID_KEY=g_fusion_picture__hdmi_edid_version                           # ImageValues.EDID (TvConfig)
HM_EDID_G=tv_input_hdmi_edid_version                                      # ImageValues.EDID_GLOBAL
HM_EDID_LOST_S=30                        # the input must be back within this many seconds after an EDID change
HM_EDID_HS_S=${HDMIMENU_EDID_HANDSHAKE_S:-15}           # a re-handshake slower than this is a FAIL row (plan: 15 s)
case "$HM_EDID_HS_S" in ''|*[!0-9]*) HM_EDID_HS_S=15 ;; esac
HM_EDID_HS_S=$((10#$HM_EDID_HS_S)); [ "$HM_EDID_HS_S" -gt "$HM_EDID_LOST_S" ] && HM_EDID_HS_S=$HM_EDID_LOST_S
HM_EDID_FMT_RE=${HDMIMENU_EDID_FORMAT_RE:-'getInputResolution, value == |MtkTvSrcVideoResolution +mWidth=|getInputTiming result = '}
HM_EDID_DONE=0; HM_EDID_HW=; HM_EDID_WROTE=0; HM_EDID_CHG_MARK=0; HM_FMT=
HM_3D_KEY=g_video__vid_3d_mode                                              # ImageValues.VID_3D (TvConfig)
HM_3D_LR=g_video__vid_3d_lr_switch                                          # ImageValues.VID_3D_LR (3D Sync Invert)
HM_3D_G=tv_picture_advance_video_3d_mode                                    # ImageValues.THREE_D_GLOBAL
HM_3D_VALUES="0 4 5 11 3"                # HdmiMenu.THREE_D_TV = THREE_D_VAVA: Off, Left and Right, Up and Down, FP, FS
HM_3D_MAX_CHANGED_S=120                  # hard limit: 3D changed at most this long from each write, all steps included
HM_3D_CHANGED_S=${HDMIMENU_3D_MAX_CHANGED_S:-120}        # test knob: can only lower it
HM_3D_WATCH_S=${HDMIMENU_3D_WATCH_S:-20}                 # the hook part's watch with Left and Right
HM_3D_PANEL_WATCH_S=${HDMIMENU_3D_PANEL_WATCH_S:-10}     # the panel part's watch (no photo: the 120 s budget)
HM_3D_BACK_S=${HDMIMENU_3D_BACK_S:-15}                   # the input must read connected this soon after 3D Off
case "$HM_3D_CHANGED_S" in ''|*[!0-9]*) HM_3D_CHANGED_S=120 ;; esac              # not a number: the default
case "$HM_3D_WATCH_S" in ''|*[!0-9]*) HM_3D_WATCH_S=20 ;; esac
case "$HM_3D_PANEL_WATCH_S" in ''|*[!0-9]*) HM_3D_PANEL_WATCH_S=10 ;; esac
case "$HM_3D_BACK_S" in ''|*[!0-9]*) HM_3D_BACK_S=15 ;; esac
HM_3D_CHANGED_S=$((10#$HM_3D_CHANGED_S)); HM_3D_WATCH_S=$((10#$HM_3D_WATCH_S))
HM_3D_PANEL_WATCH_S=$((10#$HM_3D_PANEL_WATCH_S)); HM_3D_BACK_S=$((10#$HM_3D_BACK_S))
[ "$HM_3D_CHANGED_S" -gt "$HM_3D_MAX_CHANGED_S" ] && HM_3D_CHANGED_S=$HM_3D_MAX_CHANGED_S
[ "$HM_3D_BACK_S" -gt 30 ] && HM_3D_BACK_S=30
[ "$HM_3D_WATCH_S" -gt 60 ] && HM_3D_WATCH_S=60                  # upper caps: the hook part stays well under 120 s,
[ "$HM_3D_PANEL_WATCH_S" -gt 20 ] && HM_3D_PANEL_WATCH_S=20      # and the panel part too (see the header's budget)
HM_3D_SYNC_NEED_S=45                     # the panel presses 3D Sync only with this much left of the 3D limit
HM_3D_DONE=0; HM_3D_WROTE=0; HM_3D_INPUT_OK=0; HM_3D_INPUT_ERR=

# The panel as uiautomator sees it. hm_ui nav|focus|has DUMP STRING: the rows are the focusable nodes of our package
# without a focusable node inside, top to bottom; a row is found by the text of its label in the projector's language
# (persist.sys.locale, Prism's own res/values-*/strings*.xml, else values). nav prints DOWN n | UP n | ERR why;
# focus prints YES|NO <tab> label <tab> what has the focus; has prints YES|NO <tab> label (anywhere on screen);
# rows prints the choosable rows and the texts (STRING unused but must exist).
read -r -d '' HM_UI_PY <<'PY'
import html, os, re, sys
import xml.etree.ElementTree as ET
mode, dump, res, loc, name = sys.argv[1:6]
def label(n):
    lang, _, region = loc.strip().replace("_", "-").partition("-")
    dirs = (["values-%s-r%s" % (lang, region)] if lang and region else []) + (["values-%s" % lang] if lang else []) + ["values"]
    for d in dirs:
        p = os.path.join(res, d)
        if not os.path.isdir(p):
            continue
        for f in sorted(os.listdir(p)):
            if f.startswith("strings") and f.endswith(".xml"):
                m = re.search(r'<string name="%s"[^>]*>(.*?)</string>' % re.escape(n), open(os.path.join(p, f), encoding="utf-8").read(), re.S)
                if m:
                    return html.unescape(m.group(1)).replace("\\'", "'").replace('\\"', '"')
    return None
want = label(name)
if want is None:
    print("ERR no string %s in %s" % (name, res)); sys.exit(0)
try:
    root = ET.parse(dump).getroot()
except Exception as e:
    print(("ERR the screen could not be read (uiautomator dump: %s)" % e.__class__.__name__) if mode in ("nav", "rows", "title") else "NO\t%s\tscreen not readable" % want)
    sys.exit(0)
def texts(n):
    return [x.get("text") for x in n.iter("node") if x.get("text")]
def top(n):
    m = re.match(r"\[(-?\d+),(-?\d+)\]", n.get("bounds", ""))
    return int(m.group(2)) if m else 0
rows = [n for n in root.iter("node") if n.get("package") == "org.prism.projector" and n.get("focusable") == "true"
        and not any(c is not n and c.get("focusable") == "true" for c in n.iter("node"))]
rows.sort(key=top)
foc = [i for i, n in enumerate(rows) if n.get("focused") == "true"]
tgt = [i for i, n in enumerate(rows) if want in texts(n)]
focused = " | ".join(texts(rows[foc[0]])) if foc else "nothing"
if mode == "rows":
    print("%d choosable rows; texts: %s" % (len(rows), " | ".join(t for t in texts(root) if t)))
elif mode == "title":
    # the panel's title and the line under it: our text nodes above the first row, top to bottom
    first = top(rows[0]) if rows else 10 ** 6
    heads = sorted((n for n in root.iter("node") if n.get("package") == "org.prism.projector" and n.get("text")
                    and n.get("focusable") != "true" and top(n) < first), key=top)
    t = [n.get("text") for n in heads]
    print("OK\t%s\t%s" % (t[0] if t else "", t[1] if len(t) > 1 else ""))
elif mode == "has":
    print("%s\t%s" % ("YES" if want in texts(root) else "NO", want))
elif mode == "focus":
    print("%s\t%s\tfocus on: %s" % ("YES" if foc and tgt and foc[0] == tgt[0] else "NO", want, focused))
elif not tgt:
    print("ERR row '%s' is not choosable on screen (%d choosable rows; focus on: %s)" % (want, len(rows), focused))
elif not foc:
    print("ERR no row has the focus")
else:
    d = tgt[0] - foc[0]
    print("DOWN %d" % d if d >= 0 else "UP %d" % -d)
PY

hm_sleep() { perl -e 'select(undef, undef, undef, $ARGV[0] * $ARGV[1])' "$1" "$HM_NAP"; }
hm_ms() { perl -MTime::HiRes=time -e 'printf "%d\n", time * 1000'; }
hm_row() { printf '%s\t%s\t%s\n' "$1" "$2" "$(echo "$3" | tr '\t\n' '  ')" >> "$O/rows.tsv"; }
hm_new() { tail -n +$((MARK + 1)) "$LOG" 2>/dev/null; }                    # log lines after the mark
hm_last() { hm_new | grep -e "$1" | tail -1 | sed 's/^.*Prism: //'; }
# hm_temps: the temperature stop (not while restoring: the restore runs to its end); checked before every key and wait
hm_temps() {
    [ "$HM_RESTORING" = 1 ] && return 0
    if [ "$HM_HDR_WATCH" = 1 ]; then       # HDR (or 3D) changed: anything unsafe or unknown puts it back at once (exit 3)
        local hot; hot=$(hm_hdr_over)
        [ -n "$hot" ] && $HM_HOT_FN "$hot"
        [ "$(date +%s)" -ge "$HM_HDR_UNTIL" ] && $HM_HOT_FN "$HM_HOT_WHAT changed for $HM_HDR_CHANGED_S s since the write (the hard limit)"
        [ -e "$O/adb-stuck" ] && $HM_HOT_FN "adb shell did not answer within 30 s ($(cat "$O/adb-stuck"))"
        check_temps || $HM_HOT_FN "$TEMPERR"
    fi
    [ -e "$O/adb-stuck" ] && abort_stage3 "adb shell did not answer within 30 s ($(cat "$O/adb-stuck"))"
    [ "$(date +%s)" -gt "$HM_DEADLINE" ] && abort_stage3 "the stage ran over its time limit ($HM_MAX_S s)"
    [ "$HM_HDR_WATCH" = 1 ] || { check_temps || abort_stage3 "$TEMPERR"; }      # HDR changed: checked above
}
hm_key() { hm_temps; echo "$*" >> "$O/keys.txt"; sh_ input keyevent "$@" > /dev/null; }
hm_cap() { timeout 30 $A exec-out screencap -p > "$O/$1.png" 2>/dev/null; }
hm_png() { [ -s "$O/$1.png" ] && [ "$(head -c 4 "$O/$1.png" | od -An -tx1 | tr -d ' \n')" = 89504e47 ] && [ "$(wc -c < "$O/$1.png" | tr -d ' ')" -gt 1000 ]; }
hm_ui() { python3 -I -c "$HM_UI_PY" "$1" "$O/ui-$2.xml" "$HM_RES" "$HM_LOC" "$3"; }
hm_dump() {
    sh_ uiautomator dump /sdcard/prism-hdmimenu.xml > "$O/ui-$1.msg"
    sh_ cat /sdcard/prism-hdmimenu.xml > "$O/ui-$1.xml"
    sh_ rm -f /sdcard/prism-hdmimenu.xml > /dev/null
}
# hm_top: the top resumed activity as pkg/.Cls (empty when unreadable); hm_acts NAME keeps the whole dump
hm_top() { sh_ dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o 'u0 [^ }]*' | head -1 | cut -c4-; }
hm_acts() { sh_ dumpsys activity activities > "$O/acts-$1.txt"; }
# hm_livetv FILE: "state=X stopped=Y" of LiveTV's TurnkeyUiMainActivity record in a dumpsys activity dump
hm_livetv() {
    awk '/Hist .*TurnkeyUiMainActivity/ { f = 1; next } f && /Hist / { f = 0 } f && /^ *state=/ { print $1, $2; exit }' "$1"
}

# hm_wait REGEX SECONDS PCT LABEL: until a log line after the mark matches (grep basic regex); temperatures checked
# every half second (a failed check stops the stage, the EXIT trap restores)
hm_wait() {
    local i n=$(($2 * 2))
    hm_temps
    for ((i = 0; i < n; i++)); do
        hm_new | grep -q -e "$1" && return 0
        line $3 "$4 ($(((i + 2) / 2))/$2 s)"
        hm_sleep 0.5
        hm_temps
    done
    hm_new | grep -q -e "$1"
}

# hm_wait_top REGEX SECONDS: until the top activity matches (extended regex); HM_TOP = the last one read
hm_wait_top() {
    local i n=$(($2 * 2))
    for ((i = 0; i <= n; i++)); do
        HM_TOP=$(hm_top)
        [[ "$HM_TOP" =~ $1 ]] && return 0
        [ $i -lt $n ] && hm_sleep 0.5
        hm_temps
    done
    return 1
}

# hm_to_livetv: Back (never Home) while one of our screens is on top, at most 4 times; 0 when LiveTV is on top
hm_to_livetv() {
    local i
    for ((i = 0; i < 4; i++)); do
        HM_TOP=$(hm_top)
        case "$HM_TOP" in org.prism.projector/*) sh_ input keyevent KEYCODE_BACK > /dev/null; hm_sleep 1 ;; *) break ;; esac
    done
    [[ "$(hm_top)" =~ $HM_LIVETV_RE ]]
}

# hm_open TAG PCT [ok]: MENU from LiveTV; 0 when `hdmi menu shown` is logged and ImageActivity is on top (with "ok":
# also waits up to 12 s for the line with tv=ok, the TvConfig rows choosable). HM_SHOWN = the last shown line.
hm_open() {
    mark_log
    hm_key KEYCODE_MENU
    hm_wait 'Prism: hdmi menu shown' 6 $2 "MENU: waiting for the panel ($1)" || { HM_SHOWN=; return 1; }
    [ "$3" = ok ] && hm_wait 'Prism: hdmi menu shown .* tv=ok' 12 $2 "Waiting for the TvConfig door ($1)"
    HM_SHOWN=$(hm_last 'hdmi menu shown')
    hm_wait_top "$HM_IMAGE_RE" 3
}

# hm_back_panel TAG PCT: Back on the panel must give LiveTV (never Prism Settings); one line per try in backs.tsv
hm_back_panel() {
    mark_log
    hm_key KEYCODE_BACK
    if hm_wait_top "$HM_LIVETV_RE" 4; then printf '%s\t1\t%s\n' "$1" "$HM_TOP" >> "$O/backs.tsv"
    else printf '%s\t0\t%s\n' "$1" "${HM_TOP:-unreadable}" >> "$O/backs.tsv"; hm_to_livetv; fi
}

# hm_field LINE NAME: the value of NAME= (source, rows, tv, values) in a `hdmi menu shown` line
hm_field() { echo " $1" | sed -n "s/.* $2=\([^ ]*\).*/\1/p" | head -1; }

# hm_restore_lc: general_last_channel as found (put, or delete when it was unset), read back; 0 when equal
hm_restore_lc() {
    local v
    [ -n "$HM_LC0" ] || return 0
    v=$(sh_ settings get global general_last_channel | tr -d ' ')
    [ "$v" = "$HM_LC0" ] && return 0
    if [ "$HM_LC0" = null ]; then sh_ settings delete global general_last_channel > /dev/null
    else sh_ settings put global general_last_channel "$HM_LC0" > /dev/null; fi
    v=$(sh_ settings get global general_last_channel | tr -d ' ')
    [ "$v" = "$HM_LC0" ] && return 0
    echo; echo "!!! NOT RESTORED: general_last_channel is '$v', it was '$HM_LC0'."
    [ "$HM_LC0" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global general_last_channel" \
        || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global general_last_channel $HM_LC0"
    return 1
}

# hm_cec_saved KEY: the value saved at the start ("null" = unset)
hm_cec_saved() { sed -n "s/^$1=//p" "$O/cec-saved.txt" 2>/dev/null | head -1; }

# hm_cec_save: the three CEC keys, both stages, before any key (the end restore puts them back whatever happened).
# Only null, 0 or 1 are saved (read twice); else HM_CEC_OK=0, nothing saved (nothing could be put back) and the cec
# stage presses nothing.
hm_cec_save() {
    local k v i bad
    for i in 1 2; do
        bad=; : > "$O/cec-read.txt"
        for k in $HM_CEC_KEYS; do
            v=$(sh_ settings get global $k | tr -d ' ')
            echo "$k=$v" >> "$O/cec-read.txt"
            case "$v" in null|0|1) ;; *) bad="$bad $k='$v'" ;; esac
        done
        [ -z "$bad" ] && break
        hm_sleep 1
    done
    if [ -z "$bad" ]; then mv "$O/cec-read.txt" "$O/cec-saved.txt"; HM_CEC_OK=1; HM_CEC_BAD=
    else HM_CEC_OK=0; HM_CEC_BAD=$bad; fi
}

# hm_cec_restore: the three CEC keys exactly as saved (put / delete), each read back; loud NOT RESTORED with the commands
hm_cec_restore() {
    local k s v bad=
    [ -s "$O/cec-saved.txt" ] || return 0
    : > "$O/cec-restored.txt"
    for k in $HM_CEC_KEYS; do
        s=$(hm_cec_saved $k)
        v=$(sh_ settings get global $k | tr -d ' ')
        if [ "$v" != "$s" ]; then
            if [ "$s" = null ]; then sh_ settings delete global $k > /dev/null; else sh_ settings put global $k "$s" > /dev/null; fi
            v=$(sh_ settings get global $k | tr -d ' ')
        fi
        echo "$k=$v" >> "$O/cec-restored.txt"
        [ "$v" = "$s" ] || bad="$bad $k"
    done
    [ -z "$bad" ] && return 0
    [ "$1" = quiet ] && return 1
    echo; echo "!!! NOT RESTORED: CEC keys differ from the saved values:$bad"
    for k in $bad; do
        s=$(hm_cec_saved $k)
        [ "$s" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global $k" \
            || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global $k $s"
    done
    return 1
}

# hm_tree PID: PID and every process under it (4 levels)
hm_tree() {
    local p c l=$1 all=$1 i
    for i in 1 2 3 4; do
        c=; for p in $l; do c="$c $(pgrep -P $p 2>/dev/null | tr '\n' ' ')"; done
        l=$c; all="$all $c"
    done
    echo $all
}
# hm_stop_capture: ends the logcat capture: the background job, the adb logcat under it and the perl filter of the
# process substitution (a plain kill of the job leaves them running: they hold the terminal and never end)
hm_stop_capture() {
    local t
    [ -n "$lpid" ] || return 0
    t=$(hm_tree $lpid)
    [ -n "$HM_PERL" ] && t="$t $(hm_tree $HM_PERL)"
    kill $t 2>/dev/null
    perl -e 'select(undef, undef, undef, 0.3)'
    kill -9 $t 2>/dev/null
    wait $lpid 2>/dev/null
    lpid=; HM_PERL=
}

# hm_adb_back: adb answers (get-state), else one reconnect; when it still does not: loud NOT RESTORED with the commands
hm_adb_back() {
    local k v
    [ "$(timeout 8 $A get-state 2>/dev/null)" = device ] && return 0
    timeout 15 $ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
    [ "$(timeout 8 $A get-state 2>/dev/null)" = device ] && return 0
    echo; echo "!!! NOT RESTORED: the projector is not reachable over adb. When it is on again run, in this order:"
    echo "!!!   $A shell input keyevent KEYCODE_BACK      (while one of Prism's screens is on top; never Home)"
    echo "!!!   $A shell am start -n $PKG/.InputsHook --ei pick $HM_PICK --ez force true"
    case "$HM_LC0" in null|'') echo "!!!   $A shell settings delete global general_last_channel" ;;
        *) echo "!!!   $A shell settings put global general_last_channel $HM_LC0" ;; esac
    if [ -s "$O/cec-saved.txt" ]; then
        for k in $HM_CEC_KEYS; do
            v=$(hm_cec_saved $k)
            [ "$v" = null ] && echo "!!!   $A shell settings delete global $k" || echo "!!!   $A shell settings put global $k $v"
        done
    fi
    if [ -s "$O/edid-saved.txt" ]; then
        echo "!!!   $A shell am start -n $PKG/.ImageHook --es tv $HM_EDID_KEY --ei value $(hm_edid_saved tv)      (EDID as found)"
        case "$(hm_edid_saved global)" in null) echo "!!!   $A shell settings delete global $HM_EDID_G" ;;
            *) echo "!!!   $A shell settings put global $HM_EDID_G $(hm_edid_saved global)" ;; esac
        echo "!!!   $A shell am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK      (re-tunes LiveTV when the input is gone)"
    fi
    if [ -s "$O/3d-saved.txt" ]; then
        echo "!!!   $A shell am start -n $PKG/.ImageHook --es tv $HM_3D_LR --ei value $(hm_3d_saved lr)      (3D Sync Invert as found, while 3D is still on)"
        echo "!!!   $A shell am start -n $PKG/.ImageHook --es tv $HM_3D_KEY --ei value $(hm_3d_saved tv)      (3D as found, right after)"
        case "$(hm_3d_saved global)" in null) echo "!!!   $A shell settings delete global $HM_3D_G" ;;
            *) echo "!!!   $A shell settings put global $HM_3D_G $(hm_3d_saved global)" ;; esac
        echo "!!!   $A shell am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK      (re-tunes LiveTV)"
    fi
    if [ -s "$O/hdr-saved.txt" ]; then
        echo "!!!   $A shell am start -n $PKG/.ImageHook --es tv $HM_HDR_KEY --ei value $(hm_hdr_saved tv)      (HDR as found, FIRST)"
        case "$(hm_hdr_saved global)" in null) echo "!!!   $A shell settings delete global hdr_enabled" ;;
            *) echo "!!!   $A shell settings put global hdr_enabled $(hm_hdr_saved global)" ;; esac
    fi
    [ -s "$O/aspect-saved.txt" ] && echo "!!!   aspect ratio as found: $(tr '\n' ' ' < "$O/aspect-saved.txt") (run stage3 hdmimenu aspect's restore, or set it in the panel)"
    return 1
}

# hm_cleanup: once, whatever ended the run: our screens closed with Back, LiveTV on the input found, the input key
# as found, the lock released. 0 when all of it verified.
hm_cleanup() {
    local ok=0
    [ "$HM_CLEANED" = 1 ] && return $HM_CLEAN_RC
    trap '' INT TERM HUP                  # nothing stops it half way (a second run would find it marked done)
    HM_RESTORING=1                       # it runs to its end: no temperature stop inside it, but bounded in time
    HM_DEADLINE=$(( $(date +%s) + HM_RESTORE_MAX_S ))
    rm -f "$O/adb-stuck"
    hm_photo_stop
    if [ -n "$A" ] && [ -n "$HM_PICK" ]; then
        if hm_adb_back; then
            hm_3d_restore || ok=1                # first: 3D (or HDR) changed may mean more heat
            hm_hdr_restore || ok=1
            hm_edid_restore || ok=1              # then the EDID: the input must not stay on a changed EDID
            hm_aspect_restore || ok=1
            hm_to_livetv
            sh_ am start -n $PKG/.InputsHook --ei pick $HM_PICK --ez force true > /dev/null
            hm_wait_top "$HM_LIVETV_RE" 8 || { ok=1; echo; echo "!!! LiveTV is not on top at the end (top '${HM_TOP:-unreadable}')"; }
            hm_restore_lc || ok=1
            # the CEC keys once more after a reconnect when they do not read back (a short adb drop)
            hm_cec_restore quiet || { hm_adb_back && hm_cec_restore; } || ok=1
        else
            ok=1
        fi
    fi
    if [ "$HM_LOCKED" = 1 ]; then
        timeout 60 bash "$HM_LOCK" release hdmimenu-check > /dev/null && HM_LOCKED=0
    fi
    HM_CLEAN_RC=$ok; HM_CLEANED=1        # marked done only now
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    return $ok
}

# ---- stage3 hdmimenu aspect (plan Task 9) ----
# hm_aspect_name V: Prism's string name of aspect value V (HdmiMenu.ASPECT_TV order); empty for another value
hm_aspect_name() {
    case "$1" in 10) echo hdmimenu_r16_9 ;; 8) echo hdmimenu_r4_3 ;; 3) echo hdmimenu_zoom1 ;; 1) echo hdmimenu_zoom2 ;;
        9) echo hdmimenu_r14_9 ;; 7) echo hdmimenu_auto ;; esac
}
# hm_aspect_index V: its index in HM_ASPECT_VALUES, or -1
hm_aspect_index() { local i=0 v; for v in $HM_ASPECT_VALUES; do [ "$v" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo -1; }
hm_aspect_at() { echo $HM_ASPECT_VALUES | cut -d' ' -f$(($1 + 1)); }
hm_aspect_saved() { sed -n "s/^$1=//p" "$O/aspect-saved.txt" 2>/dev/null | head -1; }

# hm_photo NAME: a camera photo (the TV layer is black in screencaps); none with HDMIMENU_CHECK_NO_CAMERA=1
hm_photo() {
    if [ "${HDMIMENU_CHECK_NO_CAMERA:-0}" = 1 ]; then echo "no camera (HDMIMENU_CHECK_NO_CAMERA=1)" > "$O/photo-$1.txt"
    else photo "$1"; fi
}

# hm_hook TAG PCT ARGS...: one .ImageHook request (temperatures first, not while restoring); waits for `image hook
# done`. HM_STATUS = the status line it logged (empty when none came).
hm_hook() {
    local tag=$1 pct=$2; shift 2
    hm_temps
    mark_log
    echo "$tag: $*" >> "$O/hooks.txt"
    sh_ am start -n $PKG/.ImageHook "$@" > "$O/am-$tag.txt"
    if hm_wait 'Prism: image hook done' 15 $pct "ImageHook: $tag"; then HM_STATUS=$(hm_last 'Prism: status image')
    else HM_STATUS=; return 1; fi
}

# hm_aspect_now TAG: TvConfig aspect from a status request ("" when unread), Global picture_format from settings
hm_aspect_now() {
    hm_hook "$1" 90 --ez status true
    HM_TV=$(hm_field "$HM_STATUS" "$HM_ASPECT_FIELD")
    HM_G=$(sh_ settings get global picture_format | tr -d ' ')
}

# hm_aspect_restore: once the stage saved the start (aspect-saved.txt): the session's undo, picture_format as found
# (put / delete, read back), then TvConfig written back to the value found when it still differs (an allowed value:
# the stage writes nothing when the start is not one of VAVA's), read back. Loud NOT RESTORED with the commands.
hm_aspect_restore() {
    local tv0 g0 bad=
    [ "$HM_ASPECT_DONE" = 1 ] && return 0
    [ -s "$O/aspect-saved.txt" ] || return 0
    tv0=$(hm_aspect_saved tv); g0=$(hm_aspect_saved global)
    hm_hook restore-undo 90 --ez undo true
    hm_aspect_now restore-read
    if [ "$HM_G" != "$g0" ]; then
        if [ "$g0" = null ]; then sh_ settings delete global picture_format > /dev/null
        else sh_ settings put global picture_format "$g0" > /dev/null; fi
        hm_sleep 1                  # compat HdmiBridge mirrors picture_format into TvConfig: TvConfig is checked after it
        hm_aspect_now restore-read2
    fi
    if [ "$HM_TV" != "$tv0" ] && [ "$(hm_aspect_index "$tv0")" != -1 ]; then
        hm_hook restore-tv 90 --es tv "$HM_ASPECT_KEY" --ei value "$tv0"
        hm_aspect_now restore-read3
    fi
    { echo "tv=$HM_TV"; echo "global=$HM_G"; } > "$O/aspect-restored.txt"
    [ "$HM_TV" = "$tv0" ] || bad="$bad TvConfig $HM_ASPECT_KEY='$HM_TV' (was $tv0)"
    [ "$HM_G" = "$g0" ] || bad="$bad picture_format='$HM_G' (was $g0)"
    if [ -z "$bad" ]; then HM_ASPECT_DONE=1; return 0; fi
    echo; echo "!!! NOT RESTORED: the aspect ratio differs from the start:$bad"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv $HM_ASPECT_KEY --ei value $tv0"
    [ "$g0" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global picture_format" \
        || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global picture_format $g0"
    return 1
}

# hm_write_line KEY V: the last `write tv|global KEY=V result=...` line after the mark (Prism: prefix cut)
hm_write_line() { hm_last "Prism: write [a-z]* $1=$2 result="; }

# ---- stage3 hdmimenu hdr (plan Task 10) ----
# a reading counts only when all six sensors are there, numeric and plausible (-19..149 C): `?` (a sensor missing from
# MonitorService's line) and -99 (TemperatureReply's sensor error) are not
HM_HDR_VALID_AWK='
    function valid(s,   a, kv, i, n, seen) {
        n = split(s, a, ",")
        if (n != 6) return 0
        for (i = 1; i <= n; i++) {
            split(a[i], kv, ":")
            if (kv[2] !~ /^-?[0-9]+$/ || kv[2] + 0 <= -20 || kv[2] + 0 >= 150) return 0
            seen[kv[1]] = 1
        }
        return ("cw" in seen) && ("dmd" in seen) && ("red" in seen) && ("green" in seen) && ("blue" in seen) && ("env" in seen)
    }'
# hm_hdr_bad FROMLINE: the first reading after log line FROMLINE that is not valid; empty when all are
hm_hdr_bad() {
    awk -v from="$1" "$HM_HDR_VALID_AWK"'
        NR > from && /status temperatures=/ { s = $0; sub(/.*status temperatures=/, "", s); sub(/[ \t].*/, "", s)
            if (!valid(s)) { print s; exit } }' "$LOG" 2>/dev/null
}
# hm_photo_bg NAME: the camera photo (camera only: no adb) in the background, at most 25 s, so the watch keeps checking
# the temperatures every half second while it runs; hm_photo_stop ends it (hot path, cleanup)
hm_photo_bg() {
    HM_PHOTO_PID=
    if [ "${HDMIMENU_CHECK_NO_CAMERA:-0}" = 1 ]; then echo "no camera (HDMIMENU_CHECK_NO_CAMERA=1)" > "$O/photo-$1.txt"
    elif [ -z "$CHROMA_CAMERA_URL" ]; then echo "no camera (CHROMA_CAMERA_URL empty)" > "$O/photo-$1.txt"
    else timeout 25 bash tools/screen-photo.sh "$O/$1.jpg" > "$O/photo-$1.txt" 2>&1 & HM_PHOTO_PID=$!; fi
}
hm_photo_stop() {
    [ -n "$HM_PHOTO_PID" ] && { kill "$HM_PHOTO_PID" 2>/dev/null; wait "$HM_PHOTO_PID" 2>/dev/null; }; HM_PHOTO_PID=
    [ -n "$HM_CAP_PID" ] && { kill $(hm_tree "$HM_CAP_PID") 2>/dev/null; wait "$HM_CAP_PID" 2>/dev/null; }; HM_CAP_PID=
}
hm_hdr_saved() { sed -n "s/^$1=//p" "$O/hdr-saved.txt" 2>/dev/null | head -1; }

# hm_hdr_now TAG: TvConfig HDR from a status request (HM_TV, "" when unread), Settings hdr_enabled (HM_G)
hm_hdr_now() {
    hm_hook "$1" 90 --ez status true
    HM_TV=$(hm_field "$HM_STATUS" tv.vid_hdr)
    HM_G=$(sh_ settings get global hdr_enabled | tr -d ' ')
}

# hm_hdr_over: the first temperature reading at or over the watch-fans limits (cw ABS_CW 68, others ABS_OTHER 64), the
# first fan app warning (SmcService TEMP_WARNING, level 5: the fans race), or, after log line HM_HDR_FROM (the HDR
# write), the first reading that is not valid (hm_hdr_bad's rule); empty when none
hm_hdr_over() {
    awk -v cw="$ABS_CW" -v ot="$ABS_OTHER" -v from="${HM_HDR_FROM:-0}" -v what="$HM_HOT_WHAT" "$HM_HDR_VALID_AWK"'
        /status temperatures=/ {
            s = $0; sub(/.*status temperatures=/, "", s); sub(/[ \t].*/, "", s)
            n = split(s, a, ",")
            for (i = 1; i <= n; i++) {
                split(a[i], kv, ":")
                if (kv[2] ~ /^-?[0-9]+$/) { lim = (kv[1] == "cw") ? cw : ot
                    if (kv[2] + 0 >= lim) { print kv[1] " at " kv[2] " C (limit " lim " C)"; exit } }
            }
            if (NR > from && !valid(s)) { print "a bad temperature reading while " what " is changed (" s "; all six sensors must read -19..149 C)"; exit }
        }
        /TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage/ { print "fan app warning (fans racing): " substr($0, 1, 120); exit }
    ' "$LOG" 2>/dev/null
}

# hm_hdr_hot REASON: HDR back to its saved value at once (the session undo, then TvConfig and hdr_enabled as found,
# read back), then stop with exit 3; the EXIT trap does the rest of the end restore (LiveTV, input, CEC, lock)
hm_hdr_hot() {
    HM_HDR_WATCH=0
    HM_RESTORING=1; HM_DEADLINE=$(( $(date +%s) + HM_RESTORE_MAX_S )); rm -f "$O/adb-stuck"
    trap '' INT TERM HUP
    echo; echo "!!! HOT: $1 while HDR was changed: HDR goes back to its saved value now"
    hm_photo_stop
    hm_row FAIL "while HDR is changed: valid readings every 12 s, none at the limits (cw $ABS_CW, others $ABS_OTHER), rise <= $MAX_RISE C, no fan warning, at most $HM_HDR_CHANGED_S s" "$1: HDR put back at once, stage stopped (exit 3)"
    hm_hdr_restore && echo "HDR is back to its saved value (TvConfig $(hm_hdr_saved tv), hdr_enabled $(hm_hdr_saved global), read back)"
    echo "FAIL  $1"
    echo "STAGE3 ${STAGE3_NAME:-HDMIMENU HDR} FAIL (hot: HDR put back at once; logs in $O)"
    exit 3
}

# hm_hdr_restore: once the stage saved the start (hdr-saved.txt): the session's undo, TvConfig HDR written back when it
# still differs (0 or 1: the stage writes nothing otherwise), hdr_enabled put / deleted back, all read back. Loud
# NOT RESTORED with the commands.
hm_hdr_restore() {
    local tv0 g0 bad=
    [ "$HM_HDR_DONE" = 1 ] && return 0
    [ -s "$O/hdr-saved.txt" ] || return 0
    tv0=$(hm_hdr_saved tv); g0=$(hm_hdr_saved global)
    hm_hook hdr-restore-undo 90 --ez undo true
    hm_hdr_now hdr-restore-read
    if [ "$HM_TV" != "$tv0" ]; then
        hm_hook hdr-restore-tv 90 --es tv $HM_HDR_KEY --ei value "$tv0"
        hm_hdr_now hdr-restore-read2
    fi
    if [ "$HM_G" != "$g0" ]; then
        if [ "$g0" = null ]; then sh_ settings delete global hdr_enabled > /dev/null
        else sh_ settings put global hdr_enabled "$g0" > /dev/null; fi
        HM_G=$(sh_ settings get global hdr_enabled | tr -d ' ')
    fi
    { echo "tv=$HM_TV"; echo "global=$HM_G"; } > "$O/hdr-restored.txt"
    [ "$HM_TV" = "$tv0" ] || bad="$bad TvConfig $HM_HDR_KEY='$HM_TV' (was $tv0)"
    [ "$HM_G" = "$g0" ] || bad="$bad hdr_enabled='$HM_G' (was $g0)"
    if [ -z "$bad" ]; then HM_HDR_DONE=1; HM_HDR_WATCH=0; NO_TEMP_S=25; return 0; fi
    echo; echo "!!! NOT RESTORED: HDR differs from the start:$bad"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv $HM_HDR_KEY --ei value $tv0"
    [ "$g0" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global hdr_enabled" \
        || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global hdr_enabled $g0"
    return 1
}

# hm_hdr_span FROMLINE: seconds (logcat time) between the oldest and newest of the last 3 temperature readings after
# line FROMLINE; empty when there are fewer than 3
hm_hdr_span() {
    tail -n +$(($1 + 1)) "$LOG" | grep 'status temperatures=' | tail -3 | python3 -I -c '
import re, sys
ts = []
for l in sys.stdin:
    m = re.match(r"(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})", l)
    if m:
        mo, d, h, mi, s, ms = (int(x) for x in m.groups())
        ts.append((((mo * 31 + d) * 24 + h) * 60 + mi) * 60 + s + ms / 1000.0)
print("%.1f" % (max(ts) - min(ts)) if len(ts) >= 3 else "")'
}
# hm_hdr_peaks FROMLINE: the highest reading per sensor after line FROMLINE ("blue 45, cw 61, ...")
hm_hdr_peaks() {
    tail -n +$(($1 + 1)) "$LOG" | sed -n 's/.*status temperatures=\([^ ]*\).*/\1/p' | tr ',' '\n' \
        | awk -F: '$2 ~ /^-?[0-9]+$/ { if (!($1 in p) || $2 + 0 > p[$1]) p[$1] = $2 + 0 } END { for (k in p) printf "%s %d\n", k, p[k] }' \
        | sort | paste -sd, - | sed 's/,/, /g'
}
hm_hdr_lasttemp() { grep 'status temperatures=' "$LOG" | tail -1 | sed 's/.*status temperatures=//'; }

# hm_hdr_fresh TAG PCT [FROMLINE]: before an HDR or 3D write: >= 3 new temperature readings, all valid (six plausible sensors), the last
# 3 within 15 s (logcat time), none at the limits (hm_temps). Waits at most 20 s (one settings read every 2 s); stops
# at the first bad reading. Writes the row; 0 when fresh. Called right before the write (nothing slow in between).
# FROMLINE (optional, the 3D panel part): readings logged since that line count too (a watch just before), so no wait
# when the last 3 of them are valid and within 15 s (no reading for 12 s stops the stage anyway: NO_TEMP_S).
hm_hdr_fresh() {
    local m i n=0 span bad=
    m=${3:-$(wc -l < "$LOG" | tr -d ' ')}
    for ((i = 0; i < 40; i++)); do
        n=$(tail -n +$((m + 1)) "$LOG" | grep -c 'status temperatures=')
        bad=$(hm_hdr_bad $m)
        [ -n "$bad" ] && break
        [ "$n" -ge 3 ] && break
        [ $((i % 4)) = 0 ] && sh_ settings get global $HM_HOT_KEEP > /dev/null
        line $2 "Fresh temperature readings before the $HM_HOT_WHAT write ($1): $n/3"
        hm_sleep 0.5
        hm_temps
    done
    hm_temps
    [ -z "$bad" ] && bad=$(hm_hdr_bad $m)
    if [ -n "$bad" ]; then
        hm_row FAIL "$1: before the $HM_HOT_WHAT write, >= 3 temperature readings within 15 s, none at the limits" "a bad reading ($bad; all six sensors must read -19..149 C): nothing written"
        return 1
    fi
    span=$(hm_hdr_span $m)
    if [ "$n" -ge 3 ] && [ -n "$span" ] && awk -v s="$span" 'BEGIN { exit !(s <= 15) }'; then
        hm_row PASS "$1: before the $HM_HOT_WHAT write, >= 3 temperature readings within 15 s, none at the limits" "$n new readings, last 3 within $span s; now $(hm_hdr_lasttemp)"
        return 0
    fi
    hm_row FAIL "$1: before the $HM_HOT_WHAT write, >= 3 temperature readings within 15 s, none at the limits" "$n new readings in 20 s (last 3 within '${span:-?}' s): nothing written"
    return 1
}

# hm_hdr_watch SECONDS PCT TAG [PHOTO]: HDR is changed: SECONDS (at most HM_HDR_MAX_WATCH_S, by the clock) of live
# AT+Temperature lines, hm_temps every half second (anything unsafe -> hm_hdr_hot: HDR back at once, exit 3). One
# settings read every 3 s keeps adb busy and shows whether hdr_enabled stays as written. PHOTO: the camera photo
# taken in the background meanwhile (hm_photo_bg); waited for, still checking, before the row. Writes the row.
hm_hdr_watch() {
    local s=$1 i m c want t0 end now next step sec
    [ "$s" -gt "$HM_HDR_MAX_WATCH_S" ] && s=$HM_HDR_MAX_WATCH_S
    [ "$s" -lt 1 ] && s=1
    m=$(wc -l < "$LOG" | tr -d ' ')
    sec=$(awk -v n="$HM_NAP" 'BEGIN { v = int(1000 * n); print (v < 1 ? 1 : v) }')     # ms per (scaled) second
    step=$((3 * sec)); t0=$(hm_ms); end=$((t0 + s * sec)); next=$t0
    [ -n "${4:-}" ] && hm_photo_bg "$4"
    while :; do
        now=$(hm_ms)
        [ "$now" -ge "$end" ] && break
        if [ "$now" -ge "$next" ]; then sh_ settings get global $HM_HOT_KEEP > /dev/null; next=$((now + step)); fi
        line $2 "$HM_HOT_WHAT changed ($3): watching the temperatures $(((now - t0) / sec + 1))/$s s, now $(hm_hdr_lasttemp)"
        hm_sleep 0.5
        hm_temps
    done
    for ((i = 0; i < 70; i++)); do       # the photo ends within 25 s (timeout); the temperatures are still checked
        [ -n "$HM_PHOTO_PID" ] && kill -0 "$HM_PHOTO_PID" 2>/dev/null || break
        line $2 "$HM_HOT_WHAT changed ($3): waiting for the camera photo, now $(hm_hdr_lasttemp)"
        perl -e 'select(undef, undef, undef, 0.5)'
        hm_temps
    done
    hm_photo_stop
    c=$(tail -n +$((m + 1)) "$LOG" | grep -c 'status temperatures=')
    want=$(( (s + 11) / 12 ))
    if [ "$c" -ge "$want" ]; then
        hm_row PASS "$3: $s s watch with $HM_HOT_WHAT changed, >= 1 reading per 12 s, none at the limits" "$c readings (>= $want); peaks $(hm_hdr_peaks $m)"
    else
        hm_row FAIL "$3: $s s watch with $HM_HOT_WHAT changed, >= 1 reading per 12 s, none at the limits" "$c readings (need >= $want); peaks $(hm_hdr_peaks $m)"
    fi
}

# hm_hdr_writes V ROWNAME: the row of one HDR write through the panel: `write tv g_video__vid_hdr=V result=ok` before
# `write global hdr_enabled=V result=ok` (after the mark), and settings reads V back; 0 when all of it holds
hm_hdr_writes() {
    local lt lg nt ng g2
    lt=$(hm_new | grep -n "Prism: write tv $HM_HDR_KEY=$1 result=" | tail -1)
    lg=$(hm_new | grep -n "Prism: write global hdr_enabled=$1 result=" | tail -1)
    nt=${lt%%:*}; ng=${lg%%:*}
    g2=$(sh_ settings get global hdr_enabled | tr -d ' ')
    if [[ "$lt" == *result=ok* ]] && [[ "$lg" == *result=ok* ]] && [ -n "$nt" ] && [ -n "$ng" ] && [ "$nt" -lt "$ng" ] && [ "$g2" = "$1" ]; then
        hm_row PASS "$2" "$(echo "$lt" | sed 's/^.*Prism: //'); $(echo "$lg" | sed 's/^.*Prism: //'); settings $g2"
        return 0
    fi
    hm_row FAIL "$2" "tv: '$(echo "$lt" | sed 's/^.*Prism: //')'; global: '$(echo "$lg" | sed 's/^.*Prism: //')'; settings hdr_enabled '$g2'; $(hm_last 'Prism: hdmi menu: .* not stored')"
    return 1
}

# EXIT-trap restore (stage3_exit)
hm_restore() {
    if hm_cleanup; then
        RESTORE_OK=1
        if [ -n "$HM_PICK" ]; then
            echo "our screens are closed, LiveTV is up on input $HM_PICK, general_last_channel, the CEC keys, the aspect ratio, HDR, the EDID version and 3D read back as found, the device lock is released"
        else
            echo "nothing was changed on the projector; the device lock is not held"
        fi
    fi
    hm_stop_capture
}

# hm_begin NAME: lock, trap, connect, refuse unless an input plays in LiveTV, logcat (MonitorService temperatures as
# `status temperatures=` lines), the state before
hm_begin() {
    [ -n "$CHROMA_SERIAL" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
    A="$ADB -s $CHROMA_SERIAL"
    O=${CHROMA_LOGS:-$CHROMA_REPO/work/logs}/projector-check/stage3-hdmimenu-$1-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$O"
    LOG="$O/logcat.txt"
    # one adb shell call, at most 30 s; one that times out marks adb stuck (hm_temps stops the stage at the next
    # key or wait; until then the calls are skipped). In the end restore: skipped past its deadline.
    sh_() {
        if [ "$HM_RESTORING" = 1 ]; then [ "$(date +%s)" -le "$HM_DEADLINE" ] || return 1
        elif [ -e "$O/adb-stuck" ]; then return 1; fi
        timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'
        [ "${PIPESTATUS[0]}" = 124 ] && [ "$HM_RESTORING" != 1 ] && echo "$*" > "$O/adb-stuck"
        return 0
    }
    STAGE3_NAME="HDMIMENU $(echo "$1" | tr a-z A-Z)"; RESTORE_FN=hm_restore
    lpid=; STAGE3_DONE=0; RESTORE_OK=0; HM_CLEANED=0; HM_RESTORING=0; HM_LOCKED=0; HM_PICK=; HM_LC0=; HM_ASPECT_DONE=0
    HM_HDR_DONE=0; HM_HDR_WATCH=0; HM_HDR_FROM=0; HM_HDR_UNTIL=0; HM_PHOTO_PID=; HM_CAP_PID=; RISE_FROM=0; HM_3D_DONE=0; HM_3D_WROTE=0; HM_3D_INPUT_OK=0
    HM_HOT_WHAT=HDR; HM_HOT_FN=hm_hdr_hot; HM_HOT_KEEP=hdr_enabled; HM_HDR_CHANGED_S=$HM_HDR_CHANGED_S0; HM_EDID_DONE=0; HM_EDID_HW=; HM_EDID_WROTE=0; HM_EDID_CHG_MARK=0; HM_FMT=
    HM_CLEAN_RC=0; HM_CEC_OK=0; HM_CEC_BAD=; HM_PERL=; HM_DEADLINE=$(( $(date +%s) + HM_MAX_S )); rm -f "$O/adb-stuck"
    MAX_RISE=3; NO_TEMP_S=25; NO_TEMP_FIRST_S=25
    : > "$O/rows.tsv"; : > "$O/backs.tsv"; : > "$O/keys.txt"
    trap 'echo; echo "interrupted"; exit 130' INT TERM
    line 0 "Connecting to $CHROMA_SERIAL"
    timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
    [ "$(sh_ getprop sys.boot_completed)" = 1 ] || { line 100 "projector not reachable or not started"; echo; exit 2; }
    sh_ pm path $PKG > "$O/pm-path.txt"
    [ -s "$O/pm-path.txt" ] || { line 100 "app $PKG is not installed"; echo; exit 2; }
    sh_ getprop ro.build.type > "$O/build-type.txt"
    sh_ getprop ro.build.fingerprint > "$O/fingerprint.txt"
    HM_LOC=$(sh_ getprop persist.sys.locale)
    local usc dp psd t
    usc=$(sh_ settings get secure user_setup_complete); dp=$(sh_ settings get global device_provisioned); psd=$(sh_ settings get global prism_setup_done)
    if [ "$usc" != 1 ] || [ "$dp" != 1 ] || [ "$psd" != 1 ]; then
        line 100 "first setup is not complete"; echo
        echo "ABORT: user_setup_complete='$usc' device_provisioned='$dp' prism_setup_done='$psd' (all three must be 1). Nothing was touched."
        exit 2
    fi
    t=$(hm_top)
    if ! [[ "$t" =~ $HM_LIVETV_RE ]]; then
        line 100 "no input playing in LiveTV"; echo
        echo "ABORT: start this stage with an input playing in LiveTV (top is '${t:-unreadable}'). Nothing was touched."
        exit 2
    fi
    trap stage3_exit EXIT      # from here, whatever ends the run: screens closed, LiveTV, keys as found, lock released
    line 1 "Taking the device lock"
    if [ -n "${REMOTE_CHECK_LOCK_HELD:-}" ] \
        && [ "$(bash "$HM_LOCK" who 2>/dev/null | cut -d' ' -f1)" = "$REMOTE_CHECK_LOCK_HELD" ]; then
        echo; echo "device lock held by the caller ($REMOTE_CHECK_LOCK_HELD): used, not taken or released here"
    elif timeout 600 bash "$HM_LOCK" take hdmimenu-check > /dev/null; then HM_LOCKED=1
    else echo "ABORT: the device lock could not be taken. Nothing was touched."; exit 2; fi
    HM_LC0=$(sh_ settings get global general_last_channel | tr -d ' ')
    case "$HM_LC0" in 7|6|5|2) HM_PICK=$HM_LC0 ;; *) HM_PICK=7 ;; esac
    case "$HM_LC0" in null|''|0) HM_SRC=7 ;; *[!0-9]*) HM_SRC=-1 ;; *) HM_SRC=$HM_LC0 ;; esac
    hm_cec_save
    { echo "top=$t"; echo "general_last_channel=$HM_LC0"; echo "source=$HM_SRC"; echo "pick_at_end=$HM_PICK"; echo "locale=$HM_LOC"
      echo "cec=$(tr '\n' ' ' < "$O/cec-saved.txt" 2>/dev/null)${HM_CEC_BAD:+ not saved:$HM_CEC_BAD}"; } > "$O/start.txt"
    sh_ dumpsys dropbox > "$O/dropbox-before.txt"
    # the EDID stage reads the signal format from LiveTV's log: what was logged before the clear is kept
    [ "$1" = edid ] && timeout 15 $A logcat -d -v threadtime 2>/dev/null | tr -d '\r' > "$O/logcat-pre.txt"
    line 3 "Clearing logcat"
    timeout 15 $A logcat -c 2>/dev/null; timeout 15 $A logcat -b crash -c 2>/dev/null
    $A logcat -v threadtime 2>/dev/null > >(perl -ne '
        BEGIN { $| = 1 }
        s/ Prism +: / Prism: /;
        print;
        if (/temperature info: AT\+Temperature#(\S+)/) {
            my %f = ($1 =~ /(Ntc\w+?):(-?\d+)/g);
            my @n = (["NtcCw1", "cw"], ["NtcDmd1", "dmd"], ["NtcRedLaser1", "red"], ["NtcGreenLaser1", "green"],
                     ["NtcBlueLaser1", "blue"], ["NtcEnv1", "env"]);
            print substr($_, 0, 18) . " status temperatures=" .
                join(",", map { $_->[1] . ":" . (defined $f{$_->[0]} ? $f{$_->[0]} : "?") } @n) . "\n";
        }' > "$LOG") &
    lpid=$!
    LASTCHG=$(date +%s); LASTN=0
    MARK=0
    hm_wait 'status temperatures=' 25 4 "Waiting for the first temperature reading" \
        || abort_stage3 "no MonitorService temperature line within 25 s: nothing pressed"
    hm_cap before
}

# hm_end: the common end: state after, collect, close (LiveTV, keys as found, lock), table
hm_end() {
    local lc t
    line 92 "Back to LiveTV, reading the state after"
    sh_ dumpsys dropbox > "$O/dropbox-after.txt"
    if comm -13 <(sort "$O/dropbox-before.txt") <(sort "$O/dropbox-after.txt") | grep -Eqi 'crash|anr|tombstone'; then
        sh_ dumpsys dropbox --print > "$O/dropbox-print-after.txt"
    fi
    timeout 15 $A logcat -b crash -d 2>/dev/null | tr -d '\r' > "$O/crash-buffer.txt"
    if hm_cleanup; then RESTORE_OK=1; fi
    lc=$(sh_ settings get global general_last_channel | tr -d ' '); t=$(hm_top)
    if [[ "$t" =~ $HM_LIVETV_RE ]] && [ "$lc" = "$HM_LC0" ]; then
        hm_row PASS "end: LiveTV on top on the input found" "top $t, general_last_channel '$lc' (found '$HM_LC0', InputsHook pick $HM_PICK)"
    else
        hm_row FAIL "end: LiveTV on top on the input found" "top '${t:-unreadable}', general_last_channel '$lc' (found '$HM_LC0')"
    fi
    hm_sleep 1
    hm_stop_capture
    line 100 "Collected in $O"; echo
    STAGE3_DONE=1
    trap - EXIT INT TERM
}

# hm_shape: the first panel of the read stage, read-only checks of what it shows
hm_shape() {
    local want n got src tv cec g acts lt
    if ! hm_open first 8 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line within 6 s, or ImageActivity not on top (top '${HM_TOP:-unreadable}'); is the hooked LiveTV (target 16) installed?"
        return 1
    fi
    hm_acts panel
    hm_cap panel
    hm_row PASS "MENU in LiveTV opens Prism's HDMI menu" "top $HM_TOP; $HM_SHOWN"
    lt=$(hm_livetv "$O/acts-panel.txt")
    case "$lt" in
        *state=PAUSED*stopped=false*) hm_row PASS "LiveTV paused under the panel, not stopped (picture keeps playing)" "$lt" ;;
        *) hm_row FAIL "LiveTV paused under the panel, not stopped (picture keeps playing)" "LiveTV record: '${lt:-not found}' (see acts-panel.txt)" ;;
    esac
    hm_png panel && hm_row PASS "screencap of the panel (adb screencap)" "$O/panel.png" \
        || hm_row FAIL "screencap of the panel (adb screencap)" "missing or not a PNG: $O/panel.png"
    src=$(hm_field "$HM_SHOWN" source); got=$(hm_field "$HM_SHOWN" rows); tv=$(hm_field "$HM_SHOWN" tv)
    if [ "$HM_SRC" = 2 ]; then want=IMAGE_MODE,LIGHT_MODE,AUDIO_MODE,THREE_D,THREE_D_SYNC,HDR,KEYSTONE,FOCUS,ASPECT; n=9
    else want=IMAGE_MODE,LIGHT_MODE,AUDIO_MODE,THREE_D,THREE_D_SYNC,HDMI20,CEC,HDR,KEYSTONE,FOCUS,ASPECT; n=11; fi
    [ "$src" = "$HM_SRC" ] && hm_row PASS "panel source = general_last_channel" "source=$src (general_last_channel '$HM_LC0')" \
        || hm_row FAIL "panel source = general_last_channel" "source=$src, expected $HM_SRC (general_last_channel '$HM_LC0')"
    [ "$got" = "$want" ] && hm_row PASS "$n rows in VAVA's order for source $HM_SRC" "$got" \
        || hm_row FAIL "$n rows in VAVA's order for source $HM_SRC" "got '$got', want '$want'"
    [ "$tv" = ok ] && hm_row PASS "TvConfig door open (tv=ok), the TvConfig rows have values" "$(hm_field "$HM_SHOWN" values)" \
        || hm_row FAIL "TvConfig door open (tv=ok), the TvConfig rows have values" "tv=$tv after 12 s"
    cec=$(echo "$HM_SHOWN" | sed -n 's/.*values=.*cec:\([^ ,]*\).*/\1/p')
    g=$(sh_ settings get global hdmi_control_keyevent | tr -d ' '); [ "$g" = null ] && g=0
    [ -n "$cec" ] && [ "$cec" = "$g" ] && hm_row PASS "CEC value = settings hdmi_control_keyevent (null = 0)" "panel cec:$cec, settings $g" \
        || hm_row FAIL "CEC value = settings hdmi_control_keyevent (null = 0)" "panel cec:'$cec', settings $g"
    hm_row INFO "values read (3d, hdr, edid, aspect: raw TvConfig)" "$(hm_field "$HM_SHOWN" values)"
    hm_dump panel
    hm_row INFO "panel on screen (uiautomator)" "$(hm_ui rows panel image_mode)"
    hm_title
    return 0
}

# hm_title: the panel's title is the input's name (VAVA's: HDMI1/2/3, AV, or the input's custom label) and the line
# under it the CEC device's name when there is one (dumpsys hdmi_control display_name), none without
hm_title() {
    local r t u want names other= row="panel title: the input name, the CEC device name under it" d
    r=$(hm_ui title panel image_mode)
    case "$r" in ERR*) hm_row FAIL "panel title: the input name, the CEC device name under it" "${r#ERR }"; return ;; esac
    t=$(echo "$r" | cut -f2); u=$(echo "$r" | cut -f3)
    case "$HM_SRC" in 7) want=HDMI1 ;; 6) want=HDMI2 ;; 5) want=HDMI3 ;; 2) want=AV ;; *) want= ;; esac
    names=$(sh_ dumpsys hdmi_control | sed -n 's/.*display_name: \(.*\) power_status:.*/\1/p' | sort -u)
    d="title '$t', under it '$u' (input $HM_SRC = $want; CEC devices: $(echo "$names" | tr '\n' ',' | sed 's/,$//'))"
    if [ -z "$t" ]; then hm_row FAIL "$row" "no title above the rows; $d"; return; fi
    case "$t" in HDMI1|HDMI2|HDMI3|AV|USB) [ "$t" != "$want" ] && other=1 ;; esac
    if [ -n "$other" ]; then hm_row FAIL "$row" "another input's name: $d"; return; fi
    if [ -n "$names" ]; then
        if [ -n "$u" ] && echo "$names" | grep -qxF -- "$u"; then
            [ "$t" = "$want" ] && hm_row PASS "$row" "$d" || hm_row INFO "$row" "custom label (not checked): $d"
        else
            hm_row FAIL "$row" "a CEC device is known, the line under the title is not its name: $d"
        fi
    elif [ -n "$u" ]; then hm_row INFO "$row" "no CEC device in dumpsys hdmi_control to check the line under the title: $d"
    elif [ "$t" = "$want" ]; then hm_row PASS "$row" "$d"
    else hm_row INFO "$row" "custom label (not checked): $d"; fi
}

# hm_menu_closes: MENU with the panel open closes it, and nothing opens it again
hm_menu_closes() {
    mark_log
    hm_key KEYCODE_MENU
    if hm_wait_top "$HM_LIVETV_RE" 3; then
        hm_row PASS "MENU with the panel open closes it (within 3 s)" "top $HM_TOP; $(hm_last 'hdmi menu closed by MENU')"
    else
        hm_row FAIL "MENU with the panel open closes it (within 3 s)" "top '${HM_TOP:-unreadable}'"; hm_to_livetv
    fi
    hm_sleep 3
    local n; n=$(hm_new | grep -c 'Prism: hdmi menu shown')
    [ "$n" = 0 ] && [[ "$(hm_top)" =~ $HM_LIVETV_RE ]] && hm_row PASS "closed panel does not reopen (3 s later)" "LiveTV on top, no new 'hdmi menu shown'" \
        || hm_row FAIL "closed panel does not reopen (3 s later)" "$n new 'hdmi menu shown' lines, top '$(hm_top)'"
}

# hm_settings: OK on Image Mode opens Image Settings; Back returns to the panel on Image Mode; MENU inside closes all
hm_settings() {
    local r
    hm_open settings 30 ok || { hm_row FAIL "OK on Image Mode opens Image Settings" "the panel did not open"; hm_to_livetv; return; }
    hm_goto image_mode settings || { hm_row FAIL "OK on Image Mode opens Image Settings" "$HM_NAVERR"; hm_to_livetv; return; }
    mark_log
    hm_key KEYCODE_DPAD_CENTER
    hm_sleep 2
    hm_dump settings; hm_cap settings
    r=$(hm_ui has settings image_settings)
    if [[ "$(hm_top)" =~ $HM_IMAGE_RE ]] && [ "${r%%$'\t'*}" = YES ] && ! hm_new | grep -q 'Prism: hdmi menu shown'; then
        hm_row PASS "OK on Image Mode opens Image Settings (same activity)" "title '${r#*$'\t'}' on screen"
    else
        hm_row FAIL "OK on Image Mode opens Image Settings (same activity)" "top '$(hm_top)', title '${r#*$'\t'}' on screen: ${r%%$'\t'*}"
    fi
    mark_log
    hm_key KEYCODE_BACK
    if hm_wait 'Prism: hdmi menu shown' 6 32 "Back from Image Settings"; then
        hm_dump settings-back
        r=$(hm_ui focus settings-back image_mode)
        if [ "${r%%$'\t'*}" = YES ]; then
            hm_row PASS "Back from Image Settings returns to the panel, focus on Image Mode" "${r#*$'\t'}"
        else          # no OK on an unchecked row (it could be CEC Function, a write)
            hm_row FAIL "Back from Image Settings returns to the panel, focus on Image Mode" "${r#*$'\t'}; OK not pressed"
            hm_to_livetv; return
        fi
    else
        hm_row FAIL "Back from Image Settings returns to the panel, focus on Image Mode" "no new 'hdmi menu shown' line; top '$(hm_top)'"
        hm_to_livetv; return
    fi
    hm_key KEYCODE_DPAD_CENTER                     # Image Settings again (the focus is on Image Mode)
    hm_sleep 2
    mark_log
    hm_key KEYCODE_MENU
    if hm_wait_top "$HM_LIVETV_RE" 3; then
        hm_row PASS "MENU inside Image Settings closes the whole panel (LiveTV within 3 s)" "top $HM_TOP; $(hm_last 'hdmi menu closed by MENU')"
    else
        hm_row FAIL "MENU inside Image Settings closes the whole panel (LiveTV within 3 s)" "top '${HM_TOP:-unreadable}'"; hm_to_livetv
    fi
}

# hm_goto STRING TAG: moves the focus to the row labelled STRING (Down/Up only, counted from a uiautomator dump), then
# checks the focus is on it; HM_NAVERR says why not
hm_goto() {
    local r k n i
    hm_dump "$2-nav"
    r=$(hm_ui nav "$2-nav" "$1")
    case "$r" in
        DOWN*|UP*) k=${r%% *}; n=${r#* }
            for ((i = 0; i < n; i++)); do hm_key KEYCODE_DPAD_$k; hm_sleep 0.4; done ;;
        *) HM_NAVERR=${r#ERR }; return 1 ;;
    esac
    hm_sleep 0.5
    hm_dump "$2-focus"
    r=$(hm_ui focus "$2-focus" "$1")
    [ "${r%%$'\t'*}" = YES ] && return 0
    HM_NAVERR="the focus is not on the row after $k x$n: ${r#*$'\t'}"
    return 1
}

# hm_child STRING CLASS TAG PCT: OK opens our screen CLASS; the panel is not drawn under it; Back returns to the panel
# with the focus on that row; Back again gives LiveTV
hm_child() {
    local s=$1 cls=$2 tag=$3 pct=$4 name under r
    name="$tag ($cls)"
    hm_open $tag $pct ok || { hm_row FAIL "OK on $name opens it" "the panel did not open"; hm_to_livetv; return; }
    hm_goto $s $tag || { hm_row FAIL "OK on $name opens it" "$HM_NAVERR"; hm_to_livetv; return; }
    mark_log
    hm_key KEYCODE_DPAD_CENTER
    if ! hm_wait_top "org\.prism\.projector/.*\.$cls\$" 6; then
        hm_row FAIL "OK on $name opens it" "top '${HM_TOP:-unreadable}'"; hm_to_livetv; return
    fi
    hm_sleep 2
    hm_cap child-$tag
    hm_row PASS "OK on $name opens it" "top $HM_TOP; $(hm_new | grep -m1 -E 'Prism: (light screen opened|audio mode screen opened|keystone screen opened|focus screen opened)' | sed 's/^.*Prism: //' | cut -c1-120)"
    under=$(hm_new | grep -c 'Prism: hdmi menu shown')
    [ "$under" = 0 ] && hm_row PASS "panel not drawn under $tag" "no 'hdmi menu shown' while $cls is up; screencap child-$tag.png" \
        || hm_row FAIL "panel not drawn under $tag" "$under 'hdmi menu shown' line(s) while $cls was up"
    mark_log
    hm_key KEYCODE_BACK
    if hm_wait 'Prism: hdmi menu shown' 6 $((pct + 3)) "Back from $tag" && hm_wait_top "$HM_IMAGE_RE" 3; then
        hm_sleep 0.5
        hm_dump $tag-back
        r=$(hm_ui focus $tag-back $s)
        [ "${r%%$'\t'*}" = YES ] && hm_row PASS "Back from $tag returns to the panel, focus kept on its row" "${r#*$'\t'}" \
            || hm_row FAIL "Back from $tag returns to the panel, focus kept on its row" "${r#*$'\t'}"
        hm_back_panel "after $tag" $((pct + 4))
    else
        hm_row FAIL "Back from $tag returns to the panel, focus kept on its row" "no new 'hdmi menu shown' line, top '$(hm_top)'"
        hm_to_livetv
    fi
}

# hm_held: MENU held in LiveTV opens the panel once and it stays; held on the panel it closes and does not reopen
hm_held() {
    local n k
    mark_log
    hm_key --longpress KEYCODE_MENU
    if hm_wait 'Prism: hdmi menu shown' 6 74 "Held MENU in LiveTV"; then
        hm_sleep 3
        n=$(hm_new | grep -c 'Prism: hdmi menu shown'); k=$(hm_new | grep -c 'hdmi menu: opened again, kept as it is')
        [[ "$(hm_top)" =~ $HM_IMAGE_RE ]] && [ "$n" = 1 ] \
            && hm_row PASS "held MENU in LiveTV opens the panel once and it stays open" "1 'hdmi menu shown', $k 'opened again, kept' line(s), top $(hm_top)" \
            || hm_row FAIL "held MENU in LiveTV opens the panel once and it stays open" "$n 'hdmi menu shown' line(s), top '$(hm_top)'"
    else
        hm_row FAIL "held MENU in LiveTV opens the panel once and it stays open" "no 'hdmi menu shown' line; top '$(hm_top)'"
        hm_to_livetv; return
    fi
    [[ "$(hm_top)" =~ $HM_IMAGE_RE ]] || { hm_to_livetv; hm_open held 76 || { hm_row FAIL "held MENU on the panel closes it and it does not reopen" "the panel did not open"; hm_to_livetv; return; }; }
    mark_log
    hm_key --longpress KEYCODE_MENU
    if hm_wait_top "$HM_LIVETV_RE" 4; then
        hm_sleep 3
        n=$(hm_new | grep -c 'Prism: hdmi menu shown')
        [ "$n" = 0 ] && [[ "$(hm_top)" =~ $HM_LIVETV_RE ]] \
            && hm_row PASS "held MENU on the panel closes it and it does not reopen" "$(hm_last 'hdmi menu closed by MENU'); 3 s later LiveTV, no new 'hdmi menu shown'" \
            || hm_row FAIL "held MENU on the panel closes it and it does not reopen" "$n new 'hdmi menu shown' line(s), top '$(hm_top)'"
    else
        hm_row FAIL "held MENU on the panel closes it and it does not reopen" "top '${HM_TOP:-unreadable}' after the long press"
        hm_to_livetv
    fi
}

# hm_cold TAG STRING CLASS PCT: Prism stopped, the input picked again, MENU at once: the panel shows at once (TvConfig
# rows may be dimmed); the child CLASS is opened before the TvConfig door opens and the panel must not be drawn under
# it; Back shows the panel with tv=ok and the focus on that row
hm_cold() {
    local tag=$1 s=$2 cls=$3 pct=$4 t0 t1 first tv cm under r pid
    line $pct "Cold MENU ($tag): ending Prism's process, picking input $HM_PICK"
    # `am kill`, not force-stop: it ends Prism's process only when nothing keeps it (a running sleep timer's service
    # does) and keeps its alarms and services; force-stop would cancel a sleep timer
    sh_ am kill $PKG > /dev/null
    hm_sleep 1
    pid=$(sh_ pidof $PKG | tr -dc '0-9 ')
    if [ -n "${pid// /}" ]; then
        hm_row INFO "cold MENU ($tag): panel shows at once" "not exercised: Prism is still running after am kill (pid $pid; a service keeps it, e.g. a sleep timer); not force-stopped, so its alarms stay"
        return
    fi
    sh_ am start -n $PKG/.InputsHook --ei pick $HM_PICK --ez force true > /dev/null
    hm_wait_top "$HM_LIVETV_RE" 8 || { hm_row FAIL "cold MENU ($tag): panel shows at once" "LiveTV not on top after the pick: '${HM_TOP:-unreadable}'"; hm_to_livetv; return; }
    mark_log
    t0=$(hm_ms)
    hm_key KEYCODE_MENU
    if ! hm_wait 'Prism: hdmi menu shown' 6 $pct "Cold MENU ($tag): waiting for the panel"; then
        hm_row FAIL "cold MENU ($tag): panel shows at once" "no 'hdmi menu shown' within 6 s; top '$(hm_top)'"; hm_to_livetv; return
    fi
    t1=$(hm_ms)
    first=$(hm_new | grep -m1 'Prism: hdmi menu shown' | sed 's/^.*Prism: //')
    tv=$(hm_field "$first" tv)
    [ $((t1 - t0)) -le 3000 ] && hm_row PASS "cold MENU ($tag): panel shows at once (<= 3 s)" "$((t1 - t0)) ms to the first line (tv=$tv)" \
        || hm_row FAIL "cold MENU ($tag): panel shows at once (<= 3 s)" "$((t1 - t0)) ms to the first line (tv=$tv)"
    # OK only on a checked focus (a counted Down from an assumed start could land on CEC Function, a write)
    if ! hm_goto $s cold-$tag; then
        hm_row FAIL "cold MENU ($tag): the $tag row reached" "$HM_NAVERR; OK not pressed"; hm_to_livetv; return
    fi
    cm=$(wc -l < "$LOG" | tr -d ' ')
    hm_key KEYCODE_DPAD_CENTER
    if ! hm_wait_top "org\.prism\.projector/.*\.$cls\$" 6; then
        hm_row INFO "cold MENU ($tag): panel not drawn under the $tag bar" "not exercised: '${HM_TOP:-unreadable}' opened (the TvConfig door opened between the keys); run again"
        hm_to_livetv; return
    fi
    hm_wait 'Prism: image screen opened tvconfig=' 12 $((pct + 2)) "Cold MENU ($tag): waiting for the TvConfig door"
    hm_sleep 2
    hm_cap cold-$tag-child
    # from OK on the row to Back: no panel drawn (the door's own "while a child screen is up" line proves it opened then)
    under=$(tail -n +$((cm + 1)) "$LOG" | grep -c 'Prism: hdmi menu shown')
    if [ "$under" != 0 ]; then
        hm_row FAIL "cold MENU ($tag): panel not drawn under the $tag bar" "$under 'hdmi menu shown' line(s) after OK while $cls was up"
    elif tail -n +$((cm + 1)) "$LOG" | grep -q 'tvconfig open while a child screen is up'; then
        hm_row PASS "cold MENU ($tag): panel not drawn under the $tag bar" "the door opened while $cls was up: 'shown on return', no 'hdmi menu shown'; screencap cold-$tag-child.png"
    else
        hm_row INFO "cold MENU ($tag): panel not drawn under the $tag bar" "not exercised: the door opened before OK ($(hm_new | grep -m1 'image screen opened tvconfig=' | sed 's/^.*Prism: //')); no 'hdmi menu shown' while $cls was up"
    fi
    mark_log
    hm_key KEYCODE_BACK
    if hm_wait 'Prism: hdmi menu shown .* tv=ok' 6 $((pct + 4)) "Cold MENU ($tag): Back to the panel" && hm_wait_top "$HM_IMAGE_RE" 3; then
        hm_sleep 0.5
        hm_cap cold-$tag-panel
        hm_dump cold-$tag-back
        r=$(hm_ui focus cold-$tag-back $s)
        [ "${r%%$'\t'*}" = YES ] && hm_row PASS "cold MENU ($tag): Back shows the panel with tv=ok, focus kept" "$(hm_last 'hdmi menu shown' | cut -c1-140); ${r#*$'\t'}; screencap cold-$tag-panel.png" \
            || hm_row FAIL "cold MENU ($tag): Back shows the panel with tv=ok, focus kept" "${r#*$'\t'}"
        hm_back_panel "cold $tag" $((pct + 5))
    else
        hm_row FAIL "cold MENU ($tag): Back shows the panel with tv=ok, focus kept" "no 'hdmi menu shown ... tv=ok' line; top '$(hm_top)'"
        hm_to_livetv
    fi
}

stage3_hdmimenu_read() {
    local rc ok n
    hm_begin read
    [ "$HM_CEC_OK" = 1 ] || hm_row INFO "CEC keys at the start" "not null, 0 or 1:$HM_CEC_BAD; not saved (the read stage presses OK on checked rows only)"
    line 6 "MENU: the panel"
    if hm_shape; then
        line 14 "MENU closes the panel"
        hm_menu_closes
        line 20 "Back on the panel"
        if hm_open back 20; then hm_back_panel "panel" 22
        else printf '%s\t0\t%s\n' "panel" "the panel did not open (top ${HM_TOP:-unreadable})" >> "$O/backs.tsv"; hm_to_livetv; fi
        line 28 "Image Settings"
        hm_settings
        hm_child light_mode LightActivity light 38
        hm_child audio_mode AudioOptionsActivity audio 46
        hm_child image_keystone KeystoneActivity keystone 54
        hm_child image_focus FocusActivity focus 62
        line 72 "Held MENU"
        hm_held
        [ "$HM_SRC" = -1 ] && hm_row INFO "cold MENU" "skipped: general_last_channel '$HM_LC0' is not an input" \
            || { hm_cold light light_mode LightActivity 78; hm_cold audio audio_mode AudioOptionsActivity 85
                 n=$(grep -c 'cold MENU .*panel not drawn under' "$O/rows.tsv" | tr -d ' '); ok=$(grep -c '^INFO.cold MENU .*panel not drawn under' "$O/rows.tsv" | tr -d ' ')
                 [ "$n" = "$ok" ] && hm_row INFO "cold MENU: the 'panel not drawn under the bar' case" "exercised 0 of 2 times (the TvConfig door opened first, or Prism kept running): run again"; }
        ok=$(awk -F'\t' '$2 == 1' "$O/backs.tsv" | wc -l | tr -d ' '); n=$(wc -l < "$O/backs.tsv" | tr -d ' ')
        [ "$n" -gt 0 ] && [ "$ok" = "$n" ] \
            && hm_row PASS "Back on the panel returns to LiveTV, never Prism Settings" "$ok of $n" \
            || hm_row FAIL "Back on the panel returns to LiveTV, never Prism Settings" "$ok of $n; $(awk -F'\t' '$2 != 1 { print $1 ": top " $3 }' "$O/backs.tsv" | head -2 | tr '\n' ';')"
    fi
    n=$(grep -c 'Prism: write global' "$LOG")
    [ "$n" = 0 ] && hm_row PASS "read stage wrote no setting (no Prism 'write global' line)" "none" \
        || hm_row FAIL "read stage wrote no setting (no Prism 'write global' line)" "$n: $(grep -m2 'Prism: write global' "$LOG" | sed 's/^.*Prism: //' | tr '\n' ';')"
    hm_row MANUAL "fallback: VAVA's QuickSetting opens when Prism's panel cannot start" "not scripted (it needs Prism disabled, a package-state change). Host test: test_livetv_hook.KeyMenuHook.test_keymenu_fallback_keeps_quicksetting. By hand: adb shell pm disable-user --user 0 org.prism.projector, MENU on HDMI 1 shows VAVA's panel, Back, then adb shell pm enable org.prism.projector"
    hm_end
    stage3_hdmimenu_table read
    rc=$?
    return $rc
}

stage3_hdmimenu_cec() {
    local rc k v want on0 bad= wl r ok
    hm_begin cec
    if [ "$HM_SRC" = 2 ]; then
        hm_row SKIP "CEC Function switch" "AV input (2): the CEC row is hidden there; run it on an HDMI input"
        hm_end; stage3_hdmimenu_table cec; return $?
    fi
    if [ "$HM_CEC_OK" != 1 ]; then
        hm_row SKIP "OK flips CEC (CEC Function switch)" "the CEC keys at the start are not null, 0 or 1:$HM_CEC_BAD; nothing pressed, nothing written (they could not be put back)"
        hm_end; stage3_hdmimenu_table cec; return $?
    fi
    v=$(hm_cec_saved hdmi_control_keyevent)
    case "$v" in null|0|'') on0=0; want=1 ;; *) on0=1; want=0 ;; esac
    line 10 "MENU: the panel"
    if ! hm_open cec 10 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
    elif ! hm_goto hdmimenu_cec cec; then
        hm_row FAIL "CEC Function row reached" "$HM_NAVERR"
    else
        hm_row PASS "CEC Function row reached (focus on it)" "start: $(tr '\n' ' ' < "$O/cec-saved.txt")"
        line 30 "OK on CEC Function: $on0 -> $want"
        mark_log
        hm_key KEYCODE_DPAD_CENTER
        hm_wait "write global hdmi_control_auto_device_off_enabled=" 6 30 "Waiting for the three writes"
        hm_sleep 1
        wl=$(hm_new | grep -c "write global hdmi_control_[a-z_]*=$want result=ok")
        bad=; for k in $HM_CEC_KEYS; do v=$(sh_ settings get global $k | tr -d ' '); echo "$k=$v" >> "$O/cec-after-ok.txt"; [ "$v" = "$want" ] || bad="$bad $k=$v"; done
        [ -z "$bad" ] && [ "$wl" = 3 ] && hm_row PASS "OK flips CEC: the three keys = $want (write lines and settings read back)" "$wl ok write lines; $(tr '\n' ' ' < "$O/cec-after-ok.txt")" \
            || hm_row FAIL "OK flips CEC: the three keys = $want (write lines and settings read back)" "$wl ok write lines; differ:${bad:- none}"
        hm_cap cec-switched
        r=$(hm_new | grep -i 'keyevent' | grep -vc 'Prism: ')
        hm_row INFO "LiveTV's keyevent log lines after the switch" "$r line(s) not from Prism mention keyevent (passthrough is read by LiveTV per key; no key is sent to the HDMI device here)"
        line 50 "OK again: back to $on0"
        hm_dump cec-again
        r=$(hm_ui focus cec-again hdmimenu_cec)
        if [ "${r%%$'\t'*}" != YES ]; then
            hm_row FAIL "OK again puts the switch back (hdmi_control_keyevent = $on0)" "the focus left CEC Function (${r#*$'\t'}); OK not pressed, the restore below puts the keys back"
        else
            mark_log
            hm_key KEYCODE_DPAD_CENTER
            hm_wait "write global hdmi_control_auto_device_off_enabled=" 6 50 "Waiting for the three writes"
            hm_sleep 1
            v=$(sh_ settings get global hdmi_control_keyevent | tr -d ' '); [ "$v" = null ] && v=0
            [ "$v" = "$on0" ] && hm_row PASS "OK again puts the switch back (hdmi_control_keyevent = $on0)" "$(hm_new | grep -c 'write global hdmi_control_[a-z_]*='"$on0"' result=ok') ok write lines" \
                || hm_row FAIL "OK again puts the switch back (hdmi_control_keyevent = $on0)" "hdmi_control_keyevent '$v'"
        fi
        hm_back_panel "cec" 60
        ok=$(awk -F'\t' '$2 == 1' "$O/backs.tsv" | wc -l | tr -d ' ')
        [ "$ok" = 1 ] && hm_row PASS "Back on the panel returns to LiveTV" "$(cut -f3 "$O/backs.tsv")" \
            || hm_row FAIL "Back on the panel returns to LiveTV" "top $(cut -f3 "$O/backs.tsv")"
    fi
    line 70 "The CEC keys as saved"
    if hm_cec_restore; then
        hm_row PASS "the three CEC keys equal the saved values (read back)" "$(tr '\n' ' ' < "$O/cec-restored.txt")"
    else
        hm_row FAIL "the three CEC keys equal the saved values (read back)" "NOT RESTORED: $(tr '\n' ' ' < "$O/cec-restored.txt" 2>/dev/null)"
    fi
    hm_end
    stage3_hdmimenu_table cec
    rc=$?
    return $rc
}

stage3_hdmimenu_aspect() {
    local rc tv0 g0 pf0 pf i1 v1 line_ k i2 v2 lt lg nt ng ng2 r pid
    hm_begin aspect
    line 6 "Reading the aspect ratio (ImageHook, start 2)"
    g0=$(sh_ settings get global picture_format | tr -d ' ')
    hm_temps
    # `am kill`, not force-stop (as hm_cold): it ends Prism's process only when nothing keeps it and keeps its alarms
    # and services, so a running sleep timer is not cancelled
    sh_ am kill $PKG > /dev/null
    hm_sleep 1
    pid=$(sh_ pidof $PKG | tr -dc '0-9 ')
    [ -n "${pid// /}" ] && hm_row INFO "start read on a fresh Prism process" "Prism still running after am kill (pid $pid; a service keeps it): the start read goes to the running process"
    hm_hook start 8 --ei org.prism.projector.image.start 2 --ez status true
    tv0=$(hm_field "$HM_STATUS" "$HM_ASPECT_FIELD")
    pf0=$(hm_field "$HM_STATUS" tv.pictrue_format)
    if [ -z "$HM_STATUS" ] || [ -z "$tv0" ] || [ "$tv0" = null ]; then
        hm_row FAIL "start aspect read (TvConfig $HM_ASPECT_KEY, Settings picture_format)" "no status line with $HM_ASPECT_FIELD (status: '${HM_STATUS:-none}'); is the Task 9 Prism build installed? Nothing written"
        hm_end; stage3_hdmimenu_table aspect; return $?
    fi
    if [ "$(hm_aspect_index "$tv0")" = -1 ]; then
        hm_row FAIL "start aspect is one of VAVA's six values ($HM_ASPECT_VALUES)" "TvConfig $HM_ASPECT_KEY=$tv0, picture_format $g0: not one of them, nothing written (the undo could not write it back)"
        hm_end; stage3_hdmimenu_table aspect; return $?
    fi
    # compat HdmiBridge copies ANY integer picture_format into TvConfig pictrue_format: with the Global unset or equal
    # to pictrue_format, putting the Global back (Prism's undo, the restore) cannot leave another value there
    if [ "$g0" != null ] && [ "$g0" != "$pf0" ]; then
        hm_row FAIL "start picture_format is unset or equals TvConfig pictrue_format" "picture_format '$g0', TvConfig pictrue_format '${pf0:-unread}': HdmiBridge copies picture_format into pictrue_format, so an undo or restore of '$g0' could leave it there. Nothing written; make them equal first (e.g. choose the ratio once in VAVA's or Prism's menu)"
        hm_end; stage3_hdmimenu_table aspect; return $?
    fi
    hm_row PASS "start picture_format is unset or equals TvConfig pictrue_format" "picture_format $g0, pictrue_format $pf0"
    { echo "tv=$tv0"; echo "global=$g0"; echo "pictrue_format=$pf0"; echo "key=$HM_ASPECT_KEY"; } > "$O/aspect-saved.txt"
    hm_row PASS "start aspect read (TvConfig $HM_ASPECT_KEY, Settings picture_format)" "TvConfig $tv0 ($(hm_aspect_name "$tv0")), picture_format $g0"
    # --- the hook: one TvConfig write, a photo, the undo
    if [ "$tv0" = 8 ]; then v1=10; else v1=8; fi
    hm_photo aspect-start
    line 18 "ImageHook: TvConfig aspect $tv0 -> $v1"
    hm_hook write-tv 18 --es tv "$HM_ASPECT_KEY" --ei value "$v1"
    line_=$(hm_write_line "$HM_ASPECT_KEY" "$v1")
    case "$line_" in
        *result=ok*) hm_row PASS "hook: TvConfig $HM_ASPECT_KEY=$v1 written and read back" "$line_" ;;
        *) hm_row FAIL "hook: TvConfig $HM_ASPECT_KEY=$v1 written and read back" "${line_:-no write line}" ;;
    esac
    hm_sleep 2
    hm_photo aspect-$v1
    hm_row MANUAL "camera: the picture is narrower or wider in aspect-$v1.jpg than in aspect-start.jpg" "$O/aspect-start.jpg, $O/aspect-$v1.jpg ($(cat "$O/photo-aspect-$v1.txt" 2>/dev/null | tail -1 | cut -c1-80)). No change with result=ok: switch HdmiMenu.ASPECT_KEY to g_video__screen_mode, rebuild, run again with HDMIMENU_ASPECT_KEY=g_video__screen_mode (plan Task 9)"
    line 28 "ImageHook: undo"
    hm_hook undo 28 --ez undo true
    r=$(hm_last 'Prism: image undo done')
    hm_aspect_now after-undo
    [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ] \
        && hm_row PASS "hook: undo puts the aspect back (TvConfig and picture_format read back)" "$r; TvConfig $HM_TV, picture_format $HM_G" \
        || hm_row FAIL "hook: undo puts the aspect back (TvConfig and picture_format read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), picture_format '$HM_G' (was $g0)"
    hm_to_livetv || hm_row FAIL "Back from the hook's panel gives LiveTV" "top '$(hm_top)'"
    # --- the panel: MENU, Aspect ratio, one step, OK
    line 40 "MENU: the panel, Aspect ratio"
    if ! hm_open aspect 40 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
    elif ! hm_goto hdmimenu_aspect aspect; then
        hm_row FAIL "Aspect ratio row choosable and reached" "$HM_NAVERR"
    else
        hm_row PASS "Aspect ratio row choosable and reached (focus on it)" "panel values=$(hm_field "$HM_SHOWN" values)"
        mark_log
        hm_key KEYCODE_DPAD_CENTER
        hm_sleep 1
        hm_dump aspect-list
        r=$(hm_ui focus aspect-list "$(hm_aspect_name "$tv0")")
        hm_cap aspect-list
        if [ "${r%%$'\t'*}" = YES ]; then
            hm_row PASS "OK opens the Aspect ratio list, focus on the value read" "${r#*$'\t'}"
            i1=$(hm_aspect_index "$tv0")
            if [ "$i1" -lt 5 ]; then k=DOWN; i2=$((i1 + 1)); else k=UP; i2=$((i1 - 1)); fi
            v2=$(hm_aspect_at $i2)
            hm_key KEYCODE_DPAD_$k
            hm_sleep 0.5
            hm_dump aspect-moved
            r=$(hm_ui focus aspect-moved "$(hm_aspect_name "$v2")")
            if [ "${r%%$'\t'*}" != YES ]; then
                hm_row FAIL "one $k in the list reaches $(hm_aspect_name "$v2")" "${r#*$'\t'}; nothing chosen"
            else
                line 55 "OK on $(hm_aspect_name "$v2") ($tv0 -> $v2)"
                mark_log
                hm_key KEYCODE_DPAD_CENTER
                hm_wait 'Prism: hdmi menu aspect choice' 8 55 "Waiting for the aspect write"
                hm_sleep 1
                lt=$(hm_new | grep -n "Prism: write tv $HM_ASPECT_KEY=$v2 result=" | tail -1)
                lg=$(hm_new | grep -n "Prism: write global picture_format=$v2 result=" | tail -1)
                nt=${lt%%:*}; ng=${lg%%:*}
                ng2=$(sh_ settings get global picture_format | tr -d ' ')
                if [[ "$lt" == *result=ok* ]] && [[ "$lg" == *result=ok* ]] && [ -n "$nt" ] && [ -n "$ng" ] && [ "$nt" -lt "$ng" ] && [ "$ng2" = "$v2" ]; then
                    hm_row PASS "OK writes TvConfig then picture_format = $v2 (both result=ok, settings read back)" "$(echo "$lt" | sed 's/^.*Prism: //'); $(echo "$lg" | sed 's/^.*Prism: //'); settings $ng2"
                else
                    hm_row FAIL "OK writes TvConfig then picture_format = $v2 (both result=ok, settings read back)" "tv: '$(echo "$lt" | sed 's/^.*Prism: //')'; global: '$(echo "$lg" | sed 's/^.*Prism: //')'; settings picture_format '$ng2'"
                fi
                hm_row INFO "aspect choice line" "$(hm_last 'Prism: hdmi menu aspect choice')"
                hm_sleep 1
                hm_photo aspect-panel-$v2
                hm_cap aspect-chosen
                line 66 "ImageHook: undo (the list still open)"
                hm_hook panel-undo 66 --ez undo true
                r=$(hm_last 'Prism: image undo done')
                hm_aspect_now after-panel-undo
                [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ] \
                    && hm_row PASS "panel: undo puts the aspect back (TvConfig and picture_format read back)" "$r; TvConfig $HM_TV, picture_format $HM_G" \
                    || hm_row FAIL "panel: undo puts the aspect back (TvConfig and picture_format read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), picture_format '$HM_G' (was $g0)"
            fi
            mark_log
            hm_key KEYCODE_BACK
            if hm_wait 'Prism: hdmi menu shown' 6 74 "Back from the list"; then
                hm_row PASS "Back from the list shows the panel" "$(hm_last 'hdmi menu shown' | cut -c1-160)"
                hm_back_panel "aspect" 78
            else
                hm_row FAIL "Back from the list shows the panel" "no new 'hdmi menu shown' line, top '$(hm_top)'"
            fi
        else
            hm_row FAIL "OK opens the Aspect ratio list, focus on the value read" "${r#*$'\t'}"
        fi
    fi
    hm_to_livetv
    line 82 "The aspect ratio as found"
    if hm_aspect_restore; then
        hm_row PASS "aspect ratio equals the start (TvConfig and picture_format read back)" "$(tr '\n' ' ' < "$O/aspect-restored.txt")"
    else
        hm_row FAIL "aspect ratio equals the start (TvConfig and picture_format read back)" "NOT RESTORED: $(tr '\n' ' ' < "$O/aspect-restored.txt" 2>/dev/null)"
    fi
    if [ "$HM_ASPECT_KEY" != g_fusion_picture__pictrue_format ]; then
        # screen-mode run: the Global write also reached pictrue_format through HdmiBridge, unrecorded by Prism's undo
        hm_aspect_now fallback-pictrue
        pf=$(hm_field "$HM_STATUS" tv.pictrue_format)
        [ -n "$pf" ] && [ "$pf" = "$pf0" ] \
            && hm_row PASS "fallback run: TvConfig pictrue_format (HdmiBridge's target) as found" "pictrue_format $pf" \
            || hm_row FAIL "fallback run: TvConfig pictrue_format (HdmiBridge's target) as found" "pictrue_format '${pf:-unread}', was $pf0"
    fi
    hm_end
    stage3_hdmimenu_table aspect
    rc=$?
    return $rc
}

# hm_hdr_arm: right before each HDR write, until HDR reads back as found: the hot rule (hm_temps -> hm_hdr_hot: HDR
# back at once, exit 3), a valid reading at least every 12 s, the 3 C rise measured from the last reading before this
# write (RISE_FROM), and the hard limit of HM_HDR_CHANGED_S (150) seconds from now
hm_hdr_arm() {
    HM_HDR_WATCH=1; HM_HDR_DONE=0; NO_TEMP_S=12
    HM_HDR_FROM=$(wc -l < "$LOG" | tr -d ' '); RISE_FROM=$HM_HDR_FROM
    HM_HDR_UNTIL=$(( $(date +%s) + HM_HDR_CHANGED_S ))
}

stage3_hdmimenu_hdr() {
    local rc tv0 g0 v1 line_ r pid fans
    hm_begin hdr
    line 6 "Reading HDR (ImageHook, start 2)"
    g0=$(sh_ settings get global hdr_enabled | tr -d ' ')
    fans=$(sh_ 'for i in 1 2 3 4 5; do settings get global fan${i}_percent; done' | tr '\n' ' ')
    hm_temps
    # `am kill`, not force-stop (as hm_cold / the aspect stage): Prism's alarms and services (a sleep timer) stay
    sh_ am kill $PKG > /dev/null
    hm_sleep 1
    pid=$(sh_ pidof $PKG | tr -dc '0-9 ')
    [ -n "${pid// /}" ] && hm_row INFO "start read on a fresh Prism process" "Prism still running after am kill (pid $pid; a service keeps it): the start read goes to the running process"
    hm_hook start 8 --ei org.prism.projector.image.start 2 --ez status true
    tv0=$(hm_field "$HM_STATUS" tv.vid_hdr)
    if [ -z "$HM_STATUS" ] || [ -z "$tv0" ] || [ "$tv0" = null ]; then
        hm_row FAIL "start HDR read (TvConfig $HM_HDR_KEY, Settings hdr_enabled)" "no status line with tv.vid_hdr (status: '${HM_STATUS:-none}'); is the Task 10 Prism build installed? Nothing written"
        hm_end; stage3_hdmimenu_table hdr; return $?
    fi
    # only VAVA's switch values: the restore can then always write the start back through the allow-list
    case "$tv0" in 0|1) ;; *) tv0=bad ;; esac
    case "$g0" in null|0|1) ;; *) g0="bad:$g0" ;; esac
    if [ "$tv0" = bad ] || [ "${g0#bad:}" != "$g0" ]; then
        hm_row FAIL "start HDR is 0 or 1 and hdr_enabled unset, 0 or 1" "TvConfig $HM_HDR_KEY '$(hm_field "$HM_STATUS" tv.vid_hdr)', hdr_enabled '${g0#bad:}': nothing written (the restore could not put it back)"
        hm_end; stage3_hdmimenu_table hdr; return $?
    fi
    { echo "tv=$tv0"; echo "global=$g0"; } > "$O/hdr-saved.txt"
    hm_row PASS "start HDR read (TvConfig $HM_HDR_KEY, Settings hdr_enabled)" "TvConfig $tv0, hdr_enabled $g0"
    [ "$g0" = "$tv0" ] || [ "$g0" = null ] || hm_row INFO "start hdr_enabled differs from TvConfig HDR" "hdr_enabled $g0, TvConfig $tv0 (both are put back as found; HdmiBridge only fills an unset hdr_enabled at boot)"
    hm_row INFO "temperatures and fans before HDR" "$(hm_hdr_lasttemp); fan%: ${fans:-unread}"
    v1=$((1 - tv0))
    # --- the hook: one TvConfig write, the live temperature watch (camera photo meanwhile), the undo. The start photo
    # comes first: the readings checked fresh are within 15 s at the write
    hm_photo hdr-start
    if hm_hdr_fresh hook 12; then
        line 18 "ImageHook: TvConfig HDR $tv0 -> $v1"
        hm_hdr_arm
        hm_hook write-tv 18 --es tv $HM_HDR_KEY --ei value "$v1"
        line_=$(hm_write_line $HM_HDR_KEY "$v1")
        case "$line_" in
            *result=ok*) hm_row PASS "hook: TvConfig $HM_HDR_KEY=$v1 written and read back" "$line_" ;;
            *) hm_row FAIL "hook: TvConfig $HM_HDR_KEY=$v1 written and read back" "${line_:-no write line}" ;;
        esac
        hm_hdr_watch "$HM_HDR_WATCH_S" 20 hook "hdr-$v1"
        hm_row MANUAL "camera: the picture is brighter or darker in hdr-$v1.jpg than in hdr-start.jpg" "$O/hdr-start.jpg, $O/hdr-$v1.jpg ($(cat "$O/photo-hdr-$v1.txt" 2>/dev/null | tail -1 | cut -c1-80)); with no HDR source the picture may not change"
        line 40 "ImageHook: undo"
        hm_hook undo 40 --ez undo true
        r=$(hm_last 'Prism: image undo done')
        hm_hdr_now after-undo
        if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ]; then
            hm_row PASS "hook: undo puts HDR back (TvConfig and hdr_enabled read back)" "$r; TvConfig $HM_TV, hdr_enabled $HM_G"
            HM_HDR_WATCH=0; NO_TEMP_S=25
        else
            hm_row FAIL "hook: undo puts HDR back (TvConfig and hdr_enabled read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), hdr_enabled '$HM_G' (was $g0)"
            # at once, not only at the end: HDR changed means more heat; never go on with HDR left changed
            hm_hdr_restore || abort_stage3 "HDR could not be put back after the hook's undo"
        fi
    fi
    hm_to_livetv || hm_row FAIL "Back from the hook's panel gives LiveTV" "top '$(hm_top)'"
    # --- the panel: MENU, HDR, OK (changed), the watch, OK (back), the undo with the panel still open
    line 46 "MENU: the panel, HDR"
    if ! hm_open hdr 46 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
    elif ! hm_goto hdmimenu_hdr hdr; then
        hm_row FAIL "HDR row choosable and reached" "$HM_NAVERR"
    else
        hm_row PASS "HDR row choosable and reached (focus on it)" "panel values=$(hm_field "$HM_SHOWN" values)"
        hm_cap hdr-panel                     # the last screencap: none while HDR is changed
        if hm_hdr_fresh panel 50; then
            line 55 "OK on HDR ($tv0 -> $v1)"
            mark_log
            hm_hdr_arm
            hm_key KEYCODE_DPAD_CENTER
            hm_wait "Prism: write global hdr_enabled=$v1 result=\|Prism: hdmi menu: .* not stored" 8 55 "Waiting for the HDR write"
            hm_sleep 1
            local first=1
            hm_hdr_writes "$v1" "OK writes TvConfig then hdr_enabled = $v1 (both result=ok, settings read back)" && first=0
            hm_hdr_watch "$HM_HDR_PANEL_WATCH_S" 58 panel "hdr-panel-$v1"
            # no screen dump while HDR is changed: the focus was on HDR (hm_goto), the first OK's write lines show it
            # toggled the HDR switch, and a switch keeps the focus; no key was sent since
            if [ "$first" = 0 ]; then
                line 74 "OK on HDR again ($v1 -> $tv0)"
                mark_log
                hm_key KEYCODE_DPAD_CENTER
                hm_wait "Prism: write global hdr_enabled=$tv0 result=\|Prism: hdmi menu: .* not stored" 8 74 "Waiting for the HDR write back"
                hm_sleep 1
                hm_hdr_writes "$tv0" "second OK puts the switch back: TvConfig then hdr_enabled = $tv0"
            else
                hm_row FAIL "second OK puts the switch back: TvConfig then hdr_enabled = $tv0" "the first OK did not write HDR as expected: not pressed, the undo puts it back"
            fi
            line 80 "ImageHook: undo (the panel still open)"
            hm_hook panel-undo 80 --ez undo true
            r=$(hm_last 'Prism: image undo done')
            hm_hdr_now after-panel-undo
            if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ]; then
                hm_row PASS "panel: undo puts HDR back (TvConfig and hdr_enabled read back)" "$r; TvConfig $HM_TV, hdr_enabled $HM_G"
                HM_HDR_WATCH=0; NO_TEMP_S=25
            else
                hm_row FAIL "panel: undo puts HDR back (TvConfig and hdr_enabled read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), hdr_enabled '$HM_G' (was $g0)"
                hm_hdr_restore || abort_stage3 "HDR could not be put back after the panel's undo"
            fi
        fi
        hm_back_panel hdr 84
        [ "$(tail -1 "$O/backs.tsv" | cut -f2)" = 1 ] && hm_row PASS "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)" \
            || hm_row FAIL "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)"
    fi
    hm_to_livetv
    line 88 "HDR as found"
    if hm_hdr_restore; then
        hm_row PASS "HDR equals the start (TvConfig and hdr_enabled read back)" "$(tr '\n' ' ' < "$O/hdr-restored.txt")"
    else
        hm_row FAIL "HDR equals the start (TvConfig and hdr_enabled read back)" "NOT RESTORED: $(tr '\n' ' ' < "$O/hdr-restored.txt" 2>/dev/null)"
    fi
    fans=$(sh_ 'for i in 1 2 3 4 5; do settings get global fan${i}_percent; done' | tr '\n' ' ')
    hm_row INFO "temperatures and fans after HDR" "$(hm_hdr_lasttemp); fan%: ${fans:-unread}"
    hm_end
    stage3_hdmimenu_table hdr
    rc=$?
    return $rc
}

# ---- stage3 hdmimenu edid (plan Task 11) ----
hm_edid_saved() { sed -n "s/^$1=//p" "$O/edid-saved.txt" 2>/dev/null | head -1; }

# hm_edid_now TAG: TvConfig EDID from a status request (HM_TV, "" when unread), Settings tv_input_hdmi_edid_version (HM_G)
hm_edid_now() {
    hm_hook "$1" 90 --ez status true
    HM_TV=$(hm_field "$HM_STATUS" tv.hdmi_edid_version)
    HM_G=$(sh_ settings get global $HM_EDID_G | tr -d ' ')
}

# hm_edid_state TAG: the TvInputManager state of the playing HDMI input (HM_EDID_HW: HW7, HW6 or HW5) in `dumpsys
# tv_input` (0 connected, 1 standby, 2 disconnected); empty when unread. The dump is kept as tv_input-TAG.txt.
hm_edid_state() {
    sh_ dumpsys tv_input > "$O/tv_input-$1.txt"
    sed -n "s/^ *[^ ]*\/$HM_EDID_HW: info: .*; state: \([0-9]*\) *\$/\1/p" "$O/tv_input-$1.txt" | head -1
}

# hm_edid_format FROMLINE: the signal format (resolution and refresh) from the newest LiveTV log line matching
# HM_EDID_FMT_RE after log line FROMLINE (0: logcat-pre.txt, the log from before the stage, counts too); empty when none
hm_edid_format() {
    local from=${1:-0}
    { [ "$from" = 0 ] && cat "$O/logcat-pre.txt" 2>/dev/null; tail -n +$((from + 1)) "$LOG" 2>/dev/null; } \
        | grep -v -E ' Prism +: ' | grep -E -e "$HM_EDID_FMT_RE" | tail -1 \
        | HM_RE="$HM_EDID_FMT_RE" perl -ne 'print $1 if /(?:$ENV{HM_RE})\s*(.*?)\s*$/' | tr -d '\t' | cut -c1-80
}
# hm_edid_format_wait FROMLINE PCT TAG: HM_FMT = the format logged after FROMLINE (empty when none), waiting up to 5 s
# for LiveTV's line (the input's state read on each pass, kept as tv_input-TAG-fmt.txt). Called directly, never in
# $( ): the bar goes to the terminal, and a stop raised by hm_temps acts at once.
hm_edid_format_wait() {
    local i
    HM_FMT=
    for ((i = 0; i < 10; i++)); do
        HM_FMT=$(hm_edid_format "$1"); [ -n "$HM_FMT" ] && return 0
        line $2 "EDID $3: waiting for the signal format in the log ($(((i + 2) / 2))/5 s)"
        hm_sleep 0.5
        hm_temps
        hm_edid_state "$3-fmt" > /dev/null
    done
    return 1
}

# hm_edid_wait TAG PCT: after an EDID change, the re-handshake: the input's state is read about once a second
# (temperatures checked) until it reads 0 (connected) again, once it was seen away or after 3 s; at most HM_EDID_LOST_S
# seconds (by the clock; with the test knob HDMIMENU_CHECK_NAP, one second per read). 0 when back; HM_EDID_SECS = the
# seconds it took, HM_EDID_AWAY = 1 when another state was seen on the way.
hm_edid_wait() {
    local st t0 now el=0 i=0
    HM_EDID_SECS=; HM_EDID_AWAY=0
    t0=$(hm_ms)
    while :; do
        hm_sleep 1
        hm_temps
        st=$(hm_edid_state "$1")
        i=$((i + 1))
        if [ "$HM_NAP" = 1 ]; then now=$(hm_ms); el=$(( (now - t0 + 999) / 1000 )); else el=$i; fi
        [ -n "$st" ] && [ "$st" != 0 ] && HM_EDID_AWAY=1
        line $2 "EDID $1: waiting for the input to come back ($el/$HM_EDID_LOST_S s, state '${st:-unread}')"
        if [ "$st" = 0 ] && { [ "$HM_EDID_AWAY" = 1 ] || [ "$el" -ge 3 ]; }; then HM_EDID_SECS=$el; return 0; fi
        [ "$el" -ge "$HM_EDID_LOST_S" ] && return 1
    done
}

# hm_edid_hs_row NAME: the row of the last hm_edid_wait that came back: PASS within HM_EDID_HS_S (15) s, else FAIL (slow)
hm_edid_hs_row() {
    local how; [ "$HM_EDID_AWAY" = 1 ] && how="state away, then 0" || how="state stayed 0 (no drop seen)"
    [ "$HM_EDID_SECS" -le "$HM_EDID_HS_S" ] \
        && hm_row PASS "$1: the input comes back within $HM_EDID_HS_S s (dumpsys tv_input state 0)" "$HM_EDID_SECS s, $how" \
        || hm_row FAIL "$1: the input comes back within $HM_EDID_HS_S s (dumpsys tv_input state 0)" "slow: $HM_EDID_SECS s ($how; the lost limit is $HM_EDID_LOST_S s)"
}

# hm_edid_retune: LiveTV re-tuned to the input found, as `stage3 inputs switch` does (Prism's bar, showSourceId)
hm_edid_retune() {
    hm_to_livetv
    echo "InputsActivity showSourceId $HM_PICK" >> "$O/edid-retune.txt"
    sh_ am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK > /dev/null
    hm_wait_top "$HM_LIVETV_RE" 8
}

# hm_edid_restore [retune]: once the stage saved the start (edid-saved.txt): the session's undo, TvConfig written back
# when it still differs (0 or 1: the stage writes nothing otherwise), the Global put / deleted back (then TvConfig read
# again: HdmiBridge mirrors it), general_last_channel as found, the re-handshake (state 0 within 30 s; when it does
# not come back, or with "retune", LiveTV re-tuned and waited for again). All read back; loud NOT RESTORED with the commands.
hm_edid_restore() {
    local tv0 g0 bad= st retuned=0 m fmt0 why
    [ "$HM_EDID_DONE" = 1 ] && return 0
    [ -s "$O/edid-saved.txt" ] || return 0
    tv0=$(hm_edid_saved tv); g0=$(hm_edid_saved global); fmt0=$(hm_edid_saved format)
    # the state first: no undo when both read as found (an undo of an earlier restore's own write would flip it again)
    hm_edid_now edid-restore-read0
    if [ "$HM_TV" != "$tv0" ] || [ "$HM_G" != "$g0" ]; then
        m=$(wc -l < "$LOG" | tr -d ' ')
        hm_hook edid-restore-undo 90 --ez undo true
        hm_edid_now edid-restore-read
        [ "$HM_TV" != "$tv0" ] || HM_EDID_CHG_MARK=$m          # the EDID changed back here (or does with the next write)
    fi
    if [ "$HM_TV" != "$tv0" ]; then
        HM_EDID_CHG_MARK=$(wc -l < "$LOG" | tr -d ' ')
        hm_hook edid-restore-tv 90 --es tv $HM_EDID_KEY --ei value "$tv0"
        hm_edid_now edid-restore-read2
    fi
    if [ "$HM_G" != "$g0" ]; then
        if [ "$g0" = null ]; then sh_ settings delete global $HM_EDID_G > /dev/null
        else sh_ settings put global $HM_EDID_G "$g0" > /dev/null; fi
        hm_sleep 1                  # compat HdmiBridge mirrors the Global into TvConfig: TvConfig is read after it
        hm_edid_now edid-restore-read3
    fi
    hm_restore_lc
    # once any EDID write took effect, the input state 0 alone does not prove a picture: LiveTV is re-tuned once,
    # unless LiveTV logged edid-before's format after the last EDID change
    if [ "$1" = retune ]; then why="the input was lost"
    elif [ "$HM_EDID_WROTE" = 1 ]; then
        hm_edid_format_wait "${HM_EDID_CHG_MARK:-0}" 93 restore
        if [ -n "$fmt0" ] && [ "$HM_FMT" = "$fmt0" ]; then
            echo "format after the last EDID change: $HM_FMT (edid-before): no re-tune" >> "$O/edid-retune.txt"
        else why="format after the last EDID change '${HM_FMT:-none}', edid-before '${fmt0:-none}'"; fi
    fi
    if [ -n "$why" ]; then
        echo "re-tune: $why" >> "$O/edid-retune.txt"
        hm_edid_retune; retuned=1
        hm_restore_lc
    fi
    if ! hm_edid_wait restore 95 && [ "$retuned" = 0 ]; then
        hm_edid_retune; retuned=1
        hm_restore_lc
        hm_edid_wait restore-retuned 95
    fi
    st=$(hm_edid_state edid-restored)
    { echo "tv=$HM_TV"; echo "global=$HM_G"; echo "state=$st"; echo "retuned=$retuned"; } > "$O/edid-restored.txt"
    [ "$HM_TV" = "$tv0" ] || bad="$bad TvConfig $HM_EDID_KEY='$HM_TV' (was $tv0)"
    [ "$HM_G" = "$g0" ] || bad="$bad $HM_EDID_G='$HM_G' (was $g0)"
    [ "$st" = 0 ] || bad="$bad the input $HM_EDID_HW is not connected (state '${st:-unread}')"
    if [ -z "$bad" ]; then HM_EDID_DONE=1; return 0; fi
    echo; echo "!!! NOT RESTORED: the EDID / input differs from the start:$bad"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv $HM_EDID_KEY --ei value $tv0"
    [ "$g0" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global $HM_EDID_G" \
        || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global $HM_EDID_G $g0"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK   (re-tunes LiveTV)"
    return 1
}

# hm_edid_lost WHAT: the input did not come back after an EDID change: the EDID back at once (undo, TvConfig and the
# Global as found, read back), general_last_channel as found, LiveTV re-tuned; loud, then stop (exit 1; the EXIT trap
# does the rest of the end restore)
hm_edid_lost() {
    HM_RESTORING=1; HM_DEADLINE=$(( $(date +%s) + HM_RESTORE_MAX_S )); rm -f "$O/adb-stuck"
    trap '' INT TERM HUP
    echo; echo "!!! EDID: $1: the input did not come back within $HM_EDID_LOST_S s. The EDID goes back to its saved value now, general_last_channel as found, LiveTV re-tuned"
    hm_row FAIL "the input comes back within $HM_EDID_LOST_S s after every EDID change" "$1: EDID put back at once, general_last_channel as found, LiveTV re-tuned, stage stopped"
    if hm_edid_restore retune; then
        echo "!!! EDID: back to its saved value (TvConfig $(hm_edid_saved tv), $HM_EDID_G $(hm_edid_saved global), read back), input $HM_EDID_HW connected again"
    else
        echo "!!! EDID: the put-back did not verify: run the commands above"
    fi
    echo "FAIL  $1: the input did not come back within $HM_EDID_LOST_S s"
    echo "STAGE3 HDMIMENU EDID FAIL (input lost after an EDID change: EDID put back, LiveTV re-tuned; logs in $O)"
    exit 1
}

# hm_edid_writes V ROWNAME: one EDID write through the panel: `write tv KEY=V result=ok` before `write global
# tv_input_hdmi_edid_version=V result=ok` (after the mark), and settings reads V back; 0 when all of it holds
hm_edid_writes() {
    local lt lg nt ng g2
    lt=$(hm_new | grep -n "Prism: write tv $HM_EDID_KEY=$1 result=" | tail -1)
    lg=$(hm_new | grep -n "Prism: write global $HM_EDID_G=$1 result=" | tail -1)
    nt=${lt%%:*}; ng=${lg%%:*}
    g2=$(sh_ settings get global $HM_EDID_G | tr -d ' ')
    if [[ "$lt" == *result=ok* ]] && [[ "$lg" == *result=ok* ]] && [ -n "$nt" ] && [ -n "$ng" ] && [ "$nt" -lt "$ng" ] && [ "$g2" = "$1" ]; then
        hm_row PASS "$2" "$(echo "$lt" | sed 's/^.*Prism: //'); $(echo "$lg" | sed 's/^.*Prism: //'); settings $g2"
        return 0
    fi
    hm_row FAIL "$2" "tv: '$(echo "$lt" | sed 's/^.*Prism: //')'; global: '$(echo "$lg" | sed 's/^.*Prism: //')'; settings $HM_EDID_G '$g2'; $(hm_last 'Prism: hdmi menu: .* not stored')"
    return 1
}
# hm_edid_changed V: 0 when the last `write tv KEY=V` line after the mark is result=ok (the EDID really changed). A
# line with "failed: read back" may have changed it too: HM_EDID_WROTE=1 then (the end restore re-tunes), still 1.
hm_edid_changed() {
    local l; l=$(hm_write_line $HM_EDID_KEY "$1")
    [[ "$l" == *"failed: read back"* ]] && HM_EDID_WROTE=1
    [[ "$l" == *result=ok* ]]
}

# hm_edid_after_undo TAG FROMLINE PCT: after a write or undo that put the EDID back to the start value: the handshake (lost -> hm_edid_lost),
# then the signal format must equal edid-before (loud when not)
hm_edid_after_undo() {
    local fmt fmt0
    hm_edid_wait "$1" $3 || hm_edid_lost "$1: back to the start value"
    hm_edid_hs_row "$1: back to the start value"
    fmt0=$(hm_edid_saved format)
    hm_edid_format_wait "$2" $3 "$1"; fmt=$HM_FMT
    echo "format=$fmt" > "$O/edid-$1.txt"
    if [ -z "$fmt0" ]; then
        hm_photo "edid-$1"
        hm_row MANUAL "$1: the signal format back at the start value equals edid-before" "edid-before has no format line in LiveTV's log (HDMIMENU_EDID_FORMAT_RE); now '${fmt:-none}'. Compare $O/edid-start.jpg and $O/edid-$1.jpg, and tv_input-edid-before.txt with tv_input-$1.txt"
    elif [ "$fmt" = "$fmt0" ]; then
        hm_row PASS "$1: the signal format back at the start value equals edid-before" "$fmt"
    else
        echo; echo "!!! EDID: $1: the signal format back at the start value ('${fmt:-not logged}') is not edid-before ('$fmt0')"
        hm_row FAIL "$1: the signal format back at the start value equals edid-before" "now '${fmt:-not logged after the handshake}', edid-before '$fmt0' (LOUD: see the !!! line)"
    fi
}

stage3_hdmimenu_edid() {
    local rc tv0 g0 v1 line_ r pid st0 fmt0 fmt m first chg cur
    if [ "${HDMIMENU_EDID_4K_SOURCE:-0}" != 1 ]; then
        echo "SKIP    HDMI 2.0 (EDID) write    no 4K source declared: set HDMIMENU_EDID_4K_SOURCE=1 only while an HDMI source that can send 4K plays on the input in LiveTV (unattended run: nobody is asked). Nothing touched, no adb call."
        echo; echo "STAGE3 HDMIMENU EDID SKIP (no 4K source declared; nothing written)"
        return 0
    fi
    hm_begin edid
    if [ "$HM_SRC" = 2 ]; then
        line 10 "AV: the panel, read only"
        if hm_open av 10 ok; then
            r=$(hm_field "$HM_SHOWN" rows)
            case ",$r," in
                *,HDMI20,*) hm_row FAIL "AV: the HDMI 2.0 row is hidden" "rows=$r" ;;
                *) hm_row PASS "AV: the HDMI 2.0 row is hidden" "rows=$r" ;;
            esac
            hm_back_panel av 20
        else
            hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
        fi
        hm_row SKIP "HDMI 2.0 (EDID) write" "AV input (2): no EDID there; nothing written"
        hm_end; stage3_hdmimenu_table edid; return $?
    fi
    case "$HM_SRC" in
        7|6|5) HM_EDID_HW=HW$HM_SRC ;;
        *) hm_row SKIP "HDMI 2.0 (EDID) write" "general_last_channel '$HM_LC0' is not an HDMI input: nothing written"
           hm_end; stage3_hdmimenu_table edid; return $? ;;
    esac
    # --- read only first: the Global, TvConfig (status), dumpsys tv_input, the signal format
    line 6 "Reading the EDID version and the signal (read only)"
    g0=$(sh_ settings get global $HM_EDID_G | tr -d ' ')
    hm_temps
    # `am kill`, not force-stop (as the other stages): Prism's alarms and services (a sleep timer) stay
    sh_ am kill $PKG > /dev/null
    hm_sleep 1
    pid=$(sh_ pidof $PKG | tr -dc '0-9 ')
    [ -n "${pid// /}" ] && hm_row INFO "start read on a fresh Prism process" "Prism still running after am kill (pid $pid; a service keeps it): the start read goes to the running process"
    hm_hook start 8 --ei org.prism.projector.image.start 2 --ez status true
    tv0=$(hm_field "$HM_STATUS" tv.hdmi_edid_version)
    st0=$(hm_edid_state edid-before)
    fmt0=$(hm_edid_format 0)
    { echo "tv=$tv0"; echo "global=$g0"; echo "input=$HM_EDID_HW"; echo "state=$st0"; echo "format=$fmt0"; } > "$O/edid-before.txt"
    if [ -z "$HM_STATUS" ] || [ -z "$tv0" ] || [ "$tv0" = null ]; then
        hm_row FAIL "start EDID read (TvConfig $HM_EDID_KEY, Settings $HM_EDID_G)" "no status line with tv.hdmi_edid_version (status: '${HM_STATUS:-none}'); is the Task 11 Prism build installed? Nothing written"
        hm_end; stage3_hdmimenu_table edid; return $?
    fi
    if [ "$st0" != 0 ]; then
        hm_row SKIP "HDMI 2.0 (EDID) write" "no 4K source on the playing input: $HM_EDID_HW state '${st0:-not in dumpsys tv_input}' (0 = connected; see tv_input-edid-before.txt). Nothing written"
        hm_end; stage3_hdmimenu_table edid; return $?
    fi
    # only VAVA's switch values (2 = MediaTek's auto is not one): the restore can always write the start back
    case "$tv0" in 0|1) ;; *)
        hm_row FAIL "start EDID is 0 or 1 (1.4 / 2.0)" "TvConfig $HM_EDID_KEY '$tv0', $HM_EDID_G '$g0': nothing written (2 is auto, not VAVA's switch; the restore could not put it back through the allow-list)"
        hm_end; stage3_hdmimenu_table edid; return $? ;;
    esac
    # compat HdmiBridge copies ANY integer tv_input_hdmi_edid_version into TvConfig: with the Global unset or equal to
    # TvConfig, putting the Global back (Prism's undo, the restore) cannot leave another value there
    if [ "$g0" != null ] && [ "$g0" != "$tv0" ]; then
        hm_row FAIL "start $HM_EDID_G is unset or equals TvConfig $HM_EDID_KEY" "$HM_EDID_G '$g0', TvConfig '$tv0': HdmiBridge copies the Global into TvConfig, so an undo or restore of '$g0' could change the EDID. Nothing written"
        hm_end; stage3_hdmimenu_table edid; return $?
    fi
    { echo "tv=$tv0"; echo "global=$g0"; echo "input=$HM_EDID_HW"; echo "format=$fmt0"; } > "$O/edid-saved.txt"
    hm_row PASS "start EDID read (TvConfig $HM_EDID_KEY, Settings $HM_EDID_G)" "TvConfig $tv0 ($([ "$tv0" = 1 ] && echo 2.0 || echo 1.4)), $HM_EDID_G $g0, $HM_EDID_HW state 0"
    hm_row INFO "edid-before: the signal format" "${fmt0:-no LiveTV line matching HDMIMENU_EDID_FORMAT_RE (format checks become MANUAL: compare the photos)}"
    v1=$((1 - tv0))
    # --- the hook: one TvConfig write, the re-handshake, edid-after, the undo, the handshake, the format as before
    hm_photo edid-start
    line 16 "ImageHook: TvConfig EDID $tv0 -> $v1"
    m=$(wc -l < "$LOG" | tr -d ' ')
    HM_EDID_DONE=0
    hm_hook write-tv 16 --es tv $HM_EDID_KEY --ei value "$v1"
    line_=$(hm_write_line $HM_EDID_KEY "$v1")
    chg=0
    case "$line_" in
        *result=ok*) chg=1; HM_EDID_WROTE=1; HM_EDID_CHG_MARK=$m
            hm_row PASS "hook: TvConfig $HM_EDID_KEY=$v1 written and read back" "$line_" ;;
        *"failed: read back"*) HM_EDID_WROTE=1; HM_EDID_CHG_MARK=$m     # it may have changed: the restore re-tunes
            hm_row FAIL "hook: TvConfig $HM_EDID_KEY=$v1 written and read back" "$line_" ;;
        *) hm_row FAIL "hook: TvConfig $HM_EDID_KEY=$v1 written and read back" "${line_:-no write line}" ;;
    esac
    if [ $chg = 1 ]; then
        hm_edid_wait hook 20 || hm_edid_lost "hook write $tv0 -> $v1"
        hm_edid_hs_row "hook: after the write $tv0 -> $v1"
        hm_edid_format_wait "$m" 24 hook; fmt=$HM_FMT
        { echo "tv=$v1"; echo "input=$HM_EDID_HW"; echo "state=0"; echo "format=$fmt"; } > "$O/edid-after.txt"
        cp "$O/tv_input-hook.txt" "$O/tv_input-edid-after.txt" 2>/dev/null
        hm_row INFO "edid-after: the signal format with EDID $v1" "${fmt:-not logged}"
        hm_photo edid-$v1
        hm_row MANUAL "camera: the picture after the EDID change (edid-$v1.jpg) against edid-start.jpg" "$O/edid-start.jpg, $O/edid-$v1.jpg ($(cat "$O/photo-edid-$v1.txt" 2>/dev/null | tail -1 | cut -c1-80)); a 4K source may change resolution or refresh"
    fi
    line 32 "ImageHook: undo"
    m=$(wc -l < "$LOG" | tr -d ' ')
    hm_hook undo 32 --ez undo true
    r=$(hm_last 'Prism: image undo done')
    hm_edid_now after-undo
    if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ]; then
        hm_row PASS "hook: undo puts the EDID back (TvConfig and $HM_EDID_G read back)" "$r; TvConfig $HM_TV, $HM_EDID_G $HM_G"
        [ $chg = 1 ] && { HM_EDID_CHG_MARK=$m; hm_edid_after_undo hook-undo "$m" 36; }
        HM_EDID_DONE=1
    else
        hm_row FAIL "hook: undo puts the EDID back (TvConfig and $HM_EDID_G read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), $HM_EDID_G '$HM_G' (was $g0)"
        # at once, never go on with the input on a changed EDID
        hm_edid_restore || abort_stage3 "the EDID could not be put back after the hook's undo"
    fi
    hm_to_livetv || hm_row FAIL "Back from the hook's panel gives LiveTV" "top '$(hm_top)'"
    # --- the panel once: MENU, HDMI 2.0, OK (changed), the handshake, OK (back), the handshake, the undo
    line 46 "MENU: the panel, HDMI 2.0"
    if ! hm_open edid 46 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
    elif ! hm_goto hdmimenu_hdmi20 edid; then
        hm_row FAIL "HDMI 2.0 row choosable and reached" "$HM_NAVERR"
    else
        hm_row PASS "HDMI 2.0 row choosable and reached (focus on it)" "panel values=$(hm_field "$HM_SHOWN" values)"
        hm_cap edid-panel
        line 52 "OK on HDMI 2.0 ($tv0 -> $v1)"
        mark_log
        HM_EDID_DONE=0
        hm_key KEYCODE_DPAD_CENTER
        hm_wait "Prism: write global $HM_EDID_G=$v1 result=\|Prism: hdmi menu: .* not stored" 8 52 "Waiting for the EDID write"
        hm_sleep 1
        first=1; cur=$tv0
        hm_edid_writes "$v1" "OK writes TvConfig then $HM_EDID_G = $v1 (both result=ok, settings read back)" && first=0
        if hm_edid_changed "$v1"; then
            cur=$v1; HM_EDID_WROTE=1; HM_EDID_CHG_MARK=$MARK
            hm_edid_wait panel 56 || hm_edid_lost "panel OK $tv0 -> $v1"
            hm_edid_hs_row "panel: after OK $tv0 -> $v1"
        fi
        if [ "$first" = 0 ]; then
            if hm_wait_top "$HM_IMAGE_RE" 2; then
                hm_row PASS "panel still on top after the re-handshake" "top $HM_TOP"
                hm_dump edid-again
                r=$(hm_ui focus edid-again hdmimenu_hdmi20)
                if [ "${r%%$'\t'*}" = YES ]; then
                    line 66 "OK on HDMI 2.0 again ($v1 -> $tv0)"
                    mark_log
                    hm_key KEYCODE_DPAD_CENTER
                    hm_wait "Prism: write global $HM_EDID_G=$tv0 result=\|Prism: hdmi menu: .* not stored" 8 66 "Waiting for the EDID write back"
                    hm_sleep 1
                    m=$(wc -l < "$LOG" | tr -d ' ')
                    hm_edid_writes "$tv0" "second OK puts the switch back: TvConfig then $HM_EDID_G = $tv0"
                    if hm_edid_changed "$tv0"; then cur=$tv0; HM_EDID_CHG_MARK=$MARK; hm_edid_after_undo panel-back "$MARK" 70; fi
                else
                    hm_row FAIL "second OK puts the switch back: TvConfig then $HM_EDID_G = $tv0" "the focus left HDMI 2.0 (${r#*$'\t'}): not pressed, the undo puts it back"
                fi
            else
                hm_row FAIL "panel still on top after the re-handshake" "top '${HM_TOP:-unreadable}': the session is gone, the restore puts the EDID back"
            fi
        else
            hm_row FAIL "second OK puts the switch back: TvConfig then $HM_EDID_G = $tv0" "the first OK did not write the EDID as expected: not pressed, the undo puts it back"
        fi
        line 78 "ImageHook: undo (the panel still open)"
        m=$(wc -l < "$LOG" | tr -d ' ')
        hm_hook panel-undo 78 --ez undo true
        r=$(hm_last 'Prism: image undo done')
        hm_edid_now after-panel-undo
        if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_G" = "$g0" ]; then
            hm_row PASS "panel: undo puts the EDID back (TvConfig and $HM_EDID_G read back)" "$r; TvConfig $HM_TV, $HM_EDID_G $HM_G"
            # the undo changed the EDID only when the panel left it on the other value (else no re-handshake)
            [ "$cur" != "$tv0" ] && { HM_EDID_CHG_MARK=$m; hm_edid_after_undo panel-undo "$m" 80; }
            HM_EDID_DONE=1
        else
            hm_row FAIL "panel: undo puts the EDID back (TvConfig and $HM_EDID_G read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), $HM_EDID_G '$HM_G' (was $g0)"
            hm_edid_restore || abort_stage3 "the EDID could not be put back after the panel's undo"
        fi
        if [[ "$(hm_top)" =~ $HM_IMAGE_RE ]]; then
            hm_back_panel edid 84
            [ "$(tail -1 "$O/backs.tsv" | cut -f2)" = 1 ] && hm_row PASS "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)" \
                || hm_row FAIL "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)"
        fi
    fi
    hm_to_livetv
    line 88 "The EDID version as found"
    HM_EDID_DONE=0                  # checked once more, read back, with the handshake
    if hm_edid_restore; then
        hm_row PASS "EDID equals the start, the input connected (TvConfig, $HM_EDID_G, dumpsys tv_input read back)" "$(tr '\n' ' ' < "$O/edid-restored.txt")"
    else
        hm_row FAIL "EDID equals the start, the input connected (TvConfig, $HM_EDID_G, dumpsys tv_input read back)" "NOT RESTORED: $(tr '\n' ' ' < "$O/edid-restored.txt" 2>/dev/null)"
    fi
    hm_end
    stage3_hdmimenu_table edid
    rc=$?
    return $rc
}

# ---- stage3 hdmimenu 3d (plan Task 12) ----
hm_3d_saved() { sed -n "s/^$1=//p" "$O/3d-saved.txt" 2>/dev/null | head -1; }
# hm_3d_index V: the index of V in HM_3D_VALUES, or -1
hm_3d_index() { local i=0 v; for v in $HM_3D_VALUES; do [ "$v" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo -1; }

# hm_3d_now TAG: from a status request: TvConfig 3D (HM_TV), 3D Sync (HM_LR), the picture mode (HM_PM), "" when unread;
# Settings tv_picture_advance_video_3d_mode (HM_G)
hm_3d_now() {
    hm_hook "$1" 90 --ez status true
    HM_TV=$(hm_field "$HM_STATUS" tv.vid_3d_mode)
    HM_LR=$(hm_field "$HM_STATUS" tv.vid_3d_lr_switch)
    HM_PM=$(hm_field "$HM_STATUS" tv.picture_mode)
    HM_G=$(sh_ settings get global $HM_3D_G | tr -d ' ')
}

# hm_3d_arm: right before each write of 3D away from Off (not before the 3D Sync writes, which come while 3D is on:
# the hard limit and the rise base stay from the 3D write): HDR's hot rule with 3D's texts and hard limit (hm_temps ->
# hm_3d_hot: 3D back at once, exit 3), a valid reading at least every 12 s, the 3 C rise from the last reading before
# this write. The rule ends only when 3D, 3D Sync and the Global read back as found. Marks 3D written BEFORE the write
# (HM_3D_WROTE=1): a heat stop or an abort between the write and reading its line still gets the re-tune and the
# picture check after 3D is back Off.
hm_3d_arm() {
    HM_HOT_WHAT=3D; HM_HOT_FN=hm_3d_hot; HM_HOT_KEEP=$HM_3D_G; HM_HDR_CHANGED_S=$HM_3D_CHANGED_S
    HM_3D_DONE=0; HM_3D_INPUT_OK=0; HM_3D_WROTE=1
    HM_HDR_WATCH=1; NO_TEMP_S=12
    HM_HDR_FROM=$(wc -l < "$LOG" | tr -d ' '); RISE_FROM=$HM_HDR_FROM
    HM_HDR_UNTIL=$(( $(date +%s) + HM_HDR_CHANGED_S ))
}
# hm_3d_wrote LINE: a write line that may have changed the hardware (result=ok, or "failed: read back": the value may
# be there) marks 3D written (the end checks the input and the picture mode)
hm_3d_wrote() { [[ "$1" == *result=ok* ]] || [[ "$1" == *"failed: read back"* ]] && { HM_3D_WROTE=1; HM_3D_INPUT_OK=0; }; return 0; }

# hm_bgshot cap|dump NAME PCT: a screencap (NAME.png) or a screen dump (ui-NAME.xml). While 3D is changed it runs in
# the background (at most 35 s by the clock) and the temperatures are checked every half second meanwhile: a hot
# reading puts 3D back at once and ends the capture (hm_photo_stop). Other adb calls while 3D is changed (hook
# requests, keys, settings reads) run in the foreground, each at most 30 s, with a check before and after, as in
# the HDR stage (a late reading is still caught by hm_hdr_over over the whole log, a stuck call by adb-stuck).
hm_bgshot() {
    local end
    if [ "$HM_HDR_WATCH" != 1 ]; then
        case "$1" in cap) hm_cap "$2" ;; dump) hm_dump "$2" ;; esac
        return 0
    fi
    case "$1" in cap) hm_cap "$2" & ;; dump) hm_dump "$2" & ;; esac
    HM_CAP_PID=$!
    end=$(( $(date +%s) + 35 ))
    while kill -0 "$HM_CAP_PID" 2>/dev/null && [ "$(date +%s)" -lt "$end" ]; do
        line $3 "$HM_HOT_WHAT changed: $1 $2 in the background, now $(hm_hdr_lasttemp)"
        hm_sleep 0.5
        hm_temps
    done
    hm_temps
    [ -n "$HM_CAP_PID" ] && { kill $(hm_tree "$HM_CAP_PID") 2>/dev/null; wait "$HM_CAP_PID" 2>/dev/null; }
    HM_CAP_PID=
}

# hm_3d_hot REASON: 3D back to its saved value at once (hm_3d_restore hot: the undo first, no read before it, then
# TvConfig 3D, 3D Sync, the Global, read back, the re-tune and input check), camera photo 3d-end, then stop with exit 3;
# the EXIT trap does the rest of the end restore
hm_3d_hot() {
    HM_HDR_WATCH=0
    HM_RESTORING=1; HM_DEADLINE=$(( $(date +%s) + HM_RESTORE_MAX_S )); rm -f "$O/adb-stuck"
    trap '' INT TERM HUP
    echo; echo "!!! HOT: $1 while 3D was changed: 3D goes back to its saved value now"
    hm_photo_stop
    hm_row FAIL "while 3D is changed: valid readings every 12 s, none at the limits (cw $ABS_CW, others $ABS_OTHER), rise <= $MAX_RISE C, no fan warning, at most $HM_3D_CHANGED_S s" "$1: 3D put back at once, stage stopped (exit 3)"
    hm_3d_restore hot && echo "3D is back to its saved value (TvConfig $(hm_3d_saved tv), 3D Sync $(hm_3d_saved lr), $HM_3D_G $(hm_3d_saved global), read back)"
    hm_3d_end_photo
    echo "FAIL  $1"
    echo "STAGE3 HDMIMENU 3D FAIL (hot: 3D put back at once; logs in $O)"
    exit 3
}

# hm_3d_retune: LiveTV re-tuned to the input found (Prism's bar, showSourceId), as the EDID stage
hm_3d_retune() {
    hm_to_livetv
    echo "InputsActivity showSourceId $HM_PICK" >> "$O/3d-retune.txt"
    sh_ am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK > /dev/null
    hm_wait_top "$HM_LIVETV_RE" 8
}

# hm_3d_end_photo: camera photo 3d-end after 3D is back Off, MANUAL against 3d-start (state 0 is not a picture)
hm_3d_end_photo() {
    hm_photo 3d-end
    hm_row MANUAL "camera: the picture is whole again in 3d-end.jpg, as in 3d-start.jpg (not split, not black)" "$O/3d-start.jpg, $O/3d-end.jpg ($(cat "$O/photo-3d-end.txt" 2>/dev/null | tail -1 | cut -c1-80))"
}

# hm_3d_input TAG PCT: after 3D reads back Off. A 3D change does not re-handshake the HDMI link, so the input's state 0
# does not prove a picture (Task 11's rule): once any 3D write took effect (HM_3D_WROTE=1, "failed: read back"
# included) LiveTV is re-tuned once (showSourceId) and general_last_channel put back; then the input must read state 0
# within HM_3D_BACK_S s and the picture mode must equal the start (else one more re-tune when none was done). Writes
# the row, ends on LiveTV; 0 when fine (HM_3D_INPUT_OK=1, HM_3D_WROTE=0), else HM_3D_INPUT_ERR.
hm_3d_input() {
    local st i pm pm0 how= retuned=0
    pm0=$(hm_3d_saved pm)
    if [ "$HM_3D_WROTE" = 1 ]; then
        echo "re-tune ($1): 3D was written (state 0 alone does not prove a picture)" >> "$O/3d-retune.txt"
        hm_3d_retune
        hm_restore_lc
        retuned=1; how=" (LiveTV re-tuned: 3D was written)"
    fi
    for ((i = 0; i < HM_3D_BACK_S; i++)); do
        st=$(hm_edid_state "3d-$1")
        [ "$st" = 0 ] && break
        line $2 "3D Off ($1): waiting for the input ($((i + 1))/$HM_3D_BACK_S s, state '${st:-unread}')"
        hm_sleep 1
        hm_temps
    done
    hm_3d_now "3d-$1-pm"; pm=$HM_PM
    if { [ "$st" != 0 ] || [ "$pm" != "$pm0" ]; } && [ $retuned = 0 ]; then
        echo "re-tune ($1): input $HM_EDID_HW state '${st:-unread}', picture mode '${pm:-unread}' (start $pm0)" >> "$O/3d-retune.txt"
        hm_3d_retune
        hm_restore_lc
        for ((i = 0; i < HM_3D_BACK_S; i++)); do
            st=$(hm_edid_state "3d-$1-retuned")
            [ "$st" = 0 ] && break
            line $2 "3D Off ($1): re-tuned, waiting for the input ($((i + 1))/$HM_3D_BACK_S s)"
            hm_sleep 1
            hm_temps
        done
        hm_3d_now "3d-$1-pm2"; pm=$HM_PM
        how=" (LiveTV re-tuned: $(tail -2 "$O/3d-retune.txt" | head -1 | sed 's/^re-tune ([^)]*): //'))"
    fi
    hm_to_livetv
    if [ "$st" = 0 ] && [ "$pm" = "$pm0" ]; then
        hm_row PASS "$1: after 3D Off the input is connected and the picture mode as found" "$HM_EDID_HW state 0, picture mode $pm$how"
        HM_3D_INPUT_OK=1; HM_3D_WROTE=0; return 0
    fi
    HM_3D_INPUT_ERR="input $HM_EDID_HW state '${st:-unread}', picture mode '${pm:-unread}' (start $pm0)"
    hm_row FAIL "$1: after 3D Off the input is connected and the picture mode as found" "$HM_3D_INPUT_ERR$how"
    return 1
}

# hm_3d_restore [hot]: once the stage saved the start (3d-saved.txt): read first (hot: no read, the session's undo at
# once); the undo only when something differs; then the direct writes of what still differs (allowed values: the stage
# writes nothing otherwise): 3D Sync BEFORE 3D goes Off (Sync is written only while 3D is on), except on the hot path,
# where 3D goes Off first (heat first; Sync then reaches the saved 0/1 with 3D Off, a value that has no effect); the
# Global put / deleted back; all read back; then (once 3D was written and not re-tuned since) the re-tune and the input /
# picture mode check (hm_3d_input). Loud NOT RESTORED with the commands.
hm_3d_restore() {
    local tv0 lr0 g0 bad=
    [ "$HM_3D_DONE" = 1 ] && return 0
    [ -s "$O/3d-saved.txt" ] || return 0
    tv0=$(hm_3d_saved tv); lr0=$(hm_3d_saved lr); g0=$(hm_3d_saved global)
    if [ "$1" = hot ]; then
        hm_hook 3d-restore-undo 90 --ez undo true
        hm_3d_now 3d-restore-read
    else
        hm_3d_now 3d-restore-read0
        if [ "$HM_TV" != "$tv0" ] || [ "$HM_LR" != "$lr0" ] || [ "$HM_G" != "$g0" ]; then
            HM_3D_WROTE=1; HM_3D_INPUT_OK=0          # 3D was changed: the re-tune and the picture check follow
            hm_hook 3d-restore-undo 90 --ez undo true
            hm_3d_now 3d-restore-read
        fi
    fi
    if [ "$HM_LR" != "$lr0" ] && [ "$1" != hot ] && [ "$HM_TV" != "$tv0" ]; then     # 3D still on: Sync first
        hm_hook 3d-restore-lr 90 --es tv $HM_3D_LR --ei value "$lr0"
        hm_3d_now 3d-restore-read1
    fi
    if [ "$HM_TV" != "$tv0" ]; then
        HM_3D_WROTE=1; HM_3D_INPUT_OK=0
        hm_hook 3d-restore-tv 90 --es tv $HM_3D_KEY --ei value "$tv0"
        hm_3d_now 3d-restore-read2
    fi
    if [ "$HM_LR" != "$lr0" ]; then
        hm_hook 3d-restore-lr2 90 --es tv $HM_3D_LR --ei value "$lr0"
        hm_3d_now 3d-restore-read3
    fi
    if [ "$HM_G" != "$g0" ]; then
        if [ "$g0" = null ]; then sh_ settings delete global $HM_3D_G > /dev/null
        else sh_ settings put global $HM_3D_G "$g0" > /dev/null; fi
        HM_G=$(sh_ settings get global $HM_3D_G | tr -d ' ')
    fi
    { echo "tv=$HM_TV"; echo "lr=$HM_LR"; echo "global=$HM_G"; } > "$O/3d-restored.txt"
    [ "$HM_TV" = "$tv0" ] || bad="$bad TvConfig $HM_3D_KEY='$HM_TV' (was $tv0)"
    [ "$HM_LR" = "$lr0" ] || bad="$bad TvConfig $HM_3D_LR='$HM_LR' (was $lr0)"
    [ "$HM_G" = "$g0" ] || bad="$bad $HM_3D_G='$HM_G' (was $g0)"
    if [ -z "$bad" ]; then
        HM_HDR_WATCH=0; NO_TEMP_S=25                 # 3D reads back as found: the hot rule ends
        if [ "$HM_3D_WROTE" = 1 ]; then
            hm_3d_input restore 93 || bad="$bad $HM_3D_INPUT_ERR"
        fi
        echo "input_ok=${HM_3D_INPUT_OK:-0}" >> "$O/3d-restored.txt"
    fi
    if [ -z "$bad" ]; then HM_3D_DONE=1; return 0; fi
    echo; echo "!!! NOT RESTORED: 3D differs from the start:$bad"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv $HM_3D_LR --ei value $lr0      (3D Sync as found, while 3D is still on)"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.ImageHook --es tv $HM_3D_KEY --ei value $tv0      (3D as found, right after)"
    [ "$g0" = null ] && echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings delete global $HM_3D_G" \
        || echo "!!! Run: $ADB -s $CHROMA_SERIAL shell settings put global $HM_3D_G $g0"
    echo "!!! Run: $ADB -s $CHROMA_SERIAL shell am start -n $PKG/.InputsActivity --ei showSourceId $HM_PICK   (re-tunes LiveTV)"
    return 1
}

# hm_3d_writes V ROWNAME: one 3D choice through the panel: `write tv g_video__vid_3d_mode=V result=ok` before `write
# global tv_picture_advance_video_3d_mode=V result=ok` (after the mark), and settings reads V back; 0 when all holds
hm_3d_writes() {
    local lt lg nt ng g2
    lt=$(hm_new | grep -n "Prism: write tv $HM_3D_KEY=$1 result=" | tail -1)
    lg=$(hm_new | grep -n "Prism: write global $HM_3D_G=$1 result=" | tail -1)
    nt=${lt%%:*}; ng=${lg%%:*}
    hm_3d_wrote "$lt"
    g2=$(sh_ settings get global $HM_3D_G | tr -d ' ')
    if [[ "$lt" == *result=ok* ]] && [[ "$lg" == *result=ok* ]] && [ -n "$nt" ] && [ -n "$ng" ] && [ "$nt" -lt "$ng" ] && [ "$g2" = "$1" ]; then
        hm_row PASS "$2" "$(echo "$lt" | sed 's/^.*Prism: //'); $(echo "$lg" | sed 's/^.*Prism: //'); settings $g2"
        return 0
    fi
    hm_row FAIL "$2" "tv: '$(echo "$lt" | sed 's/^.*Prism: //')'; global: '$(echo "$lg" | sed 's/^.*Prism: //')'; settings $HM_3D_G '$g2'; $(hm_last 'Prism: hdmi menu 3d choice')"
    return 1
}

# hm_3d_focus NAME STRING PCT: a screen dump (in the background while 3D is changed); 0 when the focus is on STRING
hm_3d_focus() {
    local r
    hm_bgshot dump "$1" $3
    r=$(hm_ui focus "$1" "$2")
    HM_FOCUS=${r#*$'\t'}
    [ "${r%%$'\t'*}" = YES ]
}

# hm_3d_sync_ok V ROWNAME: OK on 3D Sync Invert wrote TvConfig g_video__vid_3d_lr_switch=V (result=ok) and no Global
hm_3d_sync_ok() {
    local l
    hm_wait "Prism: write tv $HM_3D_LR=$1 result=\|Prism: hdmi menu: .* not stored" 8 $3 "Waiting for the 3D Sync write"
    l=$(hm_write_line $HM_3D_LR "$1")
    hm_3d_wrote "$l"
    if [[ "$l" == *result=ok* ]] && ! hm_new | grep -q "Prism: write global [a-z_]*=.*(hdmi menu 3d sync)"; then
        hm_row PASS "$2" "$l"; return 0
    fi
    hm_row FAIL "$2" "'${l:-no write line}'; $(hm_new | grep -m1 'Prism: write global .*(hdmi menu 3d sync)' | sed 's/^.*Prism: //')"
    return 1
}

stage3_hdmimenu_3d() {
    local rc tv0 lr0 g0 pm0 st0 line_ r pid fans v1=4 i1 ok wm left
    hm_begin 3d
    HM_HOT_WHAT=3D; HM_HOT_FN=hm_3d_hot; HM_HOT_KEEP=$HM_3D_G; HM_HDR_CHANGED_S=$HM_3D_CHANGED_S
    HM_3D_DONE=0; HM_3D_WROTE=0; HM_3D_INPUT_OK=0; HM_3D_INPUT_ERR=
    case "$HM_SRC" in
        7|6|5) HM_EDID_HW=HW$HM_SRC ;;
        2) hm_row SKIP "3D write" "AV input (2): 3D is tested on an HDMI input only; nothing written"
           hm_end; stage3_hdmimenu_table 3d; return $? ;;
        *) hm_row SKIP "3D write" "general_last_channel '$HM_LC0' is not an HDMI input: nothing written"
           hm_end; stage3_hdmimenu_table 3d; return $? ;;
    esac
    # --- read only first: the Global, TvConfig 3D / 3D Sync / picture mode (status), the input's state
    line 6 "Reading 3D (read only)"
    g0=$(sh_ settings get global $HM_3D_G | tr -d ' ')
    fans=$(sh_ 'for i in 1 2 3 4 5; do settings get global fan${i}_percent; done' | tr '\n' ' ')
    hm_temps
    # `am kill`, not force-stop (as the other stages): Prism's alarms and services (a sleep timer) stay
    sh_ am kill $PKG > /dev/null
    hm_sleep 1
    pid=$(sh_ pidof $PKG | tr -dc '0-9 ')
    [ -n "${pid// /}" ] && hm_row INFO "start read on a fresh Prism process" "Prism still running after am kill (pid $pid; a service keeps it): the start read goes to the running process"
    hm_hook start 8 --ei org.prism.projector.image.start 2 --ez status true
    tv0=$(hm_field "$HM_STATUS" tv.vid_3d_mode); lr0=$(hm_field "$HM_STATUS" tv.vid_3d_lr_switch)
    pm0=$(hm_field "$HM_STATUS" tv.picture_mode)
    st0=$(hm_edid_state 3d-before)
    { echo "tv=$tv0"; echo "lr=$lr0"; echo "global=$g0"; echo "pm=$pm0"; echo "input=$HM_EDID_HW"; echo "state=$st0"; } > "$O/3d-before.txt"
    if [ -z "$HM_STATUS" ] || [ -z "$tv0" ] || [ "$tv0" = null ]; then
        hm_row FAIL "start 3D read (TvConfig $HM_3D_KEY, $HM_3D_LR, Settings $HM_3D_G)" "no status line with tv.vid_3d_mode (status: '${HM_STATUS:-none}'); is the Task 12 Prism build installed? Nothing written"
        hm_end; stage3_hdmimenu_table 3d; return $?
    fi
    if [ "$st0" != 0 ]; then
        hm_row SKIP "3D write" "no signal on the playing input: $HM_EDID_HW state '${st0:-not in dumpsys tv_input}' (0 = connected; see tv_input-3d-before.txt). Nothing written"
        hm_end; stage3_hdmimenu_table 3d; return $?
    fi
    # only from Off, with VAVA's values: the restore can always write the start back through the allow-list
    ok=1
    [ "$tv0" = 0 ] || ok=0
    case "$lr0" in 0|1) ;; *) ok=0 ;; esac
    [ "$g0" = null ] || [ "$(hm_3d_index "$g0")" != -1 ] || ok=0
    case "$pm0" in ''|null) ok=0 ;; esac
    if [ $ok = 0 ]; then
        hm_row FAIL "start 3D is Off, 3D Sync 0 or 1, $HM_3D_G unset or one of VAVA's ($HM_3D_VALUES), picture mode read" "TvConfig $HM_3D_KEY '$tv0', $HM_3D_LR '$lr0', $HM_3D_G '$g0', picture mode '$pm0': nothing written (another value could not be put back through the allow-list; set 3D Off in VAVA's or Prism's menu first)"
        hm_end; stage3_hdmimenu_table 3d; return $?
    fi
    { echo "tv=$tv0"; echo "lr=$lr0"; echo "global=$g0"; echo "pm=$pm0"; echo "input=$HM_EDID_HW"; } > "$O/3d-saved.txt"
    hm_row PASS "start 3D read (TvConfig $HM_3D_KEY, $HM_3D_LR, Settings $HM_3D_G)" "3D Off, 3D Sync $lr0, $HM_3D_G $g0, picture mode $pm0, $HM_EDID_HW state 0"
    hm_row INFO "temperatures and fans before 3D" "$(hm_hdr_lasttemp); fan%: ${fans:-unread}"
    # --- the hook: 3D Left and Right (watch, photo), 3D Sync on (photo), the undo, the input check
    hm_photo 3d-start
    if hm_hdr_fresh hook 12; then
        line 16 "ImageHook: TvConfig 3D Off -> Left and Right ($v1)"
        hm_3d_arm
        hm_hook write-3d 16 --es tv $HM_3D_KEY --ei value $v1
        line_=$(hm_write_line $HM_3D_KEY $v1); hm_3d_wrote "$line_"
        case "$line_" in
            *result=ok*) hm_row PASS "hook: TvConfig $HM_3D_KEY=$v1 written and read back" "$line_" ;;
            *) hm_row FAIL "hook: TvConfig $HM_3D_KEY=$v1 written and read back" "${line_:-no write line}" ;;
        esac
        wm=$(wc -l < "$LOG" | tr -d ' ')
        hm_hdr_watch "$HM_3D_WATCH_S" 18 hook "3d-$v1"
        hm_row MANUAL "camera: the picture is split in two halves (side by side) in 3d-$v1.jpg, whole in 3d-start.jpg" "$O/3d-start.jpg, $O/3d-$v1.jpg ($(cat "$O/photo-3d-$v1.txt" 2>/dev/null | tail -1 | cut -c1-80))"
        if [[ "$line_" == *result=ok* ]] && hm_hdr_fresh hook-sync 26 "$wm"; then
            line 28 "ImageHook: 3D Sync Invert on"
            hm_hook write-sync 28 --es tv $HM_3D_LR --ei value 1
            r=$(hm_write_line $HM_3D_LR 1)
            [[ "$r" == *result=ok* ]] && hm_row PASS "hook: TvConfig $HM_3D_LR=1 written and read back" "$r" \
                || hm_row FAIL "hook: TvConfig $HM_3D_LR=1 written and read back" "${r:-no write line}"
            hm_hdr_watch 5 30 hook-sync "3d-sync"
            hm_row MANUAL "camera: 3D Sync Invert swaps the two halves (3d-sync.jpg against 3d-$v1.jpg)" "$O/3d-sync.jpg ($(cat "$O/photo-3d-sync.txt" 2>/dev/null | tail -1 | cut -c1-80))"
        fi
        line 34 "ImageHook: undo"
        hm_hook undo 34 --ez undo true
        r=$(hm_last 'Prism: image undo done')
        hm_3d_now after-undo
        if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_LR" = "$lr0" ] && [ "$HM_G" = "$g0" ]; then
            hm_row PASS "hook: undo puts 3D back (TvConfig 3D, 3D Sync, $HM_3D_G read back)" "$r; TvConfig $HM_TV, 3D Sync $HM_LR, $HM_3D_G $HM_G"
            HM_HDR_WATCH=0; NO_TEMP_S=25
            hm_3d_input hook 36
        else
            hm_row FAIL "hook: undo puts 3D back (TvConfig 3D, 3D Sync, $HM_3D_G read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), 3D Sync '$HM_LR' (was $lr0), $HM_3D_G '$HM_G' (was $g0)"
            # at once, not only at the end: never go on with 3D left on
            hm_3d_restore || abort_stage3 "3D could not be put back after the hook's undo"
        fi
    fi
    hm_to_livetv || hm_row FAIL "Back from the hook's panel gives LiveTV" "top '$(hm_top)'"
    # --- the panel: 3D list -> Left and Right (toast), Back; 3D Sync OK, OK; 3D list -> Off; the undo; Back, Back
    line 44 "MENU: the panel, 3D"
    if ! hm_open 3d 44 ok; then
        hm_row FAIL "MENU in LiveTV opens Prism's HDMI menu" "no 'hdmi menu shown' line, top '${HM_TOP:-unreadable}'"
    elif ! hm_goto hdmimenu_3d 3d; then
        hm_row FAIL "3D row choosable and reached" "$HM_NAVERR"
    else
        hm_row PASS "3D row choosable and reached (focus on it)" "panel values=$(hm_field "$HM_SHOWN" values)"
        hm_dump 3d-panel
        r=$(hm_ui nav 3d-panel hdmimenu_3d_sync)    # with 3D Off the 3D Sync row is dimmed (not focusable)
        [[ "$r" == ERR* ]] && hm_row PASS "3D Sync Invert dimmed while 3D is Off" "${r#ERR }" \
            || hm_row FAIL "3D Sync Invert dimmed while 3D is Off" "it is choosable: $r"
        mark_log
        hm_key KEYCODE_DPAD_CENTER
        hm_sleep 1
        if ! hm_3d_focus 3d-list hdmimenu_off 48; then
            hm_row FAIL "OK opens the 3D list, focus on Off (the value read)" "$HM_FOCUS"
        else
            hm_row PASS "OK opens the 3D list, focus on Off (the value read)" "$HM_FOCUS"
            hm_cap 3d-list
            hm_key KEYCODE_DPAD_DOWN
            hm_sleep 0.5
            if ! hm_3d_focus 3d-moved hdmimenu_3d_lr 50; then
                hm_row FAIL "one Down in the list reaches Left and Right" "$HM_FOCUS; nothing chosen"
            elif hm_hdr_fresh panel 52; then
                line 54 "OK on Left and Right (Off -> $v1)"
                mark_log
                hm_3d_arm
                hm_key KEYCODE_DPAD_CENTER
                hm_wait 'Prism: hdmi menu 3d choice' 8 54 "Waiting for the 3D write"
                hm_bgshot cap 3d-toast 55             # VAVA's toast, shown for a few seconds
                hm_3d_writes $v1 "OK writes TvConfig then $HM_3D_G = $v1 (both result=ok, settings read back)"
                r=$(hm_last 'Prism: hdmi menu 3d choice')
                [[ "$r" == *toast=true* ]] && hm_png 3d-toast \
                    && hm_row MANUAL "toast: 'The screen goes black for a moment while 3D switches' in 3d-toast.png" "$O/3d-toast.png; $r" \
                    || hm_row FAIL "the 3D choice shows VAVA's toast (screencap 3d-toast)" "'${r:-no choice line}'; screencap $(hm_png 3d-toast && echo ok || echo missing)"
                # no camera photo here (the hook part has them; a photo can take 25 s of the 120 s budget)
                wm=$(wc -l < "$LOG" | tr -d ' ')
                hm_hdr_watch "$HM_3D_PANEL_WATCH_S" 56 panel
                # Back: the panel, focus on 3D; Down: 3D Sync Invert (choosable now); OK, OK
                mark_log
                hm_key KEYCODE_BACK
                if hm_wait 'Prism: hdmi menu shown' 6 62 "Back from the 3D list" && hm_3d_focus 3d-back hdmimenu_3d 62; then
                    hm_row PASS "Back from the list shows the panel, focus on 3D" "$(hm_last 'hdmi menu shown' | cut -c1-160)"
                    hm_key KEYCODE_DPAD_DOWN
                    hm_sleep 0.5
                    if hm_3d_focus 3d-sync hdmimenu_3d_sync 64; then
                        hm_row PASS "3D Sync Invert choosable with 3D on (one Down from 3D)" "$HM_FOCUS"
                        left=$((HM_HDR_UNTIL - $(date +%s)))
                        if [ "$left" -lt "$HM_3D_SYNC_NEED_S" ]; then
                            hm_row FAIL "3D Sync Invert pressed in the panel" "not pressed: $left s left of the $HM_3D_CHANGED_S s limit with 3D on (needs $HM_3D_SYNC_NEED_S s for Sync and the way back to Off): the panel part is too slow"
                        elif hm_hdr_fresh panel-sync 66 "$wm"; then
                            mark_log
                            hm_key KEYCODE_DPAD_CENTER
                            if hm_3d_sync_ok 1 "OK on 3D Sync Invert writes TvConfig $HM_3D_LR = 1 only (no Global)" 66; then
                                hm_sleep 1
                                mark_log
                                hm_key KEYCODE_DPAD_CENTER
                                hm_3d_sync_ok 0 "OK again writes TvConfig $HM_3D_LR = 0" 68
                            fi
                        fi
                    else
                        hm_row FAIL "3D Sync Invert choosable with 3D on (one Down from 3D)" "$HM_FOCUS; not pressed"
                    fi
                    hm_key KEYCODE_DPAD_UP              # back to 3D (checked below before any OK)
                    hm_sleep 0.5
                    # 3D list again: Off
                    if hm_3d_focus 3d-back2 hdmimenu_3d 70; then
                        mark_log
                        hm_key KEYCODE_DPAD_CENTER
                        hm_sleep 1
                        if hm_3d_focus 3d-list2 hdmimenu_3d_lr 72; then
                            hm_key KEYCODE_DPAD_UP
                            hm_sleep 0.5
                            if hm_3d_focus 3d-off hdmimenu_off 74; then
                                mark_log
                                hm_key KEYCODE_DPAD_CENTER
                                hm_wait 'Prism: hdmi menu 3d choice' 8 76 "Waiting for the 3D write back"
                                hm_3d_writes 0 "OK on Off writes TvConfig then $HM_3D_G = 0"
                            else
                                hm_row FAIL "Up in the list reaches Off" "$HM_FOCUS; not chosen, the undo puts 3D back"
                            fi
                        else
                            hm_row FAIL "OK on 3D opens the list, focus on Left and Right (the value read)" "$HM_FOCUS; the undo puts 3D back"
                        fi
                    else
                        hm_row FAIL "the focus back on 3D" "$HM_FOCUS; the undo puts 3D back"
                    fi
                else
                    hm_row FAIL "Back from the list shows the panel, focus on 3D" "${HM_FOCUS:-no new 'hdmi menu shown' line}, top '$(hm_top)'; the undo puts 3D back"
                fi
            fi
        fi
        line 80 "ImageHook: undo (the panel still open)"
        hm_hook panel-undo 80 --ez undo true
        r=$(hm_last 'Prism: image undo done')
        hm_3d_now after-panel-undo
        if [[ "$r" == "image undo done ok"* ]] && [ "$HM_TV" = "$tv0" ] && [ "$HM_LR" = "$lr0" ] && [ "$HM_G" = "$g0" ]; then
            hm_row PASS "panel: undo puts 3D back (TvConfig 3D, 3D Sync, $HM_3D_G read back)" "$r; TvConfig $HM_TV, 3D Sync $HM_LR, $HM_3D_G $HM_G"
            HM_HDR_WATCH=0; NO_TEMP_S=25
        else
            hm_row FAIL "panel: undo puts 3D back (TvConfig 3D, 3D Sync, $HM_3D_G read back)" "'${r:-no undo line}'; TvConfig '$HM_TV' (was $tv0), 3D Sync '$HM_LR' (was $lr0), $HM_3D_G '$HM_G' (was $g0)"
            hm_3d_restore || abort_stage3 "3D could not be put back after the panel's undo"
        fi
        if [[ "$(hm_top)" =~ $HM_IMAGE_RE ]]; then
            mark_log
            hm_key KEYCODE_BACK                  # the list (still open after Off) -> the panel
            if hm_wait 'Prism: hdmi menu shown' 4 82 "Back from the 3D list"; then
                hm_back_panel 3d 84
                [ "$(tail -1 "$O/backs.tsv" | cut -f2)" = 1 ] && hm_row PASS "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)" \
                    || hm_row FAIL "Back on the panel gives LiveTV" "$(tail -1 "$O/backs.tsv" | cut -f3)"
            fi
        fi
        [ "$HM_3D_WROTE" = 1 ] && [ "$HM_3D_INPUT_OK" != 1 ] && [ "$HM_HDR_WATCH" != 1 ] && hm_3d_input panel 86
    fi
    hm_to_livetv
    line 88 "3D as found"
    if hm_3d_restore; then
        hm_row PASS "3D equals the start (TvConfig 3D, 3D Sync, $HM_3D_G read back; the input connected)" "$(tr '\n' ' ' < "$O/3d-restored.txt")"
    else
        hm_row FAIL "3D equals the start (TvConfig 3D, 3D Sync, $HM_3D_G read back; the input connected)" "NOT RESTORED: $(tr '\n' ' ' < "$O/3d-restored.txt" 2>/dev/null)"
    fi
    hm_3d_end_photo
    fans=$(sh_ 'for i in 1 2 3 4 5; do settings get global fan${i}_percent; done' | tr '\n' ' ')
    hm_row INFO "temperatures and fans after 3D" "$(hm_hdr_lasttemp); fan%: ${fans:-unread}"
    hm_end
    stage3_hdmimenu_table 3d
    rc=$?
    return $rc
}

stage3_hdmimenu_table() {
    { printf '%s\n' "$COMMON_PY"; cat <<'PY'
import os, re, sys
O, MODE = sys.argv[1], sys.argv[2]
def rd(n):
    p = os.path.join(O, n)
    return open(p, errors="replace").read() if os.path.exists(p) else ""
log = rd("logcat.txt").replace("\r", "")
rows = [tuple((l.split("\t") + ["", ""])[:3]) for l in rd("rows.tsv").splitlines() if l.strip()]
def row(result, name, detail):
    rows.append((result, name, detail))
# temperatures: from the first panel line to the end
if re.search(r"hdmi menu shown", log):
    ok, det = temp_coverage(log, r"hdmi menu shown", max_gap=25, min_n=3)
    row("PASS" if ok else "FAIL", "temperatures kept arriving from the first panel to the end", det)
HOT = {"hdr": ("HDR", r"Prism: write tv g_video__vid_hdr="), "3d": ("3D", r"Prism: write tv g_video__vid_3d_mode=")}
if MODE in HOT and re.search(HOT[MODE][1], log):
    what, first = HOT[MODE]
    ok, det = temp_coverage(log, first, max_gap=12, min_n=3)
    row("PASS" if ok else "FAIL", "%s: temperatures kept arriving from the first %s write to the end (gap <= 12 s)" % (what, what), det)
    warn = [l for l in log.splitlines() if re.search(r"TEMP_WARNING|TempWarningActivity|sendWarningOrPowerOffMessage", l)]
    row("PASS" if not warn else "FAIL", "%s: no fan app warning (SmcService TEMP_WARNING, fans racing)" % what, warn[0][:160] if warn else "none")
peak, over = temp_peaks(log)
row("FAIL" if over else "PASS", "no sensor at the absolute limits (cw 68, others 64)",
    ("over: " + ", ".join(over)) if over else "peaks " + ", ".join("%s %d" % kv for kv in sorted(peak.items())) if peak else "no reading")
# crashes, ANR, avc
entry = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+(\S+)", re.M)
before = set(l for l in rd("dropbox-before.txt").splitlines() if entry.match(l))
new = [l for l in rd("dropbox-after.txt").splitlines() if entry.match(l) and l not in before and re.search(r"crash|anr|tombstone", entry.match(l).group(1), re.I)]
ours = bool(new) and "org.prism.projector" in rd("dropbox-print-after.txt")
row("FAIL" if ours else "PASS", "no new dropbox crash or ANR for org.prism.projector",
    ("new entries mention our app: " + "; ".join(new[:3])) if ours else (("%d new entries, none naming our app" % len(new)) if new else "none"))
crash = rd("crash-buffer.txt")
row("PASS" if "org.prism.projector" not in crash else "FAIL", "no crash-buffer lines for our app", "clean" if "org.prism.projector" not in crash else "see crash-buffer.txt")
fatal = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or ("AndroidRuntime" in l and "org.prism.projector" in l) or re.search(r"ANR in org\.prism\.projector", l)]
row("PASS" if not fatal else "FAIL", "no AndroidRuntime error or ANR", fatal[0][:140] if fatal else "none")
avc = [l for l in log.splitlines() if "avc:" in l and re.search(r"prism\.projector|org\.prism", l)]
row("PASS" if not avc else "FAIL", "no avc: lines naming org.prism.projector", ("%d, first: %s" % (len(avc), avc[0][:160])) if avc else "none")
# nothing but MENU, the arrows, OK and Back was pressed
keys = [k for k in rd("keys.txt").splitlines() if k.strip()]
badk = [k for k in keys if not re.fullmatch(r"(--longpress )?KEYCODE_(MENU|DPAD_UP|DPAD_DOWN|DPAD_CENTER|BACK)", k.strip())]
row("PASS" if not badk else "FAIL", "keys sent: MENU, Up/Down, OK, Back only (never Home)", "%d keys" % len(keys) if not badk else "other keys: " + ", ".join(badk))
row("INFO", "build", "%s, %s" % (rd("build-type.txt").strip(), rd("fingerprint.txt").strip()))
w = max(len(r[1]) for r in rows)
for r in rows:
    print("%-6s  %-*s  %s" % (r[0], w, r[1], r[2]))
fails = sum(1 for r in rows if r[0] == "FAIL")
print("\nSTAGE3 HDMIMENU %s %s (%d FAIL, logs in %s)" % (MODE.upper(), "PASS" if not fails else "FAIL", fails, O))
sys.exit(1 if fails else 0)
PY
    } | python3 - "$O" "$1" | tee "$O/table.txt"
    return "${PIPESTATUS[1]}"
}

stage3_hdmimenu() {
    case "$1" in
        read) stage3_hdmimenu_read ;;
        cec) stage3_hdmimenu_cec ;;
        aspect) stage3_hdmimenu_aspect ;;
        hdr) stage3_hdmimenu_hdr ;;
        edid) stage3_hdmimenu_edid ;;
        3d) stage3_hdmimenu_3d ;;
        *) echo "usage: $0 stage3 hdmimenu read | cec | aspect | hdr | edid | 3d"; return 2 ;;
    esac
}

stage3_power() {
    case "$1" in
        read) stage3_power_read ;;
        key) stage3_power_key ;;
        screen) stage3_power_screen ;;
        timer) stage3_power_timer ;;
        off) stage3_power_off ;;
        *) echo "usage: $0 stage3 power read | key (user present) | screen (user present) | timer (user present) | off (user present)"; return 2 ;;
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
                power) stage3_power "$3"; exit $? ;;
                remote) stage3_remote "$3"; exit $? ;;
                hdmimenu) stage3_hdmimenu "$3"; exit $? ;;
                *) echo "usage: $0 stage3 projection | focus | keystone | light | top | image | audio | network | bluetooth | personalization | general | about | inputs vava | inputs read | inputs switch | inputs callers | power read | power key | power screen | power timer | power off | remote | remote user | hdmimenu read | hdmimenu cec | hdmimenu aspect | hdmimenu hdr | hdmimenu edid | hdmimenu 3d  (key, screen, timer, off, remote user: user present)"; exit 2 ;;
            esac ;;
    *) echo "usage: $0 stage2 | soak [--min-hours H] 'YYYY-MM-DD HH:MM' [logcat-file] | stage3 projection | stage3 focus | stage3 keystone | stage3 light | stage3 top | stage3 image | stage3 audio | stage3 network | stage3 bluetooth | stage3 personalization | stage3 general | stage3 about | stage3 inputs vava | stage3 inputs read | stage3 inputs switch | stage3 inputs callers | stage3 power read | stage3 power key | stage3 power screen | stage3 power timer | stage3 power off | stage3 remote | stage3 remote user | stage3 hdmimenu read | stage3 hdmimenu cec | stage3 hdmimenu aspect | stage3 hdmimenu hdr | stage3 hdmimenu edid | stage3 hdmimenu 3d  (power key, screen, timer, off, remote user: user present)"; exit 2 ;;
esac
