package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ProjectionModeTest {
    @Test
    public void vavasFourValues() {
        for (int v = 0; v < 4; v++) assertTrue(ProjectionMode.isValid(v));
        assertFalse(ProjectionMode.isValid(-1));
        assertFalse(ProjectionMode.isValid(4));
    }

    @Test
    public void okWriteTakesTheStoredValue() {
        assertEquals(2, ProjectionMode.afterWrite(0, 2));
    }

    @Test
    public void aValidStoredValueIsTheModeInUseAlsoAfterAFailedWrite() {
        // read back differs from the mode asked for: Settings (VAVA's source of truth) is what is in use
        assertEquals(3, ProjectionMode.afterWrite(0, 3));
    }

    @Test
    public void noUsableStoredValueKeepsTheModeInUse() {
        assertEquals(1, ProjectionMode.afterWrite(1, -1));
        assertEquals(1, ProjectionMode.afterWrite(1, 7));
    }
}
