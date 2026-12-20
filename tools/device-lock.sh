#!/bin/bash
# One agent drives the projector at a time. Usage: device-lock.sh take NAME | release NAME | who
L="$(cd "$(dirname "$0")/.." && pwd)/.superpowers/sdd/device.lock"
case "$1" in
  take) while ! (set -C; echo "$2 $(date +%H:%M)" > "$L") 2>/dev/null; do printf '\r\033[Kprojector busy: %s' "$(cat "$L" 2>/dev/null)"; sleep 10; done; printf '\r\033[Kprojector taken by %s\n' "$2";;
  release) [ "$(cut -d' ' -f1 "$L" 2>/dev/null)" = "$2" ] && rm -f "$L"; echo released;;
  who) cat "$L" 2>/dev/null || echo free;;
esac
