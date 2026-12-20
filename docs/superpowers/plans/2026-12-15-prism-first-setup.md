# Prism First Setup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prism gets its own first-setup wizard, `SetupActivity`, which replaces VAVA's GFBootWizard
(`com.smc.gf.bootwizard`) with Prism's look: language, remote, network, screen adjustment, time, Alexa, done.

**Architecture:**
- The rules are plain Java in Prism `core/` with host JUnit tests: step order and resume, the "setup done" marker,
  the crash guard, the Wi-Fi password rule, the full time-zone list, the Complete writes.
- One activity, `SetupActivity`, shows the steps as views swapped in place (Back = previous step). It reuses
  Prism's `Ui`/`HomeUi` look, `SettingsStore`, the language and time code of `GeneralActivity`, the Wi-Fi/IP
  sessions of the Network screens (non-UI parts moved into small shared classes), and starts `FocusActivity` /
  `KeystoneActivity` as they are.
- The boot side: GFBootWizard leaves the image; `chroma-probe.sh` enables or disables `SetupActivity` from the marker.

**Tech Stack:** Java (AOSP `android_app` Prism: `platform_apis`, platform certificate, privileged); JUnit 4.12 through
`tools/aosp/test-core.sh`; AOSP docker build (`tools/aosp/build-app.sh`); adb (network ADB); `adb screencap` with a
Prism screen on top; the camera (`tools/screen-photo.sh`) only for boot screens.

**Spec:** `docs/superpowers/specs/2026-12-15-prism-first-setup-design.md` (approved 2026-12-15; look =
`build/prism-setup/01-language.png` … `12-done.png`, HTML in the same folder, shared `setup.css`). Research:
`.superpowers/sdd/release-rewrites/first-setup-research.md`.

**Status:** approved by the user 2026-12-15 ("Everything is fine"); execution subagent-driven.

**Order:** after Prism Home (its plan `docs/superpowers/plans/2026-12-15-prism-home.md`) is complete; this plan uses
`HomeActivity`, `HomeChoice` and Home's interface screen.

## Global Constraints

- **Look:** the mockups as drawn, at 1080p px, with Prism's existing constants (`Ui`, `HomeUi`: background
  `#0A0A0D` + two glows, glass tiles, white 3 px focus ring + scale 1.06, Inter). States not drawn (pairing failed,
  connecting, connect failed, Wi-Fi off, empty list) follow the nearest drawn screen.
- **Texts:** VAVA's wizard texts as Prism already translates them, plus only these new ones: "Hold Back and Menu
  together for 3 seconds.", "Check that the centre and corners of the picture are sharp.", Ethernet, Not connected,
  IP Settings, DHCP, Static, 24-hour clock, Sign in to Alexa, Sign in, Not now, You're all set, Continue, Turn on
  Wi-Fi, Next, Connected. In all 10 folders (values, ar, de, es, fr, it, ja, pt, zh-rCN, zh-rTW). No other hint or
  key-help text. Never mention eShare or WPS.
- **Settings keys (exact):**
  - ours: Global `prism_setup_done` (1 = done), Global `prism_setup_step` (step name, below), Global
    `prism_setup_starts`, Global `prism_setup_version`, Global `prism_setup_locale` (1 while a language change
    recreates the activity);
  - VAVA's, written as VAVA does: Global `general_language` (tag), Global `general_time_format` (1 = 24 h, 0 = 12 h),
    System `time_12_24` ("24"/"12");
  - Complete, in this order, each in its own try/catch: system time zone (`AlarmManager.setTimeZone`), MtkTv
    `g_time__dt_sync_with_ts` = 0, Global `device_provisioned` = 1, Secure `user_setup_complete` = 1, Secure
    `tv_user_setup_complete` = 1, Global `general_last_channel` = 0, Global `prism_setup_done` = 1.
- **Steps (names stored in `prism_setup_step`):** `language`, `remote`, `network`, `picture`, `time`, `alexa`,
  `done`. Sub-screens (password, saved network, details, IP) belong to `network` and are not stored.
