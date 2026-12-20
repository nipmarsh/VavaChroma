# Android 16 for the VAVA Chroma: design

Date: 2026-12-20. **Status: approved by the user on 2026-12-20.** Plan: `docs/superpowers/plans/2026-12-20-android-16-port.md`. Nothing is built, and the projector is not
written to until this design is approved.

How claims are marked:
- **[repo]** checked in this repo (file named).
- **[src16]** read in the AOSP source at tag `android-16.0.0_r4` (file and line named; research of 2026-12-20,
  downloads in the session scratchpad, not kept).
- **[to test]** not known yet; a build or a device test decides it.

## Decisions

- Decided by the user on 2026-12-13 (memory `android-16-plan`, `plan-android16-after-13`): Android TV 16, built from
  AOSP source, **32-bit userspace**, on VAVA's **unchanged arm64 kernel 4.9.118**. The network code is patched to
  accept 4.9. No kernel upgrade, no 64-bit Android, no ready-made images (those were tried and dropped on
  2026-12-12).
- Decided by the user on 2026-12-20:
  - **Why 16:** all four reasons count. Newer apps and security fixes, a longer life for the device, shipping to
    1.0 users through the GitHub OTA, and first of all finding out whether 16 runs on 4.9. So the work is: first
    prove that it boots, then match 1.0.0 feature for feature, then ship by OTA. **Android 13 stays the public
    release until 16 has passed all of that.**
  - **Source tree in place:** there isn't room on `Data` for a second tree. Android 16 is checked out in the
    existing `aosp` build volume, replacing Android 13's checkout.
  - **Approach A** (below): step by step in that tree.
  - **The 13 → 16 OTA keeps user data** (apps, sign-ins, settings).
  - **A rollback after 16 has started wipes user data** (the rollback guard in section 5). 1.0 works as shipped,
    with no bridge release and no `/data` backup. The OTA screen warns about it, and a successful update keeps
    everything.
  - **Test device:** the user's one projector. Test images may wipe or upgrade its data, and it may stay on 16
    between sessions. For the S5 OTA test, 1.0 goes back on by USB stick first, then test data is set up on
    purpose.

## Intent

Give 1.0 users a newer Android with the same projector behaviour they have on 1.0.0: Prism, fan/laser/thermal
control, HDMI, the remote, mirroring and Alexa. It must arrive the way they already get updates (the GitHub OTA),
with their data kept. At no point may it put a projector at risk: no overheating, no partition outside
`system`/`boot` written, and always a way back.

## Goals

1. Android TV 16 boots on the Chroma with VAVA's kernel and vendor partition, unchanged.
2. Feature parity with Android 13 + Prism 1.0.0: everything in the README's "What Android 13 changes", plus
   `tools/aosp/VAVA-A9-FEATURES.md`.
3. A 1.0 projector moves to 16 through the existing OTA (Prism updater, `chroma-ota`, signed `ota.json`, MBOOT
   apply script), and user data survives.
4. The USB install (`MstarUpgrade.bin` + Toolbox backup) installs 16 too.
5. 1.x fixes for Android 13 stay possible while 16 is being built.

## Non-goals

- Kernel changes, 64-bit userspace, Google apps (the GMS question stays deferred: memory `google-services-open`).
- New features beyond parity. Prism stays as it is; only what 16 breaks gets fixed.
- A second, parallel source tree.

## Anti-goals (a failure even if 16 "works")

- A projector that overheats because fan control came up late or not at all on a 16 test image.
- A 1.0 user stuck: a failed 16 update that neither boots 16 nor gets back to a usable 13.
- Rolling back to 13 onto a `/data` that 16 has already upgraded (13 would loop at boot).
- Android-side patches piling up again. VAVA API gaps go in the compat layer (memory
  `compat-layer-not-android-patches`); only hardware glue and real bug fixes become Android patches, each with
  its reason.
- Android 13's patches, build scripts or release files damaged, so that 1.x can no longer be rebuilt.

