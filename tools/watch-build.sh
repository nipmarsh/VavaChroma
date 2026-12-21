#!/bin/bash
# Shows an AOSP build's progress from its log as a % bar, until it ends: first the re-pack of the
# VAVA apps, then the build itself. ONE line, redrawn in place, sized to the terminal width (re-read
# every refresh), so it never wraps.
# Usage: tools/watch-build.sh <build log> [pid of the job writing it: the watch also ends when that job exits]
LOG=${1:?build log}
JOB=${2:-}
. "$(dirname "$0")/config.sh"
. "$(dirname "$0")/aosp/space-gate.sh"
P="$(cd "$(dirname "$0")" && pwd)/aosp/device/chroma/prebuilt/vava9"
APPS="GFSettings GFBootWizard AutoPair AVS MtkNetworkMonitorService ProjectorSettings EAirPlay Launcher"
printf '\033[?25l'; trap 'printf "\033[?25h\n"; exit' INT TERM
kill_tree() {   # a process and everything it started
    local kids k
    kids=$(pgrep -P "$1"); kill "$1" 2>/dev/null
    for k in $kids; do kill_tree "$k"; done
}
while [ ! -f "$LOG" ]; do sleep 1; done
START=$(stat -f %B "$LOG")
gated=-60   # the free disk space is checked once a minute: a full disk stops the build container
while :; do
    # Only the current try counts: build.sh retries after a Rosetta segfault ("=== build try N crashed"),
    # and the FAILED: lines of a crashed try must not end the watch (2026-12-21: bar froze at 4% for hours).
    clean=$(tr '\r' '\n' < "$LOG" 2>/dev/null | sed 's/\x1b\[[0-9;]*[a-zA-Z]//g' \
        | awk '/^=== build try [0-9]+ crashed/ { n = 0; next } { l[n++] = $0 } END { for (i = 0; i < n; i++) print l[i] }')
    last=$(printf '%s\n' "$clean" | grep -aE '^\[ *[0-9]+% [0-9]+/[0-9]+( [^]]*)?\]' | tail -1)   # 16 adds "1h2m3s remaining"
    if printf '%s\n' "$clean" | grep -aq 'BUILD DONE'; then
        chroma_line 100 "BUILD DONE"; printf '\033[?25h\n'
        printf '%s\n' "$clean" | grep -aiE 'sha1|system.img' | tail -3
        break
    fi
    # A failed step ends the watch only once the job is over: build.sh writes "=== build try N crashed" seconds after
    # the FAILED: line and then goes on (2026-12-22: the bar stopped at the crash, the build ran on without it).
    if printf '%s\n' "$clean" | grep -aqE 'FAILED:|build stopped|#### failed|page not found' \
            && { [ -z "$JOB" ] || ! kill -0 "$JOB" 2>/dev/null; }; then
        printf '\033[?25h\nBUILD FAILED:\n'; printf '%s\n' "$clean" | grep -aE -A8 'FAILED:|error:|page not found' | head -40
        break
    fi
    if [ -n "$JOB" ] && ! kill -0 "$JOB" 2>/dev/null; then
        printf '\033[?25h\nBUILD ENDED without BUILD DONE. Last lines of %s:\n' "$LOG"; printf '%s\n' "$clean" | tail -15
        break
    fi
    if [ $((SECONDS - gated)) -ge 60 ]; then
        gated=$SECONDS
        if ! stop=$(chroma_space_gate "${CHROMA_MIN_FREE_GB:-20}"); then
            # The job first: the check also runs before the container exists, and the job would start it later
            # (2026-12-21: "stopped" was printed while the build went on).
            [ -n "$JOB" ] && kill_tree "$JOB"
            chroma_docker; docker rm -f chroma-build >/dev/null 2>&1
            printf '\033[?25h\n%s\nBUILD STOPPED: container chroma-build removed\n' "$stop"
            break
        fi
    fi
    if [ -n "$last" ]; then
        pct=$(printf '%s' "$last" | sed -E 's/^\[ *([0-9]+)%.*/\1/')
        steps=$(printf '%s' "$last" | sed -E 's/^\[ *[0-9]+% ([0-9]+\/[0-9]+).*/\1/')
        what=$(printf '%s' "$last" | sed -E 's/^\[[^]]*\] //')
        # Soong's short preparation stages also count to 100%: say which stage this is.
        if printf '%s\n' "$clean" | grep -aq '^Starting ninja'; then stage=Compiling; else stage="Preparing (compiling comes next)"; fi
        chroma_line "$pct" "$stage $steps $what"
    elif ! printf '%s\n' "$clean" | grep -aq 'PATCH DONE\|re-pack skipped'; then
        n=0; for a in $APPS; do [ "$(stat -f %m "$P/$a.apk" 2>/dev/null || echo 0)" -ge "$START" ] && n=$((n + 1)); done
        chroma_line $((n * 100 / 9)) "Re-pack of the VAVA apps: $n/9"
    else
        chroma_line 0 "Build starting..."
    fi
    sleep 2
done
