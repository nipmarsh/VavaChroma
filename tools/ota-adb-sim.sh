#!/bin/bash
# Over-the-air update, simulated by ADB: puts a test release into /data/chroma/ota/incoming/ exactly as Prism's
# download leaves it (the five files and READY, owned by Prism's uid, 0600), then rings the root helper through the
# same doorbell Prism uses (incoming/REQUEST, Prism's uid, 0600, then sys.chroma.ota). Nothing else is driven: every
# check, the rollback copy, MTKUpgrade.bin, the MPOOL env and the restart are chroma-ota's own (tools/ota/chroma-ota.c).
# Test builds only (userdebug, root through "su 0"). Runbook: .superpowers/sdd/night-1217/ota-adb-sim.md
#
#   tools/ota-adb-sim.sh --check     read-only preflight (what a stage would need)
#   tools/ota-adb-sim.sh             preflight, build + sign the test release, push it, ring "stage", wait STAGED
#   tools/ota-adb-sim.sh --apply     cool down (as Prism: fans held at 100 %, wait for Blue <= 58 and Cw <= 62 on
#                                    3 readings in a row, at most 5 min), ring "apply" (the helper arms MBOOT's OAD
#                                    update and restarts), watch the install and the start, then the result checks
#                                    (--no-cool: no cool-down, emergencies only)
#   tools/ota-adb-sim.sh --result    read-only result checks (after the 1st and after the 2nd start)
#   tools/ota-adb-sim.sh --clear     ring "clear" (Prism's clear: empties incoming/, drops staged/ + rollback/ when
#                                    no install is pending)
#   tools/ota-adb-sim.sh --probe     MBOOT probe before the retest (review C1): arms MBOOT's internal update with
#                                    tools/ota/mboot-probe.txt (no partition write; the new script end: saveenv,
#                                    reset), restarts, waits for Android, then --probe-result
#   tools/ota-adb-sim.sh --probe-result  full env diff before/after, pass rule chroma_probe=r, and on a pass
#                                    the clean-up (probe file, chroma_armed back, the probe's keys removed)
#   tools/ota-adb-sim.sh --probe-cleanup  only with the lock kept by the 2026-12-18 01:57 probe and its exact env:
#                                    removes chroma_probe_env and UpgradeImage (one save), then releases the lock
# Options: --system IMG (default $CHROMA_IMAGES/system-v10.img)   --boot IMG (boot image to install; default: the
#   boot the v9 stick installed, $CHROMA_IMAGES/usb-v9-log3/img/boot.img)   --running-boot IMG (the boot on the
#   projector now, checked by sha256; same default)   --work DIR (default $CHROMA_DATA/ota-sim/<system name>)
#   --bump VERSION SERIAL (same length as the image's values; default: serial = installed + 1, last version number + 1)
#   --bind-test-trust (stage: the running image's ota-pub.bin is the fixtures' key, whose private half was deleted,
#   and/or its ota-rollback.bin does not fit the running boot: bind-mount a throwaway test key and a fitting rollback
#   script over the two /system/etc/chroma files until the next restart; see the runbook; implies --bind-test-helper)
#   --bind-test-helper (the running image's /system/bin/chroma-ota is older than the prebuilt one, e.g. v9's, which
#   refuses the new script ends: bind-mount tools/aosp/device/chroma/prebuilt/chroma-ota over it until the next
#   restart. The stage then settles what an older run left (status APPLYING, pending, armed, staged/, rollback/) with
#   the new helper's own "booted" (its start-time result) and a clear, before it stages)
#
# Safety: never writes MBOOT, partitions, keys or factory data itself; the MPOOL env is only read. Device writes:
# /data/local/tmp/chroma-ota-sim (push), the move into incoming/, READY and REQUEST, sys.chroma.ota, and with
# --bind-test-trust / --bind-test-helper up to three bind mounts (gone at the next restart), and the bound helper's own
# "booted" + clear when an earlier run left files, and before --apply's restart Prism's fan hold (app_process as root:
# MonitorService's fans 2 and 4 raised to 100 % through IFanService.setFanSpeed, never lowered, given back on a stop
# before the restart; never AT+SetFan, laser current, power or factory calls). Stops at the first failure with one
# "STOP" line. Takes tools/device-lock.sh (holder ota-sim) and refuses when another holder has it.
# Test knobs (tools/tests/test_ota_adb_sim.py): ADB, CHROMA_SERIAL, OTASIM_LOCK, OTASIM_POLL, OTASIM_STAGE_LIMIT,
# OTASIM_APPLY_LIMIT, OTASIM_COOL_MAX (the cool-down's limit, s), OTASIM_KEYDIR, OTASIM_HELPER (the prebuilt
# chroma-ota to bind), OTASIM_MBOOT_ENV (the env tool, tools/mboot-env.py), OTASIM_PROBE_LIMIT, OTASIM_PROBE_TXT (probe
# script variant).
export LC_ALL=C   # logcat holds bytes that are not UTF-8: tr/grep in a UTF-8 locale stop on them (2026-12-18)

set -u
TOOLS=$(cd "$(dirname "$0")" && pwd)
. "$TOOLS/config.sh"
LOCK=${OTASIM_LOCK:-$TOOLS/device-lock.sh}
NAME=ota-sim
PKG=org.prism.projector
POLL=${OTASIM_POLL:-2}
STAGE_LIMIT=${OTASIM_STAGE_LIMIT:-2400}     # s: hash 1.8 GB twice + copy the running system (eMMC)
APPLY_LIMIT=${OTASIM_APPLY_LIMIT:-3000}     # s: MBOOT writes boot + 1.8 GB system, then Android starts
OTA=/data/chroma/ota
INC=$OTA/incoming
R=/data/local/tmp/chroma-ota-sim            # push target (shell's); the files are then moved (same /data)
T=/data/local/tmp/chroma-ota-trust          # root-owned sources of the --bind-test-trust / -helper mounts
ETC=/system/etc/chroma
BIN=/system/bin/chroma-ota
BYNAME=/dev/block/platform/mstar_mci.0/by-name
SYSTEM_SIZE=1887436800                      # OTA_SYSTEM_SIZE / OtaSpace.SYSTEM
BOOT_MAX=33554432                           # OtaSpace.BOOT_MAX
MARGIN=524288000                            # OtaSpace.MARGIN / chroma-ota MARGIN
RB_DEFAULT_BOOT=15216640                    # boot size tools/ota/ota-rollback.bin is built for (boot-release.img)
TEMP_CW_LIMIT=68; TEMP_LIMIT=64             # tools/watch-fans.py LIMITS / DEFAULT_LIMIT
# cool-down before the apply's restart (user decision 2026-12-18), Prism's core/CoolDown.java values
COOL_FAN=100                                # CoolDown.FAN_PERCENT: full speed (user decision 2026-12-19, was 75)
COOL_BLUE=58; COOL_CW=62; COOL_READINGS=3   # CoolDown.BLUE_MAX / CW_MAX / READINGS
COOL_FRESH=15                               # CoolDown.FRESH_MS: two readings further apart are not "in a row"
COOL_DECIDE=16                              # CoolDown.DECIDE_MS: no answer by then: the fans go up
COOL_MAX=${OTASIM_COOL_MAX:-300}            # CoolDown.MAX_MS: then the restart goes ahead anyway
COOL_HOLD=/data/local/tmp/chroma-cool       # the fan hold's log (.log) and its stop file (.stop)
COOL_HELD=0                                 # 1 while the fan hold runs and no restart is armed
SELABEL=u:object_r:system_data_file:s0      # what Prism's files in incoming/ get (the folder's label)

MODE=stage; SYSTEM=""; BOOT=""; RUNBOOT=""; WORK=""; BUMP_V=""; BUMP_S=""; BIND=0; BINDH=0; NOCOOL=0
while [ $# -gt 0 ]; do
    case "$1" in
        --check) MODE=check;; --apply) MODE=apply;; --result) MODE=result;; --clear) MODE=clear;; --probe) MODE=probe;; --probe-result) MODE=probe_result;; --probe-cleanup) MODE=probe_cleanup;;
        --system) SYSTEM=$2; shift;; --boot) BOOT=$2; shift;; --running-boot) RUNBOOT=$2; shift;;
        --work) WORK=$2; shift;; --bump) BUMP_V=$2; BUMP_S=$3; shift 2;; --bind-test-trust) BIND=1; BINDH=1;; --bind-test-helper) BINDH=1;;
        --no-cool) NOCOOL=1;;
        -h|--help) sed -n '2,46p' "$0"; exit 0;;
        *) echo "STOP  unknown argument $1 (--help)"; exit 2;;
    esac
    shift
done

