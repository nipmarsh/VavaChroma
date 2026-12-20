#!/bin/bash
# Compare two snapshots by section. Usage: device-snapshot-diff.sh DIR_A DIR_B
# Volatile sections (uptime, temperatures, meminfo, df) are shown but only as side-by-side values.
A=${1:?usage: device-snapshot-diff.sh A B}; B=${2:?}
for f in $(cd "$A" && ls *.txt; cd "$B" && ls *.txt) ; do echo $f; done | sort -u | while read -r f; do
  [ "$f" = _meta.txt ] && continue
  echo "################ $f"
  if [ ! -f "$A/$f" ] || [ ! -f "$B/$f" ]; then echo "(only in $([ -f "$A/$f" ] && echo A || echo B))"; continue; fi
  case "$f" in
    uptime.txt|temperatures.txt|meminfo-*|df.txt)
      echo "--- A"; head -12 "$A/$f"; echo "--- B"; head -12 "$B/$f";;
    *) diff -U0 "$A/$f" "$B/$f" | grep -v -E '^(---|\+\+\+|@@)' | head -${DIFF_MAX:-80} | sed 's/^-/A: /; s/^+/B: /';;
  esac
done
