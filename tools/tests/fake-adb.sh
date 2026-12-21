#!/bin/bash
# Fake adb for tools/tests/test_post_install_check.py: answers the shell commands of tools/post-install-check.sh
# from state files in $FAKE_DIR and logs every call to $FAKE_DIR/calls.log. Knobs (env): FAKE_HOT_AT=N (the Nth
# logcat call and later report NtcCw1 at 70), FAKE_AIPQ=value, FAKE_NOTOP=1 (MENU opens no Prism panel),
# FAKE_NO_DATE=1 (`date +%s` prints nothing), FAKE_TOP=prism-image (default: MENU opens Prism's HDMI menu, ImageActivity over a paused LiveTV, log line `hdmi menu
# shown`) | prism-other (another Prism activity, no log line) | livetv-stopped (the panel, LiveTV stopped under it), FAKE_PM_EXTRA=pkg (one more installed package),
# FAKE_SAW=default|default-nogrant (SYSTEM_ALERT_WINDOW appop left at default, with/without the granted permission),
# FAKE_BOOTANIM_SIZE=N (size of /system/media/bootanimation.zip; default: the Prism prebuilt's).
D=${FAKE_DIR:?}; mkdir -p "$D"
[ "$1" = -s ] && shift 2
echo "$*" >> "$D/calls.log"
case "$1" in
  connect|devices) echo "connected"; exit 0;;
  exec-out) printf '\x89PNG\r\n\x1a\nfake'; exit 0;;
  logcat)
    case "$*" in *" -T "*)      # N5: the lines since MENU
      [ "$(cat "$D/top" 2>/dev/null)" = prism ] && [ "${FAKE_TOP:-prism-image}" != prism-other ] \
        && echo "12-18 20:00:01.000  4321  4321 I Prism   : hdmi menu shown source=7 rows=IMAGE_MODE,LIGHT_MODE,AUDIO_MODE,THREE_D,THREE_D_SYNC,HDMI20,CEC,HDR,KEYSTONE,FOCUS,ASPECT tv=ok values=3d:0,hdr:0,edid:0,aspect:10,cec:0"
      exit 0;; esac
    n=$(( $(cat "$D/logcat.n" 2>/dev/null || echo 0) + 1 )); echo $n > "$D/logcat.n"
    case "$*" in *"-b crash"*) echo "--------- beginning of crash"; exit 0;; esac
    case "$*" in *"-s ChromaProbe"*) echo "ChromaProbe: Prism file access allowed"; exit 0;; esac
    cw=62; [ -n "${FAKE_HOT_AT:-}" ] && [ $n -ge "$FAKE_HOT_AT" ] && cw=70
    echo "12-16 20:00:00.000 I/SmcService(1): AT+Temperature#NtcCw1:$cw,NtcBlueLaser1:57,NtcAmbient:40"
    echo "boot setup: not done -> SetupActivity started, input jump skipped"
    echo "setup: not done, SetupActivity enabled"
    echo "home -> prism"
    exit 0;;
  shell) shift;;
  *) exit 0;;
