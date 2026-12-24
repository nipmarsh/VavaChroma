#!/bin/sh
# Public Android 13 release files from the signed image (tools/aosp/sign-release.sh):
#   sh tools/make-release-a13.sh VERSION [--dry-run] [--no-kernel]   VERSION is MAJOR.MINOR.PATCH, e.g. 1.0.0
#   Default (public release): system + boot-release.img (VAVA's unmodified kernel + our ramdisk), NOTICE =
#   docs/release/NOTICE. The user decided 2026-12-17 (Q36 reversed): the kernel ships; VAVA's stock boot image
#   cannot start Android 13 (memory release-needs-own-boot), so a system-only install does not start.
#   --with-kernel: accepted, same as the default.
#   --no-kernel: system only, NOTICE = docs/release/NOTICE.no-kernel. NOT bootable alone: only for the parked
#   on-device boot build (docs/superpowers/specs/2026-12-19-on-device-boot-build-design.md).
#   VERSION 2.0.0 or later is Android 16 (straight from VAVA's Android 9, or from 1.0.0): its own version file
#   (ota-version-16.txt), boot (boot-a16-log.img, the boot of the 2.x updates) and text (docs/README-USB-16.txt):
#   CHROMA_IMAGES=.../rel16 CHROMA_BOOT_RELEASE=.../boot-a16-log.img sh tools/make-release-a13.sh 2.0.7
#   -> dist-a13/chroma-android16-VERSION.zip
# -> dist-a13/chroma-android13-VERSION.zip (MstarUpgrade.bin, README-USB.txt, NOTICE, chroma-toolbox.apk)
#    dist-a13/SHA256SUMS
# Inputs: $CHROMA_IMAGES/system-release.img, boot-release.img (tools/bootlog/build-boot-release.sh;
# default $CHROMA_BOOT_RELEASE or $CHROMA_IMAGES/boot-release.img), build/chroma-toolbox.apk
# (tools/build-apk.sh). The install file writes system + boot, formats cache and userdata, and turns the
# boot fallback off (--disarm), like tools/pack-usb.py --release. It never touches the bootloader or keys.
# No --fallback-install (2026-12-20): chroma-ota booted sets the boot-failure hook up at Android 13's first start.
set -e
_IMG=${CHROMA_IMAGES:-}   # an explicit CHROMA_IMAGES in the environment wins over chroma.conf
. "$(dirname "$0")/config.sh"
[ -n "$_IMG" ] && CHROMA_IMAGES=$_IMG
R=$CHROMA_REPO
V=; DRY=; NOKERNEL=   # the public release ships boot-release.img; --no-kernel only for the parked on-device boot build
for a in "$@"; do
    case "$a" in
        --dry-run) DRY=1 ;;
        --with-kernel) NOKERNEL= ;;
        --no-kernel) NOKERNEL=1 ;;
        -*) echo "unknown option '$a' (use --dry-run, --no-kernel)" >&2; exit 1 ;;
        *) [ -z "$V" ] || { echo "only one VERSION" >&2; exit 1; }; V=$a ;;
    esac
done
echo "$V" | grep -Eq '^(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){2}$' \
    || { echo "VERSION must be MAJOR.MINOR.PATCH (e.g. 1.0.0, no leading zeros), not '$V'" >&2; exit 1; }

DIST=${CHROMA_DIST:-$R/dist-a13}
case "$V" in
    0.*|1.*) A=13; OTAV=$R/tools/aosp/device/chroma/ota-version.txt; USBTXT=$R/docs/README-USB.txt ;;
    *) A=16; OTAV=$R/tools/aosp/device/chroma/ota-version-16.txt; USBTXT=$R/docs/README-USB-16.txt ;;
esac
ZIP=chroma-android$A-$V.zip
BOOT=${CHROMA_BOOT_RELEASE:-$CHROMA_IMAGES/boot-release.img}
WIPE=${CHROMA_USB_WIPE:-$CHROMA_DATA/usb-wipe}   # tools/make-usb-wipe.sh
APK=${CHROMA_TOOLBOX_APK:-$R/build/chroma-toolbox.apk}
SYS=$CHROMA_IMAGES/system-release.img

python3 "$R/tools/aosp/check-release.py" || { echo "release audit failed" >&2; exit 1; }

