#!/bin/bash
# Fake adb for tools/tests/test_remote_check.py: answers what `projector-check.sh stage3 remote` asks, keeps the state in
# $FAKE_DIR (top activity, a logcat file that `logcat` tails) and logs every call to $FAKE_DIR/calls.log.
# Knobs (env): FAKE_NO_HOOK=1 (the hook aliases do not exist), FAKE_NO_SETUP=1 (setup hook starts nothing), FAKE_REAL=1 (the
# shell may start the real overlay), FAKE_BROADCAST_SUCCESS=1 (BT_PAIRED alone reaches SUCCESS), FAKE_BT_FLIP=1 (bluetooth_on
# changes during the run), FAKE_AP_DIES=1 (AutoPair gets a new pid), FAKE_NO_REMOTE=1 (no remote bonded, no input device),
# FAKE_RESCAN=1 (a real "remote rescan requested" line), FAKE_AVC=1, FAKE_CRASH=1 (a new crash entry naming our app after the
# run), FAKE_NO_BACK=1 (Back is not taken), FAKE_BAD_PNG=1, FAKE_SETUP_UNDONE=<key> (user_setup_complete | device_provisioned |
# prism_setup_done reads 0), FAKE_SETUP_TOP=1 (setup on screen at the start), FAKE_REAL_BROKEN=1 (real overlay start fails
# for another reason than permission), FAKE_NO_TOP=1 (top activity unreadable), FAKE_INPUT=1 (HID input device present).
# Real formats (verified on the projector): topResumedActivity=ActivityRecord{..}; Bonded devices line with "[  LE  ]"; windows listed twice.
D=${FAKE_DIR:?}; mkdir -p "$D"; touch "$D/log"
[ "$1" = -s ] && shift 2
echo "$*" >> "$D/calls.log"
cnt() { n=$(( $(cat "$D/n.$1" 2>/dev/null || echo 0) + 1 )); echo $n > "$D/n.$1"; echo $n; }
log() { echo "12-16 20:00:00.000  1234  1234 I Prism   : $*" >> "$D/log"; }
top() { echo "$1" > "$D/top"; }
view_of() {
  case ",$1," in *,none,*) echo FAILED;; *,bonded,*) echo SUCCESS;; *,bonding,*) echo PAIRING;; *) echo WAITING;; esac
}
case "$1" in
  connect) echo connected; exit 0;;
  exec-out) if [ -n "${FAKE_BAD_PNG:-}" ]; then printf 'x'; else printf '\x89PNG\r\n\x1a\n'; head -c 3000 /dev/zero; fi; exit 0;;
  logcat)
    case "$*" in *"-c"*) exit 0;; *"-b crash"*) exit 0;; esac
    exec tail -n +1 -f "$D/log";;
  shell) shift;;
  *) exit 0;;
