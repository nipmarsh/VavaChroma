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
line() { # line PERCENT TEXT: "[###...] NN%  TEXT", cut to the terminal width
    local cols w f i b= t
    cols=$(tput cols 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
printf '\033[?25l'; trap 'printf "\033[?25h\n"; exit' INT TERM
while [ ! -f "$LOG" ]; do sleep 1; done
START=$(stat -f %B "$LOG")
gated=-60   # the free disk space is checked once a minute: a full disk stops the build container
while :; do
    if [ $((SECONDS - gated)) -ge 60 ]; then
        gated=$SECONDS
        if ! stop=$(chroma_space_gate "${CHROMA_MIN_FREE_GB:-20}"); then
            chroma_docker; docker rm -f chroma-build >/dev/null 2>&1
            printf '\033[?25h\n%s\nBUILD STOPPED: container chroma-build removed\n' "$stop"
            break
        fi
    fi
    clean=$(tr '\r' '\n' < "$LOG" 2>/dev/null | sed 's/\x1b\[[0-9;]*[a-zA-Z]//g')
    last=$(printf '%s\n' "$clean" | grep -aE '^\[ *[0-9]+% [0-9]+/[0-9]+\]' | tail -1)
    if printf '%s\n' "$clean" | grep -aq 'BUILD DONE'; then
        line 100 "BUILD DONE"; printf '\033[?25h\n'
        printf '%s\n' "$clean" | grep -aiE 'sha1|system.img' | tail -3
        break
    fi
    if printf '%s\n' "$clean" | grep -aqE 'FAILED:|build stopped|#### failed|page not found'; then
        printf '\033[?25h\nBUILD FAILED:\n'; printf '%s\n' "$clean" | grep -aE -A8 'FAILED:|error:|page not found' | head -40
        break
    fi
    if [ -n "$JOB" ] && ! kill -0 "$JOB" 2>/dev/null; then
        printf '\033[?25h\nBUILD ENDED without BUILD DONE. Last lines of %s:\n' "$LOG"; printf '%s\n' "$clean" | tail -15
        break
    fi
    if [ -n "$last" ]; then
        pct=$(printf '%s' "$last" | sed -E 's/^\[ *([0-9]+)%.*/\1/')
        steps=$(printf '%s' "$last" | sed -E 's/^\[ *[0-9]+% ([0-9]+\/[0-9]+)\].*/\1/')
        what=$(printf '%s' "$last" | sed -E 's/^\[[^]]*\] //')
        line "$pct" "Build $steps $what"
    elif ! printf '%s\n' "$clean" | grep -aq 'PATCH DONE'; then
        n=0; for a in $APPS; do [ "$(stat -f %m "$P/$a.apk" 2>/dev/null || echo 0)" -ge "$START" ] && n=$((n + 1)); done
        line $((n * 100 / 9)) "Re-pack of the VAVA apps: $n/9"
    else
        line 0 "Build starting..."
    fi
    sleep 2
done
