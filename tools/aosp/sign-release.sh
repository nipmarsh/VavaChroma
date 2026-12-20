#!/bin/bash
# Signs the release build with our own keys (Android's sign_target_files_apks), so the system says
# release-keys and every app and system module (APEX) carries our keys instead of AOSP's public test keys.
# Run after: CHROMA_VARIANT=user tools/aosp/build.sh   Result: $CHROMA_IMAGES/system-release.img
# Shows ONE progress line (APKs and APEXes signed, then the image rebuild), redrawn in place.
# The keys stay private: vendor/chroma/security in the source tree, copy in ${CHROMA_KEYS:-$CHROMA_DATA/keys}.
set -euo pipefail
. "$(dirname "$0")/../config.sh"
chroma_docker
chroma_need_release
mkdir -p "$CHROMA_LOGS"; LOG=$CHROMA_LOGS/sign-release.log
D="docker run --rm --platform linux/amd64 -v $CHROMA_DOCKER_VOLUME:/aosp"

line() { # line PERCENT TEXT
    local cols w f i b=
    cols=$(tput cols 2>/dev/null || echo 80)
    w=$((cols / 3)); [ $w -lt 10 ] && w=10; [ $w -gt 50 ] && w=50
    f=$(($1 * w / 100))
    for ((i = 0; i < w; i++)); do [ $i -lt $f ] && b="$b#" || b="$b."; done
    printf '\r\033[K%s' "$(printf '[%s] %3d%%  %s' "$b" "$1" "$2" | cut -c1-$((cols - 1)))"
}

