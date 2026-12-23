#!/bin/bash
# Publishes a signed over-the-air release. Only on the owner's explicit yes.
#   tools/publish-ota.sh check OTA_DIR            checks everything, sends nothing
#   tools/publish-ota.sh release OTA_DIR NOTES.md release vVERSION with the images (a prerelease; the update is not offered yet)
#   tools/publish-ota.sh channel OTA_DIR          offers it: ota.json + .sig on ota-stable, after checking the images online
# ota.json's min_serial says who is offered the update: 1 = everyone, higher = only projectors already on that number.
set -euo pipefail
cd "$(dirname "$0")/.."
R=nipmarsh/VavaChroma; U=https://github.com/$R/releases/download
PUB=tools/aosp/device/chroma/prebuilt/ota-pub.bin; SIGN=${CHROMA_OTA_SIGN:-$HOME/ota-sign}
die() { echo "PUBLISH STOPPED: $*" >&2; exit 1; }
cmd=${1:-}; D=${2:-}; [ -f "$D/ota.json" ] || die "usage: check|release|channel OTA_DIR [NOTES.md]"
get() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$D/ota.json" "$1"; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
V=$(get version)
"$SIGN" verify $PUB "$D/ota.json" "$D/ota.json.sig" >/dev/null || die "ota.json is not signed with the release key"
for k in system boot; do
    [ "$(sha "$D/$(get ${k}_file)")" = "$(get ${k}_gz_sha256)" ] || die "$k differs from ota.json"
done
[ "$(sha "$D/$(get apply_file)")" = "$(get apply_sha256)" ] || die "apply differs from ota.json"
[ "$(ls "$D"/notes*.txt | wc -l)" -eq 10 ] || die "not 10 notes files"
FILES=("$D/$(get system_file)" "$D/$(get boot_file)" "$D/$(get apply_file)" "$D"/notes*.txt)
echo "checked: version $V, number $(get serial), offered to projectors on number $(get min_serial) or later"
online() { curl -sIL -m 30 "$U/v$V/$1" | tr -d '\r' | awk 'tolower($1)=="content-length:"{s=$2} END{print s+0}'; }
case "$cmd" in
check) ;;
release)
    [ -f "${3:-}" ] || die "notes file missing"
    [ -z "$(git status --porcelain --untracked-files=no)" ] || die "uncommitted changes"
    git fetch -q origin main
    [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || die "push main first: the notice promises the source"
    gh release create "v$V" -R $R --target "$(git rev-parse HEAD)" --prerelease --latest=false \
        --title "Android 16 with Prism $V" --notes-file "$3" "${FILES[@]}" ;;
channel)
    for f in "${FILES[@]}"; do
        [ "$(online "$(basename "$f")")" = "$(stat -f %z "$f")" ] || die "$(basename "$f") is not online yet"
    done
    gh release upload ota-stable -R $R "$D/ota.json" "$D/ota.json.sig" --clobber
    t=$(mktemp -d); for f in ota.json ota.json.sig; do curl -sfL -m 30 -o "$t/$f" "$U/ota-stable/$f"; done
    cmp "$t/ota.json" "$D/ota.json" && cmp "$t/ota.json.sig" "$D/ota.json.sig" || die "the channel does not show the new files yet: look again in a minute" ;;
*) die "unknown command $cmd" ;;
esac
echo "PUBLISH OK ($cmd)"
