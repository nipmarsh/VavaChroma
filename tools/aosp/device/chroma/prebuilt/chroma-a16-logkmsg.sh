#!/system/bin/sh
# Android 16 bring-up only (chroma-a16-logkmsg.rc). logcat -f /dev/kmsg dies: it writes 4 KB blocks and the kernel
# refuses a record over ~1 KB (a16-s1h). Through a pipe logcat flushes every message; one short write per line here.
logcat -b main -b system -b crash -v brief '*:E' | while IFS= read -r l; do
    print -r -- "chromalog: ${l:0:900}"
done > /dev/kmsg
