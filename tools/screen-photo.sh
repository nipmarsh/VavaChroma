#!/bin/bash
# Photo of the projected screen through a camera server (CHROMA_CAMERA_URL, e.g. an AmbiVision's
# ambivision-open server). Optional, used by watch-restore.py. Needs ImageMagick or macOS sips.
# Usage: screen-photo.sh OUT.jpg   (writes a 400 px copy)
. "$(dirname "$0")/config.sh"
[ -n "$CHROMA_CAMERA_URL" ] || { echo "No camera: set CHROMA_CAMERA_URL in chroma.conf" >&2; exit 1; }
P(){ curl -s -m 5 -X POST -H 'Content-Type: application/json' -d "$1" "$CHROMA_CAMERA_URL/api/cmd" >/dev/null; }
P '{"name":"updateCameraView"}'; sleep 1; P '{"name":"calibResult"}'; sleep 2
curl -s -m 8 -o "$1.full" "$CHROMA_CAMERA_URL/api/camera.jpg" || exit 1
if command -v sips >/dev/null; then sips -Z 400 "$1.full" --out "$1" >/dev/null 2>&1; else convert "$1.full" -resize 400x400 "$1"; fi
rm -f "$1.full"; ls -l "$1"
