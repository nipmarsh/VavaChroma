# Projector Settings Rewrite (phase 1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Our own app, ChromaProjector, that replaces VAVA's projection-mode, focus, keystone and light screens and adds a read-only status page, without shipping any VAVA code.

**Architecture:** The app talks to VAVA's `SmcService` binder through `.aidl` files we write, matching VAVA's interfaces transaction for transaction. All hardware rules live in plain-Java classes (`core/`, tested on the host). One Android class, `HardwareGuard`, is the only code allowed to touch the binder interfaces. Device stages follow the design's test plan, one at a time.

**Tech Stack:** Java (AOSP `android_app`, `platform_apis`, platform certificate, privileged), AIDL, JUnit 4.12 from the AOSP tree, Python 3 `unittest`, the AOSP docker build (`tools/aosp/build-app.sh`), adb (test builds only), camera photos (`tools/screen-photo.sh`).

**Spec:** `docs/superpowers/specs/2026-12-14-projector-settings-rewrite-design.md` (approved 2026-12-14).

## Global Constraints

- No VAVA code, VAVA Java library or VAVA `.so` in the app; VAVA's decompiled code (`build/smcjar`, `build/vsmali`) is read only by tests and never copied into the app.
- Interface names exact: package `com.smc.android.aidl`; descriptors `com.smc.android.aidl.ISmcService`, `…IProjectorService`, `…IMotorService`, `…ILightService`, `…IFanService`, `…IEventClient`; binder name `"SmcService"`.
- Light: only `AT+SetCurrent=R:<r>,G:<g>,B:<b>,Y:100\n` with r/g/b from VAVA's `LIGHT_R_G_B` table; nothing else ever reaches `setGeneralStrCmd`.
- Keystone clamp: VAVA's limits from `TCPresent` (±400 = 0x190, ±300 = 0x12c, 330 = 0x14a), applied per coordinate exactly as `TCPresent` applies them.
- Pacing: one command at a time, 100 ms gap after `setGeneralStrCmd` and `setTrapzoidCorrection`.
- Never called: `powerOff`/`setPowerOnOffMode`, `sendPassthroughCmd`, `setFanSpeed`, `setFanSpeedMax`, `setFanSpeeds`, `setRGBLEDLevel`, `setUserTestPattern`, `setBlackScreen`, `setFreeze`, `setActuator*`, `autoControlTemperature`, `setImageAll`, `setDisplyModeInfo`, `setBrightMode`, `setModeSelection`, `setLedOnOff`, `setVKeyStone`, `init`, `dcIndexSelection`, `setDdp3dEnable`, `ILightService.setLightMode`, `IMotorService.autoCorrect`, any factory/HDCP/file function.
- No brightness change while a heat warning is active (detection: Task 3).
- Settings keys shared with VAVA: `projection_mode`, `light_model`, `light_brightness`, `light_brightness_customer` (keystone has none; read back from the service).
- Device tests run on the installed release build with network ADB turned on by the user (shell only, no root); the app is not added to any image until stage 5 passes. VAVA's GFSettings and ProjectorSettings stay installed and untouched.
- Hardware safety: temperature log (`AT+Temperature` in logcat) running during every device write; stop at once if fans race or temperature climbs. Camera photo before and after every device step.
- Commits: only when the user asks; `-c user.email=nipmarsh@users.noreply.github.com`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- A key held down on focus or keystone (auto-repeat): commands must not queue faster than the pacer, and must not pile up after the key is released. Test in Task 4 (`CommandPacerTest.heldKeyDropsBacklog`).
- SmcService missing or restarting while a screen is open (binder dies): screens show "projector service not available" and send nothing; no crash. Test in Task 5 step 5 (kill SmcService on device).
- A Settings value outside VAVA's range already stored (e.g. `light_brightness=0` or `12`): the light screen shows the nearest valid step and sends nothing until the user changes it. Test in Task 4 (`LightPresetsTest.storedValueOutOfRange`).
- Back pressed in the middle of a change: the previous value is restored, once. Test in Task 4 (`UndoTest.backRestoresOnce`).
- Heat warning starting while the light screen is open: the screen locks at once, and a pending (500 ms delayed) light command is dropped. Test in Task 4 (`CommandPacerTest.heatLockDropsPendingLight`).

