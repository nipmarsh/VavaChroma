# OTA from GitHub Releases: research notes (no code)

Status: notes only, 2026-12-14. Marked **[general]** = general knowledge, not checked in this repo or on the device.
Everything else cites a repo file.

## 1. Update paths on this device

The device is non-A/B: one `system`, `vendor`, `boot` and a `vbmeta_a` (`tools/mstar-pack.py`: `RESTORE_PARTS`).
There is no second slot to write into, so any update overwrites the running system.

| Path | Repo support | Notes |
|---|---|---|
| USB stick, `MstarUpgrade.bin`, power button | **Yes, the only shipped path** | `tools/mstar-pack.py install`, `tools/pack-usb.py`, README "Install". Writes `system` only (+ boot in test/release builds), formats cache/userdata (usb-backup spec). |
| MBOOT internal upgrade (OAD): `/upgrade/MTKUpgrade.bin` on `3rd_rw` (mmc part 19), triggered by env `upgrade_mode=oad` | **Yes, proven** | `tools/mboot-env.py oad-upgrade`; `mstar-pack.py oad-test / oad-script / oad-flash` (images read from `/data` on mmc part 29 with `ext4partload`). Used by the boot fallback (boot-fallback spec "Why") and tested end to end 2026-12-12. |
| Legacy AOSP recovery + OTA zip + updater binary | **Not used.** A `recovery` partition exists but is VAVA's Android 9 one (release-build spec, "The two ways VAVA updates"). It would install VAVA packages, not ours. | We even block `--update_package` in `RecoverySystemService` (release-build spec). Using it means building our own recovery and writing that partition: more risk, and the restore relies on it. |
| `update_engine` (A/B) | **Impossible** (non-A/B, single partitions). **[general]** Virtual A/B needs dynamic partitions; not present here. | |
| App that writes partitions itself (root `dd` to `/dev/block/.../by-name/system`) | No. `mboot-env.py` writes MPOOL this way, but only for tiny env blocks, with read-back verify. | Writing a mounted, running system partition is the riskiest option. Not recommended. |

Key fact for an OTA: **OAD is already a working "update from internal storage" mechanism.** Android stages images in
`/data`, sets `upgrade_mode=oad` (+ `MstarUpgrade_complete=0`), reboots, MBOOT runs the script and writes the
partitions with `mmc write.p`. The release build currently *removes* anything in `3rd_rw/upgrade` at each start and
resets OAD env items (release-build spec, "Decisions made during the build"), so an OTA must replace that guard with an
allow-list for our own updater only.

Tool limits learned: MBOOT stops at the first failed command (`mstar-pack.py` ~l.262), no `setexpr`, hush shell with
`if/test/itest/cmp/mw/ext4load/saveenv/reset` (boot-fallback spec "Facts"). Script header is 16 KiB
(`mstar-pack.py` `HEADER_SIZE`); OAD scripts have the same limit unless the usb-backup spec test shows otherwise.

## 2. Fetching from GitHub Releases

- **Release JSON** **[general]**: `GET https://api.github.com/repos/<owner>/<repo>/releases/latest` (unauthenticated,
  60 requests/hour per IP); fields `tag_name`, `prerelease`, `assets[].browser_download_url`, `assets[].size`,
  `assets[].digest` (newer API versions). Poll once a day, with `If-None-Match` ETag (a 304 does not count against
  the limit **[general]**). Assets over a CDN redirect: follow redirects, HTTPS only.
- **Current release shape** (`tools/make-release.sh`): APK, README-USB.txt, root kit zip, `SHA256SUMS`. The Android 13
  zip `chroma-android13-<version>.zip` and `SHA256SUMS` are listed in README ("Download"). An OTA needs a smaller
  asset than the 2.5 GB install file (see Recommendation).
- **Integrity**: `SHA256SUMS` alone only protects against corruption: it comes from the same place as the file.
  Add a **detached signature** (e.g. Ed25519 or the app-signing RSA) of a small manifest `ota.json`
  (version, min_version, partition list, size, sha256 of each image), and embed the **public** key in the system
  image. Our release keys exist in `tools/aosp/sign-release.sh` (`vendor/chroma/security`); **never read or reuse them
  from here**. Prefer a separate OTA signing key (**[general]**: key separation limits damage if one leaks).
  Check order: signature of manifest, then sha256 of each image, then size/free space, then `min_version` and
  an anti-rollback counter (never accept an older version).
- **Resuming**: **[general]** HTTP `Range` requests; GitHub's CDN supports them. Keep `file.part` + stored ETag/size,
  resume with `Range: bytes=N-` and `If-Range`; sha256 the whole file at the end. Download on Wi-Fi, ask user,
  and keep the old system untouched until the check passes.
