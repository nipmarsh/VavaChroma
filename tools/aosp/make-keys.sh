#!/bin/bash
# Makes your own signing keys for the build (once), in the source tree's vendor/chroma/security/, and keeps
# a copy in $CHROMA_DATA/keys. Keep both private: anyone with them can sign updates your projector trusts.
# Keys already there are never replaced (a projector installed with one set refuses apps signed with another).
set -euo pipefail
. "$(dirname "$0")/../config.sh"
chroma_docker
SUBJECT=${SUBJECT:-/CN=VAVA Chroma Android 13 (own build)}
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp -e SUBJECT="$SUBJECT" "$CHROMA_DOCKER_IMAGE" bash -c '
  set -e; K=/aosp/vendor/chroma/security; mkdir -p $K
  for k in releasekey platform shared media networkstack sdk_sandbox bluetooth testkey; do
    [ -f $K/$k.pk8 ] && { echo "kept $k"; continue; }
    echo | /aosp/development/tools/make_key $K/$k "$SUBJECT" >/dev/null 2>&1 || [ -f $K/$k.pk8 ]
    echo "made $k"
  done'
mkdir -p "$CHROMA_DATA/keys"; chmod 700 "$CHROMA_DATA/keys"
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" \
    tar -C /aosp/vendor/chroma/security -cf - . | tar -C "$CHROMA_DATA/keys" -xf -
echo "KEYS READY (copy kept in $CHROMA_DATA/keys)"
