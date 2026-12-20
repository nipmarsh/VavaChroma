package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeneralClockSessionTest {
    private static final String G = GeneralStore.GLOBAL, S = GeneralStore.SYSTEM;

    @Test
    public void openReturnsSystemStateAndWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralClockSession c = new GeneralClockSession(s);
        assertTrue(c.open(true));
        assertFalse(new GeneralClockSession(s).open(false));
        assertTrue(s.writes.isEmpty());
    }

    @Test
    public void onWritesBothKeysInVavasOrder() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralClockSession c = new GeneralClockSession(s);
        c.open(false);
        assertTrue(c.set(true));
        assertEquals("1", s.value(G, GeneralClockSession.GLOBAL_KEY));
        assertEquals("24", s.value(S, GeneralClockSession.SYSTEM_KEY));
        assertEquals("global/general_time_format=1", s.writes.get(0));
        assertTrue(c.set(false));
        assertEquals("0", s.value(G, GeneralClockSession.GLOBAL_KEY));
        assertEquals("12", s.value(S, GeneralClockSession.SYSTEM_KEY));
    }

    @Test
    public void undoRestoresBothRawValues() {
        GeneralFakeStore s = new GeneralFakeStore().with(S, GeneralClockSession.SYSTEM_KEY, "12");
        GeneralClockSession c = new GeneralClockSession(s);
        c.open(false);
        c.set(true);
        assertTrue(c.undo());
        assertEquals("12", s.value(S, GeneralClockSession.SYSTEM_KEY));
        assertNull(s.value(G, GeneralClockSession.GLOBAL_KEY));
    }

    @Test
    public void undoBeforeOpenWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertFalse(new GeneralClockSession(s).undo());
        assertTrue(s.writes.isEmpty());
    }
}
