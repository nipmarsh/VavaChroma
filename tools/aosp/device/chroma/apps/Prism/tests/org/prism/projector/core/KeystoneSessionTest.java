package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class KeystoneSessionTest {
    private static final int UP = KeystoneSession.KEYCODE_DPAD_UP, DOWN = KeystoneSession.KEYCODE_DPAD_DOWN,
        LEFT = KeystoneSession.KEYCODE_DPAD_LEFT, RIGHT = KeystoneSession.KEYCODE_DPAD_RIGHT;

    /** The user's live keystone read on the projector (2026-12-14 23:10), in parcel order. */
    private static final int[] LIVE = {0, 40, 40, 0, 33, -67, 44, 27, 0, 0, 0, -38, 0, 16, -54, 0, -59, -1, -49};

    private long now = 1000;
    private final List<KeystoneSession.Write> sent = new ArrayList<>();
    private final List<String> logs = new ArrayList<>();
    private final KeystoneSession s = new KeystoneSession(() -> now, new KeystoneSession.Out() {
        @Override
        public void send(KeystoneSession.Write w) {
            sent.add(w);
        }

        @Override
        public void wakeIn(int ms) {}

        @Override
        public void log(String line) {
            logs.add(line);
        }
    });

    /** VAVA's onPause: the calls are made at once (recorded in {@code sent}), sleeps advance the clock. */
    private final List<Integer> sleeps = new ArrayList<>();
    private boolean blockingOk = true;
    private final KeystoneSession.Blocking blocking = new KeystoneSession.Blocking() {
        @Override
        public boolean call(KeystoneSession.Write w) {
            sent.add(w);
            return blockingOk;
        }

        @Override
        public void sleep(int ms) {
            sleeps.add(ms);
            now += ms;
        }
    };

    private static String str(KeystoneSession.Write w) {
        return w.mode + "/" + w.coordinate + "/" + KeystoneSession.join(w.values);
    }

    /** Ends the call in flight (a READ answers with {@code read}), lets time pass, and ticks. */
    private void ok() {
        KeystoneSession.Write w = sent.get(sent.size() - 1);
        if (w.mode == KeystoneSession.READ) s.onRead(w.values); else s.onResult(true, "ok");
        now += 200;
        s.tick();
    }

    private void drain() {
        for (int i = 0; i < 50 && s.busy(); i++) ok();
    }

    private static int[] with(int[] v, int index, int value) {
        int[] w = v.clone();
        w[index] = value;
        return w;
    }

    @Test
    public void openSendsStartupWithTheReadValuesUnchanged() {
        s.open(LIVE);
        assertEquals(1, sent.size());
        assertEquals("0/-1/" + KeystoneSession.join(LIVE), str(sent.get(0)));
        assertTrue(s.directionMode());
        assertEquals(0, s.point());
        assertTrue(s.resetEnabled());
    }

    @Test
    public void keyChangesOnlyTheMovedFieldMiddlePassesThrough() {
        int[] read = LIVE.clone();
        read[9] = 7;            // MiddleX as read (not 0): passed through
        read[10] = -3;
        s.open(read);
        ok();
        assertTrue(s.onKeyDown(RIGHT));          // top left X 40 -> 41
        int[] want = with(read, 1, 41);
        want[0] = 0;                              // CoordinatesIndex = moved coordinate 0
        assertEquals("3/0/" + KeystoneSession.join(want), str(sent.get(1)));
        s.onKeyUp(RIGHT);
        ok();
        now += 200;
        assertTrue(s.onKeyDown(DOWN));            // top left Y 40 -> 41
        want = with(want, 2, 41);
        want[0] = 1;
        assertEquals("3/1/" + KeystoneSession.join(want), str(sent.get(2)));
    }

    @Test
    public void throttleAndHeldStepAsVava() {
        s.open(LIVE);
        ok();
        assertTrue(s.onKeyDown(RIGHT));          // step 1: 41
        now += 50;                                // repeat within 100 ms of the previous key: ignored
        assertTrue(s.onKeyDown(RIGHT));
        ok();
        assertEquals(2, sent.size());
        assertTrue(s.onKeyDown(RIGHT));          // same key again before key-up: step 5 -> 46
        assertEquals(46, sent.get(sent.size() - 1).values[1]);
        ok();
        s.onKeyUp(RIGHT);
        now += 200;
        s.onKeyDown(RIGHT);                       // a new press: step 1 -> 47
        assertEquals(47, sent.get(sent.size() - 1).values[1]);
    }

    @Test
    public void heldKeyNeverQueuesMoreThanOneWaitingSet() {
        s.open(LIVE);                             // STARTUP in flight, not ended
        for (int i = 0; i < 5; i++) {
            now += 150;
            s.onKeyDown(RIGHT);
        }
        assertEquals(1, sent.size());
        ok();                                     // STARTUP ends: only the newest SET goes
        drain();
        assertEquals(2, sent.size());
        assertEquals(40 + 1 + 5 * 4, sent.get(1).values[1]);
    }

    @Test
    public void limitsClampAndNothingSentAtTheLimit() {
        int[] v = LIVE.clone();
        v[1] = 399;                               // top left X, range 0..400
        s.open(v);
        ok();
        s.onKeyDown(RIGHT);
        ok();
        now += 150;
        s.onKeyDown(RIGHT);                       // step 5 from 399... limited to 400
        assertEquals(400, sent.get(sent.size() - 1).values[1]);
        ok();
        int n = sent.size();
        now += 150;
        s.onKeyDown(RIGHT);
        assertEquals(n, sent.size());             // at the limit: nothing
        assertTrue(logs.get(logs.size() - 1).contains("at limit, nothing sent"));
    }

    @Test
    public void spanShortensTheMove() {
        int[] v = new int[KeystoneSession.SIZE];
        v[2] = 300;       // TopLeftY
        v[8] = -29;       // LeftMiddleY: span 329
        s.open(v);
        ok();
        s.back();         // leave direction mode on top left
        drain();
        s.enter(3);       // left middle
        now += 200;
        s.onKeyDown(UP);  // Y -1 -> span 330: allowed
        assertEquals(-30, sent.get(sent.size() - 1).values[8]);
        ok();
        s.onKeyUp(UP);
        now += 200;
        int n = sent.size();
        s.onKeyDown(UP);  // would be 331
        assertEquals(n, sent.size());
        assertEquals(-30, KeystoneSession.target(s.values(), 7, -1, 5));
        assertTrue(KeystoneLimits.spanOk(300, -30));
    }

    @Test
    public void readValuesOutsideTheRangeArePassedThroughNotCorrected() {
        int[] v = LIVE.clone();
        v[1] = -2;                                // VAVA's step-5 overshoot can store this
        s.open(v);
        assertEquals(-2, sent.get(0).values[1]);
        ok();
        s.onKeyDown(DOWN);                        // moves Y only; X -2 passes through
        assertEquals(-2, sent.get(1).values[1]);
        assertNull(KeystoneSession.refusal(3, 1, sent.get(1).values, v));
        ok();
        s.onKeyUp(DOWN);
        now += 200;
        s.onKeyDown(LEFT);                        // further out: nothing
        assertEquals(2, sent.size());
        now += 200;
        s.onKeyUp(LEFT);
        s.onKeyDown(RIGHT);                       // back into range: 0
        assertEquals(0, sent.get(2).values[1]);
    }

    @Test
    public void okSavesAfterTheDelayAndKeepsThePoint() {
        s.open(LIVE);
        ok();
        s.onKeyDown(RIGHT);
        ok();
        assertTrue(s.ok());
        assertFalse(s.directionMode());
        long handed = now;
        s.tick();
        assertEquals(2, sent.size());             // 100 ms not yet passed
        now = handed + KeystoneSession.SAVE_DELAY_MS;
        s.tick();
        assertEquals(3, sent.size());
        assertEquals("5/-1/" + KeystoneSession.join(with(LIVE, 1, 41)), str(sent.get(2)));
        ok();
        s.leave(blocking);                                // the kept point stays at 41 on leaving
        drain();
        assertEquals(41, sent.get(sent.size() - 1).values[1]);
    }

    @Test
    public void backAndLeaveSendVavasPreviousStateWithMiddleAndIndexZero() {
        int[] read = LIVE.clone();
        read[0] = 4;
        read[9] = 7;
        s.open(read);
        ok();
        s.onKeyDown(RIGHT);
        ok();
        assertTrue(s.back());                     // in direction mode: stays on the screen
        assertFalse(s.directionMode());
        drain();
        int[] want = read.clone();
        want[0] = 0;
        want[9] = 0;
        assertEquals("3/-1/" + KeystoneSession.join(want), str(sent.get(2)));
        assertEquals("5/-1/" + KeystoneSession.join(want), str(sent.get(3)));
        assertFalse(s.back());                    // outside direction mode Back closes the screen
        s.leave(blocking);
        s.close();
        drain();
        assertEquals(KeystoneSession.SET, sent.get(4).mode);
        assertEquals(KeystoneSession.SAVE, sent.get(5).mode);
        assertEquals("1/-1/" + KeystoneSession.join(want), str(sent.get(6)));
        assertEquals(7, sent.size());
    }

    @Test
    public void vavasDeviceSequenceOpenBackBack() {
        // device log: open = 1 call, Back (direction mode) = 2, Back (leave) = SET + SAVE + TERMINATE
        s.open(LIVE);
        drain();
        s.back();
        drain();
        s.leave(blocking);
        s.close();
        drain();
        List<Integer> modes = new ArrayList<>();
        for (KeystoneSession.Write w : sent) modes.add(w.mode);
        assertEquals(List.of(0, 3, 5, 3, 5, 1), modes);
        for (KeystoneSession.Write w : sent) {
            assertTrue(KeystoneSession.sameCoordinates(w.values, LIVE));
        }
    }

    @Test
    public void resetIsAllZerosAndOnlyWhenSomethingIsKept() {
        s.open(LIVE);
        ok();
        assertTrue(s.reset());
        assertEquals("-1/-1/" + KeystoneSession.join(new int[19]), str(sent.get(1)));
        assertTrue(s.directionMode());
        assertEquals(0, s.point());
        assertFalse(s.resetEnabled());
        ok();
        assertFalse(s.reset());
    }

    @Test
    public void refusalRules() {
        int[] v = new int[19];
        assertNotNull(KeystoneSession.refusal(2, -1, v, null));
        assertNotNull(KeystoneSession.refusal(3, 8, with(v, 0, 8), null));         // middle is never moved
        assertNotNull(KeystoneSession.refusal(3, 0, with(v, 1, 401), null));        // out of range
        assertNotNull(KeystoneSession.refusal(3, 2, v, null));                       // CoordinatesIndex differs
        assertNull(KeystoneSession.refusal(3, 0, with(v, 1, 400), null));
        assertNotNull(KeystoneSession.refusal(5, -1, with(v, 1, -2), null));        // out of range, not read
        assertNull(KeystoneSession.refusal(5, -1, with(v, 1, -2), with(v, 1, -2))); // as read: passed through
        assertNotNull(KeystoneSession.refusal(3, -1, with(v, 9, 3), null));         // middle not 0 nor read
        assertNull(KeystoneSession.refusal(3, -1, with(v, 9, 3), with(v, 9, 3)));
        int[] wide = with(with(v, 2, 300), 8, -31);                                // span 331
        assertNotNull(KeystoneSession.refusal(3, -1, wide, null));
        assertNull(KeystoneSession.refusal(3, -1, wide, wide));
        assertNull(KeystoneSession.refusal(0, -1, LIVE, LIVE));
        assertNull(KeystoneSession.refusal(3, -1, LIVE, null));                      // the live values are all in range
    }

    @Test
    public void hookSetPressResetRead() {
        s.open(LIVE);
        drain();
        int[] zeros = new int[18];
        s.hookSet(zeros);
        drain();
        assertTrue(logs.get(logs.size() - 1).startsWith("keystone hook done op=set readback="));
        assertTrue(logs.get(logs.size() - 1).endsWith("match=yes"));
        s.hookPress(4, RIGHT, 1);                 // right middle X is 0..-400: right is outward
        drain();
        assertTrue(logs.stream().anyMatch(l -> l.contains("at limit, nothing sent")));
        s.hookPress(4, LEFT, 3);
        drain();
        assertEquals(-3, s.values()[11]);
        assertEquals(KeystoneSession.SAVE, sent.get(sent.size() - 2).mode);
        s.hookReset();
        drain();
        assertEquals(KeystoneSession.RESET, sent.get(sent.size() - 2).mode);
        int[] back = new int[18];
        System.arraycopy(LIVE, 1, back, 0, 18);
        s.hookSet(back);
        drain();
        assertTrue(KeystoneSession.sameCoordinates(s.values(), LIVE));
        int[] bad = back.clone();
        bad[0] = 999;
        s.hookSet(bad);
        assertTrue(logs.get(logs.size() - 1).contains("result=refused"));
    }

    @Test
    public void aFailedWriteDropsTheRestAndReadsBack() {
        s.open(LIVE);
        ok();
        s.onKeyDown(RIGHT);
        s.ok();
        s.onResult(false, "failed: x");
        now += 200;
        s.tick();
        KeystoneSession.Write w = sent.get(sent.size() - 1);
        assertEquals(KeystoneSession.READ, w.mode);
        s.onRead(LIVE);
        assertTrue(KeystoneSession.sameCoordinates(s.values(), LIVE));
        assertFalse(s.busy());
    }

    @Test
    public void leaveIsMadeAtOnceAndWaitedForLikeVavasOnPause() {
        s.open(LIVE);
        ok();                                     // STARTUP ended at 1000, clock now 1200
        s.onKeyDown(RIGHT);                       // a SET in flight (handed at 1200)
        int before = sent.size();
        s.onKeyDown(RIGHT);                       // throttled? no: 0 ms later is within 100 ms, so nothing
        s.leave(blocking);
        // made at once, on the caller's thread: SET, 100 ms, SAVE, with the kept values (the moved point back)
        assertEquals(before + 2, sent.size());
        int[] want = LIVE.clone();
        want[0] = 0;
        assertEquals("3/-1/" + KeystoneSession.join(want), str(sent.get(before)));
        assertEquals("5/-1/" + KeystoneSession.join(want), str(sent.get(before + 1)));
        assertTrue(sleeps.contains(KeystoneSession.SAVE_DELAY_MS));
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("keystone leave: SET + SAVE")));
        // the key SET that was in flight ends afterwards: nothing more is sent, and the next call keeps the gap
        long saveAt = now;
        s.onResult(true, "ok");
        s.close();
        s.tick();
        assertEquals(before + 2, sent.size());    // TERMINATE not within 100 ms of the SAVE
        now = saveAt + 100;
        s.tick();
        assertEquals("1/-1/" + KeystoneSession.join(want), str(sent.get(sent.size() - 1)));
    }

    @Test
    public void leaveReplacesWaitingWritesAndKeepsAHookRead() {
        s.open(LIVE);
        ok();
        s.hookPress(0, RIGHT, 2);                 // SETs + SAVE + READ waiting
        int before = sent.size();
        s.leave(blocking);
        assertTrue(logs.stream().anyMatch(l -> l.contains("waiting write(s) replaced")));
        assertEquals(KeystoneSession.SET, sent.get(before).mode);
        assertEquals(KeystoneSession.SAVE, sent.get(before + 1).mode);
        drain();
        assertEquals(KeystoneSession.READ, sent.get(sent.size() - 1).mode);
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("keystone hook done op=press readback=")));
    }

    @Test
    public void leaveWithAFailedSetSendsNoSave() {
        s.open(LIVE);
        ok();
        blockingOk = false;
        int before = sent.size();
        s.leave(blocking);
        assertEquals(before + 1, sent.size());
        assertEquals(KeystoneSession.SET, sent.get(before).mode);
        assertTrue(logs.contains("keystone stopped: leave SET failed, SAVE not sent"));
    }

    @Test
    public void aFailedWriteAfterCloseEndsTheHookRequest() {
        s.open(LIVE);
        ok();
        s.hookSet(java.util.Arrays.copyOfRange(LIVE, 1, 19));
        s.close();                                // the hook SET is in flight (made at once)
        KeystoneSession.Write w = sent.get(sent.size() - 1);
        assertEquals(KeystoneSession.SET, w.mode);
        s.onResult(false, "failed: test");
        assertTrue(logs.stream().anyMatch(l -> l.startsWith("keystone hook done op=set result=failed: failed: test")));
        s.hookRead();                             // a new request is not refused as "still running"
        assertFalse(logs.stream().anyMatch(l -> l.contains("still running")));
    }

    @Test
    public void hookWhileClosingIsLogged() {
        s.hookIgnoredClosing("set");
        assertTrue(logs.contains("keystone hook ignored: screen closing (op=set)"));
    }

    // Image > Reset (VAVA ConfirmWindow.resetProjector): read, STARTUP(read), SET(zeros), TERMINATE(zeros)

    @Test
    public void imageResetIsVavasThreeStepsNoSave() {
        KeystoneSession.Write[] w = KeystoneSession.imageResetSteps(LIVE);
        assertEquals(3, w.length);
        assertEquals(KeystoneSession.STARTUP, w[0].mode);
        assertEquals(KeystoneSession.SET, w[1].mode);
        assertEquals(KeystoneSession.TERMINATE, w[2].mode);
        assertTrue(java.util.Arrays.equals(LIVE, w[0].values));
        int[] zeros = new int[KeystoneSession.SIZE];
        assertTrue(java.util.Arrays.equals(zeros, w[1].values));
        assertTrue(java.util.Arrays.equals(zeros, w[2].values));
        for (KeystoneSession.Write x : w) {
            assertFalse("no SAVE in VAVA's image reset", x.mode == KeystoneSession.SAVE);
            assertEquals(-1, x.coordinate);
        }
    }

    @Test
    public void imageResetStepsPassTheGuardRules() {
        for (KeystoneSession.Write x : KeystoneSession.imageResetSteps(LIVE)) {
            assertNull(KeystoneSession.refusal(x.mode, x.coordinate, x.values, LIVE));
        }
    }

    @Test
    public void imageResetStartupKeepsTheReadValuesEvenOutsideTheLimits() {
        int[] odd = LIVE.clone();
        odd[2] = 999;                       // outside VAVA's limits, but it is what the projector answered
        KeystoneSession.Write[] w = KeystoneSession.imageResetSteps(odd);
        assertEquals(999, w[0].values[2]);
        assertNull(KeystoneSession.refusal(w[0].mode, w[0].coordinate, w[0].values, odd));
        odd[2] = 0;
        assertEquals("the steps keep their own copy", 999, w[0].values[2]);
    }

    @Test
    public void imageResetWithoutAReadSendsNothing() {
        assertEquals(0, KeystoneSession.imageResetSteps(null).length);
        assertEquals(0, KeystoneSession.imageResetSteps(new int[3]).length);
    }
}
