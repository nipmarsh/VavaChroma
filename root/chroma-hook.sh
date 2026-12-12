#!/system/bin/sh
# Chroma root install, run by init (root/chroma.rc). Keeps the patched services.jar from ever locking the
# projector in a boot loop:
#   early           post-fs-data, before zygote: bind-mounts /data/chroma/services.jar over the original, unless
#                   the patch is turned off (/data/chroma/disabled) or 3 boots in a row did not complete
#   zygote-restart  system_server crashed: on the 3rd time in one boot, turns the patch off and restarts
#   booted          boot completed: resets the counters
# Turn the patch back on: adb shell su 0 rm /data/chroma/disabled  (then restart)
# Log: logcat -s ChromaHook
D=/data/chroma
JAR=/system/framework/services.jar
log() { /system/bin/log -t ChromaHook "$*"; }
count() { c=$(cat "$D/$1" 2>/dev/null); case "$c" in [0-9]*) ;; *) c=0 ;; esac; echo "$c"; }
mounted() { grep -q " $JAR " /proc/mounts; }

case "$1" in
early)
    # Android 9's /data, set aside while another Android was tried (/data/chroma/a9data): put it back.
    # What is in /data now (the other Android's) goes to /data/chroma/other-<time>, then restart once
    # so every service starts on the restored data.
    if [ -d "$D/a9data" ]; then
        o="$D/other-$(date +%Y%m%d%H%M%S)"; mkdir -p "$o"
        for e in /data/* /data/.[!.]*; do
            case "${e##*/}" in chroma|lost+found|'*'|'.[!.]*') continue ;; esac
            mv "$e" "$o/"
        done
        for e in "$D/a9data"/* "$D/a9data"/.[!.]*; do
            case "${e##*/}" in lost+found|'*'|'.[!.]*') continue ;; esac
            mv "$e" /data/
        done
        rmdir "$D/a9data" 2>/dev/null
        rm -f "$D/probe/wifi-copied"; sync
        log "Android 9 data put back, other data kept in $o; restarting"
        setprop sys.powerctl reboot,chroma
        exit 0
    fi
    [ -f "$D/services.jar" ] || exit 0
    if [ -f "$D/disabled" ]; then
        log "patch off ($D/disabled): original services.jar"
        exit 0
    fi
    n=$(count boots)
    if [ "$n" -ge 3 ]; then
        touch "$D/disabled"
        log "$n boots in a row did not complete: patch turned off, original services.jar"
        exit 0
    fi
    echo $((n + 1)) > "$D/boots"
    echo 0 > "$D/zygote"
    chcon u:object_r:system_file:s0 "$D/services.jar" 2>/dev/null
    if mount -o bind "$D/services.jar" "$JAR"; then
        log "patched services.jar mounted (boot attempt $((n + 1)))"
    else
        log "mount failed: original services.jar"
    fi
    ;;
zygote-restart)
    mounted || exit 0
    n=$(($(count zygote) + 1))
    echo $n > "$D/zygote"
    log "system_server restart $n with the patched services.jar"
    if [ $n -ge 3 ]; then
        touch "$D/disabled"
        log "patch turned off, restarting with the original services.jar"
        setprop sys.powerctl reboot,chroma
    fi
    ;;
booted)
    echo 0 > "$D/boots" 2>/dev/null
    echo 0 > "$D/zygote" 2>/dev/null
    mounted && log "boot completed with the patched services.jar"
    # Boot-failure fallback: tell MBOOT this boot reached Android by writing its boot id
    # (chroma_cid in the MBOOT settings, read only here) over byte 0 of the existing token file.
    if [ -f "$D/bootok" ]; then
        cid=$(dd if=/dev/block/platform/mstar_mci.0/by-name/MPOOL bs=65536 skip=46 count=1 2>/dev/null \
              | grep -a -o 'chroma_cid=6[1-5]' | head -n 1)
        case "$cid" in
        *61) t=a ;; *62) t=b ;; *63) t=c ;; *64) t=d ;; *65) t=e ;; *) t= ;;
        esac
        # test hook: with /data/chroma/bootok.hold present the token is not written (stale-token test)
        [ -f "$D/bootok.hold" ] && t= && log "boot token held back"
        if [ -n "$t" ]; then
            printf "$t" 1<> "$D/bootok" && sync && log "boot token $t written"
        fi
    fi
    ;;
esac
exit 0
