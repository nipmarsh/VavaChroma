#!/bin/bash
# Read-only snapshot of the projector into OUTDIR (one file per section). Usage: device-snapshot.sh OUTDIR
# Only reads over adb; writes nothing on the device, presses no key, never touches the network settings
# or any /storage path other than emulated. Serials, MACs, IPs, SSIDs and ids are masked.
set -u
. "$(dirname "$0")/config.sh"
OUT=${1:?usage: device-snapshot.sh OUTDIR}
mkdir -p "$OUT"
chroma_need_ip || exit 1
A() { "$ADB" -s "$CHROMA_SERIAL" shell "$@" 2>&1 | tr -d '\r'; }
# Mask identifying values.
mask() {
  sed -E \
    -e 's/([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}/XX:XX:XX:XX:XX:XX/g' \
    -e 's/([0-9]{1,3}\.){3}[0-9]{1,3}/N.N.N.N/g' \
    -e 's/(serialno|serial|ro\.boot\.serialno|ril\.serialnumber)([^=:]*)([=:] *)\[?[^] ]*\]?/\1\2\3<masked>/I' \
    -e 's/^(\[[^]]*(serial|mac|wifi_addr|ssid|imei|deviceid|uuid|sn)[^]]*\]): \[.*\]/\1: [<masked>]/I' \
    -e 's/^((android_id|bluetooth_address|bluetooth_name|device_name|wifi_[a-z_]*|wifi_ssid|last_[a-z_]*ssid|lock_screen_[a-z_]*|advertising_id|android_id|user_serial_number|ethernet_[a-z_]*|ip_[a-z_]*|net_[a-z_]*|hdcp[a-z_]*|device_provisioned_id|zeasn[a-z_]*|alexa[a-z_]*|amazon[a-z_]*|account[a-z_]*)=).*/\1<masked>/I' \
    -e 's/(SSID|ssid)[=:] *"?[^",}]*"?/\1=<masked>/g'
}
sec() { # sec NAME  (stdin -> file)
  mask > "$OUT/$1.txt"
}
n=0; total=19
step() { n=$((n+1)); printf '[%2d/%d] %s\n' "$n" "$total" "$1"; }

"$ADB" -s "$CHROMA_SERIAL" get-state >/dev/null 2>&1 || { echo "projector not reachable" >&2; exit 1; }
{ date '+snapshot %Y-%m-%d %H:%M'; } > "$OUT/_meta.txt"

step getprop;          A getprop | sort | sec getprop
step packages;         A pm list packages -f -U --show-versioncode | sort | sec packages
step permissions;      { A pm list permissions -g; } | sec permission-list
step grants-system
{
  for p in $(A pm list packages -s | sed 's/package://' | sort); do
    echo "== $p"; A dumpsys package "$p" | awk '/requested permissions:/{r=1;next} /install permissions:/{r=2;next} /User 0:/{r=3;next} /runtime permissions:/{r=4;next} /^$/{r=0} r>=2' | grep -E 'granted=|^ *[a-z.A-Z_]+: ' | grep -E 'granted=true|granted=false' | sed -E 's/^ +//' | sort -u
  done
} | sec grants-system
step appops
{
  for p in $(A pm list packages | sed 's/package://' | grep -i -E 'prism|store|aptoide|projectivy' | sort); do echo "== $p"; A appops get "$p"; done
} | sec appops
step settings
for ns in global secure system; do A settings list $ns | sort | sec settings-$ns; done
step home;  A cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.HOME | sec home-activities
step services-running
A dumpsys activity services | grep -E '^ *\* ServiceRecord' | sed -E 's/.*ServiceRecord\{[0-9a-f]+ u[0-9]+ ([^ }]+).*/\1/' | sort -u | sec activity-services
step service-list;  A service list | sed -E 's/^[0-9]+\t//' | sort | sec service-list
step media
{ A dumpsys media.player | head -60; echo "== codecs"; A dumpsys media.codec 2>&1 | grep -E 'name=|Codec|\.' | head -200; echo "== media_codecs files"; A ls /vendor/etc/media_codecs*.xml /system/etc/media_codecs*.xml /odm/etc/media_codecs*.xml; } | sec media
step mounts;  A cat /proc/mounts | grep -v '^/dev/fuse' | grep -v '/storage/' | sec mounts
step df;      A df | grep -v '/storage/[^e]' | grep -v '/mnt/media_rw' | sec df
step meminfo; A dumpsys meminfo | sed -n '1,/^Total PSS by category/p' | sec meminfo-by-process
A dumpsys meminfo | sed -n '/^Total RAM/,$p' | head -30 | sec meminfo-total
step dropbox
A dumpsys dropbox | grep -E '^[0-9-]+ [0-9:]+ [A-Za-z_@]+ ' | awk '{print $3}' | sort | uniq -c | sort -rn | sec dropbox-tag-counts
A dumpsys dropbox | grep -E '(crash|anr|wtf|lowmem)' | grep -E '^[0-9-]+ ' | sec dropbox-list
step avc
A logcat -d -b all | grep ' avc: ' > "$OUT/.avc.raw"
{ echo "total: $(wc -l < "$OUT/.avc.raw" | tr -d ' ')"; echo "== by scontext"; grep -o 'scontext=[^ ]*' "$OUT/.avc.raw" | sed 's/scontext=u:[a-z]*://; s/:s0.*//' | sort | uniq -c | sort -rn | head -40
  echo "== by tcontext/class"; grep -o 'tclass=[^ ]*' "$OUT/.avc.raw" | sort | uniq -c | sort -rn | head -15
  echo "== by comm"; grep -o 'comm="[^"]*"' "$OUT/.avc.raw" | sort | uniq -c | sort -rn | head -30; } | sec avc-counts
rm -f "$OUT/.avc.raw"
step temperatures
{ A logcat -d -b all | grep -i 'AT+Temperature' | tail -5; } | sec temperatures
step uptime;   { A uptime; A cat /proc/uptime; A getprop ro.build.fingerprint; A getprop sys.boot_completed; } | sec uptime
step "kernel/packages version"; { A uname -a; A getprop ro.build.version.incremental; } | sec kernel
step done
echo "snapshot in $OUT"; du -sh "$OUT" | cut -f1