## Constraints (standing rules that apply here)

- Hardware: memory `hardware-safety-fan-thermal` (stop if the fans race; after every boot, confirm live
  `AT+Temperature` logs), `cool-down-before-mboot-restart`, the partitions that are never touched (MBOOT, MPOOL,
  misc, keys, factory, calibration), and one device user at a time (`tools/device-lock.sh`).
- Every job over about 10 s runs in a Terminal tab with a one-line progress bar (user CLAUDE.md). There is one
  Docker job at a time (memory `parallelize-work`).
- `system` is exactly **1,887,436,800 bytes** **[repo]** `tools/make-ota-release.py:25`. The 16 image must fit, with
  room for later growth. The 1.0.0 image is 1.15 GB **[repo]** `$CHROMA_DATA/atv13/system-release.img`.
- The boot image is VAVA's kernel + our ramdisk. VAVA's stock boot cannot start our systems (`shared_blocks`
  mounted read-write; memory `release-needs-own-boot`). The `-DNO_LOG` starter must not ship.
- OTA keys: the user signs `ota.json`, and the agent never touches the private key.
- Docs: no eShare/WPS mentions, and no "VAVA stays" framing.
- No `dex2oat` at build time (Rosetta has no `MAP_32BIT`) **[repo]** `chroma_tv_arm.mk`. The first start compiles
  on the device.

## What the Android 16 source says

