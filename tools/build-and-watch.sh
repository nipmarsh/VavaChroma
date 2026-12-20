#!/bin/sh
# Builds the Android 13 system image and shows its progress as a % bar.
# Usage: tools/build-and-watch.sh <version name, e.g. v5h>   -> $CHROMA_IMAGES/system-<version>.img
. "$(dirname "$0")/config.sh"
V=${1:?version name}
mkdir -p "$CHROMA_LOGS"; LOG=$CHROMA_LOGS/build-$V.log
cd "$(dirname "$0")/aosp" || exit 1
(./patch-vava-apks.sh && ./build.sh) > "$LOG" 2>&1 &
bash ../watch-build.sh "$LOG" $!
wait
if [ -z "$CHROMA_MODULES" ] && grep -aq "BUILD DONE" "$LOG"; then
    cp "$CHROMA_IMAGES/system.img" "$CHROMA_IMAGES/system-$V.img"
    echo "Saved as $CHROMA_IMAGES/system-$V.img"
fi
