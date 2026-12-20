# Over-the-air updates from GitHub releases: design draft

Status: **Approved directions; plan next.** Nothing here is built. The user answered the open questions on
2026-12-16 (marked "Decided by the user 2026-12-16" below); the English texts are still waiting for approval.
Builds on
`2026-12-14-ota-research-notes.md` (read that first for the MBOOT/OAD facts).

How claims are marked:
- **[repo]** checked in this repo (file named).
- **[general]** general knowledge, not checked here or on the projector.
- **[to test]** not known; needs a measurement or a device test before building.

## Decisions (Decided by the user 2026-12-16)

- Real installer from the start (approach A); not notify-only first.
- The projector itself writes the 5 MBOOT env keys under `mboot-env.py`'s rules (A, not A2).
- The release USB install sets up `chroma_check`; it is armed only during an update.
- Not enough space: the update refuses and asks the user to free space. The rollback copy is always kept.
- A separate OTA signing key; the public half is in the image; the private key is made on the user's Mac and
  never enters the repo.
- Stable channel only.
- The daily check is on by default, with an off switch in Settings.
- The English texts of the update screen are drafted for the user's approval before any translation (section
  "Texts for approval").
- Releases are published from this repo's GitHub: `nipmarsh/VavaChroma`.

## Release blockers

Because the installer ships in the first public release, these four safety gates are **release blockers**:
the release must not go out until all four pass.

1. Power-cut test during an OAD `system` write on the test projector, stick ready.
2. `/data` size and free space measured on a release device (needed for the space check).
3. `chroma_check` installed and tested byte for byte on release installs (armed only during an update).
4. Dry runs of the apply and rollback scripts.

## Intent

A projector running our public release learns that a newer release exists on GitHub, and can install it without a
USB stick and the power button, with the same or better safety than the stick install. VAVA's own update paths stay
blocked. Nothing about the device leaves it.

## Goals

- Prism shows "a new version is available" (version, size, release notes) from our GitHub releases.
- The user chooses to download and to install; nothing installs by itself.
- Only a release signed with our OTA key is accepted, never an older one (anti-rollback).
- Writes only `system` and `boot` (our starter, `boot-release.img`): the release needs our own boot image
  **[repo]** (`tools/pack-usb.py` docstring: "VAVA's own boot image cannot start Android 13 ... boot is always
  written"; memory note release-needs-own-boot).
- Keeps the user's data (`/data` is not formatted: same Android 13, newer build).
- A failed or interrupted install ends in either the new system or the old one, never in a dead projector,
  with the USB stick as the last resort.

## Non-goals

- Updating MBOOT, the kernel's partition set, vendor, tvservice, dtb, recovery or anything outside `system`
  and `boot` (if a release ever needs vendor or dtb, it goes out as a stick install).
- Delta/incremental updates (full images only in a first version). Added 2026-12-19: the download stays the full
  image, but MBOOT writes only the 32 MiB system pieces that differ from the running system (chroma-ota hashes
  both before arming; the rest of the signed script is unchanged; boot always written; any doubt = full write).
  See `.superpowers/sdd/release-prep/ota-delta-report.md`.
- Automatic silent installs; background installs while the projector is in standby.
- Moving from VAVA's Android 9 to our Android 13 over the air (first install stays the stick, power button
  **[repo]** README "Install", `tools/mstar-pack.py` docstring).

## Anti-goals (must never happen)

1. **Bricking.** Never write `MBOOT`, `MBOOTBAK`, keys (`keybin`, `tvcertificate`), `factory_a`, `eeprom_a`,
   calibration/`demura`, `tvconfig`, `optee`, `armfw` **[repo]** (`NEVER` set in `tools/mstar-pack.py`).
   `MPOOL` only through the U-Boot env, with `tools/mboot-env.py`'s rules (two copies, CRC checked, both
   equal before any write, read back after) **[repo]** (`tools/mboot-env.py` `load`/`save`).
   Never `dd` over the running `system` from Android in the end-user path.
