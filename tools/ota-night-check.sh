#!/bin/bash
# READ-ONLY check of the v8 install (OTA files, modes, device nodes, partitions): the "Tonight's checks" items 2-5, 7, 8
# of .superpowers/sdd/night-1217/v8-changes.md. One PASS / FAIL / INFO line per check, a summary at the end.
#
# usage: tools/ota-night-check.sh        (projector on, network ADB; root through "su 0", as on the userdebug build)
# Exit: 0 no FAIL, 1 at least one FAIL, 2 cannot start.
#
# Safety: only ls, stat, cat, find, grep, getprop, logcat -d, dmesg, dumpsys and command -v run on the device. Nothing is
# set, written, removed, started, stopped or pressed, and the network is not touched. Takes tools/device-lock.sh
# (holder ota-night). Test knobs (tools/tests/test_ota_night_check.py): OTACHECK_LOCK, ADB, CHROMA_SERIAL.

set -u
TOOLS=$(cd "$(dirname "$0")" && pwd)
. "$TOOLS/config.sh"
LOCK=${OTACHECK_LOCK:-$TOOLS/device-lock.sh}
PKG=org.prism.projector
NAME=ota-night

[ -n "${CHROMA_SERIAL:-}" ] || { echo "No projector address: set CHROMA_IP in chroma.conf"; exit 2; }
export ADB CHROMA_SERIAL
A="$ADB -s $CHROMA_SERIAL"

"$LOCK" take "$NAME" >/dev/null || exit 2
trap '"$LOCK" release "$NAME" >/dev/null' EXIT

NFAIL=0; NPASS=0; NINFO=0
pass() { NPASS=$((NPASS + 1)); echo "PASS  $1${2:+: $2}"; }
fail() { NFAIL=$((NFAIL + 1)); echo "FAIL  $1${2:+: $2}"; }
info() { NINFO=$((NINFO + 1)); echo "INFO  $1${2:+: $2}"; }

sh_() { timeout 60 $A shell "$@" 2>/dev/null | tr -d '\r'; }                  # as the shell user
rt()  { timeout 60 $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }       # as root; $1 must not hold a single quote

if ! sh_ "getprop sys.boot_completed" | grep -qx 1; then
    fail "projector answers and has booted" "getprop sys.boot_completed is not 1 ($CHROMA_SERIAL)"
    echo "Summary: $NPASS PASS, $NFAIL FAIL, $NINFO INFO"; exit 1
fi
if [ "$(rt 'id -u')" = 0 ]; then ROOT=1; pass "root through su 0"
else ROOT=0; fail "root through su 0" "not available: the /data/chroma, /dev and partition checks cannot be read"; fi

# ---- 2. /data/chroma modes ---------------------------------------------------------------------------------------
if [ $ROOT = 1 ]; then
    ls_=$(rt 'stat -c "%a %U:%G %F|%n" /data/chroma /data/chroma/* /data/chroma/.[!.]* /data/chroma/..?* 2>/dev/null')
    top=$(echo "$ls_" | grep '|/data/chroma$')
    if [ -z "$top" ]; then fail "/data/chroma exists"
    elif [ "${top%% *}" = 711 ]; then pass "/data/chroma mode 0711" "$top"
    else fail "/data/chroma mode 0711" "$top"; fi
    bad=""; n=0
    while IFS= read -r l; do
        [ -n "$l" ] || continue
        p=${l#*|}; [ "$p" = /data/chroma ] && continue
        mode=${l%% *}; rest=${l#* }; own=${rest%% *}; rest=${rest#* }; kind=${rest%%|*}
        case "$kind" in *symbolic*) continue;; esac
        n=$((n + 1))
        if [ "$p" = /data/chroma/ota ]; then
            [ "$mode" = 711 ] && [ "$own" = root:root ] && pass "/data/chroma/ota 0711 root" "$l" || fail "/data/chroma/ota 0711 root" "$l"
        elif [ "$kind" = directory ]; then
            [ "$mode" = 700 ] && [ "$own" = root:root ] || bad="$bad [$p $mode $own]"
        else   # plain files: no group/other write (bootok 0600, ...)
            case "$mode" in *[2367]?|*?[2367]) bad="$bad [$p $mode $own]";; esac
        fi
    done <<< "$ls_"
    echo "$ls_" | grep -q '|/data/chroma/ota$' || fail "/data/chroma/ota exists"
    [ -z "$bad" ] && pass "other /data/chroma children 0700 root (files not group/other-writable)" "$n entries" \
                  || fail "other /data/chroma children 0700 root" "$bad"
    fresh=$(rt 'find /data/chroma/probe /data/chroma/a16log -type f -mmin -5 2>/dev/null | head -3')
    have=$(rt 'ls -d /data/chroma/probe /data/chroma/a16log 2>/dev/null')
    dbg=$(sh_ "getprop ro.debuggable")
    if [ -n "$fresh" ]; then pass "probe / a16log still written (mtime under 5 min)" "$(echo "$fresh" | head -1)"
    elif [ -z "$have" ] && [ "$dbg" != 1 ]; then info "probe / a16log" "release build (ro.debuggable=$dbg): no crash logs expected"
    elif [ -z "$have" ]; then fail "probe / a16log still written" "folders missing on a debuggable build"
    else fail "probe / a16log still written" "no file under them changed in the last 5 minutes"; fi
