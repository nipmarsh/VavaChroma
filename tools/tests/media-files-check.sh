#!/bin/bash
# Prism Files device test (Prism media apps plan, Task 22): the gate for removing XMExplorer.
#
# usage: tools/tests/media-files-check.sh [STEP ...]   STEP: ops names saver entry isolation usb (default: all six)
#
# Internal storage only. Any USB stick on the projector is treated as the user's own: it is never opened, listed,
# read or written; the script only sees its tile on the Devices page and refuses to press OK unless the focused device
# tile reads "Local storage". Files is driven with keys; the focus is found with uiautomator dumps (the focused node
# and the node with the wanted text), never by guessing positions.
#   ops        in /sdcard/Download/t22 (made by the script): Copy src/p1.png into dst, Cut src/f1.txt into dst,
#              Delete dst/p1.png, Paste into the same folder (refused: VAVA's "Cannot copy the file to the same path!"),
#              Paste folder a into its own child a/sub (refused: "Wrong target path!"), Stop a copy of
#              Movies/hevc-4k.mkv (no partial file, no .prism-part file, the source md5 unchanged), then Delete the
#              whole t22 folder through Files. The MediaStore file count under t22 is checked after each.
#   names      Files opens "Été #1 100% 中文.mp4" (plays: the position moves), doc.pdf and doc.docx (no document app: nothing happens, Files stays on top, no crash),
#              app.apk (the system installer on top; Back, never confirmed).
#   saver      Set as screensaver on Pictures/plain.png: /sdcard/ScreenSaver/plain.png and gf_screen_saver=plain;
#              Prism's screensaver picker (.ScreensaverHook, no extras: opens only) lists it as the checked one.
#              Undo: the old value back (deleted when it was unset) and the copy removed.
#   entry      Prism Home (am start, never the Home key) Files tile; the Inputs bar's USB tile from LiveTV (OPEN_FILES,
#              no input switch; OK only when the USB tile is the focused one); VIEW from Files into the video, music
#              and photo players.
#   isolation  Prism Home, Prism Settings, then Files browsing Download; `am crash` on the :media pid (no pid: FAIL):
#              the main process, Home and Settings stay.
#   usb        SKIPPED rows: every USB case needs a test stick.
#
# Results: $CHROMA_LOGS/media-check/files-DATE/ (table.txt, logcat.txt, shots/, ui/). The EXIT trap stops the music,
# undoes the screensaver, removes t22 (and its MediaStore rows), returns to LiveTV (HDMI 1), reads
# general_last_channel (never writes it), masks the IP addresses and releases the lock.
# Rows: PASS FAIL SKIPPED KNOWN-LIMIT INFO. Lock: tools/device-lock.sh, holder media22.
. "$(dirname "$0")/../config.sh"
cd "$CHROMA_REPO" || exit 2
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"

PKG=org.prism.projector
FILES=$PKG/.FilesActivity
HOME_=$PKG/.HomeActivity
SETTINGS=$PKG/.MainActivity
VHOOK=$PKG/.VideoPlayerHook
TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
SD=/storage/emulated/0
T22=$SD/Download/t22
SAVER=$SD/ScreenSaver
STEPS="${*:-ops names saver entry isolation usb}"
STRINGS=tools/aosp/device/chroma/apps/Prism/res/values/strings_media.xml
str() { sed -n "s:.*<string name=\"$1\">\(.*\)</string>.*:\1:p" "$STRINGS" | head -1; }
S_SAME=$(str media_err_same) S_INSIDE=$(str media_err_inside) S_SAVER=$(str media_screensaver_ok) S_LOCAL=$(str media_local_storage)
S_COPY=$(str media_copy) S_CUT=$(str media_cut) S_PASTE=$(str media_paste) S_DELETE=$(str media_delete)
S_SETSAVER=$(str media_set_screensaver)
O=$CHROMA_LOGS/media-check/files-$(date +%Y%m%d-%H%M%S)
LOG=$O/logcat.txt
TAB=$O/table.txt
mkdir -p "$O/shots" "$O/ui" || exit 2
: > "$TAB"
MARK=0 LC_PID= TOOK_LOCK= SAVER_DIRTY= SAVER0= SAVER_MADE_DIR= UIN=0
MAC_RE='([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}'

# ---------------------------------------------------------------------------------------------------- progress bar
UNITS=0 DONE=0 STEPNO=0 STEPCOUNT=0
for s in $STEPS; do
    STEPCOUNT=$((STEPCOUNT + 1))
    case $s in ops) UNITS=$((UNITS + 8));; names) UNITS=$((UNITS + 4));; saver) UNITS=$((UNITS + 2));;
        entry) UNITS=$((UNITS + 5));; isolation|usb) UNITS=$((UNITS + 1));; esac
