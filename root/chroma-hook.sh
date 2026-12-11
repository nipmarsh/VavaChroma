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
    ;;
esac
exit 0
