package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeneralBootChannelSessionTest {
    private static final String G = GeneralStore.GLOBAL, K = GeneralBootChannelSession.KEY;

    @Test
    public void notSetIsLastSignalSource() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(0, new GeneralBootChannelSession(s).open());
        assertTrue(s.writes.isEmpty());
    }

    @Test
    public void outOfListShowsNoCheck() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "9");
        assertEquals(-1, new GeneralBootChannelSession(s).open());
    }

    @Test
    public void chooseWritesPositionAndRefusesOutside() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "2");
        GeneralBootChannelSession b = new GeneralBootChannelSession(s);
        assertEquals(2, b.open());
        assertTrue(b.choose(5));
        assertEquals("5", s.value(G, K));
        assertEquals(5, b.checked());
        assertFalse(b.choose(6));
        assertFalse(b.choose(-1));
        assertEquals(1, s.writes.size());
    }

    @Test
    public void undoRestoresOpenValue() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralBootChannelSession b = new GeneralBootChannelSession(s);
        b.open();
        b.choose(1);
        assertTrue(b.undo());
        assertNull(s.value(G, K));
        GeneralFakeStore s2 = new GeneralFakeStore().with(G, K, "3");
        GeneralBootChannelSession b2 = new GeneralBootChannelSession(s2);
        b2.open();
        b2.choose(0);
        b2.undo();
        assertEquals("3", s2.value(G, K));
    }
}
