#!/bin/bash
# Help animations: masks the raw captures (privacy) and renders res/raw/help_aN.mp4 + TODO.md.
# One-line progress bar (run it in a Terminal tab). Nothing touches the projector.
# usage: tools/help-anims/render.sh [a1 a2 ...]        (no argument: every answer)
set -o pipefail
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"
line() {
    local cols w f i b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
BIN=$(mktemp -d)/make-help-anims
line 0 "Compiling tools/make-help-anims.swift"
swiftc -O -suppress-warnings tools/make-help-anims.swift -o "$BIN" 2>"$BIN.log" &
pid=$!; s=0
while kill -0 $pid 2>/dev/null; do line 2 "Compiling tools/make-help-anims.swift  ${s}s"; perl -e 'select(undef,undef,undef,1)'; s=$((s + 1)); done
wait $pid || { echo; cat "$BIN.log"; echo "COMPILE FAILED"; exit 1; }
line 4 "Masking the captures"; echo
"$BIN" mask || { echo "MASK FAILED"; exit 1; }
"$BIN" render "$@" || { echo "RENDER FAILED"; exit 1; }
rm -rf "$(dirname "$BIN")"
# res/raw must hold valid resource names only (aapt2): drop writer side files, then check
RES=tools/aosp/device/chroma/apps/Prism/res/raw
rm -f "$RES"/help_*.mp4.*
bad=$(ls "$RES" | grep -v -E '^[a-z0-9_]+\.[a-z0-9]+$')
[ -n "$bad" ] && { echo "Invalid file names in $RES:"; echo "$bad"; exit 1; }
echo "RENDER DONE"
