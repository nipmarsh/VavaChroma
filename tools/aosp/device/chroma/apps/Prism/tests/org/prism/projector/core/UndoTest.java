package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class UndoTest {
    @Test
    public void backRestoresOnce() {
        Undo<Integer> u = new Undo<>();
        u.begin(5);
        assertEquals(Integer.valueOf(5), u.restore());
        assertNull(u.restore());
    }

    @Test
    public void commitClears() {
        Undo<Integer> u = new Undo<>();
        u.begin(5);
        u.commit();
        assertNull(u.restore());
    }

    @Test
    public void nothingBegunRestoresNull() {
        assertNull(new Undo<String>().restore());
    }

    @Test
    public void peekKeepsTheValueUntilCommit() {
        // a write that fails must not consume the undo: peek, write, commit only when the write went through
        Undo<Integer> u = new Undo<>();
        u.begin(5);
        assertEquals(Integer.valueOf(5), u.peek());
        assertEquals(Integer.valueOf(5), u.peek());
        u.commit();
        assertNull(u.peek());
        assertNull(new Undo<String>().peek());
    }
}