fi

# ---- 3. chroma-ota binary and properties -------------------------------------------------------------------------
st=$(sh_ "stat -c '%a %U:%G' /system/bin/chroma-ota 2>&1")
case "$st" in 755\ *) pass "/system/bin/chroma-ota 0755" "$st";; *) fail "/system/bin/chroma-ota 0755" "${st:-missing}";; esac
v=$(sh_ "getprop ro.chroma.ota.serial"); [ "$v" = 1 ] && pass "ro.chroma.ota.serial = 1" || fail "ro.chroma.ota.serial = 1" "got '$v'"
v=$(sh_ "getprop ro.chroma.version"); [ "$v" = 1.0.0 ] && pass "ro.chroma.version = 1.0.0" || fail "ro.chroma.version = 1.0.0" "got '$v'"
v=$(sh_ "getprop sys.chroma.ota")
case "$v" in ""|idle) pass "sys.chroma.ota idle or empty" "'$v'";; *) fail "sys.chroma.ota idle or empty" "got '$v'";; esac

# ---- 4. incoming/ owned by Prism, status file --------------------------------------------------------------------
uid=$(sh_ "dumpsys package $PKG" | grep -o 'userId=[0-9]*' | head -1 | cut -d= -f2)
if [ -z "$uid" ]; then fail "Prism uid" "dumpsys package $PKG shows no userId"; fi
if [ $ROOT = 1 ]; then
    inc=$(rt 'stat -c "%u %a" /data/chroma/ota/incoming 2>&1')
    if [ -n "$uid" ] && [ "$inc" = "$uid 700" ]; then pass "ota/incoming owned by Prism uid $uid, 0700" "$inc"
    else fail "ota/incoming owned by Prism uid, 0700" "stat '$inc', Prism uid '${uid:-?}'"; fi
    s=$(rt 'stat -c "%a %s bytes" /data/chroma/ota/status 2>&1')
    case "$s" in [0-9]*) pass "ota/status present" "$s: $(rt 'head -c 120 /data/chroma/ota/status' | head -1)";; *) fail "ota/status present" "$s";; esac
    sl=$(rt 'head -c 120 /data/chroma/ota/status' | head -1)
    case "$sl" in
        INSTALL_INCOMPLETE*|ROLLBACK_INCOMPLETE*|"REFUSED "*" restart"|"REFUSED "*" boot_size")
            info "ota/status word" "$sl (parseable; a fresh install normally shows IDLE/INSTALLED)";;
        *) [ -n "$sl" ] && info "ota/status word" "$sl";;
    esac
    fb=$(rt 'stat -c "%a %U:%G" /data/chroma/ota/fallback 2>&1')
    fw=$(rt 'head -c 40 /data/chroma/ota/fallback 2>/dev/null' | head -1)
    case "$fb" in
        "644 root:root")
            case "$fw" in
                ok|check|bootcmd|bootok|boot_size|rollback_script|env) pass "ota/fallback 0644 root, word valid" "$fw";;
                *) fail "ota/fallback word" "unknown '$fw'";;
            esac
            case "$fw" in ok|"") ;; *) info "updates blocked: $fw" "a stage will refuse (a test stick may not install the fallback hook)";; esac;;
        [0-9]*) fail "ota/fallback 0644 root" "$fb, word '$fw'";;
        *) fail "ota/fallback exists" "${fb:-no answer}";;
    esac
    [ -n "$(rt 'ls -d /data/chroma/ota/rb-asks 2>/dev/null')" ] && info "ota/rb-asks present" "unexpected after a fresh install (the helper re-asked MBOOT for a rollback)"
    info "ota folder" "$(rt 'ls -ln /data/chroma/ota' | tr '\n' ';' | cut -c1-300)"
fi

