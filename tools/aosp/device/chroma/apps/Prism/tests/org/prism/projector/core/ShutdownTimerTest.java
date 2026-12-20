package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class ShutdownTimerTest {
    private static final long NOW = 10_000_000_000L;

    private static final class Host implements ShutdownTimer.Host {
        final List<String> log = new ArrayList<>();
        int scheduled, unscheduled, due, closed;
        long lastDelay = -1;
        String lastProgress;

        public void schedule(long d) { scheduled++; lastDelay = d; log.add("schedule " + d); }
        public void unschedule() { unscheduled++; log.add("unschedule"); }
        public void progress(int p, int a, long r) { lastProgress = p + "," + a + "," + r; log.add("progress " + lastProgress); }
        public void due() { due++; log.add("due"); }
        public void closed() { closed++; log.add("closed"); }
    }

    private final Host host = new Host();
    private final GeneralFakeStore store = new GeneralFakeStore();
    private final ShutdownTimer timer = new ShutdownTimer(store, () -> NOW, host);

    private void row(String r) {
        store.with(GeneralStore.GLOBAL, GeneralTimerSession.KEY, r);
    }

    private void start(long ms) {
        store.with(GeneralStore.GLOBAL, GeneralTimerSession.START_KEY, Long.toString(ms));
    }

    private void assertClosedWithVavaValues() {
        assertEquals(1, host.closed);
        assertEquals("0", store.value(GeneralStore.GLOBAL, GeneralTimerSession.KEY));
        assertEquals("-1", store.value(GeneralStore.GLOBAL, ShutdownTimer.OFF_VALUES_KEY));
        assertTrue(host.unscheduled >= 1);
        assertEquals(0, host.due);
    }

    @Test
    public void initWithNoTimerCloses() {
        row("0");
        timer.command(ShutdownTimer.INIT);
        assertEquals(1, host.closed);
        assertEquals(0, host.scheduled);
    }

    @Test
    public void initWithNothingStoredCloses() {
        timer.command(ShutdownTimer.INIT);
        assertEquals(1, host.closed);
        assertEquals(0, host.scheduled);
    }

    @Test
    public void changeStartsTickAfter5s() {
        row("1");
        timer.command(ShutdownTimer.CHANGE);
        assertEquals(5000, host.lastDelay);
        assertEquals(1, host.scheduled);
        assertEquals(0, timer.passedMs());
        assertEquals(1, timer.position());
    }

    @Test
    public void tickAdvancesAndReportsAngle() {
        row("1");
        timer.command(ShutdownTimer.CHANGE);
        for (int i = 0; i < 3; i++) timer.tick();
        assertEquals(15000, timer.passedMs());
        assertEquals("1," + (15000 * 360 / 900000) + ",885000", host.lastProgress);
        assertEquals(4, host.scheduled);
    }

    @Test
    public void dueAtTimer() {
        row("1");
        timer.command(ShutdownTimer.CHANGE);
        for (int i = 0; i < 179; i++) timer.tick();
        assertEquals(0, host.due);
        int before = host.scheduled;
        timer.tick();
        assertEquals(1, host.due);
        assertEquals(before, host.scheduled);
        assertEquals("1,360,0", host.lastProgress);
        timer.tick();
        assertEquals(1, host.due);
        assertEquals(before, host.scheduled);
    }

    @Test
    public void closeWritesVavaValues() {
        row("2");
        timer.command(ShutdownTimer.CHANGE);
        host.unscheduled = 0;
        timer.command(ShutdownTimer.CLOSE);
        assertClosedWithVavaValues();
        assertEquals(0, timer.position());
        int s = host.scheduled;
        timer.tick();
        assertEquals(s, host.scheduled);
    }

    @Test
    public void updateResumes() {
        row("1");
        start(NOW - 60000);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(60000, timer.passedMs());
        assertEquals(1, host.scheduled);
        assertEquals(5000, host.lastDelay);
        assertEquals(0, host.closed);
        assertEquals("1," + (60000 * 360 / 900000) + ",840000", host.lastProgress);
    }

    @Test
    public void updateDueExactly() {
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(1, host.due);
        assertEquals(0, host.scheduled);
        assertEquals(0, host.closed);
    }

    @Test
    public void updatePastTimerCloses() {
        row("1");
        start(NOW - 900001);
        timer.command(ShutdownTimer.UPDATE);
        assertClosedWithVavaValues();
    }

    @Test
    public void exactTwentySecondWindow() {
        row("1");
        start(NOW - 900000 + 20000);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(880000, timer.passedMs());
        assertEquals(0, host.due);
        for (int i = 0; i < 3; i++) timer.tick();
        assertEquals(0, host.due);
        timer.tick();
        assertEquals(1, host.due);
        assertEquals(900000, timer.passedMs());
    }

    @Test
    public void futureStartCloses() {
        row("1");
        start(NOW + 1000);
        timer.command(ShutdownTimer.UPDATE);
        assertClosedWithVavaValues();
        assertEquals(0, host.scheduled);
    }

    @Test
    public void futureStartClosesOnInitToo() {
        row("1");
        start(NOW + 1000);
        timer.command(ShutdownTimer.INIT);
        assertClosedWithVavaValues();
    }

    @Test
    public void outOfRangeRowCloses() {
        row("7");
        start(NOW - 1000);
        timer.command(ShutdownTimer.UPDATE);
        assertClosedWithVavaValues();
        assertEquals(0, host.scheduled);
    }

    @Test
    public void outOfRangeRowClosesOnInit() {
        row("7");
        timer.command(ShutdownTimer.INIT);
        assertClosedWithVavaValues();
    }

    @Test
    public void startZeroReturnsQuietly() {
        row("1");
        start(0);
        timer.command(ShutdownTimer.INIT);
        assertEquals(0, host.closed);
        assertEquals(0, host.scheduled);
        assertEquals(0, host.due);
        assertEquals(0, store.writes.size());
    }

    @Test
    public void initResumesALiveTimer() {
        row("1");
        start(NOW - 5000);
        timer.command(ShutdownTimer.INIT);
        assertEquals(5000, timer.passedMs());
        assertEquals(1, host.scheduled);
    }

    @Test
    public void updateWithStartZeroCloses() {
        row("1");
        start(0);
        timer.command(ShutdownTimer.UPDATE);
        assertClosedWithVavaValues();
    }

    @Test
    public void cancelWrittenWithoutMessageDoesNotFireDue() {
        row("1");
        start(NOW);
        timer.command(ShutdownTimer.CHANGE);
        for (int i = 0; i < 179; i++) timer.tick();
        row("0"); // cancelled in the store, no CLOSE message
        timer.tick();
        assertEquals(0, host.due);
        assertEquals(1, host.closed);
    }

    @Test
    public void newStartWrittenWithoutMessageDoesNotFireDue() {
        row("1");
        start(NOW);
        timer.command(ShutdownTimer.CHANGE);
        for (int i = 0; i < 179; i++) timer.tick();
        start(NOW + 1);
        timer.tick();
        assertEquals(0, host.due);
        assertEquals(1, host.closed);
    }

    @Test
    public void cancelWrittenBeforeResumeAtDueDoesNotFireDue() {
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(1, host.due); // stored row is 1 and start matches: fires
        row("0");
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(1, host.due);
    }

    @Test
    public void secondInitOrUpdateAfterDueDoesNotFireAgain() {
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        timer.command(ShutdownTimer.UPDATE);
        timer.command(ShutdownTimer.INIT);
        assertEquals(1, host.due);
        assertEquals(0, host.closed);
        assertEquals(0, host.scheduled);
    }

    @Test
    public void tickDueThenUpdateDoesNotFireAgain() {
        row("1");
        start(NOW - 895000);
        timer.command(ShutdownTimer.UPDATE);
        timer.tick();
        assertEquals(1, host.due);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(1, host.due);
    }

    @Test
    public void changeAfterDueClearsTheLatch() {
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        start(NOW);
        timer.command(ShutdownTimer.CHANGE);
        for (int i = 0; i < 180; i++) timer.tick();
        assertEquals(2, host.due);
    }

    @Test
    public void closeAfterDueClearsTheLatch() {
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        timer.command(ShutdownTimer.CLOSE);
        row("1");
        start(NOW - 900000);
        timer.command(ShutdownTimer.UPDATE);
        assertEquals(2, host.due);
    }
    @Test
    public void tickCatchesUpAfterTheDeviceSlept() {
        long[] wall = {NOW};
        ShutdownTimer t = new ShutdownTimer(store, () -> wall[0], host);
        row("1");
        start(NOW);
        t.command(ShutdownTimer.CHANGE);
        t.tick();
        assertEquals(5000, t.passedMs());
        wall[0] = NOW + 600000;            // the Handler slept: 10 min went by, one tick came
        t.tick();
        assertEquals(600000, t.passedMs());
        wall[0] = NOW + 2000000;           // past the 15 min timer: due, never past the timer
        t.tick();
        assertEquals(900000, t.passedMs());
        assertEquals(1, host.due);
    }

    @Test
    public void tickNeverGoesBackWithTheWallClock() {
        long[] wall = {NOW};
        ShutdownTimer t = new ShutdownTimer(store, () -> wall[0], host);
        row("1");
        start(NOW);
        t.command(ShutdownTimer.CHANGE);
        wall[0] = NOW - 60000;             // the clock was set back
        t.tick();
        assertEquals(5000, t.passedMs());
    }
}
