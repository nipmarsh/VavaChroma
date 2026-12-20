package org.prism.projector.core;

/** A-B repeat: first press sets A, second sets B (at least 1 s later) and loops, third clears. */
public final class AbRepeat {
    public enum State { OFF, A_SET, ON }

    private static final long MIN_SPAN_MS = 1000;
    private State state = State.OFF;
    private long a;
    private long b;

    public State state() {
        return state;
    }

    public State press(long posMs, long durationMs) {
        switch (state) {
            case OFF:
                if (durationMs > 0) {
                    a = posMs;
                    state = State.A_SET;
                }
                break;
            case A_SET:
                if (posMs >= a + MIN_SPAN_MS) {
                    b = posMs;
                    state = State.ON;
                }
                break;
            default:
                state = State.OFF;
        }
        return state;
    }

    /** Where to jump now, or -1 when no jump is due. */
    public long seekTarget(long posMs) {
        return state == State.ON && posMs >= b ? a : -1;
    }
}
