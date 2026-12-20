# Release Build Gaps Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close the gaps between the release-build design and what exists: a repeatable, checked path from the AOSP `user` build to a public Android 13 release (signed system image, our boot image, install file, zip, checksums), with the "check before release" list run on a real stick install.

**Architecture:** The security parts of the design are already built (user variant, release keys, ADB off, update guards, SELinux, release stick). What is missing is glue: one script that produces the release files from the signed image, a static audit that fails on any release-rule regression, a scripted recipe for `boot-release.img`, and the device acceptance run. No change to the framework patch or the start script is planned unless the audit or the device run finds a fault.

**Tech Stack:** Python 3 `unittest` (`tools/tests/`), shell, `tools/pack-usb.py`, `tools/mstar-pack.py`, `tools/aosp/sign-release.sh`, `tools/bootlog/mkboot.py` + `starter.c` (`-DNO_LOG`), `tools/projector-check.sh`.

**Spec:** `docs/superpowers/specs/2026-12-14-release-build-design.md`. Gap table: `.superpowers/sdd/night-1217/release-gap-report.md`.

## Global Constraints

- Never open, read, print, copy or publish key material: `vendor/chroma/security`, `/Volumes/Data/chroma-keys`, `build/toolbox.keystore`. Scripts here may only test that a path is *referenced* (the string `vendor/chroma/security/releasekey` in `chroma_tv_arm.mk`).
- Nothing per-device or per-user in any image or release file: no `adb_keys`, `WifiConfigStore.xml`, serials, MACs, IPs, backups, keybin/tvcertificate/factory dumps, eShare licence string, Alexa/Zeasn ids.
- Release builds: ADB off after setup (`ro.debuggable=0`, no network ADB, no `su`); test builds keep network ADB. The release always writes our own boot image (VAVA's stock boot cannot start A13) and `--disarm` (no automatic fallback).
- Never write MBOOT/MPOOL/keys/factory/calibration. The way back to Android 9 is the user's own backup stick.
- Aptoide and Projectivy stay optional downloads (not in the image). Our texts never mention eShare or WPS.
- OTA is NOT part of this plan (only the D3 link to its update screen depends on it) (designed later; `docs/superpowers/specs/2026-12-14-ota-research-notes.md`). Do not touch the OAD cleanup in `chroma-probe.sh`.
- Long jobs (docker, pack, copy) in a Terminal tab with a one-line progress bar. One docker job at a time. No commits unless the user asks.
- Test installs of a release image only with the user present; fans and live `AT+Temperature` lines checked after boot.

## Decisions (all decided by the user 2026-12-16)

- D1 (Task 3): **REVERSED by the user 2026-12-17 13:53** ("I do not care about shipping the kernel, so do it"): the public zip ships `boot-release.img` + `docs/release/NOTICE`; `make-release-a13.sh` defaults to it since 2026-12-19, `--no-kernel` only for the parked `docs/superpowers/specs/2026-12-19-on-device-boot-build-design.md`. Superseded text: **Decided by the user 2026-12-17:** no kernel in the zip; the Toolbox builds the boot image on the projector from the user's own boot partition (follow-up design). `tools/make-release-a13.sh` therefore defaults to system only with `docs/release/NOTICE.no-kernel`; `--with-kernel` (boot-release.img + `docs/release/NOTICE`) stays for tests and private use.
- D2 (Task 4): **Decided by the user 2026-12-16:** the file is `chroma-android13-1.0.0.zip` (semantic versioning, `MAJOR.MINOR.PATCH`) plus `SHA256SUMS`; the zip carries the Toolbox APK.
- D3 (Task 5): **Decided by the user 2026-12-16:** VAVA's "System update" entry opens our Prism Software update screen. It depends on the OTA work (`docs/superpowers/specs/2026-12-17-ota-github-design-draft.md`); until that screen exists the entry stays unchanged.
- D4 (Task 5): **Decided by the user 2026-12-16:** one acceptance run; the user turns USB debugging on once, only read-only checks run, then it is turned off again.

## File Structure

```
tools/aosp/check-release.py          new: static audit of the sources (no docker)
tools/tests/test_release_audit.py    new: runs the audit against the repo + negative cases on temp copies
tools/bootlog/build-boot-release.sh  new: recipe for boot-release.img (zig cc -DNO_LOG + mkboot.py) [D1]
tools/make-release-a13.sh            new: signed image + boot -> MstarUpgrade.bin, zip, SHA256SUMS
tools/pack-usb.py                    edit: refuse a release pack whose image is not user/release-keys
docs/README-USB.txt, README.md       edit only if file names change (D2)
```

---

### Task 1: Static release audit

**Files:** create `tools/aosp/check-release.py`, `tools/tests/test_release_audit.py`.

**Interface:** `python3 tools/aosp/check-release.py [--root DIR]` prints one line per rule, `OK`/`FAIL name: why`, exit 1 on any FAIL. Rules (each a function returning `(ok, why)`):
- `user_variant`: `tools/aosp/build.sh` has `lunch chroma_tv_arm-$VARIANT` and the `user` branch builds `target-files-package`.
- `release_key_path`: `chroma_tv_arm.mk` sets `PRODUCT_DEFAULT_DEV_CERTIFICATE := vendor/chroma/security/releasekey` (string check only).
- `adb_gated`: in `chroma-probe.sh`, the `early)` branch exits when `ro.debuggable` is not 1 before any `adbd`/`5555`/`adb_keys` line; the `booted)` network-adb lines are inside `[ "$DEBUG" = 1 ]`.
- `update_guards`: `chroma-probe.rc` sets `vendor.appo.sw.otaPath` at early-boot, boot, boot_completed; `frameworks-base.diff` has the `--update_package` refusal; `clean_oad` runs in `booted` and `down`.
- `selinux`: `system-core.diff` sets `ALLOW_PERMISSIVE_SELINUX=1`.
- `no_device_data`: no file named `adb_keys`, `WifiConfigStore.xml`, `*.keystore`, `*.pem`, `*.p12`, `*.jks` under `tools/aosp/device/chroma` (names only, never contents).
- `optional_downloads`: `chroma_tv_arm.mk` does not list Aptoide or Projectivy APKs (`ProjectivyInputs` is our own input shim, allowed).
- `pack_release`: `pack-usb.py` has `--release`, `boot-release.img`, `--disarm`.
- `no_forbidden_words`: no `eShare`/`WPS` in `tools/aosp/device/chroma/apps/*/res` string files.

- [ ] **Step 1: Write failing tests** in `test_release_audit.py`: `test_repo_passes` (run the script on the repo, exit 0); `test_adb_ungated_fails` (copy `chroma-probe.sh` to a temp tree with the `[ "$DEBUG" = 1 ] || exit 0` line removed, expect `FAIL adb_gated`); `test_missing_otapath_fails`; `test_adb_keys_file_fails` (create `tools/aosp/device/chroma/prebuilt/adb_keys` in the temp tree, expect `FAIL no_device_data`).
- [ ] **Step 2:** `python3 -m unittest tools/tests/test_release_audit.py` fails (script missing).
- [ ] **Step 3:** Implement the script with `--root` so tests use temp trees (copy only the few files needed).
- [ ] **Step 4:** Run tests; all pass. Run the script on the repo; fix any real FAIL it reveals in the source (report it, do not hide it).

### Task 2: Image audit of the signed build (docker, read-only)

**Files:** extend `tools/aosp/sign-release.sh` output check (small edit at its end) or add `tools/aosp/check-release-image.sh`.

**Interface:** after `SIGN DONE`, read `SYSTEM/build.prop` (already extracted to `out/chroma-release/`) and fail unless `ro.build.type=user`, `ro.build.tags=release-keys`, fingerprint ends `release-keys`, `ro.debuggable=0`, `ro.adb.secure=1`, no `ro.build.display.id` containing `dev-keys` (see `.superpowers/sdd/2026-12-14-projector-settings-rewrite/devkeys-proposal.md`), and `system/xbin/su` and `system/bin/su` absent from the image listing.

- [ ] **Step 1:** Add a pure-Python helper `check_build_prop(text, listing)` to `check-release.py`; test it in `test_release_audit.py` with a good and a bad sample.
- [ ] **Step 2:** In `sign-release.sh`, after the existing `grep "^ro.build"` line, run the helper on the extracted `build.prop` and on `unzip -l` of the signed target-files (one small docker `cat`, no new heavy job). Print `RELEASE IMAGE CHECK OK` or the failing rule.
- [ ] **Step 3:** Run later in the controller's single release build; no separate build for this task.

### Task 3: Recipe for `boot-release.img` and GPL notice [D1 decided]

**Files:** create `tools/bootlog/build-boot-release.sh`.

**Interface:** `sh tools/bootlog/build-boot-release.sh STOCK_BOOT_IMG OUT` builds `starter.c` with `zig cc -target arm-linux-musleabi -static -Os -DNO_LOG`, runs `mkboot.py`, prints SHA-256. Today the file `/Volumes/Data/chroma-gsi/a13/boot-release.img` exists but no script reproduces it.

- [ ] **Step 1:** Write the script exactly from the `starter.c` header comment; fail if `zig` is missing.
- [ ] **Step 2:** Rebuild into the scratchpad and compare the SHA-256 with the existing `boot-release.img`; if different, note why (starter.c has uncommitted edits) and keep the new one.
- [ ] **Step 3 [D1, decided]:** The zip ships `boot-release.img`. Add a `NOTICE` (GPL written offer) file for the zip: it states that the kernel in the boot image is VAVA's Linux 4.9.118 build (GPLv2) and points to the place where its source is offered (VAVA's published kernel source, or ours if we host it; the exact URL is filled in by the user before release, none is invented here), and offers the source on request. `make-release-a13.sh` (Task 4) adds `NOTICE` to the zip and the audit (Task 1) checks the file exists and is listed. Wording is plain text, no mention of eShare or WPS.
- [ ] **Step 4:** Test: a `NOTICE` file with the words "GPL" and "source" is in the zip listing.

