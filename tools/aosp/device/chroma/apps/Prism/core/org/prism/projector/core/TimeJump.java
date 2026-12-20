package org.prism.projector.core;

/** "Go to time" input. */
public final class TimeJump {
    private TimeJump() {}

    public static long toMs(int h, int m, int s) {
        return ((h * 60L + m) * 60L + s) * 1000L;
    }

    /** Within 0..max(0, duration - 1000). */
    public static long clamp(long ms, long durationMs) {
        long max = Math.max(0, durationMs - 1000);
        return Math.max(0, Math.min(ms, max));
    }
}
