#!/bin/bash
# VAVA's Android 9 apps call Android 9 members that Android 13 removed, renamed or changed. Instead of
# putting those back into Android, each app gets the chroma-compat layer (compat/src, org.chroma.compat)
# as one more dex file, and its calls are pointed at it (compat/rewrite.py, rules in compat/rules.txt):
# Bluetooth, Wi-Fi, time zone and storage calls of the settings code they bundle, and one network
# call of MediaTek's network monitor. VAVA Settings also gets Personalization > Interface, the home screen
# choice (compat/hook-gfsettings.py, compat/src/org/chroma/compat/SettingsHook.java). The setup wizard's
# confirmation window ignores a stray Back in its first 2 s, and its last step opens Alexa's sign-in in a task of
# its own (compat/hook-bootwizard.py, WizardHook.java).
# The same bundled code also holds Android 9 numbers of internal framework resources; 22 moved in
# Android 13 and now name unrelated resources. IDMAP maps each to the Android 13 number of the same
# resource name (from aapt2 dump resources of both framework-res.apk). The one resource Android 13
# dropped (bool/enable_pbap_pce_profile, 0x011200e8) is answered by the compat layer.
# VAVA AirPlay (EAirPlay): see fix-eairplay-teardown.py. ProjectorSettings: its home stub now opens
# Prism's HomeForwarder, which opens the home screen chosen in Interface.
# AVS (Alexa): AvsInitManager.disableAccessibility (wiped every accessibility service at each start) and
# SaasManager.checkAppUpdate (silent self-update from Zeasn's server) do nothing (compat/hook-avs.py). Alexa keeps
# running, but its card page (WebView and its renderer) is let go after chroma_alexa_idle_minutes (default 10) idle
# and loaded again at the next mic key press or request (compat AvsWebViewRelease).
# LiveTV: the source key and the TV menu's "source" entry open VIEW_INPUTS without setPackage, so Prism's
# input bar (alias .InputsBar, priority 1) answers; LiveTV's own bar stays the fallback (compat/hook-livetv.py).
# Its input panel's USB entry opens Prism Files (org.prism.projector/.FilesActivity) instead of VAVA's XMExplorer,
# which the image no longer has. Its MENU panel's Image mode, Audio mode, Light source mode, Keystone and Electronic
# focus rows open Prism's screens instead of GFSettings', and MENU opens Prism's HDMI menu (ImageActivity, start 2)
# instead of VAVA's QuickSetting, which stays as the fallback (same hook).
# Its source search screens (searching, timeout) are drawn in Prism's look; LiveTV keeps their logic
# (compat/hook-source-search.py, SourceLook.java; user 2026-12-20).
# Launcher (VAVA's home screen): VavaMenu's shortcuts left out of its app list.
# HDMI quick panel (MENU on an input): ProjectorSettings' PoweronService starts org.chroma.compat.HdmiBridge, which
# does what MediaTek's TvSettingsPlus did on Android 9 for the panel's HDMI2.0/Aspect ratio rows (Global <->
# MtkTvConfig) and passes its CEC row to Android 13's CEC service (compat/hook-hdmi-bridge.py, HdmiBridge.java).
# ProjectorSettings' eye protection warning: VAVA's lowest brightness level while it shows, drawn in Prism's look
# (compat/hook-eye-protection.py, EyeLook.java; user 2026-12-20).
# ProjectorSettings' factory screen (.MainActivity) and its ShutDownActivity, TempWarningActivity and
# IrDetectBroadcastActivity get android:permission=HARDWARE_TEST in the manifest: only
# the system uid and platform-signed apps can open them (compat/hook-factory-lock.py).
# Works from the untouched copy (*.apk.orig); run before build.sh. CHROMA_PATCH_APPS="LiveTV" redoes only that app.
set -e
. "$(dirname "$0")/../config.sh"
chroma_docker
chroma_need_release
cd "$(dirname "$0")"
DIR=$CHROMA_VENDOR
# The patched apps differ between 13 and 16 (resource numbers, compat layer), and this script writes them in place.
if [ "$CHROMA_ANDROID" = 16 ] && [ "$DIR" = "$CHROMA_REPO/tools/aosp/device/chroma/prebuilt/vava9" ]; then
    echo "Android 16: this would overwrite Android 13's patched apps. Set CHROMA_VENDOR to a copy (under your home folder: docker sees no other disk)." >&2
    exit 1