### Task 4: Release file maker [D2 decided]

**Files:** create `tools/make-release-a13.sh`; edit `tools/pack-usb.py` (`--release` check).

**Interface:** `sh tools/make-release-a13.sh VERSION` (VERSION is semantic, first release `1.0.0`; the script refuses anything else) -> `dist-a13/chroma-android13-VERSION.zip` and `dist-a13/SHA256SUMS`. Inputs: `$CHROMA_IMAGES/system-release.img`, `boot-release.img`. Steps: run `tools/aosp/check-release.py`; run `mstar-pack.py restore ... --parts=system,boot --format-data ... --disarm` (same arguments as `pack-usb.py`, with its progress bar); zip `MstarUpgrade.bin`, `README-USB.txt`, `NOTICE` (Task 3), the Toolbox APK (D2, decided: it ships); write `SHA256SUMS`. In `pack-usb.py`, with `--release`, refuse (exit 1, message) when `system-release.img` is missing or older than `system-<v>.img`.

- [ ] **Step 1:** Test (`tools/tests/test_release_audit.py`): `make-release-a13.sh` with an empty images dir exits 1 with "no system-release.img"; with `--dry-run` prints the file list and no key or `adb_keys` name.
- [ ] **Step 2:** Implement; progress bar one line, `tput cols`.
- [ ] **Step 3:** Zip listing check: no file other than the four expected (`MstarUpgrade.bin`, `README-USB.txt`, `NOTICE`, the Toolbox APK); sizes printed. Add a test for the version check (`1.0.0` accepted, `1.0` and `latest` refused).
- [ ] **Step 4:** README `Download` section already names `chroma-android13-<version>.zip` and `SHA256SUMS`; those names are now confirmed by D2; only check that the README example uses `1.0.0`.

