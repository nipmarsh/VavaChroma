Chroma Toolbox — install it on the VAVA Chroma from this USB stick
==================================================================

1. Use a stick formatted as FAT32 and plug it into a USB port of the projector. (An exFAT stick did not show up
   in the file manager of one Chroma; the same stick worked once reformatted as FAT32.)
2. Open the projector's file manager (or media player), go to the stick and open "chroma-toolbox.apk".
   - If the projector asks permission to install apps from this source: allow it for this file manager.
   - If it refuses without offering permission: note the exact message (photo).
3. Open "Chroma Toolbox" (app list). Remote arrows + OK.
   (if the first OK does nothing, press it a second time)

In the app, in this order:
  1. About device: press "Build number" 7 times.
  2. Developer options: turn on "USB debugging". That is enough: the projector then also serves ADB
     over the network: the "State" line at the bottom of the menu shows it, with the projector's
     address (e.g. "network ADB 192.168.1.20:5555").
  3. Full Android settings: the ones VAVA hides (to look for a power-off option without confirmation,
     or CEC).
  4. Report: "Save this report to the USB stick". The file is written on the stick in
     Android/data/org.vavachroma.toolbox/files/chroma-report-….txt (bring it back to the Mac).
     Brightness going back to "Standard" after a restart: save one report before touching the
     brightness, another right after changing it ("Custom"), a third after a restart. The three reports
     show where the projector stores this setting and whether it loses it.
  5 and 6. Interesting / all activities: opens the hidden screens of the installed apps
     (power, CEC, HDMI, factory…). Change nothing unless you know what it is.
  7. Turn off with the HDMI source (CEC standby) + keep Custom brightness: starts (or checks) the
     small watcher program. It also starts by itself, about one second after the projector boots.
     It only acts while the HDMI input is on screen: go back to it before testing.
     It needs USB debugging (step 2). It fixes two defects, without flashing anything:
     - when the HDMI source (streaming box, console…) goes to sleep, the projector turns off too
       (without the "Power off?" dialog); the source's HDMI-CEC must be on;
     - VAVA puts the brightness back to "Standard" at every power-on: if you were in "Custom", your
       level is restored less than a minute after power-on.

Permissions: Internet (only to talk to the projector's own ADB, 127.0.0.1) and start at boot.
The app uninstalls like any other; the watcher then stops at the next restart (leftover files:
/data/local/tmp/chroma-*).
