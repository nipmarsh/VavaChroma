# Porting ledger: new Android on VAVA's kernel 4.9.118 and Android 9 drivers

One row for every place where Android expects more than VAVA's kernel or drivers give. Read this **before** starting
the next Android version, and add a row in the same commit as each new fix (`tools/tests/test_porting_ledger.py`
fails when a patch or an Android 16 init file has no row).

Fixed facts: kernel 4.9.118 arm64 (config: `tools/aosp/kernel/vava-4.9.118.config`), 32-bit Android 9 vendor
(API/VNDK 28, HIDL HALs), SELinux permissive. No kernel source, 32 closed drivers locked to 4.9.118: Android adapts,
the kernel doesn't. VAVA's kernel itself is unpatched.

Status: **device** = seen working on the projector; **built** = in the image, not proven there; **todo** = known, not done.

## Kernel 4.9 gaps

| # | What Android expects | What VAVA has, and what breaks | 13 | 16 | Status on 16 |
|---|---|---|---|---|---|
| K1 | `MADV_WIPEONFORK` (4.14) in arc4random | EINVAL: every process aborts, init too (panic at 3.8 s) | not needed | `bionic.diff`: fork detection by pid | device (start 4) |
| K2 | blkio, cpuset and memory cgroups | Not in the kernel. 16 stops the cgroup setup at the first missing one; init reboots at 7 s | 13 only warned | `system-core.diff` (`cgroup_map_write.cpp`): warn and go on | device (start 5) |
| K3 | Kernel 4.14 / 4.19 / 5.4 / 5.10 minimums in NetBpfLoad and netd | Loader exits, boot loop | no such minimums | `packages-modules-Connectivity.diff`: minimums removed | device (start 15: `netd.o` loads) |
| K4 | LPM_TRIE bpf maps | Missing | not needed | same diff: HASH below 4.14 | built |
| K5 | `CONFIG_BPF_JIT`, `bpf_jit_kallsyms` (4.13) | Not in the kernel: the writes fail | not needed | same diff: writes skipped | device (start 15) |
| K6 | gpuMem, gpuWork, timeInState, fuseMedia bpf programs | Do not load. `gpuservice` aborts in `GpuWork::initialize` (starts 14-16) | not checked | none | **todo**: check that it does not block the start |
| K7 | iptables CONNMARK rules (netd's strict controller) | iptables says "not supported, missing kernel module?", but VAVA's config has `NETFILTER_XT_*CONNMARK=y`: cause unknown | not checked | none | seen, start 16; effect unknown |
| K8 | `/metadata` for aconfig storage | No such partition: aconfigd cannot write its flag files | no aconfig in 13 | none | seen, start 16; effect unknown |
| K9 | EROFS APEXes, `LOOP_CONFIGURE` | Not in 4.9 | ext4 | keep APEXes ext4; apexd falls back by itself | device |

## Android 9 driver (vendor) gaps

| # | What Android expects | What VAVA has, and what breaks | 13 | 16 | Status on 16 |
|---|---|---|---|---|---|
| V1 | GPU driver named after `ro.hardware.egl` or `ro.board.platform` | `libGLES_mali.so`, but the platform is `m7642` and no name is set. surfaceflinger aborts in a loop | **Same mismatch, hidden**: 13 loads any `libGLES_*.so`. Never written down, so found again on 16 | `ro.hardware.egl=mali` in `chroma_tv_arm.mk` | built (s1j) |
| V2 | A short start before `class main` | VAVA's TV firmware (`dtv-svc`, class main) must start early: power is cut at 58 s. 16's odsign compiles ~40 s first | odsign exits in 23 ms | `chroma-a16-odsign.rc` | device (start 14) |
| V3 | VNDK 28 APEX and snapshot | Dropped after 13; VAVA's drivers need it | in the tree | `packages-modules-vndk.diff`, `prebuilts-vndk-v28.diff`, local manifest | device (HALs start) |
| V4 | Audio HAL 6.0 or newer | VAVA's is 4.0: no sound | still supported | `frameworks-av.diff`, `frameworks-base.diff` (`AudioHalVersionInfo`) | built |
| V5 | SELinux mapping for the vendor's version | 28.0 mapping dropped; two genfs rules clash with the vendor | `system-sepolicy.diff` (genfs) | `system-sepolicy.diff` (genfs and the 28.0 mapping) | device (policy loads) |
| V6 | Enforcing SELinux in user builds | VAVA boots permissive | `system-core.diff` | `system-core.diff` | built |
| V7 | `/factory` mount point | VAVA's factory HAL needs it | `system-core.diff` | `system-core.diff` (`create_root_structure.mk`) | built |
| V8 | hwservicemanager, installed only up to API 34 | Every VAVA HAL is HIDL | present | `PRODUCT_SHIPPING_API_LEVEL := 28` | device |
| V9 | Bluetooth controller that follows the spec | MediaTek's refuses the LE event mask, has no LE privacy mode and sends stray answers: Bluetooth restarts in a loop, the remote drops | `packages-modules-Bluetooth.diff` | not ported | **todo**, before the remote is tested |
| V10 | `/dev/mik/NAME` device names | On 16 the nodes are `/dev/mik!NAME`: `chroma-probe.rc`'s chown and links do nothing | works | none | **todo** |
| V11 | `__aeabi_uidiv@LIBC` for `AIPQService` | Cannot link, exits 1 | fails too | none | same as 13, left alone |

## Build machine only (not the kernel)

`build-make.diff`, `build-soong.diff` (dex2oat and clang-tidy under Rosetta), `cts.diff`, `test-mlts-benchmark.diff`,
`test-vts-testcase-hal.diff`, `device-generic-trusty.diff`, `trusty-vendor-google-aosp.diff` (projects left out of the
checkout), `packages-modules-Nfc.diff` (signing key). `chroma-a16-logkmsg.rc` is bring-up only: remove it once 16 boots.

## Next Android version: check these before the first build

1. Walk both tables: does each patch still apply, and is the code it changes still where it was?
2. **Look for fallbacks we rely on without a patch** (V1, K2 and V2 worked on 13 by luck). For each one, read the new
   code and set the value explicitly.
3. New kernel minimums: search for `isAtLeastKernelVersion`, `KVER(`, `kernelVersion` in `packages/modules`,
   `system/bpf`, `system/netd`, `system/core`, `bionic`.
4. Compare every `LOG(FATAL)`, `LOG_ALWAYS_FATAL`, `abort` and `reboot_on_failure` that is new since the last version in
   `init`, `libprocessgroup`, `apexd`, `libEGL`, `surfaceflinger`, `netd`.
5. HAL versions dropped (audio, VNDK, gralloc 2, composer 2.x, keymaster 3, gatekeeper 1.0, health 2.0, Bluetooth 1.0).
6. Keep a log of a good start of the current version (`tools/bootlog`, `CHROMA_USB_LOG=1`) to compare with.
7. Put the error recorder (`chroma-a16-logkmsg.rc`) in the **first** image, not the fourteenth.