fi
[ -f "$DIR/GFSettings.apk.orig" ] || [ -f "$DIR/GFSettings.apk" ] || { echo "VAVA files missing in $DIR: run tools/aosp/extract-vava.sh first" >&2; exit 1; }
# The smali build below reads the product makefile: give it this checkout's device/chroma (as build.sh does),
# not the one a build of the other Android left in the tree (Android 16 run 9 failed on a stale 13 copy).
COPYFILE_DISABLE=1 tar --no-xattrs -C device -cf - chroma 2>/dev/null | docker run --rm -i --platform linux/amd64 \
    -v "$CHROMA_DOCKER_VOLUME":/aosp "$CHROMA_DOCKER_IMAGE" bash -c 'rm -rf /aosp/device/chroma && tar -m -C /aosp/device -xf -'
docker run --rm --platform linux/amd64 -v "$CHROMA_DOCKER_VOLUME":/aosp -v "$DIR":/apks -v "$PWD":/tools:ro -v "$PWD/compat":/compat:ro \
    -e JOBS="$CHROMA_JOBS" -e CHROMA_PATCH_APPS="${CHROMA_PATCH_APPS:-}" $CHROMA_DOCKER_ENV "$CHROMA_DOCKER_IMAGE" bash -c '
set -e
B=/aosp/out/host/linux-x86/bin
# java for smali/baksmali (lunch set it before): jdk11 on 13, jdk21 on 16
J=/aosp/prebuilts/jdk/jdk11; [ -d $J ] || J=/aosp/prebuilts/jdk/jdk21
export PATH=$J/linux-x86/bin:$PATH
# 13 has external/smali (modules smali, baksmali); 16 has external/google-smali 3.0.7 (android-smali, smali-baksmali)
SMALI=smali; BAKSMALI=baksmali
[ "$CHROMA_ANDROID" != 16 ] || { SMALI=android-smali; BAKSMALI=smali-baksmali; }
if [ ! -x $B/$BAKSMALI ] || [ ! -x $B/$SMALI ]; then
    echo "== building $SMALI and $BAKSMALI"
    cd /aosp && source build/envsetup.sh >/dev/null && lunch $CHROMA_LUNCH_BASE-userdebug >/dev/null
    WITH_TIDY=0 m -j$JOBS $SMALI $BAKSMALI
