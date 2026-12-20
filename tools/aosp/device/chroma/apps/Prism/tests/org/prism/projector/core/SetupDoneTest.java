package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupDoneTest {
    private static final String G = GeneralStore.GLOBAL;

    @Test public void doneWhenMarkerIsOne() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertFalse(SetupDone.isDone(s));
        SetupDone.markDone(s);
        assertTrue(SetupDone.isDone(s));
        assertEquals("1", s.value(G, "prism_setup_done"));
    }

    @Test public void existingOwnerIsDone() {
        assertTrue(SetupDone.existingOwner(new GeneralFakeStore().with(G, "general_language", "fr-FR")));
    }

    @Test public void setupInProgressIsNotExistingOwner() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_step", "remote").with(G, "general_language", "fr-FR");
        assertFalse(SetupDone.existingOwner(s));
    }

    @Test public void freshDeviceIsNotExistingOwner() {
        assertFalse(SetupDone.existingOwner(new GeneralFakeStore()));
    }
}