esac
c="$*"
case "$c" in
  "getprop sys.boot_completed") echo 1;;
  "date +%s") [ -z "${FAKE_NO_DATE:-}" ] && echo 1797600000;;
  "getprop ro.build.version.release") echo 13;;
  "getprop ro.debuggable") echo 1;;
  "getprop vendor.mtk.aipq.demoapk.connect") echo "${FAKE_AIPQ:-}";;
  "getprop vendor.mtk.enablebootvideo") echo 0;;
  "getprop ro.config.low_ram") echo false;;
  "getprop init.svc.neuralnetworks_hal_service_gpunn") echo stopped;;
  "cut -d. -f1 /proc/uptime") echo 321;;
  "pidof com.smc.common") echo 1234;;
  "pidof cameraserver") ;;
  "dumpsys activity services com.smc.common") echo "ServiceRecord com.smc.common/.MonitorService";;
  "dumpsys activity services com.smc.android.projectorsettings") echo "ServiceRecord com.smc.android.projectorsettings/.PoweronService";;
  "settings get global fan"*_percent) echo 50;;
  "settings get global prism_setup_starts") echo 0;;
  "settings get global prism_setup_done") echo 1;;
  "settings get global general_language") echo en;;
  "settings get global general_last_channel") cat "$D/lc" 2>/dev/null || echo 5;;
  "settings get secure enabled_accessibility_services") echo null;;
  "settings list global"*) echo "prism_setup_done=1";;
  "dumpsys package org.prism.projector")
    for p in CHANGE_COMPONENT_ENABLED_STATE RECORD_AUDIO ACCESS_FINE_LOCATION POST_NOTIFICATIONS BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
      echo "      android.permission.$p: granted=true"; done
    [ "${FAKE_SAW:-}" = default-nogrant ] || echo "      android.permission.SYSTEM_ALERT_WINDOW: granted=true";;
  "dumpsys package") echo "Setup Wizard: none";;
  "pm list packages")
    printf 'package:org.prism.projector\npackage:com.smc.android.projectorsettings\npackage:com.zeasn.avsself\npackage:com.android.tv\n'
    [ -n "${FAKE_PM_EXTRA:-}" ] && printf 'package:%s\n' "$FAKE_PM_EXTRA" || true;;
  "appops get org.prism.projector SYSTEM_ALERT_WINDOW")
    if [ -n "${FAKE_SAW:-}" ]; then printf 'No operations.\nDefault mode: default\n'; else echo "SYSTEM_ALERT_WINDOW: allow"; fi;;
  "appops get "*) echo "${c##* }: allow";;
  "cmd role get-role-holders"*) echo org.prism.projector;;
  "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
    echo "Activity #0: priority=3 org.prism.projector/.SetupActivity";;
  "cmd package query-activities --brief -a com.android.tv.action.VIEW_INPUTS")
    echo "org.prism.projector/.InputsBar"; echo "com.android.tv/.InputsPanelActivity";;
  "cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    echo "ActivityInfo com.smc.android.projectorsettings/.MainActivity permission=android.permission.HARDWARE_TEST";;
  "cmd package resolve-activity"*) echo "org.prism.projector/.VideoPlayerActivity";;
  "getenforce") echo Permissive;;
  "stat -c %s /system/media/bootanimation.zip"*)
    echo "${FAKE_BOOTANIM_SIZE:-$(wc -c < "$(dirname "$0")/../aosp/device/chroma/prebuilt/bootanimation-prism-13.zip" | tr -d ' ')}";;
  "am start -n org.prism.projector/.InputsHook --ei pick 7"|"am start -n org.prism.projector/.InputsHook --ei pick 7 --ez force true") echo 7 > "$D/lc"; echo livetv > "$D/top"; echo "Starting: Intent";;
  "input keyevent KEYCODE_MENU") [ -z "${FAKE_NOTOP:-}" ] && echo prism > "$D/top";;
  "input keyevent KEYCODE_BACK") echo livetv > "$D/top";;
  "dumpsys activity activities")
    if [ "$(cat "$D/top" 2>/dev/null)" = prism ]; then
      if [ "${FAKE_TOP:-prism-image}" = prism-other ]; then a=org.prism.projector/.HdmiPanelActivity; else a=org.prism.projector/.ImageActivity; fi
      echo "  mResumedActivity: ActivityRecord{1 u0 $a t5}"
      echo "    * Hist  #1: ActivityRecord{1 u0 $a t5}"; echo "      state=RESUMED stopped=false delayedResume=false finishing=false"
      echo "    * Hist  #0: ActivityRecord{2 u0 com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity t3}"
      if [ "${FAKE_TOP:-}" = livetv-stopped ]; then echo "      state=STOPPED stopped=true delayedResume=false finishing=false"
      else echo "      state=PAUSED stopped=false delayedResume=false finishing=false"; fi
    else echo "  mResumedActivity: ActivityRecord{2 u0 com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity t3}"
      echo "    * Hist  #0: ActivityRecord{2 u0 com.mediatek.wwtv.tvcenter/.nav.TurnkeyUiMainActivity t3}"
      echo "      state=RESUMED stopped=false delayedResume=false finishing=false"; fi
    i=0; while [ $i -lt ${FAKE_SETUP_RECORDS:-0} ]; do i=$((i+1)); echo "  * ActivityRecord{a$i u0 org.prism.projector/.SetupActivity t9}"; done;;
  *) ;;
esac
exit 0
