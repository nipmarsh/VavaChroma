package org.prism.projector.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class SetupNetworkRulesTest {
    @Test public void connectionMadeWhileOpenAdvancesOnce() {
        SetupNetworkRules.Watch w = new SetupNetworkRules.Watch(false);
        assertFalse(w.update(false));
        assertTrue(w.update(true));
        assertFalse(w.update(true));
    }

    @Test public void alreadyConnectedAtOpenDoesNotAdvance() {
        SetupNetworkRules.Watch w = new SetupNetworkRules.Watch(true);
        assertFalse(w.update(true));
        assertFalse(w.update(true));
    }

    @Test public void lostThenMadeAgainCountsAgainOnlyAfterLost() {
        SetupNetworkRules.Watch w = new SetupNetworkRules.Watch(true);
        assertFalse(w.update(false));
        assertTrue(w.update(true));
        w.update(false);
        assertFalse(w.update(true));      // fired already
        w.lost();
        w.update(false);
        assertTrue(w.update(true));
    }

    @Test public void aDryRunNeverWritesTheNetwork() {
        assertEquals(SetupNetworkRules.Guard.WRITE, SetupNetworkRules.guard(false, false));
        assertEquals(SetupNetworkRules.Guard.DRY, SetupNetworkRules.guard(false, true));
        assertEquals(SetupNetworkRules.Guard.SAMPLE, SetupNetworkRules.guard(true, false));
        assertEquals(SetupNetworkRules.Guard.SAMPLE, SetupNetworkRules.guard(true, true));
    }

    @Test public void connectingEndsWhenConnectedOrDisabled() {
        NetworkWifiSession.ApState[] on = {NetworkWifiSession.ApState.NONE, NetworkWifiSession.ApState.SAVED,
                NetworkWifiSession.ApState.CONNECTING};
        for (NetworkWifiSession.ApState s : on) assertTrue(SetupNetworkRules.stillConnecting(true, s));
        assertFalse(SetupNetworkRules.stillConnecting(true, NetworkWifiSession.ApState.CONNECTED));
        assertFalse(SetupNetworkRules.stillConnecting(true, NetworkWifiSession.ApState.CONNECT_FAILED));
        assertFalse(SetupNetworkRules.stillConnecting(true, NetworkWifiSession.ApState.CONNECTION_EXCEPTION));
        assertFalse(SetupNetworkRules.stillConnecting(false, NetworkWifiSession.ApState.SAVED));
    }

    @Test public void buttonReadsNextWhileConnected() {
        assertTrue(SetupNetworkRules.nextLabel(true));
        assertFalse(SetupNetworkRules.nextLabel(false));
    }

    @Test public void typingAnOctet() {
        assertEquals("1", SetupNetworkRules.type("192", true, 1));
        assertEquals("19", SetupNetworkRules.type("1", false, 9));
        assertEquals("192", SetupNetworkRules.type("19", false, 2));
        assertEquals("2", SetupNetworkRules.type("192", false, 2));        // full: starts over
        assertEquals("3", SetupNetworkRules.type("26", false, 3));          // 263 > 255: starts over
        assertEquals("5", SetupNetworkRules.type("0", false, 5));
        assertEquals("0", SetupNetworkRules.type("", false, 0));
    }

    @Test public void stepWraps() {
        assertEquals(0, SetupNetworkRules.step(255, 1));
        assertEquals(255, SetupNetworkRules.step(0, -1));
        assertEquals(43, SetupNetworkRules.step(42, 1));
    }

    @Test public void octetsOfAnAddress() {
        assertArrayEquals(new int[] {192, 168, 1, 42}, SetupNetworkRules.octets("192.168.1.42"));
        assertArrayEquals(new int[4], SetupNetworkRules.octets("300.1.1.1"));
        assertArrayEquals(new int[4], SetupNetworkRules.octets(null));
        assertArrayEquals(new int[4], SetupNetworkRules.octets("a.b.c.d"));
        assertEquals("10.0.0.5", SetupNetworkRules.join(new int[] {10, 0, 0, 5}));
    }
}
