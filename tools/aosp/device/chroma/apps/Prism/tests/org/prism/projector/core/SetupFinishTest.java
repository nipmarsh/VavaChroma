package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupFinishTest {
    private static final class Rec implements SetupFinish.Writes {
        final List<String> calls = new ArrayList<>();
        String failing;
        String zoneSeen;

        private boolean hit(String n) {
            calls.add(n);
            if (n.equals(failing)) throw new RuntimeException(n);
            return true;
        }
        public boolean zone(String z) { zoneSeen = z; return hit("zone"); }
        public boolean mtk() { return hit("mtk"); }
        public boolean provisioned() { return hit("provisioned"); }
        public boolean setup() { return hit("setup"); }
        public boolean tvSetup() { return hit("tvSetup"); }
        public boolean lastChannel() { return hit("lastChannel"); }
        public boolean done() { return hit("done"); }
    }

    private static final List<String> ORDER = Arrays.asList("zone", "mtk", "provisioned", "setup", "tvSetup",
            "lastChannel", "done");

    @Test public void runsAllInOrder() {
        Rec r = new Rec();
        assertTrue(SetupFinish.run(r, "Europe/Paris").isEmpty());
        assertEquals(ORDER, r.calls);
        assertEquals("Europe/Paris", r.zoneSeen);
    }

    @Test public void failedWriteDoesNotStopTheRest() {
        Rec r = new Rec();
        r.failing = "mtk";
        assertEquals(Arrays.asList("mtk"), SetupFinish.run(r, "UTC"));
        assertEquals(ORDER, r.calls);
    }
}
