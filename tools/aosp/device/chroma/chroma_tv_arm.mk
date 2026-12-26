# VAVA Chroma (MStar m7642, Android 9 vendor): Android TV 13 GSI plus the fixes the projector needs.
$(call inherit-product, device/google/atv/products/gsi_tv_arm.mk)

PRODUCT_NAME := chroma_tv_arm
PRODUCT_MODEL := VAVA Chroma

# Which Android this image is: build.sh passes CHROMA_ANDROID (13 or 16) into the container. The image says it in
# ro.chroma.android (the pack tools refuse a 16 system with a 13 boot, and the reverse).
ifeq ($(CHROMA_ANDROID),16)
# The vendor stays Android 9 (API 28), so the 16 system must not ask for more than 28.
PRODUCT_SHIPPING_API_LEVEL := 28
PRODUCT_SYSTEM_PROPERTIES += ro.chroma.android=16
# No "This app was built for an older version of Android" message (apps under target SDK 28: Aptoide TV, VAVA's
# mirroring apps). Android's own switch, read each time an app opens.
PRODUCT_SYSTEM_PROPERTIES += debug.wm.disable_deprecated_target_sdk_dialog=true
CHROMA_BOOTANIM := bootanimation-prism-16.zip
CHROMA_AUDIO_POLICY := audio_policy_configuration-16.xml
# S1 (the first 16 image): the GSI, the SMC fan/thermal block, the boot animation and the OTA helper only. Prism and
# the VAVA apps are behind CHROMA_S1_MINIMAL (default 1 on 16 until the apps are ported, plan task 11).
CHROMA_S1_MINIMAL ?= 1
# VAVA's GPU driver is /vendor/lib/egl/libGLES_mali.so. 13 fell back to any libGLES_*.so; 16 does not once
# ro.board.platform (m7642) is set, and surfaceflinger aborts in a loop (starts 14-16). So name it.
PRODUCT_SYSTEM_PROPERTIES += ro.hardware.egl=mali
# chroma: no ART boot image, so system_server starts slowly; give the Watchdog and the app start timeouts 4x.
PRODUCT_SYSTEM_PROPERTIES += ro.hw_timeout_multiplier=4
# odsign as on our 13: no boot-time compile holding init (power lost at 58 s otherwise; see the rc).
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-odsign.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-a16-odsign.rc
# chroma: aconfig flag files in a tmpfs, there is no metadata partition (see the rc). Without it 16 does not start (K8).
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-aconfig.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-a16-aconfig.rc
# Real-time time for the CPU groups (K13: Bluetooth, audio; see the rc).
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-rtgroups.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-a16-rtgroups.rc
# Test builds only (never in a release: check-release.py's image check refuses these files).
ifneq ($(TARGET_BUILD_VARIANT),user)
# Bring-up only: Android's error lines go to the kernel log, saved by the USB boot logger (see the rc).
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-logkmsg.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-a16-logkmsg.rc
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-logkmsg.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma-a16-logkmsg.sh
# Bring-up only: network ADB over the cable at 192.168.1.250 while Android still restarts in a loop (see the rc).
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-eth.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-a16-eth.rc
PRODUCT_COPY_FILES += device/chroma/prebuilt/chroma-a16-eth.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma-a16-eth.sh
endif
else
PRODUCT_SYSTEM_PROPERTIES += ro.chroma.android=13
CHROMA_BOOTANIM := bootanimation-prism-13.zip
CHROMA_AUDIO_POLICY := audio_policy_configuration.xml
# 13 always ships the apps (the released 1.0 product is unchanged).
CHROMA_S1_MINIMAL := 0
endif

