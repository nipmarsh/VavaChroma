Chroma root kit — advanced install for the VAVA Chroma (VA-SP003)
================================================================

Fixes the HDMI-CEC standby bug inside Android (patched services.jar, with automatic fallback to VAVA's original)
and keeps the "Custom" brightness across power-ons, with a watcher run as root from boot.
Full explanation: https://github.com/nipmarsh/VavaChroma#root-install-advanced

Only for firmware LV068_V1.8.5_20221020 (install.sh checks it and stops otherwise). Use at your own risk.

You need
  - a Mac or Linux computer with adb (Android platform-tools) and python3
  - USB debugging on, on the projector (Chroma Toolbox app, steps 1 and 2): this firmware then serves ADB on the
    network, port 5555
  - the projector's IP address (Wi-Fi settings, or your router)

Steps (in this folder)
  1. Full backup first, read-only (~2.5 GB). It contains your projector's own keys: keep it private.
       sh backup.sh <projector-ip> ~/chroma-backup
  2. Install, then restart the projector.
       sh install.sh <projector-ip> install
       adb -s <projector-ip>:5555 reboot
  3. Check (optional).
       adb -s <projector-ip>:5555 logcat -d -s ChromaHook ChromaCec ChromaLight

If something is wrong
       sh install.sh <projector-ip> patch-off     back to VAVA's services.jar, keeps the brightness fix
       sh install.sh <projector-ip> uninstall     removes everything (then restart)

The patched services.jar is not shipped: patch-services.py builds it from your own projector's file, and stops
without writing anything if a single byte differs from the expected firmware.
