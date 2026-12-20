#!/bin/bash
# Applies our changes to the Android 13 source (patches/<project path with - for />.diff).
# A patch already applied is skipped, so this is safe to run again (after sync.sh, for example).
# Only say whether the tree holds exactly the patches (changes nothing): tools/aosp/apply-patches.sh --check
# Save the tree's current changes back into patches/: tools/aosp/apply-patches.sh --export
set -euo pipefail
. "$(dirname "$0")/../config.sh"
chroma_docker
cd "$(dirname "$0")"
PROJECTS="build/make build/soong cts frameworks/base packages/apps/TvSettings packages/modules/Bluetooth packages/modules/Connectivity packages/modules/Wifi system/core system/sepolicy"
D="docker run --rm -i --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp $CHROMA_DOCKER_IMAGE"
if [ "${1:-}" = --export ]; then
    for p in $PROJECTS; do
        $D git -C /aosp/$p diff --binary --full-index > "patches/$(echo $p | tr / -).diff"
        echo "saved $p"
    done
    exit 0
fi
if [ "${1:-}" = --check ]; then
    bad=0
    for f in patches/*.diff; do
        [ -s "$f" ] || continue
        d=
        for p in $PROJECTS; do [ "$(echo $p | tr / -).diff" = "$(basename "$f")" ] && d=$p; done
        if [ -z "$d" ]; then echo "no project for $f"; bad=1
        elif ! $D git -C "/aosp/$d" apply --check -R < "$f"; then echo "NOT in the source tree: $f"; bad=1; fi
    done
    [ $bad = 0 ] && echo "source tree holds every patch"
    exit $bad
fi
for p in $PROJECTS; do
    f=patches/$(echo $p | tr / -).diff
    [ -s "$f" ] || continue
    if $D git -C /aosp/$p apply --check -R < "$f" 2>/dev/null; then echo "already applied: $p"; continue; fi
    $D git -C /aosp/$p apply < "$f"
    echo "applied: $p"
done
echo "PATCHES DONE"
