package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class OneOverlayTest {
    private final List<String> calls = new ArrayList<>();
    private final OneOverlay<String> one = new OneOverlay<>((s, on) -> calls.add(s + (on ? "+" : "-")));

    @Test
    public void childHidesParentAndParentComesBackWhenChildCloses() {
        one.add("settings");
        one.focus("settings");
        one.add("bluetooth");
        one.focus("bluetooth");
        assertFalse(one.isShown("settings"));
        assertTrue(one.isShown("bluetooth"));
        one.remove("bluetooth");
        one.focus("settings");
        assertTrue(one.isShown("settings"));
        assertEquals(List.of("settings-", "settings+"), calls);
    }

    @Test
    public void reportedCase_pairingOverBluetoothOverSettings_onlyTheTopIsDrawn() {
        one.add("settings");
        one.focus("settings");
        one.add("bluetooth");
        one.focus("bluetooth");
        one.add("pairing");                  // the remote pairing window, own task, same process
        one.focus("pairing");
        assertFalse(one.isShown("settings"));
        assertFalse(one.isShown("bluetooth"));
        one.remove("pairing");
        one.focus("bluetooth");              // back from pairing: Bluetooth alone, Settings stays hidden
        assertTrue(one.isShown("bluetooth"));
        assertFalse(one.isShown("settings"));
    }

    @Test
    public void opaqueScreenTakingFocusHidesOverlaysButIsNeverHiddenItself() {
        one.add("inputbar");
        one.focus("inputbar");
        one.focus("home");                   // Home is not an overlay: not in the list
        assertFalse(one.isShown("inputbar"));
        assertFalse(one.isShown("home"));    // unknown screens are never drawn or hidden by us
        assertEquals(List.of("inputbar-"), calls);
    }

    @Test
    public void screenOfAnotherProcessHidesOurs() {
        one.add("image");
        one.focus("image");
        one.blur("image");                   // focus left for the Projection bar of the other process
        assertTrue(one.elsewhere());
        assertFalse(one.isShown("image"));
        one.focus("image");                  // bar closed: Image back
        assertTrue(one.isShown("image"));
    }

    @Test
    public void lateBroadcastNeverHidesTheScreenHoldingTheFocus() {
        one.add("image");
        one.focus("image");                  // quick Back: ours already has the focus again
        assertFalse(one.elsewhere());
        assertTrue(one.isShown("image"));
        assertEquals(List.of(), calls);
    }

    @Test
    public void dialogTakingFocusHidesNothing() {
        one.add("general");
        one.focus("general");
        one.blur("general");                 // a dialog window of the same screen
        assertTrue(one.isShown("general"));
        assertEquals(List.of(), calls);
    }

    @Test
    public void removedScreenGetsNoMoreCalls() {
        one.add("a");
        one.focus("a");
        one.remove("a");
        one.add("b");
        one.focus("b");
        assertEquals(List.of(), calls);
    }

    @Test
    public void countdownOverEverythingHidesEvenTheFocusedPanel() {
        one.add("settings");
        one.focus("settings");
        one.hideAll();                       // the shutdown countdown window is up
        assertFalse(one.isShown("settings"));
        one.uncover();                       // cancelled: the focused panel again
        assertTrue(one.isShown("settings"));
        assertEquals(List.of("settings-", "settings+"), calls);
    }

    @Test
    public void countdownThenFocusBackShowsOnlyTheTop() {
        one.add("settings");
        one.focus("settings");
        one.add("bluetooth");
        one.focus("bluetooth");
        one.hideAll();
        one.blur("bluetooth");               // the countdown took the window focus
        one.uncover();                       // nothing of ours holds the focus: nothing drawn yet
        assertFalse(one.isShown("bluetooth"));
        one.focus("bluetooth");              // the focus is back
        assertTrue(one.isShown("bluetooth"));
        assertFalse(one.isShown("settings"));
    }
}
