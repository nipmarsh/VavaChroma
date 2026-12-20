package org.prism.projector.core;

/**
 * The 10 second warning before the timed shutdown (VAVA PowerMenu {@code ShutdownDialog}), plain Java: no Android, no
 * threads. The caller's {@link Host} owns the 1 s tick (it calls {@link #second()} after each {@code scheduleSecond}).
 *
 * <p>{@link #start()} shows 10; every {@link #second()} counts one down and shows it; the call that reaches 0 ends
 * the countdown exactly once. First {@link Host#stillArmed()} must say that the same timer is still armed (row not 0
 * and the same start time as when the countdown began); false, or a read that throws, ends it quietly through
 * {@link Host#notArmed()} (never a turn off). Then: {@link Host#turnOff()} (VAVA first stores {@code general_timing_on_standby} = 0, which
 * the Host does before it does anything else), or {@link Host#dryRunDone()} when {@link Host#dryRun()} says so. The
 * dry-run answer is asked at that moment, not before, and fails closed: if asking throws, it is a dry run (the
 * projector is never switched off on a doubt). {@link #cancel()} before 0 stops everything and calls
 * {@link Host#cancelled()}; after the end it does nothing.
 * A longer warning (a source went to sleep: SourceStandbyService) gives its own number of seconds.
 */
public final class ShutdownCountdown {
    public static final int START = 10;

    public interface Host {
        /** The number on the panel. */
        void show(int seconds);
        /** Reached 0 for real: the one place the Turn Off is asked for (the Host stores row 0 first). */
        void turnOff();
        /** The same timer is still armed (stored row != 0 and the stored start is the counted one); may throw. */
        boolean stillArmed();
        /** Reached 0 but the timer is no longer armed (or could not be read): close quietly, switch nothing off. */
        void notArmed();
        /** True while the test hook asks for a dry run; may throw (treated as true). */
        boolean dryRun();
        /** Reached 0 in a dry run: nothing is switched off (the Host stores row 0 first, as the real path). */
        void dryRunDone();
        /** Cancel was pressed before 0. */
        void cancelled();
        /** Call {@link ShutdownCountdown#second()} again in 1000 ms. */
        void scheduleSecond();
    }

    private final Host host;
    private final int from;
    private int left;
    private boolean running, finished;

    public ShutdownCountdown(Host host) {
        this(host, START);
    }

    public ShutdownCountdown(Host host, int from) {
        this.host = host;
        this.from = from;
    }

    public void start() {
        if (running || finished) return;
        running = true;
        left = from;
        host.show(left);
        host.scheduleSecond();
    }

    public void second() {
        if (!running) return;
        left--;
        if (left > 0) {
            host.show(left);
            host.scheduleSecond();
            return;
        }
        running = false;
        finished = true;
        boolean armed;
        try {
            armed = host.stillArmed();
        } catch (RuntimeException e) {
            armed = false; // fail closed
        }
        if (!armed) {
            host.notArmed();
            return;
        }
        boolean dry;
        try {
            dry = host.dryRun();
        } catch (RuntimeException e) {
            dry = true; // fail closed
        }
        if (dry) host.dryRunDone(); else host.turnOff();
    }

    public void cancel() {
        if (!running) return;
        running = false;
        finished = true;
        host.cancelled();
    }

    /** Ends it without telling the Host anything (the Host itself is closing it: timer changed or closed). */
    public void abandon() {
        running = false;
        finished = true;
    }

    public boolean running() {
        return running;
    }
}
