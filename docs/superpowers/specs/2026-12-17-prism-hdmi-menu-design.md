# Prism HDMI menu (LiveTV's MENU panel) — design

Status: **mockup approved and open questions decided by the user 2026-12-17**. **Built 2026-12-18** (plan
`docs/superpowers/plans/2026-12-18-prism-hdmi-menu.md`, Tasks 1-12: stage A and all five stage-B writes); the
stage-B device runs are still pending (see the Stage B notes below).
Mockup: `build/prism-hdmi-menu/01-hdmi-menu.png` (from `01-hdmi-menu.html`, same CSS/scene as `build/prism-media`): **approved by the user 2026-12-17** (11 rows, VAVA order).

## What the user saw

Pressing MENU while an input plays (HDMI, AV or no signal) shows VAVA's **QuickSetting** panel: a `Dialog`
from VAVA's library `com.smc.gf.quicksettinglib`, bundled inside LiveTV (`com.mediatek.wwtv.tvcenter`).
Layout `quick_setting` (RecyclerView `rv_setting`), style `confirm_window_style`, gravity bottom|end, rows are
`RightChildView` with a `SwitchView` for switches. The camera shot `build/app-audit/tvmenu_0_cam.jpg` shows it
(first rows Image mode, Light source mode, Audio mode above the 3D rows the user listed).

Source (smali, `build/vsmali/LiveTV/`):
- Call site: `com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali`, `KeyHandler(ILandroid/view/KeyEvent;Z)Z`
  (~line 3655): "step 3. the active component do not handle the key" → `if keyCode == 0x52 (KEYCODE_MENU) &&
  mIsLiveTVInited → new QuickSetting(this).show()`. It is the only call site in LiveTV.
- Panel: `com/smc/gf/quicksettinglib/QuickSetting.smali` (`show()` always loads `optionListDefault`, type 0;
  click dispatch `onDefaultOptionClick`, switch listeners `QuickSetting$3..$6`, sub-lists `on3DOptionClick`,
  `onImageScaleOptionClick`, Back pops a level in `onKeyDown`).
- Calls: `com/smc/gf/quicksettinglib/proxy/SettingProxy.smali`; Global→TvConfig mirror
  `service/TVService.smali` (+ `config/TVSettingConfig.smali`).
- Labels: LiveTV resources `array/array_main_menu`, `array_3d_menu(_value)`, `array_scale_menu`/`array_scale_value`
  (read with `aapt dump --values resources tools/aosp/device/chroma/prebuilt/vava9/LiveTV.apk.orig`).

## How MENU reaches it

- MENU is `KEYCODE_MENU` (82). Our framework (`tools/aosp/patches/frameworks-base.diff`, `chromaVavaKey`) only takes
  SLASH/F1 (settings) and TV_DATA_SERVICE/F2 (source); MENU passes through untouched to the focused app.
- In LiveTV: `dispatchKeyEvent` → `KeyHandler`: step 1/2 give the key to an active LiveTV nav component (banner,
  input panel, MTK TV menu...); only if none takes it, step 3 opens QuickSetting. So MENU opens it only when
  LiveTV is the full-screen player and its TV side is initialised; the same panel on every source.
- Today's hook `tools/aosp/compat/hook-livetv.py` target 8 already makes 5 of its rows open Prism
  (Image Settings, Audio Mode bar, Light mode bar, Keystone, Focus) instead of GFSettings. The panel itself is still VAVA's.

## Full row list (VAVA, `array_main_menu`, in order)

