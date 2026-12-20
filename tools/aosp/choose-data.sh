#!/bin/sh
# First step of tools/aosp/setup.sh: where the build data goes (CHROMA_DATA). The Android source and build take
# about 250 GB, the images and logs a few tens more: so the folder is asked, on a disk with room, and saved in
# chroma.conf. Asks nothing when CHROMA_DATA is already set (in chroma.conf or in front of the command).
#   sh tools/aosp/choose-data.sh
set -eu
REPO=$(cd "$(dirname "$0")/../.." && pwd)
CONF=$REPO/chroma.conf
NEED_GB=300
if [ -n "${CHROMA_DATA:-}" ] || { [ -f "$CONF" ] && grep -q -E '^[^#]*CHROMA_DATA' "$CONF"; }; then
    . "$REPO/tools/config.sh"
    echo "Build data folder: $CHROMA_DATA"
    exit 0
fi
[ -t 0 ] || { echo "Set the build data folder first: CHROMA_DATA=/path/with/${NEED_GB}GB/free in chroma.conf" >&2; exit 1; }

free_gb() {   # free space, in GB, of the disk holding $1 (or of its nearest existing parent)
    d=$1; while [ ! -d "$d" ]; do d=$(dirname "$d"); done
    df -Pk "$d" | awk 'NR==2 { printf "%d", $4 / 1048576 }'
}
fs_type() {
    d=$1; while [ ! -d "$d" ]; do d=$(dirname "$d"); done
    if [ "$(uname)" = Darwin ]; then
        diskutil info "$(df -P "$d" | awk 'NR==2 {print $1}')" 2>/dev/null | awk -F: '/Type \(Bundle\)/ {gsub(/ /, "", $2); print $2}'
    else
        df -PT "$d" 2>/dev/null | awk 'NR==2 {print $2}'
    fi
}

echo "Where should the Android build go? It needs about $NEED_GB GB of free space."
echo "Disks on this computer (free space):"
if [ "$(uname)" = Darwin ]; then
    for v in "$HOME" /Volumes/*; do [ -d "$v" ] && printf '  %-40s %5s GB free\n' "$v" "$(free_gb "$v")"; done
else
    df -Pk -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null | awk 'NR>1 && $4 > 1048576 { printf "  %-40s %5d GB free\n", $6, $4 / 1048576 }'
fi
BEST=$(for v in "$HOME" /Volumes/* /mnt/* /media/*/*; do [ -d "$v" ] && [ -w "$v" ] && echo "$(free_gb "$v") $v"; done 2>/dev/null | sort -rn | head -1 | cut -d' ' -f2-)
SUGGEST=${BEST:-$HOME}/chroma
while :; do
    printf 'Folder for the build data [%s]: ' "$SUGGEST"
    read -r DIR || exit 1
    DIR=${DIR:-$SUGGEST}
    case $DIR in "~"*) DIR=$HOME${DIR#\~} ;; /*) ;; *) DIR=$PWD/$DIR ;; esac
    T=$(fs_type "$DIR")
    case $T in
        *[Ff][Aa][Tt]*|*[Nn][Tt][Ff][Ss]*|*exfat*|*msdos*)
            echo "  That disk is formatted $T: it cannot hold the build (Linux file permissions, files over 4 GB)."
            echo "  Pick a disk formatted APFS (macOS) or ext4 (Linux)."; continue ;;
    esac
    F=$(free_gb "$DIR")
    if [ "$F" -lt "$NEED_GB" ]; then
        printf '  Only %s GB free there. Use it anyway (the build may stop when the disk fills up)? [y/N] ' "$F"
        read -r a || exit 1
        case $a in y|Y|yes) ;; *) continue ;; esac
    fi
    mkdir -p "$DIR" 2>/dev/null && [ -w "$DIR" ] && break
    echo "  Cannot create or write to $DIR."
done
[ -f "$CONF" ] || cp "$REPO/chroma.conf.example" "$CONF"
printf '\n# Build data (Android source and build, images, logs), chosen by tools/aosp/setup.sh\nCHROMA_DATA=%s\n' "$DIR" >> "$CONF"
echo "Saved in chroma.conf: CHROMA_DATA=$DIR"
