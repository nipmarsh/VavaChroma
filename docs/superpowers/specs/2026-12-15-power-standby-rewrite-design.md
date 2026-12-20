# Power and standby: our own power menu (design, draft)

Research: `.superpowers/sdd/release-rewrites/power-standby-research.md`.

## Why
Public release waits until power/standby is our own app. Today: VAVA's PowerMenu (PM: menu, timer),
ProjectorSettings (PS: ShutDownService, RebootService, PoweronService, HomeActivity, fan-error screen) and
SmcService (hardware, fan monitor). "Off" on VAVA is always a full shutdown, never Android sleep.

## Approaches
- **1 (chosen by the user, 2026-12-15): replace PM and PS's UI and logic with ours; keep VAVA's hardware steps behind a narrow
  call.** Our power menu, timer, power-on and boot-to-input; the shutdown's hardware steps (light mode 13, GPIOs,
  eMMC env) stay in VAVA's PS services, which we call by component, unchanged. No new unsafe call in our code.
- 2: reimplement the shutdown hardware steps ourselves (`setLightMode`, `controlGpio` 0x314/0x363/0x31d,
  `setEmmcEnvVar`). Fully ours, but these are exactly the calls our rules forbid exposing, and the GPIO meanings
  are undocumented.
- 3: keep PM/PS as they are. Doesn't meet the release goal.

## Design (approach 1)
- In Prism: `PowerMenuActivity` — exact VAVA look, three tiles: Turn Off, Timed Shutdown (dial 0/15/30/60/90/120
  min), Turn Off Screen (broadcast `com.smc.common.service.DISPLAY_ON_OFF` state 1; next key state 0).
- `ShutdownTimer` (ours): same keys (`general_timing_on_standby`, `power_shutdown_timer_start`), 10 s "It's about to
  shut down." dialog with Cancel, then VAVA's `ShutDownService`.
- Power key (framework patch, already ours): add the missing A9 rules — projector's own button (input device name as recorded under Device facts, unconfirmed until the user presses the button once; no device has id 1 on this boot; matching is by name only, no id fallback)
  powers off at once; hold 8 s = forced reboot. Remote: first press opens our menu.
- Power-on: PoweronService keeps running (from `chroma-smc.sh`) for the hardware; boot-to-input moves from PS
  HomeActivity/VavaMenu HomeForwarder to Prism (same keys and the read-only wake register read).
- Keep VAVA's component names that SmcService's fan-error/overheat path calls (`ShutDownService`,
  `ShutDownActivity`) — never rename what the safety path depends on.
- Fix ours: `chroma-smc.sh` stops resetting the screensaver/sleep timeouts every boot (Timed Screensaver kept).

## Checks
Read-only first (menu opens, timer state). Turn Off Screen + any key = light back. Timer with Cancel. One real
Turn Off with the user present (and power-on, temperatures logged). Never raw powerOff.

## Decided
- Approach 1 (user, 2026-12-15): VAVA's shutdown hardware steps stay in VAVA's PS services; our code only calls them.
- Forced reboot by holding the projector's button 8 s: kept as VAVA (my call; the user did not object).

## Look (from PowerMenu.apk)
Facts read on 2026-12-15 (Task 1) from `tools/aosp/device/chroma/prebuilt/vava9/PowerMenu.apk` (aapt2 36.0.0 dumps of
manifest, `layout/*`, `drawable/*`, `values`) and `build/vsmali/PowerMenu/com/smc/gf/powermenu/*.smali`. Nothing copied
into the repo: later tasks redraw the images and write the code. "dp"/"sp" are Android units; "px" is raw pixels
(TimerView draws in px, device density is 320 dpi, so 1 dp = 2 px).

