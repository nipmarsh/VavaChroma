package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PowerDialTest {
    private static PowerDial selecting(int row) {
        PowerDial d = new PowerDial(row);
        d.focus(true, false); // VAVA: focus on the tile shows the arrows
        assertTrue(d.selecting());
        return d;
    }

    @Test
    public void upFromCloseWrapsTo120() {
        PowerDial d = selecting(0);
        d.key(PowerDial.KEY_UP);
        assertEquals(5, d.position());
        d = selecting(0);
        d.key(PowerDial.KEY_DOWN);
        assertEquals(1, d.position());
    }

    @Test
    public void downFrom120WrapsToClose() {
        PowerDial d = selecting(5);
        d.key(PowerDial.KEY_DOWN);
        assertEquals(0, d.position());
    }

    /** VAVA: Up/Down step the row as soon as the tile is focused, before any OK, arrows shown at once. */
    @Test
    public void focusedTileStepsBeforeTheFirstOk() {
        PowerDial d = new PowerDial(0);
        d.focus(true, false);
        assertTrue(d.selecting());
        d.key(PowerDial.KEY_UP);
        assertEquals(5, d.position());
        d.key(PowerDial.KEY_DOWN);
        d.key(PowerDial.KEY_DOWN);
        assertEquals(1, d.position());
        assertEquals(PowerDial.SET, d.ok()); // arrows already shown: one OK starts it
        assertFalse(d.selecting());
    }

    @Test
    public void focusWithATimerSetHidesTheArrowsAndDoesNotStep() {
        PowerDial d = new PowerDial(2);
        d.focus(true, true);
        assertFalse(d.selecting());
        d.key(PowerDial.KEY_UP);
        assertEquals(2, d.position());
    }

    @Test
    public void focusLostHidesTheArrowsAndStopsStepping() {
        PowerDial d = new PowerDial(2);
        d.focus(true, false);
        d.focus(false, false);
        assertFalse(d.selecting());
        d.key(PowerDial.KEY_DOWN);
        assertEquals(2, d.position());
    }

    @Test
    public void afterCloseTheTileStaysSelectedAndStillSteps() {
        PowerDial d = new PowerDial(0);
        d.focus(true, false);
        assertEquals(PowerDial.CLOSE_TIMER, d.ok());
        assertFalse(d.selecting());
        d.key(PowerDial.KEY_DOWN);
        assertEquals(1, d.position());
        assertEquals(PowerDial.ENTER, d.ok()); // arrows hidden: OK shows them
    }

    @Test
    public void keysOnlyStepWhileSelecting() {
        PowerDial d = new PowerDial(2);
        d.key(PowerDial.KEY_UP);
        d.key(PowerDial.KEY_DOWN);
        assertEquals(2, d.position());
        assertFalse(d.selecting());
    }

    @Test
    public void outOfRangeStoredStartsOnClose() {
        assertEquals(0, new PowerDial(7).position());
        assertEquals(0, new PowerDial(-1).position());
    }

    @Test
    public void firstOkEntersSecondSets() {
        PowerDial d = new PowerDial(0);
        assertEquals(PowerDial.ENTER, d.ok());
        assertTrue(d.selecting());
        d.focus(true, false);
        d.key(PowerDial.KEY_DOWN);
        assertEquals(PowerDial.SET, d.ok());
        assertFalse(d.selecting());
        assertEquals(1, d.position());
    }

    @Test
    public void okOnCloseClosesTimer() {
        PowerDial d = selecting(0);
        assertEquals(PowerDial.CLOSE_TIMER, d.ok());
        assertFalse(d.selecting());
    }

    @Test
    public void backWithTimerFocusesCancel() {
        assertEquals(PowerDial.FOCUS_CANCEL, new PowerDial(2).back(false, true));
    }

    @Test
    public void backOnCancelFinishes() {
        assertEquals(PowerDial.FINISH, new PowerDial(2).back(true, true));
    }

    @Test
    public void backWithoutTimerFinishes() {
        assertEquals(PowerDial.FINISH, new PowerDial(0).back(false, false));
    }

    @Test
    public void backWhileSelectingFollowsTheSameRulesAndKeepsTheSelection() {
        PowerDial d = selecting(3);
        assertEquals(PowerDial.FINISH, d.back(false, false));
        assertEquals(PowerDial.FOCUS_CANCEL, d.back(false, true));
        assertEquals(PowerDial.FINISH, d.back(true, true));
        assertTrue(d.selecting());
        assertEquals(3, d.position());
    }

    /** OK that reaches the dial while the tile is not focused (the test hook) must not make it steppable. */
    @Test
    public void okWithoutFocusDoesNotFocusTheTile() {
        PowerDial d = new PowerDial(0);
        assertEquals(PowerDial.ENTER, d.ok());
        assertFalse(d.focused());
        d.key(PowerDial.KEY_DOWN);
        assertEquals(0, d.position());
    }
}
