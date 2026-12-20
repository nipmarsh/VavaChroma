package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class CommandPacerTest {
    private long now;
    private final List<String> sent = new ArrayList<>();
    private final List<Long> sentAt = new ArrayList<>();
    private final CommandPacer pacer = new CommandPacer(() -> now, c -> {
        sent.add(c.kind + ":" + c.payload);
        sentAt.add(now);
    });

    private static CommandPacer.Command cmd(String kind, Object p) {
        return CommandPacer.Command.of(kind, p);
    }

    @Test
    public void gapAfterStrCmd() {
        assertTrue(pacer.offer(cmd("generalStrCmd", "a")));
        pacer.tick();
        assertEquals(1, sent.size());
        // same kind waiting is not possible now (first was sent), so this one queues
        assertTrue(pacer.offer(cmd("generalStrCmd", "b")));
        now = 99;
        pacer.tick();
        assertEquals(1, sent.size());
        now = 100;
        pacer.tick();
        assertEquals(2, sent.size());
        assertEquals(100L, (long) sentAt.get(1));
    }

    @Test
    public void gapsPerKind() {
        assertEquals(100, cmd("generalStrCmd", null).gapMs);
        assertEquals(100, cmd("trapezoid", null).gapMs);
        assertEquals(0, cmd("focus", null).gapMs);
    }

    @Test
    public void heldKeyDropsBacklog() {
        int offered = 0;
        for (int i = 0; i < 30; i++) {
            now = i * 10;
            pacer.offer(cmd("focus", i));
            assertTrue(pacer.waiting() <= 1);
            if (i % 3 == 0) pacer.tick();
            assertTrue(pacer.waiting() <= 1);
            offered++;
        }
        now = 400;
        pacer.tick();
        pacer.tick();
        int count = sent.size();
        assertEquals(0, pacer.waiting());
        now = 1000;
        pacer.tick();
        assertEquals(count, sent.size());
        assertTrue(count < offered);
        // the last value always gets through
        assertEquals("focus:29", sent.get(sent.size() - 1));
    }

    @Test
    public void newestReplacesWaitingOfSameKind() {
        assertTrue(pacer.offer(cmd("focus", 1)));
        assertFalse(pacer.offer(cmd("focus", 2)));
        pacer.tick();
        assertEquals(1, sent.size());
        assertEquals("focus:2", sent.get(0));
    }

    @Test
    public void oneAtATime() {
        pacer.offer(cmd("focus", 1));
        pacer.offer(cmd("trapezoid", 2));
        pacer.offer(cmd("generalStrCmd", 3));
        pacer.tick();
        assertEquals(1, sent.size());
        pacer.tick();
        assertEquals(2, sent.size());
        pacer.tick();
        assertEquals(2, sent.size()); // trapezoid gap or strCmd behind it: the gap holds the next one
        now = 100;
        pacer.tick();
        assertEquals(3, sent.size());
    }

    @Test
    public void delayedCommandWaitsForItsDelay() {
        pacer.offer(cmd("generalStrCmd", "x"), 500);
        now = 499;
        pacer.tick();
        assertEquals(0, sent.size());
        now = 500;
        pacer.tick();
        assertEquals(1, sent.size());
    }

    @Test
    public void heatLockDropsPendingLight() {
        HeatLock heat = new HeatLock();
        pacer.offer(cmd("generalStrCmd", LightPresets.command(3)), 500);
        pacer.offer(cmd("focus", 7));
        heat.onSignal(true);
        if (heat.locked(now)) pacer.drop("generalStrCmd");
        assertTrue(heat.locked(now));
        now = 600;
        pacer.tick();
        pacer.tick();
        assertEquals(1, sent.size());
        assertEquals("focus:7", sent.get(0));
    }
}
