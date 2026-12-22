package org.chroma.compat;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothA2dpSink;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothCodecConfig;
import android.bluetooth.BluetoothCodecStatus;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothHeadsetClient;
import android.bluetooth.BluetoothHearingAid;
import android.bluetooth.BluetoothHidHost;
import android.bluetooth.BluetoothMap;
import android.bluetooth.BluetoothMapClient;
import android.bluetooth.BluetoothPbap;
import android.bluetooth.BluetoothPbapClient;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSap;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Android 9 Bluetooth methods that VAVA's apps call and Android 13 removed, renamed or changed the
 * return type of. Each takes the object the app called the method on as its first parameter
 * (rewrite.py turns "obj.m(args)" into "Bt.m(obj, args)").
 */
@SuppressWarnings({"MissingPermission", "deprecation"})
public final class Bt {
    private Bt() {}

    // BluetoothAdapter. TV mode 0: the projector sends its sound to a speaker (sink mode is not supported).
    public static int getTvMode(BluetoothAdapter a) { return 0; }
    public static boolean setTvMode(BluetoothAdapter a, int mode) { return mode == 0; }

    /** Android 9 returned boolean, Android 13 returns a status code. */
    public static boolean setScanMode(BluetoothAdapter a, int mode) {
        return a.setScanMode(mode) == BluetoothStatusCodes.SUCCESS;
    }

    public static boolean setScanMode(BluetoothAdapter a, int mode, int durationSeconds) {
        if (durationSeconds > 0) a.setDiscoverableTimeout(Duration.ofSeconds(durationSeconds));
        return setScanMode(a, mode);
    }

    public static void setDiscoverableTimeout(BluetoothAdapter a, int timeoutSeconds) {
        a.setDiscoverableTimeout(Duration.ofSeconds(timeoutSeconds));
    }

    // Android 9 closeProfileProxy() dropped the app's listener without calling it; Android 13 calls
    // onServiceDisconnected() at once. AutoPair closes its HID proxy right after a remote paired,
    // took that call for a failure and crashed on its "pairing failed" popup. Proxies opened through
    // here get a listener that stays silent once the app closed them itself.
    private static final List<Guard> GUARDS = new ArrayList<>();

    private static final class Guard implements BluetoothProfile.ServiceListener {
        final BluetoothProfile.ServiceListener app;
        BluetoothProfile proxy;
        volatile boolean closed;

        Guard(BluetoothProfile.ServiceListener app) { this.app = app; }

        @Override public void onServiceConnected(int profile, BluetoothProfile p) {
            proxy = p;
            closed = false;
            if (app != null) app.onServiceConnected(profile, p);
        }

        @Override public void onServiceDisconnected(int profile) {
            if (!closed && app != null) app.onServiceDisconnected(profile);
        }
    }

    public static boolean getProfileProxy(BluetoothAdapter a, Context c,
            BluetoothProfile.ServiceListener l, int profile) {
        Guard g = new Guard(l);
        synchronized (GUARDS) { GUARDS.add(g); }
        return a.getProfileProxy(c, g, profile);
    }

    public static void closeProfileProxy(BluetoothAdapter a, int profile, BluetoothProfile proxy) {
        Guard found = null;
        synchronized (GUARDS) {
            for (Guard g : GUARDS) {
                if (proxy != null && g.proxy == proxy) { found = g; break; }
            }
            if (found != null) {
                found.closed = true;
                GUARDS.remove(found);
            }
        }
        a.closeProfileProxy(profile, proxy);
    }

    // BluetoothDevice
    public static String getAliasName(BluetoothDevice d) {
        String name = d.getAlias();
        if (name == null) name = d.getName();
        return name != null ? name.replaceAll("[\\t\\n\\r]+", " ") : null;
    }

    /** Android 9 returned boolean, Android 13 returns a status code. */
    public static boolean setAlias(BluetoothDevice d, String alias) {
        return d.setAlias(alias) == BluetoothStatusCodes.SUCCESS;
    }

