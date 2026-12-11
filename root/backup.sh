#!/bin/sh
# Read-only, sha1-checked backup of every partition except userdata/cache (~2.5 GB): macOS/Linux shortcut for
# chroma-root.py. The images contain the projector's own keys: keep them private.
#   sh backup.sh <projector-ip> <output-folder>
[ $# = 2 ] || { echo "usage: sh backup.sh <projector-ip> <output-folder>"; exit 1; }
exec python3 -I "$(dirname "$0")/chroma-root.py" "$1" backup "$2"
