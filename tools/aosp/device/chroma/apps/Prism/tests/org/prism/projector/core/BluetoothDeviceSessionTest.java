package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class BluetoothDeviceSessionTest {
    private static final String A = "AA:BB:CC:DD:EE:01";
    private final List<String> calls = new ArrayList<>();
    private final List<Runnable> timers = new ArrayList<>();
    private final Map<String, Integer> bonds = new HashMap<>();
    private boolean bondOk = true;

    private final BluetoothDeviceSession.Out out = new BluetoothDeviceSession.Out() {
        @Override
        public boolean createBond(String a) {
            calls.add("createBond");
            if (bondOk) bonds.put(a, BluetoothDeviceSession.BOND_BONDING);
            return bondOk;
        }

        @Override
        public boolean cancelBond(String a) {
            calls.add("cancelBond");
            bonds.put(a, BluetoothDeviceSession.BOND_NONE);
            return true;
        }

        @Override
        public boolean removeBond(String a) {
            calls.add("removeBond");
            bonds.put(a, BluetoothDeviceSession.BOND_NONE);
            return true;
        }

        @Override
        public void connect(String a) {
            calls.add("connect");
        }

        @Override
        public void disconnect(String a) {
            calls.add("disconnect");
        }

        @Override
        public int bondState(String a) {
            Integer b = bonds.get(a);
            return b == null ? BluetoothDeviceSession.BOND_NONE : b;
        }

        @Override
        public void toast(int kind) {
            calls.add("toast" + kind);
        }

        @Override
        public void later(Runnable r, long ms) {
            timers.add(r);
        }

        @Override
        public void cancelTimers() {
            timers.clear();
        }

        @Override
        public void refresh() {
        }

        @Override
        public void log(String line) {
        }
    };

    @Test
    public void vavaCriteria() {
        assertTrue(BluetoothDeviceSession.isListed(0x500, 0x540));      // keyboard
        assertTrue(BluetoothDeviceSession.isListed(0x500, 0x50C));      // remote control
        assertTrue(BluetoothDeviceSession.isListed(0x400, 0x418));      // headphones
        assertTrue(BluetoothDeviceSession.isListed(0x400, 0x414));      // loudspeaker
        assertTrue(BluetoothDeviceSession.isListed(0x200, 0x20C));      // smartphone
        assertFalse(BluetoothDeviceSession.isListed(0x600, 0x680));     // imaging
        assertFalse(BluetoothDeviceSession.isListed(0x500, 0x500));     // peripheral, no minor
        assertFalse(BluetoothDeviceSession.isListed(0x400, 0x420));     // car audio: not in VAVA's list
    }

    @Test
    public void iconsFollowVavasOrder() {
        assertEquals(BluetoothDeviceSession.ICON_PHONE, BluetoothDeviceSession.rowIcon(0x200, 0x20C));
        assertEquals(BluetoothDeviceSession.ICON_REMOTE, BluetoothDeviceSession.rowIcon(0x500, 0x50C));
        assertEquals(BluetoothDeviceSession.ICON_HEADSET_MIC, BluetoothDeviceSession.rowIcon(0x400, 0x404));
        assertEquals(BluetoothDeviceSession.ICON_HEADSET, BluetoothDeviceSession.rowIcon(0x400, 0x418));
        assertEquals(BluetoothDeviceSession.ICON_HEADSET, BluetoothDeviceSession.rowIcon(0x400, 0x414));
        assertEquals(BluetoothDeviceSession.ICON_BLUETOOTH, BluetoothDeviceSession.rowIcon(0x400, 0x420));
        assertEquals(BluetoothDeviceSession.BIG_SPEAKER, BluetoothDeviceSession.dialogIcon(0x400, 0x414));
        assertEquals(BluetoothDeviceSession.BIG_HEADPHONE, BluetoothDeviceSession.dialogIcon(0x400, 0x404));
        assertEquals(BluetoothDeviceSession.BIG_HEADPHONE, BluetoothDeviceSession.dialogIcon(0x400, 0x418));
        assertEquals(BluetoothDeviceSession.BIG_REMOTE, BluetoothDeviceSession.dialogIcon(0x500, 0x50C));
        assertEquals(BluetoothDeviceSession.BIG_BLUETOOTH, BluetoothDeviceSession.dialogIcon(0x100, 0x10C));
    }

    @Test
    public void rowStatusAndDialogs() {
        assertEquals(BluetoothDeviceSession.ROW_CONNECTED, BluetoothDeviceSession.rowStatus(true, true, true));
        assertEquals(BluetoothDeviceSession.ROW_CONNECTING, BluetoothDeviceSession.rowStatus(false, true, false));
        assertEquals(BluetoothDeviceSession.ROW_CONNECTING, BluetoothDeviceSession.rowStatus(false, false, true));
        assertEquals(BluetoothDeviceSession.ROW_DISCONNECTED, BluetoothDeviceSession.rowStatus(false, false, false));
        assertEquals(BluetoothDeviceSession.ACT_DISCONNECT, BluetoothDeviceSession.dialogAction(1, 0));
        assertEquals(BluetoothDeviceSession.ACT_UNPAIR, BluetoothDeviceSession.dialogAction(1, 1));
        assertEquals(BluetoothDeviceSession.ACT_CONNECT, BluetoothDeviceSession.dialogAction(5, 0));
        assertEquals(BluetoothDeviceSession.ACT_UNPAIR, BluetoothDeviceSession.dialogAction(5, 1));
        assertEquals(BluetoothDeviceSession.ACT_NONE, BluetoothDeviceSession.dialogAction(0, 0));
    }

    @Test
    public void pairingRequestScreens() {
        assertEquals("012345", BluetoothDeviceSession.pairingCode(2, 12345, true));
        assertEquals("000042", BluetoothDeviceSession.pairingCode(4, 42, true));
        assertEquals("0042", BluetoothDeviceSession.pairingCode(5, 42, true));
        assertEquals("", BluetoothDeviceSession.pairingCode(2, 0, false));
        assertNull(BluetoothDeviceSession.pairingCode(3, 0, false));
        assertTrue(BluetoothDeviceSession.needsInput(0));
        assertTrue(BluetoothDeviceSession.needsInput(1));
        assertFalse(BluetoothDeviceSession.needsInput(2));
        assertFalse(BluetoothDeviceSession.knownVariant(7));
        assertEquals(BluetoothDeviceSession.REPLY_CONFIRM, BluetoothDeviceSession.replyFor(3));
        assertEquals(BluetoothDeviceSession.REPLY_NOTHING, BluetoothDeviceSession.replyFor(4));
        assertEquals(BluetoothDeviceSession.REPLY_OOB, BluetoothDeviceSession.replyFor(6));
    }

    @Test
    public void openWritesNothing() {
        new BluetoothDeviceSession(out);
        assertTrue(calls.isEmpty());
    }

    @Test
    public void pairBondConnect() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        assertTrue(s.pair(A));
        assertEquals(BluetoothDeviceSession.STATUS_PAIRING, s.status());
        assertEquals("[toast1, createBond]", calls.toString());
        assertFalse(s.pair(A));                                  // busy
        bonds.put(A, BluetoothDeviceSession.BOND_BONDED);
        s.onBondState(A, BluetoothDeviceSession.BOND_BONDED);
        assertEquals(BluetoothDeviceSession.STATUS_CONNECTING, s.status());
        assertEquals("[toast1, createBond, toast2, connect]", calls.toString());
        s.onConnected(A);
        assertEquals(BluetoothDeviceSession.STATUS_NONE, s.status());
        assertTrue(timers.isEmpty());
    }

    @Test
    public void bondFailureRemovesTheHalfBond() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        s.pair(A);
        bonds.put(A, BluetoothDeviceSession.BOND_NONE);
        s.onBondState(A, BluetoothDeviceSession.BOND_NONE);
        assertEquals("[toast1, createBond, toast3]", calls.toString());   // bond already NONE: nothing to remove
        assertEquals(BluetoothDeviceSession.STATUS_NONE, s.status());
    }

    @Test
    public void pairTimeoutCancelsTheBond() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        s.pair(A);
        assertEquals(1, timers.size());
        timers.get(0).run();
        assertEquals("[toast1, createBond, cancelBond, toast3]", calls.toString());
        assertFalse(s.inProgress());
    }

    @Test
    public void alreadyBondingIsIgnored() {
        bonds.put(A, BluetoothDeviceSession.BOND_BONDING);
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        assertFalse(s.pair(A));
        assertTrue(calls.isEmpty());
    }

    @Test
    public void unpairCancelsThenRemoves() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        bonds.put(A, BluetoothDeviceSession.BOND_BONDED);
        s.act(BluetoothDeviceSession.ACT_UNPAIR, A);
        assertEquals("[removeBond]", calls.toString());
        bonds.put(A, BluetoothDeviceSession.BOND_BONDING);
        s.unpair(A);
        assertEquals("[removeBond, cancelBond, removeBond]", calls.toString());
        calls.clear();
        s.unpair(A);                 // now NONE: nothing
        assertTrue(calls.isEmpty());
    }

    @Test
    public void connectAndDisconnectActions() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        s.act(BluetoothDeviceSession.ACT_CONNECT, A);
        s.act(BluetoothDeviceSession.ACT_DISCONNECT, A);
        s.act(BluetoothDeviceSession.ACT_NONE, A);
        assertEquals("[connect, disconnect]", calls.toString());
    }

    @Test public void aChosenDeviceWithNoCodeIsAnsweredAlone() {
        BluetoothDeviceSession s = new BluetoothDeviceSession(out);
        int consent = BluetoothDeviceSession.PAIRING_CONSENT;
        assertFalse(s.answersAlone(A, consent));            // it came from outside: ask
        s.pair(A);
        assertTrue(s.answersAlone(A, consent));
        assertFalse(s.answersAlone("00:00:00:00:00:09", consent));     // another device
        assertFalse(s.answersAlone(A, BluetoothDeviceSession.PAIRING_PASSKEY_CONFIRMATION));   // a code to compare
        assertFalse(s.answersAlone(A, BluetoothDeviceSession.PAIRING_PIN));
        s.cancelPairing();
        assertFalse(s.answersAlone(A, consent));
    }

    @Test public void pairingScreenDeclinesAnUnansweredRequest() {
        assertTrue(BluetoothDeviceSession.declineOnClose(true, false, false));     // Cancel, Back, onPause
        assertFalse(BluetoothDeviceSession.declineOnClose(true, true, false));     // Confirm answered it
        assertFalse(BluetoothDeviceSession.declineOnClose(true, false, true));     // bonded / none / cancelled
        assertFalse(BluetoothDeviceSession.declineOnClose(false, false, false));   // refused before showing
    }

    // ---- discovery pacing (UI walk B1: com.android.bluetooth aborted on "set scan enable ... COMMAND_DISALLOWED") ----

    @Test
    public void discoveryStartsOnlyWhenOnAndIdle() {
        assertTrue(BluetoothDeviceSession.mayStartDiscovery(BluetoothDeviceSession.STATE_ON, false));
        assertFalse(BluetoothDeviceSession.mayStartDiscovery(BluetoothDeviceSession.STATE_ON, true));
        assertFalse(BluetoothDeviceSession.mayStartDiscovery(11, false));    // turning on
        assertFalse(BluetoothDeviceSession.mayStartDiscovery(13, false));    // turning off
        assertFalse(BluetoothDeviceSession.mayStartDiscovery(15, false));    // BLE only (stack restarting)
        assertFalse(BluetoothDeviceSession.mayStartDiscovery(10, false));
    }

    @Test
    public void nextDiscoveryWaitsPastAutoPairsScanRestart() {
        // AutoPair restarts its LE scan 1 s after a discovery finished: the next discovery comes well after that
        assertTrue(BluetoothDeviceSession.RESCAN_PAUSE_MS >= 2 * BluetoothDeviceSession.AUTOPAIR_RESTART_MS);
        assertEquals(1000, BluetoothDeviceSession.AUTOPAIR_RESTART_MS);
    }
}
