#!/bin/bash
# Build Android TV (CHROMA_ANDROID: 13 or 16) for the VAVA Chroma on the build machine.
# Copies device/chroma into the source tree first. Result: $CHROMA_IMAGES/system.img
#   CHROMA_VARIANT=userdebug (default): test build, network adb and crash logs on.
#   CHROMA_VARIANT=user: release build (no adb, no root); also builds the target-files zip that
#   tools/aosp/sign-release.sh signs with the release keys.
set -e
. "$(dirname "$0")/../config.sh"
. "$(dirname "$0")/size-gate.sh"
chroma_docker
chroma_need_release
chroma_tree_check || exit 1
cd "$(dirname "$0")"
VARIANT=${CHROMA_VARIANT:-userdebug}
GOAL=systemimage
[ "$VARIANT" = user ] && GOAL=target-files-package
# CHROMA_MODULES="Prism ...": build only these modules (quick device tests on a test install), copy each
# module's installed files to $CHROMA_IMAGES/modules/, no image.
[ -n "$CHROMA_MODULES" ] && GOAL=$CHROMA_MODULES
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
# The Chroma Toolbox (app/) is not part of the Android 13 image (it needs network ADB, off in release builds);
# it only ships as the Android 9 stick APK (tools/make-release-a13.sh).
# -m on extract: files get the copy time, so a source edited before the last compile but copied after it
# is still newer than its build output (ninja compares mtimes; stale Prism.apk in v6b).
COPYFILE_DISABLE=1 tar --no-xattrs -C device -cf - chroma 2>/dev/null | $D -i "$CHROMA_DOCKER_IMAGE" \
    bash -c 'rm -rf /aosp/device/chroma && tar -m -C /aosp/device -xf -'
# Android 16 with the apps: VAVA's apps re-packed for 16 live outside the repo (13's stay in prebuilt/vava9).
if [ "$CHROMA_ANDROID" = 16 ] && [ "${CHROMA_S1_MINIMAL:-1}" != 1 ]; then
    A16=${CHROMA_VAVA16:-$HOME/chroma-work/vava16}
    for a in GFSettings AutoPair AVS MtkNetworkMonitorService ProjectorSettings EAirPlay LiveTV; do
        [ -s "$A16/$a.apk" ] || { echo "BUILD FAILED: $A16/$a.apk missing (re-pack VAVA's apps for 16 first)"; exit 1; }
        # a hook changed after the app was re-packed never reaches the image (2.0.11 to 2.0.13: Alexa's log filter, LiveTV)
        case $a in AVS) h=hook-avs.py ;; LiveTV) h=hook-livetv.py ;; AutoPair) h=src/org/chroma/compat/AutoPairHook.java ;; *) h= ;; esac
        [ -z "$h" ] || [ ! "compat/$h" -nt "$A16/$a.apk" ] || { echo "BUILD FAILED: $a.apk is older than compat/$h: CHROMA_PATCH_APPS=$a, patch-vava-apks.sh first"; exit 1; }
    done
    (cd "$A16" && COPYFILE_DISABLE=1 tar --no-xattrs -cf - $(ls *.apk)) | $D -i "$CHROMA_DOCKER_IMAGE" tar -m -C /aosp/device/chroma/prebuilt/vava9 -xf -
    echo "VAVA apps for Android 16 taken from $A16"
fi
# The source tree must hold exactly our patches: on 2026-12-20 two changes in patches/ had never reached the tree
# (no image had them, one a safety rule). --check passes only when every hunk is there.
bash ./apply-patches.sh --check || { echo "BUILD FAILED: the source tree differs from $CHROMA_PATCH_DIR (run tools/aosp/apply-patches.sh)"; exit 1; }
# Every 16 build gets its own build number, so its fingerprint differs from the last one's. With the default ("eng.root")
# all versions had the same fingerprint: after an update PackageManager kept what it knew of each system app, and Prism
# 2.0.8 did not find its new native library (crash at every start, black screen).
BN=
[ "$CHROMA_ANDROID" = 16 ] && BN="-e BUILD_NUMBER=$(tr ' ' . < device/chroma/ota-version-16.txt).$(date -u +%y%m%d%H%M)"
keep_awake $$
# Rosetta (macOS) now and then crashes a host tool (segfault in clang-tidy, zip2zip...): ninja resumes, so retry.
ok=
for try in 1 2 3 4 5; do
    docker rm -f chroma-build >/dev/null 2>&1 || true
    if $D -t --name chroma-build -e JOBS="$CHROMA_JOBS" -e VARIANT="$VARIANT" $BN $CHROMA_DOCKER_ENV -e GOAL="$GOAL" "$CHROMA_DOCKER_IMAGE" bash -c '
        cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-$VARIANT && WITH_TIDY=0 m -j$JOBS $GOAL'; then
        ok=1; break
    fi
    $D "$CHROMA_DOCKER_IMAGE" grep -q -i -E "segmentation fault|segmentation violation|SIGSEGV|SIGBUS|SIGILL|signal: (bus error|illegal instruction)" /aosp/out/error.log \
        || { echo "BUILD FAILED (a real error, not a crash: not retrying)"; exit 1; }
    echo "=== build try $try crashed (segfault), retrying in 10 s ==="; sleep 10
done
[ -n "$ok" ] || { echo "BUILD FAILED after 5 tries"; exit 1; }
mkdir -p "$CHROMA_IMAGES"
if [ -n "$CHROMA_MODULES" ]; then
    # docker cp, like the image below (the build VM does not see every Mac folder as a mount)
    rm -rf "$CHROMA_IMAGES/modules"; mkdir -p "$CHROMA_IMAGES/modules"
    docker rm -f chroma-out >/dev/null 2>&1 || true
    docker create --name chroma-out -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" >/dev/null
    for m in $CHROMA_MODULES; do
        for f in system/priv-app/$m system/app/$m system_ext/priv-app/$m system_ext/app/$m system_ext/apex/$m system/apex/$m; do
            if docker cp chroma-out:/aosp/out/target/product/generic/$f "$CHROMA_IMAGES/modules/$(echo $f | tr / _)" >/dev/null 2>&1; then
                echo "module file: $f"
            fi
        done
    done
    docker rm chroma-out >/dev/null
    echo "BUILD DONE (modules: $CHROMA_MODULES)"; exit 0
fi
docker rm -f chroma-out >/dev/null 2>&1 || true
docker create --name chroma-out -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" >/dev/null
IMG=/aosp/out/target/product/generic/system.img   # user: inside the target-files folder (unsigned)
if [ "$VARIANT" = user ]; then   # Android 16 dropped the "-eng.root" ending of the folder's name
    TF=chroma_tv_arm-target_files-eng.root; [ "$CHROMA_ANDROID" = 16 ] && TF=chroma_tv_arm-target_files
    IMG=/aosp/out/target/product/generic/obj/PACKAGING/target_files_intermediates/$TF/IMAGES/system.img
fi
docker cp chroma-out:$IMG "$CHROMA_IMAGES/system.img"
docker rm chroma-out >/dev/null
echo "$(sha1 "$CHROMA_IMAGES/system.img")  $CHROMA_IMAGES/system.img"
chroma_size_gate "$CHROMA_IMAGES/system.img" || exit 1
python3 "$(dirname "$0")/../check-stale-apps.py" "$CHROMA_IMAGES/system.img" \
    || { echo "BUILD FAILED (the image holds an app that was dropped: delete it from out/target/product/generic/system/ in the build volume and rebuild)"; exit 1; }
echo "BUILD DONE"
