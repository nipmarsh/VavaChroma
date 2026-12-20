# Prism Home Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prism gets its own home screen, `HomeActivity`, which replaces VAVA's launcher (`com.appo.launcher6`) with
Prism's look. It keeps every job of VAVA's home: inputs, apps, files, store, settings and help.

**Architecture:**
- The rules are plain Java in Prism `core/`, with host JUnit tests:
  - which apps show and in what order;
  - which tools show;
  - which home the Home key opens;
  - the crash guard.
- The Android screens (`HomeActivity`, `AllAppsActivity`, `InterfaceActivity`) draw with Prism's `Ui`. They reuse
  `InputBar` and `InputSwitchSession` for the inputs row.
- The Home key path stays as it is: `BootHomeActivity`, then VavaMenu's `HomeForwarder`. It gets a short cut
  for `prism`. The home choice moves into Prism; VavaMenu keeps only the downloads.

**Tech Stack:** Java (AOSP `android_app` Prism: `platform_apis`, platform certificate, privileged); JUnit 4.12 through
`tools/aosp/test-core.sh`; the AOSP docker build (`tools/aosp/build-app.sh`, `tools/aosp/build.sh`); adb (network ADB);
`adb screencap` (it works over Home: Home is not a protected layer).

**Spec:** `docs/superpowers/specs/2026-12-15-prism-home-design.md` (approved 2026-12-15; look =
`build/prism-home/prism-home-mockup-v3.png`, HTML source `build/prism-home/home.html`).

## Global Constraints

- **Look (mockup v3), at 1080p px:**
  - background `#0A0A0D` with two soft radial glows, blue `rgba(61,139,255,.08)` lower left and purple
    `rgba(166,108,255,.10)` upper right;
  - "PRISM" wordmark: white `#F5F5F7`, 34 px bold, letter spacing 10, with a 3 px line under it in the gradient
    `#3D8BFF → #A66CFF → #FF5A5F → #FFB340`;
  - tiles: glass `rgba(255,255,255,.07)`, edge `rgba(255,255,255,.10)`, radius 28;
  - focus: `rgba(255,255,255,.22)`, a 3 px white ring and scale 1.06;
  - tool chips: Files `#3D8BFF`, Store `#FFB340`, Settings `#3A3A44`, Help `#4CD97B`;
  - playing dot: `#4CD97B`;
  - no other colour except the apps' own banners;
  - the existing `Ui` constants (`INK_ON`, `INK_DIM`, `FILL`, `FILL_ON`, `RING`, `EDGE`) are used wherever they
    match these values.
- **Layout:** margins 96 px. Top bar at y 56, 64 high: wordmark on the left; network, Bluetooth and clock on the right.
  Row titles "Inputs", "Apps" and "Tools" are 30 px, `#A1A1AA`.
  - Inputs tiles: 264x170, gap 28.
  - App tiles: 320x180, then an "All apps" tile of 180x180.
  - Tool tiles: 250x112 with a 60 px chip.
- **No invented hint or key-help text.** The only status texts are the input sub-line (the VAVA port name under a
  custom label) and "No signal".
- **Languages:** all text in Prism's 10 languages (res/values plus the 9 language folders), using the existing
  terms where they exist.
- **Home key path:**
  - `BootHomeActivity` stays the only Prism HOME filter;
  - `HomeActivity` has no HOME category, is `exported="true"` with no permission, takes no extras, and has launchMode
    `singleTask`, `stateNotNeeded` and `excludeFromRecents`;
  - the once-per-boot input jump is unchanged.
- **Setting `Settings.Global chroma_home`:** `prism` | `projectivy` | `vava`. An unset value means `prism` (decided
  in core, not written). `vava` stays valid while VAVA's launcher ships.
