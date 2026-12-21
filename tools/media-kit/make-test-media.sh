#!/bin/bash
# Makes the test media kit in $CHROMA_DATA/test-media/ (not in git). Needs ffmpeg (brew install ffmpeg), plus
# macOS's own swift, sips, textutil, cupsfilter, and cwebp for WebP. Run it in a Terminal tab: one-line bar
# (files done / total). Files that already exist are kept; FORCE=1 makes them again.
# Optional: PGS_SAMPLE=/path/to/sample.mkv (a real PGS subtitle track) makes pgs.mkv.
. "$(dirname "$0")/../config.sh"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$CHROMA_DATA/test-media
WORK=$OUT/.work
LOG=$WORK/make.log
mkdir -p "$OUT/hls" "$OUT/album2" "$WORK"
command -v ffmpeg >/dev/null || { echo "ffmpeg missing: brew install ffmpeg"; exit 1; }
: > "$LOG"; : > "$WORK/skipped.txt"
TC=$WORK/tc
[ -f "$TC/tc060.png" ] || { swiftc -O "$HERE/timecode.swift" -o "$WORK/tcgen" && "$WORK/tcgen" "$TC" 60; } || exit 1

# --- sources shared by the clips -----------------------------------------------------------------
# 60 s of testsrc2 with a sine tone and the time burnt in (ffmpeg here has no drawtext: the time comes
# from the PNGs above). gen W H RATE TC_SCALE ENCODER-ARGS... OUTFILE
gen() { local w=$1 h=$2 r=$3 s=$4; shift 4
  ffmpeg -nostdin -v error -y -f lavfi -i "testsrc2=s=${w}x${h}:r=$r:d=60" -framerate 1 -i "$TC/tc%03d.png" \
    -f lavfi -i "sine=f=440:r=48000:d=60" \
    -filter_complex "[1]scale=iw*$s:-1[t];[0][t]overlay=x=24:y=H-h-24:eof_action=repeat[v]" -map "[v]" -map 2:a "$@"; }
still() { local src=$1 size=$2; shift 2; ffmpeg -nostdin -v error -y -f lavfi -i "$src=s=$size" -frames:v 1 "$@"; }

make_subs() {
  local S=$OUT/h264-1080p
  { for i in 1 2 3 4 5 6; do
      a=$(( (i-1)*10 + 1 )); b=$(( a + 4 ))
      printf '%d\n00:00:%02d,000 --> 00:00:%02d,500\nLine %d: Été à Zürich, 100%% ça marche\nSecond line %d\n\n' $i $a $b $i $i
    done; } > "$S.srt"
  { printf '[Script Info]\nScriptType: v4.00+\nPlayResX: 1920\nPlayResY: 1080\n\n[V4+ Styles]\n'
    printf 'Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n'
    printf 'Style: Default,Arial,64,&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,3,1,2,10,10,40,1\n\n[Events]\n'
    printf 'Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n'
    for i in 1 2 3 4 5 6; do a=$(( (i-1)*10 + 1 )); b=$(( a + 4 ))
      printf 'Dialogue: 0,0:00:%02d.00,0:00:%02d.50,Default,,0,0,0,,{\\i1}ASS line %d{\\i0}\\NSecond line %d\n' $a $b $i $i; done; } > "$S.ass"
  { printf '<SAMI>\n<HEAD>\n<TITLE>h264-1080p</TITLE>\n<STYLE TYPE="text/css">\n<!--\nP { font-size:20pt; font-family:Arial; text-align:center; }\n.ENCC { Name:English; lang:en-US; SAMIType:CC; }\n-->\n</STYLE>\n</HEAD>\n<BODY>\n'
    for i in 1 2 3 4 5 6; do a=$(( (i-1)*10 + 1 )); b=$(( a + 4 ))
      printf '<SYNC Start=%d><P Class=ENCC>SMI line %d<br>Second line %d\n<SYNC Start=%d><P Class=ENCC>&nbsp;\n' $((a*1000)) $i $i $((b*1000+500)); done
    printf '</BODY>\n</SAMI>\n'; } > "$S.smi"
  { echo '{1}{1}30.000'
    for i in 1 2 3 4 5 6; do a=$(( (i-1)*10 + 1 )); b=$(( a + 4 ))
      printf '{%d}{%d}MicroDVD line %d|Second line %d\n' $((a*30)) $((b*30+15)) $i $i; done; } > "$S.sub"
  { for i in 1 2 3 4 5 6; do a=$(( (i-1)*10 + 1 )); b=$(( a + 4 ))
      printf '%d\n00:00:%02d,000 --> 00:00:%02d,500\n你好,世界 第%d行\n中文字幕测试\n\n' $i $a $b $i; done; } | iconv -f UTF-8 -t GBK > "$OUT/gbk.srt"
}
fra_srt() { sed 's/Line /Ligne /; s/Second line/Deuxième ligne/' "$OUT/h264-1080p.srt" > "$WORK/fra.srt"; }

