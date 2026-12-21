#!/bin/bash
# Prism Video device test (Prism media apps plan, Task 9): the gate for removing VAVA's video players.
#
# usage: tools/tests/media-video-check.sh [STEP ...]        STEP: files resume entry isolation heat (default: all five)
#   env  HTTP_BASE=http://<mac-lan-ip>:8000   the test-media folder served from the Mac for the http MP4 and HLS rows
#                                             (cd $CHROMA_DATA/test-media && python3 -m http.server 8000 --bind <ip>,
#                                             in its own Terminal tab). Empty: those rows are SKIPPED.
#        FILES="a.mp4 b.mkv"                  only these kit files in the files step (default: the whole video kit)
#        HEAT_MIN=30                          length of the heat run in minutes
#
# Uses only the internal kit in /sdcard/Movies (never a USB volume: the only stick on the projector is the user's own).
# Every step drives Prism's player through adb: the .VideoPlayerHook alias (loop/log extras), keys and implicit
# intents; Android's "Open with" chooser (VAVA's player is still in the image) is answered with Prism, Just once.
#   files      per kit file: picture (adb screencap; the camera only when the screencap is blank), `media decoder`
#              naming OMX.MS* for H.264/HEVC/VP9/MPEG-2, audio playing (dumpsys audio), seek +/-5 s (Right/Left), FF
#              (+10 s), sound-track switch (files with 2 tracks), subtitle switch (CAPTIONS, files with subtitles),
#              speed 1.5x (menu, measured, then back to 1.0) and A-B repeat (menu). wmv2.wmv and flv1.flv: the play
#              error shows once. Dolby Vision and PGS: SKIPPED unless dv.mp4 / pgs.mkv are in /sdcard/Movies.
#   resume     h264-1080p.mp4 to 30 s, Back, open again: resume card and playback near 30 s; `adb reboot`, wait for
#              the device (bounded), "Live TV or Prism" chooser answered Live TV / Just once if it shows, AT+Temperature
#              lines must arrive again, then the same card.
#   entry      implicit VIEW video/mp4 content://media/... ; VIEW appo/video/* (Task 8); http MP4 and HLS from HTTP_BASE.
#              Bluetooth receive: SKIPPED (needs the user).
#   isolation  Prism Settings (.MainActivity) started first (main process), then a film on top; the :media process is
#              crashed with `am crash PID` (user build: shell may not signal another uid and there is no su); no
#              :media pid is a FAIL; the main process pid, Settings and the Home apps must stay.
#   heat       hevc-hdr10-4k.mkv on Repeat current for HEAT_MIN minutes. Waits until watch-fans runs in its own tab:
#                python3 tools/watch-fans.py --no-shutdown | tee "$CHROMA_LOGS/media-check/watch-fans.txt"
#              Stops at once (back to LiveTV) when a fan races (>= 90 %), a sensor reaches the watch limit (NtcCw1 68,
#              others 64), temperature lines stop for 60 s, watch-fans says SHUTDOWN/STOP, or the player stops.
# Writes $CHROMA_LOGS/media-check/video-DATE/: table.txt (PASS/FAIL/SKIPPED/INFO rows with evidence), logcat.txt, shots/,
# heat.tsv. The EXIT trap (any end, Ctrl-C included) puts speed 1.0 and Repeat once back, returns to LiveTV
# (TurnkeyUiMainActivity, HDMI 1), reads general_last_channel (never writes it) and releases the device lock.
# Never: picture/3D/HDR writes, system writes, power off. One-line progress bar; rows go to the files, the table is
# printed at the end.

. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO" || exit 2
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"
PKG=org.prism.projector
HOOK=$PKG/.VideoPlayerHook
PLAYER=$PKG/.VideoPlayerActivity
TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
MOV=/storage/emulated/0/Movies
: "${HEAT_MIN:=30}"
STEPS="${*:-files resume entry isolation heat}"
KIT="h264-1080p.mp4 hevc-4k.mkv hevc-hdr10-4k.mkv vp9.webm mpeg2.ts mpeg2.vob mpeg4.avi flv1.flv wmv2.wmv two-tracks.mkv vobsub.mkv gbk.mp4"
UNICODE_NAME=$'\xc3\x89t\xc3\xa9 #1 100% \xe4\xb8\xad\xe6\x96\x87.mp4'     # "Été #1 100% 中文.mp4"
: "${FILES:=$KIT $UNICODE_NAME}"
O=$CHROMA_LOGS/media-check/video-$(date +%Y%m%d-%H%M%S)
WATCH=$CHROMA_LOGS/media-check/watch-fans.txt
LOG=$O/logcat.txt
TAB=$O/table.txt
mkdir -p "$O/shots" || exit 2
: > "$TAB"
MARK=0 LC_PID= TOOK_LOCK= SPEED_DIRTY= LOOP_DIRTY= MASK=

# ---------------------------------------------------------------------------------------------------- progress bar
UNITS=0 DONE=0 STEPNO=0 STEPCOUNT=0
for s in $STEPS; do
    STEPCOUNT=$((STEPCOUNT + 1))
    case $s in files) UNITS=$((UNITS + 13));; resume) UNITS=$((UNITS + 4));; entry) UNITS=$((UNITS + 4));;
        isolation|chooser) UNITS=$((UNITS + 1));; heat) UNITS=$((UNITS + HEAT_MIN));; esac
