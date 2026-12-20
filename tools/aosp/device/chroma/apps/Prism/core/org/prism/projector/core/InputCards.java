package org.prism.projector.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The input cards other home screens (Projectivy) list from Prism (plain Java), ported from VavaMenu's MenuApp: each
 * bar input (HDMI1, HDMI2, HDMI3, AV) has two launcher aliases, a plain card and a "connected" card (green mark),
 * and exactly one of the two is enabled. The connected card is enabled when the input's TIF state is
 * INPUT_STATE_CONNECTED (0), the plain card for any other state (1 connected-standby, 2 disconnected) and for an
 * input TIF does not know yet. VavaMenu used the same rule (state == INPUT_STATE_CONNECTED).
 *
 * <p>Trigger: VAVA's SmcService MonitorService broadcasts {@code android.smc.action.HDMI_PLUGGED} on each plug edge.
 * Any app can send that action, so its extras are never used: it only starts a full sync from TIF.
 */
public final class InputCards {
    public static final String ACTION_PLUGGED = "android.smc.action.HDMI_PLUGGED";
    /** TvInputManager.INPUT_STATE_CONNECTED. */
    public static final int CONNECTED = 0;

    /** One alias, whether it should be enabled, and its manifest default (plain cards on, connected cards off). */
    public static final class Card {
        public final String alias;
        public final boolean enabled;
        public final boolean manifestEnabled;

        Card(String alias, boolean enabled) {
            this.alias = alias;
            this.enabled = enabled;
            this.manifestEnabled = !alias.endsWith("On");
        }

        @Override public boolean equals(Object o) {
            return o instanceof Card && ((Card) o).alias.equals(alias) && ((Card) o).enabled == enabled;
        }

        @Override public int hashCode() {
            return alias.hashCode() * 31 + (enabled ? 1 : 0);
        }

        @Override public String toString() {
            return alias + (enabled ? "=on" : "=off");
        }
    }

    private InputCards() {}

    /** The plain card's alias (relative to the package, as in the manifest), or null for anything not on the bar. */
    public static String alias(int number) {
        switch (number) {
            case InputIds.HDMI1: return ".TileHdmi1";
            case InputIds.HDMI2: return ".TileHdmi2";
            case InputIds.HDMI3: return ".TileHdmi3";
            case InputIds.AV: return ".TileAv";
            default: return null;
        }
    }

    /** The connected card's alias, or null. */
    public static String connectedAlias(int number) {
        String a = alias(number);
        return a == null ? null : a + "On";
    }

    public static boolean connected(Integer state) {
        return state != null && state.intValue() == CONNECTED;
    }

    /**
     * Every card in bar order (HDMI1, HDMI2, HDMI3, AV) with the wanted enabled state: exactly one of each pair is
     * enabled, and that one comes first, so applying the list in order never leaves an input without a card (VavaMenu
     * disabled first, which could drop the tile for a moment).
     */
    public static List<Card> cards(Map<Integer, Integer> states) {
        List<Card> r = new ArrayList<Card>();
        for (int n : InputIds.BAR) {
            boolean on = connected(states.get(n));
            Card plain = new Card(alias(n), !on);
            Card lit = new Card(connectedAlias(n), on);
            r.add(on ? lit : plain);
            r.add(on ? plain : lit);
        }
        return Collections.unmodifiableList(r);
    }
}
