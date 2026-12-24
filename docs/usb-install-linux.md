# Install Android 16 on the VAVA Chroma: USB stick guide for Linux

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

### With a window: GNOME Disks

1. Plug in the stick, open *Disks* (GNOME Disks).
2. Click your stick in the left list. **Check the name and size shown at the top.**
3. Click the menu button (three dots) and choose *Format Disk...*. Set *Partitioning* to
   *Compatible with all systems and devices (MBR/DOS)*. Click *Format...* and confirm.
4. Click the **+** button on the empty space, make a partition using all the space, choose
   *Other*, then *FAT* as type (it makes FAT32 on a stick of this size), name it `CHROMAB`, and create it.

### With the terminal

Find the stick with `lsblk`. Here it is `/dev/sdb`: **yours may differ. Do not use the disk that holds your
system (often `/dev/sda` or `/dev/nvme0n1`).** Check the size.

```bash
lsblk -o NAME,SIZE,MODEL,MOUNTPOINT
sudo umount /dev/sdb?*
sudo parted /dev/sdb --script mklabel msdos mkpart primary fat32 1MiB 100%
sudo mkfs.vfat -F 32 -n CHROMAB /dev/sdb1
```

Unplug the stick and plug it back in so it mounts.

## 2. Copy the files

Unzip the image zip, then copy the two files to the stick's root. Here the stick is at `/media/$USER/CHROMAB`
(`lsblk` shows where yours is mounted):

```bash
cp MstarUpgrade.bin chroma-toolbox.apk /media/$USER/CHROMAB/
```

You can also drag them in the file manager. The big file takes a few minutes.

## 3. Eject safely

```bash
sync
udisksctl unmount -b /dev/sdb1
```

(`/dev/sdb1` is the stick's partition from `lsblk`.) In the file manager, you can click the eject icon next
to the stick instead. Wait until it finishes, then unplug.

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

On Linux, for the rename and move:

```bash
cd /media/$USER/CHROMAB
mv MstarUpgrade.bin MstarUpgrade-android16.bin
mv chroma-backup/MstarUpgrade.bin .
cd ~ && sync && udisksctl unmount -b /dev/sdb1
```
