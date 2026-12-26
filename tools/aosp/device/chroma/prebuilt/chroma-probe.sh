#!/system/bin/sh
# VAVA Chroma probe helper (runs as root from chroma-probe.rc)
P=/data/chroma/probe
L=/data/chroma/a16log
TOOL=/data/chroma/tool
# Test builds (ro.debuggable=1) keep crash logs and network adb; release builds have neither.
DEBUG=$(getprop ro.debuggable)
log() {
    /system/bin/log -t ChromaProbe "$*"
    [ "$DEBUG" = 1 ] && { echo "$(date) $*" >> $L/probe.log; sync; }
    return 0   # "cmd && log ok || log failed" printed both lines on release builds (2026-12-23)
}
# Prism first setup (SetupActivity, a HOME screen shipped disabled). Same rule as SetupDone.existingOwner in
# Prism/core: prism_setup_done unset, prism_setup_step unset and general_language set (only a setup writes it)
# means a projector set up before Prism's wizard existed: mark it done, it never sees setup again.
# Then SetupActivity is enabled while setup is not done and disabled once it is. VAVA's own wizard is not
# shipped any more; if an old image still has it, keep it disabled (it is a HOME screen). No key is sent.
prism_setup() {
    SA=org.prism.projector/.SetupActivity
    d=$(settings get global prism_setup_done); [ "$d" = null ] && d=
    if [ -z "$d" ]; then
        st=$(settings get global prism_setup_step); [ "$st" = null ] && st=
        lg=$(settings get global general_language); [ "$lg" = null ] && lg=
        if [ -z "$st" ] && [ -n "$lg" ]; then
            if settings put global prism_setup_done 1; then
                d=1; log "setup: existing owner (language $lg), prism_setup_done=1"
            else
                log "setup: existing owner but settings put prism_setup_done FAILED"
            fi
        fi
    fi
    if [ "$d" = 1 ]; then
        o=$(pm disable $SA 2>&1) && log "setup: done, SetupActivity disabled" \
            || log "setup: done, pm disable SetupActivity FAILED: $o"
    else
        o=$(pm enable $SA 2>&1) && log "setup: not done, SetupActivity enabled" \
            || log "setup: not done, pm enable SetupActivity FAILED: $o"
    fi
    pm disable com.smc.gf.bootwizard/.MainActivity >/dev/null 2>&1
}
# Boot jobs that VavaMenu's always-running app did (VavaMenu is no longer in the image):
# - screen sharing: the AirPlay receiver names itself from System eshare_device_name, else VAVAProjector-NNNN or
#   EShare-NNNN; give it "VAVA Chroma" unless the user named it. AirPlay mode 1 announces pairing support: in mode 0
#   a current Mac skips pairing yet the app mixes the pairing secret into the video key (black mirrored picture).
# - Android 9 let any app open a screen from the background; Android 13 only lets apps that may "display over other
#   apps". VAVA's apps rely on it (AirPlay opens its mirroring screen when a Mac or iPhone connects).
vava_apps_boot() {
    local n p
    n=$(settings get system eshare_device_name)
    case "$n" in ""|null|EShare-*) settings put system eshare_device_name "VAVA Chroma" \
        && log "screen sharing name set" || log "screen sharing name: settings failed" ;; esac
    [ "$(settings get system eshare_airplay_mode)" = 1 ] || { settings put system eshare_airplay_mode 1 \
        && log "AirPlay mode 1" || log "AirPlay mode: settings failed"; }
    for p in com.ecloud.eairplay com.ecloud.emedia com.ecloud.eshare.server com.airoha.ble.hid \
             cn.zeasn.sunvalley.mtk9669.vstoresubclient; do
        pm path $p >/dev/null 2>&1 || continue
        appops set $p SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || log "popup permission $p: appops failed"
    done
}
# VAVA's GFSettings copied its three bundled screensaver pictures into /sdcard/ScreenSaver at boot (only when that
# folder already existed). The image ships them in /product/media/screensaver; seed them ONCE, from the booted
# branch as root, straight into /data/media/0 (the storage behind /sdcard) as media_rw. Never overwrites a file,
# never deletes anything; the flag keeps a picture the user deleted from coming back at the next boot.
seed_screensaver() {
    local S=/product/media/screensaver D=/data/media/0/ScreenSaver F=/data/chroma/screensaver-seeded f b n=0
    [ -f $F ] && return
    [ -d $S ] && [ -d /data/media/0 ] || { log "screensaver: nothing to seed ($S or storage missing)"; return; }
    if [ ! -d $D ]; then
        mkdir -p $D && chown media_rw:media_rw $D && chmod 770 $D || { log "screensaver: cannot create $D"; return; }
        restorecon $D 2>/dev/null || true
    fi
    for f in $S/*.png; do
        [ -e "$f" ] || continue
        b=$(basename "$f")
        [ -e "$D/$b" ] && continue
        # the file did not exist: if its copy fails, remove just that partly written file and retry next boot
        if cp "$f" "$D/$b" && chown media_rw:media_rw "$D/$b" && chmod 660 "$D/$b"; then
            restorecon "$D/$b" 2>/dev/null || true
            n=$((n + 1))
        else rm -f "$D/$b"; log "screensaver: copy of $b FAILED, retry at next boot"; return; fi
    done
    mkdir -p /data/chroma && touch $F && log "screensaver: $n picture(s) seeded into $D"
    # flush only what was written (the 17.6 MB), bounded; toybox has timeout and sync on A13
    timeout 20 sync 2>/dev/null || true
}
# Our OTA update (chroma-ota apply) leaves exactly one file there: MTKUpgrade.bin, its sha256 listed in
# /data/chroma/ota/oad-allow (root 0600, written by the helper before it arms the fallback). True only then.
oad_allowed() {
    local A=/data/chroma/ota/oad-allow f h n=0
    [ -f $A ] || return 1
    for f in $U/.[!.]* $U/..?* $U/*; do
        [ -e "$f" ] || [ -L "$f" ] || continue
        n=$((n + 1))
        [ "$f" = $U/MTKUpgrade.bin ] && [ -f "$f" ] && [ ! -L "$f" ] || return 1
    done
    [ $n = 1 ] || return 1
    h=$(sha256sum $U/MTKUpgrade.bin 2>/dev/null | cut -d ' ' -f 1)
    [ ${#h} = 64 ] || return 1
    cut -d ' ' -f 1 $A | grep -q -x "$h"
}
# VAVA's internal update (OAD): MBOOT runs an upgrade file from 3rd_rw's upgrade folder, which would
# put VAVA's firmware back over this system. Remove anything found there, unless our own boot-failure
# fallback is armed (its restore script lives in the same folder), or an update's rollback stopped part way
# (chroma_restore=ota-rb-start/boot/system: MBOOT must run that rollback script again), and: test builds
# (armed from the Mac) keep the folder as it is; release builds keep it only when it holds our signed update
# file (oad_allowed).
clean_oad() {
    U=/data/vendor/3rd_rw/upgrade
    [ -d $U ] || return
    if dd if=/dev/block/platform/mstar_mci.0/by-name/MPOOL bs=65536 skip=46 count=1 2>/dev/null \
        | grep -a -q -E 'chroma_armed=1|chroma_restore=ota-rb-(start|boot|system)'; then
        [ "$DEBUG" = 1 ] && { log "fallback armed: $U kept"; return; }
        oad_allowed && { log "fallback armed or rollback unfinished, update file in oad-allow: $U kept"; return; }
        log "fallback armed or rollback unfinished but $U holds files not in oad-allow: removing them"
    fi
    for f in $U/* $U/.[!.]* $U/..?*; do
        [ -e "$f" ] || [ -L "$f" ] || continue
        rm -rf "$f" && log "removed internal update file $f"
    done
    sync
}
# Boot-failure fallback: tell MBOOT this boot reached Android by writing its boot id (chroma_cid in the MBOOT
# settings, read only here) over byte 0 of the token file. No file yet (a release install, or the first start
# after one): create it with the current token, so the first clean restart commits it (an update's preflight
# needs it). Test builds only: /data/chroma/bootok.hold holds the token back (stale-token test, as
# root/chroma-hook.sh).
boot_token() {
    local cid t
    cid=$(dd if=/dev/block/platform/mstar_mci.0/by-name/MPOOL bs=65536 skip=46 count=1 2>/dev/null \
          | grep -a -o 'chroma_cid=6[1-5]' | head -n 1)
    case "$cid" in *61) t=a ;; *62) t=b ;; *63) t=c ;; *64) t=d ;; *65) t=e ;; *) t= ;; esac
    [ "$DEBUG" = 1 ] && [ -f /data/chroma/bootok.hold ] && { t=; log "boot token held back"; }
    [ -n "$t" ] || return 0
    if [ -f /data/chroma/bootok ]; then
        printf "$t" 1<> /data/chroma/bootok && sync && log "boot token $t written"
    else
        mkdir -p /data/chroma && printf "$t" > /data/chroma/bootok && sync && log "boot token $t created"
    fi
    chmod 600 /data/chroma/bootok   # /data/chroma is traversable (0711): only root may change the token
}
# VAVA's sharing app (com.ecloud.eshare.server, system uid) serves files, deletion, remote keys and Wi-Fi commands on
# these ports without a password: only the projector itself may reach them. AirPlay and DLNA use others.
close_eshare_ports() {
    local t p
    for t in iptables ip6tables; do
        for p in 8000 8121 56789; do
            $t -w -C INPUT -p tcp --dport $p ! -i lo -j DROP 2>/dev/null && continue
            $t -w -I INPUT -p tcp --dport $p ! -i lo -j DROP 2>/dev/null || log "$t: port $p NOT closed"
        done
    done
    log "sharing ports closed"
}
# A new release must prove itself before its start counts as good (2.0.8, 2026-12-25: Android started, Prism crashed
# at every start, the screen stayed black and nothing brought the old version back). update_new: the running release
# has a pending install and MBOOT's fallback is armed (without it a restart would lead nowhere).
update_new() {
    local sn rest
    read -r sn rest 2>/dev/null < /data/chroma/ota/pending || return 1
    [ -n "$sn" ] && [ "$sn" = "$(getprop ro.chroma.ota.serial)" ] || return 1
    dd if=/dev/block/platform/mstar_mci.0/by-name/MPOOL bs=65536 skip=46 count=1 2>/dev/null \
        | grep -a -q 'chroma_armed=1'
}
# Prism and VAVA's fan service (com.smc.common) each kept one process for 45 s, within 5 minutes, and temperatures come
# in (one HidlProjectorListener line every 5 s; do not silence that log tag). A release without fan control must not pass
# (s1n, 2026-12: the fan service crashed in a loop).
release_steady() {
    local prism fans now last= same=0 i=0
    while [ $i -lt 60 ]; do
        prism=$(pidof org.prism.projector); fans=$(pidof com.smc.common); now="$prism/$fans"
        if [ -n "$prism" ] && [ -n "$fans" ] && [ "$now" = "$last" ]; then same=$((same + 1)); else same=0; fi
        [ $same -ge 9 ] && [ "$(logcat -d -s HidlProjectorListener:I 2>/dev/null | grep -c 'AT+Temperature#')" -ge 5 ] && return 0
        last=$now; i=$((i + 1)); sleep 5
    done
    log "new release: Prism=${prism:-none} fan service=${fans:-none} steady=$same"
    return 1
}
# In the background (init waits for booted). No proof: no boot token and a restart; after three such starts MBOOT
# puts the previous version back and clears chroma_armed, so this ends by itself.
update_proof() {
    if release_steady; then
        log "new release: Prism and the fan control run, start counted"
        boot_token
        ota_booted
    else
        log "new release: start not counted, restarting"
        sync; reboot
    fi
}
# the OTA helper: result of an update just installed or rolled back, clean-up, Prism's download folder
ota_booted() {
    [ -x /system/bin/chroma-ota ] || return 0
    /system/bin/chroma-ota booted >/dev/null 2>&1 && log "chroma-ota booted done" || log "chroma-ota booted FAILED"
}
# Test builds only (run from early after its DEBUG gate, in the background): one probe.log line per start, so a dark
# start can be classified afterwards (.superpowers/sdd/release-prep/second-restart-dark-report.md): the kernel's wake
# signature (_MTGPDWNC_GetWakeupReason: u4MTWakeupSource/u4WakeupReason; a wake from standby leaves a source, 52 voice,
# 1 key; 0/6 is a SoC reset or restart), this start's chroma_cid in the MBOOT env, the boot token file (byte 0, from
# the last start that reached booted), and the uptime (misc is never opened, not even read) at early. The driver
# prints the wake lines at about 21 s, after early (about 14 s): looked for every 2 s, at most 90 times. Read only:
# nothing is written but the log line.
boot_sig() {
    local up cid tok k src rsn at i=0
    up=$(cut -d' ' -f1 /proc/uptime 2>/dev/null)
    cid=$(dd if=/dev/block/platform/mstar_mci.0/by-name/MPOOL bs=65536 skip=46 count=1 2>/dev/null \
          | grep -a -o 'chroma_cid=[0-9]*' | head -n 1)
    cid=${cid#chroma_cid=}
    tok=$(head -c 1 /data/chroma/bootok 2>/dev/null | tr -cd 'a-z')
    while :; do
        k=$(dmesg 2>/dev/null | grep -a -E 'u4MTWakeupSource|u4WakeupReason')
        src=$(echo "$k" | sed -n 's/.*u4MTWakeupSource = *\([0-9][0-9]*\).*/\1/p' | head -n 1)
        rsn=$(echo "$k" | sed -n 's/.*u4WakeupReason = *\([0-9][0-9]*\).*/\1/p' | head -n 1)
        [ -n "$src" ] && [ -n "$rsn" ] && break
        i=$((i + 1)); [ $i -gt 90 ] && break
        sleep 2
    done
    at=$(echo "$k" | sed -n 's/^\[ *\([0-9.]*\)\].*u4MTWakeupSource.*/\1/p' | head -n 1)
    log "boot sig: wake=${src:-?}/${rsn:-?} wake_at=${at:-?} cid=${cid:-?} token=${tok:-?} up=${up:-?}"
}
# /data/chroma is 0711 (chroma-ota.rc) so Prism can reach ota/status and ota/incoming/. Everything else in it stays
# root-only, as when the folder was 0700: folders (a9data = Android 9's /data, other-<time>, probe, a16log, restore...)
# 0700 root, files lose group/other write (bootok 0600 above). Runs at post-fs-data, before any app starts.
lock_chroma_dir() {
    local e
    for e in /data/chroma/* /data/chroma/.[!.]* /data/chroma/..?*; do
        [ -e "$e" ] || continue
        [ -L "$e" ] && continue
        [ "$e" = /data/chroma/ota ] && continue
        [ "$e" = $TOOL ] && continue        # tool_dir: root 0711, Prism's in/ under it
        if [ -d "$e" ]; then
            chown root:root "$e" && chmod 0700 "$e" || log "cannot lock $e"
        else
            chmod go-w "$e" || log "cannot lock $e"
        fi
    done
}
# Restore Factory Settings (tools/bootlog/erase.c erases userdata before Android starts). A request still on cache
# here was not handled by the starter (an older boot image, or it refused): removed, so a later boot image can never
# erase by surprise, and noted for chroma-ota booted (Prism's failed card). /data/chroma/erase-done (the nonce the
# starter wrote on the new file system) answers "was it done?"; it goes once no request is left. Test builds: the
# testkit (adb_keys, Wi-Fi config) that crossed the erase on cache goes back to /data/chroma/probe; release builds
# only delete it.
erase_leftover() {
    local C=/cache/chroma E=erase n f
    # Android 16 has its own names (tools/bootlog/erase.h). Its erase.req is the rollback guard, kept by its starter: if
    # MBOOT goes back to 13, 1.0's starter wipes the data 13 cannot read. It must never be removed here (found 2026-12-23).
    [ "$(getprop ro.chroma.android)" = 16 ] && E=erase16
    if [ -f $C/$E.req ]; then
        n=$(sed -n 's/^chroma-erase 1 [a-z]* \([0-9a-f]\{32\}\)$/\1/p' $C/$E.req 2>/dev/null)
        if [ -n "$n" ] && [ "$(cat /data/chroma/erase-done 2>/dev/null)" = "$n" ]; then
            echo "done 0 0 -" > $C/$E.result
        else
            echo "refused not-handled" > $C/$E.result
        fi
        chmod 600 $C/$E.result
        rm -f $C/$E.req $C/$E.state
        sync
        log "erase request left on cache: removed"
    fi
    [ -e $C/$E.req ] || rm -f /data/chroma/erase-done
    # Android is starting, so the starter handed /data over: an erase.state left here (a failed unlink on cache) is
    # stale and must not make a later start wipe the new owner's data (review 2026-12-18)
    [ -e $C/$E.state ] && { rm -f $C/$E.state; sync; log "stale erase state removed"; }
    if [ -d $C/testkit ] && [ ! -L $C/testkit ]; then
        # test builds only: the test keys and Wi-Fi come back (release builds just drop the folder)
        if [ "$DEBUG" = 1 ]; then
            if [ ! -f $P/adb_keys ]; then
                mkdir -p $P && chown root:root $P && chmod 700 $P
                for f in adb_keys WifiConfigStore.xml; do
                    if [ -f $C/testkit/$f ] && [ ! -L $C/testkit/$f ]; then
                        cp $C/testkit/$f $P/$f && chmod 600 $P/$f
                    fi
                done
                log "testkit restored"
            fi
        fi
        rm -rf $C/testkit
        sync
    fi
}
# Settings > Toolbox > Network debugging (release builds; Prism spec 2026-12-17-prism-toolbox-design.md). Prism has
# no root: it writes $TOOL/in/REQUEST holding exactly "netadb-on" or "netadb-off" and a line feed, then rings
# sys.chroma.tool; chroma-probe.rc starts "netadb on|off". The checks are chroma-ota's take_request: owned by
# Prism's uid, mode 0600, a plain file (no link), one link, at most 16 bytes, written in the last 5 minutes, the
# exact text; the file is deleted whatever the answer. Only the non-persistent TCP port is set (an off state after
# every restart; chroma-probe.rc also clears Android's saved debugging choice at early-boot): never ro.adb.secure,
# never the keys, so a computer must still be accepted on the projector's screen.
tool_dir() {
    local u
    u=$(stat -c %u /data/data/org.prism.projector 2>/dev/null)
    [ -L $TOOL ] && rm -f $TOOL
    [ -e $TOOL ] && [ ! -d $TOOL ] && rm -f $TOOL
    mkdir -p $TOOL && chown root:root $TOOL && chmod 0711 $TOOL || { log "tool: folder not made"; return 1; }
    [ -L $TOOL/in ] && rm -f $TOOL/in
    [ -e $TOOL/in ] && [ ! -d $TOOL/in ] && rm -f $TOOL/in
    rm -f $TOOL/in/REQUEST $TOOL/in/REQUEST.tmp
    if [ -z "$u" ] || [ "$u" = 0 ]; then log "tool: Prism's data folder not found, in/ not made"; return 1; fi
    mkdir -p $TOOL/in && chown $u:$u $TOOL/in && chmod 0700 $TOOL/in || log "tool: in/ owner or mode not set"
}
take_tool_request() {
    local f=$TOOL/in/REQUEST want="$1" u s now ok=0
    u=$(stat -c %u /data/data/org.prism.projector 2>/dev/null)
    if [ -n "$u" ] && [ "$u" != 0 ] && [ ! -L $TOOL/in ] && [ -d $TOOL/in ] && [ -f $f ] && [ ! -L $f ]; then
        s=$(stat -c '%u %a %h %s %Y' $f 2>/dev/null)
        now=$(date +%s)
        set -- $s
        if [ "$1" = "$u" ] && [ "$2" = 600 ] && [ "$3" = 1 ] && [ "$4" -le 16 ] 2>/dev/null \
            && [ "$4" = $(( ${#want} + 1 )) ] && [ "$5" -ge $(( now - 300 )) ] 2>/dev/null \
            && [ "$5" -le $(( now + 60 )) ] && [ "$(cat $f 2>/dev/null)" = "$want" ]; then
            ok=1
        fi
    fi
    rm -f $f
    [ $ok = 1 ] || log "tool: request $want refused"
    [ $ok = 1 ]
}
netadb() {
    setprop sys.chroma.tool idle
    if [ "$DEBUG" = 1 ]; then log "tool: test build, network debugging is always on"; return 0; fi
    case "$1" in on|off) ;; *) log "tool: unknown request $1"; return 1 ;; esac
    take_tool_request "netadb-$1" || return 1
    if [ "$1" = on ]; then
        if [ "$(settings get global adb_enabled 2>/dev/null)" != 1 ]; then
            log "tool: network debugging refused, Android debugging is off"
            return 1
        fi
        setprop service.adb.tcp.port 5555
        setprop ctl.restart adbd
        log "tool: network debugging on"
    else
        setprop service.adb.tcp.port 0
        setprop ctl.stop adbd
        log "tool: network debugging off"
    fi
}
case "$1" in
early)
    lock_chroma_dir
    erase_leftover
    [ "$DEBUG" = 1 ] || exit 0
    # crash logging first: one folder per boot, kernel log so far, then live kernel log and logcat
    mkdir -p $L; n=$(ls $L | grep -c '^boot'); B=$L/boot$n; mkdir -p $B
    echo $B > $L/current
    dmesg > $B/dmesg-early.txt 2>&1
    getprop > $B/props.txt 2>&1
    cat /proc/cmdline > $B/cmdline.txt
    for f in /sys/fs/pstore/* /proc/last_kmsg; do [ -f "$f" ] && cat "$f" > $B/prev-$(basename $f).txt; done
    (dmesg -w > $B/dmesg.txt 2>&1 &)
    (logcat -b all -v threadtime > $B/logcat.txt 2>&1 &)
    (while true; do sleep 2; sync; done &)
    log "boot$n early: logging started"
    (boot_sig &)
    if [ -f $P/adb_keys ]; then
        mkdir -p /data/misc/adb && cp $P/adb_keys /data/misc/adb/adb_keys
        chown system:shell /data/misc/adb/adb_keys; chmod 640 /data/misc/adb/adb_keys
        chcon u:object_r:adb_keys_file:s0 /data/misc/adb/adb_keys 2>/dev/null
    fi
    if [ -f $P/WifiConfigStore.xml ] && [ ! -f $P/wifi-copied ]; then
        for d in /data/misc/apexdata/com.android.wifi /data/misc/wifi; do
            mkdir -p $d && cp $P/WifiConfigStore.xml $d/WifiConfigStore.xml
            chown system:system $d $d/WifiConfigStore.xml; chmod 600 $d/WifiConfigStore.xml
            restorecon -R $d 2>/dev/null
        done
        touch $P/wifi-copied
    fi
    setprop service.adb.tcp.port 5555
    setprop persist.adb.tcp.port 5555
    setprop ctl.start adbd
    log "early done"
    ;;
booted)
    clean_oad
    close_eshare_ports
    if [ "$DEBUG" = 1 ]; then
        setprop service.adb.tcp.port 5555
        setprop ctl.restart adbd
    fi
    PROOF=; update_new && PROOF=1
    [ "$PROOF" ] || boot_token
    tool_dir
    # Prism Files: full file access (browse, copy and delete on internal storage and USB sticks), as VAVA's
    # explorer had through the system uid. MANAGE_EXTERNAL_STORAGE is an appop permission with no
    # privileged grant, so allow it here at every boot (kept in appops.xml; setting it again is harmless).
    appops set org.prism.projector MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 \
        && log "Prism file access allowed" || log "Prism file access: appops failed"
    # VAVA's app store installs through a PackageInstaller session; Android 13 only lets it open the system
    # installer when the "install unknown apps" appop is allowed for it. Only this one package gets it.
    appops set cn.zeasn.sunvalley.mtk9669.vstoresubclient REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1 \
        && log "App store installs allowed" || log "App store installs: appops failed"
    prism_setup
    vava_apps_boot   # after prism_setup: the first-setup state comes first, these only feed VAVA's apps
    seed_screensaver
    # last: the OTA helper. init waits for this exec, so nothing the user sees comes after it.
    if [ "$PROOF" ]; then update_proof & else ota_booted; fi
    log "booted"
    ;;
down)
    clean_oad
    [ "$DEBUG" = 1 ] || exit 0
    log "shutdown requested: sys.powerctl=$(getprop sys.powerctl) reason=$(getprop sys.shutdown.requested)"
    B=$(cat $L/current); dmesg > $B/dmesg-at-shutdown.txt 2>&1; sync
    ;;
netadb)
    netadb "$2"
    ;;
esac
exit 0
