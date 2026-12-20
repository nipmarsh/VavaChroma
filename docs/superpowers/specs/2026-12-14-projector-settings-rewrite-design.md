# Projector settings rewrite (phase 1 of replacing VAVA's apps)

Date: 2026-12-14. Status: approved by the user (2026-12-14).

## Why

The first public Android 13 release waits until VAVA's essential apps are our own (decision of
2026-12-14, see the release-build design). VAVA no longer maintains them, and their apps cannot be
published. Projector settings come first: it holds the most hardware features. Power/standby, HDMI
inputs, picture settings and remote pairing follow, each with its own design.

The user's rule for all of it: **"be very careful when rewriting, this has to be tested like hell so it
will break nothing."** A mistake here drives real hardware (light source current, focus motor, image
chip), so safety beats speed everywhere in this document.

## Goals

- Our own app, **Chroma Projector**, with the four hardware screens VAVA's GFSettings "Picture" area
  has today:
  - **Projection mode**: table/ceiling, front/rear (mirror).
  - **Focus**: the electric focus motor.
  - **Keystone**: the 8-point corner/middle correction, with a reset.
  - **Light brightness**: VAVA's brightness presets.
- A read-only **status page**: fan speeds, temperatures, MCU/DDP/FPGA firmware versions.
- No VAVA code in it: it talks to VAVA's SmcService through interface files (`.aidl`) we write
  ourselves. A later phase replaces SmcService with our own service answering the same interface, so
  the app does not change then.
- Same results as VAVA's app, checked on the projector, value by value.

## Non-goals (later phases)

- Picture settings (colour, sharpness, modes, via MediaTek's `MtkTvConfig`).
- HDMI inputs, power/standby, remote pairing.
- Fan control. Fans stay with whatever drives them today; our app only reads them.
- Removing VAVA's apps. GFSettings and ProjectorSettings stay installed during phase 1.
- VAVA's background services in ProjectorSettings: power-on, shutdown, reboot and the temperature
  warning (`TempWarningActivity`). They keep running untouched; replacing them is the power phase.

## Anti-goals (a failure even if the app works)

- Any value sent to the hardware that VAVA's own app would never send.
- Any change that needs a USB restore to undo.
- Any loss of the temperature protection that runs today.
- VAVA code, VAVA's Java library or VAVA's client `.so` files shipped in our app.

## How VAVA's apps reach the hardware today (found by decompiling)

- GFSettings → VAVA's Java library `com.smc.android.jar` (`SmcProjectorManager`, `SmcMotorManager`,
  `SmcLightManager`, `SmcFanManager`) → binder `"SmcService"` (AIDL interfaces in `com.smc.android.aidl`:
  `ISmcService`, `IProjectorService`, `IMotorService`, `ILightService`, `IFanService`, `ILedService`,
  events through `IEventClient`) → the app `com.smc.common` (SmcService.apk, VAVA's, on system) → JNI
  `lib*manager_jni`/`lib*manager_hidl` → HIDL → six services on the **vendor partition**:
  `vendor.smc.hardware.{projector,fan,light,motor,led,keytouch}@1.0-service`.
- SmcService is the only HIDL client. It paces commands (`setGeneralStrCmd` and `setTrapzoidCorrection`
  are queued with a 100 ms gap in the library) and fans out fan/temperature events to every
  `IEventClient`; VAVA's fan app (`MonitorService`) depends on it.
- The vendor partition is VAVA's Android 9 vendor and stays on every projector: our install only writes
  system (and boot). So the services are always there.
- What each screen calls:
  - Projection mode: `SmcProjectorManager.setProjectionMirrorType(int)`; stores Settings key
    `projection_mode`. Raw commands `AT+InstallationMode=TableFront|TableRear|CeilingFront|CeilingRear`
    also exist in VAVA's code.
  - Focus: `SmcMotorManager.setMotorFocus(MotorFocusParameters)` → HAL `set_motor_focus(ST_Motor_Focus_Data)`.
  - Keystone: `SmcProjectorManager.setTrapzoidCorrection(int, TrapezoidSetting)` with 8 points (16
    coordinates: top/bottom/left/right, corners and middles) and `setCoordinatesIndex`;
    `getTrapzoidCorrection` reads it back. VAVA writes no Settings keys for it: the value is kept by
    SmcService/the controller. VAVA's limits (in `TCPresent`): ±400, ±300 and 330.
  - Light brightness, two parts: a light-source-mode picker (`LSMBottomFragment`, sets `light_model`)
    and a 10-step custom slider (`LightBrightnessFragment`, sets `light_model=2` and
    `light_brightness`/`light_brightness_customer` = 1..10, sent 500 ms after the last key press). Both
    send `setGeneralStrCmd("AT+SetCurrent=R:r,G:g,B:b,Y:100\n")` with r/g/b from the table
    `DataUtil.LIGHT_R_G_B[index]`.
  - ProjectorSettings also sends `AT+SetCurrent`: `TempWarningActivity` a reduced current during a
    temperature warning, `IrDetectBroadcastActivity` (IR sensor) and `PoweronService` the stored value.
- The projector HAL has 43 functions; fan 3, light 1, motor 1, led 2, keytouch 6 (names read from the
  client libraries' symbols; the list is in the session notes and is re-derived in task 1 below).

## Approaches considered

1. **Our own `.aidl` files for SmcService's binder, our own app on top.** Chosen by the user
   (2026-12-14). SmcService keeps pacing commands and sending temperature/fan events to VAVA's fan app,
   exactly as today. Our app ships no VAVA code. Cost: the files must match VAVA's exactly (method order
   = transaction numbers, parcelable layouts), proved before anything runs; and SmcService (VAVA's code)
   stays in the image until the power phase replaces it with ours.
2. **Our own `.hal` files, straight to the vendor HIDL services.** Rejected: registering for events
   could displace SmcService's callback and silence VAVA's fan app (loss of temperature protection),
   and it skips SmcService's 100 ms command pacing.
3. **Keep VAVA's Java library and write only new screens.** Rejected: the library is VAVA's code, so a
   public release would still ship it.
4. **Talk to the projector's controller directly (serial `AT+` commands).** Rejected: bypasses VAVA's
   fan and temperature handling, a hardware risk.

## Design

### Interface files

- `.aidl` files in package `com.smc.android.aidl`, interface names exactly as VAVA's (`ISmcService`,
  `IProjectorService`, `IMotorService`, `ILightService`, `IFanService`, `IEventClient`, and the
  parcelables phase 1 needs: `TrapezoidSetting`, `MotorFocusParameters`, `FanData`, …), so the binder
  descriptors match. Kept in a small library so the later SmcService replacement reuses them.
- Method order decides the transaction number, and parcelable field order decides the bytes sent.
  Both are taken from VAVA's generated `Stub$Proxy` and parcelable `writeToParcel` code in
  `com.smc.android.jar` (decompiled in `build/smcjar`), never guessed.
- Only what phase 1 uses is written (projector, motor, light, fan, events). led waits.
- Our client keeps VAVA's library's pacing: one command at a time, 100 ms gap for `setGeneralStrCmd`
  and `setTrapzoidCorrection`.

### Hardware safety rules (enforced in code, in one class, `HardwareGuard`)

- **Light**: only the exact `AT+SetCurrent` strings built from VAVA's preset table. No free values, no
  custom slider beyond what VAVA offers. The table is copied as numbers into our code with a test that
  checks each row against VAVA's (read from the decompiled `DataUtil`).
- **Keystone**: each coordinate clamped to VAVA's range (read from VAVA's code); reset sends VAVA's
  reset values.
