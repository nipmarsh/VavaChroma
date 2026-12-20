# Prism first setup — design

Date: 2026-12-15. Status: approved by the user on 2026-12-15 (design and look: mockups `build/prism-setup/01..12`, contact
sheet `prism-setup-mockups.png`).

## Intent and why

The first thing a new owner sees is VAVA's setup wizard (`com.smc.gf.bootwizard`, GFBootWizard). It has VAVA's
look, it is the last VAVA screen on the path to Prism Home, and on Android 13 it is fragile (its time-zone page is
known to crash; `chroma-probe.sh` disables it at boot once setup is done). The public release must not depend on
VAVA's apps or show VAVA branding. Prism first setup replaces it: same steps, Prism's dark glass look, and VAVA's
bugs fixed.

Research (exact map of VAVA's wizard): `.superpowers/sdd/release-rewrites/first-setup-research.md`.

## Decided by the user

- **All screens** of VAVA's wizard are part of it (nothing left out).
- **Alexa step kept.**
- **Approach A:** setup lives inside the Prism app (`org.prism.projector`), not a separate app.
- **Look:** the 12 mockups in `build/prism-setup/` as drawn (approved 2026-12-15, "The setup screens are good too").

## Approaches considered

- **A — inside Prism (chosen).** Reuses Prism's look (`Ui`, glass, Inter), strings in 10 languages, and its
  existing screens and helpers: `NetworkWifiActivity`, `NetworkPasswordActivity`, `NetworkIpActivity`,
  `NetworkAddressActivity`, `FocusActivity`, `KeystoneActivity`, `HardwareGuard`, Home's `HomeChoice`. One app to
  build, sign and update.
- B — a separate small setup app. Cleaner removal after setup, but duplicates the look and network code.
- C — keep VAVA's wizard and restyle it by patching. Keeps VAVA code and its A13 crash risk; rejected.

## Today

- GFBootWizard's `MainActivity` is a HOME activity, priority 2, categories HOME/DEFAULT/SETUP_WIZARD. While enabled it
  *is* the home screen; at the end it disables itself.
- Steps: Language → Connect remote → Network → Screen adjustment (focus, keystone) → Time zone and format →
  Complete → Alexa sign-in (`com.zeasn.avscore.action.AVS_LOGIN`).
- No stored progress: any restart begins at Language.
- End writes: `g_time__dt_sync_with_ts=0` (MtkTv), `AlarmManager.setTimeZone`, Global `device_provisioned=1`, Secure
  `user_setup_complete=1` and `tv_user_setup_complete=1`, Global `general_last_channel=0`, disable its own activity,
  start AVS_LOGIN.
- Bugs: password minimum 6 (WPA needs 8, silent); static IP always /24; 30 time zones only; Wi-Fi password logged in
  clear; connecting does not move on (user must press "Skip" while online); no Ethernet line; Wi-Fi off = endless
  "searching"; Back on Pair returns to Language.

## Goals

- Every step and screen of VAVA's wizard, in Prism's look, in all 10 Prism languages.
- Works on Android 13 with no crash; never leaves the user without a way forward.
- Fixes VAVA's bugs listed above.
- Ends on Prism Home (or the home the user picks), with LiveTV/HDMI behaviour unchanged afterwards.

## Non-goals

- No accounts, no Google sign-in, no analytics, no terms/agreement page (VAVA's is unreachable).
- No projection-mode page (VAVA's is unreachable dead code).
- No own Alexa sign-in: we open VAVA's AVS sign-in as VAVA does.

## Anti-goals

- A stuck first boot (crash loop, no network, no remote) with no way to reach Home.
- Any hint/key-help text VAVA's screens don't have, beyond the texts listed in "New texts" below.
- Exposing light current, raw power off, factory or HDCP calls.

## Screens (mockups)

| # | Screen | Mockup |
|---|---|---|
| 1 | Language: tiles for Prism's 10 languages (VAVA's 9 + zh-CN, Decisions 5), 5 columns, focus on current | 01-language |
| 2 | Remote: searching (picture + VAVA's pair tip) | 02-remote-searching |
| 3 | Remote: paired | 03-remote-paired |
| 4 | Network: Ethernet line, Wi-Fi list with signal/lock, Skip | 04-network |
| 5 | Wi-Fi password | 05-wifi-password |
| 6 | Saved network: Connect / Ignore network | 06-wifi-saved |
| 7 | Network details (in use): Ignore, IP settings | 07-wifi-details |
| 8 | IP settings: DHCP / Static, address, prefix, gateway, DNS | 08-ip-settings |
| 9 | Screen adjustment: corner guides, Focus, Keystone, Next | 09-picture |
| 10 | Time: time zone (full list), 24-hour clock, Complete | 10-time |
| 11 | Alexa: Sign in / Not now | 11-alexa |
| 12 | Done: You're all set, Continue | 12-done |

States not drawn, built in the same look: pairing failed (Retry / Skip), connecting…, connect failed, Wi-Fi off
(with "Turn on Wi-Fi"), empty list while scanning, error toasts. The builder follows the nearest drawn screen.

## Behaviour (decided here; user saw these proposals with the mockups)

- **Entry.** A new `SetupActivity` in Prism with HOME/DEFAULT/SETUP_WIZARD, priority 3 (above
  `BootHomeActivity`'s 2 and GFBootWizard's 2), enabled only while setup is not done. At the end it disables itself
  (DONT_KILL_APP, from the next screen, not while it is the running HOME task — research §10). GFBootWizard is not
  shipped in our image (see Decisions 1).
- **Resume.** The current step is saved (Global `prism_setup_step`, Decisions 1) after each step; a restart (power loss, crash, locale
  change) resumes at the saved step. Language and remote are skipped on resume once done.
- **Crash guard.** Same pattern as Home (`HomeStartGuard`): after 3 starts in a row that never drew a frame, setup is marked
  done (the same end writes, minus Alexa) and Home opens.
- **Language.** Supported locale route (no hidden `LocalePicker` if a supported call does the job on A13; else the
  same call VAVA uses, from our privileged app). Writes Global `general_language` like VAVA. Tags missing from A13's
  assets are left out silently, as VAVA does. Back does nothing on this first screen.
- **Remote.** Listens to AutoPair's broadcasts like VAVA (`com.smc.action.BT_PAIRING`, `BT_PAIRED`, HID connection,
  bond state). Starts no scan, never unpairs. Paired → shows step 3, then moves on. Skip always available. Back goes
  to Language.
- **Network.** Ethernet line at the top (connected / not connected, opens details). Wi-Fi list from the platform
  (scan every 5 s while shown), only networks with signal. Wi-Fi off → "Turn on Wi-Fi" button. Once connected
  (Wi-Fi or Ethernet), setup **moves on by itself** after a short pause; Skip stays. Password minimum **8** (WPA)
  with the Confirm button disabled below it; WEP rules as VAVA. Static IP uses the **entered prefix**, not /24.
  **No password in any log.**
- **Screen adjustment.** Focus and Keystone open Prism's own `FocusActivity` / `KeystoneActivity` (never VAVA's
  GFSettings by name); Back returns to this step. Focus starts on Next.
- **Time.** Full time-zone list from the platform (`ZoneInfo` / ICU ids), grouped by offset as on the mockup;
  24-hour switch writes Global `general_time_format` and System `time_12_24` like VAVA. The MtkTv call
  `g_time__dt_sync_with_ts=0` goes through our guarded helper; if it fails it is logged and skipped (it never
  blocks Complete).
- **Complete (order):** time zone, then the MtkTv key, then Global `device_provisioned=1`, Secure
  `user_setup_complete=1`, `tv_user_setup_complete=1`, Global `general_last_channel=0`. Each write is its own
  try/catch; a failed one is logged and the rest go on.
- **Alexa.** Sign in starts `com.zeasn.avscore.action.AVS_LOGIN` with NEW_TASK; when it returns (or fails to start),
  the Done screen shows. Not now → Done.
- **Done.** Continue → the home choice (Prism / Projectivy, plus the Aptoide TV store row) when none is chosen yet,
  then Home. Setup disables itself.
- **Keys.** Back = previous step everywhere except Language. Rows wrap like Home. No key-help texts.

## New texts (approved with the mockups)

"Hold Back and Menu together for 3 seconds." (remote), "Check that the centre and corners of the picture are
sharp." (screen adjustment), Ethernet / Not connected, IP Settings, DHCP / Static, 24-hour clock, Sign in to Alexa,
Sign in, Not now, You're all set, Continue, Turn on Wi-Fi. All other texts are VAVA's, translated as Prism's
existing screens already do. 10 languages: values, ar, de, es, fr, it, ja, pt, zh-rCN, zh-rTW.

Added on 2026-12-16 (user's decision): "Retry" (`setup_retry`) on the remote step's pairing failure, next to Skip and
focused first; it goes back to searching (listening only, no scan). Android TV's usual wording in each language.

## Constraints

- Prism is a 32-bit Android 13 app (`org.prism.projector`), privileged in the system image; device tests until then
  run with Prism in /data (some writes may need `adb shell settings` to simulate).
- Settings keys and component names exactly as listed above.
- Release rules: never per-device data, no texts mentioning eShare/WPS, ADB off by default after setup (release
  builds).
- Tests: core rules (step order, resume, guard, password check, prefix, time-zone list) as plain JUnit in
  `Prism/core` + `tools/aosp/test-core.sh`; screens device-tested (camera for boot screens).
- Device tests never factory-reset the projector; setup is tested by starting `SetupActivity` directly with a test
  flag that skips the end writes, plus one full run whose writes are already the device's current values.

## Left to the builder

- Activity vs fragments inside `SetupActivity`; how much code to share with the Network/Focus screens.
- Exact animation between steps (slide like Prism's other screens).
- Time-zone grouping details within the mockup.
- Where in the image GFBootWizard is dropped (product makefile) and the `chroma-probe.sh` lines updated.

## Decisions after the builder check (2026-12-15)

Facts checked on the projector: `com.android.tv.provision` is installed and no longer a HOME screen (AOSP's
provision sets `device_provisioned`/`user_setup_complete` itself and disables itself), so those keys cannot tell
whether *our* setup ran. Leanback keyboard (`com.android.inputmethod.leanback`) is the system keyboard. The Alexa
sign-in (`com.zeasn.avscore.action.AVS_LOGIN`) is handled by `com.zeasn.avsself` (LoginActivity). Prism in /data
gets HOME priority 0 (not privileged); priorities below only hold in the system image.

Marked **(my call)** = decided by Claude, for the user to check while reading.

1. **What "setup done" means (my call).** Our own marker: Settings.Global `prism_setup_done` = 1, and the current
   step in Settings.Global `prism_setup_step` (Global, not prefs: survives a Prism reinstall or data clear).
   - `SetupActivity` ships **disabled** in the manifest. `chroma-probe.sh` at boot enables it only when
     `prism_setup_done` is unset; when it is 1, it keeps it disabled (and keeps VAVA's wizard disabled).
   - Existing owners (OTA or reinstall keeping /data): at boot, if `prism_setup_done` and `prism_setup_step` are both
     unset and Global `general_language` is set (only a setup writes it), the probe writes `prism_setup_done=1`.
     They never see setup again.
   - `SetupActivity` also checks `prism_setup_done` at start: if 1, it disables itself and opens Home through
     `BootHomeActivity` (home choice and once-per-boot input jump are kept).
   - `BootHomeActivity` decides first, before any input jump (`SetupBootDecision`): not done and an existing owner:
     `markDone`, then boot goes on as usual; not done and no owner: it enables `SetupActivity` itself
     (`setComponentEnabledSetting` ENABLED, DONT_KILL_APP), starts it explicitly and skips the jump. This is needed
     because the probe's `pm enable` runs after `sys.boot_completed`, when HOME has already resolved to `BootHomeActivity`.
     The probe stays as the second line; both use the same rule.
   - GFBootWizard is removed from the image (product makefile and Android.bp), the same way BootVideo was.
2. **Keyboard (my call).** The password uses the system Leanback keyboard through an `EditText`, as Prism's
   `NetworkPasswordActivity` and VAVA do. The keyboard in mockup 05 only shows where it sits. No own keyboard.
3. **Reuse (my call).** The step screens are views inside `SetupActivity` (one activity, steps swapped in place,
   so Back = previous step and a locale recreate resumes cleanly). They share helpers with Prism's existing screens
   by extracting the non-UI parts (Wi-Fi list and connect, password rules, IP config, saved-network actions) into
   small classes that both `Network*Activity` and setup use; the existing screens keep their look and behaviour.
   Focus and Keystone are the one exception: setup starts Prism's `FocusActivity`/`KeystoneActivity` as they are
   (hardware screens, already tested) and comes back to the step when they finish.
4. **Crash guard (my call).** Counts `SetupActivity` creates that never drew a frame, as `HomeStartGuard`, but a
   locale recreate started by the language step does not count (a flag is set in Global just before the change and
   cleared on the next draw). After 2 failed starts: write `prism_setup_done=1` plus the same Complete writes with
   the current values (language, time zone and format untouched), skip Alexa, open Home. Every step can still be set
   later in Prism Settings.
5. **Language (my call).** 10 tiles = Prism's 10 languages (VAVA's 9 plus 简体中文 zh-CN, which Prism already
   translates), 5 columns, 2 rows; a tag missing from A13's assets is left out, and a short last row stays left
   aligned. The step is saved to `prism_setup_step` before the locale change; after the recreate setup resumes on
   Remote (replaces VAVA's `gf_language_changed` trick). The locale is set with the same framework call Prism's
   own language setting uses; if none exists yet, `LocalePicker.updateLocale` from the privileged app.
6. **Time (my call).** The MtkTv key `g_time__dt_sync_with_ts=0` is sent through the same `:image`-process TvConfig
   path the Image screen uses, requested fire-and-forget (its result is logged in :image); on failure it is logged and skipped (it only stops
   the clock following a TV broadcast, which this projector does not tune). `auto_time`/`auto_time_zone` are left
   at Android's defaults (network time on). First selection = the current system zone; 24-hour default = the
   current `time_12_24` value, else the locale's default.
7. **Testing (my call).** Device tests start setup with `adb shell am start` on a debug-only alias
   (`.SetupTestHook`, `android:enabled` false in release builds, like the other test hooks) that runs every screen
   but makes the Complete writes no-ops and logs them. One run with real writes on the test projector, whose values
   are already those writes (it is set up); `prism_setup_done` is put back afterwards. No factory reset.
8. **Alexa (my call).** Shown only if an activity answers `AVS_LOGIN` (today `com.zeasn.avsself`, which ships). If
   none does, the step is skipped silently.
9. **Disabling setup (my call).** Done → Continue opens Prism Home (or the home choice, point 13); Prism Home's
   first draw disables `SetupActivity` (DONT_KILL_APP) when `prism_setup_done=1`. If that never happens (power cut),
   the boot probe and `SetupActivity`'s own start check (point 1) do it.
10. **Network auto-advance (my call).** Only on a *new* connection made while the step is open (Wi-Fi joined, or an
    Ethernet cable plugged in), after 1.5 s showing "Connected". If already connected when the step opens, it does
    not move on; the user presses Next (the Skip button reads "Next" once connected). Coming back with Back never
    auto-advances. "Connected" = the network is up with an IP address (no internet check: works on a LAN without
    internet).
11. **Static IP (my call).** The mockup's "prefix" row is VAVA's subnet-mask row; it is edited as a mask with
    Prism's digit-group editor (`NetworkAddressActivity`'s) and converted to the prefix length. Bad masks are refused.
12. **Remote (my call).** If a remote is already bonded and connected when the step opens, the Paired screen shows
    and setup moves on after 1.5 s. The step works with the remote's IR keys (VAVA's remote sends IR before
    Bluetooth pairing) and any USB keyboard; Skip is focused.
13. **Home choice (user's design, 2026-12-14).** Continue always shows the home choice (Personalization > Interface,
    first mode: Prism / Projectivy, plus the Aptoide TV store row) when no home screen is chosen yet
    (`chroma_home` unset), whether Projectivy is installed or not; choosing Projectivy downloads it then, with its
    progress. Prism is focused first and Back chooses the focused row. With a choice already stored it opens Prism
    Home. Without a network (step skipped) the screen still works: Prism is chosen as usual and a download shows its
    failure text. This restores the user's 2026-12-14 design; an earlier version of this ruling (my call) showed the
    choice only when Projectivy was installed, so a fresh install never saw it. The first Home after setup does not
    ask again: the choice is stored by then (`HomeForward`).
14. **Size (my call).** Mockups are 1920x1080 at the projector's density; screens use Prism's `Ui` px values like
    the other Prism screens.