fi
IDMAP=(
  0x1040122=0x104022d  # string/config_defaultAccessibilityService
  0x104012f=0x1040255  # string/config_deviceProvisioningPackage
  0x104013b=0x104001f  # string/config_feedbackIntentExtraKey
  0x104013c=0x1040020  # string/config_feedbackIntentNameKey
  0x1040146=0x104001d  # string/config_helpIntentExtraKey
  0x1040147=0x104001e  # string/config_helpIntentNameKey
  0x1040148=0x104001b  # string/config_helpPackageNameKey
  0x1040149=0x104001c  # string/config_helpPackageNameValue
  0x10406fa=0x1040996  # string/zen_mode_forever
  0x107002c=0x107006b  # array/config_hideWhenDisabled_packageNames
  0x1070033=0x107007e  # array/config_mobile_hotspot_provision_app
  0x1080335=0x108037f  # drawable/ic_corp_badge
  0x1080336=0x1080380  # drawable/ic_corp_badge_case
  0x108033f=0x1080389  # drawable/ic_corp_user_badge
  0x1080807=0x1080887  # drawable/sym_app_on_sd_unavailable_icon
  0x10e0025=0x10e0038  # integer/config_criticalBatteryWarningLevel
  0x10e0096=0x10e00fc  # integer/config_storageManagerDaystoRetainDefault
  0x10e00db=0x10e0119  # integer/default_data_warning_level_mb
  0x112004b=0x1110122  # bool/config_dreamsActivatedOnDockByDefault
  0x112004c=0x1110123  # bool/config_dreamsActivatedOnSleepByDefault
  0x112004d=0x1110125  # bool/config_dreamsEnabledByDefault
  0x1120095=0x1110000  # bool/config_sendPackageName
)
IDMAP16=(   # the same names in the Android 16 image (aapt2 dump of framework-res.apk, system-a16-s1i)
  0x1040122=0x1040231  # string/config_defaultAccessibilityService
  0x104012f=0x104026c  # string/config_deviceProvisioningPackage
  0x104013b=0x104001f  # string/config_feedbackIntentExtraKey
  0x104013c=0x1040020  # string/config_feedbackIntentNameKey
  0x1040146=0x104001d  # string/config_helpIntentExtraKey
  0x1040147=0x104001e  # string/config_helpIntentNameKey
  0x1040148=0x104001b  # string/config_helpPackageNameKey
  0x1040149=0x104001c  # string/config_helpPackageNameValue
  0x10406fa=0x1040b30  # string/zen_mode_forever
  0x107002c=0x107008b  # array/config_hideWhenDisabled_packageNames
  0x1070033=0x10700a0  # array/config_mobile_hotspot_provision_app
  0x1080335=0x1080411  # drawable/ic_corp_badge
  0x1080336=0x1080412  # drawable/ic_corp_badge_case
  0x108033f=0x108041b  # drawable/ic_corp_user_badge
  0x1080807=0x1080a2b  # drawable/sym_app_on_sd_unavailable_icon
  0x10e0025=0x10e0058  # integer/config_criticalBatteryWarningLevel
  0x10e0096=0x10e015c  # integer/config_storageManagerDaystoRetainDefault
  0x10e00db=0x10e0188  # integer/default_data_warning_level_mb
  0x112004b=0x1110160  # bool/config_dreamsActivatedOnDockByDefault
  0x112004c=0x1110162  # bool/config_dreamsActivatedOnSleepByDefault
  0x112004d=0x1110164  # bool/config_dreamsEnabledByDefault
  0x1120095=0x1110000  # bool/config_sendPackageName
)
[ "$CHROMA_ANDROID" != 16 ] || IDMAP=("${IDMAP16[@]}")
SEDIDS=(); IDPAT=
for m in "${IDMAP[@]}"; do
    SEDIDS+=(-e "s/\\b${m%%=*}\\b/${m#*=}/g"); IDPAT="$IDPAT|${m%%=*}"
