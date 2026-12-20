#!/bin/sh
# Copies the toolbox to a USB stick already formatted (FAT32: the projector may not see exFAT), without erasing
# anything on it:
#   sh tools/copy-to-usb.sh <stick folder>   (macOS /Volumes/<STICK>, Linux /media/$USER/<STICK>)
# Then, on the projector: plug the stick, open it in the file manager, open chroma-toolbox.apk.
set -eu
cd "$(dirname "$0")/.."
VOL=${1:-}
if [ -z "$VOL" ] || [ ! -d "$VOL" ]; then
    echo "usage: sh tools/copy-to-usb.sh <stick folder>" >&2
    ls -d /Volumes/* /media/"$USER"/* /run/media/"$USER"/* 2>/dev/null >&2
    exit 1
fi
[ -f build/chroma-toolbox.apk ] || sh tools/build-apk.sh
cp build/chroma-toolbox.apk "$VOL/chroma-toolbox.apk"
cp docs/README-USB.txt "$VOL/README-chroma-toolbox.txt"
sync
echo "Copied to $VOL:"
ls -l "$VOL/chroma-toolbox.apk" "$VOL/README-chroma-toolbox.txt"
