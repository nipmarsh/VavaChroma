# vava-chroma

Fixes for the **VAVA Chroma** (VA-SP003) triple-laser UST projector. Tested on software
`LV068_V1.8.5_20221020` (Android 9, MediaTek m7642), which VAVA has not updated since 2022.

Two ways to install, nothing is ever flashed:

- **Standard** (most users): one app from a USB stick, the firmware is not modified at all.
- **Root install** (advanced, from a computer): fixes the CEC bug at its root inside Android, with an automatic
  fallback to VAVA's original code. See [Root install](#root-install-advanced).

## Download

From [Releases](https://github.com/nipmarsh/VavaChroma/releases/latest):

- `chroma-toolbox-<version>.apk` + `README-USB.txt`: standard install, copy both to a USB stick.
- `chroma-root-kit-<version>.zip`: root install, from a Windows, Mac or Linux computer (see `README-ROOT.txt`
  inside).

## What it fixes

1. **The projector does not turn off with its HDMI source.** When the source (streaming box, console…) goes to
   sleep, it broadcasts an HDMI-CEC `<Standby>`. The projector receives it and ignores it: it stays on with
   "no signal". Root cause: `HdmiControlService.standby()` is emptied in VAVA's `services.jar`.
   *Fix:* a small watcher reads the CEC history and puts the projector to sleep when a `<Standby>` arrives while
   the HDMI input is on screen. It uses Android's own sleep key, so there is no "Power off?" dialog. Turning the
   source back on still wakes the projector.
2. **"Custom" brightness is lost at every power-on.** VAVA's `PoweronService` (in `ProjectorSettings`) forces
   `light_model=1` (Standard), `light_brightness=9` and the Standard laser currents at each boot. Your Custom
   level is kept (`light_brightness_customer`) but never applied again.
   *Fix:* the watcher remembers the light mode; after power-on it puts Custom and your level back, and sends the
   matching laser currents through VAVA's own projector service (the same path as VAVA's settings app).
   Custom comes back less than a minute after power-on.

Note: on this projector "sleep" is a full shutdown and waking is a cold boot.

## Install

Everything goes through **Chroma Toolbox**, a tiny app (no Gradle, ~25 KB) installed from a USB stick.
Step-by-step instructions, as copied onto the stick: [docs/README-USB.txt](docs/README-USB.txt). In short:

1. Copy the APK to a USB stick formatted as FAT32 (exFAT may not show up), open it with the projector's file manager.
2. In the app: About device → press *Build number* 7 times; Developer options → turn on *USB debugging*.
   That is enough: the firmware already serves ADB over the network on port 5555.
3. Menu row 7 starts the watcher once; after that it starts by itself at every boot.

The app also opens the Android screens VAVA hides (full settings, developer options), writes a device report to
the USB stick (build, `getprop`, settings tables, packages) and launches any exported activity.

## How it works

- `app/assets/chroma-cec-standby.sh`: the watcher, a shell loop run as Android's `shell` user (it needs
  `dumpsys` and `input`). Logs with tag `ChromaCec` (`adb logcat -s ChromaCec ChromaLight`).
- `CecStandby`: at boot (`LOCKED_BOOT_COMPLETED`/`BOOT_COMPLETED`, priority 999 because the boot broadcast queue
  is very slow on this firmware) copies the script to `/data/local/tmp` and starts it through the projector's
  own ADB on `127.0.0.1:5555` (`LocalAdb`, a minimal ADB client). A new Toolbox version replaces a running
  older watcher.
- `LightRestore`: sends `AT+SetCurrent=R:…,G:…,B:…,Y:100` through VAVA's `com.smc.android` shared library.
  Currents follow VAVA's table: level L → R = 40 + 30·L, G = R − 20, B = R + 10.

## Root install (advanced)

The firmware is a `userdebug` build: `su` gives root over ADB, and the system partition has no dm-verity
(verified boot state `orange`). The root install uses that to fix the CEC bug where it is:

