#!/bin/bash
# MBOOT probe (2026-12-18): does the system write of an install (57 pieces, as chroma-ota's apply script) send the
# projector to standby, or start a rollback, after the script's reset? The system partition is rewritten with its
# own bytes: the first 0x70800000 bytes are copied to /data/chroma/ota-probe/system.img on the device and checked
# equal (sha256) before anything is armed. Trail: P (script start), S (system written), then bootcmd's b/k marks.
#   setup    copy + check, env commands chroma_s00..chroma_s56 (one ext4partload + one write each)
#   clean    checks the partition is unchanged, removes the copy and the keys
# Between:   OTASIM_PROBE_TXT=tools/ota/mboot-probe-syssame.txt OTASIM_PROBE_LIMIT=1800 bash tools/ota-adb-sim.sh --probe
set -u
export LC_ALL=C
cd "$(dirname "$0")/../.." || exit 1
. ./chroma.conf 2>/dev/null; . tools/config.sh
A="$ADB -s $CHROMA_SERIAL"
rt() { timeout "${2:-120}" $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }
ENV() { ADB=$ADB python3 tools/mboot-env.py "$CHROMA_SERIAL" "$@"; }
D=/data/chroma/ota-probe
TOTAL=$((0x70800000))           # 56 pieces of 0x2000000 + one of 0x800000, as the apply script
TXT=tools/ota/mboot-probe-syssame.txt
keys() { for i in $(seq 0 56); do printf 'chroma_s%02d ' $i; done; }
# bar LABEL PID [EST_SECONDS] [SIZE_FILE]: one line redrawn until PID ends; percent from SIZE_FILE's size on the
# device (vs TOTAL) when given, else from the elapsed time against EST_SECONDS
bar() {
    local label=$1 pid=$2 est=${3:-60} sf=${4:-} t0 el pc cur cols w f
    t0=$(date +%s)
    while kill -0 "$pid" 2>/dev/null; do
        el=$(( $(date +%s) - t0 ))
        if [ -n "$sf" ]; then cur=$(rt "stat -c %s $sf" 10); cur=${cur:-0}; pc=$(( cur * 100 / TOTAL ))
        else cur=""; pc=$(( el * 100 / est )); [ $pc -gt 99 ] && pc=99; fi
        cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); w=$((cols/3)); [ $w -gt 40 ] && w=40; f=$((pc * w / 100))
        local line; line=$(printf '[%s%s] %3d%%  %s%s  %d:%02d' "$(printf '%*s' $f '' | tr ' ' '#')" "$(printf '%*s' $((w-f)) '' | tr ' ' '.')" $pc "$label" "${cur:+  $((cur/1048576)) / $((TOTAL/1048576)) MB}" $((el/60)) $((el%60)))
        printf '\r\033[K%s' "${line:0:$((cols-1))}"
        sleep 3
    done
    printf '\r\033[K'
}

case "${1:-}" in
setup)
    echo "1/3 copy the system partition's first $TOTAL bytes to $D/system.img (on the projector) ..."
    rt "mkdir -p $D" >/dev/null
    rt "rm -f $D/system.img" >/dev/null
    rt "dd if=/dev/block/by-name/system of=$D/system.img bs=8388608 count=$((TOTAL/8388608)) 2>/dev/null; sync" 900 & bar "copy" $! 0 $D/system.img
    echo "   copied: $(rt "stat -c %s $D/system.img") bytes"
    echo "2/3 sha256 of the copy and of the partition (same bytes?) ..."
    S=/private/tmp/claude-501/s/338894539396/scratchpad
    rt "sha256sum $D/system.img" 900 > $S/sha-a.txt & bar "sha256 of the copy" $! 60
    rt "head -c $TOTAL /dev/block/by-name/system | sha256sum" 900 > $S/sha-b.txt & bar "sha256 of the partition" $! 60
    a=$(cut -c1-64 $S/sha-a.txt); b=$(cut -c1-64 $S/sha-b.txt)
    echo "   copy $a"; echo "   part $b"
    [ -n "$a" ] && [ "$a" = "$b" ] || { echo "NOT EQUAL: stop"; exit 1; }
    echo "$a" > /private/tmp/claude-501/s/338894539396/scratchpad/syssame.sha
    echo "3/3 env commands ..."
    args=()
    for i in $(seq 0 56); do
        off=$((i * 0x2000000)); n=$((0x2000000)); [ $i = 56 ] && n=$((0x800000))
        k=$(printf 'chroma_s%02d' $i)
        args+=("$k" "$(printf 'if ext4partload mmc 0:29 25000000 /chroma/ota-probe/system.img %x %x; then mmc write.p.continue 0x25000000 system 0x%x 0x%x 0; else setenv chroma_rs e%02d; fi' $off $n $((off/512)) $n $i)")
    done
    ENV set "${args[@]}" chroma_rs ok >/dev/null || exit 1
    ENV get | grep -E '^chroma_s(00|01|56)='
    { echo 'setenv chroma_trail ${chroma_trail}P'; echo saveenv
      for i in $(seq 0 56); do printf 'run chroma_s%02d\n' $i; done
      echo 'setenv chroma_trail ${chroma_trail}S${chroma_rs}'
      echo 'setenv chroma_probe ${chroma_probe}r'
      echo 'setenv chroma_probe_env u${upgrade_mode}-m${MstarUpgrade_complete}-o${OadUpgradeStatus}-s${upgrade_status}-i${UpgradeImage}'
      echo 'setenv chroma_armed 0'; echo 'setenv upgrade_mode null'; echo 'setenv MstarUpgrade_complete 1'
      echo 'setenv OadUpgradeStatus finish'; echo saveenv; echo reset; } > "$TXT"
    echo "SETUP OK ($(wc -l < $TXT | tr -d ' ') script lines)";;
clean)
    S=/private/tmp/claude-501/s/338894539396/scratchpad
    rt "head -c $TOTAL /dev/block/by-name/system | sha256sum" 900 > $S/sha-c.txt & bar "sha256 of the partition" $! 60
    b=$(cut -c1-64 $S/sha-c.txt)
    [ "$b" = "$(cat /private/tmp/claude-501/s/338894539396/scratchpad/syssame.sha)" ] && echo "system partition unchanged" || echo "WARNING: system partition changed ($b)"
    rt "rm -rf $D; sync"
    args=(); for k in $(keys) chroma_rs; do args+=("$k" ""); done
    ENV set "${args[@]}" >/dev/null && echo "CLEAN OK";;
*) echo "usage: $0 setup|clean"; exit 2;;
esac
