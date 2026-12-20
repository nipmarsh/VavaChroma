package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

/**
 * HeatLock follows SmcService's MonitorService (level 5 = heat warning), see the design's
 * "Hardware safety rules", finding of task 3. Readings are in VAVA's order: CW, DMD, red, green, blue, env,
 * one every 5 s like MonitorService's poll.
 */
public class HeatLockTest {
    private static final int ERR = -99;

    private final HeatLock h = new HeatLock();
    private long now = 1000;

    /** One reading, 5 s after the previous one. */
    private void read(int cw, int dmd, int red, int green, int blue, int env) {
        now += HeatLock.POLL_MS;
        h.onTemperatures(cw, dmd, red, green, blue, env, now);
    }

    private void read(int[] r) {
        read(r[0], r[1], r[2], r[3], r[4], r[5]);
    }

    /** A cool projector: every value at or below the level-5 exit values. */
    private void cool() {
        read(60, 50, 40, 40, 55, 28);
    }

    private void unlock() {
        cool();
        cool();
        cool();
        assertFalse(h.locked(now));
    }

    @Test
    public void warningLevelIsVavasLevelFive() {
        assertEquals(5, HeatLock.WARNING_LEVEL);
        assertEquals(5000, HeatLock.POLL_MS);
        assertEquals(15000, HeatLock.STALE_MS);
    }

    @Test
    public void lockedAtStartUntilThreeCoolReadings() {
        assertTrue(h.locked(now));
        assertEquals("stale", h.source(now));
        cool();
        assertEquals("temperature", h.source(now));
        cool();
        assertTrue(h.locked(now));
        cool();
        assertFalse(h.locked(now));
        assertNull(h.source(now));
    }

    @Test
    public void lockedWhileSignal() {
        unlock();
        h.onSignal(true);
        assertTrue(h.locked(now));
        assertEquals("signal", h.source(now));
        cool();
        cool();
        cool();
        assertTrue(h.locked(now));
    }

    @Test
    public void unlockedAfterSignalEnds() {
        unlock();
        h.onSignal(true);
        h.onSignal(false);
        assertFalse(h.locked(now));
        assertNull(h.source(now));
    }

    @Test
    public void signalEndDoesNotReleaseATemperatureLock() {
        cool();
        h.onSignal(true);
        h.onSignal(false);
        assertTrue(h.locked(now));
        assertEquals("temperature", h.source(now));
    }

    @Test
    public void lockedAtWarningLevel() {
        // Each level-5 entry value alone locks: env 38, DMD 62, red 48, blue 69, CW 92.
        int[][] hot = {
            {60, 50, 40, 40, 55, 38},
            {60, 62, 40, 40, 55, 28},
            {60, 50, 48, 40, 55, 28},
            {60, 50, 40, 40, 69, 28},
            {92, 50, 40, 40, 55, 28},
        };
        for (int[] r : hot) {
            unlock();
            read(r);
            assertTrue(Arrays.toString(r), h.locked(now));
            assertEquals("temperature", h.source(now));
        }
    }

    @Test
    public void justBelowWarningLevelStaysUnlocked() {
        unlock();
        read(91, 61, 47, 99, 68, 37); // green is not used by VAVA's levels
        assertFalse(h.locked(now));
    }

    @Test
    public void staysLockedInTheHysteresisBand() {
        unlock();
        read(60, 50, 48, 40, 55, 28);
        assertTrue(h.locked(now));
        // red 44: below entry (48) but above exit (43): VAVA stays at level 5.
        for (int i = 0; i < 10; i++) read(60, 50, 44, 40, 55, 28);
        assertTrue(h.locked(now));
    }

    @Test
    public void exitValuesAreInclusive() {
        unlock();
        read(92, 50, 40, 40, 55, 28);
        // Exactly VAVA's exit values: env 32, DMD 54, red 43, blue 62, CW 80.
        for (int i = 0; i < 3; i++) read(80, 54, 43, 40, 62, 32);
        assertFalse(h.locked(now));
    }

    @Test
    public void eachExitValueIsNeeded() {
        int[][] warm = {
            {81, 54, 43, 40, 62, 32},
            {80, 55, 43, 40, 62, 32},
            {80, 54, 44, 40, 62, 32},
            {80, 54, 43, 40, 63, 32},
            {80, 54, 43, 40, 62, 33},
        };
        for (int[] r : warm) {
            for (int i = 0; i < 5; i++) read(r);
            assertTrue(Arrays.toString(r), h.locked(now));
        }
    }

    @Test
    public void aWarmReadingRestartsTheCount() {
        cool();
        cool();
        read(60, 50, 44, 40, 55, 28);
        cool();
        cool();
        assertTrue(h.locked(now));
        cool();
        assertFalse(h.locked(now));
    }

    @Test
    public void anySensorErrorLocks() {
        // -99 as VAVA sends it, and -9 as VAVA's 2-character NtcDmd1 cut leaves it; green and env too.
        int[][] errors = {
            {ERR, 50, 40, 40, 55, 28},
            {60, -9, 40, 40, 55, 28},
            {60, 50, ERR, 40, 55, 28},
            {60, 50, 40, ERR, 55, 28},
            {60, 50, 40, 40, ERR, 28},
            {60, 50, 40, 40, 55, ERR},
            {60, 50, 40, 40, 55, -1},
        };
        for (int[] r : errors) {
            unlock();
            read(r);
            assertTrue(Arrays.toString(r), h.locked(now));
            // Released only by 3 cool readings without error.
            cool();
            cool();
            assertTrue(Arrays.toString(r), h.locked(now));
        }
    }

    @Test
    public void lockedWhenReadingsStop() {
        unlock();
        assertFalse(h.locked(now + HeatLock.STALE_MS));
        assertTrue(h.locked(now + HeatLock.STALE_MS + 1));
        assertEquals("stale", h.source(now + HeatLock.STALE_MS + 1));
    }

    @Test
    public void afterAGapThreeCoolReadingsAgain() {
        unlock();
        now += HeatLock.STALE_MS; // a gap: VAVA may have reached level 5 meanwhile
        cool();
        assertTrue(h.locked(now));
        assertEquals("temperature", h.source(now));
        cool();
        cool();
        assertFalse(h.locked(now));
    }

    @Test
    public void clockGoingBackIsStale() {
        unlock();
        assertTrue(h.locked(now - 1));
    }

    @Test
    public void resetLocksAgain() {
        unlock();
        h.reset();
        assertTrue(h.locked(now));
        assertEquals("stale", h.source(now));
    }

    @Test
    public void startingOnlyBeforeAnyHotReading() {
        assertTrue("no reading yet", h.starting(now));
        cool();
        assertTrue("counting cool readings", h.starting(now));
        cool();
        cool();
        assertFalse("unlocked is not starting", h.starting(now));
        now += HeatLock.STALE_MS + 1;
        assertTrue("a gap after a cool unlock", h.starting(now));
        h.onTemperatures(60, 40, 35, 35, 50, HeatLock.ENTER_ENV, now);
        assertFalse("a level-5 value", h.starting(now));
        cool();
        assertFalse("cooling down after a hot reading is not starting", h.starting(now));
        h.onTemperatures(60, 40, 35, -99, 50, 25, now);
        assertFalse("sensor error", h.starting(now));
        h.reset();
        assertTrue(h.starting(now));
        h.onSignal(true);
        assertFalse("warning signal", h.starting(now));
    }
}
