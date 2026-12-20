#!/bin/bash
# Stub of tools/projector-check.sh for the runner test: logs its arguments, fails the stages named in FAKE_STAGE_FAIL (separated by |).
echo "$*" >> "${FAKE_DIR:?}/stages.log"
echo "$* held=${REMOTE_CHECK_LOCK_HELD:-}" >> "${FAKE_DIR:?}/stages-env.log"
case "|${FAKE_STAGE_FAIL:-}|" in *"|$*|"*) echo "FAIL  fake failure in $*"; exit 1;; esac
echo "PASS fake $*"
# stage3 remote)   <- present only when FAKE_HAS_REMOTE=1 makes the runner see it (see the test)
exit 0
