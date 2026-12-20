package org.prism.projector.core;

/**
 * When the update check may run. The automatic check runs at most once a day; whatever its result (found, up to date,
 * failed, rate limited by GitHub), the next one waits a full day: there is no shorter retry, so a broken network or a
 * 403/429 never turns into a request loop. "Check now" by hand has a 60 s cool-down.
 * A last time later than now (the clock was wrong, then corrected) does not block: the check is due.
 */
public final class OtaSchedule {
    private OtaSchedule() {}

    public static final long DAY = 86_400_000L;
    public static final long COOLDOWN = 60_000L;

    /** lastRun &lt;= 0: never ran. */
    public static boolean dailyDue(long now, long lastRun) {
        return lastRun <= 0 || now < lastRun || now - lastRun >= DAY;
    }

    public static boolean manualAllowed(long now, long lastManual) {
        return lastManual <= 0 || now < lastManual || now - lastManual >= COOLDOWN;
    }

    /** "Check now": past the 60 s cool-down and not within a day of a 403/429. */
    public static boolean manualAllowed(long now, long lastManual, long rateLimitedAt) {
        return manualAllowed(now, lastManual) && requestAllowed(now, rateLimitedAt);
    }

    /** Any request to GitHub: not within a full day of a 403/429 answer ({@code rateLimitedAt} &lt;= 0: none). */
    public static boolean requestAllowed(long now, long rateLimitedAt) {
        return rateLimitedAt <= 0 || now < rateLimitedAt || now - rateLimitedAt >= DAY;
    }

    /** The earliest time of the next automatic check after a check of this kind ended at {@code now}. */
    public static long nextAfter(OtaCheck.Kind k, long now) {
        return now + DAY;
    }
}
