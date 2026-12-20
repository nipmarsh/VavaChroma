package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class GeneralTimerSessionTest {
    private static final String G = GeneralStore.GLOBAL;
    private static final String K = GeneralTimerSession.KEY, S = GeneralTimerSession.START_KEY;

    private final List<Integer> sent = new ArrayList<>();
    private boolean serviceOk = true;

    private GeneralTimerSession session(GeneralFakeStore s) {
        return new GeneralTimerSession(s, w -> {
            sent.add(w);
            return serviceOk;
        }, () -> 1000L);
    }

    @Test
    public void vavasValues() {
        assertEquals(6, GeneralTimerSession.TIMEOUT_MS.length);
        assertEquals(-1, GeneralTimerSession.TIMEOUT_MS[0]);
        assertEquals(15 * 60000, GeneralTimerSession.TIMEOUT_MS[1]);
        assertEquals(120 * 60000, GeneralTimerSession.TIMEOUT_MS[5]);
        for (int i = 1; i < 6; i++) {
            assertEquals(GeneralTimerSession.TIMEOUT_MS[i], Long.parseLong(GeneralTimerSession.MINUTES[i]) * 60000);
        }
    }

    @Test
    public void openWritesNothingAndSendsNothing() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(0, session(s).open());
        assertTrue(s.writes.isEmpty());
        assertTrue(sent.isEmpty());
    }

    @Test
    public void closeStopsTheService() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "3");
        GeneralTimerSession t = session(s);
        assertEquals(3, t.open());
        assertTrue(t.choose(0));
        assertEquals("0", s.value(G, K));
        assertFalse(s.has(G, S));
        assertEquals(List.of(GeneralTimerSession.SERVICE_CLOSE), sent);
    }

    @Test
    public void minutesStoreStartAndRestart() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        t.open();
        assertTrue(t.choose(2));
        assertEquals("2", s.value(G, K));
        assertEquals("1000", s.value(G, S));
        assertEquals(List.of(GeneralTimerSession.SERVICE_CHANGE), sent);
    }

    @Test
    public void refusesOutsideTheList() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        t.open();
        assertFalse(t.choose(6));
        assertFalse(t.choose(-1));
        assertTrue(s.writes.isEmpty());
        assertTrue(sent.isEmpty());
    }

    @Test
    public void undoPutsBothValuesBackAndResumesTheCountdown() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, K, "4").with(G, S, "500");
        GeneralTimerSession t = session(s);
        t.open();
        t.choose(0);
        sent.clear();
        assertTrue(t.undo());
        assertEquals("4", s.value(G, K));
        assertEquals("500", s.value(G, S));
        assertEquals(List.of(GeneralTimerSession.SERVICE_CHANGE), sent);
    }

    @Test
    public void undoToNotSetStops() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        t.open();
        t.choose(1);
        sent.clear();
        assertTrue(t.undo());
        assertNull(s.value(G, K));
        assertNull(s.value(G, S));
        assertEquals(List.of(GeneralTimerSession.SERVICE_CLOSE), sent);
    }

    @Test
    public void serviceFailureIsReported() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        t.open();
        serviceOk = false;
        assertFalse(t.choose(1));
    }

    @Test
    public void startingATimerClearsAStaleDryRunFlag() {
        GeneralFakeStore s = new GeneralFakeStore();
        s.put(G, GeneralTimerSession.DRY_RUN_KEY, "1");
        session(s).choose(2);
        assertEquals("0", s.get(G, GeneralTimerSession.DRY_RUN_KEY));
    }

    @Test
    public void closeOrNoFlagLeavesTheDryRunKeyAlone() {
        GeneralFakeStore s = new GeneralFakeStore();
        session(s).choose(2);
        assertNull(s.get(G, GeneralTimerSession.DRY_RUN_KEY));
        s.put(G, GeneralTimerSession.DRY_RUN_KEY, "1");
        session(s).choose(0);
        assertEquals("1", s.get(G, GeneralTimerSession.DRY_RUN_KEY));
    }

    @Test
    public void clearingAStaleDryRunFlagIsReported() {
        // the screen logs the clear (a test script's dry flag lost means a real turn off)
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        t.choose(2);
        assertFalse(t.clearedDryRun());
        s.put(G, GeneralTimerSession.DRY_RUN_KEY, "1");
        t.choose(3);
        assertTrue(t.clearedDryRun());
        t.choose(3);
        assertFalse(t.clearedDryRun());          // already "0": nothing cleared
        s.put(G, GeneralTimerSession.DRY_RUN_KEY, "1");
        t.choose(0);
        assertFalse(t.clearedDryRun());          // Close leaves the flag alone
    }

    @Test
    public void aFailedClearIsReportedAsFailedNotCleared() {
        GeneralFakeStore s = new GeneralFakeStore();
        GeneralTimerSession t = session(s);
        s.put(G, GeneralTimerSession.DRY_RUN_KEY, "1");
        s.fail = true;
        t.choose(2);
        assertFalse(t.clearedDryRun());
        assertTrue(t.dryRunClearFailed());
        s.fail = false;
        t.choose(2);
        assertTrue(t.clearedDryRun());
        assertFalse(t.dryRunClearFailed());
        t.choose(2);
        assertFalse(t.dryRunClearFailed());      // already "0": nothing to clear
    }
}
