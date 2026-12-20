package org.prism.projector.core;

/** The four projection (mirror) types the projector accepts; position in the list equals the value. */
public final class ProjectionMode {
    private ProjectionMode() {}

    private static final int[] VALUES = {0, 1, 2, 3};

    public static int[] values() {
        return VALUES.clone();
    }

    public static boolean isValid(int value) {
        for (int v : VALUES) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }

    /**
     * The mode in use after a write: the Settings value read back after it (VAVA's source of truth) when it is one of
     * the four, also when the write failed because it differs from the mode asked for; otherwise (-1: nothing stored
     * or unreadable) the mode in use before the write.
     */
    public static int afterWrite(int current, int stored) {
        return isValid(stored) ? stored : current;
    }
}
