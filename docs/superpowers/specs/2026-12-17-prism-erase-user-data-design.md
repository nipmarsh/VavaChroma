# Prism "Restore Factory Settings": our own safe erase of user data

Date: 2026-12-17. Status: **design; look/wording choices decided by the user 2026-12-17** (nothing built). User decision of tonight: the
disabled General row "Restore Factory Settings" (`GeneralActivity.buildRoot`, `GeneralRows.disabled`,
`R.string.general_factory`) becomes our own erase of user data: confirm, restart, wipe only user data, come back
to first setup.

How claims are marked (same as the OTA draft):
- **[repo]** checked in this repo (file named).
- **[general]** general Android/Linux/eMMC knowledge, not checked on the projector.
- **[to test]** not known; needs a measurement or a device test before building.

## Intent

The owner can hand the projector on (sell it, give it away, start clean) without a computer and without a USB
stick. After the erase nobody can get their apps, accounts, Wi-Fi passwords, settings or files back, and the
projector starts in Prism's first setup, exactly as after a fresh USB install. It must be at least as safe as the
USB install: no path may end in VAVA's Android 9 recovery, in an MBOOT update, or in a projector that needs the
stick.

## Hard rules (from the user, restated as anti-goals)

1. Never VAVA's/MediaTek's factory reset, never VAVA's Android 9 recovery (no BCB `--wipe_data`, no
   `RecoverySystem.rebootWipeUserData`, no `MASTER_CLEAR`, no `reboot,recovery`).
2. Never touch `MBOOT`, `MBOOTBAK`, `keybin`, `tvcertificate`, `factory_a`, `eeprom_a`, `demura`/calibration,
   `tvconfig`, `optee`, `armfw`, `misc` **[repo]** (`NEVER` set in `tools/mstar-pack.py`). The erase writes **no**
   MBOOT env key at all (MPOOL is not even opened for writing; chroma-ota only reads it).
3. Nothing that can leave the projector unbootable without a USB reinstall. In particular: never hand a broken
   `/data` to Android's init (see "Why a broken /data is the worst case").
4. OTA state stays consistent: an armed or pending update/rollback is never broken.
5. The data is really gone, not hidden (no "delete the index, keep the blocks").

## Facts the design relies on

