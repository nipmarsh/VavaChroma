#!/bin/bash
# Rehearses the test-only update from a USB stick (tools/bootlog/otatest.c) with real mounts in a Linux container.
# Not a unit test: needs Docker (privileged) and zig. Run it when no build is running.   sh tools/tests/otatest-linux.sh
set -e
cd "$(dirname "$0")/../.."; . tools/config.sh; chroma_docker
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
zig cc -target x86_64-linux-musl -static -Os '-DOT_SYS="/uevent"' -DOT_WAIT=2 -o "$T/x" tools/bootlog/otatest.c tools/tests/otatest-linux.c
tar -C "$T" -cf - x | docker run --rm -i --privileged --platform linux/amd64 "$CHROMA_DOCKER_IMAGE" bash -c '
set -e; tar -C / -xf -; echo PARTNAME=userdata > /uevent
truncate -s 200M /u.img; truncate -s 100M /s.img
mkfs.ext4 -q -F /u.img; command -v mkfs.vfat >/dev/null || { echo "no mkfs.vfat in the image"; exit 3; }; mkfs.vfat -F 32 /s.img >/dev/null
L=$(losetup -f --show /u.img); S=$(losetup -f --show /s.img); trap "losetup -d $L $S" EXIT
mkdir -p /m; mount $L /m; mkdir -p /m/chroma/ota/incoming; chown 10077:10078 /m/chroma/ota/incoming; chmod 700 /m/chroma/ota/incoming; umount /m
mount $S /m; mkdir /m/chroma-ota-test; cd /m/chroma-ota-test
for f in ota.json ota.json.sig boot.img ota-apply.bin; do head -c 9000 /dev/urandom > $f; done; head -c 40000000 /dev/urandom > system.img; : > DELIVER
sha256sum * | grep -v DELIVER > /sums; cd /; umount /m
mknod /dev/mmcblk0p29 b $(stat -c "0x%t 0x%T" $L); mknod /dev/sda1 b $(stat -c "0x%t 0x%T" $S)
unshare --pid --fork --mount-proc /x
mount $S /m; ls /m/chroma-ota-test; cat /m/chroma-ota-test/result.txt; umount /m
mount $L /m; cd /m/chroma/ota/incoming; sha256sum -c /sums; cd /; umount /m; echo REHEARSAL OK'
