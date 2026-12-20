# HDMI inputs: our own input bar (design, approved — option A, user 2026-12-15)

Research: `.superpowers/sdd/release-rewrites/hdmi-inputs-research.md`.

## Why
Public release waits until inputs are our own app. Today the input bar is MediaTek's LiveTV
(`com.mediatek.wwtv.tvcenter` `InputsPanelActivity`); the switch, auto-switch and boot-to-input are spread over
LiveTV, VAVA's SmcService, VAVA's ProjectorSettings and our VavaMenu.

## Approach (chosen by the user, 2026-12-15: option A)
- **A (chosen):** our app replaces the input bar and the switching; LiveTV stays the picture owner (TvView, banner,
  no-signal screen, MediaTek session). Smaller, no native calls.
- B (not chosen): also take over the TvView — needs `setChgSource` native stubs, MediaTek session handling.

## Design
- New screen `InputsActivity` in Prism (same app, same HardwareGuard rules; package stays `org.prism.projector`):
  exact copy of VAVA's bar look — translucent bottom bar 120dp, #80404143, 210x120dp tiles, focused tile teal
  gradient #00877e→#00bfb2, 5dp corners, green dot when CONNECTED. Order HDMI 1 (HW7), HDMI 2 (HW6), HDMI 3 (HW5),
  AV (HW2), USB only if LiveTV shows it; HW8 hidden. Names as VAVA (port swap 1↔3 kept).
- It answers `com.android.tv.action.VIEW_INPUTS` (`showSourceId`) at a higher priority than LiveTV, so every
  existing caller that sends the action without a package (launcher, VavaMenu, SmcService, SMC library) opens ours.
  *(Superseded: the earlier claim that the source key also opens ours; see the next bullet and Reference facts.)*
- The source key (LiveTV `BootBroadcastReceiver.startInputsPanel`) and the TV-menu entry (`MenuAction.enterAndroidSource`) send the
  intent with `setPackage("com.mediatek.wwtv.tvcenter")`. A compat hook in LiveTV (`patch-vava-apks.sh`, the same layer as the GFBootWizard/AutoPair
  hooks) drops that `setPackage`, so they too resolve to our higher-priority filter; if Prism is missing, LiveTV's own bar still answers.
- Switch = write `general_last_channel`, then the passthrough VIEW to LiveTV (`buildChannelUriForPassthroughInput`),
  exactly LiveTV's chain minus its panel.
- Connected state from `TvInputManager` (no MediaTek jar).
- Auto-switch stays in VAVA's SmcService `MonitorService` (it also runs the fan monitor; never disabled).
- Fix ours: VavaMenu `MenuApp.java:34` auto-switch (state==1, ignores `general_auto_change_signal`) is removed —
  it duplicates MonitorService. `ProjectivyInputs` also writes `general_last_channel`.
- Out: LiveTV's Menu-key QuickSetting panel (later, Prism), `setHdmiHpdOnOff`, reg writes, factory calls.

## Checks
Read-only first: list inputs + states vs LiveTV's. Then one switch at a time HDMI1→HDMI2→back, each with a
screencap of the bar. projector-check stage `inputs`.

## Open (builder's call unless noted)
- Screencap of VAVA's bar before building (needed for the exact geometry): done, see Reference facts.
- Keep the "HDMIn is already connected" notification as VAVA (it comes from SmcService, untouched).

## Reference facts (Task 1, read only)
Sources: `LiveTV.apk` (`tools/aosp/device/chroma/prebuilt/vava9/`, read with `aapt2 dump`), its smali in `~/chroma-work/smali/LiveTV`
(`classes6/com/mediatek/wwtv/tvcenter/nav/inputpanel/`, `nav/input/`), the projector at 1920x1080, density 320 (1 dp = 2 px), and
`tools/projector-check.sh stage3 inputs vava` (files in `~/chroma-work/inputs/`, never in git: `vava-bar.png` = the screencap,
`tv_input.txt`, `resolve.txt`). "px" below are 1080p screen pixels, the unit Prism draws in.

**Activity and window**
- `InputsPanelActivity` manifest entry: `launchMode=3` (singleInstance), theme `Theme.Settings.Transparent`, one filter: action
  `com.android.tv.action.VIEW_INPUTS` + category DEFAULT, no priority set (`resolve.txt`: `priority=0`), exported, taskAffinity = LiveTV's.
  Our filter needs a priority above 0. (LiveTV.apk manifest, line 345-350; `resolve.txt`.)