done
[ $UNITS -gt 0 ] || UNITS=1
SUB=0
bar() {   # bar LABEL: one line, redrawn in place, fits the terminal width (re-read every time)
    local cols w f i b= t pct
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    pct=$(( (DONE * 100 + SUB) / UNITS )); [ $pct -gt 100 ] && pct=100
    w=$((cols / 4)); [ $w -lt 10 ] && w=10; [ $w -gt 40 ] && w=40
    f=$((pct * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  step %d/%d  %s' "$b" "$pct" "$STEPNO" "$STEPCOUNT" "$1")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}" >&2   # stderr: helpers called inside $(...) keep the bar out of their result
}
unit_done() { DONE=$((DONE + 1)); SUB=0; bar "${BLABEL:-}"; }
nap() { perl -e "select(undef, undef, undef, $1)"; }

# ---------------------------------------------------------------------------------------------------- table rows
row() {   # row RESULT STEP CASE DETAIL EVIDENCE; IP and MAC addresses are masked
    local d e
    d=$(sed -E "s/$MAC_RE/<mac>/g" <<< "$4"); e=$(sed -E "s/$MAC_RE/<mac>/g" <<< "$5")
    d=${d//$CHROMA_IP/<projector>}
    printf '%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$d" "$e" >> "$TAB"
}

# ---------------------------------------------------------------------------------------------------- adb helpers
sh_() { $A shell "$@" 2>/dev/null | tr -d '\r'; }
key() { $A shell input keyevent "$@" >/dev/null 2>&1; nap 0.3; }
top() { sh_ "dumpsys activity activities" | sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ }]*\).*/\1/p' | head -1; }
start_logcat() { $A logcat -v threadtime "$@" >> "$LOG" 2>&1 & LC_PID=$!; }
stop_logcat() { [ -n "$LC_PID" ] && kill "$LC_PID" 2>/dev/null; wait "$LC_PID" 2>/dev/null; LC_PID=; }
mark() { MARK=$(wc -l < "$LOG" | tr -d ' '); }
since() { tail -n +$((MARK + 1)) "$LOG" | grep -E -- "$1"; }
lineno() { local n; n=$(awk -v m="$MARK" -v r="$1" 'NR > m && $0 ~ r { print NR; exit }' "$LOG"); echo "logcat.txt:L${n:-?}"; }
wait_for() {   # wait_for REGEX SECONDS LABEL: until a line after the mark matches; 1 when it never does
    local i n=$(($2 * 4))
    for ((i = 0; i < n; i++)); do
        since "$1" > /dev/null && return 0
        SUB=$((i * 90 / n)); bar "$3"
        nap 0.25
    done
    since "$1" > /dev/null
}
livetv() { sh_ "am start -n $TV" > /dev/null; }
temps_line() { grep -o 'AT+Temperature#[A-Za-z0-9:,]*' "$LOG" | tail -1; }
mpid() { sh_ "pidof $PKG:media"; }
md5() { sh_ "md5sum '$1' 2>/dev/null" | cut -d' ' -f1; }
scan() { local p; for p in "$@"; do sh_ "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$p'" > /dev/null; done; }
# count_t22: MediaStore rows of files (not folders) under t22
count_t22() { sh_ "content query --uri content://media/external/file --projection _id --where \"(_data LIKE '$T22/%' OR _data='$T22') AND format<>12289\"" | grep -c '^Row:'; }
has_row() { sh_ "content query --uri content://media/external/file --projection _id --where \"_data='$1'\"" | grep -c '^Row:'; }
wait_count() {   # wait_count N SECONDS: until count_t22 is N; prints the last count
    local i c
    for ((i = 0; i < $2 * 2; i++)); do c=$(count_t22); [ "$c" = "$1" ] && break; nap 0.5; done
    echo "$c"
}

# shot NAME [nocam]: adb screencap into shots/NAME.png; prints "ok STATS" or "blank STATS"; the camera photo
# (shots/NAME.jpg) only when the screencap is blank
shot() {
    local p=$O/shots/$1.png r
    sh_ "screencap -p /sdcard/media22.png" > /dev/null
    $A pull /sdcard/media22.png "$p" > /dev/null 2>&1
    sh_ "rm -f /sdcard/media22.png"
    r=$(python3 - "$p" <<'PY'
import struct, subprocess, sys, tempfile, os
p = sys.argv[1]
try:
    b = tempfile.mktemp(suffix=".bmp")
    subprocess.run(["sips", "-s", "format", "bmp", p, "--out", b], capture_output=True, check=True)
    d = open(b, "rb").read(); os.unlink(b)
    off = struct.unpack_from("<I", d, 10)[0]; w, h = struct.unpack_from("<ii", d, 18); bpp = struct.unpack_from("<H", d, 28)[0]
    h = abs(h); px = bpp // 8; stride = (w * px + 3) & ~3
    lit = n = 0; buckets = set()
    for y in range(0, h, 12):
        row = off + y * stride
        for x in range(0, w, 12):
            bl, g, r = d[row + x * px], d[row + x * px + 1], d[row + x * px + 2]
            n += 1
            if max(r, g, bl) > 40: lit += 1
            buckets.add((r >> 5, g >> 5, bl >> 5))
    frac = lit / n
    print(("ok" if frac > 0.05 and len(buckets) >= 3 else "blank") + " %dx%d lit=%.2f colours=%d" % (w, h, frac, len(buckets)))
except Exception as e:
    print("blank screencap unreadable (%r)" % (e,))
PY
)
    if [ "${r%% *}" = blank ] && [ -n "$CHROMA_CAMERA_URL" ] && [ "$2" != nocam ]; then
        bash tools/screen-photo.sh "$O/shots/$1.jpg" > "$O/shots/$1-camera.txt" 2>&1
        r="$r; camera used: shots/$1.jpg"
    fi
    echo "$r"
}

# toast_px PNG: fraction of near-white pixels in the toast band (x 560-1360, y 770-830; MediaUi.toast's place):
# 0 on a page with no toast, a few percent with the toast's white text
toast_px() {
    python3 - "$1" <<'PY'
import struct, subprocess, sys, tempfile, os
try:
    b = tempfile.mktemp(suffix=".bmp")
    subprocess.run(["sips", "-s", "format", "bmp", sys.argv[1], "--out", b], capture_output=True, check=True)
    d = open(b, "rb").read(); os.unlink(b)
    off = struct.unpack_from("<I", d, 10)[0]; w, h = struct.unpack_from("<ii", d, 18); bpp = struct.unpack_from("<H", d, 28)[0]
    flip = h > 0; h = abs(h); px = bpp // 8; stride = (w * px + 3) & ~3
    n = hit = 0
    for y in range(770, 830, 2):
        yy = h - 1 - y if flip else y
        for x in range(560, 1360, 2):
            o = off + yy * stride + x * px; n += 1
            hit += min(d[o], d[o + 1], d[o + 2]) > 200
    print("%.3f" % (hit / n))
except Exception as e:
    print("0")
PY
}
toast_ok() { awk -v v="$(toast_px "$1")" 'BEGIN { exit !(v > 0.01) }'; }

# mask_ip DIR: replaces the Mac's and the projector's LAN addresses, and every MAC address, in every text file of DIR
mask_ip() {
    local ip f
    grep -rlIE -- "$MAC_RE" "$1" 2>/dev/null | while IFS= read -r f; do LC_ALL=C sed -i '' -E "s/$MAC_RE/<mac>/g" "$f"; done
    for ip in $(ipconfig getifaddr en0 2>/dev/null) $(ipconfig getifaddr en1 2>/dev/null) ${CHROMA_IP%%:*}; do
        [[ $ip =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || continue
        grep -rlIF -- "$ip" "$1" 2>/dev/null | while IFS= read -r f; do
            LC_ALL=C sed -i '' "s/${ip//./\\.}/x.x.x.x/g" "$f"
        done
    done
}

# ---------------------------------------------------------------------------------------------------- uiautomator
# ui NAME: dumps the window into ui/NAME-N.xml and sets UIF to its path (empty file when the dump failed)
ui() {
    UIN=$((UIN + 1)); UIF=$O/ui/$(printf '%03d' $UIN)-$1.xml
    sh_ "uiautomator dump /sdcard/media22-ui.xml" > /dev/null
    sh_ "cat /sdcard/media22-ui.xml 2>/dev/null; rm -f /sdcard/media22-ui.xml" > "$UIF"
}
# uq MODE FILE [TEXT]: focused -> the texts in the focused node, "|"-joined ("" when none);
#   nav TEXT -> "here" (the focused node holds TEXT), "KEY N" (the key toward TEXT's focusable node and a press count),
#   "none" (no node with TEXT), "nofocus"; has TEXT -> "yes"/"no" (any node with exactly that text)
uq() {
    python3 - "$@" <<'PY'
import re, sys, xml.etree.ElementTree as ET
mode, f = sys.argv[1], sys.argv[2]; want = sys.argv[3] if len(sys.argv) > 3 else None
try:
    root = ET.parse(f).getroot()
except Exception:
    print("nofocus" if mode == "nav" else ("no" if mode == "has" else "")); sys.exit()
par = {c: p for p in root.iter() for c in p}
def box(n):
    x0, y0, x1, y1 = map(int, re.findall(r"-?\d+", n.get("bounds", "[0,0][0,0]"))); return x0, y0, x1, y1
def texts(n): return [m.get("text") for m in n.iter("node") if m.get("text")]
foc = [n for n in root.iter("node") if n.get("focused") == "true"]
if mode == "has":
    print("yes" if any(n.get("text") == want for n in root.iter("node")) else "no"); sys.exit()
if mode == "focused":
    print("|".join(texts(foc[-1])) if foc else ""); sys.exit()
if not foc:
    print("nofocus"); sys.exit()
fo = foc[-1]
if want in texts(fo):
    print("here"); sys.exit()
cands = []
for n in root.iter("node"):
    if n.get("text") != want: continue
    a = n
    while a is not None and a.get("focusable") != "true": a = par.get(a)
    if a is not None and a.get("enabled") != "false": cands.append(a)
fx0, fy0, fx1, fy1 = box(fo); fcx, fcy = (fx0 + fx1) / 2, (fy0 + fy1) / 2
if not cands:
    # off screen in a long grid: one row on, but only from a square grid tile (Down in the category list switches it)
    print("none-down" if abs((fx1 - fx0) - (fy1 - fy0)) < 12 else "none"); sys.exit()
def dist(a):
    x0, y0, x1, y1 = box(a); return abs((x0 + x1) / 2 - fcx) + abs((y0 + y1) / 2 - fcy)
t = min(cands, key=dist); x0, y0, x1, y1 = box(t); dx, dy = (x0 + x1) / 2 - fcx, (y0 + y1) / 2 - fcy
# a node of another size (the category list next to the grid): sideways first; same-size nodes: rows first
other = abs((fx1 - fx0) - (x1 - x0)) > 0.2 * (x1 - x0)
if other and abs(dx) > (x1 - x0) / 2:
    print("%d 1" % (22 if dx > 0 else 21))
elif abs(dy) > max(20, (y1 - y0) / 2):
    print("%d %d" % (20 if dy > 0 else 19, max(1, round(abs(dy) / max(1, (y1 - y0) * 1.1)))))
else:
    print("%d %d" % (22 if dx > 0 else 21, max(1, round(abs(dx) / max(1, (x1 - x0) * 1.1)))))
PY
}
# goto TEXT [TRIES]: moves the focus onto the node showing TEXT; 0 when it has it (GOTO: the last answer)
goto() {
    local i r k n j
    for ((i = 0; i < ${2:-14}; i++)); do
        ui "goto"; r=$(uq nav "$UIF" "$1"); GOTO=$r
        case $r in
            here) return 0;;
            nofocus) nap 0.6;;
            none-down) key 20; nap 0.4;;   # off screen (a long grid): one row on
            none) nap 0.6;;
            *) read -r k n <<< "$r"; for ((j = 0; j < n; j++)); do key "$k"; done; nap 0.3;;
        esac
    done
    return 1
}

