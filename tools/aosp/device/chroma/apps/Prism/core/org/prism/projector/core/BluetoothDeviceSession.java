package org.prism.projector.core;

/**
 * Device Management (VAVA DeviceFragment + BTPresent + BluetoothDevicePairer + BTPairingDialog + BTPairingActivity),
 * the rules and the pairing steps, with no Android (UI thread). Devices are named by their address.
 *
 * <p>Lists: "My Device" = the bonded devices; "Other Equipment" = devices found by discovery that match VAVA's
 * criteria (InputDeviceCriteria or A2dpDeviceCriteria) and are not bonded (bond NONE or BONDING).
 *
 * <p>OK on a bonded device opens VAVA's dialog: connected = {@link #DIALOG_CONNECTED} (Disconnect / Cancel Pairing),
 * else {@link #DIALOG_NOT_CONNECTED} (Connect devices / Cancel Pairing); "Cancel Pairing" removes the bond. OK on an
 * other device starts pairing unless it is already bonding: createBond, then when bonded the profiles are connected;
 * a bond failure removes the half bond (VAVA's pairer unpairs on failure). Status toasts: waiting/pairing
 * "Pairing…", connecting "Connecting…", error "Couldn't pair". Pairing gives up after 120 s, connecting after 30 s
 * (VAVA: 15 s; room for the second try, {@link BluetoothRetry}).
 * Nothing is written on open or Back; opening "Other Equipment" starts a discovery (a scan, not a write).
 */
public final class BluetoothDeviceSession {
    // BluetoothClass values (android.bluetooth.BluetoothClass.Device(.Major))
    public static final int MAJOR_COMPUTER = 0x100, MAJOR_PHONE = 0x200, MAJOR_AUDIO_VIDEO = 0x400,
            MAJOR_PERIPHERAL = 0x500;
    // BluetoothDevice bond states
    public static final int BOND_NONE = 10, BOND_BONDING = 11, BOND_BONDED = 12;
    // BluetoothDevice pairing variants
    public static final int PAIRING_PIN = 0, PAIRING_PASSKEY = 1, PAIRING_PASSKEY_CONFIRMATION = 2,
            PAIRING_CONSENT = 3, PAIRING_DISPLAY_PASSKEY = 4, PAIRING_DISPLAY_PIN = 5, PAIRING_OOB_CONSENT = 6;

    // BluetoothDevicePairer statuses
    public static final int STATUS_ERROR = -1, STATUS_NONE = 0, STATUS_SCANNING = 1, STATUS_WAITING_TO_PAIR = 2,
            STATUS_PAIRING = 3, STATUS_CONNECTING = 4;
    public static final long PAIR_TIMEOUT_MS = 120000, CONNECT_TIMEOUT_MS = 30000, UNPAIR_REFRESH_MS = 1000;

    /** BluetoothAdapter.STATE_ON. */
    public static final int STATE_ON = 12;
    /** MediaTek's AutoPair (the remote's pairing scan) starts its LE scan again this long after a discovery finished
     *  (AutoPairBluetoothDevice.handleAdapterDiscoveryFinished, MSG_DELAY_1S). */
    public static final long AUTOPAIR_RESTART_MS = 1000;
    /**
     * Pause between two discoveries of "Other Equipment" (VAVA's scanner starts the next one at once). UI walk B1
     * (2026-12-19): com.android.bluetooth aborted (LeScanningManager::check_status, "set scan enable ... COMMAND_DISALLOWED")
     * when an LE scan was set up while the controller ran a discovery: this controller refuses LE scan parameter /
     * enable commands then, and the Android 13 stack treats that answer as fatal. AutoPair restarts its scan
     * {@link #AUTOPAIR_RESTART_MS} after each discovery; the pause lets that scan be set up while no discovery runs.
     */
    public static final long RESCAN_PAUSE_MS = 3000;

    /** A discovery is started only with the adapter fully on (not turning on/off, not BLE-only while the stack restarts)
     *  and none running already (UI walk B1). */
    public static boolean mayStartDiscovery(int adapterState, boolean discovering) {
        return adapterState == STATE_ON && !discovering;
    }

