package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BtMouseStateTest {
    private static final byte[] ON = {0x4D, 0x53, 0x01}, OFF = {0x4D, 0x53, 0x00};

    @Test
    public void readsTheRemotesValueAsVavaDoes() {
        assertEquals(Boolean.TRUE, BtMouseState.parse(ON));
        assertEquals(Boolean.FALSE, BtMouseState.parse(OFF));
        assertNull(BtMouseState.parse(null));
        assertNull(BtMouseState.parse(new byte[0]));
    }

    @Test
    public void vavaHexText() {
        // BluetoothLeService.broadcastUpdate + BtMouseUtil.replaceBlank: raw text, then "%02X " per byte, blanks out
        assertEquals("MS\u00014D5301", BtMouseState.vavaText(ON));
    }

    @Test
    public void theUserBugReopeningShowsTheValueTheRemoteHolds() {
        BtMouseState s = new BtMouseState();
        assertFalse(s.shown());                 // nothing read yet: VAVA's row starts off
        s.written(ON, true);                    // switch on, the write is acknowledged
        assertTrue(s.shown());
        // the user leaves the menu and comes back: a new GATT client reads the characteristic again
        s.read(ON);
        assertTrue("switch must show on after reopening", s.shown());
    }

    @Test
    public void readOverridesWhatWasShown() {
        BtMouseState s = new BtMouseState();
        s.written(ON, true);
        s.read(OFF);                            // the remote lost it (battery out): the read is the truth
        assertFalse(s.shown());
    }

    @Test
    public void refusedWriteKeepsTheLastKnownValue() {
        BtMouseState s = new BtMouseState();
        s.read(OFF);
        s.written(ON, false);
        assertFalse(s.shown());
        assertTrue(s.known());
    }

    @Test
    public void emptyReadChangesNothing() {
        BtMouseState s = new BtMouseState();
        s.read(ON);
        s.read(null);
        assertTrue(s.shown());
    }
}
