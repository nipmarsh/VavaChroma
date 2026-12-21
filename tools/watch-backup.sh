#!/bin/bash
# Follows the Chroma Toolbox's "Back up to USB" on the projector from this computer (network ADB): one line,
# redrawn in place, with the step, its bar and the part being copied or checked. Ends on DONE or FAIL.
# Usage: tools/watch-backup.sh
. "$(dirname "$0")/config.sh"
SER=${CHROMA_SERIAL:-$CHROMA_IP:5555}
F=/sdcard/Android/data/org.vavachroma.toolbox/files/backup-status.txt
NAMES=("" "check the stick" "copy" "read back + compare" "finish")
while :; do
    s=$("$ADB" -s "$SER" shell cat $F 2>&1 | tr -d '\r')
    set -- $s
    c=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    case $1 in
        STEP)
            p=$(( $3 * 100 / ($4 > 0 ? $4 : 1) )); w=$((c - 70)); [ $w -lt 10 ] && w=10; [ $w -gt 40 ] && w=40
            f=$((p * w / 100))
            bar=$(printf '%*s' $f '' | tr ' ' '#')$(printf '%*s' $((w - f)) '' | tr ' ' '.')
            t=$(printf 'step %s/4 %s [%s] %3d%%  %s / %s MB  part %s/%s %s' "$2" "${NAMES[$2]}" "$bar" $p \
                $(( $3 / 1024 )) $(( $4 / 1024 )) "$5" "$6" "$7")
            printf '\r\033[K%s' "${t:0:$((c - 1))}" ;;
        DONE) printf '\r\033[KBACKUP DONE: %s\n' "${s#DONE }"; exit 0 ;;
        FAIL) printf '\r\033[KBACKUP FAILED at step %s: %s\n' "$2" "${s#FAIL ? }"; exit 1 ;;
        *) printf '\r\033[Kwaiting: %s' "${s:0:$((c - 12))}" ;;
    esac
    sleep 2
done
