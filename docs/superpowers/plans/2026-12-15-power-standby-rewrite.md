# Power and Standby Rewrite Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Our own power menu, shutdown timer, power-key rules and boot-to-input in Prism, replacing VAVA's PowerMenu (PM) and ProjectorSettings' (PS) UI and logic, while every shutdown hardware step stays in VAVA's PS services, unchanged.

**Architecture:** Approach 1 of the design. Prism (`org.prism.projector`, platform-signed, privileged, *not* system uid) gets the menu, the timer and the boot-to-input logic. The rules live in plain Java in `core/` (host JUnit). Prism cannot start PS's services itself (they have no `exported`/intent filter, so only the system uid can), so our own framework patch (`frameworks-base.diff`, PhoneWindowManager) gets one guarded entry: a broadcast receiver that only holders of `android.permission.REBOOT` can reach, with two ops, `off` (the existing `chromaPowerOff()`: VAVA's `ShutDownService` + the 20 s safety net) and `screen_off` (VAVA's `DISPLAY_ON_OFF` broadcast + property). In Prism, one class, `PowerCalls`, sends that broadcast. Nothing else in our code touches power.

**Tech Stack:** Java (AOSP `android_app`, `platform_apis`, platform certificate, privileged), JUnit 4.12 from the AOSP tree (`tools/aosp/test-core.sh`), Python 3 `unittest` (`tools/tests/`), the framework patch `tools/aosp/patches/frameworks-base.diff`, shell (`chroma-smc.sh`), the AOSP docker build (`tools/aosp/build.sh`, `tools/aosp/build-app.sh`), adb on test builds, camera photos (`tools/screen-photo.sh`), `tools/projector-check.sh`.

**Spec:** `docs/superpowers/specs/2026-12-15-power-standby-rewrite-design.md` (approach 1, approved by the user 2026-12-15). Research: `.superpowers/sdd/release-rewrites/power-standby-research.md` (section numbers below, "R§n", point there).

## Global Constraints

- Exact VAVA look: layout, colours, fonts, sizes, focus effects and texts copied from PowerMenu.apk's layouts/strings/smali; only the code is ours; images are redrawn (Canvas or vector drawables), never copied; no hint, tooltip or key-help text that VAVA's screens lack.
- Strings: only VAVA's PowerMenu strings, in the languages PowerMenu.apk has (en, de, ar); other locales fall back to English as VAVA's app does.
- Read-only first; then one write at a time, each with its undo, each checked before the next.
- Our code never calls `setLightMode`, `controlGpio`, `setEmmcEnvVar`, raw `powerOff`/`setPowerOnOffMode`, `PowerManager.shutdown`/`reboot`/`goToSleep`, or sets `sys.powerctl`. It only causes VAVA's `ShutDownService` to be started (through the framework op `off`). The one framework exception kept from VAVA: the 8 s forced reboot (`sys.powerctl=reboot`) on the projector's own button, inside PhoneWindowManager.
- Never rename, move, disable or re-filter the PS components SmcService's fan-error/overheat path calls: `com.smc.android.projectorsettings/.ShutDownService`, `.ShutDownActivity` (action `android.intent.action.SHUTDOWN`), nor `.RebootService` (PMS goToSleep), nor `TempWarningActivity` (`android.intent.action.TEMP_WARNING`). Prism declares no intent filter for `SHUTDOWN` or `TEMP_WARNING`.
- PS stays in the image (its services are the hardware steps); PoweronService keeps running from `chroma-smc.sh`.
- Settings keys and values shared with VAVA, exactly: Global `power_state` (1 while the menu is resumed, 0 otherwise), `general_timing_on_standby` (row 0..5), `power_shutdown_timer_start` (ms), `tv_timer_power_off_timer_values` ("-1" on close), `general_default_boot_channel` (0..5), `general_last_channel`. Timer rows: `GeneralTimerSession.TIMEOUT_MS` = {-1, 900000, 1800000, 3600000, 5400000, 7200000}; tick 5000 ms; countdown 10 s, 1 s steps.
- A real Turn Off (and the projector-button and 8 s hold checks) only with the user present; after the power-on, live `AT+Temperature` lines are logged and checked (not only fan settings); stop at once if fans race or a sensor reaches cw >= 68 C / any other >= 64 C.
- The user's light settings are restored after any device test that can change them (a power-on runs PoweronService, which resets light to Standard): `light_model=2`, `light_brightness=3`, `light_brightness_customer=3` (read and saved before the test; restored through `projector-check.sh light_restore`, verified by `settings get`).
- Builds and docker (including `tools/aosp/test-core.sh`) one at a time, each in a Terminal tab with its one-line progress bar; never while another build runs.
- Commits: only when the user asks; `-c user.email=nipmarsh@users.noreply.github.com`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- Prism killed or crashed while the menu is open leaves `power_state=1`: the next remote power press must open the menu, not power off. Framework rule: a press confirms only when `power_state != 0`, the menu was opened > 800 ms ago, **and** the top activity is `org.prism.projector/.PowerMenuActivity`; otherwise `power_state` is reset to 0 and the menu opens. Test: Task 6 `PowerPatch.test_confirm_needs_menu_on_top`; device: Task 9 `stage3 power read` (force-stop with the menu open, `power_state` stays 1, one `input keyevent POWER` opens the menu; never run on a build without this rule).
- Countdown dialog reaching 0 during a test powers the projector off: the timer device check runs only in dry-run mode (hook-only flag), and the real path is tried only in Task 10 with the user. Test: Task 3 `ShutdownCountdownTest.dryRunNeverCallsPowerOff`; Task 9 `stage3 power timer` FAILs on any `power op=off` line.
- Settings values VAVA never writes already stored (`general_timing_on_standby=7`, `power_shutdown_timer_start` in the future, `general_default_boot_channel=9`, wake register read failing): timer closes (VAVA `updateUI` rules), boot goes Home. Tests: Task 2 `ShutdownTimerTest.futureStartCloses`, `outOfRangeRowCloses`; `BootInputTest.unknownChannelGoesHome`, `wakeReadFailedUsesChannel`.
- Turn Off Screen with no way back (light off, the any-key hook not armed): the property must be set by the framework op together with the broadcast. Test: Task 6 `PowerPatch.test_screen_off_sets_property_and_broadcast`; Task 9 `stage3 power screen` (the trap sends a key and `am broadcast ... --ei state 0`).
- The safety path broken by our change (SmcService starts `ShutDownService`/`ShutDownActivity` by name; a Prism filter for `SHUTDOWN` would add a chooser): Task 3 `PowerRules.test_vava_safety_components_untouched`, `test_no_shutdown_or_temp_warning_filter`; Task 9 `stage3 power read` checks both components resolve to PS on the device.

---

## File Structure

```
tools/aosp/device/chroma/apps/Prism/
  core/org/prism/projector/core/
    ShutdownTimer.java          VAVA TimerService rules (commands 0..3, 5 s tick, angle, due)
    ShutdownCountdown.java      the 10 s "It's about to shut down." countdown, cancel, dry run
    PowerDial.java              the menu's Timed Shutdown dial (positions, UP/DOWN wrap, OK twice, Back rules)
    BootInput.java              boot-to-input decision (wake register, boot channel, last channel)
  tests/org/prism/projector/core/
    ShutdownTimerTest, ShutdownCountdownTest, PowerDialTest, BootInputTest
  src/org/prism/projector/
    PowerCalls.java             the only sender of the framework power op (off, screen_off)
    PowerMenuActivity.java      the menu (three tiles, dial, Cancel Timing, toast)
    PowerUi.java                VAVA PowerMenu look (sizes, colours, focus effect, redrawn icons, dial)
    ShutdownTimerService.java   our TimerService (extra "timer-service" 0..3)
    ShutdownCountdownActivity.java  the countdown window
    BootHomeActivity.java       HOME stub: boot-to-input once per process, else VavaMenu HomeForwarder
    HardwareGuard.java          + readWakeReason() (HIDL IMtkTvFApiSystem readReg(0x0e,0x39), read only)
    GeneralActivity.java        shutdown timer row now starts ShutdownTimerService
  res/values{,-de,-ar}/strings_power.xml
  AndroidManifest.xml, etc/privapp-permissions-prism.xml
tools/aosp/patches/frameworks-base.diff     power key rules + power op receiver
tools/aosp/device/chroma/prebuilt/chroma-smc.sh   timeouts fix, PS HomeActivity disabled when Prism is present
tools/aosp/device/chroma/chroma_tv_arm.mk  PowerMenu dropped (Task 11)
tools/tests/test_smc_interface.py          + PowerRules, PowerPatch, WakeRegister classes
tools/tests/test_chroma_smc.py             timeouts block of chroma-smc.sh
tools/projector-check.sh                   + stage3 power read | screen | timer | off
```

---

### Task 1: Read-only groundwork: VAVA's look, device facts, HIDL code

**Files:**
- Modify: `docs/superpowers/specs/2026-12-15-power-standby-rewrite-design.md` (new sections "Look (from PowerMenu.apk)" and "Device facts")

**Interfaces:**
- Produces (written in the design, used by Tasks 4–6): PM focus scale/alpha floats and durations (`MainActivity.onFocusChange`), window theme (`@0x7f0d0005`: opaque or translucent), tile/dial/toast sizes and colours, dial drawable shapes (described for redrawing), what the menu does after Turn Off Screen (finish or stay), the de/ar texts; on the device: the input device name and id that sends KEYCODE_POWER for the projector's own button and for the remote; `exported` state of PS `ShutDownService`; HOME role holder; the HIDL transaction code and parcel writes of `IMtkTvFApiSystem.a_hidl_a_mtktvfapi_sys_read_reg(II)` from PS's bundled `vendor/mediatek/tv/mtktvfactory/V1_0/IMtkTvFApiSystem$Proxy.smali`.

- [ ] **Step 1: Read PowerMenu's look.** Sources: `build/vsmali/PowerMenu/com/smc/gf/powermenu/**` (`MainActivity`, `ShutdownTimerView`, `ShutdownDialog`, `TimerService`) and `aapt2 dump xmltree/resources` of `tools/aosp/device/chroma/prebuilt/vava9/PowerMenu.apk` (output to the scratchpad, never into the repo). Record every value with its file and line. No VAVA file is copied.
- [ ] **Step 2: Device survey (read only, test build with network ADB).** `adb shell dumpsys input` (device ids and names), `adb shell getevent -lp`; `dumpsys package com.smc.android.projectorsettings` (ShutDownService/RebootService/PoweronService exported?); `cmd role get-role-holders android.app.role.HOME`; `cmd package resolve-activity -a android.intent.action.MAIN -c android.intent.category.HOME`; `dumpsys package org.prism.projector | grep userId`. With the user present: `adb shell getevent -l` while the user presses the projector's own power button once (today it opens VAVA's menu; the user presses Back) and the remote's power key once (same). Record device name + id for each.
- [ ] **Step 3: Write both sections into the design.** If PS's services turn out exported, keep the framework op anyway (one path, one place) and note it.
- [ ] **Step 4: Commit (when the user asks).**

