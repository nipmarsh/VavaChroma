package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CardBackTest {
    @Test public void backOnARunningCopyIsStop() {
        assertEquals(CardBack.Action.STOP, CardBack.copy(true, false));
    }

    @Test public void secondBackAfterStopClosesTheCard() {
        assertEquals(CardBack.Action.CLOSE, CardBack.copy(true, true));
    }

    @Test public void backWithNoCopyRunningClosesTheCard() {
        assertEquals(CardBack.Action.CLOSE, CardBack.copy(false, false));
        assertEquals(CardBack.Action.CLOSE, CardBack.copy(false, true));
    }

    @Test public void deletingWaitsThenLetsBackClose() {
        assertEquals(CardBack.Action.WAIT, CardBack.busy(1000, 1000));
        assertEquals(CardBack.Action.WAIT, CardBack.busy(1000, 1000 + CardBack.BUSY_ESCAPE_MS - 1));
        assertEquals(CardBack.Action.CLOSE, CardBack.busy(1000, 1000 + CardBack.BUSY_ESCAPE_MS));
    }

    @Test public void staleCopyCardOnResume() {
        assertTrue(CardBack.staleCopyCard(true, false, 0, CardBack.STALE_COPY_MS));
        assertFalse(CardBack.staleCopyCard(true, false, 0, CardBack.STALE_COPY_MS - 1));   // the service is starting
        assertFalse(CardBack.staleCopyCard(true, true, 0, 60_000));
        assertFalse(CardBack.staleCopyCard(false, false, 0, 60_000));
    }
}