---

## File Structure

```
tools/aosp/device/chroma/apps/ChromaProjector/
  Android.bp                      app + aidl library + host core library + host tests
  AndroidManifest.xml
  aidl/com/smc/android/aidl/      ISmcService, IProjectorService, IMotorService, ILightService, IFanService,
                                  IEventClient, ILedService, ISmcCommon (empty), parcelable declarations
  aidlsrc/com/smc/android/aidl/   TrapezoidSetting, MotorFocusParameters, FanData, BrightMode,
                                  ProjectorImageAllInfo, MotorCorrectResult (Parcelable classes)
  core/org/chroma/projector/core/ LightPresets, KeystoneLimits, ProjectionMode, FocusStep, CommandPacer,
                                  Undo, HeatLock   (plain Java, no Android imports)
  tests/org/chroma/projector/core/  JUnit tests for core
  src/org/chroma/projector/       HardwareGuard, EventClient, MainActivity, StatusActivity,
                                  ProjectionActivity, FocusActivity, KeystoneActivity, LightActivity
  res/                            layouts and strings (look of VavaMenu)
tools/tests/test_smc_interface.py   interface match + import rule + light table match
tools/aosp/test-core.sh             builds and runs the core JUnit tests in docker, with a bar
tools/projector-check.sh            device stage checks (adb logcat + camera), one stage per call
```

---

### Task 1: Interface files that match VAVA's, proved on the Mac

**Files:**
- Create: `ChromaProjector/aidl/com/smc/android/aidl/*.aidl`, `ChromaProjector/aidlsrc/com/smc/android/aidl/*.java`, `ChromaProjector/Android.bp` (java_library `chroma-smc-aidl` only, for now)
- Test: `tools/tests/test_smc_interface.py`

**Interfaces:**
- Produces: java_library `chroma-smc-aidl` with the interfaces and parcelables below, used by Tasks 5–9.

