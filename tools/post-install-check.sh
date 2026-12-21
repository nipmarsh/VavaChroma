#!/bin/bash
# One runner for the device checks after a new image is installed (checklist C1..C44 in
# .superpowers/sdd/release-rewrites/pre-image-checklist.md, plus the night-1217 items N1..N6 and the status page S2).
#
# usage: tools/post-install-check.sh [--only ID,ID,...]      run it in a Terminal tab: it draws one progress line.
#
# Every row ends PASS, FAIL, SKIP or MANUAL. MANUAL = the user must be there or it is not safe to do by script
# (real power off, 8 s button, real remote re-pair, BT speaker with a phone, phone mirroring, store install ...).
# Order: read-only shell reads first, then the read-only stages of tools/projector-check.sh, then the test-hook
# stages (they restore themselves), then the HDMI MENU key, and last the end state (LiveTV, general_last_channel=7).
#
# Safety: takes tools/device-lock.sh (holder post-install) and reads AT+Temperature from logcat at the start,
# every 5 checks and at the end; ANY sensor at or over the limits of tools/watch-fans.py (NtcCw1 68, others 64)
# stops everything at once (exit 3, no further device command, the rows left are SKIP). Never presses Home, never
# powers off or reboots, never touches the network, never writes a system setting itself: the only writes are the
# existing test hooks of projector-check.sh stages (they undo themselves) and our own InputsHook. The only keys
# sent by the runner itself are MENU and Back (N5).
#
# Results: $CHROMA_WORK/post-install-DATE/ : report.md (the table), rows.tsv, raw/ (command outputs), shots/
# (screencaps), stage-*.txt (stage logs), temps.log, logcat-end.txt.
# Exit: 0 no FAIL, 1 at least one FAIL, 2 cannot start, 3 stopped by a temperature.
# Test knobs (tools/tests/test_post_install_check.py): POSTCHECK_PC, POSTCHECK_LOCK, POSTCHECK_OUT, POSTCHECK_NAP,
# POSTCHECK_STAGE_TIMEOUT, ADB, CHROMA_SERIAL.

set -u
TOOLS=$(cd "$(dirname "$0")" && pwd)
. "$TOOLS/config.sh"
PC=${POSTCHECK_PC:-$TOOLS/projector-check.sh}
LOCK=${POSTCHECK_LOCK:-$TOOLS/device-lock.sh}
STAGE_TIMEOUT=${POSTCHECK_STAGE_TIMEOUT:-900}
PKG=org.prism.projector
APPSTORE=cn.zeasn.sunvalley.mtk9669.vstoresubclient
SMC_UI=com.smc.android.projectorsettings
NAME=post-install
DATE=$(date +%Y-%m-%d-%H%M)
OUT=${POSTCHECK_OUT:-$CHROMA_WORK/post-install-$DATE}
CW_LIMIT=68; DEFAULT_LIMIT=64        # same as tools/watch-fans.py
ONLY=""
[ "${1:-}" = "--only" ] && ONLY=",$(echo "${2:-}" | tr a-z A-Z),"

[ -n "${CHROMA_SERIAL:-}" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
mkdir -p "$OUT/raw" "$OUT/shots" || exit 2
: > "$OUT/rows.tsv"; : > "$OUT/temps.log"
export ADB CHROMA_SERIAL
A="$ADB -s $CHROMA_SERIAL"

sh_()  { timeout 40 $A shell "$@" 2>/dev/null | tr -d '\r'; }
nap()  { sleep "${POSTCHECK_NAP:-$1}"; }
shr()  { local f=$1; shift; sh_ "$@" > "$OUT/raw/$f.txt"; cat "$OUT/raw/$f.txt"; }   # run, keep the output
shot() { timeout 30 $A exec-out screencap -p > "$OUT/shots/$1.png" 2>/dev/null; [ -s "$OUT/shots/$1.png" ] || rm -f "$OUT/shots/$1.png"; }
pkgdump() { [ -s "$OUT/raw/c9-package.txt" ] || sh_ "dumpsys package $PKG" > "$OUT/raw/c9-package.txt"; }
logdump() { [ -s "$OUT/raw/c3-logcat.txt" ] || timeout 180 $A logcat -d -b main,system 2>/dev/null | tr -d '\r' > "$OUT/raw/c3-logcat.txt"; }

# ---- rows ---------------------------------------------------------------------------------------------------
CUR=""; NFAIL=0
rec() {   # rec STATUS "name" "detail"
    printf '%s\t%s\t%s\t%s\n' "$CUR" "$1" "$2" "$(echo "${3:-}" | tr '\t\n' '  ')" >> "$OUT/rows.tsv"
    [ "$1" = FAIL ] && NFAIL=$((NFAIL + 1))
    return 0
}

# ---- progress line ------------------------------------------------------------------------------------------
IDX=0; TOTAL=1
bar() {
    local cols pct w fill line
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); [ "$cols" -ge 30 ] 2>/dev/null || cols=80
    pct=$((IDX * 100 / TOTAL)); w=20; fill=$((pct * w / 100))
    line=$(printf '[%s%s] %3d%%  check %d/%d %s' "$(printf '%*s' "$fill" '' | tr ' ' '#')" "$(printf '%*s' $((w - fill)) '' | tr ' ' '.')" \
        "$pct" "$IDX" "$TOTAL" "$1")
    printf '\r\033[K%s' "${line:0:$((cols - 1))}"
}

