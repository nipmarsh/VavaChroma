#!/bin/bash
# Download / resume the Android source gently (Google rate-limits big parallel fetches), drop the projects
# the build does not need (local_manifests/chroma-remove.xml) and delete their git data.
set -uo pipefail
. "$(dirname "$0")/../config.sh"
chroma_docker
JOBS=${JOBS:-4}
docker run --rm -i --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
    bash -c 'mkdir -p /aosp/.repo/local_manifests && cat > /aosp/.repo/local_manifests/chroma-remove.xml' \
    < "$(dirname "$0")/local_manifests/chroma-remove.xml"
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" bash -c "
  cd /aosp; du -sh /aosp
  for try in 1 2 3; do
    repo sync -c -j$JOBS --no-tags --no-clone-bundle --optimized-fetch --retry-fetches=5 2>&1 | grep -vE '^(Fetching|Checking out|Updating files)' | tail -20
    [ \${PIPESTATUS[0]} -eq 0 ] && { echo SYNC OK; break; }
    echo \"sync try \$try had errors, waiting 120 s\"; sleep 120
  done
  for n in platform/prebuilts/android-emulator platform/prebuilts/bazel/darwin-x86_64 platform/prebuilts/clang/host/darwin-x86 platform/prebuilts/go/darwin-x86 platform/prebuilts/qemu-kernel platform/test/mlts/models; do
    p=\${n#platform/}; rm -rf .repo/project-objects/\$n.git .repo/projects/\$p.git \$p && echo removed \$p
  done
  du -sh /aosp; echo CLEAN DONE"