# ---------------------------------------------------------------------------------------------- output, bar
stop() { endbar; echo "STOP  $*"; probe_hold; exit 1; }
# probe modes: a STOP or FAIL keeps the device lock (holder ota-sim, released by a later passing --probe-result), so
# no other night job restarts the projector into a probe left armed (re-review I-P2)
KEEP_LOCK=0
probe_hold() {
    case "$MODE" in probe|probe_result|probe_cleanup) ;; *) return;; esac
    KEEP_LOCK=1
    echo "PROBE FAILED: no device work until the user is back (device lock kept by ota-sim)"
}
ok()   { endbar; echo "OK    $*"; }
info() { endbar; echo "INFO  $*"; }
NFAIL=0
pass() { endbar; echo "PASS  $1${2:+: $2}"; }
fail() { endbar; NFAIL=$((NFAIL + 1)); echo "FAIL  $1${2:+: $2}"; }
BAR=0
endbar() { [ $BAR = 1 ] && printf '\r\033[K' >&2; BAR=0; }
rep() { [ "$2" -gt 0 ] && printf "%$2s" "" | tr ' ' "$1"; }
mb() { local n=$(( $1 / 1048576 )) s=""; while [ $n -ge 1000 ]; do s=$(printf ',%03d' $((n % 1000)))$s; n=$((n / 1000)); done; echo "$n$s"; }
# one line, redrawn in place, cut to the terminal width read at every call: bar DONE TOTAL AMOUNT LABEL
bar() {
    [ -t 2 ] || return 0
    local d=$1 t=$2 amount=$3 label=$4 cols pct w fill line
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    if [ "$t" -gt 0 ]; then pct=$((d * 100 / t)); else pct=0; fi
    [ $pct -gt 100 ] && pct=100
    w=$((cols - ${#amount} - ${#label} - 10)); [ $w -gt 40 ] && w=40; [ $w -lt 10 ] && w=10
    fill=$((w * pct / 100))
    line="[$(rep '#' $fill)$(rep . $((w - fill)))] $(printf '%3d' $pct)%  $amount  $label"
    printf '\r\033[K%s' "${line:0:$((cols - 1))}" >&2
    BAR=1
}
bar_mb() { bar "$1" "$2" "$(mb "$1") / $(mb "$2") MB" "$3"; }
mmss() { printf '%d:%02d' $(($1 / 60)) $(($1 % 60)); }
bar_t() { bar "$1" "$2" "$(mmss "$1") / $(mmss "$2")" "$3"; }

# ---------------------------------------------------------------------------------------------- device access
[ -n "${CHROMA_SERIAL:-}" ] || { echo "STOP  no projector address: set CHROMA_IP in chroma.conf"; exit 2; }
export ADB CHROMA_SERIAL
A="$ADB -s $CHROMA_SERIAL"
sh_() { timeout 30 $A shell "$@" 2>/dev/null | tr -d '\r'; }
rt()  { timeout "${2:-60}" $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }    # $1 holds no single quote

# Everything the checks read, in one root call: KEY=VALUE lines (env_* from the MPOOL env, read only, as clean_oad)
facts() {
    FACTS=$(rt "echo SIMFACTS=1
echo boot=\$(getprop sys.boot_completed)
echo uid0=\$(id -u)
echo debuggable=\$(getprop ro.debuggable)
echo serial=\$(getprop ro.chroma.ota.serial)
echo version=\$(getprop ro.chroma.version)
echo prop=\$(getprop sys.chroma.ota)
echo svc_stage=\$(getprop init.svc.chroma-ota-stage)
echo svc_apply=\$(getprop init.svc.chroma-ota-apply)
echo svc_clear=\$(getprop init.svc.chroma-ota-clear)
echo helper=\$(stat -c %a $BIN 2>/dev/null)
echo ota_bin=\$(sha256sum /proc/1/root$BIN 2>/dev/null | cut -d\" \" -f1)
echo ota_bin_mnt=\$(grep -c \" $BIN \" /proc/1/mounts)
echo ota_bin_label=\$(ls -Z $BIN 2>/dev/null | cut -d\" \" -f1)
echo selinux=\$(getenforce 2>/dev/null)
echo inc=\$(stat -c \"%u %a\" $INC 2>/dev/null)
echo inc_files=\$(ls -A $INC 2>/dev/null | tr \"\\n\" \" \")
echo ota_files=\$(ls -A $OTA 2>/dev/null | tr \"\\n\" \" \")
echo status=\$(head -n 1 $OTA/status 2>/dev/null)
echo fallback=\$(head -n 1 $OTA/fallback 2>/dev/null)
echo upgrade_files=\$(ls -A /data/vendor/3rd_rw/upgrade 2>/dev/null | tr \"\\n\" \" \")
echo df=\$(df /data | tail -n 1)
echo bootok=\$(head -c 1 /data/chroma/bootok 2>/dev/null)
echo pub=\$(sha256sum /proc/1/root$ETC/ota-pub.bin 2>/dev/null | cut -d\" \" -f1)
echo rb=\$(sha256sum /proc/1/root$ETC/ota-rollback.bin 2>/dev/null | cut -d\" \" -f1)
dd if=$BYNAME/MPOOL bs=65536 skip=46 count=1 2>/dev/null | tr \"\\000\" \"\\n\" | grep -E \"^(chroma_(armed|fail|cid|ota|restore|probe|probe_env)|upgrade_mode|MstarUpgrade_complete|OadUpgradeStatus|UpgradeImage)=\" | sed \"s/^/env_/\"
dd if=$BYNAME/MPOOL bs=65536 skip=46 count=1 2>/dev/null | tr \"\\000\" \"\\n\" | grep -E \"^bootcmd=\" | cut -c1-40 | sed \"s/^/env_/\"")
    echo "$FACTS" | grep -q '^SIMFACTS=1' || stop "no answer from the projector as root ($CHROMA_SERIAL): is it on, on network ADB, a test build?"
}
f() { echo "$FACTS" | grep -m1 "^$1=" | cut -d= -f2-; }
log_tail() { rt "tail -n ${1:-8} $OTA/log 2>/dev/null" | sed 's/^/      log: /'; }

temps() {   # live AT+Temperature under tools/watch-fans.py's limits
    local line t k v bad=""
    line=$(timeout 30 $A logcat -d -b main -t 5000 2>/dev/null | tr -d '\r' | grep -o 'AT+Temperature#[A-Za-z0-9:,-]*' | tail -n 1)
    [ -n "$line" ] || { TEMPS_OK=0; TEMPS="no AT+Temperature line in the last 5000 main-log lines"; return; }
    for t in $(echo "${line#*#}" | tr ',' ' '); do
        k=${t%%:*}; v=${t#*:}
        case "$v" in ''|*[!0-9-]*) continue;; esac
        if [ "$k" = NtcCw1 ]; then [ "$v" -ge $TEMP_CW_LIMIT ] && bad="$bad $k=$v(>=$TEMP_CW_LIMIT)"
        else [ "$v" -ge $TEMP_LIMIT ] && bad="$bad $k=$v(>=$TEMP_LIMIT)"; fi
    done
    TEMPS=${line#*#}
    [ -z "$bad" ] && TEMPS_OK=1 || { TEMPS_OK=0; TEMPS="over the limit:$bad ($TEMPS)"; }
}

# ---------------------------------------------------------------------------------------------- cool-down
# The newest reading MonitorService asked for (the HAL's "PostEvent_GetGeneralInfo AT+Temperature#..." line, one per
# reading): CR_MS (device time, ms; empty when none), CR_CW, CR_BLUE (empty when missing)
cool_reading() {
    local line ts f
    CR_MS=""; CR_CW=""; CR_BLUE=""
    line=$(timeout 30 $A logcat -d -b main -v epoch -t 2000 2>/dev/null | tr -d '\r' | grep 'PostEvent_GetGeneralInfo AT+Temperature#' | tail -n 1)
    [ -n "$line" ] || return 0
    ts=$(echo "$line" | awk '{print $1}')
    case "$ts" in *.*) ;; *) return 0;; esac
    CR_MS=$(( ${ts%.*} * 1000 + 10#${ts#*.} ))
    for f in $(echo "${line##*#}" | tr ',' ' '); do
        case "$f" in
            NtcCw1:*) CR_CW=${f#*:};; NtcBlueLaser1:*) CR_BLUE=${f#*:};;
        esac
    done
    case "$CR_CW" in ''|*[!0-9]*) CR_CW="";; esac         # -99 (sensor error) or missing: never cool
    case "$CR_BLUE" in ''|*[!0-9]*) CR_BLUE="";; esac
}
# 0..100: how far NOW came down from FROM toward MAX (CoolDown.towards)
towards() {
    local from=$1 now=$2 max=$3
    [ "$now" -le "$max" ] && { echo 100; return; }
    { [ "$from" -le "$max" ] || [ "$now" -ge "$from" ]; } && { echo 0; return; }
    echo $(( (from - now) * 100 / (from - max) ))
}
# Prism's fan hold, as root through app_process (HardwareGuard.main cool-hold): MonitorService's fans 2 and 4 at
# COOL_FAN through IFanService.setFanSpeed (never lowered), given back to VAVA's value when the stop file appears or
# after its own limit; the restart ends it earlier (MBOOT sets the fans again at every start).
cool_hold() {
    local out
    out=$(rt "rm -f $COOL_HOLD.stop; CLASSPATH=\$(pm path $PKG | cut -d: -f2) nohup app_process /system/bin org.prism.projector.HardwareGuard cool-hold $((COOL_MAX + 300)) $COOL_HOLD.stop > $COOL_HOLD.log 2>&1 < /dev/null & echo HOLDING")
    if [ "$out" = HOLDING ]; then
        COOL_HELD=1; info "fans held at $COOL_FAN % (Prism's fan hold; log $COOL_HOLD.log)"
    else
        info "Prism's fan hold did not start: cooling wait only, fans under VAVA's control"
    fi
}
cool_release() {   # the cool-down ended without an armed restart: the hold gives the fans back
    [ "$COOL_HELD" = 1 ] || return 0
    COOL_HELD=0
    rt "touch $COOL_HOLD.stop" 20 >/dev/null
    echo "INFO  fans given back to VAVA's control"
}
# Waits until the projector is cool (CoolDown): Blue <= COOL_BLUE and Cw <= COOL_CW on COOL_READINGS new readings in
# a row (each at most COOL_FRESH s after the one before), at most COOL_MAX s, then goes ahead anyway. Already cool on
# the first readings: no fan change. One-line bar: the worse sensor's way down (or the time, if further).
cool_down() {
    if [ $NOCOOL = 1 ]; then info "--no-cool: no cool-down before the restart"; return 0; fi
    local t0=$SECONDS el last="" streak=0 held=0 fromb=-1 fromc=-1 pct=0 ph pt cool
    while :; do
        el=$((SECONDS - t0))
        cool_reading
        if [ -n "$CR_MS" ] && [ "$CR_MS" != "$last" ]; then
            cool=0
            [ -n "$CR_CW" ] && [ -n "$CR_BLUE" ] && [ "$CR_BLUE" -le $COOL_BLUE ] && [ "$CR_CW" -le $COOL_CW ] && cool=1
            if [ $cool = 1 ]; then
                if [ -n "$last" ] && [ $((CR_MS - last)) -le $((COOL_FRESH * 1000)) ]; then streak=$((streak + 1)); else streak=1; fi
            else
                streak=0
            fi
            last=$CR_MS
            [ -n "$CR_BLUE" ] && [ "$CR_BLUE" -gt $fromb ] && fromb=$CR_BLUE
            [ -n "$CR_CW" ] && [ "$CR_CW" -gt $fromc ] && fromc=$CR_CW
        fi
        if [ $streak -ge $COOL_READINGS ]; then
            endbar; ok "cool after $(mmss $el): Blue $CR_BLUE <= $COOL_BLUE, Cw $CR_CW <= $COOL_CW on $COOL_READINGS readings in a row"
            return 0
        fi
        if [ $held = 0 ] && { { [ -n "$last" ] && [ $streak = 0 ]; } || [ $el -ge $COOL_DECIDE ]; }; then
            held=1; endbar; cool_hold
        fi
        if [ $el -ge $COOL_MAX ]; then
            endbar; info "not cool after $(mmss $COOL_MAX) (Blue ${CR_BLUE:-?}, Cw ${CR_CW:-?}): going ahead anyway"
            return 0
        fi
        pt=$((el * 100 / (COOL_MAX > 0 ? COOL_MAX : 1)))
        ph=0
        if [ -n "$CR_BLUE" ] && [ -n "$CR_CW" ]; then
            ph=$(towards $fromb "$CR_BLUE" $COOL_BLUE); local pc; pc=$(towards $fromc "$CR_CW" $COOL_CW)
            [ "$pc" -lt "$ph" ] && ph=$pc
        fi
        [ $pt -gt $ph ] && ph=$pt; [ $ph -gt 99 ] && ph=99; [ $ph -gt $pct ] && pct=$ph
        bar $pct 100 "$(mmss $el) / $(mmss $COOL_MAX)" "cooling: Blue ${CR_BLUE:-?}/$COOL_BLUE Cw ${CR_CW:-?}/$COOL_CW, readings $streak/$COOL_READINGS"
        sleep "$POLL"
    done
}

# ---------------------------------------------------------------------------------------------- host side
realp() { python3 -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' "$1"; }
sha_host() { shasum -a 256 "$1" | cut -d' ' -f1; }
size_of() { stat -f %z "$1" 2>/dev/null || stat -c %s "$1"; }
mtime_of() { stat -f %m "$1" 2>/dev/null || stat -c %Y "$1"; }

STICK_BOOT=$CHROMA_IMAGES/usb-v9-log3/img/boot.img
[ -n "$SYSTEM" ] || SYSTEM=$CHROMA_IMAGES/system-v10.img
[ -n "$RUNBOOT" ] || RUNBOOT=$STICK_BOOT
[ -n "$BOOT" ] || BOOT=$RUNBOOT
[ -e "$RUNBOOT" ] && RUNBOOT=$(realp "$RUNBOOT")
[ -e "$BOOT" ] && BOOT=$(realp "$BOOT")
[ -n "$WORK" ] || WORK=$CHROMA_DATA/ota-sim/$(basename "$SYSTEM" .img)
KEYDIR=${OTASIM_KEYDIR:-$CHROMA_DATA/ota-sim-testkey}
case "$(realp "$KEYDIR")" in *chroma-keys*) echo "STOP  $KEYDIR: the user's key folder is never used; throwaway test keys only"; exit 2;; esac
REL=$WORK/release

# image props: exactly one build.prop line each (serial, version), ro.build.type all the same
image_props() {
    python3 - "$1" <<'PY'
import mmap, re, sys
with open(sys.argv[1], 'rb') as fh:
    m = mmap.mmap(fh.fileno(), 0, access=mmap.ACCESS_READ)
    out = {}
    for key, pat in (('serial', rb'\nro\.chroma\.ota\.serial=([^\n]*)\n'), ('version', rb'\nro\.chroma\.version=([^\n]*)\n'),
                     ('type', rb'\nro\.build\.type=([^\n]*)\n')):
        vals = [x.group(1).decode('latin-1') for x in re.finditer(pat, m)]
        if not vals or (key != 'type' and len(vals) != 1) or len(set(vals)) != 1:
            print(f'error={key}: {len(vals)} build.prop lines {sorted(set(vals))}')
            sys.exit(0)
        out[key] = vals[0]
    for k, v in out.items():
        print(f'{k}={v}')
PY
}

# copy SRC to DST padded with zeros to the system partition size, build.prop serial/version replaced in place (same
# length, each line found exactly once); a one-line bar on stderr
pad_patch() {
    python3 - "$1" "$2" "$SYSTEM_SIZE" "$3" "$4" "$5" "$6" <<'PY'
import mmap, os, shutil, sys
src, dst, size, old_s, new_s, old_v, new_v = sys.argv[1], sys.argv[2], int(sys.argv[3]), *sys.argv[4:8]
pairs = [(f'\nro.chroma.ota.serial={old_s}\n'.encode(), f'\nro.chroma.ota.serial={new_s}\n'.encode()),
         (f'\nro.chroma.version={old_v}\n'.encode(), f'\nro.chroma.version={new_v}\n'.encode())]
offs = []
with open(src, 'rb') as fh:
    m = mmap.mmap(fh.fileno(), 0, access=mmap.ACCESS_READ)
    for old, new in pairs:
        if len(old) != len(new):
            sys.exit(f'pad: {old!r} -> {new!r}: not the same length')
        i = m.find(old)
        if old != new and (i < 0 or m.find(old, i + 1) >= 0):
            sys.exit(f'pad: {old!r} not found exactly once')
        offs.append(i)
    total = len(m)
if total > size:
    sys.exit(f'pad: image is {total} bytes, over the {size}-byte partition')
tmp = dst + '.tmp'
done = 0
tty = sys.stderr.isatty()
with open(src, 'rb') as i, open(tmp, 'wb') as o:
    while True:
        b = i.read(8 << 20)
        if not b:
            break
        o.write(b)
        done += len(b)
        if tty:
            cols = shutil.get_terminal_size((80, 24)).columns
            pct = 100 * done // total
            amt = f' {done >> 20:,} / {total >> 20:,} MB  padded copy'
            w = max(10, min(40, cols - len(amt) - 10))
            sys.stderr.write(f"\r\033[K[{'#' * (w * pct // 100)}{'.' * (w - w * pct // 100)}] {pct:3d}%{amt}"[:cols - 1])
            sys.stderr.flush()
    for (old, new), off in zip(pairs, offs):
        if old != new:
            o.seek(off)
            o.write(new)
    o.truncate(size)
if tty:
    sys.stderr.write('\r\033[K')
with open(tmp, 'rb') as fh:
    m = mmap.mmap(fh.fileno(), 0, access=mmap.ACCESS_READ)
    for old, new in pairs:
        if m.find(new) < 0 or m.find(new, m.find(new) + 1) >= 0:
            sys.exit(f'pad: {new!r} not exactly once in the copy')
os.replace(tmp, dst)
PY
}

json_get() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$REL/ota.json" "$1"; }

# ---------------------------------------------------------------------------------------------- lock
holder=$("$LOCK" who 2>/dev/null | head -n 1)
case "$MODE/$holder" in
    probe_cleanup/"$NAME "*) ;;
    probe_cleanup/*) echo "STOP  --probe-cleanup needs the device lock kept by ota-sim (the failed probe's), not '${holder:-free}'"; exit 1;;
esac
case "$holder" in
    ""|free) "$LOCK" take "$NAME" >/dev/null || { echo "STOP  device lock not taken"; exit 1; };;
    # still held by ota-sim: kept by a failed probe (I-P2); only --probe-result may look again, nothing else runs
    "$NAME "*) [ "$MODE" = probe_result ] || [ "$MODE" = probe_cleanup ] || { echo "STOP  device lock kept by ota-sim since '$holder' (PROBE FAILED: no device work until the user is back; only --probe-result)"; exit 1; };;
    *) echo "STOP  projector busy: device lock held by '$holder' (tools/device-lock.sh who)"; exit 1;;
esac
trap 'endbar; cool_release; [ $KEEP_LOCK = 1 ] || "$LOCK" release "$NAME" >/dev/null' EXIT

# ---------------------------------------------------------------------------------------------- preflight
# common: booted, root, test build, helper present, nothing running, no MBOOT update armed, temperatures
preflight_common() {
    facts
    [ "$(f boot)" = 1 ] || stop "sys.boot_completed is not 1"
    [ "$(f uid0)" = 0 ] || stop "no root through su 0 (a release build cannot run this simulation)"
    [ "$(f debuggable)" = 1 ] || stop "ro.debuggable is not 1: test builds only"
    case "$(f serial)" in ''|*[!0-9]*) stop "ro.chroma.ota.serial is '$(f serial)' (an image before v8 has no OTA helper)";; esac
    [ "$(f helper)" = 755 ] || stop "/system/bin/chroma-ota missing or not 0755 ('$(f helper)')"
    case "$(f prop)" in ""|idle) ;; *) stop "sys.chroma.ota is '$(f prop)': a ring is in progress";; esac
    local sv
    for sv in stage apply clear; do
        [ "$(f svc_$sv)" = running ] && stop "chroma-ota-$sv is running"
    done
    PUID=$(sh_ "dumpsys package $PKG" | grep -o 'userId=[0-9]*' | head -n 1 | cut -d= -f2)
    [ -n "$PUID" ] || stop "Prism's uid not found (dumpsys package $PKG)"
    [ "$(f inc)" = "$PUID 700" ] || stop "$INC is '$(f inc)', not Prism's uid $PUID 0700 (the helper makes it at each start)"
    case "$(f env_bootcmd)" in "run chroma_check; "*) ;; *) stop "the boot fallback is not installed (bootcmd '$(f env_bootcmd)')";; esac
    case "$(f env_chroma_restore)" in ota-rb-start|ota-rb-boot|ota-rb-system) stop "a rollback never finished (chroma_restore=$(f env_chroma_restore))";; esac
    temps
    [ $TEMPS_OK = 1 ] || stop "temperatures: $TEMPS"
    ok "projector $CHROMA_SERIAL: v$(f version) serial $(f serial), Prism uid $PUID, temps $TEMPS"
    local cf=$(f env_chroma_fail) cid=$(f env_chroma_cid) tok=$(f bootok) want=""
    case "$cid" in 61) want=a;; 62) want=b;; 63) want=c;; 64) want=d;; 65) want=e;; esac
    CHROMA_FAIL_OK=1
    if [ -n "$cf" ] && ! { [ "$cf" = x ] && [ -n "$want" ] && [ "$tok" = "$want" ]; }; then CHROMA_FAIL_OK=0; fi
}

running_boot_check() {   # the boot partition starts with exactly RUNBOOT (sha256 of its first size bytes)
    [ -f "$RUNBOOT" ] || stop "running boot image $RUNBOOT not found (--running-boot)"
    RB_RUN_SIZE=$(size_of "$RUNBOOT")
    local dev host
    dev=$(rt "head -c $RB_RUN_SIZE $BYNAME/boot | sha256sum" | cut -d' ' -f1)
    host=$(sha_host "$RUNBOOT")
    [ -n "$dev" ] && [ "$dev" = "$host" ] || stop "the projector's boot partition is not $RUNBOOT (sha256 ${dev:-none} vs $host): pass --running-boot"
    ok "running boot = $(basename "$RUNBOOT") ($RB_RUN_SIZE bytes)"
}

space_check() {   # Prism's OtaSpace.missing: both gz, both raw images, the rollback copy (SYSTEM + BOOT_MAX), margin
    local gz=$1 raw=$2 free_kb need
    free_kb=$(f df | awk '{print $4}')
    case "$free_kb" in ''|*[!0-9]*) stop "free space on /data unreadable ('$(f df)')";; esac
    need=$((gz + raw + SYSTEM_SIZE + BOOT_MAX + MARGIN))
    [ $((free_kb * 1024)) -ge $need ] || stop "/data has $(mb $((free_kb * 1024))) MB free, the update needs $(mb $need) MB"
    ok "/data free $(mb $((free_kb * 1024))) MB >= $(mb $need) MB needed"
}

# ---------------------------------------------------------------------------------------------- helper doorbell
# exactly AboutUpdateActivity.request(): REQUEST.tmp (Prism's uid, 0600), renamed to REQUEST, then the property
ring() {
    local cmd=$1 out
    out=$(rt "rm -f $INC/REQUEST.tmp && printf \"$cmd\\n\" > $INC/REQUEST.tmp && chown $PUID:$PUID $INC/REQUEST.tmp && chmod 600 $INC/REQUEST.tmp && (chcon $SELABEL $INC/REQUEST.tmp 2>/dev/null; true) && mv $INC/REQUEST.tmp $INC/REQUEST && setprop sys.chroma.ota $cmd && echo RUNG")
    [ "$out" = RUNG ] || stop "ring $cmd failed (request file or setprop)"
    ok "rang $cmd (incoming/REQUEST + sys.chroma.ota=$cmd, as Prism)"
}

poll() {
    P=$(rt "echo SIMPOLL=1
echo status=\$(head -n 1 $OTA/status 2>/dev/null)
echo mtime=\$(stat -c %Y $OTA/status 2>/dev/null)
echo prop=\$(getprop sys.chroma.ota)
echo svc=\$(getprop init.svc.chroma-ota-$1)
echo req=\$(ls $INC/REQUEST 2>/dev/null)
echo rbb=\$(stat -c %s $OTA/rollback/boot.img 2>/dev/null)
echo rbs=\$(stat -c %s $OTA/rollback/system.img 2>/dev/null)" 20)
}
p() { echo "$P" | grep -m1 "^$1=" | cut -d= -f2-; }

# waits for the helper's answer to a ring: a new status line (or a new write of it) once the service has ended; for
# apply, APPLYING at once (the restart follows). Sets ANSWER; 1 when the request was taken but no line was written.
# For apply, adb gone on 2 polls in a row (and no getprop answer) before APPLYING was read is the helper's restart
# into MBOOT (it arms, then restarts at once): ANSWER=ADB_GONE, and the restart wait takes over.
wait_helper() {
    local svc=$1 limit=$2 before=$3 bmtime=$4 t0=$SECONDS el st changed b s miss=0
    while :; do
        el=$((SECONDS - t0))
        [ $el -le $limit ] || stop "no answer from chroma-ota $svc within $(mmss $limit) (status '$(p status)')"
        sleep "$POLL"
        poll "$svc"
        if ! echo "$P" | grep -q '^SIMPOLL=1'; then
            miss=$((miss + 1))
            if [ "$svc" = apply ] && [ $miss -ge 2 ] && \
                [ -z "$(timeout 10 $A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" ]; then
                ANSWER=ADB_GONE; endbar; return 0
            fi
            bar_t $el $limit "projector not answering"; continue
        fi
        miss=0
        st=$(p status); changed=0
        { [ "$st" != "$before" ] || [ "$(p mtime)" != "$bmtime" ]; } && changed=1
        if [ "$svc" = apply ] && [ $changed = 1 ]; then
            case "$st" in APPLYING*) ANSWER=$st; endbar; return 0;; esac
        fi
        if [ -n "$(p req)" ] && [ $el -ge 60 ]; then
            log_tail 4; stop "doorbell not taken after 60 s: incoming/REQUEST still there (sys.chroma.ota '$(p prop)')"
        fi
        if [ "$(p svc)" != running ] && [ "$(p prop)" != "$svc" ] && [ -z "$(p req)" ]; then
            [ $changed = 1 ] && { ANSWER=$st; endbar; return 0; }
            [ $el -ge 30 ] && { ANSWER=$st; endbar; return 1; }
        fi
        case "$st" in
            STAGING*) b=$(p rbb); s=$(p rbs)
                      bar_mb $(( ${b:-0} + ${s:-0} )) $((RB_RUN_SIZE + SYSTEM_SIZE)) "chroma-ota: $st (checks, then the rollback copy)";;
            *) bar_t $el $limit "chroma-ota $svc: ${st:-no status yet}";;
        esac
    done
}

# ---------------------------------------------------------------------------------------------- build (host)
build_release() {
    [ -f "$SYSTEM" ] || stop "$SYSTEM not found (is the v10 build finished?)"
    [ -f "$BOOT" ] || stop "boot image $BOOT not found (--boot)"
    local props iser iver itype bsize inputs
    props=$(image_props "$SYSTEM")
    echo "$props" | grep -q '^error=' && stop "$(basename "$SYSTEM"): $(echo "$props" | grep '^error=' | cut -d= -f2-)"
    iser=$(echo "$props" | grep '^serial=' | cut -d= -f2); iver=$(echo "$props" | grep '^version=' | cut -d= -f2)
    itype=$(echo "$props" | grep '^type=' | cut -d= -f2)
    NEW_S=$iser; NEW_V=$iver
    if [ -n "$BUMP_S" ]; then NEW_S=$BUMP_S; NEW_V=$BUMP_V
    elif [ "$iser" -le "$(f serial)" ]; then
        NEW_S=$(( $(f serial) + 1 ))
        NEW_V=$(echo "$iver" | awk -F. -v OFS=. '{ $NF = $NF + 1; print }')
    fi
    [ ${#NEW_S} = ${#iser} ] && [ ${#NEW_V} = ${#iver} ] || stop "bump $iver/$iser -> $NEW_V/$NEW_S changes the length (the in-place build.prop edit keeps every byte count): choose --bump VERSION SERIAL of the same lengths, or rebuild with device/chroma/ota-version.txt"
    [ "$NEW_S" -gt "$(f serial)" ] || stop "serial $NEW_S is not newer than the installed $(f serial) (chroma-ota would answer NOT_NEWER)"
    if [ "$NEW_S" != "$iser" ]; then info "image $(basename "$SYSTEM") says $iver serial $iser ($itype); the test copy becomes $NEW_V serial $NEW_S (build.prop edited in place, same length)"
    else info "image $(basename "$SYSTEM"): $iver serial $iser ($itype), newer than the installed $(f serial)"; fi
    bsize=$(size_of "$BOOT")
    # mstar-pack.py in the key: a release built before the 2026-12-18 script end is built again
    inputs="$SYSTEM $(size_of "$SYSTEM") $(mtime_of "$SYSTEM") | $BOOT $bsize $(mtime_of "$BOOT") | $NEW_V $NEW_S | pack $(sha_host "$TOOLS/mstar-pack.py" | cut -c1-16)"
    if [ -f "$WORK/built" ] && [ "$(cat "$WORK/built")" = "$inputs" ] && [ -f "$REL/ota.json.sig" ]; then
        ok "test release already built in $REL (same inputs)"
    else
        mkdir -p "$WORK" || stop "cannot make $WORK"
        rm -f "$WORK/built"; rm -rf "$REL" "$WORK/notes"
        pad_patch "$SYSTEM" "$WORK/system.img" "$iser" "$NEW_S" "$iver" "$NEW_V" || stop "padded copy of $SYSTEM failed"
        ok "system.img: $(basename "$SYSTEM") padded to $SYSTEM_SIZE bytes"
        printf 'ro.chroma.version=%s\nro.chroma.ota.serial=%s\nro.build.type=%s\n' "$NEW_V" "$NEW_S" "$itype" > "$WORK/build.prop"
        mkdir -p "$WORK/notes"
        for n in notes.txt notes-ar.txt notes-de.txt notes-es.txt notes-fr.txt notes-it.txt notes-ja.txt notes-pt.txt notes-zh-CN.txt notes-zh-TW.txt; do
            echo "Test update $NEW_V copied by ADB (tools/ota-adb-sim.sh). Not a release." > "$WORK/notes/$n"
        done
        local rbp=$TOOLS/ota/ota-rollback.bin
        if [ "$bsize" != $RB_DEFAULT_BOOT ]; then
            rbp=$WORK/rb-payload.bin; rm -f "$rbp"
            python3 "$TOOLS/mstar-pack.py" ota-rollback "$rbp" --system-size $SYSTEM_SIZE --boot-size "$bsize" >/dev/null || stop "mstar-pack.py ota-rollback (payload boot $bsize) failed"
        fi
        rb_new_style "$rbp" || stop "$rbp does not end the new way (request cleared, reset): regenerate it with mstar-pack.py ota-rollback"
        python3 "$TOOLS/make-ota-release.py" --test --system "$WORK/system.img" --boot "$BOOT" --build-prop "$WORK/build.prop" \
            --notes-dir "$WORK/notes" --out "$REL" --rollback "$rbp" >/dev/null || stop "make-ota-release.py --test failed"
        rb_new_style "$REL/ota-apply-$NEW_V.bin" "setenv chroma_ota done" || stop "$REL/ota-apply-$NEW_V.bin does not end the new way (request cleared, reset)"
        ok "make-ota-release.py --test: $REL (apply script ends the new way)"
        sign_release
        echo "$inputs" > "$WORK/built"
    fi
    [ "$(json_get serial)" = "$NEW_S" ] && [ "$(json_get version)" = "$NEW_V" ] || stop "$REL/ota.json is not $NEW_V serial $NEW_S"
}

ota_sign_bin() {
    SIGN=$WORK/bin/ota-sign
    [ -x "$SIGN" ] && return
    mkdir -p "$WORK/bin"
    cc -O2 -o "$SIGN" "$TOOLS/ota/ota-sign.c" "$TOOLS/ota/tweetnacl.c" 2>/dev/null || stop "cannot build tools/ota/ota-sign"
}

test_key() {   # a throwaway test key outside any git tree; never the user's OTA key
    ota_sign_bin
    if [ ! -f "$KEYDIR/test.priv" ]; then
        mkdir -p "$KEYDIR" && chmod 700 "$KEYDIR"
        "$SIGN" keygen "$KEYDIR/test.priv" "$KEYDIR/test.pub" >/dev/null || stop "ota-sign keygen in $KEYDIR failed"
        info "new throwaway test key in $KEYDIR (public half: $(sha_host "$KEYDIR/test.pub"))"
    fi
    [ "$(size_of "$KEYDIR/test.pub")" = 32 ] || stop "$KEYDIR/test.pub is not a 32-byte public key"
}

sign_release() {
    test_key
    rm -f "$REL/ota.json.sig"
    "$SIGN" sign "$KEYDIR/test.priv" "$REL/ota.json" "$REL/ota.json.sig" >/dev/null || stop "signing ota.json failed"
    "$SIGN" verify "$KEYDIR/test.pub" "$REL/ota.json" "$REL/ota.json.sig" >/dev/null || stop "ota.json.sig does not verify"
    ok "ota.json signed with the TEST key $KEYDIR/test.priv"
}

# local file -> name in incoming/ (Prism's names: ota-apply-<v>.bin is saved as ota-apply.bin, the gz are unpacked)
payload() {
    local v; v=$(json_get version)
    PAY_LOCAL=("$REL/ota.json" "$REL/ota.json.sig" "$WORK/system.img" "$BOOT" "$REL/ota-apply-$v.bin")
    PAY_NAME=(ota.json ota.json.sig system.img boot.img ota-apply.bin)
}

# ---------------------------------------------------------------------------------------------- trust (test builds)
trust_plan() {   # what --bind-test-trust would bind: PUB_BIND, RB_BIND (0/1); $1 = readonly: no new key
    PUB_BIND=1; PUB_SHA=""
    if [ "${1:-}" != readonly ] || [ -f "$KEYDIR/test.pub" ]; then
        [ "${1:-}" = readonly ] || test_key
        PUB_SHA=$(sha_host "$KEYDIR/test.pub")
        [ "$(f pub)" = "$PUB_SHA" ] && PUB_BIND=0
    fi
    RB_RUN=$WORK/rb-running.bin
    if [ ! -f "$RB_RUN" ] || [ "$(size_of "$RB_RUN")" != 20512 ] || [ "$(cat "$WORK/rb-running.size" 2>/dev/null)" != "$RB_RUN_SIZE" ] \
        || ! rb_new_style "$RB_RUN"; then
        mkdir -p "$WORK"; rm -f "$RB_RUN"
        python3 "$TOOLS/mstar-pack.py" ota-rollback "$RB_RUN" --system-size $SYSTEM_SIZE --boot-size "$RB_RUN_SIZE" >/dev/null \
            || stop "mstar-pack.py ota-rollback for the running boot ($RB_RUN_SIZE) failed"
        echo "$RB_RUN_SIZE" > "$WORK/rb-running.size"
    fi
    rb_new_style "$RB_RUN" || stop "$RB_RUN does not end the new way (request cleared, reset): mstar-pack.py is older than chroma-ota"
    RB_SHA=$(sha_host "$RB_RUN")
    RB_BIND=0
    # bound whenever the image's copy is not this one: it does not fit the running boot (fallback flag boot_size),
    # or it is an older script (v9's ends without clearing MBOOT's request; the new helper refuses it)
    [ "$(f rb)" != "$RB_SHA" ] && RB_BIND=1
}

# the scripts end the 2026-12-18 way: done marker, MBOOT's request cleared, one save, reset (mstar-pack.py
# ota_script; chroma-ota script_check refuses any other end). $2 = the marker line (default: the rollback script's)
rb_new_style() {
    python3 - "$1" "${2:-setenv chroma_restore ota-rb-done}" <<'PY'
import sys
try:
    b = open(sys.argv[1], 'rb').read()
except OSError:
    sys.exit(1)
end = (b"\n" + sys.argv[2].encode() + b"\nsetenv upgrade_mode null\nsetenv MstarUpgrade_complete 1\n"
       b"setenv OadUpgradeStatus finish\nsetenv force_onetime_direct 1\nsaveenv\nreset\n")
sys.exit(0 if end in b and b.count(b"\nreset\n") == 1 else 1)
PY
}

# ---------------------------------------------------------------------------------------------- helper (test builds)
HELPER_PRE=${OTASIM_HELPER:-$TOOLS/aosp/device/chroma/prebuilt/chroma-ota}
helper_state() {   # which chroma-ota init runs: HELPER_NEW (0/1), HV (one line)
    [ -f "$HELPER_PRE" ] || stop "$HELPER_PRE missing (tools/ota/build-chroma-ota.sh)"
    HELPER_SHA=$(sha_host "$HELPER_PRE")
    local run; run=$(f ota_bin)
    if [ "$run" = "$HELPER_SHA" ]; then HELPER_NEW=1; HV="the new prebuilt (${HELPER_SHA:0:12}...)"
    else HELPER_NEW=0; HV="older than the prebuilt (${run:0:12}..., prebuilt ${HELPER_SHA:0:12}...): it refuses the new script ends"; fi
    case "$(f ota_bin_mnt)" in ''|0) ;; *) HV="$HV, bind-mounted until the next restart";; esac
    HV="$HV; label '$(f ota_bin_label)', SELinux '$(f selinux)'"
}

bind_helper() {
    helper_state
    [ $HELPER_NEW = 1 ] && { ok "running chroma-ota: $HV"; return; }
    [ $BINDH = 1 ] || stop "the running chroma-ota is $HV. Add --bind-test-helper (or --bind-test-trust): the prebuilt is bound over $BIN until the next restart (runbook)"
    local before=$(f ota_bin_label) out
    sh_ "mkdir -p $R" >/dev/null
    timeout 60 $A push "$HELPER_PRE" "$R/chroma-ota" >/dev/null 2>&1 || stop "push of the prebuilt chroma-ota failed"
    # root:shell 0755 as /system/bin; the image file's label copied so init's exec sees the same type
    # remount without nosuid: /data is nosuid, and init cannot exec a service with a seclabel from a nosuid mount
    # ("cannot execv ... Permission denied", status 127, seen on the device 2026-12-18 02:23)
    out=$(rt "mkdir -p $T && chown 0:0 $T && chmod 755 $T && cp $R/chroma-ota $T/chroma-ota && chown 0:2000 $T/chroma-ota && chmod 755 $T/chroma-ota && (chcon ${before:-u:object_r:system_file:s0} $T/chroma-ota 2>/dev/null; true) && mount -o bind $T/chroma-ota $BIN && mount -o remount,bind,suid $BIN && echo BOUND")
    [ "$out" = BOUND ] || stop "bind mount of the prebuilt chroma-ota failed"
    facts
    helper_state
    [ $HELPER_NEW = 1 ] || stop "init does not see the bound chroma-ota (/proc/1/root$BIN sha256 '$(f ota_bin)')"
    [ "$(f helper)" = 755 ] || stop "the bound $BIN is not 0755 ('$(f helper)')"
    HELPER_BOUND=1
    ok "bound until the next restart: $BIN = $HV"
    # init execs it for chroma-ota-stage/apply/clear with seclabel u:r:shell:s0: with SELinux permissive a label
    # other than system_file is only logged; enforcing would need the same label
    info "SELinux label of $BIN: image '$before', bound '$(f ota_bin_label)'; SELinux '$(f selinux)'"
    [ "$(f selinux)" = Permissive ] || [ "$(f ota_bin_label)" = "$before" ] || stop "SELinux is '$(f selinux)' and the bound file's label differs: init may not exec it"
}

# what an older apply left (tonight's v9: "APPLYING 2 1.0.1", pending, armed, staged/, rollback/, the rollback script
# run): clear alone keeps it all (an install looks pending, chroma-ota may_free), so the new helper's start-time
# "booted" gives the result first (ROLLED_BACK, disarmed, files removed), then clear brings IDLE. Only with the new
# helper running and MBOOT not armed nor asked; otherwise the stage checks stop with their own line.
leftovers() {
    case "$(f status)" in ""|IDLE*) ;; *) return 0;; esac
    case " $(f ota_files) " in *" pending "*|*" armed "*|*" oad-allow "*) return 0;; esac
    return 1
}
settle_leftovers() {
    [ "${HELPER_NEW:-0}" = 1 ] || return 0
    [ "$(f env_chroma_armed)" = 1 ] && return 0
    case "$(f env_upgrade_mode)/$(f env_MstarUpgrade_complete)" in oad/0) return 0;; esac
    if ! leftovers; then
        # the fallback flag was written at this start by the image's own (older) helper, which may know another
        # release check text: the bound helper's booted writes it again (status IDLE, nothing armed: no other change)
        case "$(f status)" in ""|IDLE*) ;; *) return 0;; esac
        rt "$BIN booted >/dev/null 2>&1" 300 >/dev/null; facts
        info "fallback flag written again by the bound helper: '$(f fallback)'"
        return 0
    fi
    info "left by an earlier apply: status '$(f status)', ota/: $(f ota_files): the new helper's booted, then clear"
    local out; out=$(rt "$BIN booted >/dev/null 2>&1; echo RC=\$?" 300)
    facts
    ok "chroma-ota booted ($out): status '$(f status)', ota/: $(f ota_files)"; log_tail 4
    case "$(f status)" in ""|IDLE*) ;; *) PUID=${PUID:?}; clear_ring; facts;; esac
}

bind_trust() {
    [ $PUB_BIND = 0 ] && [ $RB_BIND = 0 ] && { echo "0 0 ${HELPER_BOUND:-0}" > "$WORK/bound"; ok "trust files already fit (no bind mount needed)"; return; }
    [ $BIND = 1 ] || stop "the running image cannot take this test release:$([ $PUB_BIND = 1 ] && echo " its ota-pub.bin is not our test key (the fixtures' key has no private half)")$([ $RB_BIND = 1 ] && echo " its ota-rollback.bin is not the new-style script for the running boot (fallback flag '$(f fallback)')"). Add --bind-test-trust (bind mounts until the next restart; runbook) or install an image carrying the test key"
    sh_ "mkdir -p $R" >/dev/null
    timeout 60 $A push "$KEYDIR/test.pub" "$R/ota-pub.bin" >/dev/null 2>&1 || stop "push of the test public key failed"
    timeout 60 $A push "$RB_RUN" "$R/ota-rollback.bin" >/dev/null 2>&1 || stop "push of the rollback script failed"
    local cmd="mkdir -p $T && chown 0:0 $T && chmod 755 $T"
    [ $PUB_BIND = 1 ] && cmd="$cmd && cp $R/ota-pub.bin $T/ota-pub.bin && chmod 644 $T/ota-pub.bin && chown 0:0 $T/ota-pub.bin && mount -o bind $T/ota-pub.bin $ETC/ota-pub.bin"
    [ $RB_BIND = 1 ] && cmd="$cmd && cp $R/ota-rollback.bin $T/ota-rollback.bin && chmod 644 $T/ota-rollback.bin && chown 0:0 $T/ota-rollback.bin && mount -o bind $T/ota-rollback.bin $ETC/ota-rollback.bin"
    [ "$(rt "$cmd && echo BOUND")" = BOUND ] || stop "bind mount failed"
    facts
    [ $PUB_BIND = 0 ] || [ "$(f pub)" = "$PUB_SHA" ] || stop "init does not see the bound ota-pub.bin (/proc/1/root)"
    [ $RB_BIND = 0 ] || [ "$(f rb)" = "$RB_SHA" ] || stop "init does not see the bound ota-rollback.bin (/proc/1/root)"
    echo "$PUB_BIND $RB_BIND ${HELPER_BOUND:-0}" > "$WORK/bound"
    ok "bound until the next restart:$([ $PUB_BIND = 1 ] && echo " ota-pub.bin = test key")$([ $RB_BIND = 1 ] && echo " ota-rollback.bin = boot $RB_RUN_SIZE, new-style end")"
}

# ---------------------------------------------------------------------------------------------- push into incoming/
push_payload() {
    local total=0 base=0 i n sz pid got rc
    for i in "${!PAY_LOCAL[@]}"; do
        [ -f "${PAY_LOCAL[$i]}" ] || stop "${PAY_LOCAL[$i]} missing"
        total=$((total + $(size_of "${PAY_LOCAL[$i]}")))
    done
    sh_ "rm -rf $R && mkdir -p $R" >/dev/null
    for i in "${!PAY_LOCAL[@]}"; do
        n=${PAY_NAME[$i]}; sz=$(size_of "${PAY_LOCAL[$i]}")
        $A push "${PAY_LOCAL[$i]}" "$R/$n" >/dev/null 2>&1 &
        pid=$!
        while kill -0 $pid 2>/dev/null; do
            got=$(sh_ "stat -c %s $R/$n 2>/dev/null"); case "$got" in ''|*[!0-9]*) got=0;; esac
            bar_mb $((base + got)) $total "push $n"
            sleep 1
        done
        wait $pid; rc=$?
        got=$(sh_ "stat -c %s $R/$n 2>/dev/null")
        [ $rc = 0 ] && [ "$got" = "$sz" ] || stop "push of $n failed (adb $rc, $got of $sz bytes on the projector)"
        base=$((base + sz)); bar_mb $base $total "push $n"
    done
    endbar; ok "pushed $(mb $total) MB to $R"
    # as Prism leaves them: the five files, then READY (written last), all Prism's uid, 0600, the folder's label
    local cmd="cd $INC" f
    for f in "${PAY_NAME[@]}"; do
        cmd="$cmd && mv $R/$f $INC/$f && chown $PUID:$PUID $f && chmod 600 $f && (chcon $SELABEL $f 2>/dev/null; true)"
    done
    cmd="$cmd && sync && rm -f READY.tmp && printf \"\" > READY.tmp && chown $PUID:$PUID READY.tmp && chmod 600 READY.tmp && (chcon $SELABEL READY.tmp 2>/dev/null; true) && mv READY.tmp READY && sync && echo MOVED"
    [ "$(rt "$cmd" 120)" = MOVED ] || stop "moving the files into $INC failed"
    local ls_; ls_=$(rt "ls -ln $INC")
    for f in "${PAY_NAME[@]}" READY; do
        echo "$ls_" | grep -E "^-rw------- +1 +$PUID +$PUID .* $f\$" >/dev/null || stop "$INC/$f is not Prism's 0600 file: $(echo "$ls_" | grep " $f\$")"
    done
    ok "incoming/: ${PAY_NAME[*]} READY (uid $PUID, 0600)"
}

# ---------------------------------------------------------------------------------------------- modes
mode_check() {
    preflight_common
    running_boot_check
    [ "$(f env_chroma_armed)" = 1 ] && stop "MBOOT's update is armed (chroma_armed=1): an install is pending"
    [ $CHROMA_FAIL_OK = 1 ] || info "chroma_fail='$(f env_chroma_fail)' (token '$(f bootok)', cid $(f env_chroma_cid)): apply would answer REFUSED restart; restart once first"
    info "status '$(f status)', fallback '$(f fallback)', incoming: '$(f inc_files)', ota/: $(f ota_files)"
    local bs; bs=$(size_of "$BOOT" 2>/dev/null); bs=${bs:-0}
    space_check $((SYSTEM_SIZE + bs)) $((SYSTEM_SIZE + bs))
    trust_plan readonly
    [ $PUB_BIND = 1 ] && info "stage needs --bind-test-trust: the running ota-pub.bin ($(f pub | cut -c1-12)...) is not our test key"
    [ $RB_BIND = 1 ] && info "stage needs --bind-test-trust: the running ota-rollback.bin ($(f rb | cut -c1-12)...) is not the new-style script for the running boot ($RB_RUN_SIZE bytes, fallback flag '$(f fallback)')"
    helper_state
    info "running chroma-ota: $HV"
    [ $HELPER_NEW = 1 ] || info "stage needs --bind-test-helper (implied by --bind-test-trust): the prebuilt is bound over $BIN until the next restart"
    leftovers && info "left by an earlier apply (status '$(f status)', ota/: $(f ota_files)): the stage runs the new helper's booted, then clear, first"
    if [ -f "$SYSTEM" ]; then
        local pr; pr=$(image_props "$SYSTEM"); info "$(basename "$SYSTEM"): $(echo "$pr" | tr '\n' ' ')"
    else info "$SYSTEM not built yet"; fi
    info "boot to install: $BOOT ($(size_of "$BOOT" 2>/dev/null) bytes)"
    ok "check done (read-only)"
}

mode_stage() {
    preflight_common
    running_boot_check
    bind_helper
    # the trust files before the settle: the new helper's booted rewrites the fallback flag from the rollback script
    # in place (v9's old-style one would read rollback_script)
    trust_plan
    bind_trust
    settle_leftovers
    [ "$(f env_chroma_armed)" = 1 ] && stop "MBOOT's update is armed (chroma_armed=1): an install is pending"
    case "$(f env_upgrade_mode)/$(f env_MstarUpgrade_complete)" in oad/0) stop "MBOOT's internal update is asked for (upgrade_mode=oad, complete 0)";; esac
    case "$(f status)" in ""|IDLE*) ;; *) stop "helper status is '$(f status)', not IDLE (tools/ota-adb-sim.sh --clear first, or finish the pending install)";; esac
    case " $(f ota_files) " in *" pending "*|*" armed "*|*" oad-allow "*) stop "ota/ holds apply files ($(f ota_files))";; esac
    [ -z "$(f inc_files)" ] || stop "incoming/ is not empty ($(f inc_files)): tools/ota-adb-sim.sh --clear first"
    case "$(f fallback)" in ok|boot_size) ;; *) stop "fallback flag '$(f fallback)': the boot fallback is not in place (a stage would answer REFUSED fallback)";; esac
    [ -z "$(f upgrade_files)" ] || [ "$(f upgrade_files)" = "MTKUpgrade.bin " ] || stop "3rd_rw/upgrade holds other files ($(f upgrade_files)): apply would answer oad_busy"
    space_check $((SYSTEM_SIZE + $(size_of "$BOOT"))) $((SYSTEM_SIZE + $(size_of "$BOOT")))
    build_release
    space_check $(( $(json_get system_gz_size) + $(json_get boot_gz_size) )) $(( $(json_get system_size) + $(json_get boot_size) ))
    payload
    push_payload
    poll stage; local before=$(p status) bmtime=$(p mtime)
    ring stage
    if ! wait_helper stage "$STAGE_LIMIT" "$before" "$bmtime"; then log_tail 6; stop "chroma-ota took the stage request but wrote no new line (see its log)"; fi
    case "$ANSWER" in
        "STAGED $(json_get serial) $(json_get version)") ok "chroma-ota: $ANSWER (checked again, rollback copy made; only the new helper takes the new script ends)"; log_tail 4
            echo "Next: tools/ota-adb-sim.sh --apply$( [ "$SYSTEM" != "$CHROMA_IMAGES/system-v10.img" ] && echo " --system $SYSTEM") (same session: the bind mounts end at a restart)";;
        *) log_tail 10; stop "chroma-ota answered '$ANSWER'";;
    esac
}

mode_apply() {
    [ -f "$REL/ota.json" ] || stop "no test release in $REL (run the stage first, same --system/--work)"
    local s v; s=$(json_get serial); v=$(json_get version)
    preflight_common
    helper_state; info "running chroma-ota: $HV"
    [ "$(f status)" = "STAGED $s $v" ] || stop "helper status is '$(f status)', not 'STAGED $s $v'"
    [ "$(f env_chroma_armed)" = 1 ] && stop "chroma_armed=1 already"
    [ $CHROMA_FAIL_OK = 1 ] || stop "chroma_fail='$(f env_chroma_fail)' with token '$(f bootok)' (cid $(f env_chroma_cid)): apply would answer REFUSED restart; restart, then stage again"
    if [ -f "$WORK/bound" ]; then
        test_key
        read -r pb rbb hb < "$WORK/bound"
        if [ "${hb:-0}" = 1 ]; then
            helper_state
            [ $HELPER_NEW = 1 ] || stop "the chroma-ota bind mount is gone (restarted since the stage?): stage again"
        fi
        [ "$pb" = 0 ] || [ "$(f pub)" = "$(sha_host "$KEYDIR/test.pub")" ] || stop "the test key bind mount is gone (restarted since the stage?): stage again"
        [ "$rbb" = 0 ] || [ "$(f rb)" = "$(sha_host "$WORK/rb-running.bin")" ] || stop "the rollback script bind mount is gone (restarted since the stage?): stage again"
    fi
    [ -z "$(f upgrade_files)" ] || [ "$(f upgrade_files)" = "MTKUpgrade.bin " ] || stop "3rd_rw/upgrade holds other files ($(f upgrade_files))"
    cool_down
    poll apply; local before=$(p status) bmtime=$(p mtime)
    ring apply
    if ! wait_helper apply 300 "$before" "$bmtime"; then log_tail 6; stop "chroma-ota took the apply request but wrote no new line"; fi
    case "$ANSWER" in
        "APPLYING $s $v") COOL_HELD=0; ok "chroma-ota: $ANSWER: MBOOT armed, the projector restarts now (fans stay held until it does)";;
        # the helper restarted before a poll read its APPLYING line: the restart wait below sees it come back (or stops
        # after 4 minutes if it never went down); the result checks then read what MBOOT and the helper did
        ADB_GONE) COOL_HELD=0; ok "projector restarting into MBOOT (adb gone after apply)";;
        *) log_tail 10; stop "chroma-ota answered '$ANSWER' (nothing armed unless the line says so)";;
    esac
    # restart, MBOOT's OAD write (boot, then system), Android's start
    local t0=$SECONDS el gone=0 bc phase="waiting for the restart"
    while :; do
        el=$((SECONDS - t0))
        [ $el -le $APPLY_LIMIT ] || stop "not back within $(mmss $APPLY_LIMIT) ($phase): see the runbook, Recovery"
        [ $gone = 0 ] && [ $el -gt 240 ] && stop "the projector did not restart within 4 minutes of APPLYING (MBOOT stays armed: a restart installs)"
        bar_t $el $APPLY_LIMIT "$phase"
        sleep "$POLL"
        bc=$(timeout 10 $A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
        if [ -z "$bc" ]; then
            [ $gone = 0 ] && { gone=1; phase="restarting: MBOOT writes boot + system (screen shows the update)"; }
            timeout 10 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
            continue
        fi
        [ $gone = 1 ] || continue
        [ "$bc" = 1 ] && break
        phase="Android starting"
    done
    endbar; ok "back after $(mmss $el)"
    local w=0
    while [ $w -lt 180 ]; do        # chroma-ota booted runs at the end of boot-completed
        poll stage
        case "$(p status)" in APPLYING*|"") ;; *) break;; esac
        bar_t $w 180 "waiting for chroma-ota booted"; sleep "$POLL"; w=$((w + POLL))
    done
    endbar
    mode_result
}

mode_result() {
    [ -f "$REL/ota.json" ] || stop "no test release in $REL (same --system/--work as the stage)"
    local s v st; s=$(json_get serial); v=$(json_get version)
    facts
    [ "$(f boot)" = 1 ] && pass "booted" || fail "booted" "sys.boot_completed '$(f boot)'"
    [ "$(f serial)" = "$s" ] && pass "ro.chroma.ota.serial = $s" || fail "ro.chroma.ota.serial = $s" "got '$(f serial)'"
    [ "$(f version)" = "$v" ] && pass "ro.chroma.version = $v" || fail "ro.chroma.version = $v" "got '$(f version)'"
    st=$(f status)
    case "$st" in
        "INSTALLED $s $v")
            pass "status $st (first good start)"
            [ "$(f env_chroma_armed)" = 1 ] && pass "fallback still armed until the 2nd good start (chroma_armed=1)" || fail "chroma_armed=1 after the 1st start" "'$(f env_chroma_armed)'"
            # the script saves 1; MBOOT's start-up path sets it back to 0 (2026-12-18 probe): either is fine
            info "MstarUpgrade_complete='$(f env_MstarUpgrade_complete)' (MBOOT sets 0 at the start after a 1)"
            [ "$(f env_chroma_ota)" = done ] && pass "apply script marker chroma_ota=done" || fail "chroma_ota=done" "'$(f env_chroma_ota)'"
            # the apply script clears MBOOT's request itself (2026-12-18: left at oad, MBOOT ran the file again at the
            # next power-on, by then the rollback script)
            [ "$(f env_upgrade_mode)" = null ] && pass "MBOOT's update request cleared (upgrade_mode=null)" || fail "upgrade_mode=null" "'$(f env_upgrade_mode)'"
            [ "$(f env_OadUpgradeStatus)" = finish ] && pass "OadUpgradeStatus=finish" || fail "OadUpgradeStatus=finish" "'$(f env_OadUpgradeStatus)'"
            info "next: restart once more (adb reboot), then tools/ota-adb-sim.sh --result: IDLE, chroma_armed=0, rollback/ gone";;
        IDLE*)
            case " $(f ota_files) " in *" pending "*|*" rollback "*) fail "second good start cleaned up" "ota/: $(f ota_files)";; *) pass "status IDLE, pending and rollback/ gone (second good start)";; esac
            [ "$(f env_chroma_armed)" != 1 ] && pass "fallback disarmed (chroma_armed='$(f env_chroma_armed)')" || fail "fallback disarmed" "chroma_armed=1";;
        "ROLLED_BACK $s")
            fail "install result" "status '$st': the rollback script ran (chroma_restore='$(f env_chroma_restore)', upgrade_mode='$(f env_upgrade_mode)'): runbook, power-loss table";;
        *) fail "install result" "status '$st' (ROLLED_BACK / INSTALL_FAILED / *_INCOMPLETE: runbook, Recovery)";;
    esac
    [ -z "$(f env_chroma_fail)" ] && pass "chroma_fail empty" || info "chroma_fail='$(f env_chroma_fail)' (boot misses counted by chroma_check)"
    info "fallback flag '$(f fallback)', upgrade_mode '$(f env_upgrade_mode)', 3rd_rw/upgrade: '$(f upgrade_files)'"
    temps; [ $TEMPS_OK = 1 ] && pass "temperatures" "$TEMPS" || fail "temperatures" "$TEMPS"
    { timeout 60 $A logcat -d 2>/dev/null | tr -d '\r' | grep -q 'chroma-ota booted done' \
        || timeout 20 $A exec-out su 0 tail -40 /data/chroma/a16log/probe.log </dev/null 2>/dev/null | grep -q 'chroma-ota booted done'; } && pass "ChromaProbe: chroma-ota booted done" || fail "ChromaProbe: chroma-ota booted done" "not in logcat"
    log_tail 6
    [ $NFAIL = 0 ] || { echo "Result: $NFAIL FAIL"; exit 1; }
    # the OTA end resets before MBOOT's own end, which would delete UpgradeImage: left, it may change the file a USB
    # stick install looks for. Removed here after a good result (the next image's chroma-ota booted does it itself)
    local ui; ui=$(f env_UpgradeImage)
    if [ "$ui" = /upgrade/MTKUpgrade.bin ]; then
        menv_set UpgradeImage "" >/dev/null || stop "removing UpgradeImage failed (mboot-env.py set)"
        facts
        [ -z "$(f env_UpgradeImage)" ] || stop "UpgradeImage still '$(f env_UpgradeImage)' after the save"
        ok "UpgradeImage='$ui' removed (one env save)"
    elif [ -n "$ui" ]; then
        info "UpgradeImage='$ui' is not the OAD file: left as it is"
    fi
    echo "Result: OK"; exit 0
}

mode_clear() {
    preflight_common
    clear_ring
}

clear_ring() {
    poll clear; local before=$(p status) bmtime=$(p mtime)
    ring clear
    local t0=$SECONDS
    while [ $((SECONDS - t0)) -le 120 ]; do
        sleep "$POLL"; poll clear
        [ "$(p svc)" != running ] && [ "$(p prop)" != clear ] && [ -z "$(p req)" ] && { ok "clear done: status '$(p status)', incoming: '$(rt "ls -A $INC" | tr '\n' ' ')'"; log_tail 3; return; }
        bar_t $((SECONDS - t0)) 120 "chroma-ota clear"
    done
    stop "clear did not end within 2 minutes"
}

# ---------------------------------------------------------------------------------------------- MBOOT probe (C1)
# Flat lines, one command each, no partition write (tools/ota/mboot-probe.txt). MBOOT runs OAD script lines with the
# plain run_command (2026-12-18 01:57 probe, mboot-probe-analysis.md): no if, so a counter. Each run appends "r" to
# chroma_probe ("r" = once), records the env MBOOT holds in RAM (chroma_probe_env, -i: UpgradeImage, removed before
# arming), and ends exactly as the new OTA scripts do (upgrade_mode null, MstarUpgrade_complete 1, OadUpgradeStatus
# finish, saveenv, reset). No loop: the saved null stops MBOOT, and chroma_armed=0 lets clean_oad delete the file.
PROBE_TXT=${OTASIM_PROBE_TXT:-$TOOLS/ota/mboot-probe.txt}   # OTASIM_PROBE_TXT: a variant (mboot-probe-wait*.txt, 2026-12-18 standby test)
PROBE_LIMIT=${OTASIM_PROBE_LIMIT:-600}       # s: MBOOT runs one line, then Android starts (about 90 s)
ENVTOOL=${OTASIM_MBOOT_ENV:-$TOOLS/mboot-env.py}
UPG=/data/vendor/3rd_rw/upgrade
PDIR=$WORK/probe
PFILES="MTKUpgrade.bin env-before.txt env-after.txt env-clean.txt orig-armed state"
menv() { ADB="$ADB" timeout 180 python3 "$ENVTOOL" "$CHROMA_SERIAL" "$@"; }        # get (read only)
# a save is never cut by a timeout: killed between its two dd copies, the copies would differ and both mboot-env.py
# and chroma-ota's env_repair refuse until fixed by hand (each adb call inside has its own 60 s bound)
menv_set() { ADB="$ADB" python3 "$ENVTOOL" "$CHROMA_SERIAL" set "$@"; }
envkey() { grep -m1 "^$2=" "$1" | cut -d= -f2-; }

mode_probe() {
    preflight_common
    [ "$(f env_chroma_armed)" = 1 ] && stop "chroma_armed=1: an install or the fallback is armed"
    [ "$(f env_upgrade_mode)" = oad ] && stop "upgrade_mode=oad already: MBOOT's update is asked for"
    [ -z "$(f upgrade_files)" ] || stop "3rd_rw/upgrade is not empty ($(f upgrade_files))"
    case " $(f ota_files) " in *" pending "*|*" armed "*|*" oad-allow "*) stop "ota/ holds apply files ($(f ota_files)): an install is not over";; esac
    [ -z "$(f env_chroma_probe)" ] || stop "chroma_probe='$(f env_chroma_probe)' from an earlier probe: tools/ota-adb-sim.sh --probe-result first"
    [ -f "$PROBE_TXT" ] || stop "$PROBE_TXT missing"
    grep -q -E 'mmc|filepartload|ext4|erase|write' "$PROBE_TXT" && stop "$PROBE_TXT holds a storage command"
    mkdir -p "$PDIR" || stop "cannot make $PDIR"
    local x; for x in $PFILES; do rm -f "${PDIR:?}/$x"; done
    python3 "$TOOLS/mstar-pack.py" oad-script "$PDIR/MTKUpgrade.bin" "$PROBE_TXT" >/dev/null || stop "mstar-pack.py oad-script failed"
    python3 - "$PDIR/MTKUpgrade.bin" "$PROBE_TXT" <<'PY' || stop "the built probe's script is not exactly $PROBE_TXT"
import sys
b = open(sys.argv[1], 'rb').read()
t = open(sys.argv[2], 'rb').read()
sys.exit(0 if b[:0x4000].rstrip(b'\xff') == t + b'% <- this is end of file symbol\n' else 1)
PY
    ok "probe built: $PDIR/MTKUpgrade.bin (script = $(basename "$PROBE_TXT"), no partition write)"
    menv get > "$PDIR/env-before.txt" || stop "mboot-env.py get failed (nothing armed)"
    if grep -q '^chroma_armed=' "$PDIR/env-before.txt"; then envkey "$PDIR/env-before.txt" chroma_armed > "$PDIR/orig-armed"
    else echo "-" > "$PDIR/orig-armed"; fi
    ok "env before: $(wc -l < "$PDIR/env-before.txt" | tr -d ' ') keys saved to $PDIR/env-before.txt (chroma_armed '$(cat "$PDIR/orig-armed")')"
    temps
    [ $TEMPS_OK = 1 ] || stop "temperatures before arming: $TEMPS"
    ok "temperatures before arming: $TEMPS"
    sh_ "mkdir -p $R" >/dev/null
    timeout 60 $A push "$PDIR/MTKUpgrade.bin" "$R/MTKUpgrade.bin" >/dev/null 2>&1 || stop "push of the probe failed"
    local dev; dev=$(rt "mkdir -p $UPG && cp $R/MTKUpgrade.bin $UPG/MTKUpgrade.bin && chmod 644 $UPG/MTKUpgrade.bin && sync && sha256sum $UPG/MTKUpgrade.bin" | cut -d' ' -f1)
    [ "$dev" = "$(sha_host "$PDIR/MTKUpgrade.bin")" ] || stop "$UPG/MTKUpgrade.bin is not the probe (sha256 '${dev:-none}'): nothing armed"
    ok "probe in $UPG/MTKUpgrade.bin"
    # test hook (MBOOT probes that need the pushed file's place, e.g. mboot-probe-swap.sh): runs before arming
    if [ -n "${OTASIM_PROBE_HOOK:-}" ]; then
        bash -c "$OTASIM_PROBE_HOOK" || { rt "rm -f $UPG/MTKUpgrade.bin; sync" >/dev/null; stop "probe hook failed: probe file removed, nothing armed"; }
        ok "probe hook done: $OTASIM_PROBE_HOOK"
    fi
    # armed as chroma-ota apply arms (one save): chroma_armed=1 so clean_oad keeps the file until MBOOT ran it
    menv_set chroma_armed 1 upgrade_mode oad MstarUpgrade_complete 0 OadUpgradeStatus "" UpgradeImage "" >/dev/null || stop "arming failed (mboot-env.py set): check the env with --probe-result"
    facts
    [ "$(f env_upgrade_mode)/$(f env_MstarUpgrade_complete)/$(f env_chroma_armed)" = oad/0/1 ] || stop "env after arming is '$(f env_upgrade_mode)/$(f env_MstarUpgrade_complete)/$(f env_chroma_armed)', not oad/0/1"
    echo armed > "$PDIR/state"
    ok "MBOOT armed (upgrade_mode=oad, MstarUpgrade_complete=0, OadUpgradeStatus and UpgradeImage removed, chroma_armed=1); restarting"
    timeout 30 $A reboot >/dev/null 2>&1
    local t0=$SECONDS el gone=0 bc phase="waiting for the restart"
    while :; do
        el=$((SECONDS - t0))
        [ $el -le $PROBE_LIMIT ] || stop "not back within $(mmss $PROBE_LIMIT) ($phase): probe FAILED, keep the projector as it is (runbook, MBOOT probe)"
        [ $gone = 0 ] && [ $el -gt 120 ] && stop "the projector did not restart within 2 minutes (MBOOT stays armed with the probe: a restart runs it)"
        bar_t $el $PROBE_LIMIT "$phase"
        sleep "$POLL"
        bc=$(timeout 10 $A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
        if [ -z "$bc" ]; then
            [ $gone = 0 ] && { gone=1; phase="restarting: MBOOT runs the probe, then Android starts"; }
            timeout 10 $ADB connect "$CHROMA_SERIAL" >/dev/null 2>&1
            continue
        fi
        [ $gone = 1 ] || continue
        [ "$bc" = 1 ] && break
        phase="Android starting"
    done
    endbar; ok "back by itself after $(mmss $el)"
    mode_probe_result
}

mode_probe_result() {
    [ -f "$PDIR/env-before.txt" ] || stop "no $PDIR/env-before.txt (run --probe first, same --work)"
    facts
    [ "$(f boot)" = 1 ] && pass "Android came back (sys.boot_completed=1)" || fail "Android came back" "sys.boot_completed '$(f boot)'"
    menv get > "$PDIR/env-after.txt" || stop "mboot-env.py get failed"
    info "MBOOT env, full diff before -> after ($PDIR/env-before.txt, env-after.txt):"
    diff -u "$PDIR/env-before.txt" "$PDIR/env-after.txt" | tail -n +3 | grep '^[-+]' | sed 's/^/      /'
    local a=$PDIR/env-after.txt pr
    pr=$(envkey "$a" chroma_probe)
    case "$pr" in
        r) pass "MBOOT ran the probe once, its reset restarted into Android (chroma_probe=r)";;
        rr*) fail "probe ran once" "chroma_probe=$pr: MBOOT ran MTKUpgrade.bin ${#pr} times, again after the reset end (runbook: the fix needs a rethink)";;
        "") if [ -n "$(envkey "$a" chroma_probe_env)" ]; then
                fail "probe ran" "chroma_probe_env set but chroma_probe not: the counter line did not run"
            else
                fail "probe ran" "chroma_probe not set: MBOOT did not run the probe (upgrade_status '$(envkey "$a" upgrade_status)')"
            fi;;
        *) fail "probe ran" "chroma_probe='$pr'";;
    esac
    info "env MBOOT held in RAM during the OAD script: chroma_probe_env='$(envkey "$a" chroma_probe_env)' (u=upgrade_mode m=MstarUpgrade_complete o=OadUpgradeStatus s=upgrade_status i=UpgradeImage)"
    # the end lines the new OTA scripts use, kept by MBOOT after the reset; complete: MBOOT's start-up sets 0
    [ "$(envkey "$a" upgrade_mode)" = null ] && pass "upgrade_mode=null kept" || fail "upgrade_mode=null kept" "'$(envkey "$a" upgrade_mode)'"
    info "MstarUpgrade_complete='$(envkey "$a" MstarUpgrade_complete)' (MBOOT sets 0 at the start after a 1)"
    [ "$(envkey "$a" OadUpgradeStatus)" = finish ] && pass "OadUpgradeStatus=finish kept" || fail "OadUpgradeStatus=finish kept" "'$(envkey "$a" OadUpgradeStatus)'"
    [ "$(envkey "$a" chroma_armed)" = 0 ] && pass "chroma_armed=0 (the probe's)" || fail "chroma_armed=0" "'$(envkey "$a" chroma_armed)'"
    temps; [ $TEMPS_OK = 1 ] && pass "temperatures" "$TEMPS" || fail "temperatures" "$TEMPS"
    if [ $NFAIL != 0 ]; then
        info "probe FAILED: nothing cleaned up, the projector is kept as it is (runbook, MBOOT probe)"
        probe_hold
        echo "Result: $NFAIL FAIL"; exit 1
    fi
    # chroma-probe.sh runs chroma-ota booted last at boot-completed: the env save waits for it (MPOOL)
    local w=0
    until timeout 60 $A logcat -d 2>/dev/null | tr -d '\r' | grep -q -E 'chroma-ota booted (done|FAILED)'; do
        [ $w -ge 180 ] && { info "no 'chroma-ota booted' line in logcat after 3 min: clean-up goes on"; break; }
        bar_t $w 180 "waiting for chroma-ota booted"; sleep "$POLL"; w=$((w + ${POLL%.*} + 1))
    done
    endbar
    # clean-up: the probe file (clean_oad already removes it once chroma_armed is 0), chroma_armed back to its value
    # before the probe, the probe's two keys removed
    rt "rm -f $UPG/MTKUpgrade.bin; sync" >/dev/null
    local orig; orig=$(cat "$PDIR/orig-armed" 2>/dev/null); [ "$orig" = "-" ] && orig=""
    menv_set chroma_probe "" chroma_probe_env "" chroma_armed "$orig" UpgradeImage "" >/dev/null || stop "clean-up of the env failed (mboot-env.py set)"
    menv get > "$PDIR/env-clean.txt" || stop "mboot-env.py get failed after the clean-up"
    facts
    local bad=""
    grep -q '^chroma_probe' "$PDIR/env-clean.txt" && bad="$bad chroma_probe keys left;"
    grep -q '^UpgradeImage=' "$PDIR/env-clean.txt" && bad="$bad UpgradeImage left;"
    [ "$(envkey "$PDIR/env-clean.txt" chroma_armed)" = "$orig" ] || bad="$bad chroma_armed '$(envkey "$PDIR/env-clean.txt" chroma_armed)' not '$orig';"
    [ -z "$(f upgrade_files)" ] || bad="$bad 3rd_rw/upgrade holds $(f upgrade_files);"
    [ -z "$bad" ] || stop "clean-up incomplete:$bad"
    rm -f "${PDIR:?}/state"
    ok "cleaned up: probe file removed, chroma_armed '${orig:-absent}' as before, chroma_probe keys and UpgradeImage removed"
    echo "Result: OK (the new script end restarts into Android and MBOOT does not run the file again)"
    exit 0
}

# 2026-12-18 01:57 probe left (mboot-probe-analysis.md): chroma_probe never set (its "then" piece was skipped),
# chroma_probe_env=uoad-m0-o-s, upgrade_mode null, chroma_armed 0, the probe file deleted by clean_oad, and
# UpgradeImage=/upgrade/MTKUpgrade.bin (MBOOT's own end, which deletes it, never ran). Only that exact env is cleaned
mode_probe_cleanup() {
    facts
    [ "$(f boot)" = 1 ] || stop "sys.boot_completed is not 1"
    [ "$(f uid0)" = 0 ] || stop "no root through su 0"
    local e=$WORK/probe-cleanup-env.txt bad="" v
    mkdir -p "$WORK" || stop "cannot make $WORK"
    menv get > "$e" || stop "mboot-env.py get failed (nothing written)"
    v=$(envkey "$e" chroma_probe);      [ -z "$v" ] || bad="$bad chroma_probe='$v';"
    v=$(envkey "$e" chroma_probe_env);  [ "$v" = uoad-m0-o-s ] || bad="$bad chroma_probe_env='$v';"
    v=$(envkey "$e" upgrade_mode);      [ "$v" = null ] || bad="$bad upgrade_mode='$v';"
    v=$(envkey "$e" chroma_armed);      [ "$v" = 0 ] || bad="$bad chroma_armed='$v';"
    v=$(envkey "$e" UpgradeImage);      case "$v" in ""|/upgrade/MTKUpgrade.bin) ;; *) bad="$bad UpgradeImage='$v';";; esac
    [ -z "$(f upgrade_files)" ] || bad="$bad 3rd_rw/upgrade holds $(f upgrade_files);"
    [ -z "$bad" ] || stop "env is not tonight's probe leftover:$bad nothing written ($e)"
    ok "env is tonight's probe leftover (chroma_probe_env=uoad-m0-o-s, UpgradeImage '$(envkey "$e" UpgradeImage)')"
    menv_set chroma_probe_env "" UpgradeImage "" >/dev/null || stop "env clean-up failed (mboot-env.py set): check with mboot-env.py get"
    menv get > "$e.after" || stop "mboot-env.py get failed after the clean-up"
    grep -q -E '^(chroma_probe_env|UpgradeImage)=' "$e.after" && stop "clean-up incomplete: $(grep -E '^(chroma_probe_env|UpgradeImage)=' "$e.after" | tr '\n' ' ')"
    ok "env cleaned: chroma_probe_env and UpgradeImage removed (one save); device lock released"
    echo "Result: OK"
    exit 0
}

case $MODE in
    check) mode_check;; stage) mode_stage;; apply) mode_apply;; result) mode_result;; clear) mode_clear;;
    probe) mode_probe;; probe_result) mode_probe_result;; probe_cleanup) mode_probe_cleanup;;
esac