    /** BTPairingDialog window types BTPresent uses (VAVA's other types 0, 2, 3, 4 are never shown). */
    public static final int DIALOG_CONNECTED = 1, DIALOG_NOT_CONNECTED = 5;
    /** What a dialog action does. */
    public static final int ACT_NONE = 0, ACT_CONNECT = 1, ACT_DISCONNECT = 2, ACT_UNPAIR = 3;
    /** Toast kinds (BTPresent.onActionImpl). */
    public static final int TOAST_NONE = 0, TOAST_PAIRING = 1, TOAST_CONNECTING = 2, TOAST_ERROR = 3;
    /** Row status kinds (BTCacheAdapter). */
    public static final int ROW_CONNECTED = 0, ROW_CONNECTING = 1, ROW_DISCONNECTED = 2;
    /** Row icons (BTCacheAdapter.getImageIdForDevice). */
    public static final int ICON_BLUETOOTH = 0, ICON_PHONE = 1, ICON_REMOTE = 2, ICON_HEADSET_MIC = 3, ICON_HEADSET = 4;
    /** Dialog icons (BTPairingDialog, by class). */
    public static final int BIG_BLUETOOTH = 0, BIG_PHONE = 1, BIG_REMOTE = 2, BIG_HEADPHONE = 3, BIG_SPEAKER = 4;

    /** InputDeviceCriteria's minor-class mask: pointing 0x80 | joystick 0x04 | gamepad 0x08 | keyboard 0x40 |
     *  remote 0x0C. */
    static final int INPUT_MINOR_MASK = 0x80 | 0x04 | 0x08 | 0x40 | 0x0C;
    /** A2dpDeviceCriteria's device classes. */
    private static final int[] A2DP_CLASSES = {0x400, 0x404, 0x418, 0x414, 0x41C, 0x428, 0x204, 0x208, 0x20C,
        0x210, 0x214, 0x408, 0x110};

    public static boolean isInputDevice(int major, int deviceClass) {
        return (major == MAJOR_PERIPHERAL || major == MAJOR_COMPUTER) && (deviceClass & INPUT_MINOR_MASK) != 0;
    }

    public static boolean isA2dpDevice(int major, int deviceClass) {
        if (major != MAJOR_AUDIO_VIDEO && major != MAJOR_PHONE && major != MAJOR_COMPUTER) return false;
        for (int c : A2DP_CLASSES) if (c == deviceClass) return true;
        return false;
    }

    /** VAVA's scanner lists a found device when one criteria matches. */
    public static boolean isListed(int major, int deviceClass) {
        return isInputDevice(major, deviceClass) || isA2dpDevice(major, deviceClass);
    }

    /** The list a bond state belongs to (statusChanged): true = My Device. */
    public static boolean isMine(int bondState) {
        return bondState == BOND_BONDED;
    }

    public static int rowIcon(int major, int deviceClass) {
        int icon = ICON_BLUETOOTH;
        if (major == MAJOR_PHONE) icon = ICON_PHONE;
        if (major == MAJOR_PERIPHERAL) icon = ICON_REMOTE;
        if (deviceClass == 0x404) icon = ICON_HEADSET_MIC;
        if (deviceClass == 0x418 || deviceClass == 0x414 || deviceClass == 0x41C || deviceClass == 0x428) {
            icon = ICON_HEADSET;
        }
        return icon;
    }

    public static int dialogIcon(int major, int deviceClass) {
        if (major == MAJOR_PHONE) return BIG_PHONE;
        if (major == MAJOR_PERIPHERAL) return BIG_REMOTE;
        if (major == MAJOR_AUDIO_VIDEO) return deviceClass == 0x404 || deviceClass == 0x418 ? BIG_HEADPHONE : BIG_SPEAKER;
        return BIG_BLUETOOTH;
    }

    /** BTCacheAdapter: connected; else busy (bonding/connecting) or clicked for pairing = connecting; else
     *  disconnected. */
    public static int rowStatus(boolean connected, boolean busy, boolean pairingClicked) {
        if (connected) return ROW_CONNECTED;
        if (busy || pairingClicked) return ROW_CONNECTING;
        return ROW_DISCONNECTED;
    }

    public static int dialogFor(boolean connected) {
        return connected ? DIALOG_CONNECTED : DIALOG_NOT_CONNECTED;
    }