- **Storage space**: the repo does **not** record `/data` or `/cache` sizes (checked README, specs, docs). Known sizes:
  `system` 1,887,436,800 bytes (1.8 GB), install file about 2.5 GB, 32 MiB RAM chunk (usb-backup spec,
  `mstar-pack.py`). The boot fallback already stores `/data/chroma/restore/*.img` on mmc part 29 (userdata), so
  `/data` is the natural staging area, not `/cache` (no MBOOT read of `/cache` is proven; `ext4partload mmc 0:29` is).
  To do: measure `df /data` on a real release device before choosing the format.

## 3. Safety and rollback

What MBOOT does today (cited):
- OAD or USB failure: MBOOT sets `upgrade_status=ERROR`, and the next boot clears `upgrade_mode`, so a bad or missing
  file cannot loop (`tools/mboot-env.py` docstring).
- A script stops at the first failed command, so an interrupted multi-partition write leaves a mix of old and new
  partitions. `mstar-pack.py` writes in `OAD_ORDER`: dtb, vbmeta_a, boot, recovery, tvservice, vendor, system.
- Boot fallback (boot-fallback spec, commits `00b6a0a`, `f036811`, `8fa72b2`): MBOOT keeps `chroma_cid` (5 ids) and
  `chroma_fail`; Android overwrites one byte of `/data/chroma/bootok` at boot_completed; 3 misses with
  `chroma_armed=1` set `upgrade_mode=oad` and restore the 7 partitions from `/data/chroma/restore/*.img`.
  Verified on the device (3 held-back boots restored Android 9).
- Gaps: boots that never reach `bootcmd` (misc `boot-bootloader`, kernel/init failure) are not counted
  ("Known gap"); Android 13 test only ran `chroma_check` once. A power cut while a partition is half written
  (`system` write is the longest, 1.8 GB) is **not** covered by the fallback because MBOOT is still inside the OAD script.
- The release build turns the fallback **off** (`--disarm`): the stick install formats `/data`, so there is nothing
  to restore (release-build spec). The way back is the backup stick (usb-backup spec).
- **Power loss in OAD** **[general / untested here]**: MBOOT re-reads env on next power-on. If `upgrade_mode` is still
  `oad` and `MstarUpgrade_complete` is still `0`, it most likely re-runs the script (resumable by design if the staged file is
  still there). Must be tested with a power cut during `system` write; the repo has no such result.

Proposed design (small, builds on what exists):
1. Updater app downloads and verifies into `/data/chroma/ota/`, then writes `ota-ready` with the manifest.
2. Before the OAD: keep the **current** images as rollback in `/data/chroma/restore/` (needs +1.8 GB for `system`;
   the old system must never be deleted before the new one boots).
3. Set OAD env with `mboot-env.py` logic (read both copies, CRC checked, write both, read back); only our
   `chroma_*`, `upgrade_mode`, `MstarUpgrade_complete` keys.
4. The OAD script writes the new images, sets `chroma_ota=pending`, resets.
5. New Android, at boot_completed, sets `ota=ok` through the existing `bootok` byte. If three starts miss, the existing
   `chroma_check` runs the restore of the old images. This needs `chroma_armed=1` in release builds, which the release
   spec turned off: the release must change that decision for OTA.
6. Never touch `MBOOT`, `MPOOL` (beyond own env keys), keys, factory, calibration (`NEVER` in `mstar-pack.py`).

## 4. Recommendation and main risks

**Recommendation**: OTA over **MBOOT OAD**, not recovery and not live `dd`. Stage in `/data`, verify (signature + sha256),
write only `system` (and `boot` when our starter changes) via an OAD script built by `mstar-pack.py`, with the
existing 5-id boot fallback re-armed for OTA and the old `system` kept for rollback. Use a small "system only"
asset rather than the 2.5 GB `MstarUpgrade.bin`. Ship the USB stick as the
last resort (already documented). Do it after the app rewrites (settings, power, inputs).

Three main risks:
1. **Power loss or failure mid-write** of `system`: the fallback does not cover it (MBOOT is in the script) and a
   half-written `system` needs the USB stick. Test a power cut during OAD first; consider writing a verified copy
   before switching (not possible without a second slot, so keep the stick as the documented answer).
2. **Fallback gaps and re-arming**: boots that never reach `bootcmd` are not counted; release builds have the
   fallback disarmed; any bad `chroma_check` text aborts `bootcmd`, and a bad MPOOL env write makes MBOOT use
   built-in settings that do not boot this Android (boot-fallback spec "Goals"). Only install byte-identical,
   dry-run-tested scripts.
3. **Security of the channel and of the OAD door**: an unsigned or downgraded update, or a leaked OTA key, lets anyone
   with network access write the system. Opening OAD for our updater also reopens the VAVA update path that the
   release guard closes. Require signed manifest, version counter, allow-list for our own app only, and keep the
   OTA key separate from the release keys.

Open items to measure: `/data` free space on a release device, OAD power-cut behaviour, MBOOT script header
limit for a larger script, whether `3rd_rw` can be written by our app under the `user` build.
