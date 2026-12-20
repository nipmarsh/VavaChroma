package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class FocusSessionTest {
    private static final int L = FocusSession.KEYCODE_DPAD_LEFT, R = FocusSession.KEYCODE_DPAD_RIGHT;

    private final List<String> sent = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();
    private final FocusSession s = new FocusSession(() -> 0L, new FocusSession.Out() {
        @Override
        public void send(int dir, int n, boolean fromHook) {
            sent.add((dir > 0 ? "+" : "-") + n + (fromHook ? "h" : ""));
        }

        @Override
        public void log(String line) {
            logs.add(line);
        }
    });

    /** Ends the call in flight as returned. */
    private void ok() {
        s.onResult(true, true);
    }

    @Test
    public void keysMapToVavasParameters() {
        assertEquals(1, FocusSession.direction(R));
        assertEquals(-1, FocusSession.direction(L));
        assertEquals(0, FocusSession.direction(19));
        assertEquals(0, FocusSession.direction(23));
        assertEquals("[1, 2, 1]", java.util.Arrays.toString(FocusStep.forKey(FocusSession.keyCode(1))));
        assertEquals("[1, 1, 1]", java.util.Arrays.toString(FocusStep.forKey(FocusSession.keyCode(-1))));
    }

    @Test
    public void onePressOneStep() {
        assertTrue(s.onKeyDown(R, 0));
        assertEquals(List.of("+1"), sent);
        ok();
        assertTrue(s.onKeyDown(L, 0));
        ok();
        assertEquals(List.of("+1", "-2"), sent);
        assertEquals(0, s.net());
        assertEquals(2, s.calls());
        assertFalse(s.onKeyDown(19, 0));
        assertFalse(s.onKeyDown(23, 0));
        assertEquals(2, sent.size());
    }

    @Test
    public void heldKeyNeverQueuesBehindTheCallInFlight() {
        s.onKeyDown(R, 0);
        for (int i = 1; i <= 50; i++) assertFalse(s.onKeyDown(R, i));    // repeats while the call runs: dropped
        assertEquals(1, sent.size());
        ok();
        assertEquals(1, sent.size());                                       // nothing was waiting
        assertTrue(s.onKeyDown(R, 51));                                     // next repeat after it returned
        assertEquals(2, sent.size());
        ok();
        assertEquals(2, s.net());
    }

    @Test
    public void newPressWhileBusyWaitsAsOneStep() {
        s.onKeyDown(R, 0);
        assertTrue(s.onKeyDown(R, 0));
        assertTrue(s.onKeyDown(L, 0));      // replaces the waiting one: still one waiting
        assertFalse(s.onKeyDown(L, 1));     // a repeat while one waits: dropped
        assertEquals(1, sent.size());
        ok();
        assertEquals(List.of("+1", "-2"), sent);
        ok();
        assertEquals(2, sent.size());
        assertEquals(0, s.net());
    }

    @Test
    public void hookStepsOneByOneThenUndo() {
        s.hookSteps(5);
        for (int i = 0; i < 5; i++) {
            assertEquals(i + 1, sent.size());
            assertFalse(s.onKeyDown(L, 0));         // keys ignored while the hook runs
            ok();
        }
        assertEquals(5, s.net());
        assertTrue(logs.contains("focus hook done sent=5 net=5 calls=5"));
        s.hookSteps(-10);
        for (int i = 0; i < 10; i++) ok();
        assertEquals(-5, s.net());
        s.hookUndo();
        for (int i = 0; i < 5; i++) ok();
        assertEquals(0, s.net());
        assertEquals(20, s.calls());
        assertEquals(20, sent.size());
        assertEquals("+20h", sent.get(19));
        assertTrue(logs.contains("focus hook undo: steps=5 (net -5)"));
        assertTrue(logs.contains("focus hook done sent=5 net=0 calls=20"));
        s.hookUndo();
        assertTrue(logs.contains("focus hook undo: nothing to undo (net 0, calls 20)"));
        assertEquals(20, sent.size());
    }

    @Test
    public void undoCountsKeySteps() {
        s.onKeyDown(R, 0);
        ok();
        s.onKeyDown(R, 0);
        ok();
        s.hookUndo();
        ok();
        ok();
        assertEquals(List.of("+1", "+2", "-3h", "-4h"), sent);
        assertEquals(0, s.net());
    }

    @Test
    public void hookRangeChecked() {
        s.hookSteps(21);
        s.hookSteps(-21);
        s.hookSteps(0);
        assertTrue(sent.isEmpty());
        assertTrue(logs.contains("focus hook steps=21 refused: not in -20..20"));
        assertTrue(logs.contains("focus hook steps=-21 refused: not in -20..20"));
        assertTrue(logs.contains("focus hook steps=0: nothing to send"));
        s.hookSteps(-20);
        for (int i = 0; i < 20; i++) ok();
        assertEquals(-20, s.net());
    }

    @Test
    public void hookWaitsForTheKeyStepInFlight() {
        s.onKeyDown(R, 0);
        s.hookSteps(-2);
        assertEquals(1, sent.size());
        ok();
        assertEquals(List.of("+1", "-2h"), sent);
        ok();
        ok();
        assertEquals(-1, s.net());
    }

    @Test
    public void failedStepStopsTheHookAndIsNotCountedInNet() {
        s.hookSteps(3);
        ok();
        s.onResult(true, false);
        assertEquals(2, sent.size());
        assertEquals(1, s.net());
        assertEquals(2, s.calls());
        assertTrue(logs.contains("focus hook stopped: step failed, sent=1 net=1 calls=2"));
        s.onResult(true, true);                 // nothing in flight: ignored
        assertEquals(1, s.net());
    }

    @Test
    public void refusedStepIsNotACall() {
        s.onKeyDown(R, 0);
        s.onResult(false, false);
        assertEquals(0, s.calls());
        assertEquals(0, s.net());
        s.onKeyDown(R, 0);
        assertEquals("+1", sent.get(1));        // the next call is still number 1
    }

    @Test
    public void stopDropsWaitingAndHooks() {
        s.onKeyDown(R, 0);
        s.onKeyDown(R, 0);                      // waiting
        s.hookSteps(4);
        s.stop("screen closed");
        ok();                                   // the call in flight ends; nothing else goes out
        assertEquals(1, sent.size());
        assertEquals(1, s.net());
        assertFalse(s.onKeyDown(R, 0));
        assertTrue(logs.get(logs.size() - 1).startsWith("focus hook stopped: screen closed"));
        s.hookSteps(1);
        assertEquals("focus hook ignored: screen stopped", logs.get(logs.size() - 1));
        s.hookUndo();
        assertEquals("focus hook ignored: screen stopped", logs.get(logs.size() - 1));
        assertEquals(1, sent.size());
        s.resume();
        assertTrue(s.onKeyDown(L, 0));
        assertEquals(2, sent.size());
    }

    @Test
    public void undoIsCappedAtTwentyPerRequest() {
        for (int i = 0; i < 25; i++) {
            assertTrue(s.onKeyDown(R, 0));
            ok();
        }
        assertEquals(25, s.net());
        s.hookUndo();
        assertTrue(logs.contains("focus hook undo: capped -20 of -25"));
        assertTrue(logs.contains("focus hook undo: steps=-20 (net 25)"));
        for (int i = 0; i < 20; i++) ok();
        assertEquals(45, sent.size());
        assertEquals(5, s.net());
        assertFalse(s.hookBusy());
        s.hookUndo();                           // the rest only through another undo request
        assertEquals("focus hook undo: steps=-5 (net 5)", logs.get(logs.size() - 1));
        for (int i = 0; i < 5; i++) ok();
        assertEquals(0, s.net());
        assertEquals(50, s.calls());
        assertEquals(50, sent.size());
    }

    @Test
    public void undoCapWorksTheOtherWay() {
        for (int i = 0; i < 21; i++) {
            s.onKeyDown(L, 0);
            ok();
        }
        s.hookUndo();
        assertTrue(logs.contains("focus hook undo: capped 20 of 21"));
        for (int i = 0; i < 20; i++) ok();
        assertEquals(-1, s.net());
    }
}
