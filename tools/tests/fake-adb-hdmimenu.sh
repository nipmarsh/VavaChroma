#!/bin/bash
# Fake adb for tools/tests/test_hdmimenu_check.py: answers what `projector-check.sh stage3 hdmimenu read|cec` asks. It
# models LiveTV with the target-16 hook and Prism's HDMI menu (group A: Image Mode needs TvConfig; Light, Audio, CEC,
# Keystone and Focus are choosable; 3D, 3D Sync, HDMI 2.0, HDR and Aspect are dimmed), keeps its state in $FAKE_DIR
# (top, screen, focus, tv door, settings, a logcat file that `logcat` tails) and logs every call to $FAKE_DIR/calls.log.
# Every shell call also logs one MonitorService temperature line.
# Knobs (env): FAKE_LC=N (general_last_channel at the start; "null" = unset; default 7), FAKE_START_TOP=livetv|image,
# FAKE_NO_PANEL=1 (MENU opens nothing: the hook is missing), FAKE_MENU_NO_CLOSE=1 (MENU on the panel does nothing),
# FAKE_HELD_REOPEN=1 (a held MENU on the panel closes it, then LiveTV opens it again), FAKE_UNDER_BAR=1 (the TvConfig door
# opening while Light/Audio is up redraws the panel under it), FAKE_FOCUS_LOST=1 (Back from a child focuses the first
# row), FAKE_BACK_TO_SETTINGS=1 (Back on the panel opens Prism's MainActivity), FAKE_LIVETV_STOPPED=1 (LiveTV is stopped
# under the panel), FAKE_CEC_NO_WRITE=1 (the CEC switch writes nothing), FAKE_CEC_STUCK=1 (`settings put/delete` of the
# CEC keys does nothing), FAKE_HOT_AT=N (from the Nth shell call the colour wheel reads 70 C), FAKE_CEC0=v (the three CEC
# keys at the start; default unset), FAKE_LOCALE (persist.sys.locale; default en-US), FAKE_DOOR_S (seconds until the
# TvConfig door opens after a cold panel start; default 2), FAKE_COLD0=1 (Prism not running at the start).
# Aspect ratio (plan Task 9, `stage3 hdmimenu aspect`): the Aspect row is choosable with the door open and opens the
# 6-value list; OK there writes TvConfig then picture_format (ImageSession.chooseAspect); .ImageHook takes status /
# tv / global / undo requests into the activity's session (it opens the activity when none is up; the session ends
# when the activity does). Settings picture_format is mirrored into TvConfig (compat HdmiBridge). Knobs:
# FAKE_ASPECT0=v (TvConfig g_fusion_picture__pictrue_format at the start; default 10), FAKE_PF0=v (Settings
# picture_format; default 10; "null" = unset; the bridge mirrors ANY integer, as the real HdmiBridge), FAKE_ASPECT_DIM=1 (an old build: the Aspect row dimmed),
# FAKE_UNDO_FAIL=1 (the session's undo does not put TvConfig back), FAKE_RESTORE_STUCK=1 (that, and a hook write
# of the start value does not stick either), FAKE_TITLE (the panel's title; default VAVA's name of the source),
# FAKE_CEC_NAME (a CEC device: the line under the title and its display_name in dumpsys hdmi_control),
# FAKE_PRISM_SERVICE=1 (`am kill` leaves Prism running). `am kill` ends Prism (cold start next); pidof gives its pid.
# HDMIMENU_ASPECT_KEY (as the stage; g_video__screen_mode models a screen-mode build: TvConfig pictrue_format, the
# bridge's target, is then kept apart), FAKE_PFTV0=v (that pictrue_format at the start; default FAKE_ASPECT0).
# HDR (plan Task 10, `stage3 hdmimenu hdr`): the HDR switch is choosable with the door open; OK writes TvConfig
# g_video__vid_hdr then Settings hdr_enabled with the other value (ImageSession.setHdr); the hook writes / undoes it in
# the same session. HdmiBridge never mirrors hdr_enabled. Knobs: FAKE_HDR0=v (TvConfig at the start; default 0),
# FAKE_HDRG0=v (Settings hdr_enabled; default 0; "null" = unset), FAKE_HDR_DIM=1 (old build: the HDR row dimmed),
# FAKE_HDR_UNDO_FAIL=1 (the session's undo leaves TvConfig HDR as it is), FAKE_HDR_STUCK=1 (that, and a hook write of
# the start value does not stick either). Temperatures while HDR differs from FAKE_HDR0 ("HDR changed"):
# FAKE_HDR_HOT=1 (the colour wheel reads 68 C, the limit, from the first such reading), FAKE_HDR_RISE_AT=N and
# FAKE_HDR_RISE_TO=T (from the Nth such reading the blue laser reads T; default 64, the limit), FAKE_HDR_WARN=1 (the
# fan app logs TEMP_WARNING once HDR changed), FAKE_HDR_NO_TEMP=1 (no temperature line while HDR changed),
# FAKE_HDR_RISE_EPISODE=E (the rise only in the Eth HDR-changed episode: 1 the hook part, 2 the panel part),
# FAKE_HDR_BAD=v (the green laser reads v while HDR changed; "?" = NtcGreenLaser1 missing from the line).
# Any time: FAKE_BAD_SENSOR=v (the green laser always reads v, "?" = missing), FAKE_BLUE_AT=N:T (from the Nth shell
# call the blue laser reads T, unless an HDR knob sets it). Timestamps: FAKE_TS=real (log lines carry the real time,
# increasing; default a fixed time), FAKE_TEMP_TS_STEP=S (with real time: the k-th temperature line is stamped k*S s
# later, so readings look S s apart in logcat time).
# HDMI 2.0 (plan Task 11, `stage3 hdmimenu edid`): the HDMI 2.0 switch is choosable with the door open; OK writes
# TvConfig g_fusion_picture__hdmi_edid_version then Settings tv_input_hdmi_edid_version with the other value
# (ImageSession.setEdid); the hook writes / undoes it in the same session; compat HdmiBridge mirrors ANY integer Global
# into TvConfig. `dumpsys tv_input` lists HW7/HW6/HW5 (HDMI) and HW2 (AV); the playing input's state is 0 (connected)
# unless an EDID change is re-handshaking: then the next FAKE_EDID_HS (default 2) reads give 2, and when it reads 0
# again LiveTV logs the signal format (BannerImplement getInputResolution: 3840x2160 @ 60Hz with EDID 1, 1920x1080 @
# 60Hz with 0). Knobs: FAKE_EDID0=v (TvConfig at the start; default 0), FAKE_EDIDG0=v (the Global; default 0; "null" =
# unset), FAKE_EDID_DIM=1 (old build: the row dimmed), FAKE_EDID_STATE0=s (the input's state at the start; default 0),
# FAKE_EDID_LOST=1 (after an EDID change the input never comes back by itself: only a re-tune, `am start
# .InputsActivity --ei showSourceId N`, with the EDID at its start value brings it back), FAKE_EDID_LOST_AT=N (that only
# from the Nth EDID change), FAKE_EDID_FMT_BACK=F (the format logged back at the start value after a change: F, not
# the start's), FAKE_EDID_NO_FMT=1 (LiveTV logs no format line), FAKE_EDID_UNDO_FAIL=1 (the session's undo leaves
# TvConfig EDID as it is), FAKE_EDID_PANEL_GONE=1 (the panel closes when the input re-handshakes),
# FAKE_EDID_FMT_LATE=N (LiveTV logs the format only N `dumpsys tv_input` reads after the state reads 0),
# FAKE_EDID_NOPIC=1 (back at the start value after a change, the input reads state 0 but LiveTV shows no signal and
# logs no format until a re-tune; file nopic = 1 while so), FAKE_EDID_READBACK_FAIL=1 (the hook's first TvConfig EDID
# write changes the EDID, the input re-handshakes and shows no picture until a re-tune, but the read-back reports the
# old value: `result=failed: read back`).
# 3D (plan Task 12, `stage3 hdmimenu 3d`): the 3D row is choosable with the door open while TvConfig 3D is one of
# VAVA's five values (0 4 5 11 3); OK opens the 5-value list (Off, Left and Right, Up and Down, Frame packing, Frame
# sequential) and OK there writes TvConfig g_video__vid_3d_mode then Settings tv_picture_advance_video_3d_mode
# (ImageSession.choose3d; `hdmi menu 3d choice ... toast=true`); 3D Sync Invert is choosable only while 3D is on and
# writes TvConfig g_video__vid_3d_lr_switch only. HdmiBridge never mirrors the 3D Global. The HDR temperature knobs
# (FAKE_HDR_HOT, FAKE_HDR_RISE_AT/_TO, FAKE_HDR_WARN, FAKE_HDR_NO_TEMP, FAKE_HDR_BAD, FAKE_HDR_RISE_EPISODE) act
# while 3D or 3D Sync differs from the start too. Knobs: FAKE_3D0=v, FAKE_3DLR0=v (TvConfig at the start; default
# 0), FAKE_3DG0=v (the Global; default 0; "null" = unset), FAKE_PM0=v (picture mode; default 7), FAKE_3D_DIM=1 (old
# build: the 3D rows dimmed), FAKE_3D_UNDO_FAIL=1 (the session's undo leaves TvConfig 3D as it is; FAKE_3D_UNDO_LR_FAIL=1: 3D Sync too), FAKE_3D_STUCK=1
# (that, and a hook write of the start value does not stick either), FAKE_3D_PM=v (3D on sets the picture mode to v;
# it stays so after 3D Off until a re-tune), FAKE_3D_LOST=1 (3D back Off leaves the input disconnected, state 2,
# until a re-tune), FAKE_3D_READBACK_FAIL=1 (the hook's first 3D write changes 3D but reports `result=failed: read
# back`), FAKE_CAP_HOT=1 (a screencap while 3D is on logs a colour wheel reading of 70 C, then takes 20 s),
# FAKE_3D_NO_TOAST=1 (the choice line says toast=false), FAKE_3D_HOT_ON_WRITE=1 (the hook's 3D write turns 3D on,
# then a 70 C reading is logged and no write line, so the stage's heat stop comes before it reads the write line), FAKE_3D_NOPIC=1 (3D back Off leaves the input at state 0 and
# the picture mode as found, but the picture still split / black until a re-tune; file pic3d = split while so).
D=${FAKE_DIR:?}; mkdir -p "$D"; touch "$D/log"
[ "$1" = -s ] && shift 2
echo "$*" >> "$D/calls.log"
if [ ! -f "$D/init" ]; then
  touch "$D/init"
  echo "${FAKE_LC:-7}" > "$D/g.general_last_channel"
  echo "${FAKE_START_TOP:-livetv}" > "$D/top"
  echo "${FAKE_COLD0:-0}" > "$D/cold"    # Prism already running (warm) unless FAKE_COLD0=1; force-stop makes it cold
  for k in hdmi_control_keyevent hdmi_control_auto_wakeup_enabled hdmi_control_auto_device_off_enabled; do
    echo "${FAKE_CEC0:-null}" > "$D/g.$k"; done
  echo "${FAKE_ASPECT0:-10}" > "$D/tv.aspect"
  echo "${FAKE_PFTV0:-${FAKE_ASPECT0:-10}}" > "$D/tv.pf"     # TvConfig pictrue_format when the aspect key is screen mode
  echo "${FAKE_PF0:-10}" > "$D/g.picture_format"
  echo "${FAKE_HDR0:-0}" > "$D/tv.hdr"
  echo "${FAKE_HDRG0:-0}" > "$D/g.hdr_enabled"
  echo "${FAKE_EDID0:-0}" > "$D/tv.edid"
  echo "${FAKE_EDIDG0:-0}" > "$D/g.tv_input_hdmi_edid_version"
  echo "${FAKE_EDID_STATE0:-0}" > "$D/hs.state"; echo 0 > "$D/hs.left"
  [ "${FAKE_EDID_STATE0:-0}" != 0 ] && echo 1 > "$D/hs.lost"     # no signal: it stays so
  touch "$D/fmt0"
  echo "${FAKE_3D0:-0}" > "$D/tv.3d"; echo "${FAKE_3DLR0:-0}" > "$D/tv.3dlr"
  echo "${FAKE_3DG0:-0}" > "$D/g.tv_picture_advance_video_3d_mode"; echo "${FAKE_PM0:-7}" > "$D/tv.pm"
