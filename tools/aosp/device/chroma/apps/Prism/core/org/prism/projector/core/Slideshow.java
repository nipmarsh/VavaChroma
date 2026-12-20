package org.prism.projector.core;

import java.util.Random;

/** Photo slideshow rules: transition effects, intervals and the next index. */
public final class Slideshow {
    private Slideshow() {}

    public enum Effect { NONE, DISSOLVE, WIPE, BOX, RANDOM }

    /** Seconds each photo stays, as the settings offer them. */
    public static final int[] INTERVALS_S = {3, 5, 10};

    private static final Effect[] CONCRETE = {Effect.DISSOLVE, Effect.WIPE, Effect.BOX};

    /** RANDOM becomes one of DISSOLVE, WIPE or BOX; any other effect is returned as it is. */
    public static Effect resolve(Effect e, Random r) {
        if (e != Effect.RANDOM) return e;
        return CONCRETE[(r != null ? r : new Random()).nextInt(CONCRETE.length)];
    }

    /** Index after {@code index}, wrapping to 0 when {@code repeat}; -1 at the end without repeat or when empty. */
    public static int next(int index, int size, boolean repeat) {
        if (size <= 0) return -1;
        int n = index + 1;
        if (n < size) return n;
        return repeat ? 0 : -1;
    }
}
