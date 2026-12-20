package org.prism.projector.core;

import static org.junit.Assert.assertEquals;

import java.util.Random;
import org.junit.Test;

public class MusicQueueTest {
    private static MusicQueue q(int size, LoopMode m) { return new MusicQueue(size, m, new Random(1)); }

    @Test public void allWrapsAtTheEnd() {
        MusicQueue q = q(3, LoopMode.ALL);
        q.jump(2);
        assertEquals(0, q.completed());
        assertEquals(0, q.current());
    }

    @Test public void oneRepeatsButNextMovesOn() {
        MusicQueue q = q(3, LoopMode.ONE);
        q.jump(1);
        assertEquals(1, q.completed());
        assertEquals(2, q.next());
        assertEquals(2, q.current());
    }

    @Test public void previousWrapsAtZero() {
        MusicQueue q = q(4, LoopMode.ALL);
        assertEquals(3, q.previous());
        assertEquals(2, q.previous());
    }

    @Test public void allFailedStopsAfterOneRound() {
        MusicQueue q = q(4, LoopMode.ALL);
        assertEquals(1, q.failed());
        assertEquals(2, q.failed());
        assertEquals(3, q.failed());
        assertEquals(-1, q.failed());
    }

    @Test public void playedResetsTheFailureCount() {
        MusicQueue q = q(3, LoopMode.ALL);
        assertEquals(1, q.failed());
        assertEquals(2, q.failed());
        q.played();
        assertEquals(0, q.failed());
        assertEquals(1, q.failed());
        assertEquals(-1, q.failed());
    }

    @Test public void failedStaysMinusOne() {
        MusicQueue q = q(2, LoopMode.ALL);
        q.failed();
        assertEquals(-1, q.failed());
        assertEquals(-1, q.failed());
        assertEquals(-1, q.failed());
    }

    @Test public void emptyQueue() {
        MusicQueue q = q(0, LoopMode.ALL);
        assertEquals(-1, q.next());
        assertEquals(-1, q.previous());
        assertEquals(-1, q.completed());
        assertEquals(-1, q.failed());
    }

    @Test public void singleItem() {
        MusicQueue q = q(1, LoopMode.ALL);
        assertEquals(0, q.next());
        assertEquals(0, q.previous());
        assertEquals(0, q.completed());
        assertEquals(-1, q.failed());
    }

    @Test public void shuffleSameSeedSameOrder() {
        MusicQueue a = new MusicQueue(7, LoopMode.SHUFFLE, new Random(42));
        MusicQueue b = new MusicQueue(7, LoopMode.SHUFFLE, new Random(42));
        for (int i = 0; i < 20; i++) assertEquals(a.completed(), b.completed());
    }

    @Test public void userNextInShuffleIsSequential() {
        MusicQueue q = q(4, LoopMode.SHUFFLE);
        assertEquals(1, q.next());
        assertEquals(2, q.next());
    }

    @Test public void nullRandomInShuffleStillWorks() {
        MusicQueue q = new MusicQueue(3, LoopMode.SHUFFLE, null);
        int n = q.completed();
        assertEquals(true, n >= 0 && n < 3);
    }

    @Test public void cycleOrder() {
        MusicQueue q = q(3, LoopMode.ALL);
        assertEquals(LoopMode.ONE, q.cycle());
        assertEquals(LoopMode.SHUFFLE, q.cycle());
        assertEquals(LoopMode.ALL, q.cycle());
    }

    @Test public void shuffleCompletedStaysInRange() {
        MusicQueue q = q(5, LoopMode.SHUFFLE);
        for (int i = 0; i < 50; i++) {
            int n = q.completed();
            assertEquals(true, n >= 0 && n < 5);
            assertEquals(n, q.current());
        }
    }
}