fi
cnt() { n=$(( $(cat "$D/n.$1" 2>/dev/null || echo 0) + 1 )); echo $n > "$D/n.$1"; echo $n; }
# ts [OFFSET_S]: the logcat time of a new line (MM-DD HH:MM:SS.mmm)
ts() {
  if [ "${FAKE_TS:-}" = real ]; then
    perl -MTime::HiRes=time -MPOSIX=strftime -e '$t = time + $ARGV[0]; printf "%s.%03d", strftime("%m-%d %H:%M:%S", localtime $t), ($t - int $t) * 1000' "${1:-0}"
  else echo "12-18 20:00:00.000"; fi
}
log() { echo "$(ts)  4321  4321 I Prism   : $*" >> "$D/log"; }
# what LiveTV logged before the stage (the banner of the playing input), on the first call
if [ -f "$D/fmt0" ]; then
  rm -f "$D/fmt0"
  [ -z "${FAKE_EDID_NO_FMT:-}" ] && echo "$(ts)  2222  2222 D BannerImplement: come in getInputResolution, value == $([ "${FAKE_EDID0:-0}" = 1 ] && echo 3840x2160 || echo 1920x1080) @ 60Hz" >> "$D/log"
fi
get() { cat "$D/$1" 2>/dev/null; }
put() { echo "$2" > "$D/$1"; }
case "$1" in
  connect) echo connected; exit 0;;
  get-state) echo device; exit 0;;
  exec-out)
    if [ -n "${FAKE_CAP_HOT:-}" ] && [ "$(cat "$D/tv.3d")" != "${FAKE_3D0:-0}" ]; then
      echo "capture while 3D on" >> "$D/cap.log"
      echo "$(ts)  1000  1000 I MonitorService: temperature info: AT+Temperature#NtcCw1:70,NtcDmd1:50,NtcRedLaser1:45,NtcGreenLaser1:45,NtcBlueLaser1:45,NtcEnv1:35" >> "$D/log"
      sleep 20
    fi
    printf '\x89PNG\r\n\x1a\n'; head -c 3000 /dev/zero; exit 0;;
  logcat)
    case "$*" in *"-c"*) exit 0;; *"-b crash"*) exit 0;; *" -d"*) cat "$D/log"; exit 0;; esac
    exec tail -n +1 -f "$D/log";;
  shell) shift;;
  *) exit 0;;
