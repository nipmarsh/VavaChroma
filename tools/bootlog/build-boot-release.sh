#!/bin/sh
# Build boot-release.img: VAVA's kernel and header + our ramdisk whose /init is starter.c WITH its boot logger,
# built with -DHB_SECONDS=180 (mounts system read-only, runs the erase step of erase.c, keeps the kernel log and a
# heartbeat of the first 3 minutes of each start on /cache, overwritten at every start and never sent anywhere,
# then hands over to Android's init). User decision 2026-12-20 ("option 1"): the -DNO_LOG starter never started
# Android 13 on the device (VAVA logo, dark screen, restart into standby; cause unknown), the logger starter did.
# With these sources the /init is byte-identical to the one of boot-log7-prerel.img (the boot that started the
# release system on the device); tools/aosp/check-release.py pins the result (RELEASE_BOOT_SHA256) and its rule
# release_boot_logger refuses -DNO_LOG here and a heartbeat that is not bounded by HB_SECONDS.
# VAVA's own boot image cannot start Android 13 (see the header of starter.c).
#   sh tools/bootlog/build-boot-release.sh STOCK_BOOT_IMG OUT   (STOCK_BOOT_IMG: VAVA's stock boot image, backup/boot.img)
# CHROMA_ANDROID=16 builds the Android 16 starter (-DCHROMA_ANDROID=16: erase16.* requests, the rollback guard for 13,
# the string chroma-android=16), e.g. boot-a16-log.img; unset or 13: the 1.0 release starter, byte for byte.
# Needs zig (zig cc builds the 32-bit static ARM binary). Prints the SHA-256 of OUT.
set -e
[ $# -eq 2 ] || { echo "usage: sh $0 STOCK_BOOT_IMG OUT" >&2; exit 1; }
STOCK=$1; OUT=$2
HERE=$(cd "$(dirname "$0")" && pwd)
command -v zig >/dev/null 2>&1 || { echo "zig is missing (macOS: brew install zig)" >&2; exit 1; }
[ -f "$STOCK" ] || { echo "no stock boot image: $STOCK" >&2; exit 1; }
case "${CHROMA_ANDROID:-13}" in
    13) A16= ;;
    16) A16=-DCHROMA_ANDROID=16 ;;
    *) echo "CHROMA_ANDROID must be 13 or 16 (it is '$CHROMA_ANDROID')" >&2; exit 1 ;;
esac
# CHROMA_USB_LOG=1 (test boots only, never a release): -DUSB_LOG, the start also copies its logs to the USB stick.
case "${CHROMA_USB_LOG:-0}" in
    0) USBLOG= ;;
    1) USBLOG=-DUSB_LOG ;;
    *) echo "CHROMA_USB_LOG must be 0 or 1" >&2; exit 1 ;;
esac
# CHROMA_OTA_TEST=1 (test projector only, never a release): -DOTA_TEST, an update from the USB stick or ADB (otatest.c).
# CHROMA_OTA_ADBKEY=FILE.pub with it: network debugging switched on for that computer's public key.
case "${CHROMA_OTA_TEST:-0}" in
    0) OTATEST= ;;
    # unused code left out and the padding below: the image must keep the release size (checked below), 1.0's rollback file is built for it
    1) OTATEST="-DOTA_TEST $HERE/otatest.c -ffunction-sections -Wl,--gc-sections" ;;
    *) echo "CHROMA_OTA_TEST must be 0 or 1" >&2; exit 1 ;;
esac
ADBKEY=
if [ -n "$OTATEST" ] && [ -n "$CHROMA_OTA_ADBKEY" ]; then
    case "$CHROMA_OTA_ADBKEY" in *.pub) ;; *) echo "CHROMA_OTA_ADBKEY must be the .pub file" >&2; exit 1 ;; esac
    ADBKEY="-DOTA_ADBKEY=\"$(cut -d' ' -f1 "$CHROMA_OTA_ADBKEY")\""
fi
# CHROMA_OTA_BREAK=1 with it: every start ends by itself before it is good (the rollback test).
case "${CHROMA_OTA_BREAK:-0}" in
    0) ;;
    1) [ -n "$OTATEST" ] || { echo "CHROMA_OTA_BREAK needs CHROMA_OTA_TEST=1" >&2; exit 1; }; OTATEST="$OTATEST -DOTA_BREAK" ;;
    *) echo "CHROMA_OTA_BREAK must be 0 or 1" >&2; exit 1 ;;
esac
T=$(mktemp -d "${TMPDIR:-/tmp}/bootrel.XXXXXX")
trap 'rm -rf "$T"' EXIT
zig cc -target arm-linux-musleabi -static -Os -DHB_SECONDS=180 $A16 $USBLOG $OTATEST ${ADBKEY:+"$ADBKEY"} -o "$T/init" "$HERE/starter.c" "$HERE/erase.c" \
    "$HERE/../ota/tweetnacl.c"
python3 "$HERE/mkboot.py" "$STOCK" "$T/init" "$OUT"
if [ -n "$OTATEST" ]; then   # bytes that do not compress, after the program's end: ramdisk of about 56,300 bytes
    python3 - "$T/init" "$OUT" <<'PAD'
import hashlib, struct, sys
n = 56300 - struct.unpack('<I', open(sys.argv[2], 'rb').read(20)[16:20])[0]
if n > 0:
    open(sys.argv[1], 'ab').write(b''.join(hashlib.sha256(b'%d' % i).digest() for i in range(n // 32 + 1))[:n])
PAD
    python3 "$HERE/mkboot.py" "$STOCK" "$T/init" "$OUT"
fi
if [ -n "$OTATEST" ] && [ "$(wc -c < "$OUT" | tr -d ' ')" != 15259648 ]; then
    echo "the update test boot is not 15259648 bytes: 1.0's helper would refuse every update (boot_size)" >&2; rm -f "$OUT"; exit 1
fi
if command -v sha256sum >/dev/null 2>&1; then sha256sum "$OUT"; else shasum -a 256 "$OUT"; fi
