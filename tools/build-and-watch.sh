#!/bin/sh
# Builds the Android 13 system image and shows its progress as a % bar.
# Usage: tools/build-and-watch.sh <version name, e.g. v5h>   -> $CHROMA_IMAGES/system-<version>.img
. "$(dirname "$0")/config.sh"
V=${1:?version name}
mkdir -p "$CHROMA_LOGS"; LOG=$CHROMA_LOGS/build-$V.log
cd "$(dirname "$0")/aosp" || exit 1
# Android 16 S1 (CHROMA_S1_MINIMAL, default 1 on 16) ships no VAVA apps, and 16 has no smali/baksmali
# (external/smali was removed): skip the re-pack. The app port (plan task 11) must bring smali back first.
if [ "$CHROMA_ANDROID" = 16 ] && [ "${CHROMA_S1_MINIMAL:-1}" = 1 ]; then
    (echo "== Android 16 S1: no VAVA apps, re-pack skipped" && ./build.sh) > "$LOG" 2>&1 &
else
    (./patch-vava-apks.sh && ./build.sh) > "$LOG" 2>&1 &
fi
bash ../watch-build.sh "$LOG" $!
wait
if [ -z "$CHROMA_MODULES" ] && grep -aq "BUILD DONE" "$LOG"; then
    cp "$CHROMA_IMAGES/system.img" "$CHROMA_IMAGES/system-$V.img"
    echo "Saved as $CHROMA_IMAGES/system-$V.img"
fi