- Theme: window background transparent, `windowIsTranslucent=true`, `backgroundDimEnabled=false` (so no dim; `backgroundDimAmount 0.8`
  is set but never used), `windowShowWallpaper=false`. In `vava-bar.png` the launcher behind the bar is not dimmed. Our window: translucent, no dim.
- Window animation: `windowAnimationStyle=SettingsWindowAnimationStyle`, whose only entries are the four `fragment*Animation` attributes
  (0x010102e5-8; 250 ms slide 28dp + fade). Those are for fragments and never apply to an activity window, and the parent style `Animation`
  has no activity animations, so the bar has no window animation (derived from the resources; not filmed). Ours: none.
- It closes by itself when it stops (`onStop` calls `finish`), so the bar never stays behind another app. Back closes it.
- Keys: DPAD_CENTER and ENTER are handled in `dispatchKeyEvent` on the first press only (repeat count 0); the held key is ignored.
  (InputsPanelActivity.smali, `dispatchKeyEvent`.)

**Who opens it (callers)**
- By action only, so a higher-priority filter of ours wins: Launcher6 `HomeFragment.openTvSource(id)`, the SMC library
  `SmcHdmiManager.jumpToInputSource(ctx, id)` (used by ProjectorSettings `HomeActivity`/`MainActivity`), SmcService `MonitorService$2` (auto-switch,
  `FLAG_ACTIVITY_NEW_TASK`), our `VavaMenu/Tools.java:47`. All send extra int `showSourceId`.
- With `setPackage("com.mediatek.wwtv.tvcenter")`, so a filter in another package can never receive them: LiveTV's own
  `BootBroadcastReceiver.startInputsPanel` (the source key, GLOBAL_BUTTON keycode 0xaa, and the `mtk.intent.input.source` broadcast, only when
  the screen is interactive, no OAD and not factory-disabled) and `MenuAction.enterAndroidSource` (the TV menu "source" entry, via
  `TvOptionsRowAdapter`). Both send extra boolean `extra_is_turnkey_top_running` and no `showSourceId`. **These callers keep VAVA's bar**; on
  the device `input keyevent KEYCODE_TV_DATA_SERVICE` opened VAVA's bar. No caller names `InputsPanelActivity` as a component (the only other
  match is a string compare in `DestroyApp.isCurActivityInputsPanel`). MultiMediaPlayer only listens for the broadcast to close itself.
- `showSourceId` handling in VAVA: the activity writes `general_last_channel = id` for any id other than -1, before looking at the input list,
  then calls `startLiveTV(this, id)` and finishes. VAVA does not check that the id is an input. (Ours refuses unknown ids on purpose: Review Focus.)

**Tiles, order, texts** (`vava-bar.png`, `InputsPanelActivity.getInputSource`, `HdmiInput.getSourceName`, `InputSourceAdapter.onBindViewHolder`)
- The list is the TIF source list walked backwards: HDMI inputs (a tile whose name is `HDMI4`, i.e. HW8, is skipped), composite, and USB appended last.
  Seen: a CEC device name, `HDMI2`, `HDMI3`, `AV`, `USB` (5 tiles, left to right = HW7, HW6, HW5, HW2, USB).
- **USB always shows**: `InputUtil.buildSourceList` always adds `UsbInput` (id `UsbInput`, text `USB`). Its dot never shows (no TIF state for that id).
- Text rule, HDMI: if a CEC device is attached to the port, LiveTV swaps the port input for the CEC device's `TvInputInfo`, so **the CEC device's
  name replaces the port name** (here a CEC device name on HW7, CEC child input `...HDMIInputService/HDMI300004`). Otherwise the TIF label with spaces
  removed, and `HDMI1` <-> `HDMI3` swapped (HW7 `HDMI1`, HW6 `HDMI2`, HW5 `HDMI3`). The custom label (`TvInputInfo.loadCustomLabel`) wins when it is
  non-empty and not the string `null`.
- Text rule, AV: the name `Composite` is shown as `AV`; a custom label would show as it is. USB: `USB`.
- A CEC tile takes its dot from the CEC child's state, not the port's: in `tv_input.txt` HW7 is state 0 (connected) and the CEC child
  HDMI300004 is state 1, and that tile shows no dot (its text is centred alone). So the dot follows the state of the TIF input that
  the tile holds, `getInputState(id) == 0`; states 1 and 2 hide it. State list at capture: HW7 0, HW6 1, HW5 1, HW2 1, HW8 1, HDMI300004 1.