- **Focus**: only the step commands VAVA's screen sends, one step per key press, no repeat faster than
  VAVA's.
- **Projection mode**: only the four values VAVA uses.
- **No brightness change during a heat warning** (user decision, 2026-12-14): while ProjectorSettings'
  temperature warning is active (its reduced `AT+SetCurrent` is in force), the light screen says why
  and refuses changes. How a warning is detected is found in stage 1 (an SmcService event, the warning
  activity being shown, or a property). If no reliable signal exists, the light screen stays read-only
  whenever the temperature is at or above ProjectorSettings' warning level; if neither works, the light
  screen is left out of phase 1 rather than shipped unsafe.
  - **Finding (task 3, 2026-12-14).** The warning is decided in SmcService, not in ProjectorSettings:
    `com.smc.common.service.MonitorService` (decompiled: `~/chroma-work/smali/SmcService/classes/com/smc/common/service/MonitorService.smali`;
    the Android 13 prebuilt `prebuilt/app/SmcService.apk` has the same dex, its only change is the
    removed `findUpdateFile` call). Smali line numbers below are of that file.
    - *Readings*: every 5 s (`MonitorService$1.smali:67,93`, only while Settings.Global
      `auto_temperature` is 1, the default) it sends `AT+Temperature?`. The reply comes back as
      SmcService event `what=0` (general info, a `BinderString` under Bundle key `messageObj`;
      `smcjar .../SmcProjectorManager$EventHandler.smali:858-923`), which SmcService sends to **every**
      registered `IEventClient` (`DeskDdpEventListener.smali:165-205`), so our app gets the same
      readings. Fields `NtcCw1`, `NtcDmd1`, `NtcRedLaser1`, `NtcGreenLaser1`, `NtcBlueLaser1`,
      `NtcEnv1` (°C; `decodeTemperature`, 1169-1492; `NtcDmd1` keeps only 2 digits, 1266-1282).
    - *Levels*: `switchFanSpeed` (2519-3514) averages two readings (one evaluation per 10 s) and keeps a
      level 0..6 with per-sensor up/down tables (constructor 405-636, arrays 657-911). Level 5 = the
      warning, level 6 = power off. VAVA compares its "G" table against the **red** average (2796-2802,
      2837-2865; the green average is never used), kept as is.
    - *Start*: level becomes 5 (3363-3371) → `sendWarningOrPowerOffMessage(false)` (4095-4157) does
      `startActivity(android.intent.action.TEMP_WARNING)` (4140), which ProjectorSettings'
      `TempWarningActivity` receives (manifest intent filter) and sends the reduced
      `AT+SetCurrent=R:250,G:230,B:260,Y:100` (`TempWarningActivity.smali:35-37`); `isEcoMode=true`.
      Level 5 is reached from level 4 when any average is ≥ env 38, DMD 62, red 48, blue 69 (tables
      row 4, 2685-2738), or at once when CW ≥ 92 or red ≥ 54 (2829-2847).
    - *End*: no event, broadcast, property or Settings key. When the level drops below 5 (and is not 6),
      `exitEco()` (3478-3487 → 1560-1827) re-sends the current from Settings `light_model` /
      `light_brightness`. Leaving level 5 needs, on one averaged pair, env ≤ 32, DMD ≤ 54, red ≤ 43,
      blue ≤ 62, CW ≤ 80 and red ≤ 45 (2742-2811). `TempWarningActivity` itself just closes after 60 s
      or a click (`TempWarningActivity.smali:370-376`, `$1.smali:44-56`, `$2.smali:44-46`); its
      `exit()` (43-310) is never called. So the activity being on screen is **not** the warning.
    - *Level 6*: CW ≥ 95 or red ≥ 55 at once (2851-2869), or level 5 + any of env 43, DMD 63, red 50,
      blue 70 → `ShutDownService` (power off, 3377-3473). A reading of -99 on CW/DMD/R/G/B is "error
      mode": fans 100 %, level kept (2972-3225).
    - **Decision**: no reliable signal (the only start sign is an activity intent, with no end), so
      `HeatLock` uses the temperatures, conservatively: it locks when one reading reaches the level-5
      entry values (env ≥ 38, DMD ≥ 62, red ≥ 48, blue ≥ 69, CW ≥ 92), and unlocks only after
      3 readings in a row each meet the level-5 exit values (any 3 in a row contain one of VAVA's
      averaged pairs, so VAVA has left level 5 too). It starts locked (VAVA may already be at level 5)
      and also locks on any sensor error: a negative value on any of the six sensors (VAVA's -99, or
      "-9" after VAVA's 2-character `NtcDmd1` cut; the reply parser maps a missing or unparsable field to
      a negative value), because in VAVA's error mode nobody watches that sensor. It also locks when the
      last reading is older than 15 s (3 of MonitorService's 5 s polls, `MonitorService$1.smali:93`
      `0x1388`; a clock going back counts as stale), and after such a gap it needs 3 fresh cool readings
      again. Calls take the time: `onTemperatures(cw, dmd, red, green, blue, env, nowMs)`,
      `locked(nowMs)`, `source(nowMs)` → `signal` / `temperature` / `stale` / null, from one monotonic
      clock (`SystemClock.elapsedRealtime()`). `reset()` goes back to the start state. `onSignal(true)`
      (for example, if the app sees `TempWarningActivity` in front) also locks, on top of that.
    - We must **never** register an activity for `TEMP_WARNING`: with two receivers Android shows a
      chooser, and VAVA's reduced current would not be sent.
