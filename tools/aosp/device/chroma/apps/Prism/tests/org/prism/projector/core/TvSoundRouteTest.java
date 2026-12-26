package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TvSoundRouteTest {
    private final TvSoundRoute r = new TvSoundRoute();

    @Test
    public void startsOnlyWithHeadphonesAndTheTvOnScreen() {
        assertEquals(TvSoundRoute.NOTHING, r.step(false, false, 0));
        assertEquals(TvSoundRoute.NOTHING, r.step(true, false, 0));
        assertEquals(TvSoundRoute.NOTHING, r.step(false, true, 0));
        assertEquals(TvSoundRoute.START, r.step(true, true, 0));
        r.started(true, 0);
        assertEquals(TvSoundRoute.NOTHING, r.step(true, true, 1000));
    }

    @Test
    public void stopsWhenEitherLeaves() {
        r.started(true, 0);
        assertEquals(TvSoundRoute.STOP, r.step(false, true, 1000));
        assertEquals(TvSoundRoute.STOP, r.step(true, false, 1000));
        r.stopped();
        assertEquals(TvSoundRoute.NOTHING, r.step(false, true, 2000));
        assertEquals(TvSoundRoute.START, r.step(true, true, 2000));
    }

    @Test
    public void aFailedStartIsTriedAgainLater() {
        r.started(false, 0);
        assertEquals(TvSoundRoute.NOTHING, r.step(true, true, TvSoundRoute.RETRY_MS - 1));
        assertEquals(TvSoundRoute.START, r.step(true, true, TvSoundRoute.RETRY_MS));
    }

    @Test
    public void startsAgainAfterTheSoundSystemRestarted() {
        r.started(true, 0);
        r.stopped();
        assertEquals(TvSoundRoute.START, r.step(true, true, 1));
    }

    @Test
    public void leavingIsToldOnceAndWatchedUntilThen() {
        assertFalse(r.left(false));
        assertFalse(r.busy());
        assertTrue(r.arrived(true));
        assertFalse(r.left(true));
        assertFalse(r.arrived(true));
        assertTrue(r.busy());
        assertTrue(r.left(false));
        assertFalse(r.left(false));
        assertFalse(r.busy());
    }

    @Test
    public void speakerLevel() {
        assertEquals(14, TvSoundRoute.level(14, 100, false));
        assertEquals(47, TvSoundRoute.level(7, 15, false));
        assertEquals(0, TvSoundRoute.level(14, 100, true));
        assertEquals(0, TvSoundRoute.level(14, 0, false));
        assertEquals(100, TvSoundRoute.level(120, 100, false));
    }
}
