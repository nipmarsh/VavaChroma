package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class SetupGateTest {
    private static final String G = GeneralStore.GLOBAL;

    @Test public void freshStartShows() {
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(new GeneralFakeStore(), false, 5));
    }

    @Test public void doneOpensHomeWithoutCounting() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_done", "1");
        assertEquals(SetupGate.Action.OPEN_HOME, SetupGate.decide(s, false, 5));
        assertNull(s.value(G, "prism_setup_starts"));
    }

    @Test public void threeStartsWithoutDrawFinish() {
        GeneralFakeStore s = new GeneralFakeStore();
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, false, 5));
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, false, 5));
        assertEquals(SetupGate.Action.FINISH_AND_HOME, SetupGate.decide(s, false, 5));
    }

    @Test public void dryRunIgnoresDoneAndFailing() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_done", "1");
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, true, 5));
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, true, 5));
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, true, 5));
        assertEquals("1", s.value(G, "prism_setup_done"));
    }

    @Test public void localeRecreateIsNotCounted() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupGate.decide(s, false, 5);
        SetupGate.decide(s, false, 5);
        new SetupStartGuard(s).localeChanging();
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, false, 5));
    }

    @Test public void dryFinishWritesNothing() {
        java.util.List<String> log = new java.util.ArrayList<>();
        assertTrue(SetupFinish.run(SetupFinish.dry(log::add), "Europe/Paris").isEmpty());
        assertEquals(7, log.size());
        assertTrue(log.get(2).contains("device_provisioned"));
        assertTrue(log.get(6).startsWith("setup dry "));
    }
}
