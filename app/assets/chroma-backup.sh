#!/system/bin/sh
# Chroma Toolbox "Back up to USB": copies the projector's partitions to the USB stick and builds from them the
# file that restores VAVA's Android 9. Run as root by the toolbox (local ADB, then su). Reads the eMMC, writes only
# to the stick and to the status file. Nothing on the projector changes.
#   chroma-backup.sh start STICK_DIR STATUS_FILE   (STICK_DIR: /mnt/media_rw/<id>)
# Next to this script: restore-header.bin, restore-tail.bin.gz, restore-layout.txt (tools/mstar-pack.py restore
# --template): the restore file's fixed parts; the partitions listed in the layout go between them.
#
# Result on the stick, chroma-backup/:
#   MstarUpgrade.bin   the restore file (boot, recovery, dtb, vbmeta_a, vendor, system, tvservice; user data
#                      emptied), the same bytes as `mstar-pack.py restore BACKUP --format-data --disarm`
#   <name>.img         every other partition except user data (bootloader, keys, calibration), for the record
#   backup-log.txt     "OK  name  size  sha1" for every partition, as read from the projector
#   backup-ok.txt      written last: the backup is complete and checked
# The work happens in chroma-backup.tmp, renamed chroma-backup at the very end; an older chroma-backup is kept
# as chroma-backup-<date>.
#
# Status file, one line, rewritten every second (the toolbox takes a status older than 15 s for a dead run):
#   STEP <n> <done KB> <total KB> <item> <items> <name>
#     1 check the stick, 2 copy, 3 read back and compare, 4 finish
#   DONE <folder> install=yes|no      (install: an Android 13 install file is already at the stick's root)
#   FAIL <step> <reason>
# KB everywhere: this shell counts in 32 bits. Byte sizes (above 2 GiB here) are never put in $(( )): b2kb turns
# a byte count into KB with awk (64-bit doubles, exact far beyond these sizes); 4 KiB blocks are KB / 4.

ME=$0
PIDF=/data/local/tmp/chroma-backup.pid
if [ "$1" = start ]; then
    if [ -f $PIDF ] && kill -0 "$(cat $PIDF)" 2>/dev/null; then echo started; exit 0; fi   # already running
    rm -f "$3"
    # run a private copy: the toolbox rewrites $ME each time Start is pressed, and a shell reads its script as
    # it goes (a rewrite in the middle broke the end of a run)
    RUN=/data/local/tmp/chroma-backup-run.sh
    cp "$ME" $RUN || { echo "did not start: cannot copy the script"; exit 1; }
    # leave the ADB session entirely: adbd kills what is left in it when the toolbox closes the stream
    setsid sh $RUN run "$2" "$3" "$(dirname "$ME")" </dev/null >"$3.log" 2>&1 &
    # return only once the copy runs on its own (closing the stream earlier kills it before it detaches)
    i=0
    while [ ! -f "$3" ] && [ $i -lt 40 ]; do sleep 0.25; i=$((i + 1)); done
    [ -f "$3" ] && echo started || echo "did not start: $(cat "$3.log")"
    exit 0
fi
[ "$1" = run ] || { echo "usage: $ME start STICK_DIR STATUS_FILE"; exit 1; }
STICK=$2; ST=$3; T=$4
echo $$ > $PIDF

STEP=1
b2kb() { awk -v b="$1" 'BEGIN { printf "%.0f", int(b / 1024) }'; }   # bytes -> KB, no 32-bit overflow
status() { echo "$*" > "$ST.new" && mv "$ST.new" "$ST"; }
fail() { status "FAIL $STEP $*"; rm -f $PIDF; exit 1; }
# waits for background job $1, rewriting status $2 every second ("@": done KB, from $BASE plus the size of
# file $3 if given)
follow() {
    while kill -0 $1 2>/dev/null; do
        n=0; [ -n "$3" ] && n=$(b2kb "$(stat -c %s "$3" 2>/dev/null || echo 0)")
        status "$(echo "$2" | sed "s/@/$((BASE + n))/")"
        sleep 1
    done
    wait $1
}
status "STEP 1 0 0 0 0 stick"   # the start command waits for this file

