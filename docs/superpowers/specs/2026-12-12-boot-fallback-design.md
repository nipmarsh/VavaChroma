# Automatic boot-failure fallback (VAVA Chroma)

Status: installed and armed on the projector, tested end to end (2026-12-12).

## Why

We want to try a newer Android on the projector. The USB port no longer works,
so the only recovery path is the bootloader's internal install mode, which is
proven: with `upgrade_mode=oad`, MBOOT runs `/upgrade/MTKUpgrade.bin` from
`3rd_rw` (mmc part 19), and that script restores `dtb vbmeta_a boot recovery
tvservice vendor system` from `/data/chroma/restore/*.img` (mmc part 29).
Today that mode can only be set from a running Android. If a new system does
not boot, nothing can set it. The fallback must start the restore by itself.

## Goals

- After 3 boots in a row that do not reach Android's boot_completed, MBOOT
  starts the internal restore automatically.
- A mistake in the fallback must never stop the projector from booting.
- Android never writes the bootloader settings for this (a bad write there is
  the one thing that could make MBOOT fall back to its built-in settings, whose
  `bootcmd` does not boot this Android).

## Non-goals

- Catching an Android that hangs without rebooting: the user then unplugs the
  power, which counts as a failed boot. Three unplugs start the restore.
- Recovery-mode boots: they go through `recoverycmd`, not `bootcmd`, and are
  not counted.

## Facts this relies on (from MBOOT's code and tests on the device)

- Boot order: `bootcheck` (upgrade modes, including `oad`) runs first, then
  `bootcmd` through the hush shell. `if/then/elif/else/fi`, `test`, `itest`,
  `run`, `cmp`, `mw`, `ext4load`, `ext4filesize`, `saveenv` and `reset` exist.
  There is no `setexpr`, so counting is done by appending characters.
- `bootcmd` today: `mmc read.p 0x23000000 dtb 0x00100000; mmc read.p
  0x25000000 boot 0x02000000; bootm 0x25000000`.
- `ext4partload`/`ext4load` from mmc part 29 works (tested).
- U-Boot ext4 drivers usually ignore the journal, so a newly created file may
  be invisible to MBOOT until the journal is checkpointed. Overwriting bytes of
  an existing file in place (data=ordered) does reach the disk with `sync`.

## Design

### Boot token (Android to MBOOT, no settings writes)

- `/data/chroma/bootok`: a 512-byte file, created once during setup, followed
  by one clean reboot so its metadata is on disk.
- MBOOT keeps a boot id `chroma_cid` cycling `61` → `62` → `63` → `61` (the
  hex codes of `a`, `b`, `c`).
- Each time Android reaches boot_completed, the root hook (`chroma-hook.sh
  booted`) reads `chroma_cid` from MPOOL (read-only), then writes that byte
  in place at offset 0 of `bootok` (`printf` with `1<>`, no truncation), then
  `sync`.

### Check (MBOOT, start of `bootcmd`)

`bootcmd` becomes `run chroma_check; <today's bootcmd unchanged>`.

Because of `;`, a failing command inside `chroma_check` (for example
`ext4load` not finding the file) does not stop the normal boot: the dry run
showed `run X; next` still runs `next` when X fails.

**A syntax error is different.** The dry run showed that a syntax error inside
a `run` variable aborts the rest of the line, so the normal boot would not run.
Variable values are expanded after parsing, so no runtime value can create a
syntax error; only the stored text of `chroma_check` can. That exact text was
parsed and run by MBOOT in dry run 2 (2026-12-12), so the rule is: install only
that byte-identical text, never edit it in place.

`chroma_check` does, in order:

1. Load byte 0 of `bootok` to RAM and compare it with `chroma_cid`
   (`mw.b` of the expected byte, then `cmp.b`).
   - Match: the previous boot reached Android, so clear `chroma_fail`.
   - No match: append `x` to `chroma_fail`.
