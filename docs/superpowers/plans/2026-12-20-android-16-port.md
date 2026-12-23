# Android 16 Port Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Android TV 16 (32-bit, from AOSP source) boots on the VAVA Chroma with VAVA's unchanged kernel 4.9.118
and vendor partition. It then reaches feature parity with Android 13 + Prism 1.0.0 and ships to 1.0 users by OTA,
with their data kept.

**Architecture:** Android 16 replaces 13 in the existing `aosp` Docker volume (13's objects stay in `.repo`). Both
versions live side by side on `main`, and `CHROMA_ANDROID=13|16` picks the tag, the patch folder and the lunch
target. Bring-up goes in stages S0–S6, each ending in a tested state. This plan details S0 and S1 (Tasks 1–9).
S2–S6 (Tasks 10–14) list their work and exit tests. Each gets its own detailed plan once S1 has shown what 16
really needs, because the hunk-by-hunk re-ports can't be written before the 16 source is checked out.

**Tech Stack:** AOSP `android-16.0.0_r*` (newest at S0; `r4` on 2026-12-20), Docker + colima (Rosetta), bash,
Python 3 `unittest` (`tools/tests/`), C (zig cc, `tools/bootlog/`), `repo`.

**Spec:** `docs/superpowers/specs/2026-12-20-android-16-port-design.md` (approved 2026-12-20). Read it first: the
blocker table, with file and line evidence, is there and is not repeated here.

## Global Constraints

- Kernel 4.9.118 arm64 and the vendor partition are never changed. Userspace is 32-bit (`gsi_tv_arm`).
- `system` image ≤ **1,887,436,800 bytes**. `boot` ≤ 32 MiB.
- Never open MBOOT, MPOOL, misc, keys, factory or calibration partitions. One device user at a time
  (`tools/device-lock.sh`). Hardware rules: memory `hardware-safety-fan-thermal` and `cool-down-before-mboot-restart`.
- Every job over about 10 s runs in a Terminal tab with a one-line, width-fitted `%` progress bar, never as a
  hidden background job. There is one Docker job at a time.
- VAVA API gaps go in the compat layer (`tools/aosp/compat`), not in `frameworks/base`. Every Android patch hunk
  carries a comment with its reason.
- 16 is signed with **the same release keys as 1.0**. Key contents are never printed. The OTA private key is the
  user's alone.
- 16 test boot images keep the boot logger starter. `-DNO_LOG` never ships.
- `CHROMA_ANDROID` defaults to `13` until the 16 release (S6).
- Docs: no eShare/WPS mentions, and no "VAVA stays" framing.
- Questions to the user only through AskUserQuestion cards, one at a time.

## Review Focus

1. **`CHROMA_ANDROID` doesn't match the tree** (13 selected on a 16 checkout, or the reverse): the build, the patch
   application and the release tools must refuse it with a clear message, never apply 13's patches to 16. Pinned
   in Task 1 (`test_tree_mismatch_refused`).
2. **The disk fills during the sync or the build**: the job stops at the gate (under 20 GB free on `Data`) before
   colima's disk is full. A full VM disk can corrupt the volume. Pinned in Task 3 (`test_space_gate_stops`).
3. **The rollback guard on an odd cache** (cache not mountable, `/cache/chroma` missing, a stale or malformed
   `erase.req` already there): 16's starter must never wipe by itself and never block the boot. A malformed guard
   is replaced with a valid one. Pinned in Task 8.
4. **16's `chroma-ota` deletes the guard**: 1.0's helper `unlinkat(c, "erase.req")` (`chroma-ota.c:2475`) cleans
   up erase files. The 16 build must use `erase16.*` names everywhere. Pinned in Task 8
   (`test_a16_helper_never_touches_erase_req`).
5. **Mixed images**: a 16 system with a 13 boot image, or the reverse (the starters differ), packed into a USB
   install or an OTA. The pack tools refuse. Pinned in Task 7 (`test_pack_refuses_mixed_android`).

---

### Task 1: `CHROMA_ANDROID` selector

**Files:**
- Modify: `tools/config.sh` (build machine section), `tools/aosp/apply-patches.sh`, `tools/aosp/build.sh`,
  `tools/aosp/setup.sh`, `chroma.conf.example`
- Create: `tools/aosp/patches-16/` (empty `.gitkeep`)
- Test: `tools/tests/test_android_select.py`

**Interfaces:**
- Produces, from `config.sh`:
  - `CHROMA_ANDROID` (`13` default, or `16`);
  - `CHROMA_AOSP_TAG` (13: `android-13.0.0_r84`; 16: `${CHROMA_AOSP_TAG16:-android-16.0.0_r4}`);
  - `CHROMA_PATCH_DIR` (`tools/aosp/patches` or `tools/aosp/patches-16`);
  - `CHROMA_LUNCH` (13: `chroma_tv_arm-$VARIANT`; 16: `chroma_tv_arm-$CHROMA_RELEASE16-$VARIANT`, with
    `CHROMA_RELEASE16` the release config of the tag, set in S0);
  - `CHROMA_PROJECTS` (13: today's list; 16: today's list + `frameworks/av packages/modules/vndk`).
- Produces a shell function `chroma_tree_check`. It reads `repo info platform/manifest` ("Manifest branch") in
  the volume and exits 1 with "tree is <tag>, CHROMA_ANDROID=<n> wants <tag>" when they differ.
  `apply-patches.sh` (every mode) and `build.sh` call it first.

- [ ] **Step 1: Write the failing tests** in `tools/tests/test_android_select.py`. They source `config.sh` in
  `sh` with a temp `chroma.conf` and print the variables.
  - `test_default_is_13`: `CHROMA_AOSP_TAG == "android-13.0.0_r84"`, and `CHROMA_PATCH_DIR` ends in
    `tools/aosp/patches`.
  - `test_16_selects_tag_patches_projects`: `CHROMA_ANDROID=16` gives tag `android-16.0.0_r4`, a dir ending in
    `patches-16`, and `frameworks/av` and `packages/modules/vndk` in `CHROMA_PROJECTS`.
  - `test_tree_mismatch_refused`: `chroma_tree_check`, with a fake `docker` on PATH that prints
    `Manifest branch: refs/tags/android-13.0.0_r84`, exits 1 under `CHROMA_ANDROID=16` and 0 under 13. The
    message names both tags.
- [ ] **Step 2: Run them and confirm they fail:** `python3 -m unittest tools/tests/test_android_select.py -v`
  shows 3 failures.
- [ ] **Step 3: Implement.** Put the variables in `config.sh` and export them, plus `chroma_tree_check`.
  `apply-patches.sh` uses `CHROMA_PATCH_DIR`/`CHROMA_PROJECTS` instead of its hard-coded `PROJECTS` and
  `patches/`. `build.sh` uses `lunch $CHROMA_LUNCH`. `setup.sh` passes `$CHROMA_AOSP_TAG` (already does). Add a
  commented `CHROMA_ANDROID=13` line to `chroma.conf.example`.
- [ ] **Step 4: Run the tests and the existing suite:**
  `python3 -m unittest discover -s tools/tests -p 'test_*.py'` passes (13 behaviour unchanged).
- [ ] **Step 5: Commit:** "Android 16: CHROMA_ANDROID selects tag, patches and lunch target".

### Task 2: Pre-switch checks (keys, patches, what to keep)

**Files:**
- Create: `tools/aosp/check-keys.sh`
- Test: `tools/tests/test_check_keys.py`

**Interfaces:**
- Produces `tools/aosp/check-keys.sh [system.img]`. It compares the SHA-256 fingerprints of every `*.x509.pem` in
  the volume's `vendor/chroma/security` with `$CHROMA_KEYS`, and the platform certificate inside
  `system.img`'s `framework/framework-res.apk` (default `$CHROMA_IMAGES/system-release.img`) with
  `platform.x509.pem`. It prints only `<name> same|DIFFERENT|missing` lines and `KEYS OK` / `KEYS DIFFER`.
  Exit 0 only if everything is the same. It never reads a `.pk8` and never prints a certificate.

- [ ] **Step 1: Write the failing tests:** in temp folders, make throwaway certificates with `openssl req -x509`
  and set `CHROMA_KEYS` and a fake volume path (`CHROMA_KEYS_TREE` override, for tests only).
  - `test_same_keys_ok` → `KEYS OK`, exit 0.
  - `test_one_differs` → the `platform DIFFERENT` line, exit 1.
  - `test_never_prints_pem`: the output has no `BEGIN`.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement** with `openssl x509 -noout -fingerprint -sha256`. The volume copy is read through
  `docker run … cat` (one short Docker call; the certificates are public halves). The image certificate is read
  with `debugfs -R 'dump …'` (e2fsprogs, as in `tools/check-stale-apps.py`) plus `unzip -p … META-INF/*.RSA |
  openssl pkcs7 -print_certs`.
- [ ] **Step 4: Run the tests, then run it for real:** `sh tools/aosp/check-keys.sh` prints `KEYS OK`. If it
  doesn't, stop and ask the user.
- [ ] **Step 5: Bring the patches up to date:** `sh tools/aosp/apply-patches.sh --check` prints "source tree holds
  every patch". Then run `--export`, and `git diff --stat tools/aosp/patches` must show no change (anything else:
  stop, commit 13's changes first).
- [ ] **Step 6: Make the list of what to keep from `out/`:**
  `docker run … ls /aosp/out/target/product/generic/*.zip /aosp/out/dist 2>/dev/null` and
  `ls $CHROMA_DATA/atv13`. The 1.0 release images (`system-release*.img`, `.sha256`, `build.prop`) must already
  be in `$CHROMA_DATA/atv13`. Copy any signed target-files zip of 1.0 into `$CHROMA_DATA/atv13/` (in a Terminal
  tab with a bar if it is over about 10 s).
- [ ] **Step 7: Commit:** "Android 16: check-keys.sh (fingerprints only)".

### Task 3: Tree switch script with space gates

**Files:**
- Create: `tools/aosp/switch-tree.sh`
- Modify: `tools/aosp/sync.sh` (a space gate between tries), `tools/watch-build.sh` (call the gate every minute)
- Create: `tools/aosp/space-gate.sh` (sourced)
- Test: `tools/tests/test_space_gate.py`

**Interfaces:**
- Produces, from `space-gate.sh`:
  - `chroma_space_gate <min_free_gb>`: reads `df -k` of the folder that holds `CHROMA_VM_DIR`. Exit 0, or exit 1
    with "SPACE STOP: <n> GB free on <mount>, need <min>". Default minimum: `CHROMA_MIN_FREE_GB=20`.
  - `chroma_space_report`: one line with the volume's used/size (`docker run … df -h /aosp`) and the VM disk's
    `du -sh`.
- Produces `tools/aosp/switch-tree.sh 16|13 [--yes]`:
  1. runs `chroma_tree_check` for the current tree and `apply-patches.sh --check`;
  2. asks for `--yes` before deleting `out/`, and prints its size;
  3. `rm -rf /aosp/out`, then `fstrim -v /aosp` in the VM (`colima ssh -p $CHROMA_VM_PROFILE -- sudo fstrim -av`);
  4. `chroma_space_report`;
  5. `repo init -b $tag` with `setup.sh`'s flags;
  6. `sync.sh` (16: plus `local_manifests/chroma-vndk28.xml` from Task 4);
  7. `apply-patches.sh`.
  It shows one progress line throughout (steps 1–7 as a percentage, `repo sync`'s own percentage during
  step 6), redrawn with `\r\033[K` and fitted to `tput cols`. Back to 13: the same script with `13`, and step 6
  becomes `repo sync -l` (local) first, the network only for what is missing.

- [ ] **Step 1: Write the failing tests:**
  - `test_space_gate_stops`: a fake `df` on PATH reports 19 GB free, so exit 1 and "SPACE STOP" in the output.
  - `test_space_gate_passes`: 25 GB free gives exit 0.
  - `test_switch_needs_yes`: with fake `docker`/`colima` on PATH that log their arguments,
    `switch-tree.sh 16` without `--yes` exits 1, and the log has no `rm -rf`.
  - `test_switch_order`: with `--yes`, the logged order is tree check, then `rm -rf /aosp/out`, then `fstrim`,
    then `repo init -b android-16.0.0_r4`, then `repo sync`, then `git apply`.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement** `space-gate.sh` and `switch-tree.sh`. In `sync.sh`, call `chroma_space_gate` before
  each try. In `watch-build.sh`, call it once a minute and kill the build container
  (`docker rm -f chroma-build`) on a stop.
- [ ] **Step 4: Run the tests:** all pass, and the whole suite stays green.
- [ ] **Step 5: Commit:** "Android 16: switch-tree.sh with space gates".

### Task 4: VNDK 28 on Android 16

**Files:**
- Create: `tools/aosp/local_manifests/chroma-vndk28.xml` (16 only)
- Create: `tools/aosp/patches-16/packages-modules-vndk.diff`

**Interfaces:**
- Produces the `prebuilts/vndk/v28` project at `revision="refs/tags/android-13.0.0_r84"`
  (`name="platform/prebuilts/vndk/v28"`, `clone-depth="1"`), and the `com.android.vndk.v28` APEX module in
  `packages/modules/vndk/apex/Android.bp`. The block, `apex_manifest.v28.json` (or the A13 equivalent) and its key
  are copied from A13's `packages/modules/vndk/apex` (A13 `Android.bp:135`).

- [ ] **Step 1: Write the manifest file.** `switch-tree.sh 16` copies it into `/aosp/.repo/local_manifests/`
  next to `chroma-remove.xml`.
- [ ] **Step 2: Run `switch-tree.sh 16 --yes`** in a Terminal tab (this is S0: the real switch). The user has
  approved the design, but confirm the `out/` deletion once more with a question card before running. Expected
  end: "PATCHES DONE", and `chroma_space_report` within the design's budget (volume ≤ about 200 GB before
  `out/`).
