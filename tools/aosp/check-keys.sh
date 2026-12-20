#!/bin/bash
# Proves the signing keys are intact before the build volume is switched: compares the SHA-256 fingerprint of every
# *.x509.pem (public certificates) in the volume's vendor/chroma/security with $CHROMA_KEYS, and the platform
# certificate inside a system image (default $CHROMA_IMAGES/system-release.img) with platform.x509.pem.
# Prints only "<name> same|DIFFERENT|missing" lines and KEYS OK / KEYS DIFFER. Never reads a .pk8 or a private
# key and never prints a certificate. Exit 0 only when everything is the same.
# Test-only: CHROMA_KEYS_TREE=<folder> reads the volume's certificates from a local folder instead of Docker.
# usage: tools/aosp/check-keys.sh [system.img]
set -euo pipefail
. "$(dirname "$0")/../config.sh"
KEYS=${CHROMA_KEYS:-$CHROMA_DATA/keys}
IMG=${1:-$CHROMA_IMAGES/system-release.img}
DEBUGFS=${DEBUGFS:-/opt/homebrew/opt/e2fsprogs/sbin/debugfs}
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT

fp() { openssl x509 -in "$1" -noout -fingerprint -sha256 | sed 's/.*=//'; }

# the volume's public certificates
if [ -n "${CHROMA_KEYS_TREE:-}" ]; then
    VOL=$CHROMA_KEYS_TREE
else
    chroma_docker
    VOL=$W/volume; mkdir "$VOL"
    docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
        sh -c 'cd /aosp/vendor/chroma/security && tar -cf - *.x509.pem' | tar -C "$VOL" -xf -
fi

bad=0
names=$( (cd "$KEYS" && ls *.x509.pem 2>/dev/null; cd "$VOL" && ls *.x509.pem 2>/dev/null) | sed 's/\.x509\.pem$//' | sort -u)
for n in $names; do
    if [ ! -f "$KEYS/$n.x509.pem" ] || [ ! -f "$VOL/$n.x509.pem" ]; then
        echo "$n missing"; bad=1
    elif [ "$(fp "$KEYS/$n.x509.pem")" = "$(fp "$VOL/$n.x509.pem")" ]; then
        echo "$n same"
    else
        echo "$n DIFFERENT"; bad=1
    fi
done

# the platform certificate inside the image (framework-res.apk is signed with the platform key)
state=missing
if [ -f "$IMG" ] && [ -f "$KEYS/platform.x509.pem" ]; then
    for p in /system/framework/framework-res.apk /framework/framework-res.apk; do
        rm -f "$W/f.apk"
        "$DEBUGFS" -R "dump $p $W/f.apk" "$IMG" >/dev/null 2>&1 || true
        [ -s "$W/f.apk" ] && break
    done
    if [ -s "$W/f.apk" ] && unzip -p "$W/f.apk" 'META-INF/*.RSA' 2>/dev/null \
            | openssl pkcs7 -inform DER -print_certs 2>/dev/null | openssl x509 -out "$W/img.pem" 2>/dev/null; then
        if [ "$(fp "$W/img.pem")" = "$(fp "$KEYS/platform.x509.pem")" ]; then state=same; else state=DIFFERENT; fi
    fi
fi
echo "image-platform $state"
[ "$state" = same ] || bad=1

if [ $bad = 0 ]; then echo "KEYS OK"; else echo "KEYS DIFFER"; exit 1; fi
