package org.prism.projector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;
import org.prism.projector.core.RemotePairSession.View;

/** The pairing rules of AutoPair (research R 3.4, R 3.5); see RemotePairSession. */
public class RemotePairSessionTest {
    private static final String REMOTE = "AA:BB:CC:00:11:22";
    private static final String NAME = "VAVA Remote";
    private static final int NONE = RemotePairSession.BOND_NONE;
    private static final int BONDING = RemotePairSession.BOND_BONDING;
    private static final int BONDED = RemotePairSession.BOND_BONDED;
    private static final int HID = RemotePairSession.HID_CONNECTED;

    private final RemotePairSession s = new RemotePairSession(null, 0);

    @Test public void startsWaiting() {
        assertEquals(View.WAITING, s.view());
    }

    @Test public void waitingHasNoTimeout() {
        assertFalse(s.tick(10 * 60 * 1000));
        assertEquals(View.WAITING, s.view());
    }

    @Test public void bondingShowsPairing() {
        assertTrue(s.onBondState(REMOTE, NAME, BONDING, NONE, 100));
        assertEquals(View.PAIRING, s.view());
        assertEquals(REMOTE, s.address());
    }

    @Test public void pairingStartedShowsPairing() {
        assertTrue(s.onPairingStarted(100));
        assertEquals(View.PAIRING, s.view());
    }

