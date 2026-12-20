package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class SetupBootDecisionTest {
    private static final String G = GeneralStore.GLOBAL;

    @Test public void freshDeviceStartsSetup() {
        assertEquals(SetupBootDecision.Action.START_SETUP, SetupBootDecision.decide(new GeneralFakeStore()));
    }

    @Test public void doneDoesNothing() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_done", "1").with(G, "general_language", "en-US");
        assertEquals(SetupBootDecision.Action.NONE, SetupBootDecision.decide(s));
    }

    @Test public void existingOwnerIsMarkedDone() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "general_language", "en-US");
        assertEquals(SetupBootDecision.Action.MARK_DONE, SetupBootDecision.decide(s));
    }

    @Test public void interruptedSetupResumes() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_step", "network").with(G, "general_language", "de-DE");
        assertEquals(SetupBootDecision.Action.START_SETUP, SetupBootDecision.decide(s));
    }

    @Test public void notDoneZeroStartsSetup() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_done", "0");
        assertEquals(SetupBootDecision.Action.START_SETUP, SetupBootDecision.decide(s));
    }

    @Test public void deciding_writes_nothing() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "general_language", "en-US");
        SetupBootDecision.decide(s);
        assertNull(s.value(G, "prism_setup_done"));
    }
}
