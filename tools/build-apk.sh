#!/bin/sh
# Builds app/ into build/chroma-toolbox.apk with the Android SDK's command-line tools only (no Gradle).
# Needs the Android SDK (build-tools + one platform) and a JDK 17.
set -eu
cd "$(dirname "$0")/.."
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$SDK" ]; then   # the SDK's usual place: macOS, then Linux
    for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && SDK=$d && break; done
fi
[ -n "$SDK" ] || { echo "Android SDK not found: set ANDROID_HOME" >&2; exit 1; }
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/$(ls "$SDK/platforms" | sort -V | tail -1)/android.jar"
B=build
rm -rf "$B/gen" "$B/classes" "$B/dex" "$B/res.zip" "$B"/*.apk
mkdir -p "$B/gen" "$B/classes" "$B/dex"

sh tools/make-icons.sh "$B/res-generated"
"$BT/aapt2" compile --dir app/res -o "$B/res.zip"
"$BT/aapt2" compile --dir "$B/res-generated" -o "$B/res-gen.zip"
# minSdk 21, targetSdk 28 (the Chroma runs Android 9): no runtime permission prompts
"$BT/aapt2" link -I "$JAR" --manifest app/AndroidManifest.xml -o "$B/unsigned.apk" "$B/res.zip" "$B/res-gen.zip" \
    -A app/assets --java "$B/gen" --min-sdk-version 21 --target-sdk-version 28 --version-code 4 --version-name 1.3

javac -nowarn --release 8 -classpath "$JAR" -d "$B/classes" \
    $(find app/src "$B/gen" -name '*.java')
"$BT/d8" --min-api 21 --lib "$JAR" --output "$B/dex" $(find "$B/classes" -name '*.class')
(cd "$B/dex" && zip -q ../unsigned.apk classes.dex)

"$BT/zipalign" -f 4 "$B/unsigned.apk" "$B/aligned.apk"
# Signing key of this toolbox only (kept out of the repo, in build/)
KS="$B/toolbox.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass toolbox -keypass toolbox -alias toolbox \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Chroma Toolbox" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:toolbox --key-pass pass:toolbox --out "$B/chroma-toolbox.apk" "$B/aligned.apk"
"$BT/apksigner" verify "$B/chroma-toolbox.apk"
rm -f "$B/unsigned.apk" "$B/aligned.apk"
echo "Built $B/chroma-toolbox.apk ($(wc -c < "$B/chroma-toolbox.apk" | tr -d ' ') bytes)"
