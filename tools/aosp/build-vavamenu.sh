#!/bin/bash
# Build only VavaMenu (quick test of its code) and copy the APK out to $CHROMA_WORK/VavaMenu.apk
set -e
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"; chroma_docker >/dev/null 2>&1; chroma_need_release; chroma_tree_check || exit 1
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
COPYFILE_DISABLE=1 tar --no-xattrs -C tools/aosp/device -cf - chroma/apps 2>/dev/null | $D -i "$CHROMA_DOCKER_IMAGE" \
    bash -c 'rm -rf /aosp/device/chroma/apps && tar -C /aosp/device -xf -'
$D -e JOBS="$CHROMA_JOBS" -e CHROMA_LUNCH_BASE="$CHROMA_LUNCH_BASE" "$CHROMA_DOCKER_IMAGE" bash -c '
  cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-userdebug >/dev/null && WITH_TIDY=0 m -j$JOBS VavaMenu 2>&1 | grep -E "error|warning: \[|FAILED|build completed|\[ *[0-9]+% " | tail -30
  f=$(find out/target/product/generic -name VavaMenu.apk | head -1); echo "APK: $f"; cat $f > /aosp/out/VavaMenu-test.apk'
$D "$CHROMA_DOCKER_IMAGE" cat /aosp/out/VavaMenu-test.apk > $CHROMA_WORK/VavaMenu.apk
ls -la $CHROMA_WORK/VavaMenu.apk; echo VAVAMENU DONE
