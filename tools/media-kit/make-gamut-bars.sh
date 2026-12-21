#!/bin/bash
# Colour-bar clips for the gamut pattern check (no meter): the same SMPTE HD bars, once tagged SDR BT.709 and once
# HDR10 BT.2020/PQ. On the projector, the HDR clip's 100% red/green/blue bars must look more saturated than the SDR
# clip's (the picture pipeline switches gamut on the stream's colorimetry, as VAVA's Android 9 does); if both look
# identical, the colorimetry is not reaching the picture pipeline. Usage: make-gamut-bars.sh [OUT_DIR]
set -e -o pipefail
OUT=${1:-/Volumes/Data/chroma-gsi/test-media}
FR=250   # 10 s at 25 fps
bar() {  # $1 label, $2 frame
  local c=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); local w=$((c - 40)); [ $w -lt 10 ] && w=10
  local p=$(( $2 * 100 / FR )); [ $p -gt 100 ] && p=100; local f=$(( p * w / 100 ))
  printf '\r\033[K%-14s [%s%s] %3d%%  %d / %d frames' "$1" "$(printf '%*s' $f '' | tr ' ' '#')" \
    "$(printf '%*s' $((w - f)) '' | tr ' ' '.')" $p $2 $FR
}
enc() {  # $1 label, $2 out, rest: ffmpeg output options
  local label=$1 out=$2; shift 2
  ffmpeg -nostdin -loglevel error -y -f lavfi -i "smptehdbars=size=1920x1080:rate=25:duration=10" "$@" \
    -progress pipe:1 "$out" | while IFS='=' read -r k v; do if [ "$k" = frame ]; then bar "$label" "$v"; fi; done
  bar "$label" $FR; echo
}
enc "SDR BT.709" "$OUT/bars-sdr-bt709.mp4" -c:v libx264 -preset veryfast -pix_fmt yuv420p \
  -x264-params "colorprim=bt709:transfer=bt709:colormatrix=bt709" \
  -color_primaries bt709 -color_trc bt709 -colorspace bt709
enc "HDR BT.2020" "$OUT/bars-hdr10-bt2020.mkv" -c:v libx265 -preset ultrafast -pix_fmt yuv420p10le \
  -x265-params "log-level=error:hdr10=1:repeat-headers=1:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400" \
  -color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc
ls -la "$OUT"/bars-*
