# What VAVA added to Android 9, and where each one stands on Android 13

This list comes from VAVA's Android 9 system: its framework code (services.jar and framework.jar), its system apps, and the vendor libraries and services.

Status key:

- **OK**: works on Android 13.
- **v4**: fixed in the next build.
- **TODO**: still to do.
- **DROP**: left out on purpose.
- **A9 too**: was already broken on Android 9.

## Changes in the Android framework (PhoneWindowManager and others)

| Feature on Android 9 | How VAVA did it | Android 13 |
|---|---|---|
| Remote **settings key** (F1, mapped to SLASH) opens VAVA Settings everywhere, including over HDMI; pressing it again closes them | PhoneWindowManager opens `com.smc.gf.setting/.SettingFragment`, or sends `FINISH_GFSETTINGS_BROADCAST` when it is already on top | **v4**: same handling added to PhoneWindowManager. A real keyboard still types `/` |
| Remote **source key** (F2, mapped to TV_DATA_SERVICE) opens the input list | PhoneWindowManager starts `com.android.tv.action.VIEW_INPUTS` and broadcasts `com.zeasn.avscore.action.KEY_SOURCE` | **v4**: VIEW_INPUTS. The zeasn broadcast is not sent (see AVS below) |
| Power key **powers the projector off** (VAVA never used Android sleep) | PhoneWindowManager `interceptPowerKeyUp` starts `com.smc.android.projectorsettings/.ShutDownService`: laser off, GPIOs, then `PowerManager.shutdown` | **v4**: same, plus a plain shutdown if the service has not acted after 20 s. A13 used to sleep, leaving the fans at 100% and the projector stuck |
| Any app asking to "sleep" powers the projector off | PowerManagerService `goToSleep` starts `.RebootService`, then sets `sys.powerctl=shutdown,` | **v4**: same |
| VAVA power services can reach the hardware | The MediaTek factory HAL answers only when `/factory/bin/factory_svc` exists. A9 mounted the factory partition (two empty marker files) at `/factory` | **v4**: `/factory` folder added to the root. The partition is remounted read-only right after mounting |
| Screen on/off is announced to SmcService | `com.smc.common.service.DISPLAY_ON_OFF` broadcast | **TODO** |
| Key broadcasts for the voice assistant app (AVS) | `com.zeasn.avscore.action.KEY_BACK/HOME/SETTING/SOURCE/VOICE` | **TODO**: only needed if AVS (Alexa) is kept |
| Boot video plays while asleep, and power wakes it | Notifier and PhoneWindowManager start or kill `com.mediatek.bootvideo` (`vendor.mtk.enablebootvideo`) | **TODO**: check standby and wake |
| Bluetooth waits for the boot video to finish | BluetoothManagerService checks `sys.mtk.bootvideo.btrcon` | **TODO** (Bluetooth crash: **v4**) |
| SmcService starts with system_server | SystemServer starts `com.smc.common/.service.SmcService` | **OK**: `chroma_smc` in chroma-probe.rc. Early-start crash: **v4** |
| eShare (screen mirroring) shows and hides the keyboard | InputMethodManagerService sends `eshare_show_keyboard` / `eshare_hide_keyboard` | **TODO**: only if EShare is kept |
| eShare packages keep their own CPU ABI | PackageManagerService skips the ABI adjustment for `com.ecloud.eshare.server` and `com.eshare.paint` | **TODO**: only if EShare is kept |
| About screen shows the size of each app | VAVA Settings calls the hidden `StorageStats.getCodeBytes()` | **v4** |

## VAVA and MediaTek system apps

| Android 9 app | Role | Android 13 |
|---|---|---|
| SmcService (com.smc.common) | Hub for projector hardware: HDMI events, keystone, fans | **OK**; crash **v4** |
| GFSettings (com.smc.gf.setting) | VAVA settings menu | **OK**; About **v4** |
| ProjectorSettings | Power, keystone, picture | **OK** |
| PowerMenu | Power menu | present; key handling **TODO** |
| GFBootWizard | First-start wizard | disabled after setup: its time-zone page crashes on A13 |
| MtkTvInput, LiveTV, TvProvider | HDMI inputs | **OK**; HDMI2 state **v4** |
| AIPQDisplay + vendor AIPQService | Picture quality: eye protection, MEMC | service **v4** (started from chroma-probe.rc) |
| AVS | Alexa voice | **TODO**: decide whether to keep it |
| EShareServer, EAirPlay, EDLNA | Screen mirroring | **TODO**: test |
| AppStore | VAVA store | **OK** (kept) |
| Launcher (VAVA) | Home screen | **DROP**: replaced by Projectivy and VavaMenu |
| MtkNetworkMonitorService | Network | crashes: `LinkProperties.getServerAddress()` missing: **TODO** |
| Arbitratorservice, AutoPair, A2dpSinkPlayer | Remote pairing, Bluetooth audio in | **TODO**: test remote pairing |
| XMExplorer, XMGallery, XMMusicPlayer, XMVideoPlayer | Media apps | **TODO**: check they are installed |
| MtkPinyinIME, MBrowser3, moffice | Chinese keyboard, browser, office | **DROP** (store apps replace them) |
| XMUserDataCollection, LogHelper, RCOtaDemo, RCVoiceDemo, DualModeDemo, WFDSinkTest | Telemetry, logging, demos | **DROP** |
| SmcFactoryTest, FactoryTest, AppoEngineeringMenu | Factory and service menus | **DROP** for users. Keep a way to reach them for repairs? **TODO**: decide |
| BootAppSplashScreen | Boot splash | **DROP** (our boot animation) |
| TvSettingsPlus | Extra TV settings | **TODO**: check what it covered |