| Area | Blocker? | Evidence | Fix |
|---|---|---|---|
| Connectivity: NetBpfLoad kernel minimums | **Yes**: boot loop | **[src16]** `packages/modules/Connectivity/bpf/loader/NetBpfLoad.cpp:1614`: `isAtLeastU && !isAtLeastKernelVersion(4, 14)` → `return 4`, then 4.19 (`return 5`) and, for 25Q2, 5.4 (`return 6`). `netbpfload.35rc` has `reboot_on_failure reboot,bpfloader-failed`. | Remove the three returns. Skip the `bpf_jit_kallsyms` write below 4.13 (~:1797). Run `bpfGetNextProgId` only on 4.14+ (~:1822). The 4.9 program variants are still in `netd.c` (:644, :685). BTF is only used on 4.19+, ringbuf only on 5.10+. |
| Connectivity: netd (`libnetd_updatable`) | **Yes**: abort | **[src16]** `bpf/netd/BpfHandler.cpp:90/:100/:105` kernel checks, then `abort()` in `NetdUpdatable.cpp`. | Remove the three checks. |
| Connectivity: ConnectivityService | **Yes**: likely crash | **[src16]** `BpfNetMaps.java` ~:354 opens `local_net_access_map` (an LPM_TRIE map), which the loader skips below 4.14 (`NetBpfLoad.cpp:790`). It then throws `IllegalStateException`. | In `sanitizeMapType()`, make LPM_TRIE a HASH below 4.14, like the DEVMAP→ARRAY substitution already there. |
| Audio HAL 4.0 client | **Yes**: no audio | **[src16]** `frameworks/av/media/libaudiohal/FactoryHal.cpp`: `sAudioHALVersions` = AIDL, 7.1, 7.0, 6.0. VAVA's HAL is 4.0 **[repo]** A13 logcat (`$CHROMA_DATA/atv13`). | Bring back `libaudiohal@4.0`. The 4.0 code paths (`#if MAJOR_VERSION == 4`) and the 4.0 interface definitions are still in the tree. Add `HIDL 4,0` to the version array and update `AudioHalVersionInfo.java`. |
| VNDK 28 | Build work | **[src16]** the manifest has only `prebuilts/vndk/v31–v34`, and `board_config.mk:1010` errors on a missing version. Soong still has `vndk_prebuilt_shared`, and linkerconfig still uses a `com.android.vndk.*` APEX. | Add `prebuilts/vndk/v28` at Android 13's revision through `local_manifests`, re-add the `com.android.vndk.v28` APEX (from A13 `packages/modules/vndk/apex/Android.bp:135`, with its manifest and key), and keep `PRODUCT_EXTRA_VNDK_VERSIONS := 28`. |
| hwservicemanager (all of VAVA's HALs are HIDL) | Product setting | **[src16]** it is installed only when `PRODUCT_SHIPPING_API_LEVEL` ≤ 34 (`main.mk:1007`). | Set it to 28 in the product. |
| Compatibility matrices 3 and 4 removed | No (at build) | **[src16]** only 5–8 and 202404+ remain. | Don't run the build-time vendor compatibility check (GSI-style, as on 13). **[to test]** that nothing enforces it at runtime. |
| Gralloc 2, HIDL composer 2.x, Bluetooth HIDL 1.0, keymaster 3/4, gatekeeper 1.0, tv.input/tv.cec 1.0, OMX, health 2.0, power 1.x, Wi-Fi HIDL | No | **[src16]** `libs/ui/Gralloc2.cpp`, `HidlComposerHal.cpp:222`, `hci_backend_hidl.cc:123`, `km_compat.cpp:1465`, `HdmiCecController.java:198`, `OmxInfoBuilder.cpp:98`, `PowerHalLoader.cpp` | None. |
| init, cgroups, lmkd, ART, apexd on 4.9 | No | **[src16]** no kernel minimum in init. `cgroups.json` same as 13. lmkd falls back to vmpressure (`lmkd.cpp:3718`). ART uses CC GC without userfaultfd (`mark_compact.cc:295`). apexd falls back to `LOOP_SET_FD`. | Keep APEXes ext4: no erofs on 4.9, and `RELEASE_APEX_USE_EROFS_PREINSTALLED` stays false. |
| arm32 TV GSI | No | **[src16]** `device/google/atv/products/gsi_tv_arm.mk`, `build/target/board/generic` (arm, armv7-a-neon), `init.zygote32.rc`. | lunch now takes a release config: `chroma_tv_arm-<release>-<variant>`. |
| Our 13 patches | Re-port | **[src16]** every target file still exists except Bluetooth `system/gd/hci/controller.cc` (now `controller_impl.cc`) and `system/core/rootdir/Android.mk` (moved to Android.bp). | Re-port hunk by hunk (below). |
| Disk | Tight | **[repo]** measured 2026-12-20: the volume uses 172 of 373 GB: `out/` 63 GB, `.repo` 34 GB, checkout about 75 GB. The VM disk takes 233 GB on `Data`, with 85 GB free. | Budget in section 1. |

**[to test], and what can only be learned on the device:** whether 4.9's BPF verifier accepts 16's 4.9-level
`netd.o` programs; any other 25Q2 Java path that expects 4.14+ maps; and whether the 1.0 starter's erase request
works as the rollback guard (below).

## Approaches

**A. Step by step in the same tree — chosen by the user.** Android 16 replaces 13 in the `aosp` volume, and 13's
download data stays in `.repo`. Bring-up goes in stages (S0–S6 below). Each stage ends in a working, tested state.
Fan and thermal control comes up in the first bootable stage.
+ A failed boot has few possible causes, so the boot logger output can be read. Safety glue is proven early.
Progress shows at every stage.
− More builds and device cycles than porting everything at once.

**B. Port everything, then boot.** All 13 patches, Prism and the device files go in at once. Fast if the first
boot works. If it doesn't (like the 12 December tests: VAVA logo, then off), there are dozens of possible causes.
Rejected.

**C. A separate Android 16 tree next to 13's.** It would keep 13 instantly rebuildable, but needs about 250 GB
more. Ruled out by the space on `Data` (user, 2026-12-20).

## Design

### 1. Source tree (in place)

- Before switching: save what 1.x might need from 13's `out/` (the release images and target-files zip are
  already in `$CHROMA_DATA`; check that nothing else is needed). Run `tools/aosp/apply-patches.sh --check`, then
  `--export`, so that `patches/` is the truth.
