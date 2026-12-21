#!/bin/bash
# Take the README screenshots (docs/screenshots/, 1280 wide) of Prism's release screens, in English.
#
# Usage: bash tools/doc-screenshots.sh          take the shots (open Prism Home with the remote first)
#        bash tools/doc-screenshots.sh --dry    print every adb command, touch nothing (no adb, no lock)
#
# What it never does: the HOME or POWER key, a settings value change, brightness / keystone / focus. Screens are opened
# only with `am start` on Prism's exported activities, the intents Prism handles, or (test builds, ro.debuggable=1)
# its *Hook test aliases (HookGate: on a release build they close at once, so those shots are skipped there). Inside
# a screen only Up/Down/Left/Right and Back, plus OK on two rows that write nothing, each checked to have the focus
# first (Files' "Local storage" tile, Help's first question).
# Only Prism is shown, so only Prism is switched to English (per-app language), and put back to its previous
# per-app value at the end, also on Ctrl-C.
#
# Shots (README gallery):
#   prism-first-setup-language  .SetupHook dry run, Language step (test build; nothing is written: OK is never pressed)
#   prism-first-setup-done      .SetupHook dry run, Done step ("You're all set"; Continue is never pressed)
#   prism-home                  .HomeActivity
#   prism-settings-menu         .MainActivity over Home
#   prism-inputs-bar            VIEW_INPUTS to .InputsBar over Home (OK, which would switch input, is never pressed)
#   prism-power-menu            .PowerMenuHook with read=true over Home (read-only: power_state is not written)
#   prism-software-update       .AboutUpdateHook over Home (opening makes no request; skipped when a download exists)
#   prism-help-answer           .TileHelpActivity, OK on the first question (answer page with its animation)
#   prism-files                 .FilesActivity, OK on "Local storage"
#   prism-video-player          VIEW file Movies/chroma-test.mp4 to .VideoPlayerActivity (test kit file)
#   prism-photo-viewer          VIEW file Pictures/plain.png to .PhotoViewerActivity (test kit file)
# Not taken: Settings > Network and About (Wi-Fi name, IP and MAC addresses, serial number), LiveTV / HDMI pictures
# (video layer: screencap is black there, those would need the camera), the Setup Network step (Wi-Fi names).
# A shot that comes back black or empty is not written: the old file of that name stays.
# The two first-setup shots close the setup screen with --activity-clear-task on Prism's task (never a force-stop,
# which would also cancel Prism's daily update-check job and stop a running shutdown timer).
. "$(dirname "$0")/config.sh"; cd "$CHROMA_REPO" || exit 1
DRY=0; [ "$1" = --dry ] && DRY=1
exec 3>&2       # --dry prints the commands here, also where a call's own output is thrown away
M=org.prism.projector
OUT=docs/screenshots
RAW=$CHROMA_DATA/shots/raw-$(date +%Y%m%d-%H%M%S)
SD=/storage/emulated/0
VIDEO=${DOC_VIDEO:-Movies/chroma-test.mp4}
PHOTO=${DOC_PHOTO:-Pictures/plain.png}
RES=tools/aosp/device/chroma/apps/Prism/res/values
str() { sed -n "s:.*<string name=\"$2\">\(.*\)</string>.*:\1:p" "$RES/$1" | head -1; }
T_LOCAL=$(str strings_media.xml media_local_storage)
T_Q1=$(str strings_about.xml about_help_q1)

