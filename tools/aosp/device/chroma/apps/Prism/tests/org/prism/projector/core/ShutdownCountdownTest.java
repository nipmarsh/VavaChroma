package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class ShutdownCountdownTest {
    private static final class Host implements ShutdownCountdown.Host {
        final List<String> log = new ArrayList<>();
        int scheduled, turnOff, dryDone, cancelled, asked, notArmed;
        boolean dry, throwOnAsk, armed = true, throwArmed;

        public void show(int s) { log.add("show " + s); }
        public void turnOff() { turnOff++; log.add("turnOff"); }
        public boolean stillArmed() { if (throwArmed) throw new IllegalStateException("x"); return armed; }
        public void notArmed() { notArmed++; log.add("notArmed"); }
        public boolean dryRun() { asked++; if (throwOnAsk) throw new IllegalStateException("x"); return dry; }
        public void dryRunDone() { dryDone++; log.add("dryDone"); }
        public void cancelled() { cancelled++; log.add("cancelled"); }
        public void scheduleSecond() { scheduled++; }
    }

    private final Host host = new Host();
    private final ShutdownCountdown c = new ShutdownCountdown(host);

    private void seconds(int n) {
        for (int i = 0; i < n; i++) c.second();
    }

    @Test
    public void countsTenToZero() {
        c.start();
        seconds(10);
        assertEquals("[show 10, show 9, show 8, show 7, show 6, show 5, show 4, show 3, show 2, show 1, turnOff]",
                host.log.toString());
        assertEquals(1, host.turnOff);
        assertEquals(0, host.dryDone);
        assertEquals(10, host.scheduled); // start + 9 steps; none after the last
    }

    @Test
    public void longerWarningCountsItsOwnSeconds() {
        ShutdownCountdown longer = new ShutdownCountdown(host, 60);
        longer.start();
        for (int i = 0; i < 59; i++) longer.second();
        assertEquals("show 60", host.log.get(0));
        assertEquals("show 1", host.log.get(host.log.size() - 1));
        assertEquals(0, host.turnOff);
        longer.second();
        assertEquals(1, host.turnOff);
    }

    @Test
    public void cancelStops() {
        c.start();
        seconds(3); // 7 on the panel
        int before = host.scheduled;
        c.cancel();
        seconds(10);
        assertEquals(1, host.cancelled);
        assertEquals(0, host.turnOff);
        assertEquals(before, host.scheduled);
        assertEquals("cancelled", host.log.get(host.log.size() - 1));
    }

    @Test
    public void dryRunNeverCallsPowerOff() {
        host.dry = true;
        c.start();
        seconds(12);
        assertEquals(1, host.dryDone);
        assertEquals(0, host.turnOff);
    }

    @Test
    public void dryRunIsAskedOnlyAtZero() {
        c.start();
        seconds(9);
        assertEquals(0, host.asked);
        c.second();
        assertEquals(1, host.asked);
    }

    @Test
    public void unreadableDryRunFailsClosed() {
        host.throwOnAsk = true;
        c.start();
        seconds(10);
        assertEquals(1, host.dryDone);
        assertEquals(0, host.turnOff);
    }

    @Test
    public void powerOffOnce() {
        c.start();
        seconds(15);
        c.start();
        seconds(15);
        assertEquals(1, host.turnOff);
        assertEquals(0, host.cancelled);
    }

    @Test
    public void cancelAfterTheEndDoesNothing() {
        c.start();
        seconds(10);
        c.cancel();
        assertEquals(0, host.cancelled);
        assertEquals(1, host.turnOff);
    }

    @Test
    public void startTwiceShowsTenOnce() {
        c.start();
        c.start();
        assertEquals("[show 10]", host.log.toString());
    }

    @Test
    public void secondBeforeStartDoesNothing() {
        c.second();
        assertEquals(0, host.log.size());
    }

    @Test
    public void rowCancelledMeansNoTurnOff() {
        host.armed = false; // row 0 or another start: both are "not the same timer"
        c.start();
        seconds(10);
        assertEquals(1, host.notArmed);
        assertEquals(0, host.turnOff);
        assertEquals(0, host.dryDone);
        assertEquals(0, host.asked); // the dry-run flag is not even looked at
    }

    @Test
    public void armedIsAskedOnlyAtZero() {
        c.start();
        seconds(9);
        host.armed = false;
        assertEquals(0, host.notArmed);
        c.second();
        assertEquals(1, host.notArmed);
    }

    @Test
    public void unreadableTimerFailsClosed() {
        host.throwArmed = true;
        c.start();
        seconds(10);
        assertEquals(1, host.notArmed);
        assertEquals(0, host.turnOff);
    }

    @Test
    public void abandonSilencesEverything() {
        c.start();
        seconds(2);
        c.abandon();
        seconds(20);
        c.cancel();
        assertEquals(0, host.turnOff + host.cancelled + host.notArmed + host.dryDone);
    }
}
