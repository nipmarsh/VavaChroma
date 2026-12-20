package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class LightSessionTest {
    private long now = 1000;
    private final List<String> sent = new ArrayList<>();
    private final List<Long> sentAt = new ArrayList<>();
    private final LightSession s = new LightSession(() -> now, (m, b) -> {
        sent.add(m + ":" + b);
        sentAt.add(now);
    });

    private void run(long ms, boolean locked) {
        for (long end = now + ms; now < end; now += 10) s.tick(locked);
        s.tick(locked);
    }

    @Test
    public void sliderSendsLiveAtMostEvery150ms() {
        run(0, false);
        long start = now;
        assertTrue(s.slide(5, false));
        run(0, false);
        assertEquals(1, sent.size());                      // the first move: at once
        assertEquals(start, (long) sentAt.get(0));
        run(60, false);
        assertTrue(s.slide(6, false));
        run(60, false);
        assertTrue(s.slide(7, false));                     // replaces 6, still due 150 ms after the first write
        run(20, false);
        assertEquals(1, sent.size());
        run(50, false);
        assertEquals(2, sent.size());
        assertEquals("2:7", sent.get(1));
        assertEquals(start + LightSession.SLIDER_DELAY_MS, (long) sentAt.get(1));
        run(2000, false);
        assertEquals(2, sent.size());                      // nothing more without a move
    }

    @Test
    public void heldKeyNeverSendsFasterThan150ms() {
        run(0, false);
        for (int i = 0; i < 40; i++) {                     // a held key: a move every 50 ms for 2 s
            s.slide(1 + i % 10, false);
            run(50, false);
        }
        run(1000, false);
        for (int i = 1; i < sentAt.size(); i++) {
            assertTrue(sentAt.get(i) - sentAt.get(i - 1) >= LightSession.SLIDER_DELAY_MS);
        }
        assertTrue(sent.size() >= 12);                     // live: several values on the way, not one at the end
    }

    @Test
    public void moveAfterAPauseIsSentAtOnce() {
        s.slide(4, false);
        run(2000, false);
        long t = now;
        s.slide(5, false);
        run(0, false);
        assertEquals(2, sent.size());
        assertEquals(t, (long) sentAt.get(1));
    }

    @Test
    public void valueThatComesBackIsSentOnce() {
        s.slide(6, false);
        s.slide(7, false);
        s.slide(6, false);
        run(1000, false);
        assertEquals(1, sent.size());          // VAVA may send twice here: never more than VAVA
        assertEquals("2:6", sent.get(0));
    }

    @Test
    public void modeSendsAtOnceWithStoredBrightness() {
        assertTrue(s.chooseMode(1, false));
        s.tick(false);
        assertEquals(1, sent.size());
        assertEquals("1:" + LightPlan.STORED, sent.get(0));
        assertTrue(s.chooseMode(1, false));    // OK on the mode in use sends again, as VAVA
        run(200, false);
        assertEquals(2, sent.size());
    }

    @Test
    public void refusedWhileLocked() {
        assertFalse(s.slide(4, true));
        assertFalse(s.chooseMode(0, true));
        run(1000, true);
        assertEquals(0, sent.size());
        assertEquals(0, s.waiting());
    }

    @Test
    public void nothingSentWhileLockedEvenIfQueued() {
        s.lock(false);
        s.slide(4, false);
        run(1000, true);
        run(1000, false);
        assertEquals(0, sent.size());
    }

    @Test
    public void lockTransitionDropsWaitingGeneralStrCmd() {
        HeatLock heat = new HeatLock();
        long t = 0;
        for (int i = 0; i < HeatLock.COOL_READINGS; i++) {
            t += HeatLock.POLL_MS;
            heat.onTemperatures(60, 40, 35, 35, 50, 25, t);
        }
        assertFalse(heat.locked(t));
        now = t;
        s.lock(heat.locked(now));
        assertTrue(s.slide(8, heat.locked(now)));
        assertEquals(1, s.waiting());
        now += 100;
        heat.onTemperatures(60, 40, 35, 35, 50, HeatLock.ENTER_ENV, now);   // a hot reading arrives
        assertTrue(heat.locked(now));
        assertTrue("unlocked -> locked drops the waiting light command", s.lock(heat.locked(now)));
        assertEquals(0, s.waiting());
        run(1000, heat.locked(now));
        assertEquals(0, sent.size());
        assertFalse(s.lock(true));             // already locked: nothing more to drop
    }

    @Test(expected = IllegalArgumentException.class)
    public void sliderOutsideRangeThrows() {
        s.slide(11, false);
    }

    @Test(expected = IllegalArgumentException.class)
    public void unknownModeThrows() {
        s.chooseMode(3, false);
    }

    @Test
    public void startupPressIsHeldAndSentWhenTheLockOpensWithin5s() {
        assertTrue(s.chooseMode(0, true, true));
        assertTrue(s.holding());
        assertTrue(s.chooseMode(1, true, true));      // the newest press only
        for (long end = now + 3000; now < end; now += 10) assertFalse(s.tick(true, true));
        assertEquals(0, sent.size());
        assertFalse(s.tick(false, false));             // the lock opens: the held press goes the normal way
        assertFalse(s.holding());
        run(100, false);
        assertEquals("1:-1", String.join(",", sent));
    }

    @Test
    public void startupHoldRefusedAfter5s() {
        assertTrue(s.slide(4, true, true));
        long first = now;
        now += 2000;
        assertTrue(s.slide(5, true, true));            // a later press does not extend the hold
        boolean refused = false;
        while (now < first + LightSession.START_HOLD_MS + 100 && !refused) {
            refused = s.tick(true, true);
            if (!refused) now += 10;
        }
        assertTrue(refused);
        assertEquals(first + LightSession.START_HOLD_MS, now);
        assertFalse(s.holding());
        run(1000, false);
        assertEquals(0, sent.size());
    }

    @Test
    public void startupHoldRefusedAtOnceWhenItTurnsHot() {
        assertTrue(s.slide(4, true, true));
        now += 100;
        assertTrue(s.tick(true, false));
        assertFalse(s.tick(true, false));              // said once
        run(1000, false);
        assertEquals(0, sent.size());
    }

    @Test
    public void notStartingIsRefusedAtOnce() {
        assertFalse(s.slide(4, true, false));
        assertFalse(s.chooseMode(0, true, false));
        assertFalse(s.holding());
    }
}
