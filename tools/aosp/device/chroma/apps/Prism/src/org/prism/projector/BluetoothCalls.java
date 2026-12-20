package org.prism.projector;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.util.Log;
import java.lang.reflect.Method;

/**
 * The Bluetooth calls of the Bluetooth menu that are not in the public SDK, made by reflection so a wrong signature
 * only logs (never crashes the menu). Plain Android APIs, no SmcService/HIDL: they need no HardwareGuard entry. The
 * app is platform-signed (hidden API checks do not apply to it) and holds BLUETOOTH_PRIVILEGED.
 *
 * <ul>
 * <li>{@code BluetoothAdapter.getTvMode()/setTvMode(int)}: MediaTek's A2DP source/sink switch that VAVA's ModeFragment
 *     uses. On our Android 13 framework they are stubs (getTvMode() = 0, setTvMode(m) = m == 0, no effect).</li>
 * <li>{@code BluetoothDevice.isConnected()}, {@code connect()}, {@code disconnect()}, {@code removeBond()},
 *     {@code cancelBondProcess()}, {@code setPasskey(int)}, {@code setRemoteOutOfBandData()}: system/hidden APIs.</li>
 * </ul>
 */
final class BluetoothCalls {
    private static final String TAG = "Prism";

    private BluetoothCalls() {}

    private static Object call(Object target, String name, Class<?>[] types, Object[] args, Object fallback) {
        if (target == null) return fallback;
        try {
            Method m = target.getClass().getMethod(name, types);
            return m.invoke(target, args);
        } catch (Throwable t) {
            Log.w(TAG, "bluetooth: " + name + " failed: " + t);
            return fallback;
        }
    }

    private static boolean bool(Object o) {
        return o instanceof Boolean && (Boolean) o;
    }

    static boolean hasTvMode(BluetoothAdapter a) {
        try {
            a.getClass().getMethod("getTvMode");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static int getTvMode(BluetoothAdapter a) {
        Object o = call(a, "getTvMode", new Class<?>[0], new Object[0], 0);
        return o instanceof Integer ? (Integer) o : 0;
    }

    static boolean setTvMode(BluetoothAdapter a, int mode) {
        return bool(call(a, "setTvMode", new Class<?>[] {int.class}, new Object[] {mode}, false));
    }

    static boolean isConnected(BluetoothDevice d) {
        return bool(call(d, "isConnected", new Class<?>[0], new Object[0], false));
    }

    /** All the device's allowed profiles (VAVA: CachedBluetoothDevice.connect(true) / the pairer's connectors). */
    static void connect(BluetoothDevice d) {
        Object r = call(d, "connect", new Class<?>[0], new Object[0], -1);
        Log.i(TAG, "bluetooth connect() = " + r);
    }

    static void disconnect(BluetoothDevice d) {
        Object r = call(d, "disconnect", new Class<?>[0], new Object[0], -1);
        Log.i(TAG, "bluetooth disconnect() = " + r);
    }

    static boolean removeBond(BluetoothDevice d) {
        return bool(call(d, "removeBond", new Class<?>[0], new Object[0], false));
    }

    static boolean cancelBondProcess(BluetoothDevice d) {
        return bool(call(d, "cancelBondProcess", new Class<?>[0], new Object[0], false));
    }

    static boolean setPasskey(BluetoothDevice d, int key) {
        return bool(call(d, "setPasskey", new Class<?>[] {int.class}, new Object[] {key}, false));
    }

    static boolean setRemoteOutOfBandData(BluetoothDevice d) {
        return bool(call(d, "setRemoteOutOfBandData", new Class<?>[0], new Object[0], false));
    }
}
