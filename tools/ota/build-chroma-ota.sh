#!/bin/sh
# Builds the OTA root helper for the projector: 32-bit static ARM (Android 13 32-bit userspace on VAVA's
# arm64 kernel) -> tools/aosp/device/chroma/prebuilt/chroma-ota, and prints its SHA-256.
# Needs zig (macOS: brew install zig). Tests: python3 -m unittest tools/tests/test_chroma_ota.py
set -eu
cd "$(dirname "$0")/../.."
command -v zig >/dev/null 2>&1 || { echo "zig is missing (macOS: brew install zig)" >&2; exit 1; }
# not tools/ota/ota-*.c as the plan wrote: that glob takes ota-sign.c (a host tool with its own main)
OUT=tools/aosp/device/chroma/prebuilt/chroma-ota
zig cc -target arm-linux-musleabi -static -Os -o "$OUT" tools/ota/chroma-ota.c \
    tools/ota/ota-env.c tools/ota/ota-manifest.c tools/ota/tweetnacl.c
shasum -a 256 "$OUT"
