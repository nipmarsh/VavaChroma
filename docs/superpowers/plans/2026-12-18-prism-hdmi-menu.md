# Prism HDMI Menu (LiveTV's MENU panel) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When MENU is pressed while an input plays in LiveTV, Prism's own glass side panel opens instead of VAVA's QuickSetting dialog. It has VAVA's 11 rows (9 on AV) with their real values. Group A ships it read-only, with the five existing screens and the CEC switch working. Group B then turns on Aspect ratio, HDR, HDMI 2.0 and 3D / 3D Sync, one write per task.

**Architecture:** A new LiveTV hook target (bit 16 in `tools/aosp/compat/hook-livetv.py`) replaces `new QuickSetting(this).show()` in `TurnkeyUiMainActivity.KeyHandler` with a start of Prism `.ImageActivity`, extra `org.prism.projector.image.start` = 2. VAVA's panel stays as the fallback when the start throws. The panel is a new start screen (`START_INPUT = 2`) of the existing `ImageActivity` (`:image` process, TvConfig door, `ImageSession` allow-lists, read-back, undo). The pure decisions go in a new `core/HdmiMenu.java` with host JUnit tests: the rows per source, the separators, the value tables, the MENU key, the title and whether a row can be chosen. The allow-lists and the checked writes extend `core/ImageValues.java` and `core/ImageSession.java`. A row can be chosen exactly when its key is on the write allow-list, so a group-B task enables its row by adding its key.

**Tech Stack:** Java (AOSP `android_app` Prism, platform-signed, privileged), JUnit 4.12 through `tools/aosp/test-core.sh`, Python 3 `unittest` (`tools/tests/`), smali via baksmali/smali in the AOSP docker image (`tools/aosp/test-livetv-hook.sh`, `tools/aosp/patch-vava-apks.sh`), bash device stages (`tools/projector-check.sh`, `tools/post-install-check.sh`), adb (network ADB, no root).

**Spec:** `docs/superpowers/specs/2026-12-17-prism-hdmi-menu-design.md` (approved 2026-12-17, incl. its "Decisions" section). Mockup: `build/prism-hdmi-menu/01-hdmi-menu.png` / `.html` (approved: 11 rows, VAVA order, icons, group separators).

## Global Constraints