### Window and flow
- Manifest: package `com.smc.gf.powermenu`, `sharedUserId=android.uid.system`, `MainActivity` (filter `MAIN` only, no
  LAUNCHER/HOME category), `TimerService` (action `com.smc.gf.power.timer_service`). `application theme=@0x7f0d0005`
  = `style/AppTheme`, parent `Theme.AppCompat.Light.NoActionBar`, plus `windowBackground=@android:color/transparent`,
  `windowNoTitle=true`, `windowIsTranslucent=true`. So the window is TRANSLUCENT; what you see is the root layout's
  opaque `#ff2c2c2c` fill (`layout/activity_main` root RelativeLayout, match_parent). Dialog theme
  `style/confirm_window_style` (parent `Theme.AppCompat.Dialog`): `windowBackground=@color/bg` (`#ff2c2c2c`),
  `windowFrame=@null`.
- `MainActivity.onResume`: `Settings.Global power_state=1`, then `updateUI`. `onPause` and `onBackPressed` (and the
  `CLOSE_SYSTEM_DIALOGS` / `mtk.intent.input.source` receiver, `MainActivity$1`) write `power_state=0`. The receiver ONLY writes
  `power_state=0` (via `exitPowerOff`): it does not call `finish()`, and Prism does the same.
- Turn Off tile (`layout_turn_off`): `Utils.sendPowerOffMessage` = `startService` of
  `com.smc.android.projectorsettings/.ShutDownService`; the menu does NOT call `finish()` (the shutdown ends it).
- Turn Off Screen tile (`layout_sleep`): `sendDisplayOffMessage()` = broadcast
  `com.smc.common.service.DISPLAY_ON_OFF` with int extra `state=1`, then `SystemProperties.set(
  "com.smc.common.service.DISPLAY_ON_OFF", "1")`. It does NOT call `finish()`: the menu STAYS open (and `power_state`
  stays 1) behind the dark screen; only Back/CLOSE_SYSTEM_DIALOGS closes it. (Matches Review Focus: broadcast and
  property are set together.)
- Timed Shutdown tile (`layout_timer`): click when the arrows are hidden -> `showArrow()`; click when shown ->
  `startTimer()` (writes `general_timing_on_standby=row`; row 0 = service action 2 close, else
  `power_shutdown_timer_start=now` + service action 1), then if a timer is set: toast `str_timer_tip` with the minutes
  text and `finish()`; row 0: `hideArrow()` only. Up (19) / Down (20) while the dial is selected step the row,
  wrapping 0 <-> 5 (Up from 0 goes to 5, Down from 5 goes to 0). Back with Cancel Timing focused: closes the
  menu; Back otherwise: if a timer is set, focus Cancel Timing (button made focusable), else close the menu.
- Cancel Timing (`btn_cancel`, id 0x7f080022): click -> INVISIBLE, `stopTimer()` (row 0, text "Close", clock icon
  `ic_powering_noraml`), service action 2. Visible only when `general_timing_on_standby != 0` (`updateUI`); when a
  timer is set and the timer tile gets focus, focus jumps to Cancel Timing.
- Initial focus: no `requestFocus` in the layout; the framework gives it to the first focusable view in tree order =
  Turn Off. Tiles that never had focus keep alpha 1.0 (see below); alpha 0.7 appears only after a tile loses focus.

### Focus effect (`MainActivity.onFocusChange`, for the three tiles)
- Gains focus: `scaleX = scaleY = 1.15f` (0x3f933333), `alpha = 1.0f`, and the tile's child 1 (the ring) `setSelected(true)`.
- Loses focus: `scaleX = scaleY = 1.0f`, `alpha = 0.7f` (0x3f333333), child 1 `setSelected(false)`.
- No animation: the values are set instantly (no `animate()`, no Animator, no duration anywhere in PowerMenu).
- Cancel Timing: focus -> text colour `#FFFFFF` and the Timed Shutdown tile scales 1.15 / alpha 1.0 (it stays "lit");
  blur -> text `#ff6d6d6d`, tile scale 1.0 / alpha 0.7.
- Tile child 1 for Turn Off and Turn Off Screen is the 116 dp ring (`option_bg_selector`); for Timed Shutdown it is
  the `ShutdownTimerView` (its dial gets `setSelected`, which thickens the dial circle).

