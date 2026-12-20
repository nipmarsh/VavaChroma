#!/bin/bash
# Applies our changes to the Android source (CHROMA_ANDROID: 13 or 16) (patches/ or patches-16/, <project path with - for />.diff).
# A patch already applied is skipped, so this is safe to run again (after sync.sh, for example).
# Only say whether the tree holds exactly the patches (changes nothing): tools/aosp/apply-patches.sh --check
# Undo every patch (before syncing to another Android version): tools/aosp/apply-patches.sh --revert
#   Checks that all of them revert first and changes nothing when one does not; files a patch added are removed.
# Save the tree's current changes back into patches/: tools/aosp/apply-patches.sh --export
set -euo pipefail
. "$(dirname "$0")/../config.sh"
chroma_docker
chroma_tree_check || exit 1
cd "$(dirname "$0")"
PROJECTS=$CHROMA_PROJECTS
PATCHES=$CHROMA_PATCH_DIR
D="docker run --rm -i --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp $CHROMA_DOCKER_IMAGE"
if [ "${1:-}" = --export ]; then
    for p in $PROJECTS; do
        $D git -C /aosp/$p diff --binary --full-index > "$PATCHES/$(echo $p | tr / -).diff"
        echo "saved $p"
    done
    exit 0
fi
if [ "${1:-}" = --check ]; then
    bad=0
    for f in "$PATCHES"/*.diff; do
        [ -s "$f" ] || continue
        d=
        for p in $PROJECTS; do [ "$(echo $p | tr / -).diff" = "$(basename "$f")" ] && d=$p; done
        if [ -z "$d" ]; then echo "no project for $f"; bad=1
        elif ! $D git -C "/aosp/$d" apply --check -R < "$f"; then echo "NOT in the source tree: $f"; bad=1; fi
    done
    [ $bad = 0 ] && echo "source tree holds every patch"
    exit $bad
fi
if [ "${1:-}" = --revert ]; then
    list=
    for f in "$PATCHES"/*.diff; do
        [ -s "$f" ] || continue
        d=
        for p in $PROJECTS; do [ "$(echo $p | tr / -).diff" = "$(basename "$f")" ] && d=$p; done
        [ -n "$d" ] || { echo "no project for $f"; exit 1; }
        list="$list $d:$f"
    done
    for e in $list; do
        $D git -C "/aosp/${e%%:*}" apply --check -R < "${e#*:}" || { echo "cannot revert ${e#*:}: nothing was reverted"; exit 1; }
    done
    for e in $list; do
        $D git -C "/aosp/${e%%:*}" apply -R < "${e#*:}"
        echo "reverted: ${e%%:*}"
    done
    echo "REVERT DONE"
    exit 0
fi
for p in $PROJECTS; do
    f=$PATCHES/$(echo $p | tr / -).diff
    [ -s "$f" ] || continue
    if $D git -C /aosp/$p apply --check -R < "$f" 2>/dev/null; then echo "already applied: $p"; continue; fi
    $D git -C /aosp/$p apply < "$f"
    echo "applied: $p"
done
echo "PATCHES DONE"
