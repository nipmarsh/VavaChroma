package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ShutdownTimerBootTest {
    private static final long BOOT = 1_800_000_000_000L;
    private static final long NOW = BOOT + 40_000;

    private final GeneralFakeStore store = new GeneralFakeStore();

    private void stored(String row, Long start) {
        store.with(GeneralStore.GLOBAL, GeneralTimerSession.KEY, row);
        if (start != null) store.with(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY, Long.toString(start));
    }

    private void startText(String s) {
        store.with(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY, s);
    }

    private void longValue(String v) {
        store.with(GeneralStore.GLOBAL, ShutdownTimerBoot.LONG_KEY, v);
    }

    private int run() {
        return ShutdownTimerBoot.clearStale(store, BOOT, NOW);
    }

    private void assertClosed() {
        assertEquals("0", store.value(GeneralStore.GLOBAL, GeneralTimerSession.KEY));
        assertEquals("-1", store.value(GeneralStore.GLOBAL, ShutdownTimer.OFF_VALUES_KEY));
    }

    private void assertUntouched() {
        assertTrue(store.writes.toString(), store.writes.isEmpty());
    }

    @Test
    public void noTimerWritesNothing() {
        stored("0", BOOT - 60_000);
        longValue("1799999000000");
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
    }

    @Test
    public void nothingStoredWritesNothing() {
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
        assertNull(store.value(GeneralStore.GLOBAL, GeneralTimerSession.KEY));
    }

    @Test
    public void timerFromBeforeTheBootIsClosed() {
        stored("3", BOOT - 10 * 60_000);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
    }

    @Test
    public void closeLeavesTheStartTime() {
        stored("2", BOOT - 1);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertEquals(Long.toString(BOOT - 1), store.value(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY));
        assertEquals(2, store.writes.size());   // long key absent: counts as none, not written
    }

    @Test
    public void staleClockTimeIsSetToNone() {
        stored("3", BOOT - 1);
        longValue("1799999000000");
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
        assertEquals("-1", store.value(GeneralStore.GLOBAL, ShutdownTimerBoot.LONG_KEY));
        assertEquals(3, store.writes.size());
    }

    @Test
    public void clockTimeAlreadyNoneIsNotWritten() {
        stored("3", BOOT - 1);
        longValue("-1");
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertEquals(2, store.writes.size());
        assertTrue(store.writes.toString(), !store.writes.toString().contains(ShutdownTimerBoot.LONG_KEY));
    }

    @Test
    public void clockTimeNotTouchedWhenTheTimerIsKept() {
        stored("1", BOOT + 20_000);
        longValue("1799999000000");
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
    }

    @Test
    public void timerArmedDuringThisBootIsKept() {
        stored("1", BOOT + 20_000);
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
    }

    @Test
    public void timerArmedExactlyAtBootOrNowIsKept() {
        stored("1", BOOT);
        assertEquals(ShutdownTimerBoot.KEPT, run());
        stored("1", NOW);
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
    }

    @Test
    public void startInTheFutureIsStale() {
        // clock not set yet (or set back): an old timer's start lies after "now"
        stored("4", NOW + 1);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
    }

    @Test
    public void missingOrBadStartIsStale() {
        stored("5", null);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
        store.values.clear();
        store.writes.clear();
        stored("5", null);
        startText("abc");
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
    }

    @Test
    public void zeroOrNegativeStartIsStale() {
        for (String s : new String[] {"0", "-5"}) {
            store.values.clear();
            store.writes.clear();
            stored("2", null);
            startText(s);
            assertEquals(s, ShutdownTimerBoot.CLEARED, ShutdownTimerBoot.clearStale(store, 0, NOW));
            assertClosed();
        }
    }

    @Test
    public void invalidRowIsClosed() {
        stored("9", BOOT - 1);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
    }

    @Test
    public void negativeRowIsClosed() {
        stored("-1", BOOT - 1);
        assertEquals(ShutdownTimerBoot.CLEARED, run());
        assertClosed();
    }

    @Test
    public void refusedWritesAreReportedAsFailed() {
        stored("3", BOOT - 1);
        longValue("1799999000000");
        store.fail = true;
        assertEquals(ShutdownTimerBoot.FAILED, run());
        assertEquals("3", store.value(GeneralStore.GLOBAL, GeneralTimerSession.KEY));
        assertEquals(3, store.writes.size());   // every write still tried
    }

    @Test
    public void refusedWriteWithNothingToDoIsKept() {
        stored("0", null);
        store.fail = true;
        assertEquals(ShutdownTimerBoot.KEPT, run());
        assertUntouched();
    }
}