done
[ $UNITS -gt 0 ] || UNITS=1
SUB=0   # progress inside the current unit, 0..99
bar() {   # bar LABEL: one line, redrawn in place, fits the terminal width (re-read every time)
    local cols w f i b= t pct
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    pct=$(( (DONE * 100 + SUB) / UNITS )); [ $pct -gt 100 ] && pct=100
    w=$((cols / 4)); [ $w -lt 10 ] && w=10; [ $w -gt 40 ] && w=40
    f=$((pct * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  step %d/%d  %s' "$b" "$pct" "$STEPNO" "$STEPCOUNT" "$1")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
unit_done() { DONE=$((DONE + 1)); SUB=0; }
nap() { perl -e "select(undef, undef, undef, $1)"; }

# ---------------------------------------------------------------------------------------------------- table rows
# row RESULT STEP CASE DETAIL EVIDENCE   (RESULT: PASS FAIL SKIPPED INFO); IP addresses are masked
row() {
    local d=$4 e=$5
    [ -n "$MASK" ] && { d=${d//$MASK/<mac>}; e=${e//$MASK/<mac>}; }
    d=${d//$CHROMA_IP/<projector>}
    printf '%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$d" "$e" >> "$TAB"
}

# ---------------------------------------------------------------------------------------------------- adb helpers
sh_() { $A shell "$@" 2>/dev/null | tr -d '\r'; }
key() { $A shell input keyevent "$@" >/dev/null 2>&1; }
top() { sh_ "dumpsys activity activities" | sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ }]*\).*/\1/p' | head -1; }
urlenc() { python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$1"; }
start_logcat() { $A logcat -v threadtime "$@" >> "$LOG" 2>&1 & LC_PID=$!; }
stop_logcat() { [ -n "$LC_PID" ] && kill "$LC_PID" 2>/dev/null; wait "$LC_PID" 2>/dev/null; LC_PID=; }
mark() { MARK=$(wc -l < "$LOG" | tr -d ' '); }
since() { tail -n +$((MARK + 1)) "$LOG" | grep -E -- "$1"; }
# lineno REGEX: "logcat.txt:L<n>" of the first match after the mark
lineno() { local n; n=$(awk -v m="$MARK" -v r="$1" 'NR > m && $0 ~ r { print NR; exit }' "$LOG"); echo "logcat.txt:L${n:-?}"; }
# wait_for REGEX SECONDS LABEL: until a line after the mark matches; 1 when it never does
wait_for() {
    local i n=$(($2 * 4))
    for ((i = 0; i < n; i++)); do
        since "$1" > /dev/null && return 0
        SUB=$((i * 90 / n)); bar "$3"
        nap 0.25
    done
    since "$1" > /dev/null
}
ms_of() { awk '{ split($2, t, /[:.]/); print ((t[1] * 60 + t[2]) * 60 + t[3]) * 1000 + t[4] }'; }

# state: logs the player's state line through the hook; sets ST (line), ST_POS, ST_TS (ms of day), ST_DUR, ST_NAUDIO
state() {
    local m=$MARK
    mark
    $A shell am start -n $HOOK --ez log true > /dev/null 2>&1
    ST= ST_POS=-1 ST_TS=0 ST_DUR=-1 ST_NAUDIO=0
    if wait_for 'Prism *: media state ' 5 "${BLABEL:-state}"; then
        ST=$(since 'Prism *: media state ' | tail -1)
        ST_POS=$(sed -n 's/.* pos=\(-\{0,1\}[0-9]*\) .*/\1/p' <<< "$ST")
        ST_DUR=$(sed -n 's/.* dur=\(-\{0,1\}[0-9]*\) .*/\1/p' <<< "$ST")
        ST_TS=$(ms_of <<< "$ST")
        ST_NAUDIO=$(grep -o ' audio\[' <<< "$ST" | wc -l | tr -d ' ')
    fi
    MARK=$m
}

safe() { LC_ALL=C sed 's/[^A-Za-z0-9.-]/_/g' <<< "$1"; }
# shot NAME [nocam]: adb screencap into shots/NAME.png; prints "ok STATS" or "blank STATS"; the camera photo (shots/NAME.jpg)
# is taken only when the screencap is blank
shot() {
    local p=$O/shots/$1.png r
    sh_ "screencap -p /sdcard/media9.png" > /dev/null
    $A pull /sdcard/media9.png "$p" > /dev/null 2>&1
    sh_ "rm -f /sdcard/media9.png"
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

# chooser LABEL_REGEX: when Android's "Open with" chooser is on top, taps the entry whose text matches, then Just once.
# Prints "none", "picked TEXT" or "failed WHY"
chooser() {
    local i t xml b
    for ((i = 0; i < 12; i++)); do
        t=$(top); case $t in *ResolverActivity*|*ChooserActivity*) break;; esac
        case $t in "$PKG"/*|*TurnkeyUi*|com.smc.*|com.appo.*) [ $i -ge 4 ] && { echo none; return; };; esac
        nap 0.5
    done
    case $t in *ResolverActivity*|*ChooserActivity*) ;; *) echo none; return;; esac
    sh_ "uiautomator dump /sdcard/media9-ui.xml" > /dev/null
    sh_ "cat /sdcard/media9-ui.xml; rm -f /sdcard/media9-ui.xml" > "$O/ui.xml"
    b=$(python3 - "$1" "$O/ui.xml" <<'PY'
import re, sys
xml = open(sys.argv[2], errors="replace").read(); want = re.compile(sys.argv[1])
def centre(s):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", s)); return "%d %d" % ((x1 + x2) // 2, (y1 + y2) // 2)
item = once = None; names = []
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = re.search(r' text="([^"]*)"', n).group(1); rid = re.search(r'resource-id="([^"]*)"', n).group(1)
    bd = re.search(r'bounds="([^"]*)"', n).group(1)
    if rid == "android:id/text1": names.append(t)
    if rid == "android:id/text1" and want.search(t) and item is None: item = (t, centre(bd))
    if rid == "android:id/button_once": once = centre(bd)
    # Android offers the last choice alone ("Open with Prism", Just once / Always): Just once is enough
    for lead in ("Open with ", "Complete action using "):
        if rid == "android:id/title" and t.startswith(lead) and want.search(t[len(lead):]) and item is None: item = (t, "")
print("%s|%s|%s|%s" % ((item[1] or "-") if item else "", once or "", item[0] if item else "", "+".join(names)))
PY
)
    IFS='|' read -r xy once name names <<< "$b"
    if [ -z "$xy" ] || [ -z "$once" ]; then echo "failed (entries: $names)"; return; fi
    [ "$xy" != - ] && { $A shell input tap $xy > /dev/null 2>&1; nap 1; }
    $A shell input tap $once > /dev/null 2>&1; nap 1
    echo "picked $name of [$names], Just once"
}

# menu_row N KEYS...: opens the Video menu, moves to main row N (0 = Image mode ... 5 Sound track, 6 Speed, 8 A-B), then sends KEYS
menu_row() {
    local n=$1 k=() i; shift
    for ((i = 0; i < n; i++)); do k+=(20); done
    key 82 "${k[@]}" "$@"
}

player_top() { case $(top) in "$PLAYER"|"$HOOK") return 0;; esac; return 1; }   # the hook alias shows as its own name
leave_player() {   # MEDIA_STOP finishes the player; Back up to 3 times as a fallback
    local i
    key 86; nap 1
    for ((i = 0; i < 3; i++)); do player_top || return 0; key 4; nap 1; done
    player_top && return 1 || return 0
}

livetv() { sh_ "am start -n $TV" > /dev/null; }

temps_line() { grep -o 'AT+Temperature#[A-Za-z0-9:,]*' "$LOG" | tail -1; }

# ---------------------------------------------------------------------------------------------------- end / trap
reset_speed() {   # a 1.5x left in the prefs by an interrupted speed row: open a film, Speed row, back to 1.0
    mark
    sh_ "am start -n $HOOK -d file://$MOV/h264-1080p.mp4" > /dev/null
    if wait_for 'Prism *: media prepared' 20 "putting speed 1.0 back"; then
        since 'Prism *: media resume card' > /dev/null && { key 23; nap 0.5; }
        menu_row 6 23; nap 1
        # the list opens on the saved speed: Up to 1.0 (index 2 of 0.5 0.75 1 1.25 1.5 2)
        local i; for ((i = 0; i < 5; i++)); do key 19; done
        key 20 20 23; nap 1; key 82; nap 0.5
        since 'media menu speed 1.0' > /dev/null && SPEED_DIRTY=
    fi
}
# mask_ip DIR: replaces the Mac's LAN address (and the HTTP_BASE host) with x.x.x.x in every text file of DIR
mask_ip() {
    local ip f
    for ip in $(ipconfig getifaddr en0 2>/dev/null) $(ipconfig getifaddr en1 2>/dev/null) $MASK; do
        [[ $ip =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || continue
        grep -rlIF -- "$ip" "$1" 2>/dev/null | while IFS= read -r f; do
            LC_ALL=C sed -i '' "s/${ip//./\\.}/x.x.x.x/g" "$f"
        done
    done
}

finish() {
    local rc=$? glc t
    trap '' INT TERM
    set +e
    [ -n "$SPEED_DIRTY" ] && reset_speed
    if [ -n "$LOOP_DIRTY" ]; then
        sh_ "am start -n $HOOK --es loop ONCE" > /dev/null; nap 1.5
        player_top && leave_player
        LOOP_DIRTY=
    fi
    player_top && leave_player
    livetv; nap 3
    t=$(top); glc=$(sh_ "settings get global general_last_channel")
    stop_logcat
    printf '\n'
    row INFO end "end state" "top=$t general_last_channel=$glc (read only)" "-"
    echo "end: top=$t general_last_channel=$glc"
    if [ -n "$SPEED_DIRTY" ]; then echo "NOT RESTORED: video speed is not 1.0; open a film, Menu > Speed > 1x"; fi
    [ -n "$TOOK_LOCK" ] && bash tools/device-lock.sh release media9 > /dev/null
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

# ---------------------------------------------------------------------------------------------------- step: files
file_test() {   # file_test NAME
    local f=$1 sf u st dec vdec adec pic pid aud t1 t2 t3 p0 n lab first i r ts1 pos1 ts2 pos2 ratio expect_err=
    BLABEL="files: $f"
    sf=$(safe "${f%.*}")
    u="file://$MOV/$(urlenc "$f")"
    case $f in wmv2.wmv|flv1.flv) expect_err=1;; esac
    player_top && leave_player
    mark
    sh_ "am start -n $HOOK -d '$u' --es loop ONE --ez log true" > /dev/null
    LOOP_DIRTY=1
    if ! wait_for 'Prism *: media (prepared|error card shown)' 30 "$BLABEL: opening"; then
        row FAIL files "$f open" "no 'media prepared' and no error card in 30 s" "$(lineno 'media open')"
        leave_player; return
    fi
    if since 'Prism *: media error card shown' > /dev/null && ! since 'Prism *: media prepared' > /dev/null; then
        nap 6     # a second card would show within this time
        n=$(since 'Prism *: media error card shown' | wc -l | tr -d ' ')
        pic=$(shot "$sf-error" nocam)
        if [ "$f" = mpeg2.vob ] && since 'media play error code=2006' > /dev/null; then
            # accepted limit: MediaProvider does not index .vob, so scoped storage denies the read (EACCES)
            row KNOWN-LIMIT files "$f open" "play error shown $n time(s): $(since 'media play error code=' | tail -1 | sed 's/.*media play error //' | cut -c1-90); .vob is not indexed by MediaProvider (accepted: formats kept light)" "$(lineno 'media error card shown'), shots/$sf-error.png"
        elif [ -n "$expect_err" ] && [ "$n" = 1 ]; then
            row PASS files "$f play error" "play error shown once ($(since 'media play error code=' | tail -1 | sed 's/.*media play error //' | cut -c1-90)); screencap: $pic" "$(lineno 'media error card shown'), shots/$sf-error.png"
        else
            row FAIL files "$f open" "error card shown $n time(s)$([ -z "$expect_err" ] && echo ', file should play'): $(since 'media play error code=' | tail -1 | sed 's/.*media play error //' | cut -c1-120)" "$(lineno 'media error card shown'), shots/$sf-error.png"
        fi
        key 4; nap 1; player_top && leave_player
        return
    fi
    [ -n "$expect_err" ] && row INFO files "$f" "plays (expected the play error; FLV1/WMV2 support is optional)" "$(lineno 'media prepared')"
    if since 'Prism *: media resume card at' > /dev/null; then    # a resume point from an earlier run: OK plays from 0
        nap 1; key 23; wait_for 'media resume declined' 2 "$BLABEL: resume card" > /dev/null || { key 23; nap 0.5; }
    fi
    SUB=20; bar "$BLABEL: picture"; nap 2
    # picture
    pic=$(shot "$sf-first")
    if [ "${pic%% *}" = ok ]; then row PASS files "$f picture" "screencap $pic" "shots/$sf-first.png"
    elif [[ $pic == *"camera used"* ]]; then row INFO files "$f picture" "screencap blank, camera photo to check by eye: $pic" "shots/$sf-first.jpg"
    else row FAIL files "$f picture" "screencap blank: $pic" "shots/$sf-first.png"; fi
    # decoder
    dec=$(since 'Prism *: media decoder video=' | tail -1 | sed 's/.*media decoder //')
    vdec=$(sed -n 's/video=\([^ ]*\).*/\1/p' <<< "$dec"); adec=$(sed -n 's/.*audio=\([^ ]*\).*/\1/p' <<< "$dec")
    case $f in
        mpeg4.avi|flv1.flv|wmv2.wmv)
            if [ -n "$vdec" ] && [ "$vdec" != none ]; then row PASS files "$f decoder" "$dec" "$(lineno 'media decoder video=')"
            else row FAIL files "$f decoder" "no video decoder: ${dec:-no line}" "$(lineno 'media open')"; fi;;
        *)  case $vdec in OMX.MS*) row PASS files "$f decoder" "$dec" "$(lineno 'media decoder video=')";;
                *) row FAIL files "$f decoder" "video decoder is not OMX.MS*: ${dec:-no line}" "$(lineno 'media open')";; esac;;
    esac
    # audio: an audio decoder, and the :media process has a started AudioTrack
    pid=$(sh_ "pidof $PKG:media")
    aud=$(sh_ "dumpsys audio" | grep -c "u/pid:[0-9]*/$pid state:started")
    if [ -n "$adec" ] && [ "$adec" != none ] && [ "${aud:-0}" -gt 0 ]; then row PASS files "$f audio" "audio=$adec, AudioTrack started (pid $pid)" "$(lineno 'media decoder video='), dumpsys audio"
    else row FAIL files "$f audio" "audio decoder '$adec', started AudioTracks of :media: ${aud:-0}" "$(lineno 'media decoder video=')"; fi
    # seek +5 / -5
    SUB=35; state; p0=$ST_POS; n=$ST_NAUDIO
    mark; key 22
    if wait_for 'Prism *: media seek to ' 5 "$BLABEL: seek +5"; then t1=$(since 'Prism *: media seek to ' | tail -1 | sed 's/.*seek to //')
    else t1=-1; fi
    nap 1; mark; key 21
    if wait_for 'Prism *: media seek to ' 5 "$BLABEL: seek -5"; then t2=$(since 'Prism *: media seek to ' | tail -1 | sed 's/.*seek to //')
    else t2=-1; fi
    if [ "$t1" -ge 0 ] && [ "$t2" -ge 0 ] && [ $((t1 - p0)) -ge 3500 ] && [ $((t1 - p0)) -le 8000 ] \
        && [ $((t1 - t2)) -ge 2500 ] && [ $((t1 - t2)) -le 5500 ]; then
        row PASS files "$f seek +/-5 s" "pos $p0 -> Right: seek to $t1 -> Left: seek to $t2" "$(lineno 'media seek to')"
    else row FAIL files "$f seek +/-5 s" "pos $p0 -> Right: seek to $t1 -> Left: seek to $t2" "logcat.txt (media seek to)"; fi
    # FF
    nap 1; mark; key 90
    if wait_for 'Prism *: media seek to ' 5 "$BLABEL: FF"; then t3=$(since 'Prism *: media seek to ' | tail -1 | sed 's/.*seek to //')
    else t3=-1; fi
    if [ "$t3" -ge 0 ] && [ $((t3 - t2)) -ge 9000 ] && [ $((t3 - t2)) -le 14000 ]; then
        row PASS files "$f FF" "FF: seek to $t3 (from about $t2, +10 s step)" "$(lineno 'media seek to')"
    else row FAIL files "$f FF" "FF: seek to $t3 after $t2" "logcat.txt (media seek to)"; fi
    # sound track switch (2+ tracks only)
    SUB=50; bar "$BLABEL: sound track"; nap 1
    if [ "${n:-0}" -ge 2 ]; then
        first=$(grep -o 'audio\[[0-9]* [^]]* sel\]' <<< "$ST" | head -1)
        mark; menu_row 5 23 20 23; nap 1.5; key 82; nap 1
        lab=$(since 'media menu sound ' | tail -1 | sed 's/.*media menu sound //')
        state
        r=$(grep -o 'audio\[[0-9]* [^]]* sel\]' <<< "$ST" | head -1)
        if [ -n "$lab" ] && [ -n "$r" ] && [ "$r" != "$first" ]; then
            row PASS files "$f sound track" "$first -> $r (menu: $lab)$(since 'media decoder video=' | tail -1 | sed 's/.*media decoder / then /')" "$(lineno 'media menu sound ')"
        else row FAIL files "$f sound track" "before $first, menu '$lab', after '${r:-none}'" "logcat.txt (media menu sound)"; fi
    else
        row INFO files "$f sound track" "n/a: $n audio track(s)" "-"
    fi
    # subtitle switch (CAPTIONS: Off -> first subtitle -> ... -> Off)
    SUB=60; bar "$BLABEL: subtitles"
    mark; key 175
    wait_for 'media menu captions ' 4 "$BLABEL: subtitles" > /dev/null
    lab=$(since 'media menu captions ' | tail -1 | sed 's/.*media menu captions //')
    nap 1.5
    if [ "$lab" = Off ]; then     # a subtitle the engine selected by default went off: CAPTIONS again
        mark; key 175
        wait_for 'media menu captions ' 4 "$BLABEL: subtitles" > /dev/null
        lab=$(since 'media menu captions ' | tail -1 | sed 's/.*media menu captions //')
        nap 1.5
    fi
    if [ -z "$lab" ]; then row FAIL files "$f subtitle switch" "no 'media menu captions' line after CAPTIONS" "-"
    elif [ "$lab" = Off ]; then
        row INFO files "$f subtitle switch" "n/a: no subtitles (CAPTIONS gives '$lab')" "$(lineno 'media menu captions ')"
    else
        r=$(since 'media subtitle (built-in|external) ' | tail -1 | sed 's/.*media subtitle //')
        if [ -n "$r" ]; then row PASS files "$f subtitle switch" "CAPTIONS -> $lab; $r" "$(lineno 'media menu captions '), shots/$sf-sub.png"
        else row FAIL files "$f subtitle switch" "CAPTIONS -> $lab but no 'media subtitle' line" "$(lineno 'media menu captions ')"; fi
        shot "$sf-sub" > /dev/null
        for ((i = 0; i < 8; i++)); do     # back to Off
            mark; key 175; wait_for 'media menu captions ' 3 "$BLABEL: subtitles off" > /dev/null
            [ "$(since 'media menu captions ' | tail -1 | sed 's/.*media menu captions //')" = Off ] && break
        done
    fi
    # speed 1.5x (menu), measured over about 5 s, then 1.0
    SUB=70; bar "$BLABEL: speed"
    mark; SPEED_DIRTY=1; menu_row 6 23 20 20 23; nap 1; key 82; nap 1
    if since 'media menu speed 1.5' > /dev/null; then
        state; ts1=$ST_TS; pos1=$ST_POS; nap 5; state; ts2=$ST_TS; pos2=$ST_POS
        ratio=$(awk -v a="$pos1" -v b="$pos2" -v c="$ts1" -v d="$ts2" 'BEGIN { if (d > c) printf "%.2f", (b - a) / (d - c); else print 0 }')
        if awk -v r="$ratio" 'BEGIN { exit !(r >= 1.3 && r <= 1.7) }'; then
            row PASS files "$f speed 1.5x" "menu speed 1.5; position +$((pos2 - pos1)) ms in $((ts2 - ts1)) ms = ${ratio}x" "$(lineno 'media menu speed 1.5')"
        else row FAIL files "$f speed 1.5x" "menu speed 1.5; position $pos1 -> $pos2 in $((ts2 - ts1)) ms = ${ratio}x" "$(lineno 'media menu speed 1.5')"; fi
    else row FAIL files "$f speed 1.5x" "no 'media menu speed 1.5' line" "-"; fi
    mark; menu_row 6 23 19 19 23; nap 1; key 82; nap 1
    if since 'media menu speed 1.0' > /dev/null; then SPEED_DIRTY=; else reset_speed; fi
    # A-B repeat: A, 3 s, B, wait for the loop back to A, then off
    SUB=85; bar "$BLABEL: A-B"
    mark; menu_row 8 23; nap 3; key 23; nap 0.5; key 82
    if wait_for 'Prism *: media ab loop to ' 9 "$BLABEL: A-B"; then
        row PASS files "$f A-B repeat" "$(since 'media menu ab ' | sed 's/.*media menu //' | tr '\n' ';' | sed 's/;$//'); $(since 'media ab loop to ' | head -1 | sed 's/.*media //')" "$(lineno 'media ab loop to ')"
    else row FAIL files "$f A-B repeat" "no loop back: $(since 'media menu ab ' | sed 's/.*media menu //' | tr '\n' ';')" "logcat.txt (media menu ab)"; fi
    menu_row 8 23; nap 0.5; key 82; nap 0.5
    leave_player || row FAIL files "$f leave" "player still on top after Stop and Back" "-"
}

step_files() {
    local f nf=0
    for f in $KIT; do
        case " $FILES " in *" $f "*) ;; *) continue;; esac
        file_test "$f"; nf=$((nf + 1)); [ $nf -le 12 ] && unit_done
    done
    case $FILES in *"$UNICODE_NAME"*) file_test "$UNICODE_NAME";; esac
    while [ $nf -lt 12 ]; do unit_done; nf=$((nf + 1)); done
    for f in dv.mp4 pgs.mkv; do
        if [ -n "$(sh_ "ls $MOV/$f 2>/dev/null")" ]; then file_test "$f"
        else row SKIPPED files "$f" "no sample given (the kit cannot make it)" "-"; fi
    done
    row SKIPPED files "USB volume" "no test stick: the only stick (1BEF-15F6) is the user's own, never read" "-"
    row SKIPPED files "stick pulled during playback" "needs a test stick and the user to pull it" "-"
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: resume
open_h264() {   # the ordinary (non-hook) intent
    mark
    sh_ "am start -n $PLAYER -d file://$MOV/h264-1080p.mp4" > /dev/null
    wait_for 'Prism *: media prepared' 25 "$1"
}
step_resume() {
    local saved start i card glc t xy
    BLABEL="resume"
    player_top && leave_player
    sh_ "am start -n $HOOK --es loop ONCE" > /dev/null; nap 1.5; player_top && leave_player; LOOP_DIRTY=
    if ! open_h264 "resume: opening h264-1080p.mp4"; then row FAIL resume "open" "no media prepared" "-"; unit_done; unit_done; unit_done; unit_done; return; fi
    if since 'Prism *: media resume card at' > /dev/null; then key 23; nap 0.5; fi
    for ((i = 0; i < 30; i++)); do SUB=$((i * 3)); bar "resume: playing to 30 s ($((i + 1))/30 s)"; nap 1; done
    state
    mark; key 4; nap 1; player_top && key 4; nap 1; player_top && key 4; nap 1
    saved=$(since 'media resume saved .*h264-1080p.mp4' | tail -1 | sed -n 's/.* pos=\([0-9]*\) .*kept=\([0-9-]*\).*/\1 \2/p')
    unit_done
    t=$(top)
    if open_h264 "resume: opening again"; then
        start=$(since 'Prism *: media open .*h264-1080p.mp4' | tail -1 | sed -n 's/.* start=\([0-9]*\).*/\1/p')
        card=$(since 'Prism *: media resume card at' | tail -1 | sed 's/.*media //')
        nap 1; shot resume-card > /dev/null; state
        if [ -n "$card" ] && [ "${start:-0}" -ge 28000 ] && [ "${start:-0}" -le 36000 ] && [ "$ST_POS" -ge 28000 ] && [ "$ST_POS" -le 40000 ]; then
            row PASS resume "Back and open again" "left with Back (saved pos/kept: $saved; top after Back: $t); reopened start=$start, $card, playing at $ST_POS ms" "$(lineno 'media resume card at'), shots/resume-card.png"
        else row FAIL resume "Back and open again" "saved: '$saved', start=$start, card='$card', pos=$ST_POS" "$(lineno 'media open')"; fi
    else row FAIL resume "Back and open again" "no media prepared on the second open" "-"; fi
    nap 3; leave_player
    unit_done
    # reboot
    stop_logcat
    echo "--- adb reboot $(date +%T) ---" >> "$LOG"
    $A reboot > /dev/null 2>&1
    nap 5
    local ok= w0; w0=$(date +%s)
    for ((i = 0; i < 300; i++)); do
        SUB=$((i * 80 / 300)); bar "resume: waiting for the projector after adb reboot ($i/300 s)"
        if [ $((i % 5)) = 0 ]; then
            $ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
            [ "$(sh_ "getprop sys.boot_completed")" = 1 ] && { ok=1; break; }
        fi
        nap 1
    done
    if [ -z "$ok" ]; then
        row FAIL resume "reboot" "the projector did not come back within 300 s" "-"
        echo; echo "the projector did not come back after adb reboot: stopping"; exit 1
    fi
    start_logcat
    row PASS resume "adb reboot" "boot_completed after $(( $(date +%s) - w0 )) s" "logcat.txt (after '--- adb reboot')"
    mark
    # home chooser, temperatures
    for ((i = 0; i < 20; i++)); do SUB=$((80 + i / 2)); bar "resume: after boot ($i/20 s)"; nap 1; done
    t=$(top)
    case $t in
        *ResolverActivity*|*ChooserActivity*)
            xy=$(chooser 'Live ?TV')
            row INFO resume "home chooser after boot" "a chooser was on top ($t): $xy" "-";;
        *) row INFO resume "home chooser after boot" "none; top=$t" "-";;
    esac
    local tl=
    for ((i = 0; i < 120; i++)); do
        tl=$(since 'AT\+Temperature#' | tail -1)
        [ -n "$tl" ] && break
        SUB=92; bar "resume: waiting for AT+Temperature after boot ($i/120 s)"; nap 1
    done
    if [ -z "$tl" ]; then
        row FAIL resume "temperatures after boot" "no AT+Temperature line within 120 s of boot (plus 20 s)" "logcat.txt"
        echo; echo "no temperature reports after the reboot: stopping (hardware safety)"; exit 1
    fi
    row PASS resume "temperatures after boot" "$(grep -o 'AT+Temperature#[A-Za-z0-9:,]*' <<< "$tl")" "$(lineno 'AT\\+Temperature#')"
    glc=$(sh_ "settings get global general_last_channel")
    row INFO resume "after boot" "general_last_channel=$glc, top=$(top)" "-"
    unit_done
    if open_h264 "resume: opening after the reboot"; then
        start=$(since 'Prism *: media open .*h264-1080p.mp4' | tail -1 | sed -n 's/.* start=\([0-9]*\).*/\1/p')
        card=$(since 'Prism *: media resume card at' | tail -1 | sed 's/.*media //')
        nap 1; shot resume-after-reboot > /dev/null
        if [ -n "$card" ] && [ "${start:-0}" -ge 28000 ]; then
            row PASS resume "card after reboot" "$(since 'media resume book entries=' | tail -1 | sed 's/.*media //'); start=$start, $card" "$(lineno 'media resume card at'), shots/resume-after-reboot.png"
        else row FAIL resume "card after reboot" "$(since 'media resume book' | tail -1 | sed 's/.*media //'); start=$start card='$card'" "$(lineno 'media open')"; fi
        nap 3; leave_player
    else row FAIL resume "card after reboot" "no media prepared" "-"; fi
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: entry
# entry_open CASE TYPE URI [DETAIL]: implicit VIEW, chooser answered with Prism; PASS when the player prepares the file
entry_open() {
    local c=$1 ty=$2 uri=$3 ch r
    player_top && leave_player
    mark
    sh_ "am start -a android.intent.action.VIEW -t '$ty' -d '$uri'" > /dev/null
    ch=$(chooser '^Prism$')
    if wait_for 'Prism *: media (prepared|error card shown)' 30 "entry: $c"; then
        if since 'Prism *: media prepared' > /dev/null; then
            nap 2; since 'Prism *: media resume card at' > /dev/null && { RESUMED=1; } || RESUMED=
            r=$(shot "entry-$c")
            ENTRY_DETAIL="$(since 'media video intent ' | tail -1 | sed 's/.*media video intent //; s/ scope=.*//' | cut -c1-80) -> $(since 'Prism *: media prepared' | tail -1 | sed 's/.*media //'); $(since 'media decoder video=' | tail -1 | sed 's/.*media decoder //'); chooser: $ch; screencap $r"
            return 0
        fi
    fi
    ENTRY_DETAIL="chooser: $ch; $(since 'media video intent |media play error' | tail -2 | sed 's/.*Prism *: //' | tr '\n' ';' | cut -c1-160); top=$(top)"
    return 1
}
step_entry() {
    local id ty
    BLABEL=entry
    id=$(sh_ "content query --uri content://media/external/video/media --projection _id:_display_name" | sed -n 's/.*_id=\([0-9]*\), _display_name=h264-1080p\.mp4$/\1/p' | head -1)
    if [ -n "$id" ] && entry_open content video/mp4 "content://media/external/video/media/$id"; then
        row PASS entry "VIEW video/mp4 content://media/external/video/media/<id>" "$ENTRY_DETAIL" "$(lineno 'media video intent'), shots/entry-content.png"
    else row FAIL entry "VIEW video/mp4 content://media/external/video/media/<id>" "id=${id:-not found}; $ENTRY_DETAIL" "logcat.txt"; fi
    leave_player; unit_done
    if entry_open appo 'appo/video/*' "file://$MOV/h264-1080p.mp4"; then
        row PASS entry "VIEW appo/video/* (VAVA explorer's type)" "$ENTRY_DETAIL; $(since 'PrismOpenAppo' | tail -1 | sed 's/.*PrismOpenAppo *: //')" "$(lineno 'PrismOpenAppo'), shots/entry-appo.png"
    else row FAIL entry "VIEW appo/video/*" "$ENTRY_DETAIL" "logcat.txt"; fi
    leave_player; unit_done
    if [ -z "$HTTP_BASE" ]; then
        row SKIPPED entry "http MP4" "HTTP_BASE not set" "-"; row SKIPPED entry "HLS" "HTTP_BASE not set" "-"
        unit_done
    else
        MASK=$(sed -n 's#^https\{0,1\}://\([^:/]*\).*#\1#p' <<< "$HTTP_BASE")
        if entry_open http video/mp4 "$HTTP_BASE/h264-1080p.mp4"; then
            mark; key 90; wait_for 'Prism *: media seek to ' 5 "entry: http seek" > /dev/null
            row PASS entry "http MP4 (served from the Mac)" "$ENTRY_DETAIL; FF: $(since 'media seek to' | tail -1 | sed 's/.*media //')" "logcat.txt (media video intent http), shots/entry-http.png"
        else row FAIL entry "http MP4" "$ENTRY_DETAIL" "logcat.txt"; fi
        leave_player; unit_done
        if entry_open hls application/vnd.apple.mpegurl "$HTTP_BASE/hls/index.m3u8"; then
            state
            local live=VOD; grep -q '#EXT-X-ENDLIST' "$CHROMA_DATA/test-media/hls/index.m3u8" 2>/dev/null || live=live
            local dur=$ST_DUR card=no; [ -n "$RESUMED" ] && card=yes
            mark; key 90; wait_for 'Prism *: media seek to ' 5 "entry: HLS seek" > /dev/null
            if [ "$live" = VOD ] && [ "${dur:-0}" -gt 0 ]; then
                row PASS entry "HLS index.m3u8" "$ENTRY_DETAIL; playlist is $live (EXT-X-ENDLIST): dur=$dur so the seek bar shows; resume card: $card (expected only from an earlier run's point); FF: $(since 'media seek to' | tail -1 | sed 's/.*media //')" "logcat.txt (media video intent http), shots/entry-hls.png"
            elif [ "$live" = live ] && [ "${dur:-0}" -le 0 ] && [ "$card" = no ]; then
                row PASS entry "HLS index.m3u8 (live)" "$ENTRY_DETAIL; dur=$dur (no seek bar), no resume card" "shots/entry-hls.png"
            else row FAIL entry "HLS index.m3u8" "$ENTRY_DETAIL; playlist $live, dur=$dur, resume card $card" "shots/entry-hls.png"; fi
        else row FAIL entry "HLS index.m3u8" "$ENTRY_DETAIL" "logcat.txt"; fi
        leave_player; unit_done
    fi
    row SKIPPED entry "file received over Bluetooth" "needs the user to send a file" "-"
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: chooser
# chooser (not in the default steps): a dry pass of chooser() on the current screen. A chooser left behind a task
# (the VIEW_INPUTS one Android shows after a reboot sits on the Home task) is brought up with Home and answered
# "Live TV, Just once"; then back to LiveTV.
step_chooser() {
    local r left
    BLABEL=chooser
    r=$(chooser 'Live TV')
    if [ "$r" = none ]; then
        left=$(sh_ "dumpsys activity activities" | grep -c 'Hist .*ResolverActivity')
        if [ "$left" -gt 0 ]; then key 3; nap 2; r=$(chooser 'Live TV'); fi
    fi
    shot chooser nocam > /dev/null
    case $r in
        none) row PASS chooser "chooser dry pass" "no chooser on screen or behind a task: none" "-";;
        picked*) nap 2; row PASS chooser "chooser dry pass" "$r; top after: $(top)" "shots/chooser.png";;
        *) row FAIL chooser "chooser dry pass" "$r" "ui.xml";;
    esac
    player_top || [ "$(top)" = "$TV" ] || { key 4; nap 1; }
    livetv; nap 2
    left=$(sh_ "dumpsys activity activities" | grep -c 'Hist .*ResolverActivity')
    row INFO chooser "choosers left" "$left ResolverActivity in the task list; top=$(top)" "-"
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: isolation
step_isolation() {
    local main0 main1 mpid h0 h1 how out t acts
    BLABEL=isolation
    player_top && leave_player
    sh_ "am start -n $PKG/.MainActivity" > /dev/null; nap 3
    main0=$(sh_ "pidof $PKG")
    mark
    sh_ "am start -n $HOOK -d file://$MOV/h264-1080p.mp4 --es loop ONE" > /dev/null; LOOP_DIRTY=1
    if ! wait_for 'Prism *: media prepared' 25 "isolation: film on top of Prism Settings"; then
        row FAIL isolation "setup" "no media prepared" "-"; unit_done; return
    fi
    since 'Prism *: media resume card at' > /dev/null && key 23
    nap 3
    mpid=$(sh_ "pidof $PKG:media")
    if [ -z "$mpid" ]; then    # nothing to kill: the row must not pass on an empty check
        row FAIL isolation ":media killed during playback" "no :media pid while the film plays (top=$(top))" "logcat.txt"
        player_top && leave_player; unit_done; return
    fi
    h0=$(sh_ "pidof com.smc.android.projectorsettings com.appo.launcher6")
    mark
    # user build: shell cannot kill another uid and has no su, so the process is crashed through ActivityManager
    out=$(sh_ "am crash $mpid 2>&1"); how="am crash $mpid: ${out:-done}"
    nap 4
    main1=$(sh_ "pidof $PKG"); h1=$(sh_ "pidof com.smc.android.projectorsettings com.appo.launcher6")
    t=$(top)
    acts=$(sh_ "dumpsys activity activities" | grep -c "$PKG/.MainActivity")
    local gone=yes; [ -n "$(sh_ "pidof $PKG:media" | grep -w "$mpid")" ] && gone=no
    if [ "$gone" = yes ] && [ -n "$main0" ] && [ "$main0" = "$main1" ] && [ "$h0" = "$h1" ] && [ "$acts" -gt 0 ]; then
        row PASS isolation ":media killed during playback" "media pid $mpid gone ($how); main pid $main0 unchanged; Home pids '$h0' unchanged; MainActivity records: $acts; top now $t; new :media pid: '$(sh_ "pidof $PKG:media")'" "$(lineno "$mpid"), dumpsys activity"
    else
        row FAIL isolation ":media killed during playback" "media pid $mpid gone=$gone ($how); main $main0 -> $main1; Home '$h0' -> '$h1'; MainActivity records: $acts; top $t" "logcat.txt"
    fi
    shot isolation-after > /dev/null
    sh_ "dumpsys activity processes" | grep -E "ProcessRecord.*$PKG" > "$O/isolation-processes.txt"
    since "FATAL EXCEPTION|AndroidRuntime|$PKG" | head -40 > "$O/isolation-log.txt"
    player_top && leave_player
    case $(top) in "$PKG"/*) key 4; nap 1;; esac
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: heat
step_heat() {
    local w0 i el min stop= tl fans racing t0 now pid wf drops
    BLABEL=heat
    player_top && leave_player
    w0=$(date +%s)
    # watch-fans must run in its own tab, writing $WATCH (started after this point)
    for ((i = 0; i < 900; i++)); do
        if [ -f "$WATCH" ] && [ $(stat -f %m "$WATCH") -ge $w0 ] && grep -q 'temps ' "$WATCH" && pgrep -f 'tools/watch-fans.py' > /dev/null; then break; fi
        SUB=0; bar "heat: start in its own tab: python3 tools/watch-fans.py --no-shutdown | tee $WATCH ($i/900 s)"
        nap 1
    done
    if ! grep -q 'temps ' "$WATCH" 2>/dev/null || [ $(stat -f %m "$WATCH" 2>/dev/null || echo 0) -lt $w0 ]; then
        row SKIPPED heat "30 min hevc-hdr10-4k.mkv" "watch-fans did not start within 15 min" "-"
        DONE=$((DONE + HEAT_MIN)); return
    fi
    wf=$(wc -l < "$WATCH" | tr -d ' ')
    mark
    sh_ "am start -n $HOOK -d file://$MOV/hevc-hdr10-4k.mkv --es loop ONE --ez log true" > /dev/null; LOOP_DIRTY=1
    if ! wait_for 'Prism *: media prepared' 30 "heat: opening hevc-hdr10-4k.mkv"; then
        row FAIL heat "open" "no media prepared" "-"; DONE=$((DONE + HEAT_MIN)); return
    fi
    since 'Prism *: media resume card at' > /dev/null && key 23
    local HM=$MARK
    t0=$(date +%s)
    printf 'time\ttemps\tfans\n' > "$O/heat.tsv"
    local lastt= lastchg=$t0
    while :; do
        now=$(date +%s); el=$((now - t0))
        [ $el -ge $((HEAT_MIN * 60)) ] && break
        min=$((el / 60)); DONE=$((DONE - ${HEAT_ADDED:-0} + min)); HEAT_ADDED=$min
        SUB=$(( (el % 60) * 100 / 60 ))
        tl=$(tail -n +$((HM + 1)) "$LOG" | grep -o 'AT+Temperature#[A-Za-z0-9:,]*' | tail -1)
        local nt; nt=$(tail -n +$((HM + 1)) "$LOG" | grep -c 'AT+Temperature#')
        if [ "$nt" != "$lastt" ]; then lastt=$nt; lastchg=$now; fi
        fans=$(sh_ "for i in 1 2 3 4 5; do settings get global fan\${i}_percent; done" | tr '\n' ' ')
        printf '%s\t%s\t%s\n' "$(date +%T)" "${tl#AT+Temperature#}" "$fans" >> "$O/heat.tsv"
        bar "heat: $((el / 60)):$(printf %02d $((el % 60))) / $HEAT_MIN:00  ${tl#AT+Temperature#}  fans $fans"
        # stop conditions
        stop=$(python3 - "${tl#AT+Temperature#}" <<'PY'
import re, sys
for k, v in re.findall(r"(Ntc\w+?):(-?\d+)", sys.argv[1]):
    lim = 68 if k == "NtcCw1" else 64
    if int(v) >= lim: print("%s at %s C (watch limit %d)" % (k, v, lim)); break
PY
)
        [ -z "$stop" ] && [ $((now - lastchg)) -gt 60 ] && stop="no AT+Temperature line for $((now - lastchg)) s"
        for racing in $fans; do [[ $racing =~ ^[0-9]+$ ]] && [ "$racing" -ge 90 ] && { stop="fan at $racing % (race)"; break; }; done
        [ -z "$stop" ] && tail -n +$((wf + 1)) "$WATCH" | grep -qE 'SHUTDOWN|STOP:' && stop="watch-fans: $(tail -n +$((wf + 1)) "$WATCH" | grep -E 'SHUTDOWN|STOP:' | head -1)"
        [ -z "$stop" ] && ! pgrep -f 'tools/watch-fans.py' > /dev/null && stop="watch-fans is no longer running"
        pid=$(sh_ "pidof $PKG:media")
        [ -z "$stop" ] && { [ -z "$pid" ] || ! player_top; } && stop="the player stopped (top=$(top))"
        [ -n "$stop" ] && break
        nap 10
    done
    [ -n "$stop" ] && livetv
    MARK=$HM
    drops=$(since '[Dd]ropp?(ed|ing) [0-9]* ?(video )?frames?|frames? dropped|late frame' | wc -l | tr -d ' ')
    local loops errs; loops=$(since 'media completed loop=ONE' | wc -l | tr -d ' '); errs=$(since 'media play error|FATAL EXCEPTION' | wc -l | tr -d ' ')
    python3 - "$O/heat.tsv" > "$O/heat-summary.txt" <<'PY'
import re, sys
mn, mx = {}, {}
for l in open(sys.argv[1]).read().splitlines()[1:]:
    for k, v in re.findall(r"(Ntc\w+?):(-?\d+)", l):
        v = int(v); mn[k] = min(mn.get(k, v), v); mx[k] = max(mx.get(k, v), v)
print(" ".join("%s %d..%d" % (k[3:], mn[k], mx[k]) for k in mn))
PY
    local fanset; fanset=$(cut -f3 "$O/heat.tsv" | tail -n +2 | sort -u | tr '\n' '|' | sed 's/|$//')
    if [ -z "$stop" ] && [ "$errs" = 0 ] && [ "$drops" -lt 60 ]; then
        row PASS heat "$HEAT_MIN min hevc-hdr10-4k.mkv on repeat" "temps min..max: $(cat "$O/heat-summary.txt"); fans: $fanset; $loops loops; $drops dropped-frame lines; no play error" "heat.tsv, heat-summary.txt, $WATCH"
    else
        row FAIL heat "$HEAT_MIN min hevc-hdr10-4k.mkv on repeat" "stopped at $((el / 60)) min: ${stop:-ran to the end}; temps min..max: $(cat "$O/heat-summary.txt"); fans: $fanset; $loops loops; $drops dropped-frame lines; $errs errors" "heat.tsv, heat-summary.txt, $WATCH"
    fi
    DONE=$((DONE - ${HEAT_ADDED:-0} + HEAT_MIN)); HEAT_ADDED=0
    player_top && leave_player
}

# ---------------------------------------------------------------------------------------------------- main
trap finish EXIT
trap 'exit 130' INT TERM
if [ "$(bash tools/device-lock.sh who | cut -d' ' -f1)" != media9 ]; then
    bash tools/device-lock.sh take media9 || exit 1
fi
TOOK_LOCK=1
$ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
start_logcat -T 1
nap 1
GLC0=$(sh_ "settings get global general_last_channel")
row INFO start "start state" "top=$(top) general_last_channel=$GLC0 $(temps_line)" "-"
echo "Prism Video check -> $O"
for s in $STEPS; do
    STEPNO=$((STEPNO + 1))
    case $s in
        files) step_files;; resume) step_resume;; entry) step_entry;; isolation) step_isolation;; chooser) step_chooser;; heat) step_heat;;
        *) row FAIL "$s" "unknown step" "-" "-";;
    esac
done
SUB=0; DONE=$UNITS; bar "done"
exit 0
