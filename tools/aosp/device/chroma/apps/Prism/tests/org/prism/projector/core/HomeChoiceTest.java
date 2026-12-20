package org.prism.projector.core;

import static org.junit.Assert.*;
import static org.prism.projector.core.HomeChoice.Target.*;

import org.junit.Test;

public class HomeChoiceTest {
    @Test public void unsetIsPrism() {
        assertEquals(PRISM, HomeChoice.target(null, true, false));
    }

    @Test public void prismIsPrism() {
        assertEquals(PRISM, HomeChoice.target("prism", true, false));
    }

    @Test public void projectivyWhenInstalled() {
        assertEquals(PROJECTIVY, HomeChoice.target("projectivy", true, false));
    }

    @Test public void projectivyMissingFallsBackToPrism() {
        assertEquals(PRISM, HomeChoice.target("projectivy", false, false));
    }

    @Test public void storedVavaBehavesAsPrism() {
        assertEquals(PRISM, HomeChoice.target("vava", false, false));
        assertEquals(PRISM, HomeChoice.target("vava", true, false));
    }

    @Test public void failingPrismUsesProjectivy() {
        assertEquals(PROJECTIVY, HomeChoice.target("prism", true, true));
    }

    @Test public void failingFallsBackToFallback() {
        assertEquals(FALLBACK, HomeChoice.target("prism", false, true));
        assertEquals(FALLBACK, HomeChoice.target(null, false, true));
        assertEquals(FALLBACK, HomeChoice.target("vava", false, true));
    }

    @Test public void prismHomeUnstartableFallsBackToFallback() {
        assertEquals(FALLBACK, HomeChoice.whenPrismHomeUnstartable(false));
        assertEquals(PROJECTIVY, HomeChoice.whenPrismHomeUnstartable(true));
    }

    @Test public void unknownValueIsPrism() {
        assertEquals(PRISM, HomeChoice.target("banana", true, false));
    }

    @Test public void choicesAreExactlyPrismAndProjectivy() {
        assertArrayEquals(new String[] {"prism", "projectivy"}, HomeChoice.CHOICES);
        assertTrue(HomeChoice.storable("prism"));
        assertTrue(HomeChoice.storable("projectivy"));
        assertFalse(HomeChoice.storable("vava"));
        assertFalse(HomeChoice.storable("aptoide"));
        assertFalse(HomeChoice.storable(null));
    }

    @Test public void storedVavaIsMigratedToPrism() {
        assertEquals("prism", HomeChoice.migrate("vava"));
        assertNull(HomeChoice.migrate("prism"));
        assertNull(HomeChoice.migrate("projectivy"));
        assertNull(HomeChoice.migrate(null));
        assertNull(HomeChoice.migrate("banana"));
    }
}
