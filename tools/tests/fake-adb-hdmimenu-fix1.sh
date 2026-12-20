#!/bin/bash
# Fake adb for Task 8 fix round 1 (tools/tests/test_hdmimenu_fix1.py): adds what fake-adb-hdmimenu.sh (shared with the
# Task 9 aspect work) does not model, and passes every other call to it unchanged. State in $FAKE_DIR, as there.
#   get-state / connect: "device"; FAKE_ADB_DROP_AT=N: from the Nth shell call adb is gone (get-state "offline",
#       shell fails, no output) until `adb connect`; FAKE_ADB_STAY_DOWN=1: connect does not bring it back
#   FAKE_ADB_DROP_ON=TEXT: right after the first shell call containing TEXT, adb is gone (as FAKE_ADB_DROP_AT) and a
#       hot reading (cw 70) is logged, so the stage stops at once and its restore meets the dropped adb
#   FAKE_ADB_HANG_ON=TEXT: after the first shell call containing TEXT every shell call, get-state and connect hangs
#       (sleep 600: only a timeout ends it), as a stuck adb
#   FAKE_SLOW_PICK=S: the InputsHook start takes S s (to interrupt the end restore in it)
#   FAKE_READ_WRITE=1: the first MENU also logs a Prism `write global` line (a write in the read stage)
#   FAKE_COLD_FOCUS=i: a cold panel starts with the focus on row i (not the first choosable row)
#   FAKE_SETTINGS_BACK_FOCUS=i: Back from Image Settings puts the focus on row i (not Image Mode)
REAL=$(dirname "$0")/fake-adb-hdmimenu.sh
D=${FAKE_DIR:?}; mkdir -p "$D"
args=("$@")
[ "$1" = -s ] && shift 2
get() { cat "$D/$1" 2>/dev/null; }
mine() { echo "$*" >> "$D/calls.log"; }
plog() { echo "12-18 20:00:00.000  4321  4321 I Prism   : $*" >> "$D/log"; }
vava() { case "$1" in 7) echo HDMI1;; 6) echo HDMI2;; 5) echo HDMI3;; 2) echo AV;; *) echo "?";; esac; }

if [ -f "$D/adb-hung" ]; then case "$1" in shell|get-state|connect) mine "$* (hangs)"; exec sleep 600;; esac; fi
case "$1" in
  get-state) mine "$*"; if [ -f "$D/adb-down" ]; then echo offline; exit 1; fi; echo device; exit 0;;
  connect) [ -z "${FAKE_ADB_STAY_DOWN:-}" ] && rm -f "$D/adb-down";;
  shell)
    n=$(( $(cat "$D/n.fix1" 2>/dev/null || echo 0) + 1 )); echo $n > "$D/n.fix1"
    [ -n "${FAKE_ADB_DROP_AT:-}" ] && [ "$n" -eq "$FAKE_ADB_DROP_AT" ] && touch "$D/adb-down"
    if [ -f "$D/adb-down" ]; then mine "$* (adb down)"; echo "error: device offline" >&2; exit 1; fi
    c="${*:2}"
    case "$c" in
      "am start -n org.prism.projector/.InputsHook --ei pick "*)
        [ -n "${FAKE_SLOW_PICK:-}" ] && sleep "$FAKE_SLOW_PICK";;
      "input keyevent KEYCODE_MENU")
        cold=$(get cold); top=$(get top)
        bash "$REAL" "${args[@]}"; rc=$?
        if [ -n "${FAKE_READ_WRITE:-}" ] && [ ! -f "$D/rw-done" ]; then touch "$D/rw-done"
          plog "write global hdmi_control_keyevent=1 result=ok read=1"; fi
        [ -n "${FAKE_COLD_FOCUS:-}" ] && [ "$cold" = 1 ] && [ "$top" = livetv ] && echo "$FAKE_COLD_FOCUS" > "$D/focus"
        exit $rc;;
      "input keyevent KEYCODE_BACK")
        scr=$(get screen)
        bash "$REAL" "${args[@]}"; rc=$?
        [ -n "${FAKE_SETTINGS_BACK_FOCUS:-}" ] && [ "$scr" = settings ] && echo "$FAKE_SETTINGS_BACK_FOCUS" > "$D/focus"
        exit $rc;;
    esac;;
esac
bash "$REAL" "${args[@]}"; rc=$?
if [ "$1" = shell ] && [ -n "${FAKE_ADB_HANG_ON:-}" ]; then case "$*" in *"$FAKE_ADB_HANG_ON"*) touch "$D/adb-hung";; esac; fi
if [ "$1" = shell ] && [ -n "${FAKE_ADB_DROP_ON:-}" ] && [ ! -f "$D/dropped-once" ]; then
  case "$*" in *"$FAKE_ADB_DROP_ON"*)
    touch "$D/dropped-once" "$D/adb-down"
    echo "12-18 20:00:00.000  1000  1000 I MonitorService: temperature info: AT+Temperature#NtcCw1:70,NtcDmd1:50,NtcRedLaser1:45,NtcGreenLaser1:45,NtcBlueLaser1:45,NtcEnv1:35" >> "$D/log";;
  esac
fi
exit $rc
