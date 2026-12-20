#!/bin/bash
# One-time setup: the build machine, the build image, the Android 13 source, and our changes to it.
# macOS: creates a colima Linux VM (Rosetta) in CHROMA_VM_DIR. Linux / WSL2: uses the local Docker.
# First asks where the build data goes (tools/aosp/choose-data.sh, about 300 GB, saved in chroma.conf).
# Other settings (memory, CPUs, Android tag): tools/config.sh, changed in chroma.conf.
# Downloads about 100 GB from android.googlesource.com; run tools/aosp/sync.sh to resume if it stops.
set -euo pipefail
sh "$(dirname "$0")/choose-data.sh"
. "$(dirname "$0")/../config.sh"
chroma_docker
if [ "$(uname)" = Darwin ]; then
    command -v colima >/dev/null || { echo "Install colima and docker first: brew install colima docker" >&2; exit 1; }
    mkdir -p "$CHROMA_VM_DIR"
    colima status -p "$CHROMA_VM_PROFILE" >/dev/null 2>&1 || colima start -p "$CHROMA_VM_PROFILE" --vm-type vz \
        --vz-rosetta --arch aarch64 --cpu "$CHROMA_VM_CPUS" --memory "$CHROMA_VM_MEMORY" --disk "$CHROMA_VM_DISK"
else
    command -v docker >/dev/null || { echo "Install Docker first (docs.docker.com/engine/install)" >&2; exit 1; }
fi
cd "$(dirname "$0")"
docker build --platform linux/amd64 -t "$CHROMA_DOCKER_IMAGE" .
if ! docker volume inspect "$CHROMA_DOCKER_VOLUME" >/dev/null 2>&1; then
    if [ "$(uname)" = Darwin ]; then
        docker volume create "$CHROMA_DOCKER_VOLUME" >/dev/null   # inside the VM's disk, itself in CHROMA_DATA
    else
        # Linux: Docker would keep it in its own storage (/var/lib/docker); put the ~250 GB in CHROMA_DATA instead
        mkdir -p "$CHROMA_DATA/aosp"
        docker volume create --driver local --opt type=none --opt o=bind --opt device="$CHROMA_DATA/aosp" \
            "$CHROMA_DOCKER_VOLUME" >/dev/null
    fi
fi
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp -e TAG="$CHROMA_AOSP_TAG" "$CHROMA_DOCKER_IMAGE" bash -c '
  set -e; cd /aosp
  [ -d .repo ] || repo init -u https://android.googlesource.com/platform/manifest -b $TAG --depth=1 --partial-clone --clone-filter=blob:limit=10M'
./sync.sh
./apply-patches.sh
./make-keys.sh
echo "SETUP DONE. Next: copy VAVA's files from your projector (tools/aosp/extract-vava.sh), then build (tools/build-and-watch.sh)."
