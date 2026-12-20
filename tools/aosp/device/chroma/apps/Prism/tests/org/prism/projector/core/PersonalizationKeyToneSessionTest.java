package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class PersonalizationKeyToneSessionTest {
    private static final class Fake implements PersonalizationKeyToneSession.Store {
        int value;
        boolean failWrites;
        final List<Integer> writes = new ArrayList<>();

        Fake(int v) {
            value = v;
        }

        @Override
        public int read() {
            return value;
        }

        @Override
        public boolean write(int v) {
            if (failWrites) return false;
            writes.add(v);
            value = v;
            return true;
        }
    }

    @Test
    public void openReadsAndWritesNothing() {
        Fake f = new Fake(0);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        assertFalse(s.open());
        assertTrue(f.writes.isEmpty());
        f.value = 7;                       // any non-zero value counts as on, as in VAVA
        assertTrue(s.open());
        assertTrue(f.writes.isEmpty());
    }

    @Test
    public void toggleWritesZeroOrOneEveryTime() {
        Fake f = new Fake(1);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        s.open();
        assertTrue(s.toggle());
        assertFalse(s.isOn());
        assertTrue(s.toggle());
        assertTrue(s.isOn());
        assertTrue(s.set(true));           // same value again: VAVA still writes
        assertEquals(java.util.Arrays.asList(0, 1, 1), f.writes);
    }

    @Test
    public void undoPutsBackTheValueReadOnOpenAndSkipsWhenEqual() {
        Fake f = new Fake(1);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        s.open();
        assertTrue(s.undo(false));         // nothing changed: nothing written
        assertTrue(f.writes.isEmpty());
        s.set(false);
        assertEquals(0, f.value);
        assertTrue(s.undo(false));
        assertEquals(1, f.value);
        assertTrue(s.isOn());
        assertTrue(s.undo(true));          // forced: written even when equal
        assertEquals(java.util.Arrays.asList(0, 1, 1), f.writes);
    }

    @Test
    public void failedWriteKeepsTheCurrentValue() {
        Fake f = new Fake(1);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        s.open();
        f.failWrites = true;
        assertFalse(s.toggle());
        assertTrue(s.isOn());
    }

    @Test
    public void unopenedSessionWritesNothing() {
        Fake f = new Fake(1);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        assertFalse(s.set(false));
        assertTrue(f.writes.isEmpty());
    }

    @Test
    public void refreshKeepsTheUndoBaseline() {
        Fake f = new Fake(1);
        PersonalizationKeyToneSession s = new PersonalizationKeyToneSession(f);
        s.open();
        f.value = 0;
        assertFalse(s.refresh());
        assertTrue(s.openValue());
        assertTrue(s.undo(false));
        assertEquals(1, f.value);
    }
}
