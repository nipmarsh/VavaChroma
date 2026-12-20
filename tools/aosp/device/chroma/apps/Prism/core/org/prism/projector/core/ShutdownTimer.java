package org.prism.projector.core;

import java.util.function.LongSupplier;

/**
 * The shutdown timer's countdown (VAVA PowerMenu {@code TimerService}), plain Java: no Android, no threads. The
 * caller's {@link Host} owns the one 5 s tick (it calls {@link #tick()} after each {@code schedule}).
 *
 * <p>Keys: Global {@code general_timing_on_standby} (row 0..5) and {@code power_shutdown_timer_start} (ms), the same
 * as VAVA. Commands: INIT (menu opens with no timer, or at start: a missing start returns quietly), CHANGE (a new
 * timer was just started: count from 0), CLOSE (stop, row 0, "-1" in tv_timer_power_off_timer_values), UPDATE (menu
 * opened: resume from the stored start). A start in the future, a start of 0 on UPDATE, a passed time above the timer
 * or a row outside 0..5 close the timer; passed exactly equal to the timer is due.
 */
public final class ShutdownTimer {
    public static final int INIT = 0, CHANGE = 1, CLOSE = 2, UPDATE = 3;
    public static final long TICK_MS = 5000;
    public static final String OFF_VALUES_KEY = "tv_timer_power_off_timer_values";

    public interface Host {
        void schedule(long delayMs);
        void unschedule();
        /** The dial: row, sweep angle in degrees (passed / timer * 360), milliseconds left. */
        void progress(int position, int angle, long remainingMs);
        /** The timer ran out: show the 10 s countdown dialog. */
        void due();
        /** The timer is off (dial back to Close). */
        void closed();
    }

    private final GeneralStore store;
    private final LongSupplier wallClockMs;
    private final Host host;
    private int position;
    private long timerMs, passed, countedStart;
    /** One timer start fires due() at most once; cleared only by CHANGE (a new start) or CLOSE. */
    private boolean dueReported;

    public ShutdownTimer(GeneralStore store, LongSupplier wallClockMs, Host host) {
        this.store = store;
        this.wallClockMs = wallClockMs;
        this.host = host;
    }

    public int position() {
        return position;
    }

    public long passedMs() {
        return passed;
    }

    public void command(int what) {
        switch (what) {
            case INIT: init(); break;
            case CHANGE: change(); break;
            case CLOSE: close(); break;
            case UPDATE: update(); break;
            default: break;
        }
    }

    /**
     * One 5 s step of the loop. The step adds {@link #TICK_MS}, or more when the wall clock says more time went by
     * since the stored start: the host's tick (a Handler, on uptime) stops while the device sleeps (e.g. after Turn
     * Off Screen), so counting ticks alone would turn off later than set. Never less than one step (a wall clock set
     * back does not stop the count), never past the timer.
     */
    public void tick() {
        if (timerMs <= 0) return;
        long byClock = countedStart > 0 ? wallClockMs.getAsLong() - countedStart : -1;
        passed = byClock > passed + TICK_MS ? Math.min(byClock, timerMs) : passed + TICK_MS;
        report();
        if (passed >= timerMs) {
            fireDue();
        } else {
            host.schedule(TICK_MS);
        }
    }

    private int storedRow() {
        return GeneralStore.intOf(store.get(GeneralStore.GLOBAL, GeneralTimerSession.KEY), 0);
    }

    private void init() {
        int row = storedRow();
        if (row == 0) {
            reset();
            host.unschedule();
            host.closed();
            return;
        }
        if (!GeneralTimerSession.valid(row)) { close(); return; }
        long start = startMs();
        if (start == 0) return; // VAVA: no start time, nothing to do (no close)
        resume(row, start);
    }

    private void change() {
        host.unschedule();
        int row = storedRow();
        if (!GeneralTimerSession.valid(row) || row == 0) { close(); return; }
        position = row;
        timerMs = GeneralTimerSession.TIMEOUT_MS[row];
        passed = 0;
        countedStart = startMs();
        dueReported = false;
        host.schedule(TICK_MS);
        report();
    }

    private void update() {
        int row = storedRow();
        if (row == 0 || !GeneralTimerSession.valid(row)) { close(); return; }
        long start = startMs();
        if (start <= 0) { close(); return; }
        resume(row, start);
    }

    private void resume(int row, long start) {
        host.unschedule();
        long timer = GeneralTimerSession.TIMEOUT_MS[row];
        long now = wallClockMs.getAsLong() - start;
        if (now < 0 || now > timer) { close(); return; }
        if (dueReported) { timerMs = 0; return; } // the warning for this start is already up
        position = row;
        timerMs = timer;
        passed = now;
        countedStart = start;
        if (now == timer) {
            fireDue();
            return;
        }
        report();
        host.schedule(TICK_MS);
    }

    private void close() {
        reset();
        host.unschedule();
        store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0");
        store.put(GeneralStore.GLOBAL, OFF_VALUES_KEY, "-1");
        host.closed();
    }

    /** Re-reads the store first: a cancel written without a message (row 0, other start) closes quietly. */
    private void fireDue() {
        if (storedRow() == 0 || startMs() != countedStart) { close(); return; }
        timerMs = 0;
        dueReported = true;
        host.due();
    }

    private void reset() {
        dueReported = false;
        position = 0;
        timerMs = 0;
        passed = 0;
    }

    private long startMs() {
        String s = store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY);
        if (s == null) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void report() {
        host.progress(position, (int) (passed * 360 / timerMs), timerMs - passed);
    }
}