esac
c="$*"
n=$(cnt shell); cw=60; blue=45; green=45; [ -n "${FAKE_HOT_AT:-}" ] && [ "$n" -ge "$FAKE_HOT_AT" ] && cw=70
[ -n "${FAKE_BLUE_AT:-}" ] && [ "$n" -ge "${FAKE_BLUE_AT%%:*}" ] && blue=${FAKE_BLUE_AT#*:}
[ -n "${FAKE_BAD_SENSOR:-}" ] && green=$FAKE_BAD_SENSOR
hdrchg=0; [ "$(cat "$D/tv.hdr")" != "${FAKE_HDR0:-0}" ] && hdrchg=1
# 3D or 3D Sync changed counts as "changed" for the temperature knobs too
{ [ "$(cat "$D/tv.3d")" != "${FAKE_3D0:-0}" ] || [ "$(cat "$D/tv.3dlr")" != "${FAKE_3DLR0:-0}" ]; } && hdrchg=1
[ $hdrchg = 1 ] && [ "$(cat "$D/prevchg" 2>/dev/null)" != 1 ] && cnt hdrep > /dev/null    # a new HDR-changed episode
echo $hdrchg > "$D/prevchg"
if [ $hdrchg = 1 ]; then
  h=$(cnt hdron)
  [ -n "${FAKE_HDR_RISE_EPISODE:-}" ] && [ "$(cat "$D/n.hdrep")" != "$FAKE_HDR_RISE_EPISODE" ] && h=0
  [ -n "${FAKE_HDR_HOT:-}" ] && cw=68
  [ -n "${FAKE_HDR_RISE_AT:-}" ] && [ "$h" -ge "$FAKE_HDR_RISE_AT" ] && blue=${FAKE_HDR_RISE_TO:-64}
  [ -n "${FAKE_HDR_BAD:-}" ] && green=$FAKE_HDR_BAD
  [ -n "${FAKE_HDR_WARN:-}" ] && echo "$(ts)  1000  1000 W SmcService: sendWarningOrPowerOffMessage level=5 TEMP_WARNING" >> "$D/log"
fi
if ! { [ $hdrchg = 1 ] && [ -n "${FAKE_HDR_NO_TEMP:-}" ]; }; then
  k=$(cnt templine); off=$(( k * ${FAKE_TEMP_TS_STEP:-0} ))
  gr=",NtcGreenLaser1:$green"; [ "$green" = "?" ] && gr=
  echo "$(ts $off)  1000  1000 I MonitorService: temperature info: AT+Temperature#NtcCw1:$cw,NtcDmd1:50,NtcRedLaser1:45$gr,NtcBlueLaser1:$blue,NtcEnv1:35" >> "$D/log"
fi

# ---- the HDMI menu model ----
LABELS="IMAGE_MODE:Image Mode|LIGHT_MODE:Light source mode|AUDIO_MODE:Audio Mode|THREE_D:3D|THREE_D_SYNC:3D Sync Invert|HDMI20:HDMI 2.0|CEC:CEC Function|HDR:HDR|KEYSTONE:Keystone Correction|FOCUS:Electronic Focus|ASPECT:Aspect ratio"
source_() { local v; v=$(get g.general_last_channel); case "$v" in null|''|0) echo 7;; *) echo "$v";; esac; }
rows() {   # the row names, one per line
  local s; s=$(source_)
  for r in IMAGE_MODE LIGHT_MODE AUDIO_MODE THREE_D THREE_D_SYNC HDMI20 CEC HDR KEYSTONE FOCUS ASPECT; do
    [ "$s" = 2 ] && { [ $r = HDMI20 ] || [ $r = CEC ]; } && continue
    echo $r
  done
}
choosable() {
  case "$1" in
    LIGHT_MODE|AUDIO_MODE|CEC|KEYSTONE|FOCUS) return 0;;
    IMAGE_MODE) [ "$(get tv)" = ok ];;
    ASPECT) [ -z "${FAKE_ASPECT_DIM:-}" ] && [ "$(get tv)" = ok ];;
    HDR) [ -z "${FAKE_HDR_DIM:-}" ] && [ "$(get tv)" = ok ];;
    HDMI20) [ -z "${FAKE_EDID_DIM:-}" ] && [ "$(get tv)" = ok ] && case "$(get tv.edid)" in 0|1) true;; *) false;; esac;;
    THREE_D) [ -z "${FAKE_3D_DIM:-}" ] && [ "$(get tv)" = ok ] && [ "$(tdidx "$(get tv.3d)")" != -1 ];;
    THREE_D_SYNC) [ -z "${FAKE_3D_DIM:-}" ] && [ "$(get tv)" = ok ] && case "$(get tv.3d)" in 4|5|11|3) true;; *) false;; esac \
      && case "$(get tv.3dlr)" in 0|1) true;; *) false;; esac;;
    *) return 1;;
  esac
}
label() { echo "$LABELS" | tr '|' '\n' | sed -n "s/^$1://p"; }
row_at() { rows | sed -n "$(($1 + 1))p"; }
first_choosable() { local i=0 r; for r in $(rows); do choosable $r && { echo $i; return; }; i=$((i + 1)); done; echo 0; }
move() {   # move +1|-1: the next choosable row in that direction
  local i nrows r; i=$(get focus); nrows=$(rows | wc -l | tr -d ' ')
  while :; do i=$((i + $1)); [ $i -lt 0 ] || [ $i -ge $nrows ] && return; r=$(row_at $i); choosable $r && { put focus $i; return; }; done
}
cecv() { local v; v=$(get g.hdmi_control_keyevent); case "$v" in null|'') echo 0;; *) echo "$v";; esac; }
shown() {
  local names t v; names=$(rows | tr '\n' ',' | sed 's/,$//'); t=$(get tv)
  [ "$t" = ok ] && v=0 || v=null
  [ "$t" = ok ] && v=$(get tv.3d)
  log "hdmi menu shown source=$(source_) rows=$names tv=$t values=3d:$v,hdr:$([ "$t" = ok ] && get tv.hdr || echo null),edid:$([ "$t" = ok ] && get tv.edid || echo null),aspect:$([ "$t" = ok ] && get tv.aspect || echo null),cec:$(cecv)"
}
# ---- the aspect ratio: ImageSession originals of the activity alive (files orig.tv / orig.g), the allow-list
AKEY=${HDMIMENU_ASPECT_KEY:-g_fusion_picture__pictrue_format}   # the build's HdmiMenu.ASPECT_KEY (screen mode: fallback)
# TvConfig pictrue_format (HdmiBridge's target): the aspect value itself, or its own value in a screen-mode build
pff() { [ $AKEY = g_fusion_picture__pictrue_format ] && echo tv.aspect || echo tv.pf; }
smode() { [ $AKEY = g_video__screen_mode ] && get tv.aspect || echo 7; }
AVALS="10 8 3 1 9 7"
ANAMES="16:9|4:3|Zoom 1|Zoom 2|14:9|Auto"
aidx() { local i=0 v; for v in $AVALS; do [ "$v" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo -1; }
endses() { rm -f "$D/orig.tv" "$D/orig.g" "$D/orig.hdrtv" "$D/orig.hdrg" "$D/orig.edidtv" "$D/orig.edidg" "$D/orig.3dtv" "$D/orig.3dlr" "$D/orig.3dg"; }
# ---- 3D: VAVA's five values (HdmiMenu.THREE_D_TV = THREE_D_VAVA)
TDVALS="0 4 5 11 3"
TDNAMES="Off|Left and Right|Up and Down|Frame packing|Frame sequential"
tdidx() { local i=0 v; for v in $TDVALS; do [ "$v" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo -1; }
td_set() {   # td_set V: TvConfig 3D = V; on: FAKE_3D_PM; back Off: FAKE_3D_LOST
  local old; old=$(get tv.3d); put tv.3d "$1"
  [ "$old" = "$1" ] && return 0
  echo "3d $old -> $1" >> "$D/3d.log"
  [ "$1" != 0 ] && [ -n "${FAKE_3D_PM:-}" ] && put tv.pm "$FAKE_3D_PM"
  [ "$1" = 0 ] && [ -n "${FAKE_3D_LOST:-}" ] && { put hs.state 2; put hs.lost 1; }
  [ "$1" = 0 ] && [ -n "${FAKE_3D_NOPIC:-}" ] && put pic3d split
  return 0
}
# ---- the EDID and the input's handshake
fmt_of() { [ "$1" = 1 ] && echo "3840x2160 @ 60Hz" || echo "1920x1080 @ 60Hz"; }
edid_set() {   # edid_set V: TvConfig EDID = V; a change re-handshakes the input
  local old; old=$(get tv.edid); put tv.edid "$1"
  [ "$old" = "$1" ] && return 0
  local k; k=$(cnt edidchg)
  put hs.state 2; put hs.left "${FAKE_EDID_HS:-2}"
  if [ -n "${FAKE_EDID_LOST:-}" ] && [ "$k" -ge "${FAKE_EDID_LOST_AT:-1}" ]; then put hs.lost 1; fi
  echo "edid $old -> $1" >> "$D/edid.log"
}
# hs_read: the playing input's state, as `dumpsys tv_input` reads it (one read moves the handshake on)
hs_read() {
  local st l f; st=$(get hs.state)
  f=$(get fmt.left)
  if [ "$st" = 0 ] && [ -n "$f" ] && [ "$f" -gt 0 ]; then f=$((f - 1)); put fmt.left $f; [ $f = 0 ] && hs_fmt_now; fi
  if [ "$st" = 2 ] && [ "$(get hs.lost)" != 1 ]; then
    l=$(get hs.left); l=$((l - 1)); put hs.left $l
    if [ $l -le 0 ]; then put hs.state 0; st=0; hs_fmt; fi
  fi
  echo "$st"
}
hs_fmt() {   # LiveTV's banner after the handshake (FAKE_EDID_FMT_LATE: some reads later)
  if { [ -n "${FAKE_EDID_NOPIC:-}" ] || [ "$(get nopic.pending)" = 1 ]; } && [ "$(get tv.edid)" = "${FAKE_EDID0:-0}" ] && [ -s "$D/edid.log" ]; then
    put nopic.pending 0
    put nopic 1; put fmt.left 0; return 0
  fi
  if [ -n "${FAKE_EDID_FMT_LATE:-}" ]; then put fmt.left "$FAKE_EDID_FMT_LATE"; return 0; fi
  hs_fmt_now
}
hs_fmt_now() {
  local f; f=$(fmt_of "$(get tv.edid)")
  [ -n "${FAKE_EDID_FMT_BACK:-}" ] && [ "$(get tv.edid)" = "${FAKE_EDID0:-0}" ] && [ -s "$D/edid.log" ] && f=$FAKE_EDID_FMT_BACK
  [ -z "${FAKE_EDID_NO_FMT:-}" ] && echo "$(ts)  2222  2222 D BannerImplement: come in getInputResolution, value == $f" >> "$D/log"
  [ -n "${FAKE_EDID_PANEL_GONE:-}" ] && [ "$(get top)" = image ] && [ "$(get screen)" = panel ] && [ "$(get focus)" != 0 ] \
    && { put top livetv; put screen none; endses; }
  return 0
}
retune() {   # Prism's InputsActivity showSourceId N: LiveTV tunes the input again
  put g.general_last_channel "$1"; put top livetv; put screen none
  echo "retune $1 edid=$(get tv.edid)" >> "$D/edid.log"
  if [ "$(get hs.lost)" = 1 ] && [ "$(get tv.edid)" = "${FAKE_EDID0:-0}" ]; then put hs.lost 0; put hs.state 0; hs_fmt; fi
  if [ "$(get nopic)" = 1 ] && [ "$(get tv.edid)" = "${FAKE_EDID0:-0}" ]; then put nopic 0; hs_fmt_now; fi
  [ "$(get tv.3d)" = 0 ] && { put tv.pm "${FAKE_PM0:-7}"; [ "$(get pic3d)" = split ] && put pic3d whole; }
  log "inputs bar source $1 shown"
}
tv_input() {
  local s st; s=$(source_); st=$(hs_read)
  echo "User Ids (Current user is 0):"
  echo "  Inputs:"
  for h in 7 6 5 2; do
    local sv=$(( h == 7 || h == 2 ? 0 : 2 )); [ "$h" = "$s" ] && sv=$st
    local svc=hdmi.HDMIInputService; [ $h = 2 ] && svc=composite.CompositeInputService
    echo "    com.mediatek.tvinput/.$svc/HW$h: info: TvInputInfo{id=com.mediatek.tvinput/.$svc/HW$h, pkg=com.mediatek.tvinput, service=$svc}; state: $sv"
  done
}
# compat HdmiBridge.settingToConfig: any integer Settings picture_format is copied into TvConfig pictrue_format
bridge() { case "$1" in ''|null|*[!0-9-]*) ;; *) put "$(pff)" "$1"; log "HdmiBridge picture_format=$1 -> g_fusion_picture__pictrue_format";; esac; }
bridge_edid() { case "$1" in ''|null|*[!0-9-]*) ;; *) edid_set "$1"; log "HdmiBridge tv_input_hdmi_edid_version=$1 -> g_fusion_picture__hdmi_edid_version";; esac; }
settv() {   # settv KEY V WHY
  local why=$3 now
  if [ "$1" = g_video__vid_3d_mode ]; then
    [ "$(tdidx "$2")" = -1 ] && { log "write tv $1=$2 result=refused: not on the allow-list ($why)"; return 1; }
    [ -f "$D/orig.3dtv" ] || cp "$D/tv.3d" "$D/orig.3dtv"
    if [ -n "${FAKE_3D_READBACK_FAIL:-}" ] && [ "$why" = hook ] && [ ! -f "$D/rbfail3d" ]; then
      touch "$D/rbfail3d"; now=$(get tv.3d); td_set "$2"
      log "write tv $1=$2 result=failed: read back $now read=$now ($why)"; return 1
    fi
    if [ -n "${FAKE_3D_STUCK:-}" ] && [ "$why" = hook ] && [ "$2" = "${FAKE_3D0:-0}" ]; then :; else td_set "$2"; fi
    if [ -n "${FAKE_3D_HOT_ON_WRITE:-}" ] && [ "$why" = hook ] && [ "$2" != "${FAKE_3D0:-0}" ]; then
      # 3D is on, then a 70 C reading comes before the write line is logged: the stage stops before it reads it
      echo "$(ts)  1000  1000 I MonitorService: temperature info: AT+Temperature#NtcCw1:70,NtcDmd1:50,NtcRedLaser1:45,NtcGreenLaser1:45,NtcBlueLaser1:45,NtcEnv1:35" >> "$D/log"
      touch "$D/hotonwrite"; return 1
    fi
    now=$(get tv.3d)
    if [ "$now" = "$2" ]; then log "write tv $1=$2 result=ok read=$now ($why)"; return 0; fi
    log "write tv $1=$2 result=failed: read back $now read=$now ($why)"; return 1
  fi
  if [ "$1" = g_video__vid_3d_lr_switch ]; then
    case "$2" in 0|1) ;; *) log "write tv $1=$2 result=refused: not on the allow-list ($why)"; return 1;; esac
    [ -f "$D/orig.3dlr" ] || cp "$D/tv.3dlr" "$D/orig.3dlr"
    put tv.3dlr "$2"; log "write tv $1=$2 result=ok read=$2 ($why)"; return 0
  fi
  if [ "$1" = g_fusion_picture__hdmi_edid_version ]; then
    case "$2" in 0|1) ;; *) log "write tv $1=$2 result=refused: not on the allow-list ($why)"; return 1;; esac
    [ -f "$D/orig.edidtv" ] || cp "$D/tv.edid" "$D/orig.edidtv"
    if [ -n "${FAKE_EDID_READBACK_FAIL:-}" ] && [ "$why" = hook ] && [ ! -f "$D/rbfail" ]; then
      touch "$D/rbfail"; now=$(get tv.edid); edid_set "$2"; put nopic.pending 1
      log "write tv $1=$2 result=failed: read back $now read=$now ($why)"; return 1
    fi
    edid_set "$2"; now=$(get tv.edid)
    log "write tv $1=$2 result=ok read=$now ($why)"; return 0
  fi
  if [ "$1" = g_video__vid_hdr ]; then
    case "$2" in 0|1) ;; *) log "write tv $1=$2 result=refused: not on the allow-list ($why)"; return 1;; esac
    [ -f "$D/orig.hdrtv" ] || cp "$D/tv.hdr" "$D/orig.hdrtv"
    if [ -n "${FAKE_HDR_STUCK:-}" ] && [ "$why" = hook ] && [ "$2" = "${FAKE_HDR0:-0}" ]; then :; else put tv.hdr "$2"; fi
    now=$(get tv.hdr)
    if [ "$now" = "$2" ]; then log "write tv $1=$2 result=ok read=$now ($why)"; return 0; fi
    log "write tv $1=$2 result=failed: read back $now read=$now ($why)"; return 1
  fi
  if [ "$1" != $AKEY ] || [ "$(aidx "$2")" = -1 ]; then log "write tv $1=$2 result=refused: not on the allow-list ($why)"; return 1; fi
  [ -f "$D/orig.tv" ] || cp "$D/tv.aspect" "$D/orig.tv"
  if [ -n "${FAKE_RESTORE_STUCK:-}" ] && [ "$why" = hook ] && [ "$2" = "${FAKE_ASPECT0:-10}" ]; then :; else put tv.aspect "$2"; fi
  now=$(get tv.aspect)
  if [ "$now" = "$2" ]; then log "write tv $1=$2 result=ok read=$now ($why)"; return 0; fi
  log "write tv $1=$2 result=failed: read back $now read=$now ($why)"; return 1
}
putg() {   # putg KEY V WHY
  if [ "$1" = tv_picture_advance_video_3d_mode ]; then
    [ "$(tdidx "$2")" = -1 ] && { log "write global $1=$2 result=refused: not on the allow-list ($3)"; return 1; }
    [ -f "$D/orig.3dg" ] || cp "$D/g.tv_picture_advance_video_3d_mode" "$D/orig.3dg"
    put g.tv_picture_advance_video_3d_mode "$2"; log "write global $1=$2 result=ok read=$2 ($3)"; return 0
  fi
  if [ "$1" = tv_input_hdmi_edid_version ]; then
    case "$2" in 0|1) ;; *) log "write global $1=$2 result=refused: not on the allow-list ($3)"; return 1;; esac
    [ -f "$D/orig.edidg" ] || cp "$D/g.tv_input_hdmi_edid_version" "$D/orig.edidg"
    put g.tv_input_hdmi_edid_version "$2"; log "write global $1=$2 result=ok read=$2 ($3)"; bridge_edid "$2"; return 0
  fi
  if [ "$1" = hdr_enabled ]; then
    case "$2" in 0|1) ;; *) log "write global $1=$2 result=refused: not on the allow-list ($3)"; return 1;; esac
    [ -f "$D/orig.hdrg" ] || cp "$D/g.hdr_enabled" "$D/orig.hdrg"
    put g.hdr_enabled "$2"; log "write global $1=$2 result=ok read=$2 ($3)"; return 0
  fi
  if [ "$1" != picture_format ] || [ "$(aidx "$2")" = -1 ]; then log "write global $1=$2 result=refused: not on the allow-list ($3)"; return 1; fi
  [ -f "$D/orig.g" ] || cp "$D/g.picture_format" "$D/orig.g"
  put g.picture_format "$2"; log "write global $1=$2 result=ok read=$2 ($3)"; bridge "$2"
}
undo() {
  local n=0 ok=ok v
  [ -f "$D/orig.tv" ] && n=$((n + 1)); [ -f "$D/orig.g" ] && n=$((n + 1))
  [ -f "$D/orig.hdrtv" ] && n=$((n + 1)); [ -f "$D/orig.hdrg" ] && n=$((n + 1))
  [ -f "$D/orig.edidtv" ] && n=$((n + 1)); [ -f "$D/orig.edidg" ] && n=$((n + 1))
  for f in 3dtv 3dlr 3dg; do [ -f "$D/orig.$f" ] && n=$((n + 1)); done
  log "image undo: $n value(s) to put back"
  if [ -f "$D/orig.3dg" ]; then
    v=$(get orig.3dg)
    if [ "$v" = null ]; then put g.tv_picture_advance_video_3d_mode null; log "write global tv_picture_advance_video_3d_mode=null result=ok read=null (undo)"
    else put g.tv_picture_advance_video_3d_mode "$v"; log "write global tv_picture_advance_video_3d_mode=$v result=ok read=$v (undo)"; fi
  fi
  if [ -f "$D/orig.3dlr" ]; then v=$(get orig.3dlr)
    if [ -n "${FAKE_3D_UNDO_LR_FAIL:-}" ]; then ok=FAILED; log "write tv g_video__vid_3d_lr_switch=$v result=failed: read back $(get tv.3dlr) read=$(get tv.3dlr) (undo)"
    else put tv.3dlr "$v"; log "write tv g_video__vid_3d_lr_switch=$v result=ok read=$v (undo)"; fi
  fi
  if [ -f "$D/orig.3dtv" ]; then
    v=$(get orig.3dtv)
    if [ -n "${FAKE_3D_UNDO_FAIL:-}${FAKE_3D_STUCK:-}" ]; then ok=FAILED; log "write tv g_video__vid_3d_mode=$v result=failed: read back $(get tv.3d) read=$(get tv.3d) (undo)"
    else td_set "$v"; log "write tv g_video__vid_3d_mode=$v result=ok read=$v (undo)"; fi
  fi
  if [ -f "$D/orig.edidg" ]; then
    v=$(get orig.edidg); put g.tv_input_hdmi_edid_version "$v"; log "write global tv_input_hdmi_edid_version=$v result=ok read=$v (undo)"; bridge_edid "$v"
  fi
  if [ -f "$D/orig.edidtv" ]; then
    v=$(get orig.edidtv)
    if [ -n "${FAKE_EDID_UNDO_FAIL:-}" ]; then
      ok=FAILED; log "write tv g_fusion_picture__hdmi_edid_version=$v result=failed: read back $(get tv.edid) read=$(get tv.edid) (undo)"
    else edid_set "$v"; log "write tv g_fusion_picture__hdmi_edid_version=$v result=ok read=$v (undo)"; fi
  fi
  if [ -f "$D/orig.hdrg" ]; then v=$(get orig.hdrg); put g.hdr_enabled "$v"; log "write global hdr_enabled=$v result=ok read=$v (undo)"; fi
  if [ -f "$D/orig.hdrtv" ]; then
    v=$(get orig.hdrtv)
    if [ -n "${FAKE_HDR_UNDO_FAIL:-}${FAKE_HDR_STUCK:-}" ]; then ok=FAILED; log "write tv g_video__vid_hdr=$v result=failed: read back $(get tv.hdr) read=$(get tv.hdr) (undo)"
    else put tv.hdr "$v"; log "write tv g_video__vid_hdr=$v result=ok read=$v (undo)"; fi
  fi
  if [ -f "$D/orig.g" ]; then v=$(get orig.g); put g.picture_format "$v"; log "write global picture_format=$v result=ok read=$v (undo)"; bridge "$v"; fi
  if [ -f "$D/orig.tv" ]; then
    v=$(get orig.tv)
    if [ -n "${FAKE_UNDO_FAIL:-}${FAKE_RESTORE_STUCK:-}" ]; then ok=FAILED; log "write tv $AKEY=$v result=failed: read back $(get tv.aspect) read=$(get tv.aspect) (undo)"
    else put tv.aspect "$v"; log "write tv $AKEY=$v result=ok read=$v (undo)"; fi
  fi
  endses
  log "image undo done $ok bypass=false"
}
status_() { log "status image tv.picture_mode=$(get tv.pm) tv.brightness=50 g.light_model=1 tv.pictrue_format=$(get "$(pff)") tv.screen_mode=$(smode) g.picture_format=$(get g.picture_format) tv.vid_hdr=$(get tv.hdr) g.hdr_enabled=$(get g.hdr_enabled) tv.hdmi_edid_version=$(get tv.edid) g.tv_input_hdmi_edid_version=$(get g.tv_input_hdmi_edid_version) tv.vid_3d_mode=$(get tv.3d) tv.vid_3d_lr_switch=$(get tv.3dlr) g.tv_picture_advance_video_3d_mode=$(get g.tv_picture_advance_video_3d_mode) bypass=false"; }
hook() {   # the .ImageHook alias: opens the activity when none is up, then one request into its session
  local a=" $* " v
  if [ "$(get top)" != image ]; then
    endses; put top image; put tv ok; put cold 0; log "image screen opened tvconfig=ok"; status_
    case "$a" in *" org.prism.projector.image.start 2 "*) put screen panel; put focus 0; put moved 0; shown;; *) put screen root;; esac
  fi
  v=$(echo "$a" | sed -n 's/.* --ei value \(-*[0-9]*\) .*/\1/p')
  case "$a" in
    *" --ez undo true "*) undo;;
    *" --es tv "*) settv "$(echo "$a" | sed -n 's/.* --es tv \([^ ]*\) .*/\1/p')" "$v" hook;;
    *" --es global "*) putg "$(echo "$a" | sed -n 's/.* --es global \([^ ]*\) .*/\1/p')" "$v" hook;;
    *" --ez status true "*) ;;
    *) log "image hook: nothing asked";;
  esac
  status_
  log "image hook done written=[]"
  [ "$(get screen)" = panel ] && shown
}
sub_ui() {   # the Aspect ratio list, or the 3D list
  local i=0 y fo n names=$ANAMES title="Aspect ratio"
  [ "$(get subkind)" = 3d ] && { names=$TDNAMES; title=3D; }
  echo "<node text=\"$title\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1262,60][1858,110]\" />"
  echo "$names" | tr '|' '\n' | while IFS= read -r n; do
    y=$((130 + i * 68)); fo=false; [ "$i" = "$(get subfocus)" ] && fo=true
    echo "<node text=\"\" class=\"android.widget.LinearLayout\" package=\"org.prism.projector\" focusable=\"true\" focused=\"$fo\" bounds=\"[1262,$y][1858,$((y + 68))]\"><node text=\"$n\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1350,$((y + 10))][1600,$((y + 58))]\" /></node>"
    i=$((i + 1))
  done
}
door() {   # the TvConfig door opens; a child screen on top: shown on return (FAKE_UNDER_BAR: drawn under it)
  put tv ok; put cold 0
  log "image screen opened tvconfig=ok"; log "status tv.picture_mode=7"
  case "$(get top)" in
    light|audio|keystone|focus)
      log "image screen: tvconfig open while a child screen is up, shown on return"
      [ -n "${FAKE_UNDER_BAR:-}" ] && shown;;
    image) [ "$(get screen)" = panel ] && { [ "$(get moved)" = 1 ] || put focus 0; shown; };;
  esac
}
open_panel() {
  [ -n "${FAKE_NO_PANEL:-}" ] && return
  endses
  put top image; put screen panel
  put moved 0
  if [ "$(get cold)" = 1 ]; then
    put tv closed; put focus "$(first_choosable)"; shown
    # the door opens on its own thread after a while (FAKE_DOOR_S, default 2 s), unless a child screen opened it first
    ( sleep "${FAKE_DOOR_S:-2}"; [ "$(get cold)" = 1 ] && [ "$(get top)" != livetv ] && door ) > /dev/null 2>&1 &
  else put tv ok; put focus 0; log "image screen opened tvconfig=ok"; shown; fi
}
close_panel() { log "hdmi menu closed by MENU"; put top livetv; put screen none; endses; }
open_child() {   # open_child NAME LINE
  put top "$1"; log "$2"
  [ "$(get cold)" = 1 ] && door
}
key() {
  local t; t=$(get top)
  case "$1" in
    KEYCODE_MENU)
      case "$t" in livetv) open_panel;; image) [ -z "${FAKE_MENU_NO_CLOSE:-}" ] && close_panel;; esac;;
    "--longpress KEYCODE_MENU")
      case "$t" in
        livetv) open_panel; [ -z "${FAKE_NO_PANEL:-}" ] && log "hdmi menu: opened again, kept as it is";;
        image) close_panel; [ -n "${FAKE_HELD_REOPEN:-}" ] && open_panel;;
      esac;;
    KEYCODE_DPAD_DOWN|KEYCODE_DPAD_UP)
      local dir=1; [ "$1" = KEYCODE_DPAD_UP ] && dir=-1
      [ "$t" = image ] || return 0
      case "$(get screen)" in
        panel) put moved 1; move $dir;;
        sub) local f=$(( $(get subfocus) + dir )) last=5; [ "$(get subkind)" = 3d ] && last=4
          [ $f -ge 0 ] && [ $f -le $last ] && put subfocus $f;;
      esac;;
    KEYCODE_DPAD_CENTER)
      if [ "$t" = image ] && [ "$(get screen)" = sub ] && [ "$(get subkind)" = 3d ]; then
        local i=$(get subfocus) v ok=failed toast=false
        v=$(echo $TDVALS | cut -d' ' -f$((i + 1)))
        if [ "$(tdidx "$(get tv.3d)")" = -1 ]; then
          log "write tv g_video__vid_3d_mode=$v result=refused: the value now is $(get tv.3d), not one of VAVA's 3D choices; tv_picture_advance_video_3d_mode not written either (hdmi menu 3d)"
        elif settv g_video__vid_3d_mode "$v" "hdmi menu 3d"; then putg tv_picture_advance_video_3d_mode "$v" "hdmi menu 3d" && ok=ok
        else log "write global tv_picture_advance_video_3d_mode=$v result=skipped: the TvConfig write did not read back (hdmi menu 3d)"; fi
        [ $ok = ok ] && [ -z "${FAKE_3D_NO_TOAST:-}" ] && toast=true
        log "hdmi menu 3d choice $i value=$v result=$ok shown=$(tdidx "$(get tv.3d)") toast=$toast"
        return 0
      fi
      if [ "$t" = image ] && [ "$(get screen)" = sub ]; then
        local i=$(get subfocus) v ok=failed
        v=$(echo $AVALS | cut -d' ' -f$((i + 1)))
        settv $AKEY "$v" "hdmi menu aspect" && putg picture_format "$v" "hdmi menu aspect" && ok=ok
        [ "$ok" = ok ] || log "write global picture_format=$v result=skipped: the TvConfig write did not read back (hdmi menu aspect)"
        log "hdmi menu aspect choice $i value=$v result=$ok shown=$(aidx "$(get tv.aspect)")"
        return 0
      fi
      [ "$t" = image ] && [ "$(get screen)" = panel ] || return 0
      put moved 1
      case "$(row_at "$(get focus)")" in
        IMAGE_MODE) put screen settings;;
        LIGHT_MODE) open_child light "light screen opened, model 1 brightness 5 customer 5";;
        AUDIO_MODE) open_child audio "audio mode screen opened, sound_style=1";;
        KEYSTONE) open_child keystone "keystone screen opened, values 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0";;
        FOCUS) open_child focus "focus screen opened";;
        ASPECT) local i; i=$(aidx "$(get tv.aspect)"); [ "$i" = -1 ] && i=0; put subfocus $i; put subkind aspect; put screen sub;;
        THREE_D) local i; i=$(tdidx "$(get tv.3d)"); [ "$i" = -1 ] && i=0; put subfocus $i; put subkind 3d; put screen sub;;
        THREE_D_SYNC)   # ImageSession.set3dSync: TvConfig only, refused with 3D off
          local want=1; [ "$(get tv.3dlr)" != 0 ] && want=0
          case "$(get tv.3d)" in 4|5|11|3) settv g_video__vid_3d_lr_switch $want "hdmi menu 3d sync" || { log "hdmi menu: 3D Sync not stored"; shown; };;
            *) log "write tv g_video__vid_3d_lr_switch=$want result=refused: the value now is $(get tv.3dlr) and 3D is $(get tv.3d) (only 0 or 1, with 3D on) (hdmi menu 3d sync)";; esac;;
        HDR)   # ImageSession.setHdr through the switch: TvConfig first, the Global only after its read-back
          local want=1; [ "$(get tv.hdr)" != 0 ] && want=0
          local st=ok
          if settv g_video__vid_hdr $want "hdmi menu hdr"; then putg hdr_enabled $want "hdmi menu hdr" || st=no
          else st=no; log "write global hdr_enabled=$want result=skipped: the TvConfig write did not read back (hdmi menu hdr)"; fi
          [ $st = ok ] || { log "hdmi menu: HDR $([ $want = 1 ] && echo on || echo off) not stored"; shown; };;
        HDMI20)   # ImageSession.setEdid through the switch: TvConfig first, the Global only after its read-back
          local want=1; [ "$(get tv.edid)" != 0 ] && want=0
          local st=ok
          if settv g_fusion_picture__hdmi_edid_version $want "hdmi menu edid"; then putg tv_input_hdmi_edid_version $want "hdmi menu edid" || st=no
          else st=no; log "write global tv_input_hdmi_edid_version=$want result=skipped: the TvConfig write did not read back (hdmi menu edid)"; fi
          [ $st = ok ] || { log "hdmi menu: HDMI 2.0 $([ $want = 1 ] && echo on || echo off) not stored"; shown; };;
        CEC)
          local want=1; [ "$(cecv)" != 0 ] && want=0
          for k in hdmi_control_keyevent hdmi_control_auto_wakeup_enabled hdmi_control_auto_device_off_enabled; do
            if [ -n "${FAKE_CEC_NO_WRITE:-}" ]; then log "write global $k=$want result=refused: not on the allow-list"
            else put g.$k $want; log "write global $k=$want result=ok read=$want"; fi
          done;;
      esac;;
    KEYCODE_BACK)
      case "$t" in
        light|audio|keystone|focus)
          put top image; put screen panel; [ -n "${FAKE_FOCUS_LOST:-}" ] && put focus 0
          [ "$(get cold)" = 1 ] && door; shown;;
        image)
          if [ "$(get screen)" = settings ] || [ "$(get screen)" = sub ]; then put screen panel; shown
          elif [ "$(get screen)" = root ]; then put top livetv; put screen none; endses
          elif [ -n "${FAKE_BACK_TO_SETTINGS:-}" ]; then put top main; put screen none
          else put top livetv; put screen none; endses; fi;;
        main) put top livetv;;
      esac;;
  esac
}
comp() {
  case "$1" in
    livetv) echo com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity;;
    image) echo org.prism.projector/.ImageActivity;;
    light) echo org.prism.projector/.LightActivity;;
    audio) echo org.prism.projector/.AudioOptionsActivity;;
    keystone) echo org.prism.projector/.KeystoneActivity;;
    focus) echo org.prism.projector/.FocusActivity;;
    main) echo org.prism.projector/.MainActivity;;
  esac
}
ui() {   # the screen as uiautomator would dump it
  local t i=0 r y f fo
  t=$(get top)
  echo "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
  case "$t" in
    image)
      echo "<node index=\"0\" text=\"\" class=\"android.widget.FrameLayout\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1240,40][1880,1040]\">"
      if [ "$(get screen)" = sub ]; then sub_ui
      elif [ "$(get screen)" = root ]; then
        echo "<node text=\"Image\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"true\" focused=\"true\" bounds=\"[1262,60][1858,110]\" />"
      elif [ "$(get screen)" = settings ]; then
        echo "<node text=\"Image Settings\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1262,60][1858,110]\" />"
        echo "<node text=\"\" class=\"android.widget.LinearLayout\" package=\"org.prism.projector\" focusable=\"true\" focused=\"true\" bounds=\"[1262,130][1858,198]\"><node text=\"Image Mode\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1300,140][1600,190]\" /></node>"
      else
        local ti; case "$(source_)" in 7) ti=HDMI1;; 6) ti=HDMI2;; 5) ti=HDMI3;; 2) ti=AV;; *) ti="?";; esac
        echo "<node text=\"${FAKE_TITLE:-$ti}\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1262,46][1858,90]\" />"
        [ -n "${FAKE_CEC_NAME:-}" ] && echo "<node text=\"$FAKE_CEC_NAME\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1262,92][1858,118]\" />"
        echo "<node text=\"\" class=\"android.widget.ScrollView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1240,120][1880,1040]\"><node text=\"\" class=\"android.widget.LinearLayout\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1240,120][1880,1040]\">"
        for r in $(rows); do
          y=$((130 + i * 68)); f=false; fo=false
          choosable $r && f=true; [ "$f" = true ] && [ "$i" = "$(get focus)" ] && fo=true
          echo "<node text=\"\" class=\"android.widget.LinearLayout\" package=\"org.prism.projector\" focusable=\"$f\" focused=\"$fo\" bounds=\"[1262,$y][1858,$((y + 68))]\"><node text=\"$(label $r)\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"false\" focused=\"false\" bounds=\"[1300,$((y + 10))][1600,$((y + 58))]\" /></node>"
          i=$((i + 1))
        done
        echo "</node></node>"
      fi
      echo "</node>";;
    light|audio|keystone|focus|main)
      echo "<node text=\"$t\" class=\"android.widget.TextView\" package=\"org.prism.projector\" focusable=\"true\" focused=\"true\" bounds=\"[0,900][1920,1080]\" />";;
    *) echo "<node text=\"\" class=\"android.widget.FrameLayout\" package=\"com.mediatek.wwtv.tvcenter\" focusable=\"false\" focused=\"false\" bounds=\"[0,0][1920,1080]\" />";;
  esac
  echo "</hierarchy>"
}