| Fact | Source |
|---|---|
| `/data` = `by-name/userdata` = `mmcblk0p29`, 26,902,140 KiB, **ext4, no encryption** (fstab flags `wait,quota,reservedsize=128M`; no `fileencryption`, no `encryptable`, no `formattable`, no `check`) | **[repo]** VAVA vendor fstab read from `backup/vendor.img`; partition sizes in `backup/device-info.txt` |
| `ro.crypto.state=unsupported` on VAVA's Android 9; our Android 13 uses the same vendor fstab | **[repo]** `backup/device-info.txt`; `chroma_tv_arm.mk` (vendor stays VAVA's) |
| `/cache` = `mmcblk0p24`, 1,024,000 KiB, ext4 (`noatime,nosuid,nodev`, `wait`) | **[repo]** fstab; `tools/bootlog/starter.c` `CACHE_DEV` |
| `3rd_rw` = `mmcblk0p20`/part 19 depending on counting, 30 MiB ext4 mounted **on top of** `/data/vendor/3rd_rw` (a separate partition: a format of userdata does not erase it) | **[repo]** fstab; OTA draft "Facts" |
| fstab also lists USB sticks as `voldmanaged=usb:auto`; `vold.has_adoptable=1` | **[repo]** fstab; `device-info.txt` |
| Our boot image's `/init` is `starter.c` (static, PID 1): it runs **before** Android's init, with `/data` not mounted; release builds use it with `-DNO_LOG` | **[repo]** `tools/bootlog/starter.c`, `build-boot-release.sh`; memory release-needs-own-boot |
| The USB install formats userdata by `mmc erase.p userdata` + writing only the non-zero runs of an empty `userdata.img` (Android 9 ext4 features, made once, kept in `usb-wipe/`) — Android 13 and MBOOT's `ext4load mmc 0:29` both work on that file system | **[repo]** `tools/mstar-pack.py` `restore --format-data`, `wipe-format`; `tools/pack-usb.py`; OTA draft (`ext4partload mmc 0:29`) |
| The boot fallback reads `/chroma/bootok` from userdata; it only acts when `chroma_armed=1`; a missing `bootok` is created on the first good start (the state after a stick install) | **[repo]** `chroma-ota.c` `CHECK_TEXT`; `chroma-probe.sh boot_token` |
| `chroma-ota` is the root helper: Prism-owned `incoming/REQUEST` + doorbell `sys.chroma.ota`, one run at a time (flock), init service per verb, restarts with `sys.powerctl reboot,ota` | **[repo]** `tools/ota/chroma-ota.c` header, `chroma-ota.rc` |
| MBOOT-armed test: `chroma_armed=1` or (`upgrade_mode=oad` and `MstarUpgrade_complete=0`) = `env_armed()`; files `pending`, `armed`, `oad-allow` in `/data/chroma/ota`; status words `STAGING`, `APPLYING`, `INSTALL_INCOMPLETE`, `ROLLBACK_INCOMPLETE` | **[repo]** `chroma-ota.c` (`env_armed`, `drop_apply_files`, `status(...)`) |
| Our frameworks patch refuses `--update_package` in `RecoverySystemService.setupOrClearBcb` but **still lets `--wipe_data` through** to VAVA's recovery | **[repo]** `tools/aosp/patches/frameworks-base.diff` ~line 700 |
| Rescue Party is off (`persist.sys.disable_rescue true`, every boot) | **[repo]** `chroma-probe.rc` |
| Test builds: network adb needs `/data/chroma/probe/adb_keys`; Wi-Fi comes from `/data/chroma/probe/WifiConfigStore.xml` | **[repo]** `chroma-probe.sh early` |
| `/data/chroma` holds, besides OTA: `a9data` (Android 9's whole `/data`), `other-<time>`, `probe`, `a16log`, `restore`, `bootok` | **[repo]** `chroma-probe.sh lock_chroma_dir`; boot-fallback spec |
| VAVA's dialog (GFSettings `layout/window_confirm`): icon, title `str_factory_reset_title` "Are you sure to restore factory Settings？", line `str_factory_reset_tip` "Restore the native system to the factory default", then a list with `str_confirm` "Confirm" / `str_cancel` "Cancel" | **[repo]** `aapt2 dump` of `prebuilt/vava9/GFSettings.apk.orig` |
| VAVA's Italian `str_cancel` is "Cancella" (= "Delete"); Prism copied it into five strings (list under "Italian Cancel fix"). Decided by the user 2026-12-17: Italian Cancel = **Annulla** everywhere in Prism | **[repo]** `Prism/res/values-it/*.xml` |
| What discard returns on this eMMC (zeros or not, `discard_zeroes_data`), whether secure trim/erase is supported (EXT_CSD `SEC_FEATURE_SUPPORT`), and how long a whole-partition discard takes | **[to test]** |
| Number of non-zero bytes and in-use metadata blocks of `usb-wipe/userdata.img` (size of the template) | **[to test]** (host, `dumpe2fs -h`, mstar-pack's zero scan) |
| Whether keystone/picture/light values live in `/data` or in the projector's own memory (SmcService/MCU, `tvconfig`) | **[to test]** (VAVA's Android 9 kept `persist.keystone.*` props, i.e. in `/data`; Prism writes keystone through SmcService) |

### Why a broken /data is the worst case

`/data` has no `formattable` flag. If Android 13's init cannot mount it, `fs_mgr`/init's `mount_all` handling
may reboot into recovery with `--wipe_data` **[general]** (`queue_fs_event` in init's builtins): that is VAVA's
Android 9 recovery, the forbidden path, and the MBOOT/recovery behaviour after it is unknown. So the wipe must
either finish with a mountable file system **before** Android's init runs, or not start at all. Everything below
follows from this.

## What holds user data, and what happens to it

| Place | Holds | Erase does |
|---|---|---|
| `userdata` (`/data`) | apps and their data, accounts, Wi-Fi networks, Bluetooth pairings (the remote too), Android settings, persistent properties, internal storage (`/data/media/0`: downloads, screenshots, screensavers), adoptable-storage keys, `/data/chroma/*` (incl. `a9data` = the owner's old Android 9 data, OTA folders, test logs) | **whole partition discarded and re-formatted** |
| `cache` (`/cache`) | Android 13 hardly uses it; old VAVA recovery logs, our test-build boot logs | every file deleted (except our erase state), then the freed space trimmed (FITRIM). Not re-formatted: a power cut during a cache format would also break Android's `mount_all` |
| `3rd_rw` (`/data/vendor/3rd_rw`) | VAVA vendor scratch: `dhcp_server`, `resolv.conf`, `upgrade/` (OAD door, emptied by `clean_oad`) | **not touched** (VAVA's partition, OAD door). Dry run lists its files read-only; if anything personal shows up, decide separately |
| USB sticks used as portable storage | the owner's files | not touched |
| A stick adopted as internal storage | encrypted with a key kept in `/data/misc/vold` | key erased → the stick becomes unreadable (shown as needing a format). Prism offers no adoption **[to test]** that no screen does |
| `tvconfig`, `factory_a`, SmcService/MCU memory | factory calibration; possibly light/picture/keystone values | not touched (hard rule 2). See open risk R6 |
| MBOOT env | our `chroma_*` keys, MBOOT's own | not touched |

After the erase, everything comes back the way a fresh USB install leaves it: Prism first setup (language,
remote pairing, network, screen adjustment, time zone), Prism as home, no Projectivy/Aptoide (optional downloads,
re-offered), eShare named "VAVA Chroma" again by `vava_apps_boot`, boot token re-created on the first good start.

## Approaches

### A. Our boot starter wipes before Android starts (pick)

`chroma-ota erase` (root) writes a small request file on `/cache` and restarts. At the next start our ramdisk
`/init` (`starter.c`), which already runs before Android's init and before `/data` is mounted, sees the request,
discards the whole userdata partition, writes the **same empty ext4** the USB install writes (template of
non-zero runs, kept in the system image), checks that the kernel mounts it, deletes the request, and hands over
to Android as always. Android's init then finds an empty `/data` and the device starts like after a stick
install.

- + `/data` is not in use: no open files, nothing half-deleted, no ordering games with init.rc.
- + Discard of the whole partition: old blocks are released by the eMMC, not just unlinked (really gone, see
  "Wipe step" for the strength levels).
- + Same file system bytes as the USB install: already proven with Android 13, `fs_mgr`'s quota/reserve tuning
  and MBOOT's `ext4load` (boot fallback, OTA rollback images).
- + No MBOOT env write, no recovery, no OAD.
- + Power-cut safe by construction: until the new file system is verified the request stays, and the next start
  simply does the whole wipe again before Android (idempotent).
- − Changes the boot image (`starter.c`): a release image needs the new `boot-release.img` (stick or OTA, both
  write boot) **[repo]**. The system image carries the template (a few MB **[to test]**).
- − The wipe runs behind MBOOT's boot logo, before any UI and before Android's fan control: must stay short (see
  "Hardware safety").

### B. Android-side wipe at the next start (post-fs-data / late-fs script) — not chosen

A script run by init right after `/data` is mounted deletes everything except a keep-list, then `fstrim /data`.
- + No boot image change.
- − `/data` is already mounted and in use: init.rc's own `post-fs-data` has created dirs and labels, vold, apexd,
  keystore and logd may hold files; deleting under them is fragile and differs per Android release.
- − A power cut mid-`rm -rf` leaves a half-deleted `/data` that Android **does** mount and boot (packages.xml
  pointing at deleted apps, accounts DB half gone): an inconsistent device instead of a retry.
- − Hundreds of thousands of unlinks are slow; "really gone" depends on fstrim reaching every freed block.

### C. Android's or VAVA's own paths — rejected

- **C1 `RecoverySystem.rebootWipeUserData` / `MASTER_CLEAR`:** goes to VAVA's Android 9 recovery. Forbidden.
- **C2 Our own recovery:** writes the `recovery` partition the USB restore relies on; rejected for the same
  reasons as in the OTA draft (B1).
- **C3 Let `fs_mgr` re-format (corrupt the superblock):** needs `formattable` in the fstab, which is VAVA's
  vendor fstab (we do not ship vendor). Without it the result is exactly "init cannot mount /data → recovery
  `--wipe_data`". Rejected as the most dangerous option.
- **C4 MBOOT OAD script (`mmc erase.p userdata` + template from `3rd_rw`), like `mstar-pack.py wipe-format`:**
  strongest erase (eMMC ERASE, proven on the stick), but needs the 5 MBOOT env keys armed, depends on the OAD
  power-cut behaviour that is still an OTA release blocker **[to test]**, and on a power cut MBOOT marks the
  update `ERROR` and does not retry (OTA draft "Facts"): userdata erased but not formatted → C3's failure.
  Kept as a later option if A's discard turns out weak (R2).

**Pick: A.** The trigger is a new verb of the existing root helper (`chroma-ota erase`), not a new helper: it
already has Prism's request-file authentication, the lock shared with stage/apply, the read-only MBOOT env
check, the status file Prism reads, and the reboot path.

## The flow

### 1. Prism (General → Restore Factory Settings)

- The row becomes a normal forward row (`GeneralRows.forward`, same label `general_factory`, VAVA's
  `str_menu_factory_reset`).
- OK opens a **confirmation card** in Prism's dark glass style, overlaying the screen (the same two-choice glass
  card as Network's IP confirm, `NetworkIpActivity` ~195): title, one body line, buttons **Confirm** / **Cancel**
  in VAVA's order. Focus starts on **Cancel** (T1, decided by the user 2026-12-17). Back = Cancel. **One** confirmation card, as VAVA had
  (T2, decided by the user 2026-12-17: no second "Erase everything?" step).
- Before showing it, Prism reads `/data/chroma/ota/status` (0644) and the request rules below. If an update is
  staged for install, armed or pending, it shows the **refusal card** instead (OK only).
- On Confirm:
  1. Prism stops its own OTA work (`OtaDownloadService`, `OtaCheckJob`) so no download writes into `incoming/`.
  2. Shows the **progress card** (no buttons; Back and Home ignored while it is up).
  3. Writes `incoming/REQUEST` = `erase\n` (its own uid, 0600, as for stage/apply) and sets
     `sys.chroma.ota=erase`.
  4. Waits up to 30 s. Normally the projector restarts. If `status` becomes `ERASE_REFUSED_UPDATE` → refusal
     card; any other `ERASE_*` refusal or the timeout → **failed card** ("Nothing was changed"), OK only, Prism
     restarts its OTA jobs.

### 2. Root helper: `chroma-ota erase` (new verb)

`chroma-ota.rc`: `service chroma-ota-erase /system/bin/chroma-ota erase` (same user/seclabel/oneshot as the
others) and `on property:sys.chroma.ota=erase → start chroma-ota-erase`.

Checks, each refusal = one log line, status `ERASE_REFUSED_<WHY>`, nothing written outside `/data/chroma/ota`:
1. The request file rules already in `chroma-ota.c` (Prism-owned regular file in Prism-owned `incoming/`,
   holding exactly `erase\n`; deleted when taken). `erase-dry` is accepted **only** when `ro.debuggable=1`.
2. Takes `/data/chroma/ota/.lock` (no stage/apply/clear can run at the same time).
3. **OTA state (hard rule 4) — refuse while anything is armed or pending:** `env_armed()` (MPOOL read only),
   `chroma_restore` marker set, files `pending`, `armed` or `oad-allow` present, or status `STAGING`,
   `APPLYING`, `INSTALL_INCOMPLETE`, `ROLLBACK_INCOMPLETE` → `ERASE_REFUSED_UPDATE`. Otherwise (idle, a finished
   install, a downloaded-but-not-applied update) the whole `/data/chroma/ota` is erased with everything else:
   the rollback copy belongs to an install that is already settled, and the next update makes a new one.
   Decision: **refuse, never keep `/data/chroma/ota` across the erase** — keeping 2 GB of images would need a
   second place to put them (cache is 1 GB) and a "delete all but" wipe, which breaks rules 3 and 5.
4. `/cache` is mounted read-write and has room; `/cache/chroma` is a real root-owned 0700 directory (made with
   the same no-follow rules as `/data/chroma/ota`).
5. Writes `/cache/chroma/erase.req` (root, 0600) = `chroma-erase 1 <real|dry> <nonce>\n` (16 random bytes, hex,
   from `/dev/urandom`) via a temp file, `fsync`, rename, `fsync` of the directory, read back.
6. Test builds only (`ro.debuggable=1`), real erase: copies `/data/chroma/probe/adb_keys` and
   `/data/chroma/probe/WifiConfigStore.xml` to `/cache/chroma/testkit/` (0600). Release: never.
7. Status `ERASE_ARMED`, then `sys.powerctl reboot,chroma-erase` (clean shutdown, `/data` journal flushed).
- `chroma-ota apply` and `stage` gain one refusal: `/cache/chroma/erase.req` exists → `REFUSED`.
- The header's "writes nothing outside /data/chroma/ota/" rule gets one more exception: `/cache/chroma/`.

### 3. Restart and the wipe step (`starter.c`, before Android's init)

New early step, in release and log builds, right after `devtmpfs`/`proc` and the eMMC wait (before the logger, so
log builds still catch the messages from `/dev/kmsg`). Mounts `sysfs` too, and `/cache` read-write.

No `erase.req` → unmount cache, continue as today (the only change on a normal start: one cache mount/unmount;
test builds already mount cache every start). Otherwise:

**Checks (nothing changed yet; any failure → `erase.req` renamed to `erase.failed`, `erase.result` =
`refused <reason>`, normal start):**
- request file regular, root-owned, 0600, under 256 bytes, exact format.
- `/sys/class/block/mmcblk0p29/uevent` says `PARTNAME=userdata` and `mmcblk0p24` says `PARTNAME=cache`
  (**never** act on a partition by number alone).
- userdata is not mounted (`/proc/mounts`); its size (`BLKGETSIZE64`) equals the template's recorded size.
- the template `/newroot/system/etc/chroma/userdata-empty.tpl` (system is mounted read-only first, as the
  hand-over already does) has the right magic, version and SHA-512 (tweetnacl's, already in `tools/ota/`).
- `erase.state` can be written and fsynced on cache (proves the flag can be cleared later).
- the attempt counter in `erase.state` for this nonce is below 5 (see failure handling).

**Dry run (`dry`):** logs every check above, the eMMC facts (`queue/discard_max_bytes`,
`queue/discard_granularity`, `queue/discard_zeroes_data`, EXT_CSD `SEC_FEATURE_SUPPORT` from debugfs if
present), the size of the template, times a `FITRIM` of `/cache` (non-destructive discard speed), then deletes
`erase.req`, writes `erase.result = dry ok …` and starts normally. It never opens userdata for writing.

**Real wipe:**
1. `erase.state` = `attempt <n> <nonce>`, fsync. — *point of no return is the next step.*
2. Discard the whole userdata partition in 256 MiB chunks: `BLKSECDISCARD` (eMMC secure trim/erase: the old
   data is purged), falling back to `BLKDISCARD` for all remaining chunks if it is unsupported or the first
   chunk takes over 10 s. Progress lines to kmsg. If **both** are unsupported on the first chunk → nothing was
   changed yet: refuse (`no-discard`), no slow zero-fill at the boot logo (see Hardware safety).
3. Zero the template's **in-use metadata ranges** (inode tables, bitmaps, journal, reserved GDT; listed in the
   template) with `BLKZEROOUT`, because a plain discard does not promise zeros **[general]**; then write the
   template's non-zero runs with `pwrite`, `fdatasync`, `BLKFLSBUF`.
4. Read back every run and compare; mount userdata as ext4 (kernel) on `/mnt`, check it holds only
   `lost+found` (+ whatever the template holds), write `/mnt/chroma/erase-done` = nonce, fsync, unmount.
   Any failure → back to step 2 once within this start; a second failure → restart the projector (the request
   is still there, the next start tries again).
5. `erase.state` = `data-done <nonce>`, fsync.
6. Cache: delete every file and folder except `/cache/chroma/erase.*`, `/cache/chroma/testkit` and
   `lost+found`; `FITRIM` on `/cache`.
7. Delete `erase.req` and `erase.state`; write `erase.result` = `done <attempts> <seconds> <secdiscard|discard>`
   (no private data); fsync; unmount cache; continue the normal hand-over.

### 4. First start after the erase (Android)

- `chroma-probe.sh early`: if `/cache/chroma/erase.req` still exists here, the starter did not handle it (an
  older boot image without the erase code, or the request was written but the starter refused): delete it, so
  a later boot image can never wipe by surprise; note `ERASE_FAILED` for Prism.
- Test builds only: if `/cache/chroma/testkit/` exists and `/data/chroma/probe/adb_keys` does not, copy both
  files to `/data/chroma/probe/` (root 0700/0600), delete the testkit, log `testkit restored`. The existing
  `early` code then installs adb_keys and the Wi-Fi config as today → network adb is back. Release builds never
  read the testkit (and chroma-ota never writes one there).
- `chroma-ota booted` (runs last): reads `/cache/chroma/erase.result`. `done` → nothing to show (first setup is
  the result). `refused …` or `ERASE_FAILED` with `/data` intact → status `ERASE_FAILED`; Prism shows the failed
  card once at its next start. Then `erase.result` is deleted.
  Pre-release fix 2026-12-19: every start after a request ends an `ERASE_ARMED` status: `dry ok …` →
  `ERASE_DRY_OK`, `failed <step> <n>` → `ERASE_STOPPED <step> <n>`, `done …` → `ERASE_DONE` (only over
  `ERASE_ARMED`), no result and no request waiting → `ERASE_NO_RESULT`. Prism shows nothing for these words.
  Test builds: the starter leaves this start's kernel log in `/cache/chroma/erase.kmsg` after any handled request;
  it stays until the next `chroma-ota erase` removes it. Release builds never write it.
- `prism_setup`: `prism_setup_done`, `prism_setup_step` and `general_language` are all unset → SetupActivity is
  enabled → **first setup** **[repo]** `chroma-probe.sh prism_setup`.
- `boot_token` creates `/data/chroma/bootok` on the first good start, as after a stick install.

### 5. Closing the other doors to a factory reset (same change set)

Because an erase entry now exists, the old ones must not stay as a second, forbidden way:
- `RecoverySystemService.setupOrClearBcb`: also refuse `--wipe_data` and `--prompt_and_wipe_data` (today's patch
  explicitly lets `--wipe_data` through). Then `MASTER_CLEAR`/`FACTORY_RESET` broadcasts, GFSettings' own reset
  menu (still installed) and `DevicePolicyManager.wipeData` all fail with a log line instead of reaching VAVA's
  recovery. They are **not** redirected to our erase (Prism's card is the only entry, with its confirmation).
- Rescue Party stays off (`persist.sys.disable_rescue`), also in release.
- `reboot,recovery` from `PowerManager` (no wipe by itself, but opens VAVA's recovery menu): out of scope here,
  noted as open risk R7.

## Failure handling

| What happens | Result |
|---|---|
| Helper refuses (OTA pending, request bad, cache not writable) | nothing written outside `/data/chroma/ota`; Prism shows the refusal or failed card |
| Power cut after the request, before the starter runs | request still there → wipe at the next start |
| Power cut during the checks | nothing changed; request still there → next start |
| Power cut during discard/zero/template write (userdata garbage) | request + `attempt n` still there → the starter redoes the whole wipe **before** Android's init; Android never sees the broken `/data` |
| Power cut after `data-done`, during cache clean-up | next start: state `data-done` with the same nonce (and `/data/chroma/erase-done` = nonce) → userdata is **not** wiped again; only the cache clean-up and flag removal are redone |
| Cache (named cache) does not mount, or `/cache/chroma` unusable, at a start (pre-release fix I5) | the state cannot be read: userdata mounts as ext4 (read-only probe) → Android starts; else a standby restart (no ON loop), nothing written; each wake-up looks again; a USB reinstall if cache stays broken |
| Flag cannot be deleted (cache read-only after `data-done`) | starter hands over anyway (userdata is valid); next starts see `erase-done` = nonce on `/data` → never wipe again; `chroma-probe early` deletes the leftover request. **No wipe loop.** |
| Boot image without erase code finds the request | ignored by that starter; `chroma-probe early` deletes it → it can never fire later |
| Checks fail 5 times for the same nonce before the point of no return | renamed `erase.failed`, normal start, Prism shows "could not erase, nothing changed" |
| Writes fail repeatedly **after** the point of no return | the starter keeps retrying at each start and never hands over a broken `/data` (that would lead to VAVA's recovery). This only happens if the eMMC can no longer write — a hardware fault where the USB stick is needed anyway (residual risk R4) |
| OTA armed between request and restart | impossible: erase and apply share the lock, apply/stage refuse while `erase.req` exists, and erase refuses while anything is armed |
| Boot fallback (`chroma_check`) after the wipe | `bootok` missing → MBOOT counts a miss per start until `boot_token` re-creates it; it only acts with `chroma_armed=1`, which the erase required to be off |

## Hardware safety

The wipe runs before Android's fan/thermal control, at MBOOT's boot logo. The USB install also runs for minutes
at the MBOOT stage, so short runs are covered by that precedent, but the erase must stay short:
- whole-partition discard only; no full-partition zero-fill fallback (refuse instead);
- `BLKZEROOUT` only on the template's in-use ranges (size **[to test]**, expected tens to a few hundred MB);
- the dry run measures the discard speed (FITRIM on cache) and the template size first. If a real wipe would
  take more than ~2 minutes, stop and revisit before any real wipe.
- During the device test, watch fan noise and the live `AT+Temperature` logs on the first start after the wipe
  (memory: hardware-safety-fan-thermal).

## Network ADB on test builds after a wipe

Release: no adb, by design (memory: release-adb-off-by-default). Test builds: the testkit (adb_keys +
WifiConfigStore.xml) crosses the wipe on `/cache` and is put back by `chroma-probe early`, so the projector is
back on the network and reachable with `adb` without the remote. To test the release behaviour (Wi-Fi really
gone) on a test build, a second request word `erase-bare` (debuggable only) skips the testkit; that test then
needs first setup done with the remote (by the user) or a USB reinstall of a test build.

## Testing it safely, step by step

0. **Host tests first** (no device): `tools/tests/test_chroma_ota.py` for the `erase` verb (every refusal,
   lock, request rules, OTA-pending matrix, testkit only when debuggable); a host build of the starter's wipe
   routine (`-DHOST_TEST`, file-backed "partition", discard = hole punch) applied to a sparse file of the exact
   userdata size, then `cmp` against `usb-wipe/userdata.img` and `e2fsck -fn`; power-cut simulation (kill the
   routine at each step, rerun, same final bytes); template generator test (`tools/make-erase-template.py`:
   non-zero runs + in-use ranges from `dumpe2fs`, size equals the partition).
1. **Read-only facts on the projector** (test build, adb): `/sys/block/mmcblk0/queue/discard_*`, EXT_CSD
   `SEC_FEATURE_SUPPORT` (debugfs), `ls -laR /data/vendor/3rd_rw`, `/data` and `/cache` usage, where keystone
   values live (R6). Nothing written.
2. **On-device dry run of the routine on a loop device:** the wipe routine built as a standalone test binary,
   run by adb root on a small loop file in `/data/local/tmp` with a small template made with the same ext4
   features; mount it, `e2fsck`. Exercises the real kernel/eMMC-free path on ARM.
3. **Starter dry run:** test boot image with the new starter + a system image with the template; request
   `erase-dry` from adb (REQUEST written as Prism's uid). Restart; read `erase.result` and the boot log
   (`/cache/chroma-boot.log`); check userdata untouched (a marker file still there), cache untouched.
4. **Prism card dry run:** the card's Confirm wired to `erase-dry` on test builds behind a developer switch;
   screencap of each card (adb screencap; camera only if black). Check the refusal card with a fake pending
   update (test-driver state) and the timeout path.
5. **One real wipe, only after the user's explicit OK**, with: the USB install stick ready (it formats userdata
   and restores a working system); a copy of `/data/chroma/a9data`, `/data/chroma/probe` and anything else the
   user wants kept pulled to the Mac first (the test projector's `/data` holds the owner's old Android 9 data);
   a **canary**: a 4 MiB random file `/data/chroma/erase-canary`, its physical extents (FIEMAP, as chroma-ota
   already does) and hash saved on the Mac. Then: Prism → Restore Factory Settings → Confirm (testkit on).
   Afterwards check: first setup on screen (screencap), `erase.result` (path used, seconds), no third-party
   packages, no accounts, `/data/media/0` empty, Bluetooth bonds empty, `prism_setup_done` unset, `bootok`
   re-created, `/data/vendor/3rd_rw` mounted, AirPlay/eShare and SmcService/fans working, and the canary's raw
   sectors read from `/dev/block/mmcblk0p29` no longer match its hash (really gone).
6. Power-cut test (with the user's OK, stick ready): cut power during step 2 of the wipe on the test projector
   (needs a test-only delay in the starter to make the window wide enough), confirm the next start finishes the
   wipe and boots to first setup.
7. Release image test before the public release: the same real wipe on a release build (`erase`, no testkit),
   first setup done by the user with the remote; adb stays off.

## Draft user-visible texts (for approval)

English is drafted to mirror VAVA's dialog (title + one line + Confirm/Cancel). The body names what is erased
(the user's decision lists it); VAVA's line was "Restore the native system to the factory default". Translations
use VAVA's wording where it existed and was right. Texts as drafted below are **approved by the user 2026-12-17** (title "Restore factory settings?", body naming what is
erased). Italian "Cancel" is **Annulla**, not VAVA's "Cancella" (which means "Delete"), here and in every Prism
screen (see "Italian Cancel fix").

| id | en |
|---|---|
| `general_factory` (row, exists) | Restore Factory Settings |
| `general_factory_title` | Restore factory settings? |
| `general_factory_body` | Everything on the projector will be erased: apps, accounts, Wi-Fi networks, settings and files. This cannot be undone. |
| `general_factory_confirm` | Confirm |
| `general_factory_cancel` | Cancel |
| `general_factory_progress` | Erasing... Do not unplug the projector. |
| `general_factory_refused_update` | An update is being installed. Try again when it has finished. |
| `general_factory_failed` | Could not erase. Nothing was changed. |
| `general_factory_ok` | OK |

### fr
- title: Restaurer les paramètres d'usine ?
- body: Tout le contenu du projecteur sera effacé : applications, comptes, réseaux Wi-Fi, paramètres et fichiers. Cette action est irréversible.
- confirm / cancel: Confirmer / Annuler
- progress: Effacement... Ne débranchez pas le projecteur.
- refused_update: Une mise à jour est en cours d'installation. Réessayez quand elle sera terminée.
- failed: Effacement impossible. Rien n'a été modifié.
- ok: OK

### de
- title: Werkseinstellungen wiederherstellen?
- body: Alles auf dem Projektor wird gelöscht: Apps, Konten, WLAN-Netze, Einstellungen und Dateien. Dies kann nicht rückgängig gemacht werden.
- confirm / cancel: Bestätigen / Abbrechen
- progress: Wird gelöscht... Projektor nicht vom Strom trennen.
- refused_update: Ein Update wird installiert. Versuchen Sie es erneut, wenn es abgeschlossen ist.
- failed: Löschen nicht möglich. Es wurde nichts geändert.
- ok: OK

### es
- title: ¿Restaurar la configuración de fábrica?
- body: Se borrará todo el contenido del proyector: aplicaciones, cuentas, redes Wi-Fi, ajustes y archivos. No se puede deshacer.
- confirm / cancel: Confirmar / Cancelar
- progress: Borrando... No desenchufe el proyector.
- refused_update: Se está instalando una actualización. Vuelva a intentarlo cuando haya terminado.
- failed: No se pudo borrar. No se ha cambiado nada.
- ok: Aceptar

### it
- title: Ripristinare le impostazioni predefinite?
- body: Tutto il contenuto del proiettore verrà cancellato: app, account, reti Wi-Fi, impostazioni e file. L'operazione non può essere annullata.
- confirm / cancel: Conferma / Annulla
- progress: Cancellazione in corso... Non scollegare il proiettore.
- refused_update: È in corso l'installazione di un aggiornamento. Riprova al termine.
- failed: Impossibile cancellare. Non è stato modificato nulla.
- ok: OK

### pt (Portugal, as VAVA's)
- title: Restaurar as predefinições?
- body: Todo o conteúdo do projetor será apagado: aplicações, contas, redes Wi-Fi, definições e ficheiros. Esta ação não pode ser anulada.
- confirm / cancel: Confirmar / Cancelar
- progress: A apagar... Não desligue o projetor da corrente.
- refused_update: Está a ser instalada uma atualização. Tente novamente quando terminar.
- failed: Não foi possível apagar. Nada foi alterado.
- ok: OK

### ja
- title: 工場出荷状態にリセットしますか？
- body: プロジェクター内のすべてのデータ（アプリ、アカウント、Wi-Fi ネットワーク、設定、ファイル）が消去されます。この操作は元に戻せません。
- confirm / cancel: 確定 / キャンセル
- progress: 消去しています... プロジェクターの電源プラグを抜かないでください。
- refused_update: アップデートをインストールしています。完了してからもう一度お試しください。
- failed: 消去できませんでした。何も変更されていません。
- ok: OK

### zh-rCN
- title: 确定恢复出厂设置？
- body: 投影仪上的所有内容（应用、帐户、Wi-Fi 网络、设置和文件）都将被清除。此操作无法撤消。
- confirm / cancel: 确认 / 取消
- progress: 正在清除... 请勿拔下投影仪电源。
- refused_update: 正在安装更新。请在更新完成后重试。
- failed: 无法清除。未做任何更改。
- ok: 确定

### zh-rTW
- title: 確定要恢復出廠設定？
- body: 投影機上的所有內容（應用程式、帳戶、Wi-Fi 網路、設定和檔案）都將被清除。此操作無法復原。
- confirm / cancel: 確認 / 取消
- progress: 正在清除... 請勿拔下投影機電源。
- refused_update: 正在安裝更新。請在更新完成後再試一次。
- failed: 無法清除。未做任何變更。
- ok: 確定

### ar
- title: هل تريد استعادة إعدادات المصنع؟
- body: سيتم مسح كل ما على جهاز العرض: التطبيقات والحسابات وشبكات Wi-Fi والإعدادات والملفات. لا يمكن التراجع عن ذلك.
- confirm / cancel: تأكيد / إلغاء
- progress: جارٍ المسح... لا تفصل جهاز العرض عن الكهرباء.
- refused_update: يجري تثبيت تحديث. حاول مرة أخرى بعد اكتماله.
- failed: تعذّر المسح. لم يتم تغيير أي شيء.
- ok: موافق

## Italian Cancel fix (decided by the user 2026-12-17: "Annulla" everywhere in Prism)

Found by grepping `tools/aosp/device/chroma/apps/Prism/res/values-it*/` (only `values-it` exists). Still "Cancella"
(5 strings, to change to "Annulla"):

| file | key | now |
|---|---|---|
| `res/values-it/strings_audio.xml` (line 10) | `audio_cancel` | Cancella |
| `res/values-it/strings_bluetooth.xml` (line 24) | `bt_cancel` | Cancella |
| `res/values-it/strings_about.xml` (line 22) | `about_cancel` | Cancella |
| `res/values-it/strings_image.xml` (line 53) | `image_cancel` | Cancella |
| `res/values-it/strings_network.xml` (line 20) | `network_cancel` | Cancella |

Already correct ("Annulla"): `media_cancel` (`strings_media.xml`), `remote_overlay_cancel` (`strings_remote.xml`),
`str_cancel` (`strings_power.xml`). Not Cancel buttons, left alone: `bt_cancel_pair` "Annulla associazione",
`cancel_timing` "Annulla tempistica". The new `general_factory_cancel` uses "Annulla". The Toolbox spec's Italian
table reuses `str_cancel`, so it follows.

## Taste choices (decided by the user 2026-12-17)

- **T1 focus:** **Decided by the user 2026-12-17: starts on Cancel** (a stray OK press never erases).
- **T2 steps:** **Decided by the user 2026-12-17: ONE confirmation card**, like VAVA.
- **T3 buttons:** not asked, VAVA's word stands: **Confirm** / Cancel (mirrors VAVA, translations exist).
- **T4 body:** **Decided by the user 2026-12-17: texts as drafted** (title "Restore factory settings?", body names what is erased).

## Open risks

- **R1 Template size and features** **[to test]:** the non-zero runs and in-use ranges of `usb-wipe/userdata.img`
  decide the system-image cost and the zeroing time. If the in-use ranges are large (non-lazy inode tables),
  either remake the template with lazy init (then re-prove Android 13 + MBOOT `ext4load` on it) or accept a
  longer wipe.
- **R2 Strength of discard** **[to test]:** if the eMMC has no secure trim/erase and a plain discard still lets
  the canary be read back, "really gone" is not met. Fallbacks: C4 (MBOOT `mmc erase.p`) or zeroing only the
  blocks in use before the wipe (needs a block list made from the old file system). Decide after step 1/5.
- **R3 Same partition size on every Chroma:** the template is size-specific. The stick install already assumes
  VAVA's fixed table; the starter refuses on a mismatch (safe, but the feature then does not work there).
- **R4 eMMC write failure after the point of no return:** the starter retries forever rather than hand over a
  broken `/data` → USB reinstall needed. Hardware fault; same exposure as any write.
- **R5 Fresh `/data` details:** `/data/vendor/3rd_rw` must be mountable on the new file system (it works after
  a stick install with the same template, so expected fine); first start after the erase is slower (package
  scan, dexopt) **[to test]** how long.
- **R6 Settings outside `/data`:** light, picture, keystone or audio values kept by SmcService/MCU or
  `tvconfig` survive the erase (we must not touch those partitions). If the user expects them reset, Prism would
  have to call the existing per-screen "Reset" paths after setup — a separate decision.
- **R7 Other doors:** `--wipe_data` refusal closes MASTER_CLEAR/GFSettings/DPM; `reboot,recovery` still opens
  VAVA's recovery menu (where a user could pick its wipe with the remote). Separate hardening task.
- **R8 Cache mount on every release start:** new for release builds (test builds do it already). A corrupt
  cache only skips the check (no wipe, Android's own `mount_all` behaves as today).
- **R9 Boot image dependency:** an older `boot-release.img` (USB stick of an earlier release) ignores the
  request; `chroma-probe early` cleans it, Prism says it failed. Prism must only enable the row when the running
  boot image supports it (e.g. a property the starter sets via the kernel command line is not possible; use a
  version marker file the starter leaves on cache at each start) **[to decide in the plan]**.
