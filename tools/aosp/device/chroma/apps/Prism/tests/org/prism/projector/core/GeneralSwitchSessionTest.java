package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeneralSwitchSessionTest {
    private static final String G = GeneralStore.GLOBAL;

    @Test
    public void defaultsAreVavas() {
        assertEquals(0, GeneralSwitchSession.defaultOf(GeneralSwitchSession.AUTO_SWITCH));
        assertEquals(1, GeneralSwitchSession.defaultOf(GeneralSwitchSession.EYE_PROTECTION));
        assertEquals(1, GeneralSwitchSession.defaultOf(GeneralSwitchSession.LIGHT_EFFECT));
    }

    @Test
    public void openReadsWithDefaultAndWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertFalse(new GeneralSwitchSession(s, GeneralSwitchSession.AUTO_SWITCH, 0).open());
        assertTrue(new GeneralSwitchSession(s, GeneralSwitchSession.EYE_PROTECTION, 1).open());
        s.with(G, GeneralSwitchSession.EYE_PROTECTION, "0");
        assertFalse(new GeneralSwitchSession(s, GeneralSwitchSession.EYE_PROTECTION, 1).open());
        s.with(G, GeneralSwitchSession.EYE_PROTECTION, "junk");      // Settings.getInt: not a number = default
        assertTrue(new GeneralSwitchSession(s, GeneralSwitchSession.EYE_PROTECTION, 1).open());
        s.with(G, GeneralSwitchSession.EYE_PROTECTION, "2");         // VAVA: != 0 is on
        assertTrue(new GeneralSwitchSession(s, GeneralSwitchSession.EYE_PROTECTION, 1).open());
        assertTrue(s.writes.isEmpty());
    }

    @Test
    public void setWritesOneOrZero() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralSwitchSession w = new GeneralSwitchSession(s, GeneralSwitchSession.AUTO_SWITCH, 0);
        w.open();
        assertTrue(w.set(true));
        assertEquals("1", s.value(G, GeneralSwitchSession.AUTO_SWITCH));
        assertTrue(w.isOn());
        assertTrue(w.changed());
        assertTrue(w.set(false));
        assertEquals("0", s.value(G, GeneralSwitchSession.AUTO_SWITCH));
    }

    @Test
    public void undoPutsBackTheValueReadOnOpenEvenNotSet() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralSwitchSession w = new GeneralSwitchSession(s, GeneralSwitchSession.AUTO_SWITCH, 0);
        w.open();
        w.set(true);
        assertTrue(w.undo());
        assertNull(s.value(G, GeneralSwitchSession.AUTO_SWITCH));
        assertFalse(w.changed());
        s.with(G, GeneralSwitchSession.LIGHT_EFFECT, "0");
        GeneralSwitchSession l = new GeneralSwitchSession(s, GeneralSwitchSession.LIGHT_EFFECT, 1);
        l.open();
        l.set(true);
        l.undo();
        assertEquals("0", s.value(G, GeneralSwitchSession.LIGHT_EFFECT));
    }

    @Test
    public void undoBeforeOpenWritesNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertFalse(new GeneralSwitchSession(s, GeneralSwitchSession.AUTO_SWITCH, 0).undo());
        assertTrue(s.writes.isEmpty());
    }

    @Test
    public void failedWriteIsReported() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralSwitchSession w = new GeneralSwitchSession(s, GeneralSwitchSession.AUTO_SWITCH, 0);
        w.open();
        s.fail = true;
        assertFalse(w.set(true));
    }

    @Test
    public void onlyZeroAndOneAreValid() {
        assertTrue(GeneralSwitchSession.valid(0));
        assertTrue(GeneralSwitchSession.valid(1));
        assertFalse(GeneralSwitchSession.valid(2));
        assertFalse(GeneralSwitchSession.valid(-1));
    }
}
