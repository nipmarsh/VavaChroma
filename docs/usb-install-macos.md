# Install Android 16 on the VAVA Chroma: USB stick guide for macOS

> **Android 16 with Prism.** This installs Prism, our own interface on Android TV 16, replacing VAVA's Android 9.
> These steps call the stick `CHROMAB`. The install file must be called `MstarUpgrade.bin`, and you start the
> install by holding the projector's power button (the remote does not work for this). Make the backup first:
> it is the only way back to Android 9.

> **WARNING: formatting erases everything on the disk you pick. Choose the wrong disk and you lose its data
> for good. Check the size and name of the disk against your stick, twice. The disk names below are only
> examples.**

**Already on version 1.0.0 (Android 13)?** You do not need the stick: use Settings > About > Software update on the
projector. It keeps your apps, accounts and settings; the stick install erases them.

## What the stick must contain

Two files at the **root** of the stick (not in a folder), with these exact names:

- `MstarUpgrade.bin` (about 1.4 GB, the Android 16 install file)
- `chroma-toolbox.apk` (the backup tool)

Both come from the image zip `chroma-android16-<version>.zip`. The stick must have **one FAT32 partition
with an MBR partition table**. exFAT and NTFS do not work. Use a stick of **8 GB or more**.
After the backup, the stick also holds a `chroma-backup` folder (about 2.6 GB).

## 1. Format the stick (FAT32, MBR)

### With a window: Disk Utility

1. Plug in the stick and open *Disk Utility*, then menu *View > Show All Devices*.
2. In the left list, select the stick itself: **the top line (the device), not the volume under it.**
   **Check the name and size.**
3. Click *Erase*. Name: `CHROMAB`. Format: *MS-DOS (FAT)*. Scheme: *Master Boot Record*. Click *Erase*.

### With the terminal

```bash
diskutil list
diskutil eraseDisk FAT32 CHROMAB MBRFormat /dev/disk4
```

`/dev/disk4` is only an example: **find your stick in `diskutil list` by its size (it says "external"). Never
use `disk0` or `disk1`, those are the Mac's own drive.**

## 2. Copy the files

Unzip the image zip (double-click), then drag `MstarUpgrade.bin` and `chroma-toolbox.apk` onto the stick
`CHROMAB` in Finder, straight in its main window, not in a folder. The big file takes a few minutes. Wait until
the copy window closes.

## 3. Eject safely

Click the eject icon next to `CHROMAB` in the Finder sidebar, or in Terminal:

```bash
diskutil eject /Volumes/CHROMAB
```

Wait until the stick disappears, then unplug it.

## On the projector

You need the stick prepared as above. If you did not make the backup yet, do it first (see the main README,
step 4): it is the only way back to VAVA's Android 9.

1. Turn the projector off and unplug its power cable for 10 seconds.
2. Put the stick in a USB port of the projector, then plug the power back in.
3. **Hold the projector's POWER BUTTON** (the button on the projector itself) until the install screen
   appears. Keep it held until then.
4. Let it work. The screen can stay dark for several minutes; it takes about 10 minutes. **Do not unplug anything or press other buttons.** The projector
   restarts by itself when it is done.
5. Remove the stick. The first start of Android 16 takes a few minutes: follow the Prism first setup on the screen (language, remote, network, home screen, screen adjustment, time zone, Alexa).

If the projector just starts VAVA's Android 9 as usual, it did not see the stick: check that the stick is
FAT32 with an MBR partition table and that `MstarUpgrade.bin` is at its root (not in a folder), then try again.

Your apps, accounts and settings do not carry over: sign in to your accounts again and reinstall your apps.

## Going back to VAVA's Android 9 (restore stick)

The stick you used for the backup has a folder `chroma-backup` with a ready restore file, `MstarUpgrade.bin`.
It puts VAVA's Android 9 back and empties the user data. The projector only runs the `MstarUpgrade.bin` at the
stick's root, and that one is still the Android 16 install file, so on a computer:

1. Rename the `MstarUpgrade.bin` at the root of the stick to `MstarUpgrade-android16.bin`.
2. **Move** (not copy) `chroma-backup/MstarUpgrade.bin` to the root of the stick.
3. Eject the stick safely.
4. On the projector, do the same as for the install: power off, unplug for 10 seconds, put the stick in, plug
   the power back in, then **hold the projector's POWER BUTTON** until the update screen appears.
5. Let it work, about 10 minutes. VAVA's Android 9 then starts with its first-time setup.

To install Android 16 again later, swap the two files back.

Keep the backup stick private: it holds your projector's own keys.

On macOS, for the rename and move: in Finder, open the stick, rename the root `MstarUpgrade.bin`, then drag the
one from `chroma-backup` to the root while holding the Command key (this moves it instead of copying). Then
eject. Or in Terminal:

```bash
mv /Volumes/CHROMAB/MstarUpgrade.bin /Volumes/CHROMAB/MstarUpgrade-android16.bin
mv /Volumes/CHROMAB/chroma-backup/MstarUpgrade.bin /Volumes/CHROMAB/
diskutil eject /Volumes/CHROMAB
```
