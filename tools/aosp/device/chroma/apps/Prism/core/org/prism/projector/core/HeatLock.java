package org.prism.projector.core;

/**
 * Says whether the light screen must refuse changes because the projector may be in its heat warning.
 *
 * <p>The warning is SmcService's MonitorService reaching temperature level {@link #WARNING_LEVEL}; it then
 * starts ProjectorSettings' TempWarningActivity, which lowers the light current. Nothing tells the end of
 * the warning, so this lock follows the temperatures that MonitorService itself reads ({@code AT+Temperature?},
 * every 5 s, sent to every SmcService event client), with VAVA's level-5 values. The values and where they
 * come from: design "Hardware safety rules", finding of task 3.
 *
 * <p>Conservative on purpose: locked at start (VAVA may already be at level 5); locked by one reading at a
 * level-5 entry value or with any sensor in error (a negative value); locked when the last reading is older
 * than {@link #STALE_MS}; unlocked only after {@link #COOL_READINGS} fresh readings in a row each at or below
 * every level-5 exit value (any three in a row hold one of VAVA's two-reading averages). After a gap, the count
 * starts again. Times are from one monotonic clock (e.g. SystemClock.elapsedRealtime()); a time going back
 * counts as stale. Not thread-safe: call it from one thread.
 */
public final class HeatLock {
    /** MonitorService's level at which the heat warning starts (6 powers the projector off). */
    public static final int WARNING_LEVEL = 5;

    /** Level-5 entry: from level 4 when an average reaches one of these (CW: at once from any level). */
    public static final int ENTER_ENV = 38;
    public static final int ENTER_DMD = 62;
    public static final int ENTER_RED = 48;
    public static final int ENTER_BLUE = 69;
    public static final int ENTER_CW = 92;

    /** Level-5 exit: all of these at once (red: VAVA also checks 45, which 43 already covers). */
    public static final int EXIT_ENV = 32;
    public static final int EXIT_DMD = 54;
    public static final int EXIT_RED = 43;
    public static final int EXIT_BLUE = 62;
    public static final int EXIT_CW = 80;

    /**
     * Any negative value is a sensor error. VAVA sends -99, but keeps only 2 characters of NtcDmd1 ("-9"); the
     * reply parser must also map a missing or unparsable field to a negative value.
     */
    public static final int SENSOR_ERROR = -99;

    /** Cool readings in a row needed to unlock. */
    public static final int COOL_READINGS = 3;

    /** MonitorService polls every 5000 ms (MonitorService$1.smali:93); 3 polls without a reading = stale. */
    public static final long POLL_MS = 5000;
    public static final long STALE_MS = 3 * POLL_MS;

    private boolean signal;
    private boolean hot;
    private int coolInARow;
    private boolean haveReading;
    private boolean sawHot;          // a level-5 entry value or a sensor error since the reset or the last unlock
    private long lastReadingMs;

    public HeatLock() {
        reset();
    }

    /** Back to the start state: locked until {@link #COOL_READINGS} fresh cool readings. */
    public void reset() {
        hot = true;
        coolInARow = 0;
        haveReading = false;
        sawHot = false;
    }

    /** An outside sign of the warning (e.g. TempWarningActivity in front). Adds to the temperature lock. */
    public void onSignal(boolean warningActive) {
        signal = warningActive;
    }

    /** One {@code AT+Temperature?} reading, in VAVA's order, in °C, at {@code nowMs}. Green is not used by
     *  VAVA's levels but its error is. */
    public void onTemperatures(int cw, int dmd, int red, int green, int blue, int env, long nowMs) {
        if (stale(nowMs)) {
            hot = true;
            coolInARow = 0;
        }
        haveReading = true;
        lastReadingMs = nowMs;
        boolean error = cw < 0 || dmd < 0 || red < 0 || green < 0 || blue < 0 || env < 0;
        boolean enter = env >= ENTER_ENV || dmd >= ENTER_DMD || red >= ENTER_RED || blue >= ENTER_BLUE
                || cw >= ENTER_CW;
        if (error || enter) {
            hot = true;
            sawHot = true;
            coolInARow = 0;
            return;
        }
        boolean cool = env <= EXIT_ENV && dmd <= EXIT_DMD && red <= EXIT_RED && blue <= EXIT_BLUE
                && cw <= EXIT_CW;
        if (!cool) {
            coolInARow = 0;
            return;
        }
        if (++coolInARow >= COOL_READINGS) {
            hot = false;
            sawHot = false;
        }
    }

    /** The state now, as an immutable copy: {@link View} answers like this lock at any later time. */
    public View view() {
        return new View(signal, hot, sawHot, haveReading, lastReadingMs);
    }

    /**
     * An immutable copy of the lock's state; its answers depend only on the copy and the time asked, so it can be
     * read from any thread without the lock (HeatGate publishes one after each change).
     */
    public static final class View {
        private final boolean signal, hot, sawHot, haveReading;
        private final long lastReadingMs;

        View(boolean signal, boolean hot, boolean sawHot, boolean haveReading, long lastReadingMs) {
            this.signal = signal;
            this.hot = hot;
            this.sawHot = sawHot;
            this.haveReading = haveReading;
            this.lastReadingMs = lastReadingMs;
        }

        private boolean stale(long nowMs) {
            if (!haveReading) return true;
            long age = nowMs - lastReadingMs;
            return age < 0 || age > STALE_MS;
        }

        /** See {@link HeatLock#starting}. */
        public boolean starting(long nowMs) {
            return !signal && !sawHot && locked(nowMs);
        }

        public boolean locked(long nowMs) {
            return source(nowMs) != null;
        }

        /** See {@link HeatLock#source}. */
        public String source(long nowMs) {
            if (signal) return "signal";
            if (!haveReading) return "stale";
            if (hot) return "temperature";
            if (stale(nowMs)) return "stale";
            return null;
        }
    }

    private boolean stale(long nowMs) {
        return !haveReading || nowMs - lastReadingMs < 0 || nowMs - lastReadingMs > STALE_MS;
    }

    /**
     * Locked only because it is starting: no reading yet, or not yet {@link #COOL_READINGS} cool readings after the
     * reset, a gap or the last unlock, with no warning signal and no level-5 entry value or sensor error seen since.
     * The light screen may hold a key press in this state instead of refusing it at once
     * ({@link LightSession#START_HOLD_MS}); it still sends only once {@link #locked} is false.
     */
    public boolean starting(long nowMs) {
        return view().starting(nowMs);
    }

    public boolean locked(long nowMs) {
        return view().locked(nowMs);
    }

    /** Why it is locked: {@code "signal"}, {@code "temperature"}, {@code "stale"} (no reading yet, or none
     *  recent; a gap needs fresh cool readings again, shown as "temperature" until then),
     *  or null when not locked. */
    public String source(long nowMs) {
        return view().source(nowMs);
    }
}
