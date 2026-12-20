# Remote Pairing Rewrite Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Our own remote-pairing screens in Prism (the pairing overlay and the first-setup "Connect Remote" page) in place of VAVA's, with MediaTek's AutoPair kept as the pairing engine.

**Architecture:** AutoPair (`com.mediatek.autopair`) keeps scanning, bonding and connecting the remote. Two small compat hooks (the same layer as `WizardHook`) hand the screens to Prism: AutoPair starts `org.prism.projector/.RemotePairActivity` where it would have added its own overlay, and the setup wizard's pair page (between Language and Network, VAVA's order) starts `org.prism.projector/.RemoteSetupActivity`. Both Prism screens only listen to broadcasts (AutoPair's `com.smc.action.BT_PAIRING` / `BT_PAIRED`, the system's bond and HID-host state changes); every pairing rule lives in one plain-Java class, `RemotePairSession`, tested on the host. The only thing our code asks of AutoPair is a new scan, on Retry, through a broadcast that the AutoPair hook turns into AutoPair's own scan start.

**Tech Stack:** Java (Prism: AOSP `android_app`, platform certificate, privileged), smali hooks in Python 3 (`tools/aosp/compat/hook-*.py`) with Java helpers in `tools/aosp/compat/src/org/chroma/compat`, JUnit 4.12 (`tools/aosp/test-core.sh`), Python 3 `unittest` (`tools/tests`), the AOSP docker build, adb over Wi-Fi (test builds only), `adb exec-out screencap` for screens (camera only for install/boot/dark screens).

**Spec:** `docs/superpowers/specs/2026-12-15-remote-pairing-rewrite-design.md` (approved, approach A). Research it argues from: `.superpowers/sdd/release-rewrites/remote-pairing-research.md` (section numbers below, e.g. "R 3.5", refer to it).

## Global Constraints