# ---------------------------------------------------------------------------------------------------- progress bar
N=15; i=0
line() {
    local cols w f k b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((k = 0; k < w; k++)); do [ $k -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
step() { i=$((i + 1)); [ $i -gt $N ] && i=$N; line $((i * 100 / N)) "$1"; }
say() { printf '\r\033[K%s\n' "$*"; line $((i * 100 / N)) "${LAST:-}"; }     # a kept line above the bar
wait_s() { [ $DRY = 1 ] || perl -e "select(undef,undef,undef,$1)"; }

# ---------------------------------------------------------------------------------------------------- adb
# S: a command with effects. Q FAKE: a read (in --dry it prints the command and answers FAKE).
S() {
    if [ $DRY = 1 ]; then printf '\r\033[K  adb shell %s\n' "$*" >&3; return 0; fi
    timeout 20 "$ADB" -s "$CHROMA_SERIAL" shell "$@"
}
Q() {
    local fake=$1; shift
    if [ $DRY = 1 ]; then printf '\r\033[K  adb shell %s    # read, dry answer: %s\n' "$*" "${fake:-(empty)}" >&3; printf '%s' "$fake"; return 0; fi
    timeout 20 "$ADB" -s "$CHROMA_SERIAL" shell "$@" 2>/dev/null | tr -d '\r'
}
key() {   # only the arrows and Back; OK goes through ok_on
    case $1 in DPAD_UP|DPAD_DOWN|DPAD_LEFT|DPAD_RIGHT|BACK) S input keyevent "KEYCODE_$1" >/dev/null 2>&1;;
        *) echo; echo "refused key $1"; exit 3;; esac
    wait_s 0.6
}
top() { Q "mResumedActivity: $M/.HomeActivity" dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'; }
# focused_has TEXT: the focused view (uiautomator) holds a text equal to TEXT
focused_has() {
    local x
    x=$(Q "focused: $1" "uiautomator dump /sdcard/docshots-ui.xml >/dev/null 2>&1; cat /sdcard/docshots-ui.xml; rm -f /sdcard/docshots-ui.xml")
    [ $DRY = 1 ] && return 0
    printf '%s' "$x" | python3 -I -c '
import sys, xml.etree.ElementTree as ET
want = sys.argv[1]
try: root = ET.fromstring(sys.stdin.read().strip())
except Exception: sys.exit(1)
foc = [n for n in root.iter("node") if n.get("focused") == "true"]
sys.exit(0 if foc and any(m.get("text") == want for m in foc[-1].iter("node")) else 1)' "$1"
}
ok_on() {   # ok_on TEXT: OK only when the focused row is TEXT (a row that writes nothing)
    focused_has "$1" || return 1
    S input keyevent KEYCODE_DPAD_CENTER >/dev/null 2>&1; return 0
}
close_while() {   # close_while NAME...: Back (at most 5) while the top activity is one of Prism's NAMEs (alias or target)
    local k t n hit
    [ $DRY = 1 ] && { key BACK; return; }
    for ((k = 0; k < 5; k++)); do
        t=$(top); hit=0
        for n in "$@"; do case "$t" in *"$M/.$n "*|*"$M/.$n}"*) hit=1;; esac; done
        [ $hit = 1 ] || return 0
        key BACK
    done
}
shot() {   # shot NAME [WAIT]: screencap to $RAW/NAME.png, kept only when it is not black / empty
    local f=$RAW/$1.png sz
    wait_s "${2:-3}"
    S screencap -p /sdcard/docshot.png >/dev/null 2>&1
    if [ $DRY = 1 ]; then printf '\r\033[K  adb pull /sdcard/docshot.png %s\n' "$f" >&3; S rm -f /sdcard/docshot.png; return; fi
    timeout 30 "$ADB" -s "$CHROMA_SERIAL" pull -q /sdcard/docshot.png "$f" >/dev/null 2>&1
    S rm -f /sdcard/docshot.png
    sz=$(stat -f %z "$f" 2>/dev/null || stat -c %s "$f" 2>/dev/null || echo 0)
    if [ "${sz:-0}" -lt 40000 ]; then           # a black 1920x1080 PNG is a few KB
        rm -f "$f"; SKIPPED="$SKIPPED $1(black)"
    else TAKEN="$TAKEN $1"; fi
}
skip() { SKIPPED="$SKIPPED $1($2)"; }
home() { S am start -n $M/.HomeActivity >/dev/null 2>&1; wait_s 2; }