# ---- temperatures -------------------------------------------------------------------------------------------
TEMP_NONE=0; TEMP_FIRST=""; TEMP_LAST=""; ABORT_REASON=""
temps() {   # temps LABEL -> 0 ok, 1 over a limit (ABORT_REASON set), 2 no reading. Logs to temps.log
    local label=$1 line pairs bad="" k v lim p short
    # only the newest main-buffer lines: a full dump over network adb can outlast the timeout and be cut off
    # before the readings (2026-12-17: whole check stopped on 'no reading' while the projector logged one every 5 s)
    line=$(timeout 60 $A logcat -d -b main -t 5000 2>/dev/null | tr -d '\r' | grep 'AT+Temperature' | tail -1)
    pairs=$(echo "$line" | grep -o 'Ntc[A-Za-z0-9]*:-\{0,1\}[0-9]*')
    if [ -z "$pairs" ]; then echo "$label: no AT+Temperature line" >> "$OUT/temps.log"; TEMP_NONE=$((TEMP_NONE + 1)); return 2; fi
    TEMP_NONE=0
    for p in $pairs; do
        k=${p%%:*}; v=${p##*:}; lim=$DEFAULT_LIMIT; [ "$k" = NtcCw1 ] && lim=$CW_LIMIT
        [ "$v" -ge "$lim" ] 2>/dev/null && bad="$bad $k=$v(limit $lim)"
    done
    short=$(echo "$pairs" | sed 's/^Ntc//; s/:/=/' | tr '\n' ' ')
    echo "$label: $short" >> "$OUT/temps.log"
    [ -n "$TEMP_FIRST" ] || TEMP_FIRST=$short
    TEMP_LAST=$short
    [ -z "$bad" ] && return 0
    ABORT_REASON="temperature over the limit at '$label':$bad"; return 1
}

# ---- lock / finish ------------------------------------------------------------------------------------------
HAVE_LOCK=0; FINISHED=0
release_lock() { [ "$HAVE_LOCK" = 1 ] && { "$LOCK" release "$NAME" >/dev/null 2>&1; HAVE_LOCK=0; }; return 0; }

report() {
    local p f s m
    p=$(awk -F'\t' '$2=="PASS"' "$OUT/rows.tsv" | wc -l | tr -d ' '); f=$(awk -F'\t' '$2=="FAIL"' "$OUT/rows.tsv" | wc -l | tr -d ' ')
    s=$(awk -F'\t' '$2=="SKIP"' "$OUT/rows.tsv" | wc -l | tr -d ' '); m=$(awk -F'\t' '$2=="MANUAL"' "$OUT/rows.tsv" | wc -l | tr -d ' ')
    {
        echo "# Post-install device checks $DATE"
        echo
        [ -n "$ABORT_REASON" ] && { echo "**STOPPED: $ABORT_REASON**"; echo; }
        echo "PASS $p, FAIL $f, SKIP $s, MANUAL $m"
        echo
        echo "Temperatures (first / last): ${TEMP_FIRST:-none} / ${TEMP_LAST:-none}. All readings: temps.log."
        echo
        echo "| ID | Status | Check | Detail |"
        echo "|----|--------|-------|--------|"
        awk -F'\t' '{ id=$1; l=substr(id,1,1); n=id; sub(/^[A-Za-z]/,"",n); sfx=n; sub(/^[0-9]+/,"",sfx); sub(/[^0-9].*$/,"",n);
                      printf "%s%04d%s\t%s\n", l, n, sfx, $0 }' "$OUT/rows.tsv" | sort | cut -f2- |
        awk -F'\t' '{ d=$4; gsub(/\|/,"/",d); printf "| %s | %s | %s | %s |\n", $1, $2, $3, d }'
        echo
        echo "Files: raw/ (outputs), shots/ (screencaps), stage-*.txt, temps.log, logcat-end.txt."
    } > "$OUT/report.md"
}

finish() {   # finish EXITCODE
    [ "$FINISHED" = 1 ] && return 0; FINISHED=1
    printf '\r\033[K'
    report; release_lock
    echo "report: $OUT/report.md"; sed -n '3,6p' "$OUT/report.md"
    exit "$1"
}
trap 'ABORT_REASON=${ABORT_REASON:-interrupted}; finish 130' INT TERM

skip_rest() {   # skip_rest AFTER_CHECK (none = all)
    local r; for r in $(echo "$ORDER" | tr ' ' '\n' | awk -v c="$1" 'c=="" || f {print} $0==c {f=1}'); do
        CUR=$(cid "$r"); [ "$CUR" = C2 ] && [ -z "$1" ] && continue; rec SKIP "not run" "stopped: $ABORT_REASON"
    done
}