2. Advance `chroma_cid` to the next value.
3. If `chroma_fail` is `xxx` and `chroma_armed` is `1`:
   - set `chroma_armed=0`, clear `chroma_fail`;
   - set `upgrade_mode=oad`, `MstarUpgrade_complete=0`, clear
     `OadUpgradeStatus`;
   - `saveenv`, then `reset`. The next boot runs the restore.
4. Otherwise `saveenv` and continue to the normal boot.

`chroma_armed` is a one-shot guard: a logic error can cause at most one
unwanted restore. It is re-armed from the Mac (`mboot-env.py <ip> set chroma_armed 1`) once
the system is known good.

RAM addresses: `0x26000000` for the loaded byte and `0x26000100` for the
expected one. That is inside the area MBOOT itself uses to load the kernel
(`0x25000000`, 32 MiB), before the kernel is loaded.

### Requirements on a new Android

- Keep `/data/chroma` (the restore images and `bootok`): clear `/data` by
  deleting everything else, never by formatting.
- Include the same boot_completed hook that writes the token.

## Approaches considered

1. Android resets a counter in the bootloader settings each boot. Rejected:
   it means a settings write from Android on every boot, and a corrupt write
   makes MBOOT use built-in defaults that do not boot this Android.
2. MBOOT checks for a file Android creates each boot. Rejected: a new file
   may be invisible to MBOOT because of the ext4 journal, which would count a
   good boot as failed.
3. **Chosen:** MBOOT owns the counter and the boot id; Android only overwrites
   one byte of an existing file.

## Dry-run results (2026-12-12)

Dry run 1, `chroma_check` with `reset` replaced by a marker:

| Case | Expected | Got |
|---|---|---|
| token matches (`a`, id 61) | fail empty, id 62 | `f-c62` |
| mismatch | `x`, id 63 | `fx-c63` |
| mismatch again | `xx`, id 61 | `fxx-c61` |
| third miss, armed | fires: disarmed, `oad`, complete 0 | `f-c63-a0-uoad-m0-ryes` |
| third miss, disarmed | does not fire | `fxxx-c63-a0-r` |
| `run <false>; next` | `next` runs | yes |
| `run <syntax error>; next` | `next` runs | **no: the rest was aborted** |

After the abort MBOOT healed itself and Android booted normally.

Dry run 2, the exact `chroma_check` text, disarmed: `f-c62` then `fx-c63`,
as expected.

## Rollout, each step checked before the next

1. **Dry run inside the internal install.** An OAD script runs `chroma_check`
   with `reset` replaced by a marker, through the 3 cases: token match,
   mismatch, and the third mismatch. A failure there takes MBOOT's
   self-healing failure path. Markers show each branch worked.
2. **Install disarmed** (`chroma_armed=0`). Reboot several times and check
   that `chroma_fail` stays empty while Android boots normally, and grows when
   the hook is held back.
3. **Arm**, then simulate failure by holding back the hook for 3 boots. The
   restore should start by itself, and Android 9 should come back.
4. **Undo:** setting `bootcmd` back to today's value removes everything.

## Rollout results (2026-12-12)

- Step 2, disarmed: 3 normal reboots kept `chroma_fail` empty and cycled the id
  a → b → c → a; 2 boots with the token held back gave `x`, `xx`, and a normal
  boot cleared it.
- Step 3, armed: 3 boots with the token held back started the internal restore
  by itself. It completed (`chroma_restore=done`), the 7 partitions matched the
  restore images, `chroma_armed` went back to 0, and Android booted with the
  CEC and brightness fixes. Re-armed afterwards.
- `bootcmd` before the change is kept as `chroma_bootcmd_orig`.

## Operating notes

- After any change to a restored partition (for example the root hook in
  `system`), refresh `/data/chroma/restore/<part>.img` from the partition, or
  a restore brings back the old one.
- After a reboot the projector sometimes comes back in standby. The Google TV
  Streamer powers it on over HDMI-CEC when asked by voice ("OK Google, allume la
  télé"); waking the streamer over Cast does not.
