package org.chroma.compat;

import android.bluetooth.BluetoothPbap;

/** Android 9 android.bluetooth.BluetoothPbap.ServiceListener, gone in Android 13. */
public interface PbapListener {
    void onServiceConnected(BluetoothPbap proxy);
    void onServiceDisconnected();
}
