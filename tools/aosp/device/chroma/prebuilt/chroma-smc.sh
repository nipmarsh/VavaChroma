#!/system/bin/sh
# VAVA's Android 9 system_server starts com.smc.common/.service.SmcService early; that service registers
# "SmcService", which the fan app's MonitorService needs. Android 13 has no such step, and the persistent
# app restarts MonitorService first, which then crashes. So: keep MonitorService off, start SmcService,
# wait until it is registered, then turn MonitorService back on and start it.
P=com.smc.common; M=$P/.service.MonitorService
L=/data/chroma/a16log/smc.log
mkdir -p /data/chroma/a16log
log() { echo "$(date '+%F %T') $*" >> $L; /system/bin/log -t ChromaSmc "$*"; }
i=0; until service check package | grep -q ": found"; do i=$((i+1)); [ $i -gt 150 ] && { log "no package manager"; exit 1; }; sleep 2; done
# No component change (pm disable/enable) before the window manager is in place. Turning a component on or off
# sends "package changed", and ActivityManager then asks ActivityTaskManager to close the package's screens; until
# system_server has handed ActivityTaskManager its window manager that call hits a null and system_server dies
# ("FATAL EXCEPTION IN SYSTEM PROCESS: PackageManager", RootWindowContainer.finishDisabledPackageActivities, seen
# 2026-12-18; repeated on slower OTA boots). system_server registers the "window" service and a few lines later
# gives it to ActivityTaskManager, so: wait for "window", then 2 s more. The disable is best effort: ActivityManager's
# systemReady (which starts the persistent app that would restart MonitorService) can come within a few seconds of
# the window manager, so on a fast boot MonitorService may start, crash without SmcService and only then be turned
# off. That is no worse than before this wait; the end state is the same (enabled and started once SmcService runs).
# MonitorService being off is kept by PackageManager across boots, so every way out of this script once the package
# manager is up turns it back on (even the no-window-manager exit: after 300 s without one, the fan monitor matters
# more; turning on a component that is already on sends nothing).
i=0; until service check window | grep -q ": found"; do i=$((i+1)); [ $i -gt 150 ] && { log "no window manager"; pm enable $M >> $L 2>&1; exit 1; }; sleep 2; done
sleep 2
# Nor before the power manager's own start is over: until then a package change (or a failed service start) and the
# power manager wait for each other's lock and Android 16 hangs on the animation, without temperatures (2026-12-22,
# twice). The dump needs the power manager's lock, so mSystemReady=true in it means that step is done.
i=0; until dumpsys -t 5 power 2>/dev/null | grep -q "mSystemReady=true"; do i=$((i+1)); [ $i -gt 60 ] && { log "power manager not ready"; break; }; sleep 1; done
# init starts this script again in the same boot when the boot animation restarts (after a system_server crash).
# Once SmcService is up or the boot is complete, MonitorService is not turned off again; it is turned on instead,
# in case an earlier run was cut short while it was off.
if [ "$(getprop sys.boot_completed)" = 1 ] || service check SmcService | grep -q ": found"; then
  log "rerun: SmcService up or boot completed, MonitorService not disabled, enabled"
  pm enable $M >> $L 2>&1
else
  pm disable $M >> $L 2>&1
fi
# >>> timeouts
# The projector must never sleep: standby sends the fans to 100% (controller cooldown). Only a screensaver
# (dream) may start. Global customer_screen_saver_timer is the Timed Screensaver choice (VAVA's, also Prism's):
# 1..4 = 1, 2, 5, 10 minutes; anything else (unset, 0 = Close, odd) = never, as before.
# Timed: stay_on_while_plugged_in=7 makes Android 13's PowerManagerService keep the screen on for good
# (mStayOn, the fake AC is always "plugged"): no timeout, so no dream either. It is set to 0 only once a dream
# is armed: screensaver_enabled=1 with an installed dream, screensaver_activate_on_sleep=1 (the timeout then
# starts the dream instead of dozing/sleeping; this image had 0 and is undocked), sleep_timeout=-1 (the dream
# never ends in sleep), attentive_timeout=-1. A key ends the dream as user activity, so the screen stays on.
# No installed dream: never, as before. Second line of defence: the framework patch (PowerManagerService,
# chromaBedTimeLocked) never dozes or sleeps on a timeout, even if the dream is later turned off or crashes.
# An image without that patch (no ro.chroma.timeout_guard=1) keeps never-sleep whatever the choice.
G=$(getprop ro.chroma.timeout_guard)
T=$(settings get global customer_screen_saver_timer)
case "$T" in 1) MS=60000;; 2) MS=120000;; 3) MS=300000;; 4) MS=600000;; *) MS=;; esac
D=; DS=
if [ -n "$MS" ] && [ "$G" != 1 ]; then
  log "timed screensaver $T chosen but this image has no timeout guard: never sleep"; MS=