# ---------------------------------------------------------------------------------------------------- Files helpers
is_files_side() {   # the top is Files, its albums or one of Prism's players
    case $(top) in "$FILES"|$PKG/.PhotoAlbumsActivity|$PKG/.VideoPlayerActivity|$PKG/.MusicPlayerActivity|$PKG/.PhotoViewerActivity) return 0;; esac
    return 1
}
files_reset() { local i; for ((i = 0; i < 10; i++)); do is_files_side || return 0; key 4; nap 0.5; done; }
# files_open: Files from scratch (am start), then OK on the Local storage tile (only when that tile has the focus)
files_open() {
    files_reset
    mark
    sh_ "am start -n $FILES" > /dev/null
    wait_for 'media files devices=' 8 "${BLABEL}: Files" > /dev/null; nap 0.8
    if ! goto "$S_LOCAL" 4; then echo "Local storage tile not focused ($GOTO)"; return 1; fi
    mark; key 23
    wait_for "media files show all $SD items=" 8 "${BLABEL}: Local storage" > /dev/null || { echo "Local storage did not open"; return 1; }
    nap 0.5; return 0
}
enter() {   # enter NAME: focus the folder tile NAME and OK; 0 when its listing is shown
    goto "$1" 16 || return 1
    mark; key 23
    wait_for "media files show all .*/$1 items=" 8 "${BLABEL}: $1" > /dev/null; nap 0.4
}
up() { mark; key 4; wait_for 'media files show all ' 6 "${BLABEL}: up" > /dev/null; nap 0.4; }
menu_do() {   # menu_do LABEL: Menu, focus the row LABEL, OK
    mark; key 82
    wait_for 'media files menu open' 4 "${BLABEL}: menu" > /dev/null || return 1
    nap 0.3
    goto "$1" 8 || { key 82; key 4; return 1; }
    key 23; nap 0.3
}
go_t22() { files_open > /dev/null && enter Download && enter t22; }
toast_seen() {   # toast_seen TEXT: a dump shows the toast text (the toast stays 2.5 s)
    ui "toast"; [ "$(uq has "$UIF" "$1")" = yes ]
}

# ---------------------------------------------------------------------------------------------------- music / video
session_state() { sh_ "dumpsys media_session" | awk '/PrismMusic/ { on = 1 } on && /^ *$/ { exit } on' | sed -n 's/.*PlaybackState {state=\([0-9]*\),.*/\1/p' | head -1; }
music_stop() { local i; sh_ "cmd media_session dispatch stop" > /dev/null; for ((i = 0; i < 20; i++)); do [ -z "$(session_state)" ] && return 0; nap 0.5; done; return 1; }
vpos() {   # the video player's position through its hook (only while the player is on top)
    local m=$MARK l
    mark; sh_ "am start -n $VHOOK --ez log true" > /dev/null
    wait_for 'Prism *: media state ' 5 "${BLABEL}: position" > /dev/null
    l=$(since 'Prism *: media state ' | tail -1); MARK=$m
    sed -n 's/.* pos=\(-\{0,1\}[0-9]*\) .*/\1/p' <<< "$l"
}
# video_plays: after an open from Files; declines a resume card; prints "PASS|FAIL detail"
video_plays() {
    local p1 p2
    if ! wait_for 'Prism *: media (prepared|error card shown)' 25 "${BLABEL}: opening"; then echo "FAIL no 'media prepared' in 25 s"; return; fi
    if since 'Prism *: media error card shown' > /dev/null && ! since 'Prism *: media prepared' > /dev/null; then
        echo "FAIL play error: $(since 'media play error code=' | tail -1 | sed 's/.*media play error //' | cut -c1-100)"; return
    fi
    if since 'Prism *: media resume card at' > /dev/null; then nap 1; key 23; nap 0.5; fi
    nap 2; p1=$(vpos); nap 2.5; p2=$(vpos)
    if [ -n "$p1" ] && [ -n "$p2" ] && [ "$p2" -gt "$p1" ] 2>/dev/null; then echo "PASS position $p1 -> $p2 ms in 2.5 s"
    else echo "FAIL position '${p1}' -> '${p2}' (not moving)"; fi
}
leave_video() { local i; key 86; nap 1; for ((i = 0; i < 3; i++)); do [ "$(top)" = "$PKG/.VideoPlayerActivity" ] || return 0; key 4; nap 1; done; }

