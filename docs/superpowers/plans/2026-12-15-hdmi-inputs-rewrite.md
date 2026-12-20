# HDMI Inputs Rewrite (our own input bar) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prism gets its own input bar, `InputsActivity`, an exact copy of VAVA's LiveTV `InputsPanelActivity` (look and behaviour). It answers every `com.android.tv.action.VIEW_INPUTS` caller and does the switch itself. LiveTV stays the owner of the picture. VavaMenu's duplicate auto-switch goes away, and ProjectivyInputs writes `general_last_channel`.

**Architecture:** Plain-Java rules (input ids and VAVA names, bar order, connected dots, the switch decision with its `general_last_channel` write and undo) live in Prism `core/` and get host JUnit tests. `InputsActivity` (Android) draws the bar the way Prism's `Ui` draws VAVA's look. It reads connected states from `TvInputManager` and switches the way LiveTV does: it writes `Settings.Global general_last_channel`, then starts `ACTION_VIEW` on `TvContract.buildChannelUriForPassthroughInput(id)` in LiveTV's `TurnkeyUiMainActivity`. Device checks run as one new `tools/projector-check.sh` stage, `stage3 inputs`, first read-only, then one switch at a time, and they always switch back.

**Tech Stack:** Java (AOSP `android_app` Prism: `platform_apis`, platform certificate, privileged), JUnit 4.12 through `tools/aosp/test-core.sh`, Python 3 `unittest` (`tools/tests/test_smc_interface.py`), the AOSP docker build (`tools/aosp/build-app.sh`, `tools/aosp/build.sh`), adb (test builds, network ADB, no root), `adb screencap`.

**Spec:** `docs/superpowers/specs/2026-12-15-hdmi-inputs-rewrite-design.md` (approved; option A). Research: `.superpowers/sdd/release-rewrites/hdmi-inputs-research.md` (section numbers below, "R§n", point into it).

## Global Constraints