esac
c="$*"
case "$c" in
  "getprop sys.boot_completed") echo 1;;
  "getprop ro.build.type") echo userdebug;;
  "getprop ro.build.fingerprint") echo fake/fp;;
  "pm path org.prism.projector") echo package:/system/app/Prism/Prism.apk;;
  "settings get global bluetooth_on") n=$(cnt bt); if [ -n "${FAKE_BT_FLIP:-}" ] && [ $n -gt 1 ]; then echo 0; else echo 1; fi;;
  "getprop persist.bluetooth.autopair") echo true;;
  "settings get global autopair_status") echo 0;;
  'dumpsys input | grep -c "VAVA Remote"') if [ -n "${FAKE_INPUT:-}" ]; then echo 1; else echo 0; fi;;
  "settings get secure user_setup_complete") [ "${FAKE_SETUP_UNDONE:-}" = user_setup_complete ] && echo 0 || echo 1;;
  "settings get global device_provisioned") [ "${FAKE_SETUP_UNDONE:-}" = device_provisioned ] && echo 0 || echo 1;;
  "settings get global prism_setup_done") [ "${FAKE_SETUP_UNDONE:-}" = prism_setup_done ] && echo 0 || echo 1;;
  "pidof com.mediatek.autopair") n=$(cnt ap); if [ -n "${FAKE_AP_DIES:-}" ] && [ $n -gt 1 ]; then echo 888; else echo 777; fi;;
  "pidof org.prism.projector") echo 4242;;
  "dumpsys bluetooth_manager | grep -i hid"*) echo 1;;
  "dumpsys bluetooth_manager")
    echo "  enabled: true"; echo "  state: ON"
    echo "Bonded devices:"; [ -z "${FAKE_NO_REMOTE:-}" ] && echo "    AA:BB:CC:DD:44:BA [  LE  ] VAVA Remote"; echo "";;
  "dumpsys dropbox") n=$(cnt dropbox)
    echo "2026-12-16 10:00:00 system_app_anr (text, 100 bytes)"
    [ -n "${FAKE_CRASH:-}" ] && [ $n -gt 1 ] && echo "2026-12-16 20:30:00 data_app_crash (text, 900 bytes)" || true;;
  "dumpsys dropbox --print") echo "Process: org.prism.projector"; echo "java.lang.RuntimeException";;
  'dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"')
    [ -n "${FAKE_NO_TOP:-}" ] && exit 0
    t=$(cat "$D/top" 2>/dev/null || { [ -n "${FAKE_SETUP_TOP:-}" ] && echo org.prism.projector/.SetupActivity || echo com.mediatek.wwtv.tvcenter/.LiveTv; })
    echo "  topResumedActivity=ActivityRecord{22f2bb9 u0 $t t809}";;
  "dumpsys window windows")
    n=$(cnt win)
    [ -f "$D/windows.$n" ] && cat "$D/windows.$n" || true
    [ -f "$D/lines.$n" ] && while read -r l; do log "$l"; done < "$D/lines.$n"
    true;;
  "am force-stop org.prism.projector") top com.mediatek.wwtv.tvcenter/.LiveTv;;
  "am start -n org.prism.projector/.InputsHook --ei pick 7"|"am start -n org.prism.projector/.InputsHook --ei pick 7 --ez force true") top com.mediatek.wwtv.tvcenter/.LiveTv; log "inputs hook pick 7";;
  "am start -W -n org.prism.projector/.RemotePairHook"*)
    if [ -n "${FAKE_NO_HOOK:-}" ]; then echo "Error type 3"; echo "Error: Activity class {org.prism.projector/org.prism.projector.RemotePairHook} does not exist."; exit 0; fi
    f=; case "$c" in *"--es fake "*) f=${c##*--es fake };; esac
    log "remote overlay (test) fake=$f"
    IFS=, read -ra evs <<< "$f"; for e in "${evs[@]}"; do [ -n "$e" ] && log "remote fake $e changed=true view=$(view_of "$f")"; done
    echo "$(view_of "$f")" > "$D/view"; log "remote view $(view_of "$f")"; top org.prism.projector/.RemotePairActivity
    echo "Status: ok";;
  "am start -W -n org.prism.projector/.SetupHook"*)
    if [ -n "${FAKE_NO_SETUP:-}" ]; then echo "Error: not started"; exit 0; fi
    log "setup start dry=true action=null"; log "setup step remote (resume)"; top org.prism.projector/.SetupActivity; echo "Status: ok";;
  "am start -W -n org.prism.projector/.RemotePairActivity")
    if [ -n "${FAKE_REAL_BROKEN:-}" ]; then echo "Error: Activity class {org.prism.projector/org.prism.projector.RemotePairActivity} does not exist."; exit 0; fi
    if [ -z "${FAKE_REAL:-}" ]; then echo "java.lang.SecurityException: Permission Denial: starting Intent requires android.permission.BLUETOOTH_PRIVILEGED"; exit 0; fi
    log "remote overlay device=AA:XX:XX:XX:XX:FF"; echo WAITING > "$D/view"; log "remote view WAITING"; top org.prism.projector/.RemotePairActivity; echo "Status: ok";;
  "am broadcast -a com.smc.action.BT_PAIRED")
    if [ -f "$D/top" ] && grep -q RemotePair "$D/top" && [ -z "$(grep -l 'overlay (test)' "$D/log" | head -0)" ]; then
      v=PAIRING; [ -n "${FAKE_BROADCAST_SUCCESS:-}" ] && v=SUCCESS
      log "remote com.smc.action.BT_PAIRED view=$v"; log "remote view $v"
    fi
    echo "Broadcast completed: result=0";;
  "input keyevent KEYCODE_BACK")
    if grep -q RemotePair "$D/top" 2>/dev/null && [ -z "${FAKE_NO_BACK:-}" ]; then log "remote back view=$(cat "$D/view" 2>/dev/null)"; top com.mediatek.wwtv.tvcenter/.LiveTv
    elif grep -q SetupActivity "$D/top" 2>/dev/null; then log "setup show language"; fi;;
  *) ;;
esac
[ -n "${FAKE_RESCAN:-}" ] && [ "$(cnt rescan)" = 3 ] && log "remote rescan requested" || true
[ -n "${FAKE_AVC:-}" ] && [ "$(cnt avc)" = 3 ] && echo "12-16 20:00:00.000  100  100 W auditd  : avc: denied { read } for comm=\"prism.projector\" scontext=u:r:platform_app:s0" >> "$D/log" || true
exit 0
