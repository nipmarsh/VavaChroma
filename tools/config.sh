# Settings shared by every tool. Nothing about one computer or one projector is written in the scripts:
# each value below is a default, and you change it in chroma.conf at the top of the repository
# (copy chroma.conf.example; it is not in git) or in the environment, e.g. CHROMA_IP=192.168.1.20 sh tools/...
#
# Scripts load it with:   . "$(dirname "$0")/config.sh"       (tools/)
#                         . "$(dirname "$0")/../config.sh"    (tools/aosp/)

# Repository top folder: the first folder above the calling script that holds tools/config.sh.
CHROMA_REPO=$(cd "$(dirname "$0")" && while [ ! -f tools/config.sh ] && [ "$PWD" != / ]; do cd ..; done; pwd)
# The environment wins over chroma.conf for the Android version (tools/aosp/switch-tree.sh and one-off builds set it per command,
# e.g. CHROMA_ANDROID=13 sh tools/aosp/build.sh, whatever chroma.conf pins).
_env_android=${CHROMA_ANDROID:-}; _env_release16=${CHROMA_RELEASE16:-}
# ... and for the image folder: CHROMA_IMAGES=.../rel16 keeps a 16 release build from overwriting the 1.0 images.
_env_images=${CHROMA_IMAGES:-}
[ -f "$CHROMA_REPO/chroma.conf" ] && . "$CHROMA_REPO/chroma.conf"
[ -n "$_env_android" ] && CHROMA_ANDROID=$_env_android
[ -n "$_env_release16" ] && CHROMA_RELEASE16=$_env_release16
[ -n "$_env_images" ] && CHROMA_IMAGES=$_env_images
unset _env_android _env_release16 _env_images

# --- Where things go on this computer ------------------------------------------------------------
# Everything large lives under CHROMA_DATA. The Android build alone needs about 250 GB: put it on a
# disk with room (e.g. CHROMA_DATA=/Volumes/Big/chroma on macOS, /mnt/big/chroma on Linux).
: "${CHROMA_DATA:=$CHROMA_REPO/work}"
: "${CHROMA_IMAGES:=$CHROMA_DATA/images}"        # built system images, install files for the USB stick
: "${CHROMA_LOGS:=$CHROMA_DATA/logs}"            # build logs
: "${CHROMA_WORK:=$CHROMA_DATA/scratch}"      # test and development scratch (quick app builds, checks, captures)
: "${CHROMA_VENDOR:=$CHROMA_REPO/tools/aosp/device/chroma/prebuilt/vava9}"   # VAVA files from your projector

# --- Build machine -------------------------------------------------------------------------------
# Linux: the build runs in Docker directly. macOS: in a colima Linux VM (Rosetta), kept in CHROMA_VM_DIR.
# Windows: use WSL2 (Ubuntu) and follow the Linux steps inside it.
: "${CHROMA_VM_DIR:=$CHROMA_DATA/colima}"
: "${CHROMA_VM_PROFILE:=aosp}"
: "${CHROMA_VM_CPUS:=$( (sysctl -n hw.ncpu || nproc) 2>/dev/null)}"
: "${CHROMA_VM_MEMORY:=32}"                      # GB; 32 is the least that builds reliably
: "${CHROMA_VM_DISK:=380}"                       # GB, grows as used
: "${CHROMA_DOCKER_IMAGE:=chroma-aosp:13}"
: "${CHROMA_DOCKER_VOLUME:=aosp}"                # Docker volume holding the Android source and build
: "${CHROMA_JOBS:=$CHROMA_VM_CPUS}"
# Android version to build: 13 (default) or 16. Picks the source tag, the patch folder, the projects and the lunch target.
: "${CHROMA_ANDROID:=13}"
: "${CHROMA_RELEASE16:=}"                        # Android 16 only: the tag's release config (lunch chroma_tv_arm-<release>-<variant>)
PROJECTS_13="build/make build/soong cts frameworks/base packages/apps/TvSettings packages/modules/Bluetooth packages/modules/Connectivity packages/modules/Wifi system/core system/sepolicy"
case "$CHROMA_ANDROID" in
    13)
        : "${CHROMA_AOSP_TAG:=android-13.0.0_r84}"
        CHROMA_PATCH_DIR=$CHROMA_REPO/tools/aosp/patches
        CHROMA_PROJECTS=$PROJECTS_13
        CHROMA_LUNCH_BASE=chroma_tv_arm ;;
    16)
        CHROMA_AOSP_TAG=${CHROMA_AOSP_TAG16:-android-16.0.0_r4}
        CHROMA_PATCH_DIR=$CHROMA_REPO/tools/aosp/patches-16
        CHROMA_PROJECTS="$PROJECTS_13 frameworks/av packages/modules/vndk prebuilts/vndk/v28 test/vts-testcase/hal test/mlts/benchmark device/generic/trusty trusty/vendor/google/aosp packages/modules/Nfc bionic frameworks/native system/memory/libmeminfo packages/inputmethods/LeanbackIME hardware/interfaces"
        CHROMA_LUNCH_BASE=chroma_tv_arm${CHROMA_RELEASE16:+-$CHROMA_RELEASE16} ;;
    *) echo "CHROMA_ANDROID must be 13 or 16 (it is '$CHROMA_ANDROID')" >&2; exit 1 ;;
