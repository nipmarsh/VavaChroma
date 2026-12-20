#!/system/bin/sh
# Chroma root install, run by init (root/chroma.rc). Keeps the patched services.jar from ever locking the
# projector in a boot loop:
#   late-fs         /data mounted, before Android uses it: puts set-aside Android 9 data back
#   early           post-fs-data, before zygote: bind-mounts /data/chroma/services.jar over the original, unless
#                   the patch is turned off (/data/chroma/disabled) or 3 boots in a row did not complete
#   zygote-restart  system_server crashed: on the 3rd time in one boot, turns the patch off and restarts
#   booted          boot completed: resets the counters
# Turn the patch back on: adb shell su 0 rm /data/chroma/disabled  (then restart)
# Log: logcat -s ChromaHook
D=/data/chroma
JAR=/system/framework/services.jar
log() { /system/bin/log -t ChromaHook "$*"; echo "$(date '+%F %T') $*" >> "$D/hook.log" 2>/dev/null; }
count() { c=$(cat "$D/$1" 2>/dev/null); case "$c" in [0-9]*) ;; *) c=0 ;; esac; echo "$c"; }
mounted() { grep -q " $JAR " /proc/mounts; }

# Put Android 9's /data back from /data/chroma/a9data (set aside while another Android was tried).
# What is in /data now goes to /data/chroma/other-<time>. A top-level folder with something mounted
# inside it (at late-fs: /data/vendor/tmp) is merged entry by entry instead of moved, so the mount stays.
hasmount() { grep -q " $1[/ ]" /proc/mounts; }
data_return() {
    o="$D/other-$(date +%Y%m%d%H%M%S)"; mkdir -p "$o"; chmod 700 "$o"
    for e in /data/* /data/.[!.]*; do
        n=${e##*/}
        case "$n" in chroma|lost+found|'*'|'.[!.]*') continue ;; esac
        if hasmount "$e"; then
            mkdir -p "$o/$n"
            for c in "$e"/* "$e"/.[!.]*; do
                { [ -e "$c" ] || [ -L "$c" ]; } || continue; hasmount "$c" && continue; mv "$c" "$o/$n/"
            done
        else
            mv "$e" "$o/"
        fi
    done
    for e in "$D/a9data"/* "$D/a9data"/.[!.]*; do
        n=${e##*/}
        case "$n" in lost+found|'*'|'.[!.]*') continue ;; esac
        if [ -d "/data/$n" ]; then
            # Android 9's copy wins: an entry already there is moved to $o (never Android 9's copy deleted),
            # unless something is mounted on it.
            for c in "$e"/* "$e"/.[!.]*; do
                { [ -e "$c" ] || [ -L "$c" ]; } || continue
                t="/data/$n/${c##*/}"
                if [ -e "$t" ] || [ -L "$t" ]; then
                    hasmount "$t" && { log "kept mounted $t"; continue; }
                    mkdir -p "$o/$n"; mv "$t" "$o/$n/" || { log "could not move $t aside"; continue; }
                fi
                mv "$c" "/data/$n/" || log "could not put back $c"
            done
            rmdir "$e" 2>/dev/null || { mkdir -p "$o/a9left"; mv "$e" "$o/a9left/"; }
        else
            mv "$e" /data/
        fi
    done
    rmdir "$D/a9data" 2>/dev/null || { mkdir -p "$o/a9left"; mv "$D/a9data" "$o/a9left/"; }
    rm -f "$D/probe/wifi-copied"
    # Android 9 keeps app data in /data/data and /data/user/0 must point there; a folder in its place
    # makes every app fail ("Data directory doesn't exist") and the projector restart in a loop.
    if [ -e /data/user/0 ] && [ ! -L /data/user/0 ]; then
        mkdir -p "$o/user"; mv /data/user/0 "$o/user/"; log "/data/user/0 was a folder: moved to $o/user"
    fi
    if [ -d /data/user ] && [ ! -e /data/user/0 ]; then
        ln -s /data/data /data/user/0; chcon -h u:object_r:system_data_file:s0 /data/user/0 2>/dev/null
    fi
    sync
    log "Android 9 data put back ($1), other data kept in $o"
}

case "$1" in
late-fs)
    # Before Android creates its /data folders: put Android 9's data back in this same boot, no restart.
    [ -d "$D/a9data" ] && data_return late-fs
    ;;
early)
    # Fallback if late-fs did not run: put the data back now, then restart once so every service starts on it.
    if [ -d "$D/a9data" ]; then
        data_return post-fs-data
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
