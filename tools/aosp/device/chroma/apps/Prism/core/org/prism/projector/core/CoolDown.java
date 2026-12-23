package org.prism.projector.core;

/**
 * The cool-down before a restart that leaves Android's fan control behind (user decision 2026-12-18): before the
 * update's restart (MBOOT then writes boot + system for about 4 minutes with the light on and no Android fan
 * control) and before the factory reset's restart (the boot image's starter erases userdata before Android starts),
 * Prism waits until the projector is cool, with the fans held at {@link #FAN_PERCENT} and the light dimmed to
 * {@link LightDim#LEVEL} (user decision 2026-12-19; given back before the restart), then restarts.
 * <ul>
 * <li>Cool: {@code NtcBlueLaser1 <= }{@link #BLUE_MAX} and {@code NtcCw1 <= }{@link #CW_MAX} on {@link #READINGS}
 *     fresh readings in a row (MonitorService asks {@code AT+Temperature?} every 5 s; each reply counts once; a gap
 *     longer than {@link #FRESH_MS} between two readings, or a sensor error, starts the count again).</li>
 * <li>At most {@link #MAX_MS} after the start, then the restart goes ahead anyway (VAVA's own updates had no
 *     protection at all).</li>
 * <li>Already cool when asked (the readings of the last {@link #FRESH_MS}, taken while the screen was open, count):
 *     no fan change and no cooling screen ({@link Step#GO_NOW}). No answer within {@link #DECIDE_MS}, or one hot or
 *     unreadable reading: the cooling screen and the fans ({@link Step#COOLING}).</li>
 * </ul>
 * Plain rules, no Android: the screen ({@code CoolDownGate}) feeds the readings and the clock.
 */
public final class CoolDown {
    /** The fans' speed while cooling, percent: full speed (user decision 2026-12-19, was VAVA's level 3 = 75); the
     *  cooling screen's banner says the noise is normal. A fan VAVA already runs at 100 is left alone. */
    public static final int FAN_PERCENT = 100;
    /** The fans MonitorService drives (SmcFanManager.setFanSpeed(2, ..) and (4, ..)); no other is touched. */
    public static final int[] FANS = {2, 4};
    public static final int BLUE_MAX = 58, CW_MAX = 62;
    public static final int READINGS = 3;
    public static final long MAX_MS = 300_000;
    /** Two readings further apart than this (MonitorService: one every 5 s) are not "in a row". */
    public static final long FRESH_MS = HeatLock.STALE_MS;
    /** How long the gate waits, with nothing shown, for the readings that may let it go at once. */
    public static final long DECIDE_MS = FRESH_MS + 1000;
    /** Index in {@link TemperatureReply#parse}'s result. */
    static final int CW = 0, BLUE = 4;

    public enum Step {
        /** Nothing decided yet: no screen, fans untouched. */
        DECIDING,
        /** Already cool: restart now, no screen, fans untouched. */
        GO_NOW,
        /** The cooling screen with the fans held. */
        COOLING,
        /** Cool after cooling: restart (the screen stays, at 100 %). */
        GO,
        /** {@link #MAX_MS} passed: restart anyway (the screen stays, at 100 %). */
        TIMEOUT
    }

    private final long startMs;
    private Step step = Step.DECIDING;
    private int streak;
    private long lastReadingMs = Long.MIN_VALUE;
    private int fromBlue = Integer.MIN_VALUE, fromCw = Integer.MIN_VALUE;
    private int percent;

    /** {@code startMs}: when the restart was asked (any monotonic clock, milliseconds). */
    public CoolDown(long startMs) {
        this.startMs = startMs;
    }

    /** One value both sensors report as a temperature (not VAVA's -99, not {@link TemperatureReply#INVALID}). */
    static boolean valid(int v) {
        return v > -50 && v < 200;
    }