if [ -n "$DRY" ]; then
    echo "would write $DIST/$ZIP containing:"
    printf '  %s\n' MstarUpgrade.bin README-USB.txt NOTICE chroma-toolbox.apk
    if [ -n "$NOKERNEL" ]; then
        echo "(no kernel: system only, NOTICE without the kernel section; NOT bootable alone)"
    else
        echo "(MstarUpgrade.bin writes system and boot-release.img: $BOOT)"
    fi
    echo "would write $DIST/SHA256SUMS"
    exit 0
fi

[ -f "$SYS" ] || { echo "no system-release.img in $CHROMA_IMAGES (run tools/aosp/sign-release.sh)" >&2; exit 1; }
[ -n "$NOKERNEL" ] || [ -f "$BOOT" ] || { echo "no boot-release.img: $BOOT (sh tools/bootlog/build-boot-release.sh)" >&2; exit 1; }
[ -f "$APK" ] || { echo "no $APK (sh tools/build-apk.sh)" >&2; exit 1; }
[ -d "$WIPE" ] || { echo "no format images folder: $WIPE" >&2; exit 1; }
# The image must be the checked release image: sidecars written by tools/aosp/sign-release.sh
for e in build.prop listing.txt sha256; do
    [ -f "$CHROMA_IMAGES/system-release.$e" ] || { echo "no system-release.$e next to the image (run tools/aosp/sign-release.sh)" >&2; exit 1; }
done
(cd "$CHROMA_IMAGES" && { sha256sum -c system-release.sha256 || shasum -a 256 -c system-release.sha256; }) >/dev/null 2>&1 \
    || { echo "system-release.img or its sidecars do not match system-release.sha256: sign again" >&2; exit 1; }
python3 "$R/tools/aosp/check-release.py" --image-check "$CHROMA_IMAGES/system-release.build.prop" \
    "$CHROMA_IMAGES/system-release.listing.txt" >&2 || { echo "system-release.img is not a user/release-keys image" >&2; exit 1; }
# The OTA serial in the image must be the one in the sources (a stale build would ship the wrong serial).
WANTSER=$(awk 'NR == 1 { print $2 }' "$OTAV" 2>/dev/null)
GOTSER=$(sed -n 's/^ro\.chroma\.ota\.serial=//p' "$CHROMA_IMAGES/system-release.build.prop" | tail -n 1)
[ -n "$WANTSER" ] && [ "$GOTSER" = "$WANTSER" ] || {
    echo "system-release.img has ro.chroma.ota.serial='$GOTSER', $(basename "$OTAV") says '$WANTSER': build and sign again" >&2; exit 1; }
# The version About and Software update show (ro.chroma.version) must be the sources' and this release's.
WANTVER=$(awk 'NR == 1 { print $1 }' "$OTAV" 2>/dev/null)
GOTVER=$(sed -n 's/^ro\.chroma\.version=//p' "$CHROMA_IMAGES/system-release.build.prop" | tail -n 1)
[ -n "$WANTVER" ] && [ "$GOTVER" = "$WANTVER" ] || {
    echo "system-release.img has ro.chroma.version='$GOTVER', $(basename "$OTAV") says '$WANTVER': build and sign again" >&2; exit 1; }
[ "$V" = "$WANTVER" ] || {
    echo "release $V asked, but $(basename "$OTAV") says '$WANTVER' (the image shows that version): fix one of them" >&2; exit 1; }
if [ -n "$(find "$CHROMA_IMAGES" -maxdepth 1 -name 'system-*.img' ! -name system-release.img ! -name system-release-ota.img -newer "$SYS")" ]; then
    echo "system-release.img is older than another system-*.img: sign the newest build first" >&2; exit 1
fi
if [ -z "$NOKERNEL" ]; then
    python3 "$R/tools/aosp/check-release.py" --boot-check "$BOOT" $A >&2 || { echo "boot image is not the release one" >&2; exit 1; }
fi
NOTICE=$R/docs/release/NOTICE; [ -n "$NOKERNEL" ] && NOTICE=$R/docs/release/NOTICE.no-kernel
for f in "$USBTXT" "$NOTICE"; do
    [ -f "$f" ] || { echo "missing $f" >&2; exit 1; }
done