---

### Task 2: Timer, dial and boot rules in plain Java (host tests)

**Files:**
- Create: `core/.../ShutdownTimer.java`, `core/.../PowerDial.java`, `core/.../BootInput.java`
- Test: `tests/.../ShutdownTimerTest.java`, `PowerDialTest.java`, `BootInputTest.java` (use `GeneralFakeStore`)

**Interfaces:**
- Consumes: `GeneralStore`, `GeneralTimerSession.KEY`, `START_KEY`, `TIMEOUT_MS`, `MINUTES`.
- Produces:
  - `ShutdownTimer(GeneralStore store, LongSupplier wallClockMs, ShutdownTimer.Host host)`; `static final int INIT = 0, CHANGE = 1, CLOSE = 2, UPDATE = 3; static final long TICK_MS = 5000; static final String OFF_VALUES_KEY = "tv_timer_power_off_timer_values"`; `void command(int what)`; `void tick()`; `int position()`; `long passedMs()`. `Host`: `void schedule(long delayMs)`, `void unschedule()`, `void progress(int position, int angle, long remainingMs)`, `void due()`, `void closed()`.
  - `PowerDial(int storedPosition)`: `int position()`, `boolean selecting()`, `void key(int keyCode)` (19 UP, 20 DOWN), `int ok()` returns `PowerDial.ENTER`, `PowerDial.SET` (store position, timer CHANGE) or `PowerDial.CLOSE_TIMER` (position 0 chosen); `int back(boolean cancelFocused, boolean timerSet)` returns `PowerDial.FINISH` or `PowerDial.FOCUS_CANCEL`.
  - `BootInput.decide(int wakeReason, int bootChannel, int lastChannel): int` → source id (2, 5, 6, 7) or `BootInput.HOME` (-1); `BootInput.WAKE_REG_BANK = 0x0e, WAKE_REG = 0x39`; constants `KEY_BOOT_CHANNEL = "general_default_boot_channel"`, `KEY_LAST_CHANNEL = "general_last_channel"`.

