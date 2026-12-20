#!/bin/bash
# Test changed apps on the projector without a full build: signs APKs with the build's platform key
# (as the image does) and installs them over the system copies with adb. A data wipe or a new
# system image brings the system copies back.
# usage: adb-install-test.sh APK...    (e.g. tools/aosp/device/chroma/prebuilt/vava9/app/GFSettings.apk)
set -e
. "$(dirname "$0")/../config.sh"; cd "$CHROMA_REPO"; chroma_docker >/dev/null 2>&1
for apk in "$@"; do
    name=$(basename "$apk" .apk)
    out=$CHROMA_WORK/signed-$name.apk
    docker run --rm -i --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" bash -c '
        export PATH=/aosp/prebuilts/jdk/jdk11/linux-x86/bin:$PATH
        cat > /tmp/in.apk
        /aosp/prebuilts/build-tools/linux-x86/bin/zipalign -f -p 4 /tmp/in.apk /tmp/al.apk
        java -jar /aosp/prebuilts/sdk/tools/linux/lib/apksigner.jar sign \
            --key /aosp/vendor/chroma/security/platform.pk8 \
            --cert /aosp/vendor/chroma/security/platform.x509.pem --out /tmp/out.apk /tmp/al.apk
        cat /tmp/out.apk' < "$apk" > "$out"
    echo "$name: signed ($(wc -c < "$out") bytes), installing"
    $ADB -s "$CHROMA_SERIAL" install -r -d "$out"
done
echo INSTALL DONE