# Smaller system image (v3 was 1.4 GB; the USB installer only ever worked with ~1 GB images).
# The projector mounts only the unpacked ("flattened") APEX folders (/system_ext/apex/<name>). The GSI
# (gsi_release.mk: PRODUCT_INSTALL_EXTRA_FLATTENED_APEXES) also installs a packed .apex/.capex copy of
# each one (176 MB) that is never read; our build/soong patch (packedCopyNotInstalled) leaves those out.
# TARGET_FLATTEN_APEX does nothing here (gsi_release.mk sets it back to false), so it is not set.
# Its vendor is VNDK 28: the 29-32 copies are unused.
PRODUCT_EXTRA_VNDK_VERSIONS := 28

# GSI modules the projector never uses: device/chroma/Android.mk overrides them (list and reasons there).
PRODUCT_PACKAGES += chroma_slim

# Not a "low RAM" (Android Go) device: 2.5 GB. VAVA's Android 9 vendor/build.prop sets ro.config.low_ram=true;
# on Android 13 that turns on Go behaviour (fewer cached apps, lmkd kills one app at a time, no
# per-app memory cgroups, some features off). /product/etc/build.prop is read after /vendor's, so this wins.
PRODUCT_PRODUCT_PROPERTIES += ro.config.low_ram=false

# Release: a computer must be accepted on the projector's screen before it can debug. VAVA's vendor/build.prop sets
# ro.adb.secure=0 and is read after /system's, so the 1 that a user build puts there is lost; /product's is read last.
ifeq ($(TARGET_BUILD_VARIANT),user)
PRODUCT_PRODUCT_PROPERTIES += ro.adb.secure=1
endif

# fan/thermal control: app, its libraries and the shim for the HIDL symbol Android 13 removed
PRODUCT_PACKAGES += \
    SmcService \
    chroma_v28_libstagefright_omx \
    chroma_v28_libstagefright_foundation \
    chroma_v28_libmedia_omx \
    chroma_v28_android_hardware_media_omx_1_0 \
    chroma_v28_libstagefright_bufferqueue_helper \
    chroma_v28_libstagefright_omx_utils \
    chroma_v28_libstagefright_xmlparser \
    libchroma_hidlp9 \
    libfanmanager_hidl \
    libfanmanager_jni \
    libkeytouchmanager_hidl \
    libkeytouchmanager_jni \
    libledmanager_hidl \
    libledmanager_jni \
    liblightmanager_hidl \
    liblightmanager_jni \
    libmotormanager_hidl \
    libmotormanager_jni \
    libprojectormanager_hidl \
    libprojectormanager_jni \
    libserialmanager_jni \
    libsmcmanager_jni \
    vendor.smc.hardware.fan@1.0 \
    vendor.smc.hardware.keytouch@1.0 \
    vendor.smc.hardware.led@1.0 \
    vendor.smc.hardware.light@1.0 \
    vendor.smc.hardware.motor@1.0 \
    vendor.smc.hardware.projector@1.0 \

# Our own release keys (vendor/chroma/security, never published): every app the build signs, the
# platform key included, uses them instead of the public AOSP test keys.
PRODUCT_DEFAULT_DEV_CERTIFICATE := vendor/chroma/security/releasekey