Method order (transaction number = position, from VAVA's `Stub` constants):
- `ISmcService`: getIProjectorService 1, getISmcCommon 2, getILedService 3, getIMotorService 4, getIFanService 5, getILightService 6.
- `IProjectorService`: addClient(IBinder) 1, removeClient(IBinder) 2, dcIndexSelection 3, getSavedDCIndex 4, getMcuTemperature 5, getFanDutyAndTemperature 6, getFanRPMAndTemperature 7, setFanSpeed(int,int,int) 8, autoControlTemperature(boolean) 9, getMcuFwVersion→String 10, getFpgaFwVersion→String 11, getDdpVersion→String 12, init 13, setBlackScreen(int) 14, setProjectionMirrorType(int) 15, getProjectionMirrorType→int 16, setUserTestPattern(int) 17, setVKeyStone(int) 18, getVKeyStone→int 19, setPowerOnOffMode(int) 20, setLedOnOff(boolean) 21, setFreeze(boolean) 22, setRGBLEDLevel(int,int,int) 23, setModeSelection(int) 24, setActuator(boolean) 25, setActuatorPattern(boolean) 26, setImageAll(ProjectorImageAllInfo) 27, setDisplyModeInfo(byte,byte,byte) 28, setBrightMode(BrightMode) 29, getBrightMode→BrightMode 30, setDdp3dEnable 31, getDdp3dEnabled 32, setFanSpeedMax(boolean) 33, setTrapzoidCorrection(int,TrapezoidSetting) 34, getTrapzoidCorrection→TrapezoidSetting 35, setGeneralStrCmd(String) 36, sendPassthroughCmd(int,int) 37. (Signatures of 31/32 and the `void`/`oneway` status of every method: from VAVA's `Stub$Proxy`, Step 1.)
- `IMotorService`: setMotorFocus(MotorFocusParameters)→int 1, autoCorrect→MotorCorrectResult 2, getMotorGpioStatus→int 3.
- `ILightService`: setLightMode(int)→int 1. `IFanService`: setFanSpeed(int,int)→int 1, getFanSpeed(int)→int 2, setFanSpeeds(int)→int 3, getFanSpeeds→int[] 4.
- `IEventClient`: onEvent(android.os.Message)→boolean 1.
- Parcel field order: `TrapezoidSetting` = CoordinatesIndex, TopLeftX, TopLeftY, TopMiddleX, TopMiddleY, TopRightX, TopRightY, LeftMiddleX, LeftMiddleY, MiddleX, MiddleY, RightMiddleX, RightMiddleY, BottomLeftX, BottomLeftY, BottomMiddleX, BottomMiddleY, BottomRightX, BottomRightY (all int). `MotorFocusParameters` = motorMode, direction, circleNumber. `FanData` = fanType, then three ints, then temperature (names of the three: from VAVA's `FanData` fields, Step 1). The others: fields as VAVA's `writeToParcel`, Step 1.
- `ILedService` and `ISmcCommon`: empty interfaces with VAVA's descriptors (only returned, never called).

- [ ] **Step 1: Write `tools/tests/test_smc_interface.py`**

`InterfaceMatch.test_transactions_match`: parses every `*$Stub.smali` in `build/smcjar/com/smc/android/aidl` (VAVA) and in `build/chroma-aidl-smali` (ours, Step 3) into `{interface: {method: (number, oneway, proxy write sequence, reply read sequence)}}`; asserts the two dicts are equal, and prints the differing entries on failure. Write/read sequence = ordered list of `Parcel;->write*`/`read*` calls in each `Stub$Proxy` method. `test_parcelables_match`: the ordered `write*` list in each parcelable's `writeToParcel` equals VAVA's. `test_descriptors_match`: every `DESCRIPTOR` string equal. Skips with a clear message if `build/smcjar` is missing (it is git-ignored).

- [ ] **Step 2: Run it, expect failure** — `python3 -m unittest tools/tests/test_smc_interface.py -v` → FAIL (`build/chroma-aidl-smali` missing).

- [ ] **Step 3: Write the `.aidl` files and parcelable classes; add to `Android.bp`; build the library and decompile it**

`java_library { name: "chroma-smc-aidl", srcs: ["aidl/**/*.aidl", "aidlsrc/**/*.java"], aidl: { local_include_dirs: ["aidl"] }, platform_apis: true }` (sdk_version as the build needs). Add a `--smali` mode to `tools/aosp/build-app.sh` (or a sibling script) that builds `chroma-smc-aidl`, runs `baksmali` on its `classes.dex` in docker and copies the output to `build/chroma-aidl-smali`, with the script's existing bar.

- [ ] **Step 4: Run the test, expect PASS.** Any difference: fix the `.aidl`, never the test's VAVA side.

- [ ] **Step 5: Commit (when the user asks).**

---

### Task 2: Light table and source rules, checked against VAVA

**Files:**
- Create: `core/org/chroma/projector/core/LightPresets.java`, `KeystoneLimits.java`, `ProjectionMode.java`, `FocusStep.java`
- Modify: `tools/tests/test_smc_interface.py` (new test classes); `Android.bp` (add `java_library { name: "chroma-projector-core", srcs: ["core/**/*.java"], sdk_version: "core_current" }`, the plain-Java library the app links in Task 5)

**Interfaces:**
- Produces:
  - `LightPresets.ROWS: int[][]` (VAVA's `LIGHT_R_G_B`, same order), `LightPresets.command(int index): String` → `"AT+SetCurrent=R:%d,G:%d,B:%d,Y:100\n"`, throws `IllegalArgumentException` outside `0..ROWS.length-1`; `LightPresets.indexFor(int lightModel, int lightBrightness): int` (VAVA's mapping from `LSMBottomFragment`/`LightBrightnessFragment`); `LightPresets.clampStored(int lightBrightness): int` (1..10).
  - `KeystoneLimits.clamp(int coordinate, int value): int` (coordinate = VAVA's index 0..17 in parcel order after CoordinatesIndex), `KeystoneLimits.reset(): int[]` (VAVA's reset values).
  - `ProjectionMode.values(): int[]` (VAVA's four `setProjectionMirrorType` values) and `ProjectionMode.isValid(int): boolean`.
  - `FocusStep.forKey(int keyCode): int[] {motorMode, direction, circleNumber}` or `null` (VAVA's values from `ElectricFocusFragment`).

- [ ] **Step 1: Write the tests** in `test_smc_interface.py`: `LightTable.test_rows_match_vava` (rows parsed from `build/vsmali/GFSettings/.../data/DataUtil.smali` `<clinit>` array-data, in assignment order, equal the rows parsed from `LightPresets.java`); `SourceRules.test_keystone_limits_match` (the constants in `KeystoneLimits.java` equal −0x190, 0x190, −0x12c, 0x12c, 0x14a and are used per coordinate as in `TCPresent.smali`); `SourceRules.test_projection_values_match`; `SourceRules.test_focus_values_match`; `ImportRule.test_only_guard_imports_aidl` (no `.java` under `ChromaProjector/src` except `HardwareGuard.java` and `EventClient.java` contains `com.smc.android.aidl`); `ImportRule.test_guard_calls_only_allowed` (the methods `HardwareGuard.java` calls on the interfaces are a subset of: getIProjectorService, getIMotorService, getIFanService, addClient, removeClient, getSavedDCIndex, getMcuTemperature, getFanDutyAndTemperature, getFanRPMAndTemperature, getMcuFwVersion, getFpgaFwVersion, getDdpVersion, setProjectionMirrorType, getProjectionMirrorType, setTrapzoidCorrection, getTrapzoidCorrection, setGeneralStrCmd, setMotorFocus, getFanSpeeds).

- [ ] **Step 2: Run, expect FAIL** (classes missing).
- [ ] **Step 3: Write the four core classes** from the values the tests read (no Android imports).
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit (when asked).**

---

### Task 3: Find how a heat warning can be detected

**Files:**
- Modify: `docs/superpowers/specs/2026-12-14-projector-settings-rewrite-design.md` (record the finding)
- Create: `core/org/chroma/projector/core/HeatLock.java`

**Interfaces:**
- Produces (as built, after review): `HeatLock` with `onTemperatures(int cw, int dmd, int red, int green, int blue, int env, long nowMs)`, `boolean locked(long nowMs)`, `String source(long nowMs)` (null when unlocked, or the reason incl. `"stale"`), `onSignal(boolean)`, `reset()`. Locked at start, on one hot reading, on any negative (error) sensor value, and when the last reading is older than 15 s; unlocks after 3 cool readings in a row (VAVA MonitorService level-5 exit thresholds). The parser must map a missing/unparsable field to a negative value; callers pass `SystemClock.elapsedRealtime()`.

- [ ] **Step 1: Read `TempWarningActivity`, `PoweronService` and whatever starts the warning** in `build/vsmali/ProjectorSettings` (event from SmcService via `IEventClient.onEvent` `Message.what`, a broadcast, or a property) and its temperature threshold. Write what starts and ends the warning into the design's "Hardware safety rules", with file and line.
- [ ] **Step 2: Write `HeatLockTest`** (tests dir): `lockedWhileSignal`, `unlockedAfterSignalEnds`, `lockedAtWarningLevel` (only when no signal source exists).
- [ ] **Step 3: Write `tools/aosp/test-core.sh`**: compiles `core/` and `tests/` with the tree's JDK and runs JUnit 4.12 (`/aosp/prebuilts/tools/common/m2/repository/junit/junit/4.12/junit-4.12.jar` + hamcrest-core 1.3) in docker; one-line bar; exits non-zero on failure. Run it: FAIL.
- [ ] **Step 4: Implement `HeatLock`.** If neither a signal nor a threshold is found in Step 1: stop, tell the user, and drop the light screen from phase 1 (design rule), keeping Tasks 8 without it.
- [ ] **Step 5: Run `tools/aosp/test-core.sh`: PASS. Commit (when asked).**

---

### Task 4: Pacing, undo and the light screen's rules (host tests)

**Files:**
- Create: `core/.../CommandPacer.java`, `core/.../Undo.java`; tests `CommandPacerTest`, `UndoTest`, `LightPresetsTest`

**Interfaces:**
- Produces: `CommandPacer(Clock clock, Sink sink)` with `boolean offer(Command c)` (false when a command of the same kind is already waiting: the newest replaces it), `void tick()`; `Command(kind: String, payload: Object, gapMs: int)`; gap 100 ms for `generalStrCmd` and `trapezoid`, 0 for others; `void drop(String kind)` removes a waiting command of that kind (used when `HeatLock` locks). `Undo<T>` with `begin(T previous)`, `T restore()` (returns the value once, then `null`), `commit()`.

- [ ] **Step 1: Tests**: `CommandPacerTest.gapAfterStrCmd` (two `generalStrCmd` offered at t=0 → second sent at t≥100), `heldKeyDropsBacklog` (30 focus commands offered within 300 ms → at most one waiting at any time; nothing sent after the last `tick` past release), `oneAtATime`, `heatLockDropsPendingLight` (a `generalStrCmd` light command waiting for its 500 ms delay is gone after `HeatLock.onSignal(true)` triggers `drop("generalStrCmd")`; nothing is sent). `UndoTest.backRestoresOnce`, `commitClears`. `LightPresetsTest.commandFormat` (`command(0)` equals the exact string from row 0), `outOfRangeThrows`, `storedValueOutOfRange` (`clampStored(0)==1`, `clampStored(12)==10`, and the screen-level rule: a clamped stored value is shown, not sent).
- [ ] **Step 2: Run `tools/aosp/test-core.sh`: FAIL. Step 3: implement. Step 4: PASS. Step 5: commit (when asked).**

---

### Task 5: HardwareGuard and the read-only status page (device stage 2)

**Files:**
- Create: `src/.../HardwareGuard.java`, `src/.../EventClient.java`, `src/.../MainActivity.java`, `src/.../StatusActivity.java`, `res/…`, `AndroidManifest.xml`; extend `Android.bp` with `android_app { name: "ChromaProjector", certificate: "platform", privileged: true, platform_apis: true, static_libs: ["chroma-smc-aidl", "chroma-projector-core"] }`
- Create: `tools/projector-check.sh`

**Interfaces:**
- Consumes: Task 1 library, Task 2–4 core.
- Produces: `HardwareGuard.get(Context)` (singleton), `boolean available()`, `Status readStatus()` (`mcuFw`, `fpgaFw`, `ddpVersion`, `fanSpeeds:int[]`, `int projectionMode`, `int[] keystone`), event values delivered through `EventClient` to listeners (`void onFanAndTemperature(int[] values)`, `void onSavedDcIndex(int a, int b)`), `void setDeathListener(Runnable)`. Every reading is also logged as `ChromaProjector: status <name>=<value>`. In this task the guard has **no write methods**.

- [ ] **Step 1: Check the projector is reachable.** It runs the signed release build (user, release-keys) with network ADB turned on by the user (2026-12-14): `adb connect $CHROMA_SERIAL` and `adb shell getprop ro.build.type` = `user`. No root: crashes are read with `adb shell dumpsys dropbox --print` (not /data/tombstones), SELinux denials from logcat `avc:` lines (not dmesg). Install the app with `tools/aosp/adb-install-test.sh` (signs with the tree's platform key in `vendor/chroma/security`, the same key as the image).
- [ ] **Step 2: Write `tools/projector-check.sh stage2`**: clears logcat, starts `StatusActivity` by adb, collects 60 s of `ChromaProjector` lines, `AT+Version`/`AT+Temperature` lines and VAVA's `MonitorService` event lines, takes a camera photo, prints a PASS/FAIL table: each status value equals the value VAVA's app/the `AT+` lines give; `MonitorService` still receives events while our app is registered; `lshal` service list identical before/after; no new `dumpsys dropbox` crash entries; no new logcat `avc:` lines naming `org.chroma.projector`. Run it now: FAIL (app missing).
- [ ] **Step 3: Implement the guard (reads + event registration via `addClient(EventClient)` and `removeClient` on stop) and the two activities.** Build and install: `tools/aosp/build-app.sh ChromaProjector` in a Terminal tab with its bar.
- [ ] **Step 4: Run `tools/projector-check.sh stage2`: PASS.** Any mismatch: back to Task 1, never adjust the expected value.
- [ ] **Step 5: Kill SmcService (`adb shell am force-stop com.smc.common`, then let `chroma_smc` start it again) with StatusActivity open**: the screen says "projector service not available", no crash; when the service is back the page recovers. Commit (when asked).

---

### Task 6: Projection mode (device stage 3a, first write)

**Files:** Create `src/.../ProjectionActivity.java`; modify `HardwareGuard` (add `void setProjectionMode(int mode)`: `ProjectionMode.isValid` or throw; writes Settings `projection_mode` as VAVA does); extend `tools/projector-check.sh` with `stage3 projection`.

- [ ] **Step 1: Write `projector-check.sh stage3 projection`**: temperature log running (stop on rise or fan race), photo before; for each of VAVA's four values: set it in our app (adb `am start` with an extra), photo, read back `getProjectionMirrorType` and Settings; set the same in VAVA's GFSettings, photo; the two photos and read-backs must match; undo returns to the "before" photo; reboot, value kept as with VAVA's app. FAIL now.
- [ ] **Step 2: Implement; build/install. Step 3: run, PASS. Step 4: side-by-side (stage 4) for this screen: value changed in ours shows in VAVA's and back. Step 5: commit (when asked).**

---

### Task 7: Focus (device stage 3b)

**Files:** `src/.../FocusActivity.java`; `HardwareGuard.focusStep(int keyCode)` (uses `FocusStep.forKey`, through `CommandPacer`); `projector-check.sh stage3 focus`.

- [ ] Same five steps as Task 6, with: one step per key press, held key never sends more than VAVA's screen does (count `setMotorFocus` calls in logcat for 5 s of held key, compare with VAVA's screen for the same 5 s); focus returned to the start position by the opposite steps; photos sharp at the same step counts as with VAVA's screen.

---

### Task 8: Keystone (device stage 3c)

**Files:** `src/.../KeystoneActivity.java`; `HardwareGuard.setKeystone(int coordinate, int[] values)` (clamped by `KeystoneLimits`, paced 100 ms), `HardwareGuard.resetKeystone()`; `projector-check.sh stage3 keystone`.

- [ ] Same five steps as Task 6, with: each of the 8 points moved to both limits and back; `getTrapzoidCorrection` read-back equals what was sent; reset gives VAVA's reset picture; values survive reboot as with VAVA's screen.

---

### Task 9: Light brightness (device stage 3d)

**Files:** `src/.../LightActivity.java`; `HardwareGuard.setLight(int lightModel, int lightBrightness)` (only via `LightPresets.command(indexFor(...))`, refused while `HeatLock.locked(SystemClock.elapsedRealtime())`, fed by parsing every `AT+Temperature` reply (event what=0) into the six sensors, 500 ms after the last key press, Settings keys written as VAVA does); `projector-check.sh stage3 light`.

- [ ] Same five steps as Task 6, with: every mode and every slider step; the exact `AT+SetCurrent` string in logcat equals the table row; temperature watched through each step, stop on any rise beyond what VAVA's same step gives; heat-lock test on device: trigger the warning by the signal found in Task 3 if it can be triggered safely without heating the projector (e.g. sending the event), otherwise only the host test covers it, and say so in the check list.

---

### Task 10: Soak and switch the menu tile (stage 5)

**Files:** Modify `tools/aosp/device/chroma/apps/VavaMenu/src/org/chroma/vavamenu/Tools.java` (the "Projector settings" tile opens `org.chroma.projector/.MainActivity`), `tools/aosp/device/chroma/chroma_tv_arm.mk` (`ChromaProjector` added to `PRODUCT_PACKAGES`), the design's check list.

- [ ] **Step 1: Full test build with ChromaProjector and the switched tile** (`tools/aosp/build.sh` in a Terminal tab with its bar); the user installs it with the power button.
- [ ] **Step 2: Run every `projector-check.sh` stage again on the full build: all PASS.**
- [ ] **Step 3: One evening of normal use**: the user watches as usual; afterwards `projector-check.sh soak` reads the temperature log and warnings for the evening: no warnings, temperatures within the Android 9 range.
- [ ] **Step 4: Write the results into the design's check list** (date, build, each stage PASS).
- [ ] **Step 5: Commit (when asked).** Release builds get ChromaProjector only after this task.