# ---------------------------------------------------------------------------------------------------- start
LOCKED=0; LOC_SET=0; PREV_LOC=; TAKEN=; SKIPPED=
finish() {
    if [ $LOC_SET = 1 ]; then
        S cmd locale set-app-locales $M --locales "'$PREV_LOC'" >/dev/null 2>&1
        home
    fi
    [ $LOCKED = 1 ] && sh tools/device-lock.sh release docshots >/dev/null
}
trap finish EXIT
trap 'echo; echo "Stopped."; exit 130' INT TERM

if [ $DRY = 1 ]; then echo "Dry run: adb commands only, nothing is sent."
else sh tools/device-lock.sh take docshots || exit 1; LOCKED=1; mkdir -p "$RAW" "$OUT"; fi

step "Checking the projector"
case "$(Q 'mWakefulness=Awake' dumpsys power | grep -m1 mWakefulness=)" in *Awake*) ;; *)
    echo; echo "The projector is not awake (standby). Wake it (voice or remote), open Prism Home, run again."; exit 1;; esac
case "$(top)" in *"$M/"*|*com.spocky.projengmenu*) ;; *)
    echo; echo "Something else is on screen: $(top)"; echo "Open Prism Home with the remote first. No screenshots taken."; exit 1;; esac
DBG=$(Q 1 getprop ro.debuggable)
[ "$DBG" = 1 ] || say "Release build (ro.debuggable=$DBG): the test-hook shots (first setup, power menu, software update) are skipped."
PREV_LOC=$(Q 'Locales for org.prism.projector for user 0 are []' cmd locale get-app-locales $M | sed -n 's/.*are \[\(.*\)\].*/\1/p')
if [ $DRY = 0 ] && ! Q '' cmd locale get-app-locales $M | grep -q 'are \['; then
    echo; echo "Cannot read Prism's per-app language. Nothing changed."; exit 1
fi
# Services a force-stop or a screen change could disturb; only informative now (no force-stop is ever used)
BUSY=$(Q '' dumpsys activity services $M | grep -oE '(ShutdownTimerService|MusicService|OtaDownloadService|FileCopyService)' | sort -u | tr '\n' ' ')
[ -n "$BUSY" ] && say "Running in Prism: $BUSY(left alone)."

step "Prism in English (was: ${PREV_LOC:-system language})"
S cmd locale set-app-locales $M --locales en-US >/dev/null 2>&1; LOC_SET=1
wait_s 2

# --- first setup (test hook, dry run: prism_setup_* stay in Prism's own prefs, nothing else is written) ----------------
step "First setup: Language"
if [ "$DBG" = 1 ]; then
    S am start --activity-clear-task -n $M/.SetupHook --ez dry_run true --ez dry_reset true --es dry_step language >/dev/null 2>&1
    shot prism-first-setup-language 4
    step "First setup: Done"
    S am start --activity-clear-task -n $M/.SetupHook --ez dry_run true --ez dry_reset true --es dry_step done >/dev/null 2>&1
    shot prism-first-setup-done 4
else skip prism-first-setup-language release; skip prism-first-setup-done release; step "First setup skipped"; fi

# --- Home and what opens over it -----------------------------------------------------------------------------------
step "Home"
home; shot prism-home 3
step "Settings menu"
# clear-task: Prism's default task (where the setup dry run, if any, still waits) restarts with only the menu
S am start --activity-clear-task -n $M/.MainActivity >/dev/null 2>&1
shot prism-settings-menu 2
close_while MainActivity
step "HDMI inputs bar"
home
S am start -a com.android.tv.action.VIEW_INPUTS -n $M/.InputsBar >/dev/null 2>&1
shot prism-inputs-bar 2
close_while InputsBar InputsActivity
step "Power menu (read-only)"
if [ "$DBG" = 1 ]; then
    home
    S am start -n $M/.PowerMenuHook --ez read true >/dev/null 2>&1
    shot prism-power-menu 2
    close_while PowerMenuHook PowerMenuActivity
