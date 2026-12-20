package org.prism.projector.core;

import java.util.Random;

/** Play order of the music list: ALL, ONE or SHUFFLE, as VAVA's loop button cycles them. */
public final class MusicQueue {
    private final int size;
    private final Random random;
    private LoopMode mode;
    private int current;
    private int failures;

    public MusicQueue(int size, LoopMode mode, Random r) {
        this.size = Math.max(0, size);
        this.mode = (mode == LoopMode.ONE || mode == LoopMode.SHUFFLE) ? mode : LoopMode.ALL;
        this.random = r != null ? r : new Random();
        this.current = 0;
    }

    public int current() { return current; }

    public void jump(int i) { if (i >= 0 && i < size) current = i; }

    /** The user's Next: always moves on, even in ONE. */
    public int next() {
        if (size == 0) return -1;
        int n = LoopMode.next(current, size);
        if (n >= 0) current = n;
        return current;
    }

    /** The user's Previous: wraps from 0 to size-1. */
    public int previous() {
        if (size == 0) return -1;
        int n = LoopMode.previous(current, size);
        if (n >= 0) current = n;
        return current;
    }

    /** The item finished by itself. */
    public int completed() {
        if (size == 0) return -1;
        int n = LoopMode.afterCompletion(mode, current, size, random);
        if (n >= 0) current = n;
        return current;
    }

    /** The current item cannot play: the next index to try, or -1 once every item has failed in a row. */
    public int failed() {
        failures++;
        if (size <= 0 || failures >= size) return -1;
        current = LoopMode.next(current, size);
        return current;
    }

    /** An item started playing: the failure count starts over. */
    public void played() { failures = 0; }

    public LoopMode cycle() {
        mode = mode == LoopMode.ALL ? LoopMode.ONE : mode == LoopMode.ONE ? LoopMode.SHUFFLE : LoopMode.ALL;
        return mode;
    }
}