# VAVA / MediaTek apps, as on the projector's Android 9 (factory tools, demos and the usage-data
# collector left out). WFDSinkTest (com.mediatek.androidbox, MediaTek's Miracast test app) left out too: it
# crashed at start on Android 13 (WifiP2pManager.setWfdSupport is gone) and nothing opens it.
# Also left out: LiveTVSetupWizard (MediaTek's antenna/tuner channel-scan wizard; the projector has no tuner,
# LiveTV does not use it: tested with it disabled, LiveTV cold-started on HDMI1 and its menu opened) and
# RCVoiceDemo (com.airoha.ble.hid, Airoha's Bluetooth GATT sample app; hidden from the launcher, nothing starts it).
# VAVA's Video (XMVideoPlayer), Music (XMMusicPlayer), Gallery (XMGallery) and MStar's LocalMM (MLocalMM2) left out:
# Prism's own players replace them (patched APKs kept in prebuilt/vava9 for rollback; the removed MMediaPlayer
# compat step that made them run on Android 13 is saved in build/removed/task-23).
# VAVA's file manager XMExplorer (com.xming.xmexplorer) left out too: Prism Files replaces it, and LiveTV's input
# panel USB entry opens Prism Files (compat/hook-livetv.py). APK kept in prebuilt/vava9 for rollback.
# VAVA's setup wizard GFBootWizard (com.smc.gf.bootwizard) left out too: Prism's SetupActivity (first setup)
# replaces it. APK kept in prebuilt/vava9 for rollback; chroma-probe.sh still keeps it disabled if present.
# AIPQDisplay (com.mediatek.AIPQDisplay) left out too: MediaTek's AI picture-quality demo screen (split-screen
# "demo line", scene labels). Picture quality itself is the vendor AIPQService, which chroma-probe.rc starts
# without it; the app's boot receiver only reset its own demo flag (vendor.mtk.aipq.demoapk.connect=0), which
# nothing else sets. No VAVA app, LiveTV, GFSettings or Prism opens it. APK kept in prebuilt/vava9 for rollback.
# A2dpSinkPlayer (com.mtk.bluetooth) left out too: MediaTek's car-kit Bluetooth demo (dial pad, phonebook, call
# history, hands-free calls), not VAVA's speaker mode: that is BluetoothAdapter.setTvMode (Prism Bluetooth mode).
# Only VAVA's (removed) launcher named it, in its hidden list; nothing starts it. It also held contacts/call-log/
# phone permissions through the system uid. APK kept in prebuilt/vava9 for rollback.
# VendorDisclaimer (com.mstar.android.tv.disclaimercustomization) left out too: MStar's sample "disclaimer" step
# (MediaTek marketing text, Accept/Decline) for the setup wizard. Only LiveTVSetupWizard (left out above) sent its
# DISCLAIMER_CUSTOMIZATION action; it writes nothing. APK kept in prebuilt/vava9 for rollback.
# moffice (WPS Office TV, cn.wps.moffice_i18n_TV) left out too (user decision 2026-12-16). eShare stays: it gives
# AirPlay (no Miracast: only WFDSinkTest had it). Its document viewer starts WPS only by explicit component inside try/catch (Exception) and
# then falls back to a plain ACTION_VIEW, also in try/catch (a toast if nothing opens), so a missing WPS cannot
# crash it. Prism Files opens documents through whatever app handles VIEW. APK kept in prebuilt/vava9 for rollback.
# VavaMenu (our own VAVA-style quick menu) left out too (user decision): what still needed it
# moved into Prism: the Home forwarding (Prism .HomeForwarder; VAVA's ProjectorSettings home stub points there,
# patch-vava-apks.sh), the Interface choice writes and the Projectivy / Aptoide TV downloads
# (PersonalizationInterfaceActivity, HomeDownloads), the recent apps screen on a Home double press (Prism
# .RecentsActivity, frameworks-base.diff), and its boot jobs (screen sharing name, AirPlay mode, VAVA apps' popup
# permission: chroma-probe.sh). Its input/help tiles for other launchers are dropped (Prism Home and ProjectivyInputs
# have the inputs). Sources kept in apps/VavaMenu for rollback.
ifneq ($(CHROMA_S1_MINIMAL),1)
PRODUCT_PACKAGES += \
    MtkTvInput LiveTV Arbitratorservice ProjectorSettings PowerMenu \
    GFSettings AVS HotKeyDispatcher AutoPair \
    EAirPlay EShareServer EDLNA MtkNetworkMonitorService \
    AppStore \
    ProjectivyInputs

# Our settings app (Prism, org.prism.projector), also the home screen.
PRODUCT_PACKAGES += Prism