# ---- stages of tools/projector-check.sh (reused, not copied) ---------------------------------------------------
STAGE_RC=0
stage() {   # stage args...  -> STAGE_RC; the log is stage-ID.txt
    # stages that take the device lock themselves (stage3 remote) run inside ours: REMOTE_CHECK_LOCK_HELD names us
    # as the holder (they check the lock file says so), and REMOTE_CHECK_LOCK points at the same lock script
    REMOTE_CHECK_LOCK_HELD=$([ "$HAVE_LOCK" = 1 ] && echo "$NAME") REMOTE_CHECK_LOCK=${REMOTE_CHECK_LOCK:-$LOCK} \
        timeout "$STAGE_TIMEOUT" "$PC" "$@" > "$OUT/stage-$CUR.txt" 2>&1; STAGE_RC=$?
}
stage_fails() { grep -E 'FAIL|NOT RESTORED' "$OUT/stage-$CUR.txt" | head -n 2 | tr -s ' ' | cut -c1-160 | tr '\n' ';'; }
stage_row() {   # stage_row "name" args...
    local name=$1; shift
    stage "$@"
    case $STAGE_RC in
        0) rec PASS "$name" "projector-check $* exit 0" ;;
        124) rec FAIL "$name" "projector-check $* timed out after ${STAGE_TIMEOUT}s" ;;
        *) rec FAIL "$name" "projector-check $* exit $STAGE_RC: $(stage_fails)" ;;
    esac
}

cid() { echo "$(echo "${1:0:1}" | tr a-z A-Z)${1:1}"; }   # c42a -> C42a
pm_has() { grep -q "$1" "$OUT/raw/pm-list.txt"; }