- Exact VAVA look: layout, sizes, colours, fonts and text of VAVA's screens (wizard `fragment_pair.xml` + `PairFragment`, AutoPair `bond_start` + `AutoPairService`, `ConfirmWindow`: side panel 250 dp, `#333333`, rows 60 dp, 13 sp `#CCCCCC`, `right_in`/`right_out`). Only the code is ours. Pictures (`im_start_pair`, `im_pair_success`, `im_pair_failure`, `ic_back`, `ic_menu`) are redrawn as our own vector drawables, never copied or traced from VAVA's files. Strings are VAVA's text, in every locale VAVA ships.
- No hint text, tooltip or key help that VAVA's screens lack.
- Our code (Prism, `AutoPairHook`, `WizardHook`, check scripts) never calls `removeBond`, `cancelBondProcess`, `createBond`, `BluetoothAdapter.disable`, `setScanMode`, `setDiscoverableTimeout`; never writes `persist.bluetooth.autopair` or `Settings.Global autopair_status`; never writes GATT characteristic `0000A002-…` (mouse mode). It never turns Bluetooth on or off.
- Success is shown only after the bond completes **and** the HID host reports CONNECTED for the same device (AutoPair's own success point, R 3.5); `com.smc.action.BT_PAIRED` (sent at ACL connect, ~3 s early) never shows success.
- Retry starts a new AutoPair scan (spec decision; VAVA's Retry starts none). Cancel only closes the window, as VAVA's.
- The remote is the user's only remote, and adb runs over Wi-Fi: automated device checks are read-only or drive our screens through test hooks (fake events); they never send the rescan broadcast and never pair. A real re-pair (Back + Menu 3 s) only with the user at the projector, IR remote ready as fallback.
- If Prism's screen cannot be started (missing, disabled), AutoPair shows its own overlay and the wizard its own page, unchanged: the user is never left without feedback.
- The patched AutoPair reaches the projector only inside a full test build, never through `adb-install-test.sh` (a broken AutoPair means no re-pair).
- Builds and docker steps: one at a time, each in a Terminal tab with a one-line progress bar (percent, redrawn in place, fits `tput cols`). Nothing is built while another build runs.
- Device tests run on test builds with network ADB (shell only, no root); crashes from `dumpsys dropbox --print`, SELinux from logcat `avc:` lines. Screens checked with `adb exec-out screencap -p`.
- Commits: only when the user asks; `-c user.email=nipmarsh@users.noreply.github.com`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

- AutoPair removes the remote's old bond before every re-pair (R 3.4): a `BONDED → NONE` change with no `BONDING` seen in this attempt is not a failure; the screen keeps waiting. Test in Task 2 (`RemotePairSessionTest.oldBondRemovalIsNotFailure`).
- `BT_PAIRED` arrives, then the bond fails: no success is ever shown, the failure view follows. Test in Task 2 (`aclPairedIsNotSuccess`, `bondFailsAfterAclPaired`); on the device in Task 7 (a real `am broadcast -a com.smc.action.BT_PAIRED` to the open overlay changes nothing).
- The stray IR Back 0.6 s after "Remote Connected Successfully!" opens (`hook-bootwizard.py` docstring): ignored for 2 s, so setup does not jump back to Language. Test in Task 2 (`backIgnoredRightAfterSuccess`) and Task 4 step 4 (hook with fake success, then `input keyevent BACK` at once).
- Another Bluetooth device (phone, headset) bonding while a pairing screen is open: ignored, the screen does not change. Test in Task 2 (`otherDeviceIgnored`).
- Bonded but the HID host never connects: failure after AutoPair's 20 s CONNECTTING timer, not a screen stuck on "paired…". Test in Task 2 (`hidTimeoutIsFailure`).

## Decisions taken in this plan (for the user's review)

- The setup page is placed by hooking VAVA's wizard, which is our first-setup flow (`compat/hook-bootwizard.py`, `WizardHook`): its `PairFragment` stays in the wizard's back stack, so Back and the order Language → Connect Remote → Network stay VAVA's; only its view and listener are replaced by our activity.
- The overlay is started by a hook in AutoPair (where AutoPair would add its `TYPE_SYSTEM_ALERT` window) because an app targeting Android 13 cannot receive AutoPair's implicit broadcasts in a manifest receiver; once open, it listens to the broadcasts itself.
- "Pairing…" view: shown from the remote's `BOND_BONDING` (or `BT_PAIRING`), not from the HID state change VAVA used (on A13 that came 0.7 s before success, R 3).

---

## File Structure

```
tools/aosp/device/chroma/apps/Prism/            (P below)
  core/org/prism/projector/core/RemotePairSession.java   pairing rules (plain Java)
  tests/org/prism/projector/core/RemotePairSessionTest.java
  src/org/prism/projector/RemoteUi.java           shared drawing: tip text with key icons, pictures, confirm window
  src/org/prism/projector/RemoteEvents.java       broadcast receiver -> RemotePairSession, rescan request
  src/org/prism/projector/RemotePairActivity.java overlay (AutoPair's bond_start look)
  src/org/prism/projector/RemoteSetupActivity.java setup page (wizard's fragment_pair look)
  res/values*/strings_remote.xml                  VAVA's text, every VAVA locale
  res/drawable/remote_*.xml                       redrawn pictures and key icons
  AndroidManifest.xml                             two activities + two test-hook aliases
tools/aosp/compat/hook-autopair.py                AutoPair smali hooks
tools/aosp/compat/src/org/chroma/compat/AutoPairHook.java
tools/aosp/compat/hook-bootwizard.py              + pair page hooks
tools/aosp/compat/src/org/chroma/compat/WizardHook.java  + remote page
tools/aosp/patch-vava-apks.sh                     runs hook-autopair.py; wizard hook count 3 -> 15
tools/aosp/test-wizard-hook.sh                    + AutoPair, prints "HOOK OK" for both
tools/aosp/dump-vava-res.sh                       aapt2 dumps of VAVA's resources into build/vava-res
tools/tests/test_remote_pairing.py                strings, images, safety rules, hook scripts
tools/projector-check.sh                          + stage3 remote (read-only + hooks), stage3 remote-pair (user present)
```

---

### Task 1: VAVA's text and redrawn pictures

**Files:**
- Create: `tools/aosp/dump-vava-res.sh`, `P/res/values/strings_remote.xml` and one per VAVA locale (`values-ar`, `values-de`, `values-es`, `values-fr`, `values-it`, `values-ja`, `values-pt`, `values-zh-rCN`, `values-zh-rTW`), `P/res/drawable/remote_img_start.xml`, `remote_img_success.xml`, `remote_img_failure.xml`, `remote_ic_back.xml`, `remote_ic_menu.xml`
- Test: `tools/tests/test_remote_pairing.py`

**Interfaces:**
- Produces: `build/vava-res/files/{GFBootWizard,AutoPair}/res/` (VAVA's resources unzipped, for comparison only, git-ignored under `build/`), `build/vava-res/{GFBootWizard,AutoPair}.res.txt` (`aapt2 dump resources`) and `build/vava-res/{GFBootWizard.fragment_pair,AutoPair.bond_start,GFBootWizard.window_confirm}.xml.txt` (`aapt2 dump xmltree`), read by the tests and by Tasks 3–4 for sizes.
- Produces string names: wizard page `remote_setup_title` (`str_connect_remote`), `remote_setup_skip` (`str_skip`), `remote_tip_1/2/3` (`str_pair_tip_1/2/3`), `remote_pairing_tip_1/2/3/4` (`str_pairing_tip_1..4`), `remote_success` (`str_pair_success`), `remote_failed` (`str_pair_failed`), `remote_ok` (`str_pair_ok`), `remote_retry` (`str_pair_retry`), `remote_cancel` (`str_pair_cancel`) — all from GFBootWizard; overlay `remote_overlay_title`, `remote_overlay_tip_1/2/3`, `remote_overlay_success`, `remote_overlay_ok/retry/cancel` and `remote_paired_start/pairing/bonded/end/failed` (`paired_text_*`) — from AutoPair. Drawables `R.drawable.remote_img_start` (123 x 281 dp), `remote_img_success` (298 x 281 dp), `remote_img_failure` (VAVA's size, from the dump), `remote_ic_back`, `remote_ic_menu` (key icons for the tip, drawn at 30 x 25 and 80 x 40 px as VAVA's spans).

- [ ] **Step 1: Write `tools/tests/test_remote_pairing.py` class `VavaText`**

`test_wizard_strings_match` and `test_overlay_strings_match`: parse `build/vava-res/<App>.res.txt` (`resource … string/<name>` then `(<locale>) "<text>"` lines) and every `P/res/values*/strings_remote.xml`; locale map `""→values`, `de-rDE→values-de`, `fr-rFR→values-fr`, `es-rES→values-es`, `it-rIT→values-it`, `ja-rJP→values-ja`, `pt-rPT→values-pt`, `ar→values-ar`, `zh-rCN→values-zh-rCN`, `zh-rTW→values-zh-rTW`; for each name pair above and each VAVA locale, our text equals VAVA's (after Android string unescaping), and no locale VAVA has is missing. `test_no_extra_strings`: `strings_remote.xml` holds only the names listed above. Skips with "run tools/aosp/dump-vava-res.sh first" when `build/vava-res` is missing.

`RedrawnImages.test_vectors_only`: no `.png`, `.jpg`, `.webp`, `.9.png` anywhere under `P/res`; each `remote_*.xml` is a `<vector>` whose `android:width`/`height` equal the sizes listed above. `test_no_vava_bytes`: no file under `P/res` has the same SHA-256 as any file of `build/vava-res/files/<App>/res/` (VAVA's `res/` unzipped by `dump-vava-res.sh`, read by tests only; skip when missing).

- [ ] **Step 2: Write `tools/aosp/dump-vava-res.sh`** (docker, aapt2 from the tree's `out/host/linux-x86/bin` or `prebuilts/sdk/tools`, on `$CHROMA_VENDOR/{GFBootWizard,AutoPair}.apk.orig` or `.apk`; one-line bar as `test-core.sh`; writes the files above). Run it in a Terminal tab only when no build is running.
- [ ] **Step 3: Run `python3 -m unittest tools/tests/test_remote_pairing.py -v`** → FAIL (no `strings_remote.xml`, no drawables).
- [ ] **Step 4: Write the strings from the dumps and draw the five vectors** (look at VAVA's pictures on screen or in the dump, draw our own paths; same sizes and colours, not traced).
- [ ] **Step 5: Run the test → PASS. Commit (when the user asks).**

---

### Task 2: `RemotePairSession`, the pairing rules (host tests)

**Files:**
- Create: `P/core/org/prism/projector/core/RemotePairSession.java`, `P/tests/org/prism/projector/core/RemotePairSessionTest.java`
- Modify: `tools/tests/test_remote_pairing.py` (classes `AutoPairValues`, `SafetyRules`)

**Interfaces:**
- Produces (plain Java, no Android imports):
  - `public enum View { WAITING, PAIRING, SUCCESS, FAILED }`
  - `public static final String[] REMOTE_NAMES = {"PROJECTOR-RCU-B1", "VAVA Remote"}`; `BOND_NONE = 10, BOND_BONDING = 11, BOND_BONDED = 12`; `HID_CONNECTED = 2`; `BOND_TIMEOUT_MS = 20000`, `CONNECT_TIMEOUT_MS = 20000` (AutoPair's BONDING / CONNECTTING timers); `BACK_GUARD_MS = 2000` (WizardHook's); `OVERLAY_SUCCESS_HIDE_MS = 1000` (AutoPair `MSG 3`, `0x3e8`).
  - `RemotePairSession(String knownAddress, long nowMs)` (`knownAddress` null on the setup page; the overlay passes the device AutoPair announced).
  - `static boolean isRemoteName(String name)`; `View view()`; `String address()`.
  - Event inputs, each returning `true` when `view()` changed: `onPairingStarted(long nowMs)` (BT_PAIRING), `onAclPaired(long nowMs)` (BT_PAIRED), `onBondState(String address, String name, int state, int previous, long nowMs)`, `onHidState(String address, int state, long nowMs)`, `tick(long nowMs)`.
  - `boolean retry(long nowMs)`: only from `FAILED`; back to `WAITING`, forgets the attempt; returns `true` = ask AutoPair for a new scan.
  - `boolean ignoreBack(long nowMs)`: `true` within `BACK_GUARD_MS` after `SUCCESS` was entered.
  - `List<String> log()`: one line per accepted event, `"<event> +<ms since start>"`, for the first-pair delay timeline.
- Rules: the session follows the first device that is `knownAddress` or has a remote name; others are ignored. `WAITING` has no timeout. `PAIRING` on `BOND_BONDING` or `onPairingStarted`. `SUCCESS` only when `BOND_BONDED` and then `HID_CONNECTED` were seen for the followed device in this attempt. `FAILED` on `BOND_NONE` with previous `BOND_BONDING`, on `BOND_NONE` after this attempt's `BOND_BONDED`, after `BOND_TIMEOUT_MS` in `BONDING` and after `CONNECT_TIMEOUT_MS` from `BONDED` without `HID_CONNECTED`. `onAclPaired` can move `WAITING → PAIRING`, never further.

- [ ] **Step 1: Write `RemotePairSessionTest`**: `startsWaiting`; `waitingHasNoTimeout` (tick at +10 min → still `WAITING`); `bondingShowsPairing`; `successNeedsBondAndHid` (BONDED alone → `PAIRING`; then HID 2 → `SUCCESS`); `aclPairedIsNotSuccess` (`onAclPaired` → `PAIRING`, never `SUCCESS`); `bondFailsAfterAclPaired` (BT_PAIRED, BONDING, NONE prev BONDING → `FAILED`); `oldBondRemovalIsNotFailure` (`onBondState(remote, "VAVA Remote", 10, 12)` first → `WAITING`, then BONDING/BONDED/HID → `SUCCESS`); `otherDeviceIgnored` ("Pixel 7" BONDING/BONDED/HID → `WAITING`); `knownAddressFollowedWithoutName` (name null, address = knownAddress → followed); `bondTimeoutIsFailure` (BONDING at 0, tick at 20 000 → `FAILED`, at 19 999 → `PAIRING`); `hidTimeoutIsFailure` (BONDED at 0, tick 20 000 → `FAILED`); `retryOnlyFromFailed` (`retry` in `WAITING`/`SUCCESS` → false, unchanged; in `FAILED` → true and `WAITING`); `retryStartsFreshAttempt` (after retry, an old `BONDED` does not count: needs BONDED + HID again); `backIgnoredRightAfterSuccess` (`ignoreBack` true at +600 ms, false at +2001 ms, false before success); `logHasTimeline` (lines in event order with offsets).
- [ ] **Step 2: Add `AutoPairValues` to `test_remote_pairing.py`**: the names equal AutoPair's `supported_device_name` (from `build/vava-res/AutoPair.res.txt`); the two 20 s timers equal the `Timer` values in `build/vsmali/AutoPair/.../AutoPairBluetoothDevice.smali` (`APBD$4..$7` / state entries, R 3.5); 1000 ms equals `0x3e8` at `AutoPairService.smali` line ~1176; 2000 equals `GUARD_MS` in `WizardHook.java`. Skip when the dumps are missing.
- [ ] **Step 3: Add `SafetyRules` to `test_remote_pairing.py`**: over `P/src/**/Remote*.java`, `P/core/**/RemotePair*.java`, `compat/src/org/chroma/compat/{AutoPairHook,WizardHook}.java`, `compat/hook-autopair.py`, `compat/hook-bootwizard.py` (at least one file must exist; missing ones skip), code with comments stripped must not match `removeBond|cancelBondProcess|createBond|\.disable\(|setScanMode|setDiscoverableTimeout|persist\.bluetooth\.autopair|autopair_status|A002|writeCharacteristic|setPairingConfirmation|Settings\.(Global|Secure)\.put` except the one allowed write `gf_language_changed` in `WizardHook.java`; no `Class.forName`/`getDeclaredMethod`/`setAccessible` in Prism's `Remote*` files.
- [ ] **Step 4: Run `tools/aosp/test-core.sh` (Terminal tab, bar) → FAIL (class missing). Implement `RemotePairSession`.**
- [ ] **Step 5: `tools/aosp/test-core.sh` → PASS; `python3 -m unittest tools/tests/test_remote_pairing.py -v` → PASS. Commit (when asked).**

---

### Task 3: The pairing overlay `RemotePairActivity`

**Files:**
- Create: `P/src/org/prism/projector/RemoteUi.java`, `RemoteEvents.java`, `RemotePairActivity.java`
- Modify: `P/AndroidManifest.xml`
- Test: `tools/tests/test_remote_pairing.py` (class `OverlayRules`)

**Interfaces:**
- Consumes: `RemotePairSession` (Task 2), strings and drawables (Task 1), `BluetoothUi.confirmItem(Context, CharSequence)` and the 250 dp `#333333` right panel pieces of `BluetoothUi.pairingLayout` / `slide` (existing).
- Produces:
  - `RemoteUi.tip(Context c, int part1, int part2, int part3): CharSequence` — VAVA's SpannableString with `remote_ic_back` / `remote_ic_menu` as centred image spans (VAVA `CenterImageSpan`, 30 x 25 and 80 x 40 px); `RemoteUi.pairingTip(Context c): CharSequence` (the four `remote_pairing_tip_*` parts, same icons); `RemoteUi.confirmWindow(Activity a, int[] labels, IntConsumer onRow): View` (ConfirmWindow: 250 dp, rows 60 dp, 13 sp `#CCCCCC`, slide in/out).
  - `RemoteEvents(Context c, RemotePairSession s, Runnable onChange)` with `start()` / `stop()`: registers `com.smc.action.BT_PAIRING`, `com.smc.action.BT_PAIRED`, `android.bluetooth.device.action.BOND_STATE_CHANGED`, `android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED`; feeds the session with `SystemClock.elapsedRealtime()`; ticks every 500 ms while not `WAITING`; logs `Prism: remote <event> view=<view>` (addresses masked like the Bluetooth menu's log). `static void requestScan(Context c)`: `sendBroadcast(new Intent("org.chroma.compat.AUTOPAIR_RESCAN").setPackage("com.mediatek.autopair"))`, logs `Prism: remote rescan requested`.
  - Activity `org.prism.projector/.RemotePairActivity`, exported, `android:permission="android.permission.BLUETOOTH_PRIVILEGED"` (AutoPair runs as uid system, which passes every component permission check; ordinary apps cannot start it), `excludeFromRecents`, `launchMode="singleTask"`, translucent full-screen theme; intent extra `android.bluetooth.device.extra.DEVICE` (may be absent).
  - Alias `.RemotePairHook` (exported, `WRITE_SECURE_SETTINGS`, as `.ProjectionHook`): extra `fake` (string, comma list of `pairing,acl,bonding,bonded,hid,none,timeout`) feeds the session instead of Bluetooth; in hook mode Retry logs `remote rescan skipped (test)` and sends nothing.
- Look and behaviour (AutoPair, R 3.6): full screen, `bond_start` layout (sizes from `build/vava-res/AutoPair.bond_start.xml.txt`); `WAITING`: title, `remote_img_start`, `RemoteUi.tip` of `remote_overlay_tip_*`; `PAIRING`: same picture, status line from `remote_paired_*` as AutoPair's `show_paired_info` text; `SUCCESS`: `remote_img_success`, `remote_overlay_success`, ConfirmWindow [Ok]; the overlay closes `OVERLAY_SUCCESS_HIDE_MS` after success or on Ok; `FAILED`: `remote_img_failure`, `remote_paired_failed` text, ConfirmWindow [Retry, Cancel]; Retry → `session.retry` and, if true, `RemoteEvents.requestScan`; Cancel and Back → close.

- [ ] **Step 1: Write `OverlayRules`** in `test_remote_pairing.py`: manifest has `RemotePairActivity` with permission `BLUETOOTH_PRIVILEGED` and `.RemotePairHook` with `WRITE_SECURE_SETTINGS`; `RemotePairActivity.java` reads `fake` only when started through the alias (`getComponent().getClassName()` ends with `RemotePairHook`, the `.ProjectionHook` pattern); the only `sendBroadcast` in `Remote*.java` is in `RemoteEvents.requestScan`, its action is `org.chroma.compat.AUTOPAIR_RESCAN` with `setPackage("com.mediatek.autopair")`, and `requestScan` is called only from the Retry branch (one call site per activity).
- [ ] **Step 2: Run → FAIL.**
- [ ] **Step 3: Implement `RemoteUi`, `RemoteEvents`, `RemotePairActivity`; manifest entries.**
- [ ] **Step 4: Run the Python tests and `tools/aosp/test-core.sh` → PASS. Build Prism (`tools/aosp/build-app.sh Prism`, Terminal tab, bar; only when no other build runs).**
- [ ] **Step 5: Commit (when asked).**

---

### Task 4: The setup page `RemoteSetupActivity`

**Files:**
- Create: `P/src/org/prism/projector/RemoteSetupActivity.java`
- Modify: `P/AndroidManifest.xml`, `tools/tests/test_remote_pairing.py` (class `SetupRules`)

**Interfaces:**
- Consumes: `RemotePairSession`, `RemoteEvents`, `RemoteUi` (Tasks 2–3).
- Produces:
  - Activity `org.prism.projector/.RemoteSetupActivity`, exported **without** a permission: it is started from the wizard's process (GFBootWizard, platform-signed but not uid system, and it requests none of Prism's permissions). This is safe because the page reads no extras (only the `.RemoteSetupHook` alias reads `fake`), changes nothing, and its result goes only to the wizard's package, where a receiver exists only while `WizardHook` waits for it. Comment in the manifest says so. No history, landscape.
  - Result to the wizard: `sendBroadcast(new Intent("org.chroma.compat.REMOTE_SETUP_RESULT").setPackage("com.smc.gf.bootwizard").putExtra("result", "next" | "back"))`, then `finish()`.
  - Alias `.RemoteSetupHook` (exported, `WRITE_SECURE_SETTINGS`): extra `fake` as Task 3; in hook mode no result broadcast and no rescan (logged `(test)`).
- Look and behaviour (wizard, R 2.1): background `#121212`, texts `#F0F0F0`; title `remote_setup_title` 18 sp; `remote_setup_skip` ("Skip 〉", 16 sp) visible and focused at start, DPAD Right focuses it; `WAITING`: `remote_img_start` (123 x 281 dp), tip `RemoteUi.tip(remote_tip_*)` 17 sp, 518 dp wide; `PAIRING`: `RemoteUi.pairingTip`; `SUCCESS`: `remote_img_success`, `remote_success`, ConfirmWindow [Ok] → result `next`; `FAILED`: `remote_img_failure`, `remote_failed`, ConfirmWindow [Retry, Cancel]: Retry → `session.retry` + `requestScan` + waiting view; Cancel → closes the window only, page stays on failure (VAVA). Skip → result `next`. Back → result `back`, except while `session.ignoreBack(now)` (dropped, logged `remote back ignored`). Positions from `build/vava-res/GFBootWizard.fragment_pair.xml.txt`.

- [ ] **Step 1: Write `SetupRules`**: manifest entries and permissions as above (`RemoteSetupActivity` exported without permission and reads no extras outside hook mode); the result broadcast appears once per outcome with `setPackage("com.smc.gf.bootwizard")` and only the two values; `ignoreBack` is checked in the Back path; hook-mode guard as Task 3.
- [ ] **Step 2: Run → FAIL. Step 3: implement; Python tests and `test-core.sh` → PASS; build Prism (Terminal tab, bar).**
- [ ] **Step 4: Stray-Back check on the device (read-only, our app only)**: install with `tools/aosp/adb-install-test.sh` (Prism APK), `am start -n org.prism.projector/.RemoteSetupHook --es fake bonding,bonded,hid`, `input keyevent BACK` within 0.6 s: logcat shows `remote back ignored`, the success window stays (screencap). `input keyevent BACK` after 2.5 s: logcat `remote result back (test)`.
- [ ] **Step 5: Commit (when asked).**

---

### Task 5: AutoPair hands its screens to Prism (`AutoPairHook`)

**Files:**
- Create: `tools/aosp/compat/hook-autopair.py`, `tools/aosp/compat/src/org/chroma/compat/AutoPairHook.java`
- Modify: `tools/aosp/patch-vava-apks.sh` (run the hook for `AutoPair`, fail the build when it reports 0), `tools/aosp/test-wizard-hook.sh` (also decompiles `AutoPair.apk`, runs `hook-autopair.py`, prints `AUTOPAIR HOOK OK`), `tools/tests/test_remote_pairing.py` (class `AutoPairHookScript`)

**Interfaces:**
- Consumes: `RemotePairActivity` and the rescan action (Task 3).
- Produces:
  - `AutoPairHook.handOff(Object service, Object deviceInfo): boolean` — called first in `AutoPairService.showPairingDeviceInfo(DeviceInfo)`; when `org.prism.projector/.RemotePairActivity` resolves (`PackageManager.resolveActivity`, enabled) and the top activity is neither `com.smc.gf.bootwizard` nor `org.prism.projector.RemoteSetupActivity`, starts it (`FLAG_ACTIVITY_NEW_TASK`, extra `BluetoothDevice.EXTRA_DEVICE` from `deviceInfo`), logs `ChromaCompat: autopair UI handed to Prism`, returns `true` (the hook then `return-void`s); otherwise `false` and AutoPair's own overlay runs unchanged.
  - `AutoPairHook.handedOffPaired(Object service): boolean` / `AutoPairHook.handedOffFailed(Object service): boolean` — called first in `showPairedDeviceInfo` / `showPairfailedDeviceInfo` (renamed from the first `handedOff()`, 2026-12-17); `true` while Prism keeps the result of the handed-off attempt (`prismKeeps`: setup's step always, the overlay a success always and a failure while it still shows; those methods then return at once, no overlay window is touched); otherwise AutoPair's window is added first and its own result code runs. A hand-off to setup ends with the result Prism kept, or 5 s after setup's step went while AutoPair waits for a remote (`handOffEnds`; a second result of the same attempt within 30 s is kept too, `duplicateOfKept`).
  - `AutoPairHook.register(Object service)` — called at the end of `AutoPairService.onCreate`: registers a receiver for `org.chroma.compat.AUTOPAIR_RESCAN` with broadcast permission `android.permission.BLUETOOTH_PRIVILEGED`; on receive, if AutoPair's state machine is `WAIT_PAIR`, calls AutoPair's own scan start (the method found in Step 1), logs `ChromaCompat: autopair rescan`; in any other state logs `rescan ignored (<state>)`.
  - `hook-autopair.py SMALI_DIR` prints a bit mask: 1 = UI hand-off (three methods), 2 = rescan receiver; idempotent (a second run changes nothing and prints the same mask); `SystemExit` with a message when a method has an unexpected shape.

- [ ] **Step 1: Read AutoPair's smali** (`build/vsmali/AutoPair/com/mediatek/autopair/`): how `AutoPairService` reaches its `AutoPairBluetoothDevice` (field name), which method or handler message starts a scan (`startScan` line ~3285, `MSG_START_SCAN`), how to read the current `PairState`, and whether `hidePairedDeviceInfo` / `updateDisplay` touch the overlay view without a null check when nothing was added (if they do, `handedOffPaired` / `handedOffFailed` also guard them). Write the findings (file, line, field and method names) as a comment block at the top of `AutoPairHook.java`. The rescan must not go through `setDiscoverableTimeout` / `setScanMode` from our code; if AutoPair's scan start calls them itself (R 3.3, they fail on A13), note it and call the start anyway (AutoPair's own behaviour on every scan). If no scan start can be reached without changing AutoPair's state machine: stop, tell the user, and change Retry to "back to the waiting view" (AutoPair scans all the time anyway).
- [ ] **Step 2: Write `AutoPairHookScript`** in `test_remote_pairing.py`: copies the three AutoPair smali files to a temp dir, runs `hook-autopair.py` → prints `3`; each hooked method starts with the `invoke-static … AutoPairHook;->handOff` / `handedOff` call followed by `if-eqz … return-void`; `onCreate` calls `register` before its `return-void`; second run prints `3` and leaves the files byte-identical. Skips when `build/vsmali/AutoPair` is missing.
- [ ] **Step 3: Run → FAIL. Implement `hook-autopair.py` and `AutoPairHook.java`; add the AutoPair branch to `patch-vava-apks.sh` (as the GFBootWizard branch: `h=$(python3 /compat/hook-autopair.py s_$d) || exit 1`, final check `[ $app != AutoPair ] || [ "$aphook" = 3 ]`).**
- [ ] **Step 4: Run `test_remote_pairing.py` and `SafetyRules` → PASS. Run `tools/aosp/test-wizard-hook.sh` (docker, Terminal tab, bar; only when no build runs) → `AUTOPAIR HOOK OK`.**
- [ ] **Step 5: Commit (when asked).**

---

### Task 6: The setup wizard opens our page (`WizardHook`)

**Files:**
- Modify: `tools/aosp/compat/hook-bootwizard.py`, `tools/aosp/compat/src/org/chroma/compat/WizardHook.java`, `tools/aosp/patch-vava-apks.sh` (expected mask 3 → 15, message lines), `tools/aosp/test-wizard-hook.sh` (`HOOK OK` at 15), `tools/tests/test_remote_pairing.py` (class `WizardHookScript`)

**Interfaces:**
- Consumes: `RemoteSetupActivity` and its result broadcast (Task 4).
- Produces:
  - `WizardHook.remotePage(Object pairFragment): boolean` — called first in `PairFragment.initView()`; when `org.prism.projector/.RemoteSetupActivity` resolves: writes `Settings.Global gf_language_changed = 0` (what VAVA's `initView` does, `PairFragment.smali:563`), registers a one-shot receiver for `org.chroma.compat.REMOTE_SETUP_RESULT`, starts our page, logs `ChromaCompat: setup wizard: remote page handed to Prism`, returns `true` (the hook `return-void`s). Otherwise `false`: VAVA's page runs unchanged.
  - `WizardHook.remoteReplaced(): boolean` — called first in `PairPresent.onAttach()`; `true` while our page is in use (VAVA's listener and its ConfirmWindow never start).
  - On result `next`: on the main thread, the same call VAVA's Ok/Skip make (`PairFragment$1`): `startFragment(new NetworkFragment(), "NETWORK", new String[0])` on the fragment, by reflection through the wizard's class loader. On `back`: `getActivity().onBackPressed()` on the fragment (VAVA's Back from this page, `BaseActivity.onKeyDown`). Receiver unregistered after one result or when the fragment's view is destroyed.
  - `hook-bootwizard.py` mask: 1 confirmation window, 2 Alexa sign-in, 4 `PairFragment.initView`, 8 `PairPresent.onAttach` → 15 over the wizard's dex files.

- [ ] **Step 1: Confirm the calls in the smali**: `startFragment` is `protected varargs (Landroid/support/v4/app/Fragment;Ljava/lang/String;[Ljava/lang/String;)V` on `BaseFragment` (`BaseFragment.smali:328`), `NetworkFragment` has a public no-arg constructor, `PairPresent.onAttach()V` is `protected` (`PairPresent.smali:206`) and is called from `BaseFragment.onViewCreated` (`:259`) and from Retry (`PairFragment$2`). Note them in `WizardHook.java`'s comment.
- [ ] **Step 2: Write `WizardHookScript`**: on temp copies of `PairFragment.smali`, `PairPresent.smali`, `ConfirmWindow.smali`, `TimeZoneFragment.smali` the script prints `15`; `initView` and `onAttach` start with the hook call + `if-eqz … return-void`; second run byte-identical, prints `15`; the old checks for 1 and 2 still hold.
- [ ] **Step 3: Run → FAIL. Implement; update `patch-vava-apks.sh` (`wizhook = 15`, one echo per new hook) and `test-wizard-hook.sh`.**
- [ ] **Step 4: Run the Python tests → PASS. Run `tools/aosp/test-wizard-hook.sh` (docker, Terminal tab, bar, no other build running) → `HOOK OK` and `AUTOPAIR HOOK OK`.**
- [ ] **Step 5: Commit (when asked).**

---

### Task 7: Device check `stage3 remote` (read-only + test hooks)

**Files:**
- Modify: `tools/projector-check.sh` (usage lines, `stage3 remote` in the dispatcher, `stage3_remote` and its table)

**Interfaces:**
- Consumes: `.RemotePairHook`, `.RemoteSetupHook` (Tasks 3–4), Prism installed by `adb-install-test.sh` (AutoPair still VAVA's here).

- [ ] **Step 1: Write `stage3_remote`** (READ-ONLY, the `stage3_bluetooth` pattern): before/after snapshots of `settings get global bluetooth_on`, `getprop persist.bluetooth.autopair`, `settings get global autopair_status`, the bonded devices and HID state from `dumpsys bluetooth_manager`, `dumpsys input | grep -c "VAVA Remote"`, `pidof com.mediatek.autopair`; then through the hooks only: overlay with `fake` = `` (waiting), `bonding`, `bonding,bonded,hid` (success, closes after 1 s), `bonding,none` (failure); setup page with the same four; one `adb exec-out screencap -p` per view into `$O`; while the overlay waits, a real `am broadcast -a com.smc.action.BT_PAIRED` must leave `view=PAIRING` at most (never `SUCCESS`); each screen closed with Back. Table rows: AutoPair alive; remote bonded and HID connected (before and after); all snapshots identical before/after; each view logged as expected; no `Prism *: remote rescan requested` line (only `(test)`); no new dropbox crash for `org.prism.projector`; no `avc:` lines naming it. Exit 0 only when nothing FAILs. Never sends `AUTOPAIR_RESCAN`.
- [ ] **Step 2: Run it before installing the new Prism → FAIL (hooks missing).**
- [ ] **Step 3: Install Prism (`tools/aosp/adb-install-test.sh`, Terminal tab, bar), run `tools/projector-check.sh stage3 remote` → PASS.**
- [ ] **Step 4: Compare the screencaps with VAVA's look** (sizes and positions from the `build/vava-res` layout dumps; VAVA's overlay screencaps from Task 8 Step 2 when they exist); fix differences in `RemoteUi`/activities, rebuild, re-run.
- [ ] **Step 5: Commit (when asked).**

---

### Task 8: Device check `stage3 remote-pair` (user present) and VAVA's reference

**Files:**
- Modify: `tools/projector-check.sh` (`stage3 remote-pair`), the design's "Checks" section (results)

- [ ] **Step 1: Write `stage3_remote_pair`**: refuses to start unless the user answers `yes` to "You are at the projector with the remote, IR works"; prints the recovery line (hold Back + Menu 3 s again; IR keys keep working) before starting; clears logcat; asks the user to press Enter at the moment they start holding Back + Menu (t0); collects 90 s of logcat (`AutoPair`, `Prism`, `ChromaCompat`, `BluetoothBondStateMachine`, `BluetoothHidHost`, `ActivityTaskManager`) and a screencap each second; prints the timeline: t0 → first AutoPair scan hit → bond start → BONDED → HID CONNECTED → screen success (ours or VAVA's), and a table: remote bonded + HID connected at the end, `bluetooth_on`/`persist.bluetooth.autopair`/`autopair_status` unchanged, with Prism's hook: overlay shown by Prism (`autopair UI handed to Prism`), no AutoPair overlay window (`dumpsys window | grep -c com.mediatek.autopair` = 0 during the attempt), success line after BONDED and HID. Sends nothing to Bluetooth itself.
- [ ] **Step 2: With the user at the projector, on the current build (VAVA's AutoPair overlay): run `stage3 remote-pair`** — VAVA's reference screencaps for Task 7 Step 4 and the first-pair delay timeline (R 13 question 2). Write the timeline into the design's Checks section.
- [ ] **Step 3: Commit (when asked).**

---

### Task 9: Full test build, real re-pair and first setup (stage 5)

**Files:**
- Modify: the design's Checks section (date, build, results)

- [ ] **Step 1: `tools/aosp/patch-vava-apks.sh`, then the full test build (`tools/aosp/build.sh`)**, each in a Terminal tab with its bar, only when no other build runs; the user installs it with the power button.
- [ ] **Step 2: `tools/projector-check.sh stage3 remote` → PASS on the full build** (now with the hooked AutoPair: add the row "rescan receiver registered" from `dumpsys activity broadcasts | grep org.chroma.compat.AUTOPAIR_RESCAN`).
- [ ] **Step 3: With the user present: `stage3 remote-pair`** → PASS (Prism's overlay, success after bond + HID, remote works after). Then, only if a failure can be produced safely with the user's agreement (e.g. the remote's keys released as soon as "pairing" shows, or the remote's battery taken out during the bond), one failure + Retry: our failure view shows; the user presses Retry (log `remote rescan requested`, then `ChromaCompat: autopair rescan`) and pairs again; the remote must work at the end. If no safe way exists, Retry stays covered by the host and hook tests only, and the Checks section says so. Compare the timeline with Task 8's.
- [ ] **Step 4: First setup by the user** (fresh install of the test build): Language → our Connect Remote page → pairs (or Skip) → VAVA's Network page; Back from Network returns to our page; Back from our page returns to Language. Screencaps of each page; logcat `setup wizard: remote page handed to Prism`.
- [ ] **Step 5: Write the results into the design's Checks section; commit (when asked).** Release builds get the hooks only after this task.
