#!/bin/sh
# Checks compat/hook-livetv.py on VAVA's LiveTV without a full build: decompiles it, applies the hook,
# assembles the changed code again. Prints the hooked methods' remaining Intent code and "HOOK OK" (mask 127:
# source key, TV menu, USB tile, MENU panel screens, MENU opens Prism's HDMI menu).
. "$(dirname "$0")/../config.sh"
chroma_docker
cd "$(dirname "$0")"
bar() { c=$(tput cols); w=$(( c / 2 )); [ $w -lt 10 ] && w=10; f=$(( $1 * w / 100 ))
        t=$(printf '%s' "$2" | cut -c1-$(( c - w - 10 )))
        printf '\r\033[K[%s%s] %3d%%  %s' "$(printf '%*s' $f '' | tr ' ' '#')" "$(printf '%*s' $((w - f)) '' | tr ' ' '.')" $1 "$t"; }
bar 5 "starting"
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp -v "$CHROMA_VENDOR":/apks:ro \
    -v "$PWD/compat":/compat:ro "$CHROMA_DOCKER_IMAGE" bash -c '
set -e
export PATH=/aosp/prebuilts/jdk/jdk11/linux-x86/bin:$PATH
B=/aosp/out/host/linux-x86/bin
a=/apks/LiveTV.apk.orig; [ -f $a ] || a=/apks/LiveTV.apk
cd /tmp; unzip -oq $a "classes*.dex"
h=0
for d in classes*.dex; do
    echo "STEP decompile $d"
    $B/baksmali d $d -o s_$d
    r=$(python3 /compat/hook-livetv.py s_$d); h=$((h | r))
    if [ $r != 0 ]; then echo "STEP assemble $d"; $B/smali a s_$d -o new_$d --api 28; fi
done
grep -n -A12 "startInputsPanel(Landroid/content/Context;)V\|enterAndroidSource(Landroid/app/Activity;)V" s_*/com/mediatek/wwtv/tvcenter/util/BootBroadcastReceiver.smali s_*/com/android/tv/menu/MenuAction.smali | grep -i "VIEW_INPUTS\|setPackage\|chroma"
grep -n -A14 "start_USB()V" s_*/com/mediatek/wwtv/tvcenter/nav/inputpanel/InputsPanelActivity.smali | grep "const-string v[12], \"\|chroma"
sp=$(ls s_*/com/smc/gf/quicksettinglib/proxy/SettingProxy.smali)
grep -n "^.method public lunch\|const-string v[23], \"\|chroma" $sp | grep -A3 "lunch"
echo "GFSettings names left in SettingProxy: $(grep -c gf.setting $sp)"
tk=$(ls s_*/com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali)
sed -n "/^.method public KeyHandler(ILandroid\/view\/KeyEvent;Z)Z/,/^.end method/p" $tk | grep -n "chroma\|getRepeatCount\|QuickSetting\|ImageActivity\|image.start\|0x2\$\|startActivity\|return v"
[ $h = 127 ] && echo "HOOK OK" || echo "HOOK FAILED ($h)"
' > /tmp/chroma-livetv-hook.log 2>&1 &
pid=$!
p=5
while kill -0 $pid 2>/dev/null; do
    s=$(grep -c STEP /tmp/chroma-livetv-hook.log)
    p=$(( 5 + s * 90 / 8 )); [ $p -gt 95 ] && p=95
    bar $p "$(grep STEP /tmp/chroma-livetv-hook.log | tail -1 | cut -c6-)"
    sleep 1
done
bar 100 "done"; echo
grep -v STEP /tmp/chroma-livetv-hook.log | tail -40
