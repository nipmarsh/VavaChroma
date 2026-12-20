package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class SetupDryStoreTest {
    private static final String G = GeneralStore.GLOBAL;

    private static final class Mem implements SetupDryStore.Keep {
        final Map<String, String> m = new HashMap<>();
        public String get(String k) { return m.get(k); }
        public void put(String k, String v) { m.put(k, v); }
        public void clear() { m.clear(); }
    }

    private static boolean touchedSetupKeys(GeneralFakeStore real) {
        for (String w : real.writes) if (w.contains("prism_setup_")) return true;
        for (String k : real.values.keySet()) if (k.contains("prism_setup_")) return true;
        return false;
    }

    @Test public void dryRunNeverReachesTheGlobalStore() {
        GeneralFakeStore real = new GeneralFakeStore();
        Mem mem = new Mem();
        SetupDryStore s = new SetupDryStore(real, mem);
        assertEquals(SetupGate.Action.SHOW, SetupGate.decide(s, true, 7));
        SetupFlow f = new SetupFlow(s, true);
        f.next(SetupFlow.Step.LANGUAGE);
        new SetupStartGuard(s).localeChanging();
        SetupGate.decide(s, true, 7);
        new SetupStartGuard(s).drawn();
        SetupDone.markDone(s);
        assertFalse(touchedSetupKeys(real));
        assertEquals("remote", mem.m.get("prism_setup_step"));
    }

    @Test public void dryRunStillResumesAfterAKill() {
        GeneralFakeStore real = new GeneralFakeStore();
        Mem mem = new Mem();
        new SetupFlow(new SetupDryStore(real, mem), true).next(SetupFlow.Step.LANGUAGE);
        // new process, same prefs
        assertEquals(SetupFlow.Step.REMOTE, new SetupFlow(new SetupDryStore(real, mem), true).start());
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(real, true).start());
    }

    @Test public void otherKeysGoThrough() {
        GeneralFakeStore real = new GeneralFakeStore();
        SetupDryStore s = new SetupDryStore(real, new Mem());
        assertTrue(s.put(G, "general_language", "fr-FR"));
        assertEquals("fr-FR", real.value(G, "general_language"));
        assertEquals("fr-FR", s.get(G, "general_language"));
    }

    @Test public void resetForgetsTheCopy() {
        GeneralFakeStore real = new GeneralFakeStore();
        Mem mem = new Mem();
        SetupDryStore s = new SetupDryStore(real, mem);
        new SetupFlow(s, true).next(SetupFlow.Step.LANGUAGE);
        s.reset();
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(s, true).start());
        assertFalse(touchedSetupKeys(real));
    }

    @Test public void seedStepStartsTheDryRunThereAndNeverTouchesGlobal() {
        GeneralFakeStore real = new GeneralFakeStore();
        Mem mem = new Mem();
        SetupDryStore s = new SetupDryStore(real, mem);
        assertTrue(s.seedStep("network"));
        assertEquals(SetupFlow.Step.NETWORK, new SetupFlow(s, true).start());
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(real, true).start());
        assertFalse(touchedSetupKeys(real));
        assertTrue(real.writes.isEmpty());
    }

    @Test public void seedStepRefusesAnUnknownName() {
        GeneralFakeStore real = new GeneralFakeStore();
        SetupDryStore s = new SetupDryStore(real, new Mem());
        assertFalse(s.seedStep("bogus"));
        assertFalse(s.seedStep(null));
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(s, true).start());
    }
}
