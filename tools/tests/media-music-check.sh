#!/bin/bash
# Prism Music device test (Prism media apps plan, Task 14): the gate for removing XMMusicPlayer.
#
# usage: tools/tests/media-music-check.sh [STEP ...]     STEP: files bad background isolation (default: all four)
#   env  FILES="a.mp3 b.wav"   only these kit files in the files step (default: the whole audio kit)
#
# Uses only the internal kit in /sdcard/Music (never a USB volume: the only stick on the projector is the user's own).
# Prism's music screen is opened with an explicit VIEW on .MusicPlayerActivity (file:// in /sdcard/Music, so the
# playlist is that folder); MusicService plays in :media under the media session "PrismMusic".
# "Audio heard" (the user is away): the session is PLAYING, its AudioFlinger track for the :media pid is active and its
# server frame counter moves forward between 2 reads 1.5 s apart. Confirming by ear is on the user's to-do list.
#   files       per kit file: open, decoder, audio heard, screencap; tags + 512 px cover (tags-cover.mp3), lyrics in
#               sync with the CP1252 song.lrc (song.wav), visualizer bars on MP3 and none on ac3.ac3, broken.mp3
#               skipped (error, toast window, the next song plays). The music is stopped between files.
#   bad         3 copies of broken.mp3 in /sdcard/Music/bad/ (made from the kit copy if missing): at most 3 errors and
#               toasts, then the music stops (no PrismMusic session) and no :media thread is busy (top -H).
#   background  Prism Home opened explicitly (am start .HomeActivity; never the Home key: on this /data install it
#               goes to VAVA's screen and writes general_last_channel=0): the now-playing card shows and the music
#               keeps playing. LiveTV in front pauses the music (audio focus). Key 85 from LiveTV: KNOWN-LIMIT (the
#               HDMI input takes it). Turn Off Screen: SKIPPED (the framework power receiver is not in the image yet).
#   isolation   Prism Settings, then Prism Home on top, music playing; `am crash` on the :media pid (no pid: FAIL):
#               the main process, Home and Settings stay, the card goes away.
#
# Results: $CHROMA_LOGS/media-check/music-DATE/ (table.txt, logcat.txt, shots/). The EXIT trap stops the music,
# returns to LiveTV (HDMI 1), reads general_last_channel (never writes it), masks the Mac's IP, releases the lock.
# Rows: PASS FAIL SKIPPED KNOWN-LIMIT INFO. Lock: tools/device-lock.sh, holder media14.
. "$(dirname "$0")/../config.sh"
cd "$CHROMA_REPO" || exit 2
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"

PKG=org.prism.projector
PLAYER=$PKG/.MusicPlayerActivity
HOME_=$PKG/.HomeActivity
SETTINGS=$PKG/.MainActivity
TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
MUS=/storage/emulated/0/Music
STEPS="${*:-files bad background isolation}"
KIT="tags-cover.mp3 song.flac song.ogg song.opus song.m4a song.wav ac3.ac3 broken.mp3"
: "${FILES:=$KIT}"
O=$CHROMA_LOGS/media-check/music-$(date +%Y%m%d-%H%M%S)
LOG=$O/logcat.txt
TAB=$O/table.txt
mkdir -p "$O/shots" || exit 2
: > "$TAB"
MARK=0 LC_PID= TOOK_LOCK= MASK=

# ---------------------------------------------------------------------------------------------------- progress bar
UNITS=0 DONE=0 STEPNO=0 STEPCOUNT=0
for s in $STEPS; do
    STEPCOUNT=$((STEPCOUNT + 1))
    case $s in files) UNITS=$((UNITS + 8));; bad) UNITS=$((UNITS + 2));; background) UNITS=$((UNITS + 2));;
        isolation) UNITS=$((UNITS + 1));; esac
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
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
unit_done() { DONE=$((DONE + 1)); SUB=0; }
nap() { perl -e "select(undef, undef, undef, $1)"; }

