# Prism Toolbox: the old Chroma Toolbox moves into Prism (design, draft)

Date: 2026-12-17. Status: design, **user decisions recorded 2026-12-17** (see "Decisions" at the end of file). Design only: no code yet.

## Why

User decision (2026-12-17): the Chroma Toolbox app (`app/`, `org.vavachroma.toolbox`) leaves the Android 13 image;
what is still useful moves into Prism as a **Toolbox** row of Prism's Settings menu. "You missed the backup key; I
want all useful and meaningful features we have": the USB backup is included, and every other feature that still
means something on our Android 13.

## Sources read

`app/AndroidManifest.xml`, `MainActivity`, `BackupActivity`, `CecStandby`, `LightRestore`, `LocalAdb`,
`assets/chroma-backup.sh`, `assets/chroma-cec-standby.sh`, `assets/restore-layout.txt` (+ the two template blobs),
`README.md`, `docs/README-USB.txt`, `specs/2026-12-14-usb-backup-before-install-design.md`,
`specs/2026-12-14-release-build-design.md`, `specs/2026-12-12-boot-fallback-design.md`,
`specs/2026-12-15-power-standby-rewrite-design.md`, `specs/2026-12-14-projector-settings-rewrite-design.md`,
`tools/aosp/VAVA-A9-FEATURES.md`, `tools/ota/chroma-ota.c`, `prebuilt/chroma-probe.sh`, `chroma-smc.sh`,
`chroma-ota.rc`, `tools/mstar-pack.py` (NEVER list), `tools/make-release-a13.sh`, Prism `MainActivity`, `TopMenu`,
`AboutActivity`, `AboutUpdateActivity`, `OtaHelperRules`, `Ui`, `ImageUi.confirm`.

## The key fact that shapes everything

The old Toolbox was built for **VAVA's Android 9, before our install**. Its main job, the backup, copies
*VAVA's* system (through the A9 firmware's open local ADB, `ro.adb.secure=0`, then `su 0`) and builds from it the
restore file. Once Android 13 is installed, the projector's system partitions hold *our* system: a backup made
from Prism would copy Android 13, not VAVA's Android 9, and its "restore" file would put Android 13 back. So:

- **The Android 9 backup itself cannot move into Prism.** It must keep running on Android 9, from the APK on the
  install stick (`make-release-a13.sh` already ships `chroma-toolbox.apk` in the release zip; README step 4). That
  APK leaves the **image** (`chroma_tv_arm.mk` `ChromaToolbox`, `build.sh` line 17, `apps/ChromaToolbox/`), not the
  **release zip**. `app/` sources stay for it.
