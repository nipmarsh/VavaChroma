#!/bin/bash
# Fake adb for tools/tests/test_ota_adb_sim.py: a v9 projector as found on 2026-12-17 (serial 1, Prism uid 10016, the
# fixtures' key, fallback flag boot_size), with a tiny fake chroma-ota that answers the doorbell. State in $FAKE_DIR.
# Knobs: FAKE_STATUS (initial status line, default none), FAKE_FALLBACK (boot_size), FAKE_TEMP_CW (54),
# FAKE_STAGE_ANSWER (default "STAGED <FAKE_NEW_SERIAL> <FAKE_NEW_VERSION>"), FAKE_APPLY_ANSWER (default APPLYING ...),
# FAKE_NEW_SERIAL (2), FAKE_NEW_VERSION (1.0.1), FAKE_BOOT_SHA (sha256 the boot partition answers), FAKE_INC_FILES,
# FAKE_ARMED (chroma_armed, 0), FAKE_FAIL (chroma_fail, x), FAKE_TOKEN (bootok, b), FAKE_NO_ROOT=1, FAKE_IGNORE=1
# (the helper never takes REQUEST), FAKE_HELPER_SHA (sha256 of the running /system/bin/chroma-ota; default v9's, older
# than the prebuilt), FAKE_PREBUILT_SHA (the new helper's: its "booted" settles leftovers), FAKE_OTA_FILES (more
# names in /data/chroma/ota, e.g. "pending armed staged rollback" left by an older run), FAKE_SELINUX (Permissive),
# FAKE_UPGRADE_MODE (null), FAKE_OAD_STATUS (finish), FAKE_PROBE (chroma_probe, none), FAKE_UPG_FILES (3rd_rw/upgrade),
# FAKE_PROBE_OUTCOME (what MBOOT does at a restart while the probe is armed: pass, rerun, noshell, notrun, off),
# FAKE_PROBEENV (chroma_probe_env, none), FAKE_UPGRADE_IMAGE (UpgradeImage, none), FAKE_INSTALL_COMPLETE (the
# MstarUpgrade_complete read after an install: 0, MBOOT's start-up reset), FAKE_INSTALL_UPGRADE_IMAGE (what an
# install leaves in UpgradeImage: /upgrade/MTKUpgrade.bin), FAKE_COOL (the cool-down's readings, "cw/blue" words, one
# per logcat call 5 s apart, the last one repeated; "x/x" = no reading; default 54/47), FAKE_NO_HOLD=1 (the fan hold
# does not start), FAKE_APPLY_DROP=1 (adb gone right after the apply ring, until the restart is over: no poll reads
# APPLYING), FAKE_POLL_FLAKE=n (the first n polls after the apply ring get no answer), FAKE_STAGE_DROP=1 (no poll
# answers after the stage ring).
# The env is shared with tools/tests/fake-mboot-env.py.
# Every call goes to $FAKE_DIR/calls.log.
D=${FAKE_DIR:?}; mkdir -p "$D/remote"
[ "$1" = -s ] && shift 2
echo "$*" >> "$D/calls.log"
st() { cat "$D/$1" 2>/dev/null || echo "${2:-}"; }
put() { printf '%s' "$2" > "$D/$1"; }
NS=${FAKE_NEW_SERIAL:-2}; NV=${FAKE_NEW_VERSION:-1.0.1}
[ -f "$D/init" ] || {
    put init 1; put status "${FAKE_STATUS:-}"; put mtime 100; put serial 1; put version 1.0.0; put armed "${FAKE_ARMED:-0}"
    put complete 0; put cota ""; put fail "${FAKE_FAIL:-x}"; put inc "${FAKE_INC_FILES:-}"
    put pub ad61f49981d519acfixture; put rb 42cbf5b887123772release; put req ""; put offline 0
    put bin "${FAKE_HELPER_SHA:-9f9f9f9f9f9f9f9fv9helper}"; put binmnt 0; put otaf "${FAKE_OTA_FILES:-}"
    put umode "${FAKE_UPGRADE_MODE:-null}"; put oadst "${FAKE_OAD_STATUS-finish}"; put probe "${FAKE_PROBE:-}"
    put probeenv "${FAKE_PROBEENV:-}"; put upg "${FAKE_UPG_FILES:-}"; put offmode ""; put uimg "${FAKE_UPGRADE_IMAGE:-}"
}
case "$1" in
  connect) exit 0;;
  reboot)   # MBOOT at the restart: the armed probe in 3rd_rw runs (or not), then Android starts
      if [ "$(st umode)" = oad ] && [ "$(st complete)" = 0 ] && [ "$(st upg)" = "MTKUpgrade.bin " ]; then
          case "${FAKE_PROBE_OUTCOME:-pass}" in
            # MBOOT sets UpgradeImage when it starts the update (after the probe recorded it, -i empty), its start-up
            # path sets complete back to 0
            pass)  put probe r; put probeenv "uoad-m0-o-s-i"; put armed 0; put umode null; put complete 0; put oadst finish
                   put uimg /upgrade/MTKUpgrade.bin;;
            rerun) put probe rr; put probeenv "uoad-m0-o-s-i"; put armed 0; put umode null; put complete 0; put oadst finish
                   put uimg /upgrade/MTKUpgrade.bin;;
            noshell) put probeenv "uoad-m0-o-s-i"; put armed 0; put umode null; put complete 0; put oadst finish;;
            notrun) put umode "";;
          esac
          [ "$(st armed)" = 0 ] && put upg ""      # clean_oad at the start
      fi
      put offmode probe
      if [ "${FAKE_PROBE_OUTCOME:-pass}" = off ]; then put offline 100000; else put offline 2; fi
      exit 0;;
  push) sz=$(stat -f %z "$2" 2>/dev/null || stat -c %s "$2"); echo "$sz $2" > "$D/remote/$(basename "$3")"; exit 0;;
  logcat)
      if [ "$*" = "logcat -d -b main -v epoch -t 2000" ]; then
          set -- ${FAKE_COOL:-54/47}; n=$(st cooln 0); put cooln $((n + 1))
          [ $((n + 1)) -le $# ] && shift $n || shift $(($# - 1))
          [ "$1" = x/x ] && exit 0
          echo "  $((1797600000 + n * 5)).012  3057  4592 I HidlProjectorListener: PostEvent_GetGeneralInfo AT+Temperature#NtcCw1:${1%/*},NtcBlueLaser1:${1#*/},NtcRedLaser1:35,NtcGreenLaser1:39,NtcEnv1:22,NtcDmd1:43"
      elif [ "$*" = "logcat -d -b main -t 5000" ]; then
          echo "12-17 23:00:00.000 I/FanApp(1): AT+Temperature#NtcCw1:${FAKE_TEMP_CW:-54},NtcBlueLaser1:47,NtcRedLaser1:30,NtcEnv1:22"
      else echo "12-17 23:00:01.000 I/ChromaProbe(1): chroma-ota booted done"; fi
      exit 0;;
  shell) shift;;
  *) exit 0;;
