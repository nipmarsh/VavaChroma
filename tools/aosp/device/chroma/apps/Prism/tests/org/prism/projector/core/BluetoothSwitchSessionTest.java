package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class BluetoothSwitchSessionTest {
    private final List<String> calls = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();
    private final BluetoothSwitchSession.Out out = new BluetoothSwitchSession.Out() {
        @Override
        public void enable() {
            calls.add("enable");
        }

        @Override
        public void disable() {
            calls.add("disable");
        }

        @Override
        public void log(String line) {
            logs.add(line);
        }
    };

    @Test
    public void openReadsAndWritesNothing() {
        BluetoothSwitchSession on = new BluetoothSwitchSession(BluetoothSwitchSession.STATE_ON, out);
        assertEquals(BluetoothSwitchSession.VIEW_ON, on.view());
        assertTrue(on.checked());
        assertTrue(on.rowsSelectable());
        assertFalse(on.showsSpinner());
        BluetoothSwitchSession off = new BluetoothSwitchSession(BluetoothSwitchSession.STATE_OFF, out);
        assertEquals(BluetoothSwitchSession.VIEW_OFF, off.view());
        assertFalse(off.checked());
        assertFalse(off.rowsSelectable());
        assertTrue(calls.isEmpty());
        assertTrue(logs.get(0).contains("nothing written on open"));
    }

    @Test
    public void transitionalStatesOnOpenCountAsOffLikeIsEnabled() {
        // VAVA attach(): isEnabled() is true only for STATE_ON
        assertEquals(BluetoothSwitchSession.VIEW_OFF,
                new BluetoothSwitchSession(BluetoothSwitchSession.STATE_TURNING_ON, out).view());
        assertEquals(BluetoothSwitchSession.VIEW_OFF,
                new BluetoothSwitchSession(BluetoothSwitchSession.STATE_TURNING_OFF, out).view());
    }

    @Test
    public void clampsUnknownStates() {
        assertEquals(BluetoothSwitchSession.STATE_OFF, BluetoothSwitchSession.clampState(-1));
        assertEquals(BluetoothSwitchSession.STATE_OFF, BluetoothSwitchSession.clampState(99));
        assertEquals(BluetoothSwitchSession.STATE_ON, BluetoothSwitchSession.clampState(12));
        BluetoothSwitchSession s = new BluetoothSwitchSession(1234, out);
        assertEquals(BluetoothSwitchSession.VIEW_OFF, s.view());
        assertFalse(s.onState(1234));
    }

    @Test
    public void stateBroadcastsFollowVavasRefresh() {
        BluetoothSwitchSession s = new BluetoothSwitchSession(BluetoothSwitchSession.STATE_ON, out);
        s.onState(BluetoothSwitchSession.STATE_TURNING_OFF);
        assertTrue(s.showsSpinner());
        assertTrue(s.rowsSelectable());          // VAVA refresh(3): forward rows still selectable
        s.onState(BluetoothSwitchSession.STATE_OFF);
        assertFalse(s.checked());
        assertFalse(s.rowsSelectable());
        s.onState(BluetoothSwitchSession.STATE_TURNING_ON);
        assertTrue(s.showsSpinner());
        assertFalse(s.rowsSelectable());         // VAVA refresh(2): not selectable
        s.onState(BluetoothSwitchSession.STATE_ON);
        assertTrue(s.checked());
        assertTrue(s.rowsSelectable());
        assertTrue(calls.isEmpty());
    }

    @Test
    public void toggleThenCommitCallsTheAdapter() {
        BluetoothSwitchSession s = new BluetoothSwitchSession(BluetoothSwitchSession.STATE_OFF, out);
        assertTrue(s.toggle());
        s.commit(true);
        assertEquals("[enable]", calls.toString());
        assertEquals(BluetoothSwitchSession.VIEW_TURNING_ON, s.view());
        s.onState(BluetoothSwitchSession.STATE_ON);
        assertFalse(s.toggle());
        s.commit(false);
        assertEquals("[enable, disable]", calls.toString());
        assertEquals(BluetoothSwitchSession.VIEW_TURNING_OFF, s.view());
    }

    @Test
    public void undoGoesBackToTheValueReadOnOpen() {
        BluetoothSwitchSession s = new BluetoothSwitchSession(BluetoothSwitchSession.STATE_ON, out);
        assertFalse(s.undo());
        assertTrue(calls.isEmpty());
        s.toggle();
        s.commit(false);
        s.onState(BluetoothSwitchSession.STATE_OFF);
        assertTrue(s.undo());
        assertEquals("[disable, enable]", calls.toString());
        assertTrue(s.checked());
    }
}
