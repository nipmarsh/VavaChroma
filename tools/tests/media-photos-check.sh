#!/bin/bash
# Prism Photos device test (Prism media apps plan, Task 17): the gate for removing XMGallery.
#
# usage: tools/tests/media-photos-check.sh [STEP ...]   STEP: images slideshow info security delete defaults
#                                                      (default: the first five)
#
# Uses only the internal kit in /sdcard/Pictures (never a USB volume: the only stick on the projector is the user's own).
# The viewer is opened with an explicit VIEW on .PhotoViewerActivity (file:// in /sdcard/Pictures, so the album is the
# folder) and driven with keys; the Menu rows are 0 Slideshow, 1 Interval, 2 Effect, 3 Repeat, 4 Rotate, 5 Zoom,
# 6 Photo info, 7 Delete (only for a deletable photo on /storage).
#   images     each kit image is decoded and shown (screencap, not a protected layer); exif-rot90.jpg upright
#              (portrait header and a portrait picture on screen); anim.gif animates (2 screencaps about 300 ms apart
#              differ inside the photo); big-6000x4000.jpg: under 2 s from the activity start to `media photo decoded`,
#              no OutOfMemory / FATAL.
#   slideshow  album2: every effect (None, Dissolve, Wipe, Box, Random) at a 3 s interval, the logged effect of each
#              step; Rotate (view only); Zoom 2x and 4x; pan to the 4x corner with no black edge (photo.heic, 4:3).
#              The photo prefs it changes (interval, effect) are put back to the values found at the start.
#   info       Photo info on exif-rot90.jpg shows the EXIF camera model (the kit file has "Camera Model X1").
#   security   a file:///data/user/0/org.prism.projector/... view shows no Delete row and the file survives.
#   defaults   (not in the default list) sets the photo prefs to Prism's defaults through the menu: Interval 5 s,
#              Effect Dissolve, Repeat on, and confirms them in the `slideshow start` line.
#   delete     Delete on album2/photo5.jpg: the MediaStore count of album2 drops by 1, then the kit copy is pushed back.
#              Until Task 19 (full storage access) Prism may not delete files it does not own: a refusal with the
#              photo kept and the "Failed to delete" toast is KNOWN-LIMIT.
#
# Results: $CHROMA_LOGS/media-check/photos-DATE/ (table.txt, logcat.txt, shots/). The EXIT trap puts the photo prefs
# back if they are still changed, returns to LiveTV (HDMI 1), reads general_last_channel (never writes it), masks the
# Mac's IP and releases the lock. Rows: PASS FAIL SKIPPED KNOWN-LIMIT INFO. Lock: tools/device-lock.sh, holder media17.
. "$(dirname "$0")/../config.sh"
cd "$CHROMA_REPO" || exit 2
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"

PKG=org.prism.projector
VIEWER=$PKG/.PhotoViewerActivity
TV=com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity
PIC=/storage/emulated/0/Pictures
KITDIR=$CHROMA_DATA/test-media
STEPS="${*:-images slideshow info security delete}"
IMAGES="plain.png photo.webp photo.heic exif-rot90.jpg anim.gif big-6000x4000.jpg album2/photo1.jpg"
O=$CHROMA_LOGS/media-check/photos-$(date +%Y%m%d-%H%M%S)
LOG=$O/logcat.txt
TAB=$O/table.txt
mkdir -p "$O/shots" || exit 2
: > "$TAB"
MARK=0 LC_PID= TOOK_LOCK= MASK= PREFS0= PREFS_DIRTY= DELETE_PENDING=