- [ ] **Step 3: Re-add the v28 APEX:** copy the A13 block into the 16 `Android.bp`, then
  `apply-patches.sh --export` to make `patches-16/packages-modules-vndk.diff`.
- [ ] **Step 4: Check it builds:** in the build container, `m com.android.vndk.v28` succeeds. A
  "VNDK version 28 not found" error means the prebuilt path is wrong: fix it, don't work around it.
- [ ] **Step 5: Commit:** "Android 16: VNDK 28 prebuilts and APEX".

### Task 5: Connectivity on kernel 4.9

**Files:**
- Create: `tools/aosp/patches-16/packages-modules-Connectivity.diff`
- Test: `tools/tests/test_patches16_connectivity.py` (a static check of the diff)

**Interfaces:**
- Changes in the 16 tree (evidence in the spec's table):
  - `bpf/loader/NetBpfLoad.cpp`: the `return 4/5/6` kernel minimums removed; the `bpf_jit_kallsyms` write only when
    `isAtLeastKernelVersion(4, 13, 0)`; `bpfGetNextProgId` only on 4.14+.
  - `bpf/netd/BpfHandler.cpp`: the three version checks removed.
  - `BpfNetMaps.java` / the loader's `sanitizeMapType()`: LPM_TRIE becomes HASH below 4.14.
  Each hunk carries the comment `// chroma: VAVA Chroma kernel 4.9.118 (no upgrade possible), see docs/superpowers/specs/2026-12-20-android-16-port-design.md`.

- [ ] **Step 1: Write the failing test.** `test_kernel_minimums_removed` reads the diff and asserts that it
  removes lines with `isAtLeastKernelVersion(4, 14` and `(4, 19` and `(5, 4` in both `NetBpfLoad.cpp` and
  `BpfHandler.cpp`, that it touches `bpf_jit_kallsyms` and `LPM_TRIE`, and that every hunk adds a `chroma:`
  comment.
- [ ] **Step 2: Run it and confirm it fails** (the diff doesn't exist yet).
- [ ] **Step 3: Make the changes in the volume, then run `apply-patches.sh --export`.** Read the real 16 source
  first: line numbers move between tags.
- [ ] **Step 4: Build the modules:** `m netbpfload libnetd_updatable com.android.tethering` succeeds. The test
  passes.
- [ ] **Step 5: Commit:** "Android 16: Connectivity accepts kernel 4.9".

### Task 6: Audio HAL 4.0 client

**Files:**
- Create: `tools/aosp/patches-16/frameworks-av.diff`
- Possibly: `frameworks/base` `AudioHalVersionInfo.java`, in `patches-16/frameworks-base.diff`

**Interfaces:**
- Produces `libaudiohal@4.0` (a copy of the `@6.0` module block in `media/libaudiohal/impl/Android.bp`, with
  `-DMAJOR_VERSION=4 -DMINOR_VERSION=0` and the 4.0 HIDL libraries), a `{HIDL, 4, 0}` entry at the end of
  `sAudioHALVersions` in `FactoryHal.cpp`, `libaudiohal@4.0` in `libaudiohal`'s `required`, and 4.0 in
  `AudioHalVersionInfo.java`.

- [ ] **Step 1: Build `libaudiohal@4.0` alone:** `m libaudiohal@4.0`. Fix any compile error in the
  `#if MAJOR_VERSION == 4` paths with the smallest change, and comment each with `chroma:`.
- [ ] **Step 2: Build `audioserver`.** It succeeds, and `out/…/system/lib/libaudiohal@4.0.so` exists.
- [ ] **Step 3: Export the diffs and commit:** "Android 16: audio HAL 4.0 client (VAVA's audio HAL)".

### Task 7: Product, size gate, image tagging

**Files:**
- Modify: `tools/aosp/device/chroma/chroma_tv_arm.mk`, `tools/aosp/device/chroma/Android.mk` (`chroma_slim` list),
  `tools/aosp/build.sh` (the size gate), `tools/pack-usb.py` and `tools/make-ota-release.py` (the mixed check),
  `tools/aosp/check-release.py`
- Modify: `tools/aosp/patches-16/build-make.diff`, `build-soong.diff`, `system-core.diff`, `system-sepolicy.diff`
  (the boot-critical 13 hunks re-ported: `WITH_DEXPREOPT` false, no packed APEX copies, the init/rootdir hunk now in
  `rootdir/Android.bp`, genfs/file contexts)
- Test: `tools/tests/test_slim_image.py` (extend), `tools/tests/test_android_mix.py`

**Interfaces:**
- When 16 is selected (`ifeq ($(CHROMA_ANDROID),16)`, passed by `build.sh` as an environment variable),
  `chroma_tv_arm.mk` sets:
  - `PRODUCT_SHIPPING_API_LEVEL := 28`;
  - `PRODUCT_SYSTEM_PROPERTIES += ro.chroma.android=16` (13 builds: `ro.chroma.android=13`);
  - the S1 product: the GSI, `chroma_slim`, VNDK 28, the SMC block (unchanged list), the boot animation and the
    OTA prebuilts. Prism and the VAVA apps are behind `CHROMA_S1_MINIMAL=1` (default on for 16 until Task 11).
- `build.sh` fails with "BUILD FAILED: system.img is <n> bytes, over 1887436800" when the image is too big.
- The pack tools read `ro.chroma.android` from `system.img`'s `build.prop`, and the starter's version from a
  `chroma-android=<n>` string the starter embeds (Task 8). They refuse with "mixed Android versions: system <a>,
  boot <b>".

- [ ] **Step 1: Write the failing tests:**
  - `test_pack_refuses_mixed_android`: a fake 16 `build.prop` with a 13 starter, so `pack-usb.py` exits non-zero
    with "mixed Android versions".
  - `test_size_gate`: run `build.sh`'s size check function on a 1,887,436,801-byte sparse file and confirm it
    fails.
  - Extend `test_slim_image.py`: every name in `chroma_slim` exists in the module list of the tree it is built
    for (fed by a listing file made once in S0, `tools/aosp/module-names-16.txt`).
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement.** For `chroma_slim`, drop the names 16 no longer has and note each one in
  `Android.mk`'s comment.
- [ ] **Step 4: Run the tests, then the first full build:** `CHROMA_ANDROID=16 sh tools/build-and-watch.sh a16-s1a`
  in a Terminal tab. On a real error, fix it and rebuild (memory `watch-jobs-fix-failures-yourself`). Record the
  image size.
- [ ] **Step 5: Commit:** "Android 16: S1 product, size gate, mixed-image check".

### Task 8: 16 starter with the rollback guard

**Files:**
- Modify: `tools/bootlog/erase.c`, `tools/bootlog/starter.c`, `tools/bootlog/build-boot-release.sh`,
  `tools/ota/chroma-ota.c`, `tools/ota/build-chroma-ota.sh`, the Makefile/recipe that builds `boot-log3.img`
- Test: `tools/tests/test_erase_starter.py` (extend), `tools/tests/test_chroma_ota.py` (extend)

**Interfaces:**
- Compile flag `-DCHROMA_ANDROID=16` (default 13). With it:
  - `erase.c`'s request file is `erase16.req`, and so are its state, result and failed names (`erase16.*`).
    `erase.req` is never read as a request.
  - A new `void erase_guard_for_13(void)` in `erase.c`, called by `erase_boot_step()` after cache is mounted and
    before it is unmounted (so always before userdata reaches Android's init). If `/cache/chroma/erase.req` is
    missing or not the exact format `chroma-erase 1 real <32 lowercase hex>\n`, it writes one atomically
    (`.erase.req.tmp`, `fsync`, `rename`) as root 0600, with a nonce from `/dev/urandom`. A valid one is left
    as it is. If cache isn't usable, it does nothing and the boot goes on.
  - The starter embeds the string `chroma-android=16` (Task 7 reads it).
  - `chroma-ota` built with `-DCHROMA_ANDROID=16` uses `erase16.*` for every erase file and never names
    `erase.req`.
- 13 builds are unchanged byte for byte. The existing tests prove it.

- [ ] **Step 1: Write the failing tests** (host build with `-DHOST_TEST -DCHROMA_ANDROID=16`, in the existing
  fake root):
  - `test_a16_writes_guard_when_missing`: no `erase.req` at start; afterwards `erase.req` matches the format,
    mode 0600, and userdata is untouched.
  - `test_a16_ignores_erase_req_as_request`: a valid `erase.req` with `real`; userdata is untouched and
    `erase.req` is unchanged.
  - `test_a16_replaces_malformed_guard`: `erase.req` holds `garbage`, and afterwards it is valid.
  - `test_a16_honours_erase16_req`: a valid `erase16.req` runs the existing erase path (reuse the 13 erase test's
    assertions).
  - `test_a16_cache_unusable_boots`: cache can't be mounted; it hands over with no guard and no standby.
  - `test_13_build_unchanged`: the 13 host binary does not write `erase.req` when none exists.
  - In `test_chroma_ota.py`: `test_a16_helper_never_touches_erase_req`. Build the helper with the flag,
    `strings` holds no `erase.req` (only `erase16.req`), and its erase command writes `erase16.req`.
- [ ] **Step 2: Run them and confirm they fail.**
- [ ] **Step 3: Implement** behind `#if CHROMA_ANDROID == 16`, keeping 13 paths identical.
- [ ] **Step 4: Run `test_erase_starter.py` and `test_chroma_ota.py` and confirm they pass.** Then build
  `boot-log3`'s 16 variant (`boot-a16-log.img`) and confirm `strings` shows `chroma-android=16`.
- [ ] **Step 5: Commit:** "Android 16 starter: erase16 requests and the rollback guard for 13".

### Task 9: S1 first boot on the projector

**Files:**
- Create: `docs/superpowers/plans/notes/2026-12-a16-s1-log.md` (what happened at each boot, kept short)

**Interfaces:**
- Consumes: `system-a16-s1a.img` (Task 7) and `boot-a16-log.img` (Task 8).

- [ ] **Step 1: Prepare the way back.** A 1.0 USB stick (`MstarUpgrade.bin`, all partitions, made with
  `tools/copy-to-usb.sh` from the 1.0 release files) is ready and checked. Tell the user it must stay at hand.
  An init failure can't roll back by itself.
- [ ] **Step 2: Take the device:** `sh tools/device-lock.sh` acquire. Wake the projector by voice (memory
  `voice-wake-ok-google`). The first 16 install goes by USB stick (system + our boot): `tools/pack-usb.py` with
  the two images, then the power-button install (memory `usb-install-power-button`).
- [ ] **Step 3: Watch the boot:** `sh tools/watch-boot.sh` in a Terminal tab, plus `tools/watch-fans.py`. Stop
  and power off if the fans race or `AT+Temperature` logs don't appear within the time 13 needs. Use `adb
  screencap` first and the camera only if the screen capture is black (memory `camera-check-every-step`).
- [ ] **Step 4: Check the S1 exit list** and record each in the log:
  - `getprop sys.boot_completed` = 1;
  - `netbpfload` exited 0, and `netd` and `system_server` are running;
  - Wi-Fi or Ethernet has an IP;
  - a picture via HDMI and laser;
  - `tinyplay` or a tone through audioserver is heard (or `dumpsys media.audio_flinger` shows the 4.0 HAL
    loaded);
  - fan logs live from the first seconds;
  - the first-start time.
- [ ] **Step 5: Test the rollback guard on the device:** `/cache/chroma/erase.req` exists and is valid. Leave it
  in place: it is a dry fact here, since 13 isn't on the device.
- [ ] **Step 6: On failure:** read `/cache/chroma-boot.log` (by USB back to 1.0 if needed, then cache is read
  through adb). Compare with the last working 13 boot log (memory `no-guessing-compare-working-run`), fix,
  rebuild, and boot again. Two verifier rejections of `netd` programs: apply the spec's fallback (load only what
  4.9 accepts) and tell the user.
- [ ] **Step 7: Release the device** (put it in standby, then release the lock) and commit the log: "Android 16:
  S1 first boot".

### Task 10: S2 hardware glue (detailed plan written after Task 9)

Work: re-port the `frameworks/base` hunks for power and the timeout guard (`PowerManagerService`), HDMI-CEC
(`HdmiCecController`, `HdmiCecLocalDeviceTv`), keys (`PhoneWindowManager`), `TvInputHardwareManager`,
`BatteryService`, `RecoverySystemService`, `ActivityManagerService` and `ActivityClientController`. Also re-port
Bluetooth gd (`le_address_manager`, `hci_layer`, `controller_impl` instead of `controller.cc`), check
`libchroma_hidlp9.so` against 16's `libhidlbase` exports (`nm -D`), and add the vendor rc files, audio policy and
key layout.

Exit tests: the S2 row of the spec (remote over BT, every remote key, HDMI hot-plug and CEC, power off stopping
the laser and fans first, eye protection, fan and laser control under load). The existing host tests
(`test_power_rules.py`, `test_cec_standby.py`, `test_remote_check.py`, `test_smc_interface.py`) pass against the
16 patch set.

- [ ] Write `docs/superpowers/plans/2026-12-xx-android-16-s2.md` from what Task 9 showed, then run it.

### Task 11: S3 apps (detailed plan after Task 10)

Work: `CHROMA_S1_MINIMAL=0`. Run `tools/aosp/apicheck.py` with 16's framework against VAVA's patched APKs and
Prism; new gaps go in `tools/aosp/compat`. Build Prism against 16's SDK with the same `targetSdk`.
`patch-vava-apks.sh` must work unchanged; apply the source-search patch from the shared notes if it hasn't landed
yet.

Exit tests: `tools/native-lib-check.py` is clean, every installed app opens, and real media plays.
`test_prism_no_crop.py` passes, and the "cropped button" log line is absent.

- [ ] Write the S3 plan, then run it.

### Task 12: S4 parity

Work: go through the README's "What Android 13 changes" and `tools/aosp/VAVA-A9-FEATURES.md` one item at a time,
on device. Re-capture the Help animations whose screens changed (`tools/help-anims/capture.sh`).

Exit: a checklist file with every item passed, or a gap the user accepted on a question card.

- [ ] Write the S4 checklist plan, then run it.

### Task 13: S5 OTA 13 → 16 (detailed plan after Task 12)

Work:
- A user-variant build, `sign-release.sh` with 1.0's keys (`check-keys.sh` → `KEYS OK` first), and the 16
  release boot image (`-DHB_SECONDS=180` logger starter with `-DCHROMA_ANDROID=16`).
- `make-ota-release.py` with a higher serial.
- A local OTA test with `ota-adb-sim.sh` / the sim key.
- The extra Prism update-screen line for 13 → 16 ("a later return to Android 13 erases your data"), drafted in
  English for the user's approval before translation.

Device test: put 1.0 back by USB, then set up test data (two apps installed, Wi-Fi, Prism settings changed, a
sign-in in an app). OTA to 16: the data must survive. Force a rollback (three missed starts, e.g. a test-only
16 build that never completes boot): 13's starter must wipe, and the projector must start at Prism's first setup.
Also test a 16 → 16 OTA.

- [ ] Run the S5 plan (`2026-12-23-s5-ota-13-to-16.md`). The user signs `ota.json`.

### Task 14: S6 release

Work: USB install file and stick guides (16 notes), README ("What Android 16 changes"), release notes. Set
`CHROMA_ANDROID=16` as the default. Make the GitHub release with the user's signed `ota.json`, and only on the
user's go.

- [ ] Write the S6 checklist, then run it.