- First focus: the first tile (position 0). No code selects the playing input (`setSelectPosition` only refreshes tiles). The CEC/HDMI1 tile
  is focused in `vava-bar.png`.
- Click: first press only; TIF/HDMI/AV tiles call `startLiveTV(ctx, hardwareId)` then finish (not when TV is on top and it is the playing input:
  logged "onItemClick not need", the bar stays; not when `isNeedAbortTune` / timeshift, which show a toast and do not switch).

**USB tile**: opens VAVA's file manager, `setClassName("com.xming.xmexplorer", "com.xming.xmexplorer.MainActivity")` (installed:
`/system/app/XMExplorer/XMExplorer.apk`); no input switch, no write; exceptions are swallowed; the bar is not finished by the click (it closes
when it stops). Ours: the same component, no write.

**Geometry** (layouts `activity_input_sources`, `input_source_item`; measured on `vava-bar.png`, matches Global Constraints)
- Bar: pinned to the bottom, full width, 120dp = 240 px, y 840-1080, `#80404143`; over the dark launcher it reads `#292a2b`.
  The grid inside it fills the bar and is **left-aligned**: tile 1 starts at x 0, no padding, no start offset.
- Tile 210dp x 120dp (420 x 240 px), **gap 0** (pitch 420 px: tile centres at x 210, 630, 1050, 1470, 1890). The inner box 160 x 100 dp
  (320 x 200 px) is horizontally centred in the tile (x 50-370 for tile 1), at the tile's top (y 840-1040). With 5 tiles the fifth
  (x 1680-2100) is cut by the screen edge (icon and text centred at 1890; "USB" ends at x 1914).
- Inside the box: icon 60 x 60 dp (120 px square, y 840-960, centred, icon centre y 900), then a 21dp (42 px) row, y 960-1002, centred
  horizontally and vertically: dot 7dp (margin end 6dp) + text 14sp (28 px, cap height about 19 px) `#fff0f0f0`, text centre y 980.
- Focused tile (`setSelected` on the inner box): background rounded 5dp (10 px) with a linear gradient at angle 135, which runs from the
  bottom right (`#00877e`, measured `#008980` at the corner) to the top left (`#00bfb2`, measured `#00bdb0`); the box is raised `setElevation(5)` and
  `setTranslationY(-40)` **both in px, not dp** (so the focused box is y 800-1000 and its content moves up 40 px; it draws over the bar's top,
  `clipChildren=false`; a faint shadow under it). Unfocused tiles have no background and no translation.

**Icons** (VAVA ships six PNGs, `signal_icon_{hdmi,av,usb}_{normal,focus}`; we redraw them, never copy). White `#f0f0f0` on the dark bar
(normal: outline, 2 px stroke) and the same shape filled `#f0f0f0` on the teal (focused). Measured on `vava-bar.png`:
- HDMI: 112 x 36 px (56 x 18 dp), centred on the icon centre. A rounded rectangle (corner about 5 px) whose bottom corners step inwards: the top
  body is about 112 x 26 px, then it steps in by about 9 px on each side and goes down 10 px more (the HDMI plug silhouette). Inside: one
  horizontal bar, 96 px long, 2 px thick, centred, 13 px below the top edge, slightly dimmer (`#d7d7d8`, about 85 % white). Focused: filled
  `#f0f0f0` (measured 109 x 35 px, `y 842-876`), the bar cut out so the teal shows through (bar 92 px long, about 4 px thick).
- AV: two concentric circles, 2 px stroke: outer diameter 64 px (32 dp, y 868-931), inner diameter about 22 px (11 dp), same centre
  (1469.5, 899.5 for tile 4). Focused: filled disc with the inner circle cut out (not captured; the focus variant of AV was not on screen).
- USB: a plug drawn at 45 degrees (pointing up-right): a rounded-square body turned 45 degrees, about 36 px per side, a narrower rectangular
  connector with two short slot lines at its upper-right, and two short parallel leg lines at its lower-left; 2 px stroke; overall about 74 px
  high (y 860-935), centred on the tile centre. (Focus variants of AV and USB were not on screen: confirm in Task 4 with the side-by-side
  once the focus can be moved, which needs the remote; until then draw them like HDMI's, filled.)
- Connected dot (`ic_point`): an oval/circle shape, solid `#00bfb2` (same teal as the gradient's light end, so on a focused tile it is
  almost invisible against the light corner of the gradient), 7dp = 14 px, margin end 6dp = 12 px, shown only when state is 0.
  No tile showed it at capture (see the CEC rule), so the dot's picture is from `ic_point.xml`, not from the screencap.