    public static boolean isBluetoothDock(BluetoothDevice d) { return false; }
    public static boolean setPasskey(BluetoothDevice d, int passkey) { return false; }
    public static boolean setRemoteOutOfBandData(BluetoothDevice d) { return false; }
    public static boolean cancelPairingUserInput(BluetoothDevice d) { return d.cancelBondProcess(); }

    // BluetoothCodecStatus: Android 9 returned an array, Android 13 a List.
    public static BluetoothCodecConfig[] getCodecsSelectableCapabilities(BluetoothCodecStatus s) {
        return s.getCodecsSelectableCapabilities().toArray(new BluetoothCodecConfig[0]);
    }

    // BluetoothA2dp / BluetoothA2dpSink: Android 9 names.
    public static int supportsOptionalCodecs(BluetoothA2dp a, BluetoothDevice d) {
        return a.isOptionalCodecsSupported(d);
    }

    public static int getOptionalCodecsEnabled(BluetoothA2dp a, BluetoothDevice d) {
        return a.isOptionalCodecsEnabled(d);
    }

    public static boolean isA2dpPlaying(BluetoothA2dpSink s, BluetoothDevice d) {
        return s.isAudioPlaying(d);
    }

    // BluetoothHeadset
    public static boolean isAudioOn(BluetoothHeadset h) {
        for (BluetoothDevice d : h.getConnectedDevices()) {
            if (h.isAudioConnected(d)) return true;
        }
        return false;
    }

    // Priorities and connection policies share their values (100 on, 0 off, -1 unknown). Android 16 dropped the
    // priority names on every profile.
    private static int policy(int priority) { return Math.min(priority, BluetoothProfile.CONNECTION_POLICY_ALLOWED); }

    public static int getPriority(BluetoothHeadset p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothHeadset p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothA2dp p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothA2dp p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothA2dpSink p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothA2dpSink p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothHeadsetClient p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothHeadsetClient p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothHearingAid p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothHearingAid p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothHidHost p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothHidHost p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothMap p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothMap p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothMapClient p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothMapClient p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothPbapClient p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothPbapClient p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }
    public static int getPriority(BluetoothSap p, BluetoothDevice d) { return p.getConnectionPolicy(d); }
    public static boolean setPriority(BluetoothSap p, BluetoothDevice d, int v) { return p.setConnectionPolicy(d, policy(v)); }

    // BluetoothHearingAid
    public static int getVolume(BluetoothHearingAid h) { return 0; }

    // BluetoothPbap: Android 9 had its own listener interface and constructor. Android 13's constructor takes the
    // listener and binds by itself; Android 16's takes none, and getProfileProxy hands the bound proxy to the listener.
    public static BluetoothPbap newPbap(Object unused, Context c, final PbapListener l) {
        BluetoothProfile.ServiceListener s = new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (l != null) l.onServiceConnected((BluetoothPbap) proxy);
            }
            @Override public void onServiceDisconnected(int profile) {
                if (l != null) l.onServiceDisconnected();
            }
        };
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        try {
            try {
                return BluetoothPbap.class.getConstructor(Context.class, BluetoothProfile.ServiceListener.class,
                        BluetoothAdapter.class).newInstance(c, s, a);
            } catch (NoSuchMethodException e) {   // Android 16
                BluetoothPbap p = BluetoothPbap.class.getConstructor(Context.class, BluetoothAdapter.class)
                        .newInstance(c, a);
                a.getProfileProxy(c, s, BluetoothProfile.PBAP);
                return p;
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("BluetoothPbap", e);
        }
    }

    /** BluetoothPbap.close(), gone in Android 16. */
    public static void closePbap(BluetoothPbap p) {
        BluetoothAdapter.getDefaultAdapter().closeProfileProxy(BluetoothProfile.PBAP, p);
    }

    public static boolean isConnected(BluetoothPbap p, BluetoothDevice d) {
        return p.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED;
    }
}