    /** The reading counts as cool. */
    public static boolean cool(int[] t) {
        return t != null && t.length > BLUE && valid(t[CW]) && valid(t[BLUE]) && t[BLUE] <= BLUE_MAX
                && t[CW] <= CW_MAX;
    }

    /**
     * One SmcService reading ({@link TemperatureReply#parse} order) taken at {@code nowMs}, each one once. Readings
     * from before the start count too (they only make the decision quicker). Returns the step after it.
     */
    public Step onReading(int[] t, long nowMs) {
        if (finished()) return step;
        boolean inRow = lastReadingMs != Long.MIN_VALUE && nowMs - lastReadingMs <= FRESH_MS;
        lastReadingMs = nowMs;
        if (cool(t)) {
            streak = inRow ? streak + 1 : 1;
        } else {
            streak = 0;
        }
        if (nowMs >= startMs && t != null && t.length > BLUE) {
            if (valid(t[BLUE]) && t[BLUE] > fromBlue) fromBlue = t[BLUE];
            if (valid(t[CW]) && t[CW] > fromCw) fromCw = t[CW];
        }
        return tick(nowMs);
    }

    /** The step now (call on a timer as well: the decision and the time limit move without readings). */
    public Step tick(long nowMs) {
        if (finished() || nowMs < startMs) return step;     // a reading from before the start: only counted
        boolean fresh =lastReadingMs != Long.MIN_VALUE && nowMs - lastReadingMs <= FRESH_MS;
        if (streak >= READINGS && fresh) {
            step = step == Step.DECIDING ? Step.GO_NOW : Step.GO;
        } else if (step == Step.DECIDING) {
            boolean hotSeen = lastReadingMs != Long.MIN_VALUE && streak == 0 && lastReadingMs >= startMs - FRESH_MS;
            if (hotSeen || nowMs - startMs >= DECIDE_MS) step = Step.COOLING;
        }
        if (step == Step.COOLING && nowMs - startMs >= MAX_MS) step = Step.TIMEOUT;
        return step;
    }

    public Step step() {
        return step;
    }

    /** The restart may go (GO_NOW, GO or TIMEOUT). */
    public boolean finished() {
        return step == Step.GO_NOW || step == Step.GO || step == Step.TIMEOUT;
    }

    /**
     * The cooling screen's bar, 0..100, never going back: how far the worse of Blue (toward {@link #BLUE_MAX}) and
     * Cw (toward {@link #CW_MAX}) came down from the hottest value read since the start, or the time spent out of
     * {@link #MAX_MS} if that is further; 100 once the restart may go.
     */
    public int percent(int[] t, long nowMs) {
        if (finished()) {
            percent = 100;
            return percent;
        }
        int byTime = (int) Math.min(99, Math.max(0, (nowMs - startMs) * 100 / MAX_MS));
        int byHeat = 0;
        if (t != null && t.length > BLUE && valid(t[BLUE]) && valid(t[CW])) {
            byHeat = Math.min(towards(fromBlue, t[BLUE], BLUE_MAX), towards(fromCw, t[CW], CW_MAX));
        }
        percent = Math.max(percent, Math.min(99, Math.max(byTime, byHeat)));
        return percent;
    }

    /**
     * What the cooling screen shows (user 2026-12-23): {current, target} in °C of the sensor furthest above its limit
     * (Blue on a tie), so the number shown is the one waited for; null when a sensor gives none.
     */
    public static int[] shown(int[] t) {
        if (t == null || t.length <= BLUE || !valid(t[BLUE]) || !valid(t[CW])) return null;
        return t[CW] - CW_MAX > t[BLUE] - BLUE_MAX ? new int[] {t[CW], CW_MAX} : new int[] {t[BLUE], BLUE_MAX};
    }

    /** 0..100: how far {@code now} came down from {@code from} toward {@code max}. */
    static int towards(int from, int now, int max) {
        if (now <= max) return 100;
        if (from == Integer.MIN_VALUE || from <= max || now >= from) return 0;
        return (int) ((long) (from - now) * 100 / (from - max));
    }
}
