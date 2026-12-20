#!/bin/bash
# Read-only MBOOT probe of the OTA copy path (2026-12-18). Nothing is written to any partition by MBOOT:
# only ext4partload / ext4load (reads from userdata) and mmc read.p (reads boot) into RAM, then cmp.b.
#   setup    test files in /data/chroma/ota-probe and the five test commands chroma_ta..te in the env
#   result   prints chroma_ra..re
#   clean    removes the test files and every chroma_t?/chroma_r? key
# Run the probe itself between setup and result:
#   OTASIM_PROBE_TXT=tools/ota/mboot-probe-read.txt bash tools/ota-adb-sim.sh --probe
#
# Tests (result keys):
#   ra  ext4partload at offset 0x2000000 (the 2nd system chunk) returns the bytes at that offset
#   rb  ext4partload at offset 0x42000000 (the last system chunk of a 1.1 GB file)
#   rc  a full 0x2000000-byte chunk read: its last 16 bytes are the file's at 0x3fffff0
#   rd  boot partition (first 8 MiB, mmc read.p) equals boot-log3.img read by ext4partload
#   re  unit of mmc read.p.continue's offset: blk (512-byte blocks), byte, or e (command failed)
# Values: ok, bad (read but different), l (loaded, marker load failed), e (the read failed).
set -u
export LC_ALL=C
cd "$(dirname "$0")/../.." || exit 1
. ./chroma.conf 2>/dev/null; . tools/config.sh
A="$ADB -s $CHROMA_SERIAL"
rt() { timeout "${2:-120}" $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }
ENV() { ADB=$ADB python3 tools/mboot-env.py "$CHROMA_SERIAL" "$@"; }
D=/data/chroma/ota-probe
F=/chroma/ota-probe
BOOT=${BOOT_IMG:-$CHROMA_DATA/a13/boot-log3.img}
P="ext4partload mmc 0:29"
L="ext4load mmc 0:29"

case "${1:-}" in
setup)
    [ -f "$BOOT" ] || { echo "no $BOOT"; exit 1; }
    rt "mkdir -p $D && chmod 755 $D" >/dev/null
    echo "1/4 test file t.bin (0x44000000 bytes of zeros with 4 markers) ..."
    rt "dd if=/dev/zero of=$D/t.bin bs=1048576 count=1088 2>/dev/null; sync; ls -l $D/t.bin" 300
    for m in 0:0 1:33554432 2:67108848 3:1107296256; do
        n=${m%%:*}; off=${m#*:}
        rt "printf CHROMA-MARKER-$n- > $D/m$n.bin && dd if=$D/m$n.bin of=$D/t.bin bs=1 seek=$off conv=notrunc 2>/dev/null"
    done
    rt "sync; stat -c %s $D/t.bin; for n in 0 1 2 3; do od -c $D/m\$n.bin | head -1; done"
    echo "2/4 boot image copy ..."
    $A push "$BOOT" /data/local/tmp/probe-boot.img >/dev/null || exit 1
    rt "mv /data/local/tmp/probe-boot.img $D/boot.img && chmod 644 $D/* && sync && ls -l $D/"
    echo "3/4 does the running boot partition start with boot-log3? (8 MiB, from Android)"
    h1=$(rt "head -c 8388608 /dev/block/by-name/boot | sha256sum" | cut -c1-16)
    h2=$(head -c 8388608 "$BOOT" | shasum -a 256 | cut -c1-16)
    echo "   partition $h1  file $h2  $([ "$h1" = "$h2" ] && echo SAME || echo DIFFERENT)"
    echo "4/4 env test commands ..."
    ENV set \
      chroma_ta "setenv chroma_ra e; if $P 25000000 $F/t.bin 2000000 10; then setenv chroma_ra l; fi; if test \"\${chroma_ra}\" = l && $L 0x26000000 $F/m1.bin 10 && cmp.b 0x25000000 0x26000000 10; then setenv chroma_ra ok; elif test \"\${chroma_ra}\" = l && $L 0x26000000 $F/m1.bin 10; then setenv chroma_ra bad; fi" \
      chroma_tb "setenv chroma_rb e; if $P 25000000 $F/t.bin 42000000 10; then setenv chroma_rb l; fi; if test \"\${chroma_rb}\" = l && $L 0x26000000 $F/m3.bin 10 && cmp.b 0x25000000 0x26000000 10; then setenv chroma_rb ok; elif test \"\${chroma_rb}\" = l && $L 0x26000000 $F/m3.bin 10; then setenv chroma_rb bad; fi" \
      chroma_tc "setenv chroma_rc e; if $P 25000000 $F/t.bin 2000000 2000000; then setenv chroma_rc l; fi; if test \"\${chroma_rc}\" = l && $L 0x26000000 $F/m2.bin 10 && cmp.b 0x26fffff0 0x26000000 10; then setenv chroma_rc ok; elif test \"\${chroma_rc}\" = l && $L 0x26000000 $F/m2.bin 10; then setenv chroma_rc bad; fi" \
      chroma_td "setenv chroma_rd e; if $P 25000000 $F/boot.img 0 800000 && mmc read.p 0x26000000 boot 0x800000; then setenv chroma_rd l; fi; if test \"\${chroma_rd}\" = l && cmp.b 0x25000000 0x26000000 800000; then setenv chroma_rd ok; elif test \"\${chroma_rd}\" = l; then setenv chroma_rd bad; fi" \
      chroma_te "setenv chroma_re e; if mmc read.p.continue 0x26000000 boot 0x8 0x200 0; then setenv chroma_re l; fi; if test \"\${chroma_re}\" = l && $P 25000000 $F/boot.img 1000 200 && cmp.b 0x25000000 0x26000000 200; then setenv chroma_re blk; elif test \"\${chroma_re}\" = l && $P 25000000 $F/boot.img 8 200 && cmp.b 0x25000000 0x26000000 200; then setenv chroma_re byte; elif test \"\${chroma_re}\" = l; then setenv chroma_re other; fi" \
      || exit 1
    ENV get | grep -E '^chroma_t[a-e]=' | cut -c1-120
    # the commands must stay read-only
    ENV get | grep -E '^chroma_t[a-e]=' | grep -qiE 'write|erase|filepartload|saveenv|reset' && { echo "NOT READ-ONLY"; exit 1; }
    echo "SETUP OK";;
result)
    ENV get | grep -E '^chroma_r[a-e]=' || echo "no results";;
clean)
    rt "rm -rf $D; sync"
    ENV set chroma_ta "" chroma_tb "" chroma_tc "" chroma_td "" chroma_te "" \
            chroma_ra "" chroma_rb "" chroma_rc "" chroma_rd "" chroma_re "" && echo "CLEAN OK";;
*) echo "usage: $0 setup|result|clean"; exit 2;;
esac
