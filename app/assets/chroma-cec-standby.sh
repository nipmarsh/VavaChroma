#!/system/bin/sh
# Chroma watcher, two fixes for the VAVA Chroma's firmware.
# 1. CEC standby. The VAVA Chroma receives the CEC <Standby> that the HDMI source (streaming box, console…)
# broadcasts when it goes to sleep, but ignores it: the projector stays on, showing "no signal". This loop watches the CEC history and
# puts the projector to sleep (KEYCODE_SLEEP: Android's own sleep, no confirmation dialog) when a <Standby> arrives
# while the HDMI input is on screen. (Root cause: HdmiControlService.standby() is emptied in services.jar; with the
# root install's patched services.jar mounted, Android handles <Standby> itself and this part is skipped.)
# 2. Custom light. At every power-on VAVA's PoweronService forces light_model=1 (Standard) and the Standard laser
# currents. The script records the light mode while the projector is in use and, once that reset is seen after boot
# or wake, puts a Custom choice back: settings (light_model=2, light_brightness=level) and currents (Chroma
# Toolbox's LightRestore).
# Runs as the shell user, started through ADB by Chroma Toolbox at boot, or as root by the root install's init
# service (root/chroma.rc).
#   sh chroma-cec-standby.sh          start (does nothing if already running)
#   sh chroma-cec-standby.sh stop     stop
#   sh chroma-cec-standby.sh status   exit code 0 if running
# Log: logcat -s ChromaCec
TAG=ChromaCec
PIDFILE=/data/local/tmp/chroma-cec-standby.pid
LIGHT=/data/local/tmp/chroma-light   # "light_model level" last chosen by the user

running() {
    [ -f "$PIDFILE" ] || return 1
    p=$(cat "$PIDFILE")
    [ -n "$p" ] && [ "$p" != "$$" ] && grep -q chroma-cec-standby "/proc/$p/cmdline" 2>/dev/null
}

if [ "${1:-}" = status ]; then
    running
    exit
fi
if [ "${1:-}" = stop ]; then
    if running; then
        kill "$(cat "$PIDFILE")" || exit 1   # a root watcher (root install) cannot be stopped from here
        log -t $TAG "stopped"
    fi
    rm -f "$PIDFILE"
    exit 0
fi
if running; then
    echo "already running (pid $(cat "$PIDFILE"))"
    exit 0
fi
echo $$ > "$PIDFILE"
# Started as root: the files stay the shell user's, for Chroma Toolbox's own start if the root install is removed
own() { [ "$(id -u)" = 0 ] && chown 2000:2000 "$@" 2>/dev/null; }
own "$PIDFILE"

last_standby() { dumpsys hdmi_control | grep '\[R\].*<Standby>' | tail -n 1; }

awake() { dumpsys power | grep -q 'mWakefulness=Awake'; }

# Remembers the user's light mode (settings is a Java tool: every 10 s only)
record_light() {
    now="$(settings get global light_model) $(settings get global light_brightness_customer)"
    case "$now" in [12]\ [0-9]*) ;; *) return ;; esac
    [ "$now" = "$(cat "$LIGHT" 2>/dev/null)" ] || { echo "$now" > "$LIGHT"; own "$LIGHT"; log -t $TAG "light: $now"; }
}

saved_custom() { set -- $(cat "$LIGHT" 2>/dev/null); [ "${1:-}" = 2 ] && [ -n "${2:-}" ]; }

# After VAVA's power-on reset: back to Custom if that was the user's choice
restore_light() {
    saved_custom || return 0
    set -- $(cat "$LIGHT")
    [ "$(settings get global light_model)" = 1 ] || return 0
    settings put global light_model 2
    settings put global light_brightness "$2"
    am broadcast -f 0x10000000 -n org.vavachroma.toolbox/.LightRestore --ei level "$2" >/dev/null
    log -t $TAG "light: Custom $2 restored"
}

cec=1
if grep -q ' /system/framework/services.jar ' /proc/mounts; then cec=0; fi
last=$(last_standby)
log -t $TAG "started (pid $$, uid $(id -u), CEC watch $([ $cec = 1 ] && echo on || echo 'off: patched services.jar'))"
# After boot or wake, up to 60 s (30 loops of 2 s) to see VAVA's PoweronService reset the light to Standard:
# Custom is put back once Standard has been seen 3 times in a row (VAVA sends its currents just after the setting).
# The user's choice is recorded only after that window.
SETTLE=30
settle=$SETTLE
seen=0
tick=0
was_awake=1
while true; do
    sleep 2
    if awake; then
        [ $was_awake = 1 ] || { settle=$SETTLE; seen=0; log -t $TAG "wake"; }
        was_awake=1
        if [ $settle -gt 0 ]; then
            settle=$((settle - 1))
            if ! saved_custom; then
                settle=0
            elif [ "$(settings get global light_model)" = 1 ]; then
                seen=$((seen + 1))
                [ $seen -ge 3 ] && { restore_light; settle=0; }
            else
                seen=0
            fi
        else
            tick=$(((tick + 1) % 5))
            [ $tick = 0 ] && record_light
        fi
    else
        was_awake=0
    fi
    [ $cec = 1 ] || continue
    cur=$(last_standby)
    [ -n "$cur" ] && [ "$cur" != "$last" ] || continue
    last=$cur
    log -t $TAG "received: $cur"
    if ! dumpsys power | grep -q 'mWakefulness=Awake'; then
        log -t $TAG "already asleep: nothing to do"
    elif ! dumpsys window windows | grep 'mCurrentFocus' | grep -q 'com.mediatek.wwtv.tvcenter'; then
        log -t $TAG "HDMI input not on screen: the projector stays on"
    else
        log -t $TAG "HDMI source in standby: sleep"
        input keyevent KEYCODE_SLEEP
    fi
done
