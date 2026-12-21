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
# The paths a patch file creates (a "diff --git a/X b/X" block followed by "new file mode"), one per line.
created_paths() {
    [ -f "$1" ] || return 0
    awk '/^diff --git /{p=$4; sub(/^b\//,"",p); next} /^new file mode/{if(p!="")print p; p=""}' "$1"
}
if [ "${1:-}" = --export ]; then
    work=$(mktemp -d "${TMPDIR:-/tmp}/export-patches.XXXXXX")
    trap 'rm -rf "$work"' EXIT
    bad=0
    todo=
    for p in $PROJECTS; do
        f=$PATCHES/$(echo $p | tr / -).diff
        n=$(echo $p | tr / -)
        created=$(created_paths "$f")
        # files the current patch creates are untracked in the tree: mark them (intent-to-add) so the diff has them
        marked=
        if [ -n "$created" ]; then
            marked=$($D git -C /aosp/$p ls-files --others --exclude-standard -- $created)
            [ -z "$marked" ] || $D git -C /aosp/$p add -N -- $marked
        fi
        rc=0
        $D git -C /aosp/$p diff --binary --full-index > "$work/$n.diff" || rc=$?
        [ -z "$marked" ] || $D git -C /aosp/$p reset -q -- $marked
        [ $rc = 0 ] || { echo "git diff failed in $p"; exit 1; }
        if [ ! -s "$work/$n.diff" ]; then
            if [ -s "$f" ]; then
                echo "EXPORT CHANGED THE FILE LIST of $f: export is EMPTY, lost ${created:-everything}"
                bad=1
            fi
            [ -e "$f" ] || { echo "nothing to save in $p"; continue; }
        else
            lost=$(created_paths "$work/$n.diff" | sort > "$work/new.txt"; printf '%s\n' $created | sort | comm -23 - "$work/new.txt")
            if [ -n "$lost" ]; then
                echo "EXPORT CHANGED THE FILE LIST of $f: lost $(echo $lost)"
                bad=1
            fi
        fi
        todo="$todo $p"
    done
    if [ $bad != 0 ]; then echo "nothing was saved"; exit 1; fi
    for p in $todo; do
        n=$(echo $p | tr / -)
        mv "$work/$n.diff" "$PATCHES/$n.diff"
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
        made=$(created_paths "${e#*:}")
        [ -z "$made" ] || $D git -C "/aosp/${e%%:*}" reset -q -- $made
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