- **Manifest:** `.SetupActivity`: MAIN + HOME + DEFAULT + SETUP_WIZARD, priority 3, `android:enabled="false"`,
  `exported="true"`, singleTask, excludeFromRecents, theme `Home`. Test alias `.SetupHook` (target `.SetupActivity`,
  exported, permission `android.permission.WRITE_SECURE_SETTINGS`, as `.BootInputHook`): with boolean extra
  `dry_run=true` every Complete write and the self-disable are logged (`setup dry ...`) instead of done, and
  `prism_setup_*` are not touched.
- **Languages (tiles, this order):** `en-US`, `zh-TW`, `zh-CN`, `de-DE`, `fr-FR`, `it-IT`, `ar-EG`, `es-ES`,
  `ja-JP`, `pt-PT`; a tag missing from `LocalePicker.getAllAssetLocales` is left out; 5 columns.
- **Locale call:** the same `LocalePicker.updateLocale` path `GeneralActivity` uses.
- **Remote:** listen only (`com.smc.action.BT_PAIRING`, `com.smc.action.BT_PAIRED`,
  `android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED`, `android.bluetooth.device.action.BOND_STATE_CHANGED`);
  no scan, no unpair, Bluetooth never turned off.
- **Network:** scan every 5000 ms while the step shows; only networks with signal level > 0; Wi-Fi PSK password
  8..63 characters or 64 hex digits (Confirm disabled otherwise); WEP as VAVA (5/13/16/29 characters or
  10/26/32/58 hex digits); static IP prefix from the entered mask; auto-advance 1500 ms after a connection made while
  the step is open; "connected" = link up with an IPv4 address; **never log a password**.
- **Alexa:** shown only when an activity resolves `com.zeasn.avscore.action.AVS_LOGIN` (today
  `com.zeasn.avsself`); started with NEW_TASK.
- **MtkTv:** the `g_time__dt_sync_with_ts` write goes through the TvConfig path the Image screen uses (its own
  `:image` process); requested fire-and-forget (result logged in `:image`); failure is logged and skipped.
- **Hardware rules:** nothing here touches light, power, keys, factory or calibration. Device tests: no factory reset,
  no unpairing, Bluetooth stays on, never forget the projector's own Wi-Fi network, Focus/Keystone opened and left
  with Back only (no motor steps), end with LiveTV on top playing HDMI 1.
- **Keys:** Back = previous step (none on Language); in grids and lists LEFT/RIGHT wrap to the next/previous row
  like Prism Home.
- **Test alias** is permission-gated like `.BootInputHook` (the spec said "disabled in release builds"; release
  builds have no ADB, so nothing can hold that permission there: same protection, one pattern).
- **Commits** only when the user asks.

## Review Focus

1. **Power cut in the middle of setup:** the next boot resumes at the saved step, not at Language. Pinned by
   `SetupFlowTest.resumesAtSavedStep` (Task 1).
2. **Language change recreates the activity:** it resumes on `remote` and is not counted as a failed start. Pinned
   by `SetupStartGuardTest.localeRecreateIsNotAFailure` (Task 1).
3. **A projector already set up gets the new Prism (update keeping /data):** setup never shows. Pinned by
   `SetupDoneTest.existingOwnerIsDone` (Task 1) and the boot-probe device check (Task 6).
4. **WPA password of 6 or 7 characters:** Confirm stays disabled instead of silently failing. Pinned by
   `WifiKeyTest.pskNeedsEight` (Task 1).
5. **The MtkTv call hangs or crashes:** Complete still finishes. Pinned by `SetupFinishTest.failedWriteDoesNotStopTheRest`
   (Task 1) and the Task 5 device check with the TvConfig path made to fail (`setup mtk skipped` in logcat).

---

### Task 1: Core rules

**Files:**
- Create in `apps/Prism/core/org/prism/projector/core/`: `SetupFlow.java`, `SetupDone.java`,
  `SetupStartGuard.java`, `WifiKey.java`, `SetupZones.java`, `SetupFinish.java`.
- Test in `apps/Prism/tests/org/prism/projector/core/`: `SetupFlowTest`, `SetupDoneTest`, `SetupStartGuardTest`,
  `WifiKeyTest`, `SetupZonesTest`, `SetupFinishTest`.

