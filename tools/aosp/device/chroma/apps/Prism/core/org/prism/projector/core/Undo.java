package org.prism.projector.core;

/** Remembers the value before a change so Back can undo it once; commit keeps the change. */
public final class Undo<T> {
    private T previous;

    public void begin(T previous) {
        this.previous = previous;
    }

    /** The value to go back to, once; then null. */
    public T restore() {
        T p = previous;
        previous = null;
        return p;
    }

    /** The value to go back to, kept (null when none): commit once the write back went through. */
    public T peek() {
        return previous;
    }

    public void commit() {
        previous = null;
    }
}
