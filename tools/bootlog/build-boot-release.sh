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
# Needs zig (zig cc builds the 32-bit static ARM binary). Prints the SHA-256 of OUT.
set -e
[ $# -eq 2 ] || { echo "usage: sh $0 STOCK_BOOT_IMG OUT" >&2; exit 1; }
STOCK=$1; OUT=$2
HERE=$(cd "$(dirname "$0")" && pwd)
command -v zig >/dev/null 2>&1 || { echo "zig is missing (macOS: brew install zig)" >&2; exit 1; }
[ -f "$STOCK" ] || { echo "no stock boot image: $STOCK" >&2; exit 1; }
T=$(mktemp -d "${TMPDIR:-/tmp}/bootrel.XXXXXX")
trap 'rm -rf "$T"' EXIT
zig cc -target arm-linux-musleabi -static -Os -DHB_SECONDS=180 -o "$T/init" "$HERE/starter.c" "$HERE/erase.c" \
    "$HERE/../ota/tweetnacl.c"
python3 "$HERE/mkboot.py" "$STOCK" "$T/init" "$OUT"
if command -v sha256sum >/dev/null 2>&1; then sha256sum "$OUT"; else shasum -a 256 "$OUT"; fi
