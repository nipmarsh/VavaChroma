#!/bin/bash
# Help animations: takes the screens the storyboards need from the projector (READ ONLY: screens are opened through
# their hooks without extras, or with navigation keys only; nothing is chosen, toggled or moved).
# Never presses HOME and never opens a USB stick (the Files root is taken with the stick's label masked; the stick's
# content for answer a9 is captured by hand only, see TODO.md). Holds tools/device-lock.sh while it runs and ends on
# Prism's input bar (InputsHook pick 7), never on LiveTV.
# Pictures and uiautomator dumps go to $CHROMA_WORK/help-anims/raw (outside the repo). Then: look at every picture,
# update tools/help-anims/masks.json (areas to black out + "reviewed" note), and run tools/help-anims/render.sh.
# One-line progress bar: run it in a Terminal tab.
# usage: tools/help-anims/capture.sh [name ...]        (no argument: every screen below)
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"
chroma_need_ip
A="$ADB -s $CHROMA_SERIAL"
RAW=$CHROMA_WORK/help-anims/raw; mkdir -p "$RAW"
P=org.prism.projector
S() { timeout 20 $A shell "$@"; }
line() {
    local cols w f k b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((k = 0; k < w; k++)); do [ $k -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
wait_s() { perl -e "select(undef,undef,undef,$1)"; }
top() { S dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity; }
shot() {   # name: picture + uiautomator dump (the dump gives the focus rectangles; it stays outside the repo)
    wait_s 2
    # this image's shell prints a linker banner ("Init wrapper sys...") before the picture: keep only the PNG
    timeout 30 $A exec-out screencap -p 2>/dev/null | python3 -c 'import sys; d = sys.stdin.buffer.read(); i = d.find(b"\x89PNG"); sys.stdout.buffer.write(d[i:] if i >= 0 else b"")' > "$RAW/$1.png"
    [ -s "$RAW/$1.png" ] || { echo; echo "No picture for $1 (empty screencap: is something protected playing?)"; exit 1; }
    S uiautomator dump /sdcard/help-ui.xml >/dev/null 2>&1 && timeout 20 $A pull -q /sdcard/help-ui.xml "$RAW/$1.xml" >/dev/null 2>&1
    S rm -f /sdcard/help-ui.xml
}
open_() { S am start -n "$P/$1" >/dev/null 2>&1; }
key() { S input keyevent "$1"; wait_s 1; }

# name | how (read only). Keys: BACK, and one ENTER on General's first row (opens Booting/Shutdown Settings only).
SCREENS="home settings image focus keystone projection audio audio-device audio-sync bluetooth bluetooth-mode
bluetooth-devices general general-booting files settings-toolbox toolbox"
ARGS=("$@")
want() { [ ${#ARGS[@]} -eq 0 ] && return 0; for w in "${ARGS[@]}"; do [ "$w" = "$1" ] && return 0; done; return 1; }
take() {
    case $1 in
        home)        open_ .HomeActivity; wait_s 2; shot home ;;         # by its component: no HOME key
        settings)    open_ .MainActivity; shot settings; key BACK ;;
        image)       open_ .ImageHook; shot image; key BACK ;;
        focus)       open_ .FocusHook; shot focus; key BACK ;;            # no extras: no step is sent
        keystone)    open_ .KeystoneHook; shot keystone; key BACK; key BACK ;;   # no extras: nothing moves; 1st Back only leaves direction mode
        projection)  open_ .ProjectionHook; shot projection; key BACK ;;  # no extras: no mode is set
        audio)       open_ .AudioHook; shot audio; key BACK ;;
        audio-device) open_ .AudioDeviceHook; shot audio-device; key BACK ;;
        audio-sync)  open_ .AudioSyncHook; shot audio-sync; key BACK ;;   # no key: the delay is not moved
        bluetooth)   open_ .BluetoothHook; shot bluetooth; key BACK ;;
        bluetooth-mode) open_ .BluetoothModeHook; shot bluetooth-mode; key BACK ;;
        bluetooth-devices) open_ .BluetoothDevicesHook; wait_s 4; shot bluetooth-devices; key BACK ;;   # names: MASK
        general-booting)                                                   # General opens on Booting/Shutdown
            open_ .GeneralHook; key ENTER; shot general-booting            # Default Boot Channel: no read-only way in
            key BACK; key BACK ;;
        general)     open_ .GeneralHook; shot general; key BACK ;;
        files)       open_ .FilesActivity; shot files; key BACK ;;        # the root only; stick label: MASK
        settings-toolbox) open_ .MainActivity; shot settings-toolbox; key BACK ;;   # 8 rows, Toolbox last (Help a12)
        toolbox)                                                          # with keys: a release build refuses the hooks
            open_ .MainActivity; wait_s 2                                 # 8 rows, Toolbox last: 7 x DOWN, ENTER opens it only
            for k in 1 2 3 4 5 6 7; do key DPAD_DOWN; done
            key ENTER; shot toolbox; key BACK; key BACK ;;                # nothing turned on; the home network address may show
    esac
}

bash tools/device-lock.sh take help-anims
locale_set=0
restore() {
    [ $locale_set = 1 ] || return 0                                   # nothing started: nothing to put back
    S cmd locale set-app-locales $P --locales "$old" >/dev/null 2>&1
    locale_set=0
    S am start -n $P/.InputsHook --ei pick 7 >/dev/null 2>&1          # end on Prism's input bar, never on LiveTV
}
cleanup() { restore; bash tools/device-lock.sh release help-anims >/dev/null; }
trap cleanup EXIT
line 0 "Checking the projector"
case "$(top)" in *org.prism.projector*) ;; *)
    echo; echo "Prism is not on screen (something may be playing): $(top)"; echo "Not capturing."; exit 1;; esac
# Language: the clips are English (user decision 2026-12-15). Per-app locale, put back afterwards.
old=$(S cmd locale get-app-locales $P 2>/dev/null | sed -n 's/.*Locales: *\[\(.*\)\].*/\1/p')
S settings list global > "$RAW/.before-global"; S settings list system > "$RAW/.before-system"; S settings list secure > "$RAW/.before-secure"
S cmd locale set-app-locales $P --locales en-US >/dev/null 2>&1; locale_set=1

n=0; total=0; for s in $SCREENS; do want "$s" && total=$((total + 1)); done
for s in $SCREENS; do
    want "$s" || continue
    line $((n * 100 / total)) "Capturing $s"
    take "$s"
    n=$((n + 1))
done
restore
line 100 "Done: $n screen(s) in $RAW"; echo
# read-only check: no setting changed (time and counters aside)
for t in global system secure; do
    S settings list $t > "$RAW/.after-$t"
    d=$(diff "$RAW/.before-$t" "$RAW/.after-$t" | grep '^[<>]' | sed 's/^[<>] *//; s/=.*//' | sort -u \
        | grep -v -E 'time|_count|elapsed|boot_count|last_')
    [ -n "$d" ] && { echo "WARNING: $t settings changed during the capture (keys only):"; echo "$d"; }
done
echo "Now LOOK at each picture in $RAW, update tools/help-anims/masks.json, then run tools/help-anims/render.sh"
echo "CAPTURE DONE"
