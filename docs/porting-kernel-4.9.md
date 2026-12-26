# Porting ledger: new Android on VAVA's kernel 4.9.118 and Android 9 drivers

One row for every place where Android expects more than VAVA's kernel or drivers give. Read this **before** starting
the next Android version, and add a row in the same commit as each new fix (`tools/tests/test_porting_ledger.py`
fails when a patch or an Android 16 init file has no row).

Fixed facts: kernel 4.9.118 arm64 (config: `tools/aosp/kernel/vava-4.9.118.config`), 32-bit Android 9 vendor
(API/VNDK 28, HIDL HALs), SELinux permissive. No kernel source, 32 closed drivers locked to 4.9.118: Android adapts,
the kernel doesn't. VAVA's kernel itself is unpatched.

Contents: gaps (two tables), notes per entry, the kernel itself, adding an entry, build machine, checklist for the next version.

Status: **device** = seen working on the projector; **built** = in the image, not proven there; **todo** = known, not done.

## Kernel 4.9 gaps

| # | What Android expects | What VAVA has, and what breaks | 13 | 16 | Status on 16 |
|---|---|---|---|---|---|
| K1 | `MADV_WIPEONFORK` (4.14) in arc4random | EINVAL: every process aborts, init too (panic at 3.8 s) | not needed | `bionic.diff`: fork detection by pid | device (start 4) |
| K2 | blkio, cpuset and memory cgroups | Not in the kernel. 16 stops the cgroup setup at the first missing one; init reboots at 7 s | 13 only warned | `system-core.diff` (`cgroup_map_write.cpp`): warn and go on | device (start 5) |
| K3 | Kernel 4.14 / 4.19 / 5.4 / 5.10 minimums in NetBpfLoad and netd | Loader exits, boot loop | no such minimums | `packages-modules-Connectivity.diff`: minimums removed | device (start 15: `netd.o` loads) |
| K4 | LPM_TRIE bpf maps | Missing | not needed | same diff: HASH below 4.14 | built |
| K5 | `CONFIG_BPF_JIT`, `bpf_jit_kallsyms` (4.13) | Not in the kernel: the writes fail | not needed | same diff: writes skipped | device (start 15) |
| K6 | Tracepoint bpf programs (gpuMem, gpuWork, timeInState, fuseMedia) | No `CONFIG_FTRACE`: refused, and 16's loader then pins no map of that file. `gpuservice` aborts every ~31 s; the start is not blocked | maps pinned before the programs load (from memory, not checked) | `frameworks-native.diff` (`GpuWork.cpp`) | built (s1k) |
| K7 | iptables CONNMARK rules (netd's strict controller) | False warning: iptables 1.8.11 first asks for revision 2, the kernel has 1 and uses it. The rules are installed | older iptables, silent (from memory) | none needed (a log-only fix is drafted) | harmless |
| K8 | `/metadata` for aconfig storage | No such partition: the package parser reads every flag as off and drops all entries behind one, so `RANGING` has no definition and system_server stops in `AppOpService` (start 18) | no aconfig in 13 | a tmpfs on `/metadata/aconfig`: `chroma-a16-aconfig.rc`, `system-core.diff` (the folder) | works (start 19) |
| K9 | EROFS APEXes, `LOOP_CONFIGURE` | Not in 4.9 | ext4 | keep APEXes ext4; apexd falls back by itself | device |
| K10 | Per-path SELinux labels on bpffs | 4.9 gives every file there `fs_bpf`: `ClatCoordinator`'s label check aborts `system_server` when the network code loads | no such check | `packages-modules-Connectivity.diff`: label check skipped on bpffs below 4.14 | built (s1k) |
| K11 | System code assumes kernel 5.4 or newer without asking (`isAtLeastKernelVersion` is always true outside the APEXes) | 4.9 cannot answer the map questions (4.13): opening any bpf map aborts the process | asked the running kernel (from memory) | same diff (`BpfMap.h`: ask the running kernel), `system-memory-libmeminfo.diff` (missing GPU map: `dumpsys meminfo` would abort `system_server`) | built (s1k) |
| K12 | `epoll_pwait2` (5.11) when a window waits for a free picture buffer | Answers ENOSYS at once: the wait spins at full speed (4646 log lines on start 17), heat and a slow start | not used (from memory) | `frameworks-native.diff` (`BLASTBufferQueue.cpp`): `epoll_wait` instead | works (start 18) |
| K13 | No `CONFIG_RT_GROUP_SCHED` | The kernel has it: a CPU group has no real-time quota, and 16 puts every process in one. `sched_setscheduler` fails, Bluetooth aborts in a loop (`unable to enable real time scheduling`), audio threads stay normal (s1n) | processes stayed out of the groups | `chroma-a16-rtgroups.rc`: a quota per group | device (s3b): Bluetooth on, quotas set at start |

## Android 9 driver (vendor) gaps

| # | What Android expects | What VAVA has, and what breaks | 13 | 16 | Status on 16 |
|---|---|---|---|---|---|
| V1 | GPU driver named after `ro.hardware.egl` or `ro.board.platform` | `libGLES_mali.so`, but the platform is `m7642` and no name is set. surfaceflinger aborts in a loop | **Same mismatch, hidden**: 13 loads any `libGLES_*.so`. Never written down, so found again on 16 | `ro.hardware.egl=mali` in `chroma_tv_arm.mk` | device (start 17) |
| V2 | A short start before `class main` | VAVA's TV firmware (`dtv-svc`, class main) must start early: power is cut at 58 s. 16's odsign compiles ~40 s first | odsign exits in 23 ms | `chroma-a16-odsign.rc` | device (start 14) |
| V3 | VNDK 28 APEX and snapshot | Dropped after 13; VAVA's drivers need it | in the tree | `packages-modules-vndk.diff`, `prebuilts-vndk-v28.diff`, local manifest | device (HALs start) |
| V4 | Audio HAL 6.0 or newer | VAVA's is 4.0: no sound | still supported | `frameworks-av.diff`, `frameworks-base.diff` (`AudioHalVersionInfo`) | built |
| V5 | SELinux mapping for the vendor's version | 28.0 mapping dropped; two genfs rules clash with the vendor | `system-sepolicy.diff` (genfs) | `system-sepolicy.diff` (genfs and the 28.0 mapping) | device (policy loads) |
| V6 | Enforcing SELinux in user builds | VAVA boots permissive | `system-core.diff` | `system-core.diff` | built |
| V7 | `/factory` mount point | VAVA's factory HAL needs it | `system-core.diff` | `system-core.diff` (`create_root_structure.mk`) | built |
| V8 | hwservicemanager, installed only up to API 34 | Every VAVA HAL is HIDL | present | `PRODUCT_SHIPPING_API_LEVEL := 28` | device |
| V9 | Bluetooth controller that follows the spec | MediaTek's refuses the LE event mask, has no LE privacy mode and sends stray answers: Bluetooth restarts in a loop, the remote drops | `packages-modules-Bluetooth.diff` | `packages-modules-Bluetooth.diff` | built (s1k) |
| V10 | `/dev/mik/NAME` device names | The nodes are `/dev/mik!NAME` (sysfs name): `chroma-probe.rc` waits 5 s for nothing at each start and its 0660 never applies | same fault on 13 | none yet; drafted in two steps | **todo**, 13 and 16 |
| V11 | `__aeabi_uidiv@LIBC` for `AIPQService` | Cannot link, exits 1 | fails too | none | same as 13, left alone |
| V12 | An AIDL power HAL (`IPower`) | None. 16's `HintManagerService` leaves `mSupportInfo` null and uses it: `system_server` crashes in a loop, stuck on the start animation | service did not need it | `frameworks-base.diff` (`HintManagerService.java`) | built (s1k) |
| V13 | Remote-microphone HAL that survives a restart of `audioserver` | `audio.blehid` crashes (`write_cmd_start`) when it is opened a second time without a remote; the audio HAL then restarts and works | not checked | none | seen, start 17; only after Android itself restarted |
| V14 | `NetworkStackNext` in the image | Not a driver gap: our `Android.mk` removed `NetworkStack` because 13 had both. 16 only has that one: no DHCP, no network, no ADB | `NetworkStackNext` | `Android.mk`: removed on 13 only | built (s1k) |
| V15 | A quick start of `system_server` | No ART boot image: about 10 s just to reach `HintManagerService`. Android's Watchdog kills it after 60 s | 115 s to `boot_completed`, never killed | `ro.hw_timeout_multiplier=4` in `chroma_tv_arm.mk` | built (s1k), a precaution |
| V16 | Audio types Android does not know (`audio/mpeg-L1`, `audio/x-ms-wma`, `audio/dts`..., 17 in VAVA's `media_codecs.xml`) | 16's new C++ `AudioCapabilities` computes `size() - 1` on an empty list: mediaserver aborts, then system_server, which builds the list itself (start 19) | the Java code handles it | `frameworks-av.diff` (`AudioCapabilities.cpp`): signed arithmetic | device (s1n) |
| V17 | Old rules for system-uid apps (target SDK 28) | 16 treats every app of uid 1000 as target 36 (`PlatformCompat.fixTargetSdk`). `com.smc.common` registers a receiver without RECEIVER_EXPORTED and crashes in a loop: **no fan or temperature control** (s1n) | not in 13 | `frameworks-base.diff` (`PlatformCompat.java`): that block off, as on watches. Live test: `am compat disable DYNAMIC_RECEIVER_EXPLICIT_EXPORT_REQUIRED com.smc.common` | device (s3b): fan service runs without the live override |
| V18 | No pre-Android 6 app in the system uid | 16 keeps one permission record per uid, with the lowest target SDK of its packages. VAVA's eShare declares none, so every system package needs a permission review and system_server dies at boot phase 500 (`REVIEW_PERMISSIONS`, `Too early to start activity`; s3a) | one record per package | `frameworks-base.diff` (`PermissionService.kt`, `AppIdPermissionPolicy.kt`): the system uid is never reviewed | device (s3b) |
| V19 | VAVA's key table must win over 16's | `device/google/atv` 16 installs `/product/usr/keylayout/Generic.kl`, read before `/system`: the remote's Alexa key (113) is mute instead of F12, Back is Escape (s3b) | only VAVA's table, in `/system` | `prebuilt/chroma-probe.rc`: VAVA's table bound over the `/product` one too | device (s3c): VAVA's table active; Alexa key confirmed on the live test (user) |
| V20 | VAVA's TV app and the bare HDMI ports | 16 fills `TvInputInfo.getHdmiDeviceInfo()` for the ports themselves (null up to 13); LiveTV takes them for connected devices and dies on the missing parent (`HdmiInput.preInit`): no HDMI input opens (s3b) | null for a bare port | compat layer, no Android change: `compat/rules-tv.txt`, `Tv.java`, applied to LiveTV by `patch-vava-apks.sh` | device (s3c): HDMI1 opens, signal locked, sound confirmed by the user |
| V21 | Key tone in every app (user 2026-12-22) | Android plays it only when it moves the focus itself; Prism's Home and other screens that move it were silent (13 too) | same rule, not patched | `frameworks-base.diff` (`ViewRootImpl.java`): an arrow key whose app moved the focus without a sound plays the tone; no selection (video, HDMI) stays silent | device (s3c): all four arrows play it on Home, a key that selects nothing does not |
| V22 | No mouse arrow from the remote | VAVA's remote announces a mouse (REL_X/Y, BTN_MOUSE); 16 shows the arrow as soon as a mouse connects, so each time the remote wakes up (user, s3c) | arrow only once a mouse moves | `frameworks-native.diff` (`PointerChoreographer.cpp`): not shown on connection | not built yet |
| V23 | No "built for an older version of Android" message | 16 warns for every app under target SDK 28 (Aptoide TV 27, VAVA's mirroring apps; user, s3c) | limit was 23 | `chroma_tv_arm.mk`: Android's own switch `debug.wm.disable_deprecated_target_sdk_dialog=true` | set live; not built yet |
| V24 | Start hangs on the animation, no temperatures | lock order bug in 16: `PowerManagerService.systemReady()` calls the activity manager while holding its own lock (`LowPowerStandbyController` registers a receiver); a package change or a failed service start at that moment holds the activity lock and waits for the power lock. Our `chroma-smc.sh` does both early (s3d: `am startservice`; s3f: `pm disable`). The watchdog only recovers after 4 min (`ro.hw_timeout_multiplier=4`) | not seen | `frameworks-base.diff` (`PowerManagerService.java`): that call comes after the locked block; `chroma-smc.sh`: no package or service call before `dumpsys power` says `mSystemReady=true`, and SmcService only once SystemUI runs | two hangs analysed from thread dumps; fixed in s3g: 3 normal starts, and one with 240 package changes fired during the start (2026-12-22) |
| V25 | Speech to text with the remote's mic key | not a gap: new feature (user 2026-12-22). VAVA's image has no speech service | none | `apps/PrismSpeech` (sherpa-onnx); `frameworks-base.diff` (`PhoneWindowManager`: F12 goes to the TV keyboard while it is open or to an app the speech service records for, else Alexa); `packages-inputmethods-LeanbackIME.diff` (dictation while held) | built (a16-s3e): French loads in 10 s; on TV search screens the key still went to Alexa, fixed in s3f; keyboard refused (it could not see the asking app) and short words lost (engine needs 1.5 s of silence at the end), both fixed in s3h. Languages are chosen and downloaded in Prism (General > Voice typing, `SpeechDownloads`, `LanguageProvider`), to test |
| V26 | Surround sound effects of the MStar sound chip | not a gap: VAVA ships MStar surround, Dolby processing and DTS Virtual:X switched off | none | Prism `SurroundSession` + `SetupTvService` write the TV library's `g_audio__aud_surround`, `dolby_audio_processing` + `dolby_surround_virtualizer` at every start (Audio > Surround Sound, MStar by default; `dts_virtual_x` always off, the user did not like it) | all three heard on the device by the user (a16-s3d/e); menu in s3f, to test |
| V27 | 3D menu does nothing | not a 16 gap: the TV library refuses `g_video__vid_3d_mode` through TvConfig (code -3, range 0..0); VAVA's menu calls `MtkTvAVMode.setVideoInfoValue` (6 = mode, 8 = left/right). The change leaves the engine's keystone at zeros | never tested there | Prism `HardwareGuard` sends the two 3D keys by VAVA's call, reads the keystone before and puts it back for 12 s after (`holdKeystone`, `keepKeystone`) | call tried on s3g (mode 4 read back, engine `Mode3D:VsyncSeparatedHalf`, then Off); on the device in a16-s3i: the mode switches, but the user sees the correction gone on the wall while 3D is on although the values read never change; back to normal with 3D off. Camera check 2026-12-23: the shape is kept in 3D (channel logo at 979.5,415.0 before and 979.3,414.6 after sending it again), so sending it again is not needed (3adafcb reverted). What differs: dark areas look green in 3D, also outside the picture. Open: why black is green in 3D, and whether VAVA's Android 9 does it too |
| V28 | Key tone silent for good after a mute or a very low volume (user 2026-12-23) | not a 4.9 gap: on a TV the system, ring and notification streams follow the music (100 steps) in 7 steps and round to 0 below 7; `AudioService` takes that 0 as a mute (`VGS.applyAllVolumes#1`) and never lifts it | not checked | `frameworks-base.diff` (`AudioService.java`, `updateVolumeGroupIndex`): index 0 mutes only a stream that follows no other | seen on s3i in the volume log; fix not built yet. By hand: `cmd audio adj-unmute 1` (2, 5) |
| V29 | The product partition names the model (`ro.product.product.model`), the default Bluetooth name | not a 4.9 gap: 16 writes no `ro.product.product.*` for this image, so the model is the vendor's `VA_SP003`; seen as the Bluetooth name after 1.0 -> 2.0.0 (2026-12-23). A name the owner chose is stored by Bluetooth and is not affected (read in the source, not tested) | writes it: `VAVA Chroma` | `chroma-probe.rc`: `bluetooth.device.default_name`. The model itself stays `VA_SP003` | not built yet |
| V30 | The Image sliders (brightness, contrast, saturation, hue, sharpness, colour gains) change the picture | VAVA's sliders write `Settings.Global` only; on its Android 9 the value reached the TV chip, here nothing carries it over (user 2026-12-24) | same fault, not noticed | Prism `ImageSession.sliderStep` writes TvConfig, then the setting | values are per picture mode, the same for every input; a slider's write in a preset goes to Customized by itself; Prism on the projector 2026-12-24: the chip follows the bar |
| V31 | Audio-video Sync adds to the lip-sync | not a 4.9 gap: VAVA's bar sends 0..250 ms with `set_speaker_delay`, and the driver's automatic lip-sync writes the same value (`MI_AOUT_SetDelay` path 0 type 0: 110 ms on HDMI, 418 or 446 ms in Prism's player). The bar replaced it, and the next source or clip replaced the bar | same call | Prism `AudioSync` + `AudioSyncSession.Keeper`: 0 is automatic, steps add to it, applied again when the driver has written. The service takes 250 ms at most, so where automatic is higher (Prism's player) the bar does nothing | user on HDMI: lips match at the automatic 110; Prism on the projector 2026-12-24: step 2 gives 138, 0 gives 110 again |
| V32 | SDR video in the lasers' colours | not a 4.9 gap: the driver sends BT.709 to the lasers' wider primaries unconverted, so greens and reds are too strong. It has the conversion (`MI_DISP_SetAttr` 0x0c LINEAR_RGB on window 0x36000000), and nobody switches it on | ioctl 0xc010122e on `/dev/mik!disp`; every MI call goes in an envelope {u16 size, u64 address} (libmi3 `ioctl_wrapper`), without it the driver answers 12 | Prism `TrueColours` + `jni/colours.c`, set at each start; `prism_true_colours` 0 turns it off | camera on a BT.709 chart: green goes yellower, red softer, greys stay neutral, off gives the old picture; stays over HDMI and player changes; an HDR chart does not change. Prism on the projector 2026-12-24: on again by itself after a restart (camera) |
| V33 | Our own Standard picture | not a 4.9 gap: VAVA's Standard is greener, with dynamic contrast, local contrast and motion smoothing at 3; the user's tuned values are much better (2026-12-24) | TvConfig, picture mode 7 | Prism `StandardPicture`, once at the first start (`prism_standard_picture`), and both resets: clr_temp 0 with gains -3/-6/-13, vid_luma 2, vid_local_contrast 2, vid_mjc_effect 2. VAVA's write of one colour temperature into whatever mode is in use (Advanced opening) is gone | the chip keeps one Standard for all inputs and stays in it for these writes, unlike the five sliders, which go to Customized ; Prism on the projector 2026-12-24: VAVA's values put back, replaced at the next start, the mode in use restored |
| V34 | Build number | not a 4.9 gap: without `BUILD_NUMBER` every build says `eng.root`, so all versions had one fingerprint. PackageManager then takes no update for an upgrade: it keeps the stored ABI of each system app (none for Prism before 2.0.8), and `libprismcolours.so` was not found: Prism crashed at every start after 2.0.7 -> 2.0.8, black screen (2026-12-25, 12 crash reports) | every system app that gains its first native library, permissions given by default files | `build.sh` passes `BUILD_NUMBER` = version.serial.UTC time; `make-ota-release.py` refuses a 16 release without it; `TrueColours` loads its library inside a try | an APK put in by adb hides this: the installer works the ABI out itself. Test the whole update from the public version, never only the app |
| V35 | Video of apps that start on a placeholder (ExoPlayer: Molotov and many others) on the video plane | VAVA's `OMX.MS.*` decoders choose between the video plane and the graphics chip once: `OMX_StateIdle` waits up to 5 s for the first `AndroidNativeBufferConsumerUsage`, later ones are ignored. ExoPlayer starts on its own `Surface` subclass and gives the screen after `start()`, so the GPU drew every frame (all late on this one-core GPU) and true colours did not act. Making the output buffers again at the switch (first try, 2.0.10) does not help (2026-12-25) | same path, not checked | `frameworks-base.diff` (`android_media_MediaCodec.cpp`: marks a `Surface` subclass), `frameworks-av.diff` (`ACodec`, `LoadedState`: says started, starts the decoder when the real surface comes, or after 8 s) | works (2.0.11): SDR and HDR clips and Molotov on the video plane, HDR colours equal to a direct start |
| V36 | A precompiled boot image | 13 could not run `dex2oat` for 32-bit under Rosetta, so `WITH_DEXPREOPT` was off, and 16 kept that. 16's ART allocates low memory itself: the boot image takes 11 s to build here. The GSI profile compiles for the userfaultfd memory cleaner, which 4.9 does not have: ART then refuses the image (`read barrier state mismatch`) and starts 7 s slower in that step (2.0.11) | off, slow start | `build-make.diff` removed; `chroma_tv_arm.mk`: `PRODUCT_ENABLE_UFFD_GC := false`, `PRODUCT_DEXPREOPT_SPEED_APPS`; `dex_preopt` off removed from our own apps | start 53.7 s before, 42.4 s with 2.0.11; the setting is in the next build |
| V37 | A new release that starts but does not work goes back by itself | not a 4.9 gap: `boot_completed` counted as good, so 2.0.8's black screen stayed | same | `chroma-probe.sh` (`update_new`, `release_steady`, `update_proof`): Prism and the fan service must stay up 45 s and temperatures must come in, else restart without a boot token; three times and MBOOT restores | written, next build; needs a test on the projector |
| V38 | Closed doors | VAVA's sharing app listens on 8000, 8121 and 56789 without a password; root's `factory_svc` can zero `factory_a` from an open socket | same | `chroma-probe.sh` (`close_eshare_ports`), `chroma-probe.rc` (`blockdev --setro`) | tested on 2.0.18 (2026-12-26): the three ports are closed from the network |
| V39 | No wasted work | 5 s wait for `/dev/mik/sys` (the node is `/dev/mik!sys`, V10); Alexa's permanent `logcat \| grep`; about 350 driver log lines a second; LiveTV switches automatic time off and on every minute | same | `chroma-probe.rc`, `hook-avs.py` (32), `log.tag.*=W` in `chroma_tv_arm.mk`, `hook-livetv.py` (32) | written, next build; log tags tried on the projector: 2706 to 322 lines in 8 s |
| V40 | The first video after a restart opens at once | the video driver takes 161 MB (`vdec_fb`) in one piece; the first time Android has to clear that place: 4.4 s, later 0.05 s (2026-12-25) | same path, not checked | Prism `VideoWarmUp`: one decoder is started and released soon after the start | tested on 2.0.18 (2026-12-26): the first video after the restart starts in 0.6 s |
| V41 | The picture's sync fences without refusals | the vendor's Android 9 policy allows `ioctl` on `sw_sync`; newer Android also wants the ioctl numbers listed (`allowxperm`): ~40 refusals a second during a video (allowed only because SELinux is permissive) | same, not checked | `sepolicy/private/sw_sync.te` lists 0x5700 and 0x5701 | written, not built |
| V42 | No search for a camera | the image has no `cameraserver`; `CameraManager` looks for it again 3 times a second | not checked | `config.disable_cameraservice=true` | written, not built |
| V43 | Bluetooth audio HAL (`IBluetoothAudioProviderFactory`) | VAVA's `audio.a2dp.default` speaks the old socket (`/data/misc/bluedroid/.a2dp_ctrl`), which the stack no longer opens: headphones pair, no sound (2026-12-25) | not checked | `device/chroma/btaudio`: AOSP's software provider and `audio.bluetooth.default` in one process, a second audio HAL 4.0 (`chroma_bt`) next to VAVA's; `audio_policy_configuration-16.xml` moves A2DP from `primary` to `bluetooth`; `hardware-interfaces.diff` and `packages-modules-Bluetooth.diff` open the vendor-only parts to the system image | 2.0.13: B&O Portal connected, aptX HD stream started and fed (log, 2026-12-25); cut after 4 s by V44; not heard yet |
| V44 | A refused Bluetooth command does not stop Bluetooth | MediaTek's controller refuses `SNIFF_SUBRATING` (`COMMAND_DISALLOWED`) with a *command status*; the 16 stack waits for *command complete* and aborts: headphones lost 4 s after the sound starts, each time (2026-12-25) | 13 let it pass for one code only | `patches-16/packages-modules-Bluetooth.diff`, `hci_layer.cc`: every refusal reaches the command's own callback; test `disallowed_command_status_instead_of_complete` | in 2.0.15, not tested yet |
| V45 | HDMI sound in Bluetooth headphones | VAVA's Android 9 audio driver fetched it itself (chip recorder to its own A2DP part, gone on 16, see V43). The recorder (`mik.ko`, ACAP) has 2 places and never frees that of a program that ended; `aiaq_audio`, which we started at boot, took one and ended: `MI_ACAP_Open` "Audio capture has been opened". Only the driver's TV tuner input records before the speaker level (2026-12-25) | same start of `aiaq_audio` | `chroma_aiaq` removed from `chroma-probe.rc`; Prism `TvHeadphones` / `TvSoundRoute`: `AudioSystem.startAudioSource` from the TV tuner input as media sound, `speaker_mute` while headphones are in use, `spk_volume` put back when they leave; `TvInputHardwareManager` keeps the input on the speaker path (Android's own bridge gave a second, quiet copy) | heard on 2.0.13 with a test tool (by hand). 2.0.15: Prism lacked `MODIFY_AUDIO_SETTINGS`, so both commands were refused: speakers not muted, and at the headphones' level (60 instead of 14) when they left. 2.0.16: permission added, and `TvInputHardwareManager.applyHardwareVolume` sends nothing while media sound goes to Bluetooth; tested 2026-12-26: HDMI sound in the headphones twice, speakers silent, back at their own level (14) |
| V46 | The headphones' own volume counts when they connect | not a hardware gap: AOSP sends its saved volume over it; wanted by the user (2026-12-25) | not checked | `packages-modules-Bluetooth.diff`: `DeviceVolume` from `device.cc` to `AvrcpVolumeManager`; 0 is not taken; test `deviceVolume_isTakenUnlessZero` (not run) | 2.0.15: volume 73 read at the connection |
| V47 | A sound route is released once only | VAVA's audio driver keeps routes in 32 places without a check: releasing an empty one is a null pointer, the audio driver, Android's audio, the TV app and Bluetooth restart (seen 2026-12-25 20:42, Home pressed while HDMI and headphones were on). For drivers before 6.0 `DeviceHalHidl::createAudioPatch` releases the old handle, which `PatchPanel` may just have released | same code, not seen | `frameworks-av.diff`: `DeviceHalHidl` remembers which routes the driver holds; `PatchPanel` forgets a released handle | in 2.0.15, not tested yet; the exact caller was not logged |
| V48 | Bluetooth headphones: cuts for 44 s after they are switched on (aptX HD) | For about 44 s after the B&O Portal is switched on the link carries about 60 % of aptX HD's 576 kbit/s, and the stack throws away its whole queue about once a second. aptX, AAC and SBC lost nothing in that window on the projector's side (2026-12-25), though the user still heard a few cuts with aptX. Reconnected from the projector with the headphones already on: nothing lost in the first 13 s, so probably the headphones' own start-up. Changing the format within seconds of a connection broke the sound route | not checked | none: the user keeps aptX HD and accepts the cuts at the start (2026-12-25) | known limit |
| V49 | No search for a new remote while headphones play | VAVA's AutoPair scans for its two remotes without end (balanced: a quarter of the radio's time), with a remote paired too | same | `AutoPairHook.scanWait` + A2DP receiver: put off while headphones are connected and a remote is paired | tested: pairing a remote still works (user, 2.0.16); not shown to be the cause of V48 |
| V50 | VAVA's TV app stopped once, 37 s after the update's restart | `TurnkeyUiMainActivity.onResume` asks `curInputName.equals("Composite")`; right after a start the inputs are not known and the name is null | not seen | `compat/hook-livetv.py` target 64 (`hook_resume`): asked the other way round | tested on the projector, 2.0.17 (first start after the update, 2026-12-26) |
| V51 | HDMI sound straight to every output (GitHub issue 3: echo on ARC, optical, headphone jack) | VAVA's `audio_policy_configuration.xml` declares no route from an input to an output: Android 9 did not ask for one. Since Android 10 `createAudioPatch` makes a software bridge without it (records the HDMI sound, plays it again, late) while the chip plays it directly too. Our port had added the route for the speaker only. Reproduced 2026-12-26 with Headphone: `adev_open_input_stream dev:hdmi-in`, thread `AudioIn_*`. ARC alone: route refused (`Frist create an audio patch`); with an amplifier in system audio mode the speaker is dropped and ARC gets the copy (from the source, no amplifier here) | speaker only, as 16 | `audio_policy_configuration-16.xml`: Tv Tuner, HDMI In, Line In to headset, headphones, HDMI Out, ARC, Spdif; `TvInputHardwareManager`: `headphone_volume` for the jack, `spk_volume` for the speakers only, sent also when the output changes (as VAVA's `libaudiopolicymanager.so`) | tested on the projector, 2.0.19 (2026-12-26): `device:hdmi-in->device:headphone` and `->device:hdmi-arc`, no `AudioIn_*`, `headphone_volume` follows the keys; echo heard on 2.0.18 and gone on 2.0.19 with wired headphones (user); ARC and optical with an amplifier not tested |

## Notes per entry

*Log* is the text to search for when the same gap comes back in a new version. Start numbers refer to
`docs/superpowers/plans/notes/2026-12-a16-s1-log.md`.

**K1 arc4random.** Log: `MADV_WIPEONFORK failed: Invalid argument`, then `Attempted to kill init`. Found on start 3; the
dirty vendor partition seen first was only a result of the panics. Watch: any new use of a 4.14+ `madvise` flag in bionic.

**K2 cgroups.** Log: `Failed to mount controller blkio`, then `bootstrap-apexd-failed`. Found on start 4. Watch:
`libprocessgroup` moves often, and a later version may require cgroup v2 controllers that 4.9 does not have.

**K3-K5 network bpf.** Log: `NetBpfLoad`; a good start ends with `done, transferring control`. Found by reading the source
before the first build, which is why it never cost an install. With HASH instead of LPM_TRIE, lookups match exact keys only,
so check VPN and local-network rules. `open('/proc/sys/net/core/bpf_jit_enable') -> No such file` is expected.

**K6 GPU statistics.** Log: `libgpuwork.so ... abortOnMismatch`, `Error when loading /system/etc/bpf/gpuWork.bpf`. If it
blocks the start: make `GpuWork::initialize` return when its map is missing.

**K7 CONNMARK.** Log: `Extension CONNMARK is not supported`. The kernel option is on, so first compare the iptables
extension revision, and check whether 13 logs the same (our 13 reference log has no logcat).

**K8 /metadata.** Log: `aconfigd ... /metadata/aconfig/maps`, `AconfigFlags: Failed to load aconfig package`. Needed for the start:
Android's own code has built-in flag values, the package parser does not. First judged as log noise only, which was wrong.

**K10 bpffs labels.** Log: `jniClatCoordinator: context of '/sys/fs/bpf/...'`. Permissive SELinux does not help, it compares text.
Found by reading the source before it was hit.

**K11 assumed kernel version.** Log: `bpfGetFdMapFlags fail`, `abortOnMismatch`. Watch: every new use of `isAtLeastKernelVersion`,
`BpfMap` or `BpfMapRO` in system code.

**K12 newer system calls.** Log: `errno=38`, `Function not implemented`. Search each new version for calls newer than 4.9 without
a fallback (`epoll_pwait2`, `close_range`, `pidfd_*`, `statx`, `process_m*`). Checked on 16: `installd` and `spawn` are fine.

**V1 GPU driver.** Log: `couldn't find an OpenGL ES implementation`. Found on start 16, after three installs, because the
kernel log does not show Android's errors. The rule in 16 (`libEGL/Loader.cpp`): once a name is set and its file is missing,
the `libGLES_*.so` search is skipped. Watch: Vulkan uses the same kind of name (`vulkan.m7642.so`, which does exist).

**V2 power cut at 58 s.** Log: nothing at all, the log just ends at 58.2-58.65 s and pstore is empty. Cost starts 5 to 12.
Found by comparing with a good Android 13 start. That VAVA's TV firmware is what keeps the power on is inferred, not proven:
starts survive when it runs by ~25 s. Watch: anything new that holds `post-fs-data` or `zygote-start`.

**V3 VNDK 28.** Log: `CANNOT LINK EXECUTABLE` for `/vendor/bin/hw/*`. The snapshot comes from tag `android-13.0.0_r84`; keep
that tag reachable.

**V4 audio 4.0.** Restored from 13's source. Watch: each version drops another audio HAL client.

**V9 Bluetooth.** Log: `chroma: stray`, `was not expecting status event`. On 16: stray answers dropped at the top of
`on_hci_event`; privacy mode sent only when the controller lists it; the refused event mask is now tolerated upstream.
**Hidden fallback**: 13 accepted "unknown command" for almost any command by accident (a loose bit test), 16 only for vendor
commands, so 16 needs a patch where 13 had none. Watch: new commands sent at start-up (`controller_impl.cc`) that abort when
refused, and the HIDL backend being dropped (`hal/hci_backend_hidl.cc`).

**V10 mik nodes.** ueventd did not change between 13 and 16. The 0660 step can lock out a vendor service: test fan, light, sound
and video before keeping it.

**V11 AIPQService.** VAVA's library asks for the symbol under version `LIBC`; bionic exports it as `LIBC_PRIVATE`, on 13 too.

**V12 missing HALs.** Log: `FATAL EXCEPTION IN SYSTEM PROCESS`. Found on start 17. The pattern to look for in each new version:
`if (hal != null) { x = ...; }` followed by an unguarded use of `x`. Compare the HALs VAVA declares (vendor manifest) with what
each system service asks for, before the first install.

**V13 remote microphone.** Log: `libhbgdecode.so (write_cmd_start+22)`. Every crash came within a second of `zygote` restarting,
never on a first start: look for what restarted Android.

**V16 codec list.** Log: `ubsan: sub-overflow`, `AudioCapabilities::getDefaultFormat`, mediaserver. VAVA's codec files were run through 16's
code on the Mac: 51 of 249 cases aborted before the fix, 0 after. Do the same for the next version before the first install.

## The kernel itself

No patch is applied: we ship VAVA's binary. If VAVA ever provides the source (GPL request), these are the wanted changes:

- `CONFIG_BLK_CGROUP`, `CONFIG_CPUSETS`, `CONFIG_MEMCG` (K2), `CONFIG_BPF_JIT` (K5), tracing for bpf programs (K6).
- Backports: `MADV_WIPEONFORK` (K1), LPM_TRIE (K4), security fixes from the later 4.9 releases.
- Also ask for `vmlinux`: it was built with debug info, but the shipped image only has function names.

An option that changes a structure used by the 32 closed drivers changes their checksums (`CONFIG_MODVERSIONS`) and they
stop loading; the cgroup options are likely ones. Change one option at a time and check every driver still loads.

## Adding an entry

1. Take the next K (kernel) or V (vendor driver) number; never reuse one.
2. Fill the row: what Android expects, what breaks, 13, this version, status.
3. Add a note: log signature, how it was found, what to watch.
4. If it worked before without a patch, say so: that is the kind that gets lost.
5. For a new Android version, add a column to both tables and set its patch folder in the test.

## Build machine only (not the kernel)

`build-soong.diff` (clang-tidy under Rosetta), `cts.diff`, `test-mlts-benchmark.diff`,
`test-vts-testcase-hal.diff`, `device-generic-trusty.diff`, `trusty-vendor-google-aosp.diff` (projects left out of the
checkout), `packages-modules-Nfc.diff` (signing key). `chroma-a16-logkmsg.rc` is bring-up only: remove it once 16 boots.
`chroma-a16-eth.rc` is bring-up only too: root ADB at 192.168.1.250 over the network cable while Android restarts in a
loop. Never in a release: remove it with the recorder.

## Next Android version: check these before the first build

Most of the stops met on 16 (V1, V12, the kernel minimums) could have been read in the source before the first install. V2 (power
cut at 58 s) could not: only the projector shows it. Each missed one costs an install, so do this list first.

1. Walk both tables: does each patch still apply, and is the code it changes still where it was?
2. **Look for fallbacks we rely on without a patch** (V1, K2 and V2 worked on 13 by luck). For each one, read the new
   code and set the value explicitly.
3. New kernel minimums: search for `isAtLeastKernelVersion`, `KVER(`, `kernelVersion` in `packages/modules`,
   `system/bpf`, `system/netd`, `system/core`, `bionic`.
4. Compare every `LOG(FATAL)`, `LOG_ALWAYS_FATAL`, `abort` and `reboot_on_failure` that is new since the last version in
   `init`, `libprocessgroup`, `apexd`, `libEGL`, `surfaceflinger`, `netd`.
5. HAL versions dropped (audio, VNDK, gralloc 2, composer 2.x, keymaster 3, gatekeeper 1.0, health 2.0, Bluetooth 1.0).
6. Keep a log of a good start of the current version (`tools/bootlog`, `CHROMA_USB_LOG=1`) to compare with.
7. Put the error recorder (`chroma-a16-logkmsg.rc`) in the **first** image, not the fourteenth. The same for
   the cable access (`chroma-a16-eth.rc`): fixes can then be tried on the projector without a USB install each time.
8. **Missing HALs** (V12). List what VAVA declares (`backup/vendor.img`: `etc/vintf`, `manifest.xml`) and what each service started by
   `SystemServer.java` asks for (`waitForDeclaredService`, `getService`, `IServiceManager`). For each missing one, read what the
   service does with null.
9. **Start path of `system_server`**: every JNI library it loads that aborts (`ALOGF`, `abort()`), and every throw outside a
   try/catch in `startBootstrapServices`, `startCoreServices` and `startOtherServices` (K10, K11, V12 were all there).
10. **Our own removals**: is every package in `Android.mk`'s `LOCAL_OVERRIDES_MODULES` still a duplicate (V14)?
11. Check the image, not only the source: each needed app, library and property is in `system-<version>.img` (`debugfs`).
