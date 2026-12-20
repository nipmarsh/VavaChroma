package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupStartGuardTest {
    @Test public void threeUndrawnStartsFail() {
        SetupStartGuard g = new SetupStartGuard(new GeneralFakeStore());
        g.started(5);
        assertFalse(g.failing(5));
        g.started(5);
        assertFalse("one undrawn start followed by another is not a crash loop", g.failing(5));
        g.started(5);
        assertTrue(g.failing(5));
    }

    @Test public void aDrawnStartInTheMiddleRestartsTheCount() {
        SetupStartGuard g = new SetupStartGuard(new GeneralFakeStore());
        g.started(5);
        g.started(5);
        g.drawn();
        g.started(5);
        g.started(5);
        assertFalse(g.failing(5));
    }

    @Test public void drawnClearsTheCount() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupStartGuard g = new SetupStartGuard(s);
        g.started(5);
        g.drawn();
        g.started(5);
        assertFalse(g.failing(5));
        g.drawn();
        assertEquals("0", s.value(GeneralStore.GLOBAL, "prism_setup_starts"));
    }

    @Test public void newVersionResets() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupStartGuard g = new SetupStartGuard(s);
        g.started(5);
        g.started(5);
        g.started(5);
        assertTrue(g.failing(5));
        assertFalse(g.failing(6));
        g.started(6);
        assertEquals("1", s.value(GeneralStore.GLOBAL, "prism_setup_starts"));
        assertEquals("6", s.value(GeneralStore.GLOBAL, "prism_setup_version"));
    }

    @Test public void localeRecreateIsNotAFailure() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupStartGuard g = new SetupStartGuard(s);
        g.started(5);
        g.localeChanging();
        assertEquals("1", s.value(GeneralStore.GLOBAL, "prism_setup_locale"));
        g.started(5);
        assertFalse(g.failing(5));
        assertNotEquals("1", s.value(GeneralStore.GLOBAL, "prism_setup_locale"));
        g.started(5);
        assertFalse(g.failing(5));
        g.started(5);
        assertTrue(g.failing(5));
    }
}