- Delete `out/` (63 GB), then run `fstrim` in the build VM so the freed blocks go back to `Data`.
- **Space budget (my call; the numbers are scaled from 13's measured sizes, since no figure is published for a
  shallow checkout):**
  - Inside the volume: 109 GB is left (13's `.repo` + checkout). 16's checkout replaces 13's (about 75 → 85 GB),
    its new `.repo` objects add about 40 GB, and its `out/` about 80–100 GB (13's arm32 GSI `out/` is 63 GB).
    That comes to about **245–265 GB of the 373**.
  - On `Data`: after `fstrim` the VM disk should shrink to about 110 GB, so it grows by about 135–155 GB against
    85 + 120 = about 205 GB free.
  - Checked after each step, never assumed: after `fstrim` (`du` of the VM disk), after the sync, and during the
    first build. The build stops when `Data` has less than 20 GB free.
  - Fallback, in this order: drop 13's `.repo` objects (34 GB; a 1.x fix then needs a re-download of about
    35 GB), then leave unneeded projects out of the 16 tree through `local_manifests/chroma-remove.xml`. Moving to
    another disk is the user's decision and is only proposed.
- `repo init -b android-16.0.0_r<newest>`, with the same shallow and partial flags as `setup.sh`. Sync with
  `sync.sh` (rate-limited, resumable) in a Terminal tab with a progress bar. 13's objects stay in
  `.repo/project-objects`.
- Back to 13 for a 1.x fix: `repo init -b android-13.0.0_r84 && repo sync -l` (local, no download) plus
  `apply-patches.sh`, then a full 13 rebuild (no `out/`: a day). The volume can hold only one `out/` at a time.
  This is a known cost of the in-place choice. If space later needs it, `.repo`'s 13 objects can be dropped and
  re-downloaded for a 1.x fix.

### 2. Repository layout: 13 and 16 side by side on `main`

Everything stays on `main`, so Prism, the compat layer and the tools are shared:
- `chroma.conf`/`tools/config.sh`: `CHROMA_ANDROID=13|16` selects the tag (`CHROMA_AOSP_TAG`), the patch folder,
  the lunch target (16 adds the release config), and `PROJECTS` in `apply-patches.sh`. The default stays `13`
  until 16 is released.
- `tools/aosp/patches/` stays Android 13's. Android 16's go in `tools/aosp/patches-16/`, with the same
  `<project-path>.diff` naming. Projects new to the list: `packages/modules/Connectivity` (finally non-empty),
  `frameworks/av` (audio 4.0) and `packages/modules/vndk` (the v28 APEX).
- `tools/aosp/local_manifests/`: a 16-only file that adds `platform/prebuilts/vndk/v28` pinned to
  `android-13.0.0_r84`.
- `device/chroma`: one directory for both versions. Where 13 and 16 differ, it branches on `PLATFORM_VERSION`
  (or on a `CHROMA_ANDROID` make variable) with a comment, and avoids copies. Release files, OTA version and
  serial are shared, so 16's serial is simply higher.
- **Keys:** 16 is signed with the **same release keys as 1.0**. Otherwise the package manager drops apps with shared
  UIDs or changed signatures, and user data would not survive the update. `vendor/chroma/security` is not a
  manifest project, so `repo init` leaves it alone. Before the switch, still compare it with the copy in
  `$CHROMA_KEYS` (`/Volumes/Data/chroma-keys`, which has every key) by `x509` fingerprint, and against the
  certificate in 1.0's `system-release.img`. Key contents are never printed. `sign-release.sh` runs as it did for
  1.0. Keys that only 16's new modules need are made with `make-keys.sh` into the same folder, and the user is
  told. The OTA signing key stays the user's alone.
- Each build records the Android version it was built from (`ro.chroma.android=16`), and the release tools
  refuse to mix them (a 16 system with a 13 boot image, or the reverse, if the starters differ: section 5).

### 3. The Android 16 patch set

Order: boot-critical first, then re-ports, each hunk checked against the reason written in its 13 commit or
comment. A hunk that 16 makes unnecessary is dropped, and the reason is written down.
- **Boot-critical (S1):** Connectivity (NetBpfLoad, BpfHandler, BpfNetMaps), `frameworks/av` audio 4.0,
  `packages/modules/vndk` v28 APEX, `build/make` (`WITH_DEXPREOPT` false), `build/soong` (no packed APEX copies:
  the image size), `system/core` (the init/rootdir hunk re-ported to Android.bp), and `system/sepolicy`
  (genfs/file contexts).
- **Re-ports (S2/S3):** `frameworks/base` (13 files: power/timeout guard, HDMI-CEC, key handling, RuntimeInit,
  bootanimation, RecoverySystemService, TvInputHardwareManager, ActivityClientController…), Bluetooth gd
  (`le_address_manager`, `hci_layer`, `controller_impl`), TvSettings (accounts/daydream), and `cts` only if 16's
  build still needs it.
- Before any framework hunk is re-ported: run `tools/aosp/apicheck.py` with 16's framework against VAVA's patched
  APKs and Prism. New gaps go in `tools/aosp/compat` (the shim dex), not in `frameworks/base`.
- The HIDL shim `libchroma_hidlp9.so` (`gBnConstructorMap`): check 16's `libhidlbase` exports and keep or adapt
  it. The same goes for the `chroma_v28_*` media libraries.

### 4. Product (`chroma_tv_arm.mk` on 16)

- It still inherits `gsi_tv_arm.mk`. `PRODUCT_SHIPPING_API_LEVEL := 28` keeps hwservicemanager.
  `PRODUCT_EXTRA_VNDK_VERSIONS := 28` stays. APEXes stay ext4.
- The release config is the one the chosen tag ships (for example `bp2a`), written in `config.sh`.
- `chroma_slim` (the list of GSI modules we leave out) is re-checked against 16's module names. The system-size
  check sits in the build (`check-release.py`), and the build fails if `system.img` is over the partition.
- S1's product is minimal: the GSI plus `chroma_slim`, VNDK 28, the SMC HALs + shim + `SmcService` +
  `chroma-smc.sh` (fans and thermal), our boot animation, and network ADB (userdebug). No Prism, no VAVA apps yet.

### 5. Boot image and starter

- Same VAVA kernel, same `starter.c` (with the logger: 16 test builds keep `boot-log3`'s behaviour, memory
  `keep-boot-logger-until-boot-works`), same `mkboot.py`. 16's `/init` is handed over the same way (system as
  root, read-only).
