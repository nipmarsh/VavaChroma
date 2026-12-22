#!/bin/sh
# Writes a system image to the projector over the network (Android 13 already installed, root adb):
# stages it on /data, checks it, stops Android, then copies it to the system partition and checks
# what was written, in one projector command (short window). Then restart: tools/watch-boot.sh reboot
# Usage: tools/write-system.sh $CHROMA_IMAGES/system-vN.img
set -e
. "$(dirname "$0")/config.sh"
chroma_need_ip
IMG=${1:?system image}
export ANDROID_SERIAL=$CHROMA_SERIAL
A=$ADB
N=$(filesize "$IMG"); SUM=$(sha1 "$IMG")
echo "Image $IMG: $N bytes, sha1 $SUM"
$A connect "$CHROMA_SERIAL" >/dev/null; $A root >/dev/null; sleep 3; $A connect "$CHROMA_SERIAL" >/dev/null
# The system partition, found by name (by-name link of the MStar eMMC).
P=$($A shell 'readlink -f /dev/block/by-name/system 2>/dev/null || readlink -f /dev/block/platform/*/by-name/system' | tr -d '\r')
case "$P" in /dev/block/mmcblk0p*) ;; *) echo "System partition not found (got '$P'): nothing written"; exit 1 ;; esac
echo "1/3 Copying the image to /data/local/tmp"
$A push "$IMG" /data/local/tmp/chroma-system.img
echo "2/3 Checking the copy on the projector..."
DEV=$($A shell "sha1sum /data/local/tmp/chroma-system.img" | cut -d' ' -f1)
[ "$DEV" = "$SUM" ] || { echo "COPY_MISMATCH: stopping, nothing written"; exit 1; }
echo "3/3 Stopping Android and writing $P..."
# Once dd has overwritten the partition, the running Android has lost its own /system: no new program can
# start (not even a shell). So: dd, then adb itself writes the restart trigger, and what was written is
# checked from the new Android once it is up.
# The progress comes from the partition's own write counter, read with shell builtins only (no program can start
# then: the 1 s pause is a read on an empty pipe).
OUT="${TMPDIR:-/tmp}/chroma-dd.$$"
$A shell "stop; sync; F=/data/local/tmp/tick; rm -f \$F; mkfifo \$F; exec 3<>\$F; T=/sys/class/block/${P##*/}/stat; read -r a b c d e f g0 r < \$T
dd if=/data/local/tmp/chroma-system.img of=$P bs=4194304 conv=fsync & p=\$!
while kill -0 \$p 2>/dev/null; do read -r a b c d e f g r < \$T; print \"W \$((g-g0))\"; read -t 1 -u3 x; done; wait \$p; print \"dd_exit=\$?\"" 2>&1 | tr -d '\r' | tee "$OUT" | while read -r w v; do
    [ "$w" = W ] || continue
    c=$({ tput cols 2>/dev/tty; } 2>/dev/null); c=${c:-60}; m=$((v / 2048)); t=$((N / 1048576)); [ $m -gt $t ] && m=$t
    q=$((c - 32)); [ $q -lt 5 ] && q=5; f=$((q * m / t))
    printf '\r\033[K[%s%s] %3d%%  %d / %d MB' "$(printf '%*s' $f '' | tr ' ' '#')" "$(printf '%*s' $((q - f)) '' | tr ' ' '.')" $((m * 100 / t)) $m $t
done; echo
grep -q "dd_exit=0" "$OUT" || { grep -v "^W" "$OUT"; echo "WRITE_FAILED: dd did not finish. Don't restart: run this script again."; exit 1; }
rm -f "$OUT"
echo "Restarting the projector..."
B="${TMPDIR:-/tmp}/chroma-b"; printf b > "$B"
$A push "$B" /proc/sysrq-trigger >/dev/null 2>&1 || true; rm -f "$B"
# This restart is not announced to the firmware, so the projector can land in standby: wake it (voice, power button).
echo "If it stays off, wake it."
# CHROMA_BOOT_SERIAL: its address once started, when that is another one (Android 16 bring-up: 192.168.1.250 while stuck)
CHROMA_SERIAL=${CHROMA_BOOT_SERIAL:-$CHROMA_SERIAL}; export ANDROID_SERIAL=$CHROMA_SERIAL
sleep 15; i=0
until $A connect "$CHROMA_SERIAL" 2>/dev/null | grep -q "connected" && [ "$($A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
    i=$((i+5)); [ $i -gt 600 ] && { echo "No answer after 10 min: look at the projector's screen"; exit 1; }
    printf '\rWaiting for Android to start... %3d s' $i; sleep 5
done; echo
$A root >/dev/null 2>&1; sleep 3; $A connect "$CHROMA_SERIAL" >/dev/null 2>&1
W=$($A shell "head -c $N $P | sha1sum" | cut -d' ' -f1)
echo "written $W"
[ "$W" = "$SUM" ] && echo WRITE_OK || { echo "WRITE_CHECK_FAILED: the partition doesn't match the image; write it again"; exit 1; }