bar() { # args: done label total
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80); w=$((cols / 3)); [ "$w" -gt 50 ] && w=50; [ "$w" -lt 10 ] && w=10
    p=0; [ "$3" -gt 0 ] && p=$(($1 * 100 / $3)); [ "$p" -gt 100 ] && p=100
    f=$((p * w / 100)); b=$(printf '%*s' "$f" '' | tr ' ' '#'); d=$(printf '%*s' $((w - f)) '' | tr ' ' '.')
    printf '\r\033[K%s' "$(printf '%s [%s%s] %3d%%  %d / %d MB' "$2" "$b" "$d" "$p" $(($1 / 1048576)) $(($3 / 1048576)) | cut -c1-$((cols - 1)))"
}

S=$(mktemp -d "${TMPDIR:-/tmp}/relA13.XXXXXX"); trap 'rm -rf "$S"' EXIT
mkdir -p "$S/img" "$S/zip" "$DIST"
ln -s "$SYS" "$S/img/system.img"
PARTS=system,boot; WANTB=$BOOT
[ -n "$NOKERNEL" ] && { PARTS=system; WANTB=/dev/null; } || ln -s "$BOOT" "$S/img/boot.img"
fsize() { wc -c < "$1" | tr -d ' '; }
WANT=$(( $(fsize "$SYS") + $(fsize "$WANTB") + 40 * 1048576 ))
CHROMA_PACK_PROGRESS="$S/progress" python3 "$R/tools/mstar-pack.py" restore "$S/zip/MstarUpgrade.bin" "$S/img" --parts=$PARTS \
    --format-data="$WIPE" --disarm > "$S/pack.log" 2>&1 &
PID=$!
while kill -0 $PID 2>/dev/null; do
    n=0; for t in "$S/zip/MstarUpgrade.bin.part" "$S/zip/MstarUpgrade.bin"; do [ -f "$t" ] && n=$(fsize "$t"); done
    K=; [ -f "$S/progress" ] && read -r K _ SD ST < "$S/progress" || true
    if [ "$n" -eq 0 ] && [ "$K" = scan ] && [ "${ST:-0}" -gt 0 ]; then
        bar "$SD" "Scan " "$ST"       # the packer reads the big empty data image first
    else
        [ "$n" -ge "$WANT" ] && n=$((WANT - 1))
        bar "$n" "Pack " "$WANT"
    fi
    sleep 1
done
wait $PID || { printf '\nPACK FAILED:\n'; tail -n 5 "$S/pack.log"; exit 1; }
n=$(fsize "$S/zip/MstarUpgrade.bin"); bar "$n" "Pack " "$n"; echo

cp "$USBTXT" "$S/zip/README-USB.txt"; cp "$APK" "$S/zip/"; cp "$NOTICE" "$S/zip/NOTICE"
rm -f "$DIST/$ZIP"
(cd "$S/zip" && exec zip -q -X "$S/$ZIP" MstarUpgrade.bin README-USB.txt NOTICE chroma-toolbox.apk) &
PID=$!; WANT=$((n * 55 / 100))      # the zip is a bit over half of the install file (1.0.0: 52 %)
while kill -0 $PID 2>/dev/null; do
    z=0; for t in "$S/$ZIP" "$S"/zi??????; do [ -f "$t" ] && z=$(fsize "$t"); done
    [ "$z" -ge "$WANT" ] && z=$((WANT - 1))
    bar "$z" "Zip  " "$WANT"; sleep 1
done
wait $PID || { echo "ZIP FAILED" >&2; exit 1; }
mv "$S/$ZIP" "$DIST/$ZIP"; z=$(fsize "$DIST/$ZIP"); bar "$z" "Zip  " "$z"; echo
LIST=$(unzip -Z1 "$DIST/$ZIP" | sort | tr '\n' ' ')
[ "$LIST" = "MstarUpgrade.bin NOTICE README-USB.txt chroma-toolbox.apk " ] || { echo "unexpected zip content: $LIST" >&2; exit 1; }
unzip -lv "$DIST/$ZIP" | awk 'NF>=8 && $1 ~ /^[0-9]+$/ {printf "  %12d  %s\n", $1, $NF}'
(cd "$DIST" && { sha256sum "$ZIP" 2>/dev/null || shasum -a 256 "$ZIP"; } > SHA256SUMS)
cat "$DIST/SHA256SUMS"
echo "RELEASE FILES OK: $DIST/$ZIP"
