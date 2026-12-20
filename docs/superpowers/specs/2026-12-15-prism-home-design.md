# Prism Home — design

Date: 2026-12-15. Status: approved by the user on 2026-12-15 (look: mockup v3).

## Intent and why

The last VAVA screen people see every day is the home screen (VAVA's launcher, `com.appo.launcher6`). Every other
VAVA screen is being rewritten as Prism (`org.prism.projector`), in Prism's own iOS-like dark glass look. The public
release must not depend on VAVA's apps or show VAVA branding. Prism Home replaces VAVA's launcher: same jobs, our
look. Projectivy stays the optional alternative.

## Today

- The Home key reaches Prism's `BootHomeActivity` (HOME filter, priority 2). Once per boot it jumps to the HDMI input
  chosen for power-on; otherwise it hands Home to VavaMenu's `HomeForwarder`.
- `HomeForwarder` opens the home screen chosen in Settings > Interface (`Home.java`, setting `chroma_home`: `vava`
  or `projectivy`). If that fails it falls back to VAVA's launcher. After first setup, the first Home asks which one.
- VAVA's home screen shows:
  - a top bar with the VAVA logo, network icon, Bluetooth icon and clock;
  - **Inputs**: HDMI1, HDMI2, HDMI3 and AV, with a dot on the current input;
  - **Tools**: File management (`com.xming.xmexplorer`), Application market (VAVA's store), Local Application
    (all apps), Settings (now Prism) and Help (VAVA's).
  - VavaMenu's `Tools.java` already maps each tile to its target.

## Goals

- Every job of VAVA's home screen, with no feature left out:
  - inputs with the current one marked;
  - files, the store, all apps, settings, help;
  - network, Bluetooth and clock status.
- An **Apps** row with the installed apps (TV banners), so people don't need "Local Application" to reach Netflix.
- Prism's look: near-black background, glass tiles, Inter, a white focus ring with a slight scale-up, coloured icon
  chips, and the Prism name instead of the VAVA logo.
- Fast: home appears in under 1 s after the Home key on a warm start. It works offline and in all 10 Prism languages.
- The boot input jump, the Projectivy choice and the fallback keep working unchanged.

## Non-goals

- No recommendations, content rows, ads, accounts or tracking.
- No store of our own; no wallpaper downloads.
- No live picture of an HDMI input on the home screen in this version (see Later).

## Anti-goals (a failure even if it works)

- VAVA branding left on our home.
- A Home key that loops, shows a chooser, or loses the boot input jump.
- Invented hint or key-help text (house rule: none that VAVA's screens don't have).
- Slower start-up than VAVA's launcher.

## Approaches

1. **Prism Home inside the Prism app (picked).** It reuses Prism's glass `Ui`, the inputs code already tested
   (`InputsUi`, input names, `InputSwitchSession`, TIF signal state) and the 10 languages. One app to sign and
   update.
2. **Inside VavaMenu.** VavaMenu already owns the home choice. But it is a persistent app (no update without a new
   image), has only English and French, and has none of the glass UI. It would duplicate Prism code.
3. **A new separate app.** Clean separation, but it duplicates the UI and inputs code and adds one more app to
   build and sign.

Approach 1 wins: everything the home needs already exists and is tested in Prism.

## Design

### Screen

A full-screen page. It is the one Prism screen that is not an overlay: nothing is playing behind Home. Layout at
1920x1080:

```
 PRISM                                                 [net] [bt]  12:00
 Inputs
 [ HDMI1 • Salon ] [ HDMI2 ] [ HDMI3 ] [ AV ] [ USB ]
 Apps
 [ banner ] [ banner ] [ banner ] [ banner ] [ All apps ]
 Tools
 ( Files ) ( Store ) ( Settings ) ( Help )
```

- **Background**: near-black with a very soft prism-colour glow (static), so the glass tiles read as glass.
- **Top bar**: the "PRISM" wordmark on the left. Network (Wi-Fi strength or Ethernet) and Bluetooth icons, as VAVA
  shows them, then the clock (24 h or 12 h per system setting).
- **Inputs**:
  - Same tiles, names and order as Prism's inputs bar: the user's names (e.g. "Salon") and USB as in the bar.
  - The current input has a dot; an input with no signal is dimmed, using the TIF state, as the bar does.
  - OK goes through the same `InputSwitchSession` path as the bar: it writes `general_last_channel` and opens LiveTV
    on that input.
- **Apps**:
  - Launchable TV apps (`LEANBACK_LAUNCHER`, falling back to `LAUNCHER`), shown by their TV banner, or their icon on
    a glass tile.
  - Most recently opened first, from Prism's own list in its preferences; new apps go at the end.
  - The last tile is "All apps", which opens the app grid (the old "Local Application").
  - Not listed: Prism, VavaMenu, setup and system pieces, and Projectivy (it is a home, chosen in Interface).
  - The row updates when apps are installed or removed.
- **Tools** (VAVA's targets from `Tools.java`, except where Prism now owns the screen):
  - **Files** opens `com.xming.xmexplorer`.
  - **Store** opens Aptoide TV if installed, else VAVA's store if installed; the tile is hidden if neither is.
  - **Settings** opens Prism's `MainActivity`.
  - **Help** opens Prism's own `AboutHelpActivity`, not VAVA's.
- **Keys**:
  - The D-pad moves between tiles, rows wrap to the next row, and focus starts on the current input.
  - Back on Home does nothing, as on VAVA. Home re-shows Home with focus on the current input.
  - Menu does what VAVA's launcher does there; to check on the device before building.
- **All apps grid**: a full-screen glass grid of every launchable app, sorted A to Z. OK opens the app. No editing
  in this version.

### Look (approved: `build/prism-home/prism-home-mockup-v3.png`, source `build/prism-home/home.html`)

- A middle ground, as the user chose: v1 was "a little bit colorful" and the all-grey v2 "the extreme opposite".
- The "PRISM" wordmark is white, with a thin prism-colour line under it (blue, purple, red, orange).
- The background glow is soft (blue and purple at about 10 %).
- The Tools have coloured icon chips, as in Prism's settings menu (Files blue, Store orange, Settings grey, Help
  green).
- The only other colour is the green "playing" dot. The app tiles show each app's own banner.

### Wiring

- New `org.prism.projector.HomeActivity`: launchMode `singleTask`, `stateNotNeeded`, excluded from recents. It has
  **no HOME filter of its own**, so Android never shows a chooser; `BootHomeActivity` stays the only Prism HOME
  entry.
- `Home.java` (VavaMenu) gets a third choice, `prism`, which targets `org.prism.projector/.HomeActivity`.
  `HomeForwarder` is unchanged: it already falls back to VAVA's launcher if the target fails to open.
- The first-setup choice offers **Prism** (default, focused first) and **Projectivy**. Settings > Interface lists
  Prism, Projectivy and, while it still ships, VAVA's home.
- VAVA's launcher stays in the image as the fallback until Prism Home has passed its device tests. Removing it is
  a separate release step.
- The app list comes from `PackageManager` / `LauncherApps` on a background thread. Banners are cached in memory, so
  nothing is read from storage at Home time beyond the list.

### Testing (on the projector, test rules apply)

- Screenshots of Home and All apps with `adb screencap`; Home is not a protected layer, so screencap works there.
- Key walk:
  - every tile reachable;
  - each Tools target opens;
  - an input tile switches (only HDMI1 and HDMI2, then back, as in the stage 3 inputs test).
- The boot jump still works (BootInputHook `dry_run`). The Projectivy choice still opens Projectivy.
- If Prism Home is made to fail, `HomeForwarder`'s fallback opens VAVA's launcher.
- Install, remove and re-install an app: the Apps row updates.
- Cold start time under 1.5 s and warm start under 1 s, measured with `am start -W`.

## Left to the builder

The exact sizes and spacing: follow Prism's existing `Ui` constants and the canvas concepts.

## Later (not in this version)

- A live preview of the last input in a hero tile (TvView). It touches input switching, so it needs its own design.
- Editing the Apps row (move, hide).
- Removing VAVA's launcher from the image.

## Builder check: answers (my calls, open to correction)

1. **Crash safety.**
   - HomeActivity sets a "home starting" counter in its prefs at onCreate and clears it on its first drawn frame.
   - If the counter reaches 2, the Home path opens the fallback (Projectivy if installed, else VAVA's launcher while
     it ships) and logs it.
   - A Prism update or a successful draw resets the counter.
2. **Speed.** When `chroma_home=prism`, `BootHomeActivity` (same app) opens HomeActivity directly after its
   once-per-boot check, skipping the VavaMenu hop. The 1 s target is for a warm start; a cold start may take 1.5 s.
3. **"Most recently used" order.** It comes from `UsageStatsManager`: Prism is privileged and platform-signed, so
   `PACKAGE_USAGE_STATS` can be granted in its privapp permissions. It sees launches from anywhere, voice included.
4. **The choice screen moves into Prism.**
   - Personalization > Interface, which Prism already has as a row, becomes the real screen: 10 languages, the glass
     look.
   - The same screen opens after first setup, whenever no home screen is chosen yet, Projectivy installed or not (the
     user's 2026-12-14 design; first-setup spec ruling 13). The first Home after it does not ask again.
   - VavaMenu keeps only `HomeForwarder` and the downloads (Projectivy, Aptoide), called from Prism.
5. **Migration.**
   - Unset becomes `prism`. Devices set to `vava` or `projectivy` keep their choice.
   - When VAVA's launcher is removed, `vava` becomes `prism`.
6. **Export.** HomeActivity is exported with no permission. It is a page with nothing to protect and takes no
   extras.
7. **Files.** The tile is hidden when `com.xming.xmexplorer` is missing, like Store. A file manager for the release is
   a separate decision (see below). Help is Prism's own and is always there.
8. **Apps row exclusions.**
   - Only apps with a launcher entry are listed.
   - These are always left out: Prism, VavaMenu, ChromaToolbox, the setup wizard, Projectivy, LiveTV
     (`com.mediatek.wwtv.tvcenter`, reached through Inputs) and Android Settings.
   - The list is one constant in the code.

## Decisions for the user (my picks marked)

1. Apps row order: **most recently used (pick)**, or A to Z, or a favourites row the user edits.
2. Keep VAVA's home as a choice in Interface after Prism Home ships: **only until the device tests pass, then remove
   it (pick)**, or keep it.
