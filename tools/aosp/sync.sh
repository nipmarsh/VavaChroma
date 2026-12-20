#!/bin/bash
# Download / resume the Android source gently (Google rate-limits big parallel fetches), drop the projects
# the build does not need (local_manifests/chroma-remove.xml) and delete their git data.
# Each try is its own docker run, and the free disk space is checked before each (space-gate.sh, CHROMA_MIN_FREE_GB).
# One progress line shows repo's own percentage. Exit status 1: out of space, or no try succeeded
# (it used to exit 0 after a failed sync: setup.sh now stops there too).
# Environment: CHROMA_SYNC_LOCAL_FIRST=1 runs `repo sync -l` (what is already on disk) before the network sync;
#   SYNC_PCT_BASE / SYNC_PCT_SPAN draw the line inside that part of a bigger bar (switch-tree.sh), default 0 / 100;
#   CHROMA_SYNC_WAIT seconds between tries (120).
set -uo pipefail
. "$(dirname "$0")/../config.sh"
. "$(dirname "$0")/space-gate.sh"
chroma_docker
JOBS=${JOBS:-4}
BASE=${SYNC_PCT_BASE:-0}; SPAN=${SYNC_PCT_SPAN:-100}
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp $CHROMA_DOCKER_IMAGE"
MANI=/aosp/.repo/local_manifests
V=$(dirname "$0")/local_manifests
LOG=$(mktemp "${TMPDIR:-/tmp}/chroma-sync.XXXXXX"); trap 'rm -f "$LOG"' EXIT

docker run --rm -i --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
    bash -c "mkdir -p $MANI && cat > $MANI/chroma-remove.xml" < "$V/chroma-remove.xml"
if [ "$CHROMA_ANDROID" = 16 ]; then   # Android 16: VNDK 28 projects (when the file exists)
    [ -f "$V/chroma-vndk28.xml" ] && docker run --rm -i --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
        bash -c "cat > $MANI/chroma-vndk28.xml" < "$V/chroma-vndk28.xml"
else
    $D rm -f $MANI/chroma-vndk28.xml
fi

# repo's output on stdin, one progress line out: its own "Fetching: NN%" / "Checking out: NN%" figures.
# repo redraws with \r: read up to each \r or \n as it arrives (a `tr` in the pipe would hold the bar back for hours).
PCT_RE='(Fetching|Syncing|Checking out|Updating files|Finding sources): *([0-9]+)%'
progress() {
    local l c
    while IFS= read -r -d $'\r' c || [ -n "$c" ]; do
        while IFS= read -r l; do
            [[ $l =~ $PCT_RE ]] && chroma_line $((BASE + SPAN * 10#${BASH_REMATCH[2]} / 100)) "$1: ${l:0:60}"
        done <<< "$c"
    done
}
gate() { local msg; msg=$(chroma_space_gate "${CHROMA_MIN_FREE_GB:-20}") || { chroma_say "$msg"; exit 1; }; }
# one_sync LABEL repo-sync-args...: a docker run, its output to $LOG and the progress line; returns repo's status
# -t: repo prints its Fetching/Checking out percentages only to a terminal.
one_sync() {
    local label=$1; shift
    : > "$LOG"
    docker run --rm -t --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp $CHROMA_DOCKER_IMAGE bash -c "cd /aosp && repo sync $*" 2>&1 | tee -a "$LOG" | progress "$label"
    return "${PIPESTATUS[0]}"
}

chroma_say "$($D bash -c 'du -sh /aosp')"
if [ -n "${CHROMA_SYNC_LOCAL_FIRST:-}" ]; then
    gate
    one_sync "local checkout" -l -j"$JOBS" || chroma_say "repo sync -l: some projects are not on disk yet, the network sync fetches them"
fi
ok=
for try in 1 2 3; do
    gate
    if one_sync "sync try $try" -c -j"$JOBS" --no-tags --no-clone-bundle --optimized-fetch --retry-fetches=5; then
        ok=1; chroma_say SYNC OK; break
    fi
    tr '\r' '\n' < "$LOG" | grep -vE '^(Fetching|Checking out|Updating files)' | tail -20
    [ $try = 3 ] && break
    chroma_say "sync try $try had errors, waiting ${CHROMA_SYNC_WAIT:-120} s"; sleep "${CHROMA_SYNC_WAIT:-120}"
done
for n in platform/prebuilts/android-emulator platform/prebuilts/bazel/darwin-x86_64 platform/prebuilts/clang/host/darwin-x86 platform/prebuilts/go/darwin-x86 platform/prebuilts/qemu-kernel platform/test/mlts/models; do
    p=${n#platform/}
    $D bash -c "cd /aosp; rm -rf .repo/project-objects/$n.git .repo/projects/$p.git $p && echo removed $p"
done
$D bash -c 'du -sh /aosp'; echo CLEAN DONE
[ -n "$ok" ]