# ===== the checks ===========================================================================================
c2() {
    local fans="" f i rc pid mon race=0
    temps "C2" ; rc=$?
    pid=$(sh_ 'pidof com.smc.common'); mon=$(shr c2-services dumpsys activity services com.smc.common | grep -c MonitorService)
    for i in 1 2 3 4 5; do f=$(sh_ "settings get global fan${i}_percent"); fans="$fans $f"; done
    for f in $fans; do [ "$f" -ge 100 ] 2>/dev/null && race=1; done
    shot start
    if [ $rc = 2 ]; then rec FAIL "temperatures and fans" "no AT+Temperature line in logcat"
    elif [ -z "$pid" ] || [ "${mon:-0}" -lt 1 ]; then rec FAIL "temperatures and fans" "SmcService/MonitorService not running (pid '$pid', MonitorService lines ${mon:-0}); temps $TEMP_LAST"
    elif [ $race = 1 ]; then rec FAIL "temperatures and fans" "a fan setting is 100%:$fans (the setting is not proof of the real speed)"
    else rec PASS "temperatures and fans" "temps $TEMP_LAST; fan settings:$fans (setting, not proof); MonitorService running"; fi
}
c1() {
    local bc rel up; bc=$(sh_ getprop sys.boot_completed); rel=$(sh_ getprop ro.build.version.release)
    up=$(sh_ 'cut -d. -f1 /proc/uptime')
    if [ "$bc" = 1 ] && [ "$rel" = 13 ]; then rec PASS "boot to Android 13" "boot_completed=1, release 13, uptime ${up}s; the power-button install itself was done by the user"
    else rec FAIL "boot to Android 13" "boot_completed='$bc' release='$rel'"; fi
}
c3() {
    local a b; logdump
    a=$(grep -c 'boot setup: not done -> SetupActivity started, input jump skipped' "$OUT/raw/c3-logcat.txt")
    b=$(grep -c 'setup: not done, SetupActivity enabled' "$OUT/raw/c3-logcat.txt")
    if [ "$a" -ge 1 ] && [ "$b" -ge 1 ]; then rec PASS "setup is the first screen (logs)" "boot line x$a, probe line x$b (ATMS HOME order: read raw/c3-logcat.txt)"
    else rec SKIP "setup is the first screen (logs)" "log lines not in logcat (boot line $a, probe line $b): rolled over or not a fresh /data"; fi
}
c4() {
    local role home; logdump
    shr c4-home cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null
    role=$(shr c4-role cmd role get-role-holders android.app.role.HOME)
    # this A13 build has no 'cmd role get-role-holders' (2026-12-17: 'Unknown command'): ask what HOME resolves to
    echo "$role" | grep -qi "unknown command" && role=$(shr c4-role cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME)
    home=$(grep -c 'home -> prism' "$OUT/raw/c3-logcat.txt")
    shot home-resolution
    if echo "$role" | grep -q "$PKG"; then rec PASS "HOME resolves to Prism" "role holder $PKG; 'home -> prism' log x$home; activity list raw/c4-home.txt (read the priorities)"
    else rec FAIL "HOME resolves to Prism" "HOME role holder is '$role'"; fi
}
c5() {
    local n d; n=$(shr c5-activities dumpsys activity activities | grep -o 'ActivityRecord{[0-9a-f]* [^ ]* [^ ]*SetupActivity' | sort -u | wc -l | tr -d ' ')
    d=$(sh_ 'settings get global prism_setup_done')
    if [ "${n:-0}" = 1 ]; then rec PASS "one SetupActivity record" "1 record; the Home-press part is not tested (Home is never pressed)"
    elif [ "${n:-0}" = 0 ] && [ "$d" = 1 ]; then rec SKIP "one SetupActivity record" "0 records: setup already completed (prism_setup_done=1), nothing to count"
    else rec FAIL "one SetupActivity record" "${n:-0} distinct SetupActivity records (want exactly 1); see raw/c5-activities.txt"; fi
}
c6() { rec MANUAL "no Home loop (otherHome never picks the stub)" "VavaMenu is removed tonight, so the forwarder case no longer exists; the user checks Prism Home with the real remote"; }
c7() {
    local s f; logdump
    s=$(sh_ 'settings get global prism_setup_starts'); f=$(grep -c 'setup failing' "$OUT/raw/c3-logcat.txt")
    if [ "$f" -ge 1 ]; then rec FAIL "crash guard prism_setup_starts" "'setup failing' x$f in logcat"
    elif [ "$s" = 0 ] || [ "$s" = null ] || [ -z "$s" ]; then rec PASS "crash guard prism_setup_starts" "prism_setup_starts=${s:-null}, no 'setup failing'"
    else rec FAIL "crash guard prism_setup_starts" "prism_setup_starts=$s (not 0 after the first frame)"; fi
}
c8() {
    local d lang; d=$(sh_ 'settings get global prism_setup_done'); lang=$(sh_ 'settings get global general_language')
    if [ "$d" = 1 ]; then rec SKIP "general_language null before setup" "setup already completed (prism_setup_done=1), general_language='$lang'"
    elif [ "$lang" = null ] || [ -z "$lang" ]; then rec PASS "general_language null before setup" "null"
    else rec FAIL "general_language null before setup" "general_language='$lang' before setup was done"; fi
}
c9() {
    local f; rm -f "$OUT/raw/c9-package.txt"; pkgdump
    f=$(sh_ 'logcat -d -s ChromaProbe | grep -ci failed')
    if [ "${f:-0}" -ge 1 ]; then rec FAIL "probe enables/disables SetupActivity" "FAILED in ChromaProbe logcat x$f"
    else rec PASS "probe enables/disables SetupActivity" "no FAILED line in ChromaProbe logcat (/data/chroma/a16log needs root: not read)"; fi
}
c10() {
    pkgdump
    if grep -A1 'android.permission.CHANGE_COMPONENT_ENABLED_STATE' "$OUT/raw/c9-package.txt" | grep -q 'granted=true'; then
        rec PASS "in-app disable permission" "CHANGE_COMPONENT_ENABLED_STATE granted (protection level: read from the device framework-res, not here)"
    else rec FAIL "in-app disable permission" "CHANGE_COMPONENT_ENABLED_STATE not granted to $PKG"; fi
}
c11() {
    local w; shr c11-wizard dumpsys package > /dev/null
    w=$(grep -i 'setup wizard' "$OUT/raw/c11-wizard.txt" | head -3 | tr -s ' ' | tr '\n' ';')
    rec PASS "setup wizard package (information)" "${w:-no 'setup wizard' line in dumpsys package}"
}
c12() {
    if pm_has bootwizard; then rec FAIL "GFBootWizard gone" "$(grep bootwizard "$OUT/raw/pm-list.txt" | head -2 | tr '\n' ' ')"
    else rec PASS "GFBootWizard gone" "no bootwizard package"; fi
}
c13() {
    # The image installs the Prism animation AS /system/media/bootanimation.zip (chroma_tv_arm.mk PRODUCT_COPY_FILES:
    # prebuilt/bootanimation-prism-<13, 16>.zip:system/media/bootanimation.zip), one per Android version, named in it.
    # It is told from VAVA's (3928028 bytes) by its size = the prebuilt's.
    local v z want pn pz
    pn=bootanimation-prism-$(sh_ getprop ro.build.version.release).zip; pz=$TOOLS/aosp/device/chroma/prebuilt/$pn
    v=$(sh_ getprop vendor.mtk.enablebootvideo)
    z=$(sh_ 'stat -c %s /system/media/bootanimation.zip 2>/dev/null')
    want=$(wc -c 2>/dev/null < "$pz" | tr -d ' ')
    if [ "$v" != 0 ]; then rec FAIL "Prism boot animation, boot video off" "vendor.mtk.enablebootvideo='$v'"
    elif [ -z "$z" ]; then rec FAIL "Prism boot animation, boot video off" "enablebootvideo=0 but /system/media/bootanimation.zip is missing"
    elif [ -n "$want" ] && [ "$z" = "$want" ]; then rec PASS "Prism boot animation, boot video off" "enablebootvideo=0, /system/media/bootanimation.zip $z bytes = prebuilt/$pn (first-boot compile time: the user's eyes)"
    elif [ -n "$want" ]; then rec FAIL "Prism boot animation, boot video off" "/system/media/bootanimation.zip is $z bytes, prebuilt/$pn $want (VAVA's is 3928028): not the Prism animation, or the prebuilt changed after this image"
    else rec MANUAL "Prism boot animation, boot video off" "enablebootvideo=0, /system/media/bootanimation.zip $z bytes; no prebuilt here to compare: the user's eyes"; fi
}
c14() { rec MANUAL "real Complete writes" "the user finishes a real first setup (7 writes, tvconfig at +10 s, LiveTV picture and sound)"; }
c15() { rec MANUAL "setup steps (locale, Wi-Fi, Ethernet, BLE remote)" "needs the user and a real remote; this runner never touches the network"; }
c16() {
    if pm_has com.zeasn.avsself; then rec MANUAL "Alexa step" "com.zeasn.avsself installed; sign-in, Back and Home-key behaviour need the user"
    else rec FAIL "Alexa step" "com.zeasn.avsself missing"; fi
}
c17() { rec MANUAL "power loss after Complete" "the user cuts power at Alexa/Done"; }
c18() {
    local d; d=$(sh_ getprop ro.debuggable)
    if [ "$d" = 1 ]; then rec SKIP "release variant: .SetupHook unreachable" "test variant (ro.debuggable=1)"
    else rec MANUAL "release variant: .SetupHook unreachable" "ro.debuggable=$d: check by hand"; fi
}
c19() {
    local bad al; pkgdump
    bad=$(grep -E 'android.permission.[A-Z_]+: granted=false' "$OUT/raw/c9-package.txt" | head -5 | tr -s ' ' | tr '\n' ';')
    al=$(sh_ "logcat -d | grep -i 'not in privapp-permissions allowlist' | grep -c '$PKG'")
    if [ "${al:-0}" -ge 1 ]; then rec FAIL "privapp permissions" "'not in privapp-permissions allowlist' mentions $PKG x$al"
    else rec PASS "privapp permissions" "no allowlist line for Prism; entries with granted=false (review): ${bad:-none}. VavaMenu is removed: its grants are not checked"; fi
}
c20() {
    local m s; m=$(sh_ "appops get $PKG MANAGE_EXTERNAL_STORAGE"); s=$(sh_ "appops get $PKG SYSTEM_ALERT_WINDOW")
    # SYSTEM_ALERT_WINDOW is signature|appop: Prism holds it through the platform certificate, and an appop left at
    # 'default' follows the granted permission (privapp-permissions-prism.xml; nothing sets it for Prism). So
    # 'allow', or 'default' with the permission granted=true, both let Prism draw overlays.
    local sg; pkgdump; sg=$(grep -c 'android.permission.SYSTEM_ALERT_WINDOW: granted=true' "$OUT/raw/c9-package.txt")
    if echo "$m" | grep -q 'allow' && { echo "$s" | grep -q 'allow' || { echo "$s" | grep -qi 'default' && [ "${sg:-0}" -ge 1 ]; }; }; then
        rec PASS "Prism appops" "MANAGE_EXTERNAL_STORAGE allow; SYSTEM_ALERT_WINDOW $(echo "$s" | grep -qi allow && echo allow || echo 'default + permission granted (signature)') (Files browsing, Apps-row recency: user)"
    else rec FAIL "Prism appops" "MANAGE_EXTERNAL_STORAGE='$m' SYSTEM_ALERT_WINDOW='$s' (SYSTEM_ALERT_WINDOW granted=true lines: ${sg:-0})"; fi
}
c21() {
    local miss="" p; pkgdump
    for p in RECORD_AUDIO ACCESS_FINE_LOCATION POST_NOTIFICATIONS BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
        grep -q "android.permission.$p: granted=true" "$OUT/raw/c9-package.txt" || miss="$miss $p"
    done
    if [ -z "$miss" ]; then rec MANUAL "default runtime permissions" "Prism grants OK (audio, location, notifications, BT); AppStore/EAirPlay first start without a dialog: the user"
    else rec FAIL "default runtime permissions" "not granted to Prism:$miss"; fi
}
c22() {   # read only: nothing is started (the factory screens are never started by this runner)
    local n e; shr c22-q cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER > /dev/null
    e=$(grep -c "$SMC_UI" "$OUT/raw/c22-q.txt"); n=$(grep -c 'permission=android.permission.HARDWARE_TEST' "$OUT/raw/c22-q.txt")
    if [ "$e" -lt 1 ]; then
        if pm_has "package:$SMC_UI\$"; then rec SKIP "factory screens locked" "$SMC_UI is installed but has no MAIN/LAUNCHER entry (real result, not a bad grep): nothing to read here"
        else rec FAIL "factory screens locked" "$SMC_UI is not installed"; fi
    elif [ "$n" -ge 1 ]; then rec PASS "factory screens locked" "HARDWARE_TEST permission on the ProjectorSettings entry x$n (TempWarning/IrDetect/ShutDown actions: stage raw by hand; nothing is started)"
    else rec FAIL "factory screens locked" "$SMC_UI answers MAIN/LAUNCHER without permission=android.permission.HARDWARE_TEST"; fi
}
c23() {
    local e d; e=$(sh_ getenforce); d=$(sh_ "logcat -d | grep 'avc: *denied' | grep -c 'SmcService'")
    if [ "${d:-0}" -ge 1 ] && [ "$e" != Permissive ]; then rec FAIL "SmcService access (SELinux)" "$d denied lines for SmcService, enforce=$e"
    else rec PASS "SmcService access (SELinux)" "enforce=$e, SmcService denials $d (permissive-mode INFO allowed)"; fi
}
c24() {
    local first; shr c24-viewinputs cmd package query-activities --brief -a com.android.tv.action.VIEW_INPUTS > /dev/null
    first=$(grep -m1 -E 'org.prism|com.android.tv|com.mediatek' "$OUT/raw/c24-viewinputs.txt")
    if ! grep -q 'org.prism.projector' "$OUT/raw/c24-viewinputs.txt"; then rec FAIL "VIEW_INPUTS goes to Prism" "no Prism activity answers VIEW_INPUTS"
    elif echo "$first" | grep -q 'org.prism'; then rec PASS "VIEW_INPUTS goes to Prism" "Prism listed first: $(echo "$first" | tr -s ' ' | cut -c1-100); chooser and source key: stages C25a/C25b, user"
    else rec FAIL "VIEW_INPUTS goes to Prism" "first answer is '$first'"; fi
}
c26() {
    local pw n pid; pw=$(shr c26-services dumpsys activity services $SMC_UI | grep -c PoweronService)
    n=$(shr c26-log logcat -d -s ChromaHdmi | wc -l | tr -d ' '); pid=$(sh_ "pidof $SMC_UI")
    if [ "${pw:-0}" -ge 1 ]; then rec PASS "HDMI panel services" "PoweronService running; ChromaHdmi log lines $n (panel rows write through: the user with MENU)"
    else rec FAIL "HDMI panel services" "PoweronService not running ($SMC_UI pid '${pid:-none}'); chroma-smc.sh starts it once at boot: look for 'Unable to start service .*PoweronService' in the boot log"; fi
}
c27() { rec MANUAL "Turn Off Screen" "writes the display on/off power op; the user must be there"; }
c29() { rec MANUAL "screensaver 'When to start' reads Never" "read the Device Preferences screen by eye"; }
c30() {
    local bad v; bad=$(grep -E 'com\.xming\.|com\.jrm\.localmm|MultiMediaPlayer' "$OUT/raw/pm-list.txt" | tr '\n' ' ')
    # with a file URI: Prism's players declare a data scheme (file/content), so a type-only intent matches nothing
    v=$(sh_ "cmd package resolve-activity --brief -a android.intent.action.VIEW -d file:///sdcard/Movies/check.mp4 -t video/mp4 | tail -1")
    if [ -n "$bad" ]; then rec FAIL "no VAVA media packages" "present: $bad"
    elif echo "$v" | grep -q "$PKG"; then rec PASS "no VAVA media packages" "none installed; VIEW video/mp4 -> $v (audio/image: user)"
    else rec FAIL "no VAVA media packages" "VIEW video/mp4 resolves to '$v'"; fi
}
c31() { rec MANUAL "Files: USB entry, docx in the default document app (if any), APK installer" "the user opens files from Files"; }
c32() { rec MANUAL "play one real file per media type" "real media; by hand: tools/tests/media-video-check.sh, media-music-check.sh, media-photos-check.sh, media-files-check.sh"; }
c33() { rec MANUAL "USB stick tests" "needs a TEST stick (never the user's private one)"; }
c34() {
    local n; shr c34-crash logcat -b crash -d > /dev/null; n=$(grep -c "FATAL EXCEPTION" "$OUT/raw/c34-crash.txt")
    if grep -A2 "FATAL EXCEPTION" "$OUT/raw/c34-crash.txt" | grep -q "$PKG"; then rec FAIL "every installed app opens (crash buffer)" "Prism crashed: raw/c34-crash.txt"
    else rec MANUAL "every installed app opens (crash buffer)" "crash buffer: $n fatal(s), none of Prism; the per-app open-and-play table is the user's"; fi
}
c35() {
    local acc inst; acc=$(sh_ 'settings get secure enabled_accessibility_services'); inst=$(grep -c 'com.zeasn.installer\|AppDownloadManager' "$OUT/raw/pm-list.txt")
    rec MANUAL "Alexa: accessibility, sign-in, hold-to-talk" "enabled_accessibility_services=${acc:-null}; zeasn installer packages x$inst; voice with the real remote: the user"
}
c36() { rec MANUAL "BLE remote pairing" "Back+Menu 3 s re-pair with the real remote (the hooks are row N6)"; }
c37() {
    local lr cam gp; lr=$(sh_ getprop ro.config.low_ram); cam=$(sh_ 'pidof cameraserver'); gp=$(sh_ getprop init.svc.neuralnetworks_hal_service_gpunn)
    if [ "$lr" = false ] && [ -z "$cam" ] && [ "$gp" = stopped ]; then rec PASS "slim image" "low_ram=false, no cameraserver, gpunn stopped (playback: C32/C34)"
    else rec FAIL "slim image" "low_ram='$lr' cameraserver pid='$cam' gpunn='$gp'"; fi
}
c38() { rec MANUAL "30 min soak under load" "by hand: python3 tools/watch-fans.py $CHROMA_SERIAL for 30 min while playing (limits Cw1 68, others 64); temperature now: ${TEMP_LAST:-none}"; }
c39() {
    local d; d=$(sh_ getprop ro.debuggable)
    if [ "$d" = 1 ]; then rec PASS "test variant: network ADB" "this run is over network ADB ($CHROMA_SERIAL); per-boot crash logs in /data/chroma/a16log need root: not read"
    else rec SKIP "test variant: network ADB" "ro.debuggable=$d (release image)"; fi
}
c40() {
    local d; d=$(sh_ getprop ro.debuggable)
    if [ "$d" = 1 ]; then rec SKIP "release variant: ADB off" "test variant (ro.debuggable=1)"
    else rec MANUAL "release variant: ADB off" "ro.debuggable=$d, but this run is over ADB: check by hand"; fi
}
c41() { rec MANUAL "USB backup / fallback stick" "power-button USB flows: the user"; }
c43() { rec SKIP "rollback note (docs only)" "no device test"; }

