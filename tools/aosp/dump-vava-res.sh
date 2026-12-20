#!/bin/bash
# Dumps VAVA's string resources (AutoPair, and GFBootWizard when it is in the vendor folder) for the text tests
# and for comparing our own strings. aapt2 comes from the Android SDK build-tools on this computer, so it needs no
# docker and takes about a second. Output (build/ is git-ignored, read by tools/tests only):
#   build/vava-res/<App>.res.txt   aapt2 dump resources
# usage: tools/aosp/dump-vava-res.sh
set -e
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"
AAPT2=
for d in "${ANDROID_HOME:-/nonexistent}/build-tools" "$HOME/Library/Android/sdk/build-tools" "$HOME/Android/Sdk/build-tools"; do
    [ -d "$d" ] && for v in $(ls "$d" | sort -V -r); do [ -x "$d/$v/aapt2" ] && { AAPT2=$d/$v/aapt2; break 2; }; done
done
[ -n "$AAPT2" ] || { echo "aapt2 not found (install the Android SDK build-tools)" >&2; exit 1; }
OUT=build/vava-res; mkdir -p "$OUT"
n=0
for app in AutoPair GFBootWizard; do
    apk=$CHROMA_VENDOR/$app.apk.orig; [ -f "$apk" ] || apk=$CHROMA_VENDOR/$app.apk
    [ -f "$apk" ] || { echo "skip $app: not in $CHROMA_VENDOR"; continue; }
    "$AAPT2" dump resources "$apk" > "$OUT/$app.res.txt"
    echo "$app: $OUT/$app.res.txt ($(wc -l < "$OUT/$app.res.txt" | tr -d ' ') lines)"; n=$((n + 1))
done
[ $n -gt 0 ] || { echo "no VAVA app found" >&2; exit 1; }