**Interfaces:**
- Consumes: `GeneralStore` (`get`/`put`, tables `GLOBAL`, `SYSTEM`; add `SECURE = "secure"` if missing and support it
  in `SettingsStore`).
- Produces:
  - `SetupFlow`: `enum Step { LANGUAGE, REMOTE, NETWORK, PICTURE, TIME, ALEXA, DONE }`;
    `SetupFlow(GeneralStore store, boolean alexaAvailable)`; `Step start()` (saved step, else LANGUAGE);
    `Step next(Step from)` (skips ALEXA when not available) and saves it; `Step previous(Step from)` (null on
    LANGUAGE); `static String name(Step)` = lower-case names of Global Constraints.
  - `SetupDone`: `static boolean isDone(GeneralStore)`; `static boolean existingOwner(GeneralStore)` (true when
    `prism_setup_done` and `prism_setup_step` are unset and `general_language` is set); `static void markDone(GeneralStore)`.
  - `SetupStartGuard(GeneralStore)`: `started(int versionCode)`, `drawn()`, `boolean failing(int versionCode)`,
    `localeChanging()` (sets `prism_setup_locale`=1; the next `started` does not count and clears it). Same rules
    as `HomeStartGuard`, keys `prism_setup_starts` / `prism_setup_version`.
  - `WifiKey`: `static boolean valid(int security, String password)` (security values as
    `NetworkWifiSession.security`).
  - `SetupZones`: `static List<Group> groups(List<String> ids, ZoneOffsets offsets)` where
    `interface ZoneOffsets { int offsetMillis(String id); }` and `Group { int offsetMillis; List<String> ids; }`,
    sorted by offset then id; `static int indexOfGroup(List<Group>, String id)`.
  - `SetupFinish`: `interface Writes` with one method per Complete write (Global Constraints order), each returning
    boolean; `static List<String> run(Writes w, String zoneId)` returns the names of the writes that failed (a
    throwing write counts as failed) and always runs them all, in order.

- [ ] **Step 1: Write the failing tests.**
  - `SetupFlowTest`: `startsAtLanguageWhenNothingSaved`; `resumesAtSavedStep` (store `prism_setup_step`=`network`
    → `start()` == NETWORK); `nextSavesTheStep`; `alexaSkippedWhenUnavailable` (`next(TIME)` == DONE);
    `previousOfLanguageIsNull`; `unknownSavedNameStartsAtLanguage`.
  - `SetupDoneTest`: `doneWhenMarkerIsOne`; `existingOwnerIsDone` (`general_language`=`fr-FR`, no `prism_setup_*`
    → true); `setupInProgressIsNotExistingOwner` (`prism_setup_step`=`remote` + `general_language` → false);
    `freshDeviceIsNotExistingOwner`.
  - `SetupStartGuardTest`: `twoUndrawnStartsFail`; `drawnClearsTheCount`; `newVersionResets`;
    `localeRecreateIsNotAFailure` (`started`, `localeChanging`, `started` → not failing, flag cleared).
  - `WifiKeyTest`: `pskNeedsEight` ("1234567" false, "12345678" true); `pskMax63` (64 chars non-hex false, 64 hex
    true); `wepLengths` (5, 13 chars true; 10 hex true; 6 false); `openNeedsNothing`.
  - `SetupZonesTest`: `groupsSortedByOffset`; `sameOffsetSortedById`; `indexOfGroupFindsZone`; `unknownZoneIsMinusOne`.
  - `SetupFinishTest`: `runsAllInOrder` (recording fake: zone, mtk, provisioned, setup, tvSetup, lastChannel, done);
    `failedWriteDoesNotStopTheRest` (mtk throws → the rest still run, result == ["mtk"]).
- [ ] **Step 2: Run** `tools/aosp/test-core.sh` (Terminal tab). Expected: COMPILE FAILED (classes missing).
- [ ] **Step 3: Implement** the six classes with the interfaces above.
- [ ] **Step 4: Run** `tools/aosp/test-core.sh`. Expected: all tests OK (the earlier count + the new ones).

### Task 2: Strings

**Files:** Create `apps/Prism/res/values*/strings_setup.xml` in all 10 folders.