# Speech to text on the projector itself, for the TV keyboard and every app (Android 16 only: the mic key and keyboard
# changes are in patches-16).
ifeq ($(CHROMA_ANDROID),16)
PRODUCT_PACKAGES += PrismSpeech
# Sound for Bluetooth headphones and speakers (V43)
PRODUCT_PACKAGES += chroma_btaudio audio.bluetooth.default
endif
endif # CHROMA_S1_MINIMAL

# Sepolicy: lets platform_app (Prism) look up VAVA's SmcService (device/chroma/sepolicy/private). system_ext: it is
# device-specific system-side policy that goes with our system image, not with the product partition.
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += device/chroma/sepolicy/private

# Libraries the vendor declares (vendor/etc/permissions). Android 13 drops a library whose file is missing,
# then refuses every app that needs it. The com.mediatek.* classes are bundled in each app, so those 4 jars
# are empty placeholders, as the files never existed on Android 9 either.
PRODUCT_COPY_FILES += \
    device/chroma/prebuilt/framework/com.mstar.android.jar:$(TARGET_COPY_OUT_PRODUCT)/framework/com.mstar.android.jar \
    device/chroma/prebuilt/framework/com.mediatek.PhotoRender.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.PhotoRender.jar \
    device/chroma/prebuilt/framework/com.mediatek.common.PhotoPlayer.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.common.PhotoPlayer.jar \
    device/chroma/prebuilt/framework/com.mediatek.dm.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.dm.jar \
    device/chroma/prebuilt/framework/com.mediatek.network.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.network.jar \
    device/chroma/prebuilt/framework/com.mediatek.twoworlds.tv.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.twoworlds.tv.jar \
    device/chroma/prebuilt/framework/com.mediatek.tvinputservice.jar:$(TARGET_COPY_OUT_SYSTEM)/framework/com.mediatek.tvinputservice.jar

# Aptoide TV is not in the image: Prism's Interface screen offers it as an optional download from
# Aptoide's own servers (checked against Aptoide's signing certificate), like Projectivy.

# VAVA's three bundled screensaver pictures (GFSettings assets/screen_saver, 17.6 MB): chroma-probe.sh seeds them once
# into /sdcard/ScreenSaver (the folder Prism's screensaver picker lists), as GFSettings did at boot.
# Source: prebuilt/vava9/screensaver (unzip -j GFSettings.apk 'assets/screen_saver/*'); target /product/media/screensaver.
# bootanimation-prism-<Android version>.zip (its subtitle names the version): our own Prism animation (a rounded glass prism fills with colour, a soft glow
# blooms, "PRISM" appears; then the colours turn slowly so the long first start does not look frozen);
# made by: swift tools/make-prism-bootanim.swift <Android version>
PRODUCT_COPY_FILES += \
    device/chroma/prebuilt/app/com.smc.android.jar:$(TARGET_COPY_OUT_PRODUCT)/framework/com.smc.android.jar \
    device/chroma/prebuilt/chroma-probe.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-probe.rc \
    device/chroma/prebuilt/chroma-wifi.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-wifi.rc \
    device/chroma/prebuilt/chroma-nnapi-off.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-nnapi-off.rc \
    device/chroma/prebuilt/chroma-default-permissions.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/default-permissions/chroma-default-permissions.xml \
    device/chroma/prebuilt/chroma-probe.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma-probe.sh \
    device/chroma/prebuilt/chroma-smc.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma-smc.sh \
    device/chroma/prebuilt/blehid_audio_policy_configuration.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/blehid_audio_policy_configuration.xml \
    device/chroma/prebuilt/$(CHROMA_AUDIO_POLICY):$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/audio_policy_configuration.xml \
    device/chroma/prebuilt/audio_policy_volumes.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/audio_policy_volumes.xml \
    device/chroma/prebuilt/vava-Generic.kl:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/Generic.kl \
    device/chroma/prebuilt/$(CHROMA_BOOTANIM):$(TARGET_COPY_OUT_SYSTEM)/media/bootanimation.zip \
    device/chroma/prebuilt/vava9/ecloud/eeshare_settings.xml:$(TARGET_COPY_OUT_SYSTEM)/ecloud/eeshare_settings.xml \
    device/chroma/prebuilt/vava9/ecloud/ecloud.user.sn:$(TARGET_COPY_OUT_SYSTEM)/ecloud/ecloud.user.sn \
    device/chroma/prebuilt/vava9/ui/android_TV_select.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_select.ogg \
    device/chroma/prebuilt/vava9/ui/android_TV_scroll_up.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_scroll_up.ogg \
    device/chroma/prebuilt/vava9/ui/android_TV_scroll_down.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_scroll_down.ogg \
    device/chroma/prebuilt/vava9/ui/android_TV_scroll_left.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_scroll_left.ogg \
    device/chroma/prebuilt/vava9/ui/android_TV_scroll_right.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_scroll_right.ogg \
    device/chroma/prebuilt/vava9/ui/android_TV_error.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ui/android_TV_error.ogg \
    device/chroma/prebuilt/vava9/screensaver/screen_img_beach_n.png:$(TARGET_COPY_OUT_PRODUCT)/media/screensaver/screen_img_beach_n.png \
    device/chroma/prebuilt/vava9/screensaver/screen_img_island_n.png:$(TARGET_COPY_OUT_PRODUCT)/media/screensaver/screen_img_island_n.png \
    device/chroma/prebuilt/vava9/screensaver/screen_img_rock_n.png:$(TARGET_COPY_OUT_PRODUCT)/media/screensaver/screen_img_rock_n.png

