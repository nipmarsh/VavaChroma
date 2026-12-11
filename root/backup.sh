#!/bin/sh
# Read-only dump of every partition of the VAVA Chroma except userdata and cache, through ADB and "su".
# Each image is checked by sha1 against the projector. Writes nothing to the projector.
#   sh root/backup.sh <projector-ip> <output-folder>     (~2.5 GB)
# The images contain the device's own keys and certificates (tvcertificate, keybin, eeprom_a, factory_a):
# keep them private, never publish them.
set -eu
IP=${1:?projector IP}
OUT=${2:?output folder}
ADB=${ADB:-adb}
command -v "$ADB" >/dev/null || ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" connect "$IP:5555" >/dev/null
a() { "$ADB" -s "$IP:5555" "$@"; }
[ "$(a shell 'su 0 id -u' | tr -d '\r')" = 0 ] || { echo "no root through su on $IP"; exit 1; }
mkdir -p "$OUT"
cd "$OUT"
bad=0
for n in $(a shell 'ls /dev/block/by-name' | tr -d '\r') mmcblk0boot0 mmcblk0boot1; do
    case "$n" in userdata|cache) continue ;; esac
    dev=/dev/block/by-name/$n
    case "$n" in mmcblk0boot*) dev=/dev/block/$n ;; esac
    a exec-out "su 0 dd if=$dev bs=1m 2>/dev/null" > "$n.img"
    remote=$(a shell "su 0 sha1sum $dev" | cut -d' ' -f1)
    local_=$(shasum -a 1 "$n.img" | cut -d' ' -f1)
    if [ "$remote" = "$local_" ]; then echo "OK  $n $(wc -c < "$n.img") $local_"
    else echo "BAD $n"; bad=1; fi
done | tee backup-log.txt
a shell 'getprop; cat /proc/partitions; su 0 cat /proc/cmdline' > device-info.txt
grep -q '^BAD' backup-log.txt && { echo "some images do not match: run it again"; exit 1; }
echo "backup complete in $OUT"
