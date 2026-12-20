package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import org.junit.Test;

public class LoopModeTest {
    /** VAVA "Repeat once": afterVideoComplete mode 0 only finishes the activity, it never moves to the next item. */
    @Test
    public void onceStopsAfterTheItem() {
        assertEquals(-1, LoopMode.afterCompletion(LoopMode.ONCE, 4, 5, new Random(1)));
        assertEquals(-1, LoopMode.afterCompletion(LoopMode.ONCE, 0, 5, new Random(1)));
    }

    @Test
    public void oneRepeatsTheSameItem() {
        assertEquals(2, LoopMode.afterCompletion(LoopMode.ONE, 2, 5, new Random(1)));
    }

    @Test
    public void allWraps() {
        assertEquals(0, LoopMode.afterCompletion(LoopMode.ALL, 4, 5, new Random(1)));
        assertEquals(3, LoopMode.afterCompletion(LoopMode.ALL, 2, 5, new Random(1)));
    }

    @Test
    public void shuffleStaysInRange() {
        Random r = new Random(1);
        for (int i = 0; i < 50; i++) {
            int n = LoopMode.afterCompletion(LoopMode.SHUFFLE, 0, 5, r);
            assertTrue(n >= 0 && n < 5);
        }
    }

    @Test
    public void emptyListStops() {
        assertEquals(-1, LoopMode.afterCompletion(LoopMode.ALL, 0, 0, new Random(1)));
    }

    @Test
    public void userNextAndPreviousWrap() {
        assertEquals(4, LoopMode.previous(0, 5));
        assertEquals(0, LoopMode.next(4, 5));
        assertEquals(3, LoopMode.next(2, 5));
        assertEquals(1, LoopMode.previous(2, 5));
    }
}