## Vendor services (vendor partition, unchanged)

| Service | Android 13 |
|---|---|
| AIPQService (picture quality) | the vendor entry fails to link (/system/lib in its path); **v4** starts it from chroma-probe.rc |
| aiaq_audio (audio quality) | same; **v4** |
| trapezoidServer (keystone) | **A9 too**: needs `libkeystoneCA.so`, which is on no partition of the A9 backup. Keystone works through other paths |
| bootvideo, dtv-svc, cpu-audio, mtk_rm, zram, fast_connect, virtualkeypad, intertaca | one-shot scripts, no failure seen |

## Other open items found during testing

| Item | Status |
|---|---|
| Key tone (setting on, no sound) | **TODO**: cause unknown |
| Mouse pointer for Aurora (accessibility service) | **v4**: re-enabled at each start |
| Early system_server crash in PackageManager (window container not ready) | **TODO** |
| `/data/chroma/bootok` never written on A13, so the boot fallback count grows | **TODO** before release |
| USB install of large system images hangs in MBOOT | **TODO** before release |

## Gaps found by comparing the Android 9 backup with v4 (13 December)

Found by comparing apps, init services, hardware services, kernel drivers, system libraries, framework calls and crash logs. "To test" means found by comparison only, not exercised on the projector.

| Gap | Evidence | Status |
|---|---|---|
| Fan monitor (MonitorService) left disabled | `chroma-smc.sh` reused the variable `M` for the mouse pointer service | **v5** |
| AutoPair crash loop (about 2 per second) | Bundled settings code hard-codes Android 9's internal resource `bool/enable_pbap_pce_profile` (0x011200e8) | **v5**: `Resources.getBoolean` falls back to false for that id |
| Other Android 9 internal resources hard-coded in GFSettings, GFBootWizard, AutoPair | Same bundled settings code: `config_dreams*`, `config_hideWhenDisabled_packageNames`, `config_criticalBatteryWarningLevel`, `config_storageManagerDaystoRetainDefault`, `ic_corp_badge*` (found by pattern matching, less certain) | **TODO**: to test (screensaver, storage, Bluetooth screens) |
| Bluetooth calls removed in 13 | `BluetoothAdapter.getTvMode/setTvMode` (VAVA's own), `setScanMode`, `setDiscoverableTimeout`; `BluetoothDevice.getAliasName/setAlias/isBluetoothDock/setPasskey/cancelPairingUserInput`; `BluetoothHeadset.setPriority`; `BluetoothPbap`; `BluetoothUuid` constants | **TODO**: GFSettings crashed once on `getTvMode`; pairing screens in GFSettings, GFBootWizard, AutoPair, A2dpSinkPlayer |
| Wi-Fi supplicant and hostapd services not registered | Declared in the vendor manifest, absent in `lshal`; one `numSetupClientInterfaceFailureDueToSupplicant` (projector was on Ethernet) | **TODO**: to test |
| HDMI-CEC reported as not available | `mIsCecAvailable: false` in `dumpsys hdmi_control` | **TODO**: test standby and wake |
| MediaTek media player engine | `libmediaplayer_mtk`, `libmmp_asf/avp/wrapper`, `libmmsubtitle`, `libmmcs`, `libmedia2_jni` were in A9's /system/lib; `vendor.mediatek.tv.cmpb` service not registered | **TODO**: test local playback (formats, subtitles, HDR) in MLocalMM2, MultiMediaPlayer, XM apps |
| Network shares | `libsamba_jni`, `libnbtscan` missing; `IStorageManager.mountSamba/unmountSamba` gone | **TODO**: only if Samba browsing is kept |
| Mirroring helpers | `/system/bin/esharert`, `preeshare.sh` missing; `IWindowManager.moveMouseSurface/setMouseShowEnable`, `IInputMethodManager.SendCompossingtextToFocusView`, `WifiP2pManager.getPeerIpAddress/setWfdSupport` gone | **TODO**: only if EShare, EAirPlay, WFDSinkTest are kept |
| Device features no longer declared | `android.hardware.microphone`, `android.software.picture_in_picture`, `android.hardware.faketouch`, camera, `usb.accessory` | **TODO**: decide (voice remote, store filtering) |
| Apps not carried over | DocumentsUI (file picker), TvSettingsPlus, `com.airoha.android.bluetoothlegatt` | **TODO**: DocumentsUI at least |
| `aiaq_audio` still fails to link | `cannot locate symbol "set_sched_policy"` (libmi3.so) on v4 | **TODO** |
| `android.security.KeyStore` (attestKey, importKey, reset, onUserPasswordChanged) | Referenced by 14 apps, probably unused bundled code | low priority |
| System partition 96% full | 64 MB free on v4 | watch |
| Patch file behind the build tree | `patches/frameworks-base.diff` has 3 of the patched framework files (PhoneWindowManager, PowerManagerService, StorageStats and the v5 Resources change are only in the build tree) | **TODO**: export |

The framework-call rows come from `tools/aosp/apicheck.py`, which lists every platform class, method and field an app references that Android 13 no longer has (252 across 20 apps on v4):

    apicheck.py A13_FRAMEWORK_DIR A9_FRAMEWORK_DIR EXTRA_LIB_DIR -- device/chroma/prebuilt/vava9/*.apk

A13_FRAMEWORK_DIR holds `/system/framework` plus the `/apex/*/javalib/*.jar` files pulled from the projector; A9_FRAMEWORK_DIR is `/system/framework` from the backup's system.img; EXTRA_LIB_DIR holds `prebuilt/framework/*.jar` and `com.smc.android.jar`.