n1() {
    local v; v=$(sh_ getprop vendor.mtk.aipq.demoapk.connect)
    if [ -z "$v" ] || [ "$v" = 0 ]; then rec PASS "AIPQ demo not connected" "vendor.mtk.aipq.demoapk.connect='$v' (empty or 0)"; else rec FAIL "AIPQ demo not connected" "vendor.mtk.aipq.demoapk.connect='$v'"; fi
}
n2() {
    local bad="" p; for p in com.mtk.bluetooth com.mediatek.AIPQDisplay com.mstar.android.tv.disclaimercustomization cn.wps.moffice_i18n_TV; do grep -q "package:$p\$" "$OUT/raw/pm-list.txt" && bad="$bad $p"; done
    if [ -z "$bad" ]; then rec PASS "removed packages absent" "no com.mtk.bluetooth, com.mediatek.AIPQDisplay, disclaimercustomization, WPS (cn.wps.moffice_i18n_TV)"; else rec FAIL "removed packages absent" "installed:$bad"; fi
}
n3() {
    if grep -q 'package:org.chroma.vavamenu$' "$OUT/raw/pm-list.txt"; then rec FAIL "VavaMenu not installed" "org.chroma.vavamenu is installed"; else rec PASS "VavaMenu not installed" "absent"; fi
}
n4() {
    local v; v=$(sh_ "appops get $APPSTORE REQUEST_INSTALL_PACKAGES")
    if echo "$v" | grep -q 'allow'; then rec PASS "AppStore may request installs" "$v"; else rec FAIL "AppStore may request installs" "appops: '$v'"; fi
}
n5() {   # keys sent: MENU, then Back. Never Home. PASS: Prism's HDMI menu (ImageActivity, start 2) over a paused LiveTV
    local top gf t0 lt shown
    t0=$(sh_ 'date +%s' | tr -dc 0-9)
    if [ -z "$t0" ]; then      # without the device time the log since MENU can't be told from older lines: no key sent
        rec FAIL "HDMI MENU opens Prism's HDMI menu" "the projector's time could not be read (date +%s); MENU not sent"
        return
    fi
    sh_ 'input keyevent KEYCODE_MENU' > /dev/null; nap 3
    shr n5-after dumpsys activity activities > /dev/null
    shot hdmi-menu
    # the panel's own line since the key (logcat -T: from that second on, on the projector's clock)
    timeout 60 $A logcat -d -b main -T "$t0.000" 2>/dev/null | tr -d '\r' | grep 'hdmi menu shown' > "$OUT/raw/n5-log.txt"
    shown=$(tail -1 "$OUT/raw/n5-log.txt" | sed 's/^.*Prism *: //')
    top=$(grep -m1 -E 'mResumedActivity|topResumedActivity' "$OUT/raw/n5-after.txt" | tr -s ' ')
    lt=$(awk '/Hist .*TurnkeyUiMainActivity/ { f = 1; next } f && /Hist / { f = 0 } f && /^ *state=/ { print $1, $2; exit }' "$OUT/raw/n5-after.txt")
    gf=$(echo "$top" | grep -ci 'gfsettings\|com.smc.gf.setting')
    sh_ 'input keyevent KEYCODE_BACK' > /dev/null; nap 2
    if [ "$gf" -ge 1 ]; then rec FAIL "HDMI MENU opens Prism's HDMI menu" "GFSettings activity on top: $top"
    elif ! echo "$top" | grep -q "$PKG/\.ImageActivity\|$PKG/$PKG\.ImageActivity"; then
        rec FAIL "HDMI MENU opens Prism's HDMI menu" "after MENU the top is '$top', not $PKG/.ImageActivity (is an input playing in the hooked LiveTV?)"
    elif [ -z "$shown" ]; then rec FAIL "HDMI MENU opens Prism's HDMI menu" "ImageActivity on top but no 'hdmi menu shown' line since MENU (another start screen?); top: $top"
    elif ! echo "$lt" | grep -q 'state=PAUSED stopped=false'; then
        rec FAIL "HDMI MENU opens Prism's HDMI menu" "panel shown, but LiveTV is '${lt:-not found}' under it (must be paused, not stopped); $shown"
    else rec PASS "HDMI MENU opens Prism's HDMI menu" "top: $top; LiveTV $lt; $shown (full check: projector-check.sh stage3 hdmimenu read)"; fi
}
n6() {
    if grep -qE '^ +remote\)' "$PC" 2>/dev/null; then stage_row "remote pairing hooks (stage3 remote)" stage3 remote
    else rec SKIP "remote pairing hooks (stage3 remote)" "not in projector-check.sh yet"; fi
}
s2()   { stage_row "status page (stage2)" stage2; }
c42a() { stage_row "Prism top menu opens" stage3 top; }
c42b() { stage_row "Network menu (read only)" stage3 network; }
c42c() { stage_row "Bluetooth menus (read only)" stage3 bluetooth; }
c42d() { stage_row "About menu" stage3 about; }
c42e() { stage_row "General menu (test hook, undoes itself)" stage3 general; }
c42f() { stage_row "Personalization menu (test hook, undoes itself)" stage3 personalization; }
c42g() { stage_row "Audio menu (test hook, undoes itself)" stage3 audio; }
c42h() { stage_row "Image menu (test hook, undoes itself)" stage3 image; }
c25a() { stage_row "Inputs bar: read" stage3 inputs read; }
c25b() { stage_row "Inputs bar: callers" stage3 inputs callers; }
c25()  { stage_row "Inputs bar: switch HDMI1/HDMI2 and back" stage3 inputs switch; }
c28() {
    stage stage3 power read
    if [ $STAGE_RC = 0 ]; then rec MANUAL "power menu" "read-only part PASS (stage3 power read); key, screen, timer, real Turn Off and the 8 s reboot need the user: stage3 power key|screen|timer|off"
    else rec FAIL "power menu" "stage3 power read exit $STAGE_RC: $(stage_fails)"; fi
}
c42()  { rec MANUAL "Interface screen, home choice across reboot, Projectivy optional" "the menu screens are rows C42a..C42h; Interface (Prism screen via the GFSettings hook), the reboot persistence and Projectivy: the user"; }
c44() {   # last: back to LiveTV on HDMI1 through our own hook, never Home
    local lc top keys
    sh_ "am start -n $PKG/.InputsHook --ei pick 7 --ez force true" > "$OUT/raw/c44-am.txt"; nap 6
    lc=$(sh_ 'settings get global general_last_channel')
    top=$(shr c44-top dumpsys activity activities | grep -m1 -E 'mResumedActivity|topResumedActivity' | tr -s ' ')
    keys=$(sh_ 'settings list global | grep prism_setup_' | tr '\n' ' ')
    shot end
    timeout 120 $A logcat -d -b crash > "$OUT/logcat-crash-end.txt" 2>/dev/null
    timeout 120 $A logcat -d > "$OUT/logcat-end.txt" 2>/dev/null
    if [ "$lc" != 7 ]; then rec FAIL "end state: LiveTV HDMI1" "general_last_channel='$lc' (want 7); top $top"
    elif ! echo "$top" | grep -qi 'livetv\|tvcenter\|turnkey\|mediatek\|tv'; then rec FAIL "end state: LiveTV HDMI1" "last_channel=7 but top is '$top'"
    else rec PASS "end state: LiveTV HDMI1" "general_last_channel=7, top $top; prism_setup keys: ${keys:-none}; lock released at exit"; fi
}

