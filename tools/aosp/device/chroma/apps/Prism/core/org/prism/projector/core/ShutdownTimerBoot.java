package org.prism.projector.core;

/**
 * At boot: a shutdown timer stored before this start can no longer be counting (ShutdownTimerService does not survive
 * a power cut or a restart), and resuming it later would turn the projector off by surprise. It is closed the way the
 * power menu's Close leaves it: Global {@code general_timing_on_standby} = "0" and
 * {@code tv_timer_power_off_timer_values} = "-1" ({@link ShutdownTimer}'s close). VAVA's clock-time timer key
 * {@code general_timing_on_standby_long} also gets VAVA's "none" value "-1" (GFSettings TimingFragment / TimingService
 * write it), only when it holds something else; absent counts as none. {@code power_shutdown_timer_start} is left as
 * it is (Close leaves it too). Never a turn off.
 *
 * <p>Kept: no timer (row 0 or not set: nothing is written), and a timer started during this boot, i.e. a start time
 * between the boot's wall-clock time and now (the user armed it before BOOT_COMPLETED arrived). A start in the future
 * (the clock is not set yet, or was set back) counts as stale, so a wrong clock never keeps an old timer.
 *
 * <p>Accepted edge cases (not handled): the clock stepped (NTP) between a timer armed in the first seconds and
 * BOOT_COMPLETED can close that new timer; a boot clock lagging by just the right amount can keep an old one.
 */
public final class ShutdownTimerBoot {
    private ShutdownTimerBoot() {}

    /** {@link #clearStale} results: nothing to do, a stale timer closed, a write refused. */
    public static final int KEPT = 0, CLEARED = 1, FAILED = 2;
    public static final String LONG_KEY = "general_timing_on_standby_long";
    public static final String LONG_NONE = "-1";

    /**
     * @param bootWallMs the wall-clock time of this boot (now minus the time since boot)
     * @param nowMs      the wall-clock time now
     * @return {@link #KEPT} (no timer, or one of this boot: nothing written), {@link #CLEARED}, or {@link #FAILED}
     *     (a stale timer was found but a write was refused)
     */
    public static int clearStale(GeneralStore store, long bootWallMs, long nowMs) {
        int row = GeneralStore.intOf(store.get(GeneralStore.GLOBAL, GeneralTimerSession.KEY), 0);
        if (row == 0) return KEPT;
        long start = parse(store.get(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY));
        if (start > 0 && start >= bootWallMs && start <= nowMs) return KEPT;
        boolean ok = store.put(GeneralStore.GLOBAL, GeneralTimerSession.KEY, "0");
        ok &= store.put(GeneralStore.GLOBAL, ShutdownTimer.OFF_VALUES_KEY, "-1");
        String longValue = store.get(GeneralStore.GLOBAL, LONG_KEY);
        if (longValue != null && !LONG_NONE.equals(longValue.trim())) {
            ok &= store.put(GeneralStore.GLOBAL, LONG_KEY, LONG_NONE);
        }
        return ok ? CLEARED : FAILED;
    }

    private static long parse(String s) {
        if (s == null) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
