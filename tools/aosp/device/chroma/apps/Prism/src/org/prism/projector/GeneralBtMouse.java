package org.prism.projector;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.prism.projector.core.BtMouseState;

import java.util.UUID;

/**
 * VAVA's Bluetooth mouse switch (GFSettings BtMouseUtil + BluetoothLeService), with Android's own Bluetooth API: when
 * Bluetooth is on and the bonded device named "VAVA Remote" is connected, a GATT client to it is opened (the row is
 * shown only then, as VAVA's); the switch writes {@code 4D 53 01} (on) / {@code 4D 53 00} (off) to characteristic
 * 0000A002-... of service 0000D1FF-3C17-... on the remote. The remote's own connection (HID) is not touched: only a
 * GATT client is added and closed again when the General list goes away (VAVA's onDestroyView -> exit -> close).
 * The value lives on the remote: as VAVA's BtMouseUtil, the characteristic is read once the services are found and the
 * switch then shows it ({@link BtMouseState}); an acknowledged write ({@code onCharacteristicWrite} status 0) is shown
 * too. The listener is called on the main thread.
 */
final class GeneralBtMouse {
    static final String NAME = "VAVA Remote";
    private static final UUID SERVICE = UUID.fromString("0000D1FF-3C17-D293-8E48-14FE2E4DA212");
    private static final UUID CHARACTERISTIC = UUID.fromString("0000A002-0000-1000-8000-00805F9B34FB");
    private static final byte[] ON = {0x4D, 0x53, 0x01}, OFF = {0x4D, 0x53, 0x00};

    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic characteristic;
    private final BtMouseState state = new BtMouseState();      // guarded by itself; kept across GATT clients
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Runnable listener;
    private volatile byte[] pending;                            // the value of the write in flight

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            try {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
                else characteristic = null;
            } catch (SecurityException e) {
                Log.w(HardwareGuard.TAG, "general bt_mouse: " + e);
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            for (BluetoothGattService s : g.getServices()) {
                if (!SERVICE.equals(s.getUuid())) continue;
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    if (CHARACTERISTIC.equals(c.getUuid())) characteristic = c;
                }
            }
            BluetoothGattCharacteristic ch = characteristic;
            boolean reading = false;
            try {
                reading = ch != null && g.readCharacteristic(ch);       // VAVA: SERVICES_DISCOVERED -> readCharacteristic
            } catch (SecurityException e) {
                Log.w(HardwareGuard.TAG, "general bt_mouse: " + e);
            }
            Log.i(HardwareGuard.TAG, "general bt_mouse ready=" + (ch != null) + " read=" + (reading ? "asked" : "not asked"));
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (!CHARACTERISTIC.equals(c.getUuid())) return;
            byte[] v = c.getValue();
            boolean on;
            synchronized (state) {
                if (status == BluetoothGatt.GATT_SUCCESS) state.read(v);
                on = state.shown();
            }
            Log.i(HardwareGuard.TAG, "general bt_mouse read status=" + status + " value=" + hex(v) + " on=" + on);
            changed();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (!CHARACTERISTIC.equals(c.getUuid())) return;
            byte[] v = pending;
            pending = null;
            boolean on;
            synchronized (state) {
                state.written(v, status == BluetoothGatt.GATT_SUCCESS);
                on = state.shown();
            }
            Log.i(HardwareGuard.TAG, "general bt_mouse write acked status=" + status + " value=" + hex(v) + " on=" + on);
            changed();
        }
    };

    private void changed() {
        Runnable l = listener;
        if (l != null) main.post(l);
    }

    private static String hex(byte[] v) {
        if (v == null) return "null";
        StringBuilder b = new StringBuilder();
        for (byte x : v) b.append(String.format("%02X", x));
        return b.toString();
    }

    /** Called on the main thread after each read or write callback; {@link #shown} then has the value. */
    void listen(Runnable l) {
        listener = l;
    }

    /** What the switch shows: the last value read from (or acknowledged by) the remote; off before any. */
    boolean shown() {
        synchronized (state) {
            return state.shown();
        }
    }

    /** VAVA BtMouseUtil.init: true when the remote is there (the row is shown); then connects the GATT client. */
    boolean init(Context c) {
        try {
            BluetoothManager m = c.getSystemService(BluetoothManager.class);
            BluetoothAdapter a = m == null ? null : m.getAdapter();
            if (a == null || !a.isEnabled()) return false;
            for (BluetoothDevice d : a.getBondedDevices()) {
                if (NAME.equals(d.getName()) && d.isConnected()) {
                    gatt = d.connectGatt(c, false, callback);
                    return gatt != null;
                }
            }
        } catch (SecurityException e) {
            Log.w(HardwareGuard.TAG, "general bt_mouse: no Bluetooth permission, row hidden: " + e);
        }
        return false;
    }

    /** VAVA setBtMouse; false when the characteristic is not found yet or the write was refused (e.g. the read is still
     *  in flight: one GATT operation at a time). True only means queued: {@code onCharacteristicWrite} confirms it. */
    boolean set(boolean on) {
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = characteristic;
        if (g == null || ch == null) return false;
        try {
            byte[] v = on ? ON : OFF;
            ch.setValue(v);
            pending = v;
            boolean ok = g.writeCharacteristic(ch);
            if (!ok) pending = null;
            return ok;
        } catch (SecurityException e) {
            Log.w(HardwareGuard.TAG, "general bt_mouse: " + e);
            return false;
        }
    }

    /** VAVA exit: closes our GATT client. */
    void exit() {
        BluetoothGatt g = gatt;
        gatt = null;
        characteristic = null;
        pending = null;
        main.removeCallbacksAndMessages(null);
        if (g == null) return;
        try {
            g.close();
        } catch (SecurityException e) {
            Log.w(HardwareGuard.TAG, "general bt_mouse: " + e);
        }
    }
}