    /** BTPresent$1: what the action at {@code index} of dialog {@code type} does. */
    public static int dialogAction(int type, int index) {
        if (type == DIALOG_NOT_CONNECTED) return index == 0 ? ACT_CONNECT : ACT_UNPAIR;
        if (type == DIALOG_CONNECTED) return index == 0 ? ACT_DISCONNECT : ACT_UNPAIR;
        return ACT_NONE;
    }

    public static int toastFor(int status) {
        switch (status) {
            case STATUS_WAITING_TO_PAIR:
            case STATUS_PAIRING: return TOAST_PAIRING;
            case STATUS_CONNECTING: return TOAST_CONNECTING;
            case STATUS_ERROR: return TOAST_ERROR;
            default: return TOAST_NONE;
        }
    }

    // ---- incoming pairing request (BTPairingActivity) ----

    /** The variants BTPairingActivity shows a screen for (others: "Incorrect pairing type", finish). */
    public static boolean knownVariant(int variant) {
        return variant >= PAIRING_PIN && variant <= PAIRING_OOB_CONSENT;
    }

    /** PIN and passkey ask for input (the EditText), the rest only confirm. */
    public static boolean needsInput(int variant) {
        return variant == PAIRING_PIN || variant == PAIRING_PASSKEY;
    }

    /** The code shown, or null when none (consent, input variants), or "" when the key is missing (VAVA then
     *  finishes). Display PIN is 4 digits, the passkeys 6. */
    public static String pairingCode(int variant, int key, boolean hasKey) {
        switch (variant) {
            case PAIRING_PASSKEY_CONFIRMATION:
            case PAIRING_DISPLAY_PASSKEY:
                return hasKey ? String.format(java.util.Locale.US, "%06d", key) : "";
            case PAIRING_DISPLAY_PIN:
                return hasKey ? String.format(java.util.Locale.US, "%04d", key) : "";
            default:
                return null;
        }
    }

    /** onPair: 0 setPin, 1 setPasskey, 2/3 setPairingConfirmation(true), 4/5 nothing, 6 setRemoteOutOfBandData. */
    public static final int REPLY_PIN = 0, REPLY_PASSKEY = 1, REPLY_CONFIRM = 2, REPLY_NOTHING = 3, REPLY_OOB = 4;

    public static int replyFor(int variant) {
        switch (variant) {
            case PAIRING_PIN: return REPLY_PIN;
            case PAIRING_PASSKEY: return REPLY_PASSKEY;
            case PAIRING_PASSKEY_CONFIRMATION:
            case PAIRING_CONSENT: return REPLY_CONFIRM;
            case PAIRING_OOB_CONSENT: return REPLY_OOB;
            default: return REPLY_NOTHING;
        }
    }

    /**
     * A pairing request with nothing to compare or type ("just works": headphones, speakers) for the device the person
     * has just chosen here: choosing it was the yes, so it is answered with no screen.
     */
    public boolean answersAlone(String address, int variant) {
        return status == STATUS_PAIRING && address != null && address.equals(target) && variant == PAIRING_CONSENT;
    }

    // ---- the pairing steps (BluetoothDevicePairer, manual mode) ----

    /** The Bluetooth calls. */
    public interface Out {
        boolean createBond(String address);

        boolean cancelBond(String address);

        boolean removeBond(String address);

        /** Connect the device's profiles (VAVA: the A2DP or HID connector; CachedBluetoothDevice.connect). */
        void connect(String address);

        void disconnect(String address);

        int bondState(String address);

        void toast(int kind);

        /** Run {@code r} after {@code ms} (cancelled by {@link #cancelTimers}). */
        void later(Runnable r, long ms);

        void cancelTimers();

        /** Lists must be read again (bonds or connections changed). */
        void refresh();

        void log(String line);
    }

    private final Out out;
    private int status = STATUS_NONE;
    private String target;

    public BluetoothDeviceSession(Out out) {
        this.out = out;
        out.log("bluetooth devices open (nothing written on open)");
    }

    public int status() {
        return status;
    }

    public String target() {
        return target;
    }

    public boolean inProgress() {
        return status == STATUS_PAIRING || status == STATUS_CONNECTING;
    }

