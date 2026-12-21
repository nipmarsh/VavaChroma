#!/bin/bash
# Pushes the test media kit (made by make-test-media.sh) to the projector: /sdcard/Movies, /sdcard/Music,
# /sdcard/Pictures (+ Documents and Download for the PDF, DOCX and APK). A mounted USB volume gets a copy only with
# --usb (the user's stick holds private files: never write to it by default). Writes only under /sdcard (and the
# USB volume with --usb), never a system partition. The hls/ folder is not pushed: it is
# served from the Mac for the http test (cd $CHROMA_DATA/test-media && python3 -m http.server 8000).
# Run it inline so the serial is known:  bash -c '. tools/config.sh; bash tools/media-kit/push-test-media.sh'
# One-line bar: MB pushed / total. After the push it scans and checks, per file name, that MediaStore knows every
# video, audio and image file of the kit (rows already on the device do not count). Missing files make it print
# "PUSH FAILED" and exit 1; only ac3.ac3 and broken.mp3 (the scanner may refuse them)
# and mpeg2.vob (Android 13 does not index .vob as a video) may be missing, which is a warning. Prints "PUSH DONE" only when all is well.
# --verify-only  skips the push and runs the scan and check. EXPECT_EXTRA="name|Movies" adds a name to check (for testing).
. "$(dirname "$0")/../config.sh"
K=$CHROMA_DATA/test-media
A="$ADB -s $CHROMA_SERIAL"
[ -d "$K" ] || { echo "no kit at $K: run make-test-media.sh first"; exit 1; }
$A get-state >/dev/null 2>&1 || { echo "projector not reachable ($CHROMA_SERIAL)"; exit 1; }

# 1. volumes
echo "/storage: $($A shell ls /storage | tr '\r\n' '  ')"
VERIFY_ONLY=""; USB_OPT=""
for o in "$@"; do case "$o" in --usb) USB_OPT=1;; --verify-only) VERIFY_ONLY=1;; esac; done
USB=""; [ -n "$USB_OPT" ] && USB=$($A shell sm list-volumes public | tr -d '\r' | awk '$2=="mounted"{print $3; exit}')
if [ -n "$USB" ]; then echo "USB: $USB (/storage/$USB)"; else echo "USB: not written (pass --usb to copy there)"; fi

