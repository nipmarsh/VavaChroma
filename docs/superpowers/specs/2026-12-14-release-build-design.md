# Release build: production Android 13, ADB off, VAVA updates blocked

## Why
The end-user Android 13 must be safe to hand out: no root, no open debug port, signed with our own keys, and
VAVA's firmware updater must never be able to replace it (a VAVA update would erase Android 13 and our work).

## Goals
- A `user` build (`chroma_tv_arm-user`): not debuggable, no `su`, `release-keys`, every part signed with our
  keys (vendor/chroma/security, never published).
- ADB off at every start. USB debugging stays in Developer options for someone who turns it on themselves.
- VAVA's firmware updates can't install, whichever way they come.
- Same install as today: USB stick, power button. Going back to Android 9 is the backup stick (power button).

## Non-goals
- Our own update channel (later).
- Changing the bootloader, keys, factory or calibration partitions: never.

## What exists today (v5s)
- `userdebug` build, app keys already ours (`PRODUCT_DEFAULT_DEV_CERTIFICATE`), fingerprint `dev-keys`.
- `chroma-probe.sh` starts network ADB (5555) with our adb_keys at every start.
- Test installs use the boot logger (boot-log3.img) and `--disarm` (fallback off).
- VAVA's Android 9 itself was `userdebug/dev-keys`, with `su` and `ro.adb.secure=0`: not a production build.

## The two ways VAVA updates
1. **Android recovery.** GFSettings (VAVA settings, shipped in our build) has a "System update" page
   (`UpdateFragment`): it asks VAVA's server, downloads, then calls `RecoverySystem` to reboot into recovery.
   The recovery partition is still VAVA's Android 9 one, which would install VAVA's package.
2. **Bootloader from internal storage (OAD).** MBOOT can run an upgrade file from inside the projector
   (`/upgrade/MTKUpgrade.bin` on 3rd_rw), started by its env (`OadUpgradeStatus`, `upgrade_mode`) with no USB
   stick (seen with `mstar-pack.py oad-test`). VAVA's services expose `standbyForOadUpgrade`,
   `resetForOadUpgrade`, `recoverySystem` calls.

## Approach (chosen)
Block in Android, at the points every update must pass, plus remove the visible entry:
1. **Framework guard:** `RecoverySystem` / `RecoverySystemService` refuse to install a package or to reboot into
   recovery with an update command (`--update_package`); a log line says it was refused. Factory reset
   (`--wipe_data`) keeps working.
2. **OAD guard:** writing `/upgrade/` on 3rd_rw and the OAD calls are refused: the release start script makes
   3rd_rw's `upgrade` folder unwritable (and removes any file there at each start), and the MBOOT env items
   VAVA's OAD sets (`OadUpgradeStatus`, `upgrade_mode`) are reset at each start if set by something other
   than our tools.
3. **GFSettings:** the "System update" entry removed (APK patch, as for the other VAVA app fixes).

Alternatives left out: blocking VAVA's server by name (the address is built at run time; unreliable alone);
replacing the recovery partition (writes a partition the restore relies on; more risk for the same result).

## Left to the build work
- Find exactly where GFSettings and VAVA's services set the OAD env and the 3rd_rw file (confirm on Android 9
  by opening "System update" with the network log on).
- Whether a `user` build needs SELinux or start-script changes (chroma-probe.sh, chroma-smc.sh run as root
  from init: expected to keep working).
- Signing APEX and the whole system with our keys (sign_target_files_apks), fingerprint `release-keys`.

## Decisions made during the build (2026-12-14)
- **Automatic boot fallback stays off in the release** (`--disarm`, as the test installs). It restores from
  `/data/chroma/restore/*.img`, and the stick install formats `/data`, so after a stick install it would have
  nothing to restore. The backup stick made by the Toolbox is the way back.
- **OAD guard is a cleanup, not a locked folder.** 3rd_rw is mounted at `/data/vendor/3rd_rw`; our own fallback
  script uses the same `upgrade` folder. `chroma-probe.sh` empties it at each start and at power-off, unless
  our fallback is armed (`chroma_armed=1` in the MBOOT env). The MBOOT env is only read, never written: with
  no file, an OAD start fails safely (MBOOT marks it ERROR and clears it at the next start).
- **GFSettings: no APK change.** Both update checks (the menu and the background `TimingService`, which can
  open the update screen by itself) read VAVA's server address from `vendor.appo.sw.otaPath` before each
  request; init sets it to `http://127.0.0.1:9` at early-boot, boot and boot_completed, so no check reaches
  VAVA. The menu item stays and finds nothing. LiveTV's MediaTek updater writes to 3rd_rw `upgrade` (covered
  by the cleanup) or a read-only folder.
- **Framework guard** is in `RecoverySystemService.setupOrClearBcb`: any recovery command with
  `--update_package` is refused and logged; `--wipe_data` (factory reset) passes.
- **SELinux stays permissive**, as on VAVA's Android 9: the bootloader passes `androidboot.selinux=permissive`,
  and a `user` build's init ignores it, so init is built with `ALLOW_PERMISSIVE_SELINUX=1` for every build
  (patches/system-core.diff). Enforcing would need policy for VAVA's Android 9 services (2,195 denials in
  one test boot, graphics included).
- **Start script by build type:** `ro.debuggable=1` (test) keeps network ADB and crash logs in
  `/data/chroma/a16log`; the release (`0`) has neither.
- **Release signing:** `tools/aosp/sign-release.sh` signs the target-files zip (`-d` our keys; every APEX gets
  our release key for the container and one 4096-bit payload key, `apex_payload.pem`, kept with the keys).
- **Release stick:** `tools/pack-usb.py release STICK --release` writes system and `boot-release.img` (our starter built with `-DNO_LOG`: read-only system mount, no logs). First release test (14 Dec) kept VAVA's boot partition and never started: VAVA's kernel mounts system read-write, which our `shared_blocks` images refuse.

## Check before release
- Install from the stick, first setup, home screen; fans and temperatures logged.
- `adb connect` refused; `ro.debuggable=0`; no `su`.
- GFSettings' update check finds nothing (`getprop vendor.appo.sw.otaPath`); a test `RecoverySystem.installPackage` call is refused and logged; a test
  OAD file in 3rd_rw is removed at the next start and MBOOT doesn't run it.
- Fallback stick restores Android 9 (power button).