- **Crash guard:**
  - `Settings.Global prism_home_starts` (int) is raised at `HomeActivity.onCreate` and set to 0 on its first drawn
    frame;
  - at 2 or more, Home opens the fallback: Projectivy if installed, else VAVA's launcher;
  - `Settings.Global prism_home_version` (Prism's versionCode) resets the count when it changes.
- **Apps row:**
  - launchable apps (`LEANBACK_LAUNCHER`, else `LAUNCHER`);
  - ordered by last use from `UsageStatsManager` (`PACKAGE_USAGE_STATS`, already in
    `etc/privapp-permissions-prism.xml`), newest first; apps never used follow, A to Z by label;
  - at most 8 tiles before "All apps";
  - left out (one constant, `HomeApps.EXCLUDED`): `org.prism.projector`, `org.chroma.vavamenu`,
    `org.vavachroma.toolbox`, `org.chroma.vavalauncherfix`, `com.fengmi.tvinput`, `com.spocky.projengmenu`, `com.mediatek.wwtv.tvcenter`, `com.android.tv.settings`,
    `com.android.settings`, `com.appo.launcher6`, `com.google.android.tvsetup`, `com.smc.gf.setting`;
  - VAVA's `com.smc.android.projectorsettings` stays listed because it is not a launcher.
- **Tools targets (from VavaMenu `Tools.java`):**
  - Files `com.xming.xmexplorer`, hidden when not installed;
  - Store: Aptoide TV `cm.aptoidetv.pt` if installed, else VAVA's store `cn.zeasn.sunvalley.mtk9669.vstoresubclient`,
    else hidden;
  - Settings `org.prism.projector/.MainActivity`;
  - Help `org.prism.projector/.AboutHelpActivity`.
- **Input switch:** only through `InputSwitchSession`, the same path as `InputsActivity` (no new switching code).
- **Hardware rules:**
  - nothing here touches light, power, keys, factory or calibration;
  - device tests switch inputs only HDMI 1 and HDMI 2, then back to the saved input, also from an EXIT trap;
  - no Image Reset, no LEFT on VAVA's General screen.
- **Commits** only when the user asks.

## Review Focus

1. **No apps installed besides the system ones:** the Apps row shows only "All apps" and no empty gap. Pinned by
   `HomeAppsTest.emptyListKeepsAllAppsOnly`.
2. **An app with both a TV and a phone launcher activity** shows once, with its TV entry. Pinned by
   `HomeAppsTest.oneTilePerPackagePrefersLeanback`.
3. **Projectivy chosen, then uninstalled:** Home falls back to Prism, not to a dead Home. Pinned by
   `HomeChoiceTest.projectivyMissingFallsBackToPrism`.
4. **Prism Home crashing at every start:** after 2 failed starts Home opens the fallback, and a new Prism version
   tries again. Pinned by `HomeStartGuardTest`.
5. **Home pressed while Home is already open:** no new instance, and focus returns to the playing input. Pinned by
   the Task 3 device check `home relaunch`.

---

### Task 1: Home rules in core (apps, tools, choice, crash guard)

**Files:**
- Create: `apps/Prism/core/org/prism/projector/core/HomeApps.java`, `HomeTools.java`, `HomeChoice.java`,
  `HomeStartGuard.java`
- Test: `apps/Prism/tests/org/prism/projector/core/HomeAppsTest.java`, `HomeToolsTest.java`, `HomeChoiceTest.java`,
  `HomeStartGuardTest.java` (reuse `GeneralFakeStore`)

**Interfaces:**
- Produces:
  - `HomeApps.Entry(String pkg, String activity, String label, boolean leanback)`;
  - `static List<Entry> HomeApps.row(List<Entry> all, Map<String, Long> lastUsedMs, int max)`;
  - `static List<Entry> HomeApps.grid(List<Entry> all)` (A to Z, exclusions applied, one per package);
  - `static final Set<String> HomeApps.EXCLUDED`.
  - `enum HomeTools.Tool { FILES, STORE, SETTINGS, HELP }`;
  - `static List<Tool> HomeTools.visible(Set<String> installedPkgs)`;
  - `static String HomeTools.storePackage(Set<String> installedPkgs)` (Aptoide, else VAVA's store, else null).
  - `enum HomeChoice.Target { PRISM, PROJECTIVY, VAVA }`;
  - `static Target HomeChoice.target(String chromaHome, boolean projectivyInstalled, boolean vavaInstalled,
    boolean prismFailing)`.
  - `HomeStartGuard(GeneralStore store)`, with `void started(int versionCode)`, `void drawn()` and
    `boolean failing(int versionCode)`. Keys `prism_home_starts` and `prism_home_version`, table
    `GeneralStore.GLOBAL`.

- [ ] **Step 1: Write the failing tests.** Assertions, exactly:
  - `HomeAppsTest`:
    - `recentFirstThenAtoZ`: apps used at 300 and 100, plus "beta" and "Alpha" never used, give
      `[used300, used100, Alpha, beta]`;
    - `excludedNeverShown`: every pkg in `EXCLUDED` is filtered out;
    - `oneTilePerPackagePrefersLeanback`: the same pkg with leanback=false and leanback=true gives one entry with
      leanback=true;
    - `maxCapsRow`: 12 apps with max 8 give 8;
    - `emptyListKeepsAllAppsOnly`: `row(emptyList)` is empty;
    - `gridIsAtoZCaseInsensitive`.
  - `HomeToolsTest`:
    - nothing installed gives `[SETTINGS, HELP]`;
    - xmexplorer plus Aptoide gives `[FILES, STORE, SETTINGS, HELP]` with store `cm.aptoidetv.pt`;
    - VAVA's store only gives store `cn.zeasn.sunvalley.mtk9669.vstoresubclient`;
    - both stores give Aptoide.
  - `HomeChoiceTest`:
    - null gives PRISM;
    - `"prism"` gives PRISM;
    - `"projectivy"` with Projectivy installed gives PROJECTIVY;
    - `projectivyMissingFallsBackToPrism`;
    - `"vava"` with VAVA installed gives VAVA;
    - `"vava"` with VAVA missing gives PRISM;
    - `"prism"` with prismFailing and Projectivy installed gives PROJECTIVY;
    - `"prism"` with prismFailing and only VAVA gives VAVA;
    - prismFailing with neither gives PRISM (nothing better);
    - an unknown value gives PRISM.
  - `HomeStartGuardTest`:
    - two `started(5)` without `drawn()` make `failing(5)` true;
    - `started` then `drawn` gives false;
    - failing at version 5 but `failing(6)` gives false, and `started(6)` resets the count to 1.
- [ ] **Step 2: Run the tests to see them fail.** Run: `bash tools/aosp/test-core.sh`. Expected: they fail to
  compile (the classes are missing).
- [ ] **Step 3: Implement the four classes** with the signatures above. `HomeApps` sorts with a stable comparator;
  label comparison uses `String.CASE_INSENSITIVE_ORDER`.
- [ ] **Step 4: Run the tests to see them pass.** Run: `bash tools/aosp/test-core.sh`. Expected: all tests pass.
- [ ] **Step 5: Commit** (only when the user asks): `git add` the 8 files, message "Prism Home: core rules (apps,
  tools, choice, start guard)".

### Task 2: Home texts in 10 languages

**Files:**
- Create: `apps/Prism/res/values/strings_home.xml` and the same file in each of the 9 language folders.

**Interfaces:**
- Produces the string ids `home_inputs`, `home_apps`, `home_tools`, `home_all_apps`, `home_files`, `home_store`,
  `home_settings`, `home_help`, `home_no_signal`, `home_interface_title`, `home_choice_prism`,
  `home_choice_projectivy`, `home_choice_vava`, `home_store_aptoide`.
  - English: "Inputs", "Apps", "Tools", "All apps", "Files", "Store", "Settings", "Help", "No signal", "Interface",
    "Prism", "Projectivy", "VAVA home", "Aptoide TV store".
  - Reuse existing translations where Prism already has the term: Settings (`main_title` or the existing
    settings string), Help (`about_help`), Interface (`pers_interface`).
  - Take VavaMenu's French texts for the choices.

- [ ] **Step 1: Write the 10 files.** Brand names stay as they are.
- [ ] **Step 2: Check them.** Run `xmllint --noout` on the 10 files, and check that each has the same 14 keys.
  Expected: no output, and 14 keys in every file.

### Task 3: HomeActivity (the screen)

**Files:**
- Create: `apps/Prism/src/org/prism/projector/HomeActivity.java` and `HomeUi.java` (tile builders: input tile,
  app banner tile, tool tile, wordmark, glow background).
- Modify: `apps/Prism/AndroidManifest.xml` (the activity, as in Global Constraints; theme = Prism's full-screen
  dark theme, not `Overlay`).

**Interfaces:**
- Consumes:
  - `HomeApps.row`, `HomeTools.visible` / `storePackage` and `HomeStartGuard` (Task 1);
  - the strings (Task 2);
  - `InputBar` (`tiles()`, `setState`, `setCustomLabel`, `setCecDevice`, `firstFocus(lastChannel)`);
  - `InputSwitchSession` (as `InputsActivity` uses it);
  - `Ui` constants.
- Produces `org.prism.projector/.HomeActivity`, which Task 5 starts.

- [ ] **Step 1: Build the screen.**
  - Top bar: network icon (Wi-Fi level or Ethernet from `ConnectivityManager`), Bluetooth icon (adapter on/off)
    and clock (`TextClock`, follows the system 12/24 h).
  - Inputs: from `InputBar` and `TvInputManager`, exactly as `InputsActivity` reads them (callback included).
  - Apps: on a background thread, read the apps (`PackageManager.queryIntentActivities` for LEANBACK_LAUNCHER and
    LAUNCHER) and the last-use times (`UsageStatsManager.queryAndAggregateUsageStats` over the last 90 days), call
    `HomeApps.row(…, 8)`, then fill the row. Banners come from `ActivityInfo.loadBanner`, else the icon centred on a
    glass tile with the label.
  - Tools: `HomeTools.visible`.
  - Register a `PACKAGE_ADDED`/`REMOVED`/`CHANGED` receiver while started; it refreshes the Apps row.
- [ ] **Step 2: Keys.**
  - D-pad moves within a row; DOWN and UP move between rows, to the nearest tile by x.
  - First focus is the playing input (`InputBar.firstFocus(general_last_channel)`).
  - OK on an input: `InputSwitchSession`. OK on an app: its launch intent. OK on a tool: the target from Global
    Constraints.
  - Back does nothing.
  - `onNewIntent` (Home pressed again): focus goes back to the playing input.
- [ ] **Step 3: Crash guard.** Call `HomeStartGuard.started(versionCode)` in `onCreate` and `drawn()` from the first
  `ViewTreeObserver.OnDrawListener` call.
- [ ] **Step 4: Build and install.** Build in a Terminal tab with a bar: `bash tools/aosp/build-app.sh --no-install
  Prism`, then the scratchpad `install-apps.sh`. Expected: `APP DONE`, then `Success`.
- [ ] **Step 5: Device check** (read-only except the input step). Steps, results and expected outcomes:
  - **Start time:** `am start -W -n org.prism.projector/.HomeActivity`, 3 times. Expected: TotalTime under 1500 ms
    the first time, under 1000 ms warm.
  - **Screenshot:** `exec-out screencap`, compared with mockup v3 by eye; then send it to the user.
  - **Key walk:** visit every tile with D-pad keys only and log the focused view. Expected: every tile is reached.
  - **home relaunch:** start HomeActivity again. Expected: one task, same instance, focus on the playing input.
  - **Tools:** open each, then Back. Expected: each target is on top.
  - **One input switch:** OK on HDMI 2, then back to HDMI 1 the way `tools/projector-check.sh` stage3 inputs switches
    back, with its EXIT trap.
  - **Logcat:** no `FATAL` or ANR.
  - At the end, the projector is on LiveTV HDMI 1.

### Task 4: All apps grid

**Files:**
- Create: `apps/Prism/src/org/prism/projector/HomeAllAppsActivity.java`.
- Modify: `AndroidManifest.xml` (`exported="false"`), and `HomeActivity` (the "All apps" tile opens it).

**Interfaces:** consumes `HomeApps.grid` (Task 1) and `home_all_apps` (Task 2).

- [ ] **Step 1: Build the screen.** A full-screen glass grid of the Task 3 app tiles, 5 columns, A to Z,
  scrollable. OK opens the app; Back returns to Home.
- [ ] **Step 2: Build, install and check.** Expected: every launchable, non-excluded app is listed once; screenshot
  sent; no `FATAL`.

### Task 5: Home key wiring (choice, short cut, migration)

**Files:**
- Modify: `apps/Prism/src/org/prism/projector/BootHomeActivity.java` (`forwardHome`).
- Modify: `apps/VavaMenu/src/org/chroma/vavamenu/Home.java` (`target`, `apply`) and `HomeForwarder.java`.

**Interfaces:**
- Consumes `HomeChoice.target` and `HomeStartGuard.failing` (Task 1). VavaMenu cannot link Prism's core, so it
  reads the same two Global keys and copies `HomeChoice`'s rule. A comment in both places says they must stay the
  same.
- Produces: `chroma_home=prism` is handled everywhere, and unset means prism.

- [ ] **Step 1: BootHomeActivity.** When the boot jump is not taken: `HomeChoice.target(...)` gives PRISM, which
  starts `.HomeActivity` directly (same app, no VavaMenu hop); otherwise `forwardHome` as today. Log
  `home -> prism|projectivy|vava (failing=…)`.
- [ ] **Step 2: VavaMenu.**
  - `Home.target`: add `PRISM` (`org.prism.projector/.HomeActivity`), use the same rule, and treat unset as
    prism.
  - `apply("prism")` hides Projectivy, as `apply("vava")` does.
  - `HomeForwarder`'s first-setup question stays, but its default focus is Prism. Task 6 moves the question.
- [ ] **Step 3: Test.**
  - Run `bash tools/aosp/test-core.sh`. Expected: pass.
  - Device: `.BootInputHook dry_run` still logs `boot input … target=`.
  - Device, after `settings put global chroma_home prism` (undo: put the old value back), press HOME. Expected:
    HomeActivity on top within 2 s.
  - VavaMenu is persistent: its part ships with the next system image. Until then, check it with the HDMI
    projector-check `stage3` dry run only.

### Task 6: Interface choice moves into Prism

**Files:**
- Create: `apps/Prism/src/org/prism/projector/PersonalizationInterfaceActivity.java`.
- Modify:
  - `PersonalizationActivity.java`: the Interface row opens it, and its value shows the Prism, Projectivy or VAVA
    home label from Task 2;
  - `apps/VavaMenu/src/org/chroma/vavamenu/InterfaceActivity.java`: new extras `apply` (`prism` | `projectivy` | `vava`, runs `Home.apply`, then closes) and `pick`
    (`projectivy` | `aptoide`); `pick` runs the existing `pick("projectivy")` or `pickAptoide()` with its progress screen, then closes;
  - `HomeForwarder`: the first-setup question opens Prism's screen with extra `first=true`.

**Interfaces:** consumes the Task 2 strings and `HomeChoice`. Produces
`org.prism.projector/.PersonalizationInterfaceActivity` (exported, extra boolean `first`).

- [ ] **Step 1: Build the screen.** A glass side panel with rows Prism, Projectivy and (while installed) VAVA home,
  plus a gap and the "Aptoide TV store" row as in VavaMenu today.
  - Choosing Prism or VAVA starts VavaMenu `InterfaceActivity` with extra `apply=<choice>`. It runs the existing
    `Home.apply(choice)` (it writes `chroma_home` and hides or shows Projectivy) and closes. The hiding stays in
    VavaMenu, which already does it; Prism does not hold the permission for it.
  - Choosing Projectivy, if missing, starts VavaMenu `InterfaceActivity` with `pick=projectivy`.
  - With `first=true`, focus starts on Prism and Back is the same as choosing the focused row.
- [ ] **Step 2: Test.** Build and install; open the screen from Personalization (read-only: open and Back);
  screenshot. One write with undo: choose Prism, read `chroma_home`, then put back the saved value.

### Task 7: Release step (only after the user approves the device tests)

- [ ] Remove `Launcher` (`com.appo.launcher6`) from `PRODUCT_PACKAGES` in `chroma_tv_arm.mk`. Change
  `HomeChoice` and VavaMenu so that `vava` maps to PRISM. Drop the VAVA home row.
- [ ] Rebuild the system image with a bar. The USB install is done by the user only, with the power button.
