# On-device boot build (release-build D1 / Q36): design + plan

Date: 2026-12-19. **Status: PARKED.** Not needed for 1.0.0.

Why parked: release-build plan D1 ("no kernel in the zip; the Toolbox builds the boot image on the projector from
the user's own boot partition", Q36, 2026-12-16 22:44) was **reversed by the user on 2026-12-17 13:53**: "I do not
care about shipping the kernel, so do it" (`.superpowers/sdd/night-1217/decisions-for-user.md` Q36 lines,
`.superpowers/sdd/2026-12-17-ota-github/progress.md` 13:53, memory `public-release-after-rewrites`). The public zip
and OTA assets ship `boot-release.img` (VAVA's unmodified 4.9.118 kernel + our ramdisk) with `docs/release/NOTICE`.
`tools/make-release-a13.sh` now defaults to that (2026-12-19); `--no-kernel` stays only for this parked design.

Nothing of this design is implemented (searched `app/`, Prism, `tools/`, specs and ledgers on 2026-12-19: only the
`--no-kernel` pack mode and `docs/release/NOTICE.no-kernel` exist). It is written down so it can start at once if the
user ever wants kernel-free release files (for example after a takedown request).

## Facts it rests on

- VAVA's stock boot image cannot start Android 13 (memory `release-needs-own-boot`): its kernel mounts `system`
  read-write, our `shared_blocks` image refuses that. A `system`-only install stops at the VAVA logo.
- VAVA's boot partition holds a v1 boot header, the kernel and **no ramdisk** (`mkboot.py` asserts `rs == 0`,
  `ss == 0`, `hv == 1`, no recovery dtbo). `boot-release.img` = that header and kernel + our ramdisk (`starter.c`
  built `-DNO_LOG`, plus `erase.c` and `tweetnacl.c`), built by `tools/bootlog/mkboot.py`.
- The output is deterministic: same kernel + same ramdisk gives the same bytes. So the result of an on-device build
  can be checked against a SHA-256 we compute at release time from our own copy, without shipping the image.
- The Android 9 Toolbox already writes an `MstarUpgrade.bin` from a header template and partition payloads at fixed
  offsets (`app/assets/restore-header.bin`, `restore-layout.txt`, `restore-tail.bin.gz`), proven on the device.

## Safety rules (hard)

1. Never open MBOOT, MPOOL, misc, keys (keybin, tvcertificate), factory or calibration partitions, read or write.
2. On the projector the only partition opened is `boot`, **read-only**. Android never writes a partition in this
   design: the boot partition is written only by MBOOT's USB install script, exactly as today.
3. Refuse any boot partition that is not a known VAVA boot: header magic `ANDROID!`, header v1, page size, no ramdisk
   and no second stage, and the kernel's SHA-256 in an allowlist of known VAVA kernels (hashes only, shipped in the
   APK). Unknown kernel, or a boot that already holds a ramdisk whose kernel hash is unknown: refuse with a plain
   message, change nothing.
4. Verify before anything is usable: the built image's SHA-256 must equal the expected release boot hash paired with
   that kernel hash (allowlist rows `kernel_sha256 -> boot_release_sha256`). After writing it to the stick, read it
   back and compare again.
5. An unprepared install file can never run: the release ships it as `MstarUpgrade-system.bin` (MBOOT reads only
   `MstarUpgrade.bin` at the stick root). Only the Toolbox, after step 4 passed, renames it to `MstarUpgrade.bin`.
6. Nothing per-device leaves the stick; the built boot image lives only on the user's stick.

## Design

**Where:** the Android 9 Toolbox (`app/`, stick APK), right after "Back up to USB" (the user has root there through
LocalAdb + `su`, as the backup uses). It must run before the install: once `system` is Android 13 and boot is stock,
nothing starts. A13 side (Prism) is not needed for the first install; for OTA see "Later".

**Release file (host):** `make-release-a13.sh --no-kernel` packs `MstarUpgrade-system.bin` with `mstar-pack.py
restore --parts=system,boot --boot-slot=SIZE`: the script writes `boot` from a fixed-size slot (the partition size,
32 MiB, like the restore layout) filled with zeros, and its layout (`boot-slot OFFSET SIZE`) goes to a small text file
`boot-slot.txt` in the zip. The zip also carries `boot-allow.txt` (kernel hash -> release boot hash; hashes only).

**Toolbox row "Prepare the Android 13 install"** (after the backup is ticked done):
1. Find `MstarUpgrade-system.bin`, `boot-slot.txt`, `boot-allow.txt` at the stick root; check the zip's
   `SHA256SUMS` line for the install file was matched by the user (README step 1) — the Toolbox re-hashes only the
   header region it will not change.
2. `su 0 cat /dev/block/by-name/boot` (read-only) to the app's private folder; parse the header (pure Java,
   unit-tested); apply rule 3.
3. Build: kernel + header from step 2, our ramdisk from the APK asset `boot-ramdisk.cpio.gz` (SHA-256 pinned in the
   APK), header fields `ramdisk_size` and the `id` SHA-1 recomputed exactly as `mkboot.py` does.
4. Rule 4 check; write the image into the slot with one `pwrite` at the slot offset; fsync; read back; compare.
5. Rename `MstarUpgrade-system.bin` to `MstarUpgrade.bin`; show "Ready: start the projector holding its power
   button" (same wording as the README).
Any failure: delete nothing on the stick except the half-written slot (re-zeroed), keep the file name unprepared, show
the failing check.

**Header CRC:** the slot is payload, not script, so the script header CRC (`hcrc` in the restore layout) does not
change. [to test] whether MStar checks a payload CRC for `filepartload` regions: the restore template already fills
payloads after packing, which says no; confirm with the device dry run (plan task 6).

## Plan (only if un-parked)

1. **Host (tests first, `tools/tests/test_boot_slot.py`):** `build-boot-release.sh` also prints the kernel SHA-256;
   a script writes `boot-allow.txt`; `mstar-pack.py --boot-slot` writes a zero slot + `boot-slot.txt`; audit rule
   `no_kernel_bytes` fails if the `--no-kernel` zip holds the kernel (search for the kernel hash in 1 MiB windows).
2. **Toolbox core (pure Java, host JUnit):** `BootImage.parse`, `BootImage.build(kernelPart, ramdisk)`, allowlist
   check; synthetic images; byte-identical to `mkboot.py` output on the same inputs (cross test).
3. **Toolbox UI row + slot writer:** one screen, the 5 steps above, status file like the backup.
4. **`make-release-a13.sh --no-kernel`:** pack with the slot, ship `MstarUpgrade-system.bin`, `boot-slot.txt`,
   `boot-allow.txt`, `NOTICE.no-kernel`; README-USB and the three install guides gain the Toolbox step.
5. **OTA (`tools/ota`, other owner):** assets without boot; the helper keeps the running boot unless the ramdisk
   changes; then it rebuilds on the device with the same checks (root helper, read `boot`, write only through the
   existing OAD script). Separate design.
6. **Device test (user present, backup stick at hand, fans/`AT+Temperature` watched):** build on A9, compare hash,
   install, first start; then a negative test with a modified allowlist (must refuse, stick unchanged).

Cost of the parked path if revived: about one day of host work plus one user-present install.