- **What moves into Prism is everything the backup is for after the install:** check that the backup on the stick
  is still whole, and prepare the stick for the way back (today a computer step in the README). (A "Remove the key
  copies" row was proposed and dropped: decided by the user 2026-12-17, see "Key material".) All without root: Prism already has all-files access
  (`MANAGE_EXTERNAL_STORAGE`, granted by `chroma-probe.sh booted`), which covers USB sticks.

## 1. Inventory and decision

A9 = meant for VAVA's Android 9 (API 28). "Root" = how it gets privileges.

| # | Toolbox feature | What / how (A9) | Decision on our A13 image | Reason |
|---|---|---|---|---|
| 1 | Menu row 1 "About device: press Build number 7 times" | Opens Settings DeviceInfo (intent + component fallbacks). No privilege. | **Re-implement** inside row "Developer options" | On A13 Prism (privileged, platform-signed) can turn developer options on itself after a confirmation; no 7-tap ritual needed. |
| 2 | Row 2 "Developer options: turn on USB debugging" | Opens Settings development screen. On A9 USB debugging also opened network ADB 5555 without auth. | **Keep, re-implemented** as row "Developer options" | Still useful (animation scales, app debugging). Network ADB is its own row now (A13 release builds have none by default). |
| 3 | Back up to USB (`BackupActivity` + `chroma-backup.sh`, root via LocalAdb + `su 0`) | 4 steps: check stick, copy every partition + build `chroma-backup/MstarUpgrade.bin` (boot, recovery, dtb, vbmeta_a, vendor, system, tvservice + empty data), read back and compare, finish. Status file polled every 1 s. | **Stays on A9** (stick APK). **In Prism: re-implemented as "Android 9 backup"**: Check the backup (read-only, no root), Prepare the return to Android 9 (rename on the stick, undoable). (No "Remove the key copies" row: decided by the user 2026-12-17.) | A backup from A13 would copy A13 (see above). The A13 side needs no root: reading/renaming files on a stick + world-readable `/sys/class/block/*/{size,uevent}` for the layout check. |
| 3a | Backup also copies "every other partition" | `OTHER` = all by-name partitions not in the restore layout (minus userdata, cache) + mmcblk0boot0/1 | **Keep as is** (decided by the user 2026-12-17: keep copying; no change to `chroma-backup.sh`) | Puts `keybin`, `tvcertificate`, `factory_a`, `eeprom_a`, `MBOOT`, `MBOOTBAK`, `MPOOL`, `tvconfig`, `optee`, `demura`, `armfw`, `RTPM`, `cm4`, `frc`, `linux_rootfs_a`, mmcblk0boot0/1 on the stick. Conflicts with the rule "backups never contain keybin/tvcertificate/factory dumps", but the user chose to keep them: the stick is his private property. See "Key material". |
| 4 | Row 3 "Full Android settings" | Opens `Settings.ACTION_SETTINGS` / TvSettings. | **Keep** as row "Android settings" | A13 image has AOSP TvSettings (gsi_tv; `HomeForwarder.fallback` already uses it). It has what Prism's VAVA-style menus don't (apps and permissions, accessibility, accounts). Hidden if nothing answers. |
| 5 | Row 4 Device report (+ save to USB) | Build fields, ADB state, full `getprop`, Settings system/secure/global tables, packages, "interesting" activities; written to `Android/data/<pkg>/files` on each storage. | **Keep, re-implemented** as row "Device report" | Useful for support on both builds. Rewritten with a privacy filter (no serial, MACs, IPs, SSIDs, android_id, device/BT names), written to `chroma-reports/` at the stick root. Test builds add the last boot's logs through a new root verb (below). |
| 6 | Rows 5 and 6 "Interesting / all activities" launcher | Lists every exported activity, keyword filter (factory, engineer, hidden, hdmi…), OK launches it. | **Drop** | Its purpose was to find VAVA's hidden menus on A9 (done). On A13 it would expose VAVA factory/HDCP/engineering screens to anyone: our rules forbid exposing factory/HDCP/calibration functions. Test builds have `adb shell am start`. The report keeps no activity list either. |
| 7 | Row 7 CEC standby watcher (`CecStandby` receiver at boot, `chroma-cec-standby.sh` part 1, started as shell via LocalAdb) | Polls `dumpsys hdmi_control` for a received `<Standby>`, sends `KEYCODE_SLEEP` when HDMI is on screen. Fix for VAVA's emptied `HdmiControlService.standby()`. | **Drop from the Toolbox**; the need moves to the framework/power work | Code already skips itself on API ≥ 29. A13's framework is AOSP's (standby not emptied). Open item: `VAVA-A9-FEATURES.md` says "HDMI-CEC reported as not available (`mIsCecAvailable: false`) — TODO test standby and wake". If CEC standby does not work on A13, the fix belongs in the HDMI-CEC HAL/framework or Prism's power path, not in a user-started watcher. |
| 8 | Custom light restore (`LightRestore` receiver + watcher part 2) | VAVA's `PoweronService` forces `light_model=1` and Standard currents at every power-on; the watcher puts Custom and the level back and sends `AT+SetCurrent=R:…,G:…,B:…,Y:100` via `SmcProjectorManager.setGeneralStrCmd`. | **Drop from the Toolbox; covered by Prism's start-up path** (decided by the user 2026-12-17: "Custom light level should be restored at startup") | `PoweronService` still runs on A13 (power spec: "keeps running from chroma-smc.sh"), so the reset very likely still happens. If a device check shows Custom is lost after power-on, Prism's `HardwareGuard` re-applies it after `PoweronService` with VAVA's preset table only (the same exact strings `LightActivity` already sends; projector-settings spec: "only the exact AT+SetCurrent strings built from VAVA's preset table"). Not a Toolbox switch, never a free current value, never `light current`. Decided: the restore is done in Prism's start-up path (VAVA preset table only). |
| 9 | `LocalAdb` (minimal ADB client to 127.0.0.1:5555, no auth) | How the A9 app got the shell user and root. | **Drop** | A13 release has no network ADB and `ro.adb.secure=1`; Prism must never depend on ADB. Root work goes through init services with doorbell + request file (the `chroma-ota` pattern). |
| 10 | "State" line (developer options, ADB, network ADB + IP) | Read-only line at the bottom of the menu. | **Keep, re-implemented** as the value of rows "Developer options" (On/Off) and "Network debugging" (On · address / Off) | Same information, in Prism's row-value style. |
| 11 | Build line (Android version, API, manufacturer, model, hardware) | Read-only. | **Covered + re-implemented**: About > Device Info has the software version; the rest goes to "System status" | No duplicate of About's device info (name, serial, MACs stay only in About). |
| 12 | Root install (`root/chroma-root.py`, patched services.jar, root watcher) | A9 only, from a computer. | **Drop** (not in the Toolbox anyway) | A9-only; our A13 framework is our own. |
| 13 | Planned A9 feature: build the user's boot image on the projector (`make-release-a13.sh` header: "the Toolbox is to build it on the projector from the user's own boot partition") | Not written yet. | **Stays on A9** (stick APK) | It runs before the install, from VAVA's kernel. Noted so it is not lost with the image's copy. |

### A13-only features worth adding (they fit a Toolbox)

| Feature | Decision | How |
|---|---|---|
| Network debugging (network ADB) | **Add**. Test builds: read-only "On · address:5555" (forced on at every boot by `chroma-probe.sh`, memory: test builds keep network ADB). Release builds: a switch, **off by default**, back off at every restart. | New root verb (below): `chroma-probe.sh netadb on|off`. Prism also sets Global `adb_enabled=1` (WRITE_SECURE_SETTINGS, privileged). Release adbd keeps `ro.adb.secure=1`: a computer must still be accepted on screen (open question: is the accept dialog present on this TV SystemUI?). |
| Developer options | **Add** (see #1/#2) | Prism writes Global `development_settings_enabled=1` after a confirmation, then opens TvSettings' development screen. |
| System status (read-only) | **Add** | Build type (`ro.debuggable`: Test/Release), software version (`ro.build.display.id`), Android version, security patch, Prism version, start-up safety check (boot-failure fallback: `/data/chroma/ota/fallback`, root 0644, already read by About > Software update: `ok` = Ready, any other word = Off). No serial, no MACs. |
| OTA / rollback state | **Covered**: About > Software update (`AboutUpdateActivity` reads `/data/chroma/ota/status` and the fallback flag) | Not duplicated. System status shows only the start-up safety check. |
| Boot logs / fallback logs (test builds) | **Add, inside Device report** (test builds only) | `/data/chroma/a16log` is root-only (0700, `lock_chroma_dir`): needs the new root verb `report`. Release builds keep no such logs (`ro.debuggable=0`). |
| Backup of Android 13 apps/settings | **Not now** | Non-goal of the USB backup spec ("a separate project, later"). |
| Restart into recovery / factory reset / anything MBOOT | **Never** | Our NEVER list. |

### Key material (decided by the user 2026-12-17: keep copying)

`chroma-backup.sh` (A9, step 2) copies `OTHER` = every partition except the restore ones, userdata and cache, plus
the eMMC boot areas. Its own header says "every other partition except user data (bootloader, keys,
calibration), for the record", and the DONE text says "keep it private: it holds the projector's own keys". So
the backup **does contain** `keybin.img`, `tvcertificate.img` (HDCP/DRM keys), `factory_a.img`, `eeprom_a.img`
(calibration), `MBOOT.img`, `MBOOTBAK.img`, `MPOOL.img` (bootloader + env), `tvconfig`, `optee`, `demura`, `armfw`,
`RTPM`, `cm4`, `frc`, `linux_rootfs_a`, `mmcblk0boot0/1`, plus small others (`misc`, `3rd_rw`, ...). The restore
file never needs them (it writes only boot, recovery, dtb, vbmeta_a, vendor, system, tvservice and empty data).

**Decided by the user 2026-12-17: KEEP COPYING.** The A9 backup stays exactly as today, keys included; the stick is
the user's private property. Consequences:

- **No change to `chroma-backup.sh`**; its sha1 lines in `backup-log.txt` stay.
- **The "Remove the key copies" Prism row is dropped**, with its texts (`tb_keys_remove`, `tb_keys_desc`,
  `tb_keys_confirm`, `tb_delete`, `tb_keys_done`, removed from all 10 language tables) and its check.
- The DONE text, README step 4.6 and `docs/README-USB.txt` **keep** the warning that the stick holds the projector's
  own keys and must stay private.
- The standing rule still holds: key material is **never published, never put in an image or a release zip**, and
  no tool of ours copies the backup anywhere (Device report never includes it or its names beyond "present / not
  present"). Only the user's own stick holds it.

### What leaves the image (build side, for the plan)

- `chroma_tv_arm.mk` line 99: drop `ChromaToolbox`; `tools/aosp/build.sh` line 17 (copy of the APK); the folder
  `tools/aosp/device/chroma/apps/ChromaToolbox/`; `test_release_audit.py` line 144 string; the Home design's
  "always left out" list keeps the name (harmless, the package is gone).
- The release zip keeps `chroma-toolbox.apk` (A9 backup). Its menu loses rows 5/6 (activity launcher) on the next
  A9 build (open question 6).
- Old `/data/local/tmp/chroma-*` files do not exist on A13 (the install formats userdata): nothing to clean.

## 2. Root helpers (new verbs, with permission checks)

Prism has no root. Two small new verbs, both in `chroma-probe.sh` (already root, already started by init,
already knows `ro.debuggable`), each started by its own `oneshot`, `disabled` init service on a doorbell property,
exactly like `chroma-ota.rc`:

```
service chroma-netadb-on  /system/bin/sh /system/bin/chroma-probe.sh netadb on    (user root, seclabel u:r:shell:s0)
service chroma-netadb-off /system/bin/sh /system/bin/chroma-probe.sh netadb off
service chroma-report     /system/bin/sh /system/bin/chroma-probe.sh report        (only ro.debuggable=1 acts)
on property:sys.chroma.tool=netadb-on / netadb-off / report  -> start the matching service
```

Checks (same rules as `chroma-ota`'s `take_request`, because SELinux is permissive and any app could ring):

- The property is only a doorbell. The verb acts only if `/data/chroma/tool/REQUEST` exists, is a regular file
  (not a link), owned by **Prism's uid**, mode 0600, one link, ≤ 16 bytes, at most 5 minutes old, and holds exactly
  the verb + `\n`. It is deleted when taken; the property is set back to `idle` at start and at the end.
  `/data/chroma/tool/` is made by `chroma-probe.sh early` (0711 root) with `in/` owned by Prism (0700) for the
  request and `out/` owned by Prism (0700) for results; `lock_chroma_dir` skips it like `ota/`.
- `netadb on`: refuses unless Global `adb_enabled` is 1 (only Settings/privileged apps can write it). Sets
  `service.adb.tcp.port 5555` (never `persist.`), `ctl.restart adbd`. Never touches `ro.adb.secure`, adb keys or
  `/data/misc/adb`. On a test build it does nothing (already on).
- `netadb off`: on a release build, `service.adb.tcp.port` to `-1`/empty and `ctl.restart adbd`; refused on test
  builds (test builds keep network ADB; memory rule).
- `report` (test builds only, `ro.debuggable=1`; release: logs one line and does nothing): copies a fixed allow
  list into `out/report/`, owned by Prism, each file capped: `a16log/<current boot>/{dmesg.txt,logcat.txt}` (last
  4 MB each), the previous boot folder's `dmesg.txt` tail and `prev-*` (pstore/last_kmsg), `probe.log`, `smc.log`,
  `/data/chroma/ota/log` + `log.1`. Never reads `/data/chroma/restore`, `a9data`, `other-*`, `probe/` (adb keys,
  Wi-Fi config), any block device or MPOOL. Writes nothing else.
- Release-build netadb: also reset to off by `chroma-probe.sh early` at every start (nothing persists).

No other new root work: the backup check and the stick preparation are plain file operations Prism already may do.

## 3. The Toolbox screen

### Place

Prism Settings menu (`TopMenu` / `MainActivity`): a **8th row "Toolbox" after About** (positions 0–6 keep equal to
VAVA's `array_main_menu`, so `TopMenu`'s rule stays true for them). New icon `top_ic_toolbox` (a wrench, same chip
style). `TopMenu.SCREENS` gains `"ToolboxActivity"`; the unit test grows to 8 rows. Shown on test and release
builds (open question 2).

### Look

Prism's dark glass right side panel (`Ui.sidePanel`, title "Toolbox"), rows from `Ui.row` (forward chevron on rows
that open a screen, a value on the right where listed), the description box (`Ui.description`) left of the panel
for the focused row, confirmations with the existing centred glass card (`ImageUi.confirm`: question, then the
action pill over Cancel). Long actions (report, backup check) show their progress in the description box area as
one line with a bar (`[#####.....] 42%  1,050 / 2,500 MB`), redrawn in place, keep the screen on. Keys as the other
Settings screens: Up/Down, OK opens or acts, Right as OK on chevron rows, Back closes.

### Rows of "Toolbox", in order

| # | Row | Kind | Behaviour | Builds |
|---|---|---|---|---|
| 1 | Android 9 backup | opens sub-screen | see below | both |
| 2 | Device report | action | No confirmation (writes a new file, changes nothing). Needs a stick: otherwise the "no stick" line. Writes `chroma-reports/chroma-report-YYYYMMDD-HHMMSS.txt` at the root of the first USB stick; on test builds rings `report`, waits up to 20 s, adds the files from `out/report/` into `chroma-reports/<same name>-logs/`. Progress line, then the result line. | both (logs: test only) |
| 3 | System status | opens sub-screen | Info rows only, nothing focusable writes. | both |
| 4 | Android settings | opens Android's screen | `Settings.ACTION_SETTINGS`, then `com.android.tv.settings/.MainSettings`. Row hidden when neither resolves. | both |
| 5 | Developer options | opens Android's screen; value On/Off | Off: confirmation "Turn on Android's developer options?" → writes Global `development_settings_enabled=1`, then opens `Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS` / `com.android.tv.settings/.system.development.DevelopmentActivity`. On: opens it. | both |
| 6 | Network debugging | release: switch; test: info | Release: Off → confirmation → writes `adb_enabled=1`, request file + doorbell `netadb-on`; value becomes "On · 192.168.1.20:5555" once `service.adb.tcp.port` reads 5555 (2 s poll, 10 s limit, else back to Off with the failure line). On → Off at once (no confirmation), doorbell `netadb-off`. Test: value "On · address:5555", OK does nothing. | both |

#### Sub-screen "Android 9 backup"

Side panel titled "Android 9 backup". Reads the first removable volume (`StorageManager`); everything below
reads/writes only `<stick>/chroma-backup/` and `<stick>/MstarUpgrade*.bin`.

| # | Row | Kind | Behaviour |
|---|---|---|---|
| 1 | USB stick | info | Volume label, or "None". Rows 3–5 disabled without a stick. |
| 2 | Backup | info | "Made on <date>" (from `backup-ok.txt` first line), "Unfinished" (only `chroma-backup.tmp/` or no `backup-ok.txt`), "None on this stick". |
| 3 | Check the backup | action | Read-only. (a) `backup-ok.txt` says `android=9`; (b) the layout: Prism ships `restore-layout.txt` (offsets and sizes only, no key data) and compares each restore partition's size with this projector's (`/sys/class/block/mmcblk0p*/uevent` PARTNAME + `size`, world-readable); (c) `MstarUpgrade.bin` size = layout total + footer; footer magic `12345678`, header CRC = layout `hcrc`, data CRC32 recomputed over the whole data area and compared with the footer; (d) each restore partition's sha1 at its offset compared with `backup-log.txt`. Progress line (≈2.5 GB read). Result line. A pass is remembered for this stick (path + size + mtime) until the screen closes. |
| 4 | Prepare the return to Android 9 | action, confirmation | Enabled only after a pass in row 3 and while the stick root holds no restore file yet. Confirmation. Then: if `MstarUpgrade-android13.bin` already exists → refuse (result line, nothing changed); rename root `MstarUpgrade.bin` → `MstarUpgrade-android13.bin` (if present), move `chroma-backup/MstarUpgrade.bin` → root (same volume: a rename, instant). If the second step fails, the first is undone. Result line with the next steps. Never powers off by itself (the user uses Prism's own Turn Off). |
| 5 | Undo the preparation | action | Shown only when the root `MstarUpgrade.bin` is the restore file (its size and footer match the layout). Moves it back into `chroma-backup/`, renames `MstarUpgrade-android13.bin` back. No confirmation (it is the safe direction). |

Description box (focused row 1–2): the backup's purpose in one sentence (text below). "Don't remove the USB stick"
line during row 3.

#### Sub-screen "System status"

Info rows: Build (Test / Release), Software version, Android version, Security update, Prism version, Start-up
safety check (Ready / Off / Unknown). Nothing written.

## 4. Texts

Rules: only what the screen needs; no eShare/WPS; no invented key hints. `%1$s` etc. are filled by code;
addresses, file names and sizes are never translated. "Cancel" reuses each language's existing `str_cancel`
translation (fr Annuler, de Abbrechen, es/pt Cancelar, it **Annulla** (decided by the user 2026-12-17, see the erase spec; VAVA's "Cancella" means "Delete"), ja キャンセル, zh 取消, ar إلغاء). File
`res/values*/strings_toolbox.xml`. Portuguese follows the existing European Portuguese (`projetor`, `ecrã`).

### English (values)

| id | text |
|---|---|
| top_toolbox | Toolbox |
| tb_title | Toolbox |
| tb_row_backup | Android 9 backup |
| tb_row_report | Device report |
| tb_row_status | System status |
| tb_row_android_settings | Android settings |
| tb_row_developer | Developer options |
| tb_row_netadb | Network debugging |
| tb_desc_backup | Check the backup of VAVA's Android 9 on your USB stick, and prepare the stick to go back to it. |
| tb_desc_report | Saves a text file about this projector's software on the USB stick, to help solve a problem. It holds no serial number, address or network name. |
| tb_desc_status | The installed software and the start-up safety check. |
| tb_desc_android_settings | Android's own settings: apps, accessibility, accounts and more. |
| tb_desc_developer | Android's options for app developers. |
| tb_desc_netadb | Lets a computer on your network connect to this projector with ADB. Turns off at every restart. |
| tb_desc_netadb_test | Test build: always on. |
| tb_on | On |
| tb_off | Off |
| tb_on_address | On · %1$s |
| tb_turn_on | Turn on |
| tb_developer_confirm | Turn on Android's developer options? |
| tb_netadb_confirm | While it is on, any computer on your network can ask to control this projector. Turn on network debugging? |
| tb_netadb_failed | Network debugging could not be turned on. |
| tb_open_failed | This screen is not available. |
| tb_no_stick | No USB stick found. Plug one in and try again. |
| tb_write_failed | Could not write to the USB stick. |
| tb_report_writing | Writing the report… |
| tb_report_done | Saved on the USB stick: %1$s |
| tb_backup_stick | USB stick |
| tb_none | None |
| tb_backup | Backup |
| tb_backup_made | Made on %1$s |
| tb_backup_unfinished | Unfinished |
| tb_backup_missing | None on this stick |
| tb_backup_check | Check the backup |
| tb_backup_checking | Checking the backup… Don't remove the USB stick. |
| tb_backup_ok | The backup is complete and matches this projector. |
| tb_backup_bad | The backup is damaged (%1$s). Don't use it to go back to Android 9. |
| tb_backup_other | This backup does not match this projector. Don't use it. |
| tb_prepare | Prepare the return to Android 9 |
| tb_prepare_confirm | The next start from this stick will put VAVA's Android 9 back and erase everything on Android 13: apps, accounts and settings. The Android 13 install file stays on the stick, renamed MstarUpgrade-android13.bin. Prepare the stick? |
| tb_prepare_button | Prepare |
| tb_prepare_done | The stick is ready. Turn the projector off, unplug it for 10 seconds and plug it back in, then hold the projector's power button until the update screen appears. |
| tb_prepare_failed | The stick could not be prepared. Its files are as they were. |
| tb_prepare_exists | The stick already holds MstarUpgrade-android13.bin. Nothing was changed. |
| tb_undo | Undo the preparation |
| tb_undo_done | The stick is as before: the Android 13 install file is back at its root. |
| tb_status_build | Build |
| tb_build_test | Test |
| tb_build_release | Release |
| tb_status_version | Software version |
| tb_status_android | Android version |
| tb_status_patch | Security update |
| tb_status_prism | Prism version |
| tb_status_safety | Start-up safety check |
| tb_safety_ready | Ready |
| tb_unknown | Unknown |

(`tb_safety` "Off" reuses `tb_off`.)

### French (values-fr)

| id | text |
|---|---|
| top_toolbox / tb_title | Boîte à outils |
| tb_row_backup | Sauvegarde Android 9 |
| tb_row_report | Rapport de l'appareil |
| tb_row_status | État du système |
| tb_row_android_settings | Paramètres Android |
| tb_row_developer | Options pour les développeurs |
| tb_row_netadb | Débogage réseau |
| tb_desc_backup | Vérifiez la sauvegarde d'Android 9 de VAVA sur votre clé USB et préparez la clé pour y revenir. |
| tb_desc_report | Enregistre sur la clé USB un fichier texte sur le logiciel de ce projecteur, pour aider à résoudre un problème. Il ne contient ni numéro de série, ni adresse, ni nom de réseau. |
| tb_desc_status | Le logiciel installé et la vérification de sécurité au démarrage. |
| tb_desc_android_settings | Les paramètres d'Android : applications, accessibilité, comptes et plus. |
| tb_desc_developer | Les options d'Android pour les développeurs d'applications. |
| tb_desc_netadb | Permet à un ordinateur de votre réseau de se connecter à ce projecteur avec ADB. Se désactive à chaque redémarrage. |
| tb_desc_netadb_test | Version de test : toujours activé. |
| tb_on / tb_off | Activé / Désactivé |
| tb_on_address | Activé · %1$s |
| tb_turn_on | Activer |
| tb_developer_confirm | Activer les options pour les développeurs d'Android ? |
| tb_netadb_confirm | Tant qu'il est activé, n'importe quel ordinateur de votre réseau peut demander à contrôler ce projecteur. Activer le débogage réseau ? |
| tb_netadb_failed | Le débogage réseau n'a pas pu être activé. |
| tb_open_failed | Cet écran n'est pas disponible. |
| tb_no_stick | Aucune clé USB trouvée. Branchez-en une et réessayez. |
| tb_write_failed | Impossible d'écrire sur la clé USB. |
| tb_report_writing | Écriture du rapport… |
| tb_report_done | Enregistré sur la clé USB : %1$s |
| tb_backup_stick | Clé USB |
| tb_none | Aucune |
| tb_backup | Sauvegarde |
| tb_backup_made | Faite le %1$s |
| tb_backup_unfinished | Inachevée |
| tb_backup_missing | Aucune sur cette clé |
| tb_backup_check | Vérifier la sauvegarde |
| tb_backup_checking | Vérification de la sauvegarde… Ne retirez pas la clé USB. |
| tb_backup_ok | La sauvegarde est complète et correspond à ce projecteur. |
| tb_backup_bad | La sauvegarde est endommagée (%1$s). Ne l'utilisez pas pour revenir à Android 9. |
| tb_backup_other | Cette sauvegarde ne correspond pas à ce projecteur. Ne l'utilisez pas. |
| tb_prepare | Préparer le retour à Android 9 |
| tb_prepare_confirm | Le prochain démarrage depuis cette clé remettra Android 9 de VAVA et effacera tout ce qui est sur Android 13 : applications, comptes et paramètres. Le fichier d'installation d'Android 13 reste sur la clé, renommé MstarUpgrade-android13.bin. Préparer la clé ? |
| tb_prepare_button | Préparer |
| tb_prepare_done | La clé est prête. Éteignez le projecteur, débranchez-le 10 secondes et rebranchez-le, puis maintenez le bouton marche du projecteur jusqu'à ce que l'écran de mise à jour apparaisse. |
| tb_prepare_failed | La clé n'a pas pu être préparée. Ses fichiers sont restés tels quels. |
| tb_prepare_exists | La clé contient déjà MstarUpgrade-android13.bin. Rien n'a été modifié. |
| tb_undo | Annuler la préparation |
| tb_undo_done | La clé est comme avant : le fichier d'installation d'Android 13 est de nouveau à sa racine. |
| tb_status_build | Version |
| tb_build_test / tb_build_release | Test / Publique |
| tb_status_version | Version du logiciel |
| tb_status_android | Version d'Android |
| tb_status_patch | Mise à jour de sécurité |
| tb_status_prism | Version de Prism |
| tb_status_safety | Vérification de sécurité au démarrage |
| tb_safety_ready | Prête |
| tb_unknown | Inconnu |

### German (values-de)

| id | text |
|---|---|
| top_toolbox / tb_title | Werkzeuge |
| tb_row_backup | Android-9-Sicherung |
| tb_row_report | Gerätebericht |
| tb_row_status | Systemstatus |
| tb_row_android_settings | Android-Einstellungen |
| tb_row_developer | Entwickleroptionen |
| tb_row_netadb | Netzwerk-Debugging |
| tb_desc_backup | Prüfen Sie die Sicherung von VAVAs Android 9 auf Ihrem USB-Stick und bereiten Sie den Stick für die Rückkehr dazu vor. |
| tb_desc_report | Speichert eine Textdatei über die Software dieses Projektors auf dem USB-Stick, um bei einem Problem zu helfen. Sie enthält keine Seriennummer, keine Adresse und keinen Netzwerknamen. |
| tb_desc_status | Die installierte Software und die Sicherheitsprüfung beim Start. |
| tb_desc_android_settings | Die Einstellungen von Android: Apps, Bedienungshilfen, Konten und mehr. |
| tb_desc_developer | Die Android-Optionen für App-Entwickler. |
| tb_desc_netadb | Ermöglicht einem Computer in Ihrem Netzwerk, sich per ADB mit diesem Projektor zu verbinden. Schaltet sich bei jedem Neustart aus. |
| tb_desc_netadb_test | Testversion: immer an. |
| tb_on / tb_off | An / Aus |
| tb_on_address | An · %1$s |
| tb_turn_on | Einschalten |
| tb_developer_confirm | Entwickleroptionen von Android einschalten? |
| tb_netadb_confirm | Solange es an ist, kann jeder Computer in Ihrem Netzwerk anfragen, diesen Projektor zu steuern. Netzwerk-Debugging einschalten? |
| tb_netadb_failed | Netzwerk-Debugging konnte nicht eingeschaltet werden. |
| tb_open_failed | Dieser Bildschirm ist nicht verfügbar. |
| tb_no_stick | Kein USB-Stick gefunden. Stecken Sie einen ein und versuchen Sie es erneut. |
| tb_write_failed | Auf den USB-Stick konnte nicht geschrieben werden. |
| tb_report_writing | Bericht wird geschrieben… |
| tb_report_done | Auf dem USB-Stick gespeichert: %1$s |
| tb_backup_stick | USB-Stick |
| tb_none | Keiner |
| tb_backup | Sicherung |
| tb_backup_made | Erstellt am %1$s |
| tb_backup_unfinished | Unvollständig |
| tb_backup_missing | Keine auf diesem Stick |
| tb_backup_check | Sicherung prüfen |
| tb_backup_checking | Sicherung wird geprüft… Ziehen Sie den USB-Stick nicht ab. |
| tb_backup_ok | Die Sicherung ist vollständig und passt zu diesem Projektor. |
| tb_backup_bad | Die Sicherung ist beschädigt (%1$s). Verwenden Sie sie nicht, um zu Android 9 zurückzukehren. |
| tb_backup_other | Diese Sicherung passt nicht zu diesem Projektor. Verwenden Sie sie nicht. |
| tb_prepare | Rückkehr zu Android 9 vorbereiten |
| tb_prepare_confirm | Der nächste Start von diesem Stick stellt VAVAs Android 9 wieder her und löscht alles unter Android 13: Apps, Konten und Einstellungen. Die Installationsdatei von Android 13 bleibt auf dem Stick, umbenannt in MstarUpgrade-android13.bin. Stick vorbereiten? |
| tb_prepare_button | Vorbereiten |
| tb_prepare_done | Der Stick ist bereit. Schalten Sie den Projektor aus, trennen Sie ihn 10 Sekunden vom Strom und schließen Sie ihn wieder an. Halten Sie dann die Ein/Aus-Taste des Projektors gedrückt, bis der Update-Bildschirm erscheint. |
| tb_prepare_failed | Der Stick konnte nicht vorbereitet werden. Seine Dateien sind unverändert. |
| tb_prepare_exists | Der Stick enthält bereits MstarUpgrade-android13.bin. Es wurde nichts geändert. |
| tb_undo | Vorbereitung rückgängig machen |
| tb_undo_done | Der Stick ist wie vorher: Die Installationsdatei von Android 13 liegt wieder im Hauptverzeichnis. |
| tb_status_build | Build |
| tb_build_test / tb_build_release | Test / Veröffentlichung |
| tb_status_version | Softwareversion |
| tb_status_android | Android-Version |
| tb_status_patch | Sicherheitsupdate |
| tb_status_prism | Prism-Version |
| tb_status_safety | Sicherheitsprüfung beim Start |
| tb_safety_ready | Bereit |
| tb_unknown | Unbekannt |

### Spanish (values-es)

| id | text |
|---|---|
| top_toolbox / tb_title | Herramientas |
| tb_row_backup | Copia de Android 9 |
| tb_row_report | Informe del dispositivo |
| tb_row_status | Estado del sistema |
| tb_row_android_settings | Ajustes de Android |
| tb_row_developer | Opciones para desarrolladores |
| tb_row_netadb | Depuración por red |
| tb_desc_backup | Comprueba la copia de seguridad del Android 9 de VAVA en tu memoria USB y prepara la memoria para volver a él. |
| tb_desc_report | Guarda en la memoria USB un archivo de texto sobre el software de este proyector, para ayudar a resolver un problema. No incluye número de serie, dirección ni nombre de red. |
| tb_desc_status | El software instalado y la comprobación de seguridad al arrancar. |
| tb_desc_android_settings | Los ajustes de Android: aplicaciones, accesibilidad, cuentas y más. |
| tb_desc_developer | Las opciones de Android para desarrolladores de aplicaciones. |
| tb_desc_netadb | Permite que un ordenador de tu red se conecte a este proyector con ADB. Se desactiva en cada reinicio. |
| tb_desc_netadb_test | Versión de prueba: siempre activada. |
| tb_on / tb_off | Activada / Desactivada |
| tb_on_address | Activada · %1$s |
| tb_turn_on | Activar |
| tb_developer_confirm | ¿Activar las opciones para desarrolladores de Android? |
| tb_netadb_confirm | Mientras esté activada, cualquier ordenador de tu red puede pedir controlar este proyector. ¿Activar la depuración por red? |
| tb_netadb_failed | No se pudo activar la depuración por red. |
| tb_open_failed | Esta pantalla no está disponible. |
| tb_no_stick | No se ha encontrado ninguna memoria USB. Conecta una y vuelve a intentarlo. |
| tb_write_failed | No se pudo escribir en la memoria USB. |
| tb_report_writing | Escribiendo el informe… |
| tb_report_done | Guardado en la memoria USB: %1$s |
| tb_backup_stick | Memoria USB |
| tb_none | Ninguna |
| tb_backup | Copia de seguridad |
| tb_backup_made | Hecha el %1$s |
| tb_backup_unfinished | Sin terminar |
| tb_backup_missing | Ninguna en esta memoria |
| tb_backup_check | Comprobar la copia |
| tb_backup_checking | Comprobando la copia… No retires la memoria USB. |
| tb_backup_ok | La copia está completa y corresponde a este proyector. |
| tb_backup_bad | La copia está dañada (%1$s). No la uses para volver a Android 9. |
| tb_backup_other | Esta copia no corresponde a este proyector. No la uses. |
| tb_prepare | Preparar la vuelta a Android 9 |
| tb_prepare_confirm | El próximo arranque desde esta memoria restaurará el Android 9 de VAVA y borrará todo lo que hay en Android 13: aplicaciones, cuentas y ajustes. El archivo de instalación de Android 13 se queda en la memoria, con el nombre MstarUpgrade-android13.bin. ¿Preparar la memoria? |
| tb_prepare_button | Preparar |
| tb_prepare_done | La memoria está lista. Apaga el proyector, desenchúfalo 10 segundos y vuelve a enchufarlo; después mantén pulsado el botón de encendido del proyector hasta que aparezca la pantalla de actualización. |
| tb_prepare_failed | No se pudo preparar la memoria. Sus archivos siguen como estaban. |
| tb_prepare_exists | La memoria ya contiene MstarUpgrade-android13.bin. No se ha cambiado nada. |
| tb_undo | Deshacer la preparación |
| tb_undo_done | La memoria está como antes: el archivo de instalación de Android 13 vuelve a estar en su raíz. |
| tb_status_build | Compilación |
| tb_build_test / tb_build_release | Prueba / Pública |
| tb_status_version | Versión del software |
| tb_status_android | Versión de Android |
| tb_status_patch | Actualización de seguridad |
| tb_status_prism | Versión de Prism |
| tb_status_safety | Comprobación de seguridad al arrancar |
| tb_safety_ready | Lista |
| tb_unknown | Desconocido |

### Italian (values-it)

| id | text |
|---|---|
| top_toolbox / tb_title | Strumenti |
| tb_row_backup | Backup di Android 9 |
| tb_row_report | Rapporto del dispositivo |
| tb_row_status | Stato del sistema |
| tb_row_android_settings | Impostazioni Android |
| tb_row_developer | Opzioni sviluppatore |
| tb_row_netadb | Debug di rete |
| tb_desc_backup | Controlla il backup di Android 9 di VAVA sulla chiavetta USB e prepara la chiavetta per tornarci. |
| tb_desc_report | Salva sulla chiavetta USB un file di testo sul software di questo proiettore, per aiutare a risolvere un problema. Non contiene numero di serie, indirizzo né nome di rete. |
| tb_desc_status | Il software installato e il controllo di sicurezza all'avvio. |
| tb_desc_android_settings | Le impostazioni di Android: app, accessibilità, account e altro. |
| tb_desc_developer | Le opzioni di Android per gli sviluppatori di app. |
| tb_desc_netadb | Permette a un computer della tua rete di collegarsi a questo proiettore con ADB. Si disattiva a ogni riavvio. |
| tb_desc_netadb_test | Versione di prova: sempre attivo. |
| tb_on / tb_off | Attivo / Disattivo |
| tb_on_address | Attivo · %1$s |
| tb_turn_on | Attiva |
| tb_developer_confirm | Attivare le opzioni sviluppatore di Android? |
| tb_netadb_confirm | Finché è attivo, qualsiasi computer della tua rete può chiedere di controllare questo proiettore. Attivare il debug di rete? |
| tb_netadb_failed | Non è stato possibile attivare il debug di rete. |
| tb_open_failed | Questa schermata non è disponibile. |
| tb_no_stick | Nessuna chiavetta USB trovata. Inseriscine una e riprova. |
| tb_write_failed | Impossibile scrivere sulla chiavetta USB. |
| tb_report_writing | Scrittura del rapporto… |
| tb_report_done | Salvato sulla chiavetta USB: %1$s |
| tb_backup_stick | Chiavetta USB |
| tb_none | Nessuna |
| tb_backup | Backup |
| tb_backup_made | Fatto il %1$s |
| tb_backup_unfinished | Incompleto |
| tb_backup_missing | Nessuno su questa chiavetta |
| tb_backup_check | Controlla il backup |
| tb_backup_checking | Controllo del backup… Non togliere la chiavetta USB. |
| tb_backup_ok | Il backup è completo e corrisponde a questo proiettore. |
| tb_backup_bad | Il backup è danneggiato (%1$s). Non usarlo per tornare ad Android 9. |
| tb_backup_other | Questo backup non corrisponde a questo proiettore. Non usarlo. |
| tb_prepare | Prepara il ritorno ad Android 9 |
| tb_prepare_confirm | Il prossimo avvio da questa chiavetta rimetterà Android 9 di VAVA e cancellerà tutto ciò che è su Android 13: app, account e impostazioni. Il file di installazione di Android 13 resta sulla chiavetta, rinominato MstarUpgrade-android13.bin. Preparare la chiavetta? |
| tb_prepare_button | Prepara |
| tb_prepare_done | La chiavetta è pronta. Spegni il proiettore, scollegalo per 10 secondi e ricollegalo, poi tieni premuto il tasto di accensione del proiettore finché non appare la schermata di aggiornamento. |
| tb_prepare_failed | Non è stato possibile preparare la chiavetta. I suoi file sono rimasti com'erano. |
| tb_prepare_exists | La chiavetta contiene già MstarUpgrade-android13.bin. Non è stato cambiato nulla. |
| tb_undo | Annulla la preparazione |
| tb_undo_done | La chiavetta è come prima: il file di installazione di Android 13 è di nuovo nella sua radice. |
| tb_status_build | Build |
| tb_build_test / tb_build_release | Prova / Pubblica |
| tb_status_version | Versione del software |
| tb_status_android | Versione di Android |
| tb_status_patch | Aggiornamento di sicurezza |
| tb_status_prism | Versione di Prism |
| tb_status_safety | Controllo di sicurezza all'avvio |
| tb_safety_ready | Pronto |
| tb_unknown | Sconosciuto |

### Portuguese (values-pt, European as the existing files)

| id | text |
|---|---|
| top_toolbox / tb_title | Ferramentas |
| tb_row_backup | Cópia do Android 9 |
| tb_row_report | Relatório do dispositivo |
| tb_row_status | Estado do sistema |
| tb_row_android_settings | Definições do Android |
| tb_row_developer | Opções de programador |
| tb_row_netadb | Depuração por rede |
| tb_desc_backup | Verifique a cópia de segurança do Android 9 da VAVA na sua pen USB e prepare a pen para voltar a ele. |
| tb_desc_report | Guarda na pen USB um ficheiro de texto sobre o software deste projetor, para ajudar a resolver um problema. Não inclui número de série, endereço nem nome de rede. |
| tb_desc_status | O software instalado e a verificação de segurança no arranque. |
| tb_desc_android_settings | As definições do Android: aplicações, acessibilidade, contas e mais. |
| tb_desc_developer | As opções do Android para programadores de aplicações. |
| tb_desc_netadb | Permite que um computador da sua rede se ligue a este projetor com ADB. Desliga-se a cada reinício. |
| tb_desc_netadb_test | Versão de teste: sempre ligada. |
| tb_on / tb_off | Ligada / Desligada |
| tb_on_address | Ligada · %1$s |
| tb_turn_on | Ligar |
| tb_developer_confirm | Ligar as opções de programador do Android? |
| tb_netadb_confirm | Enquanto estiver ligada, qualquer computador da sua rede pode pedir para controlar este projetor. Ligar a depuração por rede? |
| tb_netadb_failed | Não foi possível ligar a depuração por rede. |
| tb_open_failed | Este ecrã não está disponível. |
| tb_no_stick | Nenhuma pen USB encontrada. Ligue uma e tente novamente. |
| tb_write_failed | Não foi possível escrever na pen USB. |
| tb_report_writing | A escrever o relatório… |
| tb_report_done | Guardado na pen USB: %1$s |
| tb_backup_stick | Pen USB |
| tb_none | Nenhuma |
| tb_backup | Cópia de segurança |
| tb_backup_made | Feita a %1$s |
| tb_backup_unfinished | Incompleta |
| tb_backup_missing | Nenhuma nesta pen |
| tb_backup_check | Verificar a cópia |
| tb_backup_checking | A verificar a cópia… Não retire a pen USB. |
| tb_backup_ok | A cópia está completa e corresponde a este projetor. |
| tb_backup_bad | A cópia está danificada (%1$s). Não a use para voltar ao Android 9. |
| tb_backup_other | Esta cópia não corresponde a este projetor. Não a use. |
| tb_prepare | Preparar o regresso ao Android 9 |
| tb_prepare_confirm | O próximo arranque a partir desta pen repõe o Android 9 da VAVA e apaga tudo o que está no Android 13: aplicações, contas e definições. O ficheiro de instalação do Android 13 fica na pen, com o nome MstarUpgrade-android13.bin. Preparar a pen? |
| tb_prepare_button | Preparar |
| tb_prepare_done | A pen está pronta. Desligue o projetor, retire-o da corrente durante 10 segundos e volte a ligá-lo; depois mantenha premido o botão de ligar do projetor até aparecer o ecrã de atualização. |
| tb_prepare_failed | Não foi possível preparar a pen. Os ficheiros ficaram como estavam. |
| tb_prepare_exists | A pen já contém MstarUpgrade-android13.bin. Nada foi alterado. |
| tb_undo | Anular a preparação |
| tb_undo_done | A pen está como antes: o ficheiro de instalação do Android 13 voltou à raiz. |
| tb_status_build | Compilação |
| tb_build_test / tb_build_release | Teste / Pública |
| tb_status_version | Versão do software |
| tb_status_android | Versão do Android |
| tb_status_patch | Atualização de segurança |
| tb_status_prism | Versão do Prism |
| tb_status_safety | Verificação de segurança no arranque |
| tb_safety_ready | Pronta |
| tb_unknown | Desconhecido |

### Japanese (values-ja)

| id | text |
|---|---|
| top_toolbox / tb_title | ツールボックス |
| tb_row_backup | Android 9 のバックアップ |
| tb_row_report | デバイスレポート |
| tb_row_status | システムの状態 |
| tb_row_android_settings | Android の設定 |
| tb_row_developer | 開発者向けオプション |
| tb_row_netadb | ネットワークデバッグ |
| tb_desc_backup | USB メモリーにある VAVA の Android 9 のバックアップを確認し、Android 9 に戻すための準備をします。 |
| tb_desc_report | 問題の解決に役立つよう、このプロジェクターのソフトウェアに関するテキストファイルを USB メモリーに保存します。シリアル番号、アドレス、ネットワーク名は含まれません。 |
| tb_desc_status | インストールされているソフトウェアと起動時の安全チェック。 |
| tb_desc_android_settings | Android 本体の設定：アプリ、ユーザー補助、アカウントなど。 |
| tb_desc_developer | アプリ開発者向けの Android のオプション。 |
| tb_desc_netadb | ネットワーク上のコンピューターから ADB でこのプロジェクターに接続できるようにします。再起動するたびにオフになります。 |
| tb_desc_netadb_test | テストビルド：常にオン。 |
| tb_on / tb_off | オン / オフ |
| tb_on_address | オン · %1$s |
| tb_turn_on | オンにする |
| tb_developer_confirm | Android の開発者向けオプションをオンにしますか？ |
| tb_netadb_confirm | オンの間は、ネットワーク上のどのコンピューターでもこのプロジェクターの操作を要求できます。ネットワークデバッグをオンにしますか？ |
| tb_netadb_failed | ネットワークデバッグをオンにできませんでした。 |
| tb_open_failed | この画面は利用できません。 |
| tb_no_stick | USB メモリーが見つかりません。差し込んでからもう一度お試しください。 |
| tb_write_failed | USB メモリーに書き込めませんでした。 |
| tb_report_writing | レポートを書き込んでいます… |
| tb_report_done | USB メモリーに保存しました：%1$s |
| tb_backup_stick | USB メモリー |
| tb_none | なし |
| tb_backup | バックアップ |
| tb_backup_made | %1$s に作成 |
| tb_backup_unfinished | 未完了 |
| tb_backup_missing | この USB メモリーにはありません |
| tb_backup_check | バックアップを確認 |
| tb_backup_checking | バックアップを確認しています… USB メモリーを抜かないでください。 |
| tb_backup_ok | バックアップは完全で、このプロジェクターと一致しています。 |
| tb_backup_bad | バックアップが壊れています（%1$s）。Android 9 に戻すために使わないでください。 |
| tb_backup_other | このバックアップはこのプロジェクターと一致しません。使わないでください。 |
| tb_prepare | Android 9 に戻す準備 |
| tb_prepare_confirm | 次にこの USB メモリーから起動すると、VAVA の Android 9 に戻り、Android 13 のアプリ、アカウント、設定はすべて消去されます。Android 13 のインストールファイルは MstarUpgrade-android13.bin という名前で USB メモリーに残ります。準備しますか？ |
| tb_prepare_button | 準備する |
| tb_prepare_done | 準備ができました。プロジェクターの電源を切り、電源ケーブルを 10 秒間抜いてから差し直し、アップデート画面が表示されるまでプロジェクターの電源ボタンを押し続けてください。 |
| tb_prepare_failed | USB メモリーを準備できませんでした。ファイルは元のままです。 |
| tb_prepare_exists | USB メモリーにはすでに MstarUpgrade-android13.bin があります。何も変更していません。 |
| tb_undo | 準備を取り消す |
| tb_undo_done | USB メモリーは元に戻りました：Android 13 のインストールファイルが最上位に戻っています。 |
| tb_status_build | ビルド |
| tb_build_test / tb_build_release | テスト / リリース |
| tb_status_version | ソフトウェアのバージョン |
| tb_status_android | Android のバージョン |
| tb_status_patch | セキュリティアップデート |
| tb_status_prism | Prism のバージョン |
| tb_status_safety | 起動時の安全チェック |
| tb_safety_ready | 準備完了 |
| tb_unknown | 不明 |

### Simplified Chinese (values-zh-rCN)

| id | text |
|---|---|
| top_toolbox / tb_title | 工具箱 |
| tb_row_backup | Android 9 备份 |
| tb_row_report | 设备报告 |
| tb_row_status | 系统状态 |
| tb_row_android_settings | Android 设置 |
| tb_row_developer | 开发者选项 |
| tb_row_netadb | 网络调试 |
| tb_desc_backup | 检查 U 盘上 VAVA 的 Android 9 备份，并准备好 U 盘以便恢复到 Android 9。 |
| tb_desc_report | 在 U 盘上保存一个关于本投影仪软件的文本文件，帮助解决问题。其中不含序列号、地址或网络名称。 |
| tb_desc_status | 已安装的软件和启动安全检查。 |
| tb_desc_android_settings | Android 自带的设置：应用、无障碍、帐号等。 |
| tb_desc_developer | 面向应用开发者的 Android 选项。 |
| tb_desc_netadb | 允许您网络中的电脑通过 ADB 连接本投影仪。每次重启后自动关闭。 |
| tb_desc_netadb_test | 测试版：始终开启。 |
| tb_on / tb_off | 开 / 关 |
| tb_on_address | 开 · %1$s |
| tb_turn_on | 开启 |
| tb_developer_confirm | 要开启 Android 的开发者选项吗？ |
| tb_netadb_confirm | 开启期间，您网络中的任何电脑都可以请求控制本投影仪。要开启网络调试吗？ |
| tb_netadb_failed | 无法开启网络调试。 |
| tb_open_failed | 此界面不可用。 |
| tb_no_stick | 未找到 U 盘。请插入 U 盘后重试。 |
| tb_write_failed | 无法写入 U 盘。 |
| tb_report_writing | 正在写入报告… |
| tb_report_done | 已保存到 U 盘：%1$s |
| tb_backup_stick | U 盘 |
| tb_none | 无 |
| tb_backup | 备份 |
| tb_backup_made | 创建于 %1$s |
| tb_backup_unfinished | 未完成 |
| tb_backup_missing | 此 U 盘上没有 |
| tb_backup_check | 检查备份 |
| tb_backup_checking | 正在检查备份… 请勿拔出 U 盘。 |
| tb_backup_ok | 备份完整，且与本投影仪相符。 |
| tb_backup_bad | 备份已损坏（%1$s）。请勿用它恢复到 Android 9。 |
| tb_backup_other | 此备份与本投影仪不符。请勿使用。 |
| tb_prepare | 准备恢复到 Android 9 |
| tb_prepare_confirm | 下次从此 U 盘启动时，将恢复 VAVA 的 Android 9，并清除 Android 13 上的所有内容：应用、帐号和设置。Android 13 安装文件会保留在 U 盘上，并重命名为 MstarUpgrade-android13.bin。要准备 U 盘吗？ |
| tb_prepare_button | 准备 |
| tb_prepare_done | U 盘已准备好。请关闭投影仪，拔下电源 10 秒后重新插上，然后按住投影仪的电源键，直到出现更新界面。 |
| tb_prepare_failed | 无法准备 U 盘。其中的文件保持不变。 |
| tb_prepare_exists | U 盘上已有 MstarUpgrade-android13.bin。未做任何更改。 |
| tb_undo | 撤销准备 |
| tb_undo_done | U 盘已恢复原样：Android 13 安装文件已回到根目录。 |
| tb_status_build | 版本类型 |
| tb_build_test / tb_build_release | 测试版 / 正式版 |
| tb_status_version | 软件版本 |
| tb_status_android | Android 版本 |
| tb_status_patch | 安全更新 |
| tb_status_prism | Prism 版本 |
| tb_status_safety | 启动安全检查 |
| tb_safety_ready | 就绪 |
| tb_unknown | 未知 |

### Traditional Chinese (values-zh-rTW)

| id | text |
|---|---|
| top_toolbox / tb_title | 工具箱 |
| tb_row_backup | Android 9 備份 |
| tb_row_report | 裝置報告 |
| tb_row_status | 系統狀態 |
| tb_row_android_settings | Android 設定 |
| tb_row_developer | 開發人員選項 |
| tb_row_netadb | 網路偵錯 |
| tb_desc_backup | 檢查 USB 隨身碟上 VAVA 的 Android 9 備份，並準備好隨身碟以便還原到 Android 9。 |
| tb_desc_report | 在 USB 隨身碟上儲存一個關於本投影機軟體的文字檔，協助解決問題。其中不含序號、位址或網路名稱。 |
| tb_desc_status | 已安裝的軟體與開機安全檢查。 |
| tb_desc_android_settings | Android 本身的設定：應用程式、無障礙、帳戶等。 |
| tb_desc_developer | 給應用程式開發人員的 Android 選項。 |
| tb_desc_netadb | 讓您網路中的電腦透過 ADB 連線到本投影機。每次重新啟動後會關閉。 |
| tb_desc_netadb_test | 測試版：一律開啟。 |
| tb_on / tb_off | 開啟 / 關閉 |
| tb_on_address | 開啟 · %1$s |
| tb_turn_on | 開啟 |
| tb_developer_confirm | 要開啟 Android 的開發人員選項嗎？ |
| tb_netadb_confirm | 開啟期間，您網路中的任何電腦都能要求控制本投影機。要開啟網路偵錯嗎？ |
| tb_netadb_failed | 無法開啟網路偵錯。 |
| tb_open_failed | 此畫面無法使用。 |
| tb_no_stick | 找不到 USB 隨身碟。請插入隨身碟後再試一次。 |
| tb_write_failed | 無法寫入 USB 隨身碟。 |
| tb_report_writing | 正在寫入報告… |
| tb_report_done | 已儲存到 USB 隨身碟：%1$s |
| tb_backup_stick | USB 隨身碟 |
| tb_none | 無 |
| tb_backup | 備份 |
| tb_backup_made | 建立於 %1$s |
| tb_backup_unfinished | 未完成 |
| tb_backup_missing | 此隨身碟上沒有 |
| tb_backup_check | 檢查備份 |
| tb_backup_checking | 正在檢查備份… 請勿拔除 USB 隨身碟。 |
| tb_backup_ok | 備份完整，且與本投影機相符。 |
| tb_backup_bad | 備份已損壞（%1$s）。請勿用它還原到 Android 9。 |
| tb_backup_other | 此備份與本投影機不符。請勿使用。 |
| tb_prepare | 準備還原到 Android 9 |
| tb_prepare_confirm | 下次從此隨身碟開機時，會還原 VAVA 的 Android 9，並清除 Android 13 上的所有內容：應用程式、帳戶與設定。Android 13 安裝檔會保留在隨身碟上，並重新命名為 MstarUpgrade-android13.bin。要準備隨身碟嗎？ |
| tb_prepare_button | 準備 |
| tb_prepare_done | 隨身碟已準備好。請關閉投影機，拔除電源 10 秒後重新插上，然後按住投影機的電源鍵，直到出現更新畫面。 |
| tb_prepare_failed | 無法準備隨身碟。其中的檔案維持原樣。 |
| tb_prepare_exists | 隨身碟上已有 MstarUpgrade-android13.bin。未做任何變更。 |
| tb_undo | 復原準備 |
| tb_undo_done | 隨身碟已回復原樣：Android 13 安裝檔已回到根目錄。 |
| tb_status_build | 版本類型 |
| tb_build_test / tb_build_release | 測試版 / 正式版 |
| tb_status_version | 軟體版本 |
| tb_status_android | Android 版本 |
| tb_status_patch | 安全性更新 |
| tb_status_prism | Prism 版本 |
| tb_status_safety | 開機安全檢查 |
| tb_safety_ready | 就緒 |
| tb_unknown | 不明 |

### Arabic (values-ar)

| id | text |
|---|---|
| top_toolbox / tb_title | صندوق الأدوات |
| tb_row_backup | نسخة Android 9 الاحتياطية |
| tb_row_report | تقرير الجهاز |
| tb_row_status | حالة النظام |
| tb_row_android_settings | إعدادات Android |
| tb_row_developer | خيارات المطوّرين |
| tb_row_netadb | تصحيح الأخطاء عبر الشبكة |
| tb_desc_backup | تحقّق من النسخة الاحتياطية لنظام Android 9 من VAVA على ذاكرة USB، وجهّز الذاكرة للعودة إليه. |
| tb_desc_report | يحفظ على ذاكرة USB ملفًا نصيًا عن برنامج جهاز العرض هذا للمساعدة في حل مشكلة. لا يتضمن رقمًا تسلسليًا ولا عنوانًا ولا اسم شبكة. |
| tb_desc_status | البرنامج المثبّت وفحص الأمان عند التشغيل. |
| tb_desc_android_settings | إعدادات Android نفسه: التطبيقات وسهولة الاستخدام والحسابات وغير ذلك. |
| tb_desc_developer | خيارات Android لمطوّري التطبيقات. |
| tb_desc_netadb | يسمح لحاسوب على شبكتك بالاتصال بجهاز العرض هذا عبر ADB. يتوقف عند كل إعادة تشغيل. |
| tb_desc_netadb_test | إصدار تجريبي: مفعّل دائمًا. |
| tb_on / tb_off | مفعّل / متوقف |
| tb_on_address | مفعّل · %1$s |
| tb_turn_on | تفعيل |
| tb_developer_confirm | هل تريد تفعيل خيارات المطوّرين في Android؟ |
| tb_netadb_confirm | ما دام مفعّلًا، يمكن لأي حاسوب على شبكتك أن يطلب التحكم بجهاز العرض هذا. هل تريد تفعيل تصحيح الأخطاء عبر الشبكة؟ |
| tb_netadb_failed | تعذّر تفعيل تصحيح الأخطاء عبر الشبكة. |
| tb_open_failed | هذه الشاشة غير متاحة. |
| tb_no_stick | لم يتم العثور على ذاكرة USB. أدخِل واحدة وحاول مرة أخرى. |
| tb_write_failed | تعذّرت الكتابة على ذاكرة USB. |
| tb_report_writing | جارٍ كتابة التقرير… |
| tb_report_done | حُفظ على ذاكرة USB: %1$s |
| tb_backup_stick | ذاكرة USB |
| tb_none | لا شيء |
| tb_backup | النسخة الاحتياطية |
| tb_backup_made | أُنشئت في %1$s |
| tb_backup_unfinished | غير مكتملة |
| tb_backup_missing | لا توجد على هذه الذاكرة |
| tb_backup_check | التحقق من النسخة الاحتياطية |
| tb_backup_checking | جارٍ التحقق من النسخة الاحتياطية… لا تنزع ذاكرة USB. |
| tb_backup_ok | النسخة الاحتياطية كاملة وتطابق جهاز العرض هذا. |
| tb_backup_bad | النسخة الاحتياطية تالفة (%1$s). لا تستخدمها للعودة إلى Android 9. |
| tb_backup_other | هذه النسخة الاحتياطية لا تطابق جهاز العرض هذا. لا تستخدمها. |
| tb_prepare | التحضير للعودة إلى Android 9 |
| tb_prepare_confirm | عند التشغيل التالي من هذه الذاكرة سيُعاد نظام Android 9 من VAVA ويُمسح كل ما على Android 13: التطبيقات والحسابات والإعدادات. يبقى ملف تثبيت Android 13 على الذاكرة باسم MstarUpgrade-android13.bin. هل تريد تجهيز الذاكرة؟ |
| tb_prepare_button | تجهيز |
| tb_prepare_done | الذاكرة جاهزة. أطفئ جهاز العرض وافصله عن الكهرباء 10 ثوانٍ ثم أعد توصيله، ثم اضغط مع الاستمرار على زر تشغيل جهاز العرض حتى تظهر شاشة التحديث. |
| tb_prepare_failed | تعذّر تجهيز الذاكرة. بقيت ملفاتها كما كانت. |
| tb_prepare_exists | تحتوي الذاكرة بالفعل على MstarUpgrade-android13.bin. لم يتغير شيء. |
| tb_undo | التراجع عن التجهيز |
| tb_undo_done | عادت الذاكرة كما كانت: ملف تثبيت Android 13 موجود مجددًا في جذرها. |
| tb_status_build | نوع الإصدار |
| tb_build_test / tb_build_release | تجريبي / نهائي |
| tb_status_version | إصدار البرنامج |
| tb_status_android | إصدار Android |
| tb_status_patch | تحديث الأمان |
| tb_status_prism | إصدار Prism |
| tb_status_safety | فحص الأمان عند التشغيل |
| tb_safety_ready | جاهز |
| tb_unknown | غير معروف |

## 5. Device report content (privacy filter)

Kept: date; build fields (manufacturer, model, device, product, board, hardware, fingerprint, display id, type,
tags, release, SDK, security patch); build type; Prism and VAVA app versions (package list: name, version, system
flag); `getprop` minus every key matching `serial|serialno|mac|wifi.*ssid|bt.*addr|bluetooth.*address|ipaddr|
\.ip$|hostname|imei|cid|ethaddr|androidboot.*(serial|mac)`; Settings system/secure/global minus `android_id`,
`bluetooth_address`, `bluetooth_name`, `device_name`, `eshare_device_name`, `wifi_*ssid*`, any value that looks like
a MAC or an IPv4 address (masked `x.x.x.x`); HardwareGuard's last temperature/fan line; `/data/chroma/ota/status`
and `fallback`; storage totals; "Android 9 backup on the stick: present / absent" (never its file names or sizes
beyond that). Not kept: activity lists (dropped feature), accounts, Wi-Fi networks, logs (release). Test builds
add the helper's log files as separate files next to the report.

## 6. Checks (when built)

Read-only first: the screen opens on both build types, rows and values match; report written to a stick and read
on the Mac (no serial/MAC/IP/SSID: a grep test on the file); backup check against the test stick's real
`chroma-backup` (pass), then against a copy with one byte flipped (fail names the part). Prepare + Undo on a copy
of the stick's files (never the only backup), then on the real stick with the user present. Network debugging on a release build: on, connect, restart, off again. Device-lock and
"one device user" rules apply.

## Decisions (open questions answered by the user 2026-12-17, by clicking answers in chat)

1. A9 backup and key/factory/bootloader partitions: **Decided by the user 2026-12-17: KEEP COPYING.** The A9 backup stays as today, keys included (the stick is the user's private property). No change to `chroma-backup.sh`; the "Remove the key copies" Prism row and its texts are dropped; the README/finish text keeps the warning that the stick holds the projector's keys and must stay private. The rule that key material is never published or put in images still holds.
2. Toolbox row on release builds too: **Decided by the user 2026-12-17: YES**, on all builds (test-only parts stay the logs and the read-only ADB row).
3. Release network-debugging switch: **Decided by the user 2026-12-17: YES**, with the warning confirmation, off by default and off after every restart.
4. Toolbox position: **Decided by the user 2026-12-17: YES**, 8th row after About.
5. "Prepare the return to Android 9" in Prism: **Decided by the user 2026-12-17: YES**, with Undo; README keeps the computer way as a fallback.
6. A9 stick APK: **Decided by the user 2026-12-17: YES**, remove its activity launcher rows (5/6); keep backup, developer steps, report, CEC/light watcher for A9 users.
7. Custom light level: **Decided by the user 2026-12-17: "Custom light level should be restored at startup".** Handled in Prism's start-up path (VAVA preset table only, never `light current`), not a Toolbox row. A device check of whether `PoweronService` really resets it still comes first.
8. CEC standby on A13: not asked, my pick stands (tracked in the HDMI/power work, no Toolbox switch).
9. Release device report without any system log: **Decided by the user 2026-12-17: YES** (logs only on test builds).
10. English name "Toolbox" (fr "Boîte à outils"): not asked, my pick stands.