2. **VAVA updates.** The updater never reads `vendor.appo.sw.otaPath`, never calls `RecoverySystem`, never
   accepts a file it did not verify with our key. The release guards stay: `otaPath` set to
   `http://127.0.0.1:9`, `--update_package` refused in `RecoverySystemService`, `clean_oad` empties
   `3rd_rw/upgrade` at each start and at power-off **[repo]** (`chroma-probe.rc`, `chroma-probe.sh`
   `clean_oad`, release-build spec). The OTA only adds a narrow exception to `clean_oad` for our own,
   signature-checked file (see "OAD door").
3. **Leaking device data.** Requests carry no serial, MAC, IP-derived id, Android id, account or install id;
   a fixed generic User-Agent; no telemetry, no "update installed" ping. Release assets contain no per-device
   data (no keys, licences, Alexa/Zeasn ids, MACs) **[repo]** (memory: public-release-after-rewrites, "never
   per-device keys/user data"). GitHub sees the projector's IP, as for any download **[general]**: state it in
   the Help text.

## Facts the design relies on

| Fact | Source |
|---|---|
| Non-A/B: one `system`, `boot`, `vendor`, `vbmeta_a`; no second slot | **[repo]** `mstar-pack.py` `RESTORE_PARTS`; research notes §1 |
| `system` is 1,887,436,800 bytes; mounted from `mmcblk0p23` | **[repo]** usb-backup spec; memory release-needs-own-boot (`root=/dev/mmcblk0p23`) |
| `3rd_rw` is mmc part 19 (`/data/vendor/3rd_rw`), `userdata` is part 29 | **[repo]** boot-fallback spec, release-build spec |
| OAD: `upgrade_mode=oad`, `MstarUpgrade_complete=0`, `OadUpgradeStatus` cleared → MBOOT runs `/upgrade/MTKUpgrade.bin` from 3rd_rw | **[repo]** `mboot-env.py oad-upgrade`; tested 2026-12-12 |
| An OAD script can read images from `/data` with `ext4partload mmc 0:29` in 32 MiB chunks and write them with `mmc write.p.continue` | **[repo]** `mstar-pack.py oad-flash` / `oad-restore` |
| An OAD script can overwrite a 3rd_rw file's own blocks in place (`@3rd_rw:SECTOR:BYTES`) | **[repo]** `mstar-pack.py oad-flash` |
| MBOOT stops at the first failed command; script header max 16 KiB; no `setexpr` | **[repo]** `mstar-pack.py` `HEADER_SIZE`; boot-fallback spec "Facts" |
| On failure MBOOT sets `upgrade_status=ERROR`; next boot clears `upgrade_mode` (no loop) | **[repo]** `mboot-env.py` docstring |
| Boot fallback: `chroma_check` in `bootcmd`, 5 boot ids, `bootok` token, 3 misses + `chroma_armed=1` → OAD restore | **[repo]** boot-fallback spec, `tools/fallback/chroma_check.txt` |
| **No tool installs `chroma_check`/`bootcmd` on a user's projector**; it was set on the test projector from the Mac. Release stick installs use `--disarm` | **[repo]** grep: no `bootcmd` in `mstar-pack.py`, `pack-usb.py`, `app/assets`; release-build spec "Decisions" |
| `bootok` is only written if `/data/chroma/bootok` exists; the stick install formats `/data` | **[repo]** `chroma-probe.sh booted`; `pack-usb.py --format-data` |
| Newly created files may be invisible to MBOOT's ext4 until the journal is checkpointed (clean reboot) | **[repo]** boot-fallback spec "Facts" (stated as "usually", **[general]** behaviour of U-Boot ext4) |
| Kernel arm64, userspace 32-bit, SELinux permissive | **[repo]** memory kernel-arm64-userspace-32; release-build spec |
| `user` release build: no `su`; root jobs only from init (`exec ... root`) | **[repo]** release-build spec; `chroma-probe.rc` |
| Power cut during an OAD write: MBOOT's behaviour | **[to test]** research notes §3 |
| `/data` size and free space on a release device | **[to test]** not recorded anywhere in the repo |
| Whether `bootm` failure (bad `boot`) still lets the next start reach `bootcmd`/`chroma_check` | **[to test]** |
| Whether every VAVA MBOOT version in the field has the same OAD path | **[to test]** only our test projector was checked |

## Shared building blocks (all approaches)

### Release asset shape
- `ota.json` manifest: `version`, `serial` (monotonic integer), `min_serial` (oldest build allowed to update
  from), `notes_url`, and per image: name (`system`, `boot`), file name, compressed size, raw size, sha256 of
  the compressed file, sha256 of the raw image; plus the sha256 of the OAD script file (approach A).
- `ota.json.sig`: detached signature of the exact bytes of `ota.json`.
- `system-<ver>.img.gz`, `boot-<ver>.img.gz`, `ota-apply-<ver>.bin` (approach A, script-only MBOOT file).
- Today's release assets (APK, README-USB.txt, root kit zip, `SHA256SUMS`) **[repo]** `tools/make-release.sh`
  stay as they are.
- GitHub release assets are limited to 2 GiB each **[general]**: the raw 1.8 GB `system` fits barely; gzip
  keeps margin and saves download time. gzip because Android's Java has it (`GZIPInputStream`) **[general]**;
  the compressed size is **[to test]** (shared_blocks ext4, mostly full).

### Fetching (rate limits, no API key)
- Repo (Decided by the user 2026-12-16): `nipmarsh/VavaChroma`, fixed in the image.
- Check: `GET https://github.com/nipmarsh/VavaChroma/releases/download/ota-stable/ota.json` (+ `.sig`). This is a
  redirect to the asset, not an API call, so the 60 requests/hour/IP limit of `api.github.com` does not apply
  **[general]**. Changed 2026-12-19 (UI walk B2): the check first used `releases/latest/download/`, but the repo's
  latest release was the Android 9 Toolbox `v1.2` (no `ota.json`: every check failed), and any future Toolbox
  release, or GitHub's automatic "latest" choice (`v1.2` is semver-higher than `1.0.x`), would break every
  projector's check again. `ota-stable` is a fixed prerelease (never "latest") that holds only `ota.json` + `.sig`;
  publishing = re-uploading those two files (`--clobber`) after the release `v<version>` has its images. The images
  are fetched from `releases/download/v<version>/` (`OtaCheck.assetBase`, the version from the signed manifest).
  A 404/410 on `ota.json` (channel empty or withdrawn) is "nothing to install" (`NONE`, shown as up to date; a
  staged copy and partial downloads are kept); a 404 on the signature alone stays a failed check.
- Once a day at most (on by default, with an off switch in Settings; Decided by the user 2026-12-16), plus a
  manual "Check now" (with a short cool-down). `If-None-Match`/`ETag` where the CDN
  returns one **[general]**. On HTTP 403/429: back off to the next day, no retries in a loop.
- No GitHub token on the device, ever (a token in an image would be per-release secret data and leak).
- HTTPS only; follow redirects only to `github.com` and GitHub's asset hosts (`objects.githubusercontent.com`,
  `release-assets.githubusercontent.com`) **[general]**: list kept in the app, wrong host = abort.