- [ ] **Step 1: Write the tests.**
  - `ShutdownTimerTest`: `initWithNoTimerCloses` (row 0 → `closed()`, nothing scheduled); `changeStartsTickAfter5s` (row 1, `command(CHANGE)` → `schedule(5000)`, passed 0); `tickAdvancesAndReportsAngle` (row 1, 3 ticks → `progress(1, 15000*360/900000, 885000)`); `dueAtTimer` (row 1, 180 ticks → `due()` once, then no schedule); `closeWritesVavaValues` (`command(CLOSE)` → Global `general_timing_on_standby`="0", `tv_timer_power_off_timer_values`="-1", `unschedule()`, `closed()`); `updateResumes` (start = now-60000, row 1 → passed 60000, ticking); `updateDueExactly` (passed == timer → `due()`); `futureStartCloses` (start > now → close); `outOfRangeRowCloses` (`general_timing_on_standby`="7" → close); `startZeroReturnsQuietly` for INIT (VAVA: start 0 → return, no close).
  - `PowerDialTest`: `upFromCloseWrapsTo120` (0 → 5), `downFrom120WrapsToClose` (5 → 0), `firstOkEntersSecondSets`, `okOnCloseClosesTimer`, `backWithTimerFocusesCancel`, `backOnCancelFinishes`, `backWithoutTimerFinishes`.
  - `BootInputTest`: `cecWakePorts` (0x14→5, 0x24→6, 0x34→7, whatever the channel); `channels` (1→HOME, 2→7, 3→6, 4→5, 5→2); `lastSignal` (channel 0: last 5/6/7/2 → same id, last 0 or 3 → HOME); `unknownChannelGoesHome` (9 → HOME); `wakeReadFailedUsesChannel` (wake -1, channel 2 → 7).
