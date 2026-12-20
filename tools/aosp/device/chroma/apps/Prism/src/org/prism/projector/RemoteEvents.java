package org.prism.projector;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.prism.projector.core.RemotePairSession;

/**
 * Feeds one {@link RemotePairSession} from the broadcasts of AutoPair ({@code com.smc.action.BT_PAIRING} /
 * {@code BT_PAIRED}) and of the system (bond state, HID host connection), on the main thread, and ticks it every 500 ms
 * while it is not waiting. Listens and reads only: it never asks Bluetooth to do anything. The one thing it can send is
 * {@link #requestScan}, AutoPair's new scan on Retry (compat AutoPairHook turns it into AutoPair's own scan start).
 * Used by the overlay (RemotePairActivity) and by setup's remote step (SetupRemoteStep, a
 * {@link RemotePairSession#forSetup} session): it hands every event with the device's kind and bond state, and the
 * session decides by its own mode.
 */
final class RemoteEvents {
    private static final String TAG = HardwareGuard.TAG;
    static final String ACTION_PAIRING = "com.smc.action.BT_PAIRING";
    static final String ACTION_PAIRED = "com.smc.action.BT_PAIRED";
    static final String ACTION_HID = "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED";
    static final String ACTION_RESCAN = "org.chroma.compat.AUTOPAIR_RESCAN";
    static final String AUTOPAIR = "com.mediatek.autopair";
    /** Setup's "Connect remote" step is on screen (extra {@link #EXTRA_ON}): AutoPair then shows no pairing screen. */
    static final String ACTION_SETUP_STEP = "org.chroma.compat.AUTOPAIR_SETUP_STEP";
    static final String EXTRA_ON = "on";
    /** BluetoothProfile.HID_HOST (a system API constant). */
    private static final int HID_HOST = 4;
    static final long TICK_MS = 500;

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable onChange;
    private final RemotePairSession s;
    private boolean started;
    private String name;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            if (s.view() != RemotePairSession.View.WAITING && s.tick(SystemClock.elapsedRealtime())) changed("timeout");
            main.postDelayed(this, TICK_MS);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent i) {
            String a = i.getAction();
            long now = SystemClock.elapsedRealtime();
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            String addr = d != null ? d.getAddress() : null;
            if (ACTION_PAIRING.equals(a)) {
                note("pairing", s.onPairingStarted(now));
            } else if (ACTION_PAIRED.equals(a)) {
                note("acl-paired", s.onAclPaired(now));
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a)) {
                int st = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                int was = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR);
                String n = nameOf(d);
                boolean ch = s.onBondState(addr, n, isRemote(d), st, was, now);
                boolean ours = addr != null && addr.equals(s.address());
                if (ours && n != null) name = n;
                note("bond " + st + " " + BluetoothActivity.mask(addr), ch);
                // the session ignores a HID connection seen before the bond completed: read it now
                if (ours && st == BluetoothDevice.BOND_BONDED) queryHid(d);
            } else if (ACTION_HID.equals(a)) {
                int st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED);
                note("hid " + st + " " + BluetoothActivity.mask(addr), hid(d, st, now));
            }
        }
    };

    RemoteEvents(Context c, RemotePairSession s, Runnable onChange) {
        this.c = c;
        this.s = s;
        this.onChange = onChange;
    }

    /** The followed remote's name, or null before one was seen. */
    String name() {
        return name;
    }

    void start() {
        if (started) return;
        started = true;
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_PAIRING);
        f.addAction(ACTION_PAIRED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(ACTION_HID);
        c.registerReceiver(receiver, f);
        main.postDelayed(tick, TICK_MS);
    }

    void stop() {
        if (!started) return;
        started = false;
        main.removeCallbacks(tick);
        try {
            c.unregisterReceiver(receiver);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * The device's state now, fed as the first events: AutoPair starts the overlay right after createBond, so its
     * BONDING (about 0.2 s later) often comes before the receiver is registered. Bond state at once, then
     * {@link #queryHid}. Call after {@link #start()}.
     */
    void readNow(final BluetoothDevice d) {
        if (d == null) return;
        final String addr = d.getAddress();
        String n = nameOf(d);
        if (n != null) name = n;
        try {
            int st = d.getBondState();
            long now = SystemClock.elapsedRealtime();
            if (st == BluetoothDevice.BOND_BONDING) {
                note("now bonding " + BluetoothActivity.mask(addr), s.onBondState(addr, n, st, BluetoothDevice.BOND_NONE, now));
            } else if (st == BluetoothDevice.BOND_BONDED) {
                note("now bonded " + BluetoothActivity.mask(addr),
                        s.onBondState(addr, n, st, BluetoothDevice.BOND_BONDING, now));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "remote: bond state unreadable: " + e);
            return;
        }
        queryHid(d);
    }

    /**
     * Reads the HID host connection of {@code d} through the profile proxy (asynchronous, read only) and feeds it when
     * CONNECTED: the session takes it only after BONDED, so it is asked at start and again once the bond completes.
     */
    void queryHid(final BluetoothDevice d) {
        if (d == null) return;
        final String addr = d.getAddress();
        final RemotePairSession asked = s;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null) return;
            a.getProfileProxy(c.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, final BluetoothProfile proxy) {
                    int st;
                    try {
                        st = proxy.getConnectionState(d);
                    } catch (RuntimeException e) {
                        st = BluetoothProfile.STATE_DISCONNECTED;
                    }
                    final int state = st;
                    main.post(() -> {
                        if (started && asked == s && state == BluetoothProfile.STATE_CONNECTED) {
                            note("now hid " + BluetoothActivity.mask(addr), hid(d, state, SystemClock.elapsedRealtime()));
                        }
                        try {
                            BluetoothAdapter.getDefaultAdapter().closeProfileProxy(HID_HOST, proxy);
                        } catch (RuntimeException ignored) {
                        }
                    });
                }

                @Override
                public void onServiceDisconnected(int profile) {
                }
            }, HID_HOST);
        } catch (RuntimeException e) {
            Log.w(TAG, "remote: HID state unreadable: " + e);
        }
    }

    /** Feeds one HID host state; when the session took it, the device's name is the followed remote's. */
    private boolean hid(BluetoothDevice d, int state, long now) {
        String addr = d != null ? d.getAddress() : null;
        String n = nameOf(d);
        boolean ch = s.onHidState(addr, n, isRemote(d), bonded(d), state, now);
        if (ch && n != null && addr != null && addr.equals(s.address())) name = n;
        return ch;
    }

    private static boolean bonded(BluetoothDevice d) {
        try {
            return d != null && d.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The remote's kind: a Bluetooth peripheral (HID) device, as the Bluetooth screens classify it. */
    static boolean isRemote(BluetoothDevice d) {
        try {
            if (d == null) return false;
            BluetoothClass k = d.getBluetoothClass();
            return k != null && k.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Asks AutoPair for a new scan (Retry). Only AutoPair receives it; its hook checks the sender's permission. */
    static void requestScan(Context c) {
        c.sendBroadcast(new Intent(ACTION_RESCAN).setPackage(AUTOPAIR));
        Log.i(TAG, "remote rescan requested");
    }

    /**
     * Tells AutoPair (compat AutoPairHook) whether setup's remote step is on screen, so its pairing screens and this
     * overlay stay hidden there (the step shows the pairing itself). AutoPairHook honours it only while Prism's
     * SetupActivity is the top activity, so a value left behind by a crash changes nothing elsewhere.
     */
    static void setupStep(Context c, boolean on) {
        c.sendBroadcast(new Intent(ACTION_SETUP_STEP).setPackage(AUTOPAIR).putExtra(EXTRA_ON, on));
    }

    static String nameOf(BluetoothDevice d) {
        if (d == null) return null;
        try {
            String n = d.getAlias();
            return n != null ? n : d.getName();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void note(String event, boolean changed) {
        Log.i(TAG, "remote " + event + " view=" + s.view());
        if (changed) onChange.run();
    }

    private void changed(String event) {
        note(event, true);
    }
}
