#!/bin/bash
# Copies VAVA's apps and libraries from YOUR projector into the build (they are proprietary: the
# repository does not hold them). Do it while the projector still runs VAVA's Android 9, or from a
# backup of its system partition made with root/chroma-root.py backup.
#   tools/aosp/extract-vava.sh                 from the projector over the network (CHROMA_IP, USB debugging on)
#   tools/aosp/extract-vava.sh <system.img>    from a backup image of the system partition
# Then tools/aosp/prepare-vava.py prepares them (see there for what it changes).
set -euo pipefail
. "$(dirname "$0")/../config.sh"
HERE=$(cd "$(dirname "$0")" && pwd)
ST=$CHROMA_DATA/vava-stock; mkdir -p "$ST"
LIST=$(python3 "$HERE/prepare-vava.py" --list)
if [ $# -eq 1 ]; then
    chroma_docker
    # The image goes in and the files come out as streams: Docker on macOS cannot mount other disks.
    docker run --rm -i --platform linux/amd64 -e LIST="$LIST" "$CHROMA_DOCKER_IMAGE" bash -c '
        cat > /system.img
        echo "$LIST" | while read -r line; do for p in $line; do mkdir -p /s/$(dirname $p)
            debugfs -R "dump /system/$p /s/$p" /system.img 2>/dev/null; [ -s /s/$p ] && break; rm -f /s/$p; done; done
        tar -C /s -cf - .' < "$1" | tar -C "$ST" -xf -
else
    chroma_need_ip
    "$ADB" connect "$CHROMA_SERIAL" >/dev/null
    [ "$("$ADB" -s "$CHROMA_SERIAL" shell getprop ro.build.version.release | tr -d '\r')" = 9 ] \
        || { echo "The projector must run VAVA's Android 9 (or give a system.img backup)" >&2; exit 1; }
    n=$(echo "$LIST" | wc -l); i=0
    echo "$LIST" | while read -r line; do
        i=$((i+1)); printf '\r[%3d%%] %s ' $((i*100/n)) "${line%% *}"
        for p in $line; do mkdir -p "$ST/$(dirname $p)"
            "$ADB" -s "$CHROMA_SERIAL" pull "/system/$p" "$ST/$p" >/dev/null 2>&1 && break; done
    done; echo
fi
python3 "$HERE/prepare-vava.py" "$ST"