### Verification (public key only)
- A **separate OTA signing key** (Decided by the user 2026-12-16; not the APK/platform/APEX release keys of
  `tools/aosp/sign-release.sh`, never read from this work) **[general]**: key separation. The private half is
  made on the user's Mac, kept offline with the other keys and never enters the repo; only
  the public half is built into the system image (`/system/etc/chroma/ota-pub.*`).
- Algorithm: Ed25519 (small, simple to verify in C) or ECDSA P-256 (in every Java provider) **[general]**.
  Ed25519 in Android 13's Java providers is **[to test]**; the root helper below verifies in C anyway.
- Order: signature of `ota.json` → `serial > current` and `current >= min_serial` → free space → download →
  sha256 of each compressed file → decompress → sha256 of each raw image → raw size equals the partition's
  expected size (`system` exactly 1,887,436,800 bytes; `boot` ≤ the 32 MiB `bootcmd` reads **[repo]**
  `bootcmd` in boot-fallback spec).
- The current `serial` is a build property (`ro.chroma.ota.serial`, new) of the running system. A downgrade is
  refused even with a valid signature. A broken release is fixed by a newer serial, never by going back.

### Who has the right to install (SELinux is permissive)
With SELinux permissive **[repo]**, property and file permissions are not a real fence **[general]**: any app
could set a trigger property. So the **root side re-verifies everything itself** and trusts nothing the app
says:
- Prism (UI, download, first checks) writes into `/data/chroma/ota/incoming/`.
- A root helper started by init (`on property:sys.chroma.ota=apply` → `exec ... root -- chroma-ota apply`,
  same pattern as `chroma-probe.rc`) moves the files into a root-only folder, then verifies the signature with
  the built-in public key, the serial, and every sha256 **from the moved copy** (no check-then-use gap). Only
  then does it act. The helper is a small static C program (32-bit, like `tools/bootlog/starter.c`) with a
  vendored Ed25519 verifier; toybox has `sha256sum` but no signature tool **[general]**.
