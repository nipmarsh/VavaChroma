package org.prism.projector.core;

import static org.junit.Assert.*;
import static org.prism.projector.core.HomeForward.Action.*;

import org.junit.Test;

/** The Home forwarding decision moved from VavaMenu's HomeForwarder into Prism. */
public class HomeForwardTest {
    // decide(chosen, setupComplete, alexaOnTop, alexaDeferred, projectivyInstalled, prismFailing)

    @Test public void unsetDuringSetupGoesToPrism() {
        assertEquals(PRISM, HomeForward.decide(null, false, false, false, false, false));
        assertEquals(PRISM, HomeForward.decide(null, false, false, false, true, false));
    }

    @Test public void unsetAfterSetupAsks() {
        assertEquals(ASK, HomeForward.decide(null, true, false, false, false, false));
        assertEquals(ASK, HomeForward.decide(null, true, false, false, true, true));
        assertEquals(ASK, HomeForward.decide(null, true, true, true, false, false));   // Alexa already deferred once
    }

    @Test public void alexaSignInOnTopIsKeptOnce() {
        assertEquals(BACK_TO_ALEXA, HomeForward.decide(null, true, true, false, false, false));
        assertEquals(BACK_TO_ALEXA, HomeForward.decide(null, false, true, false, true, false));
    }

    @Test public void alexaIgnoredOnceAChoiceExists() {
        assertEquals(PRISM, HomeForward.decide("prism", true, true, false, false, false));
        assertEquals(PROJECTIVY, HomeForward.decide("projectivy", true, true, false, true, false));
    }

    @Test public void storedChoices() {
        assertEquals(PRISM, HomeForward.decide("prism", true, false, false, true, false));
        assertEquals(PROJECTIVY, HomeForward.decide("projectivy", true, false, false, true, false));
        assertEquals(PRISM, HomeForward.decide("projectivy", true, false, false, false, false));   // gone: Prism
        assertEquals(PRISM, HomeForward.decide("banana", true, false, false, true, false));
    }

    @Test public void vavaHomeFallsBackToPrism() {
        String migrated = HomeChoice.migrate("vava");
        assertEquals(PRISM, HomeForward.decide(migrated, true, false, false, true, false));
        assertEquals(PRISM, HomeForward.decide("vava", true, false, false, true, false));     // even unmigrated
    }

    @Test public void failingPrism() {
        assertEquals(PROJECTIVY, HomeForward.decide("prism", true, false, false, true, true));
        assertEquals(FALLBACK, HomeForward.decide("prism", true, false, false, false, true));
        assertEquals(FALLBACK, HomeForward.decide(null, false, false, false, false, true));
        assertEquals(PROJECTIVY, HomeForward.decide("projectivy", true, false, false, true, true));
    }

    @Test public void prismUnstartable() {
        assertEquals(PROJECTIVY, HomeForward.whenPrismHomeUnstartable(true));
        assertEquals(FALLBACK, HomeForward.whenPrismHomeUnstartable(false));
    }

    @Test public void neverTheOldMenu() {
        for (HomeForward.Action a : HomeForward.Action.values()) assertNotEquals("MENU", a.name());
    }

    @Test public void askCrashGuard() {
        assertEquals(ASK, HomeForward.decide(null, true, false, false, false, false, 0));
        assertEquals(ASK, HomeForward.decide(null, true, false, false, false, false, 1));
        assertEquals(PRISM, HomeForward.decide(null, true, false, false, false, false, 2));
        assertEquals(PRISM, HomeForward.decide(null, true, false, false, true, false, 5));
        assertEquals(FALLBACK, HomeForward.decide(null, true, false, false, false, true, 2));
        assertEquals(PROJECTIVY, HomeForward.decide(null, true, false, false, true, true, 2));
        assertEquals(2, HomeForward.ASK_LIMIT);
        assertEquals("prism_home_ask_starts", HomeForward.ASK_STARTS);
    }

    @Test public void askGuardIgnoredOnceChosen() {
        assertEquals(PROJECTIVY, HomeForward.decide("projectivy", true, false, false, true, false, 0));
        assertEquals(PRISM, HomeForward.decide("prism", true, false, false, true, false, 9));
    }

    @Test public void failedStartNeverPrismWhenFailing() {
        assertEquals(PRISM, HomeForward.whenStartFailed(false));
        assertEquals(FALLBACK, HomeForward.whenStartFailed(true));
    }

    // askAfterSetup(chosen, dry): Done > Continue in the first setup (the user's 2026-12-14 design)

    @Test public void setupAlwaysAsksWhenNothingChosen() {
        // whether Projectivy is installed or not: the choice screen offers its download
        assertTrue(HomeForward.askAfterSetup(null, false));
    }

    @Test public void setupDoesNotAskTwice() {
        assertFalse(HomeForward.askAfterSetup("prism", false));
        assertFalse(HomeForward.askAfterSetup("projectivy", false));
        assertFalse(HomeForward.askAfterSetup(HomeChoice.migrate("vava"), false));
    }

    @Test public void setupDryRunNeverAsks() {
        assertFalse(HomeForward.askAfterSetup(null, true));     // the screen would write chroma_home
        assertFalse(HomeForward.askAfterSetup("prism", true));
    }
}