- **Never called by our app**: `powerOff`, `sendPassthroughCmd`, `setPassthroughMode`, `setFanSpeed`,
  `setRGBLEDLevel`, `setUserTestPattern`, `setBlackScreen`, `setFreeze`, `setActuator*`,
  `autoControlTemperature`, any factory/HDCP/file function, and any `AT+` command other than the light
  presets. The generated interface contains them; `HardwareGuard` is the only class allowed to touch
  the client, and a test fails the build if any other class imports it.

### Settings storage

Our app reads and writes the same Settings keys as VAVA's (`projection_mode`, `light_model`,
`light_brightness`, `light_brightness_customer`); keystone has no key, it is read back from the service. Whatever re-applies them at
boot today keeps working, and VAVA's app and ours always show the same state.

### The app

- `tools/aosp/device/chroma/apps/Prism/` (app name "Prism", package org.prism.projector; user, 2026-12-14), a platform-signed privileged system app like
  VavaMenu, D-pad TV screens.
- Screens: Projection mode, Focus, Keystone, Light brightness, Status (read-only).
- Every change keeps the previous value for undo. Keys behave as on VAVA's same screen: on the projection screen OK applies and keeps the mode and Back just closes (user, 2026-12-14: no "OK / Back" hint, as VAVA has none); the undo stays available to the test hook.
- **Overlay look, like VAVA's (user request, 2026-12-14):** every screen is drawn over the live
  picture (translucent window, no dimming; the video keeps playing). Same geometry as VAVA's menus,
  measured on the device: menus are a right-side panel (x 1240–1920 of 1920, full height, rows about
  152 px, title row 154 px, a value and a chevron on the right of a row, a description line over the
  video to the left of the panel); option pickers (projection mode, light presets) are a bottom bar
  (y 920–1080, horizontal tiles about 564 px wide, focused tile highlighted); the focus screen is
  full-screen black with four corner test patterns, a centre target and a hint line.
