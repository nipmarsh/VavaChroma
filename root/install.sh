#!/bin/sh
# Chroma root install: fixes the VAVA Chroma's firmware from inside, through ADB and its userdebug "su".
#   sh root/install.sh <projector-ip> install     patched services.jar (CEC standby) + boot hook + root watcher
#   sh root/install.sh <projector-ip> uninstall   removes everything, back to VAVA's firmware
#   sh root/install.sh <projector-ip> patch-off   keeps the hook and watcher, drops the services.jar patch
#   sh root/install.sh <projector-ip> patch-on    brings the services.jar patch back
# Then restart the projector. What it writes:
#   /system/etc/init/chroma.rc, /system/etc/chroma/  (system partition, ~7 KB)
#   /data/chroma/services.jar                         (patched copy; the original is never modified)
# Only for firmware LV068_V1.8.5_20221020 (checked). Back up first: see README, "Root install".
set -eu
IP=${1:?projector IP}
CMD=${2:?install, uninstall, patch-off or patch-on}
FIRMWARE=LV068_V1.8.5_20221020.152858
HERE=$(cd "$(dirname "$0")" && pwd)
WATCHER=$HERE/chroma-cec-standby.sh              # release kit: everything in one folder
[ -f "$WATCHER" ] || WATCHER=$HERE/../app/assets/chroma-cec-standby.sh   # repository
ADB=${ADB:-adb}
command -v "$ADB" >/dev/null || ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" connect "$IP:5555" >/dev/null
a() { "$ADB" -s "$IP:5555" "$@"; }
root() { a shell "su 0 sh -c '$1'"; }

[ "$(a shell 'su 0 id -u' | tr -d '\r')" = 0 ] || { echo "no root through su on $IP"; exit 1; }
fw=$(a shell getprop ro.build.version.incremental | tr -d '\r')
[ "$fw" = "$FIRMWARE" ] || { echo "firmware $fw, not $FIRMWARE: stopping"; exit 1; }

case "$CMD" in
install)
    T=$(mktemp -d)
    trap 'rm -rf "$T"' EXIT
    if a shell "grep -q ' /system/framework/services.jar ' /proc/mounts"; then
        echo "patched services.jar already mounted: keeping /data/chroma/services.jar"
    else
        a pull /system/framework/services.jar "$T/orig.jar" >/dev/null
        python3 -I "$HERE/patch-services.py" "$T/orig.jar" "$T/services.jar"
    fi
    a shell 'rm -rf /data/local/tmp/chroma-install && mkdir /data/local/tmp/chroma-install'
    a push "$HERE/chroma.rc" "$HERE/chroma-hook.sh" "$WATCHER" \
        /data/local/tmp/chroma-install/ >/dev/null
    [ -f "$T/services.jar" ] && a push "$T/services.jar" /data/local/tmp/chroma-install/ >/dev/null
    root 'set -e; S=/data/local/tmp/chroma-install
        mount -o remount,rw /
        mkdir -p /system/etc/chroma
        cp $S/chroma.rc /system/etc/init/chroma.rc
        cp $S/chroma-hook.sh $S/chroma-cec-standby.sh /system/etc/chroma/
        chmod 644 /system/etc/init/chroma.rc; chmod 755 /system/etc/chroma; chmod 644 /system/etc/chroma/*
        chcon -R u:object_r:system_file:s0 /system/etc/init/chroma.rc /system/etc/chroma
        sync; mount -o remount,ro /
        mkdir -p /data/chroma; chmod 700 /data/chroma
        if [ -f $S/services.jar ]; then cp $S/services.jar /data/chroma/services.jar; chmod 644 /data/chroma/services.jar; fi
        rm -f /data/chroma/disabled /data/chroma/boots /data/chroma/zygote
        rm -rf $S; sync'
    # the watcher Chroma Toolbox started as the shell user gives way to the root one at the next start
    a shell 'sh /data/local/tmp/chroma-cec-standby.sh stop' >/dev/null 2>&1 || true
    echo "installed: restart the projector (adb -s $IP:5555 reboot); log: adb logcat -s ChromaHook ChromaCec"
    ;;
uninstall)
    root 'mount -o remount,rw /
        rm -f /system/etc/init/chroma.rc; rm -rf /system/etc/chroma
        sync; mount -o remount,ro /
        rm -rf /data/chroma; sync'
    echo "removed: restart the projector to unload it"
    ;;
patch-off)
    root 'touch /data/chroma/disabled'
    echo "services.jar patch off from the next start"
    ;;
patch-on)
    root 'rm -f /data/chroma/disabled /data/chroma/boots /data/chroma/zygote'
    echo "services.jar patch on from the next start"
    ;;
*)
    echo "unknown command: $CMD"; exit 1 ;;
esac