# ---- 5. boot logs ------------------------------------------------------------------------------------------------
lc=$(timeout 90 $A logcat -d 2>/dev/null | tr -d '\r')
if echo "$lc" | grep -q 'ChromaProbe.*chroma-ota booted done'; then pass "chroma-ota booted ran" "ChromaProbe: chroma-ota booted done"
elif echo "$lc" | grep -q 'chroma-ota booted FAILED'; then fail "chroma-ota booted ran" "ChromaProbe logged: chroma-ota booted FAILED"
else fail "chroma-ota booted ran" "no 'chroma-ota booted done' line in logcat"; fi
errs=$(echo "$lc" | grep -i 'chroma-ota' | grep -iE 'fail|error|refused|cannot|denied|not found' | grep -v 'booted done' | head -5)
[ -z "$errs" ] && pass "no chroma-ota error lines in logcat" || fail "chroma-ota error lines in logcat" "$(echo "$errs" | tr '\n' ';')"
dm=$(rt 'dmesg 2>/dev/null | grep -i chroma-ota')
if [ $ROOT = 1 ]; then
    d_err=$(echo "$dm" | grep -iE 'fail|error|denied|not found|avc' | head -5)
    [ -z "$d_err" ] && pass "no chroma-ota error lines in dmesg" "${dm:+$(echo "$dm" | wc -l | tr -d ' ') chroma-ota lines}" \
                    || fail "chroma-ota error lines in dmesg" "$(echo "$d_err" | tr '\n' ';')"
    ol=$(rt 'tail -n 8 /data/chroma/ota/log 2>/dev/null')
    if [ -z "$ol" ]; then info "ota/log (the helper's own log)" "empty or absent"
    elif echo "$ol" | grep -q 'FAILED'; then fail "ota/log has no FAILED line" "$(echo "$ol" | grep FAILED | tail -2 | tr '\n' ';')"
    else pass "ota/log has no FAILED line (last 8 lines)"; fi
    [ -n "$ol" ] && info "ota/log tail" "$(echo "$ol" | tail -3 | tr '\n' ';')"
fi
bc=$(sh_ "getprop sys.boot_completed"); [ "$bc" = 1 ] && pass "sys.boot_completed = 1 (nothing waits at boot-completed)" || fail "sys.boot_completed = 1" "got '$bc'"

# ---- 7. device files and Prism's drmrpc group --------------------------------------------------------------------
if [ $ROOT = 1 ]; then
    mk=$(rt 'stat -c "%a %U:%G %g %n" /dev/mik/* 2>/dev/null')
    nmk=$(echo "$mk" | grep -c .)
    badmk=$(echo "$mk" | grep . | grep -v '^660 system:drmrpc ' | head -4)
    if [ "$nmk" -eq 0 ]; then fail "/dev/mik/* 0660 system:drmrpc" "no device files found"
    elif [ -n "$badmk" ]; then fail "/dev/mik/* 0660 system:drmrpc" "$(echo "$badmk" | tr '\n' ';')"
    else pass "/dev/mik/* 0660 system:drmrpc" "$nmk files"; fi
    gid=$(echo "$mk" | grep . | head -1 | cut -d' ' -f3)
else gid=""; fi
gids=$(sh_ "dumpsys package $PKG" | grep -o 'gids=\[[0-9, ]*\]' | head -1)
if [ -n "$gid" ] && echo "$gids" | grep -qE "[\[ ]$gid[],]"; then pass "Prism has the drmrpc group" "gid $gid in $gids"
elif [ -z "$gid" ] && echo "$gids" | grep -qE '[\[ ]1026[],]'; then pass "Prism has the drmrpc group" "gid 1026 in $gids"
else fail "Prism has the drmrpc group" "gids '${gids:-none}', drmrpc gid '${gid:-1026?}'"; fi

# ---- 8. 3rd_rw partition and /data features ----------------------------------------------------------------------
if [ $ROOT = 1 ]; then
    pn=$(rt 'grep -H PARTNAME=3rd_rw /sys/class/block/*/uevent 2>/dev/null')
    if [ -n "$pn" ]; then
        f=${pn%%:*}; dev=$(echo "$f" | awk -F/ '{print $(NF-1)}')
        pass "3rd_rw partition PARTNAME=3rd_rw" "$dev ($f)"
        info "3rd_rw uevent" "$(rt "cat $f" | tr '\n' ' ')"
    else fail "3rd_rw partition PARTNAME=3rd_rw" "no /sys/class/block/*/uevent has it"; fi
    dd_=$(rt 'grep " /data " /proc/mounts | head -1' | cut -d' ' -f1)
    out=""
    if [ -n "$(rt 'command -v tune2fs')" ] && [ -n "$dd_" ]; then out=$(rt "tune2fs -l $dd_ 2>/dev/null | grep -i features"); src=tune2fs
    elif [ -n "$(rt 'command -v dumpe2fs')" ] && [ -n "$dd_" ]; then out=$(rt "dumpe2fs -h $dd_ 2>/dev/null | grep -i features"); src=dumpe2fs; fi
    if [ -n "$out" ]; then
        echo "$out" | grep -q inline_data && info "/data ext4 inline_data" "ON ($src, $dd_)" || info "/data ext4 inline_data" "off ($src, $dd_): $(echo "$out" | head -1 | cut -c1-200)"
    else
        op=$(rt 'grep -H . /proc/fs/ext4/*/options 2>/dev/null')
        if [ -n "$op" ]; then
            echo "$op" | grep -q inline_data && info "/data ext4 inline_data" "listed in /proc/fs/ext4/*/options" \
                || info "/data ext4 inline_data" "not listed in /proc/fs/ext4/*/options (mount options only: not conclusive; /data is ${dd_:-unknown})"
        else info "/data ext4 inline_data" "cannot read: no tune2fs, dumpe2fs or /proc/fs/ext4/*/options"; fi
    fi
fi

echo "Summary: $NPASS PASS, $NFAIL FAIL, $NINFO INFO"
[ "$NFAIL" -eq 0 ]