fi
if [ -n "$MS" ]; then
  for c in "$(settings get secure screensaver_components)" "$(settings get secure screensaver_default_component)"; do
    c=${c%%,*}
    case "$c" in
      */*) [ -n "$(pm path "${c%%/*}" 2>/dev/null)" ] && { D=$c; break; };;
    esac
    DS=default
  done
fi
if [ -n "$D" ]; then
  if [ "$DS" = default ]; then settings put secure screensaver_components "$D"; fi
  settings put secure screensaver_enabled 1
  settings put secure screensaver_activate_on_sleep 1
  settings put secure sleep_timeout -1
  settings put secure attentive_timeout -1
  # a timed value TvSettings' Daydream list may have stored is kept, anything else follows the choice
  case "$(settings get system screen_off_timeout)" in 60000|120000|300000|600000) ;;
    *) settings put system screen_off_timeout $MS;; esac
  settings put global stay_on_while_plugged_in 0
  log "timed screensaver $T: dream $D after $(settings get system screen_off_timeout) ms"
else
  settings put global stay_on_while_plugged_in 7
  settings put system screen_off_timeout 2147483647
  settings put secure sleep_timeout -1
  settings put secure attentive_timeout -1
  settings put secure screensaver_enabled 0
  if [ -n "$MS" ]; then log "timed screensaver $T chosen but no dream installed: never sleep"; fi
fi
# <<< timeouts
for n in 1 2 3 4 5; do [ "$(settings get global fan${n}_percent 2>/dev/null)" = null ] && settings put global fan${n}_percent 50; done
i=0
until service check SmcService | grep -q ": found"; do
  i=$((i+1)); [ $i -gt 150 ] && { log "SmcService still missing after 300 s"; pm enable $M >> $L 2>&1
                   am startservice --user 0 -n $M >> $L 2>&1; log "MonitorService started without SmcService"; exit 1; }
  # Not before Android starts apps (SystemUI is the first; after 60 s without it, try anyway). Earlier the call always
  # fails, and on 16 its clean-up can deadlock with the power manager's start: no start, no temperatures (2026-12-22).
  { [ -n "$(pidof com.android.systemui)" ] || [ $i -gt 30 ]; } && am startservice --user 0 -n $P/.service.SmcService >> $L 2>&1
  sleep 2
done
log "SmcService found (try $i)"
pm enable $M >> $L 2>&1
am startservice --user 0 -n $M >> $L 2>&1
log "MonitorService started"
# Android 9 also started ProjectorSettings' PoweronService at every boot: HDMI hot-plug and CEC
# settings, power_state=0, laser currents, LED light mode, picture refresh rate, GPIOs 797/788.
# On v4 a power-key restart after VAVA's shutdown had no image; this is the missing start step.
# it is not available before the end of startup (it reported "not found" when started earlier)
i=0; until [ "$(getprop sys.boot_completed)" = 1 ]; do i=$((i+1)); [ $i -gt 150 ] && break; sleep 2; done
# boot_completed can come before the package manager resolves it ("Unable to start service ... not found",
# seen on v9 2026-12-17): retry until it really runs, and log the real result.
PON=com.smc.android.projectorsettings/.PoweronService
i=0
until dumpsys activity services $PON 2>/dev/null | grep -q ServiceRecord; do
  i=$((i+1)); [ $i -gt 30 ] && break
  am startservice --user 0 -n $PON >> $L 2>&1
  sleep 2
done
if dumpsys activity services $PON 2>/dev/null | grep -q ServiceRecord; then log "PoweronService running (try $i)"
else log "PoweronService NOT running after $i tries"; fi
# AutoPair pairs the VAVA remote; make sure it was not left disabled (it was, while it crashed before the Bluetooth fix).
pm enable com.mediatek.autopair >> $L 2>&1
# Wi-Fi on after a data wipe, as on Android 9 (Android 13 starts with it off). VAVA's setup wizard
# never turns it on itself: its Wi-Fi page listed nothing. Once only, so a user's "off" is kept.
if [ "$(settings get global chroma_wifi_default_done)" != 1 ]; then
    i=0; until service check wifi | grep -q ": found"; do i=$((i+1)); [ $i -gt 60 ] && break; sleep 2; done
    cmd wifi set-wifi-enabled enabled >> $L 2>&1 && settings put global chroma_wifi_default_done 1
    log "Wi-Fi turned on (first start)"
fi
# Store changes, done last so they never delay the fan monitor above.
# Aurora Store and its mouse pointer (MATVT) were removed in v5: drop leftovers from earlier builds
# (copies updated into /data, and the pointer's accessibility service entry).
for p in com.aurora.store io.github.virresh.matvt.chroma io.github.virresh.matvt; do pm path $p >/dev/null 2>&1 && pm uninstall $p >> $L 2>&1; done
a=$(settings get secure enabled_accessibility_services)
case "$a" in *matvt*)
    a=$(echo "$a" | tr ':' '\n' | grep -v matvt | paste -sd: -)
    if [ -n "$a" ]; then settings put secure enabled_accessibility_services "$a"
    else settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0; fi ;;
esac
settings delete global chroma_pointer_set >/dev/null 2>&1

# VAVA home screen "Installed Software": it keeps its own app list and shows nothing once
# one listed app is gone. Drop removed apps, and add store apps installed while it was not running.
DB=/data/data/com.appo.launcher6/databases/appitems.db
if [ -f $DB ]; then
    for p in $(sqlite3 $DB "select distinct packageName from AppDbItem"); do
        pm path $p >/dev/null 2>&1 || sqlite3 $DB "delete from AppDbItem where packageName='$p'"
    done
    for p in cn.zeasn.sunvalley.mtk9669.vstoresubclient $(pm list packages -3 | cut -d: -f2); do
        pm path $p >/dev/null 2>&1 || continue
        [ -n "$(sqlite3 $DB "select 1 from AppDbItem where packageName='$p'")" ] ||
            sqlite3 $DB "insert into AppDbItem(packageName,date) values('$p',0)"
    done
    log "Home screen app list: $(sqlite3 $DB 'select packageName from AppDbItem' | tr '\n' ' ')"
fi
# HDMI-CEC: turning the projector on also turns on the players on its HDMI inputs. Android sends
# "power on" to sources only when the TV wakes from sleep; this projector's "off" is VAVA's full
# shutdown, so every start is a boot and nothing woke them. (Android's powerOnRemoteDevice does
# nothing on a TV: it is for players and soundbars.) Android's own device select does it: for a
# source in standby it sends Power and Power On, then routes to it. Only sources that report standby
# get it, so a player that just turned the projector on itself is left as it is. Android asks every
# source for its power status once a minute; its answers are read from the CEC history.
t0=$(date '+%F %T'); done_la=" "; i=0
while [ $i -lt 75 ]; do
    i=$((i+1)); sleep 2
    D=$(dumpsys hdmi_control 2>/dev/null)
    found=$(echo "$D" | sed -n 's/.*logical_address: 0x0\([1-9a-eA-E]\) device_type: [134] .*/\1/p' | tr a-f A-F | sort -u)
    [ -n "$found" ] || continue
    left=0
    for la in $found; do
        case "$done_la" in *" $la "*) continue;; esac
        st=$(echo "$D" | grep "<Report Power Status> ${la}0:90:" |
             awk -v t="$t0" '{ ts = substr($2, 6) " " $3; if (ts >= t) s = substr($NF, 7, 2) } END { print s }')
        case "$st" in
            01|03) cmd hdmi_control deviceselect $((0x$la)) >> $L 2>&1
                   log "HDMI-CEC: source $la was in standby, turned on"; done_la="$done_la$la ";;
            00|02) done_la="$done_la$la ";;
            *) left=1;;
        esac
    done
    [ $left = 0 ] && break
done
