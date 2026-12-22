# Compiles chroma-compat (compat/src) into /tools-out/compat.dex. Runs inside the build container,
# called by patch-vava-apks.sh; compat/src is mounted at /compat.
# It compiles against Android 13's full framework jars (hidden members included: VAVA's apps are
# platform apps, allowed to call them), so it needs one earlier build of the tree.
set -e
J=/aosp/prebuilts/jdk/jdk11; [ -d $J ] || J=/aosp/prebuilts/jdk/jdk21   # 13, 16
export PATH=$J/linux-x86/bin:$PATH
I=/aosp/out/soong/.intermediates
M=$I/packages/modules
if [ "$CHROMA_ANDROID" = 16 ]; then
    JARS="$I/frameworks/base/framework-minus-apex/android_common/combined/framework.jar
          $M/Bluetooth/framework/framework-bluetooth.impl/android_common_apex36/combined/framework-bluetooth.jar
          $M/Wifi/framework/framework-wifi.impl/android_common_apex31/combined/framework-wifi.jar
          $M/Connectivity/framework/framework-connectivity.impl/android_common_apex31/combined/framework-connectivity.jar"
    SDK=36
else
    JARS="$I/frameworks/base/framework-minus-apex/android_common/combined/framework-minus-apex.jar
          $M/Bluetooth/framework/framework-bluetooth/android_common_apex33/combined/framework-bluetooth.jar
          $M/Wifi/framework/framework-wifi/android_common_apex30/combined/framework-wifi.jar
          $M/Connectivity/framework/framework-connectivity/android_common_apex30/combined/framework-connectivity.jar"
    SDK=33
fi
CP=
for j in $JARS; do
    [ -f $j ] || { echo "compat: $j missing: build the tree once first" >&2; exit 1; }
    CP=$CP:$j
done
CP=${CP#:}:/aosp/prebuilts/sdk/$SDK/public/android.jar
rm -rf /tmp/compat && mkdir -p /tmp/compat/classes /tmp/compat/dex
# compat/stubs: stand-ins for VAVA app classes the layer calls (present in the app): compiled
# against, never put in the dex
mkdir -p /tmp/compat/stubs
javac -nowarn -source 8 -target 8 -bootclasspath "$CP" -d /tmp/compat/stubs \
    $(find /compat/stubs -name '*.java') 2>&1 | grep -v "^warning: \[options\]\|^1 warning" || true
# a compile error must stop the build: javac still writes the classes it could, and a partial layer in
# every app breaks them at run time
javac -nowarn -source 8 -target 8 -bootclasspath "$CP" -classpath /tmp/compat/stubs -d /tmp/compat/classes \
    $(find /compat/src -name '*.java') > /tmp/compat/javac.log 2>&1 || { cat /tmp/compat/javac.log >&2; echo "compat: compile failed" >&2; exit 1; }
grep -v "^warning: \[options\]\|^1 warning\|^3 warnings" /tmp/compat/javac.log || true
[ -n "$(find /tmp/compat/classes -name '*.class')" ] || { echo "compat: compile failed" >&2; exit 1; }
/aosp/out/host/linux-x86/bin/d8 --min-api 28 --release --output /tmp/compat/dex $(find /tmp/compat/classes -name '*.class')
cp /tmp/compat/dex/classes.dex /tmp/compat/compat.dex
echo "compat: $(find /tmp/compat/classes -name '*.class' | wc -l) classes, $(stat -c %s /tmp/compat/compat.dex) bytes"