make_two_tracks() {
  fra_srt
  sed 's/ASS line/Ligne ASS/' "$OUT/h264-1080p.ass" > "$WORK/fra.ass"
  ffmpeg -nostdin -v error -y -f lavfi -i "testsrc2=s=1280x720:r=30:d=60" -framerate 1 -i "$TC/tc%03d.png" \
    -f lavfi -i "sine=f=440:r=48000:d=60" -f lavfi -i "sine=f=880:r=48000:d=60" -i "$OUT/h264-1080p.srt" -i "$WORK/fra.ass" \
    -filter_complex "[1]scale=iw:-1[t];[0][t]overlay=x=24:y=H-h-24:eof_action=repeat[v]" \
    -map "[v]" -map 2:a -map 3:a -map 4 -map 5 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
    -c:a:0 ac3 -ac:a:0 6 -b:a:0 384k -c:a:1 aac -b:a:1 128k -c:s:0 srt -c:s:1 ass \
    -metadata:s:a:0 language=eng -metadata:s:a:0 title="English 5.1" -metadata:s:a:1 language=fra -metadata:s:a:1 title="Francais" \
    -metadata:s:s:0 language=eng -metadata:s:s:0 title="English SRT" -metadata:s:s:1 language=fra -metadata:s:s:1 title="Francais ASS" \
    "$OUT/two-tracks.mkv"; }
make_vobsub() {
  python3 -I "$HERE/vobsub.py" "$WORK/vs" &&
  ffmpeg -nostdin -v error -y -i "$OUT/h264-1080p.mp4" -i "$WORK/vs.idx" -map 0:v -map 0:a -map 1:s -c copy -metadata:s:s:0 language=eng "$OUT/vobsub.mkv"; }
make_pgs() {
  if [ -n "${PGS_SAMPLE:-}" ] && [ -f "$PGS_SAMPLE" ]; then
    ffmpeg -nostdin -v error -y -i "$OUT/h264-1080p.mp4" -i "$PGS_SAMPLE" -map 0:v -map 0:a -map 1:s:m:codec:hdmv_pgs_subtitle -c copy "$OUT/pgs.mkv"
  else echo "pgs.mkv: SKIPPED, no PGS sample (set PGS_SAMPLE=file.mkv; ffmpeg cannot make PGS)" >> "$WORK/skipped.txt"; return 99; fi; }
