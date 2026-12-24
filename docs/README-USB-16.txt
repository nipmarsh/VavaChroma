VAVA Chroma: Android 16 with Prism
==================================

This zip holds:
  MstarUpgrade.bin    the install file (about 1.4 GB)
  chroma-toolbox.apk  the backup tool: it runs on your projector's current VAVA Android 9
  NOTICE              licences and where to get the source
  README-USB.txt      this text

Installing replaces VAVA's Android 9 with Android 16. Your apps, accounts and settings do not carry
over. The bootloader, the projector's calibration and its keys are never touched.

ALREADY ON VERSION 1.0.0 (Android 13)? You do not need this zip: use Settings > About > Software update
on the projector. It keeps your apps, accounts and settings. This stick install erases them.

BEFORE ANYTHING ELSE, make the backup (step 3). VAVA publishes no firmware download: the backup of
YOUR projector is the only way back to Android 9.

1. PREPARE A STICK
   A USB stick of 8 GB or more, formatted FAT32 with an MBR partition table (exFAT and NTFS do not
   work). Everything on it is erased. Step-by-step guides for Windows, macOS and Linux are in the
   project's page (github.com/nipmarsh/VavaChroma, folder docs: usb-install-windows.md,
   usb-install-macos.md, usb-install-linux.md).

2. COPY THE FILES
   Copy MstarUpgrade.bin and chroma-toolbox.apk to the root of the stick (not in a folder), with
   these exact names. Eject the stick properly.

3. BACK UP VAVA'S ANDROID 9 (do not skip)
   With the projector on as usual, plug the stick in. In the projector's file manager open
   chroma-toolbox.apk and install it (allow installing from the file manager if asked). Open
   Chroma Toolbox, then:
     - About device: press "Build number" 7 times.
     - Developer options: turn on "USB debugging" (the Toolbox needs it to read the system).
     - Back up to USB: Start the backup.
   It takes 15 to 30 minutes. Do not remove the stick or switch the projector off until it says
   "BACKUP FINISHED AND CHECKED". The stick then holds a chroma-backup folder (about 2.6 GB).
   Keep this stick afterwards, and keep it private: it holds your projector's own keys.

4. INSTALL
   - Switch the projector off and unplug its power cable for 10 seconds.
   - Plug the stick in, then plug the power cable back in.
   - Hold the projector's POWER BUTTON (the button on the projector, not on the remote; the remote
     does not work for this) until the install screen appears.
   - Let it work. The screen can stay dark for several minutes, and the whole install takes about
     10 minutes. DO NOT unplug anything and do not press other buttons. The projector
     restarts by itself.
   - Remove the stick. The first start takes a few minutes, then the first setup opens: follow it
     on the screen (language, remote, network, home screen, screen adjustment, time zone, Alexa).
     Sign in to your accounts and reinstall your apps afterwards.
   If the projector just starts Android 9 as before, it did not see the stick: check that the stick
   is FAT32 with an MBR partition table and that MstarUpgrade.bin is at its root, then try again,
   keeping the power button held.

   Chroma Toolbox (step 3) is for VAVA's Android 9 only: Android 16 does not have it. On Android 16,
   Prism's Settings > Toolbox has Developer options, Network debugging (ADB over your network,
   off by default and off again at every restart) and the projector's IP address. You don't need
   it for everyday use.

5. GOING BACK TO ANDROID 9
   You need the backup stick from step 3. On a computer:
     - rename the MstarUpgrade.bin at the stick's root to MstarUpgrade-android16.bin;
     - MOVE (not copy) chroma-backup/MstarUpgrade.bin to the stick's root.
   Then repeat step 4 with this stick. The restore takes about 10 minutes, and Android 9 starts with
   its first-time setup (the user data is emptied). To install Android 16 again later, swap the two
   files back.

Don't unplug the projector while it installs or restores. If something looks stuck, wait at least
15 minutes before doing anything.

Problems and questions: github.com/nipmarsh/VavaChroma/issues