# ---------------------------------------------------------------------------------------------------- table rows
# row RESULT STEP CASE DETAIL EVIDENCE   (RESULT: PASS FAIL SKIPPED KNOWN-LIMIT INFO); IP addresses are masked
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
safe() { LC_ALL=C sed 's/[^A-Za-z0-9.-]/_/g' <<< "$1"; }
livetv() { sh_ "am start -n $TV" > /dev/null; }
temps_line() { grep -o 'AT+Temperature#[A-Za-z0-9:,]*' "$LOG" | tail -1; }
mpid() { sh_ "pidof $PKG:media"; }

# shot NAME [nocam]: adb screencap into shots/NAME.png; prints "ok STATS" or "blank STATS"; the camera photo
# (shots/NAME.jpg) only when the screencap is blank
shot() {
    local p=$O/shots/$1.png r
    sh_ "screencap -p /sdcard/media14.png" > /dev/null
    $A pull /sdcard/media14.png "$p" > /dev/null 2>&1
    sh_ "rm -f /sdcard/media14.png"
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

# session: the PrismMusic session; sets SS_STATE (3 playing, 2 paused, "" none), SS_DESC (metadata description)
session() {
    local d
    d=$(sh_ "dumpsys media_session" | awk '/PrismMusic/ { on = 1 } on && /^ *$/ { exit } on')
    SS_STATE=$(sed -n 's/.*PlaybackState {state=\([0-9]*\),.*/\1/p' <<< "$d" | head -1)
    SS_DESC=$(sed -n 's/.*metadata: size=[0-9]*, description=//p' <<< "$d" | head -1)
}

# af_frames PID: the server frame counter (decimal) and sample rate of the ACTIVE AudioFlinger track of PID; "" if none
af_frames() {
    sh_ "dumpsys media.audio_flinger" | python3 -c '
import sys
pid = sys.argv[1]
for line in sys.stdin:
    t = line.split()
    for s in (0, 1):    # a track line may start with a type letter
        if len(t) > s + 18 and t[s + 1] in ("yes", "no") and t[s + 2] == pid and t[s + 1] == "yes":
            try:
                print(int(t[s + 17], 16), t[s + 9]); sys.exit(0)
            except ValueError:
                pass
' "$1"
}

# heard LABEL: the "audio heard" proof; sets HEARD_OK (1/"") and HEARD (detail)
heard() {
    local p f1 f2 r1 r2
    HEARD_OK= p=$(mpid)
    session
    read -r f1 r1 <<< "$(af_frames "$p")"
    nap 1.5
    read -r f2 r2 <<< "$(af_frames "$p")"
    HEARD="session state=${SS_STATE:-none}; :media pid=${p:-none}; AudioFlinger active track frames ${f1:-none} -> ${f2:-none} in 1.5 s at ${r1:-?} Hz"
    if [ "$SS_STATE" = 3 ] && [ -n "$f1" ] && [ -n "$f2" ] && [ "$f2" -gt "$f1" ]; then HEARD_OK=1; fi
}

# toast_watch SECONDS: polls the window list; prints how many separate Toast windows appeared
toast_watch() {
    local i n=0 was= now end=$(($1 * 2))
    for ((i = 0; i < end; i++)); do
        now=$(sh_ "dumpsys window windows" | grep -c 'Window{[^}]* Toast}')
        if [ "${now:-0}" -gt 0 ]; then [ -z "$was" ] && { n=$((n + 1)); [ $n = 1 ] && shot toast nocam > "$O/shots/toast.txt"; }; was=1; else was=; fi
        nap 0.5
    done
    echo $n
}

music_stop() {   # stops Prism's music (media session stop) and waits until the session is gone
    local i
    sh_ "cmd media_session dispatch stop" > /dev/null
    for ((i = 0; i < 20; i++)); do session; [ -z "$SS_STATE" ] && return 0; nap 0.5; done
    return 1
}

open_music() {   # open_music PATH: explicit VIEW on Prism's music screen
    sh_ "am start -a android.intent.action.VIEW -n $PLAYER -d 'file://$1' -t 'audio/*'" > /dev/null
}

# mask_ip DIR: replaces the Mac's LAN address with x.x.x.x in every text file of DIR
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
    local rc=$? glc t left
    trap '' INT TERM
    set +e
    music_stop; left=${SS_STATE:-none}
    livetv; nap 3
    t=$(top); glc=$(sh_ "settings get global general_last_channel")
    stop_logcat
    printf '\n'
    row INFO end "end state" "top=$t general_last_channel=$glc (read only); PrismMusic session after stop: $left; $(temps_line)" "-"
    echo "end: top=$t general_last_channel=$glc"
    [ "$glc" != 7 ] && echo "general_last_channel is $glc, not 7: restore with InputsHook pick 7"
    [ -n "$TOOK_LOCK" ] && bash tools/device-lock.sh release media14 > /dev/null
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
trap finish EXIT
trap 'exit 130' INT TERM

# ---------------------------------------------------------------------------------------------------- step: files
# lyric_sync: every "media music lyric line=N at=MS" against song.lrc (line N's time T): T-600 <= at <= T+900
LRC_TIMES="1000 10000 20000 30500 40000 50000 55000"
lyric_sync() {
    since 'media music lyric line=' | sed -n 's/.*lyric line=\([0-9]*\) at=\([0-9]*\) text=\(.*\)/\1 \2 \3/p' | python3 -c '
import sys
times = [int(x) for x in sys.argv[1].split()]
ok = bad = 0; seen = []
for l in sys.stdin:
    n, at, text = l.rstrip("\n").split(" ", 2); n = int(n); at = int(at)
    if n >= len(times): bad += 1; continue
    d = at - times[n]
    if -600 <= d <= 900: ok += 1
    else: bad += 1
    seen.append("%d@%d(%+d) %s" % (n, at, d, text))
print("%d %d %s" % (ok, bad, " | ".join(seen[:4])))
' "$LRC_TIMES"
}

file_test() {   # file_test NAME
    local f=$1 sf p r dec tags art vis bars pic toasts next lines ok bad rest
    BLABEL="files: $f"; sf=$(safe "${f%.*}")
    music_stop
    mark
    open_music "$MUS/$f"
    if [ "$f" = broken.mp3 ]; then
        toasts=$(toast_watch 6)
        wait_for 'media music prepared dur=' 15 "$BLABEL: next song" > /dev/null
        next=$(since 'media music open [0-9]+/' | tail -1 | sed 's/.*media music //')
        r=$(since 'media music error ' | head -1 | sed 's/.*media music //')
        if [ -n "$r" ] && since 'media music prepared dur=' > /dev/null && [ "$toasts" -ge 1 ]; then
            heard "$BLABEL"
            row PASS files "$f skipped with the toast" "$r; Toast windows: $toasts; then $next and $(since 'media music prepared' | tail -1 | sed 's/.*media music //'); $HEARD" "$(lineno 'media music error'), shots/toast.png"
        else
            row FAIL files "$f skipped with the toast" "error: ${r:-none}; Toast windows: $toasts; next: ${next:-none}; prepared after: $(since 'media music prepared' | tail -1 | sed 's/.*media music //')" "logcat.txt"
        fi
        return
    fi
    if ! wait_for 'media music (prepared dur=|error )' 20 "$BLABEL: opening"; then
        row FAIL files "$f open" "no 'media music prepared' and no error in 20 s; top=$(top)" "logcat.txt"; return
    fi
    if since 'media music error ' > /dev/null && ! since 'media music prepared dur=' > /dev/null; then
        row FAIL files "$f open" "$(since 'media music error ' | head -1 | sed 's/.*media music //')" "$(lineno 'media music error')"; return
    fi
    nap 2
    dec=$(since 'media music decoder audio=' | tail -1 | sed 's/.*media music decoder //')
    heard "$BLABEL"
    pic=$(shot "$sf")
    if [ -n "$HEARD_OK" ]; then
        row PASS files "$f audio heard" "$(since 'media music prepared dur=' | head -1 | sed 's/.*media music //'); decoder $dec; $HEARD; screencap $pic" "$(lineno 'media music prepared'), shots/$sf.png"
    else row FAIL files "$f audio heard" "decoder ${dec:-?}; $HEARD; screencap $pic" "$(lineno 'media music prepared'), shots/$sf.png"; fi
    # visualizer: bars on MP3, none on ac3
    wait_for 'media music screen format ' 5 "$BLABEL: format" > /dev/null
    bars=$(since 'media music screen format ' | tail -1 | sed -n 's/.*bars=\([a-z]*\).*/\1/p')
    vis=$(since 'media music visualizer (on|off)' | tail -1 | sed 's/.*media music //')
    case $f in
        *.mp3)
            if [ "$bars" = true ] && [[ $vis == "visualizer on"* ]]; then row PASS files "$f visualizer bars" "bars=$bars; $vis" "$(lineno 'visualizer on'), shots/$sf.png"
            else row FAIL files "$f visualizer bars" "bars=${bars:-?}; ${vis:-no visualizer line}" "logcat.txt, shots/$sf.png"; fi;;
        ac3.ac3)
            if [ "$bars" = false ] && [[ $vis != "visualizer on"* ]]; then row PASS files "$f no visualizer bars" "$(since 'media music screen format ' | tail -1 | sed 's/.*media music screen //')" "$(lineno 'screen format'), shots/$sf.png"
            else row FAIL files "$f no visualizer bars" "bars=${bars:-?}; ${vis:-}" "logcat.txt, shots/$sf.png"; fi;;
        *) row INFO files "$f visualizer" "bars=${bars:-?}; ${vis:-no visualizer line}" "-";;
    esac
    # tags and cover
    if [ "$f" = tags-cover.mp3 ]; then
        wait_for 'media music tags art=' 5 "$BLABEL: tags" > /dev/null
        art=$(since 'media music tags art=' | tail -1 | sed 's/.*media music tags //')
        session
        if [[ $SS_DESC == "Tagged Title Été, Test Artiste, Test Album"* ]] && [[ $art == art=512x512* ]] && [ "${pic%% *}" = ok ]; then
            row PASS files "$f tags and cover" "session metadata: $SS_DESC; $art; screencap $pic" "$(lineno 'media music tags art'), shots/$sf.png"
        else row FAIL files "$f tags and cover" "metadata: ${SS_DESC:-none}; ${art:-no tags line}; screencap $pic" "shots/$sf.png"; fi
    fi
    # lyrics: song.wav with the CP1252 song.lrc, 3 lines (up to 20 s)
    if [ "$f" = song.wav ]; then
        local i
        for ((i = 0; i < 100; i++)); do
            since 'media music lyric line=2 ' > /dev/null && break
            SUB=$((i * 90 / 100)); bar "$BLABEL: lyrics (to 20 s)"; nap 0.25
        done
        pic=$(shot "$sf-lyrics")
        read -r ok bad rest <<< "$(lyric_sync)"
        if [ "${ok:-0}" -ge 3 ] && [ "${bad:-1}" = 0 ] && [[ $rest == *"café crème"* ]] && [[ $rest == *"œuvre, naïve, façade"* ]]; then
            row PASS files "$f lyrics in sync (CP1252 .lrc)" "$(since 'media music screen lyrics=' | tail -1 | sed 's/.*media music screen //'); $ok lines in sync, 0 off: $rest; screencap $pic" "$(lineno 'media music lyric line='), shots/$sf-lyrics.png"
        else row FAIL files "$f lyrics in sync (CP1252 .lrc)" "in sync ${ok:-0}, off ${bad:-?}: ${rest:-no lyric lines}; screencap $pic" "logcat.txt, shots/$sf-lyrics.png"; fi
    fi
}
step_files() {
    local f nf=0
    for f in $KIT; do
        case " $FILES " in *" $f "*) ;; *) continue;; esac
        file_test "$f"; nf=$((nf + 1)); unit_done
    done
    while [ $nf -lt 8 ]; do unit_done; nf=$((nf + 1)); done
    music_stop
    row SKIPPED files "USB volume" "no test stick: the only stick (1BEF-15F6) is the user's own, never read" "-"
}

