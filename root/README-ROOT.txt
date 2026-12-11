Chroma root kit — advanced install for the VAVA Chroma (VA-SP003)
================================================================

Fixes the HDMI-CEC standby bug inside Android (patched services.jar, with automatic fallback to VAVA's original)
and keeps the "Custom" brightness across power-ons, with a watcher run as root from boot.
Full explanation: https://github.com/nipmarsh/VavaChroma#root-install-advanced

Only for firmware LV068_V1.8.5_20221020: the kit checks it and stops before writing anything otherwise.
Use at your own risk.

Before you start, on the projector
  - Install Chroma Toolbox (chroma-toolbox-*.apk, see README-USB.txt) and do its steps 1 and 2: this turns on
    USB debugging, which on this firmware also opens ADB on your network.
  - Note the projector's address: last lines of Chroma Toolbox, "network ADB 192.168.x.x:5555". Below, it is
    written <projector-ip> (just the 192.168.x.x part).
  - Computer and projector on the same network.


WINDOWS (10 or 11)
------------------
1. Install Python: https://www.python.org/downloads/ ("Download Python"). In the installer, tick
   "Add python.exe to PATH", then "Install Now".
2. Download "SDK Platform-Tools for Windows": https://developer.android.com/tools/releases/platform-tools
   Unzip it: you get a folder named "platform-tools".
3. Unzip this kit (chroma-root-kit-*.zip), then move the "platform-tools" folder INTO the kit folder, next to
   chroma-root.py. The kit finds adb there.
4. Open a command prompt in the kit folder: in File Explorer, open the kit folder, click the address bar, type
   cmd and press Enter.
   (If Windows asks whether adb may use the network the first time, allow it on private networks.)
5. Backup first, read-only, about 10 minutes and 2.5 GB. It contains your projector's own keys: keep it private.
       py chroma-root.py <projector-ip> backup C:\chroma-backup
   It must end with "backup complete". Every line must start with OK.
6. Install, then restart the projector:
       py chroma-root.py <projector-ip> install
       py chroma-root.py <projector-ip> reboot
7. After about a minute, check:
       py chroma-root.py <projector-ip> status
   You should see: boot hook installed, services.jar patch in use, watcher running.

("py" is the Python launcher installed by python.org. If it is not found, use "python" instead.)


MACOS / LINUX
-------------
Needs python3 and adb (macOS: brew install --cask android-platform-tools; Debian/Ubuntu: sudo apt install adb).
In a terminal, in the kit folder:
       sh backup.sh <projector-ip> ~/chroma-backup
       sh install.sh <projector-ip> install
       sh install.sh <projector-ip> reboot
       sh install.sh <projector-ip> status
(The .sh files only call chroma-root.py: "python3 chroma-root.py ..." works the same.)


IF SOMETHING IS WRONG
---------------------
       ... patch-off     back to VAVA's services.jar at the next start (keeps the brightness fix)
       ... patch-on      the patched services.jar again
       ... uninstall     removes everything, then: ... reboot
(Windows: py chroma-root.py <projector-ip> patch-off, and so on.)

If the patched services.jar ever made Android crash, the boot hook turns it off by itself and restarts the
projector with VAVA's original file.

The patched services.jar is not shipped: patch-services.py builds it from your own projector's file, and stops
without writing anything if a single byte differs from the expected firmware.
