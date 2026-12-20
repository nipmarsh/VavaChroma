#!/bin/bash
echo "$*" >> "${FAKE_DIR:?}/lock.log"
# FAKE_LOCK_WHO: the holder "who" reports (default: free, prints nothing)
[ "$1" = who ] && [ -n "${FAKE_LOCK_WHO:-}" ] && echo "$FAKE_LOCK_WHO"
exit 0
