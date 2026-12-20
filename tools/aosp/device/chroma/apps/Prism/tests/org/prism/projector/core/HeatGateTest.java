package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class HeatGateTest {
    private long now = 0;
    private final HeatGate g = new HeatGate(() -> now);

    private void unlock() {
        for (int i = 0; i < HeatLock.COOL_READINGS; i++) {
            now += HeatLock.POLL_MS;
            g.onTemperatures(60, 40, 35, 35, 50, 25, now);
        }
    }

    @Test
    public void viewFollowsTheLock() {
        assertEquals("stale", g.view().source(now));
        assertTrue(g.view().starting(now));
        unlock();
        assertNull(g.view().source(now));
        assertEquals("stale", g.view().source(now + HeatLock.STALE_MS + 1));
        g.onTemperatures(60, 40, 35, 35, 50, HeatLock.ENTER_ENV, now);
        assertEquals("temperature", g.view().source(now));
        assertFalse(g.view().starting(now));
        g.onSignal(true);
        assertEquals("signal", g.view().source(now));
        g.onSignal(false);
        g.reset();
        assertEquals("stale", g.view().source(now));
    }

    @Test
    public void whileOpenGetsTheReasonNow() {
        assertEquals("stale", g.whileOpen(why -> why));
        unlock();
        assertNull(g.whileOpen(why -> why));
    }

    /** A send in progress (whileOpen body that sleeps) holds the lock: a view read never waits for it, a change does. */
    @Test(timeout = 10000)
    public void viewNeverBlocksWhileASendIsInProgress() throws Exception {
        unlock();
        CountDownLatch inSend = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> g.whileOpen(why -> {
            inSend.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);       // the fake setGeneralStrCmd, slow
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return why;
        }));
        worker.start();
        assertTrue(inSend.await(5, TimeUnit.SECONDS));
        long t0 = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            assertFalse(g.view().locked(now));          // the UI tick's read
            assertNull(g.view().source(now));
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue("view reads took " + ms + " ms during the send", ms < 500);

        Thread change = new Thread(() -> g.onTemperatures(60, 40, 35, 35, 50, HeatLock.ENTER_ENV, now));
        change.start();
        change.join(300);
        assertTrue("a change waits for the send to finish", change.isAlive());
        assertNull("not applied during the send", g.view().source(now));
        release.countDown();
        worker.join(5000);
        change.join(5000);
        assertEquals("temperature", g.view().source(now));
    }
}
