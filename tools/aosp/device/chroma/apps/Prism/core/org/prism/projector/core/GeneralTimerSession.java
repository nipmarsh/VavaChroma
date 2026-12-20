package org.prism.projector.core;

import java.util.function.LongSupplier;

/**
 * Booting/Shutdown Settings > Shutdown timer (VAVA TimingFragment): Close, 15, 30, 60, 90, 120 minutes. The check
 * mark and first focus are on {@code Settings.Global general_timing_on_standby} (row position, 0 when not set). OK on
 * a row stores its position; on Close VAVA then starts its TimerService with
 * {@code timer-service = 2} (stop; here Prism's own ShutdownTimerService), otherwise it stores {@code power_shutdown_timer_start} = now (ms) and starts it
 * with {@code timer-service = 1} (count down from now). The countdown and its warning dialog are Prism's own
 * ShutdownTimerService and ShutdownCountdownOverlay (the shutdown itself is asked for through the framework op and
 * runs VAVA's ShutDownService): this screen only writes Settings and starts that service, as VAVA's screen does. Nothing is
 * written on open or Back.
 *
 * <p>{@link #undo()} puts both stored values back exactly as read on open and restarts the service the same way
 * (stop for Close, else count down from the original start time, so a countdown that was running resumes where it
 * was).
 */
public final class GeneralTimerSession {
    public static final String KEY = "general_timing_on_standby";
    public static final String START_KEY = "power_shutdown_timer_start";
    /** The test scripts' dry-run flag ("1": the countdown ends without turning off); a timer started by a person clears it. */
    public static final String DRY_RUN_KEY = "prism_power_dry_run";
    /** VAVA's shut_down_timeout_values, by row. */
    public static final long[] TIMEOUT_MS = {-1, 900000, 1800000, 3600000, 5400000, 7200000};
    /** VAVA's array_shutdown_timer_menu numbers ("Close" for row 0). */
    public static final String[] MINUTES = {null, "15", "30", "60", "90", "120"};
    /** The "timer-service" extra of VAVA's TimerService: 1 = (re)start the countdown, 2 = stop it. */
    public static final int SERVICE_CHANGE = 1, SERVICE_CLOSE = 2;

    /** Starts the timer service with the "timer-service" extra; false when it could not be started. */
    public interface TimerService {
        boolean send(int what);
    }

    private final GeneralStore store;
    private final TimerService service;
    private final LongSupplier clock;
    private String opened, openedStart;
    private boolean isOpen;
    private boolean clearedDryRun, dryRunClearFailed;

    public GeneralTimerSession(GeneralStore store, TimerService service, LongSupplier clock) {
        this.store = store;
        this.service = service;
        this.clock = clock;
    }

    /** Reads both values (kept for undo); returns the checked row, -1 when none. */
    public int open() {
        opened = store.get(GeneralStore.GLOBAL, KEY);
        openedStart = store.get(GeneralStore.GLOBAL, START_KEY);
        isOpen = true;
        return checked();
    }

    /** The checked row now (-1 when the stored value is outside the list: VAVA would show no row). */
    public int checked() {
        int v = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, KEY), 0);
        return valid(v) ? v : -1;
    }

    public static boolean valid(int position) {
        return position >= 0 && position < TIMEOUT_MS.length;
    }

    public String opened() {
        return opened;
    }

    /** OK on a row (VAVA TimingFragment.onChildClick). */
    public boolean choose(int position) {
        clearedDryRun = dryRunClearFailed = false;
        if (!valid(position)) return false;
        boolean ok = store.put(GeneralStore.GLOBAL, KEY, Integer.toString(position));
        if (position == 0) return service.send(SERVICE_CLOSE) && ok;
        String dry = store.get(GeneralStore.GLOBAL, DRY_RUN_KEY);
        boolean cleared = dry == null || store.put(GeneralStore.GLOBAL, DRY_RUN_KEY, "0"); // never silently dry
        clearedDryRun = "1".equals(dry) && cleared;
        dryRunClearFailed = "1".equals(dry) && !cleared;
        ok &= store.put(GeneralStore.GLOBAL, START_KEY, Long.toString(clock.getAsLong()));
        return service.send(SERVICE_CHANGE) && ok;
    }

    /** True when the last {@link #choose} cleared a left-over dry-run flag "1" (the screen logs it). */
    public boolean clearedDryRun() {
        return clearedDryRun;
    }

    /** True when the last {@link #choose} found a left-over dry-run flag "1" and could not clear it (logged). */
    public boolean dryRunClearFailed() {
        return dryRunClearFailed;
    }

    public boolean undo() {
        if (!isOpen) return false;
        boolean ok = store.put(GeneralStore.GLOBAL, KEY, opened);
        ok &= store.put(GeneralStore.GLOBAL, START_KEY, openedStart);
        int back = GeneralStore.intOf(opened, 0);
        return service.send(back > 0 && valid(back) ? SERVICE_CHANGE : SERVICE_CLOSE) && ok;
    }
}