    private void setStatus(int s) {
        if (s == status) return;
        status = s;
        out.log("bluetooth pair status " + s + (target != null ? " " + target : ""));
        int t = toastFor(s);
        if (t != TOAST_NONE) out.toast(t);
    }

    /** OK on an other-device row (BTPresent.cacheDeviceClicked, not mine). Returns true when pairing started. */
    public boolean pair(String address) {
        if (inProgress()) {
            out.log("bluetooth pair " + address + " ignored: pairer busy");
            return false;
        }
        if (status == STATUS_WAITING_TO_PAIR && target != null) cancelPairing();
        if (out.bondState(address) == BOND_BONDING) {
            out.log("bluetooth pair " + address + " ignored: already bonding");
            return false;
        }
        target = address;
        // VAVA's manual pairing waits 0 ms in WAITING_TO_PAIR (same "Pairing…" toast), so go straight to PAIRING
        out.log("bluetooth createBond " + address);
        setStatus(STATUS_PAIRING);
        if (!out.createBond(address)) {
            fail("createBond refused");
            return false;
        }
        out.cancelTimers();
        out.later(() -> {
            if (status == STATUS_PAIRING && address.equals(target)) {
                out.cancelBond(address);
                fail("pairing timed out");
            }
        }, PAIR_TIMEOUT_MS);
        return true;
    }

    /** ACTION_BOND_STATE_CHANGED for {@code address}. */
    public void onBondState(String address, int state) {
        out.refresh();
        if (target == null || !target.equals(address)) return;
        if (status == STATUS_PAIRING && state == BOND_BONDED) {
            out.cancelTimers();
            setStatus(STATUS_CONNECTING);
            out.connect(address);
            out.later(() -> {
                if (status == STATUS_CONNECTING && address.equals(target)) fail("connect timed out");
            }, CONNECT_TIMEOUT_MS);
        } else if (status == STATUS_PAIRING && state == BOND_NONE) {
            fail("bond failed");
        }
    }

    /** A profile of {@code address} connected (ACL/profile connection broadcasts). */
    public void onConnected(String address) {
        out.refresh();
        if (status == STATUS_CONNECTING && address.equals(target)) {
            out.cancelTimers();
            target = null;
            setStatus(STATUS_NONE);
        }
    }

    private void fail(String why) {
        out.log("bluetooth pair failed: " + why);
        out.cancelTimers();
        String t = target;
        setStatus(STATUS_ERROR);
        if (t != null && out.bondState(t) != BOND_BONDED) unpair(t);
        target = null;
        status = STATUS_NONE;
    }

    /** VAVA's cancelBtPairing / stopBluetoothPairer: give up a pairing in progress. */
    public void cancelPairing() {
        out.cancelTimers();
        if (target != null && out.bondState(target) == BOND_BONDING) out.cancelBond(target);
        target = null;
        status = STATUS_NONE;
    }

    /** A dialog action on a bonded device. */
    public void act(int action, String address) {
        switch (action) {
            case ACT_CONNECT:
                out.log("bluetooth connect " + address);
                out.connect(address);
                break;
            case ACT_DISCONNECT:
                out.log("bluetooth disconnect " + address);
                out.disconnect(address);
                break;
            case ACT_UNPAIR:
                unpair(address);
                break;
            default:
                break;
        }
    }

    /** BTPresent.unPairedDevice: cancel a bond in progress, remove a bond, read the lists again 1 s later. */
    public boolean unpair(String address) {
        int b = out.bondState(address);
        boolean ok = false;
        if (b == BOND_BONDING) {
            out.log("bluetooth cancelBondProcess " + address);
            ok = out.cancelBond(address);
        }
        if (b != BOND_NONE) {
            out.log("bluetooth removeBond " + address);
            ok = out.removeBond(address);
        }
        out.later(out::refresh, UNPAIR_REFRESH_MS);
        return ok;
    }

    /**
     * Closing the pairing request screen (Cancel, Back, or leaving it): the request is declined (cancelBondProcess, as
     * Android's own Settings does) unless it was answered or the bond already ended; without that the other device
     * showed "connecting" until its own time-out (static UI audit S16, 2026-12-19). {@code shown}: the screen got
     * past its checks and showed the request.
     */
    public static boolean declineOnClose(boolean shown, boolean answered, boolean ended) {
        return shown && !answered && !ended;
    }
}