# missing priv-app permission entries only log, they never stop the boot
PRODUCT_SYSTEM_PROPERTIES += ro.control_privapp_permissions=log

# OTA updates from GitHub releases (docs/superpowers/plans/2026-12-17-ota-github.md): the root helper (static, built by
# tools/ota/build-chroma-ota.sh; an Android.bp prebuilt binary module, since an ELF can't be a copied file), its init services (started by Prism through sys.chroma.ota), the public key and the
# MBOOT rollback script (a copy of tools/ota/ota-rollback.bin; check-release.py checks they are the same).
# ota-pub.bin is still the THROWAWAY TEST KEY of the fixtures: check-release.py (ota_key) refuses a release with it.
# 16 gets the 16 build of the helper (erase16.*; the 13 one writes erase.req, which the 16 starter ignores and a later
# 13 starter would act on): the chroma.a16 Soong variable picks prebuilt/chroma-ota-a16 in Android.bp's chroma-ota.
ifeq ($(CHROMA_ANDROID),16)
$(call soong_config_set,chroma,a16,true)
endif
PRODUCT_PACKAGES += chroma-ota
PRODUCT_COPY_FILES += \
    device/chroma/prebuilt/chroma-ota.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/chroma-ota.rc \
    device/chroma/prebuilt/ota-pub.bin:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/ota-pub.bin \
    device/chroma/prebuilt/ota-rollback.bin:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/ota-rollback.bin

# Restore Factory Settings: the empty userdata the boot image's starter writes back (erase.c), made from the USB
# install's usb-wipe/userdata.img by tools/make-erase-template.py (4.4 MB, 2026-12-18).
PRODUCT_COPY_FILES += \
    device/chroma/prebuilt/userdata-empty.tpl:$(TARGET_COPY_OUT_SYSTEM)/etc/chroma/userdata-empty.tpl