- Exact VAVA look and behaviour: layout, colours, fonts, text and order are copied from LiveTV's `InputsPanelActivity` (`activity_input_sources`, `input_source_item`, `source_item_bg_selector`, `InputSourceAdapter`). Only the code is ours. No VAVA code, VAVA library or VAVA `.so` goes in the app. Images are redrawn in our code (Canvas, like Prism `Ui`) and never copied from LiveTV.apk.
- No hint text VAVA lacks: no key help, no tooltip, no title, no extra label on the bar.
- Geometry (VAVA dp; Prism draws at 1080p px = dp x 2, scaled like `Ui`): bar pinned to the bottom, 120dp high, background `#80404143`. Tiles 210dp x 120dp, inner box 160dp x 100dp. Icon 60dp x 60dp, then a 21dp row: dot 7dp (margin end 6dp) and text 14sp `#fff0f0f0`. Focused tile: radius 5dp, gradient `#00877e` → `#00bfb2`, angle 135. The dot shows only when `getInputState(id) == 0` (CONNECTED).
- Order and names: HDMI 1 = HW7, HDMI 2 = HW6, HDMI 3 = HW5, AV = HW2 (`com.mediatek.tvinput/.composite.CompositeInputService/HW2`, never `.hdmi.HDMIInputService/HW2`). USB comes last, only if VAVA's bar shows it (Task 1). HW8 is never shown. Names follow VAVA's rule: the custom label when it is non-empty and not `"null"`, else VAVA's name with the port swap 1↔3 kept. The exact texts are the ones Task 1 records.
- Package stays `org.prism.projector`. The intent is `com.android.tv.action.VIEW_INPUTS`, extra int `showSourceId`, and our filter has a higher priority than LiveTV's.
- The switch is a write to `Settings.Global general_last_channel` = N, then `ACTION_VIEW` + `FLAG_ACTIVITY_NEW_TASK` on `TvContract.buildChannelUriForPassthroughInput(tifId)` with the component `com.mediatek.wwtv.tvcenter/com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity`. The component is named because ProjectivyInputs also answers `content://android.media.tv` VIEW intents (same target as `ProjectivyInputs/MainActivity.java`).
- Connected states come from `TvInputManager` only (`getTvInputList`, `getInputState`, `TvInputCallback`). No MediaTek jar, no `com.mediatek.twoworlds.*`, no `setChgSource`, no `HdmiTvClient`.
- Never called from our code: `setHdmiHpdOnOff`, `readReg`/`writeReg` or any register write, factory calls (`MtkTvUtil.reset*`, factory HAL), `MtkTvConfig.setConfigValue`, `hdmi_control_*` writes. Never unregister or replace `HdmiTvClient.InputChangeListener`.
- Never disable, stop or replace SmcService `MonitorService` (it also runs the fan/temperature monitor). Auto-switch stays VAVA's (`general_auto_change_signal`). The "HDMIn is already connected" notification stays VAVA's (SmcService, untouched).
- Out of scope: LiveTV's Menu-key QuickSetting panel, taking over the TvView/banner/no-signal screen, the boot/wake input jump (it moves to the power plan's Task 5, checked there with `.BootInputHook dry_run`; this plan does not implement it).
- Read-only first, then one write at a time, each with undo. Device tests run one at a time. Every test that switches the input switches back to the input (and `general_last_channel`) it found, also from an EXIT trap. If that fails, it prints a loud NOT RESTORED with the command to run.
- Device tests run on the installed release build with network ADB turned on by the user (shell only, no root): crashes come from `dumpsys dropbox`, denials from logcat `avc:`. UI pictures are `adb screencap` (the TV layer is protected and shows black under the bar). The camera is only for dark or boot screens.
- Builds go through `tools/aosp/build-app.sh Prism` (and `tools/aosp/build.sh` for the full image in Task 8), in docker, one build at a time, each in a Terminal panel tab with its one-line progress bar (percent, `\r\033[K`, width from `tput cols`). Never as a hidden background task. Do not start any build or docker while another build runs. `tools/aosp/test-core.sh` uses docker too, so the same rule applies.
- Commits: only when the user asks; `-c user.email=nipmarsh@users.noreply.github.com`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- `showSourceId` with a number that is not an input (0, 3, 8, 99, or the extra sent as a string): nothing is written, nothing is switched, the activity closes without the bar showing. A missing extra (-1) shows the bar. Test: Task 3 `InputSwitchSessionTest.unknownSourceIdWritesNothing`, `missingExtraShowsBar`.
- A switch asked for while TIF inputs are not registered yet (boot jump from `HomeActivity` early after power-on): the switch still goes out to LiveTV with the fixed TIF id (LiveTV owns the "not ready" retry). It must not depend on `getTvInputList()`. Test: Task 3 `InputSwitchSessionTest.switchNeedsNoInputList` and Task 2 `InputIdsTest.tifIdsAreFixed`.
- A device plugged in or out while the bar is open: only that tile's dot changes. Focus and order stay as they are. Ids that are not in the bar (HW8, `HDMIInputService/HW2`, CEC child ids) change nothing. Test: Task 2 `InputBarTest.stateChangeMovesOnlyThatDot`, `foreignIdsIgnored`.
- OK pressed twice quickly, or a held OK (key repeat): one switch only, and one write. Test: Task 3 `InputSwitchSessionTest.secondChooseIgnored`.
- OK on the input that is already playing while the TV app is on top: the bar only closes, with no write and no new VIEW (VAVA "onItemClick not need"). The same input picked from the home screen does switch. Test: Task 3 `InputSwitchSessionTest.sameInputOnTopOnlyCloses`, `sameInputFromHomeSwitches`.

---

## File Structure

```
tools/aosp/device/chroma/apps/Prism/
  core/org/prism/projector/core/InputIds.java              VAVA numbers <-> TIF ids, VAVA names (plain Java)
  core/org/prism/projector/core/InputBar.java              tiles: order, names, custom labels, dots, first focus
  core/org/prism/projector/core/InputSwitchSession.java    choose / showSourceId decision, last-channel write, undo
  tests/org/prism/projector/core/InputIdsTest.java, InputBarTest.java, InputSwitchSessionTest.java
  src/org/prism/projector/SettingsStore.java               GeneralActivity's private Store moved out (GeneralStore impl)
  src/org/prism/projector/InputsActivity.java              the bar: window, keys, TvInputCallback, the switch
  src/org/prism/projector/InputsUi.java                    bar/tile/dot drawing and the redrawn HDMI/AV/USB icons
  AndroidManifest.xml                                      InputsActivity (VIEW_INPUTS, priority), .InputsHook alias
  etc/privapp-permissions-prism.xml                        REAL_GET_TASKS
tools/aosp/device/chroma/apps/VavaMenu/                    MenuApp/MenuActivity: auto-switch and its switch removed
tools/aosp/device/chroma/apps/ProjectivyInputs/            writes general_last_channel; links chroma-projector-core
tools/tests/test_smc_interface.py                          InputsRules (forbidden calls, VavaMenu, Projectivy)
tools/projector-check.sh                                   stage3 inputs (read, switch)
docs/superpowers/specs/2026-12-15-hdmi-inputs-rewrite-design.md   "Reference facts" (Task 1), check list (Task 8)
```