- **Do not edit any source file until the system image build now running has finished** (it reads the tree). Check with `docker ps` and the build tab before Task 1.
- Rows in VAVA's order, nothing moved: Image Mode, Light source mode, Audio Mode, 3D, 3D Sync Invert, HDMI 2.0, CEC Function, HDR, Keystone Correction, Electronic Focus, Aspect ratio. On AV (input number 2) HDMI 2.0 and CEC Function are hidden (9 rows). On HDMI and with no signal, all 11 show.
- Separators only group the rows, as in the mockup: {Image, Light, Audio} | {3D, 3D Sync} | {HDMI 2.0, CEC, HDR} | {Keystone, Focus, Aspect}.
- Panel geometry is the Video menu's (`VideoMenu.PANEL_W = 640, EDGE = 40, RADIUS = 36, PAD = 22, ROW_H = 68`): a right glass panel over the playing picture, with no dim. Title = the input name, sub-line = the CEC device name when there is one.
- Keys: Up/Down move; OK toggles or opens; Right opens rows with a chevron only; Left does nothing. Back goes up one level, then closes. **MENU closes the whole panel when it is open.** Held keys (repeatCount > 0) never act twice.
- No descriptions, key hints or tooltips (VAVA has none here). Rows that cannot be chosen are dimmed, not hidden. That covers a write not enabled yet, a closed TvConfig door and a missing child screen.
- Hardware: never light current (`AT+SetCurrent` outside LightActivity's existing presets), powerOff, factory, HDCP or calibration calls. No `setVideoInfoValue` / `MtkTvAVMode*` door. 3D and 3D Sync go only through TvConfig `g_video__vid_3d_mode` / `g_video__vid_3d_lr_switch`. Every write is read-first, read back, logged and undoable (`ImageSession` originals; undo = the session's first read).
- Strings: reuse `image_mode`, `light_mode`, `light_mode0..2`, `audio_mode`, `audio_mode_*`, `image_opt_*`, `image_keystone`, `image_focus`. New keys are exactly the spec's "New strings" table (`hdmimenu_*`), in all 10 locales (`values`, `-fr`, `-de`, `-es`, `-it`, `-pt`, `-ja`, `-zh-rCN`, `-zh-rTW`, `-ar`). The ratios `16:9`, `4:3`, `14:9` are `translatable="false"` in `values` only.
- `ImageActivity` stays `singleTop`, `taskAffinity="org.prism.projector.image"`, `process=":image"`, not exported, and it finishes in `onStop` unless `childOpen`. The panel must fit that, so the manifest does not change.
- Staging: Group A (Tasks 1–8) is read-only apart from the CEC Settings keys and can ship alone. Group B (Tasks 9–12) adds one write per task with undo and a device check, in this order: Aspect → HDR → HDMI 2.0 → 3D + 3D Sync.
- `ProjectorSettings` ships `org.chroma.compat.HdmiBridge` (`tools/aosp/compat/src/org/chroma/compat/HdmiBridge.java`). It mirrors Global `tv_input_hdmi_edid_version` and `picture_format` into TvConfig, initialises `hdr_enabled` / `hdmi_control_keyevent` at boot, and passes `hdmi_control_keyevent` to the CEC service. Prism writes TvConfig first, then the Global key with the **same** value, so the bridge only logs "already" and never fights the undo.
- Device tests: one device user at a time (`tools/device-lock.sh`). `adb screencap` comes first for the panel. The TV layer is protected and shows black, so the camera `photo` helper of `projector-check.sh` is used only to see a picture change. Every stage ends with LiveTV on top on the input it found, also from an EXIT trap. Temperatures are watched as in `stage3 image`. Device tests are pre-approved; safety rules still apply.
- Every job over ~10 s (test-core, build-app, test-livetv-hook, patch-vava-apks, installs, stages) runs in a Terminal tab with the one-line `\r\033[K` percent bar sized by `tput cols`. One docker job at a time.
- Builds for device tests: `bash tools/aosp/build-app.sh --no-install Prism`, then `tools/aosp/adb-install-test.sh` on the built APK. LiveTV: `patch-vava-apks.sh` (after the image build), then `adb-install-test.sh "$CHROMA_VENDOR/LiveTV.apk"`.
- Commits only when the user asks: `git -c user.email=nipmarsh@users.noreply.github.com commit`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- **MENU held down, or pressed twice fast, in LiveTV.** Repeats reach LiveTV before Prism's window has the focus, so `startActivity` runs again. The singleTop `onNewIntent(start=2)` must not rebuild, toggle or close the panel that is already open. Test: Task 3 `HdmiMenuTest.menuRepeatIgnored`, Task 6 rule `test_new_intent_panel_already_open_keeps_stack`.
- **MENU pressed inside a level opened from the panel** (the 3D/Aspect sub-list, Image Settings, an image bar or slider): the whole activity closes back to the picture. It does not just go up one level. MENU in `ImageActivity` opened from Prism Settings (start 0/1) keeps today's behaviour (passed on). Test: Task 3 `HdmiMenuTest.menuClosesOnlyWhenStartedAsPanel`, `menuIgnoredWhileResetting`.
- **TvConfig still opening (up to 10 s) or closed when MENU is pressed.** The panel shows at once. The rows needing TvConfig (Image Mode value, 3D, HDR, HDMI 2.0, Aspect) show no value and are dimmed, then get their values when the door opens, with the focus kept. CEC, Light, Audio, Keystone and Focus work at once. Test: Task 3 `HdmiMenuTest.tvRowsWaitForDoor`, device check Task 8 step "cold MENU".
- **`general_last_channel` unset, 0, USB, or a number that is not an input.** Unset and 0 mean HDMI 1 (LiveTV's default). Anything not on the bar shows all 11 rows and no title line, and never crashes. Test: Task 3 `HdmiMenuTest.sourceFromLastChannel`, `titleUnknownSourceHasNone`.
- **Prism missing, disabled, or ImageActivity throwing on start.** VAVA's QuickSetting still opens (fallback). The hook never leaves MENU dead. Test: Task 7 `test_keymenu_fallback_keeps_quicksetting` (the original lines are in the catch branch), device check Task 8 step "fallback".

---

## File Structure

```
tools/aosp/device/chroma/apps/Prism/
  core/org/prism/projector/core/HdmiMenu.java          NEW  rows per source, groups, value tables, MENU decision, title, choosable
  core/org/prism/projector/core/ImageValues.java       MOD  new keys; read lists; CEC Global writes (A); one write key per B task
  core/org/prism/projector/core/ImageSession.java      MOD  cec()/setCec(); B: chooseAspect, setHdr, setEdid, choose3d, set3dSync
  tests/org/prism/projector/core/HdmiMenuTest.java     NEW
  tests/org/prism/projector/core/ImageValuesTest.java  MOD
  tests/org/prism/projector/core/ImageSessionTest.java MOD
  src/org/prism/projector/HdmiMenuUi.java              NEW  panel (title + sub-line), icon rows, switch rows, divider, radio rows, Icon
  src/org/prism/projector/ImageActivity.java           MOD  START_INPUT = 2; screens INPUT, SUB_3D, SUB_ASPECT; MENU; title
  res/values*/strings_hdmimenu.xml                     NEW  x10 locales
tools/aosp/compat/hook-livetv.py                       MOD  target 16 (KeyHandler)
tools/aosp/test-livetv-hook.sh, tools/aosp/patch-vava-apks.sh   MOD  mask 15 -> 31
tools/tests/test_livetv_hook.py                        MOD  class KeyMenuHook
tools/tests/test_hdmi_menu_rules.py                    NEW  strings vs spec table, forbidden calls, source-level rules
tools/projector-check.sh                               MOD  stage3 hdmimenu read | cec | aspect | hdr | edid | 3d
tools/post-install-check.sh, tools/tests/test_post_install_check.py, tools/tests/fake-adb.sh   MOD  N5 PASS path
docs/superpowers/specs/2026-12-17-prism-hdmi-menu-design.md     MOD  "Reference facts" (Task 1), results (Tasks 8–12)
```

---

## Group A — read-only panel (shippable alone)

### Task 1: Reference facts from LiveTV (host, read only)

**Files:**
- Modify: `docs/superpowers/specs/2026-12-17-prism-hdmi-menu-design.md` (new section "Reference facts", each fact with its smali path and line)

**Interfaces:**
- Produces: the numbers Tasks 3 and 9–12 put in `HdmiMenu`. These are `THREE_D_TV` (TvConfig `g_video__vid_3d_mode` value for VAVA's Off / Left and Right / Up and Down / Frame packing / Frame sequential), the `g_video__vid_3d_lr_switch` values for off/on, the meaning of `g_fusion_picture__hdmi_edid_version` 0/1 (which one is 2.0), and the value set of `g_fusion_picture__pictrue_format` vs `g_video__screen_mode` for 16:9 / 4:3 / Zoom 1 / Zoom 2 / 14:9 / Auto. It also confirms the MENU block in `KeyHandler(ILandroid/view/KeyEvent;Z)Z` (registers, the `return vN` after `show()`).

- [ ] **Step 1: 3D and LR values from LiveTV's MTK menu.** In `build/vsmali/LiveTV/` (git-ignored, already decompiled), find the menu items that name `g_video__vid_3d_mode` and `g_video__vid_3d_lr_switch` (`grep -rn 'vid_3d' build/vsmali/LiveTV/com/android/tv/menu build/vsmali/LiveTV/com/mediatek`). Record the option → value table and the option labels. VAVA's `array_3d_menu_value` is `{0,4,5,11,3}` (`aapt dump --values resources tools/aosp/device/chroma/prebuilt/vava9/LiveTV.apk.orig`). Write both tables side by side.
- [ ] **Step 2: EDID and aspect.** In the same tree, record who reads and writes `g_fusion_picture__hdmi_edid_version`, `g_fusion_picture__pictrue_format` and `g_video__screen_mode`, with their value sets. In `QuickSetting.smali` (`QuickSetting$3..$6`), record which switch state writes 1 for HDMI2.0 and `array_scale_value`.
- [ ] **Step 3: The MENU block.** Copy the instruction lines from `sget-boolean ...mIsLiveTVInited` to the `return` after `QuickSetting;->show()V` (around line 3655 of `TurnkeyUiMainActivity.smali`) into the facts section, with `.registers 22`. Task 7's fixture copies its shape.
- [ ] **Step 4: Rulings when facts disagree with the spec.** If LiveTV's MTK menu uses `g_video__screen_mode` and never `pictrue_format`, write that down. Task 9 still tries `pictrue_format` first (spec), with `screen_mode` as the fallback. If 3D values differ from VAVA's, `THREE_D_TV` gets the MTK values and the Global keeps VAVA's.

### Task 2: Allow-lists and CEC in core

**Files:**
- Modify: `core/org/prism/projector/core/ImageValues.java`, `core/org/prism/projector/core/ImageSession.java`
- Test: `tests/org/prism/projector/core/ImageValuesTest.java`, `tests/org/prism/projector/core/ImageSessionTest.java`

**Interfaces:**
- Produces (ImageValues): TvConfig keys `HDR = "g_video__vid_hdr"`, `EDID = "g_fusion_picture__hdmi_edid_version"`, `PICTURE_FORMAT = "g_fusion_picture__pictrue_format"`, `SCREEN_MODE = "g_video__screen_mode"`, `VID_3D = "g_video__vid_3d_mode"`, `VID_3D_LR = "g_video__vid_3d_lr_switch"`. Global keys `HDR_ENABLED = "hdr_enabled"`, `CEC_KEYEVENT = "hdmi_control_keyevent"`, `CEC_WAKEUP = "hdmi_control_auto_wakeup_enabled"`, `CEC_DEVICE_OFF = "hdmi_control_auto_device_off_enabled"`, `EDID_GLOBAL = "tv_input_hdmi_edid_version"`, `PICTURE_FORMAT_GLOBAL = "picture_format"`, `THREE_D_GLOBAL = "tv_picture_advance_video_3d_mode"`, `SOUND_STYLE = "sound_style"`. `tvReadable` adds the 6 TvConfig keys. `globalReadable` adds the 8 Global keys. `globalWriteAllowed` adds the three CEC keys ∈ {0,1}. **`tvWriteAllowed` is unchanged** (group B adds one key per task).
- Produces (ImageSession): `public boolean cec()` (= `global(CEC_KEYEVENT, 0) == 1`, LiveTV's default 0); `public boolean setCec(boolean on)` writes `CEC_KEYEVENT`, `CEC_WAKEUP`, `CEC_DEVICE_OFF` = 0/1 in that order through `putGlobal(.., "hdmi menu cec")`, stops at the first failure, returns true only if all three read back.

- [ ] **Step 1: Write the failing tests**

```java
// ImageValuesTest
@Test public void hdmiMenuKeysReadable() {
    for (String k : new String[] {"g_video__vid_hdr", "g_fusion_picture__hdmi_edid_version", "g_fusion_picture__pictrue_format",
            "g_video__screen_mode", "g_video__vid_3d_mode", "g_video__vid_3d_lr_switch"}) assertTrue(k, ImageValues.tvReadable(k));
    for (String k : new String[] {"hdr_enabled", "hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled",
            "hdmi_control_auto_device_off_enabled", "tv_input_hdmi_edid_version", "picture_format",
            "tv_picture_advance_video_3d_mode", "sound_style"}) assertTrue(k, ImageValues.globalReadable(k));
}
@Test public void cecWritesZeroOrOneOnly() {
    for (String k : new String[] {"hdmi_control_keyevent", "hdmi_control_auto_wakeup_enabled", "hdmi_control_auto_device_off_enabled"}) {
        assertTrue(ImageValues.globalWriteAllowed(k, 0)); assertTrue(ImageValues.globalWriteAllowed(k, 1));
        assertFalse(ImageValues.globalWriteAllowed(k, 2)); assertFalse(ImageValues.globalWriteAllowed(k, -1));
    }
}
@Test public void groupBWritesStillRefusedInGroupA() {   // flipped key by key in Tasks 9-12
    assertFalse(ImageValues.tvWriteAllowed("g_video__vid_hdr", 1, null));
    assertFalse(ImageValues.tvWriteAllowed("g_fusion_picture__hdmi_edid_version", 1, null));
    assertFalse(ImageValues.tvWriteAllowed("g_fusion_picture__pictrue_format", 10, null));
    assertFalse(ImageValues.tvWriteAllowed("g_video__vid_3d_mode", 0, null));
    assertFalse(ImageValues.tvWriteAllowed("g_video__vid_3d_lr_switch", 0, null));
    assertFalse(ImageValues.globalWriteAllowed("hdr_enabled", 1));
    assertFalse(ImageValues.globalWriteAllowed("picture_format", 10));
}
// ImageSessionTest (its fake Backend)
@Test public void cecDefaultsOffWhenUnset()       { assertFalse(session.cec()); }
@Test public void setCecWritesThreeKeysAndUndoes() {
    assertTrue(session.setCec(true));
    assertEquals(Integer.valueOf(1), fake.global.get("hdmi_control_keyevent"));
    assertEquals(Integer.valueOf(1), fake.global.get("hdmi_control_auto_wakeup_enabled"));
    assertEquals(Integer.valueOf(1), fake.global.get("hdmi_control_auto_device_off_enabled"));
    assertTrue(session.undo());
    assertNull(fake.global.get("hdmi_control_keyevent"));      // was unset: removed again
}
@Test public void setCecStopsAtFirstFailure() { fake.failPut("hdmi_control_keyevent"); assertFalse(session.setCec(true));
    assertNull(fake.global.get("hdmi_control_auto_wakeup_enabled")); }
```

- [ ] **Step 2: Run** `bash tools/aosp/test-core.sh` (Terminal tab). Expected: COMPILE FAILED / TESTS FAILED on the new names.
- [ ] **Step 3: Implement** the constants and list additions in `ImageValues`, and `cec()` / `setCec(boolean)` in `ImageSession`. If the fake backend lacks `failPut`, add it to the test fake only.
- [ ] **Step 4: Run** `bash tools/aosp/test-core.sh`. Expected: `OK (N tests)`, `CORE TESTS DONE`. Also `python3 -m unittest tools/tests/test_smc_interface.py`, where `ImageRules` must still pass.
- [ ] **Step 5: Commit** (only if the user asks): `Prism HDMI menu: TvConfig/Global read lists and the CEC switch in core`.

### Task 3: `HdmiMenu` decisions in core

**Files:**
- Create: `core/org/prism/projector/core/HdmiMenu.java`
- Test: `tests/org/prism/projector/core/HdmiMenuTest.java`

**Interfaces:**
- Consumes: `InputIds` (`HDMI1 = 7`, `AV = 2`, `vavaName`, `valid`), `ImageValues` (Task 2 keys, `tvWriteAllowed`, `globalWriteAllowed`).
- Produces:
  - `public enum Row { IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, THREE_D, THREE_D_SYNC, HDMI20, CEC, HDR, KEYSTONE, FOCUS, ASPECT }` (VAVA order).
  - `public static int source(Integer lastChannel)`: null or 0 → `InputIds.HDMI1`, otherwise the value.
  - `public static List<Row> rows(int source)`: AV → 9 rows without `HDMI20` and `CEC`, otherwise all 11.
  - `public static boolean dividerBefore(List<Row> rows, int i)`: true when `rows.get(i)` starts a new group and `i > 0`. The groups are {IMAGE_MODE, LIGHT_MODE, AUDIO_MODE}, {THREE_D, THREE_D_SYNC}, {HDMI20, CEC, HDR}, {KEYSTONE, FOCUS, ASPECT}.
  - `public static boolean needsTvConfig(Row r)`: IMAGE_MODE, THREE_D, THREE_D_SYNC, HDMI20, HDR, ASPECT.
  - `public static boolean writable(Row r)`, driven by the allow-list: CEC → `globalWriteAllowed(CEC_KEYEVENT, 1)`; THREE_D → `tvWriteAllowed(VID_3D, THREE_D_TV[1], null)`; THREE_D_SYNC → `tvWriteAllowed(VID_3D_LR, 1, null)`; HDMI20 → `tvWriteAllowed(EDID, 1, null)`; HDR → `tvWriteAllowed(HDR, 1, null)`; ASPECT → `tvWriteAllowed(ASPECT_KEY, ASPECT_TV[0], null)`; the "opens" rows → true.
  - `public static boolean choosable(Row r, boolean tvOpen, boolean threeDOn)` = `writable(r) && (!needsTvConfig(r) || tvOpen) && (r != THREE_D_SYNC || threeDOn)`. For an "opens" row the activity also requires the target to resolve; the image row needs `tvOpen` as today.
  - `public static final int[] THREE_D_VAVA = {0, 4, 5, 11, 3}` (Off, Left and Right, Up and Down, Frame packing, Frame sequential); `public static final int[] THREE_D_TV` = Task 1's values (same order); `public static int threeDIndex(Integer tv)` → index in `THREE_D_TV` or -1.
  - `public static final String ASPECT_KEY = ImageValues.PICTURE_FORMAT`; `public static final int[] ASPECT_TV = {10, 8, 3, 1, 9, 7}` (16:9, 4:3, Zoom 1, Zoom 2, 14:9, Auto); `public static int aspectIndex(Integer tv)` → index or -1.
  - `public static boolean switchOn(Integer tv)` → `tv != null && tv != 0`.
  - `public enum MenuKey { CLOSE, IGNORE, PASS }`; `public static MenuKey onMenu(boolean startedAsPanel, int repeatCount, boolean busy)`: PASS if not started as panel; IGNORE if `repeatCount > 0` or `busy` (a reset running); otherwise CLOSE.
  - `public static boolean newIntentRebuilds(boolean panelIsBottom, int start)`: start 2 while the panel is already the bottom of the stack → false (keep everything); start 2 otherwise → true (clear the stack, push the panel).
  - `public static String[] title(int source, String customLabel, String cecName)` → `{title, sub}`. title = customLabel if it is non-empty and not `"null"`, else `InputIds.vavaName(source)`; sub = cecName if non-empty, else null; `{null, null}` when `!InputIds.valid(source)`.

- [ ] **Step 1: Write the failing tests** (`HdmiMenuTest`)

```java
@Test public void hdmiHasElevenRowsInVavaOrder() { assertEquals(Arrays.asList(Row.values()), HdmiMenu.rows(7)); }
@Test public void avHidesHdmi20AndCec() {
    assertEquals(Arrays.asList(IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, THREE_D, THREE_D_SYNC, HDR, KEYSTONE, FOCUS, ASPECT), HdmiMenu.rows(2)); }
@Test public void sourceFromLastChannel() { assertEquals(7, HdmiMenu.source(null)); assertEquals(7, HdmiMenu.source(0));
    assertEquals(2, HdmiMenu.source(2)); assertEquals(99, HdmiMenu.source(99)); assertEquals(11, HdmiMenu.rows(99).size()); }
@Test public void dividersBetweenGroups() {   // HDMI: before 3D, HDMI20, KEYSTONE; AV: before 3D, HDR, KEYSTONE
    List<Row> h = HdmiMenu.rows(7), a = HdmiMenu.rows(2);
    assertEquals(Arrays.asList(3, 5, 8), dividerIndexes(h)); assertEquals(Arrays.asList(3, 5, 6), dividerIndexes(a)); }
@Test public void groupAOnlyCecAndOpenersWritable() {
    for (Row r : Row.values()) assertEquals(r.name(), EnumSet.of(IMAGE_MODE, LIGHT_MODE, AUDIO_MODE, CEC, KEYSTONE, FOCUS).contains(r), HdmiMenu.writable(r)); }
@Test public void tvRowsWaitForDoor() { assertFalse(HdmiMenu.choosable(IMAGE_MODE, false, false)); assertTrue(HdmiMenu.choosable(IMAGE_MODE, true, false));
    assertTrue(HdmiMenu.choosable(CEC, false, false)); assertTrue(HdmiMenu.choosable(KEYSTONE, false, false)); }
@Test public void valueTables() { assertArrayEquals(new int[] {0, 4, 5, 11, 3}, HdmiMenu.THREE_D_VAVA);
    assertArrayEquals(new int[] {10, 8, 3, 1, 9, 7}, HdmiMenu.ASPECT_TV); assertEquals(5, HdmiMenu.aspectIndex(7));
    assertEquals(-1, HdmiMenu.aspectIndex(null)); assertEquals(-1, HdmiMenu.aspectIndex(2)); assertEquals(-1, HdmiMenu.threeDIndex(null));
    assertFalse(HdmiMenu.switchOn(null)); assertFalse(HdmiMenu.switchOn(0)); assertTrue(HdmiMenu.switchOn(1)); }
@Test public void menuClosesOnlyWhenStartedAsPanel() { assertEquals(CLOSE, HdmiMenu.onMenu(true, 0, false));
    assertEquals(PASS, HdmiMenu.onMenu(false, 0, false)); }
@Test public void menuRepeatIgnored()   { assertEquals(IGNORE, HdmiMenu.onMenu(true, 1, false)); }
@Test public void menuIgnoredWhileResetting() { assertEquals(IGNORE, HdmiMenu.onMenu(true, 0, true)); }
@Test public void newIntentKeepsOpenPanel() { assertFalse(HdmiMenu.newIntentRebuilds(true, 2)); assertTrue(HdmiMenu.newIntentRebuilds(false, 2)); }
@Test public void titleCustomLabelThenVavaName() { assertArrayEquals(new String[] {"HDMI1", "Apple TV"}, HdmiMenu.title(7, null, "Apple TV"));
    assertArrayEquals(new String[] {"Salon", null}, HdmiMenu.title(7, "Salon", "")); assertArrayEquals(new String[] {"HDMI1", null}, HdmiMenu.title(7, "null", null));
    assertArrayEquals(new String[] {"AV", null}, HdmiMenu.title(2, null, null)); }
@Test public void titleUnknownSourceHasNone() { assertArrayEquals(new String[] {null, null}, HdmiMenu.title(99, "x", "y")); }
```

- [ ] **Step 2: Run** `bash tools/aosp/test-core.sh`. Expected: COMPILE FAILED (no `HdmiMenu`).
- [ ] **Step 3: Implement** `HdmiMenu` with the signatures above. `THREE_D_TV` takes Task 1's values; until a group-B task enables 3D, only `threeDIndex` reads it.
- [ ] **Step 4: Run** `bash tools/aosp/test-core.sh`. Expected: `CORE TESTS DONE`.
- [ ] **Step 5: Commit** (if asked): `Prism HDMI menu: rows, groups, value tables and MENU rule in core`.

### Task 4: Strings in 10 locales and the rules test

**Files:**
- Create: `res/values/strings_hdmimenu.xml` and the same file in `values-fr, -de, -es, -it, -pt, -ja, -zh-rCN, -zh-rTW, -ar`
- Create: `tools/tests/test_hdmi_menu_rules.py`

**Interfaces:**
- Produces: `R.string.hdmimenu_3d, hdmimenu_3d_sync, hdmimenu_hdmi20, hdmimenu_cec, hdmimenu_hdr, hdmimenu_aspect, hdmimenu_off, hdmimenu_3d_lr, hdmimenu_3d_ud, hdmimenu_3d_fp, hdmimenu_3d_fs, hdmimenu_auto, hdmimenu_zoom1, hdmimenu_zoom2, hdmimenu_3d_wait`, plus `hdmimenu_r16_9 = "16:9"`, `hdmimenu_r4_3 = "4:3"`, `hdmimenu_r14_9 = "14:9"` (`translatable="false"`, `values` only).
- Produces (test file): `class HdmiMenuStrings`, `class HdmiMenuRules`. Later tasks add methods to `HdmiMenuRules`.

- [ ] **Step 1: Write the failing test.** `HdmiMenuStrings.test_strings_match_spec_table` parses the spec's markdown table under "## Texts" (rows starting with `| hdmimenu_`; columns en, fr, de, es, it, pt, ja, zh-rCN, zh-rTW, ar). It asserts that each locale's `strings_hdmimenu.xml` has exactly those values, with XML escapes such as `\'` in fr undone before comparing. `test_ratios_not_translated`: the three ratio keys only in `values`, `translatable="false"`. `test_reused_keys_exist`: `image_mode, light_mode, light_mode0, light_mode1, light_mode2, audio_mode, audio_mode_standard, audio_mode_movie, audio_mode_news, audio_mode_sports, audio_mode_music, image_keystone, image_focus` are in `values` and in all 9 other locales. `test_no_extra_hdmimenu_texts`: no `hdmimenu_*` key beyond the 15 + 3 (this keeps invented hints out).
- [ ] **Step 2: Run** `python3 -m unittest tools/tests/test_hdmi_menu_rules.py -v`. Expected: FAIL (files missing).
- [ ] **Step 3: Write the 10 XML files** from the spec table. Arabic and Chinese texts are copied exactly.
- [ ] **Step 4: Run it again.** Expected: OK.
- [ ] **Step 5: Commit** (if asked).

### Task 5: `HdmiMenuUi` (panel, rows, icons)

**Files:**
- Create: `src/org/prism/projector/HdmiMenuUi.java`
- Test: `tools/tests/test_hdmi_menu_rules.py` (`HdmiMenuRules.test_ui_geometry_is_video_menus`, `test_no_forbidden_calls`)

**Interfaces:**
- Consumes: `Ui.root`, `Ui.glass`, `Ui.PanelScroll`, `Ui.title`, `Ui.focusScale`, `Ui.Chevron`, `Ui.valueInk`, `MediaUi.focusBg`, `MediaUi.label`, `VideoMenu.PANEL_W/EDGE/RADIUS/PAD/ROW_H/ROW_RADIUS`, `VideoMenu.Icon` (kinds `I_IMAGE`, `I_AUDIO`, `I_RATIO` reused), `ImageUi.SwitchView`.
- Produces:
  - `static final class Panel { FrameLayout root; LinearLayout box; LinearLayout list; Ui.PanelScroll scroll; }`
  - `static Panel panel(Activity a, CharSequence title, CharSequence sub)`: Video-menu geometry, gravity END|TOP, glass. Title 40 px semibold; the sub-line is 22 px, weight 500, `#A1A1AA` as in the mockup. No title block when `title == null`; no sub-line when `sub == null`.
  - `static LinearLayout row(Panel p, int icon, CharSequence label, CharSequence value, boolean chevron, boolean enabled)`: icon 32 px, label, value, chevron. Disabled rows are dimmed and not focusable. Tag `Boolean.TRUE` when it has a chevron (so `ImageActivity`'s Right key opens it).
  - `static ImageUi.SwitchView switchRow(Panel p, int icon, CharSequence label, boolean on, boolean enabled)`: no chevron, tag `false`.
  - `static void divider(Panel p)`.
  - `static LinearLayout radioRow(Panel p, CharSequence label, boolean checked)` (the radio as `VideoMenu`'s, white ring and dot) and `static void check(Panel p, int index)` (moves the dot).
  - `static final class Icon extends View` with kinds `I_LIGHT, I_3D, I_SYNC, I_HDMI, I_CEC, I_HDR, I_KEYSTONE, I_FOCUS`, drawn on the 24×24 grid and stroke 1.8 of the mockup's SVGs (`build/prism-hdmi-menu/01-hdmi-menu.html`).

- [ ] **Step 1: Write the failing rules tests.** `test_ui_geometry_is_video_menus`: `HdmiMenuUi.java` uses `VideoMenu.PANEL_W` and `VideoMenu.EDGE`, and no own 680/48. `test_no_forbidden_calls`: `HdmiMenu.java` and `HdmiMenuUi.java` (comments stripped, strings kept) contain none of `setVideoInfoValue`, `MtkTvAVMode`, `TVNative`, `setConfigValue`, `SetCurrent`, `powerOff`, `PowerOff`, `Hdcp`, `HDCP`, `calibr`, `factory`, `IHwBinder`, `HwParcel`. In all Prism `src/`: no `setVideoInfoValue`, no `MtkTvAVMode`.
- [ ] **Step 2: Run** `python3 -m unittest tools/tests/test_hdmi_menu_rules.py -v`. Expected: FAIL (file missing).
- [ ] **Step 3: Implement `HdmiMenuUi`.** It draws the views only and holds no state about values.
- [ ] **Step 4: Run the rules test (OK), then** `bash tools/aosp/build-app.sh --no-install Prism` (Terminal tab). Expected: `APP DONE`.
- [ ] **Step 5: Commit** (if asked).

### Task 6: `ImageActivity` start screen 2: the panel (read-only + CEC)

**Files:**
- Modify: `src/org/prism/projector/ImageActivity.java`
- Test: `tools/tests/test_hdmi_menu_rules.py` (`HdmiMenuRules` source-level tests below), build

**Interfaces:**
- Consumes: `HdmiMenu.*` (Task 3), `HdmiMenuUi.*` (Task 5), `ImageSession.cec()/setCec()` (Task 2), `LightPlan.shownModel`, `AudioModeSession.labelTile`, `ImageValues.LIGHT_MODEL / SOUND_STYLE`, `TvInputManager.getTvInputList()` (`loadCustomLabel`, `getParentId`, `loadLabel`, as `HomeActivity.fillInputs`).
- Produces: `static final int START_INPUT = 2;` screens `INPUT, SUB_3D, SUB_ASPECT` (new ints after `SLIDER_GAIN`); `private boolean panelStart` (true when the stack's bottom is `INPUT`); log line `hdmi menu shown source=N rows=R1,R2,... tv=ok|closed values=3d:..,hdr:..,edid:..,aspect:..,cec:..`, which Task 8 parses.

- [ ] **Step 1: Write the failing source-level tests** in `HdmiMenuRules`:
  - `test_start_input_constant`: `static final int START_INPUT = 2;` in `ImageActivity.java`; `startScreen` maps 2 → `INPUT`.
  - `test_menu_key_goes_through_core`: `onKeyDown` handles `KeyEvent.KEYCODE_MENU` before everything else and calls `HdmiMenu.onMenu(`. `CLOSE` → `finish()`.
  - `test_new_intent_panel_already_open_keeps_stack`: `onNewIntent` calls `HdmiMenu.newIntentRebuilds(`.
  - `test_cec_row_uses_session`: the INPUT screen's CEC switch calls `session.setCec(` and nothing else writes `hdmi_control_*`.
  - `test_children_set_child_open`: Light (`LightActivity.START` = `START_MODE_BAR`), Audio (`AudioOptionsActivity`, no extra), Keystone and Focus go through `child(...)`-style starts that set `childOpen = true`.
  - `test_manifest_unchanged`: the ImageActivity manifest entry still has `singleTop`, `org.prism.projector.image`, `:image`, `exported="false"`.
- [ ] **Step 2: Run** the rules test. Expected: FAIL.
- [ ] **Step 3: Implement.** One line per piece:
  - `startScreen`: 2 → `INPUT`.
  - The TvConfig-open callback re-shows when the top is `INPUT`, `SUB_3D` or `SUB_ASPECT`, keeping the focused row.
  - `showInput()` reads `general_last_channel` through `Settings.Global` (`HdmiMenu.source`), builds `HdmiMenu.title` from `TvInputManager`, and for each `HdmiMenu.rows(source)` adds `HdmiMenuUi` rows with `HdmiMenuUi.divider` where `dividerBefore`. Values:
    - Image: `modeName()`.
    - Light: `light_modeN` from `LightPlan.shownModel(session.global(LIGHT_MODEL, 1))`.
    - Audio: the label at `AudioModeSession.labelTile(session.global(SOUND_STYLE, 1))`.
    - 3D: label at `threeDIndex(session.tv(VID_3D))`, empty when -1.
    - 3D Sync / HDMI 2.0 / HDR switches: `switchOn(session.tv(..))`.
    - CEC: `session.cec()`.
    - Aspect: label at `aspectIndex(session.tv(ASPECT_KEY))`.
  - Enabled = `HdmiMenu.choosable(row, tvOpen, threeDIndex > 0)`, with the child resolvable for the "opens" rows.
  - OK actions: Image Mode → `push(SETTINGS)`. Light, Audio, Keystone and Focus start their activities with `childOpen = true`. 3D → `push(SUB_3D)`, Aspect → `push(SUB_ASPECT)` (both dimmed in group A). CEC → `sw.slide(!on, () -> session.setCec(sw.isOpen()))`. Switches without a write (group A) are dimmed.
  - `showSub(which)` draws the radio list titled with the row's label. In group A it is unreachable; the write calls come in Tasks 9 and 12.
  - `onKeyDown`: `KEYCODE_MENU` first → `HdmiMenu.onMenu(panelStart, repeat, resetting)`. `INPUT`, `SUB_3D` and `SUB_ASPECT` join the list screens for Left/Right.
  - `onNewIntent`: start 2 → `HdmiMenu.newIntentRebuilds(...)` ? clear the stack and `push(INPUT)` : nothing.
  - `Back` on `INPUT` pops → `finish()` (existing `pop`).
  - Log `hdmi menu shown ...` each time `showInput` runs.
- [ ] **Step 4: Run** the rules test (OK), `bash tools/aosp/test-core.sh` (OK) and `bash tools/aosp/build-app.sh --no-install Prism` (`APP DONE`).
- [ ] **Step 5: Quick device look before the hook.** Install with `adb-install-test.sh`. With HDMI 1 playing in LiveTV, run `adb shell am start -n org.prism.projector/.ImageHook --ei org.prism.projector.image.start 2 --ez status true` (the alias needs WRITE_SECURE_SETTINGS, which shell has). Then `adb exec-out screencap -p > $SCRATCH/hdmimenu-a.png`. Expected: 11 rows matching the mockup, real values, rows 3D/3D Sync/HDMI 2.0/HDR/Aspect dimmed, and the log has `hdmi menu shown source=7`. Press Back: LiveTV is on top again.
- [ ] **Step 6: Commit** (if asked).

### Task 7: LiveTV hook target 16 (MENU opens Prism)

**Files:**
- Modify: `tools/aosp/compat/hook-livetv.py` (docstring + `KEYMENU_*` + `hook_keymenu`; `main` ORs 16)
- Modify: `tools/aosp/test-livetv-hook.sh` (expect 31; grep the KeyHandler block), `tools/aosp/patch-vava-apks.sh` (`ltvhook = 31`, message "MENU opens Prism's HDMI menu")
- Test: `tools/tests/test_livetv_hook.py` (new `class KeyMenuHook`, fixture `TK = 'com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali'` shaped like Task 1 step 3)

**Interfaces:**
- Produces: `KEYMENU_FILE`, `KEYMENU_SIG = 'KeyHandler(ILandroid/view/KeyEvent;Z)Z'`, `KEYMENU_BIT = 16`, `KEYMENU_MARK = '    # chroma: MENU opens Prism\'s HDMI menu, VAVA\'s panel if that fails (hook-livetv.py)'`, `hook_keymenu(path) -> bool`.
- What the hook does, in that method only:
  - It finds exactly one `new-instance vQ, Lcom/smc/gf/quicksettinglib/QuickSetting;`, followed by its `invoke-direct {vQ, vC}, ...QuickSetting;-><init>(Landroid/content/Context;)V` and `invoke-virtual {vQ}, ...QuickSetting;->show()V`.
  - Within the 12 lines before it there must be `sget-boolean ..., ...;->mIsLiveTVInited:Z` and `const/16 vK, 0x52`.
  - The first instruction after `show()` (skipping `.line`, `.end local`, labels) must be `return vR`.
  - Scratch registers: `vQ` plus the two lowest `v0..v15` that are not `vC`, `vR` or `vQ`. They are dead because only `return vR` follows.
  - It inserts before the `new-instance`:

```
    :chroma_menu_try_start
    new-instance vQ, Landroid/content/Intent;
    invoke-direct {vQ}, Landroid/content/Intent;-><init>()V
    const-string vA, "org.prism.projector"
    const-string vB, "org.prism.projector.ImageActivity"
    invoke-virtual {vQ, vA, vB}, Landroid/content/Intent;->setClassName(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;
    const-string vA, "org.prism.projector.image.start"
    const/4 vB, 0x2
    invoke-virtual {vQ, vA, vB}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;
    const/high16 vA, 0x10000000
    invoke-virtual {vQ, vA}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
    invoke-virtual {vC, vQ}, Landroid/app/Activity;->startActivity(Landroid/content/Intent;)V
    :chroma_menu_try_end
    .catch Ljava/lang/Exception; {:chroma_menu_try_start .. :chroma_menu_try_end} :chroma_menu_fallback
    goto :chroma_menu_done
    :chroma_menu_fallback
```

  - The original QuickSetting lines stay as they are. `:chroma_menu_done` goes right after the `show()` line. The mark goes after `.registers`. Every check runs before anything is written.

- [ ] **Step 1: Write the failing tests** (`KeyMenuHook`):
  - `test_alone_in_its_dex` (stdout `16`).
  - `test_starts_prism_panel` (the hooked body has the class name, `image.start`, `0x2`, `0x10000000`).
  - `test_keymenu_fallback_keeps_quicksetting` (the original 3 QuickSetting lines come after `:chroma_menu_fallback`, unchanged).
  - `test_return_register_untouched` (`vR`, `vC` never written by the inserted lines).
  - `test_twice_is_noop`.
  - `test_menu_keycode_check_missing_fails` (no `0x52` → exit 1, file unchanged).
  - `test_two_quicksettings_fail`.
  - `test_code_after_show_fails` (not `return` → exit 1).
  - `test_other_methods_untouched` (the 2-arg `KeyHandler(ILandroid/view/KeyEvent;)Z` is the same byte for byte).
  - `test_all_five_targets` (all fixtures in one dex → `31`).
  - `test_prism_side_matches`: `ImageActivity.java` has `START_INPUT = 2` and `START = "org.prism.projector.image.start"`.
- [ ] **Step 2: Run** `python3 -m unittest tools/tests/test_livetv_hook.py -v`. Expected: the new tests FAIL, the old ones still pass.
- [ ] **Step 3: Implement `hook_keymenu`** in the style of `hook_menu` (check all, then write; insert bottom-up). Update the docstring (target 16, usage line "31 = all"), `test-livetv-hook.sh` (`[ $h = 31 ]`, plus a grep of `chroma_menu\|QuickSetting` in the KeyHandler span) and `patch-vava-apks.sh` (`"$ltvhook" = 31`, message).
- [ ] **Step 4: Run** the unit tests (OK). Then, **after the image build has finished**, `sh tools/aosp/test-livetv-hook.sh` (Terminal tab). Expected: `HOOK OK`, the KeyHandler span shows `chroma_menu_try_start` and the 3 QuickSetting lines after `chroma_menu_fallback`, and smali assembles.
- [ ] **Step 5: Commit** (if asked).

### Task 8: Device check, group A (`stage3 hdmimenu read`, CEC, N5 PASS)

**Files:**
- Modify: `tools/projector-check.sh` (`stage3_hdmimenu`, `stage3_hdmimenu_read`, `stage3_hdmimenu_cec`, dispatch `hdmimenu) stage3_hdmimenu "$3"; exit $? ;;`, usage lines and header comment)
- Modify: `tools/post-install-check.sh` (`n5`: drop the "known gap" text; PASS also needs `ImageActivity` on top, the log line `hdmi menu shown`, and LiveTV `paused` not `stopped` in `dumpsys activity`), `tools/tests/fake-adb.sh` (a top-is-Prism mode), `tools/tests/test_post_install_check.py` (`test_hdmi_menu_prism_passes`)
- Modify: the spec (results under "Tests")

**Interfaces:**
- Consumes: the `hdmi menu shown ...` log line (Task 6), the hooked LiveTV (Task 7), the stage helpers in `projector-check.sh` (`line`, `sh_`, `mark_log`, `wait_log`, `photo`, temperature table from `COMMON_PY`, `abort_stage3`, `RESTORE_FN`).

- [ ] **Step 1: Write the failing host test** `test_hdmi_menu_prism_passes` (`FAKE_TOP=prism-image` → N5 PASS). The existing `test_hdmi_menu_without_prism_fails` stays.
- [ ] **Step 2: Run** `python3 -m unittest tools/tests/test_post_install_check.py -v`. Expected: the new test FAILS.
- [ ] **Step 3: Implement** the `n5` change and the fake. Then write `stage3_hdmimenu_read`. Keys only: MENU, Down, OK, Back. Never Home. EXIT trap: Back until LiveTV is top, `general_last_channel` as found. Steps:
  1. Save the top and `general_last_channel`; take a screencap `before`.
  2. MENU → wait `hdmi menu shown`; screencap `panel`; `dumpsys activity activities` → `ImageActivity` top, LiveTV paused (not stopped).
  3. Check the `rows=` field: 11 rows when the source is 5/6/7, 9 when it is 2.
  4. Check the `values=` field against `settings get global hdmi_control_keyevent` (null → 0).
  5. MENU again → LiveTV top within 3 s (MENU closes).
  6. MENU, then OK on row 0 → Image Settings shows; Back → panel (`hdmi menu shown` again); Back → LiveTV top.
  7. The same for Light (row 1), Audio (row 2), Keystone and Focus (rows 8/9 on HDMI, 6/7 on AV), via Down×N.
  8. "Cold MENU": `am force-stop org.prism.projector`, MENU at once, screencap within 1 s (dimmed TvConfig rows allowed), then wait for `tv=ok`.
  9. Temperature table as in stage3 image.

   `stage3_hdmimenu_cec`: saves the three CEC Globals. MENU, Down×6 (HDMI only; SKIP on AV), OK → the three keys flipped, LiveTV log `hdmi_control_keyevent` passthrough seen (`logcat -d | grep -i keyevent` from LiveTV), OK again → back to the start values. The EXIT trap does `settings put` / `delete global` for each saved key and prints a loud NOT RESTORED on a mismatch.

   "Fallback" (in `read`, last): `pm disable-user --user 0 org.prism.projector/.ImageActivity` is **not** allowed (it changes package state). Use a host-only check instead: Task 7's `test_keymenu_fallback_keeps_quicksetting`. Mark the row MANUAL with the instruction for the user.
- [ ] **Step 4: Run.** After the image build: `patch-vava-apks.sh` (Terminal tab, `PATCH DONE`), `adb-install-test.sh "$CHROMA_VENDOR/LiveTV.apk"` and the Prism APK. Then `tools/projector-check.sh stage3 hdmimenu read` on HDMI 1, again with AV selected through Prism's input bar, then `stage3 hdmimenu cec`. Expected: the PASS tables. Then `tools/post-install-check.sh --only n5` gives N5 PASS.
- [ ] **Step 5: Write the results into the spec** ("Tests" → "Stage A results", with the dated output folders). Commit (if asked).

---

## Group B — one write per task, each with undo and a device check

Each B task follows the same shape: add one key to the allow-list (and its Global), add one `ImageSession` method, see the `HdmiMenu.writable` row turn on (`HdmiMenuTest.groupAOnlyCecAndOpenersWritable` and `ImageValuesTest.groupBWritesStillRefusedInGroupA` each drop that key, so the guard still covers the keys not enabled yet), wire the OK in `ImageActivity`, then run one device stage that writes through the panel **and** through `.ImageHook`, reads back, undoes and checks. Rule for every paired write: TvConfig first; the Global only after the TvConfig read-back is OK; a failed TvConfig write writes nothing else.

### Task 9: Aspect ratio

**Files:** `ImageValues.java` (`tvWriteAllowed`: `PICTURE_FORMAT` ∈ {10,8,3,1,9,7}; `globalWriteAllowed`: `PICTURE_FORMAT_GLOBAL` same set), `ImageSession.java` (`public boolean chooseAspect(int value)`), `ImageActivity.java` (SUB_ASPECT radio OK → `chooseAspect(ASPECT_TV[i])`, `HdmiMenuUi.check`), tests `ImageValuesTest`, `ImageSessionTest`, `HdmiMenuTest`, `projector-check.sh` `stage3_hdmimenu_aspect`.

- [ ] **Step 1: Failing tests.** `aspectAllowList` (each of the 6 allowed; 0, 2, 11 refused). `chooseAspectWritesTvThenGlobal` (the fake records order `tv:g_fusion_picture__pictrue_format`, `global:picture_format`; undo restores both). `chooseAspectTvFailWritesNoGlobal`. `HdmiMenuTest.aspectWritable`.
- [ ] **Step 2: Run** test-core. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** test-core (OK) and build-app (APP DONE). Install, then `stage3 hdmimenu aspect`:
  - force-stop, then `.ImageHook --ei org.prism.projector.image.start 2 --ez status true` → read the start value;
  - `--es tv g_fusion_picture__pictrue_format --ei value V1` (V1 = 4:3 if the start is not 4:3, else 16:9) → `result=ok`, camera `photo aspect-V1` (the picture is narrower or wider);
  - `--ez undo true` → `image undo done ok`, `settings get global picture_format` back to the start;
  - then through the panel: MENU, Down to Aspect, OK, Down, OK → log `write tv ...pictrue_format=... result=ok`, Back, Back; then `--ez undo true`.
  - If the photo shows no change with `result=ok`, switch `ASPECT_KEY` to `SCREEN_MODE` with Task 1's values (same tests, new constants) and run again. Record which key worked in the spec.
- [ ] **Step 5: Spec results; commit** (if asked).

### Task 10: HDR (live temperature check)

**Files:** `ImageValues.java` (`HDR` ∈ {0,1}; Global `HDR_ENABLED` ∈ {0,1}), `ImageSession.java` (`public boolean setHdr(boolean on)`), `ImageActivity.java` (HDR switch), tests, `stage3_hdmimenu_hdr`.

- [ ] **Step 1: Failing tests.** `hdrAllowList`, `setHdrWritesTvThenGlobalAndUndoes`, `setHdrTvFailWritesNoGlobal`, `HdmiMenuTest.hdrWritable`.
- [ ] **Step 2: Run** test-core → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** test-core and build-app, install, then `stage3 hdmimenu hdr`:
  - Before the write, there must be ≥3 `AT+Temperature` readings in the last 15 s and none at or over the limits (NtcCw1 68, others 64).
  - Toggle through `.ImageHook --es tv g_video__vid_hdr --ei value !start`, then take a camera photo.
  - **Watch the live AT+Temperature log for 120 s after the toggle.** Readings must be ≥1 every 12 s; any value at or over the limit → immediate undo and stop (exit 3). If the fans race (user report or `watch-fans.py`), undo and stop.
  - Then undo → `image undo done ok`, and both keys are back.
  - Then the panel path (OK on HDR twice; the second OK restores), with the same 60 s temperature watch.
- [ ] **Step 5: Spec results (temperatures before/after); commit** (if asked).

### Task 11: HDMI 2.0 (EDID)

**Files:** `ImageValues.java` (`EDID` ∈ {0,1}; Global `EDID_GLOBAL` ∈ {0,1}), `ImageSession.java` (`public boolean setEdid(boolean on)`; the value for "on" is Task 1's 2.0 value), `ImageActivity.java` (HDMI 2.0 switch), tests, `stage3_hdmimenu_edid`.

- [ ] **Step 1: Failing tests.** `edidAllowList`, `setEdidWritesTvThenGlobalAndUndoes`, `edidOnIsTwoPointZero` (Task 1's mapping), `HdmiMenuTest.edidWritable`, `HdmiMenuTest.edidHiddenOnAv` (already part of `rows`; keep as a guard).
- [ ] **Step 2: Run** test-core → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** test-core and build-app, install, then `stage3 hdmimenu edid`. It needs an HDMI source that can send 4K on the playing input; otherwise the row is SKIP "no 4K source", and the user is asked once when the stage starts.
  - Read-only first: `dumpsys tv_input`, plus the LiveTV log of the signal format (resolution and refresh), saved as `edid-before`.
  - One write through `.ImageHook`, then wait up to 15 s for the re-handshake (`TvInputManager` state back to 0 = connected), save `edid-after` and take a camera photo.
  - Undo → handshake again → the format equals `edid-before`.
  - If the input never comes back within 30 s → undo, `general_last_channel` as found, re-tune LiveTV (`am start` LiveTV's passthrough URI as `stage3 inputs switch` does), FAIL with a loud note.
  - Then the panel path once (OK, OK).
- [ ] **Step 5: Spec results; commit** (if asked).

### Task 12: 3D and 3D Sync Invert

**Files:** `ImageValues.java` (`VID_3D` ∈ `HdmiMenu.THREE_D_TV`; `VID_3D_LR` ∈ {0,1}; Global `THREE_D_GLOBAL` ∈ {0,4,5,11,3}), `ImageSession.java` (`public boolean choose3d(int index)` → TvConfig `THREE_D_TV[index]` then Global `THREE_D_VAVA[index]`; `public boolean set3dSync(boolean on)` → TvConfig only), `ImageActivity.java` (SUB_3D radios; on a successful choice, `Toast.makeText(this, R.string.hdmimenu_3d_wait, LENGTH_LONG)`, VAVA's toast; the 3D Sync switch is enabled only while 3D ≠ Off), tests, `stage3_hdmimenu_3d`.

- [ ] **Step 1: Failing tests.** `threeDAllowList` (only `THREE_D_TV` values), `choose3dWritesTvThenVavaGlobal` (index 1 → tv `THREE_D_TV[1]`, global 4), `choose3dBadIndexRefused` (-1, 5 → nothing written), `set3dSyncTvOnly` (no Global written), `HdmiMenuTest.syncOnlyWith3dOn` (`choosable(THREE_D_SYNC, true, false)` false, `(.., true, true)` true).
- [ ] **Step 2: Run** test-core → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** test-core and build-app, install, then `stage3 hdmimenu 3d`:
  - Start value read; `.ImageHook` write 3D = Left and Right → read back ok, camera photo (split picture; a black frame for a moment is expected);
  - 3D Sync on → read back, photo; undo → both back to the start;
  - then the panel path: 3D sub-list, choose Left and Right (the toast shows on the screencap), Back; 3D Sync is now enabled, OK, OK; 3D sub-list → Off; undo;
  - temperatures as in stage3 image.
  - Last, the full `tools/post-install-check.sh --only n5` again (PASS).
- [ ] **Step 5: Spec results; mark the spec "built" with the date; commit** (if asked).
