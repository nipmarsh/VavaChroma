#!/bin/bash
# Live status of the projector in the terminal, no Claude tokens used.
#   watch-projector.sh                  -> wait until adb answers, show elapsed time and Android version
#   watch-projector.sh FILE TOTAL_BYTES -> progress bar of an upload to FILE on the projector
. "$(dirname "$0")/config.sh"
chroma_need_ip
adb() { "$ADB" "$@"; }
E=${E:-$CHROMA_SERIAL}; start=$(date +%s)
q() { timeout 15 adb -s $E shell "su 0 $1" 2>/dev/null | tr -d '\r'; }
if [ $# -eq 2 ]; then
  while :; do
    h=$(q "stat -c %s $1"); h=${h:-0}; p=$((h*100/$2)); f=$((p*40/100))
    bar=$(printf '%*s' $f '' | tr ' ' '#')$(printf '%*s' $((40-f)) '' | tr ' ' '.')
    printf '\r[%s] %3d%%  %d / %d MB  %ds ' "$bar" $p $((h/1000000)) $(($2/1000000)) $(( $(date +%s)-start ))
    [ "$h" = "$2" ] && { echo; echo "Upload complete."; break; }
    sleep 5
  done
else
  while :; do
    adb connect $E >/dev/null 2>&1
    v=$(q "getprop ro.build.version.release")
    t=$(( $(date +%s)-start ))
    if [ -n "$v" ]; then echo; echo "Projector is up: Android $v after $((t/60))m$((t%60))s"; break; fi
    printf '\rWaiting for the projector (flashing / starting)... %dm%02ds ' $((t/60)) $((t%60))
    sleep 5
  done
fi