- Any failure: delete the staged files, log one line, change nothing in MPOOL or 3rd_rw.

### Space and resume
- Download with HTTP `Range` + `If-Range`, keep `file.part` with the expected sha256 and size; resume after a
  drop or a restart **[general]** (GitHub's CDN supports ranges **[general]**). Wi-Fi or Ethernet only, pause
  while a video plays (projector bandwidth), never while in standby.
- Peak space on `/data` (approach A): compressed files (removed after decompress) + raw `system` 1.8 GB + raw
  `boot` + rollback copy of the current `system` and `boot` (1.8 GB + boot). About **3.7 GB + compressed
  size** at peak, 3.7 GB while waiting for the reboot. Checked with `StatFs` before starting and again by the
  helper; a margin of 500 MB stays free for the system. `/data` size is **[to test]**.
- Decided by the user 2026-12-16: if the space is not enough, the update **refuses** and asks the user to free
  space (it names how much is missing). The rollback copy is **always kept**; it is never dropped to make room.

### Rollback story
- The old `system` and `boot` are copied (read-only `dd` of the partitions, then sha256) into
  `/data/chroma/restore/` before anything is written. They are deleted only after the new system has reached
  boot_completed on two starts.
- The rollback relies on the existing boot fallback **[repo]**, which on a release device is **not installed
  and disarmed** today **[repo]**. Decided by the user 2026-12-16: the release USB install sets up
  `chroma_check`, armed only during an update. OTA therefore needs:
  `chroma_check` and the `bootcmd` change installed byte-identical by the release stick install (MBOOT `setenv`
  + `saveenv` inside the stick script, the env route), `/data/chroma/bootok` created during first setup and
  committed by a clean reboot, and `chroma_armed=1` only for the update window.
- Rollback restore writes only `system` and `boot` from `/data/chroma/restore/` (a two-partition variant of
  `mstar-pack.py oad-restore`, pre-built, dry-run tested, shipped in the image; never built on the device).

## Approaches

### A. Prism updater + staged OAD install from internal storage (USB-like, no stick) — CHOSEN (Decided by the user 2026-12-16)

Flow:
1. Prism checks, shows version/size/notes; the user chooses Download.
2. Download, resume, verify (above). Copy current `system`/`boot` to `/data/chroma/restore/`.
3. User chooses Install now. Prism sets `sys.chroma.ota=apply`.
4. Root helper re-verifies, writes `/data/vendor/3rd_rw/upgrade/MTKUpgrade.bin` = the signed
   `ota-apply-<ver>.bin` (script only; images stay in `/data`, as `oad-flash` does **[repo]**), with a
   `.chroma-ota` marker that `clean_oad` honours only if the file's sha256 matches the signed manifest.
5. Root helper sets the env with `mboot-env.py`'s rules (only `upgrade_mode=oad`, `MstarUpgrade_complete=0`,
   `OadUpgradeStatus` cleared, `chroma_armed=1`, `chroma_fail` cleared; both copies, CRC, read back; abort
   untouched if the copies differ). Then a normal, clean reboot (which also checkpoints the ext4 journal so
   MBOOT sees the new files **[repo]** boot-fallback "Facts").
6. MBOOT runs the script:
   - preflight first, before any write: `ext4filesize` of each staged file compared with the expected size
     (**[to test]** `itest` on `${filesize}`); a missing or short file stops the script here (no write, MBOOT
     marks ERROR, next start is the old system);
   - writes `boot`, then `system`, in 32 MiB chunks, with a `chroma_ota` progress marker after each partition
     (like `chroma_flash` **[repo]**);
   - overwrites its own 3rd_rw blocks with the rollback script of the same size (`@3rd_rw` **[repo]**), so a
     later fallback restores the old images instead of re-running the update;
   - `MstarUpgrade_complete=1`, `saveenv`, reset.
