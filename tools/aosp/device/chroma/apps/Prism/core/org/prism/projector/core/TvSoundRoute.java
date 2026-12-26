package org.prism.projector.core;

/**
 * When the HDMI / TV sound goes to Bluetooth headphones, no Android. That sound never passes through Android: the chip
 * plays it on the projector's speakers by itself, so it has to be fetched for the headphones (VAVA's Android 9 did it
 * inside its audio driver, with a Bluetooth part that Android 16 does not have). The speakers are silent as long as the
 * headphones are in use, with or without the TV app (user, 2026-12-25).
 */
public final class TvSoundRoute {
    public static final int NOTHING = 0, START = 1, STOP = 2;
    /** After a start that failed. */
    public static final long RETRY_MS = 5000;

    private boolean on, tried, headphones;
    private long next;

    /** What to do now. {@code headphones}: media sound goes to Bluetooth; {@code tv}: the TV app is on the screen. */
    public int step(boolean headphones, boolean tv, long now) {
        boolean want = headphones && tv;
        if (want == on) return NOTHING;
        if (on) return STOP;
        return !tried || now >= next ? START : NOTHING;
    }

    public void started(boolean ok, long now) {
        on = ok;
        tried = !ok;
        next = now + RETRY_MS;
    }

    /** Stopped by us, or gone with the sound system. */
    public void stopped() {
        on = false;
        tried = false;
    }

    public boolean on() {
        return on;
    }

    /** Keep looking: it is on, or the headphones have not been seen leaving yet. */
    public boolean busy() {
        return on || headphones;
    }

    /** True once each time headphones arrive: the projector's speakers are silent from then on, whatever plays. */
    public boolean arrived(boolean headphones) {
        return headphones && !this.headphones;
    }

    /** Asked last, it remembers. True once each time the headphones leave: the speakers must then get back their own level, not the headphones'. */
    public boolean left(boolean headphones) {
        boolean left = this.headphones && !headphones;
        this.headphones = headphones;
        return left;
    }

    /** The driver's speaker level 0..100 for a volume step. */
    public static int level(int index, int max, boolean muted) {
        if (muted || max <= 0 || index <= 0) return 0;
        return Math.min(100, Math.round(index * 100f / max));
    }
}
