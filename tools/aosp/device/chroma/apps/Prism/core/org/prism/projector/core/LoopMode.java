package org.prism.projector.core;

import java.util.Random;

/** What happens when an item finishes, and the user's Next/Previous. */
public enum LoopMode {
    ONCE, ONE, ALL, SHUFFLE;

    /**
     * Index to play after an item completes, or -1 to stop.
     * ONCE follows VAVA's XMVideoPlayer (VideoDisplayView.afterVideoComplete, mode 0 = finish the player):
     * "Repeat once" never moves on to the next item.
     */
    public static int afterCompletion(LoopMode m, int index, int size, Random r) {
        if (size <= 0) return -1;
        switch (m) {
            case ONCE: return -1;
            case ONE: return index;
            case ALL: return (index + 1) % size;
            default: return r.nextInt(size);
        }
    }

    public static int next(int index, int size) {
        return size <= 0 ? -1 : (index + 1) % size;
    }

    public static int previous(int index, int size) {
        return size <= 0 ? -1 : (index - 1 + size) % size;
    }
}