### Task 5: Acceptance run on the device (user present) [D3, D4 decided]

**Files:** none (run list from the spec, "Check before release"); results into a short report.

- [ ] **Step 1:** Controller builds: `CHROMA_VARIANT=user tools/aosp/build.sh`, `tools/aosp/sign-release.sh`, then Task 4's script.
- [ ] **Step 2:** Backup stick first (Toolbox); then install from the release stick with the power button; first setup; home; fans and `AT+Temperature` checked.
- [ ] **Step 3 [D4]:** From the computer: `adb connect` to the projector is refused. Then, in one single run with the user present, the user turns USB debugging on in Developer options; adb works only after authorisation. Read-only commands only (`getprop`, `ls`, `id`; `ro.debuggable=0`, no `su`, the other checks of Steps 4 and 6 that need adb). When the checks are done the user turns USB debugging off again and we confirm `adb connect` is refused again. No second debugging session; if a check is missed, it waits for the next release.
- [ ] **Step 4:** `getprop vendor.appo.sw.otaPath` is `http://127.0.0.1:9`; VAVA's "System update" entry [D3]: until the OTA work exists it is unchanged and finds nothing; once the Prism Software update screen exists the entry must open that screen (check it does, and that no VAVA update path starts). A test `RecoverySystem.installPackage` call and a test OAD file in `3rd_rw/upgrade` are checked only inside the same single debugging run (D4) and only if the user agrees (they need adb as shell; the file test writes `3rd_rw`, which is allowed only as a plain file removed at the next start).
- [ ] **Step 5:** Restore stick restores Android 9 (power button).
- [ ] **Step 6:** Open every app, play real media (rule: check all installed apps work); note failures, do not fix in this plan.

## Self-review

- Every MISSING/PARTLY row of the gap table maps to a task: release packaging (4), repeatable boot-release (3), regression guard (1, 2), device acceptance (5). Fingerprint "dev-keys" display id is covered by Task 2.
- OTA, Android 16, keys, bootloader: out of scope by design.
