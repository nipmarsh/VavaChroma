package org.prism.projector.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.Random;
import org.junit.Test;

public class SlideshowTest {
    @Test public void endWithoutRepeatStops() { assertEquals(-1, Slideshow.next(4, 5, false)); }
    @Test public void endWithRepeatWraps() { assertEquals(0, Slideshow.next(4, 5, true)); }
    @Test public void middleMovesOn() { assertEquals(3, Slideshow.next(2, 5, false)); }
    @Test public void emptyIsMinusOne() {
        assertEquals(-1, Slideshow.next(0, 0, true));
        assertEquals(-1, Slideshow.next(0, 0, false));
    }
    @Test public void singleItem() {
        assertEquals(0, Slideshow.next(0, 1, true));
        assertEquals(-1, Slideshow.next(0, 1, false));
    }
    @Test public void intervals() { assertArrayEquals(new int[] {3, 5, 10}, Slideshow.INTERVALS_S); }

    @Test public void randomNeverNoneOrRandom() {
        Random r = new Random(1);
        boolean[] seen = new boolean[Slideshow.Effect.values().length];
        for (int i = 0; i < 100; i++) {
            Slideshow.Effect e = Slideshow.resolve(Slideshow.Effect.RANDOM, r);
            assertNotEquals(Slideshow.Effect.NONE, e);
            assertNotEquals(Slideshow.Effect.RANDOM, e);
            seen[e.ordinal()] = true;
        }
        assertEquals(true, seen[Slideshow.Effect.DISSOLVE.ordinal()]);
        assertEquals(true, seen[Slideshow.Effect.WIPE.ordinal()]);
        assertEquals(true, seen[Slideshow.Effect.BOX.ordinal()]);
    }

    @Test public void fixedEffectsPassThrough() {
        Random r = new Random(1);
        assertEquals(Slideshow.Effect.NONE, Slideshow.resolve(Slideshow.Effect.NONE, r));
        assertEquals(Slideshow.Effect.WIPE, Slideshow.resolve(Slideshow.Effect.WIPE, r));
    }

    @Test public void randomWithoutRandomStillResolves() {
        Slideshow.Effect e = Slideshow.resolve(Slideshow.Effect.RANDOM, null);
        assertNotEquals(Slideshow.Effect.RANDOM, e);
        assertNotEquals(Slideshow.Effect.NONE, e);
    }
}
