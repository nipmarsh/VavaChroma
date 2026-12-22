#!/system/bin/sh
# Android 16 bring-up only (chroma-a16-eth.rc). netd flushes every routing rule each time it starts and ends its own
# list with "unreachable", so our address and rule are put back every 3 s. Stops, and takes its address away, once
# Android has started and has its own address on the cable.
[ "$(getprop ro.debuggable)" = 1 ] || exit 0
IP=192.168.1.250; NET=192.168.1.0/24; IF=eth0; said=
while :; do
    a=$(ip -4 -o addr show dev $IF 2>/dev/null)
    if [ "$(getprop sys.boot_completed)" = 1 ] && echo "$a" | grep "inet " | grep -qv "inet $IP/"; then
        ip addr del $IP/24 dev $IF 2>/dev/null
        ip rule del pref 500 2>/dev/null
        echo "chroma-eth: Android has the cable, fixed address removed" > /dev/kmsg
        exit 0
    fi
    ip link set $IF up 2>/dev/null
    case "$a" in *"inet $IP/"*) ;; *) ip addr add $IP/24 dev $IF 2>/dev/null ;; esac
    ip rule show 2>/dev/null | grep -q "^500:" || ip rule add to $NET lookup main pref 500 2>/dev/null
    s="carrier=$(cat /sys/class/net/$IF/carrier 2>/dev/null) adbd=$(getprop init.svc.adbd) port=$(getprop service.adb.tcp.port)"
    [ "$s" = "$said" ] || { echo "chroma-eth: $IP $s" > /dev/kmsg; said=$s; }
    sleep 3
done