### Layout (`layout/activity_main`, all dp/sp from `values`)
- Root: RelativeLayout, background `#ff2c2c2c`, match_parent.
- Three vertical LinearLayouts (padding 2 dp, focusable), each = label TextView + graphic:
  - Turn Off (`layout_turn_off`): `centerVertical`, `toStartOf` the timer tile. Label `str_power_off`, 14 sp,
    `#ffffffff`, gravity center (0x11), width 116 dp. Graphic: RelativeLayout 116 x 116 dp, marginTop 17 dp,
    background `option_bg_selector`, containing an ImageView 70 x 70 dp centered, background
    `mipmap/ic_power_normal` (Task 4: look at this icon again before redrawing; the vertical bar of the power symbol did not show in the render; a thin light-grey open ring with the power symbol; fixed, it does not change on focus).
  - Timed Shutdown (`layout_timer`): `centerHorizontal` + `centerVertical`, marginStart = marginEnd = 90 dp.
    Label `str_timed_shutdown`, 14 sp white, width 130 dp. Graphic: `ShutdownTimerView` (below), marginTop 17 dp.
  - Turn Off Screen (`layout_sleep`): `centerVertical`, `toEndOf` the timer tile. Label `str_sleep`, 14 sp white,
    width 116 dp. Graphic: same 116 dp ring, marginTop 17 dp, ImageView 70 x 70 dp, `mipmap/ic_sleep_normal`
    (a thin light-grey crescent moon with two small "+" sparkles; fixed).
  - Cancel Timing button: TextView id `btn_cancel`, `layout_below` the timer tile, centerHorizontal, 163 x 45 dp,
    marginTop 50 dp, 14 sp, text colour `#ff6d6d6d` (unfocused), gravity center, background `btn_bg_selector`,
    text `cancel_timing`. Initially INVISIBLE unless a timer is set; `setFocusable(false)` whenever it is hidden.
- `ring` = `drawable/option_bg_selector`: oval (`shape=1`), no fill, stroke colour `#fff0f0f0`; selected (focused tile):
  stroke 2 dp; not selected: stroke 0.5 dp.
- `drawable/btn_bg_selector`: focused = rectangle, linear gradient `#ff00877e` -> `#ff00bfb2` (XML default angle 0:
  left to right), corner radius 5 dp; not focused = solid `#ff3c3c3c`, corner radius 5 dp.

### Dial (`layout/shutdown_timer` + `TimerView.onDraw`)
- Vertical LinearLayout (gravity center) with: up arrow ImageView 14 x 8 dp (`drawable/ic_arrow_up`, a 24 dp
  vector, path `M7.41,15.41L12,10.83l4.59,4.58L18,14l-6,-6 -6,6z`, tint white); the dial RelativeLayout 130 x 130 dp,
  marginTop = marginBottom 14 dp, marginStart = marginEnd 3 dp; down arrow 14 x 8 dp (`ic_arrow_down`, path
  `M7.41,7.84L12,12.42l4.59,-4.58L18,9.25l-6,6 -6,-6z`, tint white). Both arrows are INVISIBLE (`hideArrow`) except
  while the timer tile is focused and no timer runs (`showArrow`); a running timer hides them (`updateTimer`).
- Inside the dial: `TimerView` (match_parent, an ImageView subclass, draws on top of nothing) and a centered vertical
  LinearLayout holding the clock ImageView 39 x 39 dp (`mipmap/ic_clock_normal`, thin light-grey clock face with
  hands; while no timer runs `ic_powering_noraml`, a transparent/white mark) and the text TextView 13 sp white,
  gravity center, marginTop 14 dp, marginStart = marginEnd 14 dp.
- Dial text: no timer = `str_close` ("Close"); chosen/running = `str_min_tip` with the minutes: while choosing, the
  row's own value ("15", "30", "60", "90", "120"); while running, `remaining_ms / 1000 / 60 + 1`.