7. New Android: `bootok` token written at boot_completed **[repo]**. First good start (the apply marker says
   `done`): the helper deletes the staged images and shows INSTALLED, and the fallback **stays armed**
   (`chroma_armed=1`). It is **disarmed at the second good start (user decision 2026-12-17)**. Only then does
   the helper set `chroma_armed=0`, delete the rollback images and empty 3rd_rw/upgrade. In between,
   `chroma_check` still counts starts that do not reach boot_completed and rolls back after three.

Power loss:
- During download/verify/staging: nothing written; resume next time.
- After the env write, before the script writes: preflight or MBOOT ERROR → old system boots.
- During the `system` write (the long step): if MBOOT re-runs the file (`upgrade_mode` still `oad`,
  complete still `0`), the full overwrite is idempotent and finishes **[to test]**. If MBOOT gives up instead,
  the next start boots a half-written system, misses 3 tokens, and `chroma_check` starts an OAD again: the
  3rd_rw file is still the **update** script (it is only swapped at the end), so the update is re-run from the
  staged images. Either way it ends on the new system. Requires a fallback that is armed and present.
- Half-written `boot` making `bootcmd` hang before counting: **[to test]**; writing `boot` first keeps that
  window to seconds.

Trade-offs:
- + Uses only mechanisms already proven on this projector (OAD, `ext4partload` from part 29, in-place 3rd_rw
  overwrite, env writes with read-back, boot fallback).
- + No second copy of Android to maintain; no recovery partition; VAVA's recovery untouched.
- − Android writes MPOOL (only our listed env keys). The boot-fallback spec set "Android never writes the
  bootloader settings for this" as a goal; this approach breaks it for the trigger. Variant A2 below avoids it.
- − Needs the boot fallback installed and armed on release devices (new release-install work).
- − Needs about 3.7 GB free on `/data` **[to test]**.
- − The OAD screen during the write: what MBOOT shows, and how long a 1.8 GB eMMC write from `/data` takes,
  **[to test]**. Fans/thermal during the MBOOT phase: same as the stick install (already done many times),
  still logged in the first tests.

**Variant A2 (not chosen: the user decided on A, the projector writes the env) (MBOOT-side trigger, no Android env write):** `chroma_check` also loads a second byte of a
pre-created `/data/chroma/otaok` file; a byte that means "apply" makes MBOOT set `upgrade_mode=oad` itself.
+ Android never writes MPOOL. − New `chroma_check` text (must be dry-run tested byte for byte; a syntax error
in it stops every boot **[repo]** boot-fallback spec), and the 16 KiB/one-line limits of that variable.

### B. Recovery-based or direct partition writes from Android — not chosen

