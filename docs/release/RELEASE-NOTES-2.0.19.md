# VAVA Chroma: Android 16 with Prism, version 2.0.19

**Android TV 16** and **Prism**, our own interface, for the **VAVA Chroma** (VA-SP003) projector. It replaces VAVA's
Android 9 or our version 1.0.0 (Android 13). Not affiliated with VAVA. Use at your own risk.

> An update from 1.0.0 keeps your apps, accounts and settings. If you go back to the older version
> later, everything on the projector is erased.

## How to install

**You have version 2.0.7, 2.0.9 or 2.0.18:** on the projector, Settings > About > Software update. You can keep watching while it downloads.

**You have version 2.0.8 and a black screen after the update:** that was our mistake. After an update from 2.0.7, Prism could
not start. It was fixed in 2.0.9. The projector cannot download it by itself in that state: write to us in
[issues](https://github.com/nipmarsh/VavaChroma/issues).

**You have version 1.0.0 (Android 13):** on the projector, Settings > About > Software update. There is nothing to
download from this page. Do not unplug the projector during the update. **Stay on the home screen with nothing playing
while it downloads**: version 1.0.0 pauses the download while you watch something, and goes on when you stop.

**You still have VAVA's Android 9:** install 2.0.19 straight from a USB stick, version 1.0.0 is no longer needed in
between.

1. Download `chroma-android16-2.0.19.zip` and check it with `SHA256SUMS`.
2. **Make the backup first**, with the Chroma Toolbox in the zip. It is the only way back to Android 9: VAVA publishes no
   firmware download.
3. Install from the stick, started with the projector's **power button**. Your apps, accounts and settings do not carry
   over.

Every step: `README-USB.txt` in the zip, or the guides for [Windows](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-windows.md), [macOS](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-macos.md) and
[Linux](https://github.com/nipmarsh/VavaChroma/blob/main/docs/usb-install-linux.md).

The other files of this release (`ota.json`, `system-2.0.19.img.gz`, `notes*.txt`...) are for the projector's own update check.

## What is new in 2.0.19

- **No more echo on external sound outputs**: HDMI sound sent to HDMI ARC, the optical output or wired headphones was
  played twice, slightly apart ([issue 3](https://github.com/nipmarsh/VavaChroma/issues/3)).
- Wired headphones have their own volume, so the speakers come back at their own level.

## New in 2.0.18

- **Bluetooth headphones**: the sound of apps and of HDMI plays in the headphones, and the projector's speakers stay
  silent. The headphones' own volume counts when they connect.
- **Truer colours in more apps**: apps such as Molotov now show their video the direct way, so they get the colour
  conversion of 2.0.9 too, and no frames are lost on the way.
- **Faster start**: about 8 seconds less, and the first video after a restart opens without its 4 second wait.
- **A message after an update** explains why the fans run at full speed.
- **Better protection on your home network**: other devices can no longer open the projector's files or send it commands
  through a pre-installed app. AirPlay still works.
- **Menu texts corrected in all ten languages**: many came from VAVA and were wrong or unclear.
- VAVA's TV app no longer stops once after an update.

## New in 2.0.9

- **Truer colours**: normal (SDR) video is now converted to the projector's wide colour range, so greens and reds look
  natural. HDR is not changed.
- **A new Standard picture**, tuned on the projector: less green, more balanced contrast. It replaces VAVA's Standard once;
  values you changed yourself stay. The image resets bring it back.
- **Image sliders fixed**: brightness, contrast, saturation, hue and sharpness change the picture again.
- **Audio-video Sync fixed**: 0 is automatic, and your setting adds to the automatic one. It works on HDMI; Prism's own
  video player keeps its automatic sync.
- Opening Image > Advanced no longer changes the colour temperature of the picture mode in use.

## New since 1.0.0

- **Android TV 16.**
- **Fuller sound**: Settings > Audio > Surround Sound offers MStar Surround (on by default), Dolby and No Effect.
- **Voice typing**: hold the microphone key in a text field and speak. First choose the language in Settings > General >
  Voice typing (English, French, German, Spanish, Japanese, Russian or simplified Chinese); it is downloaded once,
  24 to 133 MB. Your voice stays on the projector: the app that listens has no internet access. Everywhere else the key still opens Alexa.
- **Key sounds** play in every app.
- **Update downloads go on while you watch**.
- **Cooling before an update** shows the temperature, with the light at its lowest level until the restart.
- **Updates finish by themselves**: after an update, the projector restarts once more on its own, which confirms the new
  version.

## Known issues

- aptX HD headphones: short cuts are possible during the first 45 seconds or so after they connect.
- If 2.0.19 cannot start after an update from 1.0.0, the projector goes back to 1.0.0 by itself. **Everything on it is erased then**, and the first
  setup opens without saying why.
- The projector can end up in standby during that way back. Turn it on again with the remote.
- The known issues of 1.0.0 about Google services, free space and rare media formats still apply.

## Licences and source

See [`NOTICE`](https://github.com/nipmarsh/VavaChroma/blob/main/docs/release/NOTICE). The source code and build scripts are in
this repository. Problems and questions: [issues](https://github.com/nipmarsh/VavaChroma/issues).