# ---- 1. check the stick and the partitions ----
BY=$(ls -d /dev/block/platform/*/by-name 2>/dev/null | head -1)
[ -d "$BY" ] || fail "the partition list was not found"
[ -d "$STICK" ] || fail "the USB stick was not found"
for f in restore-header.bin restore-tail.bin.gz restore-layout.txt; do
    [ -f "$T/$f" ] || fail "$f is missing from the toolbox (reinstall it)"
done
dev() { case $1 in mmcblk0boot*) echo /dev/block/$1 ;; *) echo $BY/$1 ;; esac; }
kb() { b2kb "$(blockdev --getsize64 $(dev $1))"; }
RPARTS=$(awk '$1 == "part" {print $2}' $T/restore-layout.txt)
OTHER=""
for p in $(ls $BY); do
    case " userdata cache $(echo $RPARTS) " in *" $p "*) ;; *) OTHER="$OTHER $p" ;; esac
done
for b in mmcblk0boot0 mmcblk0boot1; do [ -b /dev/block/$b ] && OTHER="$OTHER $b"; done
# the restore file's layout is this model's: every partition must have exactly its size
for p in $RPARTS; do
    want=$(awk -v p=$p '$1 == "part" && $2 == p {print $4}' $T/restore-layout.txt)
    have=$(blockdev --getsize64 $(dev $p)) || fail "cannot read the size of $p"
    [ "$have" = "$want" ] || fail "$p is $have bytes, the restore file expects $want: not a VAVA Chroma layout"
done
TAILKB=$(b2kb "$(awk '$1 == "tail" {print $3}' $T/restore-layout.txt)")
TOTAL=$((TAILKB + 16))
for p in $OTHER $RPARTS; do TOTAL=$((TOTAL + $(kb $p))); done
COUNT=$(($(echo $OTHER $RPARTS | wc -w) + 1))   # + the formatted user data
FREE=$(df -k "$STICK" | tail -1 | awk '{print $4}')
[ "$FREE" -gt $((TOTAL + 65536)) ] || fail "not enough room on the USB stick: $((TOTAL / 1024)) MB needed, $((FREE / 1024)) MB free"
OUT=$STICK/chroma-backup.tmp
rm -rf "$OUT"
mkdir -p "$OUT" || fail "cannot write to the USB stick"
LOG=$OUT/backup-log.txt
BIN=$OUT/MstarUpgrade.bin

# ---- 2. copy ----
STEP=2; BASE=0; I=0
for p in $OTHER; do
    I=$((I + 1))
    # the checksum of exactly the bytes copied: some of these partitions change while the projector runs
    # (eeprom_a every few seconds), so reading them again later would not give the same bytes
    ( dd if=$(dev $p) bs=1048576 2>/dev/null | tee $OUT/$p.img | sha1sum | cut -d' ' -f1 > $OUT/$p.sha1 ) &
    follow $! "STEP 2 @ $TOTAL $I $COUNT $p" $OUT/$p.img || fail "the copy of $p failed"
    BASE=$((BASE + $(kb $p)))
done
# the restore file: header, the partitions, the formatted user data; its checksum is taken on the way
cp $T/restore-header.bin $BIN || fail "cannot write to the USB stick"
{ for p in $RPARTS; do dd if=$(dev $p) bs=1048576 2>/dev/null; done; zcat $T/restore-tail.bin.gz; } |
    tee -a $BIN | cksum -H -L -P -N > $OUT/.bcrc &
PIPE=$!
B0=$BASE
while kill -0 $PIPE 2>/dev/null; do
    n=$(b2kb "$(stat -c %s $BIN)")   # includes the 16 KiB header
    at=16; name=data; k=$I
    for p in $RPARTS; do
        k=$((k + 1)); s=$(kb $p)
        if [ $n -lt $((at + s)) ]; then name=$p; break; fi
        at=$((at + s))
    done
    [ $name = data ] && k=$COUNT
    status "STEP 2 $((B0 + n)) $TOTAL $k $COUNT $name"
    sleep 1
done
wait $PIPE || fail "the copy into the restore file failed"
bcrc=$(cut -d' ' -f1 $OUT/.bcrc); rm -f $OUT/.bcrc
[ ${#bcrc} = 8 ] || fail "the restore file's checksum could not be computed"
# footer: 12345678, crc32(header) and crc32(data) little-endian, then the header's first 16 bytes
le() { printf "\\$(printf %o $((0x$(echo $1 | cut -c7-8))))\\$(printf %o $((0x$(echo $1 | cut -c5-6))))\\$(printf %o $((0x$(echo $1 | cut -c3-4))))\\$(printf %o $((0x$(echo $1 | cut -c1-2))))"; }
hcrc=$(awk '$1 == "hcrc" {print $2}' $T/restore-layout.txt)
{ printf 12345678; le $hcrc; le $bcrc; head -c 16 $T/restore-header.bin; } >> $BIN
sync

# ---- 3. read everything back from the stick and compare with the projector ----
STEP=3; BASE=0; I=0
echo 3 > /proc/sys/vm/drop_caches
check() {   # check NAME KB SOURCE STICK_CMD: the sha1 of STICK_CMD's output must match SOURCE's; sets $a
    I=$((I + 1))   # SOURCE: a command, or the file holding the sha1 taken while copying
    if [ -f "$3" ]; then cp "$3" $OUT/.a
    else ( eval "$3" | sha1sum | cut -d' ' -f1 > $OUT/.a ) &
        follow $! "STEP 3 @ $TOTAL $I $COUNT $1" || fail "cannot read $1"; fi
    ( eval "$4" | sha1sum | cut -d' ' -f1 > $OUT/.b ) &
    follow $! "STEP 3 @ $TOTAL $I $COUNT $1" || fail "cannot read $1 back from the USB stick"
    a=$(cat $OUT/.a); b=$(cat $OUT/.b); rm -f $OUT/.a $OUT/.b
    [ -n "$a" ] && [ "$a" = "$b" ] || fail "$1: the copy read back from the USB stick is not what was written (faulty stick?)"
    BASE=$((BASE + $2))
}
for p in $OTHER; do
    d=$(dev $p); s=$(blockdev --getsize64 $d)
    [ "$(stat -c %s $OUT/$p.img)" = "$s" ] || fail "$p: incomplete on the USB stick (stick full or removed?)"
    check $p $(b2kb $s) $OUT/$p.sha1 "cat $OUT/$p.img"
    rm -f $OUT/$p.sha1
    echo "OK  $p  $s  $a" >> $LOG
done
# in the restore file: each partition at its place, compared with the projector (these don't change while it
# runs); 4 KiB blocks: the offsets pass 2 GiB
blk=4   # the 16 KiB header
for p in $RPARTS; do
    d=$(dev $p); s=$(blockdev --getsize64 $d); c=$(( $(b2kb $s) / 4 ))
    check $p $(b2kb $s) "cat $d" "dd if=$BIN bs=4096 skip=$blk count=$c 2>/dev/null"
    echo "OK  $p  $s  $a" >> $LOG
    blk=$((blk + c))
done
c=$((TAILKB / 4))
check data $TAILKB "zcat $T/restore-tail.bin.gz" "dd if=$BIN bs=4096 skip=$blk count=$c 2>/dev/null"
blk=$((blk + c))
[ "$(dd if=$BIN bs=4096 skip=$blk 2>/dev/null | head -c 8)" = 12345678 ] || fail "the restore file's end is wrong"

# ---- 4. finish ----
STEP=4
status "STEP 4 $TOTAL $TOTAL $COUNT $COUNT finish"
{
    echo "Chroma Toolbox backup $(date '+%Y-%m-%d %H:%M:%S')"
    echo "fingerprint=$(getprop ro.build.fingerprint)"
    echo "display=$(getprop ro.build.display.id)"
    echo "android=$(getprop ro.build.version.release)"
    echo "partitions=$((COUNT - 1)) kb=$TOTAL restore_crc=$bcrc"
    echo "log_sha1=$(sha1sum $LOG | cut -d' ' -f1)"
} > $OUT/backup-ok.txt
sync
NAME=$STICK/chroma-backup
[ -d "$NAME" ] && mv "$NAME" "$NAME-$(date +%Y%m%d-%H%M%S)"
mv "$OUT" "$NAME" || fail "cannot rename the backup folder"
sync
# which step comes next: an Android 13 install file already at the stick's root or not
I=no; [ -f "$STICK/MstarUpgrade.bin" ] && [ "$(b2kb "$(stat -c %s "$STICK/MstarUpgrade.bin")")" -gt 976562 ] && I=yes
status "DONE $NAME install=$I"
rm -f $PIDF