esac

# --- The projector -------------------------------------------------------------------------------
# Its network address: shown by Chroma Toolbox's last line, or in your router's device list.
: "${CHROMA_IP:=}"
: "${CHROMA_ADB_PORT:=5555}"
: "${CHROMA_SERIAL:=${CHROMA_IP:+$CHROMA_IP:$CHROMA_ADB_PORT}}"

# adb: from PATH, else from the Android SDK in its usual places.
if [ -z "${ADB:-}" ]; then
    for a in "$(command -v adb 2>/dev/null)" "${ANDROID_HOME:-}/platform-tools/adb" \
             "$HOME/Library/Android/sdk/platform-tools/adb" "$HOME/Android/Sdk/platform-tools/adb"; do
        [ -n "$a" ] && [ -x "$a" ] && { ADB=$a; break; }
    done
fi
: "${ADB:=adb}"

# Optional: a camera that photographs the projected picture (tools/screen-photo.sh), e.g. an
# AmbiVision on this computer: http://localhost:8080. Empty: no photos.
: "${CHROMA_CAMERA_URL:=}"

export CHROMA_REPO CHROMA_DATA CHROMA_IMAGES CHROMA_LOGS CHROMA_WORK CHROMA_VENDOR CHROMA_VM_DIR CHROMA_VM_PROFILE \
    CHROMA_DOCKER_IMAGE CHROMA_DOCKER_VOLUME CHROMA_JOBS CHROMA_AOSP_TAG CHROMA_ANDROID CHROMA_RELEASE16 CHROMA_PATCH_DIR CHROMA_PROJECTS CHROMA_LUNCH_BASE CHROMA_IP CHROMA_SERIAL ADB \
    CHROMA_CAMERA_URL

# --- Helpers -------------------------------------------------------------------------------------
# Point docker at the build machine (macOS: the colima VM; Linux: the local Docker).
chroma_docker() {
    if [ "$(uname)" = Darwin ]; then
        export COLIMA_HOME=$CHROMA_VM_DIR
        export DOCKER_HOST=unix://$CHROMA_VM_DIR/$CHROMA_VM_PROFILE/docker.sock
    fi
}
# Stop when the source tree in the build volume is not the tag CHROMA_ANDROID wants (patches would not apply).
chroma_tree_check() (
    chroma_docker
    # repo info exits non-zero on a real tree ("project platform/manifest not found") but still prints the header: ignore its status
    out=$(docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
        bash -c 'cd /aosp && repo info platform/manifest 2>&1 || true' 2>&1) || true
    have=$(printf '%s\n' "$out" | sed -n 's/^Manifest branch: *//p' | head -1 | sed 's|^refs/tags/||; s|^refs/heads/||')
    if [ "$have" != "$CHROMA_AOSP_TAG" ]; then
        echo "tree is ${have:-unknown}, CHROMA_ANDROID=$CHROMA_ANDROID wants $CHROMA_AOSP_TAG" >&2
        exit 1
    fi
)
# Android 16 needs the tag's release config for lunch (CHROMA_RELEASE16); stop before docker when it is missing.
chroma_need_release() {
    if [ "$CHROMA_ANDROID" = 16 ] && [ -z "$CHROMA_RELEASE16" ]; then
        echo "BUILD FAILED: set CHROMA_RELEASE16 (the tag's release config)"; exit 1
    fi
}
# The docker -e arguments every script that lunches must pass (unquoted: $CHROMA_DOCKER_ENV), so the product makefile sees
# the same Android as the host: CHROMA_ANDROID always, CHROMA_S1_MINIMAL only when set (empty would beat make's default).
CHROMA_DOCKER_ENV="-e CHROMA_LUNCH_BASE=$CHROMA_LUNCH_BASE -e CHROMA_ANDROID=$CHROMA_ANDROID${CHROMA_RELEASE16:+ -e CHROMA_RELEASE16=$CHROMA_RELEASE16}${CHROMA_S1_MINIMAL:+ -e CHROMA_S1_MINIMAL=$CHROMA_S1_MINIMAL}"
# Stop with a clear message when the projector's address is needed and not set.
chroma_need_ip() {
    [ -n "$CHROMA_SERIAL" ] && return 0
    echo "Set the projector's address first: CHROMA_IP=192.168.x.y in chroma.conf, or in front of the command." >&2
    exit 1
}
filesize() { wc -c < "$1" | tr -d ' '; }
sha1() { if command -v sha1sum >/dev/null; then sha1sum "$1"; else shasum "$1"; fi | cut -d' ' -f1; }
# Keep the computer awake while a long job runs (macOS only; Linux builds rarely sleep).
keep_awake() { command -v caffeinate >/dev/null && caffeinate -dimsu -w "$1" & }