done
IDPAT="\\b(${IDPAT#|})\\b"
bash /compat/build-in-docker.sh   # -> /tmp/compat/compat.dex
COMPAT_APPS=" GFSettings GFBootWizard AutoPair AVS MtkNetworkMonitorService "
for app in ${CHROMA_PATCH_APPS:-GFSettings GFBootWizard AutoPair AVS MtkNetworkMonitorService ProjectorSettings EAirPlay Launcher LiveTV}; do
    apk=/apks/$app.apk; orig=/apks/$app.apk.orig
    [ -f $orig ] || cp $apk $orig
    w=/tmp/patch/$app; mkdir -p $w; cd $w
    cp $orig work.apk
    unzip -oq $orig "classes*.dex"
    n=0
    for d in classes*.dex; do
        $B/$BAKSMALI d $d -o s_$d
        files=
        if [ $app = EAirPlay ]; then
            # Close the mirroring screen when a current Mac stops sharing (see fix-eairplay-teardown.py).
            [ -f s_$d/if.smali ] || continue
            python3 /tools/fix-eairplay-teardown.py s_$d
            $B/$SMALI a s_$d -o $d --api 28
            zip -q work.apk $d
            n=$((n+1))
            continue
        fi
        if [ $app = Launcher ]; then
            # Its app list ("Installed Software") skips the packages in expectPackageLIST, which names
            # com.appo.launcher6 twice. The second slot now names VavaMenu: its shortcuts (menu, HDMI
            # inputs) are for other launchers; the VAVA one has its own tiles, and listed them 7 times.
            f=s_$d/com/appo/launcher6/data/local/AppDataRequest.smali
            [ -f $f ] || continue
            grep -q "const-string v41, \"com.appo.launcher6\"" $f || { echo "Launcher: list slot not found"; exit 1; }
            sed -i "s/const-string v41, \"com.appo.launcher6\"/const-string v41, \"org.chroma.vavamenu\"/" $f
            $B/$SMALI a s_$d -o $d --api 28
            zip -q work.apk $d
            n=$((n+1)); echo "$app: VavaMenu left out of its app list ($d)"
            continue
        fi
        if [ $app = LiveTV ]; then
            # Source key (1) and TV menu "source" (2): drop setPackage from the VIEW_INPUTS intent; input panel USB
            # entry (4): opens Prism Files instead of the VAVA file manager; MENU panel screens (8): Prism, not
            # GFSettings (compat/hook-livetv.py).
            # The compat dex is added for SourceLook (below). Signed by the build with the platform key, like its peers.
            h=$(python3 /compat/hook-livetv.py s_$d) || exit 1
            ltvhook=$((${ltvhook:-0} | h))
            # source search screens (searching 1, timeout 2) drawn in the Prism look (compat/hook-source-search.py)
            s=$(python3 /compat/hook-source-search.py s_$d) || exit 1
            srchook=$((${srchook:-0} | s))
            # bare HDMI ports have no device info, as on 13 (compat/rules-tv.txt, Tv.java)
            t=$(python3 /compat/rewrite.py /compat/rules-tv.txt s_$d | cut -d" " -f2); tvrules=$((${tvrules:-0} + t))
            [ $h != 0 ] || [ $s != 0 ] || [ $t != 0 ] || continue
            $B/$SMALI a s_$d -o $d --api 28
            zip -q work.apk $d
            n=$((n+1)); echo "$app: VIEW_INPUTS no longer pinned to LiveTV, USB entry opens Prism Files, MENU panel opens Prism, mask $h, source search screens in the Prism look, mask $s, $t classes with the 13 HDMI port rule ($d)"
            continue
        fi
        e=0
        if [ $app = ProjectorSettings ]; then
            # Eye protection warning: the lowest VAVA brightness level while it shows, and the Prism look
            # (org.chroma.compat.EyeLook) over the VAVA logic (compat/hook-eye-protection.py)
            e=$(python3 /compat/hook-eye-protection.py s_$d) || exit 1
            [ "$e" = 1 ] && { eyehook=1; echo "$app: eye protection warning at the lowest light, Prism look ($d)"; }
        fi
        if [ $app = ProjectorSettings ] && [ "$(python3 /compat/hook-hdmi-bridge.py s_$d)" = 1 ]; then
            # HDMI quick panel: PoweronService starts org.chroma.compat.HdmiBridge, which carries the
            # HDMI2.0, Aspect ratio and CEC rows of the panel to MtkTvConfig and the CEC service (compat/hook-hdmi-bridge.py).
            hdmihook=1; echo "$app: PoweronService starts the HDMI panel bridge ($d)"
            if ! grep -rqF "\"com.appo.launcher6.ui.activities.MainActivity\"" s_$d; then   # not assembled below
                $B/$SMALI a s_$d -o $d --api 28; zip -q work.apk $d; n=$((n+1)); continue
            fi
        fi
        if [ $app = ProjectorSettings ]; then
            # Its home stub opened the VAVA launcher by name. Send it to the Prism HomeForwarder, which opens
            # the home screen chosen in Interface (Prism or Projectivy). VavaMenu, which held it before, is gone.
            # A failed start (Prism disabled or broken) opens TV Settings instead of a crash loop (compat/hook-home-stub.py).
            f=$(grep -rlF "\"com.appo.launcher6.ui.activities.MainActivity\"" s_$d | grep "/HomeActivity.smali$" || true)
            if [ -z "$f" ]; then
                [ "$e" = 1 ] && { $B/$SMALI a s_$d -o $d --api 28; zip -q work.apk $d; n=$((n+1)); }
                continue
            fi
            [ "$(python3 /compat/hook-home-stub.py s_$d)" = 1 ] || { echo "ProjectorSettings: home stub not patched"; exit 1; }
            $B/$SMALI a s_$d -o $d --api 28
            zip -q work.apk $d
            n=$((n+1)); echo "$app: home stub now opens org.prism.projector/.HomeForwarder, TV Settings if that fails ($d)"
            continue
        fi
        c=$(python3 /compat/rewrite.py /compat/rules.txt s_$d | cut -d" " -f2)
        if [ $app = GFSettings ] && [ "$(python3 /compat/hook-gfsettings.py s_$d)" = 1 ]; then
            # Personalization page: the Interface item, for the home screen choice (compat/hook-gfsettings.py)
            c=$((c+1)); hooked=1; echo "$app: Interface item added to the Personalization page ($d)"
        fi
        if [ $app = GFBootWizard ]; then
            # confirmation window: a stray Back just after it opens no longer closes it (1); the Alexa sign-in
            # opens in its own task, so turning the wizard off no longer closes it (2) (compat/hook-bootwizard.py)
            h=$(python3 /compat/hook-bootwizard.py s_$d) || exit 1
            [ $((h & 1)) = 0 ] || { c=$((c+1)); echo "$app: confirmation window keeps Back for its first 2 s ($d)"; }
            [ $((h & 2)) = 0 ] || { c=$((c+1)); echo "$app: Alexa sign-in opens in its own task ($d)"; }
            wizhook=$((${wizhook:-0} | h))
        fi
        if [ $app = AutoPair ]; then
            # its pairing screens open the Prism RemotePairActivity (1); Retry in Prism starts the AutoPair scan (2)
            # (compat/hook-autopair.py, AutoPairHook.java)
            h=$(python3 /compat/hook-autopair.py s_$d) || exit 1
            [ $((h & 1)) = 0 ] || { c=$((c+1)); echo "$app: pairing screens handed to Prism ($d)"; }
            [ $((h & 2)) = 0 ] || { c=$((c+1)); echo "$app: rescan receiver for the Prism Retry ($d)"; }
            # its scan waits while a discovery runs and no longer retries a running scan (4) (UI walk B1/S20)
            [ $((h & 4)) = 0 ] || { c=$((c+1)); echo "$app: scan paced around discoveries ($d)"; }
            aphook=$((${aphook:-0} | h))
        fi
        if [ $app = AVS ]; then
            # accessibility wipe (1) and silent self-update (2) switched off; on demand (4 8 16 32) (compat/hook-avs.py)
            h=$(python3 /compat/hook-avs.py s_$d) || exit 1
            [ $((h & 1)) = 0 ] || { c=$((c+1)); echo "$app: accessibility services no longer wiped ($d)"; }
            [ $((h & 2)) = 0 ] || { c=$((c+1)); echo "$app: silent self-update switched off ($d)"; }
            [ $((h & 28)) = 0 ] || { c=$((c+1)); echo "$app: card page release hooks, mask $((h & 28)) ($d)"; }
            [ $((h & 32)) = 0 ] || { c=$((c+1)); echo "$app: no permanent log search ($d)"; }
            avshook=$((${avshook:-0} | h))
        fi
        f=$(grep -rlE "$IDPAT" s_$d || true)
        if [ -n "$f" ]; then
            echo "$f" | xargs sed -i "${SEDIDS[@]}"
            files="$files $f"
        fi
        [ -z "$files" ] && [ "$c" = 0 ] && continue
        $B/$SMALI a s_$d -o $d --api 28
        zip -q work.apk $d
        n=$((n+1)); echo "$app: $d: $c classes now use chroma-compat, $(echo $files | wc -w) resource id fixes"
    done
    [ $n -gt 0 ] || { echo "$app: call not found"; exit 1; }
    [ $app != GFSettings ] || [ "$hooked" = 1 ] || { echo "GFSettings: Personalization page not found"; exit 1; }
    [ $app != AutoPair ] || [ "$aphook" = 7 ] || { echo "AutoPair: pairing screens, onCreate or scan start not found for the Prism hooks ($aphook)"; exit 1; }
    [ $app != GFBootWizard ] || [ "$wizhook" = 3 ] || { echo "GFBootWizard: confirmation window or Alexa sign-in not found ($wizhook)"; exit 1; }
    [ $app != AVS ] || [ "$avshook" = 63 ] || { echo "AVS: accessibility wipe, update check, card page release or log level hooks not found ($avshook)"; exit 1; }
    [ $app != LiveTV ] || [ "$ltvhook" = 127 ] || { echo "LiveTV: input name after a start, automatic time, source key, TV menu source entry, USB entry, MENU panel screens or MENU opens the Prism HDMI menu not found ($ltvhook)"; exit 1; }
    [ $app != LiveTV ] || [ "$srchook" = 3 ] || { echo "LiveTV: source search screens not found ($srchook)"; exit 1; }
    [ $app != LiveTV ] || [ "${tvrules:-0}" -gt 0 ] || { echo "LiveTV: no getHdmiDeviceInfo call found (rules-tv.txt)"; exit 1; }
    if [ $app = LiveTV ]; then
        k=$(ls classes*.dex | wc -l); cp /tmp/compat/compat.dex classes$((k+1)).dex
        zip -q work.apk classes$((k+1)).dex
        echo "$app: chroma-compat added as classes$((k+1)).dex (SourceLook)"
    fi
    case "$COMPAT_APPS" in *" $app "*)
        k=$(ls classes*.dex | wc -l); cp /tmp/compat/compat.dex classes$((k+1)).dex
        zip -q work.apk classes$((k+1)).dex
        echo "$app: chroma-compat added as classes$((k+1)).dex" ;;
    esac
    if [ $app = ProjectorSettings ]; then
        # the HDMI panel bridge (above) is in chroma-compat
        [ "$hdmihook" = 1 ] || { echo "ProjectorSettings: PoweronService.onCreate not found for the HDMI bridge"; exit 1; }
        [ "$eyehook" = 1 ] || { echo "ProjectorSettings: eye protection warning not found"; exit 1; }
        k=$(ls classes*.dex | wc -l); cp /tmp/compat/compat.dex classes$((k+1)).dex
        zip -q work.apk classes$((k+1)).dex
        echo "$app: chroma-compat added as classes$((k+1)).dex (HdmiBridge)"
        # The VAVA factory screen (.MainActivity: laser currents, fans, HDCP key, adb) and the activities
        # ShutDownActivity, TempWarningActivity and IrDetectBroadcastActivity were open to every app: they now need
        # the platform-signature permission HARDWARE_TEST (compat/hook-factory-lock.py). Their only callers are
        # SmcService (system uid, platform key), system_server and ProjectorSettings itself.
        unzip -oq $orig AndroidManifest.xml
        [ "$(python3 /compat/hook-factory-lock.py AndroidManifest.xml)" = 4 ] || { echo "ProjectorSettings: activities not locked"; exit 1; }
        zip -q work.apk AndroidManifest.xml
        echo "$app: factory screen and ShutDown/TempWarning/IrDetect activities locked to platform-signed callers"
    fi
    cp work.apk $apk
done
echo PATCH DONE'