- [ ] **Step 2: Run `tools/aosp/test-core.sh` in a Terminal tab (bar; no other docker running).** Expected: COMPILE FAILED (classes missing).
- [ ] **Step 3: Implement the three classes** from R§2.2–2.3 and R§4.2 (VAVA's reversed HDMI ids 7/6/5 vs 5/6/7 kept exactly). No Android imports.
- [ ] **Step 4: Run `tools/aosp/test-core.sh`.** Expected: TESTS PASSED.
- [ ] **Step 5: Commit (when asked).**

---

### Task 3: Power calls, timer service, countdown, and the safety-rule tests

**Files:**
- Create: `core/.../ShutdownCountdown.java`, `tests/.../ShutdownCountdownTest.java`, `src/.../PowerCalls.java`, `src/.../ShutdownTimerService.java`, `src/.../ShutdownCountdownActivity.java`
- Modify: `src/.../GeneralActivity.java` (timer row starts `ShutdownTimerService` by explicit component in our package; drop `TIMER_PACKAGE`), `AndroidManifest.xml` (service `.ShutdownTimerService` exported=false; activity `.ShutdownCountdownActivity` exported=false, `excludeFromRecents`, `launchMode=singleInstance`; `uses-permission REBOOT` and `START_ACTIVITIES_FROM_BACKGROUND`; remove `<package com.smc.gf.powermenu/>` from `<queries>`), `etc/privapp-permissions-prism.xml` (the two permissions), `tools/tests/test_smc_interface.py` (class `PowerRules`)

**Interfaces:**
- Consumes: Task 2 `ShutdownTimer`.
- Produces:
  - `ShutdownCountdown(ShutdownCountdown.Host host, boolean dryRun)`; `static final int START = 10`; `void start()`, `void second()`, `void cancel()`; Host: `show(int seconds)`, `powerOff()`, `dryRunDone()`, `cancelled()`, `scheduleSecond()`. At 0: Global `general_timing_on_standby`="0" is written by the caller through `Host.powerOff()`/`dryRunDone()` before anything else (VAVA order).
  - `PowerCalls.turnOff(Context): boolean`, `PowerCalls.screenOff(Context): boolean` — `sendBroadcastAsUser(new Intent("org.prism.projector.action.POWER").setPackage("android").putExtra("op", "off"|"screen_off"), UserHandle.SYSTEM)`; log `Prism: power op=<op> result=ok|failed`.
  - `ShutdownTimerService`: int extra `"timer-service"` (0..3, as VAVA's); action `org.prism.projector.action.TIMER`; static `boolean dryRun` set only through the Task 4 hook; on `due()` starts `ShutdownCountdownActivity`. Log lines: `Prism: timer cmd=<n> pos=<p> passed=<ms> timer=<ms>`, `Prism: timer tick pos=<p> angle=<a> remaining=<ms>`, `Prism: countdown <n>`, `Prism: countdown cancelled`, `Prism: countdown done dry_run=<true|false>`.
  - Countdown look: full-screen `#ff2c2c2c`, centred 315 x 190 dp panel, number 25 sp `#00bfb2` + "s" 20 sp, `str_shutdown_tip` 16 sp white, focused "Cancel" 180 x 45 dp 16 sp (R§2.3; Task 1 values win where they differ). Cancel or its key → `timer-service`=2.

- [ ] **Step 1: Write the tests.**
  - `ShutdownCountdownTest`: `countsTenToZero` (10 `second()` calls → `show(10..1)` then `powerOff()` once); `cancelStops` (cancel at 7 → `cancelled()`, no `powerOff()`, no more `scheduleSecond()`); `dryRunNeverCallsPowerOff` (dryRun → `dryRunDone()`, `powerOff()` never); `powerOffOnce` (extra `second()` after 0 does nothing).
  - `PowerRules` (python): `test_only_powercalls_sends_the_op` (`org.prism.projector.action.POWER` appears only in `PowerCalls.java`); `test_no_forbidden_power_calls` (no `setLightMode`, `controlGpio`, `setEmmcEnvVar`, `setPowerOnOffMode`, `powerOff(`, `.shutdown(`, `.reboot(`, `goToSleep`, `sys.powerctl`, `ShutDownService`, `RebootService` in Prism `src/` or `core/`); `test_no_shutdown_or_temp_warning_filter` (Prism manifest has no `android.intent.action.SHUTDOWN` or `TEMP_WARNING`); `test_vava_safety_components_untouched` (`ProjectorSettings` in `chroma_tv_arm.mk` `PRODUCT_PACKAGES`; `patch-vava-apks.sh` never names `ShutDownService`, `ShutDownActivity`, `RebootService`, `TempWarningActivity`; `chroma-smc.sh` never disables them); `test_timer_values_are_vavas` (Prism's `ShutdownTimerService` uses `GeneralTimerSession.TIMEOUT_MS` and extra name `"timer-service"`).
- [ ] **Step 2: Run** `python3 -m unittest tools/tests/test_smc_interface.py -v -k PowerRules` → FAIL (PowerCalls missing); `tools/aosp/test-core.sh` → COMPILE FAILED.
- [ ] **Step 3: Implement** `ShutdownCountdown`, `PowerCalls`, the service, the activity, the GeneralActivity switch and the manifest/privapp edits.
- [ ] **Step 4: Run both again.** Expected: PASS / TESTS PASSED. The existing `GeneralTimerSessionTest` must still pass unchanged.
- [ ] **Step 5: Commit (when asked).**

---

### Task 4: The power menu screen

**Files:**
- Create: `src/.../PowerMenuActivity.java`, `src/.../PowerUi.java`, `res/values/strings_power.xml`, `res/values-de/strings_power.xml`, `res/values-ar/strings_power.xml`, drawables `res/drawable/power_ic_off.xml`, `power_ic_timer.xml`, `power_ic_screen_off.xml` (redrawn)
- Modify: `AndroidManifest.xml` (`.PowerMenuActivity` exported=false, `excludeFromRecents`, `launchMode=singleTask`, theme per Task 1; alias `.PowerMenuHook` exported=true, `permission=WRITE_SECURE_SETTINGS`)

**Interfaces:**
- Consumes: `PowerDial`, `ShutdownTimer` (through `ShutdownTimerService` commands), `PowerCalls`.
- Produces: component `org.prism.projector/.PowerMenuActivity` (started by the framework, Task 6). Behaviour per R§2.2: `onResume` Global `power_state`=1 and `timer-service` 3 (or 0 when no timer); `onPause`/Back → `power_state`=0; receivers `android.intent.action.CLOSE_SYSTEM_DIALOGS` and `mtk.intent.input.source` close it; tile Turn Off → `PowerCalls.turnOff`; Turn Off Screen → `PowerCalls.screenOff` (then what Task 1 recorded); Timed Shutdown → `PowerDial`; toast `str_timer_tip` at the top (gravity 0x30, LENGTH_LONG) then finish. Log: `Prism: power menu opened timer=<pos> power_state=1`, `Prism: power menu closed power_state=0`.
- Hook `.PowerMenuHook` extras (read only when started through the alias): `read` (bool: log state, stay open), `tile` (int 0 = Turn Off Screen, 1 = Timed Shutdown, 2 = Turn Off; tile 2 refused unless `confirm_off`=true), `timer` (int row) with `start_ms` (long) and `dry_run` (bool, sets `ShutdownTimerService.dryRun`), `cancel` (bool: Cancel Timing).
- Strings (names as VAVA's): `str_power_off` "Turn Off", `str_timed_shutdown` "Timed Shutdown", `str_sleep` "Turn Off Screen", `cancel_timing` "Cancel Timing", `str_cancel` "Cancel", `str_close` "Close", `str_min_tip`/`str_timer_tip` "%s Min Turn Off", `str_shutdown_tip` "It's about to shut down."; de and ar copied as text from PowerMenu.apk's string table (texts, not files).

- [ ] **Step 1: Write `PowerRules.test_power_strings_are_vavas`** (each `strings_power.xml` text equals PowerMenu.apk's for en/de/ar, read with `aapt2 dump strings` when `prebuilt/vava9/PowerMenu.apk` exists, else skip) and `test_no_extra_power_texts` (no string in `strings_power.xml` that PowerMenu lacks). Run → FAIL.
- [ ] **Step 2: Write the strings, `PowerUi` (Task 1 values: `#ff2c2c2c`, tiles 116 dp / centre 130 dp, 70 dp icon in 116 x 116, 14 sp white labels, 17 dp gap, Cancel Timing 163 x 45 dp `#6d6d6d`, dial text `#FFFFFF` focused / `#6D6D6D` not, focus scale/alpha as recorded) and the activity with its hook.** Run the python tests → PASS.
- [ ] **Step 3: Build Prism alone** (`tools/aosp/build-app.sh Prism`, Terminal tab with its bar, no other docker running) and install with `tools/aosp/adb-install-test.sh`. Open through `adb shell am start -n org.prism.projector/.PowerMenuHook --ez read true`; `tools/aosp/ui-text.sh` lists exactly the three labels; camera photo next to a photo of VAVA's menu (still installed). `power_state` is 1 while open, 0 after `input keyevent BACK`. No tile is pressed in this step.
- [ ] **Step 4: Commit (when asked).**

---

### Task 5: Boot-to-input moves to Prism

**Files:**
- Create: `src/.../BootHomeActivity.java`
- Modify: `src/.../HardwareGuard.java` (`int readWakeReason()`: one HIDL call to `vendor.mediatek.tv.mtktvfactory@1.0::IMtkTvFApiSystem` read-reg with (0x0e, 0x39), code from Task 1; -1 on any failure), `AndroidManifest.xml` (`.BootHomeActivity`: MAIN + HOME + DEFAULT, priority 2, `Theme.NoDisplay`, `excludeFromRecents`, `noHistory`; alias `.BootInputHook` with `WRITE_SECURE_SETTINGS`), `tools/aosp/device/chroma/prebuilt/chroma-smc.sh` (right after the package-manager wait: `pm path org.prism.projector >/dev/null 2>&1 && pm disable com.smc.android.projectorsettings/.HomeActivity`), `tools/tests/test_smc_interface.py` (class `WakeRegister`; update `AudioHal.test_guard_sends_only_allowed_codes` to allow the second transact)

**Interfaces:**
- Consumes: `BootInput.decide`, `HardwareGuard.get(Context)`.
- Produces: first `onCreate` per process: `BootInput.decide(readWakeReason(), channel, last)`; a source id → `startActivity(new Intent("com.android.tv.action.VIEW_INPUTS").putExtra("showSourceId", id))`; HOME (and every later Home) → Global `general_last_channel`=0 and `org.chroma.vavamenu/.HomeForwarder` (as PS's patched stub does today). Log: `Prism: boot input wake=0x<hex> channel=<c> last=<l> target=<id|home> dry_run=<bool>`. Hook extra `dry_run` (bool): log only, no jump, no write.

- [ ] **Step 1: Write the tests.** `WakeRegister.test_code_and_parcel_match_vava` (code and `write*` order of our read-reg call equal those in PS's `IMtkTvFApiSystem$Proxy.smali`, flags 0; skip when `build/vsmali` is missing); `test_guard_sends_no_other_system_code` (the only `IMtkTvFApiSystem` code in `HardwareGuard.java` is read-reg; no `setEmmcEnvVar`/env-var code); `PowerRules.test_home_stub_disabled_only_with_prism` (the `pm disable` line in `chroma-smc.sh` is guarded by `pm path org.prism.projector`). Run → FAIL.
- [ ] **Step 2: Implement the guard call, the activity, the manifest and the `chroma-smc.sh` line.** Run tests → PASS; `tools/aosp/test-core.sh` → TESTS PASSED.
- [ ] **Step 3: Device, read only:** install Prism (test build); `am start -n org.prism.projector/.BootInputHook --ez dry_run true`; the log line's `wake=` is a value VAVA defines (0, 0x14, 0x24, 0x34, or another logged as is) and `target` equals `BootInput.decide` for the current `general_default_boot_channel`. Nothing is disabled on the device in this step (the `chroma-smc.sh` change arrives with the Task 7 image).
- [ ] **Step 4: Commit (when asked).**

---

### Task 6: Framework: power key rules and the power op

**Files:**
- Modify: `tools/aosp/patches/frameworks-base.diff` (PhoneWindowManager hunks around `chromaPowerKey`, `chromaPowerOff`, the `KEYCODE_POWER` case, `systemReady`)
- Test: `tools/tests/test_smc_interface.py` (class `PowerPatch`, reading the added lines of the diff)

**Interfaces:**
- Consumes: Task 1 "Device facts" (projector button's input device name), component names of Tasks 4.
- Produces:
  - `chromaPowerKey()` opens `org.prism.projector/.PowerMenuActivity` (fallback when it throws: `com.smc.gf.powermenu/.MainActivity` until Task 11, then `chromaPowerOff()`); confirm rule from Review Focus line 1.
  - `boolean chromaIsProjectorButton(KeyEvent e)`: `InputManager.getInstance().getInputDevice(e.getDeviceId())` name equals the name recorded in Task 1.
  - KEYCODE_POWER while `interactiveAndOn`: projector button key-down posts `mChromaForceReboot` after 8000 ms (`SystemProperties.set("sys.powerctl", "reboot")`, log `chroma: power button held 8 s, rebooting`), key-up removes it and, when the reboot has not fired, calls `chromaPowerOff()` (log `chroma: projector button, powering off`); remote key-up → `chromaPowerKey()` as today.
  - Receiver registered in `systemReady`: action `org.prism.projector.action.POWER`, `registerReceiver(r, filter, android.Manifest.permission.REBOOT, mHandler)`; extra `op`: `"off"` → `chromaPowerOff()`; `"screen_off"` → broadcast `com.smc.common.service.DISPLAY_ON_OFF` with `state`=1 then `SystemProperties.set("com.smc.common.service.DISPLAY_ON_OFF", "1")`; anything else ignored and logged. Log `chroma: power op=<op> from uid <uid>`.
  - `chromaPowerOff()`, the `RebootService` hunk in PowerManagerService and the ShutDownService/RebootService names: unchanged.

- [ ] **Step 1: Write `PowerPatch` tests:** `test_menu_is_prism`; `test_confirm_needs_menu_on_top`; `test_op_receiver_needs_reboot_permission`; `test_only_two_ops` (string literals compared to `op` are exactly `off`, `screen_off`); `test_screen_off_sets_property_and_broadcast`; `test_force_reboot_only_projector_button_8000ms`; `test_shutdown_and_reboot_service_names_unchanged` (`com.smc.android.projectorsettings.ShutDownService` in `chromaPowerOff`, `.RebootService` in PMS, 20000 ms safety net kept). Run → FAIL.
- [ ] **Step 2: Edit the diff.** Keep it applying: run `tools/aosp/apply-patches.sh` only when no build is running and only as part of the Task 7 build (it runs in docker); until then the python tests are the check.
- [ ] **Step 3: Run the tests → PASS.**
- [ ] **Step 4: Commit (when asked).**

---

### Task 7: Timed Screensaver survives power-on; test image

**Files:**
- Modify: `tools/aosp/device/chroma/prebuilt/chroma-smc.sh` (the timeouts block between new markers `# >>> timeouts` / `# <<< timeouts`)
- Create: `tools/tests/test_chroma_smc.py`

**Interfaces:**
- Produces: when Global `customer_screen_saver_timer` is 1..4 (a Timed Screensaver chosen), `screen_off_timeout`, `screensaver_enabled` and `screensaver_components` are left as stored; otherwise (unset, 0 or another value) `screen_off_timeout`=2147483647 and `screensaver_enabled`=0 as today. Always, as today: `stay_on_while_plugged_in`=7, `sleep_timeout`=-1, `attentive_timeout`=-1.

- [ ] **Step 1: Write `test_chroma_smc.py`:** runs only the marked block with `/bin/sh` and a fake `settings` in `PATH` backed by a temp file; `test_close_forces_never_sleep` (unset and "0" → 2147483647 / 0), `test_timed_choice_kept` ("3" with `screen_off_timeout`=300000, `screensaver_enabled`=1 → unchanged), `test_odd_value_forces_never_sleep` ("9"), `test_sleep_and_attentive_always_off`. Run → FAIL.
- [ ] **Step 2: Edit the block.** Run → PASS.
- [ ] **Step 3: Full test build** (`tools/aosp/build.sh` in a Terminal tab with its bar; only when no other build or docker job runs): framework patch, Prism, `chroma-smc.sh`. PowerMenu still in the image (fallback). The user installs it with the power button (USB stick). After boot: live `AT+Temperature` lines in logcat, `cmd role get-role-holders android.app.role.HOME` = `org.prism.projector`, PS's HomeActivity listed under `disabledComponents` in `dumpsys package com.smc.android.projectorsettings`.
- [ ] **Step 4: Commit (when asked).**

---

### Task 8: `projector-check.sh stage3 power` (script)

**Files:**
- Modify: `tools/projector-check.sh` (functions `stage3_power_read`, `stage3_power_screen`, `stage3_power_timer`, `stage3_power_off`, `power_restore`, table printer; dispatch `stage3 power read|screen|timer|off`; header and usage lines)

**Interfaces:**
- Consumes: the log lines of Tasks 3–6, the existing helpers (`line`, `mark_log`, `wait_log`, `photo`, `check_temps`, `light_get`, `light_restore`, `stage3_exit`, `abort_stage3`), absolute limits cw >= 68 C / others >= 64 C.
- Produces, each with a PASS/FAIL/INFO table and an EXIT trap:
  - `read`: nothing pressed: menu via `.PowerMenuHook --ez read true`, three labels on screen (uiautomator), `power_state` 1 then 0 after Back; `cmd package resolve-activity` for `android.intent.action.SHUTDOWN` and `TEMP_WARNING` = PS; `pm dump` shows PS `ShutDownService` enabled; boot input dry run line; force-stop with the menu open, then one `input keyevent POWER` must open the menu (log `power menu opened`), never `power op=off`; Back.
  - `screen`: saves light values; `.PowerMenuHook --ei tile 0`; logcat `AT+LightSource=Off`, `getprop com.smc.common.service.DISPLAY_ON_OFF` = 1, photo dark; `input keyevent DPAD_DOWN`; `AT+LightSource=On`, property 0, photo bright. Trap: a key, then `am broadcast -a com.smc.common.service.DISPLAY_ON_OFF --ei state 0`, verified by photo and log.
  - `timer`: saves `general_timing_on_standby`/`power_shutdown_timer_start`; hook `--ei timer 1 --el start_ms <now-900000+20000> --ez dry_run true`; countdown lines 10..1 appear, `countdown done dry_run=true`, Global key back to 0, **any `power op=off` line = FAIL and abort**; second run: Cancel at <= 7 (hook `cancel`) → `countdown cancelled`, keys closed. Restore: `settings put global` both saved values (or `delete` when they were unset), then `.PowerMenuHook --ez read true` (its `timer-service` 3 / 0 re-reads them), verified by `settings get` and the `timer cmd=` line. Force-stop Prism at the end (clears `dryRun`).
  - `off`: refuses to run unless the user types `yes` at the prompt in the Terminal tab ("The projector will power off. Are you next to it?"); saves light values; temperature log streaming; `.PowerMenuHook --ei tile 2 --ez confirm_off true`; records `power op=off`, `chroma: power op=off`, `ShutDownService` lines until adb drops; then waits (bar) for the user to press power and adb to return; checks `PoweronService started`, `boot input ... target=` line, then 10 minutes of `AT+Temperature` lines (no gap > 12 s, under the limits, fans not racing per MonitorService lines); `light_restore` to the saved values (expected 2/3/3), verified.
- [ ] **Step 1: Write the functions and dispatch.** `bash -n tools/projector-check.sh` → no output; `tools/projector-check.sh stage3 power` → usage, exit 2.
- [ ] **Step 2: Commit (when asked).**

---

### Task 9: Device checks without a power-off (stages read, screen, timer)

**Files:** Modify the design's "Checks" with the results (date, build, PASS per stage).

- [ ] **Step 1: `tools/projector-check.sh stage3 power read`** (Terminal tab). Expected: `STAGE3 POWER READ PASS`.
- [ ] **Step 2: `tools/projector-check.sh stage3 power screen`.** Expected PASS; light back on both photos; saved light values equal after.
- [ ] **Step 3: `tools/projector-check.sh stage3 power timer`.** Expected PASS; no `power op=off` line.
- [ ] **Step 4: Remote, by hand with the user watching: open the menu with the remote's power key, Back; open it, move to Timed Shutdown, OK, UP/DOWN through Close/15/30/60/90/120, Back; set 15, Cancel Timing.** Photos of each next to VAVA's menu photos from Task 4. Any difference in look: fix in `PowerUi` before Task 10.
- [ ] **Step 5: Write the results into the design. Commit (when asked).**

---

### Task 10: Real Turn Off and the power keys (user present)

**Files:** the design's "Checks".

- [ ] **Step 1: Ask the user in chat when they can be next to the projector.** Not before.
- [ ] **Step 2: `tools/projector-check.sh stage3 power off`** (the user answers the prompt and presses the power button to start it again). Expected PASS: VAVA's ShutDownService ran (log), power-on normal, 10 minutes of temperatures under the limits, light back to 2/3/3.
- [ ] **Step 3: Projector button (user presses it, power-on again afterwards, temperatures and light as in Step 2):** one short press powers off at once (log `chroma: projector button, powering off`). Remote: first press opens the menu, a second press after 1 s powers off (only if the user wants this second power cycle now).
- [ ] **Step 4: 8 s hold (only if the user agrees at that moment; it is VAVA's forced reboot without the light/GPIO steps):** log `chroma: power button held 8 s, rebooting`, boots normally, temperatures and light restored as in Step 2.
- [ ] **Step 5: Write the results into the design. Commit (when asked).**

---

### Task 11: Drop VAVA's PowerMenu from the image; soak

**Files:**
- Modify: `tools/aosp/device/chroma/chroma_tv_arm.mk` (remove `PowerMenu` from `PRODUCT_PACKAGES`; `ProjectorSettings` stays), `tools/aosp/patches/frameworks-base.diff` (drop the PowerMenu fallback in `chromaPowerKey`: menu missing → `chromaPowerOff()`), `tools/tests/test_smc_interface.py` (`PowerPatch.test_no_powermenu_left`, `PowerRules.test_powermenu_not_in_image`), the design's "Checks".

- [ ] **Step 1: Write the two tests; run → FAIL. Edit; run → PASS.**
- [ ] **Step 2: Full test build** (Terminal tab with its bar, nothing else running); the user installs it.
- [ ] **Step 3: Run `stage3 power read`, `screen`, `timer` again: all PASS.** `pm path com.smc.gf.powermenu` is empty; `ShutDownService`/`ShutDownActivity` still resolve to PS.
- [ ] **Step 4: One evening of normal use, then `tools/projector-check.sh soak '<start>'`: PASS** (no warnings, temperatures within the Android 9 range, no crash).
- [ ] **Step 5: Write results into the design. Commit (when asked).** Release builds get the power rewrite only after this task.
