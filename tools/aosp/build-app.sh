#!/bin/bash
# Builds one app of device/chroma/apps alone (quick test), copies it to $CHROMA_WORK/MODULE.apk and
# installs it with adb (not for persistent apps), with a one-line progress bar sized to the terminal.
# usage: tools/aosp/build-app.sh MODULE
#        tools/aosp/build-app.sh --no-install MODULE   builds and copies to $CHROMA_WORK/MODULE.apk, installs nothing
#        tools/aosp/build-app.sh --smali    builds the java_library chroma-smc-aidl (our copy of VAVA's SMC interfaces),
#                                           dexes it and writes its smali to build/chroma-aidl-smali, which
#                                           tools/tests/test_smc_interface.py compares with VAVA's. Nothing is installed.
NOINSTALL=0; [ "$1" = --no-install ] && { NOINSTALL=1; shift; }
SMALI=0; [ "$1" = --smali ] && { SMALI=1; set -- chroma-smc-aidl; }
M=${1:?usage: build-app.sh MODULE | --smali}
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"; chroma_docker >/dev/null 2>&1; chroma_need_release; chroma_tree_check || exit 1
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
line() {
    local cols w f i b= t
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
line 0 "Copying the apps into the tree"
COPYFILE_DISABLE=1 tar --no-xattrs -C tools/aosp/device -cf - chroma/apps 2>/dev/null | $D -i "$CHROMA_DOCKER_IMAGE" \
    bash -c 'rm -rf /aosp/device/chroma/apps && tar -C /aosp/device -xf -'
LOG=$CHROMA_WORK/build-$M.log
$D -e JOBS="$CHROMA_JOBS" $CHROMA_DOCKER_ENV -e M="$M" -e SMALI="$SMALI" "$CHROMA_DOCKER_IMAGE" bash -c '
  cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-userdebug >/dev/null && WITH_TIDY=0 m -j$JOBS $M 2>&1
  if [ "$SMALI" = 1 ]; then
    j=$(find out/soong/.intermediates/device/chroma/apps -path "*$M/android_common/javac/$M.jar" | head -1); echo "JAR: $j"
    rm -rf /aosp/out/chroma-aidl-dex /aosp/out/chroma-aidl-smali && mkdir -p /aosp/out/chroma-aidl-dex
    out/host/linux-x86/bin/d8 --no-desugaring --output /aosp/out/chroma-aidl-dex $j 2>&1 && { BS=out/host/linux-x86/bin/baksmali; [ -x $BS ] || BS=out/host/linux-x86/bin/smali-baksmali; $BS disassemble /aosp/out/chroma-aidl-dex/classes.dex -o /aosp/out/chroma-aidl-smali 2>&1; } && echo "SMALI READY"
  else
    f=$(find out/target/product/generic -name $M.apk | head -1); echo "APK: $f"; [ -n "$f" ] && cat $f > /aosp/out/$M-test.apk
  fi' \
    > "$LOG" 2>&1 &
pid=$!; start=$(date +%s)
while kill -0 $pid 2>/dev/null; do
    p=$(tr '\r' '\n' < "$LOG" | grep -oE '^\[ *[0-9]+% [0-9]+/[0-9]+' | tail -1)
    pc=$(echo "$p" | grep -oE '[0-9]+%' | tr -d %)
    e=$(($(date +%s) - start))
    if [ -n "$pc" ]; then line "$pc" "Build $M ${p#*% }  $((e / 60))m$((e % 60))s"
    else line 0 "Build $M: preparing  $((e / 60))m$((e % 60))s"; fi
    sleep 1
done
grep -q "build completed successfully" "$LOG" || { echo; echo "BUILD FAILED:"; grep -E "error|FAILED" "$LOG" | head -15; exit 1; }
if [ "$SMALI" = 1 ]; then
    grep -q "SMALI READY" "$LOG" || { echo; echo "SMALI FAILED:"; tail -15 "$LOG"; exit 1; }
    rm -rf build/chroma-aidl-smali && mkdir -p build/chroma-aidl-smali
    $D "$CHROMA_DOCKER_IMAGE" tar -C /aosp/out/chroma-aidl-smali -cf - . | tar -C build/chroma-aidl-smali -xf -
    line 100 "smali in build/chroma-aidl-smali ($(find build/chroma-aidl-smali -name '*.smali' | wc -l | tr -d ' ') files)"; echo
    echo "SMALI DONE"; exit 0
fi
$D "$CHROMA_DOCKER_IMAGE" cat /aosp/out/$M-test.apk > $CHROMA_WORK/$M.apk
if [ "$NOINSTALL" = 1 ]; then
    line 100 "$M: $CHROMA_WORK/$M.apk ($(wc -c < $CHROMA_WORK/$M.apk | tr -d ' ') bytes), not installed"; echo
    echo "APP DONE"; exit 0
fi
line 95 "Installing $M"
r=$(timeout 60 $ADB -s "$CHROMA_SERIAL" install -r -d $CHROMA_WORK/$M.apk 2>&1 | tail -1)
line 100 "$M: $r"; echo
echo "APP DONE"