else skip prism-power-menu release; fi
step "Software update"
if [ "$DBG" = 1 ]; then
    # With a download present the screen itself may ask the helper to stage it: then no shot. su is userdebug-only.
    OTA=$(Q 'END' "su 0 sh -c 'ls -A /data/chroma/ota/incoming 2>/dev/null; echo END'")
    OTAP=$(Q '' getprop sys.chroma.ota)
    if [ "$OTA" = END ] && { [ -z "$OTAP" ] || [ "$OTAP" = idle ]; }; then
        home
        S am start --activity-clear-task -n $M/.AboutUpdateHook >/dev/null 2>&1
        shot prism-software-update 3
        close_while AboutUpdateHook AboutUpdateActivity
    else skip prism-software-update "update files present or state unreadable"; fi
else skip prism-software-update release; fi

# --- Help answer -----------------------------------------------------------------------------------------------------
step "Help answer"
S am start --activity-clear-task -n $M/.TileHelpActivity >/dev/null 2>&1
wait_s 2; key DPAD_RIGHT
if ok_on "$T_Q1"; then shot prism-help-answer 5; else skip prism-help-answer "first question not focused"; fi
close_while TileHelpActivity

# --- Files and the players -------------------------------------------------------------------------------------------
step "Files"
S am start --activity-clear-task -n $M/.FilesActivity >/dev/null 2>&1
wait_s 3
if ok_on "$T_LOCAL"; then shot prism-files 3; else skip prism-files "Local storage not focused"; fi
close_while FilesActivity PhotoAlbumsActivity
step "Video player"
if [ -n "$(Q "$SD/$VIDEO" ls "'$SD/$VIDEO'")" ]; then
    S am start --activity-clear-task -a android.intent.action.VIEW -t video/mp4 -d "file://$SD/$VIDEO" -n $M/.VideoPlayerActivity >/dev/null 2>&1
    wait_s 4; key DPAD_UP                       # Up shows the control bar (and closes the playlist strip)
    shot prism-video-player 1
    close_while VideoPlayerActivity
else skip prism-video-player "no $VIDEO on the projector"; fi
step "Photo viewer"
if [ -n "$(Q "$SD/$PHOTO" ls "'$SD/$PHOTO'")" ]; then
    S am start --activity-clear-task -a android.intent.action.VIEW -t image/png -d "file://$SD/$PHOTO" -n $M/.PhotoViewerActivity >/dev/null 2>&1
    shot prism-photo-viewer 3
    close_while PhotoViewerActivity
else skip prism-photo-viewer "no $PHOTO on the projector"; fi

# --- back to how it was ------------------------------------------------------------------------------------------------
step "Prism's language back to: ${PREV_LOC:-system language}"
S cmd locale set-app-locales $M --locales "'$PREV_LOC'" >/dev/null 2>&1; LOC_SET=0
home
case "$(Q '' dumpsys activity activities | grep -m1 -o "$M/.SetupActivity")" in ?*) say "Note: a setup dry-run screen is still in a background task (harmless; gone at the next restart).";; esac
[ $LOCKED = 1 ] && { sh tools/device-lock.sh release docshots >/dev/null; LOCKED=0; }

step "Writing $OUT (1280 wide)"
if [ $DRY = 0 ]; then
    for f in "$RAW"/*.png; do [ -f "$f" ] && sips -Z 1280 "$f" --out "$OUT/$(basename "$f")" >/dev/null; done
fi
i=$N; line 100 "Done: $(echo $TAKEN | wc -w | tr -d ' ') shots written to $OUT"; echo
[ -n "$TAKEN" ] && echo "Written:$TAKEN"
[ -n "$SKIPPED" ] && echo "Not taken (old file kept):$SKIPPED"
echo "Raw shots: $RAW"
