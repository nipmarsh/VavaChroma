package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class SetupFlowTest {
    private static final String G = GeneralStore.GLOBAL;

    @Test public void startsAtLanguageWhenNothingSaved() {
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(new GeneralFakeStore(), true).start());
    }

    @Test public void resumesAtSavedStep() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_step", "network");
        assertEquals(SetupFlow.Step.NETWORK, new SetupFlow(s, true).start());
    }

    @Test public void nextSavesTheStep() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupFlow f = new SetupFlow(s, true);
        assertEquals(SetupFlow.Step.REMOTE, f.next(SetupFlow.Step.LANGUAGE));
        assertEquals("remote", s.value(G, "prism_setup_step"));
        assertEquals(SetupFlow.Step.ALEXA, f.next(SetupFlow.Step.TIME));
        assertEquals("alexa", s.value(G, "prism_setup_step"));
    }

    @Test public void alexaSkippedWhenUnavailable() {
        SetupFlow f = new SetupFlow(new GeneralFakeStore(), false);
        assertEquals(SetupFlow.Step.DONE, f.next(SetupFlow.Step.TIME));
        assertEquals(SetupFlow.Step.TIME, f.previous(SetupFlow.Step.DONE));
    }

    @Test public void appsComesAfterNetworkAndBeforePicture() {
        GeneralFakeStore s = new GeneralFakeStore();
        SetupFlow f = new SetupFlow(s, true);
        assertEquals(SetupFlow.Step.APPS, f.next(SetupFlow.Step.NETWORK));
        assertEquals("apps", s.value(G, "prism_setup_step"));
        assertEquals(SetupFlow.Step.PICTURE, f.next(SetupFlow.Step.APPS));
        assertEquals(SetupFlow.Step.APPS, f.previous(SetupFlow.Step.PICTURE));
        assertEquals(SetupFlow.Step.NETWORK, f.previous(SetupFlow.Step.APPS));
    }

    @Test public void previousOfLanguageIsNull() {
        assertNull(new SetupFlow(new GeneralFakeStore(), true).previous(SetupFlow.Step.LANGUAGE));
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(new GeneralFakeStore(), true).previous(SetupFlow.Step.REMOTE));
    }

    @Test public void unknownSavedNameStartsAtLanguage() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_step", "bogus");
        assertEquals(SetupFlow.Step.LANGUAGE, new SetupFlow(s, true).start());
    }

    @Test public void names() {
        assertEquals("picture", SetupFlow.name(SetupFlow.Step.PICTURE));
    }

    @Test public void savedAlexaSkipsForwardWhenUnavailable() {
        GeneralFakeStore s = new GeneralFakeStore().with(G, "prism_setup_step", "alexa");
        assertEquals(SetupFlow.Step.DONE, new SetupFlow(s, false).startAvailable());
        assertEquals(SetupFlow.Step.ALEXA, new SetupFlow(s, true).startAvailable());
        assertEquals(SetupFlow.Step.NETWORK, new SetupFlow(new GeneralFakeStore().with(G, "prism_setup_step", "network"), false).startAvailable());
    }
}