# ---------------------------------------------------------------------------------------------------- step: bad folder
step_bad() {
    local n i errs toasts stopped p busy cpu
    BLABEL="bad folder"
    music_stop
    sh_ "mkdir -p $MUS/bad; for n in a b c; do [ -f $MUS/bad/\$n.mp3 ] || cp $MUS/broken.mp3 $MUS/bad/\$n.mp3; done"
    n=$(sh_ "ls $MUS/bad" | grep -c '\.mp3$')
    nap 2
    mark
    open_music "$MUS/bad/a.mp3"
    toasts=$(toast_watch 8)
    wait_for 'media music stop' 15 "$BLABEL: stop" > /dev/null
    unit_done
    errs=$(since 'media music error ' | wc -l | tr -d ' ')
    session; stopped=${SS_STATE:-none}
    nap 3
    p=$(mpid)
    sh_ "top -b -H -n 1 -d 2" > "$O/bad-top.txt"
    busy=$(awk -v pkg="$PKG:media" '$NF == pkg && $9 + 0 >= 5 { print $1 "/" $12 "=" $9 "%" }' "$O/bad-top.txt" | tr '\n' ' ')
    cpu=$(awk -v pkg="$PKG:media" '$NF == pkg { s += $9 } END { printf "%.1f", s }' "$O/bad-top.txt")
    if [ "$n" -ge 3 ] && [ "$errs" -ge 1 ] && [ "$errs" -le "$n" ] && [ "$toasts" -le 3 ] && since 'media music stop' > /dev/null \
        && [ "$stopped" = none ] && [ -z "$busy" ]; then
        row PASS bad "folder of $n broken copies" "$(since 'media music list items=' | tail -1 | sed 's/.*media music //'); $errs errors ($(since 'media music error ' | sed 's/.*media music error //' | tr '\n' ';' | cut -c1-120)); Toast windows: $toasts; then 'media music stop', no PrismMusic session; top -H after: :media pid ${p:-gone}, its threads ${cpu}% CPU in all, none >= 5%" "$(lineno 'media music stop'), bad-top.txt, shots/toast.png"
    else
        row FAIL bad "folder of $n broken copies" "errors $errs; Toast windows $toasts; stop line: $(since 'media music stop' > /dev/null && echo yes || echo no); session after: $stopped; busy :media threads: ${busy:-none} (${cpu}%)" "logcat.txt, bad-top.txt"
    fi
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: background
step_background() {
    local t pic
    BLABEL=background
    music_stop
    mark
    open_music "$MUS/song.flac"
    wait_for 'media music prepared dur=' 15 "$BLABEL: song.flac" > /dev/null
    nap 2
    sh_ "am start -n $HOME_" > /dev/null
    wait_for 'home music card shown' 8 "$BLABEL: Prism Home card" > /dev/null; nap 2
    t=$(top); pic=$(shot background-home)
    heard "$BLABEL"
    if [ "$t" = "$HOME_" ] && since 'home music card shown' > /dev/null && [ -n "$HEARD_OK" ]; then
        row PASS background "Prism Home: card shows, music continues" "top=$t; 'home music card shown'; $HEARD; screencap $pic" "$(lineno 'home music card shown'), shots/background-home.png"
    else row FAIL background "Prism Home: card shows, music continues" "top=$t; card line: $(since 'home music card (shown|hidden)' | tail -1 | sed 's/.*home //'); $HEARD; screencap $pic" "logcat.txt, shots/background-home.png"; fi
    unit_done
    mark
    livetv
    wait_for 'media music focus ' 8 "$BLABEL: LiveTV in front" > /dev/null; nap 1
    session
    if [ "$SS_STATE" = 2 ]; then
        row PASS background "LiveTV in front pauses the music (audio focus)" "$(since 'media music focus ' | head -1 | sed 's/.*media music //'); session state=2 (paused); top=$(top)" "$(lineno 'media music focus')"
    else row FAIL background "LiveTV in front pauses the music" "focus line: $(since 'media music focus ' | head -1 | sed 's/.*media music //'); session state=${SS_STATE:-none}" "logcat.txt"; fi
    row KNOWN-LIMIT background "key 85 (play/pause) from LiveTV" "not sent: LiveTV's HDMI TV input takes key 85 (Task 11); LiveTV in front already pauses the music through audio focus (row above)" "-"
    row SKIPPED background "Turn Off Screen keeps the music, a key wakes the screen" "the framework power receiver is not in the device's system image yet; confirm by ear later" "-"
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: isolation
step_isolation() {
    local main0 main1 p h0 h1 t acts acts0 out sess
    BLABEL=isolation
    music_stop
    # music first, then Settings: MusicPlayerActivity is singleTask in Prism's default task, so opening it after
    # Settings would clear Settings from that task (a finding of the first run, not the crash)
    mark
    open_music "$MUS/song.flac"
    wait_for 'media music prepared dur=' 15 "$BLABEL: song.flac" > /dev/null; nap 1
    sh_ "am start -n $SETTINGS" > /dev/null; nap 3
    sh_ "am start -n $HOME_" > /dev/null
    wait_for 'home music card shown' 8 "$BLABEL: card" > /dev/null; nap 2
    main0=$(sh_ "pidof $PKG"); p=$(mpid)
    h0=$(sh_ "pidof com.smc.android.projectorsettings com.appo.launcher6")
    acts0=$(sh_ "dumpsys activity activities" | grep -c "$SETTINGS")
    if [ -z "$p" ]; then
        row FAIL isolation ":media crashed while music plays" "no :media pid while the music plays (top=$(top))" "logcat.txt"
        unit_done; return
    fi
    mark
    out=$(sh_ "am crash $p 2>&1")
    wait_for 'home music card hidden' 8 "$BLABEL: card goes away" > /dev/null; nap 2
    main1=$(sh_ "pidof $PKG"); h1=$(sh_ "pidof com.smc.android.projectorsettings com.appo.launcher6")
    t=$(top); acts=$(sh_ "dumpsys activity activities" | grep -c "$SETTINGS")
    session; sess=${SS_STATE:-none}
    shot isolation-after nocam > /dev/null
    local gone=yes; [ -n "$(mpid | grep -w "$p")" ] && gone=no
    if [ "$gone" = yes ] && [ -n "$main0" ] && [ "$main0" = "$main1" ] && [ "$h0" = "$h1" ] && [ "$t" = "$HOME_" ] \
        && [ "$acts" -gt 0 ] && since 'home music card hidden' > /dev/null && [ "$sess" = none ]; then
        row PASS isolation ":media crashed while music plays" "am crash $p: ${out:-done}; main pid $main0 unchanged; top $t (Prism Home); Settings records before/after: $acts0/$acts; VAVA Home pids '$h0' unchanged; 'home music card hidden'; PrismMusic session: none; new :media pid: '$(mpid)'" "$(lineno 'home music card hidden'), shots/isolation-after.png"
    else
        row FAIL isolation ":media crashed while music plays" "am crash $p: ${out:-done}; :media gone=$gone; main $main0 -> $main1; top $t; Settings records before/after $acts0/$acts; VAVA Home '$h0' -> '$h1'; card hidden line: $(since 'home music card hidden' > /dev/null && echo yes || echo no); session: $sess" "logcat.txt, shots/isolation-after.png"
    fi
    since "FATAL EXCEPTION|AndroidRuntime|$PKG" | head -40 > "$O/isolation-log.txt"
    unit_done
}

# ---------------------------------------------------------------------------------------------------- main
if [ "$(bash tools/device-lock.sh who | cut -d' ' -f1)" != media14 ]; then
    bash tools/device-lock.sh take media14 || exit 1
fi
TOOK_LOCK=1
$ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
start_logcat -T 1
nap 2
GLC0=$(sh_ "settings get global general_last_channel")
row INFO start "start state" "top=$(top) general_last_channel=$GLC0 $(temps_line); POST_NOTIFICATIONS $(sh_ "dumpsys package $PKG" | grep -m1 'POST_NOTIFICATIONS: granted' | sed 's/.*granted=\([a-z]*\).*/\1/')" "-"
echo "Prism Music check -> $O"
for s in $STEPS; do
    STEPNO=$((STEPNO + 1))
    case $s in
        files) step_files;; bad) step_bad;; background) step_background;; isolation) step_isolation;;
        *) row FAIL "$s" "unknown step" "-" "-";;
    esac
done
SUB=0; DONE=$UNITS; bar "done"
exit 0
