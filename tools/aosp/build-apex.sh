#!/bin/bash
# Builds one APEX module alone (quick test) and copies it to $CHROMA_WORK/MODULE.apex, with a one-line
# progress bar sized to the terminal. Install it for a test with: adb install MODULE.apex (then reboot).
# usage: tools/aosp/build-apex.sh MODULE   (e.g. com.android.btservices)
M=${1:?usage: build-apex.sh MODULE}
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"; chroma_docker >/dev/null 2>&1; chroma_need_release
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
LOG=$CHROMA_WORK/build-$M.log
line() {
    local cols w f i b= t
    cols=$(tput cols 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
$D -e JOBS="$CHROMA_JOBS" -e M="$M" -e CHROMA_LUNCH_BASE="$CHROMA_LUNCH_BASE" "$CHROMA_DOCKER_IMAGE" bash -c '
  cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-userdebug >/dev/null &&
  WITH_TIDY=0 m -j$JOBS $M 2>&1
  f=out/target/product/generic/system/apex/$M.apex; [ -f $f ] && cat $f > /aosp/out/$M-test.apex' > "$LOG" 2>&1 &
pid=$!; start=$(date +%s)
while kill -0 $pid 2>/dev/null; do
    p=$(tr '\r' '\n' < "$LOG" | grep -oE '^\[ *[0-9]+% [0-9]+/[0-9]+' | tail -1)
    pc=$(echo "$p" | grep -oE '[0-9]+%' | tr -d %)
    e=$(($(date +%s) - start))
    if [ -n "$pc" ]; then line "$pc" "Build $M ${p#*% }  $((e / 60))m$((e % 60))s"
    else line 0 "Build $M: preparing  $((e / 60))m$((e % 60))s"; fi
    sleep 1
done
grep -q "build completed successfully" "$LOG" || { echo; echo "BUILD FAILED:"; grep -E "error|FAILED" "$LOG" | head -15; exit 1; }
$D "$CHROMA_DOCKER_IMAGE" cat /aosp/out/$M-test.apex > $CHROMA_WORK/$M.apex
line 100 "$M: $(du -h $CHROMA_WORK/$M.apex | cut -f1)"; echo
echo "APEX DONE"