- **Exactly VAVA's look (user, 2026-12-14: "the goal is just a rewrite so code is not anymore
  vava's"):** same layout, sizes, colours, fonts, text, icons and focus effects as VAVA's screens,
  taken from VAVA's layouts and values and checked side by side on the projector. Only the code is
  ours. Images are redrawn by us (vector drawables that look the same); VAVA's image files are never
  copied into our app, and no VAVA or brand logo appears.
- Added to the test build next to VAVA's apps. VavaMenu's "Projector settings" tile keeps pointing to
  VAVA's app until ours passes every check below; then it points to ours.

## Test plan (each stage must pass before the next starts)

1. **Interface match, on the Mac, before the projector runs anything.**
   - Extract from VAVA's decompiled `Stub$Proxy` classes, per method: descriptor, transaction number and
     the sequence of parcel writes/reads; from each parcelable, its `writeToParcel` field order.
   - Build our `.aidl` files and decompile the generated classes the same way.
   - A test compares both tables; any difference fails.
   - Also found here: how a heat warning can be detected (see Hardware safety rules).
2. **Read-only build on the projector.**
   - App with only the Status page and read calls (`getFanSpeeds`, `getFanRPMandTemperature`,
     `getMcuFwVersion`, `getDdpVersion`, `getFpgaFwVersion`, `getTrapzoidCorrection`, `getSavedDCIndex`).
   - Every value must equal what VAVA's app and `AT+Version?`/`AT+Temperature?` in logcat show.
   - `lshal` shows the services before and after; no service restarts, no tombstones, no new SELinux
     denials from our app.
3. **Writes, one at a time, safest first**: projection mode → focus → keystone → light brightness.
   For each:
   - temperature log running the whole time; stop at once if fans race or temperature climbs;
   - camera photo before and after (`tools/screen-photo.sh`);
   - set a value, compare the picture and the read-back with what VAVA's app gives for the same value;
   - undo, and check the picture is back to the "before" photo;
   - reboot, check the value survived exactly as it does with VAVA's app.
4. **Side-by-side**: change a value in our app, open VAVA's app, it shows the same; and the reverse.
5. **Soak**: one evening of normal use with our app as the default (VavaMenu tile switched), no
   hardware or temperature warnings.

All of this on test builds (network ADB on). The release build gets Prism only after stage 5.

## Done when

- All five test stages pass and the results are written in this document's check list.
- VavaMenu's tile opens Prism; VAVA's GFSettings picture screens are no longer needed for
  projection, focus, keystone and light.

## Calls made during review (2026-12-14)

- Light screen covers both VAVA parts: the mode picker and the 10-step slider, same table, same 500 ms
  delay.
- Reference for "same results": VAVA's apps on the Android 13 test build (an Android 9 capture would need
  a restore and reinstall). Where a value can also be checked against Android 9 records (backup reports,
  logcat `AT+` lines), it is.
- Status-page values that arrive by events are read the way VAVA's apps read them; stage 2 also checks
  that VAVA's `MonitorService` keeps receiving its events while our app is open.

## Left to the builder

- Screen layout and wording (follow VavaMenu's look).
- How the parcel-write tables are extracted from the client libraries (disassembly, or tracing calls
  on the projector with VAVA's app).
- Test framework details (host JUnit for `HardwareGuard`, Python under `tools/tests/` for the
  interface-match test, shell for device checks).