- **Rollback guard for user data (new, my call).** 1.0's starter wipes userdata when it finds
  `/cache/chroma/erase.req` (format `chroma-erase 1 real <nonce>`) **[repo]** `tools/bootlog/erase.c`. 16's starter:
  - uses a **different** request name for its own Restore Factory Settings (for example `erase16.req`), and
    ignores `erase.req`;
  - at every start, **before** userdata is ever handed to 16's init, makes sure that a valid `erase.req` sits in
    `/cache/chroma`.

  So 16 never wipes on its own, but if MBOOT's rollback puts 13's boot and system back after 16 has touched
  `/data`, 13's unchanged 1.0 starter wipes userdata before 13's init sees it. The projector then starts at
  Prism's first setup instead of looping. No 1.x bridge release is needed. **[to test]** on the device, in
  dry-run mode first. **Decided by the user on 2026-12-20:** a rollback from 16 to 13 always loses user data,
  and the OTA screen says so before the user installs.
- The boot fallback (`chroma_check`, 5 ids, 3 misses) is unchanged. Its known gap remains: an init failure that
  never reaches `bootcmd` needs the USB stick (`2026-12-12-boot-fallback-design.md`).

### 6. Stages and exit criteria

| Stage | Work | Done when |
|---|---|---|
| S0 Tree | Section 1. `CHROMA_ANDROID` plumbing (section 2). | The 16 tree is synced, `apply-patches.sh --check` passes for `patches-16/` (empty at first), and the space budget holds. |
| S1 First boot | Boot-critical patches, the minimal product (section 4), the 16 starter. Build, then install with `write-system.sh` (the boot image by USB the first time). | `boot_completed`. Live `AT+Temperature` and fan logs from the first seconds. `netbpfload`, `netd` and `system_server` running. Wi-Fi and Ethernet up. Picture on the HDMI and laser path. Audio out. Boot log kept. |
| S2 Hardware glue | `frameworks/base` power/HDMI/keys hunks, Bluetooth hunks, the vendor rc files (`chroma-probe`, `chroma-wifi`), audio policy, key layout, the HIDL shim checks. | Remote over BT, every remote key, HDMI hot-plug and CEC, power off (laser and fans stop first), eye protection, laser and fan control under load (fans not racing). |
| S3 Apps | Prism (built against 16's SDK, same `targetSdk` at first), VAVA apps through `patch-vava-apks.sh` + compat layer, `apicheck.py` clean, ProjectivyInputs, chroma-ota. | Every installed app opens, and real media plays (memory `check-all-installed-apps-work`). No cropped buttons (memory `buttons-never-cropped`). |
| S4 Parity | Go through the README's "What Android 13 changes" and `VAVA-A9-FEATURES.md` item by item. Native-lib check. Help animations re-captured where screens changed. | Every item passes on 16, or the user has accepted the gap. |
| S5 OTA 13 → 16 | Release-mode 16 build (user variant, release keys, `-DHB_SECONDS` logger starter). OTA from a 1.0 projector with real data. Rollback test (forced: three missed starts). | 1.0 → 16 with data kept: apps, sign-ins, Wi-Fi, Prism settings. A forced rollback ends in 13's first setup, not a loop. A 16 → 16 OTA works. |
| S6 Release | USB install file, docs, release notes. Signed `ota.json` (the user signs). | The user's go. |

Between stages the projector goes to standby (memory `standby-when-idle`). Before every first boot of a new 16
image, a known-good 1.0 USB stick (`MstarUpgrade.bin`, all partitions) is ready, because an init failure can't
roll back on its own.

### 7. OTA (13 → 16, data kept)

- Same updater and channel (ota-stable). 16 gets a higher serial, `system` is padded to the exact partition size,
  and `boot` stays ≤ 32 MiB. The release is only published at S6.
- Android upgrades `/data` on 16's first start (package scan, `dex2oat` on the device: a long first start, so the
  boot animation must keep moving). User data is kept (user decision).
