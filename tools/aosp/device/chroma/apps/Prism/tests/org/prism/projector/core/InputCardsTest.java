package org.prism.projector.core;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class InputCardsTest {
    private static Map<Integer, Integer> states(int... pairs) {
        Map<Integer, Integer> m = new HashMap<Integer, Integer>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    private static List<String> enabled(List<InputCards.Card> cards) {
        List<String> r = new ArrayList<String>();
        for (InputCards.Card c : cards) if (c.enabled) r.add(c.alias);
        return r;
    }

    @Test public void aliasesPerInput() {
        assertEquals(".TileHdmi1", InputCards.alias(InputIds.HDMI1));
        assertEquals(".TileHdmi2", InputCards.alias(InputIds.HDMI2));
        assertEquals(".TileHdmi3", InputCards.alias(InputIds.HDMI3));
        assertEquals(".TileAv", InputCards.alias(InputIds.AV));
        assertEquals(".TileHdmi1On", InputCards.connectedAlias(7));
        assertEquals(".TileAvOn", InputCards.connectedAlias(2));
        assertNull(InputCards.alias(8));
        assertNull(InputCards.alias(InputIds.USB));
        assertNull(InputCards.connectedAlias(InputIds.NONE));
    }

    @Test public void nothingKnownShowsPlainCards() {
        assertEquals(Arrays.asList(".TileHdmi1", ".TileHdmi2", ".TileHdmi3", ".TileAv"),
                enabled(InputCards.cards(new HashMap<Integer, Integer>())));
        assertEquals(8, InputCards.cards(new HashMap<Integer, Integer>()).size());
    }

    @Test public void onlyStateZeroIsConnected() {
        // 0 connected, 1 connected-standby, 2 disconnected (TvInputManager)
        List<String> on = enabled(InputCards.cards(states(7, 0, 6, 1, 5, 2, 2, 0)));
        assertEquals(Arrays.asList(".TileHdmi1On", ".TileHdmi2", ".TileHdmi3", ".TileAvOn"), on);
    }

    @Test public void exactlyOneOfEachPairEnabledFirst() {
        List<InputCards.Card> cards = InputCards.cards(states(7, 0, 6, 2));
        for (int i = 0; i < cards.size(); i += 2) {
            assertTrue(cards.get(i).enabled);
            assertFalse(cards.get(i + 1).enabled);
            String a = cards.get(i).alias, b = cards.get(i + 1).alias;
            assertTrue(a + "/" + b, a.equals(b + "On") || b.equals(a + "On"));
        }
    }

    @Test public void manifestDefaults() {
        for (InputCards.Card c : InputCards.cards(states(7, 0, 6, 0, 5, 0, 2, 0))) {
            assertEquals(c.alias, !c.alias.endsWith("On"), c.manifestEnabled);
        }
        for (InputCards.Card c : InputCards.cards(new HashMap<Integer, Integer>())) {
            assertEquals(c.alias, c.manifestEnabled, c.enabled);       // nothing connected: manifest state exactly
        }
    }

    @Test public void unknownInputNumbersIgnored() {
        // HW8 and junk numbers in the map change nothing
        assertEquals(InputCards.cards(new HashMap<Integer, Integer>()), InputCards.cards(states(8, 0, -1, 0, 3, 0)));
    }

    @Test public void prismTilesNeverInPrismHome() {
        // the alias tiles are Prism's own package: Prism Home's app list leaves them out
        List<HomeApps.Entry> all = Arrays.asList(
                new HomeApps.Entry("org.prism.projector", "org.prism.projector.TileHelpActivity", "Help", true),
                new HomeApps.Entry("org.prism.projector", "org.prism.projector.TileAppsActivity", "All apps", true),
                new HomeApps.Entry("org.prism.projector", "org.prism.projector.TileHdmi1On", "HDMI1", true));
        assertTrue(HomeApps.grid(all).isEmpty());
        assertTrue(HomeApps.row(all, new HashMap<String, Long>(), 10).isEmpty());
    }

    @Test public void action() {
        assertEquals("android.smc.action.HDMI_PLUGGED", InputCards.ACTION_PLUGGED);
    }
}