---

### Task 1: VAVA's bar, read only (reference facts before drawing)

**Files:**
- Modify: `docs/superpowers/specs/2026-12-15-hdmi-inputs-rewrite-design.md` (new section "Reference facts", each with its source)
- Create: `tools/projector-check.sh` function `stage3_inputs_vava` (usage `stage3 inputs vava`; read only)

**Interfaces:**
- Produces: the facts Tasks 2–5 copy. Exact tile texts. Whether USB shows. Whether a CEC device name replaces the port name. Which tile has the first focus. Window dim (`backgroundDimEnabled`/amount) and the window animation. The bar's horizontal placement (centred or left, the tile gap). LiveTV's `VIEW_INPUTS` filter priority and `launchMode`. Whether LiveTV starts `InputsPanelActivity` by explicit component anywhere (those callers keep VAVA's bar).

- [ ] **Step 1: Host facts from LiveTV.apk (read only, no docker)**

From `tools/aosp/device/chroma/prebuilt/vava9/` LiveTV.apk with `aapt2 dump xmltree`/`dump resources`, and the smali in `~/chroma-work/smali/LiveTV`, record: the `InputsPanelActivity` manifest entry (filter priority, launchMode, theme attributes incl. dim and animation), the `activity_input_sources`/`input_source_item` attributes not yet in R§3 (gravity, margins, `HorizontalGridView` spacing/padding), the first-focus rule in `InputsPanelActivity`, and every `const-string`/`setClassName` naming `InputsPanelActivity` outside itself. Nothing is copied into the repo except these facts, written as text.

- [ ] **Step 2: Write `stage3 inputs vava`**

It saves `settings get global general_last_channel` and the top activity (`dumpsys activity activities | grep -m1 topResumedActivity`). It sends the source key (`input keyevent KEYCODE_TV_DATA_SERVICE`) and waits 2 s for `InputsPanelActivity` to be top. It takes `screencap -p` to `$O/vava-bar.png`, then `dumpsys tv_input` to `$O/tv_input.txt` and `cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS` to `$O/resolve.txt`. Then Back. It ends with a check: the top activity and `general_last_channel` equal the saved ones (else FAIL). It presses no OK and switches nothing. Bar and files as the other stages.

- [ ] **Step 3: Run it (Terminal tab)**

Run: `tools/projector-check.sh stage3 inputs vava`
Expected: PASS (nothing changed). `vava-bar.png` shows VAVA's bar.

- [ ] **Step 4: Write "Reference facts" into the design**

Each fact goes in with its source (file:line or the screencap path). The tile texts are read from the screencap. Measure the bar and tile geometry on the screencap (1920x1080 px) and check it against R§3.

- [ ] **Step 5: Commit (when the user asks).**

---

### Task 2: Input ids, names and the bar model (host tests)

**Files:**
- Create: `Prism/core/org/prism/projector/core/InputIds.java`, `InputBar.java`
- Test: `Prism/tests/org/prism/projector/core/InputIdsTest.java`, `InputBarTest.java`

**Interfaces:**
- Consumes: Task 1 facts (texts, USB shown, first focus).
- Produces:
  - `InputIds`: `static final int HDMI1 = 7, HDMI2 = 6, HDMI3 = 5, AV = 2, USB = -2, NONE = -1`. `static final int[] BAR = {7, 6, 5, 2}`. `static String tifId(int number)`: 7/6/5 → `"com.mediatek.tvinput/.hdmi.HDMIInputService/HW" + n`, 2 → `"com.mediatek.tvinput/.composite.CompositeInputService/HW2"`, else `null`. `static int number(String tifId)`: the exact inverse of those four, else `NONE`. `static String vavaName(int number)`: the Task 1 texts (research default `"HDMI1"`, `"HDMI2"`, `"HDMI3"`, `"AV"`). `static boolean valid(int number)`: one of `BAR`.
  - `InputBar(boolean showUsb)`. `List<InputBar.Tile> tiles()` in bar order, USB last when shown. `InputBar.Tile` has `final int number; String name; boolean connected`. `boolean setState(String tifId, int state)`: connected = `state == 0`; false when the id is not a tile. `void setCustomLabel(String tifId, String label)`: used when non-empty and not `"null"` (trimmed), else `vavaName`. `int firstFocus(int lastChannel)`: the rule Task 1 records (research default: index of the tile for `lastChannel`, else 0).

- [ ] **Step 1: Write the tests**

`InputIdsTest`:
- `tifIdsAreFixed`: `tifId(7)` equals `"com.mediatek.tvinput/.hdmi.HDMIInputService/HW7"` and `tifId(2)` equals `"com.mediatek.tvinput/.composite.CompositeInputService/HW2"`. `tifId(8)`, `tifId(0)` and `tifId(3)` are all `null`.
- `numberIsInverse`: every n in `BAR` maps back with `number(tifId(n)) == n`.
- `wrongAvIdIsNotAv`: `number("com.mediatek.tvinput/.hdmi.HDMIInputService/HW2") == NONE`. The same holds for `/HW8` and for a CEC child id `"com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI4"`.
- `namesSwapOneAndThree`: `vavaName(7)` is the HDMI 1 text and `vavaName(5)` the HDMI 3 text.

`InputBarTest`:
- `orderIsVavas`: the tile numbers are `[7, 6, 5, 2]`, or `[7, 6, 5, 2, -2]` with USB.
- `stateChangeMovesOnlyThatDot`: `setState(tifId(6), 0)` makes tile 1 connected and leaves the others unchanged. State 1 or 2 clears it.
- `foreignIdsIgnored`: `setState` for HW8, `HDMIInputService/HW2` or `null` returns false and changes no tile.
- `customLabelNullIgnored`: labels `"null"`, `""` and `"  "` keep the VAVA name; `"Apple TV"` replaces it.
- `firstFocus`: `firstFocus(6) == 1`, and `firstFocus(0) == 0` (or the Task 1 rule).

- [ ] **Step 2: Run, expect FAIL**

Run: `tools/aosp/test-core.sh` (Terminal tab, only when no other build or docker job runs)
Expected: COMPILE FAILED (classes missing).

- [ ] **Step 3: Implement `InputIds` and `InputBar`** (no Android imports; `CoreIsPlainJava` already checks this).

- [ ] **Step 4: Run `tools/aosp/test-core.sh`: TESTS PASSED** (every existing test still passes).

- [ ] **Step 5: Commit (when the user asks).**

---

### Task 3: The switch decision, last channel and undo (host tests)

**Files:**
- Create: `Prism/core/org/prism/projector/core/InputSwitchSession.java`
- Test: `Prism/tests/org/prism/projector/core/InputSwitchSessionTest.java` (uses the existing `GeneralFakeStore`)

**Interfaces:**
- Consumes: `GeneralStore` (existing), `InputIds` (Task 2).
- Produces: `InputSwitchSession(GeneralStore store)` with `static final String LAST = "general_last_channel"`.
  - `void open()` keeps the stored value for undo.
  - `enum Decision { SHOW_BAR, SWITCH, CLOSE_ONLY, OPEN_FILES, REFUSED }`.
  - `Decision fromIntent(int showSourceId)`: -1 → `SHOW_BAR`. A valid number → write `LAST` = n and return `SWITCH`. Anything else → `REFUSED`, with no write.
  - `Decision choose(int number, boolean tvOnTop)`: when `number == intOf(LAST)` and `tvOnTop`, it returns `CLOSE_ONLY`. A valid number → write, then `SWITCH`. `USB` → `OPEN_FILES` (no write). Else `REFUSED`. Only the first `fromIntent`/`choose` that returns `SWITCH`/`CLOSE_ONLY`/`OPEN_FILES` counts. Every later call returns `REFUSED` with no write.
  - `String target()`: `InputIds.tifId` of the switched number, or `null`.
  - `boolean undo()`: puts back the value `open()` saw (`null` → key not set). It works once.
  - A failed `store.put` gives `REFUSED`, so nothing is switched without the write (VAVA writes first).

- [ ] **Step 1: Write the tests**

- `missingExtraShowsBar`: `fromIntent(-1) == SHOW_BAR` with no write.
- `unknownSourceIdWritesNothing`: `fromIntent` of 0, 3, 8 and 99 each give `REFUSED`, and `writes` stays empty.
- `showSourceIdWritesThenSwitches`: `fromIntent(6)` gives `SWITCH`, `value(G, LAST)` is `"6"`, and `target()` is the HW6 id.
- `switchNeedsNoInputList`: there is no input-list argument anywhere, and `target()` comes from `InputIds` only. Asserts `fromIntent(2)` → target `"…CompositeInputService/HW2"`.
- `sameInputOnTopOnlyCloses`: with the store at `LAST=7`, `choose(7, true)` gives `CLOSE_ONLY` with no write.
- `sameInputFromHomeSwitches`: `choose(7, false)` gives `SWITCH`.
- `secondChooseIgnored`: `choose(6, false)` then `choose(5, false)` gives `REFUSED` on the second call, with one write in all.
- `usbOpensFilesWithoutWrite`.
- `failedWriteDoesNotSwitch`: the fake store refuses the put, so the result is `REFUSED`.
- `undoRestoresOnce`: from not set, then `SWITCH`, then `undo()`, the key is not set again. A second `undo()` returns false.

- [ ] **Step 2: Run `tools/aosp/test-core.sh`: FAIL** (class missing).
- [ ] **Step 3: Implement `InputSwitchSession`.**
- [ ] **Step 4: Run `tools/aosp/test-core.sh`: TESTS PASSED.**
- [ ] **Step 5: Commit (when the user asks).**

---

### Task 4: The bar on screen, read only (stage3 inputs read)

**Files:**
- Create: `Prism/src/org/prism/projector/InputsActivity.java`, `InputsUi.java`, `SettingsStore.java` (move `GeneralActivity.Store` here unchanged; `GeneralActivity` uses it)
- Modify: `Prism/AndroidManifest.xml`, `Prism/etc/privapp-permissions-prism.xml`, `tools/tests/test_smc_interface.py` (new class `InputsRules`), `tools/projector-check.sh` (`stage3 inputs read`, usage/header lines)

**Interfaces:**
- Consumes: `InputBar`, `InputIds` (Task 2), `InputSwitchSession` (Task 3, only `fromIntent(-1)` here), the Task 1 facts.
- Produces:
  - The manifest entry `.InputsActivity`: `exported="true"`, `launchMode` as LiveTV's (Task 1; R§3 says singleInstance), `excludeFromRecents="true"`, `screenOrientation="landscape"`, and a translucent theme with the Task 1 dim/animation. It has an intent-filter with action `com.android.tv.action.VIEW_INPUTS`, category `DEFAULT`, and `android:priority` above LiveTV's (Task 1; at least 1).
  - The alias `.InputsHook` (exported, `permission="android.permission.WRITE_SECURE_SETTINGS"`, extras read only through it). In this task it takes only `--ez status true`, which logs `Prism: inputs status <name>=<tifId>:<state> …` in bar order plus `last=<general_last_channel>` and does nothing else.
  - A log line `Prism: inputs bar opened, tiles <name>|<name>|…, focus=<index>`.
  - `uses-permission REAL_GET_TASKS` (privapp file too), used only for "is the TV app on top" in Task 5.

- [ ] **Step 1: Write the rule tests** in `test_smc_interface.py`, class `InputsRules`, over `InputsActivity.java`, `InputsUi.java` and `core/Input*.java` (comments and strings stripped with `code_of`):
  - `test_no_forbidden_calls`: none of `setHdmiHpdOnOff`, `readReg`, `writeReg`, `setConfigValue`, `setChgSource`, `HdmiTvClient`, `InputChangeListener`, `twoworlds`, `MtkTv`, `com.smc`, `setComponentEnabledSetting`, `hdmi_control_` appears.
  - `test_manifest_filter`: the manifest has `VIEW_INPUTS` on `.InputsActivity` with a priority greater than LiveTV's (the number recorded in Task 1, a constant in the test).
  - `test_no_hint_text`: `InputsUi`/`InputsActivity` set no text other than tile names (no `setText(` with a string resource or literal).
  - `test_prism_never_hpd`: across all of Prism `src/` and `core/`, there is no `setHdmiHpdOnOff`, `readReg` or `writeReg`. `setConfigValue` is checked in the inputs files only (`test_no_forbidden_calls`), because the Image menu's existing path stays under `ImageRules`.

  Run: `python3 -m unittest tools/tests/test_smc_interface.py -v -k Inputs`
  Expected: FAIL (files missing).

- [ ] **Step 2: Write `stage3 inputs read`** in `projector-check.sh`. It runs read only, in this order:
  1. Save `general_last_channel` and the top activity. Clear logcat.
  2. Run `cmd package resolve-activity -a com.android.tv.action.VIEW_INPUTS`. It must name `org.prism.projector/.InputsActivity` (FAIL otherwise).
  3. Run `am start -n $PKG/.InputsHook --ez status true`, then compare each tile's state with `dumpsys tv_input` for the same TIF id. Each must be equal; the AV tile is compared on `CompositeInputService/HW2`.
  4. Send the source key and wait for `inputs bar opened`. The tiles must equal Task 1's texts in order. Take a screencap `ours-bar.png` and keep it next to `vava-bar.png` (Task 1) for the side-by-side.
  5. Press DPAD_RIGHT twice and take a screencap of the focus moving. Then Back.
  6. Run `am start -n com.mediatek.wwtv.tvcenter/.nav.inputpanel.InputsPanelActivity` and take `vava-bar-now.png` (VAVA's bar is still there). Then Back.
  7. The end check: the top activity and `general_last_channel` are unchanged. No new dropbox crash. No `avc:` naming `org.prism.projector`. `pidof com.smc.common` is unchanged and `AT+Temperature` lines keep arriving (MonitorService alive).

  The run never presses OK. Run it now: FAIL (activity missing).

- [ ] **Step 3: Implement `InputsUi`** with Task 1/Global Constraints geometry and colours, in `Ui` style (VAVA 1080p px, scaled). The icons are drawn in code (HDMI, AV, USB; a normal and a focused variant). The dot is a 7dp circle in the colour of VAVA's `ic_point` (from Task 1's resource facts). There is no text other than tile names.

- [ ] **Step 4: Implement `InputsActivity`, read path only**

`onCreate`/`onNewIntent`: `fromIntent(getIntExtra("showSourceId", -1))`. In this task `SWITCH` only logs `inputs switch not enabled yet` and finishes. `SHOW_BAR` builds `InputBar` from `getTvInputList()` (custom labels via `TvInputInfo.loadCustomLabel`), `getInputState` per tile, and registers a `TvInputCallback` (unregistered in `onDestroy`; `onInputStateChanged` → `setState` → redraw that tile). The first focus comes from `firstFocus`. OK does nothing yet. Back finishes.

- [ ] **Step 5: Build and install** (Terminal tab, only when no other build runs)

Run: `tools/aosp/build-app.sh Prism`
Expected: the build completes and installs.

- [ ] **Step 6: Run the tests**

Run: `python3 -m unittest tools/tests/test_smc_interface.py -v` and then `tools/projector-check.sh stage3 inputs read`
Expected: both PASS. If the side-by-side screencaps differ in geometry, colour, font or text, fix `InputsUi` and repeat. Never adjust the expected value.

- [ ] **Step 7: Commit (when the user asks).**

---

### Task 5: The switch, one input at a time (stage3 inputs switch)

**Files:**
- Modify: `Prism/src/org/prism/projector/InputsActivity.java`, `Prism/AndroidManifest.xml` (hook comment), `tools/projector-check.sh` (`stage3 inputs switch`)

**Interfaces:**
- Consumes: `InputSwitchSession` (Task 3), Task 4's activity.
- Produces:
  - The switch: `SWITCH` → `startActivity(new Intent(ACTION_VIEW, buildChannelUriForPassthroughInput(session.target())).setClassName(TV_PKG, TV_MAIN).addFlags(NEW_TASK))`, then `finish()`. `CLOSE_ONLY` → `finish()`. `OPEN_FILES` → the files app from Task 1, then `finish()`. `REFUSED` → `finish()` with no start.
  - `tvOnTop`: `ActivityManager.getRunningTasks(3)`, skipping our own task. The answer is true when the next task's top activity is in `com.mediatek.wwtv.tvcenter`.
  - Log: `Prism: inputs switch n=<N> target=<tifId> decision=<D> result=ok|error`.
  - Hook extras on `.InputsHook`: `--ei pick N` (the same path as OK on tile N), and `--ez undo true` (`session.undo()` and logs `inputs undo done ok|error`; switching back is the test's job, through the real intent).

- [ ] **Step 1: Write the rule test and the stage**

The rule test is `InputsRules.test_switch_target`: the only `setClassName`/`ComponentName` in `InputsActivity` names `com.mediatek.wwtv.tvcenter` / `com.mediatek.wwtv.tvcenter.nav.TurnkeyUiMainActivity` (or, for USB, the files app of Task 1), and the URI comes from `buildChannelUriForPassthroughInput`. Run it: FAIL (no switch yet).

The stage is `stage3 inputs switch`.

It saves `general_last_channel`, the top activity and the playing input (`dumpsys tv_input` session input id, or empty when the TV app is not up). Then it switches one input at a time, waiting for each step's checks before the next:
  1. `am start -n $PKG/.InputsHook --ei pick 7` (the OK path). Check the log line `decision=SWITCH result=ok`. Check `general_last_channel` = 7. The top is `TurnkeyUiMainActivity` within 5 s. The `dumpsys tv_input` session is on HW7. Take a screencap.
  2. `am start -a com.android.tv.action.VIEW_INPUTS --ei showSourceId 6` (the real caller path). Run the same checks for 6/HW6. The bar must not show (no `inputs bar opened` line).
  3. Switch back: when the saved input is one of 7/6/5/2, run `am start -a com.android.tv.action.VIEW_INPUTS --ei showSourceId <saved>`. When the saved top was not the TV app, press `input keyevent HOME` after it. Finally `settings put global general_last_channel <saved>` (or `delete` when it was not set). Check all three saved values.
  4. Same-input check: with the TV app on HW6 (between 2 and 3), `--ei pick 6` must log `decision=CLOSE_ONLY` and start nothing.

  An EXIT trap repeats step 3 and checks it. If it fails, it prints a loud NOT RESTORED with the exact commands. MonitorService is checked as in Task 4: alive, temperatures arriving. The stage must not start without the user's projector being on an input or home, as it was found. Run it now: FAIL (switch not enabled).

- [ ] **Step 2: Implement the switch path, `tvOnTop` and the hook extras** in `InputsActivity`.

- [ ] **Step 3: Build and install** (Terminal tab, only when no other build runs)

Run: `tools/aosp/build-app.sh Prism`

- [ ] **Step 4: Run the tests**

Run: `python3 -m unittest tools/tests/test_smc_interface.py -v`, then `tools/projector-check.sh stage3 inputs switch`, then `tools/projector-check.sh stage3 inputs read` again
Expected: all PASS. The input and `general_last_channel` end as they started.

- [ ] **Step 5: Run the manual side by side** (printed by the stage)

Open each bar (ours via the source key, VAVA's via the explicit `am start`). Press OK on HDMI 2 in each and compare what follows (banner, no-signal screen), then switch back.

- [ ] **Step 6: Commit (when the user asks).**

---

### Task 6: VavaMenu without its own auto-switch; Projectivy writes the last channel

**Files:**
- Modify: `VavaMenu/src/org/chroma/vavamenu/MenuApp.java` (remove the `HDMI_PLUGGED` receiver, `PREF_AUTO`, and `prefs()` if unused), `VavaMenu/src/org/chroma/vavamenu/MenuActivity.java:142-160` (remove the `auto` Switch), `VavaMenu/res/values*/strings.xml` (remove `auto_hdmi`), `VavaMenu/Android.bp` (its comment no longer names auto-switch)
- Modify: `ProjectivyInputs/src/org/chroma/inputs/MainActivity.java`, `ProjectivyInputs/AndroidManifest.xml` (`WRITE_SECURE_SETTINGS`: a signature permission, granted by the platform certificate), `ProjectivyInputs/Android.bp` (`static_libs: ["chroma-projector-core"]`)
- Modify: `tools/tests/test_smc_interface.py` (`InputsRules`)

**Interfaces:**
- Consumes: `InputIds.number(String)` (Task 2).
- Produces: ProjectivyInputs, before it starts the TV app, runs `Settings.Global.putInt(cr, "general_last_channel", InputIds.number(target))` when that number is not `NONE`. A failed write is logged and the switch still goes. Its input mapping is unchanged.

- [ ] **Step 1: Write the rule tests**

- `test_vavamenu_no_auto_switch`: no `HDMI_PLUGGED`, `auto_hdmi` or `openInput(` call inside the `MenuApp.java` code. The input cards (`watchInputs`, `showInput`) stay; the test checks that `registerCallback` is still there.
- `test_projectivy_writes_last_channel`: `MainActivity.java` contains `general_last_channel` and `InputIds.number`, and the `putInt` comes before `startActivity` in the source order.

Run: `python3 -m unittest tools/tests/test_smc_interface.py -v -k Inputs`
Expected: FAIL.

- [ ] **Step 2: Make the VavaMenu and ProjectivyInputs changes.**

- [ ] **Step 3: Run the tests**

Run: `python3 -m unittest tools/tests/test_smc_interface.py -v`
Expected: PASS. Then `tools/aosp/build-app.sh --no-install ProjectivyInputs` (Terminal tab; compile check only).

VavaMenu is persistent and cannot be updated by adb; its device check is in Task 8.

- [ ] **Step 4: Commit (when the user asks).**

---

### Task 7: Every caller reaches our bar (stage3 inputs callers)

**Files:**
- Modify: `tools/projector-check.sh` (`stage3 inputs callers`)
- Modify: `Prism/AndroidManifest.xml` (alias `.InputsBar` enabled), `tools/tests/test_smc_interface.py` (`test_manifest_filter` expects it enabled)
- Depends on the LiveTV compat hook (setPackage dropped) for the source key and the TV menu entry; the stage's source-key rows are INFO with `CHROMA_INPUTS_LIVETV_HOOK=0` until it is installed.

**Interfaces:**
- Consumes: Tasks 4–5.

- [ ] **Step 1: Write `stage3 inputs callers`**

It saves state as in Task 5 and checks one caller at a time, switching back after each through the Task 5 restore:
  1. The source key (`KEYCODE_TV_DATA_SERVICE`, then `KEYCODE_F2`) must log `inputs bar opened`. Then Back.
  2. The VAVA launcher tile (`am start` of the launcher, then DPAD to the HDMI 2 tile and OK) must log our `decision=SWITCH n=6`. Do the launcher navigation by screencap first, never blind.
  3. The VavaMenu "HDMI 2" card, through `am start -n org.chroma.vavamenu/.ToolActivity` with its tool extra (read the exact extra from `ToolActivity.java`), must log our `n=6`.
  4. `SmcHdmiManager.jumpToInputSource` cannot be started by adb, so it is covered by the resolve-activity check (the boot jump is the power plan's, see Task 7's manual steps).
  5. Read only: the `general_auto_change_signal` value is reported, never changed.
  6. Run `grep` over logcat: no `InputsPanelActivity` start (`START u0 … InputsPanelActivity`) during the stage.

  Print the manual steps: plug an HDMI device with auto-switch on in Prism General (the user plugs; we switch the setting on through `.GeneralHook` and undo after), The boot/wake jump is not part of this stage and needs no reboot here: it is checked in the power plan's Task 5 with `.BootInputHook dry_run`.

- [ ] **Step 2: Run the stage**

Run: `tools/projector-check.sh stage3 inputs callers`
Expected: PASS. Record each manual step in the design's check list after the user has done it.

- [ ] **Step 3: Commit (when the user asks).**

---

### Task 8: Full build, all stages again, check list

**Files:**
- Modify: `docs/superpowers/specs/2026-12-15-hdmi-inputs-rewrite-design.md` (check list: date, build fingerprint, each stage PASS, the manual steps), `tools/projector-check.sh` header (usage and stage descriptions for `stage3 inputs vava|read|switch|callers`)

- [ ] **Step 1: Full test build** with Prism (bar), the changed VavaMenu and ProjectivyInputs, through `tools/aosp/build.sh` in a Terminal tab with its bar, only when no other build runs. The user installs it with the power button.

- [ ] **Step 2: Run the stages on the full build**

Run: `stage3 inputs read`, `stage3 inputs switch` and `stage3 inputs callers`, one at a time, then the existing `stage3 general` (the auto-switch row still works).
Expected: all PASS.

- [ ] **Step 3: VavaMenu device check**

Plug a device (the user does it) with `general_auto_change_signal=0`: no switch happens (VavaMenu no longer switches), the VavaMenu card shows "connected", and VAVA's notification is as before.

- [ ] **Step 4: Projectivy check**

Open HDMI 2 from Projectivy: `general_last_channel` = 6. Switch back.

- [ ] **Step 5: Write the check list into the design.**

- [ ] **Step 6: Commit (when the user asks).**
