#!/bin/bash
# Downloads Jellyfin's public Dolby Vision test clips (CC BY-SA, repo.jellyfin.org/test-videos) into the test-media
# kit and checks each against Jellyfin's SHA256. One-line progress bar per file. Usage: get-dv-samples.sh [OUT_DIR]
set -e -o pipefail
OUT=${1:-/Volumes/Data/chroma-gsi/test-media}
BASE="https://repo.jellyfin.org/test-videos/HDR/Dolby%20Vision"
FILES=("Test Jellyfin 4K DV P5.mp4" "Test Jellyfin 4K DV P8.1.mp4")
bar() {  # $1 label, $2 done bytes, $3 total bytes
  local c=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); local w=$((c - 50)); [ $w -lt 10 ] && w=10
  local p=0; [ "$3" -gt 0 ] && p=$(( $2 * 100 / $3 )); [ $p -gt 100 ] && p=100; local f=$(( p * w / 100 ))
  printf '\r\033[K%-12s [%s%s] %3d%%  %d / %d MB' "$1" "$(printf '%*s' $f '' | tr ' ' '#')" \
    "$(printf '%*s' $((w - f)) '' | tr ' ' '.')" $p $(( $2 / 1048576 )) $(( $3 / 1048576 ))
}
for name in "${FILES[@]}"; do
  url="$BASE/${name// /%20}"; dst="$OUT/$name"; label=$(echo "$name" | sed 's/Test Jellyfin //; s/\.mp4//')
  total=$(curl -sIL "$url" | tr -d '\r' | awk 'tolower($1)=="content-length:" {n=$2} END {print n+0}')
  want=$(curl -sL "$url.sha256sum" | awk '{print $1}')
  [ ${#want} -eq 64 ] || { echo "no checksum for $name"; exit 1; }
  curl -sL -o "$dst.part" "$url" & pid=$!
  while kill -0 $pid 2>/dev/null; do bar "$label" "$(stat -f %z "$dst.part" 2>/dev/null || echo 0)" "$total"; sleep 0.5; done
  wait $pid
  bar "$label" "$(stat -f %z "$dst.part")" "$total"; echo
  got=$(shasum -a 256 "$dst.part" | awk '{print $1}')
  [ "$got" = "$want" ] || { echo "CHECKSUM MISMATCH for $name"; rm -f "$dst.part"; exit 1; }
  mv "$dst.part" "$dst"; echo "  sha256 OK"
done
ls -la "$OUT"/Test\ Jellyfin*DV*
