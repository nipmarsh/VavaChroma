#!/bin/bash
# Fake adb for tools/tests/test_ota_night_check.py: canned answers of a good v8 device; env knobs break one thing each.
# Knobs: FAKE_OTA_MODE (binary mode, default 755), FAKE_NO_OTA=1 (binary missing), FAKE_SERIAL, FAKE_VERSION, FAKE_STATE,
# FAKE_NO_ROOT=1, FAKE_OTA_DIR_MODE, FAKE_LEAK_MODE (mode of a stray child folder), FAKE_MIK_MODE, FAKE_NO_BOOTED=1,
# FAKE_ERR_LINE=1, FAKE_NO_3RD=1, FAKE_NO_FRESH=1, FAKE_INC="uid mode",
# FAKE_FALLBACK (word, default ok; "none" = file missing), FAKE_FALLBACK_MODE (default "644 root:root"), FAKE_STATUS (default "IDLE 1"),
# FAKE_RBASKS=1 (rb-asks file present). Every call goes to $FAKE_DIR/calls.log.
D=${FAKE_DIR:?}; mkdir -p "$D"
[ "$1" = -s ] && shift 2
echo "$*" >> "$D/calls.log"
if [ "$1" = logcat ]; then
    echo "12-17 20:00:00.000 I/ChromaProbe(1): boot token 3 written"
    [ -z "${FAKE_NO_BOOTED:-}" ] && echo "12-17 20:00:01.000 I/ChromaProbe(1): chroma-ota booted done"
    [ -n "${FAKE_ERR_LINE:-}" ] && echo "12-17 20:00:02.000 E/chroma-ota(9): env load failed"
    exit 0
fi
[ "$1" = shell ] || exit 0
shift; c="$*"
case "$c" in
  "getprop sys.boot_completed") echo 1; exit;;
  "getprop ro.debuggable") echo 1; exit;;
  "getprop ro.chroma.ota.serial") echo "${FAKE_SERIAL:-1}"; exit;;
  "getprop ro.chroma.version") echo "${FAKE_VERSION:-1.0.0}"; exit;;
  "getprop sys.chroma.ota") echo "${FAKE_STATE:-idle}"; exit;;
  "stat -c '%a %U:%G' /system/bin/chroma-ota"*)
      [ -n "${FAKE_NO_OTA:-}" ] && echo "stat: '/system/bin/chroma-ota': No such file or directory" || echo "${FAKE_OTA_MODE:-755} root:shell"; exit;;
  "dumpsys package org.prism.projector")
      echo "    userId=10123"; echo "    gids=[3003, 1026]"; exit;;
  "su 0 sh -c 'id -u'") [ -n "${FAKE_NO_ROOT:-}" ] && echo "su: not found" || echo 0; exit;;
esac
[ -n "${FAKE_NO_ROOT:-}" ] && exit 0
case "$c" in
  *"stat -c \"%a %U:%G %F|%n\" /data/chroma"*)
      echo "711 root:root directory|/data/chroma"
      echo "700 root:root directory|/data/chroma/a16log"
      echo "700 root:root directory|/data/chroma/probe"
      echo "600 root:root regular file|/data/chroma/bootok"
      echo "${FAKE_OTA_DIR_MODE:-711} root:root directory|/data/chroma/ota"
      [ -n "${FAKE_LEAK_MODE:-}" ] && echo "$FAKE_LEAK_MODE root:root directory|/data/chroma/a9data"
      exit;;
  *"find /data/chroma/probe"*) [ -z "${FAKE_NO_FRESH:-}" ] && echo "/data/chroma/a16log/boot3/logcat.txt"; exit;;
  *"ls -d /data/chroma/probe"*) echo /data/chroma/probe; echo /data/chroma/a16log; exit;;
  *"stat -c \"%u %a\" /data/chroma/ota/incoming"*) echo "${FAKE_INC:-10123 700}"; exit;;
  *"stat -c \"%a %s bytes\" /data/chroma/ota/status"*) echo "644 21 bytes"; exit;;
  *"head -c 120 /data/chroma/ota/status"*) echo "${FAKE_STATUS:-IDLE 1}"; exit;;
  *"stat -c \"%a %U:%G\" /data/chroma/ota/fallback"*)
      [ "${FAKE_FALLBACK:-ok}" = none ] && echo "stat: '/data/chroma/ota/fallback': No such file or directory" || echo "${FAKE_FALLBACK_MODE:-644 root:root}"; exit;;
  *"head -c 40 /data/chroma/ota/fallback"*) [ "${FAKE_FALLBACK:-ok}" = none ] || echo "${FAKE_FALLBACK:-ok}"; exit;;
  *"ls -d /data/chroma/ota/rb-asks"*) [ -n "${FAKE_RBASKS:-}" ] && echo /data/chroma/ota/rb-asks; exit;;
  *"ls -ln /data/chroma/ota"*) echo "-rw-r--r-- 1 0 0 21 2026-12-17 20:00 status"; exit;;
  *"dmesg"*) echo "[ 12.3] init: starting service chroma-ota"; exit;;
  *"tail -n 8 /data/chroma/ota/log"*) echo "1781000000 booted: ok"; exit;;
  *"stat -c \"%a %U:%G %g %n\" /dev/mik/*"*)
      echo "${FAKE_MIK_MODE:-660} system:drmrpc 1026 /dev/mik/sys"; echo "660 system:drmrpc 1026 /dev/mik/flash"; exit;;
  *"grep -H PARTNAME=3rd_rw"*) [ -z "${FAKE_NO_3RD:-}" ] && echo "/sys/class/block/mmcblk0p20/uevent:PARTNAME=3rd_rw"; exit;;
  *"cat /sys/class/block/mmcblk0p20/uevent"*) printf 'MAJOR=179\nMINOR=20\nPARTNAME=3rd_rw\n'; exit;;
  *"grep \" /data \" /proc/mounts"*) echo "/dev/block/dm-4 /data ext4 rw 0 0"; exit;;
  *"command -v"*) exit;;
  *"grep -H . /proc/fs/ext4"*) echo "/proc/fs/ext4/dm-4/options:rw"; exit;;
esac
exit 0
