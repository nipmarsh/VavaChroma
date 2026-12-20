package org.prism.projector.core;

/**
 * One stored audio value on one screen: read once when the screen opens, then followed through each write. VAVA's
 * audio screens write on every OK (also when the value is already in use) and nothing on open or Back; this class
 * only says what to write and what the undo (test hook) puts back: the value read on open, as it was stored.
 */
public abstract class AudioValueSession {
    /** Not read yet (or unreadable). */
    public static final int UNREAD = Integer.MIN_VALUE;

    private int open = UNREAD;
    private int current = UNREAD;

    /** True when {@code v} is one of the values the screen offers. */
    public abstract boolean isValid(int v);

    /** The screen opened and read {@code stored} (the raw stored value, kept as is for the undo). */
    public final void open(int stored) {
        open = stored;
        current = stored;
    }

    public final boolean isOpen() {
        return open != UNREAD;
    }

    public final int openValue() {
        return open;
    }

    public final int current() {
        return current;
    }

    /** May {@code v} be written now? Only after the read, and only a value the screen offers. */
    public final boolean accepts(int v) {
        return isOpen() && isValid(v);
    }

    /** The write of {@code v} went through. */
    public final void written(int v) {
        current = v;
    }

    /** The value the undo writes back (the one read on open), or null when nothing changed since. */
    public final Integer undoTarget() {
        if (!isOpen() || current == open) return null;
        return open;
    }
}