- [ ] **Step 1:** Keys `setup_*` for every new text in Global Constraints, plus the step titles the mockups show that
  Prism does not have yet (check `strings*.xml` first; reuse existing keys like the Wi-Fi, password and IP ones
  instead of copying them). French and the others translated in Prism's existing terms.
- [ ] **Step 2:** Check: every key in `values` exists in the 9 other folders (script over the XML), apostrophes
  escaped, the app still builds.

### Task 3: SetupActivity with Language and Remote

**Files:**
- Create: `src/org/prism/projector/SetupActivity.java` (steps, keys, resume, guard, dry run),
  `src/org/prism/projector/SetupUi.java` (shared step frame: title, Skip/Next, slide between steps),
  `src/org/prism/projector/SetupLanguageStep.java`, `src/org/prism/projector/SetupRemoteStep.java`.
- Modify: `AndroidManifest.xml` (activity + `.SetupHook`, Global Constraints).

**Interfaces:**
- Consumes: Task 1 classes; `SettingsStore`; the `LocalePicker` code of `GeneralActivity` (move the locale-list and
  apply parts into `src/org/prism/projector/Locales.java` and use it from both).
- Produces: `interface SetupStep { View view(); void shown(); void hidden(); boolean key(KeyEvent e); }` and
  `SetupActivity.next()` / `previous()` that Tasks 4 and 5 use; `SetupActivity.dryRun()`.

- [ ] **Step 1:** Build the frame: start step from `SetupFlow.start()`; `SetupDone.isDone` at start → disable self
  (unless dry run) and open `HomeActivity`; `SetupStartGuard` as Home's (failing → `SetupFinish` with current
  values, `markDone`, open Home). Back = `previous()`, ignored on Language.
- [ ] **Step 2:** Language step (mockup 01): tiles per Global Constraints, focus on the current locale's tile; OK on
  the current one → next; on another → write `general_language`, `localeChanging()`, save `remote` as the step,
  apply the locale (the activity recreates and resumes on Remote).
- [ ] **Step 3:** Remote step (mockups 02, 03): receivers per Global Constraints registered while shown; a bonded,
  connected remote when shown → Paired, next after 1500 ms; pairing failed → Retry / Skip; Skip focused.
- [ ] **Step 4:** Build + install, then device check through `.SetupHook` with `dry_run=true`: screenshots of 01-03
  sent; choosing English (current) moves on; choosing French changes the language, resumes on Remote, then put
  English back the same way; kill the process on Remote and start again → Remote; 0 FATAL/ANR.

### Task 4: Network step

**Files:**
- Create: `src/org/prism/projector/SetupNetworkStep.java` (mockups 04-08 in the step frame),
  `src/org/prism/projector/WifiLink.java` (scan, list with signal > 0, connect/forget/save, connection state,
  Ethernet state) and `src/org/prism/projector/IpConfigLink.java` (read/apply DHCP/static), moved out of
  `NetworkWifiActivity`, `NetworkPasswordActivity`, `NetworkIpActivity`, `NetworkAddressActivity`.
- Modify: those four activities to use `WifiLink` / `IpConfigLink` (look and behaviour unchanged).

