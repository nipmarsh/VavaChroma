# Install Android 16 on the VAVA Chroma: USB stick guide for Windows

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

Windows only offers FAT32 for sticks of 32 GB or less in its normal Format window. The method below works for
any size.

1. Plug in the stick. Press the Windows key, type `cmd`, right-click *Command Prompt* and choose
   *Run as administrator*.
2. Type `diskpart` and press Enter, then the lines below one by one (Enter after each).
3. `list disk` shows the disks. **Find your stick by its size** and note its number. Here it is `2`: **yours
   will likely differ. Never pick Disk 0, it is usually your computer's own drive.**

```
list disk
select disk 2
detail disk
clean
convert mbr
create partition primary size=32000
format fs=fat32 quick label=CHROMAB
assign
exit
```

`detail disk` lets you check one more time that it is the stick. `clean` erases the selected disk. The 32000
makes a partition of about 32 GB (if your stick is smaller, leave out `size=32000`).

You can check the result in *Disk Management* (right-click Start, *Disk Management*): the stick shows one
partition, *FAT32*, named CHROMAB. If you prefer a window to diskpart, Disk Management can delete the
partitions of the stick and format a new one as FAT32 (sticks of 32 GB or less only); the partition table must
be MBR, which `convert mbr` in diskpart does.

## 2. Copy the files

1. Open the downloaded zip (double-click) and drag `MstarUpgrade.bin` and `chroma-toolbox.apk` to the stick,
   straight in the stick's main window.
2. The big file takes a few minutes. Wait until the copy window closes.

## 3. Eject safely

Click the small *Safely Remove Hardware* icon (bottom right, maybe under the `^` arrow), choose the stick, and
wait for the message that says you can remove it. The file is large, do not pull the stick before.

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

On Windows, for the rename and move: open the stick in File Explorer, right-click `MstarUpgrade.bin` then
*Rename*. If Windows hides extensions, the file shows as `MstarUpgrade`: rename it to `MstarUpgrade-android16`.
Open `chroma-backup`, right-click `MstarUpgrade.bin`, *Cut*, go back to the stick's main window and *Paste*.
Then *Safely Remove Hardware*.
