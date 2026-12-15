# VAVA Chroma status in Home Assistant

Optional. Shows the projector in [Home Assistant](https://www.home-assistant.io/), refreshed every 30 seconds:

- on / off, and whether an HDMI input or a VAVA screen is showing;
- temperatures: blue, red and green lasers, DMD chip, ambient;
- light level and fan setting;
- whether the Chroma Toolbox watcher is running.

It only reads: nothing is installed or changed on the projector.

## Install

Needs *USB debugging* on (see [Install](../README.md#install)) and a fixed address for the projector, reserved in
your router.

1. Copy `vava_status.py` to `/config/scripts/` on Home Assistant.
2. Copy `vava_chroma.yaml` to `/config/packages/` and put your projector's address in it. If you do not use
   packages yet, add this to `configuration.yaml`:

   ```yaml
   homeassistant:
     packages: !include_dir_named packages
   ```
3. Check the configuration, then restart Home Assistant.

To try the script alone, from any computer with Python 3: `python3 vava_status.py <projector-ip>`

## Good to know

- "Off" means the projector did not answer. It also shows "off" if USB debugging is turned off, if its address
  changes, and during the first part of a start-up.
- The temperatures come from VAVA's own log; they can be missing until it has written the first ones.
- The fan value is the projector's `fan1_percent` setting, not a measured speed.
- The projector cannot be turned on this way: its network is down while it is off.
- The [security note](../README.md#security) about network ADB applies here too.

Tested on one VA-SP003 (`LV068_V1.8.5_20221020`, standard install) with Home Assistant OS 2026.12.