    @Test public void successNeedsBondAndHid() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 200);
        assertEquals(View.PAIRING, s.view());
        assertTrue(s.onHidState(REMOTE, HID, 300));
        assertEquals(View.SUCCESS, s.view());
    }

    @Test public void hidWithoutBondIsNotSuccess() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        assertFalse(s.onHidState(REMOTE, HID, 150));
        assertEquals(View.PAIRING, s.view());
    }

    @Test public void aclPairedIsNotSuccess() {
        assertTrue(s.onAclPaired(100));
        assertEquals(View.PAIRING, s.view());
        assertFalse(s.onAclPaired(200));
        assertEquals(View.PAIRING, s.view());
    }

    @Test public void bondFailsAfterAclPaired() {
        s.onAclPaired(100);
        s.onBondState(REMOTE, NAME, BONDING, NONE, 200);
        assertTrue(s.onBondState(REMOTE, NAME, NONE, BONDING, 300));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void oldBondRemovalIsNotFailure() {
        assertFalse(s.onBondState(REMOTE, NAME, NONE, BONDED, 50));
        assertEquals(View.WAITING, s.view());
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 200);
        s.onHidState(REMOTE, HID, 300);
        assertEquals(View.SUCCESS, s.view());
    }

    @Test public void bondRemovedAfterBondedIsFailure() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 200);
        assertTrue(s.onBondState(REMOTE, NAME, NONE, BONDED, 300));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void otherDeviceIgnored() {
        String phone = "11:22:33:44:55:66";
        assertFalse(s.onBondState(phone, "Pixel 7", BONDING, NONE, 100));
        assertFalse(s.onBondState(phone, "Pixel 7", BONDED, BONDING, 200));
        assertFalse(s.onHidState(phone, HID, 300));
        assertEquals(View.WAITING, s.view());
    }

    @Test public void otherDeviceIgnoredWhileFollowingRemote() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        assertFalse(s.onBondState("11:22:33:44:55:66", "Pixel 7", NONE, BONDING, 150));
        assertEquals(View.PAIRING, s.view());
    }

    @Test public void knownAddressFollowedWithoutName() {
        RemotePairSession k = new RemotePairSession(REMOTE, 0);
        assertTrue(k.onBondState(REMOTE, null, BONDING, NONE, 100));
        k.onBondState(REMOTE, null, BONDED, BONDING, 200);
        k.onHidState(REMOTE, HID, 300);
        assertEquals(View.SUCCESS, k.view());
    }

    @Test public void bondTimeoutIsFailure() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 0);
        assertFalse(s.tick(19999));
        assertEquals(View.PAIRING, s.view());
        assertTrue(s.tick(20000));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void pairingStartedTimesOut() {
        s.onPairingStarted(0);
        assertFalse(s.tick(19999));
        assertEquals(View.PAIRING, s.view());
        assertTrue(s.tick(20000));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void aclPairedTimesOut() {
        s.onAclPaired(0);
        assertFalse(s.tick(19999));
        assertEquals(View.PAIRING, s.view());
        assertTrue(s.tick(20000));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void laterBondingDoesNotRestartTimer() {
        s.onAclPaired(0);
        s.onBondState(REMOTE, NAME, BONDING, NONE, 5000);
        assertTrue(s.tick(20000));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void knownAddressOnlyFollowsIt() {
        RemotePairSession k = new RemotePairSession(REMOTE, 0);
        assertFalse(k.onBondState("11:22:33:44:55:66", NAME, BONDING, NONE, 100));
        assertEquals(View.WAITING, k.view());
        assertTrue(k.onBondState(REMOTE, null, BONDING, NONE, 200));
        assertEquals(REMOTE, k.address());
    }

    @Test public void hidTimeoutIsFailure() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 0);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 0);
        assertFalse(s.tick(19999));
        assertTrue(s.tick(20000));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void retryOnlyFromFailed() {
        assertFalse(s.retry(10));
        assertEquals(View.WAITING, s.view());
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 200);
        s.onHidState(REMOTE, HID, 300);
        assertFalse(s.retry(400));
        assertEquals(View.SUCCESS, s.view());
        RemotePairSession f = new RemotePairSession(null, 0);
        f.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        f.onBondState(REMOTE, NAME, NONE, BONDING, 200);
        assertTrue(f.retry(300));
        assertEquals(View.WAITING, f.view());
    }

    @Test public void retryStartsFreshAttempt() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 0);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 10);
        s.tick(20010); // connect timeout
        assertEquals(View.FAILED, s.view());
        assertTrue(s.retry(21000));
        // the old BONDED does not count: a bare HID event is not success
        assertFalse(s.onHidState(REMOTE, HID, 21100));
        assertEquals(View.WAITING, s.view());
        s.onBondState(REMOTE, NAME, BONDING, NONE, 22000);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 22100);
        assertEquals(View.PAIRING, s.view());
        s.onHidState(REMOTE, HID, 22200);
        assertEquals(View.SUCCESS, s.view());
    }

    @Test public void finalViewsIgnoreLaterEvents() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, NONE, BONDING, 200);
        assertFalse(s.onBondState(REMOTE, NAME, BONDING, NONE, 300));
        assertFalse(s.onAclPaired(400));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void backGuardWindow() {
        // setup: the step after Paired ignores Back and Menu this long, the overlay's window
        assertFalse(RemotePairSession.inBackGuard(-1));
        assertTrue(RemotePairSession.inBackGuard(0));
        assertTrue(RemotePairSession.inBackGuard(RemotePairSession.BACK_GUARD_MS));
        assertFalse(RemotePairSession.inBackGuard(RemotePairSession.BACK_GUARD_MS + 1));
    }

    @Test public void backIgnoredRightAfterSuccess() {
        assertFalse(s.ignoreBack(0));
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, BONDED, BONDING, 200);
        assertFalse(s.ignoreBack(300));
        s.onHidState(REMOTE, HID, 1000);
        assertTrue(s.ignoreBack(1600));
        assertFalse(s.ignoreBack(3001));
    }

    @Test public void logHasTimeline() {
        RemotePairSession t = new RemotePairSession(null, 5000);
        t.onAclPaired(5100);
        t.onBondState(REMOTE, NAME, BONDING, NONE, 5200);
        t.onBondState("11:22:33:44:55:66", "Pixel 7", BONDING, NONE, 5250); // ignored, not logged
        t.onBondState(REMOTE, NAME, BONDED, BONDING, 6000);
        t.onHidState(REMOTE, HID, 6700);
        assertEquals(Arrays.asList("acl-paired +100", "bonding +200", "bonded +1000", "hid-connected +1700"), t.log());
    }

    // ---- setup's remote step (forSetup): BT_PAIRED comes at the ACL connection of any device, before the bond and
    // the HID connection; only a bonded remote connected as input is Paired, and every later failure shows.

    private static final String PHONE = "11:22:33:44:55:66";

    @Test public void setupAclPairedChangesNothing() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertFalse(u.onAclPaired(100));
        assertEquals(View.WAITING, u.view());
        assertFalse(u.tick(60000)); // no device, no attempt: no timer either (a phone's ACL must not fail setup)
        assertEquals(View.WAITING, u.view());
    }

    @Test public void setupBondedIsNotPairedUntilInput() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onAclPaired(100);
        assertTrue(u.onBondState(REMOTE, null, true, BONDING, NONE, 200));
        u.onBondState(REMOTE, null, true, BONDED, BONDING, 300);
        assertEquals(View.PAIRING, u.view());
        assertTrue(u.onInputConnected(REMOTE, null, true, true, 400));
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void setupBondFailureAfterAclPairedIsFailed() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onAclPaired(100);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 200);
        assertTrue(u.onBondState(REMOTE, null, true, NONE, BONDING, 300));
        assertEquals(View.FAILED, u.view());
    }

    @Test public void setupInputFailureAfterBondedTimesOut() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onAclPaired(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 500);
        u.onBondState(REMOTE, null, true, BONDED, BONDING, 1000);
        assertFalse(u.tick(20999));
        assertTrue(u.tick(21000));
        assertEquals(View.FAILED, u.view());
    }

    @Test public void setupFollowsAPeripheralWithoutItsName() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertFalse(u.onBondState(PHONE, "Pixel 7", false, BONDING, NONE, 100));
        assertEquals(View.WAITING, u.view());
        assertTrue(u.onBondState(REMOTE, null, true, BONDING, NONE, 200));
        assertEquals(REMOTE, u.address());
        assertFalse(u.onBondState(PHONE, "Pixel 7", false, NONE, BONDING, 300));
        assertEquals(View.PAIRING, u.view());
    }

    @Test public void setupRemoteAlreadyConnectedIsPaired() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertTrue(u.onInputConnected(REMOTE, null, true, true, 0));
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void inputWithoutBondIsIgnoredAndFollowsNothing() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertFalse(u.onInputConnected(REMOTE, null, true, false, 100));
        assertEquals(View.WAITING, u.view());
        String other = "AA:BB:CC:00:11:33";
        assertTrue(u.onBondState(other, NAME, false, BONDING, NONE, 200));
        assertEquals(other, u.address());
    }

    @Test public void inputOfAnotherKindIsIgnored() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertFalse(u.onInputConnected(PHONE, "Pixel 7", false, true, 100));
        assertEquals(View.WAITING, u.view());
    }

    // AutoPair never broadcasts BT_PAIRING (AutoPairBluetoothDevice.smali:1830 is unreachable): after a failure the
    // next attempt shows only as a new BONDING, or straight away as the remote connected as input.
    @Test public void setupNewBondingAfterFailureStartsAfresh() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 100);
        u.onBondState(REMOTE, null, true, NONE, BONDING, 200);
        assertEquals(View.FAILED, u.view());
        assertFalse(u.onPairingStarted(250)); // never sent by AutoPair; changes nothing
        assertTrue(u.onBondState(REMOTE, null, true, BONDING, NONE, 300));
        assertEquals(View.PAIRING, u.view());
        u.onBondState(REMOTE, null, true, BONDED, BONDING, 400);
        assertTrue(u.onInputConnected(REMOTE, null, true, true, 500));
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void setupNewAttemptMayBeAnotherRemote() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 100);
        u.onBondState(REMOTE, null, true, NONE, BONDING, 200);
        assertTrue(u.onBondState(PHONE, NAME, false, BONDING, NONE, 300));
        assertEquals(PHONE, u.address());
    }

    @Test public void setupRemoteConnectedAfterFailureIsPaired() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 100);
        u.tick(20100);
        assertEquals(View.FAILED, u.view());
        assertTrue(u.onInputConnected(PHONE, NAME, false, true, 25000)); // any bonded remote, by name here
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void setupFailureOnlyLeftForARemote() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 100);
        u.onBondState(REMOTE, null, true, NONE, BONDING, 200);
        assertFalse(u.onBondState(PHONE, "Pixel 7", false, BONDING, NONE, 300));
        assertFalse(u.onInputConnected(PHONE, "Pixel 7", false, true, 400));
        assertFalse(u.onInputConnected(REMOTE, null, true, false, 500)); // not bonded
        assertEquals(View.FAILED, u.view());
    }

    @Test public void setupTimersRestartOnResume() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 0);
        u.restartTimers(60000); // the step was paused for a minute
        assertFalse(u.tick(60001));
        assertFalse(u.tick(79999));
        assertTrue(u.tick(80000));
        RemotePairSession v = RemotePairSession.forSetup(0);
        v.onBondState(REMOTE, null, true, BONDING, NONE, 0);
        v.onBondState(REMOTE, null, true, BONDED, BONDING, 100);
        v.restartTimers(50000);
        assertFalse(v.tick(69999));
        assertTrue(v.tick(70000));
        RemotePairSession w = RemotePairSession.forSetup(0);
        w.restartTimers(1000); // waiting: no timer starts
        assertFalse(w.tick(60000));
        assertEquals(View.WAITING, w.view());
    }

    @Test public void setupRetryTakesAConnectedRemote() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        u.onBondState(REMOTE, null, true, BONDING, NONE, 100);
        u.tick(20100);
        assertEquals(View.FAILED, u.view());
        assertTrue(u.retry(21000));
        assertTrue(u.onInputConnected(REMOTE, null, true, true, 21100));
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void overlayBondingAfterFailureIsIgnored() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, NONE, BONDING, 200);
        assertFalse(s.onBondState(REMOTE, NAME, BONDING, NONE, 300));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void overlayPairingStartedAfterFailureIsIgnored() {
        s.onBondState(REMOTE, NAME, BONDING, NONE, 100);
        s.onBondState(REMOTE, NAME, NONE, BONDING, 200);
        assertFalse(s.onPairingStarted(300));
        assertEquals(View.FAILED, s.view());
    }

    @Test public void overlayAclPairedStillOpensPairing() {
        assertTrue(new RemotePairSession(REMOTE, 0).onAclPaired(100));
    }

    @Test public void hidStateWithDetailsKeepsTheOverlayStrict() {
        // the overlay: a bonded device's HID is success only after the bond was seen completing in this attempt
        RemotePairSession k = new RemotePairSession(REMOTE, 0);
        assertFalse(k.onHidState(REMOTE, NAME, true, true, HID, 100));
        k.onBondState(REMOTE, NAME, true, BONDING, NONE, 200);
        k.onBondState(REMOTE, NAME, true, BONDED, BONDING, 300);
        assertTrue(k.onHidState(REMOTE, NAME, true, true, HID, 400));
        assertEquals(View.SUCCESS, k.view());
    }

    @Test public void hidStateWithDetailsInSetup() {
        RemotePairSession u = RemotePairSession.forSetup(0);
        assertFalse(u.onHidState(REMOTE, null, true, true, 1, 100)); // connecting, not connected
        assertTrue(u.onHidState(REMOTE, null, true, true, HID, 200));
        assertEquals(View.SUCCESS, u.view());
    }

    @Test public void overlayFollowsByNameOnlyNotKind() {
        RemotePairSession o = new RemotePairSession(null, 0);
        assertFalse(o.onBondState(REMOTE, null, true, BONDING, NONE, 100));
        assertEquals(View.WAITING, o.view());
    }

    @Test public void remoteNames() {
        assertTrue(RemotePairSession.isRemoteName("PROJECTOR-RCU-B1"));
        assertTrue(RemotePairSession.isRemoteName("VAVA Remote"));
        assertFalse(RemotePairSession.isRemoteName("Pixel 7"));
        assertFalse(RemotePairSession.isRemoteName(null));
    }
}
