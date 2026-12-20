# Over-the-air Updates from GitHub Releases Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A projector on our public Android 13 release finds a newer signed release on `nipmarsh/VavaChroma`, downloads it, and installs `system` + `boot` through MBOOT's internal upgrade (OAD) with an automatic way back to the previous version, without a USB stick.

**Architecture:** Prism (UI, daily check, download, first checks) writes into `/data/chroma/ota/incoming/`. A small static root helper `chroma-ota` (C, started by init on a property) moves the files into a root-only folder, re-verifies everything with the built-in Ed25519 public key, copies the running `system`/`boot` for rollback, writes the OAD script into `3rd_rw`, sets the five allowed MBOOT env keys under `mboot-env.py`'s rules and reboots. MBOOT runs the signed apply script; the existing `chroma_check` boot fallback (installed by the release stick install, armed only during an update) restores the old images if the new system does not start.

**Tech Stack:** Java (Prism, `core/` plain-Java rules with JUnit 4 via `tools/aosp/test-core.sh`), C (static 32-bit ARM via `zig cc -target arm-linux-musleabi`, host build with `cc` for tests), vendored TweetNaCl (public domain) for Ed25519, Python 3 `unittest` (`tools/tests/`), `tools/mstar-pack.py`, init `.rc`, smali hooks (`tools/aosp/compat`).

**Spec:** `docs/superpowers/specs/2026-12-17-ota-github-design-draft.md` (approach A). Background: `docs/superpowers/specs/2026-12-14-ota-research-notes.md`, `docs/superpowers/specs/2026-12-12-boot-fallback-design.md`, `docs/superpowers/plans/2026-12-17-release-build.md` (D3).

## Global Constraints

Copied verbatim from the design:

- Real installer from the start (approach A); not notify-only first.
- The projector itself writes the 5 MBOOT env keys under `mboot-env.py`'s rules (A, not A2).
- The release USB install sets up `chroma_check`; it is armed only during an update.
- Not enough space: the update refuses and asks the user to free space. The rollback copy is always kept.
- A separate OTA signing key; the public half is in the image; the private key is made on the user's Mac and never enters the repo.
- Stable channel only.
- The daily check is on by default, with an off switch in Settings.
- Releases are published from this repo's GitHub: `nipmarsh/VavaChroma`.
- Writes only `system` and `boot` (our starter, `boot-release.img`).
- Keeps the user's data (`/data` is not formatted: same Android 13, newer build).
- Only a release signed with our OTA key is accepted, never an older one (anti-rollback).
- Never write `MBOOT`, `MBOOTBAK`, keys (`keybin`, `tvcertificate`), `factory_a`, `eeprom_a`, calibration/`demura`, `tvconfig`, `optee`, `armfw`. `MPOOL` only through the U-Boot env, with `tools/mboot-env.py`'s rules (two copies, CRC checked, both equal before any write, read back after). Never `dd` over the running `system` from Android in the end-user path.
- The updater never reads `vendor.appo.sw.otaPath`, never calls `RecoverySystem`, never accepts a file it did not verify with our key. The release guards stay.
- Requests carry no serial, MAC, IP-derived id, Android id, account or install id; a fixed generic User-Agent; no telemetry, no "update installed" ping. Release assets contain no per-device data.
- No GitHub token on the device, ever.
- HTTPS only; follow redirects only to `github.com` and GitHub's asset hosts (`objects.githubusercontent.com`, `release-assets.githubusercontent.com`): list kept in the app, wrong host = abort.
- On HTTP 403/429: back off to the next day, no retries in a loop.
- `system` exactly 1,887,436,800 bytes; `boot` ≤ the 32 MiB `bootcmd` reads.
- A margin of 500 MB stays free for the system.
- Wi-Fi or Ethernet only, pause while a video plays, never while in standby.
- The four release blockers: power-cut test; `/data` size and free space measured on a release device; `chroma_check` installed and tested byte for byte on release installs (armed only during an update); dry runs of the apply and rollback scripts.
- The 26 approved English texts of the "Texts" table, as written, in the 10 locales (values, ar, de, es, fr, it, ja, pt, zh-rCN, zh-rTW). No mention of eShare or WPS.

Project rules (`.superpowers/sdd/night-1217/common-rules.md`, CLAUDE.md):

- Never write MBOOT/MPOOL (except the env through `mboot-env.py`'s rules, ported in Task 7), keys, factory or calibration.
- One docker job at a time; every docker command is prefixed with the wait loop from common-rules.md.
- Jobs over ~10 s (docker, `test-core.sh`, `build-app.sh`, gzip of `system`, packing) run in a Terminal tab with a one-line progress bar (`\r\033[K`, sized by `tput cols`). Never a hidden background job. No full image build inside a task.
- New user-visible strings: only the approved ones. Prism's dark glass look; no invented hint text.
- Never read or print key material. The OTA private key is made and used only by the user (Task 13); agents only ever touch the public half and throwaway test keys made in a temp dir.
- Commits only when the user asks; each task ends with a checkpoint, not an automatic commit.

## Decisions this plan makes (see the report for the ones the user should confirm)

- **Manifest form:** `ota.json` is a flat JSON object in one canonical layout (one `"key": value` per line, fixed key order, below). Both parsers (Java, C) accept only that layout; the signature fixes the bytes anyway. No JSON library is needed in `core/` (plain JDK) or in C.
- **Rollback folder:** `/data/chroma/ota/rollback/` instead of the design's `/data/chroma/restore/`: on the test projector `/data/chroma/restore/*.img` holds the Android 9 fallback images and must not be overwritten.
- **Per-device 3rd_rw sector:** the design's in-place swap (`@3rd_rw:SECTOR`) needs the physical sector of `MTKUpgrade.bin`, which differs per device, so the signed `ota-apply-<ver>.bin` cannot contain it. The signed file is a template whose script holds the placeholder `0xSSSSSSSS` exactly once; the helper checks the template's sha256 against the manifest, replaces exactly those 8 hex digits with the sector from `FIEMAP`, and recomputes the header CRC and footer. Nothing else may differ (tested).
- **Preflight:** instead of the untested `ext4filesize`/`itest`, the script loads the last 512 bytes of each staged image with `ext4partload` (a proven command) before the first write; a missing or short file fails there.
- **Long root jobs:** `stage` (a 1.8 GB copy + sha256) runs as an init `service ... oneshot` started on the property, not `exec` (an `exec` blocks init for minutes).
- **Prism's download folder** is `/data/chroma/ota/incoming/` (same file system and encryption policy as the staged folder, so the helper's move is a rename). The helper creates it at each boot owned by Prism's uid, mode 0700.
- **The off switch** lives on the Software update screen (strings `setting_auto_check` + summary); the "Help (short)" text is the screen's footer.

## Interfaces fixed for all tasks

```
ota.json (canonical, LF line ends, no trailing spaces, keys in this order):
{
"format": 1,
"version": "1.1.0",
"serial": 2,
"min_serial": 1,
"notes_url": "https://github.com/nipmarsh/VavaChroma/releases/download/v1.1.0/notes.txt",
"system_file": "system-1.1.0.img.gz",
"system_gz_size": 812345678,
"system_gz_sha256": "<64 lowercase hex>",
"system_size": 1887436800,
"system_sha256": "<64 hex>",
"boot_file": "boot-1.1.0.img.gz",
"boot_gz_size": 9876543,
"boot_gz_sha256": "<64 hex>",
"boot_size": 16777216,
"boot_sha256": "<64 hex>",
"apply_file": "ota-apply-1.1.0.bin",
"apply_size": 20512,
"apply_sha256": "<64 hex>"
}
ota.json.sig     64 raw bytes: Ed25519 detached signature of the exact bytes of ota.json
ota-pub.bin      32 raw bytes: Ed25519 public key  -> /system/etc/chroma/ota-pub.bin
Image props      ro.chroma.ota.serial=<int>, ro.chroma.version=<MAJOR.MINOR.PATCH>
Base URL         https://github.com/nipmarsh/VavaChroma/releases/latest/download/
                 (debuggable builds only: persist.chroma.ota.base overrides it; ignored when ro.debuggable!=1)
Folders          /data/chroma/ota/incoming/  Prism-owned 0700: ota.json ota.json.sig system.img boot.img ota-apply.bin
                 /data/chroma/ota/staged/    root 0700, same names
                 /data/chroma/ota/rollback/  root 0700: system.img boot.img ota-rb.bin SHA256 (3 lines "hex  name")
                 /data/chroma/ota/pending    root 0644: "<serial> <version> <goodstarts>"
                 /data/chroma/ota/oad-allow  root 0600: sha256 lines of the 3rd_rw files clean_oad may keep
                 /data/chroma/ota/status     root 0644, one line: "<STATE> <serial> <detail>"
STATE            IDLE STAGING STAGED APPLYING INSTALLED ROLLED_BACK INSTALL_FAILED VERIFY_FAILED NOT_NEWER
                 NO_SPACE(detail = bytes missing) REFUSED(detail = reason word)
Trigger          Prism sets sys.chroma.ota = stage | apply | clear ; init starts service chroma-ota-<cmd>
MBOOT paths      /chroma/ota/staged/system.img, boot.img (part 29); /chroma/ota/rollback/system.img, boot.img, ota-rb.bin
Env keys written by Android: upgrade_mode, MstarUpgrade_complete, OadUpgradeStatus, chroma_armed, chroma_fail (nothing else)
Env markers written by the MBOOT scripts: chroma_ota (apply), chroma_restore (rollback)
```