**Interfaces:**
- Consumes: Task 3 `SetupStep`, `SetupActivity.next()`; `WifiKey.valid`; `NetworkIpSession`; `NetworkWifiSession`.
- Produces: `WifiLink`, `IpConfigLink` (used only by Prism's network screens and this step).

- [ ] **Step 1:** Move the shared parts into `WifiLink` / `IpConfigLink`; the four Network screens use them.
  Device check: the Network screens look and work as before (Wi-Fi list, details of the connected network, IP
  screen opened and left with Back, no change saved).
- [ ] **Step 2:** Network step: Ethernet line, Wi-Fi list, Wi-Fi off → "Turn on Wi-Fi", empty list → searching
  picture; rows as VAVA (connected → details; saved → Connect / Ignore network; open → connect; secured → password
  with `WifiKey.valid`); auto-advance per Global Constraints; the Skip button reads "Next" while connected.
- [ ] **Step 3:** Build + install, device check via `.SetupHook dry_run=true`, resumed at `network`
  (`settings put global prism_setup_step network` then put it back): screenshots of 04-08 sent; password screen
  with 7 characters → Confirm disabled; the connected network's details and IP screens opened and left with Back;
  no network joined, forgotten or changed; `logcat` contains no password text typed in the test; 0 FATAL/ANR.

### Task 5: Picture, Time, Alexa, Done

**Files:**
- Create: `src/org/prism/projector/SetupPictureStep.java`, `SetupTimeStep.java`, `SetupAlexaStep.java`,
  `SetupDoneStep.java`, `SetupWrites.java` (implements `SetupFinish.Writes`; MtkTv through the `:image` path).
- Modify: `HomeActivity` (first drawn frame: when `prism_setup_done`=1 and `SetupActivity` is enabled, disable it
  with DONT_KILL_APP).

**Interfaces:**
- Consumes: Task 1 `SetupZones`, `SetupFinish`, `SetupDone`; `GeneralClockSession`; the time-zone setter of
  `GeneralActivity`/`GeneralZones`; `HomeChoice` and Home's interface screen (Prism Home Task 6).

- [ ] **Step 1:** Picture (mockup 09): Focus / Keystone start `FocusActivity` / `KeystoneActivity`; back on the
  step when they finish; focus starts on Next.
- [ ] **Step 2:** Time (mockup 10): full list from `TimeZone.getAvailableIDs()` grouped by `SetupZones`, first
  selection = current zone; 24-hour switch via `GeneralClockSession` (initial = current `time_12_24`, else the
  locale default); Complete → `SetupFinish.run` (dry run: log each write instead), then next.
- [ ] **Step 3:** Alexa (11), shown per Global Constraints; Sign in → AVS_LOGIN, Done when it returns or fails;
  Not now → Done. Done (12): Continue → the home choice when none is chosen yet (Projectivy installed or not; spec ruling 13), else `HomeActivity`.
- [ ] **Step 4:** Build + install, device check via `.SetupHook dry_run=true` resumed at `picture`: screenshots of
  09-12 sent; Focus and Keystone opened and left with Back only; Complete logs the 7 writes in order; with the MtkTv
  path made to fail (a debug system property `debug.prism.setup.mtkfail`=1 read only in dry run) logcat shows
  `setup mtk skipped` and Complete still ends; Alexa's Sign in opens AVS and Back returns to Done; Continue opens Home;
  `prism_setup_*` unchanged; 0 FATAL/ANR; LiveTV HDMI 1 on top at the end.

### Task 6: Boot side and image

**Files:**
- Modify: `tools/aosp/device/chroma/prebuilt/chroma-probe.sh` (setup lines), `tools/aosp/device/chroma/chroma_tv_arm.mk`
  (remove `GFBootWizard` from the package list), `tools/aosp/device/chroma/Android.bp` (replace the GFBootWizard
  import with a comment, as done for BootVideo).

- [ ] **Step 1:** Probe, at boot complete: if `prism_setup_done` is unset and `existingOwner` holds (same rule as
  `SetupDone.existingOwner`, in shell) write `prism_setup_done=1`; then `pm enable` `.SetupActivity` when not done,
  `pm disable` it when done; keep VAVA's wizard disabled while it is still installed. Log each decision.
- [ ] **Step 2:** Device check without a reboot: run the probe's setup part by hand (`sh` with the same lines) on the
  projector: `prism_setup_done` becomes 1 (existing owner), `SetupActivity` stays disabled, `cmd package
  query-activities` for HOME does not list it; then `settings delete global prism_setup_done` + the probe part
  again → still done (existing owner); put everything back.
- [ ] **Step 3:** Image build is not run here (it waits for the full system image); `grep` shows no GFBootWizard
  left in the product makefile or Android.bp.

### Task 7: Full run on the projector

- [ ] **Step 1:** One full pass through `.SetupHook` **without** dry run, from Language to Done, choosing the
  values the projector already has (English, current zone, current clock format, no network change, Alexa Not now):
  every write lands with the same value, `prism_setup_done`=1 afterwards, `SetupActivity` disabled by Home's first
  frame. Screenshots of every step sent; 0 FATAL/ANR; temperature normal; LiveTV HDMI 1 on top at the end.
