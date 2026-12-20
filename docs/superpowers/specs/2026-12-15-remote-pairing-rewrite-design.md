# Remote pairing: our own pairing screens (design, draft)

Research: `.superpowers/sdd/release-rewrites/remote-pairing-research.md`.

## Why
Public release waits until remote pairing is ours. Today the engine is MediaTek's AutoPair
(`com.mediatek.autopair`, system service: LE scan for `PROJECTOR-RCU-B1` / `VAVA Remote`, RSSI ≥ -60, auto-bond);
the screens are VAVA's GFBootWizard `PairFragment` (first setup) and AutoPair's overlay. Re-pair = hold Back + Menu
3 s on the remote. Voice = Alexa (F12 → `KEY_VOICE`).

## Approaches
- **A (chosen, same idea as inputs A): keep AutoPair as the engine, replace VAVA's screens.** Our first-setup
  "Connect Remote" page and our pairing overlay listen to AutoPair's broadcasts, exact VAVA look and text.
- B: write our own scanner/bonder. Fully ours, but re-does working Bluetooth code that is also MediaTek's, not
  VAVA's, and pairing is the one thing that must never break (it's the only remote).

## Design (A)
- In Prism: `RemotePairActivity` (overlay, 250dp ConfirmWindow, Retry/Cancel as VAVA) and a setup page in our
  first-setup flow (after Language, before Network — VAVA's order). Both only listen to AutoPair broadcasts
  (`com.smc.action.BT_PAIRING` / `BT_PAIRED` ...).
- Retry starts a scan (VAVA's Retry starts none — a VAVA bug).
- Success only after the bond completes (AutoPair sends PAIRED at ACL connect, ~3 s early).
- No unpair, no Bluetooth off, no autopair disable, no A002 mouse-mode GATT write from our code.

## Checks
Read-only: AutoPair alive, remote bonded + HID connected. Overlay shown by a test broadcast (no real pairing).
One real re-pair (Back + Menu 3 s) only with the user present, with IR as fallback; timestamps logged to find
the A13 first-pair delay.

## Decided
- Approach A: keep AutoPair (my call, same as inputs option A; the user did not object).
- Retry starts a new scan (my call; VAVA's Retry does nothing — a bug, not a look).