# ---------------------------------------------------------------------------------------------------- cleanup helpers
saver_undo() {   # the old gf_screen_saver back (deleted when it was unset) and the copy removed (rows rescanned)
    if [ -z "$SAVER0" ] || [ "$SAVER0" = null ]; then sh_ "settings delete global gf_screen_saver" > /dev/null
    else sh_ "settings put global gf_screen_saver '$SAVER0'" > /dev/null; fi
    sh_ "rm -f '$SAVER/plain.png'"; scan "$SAVER/plain.png"
    [ -n "$SAVER_MADE_DIR" ] && sh_ "rmdir '$SAVER' 2>/dev/null"
    SAVER_DIRTY=
}
t22_remove() {   # adb removal of whatever is left of t22, then a scan of each path so MediaProvider drops the rows
    local paths p
    paths=$(sh_ "content query --uri content://media/external/file --projection _data --where \"_data LIKE '$T22/%' OR _data='$T22'\"" | sed -n 's/.*_data=//p')
    sh_ "rm -rf '$T22'"
    while IFS= read -r p; do [ -n "$p" ] && scan "$p"; done <<< "$paths"
    scan "$T22"
}

# ---------------------------------------------------------------------------------------------------- EXIT trap
finish() {   # installed only after the lock is taken; the guard is a second safety
    local rc=$? glc t extra=
    trap '' INT TERM
    [ -n "$TOOK_LOCK" ] || exit $rc
    set +e
    [ -n "$(session_state)" ] && music_stop
    [ "$(top)" = "$PKG/.VideoPlayerActivity" ] && leave_video
    files_reset
    if [ -n "$SAVER_DIRTY" ]; then saver_undo; extra="screensaver undone by the trap (gf_screen_saver=$(sh_ 'settings get global gf_screen_saver')); "; fi
    if [ -n "$(sh_ "ls -d '$T22' 2>/dev/null")" ]; then
        t22_remove; nap 2; extra="${extra}t22 removed by the trap (rows left: $(count_t22)); "
    fi
    livetv; nap 3
    t=$(top); glc=$(sh_ "settings get global general_last_channel")
    stop_logcat
    printf '\n'
    [ -n "$extra" ] && row INFO end "trap cleanup" "$extra" "-"
    row INFO end "end state" "top=$t general_last_channel=$glc (read only); gf_screen_saver=$(sh_ 'settings get global gf_screen_saver'); t22 present: $(sh_ "ls -d '$T22' 2>/dev/null" | grep -c t22); $(temps_line)" "-"
    echo "end: top=$t general_last_channel=$glc"
    [ "$glc" != 7 ] && echo "general_last_channel is $glc, not 7: restore with InputsHook pick 7"
    [ -n "$TOOK_LOCK" ] && bash tools/device-lock.sh release media22 > /dev/null
    mask_ip "$O"
    if [ -s "$TAB" ]; then
        echo; echo "Results ($O/table.txt):"
        column -t -s $'\t' "$TAB" | cut -c1-$(( $({ tput cols 2>/dev/tty; } 2>/dev/null || echo 200) - 1 ))
        echo
        printf 'PASS %d  FAIL %d  SKIPPED %d  KNOWN-LIMIT %d  INFO %d\n' "$(grep -c '^PASS' "$TAB")" "$(grep -c '^FAIL' "$TAB")" \
            "$(grep -c '^SKIPPED' "$TAB")" "$(grep -c '^KNOWN-LIMIT' "$TAB")" "$(grep -c '^INFO' "$TAB")"
    fi
    exit $rc
}
# ---------------------------------------------------------------------------------------------------- step: ops
step_ops() {
    local c c0 l m0 m1 left parts pic r
    BLABEL=ops
    # setup (adb): src/p1.png (a kit copy), src/f1.txt, a/x.txt, empty dst and a/sub
    t22_remove
    sh_ "mkdir -p '$T22/src' '$T22/dst' '$T22/a/sub' && cp '$SD/Pictures/plain.png' '$T22/src/p1.png' && echo one > '$T22/src/f1.txt' && echo x > '$T22/a/x.txt'"
    scan "$T22/src/p1.png" "$T22/src/f1.txt" "$T22/a/x.txt"
    c=$(wait_count 3 15)
    if [ "$c" = 3 ]; then row INFO ops "setup" "t22/src/p1.png (plain.png copy), src/f1.txt, a/x.txt, empty dst and a/sub; MediaStore count 3" "-"
    else row FAIL ops "setup" "MediaStore count under t22 is '$c', want 3: ops not run" "-"; DONE=$((DONE + 8)); return; fi
    unit_done

    # copy p1.png src -> dst
    if ! { go_t22 && enter src && goto p1.png && menu_do "$S_COPY"; }; then
        row FAIL ops "copy src/p1.png into dst" "could not reach p1.png / Copy ($GOTO)" "ui/"; DONE=$((DONE + 7)); return
    fi
    up; enter dst
    mark; menu_do "$S_PASTE"
    wait_for 'media files copy end ' 15 "$BLABEL: copy" > /dev/null
    l=$(since 'media files copy end ' | tail -1 | sed 's/.*media files //')
    c=$(wait_count 4 8); m0=$(md5 "$T22/src/p1.png"); m1=$(md5 "$T22/dst/p1.png")
    if [ "$l" = "copy end NONE" ] && [ "$c" = 4 ] && [ -n "$m1" ] && [ "$m0" = "$m1" ] && [ "$(has_row "$T22/dst/p1.png")" = 1 ]; then
        row PASS ops "copy src/p1.png, paste into dst" "$l; dst/p1.png md5 = source ($m1); MediaStore count 3 -> $c, row for dst/p1.png" "$(lineno 'media files copy end')"
    else row FAIL ops "copy src/p1.png, paste into dst" "${l:-no copy end}; count $c (want 4); md5 src $m0 dst ${m1:-missing}" "logcat.txt"; fi
    unit_done

    # cut f1.txt src -> dst
    up; enter src
    if goto f1.txt && menu_do "$S_CUT"; then
        up; enter dst
        mark; menu_do "$S_PASTE"
        wait_for 'media files copy end ' 15 "$BLABEL: cut" > /dev/null
        l=$(since 'media files copy end ' | tail -1 | sed 's/.*media files //'); nap 1
        c=$(wait_count 4 8); left=$(sh_ "ls '$T22/src/f1.txt' 2>/dev/null")
        r="$(has_row "$T22/dst/f1.txt")/$(has_row "$T22/src/f1.txt")"
        if [ "$l" = "copy end NONE" ] && [ -z "$left" ] && [ "$(sh_ "cat '$T22/dst/f1.txt'")" = one ] && [ "$c" = 4 ] && [ "$r" = 1/0 ]; then
            row PASS ops "cut src/f1.txt, paste into dst" "$l; dst/f1.txt reads 'one', src/f1.txt gone; MediaStore count $c (row moved: dst/src rows $r)" "$(lineno 'media files copy end')"
        else row FAIL ops "cut src/f1.txt, paste into dst" "${l:-no copy end}; src left: ${left:-no}; count $c (want 4); dst/src rows $r (want 1/0)" "logcat.txt"; fi
    else row FAIL ops "cut src/f1.txt, paste into dst" "could not reach f1.txt / Cut ($GOTO)" "ui/"; fi
    unit_done

    # delete dst/p1.png (the card: Left onto Delete, then OK)
    if goto p1.png && menu_do "$S_DELETE" && wait_for 'media files delete asked' 4 "$BLABEL: delete card" > /dev/null; then
        goto "$S_DELETE" 3 > /dev/null
        r=$(uq focused "$UIF")
        if [ "$GOTO" = here ]; then
            mark; key 23
            wait_for 'media files deleted ' 8 "$BLABEL: delete" > /dev/null
            l=$(since 'media files deleted ' | tail -1 | sed 's/.*media files //')
            c=$(wait_count 3 8); left=$(sh_ "ls '$T22/dst/p1.png' 2>/dev/null")
            if [[ $l == *"ok=true"* ]] && [ -z "$left" ] && [ "$c" = 3 ] && [ "$(has_row "$T22/dst/p1.png")" = 0 ]; then
                row PASS ops "delete dst/p1.png" "card: Delete focused ($r); $l; file gone; MediaStore count 4 -> $c" "$(lineno 'media files deleted')"
            else row FAIL ops "delete dst/p1.png" "${l:-no deleted line}; file left: ${left:-no}; count $c (want 3)" "logcat.txt"; fi
        else key 4; row FAIL ops "delete dst/p1.png" "Delete button not focused on the card ($GOTO); card left with Back" "ui/"; fi
    else row FAIL ops "delete dst/p1.png" "could not reach p1.png / Delete / the card ($GOTO)" "ui/"; fi
    unit_done

    # same path: copy src/p1.png, paste into src
    up; enter src
    m0=$(md5 "$T22/src/p1.png")
    if goto p1.png && menu_do "$S_COPY"; then
        mark; menu_do "$S_PASTE"
        pic=$(shot same-path nocam)
        toast_seen "$S_SAME" && r=yes || r="no (dump after the toast; see the screencap)"
        wait_for 'media files paste .* refused' 6 "$BLABEL: same path" > /dev/null
        l=$(since 'media files paste ' | tail -1 | sed 's/.*media files //' | cut -c1-200)
        c=$(count_t22); m1=$(md5 "$T22/src/p1.png")
        if [[ $l == *"refused: media_err_same"* ]] && toast_ok "$O/shots/same-path.png" && [ "$c" = 3 ] && [ "$m0" = "$m1" ] && ! since 'media files copy start' > /dev/null; then
            row PASS ops "paste into the same folder" "refused: $l; toast \"$S_SAME\" in the dump: $r; screencap $pic, toast band white $(toast_px "$O/shots/same-path.png"); no copy started; count $c; p1.png md5 unchanged" "$(lineno 'refused'), shots/same-path.png"
        else row FAIL ops "paste into the same folder" "${l:-no paste line}; toast seen: $r; toast band white $(toast_px "$O/shots/same-path.png"); count $c; md5 $m0 -> $m1" "logcat.txt, shots/same-path.png"; fi
    else row FAIL ops "paste into the same folder" "could not reach p1.png / Copy ($GOTO)" "ui/"; fi
    unit_done

    # folder a pasted into its own child a/sub
    up
    if goto a && menu_do "$S_COPY"; then
        enter a; enter sub
        mark; menu_do "$S_PASTE"
        pic=$(shot inside nocam)
        toast_seen "$S_INSIDE" && r=yes || r="no (dump after the toast; see the screencap)"
        wait_for 'media files paste .* refused' 6 "$BLABEL: inside" > /dev/null
        l=$(since 'media files paste ' | tail -1 | sed 's/.*media files //' | cut -c1-200)
        c=$(count_t22); left=$(sh_ "ls -A '$T22/a/sub'")
        if [[ $l == *"refused: media_err_inside"* ]] && toast_ok "$O/shots/inside.png" && [ "$c" = 3 ] && [ -z "$left" ]; then
            row PASS ops "paste folder a into its child a/sub" "refused: $l; toast \"$S_INSIDE\" in the dump: $r; screencap $pic, toast band white $(toast_px "$O/shots/inside.png"); a/sub still empty; count $c" "$(lineno 'refused'), shots/inside.png"
        else row FAIL ops "paste folder a into its child a/sub" "${l:-no paste line}; toast seen: $r; toast band white $(toast_px "$O/shots/inside.png"); count $c; a/sub: '${left}'" "logcat.txt, shots/inside.png"; fi
        up; up
    else row FAIL ops "paste folder a into its child a/sub" "could not reach a / Copy ($GOTO)" "ui/"; fi
    unit_done

    # stop a copy of Movies/hevc-4k.mkv into t22
    BLABEL="ops: stop copy"
    m0=$(md5 "$SD/Movies/hevc-4k.mkv")
    if files_open > /dev/null && enter Movies && goto hevc-4k.mkv 20 && menu_do "$S_COPY"; then
        up; enter Download; enter t22
        mark; key 82
        if wait_for 'media files menu open' 4 "$BLABEL: menu" > /dev/null && goto "$S_PASTE" 8; then
            # Paste, then Stop copy 0.35 s later (the copy loop of 93 MB takes about 1 s; the card is up in 0.1 s)
            sh_ "input keyevent 23 & sleep 0.35; input keyevent 23; wait" > /dev/null
            wait_for 'media files copy end ' 30 "$BLABEL: end" > /dev/null
        fi
        l=$(since 'media files copy end ' | tail -1 | sed 's/.*media files //')
        nap 1
        left=$(sh_ "ls -A '$T22'" | tr '\n' ' '); parts=$(sh_ "ls -A '$T22'" | grep -c 'prism-part')
        m1=$(md5 "$SD/Movies/hevc-4k.mkv"); c=$(count_t22)
        r=$(since 'media files (partial|stop copy|copy start)' | sed 's/.*media files //' | tr '\n' ';' | cut -c1-260)
        if [ "$l" = "copy end STOPPED" ] && [ -z "$(sh_ "ls '$T22/hevc-4k.mkv' 2>/dev/null")" ] && [ "$parts" = 0 ] && [ -n "$m0" ] && [ "$m0" = "$m1" ] && [ "$c" = 3 ]; then
            row PASS ops "stop a copy of hevc-4k.mkv (93 MB)" "$r $l; t22 holds only: $left; no hevc-4k.mkv, no .prism-part; source md5 unchanged ($m1); count $c" "$(lineno 'media files copy end')"
        elif [ "$l" = "copy end NONE" ]; then
            row FAIL ops "stop a copy of hevc-4k.mkv (93 MB)" "the copy finished before Stop reached it: $r $l" "logcat.txt"
        else row FAIL ops "stop a copy of hevc-4k.mkv (93 MB)" "${r} ${l:-no copy end}; t22: $left; parts $parts; md5 $m0 -> $m1; count $c" "logcat.txt"; fi
        if [ -n "$(sh_ "ls '$T22/hevc-4k.mkv' 2>/dev/null")" ]; then up; enter t22; fi
    else row FAIL ops "stop a copy of hevc-4k.mkv (93 MB)" "could not reach Movies/hevc-4k.mkv / Copy ($GOTO)" "ui/"; fi
    unit_done

    # delete the whole t22 folder through Files
    BLABEL="ops: delete t22"
    c0=$(count_t22)
    if files_open > /dev/null && enter Download && goto t22 && menu_do "$S_DELETE" && wait_for 'media files delete asked' 4 "$BLABEL: card" > /dev/null; then
        goto "$S_DELETE" 3 > /dev/null
        if [ "$GOTO" = here ]; then
            mark; key 23
            wait_for 'media files deleted ' 10 "$BLABEL" > /dev/null
            l=$(since 'media files deleted ' | tail -1 | sed 's/.*media files //')
            c=$(wait_count 0 10); left=$(sh_ "ls -d '$T22' 2>/dev/null")
            if [[ $l == *"ok=true"* ]] && [ -z "$left" ] && [ "$c" = 0 ]; then
                row PASS ops "delete the folder t22 (recursive)" "card: Delete focused; $l; folder gone; MediaStore count $c0 -> 0" "$(lineno 'media files deleted')"
            else row FAIL ops "delete the folder t22 (recursive)" "${l:-no deleted line}; folder left: ${left:-no}; count $c (want 0)" "logcat.txt"; fi
        else key 4; row FAIL ops "delete the folder t22 (recursive)" "Delete not focused on the card ($GOTO); left with Back" "ui/"; fi
    else row FAIL ops "delete the folder t22 (recursive)" "could not reach t22 / Delete / the card ($GOTO)" "ui/"; fi
    files_reset
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: names
open_in_files() {   # open_in_files FOLDER NAME: Files, Local storage, FOLDER, focus NAME, OK (mark set before OK)
    files_open > /dev/null && enter "$1" && goto "$2" 20 || return 1
    mark; key 23
}
step_names() {
    local odd="Été #1 100% 中文.mp4" r l t pic f i
    BLABEL=names
    if open_in_files Movies "$odd"; then
        l=$(since 'media files open VIDEO' | tail -1 | sed 's/.*media files //' | cut -c1-160)
        r=$(video_plays); pic=$(shot odd-name)
        if [ "${r%% *}" = PASS ] && [ "$(top)" = "$PKG/.VideoPlayerActivity" ]; then
            row PASS names "$odd plays" "${r#PASS }; ${l:-no open line}; screencap $pic" "$(lineno 'media files open VIDEO'), shots/odd-name.png"
        else row FAIL names "$odd plays" "${r#* }; ${l:-no open line}; top $(top); screencap $pic" "logcat.txt, shots/odd-name.png"; fi
        leave_video
    else row FAIL names "$odd plays" "could not reach the file in Movies ($GOTO)" "ui/"; fi
    unit_done

    for f in doc.pdf doc.docx; do
        BLABEL="names: $f"
        if open_in_files Documents "$f"; then
            wait_for 'media files open DOCUMENT' 6 "$BLABEL" > /dev/null
            nap 3; t=$(top); pic=$(shot "doc-${f//./-}")
            l=$(since 'media files open DOCUMENT' | tail -1 | sed 's/.*media files //' | cut -c1-200)
            crash=$(since 'FATAL EXCEPTION' | grep -c .)
            if [ "$t" = "$FILES" ] && [ "$crash" = 0 ] && [[ $l == *"no app, nothing done"* ]]; then row PASS names "$f: no app, nothing happens" "$l; top $t; no crash; screencap $pic" "$(lineno 'media files open DOCUMENT'), shots/doc-${f//./-}.png"
            else row FAIL names "$f: no app, nothing happens" "${l:-no open line}; top $t; crashes $crash; screencap $pic" "logcat.txt, shots/doc-${f//./-}.png"; fi
            for ((i = 0; i < 5; i++)); do [ "$(top)" = "$FILES" ] && break; key 4; nap 1; done
            [ "$(top)" = "$FILES" ] || row INFO names "$f: Back to Files" "after 5 Back the top is $(top)" "-"
        else row FAIL names "$f: no app, nothing happens" "could not reach the file in Documents ($GOTO)" "ui/"; fi
        unit_done
    done

    BLABEL="names: app.apk"
    local np0 np1; np0=$(sh_ "pm list packages" | grep -c .)
    if open_in_files Download app.apk; then
        wait_for 'media files open APK' 6 "$BLABEL" > /dev/null
        for ((i = 0; i < 16; i++)); do t=$(top); [[ $t == com.android.packageinstaller/* ]] && break; nap 0.5; done
        nap 1.5; t=$(top); pic=$(shot installer)
        l=$(since 'media files open APK' | tail -1 | sed 's/.*media files //' | cut -c1-200)
        ui installer; r=$(uq focused "$UIF")
        # never OK here: Back only
        for ((i = 0; i < 4; i++)); do [[ $(top) == com.android.packageinstaller/* ]] || break; key 4; nap 1; done
        if [[ $t == com.android.packageinstaller/* ]] && [[ $(top) != com.android.packageinstaller/* ]] && { np1=$(sh_ "pm list packages" | grep -c .); [ "$np1" = "$np0" ]; }; then
            row PASS names "app.apk shows the installer" "$l; top $t; screencap $pic; left with Back, top now $(top); installed packages $np0 -> $np1 (nothing installed)" "$(lineno 'media files open APK'), shots/installer.png, $(basename "$UIF")"
        else row FAIL names "app.apk shows the installer" "${l:-no open line}; top $t, after Back $(top); screencap $pic" "logcat.txt, shots/installer.png"; fi
    else row FAIL names "app.apk shows the installer" "could not reach app.apk in Download ($GOTO)" "ui/"; fi
    files_reset
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: saver
step_saver() {
    local l v f n r pic made=
    BLABEL=saver
    SAVER0=$(sh_ "settings get global gf_screen_saver")
    [ -z "$(sh_ "ls -d '$SAVER' 2>/dev/null")" ] && made=1
    if [ -n "$(sh_ "ls '$SAVER/plain.png' 2>/dev/null")" ]; then
        row FAIL saver "Set as screensaver on plain.png" "$SAVER/plain.png already there before the test: not run (would not be undone safely)" "-"; DONE=$((DONE + 2)); return
    fi
    files_open > /dev/null; enter Pictures
    if goto plain.png 20 && menu_do "$S_SETSAVER"; then
        SAVER_DIRTY=1; SAVER_MADE_DIR=$made
        pic=$(shot saver-toast nocam)
        toast_seen "$S_SAVER" && r=yes || r="no (dump after the toast; see the screencap)"
        wait_for 'media screensaver ' 10 "$BLABEL" > /dev/null
        l=$(since 'media screensaver ' | tail -1 | sed 's/.*media screensaver //' | cut -c1-200)
        v=$(sh_ "settings get global gf_screen_saver"); f=$(sh_ "ls '$SAVER/plain.png' 2>/dev/null")
        if [ "$v" = plain ] && [ -n "$f" ] && [[ $l == *"ok=true"* ]] && [ "$(md5 "$SAVER/plain.png")" = "$(md5 "$SD/Pictures/plain.png")" ]; then
            row PASS saver "Set as screensaver on plain.png" "$l; $SAVER/plain.png = the source (md5); gf_screen_saver=$v (was $SAVER0); toast \"$S_SAVER\" in the dump: $r; toast band white $(toast_px "$O/shots/saver-toast.png")" "$(lineno 'media screensaver '), shots/saver-toast.png"
        else row FAIL saver "Set as screensaver on plain.png" "${l:-no screensaver line}; gf_screen_saver=$v; file: ${f:-missing}; toast seen: $r" "logcat.txt"; fi
    else row FAIL saver "Set as screensaver on plain.png" "could not reach plain.png / Set as screensaver ($GOTO)" "ui/"; fi
    unit_done
    files_reset

    # Prism's picker (opens only: no extras, no choice, Back)
    if [ -n "$SAVER_DIRTY" ]; then
        n=$(sh_ "ls '$SAVER'" | grep -c .)
        mark; sh_ "am start -n $PKG/.ScreensaverHook" > /dev/null
        wait_for 'screensaver screen opened' 8 "$BLABEL: picker" > /dev/null; nap 2
        l=$(since 'screensaver screen opened' | tail -1 | sed 's/.*: screensaver //')
        pic=$(shot saver-picker)
        key 4; nap 1
        if [[ $l == *" $n file(s), value=plain,"* ]] && [[ $l != *"checked=0 "* ]] && [[ $l != *"checked=-1"* ]]; then
            row PASS saver "Prism's screensaver picker lists it" "$l; the folder held $((n - 1)) files before, $n now; screencap $pic; left with Back" "$(lineno 'screensaver screen opened'), shots/saver-picker.png"
        else row FAIL saver "Prism's screensaver picker lists it" "${l:-no picker line}; $n files in the folder" "logcat.txt, shots/saver-picker.png"; fi
        saver_undo; nap 1
        v=$(sh_ "settings get global gf_screen_saver"); f=$(sh_ "ls '$SAVER/plain.png' 2>/dev/null")
        if [ "$v" = "${SAVER0:-null}" ] && [ -z "$f" ]; then row PASS saver "undo" "gf_screen_saver back to $v; ScreenSaver/plain.png removed; VAVA's files: $(sh_ "ls '$SAVER'" | tr '\n' ' ')" "-"
        else row FAIL saver "undo" "gf_screen_saver=$v (want $SAVER0); plain.png there: ${f:-no}" "-"; fi
    fi
    files_reset
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: entry
step_entry() {
    local l t r g0 g1 tiles foc n idx i s
    BLABEL="entry: Home"
    files_reset
    sh_ "am start -n $HOME_" > /dev/null; nap 3
    if goto Files 12; then
        mark; key 23
        wait_for 'media files devices=' 8 "$BLABEL" > /dev/null; nap 1
        t=$(top); r=$(shot entry-home nocam)
        if [ "$t" = "$FILES" ]; then row PASS entry "Home Files tile" "OK on Prism Home's Files tile -> top $t; $(since 'media files devices=' | tail -1 | sed 's/.*media files //'); screencap $r" "$(lineno 'media files devices='), shots/entry-home.png"
        else row FAIL entry "Home Files tile" "top $t after OK" "logcat.txt"; fi
    else row FAIL entry "Home Files tile" "could not focus the Files tile on Prism Home ($GOTO)" "ui/"; fi
    files_reset
    unit_done

    BLABEL="entry: Inputs USB"
    livetv; nap 4
    g0=$(sh_ "settings get global general_last_channel")
    mark; sh_ "am start -a com.android.tv.action.VIEW_INPUTS -n $PKG/.InputsBar" > /dev/null
    if wait_for 'inputs bar opened' 6 "$BLABEL" > /dev/null; then
        l=$(since 'inputs bar opened' | tail -1)
        tiles=$(sed -n 's/.*tiles \(.*\), focus=.*/\1/p' <<< "$l"); foc=$(sed -n 's/.*focus=\([0-9]*\).*/\1/p' <<< "$l")
        n=$(awk -F'|' '{ print NF }' <<< "$tiles"); idx=$(awk -F'|' '{ for (i = 1; i <= NF; i++) if (tolower($i) ~ /usb/) { print i - 1; exit } }' <<< "$tiles")
        s=no
        if [ -n "$idx" ] && [ -n "$foc" ]; then
            if [ "$idx" -ge "$foc" ]; then for ((i = foc; i < idx; i++)); do key 22; done; else for ((i = idx; i < foc; i++)); do key 21; done; fi
            nap 0.5
            ui inputs; r=$(uq focused "$UIF")
            if [[ $(tr 'A-Z' 'a-z' <<< "$r") == *usb* ]]; then s="dump: focused '$r'"
            fi
        fi
        if [ "$s" != no ]; then
            mark; key 23
            wait_for 'inputs switch ' 6 "$BLABEL: OK" > /dev/null; nap 2
            l=$(since 'inputs switch ' | tail -1 | sed 's/.*inputs switch //'); t=$(top); g1=$(sh_ "settings get global general_last_channel")
            if [[ $l == *"decision=OPEN_FILES result=ok"* ]] && [ "$t" = "$FILES" ] && [ "$g1" = "$g0" ] && ! grep 'media files open device /storage/' "$LOG" | grep -qv '/storage/emulated/'; then
                row PASS entry "Inputs bar USB tile" "tiles $tiles, focus $foc -> USB ($s); OK: $l; top $t; general_last_channel $g0 -> $g1 (no input switch); no USB volume was opened" "$(lineno 'inputs switch ')"
            else row FAIL entry "Inputs bar USB tile" "${l:-no switch line}; top $t; general_last_channel $g0 -> $g1" "logcat.txt"; fi
        else
            key 4
            row FAIL entry "Inputs bar USB tile" "the USB tile could not be confirmed as focused (tiles $tiles, focus $foc, dump '$r'): OK not pressed, bar left with Back" "ui/"
        fi
    else row FAIL entry "Inputs bar USB tile" "no 'inputs bar opened' line" "logcat.txt"; fi
    files_reset; livetv; nap 2
    unit_done

    # VIEW from Files into each player
    BLABEL="entry: video"
    if open_in_files Movies chroma-test.mp4; then
        l=$(since 'media files open VIDEO' | tail -1 | sed 's/.*media files //' | cut -c1-160)
        r=$(video_plays); t=$(top)
        if [ "${r%% *}" = PASS ] && [ "$t" = "$PKG/.VideoPlayerActivity" ] && [[ $l == *"-> VideoPlayerActivity"* ]]; then row PASS entry "Files -> video player" "$l; ${r#PASS }" "$(lineno 'media files open VIDEO')"
        else row FAIL entry "Files -> video player" "${l:-no open line}; ${r#* }; top $t" "logcat.txt"; fi
        leave_video; nap 1
        [ "$(top)" = "$FILES" ] && row INFO entry "video: back to Files" "MEDIA_STOP/Back returns to Files" "-"
    else row FAIL entry "Files -> video player" "could not reach Movies/chroma-test.mp4 ($GOTO)" "ui/"; fi
    unit_done

    BLABEL="entry: music"
    if open_in_files Music song.flac; then
        wait_for 'media music (prepared dur=|error )' 15 "$BLABEL" > /dev/null; nap 2
        l=$(since 'media files open AUDIO' | tail -1 | sed 's/.*media files //' | cut -c1-160); t=$(top); s=$(session_state)
        r=$(since 'media music prepared dur=' | tail -1 | sed 's/.*media music //')
        if [[ $l == *"-> MusicPlayerActivity"* ]] && [ -n "$r" ] && [ "$t" = "$PKG/.MusicPlayerActivity" ] && [ "$s" = 3 ]; then
            row PASS entry "Files -> music player" "$l; $r; PrismMusic session state 3 (playing)" "$(lineno 'media files open AUDIO')"
        else row FAIL entry "Files -> music player" "${l:-no open line}; ${r:-no prepared}; top $t; session '$s'" "logcat.txt"; fi
        music_stop; key 4; nap 1
    else row FAIL entry "Files -> music player" "could not reach Music/song.flac ($GOTO)" "ui/"; fi
    unit_done

    BLABEL="entry: photo"
    if open_in_files Pictures plain.png; then
        wait_for 'media photo decoded plain.png' 8 "$BLABEL" > /dev/null; nap 1
        l=$(since 'media files open IMAGE' | tail -1 | sed 's/.*media files //' | cut -c1-160); t=$(top); r=$(shot entry-photo nocam)
        if [[ $l == *"-> PhotoViewerActivity"* ]] && since 'media photo decoded plain.png' > /dev/null && [ "$t" = "$PKG/.PhotoViewerActivity" ] && [ "${r%% *}" = ok ]; then
            row PASS entry "Files -> photo viewer" "$l; $(since 'media photo decoded plain.png' | tail -1 | sed 's/.*media photo //'); screencap $r" "$(lineno 'media files open IMAGE'), shots/entry-photo.png"
        else row FAIL entry "Files -> photo viewer" "${l:-no open line}; top $t; screencap $r" "logcat.txt"; fi
        key 4; nap 1
    else row FAIL entry "Files -> photo viewer" "could not reach Pictures/plain.png ($GOTO)" "ui/"; fi
    files_reset
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: isolation
step_isolation() {
    local main0 main1 p out t h s gone
    BLABEL=isolation
    files_reset
    sh_ "am start -n $HOME_" > /dev/null; nap 2
    sh_ "am start -n $SETTINGS" > /dev/null; nap 2
    if ! { files_open > /dev/null && enter Download; }; then
        row FAIL isolation ":media crashed while browsing" "could not open Files on Download ($GOTO)" "ui/"; unit_done; return
    fi
    main0=$(sh_ "pidof $PKG"); p=$(mpid)
    if [ -z "$p" ]; then
        row FAIL isolation ":media crashed while browsing" "no :media pid while Files is browsing (top=$(top))" "logcat.txt"; unit_done; return
    fi
    mark
    out=$(sh_ "am crash $p 2>&1"); nap 4
    main1=$(sh_ "pidof $PKG"); t=$(top)
    # Home and Settings live in the main process: an unchanged main pid is the proof they stayed up.
    # The task records are only extra context (grep counts over dumpsys can include stale entries).
    h=$(sh_ "dumpsys activity activities" | grep -c "$HOME_"); s=$(sh_ "dumpsys activity activities" | grep -c "$SETTINGS")
    gone=yes; [ -n "$(mpid | grep -w "$p")" ] && gone=no
    shot isolation-after nocam > /dev/null
    if [ "$gone" = yes ] && [ -n "$main0" ] && [ "$main0" = "$main1" ]; then
        row PASS isolation ":media crashed while browsing" "am crash $p: ${out:-done}; main pid $main0 unchanged, so Home and Settings (same process) stayed up; task records Home $h, Settings $s; top $t; new :media pid: '$(mpid)'" "shots/isolation-after.png"
    else row FAIL isolation ":media crashed while browsing" "am crash $p: ${out:-done}; :media gone=$gone; main $main0 -> $main1; Home records $h; Settings records $s; top $t" "logcat.txt, shots/isolation-after.png"; fi
    since "FATAL EXCEPTION|AndroidRuntime|$PKG" | head -40 > "$O/isolation-log.txt"
    files_reset
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: usb
step_usb() {
    local why="user's USB stick is private; needs a test stick" c
    for c in "copy to USB" "cut across volumes (USB)" "delete on USB" "browse the USB volume (grid, categories, empty texts)" \
             "fill the target (storage full)" "stick pulled while browsing" "stick pulled while copying"; do
        row SKIPPED usb "$c" "$why" "-"
    done
    unit_done
}

# ---------------------------------------------------------------------------------------------------- main
# The lock first, before anything touches the device. device-lock.sh take waits while busy, so check who holds it:
# another holder means exit now (no trap installed yet, so nothing is sent to the projector).
holder=$(bash tools/device-lock.sh who | cut -d' ' -f1)
if [ "$holder" != free ] && [ "$holder" != media22 ]; then
    echo "projector busy: held by $(bash tools/device-lock.sh who); nothing done"; rm -rf "$O"; exit 1
fi
if [ "$holder" = free ]; then bash tools/device-lock.sh take media22 || { rm -rf "$O"; exit 1; }; fi
TOOK_LOCK=1
trap finish EXIT
trap 'exit 130' INT TERM
$ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
start_logcat -T 1
nap 2
GLC0=$(sh_ "settings get global general_last_channel")
row INFO start "start state" "top=$(top) general_last_channel=$GLC0 gf_screen_saver=$(sh_ 'settings get global gf_screen_saver')" "-"
miss=
for f in "Movies/hevc-4k.mkv" "Movies/Été #1 100% 中文.mp4" "Movies/chroma-test.mp4" "Documents/doc.pdf" "Documents/doc.docx" \
         "Download/app.apk" "Pictures/plain.png" "Music/song.flac"; do
    [ -n "$(sh_ "ls '$SD/$f' 2>/dev/null")" ] || miss="$miss $f"
done
[ -n "$miss" ] && row FAIL start "kit files" "missing on the projector:$miss" "-"
echo "Prism Files check -> $O"
for s in $STEPS; do
    STEPNO=$((STEPNO + 1))
    case $s in
        ops) step_ops;; names) step_names;; saver) step_saver;; entry) step_entry;; isolation) step_isolation;; usb) step_usb;;
        *) row FAIL "$s" "unknown step" "-" "-";;
    esac
done
SUB=0; DONE=$UNITS; bar "done"
exit 0