There are no hidden or conditional rows in VAVA's panel: `show()` always uses the same 11-row list; nothing checks HDMI vs AV vs
no signal. (Prism differs, decided by the user 2026-12-17: on AV it hides HDMI 2.0 and CEC Function, see "Prism version".) (`array_video_menu`, 7 rows, is used only by VAVA's media players, which Prism Media replaces.)

| # | Row (VAVA EN) | Kind | What it calls | Safe? | Already in Prism? |
|---|---|---|---|---|---|
| 0 | Image mode | opens | `lunchImageModel()` → (hooked) Prism `.ImageActivity` start=1 (Image Settings) | yes (existing, reviewed) | yes |
| 1 | Light source mode | opens | `lunchSourceModel()` → (hooked) Prism `.LightActivity` start=1 (mode bar) | yes (existing; light current never exposed) | yes |
| 2 | Audio mode | opens | `lunchSoundModel()` → (hooked) Prism `.AudioOptionsActivity` (mode bar) | yes (existing) | yes |
| 3 | 3D | sub-list | Off/Left And Right/Up And Down/Frame packing/Frame Of Continuous = 0/4/5/11/3 → `Settings.Global tv_picture_advance_video_3d_mode` + `MtkTvAVModeBase.setVideoInfoValue(6, v)`; toast `three_dimensional_tips` | write: **untested display-engine call**, picture goes black during switch. No hardware risk known. Stage B, undo = previous value. Prism writes it through the TvConfig keys of LiveTV's own MTK menu, not through `setVideoInfoValue` (decided 2026-12-17) | no (deferred in media spec decision 5) |
| 4 | 3D Sync Invert | switch | `MtkTvAVMode.get/setVideoInfoValue(8, 0/1)` | as 3D (TvConfig `g_video__vid_3d_lr_switch` in Prism); only means something with 3D on | no |
| 5 | HDMI2.0 | switch | `Global tv_input_hdmi_edid_version` 0/1 **only** (see "dead writes") | VAVA's write: harmless and inert. Real EDID switch (`g_fusion_picture__hdmi_edid_version`): source re-handshakes; **careful**, read-only first, then one write with undo while watching a 4K source | no |
| 6 | CEC Function | switch | `Global hdmi_control_keyevent` + `hdmi_control_auto_wakeup_enabled` + `hdmi_control_auto_device_off_enabled` = 0/1. LiveTV's `dispatchKeyEvent` reads `hdmi_control_keyevent` (default 0): 1 = remote keys go to the HDMI device through the TV input session (CEC remote passthrough) | yes (Settings only, trivial undo) | no (Prism shows CEC device names only) |
| 7 | HDR | switch | `Global hdr_enabled` + `MtkTvConfig g_video__vid_hdr` 0/1 | picture-path write, untested. Stage B; check live temperature log after the first toggle (hardware-safety rule) | no |
| 8 | Keystone correction | opens | `lunchTC()` → (hooked) Prism `.KeystoneActivity` | yes (existing allow-list) | yes |
| 9 | Electronic Focus | opens | `lunchElectricFocus()` → (hooked) Prism `.FocusActivity` | yes (existing) | yes |
| 10 | Aspect ratio | sub-list | 16:9/4:3/Zoom 1/Zoom 2/14:9/Auto = 10/8/3/1/9/7 → `Global picture_format` **only** (see "dead writes") | VAVA's write: inert. Real: TvConfig `g_fusion_picture__pictrue_format` (VAVA's intended) or MTK `g_video__screen_mode`; picture-only, stage B with undo | no |

No row touches light current, powerOff, factory, HDCP or calibration. Nothing to drop for safety.

### Findings that change the design

1. **Dead writes in VAVA's panel.** HDMI2.0 and Aspect ratio only write a `Settings.Global` key and rely on
   `TVService` (a ContentObserver that mirrors `picture_format` → `g_fusion_picture__pictrue_format`,
   `tv_input_hdmi_edid_version` → `g_fusion_picture__hdmi_edid_version`, `hdr_enabled` → `g_video__vid_hdr`,
   the 3D key → itself) to reach TvConfig. **TVService is not declared in LiveTV's manifest**: the device log
   shows `Unable to start service ... quicksettinglib.service.TVService ... not found` (12-17 23:02:11, when the
   panel opened). So in LiveTV those two rows never changed anything, on VAVA's Android 9 too (same APK).
   HDR, 3D and 3D Sync work because they also call MediaTek directly.
2. **Wrong switch states.** `readSwitchOption` defaults to 1, so with the keys unset (as now: `settings list
   global` has none of `hdr_enabled`, `hdmi_control_keyevent`, `tv_input_hdmi_edid_version`, `picture_format`) the
   panel shows CEC and HDR **on**, while LiveTV treats unset `hdmi_control_keyevent` as **off**, and HDR's real state
   is whatever TvConfig holds. Prism shows the real state: CEC from the Global key with LiveTV's default 0; HDR,
   HDMI 2.0, aspect and 3D from TvConfig reads.
3. **CEC on Android 13.** AOSP's CEC service reports `mIsCecAvailable: false` (dumpsys, today); the two AOSP keys
   VAVA also writes do nothing there (A13 keeps CEC settings in HdmiCecConfig). The useful part is LiveTV's own
   `hdmi_control_keyevent` passthrough. Prism keeps VAVA's three writes (harmless) so behaviour matches.

## Approach