esac
c="$*"
case "$c" in
  "getprop sys.boot_completed")
      n=$(st offline 0)
      if [ "$n" -gt 0 ]; then
          put offline $((n - 1))
          if [ "$n" = 1 ] && [ "$(st offmode)" != probe ]; then   # MBOOT ran the apply script; the new system starts and chroma-ota booted runs
              put serial "$NS"; put version "$NV"; put status "INSTALLED $NS $NV"; put mtime 300
              put armed 1; put complete "${FAKE_INSTALL_COMPLETE:-0}"; put cota done; put fail ""; put inc ""
              put uimg "${FAKE_INSTALL_UPGRADE_IMAGE:-/upgrade/MTKUpgrade.bin}"
          fi
          exit 1
      fi
      echo 1; exit 0;;
  "dumpsys package org.prism.projector") echo "    userId=10016"; exit 0;;
  "stat -c %s /data/local/tmp/chroma-ota-sim/"*) f=${c#stat -c %s /data/local/tmp/chroma-ota-sim/}; f=${f%% *}; [ -f "$D/remote/$f" ] && cut -d' ' -f1 "$D/remote/$f"; exit 0;;
  "rm -rf /data/local/tmp/chroma-ota-sim"*|"mkdir -p /data/local/tmp/chroma-ota-sim"*) exit 0;;
esac
case "$c" in "su 0 sh -c "*) ;; *) exit 0;; esac
[ -n "${FAKE_NO_ROOT:-}" ] && { echo "su: not found"; exit 1; }
case "$c" in
  *SIMFACTS*)
      cat <<EOF
