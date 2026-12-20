#!/bin/sh
# Checks compat/hook-bootwizard.py on VAVA's setup wizard without a full build: decompiles the wizard,
# applies the hooks, and assembles the changed code again. Prints the hooked Alexa call and "HOOK OK".
# Then the same for AutoPair (compat/hook-autopair.py): the hooked lines and "AUTOPAIR HOOK OK"; and compiles
# chroma-compat (compat/src, AutoPairHook included): "COMPAT OK".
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
a=/apks/GFBootWizard.apk.orig; [ -f $a ] || a=/apks/GFBootWizard.apk
cd /tmp; unzip -oq $a "classes*.dex"
h=0
for d in classes*.dex; do
    echo "STEP decompile $d"
    $B/baksmali d $d -o s_$d
    r=$(python3 /compat/hook-bootwizard.py s_$d); h=$((h | r))
    if [ $r != 0 ]; then echo "STEP assemble $d"; $B/smali a s_$d -o new_$d --api 28; fi
done
grep -n -A4 "AVS_LOGIN" s_*/com/smc/gf/bootwizard/timezone/TimeZoneFragment.smali
[ $h = 3 ] && echo "HOOK OK" || echo "HOOK FAILED ($h)"
# AutoPair: its pairing screens handed to Prism, the rescan receiver (compat/hook-autopair.py), run twice (idempotent)
mkdir -p /tmp/ap && cd /tmp/ap
a=/apks/AutoPair.apk.orig; [ -f $a ] || a=/apks/AutoPair.apk
unzip -oq $a "classes*.dex"
h=0
for d in classes*.dex; do
    echo "STEP decompile AutoPair $d"
    $B/baksmali d $d -o s_$d
    r=$(python3 /compat/hook-autopair.py s_$d) || { echo "AUTOPAIR HOOK FAILED (script)"; exit 1; }
    r2=$(python3 /compat/hook-autopair.py s_$d); [ "$r" = "$r2" ] || echo "AUTOPAIR HOOK NOT IDEMPOTENT ($r $r2)"
    h=$((h | r))
    if [ $r != 0 ]; then echo "STEP assemble AutoPair $d"; $B/smali a s_$d -o new_$d --api 28; fi
done
grep -n -B1 -A4 "AutoPairHook" s_*/com/mediatek/autopair/AutoPairService.smali | head -40
# the hand-off sits after AutoPair built its window (showInitTip) and before it adds it (updateDisplay)
f=$(ls s_*/com/mediatek/autopair/AutoPairService.smali)
m=$(sed -n "/showPairingDeviceInfo(L/,/^.end method/p" $f)
at() { echo "$m" | grep -n "$1" | head -1 | cut -d: -f1; }
t=$(at "showInitTip()V"); o=$(at "AutoPairHook;->handOff("); u=$(at "updateDisplay(Z")
place=ok; { [ -n "$t" ] && [ -n "$o" ] && [ -n "$u" ] && [ $t -lt $o ] && [ $o -lt $u ]; } || place=misplaced
{ [ $(grep -c "AutoPairHook;->handedOffPaired(Ljava/lang/Object;)Z" $f) = 1 ] && [ $(grep -c "AutoPairHook;->handedOffFailed(Ljava/lang/Object;)Z" $f) = 1 ]; } || place="$place, result guards"
[ $h = 3 ] && [ "$place" = ok ] && echo "AUTOPAIR HOOK OK" || echo "AUTOPAIR HOOK FAILED ($h $place)"
# the compat layer (AutoPairHook.java included) still compiles
echo "STEP compile chroma-compat"
bash /compat/build-in-docker.sh && echo "COMPAT OK" || echo "COMPAT FAILED"
' > /tmp/chroma-wizard-hook.log 2>&1 &
pid=$!
p=5
while kill -0 $pid 2>/dev/null; do
    s=$(grep -c STEP /tmp/chroma-wizard-hook.log)
    p=$(( 5 + s * 90 / 12 )); [ $p -gt 95 ] && p=95
    bar $p "$(grep STEP /tmp/chroma-wizard-hook.log | tail -1 | cut -c6-)"
    sleep 1
done
bar 100 "done"; echo
grep -v STEP /tmp/chroma-wizard-hook.log | tail -40
