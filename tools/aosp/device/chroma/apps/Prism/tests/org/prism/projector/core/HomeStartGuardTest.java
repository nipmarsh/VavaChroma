package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class HomeStartGuardTest {
    @Test public void twoStartsWithoutDrawFail() {
        GeneralFakeStore store = new GeneralFakeStore();
        HomeStartGuard g = new HomeStartGuard(store);
        assertFalse(g.failing(5));
        g.started(5);
        assertFalse(g.failing(5));
        g.started(5);
        assertTrue(g.failing(5));
    }

    @Test public void drawnClearsTheCount() {
        GeneralFakeStore store = new GeneralFakeStore();
        HomeStartGuard g = new HomeStartGuard(store);
        g.started(5);
        g.drawn();
        g.started(5);
        assertFalse(g.failing(5));
        g.drawn();
        assertEquals("0", store.value(GeneralStore.GLOBAL, "prism_home_starts"));
    }

    @Test public void newVersionResetsTheCount() {
        GeneralFakeStore store = new GeneralFakeStore();
        HomeStartGuard g = new HomeStartGuard(store);
        g.started(5);
        g.started(5);
        assertTrue(g.failing(5));
        assertFalse(g.failing(6));
        g.started(6);
        assertEquals("1", store.value(GeneralStore.GLOBAL, "prism_home_starts"));
        assertEquals("6", store.value(GeneralStore.GLOBAL, "prism_home_version"));
        assertFalse(g.failing(6));
    }

    @Test public void coveredBeforeFirstFrameIsNotAFailure() {
        GeneralFakeStore store = new GeneralFakeStore();
        HomeStartGuard g = new HomeStartGuard(store);
        g.started(5);
        g.stopped();                 // covered (or left) before its first drawn frame: not a crash
        g.started(5);
        assertFalse(g.failing(5));
        assertEquals("1", store.value(GeneralStore.GLOBAL, "prism_home_starts"));
    }

    @Test public void crashesStillCountWithoutStop() {
        GeneralFakeStore store = new GeneralFakeStore();
        HomeStartGuard g = new HomeStartGuard(store);
        g.started(5);
        g.started(5);                // no onStop in between: it died
        assertTrue(g.failing(5));
    }
}
