package org.prism.projector;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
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

import org.prism.projector.core.BluetoothRetry;

/** Connects headphones again when the sound connection broke off while connecting ({@link BluetoothRetry}). */
final class HeadphoneRetry {
    private HeadphoneRetry() {}

    static void start(Context app) {
        Handler handler = new Handler(Looper.getMainLooper());
        BluetoothRetry rule = new BluetoothRetry();
        app.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null) return;
                int before = i.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1);
                int state = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (!rule.onState(d.getAddress(), before, state, SystemClock.elapsedRealtime())) return;
                Log.i("Prism", "bluetooth headphones: lost while connecting, again soon");
                handler.postDelayed(() -> again(c, d), BluetoothRetry.DELAY_MS);
            }
        }, new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED));
    }

    private static void again(Context c, BluetoothDevice d) {
        try {
            BluetoothAdapter a = BluetoothActivity.adapter(c);
            boolean on = a != null && a.isEnabled();
            int state = BluetoothCalls.isConnected(d) && on
                    && a.getProfileConnectionState(BluetoothProfile.A2DP) != BluetoothProfile.STATE_DISCONNECTED
                    ? BluetoothRetry.CONNECTED : BluetoothRetry.DISCONNECTED;
            if (!BluetoothRetry.stillWanted(on, d.getBondState() == BluetoothDevice.BOND_BONDED, state)) return;
            BluetoothCalls.connect(d);
        } catch (SecurityException e) {
            Log.w("Prism", "bluetooth headphones: " + e);
        }
    }
}