case "$c" in
  "getprop sys.boot_completed") echo 1;;
  "getprop ro.build.type") echo userdebug;;
  "getprop ro.build.fingerprint") echo fake/fp;;
  "getprop persist.sys.locale") echo "${FAKE_LOCALE:-en-US}";;
  "pm path org.prism.projector") echo package:/system/priv-app/Prism/Prism.apk;;
  "settings get secure user_setup_complete"|"settings get global device_provisioned"|"settings get global prism_setup_done") echo 1;;
  "settings get global "*) k=${c#settings get global }; v=$(get g.$k); echo "${v:-null}";;
  "settings put global "*)
    set -- $c; k=$4; v=$5
    case "$k" in hdmi_control_*) [ -n "${FAKE_CEC_STUCK:-}" ] && exit 0;; esac
    put g.$k "$v"
    [ "$k" = picture_format ] && bridge "$v"
    [ "$k" = tv_input_hdmi_edid_version ] && bridge_edid "$v";;
  "settings delete global "*)
    k=${c#settings delete global }
    case "$k" in hdmi_control_*) [ -n "${FAKE_CEC_STUCK:-}" ] && exit 0;; esac
    put g.$k null;;
  "dumpsys activity activities")
    t=$(get top)
    echo "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)"
    echo "Display #0 (activities from top to bottom):"
    echo "    topResumedActivity=ActivityRecord{22f2bb9 u0 $(comp "$t")} t30}"
    echo "  * Task{7 #30 type=standard}"
    if [ "$t" != livetv ]; then
      echo "    * Hist  #1: ActivityRecord{22f2bb9 u0 $(comp "$t")} t30}"
      echo "      state=RESUMED stopped=false delayedResume=false finishing=false"
    fi
    echo "    * Hist  #0: ActivityRecord{d45feba u0 com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity} t21}"
    echo "      stateNotNeeded=false componentSpecified=false mActivityType=standard"
    if [ "$t" = livetv ]; then echo "      state=RESUMED stopped=false delayedResume=false finishing=false"
    elif [ -n "${FAKE_LIVETV_STOPPED:-}" ]; then echo "      state=STOPPED stopped=true delayedResume=false finishing=false"
    else echo "      state=PAUSED stopped=false delayedResume=false finishing=false"; fi;;
  "dumpsys tv_input") tv_input;;
  "am start -n org.prism.projector/.InputsActivity --ei showSourceId "*) retune "${c##* }";;
  "dumpsys dropbox") echo "2026-12-18 10:00:00 system_app_anr (text, 100 bytes)";;
  "dumpsys dropbox --print") echo "nothing";;
  "am kill org.prism.projector")     # ends Prism's process unless a service keeps it (FAKE_PRISM_SERVICE=1)
    [ -z "${FAKE_PRISM_SERVICE:-}" ] && { put cold 1; put tv closed; endses; };;
  "pidof org.prism.projector") [ "$(get cold)" = 1 ] || echo 4321;;
  "dumpsys hdmi_control") echo "HDMI CEC service:"
    [ -n "${FAKE_CEC_NAME:-}" ] && echo "  CEC: logical_address: 0x04 device_type: 4 cec_version: 5 vendor_id: 0 display_name: $FAKE_CEC_NAME power_status: 0 physical_address: 0x1000 port_id: 1";;
  "am force-stop org.prism.projector")
    put cold 1; put tv closed; endses
    case "$(get top)" in livetv) ;; *) put top livetv;; esac; put screen none;;
  "am start -n org.prism.projector/.InputsHook --ei pick "*)
    p=${c#*--ei pick }; p=${p%% *}; put g.general_last_channel "$p"; put top livetv; put screen none
    log "inputs switch n=$p decision=SWITCH result=ok";;
  "input keyevent "*) key "${c#input keyevent }";;
  "am start -n org.prism.projector/.ImageHook "*) hook ${c#am start -n org.prism.projector/.ImageHook };;
  "uiautomator dump /sdcard/prism-hdmimenu.xml") ui > "$D/ui.xml"; echo "UI hierchary dumped to: /sdcard/prism-hdmimenu.xml";;
  "cat /sdcard/prism-hdmimenu.xml") cat "$D/ui.xml" 2>/dev/null;;
  *) ;;
esac
exit 0