- `TimerView.onDraw` (px, w x h = 260 x 260 px for 130 dp): (1) white circle (this is a separate, inner ring from the arc: radius `w/2 - 10` is the circle's centre line, while the arc's oval 10..w-10 has the same radius `w/2 - 10`, so circle and arc trace the SAME ring; the 4 px arc is drawn over the 1 px/4 px circle), centre (w/2, h/2), radius `w/2 - 10`,
  STROKE, anti-aliased, stroke width 1 px (4 px when the tile is selected); (2) only while a timer runs: arc in the
  oval (10, 10, w-10, h-10), start angle 270 (12 o'clock), sweep `passed / total * 360`, `useCenter=false`, colour
  `#00BFB2`, STROKE 4 px, anti-aliased.
- Timer rows: `array_shutdown_timer_menu` = [`str_close`, "15", "30", "60", "90", "120"]; values
  `array_shutdown_timer_values` = [-1, 900000, 1800000, 3600000, 5400000, 7200000] ms. `TimerService`: DELAY 5000 ms
  per tick (the dial advances every 5 s), sweep = `passedTime / timer * 360`.

### Countdown dialog (`ShutdownDialog`, `layout/dialog_shutdown`)
- A `Dialog` with `confirm_window_style`, window `type = 0x7d3` (2003, `TYPE_SYSTEM_ALERT`), gravity `0x11` (center),
  width = height = MATCH_PARENT. Back key is swallowed (onKeyDown 4 returns true).
- Root RelativeLayout `#ff2c2c2c`, gravity center, match_parent. Panel: RelativeLayout 315 x 190 dp, background
  `drawable/dialog_center_bg` (rectangle, solid `#ff4c5057`, corner 5 dp). Inside: the number TextView (initial "10",
  25 sp, `#ff00bfb2`, marginTop 30 dp, centered horizontally); "s" TextView (20 sp, `#ff00bfb2`, baseline-aligned,
  `toEndOf` the number, marginTop 30 dp); tip `str_shutdown_tip` (16 sp white, marginTop 70 dp, centered
  horizontally); Cancel button `str_cancel` (TextView `btn_cancel`, 180 x 45 dp, 16 sp white, gravity center,
  `btn_bg_selector`, focusable, marginTop 116 dp, centered horizontally, `requestFocus`).
- Behaviour: `show()` sets 10 and posts the runnable after 1000 ms; each run decrements by 1, sets the number text; at 0:
  `general_timing_on_standby=0`, then `sendPowerOffMessage`; otherwise repost after 1000 ms. Cancel (click or
  center): stops callbacks, `TimerService` action 0 (re-init), `Dialog.cancel`.
  Prism's Cancel sends `timer-service` = 2 (CLOSE) where VAVA sends 0 (INIT, which finds row 0 and closes); both end with the
  timer closed the same way (row 0, `tv_timer_power_off_timer_values` "-1").

### Toast (`Utils.showToast`, `layout/toast_layout`)
- `Toast` duration LONG, custom view: RelativeLayout background `drawable/gf_notification_bg` (rectangle solid
  `#ff0ba49a`, corner 5 dp), TextView 16 sp, colour `#fff0f0f0`, gravity center, margin 10 dp on all sides.
  Gravity `0x30` (TOP, not centred), xOffset = display width / 3, yOffset = display height / 10 (px). Text = `str_timer_tip`
  with the minutes value ("15", ...).

### Texts (every locale in PowerMenu.apk; verbatim, including VAVA's own odd translations)
No other text is shown by PowerMenu (no tooltips or key help). The default locale is English; PowerMenu ships ar,
de-rDE, zh-rCN, zh-rTW, ja-rJP, fr-rFR, es-rES, it-rIT, pt-rPT (9 locales + the default). Strings used on screen:

| name | default (en) | de-rDE | ar |
|---|---|---|---|
| `str_power_off` | Turn Off | Schalten Sie ab | إيقاف |
| `str_timed_shutdown` | Timed Shutdown | Zeitlicher Abbruch | توقيت اغلاق |
| `str_sleep` | Turn Off Screen | Bildschirm ausschalten | إيقاف تشغيل الشاشة |
| `cancel_timing` | Cancel Timing | Timing abbrechen | إلغاء توقيت |
| `str_close` | Close | Schließen | قريب |
| `str_min_tip` (dial) | %s Min Turn Off | %s Min Ausschalten | %s الحد الأدنى من إغلاق |
| `str_timer_tip` (toast) | %s Min Turn Off | %s Min Ausschalten | %s الحد الأدنى من إغلاق |
| `str_shutdown_tip` | It's about to shut down. | Es wird gleich geschlossen. | أغلق الباب . |
| `str_cancel` | Cancel | Stornieren | ألغى |
| `app_name` (not on screen) | PowerMenu | PowerMenu | السلطة القائمة |

| name | fr-rFR | es-rES | it-rIT |
|---|---|---|---|
| `str_power_off` | Éteins ça. | Apagar | Spegni il motore |
| `str_timed_shutdown` | Arrêt programmé | Apagado cronometrado | Tempo di spegnimento |
| `str_sleep` | Fermer l'écran | Apagar la pantalla | Spegni lo schermo |
| `cancel_timing` | Annuler le timing | Cancelar el tiempo | Annulla tempistica |
| `str_close` | Approche | Aproximación | Chiudi |
| `str_min_tip` = `str_timer_tip` | %s Fermeture minimale | %s Cierre mínimo | %s Min Turn Off |
| `str_shutdown_tip` | C'est presque fermé. | Está a punto de cerrar. | Si sta per chiudere. |
| `str_cancel` | Annulation | Cancelar | Annulla |
| `app_name` | Menu d'alimentation | Menú de potencia | PowerMenu |

| name | pt-rPT | ja-rJP | zh-rCN | zh-rTW |
|---|---|---|---|---|
| `str_power_off` | Desligar@ label | オフにする | 關機 | 關機 |
| `str_timed_shutdown` | Encerramento temporal | タイムシャットダウン | 定時關機 | 定時關機 |
| `str_sleep` | Desligar tela | 画面を消す | 關閉荧幕 | 關閉荧幕 |
| `cancel_timing` | Cancelar hora | キャンセルタイミング | 取消計時 | 取消計時 |
| `str_close` | Fechar | クローズ | 關閉 | 關閉 |
| `str_min_tip` = `str_timer_tip` | %s Desligar Mínimo | %s オフターン | %s 分鐘後關閉 | %s 分鐘後關閉 |
| `str_shutdown_tip` | Está prestes a fechar. | 閉じるこの動画はお気に入りから削除されています。 | 即將關機。 | 即將關機。 |
| `str_cancel` | Cancelar | 取り消し | 取消 | 取消 |
| `app_name` | Desligar Mínimo | オフターン | 電源選單 | 電源選單 |

Notes for the tests: `str_min_tip` and `str_timer_tip` are identical in every locale; the same numbers/texts appear in
the dial and the toast. Task 4's test compares our strings to THIS table (recorded from the APK on 2026-12-15), not to a
live aapt2 run. The plan's Global Constraints say "en, de, ar"; the APK has 9 locales. Controller ruling (fix round 1): ship ALL 9
locales plus the default, exactly as VAVA's PowerMenu; the exact-VAVA-text rule wins over the plan's en/de/ar line.

## Device facts (read only, test build, Android 13, 2026-12-15)
- Build `ro.build.type=user`, release 13. Display 1920x1080, density 320. A live test sweep was running; only
  passive reads were made (`dumpsys`, `settings get/list`, `cmd package`, `getevent -lp`); no keys, no writes.
- Input devices (`dumpsys input`, InputReader ids as seen now; ids are assigned at start, so do not hard-code):
  - id 4 `VAVA Remote` (Bluetooth, bus 0x0005, vendor 0x0a03, product 0x0201, external, EventHub 3 = `/dev/input/event1`;
    UniqueId [MAC masked]; keylayout `Generic.kl`, scan 116 = POWER; `getevent -lp` lists KEY_POWER and KEY_SLEEP).
  - id 2 `MStar Smart TV IR Receiver` (bus 0x0018, vendor 0x3697, product 0x0001, internal, `/dev/ir`, EventHub 1 =
    `/dev/input/event0`; keylayout `Vendor_3697_Product_0001.kl`, scan 116 = POWER; `getevent -lp` lists KEY_POWER,
    KEY_POWER2, KEY_SLEEP, KEY_WAKEUP).
  - id -1 `Virtual` (what `input keyevent` uses).
  - There is NO device with id 1 today, and no device named like a button. The spec/plan text "projector's own button =
    deviceId 1" is not supported by this boot. Which of id 2 (the IR receiver also carries the on-device key matrix on
    MStar boards) sends the projector's POWER button, and whether the remote is id 4 only, is NOT yet confirmed: it
    needs the user pressing the button once (Task 1 step 2, skipped). Until then a name check (`MStar Smart TV IR
    Receiver` for the projector, `VAVA Remote` for the remote) is the safer key than a numeric id.