## File Structure

```
tools/ota/tweetnacl.c, tweetnacl.h      vendored TweetNaCl 20140427 (public domain), unchanged + a randombytes() for the host signer
tools/ota/ota-sign.c                     host tool: keygen / pub / sign / verify (private key path given by the user, refused inside the repo)
tools/ota/ota-env.c, ota-env.h           MPOOL env read/parse/build/save with mboot-env.py's rules + key allow-list
tools/ota/ota-manifest.c, ota-manifest.h canonical ota.json parser, sha256 of files, signature check
tools/ota/chroma-ota.c                   the root helper: stage / apply / booted / clear (paths rooted at $CHROMA_OTA_ROOT in host tests)
tools/ota/build-chroma-ota.sh            zig cc arm static build -> tools/aosp/device/chroma/prebuilt/chroma-ota
tools/ota/ota-rollback.bin               built by mstar-pack.py ota-rollback (committed, image-independent)
tools/fallback/bootcmd-stock.txt         MBOOT's stock bootcmd text, read once from the test projector (Task 16)
tools/mstar-pack.py                      edit: modes ota-apply, ota-rollback (+ --dry); option --fallback-install
tools/make-ota-release.py                new: release assets (gz images, apply template, notes.txt, ota.json)
tools/make-release-a13.sh, tools/pack-usb.py  edit: --fallback-install next to --disarm
tools/aosp/check-release.py              edit: rules ota_key (not the test key), pack_release (needs --fallback-install), ota_guards
tools/aosp/device/chroma/ota-version.txt new: "VERSION SERIAL" (one line), read by chroma_tv_arm.mk
tools/aosp/device/chroma/prebuilt/chroma-ota.rc   new: services + triggers
tools/aosp/device/chroma/prebuilt/ota-pub.bin     new: the public key (test key until Task 13)
tools/aosp/device/chroma/prebuilt/chroma-probe.sh edit: clean_oad allow-list, bootok created if missing, bootok.hold (debuggable only)
tools/aosp/device/chroma/chroma_tv_arm.mk          edit (small, targeted): copy files + 2 props
tools/aosp/compat/hook-gfsettings-update.py        new: GFSettings About > Check for Updates -> Prism
tools/aosp/compat/src/org/chroma/compat/SettingsHook.java  edit: openUpdate(Context)
tools/aosp/patch-vava-apks.sh            edit (small): run the new hook on GFSettings
Prism core/org/prism/projector/core/:
  Ed25519.java OtaManifest.java OtaPolicy.java OtaHosts.java OtaCheck.java OtaSchedule.java
  OtaSpace.java OtaResume.java OtaDownloadRules.java OtaStatus.java OtaScreen.java
  AboutUpdateSource.java (deleted: replaced by OtaCheck)
Prism tests/org/prism/projector/core/: one *Test.java per core class above + fixtures in OtaFixtures.java
Prism src/org/prism/projector/:
  OtaHttp.java OtaCheckJob.java OtaDownloadService.java OtaStore.java
  AboutUpdateActivity.java (rewritten as the Software update screen), AboutUi.java (UpdateIcon removed)
Prism res/values*/strings_ota.xml        26 strings x 10 locales; strings_about.xml loses the unused about_update_* texts
Prism AndroidManifest.xml                 small edits: job service, download service, .AboutUpdateHook kept
tools/tests/test_ota_sign.py test_ota_scripts.py test_ota_release.py test_chroma_ota.py test_ota_probe.py
tools/tests/test_ota_texts.py test_gfsettings_update_hook.py
```

## Review Focus

1. **A new release is published while a download is half done.** The `.part` must not be resumed against the new file: `If-Range` with the saved ETag fails, the download restarts from 0 with the manifest fetched again and re-verified. Test: `OtaResumeTest.etagChangeRestartsFromZeroAndRefetchesManifest` (Task 6).
2. **Files in `incoming/` from two different releases** (manifest of 1.2.0, images of 1.1.0 left from an older attempt). Expected: the helper refuses (`VERIFY_FAILED`), deletes the staged files, writes nothing. Test: `test_stage_mixed_release_refused` (Task 8).
3. **Free space shrinks after the download** (the user installs apps before pressing Install). Expected: the helper refuses with `NO_SPACE <missing>`, keeps the download and the rollback copy, writes nothing; the screen shows `error_no_space` with the amount. Tests: `test_stage_no_space_keeps_download` (Task 8), `OtaScreenTest.noSpaceShowsMissingAmount` (Task 10).
4. **Install pressed twice, or Back pressed while staging/applying.** Expected: one helper run only (lock file), the second trigger is ignored, the screen re-reads the status file on return. Tests: `test_apply_second_trigger_ignored` (Task 8), `OtaScreenTest.reopenWhileStagingShowsVerifying` (Task 10).
5. **The device clock is wrong or the network has no internet** (TLS fails, DNS fails, captive portal returns HTML). Expected: `status_check_failed`, no crash, no retry loop, the daily job tries again the next day. Tests: `OtaCheckTest.htmlInsteadOfManifestIsCheckFailed`, `OtaScheduleTest.failureWaitsUntilNextDay` (Task 5).

---

## Part A: offline tasks (no device)

### Task 1: OTA signing tool and C signature check

**Files:**
- Create: `tools/ota/tweetnacl.c`, `tools/ota/tweetnacl.h` (vendored), `tools/ota/ota-sign.c`
- Test: `tools/tests/test_ota_sign.py`

**Interfaces:**
- Produces: `ota-sign keygen PRIV PUB` (refuses when PRIV resolves inside the repo or exists already; PRIV mode 0600), `ota-sign pub PRIV PUB`, `ota-sign sign PRIV FILE SIG` (64-byte detached), `ota-sign verify PUB FILE SIG` (exit 0 good, 1 bad). C function for later tasks: `int ota_verify(const unsigned char pub[32], const unsigned char *msg, size_t n, const unsigned char sig[64])` in `ota-manifest.c` (Task 7) built on `crypto_sign_open`.

- [ ] **Step 1: Write the failing tests** in `test_ota_sign.py` (`setUpClass` builds `ota-sign` with `cc -O2 -o $TMP/ota-sign tools/ota/ota-sign.c tools/ota/tweetnacl.c`):
  - `test_rfc8032_vector1`: `verify` with RFC 8032 §7.1 TEST 1 (public key `d75a9801…511a`, empty message, signature `e5564300…5fb8f100b`) exits 0; flipping one signature bit exits 1.
  - `test_keygen_sign_verify_roundtrip`: keys in a fresh temp dir; sign a file; verify exits 0; verify after changing one byte of the file exits 1.
  - `test_keygen_refuses_repo_path`: `keygen <repo>/x.key <tmp>/p` exits non-zero and creates nothing.
  - `test_keygen_refuses_overwrite`: second `keygen` on the same PRIV exits non-zero, file unchanged.
  - `test_private_key_mode_0600`.
- [ ] **Step 2:** `python3 -m unittest tools/tests/test_ota_sign.py -v` fails (no source).
- [ ] **Step 3:** Vendor TweetNaCl unchanged (header comment: source URL, version, "public domain"); implement `ota-sign.c` (randombytes from `/dev/urandom`; the private key file is the 64-byte TweetNaCl secret key).
- [ ] **Step 4:** Tests pass.
- [ ] **Step 5:** Checkpoint.

### Task 2: Manifest format and signature check in Prism core

**Files:**
- Create: `core/org/prism/projector/core/Ed25519.java`, `OtaManifest.java`, `OtaPolicy.java`
- Test: `tests/org/prism/projector/core/Ed25519Test.java`, `OtaManifestTest.java`, `OtaPolicyTest.java`, `OtaFixtures.java`

