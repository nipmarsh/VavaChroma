#!/bin/bash
# Downloads the Media3 1.6.1 playback library (pure Java AARs) and Guava for Prism into
# tools/aosp/device/chroma/apps/Prism/libs/media3/, with a one-line progress bar sized to the terminal.
# Sources: Google Maven (dl.google.com/android/maven2) and Maven Central (repo1.maven.org) only.
# First run: compares each file with the .sha1 Maven serves next to it, then writes SHA256SUMS.
# Later runs: downloads only missing files and checks every file against SHA256SUMS; exits non-zero on a mismatch.
# usage: tools/aosp/fetch-media3.sh
set -u
cd "$(dirname "$0")/device/chroma/apps/Prism" || exit 1
mkdir -p libs/media3 && cd libs/media3 || exit 1
G=https://dl.google.com/android/maven2/androidx/media3
C=https://repo1.maven.org/maven2/com/google/guava
V=1.6.1
URLS=()
for m in common container database datasource decoder extractor exoplayer exoplayer-hls exoplayer-rtsp; do
    URLS+=("$G/media3-$m/$V/media3-$m-$V.aar")
done
URLS+=("$C/guava/33.3.1-android/guava-33.3.1-android.jar" "$C/failureaccess/1.0.2/failureaccess-1.0.2.jar")
N=${#URLS[@]}
FIRST=0; [ -f SHA256SUMS ] || FIRST=1

bar() {   # bar DONE LABEL
    local cols w f i b= t mb
    cols=$({ tput cols 2>/dev/tty; } 2>/dev/null || echo 80)
    mb=$(cat ./*.aar ./*.jar ./*.part 2>/dev/null | wc -c | awk '{printf "%.1f", $1 / 1048576}')
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / N))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    t=$(printf '[%s] %3d%%  %d / %d files  %s MB  %s' "$b" $(($1 * 100 / N)) "$1" "$N" "$mb" "$2")
    printf '\r\033[K%s' "${t:0:$((cols - 1))}"
}
fail() { printf '\r\033[K'; echo "MEDIA3 FETCH FAILED: $*"; exit 1; }

i=0
for u in "${URLS[@]}"; do
    f=${u##*/}
    if [ ! -f "$f" ]; then
        curl -sfL --retry 3 -o "$f.part" "$u" &
        pid=$!
        while kill -0 $pid 2>/dev/null; do bar $i "$f"; sleep 0.3; done
        wait $pid || { rm -f "$f.part"; fail "download $u"; }
        if [ $FIRST = 1 ]; then
            want=$(curl -sfL --retry 3 "$u.sha1" | awk '{print $1}')
            [ -n "$want" ] || { rm -f "$f.part"; fail "no .sha1 for $u"; }
            got=$(shasum -a 1 "$f.part" | awk '{print $1}')
            [ "$want" = "$got" ] || { rm -f "$f.part"; fail "SHA-1 mismatch $f: Maven $want, file $got"; }
        fi
        mv "$f.part" "$f"
    fi
    i=$((i + 1)); bar $i "$f"
done

if [ $FIRST = 1 ]; then
    for u in "${URLS[@]}"; do shasum -a 256 "${u##*/}"; done > SHA256SUMS
else
    for u in "${URLS[@]}"; do grep -q " ${u##*/}\$" SHA256SUMS || fail "${u##*/} not in SHA256SUMS"; done
    shasum -a 256 -c --quiet SHA256SUMS >/dev/null 2>&1 || { printf '\r\033[K'; shasum -a 256 -c SHA256SUMS | grep -v ': OK$'; fail "SHA256SUMS mismatch"; }
fi
bar $N "verified"; echo
echo "MEDIA3 FETCH DONE"