- `com.smc.android.projectorsettings` (PS): userId 1000, sharedUser `android.uid.system`,
  `/system/priv-app/ProjectorSettings`, `versionName=9`. Services `ShutDownService`, `RebootService`,
  `PoweronService`: `exported=false`, permission null (no intent filter in the manifest, no `exported` attribute,
  targetSdk 28). `cmd package query-services -n ...` confirms `exported=false` for all three. Consequence:
  `org.prism.projector` (userId 10057) cannot `startService` them itself (SecurityException "not exported"); the
  framework op `off` (system_server, system uid) is the only way, so keep it as planned. PS manifest is identical in
  `ProjectorSettings.apk` and `.apk.orig`.
- Activities with filters: `ShutDownActivity` (action `android.intent.action.SHUTDOWN`, DEFAULT), `TempWarningActivity`
  (`android.intent.action.TEMP_WARNING`, DEFAULT), `IrDetectBroadcastActivity` (`android.intent.action.IR_DETECTED`),
  `MainActivity` (LAUNCHER). Prism declares none of SHUTDOWN/TEMP_WARNING (checked in the plan's rules).
- HOME: `HomeActivity` filter = `MAIN` + `HOME` + `DEFAULT`, `android:priority="1"` (aapt2 xmltree, F17);
  on the device `cmd package query-activities` for MAIN/HOME lists: PS `HomeActivity` priority 1, `com.appo.launcher6`
  `MainActivity` priority 0, `com.android.tv.settings.system.FallbackHome` priority -1000 (all exported). Role HOME
  holder (`dumpsys role`; `cmd role get-role-holders` is not available) = `com.smc.android.projectorsettings`; a
  persistent preferred activity for MAIN/HOME is also set to `HomeActivity`. The plan's route (Task 5): a Prism HOME
  filter with priority 2 (> 1) plus `pm disable com.smc.android.projectorsettings/.HomeActivity` from `chroma-smc.sh`
  when Prism is installed; the role holder and the preferred-activity entry point at the PS component today.
- `org.prism.projector`: userId 10057, `versionName=13`.
- Power state keys now: Global `power_state=0`, `general_last_channel=7`; `general_timing_on_standby`,
  `power_shutdown_timer_start`, `tv_timer_power_off_timer_values`, `general_default_boot_channel` = null (never written).
- Policy (dumpsys window): short press POWER = `SHORT_PRESS_POWER_GO_TO_SLEEP`, long press =
  `LONG_PRESS_POWER_SHUT_OFF_NO_CONFIRM`.

### Wake register read (`IMtkTvFApiSystem.a_hidl_a_mtktvfapi_sys_read_reg(II)`)
Rule: Prism hard-codes this one call, bank 0x0e / offset 0x39, and returns only `regValue & 0xff`. No caller-supplied
bank or offset, no other transact code; it is not a general read-register primitive.
Source: PS `build/vsmali/ProjectorSettings/vendor/mediatek/tv/mtktvfactory/V1_0/IMtkTvFApiSystem$Proxy.smali`,
method `a_hidl_a_mtktvfapi_sys_read_reg(II callback)`:
- Interface token `vendor.mediatek.tv.mtktvfactory@1.0::IMtkTvFApiSystem` (`HwParcel.writeInterfaceToken`).
- Parcel writes, in order: `writeInt32(u32Bank)`, `writeInt32(u32Offset)`.
- `IHwBinder.transact(0x19, request, reply, 0)` (transaction code 25, flags 0), then `reply.verifySuccess()`,
  `request.releaseTemporaryStorage()`.
- Reply reads, in order: `readInt32()` = `u32RegValue`, `readInt32()` = `s32RetOut`; delivered to the callback
  `onValues(regValue, ret)`. VAVA's `MtkTvFApiSystemWrapper.readReg` keeps only `regValue` (ignores `ret`; returns -1
  when the proxy is null; on `RemoteException` it also returns -1).
