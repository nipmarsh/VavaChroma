# vava-chroma

Fixing what VAVA left unfixed on the **VAVA Chroma** (VA-SP003) triple-laser UST projector, without touching its
firmware.

## What we know (2026-12-11)

- Android 9 with VAVA's own launcher and settings; software `LV068_V1.8.5_20221020` (no update since 2022).
- The VAVA settings have no "Build number" line: developer options and ADB cannot be reached from them.
- On the network, no ADB port (5555). Open TCP ports are EShare's
  (screen mirroring, VAVA's bundled app): 1370 (UPnP MediaRenderer, EShare 1.0.4.2),
  7100, 8121, 25123, 51010–51040, 52020–52333, 56789.
- **The issue**: on HDMI-CEC standby (Google TV Streamer going to sleep) the projector shows its own
  "power off?" confirmation and waits there; it never switches off. Known on VAVA's forum, never fixed.
- Booting another system from USB is not realistic (locked bootloader, signed firmware, vendor drivers for the
  laser and the DMD); we do not flash anything.

## Plan

1. **Chroma Toolbox** (`app/`): a tiny Android app installed from a USB stick. It opens the Android screens VAVA
   hides (About → build number ×7, developer options, full settings), writes a device report to the stick
   (build, `getprop`, packages, exported activities) and launches any exported activity (to find hidden VAVA
   menus: power-off prompt, CEC). Goal: ADB, then the logs around the power-off prompt.
2. With ADB or a hidden setting: switch the prompt off, or confirm it automatically when CEC standby arrives.
3. Otherwise: confirm from outside: EShare's network remote (reverse its phone app) or an IR emitter (ESP32)
   replaying the VAVA remote's codes.

## Build

Needs the Android SDK (build-tools + a platform; `~/Library/Android/sdk` by default) and JDK 17. No Gradle.

```bash
sh tools/build-apk.sh                       # -> build/chroma-toolbox.apk (signed with a key kept in build/)
sh tools/copy-to-usb.sh /Volumes/<STICK>    # copies the APK + instructions, erases nothing
```

Instructions for the projector: [docs/LISEZMOI-CLE.txt](docs/LISEZMOI-CLE.txt).
