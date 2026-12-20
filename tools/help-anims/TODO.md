# Help animations: screens still to capture

Written by `swift tools/make-help-anims.swift render`; do not edit. Capture with `tools/help-anims/capture.sh`, review the masks (`masks.json`), then run `tools/help-anims/render.sh`.

Clips made: a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a12

- **a6**: clip stops early; screens to capture: `audio-output-mode.png` (Audio > Output Mode (RAW/PCM): only shown with SPDIF/HDMI ARC; no hook, by hand)
- **a9**: The USB stick part (the stick's folder with an APK, then OK) is captured BY HAND only: with a separate stick holding only a test file, and only when the user is there. capture.sh never opens a USB stick. Until then the clip stops at Files with the stick's card focused.
- **a10**: Needs a new clip: the answer now starts with Settings > About > Software update (text changed 2026-12-17); the current clip shows only the USB-stick install.
- **a11**: no clip. Text-only by design (ruling 2026-12-19): the answer says what the update check sends, and no screen shows that.
