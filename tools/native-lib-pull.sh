#!/bin/bash
# Copy the projector's vendor libraries for tools/native-lib-check.py (read-only on the projector).
#
#   tools/native-lib-pull.sh [DIR]        default DIR: work/vendor-libs (git-ignored, like all of work/)
#
# Pulls /vendor/lib (with lib/hw), /vendor/etc/public.libraries.txt, /odm/lib (when it is a real folder with
# files) into DIR/vendor/... and DIR/odm/lib. Then:  tools/native-lib-check.py SYSTEM_IMG --vendor-dir DIR
# Nothing else is read: no keys (keybin, tvcertificate), no factory data. The folder must never be committed
# (VAVA's proprietary files); the script refuses a destination inside the repository that git does not ignore.
set -u
cd "$(dirname "$0")/.." || exit 1
. tools/config.sh
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"
DEST=${1:-$CHROMA_DATA/vendor-libs}
LOCK=${NLP_LOCK:-tools/device-lock.sh}
ME=native-lib-pull

mkdir -p "$DEST" || exit 1
DEST=$(cd "$DEST" && pwd)
case "$DEST/" in
  "$CHROMA_REPO"/*)
    if ! git -C "$CHROMA_REPO" check-ignore -q "$DEST/x.so"; then
      echo "refusing: $DEST is inside the repository and not git-ignored (device files must never be committed)" >&2
      exit 1
    fi;;
esac

bar() {   # bar DONE TOTAL LABEL  (bytes) -> one line, redrawn in place, fits the terminal
  local done=$1 total=$2 label=$3 cols pct w fill tail
  cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
  [ "$total" -gt 0 ] && pct=$((done * 100 / total)) || pct=100
  [ $pct -gt 100 ] && pct=100
  tail=$(printf ' %3d%%  %s / %s MB  %s' "$pct" "$(awk -v b="$done" 'BEGIN{printf "%.1f", b/1e6}')" \
         "$(awk -v b="$total" 'BEGIN{printf "%.1f", b/1e6}')" "$label")
  w=$((cols - ${#tail} - 3)); [ $w -gt 40 ] && w=40; [ $w -lt 10 ] && w=10
  fill=$((w * pct / 100))
  line="[$(printf '%*s' $fill '' | tr ' ' '#')$(printf '%*s' $((w - fill)) '' | tr ' ' '.')]$tail"
  printf '\r\033[K%s' "${line:0:$((cols - 1))}"
}

"$LOCK" take "$ME" || exit 1
trap '"$LOCK" release "$ME" >/dev/null; printf "\r\033[K"' EXIT

state=$($A get-state 2>/dev/null)
if [ "$state" != device ]; then
  echo "projector not reachable over adb (state: ${state:-none})" >&2
  exit 1
fi

# What to copy: lib folders, and /odm/lib only when it is a real folder (on this projector it may be a link into /vendor).
SRCS="/vendor/lib"
if [ "$($A shell 'if [ -d /odm/lib ] && [ ! -L /odm/lib ] && [ -n "$(ls /odm/lib 2>/dev/null)" ]; then echo yes; fi' | tr -d '\r')" = yes ]; then
  SRCS="$SRCS /odm/lib"
fi

# Total size first, for the progress bar (sizes of regular files; links are followed by adb pull).
TOTAL=$($A shell "find $SRCS -type f -exec stat -c %s {} + 2>/dev/null" | tr -d '\r' | awk '{s+=$1} END{print s+0}')
[ "$TOTAL" -gt 0 ] || { echo "nothing to copy under $SRCS" >&2; exit 1; }

size_now() { find "$DEST/vendor" "$DEST/odm" -type f -exec stat -f %z {} + 2>/dev/null | awk '{s+=$1} END{print s+0}'; }
[ "$(uname)" = Darwin ] || size_now() { find "$DEST/vendor" "$DEST/odm" -type f -printf '%s\n' 2>/dev/null | awk '{s+=$1} END{print s+0}'; }

rc=0
for src in $SRCS; do
  out="$DEST$(dirname "$src")"
  mkdir -p "$out"
  $A pull "$src" "$out/" >"$DEST/.pull.log" 2>&1 &
  pid=$!
  while kill -0 $pid 2>/dev/null; do
    bar "$(size_now)" "$TOTAL" "$src"
    sleep 1
  done
  wait $pid || { rc=1; printf '\r\033[K'; echo "adb pull $src failed:" >&2; tail -3 "$DEST/.pull.log" >&2; }
done
mkdir -p "$DEST/vendor/etc"
$A pull /vendor/etc/public.libraries.txt "$DEST/vendor/etc/" >/dev/null 2>&1 || true
bar "$(size_now)" "$TOTAL" "done"
printf '\r\033[K'
rm -f "$DEST/.pull.log"
n=$(find "$DEST" -name '*.so' | wc -l | tr -d ' ')
echo "copied $n libraries to $DEST"
echo "next: tools/native-lib-check.py SYSTEM_IMG --vendor-dir $DEST"
exit $rc