1. **Compat hook, not framework routing.** New target in `hook-livetv.py` (bit 16) in `TurnkeyUiMainActivity.KeyHandler`:
   the `new QuickSetting(this).show()` block becomes `startActivity(new Intent().setClassName("org.prism.projector",
   "org.prism.projector.ImageActivity").putExtra("org.prism.projector.image.start", 2).addFlags(NEW_TASK))`
   inside a try; on any exception the original `QuickSetting` still shows (Prism missing = VAVA's panel). Same
   layer, marker and test style as targets 1/2/4/8 (`tools/tests/test_livetv_hook.py`, `tools/aosp/test-livetv-hook.sh`).
   Why not the framework: `chromaVavaKey` would see MENU before LiveTV's own components (step 1/2 above) and cannot
   know `mIsLiveTVInited`; it would need a top-task check and would steal MENU from LiveTV's other screens.
2. **The panel is a new start screen of `ImageActivity`** (`START_INPUT = 2`), not a new activity: it already runs in
   the `:image` process with the TvConfig door (`HardwareGuard.tvConfigGet/Set`, `ImageValues` allow-lists,
   read-back, log, undo per session), already has VAVA's screen stack (Image Mode opens Image Settings inside it),
   is translucent with no dim, and LiveTV may start it (system uid, as the target-8 hook does). LiveTV only gets
   `onPause` under a translucent window (it hides its own components, keeps the TV session), so the picture keeps
   playing and the source is kept; the same path is already used by the Image/Keystone/Focus hooks.
3. **Stages.** (Decided by the user 2026-12-17: HDMI 2.0 and Aspect ratio really work through TvConfig; 3D and 3D Sync through the TvConfig keys LiveTV's own MTK menu uses; so stage B covers all five writes.) A: read-only build — all rows shown with real values; the five existing screens and CEC (Settings
   only) work; HDR/HDMI 2.0/Aspect/3D/3D Sync are read and shown but not written. B: one write at a time, each with
   undo and a device check: Aspect → HDR (+temperature log) → HDMI 2.0 (on a 4K source) → 3D, 3D Sync (TvConfig keys, decided
   2026-12-17).

## Prism version

Right glass side panel (`Ui.Panel`, the Video menu geometry: 640 px wide, 40 px from top/right), over the playing
picture; title = the input name, sub-line = the CEC device name when there is one (as Inputs/Home show it). Decided by the user 2026-12-17: title = input name + CEC device name.

Rows, VAVA's order (separators only group them; nothing moved). **On an AV input, HDMI 2.0 and CEC Function are hidden** (decided by the user 2026-12-17, not my pick; they mean nothing on composite), leaving 9 rows; on HDMI and no-signal all 11 show:

| Row | Right side | OK / Right | Left/Right on the row |
|---|---|---|---|
| Image Mode | current mode | opens Image Settings (same activity, Back returns here) | — |
| Light source mode | current mode | opens LightActivity start=1 | — |
| Audio Mode | current mode | opens AudioOptionsActivity | — |
| 3D | current format | sub-list (radio): Off, Left and Right, Up and Down, Frame packing, Frame sequential; on choice VAVA's toast text | — |
| 3D Sync Invert | switch | toggles | — |
| HDMI 2.0 | switch (hidden on AV) | toggles; really switches the EDID version through TvConfig `g_fusion_picture__hdmi_edid_version` (+ the Global) | — |
| CEC Function | switch (hidden on AV) | toggles | — |
| HDR | switch | toggles | — |
| Keystone Correction | chevron | opens KeystoneActivity | — |
| Electronic Focus | chevron | opens FocusActivity | — |
| Aspect ratio | current ratio | sub-list (radio): 16:9, 4:3, Zoom 1, Zoom 2, 14:9, Auto; really applies through TvConfig `g_fusion_picture__pictrue_format` | — |

Keys as VAVA: Up/Down move, OK toggles or opens, Back goes up one level then closes. **MENU closes the panel when it is open** (decided by the user 2026-12-17; VAVA does nothing). A row whose write is not
enabled yet (stage A) or whose door is closed is shown as Prism shows a row that cannot be chosen (dimmed). No
descriptions or key hints (VAVA has none here).

## Texts

Reused Prism strings (already in all 10 languages): `image_mode` Image Mode, `light_mode` Light source mode,
`audio_mode` Audio Mode, `image_keystone` Keystone Correction, `image_focus` Electronic Focus, and the mode values
(`image_opt_*`, `light_mode0..2`, `audio_mode_*`).

New strings (VAVA's LiveTV translations where it has them, fixed: Arabic "CEC" row used Persian letters, Chinese
"cec功能" lower case, EN "Frame Of Continuous"):

| key | en | fr | de | es | it | pt | ja | zh-rCN | zh-rTW | ar |
|---|---|---|---|---|---|---|---|---|---|---|
| hdmimenu_3d | 3D | 3D | 3D | 3D | 3D | 3D | 3D | 3D | 3D | 3D |
| hdmimenu_3d_sync | 3D Sync Invert | Inverser sync 3D | 3D-Synchr. umkehren | Inversión de sincronización 3D | Inverti sincronizzazione 3D | Inverter sinc. 3D | 3D同期反転 | 3D 同步反转 | 3D 同步反轉 | عكس التزامن ثلاثي الأبعاد |
| hdmimenu_hdmi20 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 | HDMI 2.0 |
| hdmimenu_cec | CEC Function | Fonction CEC | CEC-Funktion | Función CEC | Funzione CEC | Função CEC | CEC機能 | CEC 功能 | CEC 功能 | وظيفة CEC |
| hdmimenu_hdr | HDR | HDR | HDR | HDR | HDR | HDR | HDR | HDR | HDR | HDR |
| hdmimenu_aspect | Aspect ratio | Rapport d'aspect | Seitenverhältnis | Relación de aspecto | Proporzioni | Relação de aspeto | アスペクト比 | 画面比例 | 畫面比例 | نسبة العرض إلى الارتفاع |
| hdmimenu_off | Off | Désactivé | Aus | Desactivado | Disattivato | Desligado | オフ | 关闭 | 關閉 | إيقاف |
| hdmimenu_3d_lr | Left and Right | Gauche et droite | Links und rechts | Izquierda y derecha | Sinistra e destra | Esquerda e direita | 左右 | 左右 | 左右 | يسار ويمين |
| hdmimenu_3d_ud | Top and Bottom | Haut et bas | Oben und unten | Arriba y abajo | Sopra e sotto | Cima e baixo | 上下 | 上下 | 上下 | أعلى وأسفل |
| hdmimenu_3d_fp | Frame packing | Frame packing | Frame Packing | Frame packing | Frame packing | Frame packing | フレームパッキング | 帧封装 | 影格封裝 | تعبئة الإطارات |
| hdmimenu_3d_fs | Frame sequential | Trames alternées | Bildsequenziell | Secuencial de fotogramas | Sequenziale a fotogrammi | Sequencial de fotogramas | フレームシーケンシャル | 帧序列 | 影格序列 | تسلسل الإطارات |
| hdmimenu_auto | Auto | Automatique | Auto | Automático | Automatico | Automático | 自動 | 自动 | 自動 | تلقائي |
| hdmimenu_zoom1 | Zoom 1 | Zoom 1 | Zoom 1 | Zoom 1 | Zoom 1 | Zoom 1 | ズーム 1 | 缩放 1 | 縮放 1 | تكبير 1 |
| hdmimenu_zoom2 | Zoom 2 | Zoom 2 | Zoom 2 | Zoom 2 | Zoom 2 | Zoom 2 | ズーム 2 | 缩放 2 | 縮放 2 | تكبير 2 |
| hdmimenu_3d_wait | The screen goes black for a moment while 3D switches. Please wait. | L'écran devient noir un instant pendant le changement 3D. Veuillez patienter. | Beim Umschalten des 3D-Modus wird das Bild kurz schwarz. Bitte warten. | La pantalla se queda en negro un momento al cambiar el 3D. Espere, por favor. | Durante il cambio 3D lo schermo resta nero per un momento. Attendi. | O ecrã fica preto por um momento durante a mudança 3D. Aguarde. | 3D の切り替え中、しばらく画面が黒くなります。お待ちください。 | 切换 3D 时会短暂黑屏，请稍候。 | 切換 3D 時會短暫黑屏，請稍候。 | ستظهر شاشة سوداء لفترة قصيرة أثناء تبديل 3D. يرجى الانتظار. |

Ratios 16:9, 4:3, 14:9 are not translated. `hdmimenu_3d_wait` is VAVA's own toast (`three_dimensional_tips`), rewritten, not a new hint.

## Allow-list additions (`core/.../ImageValues.java`)

- TvConfig read: `g_video__vid_hdr`, `g_fusion_picture__hdmi_edid_version`, `g_fusion_picture__pictrue_format`,
  `g_video__screen_mode`, `g_video__vid_3d_mode`, `g_video__vid_3d_lr_switch`.
- Global read: `hdr_enabled`, `hdmi_control_keyevent`, `tv_input_hdmi_edid_version`, `picture_format`,
  `tv_picture_advance_video_3d_mode`. Global write (stage A): `hdmi_control_keyevent`,
  `hdmi_control_auto_wakeup_enabled`, `hdmi_control_auto_device_off_enabled` ∈ {0,1}.
- Stage B, one at a time (3D and 3D Sync through the TvConfig keys `g_video__vid_3d_mode` / `g_video__vid_3d_lr_switch` only, no `setVideoInfoValue` door; the value mapping of the five 3D choices is read from LiveTV's MTK menu first): aspect ∈ {10,8,3,1,9,7}; `g_video__vid_hdr` ∈ {0,1} (+ `hdr_enabled`); EDID ∈ {0,1}
  (+ the Global); 3D ∈ {0,4,5,11,3}, sync ∈ {0,1}. Undo = the session's first read, as today.

## Tests (device, one user at a time, screencap first)

Stage A: MENU on HDMI with a picture → Prism panel, picture keeps playing (screencap + `dumpsys activity`: LiveTV
paused, not stopped); Back closes it and the same source still plays; every "opens" row and Back returns to the panel;
MENU on AV (9 rows: HDMI 2.0 and CEC Function absent) and on no signal (11 rows); MENU pressed again with the panel open closes it; title shows the input name and the CEC device name; CEC switch: Global key flips, LiveTV log shows key passthrough, undo; with Prism
disabled, VAVA's panel still shows (fallback). `hook-livetv.py` unit test: bit 16 present, running twice changes
nothing, VAVA-changed method → exit 1. Stage B per write: value read back, picture change seen by screencap, undo
restores, temperature log for HDR.

Stage A device checks (written 2026-12-18, plan Task 8; **device results pending**, not run yet):
`tools/projector-check.sh stage3 hdmimenu read` (panel, rows, MENU closes, Image Settings and the four children
with Back keeping the focus, held MENU, cold MENU right after switching input, Back → LiveTV; ends with
`InputsHook --ei pick <input found>`) and `stage3 hdmimenu cec` (one flip through the panel, flip back, then the
three CEC keys restored with read-back). `post-install-check.sh` N5 now passes only on ImageActivity + its
`hdmi menu shown` line + LiveTV paused. Host tests: `tools/tests/test_hdmimenu_check.py` (fake adb
`fake-adb-hdmimenu.sh`), `test_post_install_check.py`. The Prism-disabled fallback stays a manual step.

Stage B, Aspect ratio (written 2026-12-18, plan Task 9; **device result pending**, not run yet; which key works —
`g_fusion_picture__pictrue_format` or the fallback `g_video__screen_mode` — is still to be recorded here):
`tools/projector-check.sh stage3 hdmimenu aspect` (start read through `.ImageHook` start 2 after a force-stop; hook
write of 4:3 or 16:9, camera photos, undo; then the panel: Aspect ratio → list, one step, OK writes TvConfig then
`picture_format`, the hook's undo while the list is open; the trap puts `picture_format` and then TvConfig back as
found, with read-back). For the fallback run: `HDMIMENU_ASPECT_KEY=g_video__screen_mode` with a build whose
`HdmiMenu.ASPECT_KEY` is `SCREEN_MODE`.

Stage B, HDR (written 2026-12-18, plan Task 10; **device result pending**, not run yet; temperatures before/after to
be recorded here): `ImageSession.setHdr` writes TvConfig `g_video__vid_hdr` 0/1 first and Global `hdr_enabled` only
after the TvConfig read-back. `tools/projector-check.sh stage3 hdmimenu hdr`: start read through `.ImageHook` start 2
after `am kill` (no write unless TvConfig is 0/1 and `hdr_enabled` unset/0/1); before each write >= 3 AT+Temperature
readings within 15 s, none at the limits; hook toggle, camera photos, a live watch of at most 120 s, undo; then the
panel: OK (other value), a watch of at most 60 s, OK again (start value), the hook's undo with the panel open. While
HDR is changed, any sensor at the watch-fans limits (NtcCw1 68, others 64) or a fan app TEMP_WARNING puts HDR back at
once (undo, then TvConfig and `hdr_enabled` as found, read back) and stops with exit 3. Fix round 1 (review
2026-12-18): the same at-once put-back (exit 3) also covers a reading with a sensor missing or implausible (`?`, -99:
all six must read -19..149 C; before a write such a reading means no write), no reading for 12 s, a rise over 3 C
measured from the reading just before that HDR write (not the stage start; the limit is not widened), adb stuck, and a
hard limit of 150 s from each write. The start photo is taken before the freshness check; no adb screencap or screen
dump runs while HDR is changed (the camera photo runs in the background while the watch keeps checking). Run the stage
only after the input has played for 15-20 min. **Remaining risk:** nothing on the projector puts HDR back by itself, so
a permanent adb loss or a killed script (SIGKILL, host asleep) leaves HDR changed until it is restored by hand with the
printed commands. A test-only self-revert in Prism (an `.ImageHook` TTL that runs the undo unless renewed) would close
this; it adds behaviour to Prism and waits for the user's OK (not built).

Stage B, HDMI 2.0 (written 2026-12-18, plan Task 11; **device result pending**, not run yet: it needs a 4K source on
the playing HDMI input; edid-before / edid-after formats and handshake times to be recorded here):
`ImageSession.setEdid` writes TvConfig `g_fusion_picture__hdmi_edid_version` 0/1 first (1 = 2.0, MediaTek
`ACFG_PIC_HDMI_EDID_2_0`) and Global `tv_input_hdmi_edid_version` only after the TvConfig read-back; it writes nothing
when TvConfig reads 2 (auto) or cannot be read, and the switch is dimmed then. `tools/projector-check.sh stage3 hdmimenu
edid`: SKIP without touching the projector unless `HDMIMENU_EDID_4K_SOURCE=1` (unattended runs never ask); on AV it only
checks the row is hidden. Read-only first (the Global, TvConfig through `.ImageHook` start 2 after `am kill`, `dumpsys
tv_input` state of the playing HDMI input, the signal format from LiveTV's log, kept as edid-before); no write unless
TvConfig is 0/1, the Global unset or equal to it (HdmiBridge mirrors the Global into TvConfig) and the input connected.
Hook toggle, the re-handshake (state 0 again within 15 s), edid-after + camera photo, undo, the handshake, the format
must equal edid-before (else a loud FAIL; MANUAL when LiveTV logs no format line). Then the panel once (OK, OK, the
hook's undo with the panel open). If the input is not back within 30 s after any EDID change: the EDID is put back at
once (undo, TvConfig and the Global as found, read back), `general_last_channel` as found, LiveTV re-tuned with
`InputsActivity --ei showSourceId N` (as `stage3 inputs switch`), loud FAIL, stop. **Open:** where LiveTV logs the
signal format is not confirmed (its MtkLog debug lines are off in the release build); the default pattern
(`HDMIMENU_EDID_FORMAT_RE`) may find nothing, and the format checks are then MANUAL (camera photos and the saved
`dumpsys tv_input`). Fix round 1 (review 2026-12-18): once any EDID write took effect, the end restore re-tunes
LiveTV once (`showSourceId`) unless LiveTV logged edid-before's format after the last EDID change, since the input
state 0 alone does not prove a picture. **Remaining risk:** nothing on the projector puts the EDID back by itself, so
a permanent adb loss or a killed script (SIGKILL, host asleep) leaves the EDID changed, possibly with no picture on
the input, until it is restored by hand with the printed commands (or the HDMI 2.0 switch in the panel).

Stage B, 3D and 3D Sync Invert (written 2026-12-18, plan Task 12; **device result pending**, not run yet; the camera
photos and the temperatures with 3D on to be recorded here): `ImageSession.choose3d(index)` writes TvConfig
`g_video__vid_3d_mode` = `THREE_D_TV[index]` first and Global `tv_picture_advance_video_3d_mode` = `THREE_D_VAVA[index]`
only after the TvConfig read-back (compat HdmiBridge does not mirror this Global; VAVA's PoweronService resets it at
boot); it writes nothing for an index outside the list or when TvConfig is not one of VAVA's five values (MTK's auto,
2D to 3D and the others: the row is dimmed then). On a stored choice the panel shows VAVA's toast (`hdmimenu_3d_wait`).
`set3dSync(on)` writes TvConfig `g_video__vid_3d_lr_switch` 0/1 only, and only while 3D is on and the switch reads
0 or 1 (dimmed otherwise). `tools/projector-check.sh stage3 hdmimenu 3d` needs no 3D source and no glasses (Left and
Right on a 2D picture shows two halves) and runs by default; it only ever chooses Left and Right (never frame packing or
frame sequential), on a connected HDMI input (AV, another source or no signal: SKIP, nothing written), from 3D Off
with 3D Sync 0/1 and the Global unset or one of VAVA's values. 3D may change the light engine's work, so HDR's
temperature rule applies while 3D or 3D Sync is changed (fresh valid six-sensor readings before each write away from
the start; put back at once, exit 3, at the limits cw 68 / others 64, on a fan warning, a bad or missing reading, a
3 C rise, adb stuck or 120 s changed), and screencaps / screen dumps with 3D on run in the background while the
temperatures are checked every half second. Hook part (Left and Right, 3D Sync on, undo), then the panel (the list,
Left and Right with the toast screencap, Back, 3D Sync OK, OK, the list, Off, the hook's undo; about 60-75 s from the
3D write to Off, well under the 120 s limit, which the 3D Sync writes do not re-arm). A 3D change does not re-handshake
HDMI, so "state 0" is not a picture (as for the EDID): after 3D goes back Off, once any 3D write took effect ("failed:
read back" included), LiveTV is re-tuned once (`InputsActivity --ei showSourceId N`) and `general_last_channel` put
back; then the input must read connected within 15 s and the picture mode must equal the start; a camera photo
`3d-end` is compared by hand with `3d-start`. The direct restore writes 3D Sync back while 3D is still on, then 3D Off
(the printed commands too); only the hot path puts 3D Off first (heat first) and then Sync, with 3D Off, to its saved
0/1. **Remaining risk:** nothing on the
projector puts 3D back by itself, so a permanent adb loss or a killed script (SIGKILL, host asleep) leaves 3D on (a
split picture) until it is restored by hand with the printed commands (or the 3D list in the panel).

## Decisions (open questions answered by the user 2026-12-17, by clicking answers in chat)

1. **Rows on AV:** **Decided by the user 2026-12-17: hide HDMI 2.0 and CEC Function on AV** (not my pick, which was all 11 everywhere). Row rules and tests above are updated.
2. **MENU while the panel is open:** **Decided by the user 2026-12-17: closes it** (my pick).
3. **3D / 3D Sync writes:** **Decided by the user 2026-12-17: through the TvConfig keys `g_video__vid_3d_mode` / `g_video__vid_3d_lr_switch`** that LiveTV's own MTK menu uses (my pick); no new JNI door. **Changed 2026-12-22 with the user:** the projector refuses 3D there (code -3), so these two keys go through VAVA's `setVideoInfoValue` (6 and 8) inside `HardwareGuard`, which also keeps the keystone (a 3D change erases it).
4. **HDMI 2.0 and Aspect ratio:** **Decided by the user 2026-12-17: make them really work through TvConfig** (my pick; VAVA's never did).
5. **Panel title:** **Decided by the user 2026-12-17: input name with the CEC device name** (my pick).
6. **Mockup** `build/prism-hdmi-menu/01-hdmi-menu.png`: **approved by the user 2026-12-17** (11 rows, VAVA order).

## Reference facts (from LiveTV's smali, read 2026-12-18; plan Task 1)

Paths are under `build/vsmali/LiveTV/` (decompiled `LiveTV.apk.orig`). Array contents from
`aapt dump --values resources tools/aosp/device/chroma/prebuilt/vava9/LiveTV.apk.orig` (default locale).

### 3D mode (`g_video__vid_3d_mode`)

The TvConfig value is MediaTek's `APP_CFG_3D_MODE_*` enum (`com/mediatek/twoworlds/tv/common/MtkTvConfigTypeBase.smali`
l.803-827): OFF 0, AUTO 1, 2D_2_3D 2, FRAME_SEQ 3, SBS 4, TAB 5, REALD 6, SENSIO 7, LINE_INTERLEAVE 8,
DOT_ALTERNATIVE 9, CHECKERBOARD 10, FRAME_PACKING 11 (l.813), END 12.
LiveTV's MTK menu (`com/mediatek/wwtv/setting/preferences/SettingsPreferenceScreen.smali` l.16010, list built with
`createListPreference`, entry values 0..n-1) shows `array/menu_video_3d_mode_array` (11 entries: OFF, Auto Mode,
2D to 3D, Frame Order, Side by Side, Top and Bottom, RealD, Sensio, Line Interlace, Dot Alt, Checkerboard), so its
list index **is** the enum value. `MenuConfigManager.getDefault` (`setting/util/MenuConfigManager.smali` l.5663,
`g_video__vid_3d_mode` branch) only remaps the shown index when `g_video__vid_3d_nav_auto` is 0 or 1 (the short
arrays `menu_video_3d_mode_array_for_0/_for_1`); the raw TvConfig value stays the enum.

| VAVA row (`array_3d_menu`) | VAVA value (`array_3d_menu_value`, Global + `setVideoInfoValue(6, v)`) | MTK enum name | TvConfig value (`THREE_D_TV`) |
|---|---|---|---|
| Off | 0 | APP_CFG_3D_MODE_OFF | 0 |
| Left And Right | 4 | APP_CFG_3D_MODE_SBS (Side by Side) | 4 |
| Up And Down | 5 | APP_CFG_3D_MODE_TAB (Top and Bottom) | 5 |
| Frame packing | 11 | APP_CFG_3D_MODE_FRAME_PACKING (not in LiveTV's MTK list, but in the enum) | 11 |
| Frame Of Continuous | 3 | APP_CFG_3D_MODE_FRAME_SEQ (MTK label "Frame Order") | 3 |

So `THREE_D_TV = {0, 4, 5, 11, 3}`, the same numbers as VAVA's (VAVA's values are the MTK enum). Ruling (plan
Task 1 step 4): no disagreement, `THREE_D_TV` and `THREE_D_VAVA` are equal.

### 3D Sync Invert (`g_video__vid_3d_lr_switch`)

LiveTV's MTK menu: `SettingsPreferenceScreen.smali` l.16166-16173, a list over `array/menu_video_3d_lrswitch_array`
= {Off, On} (`menu_arrays_Off`, `menu_arrays_On`), entry values = index: **0 = off, 1 = on**. VAVA's panel used
`MtkTvAVMode.get/setVideoInfoValue(8, 0/1)` (`com/smc/gf/quicksettinglib/proxy/SettingProxy.smali` l.92-107, l.538-553).

### HDMI 2.0 (`g_fusion_picture__hdmi_edid_version`)

`MtkTvConfigTypeBase.smali` l.545-549: `ACFG_PIC_HDMI_EDID_1_4 = 0`, `ACFG_PIC_HDMI_EDID_2_0 = 1`,
`ACFG_PIC_HDMI_EDID_AUTO = 2`. So **1 = HDMI 2.0**, 0 = 1.4 (2 = auto, not offered). No LiveTV code reads or writes
this key directly; only VAVA's `quicksettinglib/service/TVService.smali` l.201-203 mirrors Global
`tv_input_hdmi_edid_version` into it (and TVService is not declared in the manifest, see "Dead writes"). VAVA's
switch `QuickSetting$4.smali`: `onOpened` (l.92, switch on) writes Global `tv_input_hdmi_edid_version` = **1**
(l.103-107), `onClosed` (l.43) writes 0 (l.54-58). On = 1 on both sides.

### Aspect ratio (`g_fusion_picture__pictrue_format` / `g_video__screen_mode`)

- `g_fusion_picture__pictrue_format`: only the constant (`MtkTvConfigTypeBase.smali` l.2725) and VAVA's mirror
  `quicksettinglib/service/TVService.smali` l.192-194 (`picture_format` → it). No LiveTV menu reads or writes it;
  its value set is not visible in the code.
- `g_video__screen_mode`: LiveTV's MTK menu uses this one (`setting/preferences/PreferenceData.smali` l.7671-7688,
  `MenuConfigManager.getScreenMode` l.6209, `setValue` l.9831; also `tvcenter/util/CommonIntegration.smali`
  l.9773, l.18011). Its values are the `SCREEN_MODE_*` enum (`MtkTvConfigTypeBase.smali` l.4545-4581) and the
  index of `array/screen_mode_array_us` (map built at `MenuConfigManager.smali` l.~1573): 0 Unknown, 1 Normal,
  2 Letterbox, 3 Zoom (PAN_SCAN), 4 User Defined, 5 Panorama (NON_LINEAR_ZOOM), 6 Dot by Dot, 7 Auto
  (CUSTOM_DEF_0), 8 "4:3" (CUSTOM_DEF_1), 9 "14:9" (CUSTOM_DEF_2), 10 "16:9" (CUSTOM_DEF_3).
- VAVA's `array_scale_menu` / `array_scale_value` (read by `SettingProxy.getImageScalePosition`, l.200-218, Global
  `picture_format`): 16:9 = 10, 4:3 = 8, Zoom 1 = 3, Zoom 2 = 1, 14:9 = 9, Auto = 7. These are exactly the
  `g_video__screen_mode` numbers (16:9 = CUSTOM_DEF_3 10, 4:3 = 8, Zoom = 3, Normal = 1, 14:9 = 9, Auto = 7).

Ruling (plan Task 1 step 4, controller 2026-12-18): LiveTV's MTK menu uses `g_video__screen_mode` and never
`pictrue_format`. Task 9 still tries `g_fusion_picture__pictrue_format` first (spec) with `ASPECT_TV =
{10, 8, 3, 1, 9, 7}`; if the device shows no picture change, it falls back to `g_video__screen_mode` with the
**same** numbers (they are the screen-mode enum).

### HDR (`g_video__vid_hdr`)

LiveTV's MTK menu: `SettingsPreferenceScreen.smali` l.17489-17499, a list over its `hdr` array, value = index.
VAVA's switch `QuickSetting$6.smali`: `onOpened` writes Global `hdr_enabled` 1 and `g_video__vid_hdr` (l.112-123),
`onClosed` 0 (l.54-65).

### CEC Function

`QuickSetting$5.smali`: `onOpened` (l.125) writes `hdmi_control_keyevent`, `hdmi_control_auto_wakeup_enabled`,
`hdmi_control_auto_device_off_enabled` = 1 in that order (l.145-173, `writeSwitchOption`), `onClosed` (l.43) the
same three = 0 (l.63-91).

### The MENU block (`com/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity.smali`)

`.method public KeyHandler(ILandroid/view/KeyEvent;Z)Z` at l.3422, `.registers 22`; `v0` = `p0` (this, l.3427
`move-object/from16 v0, p0`), `v1` = `p2`, `v2` = `p3`, `v5` = keyCode, `v7` = the return value. Lines 3653-3674:

```
    const/16 v8, 0x52

    if-ne v5, v8, :cond_d2

    .line 863
    sget-boolean v6, Lcom/mediatek/wwtv/tvcenter/nav/TurnkeyUiMainActivity;->mIsLiveTVInited:Z

    if-eqz v6, :cond_d1

    .line 864
    new-instance v6, Lcom/smc/gf/quicksettinglib/QuickSetting;

    invoke-direct {v6, v0}, Lcom/smc/gf/quicksettinglib/QuickSetting;-><init>(Landroid/content/Context;)V

    .line 865
    .local v6, "quickSetting":Lcom/smc/gf/quicksettinglib/QuickSetting;
    invoke-virtual {v6}, Lcom/smc/gf/quicksettinglib/QuickSetting;->show()V

    .line 867
    .end local v6    # "quickSetting":Lcom/smc/gf/quicksettinglib/QuickSetting;
    :cond_d1
    return v7
```

So `vQ = v6`, `vC = v0`, `vR = v7`; the label `:cond_d1` (target of the `mIsLiveTVInited` check) sits between
`show()` and `return v7`, which the hook skips as the plan says. The hook's two scratch registers are `v1`, `v2`
(lowest not `v0`/`v6`/`v7`), dead because only `return v7` follows. It is the only `QuickSetting` call site in LiveTV.