- Caller `HomeActivity`: `readReg(0x0e, 0x39) & 0xff` = `wakeupMode` (bank 14, offset 57), compared with
  `PM_WKUP_CEC_PORT1/2/3` (CEC ports 1/2/3 jump to input 5/6/7 through `SmcHdmiManager.jumpToInputSource`), else
  falls to `general_default_boot_channel`/`general_last_channel`.

### Open question 7: what Timed Screensaver does (finding F10)
VAVA code (`GFSettings` `TimingScreenSaverFragment`): choosing row i (0..4 = Close, 1, 2, 5, 10 minutes) writes
Global `customer_screen_saver_timer = i` and `Settings.System screen_off_timeout = {2147483647, 60000, 120000,
300000, 600000}[i]` (`screen_saver_time_values`); then `setScreenSaverState`: row 0 -> `setActiveDream(null)` +
`setEnabled(false)` (Secure `screensaver_enabled=0`, `screensaver_components` cleared); rows 1-4 -> for each installed
dream `setEnabled(true)` (so `screensaver_enabled=1`) and `setActiveDream(component)`
(`screensaver_components`). VAVA never touches `stay_on_while_plugged_in`, `sleep_timeout` or
`attentive_timeout`. So on VAVA the timer is the normal Android screen timeout, ending in the dream.
Values now (passive): System `screen_off_timeout=2147483647` (baseline; a transient `600000` was seen once during the live sweep's
timed-screensaver step and was restored by the sweep), Secure `screensaver_enabled=0`,
`screensaver_components=null`, `screensaver_activate_on_sleep=0`, `screensaver_activate_on_dock=1`,
`screensaver_default_component=com.android.dreams.basic/.Colors`, Global `stay_on_while_plugged_in=7`,
Global `customer_screen_saver_timer=0`, Secure `sleep_timeout=-1`, `attentive_timeout` -1 (PMS config). Written by
`chroma-smc.sh` at every boot (lines 13-17: `screen_off_timeout=2147483647`, `stay_on_while_plugged_in=7`,
`sleep_timeout=-1`, `attentive_timeout=-1`, `screensaver_enabled=0`), which also wipes the user's choice at each boot.
Effect on the A13 test build: `dumpsys battery` reports AC powered (the fake `test_ac`), `dumpsys power` shows
`mIsPowered=true`, `mStayOn=true`, `mStayOnWhilePluggedInSetting=7`, `mScreenOffTimeoutSetting=2147483647`,
`mDreamsEnabledSetting=false`. With `mStayOn=true` PowerManagerService never reaches screen-off/dream, whatever
`screen_off_timeout` is: **today the Timed Screensaver choice does nothing visible on this image.** The A13 image has
one dream installed (`com.android.dreams.basic.Colors`). To make Timed Screensaver real: `stay_on_while_plugged_in`
must be 0 (or removed) AND `screensaver_enabled=1` with a component; if the screen then times out WITHOUT an enabled
dream it goes to sleep (`goToSleep`), which the patched framework turns into RebootService = a power off (the F10(b)
risk, `frameworks-base.diff` "powering off through VAVA RebootService"). Not tested on the A9 reference (only the A13
unit is attached); the A9 behaviour above is from VAVA's code, not a live run.
