#!/bin/sh
# Chroma root install, macOS/Linux shortcut for chroma-root.py (which also runs on Windows: see README-ROOT.txt).
#   sh install.sh <projector-ip> install | uninstall | patch-off | patch-on | status | reboot
exec python3 -I "$(dirname "$0")/chroma-root.py" "$@"
