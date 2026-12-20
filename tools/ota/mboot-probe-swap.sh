#!/bin/bash
# MBOOT probe (2026-12-18): does the install's swap step end the session? The swap writes 0x5200 bytes over the
# first sectors of the running MTKUpgrade.bin on 3rd_rw (mw.b, ext4partload, mmc write.p.continue, as lines
# 127-129 of the apply script). Here the bytes written are the probe file's own bytes (plus the zeros the apply
# writes in the slack of its last block), so the file does not change.
#   hook   (OTASIM_PROBE_HOOK, after --probe pushed the file): finds the file's sector on 3rd_rw, checks it,
#          copies the file to /data/chroma/ota-probe/swap.bin and sets chroma_tx
#   clean  removes the copy and chroma_tx / chroma_rx / chroma_swaptok
# Run:  OTASIM_PROBE_TXT=tools/ota/mboot-probe-swap.txt OTASIM_PROBE_HOOK="bash tools/ota/mboot-probe-swap.sh hook" \
#       bash tools/ota-adb-sim.sh --probe
set -u
export LC_ALL=C
cd "$(dirname "$0")/../.." || exit 1
. ./chroma.conf 2>/dev/null; . tools/config.sh
A="$ADB -s $CHROMA_SERIAL"
rt() { timeout "${2:-120}" $A shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }
ENV() { ADB=$ADB python3 tools/mboot-env.py "$CHROMA_SERIAL" "$@"; }
TOK=Q7Z3K9W4
F=/data/vendor/3rd_rw/upgrade/MTKUpgrade.bin
D=/data/chroma/ota-probe
case "${1:-}" in
hook)
    size=$(rt "stat -c %s $F"); [ "$size" = 20512 ] || { echo "MTKUpgrade.bin size '$size', not 20512"; exit 1; }
    fsha=$(rt "sha256sum $F" | cut -c1-64)
    tokoff=$(rt "grep -boa $TOK $F" | cut -d: -f1); [ -n "$tokoff" ] || { echo "token not in the file"; exit 1; }
    rt "sync; echo 3 > /proc/sys/vm/drop_caches" >/dev/null
    hits=$(rt "grep -boa $TOK /dev/block/by-name/3rd_rw" 60 | cut -d: -f1)
    [ "$(echo "$hits" | grep -c .)" = 1 ] || { echo "token found $(echo "$hits" | grep -c .) times on 3rd_rw: $hits"; exit 1; }
    start=$((hits - tokoff))
    [ $((start % 4096)) = 0 ] || { echo "file start $start not block aligned"; exit 1; }
    sec=$((start / 512))
    psha=$(rt "dd if=/dev/block/by-name/3rd_rw bs=512 skip=$sec count=41 2>/dev/null | head -c 20512 | sha256sum" | cut -c1-64)
    [ "$psha" = "$fsha" ] || { echo "bytes at sector $sec are not the file ($psha vs $fsha)"; exit 1; }
    echo "MTKUpgrade.bin at 3rd_rw sector $sec ($(printf 0x%x $sec)), bytes checked"
    if [ -n "${SWAP_SRC:-}" ]; then
        # a different script swapped in, as the apply swaps in the rollback script (SWAP_SRC: a built probe file)
        [ "$(stat -f %z "$SWAP_SRC")" = 20512 ] || { echo "$SWAP_SRC is not 20512 bytes"; exit 1; }
        rt "mkdir -p $D" >/dev/null
        $A push "$SWAP_SRC" /data/local/tmp/probe-swap.bin >/dev/null || exit 1
        rt "mv /data/local/tmp/probe-swap.bin $D/swap.bin && chmod 644 $D/swap.bin && sync" >/dev/null
        want=$(shasum -a 256 "$SWAP_SRC" | cut -c1-64)
    else
        rt "mkdir -p $D && cp $F $D/swap.bin && sync" >/dev/null
        want=$fsha
    fi
    [ "$(rt "sha256sum $D/swap.bin" | cut -c1-64)" = "$want" ] || { echo "swap.bin differs"; exit 1; }
    echo "swap.bin: ${SWAP_SRC:-identical copy of the probe}"
    ENV set chroma_tx "setenv chroma_rx e; mw.b 0x25000000 0 0x5200; if ext4partload mmc 0:29 25000000 /chroma/ota-probe/swap.bin 0 5020; then setenv chroma_rx l; fi; if test \"\${chroma_rx}\" = l && mmc write.p.continue 0x25000000 3rd_rw $(printf 0x%x $sec) 0x5200 0; then setenv chroma_rx ok; fi" >/dev/null || exit 1
    ENV get | grep '^chroma_tx='
    echo "HOOK OK";;
clean)
    rt "rm -rf $D; sync"
    ENV set chroma_tx "" chroma_rx "" chroma_swaptok "" >/dev/null && echo "CLEAN OK";;
*) echo "usage: $0 hook|clean"; exit 2;;
esac