**Interfaces:**
- Produces:
  - `static boolean Ed25519.verify(byte[] pub32, byte[] msg, byte[] sig64)` (verify only; port of TweetNaCl's `crypto_sign_open`, no `java.security` provider needed).
    **Strict rules (same as `tools/ota/ota-strict.h`, Task 1 fix round 1; Java and C must accept exactly the same set):** return false unless `sig.length == 64`, `pub.length == 32`, S (`sig[32..63]`, little endian) `< L = 2^252 + 27742317777372353535851937790883648493`, the public key and R (`sig[0..31]`) are canonical (y with the top bit cleared `< 2^255 - 19`) and not one of the 10 small-order encodings listed in `ota-strict.h`, and the TweetNaCl equation holds. Tests: S+L, S==L, identity key with a forged signature, small-order and non-canonical keys, small-order R, wrong key, flipped byte in S, 63- and 65-byte signatures.
  - `static OtaManifest OtaManifest.parse(byte[] json)` throws `IllegalArgumentException` on any deviation from the canonical layout; fields `int format, serial, minSerial; String version, notesUrl; Image system, boot; String applyFile; long applySize; String applySha256` with `Image { String file; long gzSize; String gzSha256; long size; String sha256; }`.
  - `static OtaManifest OtaManifest.verified(byte[] json, byte[] sig, byte[] pub)` throws `SecurityException` on a bad signature (signature checked before parsing).
  - `enum OtaPolicy.Verdict { NEWER, NOT_NEWER, TOO_OLD_TO_UPDATE, BAD_IMAGE }`, `static Verdict OtaPolicy.judge(OtaManifest m, int currentSerial)`: `BAD_IMAGE` unless `system.size == 1_887_436_800L`, `0 < boot.size <= 33_554_432L`, both sizes multiples of 512, file names `system-<version>.img.gz`/`boot-<version>.img.gz`/`ota-apply-<version>.bin`, `version` matches `^\d+\.\d+\.\d+$`; `NOT_NEWER` when `serial <= current`; `TOO_OLD_TO_UPDATE` when `current < minSerial`.
- Fixtures: `OtaFixtures` holds a test public key, a canonical manifest and its signature, produced once with `ota-sign` (Task 1) from a key made in a temp dir and then deleted; the class comment says "throwaway test key".

- [ ] **Step 1: Write the failing tests:**
  - `Ed25519Test.rfc8032Vectors1to3` (true), `flippedBitFails`, `wrongKeyFails`.
  - `OtaManifestTest.parsesCanonical` (every field equals the fixture), `rejectsReorderedKeys`, `rejectsExtraKey`, `rejectsCrlf`, `rejectsUppercaseHex`, `rejectsNegativeSize`, `verifiedThrowsOnBadSignature`, `signatureCheckedBeforeParse` (garbage bytes + bad signature → `SecurityException`, not `IllegalArgumentException`).
  - `OtaPolicyTest.newerSerialIsNewer`, `sameSerialIsNotNewer`, `olderSerialIsNotNewer`, `belowMinSerialIsTooOld`, `systemSizeOffByOneIsBad`, `bootOver32MiBIsBad`, `fileNameVersionMismatchIsBad`.
- [ ] **Step 2:** Run `bash tools/aosp/test-core.sh` in a Terminal tab (docker wait prefix): COMPILE FAILED.
- [ ] **Step 3:** Implement the three classes (plain JDK only: `core/` builds with `sdk_version: "core_current"` and the host JDK).
- [ ] **Step 4:** `test-core.sh` ends `OK (N tests)` and `CORE TESTS DONE`.
- [ ] **Step 5:** Checkpoint.

### Task 3: MBOOT apply and rollback scripts

**Files:**
- Modify: `tools/mstar-pack.py` (new modes; keep every existing mode byte-identical)
- Create: `tools/ota/ota-rollback.bin` (generated, committed)
- Test: `tools/tests/test_ota_scripts.py`

**Interfaces:**
- Produces:
  - `mstar-pack.py ota-apply OUT --system-size N --boot-size N [--dry]`: script-only file (16 KiB header + one 4 KiB 0xFF chunk + 32-byte footer = 20,512 bytes). Script order: `# VAVA Chroma OTA apply`; `setenv chroma_ota start`/`saveenv`; preflight `ext4partload mmc 0:29 25000000 /chroma/ota/staged/boot.img <hex(size - 0x200)> 200` (the last 512 bytes), the same for `system.img`, and `ext4partload mmc 0:29 25000000 /chroma/ota/rollback/ota-rb.bin 0 5020`; then `boot` chunks, `setenv chroma_ota boot`/`saveenv`; `system` chunks, `setenv chroma_ota system`/`saveenv`; then the self-swap: `mw.b 0x25000000 0 0x5200`, `ext4partload mmc 0:29 25000000 /chroma/ota/rollback/ota-rb.bin 0 5020`, `mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0`, `setenv chroma_ota done`/`saveenv`, `setenv MstarUpgrade_complete 1`/`saveenv`. Chunks as `oad-flash` (32 MiB, `ext4partload` then `mmc write.p.continue`, sector offset = byte offset / 512). Refuses any partition other than `boot`, `system`.
  - `mstar-pack.py ota-rollback OUT --system-size N --boot-size N [--dry]`: same shape, reads `/chroma/ota/rollback/{boot,system}.img`, markers `setenv chroma_restore ota-rb-boot` / `ota-rb-system` / `ota-rb-done`, ends with `MstarUpgrade_complete 1`. No self-swap.
  - `--dry`: every `mmc write.p.continue` line becomes `setenv chroma_dry <n>` (n = running count) so every read and the preflight run but nothing is written.
  - Constant `PLACEHOLDER = "0xSSSSSSSS"` exported for Task 8's tests.
  - `ota-rollback.bin` is built with `--system-size 1887436800 --boot-size <size of boot-release.img>`. Its own `boot` size must equal what the helper copies; the helper copies exactly `boot_size` bytes of the running partition as recorded at build (Task 8 checks the partition is at least that big). **If `boot-release.img` changes size, regenerate this file** (Task 4's release maker checks it).

- [ ] **Step 1: Write the failing tests** (`test_ota_scripts.py`, temp dir, parse the header text back out of the file):
  - `test_apply_size_is_20512` and `test_rollback_same_size_as_apply` (the swap copies `0x5020` bytes over the file's own blocks).
  - `test_apply_header_under_16k` and `test_rollback_header_under_16k`.
  - `test_apply_preflight_before_first_write`: the three preflight `ext4partload` lines come before the first `mmc write`.
  - `test_apply_writes_boot_then_system_only`: the partitions named in `mmc write` lines are, in order, all `boot`, then all `system`, then exactly one `3rd_rw`.
  - `test_chunks_cover_exact_size`: summing the sizes of `system` chunk lines gives 1,887,436,800 and sector offsets are contiguous (`off // 512`); last chunk is 8 MiB.
  - `test_placeholder_once`: `0xSSSSSSSS` occurs exactly once, on the `3rd_rw` line.
  - `test_never_parts_refused`: `ota-apply` with a forged extra partition argument exits non-zero (the mode takes no partition names; check the code path rejects `NEVER` names if passed).
  - `test_dry_has_no_mmc_write`: `--dry` output contains no `mmc write`, the same number of `ext4partload` lines, and `setenv chroma_dry` lines numbered 1..N.
  - `test_existing_modes_unchanged`: `restore` with `CHROMA_STAMP=20260101000000` on tiny fake images gives the same sha256 as before the edit (compute the expected value in the test from a copy of the pre-edit script kept in the test's temp dir via `git show HEAD:tools/mstar-pack.py`).
  - `test_committed_rollback_bin_matches_builder`: rebuilding `ota-rollback.bin` with the documented arguments gives the committed bytes.
- [ ] **Step 2:** `python3 -m unittest tools/tests/test_ota_scripts.py -v` fails.
- [ ] **Step 3:** Implement the two modes in `mstar-pack.py` reusing `Builder` (no change to `Builder` or existing modes); generate `tools/ota/ota-rollback.bin`.
- [ ] **Step 4:** Tests pass; also `python3 -m unittest tools/tests/test_restore_template.py` still passes.
- [ ] **Step 5:** Checkpoint.

### Task 4: Release asset maker

**Files:**
- Create: `tools/make-ota-release.py`, `tools/aosp/device/chroma/ota-version.txt` (`1.0.0 1`)
- Test: `tools/tests/test_ota_release.py`

**Interfaces:**
- Consumes: `mstar-pack.py ota-apply` (Task 3), canonical manifest layout (top of plan).
- Produces: `python3 tools/make-ota-release.py --system IMG --boot IMG --build-prop FILE --notes FILE --out DIR` → `DIR/system-<v>.img.gz`, `boot-<v>.img.gz`, `ota-apply-<v>.bin`, `notes.txt`, `ota.json`, and prints the exact `ota-sign sign …` command for the user (it never signs). Version and serial are read from `ro.chroma.version` / `ro.chroma.ota.serial` in the build.prop; `min_serial` from `--min-serial` (default 1). gzip with `mtime=0`, level 6, one-line progress bar (`tput cols`, MB done/total). Refuses: system size ≠ 1,887,436,800; boot > 32 MiB; build.prop without both props; build.prop not `ro.build.type=user` unless `--test`; a version that does not match `^\d+\.\d+\.\d+$`; `notes.txt` over 16 KiB or not UTF-8; `ota-rollback.bin`'s boot size different from this boot image's size.

- [ ] **Step 1: Write the failing tests** with a sparse fake system (`truncate` to 1,887,436,800, few real bytes) and a 1 MiB boot in a temp dir, run with `--test`:
  - `test_outputs_and_manifest_canonical`: `OtaManifest`-equivalent Python check (same canonical regex per line) passes; sha256/size values equal those computed in the test; `apply_size == 20512`.
  - `test_gz_deterministic`: two runs give identical `.gz` sha256.
  - `test_refuses_wrong_system_size`, `test_refuses_missing_serial_prop`, `test_refuses_userdebug_without_test`, `test_refuses_bad_version`.
  - `test_no_private_material`: output dir holds exactly the five files; no `.sig` is produced.
- [ ] **Step 2:** Fails. **Step 3:** Implement. **Step 4:** Passes (the fake gzip is short; real runs go in a Terminal tab).
- [ ] **Step 5:** Wire the props: in `chroma_tv_arm.mk` add (small targeted edit) `PRODUCT_SYSTEM_PROPERTIES += ro.chroma.version=$(word 1,$(file <$(LOCAL_PATH)/ota-version.txt)) ro.chroma.ota.serial=$(word 2,…)`; test `test_mk_reads_ota_version` greps both lines. Checkpoint.

### Task 5: GitHub stable-release check and the daily job

**Files:**
- Create: `core/.../OtaHosts.java`, `OtaCheck.java`, `OtaSchedule.java`; `src/.../OtaHttp.java`, `OtaCheckJob.java`, `OtaStore.java`
- Delete: `core/.../AboutUpdateSource.java`, `tests/.../AboutUpdateSourceTest.java`
- Modify: `AndroidManifest.xml` (job service `.OtaCheckJob` with `android.permission.BIND_JOB_SERVICE`; schedule from the existing BOOT_COMPLETED receiver)
- Test: `OtaHostsTest.java`, `OtaCheckTest.java`, `OtaScheduleTest.java`

**Interfaces:**
- Consumes: `OtaManifest.verified`, `OtaPolicy.judge` (Task 2).
- Produces:
  - `static boolean OtaHosts.allowed(String url, boolean debuggable, String overrideBase)`: `https` and host in {`github.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`}; on debuggable builds also the override's scheme+host. Port must be default.
  - `interface OtaCheck.Fetcher { Response get(String url, String etag) throws IOException; }` with `Response { int code; String etag; byte[] body; String finalUrl; }` (the Android side follows redirects one by one and calls `OtaHosts.allowed` on each hop).
  - `OtaCheck.Result OtaCheck.run(Fetcher f, String base, byte[] pub, int currentSerial, String savedEtag)` → `Result { Kind kind; OtaManifest manifest; byte[] json, sig; String etag; }`, `enum Kind { UP_TO_DATE, AVAILABLE, FAILED, RATE_LIMITED, UNCHANGED }`. Fetches `base + "ota.json"` then `base + "ota.json.sig"`; 304 → `UNCHANGED`; 403/429 → `RATE_LIMITED`; body over 8 KiB, bad signature, parse error → `FAILED`; `NEWER` → `AVAILABLE`; `NOT_NEWER` → `UP_TO_DATE`; `TOO_OLD_TO_UPDATE`/`BAD_IMAGE` → `FAILED`.
  - `OtaSchedule`: `static final long DAY = 86_400_000L, COOLDOWN = 60_000L`; `boolean dailyDue(long now, long lastRun)`; `boolean manualAllowed(long now, long lastManual)`; `long nextAfter(Kind k, long now)` (every kind waits a full day; no shorter retry).
  - `OtaStore` (src): `Settings.Global` keys `prism_ota_auto_check` (absent = on), `prism_ota_last_check`, `prism_ota_etag`; the last verified manifest + sig cached as files in Prism's no-backup dir.
  - `OtaHttp` (src): `HttpsURLConnection`, `setInstanceFollowRedirects(false)`, max 5 hops, `User-Agent: VavaChroma-OTA/1` (fixed), timeouts 15 s, no cookies, no extra headers besides `If-None-Match`, `Range`, `If-Range`.
  - `OtaCheckJob`: JobScheduler periodic 24 h, `NETWORK_TYPE_UNMETERED` (Wi-Fi/Ethernet), persisted; scheduled at boot and when the switch turns on, cancelled when it turns off. It only stores the result (no notification: no approved text for one).
- [ ] **Step 1: Write the failing tests:**
  - `OtaHostsTest.githubAllowed`, `assetHostsAllowed`, `httpRefused`, `otherHostRefused`, `lookalikeHostRefused` (`github.com.evil.io`, `evilgithub.com`), `portRefused` (`github.com:8443`), `overrideIgnoredWhenNotDebuggable`.
  - `OtaCheckTest.newerIsAvailable`, `sameIsUpToDate`, `badSignatureIsFailed`, `etag304IsUnchanged`, `http429IsRateLimited`, `http403IsRateLimited`, `oversizeBodyIsFailed`, `htmlInsteadOfManifestIsCheckFailed` (Review Focus 5), `sigFetchedOnlyAfterManifest200`.
  - `OtaScheduleTest.dueAfterOneDay`, `notDueBefore`, `manualCooldown60s`, `failureWaitsUntilNextDay` (Review Focus 5), `rateLimitWaitsUntilNextDay`.
  - `tools/tests/test_ota_texts.py::test_no_device_ids_in_http` (host grep): `OtaHttp.java` contains none of `Build.SERIAL`, `getSerial`, `ANDROID_ID`, `MacAddress`, `getHardwareAddress`, `Authorization`, `token`.
- [ ] **Step 2:** `test-core.sh` (Terminal tab) fails. **Step 3:** Implement core, then src. Remove `AboutUpdateSource` (the screen is rewritten in Task 10; until then `AboutUpdateActivity` calls `OtaCheck` with `OtaHttp`).
- [ ] **Step 4:** `test-core.sh` passes; `bash tools/aosp/build-app.sh --no-install Prism` (Terminal tab, docker wait prefix) builds.
- [ ] **Step 5:** Checkpoint.

### Task 6: Download with resume, verify and space check

**Files:**
- Create: `core/.../OtaResume.java`, `OtaSpace.java`, `OtaDownloadRules.java`; `src/.../OtaDownloadService.java`
- Modify: `AndroidManifest.xml` (service `.OtaDownloadService`, not exported)
- Test: `OtaResumeTest.java`, `OtaSpaceTest.java`, `OtaDownloadRulesTest.java`

**Interfaces:**
- Consumes: `OtaManifest`, `OtaCheck`, `OtaHosts`, `OtaHttp` (Tasks 2, 5); folder `/data/chroma/ota/incoming/` (created by the helper, Task 8).
- Produces:
  - `OtaResume`: persisted per file as `<name>.part` + `<name>.part.meta` (`url etag expectedGzSize expectedGzSha256`). `static Plan OtaResume.plan(Meta saved, long partLength, Meta wanted)` → `Plan { long from; boolean truncate; }`: same sha/size/etag → resume from `partLength`; anything different → from 0, truncate. `static Plan OtaResume.afterResponse(int code, long from)`: 206 keeps, 200 with `from > 0` (server ignored Range or `If-Range` failed) → truncate and from 0, 416 → from 0.
  - `OtaSpace`: `static final long MARGIN = 524_288_000L, BOOT_MAX = 33_554_432L, SYSTEM = 1_887_436_800L`; `static long missing(long free, OtaManifest m, long alreadyIncoming, long alreadyRollback)` = max(0, gzSizes + sys + boot + SYSTEM + BOOT_MAX + MARGIN − already − free). The rollback copy is always counted (never dropped to make room).
  - `OtaDownloadRules`: `static boolean mayRun(boolean wifiOrEthernet, boolean mediaPlaying, boolean interactive)`; `enum Step { DOWNLOAD_SYSTEM, DOWNLOAD_BOOT, DOWNLOAD_APPLY, GUNZIP_SYSTEM, GUNZIP_BOOT, CHECK, READY }` and `static Step next(Step done)`.
  - `OtaDownloadService`: started by the screen's Download button; refuses to start when `OtaSpace.missing > 0` (screen shows `error_no_space`); downloads the three assets named in the cached signed manifest (+ writes `ota.json`/`ota.json.sig` into `incoming/`), checks each `.gz` sha256 and size, gunzips to `system.img`/`boot.img`, deletes the `.gz`, checks raw sha256 and size, writes `incoming/READY`. Any mismatch: delete that file and its `.part`, report `error_verify_failed`. Pauses (keeps `.part`) when `mayRun` is false (`ConnectivityManager` transport, `AudioManager.isMusicActive()`, `PowerManager.isInteractive()`); resumes when it turns true. Progress (percent of total gz bytes) through a local broadcast for the screen.
- [ ] **Step 1: Write the failing tests:**
  - `OtaResumeTest.sameMetaResumes`, `differentShaRestarts`, `etagChangeRestartsFromZeroAndRefetchesManifest` (Review Focus 1: `afterResponse(200, 5_000_000)` → truncate, from 0; and `plan` with a changed etag → truncate), `partLongerThanExpectedRestarts`, `http416RestartsFromZero`.
  - `OtaSpaceTest.enoughIsZero`, `missingIsExact` (numbers worked by hand in the test), `rollbackAlwaysCounted` (`alreadyRollback = 0` → the full system size is counted), `alreadyDownloadedSubtracted`, `marginIs500MiB`.
  - `OtaDownloadRulesTest.pausedWhilePlaying`, `pausedInStandby`, `pausedOnMobileOrNoNetwork`, `stepOrderEndsReady`.
- [ ] **Step 2:** Fails. **Step 3:** Implement. **Step 4:** `test-core.sh` passes; `build-app.sh --no-install Prism` builds. **Step 5:** Checkpoint.

### Task 7: Helper core in C: env rules, manifest, sha256

**Files:**
- Create: `tools/ota/ota-env.c/.h`, `tools/ota/ota-manifest.c/.h`
- Test: `tools/tests/test_chroma_ota.py` (part 1)

**Interfaces:**
- Produces (C):
  - `int env_load(const char *mpool, struct env *e)`: reads 64 KiB at 0x2E0000 and 0x2F0000; returns `-1` on a bad CRC in either copy, `-2` when the copies differ, else 0 (port of `mboot-env.py load`).
  - `int env_set_allowed(struct env *e, const char *key, const char *value)`: `-1` unless key ∈ {`upgrade_mode`, `MstarUpgrade_complete`, `OadUpgradeStatus`, `chroma_armed`, `chroma_fail`}; empty value deletes (as `mboot-env.py`).
  - `int env_save(const char *mpool, const struct env *e)`: builds the block (`build()` port, order kept, CRC32 LE header, zero padded), checks `parse(build(env)) == env`, writes copy 1, `fsync`, reads it back, then copy 2, `fsync`, reads back; any mismatch → `-3` and stops (the second copy is not written if the first fails).
  - `const char *env_get(const struct env *e, const char *key)`.
  - `int manifest_parse(const char *buf, size_t n, struct manifest *m)` (same canonical rules as `OtaManifest.parse`), `int sha256_file(const char *path, unsigned char out[32], off_t limit)`, `int ota_verify(...)` (Task 1), implemented as `ota_verify_strict()` from `tools/ota/ota-strict.h` (reject S >= L, non-canonical or small-order key or R, then `crypto_sign_open`; include the header, do not re-implement). Input size cap: `manifest_parse` and `ota_verify` refuse more than 64 KiB for `ota.json`.
- [ ] **Step 1: Write the failing tests** (build a host test driver `tools/ota/test-driver.c` compiled with `cc -DHOST_TEST` into a temp dir; fake MPOOL = a file of 0x300000 bytes with two blocks made by importing `mboot-env.py`'s `build()`):
  - `test_env_roundtrip_matches_mboot_env_py`: driver sets `chroma_armed=1`; the written block equals `build(env with chroma_armed=1)` from `mboot-env.py` byte for byte, in both copies.
  - `test_env_refuses_bad_crc` and `test_env_refuses_different_copies`: exit codes `-1`/`-2`, file unchanged (sha256 before = after).
  - `test_env_refuses_other_keys`: `bootcmd`, `chroma_check`, `chroma_cid`, `upgrade_status` refused; file unchanged.
  - `test_env_empty_value_deletes`.
  - `test_env_readback_failure_stops`: driver option makes the read-back see one flipped byte → `-3`, copy 2 untouched.
  - `test_manifest_parse_same_as_java_fixture`: the Task 2 fixture manifest parses to the same values; the reordered/CRLF/extra-key variants are refused.
  - `test_verify_fixture_signature`: the Task 2 fixture signature verifies with the fixture key; one flipped byte fails.
- [ ] **Step 2:** Fails. **Step 3:** Implement. **Step 4:** Passes. **Step 5:** Checkpoint.

### Task 8: The root helper `chroma-ota` (stage, apply, booted, clear) tested with fakes

**Files:**
- Create: `tools/ota/chroma-ota.c`, `tools/ota/build-chroma-ota.sh`
- Test: `tools/tests/test_chroma_ota.py` (part 2)

**Interfaces:**
- Consumes: Task 7 functions; `ota-rollback.bin` and the apply template layout (Task 3, `PLACEHOLDER`).
- Produces: `chroma-ota stage|apply|booted|clear`. All paths come from a table rooted at `$CHROMA_OTA_ROOT` in `-DHOST_TEST` builds (`/` on the device): MPOOL device, `by-name/system`, `by-name/boot`, `/system/etc/chroma/ota-pub.bin`, `/system/etc/chroma/ota-rollback.bin`, `/data/chroma/...`, `/data/vendor/3rd_rw/upgrade/`. Props read through `__system_property_get` on the device and a `props` file in host tests. FIEMAP and `statvfs` go through two small functions that host tests replace from files (`fiemap` = "physical_byte_offset length flags", `free` = bytes). A lock (`flock` on `/data/chroma/ota/.lock`) makes a second run exit at once.
  - `stage`: status `STAGING`; rename `incoming/*` → `staged/` (refuse if `incoming/READY` is missing); verify signature with `ota-pub.bin`; `serial > ro.chroma.ota.serial` else `NOT_NEWER`; `ro.chroma.ota.serial >= min_serial` else `REFUSED too_old`; sizes and sha256 of `system.img`, `boot.img`, `ota-apply.bin` from the staged copies (else `VERIFY_FAILED` and delete `staged/`); space for the rollback copy plus 500 MiB (else `NO_SPACE <missing>`, `staged/` kept); copy `boot` (exactly `boot_size` bytes of `ota-rollback.bin`'s recorded size) and `system` (1,887,436,800 bytes) partitions read-only into `rollback/`, sha256 them, write `rollback/SHA256`, copy `ota-rollback.bin` to `rollback/ota-rb.bin`; status `STAGED <serial> <version>`.
  - `apply`: re-verify signature, serial and every sha256 of `staged/` and `rollback/`; fallback preflight (else `REFUSED fallback`): env `chroma_check` byte-identical to the text compiled in from `tools/fallback/chroma_check.txt`, `bootcmd` starts with `run chroma_check; `, `chroma_fail` empty, `/data/chroma/bootok` exists; create `3rd_rw/upgrade/MTKUpgrade.bin` with `fallocate` of 24 KiB, write the template, `fsync`, `FIEMAP` (with `FIEMAP_FLAG_SYNC`) must give one extent, not unwritten, not delalloc (else `REFUSED fragmented`); substitute the 8 placeholder digits with the extent's sector (`physical / 512`, `%08x`), recompute header CRC and footer, rewrite in place, `fsync`; write `oad-allow` (sha256 of the final file and of `ota-rb.bin`), `pending` (`<serial> <version> 0`); env: `upgrade_mode=oad`, `MstarUpgrade_complete=0`, `OadUpgradeStatus` removed, `chroma_armed=1`, `chroma_fail` removed (one `env_save`); status `APPLYING <serial> <version>`; `sync`; set `sys.powerctl=reboot,ota` (host test: writes it to a `powerctl` file).
  - `booted` (run after the boot token is written): with `pending` present: if `ro.chroma.ota.serial == pending serial` → good starts +1; first (apply marker `chroma_ota=done`): delete `staged/`, status `INSTALLED <serial> <version>`, `chroma_armed` stays 1; second: disarmed at the second good start (user decision 2026-12-17): `chroma_armed=0` (env; a failed save keeps everything for the next start), then delete `rollback/`, `oad-allow`, `pending`, empty `3rd_rw/upgrade/`. Else if env `chroma_restore` = `ota-rb-done` → status `ROLLED_BACK`, delete `staged/`, `pending`, `oad-allow`, `chroma_armed=0` if not already. Else → status `INSTALL_FAILED`, same clean-up. Always: (re)create `incoming/` owned by Prism's uid (`stat` of `/data/data/org.prism.projector`), mode 0700.
  - `clear`: delete `incoming/*`, `staged/`; status `IDLE` (never touches `rollback/` while `pending` exists).
  - Every refusal writes one log line (`/data/chroma/ota/log`, 64 KiB cap) and changes nothing in MPOOL or 3rd_rw.
- [ ] **Step 1: Write the failing tests** (fake root tree per test: fake MPOOL from `mboot-env.py build()` with a `chroma_check` equal to `tools/fallback/chroma_check.txt` and `bootcmd=run chroma_check; bootm 0x25000000`, fake `by-name/system` sparse 1,887,436,800, fake `boot`, signed fixture release made in `setUpClass` with a temp test key whose public half is written to the fake `ota-pub.bin`):
  - `test_stage_happy_path`: status `STAGED`; `rollback/system.img` sha256 = the fake partition's; `incoming/` empty.
  - `test_stage_bad_signature_deletes`, `test_stage_mixed_release_refused` (Review Focus 2: manifest of 1.2.0 + images of 1.1.0 → `VERIFY_FAILED`, `staged/` gone, MPOOL unchanged).
  - `test_stage_not_newer`, `test_stage_too_old`, `test_stage_no_space_keeps_download` (Review Focus 3: `free` file small → `NO_SPACE <n>` with n exact, `staged/` kept, no `rollback/system.img`).
  - `test_apply_happy_path`: MTKUpgrade.bin differs from the template only in the 8 placeholder bytes, the 4 header-CRC bytes and the footer's 24 bytes; the substituted sector equals the fake FIEMAP offset / 512; footer CRCs valid (recompute in Python like `Builder.write`); MPOOL copies equal, parse OK, and differ from before only in the 5 keys; `powerctl` = `reboot,ota`.
  - `test_apply_refuses_without_fallback` (each of: `chroma_check` one byte different, `bootcmd` without the prefix, `chroma_fail=x`, no `bootok`) → `REFUSED fallback`, MPOOL and 3rd_rw unchanged.
  - `test_apply_refuses_fragmented` (fake FIEMAP with two extents).
  - `test_apply_rechecks_after_stage` (flip one byte of `staged/system.img` after stage → `VERIFY_FAILED`, nothing written).
  - `test_apply_second_trigger_ignored` (Review Focus 4: lock held → exit 0, no change).
  - `test_booted_first_and_second_good_start`, `test_booted_rolled_back`, `test_booted_install_failed`.
  - `test_never_writes_other_partitions`: across all tests, the only files written outside `data/` are the fake MPOOL (two blocks) and `3rd_rw/upgrade/MTKUpgrade.bin`; `by-name/system` and `boot` sha256 never change.
- [ ] **Step 2:** Fails. **Step 3:** Implement `chroma-ota.c`; `build-chroma-ota.sh` = `zig cc -target arm-linux-musleabi -static -Os -o tools/aosp/device/chroma/prebuilt/chroma-ota tools/ota/chroma-ota.c tools/ota/ota-*.c tools/ota/tweetnacl.c` and prints its sha256.
- [ ] **Step 4:** Tests pass; `sh tools/ota/build-chroma-ota.sh && file tools/aosp/device/chroma/prebuilt/chroma-ota` shows `ELF 32-bit LSB executable, ARM, … statically linked`.
- [ ] **Step 5:** Checkpoint.

### Task 9: Init wiring, OAD door, boot token, image files

**Files:**
- Create: `tools/aosp/device/chroma/prebuilt/chroma-ota.rc`, `tools/aosp/device/chroma/prebuilt/ota-pub.bin` (the Task 2 fixture **test** key until Task 13)
- Modify: `tools/aosp/device/chroma/prebuilt/chroma-probe.sh` (`clean_oad`, `booted)`), `tools/aosp/device/chroma/chroma_tv_arm.mk` (copy files), `tools/aosp/check-release.py` (rules)
- Test: `tools/tests/test_ota_probe.py`, additions to `tools/tests/test_release_audit.py`

**Interfaces:**
- Produces:
  - `chroma-ota.rc`: `service chroma-ota-stage /system/bin/chroma-ota stage` (and `-apply`, `-clear`) with `user root`, `group root`, `seclabel u:r:shell:s0`, `disabled`, `oneshot`; `on property:sys.chroma.ota=stage` → `start chroma-ota-stage` (same for apply, clear); the helper resets the property to `idle` at its end.
  - `chroma-probe.sh booted)`: after the token block: when `/data/chroma/bootok` is missing, create it (`mkdir -p /data/chroma; printf "$t" > /data/chroma/bootok; sync`) with the current token, so the first clean restart commits it; on debuggable builds only, `/data/chroma/bootok.hold` skips the token write (stale-token test, as `root/chroma-hook.sh`); then `/system/bin/chroma-ota booted`.
  - `clean_oad`: release builds (`DEBUG` ≠ 1) keep `3rd_rw/upgrade` only when `chroma_armed=1` **and** it holds only `MTKUpgrade.bin` whose sha256 is listed in `/data/chroma/ota/oad-allow`; otherwise remove everything as today. Debuggable builds keep today's rule (the test projector's fallback is armed from the Mac).
  - `chroma_tv_arm.mk`: `chroma-ota` → `system/bin/chroma-ota`, `chroma-ota.rc` → `system/etc/init/`, `ota-pub.bin` and `tools/ota/ota-rollback.bin` → `system/etc/chroma/`.
  - `check-release.py` new rules: `ota_key` (`ota-pub.bin` is 32 bytes and its sha256 is not the test key's, listed in the rule), `ota_guards` (`chroma-ota.rc` services are `disabled oneshot`; `clean_oad` has the `oad-allow` check; `chroma-ota.c` contains none of `RecoverySystem`, `otaPath`, `--update_package`).
- [ ] **Step 1: Write the failing tests** (`test_ota_probe.py` runs `clean_oad` from `chroma-probe.sh` with `sh` on a temp tree, MPOOL path and `sha256sum` pointed at fakes via env, as `test_probe_setup.py` does):
  - `test_clean_oad_release_removes_unlisted` (armed, file not in allow-list → removed).
  - `test_clean_oad_release_keeps_listed` (armed + listed → kept).
  - `test_clean_oad_release_unarmed_removes_listed`.
  - `test_clean_oad_release_extra_file_removes_all` (listed file + a VAVA `MstarUpgrade.bin` → all removed).
  - `test_clean_oad_debug_keeps_when_armed` (today's behaviour).
  - `test_bootok_created_when_missing`, `test_bootok_hold_only_on_debuggable`.
  - `test_rc_services_disabled_oneshot`; audit: `test_ota_test_key_fails_ota_key` (repo with the test key → `FAIL ota_key`), `test_clean_oad_without_allow_fails`.
- [ ] **Step 2:** Fails. **Step 3:** Implement with small targeted edits (re-read `chroma-probe.sh` and `chroma_tv_arm.mk` right before editing: shared files).
- [ ] **Step 4:** `python3 -m unittest tools/tests/test_ota_probe.py tools/tests/test_release_audit.py tools/tests/test_probe_setup.py -v` passes. `python3 tools/aosp/check-release.py` shows `FAIL ota_key` (expected until Task 13) and every other rule OK.
- [ ] **Step 5:** Checkpoint.

### Task 10: The Prism Software update screen and the 26 texts in 10 locales

**Files:**
- Create: `core/.../OtaStatus.java`, `core/.../OtaScreen.java`; `res/values*/strings_ota.xml` (10 files)
- Modify: `src/.../AboutUpdateActivity.java` (rewritten), `src/.../AboutUi.java` (drop `UpdateIcon` and `ICON_*`), `res/values*/strings_about.xml` (remove `about_update_checking`, `_detected`, `_latest`, `_version`, `_fail`, `_no_network`)
- Test: `OtaStatusTest.java`, `OtaScreenTest.java`, `tools/tests/test_ota_texts.py`

**Interfaces:**
- Consumes: `OtaCheck`, `OtaStore`, `OtaDownloadService` progress, the status file line format, `OtaSpace.missing`.
- Produces:
  - `static OtaStatus OtaStatus.parse(String line)` → `{ State state; int serial; String detail; }` (unknown or empty line → `IDLE`).
  - `OtaScreen.View OtaScreen.show(OtaCheck.Kind lastCheck, OtaStatus helper, DownloadState dl, boolean checking)` → `View { String statusKey; Object[] args; List<String> buttons; boolean warning; }` where `statusKey` is one of the approved keys and `buttons` are keys among `button_check`, `button_release_notes`, `button_download`, `button_pause`, `button_resume`, `button_install`. Table (first match wins): helper `APPLYING` → `status_installing`, no buttons; `INSTALLED` (just after reboot) → `status_installed(version)`; `ROLLED_BACK` → `status_rolled_back`; `INSTALL_FAILED`/`REFUSED` → `error_install_failed`; `VERIFY_FAILED` → `error_verify_failed`; `NOT_NEWER` → `error_not_newer`; `NO_SPACE` → `error_no_space(formatted missing)`; `STAGING` → `status_verifying`; `STAGED` → `status_ready` + `install_warning` + [`button_install`]; download running → `status_downloading(percent)` + [`button_pause`]; paused → same + [`button_resume`]; checking → `status_checking`; `AVAILABLE` → `status_available(version, size)` + [`button_release_notes`, `button_download`]; `UP_TO_DATE` → `status_up_to_date` + [`button_check`]; `FAILED`/`RATE_LIMITED` → `status_check_failed` + [`button_check`].
  - Screen (`AboutUpdateActivity`, dark glass, `Ui.sidePanel(this, R.string.ota_title)`): `Ui.infoRow` "current_version" with `ro.chroma.version`; the status line; the buttons as `Ui.row`s; a switch row `setting_auto_check` with `setting_auto_check_summary` (same switch drawing as General's rows, `Ui.drawSwitch`); `ota_help` as the panel's footer text. "What's new" opens a glass page with `notes.txt` (fetched with `OtaHttp`, host-checked, 16 KiB cap, plain text). When the download service writes `incoming/READY`, the screen sets `sys.chroma.ota=stage` by itself (status `status_verifying`: the helper re-checks and makes the rollback copy); when the status is `STAGED` the screen shows `status_ready` + `install_warning` + Install now, and only that button sets `sys.chroma.ota=apply`. The screen polls the status file once a second while visible. `.AboutUpdateHook` alias stays (projector-check).
  - Strings (`strings_ota.xml`): `ota_title`, `ota_current_version`, `ota_button_check`, `ota_status_checking`, `ota_status_up_to_date`, `ota_status_available`, `ota_status_check_failed`, `ota_button_release_notes`, `ota_button_download`, `ota_status_downloading`, `ota_button_pause`, `ota_button_resume`, `ota_status_verifying`, `ota_status_ready`, `ota_button_install`, `ota_install_warning`, `ota_status_installing`, `ota_error_verify_failed`, `ota_error_not_newer`, `ota_error_no_space`, `ota_error_install_failed`, `ota_status_rolled_back`, `ota_status_installed`, `ota_setting_auto_check`, `ota_setting_auto_check_summary`, `ota_help`. English values exactly the design's table (XML-escaped: `What\'s new`, `%1$d%%`).
- [ ] **Step 1: Write the failing tests:**
  - `OtaStatusTest.parsesEachState`, `garbageIsIdle`, `noSpaceDetailIsBytes`.
  - `OtaScreenTest.applyingHasNoButtons`, `stagedShowsWarningAndInstall`, `availableShowsNotesAndDownload`, `pausedShowsResume`, `noSpaceShowsMissingAmount` (Review Focus 3), `reopenWhileStagingShowsVerifying` (Review Focus 4), `rolledBackBeatsLastCheck`, `everyKeyIsApproved` (all keys the table can return are in the approved set).
  - `test_ota_texts.py`: `test_english_exact` (the 26 English values equal the design table, read from the spec file's table so they cannot drift); `test_all_locales_same_keys` (10 locales, exactly these 26 names); `test_format_args_match` (`%1$s`, `%2$s`, `%1$d%%` the same in every locale); `test_no_forbidden_words` (`eShare`, `WPS`, case-insensitive); `test_no_other_new_strings` (no `ota_*` beyond the 26); `test_about_update_strings_gone` (no `about_update_` name in res or src).
- [ ] **Step 2:** Fails. **Step 3:** Implement core classes, then the screen; write the 9 translations of the approved English (plain, same meaning, no added words); list them all in the task report for the user's OK (common-rules).
- [ ] **Step 4:** `test-core.sh` and `python3 -m unittest tools/tests/test_ota_texts.py -v` pass; `build-app.sh --no-install Prism` builds.
- [ ] **Step 5:** Checkpoint.

### Task 11: The release stick install sets up `chroma_check`

**Files:**
- Modify: `tools/mstar-pack.py` (option `--fallback-install`), `tools/pack-usb.py` and `tools/make-release-a13.sh` (pass it with `--release`), `tools/aosp/check-release.py` (`pack_release` needs it)
- Create: `tools/fallback/bootcmd-stock.txt` (placeholder line `UNKNOWN` until Task 16 records it; the option refuses `UNKNOWN`)
- Test: `tools/tests/test_ota_scripts.py` (part 2), `tools/tests/test_release_audit.py`

**Interfaces:**
- Produces: with `--fallback-install`, after the `--disarm` lines the script gets exactly:
  ```
  setenv chroma_check '<tools/fallback/chroma_check.txt, unchanged>'
  if test "${bootcmd}" = "<bootcmd-stock.txt>"; then setenv bootcmd 'run chroma_check; <bootcmd-stock.txt>'; fi
  saveenv
  ```
  So a projector whose MBOOT has a different `bootcmd` is left as it is (then the helper's preflight refuses updates: `REFUSED fallback`). `chroma_armed` stays `0`.
- [ ] **Step 1: Write the failing tests:** `test_fallback_install_text_byte_identical` (the quoted text between the single quotes equals `chroma_check.txt` byte for byte), `test_fallback_install_after_disarm`, `test_fallback_install_refuses_unknown_bootcmd`, `test_fallback_install_refuses_single_quote` (a `'` in either text exits non-zero), `test_release_pack_passes_option` (grep `pack-usb.py` and `make-release-a13.sh`), audit `test_pack_release_without_fallback_fails`.
- [ ] **Step 2:** Fails. **Step 3:** Implement. **Step 4:** Passes; `test_restore_template.py` still passes (the Toolbox restore template is unchanged: it does not use the option). **Step 5:** Checkpoint.

### Task 12: VAVA's "System update" entry opens our screen (release-build D3)

**Files:**
- Create: `tools/aosp/compat/hook-gfsettings-update.py`
- Modify: `tools/aosp/compat/src/org/chroma/compat/SettingsHook.java` (add `openUpdate`), `tools/aosp/patch-vava-apks.sh` (small edit next to the existing GFSettings hook)
- Test: `tools/tests/test_gfsettings_update_hook.py`

**Interfaces:**
- Produces: `public static void SettingsHook.openUpdate(Context c)`: starts `org.prism.projector/.AboutUpdateHook` (`FLAG_ACTIVITY_NEW_TASK`); on any exception logs one line and does nothing else (VAVA's screen is never shown). The hook replaces, in `com/smc/gf/setting/about/AboutFragment.smali`, each `new-instance … UpdateFragment; invoke-direct … <init>; const-string "UPDATE"; invoke-virtual … startFragment` group (two places) with `getActivity()` + `invoke-static SettingsHook->openUpdate`. Prints `2` when both are replaced, `0` when absent, exits 1 on a partial match. `patch-vava-apks.sh` fails the build unless it prints `2`.
- [ ] **Step 1: Write the failing tests** (synthetic smali in the shape of the two real groups, plus the real `build/vsmali/GFSettings` file when present): `test_both_groups_replaced`, `test_no_updatefragment_left`, `test_idempotent` (second run prints `2`, file unchanged), `test_partial_match_fails`, `test_patch_script_requires_2`.
- [ ] **Step 2:** Fails. **Step 3:** Implement. **Step 4:** Passes. **Step 5:** Checkpoint. (VAVA's own background check stays blocked by `otaPath`; nothing here reads it.)

---

## Part B: user-only step

### Task 13: The OTA key (the user, on the Mac)

The agent writes nothing here and never sees the private key.

- [ ] **Step 1 (user):** `cc -O2 -o ~/ota-sign tools/ota/ota-sign.c tools/ota/tweetnacl.c`, then `~/ota-sign keygen /Volumes/Data/chroma-keys/ota.key tools/aosp/device/chroma/prebuilt/ota-pub.bin` (the private key goes with the other keys, outside the repo; the tool refuses a path inside it).
- [ ] **Step 2 (agent):** `python3 tools/aosp/check-release.py` now shows `OK ota_key`; `xxd -p tools/aosp/device/chroma/prebuilt/ota-pub.bin` (public half only) is noted in the release notes for anyone who wants to verify.
- [ ] **Step 3 (user, at each release):** `~/ota-sign sign /Volumes/Data/chroma-keys/ota.key dist-a13/ota/ota.json dist-a13/ota/ota.json.sig`, then upload the six files with the release (stable, not prerelease).

---

## Part C: device tasks (last; the four release blockers)

All device work: take the lock (`tools/device-lock.sh take ota`), adb inline only, read temperatures from `AT+Temperature` logcat lines, stop if the fans race. Steps that restart the projector, write partitions or cut power are **user present** (marked). The user's recovery stick (full 7-partition `MstarUpgrade.bin`) is ready for every user-present step.

### Task 14: Gate 2: `/data` size, free space and encryption on a release device (read-only)

- [ ] **Step 1:** On a release-installed projector after first setup (user turns USB debugging on once, as release-build D4), read `df /data`, `stat -f /data`, `getprop ro.crypto.state`, `getprop ro.crypto.type`, and whether `/data/chroma` is readable by MBOOT (on a test build: `mboot-env.py get chroma_fail` is empty after a restart with `bootok` present).
- [ ] **Step 2:** Record in `.superpowers/sdd/night-1217/ota-gates.md`: total, free, and `free − (gz + 1.8 GB + 32 MiB) × 2 − 500 MiB` (the room an update needs). If `/data` is file-encrypted for `/data/chroma`, stop: MBOOT cannot read the staged images; report to the user before any further task.
- [ ] **Step 3:** If the measured free space cannot hold an update on a typical device, report it (the design's decision is to refuse, not to drop the rollback copy).

### Task 15: Gate 4a: dry runs of the apply and rollback scripts (test projector, user present)

- [ ] **Step 1:** Build `ota-apply --dry` and `ota-rollback --dry` for the running build's sizes; push the test build's own `system.img`/`boot.img` to `/data/chroma/ota/staged/` and copies to `/data/chroma/ota/rollback/`, plus `ota-rb.bin`; clean reboot (journal checkpoint).
- [ ] **Step 2 (user present):** put the dry apply file in `3rd_rw/upgrade/MTKUpgrade.bin`, `mboot-env.py <ip> oad-upgrade`, restart. After the start: `mboot-env.py get` shows `chroma_dry` = the expected last number, `chroma_ota=done`, and Android starts normally. Repeat with the dry rollback (`chroma_restore=ota-rb-done`).
- [ ] **Step 3 (user present):** preflight check: remove `staged/boot.img`, run the dry apply again: `chroma_dry` must be unset and `upgrade_status=ERROR` (the script stopped at the preflight). Record whether `ext4partload` past the end of a short file fails (needed by the preflight).
- [ ] **Step 4:** Record the OAD time for the full read pass and the temperatures in `ota-gates.md`.

### Task 16: Gate 3: release stick install with `chroma_check` byte for byte (user present)

- [ ] **Step 1:** Read the stock `bootcmd` once from the test projector (`mboot-env.py <ip> get bootcmd`, strip the `run chroma_check; ` prefix) into `tools/fallback/bootcmd-stock.txt`; Task 11 tests rerun.
- [ ] **Step 1b (user present, before any `--fallback-install` stick):** the probe stick must pass first. Pack with `python3 tools/pack-usb.py VERSION --fallback-probe` (writes only `chroma_check_t`, never `bootcmd` or `chroma_check`), install it, then `python3 tools/mboot-env.py IP:PORT check-probe` must print `OK` (stored text equals `chroma_check.txt` minus one LF, byte for byte; read-only). If it prints MISMATCH, MBOOT cuts or changes the long line: do NOT build a `--fallback-install` stick. Rescue stick if a hook ever misbehaves: `mstar-pack.py restore OUT DIR --parts=boot --disarm --fallback-remove`, where DIR holds only the `boot.img` that is on the projector now (our ramdisk boot, never VAVA's stock one); without `--parts=` it would write the full Android 9 backup set and need all of it (puts `bootcmd` back to stock only if it is exactly `run chroma_check; <stock>`, unsets `chroma_check`, `chroma_check_t`, `chroma_fallback`).
- [ ] **Step 2 (user present):** Pack a test build with `--fallback-install --disarm` (Terminal tab, bar), set `bootcmd` back to the stock text and delete `chroma_check` first (from the Mac, `mboot-env.py set`), install from the stick with the power button.
- [ ] **Step 3:** After the install stick, FIRST read back `bootcmd` and `chroma_fallback` (`mboot-env.py get`): `chroma_fallback=1` and `bootcmd` = `run chroma_check; ` + stock means the hook ran (absent = the `if` was false or not run; the helper will say `REFUSED fallback`). Then, after first setup: `mboot-env.py get chroma_check` equals `tools/fallback/chroma_check.txt` byte for byte; `bootcmd` = `run chroma_check; ` + stock; `chroma_armed=0`; after one clean restart `chroma_fail` is empty (bootok committed and seen) and `chroma_cid` moved on.
- [ ] **Step 4:** Run `tools/fallback/dryrun3.txt`-style disarmed cycle with the installed text (5 starts' worth inside one OAD script) and compare the markers with the boot-fallback spec's dry run 3.

### Task 17: Gate 4b: real apply and rollback through the helper (test projector, user present)

- [ ] **Step 1:** Make two test releases with `make-ota-release.py --test` (Terminal tab): A = the running build, serial N; B = the same sources with serial N+1 and a visible version change. Sign with a test key whose public half is in this test build. Serve them from the Mac and point `persist.chroma.ota.base` at it (debuggable build only).
- [ ] **Step 2 (user present):** In Prism: Check now → `status_available`; Download → progress, pause/resume once (stop the Mac's file server for 10 s; never touch the projector's Wi-Fi), `status_ready`; Install now → `status_installing`, restart, OAD writes, new system starts; screen shows `status_installed`. `mboot-env.py get`: `chroma_armed=1` after the first start (disarmed at the second good start, user decision 2026-12-17); after the second start `chroma_armed=0`, `rollback/` is gone and `3rd_rw/upgrade` is empty.
- [ ] **Step 3 (user present):** Rollback: install B again over A' with `/data/chroma/bootok.hold` created right after the OAD (the new system starts but writes no token). After three starts `chroma_check` arms the OAD, the swapped 3rd_rw script restores the old `system`/`boot`, the old version starts, the screen shows `status_rolled_back`.
- [ ] **Step 4:** Log OAD duration, temperatures and fan state; Android 9 fallback images in `/data/chroma/restore/` unchanged (sha256 before = after).

### Task 18: Gate 1: power cut during the `system` write (test projector, user present)

- [ ] **Step 1 (user present):** Start a real apply (Task 17 flow). At half the `system` write time measured in Task 17 (counted from the start of the OAD screen) the user pulls the power plug, waits 10 s, plugs it back.
- [ ] **Step 2:** Record what MBOOT does: re-runs the script (then the new system starts) or gives up (then three failed starts → `chroma_check` re-runs the update from the staged images). Either way the end state must be a running system (new or old). Read `chroma_ota`, `chroma_restore`, `upgrade_status`, `chroma_fail`.
- [ ] **Step 3:** If the projector does not come back on its own, recover with the stick, write the result to `ota-gates.md` and stop: the release is blocked and the user decides.

### Task 19: Release checklist

- [ ] **Step 1:** `ota-gates.md` has a pass for Tasks 14–18; `check-release.py` all OK (real key); the first public release image contains `chroma-ota`, `chroma-ota.rc`, `ota-pub.bin` (real), `ota-rollback.bin`, `ro.chroma.ota.serial`.
- [ ] **Step 2:** Help answer `about_help_a10` (stick only) is updated only with a text the user approved (see report, open question).
