#!/bin/bash
# MBOOT probe (2026-12-18): does a partition write in an OAD session send the projector to standby after its reset?
# The one write rewrites the boot partition with its own bytes: boot.img is pushed only after the whole running boot
# partition (its first 15,226,880 bytes) is checked equal to it. Trail marks: P (script start), W<result> (after the
# write), then bootcmd's b<cid><fail> / k.
#   setup    pushes boot.img, checks it equals the partition, sets chroma_tw
#   clean    removes the test file and chroma_tw / chroma_rw
# Run between them:  OTASIM_PROBE_TXT=tools/ota/mboot-probe-bootsame.txt bash tools/ota-adb-sim.sh --probe
set -u
export LC_ALL=C
cd "$(dirname "$0")/../.." || exit 1
. ./chroma.conf 2>/dev/null; . tools/config.sh
A="$ADB -s $CHROMA_SERIAL"
rt() { timeout "${2:-120}" $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }
ENV() { ADB=$ADB python3 tools/mboot-env.py "$CHROMA_SERIAL" "$@"; }
D=/data/chroma/ota-probe
BOOT=${BOOT_IMG:-$CHROMA_DATA/a13/boot-log3.img}
SIZE=$(stat -f %z "$BOOT")
[ "$SIZE" = 15226880 ] || { echo "unexpected boot size $SIZE"; exit 1; }

case "${1:-}" in
setup)
    h=$(shasum -a 256 "$BOOT" | cut -c1-64)
    p=$(rt "head -c $SIZE /dev/block/by-name/boot | sha256sum" | cut -c1-64)
    [ "$h" = "$p" ] || { echo "boot partition ($p) is NOT $BOOT ($h): stop"; exit 1; }
    echo "boot partition = $(basename "$BOOT") (sha $h)"
    rt "mkdir -p $D" >/dev/null
    $A push "$BOOT" /data/local/tmp/probe-boot.img >/dev/null || exit 1
    rt "mv /data/local/tmp/probe-boot.img $D/boot.img && chmod 644 $D/boot.img && sync"
    d=$(rt "sha256sum $D/boot.img" | cut -c1-64)
    [ "$d" = "$h" ] || { echo "pushed copy differs: stop"; exit 1; }
    ENV set chroma_tw "setenv chroma_rw e; if ext4partload mmc 0:29 25000000 /chroma/ota-probe/boot.img 0 e85800; then setenv chroma_rw l; fi; if test \"\${chroma_rw}\" = l && mmc write.p.continue 0x25000000 boot 0x0 0xe85800 0; then setenv chroma_rw ok; fi" || exit 1
    ENV get chroma_tw
    echo "SETUP OK";;
clean)
    p=$(rt "head -c $SIZE /dev/block/by-name/boot | sha256sum" | cut -c1-64)
    [ "$p" = "$(shasum -a 256 "$BOOT" | cut -c1-64)" ] && echo "boot partition unchanged" || echo "WARNING: boot partition changed ($p)"
    rt "rm -rf $D; sync"
    ENV set chroma_tw "" chroma_rw "" && echo "CLEAN OK";;
*) echo "usage: $0 setup|clean"; exit 2;;
esac
