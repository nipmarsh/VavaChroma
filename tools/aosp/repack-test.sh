#!/bin/bash
# Re-packs the VAVA apps (patch-vava-apks.sh) and installs the given ones on the projector with adb, with
# a one-line progress bar sized to the terminal. Persistent apps (AutoPair) cannot be installed this way.
# usage: tools/aosp/repack-test.sh GFSettings [GFBootWizard ...]
. "$(dirname "$0")/../config.sh"
cd "$(dirname "$0")"
P=device/chroma/prebuilt/vava9
APPS="GFSettings GFBootWizard AutoPair AVS MtkNetworkMonitorService ProjectorSettings EAirPlay Launcher LiveTV"
NAPPS=$(echo $APPS | wc -w | tr -d " ")
LOG=$CHROMA_LOGS/repack-test.log
line() {
    local cols w f i b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
START=$(date +%s)
./patch-vava-apks.sh > "$LOG" 2>&1 &
pid=$!
total=$((NAPPS + $#))
while kill -0 $pid 2>/dev/null; do
    n=0; for a in $APPS; do [ "$(stat -f %m $P/$a.apk 2>/dev/null || echo 0)" -ge "$START" ] && n=$((n + 1)); done
    line $((n * 100 / total)) "Re-pack of the VAVA apps: $n/$NAPPS"
    sleep 1
done
wait $pid || { echo; echo "RE-PACK FAILED:"; grep -E "rror|not found|FAIL" "$LOG" | tail -10; exit 1; }
k=$NAPPS
for a in "$@"; do
    line $((k * 100 / total)) "Installing $a"
    bash ./adb-install-test.sh tools/aosp/$P/$a.apk >> "$LOG" 2>&1 || { echo; echo "INSTALL FAILED: $a"; tail -3 "$LOG"; exit 1; }
    k=$((k + 1))
done
line 100 "Done: $*"; echo
grep -E "Interface|compat:" "$LOG"
