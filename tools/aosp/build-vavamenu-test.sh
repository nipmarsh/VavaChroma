#!/bin/bash
# Live test of VavaMenu's home screen choice without a full build: VavaMenu is a persistent app,
# which adb cannot update, so this builds a test copy (org.chroma.vavamenu.test) of its home screen
# choice (InterfaceActivity, HomeForwarder) and its quick menu (MenuActivity), and installs it with adb.
set -e
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"; chroma_docker >/dev/null 2>&1; chroma_need_release
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"
V=tools/aosp/device/chroma/apps/VavaMenu
W=$(mktemp -d /tmp/vavamenutest.XXXXXX)
mkdir -p "$W/VavaMenuTest/src/org/chroma/vavamenu"
cp $V/src/org/chroma/vavamenu/*.java "$W/VavaMenuTest/src/org/chroma/vavamenu/"
cp -R $V/res "$W/VavaMenuTest/res"
cat > "$W/VavaMenuTest/AndroidManifest.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.chroma.vavamenu">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.INSTALL_PACKAGES" />
    <uses-permission android:name="android.permission.MANAGE_USERS" />
    <uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS" />
    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />
    <application android:label="VavaMenu test" android:theme="@android:style/Theme.DeviceDefault.NoActionBar">
        <activity android:name=".InterfaceActivity" android:exported="true"
            android:theme="@android:style/Theme.Translucent.NoTitleBar.Fullscreen" />
        <activity android:name=".HomeForwarder" android:exported="true"
            android:theme="@android:style/Theme.NoDisplay" android:noHistory="true" />
        <activity android:name=".MenuActivity" android:exported="true" />
    </application>
</manifest>
EOF
cat > "$W/VavaMenuTest/Android.bp" <<'EOF'
android_app {
    name: "VavaMenuTest",
    srcs: ["src/**/*.java"],
    resource_dirs: ["res"],
    platform_apis: true,
    certificate: "platform",
    aaptflags: ["--rename-manifest-package", "org.chroma.vavamenu.test"],
    dex_preopt: { enabled: false },
}
EOF
COPYFILE_DISABLE=1 tar --no-xattrs -C "$W" -cf - VavaMenuTest | $D -i "$CHROMA_DOCKER_IMAGE" \
    bash -c 'rm -rf /aosp/device/chroma-test && mkdir -p /aosp/device/chroma-test && tar -C /aosp/device/chroma-test -xf -'
line() {
    local cols w f i b= t
    cols=$(tput cols 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %s' "$b" "$1" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
LOG=$CHROMA_WORK/build-VavaMenuTest.log
# The test copy must not stay in out/: the next full build would put it into the system image.
$D -e JOBS="$CHROMA_JOBS" -e CHROMA_LUNCH_BASE="$CHROMA_LUNCH_BASE" "$CHROMA_DOCKER_IMAGE" bash -c '
  cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-userdebug >/dev/null &&
  WITH_TIDY=0 m -j$JOBS VavaMenuTest 2>&1
  f=$(find out/target/product/generic -name VavaMenuTest.apk | head -1); cat $f > /aosp/out/VavaMenuTest.apk
  rm -rf /aosp/device/chroma-test out/target/product/generic/system/app/VavaMenuTest \
         out/target/product/generic/obj/APPS/VavaMenuTest_intermediates' > "$LOG" 2>&1 &
pid=$!; start=$(date +%s)
while kill -0 $pid 2>/dev/null; do
    p=$(tr '\r' '\n' < "$LOG" | grep -oE '^\[ *[0-9]+% [0-9]+/[0-9]+' | tail -1)
    pc=$(echo "$p" | grep -oE '[0-9]+%' | tr -d %)
    e=$(($(date +%s) - start))
    if [ -n "$pc" ]; then line "$pc" "Build VavaMenuTest ${p#*% }  $((e / 60))m$((e % 60))s"
    else line 0 "Build VavaMenuTest: preparing  $((e / 60))m$((e % 60))s"; fi
    sleep 1
done
grep -q "build completed successfully" "$LOG" || { echo; echo "BUILD FAILED:"; grep -E "error|FAILED" "$LOG" | head -15; exit 1; }
$D "$CHROMA_DOCKER_IMAGE" cat /aosp/out/VavaMenuTest.apk > $CHROMA_WORK/VavaMenuTest.apk
line 95 "Installing the test copy"
r=$("$ADB" -s "$CHROMA_SERIAL" install -r $CHROMA_WORK/VavaMenuTest.apk 2>&1 | tail -1)
line 100 "VavaMenuTest: $r"; echo
echo TEST APP DONE