$D "$CHROMA_DOCKER_IMAGE" bash -c '
  set -e; cd /aosp
  K=vendor/chroma/security
  [ -f $K/apex_payload.pem ] || openssl genrsa -out $K/apex_payload.pem 4096 2>/dev/null
  TF=$(ls -t out/target/product/generic/obj/PACKAGING/target_files_intermediates/*-target_files-*.zip | head -1)
  [ -n "$TF" ] || { echo "no target-files zip: run CHROMA_VARIANT=user tools/aosp/build.sh"; exit 1; }
  echo "TF $TF"
  unzip -l $TF | grep -cE "\.apk$" | sed "s/^/APKS /" || true
  unzip -p $TF META/apexkeys.txt | wc -l | sed "s/^/APEXES /"' > "$LOG" 2>&1 || { cat "$LOG"; exit 1; }
APKS=$(awk '/^APKS/{print $2}' "$LOG"); APEXES=$(awk '/^APEXES/{print $2}' "$LOG")
$D "$CHROMA_DOCKER_IMAGE" tar -C /aosp/vendor/chroma/security -cf - apex_payload.pem | tar -C "${CHROMA_KEYS:-$CHROMA_DATA/keys}" -xf -
chmod 600 "${CHROMA_KEYS:-$CHROMA_DATA/keys}/apex_payload.pem"

# The signing tools are host programs the system build doesn't make: build them once (ninja's % as the bar).
TOOLS="sign_target_files_apks apksigner sign_apex img_from_target_files"
docker rm -f chroma-sign >/dev/null 2>&1 || true
$D --name chroma-sign -e TOOLS="$TOOLS" -e CHROMA_LUNCH_BASE="$CHROMA_LUNCH_BASE" "$CHROMA_DOCKER_IMAGE" bash -c '
  cd /aosp; for t in $TOOLS; do [ -x out/host/linux-x86/bin/$t ] || miss=1; done
  [ -z "$miss" ] && { echo "TOOLS READY"; exit 0; }
  source build/envsetup.sh >/dev/null; lunch $CHROMA_LUNCH_BASE-user >/dev/null
  WITH_TIDY=0 m $TOOLS && echo "TOOLS READY"' > "$LOG.tools" 2>&1 &
PID=$!
while kill -0 $PID 2>/dev/null; do
    st=$(tr '\r' '\n' < "$LOG.tools" | grep -oE '^\[ *[0-9]+% [0-9]+/[0-9]+\]' | tail -1 || true)
    p=$(echo "$st" | grep -oE '[0-9]+%' | tr -d % || true); line ${p:-0} "building the signing tools ${st:-(reading the build files)}"
    perl -e 'select(undef,undef,undef,1)'
done
wait $PID || true
grep -q "^TOOLS READY" "$LOG.tools" || { line 0 "SIGNING TOOLS FAILED: see $LOG.tools"; echo; tail -20 "$LOG.tools"; exit 1; }

docker rm -f chroma-sign >/dev/null 2>&1 || true
$D --name chroma-sign -e PYTHONUNBUFFERED=1 -e CHROMA_LUNCH_BASE="$CHROMA_LUNCH_BASE" "$CHROMA_DOCKER_IMAGE" bash -c '
  set -e; cd /aosp; source build/envsetup.sh >/dev/null; lunch $CHROMA_LUNCH_BASE-user >/dev/null
  K=vendor/chroma/security
  TF=$(ls -t out/target/product/generic/obj/PACKAGING/target_files_intermediates/*-target_files-*.zip | head -1)
  ARGS=()
  for a in $(unzip -p $TF META/apexkeys.txt | sed -n "s/^name=\"\([^\"]*\)\".*/\1/p"); do
      ARGS+=(--extra_apks "$a=$K/releasekey" --extra_apex_payload_key "$a=$K/apex_payload.pem")
  done
  rm -rf out/chroma-release; mkdir -p out/chroma-release
  sign_target_files_apks -v --allow_gsi_debug_sepolicy -d $K "${ARGS[@]}" $TF out/chroma-release/signed-target_files.zip
  echo "STAGE images"
  add_img_to_target_files -a out/chroma-release/signed-target_files.zip
  unzip -o -q out/chroma-release/signed-target_files.zip IMAGES/system.img SYSTEM/build.prop -d out/chroma-release
  grep -E "^ro.build.(tags|type|fingerprint)=" out/chroma-release/SYSTEM/build.prop
  unzip -p out/chroma-release/signed-target_files.zip SYSTEM/product/etc/build.prop | grep "^ro.adb.secure=" | tail -1 \
      | grep -qx "ro.adb.secure=1" || { echo "product/etc/build.prop lacks ro.adb.secure=1 (the vendor partition sets 0)"; exit 1; }
  unzip -l out/chroma-release/signed-target_files.zip > out/chroma-release/listing.txt
  echo "SIGN DONE"' >> "$LOG" 2>&1 &
PID=$!
while kill -0 $PID 2>/dev/null; do
    # one "Verifying .../apex_payload.img" line per system module (APEX) signed: the slow part; the
    # tool's own per-APK lines stay buffered until it ends, so they can't drive the bar
    n=$(grep -c "Verifying .*apex_payload.img" "$LOG" 2>/dev/null || true); n=${n:-0}
    if grep -q "^STAGE images" "$LOG"; then line 95 "rebuilding the system image with the signed files"
    else p=$((n * 90 / (APEXES > 0 ? APEXES : 1))); [ $p -gt 90 ] && p=90; line $p "signed $n of $APEXES system modules (and $APKS apps)"; fi
    perl -e 'select(undef,undef,undef,1)'
done
wait $PID || true
if ! grep -q "^SIGN DONE" "$LOG"; then line 0 "SIGNING FAILED: see $LOG"; echo; tail -20 "$LOG"; exit 1; fi
docker rm -f chroma-out >/dev/null 2>&1 || true
docker create --name chroma-out -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" >/dev/null
docker cp chroma-out:/aosp/out/chroma-release/IMAGES/system.img "$CHROMA_IMAGES/system-release.img"
# sidecars for the release image check (tools/aosp/check-release.py --image-check) and the release file maker
docker cp chroma-out:/aosp/out/chroma-release/SYSTEM/build.prop "$CHROMA_IMAGES/system-release.build.prop"
docker cp chroma-out:/aosp/out/chroma-release/listing.txt "$CHROMA_IMAGES/system-release.listing.txt"
docker rm chroma-out >/dev/null
# docker cp keeps the build's fixed file time (2000-01-01): give the outputs the real one, so
# make-release-a13.sh's "older than another system-*.img" guard sees this as the newest build
touch "$CHROMA_IMAGES/system-release.img" "$CHROMA_IMAGES/system-release.build.prop" "$CHROMA_IMAGES/system-release.listing.txt"
(cd "$CHROMA_IMAGES" && { sha256sum system-release.img system-release.build.prop system-release.listing.txt 2>/dev/null \
    || shasum -a 256 system-release.img system-release.build.prop system-release.listing.txt; } > system-release.sha256)
python3 "$(dirname "$0")/check-release.py" --image-check "$CHROMA_IMAGES/system-release.build.prop" \
    "$CHROMA_IMAGES/system-release.listing.txt" || { echo "RELEASE IMAGE CHECK FAILED"; rm -f "$CHROMA_IMAGES/system-release.sha256"; exit 1; }
line 100 "signed: $CHROMA_IMAGES/system-release.img"; echo
grep "^ro.build" "$LOG"
echo "SIGN DONE"
