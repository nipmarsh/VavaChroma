package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OtaScheduleTest {
    private static final long T = 1_797_000_000_000L; // 2026-12

    @Test
    public void dueAfterOneDay() {
        assertEquals(86_400_000L, OtaSchedule.DAY);
        assertTrue(OtaSchedule.dailyDue(T + OtaSchedule.DAY, T));
        assertTrue(OtaSchedule.dailyDue(T + 3 * OtaSchedule.DAY, T));
        assertTrue("never checked", OtaSchedule.dailyDue(T, 0));
    }

    @Test
    public void notDueBefore() {
        assertFalse(OtaSchedule.dailyDue(T + OtaSchedule.DAY - 1, T));
        assertFalse(OtaSchedule.dailyDue(T, T));
        assertFalse(OtaSchedule.dailyDue(T + 60_000L, T));
    }

    @Test
    public void clockBehindLastRunIsDue() {
        // the clock was wrong (ahead) at the last check and is right now: do not wait until that future date
        assertTrue(OtaSchedule.dailyDue(T, T + 400L * OtaSchedule.DAY));
    }

    @Test
    public void manualCooldown60s() {
        assertEquals(60_000L, OtaSchedule.COOLDOWN);
        assertTrue("never checked by hand", OtaSchedule.manualAllowed(T, 0));
        assertFalse(OtaSchedule.manualAllowed(T, T));
        assertFalse(OtaSchedule.manualAllowed(T + 59_999L, T));
        assertTrue(OtaSchedule.manualAllowed(T + 60_000L, T));
        assertTrue("clock moved back", OtaSchedule.manualAllowed(T, T + 120_000L));
    }

    @Test
    public void failureWaitsUntilNextDay() {
        long next = OtaSchedule.nextAfter(OtaCheck.Kind.FAILED, T);
        assertEquals(T + OtaSchedule.DAY, next);
        assertFalse(OtaSchedule.dailyDue(next - 1, T));
        assertTrue(OtaSchedule.dailyDue(next, T));
    }

    @Test
    public void rateLimitWaitsUntilNextDay() {
        assertEquals(T + OtaSchedule.DAY, OtaSchedule.nextAfter(OtaCheck.Kind.RATE_LIMITED, T));
    }

    @Test
    public void everyKindWaitsADay() {
        for (OtaCheck.Kind k : OtaCheck.Kind.values()) {
            assertEquals(k.name(), T + OtaSchedule.DAY, OtaSchedule.nextAfter(k, T));
        }
    }

    @Test
    public void rateLimitHoldsEveryRequestForADay() {
        assertTrue("never rate limited", OtaSchedule.requestAllowed(T, 0));
        assertFalse(OtaSchedule.requestAllowed(T, T));
        assertFalse(OtaSchedule.requestAllowed(T + OtaSchedule.DAY - 1, T));
        assertTrue(OtaSchedule.requestAllowed(T + OtaSchedule.DAY, T));
        assertTrue("clock moved back", OtaSchedule.requestAllowed(T, T + OtaSchedule.DAY));
    }

    @Test
    public void manualHeldAfterRateLimitBeyondCooldown() {
        long limited = T;
        // the cool-down has passed long ago, but GitHub said 403/429 less than a day ago: no request
        assertFalse(OtaSchedule.manualAllowed(T + 2 * 60_000L, 0, limited));
        assertFalse(OtaSchedule.manualAllowed(T + OtaSchedule.DAY - 1, T, limited));
        assertTrue(OtaSchedule.manualAllowed(T + OtaSchedule.DAY, T, limited));
        // no rate limit: only the 60 s cool-down
        assertFalse(OtaSchedule.manualAllowed(T + 59_999L, T, 0));
        assertTrue(OtaSchedule.manualAllowed(T + 60_000L, T, 0));
        // both stored: cool-down still applies after the day
        assertFalse(OtaSchedule.manualAllowed(T + OtaSchedule.DAY, T + OtaSchedule.DAY - 1, limited));
    }
}
