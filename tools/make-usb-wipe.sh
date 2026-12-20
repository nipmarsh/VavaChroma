#!/bin/sh
# Makes the two empty file systems the release install writes to the projector (once):
#   sh tools/make-usb-wipe.sh [OUT]          OUT defaults to $CHROMA_USB_WIPE or $CHROMA_DATA/usb-wipe
# -> OUT/userdata.img (27,547,791,360 bytes) and OUT/cache.img (1,048,576,000 bytes): empty ext4, the exact size of
#    the projector's userdata and cache partitions, with Android 9's ext4 features (no metadata_csum, no 64bit:
#    Android 13 and the bootloader's ext4load both read them). Sparse files: they take almost no disk space.
# tools/make-release-a13.sh reads them (it writes only their non-zero parts to the projector).
# Needs mke2fs (Linux: package e2fsprogs; macOS: brew install e2fsprogs).
set -eu
. "$(dirname "$0")/config.sh"
OUT=${1:-${CHROMA_USB_WIPE:-$CHROMA_DATA/usb-wipe}}
MKE2FS=$(command -v mke2fs || true)
for m in /opt/homebrew/opt/e2fsprogs/sbin/mke2fs /usr/local/opt/e2fsprogs/sbin/mke2fs /sbin/mke2fs /usr/sbin/mke2fs; do
    [ -n "$MKE2FS" ] && break; [ -x "$m" ] && MKE2FS=$m
done
[ -n "$MKE2FS" ] || { echo "mke2fs not found (Linux: install e2fsprogs; macOS: brew install e2fsprogs)" >&2; exit 1; }
mkdir -p "$OUT"
FEATURES=has_journal,ext_attr,resize_inode,dir_index,filetype,extent,flex_bg,sparse_super,large_file,huge_file,uninit_bg,dir_nlink,extra_isize

make() {   # name blocks(4 KiB) inodes partition-bytes (the file has the partition's exact size)
    f=$OUT/$1.img
    [ -e "$f" ] && { echo "$f already exists: keeping it" >&2; return 0; }
    rm -f "$f.part"
    "$MKE2FS" -q -F -t ext4 -O none -O "$FEATURES" -b 4096 -I 256 -N "$3" -m 5 -G 16 -L "$1" \
        -E root_owner=0:0,lazy_itable_init=1 "$f.part" "$2"
    truncate -s "$4" "$f.part"   # userdata: the partition is 3 blocks larger than its file system (zeros)
    mv "$f.part" "$f"
    echo "$f: $(wc -c < "$f" | tr -d ' ') bytes"
}
make userdata 6725532 1684256 27547791360
make cache 256000 64000 1048576000
echo "USB WIPE READY: $OUT"