# ---------------------------------------------------------------------------------------------------- progress bar
UNITS=0 DONE=0 STEPNO=0 STEPCOUNT=0
for s in $STEPS; do
    STEPCOUNT=$((STEPCOUNT + 1))
    case $s in images) UNITS=$((UNITS + 7));; slideshow) UNITS=$((UNITS + 7));; info|security|delete|defaults) UNITS=$((UNITS + 1));; esac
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
row() {   # row RESULT STEP CASE DETAIL EVIDENCE; IP addresses are masked
    local d=$4 e=$5
    [ -n "$MASK" ] && { d=${d//$MASK/<mac>}; e=${e//$MASK/<mac>}; }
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
ms_of() { awk '{ split($2, t, /[:.]/); print ((t[1] * 60 + t[2]) * 60 + t[3]) * 1000 + t[4] }'; }
safe() { LC_ALL=C sed 's/[^A-Za-z0-9.-]/_/g' <<< "$1"; }
livetv() { sh_ "am start -n $TV" > /dev/null; }
temps_line() { grep -o 'AT+Temperature#[A-Za-z0-9:,]*' "$LOG" | tail -1; }
viewer_top() { [ "$(top)" = "$VIEWER" ]; }
leave_viewer() { local i; for ((i = 0; i < 4; i++)); do viewer_top || return 0; key 4; nap 0.5; done; }
open_photo() {   # open_photo PATH: explicit VIEW on Prism's viewer (a fresh start: the viewer is left first)
    leave_viewer
    sh_ "am start -a android.intent.action.VIEW -n $VIEWER -d 'file://$1' -t 'image/*'" > /dev/null
}
menu_row() {   # menu_row N: Menu, then Down N times (the menu opens on row 0)
    key 82; nap 0.6
    local i; for ((i = 0; i < $1; i++)); do key 20; done
}

# img MODE FILE... : picture checks on pulled screencaps (python, BMP through sips)
#   edges F          -> black fraction of the 10 px strips "top bottom left right"
#   bbox F           -> "W H" of the non-black content
#   diff F1 F2 X0 Y0 X1 Y1 -> fraction of sampled pixels that differ inside the box
#   orient REF SHOT  -> "best=DEG d0= d90= d180= d270=": which clockwise turn of REF's content (its non-black box) best
#                       matches SHOT's content, by the mean colour distance of a 7x7 grid of 5x5 patches
img() {
    python3 - "$@" <<'PY'
import struct, subprocess, sys, tempfile, os
def load(p):
    b = tempfile.mktemp(suffix=".bmp")
    subprocess.run(["sips", "-s", "format", "bmp", p, "--out", b], capture_output=True, check=True)
    d = open(b, "rb").read(); os.unlink(b)
    off = struct.unpack_from("<I", d, 10)[0]; w, h = struct.unpack_from("<ii", d, 18); bpp = struct.unpack_from("<H", d, 28)[0]
    flip = h > 0; h = abs(h); px = bpp // 8; stride = (w * px + 3) & ~3
    def at(x, y):
        yy = h - 1 - y if flip else y
        o = off + yy * stride + x * px
        return d[o + 2], d[o + 1], d[o]
    return w, h, at
mode = sys.argv[1]
try:
    if mode == "edges":
        w, h, at = load(sys.argv[2]); out = []
        for name, xs, ys in (("top", range(0, w, 8), range(0, 10, 3)), ("bottom", range(0, w, 8), range(h - 10, h, 3)),
                             ("left", range(0, 10, 3), range(0, h, 8)), ("right", range(w - 10, w, 3), range(0, h, 8))):
            n = blk = 0
            for y in ys:
                for x in xs:
                    n += 1; blk += max(at(x, y)) < 12
            out.append("%.2f" % (blk / n))
        print(" ".join(out))
    elif mode == "bbox":
        w, h, at = load(sys.argv[2]); x0, y0, x1, y1 = w, h, -1, -1
        for y in range(0, h, 6):
            for x in range(0, w, 6):
                if max(at(x, y)) > 24:
                    x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        print("%d %d" % (max(0, x1 - x0), max(0, y1 - y0)))
    elif mode == "orient":
        def content(p):
            w, h, at = load(p); x0, y0, x1, y1 = w, h, -1, -1
            for y in range(0, h, 4):
                for x in range(0, w, 4):
                    if max(at(x, y)) > 24:
                        x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
            def patch(u, v):    # mean colour around the point (u, v) of the content box, u and v in 0..1
                cx = int(x0 + u * (x1 - x0)); cy = int(y0 + v * (y1 - y0)); s = [0, 0, 0]; n = 0
                for yy in range(max(0, cy - 2), min(h, cy + 3)):
                    for xx in range(max(0, cx - 2), min(w, cx + 3)):
                        c = at(xx, yy); n += 1
                        for i in range(3): s[i] += c[i]
                return [v_ / max(1, n) for v_ in s]
            return patch
        ref, shot = content(sys.argv[2]), content(sys.argv[3])
        maps = {0: lambda u, v: (u, v), 90: lambda u, v: (v, 1 - u), 180: lambda u, v: (1 - u, 1 - v), 270: lambda u, v: (1 - v, u)}
        grid = [0.08 + i * 0.14 for i in range(7)]
        sp = {(u, v): shot(u, v) for u in grid for v in grid}
        dist = {}
        for deg, m in maps.items():
            t = 0
            for (u, v), c in sp.items():
                r = ref(*m(u, v)); t += sum(abs(c[i] - r[i]) for i in range(3)) / 3
            dist[deg] = t / len(sp)
        best = min(dist, key=dist.get)
        print("best=%d " % best + " ".join("d%d=%.1f" % (k, dist[k]) for k in sorted(dist)))
    elif mode == "diff":
        w, h, a = load(sys.argv[2]); _, _, b = load(sys.argv[3]); X0, Y0, X1, Y1 = map(int, sys.argv[4:8])
        n = dif = 0
        for y in range(Y0, Y1, 4):
            for x in range(X0, X1, 4):
                n += 1; pa, pb = a(x, y), b(x, y)
                dif += max(abs(pa[i] - pb[i]) for i in range(3)) > 24
        print("%.3f" % (dif / max(1, n)))
except Exception as e:
    print("error %r" % (e,))
PY
}

# shot NAME [nocam]: adb screencap into shots/NAME.png; prints "ok STATS" or "blank STATS"; the camera photo
# (shots/NAME.jpg) only when the screencap is blank
shot() {
    local p=$O/shots/$1.png r
    sh_ "screencap -p /sdcard/media17.png" > /dev/null
    $A pull /sdcard/media17.png "$p" > /dev/null 2>&1
    sh_ "rm -f /sdcard/media17.png"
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

# ---------------------------------------------------------------------------------------------------- photo prefs
EFFECTS="NONE DISSOLVE WIPE BOX RANDOM"
idx_of() { local i=0 v; for v in $2; do [ "$v" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo -1; }
# read_prefs: starts a slideshow on the open photo and reads "interval= effect= repeat=" from its start line
read_prefs() {
    local m=$MARK l
    mark
    menu_row 0; key 23
    wait_for 'media photo slideshow start ' 5 "reading the photo prefs" > /dev/null
    l=$(since 'media photo slideshow start ' | tail -1)
    key 4; nap 0.5     # stop the slideshow
    MARK=$m
    sed -n 's/.*slideshow start interval=\([0-9]*\) effect=\([A-Z]*\) repeat=\([a-z]*\).*/\1 \2 \3/p' <<< "$l"
}
# set_radio ROW INDEX: Menu row ROW opens a radio list; Up 5 times (top), Down INDEX times, OK, then close the menu
set_radio() {
    menu_row "$1"; key 23; nap 0.4
    key 19 19 19 19 19
    local i; for ((i = 0; i < $2; i++)); do key 20; done
    key 23; nap 0.3; key 4; nap 0.3; key 82; nap 0.4
}
set_interval() { local k; k=$(idx_of "$1" "3 5 10"); [ "$k" -ge 0 ] && set_radio 1 "$k"; }
set_effect() { local k; k=$(idx_of "$1" "$EFFECTS"); [ "$k" -ge 0 ] && set_radio 2 "$k"; }
restore_prefs() {   # puts interval and effect back to PREFS0 ("I E R"); repeat is never changed; sets PR_NOW
    local i e r
    read -r i e r <<< "$PREFS0"
    [ -n "$i" ] || return 1
    viewer_top || { open_photo "$PIC/album2/photo1.jpg"; nap 3; }
    set_interval "$i"; set_effect "$e"
    PR_NOW=$(read_prefs)
    [ "$PR_NOW" = "$PREFS0" ] && PREFS_DIRTY=
    return 0
}

finish() {
    local rc=$? glc t pr=
    trap '' INT TERM
    set +e
    if [ -n "$PREFS_DIRTY" ]; then restore_prefs; pr=${PR_NOW:-unreadable}; fi
    if [ -n "$DELETE_PENDING" ] && { [ -z "$(sh_ "ls $PIC/album2/photo5.jpg 2>/dev/null")" ] || [ "$(count_album2)" != "$DELETE_PENDING" ]; }; then
        if restore_photo5 "$DELETE_PENDING"; then row INFO end "kit photo5.jpg restored by the trap" "$RESTORE" "-"
        else row FAIL end "kit photo5.jpg restored by the trap" "$RESTORE" "-"; fi
    fi
    leave_viewer
    livetv; nap 3
    t=$(top); glc=$(sh_ "settings get global general_last_channel")
    stop_logcat
    printf '\n'
    [ -n "$pr" ] && row INFO end "photo prefs restored by the trap" "now: $pr; at the start: $PREFS0" "-"
    [ -n "$PREFS_DIRTY" ] && row FAIL end "photo prefs restored" "still changed: start $PREFS0" "-"
    row INFO end "end state" "top=$t general_last_channel=$glc (read only); $(temps_line)" "-"
    echo "end: top=$t general_last_channel=$glc"
    [ "$glc" != 7 ] && echo "general_last_channel is $glc, not 7: restore with InputsHook pick 7"
    [ -n "$TOOK_LOCK" ] && bash tools/device-lock.sh release media17 > /dev/null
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

# ---------------------------------------------------------------------------------------------------- step: images
image_test() {   # image_test KIT-PATH (relative to Pictures)
    local f=$1 n sf dec pic t0 t1 hw w h a b d bb
    n=${f##*/}; sf=$(safe "${n%.*}")
    BLABEL="images: $f"
    mark
    open_photo "$PIC/$f"
    if ! wait_for "media photo (decoded|decode) $n" 15 "$BLABEL: decoding"; then
        row FAIL images "$f shown" "no decode line in 15 s; top=$(top)" "logcat.txt"; return
    fi
    dec=$(since "media photo (decoded|decode) $n" | tail -1 | sed 's/.*media photo //')
    if since "media photo decode $n:" > /dev/null; then row FAIL images "$f shown" "$dec" "$(lineno "media photo decode $n")"; return; fi
    nap 2.6     # the Menu hint is gone after 2 s
    pic=$(shot "img-$sf")
    if [ "${pic%% *}" = ok ]; then row PASS images "$f shown" "$dec; screencap $pic" "$(lineno "media photo decoded $n"), shots/img-$sf.png"
    else row FAIL images "$f shown" "$dec; screencap $pic" "shots/img-$sf.png"; fi
    case $n in
        exif-rot90.jpg)
            hw=$(sed -n 's/.*header=\([0-9]*x[0-9]*\).*/\1/p' <<< "$dec"); w=${hw%x*} h=${hw#*x}
            read -r a b <<< "$(img bbox "$O/shots/img-$sf.png")"
            # the reference: the kit file as sips draws it (sips applies the EXIF orientation, so it is upright)
            sips -s format png "$KITDIR/$f" --out "$O/shots/ref-$sf.png" > /dev/null 2>&1
            d=$(img orient "$O/shots/ref-$sf.png" "$O/shots/img-$sf.png")
            if [ "${h:-0}" -gt "${w:-0}" ] && [ "${b:-0}" -gt "${a:-0}" ] && [[ $d == best=0\ * ]] && [ "${pic%% *}" = ok ]; then
                row PASS images "$n upright" "header ${hw} (portrait after EXIF Orientation 6); picture on screen ${a}x${b} (portrait); matches the upright kit picture with no turn: $d" "shots/img-$sf.png, shots/ref-$sf.png"
            else row FAIL images "$n upright" "header ${hw:-?}; picture on screen ${a:-?}x${b:-?}; orientation against the upright kit picture: $d; screencap $pic" "shots/img-$sf.png"; fi;;
        anim.gif)
            # 2 screencaps on the device about 300 ms apart, compared inside the photo (the centred 2x 640x360 box)
            sh_ "screencap -p /sdcard/media17a.png; sleep 0.3; screencap -p /sdcard/media17b.png" > /dev/null
            $A pull /sdcard/media17a.png "$O/shots/gif-a.png" > /dev/null 2>&1; $A pull /sdcard/media17b.png "$O/shots/gif-b.png" > /dev/null 2>&1
            sh_ "rm -f /sdcard/media17a.png /sdcard/media17b.png"
            d=$(img diff "$O/shots/gif-a.png" "$O/shots/gif-b.png" 640 360 1280 720)
            if [[ $dec == *animated* ]] && [[ $d =~ ^[0-9.]+$ ]] && awk -v d="$d" 'BEGIN { exit !(d > 0.002) }'; then
                row PASS images "$n animates" "decoded as animated; 2 screencaps ~300 ms apart differ in ${d} of the photo's sampled pixels" "shots/gif-a.png, shots/gif-b.png"
            else row FAIL images "$n animates" "$dec; difference inside the photo: $d" "shots/gif-a.png, shots/gif-b.png"; fi;;
        big-6000x4000.jpg)
            t0=$(since "START u0 .*PhotoViewerActivity" | tail -1 | ms_of)
            t1=$(since "media photo decoded $n" | tail -1 | ms_of)
            bb=$(since 'OutOfMemory|FATAL EXCEPTION' | head -2 | cut -c1-120)
            if [ -n "$t0" ] && [ -n "$t1" ] && [ $((t1 - t0)) -lt 2000 ] && [ -z "$bb" ]; then
                row PASS images "$n under 2 s, no OOM" "am start -> decoded in $((t1 - t0)) ms; $dec; no OutOfMemory / FATAL" "$(lineno "media photo decoded $n")"
            else row FAIL images "$n under 2 s, no OOM" "start->decoded $(( ${t1:-0} - ${t0:-0} )) ms (t0=${t0:-?}); OOM/FATAL: ${bb:-none}" "logcat.txt"; fi;;
    esac
}
step_images() {
    local f
    for f in $IMAGES; do image_test "$f"; unit_done; done
    row SKIPPED images "USB volume" "no test stick: the only stick (1BEF-15F6) is the user's own, never read" "-"
    leave_viewer
}

# ---------------------------------------------------------------------------------------------------- step: slideshow
step_slideshow() {
    local e k l effs want pic ok n r p d over x y ed hw
    BLABEL=slideshow
    mark
    open_photo "$PIC/album2/photo1.jpg"
    wait_for 'media photo decoded photo1.jpg' 10 "$BLABEL: album2" > /dev/null; nap 1.5
    PREFS0=$(read_prefs)
    row INFO slideshow "photo prefs at the start" "interval effect repeat: ${PREFS0:-unreadable}" "-"
    [ -n "$PREFS0" ] || { row FAIL slideshow "photo prefs" "no 'slideshow start' line: cannot restore later, step stopped" "logcat.txt"; unit_done; return; }
    PREFS_DIRTY=1
    set_interval 3
    unit_done
    for e in $EFFECTS; do
        BLABEL="slideshow: $e"
        # each effect from photo 1 of 5: with Repeat off (a user pref, left as found) the slideshow ends at 5/5
        mark
        open_photo "$PIC/album2/photo1.jpg"
        wait_for 'media photo decoded photo1.jpg' 10 "$BLABEL: album2" > /dev/null; nap 2.2
        set_effect "$e"
        mark
        menu_row 0; key 23
        wait_for 'media photo slideshow start ' 5 "$BLABEL" > /dev/null
        for ((n = 0; n < 40; n++)); do [ "$(since 'media photo show ' | wc -l)" -ge 2 ] && break; SUB=$((n * 2)); bar "$BLABEL: 2 steps"; nap 0.25; done
        pic=$(shot "slide-$e" nocam)
        key 4; nap 0.5
        l=$(since 'media photo slideshow start ' | tail -1 | sed 's/.*media photo //')
        effs=$(since 'media photo show ' | sed -n 's/.*show \([0-9]*\/[0-9]*\) .* effect=\([A-Z]*\).*/\1:\2/p' | tr '\n' ' ')
        case $e in RANDOM) want='(DISSOLVE|WIPE|BOX)';; *) want=$e;; esac
        ok=1
        [[ $l == *"interval=3 effect=$e "* ]] || ok=
        [ "${pic%% *}" = ok ] || ok=
        [ "$(wc -w <<< "$effs")" -ge 2 ] || ok=
        for p in $effs; do [[ ${p#*:} =~ ^$want$ ]] || ok=; done
        if [ -n "$ok" ]; then row PASS slideshow "effect $e" "$l; steps: $effs; screencap $pic" "$(lineno 'media photo slideshow start'), shots/slide-$e.png"
        else row FAIL slideshow "effect $e" "start: ${l:-none}; steps: ${effs:-none}; screencap $pic" "logcat.txt, shots/slide-$e.png"; fi
        unit_done
    done
    # put the prefs back now (the trap does it too if the run stops before)
    BLABEL="slideshow: prefs back"
    restore_prefs; r=$PR_NOW
    if [ -z "$PREFS_DIRTY" ]; then row PASS slideshow "photo prefs restored" "now $r = start $PREFS0" "logcat.txt"
    else row FAIL slideshow "photo prefs restored" "now ${r:-?}, start $PREFS0" "logcat.txt"; fi
    # rotate (view only)
    BLABEL="slideshow: rotate"
    local pic0 m0 m1 orient
    mark
    open_photo "$PIC/album2/photo1.jpg"
    wait_for 'media photo decoded photo1.jpg' 10 "$BLABEL" > /dev/null; nap 2.6
    pic0=$(shot rotate-0 nocam)
    m0=$(sh_ "md5sum $PIC/album2/photo1.jpg" | cut -d' ' -f1)
    mark
    menu_row 4; key 23; nap 1.5; key 82; nap 0.4
    wait_for 'media photo decoded .* rot=90' 5 "$BLABEL" > /dev/null; nap 0.8
    pic=$(shot rotate-90 nocam)
    m1=$(sh_ "md5sum $PIC/album2/photo1.jpg" | cut -d' ' -f1)
    orient=$(img orient "$O/shots/rotate-0.png" "$O/shots/rotate-90.png")
    if since 'media photo menu rotate 90' > /dev/null && since 'media photo decoded photo1.jpg .* rot=90' > /dev/null \
        && [ "${pic0%% *}" = ok ] && [ "${pic%% *}" = ok ] && [[ $orient == best=90\ * ]] && [ -n "$m0" ] && [ "$m0" = "$m1" ]; then
        row PASS slideshow "rotate (view only)" "$(since 'media photo decoded .* rot=90' | tail -1 | sed 's/.*media photo //'); the picture is the 1x picture turned clockwise: $orient; file md5 unchanged ($m0); screencaps $pic0 / $pic" "$(lineno 'menu rotate 90'), shots/rotate-0.png, shots/rotate-90.png"
    else row FAIL slideshow "rotate (view only)" "rotate line: $(since 'menu rotate' | tail -1 | sed 's/.*media photo //'); orientation: $orient; md5 $m0 -> $m1; screencaps $pic0 / $pic" "logcat.txt, shots/rotate-0.png, shots/rotate-90.png"; fi
    # zoom 2x / 4x and pan to the 4x corner on the 4:3 photo.heic
    BLABEL="slideshow: zoom and pan"
    mark
    open_photo "$PIC/photo.heic"
    wait_for 'media photo decoded photo.heic' 10 "$BLABEL" > /dev/null; nap 1
    set_radio 5 1
    pic=$(shot zoom-2x nocam)
    l=$(since 'media photo zoom 2x' | tail -1 | sed 's/.*media photo //')
    set_radio 5 2
    for ((n = 0; n < 2; n++)); do key 22 22 22 22 22 22 22 22 22 22 20 20 20 20 20 20 20 20 20 20; done
    nap 1
    p=$(since 'media photo pan ' | tail -1 | sed 's/.*media photo pan //')
    pic=$(shot zoom-4x-corner nocam)
    ed=$(img edges "$O/shots/zoom-4x-corner.png")
    hw=$(since 'media photo zoom 4x' | tail -1 | sed -n 's/.*fit=\([0-9]*x[0-9]*\).*/\1/p')
    x=$(( (4 * ${hw%x*} - 1920) / 2 )); y=$(( (4 * ${hw#*x} - 1080) / 2 ))
    if [ -n "$l" ] && [ "$p" = "-$x,-$y zoom=4" ] && awk -v e="$ed" 'BEGIN { split(e, a, " "); for (i in a) if (a[i] > 0.5) exit 1; exit 0 }'; then
        row PASS slideshow "zoom 2x and 4x, pan with no black edge" "$l; 4x $(since 'media photo zoom 4x' | tail -1 | sed 's/.*media photo //'); pan at the corner $p (screen clamp -$x,-$y); black in the 10 px edge strips (top bottom left right): $ed" "$(lineno 'media photo zoom 4x'), shots/zoom-2x.png, shots/zoom-4x-corner.png"
    else row FAIL slideshow "zoom 2x and 4x, pan with no black edge" "2x: ${l:-none}; pan ${p:-none} (clamp -$x,-$y); black edge strips: $ed" "shots/zoom-4x-corner.png"; fi
    key 4; nap 0.5     # zoom back to 1x
    leave_viewer
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: info
step_info() {
    local l pic model
    BLABEL=info
    model=$(sips -g model "$KITDIR/exif-rot90.jpg" 2>/dev/null | sed -n 's/^ *model: //p')
    if [ -z "$model" ]; then
        row SKIPPED info "Photo info camera model" "the kit's exif-rot90.jpg has no EXIF Model" "-"; unit_done; return
    fi
    mark
    open_photo "$PIC/exif-rot90.jpg"
    wait_for 'media photo decoded exif-rot90.jpg' 10 "$BLABEL" > /dev/null; nap 1
    menu_row 6; key 23
    wait_for 'media photo info ' 5 "$BLABEL: Photo info" > /dev/null; nap 0.5
    pic=$(shot info nocam)
    l=$(since 'media photo info ' | tail -1 | sed 's/.*media photo info //')
    if [[ $l == *"camera="*"$model"* ]]; then row PASS info "Photo info camera model" "$l (kit EXIF Model \"$model\"); screencap $pic" "$(lineno 'media photo info '), shots/info.png"
    else row FAIL info "Photo info camera model" "${l:-no info line}; kit EXIF Model \"$model\"" "shots/info.png"; fi
    key 82; leave_viewer
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: security
step_security() {
    local f=/data/user/0/$PKG/shared_prefs/media.xml l rows del
    BLABEL=security
    mark
    open_photo "$f"
    nap 3
    key 82; nap 0.8
    sh_ "uiautomator dump /sdcard/media17-ui.xml" > /dev/null
    sh_ "cat /sdcard/media17-ui.xml; rm -f /sdcard/media17-ui.xml" > "$O/security-ui.xml"
    del=$(grep -o 'text="Delete"' "$O/security-ui.xml" | wc -l | tr -d ' ')
    rows=$(grep -o 'text="[^"]*"' "$O/security-ui.xml" | sed 's/text="//; s/"$//' | grep -v '^$' | tr '\n' '|' | cut -c1-160)
    shot security-menu nocam > /dev/null
    key 82; nap 0.4
    # the file survives: Photo info reads its size (row 6: there is no Delete row after it)
    menu_row 6; key 23
    wait_for 'media photo info ' 5 "$BLABEL: Photo info" > /dev/null
    l=$(since 'media photo info ' | tail -1 | sed 's/.*media photo info //')
    key 82; leave_viewer
    local sz; sz=$(sed -n 's/.*size=\([0-9.]*\).*/\1/p' <<< "$l")
    if [ "$del" = 0 ] && [[ $rows == *"|Photo info|"* ]] && awk -v s="${sz:-0}" 'BEGIN { exit !(s + 0 > 0) }' \
        && ! since 'media photo delete' > /dev/null; then
        row PASS security "private file: no Delete row, file kept" "file://$f: menu texts: $rows; no Delete; Photo info after: $l" "security-ui.xml, shots/security-menu.png"
    else row FAIL security "private file: no Delete row, file kept" "Delete texts: $del; menu: $rows; info: ${l:-none}; delete lines: $(since 'media photo delete' | head -1)" "security-ui.xml"; fi
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: delete
count_album2() { sh_ "content query --uri content://media/external/images/media --projection _id --where \"_data LIKE '%/Pictures/album2/%'\"" | grep -c '^Row:'; }
# restore_photo5 COUNT: pushes the kit's photo5.jpg back, asks MediaProvider to scan it, then waits (bounded, 15 s) for
# the file and an album2 MediaStore count of COUNT; sets RESTORE (detail) and returns 1 when it does not come back
restore_photo5() {
    local out i c f
    out=$($A push "$KITDIR/album2/photo5.jpg" "$PIC/album2/photo5.jpg" 2>&1 | tr -d '\r' | tail -1)
    sh_ "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$PIC/album2/photo5.jpg" > /dev/null
    for ((i = 0; i < 30; i++)); do
        c=$(count_album2); f=$(sh_ "ls $PIC/album2/photo5.jpg 2>/dev/null")
        [ "$c" = "$1" ] && [ -n "$f" ] && { RESTORE="push: $out; scan asked; count $c and the file back after $((i / 2)) s"; DELETE_PENDING=; return 0; }
        nap 0.5
    done
    RESTORE="push: $out; scan asked; after 15 s count ${c:-?} (want $1), file there: ${f:+yes}"
    return 1
}
# delete_focus: on the confirm card, finds "Delete" and "Cancel" in a uiautomator dump, moves the focus to Delete by
# its position (Left when it is left of Cancel, Right otherwise) and checks with a second dump that it has the focus
delete_focus() {
    local pos
    sh_ "uiautomator dump /sdcard/media17-ui.xml" > /dev/null
    sh_ "cat /sdcard/media17-ui.xml; rm -f /sdcard/media17-ui.xml" > "$O/delete-ui.xml"
    pos=$(python3 - "$O/delete-ui.xml" <<'PY2'
import re, sys
xml = open(sys.argv[1], errors="replace").read(); x = {}
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0); t = re.search(r' text="([^"]*)"', n).group(1)
    if t in ("Delete", "Cancel"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", re.search(r'bounds="([^"]*)"', n).group(1)))
        x[t] = (x1 + x2) // 2
print("left" if "Delete" in x and "Cancel" in x and x["Delete"] < x["Cancel"] else "right" if "Delete" in x and "Cancel" in x else "none")
PY2
)
    case $pos in left) key 21;; right) key 22;; *) echo "no Delete/Cancel pair on the card"; return 1;; esac
    sh_ "uiautomator dump /sdcard/media17-ui.xml" > /dev/null
    sh_ "cat /sdcard/media17-ui.xml; rm -f /sdcard/media17-ui.xml" > "$O/delete-ui2.xml"
    if grep -o '<node [^>]*>' "$O/delete-ui2.xml" | grep 'text="Delete"' | grep -q 'focused="true"'; then echo "Delete ($pos of Cancel) focused"; return 0; fi
    echo "Delete ($pos of Cancel) did not take the focus"; return 1
}
step_delete() {
    local c0 c1 l pic left foc
    BLABEL=delete
    c0=$(count_album2)
    if ! [ "${c0:-0}" -gt 0 ] 2>/dev/null; then
        row FAIL delete "Delete album2/photo5.jpg" "count query failed (album2 MediaStore count '${c0}'): delete not run" "-"; unit_done; return
    fi
    mark
    open_photo "$PIC/album2/photo5.jpg"
    wait_for 'media photo decoded photo5.jpg' 10 "$BLABEL" > /dev/null; nap 1
    menu_row 7; key 23; nap 0.6
    if ! wait_for 'media photo delete asked' 3 "$BLABEL: card" > /dev/null; then
        row FAIL delete "Delete album2/photo5.jpg" "no confirm card (row 7 is not Delete?)" "logcat.txt"; key 4; leave_viewer; unit_done; return
    fi
    if ! foc=$(delete_focus); then
        row FAIL delete "Delete album2/photo5.jpg" "$foc; card left with Back" "delete-ui.xml"; key 4; leave_viewer; unit_done; return
    fi
    DELETE_PENDING=$c0
    key 23
    wait_for 'media photo (deleted|delete refused)' 5 "$BLABEL: result" > /dev/null
    nap 0.4; pic=$(shot delete-result nocam)
    nap 2
    c1=$(count_album2); left=$(sh_ "ls $PIC/album2/photo5.jpg 2>/dev/null")
    l=$(since 'media photo (deleted|delete refused|delete asked)' | sed 's/.*media photo //' | tr '\n' ';' | cut -c1-200)
    if since 'media photo deleted ' > /dev/null && [ "$c1" = $((c0 - 1)) ] && [ -z "$left" ]; then
        row PASS delete "Delete album2/photo5.jpg" "$foc; $l MediaStore album2 count $c0 -> $c1; file gone" "$(lineno 'media photo deleted'), shots/delete-result.png"
        if restore_photo5 "$c0"; then row PASS delete "kit photo pushed back" "$RESTORE" "-"
        else row FAIL delete "kit photo pushed back" "$RESTORE" "-"; fi
    elif since 'media photo delete refused' > /dev/null && [ "$c1" = "$c0" ] && [ -n "$left" ] && [ "${pic%% *}" = ok ]; then
        DELETE_PENDING=
        row KNOWN-LIMIT delete "Delete album2/photo5.jpg" "refused until Task 19 storage access: $foc; $l photo kept, MediaStore album2 count $c0 -> $c1; toast in the screencap ($pic)" "$(lineno 'media photo delete refused'), shots/delete-result.png"
    else
        row FAIL delete "Delete album2/photo5.jpg" "$foc; ${l:-no delete line}; count $c0 -> $c1; file there: ${left:-no}; screencap $pic" "logcat.txt, shots/delete-result.png"
        if [ -z "$left" ] || [ "$c1" != "$c0" ]; then
            if restore_photo5 "$c0"; then row INFO delete "kit photo pushed back" "$RESTORE" "-"
            else row FAIL delete "kit photo pushed back" "$RESTORE" "-"; fi
        else DELETE_PENDING=; fi
    fi
    leave_viewer
    unit_done
}

# ---------------------------------------------------------------------------------------------------- step: defaults
# Prism's photo defaults: Interval 5 s, Effect Dissolve, Repeat on (the menu; Repeat is toggled only when off)
step_defaults() {
    local p i e r
    BLABEL=defaults
    open_photo "$PIC/album2/photo1.jpg"; nap 3
    set_interval 5; set_effect DISSOLVE
    p=$(read_prefs); read -r i e r <<< "$p"
    if [ "$r" = false ]; then menu_row 3; key 23; nap 0.3; key 82; nap 0.4; fi
    mark
    menu_row 0; key 23
    wait_for 'media photo slideshow start ' 5 "$BLABEL: confirm" > /dev/null
    key 4; nap 0.5
    p=$(since 'media photo slideshow start ' | tail -1 | sed 's/.*media photo //')
    if [[ $p == *"interval=5 effect=DISSOLVE repeat=true"* ]]; then row PASS defaults "photo prefs set to the defaults" "$p" "$(lineno 'slideshow start')"
    else row FAIL defaults "photo prefs set to the defaults" "${p:-no slideshow start line}" "logcat.txt"; fi
    leave_viewer
    unit_done
}

# ---------------------------------------------------------------------------------------------------- main
if [ "$(bash tools/device-lock.sh who | cut -d' ' -f1)" != media17 ]; then
    bash tools/device-lock.sh take media17 || exit 1
fi
TOOK_LOCK=1
$ADB connect "$CHROMA_SERIAL" > /dev/null 2>&1
start_logcat -T 1
nap 2
GLC0=$(sh_ "settings get global general_last_channel")
row INFO start "start state" "top=$(top) general_last_channel=$GLC0" "-"
echo "Prism Photos check -> $O"
for s in $STEPS; do
    STEPNO=$((STEPNO + 1))
    case $s in
        images) step_images;; slideshow) step_slideshow;; info) step_info;; security) step_security;; delete) step_delete;;
        defaults) step_defaults;;
        *) row FAIL "$s" "unknown step" "-" "-";;
    esac
done
SUB=0; DONE=$UNITS; bar "done"
exit 0