make_hls() { rm -f "$OUT"/hls/*; gen 1280 720 30 1 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 180 -sc_threshold 0 -c:a aac -b:a 128k \
    -f hls -hls_time 6 -hls_playlist_type vod -hls_segment_filename "$OUT/hls/seg%03d.ts" "$OUT/hls/index.m3u8"; }
make_lrc() {
  { printf '[ti:Song]\n[ar:Test Artiste]\n[offset:+500]\n'
    printf '[00:01.00]Première ligne: café crème\n[00:10.00]Deuxième ligne: déjà vu\n[00:20.00][00:40.00]Refrain: œuvre, naïve, façade\n[00:30.50]Pont: señor, año\n[00:50.00][00:55.00]Fin: ¡adiós!\n'; } | iconv -f UTF-8 -t CP1252 > "$OUT/song.lrc"; }
make_cover() { still testsrc2 600x600 -q:v 3 "$WORK/cover.jpg"; }
make_mp3() { make_cover && ffmpeg -nostdin -v error -y -f lavfi -i "sine=f=523:r=44100:d=60" -i "$WORK/cover.jpg" -map 0:a -map 1:v -c:a libmp3lame -b:a 192k -c:v copy \
    -id3v2_version 3 -metadata title="Tagged Title Été" -metadata artist="Test Artiste" -metadata album="Test Album" -metadata track=3 -metadata date=2026 \
    -metadata:s:v title="Album cover" -metadata:s:v comment="Cover (front)" "$OUT/tags-cover.mp3"; }
snd() { local o=$1; shift; ffmpeg -nostdin -v error -y -f lavfi -i "sine=f=523:r=44100:d=60" "$@" "$o"; }
make_exif() {
  still testsrc2 1600x1200 -q:v 3 "$WORK/exif-src.jpg" &&
  python3 -I - "$WORK/exif-src.jpg" "$OUT/exif-rot90.jpg" <<'PY'
import struct, sys
d = open(sys.argv[1], "rb").read()
assert d[:2] == b"\xff\xd8"
def ent(tag, typ, cnt, val): return struct.pack("<HHII", tag, typ, cnt, val)
make, model = b"VAVA Test\0", b"Camera Model X1\0"
n = 3; base = 8 + 2 + n*12 + 4
ifd = struct.pack("<H", n) + ent(0x010F, 2, len(make), base) + ent(0x0110, 2, len(model), base+len(make)) + ent(0x0112, 3, 1, 6) + struct.pack("<I", 0)
# Orientation is a SHORT stored in the value field (left-justified): tag order must be ascending, so rebuild
ents = [ent(0x010F, 2, len(make), base), ent(0x0110, 2, len(model), base+len(make)), struct.pack("<HHIHH", 0x0112, 3, 1, 6, 0)]
ifd = struct.pack("<H", n) + b"".join(ents) + struct.pack("<I", 0)
tiff = b"II*\0" + struct.pack("<I", 8) + ifd + make + model
app1 = b"Exif\0\0" + tiff
seg = b"\xff\xe1" + struct.pack(">H", len(app1)+2) + app1
pos = 2
if d[2:4] == b"\xff\xe0": pos = 4 + struct.unpack(">H", d[4:6])[0]   # keep JFIF first
open(sys.argv[2], "wb").write(d[:pos] + seg + d[pos:])
PY
}
make_album() { local i=1 s; for s in testsrc2 smptebars rgbtestsrc mandelbrot gradients; do still $s 1920x1080 -q:v 3 "$OUT/album2/photo$i.jpg" || return 1; i=$((i+1)); done; }
make_doc() {
  printf 'Prism test document\n\nThis tiny document checks the file viewer.\nAccents: Été, çà, 中文.\n' > "$WORK/doc.txt"
  textutil -convert docx -output "$OUT/doc.docx" "$WORK/doc.txt" &&
  { cupsfilter "$WORK/doc.txt" > "$OUT/doc.pdf" 2>>"$LOG" && [ -s "$OUT/doc.pdf" ]; }; }
make_dv() { echo "Dolby Vision MP4: SKIPPED, ffmpeg cannot make it (put a user-supplied DV MP4 in the kit as dv.mp4 to test it)" >> "$WORK/skipped.txt"; [ -f "$OUT/dv.mp4" ] && return 0; return 99; }

# --- the steps: `step OUTPUT COMMAND...` (the bar counts these lines) ------------------------------
NSTEP=0; DONE=0; FAIL=0
mkdir -p "$WORK/done"
# Files a step writes besides its named target.
extras() { case "$1" in h264-1080p.srt) echo "h264-1080p.ass h264-1080p.smi h264-1080p.sub gbk.srt";; doc.docx) echo doc.pdf;; esac; }
# Remove what a step wrote (a partial file must never be kept). Directories keep their folder, lose their content.
wipe() { local n x; for n in "$1" $(extras "$1"); do x=$OUT/$n
    [ -d "$x" ] && { [ -n "$n" ] && find "$x" -mindepth 1 -delete; continue; }; rm -f "$x"; done; rm -f "$WORK/done/$1"; }
CUR=""; CURPID=""
on_break() { [ -n "$CURPID" ] && kill "$CURPID" 2>/dev/null; [ -n "$CUR" ] && wipe "$CUR"; printf '\n'; echo "interrupted: removed partial $CUR"; exit 130; }
trap on_break INT TERM
step() { # name, command...
  local name=$1; shift; local t; t=$OUT/$name; local p
  # done = marker written after a successful run, and the target still there
  if [ -z "${FORCE:-}" ] && [ -e "$WORK/done/$name" ] && { [ -f "$t" ] || [ -d "$t" ]; }; then DONE=$((DONE+1)); return; fi
  case "$name" in pgs.mkv|dv.mp4) ;; *) wipe "$name";; esac
  echo "== $name" >> "$LOG"; CUR=$name
  ( "$@" ) >> "$LOG" 2>&1 & p=$!; CURPID=$p
  while kill -0 $p 2>/dev/null; do bar "$name"; sleep 0.5; done
  wait $p; local rc=$?; CURPID=""; CUR=""
  DONE=$((DONE+1))
  if [ $rc = 0 ]; then touch "$WORK/done/$name"
  elif [ $rc != 99 ]; then FAIL=$((FAIL+1)); echo "FAILED: $name" >> "$LOG"; wipe "$name"; fi
}
bar() { local cols w pct f lbl txt
  cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); pct=$(( DONE*100/NSTEP ))
  txt=$(printf ' %3d%%  %d/%d files  %s' "$pct" "$DONE" "$NSTEP" "$1"); w=$(( cols - ${#txt} - 3 )); [ $w -lt 8 ] && w=8
  f=$(( w*DONE/NSTEP ))
  printf '\r\033[K[%s%s]%s' "$(printf '%*s' $f '' | tr ' ' '#')" "$(printf '%*s' $((w-f)) '' | tr ' ' '.')" "$txt" | cut -c1-"$cols"; }
NSTEP=$(grep -c '^step ' "$0")
V="-c:v libx264 -preset ultrafast -pix_fmt yuv420p"

step h264-1080p.mp4        gen 1920 1080 30 1.5 $V -c:a aac -b:a 160k "$OUT/h264-1080p.mp4"
step hevc-4k.mkv           gen 3840 2160 24 3 -c:v libx265 -preset ultrafast -crf 28 -pix_fmt yuv420p -tag:v hvc1 -c:a aac -b:a 160k "$OUT/hevc-4k.mkv"
step hevc-hdr10-4k.mkv     gen 3840 2160 24 3 -c:v libx265 -preset ultrafast -crf 26 -pix_fmt yuv420p10le \
    -x265-params "hdr10=1:repeat-headers=1:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400" \
    -color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc -c:a aac -b:a 160k "$OUT/hevc-hdr10-4k.mkv"
step vp9.webm              gen 1280 720 30 1 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -b:v 2M -c:a libopus -b:a 128k "$OUT/vp9.webm"
step mpeg2.ts              gen 1280 720 30 1 -c:v mpeg2video -b:v 6M -pix_fmt yuv420p -c:a mp2 -b:a 192k -f mpegts "$OUT/mpeg2.ts"
step mpeg2.vob             gen 720 480 30000/1001 0.7 -c:v mpeg2video -b:v 4M -pix_fmt yuv420p -c:a ac3 -b:a 192k -f vob "$OUT/mpeg2.vob"
step mpeg4.avi             gen 1280 720 30 1 -c:v mpeg4 -vtag xvid -q:v 5 -c:a libmp3lame -b:a 128k "$OUT/mpeg4.avi"
step flv1.flv              gen 1280 720 30 1 -c:v flv -q:v 5 -c:a libmp3lame -ar 44100 -b:a 128k "$OUT/flv1.flv"
step wmv2.wmv              gen 1280 720 30 1 -c:v wmv2 -b:v 3M -c:a wmav2 -b:a 128k "$OUT/wmv2.wmv"
step h264-1080p.srt        make_subs
step two-tracks.mkv        make_two_tracks
step vobsub.mkv            make_vobsub
step pgs.mkv               make_pgs
step "Été #1 100% 中文.mp4" cp "$OUT/h264-1080p.mp4" "$OUT/Été #1 100% 中文.mp4"
step gbk.mp4               gen 640 360 30 0.6 $V -c:a aac -b:a 96k "$OUT/gbk.mp4"
step hls                   make_hls
step tags-cover.mp3        make_mp3
step song.flac             snd "$OUT/song.flac" -c:a flac
step song.ogg              snd "$OUT/song.ogg" -ac 2 -c:a vorbis -strict -2 -b:a 128k
step song.opus             snd "$OUT/song.opus" -c:a libopus -b:a 96k
step song.m4a              snd "$OUT/song.m4a" -c:a aac -b:a 160k
step song.wav              snd "$OUT/song.wav" -c:a pcm_s16le
step song.lrc              make_lrc
step ac3.ac3               snd "$OUT/ac3.ac3" -c:a ac3 -b:a 192k -f ac3
step broken.mp3            bash -c "head -c 200000 /dev/urandom > '$OUT/broken.mp3'"
step exif-rot90.jpg        make_exif
step plain.png             still testsrc2 1280x720 "$OUT/plain.png"
step anim.gif              ffmpeg -nostdin -v error -y -f lavfi -i testsrc2=s=320x180:r=10:d=3 -loop 0 "$OUT/anim.gif"
step photo.webp            bash -c "ffmpeg -nostdin -v error -y -f lavfi -i testsrc2=s=1280x720 -frames:v 1 '$WORK/webp-src.png' && cwebp -quiet -q 80 '$WORK/webp-src.png' -o '$OUT/photo.webp'"
step photo.heic            bash -c "ffmpeg -nostdin -v error -y -f lavfi -i testsrc2=s=1600x1200 -frames:v 1 -q:v 3 '$WORK/heic-src.jpg' && sips -s format heic '$WORK/heic-src.jpg' --out '$OUT/photo.heic' >/dev/null"
step big-6000x4000.jpg     still testsrc2 6000x4000 -q:v 3 "$OUT/big-6000x4000.jpg"
step album2                make_album
step doc.docx              make_doc
step app.apk               cp "$CHROMA_WORK/ProjectivyInputs.apk" "$OUT/app.apk"
step dv.mp4                make_dv

NSTEP=$(grep -c '^step ' "$0")
bar finished; echo
[ -s "$WORK/skipped.txt" ] && { echo "Not made:"; sed 's/^/  /' "$WORK/skipped.txt"; }
if [ "$FAIL" -gt 0 ]; then echo "MEDIA KIT FAILED: $FAIL step(s), see $LOG"; exit 1; fi
echo "MEDIA KIT DONE ($OUT)"
