#!/bin/sh
# Restarts the projector (optional), waits for Android to finish starting, then shows live
# fan/laser temperature lines (AT+Temperature) so a cooling problem is seen at once.
# Usage: tools/watch-boot.sh [reboot]
. "$(dirname "$0")/config.sh"
chroma_need_ip
export ANDROID_SERIAL=$CHROMA_SERIAL
A=$ADB
if [ "$1" = reboot ]; then
    echo "Restarting the projector..."
    $A shell 'sync; echo b > /proc/sysrq-trigger' >/dev/null 2>&1
    sleep 10
fi
start=$(date +%s)
echo "Waiting for Android to start (usually about 90 s)..."
while :; do
    t=$(( $(date +%s) - start ))
    $A connect "$CHROMA_SERIAL" >/dev/null 2>&1
    b=$($A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    [ "$b" = 1 ] && break
    p=$(( t * 100 / 120 )); [ $p -gt 99 ] && p=99
    n=$(( p / 2 )); s=""; i=0
    while [ $i -lt 50 ]; do [ $i -lt $n ] && s="$s#" || s="$s."; i=$((i+1)); done
    printf '\r[%s] ~%2d%%  %3d s  %s' "$s" "$p" "$t" "${b:-no answer yet}"
    [ $t -gt 300 ] && { echo; echo "NOT STARTED after 300 s"; exit 1; }
    sleep 3
done
echo; echo "STARTED after $(( $(date +%s) - start )) s. Build: $($A shell getprop ro.build.date | tr -d '\r')"
echo "Live temperatures (Ctrl-C to stop):"
$A logcat -T 1 -v time 2>/dev/null | grep --line-buffered "AT+Temperature"