# 2. file lists: "local path|device subfolder"
LIST=$(mktemp); trap 'rm -f "$LIST"' EXIT
cd "$K" || exit 1
for f in *.mp4 *.mkv *.webm *.ts *.vob *.avi *.flv *.wmv *.srt *.ass *.smi *.sub; do [ -f "$f" ] && echo "$f|Movies"; done >> "$LIST"
for f in *.mp3 *.flac *.ogg *.opus *.m4a *.wav *.lrc *.ac3; do [ -f "$f" ] && echo "$f|Music"; done >> "$LIST"
for f in *.jpg *.png *.gif *.webp *.heic; do [ -f "$f" ] && echo "$f|Pictures"; done >> "$LIST"
for f in album2/*; do [ -f "$f" ] && echo "$f|Pictures"; done >> "$LIST"
for f in *.pdf *.docx; do [ -f "$f" ] && echo "$f|Documents"; done >> "$LIST"
[ -f app.apk ] && echo "app.apk|Download" >> "$LIST"

TARGETS="/sdcard"; [ -n "$USB" ] && TARGETS="$TARGETS /storage/$USB"
total=0; while IFS='|' read -r f d; do total=$(( total + $(stat -f %z "$f") )); done < "$LIST"
total=$(( total * $(echo $TARGETS | wc -w) )); done_b=0; nfail=0

bar() { local cols w pct f txt; cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); pct=$(( total>0 ? done_b*100/total : 100 ))
  txt=$(printf ' %3d%%  %d / %d MB  %s' "$pct" $((done_b/1048576)) $((total/1048576)) "$1"); w=$(( cols - ${#txt} - 3 )); [ $w -lt 8 ] && w=8; f=$(( w*pct/100 ))
  printf '\r\033[K[%s%s]%s' "$(printf '%*s' $f '' | tr ' ' '#')" "$(printf '%*s' $((w-f)) '' | tr ' ' '.')" "$txt" | cut -c1-"$cols"; }

# 3. push
if [ -z "$VERIFY_ONLY" ]; then
for T in $TARGETS; do
  while IFS='|' read -r f d; do
    sub=$(dirname "$f"); dest=$T/$d; [ "$sub" != . ] && dest=$dest/$sub
    bar "$f"
    $A shell "mkdir -p '$dest'" </dev/null >/dev/null 2>&1
    if ! $A push "$f" "$dest/" </dev/null >/dev/null 2>>"$K/.work/push.err"; then nfail=$((nfail+1)); printf '\r\033[KFAILED %s -> %s\n' "$f" "$dest"; fi
    done_b=$(( done_b + $(stat -f %z "$f") ))
  done < "$LIST"
done
bar "scanning"; echo
[ $nfail -gt 0 ] && { echo "$nfail file(s) failed (see $K/.work/push.err)"; echo "PUSH FAILED"; exit 1; }
fi

# 4. scan, then check every media file by name in MediaStore
fail() { echo "$*"; echo "PUSH FAILED"; exit 1; }
out=$($A shell "content call --uri content://media/ --method scan_volume --arg external_primary" </dev/null 2>&1) || fail "scan_volume failed: $out"
case "$out" in *Exception*|*Error*) fail "scan_volume failed: $out";; esac
if [ -n "$USB" ]; then
  out=$($A shell "content call --uri content://media/ --method scan_volume --arg $USB" </dev/null 2>&1) || fail "USB scan_volume failed: $out"
  case "$out" in *Exception*|*Error*) fail "USB scan_volume failed: $out";; esac
fi
# names MediaStore has under a folder: names TABLE FOLDER -> one _display_name per line (fails loudly)
names() { local o; o=$($A shell "content query --uri content://media/external/$1/media --projection _display_name --where \"relative_path LIKE '$2/%'\"" </dev/null 2>&1) || fail "content query $1 failed: $o"
  case "$o" in *Exception*|*"Error"*) fail "content query $1 failed: $o";; esac
  printf '%s\n' "$o" | grep '^Row' | sed 's/^.*_display_name=//'; }
# table for a file name, or nothing when MediaStore has no table for it
tbl() { case "$1" in *.mp4|*.mkv|*.webm|*.ts|*.vob|*.avi|*.flv|*.wmv) echo video;; *.mp3|*.flac|*.ogg|*.opus|*.m4a|*.wav|*.ac3) echo audio;; *.jpg|*.png|*.gif|*.webp|*.heic) echo images;; esac; }
CHK=$(mktemp); trap 'rm -f "$LIST" "$CHK"' EXIT
cat "$LIST" > "$CHK"; [ -n "${EXPECT_EXTRA:-}" ] && echo "$EXPECT_EXTRA" >> "$CHK"
NV=$(mktemp); NA=$(mktemp); NI=$(mktemp); trap 'rm -f "$LIST" "$CHK" "$NV" "$NA" "$NI"' EXIT
missing=""; warn=""; tries=0
while :; do
  names video Movies > "$NV"; names audio Music > "$NA"; names images Pictures > "$NI"
  missing=""; warn=""; ok=0
  while IFS='|' read -r f d; do
    b=$(basename "$f"); t=$(tbl "$b"); [ -z "$t" ] && continue
    case $t in video) N=$NV;; audio) N=$NA;; images) N=$NI;; esac
    if grep -Fxq -- "$b" "$N"; then ok=$((ok+1)); continue; fi
    case "$b" in ac3.ac3|broken.mp3|mpeg2.vob) warn="$warn $b";; *) missing="$missing $b";; esac
  done < "$CHK"
  [ -z "$missing" ] && break
  tries=$((tries+1)); [ $tries -ge 3 ] && break; sleep 8
done
echo "MediaStore (internal storage), checked by file name: $ok found"
[ -n "$warn" ] && echo "WARNING not in MediaStore (allowed):$warn"
[ -n "$missing" ] && { echo "MISSING from MediaStore:$missing"; echo "PUSH FAILED"; exit 1; }
echo "PUSH DONE"
