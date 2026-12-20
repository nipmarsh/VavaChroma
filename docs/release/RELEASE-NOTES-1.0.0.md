# VAVA Chroma: Android 13 with Prism, version 1.0.0

The first public release. It replaces VAVA's Android 9 (not updated since 2022) on the **VAVA Chroma**
(VA-SP003) projector with **Android TV 13** and **Prism**, our own interface. Not affiliated with VAVA. Use at
your own risk.

**Make the backup first.** The Chroma Toolbox in the zip copies your projector's Android 9 to the USB stick
before you install. That copy is the only way back: VAVA publishes no firmware download.

## Download

- `chroma-android13-1.0.0.zip`: the install file (`MstarUpgrade.bin`), the backup tool (`chroma-toolbox.apk`),
  the licence notice (`NOTICE`) and the steps (`README-USB.txt`).
- `chroma-toolbox.apk`: the backup tool on its own (the same file as in the zip), to install on the projector
  while it still runs VAVA's Android 9 and make the backup before you install.
- `SHA256SUMS`: the checksums of the zip and of the backup tool.

```
SHA256 (chroma-android13-1.0.0.zip): 5c423cb7504fb73d80e000ac440fc93af7eca938eeed4963683cfb4b562ce319
```

The other files of this release (`ota.json`, `ota.json.sig`, `system-1.0.0.img.gz`, `boot-1.0.0.img.gz`,
`ota-apply-1.0.0.bin`, `notes*.txt`) are for the projector's own update check. You do not need to download them.

## Install and uninstall

- Install from a USB stick, started with the projector's **power button** (the remote does not work for this).
  The whole install takes about 10 minutes. Steps: `README-USB.txt` in the zip, or the guides for
  [Windows](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-windows.md),
  [macOS](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-macos.md) and
  [Linux](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-linux.md).
- Your apps, accounts and settings do not carry over. The bootloader, the projector's calibration and its
  keys are never touched.
- **Uninstall (back to VAVA's Android 9):** use the backup stick, as described in "Going back to VAVA's
  Android 9" in the same guides. The user data is emptied and Android 9 starts with its first-time setup.

## What works

- **Prism**: Home, Settings (picture, laser, keystone, focus, audio, network, Bluetooth, personalization,
  general, about, toolbox), first setup, Files, video and music players, photo viewer, power menu, HDMI inputs
  bar and Help, in ten languages.
- **HDMI**: the inputs bar, switching to a source when you plug it in, and a CEC player in standby is turned on
  when the projector starts. When the player you are watching goes to sleep, the projector shows a 60-second
  countdown before it turns off; any button on the remote keeps it on.
- **The VAVA remote over Bluetooth**, paired in the first setup; every key does what it did on Android 9,
  including the microphone key held for Alexa. It reconnects by itself after a restart (fixed: Android 13 sent
  the projector's Bluetooth chip a privacy command it does not have, then stopped reconnecting the remote).
- **Screen mirroring**, including AirPlay mirroring from a Mac, and **Alexa**.
- **Fans and temperatures** controlled from the first seconds of every start; power off stops the laser and
  fans first; your light and picture settings are applied at each start.
- **Settings > Toolbox** in Prism: Android's developer options, and network debugging (ADB over your network),
  off by default and off again at every restart, and the projector's IP address. Not the Chroma Toolbox app in
  the zip, which is the Android 9 backup tool.
- **Restore factory settings** in Prism (Settings > General): empties your data safely, without VAVA's recovery.
- **Updates over the internet** from this project's GitHub releases: Settings > About > Software update
  (Check now, Download, Install now). A daily check is on by default and can be turned off there. Checking and
  downloading let GitHub see your projector's internet address; nothing else about your projector is sent.
  Every update is signed and checked on the projector before it is installed, and only the parts that changed
  are written.
- **Cooling before a restart that installs**: before an update (and before a factory reset) the projector
  first cools down, with the fans at full speed, the light dimmed and an explanation on the screen. The fans
  also stay at full speed for a few minutes after the update, until the projector is cool.
- **If an update does not start**, the projector goes back to the previous version by itself and tells you
  so. Your backup stick stays the only way back to Android 9: the projector never goes back to Android 9 by
  itself.

## Known issues

- **Dark screen after an update restart (rare).** Once in our tests, a restart made shortly after an update
  left the projector dark. The update itself was complete. Press the power button on the remote or on the
  projector to turn it on.
- **During an update** the screen shows the bootloader's blue "UPGRADING SOFTWARE" page for a few minutes,
  then the projector restarts into the new version. Do not unplug it. The fans are loud before and after it.
- **The first start after the USB install** takes a few minutes, and the screen can stay dark meanwhile.
- **No Google Play or Google services** in the image. Apps come from VAVA's app store or from Aptoide TV, an
  optional download; apps that need Google services may not work.
- **An update needs free space** for the download and for a copy of the installed version (kept for going
  back). If there is not enough, it says how much to free.
- **VAVA's own "System update" entry** finds nothing. Use Settings > About > Software update in Prism.
- **Some long labels** in German and Spanish end with "…".
- **Rare media formats** (for example VOB files from DVDs) are not supported.

## For checking the updates (advanced)

The projector checks each update with this public key (Ed25519, hex). The private key never leaves the
maintainer's computer.

```
OTA public key (hex): b623f6c9d80e47e00e54892a0999e0778db112f59ea806f271a6ae30dd26a6eb
```

## Licences and source

See `NOTICE` in the zip. The source code and build scripts are in this repository. Problems and questions:
[issues](https://github.com/nipmarsh/VavaChroma/issues).