- **Patched `services.jar`**: `HdmiControlService.standby()` calls `PowerManager.goToSleep()` again, as in stock
  Android ([root/patch-services.py](root/patch-services.py) rewrites VAVA's emptied method in place, 11 code
  units, and checks every byte it changes first). The projector then turns off on any CEC `<Standby>` or CEC
  power-off key, like a TV.
- **The original is never modified**: the patched copy lives in `/data/chroma/` and is bind-mounted over
  `/system/framework/services.jar` at each boot by an init hook ([root/chroma.rc](root/chroma.rc),
  [root/chroma-hook.sh](root/chroma-hook.sh)).
- **Automatic fallback**: if `system_server` crashes 3 times in one boot, or 3 boots in a row do not complete, the
  hook turns the patch off and the projector restarts with VAVA's original `services.jar`.
- **Root watcher**: the same watcher runs as root from init at boot (Custom brightness), so it no longer needs
  ADB. Chroma Toolbox sees the root install and does not start its own.

Works on **Windows, macOS and Linux**: [root/chroma-root.py](root/chroma-root.py) needs Python 3 and `adb`
(Android platform-tools), with *USB debugging* on (see Install). Step-by-step for each system, Windows included:
[root/README-ROOT.txt](root/README-ROOT.txt), also inside the release's `chroma-root-kit-<version>.zip`. The
projector's address is shown on Chroma Toolbox's last line.

```bash
python3 root/chroma-root.py <projector-ip> backup backup/   # 1. full read-only backup, ~2.5 GB, keep it private
python3 root/chroma-root.py <projector-ip> install          # 2. then
python3 root/chroma-root.py <projector-ip> reboot
python3 root/chroma-root.py <projector-ip> status           # what is installed and running, recent log
python3 root/chroma-root.py <projector-ip> patch-off        # keep the hook, use VAVA's services.jar again
python3 root/chroma-root.py <projector-ip> patch-on
python3 root/chroma-root.py <projector-ip> uninstall        # removes everything, then reboot
```

On Windows: `py chroma-root.py …` in the kit folder. On macOS/Linux, `sh root/install.sh <ip> <command>` and
`sh root/backup.sh <ip> <folder>` are shortcuts for the same.

The kit stops on any other firmware version. It writes about 7 KB to the system partition
(`/system/etc/init/chroma.rc`, `/system/etc/chroma/`) and the patched jar to `/data/chroma/`. A factory reset
wipes `/data/chroma/`, which turns the patch off; the hook itself stays until `uninstall`.

Last resort, should the projector ever stop booting (not needed so far, not tested): the MStar bootloader (MBOOT)
has a serial console (UART, 115200 baud, inside the case) with commands to write partitions from a USB stick,
which is what the backup above is for.

## Home Assistant (optional)

The projector's status and temperatures can be shown in Home Assistant, read-only over the same network ADB:
see [homeassistant/README.md](homeassistant/README.md).

## Security

The watcher needs *USB debugging*, which this firmware also serves over the network on port 5555, and
(`ro.adb.secure=0`) without asking for authorization: **anyone on your local network can then use ADB on the
projector**. That is a property of VAVA's build, but turning USB debugging on exposes it. Only do this on a
network you trust.

## Uninstall

Uninstall Chroma Toolbox like any app; the watcher stops at the next restart. Leftover files:
`/data/local/tmp/chroma-*` (`adb shell rm /data/local/tmp/chroma-*`). Root install: `sh root/install.sh
<projector-ip> uninstall` first.

## Build

Needs the Android SDK (build-tools + a platform; `~/Library/Android/sdk` by default) and JDK 17.

```bash
sh tools/build-apk.sh                       # -> build/chroma-toolbox.apk (signed with a key kept in build/)
sh tools/copy-to-usb.sh /Volumes/<STICK>    # copies the APK + instructions, erases nothing
sh tools/make-release.sh                    # -> dist/: APK, README-USB.txt, root kit zip, SHA256SUMS
```

## Disclaimer

Not affiliated with VAVA. Use at your own risk.
