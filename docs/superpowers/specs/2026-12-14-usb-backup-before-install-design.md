# Backup of VAVA's Android 9 on the USB key, before the Android 13 install

Date: 2026-12-14. Status: design, waiting for approval.

## Why

The public release replaces VAVA's Android 9 with our Android TV 13. An end user must be able to go back to
VAVA's system without a computer, ADB or root, and without depending on anyone else's copy of VAVA's files
(VAVA's software is proprietary: we can never ship it). The only copy they can rely on is one made from their
own projector, before anything is written.

## Goals

- The install key makes the backup itself, as its first step, every time: the user cannot skip or forget it.
- If the backup cannot be made and checked, nothing on the projector is written: the projector restarts into
  Android 9 unchanged, and the user is told why (on the screen if possible, otherwise in the key's log file).
- The backup lands on the same USB key, in a folder of its own, as ordinary files the user can copy to a
  computer and keep.
- A restore file in the release puts the backup back: the projector is then VAVA's Android 9, as after a
  factory reset.

## Non-goals

- Backing up the user's Android 9 apps, accounts and settings (userdata). It is large (several GB), holds
  private data, and the Android 13 install wipes it anyway. The user is told this before installing.
- A backup of Android 13 (apps, settings): a separate project, later, probably from the Toolbox.
- A Toolbox feature on Android 9: an app without root cannot read the partitions.
- Filling the internal boot-failure fallback (/data/chroma/restore) from this backup: possible later, not
  part of this work.

## Anti-goals (a failure even if it "works")

- Writing any partition on the projector before the backup is complete and checked.
- Reading or writing keys, calibration, factory, MBOOT/MPOOL or the env beyond our own chroma_* variables
  (same NEVER list as tools/mstar-pack.py).
- A backup that silently differs from the projector (a bad USB key, a full key, a write error).
- Asking the user to type commands, open the case or use a computer for the normal path.

## What the install changes today (so what must be saved)

`mstar-pack.py install` writes the **system** partition only, erases **misc**, and formats **cache** and
**userdata** empty. boot, vendor, recovery, dtb, vbmeta and tvservice stay VAVA's. So the backup is:

- `system` (1,887,436,800 bytes, 1.8 GB): required.
- `misc` (small): saved for completeness, it is erased by the install.

cache and userdata are not saved (see Non-goals). If a later install also replaces other partitions (boot,
vendor…), the backup list must grow with it: the list is derived from what the install writes, in one place.

## Approaches considered

- **A. The install key backs up first (chosen).** One MstarUpgrade.bin: back up, check, then install. No extra
  step, and the backup cannot be skipped. Costs: the key needs ~2 GB more free space and the install takes
  longer. The user picked A.
- B. A separate backup-only key file, run before the install. The backup can be checked on a computer first,
  but it is one more step that people skip.
- C. Backup from the Toolbox on Android 9: needs root (the developer kit and ADB), so not for end users.

## How it works

MBOOT (VAVA's bootloader) runs `MstarUpgrade.bin` from the key and has the commands needed, found in its
binary: `mmc read.p.continue ADDR PART OFFSET SIZE` (read part of a partition into RAM),
`fatwrite usb 0[:part] ADDR FILE BYTES` (write a RAM buffer to a file on the key), `fatload`,
`crc32 ADDR COUNT [STORE]`, a memory compare (`cmp`), `itest`, `setenv`/`saveenv`, `reset`.

1. **Backup.** For each partition, in 32 MiB chunks (the same RAM area and chunk size the installer already
   uses): read the chunk from eMMC into RAM, write it to `chroma-backup/<part>.<NNN>` on the key. fatwrite
   cannot append, hence one file per chunk (system = 57 files).
2. **Check.** Each chunk is read back from the key (`fatload`) into a second RAM area and compared with the
   eMMC copy. A mismatch or a failed command stops the script before step 4.
3. **Manifest.** `chroma-backup/manifest.txt`: the projector's firmware version, the date, each partition's
   size, each chunk's CRC32, and "complete". The restore file and a computer can both check the files with it.
4. **Install**, unchanged, only once steps 1–3 succeeded.
5. Progress and the outcome go into chroma_* env variables (as the installer does today), so the next Android
   start (or our Toolbox) can show "Backup saved to the USB key" or the error.

**When to back up (my call, protects the only copy).** The backup is only ever made of VAVA's own system:
- The install sets an env marker, `chroma_installed`, once it has written system. When the marker is set, the
  projector already runs our Android 13 (an update, or a retry after a finished install): no backup is made,
  and the install goes ahead. Updating from one Android 13 release to the next needs no backup.
- An existing complete backup on the key (manifest "complete") is **never** replaced or deleted by the install
  file. If it is there, the backup step is skipped.
- A half-finished backup on the key (no "complete") is replaced.
- A retry after an install that stopped half-way through writing system (marker not yet set, system no longer
  VAVA's) is the one case where the backup would copy the wrong system. The install therefore sets a first
  marker, `chroma_installing`, before it writes anything, and backs up only when neither marker is set.

**Restore.** The release ships a second file, `restore/MstarUpgrade.bin`. The user copies it to the key's root
(the key keeps its `chroma-backup/` folder) and starts the projector holding its power button as for the install. It checks
every chunk against the backup's own CRC list, and only if all match writes system and misc back, then erases
cache and userdata (as `mstar-pack.py restore --format-data`), and clears the chroma_install* markers. VAVA's
Android 9 then starts as after a factory reset.

**Checking without a text parser (my call).** MBOOT cannot read the text manifest. Next to it, the backup writes
`chroma-backup/crc.bin`: one 4-byte CRC32 per chunk, in order. The restore loads it and compares each chunk's
CRC with `crc32` + memory compare. `manifest.txt` is for people and computers: it carries the install file's
build stamp, not a date (MBOOT has no reliable clock).

**Script size (my call).** A 57-chunk backup and check is many more lines than the 16 KiB script header of
`MstarUpgrade.bin` holds. The safe test also checks whether MBOOT accepts a larger header; if not, the install
script chains a second script stored on the key (`source`/`run` of a script loaded with `fatload`), or loops
with env variables. The test results decide which.

**Test keys (my call).** Only release install files back up. `pack-usb.py` test keys keep working as today:
the test projector already runs Android 13, and those keys also write the boot partition.

**Key size.** The release instructions ask for an 8 GB key (today: 4 GB). Install file ~1.3 GB + backup
~1.9 GB, with room to spare.

## Unknowns to settle first (a short safe test, before building)

These decide details of the design, and none can be read from the binary with certainty:

1. Does `fatwrite` work on this MBOOT with our FAT32 keys, how fast, and does it handle 57 files in a folder
   (or must they go in the key's root)?
2. When a command fails inside MstarUpgrade.bin, does MBOOT stop the script, go on, or reboot? The "stop before
   writing" guarantee depends on it. If it goes on, the script needs `itest`/`if` checks around each step.
3. Do `cmp` (or `crc32` with a stored result and `itest`) work in a script, to compare the read-back?
4. Can the script show text on the projector's screen? If not, the outcome is only in env variables and the
   key's files.
5. Does MBOOT accept a script header larger than 16 KiB, or can a script run a second script loaded from the
   key?

**If the test shows a command we need does not work** (fatwrite, the compare, or stopping on a failure), the
design comes back to the user before building: the fallback (approach B, or a backup without read-back) is
their decision, as it weakens a guarantee above.

The test is a key file that writes **nothing** to the eMMC: it copies `misc` and the first two 32 MiB chunks
of `system` to the key, reads them back, compares, deliberately fails one command, and records each step in
chroma_* env variables. The user runs it like an install; we read the results from Android afterwards.

## Decided

- Approach A, backup inside the install file, made only while the projector still runs VAVA's system, and
  never over a complete backup already on the key.
- Scope: system + misc. Not userdata, not the other partitions (the install does not write them).
- Restore from a second file in the release, from the same key.
- Nothing written before the backup is complete and checked.

## Left to the builder

- Chunk file naming and the manifest's exact format.
- How the check is done (cmp vs CRC32), from the test results.
- Where the outcome is shown in Android 13 (a notification, the Toolbox, or the first-setup screen).
- The wording of the install and restore guides (README, README-USB.txt), in English and French as today.
