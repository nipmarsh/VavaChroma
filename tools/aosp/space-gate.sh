# Sourced by switch-tree.sh, sync.sh and watch-build.sh (after config.sh): stop before the disk that holds the build
# machine fills up, and draw the one-line progress bar the long jobs share.
#   chroma_space_gate [min_free_gb]   exit status 0, or 1 with "SPACE STOP: <n> GB free on <mount>, need <min>"
#                                     (default minimum: CHROMA_MIN_FREE_GB, 20)
#   chroma_space_report               one line: the volume's used/size and the VM disk's size on the host
#   chroma_line PERCENT TEXT          "[###...] NN%  TEXT" redrawn in place, cut to the terminal width
#   chroma_say TEXT...                a message on its own line (clears the bar line first)
# Also runnable:  tools/aosp/space-gate.sh [min_free_gb]

# Free space (KB), mount point and the folder checked, for the disk that holds CHROMA_VM_DIR.
# Works with BSD df (macOS: 9 columns, mount last) and GNU df (6 columns).
chroma_free_kb() {
    local d=$CHROMA_VM_DIR
    while [ ! -d "$d" ] && [ "$d" != / ] && [ -n "$d" ]; do d=$(dirname "$d"); done
    df -kP "$d" | awk 'NR == 1 { mc = (/iused/) ? 9 : 6; next }
        { m = $mc; for (i = mc + 1; i <= NF; i++) m = m " " $i; print $4 "\t" m; exit }'
}

chroma_space_gate() {
    local min=${1:-${CHROMA_MIN_FREE_GB:-20}} kb mount info
    info=$(chroma_free_kb)
    kb=${info%%	*}; mount=${info#*	}
    case "$kb" in ''|*[!0-9]*) echo "SPACE STOP: cannot read the free space of $CHROMA_VM_DIR"; return 1 ;; esac
    if [ "$kb" -lt $((min * 1024 * 1024)) ]; then
        echo "SPACE STOP: $((kb / 1024 / 1024)) GB free on $mount, need $min"
        return 1
    fi
    return 0
}

chroma_space_report() {
    chroma_docker
    local vol vm
    vol=$(docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
        df -hP /aosp 2>/dev/null | awk 'END { print $3 " used of " $2 }')
    vm=$(du -sh "$CHROMA_VM_DIR" 2>/dev/null | awk '{ print $1 }')
    echo "volume: ${vol:-unknown}; VM disk on the host: ${vm:-unknown}"
}

chroma_line() {
    local cols w f i b= t
    # From the terminal itself: "$(tput cols 2>/dev/null)" sees no terminal and always answers 80, so in a narrower
    # tab every redraw wrapped and left a line behind (2026-12-22).
    cols=$( { stty size < /dev/tty; } 2>/dev/null | cut -d' ' -f2)
    [ "${cols:-0}" -gt 0 ] || cols=${COLUMNS:-80}
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    [ "$1" -gt 100 ] && set -- 100 "$2"
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}

chroma_say() { printf '\r\033[K%s\n' "$*"; }

# Run directly: just the gate.
case "$0" in
    *space-gate.sh)
        [ -n "${CHROMA_VM_DIR:-}" ] || . "$(dirname "$0")/../config.sh"
        chroma_space_gate "$@" ;;
esac