- Rollback copies (13's `system` + `boot`) are made as today. Rollback after 16 has started → wipe, as in
  section 5.
- The Prism update screen gets one extra line for a 13 → 16 update. The texts go to the user for approval before
  translation, as for 1.0.

## Risks and stop points

- **S1 netd programs rejected by the 4.9 verifier.** Fallback: load only the programs 4.9 accepts and leave
  per-app traffic accounting off. Stop and bring it to the user if the network itself doesn't work.
- **System image over 1.8 GB.** Fallback: a bigger `chroma_slim` list. Stop if parity needs more than fits.
- **Disk space** runs out during sync or build. Checked at each step (section 1), with the fallbacks listed there.
- **A 16 behaviour change breaks a VAVA app** (a removed API or permission). Fix it in the compat layer. If it
  can't be fixed, the app is replaced (memory `broken-players-replace`) after asking the user.
- **First-start time** with on-device `dex2oat` on 16 may be long. It is measured in S1, and the cooling rules
  apply.

## Left to the builder

- Which exact 16 tag and release config: the newest `android-16.0.0_r*` when S0 starts.
- How each hunk is re-ported, and the order inside a stage.
- Names of new files and variables (`patches-16/`, `CHROMA_ANDROID`, `erase16.req`) where they aren't fixed
  above.
- Test scripts for each stage, reusing `tools/projector-check.sh`, `post-install-check.sh` and
  `native-lib-check.py`.