# ---- the plan, in risk order ---------------------------------------------------------------------------------
ORDER="c2 c1 c3 c4 c5 c7 c8 c9 c10 c11 c12 c13 c16 c18 c19 c20 c21 c22 c23 c24 c26 c30 c37 c39 c40 n1 n2 n3 n4
c6 c14 c15 c17 c27 c29 c31 c32 c33 c34 c35 c36 c38 c41 c43
s2 c42a c42b c42c c42d c25a c25b c28 n6
c42e c42f c42g c42h c25 n5 c42 c44"
if [ -n "$ONLY" ]; then
    SEL=""; for c in $ORDER; do u=$(cid "$c" | tr a-z A-Z); case "$ONLY" in *,$u,*) SEL="$SEL $c";; esac; done
    ORDER="$SEL"
fi
TOTAL=$(echo $ORDER | wc -w | tr -d ' ')
[ "$TOTAL" -ge 1 ] || { echo "nothing to run"; exit 2; }

# ---- go ---------------------------------------------------------------------------------------------------------
timeout 15 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
[ "$(sh_ getprop sys.boot_completed)" = 1 ] || { echo "projector not reachable or not booted ($CHROMA_SERIAL)"; exit 2; }
"$LOCK" take "$NAME" && HAVE_LOCK=1

# safety first: temperatures before anything else (a missing reading is handled by check C2)
temps "start"; rc=$?
if [ $rc = 1 ]; then
    CUR=C2; rec FAIL "temperatures and fans" "$ABORT_REASON"
    skip_rest ""
    finish 3
fi

sh_ 'pm list packages' > "$OUT/raw/pm-list.txt"
for c in $ORDER; do
    IDX=$((IDX + 1)); CUR=$(cid "$c")
    bar "$CUR"
    "$c"
    if [ $((IDX % 5)) = 0 ]; then
        temps "after $CUR"; rc=$?
        if [ $rc = 2 ] && [ "$TEMP_NONE" -ge 3 ]; then ABORT_REASON="no AT+Temperature reading 3 times in a row"; rc=1; fi
        if [ $rc = 1 ]; then
            skip_rest "$c"; CUR=$(cid "$c"); rec FAIL "temperature guard" "$ABORT_REASON"
            finish 3
        fi
    fi
done
IDX=$TOTAL; bar done
temps "end"; rc=$?
if [ $rc = 1 ]; then CUR=C2; rec FAIL "temperature guard (end)" "$ABORT_REASON"; finish 3; fi
if [ "$NFAIL" = 0 ]; then finish 0; else finish 1; fi