SIMFACTS=1
boot=1
uid0=0
debuggable=1
serial=$(st serial)
version=$(st version)
prop=idle
svc_stage=stopped
svc_apply=stopped
svc_clear=stopped
helper=755
ota_bin=$(st bin)
ota_bin_mnt=$(st binmnt 0)
ota_bin_label=u:object_r:system_file:s0
selinux=${FAKE_SELINUX:-Permissive}
inc=10016 700
inc_files=$(st inc)
ota_files=.lock fallback incoming log $(st otaf) $( [ -n "$(st status)" ] && echo status)
status=$(st status)
fallback=${FAKE_FALLBACK:-boot_size}
upgrade_files=$(st upg)
df=/dev/block/mmcblk0p29 26303244 141272 26014516 1% /data/user/0
bootok=${FAKE_TOKEN:-b}
pub=$(st pub)
rb=$(st rb)
env_MstarUpgrade_complete=$(st complete)
env_chroma_armed=$(st armed)
env_chroma_cid=62
env_chroma_fail=$(st fail)
env_chroma_ota=$(st cota)
env_upgrade_mode=$(st umode)
env_OadUpgradeStatus=$(st oadst)
env_chroma_probe=$(st probe)
env_chroma_probe_env=$(st probeenv)
env_UpgradeImage=$(st uimg)
env_bootcmd=run chroma_check; mmc read.p 0x2300
EOF
      exit 0;;
  *SIMPOLL*)
      [ "$(st dropped 0)" = 1 ] && [ "$(st offline 0)" -gt 0 ] && exit 1      # adb: device offline
      [ "$(st dropped 0)" = s ] && exit 1
      n=$(st flake 0); [ "$n" -gt 0 ] && { put flake $((n - 1)); exit 1; }
      printf 'SIMPOLL=1\nstatus=%s\nmtime=%s\nprop=idle\nsvc=stopped\nreq=%s\nrbb=\nrbs=\n' "$(st status)" "$(st mtime)" "$(st req)"
      exit 0;;
  *"/by-name/boot | sha256sum"*) echo "${FAKE_BOOT_SHA:-0000}  -"; exit 0;;
  *"mount -o bind /data/local/tmp/chroma-ota-trust/chroma-ota /system/bin/chroma-ota"*)
      put bin "$(shasum -a 256 "$(cut -d' ' -f2- "$D/remote/chroma-ota")" | cut -d' ' -f1)"; put binmnt 1
      echo BOUND; exit 0;;
  *"/system/bin/chroma-ota booted"*)
      # the new helper settles what an older apply left (ROLLED_BACK, files removed); v9's leaves it all
      if [ "$(st bin)" = "${FAKE_PREBUILT_SHA:-none}" ] && [ -n "$(st otaf)" ]; then
          put status "ROLLED_BACK 2"; put mtime 150; put otaf ""
      fi
      echo "RC=0"; exit 0;;
  *"mount -o bind"*)
      case "$c" in *ota-pub.bin*) put pub "$(shasum -a 256 "$(cut -d' ' -f2- "$D/remote/ota-pub.bin")" | cut -d' ' -f1)";; esac
      case "$c" in *"mount -o bind /data/local/tmp/chroma-ota-trust/ota-rollback.bin"*)
          put rb "$(shasum -a 256 "$(cut -d' ' -f2- "$D/remote/ota-rollback.bin")" | cut -d' ' -f1)";; esac
      echo BOUND; exit 0;;
  *"cp /data/local/tmp/chroma-ota-sim/MTKUpgrade.bin /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"*)
      put upg "MTKUpgrade.bin "
      echo "$(shasum -a 256 "$(cut -d' ' -f2- "$D/remote/MTKUpgrade.bin")" | cut -d' ' -f1)  /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"
      exit 0;;
  *"rm -f /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin"*) put upg ""; exit 0;;
  *"echo MOVED"*) put inc "ota.json ota.json.sig system.img boot.img ota-apply.bin READY "; echo MOVED; exit 0;;
  *"ls -ln /data/chroma/ota/incoming"*)
      for f in $(st inc); do echo "-rw------- 1 10016 10016 123 2026-12-17 23:40 $f"; done; exit 0;;
  *"ls -A /data/chroma/ota/incoming"*) for f in $(st inc); do echo "$f"; done; exit 0;;
  *"setprop sys.chroma.ota stage"*)
      if [ -n "${FAKE_IGNORE:-}" ]; then put req /data/chroma/ota/incoming/REQUEST; echo RUNG; exit 0; fi
      [ -n "${FAKE_STAGE_DROP:-}" ] && put dropped s
      put status "${FAKE_STAGE_ANSWER:-STAGED $NS $NV}"; put mtime 200; put inc ""; echo RUNG; exit 0;;
  *"setprop sys.chroma.ota apply"*)
      a=${FAKE_APPLY_ANSWER:-APPLYING $NS $NV}
      put status "$a"; put mtime 250
      case "$a" in APPLYING*) put armed 1; put offline 3;; esac
      [ -n "${FAKE_APPLY_DROP:-}" ] && put dropped 1
      put flake "${FAKE_POLL_FLAKE:-0}"
      echo RUNG; exit 0;;
  *"setprop sys.chroma.ota clear"*)
      # chroma-ota may_free: while an install looks pending (pending, armed) status and folders are kept
      case " $(st otaf) " in *" pending "*|*" armed "*) ;; *) put status IDLE; put otaf "";; esac
      put mtime 260; put inc ""; echo RUNG; exit 0;;
  *"nohup app_process /system/bin org.prism.projector.HardwareGuard cool-hold"*)
      [ -n "${FAKE_NO_HOLD:-}" ] || echo HOLDING; exit 0;;
  *"touch /data/local/tmp/chroma-cool.stop"*) exit 0;;
  *"tail -n"*) echo "1797536023 stage: status STAGED $NS $NV"; exit 0;;
esac
exit 0
