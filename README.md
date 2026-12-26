# vava-chroma

Fixes for the **VAVA Chroma** (VA-SP003) triple-laser UST projector. Tested on software
`LV068_V1.8.5_20221020` (Android 9, MediaTek m7642), which VAVA has not updated since 2022.

> [!NOTE]
> **Android 16 with Prism** is released as version 2.0.19: see [Download](#download). Read the install steps
> below, and make the backup first.

> [!WARNING]
> **Installing Android 16? Back up VAVA's system first.** The Chroma Toolbox copies it to your USB stick in
> 15 to 30 minutes ([step 4](#4-back-up-vavas-system-do-not-skip)). Without that copy, there is no way back to
> VAVA's Android 9 if something goes wrong: VAVA publishes no firmware download.

Three ways to use it:

- **Android 16 with Prism** (new system): replaces VAVA's Android 9 with Android TV 16 and our own
  interface, Prism. Installed from a USB stick, started with the projector's power button. See
  [Android 16 install](#android-16-install-usb-stick).
- **Standard** (keeps VAVA's Android 9): one app from a USB stick, the firmware is not modified at all.
- **Root install** (keeps VAVA's Android 9, advanced, from a computer): fixes the CEC bug at its root inside
  Android, with an automatic fallback to VAVA's original code. See [Root install](#root-install-advanced).

## Download

Android 16 with Prism, from [Releases](https://github.com/nipmarsh/VavaChroma/releases/tag/v2.0.19) (version 2.0.19):

- `chroma-android16-2.0.19.zip`: the install file, the backup tool, the licence notice and `README-USB.txt`.
- `SHA256SUMS`: the checksum of the zip (see [step 1](#1-check-the-download)).

For the Android 9 fixes, from [Releases](https://github.com/nipmarsh/VavaChroma/releases/tag/v1.2):

- `chroma-toolbox-<version>.apk` + `README-USB.txt`: standard install, copy both to a USB stick.
- `chroma-root-kit-<version>.zip`: root install, from a Windows, Mac or Linux computer (see `README-ROOT.txt`
  inside).

## Android 16 install (USB stick)

This replaces VAVA's Android 9 with Android TV 16 and Prism, our own interface. Unlike the fixes below, it
**does write the projector's system**. It only replaces the Android parts (system, vendor, boot…). The bootloader, the projector's
calibration and its keys are never touched.

> [!IMPORTANT]
> **Step 4, the backup, is not optional.** It is your only way back to VAVA's Android 9: VAVA offers no
> firmware download, and this project can't give you one (each projector's copy is its own).

**Already on version 1.0.0 (Android 13)?** You do not need the stick: use Settings > About > Software update on the
projector. It keeps your apps, accounts and settings; the stick install erases them.

What you need:
- a USB stick of **8 GB** or more; **everything on it will be erased**. It ends up holding the backup of your
  projector, built as a ready restore file (2.6 GB), and the install file (1.4 GB). Keep this stick afterwards: it is
  your way back to VAVA's Android 9;
- the image zip `chroma-android16-<version>.zip` and its `SHA256SUMS` file, from
  [Releases](https://github.com/nipmarsh/VavaChroma/releases/tag/v2.0.19);
- the projector's remote and about 15 minutes. The install starts from the projector's **power button** (not from the remote). Don't cut the power during the install.

Your apps, accounts and settings don't carry over: after the install you go through Prism's first setup and
sign in again, and reinstall your apps. The stick is called `CHROMAB` in these steps; the file must be named
`MstarUpgrade.bin`.

### 1. Check the download

The line printed must match the one for this file in `SHA256SUMS`.

- **macOS** (Terminal): `shasum -a 256 ~/Downloads/chroma-android16-<version>.zip`
- **Linux**: `sha256sum ~/Downloads/chroma-android16-<version>.zip`
- **Windows** (PowerShell): `Get-FileHash $HOME\Downloads\chroma-android16-<version>.zip`

### 2. Prepare the stick (FAT32, MBR)

The projector's bootloader only reads a stick with **one FAT32 partition** and an **MBR** ("Master Boot
Record") partition table. exFAT and NTFS don't work.

**macOS**
1. Plug in the stick, open *Disk Utility*, then *View → Show All Devices*.
2. Select the stick itself (the top line, not the volume under it) and click *Erase*.
3. Name: `CHROMAB`. Format: *MS-DOS (FAT)*. Scheme: *Master Boot Record*. Click *Erase*.

Or in Terminal: find the stick with `diskutil list` (e.g. `/dev/disk4`; check the size carefully, it must be
the stick), then:
```bash
diskutil eraseDisk FAT32 CHROMAB MBRFormat /dev/disk4
```

**Linux**
1. Plug in the stick and find it with `lsblk` (e.g. `/dev/sdb`; check the size carefully, it must be the
   stick). Unmount it if your desktop mounted it: `sudo umount /dev/sdb?*`
2. Create the table and the partition, then format it:
```bash
sudo parted /dev/sdb --script mklabel msdos mkpart primary fat32 1MiB 100%
sudo mkfs.vfat -F 32 -n CHROMAB /dev/sdb1
```
3. Unplug and plug the stick back in so it mounts.

**Windows**
- **Stick of 32 GB or less:** in *File Explorer*, right-click the stick → *Format…* → File system *FAT32*,
  Volume label `CHROMAB`, *Quick Format* → *Start*.
- **Stick larger than 32 GB:** Windows doesn't offer FAT32 there. Open *Command Prompt* as administrator and
  run `diskpart`, then type these lines one by one. `list disk` shows the disks: pick the stick's number by its
  size (here `2`). `clean` erases the selected disk, so check it twice.
```
list disk
select disk 2
clean
convert mbr
create partition primary size=32000
format fs=fat32 quick label=CHROMAB
assign
exit
```

### 3. Copy the files

1. Open the zip and copy **`MstarUpgrade.bin`** and **`chroma-toolbox.apk`** to the **root** of the stick (not
   in a folder). Keep those exact names. On Windows, open the zip with a double-click and drag the files out.
2. Eject the stick properly and wait until the system says it can be removed: the file is about 1.4 GB and the
   copy finishes in the background.
   - macOS: eject icon in Finder. Linux: `sync`, then eject. Windows: *Safely Remove Hardware*.

### 4. Back up VAVA's system (do not skip)

This copies the projector's system to the stick, in a `chroma-backup` folder, and makes from it the file that
puts VAVA's Android 9 back ([Going back to VAVA's Android 9](#going-back-to-vavas-android-9)). It changes
nothing on the projector, which keeps running VAVA's Android 9 the whole time.

1. With the projector on, as usual, put the stick in one of its USB ports.
2. Open the projector's file manager, go to the stick and open **`chroma-toolbox.apk`** to install it. If the
   projector asks, allow installing apps from this file manager.
3. Open **Chroma Toolbox** from the app list (remote arrows + OK) and do, in order:
   1. **About device**: press *Build number* 7 times.
   2. **Developer options**: turn on *USB debugging*. The Toolbox needs it to read the system.
   3. **Back up to USB** → **Start the backup**.
4. The screen shows four steps, each ticked when done, with a bar, the part being worked on and the time left:
   1. *Check the USB stick*: room and partition sizes;
   2. *Copy the projector's system to the stick*;
   3. *Read the copy back and compare it with the projector*: every part is read back from the stick and
      compared;
   4. *Finish*.

   It takes 15 to 30 minutes, depending on the stick. **Don't remove the stick or turn the projector off until
   step 4 is ticked.**
5. Wait for **"✓ BACKUP FINISHED AND CHECKED"**. The screen then says what to do next.
   If it says **"✗ THE BACKUP FAILED"**, nothing was changed: it gives the reason (most often room on the stick,
   or a stick that was removed). Fix it and press *Start* again. **Don't go to step 5 without a finished
   backup.**
6. Keep this stick. Its `chroma-backup` folder holds your projector's own keys: don't share it.

### 5. Install on the projector

1. Turn the projector off and unplug its power cable for 10 seconds.
2. Put the stick in a USB port of the projector and plug the power back in.
3. Hold the projector's **power button** down until the install screen appears.
4. Let it work, about 10 minutes. Don't unplug anything. The projector restarts by itself when done.
5. Remove the stick. The first start of Android 16 takes a few minutes. Then Prism's first setup opens: follow
   it on the screen (see [Prism](#prism-our-own-interface)).

If the projector starts VAVA's Android 9 as usual, the bootloader didn't pick up the stick: check that the
stick is FAT32 with MBR (step 2) and that `MstarUpgrade.bin` is at its root, then try again, keeping the power
button held until the install screen appears.

### Going back to VAVA's Android 9

The stick from step 4 holds, in its `chroma-backup` folder, a ready restore file: **`MstarUpgrade.bin`**, made by
the Toolbox from your own projector and checked against it. It puts back boot, recovery, dtb, vbmeta, vendor,
system and tvservice exactly as they were, and empties the user data (Android 9 can't read Android 16's). It
never writes the bootloader, the keys or the calibration.

The projector only runs the `MstarUpgrade.bin` at the stick's **root**, and that one is still the Android 16
install file. So on a computer, swap them: move the install file aside, then **move** (not copy) the restore
file to the root. A move on the same stick is instant and needs no free space.

**Windows** (File Explorer; the stick is drive `E:` here)
1. Open the stick. Rename `MstarUpgrade.bin` to `MstarUpgrade-android16.bin` (right-click → *Rename*). If
   Windows hides extensions, the file shows as `MstarUpgrade`: rename it to `MstarUpgrade-android16`.
2. Open the `chroma-backup` folder, right-click `MstarUpgrade.bin` → *Cut*, go back to the stick's root and
   *Paste*.
3. *Safely Remove Hardware*, then remove the stick.

Or in PowerShell:
```powershell
Rename-Item E:\MstarUpgrade.bin MstarUpgrade-android16.bin
Move-Item E:\chroma-backup\MstarUpgrade.bin E:\
```

**macOS** (Finder: open the stick, rename the root `MstarUpgrade.bin`, then drag the one from `chroma-backup` to
the root while holding **⌘ Command**, which moves instead of copying; then eject). Or in Terminal, with the stick
named `CHROMAB`:
```bash
mv /Volumes/CHROMAB/MstarUpgrade.bin /Volumes/CHROMAB/MstarUpgrade-android16.bin
mv /Volumes/CHROMAB/chroma-backup/MstarUpgrade.bin /Volumes/CHROMAB/
diskutil eject /Volumes/CHROMAB
```

**Linux** (the stick is usually mounted at `/media/$USER/CHROMAB`; `lsblk -o NAME,SIZE,MOUNTPOINT` shows it):
```bash
cd /media/$USER/CHROMAB
mv MstarUpgrade.bin MstarUpgrade-android16.bin
mv chroma-backup/MstarUpgrade.bin .
cd ~ && sync && udisksctl unmount -b /dev/sdb1
```
(`/dev/sdb1`: the stick's partition, from `lsblk`.)

Then on the projector, the same as an install (step 5): power off, unplug for 10 seconds, plug back in, then
hold the projector's **power button** until the update screen appears, and let it work, about 10 minutes.
VAVA's Android 9 then starts with its first-time setup.

To install Android 16 again later, swap the two files back the same way.

### Or let Claude Code do it

If you use [Claude Code](https://claude.com/claude-code) (Anthropic's coding assistant, in a terminal or the
Claude desktop app), it can do steps 1 to 3 for you and walk you through steps 4 and 5. Open it in a folder that holds
the downloaded zip and `SHA256SUMS`, plug in the stick, and ask, for example:

> Check chroma-android16-<version>.zip against SHA256SUMS, unzip it, find my USB stick, erase it as FAT32 (MBR)
> named CHROMAB after showing me which disk it is, copy MstarUpgrade.bin and chroma-toolbox.apk to its root and
> eject it. Then walk me through the backup and the install on the projector.

It asks before running commands, so check that the disk it shows you is the USB stick (its size and name)
before you let it erase anything. The same works for building: open it in a clone of this repository and ask
it to follow the [Build](#build) section.

### Prism, our own interface

Prism replaces VAVA's apps for the screens you use every day: Home, Settings, first setup, Files, the video and
music players, the photo viewer, the power menu, the HDMI inputs bar and Help. Remote pairing will follow. It
is a dark, glass-like design, and many of its menus open over the picture that is playing.

**Settings > Toolbox**, the last row of Prism's Settings menu, is for app developers and for solving problems; you
don't need it for everyday use. Help (Settings > About > Help) explains it too.
- **Developer options**: turns on Android's options for app developers (after a confirmation) and opens them.
- **Network debugging**: lets a computer on your network connect to the projector with ADB, to install or test
  apps. It is off by default, asks for a confirmation before it turns on, and turns off again at every restart.
- **IP address**: the projector's address on your network, or "Not connected".

Not to be confused with **Chroma Toolbox** (`chroma-toolbox.apk`, in the zip and also on its own on the release page): that app runs on VAVA's Android 9,
only to make the backup before the install ([step 4](#4-back-up-vavas-system-do-not-skip)). It is not part of
Android 16.

Real screenshots from the projector:

| First setup: language | First setup: done |
| --- | --- |
| ![Prism first setup, language choice with ten languages](docs/screenshots/prism-first-setup-language.png) | ![Prism first setup, "You're all set"](docs/screenshots/prism-first-setup-done.png) |

| Home | Settings menu |
| --- | --- |
| ![Prism Home: inputs, apps and tools](docs/screenshots/prism-home.png) | ![Prism Settings menu over Home: Image, Audio, Network, Bluetooth, Personalization, General, About](docs/screenshots/prism-settings-menu.png) |

| HDMI inputs bar | Power menu |
| --- | --- |
| ![Prism inputs bar over Home: HDMI, AV and USB tiles, a green dot on the connected inputs](docs/screenshots/prism-inputs-bar.png) | ![Prism power menu: Turn Off Screen, Timed Shutdown, Turn Off](docs/screenshots/prism-power-menu.png) |

| Software update | Help |
| --- | --- |
| ![Prism Software update: the installed version, Check now and the daily check](docs/screenshots/prism-software-update.png) | ![Prism Help: a written answer with its looping animation](docs/screenshots/prism-help-answer.png) |

| Files | Video player |
| --- | --- |
| ![Prism Files: local storage folders and the All, Video, Image, Audio categories](docs/screenshots/prism-files.png) | ![Prism video player with its control bar](docs/screenshots/prism-video-player.png) |

| Photo viewer |
| --- |
| ![Prism photo viewer: a sunset picture with its menu open (slideshow, rotate, zoom, photo info)](docs/screenshots/prism-photo-viewer.png) |

### New in version 2

- **Android TV 16** instead of version 1.0.0's Android TV 13, still on the projector's own kernel. You can install it
  straight from VAVA's Android 9 with the USB stick.
- **Fuller sound**: Settings > Audio > Surround Sound offers MStar Surround (on by default), Dolby and No Effect.
- **Voice typing**: hold the remote's microphone key in a text field and speak, in English, French, German, Spanish,
  Japanese, Russian or simplified Chinese. Each language is a download of 24 to 133 MB, made when you choose it in
  Settings > General > Voice typing. Your voice stays on the projector: the app that listens has no internet access.
  Everywhere else the key still opens Alexa.
- **Key sounds** in every app, not only in Settings.
- **Updates download while you watch**, are checked in the background, and finish by themselves with one last restart.
- **Cooling before an update**: the light stays at its lowest level until the restart, and the screen shows the
  temperature now and the one it waits for.

If an update cannot start, the projector goes back to the version before by itself. When that is 1.0.0, everything on
it is erased, as Android 13 cannot read Android 16's data.

### What changes compared with VAVA's Android 9

**New**
- **Android TV 16** instead of VAVA's Android 9 (not updated since 2022): apps that need a newer Android
  install again.
- **Prism**, our own interface (above), instead of VAVA's Home, Settings, first setup, file manager, players,
  photo viewer, power menu, HDMI inputs bar and Help. Help is written by us, in ten languages (Arabic, Chinese
  simplified and traditional, English, French, German, Italian, Japanese, Portuguese, Spanish).
- **Settings > Toolbox** in Prism: Android's developer options, and network debugging (ADB over the network),
  off by default and off again at every restart, and the projector's IP address.
- **Projectivy Launcher and Aptoide TV are optional downloads.** Neither is in the image.
  You download them yourself if you want them.
- **The start-up animation** is Prism's, with three moving dots under the logo, so the long first start does
  not look frozen.
- **The streamer turns on with the projector (HDMI-CEC):** when the projector starts, a player connected over
  HDMI with CEC that is in standby is turned on. A player that is already on is left alone.

**Fixed**
- **AirPlay mirroring** from a Mac works (tested from macOS), and the AirPlay screen closes by itself when you
  stop mirroring (on VAVA's Android 9 it stayed open).
- **The VAVA remote connects over Bluetooth** (Android 13 only started part of Bluetooth; the remote, a
  Bluetooth keyboard-type device, could not connect), and no longer drops after a device search. Pairing
  still uses VAVA's screen for now.
- **Every remote key does what it did on Android 9:** settings, source, power, the microphone key held for
  Alexa; keys are ignored while the picture switches to or from 3D. A real keyboard still types normally.
- **Power off** stops the laser and fans before shutdown, as on Android 9.
- **Fan and temperature control** runs from the first seconds of every start. The projector never goes to
  sleep, since sleep sends the fans to full speed.
- **Power-on settings** applied at each start as on Android 9: laser currents, LED light mode, HDMI hot-plug
  and CEC settings, picture refresh rate. Without them, a restart after power-off had no picture.
- **HDMI:** plugging in a source is still detected at any time, and switches to it.
- **Eye protection:** the two sensors by the lens dim the laser when someone stands in front of it, and any
  key closes the warning.
- **Projector settings** (picture, laser, keystone, focus), Bluetooth and Wi-Fi, mirroring and Alexa run on
  Android 16.
- Signed with keys made for this build, not Android's public test keys; VAVA's usage-data collector and factory
  demos are left out.

## What it fixes (Android 9 toolbox)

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

Everything goes through **Chroma Toolbox**, a tiny app (no Gradle, ~25 KB) installed from a USB stick. In short:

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

### Settings

No script holds anything about one computer or one projector. Every value (where the big files go, the
build machine's memory and cores, the projector's address…) has a default in
[tools/config.sh](tools/config.sh), and you change it in `chroma.conf` at the top of the repository:

```bash
cp chroma.conf.example chroma.conf    # then edit it; it stays out of git
```

The settings you will most likely set: `CHROMA_DATA` (a folder on a disk with about 300 GB free, for the
Android build, images and logs; `tools/aosp/setup.sh` asks for it the first time and saves it there) and
`CHROMA_IP` (the projector's address). Any setting can also be given for
one command: `CHROMA_IP=192.168.1.20 sh tools/watch-boot.sh`.

### Chroma Toolbox (Android 9 fixes)

Needs the Android SDK (build-tools + a platform; found in its usual place or through `ANDROID_HOME`) and JDK 17.

```bash
sh tools/build-apk.sh                       # -> build/chroma-toolbox.apk (signed with a key kept in build/)
sh tools/copy-to-usb.sh <stick folder>      # copies the APK + instructions, erases nothing
sh tools/make-release.sh                    # -> dist/: APK, README-USB.txt, root kit zip, SHA256SUMS
```

### Android 13

Builds Android TV 13 (AOSP `android-13.0.0_r84`, 32-bit ARM) with our changes and VAVA's own apps and
libraries. Needs about 300 GB free, 32 GB of memory or more, and a day for the first download and build
(later builds take 10 to 60 minutes).

- **Linux:** Docker. **macOS** (Apple Silicon): `brew install colima docker`; the build runs in a Linux VM with
  Rosetta. **Windows:** install WSL2 with Ubuntu, then Docker inside it, and follow the Linux steps there.
- `adb` (Android platform-tools) and Python 3, to talk to the projector.

1. **Set up** (once): first it asks where the build data goes (a folder on a disk with about 300 GB free,
   formatted APFS or ext4; it shows each disk's free space and saves your answer in `chroma.conf`). Then the
   build machine, the build image, the Android source (about 100 GB downloaded from Google), our changes
   ([tools/aosp/patches/](tools/aosp/patches)) and your own signing keys. Everything big goes in that folder,
   the Android source too (on Linux it is a Docker volume kept there; on macOS it is inside the build VM's disk).
   ```bash
   sh tools/aosp/setup.sh
   ```
   If the download stops, `sh tools/aosp/sync.sh` resumes it, then `sh tools/aosp/apply-patches.sh`.
   Your signing keys are in `$CHROMA_DATA/keys`: keep them private and keep them, since later builds must be
   signed with the same keys to update a projector.
2. **Copy VAVA's files from your projector** (once). They are proprietary, so the repository can't hold
   them. Do it while the projector still runs VAVA's Android 9 (USB debugging on, see [Install](#install)), or
   from a backup of its system partition (`root/chroma-root.py … backup`, or the `chroma-backup` folder the
   Toolbox writes before an Android 13 install, see step 1 below to take `system.img` out of it):
   ```bash
   sh tools/aosp/extract-vava.sh                  # from the projector, at CHROMA_IP
   sh tools/aosp/extract-vava.sh <backup>/system.img
   ```
   [tools/aosp/prepare-vava.py](tools/aosp/prepare-vava.py) lists every file and what it changes in a few of
   them so they run on Android 13. Aptoide TV is not in the image: it is an optional download.
3. **Build**, with a progress bar. The image is saved as `$CHROMA_DATA/images/system-<name>.img`.
   ```bash
   sh tools/build-and-watch.sh v1
   ```
4. **Install.** The first time, from the USB stick (see [Android 16 install](#android-16-install-usb-stick)).
   After that, a new build can go straight over the network, then a restart that shows the live
   fan/laser temperatures:
   ```bash
   sh tools/write-system.sh $CHROMA_DATA/images/system-v1.img
   sh tools/watch-boot.sh reboot
   ```

### Make your own release

The same files as a release on this page (`chroma-android16-<version>.zip` + `SHA256SUMS`), built and signed
by you. Do the steps above first (set up, VAVA's files). You also need VAVA's boot image from your projector:
the release starts Android 13 with VAVA's own kernel and our small start-up program, and neither this
repository nor its releases can give you VAVA's kernel for your build.

1. **VAVA's boot image** (once). The `chroma-backup` folder that Chroma Toolbox writes on the stick (README
   step 4) holds it inside `MstarUpgrade.bin`, at a fixed place. On macOS or Linux:
   ```bash
   dd if=<stick>/chroma-backup/MstarUpgrade.bin of=boot-stock.img bs=16384 skip=1 count=2048        # 32 MiB
   dd if=<stick>/chroma-backup/MstarUpgrade.bin of=system.img bs=16384 skip=26625 count=115200      # for extract-vava.sh
   ```
   (With the root kit's backup, `boot.img` and `system.img` are already separate files.)
2. **The start-up image** (needs [zig](https://ziglang.org/download/), which builds the small start-up program):
   ```bash
   sh tools/bootlog/build-boot-release.sh boot-stock.img $CHROMA_DATA/images/boot-release.img
   ```
   It prints the image's SHA-256. `2c055b00…50db7` is the release one: your projector has the same VAVA
   kernel. Anything else means your kernel differs; then build with `CHROMA_OWN_KERNEL=1` in front of the
   release command (step 5), which still checks that our part of the image is the release one, byte for byte.
3. **The release build**, signed with your keys (made by the setup, in `$CHROMA_DATA/keys`):
   ```bash
   CHROMA_VARIANT=user sh tools/build-and-watch.sh user1   # any name but "release" (the signed image is system-release.img)
   bash tools/aosp/sign-release.sh             # must end with RELEASE IMAGE CHECK OK and SIGN DONE
   ```
   The version is the one in [tools/aosp/device/chroma/ota-version.txt](tools/aosp/device/chroma/ota-version.txt).
4. **Two empty file systems** the install writes (once; needs `mke2fs`: Linux package `e2fsprogs`, macOS
   `brew install e2fsprogs`), and **Chroma Toolbox** (see [Chroma Toolbox](#chroma-toolbox-android-9-fixes)
   above for what it needs):
   ```bash
   sh tools/make-usb-wipe.sh                   # -> $CHROMA_DATA/usb-wipe/userdata.img and cache.img
   sh tools/build-apk.sh                       # -> build/chroma-toolbox.apk
   ```
5. **The release files**, with the version of step 3 (a dry run first checks everything and writes nothing):
   ```bash
   sh tools/make-release-a13.sh 1.0.0 --dry-run
   sh tools/make-release-a13.sh 1.0.0          # -> dist-a13/chroma-android13-1.0.0.zip and dist-a13/SHA256SUMS
   ```
   Version 2 (Android 16) is built with `CHROMA_ANDROID=16` in front of the commands of steps 2 and 3; its version is in
   `ota-version-16.txt`. The same script then makes `chroma-android16-<version>.zip`; point `CHROMA_BOOT_RELEASE` to the
   start-up image you built for 16.
   Then install it like a downloaded release: [Android 16 install](#android-16-install-usb-stick), from step 1.

Good to know:
- Your build carries this project's update key: Prism's *Software update* still checks this project's
  releases, and installing one replaces your build with the official one. It accepts no update signed by
  anyone else.
- Keep `$CHROMA_DATA/keys` private and keep it: a later build of yours must be signed with the same keys.

Our changes to Android itself live in [tools/aosp/patches/](tools/aosp/patches) (one file per Android
project). After changing the source tree on the build machine, save them back with
`sh tools/aosp/apply-patches.sh --export`. The device files (apps, start scripts, settings) are in
[tools/aosp/device/chroma/](tools/aosp/device/chroma).

## Disclaimer

Not affiliated with VAVA. Use at your own risk.
