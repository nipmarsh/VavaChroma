package org.prism.projector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BluetoothRetryTest {
    private static final String A = "AA:BB:CC:DD:EE:01", B = "AA:BB:CC:DD:EE:02";
    private final BluetoothRetry r = new BluetoothRetry();

    private boolean lost(String a, long now) {
        return r.onState(a, BluetoothRetry.CONNECTING, BluetoothRetry.DISCONNECTED, now);
    }

    @Test
    public void aConnectionLostWhileConnectingIsTriedAgainTwice() {
        assertTrue(lost(A, 0));
        assertTrue(lost(A, 10000));
        assertFalse(lost(A, 20000));
        assertFalse(lost(A, 59999));
        assertTrue(lost(A, 60000));
    }

    @Test
    public void switchingTheHeadphonesOffIsNotRetried() {
        assertFalse(r.onState(A, BluetoothRetry.CONNECTED, BluetoothRetry.DISCONNECTED, 0));
        assertFalse(r.onState(A, 3, BluetoothRetry.DISCONNECTED, 0));       // DISCONNECTING: the person's Disconnect
        assertFalse(r.onState(A, BluetoothRetry.DISCONNECTED, BluetoothRetry.CONNECTING, 0));
    }

    @Test
    public void aSuccessGivesTheTriesBack() {
        assertTrue(lost(A, 0));
        assertTrue(lost(A, 1));
        assertFalse(r.onState(A, BluetoothRetry.CONNECTING, BluetoothRetry.CONNECTED, 2));
        assertTrue(lost(A, 3));
    }

    @Test
    public void eachDeviceCountsAlone() {
        assertTrue(lost(A, 0));
        assertTrue(lost(A, 1));
        assertTrue(lost(B, 2));
        assertFalse(lost(null, 3));
    }

    @Test
    public void unpairedConnectedOrSwitchedOffMeanwhileIsLeftAlone() {
        assertTrue(BluetoothRetry.stillWanted(true, true, BluetoothRetry.DISCONNECTED));
        assertFalse(BluetoothRetry.stillWanted(false, true, BluetoothRetry.DISCONNECTED));
        assertFalse(BluetoothRetry.stillWanted(true, false, BluetoothRetry.DISCONNECTED));
        assertFalse(BluetoothRetry.stillWanted(true, true, BluetoothRetry.CONNECTING));
        assertFalse(BluetoothRetry.stillWanted(true, true, BluetoothRetry.CONNECTED));
    }
}
