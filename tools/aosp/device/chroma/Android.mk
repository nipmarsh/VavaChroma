LOCAL_PATH := $(call my-dir)

# chroma_slim: leaves out GSI modules the projector never uses (each one checked first; evidence in
# .superpowers/sdd/release-rewrites/slim-image-report.md). The inherited GSI product files add them to
# PRODUCT_PACKAGES and Android 13 has no way to take a package back out, so this module "overrides"
# them: the build then installs none of them. It installs only this short list, as a record on the device.
include $(CLEAR_VARS)
LOCAL_MODULE := chroma_slim
LOCAL_MODULE_CLASS := ETC
LOCAL_MODULE_STEM := chroma-slim.txt
LOCAL_SRC_FILES := prebuilt/chroma-slim.txt
LOCAL_LICENSE_KINDS := SPDX-license-identifier-Apache-2.0
LOCAL_LICENSE_CONDITIONS := notice
LOCAL_OVERRIDES_MODULES := \
    ManagedProvisioning \
    PrintSpooler \
    SecureElement \
    CompanionDeviceManager \
    DynamicSystemInstallationService \
    com.android.apex.cts.shim.v1_prebuilt \
    cameraserver \
    com.android.neuralnetworks \
    TvProvision \
    privapp_whitelist_com.android.tv.provision
# com.android.apex.cts.shim.v1_with_prebuilts.flattened: 13 only. Android 14 dropped flattened APEXes, so 16 has no
#   such module (not in tools/aosp/module-names-16.txt); CHROMA_ANDROID comes from build.sh's docker environment.
ifneq ($(CHROMA_ANDROID),16)
LOCAL_OVERRIDES_MODULES += com.android.apex.cts.shim.v1_with_prebuilts.flattened
# chroma: 13 only. 16 has no NetworkStackNext, so NetworkStack is its only network stack (no DHCP without it).
LOCAL_OVERRIDES_MODULES += NetworkStack
endif
# NetworkStack (13 only): the device runs NetworkStackNext (priv-app/NetworkStackNext, process network_stack;
#   TetheringNext needs it); the older NetworkStack.apk next to it is never used.
# ManagedProvisioning: work-profile / device-owner setup; no app on the projector starts it.
# PrintSpooler: printing; the device has no android.software.print feature, so the print service never starts.
# SecureElement: no secure element (NFC/eSE/SIM) in the projector.
# CompanionDeviceManager: the pairing screen of the companion-device API; no installed app calls it.
# DynamicSystemInstallationService: the "install a GSI next to Android" (DSU) app; not on this device.
# com.android.apex.cts.shim: an empty APEX used only by Google's compatibility tests.
# cameraserver: the projector has no camera (dumpsys media.camera: 0 devices, no /dev/video*).
#   Apps that ask still get an empty camera list.
# com.android.neuralnetworks: the NNAPI module (libneuralnetworks.so). No ELF in the system image, no VAVA app,
#   none of our apps and the Aptoide APK link it or call ANeuralNetworks*. With it gone, VAVA's GPU NNAPI
#   driver service has no client: prebuilt/chroma-nnapi-off.rc stops it (vendor untouched).
# TvProvision (+ its privapp permissions file): AOSP's TV setup stub, a HOME activity of priority 3 that writes
#   device_provisioned / user_setup_complete / tv_user_setup_complete and disables itself. Prism's SetupActivity is
#   also a priority-3 HOME (a tie: Android showed "Use com.android.tv.provision as Home"); Prism's setup Complete
#   writes the same three settings, and BootHomeActivity (priority 2, always enabled) is Home before and after setup.
include $(BUILD_PREBUILT)