- **B1, our own recovery:** build a recovery for this device and write the `recovery` partition, then a
  classic OTA zip. − Writes a partition the restore relies on, replaces VAVA's recovery, and reopens the exact
  path the release blocks (`--update_package`) **[repo]** release-build spec "Alternatives left out". Larger
  build and test burden (recovery needs its own kernel/ramdisk; the kernel is VAVA's 4.9 arm64).
- **B2, live write from Android:** the method of `tools/write-system.sh` **[repo]**: stage, sha1 check,
  `stop`, `dd` to the system partition, sysrq reboot. Proven as a developer tool. − While `dd` runs the running
  system has lost its own `/system` (no program can start, as the script notes **[repo]**); a crash or power
  cut there needs the fallback or the stick; nothing in MBOOT can resume it.
- **A/B or Virtual A/B (`update_engine`):** impossible without a second slot or dynamic partitions **[repo]**
  research notes §1.

Trade-offs: + no MBOOT involvement (B2). − More risk than A for the same result; B1 also more work and a
weaker VAVA block. Not recommended.

### C. Notify-only + USB stick guide — not chosen (the user wants the real installer from the start)

Prism checks the signed manifest daily and shows "Version X is available", the notes, and the existing stick
guides (`docs/usb-install-{windows,macos,linux}.md` **[repo]**); the user installs with the stick and the
power button **[repo]** (memory usb-install-power-button).

Trade-offs: + no write path at all, nothing new in MBOOT/MPOOL, no `/data` space needs; it still tests the
GitHub channel, rate-limit behaviour, signature check and anti-rollback logic in the field. − The stick install
formats `/data` (user loses apps and settings) **[repo]** `pack-usb.py --format-data`; needs a computer and a
stick every time, which is what the user wants to avoid (memory ota-via-github-releases).

## Recommendation

**Approach A from the first public release** (Decided by the user 2026-12-16), over the signed channel
described above, with the projector writing the five env keys (`upgrade_mode`, `MstarUpgrade_complete`,
`OadUpgradeStatus`, `chroma_armed`, `chroma_fail`) under `mboot-env.py`'s rules.

1. The network, signature, serial and privacy parts are built as described; the update screen also covers the
   "available" notice, so the notify part of C comes for free.
2. Because the installer ships first, the four safety gates in "Release blockers" must pass before release:
   power-cut test, `/data` space measured, `chroma_check` on release installs (byte-identical tested text,
   armed only during an update), apply/rollback dry runs.
3. Space: refuse and ask the user to free space; the rollback copy is always kept.
4. B is dropped: B1 weakens the VAVA block and writes recovery; B2 has a window where nothing can recover by
   itself. A2 is not used.
5. The next step is the implementation plan (`superpowers:writing-plans`), including the Prism screen, the root
   helper, the apply and rollback scripts, the release-install change for `chroma_check`, and the VAVA "System
   update" entry opening our screen (release-build plan D3).

## Texts (approved by the user 2026-12-16, all 23 as written; 4 more approved 2026-12-17 (download end cases), plus status_waiting_network approved 2026-12-17 (download waits for Wi-Fi/Ethernet); status_restarting and notice_update_kept added 2026-12-18 (OTA re-run fix: shown just before the restart, and as the one-time notice after a failed update), WAITING FOR THE USER'S OK; translate into the 10 locales when building)

English strings for the Prism "Software update" screen, approved as written. They are written in all 10 locales (values, ar, de, es, fr, it, ja, pt, zh-rCN, zh-rTW).
No mention of eShare or WPS.

| Key | Proposed English |
|---|---|
| title | Software update |
| current_version | Installed version: %1$s |
| button_check | Check now |
| status_checking | Checking for updates... |
| status_up_to_date | Your projector is up to date. |
| status_available | Version %1$s is available (%2$s). |
| status_check_failed | Could not check for updates. Try again later. |
| button_release_notes | What's new |
| button_download | Download |
| status_downloading | Downloading... %1$d%% |
| button_pause | Pause |
| button_resume | Resume |
| status_verifying | Checking the download... |
| status_ready | Ready to install. |
| button_install | Install now |
| install_warning | The projector will restart and the update takes several minutes. Do not unplug it. |
| status_installing | Installing the update... Do not unplug the projector. |
| error_verify_failed | The download could not be verified and was deleted. |
| error_not_newer | This version is not newer than the one installed. |
| error_no_space | Not enough free space. Free %1$s and try again. |
| error_install_failed | The update could not be installed. Your previous version was kept. |
| error_restart_first | Restart the projector, then press Install now. |
| status_rolled_back | The update failed and the previous version was restored. |
| status_installed | Updated to version %1$s. |
| status_download_failed | The download stopped. Try again later. |
| status_withdrawn | This update is no longer available. |
| status_paused | Paused. |
| status_paused_watching | Paused while you watch. The download continues when you stop. |
| status_waiting_network | Waiting for the network... |
| setting_auto_check | Check for updates daily |
| setting_auto_check_summary | Contacts GitHub once a day to look for a new version. |
| status_restarting | Restarting to install... |
| notice_update_kept | The update could not be installed. Version %1$s was kept. |
| Help (short) | Updates come from the project's releases on GitHub. Checking and downloading let GitHub see your projector's internet address. Nothing else about your projector is sent. |

## Open questions for the user

Only one remains; the others were answered on 2026-12-16 (see "Decisions").

1. **User texts:** approve or change the English strings in "Texts for approval". The translations into the
   10 languages, the Help text and the disclaimer follow only after that approval.
