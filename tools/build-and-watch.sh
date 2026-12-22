#!/bin/sh
# Builds the Android 13 system image and shows its progress as a % bar.
# Usage: tools/build-and-watch.sh <version name, e.g. v5h>   -> $CHROMA_IMAGES/system-<version>.img
. "$(dirname "$0")/config.sh"
V=${1:?version name}
mkdir -p "$CHROMA_LOGS"; LOG=$CHROMA_LOGS/build-$V.log
cd "$(dirname "$0")/aosp" || exit 1
# Android 16 S1 (CHROMA_S1_MINIMAL, default 1 on 16) ships no VAVA apps, so the re-pack is
# skipped. It works on 16 (android-smali, smali-baksmali), but only into a copy of the VAVA apps (CHROMA_VENDOR).
# With the apps (CHROMA_S1_MINIMAL=0), CHROMA_REPACK=1 re-packs into that copy first; build.sh installs from it.
if [ "$CHROMA_ANDROID" = 16 ] && { [ "${CHROMA_S1_MINIMAL:-1}" = 1 ] || [ "$CHROMA_REPACK" != 1 ]; }; then
    (echo "== Android 16: re-pack skipped" && ./build.sh) > "$LOG" 2>&1 &
else
    ([ "$CHROMA_ANDROID" != 16 ] || export CHROMA_VENDOR="${CHROMA_VAVA16:-$HOME/chroma-work/vava16}"; ./patch-vava-apks.sh && ./build.sh) > "$LOG" 2>&1 &
fi
bash ../watch-build.sh "$LOG" $!
wait
if [ -z "$CHROMA_MODULES" ] && grep -aq "BUILD DONE" "$LOG"; then
    cp "$CHROMA_IMAGES/system.img" "$CHROMA_IMAGES/system-$V.img"
    echo "Saved as $CHROMA_IMAGES/system-$V.img"
fi