# Release version and OTA serial (one line "VERSION SERIAL"; the updater accepts only a higher serial).
# Android 16 has its own file, ota-version-16.txt: ota-version.txt stays what the public Android 13 release says.
CHROMA_OTA_VERSION_FILE := device/chroma/ota-version$(if $(filter 16,$(CHROMA_ANDROID)),-16).txt
CHROMA_OTA_VERSION_LINE := $(file <$(CHROMA_OTA_VERSION_FILE))
CHROMA_VERSION := $(word 1,$(CHROMA_OTA_VERSION_LINE))
CHROMA_OTA_SERIAL := $(word 2,$(CHROMA_OTA_VERSION_LINE))
ifeq ($(CHROMA_OTA_SERIAL),)
$(error $(CHROMA_OTA_VERSION_FILE) must hold "VERSION SERIAL", got "$(CHROMA_OTA_VERSION_LINE)")
endif
PRODUCT_SYSTEM_PROPERTIES += ro.chroma.version=$(CHROMA_VERSION)
PRODUCT_SYSTEM_PROPERTIES += ro.chroma.ota.serial=$(CHROMA_OTA_SERIAL)

# This image's PowerManagerService has the chroma timeout guard (frameworks-base.diff, chromaBedTimeLocked:
# a timeout only starts the screensaver or keeps the screen on, never doze/sleep). chroma-smc.sh and Prism let the
# screen time out (stay_on_while_plugged_in=0, Timed Screensaver) only when this is 1. Ship it with that hunk only.
PRODUCT_SYSTEM_PROPERTIES += ro.chroma.timeout_guard=1

# Java precompile at build time. 13: none, dex2oat for a 32-bit target needs MAP_32BIT memory, which Rosetta does not give
# (WITH_DEXPREOPT false in its build/make patch). 16: its ART finds low memory by itself on every 64-bit host, so the
# boot image and system_server are precompiled (2026-12-25). Without a boot image every app on the projector ran
# uncompiled ("verify"): Android compiles no app without one. The apps people see most are compiled whole.
# VAVA's own APKs stay as they are: Android compiles them later, when the projector is idle.
DONT_DEXPREOPT_PREBUILTS := true
ifeq ($(CHROMA_ANDROID),16)
PRODUCT_DEXPREOPT_SPEED_APPS += Prism TvSystemUI TvSettings LeanbackIME
# The GSI profile (gsi_release.mk) compiles for the userfaultfd memory cleaner. Kernel 4.9 has none, so ART runs the
# older one and refused the whole boot image ("read barrier state mismatch", 2.0.11: it was made again at every start).
PRODUCT_ENABLE_UFFD_GC := false
endif

PRODUCT_ARTIFACT_PATH_REQUIREMENT_ALLOWED_LIST += system/%

# VAVA's video libraries write about 350 lines a second while a film plays: only their warnings and errors
PRODUCT_SYSTEM_PROPERTIES += log.tag.Utopia=W log.tag.MI3=W log.tag.DETILE_YUV=W
# No camera and no cameraserver in the image (Android.mk). Without this Android looks for it again and again, 3 times a
# second for as long as the projector is on.
PRODUCT_SYSTEM_PROPERTIES += config.disable_cameraservice=true
# Android 13 starts only the Bluetooth services switched on here; with none, only GATT ran
# and the VAVA remote (HID host) could not connect.
PRODUCT_SYSTEM_PROPERTIES += \
    bluetooth.profile.hid.host.enabled=true \
    bluetooth.profile.a2dp.source.enabled=true \
    bluetooth.profile.avrcp.target.enabled=true \
    bluetooth.profile.avrcp.controller.enabled=true \
    bluetooth.profile.bas.client.enabled=true \
    bluetooth.profile.gatt.enabled=true

# Android 16 refuses PRODUCT_SYSTEM_PROPERTIES from a device makefile under ATV's 'system' artifact path requirement
# unless each name is allowed. Our properties must stay in /system/build.prop (the pack tools read ro.chroma.android
# there), so allow exactly the names this file sets. Keep this block last.
ifeq ($(CHROMA_ANDROID),16)
PRODUCT_ARTIFACT_PATH_REQUIREMENT_SYSPROP_ALLOWED_LIST += \
    $(sort $(foreach p,$(PRODUCT_SYSTEM_PROPERTIES) $(PRODUCT_SYSTEM_DEFAULT_PROPERTIES),$(firstword $(subst =, ,$(p)))))
endif
