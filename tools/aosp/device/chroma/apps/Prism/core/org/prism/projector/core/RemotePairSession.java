package org.prism.projector.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The rules of one remote-pairing screen: which view to show for the events the system and MediaTek's AutoPair
 * send. Plain Java, no Android types; the screen feeds it events with one monotonic clock (e.g.
 * SystemClock.elapsedRealtime()) and shows {@link #view()}. Not thread-safe: call it from one thread.
 *
 * <p>The values come from AutoPair (research R 3.4 and R 3.5): it removes the remote's old bond before every
 * re-pair, so a bond going from BONDED to NONE with no BONDING seen in this attempt is not a failure; its
 * BONDING and CONNECTTING timers are 20 s each; its success point is the bond completed and the HID host
 * connected for the same device. {@code com.smc.action.BT_PAIRED} is sent at the ACL connect, about 3 s before
 * that point, so it never shows success.
 *
 * <p>The session follows the known address only, or, when none is known, the first device with one of the remote's names; events
 * of any other device (phone, headset) are ignored. {@code SUCCESS} and {@code FAILED} are final until
 * {@link #retry(long)}.
 *
 * <p>Rules:
 * <ul>
 * <li>WAITING has no timeout; PAIRING starts the bond timer however it was entered (BT_PAIRING, BT_PAIRED or BONDING), and a later BONDING does not restart it.
 * <li>SUCCESS and FAILED are terminal: later events are ignored until {@link #retry(long)}.
 * <li>{@link #retry(long)} also forgets the followed address, so the next attempt follows a device afresh.
 * <li>{@link #ignoreBack(long)} is true up to and including {@link #BACK_GUARD_MS} after SUCCESS.
 * <li>A HID connection seen before BONDED is ignored and does not count once the bond completes.
 * </ul>
 *
 * <p>Setup's remote step ({@link #forSetup}) has no known address and shows the whole wait: it follows the first
 * device with a remote name or of the remote kind (a peripheral, as the caller reads its class); BT_PAIRED changes
 * nothing there (it comes for any device's ACL connection, with no device, before the bond and the HID connection, so
 * it must neither show success nor start a timer); success is only a bonded remote connected as input
 * ({@link #onInputConnected}, also a remote that was already there, and also after FAILED: a connected remote is
 * success). AutoPair never broadcasts BT_PAIRING (AutoPairBluetoothDevice.smali:1830 is unreachable), so its next
 * attempt after a failure shows as a remote's new BONDING, which starts afresh. A bond or HID failure after BT_PAIRED
 * thus still shows FAILED (bond back to none, or no input connection within {@link #CONNECT_TIMEOUT_MS} of BONDED).
 * {@link #restartTimers} restarts the running timer when the step comes back after a pause.
 */
public final class RemotePairSession {
    public enum View { WAITING, PAIRING, SUCCESS, FAILED }

    /** AutoPair's supported_device_name. */
    public static final String[] REMOTE_NAMES = {"PROJECTOR-RCU-B1", "VAVA Remote"};

    /** BluetoothDevice.BOND_*. */
    public static final int BOND_NONE = 10;
    public static final int BOND_BONDING = 11;
    public static final int BOND_BONDED = 12;
    /** BluetoothProfile.STATE_CONNECTED. */
    public static final int HID_CONNECTED = 2;

    /** AutoPair's BONDING and CONNECTTING timers (PairState maxElapsedTime, 0x4e20). */
    public static final long BOND_TIMEOUT_MS = 20000;
    public static final long CONNECT_TIMEOUT_MS = 20000;
    /** The stray IR Back that arrives about 0.6 s after the success view opens is ignored for this long. */
    public static final long BACK_GUARD_MS = 2000;
    /** AutoPair hides its success overlay 1 s after showing it (AutoPairService, 0x3e8). */
    public static final long OVERLAY_SUCCESS_HIDE_MS = 1000;

    private final String knownAddress;
    private final long startMs;
    private final boolean setup;
    private final List<String> log = new ArrayList<String>();

    private View view = View.WAITING;
    private String followed;
    private boolean bondedSeen;
    private long bondingAt = -1;
    private long bondedAt = -1;
    private long successAt = -1;

    /** @param knownAddress the device AutoPair announced; null when none is known (the setup page) */
    public RemotePairSession(String knownAddress, long nowMs) {
        this(knownAddress, nowMs, false);
    }

    private RemotePairSession(String knownAddress, long nowMs, boolean setup) {
        this.knownAddress = knownAddress;
        this.startMs = nowMs;
        this.setup = setup;
    }

    /** The session of setup's remote step (see the class comment). */
    public static RemotePairSession forSetup(long nowMs) {
        return new RemotePairSession(null, nowMs, true);
    }

    public static boolean isRemoteName(String name) {
        if (name == null) return false;
        for (String n : REMOTE_NAMES) if (n.equals(name)) return true;
        return false;
    }

    public View view() { return view; }

    /** The followed remote's address, or null before one was seen. */
    public String address() { return followed != null ? followed : knownAddress; }

    /** One line per accepted event, "event +ms since start", in order. */
    public List<String> log() { return new ArrayList<String>(log); }

    /** com.smc.action.BT_PAIRING: AutoPair started a pairing. */
    public boolean onPairingStarted(long nowMs) {
        if (view != View.WAITING) return false;
        note("pairing-started", nowMs);
        return setView(View.PAIRING, nowMs);
    }

    /**
     * com.smc.action.BT_PAIRED: ACL connected. Can open the pairing view, never shows success; in setup it changes
     * nothing.
     */
    public boolean onAclPaired(long nowMs) {
        if (setup || view != View.WAITING) return false;
        note("acl-paired", nowMs);
        return setView(View.PAIRING, nowMs);
    }

    /** ACTION_BOND_STATE_CHANGED of one device; {@code name} may be null. */
    public boolean onBondState(String address, String name, int state, int previous, long nowMs) {
        return onBondState(address, name, false, state, previous, nowMs);
    }

    /**
     * ACTION_BOND_STATE_CHANGED of one device; {@code remoteKind}: the caller classes the device as a remote (a
     * peripheral), which lets setup's session follow it without a remote name (the overlay follows names only).
     */
    public boolean onBondState(String address, String name, boolean remoteKind, int state, int previous, long nowMs) {
        if (setup && view == View.FAILED && state == BOND_BONDING && isRemote(address, name, remoteKind)) {
            retry(nowMs); // setup: AutoPair's next attempt after a failure
        }
        if (isFinal() || !follow(address, name, remoteKind)) return false;
        switch (state) {
            case BOND_BONDING:
                if (bondingAt < 0) bondingAt = nowMs;
                note("bonding", nowMs);
                return setView(View.PAIRING, nowMs);
            case BOND_BONDED:
                bondedSeen = true;
                bondedAt = nowMs;
                note("bonded", nowMs);
                return setView(View.PAIRING, nowMs);
            case BOND_NONE:
                if (previous == BOND_BONDING || bondedSeen) {
                    note("bond-none", nowMs);
                    return setView(View.FAILED, nowMs);
                }
                return false; // AutoPair removing the old bond before the re-pair
            default:
                return false;
        }
    }

    /** ACTION_CONNECTION_STATE_CHANGED of the HID host profile for one device. */
    public boolean onHidState(String address, int state, long nowMs) {
        if (isFinal() || address == null || !address.equals(address())) return false;
        if (state != HID_CONNECTED) return false;
        if (!bondedSeen) return false; // success needs the bond first
        note("hid-connected", nowMs);
        return setView(View.SUCCESS, nowMs);
    }

    /**
     * The HID host connection of one device, with what the caller read of it: the overlay keeps
     * {@link #onHidState(String, int, long)}'s rule (the bond seen completing first), setup takes
     * {@link #onInputConnected}.
     */
    public boolean onHidState(String address, String name, boolean remoteKind, boolean bonded, int state, long nowMs) {
        if (!setup) return onHidState(address, state, nowMs);
        return state == HID_CONNECTED && onInputConnected(address, name, remoteKind, bonded, nowMs);
    }

    /**
     * Setup: a device connected as input (the HID host profile CONNECTED, or read as connected), with its bond state read at
     * that moment: success when it is bonded (or its bond was seen completing) and is the followed remote, or no
     * remote is followed yet and it has a remote name or kind. Setup's success point, also for a remote that was
     * already paired and connected; a connection without a bond is ignored and follows nothing.
     */
    public boolean onInputConnected(String address, String name, boolean remoteKind, boolean bonded, long nowMs) {
        if (!setup) return onHidState(address, HID_CONNECTED, nowMs);
        if (view == View.SUCCESS || address == null) return false;
        if (!bonded && !(bondedSeen && address.equals(followed))) return false;
        if (view == View.FAILED) {
            if (!bonded || !isRemote(address, name, remoteKind)) return false;
            retry(nowMs); // setup: a remote connected after a failure (AutoPair's later attempt) is success
        }
        if (!follow(address, name, remoteKind)) return false;
        note("input-connected", nowMs);
        return setView(View.SUCCESS, nowMs);
    }

    /** The step came back after a pause: the running timer (bond or connect) starts again from now. */
    public void restartTimers(long nowMs) {
        if (view != View.PAIRING) return;
        if (bondedSeen) bondedAt = nowMs;
        else if (bondingAt >= 0) bondingAt = nowMs;
    }

    /** Advances AutoPair's two timers; call it about once a second while the screen is open. */
    public boolean tick(long nowMs) {
        if (view != View.PAIRING) return false;
        if (bondedSeen) {
            if (nowMs - bondedAt >= CONNECT_TIMEOUT_MS) {
                note("connect-timeout", nowMs);
                return setView(View.FAILED, nowMs);
            }
        } else if (bondingAt >= 0 && nowMs - bondingAt >= BOND_TIMEOUT_MS) {
            note("bond-timeout", nowMs);
            return setView(View.FAILED, nowMs);
        }
        return false;
    }

    /**
     * Retry after a failure: waits for a new attempt. Returns true when the screen must ask AutoPair for a
     * new scan (only from FAILED).
     */
    public boolean retry(long nowMs) {
        if (view != View.FAILED) return false;
        note("retry", nowMs);
        view = View.WAITING;
        followed = null;
        bondedSeen = false;
        bondingAt = -1;
        bondedAt = -1;
        return true;
    }

    /** True within {@link #BACK_GUARD_MS} after SUCCESS was entered: the stray IR Back is ignored. */
    public boolean ignoreBack(long nowMs) {
        return successAt >= 0 && inBackGuard(nowMs - successAt);
    }

    /** True up to and including {@link #BACK_GUARD_MS} after a moment ({@code sinceMs} ago, negative: none). */
    public static boolean inBackGuard(long sinceMs) {
        return sinceMs >= 0 && sinceMs <= BACK_GUARD_MS;
    }

    /** A device this session could follow afresh: setup's remote kind or a remote name (no known address). */
    private boolean isRemote(String address, String name, boolean remoteKind) {
        if (address == null) return false;
        return knownAddress != null ? address.equals(knownAddress) : (setup && remoteKind) || isRemoteName(name);
    }

    private boolean isFinal() { return view == View.SUCCESS || view == View.FAILED; }

    /** Starts or keeps following a device; false when the event belongs to another device. */
    private boolean follow(String address, String name, boolean remoteKind) {
        if (address == null) return false;
        if (followed != null) return followed.equals(address);
        if (isRemote(address, name, remoteKind)) {
            followed = address;
            return true;
        }
        return false;
    }

    private boolean setView(View next, long nowMs) {
        if (next == view) return false;
        if (next == View.PAIRING && view != View.WAITING) return false; // never back from a final view
        if (next == View.PAIRING && bondingAt < 0) bondingAt = nowMs; // a missed BONDING still ends in FAILED
        view = next;
        if (next == View.SUCCESS) successAt = nowMs;
        return true;
    }

    private void note(String event, long nowMs) {
        log.add(event + " +" + (nowMs - startMs));
    }
}
