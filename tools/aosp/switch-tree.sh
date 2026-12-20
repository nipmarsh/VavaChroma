#!/bin/bash
# Switches the source tree in the build volume between Android 13 and 16, in place (no second copy: the disk is too small).
# Usage: tools/aosp/switch-tree.sh 16|13 [--yes]
# Steps, one progress line (steps 1-7 as a percentage, repo's own percentage during the sync):
#   1 the tree is the version being left and holds exactly its patches (apply-patches.sh --check); the patches are
#     reverted (--revert: repo sync would fail or skip projects with uncommitted changes) and every project is clean
#   2 out/ is deleted (needs --yes; without it: its size, then stop)     3 fstrim gives the space back to the host disk
#   4 space report   5 repo init -b <tag>   6 sync.sh (13: `repo sync -l` first, the network only for what is missing)
#   7 apply-patches.sh
# Run again after an interruption: a tree already at the new tag skips to the sync; an out/ already gone needs no --yes.
set -uo pipefail
NEW=${1:-}; shift || true
YES=
for a in "$@"; do [ "$a" = --yes ] && YES=1 || { echo "unknown argument: $a" >&2; exit 1; }; done
case "$NEW" in 13) OLD=16 ;; 16) OLD=13 ;; *) echo "usage: $0 16|13 [--yes]" >&2; exit 1 ;; esac
HERE=$(cd "$(dirname "$0")" && pwd)
export CHROMA_ANDROID=$NEW   # the environment beats a CHROMA_ANDROID pinned in chroma.conf (config.sh)
. "$HERE/../config.sh"
. "$HERE/space-gate.sh"
tag_of() ( unset CHROMA_AOSP_TAG; export CHROMA_ANDROID=$1; . "$HERE/../config.sh"; echo "$CHROMA_AOSP_TAG" )
projects_of() ( export CHROMA_ANDROID=$1; . "$HERE/../config.sh"; echo "$CHROMA_PROJECTS" )
NEW_TAG=$(tag_of "$NEW"); OLD_TAG=$(tag_of "$OLD"); OLD_PROJECTS=$(projects_of "$OLD")
export CHROMA_AOSP_TAG=$NEW_TAG
chroma_docker
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp $CHROMA_DOCKER_IMAGE"
LOG=$(mktemp "${TMPDIR:-/tmp}/chroma-switch.XXXXXX"); trap 'rm -f "$LOG"; printf "\033[?25h"' EXIT
STEPS=7
step() { chroma_line $((($1 - 1) * 100 / STEPS)) "$1/$STEPS $2"; }   # step N TEXT
fail() { chroma_say "FAILED: $1"; [ -s "$LOG" ] && tail -15 "$LOG"; exit 1; }
# check_old / check_new: the tree is at the old / new version's tag (quiet)
check_at() { (export CHROMA_ANDROID=$1 CHROMA_AOSP_TAG=$2; chroma_tree_check) > "$LOG" 2>&1; }
# patches OLD_ARG: apply-patches.sh with the version being left
old_patches() { (export CHROMA_ANDROID=$OLD CHROMA_AOSP_TAG=$OLD_TAG; "$HERE/apply-patches.sh" "$1") > "$LOG" 2>&1; }
# dirty projects of the old tree, one per line (an unreadable project counts as dirty)
dirty_projects() {
    $D bash -c "cd /aosp; for p in $OLD_PROJECTS; do s=\$(git -C \$p status --porcelain 2>&1) || s=\"git failed\"; [ -n \"\$s\" ] && echo \$p; done; true"
}
printf '\033[?25l'

running=$(docker ps --format '{{.Names}}') || { chroma_say "docker is unreachable (is the colima VM running?)"; exit 1; }
if printf '%s\n' "$running" | grep -qx chroma-build; then
    chroma_say "a build is running (container chroma-build): stop it first"; exit 1
fi

step 1 "checking the tree ($OLD_TAG)"
at_new=
if check_at "$OLD" "$OLD_TAG"; then
    # out/ first: without --yes nothing at all is changed (not even the patches)
    size=$($D bash -c 'if [ -e /aosp/out ]; then du -sh /aosp/out; fi') || fail "cannot read the size of out/ (docker error)"
    size=${size%%[[:space:]]*}
    if [ -n "$size" ] && [ -z "$YES" ]; then
        chroma_say "out/ holds $size: run again with --yes to delete it"; exit 1
    fi
    if old_patches --check; then
        step 1 "reverting the Android $OLD patches"
        old_patches --revert || fail "apply-patches.sh --revert"
    fi   # (not holding the patches is fine when an earlier run already reverted them: the clean check decides)
    dirty=$(dirty_projects) || fail "git status in the tree"
    if [ -n "$dirty" ]; then
        chroma_say "FAILED: projects with changes that are not our patches (export or discard them first):"
        printf '%s\n' "$dirty"; exit 1
    fi
else
    msg_old=$(cat "$LOG")
    if check_at "$NEW" "$NEW_TAG"; then
        at_new=1; chroma_say "tree already at $NEW_TAG"
    else
        chroma_say "FAILED: the tree is neither $OLD_TAG nor $NEW_TAG"
        printf '%s\n%s\n' "$msg_old" "$(cat "$LOG")"; exit 1
    fi
fi

if [ -z "$at_new" ]; then
    step 2 "out/"
    if [ -n "$size" ]; then
        step 2 "deleting out/ ($size)"
        $D bash -c 'rm -rf /aosp/out' > "$LOG" 2>&1 || fail "rm -rf /aosp/out"
    fi
    step 3 "giving the space back to the host disk (fstrim)"
    if [ "$(uname)" = Darwin ]; then colima ssh -p "$CHROMA_VM_PROFILE" -- sudo fstrim -av > "$LOG" 2>&1
    else sudo fstrim -av > "$LOG" 2>&1; fi || chroma_say "fstrim failed (the host disk may not get the space back)"
    step 4 "space"
    chroma_say "$(chroma_space_report)"
    step 5 "repo init -b $NEW_TAG"
    $D bash -c "cd /aosp && repo init -b $NEW_TAG -u https://android.googlesource.com/platform/manifest --depth=1 --partial-clone --clone-filter=blob:limit=10M" \
        > "$LOG" 2>&1 || fail "repo init -b $NEW_TAG"
fi

# step 6: the progress line belongs to sync.sh, inside 5/7 .. 6/7 of the bar
step 6 "sync"
[ "$NEW" = 13 ] && export CHROMA_SYNC_LOCAL_FIRST=1
SYNC_PCT_BASE=$((5 * 100 / STEPS)) SYNC_PCT_SPAN=$((100 / STEPS)) "$HERE/sync.sh" || { chroma_say "FAILED: sync.sh"; exit 1; }

step 7 "patches"
"$HERE/apply-patches.sh" > "$LOG" 2>&1 || fail "apply-patches.sh"
chroma_line 100 "Android $NEW tree ready ($NEW_TAG)"; printf '\n'
